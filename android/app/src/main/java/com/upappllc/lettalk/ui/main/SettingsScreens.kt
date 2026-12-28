package com.upappllc.lettalk.ui.main

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.upappllc.lettalk.call.VideoQuality
import com.upappllc.lettalk.call.IncomingCallNotifier
import com.upappllc.lettalk.call.VoicePlayer
import com.upappllc.lettalk.ready.ReadyService
import com.upappllc.lettalk.group.GroupSignaling
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Languages
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.data.TranslationFile
import com.upappllc.lettalk.data.TranslatorStore
import com.upappllc.lettalk.data.UserFacingException
import com.upappllc.lettalk.ui.auth.PRIVACY_URL
import com.upappllc.lettalk.ui.auth.ResetPasswordDialog
import com.upappllc.lettalk.ui.auth.SUPPORT_URL
import com.upappllc.lettalk.ui.auth.TERMS_URL
import com.upappllc.lettalk.ui.components.PersonAvatar
import com.upappllc.lettalk.ui.components.SettingsGroup
import com.upappllc.lettalk.ui.components.SettingsRow
import com.upappllc.lettalk.ui.components.loadJpeg
import com.upappllc.lettalk.ui.components.rememberCamera
import com.upappllc.lettalk.ui.ltr
import com.upappllc.lettalk.ui.openSafely
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.L10n
import com.upappllc.lettalk.R
import androidx.compose.material.icons.filled.Explore
import com.upappllc.lettalk.ui.theme.AppTheme
import com.upappllc.lettalk.ui.theme.BubbleColor
import com.upappllc.lettalk.ui.theme.CallBackground
import com.upappllc.lettalk.ui.theme.LT
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.upappllc.lettalk.ui.openAppSettings
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The QR code holds `lettalk:add:<user id>` (iOS LetTalkQR). */
object LetTalkQR {
    const val PREFIX = "lettalk:add:"
    fun payload(userId: String) = PREFIX + userId.lowercase()
    fun userId(payload: String): String? {
        val text = payload.trim()
        if (!text.lowercase().startsWith(PREFIX)) return null
        val id = text.substring(PREFIX.length)
        return runCatching { java.util.UUID.fromString(id); id.lowercase() }.getOrNull()
    }

    /** The code in a saved photo or screenshot, also a small one in a big photo, or light on dark. Null when there is none. */
    suspend fun read(jpeg: ByteArray): String? = withContext(Dispatchers.Default) {
        val full = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@withContext null
        for (side in listOf(2000, 1000, 500)) {
            val scale = side.toFloat() / maxOf(full.width, full.height)
            if (scale > 1f && side != 500) continue
            val b = if (scale < 1f) Bitmap.createScaledBitmap(full, maxOf(1, (full.width * scale).toInt()), maxOf(1, (full.height * scale).toInt()), true) else full
            val pixels = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            val source = RGBLuminanceSource(b.width, b.height, pixels)
            for (s in listOf(source, source.invert())) {
                runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(s)), mapOf(DecodeHintType.TRY_HARDER to true)).text }
                    .getOrNull()?.let { return@withContext it }
            }
        }
        null
    }

    fun bitmap(text: String, size: Int = 720): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
        return bmp
    }
}

