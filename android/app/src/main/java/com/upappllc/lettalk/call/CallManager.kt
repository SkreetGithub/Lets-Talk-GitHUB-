package com.upappllc.lettalk.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupFlag
import com.upappllc.lettalk.demo.DemoBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class CallStatus { Idle, Incoming, Initiating, Answering, Connecting, Connected, Disconnected, Failed, Ending, Ended }

/** What the call screen shows about the current call. */
data class ActiveCall(
    val id: String,
    val otherId: String,
    val otherName: String,
    val otherPhoto: String?,
    val isVideo: Boolean,
    val incoming: Boolean,
)

/**
 * The one call engine (port of WebRTCCallManager.swift). Same protocol as the iPhone:
 *  - the caller inserts the `calls` row, creates audio + video tracks (video off on voice calls),
 *    opens the "subtitles" data channel, and posts the SDP offer;
 *  - the callee sets status "answered", applies the offer and posts the answer;
 *  - ICE candidates go both ways as `call_signals` rows (queued until the remote description is set);
 *  - the data channel carries {"type":"video","on":"1"} and the live-translation packets.
 */
@SuppressLint("StaticFieldLeak")
object CallManager {
    private const val TAG = "LetTalkCall"
    private const val RING_TIMEOUT_MS = 45_000L

    var status by mutableStateOf(CallStatus.Idle)
        private set
    var call by mutableStateOf<ActiveCall?>(null)
        private set
    var muted by mutableStateOf(false)
        private set
    var videoOn by mutableStateOf(false)
        private set
    var remoteVideoOn by mutableStateOf(false)
        private set
    var speakerOn by mutableStateOf(false)
        private set
    var connectedAt by mutableStateOf<Long?>(null)
        private set
    var errorMessage by mutableStateOf<String?>(null)

    /** Bumped when a video track arrives, so the call screen re-attaches its renderers. */
    var tracksVersion by mutableStateOf(0)
        private set

    val isBusy: Boolean
        get() = status !in setOf(CallStatus.Idle, CallStatus.Ended, CallStatus.Failed)

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val eglBase: EglBase by lazy { EglBase.create() }
    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var localAudio: AudioTrack? = null
    var localVideo: VideoTrack? = null
        private set
    var remoteVideo: VideoTrack? = null
        private set
    private var remoteAudio: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var capturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var frontCamera = true
    private var capturing = false

    private var activeCallId: String? = null
    private var hasRemoteDescription = false
    private val pendingCandidates = mutableListOf<IceCandidate>()
    private val processedSignals = mutableSetOf<String>()
    private val handledIncoming = mutableSetOf<String>()
    private var signalJob: Job? = null
    private var watchJob: Job? = null
    private var timeoutJob: Job? = null
    private var incomingJob: Job? = null
    private var ringtone: Ringtone? = null

