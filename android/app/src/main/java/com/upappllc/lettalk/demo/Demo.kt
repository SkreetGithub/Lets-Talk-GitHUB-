package com.upappllc.lettalk.demo

import android.content.Context
import com.upappllc.lettalk.BuildConfig
import com.upappllc.lettalk.data.AppState
import com.upappllc.lettalk.data.Attachment
import com.upappllc.lettalk.data.CallDirection
import com.upappllc.lettalk.data.CallRecord
import com.upappllc.lettalk.data.ChatMessage
import com.upappllc.lettalk.data.ChatSummary
import com.upappllc.lettalk.data.Contact
import com.upappllc.lettalk.data.Db
import com.upappllc.lettalk.data.Profile
import com.upappllc.lettalk.data.Supa
import java.time.Instant
import java.util.UUID

/**
 * DEMO MODE — for the emulator tests and for showing the app without a server key.
 *
 * Turned on only by the launch extra `lettalk_demo=true` (MainActivity) or by the UI tests.
 * Everything stays in memory on the phone: no network, no Supabase, no real accounts.
 * The real code paths call `Demo.on` at their very top and hand over to [DemoBackend];
 * nothing here runs in a normal launch.
 */
object Demo {
    @Volatile
    private var active = false

    /** Always false in the store version, whatever asks for it: the sample people are then left out of the file (ci/no-samples-check.py). */
    val on: Boolean get() = BuildConfig.DEMO_ALLOWED && active

    fun enable(context: Context) {
        if (!BuildConfig.DEMO_ALLOWED || on) return
        active = true
        DemoBackend.reset()
        AppState.changeAiConsent(true)
    }

    /** Only for tests that need the real code after a sample-data test ran in the same process. */
    @androidx.annotation.VisibleForTesting
    internal fun disable() {
        if (!on) return
        Supa.clearSession()
        AppState.signedOut()
        AppState.changeAiConsent(false)
        active = false
    }
}

/** In-memory stand-in for the Let Talk server, with a few people who write in other languages. */
object DemoBackend {
    const val ME = "00000000-0000-4000-8000-000000000001"
    private const val MARIA = "00000000-0000-4000-8000-000000000002"
    private const val KENJI = "00000000-0000-4000-8000-000000000003"
    private const val AMIRA = "00000000-0000-4000-8000-000000000004"

    val me = Profile(ME, "demo@lettalk.app", "Demo User", "(404) 555-0100", gender = "male", voiceId = "male-1", language = "en")

    private val people = mapOf(
        MARIA to Profile(MARIA, "maria@example.com", "Maria Lopez", "(470) 555-0142", isOnline = true, language = "es"),
        KENJI to Profile(KENJI, "kenji@example.com", "Kenji Sato", "(678) 555-0199", language = "ja"),
        AMIRA to Profile(AMIRA, "amira@example.com", "Amira Haddad", "(404) 555-0173", isOnline = true, language = "ar"),
    )

    /** What the `translate` function would return for the demo lines. */
    private val translations = mapOf(
        "¡Hola! ¿Qué tal?" to "Hi! How's it going?",
        "¿Vas a estar en la tienda a las 3 p.m.?" to "Are you going to be at the store at 3pm?",
        "ありがとう、また明日！" to "Thanks, see you tomorrow!",
        "مرحبا، كيف حالك؟" to "Hello, how are you?",
        "Hola, ¿me escuchas bien?" to "Hi, can you hear me well?",
    )

    private val contacts = mutableListOf<Contact>()
    private val messages = mutableMapOf<String, MutableList<ChatMessage>>()
    private val calls = mutableListOf<CallRecord>()

