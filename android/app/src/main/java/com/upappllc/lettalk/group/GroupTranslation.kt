package com.upappllc.lettalk.group

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.upappllc.lettalk.call.SpeechInput
import com.upappllc.lettalk.call.VoicePlayer
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Languages
import com.upappllc.lettalk.demo.Demo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Translation in group calls (spec §5): "send once, translate on receive".
 * My speech → one `subtitle` packet {source, original, voice, seq} to every peer (no translation);
 * each receiver translates into its own language, shows it under that speaker's tile, and voices
 * only the ACTIVE speaker, one clip at a time (queue ≤ 3, items older than 8 s dropped), ducking
 * that speaker's real voice to 25 % meanwhile.
 */
object GroupTranslation {
    private lateinit var speech: SpeechInput
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var active by mutableStateOf(false)
        private set
    var speakAloud by mutableStateOf(true)
    var mySpeech by mutableStateOf("")
        private set

    private var muted = false
    private var seq = 0
    private var lastSent = ""
    private var debounce: Job? = null
    private var ignoreUntil = 0L
    private val clearJobs = mutableMapOf<String, Job>()
    private val voices = mutableMapOf<String, String>()      // peer → their voice slot
    private val seen = mutableSetOf<String>()                // sender + seq

    private data class Clip(val speaker: String, val text: String, val voice: String?, val at: Long)
    private val queue = ArrayDeque<Clip>()
    private var playing: Clip? = null

    fun init(context: Context) { speech = SpeechInput(context.applicationContext) }

    private val myLang get() = AppState.language
    private val myLocale get() = Languages.named(AppState.language)?.locale ?: "en-US"

    fun start() {
        if (active) return
        active = true
        muted = false
        seq = 0
        lastSent = ""
        if (!Demo.on && AppState.aiConsent) listen()
    }

    fun stop() {
        active = false
        debounce?.cancel()
        if (::speech.isInitialized) speech.stop()
        queue.clear()
        playing = null
        VoicePlayer.stop()
        clearJobs.values.forEach { it.cancel() }; clearJobs.clear()
        voices.clear(); seen.clear()
        mySpeech = ""
    }

    fun applyMute(value: Boolean) {
        muted = value
        if (!active || Demo.on) return
        if (value) { debounce?.cancel(); speech.stop(); mySpeech = ""; lastSent = "" } else listen()
    }

    fun sendLang(send: (JSONObject) -> Unit) {
        val o = JSONObject().put("type", "lang").put("lang", myLang)
        AppState.profile?.effectiveVoiceId?.let { o.put("voice", it) }
        AppState.profile?.name?.let { o.put("name", it) }
        send(o)
    }

    // ------------------------------------------------------------------ Me → everyone

    private fun listen() {
        if (!active || muted) return
        speech.start(myLocale) { e ->
            scope.launch {
                if (!active || muted) return@launch
                when (e) {
                    is SpeechInput.Event.Partial -> heard(e.text)
                    is SpeechInput.Event.Final -> { heard(e.text); debounce?.cancel(); flush(); lastSent = "" }
                    is SpeechInput.Event.Ended -> { delay(if (e.fatal) 3000 else 300); if (active && !muted) listen() }
                }
            }
        }
    }

    private fun heard(text: String) {
        if (System.currentTimeMillis() < ignoreUntil) return   // echo guard while a translation plays
        mySpeech = text
        debounce?.cancel()
        debounce = scope.launch { delay(700); flush() }
    }

    private fun flush() {
        val text = mySpeech.trim()
        if (text.isEmpty() || text == lastSent || muted) return
        val chunk = if (text.startsWith(lastSent)) text.removePrefix(lastSent).trim() else text
        lastSent = text
        if (chunk.isEmpty()) return
        val o = JSONObject().put("type", "subtitle").put("source", myLang).put("original", chunk).put("seq", ++seq)
        AppState.profile?.effectiveVoiceId?.let { o.put("voice", it) }
        GroupCallManager.broadcast(o)
    }

    // ------------------------------------------------------------------ Them → me

    fun onPacket(from: String, o: JSONObject) {
        when (o.optString("type")) {
            "lang" -> o.optString("voice").ifEmpty { null }?.let { voices[from] = it }
            "subtitle" -> {
                val key = "$from:${o.optInt("seq")}"
                if (!seen.add(key)) return
                val original = o.optString("original").ifEmpty { return }
                val source = o.optString("source").ifEmpty { null }
                val voice = o.optString("voice").ifEmpty { null } ?: voices[from]
                scope.launch {
                    val text = if (source != null && source.take(2) == myLang) original
                    else runCatching { Db.translate(original, source, myLang).text }.getOrDefault(original).ifBlank { original }
                    show(from, text)
                    if (speakAloud && AppState.speakTranslations) enqueue(Clip(from, text, voice, System.currentTimeMillis()))
                }
            }
        }
    }

    private fun show(from: String, text: String) {
        GroupCallManager.setSubtitle(from, text)
        clearJobs[from]?.cancel()
        clearJobs[from] = scope.launch { delay(6000); GroupCallManager.setSubtitle(from, null) }
    }

    private fun enqueue(clip: Clip) {
        // Only the active speaker is voiced: drop not-yet-started clips from anyone else.
        queue.removeAll { it.speaker != clip.speaker }
        queue.addLast(clip)
        while (queue.size > 3) queue.removeFirst()
        if (playing == null) playNext()
    }

    private fun playNext() {
        val now = System.currentTimeMillis()
        while (queue.isNotEmpty() && now - queue.first().at > 8_000) queue.removeFirst()
        val clip = queue.removeFirstOrNull() ?: run { playing = null; return }
        playing = clip
        scope.launch {
            val estimate = clip.text.length * 0.08 + 0.8
            ignoreUntil = System.currentTimeMillis() + (estimate * 1000).toLong()
            GroupCallManager.setVolume(clip.speaker, 0.25)
            val seconds = if (clip.voice != null) runCatching { VoicePlayer.speak(clip.text, clip.voice, myLang) }.getOrNull() else null
            if (seconds == null) VoicePlayer.speakWithDeviceVoice(clip.text, myLang)
            val length = seconds ?: estimate
            ignoreUntil = maxOf(ignoreUntil, System.currentTimeMillis() + ((length + 0.5) * 1000).toLong())
            delay(((length + 0.3) * 1000).toLong())
            GroupCallManager.setVolume(clip.speaker, 1.0)
            playing = null
            playNext()
        }
    }

    /** Demo mode only: a translated line under a tile. */
    fun demoLine(from: String, text: String) = show(from, text)
}
