package com.upappllc.lettalk.ui.main

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.ui.components.PersonAvatar
import com.upappllc.lettalk.ui.components.SettingsGroup
import com.upappllc.lettalk.ui.openSafely
import com.upappllc.lettalk.ui.t
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.upappllc.lettalk.ui.openAppSettings
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PhonePerson(val name: String, val phones: List<String>, val match: Db.Match? = null)

/** Reads the phone's address book (names + numbers only; nothing is uploaded). */
private fun readAddressBook(context: Context): List<PhonePerson> {
    val byName = linkedMapOf<String, MutableList<String>>()
    context.contentResolver.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
        null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
    )?.use { c ->
        while (c.moveToNext()) {
            val name = c.getString(0) ?: continue
            val number = c.getString(1) ?: continue
            byName.getOrPut(name) { mutableListOf() } += number
        }
    }
    return byName.map { (name, phones) -> PhonePerson(name, phones.distinct()) }
}

/**
 * Find Friends (iOS ContactSyncView): which address-book contacts already use Let Talk. Numbers are
 * sent only as one-way SHA-256 hashes of their last 10 digits to `match-contacts`; the address book
 * is never uploaded or stored. Matches can be added with one tap; everyone else can be invited.
 */
@Composable
fun ContactSyncScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
    }
    var people by remember { mutableStateOf<List<PhonePerson>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf<Set<String>>(emptySet()) }
    var refused by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; refused = !it }
    // Back from the phone's Settings with the permission turned on.
    LifecycleResumeEffect(Unit) {
        granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        onPauseOrDispose { }
    }

    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        runCatching {
            val book = withContext(Dispatchers.IO) { readAddressBook(context) }
            val hashToPeople = mutableMapOf<String, MutableList<Int>>()
            book.forEachIndexed { i, p -> p.phones.forEach { n -> Db.phoneHash(n)?.let { hashToPeople.getOrPut(it) { mutableListOf() } += i } } }
            val matched = book.toMutableList()
            Db.matchContacts(hashToPeople.keys.toList()).forEach { m ->
                hashToPeople[m.hash]?.forEach { i -> if (matched[i].match == null) matched[i] = matched[i].copy(match = m) }
            }
            val me = AppState.myId
            val saved = Db.contacts().mapNotNull { it.userId }.toSet()
            added = saved
            matched.filter { it.match?.userId != me }
        }.onSuccess { people = it }.onFailure { error = t("Please check your connection and try again.") }
    }

    fun invite(p: PhonePerson) {
        val number = p.phones.firstOrNull().orEmpty()
        val sms = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", Db.inviteMessage())
        val ok = runCatching { context.startActivity(sms) }.isSuccess
        if (!ok) openSafely(context) { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Db.inviteMessage()), null)) }
    }

    SubPage(t("Find Friends on Let Talk"), onBack) {
        if (!granted) {
            Text(
                t("See which of your contacts already use Let Talk. Phone numbers are checked as one-way hashes; your address book isn't uploaded or stored."),
                modifier = Modifier.padding(24.dp)
            )
            Button(onClick = { permission.launch(Manifest.permission.READ_CONTACTS) }, modifier = Modifier.padding(horizontal = 24.dp)) {
                Text(t("Continue"))
            }
            // Refused: Android may never ask again, so Continue alone would do nothing.
            if (refused) TextButton(onClick = { openAppSettings(context) }, modifier = Modifier.padding(horizontal = 24.dp)) { Text(t("Open Settings")) }
            return@SubPage
        }
        error?.let { Text(it, modifier = Modifier.padding(24.dp)) }
        val list = people
        if (list == null && error == null) {
            Text(t("Checking your contacts…"), modifier = Modifier.padding(24.dp))
            CircularProgressIndicator(Modifier.padding(24.dp))
            return@SubPage
        }
        val onLetTalk = list.orEmpty().filter { it.match != null }
        val others = list.orEmpty().filter { it.match == null }
        SettingsGroup(t("Let Talk")) {
            if (onLetTalk.isEmpty()) {
                Text(t("None of your contacts are on Let Talk yet. Invite them below."), modifier = Modifier.padding(14.dp))
            }
            onLetTalk.forEach { p ->
                val m = p.match!!
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    PersonAvatar(p.name, null, 40.dp)
                    Text(p.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 12.dp))
                    if (m.userId in added) Text(t("Added"), color = MaterialTheme.colorScheme.primary)
                    else Button(onClick = {
                        scope.launch { runCatching { Db.addContactByUserId(m.userId) }.onSuccess { added = added + m.userId; error = null }.onFailure { error = t("Couldn't Save Contact") } }
                    }) { Text(t("Add")) }
                }
            }
        }
        SettingsGroup(t("Invite to Let Talk")) {
            others.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
                    Text(p.name, modifier = Modifier.weight(1f), fontSize = 15.sp)
                    OutlinedButton(onClick = { invite(p) }) { Text(t("Invite")) }
                }
            }
        }
    }
}
