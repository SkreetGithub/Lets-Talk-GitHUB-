package com.upappllc.lettalk.ui.call

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.upappllc.lettalk.NEEDS_MIC
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Contact
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupStatus
import com.upappllc.lettalk.group.GroupTile
import com.upappllc.lettalk.group.GroupTranslation
import com.upappllc.lettalk.ui.components.PersonAvatar
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.theme.LT
import com.upappllc.lettalk.ui.theme.LightStatusBarIcons
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/** Pick up to `max` Let Talk contacts (for "New group call" and "Add person"). */
@Composable
fun GroupPeoplePicker(title: String, max: Int, exclude: Set<String>, onDone: (List<Contact>) -> Unit, onCancel: () -> Unit) {
    var contacts by remember { mutableStateOf<List<Contact>>(emptyList()) }
    var picked by remember { mutableStateOf<List<Contact>>(emptyList()) }
    LaunchedEffect(Unit) {
        contacts = runCatching { Db.contacts() }.getOrDefault(emptyList()).filter { it.userId != null && it.userId !in exclude }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(t("Up to %s", max), fontSize = 12.sp)
                if (contacts.isEmpty()) Text(t("Add contacts in the Contacts tab first."))
                contacts.forEach { c ->
                    val on = picked.any { it.id == c.id }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable {
                            picked = if (on) picked.filter { it.id != c.id } else if (picked.size < max) picked + c else picked
                        }.padding(vertical = 4.dp)
                    ) {
                        Checkbox(checked = on, onCheckedChange = null)
                        PersonAvatar(c.name, c.photoUrl, 32.dp)
                        Text(c.name, modifier = Modifier.padding(start = 10.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(picked) }, enabled = picked.isNotEmpty()) { Text(t("Call")) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(t("Cancel")) } }
    )
}

@Composable
private fun RemoteVideo(userId: String, modifier: Modifier) {
    var view by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    val version = GroupCallManager.tracksVersion
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(CallManager.eglBase.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                view = this
            }
        },
        onRelease = { it.release() },
        modifier = modifier
    )
    DisposableEffect(view, version) {
        val v = view
        if (v != null) GroupCallManager.addRemoteSink(userId, v)
        onDispose { if (v != null) GroupCallManager.removeRemoteSink(userId, v) }
    }
}

@Composable
private fun LocalVideo(modifier: Modifier) {
    var view by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    val version = GroupCallManager.tracksVersion
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(CallManager.eglBase.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                view = this
            }
        },
        update = { it.setMirror(AppState.mirrorFrontCamera) },
        onRelease = { it.release() },
        modifier = modifier
    )
    DisposableEffect(view, version) {
        val v = view
        if (v != null) GroupCallManager.localVideo?.addSink(v)
        onDispose { if (v != null) runCatching { GroupCallManager.localVideo?.removeSink(v) } }
    }
}

