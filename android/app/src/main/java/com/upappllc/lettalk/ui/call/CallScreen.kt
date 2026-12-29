package com.upappllc.lettalk.ui.call

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import com.upappllc.lettalk.NEEDS_MIC
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallStatus
import com.upappllc.lettalk.call.LiveTranslation
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Languages
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupFlag
import com.upappllc.lettalk.ui.components.PersonAvatar
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.theme.CallBackground
import com.upappllc.lettalk.ui.theme.LT
import com.upappllc.lettalk.ui.theme.LightStatusBarIcons
import kotlinx.coroutines.delay
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/** Renders the local or remote WebRTC video track. */
@Composable
private fun VideoView(local: Boolean, modifier: Modifier) {
    var view by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    val version = CallManager.tracksVersion
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(CallManager.eglBase.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setEnableHardwareScaler(true)
                if (local) setZOrderMediaOverlay(true)
                view = this
            }
        },
        // Only the front camera is like a mirror: through the back one, signs would be unreadable.
        update = { it.setMirror(local && CallManager.frontCamera && AppState.mirrorFrontCamera) },
        onRelease = { it.release() },
        modifier = modifier
    )
    DisposableEffect(view, version) {
        val v = view
        if (v != null) { if (local) CallManager.addLocalSink(v) else CallManager.addRemoteSink(v) }
        onDispose {
            if (v != null) { if (local) CallManager.removeLocalSink(v) else CallManager.removeRemoteSink(v) }
        }
    }
}

/**
 * The call screen over everything (incoming, ringing, connected), port of the iPhone call screen:
 * the other person's video full-screen when their camera is on, my camera box only once connected,
 * translated subtitles at the bottom, and the translation chip (my language, speak aloud, on/off).
 */
