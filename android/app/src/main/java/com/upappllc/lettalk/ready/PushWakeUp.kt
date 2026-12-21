package com.upappllc.lettalk.ready

import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.upappllc.lettalk.BuildConfig
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.nowIso
import com.upappllc.lettalk.data.objects
import com.upappllc.lettalk.demo.Demo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * OPTIONAL Google push, used ONLY as a wake-up signal. Supabase stays the one backend:
 * the push carries just {type:"call", call_id} or {type:"message", message_id/chat_id}; on receipt
 * the app reads the real call or message from Supabase and rings / notifies. Nothing is stored in
 * Firebase. Active only when the build had android/app/google-services.json (BuildConfig.FCM_ENABLED);
 * otherwise everything here is skipped and the "Always ready for calls" service does the job.
 */
object PushWakeUp {
    private const val TAG = "LetTalkPush"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val available: Boolean get() = BuildConfig.FCM_ENABLED && !Demo.on

    /** After sign-in: store this phone's push token in Supabase push_tokens (kind 'fcm'). */
    fun register() {
        if (!available || Supa.session == null) return
        runCatching {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token -> saveToken(token) }
                .addOnFailureListener { Log.w(TAG, "no push token", it) }
        }.onFailure { Log.w(TAG, "push unavailable", it) }
    }

    fun saveToken(token: String) {
        val me = Supa.userId ?: return
        scope.launch {
            // Needs android/server-NOT-APPLIED/supabase_migration_v12_android_fcm_tokens.sql (allows kind 'fcm').
            runCatching {
                Supa.insert(
                    "push_tokens",
                    JSONObject().put("user_id", me).put("token", token).put("kind", "fcm").put("updated_at", nowIso()),
                    onConflict = "user_id,kind", merge = true
                )
            }.onFailure { Log.w(TAG, "token not saved (is the v12 fcm migration applied?)", it) }
        }
    }

    fun handle(service: FirebaseMessagingService, data: Map<String, String>) {
        if (!available || Supa.session == null) return
        when (data["type"]) {
            "call" -> data["call_id"]?.let { CallManager.onIncomingPush(it) }
            // Group invite wake-up: never treated as a 1-on-1 call; the group poll finds the invite.
            "group_call" -> com.upappllc.lettalk.group.GroupCallManager.startWatchingIncoming()
            "message" -> scope.launch {
                val id = data["message_id"] ?: return@launch
                val row = runCatching {
                    Supa.select("messages", "select" to "*", "id" to "eq.$id", "limit" to "1").objects().firstOrNull()
                }.getOrNull() ?: return@launch
                MessageNotifier.notify(service.applicationContext, row)
            }
        }
    }
}

/** Receives the wake-up pushes (declared in the manifest; idle unless FCM is configured). */
class PushWakeUpService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        if (PushWakeUp.available) PushWakeUp.saveToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        PushWakeUp.handle(this, message.data)
    }
}
