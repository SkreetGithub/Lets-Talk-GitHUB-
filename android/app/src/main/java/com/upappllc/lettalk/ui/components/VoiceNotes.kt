package com.upappllc.lettalk.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

/** Voice messages: AAC in an .m4a file, 44.1 kHz mono — the same format the iPhone records. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L

    var isRecording by mutableStateOf(false)
        private set

    fun start(): Boolean = runCatching {
        val f = File.createTempFile("voice", ".m4a", context.cacheDir)
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioChannels(1)
        r.setAudioSamplingRate(44100)
        r.setAudioEncodingBitRate(96_000)
        r.setOutputFile(f.absolutePath)
        r.prepare()
        r.start()
        recorder = r
        file = f
        startedAt = System.currentTimeMillis()
        isRecording = true
        true
    }.getOrElse { cancel(); false }

    /** Stops and returns the recording, or null if it was shorter than half a second (a tap-tap). */
    fun stop(): ByteArray? {
        val r = recorder ?: return null
        val f = file
        val long = System.currentTimeMillis() - startedAt >= 500
        val ok = runCatching { r.stop() }.isSuccess
        runCatching { r.release() }
        recorder = null
        isRecording = false
        val bytes = if (ok && long && f != null) runCatching { f.readBytes() }.getOrNull() else null
        f?.delete()
        file = null
        return bytes
    }

    fun cancel() {
        runCatching { recorder?.release() }
        recorder = null
        file?.delete()
        file = null
        isRecording = false
    }
}

/** Plays one voice message at a time (from a signed URL). */
object VoiceNotePlayer {
    var playingId by mutableStateOf<String?>(null)
        private set
    private var player: MediaPlayer? = null

    fun toggle(id: String, url: String) {
        if (playingId == id) { stop(); return }
        stop()
        runCatching {
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(url)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener { stop() }
            mp.setOnErrorListener { _, _, _ -> stop(); true }
            mp.prepareAsync()
            player = mp
            playingId = id
        }.onFailure { stop() }
    }

    fun stop() {
        runCatching { player?.release() }
        player = null
        playingId = null
    }
}

/** A picked file's bytes, display name and type (null if unreadable or over `maxBytes`). */
data class PickedFile(val bytes: ByteArray, val name: String, val mimeType: String?)

fun readPickedFile(context: Context, uri: Uri, maxBytes: Int = 25 * 1024 * 1024): PickedFile? = runCatching {
    val resolver = context.contentResolver
    var name = "file"
    var size = -1L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            name = c.getString(0) ?: name
            if (!c.isNull(1)) size = c.getLong(1)
        }
    }
    if (size > maxBytes) return@runCatching null
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
    if (bytes.size > maxBytes) null else PickedFile(bytes, name, resolver.getType(uri))
}.getOrNull()
