package com.upappllc.lettalk.ui.main

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import com.upappllc.lettalk.ui.components.readPickedFile
import com.upappllc.lettalk.ui.components.VoiceRecorder
import com.upappllc.lettalk.ui.components.VoiceNotePlayer
import androidx.core.content.ContextCompat
import android.net.Uri
import android.content.pm.PackageManager
import android.content.Intent
import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Videocam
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.ChatMessage
import com.upappllc.lettalk.data.ChatSummary
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Languages
import com.upappllc.lettalk.data.MessageTranslator
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.data.Contact
import com.upappllc.lettalk.data.Outbox
import com.upappllc.lettalk.data.SharedContact
import com.upappllc.lettalk.data.SharedPlace
import com.upappllc.lettalk.data.messageLabel
import com.upappllc.lettalk.ui.components.ShareContactDialog
import com.upappllc.lettalk.ui.components.ShareLocationDialog
import com.upappllc.lettalk.ui.components.SharedContactDialog
import com.upappllc.lettalk.ui.components.openPlace
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Person
import com.upappllc.lettalk.data.ApiException
import com.upappllc.lettalk.ui.components.CenteredEmpty
import com.upappllc.lettalk.ui.components.ErrorNote
import com.upappllc.lettalk.ui.components.LoadingOrOffline
import com.upappllc.lettalk.ui.openAppSettings
import com.upappllc.lettalk.ui.components.PersonAvatar
import com.upappllc.lettalk.ui.components.formatTime
import com.upappllc.lettalk.ui.components.loadJpeg
import com.upappllc.lettalk.ui.components.rememberCamera
import com.upappllc.lettalk.ui.components.rememberMediaUrl
import com.upappllc.lettalk.ui.ltr
import com.upappllc.lettalk.ui.openSafely
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.theme.AppTheme
import com.upappllc.lettalk.ui.theme.BubbleColor
import com.upappllc.lettalk.ui.theme.LT
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/** Big bold page title like the iPhone's large navigation titles, with icons on the right. */
@Composable
fun LargeTitle(title: String, actions: @Composable () -> Unit = {}) {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
        Text(title, fontSize = 32.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String) {
    TextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

/** What a chat row shows for the last message: my text as sent, theirs translated into my language. */
private fun previewText(chat: ChatSummary, me: String?): String {
    val content = chat.lastContent ?: return ""
    messageLabel(chat.lastType)?.let { return t(it) }
    return MessageTranslator.previewTranslation(content, chat.lastSenderId, me) ?: content
}

/** Chats tab: my conversations (polled every 3 s, like iOS), last message translated into my language. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatsScreen(onOpenChat: (String) -> Unit, onNewChat: () -> Unit, onSettings: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var chats by remember { mutableStateOf<List<ChatSummary>?>(null) }
    var misses by remember { mutableStateOf(0) }   // failed refreshes in a row
    var menuFor by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val me = AppState.myId

    LaunchedEffect(reload) {
        while (true) {
            runCatching { Db.chats() }.onFailure { misses++ }.onSuccess { list ->
                chats = list
                misses = 0
                list.forEach { c -> c.lastContent?.let { if (c.lastType == "text" || c.lastType == null) MessageTranslator.translatePreview(it, c.lastSenderId, me) } }
            }
            delay(3000)
        }
    }

    val shown = chats.orEmpty().filter {
        it.otherId !in AppState.blocked &&
            (query.isBlank() || it.otherName.contains(query, true) || (it.lastContent ?: "").contains(query, true))
    }
    Column(Modifier.fillMaxSize()) {
        LargeTitle(t("Chats")) {
            IconButton(onClick = onNewChat) { Icon(Icons.Filled.Edit, t("New Message"), tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, t("Settings"), tint = MaterialTheme.colorScheme.primary) }
        }
        SearchField(query, { query = it }, t("Search conversations"))
        if (chats != null && misses > 1) ErrorNote(t("Please check your connection and try again."))
        when {
            chats == null -> LoadingOrOffline(misses > 0)
            shown.isEmpty() -> CenteredEmpty(Icons.Filled.ChatBubbleOutline, t("No Conversations"), t("Start a conversation with someone."))
        }
        LazyColumn {
            items(shown, key = { it.id }) { chat ->
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(onClick = { onOpenChat(chat.otherId) }, onLongClick = { menuFor = chat.id })
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        PersonAvatar(chat.otherName, chat.otherPhoto, 50.dp, chat.otherOnline)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (chat.isPinned) Icon(Icons.Filled.PushPin, null, tint = LT.Orange, modifier = Modifier.size(14.dp))
                                Text(chat.otherName, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(formatTime(chat.lastTime), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    previewText(chat, me), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), fontSize = 14.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chat.unread > 0) {
                                    Box(
                                        Modifier.padding(start = 8.dp).size(20.dp).clip(CircleShape).background(AppTheme.current.solid),
                                        contentAlignment = Alignment.Center
                                    ) { Text("${minOf(chat.unread, 99)}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                }
                            }
                        }
                    }
                    DropdownMenu(expanded = menuFor == chat.id, onDismissRequest = { menuFor = null }) {
                        DropdownMenuItem(
                            text = { Text(t(if (chat.isPinned) "Unpin" else "Pin")) },
                            leadingIcon = { Icon(Icons.Filled.PushPin, null) },
                            onClick = {
                                menuFor = null
                                scope.launch { runCatching { Db.setPinned(chat.id, !chat.isPinned) }; reload++ }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(t("Delete Chat"), color = LT.Red) },
                            leadingIcon = { Icon(Icons.Filled.Delete, null, tint = LT.Red) },
                            onClick = {
                                menuFor = null
                                chats = chats?.filter { it.id != chat.id }
                                scope.launch { runCatching { Db.hideChat(chat.id) } }
                            }
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(start = 78.dp), thickness = 0.5.dp)
            }
        }
    }
}

/** Asks once before any text is sent to the translation providers (iOS AIConsent). */
@Composable
fun AiConsentDialog(onDone: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text(t("Before we translate")) },
        text = {
            Text(t("Your phone's speech service turns what you say into text. On many phones this is Google's, and it can use the internet. To translate, Let Talk sends the text (not audio) to secure third-party cloud translation services. We do not sell this data, and we do not use it for advertising."))
        },
        confirmButton = { TextButton(onClick = { AppState.changeAiConsent(true); onDone(true) }) { Text(t("I Agree")) } },
        dismissButton = { TextButton(onClick = { onDone(false) }) { Text(t("Cancel")) } }
    )
}

