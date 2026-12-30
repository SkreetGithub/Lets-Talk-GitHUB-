package com.upappllc.lettalk.group

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallService
import com.upappllc.lettalk.call.IncomingCallNotifier
import com.upappllc.lettalk.call.Ringer
import com.upappllc.lettalk.call.Telecom
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.ui.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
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
    /** An invite nobody answered (phone off, app never saw it) stops counting after this. */
    private const val RING_MS = 50_000L
    /** Someone who dropped out without leaving (battery, crash) stops counting after this. */
    private const val GONE_MS = 45_000L

    /** Supabase in the app; an in-memory server in the emulator tests. */
    @VisibleForTesting
    internal var server: GroupServer = GroupSignaling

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
    /** A line on the call screen. */
    var message by mutableStateOf<String?>(null)
    /** Why a group call couldn't start: shown as an alert once the call screen is gone. */
    var problem by mutableStateOf<String?>(null)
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
        var everUp = false
        /** The other side's SDP session: a different one means they started over with a new connection. */
        var remoteSession: String? = null
        /** My candidates wait here until my offer/answer is on the server (they'd be lost if they got there first). */
        var sdpSent = false
        /** My offer is being written: an offer from them has to wait that moment, or the two get mixed up in one connection. */
        var makingOffer = false
        val outbox = mutableListOf<IceCandidate>()
        val createdAt = System.currentTimeMillis()
        var disconnectedSince = 0L
        var failed = false
        var restarts = 0
        var lastTry = createdAt
        var videoOn = false
        var muted = false
        val senders = mutableListOf<RtpSender>()
    }

    private val peers = mutableMapOf<String, Peer>()
    private val processed = mutableSetOf<String>()
    private val announced = mutableSetOf<String>()
    private val roster = mutableMapOf<String, GroupParticipant>()
    private val names = mutableMapOf<String, Profile>()
    /** Since when each joined person hasn't been connected to me. */
    private val downSince = mutableMapOf<String, Long>()
    private val ringingSince = mutableMapOf<String, Pair<Instant?, Long>>()
    /** They said "bye" for this stay in the call (the roster can lag behind for a second). */
    private val saidBye = mutableMapOf<String, Instant?>()
    private val earlyCandidates = mutableMapOf<String, MutableList<IceCandidate>>()
    private var lastSignalAt: Instant? = null
    private var lastServerOk = 0L
    /** Goes up whenever a call starts or ends, so slow answers for an old call are ignored. */
    private var session = 0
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
    private var upgrade: UpgradeState? = null

    /** "Add person" from a 1-on-1 call: the pair moves into a new group call (spec §6). */
    private data class UpgradeState(val oneToOneCallId: String, val peerId: String, val adder: Boolean, val startedAt: Long)

    fun init(context: Context) { appContext = context.applicationContext }

    private val me: String get() = server.myId ?: ""

    /**
     * When I came in this time (server time). While it rings again after I left, the list still shows my first time: with that one,
     * everything said before I left would run once more, and I'd answer an offer nobody waits for ("Connecting..." for half a minute).
     */
    private val myJoin: Instant? get() = roster[me]?.takeIf { it.state == "joined" }?.joinedAt

    // =============================================================== Incoming

    fun startWatchingIncoming() {
        if (!GroupFlag.enabled || Demo.on || incomingJob?.isActive == true) return
        incomingJob = scope.launch {
            while (isActive) {
                val talking = isBusy || CallManager.isBusy
                if (server.myId != null && !Demo.on) {
                    runCatching { server.incoming() }.getOrNull()?.forEach { if (talking) noteWaiting(it) else ring(it) }
                    settleWaiting()
                }
                delay(if (talking) 4000 else 1500)
            }
        }
    }

    /** Rings once per invitation, unless the person is blocked or I'm in another call. */
    private suspend fun ring(invite: GroupInvite) {
        val key = invite.key
        if (key in announced || isBusy || CallManager.isBusy) return
        announced += key
        if (!AppState.allowCalls || server.isBlocked(invite.inviterId)) {
            runCatching { server.setState(invite.callId, "declined") }
            return
        }
        val name = profile(invite.hostId)?.name ?: "Let Talk"
        // Another call may have started while we asked for the name: ring later.
        if (isBusy || CallManager.isBusy) { announced -= key; return }
        showIncoming(invite.callId, name, invite.kind)
    }

    private val GroupInvite.key get() = "$callId@$invitedAt"

    /** Group calls I'm invited to while I'm in another call, and since when (this phone's clock): they ring if my call ends in time. */
    private val waiting = linkedMapOf<String, Pair<GroupInvite, Long>>()

    private fun noteWaiting(invite: GroupInvite) {
        if (invite.key in announced || !AppState.allowCalls || invite.callId == callId) return
        if (waiting[invite.callId]?.first?.key != invite.key) waiting[invite.callId] = invite to SystemClock.elapsedRealtime()
    }

    /**
     * The invitation ran out, or everybody left, while I was talking: that is a missed call. The server hears it too,
     * because it only lets people be invited again who declined, left or missed.
     */
    private suspend fun settleWaiting() {
        for ((invite, since) in waiting.values.toList()) {
            val id = invite.callId
            // It did ring after all, or it is the call I'm in ("Add person" moves a 1-on-1 call into a group call).
            if (invite.key in announced || (isBusy && id == callId)) { waiting -= id; continue }
            val (people, ended) = runCatching { server.roster(id) }.getOrNull() ?: continue
            val mine = people.firstOrNull { it.userId == me }?.state
            // Joined, declined or left: "Add person", or another device of mine.
            if (mine !in setOf("invited", "ringing", "missed")) { waiting -= id; continue }
            val ringing = mine != "missed" && !ended && people.any { it.state == "joined" }
            if (ringing && SystemClock.elapsedRealtime() - since < RING_MS) continue
            val blocked = runCatching { server.isBlocked(invite.inviterId) }.getOrNull() ?: continue
            val name = profile(invite.hostId)?.name ?: "Let Talk"
            if (isBusy && id == callId) { waiting -= id; continue }      // moved into it while we asked
            waiting -= id
            announced += invite.key
            if (mine != "missed") runCatching { server.setState(id, "missed") }
            if (!blocked) IncomingCallNotifier.missed(name, invite.kind == "video", "group:$id")
        }
    }

    fun stopWatchingIncoming() { incomingJob?.cancel(); incomingJob = null; waiting.clear() }

    private suspend fun profile(id: String): Profile? {
        names[id]?.let { return it }
        runCatching { server.profiles(listOf(id)) }.getOrNull()?.let { names.putAll(it) }
        return names[id]
    }

    private fun showIncoming(id: String, host: String, k: String) {
        reset()
        callId = id
        kind = k
        hostName = host
        status = GroupStatus.Incoming
        Ringer.start(appContext)
        IncomingCallNotifier.show(hostName, k == "video", "group:$id")
        Telecom.reportIncoming("group:$id", hostName, k == "video")
        jobs += scope.launch {
            delay(45_000)
            if (status == GroupStatus.Incoming && callId == id) {
                scope.launch { runCatching { server.setState(id, "missed") } }
                noteMissed(id)
                finish()
            }
        }
        jobs += scope.launch {
            runCatching { server.setState(id, "ringing") }
            while (isActive && status == GroupStatus.Incoming) { refreshRoster(); delay(1500) }
        }
    }

    private fun noteMissed(id: String) = IncomingCallNotifier.missed(hostName, kind == "video", "group:$id")

    fun accept(video: Boolean) {
        val id = callId ?: return
        if (status != GroupStatus.Incoming) return
        stopRinging()
        status = GroupStatus.Joining     // at once: a second tap must not join twice
        val s = session
        scope.launch { join(id, video, s) }
    }

    fun decline() {
        val id = callId ?: return
        if (status != GroupStatus.Incoming) return
        scope.launch { runCatching { server.setState(id, "declined") } }
        finish()
    }

    // =============================================================== Start / join

    /** "New group call" from Contacts: me + 1–3 people. */
    fun startNew(invitees: List<String>, video: Boolean, fromCallId: String? = null) {
        if (isBusy || CallManager.isBusy) { problem = "You're already in a call."; return }
        if (Demo.on) { demoStart(invitees, video); return }
        reset()
        status = GroupStatus.Joining
        kind = if (video) "video" else "audio"
        hostName = AppState.profile?.name ?: ""
        val s = session
        scope.launch { host(invitees, video, fromCallId, s) { groupError(it) } }
    }

    /** Creates the call on the server and goes in (the host is joined on create). */
    private suspend fun host(invitees: List<String>, video: Boolean, fromCallId: String?, s: Int, onCreated: (String) -> Unit = {}, explain: (Throwable) -> String) {
        try {
            val id = server.create(invitees.take(MAX - 1), kind, fromCallId)
            if (s != session) { tellServerILeft(id, emptyList()); return }    // hung up meanwhile
            callId = id
            onCreated(id)
            goIn(id, video, s)
        } catch (e: Exception) {
            Log.w(TAG, "create failed", e)
            if (s != session) return
            callId?.let { tellServerILeft(it, emptyList()) }
            problem = explain(e)
            finish()
        }
    }

    private suspend fun join(id: String, video: Boolean, s: Int) {
        status = GroupStatus.Joining
        var joined = false
        try {
            val result = server.setState(id, "joined")
            joined = true
            if (s != session) { tellServerILeft(id, emptyList()); return }
            if (result == "ended") { problem = "That group call has ended."; finish(); return }
            goIn(id, video, s)
        } catch (e: Exception) {
            Log.w(TAG, "join failed", e)
            if (joined) tellServerILeft(id, emptyList())     // never stay behind as a ghost
            if (s != session) return
            problem = groupError(e)
            finish()
        }
    }

    /** I'm joined on the server: microphone, camera, then connect to people (newest joiner offers, spec §3). */
    private suspend fun goIn(id: String, video: Boolean, s: Int) {
        val ice = server.iceConfiguration()
        if (s != session) return      // leave() already told the server
        config = ice
        startMedia(video)
        status = GroupStatus.InCall
        startLoops(id)
    }

    /** Invite one more person (max 4 in the call). */
    fun addPerson(userId: String) {
        val id = callId ?: return
        if (Demo.on) { demoAdd(userId); return }
        scope.launch {
            runCatching { server.invite(id, userId) }.onFailure { say(groupError(it)) }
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
            val supported = server.supported(listOf(one.otherId, newPersonId))
            val missing = listOf(one.otherId to one.otherName, newPersonId to newPersonName).firstOrNull { it.first.lowercase() !in supported }
            if (missing != null) {
                problem = t("%s needs the latest Let Talk to join group calls.", missing.second)
                return@launch
            }
            if (isBusy || CallManager.call?.id != one.id) return@launch
            reset()
            status = GroupStatus.Joining
            kind = if (CallManager.videoOn) "video" else "audio"
            hostName = AppState.profile?.name ?: ""
            host(listOf(one.otherId, newPersonId), CallManager.videoOn, one.id, session, onCreated = { id ->
                upgrade = UpgradeState(one.id, one.otherId.lowercase(), adder = true, startedAt = System.currentTimeMillis())
                CallManager.sendData(JSONObject().put("type", "group").put("call_id", id).toString())
            }) { "Couldn't add people right now" }
        }
    }

    /** The other person in my 1-on-1 call moved us into a group call: join without ringing. */
    fun joinFromUpgrade(groupCallId: String) {
        if (isBusy) return
        val one = CallManager.call ?: return
        reset()
        callId = groupCallId
        status = GroupStatus.Joining
        upgrade = UpgradeState(one.id, one.otherId.lowercase(), adder = false, startedAt = System.currentTimeMillis())
        val s = session
        scope.launch { join(groupCallId, CallManager.videoOn, s) }
    }

    // =============================================================== Leave

    /** Hangs up at once; the others are told in the background, even if the internet is slow or gone. */
    fun leave() {
        val id = callId
        if (!Demo.on && id != null && isBusy) tellServerILeft(id, peers.keys.toList())
        finish()
    }

    private fun tellServerILeft(id: String, to: List<String>) {
        scope.launch {
            to.map { launch { runCatching { server.send(id, it, "bye") } } }.joinAll()
            repeat(6) {
                if (callId == id && isBusy) return@launch     // I'm back in the same call
                if (runCatching { server.setState(id, "left") }.isSuccess) return@launch
                delay(3000)
            }
        }
    }

    private fun say(text: String) {
        message = text
        scope.launch { delay(6000); if (message == text && isBusy) message = null }
    }

    // =============================================================== Loops (roster, signals, stats)

    private fun startLoops(id: String) {
        CallService.start(appContext, "Let Talk")
        setSpeaker(kind == "video" || AppState.speakerMode)
        GroupTranslation.start()
        lastServerOk = System.currentTimeMillis()
        jobs += scope.launch { while (isActive && callId == id && isBusy) { if (refreshRoster()) syncPeers(); delay(1500) } }
        jobs += scope.launch {
            while (isActive && callId == id && isBusy) {
                // Only signals from this stay in the call: after leaving and coming back, old ones must not run again.
                val since = lastSignalAt?.minusSeconds(10)?.let { maxOf(it, myJoin ?: it) } ?: myJoin
                if (since != null) {
                    val fresh = runCatching { server.signals(id, since) }.getOrDefault(emptyList()).filter { processed.add(it.id) }
                    fresh.mapNotNull { it.createdAt }.maxOrNull()?.let { lastSignalAt = it }
                    val main = fresh.filter { it.type != "iceCandidate" }
                    // After a gap several offers can wait here: only the last one from each person still counts.
                    val lastOffer = main.filter { it.type == "offer" }.associate { it.fromId to it.id }
                    (main.filter { it.type != "offer" || lastOffer[it.fromId] == it.id } + fresh.filter { it.type == "iceCandidate" })
                        .forEach { handleSignal(id, it) }
                }
                delay(if (since == null) 100 else 500)
            }
        }
        jobs += scope.launch { while (isActive && callId == id && isBusy) { delay(1000); checkHealth(id) } }
        jobs += scope.launch { while (isActive && callId == id && isBusy) { delay(500); sampleAudioLevels() } }
        jobs += scope.launch { while (isActive && callId == id && isBusy) { delay(2000); adaptVideo() } }
    }

    /** Does this person still count: in the call, or being rung for less than 50 s. */
    private fun counts(p: GroupParticipant): Boolean = when (p.state) {
        "joined" -> !(saidBye.containsKey(p.userId) && saidBye[p.userId] == p.joinedAt) &&
            System.currentTimeMillis() - (downSince[p.userId] ?: Long.MAX_VALUE) < GONE_MS
        "invited", "ringing" -> {
            val seen = ringingSince[p.userId]?.takeIf { it.first == p.invitedAt }
                ?: (p.invitedAt to System.currentTimeMillis()).also { ringingSince[p.userId] = it }
            System.currentTimeMillis() - seen.second < RING_MS
        }
        else -> false
    }

    /** False when the server couldn't be reached (or the call is over). */
    private suspend fun refreshRoster(): Boolean {
        val id = callId ?: return false
        val s = session
        val (people, ended) = runCatching { server.roster(id) }.getOrNull() ?: return false
        if (s != session) return false
        val unknown = people.map { it.userId }.filter { it !in names }
        if (unknown.isNotEmpty()) runCatching { server.profiles(unknown) }.getOrNull()?.let { names.putAll(it) }
        if (s != session) return false
        val now = System.currentTimeMillis()
        if (now - lastServerOk > 6_000) {
            // My own internet was gone: that wasn't the others' fault, so their clocks start again.
            downSince.keys.toList().forEach { downSince[it] = now }
            peers.values.forEach { it.restarts = 0; it.lastTry = 0 }
        }
        lastServerOk = now
        roster.clear()
        people.forEach { roster[it.userId] = it }
        for (p in people) {
            if (p.userId == me) continue
            if (p.state == "joined" && peers[p.userId]?.connected != true) downSince.getOrPut(p.userId) { now }
            if (p.state != "joined") {
                downSince.remove(p.userId)
                // A link younger than this list can be from someone who joined while the list was on its way.
                if (now - (peers[p.userId]?.createdAt ?: now) > 4_000) closePeer(p.userId)
            }
            if (counts(p)) updateTile(p.userId) else tiles.remove(p.userId)
        }
        if (status == GroupStatus.Incoming && !ended && people.none { it.state == "joined" }) {
            // The caller gave up: don't ring for an empty call.
            scope.launch { runCatching { server.setState(id, "missed") } }
            noteMissed(id)
            finish()
            return false
        }
        if (status == GroupStatus.Incoming && (ended || roster[me]?.state == "joined")) {   // over, or answered on another device
            if (roster[me]?.state in setOf("invited", "ringing", "missed")) noteMissed(id)
            finish()
            return false
        }
        if (ended && status == GroupStatus.InCall) {
            message = "Everyone left"
            tellServerILeft(id, emptyList())     // the server's list shouldn't show me as still in it
            finish()
            return false
        }
        return true
    }

    /** One tile from what we know: name, connection, their camera and mute. */
    private fun updateTile(userId: String) {
        val prof = names[userId]
        val p = peers[userId]
        val old = tiles[userId]
        val joined = roster[userId]?.state == "joined"
        tiles[userId] = GroupTile(
            userId, prof?.name ?: old?.name ?: "Let Talk User", prof?.photoUrl, connected = p?.connected == true,
            videoOn = p?.videoOn == true, muted = p?.muted == true, subtitle = old?.subtitle,
            reconnecting = (joined || p != null) && (p?.connected != true || p.disconnectedSince != 0L),
        )
    }

    /** Roster-driven connections (spec §3). Server times only: the phone's own clock can be wrong. */
    private suspend fun syncPeers() {
        val mine = myJoin ?: return
        for (p in roster.values.toList()) {
            if (p.userId == me || p.state != "joined" || peers.containsKey(p.userId)) continue
            if (saidBye.containsKey(p.userId) && saidBye[p.userId] == p.joinedAt) continue
            val theirs = p.joinedAt ?: Instant.EPOCH
            if (mine.isAfter(theirs) || (mine == theirs && me < p.userId)) offerTo(p.userId)
            else if (System.currentTimeMillis() - (downSince[p.userId] ?: Long.MAX_VALUE) in 20_000..22_000) say(t("Couldn't connect to %s", names[p.userId]?.name ?: ""))
        }
        // Alone with nobody ringing → the call is over.
        if (status == GroupStatus.InCall && roster.isNotEmpty() && roster.values.none { it.userId != me && counts(it) }) {
            message = "Everyone left"
            callId?.let { tellServerILeft(it, emptyList()) }
            finish()
        }
    }

    private suspend fun handleSignal(id: String, s: GroupSignal) {
        try {
            when (s.type) {
                "offer" -> {
                    val sdp = s.sdp ?: return
                    saidBye.remove(s.fromId)       // a "bye" before this only ended their old connection
                    val theirSession = sdpSession(sdp)
                    while (peers[s.fromId]?.makingOffer == true) delay(20)
                    if (callId != id || !isBusy) return
                    var peer = peers[s.fromId]
                    if (peer != null && !peer.hasRemote && peer.pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                        // Glare: the smaller user id is "impolite" and keeps its own offer.
                        if (me < s.fromId) return
                        closePeer(s.fromId)
                        peer = null
                    } else if (peer != null && peer.hasRemote && (peer.remoteSession != theirSession || peer.pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER)) {
                        // They started over (app restarted, or gave up on the old link): so do we.
                        closePeer(s.fromId)
                        peer = null
                    }
                    val p = peer ?: createPeer(s.fromId, iOffered = false)
                    p.sdpSent = false
                    setDescription(p.pc, SessionDescription(SessionDescription.Type.OFFER, sdp), local = false)
                    onRemoteSet(p, theirSession)
                    val answer = createSdp(p.pc, offer = false)
                    setDescription(p.pc, answer, local = true)
                    if (sendReliably(id, s.fromId, "answer", sdp = answer.description)) flushCandidates(id, p)
                }
                "answer" -> {
                    val p = peers[s.fromId] ?: return
                    val sdp = s.sdp ?: return
                    if (p.pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
                    setDescription(p.pc, SessionDescription(SessionDescription.Type.ANSWER, sdp), local = false)
                    onRemoteSet(p, sdpSession(sdp))
                }
                "iceCandidate" -> {
                    val c = s.candidate ?: return
                    val idx = s.sdpMLineIndex ?: return
                    val ice = IceCandidate(s.sdpMid?.ifEmpty { null } ?: idx.toString(), idx, c)
                    val p = peers[s.fromId]
                    if (p == null) earlyCandidates.getOrPut(s.fromId) { mutableListOf() } += ice    // their offer is still on its way
                    else if (p.hasRemote) p.pc.addIceCandidate(ice) else p.pending += ice
                }
                "bye" -> {
                    saidBye[s.fromId] = roster[s.fromId]?.joinedAt
                    closePeer(s.fromId)
                    tiles.remove(s.fromId)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "signal ${s.type} from ${s.fromId} failed", e)
        }
    }

    /** The number in "o=- 4611731400430051336 2 IN IP4 …": stays the same for the life of one connection. */
    private fun sdpSession(sdp: String): String? = Regex("(?m)^o=\\S+ (\\S+)").find(sdp)?.groupValues?.get(1)

    private fun onRemoteSet(p: Peer, theirSession: String?) {
        p.hasRemote = true
        p.remoteSession = theirSession
        (p.pending + earlyCandidates.remove(p.userId).orEmpty()).forEach { p.pc.addIceCandidate(it) }
        p.pending.clear()
    }

    /** A dropped request must not cost the connection: up to 3 tries. */
    private suspend fun sendReliably(id: String, to: String, type: String, sdp: String? = null, ice: IceCandidate? = null): Boolean {
        repeat(3) {
            if (runCatching { server.send(id, to, type, sdp, ice?.sdp, ice?.sdpMLineIndex, ice?.sdpMid) }.isSuccess) return true
            delay(700L * (it + 1))
            if (callId != id || !isBusy) return false
        }
        return false
    }

    private fun flushCandidates(id: String, p: Peer) {
        p.sdpSent = true
        val waiting = p.outbox.toList()
        p.outbox.clear()
        waiting.forEach { c -> scope.launch { sendReliably(id, p.userId, "iceCandidate", ice = c) } }
    }

    /** True when the offer reached the server. */
    private suspend fun offerTo(userId: String, iceRestart: Boolean = false): Boolean {
        val id = callId ?: return false
        return try {
            val p = if (iceRestart) peers[userId] ?: return false else peers[userId] ?: createPeer(userId, iOffered = true)
            if (!iceRestart && p.hasRemote) return false
            p.sdpSent = false
            p.lastTry = System.currentTimeMillis()
            p.makingOffer = true
            val offer = try {
                createSdp(p.pc, offer = true, iceRestart = iceRestart).also { setDescription(p.pc, it, local = true) }
            } finally { p.makingOffer = false }
            sendReliably(id, userId, "offer", sdp = offer.description).also { if (it) flushCandidates(id, p) }
        } catch (e: Exception) {
            Log.w(TAG, "offer to $userId failed", e)
            false
        }
    }

    // =============================================================== Media

    private fun startMedia(video: Boolean) {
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
                scope.launch { onIce(peer, state) }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(c: IceCandidate?) {
                val ice = c ?: return
                scope.launch {
                    val id = callId ?: return@launch
                    if (peers[userId] !== peer) return@launch
                    if (peer.sdpSent) sendReliably(id, userId, "iceCandidate", ice = ice) else peer.outbox += ice
                }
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
        GroupTranslation.newConnection(userId)
        applyEncodings()
        // "Audio only" and a camera that is off also count for someone who joins later.
        if (!sendingVideo) runCatching { peer.senders.getOrNull(1)?.setTrack(null, false) }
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
                scope.launch { if (peers[peer.userId] === peer) onPacket(peer, text) }
            }
        })
        if (channel.state() == DataChannel.State.OPEN) scope.launch { onChannelOpen(peer) }
    }

    private fun onChannelOpen(peer: Peer) {
        sendTo(peer, JSONObject().put("type", "video").put("on", if (sendingVideo) "1" else "0"))
        sendTo(peer, mutePacket())
        GroupTranslation.sendLang { sendTo(peer, it) }
    }

    private fun sendTo(peer: Peer, o: JSONObject) {
        val ch = peer.channel ?: return
        if (ch.state() != DataChannel.State.OPEN) return
        ch.send(DataChannel.Buffer(ByteBuffer.wrap(o.toString().toByteArray(Charsets.UTF_8)), false))
    }

    /** Sends a packet to every peer ("send once, translate on receive"). */
    fun broadcast(o: JSONObject) { peers.values.forEach { sendTo(it, o) } }

    /** Lets the others show the "muted" icon. Not in the shared spec yet; other apps ignore types they don't know. */
    private fun mutePacket() = JSONObject().put("type", "mute").put("on", if (muted) "1" else "0")

    private fun onPacket(peer: Peer, text: String) {
        val from = peer.userId
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (o.optString("type")) {
            "video" -> { peer.videoOn = o.optString("on") == "1"; updateTile(from) }
            "mute" -> { peer.muted = o.optString("on") == "1"; updateTile(from) }
            "speaking" -> if (o.optString("on") == "1") activeSpeaker = from
            "lang", "subtitle" -> GroupTranslation.onPacket(from, o)
        }
    }

    private fun onIce(p: Peer, state: PeerConnection.IceConnectionState?) {
        val userId = p.userId
        if (peers[userId] !== p) return      // a late word from a connection we already replaced
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                if (!p.connected) Log.i(TAG, "connected to $userId, my offer: ${p.iOffered}, after ${System.currentTimeMillis() - p.createdAt} ms")
                p.connected = true
                p.everUp = true
                p.disconnectedSince = 0
                p.failed = false
                p.restarts = 0
                downSince.remove(userId)
                updateTile(userId)
                if (status == GroupStatus.InCall) Telecom.setActive()
                // "Add person": once the group link to my 1-on-1 partner is up, end the 1-on-1 call.
                val up = upgrade
                if (up != null && up.peerId == userId) {
                    upgrade = null
                    if (CallManager.call?.id == up.oneToOneCallId) CallManager.hangUp()
                }
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> {
                lost(p)
            }
            PeerConnection.IceConnectionState.FAILED -> {
                p.failed = true            // restart right away (checkHealth)
                lost(p)
            }
            else -> {}
        }
    }

    private fun lost(p: Peer) {
        val now = System.currentTimeMillis()
        if (p.disconnectedSince == 0L) p.disconnectedSince = now
        downSince.getOrPut(p.userId) { now }
        if (tiles.containsKey(p.userId)) updateTile(p.userId)
    }

    /**
     * Lost links (offerer side): 2 ICE restarts 5 s apart (none if it never came up), then a brand-new connection, again and again until
     * the person counts as gone. The other side keeps its end and waits. Nothing is used up while my own
     * internet is down. Also "Add person"'s 15 s timeout.
     */
    private suspend fun checkHealth(id: String) {
        val now = System.currentTimeMillis()
        val online = now - lastServerOk < 6_000
        if (online) for (p in peers.values.toList()) {
            if (!p.connected && p.disconnectedSince == 0L && now - p.createdAt > 10_000) lost(p)     // never came up
            if (p.disconnectedSince == 0L || !p.iOffered || peers[p.userId] !== p) continue
            if (now - p.lastTry < 5_000 || (!p.failed && now - p.disconnectedSince < 5_000)) continue
            if (p.everUp && p.hasRemote && p.restarts < 2) {
                Log.i(TAG, "restarting the link to ${p.userId}")
                if (offerTo(p.userId, iceRestart = true)) p.restarts++
            } else if (now - p.lastTry >= 10_000) {
                // "bye" first: the other side may still hold its half of the old connection (the desktop does), and a new offer for that one leads nowhere.
                Log.i(TAG, "a new connection to ${p.userId}, was up before: ${p.everUp}")
                runCatching { server.send(id, p.userId, "bye") }
                if (callId != id || !isBusy || peers[p.userId] !== p) continue
                closePeer(p.userId)
                offerTo(p.userId)
            }
        }
        val up = upgrade
        if (up != null && up.adder && now - up.startedAt > 15_000) {
            upgrade = null
            problem = "Couldn't add people right now"
            tellServerILeft(id, peers.keys.toList())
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
                    if (!videoPausedForBandwidth && now - lowSince >= 10_000) { videoPausedForBandwidth = true; applyVideoSending() }
                } else {
                    lowSince = 0
                    if (available >= 800_000) {
                        if (goodSince == 0L) goodSince = now
                        if (videoPausedForBandwidth && now - goodSince >= 30_000) { videoPausedForBandwidth = false; applyVideoSending() }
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

    /** My camera is on, I didn't choose "Audio only", and the network can carry it. */
    private val sendingVideo: Boolean get() = cameraOn && !audioOnly && !videoPausedForBandwidth

    private fun applyVideoSending() {
        val track = if (sendingVideo) localVideo else null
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
        broadcast(mutePacket())
    }

    /** Muted or unmuted from a headset or the car. */
    fun onSystemMute(value: Boolean) { if (value != muted) toggleMute() }
    fun onSystemAudioRoute(speaker: Boolean) { speakerOn = speaker }

    /** What really goes to one person right now: (microphone on, camera on). */
    @VisibleForTesting
    internal fun sendingTo(userId: String): Pair<Boolean, Boolean>? = peers[userId]?.let { p ->
        Pair(p.senders.getOrNull(0)?.track()?.enabled() == true, p.senders.getOrNull(1)?.track()?.enabled() == true)
    }

    fun toggleCamera() {
        cameraOn = !cameraOn
        localVideo?.setEnabled(cameraOn)
        if (cameraOn) startCapture() else stopCapture()
        videoPausedForBandwidth = false
        applyVideoSending()
        tracksVersion++
    }

    fun toggleAudioOnly() {
        audioOnly = !audioOnly
        applyVideoSending()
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
        if (tiles.containsKey(userId)) updateTile(userId)
        runCatching { p.channel?.unregisterObserver(); p.channel?.close() }
        runCatching { p.pc.close() }
        runCatching { p.pc.dispose() }
        tracksVersion++
        applyEncodings()
    }

    private fun stopRinging() {
        IncomingCallNotifier.cancel()
        Ringer.stop()
    }

    private fun reset() {
        session++
        jobs.forEach { it.cancel() }; jobs.clear()
        peers.keys.toList().forEach { closePeer(it) }
        tiles.clear(); roster.clear(); processed.clear()
        downSince.clear(); ringingSince.clear(); saidBye.clear(); earlyCandidates.clear()
        lastSignalAt = null
        activeSpeaker = null; muted = false; audioOnly = false; videoPausedForBandwidth = false
        upgrade = null; message = null; problem = null
    }

    /** Not a suspending function on purpose: it is also called from the loops it stops. */
    private fun finish() {
        if (!isBusy) return
        session++
        upgrade = null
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
        if (!CallManager.isBusy) {
            CallService.stop(appContext)
            // Give the phone's sound back (music apps stay quiet in call mode).
            @Suppress("DEPRECATION")
            if (!Demo.on) runCatching {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.isSpeakerphoneOn = false
                am.mode = AudioManager.MODE_NORMAL
            }
        }
        status = GroupStatus.Ended
        val s = session
        scope.launch {
            delay(1200)
            if (s != session || status != GroupStatus.Ended) return@launch
            status = GroupStatus.Idle
            callId = null
            tiles.clear()
            message = null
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
