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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Contact
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.ui.ltr
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.theme.LT
import kotlinx.coroutines.launch

/** "4045550111" -> "(404) 555-0111", also while typing; a leading 1 stays in front. */
internal fun dialed(digits: String): String {
    val country = digits.length == 11 && digits.startsWith("1")
    val d = if (country) digits.drop(1) else digits
    val text = when {
        d.length > 10 || d.length < 4 -> d
        d.length < 7 -> "(${d.take(3)}) ${d.drop(3)}"
        else -> "(${d.take(3)}) ${d.substring(3, 6)}-${d.drop(6)}"
    }
    return if (country) "1 $text" else text
}

/** Calls › dial pad: type a Let Talk number and call it, voice or video. */
@Composable
fun DialPad(onCall: StartCall, onClose: () -> Unit) {
    var digits by rememberSaveable { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var contacts by remember { mutableStateOf<List<Contact>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(Unit) { runCatching { Db.contacts() }.onSuccess { contacts = it } }

    val ready = digits.length == 10 || (digits.length == 11 && digits.startsWith("1"))
    val ten = digits.takeLast(10)
    val saved = if (ready) contacts.firstOrNull { it.number.filter(Char::isDigit).takeLast(10) == ten } else null

    fun press(d: String) {
        if (digits.length >= 11 || busy) return
        if (AppState.vibration) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        digits += d; note = null
    }
    fun call(video: Boolean) {
        if (busy) return
        if (AppState.profile?.phone.orEmpty().filter(Char::isDigit).takeLast(10) == ten) { note = t("That's your own number."); return }
        busy = true; note = null
        scope.launch {
            runCatching { Db.personWithNumber(ten) }
                .onSuccess { p -> if (p == null) note = t("No one on Let Talk has this number.") else onCall(p.id, saved?.name ?: p.name, p.photoUrl, video) }
                .onFailure { note = t("Please check your connection and try again.") }
            busy = false
        }
    }

    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            // Keys and numbers run left to right in every language.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, t("Close")) }
                    }
                    Text(
                        if (digits.isEmpty()) t("Enter number") else ltr(dialed(digits)),
                        fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (digits.isEmpty()) 0.5f else 1f),
                    )
                    Box(Modifier.heightIn(min = 36.dp), contentAlignment = Alignment.Center) {
                        when {
                            busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            note != null -> Text(note.orEmpty(), color = LT.Red, fontSize = 14.sp, textAlign = TextAlign.Center)
                            saved != null -> Text(saved.name, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), maxLines = 1)
                        }
                    }
                    listOf(
                        listOf("1" to "", "2" to "ABC", "3" to "DEF"),
                        listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
                        listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
                    ).forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) { row.forEach { (d, l) -> Key(d, l) { press(d) } } } }
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Spacer(Modifier.size(62.dp))
                        Key("0", "") { press("0") }
                        Backspace(enabled = digits.isNotEmpty() && !busy, onOne = { digits = digits.dropLast(1); note = null }, onAll = { digits = ""; note = null })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp), modifier = Modifier.padding(top = 4.dp)) {
                        CallKey(Icons.Filled.Call, t("Audio Call"), ready && !busy) { call(false) }
                        CallKey(Icons.Filled.Videocam, t("Video Call"), ready && !busy) { call(true) }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun Key(digit: String, letters: String, onPress: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        modifier = Modifier.size(62.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onPress)
    ) {
        Text(digit, fontSize = 24.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
        if (letters.isNotEmpty()) Text(letters, fontSize = 10.sp, lineHeight = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.clearAndSetSemantics { })
    }
}

/** One tap: the last digit. Long press: everything. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Backspace(enabled: Boolean, onOne: () -> Unit, onAll: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(62.dp).clip(CircleShape).alpha(if (enabled) 1f else 0.3f)
            .combinedClickable(enabled = enabled, onLongClickLabel = t("Clear"), onLongClick = onAll, onClick = onOne)
    ) { Icon(Icons.AutoMirrored.Filled.Backspace, t("Delete digit")) }
}

@Composable
private fun CallKey(icon: ImageVector, label: String, enabled: Boolean, onPress: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(62.dp).clip(CircleShape).background(if (enabled) LT.Green else Color.Gray.copy(alpha = 0.5f)).clickable(enabled = enabled, onClick = onPress)
    ) { Icon(icon, label, tint = Color.White) }
}
