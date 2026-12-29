package com.upappllc.lettalk.ready

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.upappllc.lettalk.MainActivity
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.R
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.IncomingCallNotifier
import com.upappllc.lettalk.call.Signaling
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.objects
import com.upappllc.lettalk.demo.Demo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * "Always ready for calls" — how an Android phone rings when Let Talk is closed, WITHOUT Firebase.
 *
 * A low-power foreground service (Android requires its small persistent notification) that keeps
 * ONE Supabase Realtime websocket open, subscribed to new `calls` rows where I'm the callee and new
 * `messages` rows where I'm the receiver (RLS still applies: the server only sends my own rows).
 *  - A new call → CallManager rings: ringtone + full-screen call notification (+ Android's call system).
 *  - A new message → a normal notification, when the app isn't open.
 * As a safety net it also polls (every 15 s for calls until Realtime has proven itself, then every 60 s),
 * because Realtime only delivers once `calls`/`messages` are in the realtime publication
 * (android/server-NOT-APPLIED/supabase_migration_v11_realtime_calls_messages.sql, not applied yet).
 *
 * Restarts on boot (BootReceiver) and is START_STICKY, so it comes back if the system stops it.
 */
class ReadyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var socket: WebSocket? = null
    private var heartbeat: Job? = null
    private var pollJob: Job? = null
    private val ref = AtomicInteger(1)
    private var realtimeWorks = false
    private var blocksKnown = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!shouldRun(this)) { stopSelf(); return START_NOT_STICKY }
        startInForeground()
        if (socket == null) connect()
        if (pollJob?.isActive != true) startPolling()
        // Group invites (flag on): polled by GroupCallManager while this service keeps Let Talk alive.
        com.upappllc.lettalk.group.GroupCallManager.startWatchingIncoming()
        return START_STICKY
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, t("Ready for calls"), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) }
            )
        }
        val open = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Let Talk")
            .setContentText(t("Ready for calls"))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        runCatching { ServiceCompat.startForeground(this, ID, n, type) }
            .onFailure { Log.w(TAG, "foreground start refused", it); stopSelf() }
    }

    // ------------------------------------------------------------------ Realtime (Phoenix protocol)

    private fun connect() {
        val me = Supa.userId ?: return
        val wsUrl = Supa.url.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") +
            "/realtime/v1/websocket?apikey=${Supa.anonKey}&vsn=1.0.0"
        val request = Request.Builder().url(wsUrl).build()
        socket = Supa.http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    val token = runCatching { Supa.accessToken() }.getOrNull() ?: return@launch
                    val changes = JSONArray()
                        .put(JSONObject().put("event", "INSERT").put("schema", "public").put("table", "calls").put("filter", "callee_id=eq.$me"))
                        .put(JSONObject().put("event", "INSERT").put("schema", "public").put("table", "messages").put("filter", "receiver_id=eq.$me"))
                    val config = JSONObject()
                        .put("broadcast", JSONObject().put("self", false))
                        .put("presence", JSONObject().put("key", ""))
                        .put("postgres_changes", changes)
                    val join = JSONObject().put("topic", topic(me)).put("event", "phx_join")
                        .put("payload", JSONObject().put("config", config).put("access_token", token))
                        .put("ref", ref.getAndIncrement().toString()).put("join_ref", "1")
                    webSocket.send(join.toString())
                    startHeartbeat(webSocket, me)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return
                if (o.optString("event") != "postgres_changes") return
                val data = o.optJSONObject("payload")?.optJSONObject("data") ?: return
                val record = data.optJSONObject("record") ?: return
                realtimeWorks = true
                scope.launch {
                    when (data.optString("table")) {
                        "calls" -> if (record.optString("status") == "initiated") CallManager.onIncomingPush(record.getString("id"))
                        "messages" -> notifyMessage(record)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = reconnectLater()
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = reconnectLater()
        })
    }

    private fun topic(me: String) = "realtime:lettalk-ready-$me"

    private fun startHeartbeat(ws: WebSocket, me: String) {
        heartbeat?.cancel()
        heartbeat = scope.launch {
            var beats = 0
            while (isActive) {
                delay(25_000)
                ws.send(JSONObject().put("topic", "phoenix").put("event", "heartbeat").put("payload", JSONObject())
                    .put("ref", ref.getAndIncrement().toString()).toString())
                // Keep the Realtime session's JWT fresh (access tokens last an hour).
                if (++beats % 60 == 0) {
                    runCatching { Supa.accessToken() }.getOrNull()?.let { token ->
                        ws.send(JSONObject().put("topic", topic(me)).put("event", "access_token")
                            .put("payload", JSONObject().put("access_token", token)).put("ref", ref.getAndIncrement().toString()).toString())
                    }
                }
            }
        }
    }

    private fun reconnectLater() {
        heartbeat?.cancel()
        socket = null
        realtimeWorks = false      // back to asking every 15 s until it delivers again
        scope.launch {
            delay(5_000)
            if (shouldRun(this@ReadyService) && socket == null) connect()
        }
    }

    // ------------------------------------------------------------------ Polling safety net

    private fun startPolling() {
        pollJob = scope.launch {
            var tick = 0
            var wait = 1_000L      // right away the first time: after a restart somebody may be calling already
            while (isActive) {
                delay(wait)
                wait = if (realtimeWorks) 60_000 else 15_000
                if (Supa.userId == null) continue
                if (!CallManager.isBusy) {
                    runCatching { Signaling.incomingCalls() }.getOrNull()?.forEach { CallManager.onIncomingPush(it.id) }
                }
                // Android ended Let Talk or the phone restarted: nobody has asked yet whom I blocked.
                if (!blocksKnown) blocksKnown = Db.refreshBlocks()
                if (lastCheck() == null) checkedAt(Supa.serverNow())     // the first time on this phone: only messages from now on
                if (tick++ % 4 == 0 && blocksKnown && !IncomingCallNotifier.appInForeground) checkNewMessages()
            }
        }
    }

    private val saved by lazy { getSharedPreferences("lettalk_ready", MODE_PRIVATE) }
    private fun lastCheck(): Instant? = runCatching { saved.getString("checked_${Supa.userId}", null)?.let { Instant.parse(it) } }.getOrNull()
    private fun checkedAt(time: Instant) = saved.edit().putString("checked_${Supa.userId}", time.toString()).apply()

    private suspend fun checkNewMessages() {
        val me = Supa.userId ?: return
        // Saved on the phone: messages from while Let Talk was ended or the phone was off still notify. A week at most.
        val asked = Supa.serverNow()
        val since = maxOf(lastCheck() ?: asked, asked.minus(Duration.ofDays(7)))
        runCatching {
            Supa.select("messages", "select" to "*", "receiver_id" to "eq.$me", "read_at" to "is.null",
                "timestamp" to "gt.$since", "order" to "timestamp.desc", "limit" to "20").objects().asReversed()
        }.getOrNull()?.let { new ->
            checkedAt(asked)   // only when it worked: messages from while the internet was gone still notify
            new.forEach { notifyMessage(it) }
        }
    }

    private suspend fun notifyMessage(record: JSONObject) {
        if (!blocksKnown) blocksKnown = Db.refreshBlocks()
        if (blocksKnown) MessageNotifier.notify(this, record)      // otherwise the next check brings it
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping Let Talk away keeps this service; make sure it's still running.
        if (shouldRun(this)) start(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        heartbeat?.cancel()
        pollJob?.cancel()
        runCatching { socket?.close(1000, "bye") }
        socket = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LetTalkReady"
        private const val CHANNEL = "lettalk_ready"
        private const val ID = 4203

        fun shouldRun(context: Context): Boolean =
            !Demo.on && Supa.isConfigured && Supa.session != null && AppState.alwaysReady

        /** Starts (or keeps) the service when the setting is on and someone is signed in. */
        fun start(context: Context) {
            if (!shouldRun(context)) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ReadyService::class.java)) }
                .onFailure { Log.w(TAG, "couldn't start", it) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ReadyService::class.java)) }
        }

        fun isIgnoringBatteryOptimizations(context: Context): Boolean =
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
    }
}

