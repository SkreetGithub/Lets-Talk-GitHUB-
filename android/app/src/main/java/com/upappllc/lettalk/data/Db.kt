package com.upappllc.lettalk.data

import org.json.JSONArray
import org.json.JSONObject
import com.upappllc.lettalk.demo.Demo
import com.upappllc.lettalk.demo.DemoBackend
import com.upappllc.lettalk.ui.t
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Why a chat or call couldn't be started, in words the user can act on (same text as iOS ChatError). */
class UserFacingException(message: String) : Exception(message)

/**
 * Everything the app reads and writes on the Let Talk server. Each function mirrors the iPhone
 * app (DatabaseManager, AuthManager, ModerationManager, SupabaseStorageService, Backend), using the
 * same tables, columns, RPCs and Edge Functions, so Android and iPhone users talk to each other.
 */
object Db {
    private fun me(): String = Supa.userId ?: throw NotSignedInException()

    /** iOS: `[a, b].sorted().joined("_")` with lower-cased IDs. */
    fun chatId(a: String, b: String): String = listOf(a.lowercase(), b.lowercase()).sorted().joinToString("_")

    private fun newId(): String = UUID.randomUUID().toString().uppercase()

    // ================================================================ Profile / account

    /**
     * Loads my profile. If there's no row yet (first sign-in after confirming the email, or Google),
     * creates one from the auth user's metadata, insert-only so it never replaces a real profile.
     */
    suspend fun loadProfile(): Profile {
        if (Demo.on) return DemoBackend.me.also { AppState.profile = it }
        val id = me()
        val rows = Supa.select("profiles", "select" to "*", "id" to "eq.$id", "limit" to "1")
        if (rows.length() > 0) {
            val settings = rows.getJSONObject(0).optJSONObject("settings")
            // Chosen here without internet: it goes up now, and what was just read is older.
            if (AppState.themeUnsaved) { runCatching { saveTheme() }; settings?.put("theme", AppState.theme) }
            AppState.useAccountSettings(settings)
            return Profile.from(rows.getJSONObject(0)).also { AppState.profile = it }
        }
        val user = runCatching { Supa.authUser() }.getOrNull()
        val meta = user?.optJSONObject("user_metadata") ?: JSONObject()
        val name = meta.str("name") ?: meta.str("full_name") ?: "User"
        val gender = meta.str("gender")?.takeIf { it == "male" || it == "female" }
        val row = JSONObject()
            .put("id", id)
            .put("email", user?.optString("email") ?: Supa.session?.email ?: "")
            .put("name", name)
            .put("phone", meta.str("phone") ?: "")
            .put("created_at", nowIso())
            .put("last_seen", nowIso())
            .put("is_online", true)
            .put("language", AppState.language)
        if (gender != null) row.put("gender", gender).put("voice_id", "$gender-1")
        Supa.insert("profiles", row, onConflict = "id", ignoreDuplicates = true)
        val again = Supa.select("profiles", "select" to "*", "id" to "eq.$id", "limit" to "1")
        val profile = if (again.length() > 0) Profile.from(again.getJSONObject(0)) else Profile.from(row)
        AppState.profile = profile
        return profile
    }

    /**
     * Sign up (email + password). Returns true when signed in now, false when Supabase wants the
     * email confirmed first (then the profile is created on first sign-in from the metadata).
     */
    suspend fun signUp(name: String, gender: String, email: String, password: String): Boolean {
        if (Demo.on) { Supa.demoSignIn(); loadProfile(); return true }
        val meta = JSONObject().put("name", name).put("phone", "").put("gender", gender)
        // The account was made but saving the profile failed (internet lost): carry on from there. Asking the
        // server for the same account again would only answer "already exists".
        val session = Supa.session?.takeIf { it.email.equals(email.trim(), true) }
            ?: Supa.signUp(email, password, meta) ?: return false
        val row = JSONObject()
            .put("id", session.userId)
            .put("email", email.trim())
            .put("name", name)
            .put("phone", "")
            .put("created_at", nowIso())
            .put("last_seen", nowIso())
            .put("is_online", true)
            .put("gender", gender)
            .put("voice_id", "$gender-1")
            .put("language", AppState.language)
        saveNewProfile(row)
        loadProfile()
        return true
    }

