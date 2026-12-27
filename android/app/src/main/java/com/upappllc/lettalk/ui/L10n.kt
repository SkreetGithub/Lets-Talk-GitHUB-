package com.upappllc.lettalk.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/**
 * The app's UI language (Settings › Language), using the iPhone app's 12 translations
 * (res/values-xx/strings_ios.xml, generated from Localizable.strings).
 *
 * Like iOS, keys are the English text: `t("Calls")`. Text with no translation shows in English.
 */
object L10n {
    @Volatile
    private var res: Resources? = null

    /** Settings code -> Android locale ("zh" uses the Simplified Chinese strings in values-zh). */
    fun locale(code: String): Locale = when (code) {
        "zh" -> Locale.SIMPLIFIED_CHINESE
        else -> Locale(code)
    }

    /** A Context whose resources are in `code` (MainActivity.attachBaseContext). */
    fun wrap(base: Context, code: String): Context {
        val locale = locale(code)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    fun use(context: Context) { res = context.resources }

    /** A string resource in the app's language (tour strings, strings_tour.xml). */
    fun string(id: Int, vararg args: Any): String =
        runCatching { res?.let { r -> if (args.isEmpty()) r.getString(id) else r.getString(id, *args) } }.getOrNull() ?: ""

    fun get(key: String, vararg args: Any): String {
        val r = res
        val id = L10N_KEYS[key] ?: EXTRA_KEYS[key]
        val text = if (r != null && id != null) {
            runCatching { if (args.isEmpty()) r.getString(id) else r.getString(id, *args) }.getOrNull()
        } else null
        return text ?: if (args.isEmpty()) key else runCatching {
            String.format(key.replace("%@", "%s"), *args)
        }.getOrDefault(key)
    }
}

/** A phone number for display: keeps "(404) 555-0100" in order inside Arabic (right-to-left) text. */
fun ltr(number: String): String = if (number.isEmpty()) number else "\u2066$number\u2069"

/** A UI string in the app's language. */
fun t(key: String, vararg args: Any): String = L10n.get(key, *args)
