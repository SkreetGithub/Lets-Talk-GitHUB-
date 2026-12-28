package com.upappllc.lettalk.data

import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizerOptionsInterface
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Printed text in a picture, read on the phone itself: the picture is not uploaded. The reader's files are part of the app, so it works without internet. */
object PictureText {
    /** This reader doesn't know Cyrillic and Arabic letters; it would answer with nonsense. */
    fun canRead(language: String) = language !in setOf("ru", "ar")

    /** The text, a line per line; empty when there is none. Throws when the picture can't be read. */
    suspend fun read(jpeg: ByteArray, language: String): String {
        val picture = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) } ?: error("not a picture")
        val options: TextRecognizerOptionsInterface = when (language) {
            "zh" -> ChineseTextRecognizerOptions.Builder().build()
            "ja" -> JapaneseTextRecognizerOptions.Builder().build()
            "ko" -> KoreanTextRecognizerOptions.Builder().build()
            "hi" -> DevanagariTextRecognizerOptions.Builder().build()
            else -> TextRecognizerOptions.DEFAULT_OPTIONS
        }
        val reader = TextRecognition.getClient(options)
        return suspendCancellableCoroutine { waiting ->
            reader.process(InputImage.fromBitmap(picture, 0)).addOnCompleteListener { done ->
                reader.close()
                if (!waiting.isActive) return@addOnCompleteListener
                val e = done.exception
                if (done.isSuccessful) waiting.resume(done.result.text.trim()) else waiting.resumeWithException(e ?: IllegalStateException("not read"))
            }
        }
    }
}
