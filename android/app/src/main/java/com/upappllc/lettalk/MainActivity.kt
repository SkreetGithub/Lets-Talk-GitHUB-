package com.upappllc.lettalk

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.upappllc.lettalk.call.CallManager
import com.upappllc.lettalk.call.CallStatus
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.NotSignedInException
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.ui.L10n
import com.upappllc.lettalk.ui.tour.Tour
import com.upappllc.lettalk.ui.tour.TourOverlay
import com.upappllc.lettalk.ui.tour.tourTarget
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.ready.ReadyService
import com.upappllc.lettalk.ready.PushWakeUp
import android.provider.Settings
import com.upappllc.lettalk.ui.auth.NumberPickerScreen
import com.upappllc.lettalk.ui.auth.SignInScreen
import com.upappllc.lettalk.ui.auth.SignUpScreen
import com.upappllc.lettalk.ui.auth.authMessage
import com.upappllc.lettalk.ui.call.CallScreen
import com.upappllc.lettalk.ui.call.GroupCallScreen
import com.upappllc.lettalk.group.GroupCallManager
import com.upappllc.lettalk.group.GroupFlag
import com.upappllc.lettalk.group.GroupSignaling
import com.upappllc.lettalk.group.GroupStatus
import com.upappllc.lettalk.ui.main.AddContactScreen
import com.upappllc.lettalk.ui.main.ChatDetailScreen
import com.upappllc.lettalk.ui.main.ChatsScreen
import com.upappllc.lettalk.ui.main.ContactsScreen
import com.upappllc.lettalk.ui.main.ContactSyncScreen
import com.upappllc.lettalk.ui.main.NewMessageScreen
import com.upappllc.lettalk.ui.main.RecentsScreen
import com.upappllc.lettalk.ui.main.SettingsScreen
import com.upappllc.lettalk.ui.main.StartCall
import com.upappllc.lettalk.ui.main.TranslatorScreen
import com.upappllc.lettalk.ui.openAppSettings
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.theme.LetTalkTheme
import kotlinx.coroutines.launch

/** Deep links waiting for the UI: the Google sign-in callback. */
object AuthCallback {
    var pending by mutableStateOf<Uri?>(null)
    /** A message notification was tapped: open the chat with this user. */
    var openChat by mutableStateOf<String?>(null)
    /** A missed call notification was tapped: show the Calls tab. */
    var openCalls by mutableStateOf(false)
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        // The whole app in the language chosen in Settings (iPhone: AppLanguage).
        super.attachBaseContext(L10n.wrap(base, AppState.savedLanguage(base)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L10n.use(this)
        enableEdgeToEdge()
        // Only a fresh start: after turning the phone or changing the language Android hands over the old one again
        // (the Google code would be used twice, a chat from a notification would open again).
        if (savedInstanceState == null) handleIntent(intent)
        // Calls ring over the lock screen, everything else stays behind it. Not from the drawn screen (LaunchedEffect): that stands
        // still while Let Talk is in the background, so a locked phone didn't show the call, and after a call that ended with the
        // screen off, the chats could be seen for a moment without unlocking.
        lifecycleScope.launch {
            snapshotFlow { CallManager.status != CallStatus.Idle || GroupCallManager.status != GroupStatus.Idle }.collect { showOverLockScreen(it) }
        }
        setContent {
            LetTalkTheme { LetTalkApp() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        // Demo mode (emulator tests / showing the app without a server): only with this launch extra.
        if (BuildConfig.DEMO_ALLOWED && intent?.getBooleanExtra("lettalk_demo", false) == true) Demo.enable(applicationContext)
        intent?.getStringExtra("open_chat")?.let { AuthCallback.openChat = it }
        if (intent?.getBooleanExtra("open_calls", false) == true) AuthCallback.openCalls = true
        val data = intent?.data
        if (data != null && data.scheme == "lettalk" && data.host == "auth-callback") AuthCallback.pending = data
        intent?.getStringExtra("call_id")?.let { if (intent.getBooleanExtra("answer", false)) CallManager.answerRequested = it }
        intent?.getStringExtra("call_id")?.let { if (!it.startsWith("group:")) CallManager.onIncomingPush(it) }
    }

    override fun onResume() {
        super.onResume()
        CallManager.startWatchingIncoming()
        GroupCallManager.startWatchingIncoming()
    }

    /** Show the call screen over the lock screen while a call rings or runs. */
    private fun showOverLockScreen(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(on)
            setTurnScreenOn(on)
        }
    }
}

internal const val NEEDS_MIC = "Let Talk needs the microphone for calls."

private object Routes {
    const val SPLASH = "splash"
    const val SIGN_IN = "signin"
    const val SIGN_UP = "signup"
    const val NUMBER = "number"
    const val CHANGE_NUMBER = "changeNumber"
    const val MAIN = "main"
    const val CHAT = "chat/{otherId}"
    const val ADD_CONTACT = "addContact"
    const val NEW_MESSAGE = "newMessage"
    const val CONTACT_SYNC = "contactSync"

    fun chat(otherId: String) = "chat/$otherId"
}

/** Nothing for a screen that Android has already taken down: moving on from there closed the app (run 52413081356). */
private fun NavHostController.goTo(route: String) {
    if (currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.DESTROYED) return
    navigate(route) { popUpTo(0) { inclusive = true } }
}

/** Starts an outgoing call after asking for the microphone (and camera for video). */
@Composable
private fun rememberCallStarter(): StartCall {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<List<Any?>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        val p = pending ?: return@rememberLauncherForActivityResult
        pending = null
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (mic) CallManager.startCall(p[0] as String, p[1] as String, p[2] as String?, (p[3] as Boolean) && cam)
        else CallManager.cantStart(NEEDS_MIC)
    }
    return { id, name, photo, video ->
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (video) add(Manifest.permission.CAMERA)
        }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) CallManager.startCall(id, name, photo, video)
        else {
            pending = listOf(id, name, photo, video)
            launcher.launch(needed.toTypedArray())
        }
    }
}

