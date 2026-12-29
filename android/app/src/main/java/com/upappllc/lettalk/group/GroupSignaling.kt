package com.upappllc.lettalk.group

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.upappllc.lettalk.call.IceServers
import com.upappllc.lettalk.call.Signaling
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.BuildConfig
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.nowIso
import com.upappllc.lettalk.data.objects
import com.upappllc.lettalk.data.parseTime
import com.upappllc.lettalk.data.str
import com.upappllc.lettalk.data.strings
import com.upappllc.lettalk.demo.Demo
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.time.Instant
import java.util.UUID

/**
 * Group calls are OFF unless the build sets LETTALK_GROUP_CALLS=true (Gradle property / env), because
 * they need the NOT APPLIED migration docs/NOT_APPLIED_09_group_calls.sql. Demo mode always shows them.
 */
object GroupFlag {
    /** Only the tests set this: the real group-call code against an in-memory server. */
    @VisibleForTesting
    internal var onForTests by mutableStateOf(false)
    /** Pictures for the store must show the store version, where group calls are off. */
    @VisibleForTesting
    internal var offForPictures by mutableStateOf(false)
    val enabled: Boolean get() = (BuildConfig.GROUP_CALLS || Demo.on || onForTests) && !offForPictures
}

data class GroupParticipant(
    val userId: String,
    val state: String,          // invited | ringing | joined | declined | left | missed
    val invitedBy: String?,
    val language: String?,
    val invitedAt: Instant?,
    val joinedAt: Instant?,
) {
    companion object {
        fun from(o: JSONObject) = GroupParticipant(
            o.optString("user_id").lowercase(), o.optString("state"), o.str("invited_by")?.lowercase(),
            o.str("language"), parseTime(o.str("invited_at")), parseTime(o.str("joined_at")),
        )
    }
}

data class GroupSignal(
    val id: String, val fromId: String, val type: String,
    val sdp: String?, val candidate: String?, val sdpMLineIndex: Int?, val sdpMid: String?,
    val createdAt: Instant? = null,
)

/** Someone is inviting me: ring once per (call, invitedAt), so being invited again rings again. */
data class GroupInvite(val callId: String, val hostId: String, val inviterId: String, val kind: String, val invitedAt: Instant?)

/**
 * Everything a group call needs from outside the phone. The app uses [GroupSignaling] (Supabase);
 * the emulator tests use an in-memory server with the same rules, so the real call code runs.
 */
interface GroupServer {
    val myId: String?
    suspend fun create(invitees: List<String>, kind: String, fromCallId: String?): String
    suspend fun invite(callId: String, userId: String)
    /** Returns "active" or "ended". */
    suspend fun setState(callId: String, state: String): String
    suspend fun supported(userIds: List<String>): Set<String>
    suspend fun incoming(): List<GroupInvite>
    /** Everyone in the call, and whether the call has ended. */
    suspend fun roster(callId: String): Pair<List<GroupParticipant>, Boolean>
    /** Signals to me created at or after `since` (server time), oldest first. */
    suspend fun signals(callId: String, since: Instant): List<GroupSignal>
    suspend fun send(callId: String, to: String, type: String, sdp: String? = null, candidate: String? = null, mLine: Int? = null, mid: String? = null)
    suspend fun profiles(ids: List<String>): Map<String, Profile>
    suspend fun isBlocked(userId: String): Boolean
    suspend fun iceConfiguration(): PeerConnection.RTCConfiguration
}

/**
 * Group-call signaling exactly as docs/GROUP_CALLS_SPEC.md (shared with iPhone and desktop):
 * RPCs create_group_call / invite_to_group_call / set_group_call_state / group_calls_supported,
 * per-recipient rows in group_call_signals, and this install's row in group_call_devices.
 * Never touches calls / call_signals / push_tokens (1-on-1 stays unchanged).
 */
object GroupSignaling : GroupServer {
    override val myId: String? get() = Supa.userId
    private fun me() = Supa.userId ?: throw IllegalStateException("not signed in")
    private fun newId() = UUID.randomUUID().toString().uppercase()

    override suspend fun create(invitees: List<String>, kind: String, fromCallId: String?): String {
        val p = JSONObject().put("p_invitees", JSONArray(invitees.map { it.lowercase() })).put("p_kind", kind)
            .put("p_language", AppState.language)
        if (fromCallId != null) p.put("p_from_call_id", fromCallId)
        val id = Supa.rpc("create_group_call", p).trim().trim('"')
        // Best effort: ring invitees whose app is closed (send-group-call-push, NOT deployed yet).
        runCatching { Supa.function("send-group-call-push", JSONObject().put("call_id", id)) }
        return id
    }

    override suspend fun invite(callId: String, userId: String) {
        Supa.rpc("invite_to_group_call", JSONObject().put("p_call_id", callId).put("p_user_id", userId.lowercase()))
        runCatching { Supa.function("send-group-call-push", JSONObject().put("call_id", callId)) }
    }

