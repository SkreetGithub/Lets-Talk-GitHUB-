package com.upappllc.lettalk.ui.tour

import android.content.Context
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.upappllc.lettalk.R
import com.upappllc.lettalk.group.GroupFlag
import com.upappllc.lettalk.ui.L10n

/**
 * First-run product tour with coach marks (docs/ONBOARDING_TOUR_SPEC.md — same steps, order and
 * wording as desktop and iPhone). The screen dims, one real control is spotlighted, and a tooltip
 * explains it with Skip / Back / Next. Shown once per user on this phone, replayable from
 * Settings › Help › "Show me around".
 */
object Tour {
    /** Spec step ids, in order. `group` only when group calls are on. */
    private val baseSteps = listOf("chats", "call", "subtitles", "contacts", "invite", "settings")
    /** Where each step falls back to when its own control isn't on screen. */
    private val fallback = mapOf("invite" to "contacts", "group" to "contacts")

    val steps: List<String> get() = if (GroupFlag.enabled) baseSteps + "group" else baseSteps

    var index by mutableIntStateOf(-1)
        private set
    val active: Boolean get() = index >= 0
    val current: String? get() = steps.getOrNull(index)

    /** Bounds of the controls the tour can spotlight, in root coordinates. */
    val targets = mutableStateMapOf<String, Rect>()

    private fun key(userId: String) = "lettalk.tourSeen.v1.$userId"
    private fun prefs(context: Context) = context.getSharedPreferences("lettalk_tour", Context.MODE_PRIVATE)

    fun seen(context: Context, userId: String): Boolean = prefs(context).getBoolean(key(userId), false)
    fun resetSeen(context: Context, userId: String) = prefs(context).edit().remove(key(userId)).apply()

    fun start() { index = 0 }
    fun next() { if (index < steps.lastIndex) index++ }
    fun back() { if (index > 0) index-- }

    fun finish(context: Context, userId: String?) {
        index = -1
        if (userId != null) prefs(context).edit().putBoolean(key(userId), true).apply()
    }

    fun targetFor(step: String): Rect? = targets[step] ?: fallback[step]?.let { targets[it] }
}

/** Marks a real control as a tour target (its bounds are forgotten when it leaves the screen). */
fun Modifier.tourTarget(id: String): Modifier = composed {
    DisposableEffect(id) { onDispose { Tour.targets.remove(id) } }
    onGloballyPositioned { Tour.targets[id] = it.boundsInRoot() }
}

private fun s(id: Int, vararg args: Any): String = L10n.string(id, *args)

private fun titleRes(step: String) = when (step) {
    "chats" -> R.string.tour_chats_title
    "call" -> R.string.tour_call_title
    "subtitles" -> R.string.tour_subtitles_title
    "contacts" -> R.string.tour_contacts_title
    "invite" -> R.string.tour_invite_title
    "settings" -> R.string.tour_settings_title
    else -> R.string.tour_group_title
}

private fun bodyRes(step: String) = when (step) {
    "chats" -> R.string.tour_chats_body
    "call" -> R.string.tour_call_body
    "subtitles" -> R.string.tour_subtitles_body
    "contacts" -> R.string.tour_contacts_body
    "invite" -> R.string.tour_invite_body
    "settings" -> R.string.tour_settings_body
    else -> R.string.tour_group_body
}

private fun reducedMotion(context: Context): Boolean =
    runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)

/** Draws the dimmed overlay, the spotlight and the tooltip over the whole app. */
@Composable
fun TourOverlay(userId: String?) {
    val step = Tour.current ?: return
    val context = LocalContext.current
    val density = LocalDensity.current
    val target = if (step == "subtitles") null else Tour.targetFor(step)
    val total = Tour.steps.size
    val n = Tour.index + 1
    val last = Tour.index == Tour.steps.lastIndex
    val calm = remember { reducedMotion(context) }
    val dim by animateFloatAsState(0.62f, if (calm) tween(0) else tween(250), label = "dim")
    var size by remember { androidx.compose.runtime.mutableStateOf(IntSize.Zero) }
    val next = remember { FocusRequester() }

    BackHandler { Tour.finish(context, userId) }
    LaunchedEffect(step) { runCatching { next.requestFocus() } }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            // Taps on the dimmed area (and on the target) do nothing during the tour.
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
        Canvas(Modifier.fillMaxSize().graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
            drawRect(Color.Black.copy(alpha = dim))
            if (target != null) {
                val pad = with(density) { 6.dp.toPx() }
                val r = Rect(target.left - pad, target.top - pad, target.right + pad, target.bottom + pad)
                val radius = CornerRadius(with(density) { 14.dp.toPx() })
                drawRoundRect(Color.Transparent, Offset(r.left, r.top), Size(r.width, r.height), radius, blendMode = BlendMode.Clear)
                drawRoundRect(Color(0xFFFFD43B), Offset(r.left, r.top), Size(r.width, r.height), radius, style = Stroke(with(density) { 3.dp.toPx() }))
            }
        }

        // Tooltip on the side with the most room (centered card when there's no target).
        val below = target != null && target.center.y < size.height / 2f
        val align = when {
            target == null -> Alignment.Center
            below -> Alignment.TopCenter
            else -> Alignment.BottomCenter
        }
        val gap = if (target == null) 0.dp else with(density) {
            (if (below) target.bottom + 16.dp.toPx() else (size.height - target.top) + 16.dp.toPx()).toDp()
        }.coerceAtLeast(0.dp)
        val title = s(titleRes(step))
        val body = s(bodyRes(step))
        val counter = s(R.string.tour_counter, n, total)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp,
            modifier = Modifier
                .align(align)
                .then(if (target == null) Modifier.systemBarsPadding() else Modifier)
                .padding(start = 20.dp, end = 20.dp, top = if (below) gap else 0.dp, bottom = if (!below && target != null) gap else 0.dp)
                .widthIn(max = 420.dp)
                // Announced as a dialog: "Step 2 of 7, Calls, …".
                .semantics {
                    paneTitle = title
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = "$counter, $title, $body"
                }
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(counter, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(6.dp))
                Text(body, fontSize = 15.sp)
                if (step == "subtitles") {
                    Spacer(Modifier.height(12.dp))
                    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFF1F2A44)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("¿Dónde nos vemos?", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                            Text("Where should we meet?", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    repeat(total) { i ->
                        Box(
                            Modifier.size(7.dp).clip(CircleShape)
                                .background(if (i == Tour.index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f))
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { Tour.finish(context, userId) }) { Text(s(R.string.tour_skip)) }
                    Spacer(Modifier.weight(1f))
                    if (Tour.index > 0) TextButton(onClick = { Tour.back() }) { Text(s(R.string.tour_back)) }
                    Button(
                        onClick = { if (last) Tour.finish(context, userId) else Tour.next() },
                        modifier = Modifier.focusRequester(next)
                    ) { Text(s(if (last) R.string.tour_done else R.string.tour_next)) }
                }
            }
        }
    }
}
