package com.upappllc.lettalk

import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.group.GroupServer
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
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** A made-up person with real connections: its own small implementation of docs/GROUP_CALLS_SPEC.md, on any server. */
internal class GroupPerson(val id: String, private val net: GroupServer) {
    val links = ConcurrentHashMap<String, Link>()
    private val seen = mutableSetOf<String>()
    @Volatile private var call: String? = null
    /** A connection closed twice at once (told "bye" and leaving in the same moment) ends the whole app inside WebRTC (run 52254882191). */
    private val lock = Any()
    @Volatile private var alive = true
    private var joinedAt = Instant.EPOCH

    init {
        thread(name = "group-person") {
            while (alive) {
                try { poll() } catch (e: Exception) { /* no internet: try again */ }
                Thread.sleep(250)
            }
        }
    }

    /** Joins and, as the newest, offers to everyone already in. */
    fun join(callId: String) = synchronized(lock) {
        runBlocking { net.setState(callId, "joined") }
        val everyone = runBlocking { net.roster(callId) }.first
        joinedAt = everyone.first { it.userId == id }.joinedAt!!
        everyone.filter { it.userId != id && it.state == "joined" }.forEach { Link(it.userId, callId, offers = true).offer() }
        call = callId
    }

    /** The host is in the call from the start and only answers. */
    fun host(invitees: List<String>): String = runBlocking { net.create(invitees, "audio", null) }.also { c ->
        joinedAt = runBlocking { net.roster(c) }.first.first { it.userId == id }.joinedAt!!
        call = c
    }

    fun invite(user: String) = runBlocking { net.invite(call!!, user) }

    fun leave() {
        val c = call ?: return
        links.keys.forEach { to -> runBlocking { net.send(c, to, "bye") } }
        runBlocking { net.setState(c, "left") }
        vanish()
    }

    /** The app dies: connections gone, nobody told. */
    fun vanish() = synchronized(lock) { call = null; links.values.forEach { it.close() }; links.clear() }
    fun stop() { alive = false; vanish() }

    private fun poll() {
        val c = call ?: return
        val fresh = runBlocking { net.signals(c, joinedAt) }.filter { seen.add(it.id) }
        synchronized(lock) { if (call != c) return; use(fresh, c) }
    }

    private fun use(fresh: List<com.upappllc.lettalk.group.GroupSignal>, c: String) {
        for (s in fresh.filter { it.type != "iceCandidate" } + fresh.filter { it.type == "iceCandidate" }) when (s.type) {
            "offer" -> {
                var l = links[s.fromId]
                if (l != null && l.pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                    if (id < s.fromId) continue
                    l.close(); l = null
                }
                (l ?: Link(s.fromId, c, offers = false)).answer(s.sdp!!)
            }
            "answer" -> links[s.fromId]?.takeAnswer(s.sdp!!)
            "iceCandidate" -> links[s.fromId]?.take(IceCandidate(s.sdpMid, s.sdpMLineIndex!!, s.candidate!!))
            "bye" -> links.remove(s.fromId)?.close()
        }
    }

    inner class Link(val other: String, val callId: String, offers: Boolean) : PeerConnection.Observer {
        @Volatile var connected = false
        val packets = CopyOnWriteArrayList<JSONObject>()
        @Volatile private var channel: DataChannel? = null
        private val waiting = mutableListOf<IceCandidate>()
        private var remote = false
        private val f = CallManager.factory()
        val pc: PeerConnection = f.createPeerConnection(runBlocking { net.iceConfiguration() }, this)!!
        private val offerer = offers

        init {
            pc.addTrack(f.createAudioTrack("a", f.createAudioSource(MediaConstraints())), listOf("s"))
            pc.addTrack(f.createVideoTrack("v", f.createVideoSource(false)), listOf("s"))
            links[other] = this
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
            if (offerer) pc.createDataChannel("group", DataChannel.Init())?.let { use(it) }
            val o = sdp { pc.createOffer(it, MediaConstraints()) }!!
            sdp { pc.setLocalDescription(it, o) }
            runBlocking { net.send(callId, other, "offer", o.description) }
        }

        fun answer(offer: String) {
            sdp { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
            remoteSet()
            val a = sdp { pc.createAnswer(it, MediaConstraints()) }!!
            sdp { pc.setLocalDescription(it, a) }
            runBlocking { net.send(callId, other, "answer", a.description) }
        }

        fun takeAnswer(answer: String) {
            if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
            sdp { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }
            remoteSet()
        }

        fun take(c: IceCandidate) = synchronized(waiting) { if (remote) pc.addIceCandidate(c) else waiting.add(c) }
        private fun remoteSet() = synchronized(waiting) { remote = true; waiting.forEach { pc.addIceCandidate(it) }; waiting.clear() }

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

        fun last(type: String) = packets.lastOrNull { it.optString("type") == type }

        /** Sound packets that really arrived from the other side. */
        fun audioPackets(): Long {
            synchronized(lock) {
                if (closed) return -1
            val n = AtomicLong(-1); val done = CountDownLatch(1)
            pc.getStats { r ->
                r.statsMap.values.filter { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
                    .forEach { n.set((it.members["packetsReceived"] as? Number)?.toLong() ?: -1) }
                done.countDown()
            }
            done.await(5, TimeUnit.SECONDS)
                return n.get()
            }
        }

        private var closed = false
        fun close() = synchronized(lock) { if (!closed) { closed = true; connected = false; runCatching { pc.dispose() } } }

        override fun onIceCandidate(c: IceCandidate) {
            thread { repeat(3) { if (runCatching { runBlocking { net.send(callId, other, "iceCandidate", null, c.sdp, c.sdpMLineIndex, c.sdpMid) } }.isSuccess) return@thread; Thread.sleep(300) } }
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
