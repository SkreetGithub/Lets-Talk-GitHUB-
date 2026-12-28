package com.upappllc.lettalk.call

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Streaming speech recognition for live call translation (iOS SpeechRecognizer).
 *
 * During a call WebRTC owns the microphone, and Android usually gives a second recorder
 * (the speech service) silence. So on Android 13+ the recognizer is FED the call's own
 * microphone audio (WebRTC's recorded samples) through RecognizerIntent.EXTRA_AUDIO_SOURCE.
 * If the phone's recognition service doesn't accept that, or on older Android, it falls back to
 * letting the recognizer open the microphone itself.
 */
class SpeechInput(private val context: Context, duringCall: Boolean = true) {
    sealed class Event {
        data class Partial(val text: String) : Event()
        data class Final(val text: String) : Event()
        /** The session ended (silence, no match, error). `fatal` = permission/unavailable. */
        /** `error`: Android's number (SpeechRecognizer.ERROR_…), 0 when it simply finished. */
        data class Ended(val fatal: Boolean, val error: Int = 0) : Event()
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var feedFromCall = duringCall && Build.VERSION.SDK_INT >= 33
    private var quickFailures = 0
    private var startedAt = 0L

    // The pipe that carries call audio into the recognizer, and the thread that writes it.
    @Volatile private var pipeOut: OutputStream? = null
    private val audioQueue = ArrayBlockingQueue<ByteArray>(64)
    private var writer: Thread? = null
    /** Our copy of the pipe's read end; closed once startListening has handed it to the recognizer. */
    private var pendingReadEnd: ParcelFileDescriptor? = null

    val isAvailable: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(locale: String, onEvent: (Event) -> Unit) {
        main.post { startOnMain(locale, onEvent) }
    }

    private fun startOnMain(locale: String, onEvent: (Event) -> Unit) {
        stopOnMain()
        if (!isAvailable) { onEvent(Event.Ended(fatal = true)); return }
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        if (feedFromCall && Build.VERSION.SDK_INT >= 33) attachCallAudio(intent)

        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                // The recognition service has its own copy of the read end by now.
                runCatching { pendingReadEnd?.close() }
                pendingReadEnd = null
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                best(partialResults)?.let { onEvent(Event.Partial(it)) }
            }
            override fun onResults(results: Bundle?) {
                quickFailures = 0
                best(results)?.let { onEvent(Event.Final(it)) }
                detachCallAudio()
                onEvent(Event.Ended(fatal = false))
            }
            override fun onError(error: Int) {
                detachCallAudio()
                val fatal = error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                // Errors straight away while feeding call audio: this phone's service doesn't take
                // an audio source. Switch to the plain microphone from now on.
                if (feedFromCall && System.currentTimeMillis() - startedAt < 1500 &&
                    error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                ) {
                    if (++quickFailures >= 2) {
                        Log.i("LetTalkSpeech", "recognizer refused call audio (error $error); using the microphone")
                        feedFromCall = false
                    }
                }
                onEvent(Event.Ended(fatal, error))
            }
        })
        startedAt = System.currentTimeMillis()
        runCatching { r.startListening(intent) }.onFailure { onEvent(Event.Ended(fatal = false, error = SpeechRecognizer.ERROR_CLIENT)) }
    }

    private fun attachCallAudio(intent: Intent) {
        if (Build.VERSION.SDK_INT < 33) return
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return
        val rate = 48000
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
        val out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        pipeOut = out
        audioQueue.clear()
        // WebRTC hands over 10 ms chunks on its audio thread; never block it. A separate thread
        // writes into the pipe and drops audio if the recognizer falls behind.
        CallManager.micListener = { data, sampleRate, channels ->
            if (sampleRate == rate) audioQueue.offer(if (channels == 1) data else downmix(data, channels))
        }
        writer = Thread {
            try {
                while (pipeOut === out) {
                    val chunk = audioQueue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    out.write(chunk)
                }
            } catch (_: Exception) {
            }
            runCatching { out.close() }
        }.apply { name = "LetTalkSpeechFeed"; isDaemon = true; start() }
        pendingReadEnd = pipe[0]
    }

    private fun downmix(data: ByteArray, channels: Int): ByteArray {
        val frames = data.size / (2 * channels)
        val out = ByteArray(frames * 2)
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) {
                val idx = (i * channels + c) * 2
                sum += (data[idx].toInt() and 0xff) or (data[idx + 1].toInt() shl 8)
            }
            val v = sum / channels
            out[i * 2] = (v and 0xff).toByte()
            out[i * 2 + 1] = (v shr 8 and 0xff).toByte()
        }
        return out
    }

    private fun detachCallAudio() {
        if (pipeOut != null) CallManager.micListener = null      // only our own: the Translator tab must not deafen a call
        runCatching { pendingReadEnd?.close() }
        pendingReadEnd = null
        val out = pipeOut
        pipeOut = null
        writer?.interrupt()
        writer = null
        runCatching { out?.close() }
    }

    private fun best(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun stop() { main.post { stopOnMain() } }

    /** I'm done talking: what was heard so far still comes as Final. */
    fun finish() { main.post { runCatching { recognizer?.stopListening() } } }

    private fun stopOnMain() {
        detachCallAudio()
        recognizer?.let { r ->
            runCatching { r.cancel() }
            runCatching { r.destroy() }
        }
        recognizer = null
    }
}