/**
 * A conversation with one Let Talk user. Incoming messages show translated into my language with
 * "Translated from … · Show Original"; read receipts are sent for what's on screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(otherId: String, onBack: () -> Unit, onCall: (otherId: String, name: String, photo: String?, video: Boolean) -> Unit) {
    val me = AppState.myId ?: ""
    val chatId = remember(otherId) { Db.chatId(me, otherId) }
    var otherName by remember { mutableStateOf(Db.cachedProfile(otherId)?.name ?: "") }
    var otherPhoto by remember { mutableStateOf(Db.cachedProfile(otherId)?.photoUrl) }
    var otherOnline by remember { mutableStateOf(false) }
    val messages = remember(otherId) { mutableStateListOf<ChatMessage>() }
    // Mine that haven't reached the server yet: kept when this screen closes.
    val waiting = Outbox.forChat(me, otherId)
    var loaded by remember(otherId) { mutableStateOf(false) }
    var misses by remember(otherId) { mutableStateOf(0) }
    val showingOriginal = remember { mutableStateMapOf<String, Boolean>() }
    var draft by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    fun problem(text: String, action: Pair<String, () -> Unit>? = null) { error = text; errorAction = action }
    var askConsent by remember { mutableStateOf(!AppState.aiConsent && AppState.autoTranslate) }
    var sendingPhoto by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val blocked = otherId in AppState.blocked

    fun sent(r: Result<ChatMessage>, media: Boolean) {
        r.onSuccess { m -> error = null; if (messages.none { it.id == m.id }) messages.add(m) }
            .onFailure {
                val refused = it is ApiException && (it.status == 403 || (it.status == 400 && !media))   // the server said no: trying again won't help
                when {
                    refused -> problem(t("This message can't be delivered to this person."))
                    // The one under this line, or an older one: "Try Again" takes everything that is waiting.
                    media -> problem(t("Couldn't send it. Please try again."), t("Try Again") to {
                        error = null
                        Outbox.forChat(me, otherId).filter { w -> w.failed && w.isMedia }.forEach { w -> Outbox.retry(w.id) { again -> sent(again, true) } }
                    })
                    else -> problem(t("Your message wasn't sent. Check your connection and try again."))
                }
            }
    }
    fun retry(id: String) {
        val media = waiting.firstOrNull { it.id == id }?.isMedia ?: return
        Outbox.retry(id) { sent(it, media) }
    }

    LaunchedEffect(otherId) {
        Db.profile(otherId)?.let { otherName = it.name; otherPhoto = it.photoUrl; otherOnline = it.isOnline }
        // A saved contact's name wins, like iOS.
        runCatching { Db.contacts() }.getOrNull()?.firstOrNull { it.userId == otherId }?.let { otherName = it.name }
        runCatching { Db.openChat(otherId) }
    }

    LaunchedEffect(chatId) {
        while (true) {
            runCatching { Db.messages(chatId) }.onFailure { misses++ }.onSuccess { list ->
                loaded = true; misses = 0
                val atBottom = !listState.canScrollBackward   // the list hangs from the bottom: "back" is down
                val grew = list.size != messages.size || list.lastOrNull()?.id != messages.lastOrNull()?.id
                // Just sent, and this answer was on its way before that: keep it until the next one.
                val justSent = messages.filter { m -> m.senderId == me && list.none { it.id == m.id } && m.timestamp.isAfter(Supa.serverNow().minusSeconds(10)) }
                messages.clear(); messages.addAll(list + justSent)
                // It did arrive, only the answer got lost: let the outbox finish (chat list, the other person's notification).
                Outbox.forChat(me, otherId).filter { w -> w.failed && list.any { it.id == w.id } }.forEach { w -> Outbox.retry(w.id) { sent(it, w.isMedia) } }
                MessageTranslator.translateIncoming(list, me)
                val unread = list.filter { it.receiverId == me && it.readAt == null }.map { it.id }
                if (unread.isNotEmpty()) Db.markRead(unread)
                if (grew && (atBottom || messages.size <= 20)) listState.scrollToItem(0)
            }
            delay(2000)
        }
    }

    val uploading = waiting.any { it.isMedia && !it.failed }
    // A new message of mine, or one that just failed, must be in view with its "Retry" (a tall photo hid it on small phones).
    val failedCount = waiting.count { it.failed }
    LaunchedEffect(waiting.size, failedCount) {
        if (waiting.isNotEmpty()) listState.scrollToItem(0)
    }
    var reported by remember { mutableStateOf<String?>(null) }   // the message to report, or null: the person
    var shownContact by remember { mutableStateOf<Pair<Contact, Boolean>?>(null) }

    /** A photo, voice note or file. Goes on when the chat is closed; when it fails it stays here with "Retry", same ID. */
    fun upload(type: String, bytes: ByteArray, name: String? = null, mimeType: String? = null) {
        error = null
        Outbox.sendMedia(me, otherId, type, bytes, name, mimeType) { sent(it, true) }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        sendingPhoto = true
        scope.launch {
            val jpeg = loadJpeg(context, uri)
            sendingPhoto = false
            if (jpeg == null) problem(t("Photo unavailable"))
            else upload("image", jpeg)
        }
    }

    val takePhoto = rememberCamera(
        onRefused = { problem(t("Turn on Camera for Let Talk in Settings to take a photo."), t("Open Settings") to { openAppSettings(context) }) },
        onBusy = { sendingPhoto = it }
    ) { jpeg -> if (jpeg == null) problem(t("Photo unavailable")) else upload("image", jpeg) }

    val recorder = remember { VoiceRecorder(context) }
    var attachMenu by remember { mutableStateOf(false) }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) problem(t("Microphone access is off for Let Talk. Turn it on in Settings to send voice messages."), t("Open Settings") to { openAppSettings(context) })
        else if (!recorder.start()) problem(t("Couldn't start recording. Please try again."))
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val picked = readPickedFile(context, uri)
        if (picked == null) { problem(t("That file is too big (25 MB at most) or can't be read.")); return@rememberLauncherForActivityResult }
        upload("file", picked.bytes, picked.name, picked.mimeType)
    }

    fun send(text: String, type: String = "text") {
        Outbox.send(me, otherId, text, type) { sent(it, false) }
        scope.launch { listState.scrollToItem(0) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PersonAvatar(otherName.ifBlank { "?" }, otherPhoto, 36.dp)
                        Column(Modifier.padding(start = 10.dp)) {
                            Text(otherName, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (otherOnline) Text(t("Online"), fontSize = 12.sp, color = LT.Green)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { onCall(otherId, otherName, otherPhoto, false) }, enabled = !blocked) {
                        Icon(Icons.Filled.Call, t("Voice Call"), tint = LT.Green)
                    }
                    IconButton(onClick = { onCall(otherId, otherName, otherPhoto, true) }, enabled = !blocked) {
                        Icon(Icons.Filled.Videocam, t("Video Call"), tint = LT.Green)
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, t("More")) }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (blocked) {
                                DropdownMenuItem(
                                    text = { Text(t("Unblock")) },
                                    leadingIcon = { Icon(Icons.Filled.Block, null) },
                                    onClick = { menuOpen = false; scope.launch { runCatching { Db.unblock(otherId) }.onFailure { problem(t("Please check your connection and try again.")) } } }
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text(t("Block %@", otherName), color = LT.Red) },
                                    leadingIcon = { Icon(Icons.Filled.Block, null, tint = LT.Red) },
                                    onClick = { menuOpen = false; dialog = "block" }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(t("Report")) },
                                leadingIcon = { Icon(Icons.Filled.Flag, null) },
                                onClick = { menuOpen = false; dialog = "report" }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Box {
                    IconButton(onClick = { attachMenu = true }, enabled = !blocked && !sendingPhoto && !uploading) {
                        if (sendingPhoto || uploading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Filled.Add, t("Add"), tint = MaterialTheme.colorScheme.primary)
                    }
                    DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                        DropdownMenuItem(text = { Text(t("Photo")) }, leadingIcon = { Icon(Icons.Filled.Photo, null) }, onClick = {
                            attachMenu = false
                            openSafely(context) { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        })
                        DropdownMenuItem(text = { Text(t("Take Photo")) }, leadingIcon = { Icon(Icons.Filled.PhotoCamera, null) }, onClick = {
                            attachMenu = false; takePhoto()
                        })
                        DropdownMenuItem(text = { Text(t("Document")) }, leadingIcon = { Icon(Icons.Filled.AttachFile, null) }, onClick = {
                            attachMenu = false
                            openSafely(context) { filePicker.launch(arrayOf("*/*")) }
                        })
                        DropdownMenuItem(text = { Text(t("My Location")) }, leadingIcon = { Icon(Icons.Filled.LocationOn, null) }, onClick = {
                            attachMenu = false; dialog = "location"
                        })
                        DropdownMenuItem(text = { Text(t("Contact")) }, leadingIcon = { Icon(Icons.Filled.Person, null) }, onClick = {
                            attachMenu = false; dialog = "contact"
                        })
                    }
                }
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it },
                    placeholder = { Text(if (recorder.isRecording) t("Recording… tap ■ to send") else t("Type a message...")) },
                    shape = RoundedCornerShape(22.dp),
                    enabled = !blocked,
                    maxLines = 5,
                    modifier = Modifier.weight(1f)
                )
                if (draft.isBlank()) {
                    // Mic: first tap records, second tap sends the voice message (like iOS).
                    IconButton(onClick = {
                        if (recorder.isRecording) {
                            val audio = recorder.stop()
                            if (audio != null) upload("audio", audio)
                        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            if (!recorder.start()) problem(t("Couldn't start recording. Please try again."))
                        } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }, enabled = !blocked && !uploading) {
                        if (recorder.isRecording) Icon(Icons.Filled.Stop, t("Send"), tint = LT.Red)
                        else Icon(Icons.Filled.Mic, t("Voice Message"), tint = MaterialTheme.colorScheme.primary)
                    }
                } else {
                    IconButton(onClick = {
                        val text = draft.trim()
                        if (text.isNotEmpty()) { draft = ""; send(text) }
                    }, enabled = !blocked) {
                        Icon(Icons.AutoMirrored.Filled.Send, t("Send"), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            error?.let { ErrorNote(it, errorAction) { error = null } }
            if (error == null && loaded && misses > 1) ErrorNote(t("Please check your connection and try again."))
            if (messages.isEmpty() && waiting.isEmpty()) {
                if (!loaded) LoadingOrOffline(misses > 0)
                else CenteredEmpty(Icons.Filled.ChatBubbleOutline, t("No messages yet"), t("Every message arrives in the reader's language, with the original one tap away."))
            }
            // Newest first and drawn from the bottom up, so the newest stays in view by itself when a photo finishes loading, the
            // red line appears or the keyboard opens. (Drawn from the top, a photo that loaded late pushed its "Retry" out of view.)
            LazyColumn(
                state = listState,
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top),
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)
            ) {
                item { Spacer(Modifier.height(8.dp)) }
                items((messages + waiting.filter { p -> messages.none { it.id == p.id } }.map { it.asMessage() }).asReversed(), key = { it.id }) { m ->
                    MessageBubble(
                        m = m,
                        fromMe = m.senderId == me,
                        failed = waiting.any { it.id == m.id && it.failed },
                        showOriginal = showingOriginal[m.id] == true,
                        onToggle = { showingOriginal[m.id] = showingOriginal[m.id] != true },
                        onRetry = { retry(m.id) },
                        onDiscard = { Outbox.discard(m.id); error = null },
                        onContact = { shownContact = it to (m.senderId != me && it.userId != me) },
                        onReport = { reported = m.id; dialog = "report" },
                    )
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }

    if (askConsent) AiConsentDialog { ok -> askConsent = false; if (ok) MessageTranslator.translateIncoming(messages, me) }

    when (dialog) {
        "block" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(t("Block %@", otherName)) },
            text = { Text(t("They won't be able to call or message you, and you won't see their messages.")) },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    scope.launch { runCatching { Db.block(otherId) }.onFailure { problem(t("Please check your connection and try again.")) } }
                }) { Text(t("Block"), color = LT.Red) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(t("Cancel")) } }
        )
        "report" -> ReportDialog(userId = otherId, userName = otherName, messageId = reported, onDone = { dialog = null; reported = null })
        "location" -> ShareLocationDialog(onSend = { send(it.content, "location") }, onDone = { dialog = null })
        "contact" -> ShareContactDialog(onPick = { send(SharedContact.toContent(it), "contact") }, onDone = { dialog = null })
    }
    shownContact?.let { (c, canAdd) -> SharedContactDialog(c, canAdd) { shownContact = null } }
}

