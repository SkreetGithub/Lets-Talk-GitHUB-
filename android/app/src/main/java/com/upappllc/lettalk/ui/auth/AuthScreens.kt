package com.upappllc.lettalk.ui.auth

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.upappllc.lettalk.data.ApiException
import com.upappllc.lettalk.data.AreaCodes
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Supa
import com.upappllc.lettalk.ui.openSafely
import com.upappllc.lettalk.ui.t
import com.upappllc.lettalk.ui.components.PillField
import com.upappllc.lettalk.ui.components.WhiteButton
import com.upappllc.lettalk.ui.theme.LT
import com.upappllc.lettalk.ui.theme.LightStatusBarIcons
import kotlinx.coroutines.launch

@Composable
private fun AuthBackground(content: @Composable () -> Unit) {
    LightStatusBarIcons()
    Box(
        Modifier
            .fillMaxSize()
            .background(LT.AuthGradient)
    ) { content() }
}

@Composable
private fun GlobeLogo() {
    Box(
        Modifier
            .size(84.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Filled.Public, contentDescription = null, tint = Color.White, modifier = Modifier.size(56.dp))
    }
}

@Composable
fun ErrorBanner(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFFE53950))
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(text, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}

/** Sign in: email + password, Sign in with Google, link to Sign Up. */
@Composable
fun SignInScreen(onSignedIn: () -> Unit, onSignUp: () -> Unit, onGoogle: () -> Unit, googleError: String? = null) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var resetOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AuthBackground {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp)
        ) {
            Spacer(Modifier.height(24.dp))
            GlobeLogo()
            Text(t("Let Talk"), color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Text(t("Welcome back!"), color = Color.White.copy(alpha = 0.9f), fontSize = 17.sp)
            Spacer(Modifier.height(12.dp))
            if (!Supa.isConfigured) ErrorBanner("Server key missing: this build has no Supabase anon key (see android/STATUS.md).")
            PillField(email, { email = it }, t("Email Address"), Icons.Filled.Email, keyboardType = KeyboardType.Email)
            PillField(password, { password = it }, t("Password"), Icons.Filled.Lock, isPassword = true)
            (error ?: googleError)?.let { ErrorBanner(it) }
            if (busy) CircularProgressIndicator(color = Color.White)
            WhiteButton(t("Sign In")) {
                if (email.isBlank() || password.isBlank()) { error = t("Please fill in all required fields."); return@WhiteButton }
                if (busy) return@WhiteButton
                busy = true; error = null
                scope.launch {
                    try {
                        Supa.signIn(email, password)
                        Db.loadProfile()
                        onSignedIn()
                    } catch (e: Exception) {
                        error = authMessage(e)
                    } finally { busy = false }
                }
            }
            WhiteButton(t("Sign in with Google"), textColor = Color.Black, onClick = onGoogle)
            TextButton(onClick = { resetOpen = true }) { Text(t("Forgot password?"), color = Color.White) }
            TextButton(onClick = onSignUp) { Text(t("Don't have an account? Sign Up"), color = Color.White, fontSize = 16.sp) }
            Spacer(Modifier.height(8.dp))
            LegalFooter()
        }
    }
    if (resetOpen) ResetPasswordDialog(initialEmail = email, onDismiss = { resetOpen = false })
}

@Composable
private fun LegalFooter() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(t("By continuing you agree to our"), color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, textAlign = TextAlign.Center)
        Row {
            TextButton(onClick = { openSafely(context) { uri.openUri(PRIVACY_URL) } }) { Text(t("Privacy Policy"), color = Color.White, fontSize = 12.sp) }
            TextButton(onClick = { openSafely(context) { uri.openUri(TERMS_URL) } }) { Text(t("Terms of Service"), color = Color.White, fontSize = 12.sp) }
        }
    }
}

const val PRIVACY_URL = "https://lettalkapp.com/privacy"
const val TERMS_URL = "https://lettalkapp.com/terms"
const val SUPPORT_URL = "https://lettalkapp.com/support"

/** Turns Supabase auth errors into plain words. */
fun authMessage(e: Throwable): String {
    val body = (e as? ApiException)?.body.orEmpty()
    return when {
        e is ApiException && body.contains("invalid_credentials", true) -> t("Wrong email or password.")
        e is ApiException && body.contains("Invalid login credentials", true) -> t("Wrong email or password.")
        e is ApiException && body.contains("email_not_confirmed", true) -> t("Please confirm your email first (check your inbox), then sign in.")
        e is ApiException && (body.contains("user_already_exists", true) || body.contains("already registered", true)) ->
            t("An account with this email already exists. Sign in instead.")
        e is ApiException && body.contains("weak_password", true) -> t("Please choose a stronger password (at least 6 characters).")
        e is ApiException && (e.status == 429 || body.contains("rate_limit", true)) -> t("Too many attempts. Please wait a minute and try again.")
        e is ApiException && e.status in 500..599 -> t("Please check your connection and try again.")
        e is java.io.IOException -> t("Please check your connection and try again.")
        e is ApiException -> t("Something Went Wrong")      // never the server's raw answer
        else -> e.message ?: t("An error occurred")
    }
}

