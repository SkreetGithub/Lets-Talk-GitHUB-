package com.upappllc.lettalk

import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallRow
import com.upappllc.lettalk.call.CallServer
import com.upappllc.lettalk.call.SignalRow
import com.upappllc.lettalk.data.Profile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Really takes the phone's internet away. On Android 11 the call once stayed connected for 30 s after this (run 52190963992): the
 * switches come back before the network is gone, and one of them can be missed. So: look at the addresses that are left, and switch
 * again until there are none (or the app already noticed). If the call then still counts as connected, it is the app's fault.
 */
internal object Internet {
    fun links(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { n -> n.inetAddresses.toList().filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }.map { "${n.name} ${it.hostAddress}" } }
    }.getOrDefault(emptyList())

    fun off(shell: (String) -> Unit, noticed: () -> Boolean) {
        val start = System.currentTimeMillis()
        repeat(6) { turn ->
            shell("cmd connectivity airplane-mode enable")
            // Airplane mode alone left a working link on the 16 KB emulator once (run 52121702511).
            shell("svc wifi disable")
            shell("svc data disable")
            var quiet = 0
            for (i in 1..28) {
                // Gone for two seconds, not only for a moment: on Android 11 it was "gone" after 117 ms and the call went on (run 52254882191).
                quiet = if (links().isEmpty()) quiet + 1 else 0
                if (quiet >= 8 || noticed()) {
                    android.util.Log.w("LetTalkDump", "internet off after ${System.currentTimeMillis() - start} ms, switched ${turn + 1} times, left: ${links()}")
                    return
                }
                Thread.sleep(250)
            }
        }
        android.util.Log.w("LetTalkDump", "INTERNET STILL THERE after ${System.currentTimeMillis() - start} ms: ${links()}")
    }

    fun on(shell: (String) -> Unit) {
        shell("cmd connectivity airplane-mode disable")
        shell("svc wifi enable")
        shell("svc data enable")
    }
}

/** In-memory `calls` + `call_signals` + `blocks`, with the same status rules as the app's Supabase requests. */
internal class CallWorld(private val names: Map<String, String>) {
    class Row(val id: String, val caller: String, val callee: String, val video: Boolean, var status: String, val at: Instant)

    private val rows = linkedMapOf<String, Row>()
    private val signals = mutableListOf<SignalRow>()
    val blocks: MutableSet<Pair<String, String>> = ConcurrentHashMap.newKeySet()
    val offline: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** This many of the next writes by [flaky] get lost on the way. */
    val dropWrites = AtomicInteger(0)
    @Volatile var flaky = ""
    /** The call is created, but the phone never hears that it worked. */
    @Volatile var loseCreateAnswer = false
    val slowCreateMs = AtomicLong(0)
    /** Every request of everybody takes this long. */
    val slowMs = AtomicLong(0)

    @Synchronized fun status(id: String) = rows[id]?.status
    @Synchronized fun ids() = rows.keys.toList()
    @Synchronized fun offers(id: String) = signals.count { it.callId == id && it.type == "offer" }
    @Synchronized private fun set(id: String, status: String, onlyRinging: Boolean) {
        rows[id]?.let { if (!onlyRinging || it.status == "initiated") it.status = status }
    }
    @Synchronized private fun add(r: Row) { rows[r.id] = r }
    @Synchronized private fun add(s: SignalRow) { check(rows.containsKey(s.callId)) { "no such call" }; signals += s }
    @Synchronized private fun row(id: String) = rows[id]?.let { CallRow(it.id, it.caller, it.callee, it.video, it.status, it.at, listOf(it.caller, it.callee)) }
    @Synchronized private fun ringing(user: String) =
        rows.values.filter { it.callee == user && it.status == "initiated" && it.at.isAfter(Instant.now().minusSeconds(45)) }.mapNotNull { row(it.id) }
    @Synchronized private fun signalsOf(id: String) = signals.filter { it.callId == id }