    fun reset() {
        contacts.clear(); messages.clear(); calls.clear()
        people.values.forEach { p -> contacts += Contact("c-${p.id.takeLast(2)}", p.name, p.phone, p.email, p.id) }
        val now = Instant.now()
        fun incoming(from: String, text: String, lang: String, minsAgo: Long) = ChatMessage(
            UUID.randomUUID().toString().uppercase(), Db.chatId(ME, from), from, ME, text, "text", "read",
            now.minusSeconds(minsAgo * 60), mapOf("lang" to lang), readAt = now
        )
        fun outgoing(to: String, text: String, minsAgo: Long, read: Boolean = true) = ChatMessage(
            UUID.randomUUID().toString().uppercase(), Db.chatId(ME, to), ME, to, text, "text", "sent",
            now.minusSeconds(minsAgo * 60), mapOf("lang" to "en"), readAt = if (read) now else null
        )
        messages[Db.chatId(ME, MARIA)] = mutableListOf(
            incoming(MARIA, "¡Hola! ¿Qué tal?", "es", 40),
            outgoing(MARIA, "Doing great, just got off work.", 38),
            incoming(MARIA, "¿Vas a estar en la tienda a las 3 p.m.?", "es", 5),
        )
        messages[Db.chatId(ME, KENJI)] = mutableListOf(incoming(KENJI, "ありがとう、また明日！", "ja", 90))
        messages[Db.chatId(ME, AMIRA)] = mutableListOf(incoming(AMIRA, "مرحبا، كيف حالك؟", "ar", 60 * 26))
        calls += CallRecord("call-1", MARIA, "Maria Lopez", null, false, CallDirection.Outgoing, now.minusSeconds(3600), 47)
        calls += CallRecord("call-2", MARIA, "Maria Lopez", null, true, CallDirection.Missed, now.minusSeconds(7200), 0)
        calls += CallRecord("call-3", KENJI, "Kenji Sato", null, false, CallDirection.Incoming, now.minusSeconds(90000), 31)
    }

    fun profile(id: String): Profile? = if (id == ME) me else people[id.lowercase()]
    fun profiles(ids: Collection<String>): Map<String, Profile> = ids.mapNotNull { id -> profile(id)?.let { id.lowercase() to it } }.toMap()

    fun contacts(): List<Contact> = contacts.sortedBy { it.name }
    fun addContact(name: String, phone: String, email: String) { contacts += Contact("c-${UUID.randomUUID()}", name, phone, email) }
    fun deleteContact(id: String) { contacts.removeAll { it.id == id } }

    fun userIdFor(contact: Contact): String? = contact.userId
        ?: people.values.firstOrNull { it.phone.filter(Char::isDigit) == contact.number.filter(Char::isDigit) }?.id

    fun userIdForQuery(query: String): String? =
        people.values.firstOrNull { it.email.equals(query.trim(), true) || it.phone.filter(Char::isDigit).endsWith(query.filter(Char::isDigit).takeLast(10)) }?.id

    fun chats(): List<ChatSummary> = messages.map { (chatId, list) ->
        val other = chatId.split("_").first { it != ME }
        val p = people[other]
        val last = list.lastOrNull()
        ChatSummary(chatId, listOf(ME, other), other, p?.name ?: "Let Talk User", null, p?.isOnline ?: false,
            last?.content, last?.senderId, last?.type, last?.timestamp, false,
            list.count { it.receiverId == ME && it.readAt == null })
    }.sortedByDescending { it.lastTime }

    fun messages(chatId: String): List<ChatMessage> = messages[chatId].orEmpty().toList()

    fun send(other: String, content: String, type: String, attachments: List<Attachment>?, id: String): ChatMessage {
        val m = ChatMessage(id, Db.chatId(ME, other), ME, other.lowercase(), content, type, "sent", Instant.now(),
            mapOf("lang" to AppState.language), attachments ?: emptyList())
        messages.getOrPut(m.chatId) { mutableListOf() } += m
        return m
    }

    fun calls(): List<CallRecord> = calls.toList()
    fun hideCall(id: String) { calls.removeAll { it.id == id } }
    fun hideChat(id: String) { messages.remove(id) }

    fun translate(text: String, target: String): Db.Translation {
        val known = translations[text.trim()]
        return when {
            target == "en" && known != null -> Db.Translation(known, null)
            target == "en" -> Db.Translation(text, "en")
            else -> Db.Translation("[$target] $text", "en")
        }
    }

    /** The line Maria "says" in a demo call, already translated into my language. */
    const val CALL_SUBTITLE = "Hi, can you hear me well?"
}