@Composable
fun LetTalkApp() {
    val nav = rememberNavController()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var googleError by remember { mutableStateOf<String?>(null) }
    val startCall = rememberCallStarter()

    /** After any sign-in: number picker for new accounts, else the app. */
    fun routeAfterSignIn() {
        googleError = null
        scope.launch {
            val profile = runCatching { Db.loadProfile() }.getOrNull()
            ReadyService.start(context)
            nav.goTo(if (profile != null && profile.phone.isBlank()) Routes.NUMBER else Routes.MAIN)
        }
    }

    fun openGoogle() {
        googleError = null
        if (!Supa.isConfigured) { googleError = "Server key missing."; return }
        runCatching { CustomTabsIntent.Builder().build().launchUrl(context, Supa.googleSignInUrl()) }
            .onFailure { googleError = t("Please try Sign in with Google again.") }
    }

    LaunchedEffect(AuthCallback.pending) {
        val uri = AuthCallback.pending ?: return@LaunchedEffect
        AuthCallback.pending = null
        // Not in this effect itself: clearing "pending" ends it at the next frame, and with it the sign-in, unless the server
        // answers within a few milliseconds ("The coroutine scope left the composition", run 52208252802).
        scope.launch {
            runCatching { Supa.completeGoogleSignIn(uri) }
                .onSuccess { routeAfterSignIn() }
                .onFailure { googleError = authMessage(it) }
        }
    }

    LaunchedEffect(AuthCallback.openChat) {
        val other = AuthCallback.openChat ?: return@LaunchedEffect
        if (Supa.session == null) return@LaunchedEffect
        AuthCallback.openChat = null
        nav.navigate(Routes.chat(other))
    }

    // Back to the tabs from a chat or a page; the tabs then show Calls (right away, or once the app has started).
    LaunchedEffect(AuthCallback.openCalls) {
        if (AuthCallback.openCalls) nav.popBackStack(Routes.MAIN, inclusive = false)
    }

    // The server ended this sign-in: say so, instead of an app where nothing loads and no call arrives.
    LaunchedEffect(AppState.sessionEnded) {
        if (!AppState.sessionEnded) return@LaunchedEffect
        AppState.sessionEnded = false
        CallManager.stopWatchingIncoming()
        GroupCallManager.stopWatchingIncoming()
        ReadyService.stop(context)
        AppState.signedOut()
        googleError = t("You were signed out. Please sign in again.")
        nav.goTo(Routes.SIGN_IN)
    }

    Box(Modifier.fillMaxSize()) {
        // While the tour runs, TalkBack only sees the tour's tooltip.
        Box(Modifier.fillMaxSize().then(if (Tour.active) Modifier.clearAndSetSemantics { } else Modifier)) {
        NavHost(navController = nav, startDestination = Routes.SPLASH) {
            composable(Routes.SPLASH) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                LaunchedEffect(Unit) {
                    if (Supa.session == null) { nav.goTo(Routes.SIGN_IN); return@LaunchedEffect }
                    try {
                        val p = Db.loadProfile()
                        nav.goTo(if (p.phone.isBlank()) Routes.NUMBER else Routes.MAIN)
                    } catch (e: NotSignedInException) {
                        nav.goTo(Routes.SIGN_IN)
                    } catch (e: CancellationException) {
                        throw e      // Let Talk was opened again meanwhile: this screen is gone, the new one asks for itself
                    } catch (e: Exception) {
                        // Offline or a server hiccup: stay signed in, like iOS.
                        nav.goTo(Routes.MAIN)
                    }
                }
            }
            composable(Routes.SIGN_IN) {
                SignInScreen(
                    onSignedIn = { routeAfterSignIn() },
                    onSignUp = { nav.navigate(Routes.SIGN_UP) },
                    onGoogle = { openGoogle() },
                    googleError = googleError,
                )
            }
            composable(Routes.SIGN_UP) {
                SignUpScreen(
                    onContinue = { nav.goTo(Routes.NUMBER) },
                    onSignIn = { nav.popBackStack() },
                    onGoogle = { openGoogle() },
                    googleError = googleError,
                )
            }
            composable(Routes.NUMBER) {
                NumberPickerScreen(onDone = { nav.goTo(Routes.MAIN) })
            }
            composable(Routes.CHANGE_NUMBER) {
                NumberPickerScreen(onDone = { nav.popBackStack() }, changing = true, onCancel = { nav.popBackStack() })
            }
            composable(Routes.MAIN) {
                MainTabs(nav, startCall)
            }
            composable(Routes.CHAT, arguments = listOf(navArgument("otherId") { type = NavType.StringType })) { entry ->
                val otherId = entry.arguments?.getString("otherId").orEmpty()
                ChatDetailScreen(otherId = otherId, onBack = { nav.popBackStack() }, onCall = startCall)
            }
            composable(Routes.ADD_CONTACT) {
                AddContactScreen(onBack = { nav.popBackStack() }, onPhoneContacts = { nav.navigate(Routes.CONTACT_SYNC) })
            }
            composable(Routes.CONTACT_SYNC) {
                ContactSyncScreen(onBack = { nav.popBackStack() })
            }
            composable(Routes.NEW_MESSAGE) {
                NewMessageScreen(
                    onBack = { nav.popBackStack() },
                    onOpenChat = { id -> nav.popBackStack(); nav.navigate(Routes.chat(id)) }
                )
            }
        }

        }
        TourOverlay(Supa.userId)
        if (CallManager.call != null && CallManager.status != CallStatus.Idle) CallScreen()
        if (GroupCallManager.status != GroupStatus.Idle) GroupCallScreen()

        val callError = CallManager.errorMessage ?: GroupCallManager.problem
        if (callError != null && !CallManager.isBusy && (GroupCallManager.status == GroupStatus.Idle)) {
            val close = { CallManager.errorMessage = null; GroupCallManager.problem = null }
            AlertDialog(
                onDismissRequest = close,
                title = { Text(t(if (CallManager.errorMessage != null && CallManager.wasLost) "Call Failed" else "Can't Start Call")) },
                text = { Text(t(callError)) },
                confirmButton = { TextButton(onClick = close) { Text(t("OK")) } },
                dismissButton = if (callError != NEEDS_MIC) null else {
                    { TextButton(onClick = { close(); openAppSettings(context) }) { Text(t("Open Settings")) } }
                }
            )
        }
    }
}