    /**
     * The server makes an empty profile by itself when the account is made (`handle_new_user`). By the SQL files in this
     * project people may change their own row but not insert one, and saving with "insert or replace" is then refused
     * (found by android/e2e). So when that is refused, the row that is already there gets filled in.
     */
    private suspend fun saveNewProfile(row: JSONObject) {
        try {
            Supa.insert("profiles", row, onConflict = "id", merge = true)
        } catch (e: ApiException) {
            if (e.status != 403 || !e.body.contains("42501")) throw e
            val values = JSONObject(row.toString()).apply { remove("id"); remove("created_at") }
            Supa.update("profiles", values, "id" to "eq.${row.getString("id")}")
        }
    }

    /** Which candidate numbers nobody has (server function `numbers_available`). Null if the check failed. */
    suspend fun numbersAvailable(candidates: List<String>): List<String>? = runCatching {
        if (Demo.on) return@runCatching candidates
        JSONArray(Supa.rpc("numbers_available", JSONObject().put("candidates", JSONArray(candidates)))).strings()
    }.getOrNull()

    /** Saves my Let Talk number (first pick, or the once-a-year change; the database enforces both). */
    suspend fun setNumber(number: String) {
        if (Demo.on) return
        Supa.update("profiles", JSONObject().put("phone", number), "id" to "eq.${me()}")
        loadProfile()
    }

    /** Explains a refused number in the user's words (iOS NumberRules). */
    fun numberError(e: Throwable): String {
        val text = e.message.orEmpty()
        return when {
            text.contains("23505") || text.contains("profiles_number_unique") || text.contains("duplicate key") ->
                t("Someone just took that number. Here are new ones to pick from.")
            text.contains("NUMBER_CHANGE_LIMIT") -> {
                val date = Regex("NUMBER_CHANGE_LIMIT:(\\d{4}-\\d{2}-\\d{2})").find(text)?.groupValues?.get(1)
                if (date != null) "You can change your number once a year. Your next change is available on $date."
                else "You can change your number once a year."
            }
            else -> t("Couldn't save your number. Check your connection and try again.")
        }
    }

    fun isNumberTaken(e: Throwable): Boolean {
        val text = e.message.orEmpty()
        return text.contains("23505") || text.contains("profiles_number_unique") || text.contains("duplicate key")
    }

    /** When the number was last changed (profiles.phone_changed_at). */
    suspend fun numberChangedAt(): Instant? = runCatching {
        if (Demo.on) return@runCatching null
        val rows = Supa.select("profiles", "select" to "phone_changed_at", "id" to "eq.${me()}", "limit" to "1")
        if (rows.length() > 0) parseTime(rows.getJSONObject(0).str("phone_changed_at")) else null
    }.getOrNull()

    suspend fun updateName(name: String) {
        if (Demo.on) return
        Supa.update("profiles", JSONObject().put("name", name), "id" to "eq.${me()}")
        loadProfile()
    }

    /** Saves the translation voice others hear for me ("male-1" … "female-8"). */
    suspend fun updateVoice(voiceId: String) {
        if (Demo.on) { AppState.profile = AppState.profile?.copy(voiceId = voiceId); return }
        val gender = if (voiceId.startsWith("female")) "female" else "male"
        Supa.update("profiles", JSONObject().put("gender", gender).put("voice_id", voiceId), "id" to "eq.${me()}")
        AppState.profile = AppState.profile?.copy(gender = gender, voiceId = voiceId)
    }

    /** "My language" on the profile, so message notifications arrive translated into it. */
    suspend fun syncLanguage(code: String) {
        if (Demo.on) return
        runCatching { Supa.update("profiles", JSONObject().put("language", code), "id" to "eq.${me()}") }
    }

    /** One setting of my account (on/off, a number or a name). Changes only that one: the iPhone keeps its other settings in the same place. */
    suspend fun saveSetting(group: String, key: String, value: Any) {
        if (Demo.on) return
        val rows = Supa.select("profiles", "select" to "settings", "id" to "eq.${me()}", "limit" to "1")
        val all = (if (rows.length() > 0) rows.getJSONObject(0).optJSONObject("settings") else null) ?: JSONObject()
        val part = all.optJSONObject(group) ?: JSONObject().also { all.put(group, it) }
        part.put(key, value)
        IphoneSettings.complete(all)
        Supa.update("profiles", JSONObject().put("settings", all), "id" to "eq.${me()}")
        AppState.useAccountSettings(all)
        if (key == "showOnlineStatus") setOnline(true)      // hides me at once, or shows me again
    }