/** Settings: a menu with arrows into each page, same layout as the iPhone app. */
@Composable
fun SettingsScreen(onSignedOut: () -> Unit, onChangeNumber: () -> Unit, onShowTour: () -> Unit = {}) {
    var page by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var resetOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val profile = AppState.profile

    // The phone's Back goes from a Settings page to Settings, not out of the app.
    BackHandler(enabled = page != null) { page = null }

    when (page) {
        "appearance" -> { AppearancePage(onBack = { page = null }, onStyle = { page = "style" }); return }
        "style" -> { BackHandler { page = "appearance" }; ChatCallStylePage(onBack = { page = "appearance" }); return }
        "data" -> { DataPage(onBack = { page = null }); return }
        "language" -> { LanguagePage(onBack = { page = null }); return }
        "number" -> { MyNumberPage(onBack = { page = null }, onChange = onChangeNumber); return }
        "qr" -> { MyQrPage(onBack = { page = null }); return }
        "profile" -> { EditProfilePage(onBack = { page = null }); return }
        "voice" -> { VoicePage(onBack = { page = null }); return }
        "privacy" -> { PrivacyPage(onBack = { page = null }); return }
        "blocked" -> { BlockedPage(onBack = { page = null }); return }
        "audio" -> { AudioPage(onBack = { page = null }); return }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        LargeTitle(t("Settings"))
        SettingsGroup {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { page = "profile" }.padding(14.dp)
            ) {
                PersonAvatar(profile?.name ?: "?", profile?.photoUrl, 56.dp)
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(profile?.name ?: "", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text(profile?.email ?: "", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                    Text(t("Tap to edit profile"), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
                Icon(Icons.Filled.Edit, null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        SettingsGroup {
            SettingsRow(Icons.Filled.PhoneAndroid, LT.Green, t("My Let Talk Number"), profile?.phone?.ifBlank { null }?.let(::ltr) ?: t("No number yet")) { page = "number" }
            SettingsRow(Icons.Filled.QrCode2, Color.Black, t("My QR Code"), showDivider = false) { page = "qr" }
        }
        SettingsGroup {
            SettingsRow(Icons.Filled.Palette, LT.Purple, t("Appearance"), t(AppTheme.current.title)) { page = "appearance" }
            SettingsRow(Icons.Filled.Language, LT.Blue, t("Language & Translation"), Languages.named(AppState.language)?.native) { page = "language" }
            SettingsRow(Icons.Filled.RecordVoiceOver, LT.Purple, t("Translated Voice"), voiceLabel(profile?.effectiveVoiceId)) { page = "voice" }
            SettingsRow(Icons.AutoMirrored.Filled.VolumeUp, LT.Red, t("Audio & Video")) { page = "audio" }
            SettingsRow(Icons.Filled.PrivacyTip, Color(0xFF5856D6), t("Privacy & Safety")) { page = "privacy" }
            SettingsRow(Icons.Filled.Block, Color(0xFF5856D6), t("Blocked Users")) { page = "blocked" }
            SettingsRow(Icons.Filled.Storage, Color.Gray, t("Data & Storage"), showDivider = false) { page = "data" }
        }
        SettingsGroup(L10n.string(R.string.tour_help)) {
            SettingsRow(Icons.Filled.Explore, LT.Orange, L10n.string(R.string.tour_show_me), showDivider = false) { onShowTour() }
        }
        SettingsGroup {
            SettingsRow(Icons.Filled.PrivacyTip, Color.Gray, t("Privacy Policy")) { openSafely(context) { uri.openUri(PRIVACY_URL) } }
            SettingsRow(Icons.AutoMirrored.Filled.Help, Color(0xFF00B4D8), t("Terms of Service")) { openSafely(context) { uri.openUri(TERMS_URL) } }
            SettingsRow(Icons.AutoMirrored.Filled.Help, Color(0xFF00B4D8), t("Contact Support"), showDivider = false) { openSafely(context) { uri.openUri(SUPPORT_URL) } }
        }
        SettingsGroup(t("Account")) {
            SettingsRow(Icons.Filled.Key, LT.Blue, t("Reset Password")) { resetOpen = true }
            SettingsRow(Icons.AutoMirrored.Filled.Logout, LT.Orange, t("Sign Out"), showArrow = false) { if (!busy) confirm = "signout" }
            SettingsRow(Icons.Filled.Delete, LT.Red, t("Delete Account"), titleColor = LT.Red, showArrow = false, showDivider = false) { if (!busy) confirm = "delete" }
        }
        Text(
            t("Permanently deletes your account and all of your data. This cannot be undone."),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
            modifier = Modifier.padding(horizontal = 28.dp)
        )
        if (busy) CircularProgressIndicator(Modifier.padding(28.dp))
        Spacer(Modifier.height(32.dp))
    }

    // A box, not a line at the end of the page: on a small phone nobody would see it there.
    error?.let {
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text(t("Something Went Wrong")) },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { error = null }) { Text(t("OK")) } }
        )
    }
    if (resetOpen) ResetPasswordDialog(initialEmail = profile?.email ?: "", onDismiss = { resetOpen = false })
    when (confirm) {
        "signout" -> AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(t("Sign Out")) },
            text = { Text(t("Are you sure you want to sign out?")) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    busy = true
                    scope.launch { GroupSignaling.unregisterDevice(context); Db.signOut(); onSignedOut() }
                }) { Text(t("Sign Out"), color = LT.Red) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(t("Cancel")) } }
        )
        "delete" -> AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(t("Delete Account")) },
            text = { Text(t("This action cannot be undone. Your account, messages, contacts and call history will be permanently deleted.")) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    busy = true; error = null
                    scope.launch {
                        runCatching { Db.deleteAccount() }
                            .onSuccess { onSignedOut() }
                            .onFailure { error = t("Please check your connection and try again.") }
                        busy = false
                    }
                }) { Text(t("Delete"), color = LT.Red) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(t("Cancel")) } }
        )
    }
}

private fun voiceLabel(id: String?): String? {
    id ?: return null
    val (gender, n) = id.split("-").let { it[0] to it.getOrNull(1) }
    return t(if (gender == "female") "Female" else "Male") + " " + (n ?: "")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } }
            )
        }
    ) { p ->
        Column(Modifier.padding(p).consumeWindowInsets(p).imePadding().fillMaxSize().verticalScroll(rememberScrollState())) { content() }
    }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(title, modifier = Modifier.weight(1f), fontSize = 16.sp)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Footnote(text: String) {
    Text(
        text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)
    )
}