    fun client(user: String): CallServer = object : CallServer {
        private suspend fun net() { delay(slowMs.get()); if (user in offline) throw IOException("no internet") }
        private suspend fun write() { net(); if (user == flaky && dropWrites.getAndUpdate { maxOf(0, it - 1) } > 0) throw IOException("request dropped") }
        private fun signal(call: String, type: String, sdp: String?, c: String?, i: Int?, m: String?) =
            add(SignalRow(UUID.randomUUID().toString(), call, type, user, sdp, c, i, m))

        override val myId = user
        override fun newCallId() = UUID.randomUUID().toString().uppercase()
        override suspend fun createCall(callId: String, calleeId: String, isVideo: Boolean) {
            net()
            delay(slowCreateMs.get())
            add(Row(callId, user, calleeId, isVideo, "initiated", Instant.now()))
            if (loseCreateAnswer) throw IOException("answer lost")
        }
        override suspend fun wakeCallee(callId: String, calleeId: String, isVideo: Boolean, callerName: String) = net()
        override suspend fun answer(callId: String, isVideo: Boolean) { write(); set(callId, "answered", onlyRinging = true) }
        override suspend fun end(callId: String) { write(); set(callId, "ended", onlyRinging = false) }
        override suspend fun reject(callId: String) { write(); set(callId, "rejected", onlyRinging = false) }
        override suspend fun markMissed(callId: String) { write(); set(callId, "missed", onlyRinging = true) }
        override suspend fun sendSdp(callId: String, type: String, sdp: String) { write(); signal(callId, type, sdp, null, null, null) }
        override suspend fun sendCandidate(callId: String, candidate: String, sdpMLineIndex: Int, sdpMid: String?) {
            write(); signal(callId, "iceCandidate", null, candidate, sdpMLineIndex, sdpMid)
        }
        override suspend fun call(callId: String): CallRow? { net(); return row(callId) }
        override suspend fun incomingCalls(): List<CallRow> { net(); return ringing(user) }
        override suspend fun signals(callId: String): List<SignalRow> { net(); return signalsOf(callId) }
        override suspend fun isBlocked(callerId: String) = (user to callerId) in blocks
        override suspend fun profile(userId: String): Profile? { net(); return names[userId]?.let { Profile(userId, "", it, "") } }
        override suspend fun iceConfiguration() = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
    }
}

/** A made-up person with a real connection, speaking the same 1-on-1 protocol as the iPhone app. */
internal class CallPerson(val id: String, private val server: CallServer) {
    constructor(id: String, world: CallWorld) : this(id, world.client(id))

    private val lock = Any()
    private val seen = mutableSetOf<String>()
    @Volatile private var alive = true
    @Volatile private var link: Link? = null
    val connected: Boolean get() = link?.connected == true

    init {
        thread(name = "call-person") {
            while (alive) {
                try { synchronized(lock) { poll() } } catch (e: Exception) { /* no internet: try again */ }
                Thread.sleep(250)
            }
        }
    }

    fun call(to: String, video: Boolean = false): String {
        val c = server.newCallId()
        runBlocking { server.createCall(c, to, video) }
        synchronized(lock) { link = Link(c, offers = true).also { it.offer() } }
        return c
    }

    fun answer(callId: String) {
        runBlocking { server.answer(callId, false) }
        synchronized(lock) { link = Link(callId, offers = false) }
    }

    fun reject(callId: String) = runBlocking { server.reject(callId) }

    fun hangUp() {
        val c = link?.callId ?: return
        runBlocking { server.end(c) }
        vanish()
    }

    /** The app dies: connection gone, nobody told. */
    fun vanish() = synchronized(lock) { link?.close(); link = null }
    fun stop() { alive = false; vanish() }

    fun say(o: JSONObject) = link!!.say(o)
    fun all(type: String): List<JSONObject> = link?.packets?.filter { it.optString("type") == type }.orEmpty()
    fun last(type: String): JSONObject? = link?.packets?.lastOrNull { it.optString("type") == type }
    fun audioPackets(): Long = synchronized(lock) { link?.audioPackets() ?: -1 }

    private fun poll() {
        val l = link ?: return
        val fresh = runBlocking { server.signals(l.callId) }.filter { it.senderId != id && seen.add(it.id) }
        for (s in fresh.filter { it.type != "iceCandidate" } + fresh.filter { it.type == "iceCandidate" }) when (s.type) {
            "offer" -> l.answer(s.sdp!!)
            "answer" -> l.takeAnswer(s.sdp!!)
            "iceCandidate" -> l.take(IceCandidate(s.sdpMid, s.sdpMLineIndex!!, s.candidate!!))
        }
    }