    /** Microphone audio as WebRTC records it; live translation listens to it (API 33+). */
    @Volatile
    var micListener: ((ByteArray, Int, Int) -> Unit)? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    internal fun factory(): PeerConnectionFactory {
        factory?.let { return it }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
        )
        val adm = JavaAudioDeviceModule.builder(appContext)
            // 48 kHz both ways; live translation feeds the recorded audio to the speech recognizer at this rate.
            .setSampleRate(48000)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setSamplesReadyCallback { samples ->
                micListener?.invoke(samples.data, samples.sampleRate, samples.channelCount)
            }
            .createAudioDeviceModule()
        val f = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        factory = f
        return f
    }

    // ------------------------------------------------------------------ Incoming-call watch

    /** Polls for calls ringing for me while the app runs (iOS: every 1.5 s). */
    fun startWatchingIncoming() {
        if (incomingJob?.isActive == true) return
        incomingJob = scope.launch {
            while (isActive) {
                if (Supa.userId != null && !isBusy && !GroupCallManager.isBusy) {
                    runCatching { Signaling.incomingCalls() }.getOrNull()?.forEach { row ->
                        if (row.id in handledIncoming) return@forEach
                        handledIncoming += row.id
                        if (Signaling.isBlocked(row.callerId)) {
                            runCatching { Signaling.reject(row.id) }
                        } else if (!isBusy) {
                            showIncoming(row)
                        }
                    }
                }
                delay(1500)
            }
        }
    }

    fun stopWatchingIncoming() {
        incomingJob?.cancel()
        incomingJob = null
    }

    private suspend fun showIncoming(row: CallRow) {
        val p = Db.profiles(listOf(row.callerId))[row.callerId]
        resetState()
        activeCallId = row.id
        call = ActiveCall(row.id, row.callerId, p?.name ?: "Let Talk User", p?.photoUrl, row.isVideo, incoming = true)
        videoOn = row.isVideo
        remoteVideoOn = row.isVideo
        status = CallStatus.Incoming
        startRinging()
        IncomingCallNotifier.show(call?.otherName ?: "Let Talk", row.isVideo, row.id)
        Telecom.reportIncoming(row.id, call?.otherName ?: "Let Talk", row.isVideo)
        watchCall(row.id)
        startTimeout(row.id) { finish(CallStatus.Ended) }
    }

    /** Incoming call reported by ReadyService (Realtime) or a notification tap: ring now. */
    fun onIncomingPush(callId: String) {
        scope.launch {
            if (call?.id == callId || isBusy || callId in handledIncoming) return@launch
            val row = runCatching { Signaling.call(callId) }.getOrNull() ?: return@launch
            if (row.status != "initiated") return@launch
            handledIncoming += row.id
            showIncoming(row)
        }
    }

    // ------------------------------------------------------------------ Outgoing

    fun startCall(otherUserId: String, otherName: String, otherPhoto: String?, isVideo: Boolean) {
        if (isBusy) { errorMessage = "You're already in a call."; return }
        if (otherUserId.lowercase() == Supa.userId) { errorMessage = "You can't call your own number."; return }
        if (Demo.on) { demoCall(otherUserId, otherName, otherPhoto, isVideo); return }
        scope.launch {
            resetState()
            status = CallStatus.Initiating
            videoOn = isVideo
            remoteVideoOn = isVideo
            setSpeaker(isVideo || AppState.speakerMode)
            call = ActiveCall("", otherUserId.lowercase(), otherName, otherPhoto, isVideo, incoming = false)
            try {
                val config = IceServers.configuration()
                val name = AppState.profile?.name ?: "Let Talk"
                val callId = Signaling.createCall(otherUserId, isVideo, name)
                activeCallId = callId
                call = call?.copy(id = callId)
                CallService.start(appContext, otherName)
                Telecom.placeOutgoing(callId, otherName, isVideo)
                createPeer(config)
                createTracks(isVideo)
                createDataChannel()
                listenForSignals(callId)
                watchCall(callId)
                val offer = createSdp(offer = true)
                setLocal(offer)
                Signaling.sendSdp(callId, "offer", offer.description)
                startTimeout(callId) {
                    runCatching { Signaling.markMissed(callId) }
                    finish(CallStatus.Ended)
                }
            } catch (e: Exception) {
                Log.w(TAG, "startCall failed", e)
                errorMessage = "The call couldn't be started."
                finish(CallStatus.Failed)
            }
        }
    }

    // ------------------------------------------------------------------ Answer / decline / hang up

    fun answer() {
        val c = call ?: return
        if (status != CallStatus.Incoming) return
        stopRinging()
        cancelTimeout()
        scope.launch {
            status = CallStatus.Answering
            setSpeaker(c.isVideo || AppState.speakerMode)
            try {
                val config = IceServers.configuration()
                CallService.start(appContext, c.otherName)
                createPeer(config)
                createTracks(c.isVideo)
                Signaling.answer(c.id, c.isVideo)
                listenForSignals(c.id)
                if (status == CallStatus.Answering) status = CallStatus.Connecting
            } catch (e: Exception) {
                Log.w(TAG, "answer failed", e)
                finish(CallStatus.Failed)
            }
        }
    }

    fun decline() {
        val c = call ?: return
        stopRinging()
        scope.launch {
            runCatching { Signaling.reject(c.id) }
            finish(CallStatus.Ended)
        }
    }

    fun hangUp() {
        if (Demo.on) { scope.launch { finish(CallStatus.Ended) }; return }
        val id = activeCallId ?: call?.id
        if (!isBusy || id.isNullOrEmpty()) { scope.launch { finish(CallStatus.Ended) }; return }
        status = CallStatus.Ending
        scope.launch {
            runCatching { Signaling.end(id) }
            finish(CallStatus.Ended)
        }
    }

    // ------------------------------------------------------------------ Controls

    fun toggleMute() = mute(!muted)

    /** Mute silences me completely: the mic track AND live translation (iOS setMuted). */
    fun mute(value: Boolean) {
        if (muted == value) return
        muted = value
        runCatching { Telecom.connection?.onMuteFromApp(value) }
        localAudio?.setEnabled(!value)
        LiveTranslation.applyMute(value)
    }

    fun toggleVideo() = setVideo(!videoOn)

    /** Voice <-> video mid-call: every call has a camera track, so no renegotiation is needed. */
    fun setVideo(on: Boolean) {
        videoOn = on
        localVideo?.setEnabled(on)
        if (on) {
            startCapture()
            if (!speakerOn) setSpeaker(true)
        } else {
            stopCapture()
            if (!remoteVideoOn && speakerOn && !AppState.speakerMode) setSpeaker(false)
        }
        sendVideoState()
    }

    fun toggleSpeaker() = setSpeaker(!speakerOn)

    @Suppress("DEPRECATION")
    fun setSpeaker(on: Boolean) {
        speakerOn = on
        if (Demo.on) return
        // While Android's call system owns the call, it routes the audio (incl. Bluetooth).
        if (Telecom.setSpeaker(on)) return
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.isSpeakerphoneOn = on
    }

    /** Android's call system switched speaker/earpiece/Bluetooth (e.g. from a headset). */
    fun onSystemAudioRoute(speaker: Boolean) { speakerOn = speaker }

    /** Muted from a headset or the car. */
    fun onSystemMute(value: Boolean) {
        if (value == muted) return
        muted = value
        localAudio?.setEnabled(!value)
        LiveTranslation.applyMute(value)
    }

    // ------------------------------------------------------------------ Demo mode (no server)

    /** Demo only: rings for a moment, "connects", and shows a translated subtitle from the other person. */
    private fun demoCall(otherUserId: String, otherName: String, otherPhoto: String?, isVideo: Boolean) {
        scope.launch {
            resetState()
            activeCallId = "demo-call"
            call = ActiveCall("demo-call", otherUserId.lowercase(), otherName, otherPhoto, isVideo, incoming = false)
            videoOn = false
            status = CallStatus.Initiating
            delay(2500)
            if (activeCallId != "demo-call" || status != CallStatus.Initiating) return@launch
            connectedAt = System.currentTimeMillis()
            status = CallStatus.Connected
            delay(1200)
            LiveTranslation.demoSubtitle(DemoBackend.CALL_SUBTITLE, "Spanish")
        }
    }

    fun switchCamera() {
        capturer?.switchCamera(null)
        frontCamera = !frontCamera
    }

    /** The other person's real voice volume (0.25 while their translation plays, then 1). */
    fun setRemoteVoiceVolume(volume: Double) {
        runCatching { remoteAudio?.setVolume(volume) }
    }

    /** Sends a small text payload (subtitles, language, camera state) over the data channel. */
    fun sendData(text: String) {
        val dc = dataChannel ?: return
        if (dc.state() != DataChannel.State.OPEN) return
        dc.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)), false))
    }

    fun addLocalSink(sink: VideoSink) { localVideo?.addSink(sink) }
    fun removeLocalSink(sink: VideoSink) { localVideo?.removeSink(sink) }
    fun addRemoteSink(sink: VideoSink) { remoteVideo?.addSink(sink) }
    fun removeRemoteSink(sink: VideoSink) { remoteVideo?.removeSink(sink) }

    // ------------------------------------------------------------------ Peer connection

    private fun createPeer(config: PeerConnection.RTCConfiguration) {
        peer = factory().createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                scope.launch { onIceState(state) }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                val c = candidate ?: return
                val id = activeCallId ?: return
                scope.launch { runCatching { Signaling.sendCandidate(id, c.sdp, c.sdpMLineIndex, c.sdpMid) } }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {
                stream?.videoTracks?.firstOrNull()?.let { attachRemoteVideo(it) }
                stream?.audioTracks?.firstOrNull()?.let { remoteAudio = it }
            }
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {
                // The callee receives the "subtitles" channel the caller opened.
                channel?.let { scope.launch { useDataChannel(it) } }
            }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                when (val track = receiver?.track()) {
                    is VideoTrack -> attachRemoteVideo(track)
                    is AudioTrack -> remoteAudio = track
                }
            }
        }) ?: throw IllegalStateException("Couldn't create the peer connection")
    }

    private fun attachRemoteVideo(track: VideoTrack) {
        scope.launch {
            if (remoteVideo !== track) {
                remoteVideo = track
                tracksVersion++
            }
        }
    }

    private fun createTracks(isVideo: Boolean) {
        val f = factory()
        val pc = peer ?: return
        val audioSource = f.createAudioSource(MediaConstraints())
        val audio = f.createAudioTrack("audio0", audioSource)
        localAudio = audio
        pc.addTrack(audio, listOf("stream0"))

        // A camera track on every call (off for voice calls) so either person can switch to video later.
        val source = f.createVideoSource(false)
        videoSource = source
        val video = f.createVideoTrack("video0", source)
        video.setEnabled(isVideo)
        localVideo = video
        pc.addTrack(video, listOf("stream0"))
        tracksVersion++
        if (isVideo) startCapture()
    }

    private fun startCapture() {
        if (capturing) return
        val source = videoSource ?: return
        runCatching {
            if (capturer == null) {
                val enumerator = Camera2Enumerator(appContext)
                val names = enumerator.deviceNames
                val name = names.firstOrNull { enumerator.isFrontFacing(it) == frontCamera } ?: names.firstOrNull() ?: return
                val cam = enumerator.createCapturer(name, null)
                val helper = SurfaceTextureHelper.create("LetTalkCapture", eglBase.eglBaseContext)
                cam.initialize(helper, appContext, source.capturerObserver)
                capturer = cam
                textureHelper = helper
            }
            capturer?.startCapture(1280, 720, 30)
            capturing = true
        }.onFailure { Log.w(TAG, "camera start failed", it) }
    }

    private fun stopCapture() {
        if (!capturing) return
        runCatching { capturer?.stopCapture() }
        capturing = false
    }

    private fun createDataChannel() {
        val init = DataChannel.Init().apply { ordered = true }
        peer?.createDataChannel("subtitles", init)?.let { useDataChannel(it) }
    }

    private fun useDataChannel(channel: DataChannel) {
        dataChannel = channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (channel.state() == DataChannel.State.OPEN) scope.launch { onDataChannelOpen() }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val text = String(bytes, Charsets.UTF_8)
                scope.launch { onData(text) }
            }
        })
        if (channel.state() == DataChannel.State.OPEN) scope.launch { onDataChannelOpen() }
    }

    private fun onDataChannelOpen() {
        sendVideoState()
        LiveTranslation.dataChannelDidOpen()
    }

    private fun sendVideoState() {
        sendData(JSONObject().put("type", "video").put("on", if (videoOn) "1" else "0").toString())
    }

    private fun onData(text: String) {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        // "Add person": the other phone moved us into a group call (group builds only; spec §6).
        if (o.optString("type") == "group") {
            if (GroupFlag.enabled) o.optString("call_id").ifEmpty { null }?.let { GroupCallManager.joinFromUpgrade(it) }
            return
        }
        if (o.optString("type") == "video") {
            val on = o.optString("on") == "1"
            remoteVideoOn = on
            if (on && !speakerOn) setSpeaker(true)
            return
        }
        LiveTranslation.handleIncoming(o)
    }

    private suspend fun createSdp(offer: Boolean): SessionDescription = suspendCancellableCoroutine { cont ->
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        val observer = object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) { if (cont.isActive) cont.resume(sdp) }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) { if (cont.isActive) cont.resumeWithException(Exception(error)) }
            override fun onSetFailure(error: String?) {}
        }
        val pc = peer
        if (pc == null) cont.resumeWithException(IllegalStateException("no peer connection"))
        else if (offer) pc.createOffer(observer, constraints) else pc.createAnswer(observer, constraints)
    }

    private suspend fun setLocal(sdp: SessionDescription) = setDescription(sdp, local = true)

    private suspend fun setDescription(sdp: SessionDescription, local: Boolean): Unit = suspendCancellableCoroutine { cont ->
        val observer = object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() { if (cont.isActive) cont.resume(Unit) }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) { if (cont.isActive) cont.resumeWithException(Exception(error)) }
        }
        val pc = peer
        if (pc == null) cont.resumeWithException(IllegalStateException("no peer connection"))
        else if (local) pc.setLocalDescription(observer, sdp) else pc.setRemoteDescription(observer, sdp)
    }

    private suspend fun setRemote(sdp: SessionDescription) {
        setDescription(sdp, local = false)
        hasRemoteDescription = true
        val queued = pendingCandidates.toList()
        pendingCandidates.clear()
        queued.forEach { peer?.addIceCandidate(it) }
    }

    private fun onIceState(state: PeerConnection.IceConnectionState?) {
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                if (status != CallStatus.Ending) {
                    if (connectedAt == null) connectedAt = System.currentTimeMillis()
                    status = CallStatus.Connected
                    Telecom.setActive()
                    cancelTimeout()
                    LiveTranslation.start()
                }
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> if (status == CallStatus.Connected) status = CallStatus.Disconnected
            PeerConnection.IceConnectionState.FAILED -> scope.launch {
                errorMessage = "Call Failed"
                finish(CallStatus.Failed)
            }
            else -> {}
        }
    }

    // ------------------------------------------------------------------ Signaling polls

    private fun listenForSignals(callId: String) {
        signalJob?.cancel()
        signalJob = scope.launch {
            while (isActive) {
                val rows = runCatching { Signaling.signals(callId) }.getOrDefault(emptyList())
                val me = Supa.userId
                val fresh = rows.filter { it.id !in processedSignals }.also { list -> list.forEach { processedSignals += it.id } }
                    .filter { it.senderId != me }
                // Offers/answers first, so candidates in the same batch have a description to attach to.
                val ordered = fresh.filter { it.type != "iceCandidate" } + fresh.filter { it.type == "iceCandidate" }
                for (s in ordered) handleSignal(callId, s)
                delay(500)
            }
        }
    }

    private suspend fun handleSignal(callId: String, s: SignalRow) {
        if (callId != activeCallId) return
        try {
            when (s.type) {
                "offer" -> {
                    val sdp = s.sdp ?: return
                    if (hasRemoteDescription) return
                    setRemote(SessionDescription(SessionDescription.Type.OFFER, sdp))
                    val answer = createSdp(offer = false)
                    setLocal(answer)
                    Signaling.sendSdp(callId, "answer", answer.description)
                }
                "answer" -> {
                    val sdp = s.sdp ?: return
                    if (hasRemoteDescription) return
                    setRemote(SessionDescription(SessionDescription.Type.ANSWER, sdp))
                }
                "iceCandidate" -> {
                    val cand = s.candidate ?: return
                    val index = s.sdpMLineIndex ?: return
                    val ice = IceCandidate(s.sdpMid?.ifEmpty { null } ?: index.toString(), index, cand)
                    if (hasRemoteDescription) peer?.addIceCandidate(ice) else pendingCandidates += ice
                }
                "callEnd" -> finish(CallStatus.Ended)
            }
        } catch (e: Exception) {
            Log.w(TAG, "signal ${s.type} failed", e)
            if (s.type != "iceCandidate") finish(CallStatus.Failed)
        }
    }

    /** Watches the call row: the other side answered, declined, hung up, or it timed out. */
    private fun watchCall(callId: String) {
        watchJob?.cancel()
        watchJob = scope.launch {
            while (isActive) {
                val row = runCatching { Signaling.call(callId) }.getOrNull()
                if (row != null && callId == activeCallId) {
                    when (row.status) {
                        "rejected", "ended", "missed" -> if (status != CallStatus.Ending && isBusy) { finish(CallStatus.Ended); return@launch }
                        "answered" -> {
                            if (status == CallStatus.Initiating) {
                                cancelTimeout()
                                status = CallStatus.Connecting
                            } else if (status == CallStatus.Incoming) {
                                // Answered on another device signed in to the same account.
                                stopRinging()
                                finish(CallStatus.Ended)
                                return@launch
                            }
                        }
                    }
                }
                delay(1000)
            }
        }
    }

    private fun startTimeout(callId: String, onTimeout: suspend () -> Unit) {
        cancelTimeout()
        timeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS)
            if (activeCallId == callId && (status == CallStatus.Initiating || status == CallStatus.Incoming)) onTimeout()
        }
    }

    private fun cancelTimeout() {
        timeoutJob?.cancel()
        timeoutJob = null
    }

    // ------------------------------------------------------------------ Ringing

    private fun startRinging() {
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(appContext, uri)?.also { it.play() }
        }
    }

    private fun stopRinging() {
        IncomingCallNotifier.cancel()
        runCatching { ringtone?.stop() }
        ringtone = null
    }

    // ------------------------------------------------------------------ Teardown

    private fun resetState() {
        pendingCandidates.clear()
        processedSignals.clear()
        hasRemoteDescription = false
        muted = false
        remoteVideoOn = false
        connectedAt = null
        errorMessage = null
        frontCamera = true
    }

    /** Tears down media and returns to idle after a short pause ("Call ended" stays on screen). */
    private suspend fun finish(final: CallStatus) {
        cancelTimeout()
        stopRinging()
        signalJob?.cancel(); signalJob = null
        watchJob?.cancel(); watchJob = null
        LiveTranslation.stop()
        Telecom.ended(missedOrRejected = final == CallStatus.Ended && connectedAt == null && call?.incoming == true)
        withContext(Dispatchers.Default) { cleanupMedia() }
        // "Add person": this call ends while the group call that replaces it goes on, and that one still
        // needs the microphone service and the call sound mode.
        if (!GroupCallManager.isBusy) CallService.stop(appContext)
        @Suppress("DEPRECATION")
        if (!GroupCallManager.isBusy) runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isSpeakerphoneOn = false
            am.mode = AudioManager.MODE_NORMAL
        }
        status = final
        delay(1200)
        if (status == final) {
            status = CallStatus.Idle
            call = null
            activeCallId = null
            connectedAt = null
            speakerOn = false
            videoOn = false
        }
    }

    private fun cleanupMedia() {
        runCatching { if (capturing) capturer?.stopCapture() }
        capturing = false
        runCatching { capturer?.dispose() }
        capturer = null
        runCatching { textureHelper?.dispose() }
        textureHelper = null
        runCatching { dataChannel?.unregisterObserver(); dataChannel?.close() }
        dataChannel = null
        runCatching { peer?.close() }
        runCatching { peer?.dispose() }
        peer = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        localAudio = null
        localVideo = null
        remoteVideo = null
        remoteAudio = null
    }
}
