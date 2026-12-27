package com.upappllc.lettalk

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.upappllc.lettalk.call.CallManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The demo calls never touch the real call engine, so this does: the app's own WebRTC factory connects
 * two ends inside the phone, with an audio and a video track, and a subtitle goes across the data channel.
 * Fails if the native library doesn't load, the offer/answer breaks, or the two ends can't connect.
 */
@RunWith(AndroidJUnit4::class)
class WebRtcEngineTest {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private open inner class End(val name: String) : PeerConnection.Observer {
        lateinit var pc: PeerConnection
        var other: End? = null
        val connected = CountDownLatch(1)
        val gotAudio = CountDownLatch(1)
        val gotVideo = CountDownLatch(1)
        val channel = AtomicReference<DataChannel?>()
        val gotChannel = CountDownLatch(1)
        private val waiting = mutableListOf<IceCandidate>()
        private var ready = false

        fun add(c: IceCandidate) = synchronized(waiting) { if (ready) pc.addIceCandidate(c) else waiting.add(c) }
        fun remoteIsSet() = synchronized(waiting) { ready = true; waiting.forEach { pc.addIceCandidate(it) }; waiting.clear() }

        // On its own thread: WebRTC's thread must never wait for the lock, or both wait for each other forever
        // (this test hung for 27 minutes that way on Android 11, Dec 27).
        override fun onIceCandidate(candidate: IceCandidate) { kotlin.concurrent.thread { other!!.add(candidate) } }
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            if (state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED) connected.countDown()
        }
        override fun onDataChannel(dc: DataChannel) { channel.set(dc); gotChannel.countDown() }
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
            when (receiver?.track()?.kind()) { "audio" -> gotAudio.countDown(); "video" -> gotVideo.countDown() }
        }
        override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
        override fun onIceConnectionReceivingChange(p0: Boolean) {}
        override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
        override fun onAddStream(p0: MediaStream?) {}
        override fun onRemoveStream(p0: MediaStream?) {}
        override fun onRenegotiationNeeded() {}
    }

    private fun sdp(what: String, run: (SdpObserver) -> Unit): SessionDescription? {
        val done = CountDownLatch(1)
        val result = AtomicReference<SessionDescription?>()
        val problem = AtomicReference<String?>()
        run(object : SdpObserver {
            override fun onCreateSuccess(s: SessionDescription) { result.set(s); done.countDown() }
            override fun onSetSuccess() { done.countDown() }
            override fun onCreateFailure(e: String?) { problem.set(e ?: "failed"); done.countDown() }
            override fun onSetFailure(e: String?) { problem.set(e ?: "failed"); done.countDown() }
        })
        assertTrue("$what timed out", done.await(15, TimeUnit.SECONDS))
        assertEquals(what, null, problem.get())
        return result.get()
    }

    @Test
    fun twoEndsConnectAndASubtitleArrives() {
        val factory = CallManager.factory()
        val a = End("caller"); val b = End("callee")
        a.other = b; b.other = a
        val config = PeerConnection.RTCConfiguration(emptyList()).apply { sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN }
        a.pc = factory.createPeerConnection(config, a)!!
        b.pc = factory.createPeerConnection(config, b)!!
        try {
            a.pc.addTrack(factory.createAudioTrack("audio0", factory.createAudioSource(MediaConstraints())), listOf("s"))
            a.pc.addTrack(factory.createVideoTrack("video0", factory.createVideoSource(false)), listOf("s"))
            val out = a.pc.createDataChannel("subtitles", DataChannel.Init())
            val opened = CountDownLatch(1)
            out.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(p0: Long) {}
                override fun onStateChange() { if (out.state() == DataChannel.State.OPEN) opened.countDown() }
                override fun onMessage(p0: DataChannel.Buffer?) {}
            })

            val offer = sdp("offer") { a.pc.createOffer(it, MediaConstraints()) }!!
            sdp("caller keeps offer") { a.pc.setLocalDescription(it, offer) }
            sdp("callee takes offer") { b.pc.setRemoteDescription(it, offer) }
            b.remoteIsSet()
            val answer = sdp("answer") { b.pc.createAnswer(it, MediaConstraints()) }!!
            sdp("callee keeps answer") { b.pc.setLocalDescription(it, answer) }
            sdp("caller takes answer") { a.pc.setRemoteDescription(it, answer) }
            a.remoteIsSet()

            assertTrue("caller never connected", a.connected.await(30, TimeUnit.SECONDS))
            assertTrue("callee never connected", b.connected.await(30, TimeUnit.SECONDS))
            assertTrue("no audio track", b.gotAudio.await(5, TimeUnit.SECONDS))
            assertTrue("no video track", b.gotVideo.await(5, TimeUnit.SECONDS))
            assertTrue("no subtitles channel", b.gotChannel.await(15, TimeUnit.SECONDS))
            assertNotNull(b.channel.get())
            val text = AtomicReference<String?>()
            val arrived = CountDownLatch(1)
            b.channel.get()!!.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(p0: Long) {}
                override fun onStateChange() {}
                override fun onMessage(m: DataChannel.Buffer) {
                    val bytes = ByteArray(m.data.remaining()); m.data.get(bytes)
                    text.set(String(bytes, Charsets.UTF_8)); arrived.countDown()
                }
            })
            assertTrue("channel never opened", opened.await(15, TimeUnit.SECONDS))
            out.send(DataChannel.Buffer(ByteBuffer.wrap("¿Me escuchas?".toByteArray(Charsets.UTF_8)), false))
            assertTrue("subtitle never arrived", arrived.await(15, TimeUnit.SECONDS))
            assertEquals("¿Me escuchas?", text.get())
        } finally {
            // Not while a candidate is still being handed over.
            Thread.sleep(500)
            a.pc.dispose(); b.pc.dispose()
        }
    }
}