@Composable
fun ResetPasswordDialog(initialEmail: String, onDismiss: () -> Unit) {
    var email by rememberSaveable { mutableStateOf(initialEmail) }
    var sent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Reset Password")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (sent) t("Check your email for the reset link.") else t("We'll send a password reset link to your email address."))
                if (!sent) OutlinedTextField(email, { email = it }, label = { Text(t("Email")) }, singleLine = true)
                error?.let { Text(it, color = Color(0xFFE53950)) }
            }
        },
        confirmButton = {
            if (sent) TextButton(onClick = onDismiss) { Text(t("OK")) }
            else TextButton(enabled = !busy && email.contains("@"), onClick = {
                busy = true; error = null
                scope.launch {
                    runCatching { Supa.resetPassword(email) }
                        .onSuccess { sent = true; error = null }
                        .onFailure { error = authMessage(it) }
                    busy = false
                }
            }) { Text(t("Send Reset Email")) }
        },
        dismissButton = { if (!sent) TextButton(onClick = onDismiss) { Text(t("Cancel")) } }
    )
}

/**
 * Sign up, step 1: name, translated voice, email, password. Creates the account, then step 2
 * (the number picker). If the project requires email confirmation, says so and goes back to Sign In.
 */
@Composable
fun SignUpScreen(onContinue: () -> Unit, onSignIn: () -> Unit, onGoogle: () -> Unit, googleError: String? = null) {
    var name by rememberSaveable { mutableStateOf("") }
    var voice by remember { mutableStateOf<String?>(null) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmEmail by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AuthBackground {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            StepHeader(step = 1, title = "Your details")
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                Text(
                    t("Create your account"), color = Color.White, fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.CenterHorizontally)
                )
                PillField(name, { name = it }, t("Full Name"), Icons.Filled.Person)
                Text(t("Your translated voice"), color = Color.White, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    VoiceChoice(t("Male"), voice == "male", Modifier.weight(1f)) { voice = "male" }
                    VoiceChoice(t("Female"), voice == "female", Modifier.weight(1f)) { voice = "female" }
                }
                Text(
                    t("People you call hear your translated speech in this voice. You can change it anytime in Settings."),
                    color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp
                )
                PillField(email, { email = it }, t("Email Address"), Icons.Filled.Email, keyboardType = KeyboardType.Email)
                PillField(password, { password = it }, t("Password"), Icons.Filled.Lock, isPassword = true)
                PillField(confirm, { confirm = it }, t("Confirm Password"), Icons.Filled.Lock, isPassword = true)
                (error ?: googleError)?.let { ErrorBanner(it) }
                if (confirmEmail) {
                    ErrorBanner(t("Check your email and tap the link to confirm your account, then sign in."))
                }
                if (busy) CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally))
                LegalFooter()      // before both buttons: Google Play wants the terms accepted before anyone can send something
                WhiteButton(t("Create Account")) {
                    error = when {
                        name.isBlank() || email.isBlank() || password.isBlank() -> t("Please fill in all required fields.")
                        voice == null -> t("Choose a voice for your translated speech.")
                        password != confirm -> t("Passwords don't match.")
                        password.length < 6 -> t("Please choose a stronger password (at least 6 characters).")
                        else -> null
                    }
                    if (error != null || busy) return@WhiteButton
                    busy = true
                    scope.launch {
                        try {
                            if (Db.signUp(name.trim(), voice!!, email, password)) onContinue() else confirmEmail = true
                        } catch (e: Exception) {
                            error = authMessage(e)
                        } finally { busy = false }
                    }
                }
                WhiteButton(t("Sign up with Google"), textColor = Color.Black, onClick = onGoogle)
                TextButton(onClick = onSignIn, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text(t("Already have an account? Sign In"), color = Color.White, fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun StepHeader(step: Int, title: String) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
        LinearProgressIndicator(
            progress = { step / 2f },
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.3f),
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
        )
        Spacer(Modifier.height(8.dp))
        Text("$step / 2 · ${t(title)}", color = Color.White.copy(alpha = 0.9f), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun VoiceChoice(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp)
    ) {
        Box(
            Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (selected) Color(0xFFC2185B) else Color.Transparent)
                .border(2.dp, if (selected) Color(0xFFC2185B) else Color.White, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selected) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(label, color = if (selected) Color(0xFFC2185B) else Color.White, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Sign up, step 2 (or Settings › Change Number): pick a state, an area code, then one of 5 free
 * numbers (checked with `numbers_available`), and hold to lock it in. Saved as "(AAA) EEE-LLLL",
 * the same format as the iPhone. The database keeps numbers unique and allows one change a year.
 */
@Composable
fun NumberPickerScreen(onDone: () -> Unit, changing: Boolean = false, onCancel: (() -> Unit)? = null) {
    var state by remember { mutableStateOf<String?>(null) }
    var areaCode by remember { mutableStateOf<String?>(null) }
    var options by remember { mutableStateOf<List<String>>(emptyList()) }
    var number by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(areaCode, refresh) {
        val code = areaCode ?: return@LaunchedEffect
        val random = generateSequence {
            val exchange = (2..9).random().toString() + "%02d".format((0..99).random())
            val line = "%04d".format((0..9999).random())
            "($code) $exchange-$line"
        }.distinct().take(8).toList()
        options = random.take(5).sorted()
        val free = Db.numbersAvailable(random)
        if (free != null && areaCode == code) {
            options = random.filter { it in free }.take(5).sorted()
            if (number != null && number !in options) number = null
        }
    }

    AuthBackground {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            if (changing) {
                Row(Modifier.padding(horizontal = 8.dp)) {
                    TextButton(onClick = { onCancel?.invoke() }) { Text(t("Cancel"), color = Color.White) }
                }
            } else {
                StepHeader(step = 2, title = "Your number")
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Icon(
                    Icons.Filled.Phone, null, tint = Color.White,
                    modifier = Modifier.size(56.dp).align(Alignment.CenterHorizontally)
                )
                Text(
                    t(if (changing) "Change Your Number" else "Get Your Let Talk Number"), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                )
                Text(
                    t(if (changing) "You can change your number once a year." else "People call and message you on this number in Let Talk."),
                    color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                )
                error?.let { ErrorBanner(it) }

                Text(t("Select State"), color = Color.White, fontWeight = FontWeight.SemiBold)
                ChipGrid(AreaCodes.byState.keys.toList(), state) { state = it; areaCode = null; number = null; options = emptyList() }

                state?.let { s ->
                    Text(t("Select Area Code"), color = Color.White, fontWeight = FontWeight.SemiBold)
                    ChipGrid(AreaCodes.byState[s].orEmpty(), areaCode) { areaCode = it; number = null }
                }

                if (areaCode != null) {
                    Text(t("Select 1 Number from 5 Options:"), color = Color.White, fontWeight = FontWeight.SemiBold)
                    options.forEach { n ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (n == number) Color.White else Color.White.copy(alpha = 0.12f))
                                .clickable { number = n }
                                .padding(16.dp)
                        ) {
                            Text(
                                n, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                                color = if (n == number) Color(0xFFC2185B) else Color.White,
                                modifier = Modifier.weight(1f)
                            )
                            if (n == number) Icon(Icons.Filled.Check, null, tint = Color(0xFFC2185B))
                        }
                    }
                    TextButton(onClick = { number = null; refresh++ }) { Text(t("Generate Numbers"), color = Color.White) }
                }
            }
            val picked = number
            if (picked != null) {
                Box(Modifier.padding(24.dp)) {
                    HoldToLock(key = picked, onLocked = { reset ->
                        error = null
                        scope.launch {
                            try {
                                Db.setNumber(picked)
                                onDone()
                            } catch (e: Exception) {
                                error = Db.numberError(e)
                                reset()
                                if (Db.isNumberTaken(e)) { number = null; refresh++ }
                            }
                        }
                    })
                }
            }
        }
    }
}