    /** The theme chosen here, for my other phones. The other settings in the same place stay as they are. */
    suspend fun saveTheme() {
        if (Demo.on) return
        val theme = AppState.theme
        val rows = Supa.select("profiles", "select" to "settings", "id" to "eq.${me()}", "limit" to "1")
        val all = (if (rows.length() > 0) rows.getJSONObject(0).optJSONObject("settings") else null) ?: JSONObject()
        Supa.update("profiles", JSONObject().put("settings", IphoneSettings.complete(all.put("theme", theme))), "id" to "eq.${me()}")
        AppState.themeSaved(theme)
    }

    suspend fun setOnline(online: Boolean) {
        if (Demo.on) return
        val id = Supa.userId ?: return
        runCatching {
            Supa.update("profiles", JSONObject().put("is_online", online && AppState.showOnline).put("last_seen", nowIso()), "id" to "eq.$id")
        }
    }

    /** New profile photo in the private bucket: profile-photos/<my id>/<time>.jpg (iOS v8). */
    suspend fun setProfilePhoto(jpeg: ByteArray) {
        if (Demo.on) return
        val id = me()
        val path = "$id/${System.currentTimeMillis() / 1000}.jpg"
        Supa.upload(PROFILE_PHOTOS, path, jpeg, "image/jpeg")
        val reference = MEDIA_SCHEME + PROFILE_PHOTOS + "/" + path
        Supa.update("profiles", JSONObject().put("photo_url", reference), "id" to "eq.$id")
        runCatching {
            val old = Supa.list(PROFILE_PHOTOS, id).map { "$id/$it" }.filter { it != path }
            Supa.remove(PROFILE_PHOTOS, old)
        }
        loadProfile()
    }

    suspend fun removeProfilePhoto() {
        if (Demo.on) return
        val id = me()
        Supa.update("profiles", JSONObject().put("photo_url", JSONObject.NULL), "id" to "eq.$id")
        runCatching { Supa.remove(PROFILE_PHOTOS, Supa.list(PROFILE_PHOTOS, id).map { "$id/$it" }) }
        loadProfile()
    }

    /** Deletes the account and all its data on the server (Edge Function `delete-account`). */
    suspend fun deleteAccount() {
        if (Demo.on) { Supa.clearSession(); AppState.signedOut(); return }
        val id = Supa.userId
        Supa.function("delete-account")
        TranslatorStore.delete(id)
        Supa.clearSession()
        forgetMe()
    }

    suspend fun signOut() {
        if (Demo.on) { Supa.clearSession(); AppState.signedOut(); return }
        setOnline(false)
        Supa.signOut()
        forgetMe()
    }

    /** Nothing of mine stays behind for the next person who signs in on this phone. */
    private fun forgetMe() {
        AppState.signedOut()
        Outbox.clear()
        TranslatorStore.use(null)
        MessageTranslator.clear()
        profileCache.clear()
        signedCache.clear()
        opened.clear()
    }

    // ================================================================ People

    suspend fun profile(id: String): Profile? = runCatching {
        if (Demo.on) return@runCatching DemoBackend.profile(id)
        val rows = Supa.select("profiles", "select" to "*", "id" to "eq.$id", "limit" to "1")
        if (rows.length() > 0) Profile.from(rows.getJSONObject(0)) else null
    }.getOrNull()

    private val profileCache = ConcurrentHashMap<String, Profile>()

    /** Profiles for several IDs in one request (cached for the chat and call lists). */
    suspend fun profiles(ids: Collection<String>): Map<String, Profile> {
        if (Demo.on) return DemoBackend.profiles(ids).also { m -> m.forEach { (k, v) -> profileCache[k] = v } }
        val wanted = ids.map { it.lowercase() }.filter { it.isNotBlank() }.toSet()
        if (wanted.isEmpty()) return emptyMap()
        runCatching {
            val list = wanted.joinToString(",") { "\"$it\"" }
            Supa.select("profiles", "select" to "*", "id" to "in.($list)").objects().forEach {
                val p = Profile.from(it)
                profileCache[p.id.lowercase()] = p
            }
        }
        return wanted.mapNotNull { id -> profileCache[id]?.let { id to it } }.toMap()
    }

    fun cachedProfile(id: String): Profile? = profileCache[id.lowercase()]

