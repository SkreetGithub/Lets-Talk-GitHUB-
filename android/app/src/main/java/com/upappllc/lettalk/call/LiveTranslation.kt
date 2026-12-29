package com.upappllc.lettalk.call

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Language
import com.upappllc.lettalk.data.Languages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Live call translation (port of LiveTranslationSession in LiveTranslation.swift):
 * my speech → speech recognition → `translate` → sent to the other phone over the data channel →
 * shown as a subtitle there and spoken in my chosen voice, in their language.
 *
 * Packets (JSON text, same keys as iOS):
 *   {"type":"lang","lang":"es","voice":"male-3"}                       — my language + voice
 *   {"type":"subtitle","lang":"<target>","source":"<mine>","original":"…","translated":"…","voice":"male-3"}
 */
object LiveTranslation {
    /** On a slow line: words older than this would only confuse. */
    private const val TOO_LATE_MS = 15_000L

    var isActive by mutableStateOf(false)
        private set
    var myLanguage by mutableStateOf(Languages.all[0])
        private set
    var peerLanguage by mutableStateOf<Language?>(null)
        private set
    var subtitle by mutableStateOf("")
        private set
    var mySpeech by mutableStateOf("")
        private set
    var detectedLanguageName by mutableStateOf<String?>(null)
        private set
    var speakAloud by mutableStateOf(true)
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var isMuted by mutableStateOf(false)
        private set
    /** Pieces of my speech on their way to the other person. */
    var working by mutableStateOf(0)
        private set

    private lateinit var speech: SpeechInput
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var debounce: Job? = null
    private var subtitleClear: Job? = null
    private var unduck: Job? = null
    /** What this listening session heard so far, and how much of it went out. Both start empty with every new session. */
    private var heard = ""
    private var lastSent = ""
    private var ignoreSpeechUntil = 0L
    private var failures = 0
    private var peerVoiceId: String? = null
    /** Goes up when translation starts, stops or is muted: what was said before that is not sent any more. */
    private var round = 0
    private val oneByOne = Mutex()

    private val myVoiceId: String? get() = AppState.profile?.effectiveVoiceId

    fun init(context: Context) {
        speech = SpeechInput(context.applicationContext)
    }

    // ------------------------------------------------------------------ Lifecycle

    /** Starts when the call connects (needs the translation consent, like iOS). */
    fun start() {
        if (isActive) return
        if (!AppState.aiConsent) { errorMessage = "Before we translate"; return }
        myLanguage = Languages.named(AppState.language) ?: Languages.all[0]
        isActive = true
        round++
        isMuted = CallManager.muted
        errorMessage = null
        forget()
        failures = 0
        sendLang()
        listen()
    }

    /** The "lang" packet sent at start() is often lost before the channel opens: send it again. */
    fun dataChannelDidOpen() {
        if (isActive) sendLang()
    }

    fun stop() {
        isActive = false
        round++
        isMuted = false
        debounce?.cancel()
        if (::speech.isInitialized) speech.stop()
        VoicePlayer.stop()
        unduck?.cancel()
        CallManager.setRemoteVoiceVolume(1.0)
        peerVoiceId = null
        peerLanguage = null
        detectedLanguageName = null
        mySpeech = ""
        subtitle = ""
        forget()
    }

    fun toggle() = if (isActive) stop() else start()

    /** Mute stops recognition and drops anything not yet sent; unmute listens again. */
    fun applyMute(muted: Boolean) {
        if (muted == isMuted) return
        isMuted = muted
        if (!isActive) return
        if (muted) {
            round++
            debounce?.cancel()
            speech.stop()
            mySpeech = ""
            forget()
        } else {
            forget()
            failures = 0
            listen()
        }
    }

    fun changeMyLanguage(language: Language) {
        if (isActive) endOfSession()      // what I said until now was in the old language
        myLanguage = language
        if (AppState.language != language.code) AppState.changeLanguage(language.code)
        if (!isActive) return
        speech.stop()
        sendLang()
        listen()
    }

    // ------------------------------------------------------------------ My speech -> peer

    private fun listen() {
        if (!isActive || isMuted) return
        speech.start(myLanguage.locale) { event ->
            scope.launch {
                if (!isActive) return@launch
                if (isMuted) { speech.stop(); return@launch }
                when (event) {
                    is SpeechInput.Event.Partial -> { failures = 0; handlePartial(event.text) }
                    is SpeechInput.Event.Final -> {
                        failures = 0
                        handlePartial(event.text)
                        endOfSession()
                    }
                    is SpeechInput.Event.Ended -> {
                        endOfSession()      // it can also end without a final text
                        // The recognizer ends after silence or a final result; restart while the call lasts.
                        if (event.fatal && ++failures >= 3) {
                            // Not "Translating" any more, so say so: "Turn translation on" tries again. Their subtitles still arrive.
                            errorMessage = "Live translation needs microphone and speech recognition access."
                            isActive = false
                            round++
                            return@launch
                        }
                        delay(if (event.fatal) 3000 else 300)
                        if (isActive && !isMuted) listen()
                    }
                }
            }
        }
    }