    private inner class Link(val callId: String, offers: Boolean) : PeerConnection.Observer {
        @Volatile var connected = false
        val packets = CopyOnWriteArrayList<JSONObject>()
        @Volatile private var channel: DataChannel? = null
        private val waiting = mutableListOf<IceCandidate>()
        private var remote = false
        private val f = CallManager.factory()
        val pc: PeerConnection = f.createPeerConnection(runBlocking { server.iceConfiguration() }, this)!!

        init {
            pc.addTrack(f.createAudioTrack("a", f.createAudioSource(MediaConstraints())), listOf("s"))
            pc.addTrack(f.createVideoTrack("v", f.createVideoSource(false)), listOf("s"))
            if (offers) pc.createDataChannel("subtitles", DataChannel.Init())?.let { use(it) }
        }

        private fun sdp(run: (SdpObserver) -> Unit): SessionDescription? {
            val done = CountDownLatch(1)
            val out = AtomicReference<SessionDescription?>(); val bad = AtomicReference<String?>()
            run(object : SdpObserver {
                override fun onCreateSuccess(s: SessionDescription) { out.set(s); done.countDown() }
                override fun onSetSuccess() { done.countDown() }
                override fun onCreateFailure(e: String?) { bad.set(e ?: "?"); done.countDown() }
                override fun onSetFailure(e: String?) { bad.set(e ?: "?"); done.countDown() }
            })
            check(done.await(15, TimeUnit.SECONDS)) { "sdp timed out" }
            bad.get()?.let { error(it) }
            return out.get()
        }

        fun offer() {
            val o = sdp { pc.createOffer(it, MediaConstraints()) }!!
            sdp { pc.setLocalDescription(it, o) }
            runBlocking { server.sendSdp(callId, "offer", o.description) }
        }

        fun answer(offer: String) {
            sdp { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
            remoteSet()
            val a = sdp { pc.createAnswer(it, MediaConstraints()) }!!
            sdp { pc.setLocalDescription(it, a) }
            runBlocking { server.sendSdp(callId, "answer", a.description) }
        }

        fun takeAnswer(answer: String) {
            if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
            sdp { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }
            remoteSet()
        }

        fun take(c: IceCandidate) { if (remote) pc.addIceCandidate(c) else waiting.add(c) }
        private fun remoteSet() { remote = true; waiting.forEach { pc.addIceCandidate(it) }; waiting.clear() }

        private fun use(dc: DataChannel) {
            channel = dc
            dc.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(p0: Long) {}
                override fun onStateChange() {}
                override fun onMessage(m: DataChannel.Buffer) {
                    val b = ByteArray(m.data.remaining()); m.data.get(b)
                    packets += JSONObject(String(b, Charsets.UTF_8))
                }
            })
        }

        fun say(o: JSONObject) {
            val dc = channel ?: error("no channel")
            check(dc.send(DataChannel.Buffer(ByteBuffer.wrap(o.toString().toByteArray()), false))) { "not sent" }
        }

        /** Sound packets that really arrived from the app. */
        fun audioPackets(): Long {
            val n = AtomicLong(-1); val done = CountDownLatch(1)
            pc.getStats { r ->
                r.statsMap.values.filter { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
                    .forEach { n.set((it.members["packetsReceived"] as? Number)?.toLong() ?: -1) }
                done.countDown()
            }
            done.await(5, TimeUnit.SECONDS)
            return n.get()
        }

        fun close() { connected = false; runCatching { pc.dispose() } }

        override fun onIceCandidate(c: IceCandidate) {
            thread {
                repeat(20) {
                    if (runCatching { runBlocking { server.sendCandidate(callId, c.sdp, c.sdpMLineIndex, c.sdpMid) } }.isSuccess) return@thread
                    Thread.sleep(1000)
                }
            }
        }
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
            if (s == PeerConnection.IceConnectionState.CONNECTED || s == PeerConnection.IceConnectionState.COMPLETED) connected = true
            else if (s != PeerConnection.IceConnectionState.CHECKING) connected = false
        }
        override fun onDataChannel(dc: DataChannel) { use(dc) }
        override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
        override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
        override fun onIceConnectionReceivingChange(p0: Boolean) {}
        override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
        override fun onAddStream(p0: MediaStream?) {}
        override fun onRemoveStream(p0: MediaStream?) {}
        override fun onRenegotiationNeeded() {}
    }
}
