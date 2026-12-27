package com.upappllc.lettalk.call

import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.nowIso
import com.upappllc.lettalk.data.objects
import com.upappllc.lettalk.data.parseTime
import com.upappllc.lettalk.data.str
import com.upappllc.lettalk.data.strings
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.time.Instant
import java.util.UUID

/** A `calls` row. */
data class CallRow(
    val id: String,
    val callerId: String,
    val calleeId: String,
    val isVideo: Boolean,
    val status: String,
    val createdAt: Instant,
    val participants: List<String>,
) {
    companion object {
        fun from(o: JSONObject) = CallRow(
            id = o.getString("id"),
            callerId = o.optString("caller_id").lowercase(),
            calleeId = o.optString("callee_id").lowercase(),
            isVideo = o.optBoolean("is_video", false),
            status = o.optString("status", "initiated"),
            createdAt = parseTime(o.str("created_at")) ?: Instant.now(),
            participants = o.optJSONArray("participants").strings(),
        )
    }
}

/** A `call_signals` row: "offer" | "answer" | "iceCandidate" | "callEnd". */
data class SignalRow(
    val id: String,
    val callId: String,
    val type: String,
    val senderId: String,
    val sdp: String?,
    val candidate: String?,
    val sdpMLineIndex: Int?,
    val sdpMid: String?,
) {
    companion object {
        fun from(o: JSONObject) = SignalRow(
            id = o.getString("id"),
            callId = o.optString("call_id"),
            type = o.optString("type"),
            senderId = o.optString("sender_id").lowercase(),
            sdp = o.str("sdp"),
            candidate = o.str("candidate"),
            sdpMLineIndex = if (o.isNull("sdp_mline_index")) null else o.optInt("sdp_mline_index"),
            sdpMid = o.str("sdp_mid"),
        )
    }
}

/**
 * Everything a 1-on-1 call needs from outside the phone. The app uses [Signaling] (Supabase);
 * the emulator tests use an in-memory server with the same rules, so the real call code runs.
 */
interface CallServer {
    val myId: String?
    fun newCallId(): String
    suspend fun createCall(callId: String, calleeId: String, isVideo: Boolean)
    /** Wakes an iPhone whose app is closed. Best effort. */
    suspend fun wakeCallee(callId: String, calleeId: String, isVideo: Boolean, callerName: String)
    /** Only while the call still rings: a call the caller just gave up must not come back to life. */
    suspend fun answer(callId: String, isVideo: Boolean)
    suspend fun end(callId: String)
    suspend fun reject(callId: String)
    suspend fun markMissed(callId: String)
    suspend fun sendSdp(callId: String, type: String, sdp: String)
    suspend fun sendCandidate(callId: String, candidate: String, sdpMLineIndex: Int, sdpMid: String?)
    suspend fun call(callId: String): CallRow?
    suspend fun incomingCalls(): List<CallRow>
    suspend fun signals(callId: String): List<SignalRow>
    suspend fun isBlocked(callerId: String): Boolean
    suspend fun profile(userId: String): Profile?
    suspend fun iceConfiguration(): PeerConnection.RTCConfiguration
}

/**
 * Call signaling over the same Supabase tables as the iPhone (SupabaseSignalingService.swift):
 * a `calls` row per call (status initiated → answered → ended/rejected/missed) and the SDP offer,
 * answer and ICE candidates as `call_signals` rows, polled. Same column names and values, so an
 * Android phone and an iPhone can call each other.
 */
object Signaling : CallServer {
    override val myId: String? get() = Supa.userId
    private fun me() = Supa.userId ?: throw IllegalStateException("not signed in")
    private fun newId() = UUID.randomUUID().toString().uppercase()

    override fun newCallId() = newId()

    /** Creates the call row. */
    override suspend fun createCall(callId: String, calleeId: String, isVideo: Boolean) {
        val me = me()
        val row = JSONObject()
            .put("id", callId)
            .put("caller_id", me)
            .put("callee_id", calleeId.lowercase())
            .put("is_video", isVideo)
            .put("status", "initiated")
            .put("created_at", nowIso())
            .put("participants", JSONArray(listOf(me, calleeId.lowercase())))
        Supa.insert("calls", row)
    }