/** Light, dark or like the phone, and seven colors. Changes at once; saved with the account when there is internet. */
@Composable
private fun AppearancePage(onBack: () -> Unit, onStyle: () -> Unit) {
    val scope = rememberCoroutineScope()
    SubPage(t("Appearance"), onBack) {
        SettingsGroup(t("Theme")) {
            AppTheme.entries.forEach { theme ->
                val on = AppTheme.current == theme
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = on) {
                            AppState.changeTheme(theme.id)
                            scope.launch { runCatching { Db.saveTheme() } }      // without internet: at the next start
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Box(Modifier.size(30.dp).background(Brush.linearGradient(theme.swatch), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(theme.icon, null, tint = Color.White, modifier = Modifier.size(17.dp))
                    }
                    Text(t(theme.title), fontSize = 16.sp, modifier = Modifier.padding(start = 14.dp).weight(1f))
                    if (on) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Footnote(t("Light and Dark change the whole app. Color themes also change buttons, switches and the tab bar."))
        SettingsGroup {
            SettingsRow(Icons.Filled.Forum, LT.Blue, t("Chat & Call Style"), showDivider = false) { onStyle() }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** My message bubbles (color, corners, letter size) and the color behind voice calls. Saved with the account, so the iPhone shows the same. */
@Composable
private fun ChatCallStylePage(onBack: () -> Unit) {
    val account = rememberAccountSwitches()
    SubPage(t("Chat & Call Style"), onBack) {
        account.error?.let { Text(it, color = LT.Red, modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)) }
        SettingsGroup(t("Chat Bubbles")) {
            // How it looks, right here.
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.CenterEnd) {
                Surface(shape = RoundedCornerShape(AppState.bubbleCorner.dp), color = BubbleColor.current.color) {
                    Text(t("Sent Messages"), color = Color.White, fontSize = AppState.bubbleFont.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp))
                }
            }
            BubbleColor.entries.chunked(4).forEach { line ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    line.forEach { c ->
                        val on = BubbleColor.current == c
                        Box(
                            Modifier.weight(1f).height(56.dp).selectable(selected = on) { account.save("chatBubbles", "sentColor", c.id) }.semantics { contentDescription = t(c.title) },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(Modifier.size(40.dp).background(c.color, CircleShape), contentAlignment = Alignment.Center) {
                                if (on) Icon(Icons.Filled.Check, null, tint = Color.White)
                            }
                        }
                    }
                }
            }
            SliderRow(t("Corner Radius"), AppState.bubbleCorner.toFloat(), 8f..24f, 7, account.error, { "${it.roundToInt()}" }) { account.save("chatBubbles", "cornerRadius", it.roundToInt()) }
            SliderRow(t("Font Size"), AppState.bubbleFont.toFloat(), 12f..20f, 7, account.error, { "${it.roundToInt()}" }) { account.save("chatBubbles", "fontSize", it.roundToInt()) }
        }
        SettingsGroup(t("Call Interface")) {
            Spacer(Modifier.height(8.dp))
            CallBackground.entries.chunked(3).forEach { line ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    line.forEach { c ->
                        val on = CallBackground.current == c
                        Column(
                            Modifier.weight(1f).selectable(selected = on) { account.save("callInterface", "background", c.id) }.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(Modifier.fillMaxWidth().height(40.dp).background(c.brush, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                                if (on) Icon(Icons.Filled.Check, null, tint = Color.White)
                            }
                            Text(t(c.title), fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Follows the finger; saved when it is let go. When saving failed (`error` changes) it goes back to what is really saved. */
@Composable
private fun SliderRow(title: String, saved: Float, range: ClosedFloatingPointRange<Float>, steps: Int, error: String?, shown: (Float) -> String, onSave: (Float) -> Unit) {
    var value by remember(saved, error) { mutableStateOf(saved) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row {
            Text(title, fontSize = 16.sp, modifier = Modifier.weight(1f))
            Text(shown(value), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
        Slider(
            value = value, onValueChange = { value = it }, valueRange = range, steps = steps,
            onValueChangeFinished = { if (value != saved) onSave(value) },
            modifier = Modifier.semantics { contentDescription = title }
        )
    }
}

/** The Translator's history as a file: the same file the iPhone writes and reads. */
@Composable
private fun DataPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = AppState.myId
    remember(me) { TranslatorStore.use(me); me }
    var says by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = TranslationFile.write(TranslatorStore.history)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess
            }
            says = t(if (ok) "Your translations are saved in that file." else "Couldn't save the file. Please try again.")
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val part = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(part)
                            if (n < 0) break
                            out.write(part, 0, n)
                            if (out.size() > TranslationFile.MAX_BYTES) return@runCatching null      // not ours, and it may not fit in memory
                        }
                        out.toString("UTF-8")
                    }
                }.getOrNull()
            }
            val items = text?.let { withContext(Dispatchers.Default) { TranslationFile.read(it) } }
            val added = items?.let { TranslatorStore.importAll(it) }
            says = when {
                text == null -> t("Couldn't read that file.")
                added == null -> t("That file isn't a Let Talk translation export.")
                added == 0 -> t("No new translations found in that file.")
                else -> t("Imported translations") + ": $added"
            }
        }
    }
    SubPage(t("Data & Storage"), onBack) {
        val count = TranslatorStore.history.size
        SettingsGroup(t("Translation History")) {
            SettingsRow(Icons.Filled.Upload, LT.Blue, t("Export Translation History"), "$count") {
                if (count == 0) says = t("No Translations Yet") else openSafely(context) { save.launch("LetTalk-translations.json") }
            }
            // Some file apps call a .json file plain text or "unknown", so every kind can be picked; what's inside is checked.
            SettingsRow(Icons.Filled.Download, LT.Green, t("Import Translation History")) { openSafely(context) { open.launch(arrayOf("*/*")) } }
            SettingsRow(Icons.Filled.Delete, LT.Red, t("Clear Translation History"), titleColor = LT.Red, showArrow = false, showDivider = false) {
                if (count == 0) says = t("No Translations Yet") else ask = true
            }
        }
        Footnote(t("Export your translation history as a JSON file for backup or analysis."))
        Spacer(Modifier.height(24.dp))
    }
    says?.let {
        AlertDialog(
            onDismissRequest = { says = null },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { says = null }) { Text(t("OK")) } }
        )
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(t("Clear Translation History")) },
        text = { Text(t("This will permanently delete all your translation history. This action cannot be undone.")) },
        confirmButton = { TextButton(onClick = { ask = false; TranslatorStore.clearHistory() }) { Text(t("Clear"), color = LT.Red) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text(t("Cancel")) } }
    )
}

/** My Language (the app, messages and calls) + translation options. Changing it restarts the screen in that language. */
@Composable
private fun LanguagePage(onBack: () -> Unit) {
    val activity = LocalContext.current as? Activity
    val scope = rememberCoroutineScope()
    SubPage(t("Language & Translation"), onBack) {
        Footnote(t("The app, your messages and your calls switch to this language."))
        SettingsGroup(t("My Language")) {
            Languages.all.forEach { lang ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (lang.code == AppState.language) return@clickable
                            AppState.changeLanguage(lang.code)
                            scope.launch { Db.syncLanguage(lang.code) }
                            activity?.recreate()
                        }
                        .padding(horizontal = 16.dp, vertical = 13.dp)
                ) {
                    Text(lang.native, modifier = Modifier.weight(1f), fontSize = 16.sp)
                    Text(lang.name, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), fontSize = 14.sp)
                    if (lang.code == AppState.language) {
                        Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 10.dp))
                    }
                }
            }
        }
        SettingsGroup(t("Translation")) {
            ToggleRow(t("Auto-translate Messages"), AppState.autoTranslate) { AppState.changeAutoTranslate(it) }
            ToggleRow(t("Speak Translations in Calls"), AppState.speakTranslations) { AppState.changeSpeakTranslations(it) }
        }
        SettingsGroup(t("Translation Quality")) {
            listOf(null to "Standard", "openai" to "Advanced").forEach { (value, label) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { AppState.changeProvider(value) }.padding(horizontal = 16.dp, vertical = 13.dp)
                ) {
                    Text(t(label), modifier = Modifier.weight(1f), fontSize = 16.sp)
                    if (AppState.provider == value) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Footnote(t("Standard is fast and works for everyday conversation. Advanced takes a moment longer and handles slang and context better."))
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun AudioPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val account = rememberAccountSwitches()
    SubPage(t("Audio & Video"), onBack) {
        account.error?.let { Text(it, color = LT.Red, modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)) }
        SettingsGroup(t("Audio")) {
            SliderRow(t("Volume"), AppState.volume, 0f..1f, 19, account.error, { "${(it * 100).roundToInt()}%" }) { account.save("audio", "volume", (it * 100).roundToInt() / 100.0) }
            ToggleRow(t("Start Calls on Speaker"), AppState.speakerMode) { AppState.changeSpeakerMode(it) }
            ToggleRow(t("Vibration"), AppState.vibration) { account.save("audio", "vibration", it) }
        }
        Footnote(t("Volume is how loud translated voices are. Change the loudness of people's own voices with the buttons on your phone."))
        SettingsGroup(t("Video Quality")) {
            VideoQuality.entries.forEach { q ->
                val on = VideoQuality.current == q
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().selectable(selected = on) { account.save("video", "quality", q.id) }.padding(horizontal = 16.dp, vertical = 13.dp)
                ) {
                    Text(t(q.title), modifier = Modifier.weight(1f), fontSize = 16.sp)
                    if (on) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        SettingsGroup(t("Video")) {
            ToggleRow(t("Mirror Front Camera"), AppState.mirrorFrontCamera) { account.save("video", "mirrorFrontCamera", it) }
        }
        SettingsGroup(t("Calls")) {
            ToggleRow(t("Always ready for calls"), AppState.alwaysReady) { on ->
                AppState.changeAlwaysReady(on)
                if (on) ReadyService.start(context) else ReadyService.stop(context)
            }
        }
        Footnote(t("Keeps a small notification so your phone rings even when Let Talk is closed. Uses a little battery. Some phones (for example Xiaomi or Samsung) may still stop it: allow Let Talk to run in the background in the phone's battery settings."))
        if (AppState.alwaysReady && !ReadyService.isIgnoringBatteryOptimizations(context)) {
            TextButton(onClick = {
                runCatching {
                    context.startActivity(
                        Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + context.packageName))
                    )
                }
            }, modifier = Modifier.padding(horizontal = 16.dp)) { Text(t("Allow background use")) }
        }
        // Android 14 and newer: whether a call may fill the locked screen is the phone's own switch, and it can be off.
        var fullScreen by remember { mutableStateOf(IncomingCallNotifier.fullScreenAllowed(context)) }
        val back = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { fullScreen = IncomingCallNotifier.fullScreenAllowed(context) }
        if (!fullScreen) {
            Footnote(t("This phone only shows a small banner for calls while it is locked or Let Talk is closed. Allow full-screen notifications to see who is calling."))
            TextButton(onClick = {
                openSafely(context) { back.launch(Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", android.net.Uri.parse("package:" + context.packageName))) }
            }, modifier = Modifier.padding(horizontal = 16.dp)) { Text(t("Allow full-screen calls")) }
        }
    }
}

/** The translation voice others hear for me: male-1…8 / female-1…8, previewed in my language. */
@Composable
private fun VoicePage(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val selected = AppState.profile?.effectiveVoiceId
    SubPage(t("Translated Voice"), onBack) {
        Footnote(t("Pick the voice people hear when your words are translated."))
        if (selected == null) Footnote(t("Choose a voice so people hear you in a voice you picked."))
        error?.let { Footnote(it) }
        listOf("male", "female").forEach { gender ->
            SettingsGroup(t(if (gender == "male") "Male" else "Female")) {
                (1..8).forEach { n ->
                    val id = "$gender-$n"
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    runCatching { Db.updateVoice(id) }.onFailure { error = t("Please check your connection and try again.") }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Text("${t(if (gender == "male") "Male" else "Female")} $n", modifier = Modifier.weight(1f), fontSize = 16.sp)
                        IconButton(onClick = {
                            playing = id
                            scope.launch {
                                runCatching { VoicePlayer.speak(sampleLine(AppState.language), id, AppState.language, inCall = false) }
                                    .onFailure { error = t("Please check your connection and try again.") }
                                playing = null
                            }
                        }) {
                            if (playing == id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Filled.PlayArrow, t("Speak"))
                        }
                        if (selected == id) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    if (n < 8) HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun sampleLine(code: String) = when (code) {
    "es" -> "Hola, así suena mi voz traducida."
    "fr" -> "Bonjour, voici ma voix traduite."
    "de" -> "Hallo, so klingt meine übersetzte Stimme."
    "it" -> "Ciao, questa è la mia voce tradotta."
    "pt" -> "Olá, esta é a minha voz traduzida."
    "ru" -> "Привет, так звучит мой переведённый голос."
    "ja" -> "こんにちは、これが翻訳された私の声です。"
    "ko" -> "안녕하세요, 이것이 번역된 제 목소리입니다."
    "zh" -> "你好，这是我翻译后的声音。"
    "ar" -> "مرحبا، هذا هو صوتي المترجم."
    "hi" -> "नमस्ते, यह मेरी अनुवादित आवाज़ है।"
    else -> "Hello, this is how my translated voice sounds."
}

@Composable
private fun EditProfilePage(onBack: () -> Unit) {
    val profile = AppState.profile
    var name by rememberSaveable { mutableStateOf(profile?.name ?: "") }
    var busy by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val jpeg = loadJpeg(context, uri, maxSide = 512, square = true)
            if (jpeg == null) photoError = t("Photo Not Saved")
            else runCatching { Db.setProfilePhoto(jpeg) }.onFailure { photoError = t("Photo Not Saved") }
            busy = false
        }
    }
    var photoMenu by remember { mutableStateOf(false) }
    var cameraOff by remember { mutableStateOf(false) }
    val takePhoto = rememberCamera(maxSide = 512, square = true, onRefused = { cameraOff = true }, onBusy = { busy = it }) { jpeg ->
        if (jpeg == null) photoError = t("Photo Not Saved")
        else {
            busy = true
            scope.launch { runCatching { Db.setProfilePhoto(jpeg) }.onFailure { photoError = t("Photo Not Saved") }; busy = false }
        }
    }
    if (cameraOff) AlertDialog(
        onDismissRequest = { cameraOff = false },
        title = { Text(t("Camera Access Needed")) },
        text = { Text(t("Turn on Camera for Let Talk in Settings to take a profile photo.")) },
        confirmButton = { TextButton(onClick = { cameraOff = false; openAppSettings(context) }) { Text(t("Open Settings")) } },
        dismissButton = { TextButton(onClick = { cameraOff = false }) { Text(t("Cancel")) } }
    )
    SubPage(t("Edit Profile"), onBack) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(20.dp)) {
            PersonAvatar(AppState.profile?.name ?: "?", AppState.profile?.photoUrl, 110.dp)
            Row {
                Box {
                    TextButton(onClick = { photoError = null; photoMenu = true }, enabled = !busy) {
                        Text(t(if (AppState.profile?.photoUrl == null) "Add Photo" else "Change Photo"))
                    }
                    DropdownMenu(expanded = photoMenu, onDismissRequest = { photoMenu = false }) {
                        DropdownMenuItem(text = { Text(t("Take Photo")) }, leadingIcon = { Icon(Icons.Filled.PhotoCamera, null) },
                            onClick = { photoMenu = false; takePhoto() })
                        DropdownMenuItem(text = { Text(t("Choose from Library")) }, leadingIcon = { Icon(Icons.Filled.Photo, null) },
                            onClick = { photoMenu = false; openSafely(context) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } })
                    }
                }
                if (AppState.profile?.photoUrl != null) {
                    TextButton(onClick = {
                        busy = true
                        scope.launch { runCatching { Db.removeProfilePhoto() }.onFailure { photoError = t("Please check your connection and try again.") }; busy = false }
                    }) { Text(t("Remove Photo"), color = LT.Red) }
                }
            }
            photoError?.let { Text(it, color = LT.Red) }   // next to the photo, not below the fold
            if (busy) CircularProgressIndicator()
        }
        SettingsGroup(t("Personal Information")) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(t("Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(profile?.email ?: "", {}, label = { Text(t("Email")) }, enabled = false, modifier = Modifier.fillMaxWidth())
                Text(t("Your email is your sign-in and can't be changed here."), fontSize = 12.sp)
                error?.let { Text(it, color = LT.Red) }
                TextButton(
                    onClick = {
                        busy = true; error = null
                        scope.launch {
                            runCatching { Db.updateName(name.trim()) }
                                .onSuccess { onBack() }
                                .onFailure { error = t("Please check your connection and try again.") }
                            busy = false
                        }
                    },
                    enabled = !busy && name.isNotBlank() && name.trim() != profile?.name,
                    modifier = Modifier.align(Alignment.End)
                ) { Text(t("Save")) }
            }
        }
    }
}

@Composable
private fun MyNumberPage(onBack: () -> Unit, onChange: () -> Unit) {
    val number = AppState.profile?.phone.orEmpty()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var changedAt by remember { mutableStateOf<java.time.Instant?>(null) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { changedAt = Db.numberChangedAt() }
    val nextChange = changedAt?.plusSeconds(365L * 24 * 3600)?.takeIf { it.isAfter(java.time.Instant.now()) }
    SubPage(t("My Let Talk Number"), onBack) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(24.dp)) {
            Text(t("Let Talk Number"), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Text(if (number.isBlank()) t("No number yet") else ltr(number), fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(t("People call and message you on this number in Let Talk."), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            if (copied) Text(t("Number Copied"), color = LT.Green)
        }
        SettingsGroup {
            SettingsRow(Icons.Filled.ContentCopy, Color.Black, t("Copy Number"), showArrow = false) {
                clipboard.setText(AnnotatedString(number)); copied = true
            }
            SettingsRow(Icons.Filled.Share, LT.Blue, t("Share My Number"), showArrow = false) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Let Talk: $number")
                openSafely(context) { context.startActivity(Intent.createChooser(send, null)) }
            }
            SettingsRow(
                Icons.Filled.PhoneAndroid, LT.Green, t("Change Number"),
                nextChange?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(it.atZone(ZoneId.systemDefault())) },
                showDivider = false
            ) { if (nextChange == null) onChange() }
        }
        Footnote(t("You can change your number once a year."))
    }
}

@Composable
private fun MyQrPage(onBack: () -> Unit) {
    val id = AppState.myId
    val bmp = remember(id) { id?.let { LetTalkQR.bitmap(LetTalkQR.payload(it)) } }
    SubPage(t("My QR Code"), onBack) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(24.dp)) {
            if (bmp != null) {
                Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
                    Image(bmp.asImageBitmap(), t("My QR Code"), modifier = Modifier.padding(16.dp).size(260.dp))
                }
            } else {
                Text(t("Sign out and back in to show your code."))
            }
            Spacer(Modifier.height(16.dp))
            Text(AppState.profile?.name ?: "", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            Text(ltr(AppState.profile?.phone ?: ""))
            Spacer(Modifier.height(16.dp))
            Text(t("Friends scan this in Let Talk (Contacts → + → Scan QR Code) to add your photo, number and email."))
        }
    }
}