/** "New message" notifications, from the Ready service (Realtime/polling) or a push wake-up. */
object MessageNotifier {
    private const val MESSAGES = "lettalk_messages"
    private val notified = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    suspend fun notify(context: Context, record: JSONObject) {
        if (IncomingCallNotifier.appInForeground || !AppState.notifyMessages) return
        val id = record.optString("id")
        if (!notified.add(id)) return
        val senderId = record.optString("sender_id").lowercase()
        if (senderId in AppState.blocked) return
        val name = Db.profiles(listOf(senderId))[senderId]?.name ?: "Let Talk"
        val body = com.upappllc.lettalk.data.messageLabel(record.optString("type"))?.let { t(it) } ?: inMyLanguage(record)
        val open = PendingIntent.getActivity(
            context, senderId.hashCode(),
            Intent(context, MainActivity::class.java).putExtra("open_chat", senderId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        if (Build.VERSION.SDK_INT >= 26) {
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(MESSAGES, t("Messages"), NotificationManager.IMPORTANCE_HIGH))
        }
        val n = NotificationCompat.Builder(context, MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(name)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(senderId.hashCode(), n) }
    }

    /** iPhones get this from the server. The original after 8 seconds or without internet: a message is never held back. */
    private suspend fun inMyLanguage(record: JSONObject): String {
        val original = record.optString("content")
        if (!AppState.autoTranslate || !AppState.aiConsent || record.optString("type", "text") != "text") return original
        val meta = record.optJSONObject("metadata") ?: runCatching { JSONObject(record.optString("metadata")) }.getOrNull()
        val from = meta?.optString("lang")?.ifBlank { null }
        if (original.isBlank() || from == null || from.take(2) == AppState.language) return original
        val target = AppState.language
        val text = runCatching { kotlinx.coroutines.withTimeout(8_000) { Db.translate(original, from, target).text } }.getOrNull()?.ifBlank { null } ?: return original
        com.upappllc.lettalk.data.MessageTranslator.remember(original, from, text, target)
        return text
    }
}

/** Brings "Always ready for calls" back after the phone restarts or Let Talk is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> ReadyService.start(context)
        }
    }
}