    /**
     * The Let Talk user who owns a phone number. Numbers are stored in more than one format
     * ("4704588823", "(470) 458-8823"), so every common format is tried (iOS findUserId(byPhone:)).
     */
    suspend fun findUserIdByPhone(raw: String): String? {
        val digits = raw.filter(Char::isDigit)
        if (digits.length < 7) return null
        val last10 = digits.takeLast(10)
        val candidates = mutableSetOf(digits, last10, "1$last10")
        if (last10.length == 10) {
            val a = last10.substring(0, 3); val b = last10.substring(3, 6); val c = last10.substring(6)
            candidates += listOf("($a) $b-$c", "$a-$b-$c", "$a $b $c")
        }
        val list = candidates.joinToString(",") { "\"$it\"" }
        val rows = Supa.select("profiles", "select" to "id,phone", "phone" to "in.($list)", "limit" to "5").objects()
        val exact = rows.firstOrNull { (it.str("phone") ?: "").filter(Char::isDigit).endsWith(last10) }
        return (exact ?: rows.firstOrNull())?.getString("id")?.lowercase()
    }

    suspend fun findUserIdByEmail(raw: String): String? {
        val email = raw.trim().lowercase()
        if (!email.contains("@") || !email.contains(".")) return null
        // In "ilike" an underscore means "any letter": without this check a message to ann_lee@ could go to annxlee@.
        return Supa.select("profiles", "select" to "id,email", "email" to "ilike.$email", "limit" to "20").objects()
            .firstOrNull { it.str("email").equals(email, ignoreCase = true) }?.getString("id")?.lowercase()
    }

    // ================================================================ Chats & messages

    /** Chats this phone knows exist on the server (a chat first opened without internet isn't there yet). */
    private val opened: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The chat's ID, once the server has the chat: it refuses messages' photos and files for a chat it doesn't know. */
    private suspend fun ready(otherUserId: String): String =
        chatId(me(), otherUserId).also { if (it !in opened) openChat(otherUserId) }

    private var lastStamp = Instant.EPOCH

    /** The time of a new message: always later than my message before it, also when the clock was just corrected a little. */
    @Synchronized
    private fun nextStamp(): Instant {
        val now = Supa.serverNow()
        val after = lastStamp.plusMillis(1)
        return (if (now.isBefore(after) && after.isBefore(now.plusSeconds(3))) after else now).also { lastStamp = it }
    }

    /** Opens (creating if needed) the 1:1 chat with a Let Talk user. Returns the chat ID. */
    suspend fun openChat(otherUserId: String): String {
        if (Demo.on) return chatId(DemoBackend.ME, otherUserId)
        val me = me()
        val other = otherUserId.lowercase()
        if (other == me) throw UserFacingException("That's your own account. Pick someone else to chat with.")
        val id = chatId(me, other)
        val row = JSONObject().put("id", id).put("participants", JSONArray(listOf(me, other))).put("last_updated", nowIso())
        Supa.insert("chats", row, onConflict = "id", merge = true)
        opened += id
        return id
    }

    /** The Let Talk account behind a saved contact: its linked user, or whoever owns its number. */
    suspend fun userIdFor(contact: Contact): String {
        if (Demo.on) return DemoBackend.userIdFor(contact) ?: throw UserFacingException("${contact.name} isn't on Let Talk yet. Invite them from their contact card so you can chat.")
        contact.userId?.let { return it }
        val found = if (contact.number.count(Char::isDigit) >= 7) findUserIdByPhone(contact.number) else null
        return found ?: throw UserFacingException(
            "${contact.name.ifBlank { "This contact" }} isn't on Let Talk yet. Invite them from their contact card so you can chat."
        )
    }

    /** Dial pad: the person with this number, or null when nobody has it. Fails without internet, so the two can be told apart. */
    suspend fun personWithNumber(digits: String): Profile? {
        if (Demo.on) return DemoBackend.userIdForQuery(digits)?.let(DemoBackend::profile)
        val rows = Supa.select("profiles", "select" to "*", "id" to "eq.${findUserIdByPhone(digits) ?: return null}", "limit" to "1")
        return if (rows.length() > 0) Profile.from(rows.getJSONObject(0)) else null
    }

    /** New Message › a typed number or email. */
    suspend fun userIdForQuery(query: String): String {
        if (Demo.on) return DemoBackend.userIdForQuery(query) ?: throw UserFacingException("$query isn't on Let Talk yet. Invite them from their contact card so you can chat.")
        val q = query.trim()
        val found = if (q.contains("@")) findUserIdByEmail(q) else findUserIdByPhone(q)
        return found ?: throw UserFacingException("$q isn't on Let Talk yet. Invite them from their contact card so you can chat.")
    }