/** On/off settings kept with the account. The switch moves when the server has it: "hidden" must not be shown while others still see me. */
private class AccountSwitches(private val scope: kotlinx.coroutines.CoroutineScope) {
    var error by mutableStateOf<String?>(null)
        private set
    private val oneByOne = Mutex()
    /** One after the other, because all settings are in one place on the server. Finishes even when the page is closed right after. */
    fun save(group: String, key: String, value: Any) {
        error = null
        scope.launch {
            withContext(NonCancellable) {
                oneByOne.withLock { runCatching { Db.saveSetting(group, key, value) }.onFailure { error = t("Please check your connection and try again.") } }
            }
        }
    }
}

@Composable
private fun rememberAccountSwitches(): AccountSwitches {
    val scope = rememberCoroutineScope()
    return remember { AccountSwitches(scope) }
}

@Composable
private fun PrivacyPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val account = rememberAccountSwitches()
    SubPage(t("Privacy & Safety"), onBack) {
        account.error?.let { Text(it, color = LT.Red, modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)) }
        SettingsGroup(t("Visibility")) {
            ToggleRow(t("Show Online Status"), AppState.showOnline) { account.save("privacy", "showOnlineStatus", it) }
            ToggleRow(t("Allow Incoming Calls"), AppState.allowCalls) { account.save("privacy", "allowCalls", it) }
        }
        Footnote(t("Show Online Status controls whether others see you as online. With Allow Incoming Calls off, calls are declined automatically."))
        SettingsGroup(t("Show Notifications For")) {
            ToggleRow(t("Messages"), AppState.notifyMessages) { account.save("notifications", "messages", it) }
            ToggleRow(t("Calls"), AppState.notifyCalls) { account.save("notifications", "calls", it) }
        }
        Footnote(t("With Calls off, your phone doesn't ring when Let Talk is closed. You only see calls while the app is open."))
        TextButton(onClick = {
            openSafely(context) { context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)) }
        }, modifier = Modifier.padding(horizontal = 16.dp)) { Text(t("Open Settings")) }
    }
}

