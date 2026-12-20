package com.upappllc.lettalk.group

import android.content.Context
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallService
import com.upappllc.lettalk.call.IceServers
import com.upappllc.lettalk.call.IncomingCallNotifier
import com.upappllc.lettalk.call.Telecom
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.demo.Demo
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
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class GroupStatus { Idle, Incoming, Joining, InCall, Ended }

/** One person's tile in the grid. */
data class GroupTile(
    val userId: String,
    val name: String,
    val photo: String?,
    val connected: Boolean,
    val videoOn: Boolean,
    val muted: Boolean,
    val subtitle: String?,
    val reconnecting: Boolean = false,
)

/**
 * Group calls, up to 4 people, mesh WebRTC — docs/GROUP_CALLS_SPEC.md (same on iPhone and desktop).
 * Completely separate from CallManager's 1-on-1 calls: own tables (group_*), own signals, own data
 * channel ("group"). Shares only the WebRTC factory (so the microphone feed for translation works).
 */
object GroupCallManager {
    private const val TAG = "LetTalkGroup"
    const val MAX = 4

    var status by mutableStateOf(GroupStatus.Idle)
        private set
    var callId by mutableStateOf<String?>(null)
        private set
    var kind by mutableStateOf("video")
        private set
    var hostName by mutableStateOf("")
        private set
    /** userId → tile (remote people only; I'm drawn separately). */
    val tiles = mutableStateMapOf<String, GroupTile>()
    var activeSpeaker by mutableStateOf<String?>(null)
        private set
    var muted by mutableStateOf(false)
        private set
    var cameraOn by mutableStateOf(false)
        private set
    var audioOnly by mutableStateOf(false)
        private set
    var videoPausedForBandwidth by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var tracksVersion by mutableStateOf(0)
        private set

    val isBusy: Boolean get() = status != GroupStatus.Idle && status != GroupStatus.Ended

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private class Peer(val userId: String, val pc: PeerConnection, val iOffered: Boolean) {
        var channel: DataChannel? = null
        var remoteVideo: VideoTrack? = null
        var remoteAudio: AudioTrack? = null
        var hasRemote = false
        val pending = mutableListOf<IceCandidate>()
        var connected = false
        var disconnectedSince = 0L
        var restarts = 0
        val senders = mutableListOf<RtpSender>()
    }

    private val peers = mutableMapOf<String, Peer>()
    private val processed = mutableSetOf<String>()
    private val announced = mutableSetOf<String>()
    private val roster = mutableMapOf<String, GroupParticipant>()
    private val waitingSince = mutableMapOf<String, Long>()
    private var myJoinedAt: Instant? = null
    private var config: PeerConnection.RTCConfiguration? = null
    private var localAudio: AudioTrack? = null
    var localVideo: VideoTrack? = null
        private set
    private var videoSource: VideoSource? = null
    private var capturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var capturing = false
    private var jobs = mutableListOf<Job>()
    private var incomingJob: Job? = null
    private var ringtone: Ringtone? = null
    private var upgrade: UpgradeState? = null

    /** "Add person" from a 1-on-1 call: the pair moves into a new group call (spec §6). */
    private data class UpgradeState(val oneToOneCallId: String, val peerId: String, val adder: Boolean, val startedAt: Long)

    fun init(context: Context) { appContext = context.applicationContext }

    private val me: String get() = Supa.userId ?: ""

    // =============================================================== Incoming

    fun startWatchingIncoming() {
        if (!GroupFlag.enabled || Demo.on || incomingJob?.isActive == true) return
        incomingJob = scope.launch {
            while (isActive) {
                if (Supa.userId != null && !isBusy && !CallManager.isBusy) {
                    runCatching { GroupSignaling.incoming() }.getOrNull()?.forEach { (id, host, k) ->
                        if (id in announced || isBusy || CallManager.isBusy) return@forEach
                        announced += id
                        showIncoming(id, host, k)
                    }
                }
                delay(1500)
            }
        }
    }

