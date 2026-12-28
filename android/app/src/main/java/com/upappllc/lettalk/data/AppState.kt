package com.upappllc.lettalk.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * App-wide state: the signed-in profile and the user's settings (kept on this phone, like the
 * iPhone's SettingsManager). Compose screens read these directly and recompose on change.
 */
object AppState {
    private lateinit var prefs: SharedPreferences

    var profile by mutableStateOf<Profile?>(null)

    /** Settings › Language: the app's language AND the language messages/subtitles are translated into. */
    var language by mutableStateOf("en")
        private set
    /** Settings › Auto-translate Messages. */
    var autoTranslate by mutableStateOf(true)
        private set
    /** Settings › Speak Translations in Calls. */
    var speakTranslations by mutableStateOf(true)
        private set
    /** Settings › Translation Provider: null = Standard (Google), "openai" = Advanced. */
    var provider by mutableStateOf<String?>(null)
        private set
    /** The user agreed to send text/speech to the translation providers (asked once, like iOS AIConsent). */
    var aiConsent by mutableStateOf(false)
        private set
    /** Phone speaker on by default for voice calls (Settings › Audio). */
    var speakerMode by mutableStateOf(false)
        private set

    /** Settings › Always ready for calls: the ReadyService keeps a Realtime connection so calls ring when Let Talk is closed. */
    var alwaysReady by mutableStateOf(true)
        private set
    /** We asked once to exempt Let Talk from battery optimisation. */
    var batteryAsked by mutableStateOf(false)
        private set

    /** Settings › Privacy & Safety. Kept with the account (profiles.settings, the iPhone's names), so it's the same on every phone. */
    var showOnline by mutableStateOf(true)
        private set
    var allowCalls by mutableStateOf(true)
        private set
    var notifyMessages by mutableStateOf(true)
        private set
    /** Off: a call only shows while Let Talk is open. (Turning callers away is allowCalls.) */
    var notifyCalls by mutableStateOf(true)
        private set
    /** Settings › Audio & Video, kept with the account too. */
    var vibration by mutableStateOf(true)
        private set
    var mirrorFrontCamera by mutableStateOf(true)
        private set
    /** How loud translated voices are, 0…1. */
    var volume by mutableStateOf(0.8f)
        private set
    /** low, medium, high or ultra (call/VideoQuality). */
    var videoQuality by mutableStateOf("high")
        private set

    /** Settings › Appearance › Chat & Call Style (ui/theme/ChatCallStyle), kept with the account too. */
    var bubbleColor by mutableStateOf("blue")
        private set
    var bubbleCorner by mutableStateOf(16)
        private set
    var bubbleFont by mutableStateOf(16)
        private set
    var callBackground by mutableStateOf("dark")
        private set

    /** Settings › Appearance (ui/theme/AppTheme). Kept with the account too, under the iPhone's name "theme". */
    var theme by mutableStateOf("system")
        private set
    /** Changed here, but the server doesn't know yet (no internet): then the account's older one must not win. */
    var themeUnsaved = false
        private set

    /** What the account has saved; anything missing is on, like the iPhone. */
    fun useAccountSettings(o: org.json.JSONObject?) {
        fun number(group: String, key: String, start: Double) = o?.optJSONObject(group)?.optDouble(key, start)?.takeIf { it.isFinite() } ?: start
        fun text(group: String, key: String, start: String) = o?.optJSONObject(group)?.optString(key)?.ifBlank { null } ?: start
        volume = number("audio", "volume", 0.8).toFloat().coerceIn(0f, 1f)
        videoQuality = text("video", "quality", "high")
        bubbleColor = text("chatBubbles", "sentColor", "blue")
        bubbleCorner = number("chatBubbles", "cornerRadius", 16.0).toInt().coerceIn(8, 24)
        bubbleFont = number("chatBubbles", "fontSize", 16.0).toInt().coerceIn(12, 20)
        callBackground = text("callInterface", "background", "dark")
        prefs.edit().putFloat("volume", volume).putString("videoQuality", videoQuality).putString("bubbleColor", bubbleColor)
            .putInt("bubbleCorner", bubbleCorner).putInt("bubbleFont", bubbleFont).putString("callBackground", callBackground).apply()
        fun on(group: String, key: String) = o?.optJSONObject(group)?.optBoolean(key, true) ?: true
        showOnline = on("privacy", "showOnlineStatus")
        allowCalls = on("privacy", "allowCalls")
        notifyMessages = on("notifications", "messages")
        notifyCalls = on("notifications", "calls")
        vibration = on("audio", "vibration")
        mirrorFrontCamera = on("video", "mirrorFrontCamera")
        if (!themeUnsaved) com.upappllc.lettalk.ui.theme.AppTheme.named(o?.optString("theme"))?.let { theme = it.id; prefs.edit().putString("theme", it.id).apply() }
        // Also on the phone: a call can come in right after Android started the app, before the profile is loaded.
        prefs.edit().putBoolean("showOnline", showOnline).putBoolean("allowCalls", allowCalls).putBoolean("notifyMessages", notifyMessages)
            .putBoolean("notifyCalls", notifyCalls).putBoolean("vibration", vibration).putBoolean("mirrorFrontCamera", mirrorFrontCamera).apply()
    }