@Composable
private fun ChipGrid(items: List<String>, selected: String?, onSelect: (String) -> Unit) {
    items.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            row.forEach { item ->
                val on = item == selected
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (on) LT.Blue else Color.White.copy(alpha = 0.12f))
                        .clickable { onSelect(item) }
                        .padding(vertical = 12.dp)
                ) {
                    // Small phones: smaller letters, so "Washington" isn't broken in two.
                    val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 360
                    Text(item, color = Color.White, fontSize = if (narrow) 13.sp else 16.sp, textAlign = TextAlign.Center,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                }
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Press and hold for 1.5 seconds to lock in the number (same as the iPhone app). */
@Composable
private fun HoldToLock(key: String, onLocked: (reset: () -> Unit) -> Unit) {
    val progress = remember(key) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var locked by remember(key) { mutableStateOf(false) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .clip(RoundedCornerShape(30.dp))
            .background(Color.White.copy(alpha = 0.2f))
            .pointerInput(key) {
                detectTapGestures(onPress = {
                    if (locked) return@detectTapGestures
                    val job = scope.launch {
                        progress.animateTo(1f, tween(1500, easing = LinearEasing))
                        locked = true
                        onLocked {
                            locked = false
                            scope.launch { progress.snapTo(0f) }
                        }
                    }
                    tryAwaitRelease()
                    if (!locked) {
                        job.cancel()
                        scope.launch { progress.animateTo(0f, tween(250)) }
                    }
                })
            }
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .fillMaxWidth(progress.value)
                .background(LT.Green)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t(if (locked) "Locked In" else "Hold to Lock In"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(Modifier.width(8.dp))
            Icon(if (locked) Icons.Filled.Lock else Icons.Filled.LockOpen, null, tint = Color.White)
        }
    }
}

/** Unused helper kept for parity with the iPhone's secondary button style. */
@Composable
fun OutlineWhiteButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color.White),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color.White, RoundedCornerShape(28.dp))
    ) { Text(text) }
}