    /** Asks the server to ring the callee (VoIP push; iPhone only today). */
    override suspend fun wakeCallee(callId: String, calleeId: String, isVideo: Boolean, callerName: String) {
        // Best effort, exactly like iOS. Rings an iPhone callee when its app is closed.
        // Android callees are reached by their own ReadyService (Supabase Realtime / polling), no push needed.
        runCatching {
            Supa.function(
                "send-voip-push",
                JSONObject().put("callee_id", calleeId.lowercase()).put("caller_name", callerName)
                    .put("call_id", callId).put("video", isVideo)
            )
        }
    }

    override suspend fun answer(callId: String, isVideo: Boolean) {
        Supa.update("calls", JSONObject().put("status", "answered").put("answered_at", nowIso()).put("is_video", isVideo), "id" to "eq.$callId", "status" to "eq.initiated")
    }

    override suspend fun end(callId: String) {
        Supa.update("calls", JSONObject().put("status", "ended").put("ended_at", nowIso()), "id" to "eq.$callId")
    }

    override suspend fun reject(callId: String) {
        Supa.update("calls", JSONObject().put("status", "rejected").put("rejected_at", nowIso()), "id" to "eq.$callId")
    }

    /** Unanswered outgoing call: mark missed so the other phone stops ringing. */
    override suspend fun markMissed(callId: String) {
        Supa.update(
            "calls", JSONObject().put("status", "missed").put("ended_at", nowIso()),
            "id" to "eq.$callId", "status" to "eq.initiated"
        )
    }

    override suspend fun sendSdp(callId: String, type: String, sdp: String) {
        val row = JSONObject().put("id", newId()).put("call_id", callId).put("type", type)
            .put("sender_id", me()).put("sdp", sdp).put("timestamp", nowIso())
        Supa.insert("call_signals", row)
    }

    override suspend fun sendCandidate(callId: String, candidate: String, sdpMLineIndex: Int, sdpMid: String?) {
        val row = JSONObject().put("id", newId()).put("call_id", callId).put("type", "iceCandidate")
            .put("sender_id", me()).put("candidate", candidate).put("sdp_mline_index", sdpMLineIndex)
            .put("sdp_mid", sdpMid ?: "").put("timestamp", nowIso())
        Supa.insert("call_signals", row)
    }

    override suspend fun call(callId: String): CallRow? {
        val rows = Supa.select("calls", "select" to "*", "id" to "eq.$callId", "limit" to "1")
        return if (rows.length() > 0) CallRow.from(rows.getJSONObject(0)) else null
    }

    /** Calls ringing for me, created in the last 45 s (older rows are stale). */
    override suspend fun incomingCalls(): List<CallRow> {
        val cutoff = Supa.serverNow().minusSeconds(45).toString()
        return Supa.select(
            "calls", "select" to "*",
            "callee_id" to "eq.${me()}", "status" to "eq.initiated",
            "created_at" to "gte.$cutoff", "order" to "created_at.desc", "limit" to "5",
        ).objects().map(CallRow::from)
    }

    override suspend fun signals(callId: String): List<SignalRow> =
        Supa.select("call_signals", "select" to "*", "call_id" to "eq.$callId", "order" to "timestamp.asc", "limit" to "500")
            .objects().map(SignalRow::from)

    /** True if I've blocked this caller (asked each time, like iOS). */
    override suspend fun isBlocked(callerId: String): Boolean = runCatching {
        Supa.select(
            "blocks", "select" to "blocked_id", "blocker_id" to "eq.${me()}",
            "blocked_id" to "in.(\"${callerId.lowercase()}\",\"${callerId.uppercase()}\")", "limit" to "1"
        ).length() > 0
    }.getOrDefault(false)

    override suspend fun profile(userId: String): Profile? = Db.profiles(listOf(userId))[userId.lowercase()]
    override suspend fun iceConfiguration() = IceServers.configuration()
}