private data class Tab(val label: String, val icon: ImageVector)

@Composable
private fun MainTabs(nav: NavHostController, startCall: StartCall) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        Tab(t("Chats"), Icons.AutoMirrored.Filled.Chat),
        Tab(t("Calls"), Icons.Filled.Call),
        Tab(t("Contacts"), Icons.Filled.People),
        Tab(t("Translator"), Icons.Filled.Translate),
        Tab(t("More"), Icons.Filled.MoreHoriz),
    )
    LaunchedEffect(AuthCallback.openCalls) {
        if (AuthCallback.openCalls) { AuthCallback.openCalls = false; selected = 1 }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    var askBattery by remember { mutableStateOf(false) }

    // A group call needs the microphone; without the camera it starts as a voice call.
    var groupPeople by remember { mutableStateOf<List<String>>(emptyList()) }
    fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    fun goGroup(people: List<String>) {
        if (has(Manifest.permission.RECORD_AUDIO)) GroupCallManager.startNew(people, video = has(Manifest.permission.CAMERA))
        else GroupCallManager.problem = NEEDS_MIC
    }
    val groupPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { goGroup(groupPeople) }
    fun startGroup(people: List<String>) {
        val missing = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA).filter { !has(it) }
        if (missing.isEmpty()) goGroup(people) else { groupPeople = people; groupPermissions.launch(missing.toTypedArray()) }
    }
    LaunchedEffect(Unit) {
        ReadyService.start(context)
        PushWakeUp.register()
        GroupCallManager.startWatchingIncoming()
        // First-run product tour, once per user on this phone, never over a call.
        Supa.userId?.let { me ->
            delay(600)
            if (!Tour.seen(context, me) && !CallManager.isBusy && !GroupCallManager.isBusy) { selected = 0; Tour.start() }
        }
        GroupSignaling.registerDevice(context)
        if (!Demo.on && AppState.alwaysReady && !AppState.batteryAsked && !ReadyService.isIgnoringBatteryOptimizations(context)) askBattery = true
        CallManager.startWatchingIncoming()
        Db.refreshBlocks()
        Db.syncLanguage(AppState.language)
        Db.setOnline(true)
        // A chat opened while the server was still answering: this screen is gone, and asking from it closed the app (run 52230444657).
        // The requests above swallow that they were cancelled, so check here. Coming back to the tabs asks then.
        ensureActive()
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (askBattery) {
        AlertDialog(
            onDismissRequest = { askBattery = false; AppState.markBatteryAsked() },
            title = { Text(t("Always ready for calls")) },
            text = { Text(t("So your phone rings even when Let Talk is closed, allow Let Talk to run in the background (Android will ask to stop optimising its battery use). You can turn this off in Settings.")) },
            confirmButton = {
                TextButton(onClick = {
                    askBattery = false
                    AppState.markBatteryAsked()
                    runCatching {
                        @Suppress("BatteryLife")
                        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName))
                        context.startActivity(i)
                    }
                }) { Text(t("Continue")) }
            },
            dismissButton = { TextButton(onClick = { askBattery = false; AppState.markBatteryAsked() }) { Text(t("Cancel")) } }
        )
    }
    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, tab ->
                    NavigationBarItem(
                        modifier = when (i) {
                            0 -> Modifier.tourTarget("chats")
                            1 -> Modifier.tourTarget("call")
                            2 -> Modifier.tourTarget("contacts")
                            4 -> Modifier.tourTarget("settings")
                            else -> Modifier
                        },
                        selected = selected == i,
                        onClick = { selected = i },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = {
                            // Small phones: smaller letters instead of cut-off words.
                            val narrow = LocalConfiguration.current.screenWidthDp < 360
                            Text(tab.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible,
                                fontSize = if (narrow) 10.sp else 12.sp, letterSpacing = if (narrow) 0.sp else 0.3.sp)
                        }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .consumeWindowInsets(padding)   // pages inside a tab don't add the status bar a second time
        ) {
            when (selected) {
                0 -> ChatsScreen(
                    onOpenChat = { nav.navigate(Routes.chat(it)) },
                    onNewChat = { nav.navigate(Routes.NEW_MESSAGE) },
                    onSettings = { selected = 4 }
                )
                1 -> RecentsScreen(onCall = startCall, onMessage = { nav.navigate(Routes.chat(it)) })
                2 -> ContactsScreen(
                    onGroupCall = if (GroupFlag.enabled) { people -> startGroup(people) } else null,
                    onAdd = { nav.navigate(Routes.ADD_CONTACT) },
                    onMessage = { nav.navigate(Routes.chat(it)) },
                    onCall = startCall
                )
                3 -> TranslatorScreen()
                else -> SettingsScreen(
                    onSignedOut = {
                        CallManager.stopWatchingIncoming()
                        GroupCallManager.stopWatchingIncoming()
                        ReadyService.stop(context)
                        nav.goTo(Routes.SIGN_IN)
                    },
                    onChangeNumber = { nav.navigate(Routes.CHANGE_NUMBER) },
                    onShowTour = { selected = 0; Tour.start() }
                )
            }
        }
    }
}