    /** My chats (not the ones I deleted), with the other person's name and photo, newest first. */
    suspend fun chats(): List<ChatSummary> {
        if (Demo.on) return DemoBackend.chats()
        val me = me()
        val rows = Supa.select(
            "chats", "select" to "*",
            "participants" to "cs.{$me}",
            "hidden_for" to "not.cs.{$me}",
        ).objects()
        val others = rows.associate { r ->
            val parts = r.optJSONArray("participants").strings().map { it.lowercase() }
            r.getString("id") to (parts.firstOrNull { it != me } ?: me)
        }
        val people = profiles(others.values)
        val contactNames = runCatching { contacts() }.getOrDefault(emptyList())
            .filter { it.userId != null }.associate { it.userId!! to it.name }

        // Unread = messages to me without a read receipt, counted per chat.
        val unread = runCatching {
            Supa.select("messages", "select" to "chat_id", "receiver_id" to "eq.$me", "read_at" to "is.null", "limit" to "500")
                .objects().groupingBy { it.optString("chat_id") }.eachCount()
        }.getOrDefault(emptyMap())

        return rows.map { r ->
            val id = r.getString("id")
            val other = others[id] ?: ""
            val p = people[other]
            val last = when (val lm = r.opt("last_message")) {
                is JSONObject -> lm
                is String -> runCatching { JSONObject(lm) }.getOrNull()
                else -> null
            }
            ChatSummary(
                id = id,
                participants = r.optJSONArray("participants").strings(),
                otherId = other,
                otherName = contactNames[other] ?: p?.name ?: "Let Talk User",
                otherPhoto = p?.photoUrl,
                otherOnline = p?.isOnline ?: false,
                lastContent = last?.str("content"),
                lastSenderId = last?.str("sender_id")?.lowercase(),
                lastType = last?.str("type"),
                lastTime = parseTime(last?.str("timestamp")) ?: parseTime(r.str("last_updated")),
                isPinned = r.optBoolean("is_pinned", false),
                unread = unread[id] ?: 0,
            )
        }.sortedWith(compareByDescending<ChatSummary> { it.isPinned }.thenByDescending { it.lastTime ?: Instant.EPOCH })
    }

    /** The newest 50 messages of a chat, in reading order (iOS fetchMessages). */
    suspend fun messages(chatId: String): List<ChatMessage> =
        if (Demo.on) DemoBackend.messages(chatId) else Supa.select("messages", "select" to "*", "chat_id" to "eq.$chatId", "order" to "timestamp.desc", "limit" to "50")
            .objects().map(ChatMessage::from).reversed()

    /**
     * Sends a message exactly like iOS: the original text only, my language in metadata["lang"]
     * (as a JSON string, the way the iPhone stores it), then the chat's last_message, then the
     * receiver's push notification (best effort).
     */
    suspend fun sendMessage(
        otherUserId: String,
        content: String,
        type: String = "text",
        attachments: List<Attachment>? = null,
        id: String = newId(),
    ): ChatMessage {
        if (Demo.on) return DemoBackend.send(otherUserId, content, type, attachments, id)
        val me = me()
        val other = otherUserId.lowercase()
        val chatId = ready(other)
        val now = nextStamp()
        val metadata = JSONObject().put("lang", AppState.language)
        val row = JSONObject()
            .put("id", id)
            .put("chat_id", chatId)
            .put("sender_id", me)
            .put("receiver_id", other)
            .put("content", content)
            .put("timestamp", now.toString())
            .put("type", type)
            .put("status", "sent")
            .put("is_encrypted", true)
            .put("metadata", metadata.toString())
        if (attachments != null) row.put("attachments", JSONArray(attachments.map { it.toJson() }).toString())
        try {
            Supa.insert("messages", row)
        } catch (e: ApiException) {
            // Sent before, but the answer got lost and this is the retry: it's already there.
            if (e.status != 409 || !e.body.contains("23505")) throw e
        }

        val last = JSONObject().put("content", content).put("sender_id", me).put("timestamp", now.toString())
            .put("type", type).put("is_read", false)
        runCatching {
            Supa.update(
                "chats",
                JSONObject().put("last_message", last).put("last_updated", nowIso()).put("hidden_for", JSONArray()),
                "id" to "eq.$chatId"
            )
        }
        runCatching { Supa.function("send-message-push", JSONObject().put("message_id", id)) }
        return ChatMessage(id, chatId, me, other, content, type, "sent", now, mapOf("lang" to AppState.language), attachments ?: emptyList())
    }

