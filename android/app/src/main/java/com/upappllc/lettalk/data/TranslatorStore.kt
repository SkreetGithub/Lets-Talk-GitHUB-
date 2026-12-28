package com.upappllc.lettalk.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One past or saved translation. */
data class Translated(val id: String, val source: String, val result: String, val from: String, val to: String, val at: Long) {
    fun json(): JSONObject = JSONObject().put("id", id).put("source", source).put("result", result).put("from", from).put("to", to).put("at", at)

    companion object {
        fun from(o: JSONObject) = Translated(o.getString("id"), o.getString("source"), o.getString("result"), o.getString("from"), o.getString("to"), o.getLong("at"))
    }
}

/**
 * The Translator tab's memory: the last 100 translations, saved ones (heart), the two languages, and which languages I use most.
 * Only on this phone, like the iPhone. Kept per account: someone else who signs in here never sees mine, and it goes when I delete my account.
 */
object TranslatorStore {
    const val LIMIT = 100
    private val FIRST_PAIRS = listOf("en" to "es", "es" to "en", "en" to "fr", "en" to "de", "en" to "zh")
    private lateinit var prefs: SharedPreferences
    private var owner: String? = null

    var history by mutableStateOf<List<Translated>>(emptyList())
        private set
    var favorites by mutableStateOf<List<Translated>>(emptyList())
        private set
    var pair by mutableStateOf<Pair<String, String>?>(null)
        private set
    var autoSpeak by mutableStateOf(false)
        private set
    /** Quick Pairs: two languages with one tap. Starts with the iPhone's five. */
    var pairs by mutableStateOf(FIRST_PAIRS)
        private set
    private var used by mutableStateOf<Map<String, Int>>(emptyMap())

    fun init(context: Context) { prefs = context.getSharedPreferences("lettalk_translator", Context.MODE_PRIVATE) }

    /** Whose translations to show; null = nobody's (signed out). */
    fun use(user: String?) {
        if (user == owner) return
        owner = user
        val o = user?.let { prefs.getString(it, null) }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        history = list(o.optJSONArray("history"))
        favorites = list(o.optJSONArray("favorites"))
        pair = o.optJSONArray("pair")?.let { if (it.length() == 2) it.optString(0) to it.optString(1) else null }
        autoSpeak = o.optBoolean("autoSpeak", false)
        pairs = o.optJSONArray("pairs")?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.takeIf { it.length() == 2 }?.let { it.optString(0) to it.optString(1) } }
        } ?: FIRST_PAIRS
        used = o.optJSONObject("used")?.let { u -> u.keys().asSequence().associateWith { u.optInt(it) } } ?: emptyMap()
    }

    // One damaged entry doesn't take the others along.
    private fun list(a: JSONArray?): List<Translated> =
        (0 until (a?.length() ?: 0)).mapNotNull { i -> runCatching { Translated.from(a!!.getJSONObject(i)) }.getOrNull() }

    private fun save() {
        val user = owner ?: return
        val o = JSONObject()
            .put("history", JSONArray(history.map { it.json() }))
            .put("favorites", JSONArray(favorites.map { it.json() }))
            .put("autoSpeak", autoSpeak)
            .put("used", JSONObject(used))
            .put("pairs", JSONArray(pairs.map { JSONArray(listOf(it.first, it.second)) }))
        pair?.let { o.put("pair", JSONArray(listOf(it.first, it.second))) }
        prefs.edit().putString(user, o.toString()).apply()
    }

    fun add(source: String, result: String, from: String, to: String) {
        history = (listOf(Translated(UUID.randomUUID().toString(), source, result, from, to, System.currentTimeMillis())) + history).take(LIMIT)
        used = used + mapOf(from to (used[from] ?: 0) + 1, to to (used[to] ?: 0) + 1)
        save()
    }

    fun isFavorite(source: String, result: String) = favorites.any { it.source == source && it.result == result }

    /** The heart: saves this translation, or takes it out again. */
    fun toggleFavorite(source: String, result: String, from: String, to: String) {
        if (source.isBlank() || result.isBlank()) return
        favorites = if (isFavorite(source, result)) favorites.filterNot { it.source == source && it.result == result }
        else listOf(Translated(UUID.randomUUID().toString(), source, result, from, to, System.currentTimeMillis())) + favorites
        save()
    }

    fun removeFavorite(id: String) { favorites = favorites.filterNot { it.id == id }; save() }
    fun clearHistory() { history = emptyList(); save() }
    fun usePair(from: String, to: String) { pair = from to to; save() }
    fun addPair(from: String, to: String) { if ((from to to) !in pairs) { pairs = pairs + (from to to); save() } }
    fun removePair(p: Pair<String, String>) { pairs = pairs - p; save() }

    /** Translations from an exported file. Those already in History are skipped (a file only knows whole seconds). Says how many came in. */
    fun importAll(items: List<Translated>): Int {
        fun same(t: Translated) = Triple(t.source, t.result, t.at / 1000)
        val known = history.map(::same).toHashSet()
        val fresh = items.filter { known.add(same(it)) }
        if (fresh.isEmpty()) return 0
        history = (history + fresh).sortedByDescending { it.at }.take(LIMIT)
        save()
        val kept = history.map { it.id }.toHashSet()
        return fresh.count { it.id in kept }
    }

    fun changeAutoSpeak(on: Boolean) { autoSpeak = on; save() }

    /** The five languages used most; until there are five, the current two and then the list's own order. */
    fun topLanguages(from: String, to: String): List<Language> =
        (used.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key } + listOf(to, from) + Languages.all.map { it.code })
            .distinct().mapNotNull { Languages.named(it) }.take(5)

    /** The account is gone, and so is this. */
    fun delete(user: String?) {
        user ?: return
        if (owner == user) use(null)
        prefs.edit().remove(user).apply()
    }
}