/** Report a user (reports table, reviewed within 24 h). */
@Composable
fun ReportDialog(userId: String, userName: String, messageId: String? = null, onDone: () -> Unit) {
    val reasons = listOf("Spam", "Harassment or bullying", "Inappropriate content", "Impersonation", "Threats or violence", "Other")
    var reason by remember { mutableStateOf(reasons[0]) }
    var details by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (result == true) {
        AlertDialog(
            onDismissRequest = onDone,
            title = { Text(t("Report sent")) },
            text = { Text(t("Thank you. We will review it within 24 hours.")) },
            confirmButton = { TextButton(onClick = onDone) { Text(t("OK")) } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(t("Report") + " " + userName) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                reasons.forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { reason = r }) {
                        RadioButton(selected = reason == r, onClick = { reason = r })
                        Text(t(r))
                    }
                }
                OutlinedTextField(details, { details = it }, label = { Text(t("Details (optional)")) }, maxLines = 4)
                Spacer(Modifier.height(6.dp))
                Text(t("Our team reviews reports within 24 hours. You can also block this user."), fontSize = 12.sp)
                if (result == false) Text(t("Couldn't send report") + ". " + t("Please check your connection and try again."), color = LT.Red, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch { result = runCatching { Db.report(userId, reason, details, messageId) }.isSuccess; busy = false }
            }) { Text(t("Submit Report")) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(t("Close")) } }
    )
}

