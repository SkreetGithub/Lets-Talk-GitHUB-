package com.upappllc.lettalk.call

import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.objects
import org.json.JSONArray
import org.webrtc.PeerConnection

/**
 * STUN finds a direct path between two phones; when there is none, media is relayed through
 * TURN. Short-lived Cloudflare TURN credentials come from the `turn-credentials` Edge Function
 * (same as iOS STUNTurnConfiguration), never from the app.
 */
object IceServers {
    private val fallbackStun = listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")

    private var cached: List<PeerConnection.IceServer>? = null
    private var expiresAt = 0L

    private suspend fun servers(): List<PeerConnection.IceServer> {
        cached?.let { if (System.currentTimeMillis() < expiresAt) return it }
        return runCatching {
            val r = Supa.function("turn-credentials")
            val list = r.optJSONArray("iceServers")?.objects().orEmpty().mapNotNull { s ->
                val urls = when (val u = s.opt("urls")) {
                    is JSONArray -> (0 until u.length()).map { u.getString(it) }
                    is String -> listOf(u)
                    else -> emptyList()
                }
                if (urls.isEmpty()) null
                else PeerConnection.IceServer.builder(urls)
                    .setUsername(s.optString("username", ""))
                    .setPassword(s.optString("credential", ""))
                    .createIceServer()
            }
            if (list.isEmpty()) error("no servers")
            // Refresh 10 minutes before the credentials expire.
            val ttl = maxOf(r.optLong("ttl", 3600) - 600, 60)
            cached = list
            expiresAt = System.currentTimeMillis() + ttl * 1000
            list
        }.getOrElse { listOf(PeerConnection.IceServer.builder(fallbackStun).createIceServer()) }
    }

    suspend fun configuration(): PeerConnection.RTCConfiguration =
        PeerConnection.RTCConfiguration(servers()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }
}
