package com.upappllc.lettalk.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.upappllc.lettalk.data.Contact
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.SharedPlace
import com.upappllc.lettalk.data.UserFacingException
import com.upappllc.lettalk.ui.ltr
import com.upappllc.lettalk.ui.openAppSettings
import com.upappllc.lettalk.ui.openSafely
import com.upappllc.lettalk.ui.t
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where this phone is, once, only while the "Share Location" question is open. Uses Android itself, not Google Play services. */
internal object OneShotLocation {
    private fun has(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
    /** "Approximate" is enough. */
    fun allowed(c: Context) = has(c, Manifest.permission.ACCESS_COARSE_LOCATION) || has(c, Manifest.permission.ACCESS_FINE_LOCATION)
    fun turnedOn(c: Context) = LocationManagerCompat.isLocationEnabled(c.getSystemService(LocationManager::class.java))

    /** Asks GPS and network together: the first exact answer, else the best one there is after 20 seconds, else null. */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    suspend fun find(c: Context): SharedPlace? {
        val manager = c.getSystemService(LocationManager::class.java)
        val asked = runCatching { manager.getProviders(true) }.getOrDefault(emptyList()).filter { it != LocationManager.PASSIVE_PROVIDER }
        val answers = Channel<Location?>(Channel.UNLIMITED)
        val stop = CancellationSignal()
        var waitingFor = 0
        asked.forEach { p ->
            runCatching {
                LocationManagerCompat.getCurrentLocation(manager, p, stop, ContextCompat.getMainExecutor(c)) { l: Location? -> answers.trySend(l) }
            }.onSuccess { waitingFor++ }      // GPS refuses when only the approximate place is allowed on older Androids
        }
        var best: Location? = null
        fun better(l: Location) { if (best?.let { l.accuracy < it.accuracy } != false) best = l }
        try {
            withTimeoutOrNull(20_000) {
                while (waitingFor > 0) {
                    waitingFor--
                    answers.receive()?.let(::better)
                    if (best?.let { it.accuracy <= 50f } == true) break
                }
            }
        } finally { stop.cancel() }
        if (best == null) asked.forEach { p ->
            // Indoors: where the phone was in the last two minutes is still an honest "my location".
            runCatching { manager.getLastKnownLocation(p) }.getOrNull()
                ?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 120_000_000_000L }?.let(::better)
        }
        return best?.let { SharedPlace(it.latitude, it.longitude) }
    }
}

private enum class PlaceState { Asking, Locating, Found, Denied, TurnedOff, NotFound }

/** Finds this phone's place and sends it only when "Send My Location" is tapped (iOS LocationPicker). */
@Composable
fun ShareLocationDialog(onSend: (SharedPlace) -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(PlaceState.Asking) }
    var place by remember { mutableStateOf<SharedPlace?>(null) }
    var attempt by remember { mutableStateOf(0) }
    fun check() {
        state = when {
            !OneShotLocation.allowed(context) -> PlaceState.Denied
            !OneShotLocation.turnedOn(context) -> PlaceState.TurnedOff
            else -> { attempt++; PlaceState.Locating }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { check() }
    LaunchedEffect(Unit) {
        if (OneShotLocation.allowed(context)) check()
        else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    LaunchedEffect(attempt) {
        if (attempt == 0) return@LaunchedEffect
        place = OneShotLocation.find(context)
        state = if (place != null) PlaceState.Found else PlaceState.NotFound
    }
    // Back from the phone's Settings with it turned on: go on by itself.
    LifecycleResumeEffect(Unit) {
        if ((state == PlaceState.Denied && OneShotLocation.allowed(context)) || (state == PlaceState.TurnedOff && OneShotLocation.turnedOn(context))) check()
        onPauseOrDispose { }
    }
    AlertDialog(
        onDismissRequest = onDone,
        icon = { Icon(Icons.Filled.LocationOn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp)) },
        title = { Text(t("Share Location")) },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state == PlaceState.Locating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(t(when (state) {
                    PlaceState.Asking, PlaceState.Locating -> "Finding your location…"
                    PlaceState.Found -> "Your current location is ready to send."
                    PlaceState.Denied -> "Location access is off for Let Talk. Turn it on in Settings › Let Talk › Location."
                    PlaceState.TurnedOff -> "Location is turned off on this phone."
                    PlaceState.NotFound -> "Couldn't find your location. Move somewhere with a clearer view of the sky and try again."
                }))
            }
        },
        confirmButton = {
            when (state) {
                PlaceState.Denied -> TextButton(onClick = { openAppSettings(context) }) { Text(t("Open Settings")) }
                PlaceState.TurnedOff -> TextButton(onClick = {
                    openSafely(context) { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                }) { Text(t("Open Settings")) }
                PlaceState.NotFound -> TextButton(onClick = { check() }) { Text(t("Try Again")) }
                else -> TextButton(enabled = state == PlaceState.Found, onClick = { place?.let { onDone(); onSend(it) } }) { Text(t("Send My Location")) }
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(t("Cancel")) } }
    )
}

/** The phone's map app, or the browser when it has none. */
fun openPlace(context: Context, place: SharedPlace) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${place.content}?q=${place.content}")))
    }.onFailure {
        openSafely(context) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=${place.content}"))) }
    }
}

/** Pick one of my saved contacts to share (iOS ContactPicker). */
@Composable
fun ShareContactDialog(onPick: (Contact) -> Unit, onDone: () -> Unit) {
    var list by remember { mutableStateOf<List<Contact>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        failed = false
        runCatching { Db.contacts() }.onSuccess { list = it }.onFailure { failed = true }
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(t("Share Contact")) },
        text = {
            val contacts = list
            when {
                failed -> Text(t("Please check your connection and try again."))
                contacts == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                contacts.isEmpty() -> Text(t("No Contacts") + "\n" + t("Add contacts in the Contacts tab first."))
                else -> LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(contacts, key = { it.id }) { c ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { onDone(); onPick(c) }.padding(vertical = 8.dp)
                        ) {
                            PersonAvatar(c.name.ifBlank { "?" }, c.photoUrl, 40.dp)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(c.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (c.number.isNotBlank()) Text(ltr(c.number), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { if (failed) TextButton(onClick = { attempt++ }) { Text(t("Try Again")) } },
        dismissButton = { TextButton(onClick = onDone) { Text(t("Cancel")) } }
    )
}

/** A contact someone sent me: its details, and "Add Contact" to keep it. */
@Composable
fun SharedContactDialog(contact: Contact, canAdd: Boolean, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(contact.name.ifBlank { t("Contact") }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (contact.number.isNotBlank()) Text(ltr(contact.number), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (contact.email.isNotBlank()) Text(contact.email, maxLines = 1, overflow = TextOverflow.Ellipsis)
                result?.let { Text(it) }
            }
        },
        confirmButton = {
            if (canAdd && !added) TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    runCatching {
                        // With a Let Talk account: the account's own name and number, not what the sender typed.
                        val account = try { contact.userId?.let { Db.addContactByUserId(it).name } } catch (gone: UserFacingException) { null }
                        account ?: contact.name.also { Db.addContact(it, contact.number, contact.email) }
                    }.onSuccess { added = true; result = t("Added") + ": " + it }
                        .onFailure { result = t("Please check your connection and try again.") }
                    busy = false
                }
            }) { Text(t("Add Contact")) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(t("Close")) } }
    )
}