@Composable
private fun BlockedPage(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var people by remember { mutableStateOf<Map<String, Profile>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(AppState.blocked) {
        Db.refreshBlocks()
        people = Db.profiles(AppState.blocked)
    }
    SubPage(t("Blocked Users"), onBack) {
        Footnote(t("Blocked people can't call you or message you. To report someone, open their chat or contact card and tap Report."))
        error?.let { Text(it, color = LT.Red, modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)) }
        if (AppState.blocked.isEmpty()) {
            Footnote(t("No Blocked Users"))
        } else SettingsGroup {
            AppState.blocked.forEach { id ->
                val p = people[id]
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    PersonAvatar(p?.name ?: "?", p?.photoUrl, 40.dp)
                    Text(p?.name ?: t("Let Talk User"), modifier = Modifier.weight(1f).padding(start = 12.dp))
                    TextButton(onClick = { error = null; scope.launch { runCatching { Db.unblock(id) }.onFailure { error = t("Please check your connection and try again.") } } }) { Text(t("Unblock")) }
                }
            }
        }
    }
}

/** Add Contact: Scan QR Code, From My Phone Contacts, or Enter Manually. */
@Composable
fun AddContactScreen(onBack: () -> Unit, onPhoneContacts: () -> Unit = {}) {
    var name by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    var formError by remember { mutableStateOf<String?>(null) }      // next to the fields it is about
    /** Just added with a code: can also go into the phone's own Contacts. */
    var addedPerson by remember { mutableStateOf<com.upappllc.lettalk.data.Contact?>(null) }

    fun addFromCode(contents: String) {
        addedPerson = null
        val userId = LetTalkQR.userId(contents)
        if (userId == null) { message = t("That isn't a Let Talk QR code."); return }
        busy = true
        scope.launch {
            runCatching { Db.addContactByUserId(userId) }
                .onSuccess { message = t("Added") + ": " + it.name; addedPerson = it }
                .onFailure { message = (it as? UserFacingException)?.message ?: (t("Couldn't Save Contact") + ". " + t("Please check your connection and try again.")) }
            busy = false
        }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(::addFromCode) }

    val context = LocalContext.current
    var cameraRefused by remember { mutableStateOf(false) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        cameraRefused = false; message = null; addedPerson = null; busy = true
        scope.launch {
            val jpeg = loadJpeg(context, uri, maxSide = 2000)
            val contents = jpeg?.let { LetTalkQR.read(it) }
            busy = false
            when {
                jpeg == null -> message = t("Couldn't open that photo.")
                contents == null -> message = t("No QR code found in that photo.")
                else -> addFromCode(contents)
            }
        }
    }
    /** Opens the phone's Contacts app with everything filled in; saving happens there, so Let Talk needs no permission to change contacts. */
    fun saveToPhone(c: com.upappllc.lettalk.data.Contact) = openSafely(context) {
        context.startActivity(
            Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                .putExtra(ContactsContract.Intents.Insert.NAME, c.name)
                .putExtra(ContactsContract.Intents.Insert.PHONE, c.number)
                .putExtra(ContactsContract.Intents.Insert.EMAIL, c.email)
        )
    }
    fun scan() {
        cameraRefused = false; message = null; addedPerson = null
        openSafely(context) {
            scanner.launch(
                ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt(t("Point the camera at a Let Talk QR code."))
                    .setBeepEnabled(false).setOrientationLocked(false)
            )
        }
    }
    // Asked here, not by the scanner: that one shows its own English "camera problem" and gives no way to the phone's Settings.
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scan() else { cameraRefused = true; message = t("Let Talk needs the camera to scan a QR code.") }
    }

    SubPage(t("Add Contact"), onBack) {
        SettingsGroup {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scan()
                        else cameraPermission.launch(Manifest.permission.CAMERA)
                    }
                    .padding(14.dp)
            ) {
                Box(Modifier.size(40.dp).background(LT.Blue, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.QrCodeScanner, null, tint = Color.White)
                }
                Column(Modifier.padding(start = 14.dp)) {
                    Text(t("Scan QR Code"), fontWeight = FontWeight.SemiBold, color = LT.Blue)
                    Text(t("Adds their photo, Let Talk number and email in one step"), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                }
            }
        }
        SettingsGroup {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = !busy) { openSafely(context) { photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }
                    .padding(14.dp)
            ) {
                Box(Modifier.size(40.dp).background(LT.Purple, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Photo, null, tint = Color.White)
                }
                Text(t("Scan from Photo"), fontWeight = FontWeight.SemiBold, color = LT.Purple, modifier = Modifier.padding(start = 14.dp))
            }
        }
        // What came of it stands here, under the two ways to scan: further down a small phone would not show it.
        message?.let { Footnote(it) }
        if (cameraRefused) TextButton(onClick = { openAppSettings(context) }, modifier = Modifier.padding(horizontal = 16.dp)) { Text(t("Open Settings")) }
        addedPerson?.let { p -> TextButton(onClick = { saveToPhone(p) }, modifier = Modifier.padding(horizontal = 16.dp)) { Text(t("Also save to iPhone Contacts")) } }
        if (busy) CircularProgressIndicator(Modifier.padding(16.dp))
        SettingsGroup {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onPhoneContacts).padding(14.dp)
            ) {
                Box(Modifier.size(40.dp).background(LT.Green, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Contacts, null, tint = Color.White)
                }
                Column(Modifier.padding(start = 14.dp)) {
                    Text(t("From My iPhone Contacts"), fontWeight = FontWeight.SemiBold, color = LT.Green)
                    Text(t("See which of your contacts use Let Talk, add them with one tap"), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                }
            }
        }
        Footnote(t("Your own QR code is in Settings → My QR Code."))
        SettingsGroup(t("Or Enter Manually")) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(t("Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(number, { number = it }, label = { Text(t("Let Talk Number")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(email, { email = it }, label = { Text(t("Email (optional)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                formError?.let { Text(it, color = LT.Red, fontSize = 13.sp) }
                TextButton(
                    onClick = {
                        busy = true; formError = null
                        scope.launch {
                            runCatching { Db.addContact(name, number, email) }
                                .onSuccess { onBack() }
                                .onFailure { formError = t("Couldn't Save Contact") + ". " + t("Please check your connection and try again.") }
                            busy = false
                        }
                    },
                    enabled = name.isNotBlank() && number.count(Char::isDigit) >= 7 && !busy,
                    modifier = Modifier.align(Alignment.End)
                ) { Text(t("Save")) }
            }
        }
    }
}

