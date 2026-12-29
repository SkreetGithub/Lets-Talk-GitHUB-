package com.upappllc.lettalk.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.upappllc.lettalk.MainActivity
import com.upappllc.lettalk.R
import com.upappllc.lettalk.ui.t

/**
 * Keeps a call (microphone) running when Let Talk goes to the background, with an ongoing
 * "Let Talk call" notification, as Android requires.
 */
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = intent?.getStringExtra("name") ?: "Let Talk"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, t("Calls"), NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Let Talk")
            .setContentText(name)
            .setOngoing(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        runCatching { ServiceCompat.startForeground(this, ID, notification, type) }
            .onFailure { stopSelf() }
        if (starting > 0) starting--
        if (!wanted && starting == 0) stopSelf()     // hung up before the service was up
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "lettalk_calls"
        private const val ID = 4201

        // Main thread only. Android closes the whole app when a foreground service is stopped before it has
        // shown its notification, so a hang-up right after the start waits for onStartCommand.
        private var wanted = false
        private var starting = 0

        fun start(context: Context, name: String) {
            wanted = true
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, CallService::class.java).putExtra("name", name))
                starting++
            }
        }

        fun stop(context: Context) {
            wanted = false
            if (starting == 0) runCatching { context.stopService(Intent(context, CallService::class.java)) }
        }
    }
}
