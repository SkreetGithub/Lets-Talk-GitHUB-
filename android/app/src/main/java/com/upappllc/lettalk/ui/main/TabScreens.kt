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
            com.upappllc.lettalk.call.IncomingCallNotifier.clearMissed()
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
                IconButton(onClick = { pickGroup = true }, modifier = Modifier.tourTarget("group")) { Icon(Icons.Filled.Groups, t("New group call"), tint = LT.Green) }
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
    if (show) com.upappllc.lettalk.ui.call.GroupPeoplePicker(t("New group call"), 3, emptySet(), { people -> onDone(people.mapNotNull { it.userId }) }, onCancel)
}
