package com.upappllc.lettalk.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * Messages that haven't reached the server yet: text, location, contact, and photos, files and voice messages with
 * their data. They keep going when the chat is closed, stay on the phone when Android closes the app, and keep
 * their ID, so "Retry" never sends the same message twice.
 */
object Outbox {
    /** [text] is what goes into the message; for a photo, file or voice message the data is in the app's private files. */
    data class Item(
        val id: String, val from: String, val to: String, val text: String, val time: Instant, val failed: Boolean,
        val type: String = "text", val fileName: String? = null, val mimeType: String? = null,
    ) {
        val isMedia: Boolean get() = type == "image" || type == "audio" || type == "file"

        fun asMessage(): ChatMessage {
            val f = if (isMedia) dataFile(id) else null
            val attachments = if (f == null) emptyList() else listOf(Attachment(
                id, if (type == "image" && f.exists()) Uri.fromFile(f).toString() else "",
                if (type == "file") "document" else type, f.length().toInt(), fileName ?: ""
            ))
            return ChatMessage(id, Db.chatId(from, to), from, to, text, type, "sending", time, mapOf("lang" to AppState.language), attachments)
        }
    }

    val items = mutableStateListOf<Item>()
    /** Sending goes on when the screen that started it is gone. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var prefs: SharedPreferences? = null
    private var dir: File? = null

    private fun dataFile(id: String): File? = dir?.let { File(it, id) }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("lettalk_outbox", Context.MODE_PRIVATE)
        dir = File(context.filesDir, "outbox").apply { mkdirs() }
        items.clear()
        runCatching {
            JSONArray(prefs?.getString("items", null) ?: "[]").objects().forEach { o ->
                // The app was closed in the middle: shown with Retry, never sent behind the user's back.
                val item = Item(o.getString("id"), o.getString("from"), o.getString("to"), o.getString("text"), Instant.parse(o.getString("time")), failed = true,
                    type = o.str("type") ?: "text", fileName = o.str("fileName"), mimeType = o.str("mimeType"))
                if (!item.isMedia || dataFile(item.id)?.exists() == true) items += item
            }
        }
        dir?.listFiles()?.filter { f -> items.none { it.id == f.name } }?.forEach { it.delete() }
    }

    private fun save() {
        val a = JSONArray()
        items.forEach {
            a.put(JSONObject().put("id", it.id).put("from", it.from).put("to", it.to).put("text", it.text).put("time", it.time.toString())
                .put("type", it.type).putOpt("fileName", it.fileName).putOpt("mimeType", it.mimeType))
        }
        prefs?.edit()?.putString("items", a.toString())?.apply()
    }

    fun forChat(me: String, other: String): List<Item> = items.filter { it.from == me && it.to == other.lowercase() }

    /** A text, "location" or "contact" message. */
    fun send(me: String, other: String, text: String, type: String = "text", onDone: (Result<ChatMessage>) -> Unit) {
        val item = Item(newId(), me, other.lowercase(), text, Supa.serverNow(), failed = false, type = type)
        items += item
        save()
        deliver(item, null, onDone)
    }

    /** A photo ("image"), voice message ("audio") or "file". Nothing has to be picked or recorded again when it fails. */
    fun sendMedia(me: String, other: String, type: String, bytes: ByteArray, fileName: String? = null, mimeType: String? = null, onDone: (Result<ChatMessage>) -> Unit) {
        val item = Item(newId(), me, other.lowercase(), "", Supa.serverNow(), failed = false, type = type, fileName = fileName, mimeType = mimeType)
        scope.launch {
            // Written before it is shown, so its picture is there. A full phone can still send it, only not keep it.
            withContext(Dispatchers.IO) { runCatching { dataFile(item.id)?.writeBytes(bytes) }.onFailure { dataFile(item.id)?.delete() } }
            items += item
            save()
            deliver(item, bytes, onDone)
        }
    }

    fun retry(id: String, onDone: (Result<ChatMessage>) -> Unit) {
        val i = items.indexOfFirst { it.id == id && it.failed }
        if (i < 0) return
        items[i] = items[i].copy(failed = false)
        deliver(items[i], null, onDone)
    }

    /** "Delete" under a message that wasn't sent. */
    fun discard(id: String) {
        if (items.removeAll { it.id == id && it.failed }) { dataFile(id)?.delete(); save() }
    }

    private fun newId() = UUID.randomUUID().toString().uppercase()

    private fun deliver(item: Item, data: ByteArray?, onDone: (Result<ChatMessage>) -> Unit) {
        scope.launch {
            val r = runCatching {
                if (AppState.myId != item.from) throw NotSignedInException()
                if (!item.isMedia) return@runCatching Db.sendMessage(item.to, item.text, item.type, id = item.id)
                val bytes = data ?: withContext(Dispatchers.IO) { dataFile(item.id)!!.readBytes() }
                when (item.type) {
                    "image" -> Db.sendImage(item.to, bytes, item.id)
                    "audio" -> Db.sendVoice(item.to, bytes, item.id)
                    else -> Db.sendFile(item.to, bytes, item.fileName ?: "file", item.mimeType, item.id)
                }
            }
            onDone(r)
            val i = items.indexOfFirst { it.id == item.id }
            if (i >= 0) {
                if (r.isSuccess) { items.removeAt(i); dataFile(item.id)?.delete() }
                else items[i] = items[i].copy(failed = true)
            }
            save()
        }
    }

    fun clear() {
        items.clear()
        dir?.listFiles()?.forEach { it.delete() }
        save()
    }
}
