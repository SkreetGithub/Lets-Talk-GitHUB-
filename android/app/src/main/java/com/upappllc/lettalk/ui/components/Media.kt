package com.upappllc.lettalk.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import coil.compose.AsyncImage
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.ui.openSafely
import com.upappllc.lettalk.ui.theme.LT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/** A stored photo reference ("lettalk-media://…" or a plain link) as a loadable URL. */
@Composable
fun rememberMediaUrl(reference: String?): String? {
    val url by produceState<String?>(null, reference) { value = Db.mediaUrl(reference) }
    return url
}

/** Avatar with the person's photo when they have one, otherwise their initials. */
@Composable
fun PersonAvatar(name: String, photo: String?, size: Dp = 48.dp, online: Boolean = false) {
    val url = rememberMediaUrl(photo)
    if (url == null) {
        Avatar(name, size, online)
        return
    }
    Box {
        AsyncImage(
            model = url,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(CircleShape).background(LT.avatarColor(name))
        )
        if (online) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(size / 4)
                    .clip(CircleShape)
                    .background(Color.White)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(LT.Green)
            )
        }
    }
}

/** Reads a picked photo, fixes its rotation, scales it down and returns JPEG bytes. */
suspend fun loadJpeg(context: Context, uri: Uri, maxSide: Int = 1600, square: Boolean = false): ByteArray? =
    withContext(Dispatchers.IO) {
        runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
            // A 50 MP photo needs 200 MB of memory at full size: read it smaller from the start.
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, size)
            val side = if (square) minOf(size.outWidth, size.outHeight) else maxOf(size.outWidth, size.outHeight)
            var part = 1
            while (side / (part * 2) >= maxSide) part *= 2
            var bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = part }) ?: return@runCatching null
            val rotation = runCatching {
                when (ExifInterface(raw.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }.getOrDefault(0f)
            if (rotation != 0f) {
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation) }, true)
            }
            if (square) {
                val side = minOf(bmp.width, bmp.height)
                bmp = Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
            }
            val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
            if (scale < 1f) bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
            ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                out.toByteArray()
            }
        }.getOrNull()
    }

/**
 * "Take Photo": the phone's own camera app. Returns what to do on a tap. Let Talk holds the camera permission for video calls, and
 * then Android also wants it for this, so it is asked first. The photo is deleted from the phone's cache once it has been read.
 */
@Composable
fun rememberCamera(maxSide: Int = 1600, square: Boolean = false, onRefused: () -> Unit, onBusy: (Boolean) -> Unit, onPhoto: (ByteArray?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Phones with little memory close Let Talk while the camera is open: remember which file it was.
    var waiting by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = waiting?.let(::File)
        waiting = null
        if (file == null || !ok || file.length() == 0L) { file?.delete(); return@rememberLauncherForActivityResult }
        onBusy(true)
        scope.launch {
            val jpeg = loadJpeg(context, Uri.fromFile(file), maxSide, square)
            file.delete()
            onBusy(false)
            onPhoto(jpeg)
        }
    }
    fun open() = openSafely(context) {
        val folder = File(context.cacheDir, "camera").apply { mkdirs() }
        folder.listFiles()?.forEach { it.delete() }
        val file = File(folder, "${UUID.randomUUID()}.jpg")
        waiting = file.path
        camera.launch(FileProvider.getUriForFile(context, context.packageName + ".photos", file))
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) open() else onRefused() }
    return {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) open()
        else permission.launch(Manifest.permission.CAMERA)
    }
}

/** "3:05 PM" today, otherwise a short date — in the app's language. */
fun formatTime(instant: Instant?): String {
    if (instant == null) return ""
    val zone = ZoneId.systemDefault()
    val local = instant.atZone(zone)
    return if (local.toLocalDate() == LocalDate.now(zone)) {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(local)
    } else {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).format(local)
    }
}

fun formatDuration(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)