    /** The path holds the message's own ID, so "already there" means an earlier try got through. */
    private suspend fun uploadOnce(bucket: String, path: String, bytes: ByteArray, contentType: String) {
        try {
            Supa.upload(bucket, path, bytes, contentType)
        } catch (e: ApiException) {
            if (!e.body.contains("Duplicate", true) && !e.body.contains("already exists", true)) throw e
        }
    }

    /** Photo message: chat-files/<chat id>/<message id>.jpg, stored as a lettalk-media:// reference. */
    suspend fun sendImage(otherUserId: String, jpeg: ByteArray, id: String = newId()): ChatMessage {
        if (Demo.on) return DemoBackend.send(otherUserId, "Sent an image", "image", null, id)
        val chatId = ready(otherUserId)
        val path = "$chatId/$id.jpg"
        uploadOnce(CHAT_FILES, path, jpeg, "image/jpeg")
        val att = Attachment(id, MEDIA_SCHEME + CHAT_FILES + "/" + path, "image", jpeg.size, "Image")
        return sendMessage(otherUserId, "Sent an image", "image", listOf(att), id)
    }

    /** Voice message: chat-audio/<chat id>/<message id>.m4a (AAC, like the iPhone's recorder). */
    suspend fun sendVoice(otherUserId: String, m4a: ByteArray, id: String = newId()): ChatMessage {
        val att = Attachment(id, "", "audio", m4a.size, "Voice Message")
        if (Demo.on) return DemoBackend.send(otherUserId, "Sent a voice message", "audio", listOf(att), id)
        val chatId = ready(otherUserId)
        val path = "$chatId/$id.m4a"
        uploadOnce(CHAT_AUDIO, path, m4a, "audio/mp4")
        return sendMessage(otherUserId, "Sent a voice message", "audio", listOf(att.copy(url = MEDIA_SCHEME + CHAT_AUDIO + "/" + path)), id)
    }

