package com.upappllc.lettalk.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/**
 * Text messages that haven't reached the server yet. They keep going when the chat is closed, stay on the
 * phone when Android closes the app, and keep their ID, so "Retry" never sends the same message twice.
 */
object Outbox {
    data class Item(val id: String, val from: String, val to: String, val text: String, val time: Instant, val failed: Boolean) {
        fun asMessage() = ChatMessage(id, Db.chatId(from, to), from, to, text, "text", "sending", time, mapOf("lang" to AppState.language))
    }

    val items = mutableStateListOf<Item>()
    /** Sending goes on when the screen that started it is gone. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences("lettalk_outbox", Context.MODE_PRIVATE)
        items.clear()
        runCatching {
            JSONArray(prefs?.getString("items", null) ?: "[]").objects().forEach { o ->
                // The app was closed in the middle: shown with Retry, never sent behind the user's back.
                items += Item(o.getString("id"), o.getString("from"), o.getString("to"), o.getString("text"), Instant.parse(o.getString("time")), failed = true)
            }
        }
    }

    private fun save() {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("id", it.id).put("from", it.from).put("to", it.to).put("text", it.text).put("time", it.time.toString())) }
        prefs?.edit()?.putString("items", a.toString())?.apply()
    }

    fun forChat(me: String, other: String): List<Item> = items.filter { it.from == me && it.to == other.lowercase() }

    fun send(me: String, other: String, text: String, onDone: (Result<ChatMessage>) -> Unit) {
        val item = Item(UUID.randomUUID().toString().uppercase(), me, other.lowercase(), text, Supa.serverNow(), failed = false)
        items += item
        save()
        deliver(item, onDone)
    }

    fun retry(id: String, onDone: (Result<ChatMessage>) -> Unit) {
        val i = items.indexOfFirst { it.id == id && it.failed }
        if (i < 0) return
        items[i] = items[i].copy(failed = false)
        deliver(items[i], onDone)
    }

    private fun deliver(item: Item, onDone: (Result<ChatMessage>) -> Unit) {
        scope.launch {
            val r = runCatching {
                if (AppState.myId != item.from) throw NotSignedInException()
                Db.sendMessage(item.to, item.text, id = item.id)
            }
            onDone(r)
            val i = items.indexOfFirst { it.id == item.id }
            if (i >= 0) { if (r.isSuccess) items.removeAt(i) else items[i] = items[i].copy(failed = true) }
            save()
        }
    }

    fun clear() {
        items.clear()
        save()
    }
}
