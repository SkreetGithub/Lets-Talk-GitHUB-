package com.upappllc.lettalk.ui.main

import android.Manifest
import android.content.pm.PackageManager
import android.speech.SpeechRecognizer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallStatus
import com.upappllc.lettalk.call.SpeechInput
import com.upappllc.lettalk.call.VoicePlayer
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Languages
import com.upappllc.lettalk.data.PictureText
import com.upappllc.lettalk.data.Translated
import com.upappllc.lettalk.data.TranslatorStore
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupStatus
import com.upappllc.lettalk.ui.components.CenteredEmpty
import com.upappllc.lettalk.ui.components.SettingsGroup
import com.upappllc.lettalk.ui.components.formatTime
import com.upappllc.lettalk.ui.components.loadJpeg
import com.upappllc.lettalk.ui.components.rememberCamera
import com.upappllc.lettalk.ui.openAppSettings
import com.upappllc.lettalk.ui.openSafely
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.theme.LT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/** Speaking into the box. `turn` goes up with every start and every stop, so a late word from an earlier turn changes nothing. */
private class Ears(val speech: SpeechInput) {
    var turn = 0
    var before = ""
    var heard = false
}

/** The server's `translate` function refuses more than this. */
private const val MOST_LETTERS = 5000

/** Translator tab: two languages, one conversation (server `translate` function, like iOS). Type, speak or take a picture of text; history and favorites stay on this phone. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TranslatorScreen() {
    val context = LocalContext.current
    val me = AppState.myId
    remember(me) { TranslatorStore.use(me); me }

    val mine = Languages.named(AppState.language) ?: Languages.all[0]
    val from = Languages.named(TranslatorStore.pair?.first) ?: mine
    val to = Languages.named(TranslatorStore.pair?.second) ?: if (from.code == "es") Languages.all[0] else Languages.all[1]
    var input by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf("") }
    /** What `output` is the translation of: the box may have been changed since. */
    var outputOf by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pickFor by remember { mutableStateOf<String?>(null) }
    var askConsent by remember { mutableStateOf<String?>(null) }
    var micOff by remember { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current

    val ears = remember { Ears(SpeechInput(context.applicationContext, duringCall = false)) }
    var listening by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf<Job?>(null) }

    /** Reading the text in a picture. Typing, clearing or another language ends it, so it never overwrites something newer. */
    var reading by remember { mutableStateOf<Job?>(null) }
    var pictureMenu by remember { mutableStateOf(false) }
    var cameraOff by remember { mutableStateOf(false) }

    fun stopReading() { reading?.cancel(); reading = null }
    fun closeEars() { ears.turn++; listening = false; ears.speech.stop() }
    fun beQuiet() { if (speaking != null) { speaking?.cancel(); speaking = null; VoicePlayer.stop() } }

    // Never listening or talking behind another tab, another app or a call.
    DisposableEffect(Unit) { onDispose { closeEars(); beQuiet() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { closeEars(); beQuiet() }
    LaunchedEffect(CallManager.status, GroupCallManager.status) {
        if (CallManager.status != CallStatus.Idle || GroupCallManager.status != GroupStatus.Idle) { closeEars(); beQuiet() }
    }

    fun speak() {
        val text = output
        if (text.isBlank()) return
        closeEars(); beQuiet()
        val voice = AppState.profile?.effectiveVoiceId
        speaking = scope.launch {
            val seconds = try {
                voice?.let { VoicePlayer.speak(text, it, to.code, inCall = false) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (seconds == null) VoicePlayer.speakWithDeviceVoice(text, to.code)
            delay(((seconds ?: (text.length / 14.0)).coerceAtLeast(1.5) * 1000).toLong())
            speaking = null
        }
    }

    fun translate() {
        val text = input.trim()
        if (text.isEmpty() || busy) return
        focus.clearFocus()      // the keyboard would cover the answer, or the reason there is none
        if (text.length > MOST_LETTERS) { error = t("That text is too long to translate at once. Please make it shorter."); return }
        if (!AppState.aiConsent) { askConsent = "translate"; return }
        closeEars(); beQuiet()
        val f = from.code; val g = to.code
        busy = true; error = null
        scope.launch {
            val result = runCatching { Db.translate(text, f, g).text }.getOrNull()
            busy = false
            // The languages were changed while waiting: this answer belongs to the old ones.
            val still = TranslatorStore.pair.let { it == null || it == (f to g) }
            if (result.isNullOrBlank()) { if (still) error = t("Translation is unavailable right now."); return@launch }
            TranslatorStore.add(text, result, f, g)
            if (!still) return@launch
            output = result; outputOf = text
            if (TranslatorStore.autoSpeak) speak()
        }
    }

    fun listen() {
        stopReading(); beQuiet(); focus.clearFocus()
        error = null
        ears.before = input.trim(); ears.heard = false
        val turn = ++ears.turn
        listening = true
        ears.speech.start(from.locale) { e ->
            if (turn != ears.turn) return@start
            fun put(words: String) {
                ears.heard = true
                input = if (ears.before.isEmpty()) words else ears.before + " " + words
            }
            when (e) {
                is SpeechInput.Event.Partial -> put(e.text)
                is SpeechInput.Event.Final -> put(e.text)
                is SpeechInput.Event.Ended -> {
                    closeEars()
                    if (!ears.heard) error = when {
                        e.error == SpeechRecognizer.ERROR_NETWORK || e.error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> t("Please check your connection and try again.")
                        !e.fatal && (e.error == 0 || e.error == SpeechRecognizer.ERROR_NO_MATCH || e.error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) -> t("Nothing was heard. Please try again.")
                        else -> t("This phone can't turn speech in this language into text right now.")
                    }
                }
            }
        }
    }

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) listen() else micOff = true }
    fun startListening() {
        if (!AppState.aiConsent) { askConsent = "listen"; return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun read(picture: suspend () -> ByteArray?) {
        stopReading()
        error = null
        val language = from.code
        reading = scope.launch {
            var text = ""; var problem: String? = null
            try {
                val jpeg = picture()
                if (jpeg == null) problem = t("Couldn't open that photo.")
                else text = PictureText.read(jpeg, language)
                if (problem == null && text.isEmpty()) problem = t("No text was found in that image. Try again with the text in focus.")
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                problem = t("Couldn't read text from that image. Please try again.")
            }
            reading = null
            if (problem != null) error = problem else { input = text; output = ""; outputOf = "" }
        }
    }
    // Small print needs more dots than a photo in a chat.
    val takePicture = rememberCamera(maxSide = 2400, onRefused = { cameraOff = true }, onBusy = { }) { jpeg -> read { jpeg } }
    val picturePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) read { loadJpeg(context, uri, maxSide = 2400) }
    }
    fun scan() {
        stopReading(); closeEars(); beQuiet(); focus.clearFocus()
        if (PictureText.canRead(from.code)) { error = null; pictureMenu = true }
        else error = t("Let Talk can't read this language from a picture yet. Please type or speak it.")
    }

    /** Both languages the same makes no sense: then the two change places. */
    fun choose(newFrom: String, newTo: String) {
        stopReading(); closeEars(); beQuiet()
        when {
            newFrom != newTo -> TranslatorStore.usePair(newFrom, newTo)
            newFrom == from.code -> TranslatorStore.usePair(to.code, newTo)
            else -> TranslatorStore.usePair(newFrom, from.code)
        }
        output = ""; outputOf = ""; error = null
    }

    fun show(old: Translated) {
        stopReading(); closeEars(); beQuiet()
        TranslatorStore.usePair(old.from, old.to)
        input = old.source; output = old.result; outputOf = old.source; error = null
        page = null
    }

    BackHandler(enabled = page != null) { page = null }
    when (page) {
        "history" -> { HistoryPage(onBack = { page = null }, onPick = { show(it) }); return }
        "favorites" -> {
            FavoritesPage(from.code, to.code, onBack = { page = null }, onPick = { show(it) }, onLanguage = { choose(from.code, it); page = null }, onPair = { choose(it.first, it.second); page = null })
            return
        }
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        LargeTitle(t("Translator")) {
            IconButton(onClick = { closeEars(); beQuiet(); page = "history" }) { Icon(Icons.Filled.History, t("History"), tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = { closeEars(); beQuiet(); page = "favorites" }) { Icon(Icons.Filled.Favorite, t("Favorites"), tint = LT.Red) }
        }
        Text(
            t("Two languages. One conversation."),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            LanguageTile(from.native, Modifier.weight(1f)) { pickFor = "from" }
            Box(
                Modifier
                    .padding(horizontal = 10.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable {
                        stopReading(); closeEars(); beQuiet()
                        val was = output
                        TranslatorStore.usePair(to.code, from.code)
                        if (was.isNotBlank()) { output = outputOf; input = was; outputOf = was }
                        error = null
                    },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.SwapHoriz, t("Swap Languages"), tint = MaterialTheme.colorScheme.onPrimary) }
            LanguageTile(to.native, Modifier.weight(1f)) { pickFor = "to" }
        }
        Box {
            DropdownMenu(expanded = pickFor != null, onDismissRequest = { pickFor = null }) {
                Languages.all.forEach { lang ->
                    DropdownMenuItem(text = { Text("${lang.native}  ·  ${lang.name}") }, onClick = {
                        if (pickFor == "from") choose(lang.code, to.code) else choose(from.code, lang.code)
                        pickFor = null
                    })
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = input,
            // Typing wins over what the microphone still has to say.
            onValueChange = { stopReading(); closeEars(); input = it },
            placeholder = { Text(t("Text in your language")) },
            trailingIcon = if (input.isEmpty()) null else {
                { IconButton(onClick = { stopReading(); closeEars(); beQuiet(); input = ""; output = ""; outputOf = ""; error = null }) { Icon(Icons.Filled.Close, t("Clear")) } }
            },
            minLines = 4,
            maxLines = 8,      // a scanned page scrolls inside the box; Translate stays near
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        if (listening) Text(
            t("Listening…"), color = LT.Red, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
            modifier = Modifier.padding(start = 24.dp, top = 6.dp)
        )
        if (reading != null) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 24.dp, top = 6.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(t("Reading the text…"), fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp))
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            Button(onClick = { translate() }, enabled = input.isNotBlank() && !busy && reading == null, modifier = Modifier.weight(1f)) {
                Text(t(if (busy) "Translating..." else "Translate"))
            }
            Box(
                Modifier
                    .padding(start = 12.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(if (listening) LT.Red else MaterialTheme.colorScheme.secondaryContainer)
                    .clickable { if (listening) { listening = false; ears.speech.finish() } else startListening() },
                contentAlignment = Alignment.Center
            ) {
                if (listening) Icon(Icons.Filled.Stop, t("Stop listening"), tint = androidx.compose.ui.graphics.Color.White)
                else Icon(Icons.Filled.Mic, t("Voice input"), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Box(
                Modifier
                    .padding(start = 12.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .clickable { scan() },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.PhotoCamera, t("Scan Text"), tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        }
        Spacer(Modifier.height(12.dp))
        // A long text above and the keyboard below can hide this box: the page slides to a new answer or message by itself.
        val answer = remember { BringIntoViewRequester() }
        LaunchedEffect(error, output, busy) { if (error != null || output.isNotBlank() || busy) answer.bringIntoView() }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).bringIntoViewRequester(answer)
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(to.native, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(6.dp))
                // Not the last answer: it could be taken for the new one.
                if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(t("Translating..."), fontSize = 17.sp, modifier = Modifier.padding(start = 10.dp))
                } else Text(
                    error ?: output.ifBlank { t("Your translation appears here.") },
                    color = if (error != null) LT.Red else if (output.isBlank()) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurface,
                    fontSize = 17.sp
                )
                val ready = output.isNotBlank() && error == null && !busy
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    val saved = ready && TranslatorStore.isFavorite(outputOf, output)
                    IconButton(onClick = { TranslatorStore.toggleFavorite(outputOf, output, from.code, to.code) }, enabled = ready) {
                        if (saved) Icon(Icons.Filled.Favorite, t("Remove from Favorites"), tint = LT.Red)
                        else Icon(Icons.Filled.FavoriteBorder, t("Save to Favorites"))
                    }
                    IconButton(onClick = { if (speaking != null) beQuiet() else speak() }, enabled = ready) {
                        Icon(
                            if (speaking != null) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp, t("Speak"),
                            tint = if (speaking != null) LT.Red else androidx.compose.material3.LocalContentColor.current
                        )
                    }
                    IconButton(onClick = { clipboard.setText(AnnotatedString(output)) }, enabled = ready) {
                        Icon(Icons.Filled.ContentCopy, t("Copy"))
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { TranslatorStore.changeAutoSpeak(!TranslatorStore.autoSpeak) }.padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            Text(t("Speak Translations Automatically"), fontSize = 15.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
            Switch(checked = TranslatorStore.autoSpeak, onCheckedChange = { TranslatorStore.changeAutoSpeak(it) })
        }
        Spacer(Modifier.height(24.dp))
    }
    askConsent?.let { next ->
        AiConsentDialog { ok -> askConsent = null; if (ok) { if (next == "listen") startListening() else translate() } }
    }
    if (pictureMenu) AlertDialog(
        onDismissRequest = { pictureMenu = false },
        title = { Text(t("Scan Text")) },
        text = {
            Column {
                Text(t("Point the camera at printed text. Let Talk reads it and puts it in the box to translate."))
                Spacer(Modifier.height(8.dp))
                PictureChoice(Icons.Filled.PhotoCamera, t("Take Photo")) { pictureMenu = false; takePicture() }
                PictureChoice(Icons.Filled.Photo, t("Choose from Library")) {
                    pictureMenu = false
                    openSafely(context) { picturePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { pictureMenu = false }) { Text(t("Cancel")) } }
    )
    if (cameraOff) AlertDialog(
        onDismissRequest = { cameraOff = false },
        title = { Text(t("Camera Access Needed")) },
        text = { Text(t("Let Talk needs the camera to scan text. Turn on Camera for Let Talk in Settings.")) },
        confirmButton = { TextButton(onClick = { cameraOff = false; openAppSettings(context) }) { Text(t("Open Settings")) } },
        dismissButton = { TextButton(onClick = { cameraOff = false }) { Text(t("Cancel")) } }
    )
    if (micOff) AlertDialog(
        onDismissRequest = { micOff = false },
        title = { Text(t("Translator")) },
        text = { Text(t("Turn on Microphone for Let Talk in Settings to speak into the translator.")) },
        confirmButton = { TextButton(onClick = { micOff = false; openAppSettings(context) }) { Text(t("Open Settings")) } },
        dismissButton = { TextButton(onClick = { micOff = false }) { Text(t("Cancel")) } }
    )
}

@Composable
private fun PictureChoice(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(text, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 14.dp))
    }
}

@Composable
private fun HistoryPage(onBack: () -> Unit, onPick: (Translated) -> Unit) {
    var ask by remember { mutableStateOf(false) }
    val list = TranslatorStore.history
    SubPage(t("History"), onBack) {
        if (list.isEmpty()) CenteredEmpty(Icons.Filled.History, t("No Translations Yet"), t("Your translations will appear here."))
        else {
            SettingsGroup { list.forEachIndexed { i, old -> TranslatedRow(old, last = i == list.lastIndex, onPick = { onPick(old) }) } }
            TextButton(onClick = { ask = true }, modifier = Modifier.padding(horizontal = 16.dp)) { Text(t("Clear History"), color = LT.Red) }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(t("Clear all translation history?")) },
        confirmButton = { TextButton(onClick = { ask = false; TranslatorStore.clearHistory() }) { Text(t("Clear"), color = LT.Red) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text(t("Cancel")) } }
    )
}

@Composable
private fun FavoritesPage(from: String, to: String, onBack: () -> Unit, onPick: (Translated) -> Unit, onLanguage: (String) -> Unit, onPair: (Pair<String, String>) -> Unit) {
    val faint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    SubPage(t("Favorites"), onBack) {
        SettingsGroup(t("Saved Translations")) {
            val list = TranslatorStore.favorites
            if (list.isEmpty()) Text(t("Tap the heart on a translation to save it here."), color = faint, fontSize = 15.sp, modifier = Modifier.padding(16.dp))
            list.forEachIndexed { i, old ->
                TranslatedRow(old, last = i == list.lastIndex, onPick = { onPick(old) }, onDelete = { TranslatorStore.removeFavorite(old.id) })
            }
        }
        SettingsGroup(t("Top 5 Languages")) {
            // Kept while the page is open, so nothing moves under the finger.
            remember(from, to) { TranslatorStore.topLanguages(from, to) }.forEachIndexed { i, lang ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { onLanguage(lang.code) }.padding(horizontal = 16.dp, vertical = 13.dp)
                ) {
                    Text("${i + 1}", color = faint, modifier = Modifier.padding(end = 14.dp))
                    Text(lang.native, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    if (lang.code == to) Text(t("Current"), color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Text(
            t("Based on the languages you translate with most. Tap one to translate into it."), fontSize = 13.sp, color = faint,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)
        )
        SettingsGroup(t("Quick Pairs")) {
            TranslatorStore.pairs.forEach { p ->
                val names = "${Languages.named(p.first)?.native ?: p.first} → ${Languages.named(p.second)?.native ?: p.second}"
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onPair(p) }.padding(start = 16.dp, end = 8.dp)) {
                    Text(names, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(vertical = 13.dp))
                    if (p == from to to) Text(t("Current"), color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { TranslatorStore.removePair(p) }) { Icon(Icons.Filled.Close, t("Remove Pair") + ": " + names, tint = faint) }
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp)
            }
            TextButton(onClick = { TranslatorStore.addPair(from, to) }, enabled = (from to to) !in TranslatorStore.pairs, modifier = Modifier.padding(horizontal = 4.dp)) { Text(t("Save Current Pair")) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun TranslatedRow(old: Translated, last: Boolean, onPick: () -> Unit, onDelete: (() -> Unit)? = null) {
    val faint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(onClick = onPick).padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(old.source, fontSize = 16.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(old.result, fontSize = 16.sp, color = faint, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(
                "${Languages.named(old.from)?.native ?: old.from} → ${Languages.named(old.to)?.native ?: old.to}  ·  ${formatTime(Instant.ofEpochMilli(old.at))}",
                fontSize = 12.sp, color = faint, modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (onDelete != null) IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, t("Delete"), tint = LT.Red) }
    }
    if (!last) HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp)
}

@Composable
private fun LanguageTile(name: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Text(name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.padding(vertical = 18.dp, horizontal = 12.dp))
    }
}
