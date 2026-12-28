package com.upappllc.lettalk.ui.main

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Videocam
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
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.upappllc.lettalk.call.VoicePlayer
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.CallDirection
import com.upappllc.lettalk.data.CallRecord
import com.upappllc.lettalk.data.Contact
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Languages
import com.upappllc.lettalk.data.UserFacingException
import com.upappllc.lettalk.ui.components.CenteredEmpty
import com.upappllc.lettalk.ui.components.ErrorNote
import com.upappllc.lettalk.ui.components.LoadingOrOffline
import com.upappllc.lettalk.ui.components.PersonAvatar
import com.upappllc.lettalk.ui.components.formatDuration
import com.upappllc.lettalk.ui.components.formatTime
import com.upappllc.lettalk.ui.ltr
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.tour.tourTarget
import com.upappllc.lettalk.ui.theme.LT
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

typealias StartCall = (otherId: String, name: String, photo: String?, video: Boolean) -> Unit

/** Calls tab (Recents). Tap to call back; long-press for Call / Video Call / Message / Delete. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecentsScreen(onCall: StartCall, onMessage: (String) -> Unit) {
    var calls by remember { mutableStateOf<List<CallRecord>?>(null) }
    var misses by remember { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        while (true) {
            runCatching { Db.calls() }.onSuccess { calls = it; misses = 0 }.onFailure { misses++ }
            delay(5000)
        }
    }

    var dialing by rememberSaveable { mutableStateOf(false) }
    if (dialing) DialPad(onCall = { id, name, photo, video -> dialing = false; onCall(id, name, photo, video) }, onClose = { dialing = false })

    Column(Modifier.fillMaxSize()) {
        LargeTitle(t("Calls")) {
            IconButton(onClick = { dialing = true }) { Icon(Icons.Filled.Dialpad, t("Dialpad"), tint = LT.Green) }
        }
        SearchField(query, { query = it }, t("Search calls"))
        val shown = calls.orEmpty().filter { query.isBlank() || it.otherName.contains(query, true) }
        if (calls != null && misses > 1) ErrorNote(t("Please check your connection and try again."))
        when {
            calls == null -> LoadingOrOffline(misses > 0)
            shown.isEmpty() -> CenteredEmpty(Icons.Filled.Call, t("No Call History"), t("Your calls will appear here."))
        }
        LazyColumn {
            items(shown, key = { it.id }) { call ->
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = { onCall(call.otherId, call.otherName, call.otherPhoto, call.video) },
                                onLongClick = { menuFor = call.id }
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        PersonAvatar(call.otherName, call.otherPhoto, 46.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                call.otherName, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                                color = if (call.direction == CallDirection.Missed) LT.Red else MaterialTheme.colorScheme.onSurface
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    when (call.direction) {
                                        CallDirection.Outgoing -> Icons.AutoMirrored.Filled.CallMade
                                        CallDirection.Incoming -> Icons.AutoMirrored.Filled.CallReceived
                                        CallDirection.Missed -> Icons.AutoMirrored.Filled.CallMissed
                                    },
                                    null,
                                    tint = if (call.direction == CallDirection.Missed) LT.Red else LT.Blue,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    " " + t(if (call.video) "Video" else "Audio") + if (call.direction == CallDirection.Missed) " · " + t("Missed") else "",
                                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                )
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(formatTime(call.time), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                            if (call.durationSec > 0) Text(formatDuration(call.durationSec), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                        }
                    }
                    DropdownMenu(expanded = menuFor == call.id, onDismissRequest = { menuFor = null }) {
                        DropdownMenuItem(text = { Text(t("Call")) }, leadingIcon = { Icon(Icons.Filled.Call, null) },
                            onClick = { menuFor = null; onCall(call.otherId, call.otherName, call.otherPhoto, false) })
                        DropdownMenuItem(text = { Text(t("Video Call")) }, leadingIcon = { Icon(Icons.Filled.Videocam, null) },
                            onClick = { menuFor = null; onCall(call.otherId, call.otherName, call.otherPhoto, true) })
                        DropdownMenuItem(text = { Text(t("Message")) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Chat, null) },
                            onClick = { menuFor = null; onMessage(call.otherId) })
                        DropdownMenuItem(text = { Text(t("Delete"), color = LT.Red) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = LT.Red) },
                            onClick = {
                                menuFor = null
                                calls = calls?.filter { it.id != call.id }
                                scope.launch { runCatching { Db.hideCall(call.id) } }
                            })
                    }
                }
                HorizontalDivider(Modifier.padding(start = 74.dp), thickness = 0.5.dp)
            }
        }
    }
}

/**
 * Contacts tab. Tap to message; long-press for Message / Call / Video Call / Copy Phone / Delete.
 * A contact that isn't on Let Talk can't be messaged or called (same message as iOS).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContactsScreen(onAdd: () -> Unit, onMessage: (String) -> Unit, onCall: StartCall, onGroupCall: ((List<String>) -> Unit)? = null) {
    var pickGroup by remember { mutableStateOf(false) }
    var contacts by remember { mutableStateOf<List<Contact>?>(null) }
    var misses by remember { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(Unit) {
        while (true) {
            runCatching { Db.contacts() }.onSuccess { contacts = it; misses = 0 }.onFailure { misses++ }
            delay(5000)
        }
    }

    /** Finds the contact's Let Talk account, then runs `action`. */
    fun withUser(c: Contact, action: (String) -> Unit) {
        scope.launch {
            runCatching { Db.userIdFor(c) }
                .onSuccess(action)
                .onFailure { error = (it as? UserFacingException)?.message ?: t("Please check your connection and try again.") }
        }
    }

    val list = contacts.orEmpty().filter {
        query.isBlank() || it.name.contains(query, true) || it.number.filter(Char::isDigit).contains(query.filter(Char::isDigit).ifEmpty { "\u0000" })
    }
    Column(Modifier.fillMaxSize()) {
        LargeTitle(t("Contacts")) {
            if (onGroupCall != null) {
                IconButton(onClick = { pickGroup = true }, modifier = Modifier.tourTarget("group")) { Icon(Icons.Filled.Groups, "New group call", tint = LT.Green) }
            }
            IconButton(onClick = onAdd) { Icon(Icons.Filled.PersonAdd, t("Add Contact"), tint = LT.Green) }
        }
        SearchField(query, { query = it }, t("Search contacts"))
        error?.let { ErrorNote(it) { error = null } }
        if (error == null && contacts != null && misses > 1) ErrorNote(t("Please check your connection and try again."))
        when {
            contacts == null -> LoadingOrOffline(misses > 0)
            list.isEmpty() -> CenteredEmpty(Icons.Filled.People, t("No Contacts"), t("Add contacts to start messaging."))
        }
        LazyColumn {
            list.groupBy { it.name.firstOrNull()?.uppercaseChar() ?: '#' }.toSortedMap().forEach { (letter, group) ->
                item(key = "h$letter") {
                    Text(
                        "$letter", fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
                    )
                }
                items(group, key = { it.id }) { c ->
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(onClick = { withUser(c, onMessage) }, onLongClick = { menuFor = c.id })
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            PersonAvatar(c.name, c.photoUrl ?: c.userId?.let { Db.cachedProfile(it)?.photoUrl }, 42.dp, c.online)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(c.name, fontWeight = FontWeight.SemiBold)
                                Text(ltr(c.number), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                            }
                        }
                        DropdownMenu(expanded = menuFor == c.id, onDismissRequest = { menuFor = null }) {
                            DropdownMenuItem(text = { Text(t("Message")) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Chat, null) },
                                onClick = { menuFor = null; withUser(c, onMessage) })
                            DropdownMenuItem(text = { Text(t("Call")) }, leadingIcon = { Icon(Icons.Filled.Call, null) },
                                onClick = { menuFor = null; withUser(c) { id -> onCall(id, c.name, c.photoUrl, false) } })
                            DropdownMenuItem(text = { Text(t("Video Call")) }, leadingIcon = { Icon(Icons.Filled.Videocam, null) },
                                onClick = { menuFor = null; withUser(c) { id -> onCall(id, c.name, c.photoUrl, true) } })
                            DropdownMenuItem(text = { Text(t("Copy Phone")) }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                                onClick = { menuFor = null; clipboard.setText(AnnotatedString(c.number)) })
                            DropdownMenuItem(text = { Text(t("Delete"), color = LT.Red) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = LT.Red) },
                                onClick = {
                                    menuFor = null
                                    contacts = contacts?.filter { it.id != c.id }
                                    scope.launch { runCatching { Db.deleteContact(c.id) }.onFailure { error = t("Please check your connection and try again.") } }
                                })
                        }
                    }
                }
            }
        }
    }
    GroupPickerHost(pickGroup, { ids -> pickGroup = false; onGroupCall?.invoke(ids) }, { pickGroup = false })
}

