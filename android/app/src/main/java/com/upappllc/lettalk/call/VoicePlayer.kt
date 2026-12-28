package com.upappllc.lettalk.call

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Base64
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Languages
import com.upappllc.lettalk.data.Supa
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume

/**
 * Plays translated speech in the SPEAKER's chosen voice, in the LISTENER's language, through the
 * `speak` Edge Function (Google WaveNet) — iOS TranslatedVoicePlayer. Falls back to the phone's own
 * text-to-speech when there's no voice or the server can't be reached.
 */
object VoicePlayer {
    private lateinit var appContext: Context
    private var player: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private val callAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Speaks `text` with the `speak` function; returns the clip length in seconds. */
    suspend fun speak(text: String, voiceId: String, language: String, inCall: Boolean = true): Double {
        val body = JSONObject().put("action", "speak").put("voice_id", voiceId).put("text", text.take(800)).put("language", language)
        val audio = Supa.function("speak", body).optString("audio")
        val bytes = Base64.decode(audio, Base64.DEFAULT)
        if (bytes.isEmpty()) throw IllegalStateException("no audio")
        val file = withContext(Dispatchers.IO) {
            File.createTempFile("lettalk-voice", ".mp3", appContext.cacheDir).apply { writeBytes(bytes) }
        }
        return withContext(Dispatchers.Main) {
            stop()
            suspendCancellableCoroutine { cont ->
                val mp = MediaPlayer()
                player = mp
                runCatching {
                    if (inCall) mp.setAudioAttributes(callAttributes)
                    mp.setVolume(AppState.volume, AppState.volume)      // Settings › Audio & Video › Volume
                    mp.setDataSource(file.absolutePath)
                    mp.setOnPreparedListener {
                        it.start()
                        if (cont.isActive) cont.resume(it.duration / 1000.0)
                    }
                    mp.setOnCompletionListener { it.release(); file.delete(); if (player === it) player = null }
                    mp.setOnErrorListener { p, _, _ -> p.release(); if (cont.isActive) cont.resume(0.0); true }
                    mp.prepareAsync()
                }.onFailure { if (cont.isActive) cont.resume(0.0) }
            }
        }
    }

    /** The phone's own voice (no Let Talk voice chosen, or the server is unavailable). */
    fun speakWithDeviceVoice(text: String, language: String) {
        val locale = Languages.named(language)?.locale ?: "en-US"
        val say = {
            tts?.language = java.util.Locale.forLanguageTag(locale)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, AppState.volume) }, "lettalk")
        }
        if (tts != null && ttsReady) { say(); return }
        tts = TextToSpeech(appContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) say()
        }
    }

    fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { tts?.stop() }
    }
}