    private suspend fun showIncoming(id: String, host: String, k: String) {
        reset()
        callId = id
        kind = k
        hostName = Db.profiles(listOf(host))[host]?.name ?: "Let Talk"
        status = GroupStatus.Incoming
        runCatching { GroupSignaling.setState(id, "ringing") }
        refreshRoster()
        runCatching {
            ringtone = RingtoneManager.getRingtone(appContext, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))?.also { it.play() }
        }
        IncomingCallNotifier.show(hostName, k == "video", "group:$id")
        Telecom.reportIncoming("group:$id", hostName, k == "video")
        jobs += scope.launch {
            delay(45_000)
            if (status == GroupStatus.Incoming && callId == id) {
                runCatching { GroupSignaling.setState(id, "missed") }
                finish()
            }
        }
        jobs += scope.launch { while (isActive && status == GroupStatus.Incoming) { refreshRoster(); delay(1500) } }
    }

    fun accept(video: Boolean) {
        val id = callId ?: return
        if (status != GroupStatus.Incoming) return
        stopRinging()
        scope.launch { join(id, video, ringing = true) }
    }

    fun decline() {
        val id = callId ?: return
        stopRinging()
        scope.launch {
            runCatching { GroupSignaling.setState(id, "declined") }
            finish()
        }
    }

    // =============================================================== Start / join

    /** "New group call" from Contacts: me + 1–3 people. */
    fun startNew(invitees: List<String>, video: Boolean, fromCallId: String? = null) {
        if (isBusy) { message = "You're already in a call."; return }
        if (Demo.on) { demoStart(invitees, video); return }
        scope.launch {
            reset()
            status = GroupStatus.Joining
            kind = if (video) "video" else "audio"
            try {
                val id = GroupSignaling.create(invitees.take(MAX - 1), kind, fromCallId)
                callId = id
                hostName = AppState.profile?.name ?: ""
                startMedia(video)
                myJoinedAt = Instant.now()     // the host is joined on create
                status = GroupStatus.InCall
                startLoops(id)
            } catch (e: Exception) {
                Log.w(TAG, "create failed", e)
                message = groupError(e)
                finish()
            }
        }
    }

    private suspend fun join(id: String, video: Boolean, ringing: Boolean) {
        status = GroupStatus.Joining
        try {
            val result = GroupSignaling.setState(id, "joined")
            if (result == "ended") { message = "Everyone left"; finish(); return }
            myJoinedAt = Instant.now()
            startMedia(video)
            status = GroupStatus.InCall
            startLoops(id)
            // Newest joiner offers to everyone already joined (spec §3).
            refreshRoster()
            roster.values.filter { it.state == "joined" && it.userId != me }.forEach { offerTo(it.userId) }
        } catch (e: Exception) {
            Log.w(TAG, "join failed", e)
            message = groupError(e)
            finish()
        }
    }

    /** Invite one more person (max 4 in the call). */
    fun addPerson(userId: String) {
        val id = callId ?: return
        if (Demo.on) { demoAdd(userId); return }
        scope.launch {
            runCatching { GroupSignaling.invite(id, userId) }.onFailure { message = groupError(it) }
            refreshRoster()
        }
    }

    /**
     * "Add person" during a 1-on-1 call (spec §6). Both the other person and the new person must
     * have a group-capable Let Talk; then the pair moves into a new group call and the 1-on-1 call
     * ends once the group link between the two is up.
     */
    fun upgradeFromOneToOne(newPersonId: String, newPersonName: String) {
        val one = CallManager.call ?: return
        if (Demo.on) {
            demoStart(listOf(one.otherId, newPersonId), CallManager.videoOn)
            scope.launch { delay(600); CallManager.hangUp() }
            return
        }
        scope.launch {
            val supported = GroupSignaling.supported(listOf(one.otherId, newPersonId))
            val missing = listOf(one.otherId to one.otherName, newPersonId to newPersonName).firstOrNull { it.first.lowercase() !in supported }
            if (missing != null) {
                message = "${missing.second} needs the latest Let Talk to join group calls."
                return@launch
            }
            try {
                reset()
                kind = if (CallManager.videoOn) "video" else "audio"
                val id = GroupSignaling.create(listOf(one.otherId, newPersonId), kind, one.id)
                callId = id
                hostName = AppState.profile?.name ?: ""
                upgrade = UpgradeState(one.id, one.otherId.lowercase(), adder = true, startedAt = System.currentTimeMillis())
                CallManager.sendData(JSONObject().put("type", "group").put("call_id", id).toString())
                startMedia(CallManager.videoOn)
                myJoinedAt = Instant.now()
                status = GroupStatus.InCall
                startLoops(id)
            } catch (e: Exception) {
                message = "Couldn't add people right now"
                finish()
            }
        }
    }

    /** The other person in my 1-on-1 call moved us into a group call: join without ringing. */
    fun joinFromUpgrade(groupCallId: String) {
        if (isBusy) return
        val one = CallManager.call ?: return
        scope.launch {
            reset()
            callId = groupCallId
            upgrade = UpgradeState(one.id, one.otherId.lowercase(), adder = false, startedAt = System.currentTimeMillis())
            join(groupCallId, CallManager.videoOn, ringing = false)
        }
    }

    // =============================================================== Leave

    fun leave() {
        val id = callId
        if (Demo.on || id == null) { scope.launch { finish() }; return }
        scope.launch {
            peers.keys.toList().forEach { to -> runCatching { GroupSignaling.send(id, to, "bye") } }
            runCatching { GroupSignaling.setState(id, "left") }
            finish()
        }
    }

    // =============================================================== Loops (roster, signals, stats)

    private fun startLoops(id: String) {
        CallService.start(appContext, "Let Talk")
        setSpeaker(kind == "video" || AppState.speakerMode)
        GroupTranslation.start()
        jobs += scope.launch { while (isActive && callId == id && isBusy) { refreshRoster(); syncPeers(id); delay(1500) } }
        jobs += scope.launch {
            while (isActive && callId == id && isBusy) {
                val fresh = runCatching { GroupSignaling.signals(id) }.getOrDefault(emptyList()).filter { processed.add(it.id) }
                (fresh.filter { it.type != "iceCandidate" } + fresh.filter { it.type == "iceCandidate" }).forEach { handleSignal(id, it) }
                delay(500)
            }
        }
        jobs += scope.launch { while (isActive && callId == id && isBusy) { delay(1000); checkHealth(id) } }
        jobs += scope.launch { while (isActive && callId == id && isBusy) { delay(500); sampleAudioLevels() } }
        jobs += scope.launch { while (isActive && callId == id && isBusy) { delay(2000); adaptVideo() } }
    }

    private suspend fun refreshRoster() {
        val id = callId ?: return
        val (people, ended) = runCatching { GroupSignaling.roster(id) }.getOrNull() ?: return
        roster.clear()
        people.forEach { roster[it.userId] = it }
        val names = Db.profiles(people.map { it.userId })
        people.filter { it.userId != me && it.state in setOf("invited", "ringing", "joined") }.forEach { p ->
            val prof = names[p.userId]
            val old = tiles[p.userId]
            tiles[p.userId] = (old ?: GroupTile(p.userId, prof?.name ?: "Let Talk User", prof?.photoUrl, false, false, false, null))
                .copy(name = prof?.name ?: old?.name ?: "Let Talk User")
        }
        tiles.keys.toList().filter { k -> roster[k]?.state !in setOf("invited", "ringing", "joined") }.forEach { tiles.remove(it); closePeer(it) }
        if (ended && status == GroupStatus.InCall) { message = "Everyone left"; finish() }
        if (status == GroupStatus.Incoming && ended) finish()
    }

    /** Roster-driven connections (spec §3). */
    private suspend fun syncPeers(id: String) {
        val mine = myJoinedAt ?: return
        val joined = roster.values.filter { it.state == "joined" && it.userId != me }
        for (p in joined) {
            if (peers.containsKey(p.userId)) continue
            val theirs = p.joinedAt ?: Instant.EPOCH
            if (mine.isAfter(theirs)) {
                offerTo(p.userId)
            } else {
                val since = waitingSince.getOrPut(p.userId) { System.currentTimeMillis() }
                if (System.currentTimeMillis() - since > 20_000) {
                    message = "Couldn't connect to ${tiles[p.userId]?.name ?: ""}"
                    waitingSince[p.userId] = System.currentTimeMillis()
                }
            }
        }
        // Alone with nobody ringing → the call is over.
        val active = roster.values.count { it.userId != me && it.state in setOf("invited", "ringing", "joined") }
        if (active == 0 && roster.isNotEmpty() && status == GroupStatus.InCall) {
            runCatching { GroupSignaling.setState(id, "left") }
            message = "Everyone left"
            finish()
        }
    }

    private suspend fun handleSignal(id: String, s: GroupSignal) {
        try {
            when (s.type) {
                "offer" -> {
                    val sdp = s.sdp ?: return
                    var peer = peers[s.fromId]
                    if (peer != null && peer.pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                        // Glare: the smaller user id is "impolite" and keeps its own offer.
                        if (me < s.fromId) return
                        closePeer(s.fromId)
                        peer = null
                    }
                    val p = peer ?: createPeer(s.fromId, iOffered = false)
                    setDescription(p.pc, SessionDescription(SessionDescription.Type.OFFER, sdp), local = false)
                    onRemoteSet(p)
                    val answer = createSdp(p.pc, offer = false)
                    setDescription(p.pc, answer, local = true)
                    GroupSignaling.send(id, s.fromId, "answer", sdp = answer.description)
                }
                "answer" -> {
                    val p = peers[s.fromId] ?: return
                    val sdp = s.sdp ?: return
                    if (p.pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
                    setDescription(p.pc, SessionDescription(SessionDescription.Type.ANSWER, sdp), local = false)
                    onRemoteSet(p)
                }
                "iceCandidate" -> {
                    val p = peers[s.fromId] ?: return
                    val c = s.candidate ?: return
                    val idx = s.sdpMLineIndex ?: return
                    val ice = IceCandidate(s.sdpMid?.ifEmpty { null } ?: idx.toString(), idx, c)
                    if (p.hasRemote) p.pc.addIceCandidate(ice) else p.pending += ice
                }
                "bye" -> { closePeer(s.fromId); tiles.remove(s.fromId) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "signal ${s.type} from ${s.fromId} failed", e)
        }
    }

    private fun onRemoteSet(p: Peer) {
        p.hasRemote = true
        p.pending.forEach { p.pc.addIceCandidate(it) }
        p.pending.clear()
    }

    private suspend fun offerTo(userId: String, iceRestart: Boolean = false) {
        val id = callId ?: return
        val p = if (iceRestart) peers[userId] ?: return else (peers[userId] ?: createPeer(userId, iOffered = true))
        if (!iceRestart && p.hasRemote) return
        val offer = createSdp(p.pc, offer = true, iceRestart = iceRestart)
        setDescription(p.pc, offer, local = true)
        GroupSignaling.send(id, userId, "offer", sdp = offer.description)
    }

    // =============================================================== Media

    private suspend fun startMedia(video: Boolean) {
        config = IceServers.configuration()
        val f = CallManager.factory()
        localAudio = f.createAudioTrack("group-audio", f.createAudioSource(MediaConstraints()))
        val source = f.createVideoSource(false)
        videoSource = source
        localVideo = f.createVideoTrack("group-video", source).also { it.setEnabled(video) }
        cameraOn = video
        if (video) startCapture()
        tracksVersion++
    }

    private fun createPeer(userId: String, iOffered: Boolean): Peer {
        val f = CallManager.factory()
        lateinit var peer: Peer
        val pc = f.createPeerConnection(config ?: PeerConnection.RTCConfiguration(emptyList()), object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                scope.launch { onIce(userId, state) }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(c: IceCandidate?) {
                val ice = c ?: return
                val id = callId ?: return
                scope.launch { runCatching { GroupSignaling.send(id, userId, "iceCandidate", candidate = ice.sdp, mLine = ice.sdpMLineIndex, mid = ice.sdpMid) } }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) { channel?.let { scope.launch { useChannel(peer, it) } } }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                scope.launch {
                    when (track) {
                        is VideoTrack -> { peer.remoteVideo = track; tracksVersion++ }
                        is AudioTrack -> peer.remoteAudio = track
                    }
                }
            }
        }) ?: throw IllegalStateException("peer connection")
        peer = Peer(userId, pc, iOffered)
        // Same shape as 1-on-1: audio first, video always present, then the data channel.
        localAudio?.let { peer.senders += pc.addTrack(it, listOf("group")) }
        localVideo?.let { peer.senders += pc.addTrack(it, listOf("group")) }
        if (iOffered) {
            pc.createDataChannel("group", DataChannel.Init().apply { ordered = true })?.let { useChannel(peer, it) }
        }
        peers[userId] = peer
        applyEncodings()
        return peer
    }

    private fun useChannel(peer: Peer, channel: DataChannel) {
        peer.channel = channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (channel.state() == DataChannel.State.OPEN) scope.launch { onChannelOpen(peer) }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                val text = String(bytes, Charsets.UTF_8)
                scope.launch { onPacket(peer.userId, text) }
            }
        })
        if (channel.state() == DataChannel.State.OPEN) scope.launch { onChannelOpen(peer) }
    }

    private fun onChannelOpen(peer: Peer) {
        sendTo(peer, JSONObject().put("type", "video").put("on", if (cameraOn && !audioOnly && !videoPausedForBandwidth) "1" else "0"))
        GroupTranslation.sendLang { sendTo(peer, it) }
    }

    private fun sendTo(peer: Peer, o: JSONObject) {
        val ch = peer.channel ?: return
        if (ch.state() != DataChannel.State.OPEN) return
        ch.send(DataChannel.Buffer(ByteBuffer.wrap(o.toString().toByteArray(Charsets.UTF_8)), false))
    }

    /** Sends a packet to every peer ("send once, translate on receive"). */
    fun broadcast(o: JSONObject) { peers.values.forEach { sendTo(it, o) } }

    private fun onPacket(from: String, text: String) {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (o.optString("type")) {
            "video" -> tiles[from]?.let { tiles[from] = it.copy(videoOn = o.optString("on") == "1") }
            "speaking" -> if (o.optString("on") == "1") activeSpeaker = from
            "lang", "subtitle" -> GroupTranslation.onPacket(from, o)
        }
    }

    private fun onIce(userId: String, state: PeerConnection.IceConnectionState?) {
        val p = peers[userId] ?: return
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                p.connected = true
                p.disconnectedSince = 0
                p.restarts = 0
                tiles[userId]?.let { tiles[userId] = it.copy(connected = true, reconnecting = false) }
                if (status == GroupStatus.InCall) Telecom.setActive()
                // "Add person": once the group link to my 1-on-1 partner is up, end the 1-on-1 call.
                val up = upgrade
                if (up != null && up.peerId == userId) {
                    upgrade = null
                    if (CallManager.call?.id == up.oneToOneCallId) CallManager.hangUp()
                }
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> {
                if (p.disconnectedSince == 0L) p.disconnectedSince = System.currentTimeMillis()
                tiles[userId]?.let { tiles[userId] = it.copy(reconnecting = true) }
            }
            PeerConnection.IceConnectionState.FAILED -> {
                p.disconnectedSince = 1L   // restart right away (checkHealth)
                tiles[userId]?.let { tiles[userId] = it.copy(reconnecting = true) }
            }
            else -> {}
        }
    }

    /** ICE restart (offerer side, 2 tries 5 s apart), "Add person" 15 s timeout. */
    private suspend fun checkHealth(id: String) {
        val now = System.currentTimeMillis()
        for (p in peers.values.toList()) {
            if (p.disconnectedSince == 0L) continue
            val down = now - p.disconnectedSince
            if (p.iOffered && down >= 5_000 && p.restarts < 2) {
                p.restarts++
                p.disconnectedSince = now
                runCatching { offerTo(p.userId, iceRestart = true) }
            } else if (down >= 20_000) {
                closePeer(p.userId)
                if (roster[p.userId]?.state != "joined") tiles.remove(p.userId)
            }
        }
        val up = upgrade
        if (up != null && up.adder && now - up.startedAt > 15_000) {
            upgrade = null
            message = "Couldn't add people right now"
            runCatching { GroupSignaling.setState(id, "left") }
            finish()
        }
    }

    // =============================================================== Speaker highlight + adaptive video

    private fun sampleAudioLevels() {
        for (p in peers.values.toList()) {
            p.pc.getStats { report ->
                var level = 0.0
                for (stat in report.statsMap.values) {
                    if (stat.type == "inbound-rtp" && stat.members["kind"] == "audio") {
                        (stat.members["audioLevel"] as? Number)?.toDouble()?.let { level = maxOf(level, it) }
                    }
                }
                if (level > 0.05) scope.launch { activeSpeaker = p.userId }
            }
        }
    }

    private var lowSince = 0L
    private var goodSince = 0L

    /** Audio first: pause my video when the network can't carry it, resume when it can (spec §7). */
    private fun adaptVideo() {
        if (!cameraOn || audioOnly || peers.isEmpty()) return
        val p = peers.values.firstOrNull { it.connected } ?: return
        p.pc.getStats { report ->
            var available = -1.0
            var limited = false
            for (stat in report.statsMap.values) {
                if (stat.type == "candidate-pair" && stat.members["nominated"] == true) {
                    (stat.members["availableOutgoingBitrate"] as? Number)?.toDouble()?.let { available = it }
                }
                if (stat.type == "outbound-rtp" && stat.members["kind"] == "video" && stat.members["qualityLimitationReason"] == "bandwidth") limited = true
            }
            scope.launch {
                val now = System.currentTimeMillis()
                val bad = (available in 0.0..300_000.0) || limited
                if (bad) {
                    goodSince = 0
                    if (lowSince == 0L) lowSince = now
                    if (!videoPausedForBandwidth && now - lowSince >= 10_000) setVideoSending(false, forBandwidth = true)
                } else {
                    lowSince = 0
                    if (available >= 800_000) {
                        if (goodSince == 0L) goodSince = now
                        if (videoPausedForBandwidth && now - goodSince >= 30_000) setVideoSending(true, forBandwidth = true)
                    } else goodSince = 0
                }
            }
        }
    }

    /** 2 people: 720p/30/1.5 Mbps. 3–4 people: 360p/15/500 kbps (scale from 720p capture). */
    private fun applyEncodings() {
        val people = peers.size + 1
        for (p in peers.values) for (sender in p.senders) {
            runCatching {
                val params = sender.parameters
                val isVideo = p.senders.indexOf(sender) == 1   // audio sender first, video second
                for (e in params.encodings) {
                    if (isVideo) {
                        e.maxBitrateBps = if (people <= 2) 1_500_000 else 500_000
                        e.maxFramerate = if (people <= 2) 30 else 15
                        e.scaleResolutionDownBy = if (people <= 2) 1.0 else 2.0
                        e.bitratePriority = 1.0
                    } else {
                        e.bitratePriority = 4.0   // audio first
                    }
                }
                sender.setParameters(params)
            }
        }
    }

    private fun setVideoSending(on: Boolean, forBandwidth: Boolean) {
        if (forBandwidth) videoPausedForBandwidth = !on
        val track = if (on && cameraOn && !audioOnly) localVideo else null
        for (p in peers.values) {
            p.senders.getOrNull(1)?.setTrack(track, false)
        }
        broadcast(JSONObject().put("type", "video").put("on", if (track != null) "1" else "0"))
    }

    // =============================================================== Controls

    fun toggleMute() {
        muted = !muted
        localAudio?.setEnabled(!muted)
        GroupTranslation.applyMute(muted)
    }

    fun toggleCamera() {
        cameraOn = !cameraOn
        localVideo?.setEnabled(cameraOn)
        if (cameraOn) startCapture() else stopCapture()
        setVideoSending(cameraOn, forBandwidth = false)
        tracksVersion++
    }

    fun toggleAudioOnly() {
        audioOnly = !audioOnly
        setVideoSending(!audioOnly, forBandwidth = false)
    }

    var speakerOn by mutableStateOf(false)
        private set

    @Suppress("DEPRECATION")
    fun setSpeaker(on: Boolean) {
        speakerOn = on
        if (Demo.on) return
        if (Telecom.setSpeaker(on)) return
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.isSpeakerphoneOn = on
    }

    /** Ducks one speaker's real voice while their translation plays (others stay at 100 %). */
    fun setVolume(userId: String, volume: Double) { runCatching { peers[userId]?.remoteAudio?.setVolume(volume) } }

    fun remoteVideo(userId: String): VideoTrack? = peers[userId]?.remoteVideo
    fun addRemoteSink(userId: String, sink: VideoSink) { peers[userId]?.remoteVideo?.addSink(sink) }
    fun removeRemoteSink(userId: String, sink: VideoSink) { runCatching { peers[userId]?.remoteVideo?.removeSink(sink) } }

    fun setSubtitle(userId: String, text: String?) {
        tiles[userId]?.let { tiles[userId] = it.copy(subtitle = text) }
    }

    private fun startCapture() {
        if (capturing) return
        val source = videoSource ?: return
        runCatching {
            if (capturer == null) {
                val e = Camera2Enumerator(appContext)
                val name = e.deviceNames.firstOrNull { e.isFrontFacing(it) } ?: e.deviceNames.firstOrNull() ?: return
                val cam = e.createCapturer(name, null)
                val helper = SurfaceTextureHelper.create("LetTalkGroupCapture", CallManager.eglBase.eglBaseContext)
                cam.initialize(helper, appContext, source.capturerObserver)
                capturer = cam; textureHelper = helper
            }
            capturer?.startCapture(1280, 720, 30)
            capturing = true
        }
    }

    private fun stopCapture() {
        if (!capturing) return
        runCatching { capturer?.stopCapture() }
        capturing = false
    }

    // =============================================================== SDP helpers

    private suspend fun createSdp(pc: PeerConnection, offer: Boolean, iceRestart: Boolean = false): SessionDescription =
        suspendCancellableCoroutine { cont ->
            val c = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                if (iceRestart) mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
            val o = object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) { if (cont.isActive) cont.resume(sdp) }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String?) { if (cont.isActive) cont.resumeWithException(Exception(error)) }
                override fun onSetFailure(error: String?) {}
            }
            if (offer) pc.createOffer(o, c) else pc.createAnswer(o, c)
        }

    private suspend fun setDescription(pc: PeerConnection, sdp: SessionDescription, local: Boolean): Unit =
        suspendCancellableCoroutine { cont ->
            val o = object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() { if (cont.isActive) cont.resume(Unit) }
                override fun onCreateFailure(error: String?) {}
                override fun onSetFailure(error: String?) { if (cont.isActive) cont.resumeWithException(Exception(error)) }
            }
            if (local) pc.setLocalDescription(o, sdp) else pc.setRemoteDescription(o, sdp)
        }

    // =============================================================== Teardown

    private fun closePeer(userId: String) {
        val p = peers.remove(userId) ?: return
        runCatching { p.channel?.unregisterObserver(); p.channel?.close() }
        runCatching { p.pc.close() }
        runCatching { p.pc.dispose() }
        tracksVersion++
        applyEncodings()
    }

    private fun stopRinging() {
        IncomingCallNotifier.cancel()
        runCatching { ringtone?.stop() }
        ringtone = null
    }

    private fun reset() {
        jobs.forEach { it.cancel() }; jobs.clear()
        peers.keys.toList().forEach { closePeer(it) }
        tiles.clear(); roster.clear(); processed.clear(); waitingSince.clear()
        activeSpeaker = null; muted = false; audioOnly = false; videoPausedForBandwidth = false
        myJoinedAt = null; upgrade = null; message = null
    }

    private suspend fun finish() {
        stopRinging()
        GroupTranslation.stop()
        jobs.forEach { it.cancel() }; jobs.clear()
        peers.keys.toList().forEach { closePeer(it) }
        stopCapture()
        runCatching { capturer?.dispose() }; capturer = null
        runCatching { textureHelper?.dispose() }; textureHelper = null
        runCatching { videoSource?.dispose() }; videoSource = null
        localAudio = null; localVideo = null
        Telecom.ended()
        if (!CallManager.isBusy) CallService.stop(appContext)
        status = GroupStatus.Ended
        delay(1200)
        if (status == GroupStatus.Ended) {
            status = GroupStatus.Idle
            callId = null
            tiles.clear()
            cameraOn = false
        }
    }

    private fun groupError(e: Throwable): String {
        val text = e.message.orEmpty()
        return when {
            text.contains("GROUP_FULL") -> "A group call can have up to 4 people."
            text.contains("GROUP_ENDED") -> "That group call has ended."
            text.contains("GROUP_BLOCKED") -> "That person can't be added."
            text.contains("GROUP_NO_INVITEES") -> "Pick at least one person."
            else -> "Couldn't start the group call. Please try again."
        }
    }

    // =============================================================== Demo mode (no server)

    private fun demoStart(invitees: List<String>, video: Boolean) {
        scope.launch {
            reset()
            callId = "demo-group"
            kind = if (video) "video" else "audio"
            hostName = AppState.profile?.name ?: ""
            status = GroupStatus.InCall
            cameraOn = false
            val people = Db.profiles(invitees)
            invitees.take(MAX - 1).forEach { id ->
                val p = people[id.lowercase()]
                tiles[id.lowercase()] = GroupTile(id.lowercase(), p?.name ?: "Let Talk User", null, connected = false, videoOn = false, muted = false, subtitle = null)
            }
            delay(1500)
            tiles.keys.toList().forEachIndexed { i, id ->
                tiles[id] = tiles[id]!!.copy(connected = true, muted = i == 2)
            }
            delay(800)
            val first = tiles.keys.firstOrNull() ?: return@launch
            activeSpeaker = first
            GroupTranslation.demoLine(first, "Hi everyone, can you all hear me?")
            tiles.keys.drop(1).firstOrNull()?.let { GroupTranslation.demoLine(it, "Yes, loud and clear!") }
        }
    }

    private fun demoAdd(userId: String) {
        val p = Db.cachedProfile(userId)
        tiles[userId.lowercase()] = GroupTile(userId.lowercase(), p?.name ?: "Let Talk User", null, connected = true, videoOn = false, muted = false, subtitle = null)
    }
}