@Composable
private fun GroupPickerHost(show: Boolean, onDone: (List<String>) -> Unit, onCancel: () -> Unit) {
    if (show) com.upappllc.lettalk.ui.call.GroupPeoplePicker("New group call", 3, emptySet(), { people -> onDone(people.mapNotNull { it.userId }) }, onCancel)
}

/** Translator tab: two languages, one conversation (server `translate` function, like iOS). */
@Composable
fun TranslatorScreen() {
    var from by remember { mutableStateOf(Languages.named(AppState.language) ?: Languages.all[0]) }
    var to by remember { mutableStateOf(if (from.code == "es") Languages.all[0] else Languages.all[1]) }
    var input by rememberSaveable { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pickFor by remember { mutableStateOf<String?>(null) }
    var askConsent by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    fun translate() {
        if (input.isBlank()) return
        if (!AppState.aiConsent) { askConsent = true; return }
        busy = true; error = null
        scope.launch {
            runCatching { Db.translate(input.trim(), from.code, to.code) }
                .onSuccess { output = it.text }
                .onFailure { error = t("Translation is unavailable right now.") }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        LargeTitle(t("Translator"))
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
                    .background(LT.Blue)
                    .clickable { val f = from; from = to; to = f; if (output.isNotBlank()) { input = output; output = "" } },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.SwapHoriz, t("Swap Languages"), tint = Color.White) }
            LanguageTile(to.native, Modifier.weight(1f)) { pickFor = "to" }
        }
        Box {
            DropdownMenu(expanded = pickFor != null, onDismissRequest = { pickFor = null }) {
                Languages.all.forEach { lang ->
                    DropdownMenuItem(text = { Text("${lang.native}  ·  ${lang.name}") }, onClick = {
                        if (pickFor == "from") from = lang else to = lang
                        pickFor = null
                        output = ""
                    })
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = input, onValueChange = { input = it },
            placeholder = { Text(t("Text in your language")) },
            minLines = 4,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(10.dp))
        Button(onClick = { translate() }, enabled = input.isNotBlank() && !busy, modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth()) {
            Text(t(if (busy) "Translating..." else "Translate"))
        }
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(to.native, fontWeight = FontWeight.SemiBold, color = LT.Blue)
                Spacer(Modifier.height(6.dp))
                Text(
                    error ?: output.ifBlank { t("Your translation appears here.") },
                    color = if (error != null) LT.Red else if (output.isBlank()) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface,
                    fontSize = 17.sp
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = {
                        val text = output
                        val voice = AppState.profile?.effectiveVoiceId
                        if (text.isBlank()) return@IconButton
                        scope.launch {
                            if (voice == null || runCatching { VoicePlayer.speak(text, voice, to.code, inCall = false) }.isFailure) {
                                VoicePlayer.speakWithDeviceVoice(text, to.code)
                            }
                        }
                    }, enabled = output.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.VolumeUp, t("Speak")) }
                    IconButton(onClick = { clipboard.setText(AnnotatedString(output)) }, enabled = output.isNotBlank()) {
                        Icon(Icons.Filled.ContentCopy, t("Copy"))
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    if (askConsent) AiConsentDialog { ok -> askConsent = false; if (ok) translate() }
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