@Composable
fun CallScreen() {
    val call = CallManager.call ?: return
    val status = CallManager.status
    val context = LocalContext.current
    var elapsed by remember { mutableLongStateOf(0L) }
    var chipMenu by remember { mutableStateOf(false) }
    var needsConsent by remember { mutableStateOf(!AppState.aiConsent) }
    var addingPerson by remember { mutableStateOf(false) }

    LightStatusBarIcons()
    BackHandler(enabled = true) { /* stay on the call screen; End closes it */ }

    LaunchedEffect(CallManager.connectedAt) {
        val start = CallManager.connectedAt ?: return@LaunchedEffect
        while (true) {
            elapsed = (System.currentTimeMillis() - start) / 1000
            delay(1000)
        }
    }

    val answerPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) CallManager.answer() else {
            CallManager.decline()
            CallManager.cantStart(NEEDS_MIC)      // say why, with the way to the phone's Settings
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) CallManager.setVideo(true)
    }
    fun answer() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (call.isVideo) add(Manifest.permission.CAMERA)
        }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) CallManager.answer() else answerPermissions.launch(needed.toTypedArray())
    }

    LaunchedEffect(CallManager.answerRequested, status) {
        if (status == CallStatus.Incoming && CallManager.answerRequested == call.id) { CallManager.answerRequested = null; answer() }
    }

    val connected = status == CallStatus.Connected || status == CallStatus.Disconnected
    val ringing = status == CallStatus.Incoming || status == CallStatus.Initiating || status == CallStatus.Answering || status == CallStatus.Connecting
    val asking = connected && needsConsent
    val showRemoteVideo = connected && CallManager.remoteVideoOn && CallManager.remoteVideo != null

    Box(
        Modifier
            .fillMaxSize()
            .background(CallBackground.current.brush)
    ) {
        if (showRemoteVideo) VideoView(local = false, modifier = Modifier.fillMaxSize())

        Box(Modifier.fillMaxSize().systemBarsPadding()) {
            // Top: name, call type / timer, connection + translation chips
            Row(Modifier.fillMaxWidth().padding(20.dp)) {
                // The consent box needs the middle of a small phone: the picture goes up here meanwhile.
                if (asking && !showRemoteVideo) Box(Modifier.padding(end = 12.dp)) { PersonAvatar(call.otherName, call.otherPhoto, 48.dp) }
                Column(Modifier.weight(1f)) {
                    Text(call.otherName, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    Text(t(if (CallManager.videoOn || call.isVideo) "Video Call" else "Voice Call"), color = Color.White.copy(alpha = 0.8f))
                    if (connected) {
                        Text("%d:%02d".format(elapsed / 60, elapsed % 60), color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    // While it rings nothing is connecting yet; the middle of the screen says what is going on.
                    if (status != CallStatus.Incoming && status != CallStatus.Initiating) Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (status == CallStatus.Connected) LT.Green else Color.Gray))
                        Text(
                            " " + t(
                                when (status) {
                                    CallStatus.Connected -> "Connected"
                                    CallStatus.Disconnected -> "Disconnected"
                                    CallStatus.Failed -> "Call Failed"
                                    CallStatus.Ending, CallStatus.Ended -> "Ending Call..."
                                    else -> "Connecting"
                                }
                            ),
                            color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp
                        )
                    }
                    if (connected) {
                        Spacer(Modifier.height(6.dp))
                        Box {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.18f))
                                    .clickable { chipMenu = true }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Chat, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Column(Modifier.padding(start = 6.dp)) {
                                    Text(t(if (LiveTranslation.isActive) "Translating" else "Translate"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    LiveTranslation.detectedLanguageName?.let { name ->
                                        Text(t("Hearing: %@", name), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
                                    }
                                }
                            }
                            DropdownMenu(expanded = chipMenu, onDismissRequest = { chipMenu = false }) {
                                Text(t("I speak"), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                                Languages.all.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text(lang.native + if (lang.code == LiveTranslation.myLanguage.code) "  ✓" else "") },
                                        onClick = { chipMenu = false; LiveTranslation.changeMyLanguage(lang) }
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(t("Speak translations aloud") + if (LiveTranslation.speakAloud) "  ✓" else "") },
                                    onClick = { LiveTranslation.speakAloud = !LiveTranslation.speakAloud }
                                )
                                DropdownMenuItem(
                                    text = { Text(t(if (LiveTranslation.isActive) "Turn translation off" else "Turn translation on")) },
                                    onClick = {
                                        chipMenu = false
                                        if (!LiveTranslation.isActive && !AppState.aiConsent) needsConsent = true else LiveTranslation.toggle()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // My camera preview: only once connected on a video call
            if (CallManager.videoOn && connected) {
                VideoView(
                    local = true,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 150.dp, end = 20.dp)
                        .size(width = 110.dp, height = 150.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.5.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                )
            }

            // Middle: avatar with pulsing rings while ringing
            if (!showRemoteVideo && !asking) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.align(Alignment.Center)) {
                    val pulse = rememberInfiniteTransition(label = "pulse")
                    val s by pulse.animateFloat(1f, 1.25f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "s")
                    Box(contentAlignment = Alignment.Center) {
                        if (ringing) {
                            Box(
                                Modifier.size(150.dp).scale(s).clip(CircleShape)
                                    .border(2.dp, Color(0xFFE0B040).copy(alpha = 0.6f), CircleShape)
                            )
                        }
                        PersonAvatar(call.otherName, call.otherPhoto, 120.dp)
                    }
                    Spacer(Modifier.height(20.dp))
                    if (ringing || status == CallStatus.Failed) {
                        Text(
                            t(
                                when (status) {
                                    CallStatus.Incoming -> "Incoming Call"
                                    CallStatus.Answering -> "Answering..."
                                    CallStatus.Connecting -> "Connecting..."
                                    CallStatus.Failed -> "Call Failed"
                                    else -> "Calling..."
                                }
                            ),
                            color = Color.White,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.Black.copy(alpha = 0.35f))
                                .padding(horizontal = 20.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            // Bottom: translated subtitle bubble + controls
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 28.dp)
            ) {
                if (asking) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .padding(horizontal = 20.dp)
                            // Never over the name and the Translate button; long translations scroll.
                            .heightIn(max = (LocalConfiguration.current.screenHeightDp - 320).coerceAtLeast(150).dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(start = 14.dp, end = 14.dp, top = 12.dp)
                    ) {
                        Text(t("Before we translate"), color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text(
                            t("Your phone's speech service turns what you say into text. On many phones this is Google's, and it can use the internet. To translate, Let Talk sends the text (not audio) to secure third-party cloud translation services. We do not sell this data, and we do not use it for advertising."),
                            color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                        )
                        Row {
                            TextButton(onClick = { needsConsent = false }) { Text(t("Not Now"), color = Color.White) }
                            TextButton(onClick = {
                                AppState.changeAiConsent(true)
                                needsConsent = false
                                LiveTranslation.start()
                            }) { Text(t("I Agree"), color = Color.White, fontWeight = FontWeight.Bold) }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                LiveTranslation.errorMessage?.takeIf { !needsConsent && it != "Before we translate" }?.let {
                    Text(t(it), color = LT.Orange, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
                }
                if (LiveTranslation.subtitle.isNotEmpty()) {
                    Text(
                        LiveTranslation.subtitle, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(22.dp))
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (LiveTranslation.working > 0) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                    CircularProgressIndicator(Modifier.size(12.dp), color = Color.White, strokeWidth = 2.dp)
                    Text(" " + t("Translating..."), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                }
                if (LiveTranslation.mySpeech.isNotEmpty()) {
                    Text(t("You: %@", LiveTranslation.mySpeech), color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, maxLines = 2,
                        modifier = Modifier.padding(horizontal = 24.dp))
                    Spacer(Modifier.height(10.dp))
                }
                if (status != CallStatus.Incoming) {
                    Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                        RoundControl(if (CallManager.muted) Icons.Filled.MicOff else Icons.Filled.Mic, CallManager.muted, t("Mute")) { CallManager.toggleMute() }
                        RoundControl(if (CallManager.videoOn) Icons.Filled.Videocam else Icons.Filled.VideocamOff, CallManager.videoOn, t("Video")) {
                            if (CallManager.videoOn ||
                                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                            ) CallManager.toggleVideo()
                            else cameraPermission.launch(Manifest.permission.CAMERA)
                        }
                        RoundControl(Icons.AutoMirrored.Filled.VolumeUp, CallManager.speakerOn, t("Speaker Mode")) { CallManager.toggleSpeaker() }
                        if (CallManager.videoOn) RoundControl(Icons.Filled.Cameraswitch, false, t("Flip")) { CallManager.switchCamera() }
                        if (GroupFlag.enabled && connected) RoundControl(Icons.Filled.PersonAdd, false, t("Add person")) { addingPerson = true }
                    }
                    Spacer(Modifier.height(26.dp))
                }
                Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                    if (status == CallStatus.Incoming) {
                        BigButton(Icons.Filled.CallEnd, LT.Red, t("Decline")) { CallManager.decline() }
                        Spacer(Modifier.width(70.dp))
                        BigButton(Icons.Filled.Call, LT.Green, t("Answer")) { answer() }
                    } else {
                        BigButton(Icons.Filled.CallEnd, LT.Red, t("End call")) { CallManager.hangUp() }
                    }
                }
            }
        }
    }
    if (addingPerson) {
        GroupPeoplePicker(t("Add person"), 1, setOf(call.otherId), { people ->
            addingPerson = false
            people.firstOrNull()?.let { p -> p.userId?.let { GroupCallManager.upgradeFromOneToOne(it, p.name) } }
        }, { addingPerson = false })
    }
}

@Composable
private fun RoundControl(icon: ImageVector, active: Boolean, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(60.dp)
            .clip(CircleShape)
            .background(if (active) Color.White else Color.White.copy(alpha = 0.2f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = if (active) Color.Black else Color.White) }
}

@Composable
private fun BigButton(icon: ImageVector, color: Color, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(78.dp)
            .clip(CircleShape)
            .background(color)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = Color.White, modifier = Modifier.size(34.dp)) }
}
