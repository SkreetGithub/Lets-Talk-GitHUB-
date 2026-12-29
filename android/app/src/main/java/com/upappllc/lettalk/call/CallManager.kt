package com.upappllc.lettalk.call

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.upappllc.lettalk.data.AppState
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
    /** Answered, but the two phones can't reach each other. */
    private const val CONNECT_TIMEOUT_MS = 30_000L
    /** A lost connection is kept (and repaired) this long before the call ends. */
    private const val LOST_MS = 40_000L

    /** Supabase in the app; an in-memory server in the emulator tests. */
    @VisibleForTesting
    internal var server: CallServer = Signaling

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
    /** The error is about a call that was already going, not one that couldn't start. */
    var wasLost by mutableStateOf(false)
        private set
    /** "Answer" was tapped on this call's notification ("group:<id>" for a group call): its call screen answers it. */
    var answerRequested by mutableStateOf<String?>(null)
    fun cantStart(why: String) { wasLost = false; errorMessage = why }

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
    /** Which camera I'm sending from: only the front one is shown like a mirror. */
    var frontCamera by mutableStateOf(true)
        private set
    private var capturing = false

    private var activeCallId: String? = null
    /** Goes up whenever a call starts or ends, so slow answers and late events for an old call are ignored. */
    private var session = 0
    private var hasRemoteDescription = false
    private var remoteOffer: String? = null
    /** My candidates wait here until my offer/answer is on the server. */
    private var sdpSent = false
    private val outbox = mutableListOf<IceCandidate>()
    private var iceFailed = false
    private var lastServerOk = 0L
    private var lostJob: Job? = null
    private val pendingCandidates = mutableListOf<IceCandidate>()
    private val processedSignals = mutableSetOf<String>()
    private val handledIncoming = mutableSetOf<String>()
    private var signalJob: Job? = null
    private var watchJob: Job? = null
    private var timeoutJob: Job? = null
    private var incomingJob: Job? = null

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
                val talking = isBusy || GroupCallManager.isBusy
                if (server.myId != null && !Demo.on) {
                    runCatching { server.incomingCalls() }.getOrNull()?.forEach { if (talking) noteWaiting(it) else ring(it) }
                    settleWaiting()
                }
                delay(if (talking) 4000 else 1500)
            }
        }
    }

    fun stopWatchingIncoming() {
        incomingJob?.cancel()
        incomingJob = null
    }

    /** People calling while I'm in another call: they hear it ring, and it rings here too if my call ends in time. */
    private val waiting = linkedMapOf<String, CallRow>()

    private fun noteWaiting(row: CallRow) {
        if (row.id in handledIncoming || !AppState.allowCalls || row.callerId in AppState.blocked) return
        waiting[row.id] = row
    }

    /** They gave up while I was talking: that is a missed call, and it used to leave no trace outside the Calls tab. */
    private suspend fun settleWaiting() {
        for (row in waiting.values.toList()) {
            if (row.id in handledIncoming) { waiting -= row.id; continue }       // it did ring after all
            val now = runCatching { server.call(row.id) }.getOrNull() ?: continue
            val old = now.createdAt.isBefore(Supa.serverNow().minusSeconds(60))
            if (now.status == "initiated" && !old) continue
            waiting -= row.id
            // "answered" and "rejected": on another device of mine.
            if (now.status == "answered" || now.status == "rejected" || runCatching { server.isBlocked(row.callerId) }.getOrDefault(false)) continue
            handledIncoming += row.id
            val name = runCatching { server.profile(row.callerId) }.getOrNull()?.name ?: "Let Talk User"
            IncomingCallNotifier.missed(name, row.isVideo, row.id)
        }
    }

    /** Rings for this call once, unless the caller is blocked or I'm in another call. */
    private suspend fun ring(row: CallRow) {
        if (row.id in handledIncoming || isBusy || GroupCallManager.isBusy) return
        handledIncoming += row.id
        if (!AppState.allowCalls || row.callerId in AppState.blocked || server.isBlocked(row.callerId)) {
            tellServer { server.reject(row.id) }
            return
        }
        val p = runCatching { server.profile(row.callerId) }.getOrNull()
        // Another call may have started while we asked for the name: this one rings later if it still can.
        if (isBusy || GroupCallManager.isBusy) { handledIncoming -= row.id; return }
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
        startTimeout(RING_TIMEOUT_MS) { noteMissed(); finish(CallStatus.Ended) }
    }

    /** Incoming call reported by ReadyService (Realtime) or a notification tap: ring now. */
    fun onIncomingPush(callId: String) {
        scope.launch {
            if (callId in handledIncoming || isBusy) return@launch
            val row = runCatching { server.call(callId) }.getOrNull() ?: return@launch
            if (row.status == "initiated" && row.calleeId == server.myId) ring(row)
        }
    }

    // ------------------------------------------------------------------ Outgoing

    fun startCall(otherUserId: String, otherName: String, otherPhoto: String?, isVideo: Boolean) {
        if (isBusy || GroupCallManager.isBusy) { wasLost = false; errorMessage = "You're already in a call."; return }
        if (otherUserId.lowercase() == server.myId) { wasLost = false; errorMessage = "You can't call your own number."; return }
        if (Demo.on) { demoCall(otherUserId, otherName, otherPhoto, isVideo); return }
        // Everything up to here happens at once: a second tap must not start a second call.
        resetState()
        val id = server.newCallId()
        activeCallId = id
        call = ActiveCall(id, otherUserId.lowercase(), otherName, otherPhoto, isVideo, incoming = false)
        videoOn = isVideo
        remoteVideoOn = isVideo
        status = CallStatus.Initiating
        setSpeaker(isVideo || AppState.speakerMode)
        val s = session
        scope.launch { dial(id, otherUserId.lowercase(), otherName, isVideo, s) }
    }

    private suspend fun dial(id: String, otherId: String, otherName: String, isVideo: Boolean, s: Int) {
        var asked = false
        try {
            val config = server.iceConfiguration()
            if (s != session) return                         // hung up before anything was sent
            asked = true
            server.createCall(id, otherId, isVideo)
            if (s != session) { tellServer { server.end(id) }; return }     // hung up meanwhile: stop their ringing
            scope.launch { runCatching { server.wakeCallee(id, otherId, isVideo, AppState.profile?.name ?: "Let Talk") } }
            startTimeout(RING_TIMEOUT_MS) {
                tellServer { server.markMissed(id) }
                finish(CallStatus.Ended)
            }
            CallService.start(appContext, otherName)
            Telecom.placeOutgoing(id, otherName, isVideo)
            createPeer(config)
            createTracks()
            createDataChannel()
            listenForSignals(id)
            watchCall(id)
            sendOffer(id, s, iceRestart = false)
        } catch (e: Exception) {
            Log.w(TAG, "startCall failed", e)
            // The request may have arrived even though its answer got lost.
            if (asked) tellServer { server.end(id) }
            if (s == session) fail("The call couldn't be started. Check your internet and try again.")
        }
    }

    private suspend fun sendOffer(id: String, s: Int, iceRestart: Boolean) {
        sdpSent = false
        val offer = createSdp(offer = true, iceRestart = iceRestart)
        if (s != session) return
        setLocal(offer)
        if (s != session) return
        if (!sendReliably(s) { server.sendSdp(id, "offer", offer.description) }) {
            if (s == session) error("offer not sent") else return
        }
        flushCandidates(id, s)
    }

    /** A dropped request must not cost the call: up to 5 tries, while this call is still going. */
    private suspend fun sendReliably(s: Int, request: suspend () -> Unit): Boolean {
        repeat(5) {
            if (runCatching { request() }.isSuccess) return s == session
            delay(600L * (it + 1))
            if (s != session) return false
        }
        return false
    }

    private fun flushCandidates(id: String, s: Int) {
        if (s != session) return
        sdpSent = true
        val waiting = outbox.toList()
        outbox.clear()
        waiting.forEach { sendCandidate(id, s, it) }
    }

    private fun sendCandidate(id: String, s: Int, c: IceCandidate) {
        scope.launch { sendReliably(s) { server.sendCandidate(id, c.sdp, c.sdpMLineIndex, c.sdpMid) } }
    }

    /** Ending, declining, missed: goes on in the background after the screen has closed, also when the internet is slow. */
    private fun tellServer(request: suspend () -> Unit) {
        scope.launch {
            repeat(10) {
                if (runCatching { request() }.isSuccess) return@launch
                delay(3000)
            }
        }
    }

    // ------------------------------------------------------------------ Answer / decline / hang up

    fun answer() {
        val c = call ?: return
        if (status != CallStatus.Incoming) return
        status = CallStatus.Answering          // at once: a second tap must not answer twice
        stopRinging()
        val s = session
        startTimeout(CONNECT_TIMEOUT_MS) { couldNotConnect(c.id) }
        // Answered without the camera permission: it's a voice call from my side.
        if (videoOn && ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) videoOn = false
        setSpeaker(c.isVideo || AppState.speakerMode)
        scope.launch {
            try {
                val config = server.iceConfiguration()
                if (s != session) return@launch
                CallService.start(appContext, c.otherName)
                createPeer(config)
                createTracks()
                val told = sendReliably(s) { server.answer(c.id, c.isVideo) }
                if (s != session) return@launch
                if (!told) error("answer not sent")
                // The caller may have given up in the same second.
                val row = runCatching { server.call(c.id) }.getOrNull()
                if (s != session) return@launch
                if (row != null && row.status != "answered") { finish(CallStatus.Ended); return@launch }
                listenForSignals(c.id)
                if (status == CallStatus.Answering) status = CallStatus.Connecting
            } catch (e: Exception) {
                Log.w(TAG, "answer failed", e)
                if (s == session) couldNotConnect(c.id)
            }
        }
    }

    fun decline() {
        val c = call ?: return
        if (status != CallStatus.Incoming) return
        tellServer { server.reject(c.id) }
        finish(CallStatus.Ended)
    }

    /** Declined on the notification: this call and no other, also when the app was closed since it started ringing. */
    fun decline(callId: String) {
        if (call?.id == callId) { decline(); return }
        handledIncoming += callId
        tellServer { if (server.call(callId)?.status == "initiated") server.reject(callId) }
    }

    /** Hangs up at once; the server is told in the background, even if the internet is slow or gone. */
    fun hangUp() {
        if (!isBusy) return
        if (status == CallStatus.Incoming) { decline(); return }
        val id = activeCallId
        if (!Demo.on && !id.isNullOrEmpty()) tellServer { server.end(id) }
        finish(CallStatus.Ended)
    }

    private fun fail(message: String, lost: Boolean = false) {
        if (!isBusy) return
        finish(CallStatus.Failed)
        wasLost = lost
        errorMessage = message
    }

    private fun couldNotConnect(id: String) {
        tellServer { server.end(id) }
        fail("The call couldn't connect. Check your internet and try again.")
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
        // Asked, not assumed: a phone with one camera stays on it.
        capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(front: Boolean) { frontCamera = front }
            override fun onCameraSwitchError(error: String?) {}
        })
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
        val s = session
        peer = factory().createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                scope.launch { if (s == session) onIceState(state) }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                val c = candidate ?: return
                scope.launch {
                    val id = activeCallId ?: return@launch
                    if (s != session) return@launch
                    if (sdpSent) sendCandidate(id, s, c) else outbox += c
                }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {
                stream?.videoTracks?.firstOrNull()?.let { attachRemoteVideo(it, s) }
                stream?.audioTracks?.firstOrNull()?.let { a -> scope.launch { if (s == session) remoteAudio = a } }
            }
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {
                // The callee receives the "subtitles" channel the caller opened.
                channel?.let { scope.launch { if (s == session) useDataChannel(it) } }
            }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                when (val track = receiver?.track()) {
                    is VideoTrack -> attachRemoteVideo(track, s)
                    is AudioTrack -> scope.launch { if (s == session) remoteAudio = track }
                }
            }
        }) ?: throw IllegalStateException("Couldn't create the peer connection")
    }

    private fun attachRemoteVideo(track: VideoTrack, s: Int) {
        scope.launch {
            if (s == session && remoteVideo !== track) {
                remoteVideo = track
                tracksVersion++
            }
        }
    }

    private fun createTracks() {
        val f = factory()
        val pc = peer ?: return
        val audioSource = f.createAudioSource(MediaConstraints())
        val audio = f.createAudioTrack("audio0", audioSource)
        audio.setEnabled(!muted)               // muted while it was still ringing
        localAudio = audio
        pc.addTrack(audio, listOf("stream0"))

        // A camera track on every call (off for voice calls) so either person can switch to video later.
        val source = f.createVideoSource(false)
        videoSource = source
        val video = f.createVideoTrack("video0", source)
        video.setEnabled(videoOn)
        localVideo = video
        pc.addTrack(video, listOf("stream0"))
        tracksVersion++
        if (videoOn) startCapture()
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
                frontCamera = enumerator.isFrontFacing(name)
                textureHelper = helper
            }
            val quality = VideoQuality.current
            capturer?.startCapture(quality.width, quality.height, 30)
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
                if (channel.state() == DataChannel.State.OPEN) scope.launch { if (dataChannel === channel) onDataChannelOpen() }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val text = String(bytes, Charsets.UTF_8)
                scope.launch { if (dataChannel === channel) onData(text) }
            }
        })
        if (channel.state() == DataChannel.State.OPEN) scope.launch { if (dataChannel === channel) onDataChannelOpen() }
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

    private suspend fun createSdp(offer: Boolean, iceRestart: Boolean = false): SessionDescription = suspendCancellableCoroutine { cont ->
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
            if (iceRestart) mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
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
        val s = session
        setDescription(sdp, local = false)
        if (s != session) return
        hasRemoteDescription = true
        val queued = pendingCandidates.toList()
        pendingCandidates.clear()
        queued.forEach { peer?.addIceCandidate(it) }
    }

    private fun onIceState(state: PeerConnection.IceConnectionState?) {
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                iceFailed = false
                lostJob?.cancel(); lostJob = null
                cancelTimeout()
                if (connectedAt == null) connectedAt = System.currentTimeMillis()
                status = CallStatus.Connected
                Telecom.setActive()
                LiveTranslation.start()
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> if (connectedAt != null) onLost()
            PeerConnection.IceConnectionState.FAILED -> {
                iceFailed = true
                if (connectedAt != null) onLost() else activeCallId?.let { couldNotConnect(it) }
            }
            else -> {}
        }
    }

    /**
     * The connection dropped (tunnel, Wi-Fi to mobile). WebRTC often finds the way back by itself; if not, the
     * caller sends a new offer for the same call (ICE restart). iPhone and desktop ignore a second offer today,
     * so with them only the first way works. After [LOST_MS] the call ends with a clear message.
     */
    private fun onLost() {
        status = CallStatus.Disconnected
        if (lostJob?.isActive == true) return
        val s = session
        val id = activeCallId ?: return
        val since = System.currentTimeMillis()
        lostJob = scope.launch {
            var lastTry = 0L
            while (isActive && s == session && status == CallStatus.Disconnected) {
                val now = System.currentTimeMillis()
                if (now - since > LOST_MS) {
                    tellServer { server.end(id) }
                    fail("The connection was lost.", lost = true)
                    return@launch
                }
                val online = now - lastServerOk < 2_500
                if (call?.incoming == false && online && (iceFailed || now - since > 10_000) && now - lastTry > 8_000) {
                    lastTry = now
                    runCatching { sendOffer(id, s, iceRestart = true) }.onFailure { Log.w(TAG, "restart failed", it) }
                }
                delay(500)
            }
        }
    }

    // ------------------------------------------------------------------ Signaling polls

    private fun listenForSignals(callId: String) {
        signalJob?.cancel()
        signalJob = scope.launch {
            while (isActive) {
                val rows = runCatching { server.signals(callId) }.onSuccess { lastServerOk = System.currentTimeMillis() }.getOrDefault(emptyList())
                val me = server.myId
                val fresh = rows.filter { processedSignals.add(it.id) }.filter { it.senderId != me }
                // Offers/answers first, so candidates in the same batch have a description to attach to.
                // After a gap several offers can wait here: only the last one still counts.
                val lastOffer = fresh.lastOrNull { it.type == "offer" }
                val ordered = fresh.filter { it.type != "iceCandidate" && (it.type != "offer" || it === lastOffer) } +
                    fresh.filter { it.type == "iceCandidate" }
                for (s in ordered) handleSignal(callId, s)
                delay(500)
            }
        }
    }

    private suspend fun handleSignal(callId: String, s: SignalRow) {
        if (callId != activeCallId || !isBusy) return
        val mine = session
        val again = hasRemoteDescription
        try {
            when (s.type) {
                "offer" -> {
                    val sdp = s.sdp ?: return
                    // The same offer twice (sent again after a dropped answer) changes nothing; a new one repairs a lost connection.
                    if (call?.incoming != true || sdp == remoteOffer) return
                    remoteOffer = sdp
                    sdpSent = false
                    setRemote(SessionDescription(SessionDescription.Type.OFFER, sdp))
                    val answer = createSdp(offer = false)
                    if (mine != session) return
                    setLocal(answer)
                    if (!sendReliably(mine) { server.sendSdp(callId, "answer", answer.description) }) error("answer not sent")
                    flushCandidates(callId, mine)
                }
                "answer" -> {
                    val sdp = s.sdp ?: return
                    if (peer?.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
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
            if (s.type != "iceCandidate" && !again && mine == session) couldNotConnect(callId)
        }
    }

    /** Watches the call row: the other side answered, declined, hung up, or it timed out. */
    private fun watchCall(callId: String) {
        watchJob?.cancel()
        watchJob = scope.launch {
            while (isActive) {
                val row = runCatching { server.call(callId) }.getOrNull()
                if (row != null && callId == activeCallId) {
                    when (row.status) {
                        "rejected", "ended", "missed" -> {
                            if (row.status != "rejected") noteMissed()        // "rejected": I declined on another device
                            finish(CallStatus.Ended)
                            return@launch
                        }
                        "answered" -> {
                            if (status == CallStatus.Initiating) {
                                status = CallStatus.Connecting
                                startTimeout(CONNECT_TIMEOUT_MS) { couldNotConnect(callId) }
                            } else if (status == CallStatus.Incoming) {
                                // Answered on another device signed in to the same account.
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

    /** One clock at a time: ringing, then connecting. Stopped when the call connects or ends. */
    private fun startTimeout(ms: Long, onTimeout: () -> Unit) {
        cancelTimeout()
        val s = session
        timeoutJob = scope.launch {
            delay(ms)
            if (s == session && connectedAt == null) onTimeout()
        }
    }

    private fun cancelTimeout() {
        timeoutJob?.cancel()
        timeoutJob = null
    }

    /** The caller gave up, or it rang long enough. Not when I declined, or answered on another device. */
    private fun noteMissed() {
        val c = call ?: return
        if (status == CallStatus.Incoming) IncomingCallNotifier.missed(c.otherName, c.isVideo, c.id)
    }

    // ------------------------------------------------------------------ Ringing

    private fun startRinging() {
        Ringer.start(appContext)
    }

    private fun stopRinging() {
        IncomingCallNotifier.cancel()
        Ringer.stop()
    }

    // ------------------------------------------------------------------ Teardown

    private fun resetState() {
        session++
        remoteOffer = null
        sdpSent = false
        outbox.clear()
        iceFailed = false
        wasLost = false
        speakerOn = false
        pendingCandidates.clear()
        processedSignals.clear()
        hasRemoteDescription = false
        muted = false
        remoteVideoOn = false
        connectedAt = null
        errorMessage = null
        frontCamera = true
    }

    /**
     * Ends the call on this phone and returns to idle after a short pause ("Call ended" stays on screen).
     * Not a suspending function on purpose: it is also called from the loops it stops, and a cancelled loop
     * would never get to the clean-up (the screen stayed open when the other person hung up).
     */
    private fun finish(final: CallStatus) {
        if (!isBusy) return
        session++
        cancelTimeout()
        stopRinging()
        signalJob?.cancel(); signalJob = null
        watchJob?.cancel(); watchJob = null
        lostJob?.cancel(); lostJob = null
        LiveTranslation.stop()
        Telecom.ended(missedOrRejected = final == CallStatus.Ended && connectedAt == null && call?.incoming == true)
        releaseMedia()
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
        val s = session
        scope.launch {
            delay(1200)
            if (s != session) return@launch      // the next call already started
            status = CallStatus.Idle
            call = null
            activeCallId = null
            connectedAt = null
            speakerOn = false
            videoOn = false
        }
    }

    /** Forgets everything at once (so nothing can touch it any more), then closes it off the main thread. */
    private fun releaseMedia() {
        val cam = capturer; val wasCapturing = capturing; val helper = textureHelper
        val dc = dataChannel; val pc = peer; val source = videoSource
        capturer = null; capturing = false; textureHelper = null
        dataChannel = null; peer = null; videoSource = null
        localAudio = null
        localVideo = null
        remoteVideo = null
        remoteAudio = null
        scope.launch(Dispatchers.Default) {
            runCatching { if (wasCapturing) cam?.stopCapture() }
            runCatching { cam?.dispose() }
            runCatching { helper?.dispose() }
            runCatching { dc?.unregisterObserver(); dc?.close() }
            runCatching { pc?.close() }
            runCatching { pc?.dispose() }
            runCatching { source?.dispose() }
        }
    }

    /** For tests: is my microphone / camera really being sent. */
    @VisibleForTesting
    internal fun sending(): Pair<Boolean, Boolean> = (localAudio?.enabled() == true) to (localVideo?.enabled() == true)
}