@Composable
private fun MessageBubble(
    m: ChatMessage,
    fromMe: Boolean,
    failed: Boolean,
    showOriginal: Boolean,
    onToggle: () -> Unit,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    onContact: (Contact) -> Unit,
    onReport: () -> Unit,
) {
    val translated = if (!fromMe) MessageTranslator.translation(m) else null
    val sourceCode = if (translated != null) MessageTranslator.sourceLanguage(m) else null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (fromMe) Arrangement.End else Arrangement.Start) {
        // Long press on a text: Copy (what is shown: the translation or the original), and Report for theirs.
        val isText = m.type == "text"
        var menu by remember { mutableStateOf(false) }
        val haptic = LocalHapticFeedback.current
        val clipboard = LocalClipboardManager.current
        val context = LocalContext.current
        Box {
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(t("Copy")) }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = {
                menu = false
                clipboard.setText(AnnotatedString(if (translated != null && !showOriginal) translated else m.content))
                // Android 13 and newer show this themselves.
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, t("Copied"), Toast.LENGTH_SHORT).show()
            })
            if (failed) DropdownMenuItem(text = { Text(t("Send Again")) }, leadingIcon = { Icon(Icons.Filled.Refresh, null) }, onClick = { menu = false; onRetry() })
            if (!fromMe) DropdownMenuItem(text = { Text(t("Report")) }, leadingIcon = { Icon(Icons.Filled.Flag, null) }, onClick = { menu = false; onReport() })
        }
        Surface(
            shape = RoundedCornerShape(AppState.bubbleCorner.dp),
            color = if (fromMe) BubbleColor.current.color else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.widthIn(max = 290.dp).then(
                if (!isText) Modifier else Modifier
                    .pointerInput(m.id) { detectTapGestures(onLongPress = { if (AppState.vibration) haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true }) }
                    .semantics { onLongClick(t("More")) { menu = true; true } }
            )
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
                val image = m.attachments.firstOrNull { it.type == "image" }
                val audio = m.attachments.firstOrNull { it.type == "audio" }
                val doc = m.attachments.firstOrNull { it.type == "document" }
                val textColor = if (fromMe) Color.White else MaterialTheme.colorScheme.onSurface
                if (m.type == "audio") {
                    val url = rememberMediaUrl(audio?.url)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(enabled = url != null) { if (url != null) VoiceNotePlayer.toggle(m.id, url) }
                    ) {
                        Icon(if (VoiceNotePlayer.playingId == m.id) Icons.Filled.Stop else Icons.Filled.PlayArrow, null, tint = textColor)
                        Text(" " + t("Voice Message"), color = textColor, fontSize = 16.sp)
                    }
                } else if (m.type == "file" && doc != null) {
                    val context = LocalContext.current
                    val url = rememberMediaUrl(doc.url)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(enabled = url != null) {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        }
                    ) {
                        Icon(Icons.Filled.InsertDriveFile, null, tint = textColor)
                        Column(Modifier.padding(start = 6.dp)) {
                            Text(doc.name.ifBlank { t("Document") }, color = textColor, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (doc.size > 0) Text("%.1f MB".format(doc.size / 1_048_576.0), color = textColor.copy(alpha = 0.7f), fontSize = 11.sp)
                        }
                    }
                } else if (m.type == "location") {
                    val context = LocalContext.current
                    val place = remember(m.content) { SharedPlace.from(m.content) }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable(enabled = place != null) { place?.let { openPlace(context, it) } }.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.Map, null, tint = textColor, modifier = Modifier.size(40.dp))
                        Text(t(if (place != null) "Location · Tap to Open" else "Location"), color = textColor, fontSize = 14.sp)
                    }
                } else if (m.type == "contact") {
                    val contact = remember(m.content) { SharedContact.from(m.content) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(enabled = contact != null) { contact?.let(onContact) }
                    ) {
                        Icon(Icons.Filled.Person, t("Contact"), tint = textColor, modifier = Modifier.size(32.dp))
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(contact?.name?.ifBlank { null } ?: t("Contact"), color = textColor, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            contact?.number?.ifBlank { null }?.let { Text(ltr(it), color = textColor.copy(alpha = 0.8f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                } else if (m.type == "image" && image != null) {
                    val url = rememberMediaUrl(image.url)
                    if (url != null) {
                        AsyncImage(
                            model = url, contentDescription = t("Photo"), contentScale = ContentScale.Crop,
                            modifier = Modifier.widthIn(max = 260.dp).heightIn(max = 320.dp).clip(RoundedCornerShape(12.dp))
                        )
                    } else {
                        Text(t("Photo"), color = if (fromMe) Color.White else MaterialTheme.colorScheme.onSurface)
                    }
                } else {
                    Text(
                        if (translated != null && !showOriginal) translated else m.content,
                        color = if (fromMe) Color.White else MaterialTheme.colorScheme.onSurface,
                        fontSize = AppState.bubbleFont.sp
                    )
                }
                // The original stays readable meanwhile; it never just looks as if nothing was happening.
                if (!fromMe && isText) when (MessageTranslator.progress(m)) {
                    MessageTranslator.Progress.Working -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                        Text(" " + t("Translating..."), color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                    }
                    MessageTranslator.Progress.Failed -> Column(Modifier.padding(top = 4.dp).clickable { MessageTranslator.retry(m, AppState.myId) }) {
                        Text(t("Translation is unavailable right now."), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), fontSize = 12.sp)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                            Icon(Icons.Filled.Refresh, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                            Text(" " + t("Retry"), color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    null -> {}
                }
                if (translated != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 4.dp).clickable(onClick = onToggle)
                    ) {
                        Icon(Icons.Filled.Translate, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                        val langName = Languages.named(sourceCode)?.let { java.util.Locale(it.code).getDisplayLanguage(java.util.Locale.getDefault()) }
                        Text(
                            " " + when {
                                showOriginal -> t("Show Translation")
                                langName != null -> t("Translated from %@ · Show Original", langName)
                                else -> t("Translated · Show Original")
                            },
                            color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    Text(
                        formatTime(m.timestamp), fontSize = 11.sp,
                        color = if (fromMe) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                    if (fromMe) {
                        when {
                            failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(Modifier.clickable(onClick = onRetry).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.ErrorOutline, null, tint = Color.White, modifier = Modifier.padding(start = 6.dp).size(14.dp))
                                    Text(" " + t("Retry"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Text(t("Delete"), color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp).clickable(onClick = onDiscard).padding(6.dp))
                            }
                            m.status == "sending" -> Icon(Icons.Filled.Done, null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.padding(start = 4.dp).size(13.dp))
                            else -> Icon(
                                Icons.Filled.DoneAll, if (m.readAt != null) t("Read %@", formatTime(m.readAt)) else null,
                                tint = if (m.readAt != null) Color(0xFF7CFFB2) else Color.White.copy(alpha = 0.6f),
                                modifier = Modifier.padding(start = 4.dp).size(13.dp)
                            )
                        }
                    }
                }
            }
        }
        }
    }
}
