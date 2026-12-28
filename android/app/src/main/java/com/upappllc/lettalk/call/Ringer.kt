package com.upappllc.lettalk.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.VibrationEffect
import android.os.Vibrator
import com.upappllc.lettalk.data.AppState

/**
 * The phone's own ringtone and vibration for an incoming call, 1-on-1 or group.
 * Sound follows the phone's ring volume. It vibrates unless the phone is on silent or Settings › Vibration is off.
 * With call notifications off, a call that comes in while Let Talk is not open stays quiet.
 */
object Ringer {
    private var tone: Ringtone? = null
    private var vibrator: Vibrator? = null
    val ringing get() = tone != null
    val vibrating get() = vibrator != null

    fun start(context: Context) {
        stop()
        if (!AppState.notifyCalls && !IncomingCallNotifier.appInForeground) return
        runCatching { tone = RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))?.also { it.play() } }
        if (!AppState.vibration || context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT) return
        runCatching {
            val v = context.getSystemService(Vibrator::class.java) ?: return
            // Marked as a ringtone: without that Android stops it when the app isn't on the screen.
            val ring = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            @Suppress("DEPRECATION")
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 900, 1100), 0), ring)
            vibrator = v
        }
    }

    fun stop() {
        runCatching { tone?.stop() }
        tone = null
        runCatching { vibrator?.cancel() }
        vibrator = null
    }
}
