package com.upappllc.lettalk.call

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.upappllc.lettalk.MainActivity
import com.upappllc.lettalk.R
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupStatus
import com.upappllc.lettalk.ui.t

/**
 * Rings on screen when a call comes in while Let Talk is in the background (but still running):
 * a full-screen "Incoming call" notification with Android's own Answer and Decline buttons.
 * Answer opens the call screen (it may have to ask for the microphone); Decline works without opening the app.
 * When the app has been closed, the "Always ready for calls" service (ReadyService) keeps it listening.
 */
object IncomingCallNotifier {
    private const val CHANNEL = "lettalk_incoming"
    private const val ID = 4202
    private const val MISSED_CHANNEL = "lettalk_missed"
    private const val MISSED_ID = 4204
    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, t("Incoming Call"), NotificationManager.IMPORTANCE_HIGH)
            appContext.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    val appInForeground: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun show(callerName: String, video: Boolean, callId: String) {
        if (appInForeground || !AppState.notifyCalls) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            appContext, 1,
            Intent(appContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("call_id", callId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val answer = PendingIntent.getActivity(
            appContext, 2,
            Intent(appContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("call_id", callId).putExtra("answer", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val decline = PendingIntent.getBroadcast(
            appContext, 3, Intent(appContext, DeclineReceiver::class.java).putExtra("call_id", callId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val caller = Person.Builder().setName(callerName.ifBlank { "Let Talk" }).setImportant(true).build()
        val notification = NotificationCompat.Builder(appContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(callerName)
            .setContentText(t(if (video) "Video Call" else "Voice Call"))
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer).setIsVideo(video))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(open, true)
            .setContentIntent(open)
            .setOngoing(true)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(appContext).notify(ID, notification) }
    }

    /**
     * It rang and nobody answered: stays until it is tapped, swiped away or the Calls tab is opened.
     * Also while Let Talk is on the screen: on a locked phone ringing opens Let Talk by itself, and nobody may have been looking.
     */
    fun missed(callerName: String, video: Boolean, callId: String) {
        if (!AppState.notifyCalls) return
        if (Build.VERSION.SDK_INT >= 26) appContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(MISSED_CHANNEL, t("Missed Call"), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            appContext, 4,
            Intent(appContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_calls", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(appContext, MISSED_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(callerName.ifBlank { "Let Talk" })
            .setContentText(t("Missed Call") + " · " + t(if (video) "Video" else "Audio"))
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        // Without the notification permission Android shows nothing; the call is still in the list.
        runCatching { NotificationManagerCompat.from(appContext).notify(callId, MISSED_ID, n) }
    }

    /** The Calls tab is on the screen: they have been seen. Not while Let Talk is in the background or the phone is locked. */
    fun clearMissed() {
        if (!appInForeground || appContext.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        runCatching {
            val manager = appContext.getSystemService(NotificationManager::class.java)
            manager.activeNotifications.filter { it.id == MISSED_ID }.forEach { manager.cancel(it.tag, it.id) }
        }
    }

    /** Android 14 and newer can keep a call from filling the locked screen; then it is only a banner. */
    fun fullScreenAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun cancel() {
        runCatching { NotificationManagerCompat.from(appContext).cancel(ID) }
    }
}

/** "Decline" on the ringing notification. The notification can outlive the app, so the call may be over or unknown by now. */
class DeclineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("call_id") ?: return
        IncomingCallNotifier.cancel()
        if (id.startsWith("group:")) {
            if (GroupCallManager.status == GroupStatus.Incoming && "group:${GroupCallManager.callId}" == id) GroupCallManager.decline()
        } else CallManager.decline(id)
    }
}