    /** People I've blocked (blocks table). */
    var blocked by mutableStateOf<Set<String>>(emptySet())

    /** The server ended this sign-in (password changed elsewhere, account removed…): the app goes to Sign In and says so. */
    var sessionEnded by mutableStateOf(false)

    val myId: String? get() = Supa.userId

    fun init(context: Context) {
        prefs = context.getSharedPreferences("lettalk_settings", Context.MODE_PRIVATE)
        // First launch uses the phone's language when Let Talk has it (same as iOS).
        val device = Locale.getDefault().language
        language = prefs.getString("language", null) ?: (Languages.named(device)?.code ?: "en")
        autoTranslate = prefs.getBoolean("autoTranslate", true)
        speakTranslations = prefs.getBoolean("speakTranslations", true)
        provider = prefs.getString("provider", null)
        aiConsent = prefs.getBoolean("aiConsent", false)
        speakerMode = prefs.getBoolean("speakerMode", false)
        // On by default; when Google push wake-ups are built in, off by default (can be turned back on).
        alwaysReady = prefs.getBoolean("alwaysReady", !com.upappllc.lettalk.BuildConfig.FCM_ENABLED)
        batteryAsked = prefs.getBoolean("batteryAsked", false)
        showOnline = prefs.getBoolean("showOnline", true)
        allowCalls = prefs.getBoolean("allowCalls", true)
        notifyMessages = prefs.getBoolean("notifyMessages", true)
        notifyCalls = prefs.getBoolean("notifyCalls", true)
        vibration = prefs.getBoolean("vibration", true)
        mirrorFrontCamera = prefs.getBoolean("mirrorFrontCamera", true)
        volume = prefs.getFloat("volume", 0.8f)
        videoQuality = prefs.getString("videoQuality", null) ?: "high"
        bubbleColor = prefs.getString("bubbleColor", null) ?: "blue"
        bubbleCorner = prefs.getInt("bubbleCorner", 16)
        bubbleFont = prefs.getInt("bubbleFont", 16)
        callBackground = prefs.getString("callBackground", null) ?: "dark"
        theme = prefs.getString("theme", null) ?: "system"
        themeUnsaved = prefs.getBoolean("themeUnsaved", false)
    }

    /** The saved language for a Context that isn't created yet (MainActivity.attachBaseContext). */
    fun savedLanguage(context: Context): String {
        val p = context.getSharedPreferences("lettalk_settings", Context.MODE_PRIVATE)
        val device = Locale.getDefault().language
        return p.getString("language", null) ?: (Languages.named(device)?.code ?: "en")
    }

    fun changeLanguage(code: String) {
        language = code
        prefs.edit().putString("language", code).apply()
    }

    fun changeAutoTranslate(on: Boolean) { autoTranslate = on; prefs.edit().putBoolean("autoTranslate", on).apply() }
    fun changeSpeakTranslations(on: Boolean) { speakTranslations = on; prefs.edit().putBoolean("speakTranslations", on).apply() }
    fun changeProvider(value: String?) { provider = value; prefs.edit().putString("provider", value).apply() }
    fun changeAiConsent(on: Boolean) { aiConsent = on; prefs.edit().putBoolean("aiConsent", on).apply() }
    fun changeAlwaysReady(on: Boolean) { alwaysReady = on; prefs.edit().putBoolean("alwaysReady", on).apply() }
    fun markBatteryAsked() { batteryAsked = true; prefs.edit().putBoolean("batteryAsked", true).apply() }
    fun changeSpeakerMode(on: Boolean) { speakerMode = on; prefs.edit().putBoolean("speakerMode", on).apply() }

    fun changeTheme(id: String) { theme = id; themeUnsaved = true; prefs.edit().putString("theme", id).putBoolean("themeUnsaved", true).apply() }
    fun themeSaved(id: String) { if (theme == id) { themeUnsaved = false; prefs.edit().putBoolean("themeUnsaved", false).apply() } }

    fun signedOut() {
        profile = null
        themeSaved(theme)      // not the next person's business
        blocked = emptySet()
        useAccountSettings(null)
    }
}
