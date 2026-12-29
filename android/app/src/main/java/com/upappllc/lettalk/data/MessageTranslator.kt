package com.upappllc.lettalk.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * Translates incoming chat messages into MY language, on my phone (iOS MessageTranslator).
 * The database keeps only what the sender typed plus metadata["lang"]; each receiver translates
 * into their own language. Results are cached on the phone so a message is translated once.
 */
object MessageTranslator {
    /** language = what it was translated into; text = null when it was already in that language. */
    data class Entry(val language: String, val text: String?, val source: String?)

    val entries = mutableStateMapOf<String, Entry>()
    private val inFlight = mutableSetOf<String>()

    enum class Progress { Working, Failed }
    /** Messages being translated right now, or whose translation didn't work. Nothing here: done, or not needed. */
    private val progress = mutableStateMapOf<String, Progress>()
    /** How often in a row it failed, and when to try again by itself (the chat asks every 2 seconds). */
    private val failures = mutableMapOf<String, Pair<Int, Long>>()

    fun progress(m: ChatMessage): Progress? = progress[m.id].takeIf { AppState.autoTranslate && translation(m) == null }

    /** "Retry" under the message. */
    fun retry(m: ChatMessage, myId: String?) {
        failures -= m.id
        translateIncoming(listOf(m), myId)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var file: File? = null

    fun init(context: Context) {
        file = File(context.cacheDir, "message-translations.json")
        runCatching {
            val o = JSONObject(file!!.readText())
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                entries[k] = Entry(e.getString("l"), e.str("t"), e.str("s"))
            }
        }
    }

    fun translation(m: ChatMessage): String? =
        entries[m.id]?.takeIf { it.language == AppState.language }?.text

    fun sourceLanguage(m: ChatMessage): String? = entries[m.id]?.source ?: m.lang

    /** Translates incoming text messages that aren't in my language yet (needs AI consent). */
    fun translateIncoming(messages: List<ChatMessage>, myId: String?) {
        if (!AppState.autoTranslate || !AppState.aiConsent) return
        val target = AppState.language
        val pending = messages.filter {
            it.type == "text" && it.senderId != myId && it.content.isNotBlank() &&
                entries[it.id]?.language != target && it.id !in inFlight && (failures[it.id]?.second ?: 0L) <= System.currentTimeMillis()
        }
        if (pending.isEmpty()) return
        val toTranslate = pending.filter { m ->
            if (m.lang != null && m.lang!!.take(2) == target) {
                entries[m.id] = Entry(target, null, m.lang)   // written in my language: no provider call
                false
            } else {
                // The chat list or the notification had this text translated already: every call to the provider costs money.
                val known = entries[previewKey(m.content)]?.takeIf { it.language == target && (it.source == null || m.lang == null || it.source.take(2) == m.lang!!.take(2)) }
                if (known != null) { entries[m.id] = known; failures -= m.id; progress -= m.id }
                known == null
            }
        }
        if (toTranslate.isEmpty()) { save(); return }
        toTranslate.forEach { inFlight += it.id; progress[it.id] = Progress.Working }
        scope.launch {
            for (m in toTranslate.reversed()) {   // newest first
                runCatching { Db.translate(m.content, m.lang, target).also { check(it.text.isNotBlank()) { "empty answer" } } }.onFailure {
                    val times = (failures[m.id]?.first ?: 0) + 1
                    failures[m.id] = times to System.currentTimeMillis() + longArrayOf(10_000, 30_000, 120_000, 300_000)[minOf(times, 4) - 1]
                    progress[m.id] = Progress.Failed
                }.onSuccess { r ->
                    failures -= m.id
                    progress -= m.id
                    val translated = r.text.trim()
                    val detected = r.detected ?: m.lang
                    val same = translated.isEmpty() || translated == m.content.trim() || (detected?.startsWith(target) == true)
                    entries[m.id] = Entry(target, if (same) null else translated, detected)
                    entries[previewKey(m.content)] = entries.getValue(m.id)
                }
                inFlight -= m.id
            }
            save()
        }
    }

    /** Signing out: other people's messages don't stay on this phone. */
    fun clear() {
        entries.clear()
        progress.clear()
        failures.clear()
        file?.delete()
    }

    /** A notification had this translated while the app was closed. */
    fun remember(text: String, source: String?, translated: String, target: String) {
        entries[previewKey(text)] = Entry(target, translated.trim().takeIf { it.isNotEmpty() && it != text.trim() }, source)
        save()
    }

    private fun previewKey(text: String) = "preview:$text"

    fun previewTranslation(text: String, senderId: String?, myId: String?): String? {
        if (!AppState.autoTranslate || senderId == null || senderId == myId) return null
        return entries[previewKey(text)]?.takeIf { it.language == AppState.language }?.text
    }

    fun translatePreview(text: String, senderId: String?, myId: String?) {
        val key = previewKey(text)
        val target = AppState.language
        if (!AppState.autoTranslate || !AppState.aiConsent || senderId == null || senderId == myId ||
            text.isBlank() || entries[key]?.language == target || key in inFlight || (failures[key]?.second ?: 0L) > System.currentTimeMillis()) return
        inFlight += key
        scope.launch {
            runCatching { Db.translate(text, null, target) }.onFailure {
                val times = (failures[key]?.first ?: 0) + 1
                failures[key] = times to System.currentTimeMillis() + minOf(times, 10) * 10_000L
            }.onSuccess { r ->
                failures -= key
                val t = r.text.trim()
                val same = t.isEmpty() || t == text.trim() || (r.detected?.startsWith(target) == true)
                entries[key] = Entry(target, if (same) null else t, r.detected)
                save()
            }
            inFlight -= key
        }
    }

    private fun save() {
        val snapshot = entries.toMap()
        val f = file ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val o = JSONObject()
                snapshot.entries.toList().takeLast(3000).forEach { (k, e) ->
                    o.put(k, JSONObject().put("l", e.language).put("t", e.text ?: JSONObject.NULL).put("s", e.source ?: JSONObject.NULL))
                }
                f.writeText(o.toString())
            }
        }
    }
}