/** New Message: pick a contact, or type a Let Talk number or email. */
@Composable
fun NewMessageScreen(onBack: () -> Unit, onOpenChat: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var contacts by remember { mutableStateOf<List<com.upappllc.lettalk.data.Contact>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (!loaded) {
            runCatching { Db.contacts() }.onSuccess { contacts = it; loaded = true; error = null }
                .onFailure { error = t("Please check your connection and try again."); delay(3000) }
        }
    }

    fun open(action: suspend () -> String) {
        scope.launch {
            runCatching { action() }
                .onSuccess { onOpenChat(it) }
                .onFailure { error = (it as? UserFacingException)?.message ?: t("Please check your connection and try again.") }
        }
    }

    SubPage(t("New Message"), onBack) {
        SearchField(query, { query = it; error = null }, t("Name, Let Talk number or email"))
        val q = query.trim()
        val looksLikeAddress = q.contains("@") || q.count(Char::isDigit) >= 7
        if (looksLikeAddress) {
            TextButton(onClick = { open { Db.userIdForQuery(q) } }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(t("Start a chat with this Let Talk user") + ": " + q)
            }
        }
        error?.let { Footnote(it) }
        contacts
            .filter { q.isBlank() || it.name.contains(q, true) || it.number.filter(Char::isDigit).contains(q.filter(Char::isDigit).ifEmpty { "\u0000" }) || it.email.contains(q, true) }
            .forEach { c ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { open { Db.userIdFor(c) } }.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    PersonAvatar(c.name, c.photoUrl, 42.dp)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(c.name, fontWeight = FontWeight.SemiBold)
                        Text(ltr(c.number), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                    }
                }
            }
        if (loaded && contacts.isEmpty() && !looksLikeAddress) Footnote(t("Type someone's Let Talk number or email above, or add a contact."))
    }
}