/** One tile: video or avatar, name, muted/camera icons, this speaker's translated subtitle, speaker ring. */
@Composable
private fun Tile(tile: GroupTile?, modifier: Modifier) {
    val isMe = tile == null
    val name = tile?.name ?: (AppState.profile?.name ?: "") + " (" + t("You") + ")"
    val speaking = tile != null && GroupCallManager.activeSpeaker == tile.userId
    Box(
        modifier
            .padding(4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1B2333))
            .border(if (speaking) 3.dp else 1.dp, if (speaking) Color(0xFFFFD43B) else Color.White.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
            .semantics { contentDescription = name + if (speaking) ", speaking" else "" }
    ) {
        val showVideo = if (isMe) GroupCallManager.cameraOn && !GroupCallManager.audioOnly
        else tile!!.videoOn && tile.connected && !tile.reconnecting && GroupCallManager.remoteVideo(tile.userId) != null
        if (showVideo) {
            if (isMe) LocalVideo(Modifier.fillMaxSize()) else RemoteVideo(tile!!.userId, Modifier.fillMaxSize())
        } else {
            // With a subtitle the picture moves up, so the words don't cover it on a small phone.
            Column(if (tile?.subtitle != null) Modifier.align(Alignment.TopCenter).padding(top = 14.dp) else Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                PersonAvatar(tile?.name ?: AppState.profile?.name ?: "?", tile?.photo ?: AppState.profile?.photoUrl, 64.dp)
                if (tile != null && (!tile.connected || tile.reconnecting)) {
                    Text(t(if (tile.reconnecting) "Connecting..." else "Calling..."), color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                }
            }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(8.dp)) {
            tile?.subtitle?.let {
                Text(
                    "${tile.name}: $it", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 3,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 4.dp)
                )
                Spacer(Modifier.height(4.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val mutedIcon = if (isMe) GroupCallManager.muted else tile!!.muted
                if (mutedIcon) Icon(Icons.Filled.MicOff, t("Muted"), tint = Color.White, modifier = Modifier.size(14.dp))
                Text(name, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Group call screen: 1 = full, 2 = split, 3–4 = 2×2 (my own camera is one of the tiles). */
@Composable
fun GroupCallScreen() {
    val status = GroupCallManager.status
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var needsConsent by remember { mutableStateOf(!AppState.aiConsent && !Demo.on) }
    LightStatusBarIcons()
    BackHandler(enabled = true) {}
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && !GroupCallManager.cameraOn) GroupCallManager.toggleCamera()
    }

    var wantVideo by remember { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        // Only what was missing is asked, so look at what is allowed now, not only at the answers.
        fun allowed(p: String) = granted[p] == true || ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        if (allowed(Manifest.permission.RECORD_AUDIO)) GroupCallManager.accept(wantVideo && allowed(Manifest.permission.CAMERA))
        else { GroupCallManager.decline(); GroupCallManager.problem = NEEDS_MIC }
    }
    fun accept(video: Boolean) {
        wantVideo = video
        val needed = buildList { add(Manifest.permission.RECORD_AUDIO); if (video) add(Manifest.permission.CAMERA) }
            .filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) GroupCallManager.accept(video) else permissions.launch(needed.toTypedArray())
    }

    LaunchedEffect(CallManager.answerRequested, status) {
        if (status == GroupStatus.Incoming && CallManager.answerRequested == "group:${GroupCallManager.callId}") {
            CallManager.answerRequested = null
            accept(GroupCallManager.kind == "video")
        }
    }

    Box(Modifier.fillMaxSize().background(LT.CallGradient).systemBarsPadding()) {
        if (status == GroupStatus.Incoming) {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t("Incoming Call"), color = Color.White.copy(alpha = 0.8f))
                Text(GroupCallManager.hostName, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                val others = GroupCallManager.tiles.values.map { it.name }.filter { it != GroupCallManager.hostName }
                if (others.isNotEmpty()) Text("+ " + others.joinToString(", "), color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center)
                Spacer(Modifier.height(40.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Round(Icons.Filled.CallEnd, LT.Red, t("Decline")) { GroupCallManager.decline() }
                    Round(Icons.Filled.Call, LT.Green, t("Voice Call")) { accept(false) }
                    Round(Icons.Filled.Videocam, LT.Green, t("Video Call")) { accept(true) }
                }
            }
        } else Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t("Group call") + " · ${GroupCallManager.tiles.size + 1}/${GroupCallManager.MAX}",
                    color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
                )
                if (GroupCallManager.videoPausedForBandwidth) Text(t("Video paused to keep audio clear"), color = LT.Orange, fontSize = 12.sp)
            }
            GroupCallManager.message?.let { Text(t(it), color = LT.Orange, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp)) }

            // Grid
            val remote = GroupCallManager.tiles.values.toList()
            val all: List<GroupTile?> = listOf<GroupTile?>(null) + remote   // null = me
            Column(Modifier.weight(1f).fillMaxWidth().padding(4.dp)) {
                when (all.size) {
                    1 -> Tile(null, Modifier.fillMaxSize())
                    2 -> { Tile(all[1], Modifier.weight(1f).fillMaxWidth()); Tile(all[0], Modifier.weight(1f).fillMaxWidth()) }
                    else -> all.chunked(2).forEach { row ->
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            row.forEach { Tile(it, Modifier.weight(1f).fillMaxSize()) }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            if (needsConsent) TranslationConsentPanel(
                maxHeight = LocalConfiguration.current.screenHeightDp - 420,      // the people stay visible
                onNo = { needsConsent = false },
                onYes = { needsConsent = false; GroupTranslation.consentGiven() }
            )

            // Controls
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Small(if (GroupCallManager.muted) Icons.Filled.MicOff else Icons.Filled.Mic, GroupCallManager.muted, t("Mute")) { GroupCallManager.toggleMute() }
                Small(if (GroupCallManager.cameraOn) Icons.Filled.Videocam else Icons.Filled.VideocamOff, GroupCallManager.cameraOn, t("Video")) {
                    if (GroupCallManager.cameraOn || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        GroupCallManager.toggleCamera()
                    } else cameraPermission.launch(Manifest.permission.CAMERA)
                }
                Small(Icons.Filled.Headset, GroupCallManager.audioOnly, t("Audio only")) { GroupCallManager.toggleAudioOnly() }
                Small(Icons.AutoMirrored.Filled.VolumeUp, GroupCallManager.speakerOn, t("Speaker Mode")) { GroupCallManager.setSpeaker(!GroupCallManager.speakerOn) }
                if (remote.size + 1 < GroupCallManager.MAX) Small(Icons.Filled.PersonAdd, false, t("Add person")) { adding = true }
                Round(Icons.Filled.CallEnd, LT.Red, t("Leave call")) { GroupCallManager.leave() }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { GroupTranslation.speakAloud = !GroupTranslation.speakAloud }) {
                    Text(t("Speak translations aloud") + if (GroupTranslation.speakAloud) "  ✓" else "", color = Color.White, fontSize = 12.sp)
                }
            }
        }
    }

    if (adding) {
        GroupPeoplePicker(
            title = t("Add person"),
            max = GroupCallManager.MAX - 1 - GroupCallManager.tiles.size,
            exclude = GroupCallManager.tiles.keys,
            onDone = { people -> adding = false; people.forEach { p -> p.userId?.let { GroupCallManager.addPerson(it) } } },
            onCancel = { adding = false }
        )
    }
}

@Composable
private fun Small(icon: ImageVector, active: Boolean, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(if (LocalConfiguration.current.screenWidthDp < 360) 44.dp else 50.dp).clip(CircleShape).background(if (active) Color.White else Color.White.copy(alpha = 0.2f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = if (active) Color.Black else Color.White) }
}

@Composable
private fun Round(icon: ImageVector, color: Color, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(if (LocalConfiguration.current.screenWidthDp < 360) 56.dp else 64.dp).clip(CircleShape).background(color).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = Color.White, modifier = Modifier.size(30.dp)) }
}