    /** A file: chat-files/<chat id>/<message id>_<name>, opened later through a signed URL (iOS sendDocument). */
    suspend fun sendFile(otherUserId: String, bytes: ByteArray, fileName: String, mimeType: String?, id: String = newId()): ChatMessage {
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "file" }
        val att = Attachment(id, "", "document", bytes.size, fileName)
        if (Demo.on) return DemoBackend.send(otherUserId, "Sent a document", "file", listOf(att), id)
        val chatId = ready(otherUserId)
        val path = "$chatId/${id}_$safeName"
        uploadOnce(CHAT_FILES, path, bytes, mimeType ?: "application/octet-stream")
        return sendMessage(otherUserId, "Sent a document", "file", listOf(att.copy(url = MEDIA_SCHEME + CHAT_FILES + "/" + path)), id)
    }

    // ================================================================ Address-book sync

    data class Match(val hash: String, val userId: String, val name: String?)

    /** SHA-256 of the last 10 digits (iOS PhoneHash); null for numbers under 7 digits. */
    fun phoneHash(raw: String): String? {
        val digits = raw.filter(Char::isDigit)
        if (digits.length < 7) return null
        val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(digits.takeLast(10).toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Which address-book hashes belong to Let Talk accounts (`match-contacts`, 500 per call). */
    suspend fun matchContacts(hashes: List<String>): List<Match> {
        if (Demo.on) return emptyList()
        val out = mutableListOf<Match>()
        for (chunk in hashes.distinct().chunked(500)) {
            val r = Supa.function("match-contacts", JSONObject().put("hashes", JSONArray(chunk)))
            r.optJSONArray("matches")?.objects()?.forEach {
                out += Match(it.optString("hash"), it.optString("user_id").lowercase(), it.str("name"))
            }
        }
        return out
    }

    /** iOS LetTalkInvite.message. */
    fun inviteMessage(): String {
        var text = "Let's talk on Let Talk! It translates our calls and messages live, so we can each speak our own language. Get it here: https://lettalkapp.com"
        AppState.profile?.name?.takeIf { it.isNotBlank() }?.let { text += " – $it" }
        return text
    }

    /** Read receipts: only the receiver can mark, only read_at/status change (server-enforced). */
    suspend fun markRead(ids: List<String>) {
        if (Demo.on) return
        if (ids.isEmpty()) return
        runCatching {
            if (ids.size == 1) Supa.rpc("mark_message_read", JSONObject().put("p_message_id", ids[0]))
            else Supa.rpc("mark_messages_read", JSONObject().put("p_message_ids", JSONArray(ids)))
        }
    }

    /** Deletes a chat for me only (the other person keeps it). */
    suspend fun hideChat(chatId: String) {
        if (Demo.on) { DemoBackend.hideChat(chatId); return }
        Supa.rpc("hide_chat", JSONObject().put("p_chat_id", chatId))
    }

    suspend fun setPinned(chatId: String, pinned: Boolean) {
        if (Demo.on) return
        Supa.update("chats", JSONObject().put("is_pinned", pinned), "id" to "eq.$chatId")
    }

    // ================================================================ Contacts

    suspend fun contacts(): List<Contact> =
        if (Demo.on) DemoBackend.contacts() else Supa.select("contacts", "select" to "*", "owner_id" to "eq.${me()}", "order" to "name.asc").objects().map(Contact::from)

    suspend fun addContact(name: String, phone: String, email: String) {
        if (Demo.on) { DemoBackend.addContact(name, phone, email); return }
        val row = JSONObject().put("id", newId()).put("owner_id", me()).put("name", name.trim())
            .put("phone", phone.trim()).put("email", email.trim()).put("created_at", nowIso())
        Supa.insert("contacts", row)
    }

    /** QR add: the person's profile name, number and email; scanning the same code twice adds nothing. */
    suspend fun addContactByUserId(userId: String): Contact {
        if (Demo.on) return DemoBackend.contacts().firstOrNull { it.userId == userId.lowercase() } ?: throw UserFacingException("That QR code belongs to an account that no longer exists.")
        val me = me()
        val id = userId.lowercase()
        if (id == me) throw UserFacingException(t("That's your own QR code."))
        contacts().firstOrNull { it.userId == id }?.let { return it }
        // Not profile(id): without internet that also says "nobody", and the account does exist.
        val rows = Supa.select("profiles", "select" to "*", "id" to "eq.$id", "limit" to "1")
        if (rows.length() == 0) throw UserFacingException(t("That QR code belongs to an account that no longer exists."))
        val p = Profile.from(rows.getJSONObject(0))
        val row = JSONObject().put("id", newId()).put("owner_id", me).put("name", p.name).put("phone", p.phone)
            .put("email", p.email).put("created_at", nowIso()).put("contact_user_id", id)
        Supa.insert("contacts", row, onConflict = "owner_id,contact_user_id", ignoreDuplicates = true)
        return Contact(row.getString("id"), p.name, p.phone, p.email, id, p.photoUrl)
    }

    suspend fun deleteContact(id: String) {
        if (Demo.on) { DemoBackend.deleteContact(id); return }
        Supa.delete("contacts", "id" to "eq.$id")
    }

    // ================================================================ Calls (history)

    suspend fun calls(): List<CallRecord> {
        if (Demo.on) return DemoBackend.calls()
        val me = me()
        val rows = Supa.select(
            "calls", "select" to "id,caller_id,callee_id,is_video,status,created_at,answered_at,ended_at",
            "participants" to "cs.{$me}", "hidden_for" to "not.cs.{$me}",
            "order" to "created_at.desc", "limit" to "100",
        ).objects()
        val others = rows.map { r ->
            val caller = r.optString("caller_id").lowercase()
            if (caller == me) r.optString("callee_id").lowercase() else caller
        }
        val people = profiles(others)
        val contactNames = runCatching { contacts() }.getOrDefault(emptyList())
            .filter { it.userId != null }.associate { it.userId!! to it.name }
        return rows.mapIndexed { i, r ->
            val outgoing = r.optString("caller_id").lowercase() == me
            val other = others[i]
            val answered = parseTime(r.str("answered_at"))
            val ended = parseTime(r.str("ended_at"))
            val status = r.optString("status")
            val neverAnswered = answered == null && status != "initiated" && status != "ringing"
            val missed = !outgoing && (status == "missed" || neverAnswered)
            CallRecord(
                id = r.getString("id"),
                otherId = other,
                otherName = contactNames[other] ?: people[other]?.name ?: "Let Talk User",
                otherPhoto = people[other]?.photoUrl,
                video = r.optBoolean("is_video", false),
                direction = when { missed -> CallDirection.Missed; outgoing -> CallDirection.Outgoing; else -> CallDirection.Incoming },
                time = parseTime(r.str("created_at")) ?: Instant.now(),
                durationSec = if (answered != null && ended != null) maxOf(0, (ended.epochSecond - answered.epochSecond).toInt()) else 0,
            )
        }
    }

    suspend fun hideCall(callId: String) {
        if (Demo.on) { DemoBackend.hideCall(callId); return }
        Supa.rpc("hide_call", JSONObject().put("p_call_id", callId))
    }

    // ================================================================ Block / report

    /** True when the server answered, so [AppState.blocked] is the real list. */
    suspend fun refreshBlocks(): Boolean {
        if (Demo.on) return true
        val me = Supa.userId ?: return false
        return runCatching {
            AppState.blocked = Supa.select("blocks", "select" to "blocked_id", "blocker_id" to "eq.$me")
                .objects().map { it.getString("blocked_id").lowercase() }.toSet()
        }.isSuccess
    }

    suspend fun block(userId: String) {
        if (Demo.on) { AppState.blocked = AppState.blocked + userId.lowercase(); return }
        val me = me()
        val id = userId.lowercase()
        if (id == me) return
        Supa.insert("blocks", JSONObject().put("blocker_id", me).put("blocked_id", id), onConflict = "blocker_id,blocked_id", ignoreDuplicates = true)   // blocks has no UPDATE rule on the server
        AppState.blocked = AppState.blocked + id
    }

    suspend fun unblock(userId: String) {
        if (Demo.on) { AppState.blocked = AppState.blocked - userId.lowercase(); return }
        val id = userId.lowercase()
        Supa.delete("blocks", "blocker_id" to "eq.${me()}", "blocked_id" to "eq.$id")
        AppState.blocked = AppState.blocked - id
    }

    suspend fun report(userId: String, reason: String, details: String?, messageId: String? = null) {
        if (Demo.on) return
        val row = JSONObject().put("reporter_id", me()).put("reported_id", userId.lowercase()).put("reason", reason)
        if (!details.isNullOrBlank()) row.put("details", details)
        if (messageId != null) row.put("message_id", messageId)
        Supa.insert("reports", row)
    }

    // ================================================================ Translation (Edge Functions)

    data class Translation(val text: String, val detected: String?)

    /** POST translate { text, source, target, provider } — same as iOS Backend.translate. */
    suspend fun translate(text: String, source: String?, target: String): Translation {
        if (Demo.on) return DemoBackend.translate(text, target)
        val body = JSONObject().put("text", text).put("target", target)
        if (source != null) body.put("source", source)
        // The server lets OpenAI answer with 1,000 tokens at most and cuts the rest off without a word. Longer texts go the default way (Google).
        if (text.length <= 800) AppState.provider?.let { body.put("provider", it) }
        val r = Supa.function("translate", body)
        return Translation(r.optString("translatedText"), r.str("detectedLanguage"))
    }

    // ================================================================ Media

    const val MEDIA_SCHEME = "lettalk-media://"
    const val CHAT_FILES = "chat-files"
    const val CHAT_AUDIO = "chat-audio"
    const val PROFILE_PHOTOS = "profile-photos"

    private data class Signed(val url: String, val expires: Long)
    private val signedCache = ConcurrentHashMap<String, Signed>()

    /**
     * A URL the app can load for a photo/attachment. Private media ("lettalk-media://bucket/path")
     * gets a 1-hour signed URL, reused for 55 minutes; older plain links are returned as they are.
     */
    suspend fun mediaUrl(reference: String?): String? {
        if (reference.isNullOrBlank() || Demo.on) return null
        if (!reference.startsWith(MEDIA_SCHEME)) return reference
        signedCache[reference]?.let { if (it.expires > System.currentTimeMillis()) return it.url }
        val location = reference.removePrefix(MEDIA_SCHEME)
        val slash = location.indexOf('/')
        if (slash <= 0) return null
        val url = runCatching { Supa.signedUrl(location.substring(0, slash), location.substring(slash + 1)) }.getOrNull() ?: return null
        signedCache[reference] = Signed(url, System.currentTimeMillis() + 55 * 60 * 1000)
        return url
    }
}