    override suspend fun setState(callId: String, state: String): String =
        Supa.rpc("set_group_call_state", JSONObject().put("p_call_id", callId).put("p_state", state).put("p_language", AppState.language))
            .trim().trim('"')

    override suspend fun supported(userIds: List<String>): Set<String> = runCatching {
        JSONArray(Supa.rpc("group_calls_supported", JSONObject().put("p_user_ids", JSONArray(userIds.map { it.lowercase() }))))
            .strings().map { it.lowercase() }.toSet()
    }.getOrDefault(emptySet())

    override suspend fun profiles(ids: List<String>) = Db.profiles(ids)
    override suspend fun isBlocked(userId: String) = Signaling.isBlocked(userId)
    override suspend fun iceConfiguration() = IceServers.configuration()

    /** Group invites for me younger than 45 s (server clock) on calls that haven't ended. */
    override suspend fun incoming(): List<GroupInvite> {
        val cutoff = Supa.serverNow().minusSeconds(45).toString()
        val rows = Supa.select(
            "group_call_participants", "select" to "call_id,invited_by,invited_at",
            "user_id" to "eq.${me()}", "state" to "eq.invited", "invited_at" to "gt.$cutoff",
        ).objects()
        if (rows.isEmpty()) return emptyList()
        val ids = rows.joinToString(",") { "\"${it.getString("call_id")}\"" }
        val calls = Supa.select("group_calls", "select" to "id,host_id,kind,ended_at", "id" to "in.($ids)", "ended_at" to "is.null")
            .objects().associateBy { it.getString("id") }
        return rows.mapNotNull { r ->
            val c = calls[r.getString("call_id")] ?: return@mapNotNull null
            val host = c.optString("host_id").lowercase()
            GroupInvite(c.getString("id"), host, r.str("invited_by")?.lowercase() ?: host, c.optString("kind", "video"), parseTime(r.str("invited_at")))
        }
    }

    override suspend fun roster(callId: String): Pair<List<GroupParticipant>, Boolean> {
        val people = Supa.select("group_call_participants", "select" to "*", "call_id" to "eq.$callId").objects().map(GroupParticipant::from)
        val call = Supa.select("group_calls", "select" to "ended_at", "id" to "eq.$callId", "limit" to "1").objects().firstOrNull()
        return people to (call?.str("ended_at") != null)
    }

    override suspend fun signals(callId: String, since: Instant): List<GroupSignal> =
        Supa.select("group_call_signals", "select" to "*", "call_id" to "eq.$callId", "to_id" to "eq.${me()}", "created_at" to "gte.$since", "order" to "created_at.asc", "limit" to "500")
            .objects().map {
                GroupSignal(
                    it.getString("id"), it.optString("from_id").lowercase(), it.optString("type"), it.str("sdp"), it.str("candidate"),
                    if (it.isNull("sdp_mline_index")) null else it.optInt("sdp_mline_index"), it.str("sdp_mid"), parseTime(it.str("created_at")),
                )
            }

    override suspend fun send(callId: String, to: String, type: String, sdp: String?, candidate: String?, mLine: Int?, mid: String?) {
        val row = JSONObject().put("id", newId()).put("call_id", callId).put("from_id", me()).put("to_id", to.lowercase()).put("type", type)
        if (sdp != null) row.put("sdp", sdp)
        if (candidate != null) row.put("candidate", candidate).put("sdp_mline_index", mLine ?: 0).put("sdp_mid", mid ?: "")
        Supa.insert("group_call_signals", row)
    }

    // ---------------------------------------------------------------- group_call_devices

    private fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences("lettalk_device", Context.MODE_PRIVATE)
        return prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_id", it).apply() }
    }

    /** Every launch after sign-in: this install can take group calls (only these get group rings). */
    suspend fun registerDevice(context: Context, pushToken: String? = null) {
        if (!GroupFlag.enabled || Demo.on) return
        // The server moves this phone from whoever was signed in here before (09e): writing the row myself is refused when the last
        // person never got to sign out (no internet, sign-in ended), and then nobody could add me to a group call.
        val p = JSONObject().put("p_device_id", deviceId(context)).put("p_platform", "android").put("p_app_version", BuildConfig.VERSION_NAME)
        if (pushToken != null) p.put("p_push_token", pushToken)
        runCatching { Supa.rpc("register_group_call_device", p) }.onFailure { android.util.Log.w("LetTalkGroup", "this phone isn't listed for group calls", it) }
    }

    suspend fun unregisterDevice(context: Context) {
        if (!GroupFlag.enabled || Demo.on) return
        runCatching { Supa.delete("group_call_devices", "device_id" to "eq.${deviceId(context)}") }
    }
}