    /** Emulator tests only: as if the phone had heard this. */
    @androidx.annotation.VisibleForTesting
    internal fun heardForTests(text: String) = handlePartial(text)

    /** Emulator tests only: the recognizer finished, as it does after a pause; the next words come in a new text. */
    @androidx.annotation.VisibleForTesting
    internal fun sessionEndedForTests() = endOfSession()

    private fun forget() {
        debounce?.cancel()
        heard = ""
        lastSent = ""
    }

    /** The recognizer starts a new text after this: send what is left, then compare with nothing. */
    private fun endOfSession() {
        flush()
        forget()
    }

    private fun handlePartial(text: String) {
        if (isMuted || System.currentTimeMillis() < ignoreSpeechUntil) return   // ignore our own TTS echo
        mySpeech = text
        heard = text
        debounce?.cancel()
        debounce = scope.launch {
            delay(700)   // ~0.7 s of stable text
            flush()
        }
    }

    private fun flush() {
        if (isMuted) return
        val text = heard.trim()
        if (text.isEmpty() || text == lastSent) return
        // Only what's new since the last flush, so translation goes out in short chunks.
        val chunk = NewWords.of(lastSent, text)
        lastSent = text
        val target = peerLanguage?.code ?: (if (myLanguage.code == "en") "es" else "en")
        if (chunk.isEmpty()) return
        val source = myLanguage.code
        val mine = round
        val said = System.currentTimeMillis()
        // On its own, not in the waiting job above: the next word I say cancels that one, and with it went what was just being
        // translated (lost words and a false "unavailable"). One after the other, so the words arrive in the order I said them.
        scope.launch {
            working++
            try {
                oneByOne.withLock {
                    var text: String? = null
                    for (attempt in 1..2) {
                        if (mine != round || System.currentTimeMillis() - said > TOO_LATE_MS) break
                        text = runCatching { withTimeout(8_000) { Db.translate(chunk, source, target).text } }.getOrNull()?.ifBlank { null }
                        if (text != null) break
                        if (attempt == 1) delay(1_000)
                    }
                    if (mine != round) return@withLock
                    if (text == null) { errorMessage = "Translation is unavailable right now."; return@withLock }
                    errorMessage = null
                    val packet = JSONObject().put("type", "subtitle").put("lang", target).put("source", source)
                        .put("original", chunk).put("translated", text)
                    myVoiceId?.let { packet.put("voice", it) }
                    CallManager.sendData(packet.toString())
                }
            } finally { working-- }
        }
    }

    private fun sendLang() {
        val packet = JSONObject().put("type", "lang").put("lang", myLanguage.code)
        myVoiceId?.let { packet.put("voice", it) }
        CallManager.sendData(packet.toString())
    }

    // ------------------------------------------------------------------ Peer -> me

    fun handleIncoming(o: JSONObject) {
        when (o.optString("type")) {
            "lang" -> {
                Languages.named(o.optString("lang"))?.let {
                    peerLanguage = it
                    detectedLanguageName = it.name
                }
                o.optString("voice").ifEmpty { null }?.let { peerVoiceId = it }
            }
            "subtitle" -> {
                val text = o.optString("translated")
                if (text.isEmpty()) return
                Languages.named(o.optString("source"))?.let { detectedLanguageName = it.name }
                subtitle = text
                subtitleClear?.cancel()
                subtitleClear = scope.launch { delay(6000); subtitle = "" }
                if (speakAloud) speak(text, o.optString("voice").ifEmpty { null } ?: peerVoiceId)
            }
        }
    }

    /** Speaks their translated words in THEIR chosen voice, in MY language; ducks their real voice. */
    private fun speak(text: String, voiceId: String?) {
        if (!AppState.speakTranslations) return
        val estimate = (text.length * 0.08 + 0.8)
        ignoreSpeechUntil = System.currentTimeMillis() + (estimate * 1000).toLong()
        duck(estimate)
        if (voiceId == null) {
            VoicePlayer.speakWithDeviceVoice(text, myLanguage.code)
            return
        }
        scope.launch {
            runCatching { VoicePlayer.speak(text, voiceId, myLanguage.code) }
                .onSuccess { seconds ->
                    ignoreSpeechUntil = maxOf(ignoreSpeechUntil, System.currentTimeMillis() + ((seconds + 0.5) * 1000).toLong())
                    duck(seconds + 0.3)
                }
                .onFailure { VoicePlayer.speakWithDeviceVoice(text, myLanguage.code) }
        }
    }

    /** Demo mode only: show a subtitle as if the other phone had sent it. */
    fun demoSubtitle(text: String, from: String) {
        detectedLanguageName = from
        subtitle = text
    }

    private fun duck(seconds: Double) {
        CallManager.setRemoteVoiceVolume(0.25)
        unduck?.cancel()
        unduck = scope.launch {
            delay((maxOf(0.5, seconds) * 1000).toLong())
            CallManager.setRemoteVoiceVolume(1.0)
        }
    }
}
