package com.upappllc.lettalk.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

/** Parses Postgres timestamps ("2026-12-20T17:00:04.174123+00:00") and ISO instants. */
fun parseTime(raw: String?): Instant? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(raw) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(raw.replace(" ", "T")).toInstant() }.getOrNull()
}

fun nowIso(): String = Supa.serverNow().toString()   // right even when the phone's clock is wrong

fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }

/** A Let Talk account (profiles row). */
data class Profile(
    val id: String,
    val email: String,
    val name: String,
    val phone: String,
    val photoUrl: String? = null,
    val isOnline: Boolean = false,
    val gender: String? = null,
    val voiceId: String? = null,
    val language: String? = null,
) {
    /** The voice others hear for this user ("male-1"…"female-8"), like iOS `effectiveVoiceId`. */
    val effectiveVoiceId: String? get() = voiceId ?: gender?.let { "$it-1" }

    companion object {
        fun from(o: JSONObject) = Profile(
            id = o.getString("id"),
            email = o.optString("email"),
            name = o.str("name") ?: "User",
            phone = o.str("phone") ?: "",
            photoUrl = o.str("photo_url"),
            isOnline = o.optBoolean("is_online", false),
            gender = o.str("gender"),
            voiceId = o.str("voice_id"),
            language = o.str("language"),
        )
    }
}

/** A saved contact (contacts row). `userId` is the Let Talk account it belongs to, if known. */
data class Contact(
    val id: String,
    val name: String,
    val number: String,
    val email: String = "",
    val userId: String? = null,
    val photoUrl: String? = null,
    val online: Boolean = false,
) {
    companion object {
        fun from(o: JSONObject) = Contact(
            id = o.getString("id"),
            name = o.str("name") ?: "",
            number = o.str("phone") ?: "",
            email = o.str("email") ?: "",
            userId = o.str("contact_user_id")?.lowercase(),
            photoUrl = o.str("image_url"),
            online = o.optBoolean("is_online", false),
        )
    }
}

data class Attachment(val id: String, val url: String, val type: String, val size: Int, val name: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("url", url).put("type", type).put("size", size).put("name", name)

    companion object {
        fun from(o: JSONObject) = Attachment(
            o.optString("id"), o.optString("url"), o.optString("type", "image"), o.optInt("size"), o.optString("name")
        )
    }
}

/** A chat message (messages row). Only the sender's original text is stored; metadata["lang"] is their language. */
data class ChatMessage(
    val id: String,
    val chatId: String,
    val senderId: String,
    val receiverId: String,
    val content: String,
    val type: String,
    val status: String,
    val timestamp: Instant,
    val metadata: Map<String, String> = emptyMap(),
    val attachments: List<Attachment> = emptyList(),
    val readAt: Instant? = null,
) {
    val lang: String? get() = metadata["lang"]

    companion object {
        fun from(o: JSONObject): ChatMessage {
            // iOS writes metadata/attachments as JSON *strings* inside the jsonb column; accept both.
            val meta = mutableMapOf<String, String>()
            when (val m = o.opt("metadata")) {
                is JSONObject -> m.keys().forEach { k -> meta[k] = m.optString(k) }
                is String -> runCatching { JSONObject(m) }.getOrNull()?.let { j -> j.keys().forEach { k -> meta[k] = j.optString(k) } }
            }
            val atts = when (val a = o.opt("attachments")) {
                is JSONArray -> a.objects().map(Attachment::from)
                is String -> runCatching { JSONArray(a).objects().map(Attachment::from) }.getOrDefault(emptyList())
                else -> emptyList()
            }
            val readAt = parseTime(o.str("read_at"))
            return ChatMessage(
                id = o.getString("id"),
                chatId = o.optString("chat_id"),
                senderId = o.optString("sender_id").lowercase(),
                receiverId = o.optString("receiver_id").lowercase(),
                content = o.optString("content"),
                type = o.optString("type", "text"),
                status = if (readAt != null) "read" else o.optString("status", "sent"),
                timestamp = parseTime(o.str("timestamp")) ?: Instant.now(),
                metadata = meta,
                attachments = atts,
                readAt = readAt,
            )
        }
    }
}

/** One row of the Chats list. */
data class ChatSummary(
    val id: String,
    val participants: List<String>,
    val otherId: String,
    val otherName: String,
    val otherPhoto: String?,
    val otherOnline: Boolean,
    val lastContent: String?,
    val lastSenderId: String?,
    val lastType: String?,
    val lastTime: Instant?,
    val isPinned: Boolean,
    val unread: Int,
)

enum class CallDirection { Outgoing, Incoming, Missed }

/** One row of the Calls tab. */
data class CallRecord(
    val id: String,
    val otherId: String,
    val otherName: String,
    val otherPhoto: String?,
    val video: Boolean,
    val direction: CallDirection,
    val time: Instant,
    val durationSec: Int,
)

data class Language(val code: String, val name: String, val native: String, val locale: String)

object Languages {
    /** The 12 languages of the iPhone app (LiveLanguage.all), same speech locales. */
    val all = listOf(
        Language("en", "English", "English", "en-US"),
        Language("es", "Spanish", "Español", "es-ES"),
        Language("fr", "French", "Français", "fr-FR"),
        Language("de", "German", "Deutsch", "de-DE"),
        Language("it", "Italian", "Italiano", "it-IT"),
        Language("pt", "Portuguese", "Português", "pt-BR"),
        Language("ru", "Russian", "Русский", "ru-RU"),
        Language("ja", "Japanese", "日本語", "ja-JP"),
        Language("ko", "Korean", "한국어", "ko-KR"),
        Language("zh", "Chinese", "中文", "zh-CN"),
        Language("ar", "Arabic", "العربية", "ar-SA"),
        Language("hi", "Hindi", "हिन्दी", "hi-IN"),
    )

    fun named(code: String?): Language? = code?.let { c -> all.firstOrNull { it.code == c.take(2).lowercase() } }
}

object AreaCodes {
    /** Same list as the iPhone number picker (PhoneVerificationView.stateAreaCodes). */
    val byState: Map<String, List<String>> = sortedMapOf(
        "Alabama" to listOf("205", "251", "256", "334", "938"),
        "Alaska" to listOf("907"),
        "Arizona" to listOf("480", "520", "602", "623", "928"),
        "Arkansas" to listOf("479", "501", "870"),
        "California" to listOf("209", "213", "310", "323", "408", "415", "424", "442", "510", "530", "559", "562", "619", "626", "650", "657", "661", "669", "707", "714", "747", "760", "805", "818", "831", "858", "909", "916", "925", "949", "951"),
        "Colorado" to listOf("303", "719", "720", "970"),
        "Connecticut" to listOf("203", "475", "860", "959"),
        "Delaware" to listOf("302"),
        "Florida" to listOf("239", "305", "321", "352", "386", "407", "561", "727", "754", "772", "786", "813", "850", "863", "904", "941", "954"),
        "Georgia" to listOf("229", "404", "470", "478", "678", "706", "762", "770", "912"),
        "Hawaii" to listOf("808"),
        "Idaho" to listOf("208", "986"),
        "Illinois" to listOf("217", "224", "309", "312", "331", "618", "630", "708", "773", "779", "815", "847", "872"),
        "Indiana" to listOf("219", "260", "317", "463", "574", "765", "812", "930"),
        "Iowa" to listOf("319", "515", "563", "641", "712"),
        "Kansas" to listOf("316", "620", "785", "913"),
        "Kentucky" to listOf("270", "364", "502", "606", "859"),
        "Louisiana" to listOf("225", "318", "337", "504", "985"),
        "Maine" to listOf("207"),
        "Maryland" to listOf("240", "301", "410", "443", "667"),
        "Massachusetts" to listOf("339", "351", "413", "508", "617", "774", "781", "857", "978"),
        "Michigan" to listOf("231", "248", "269", "313", "517", "586", "616", "734", "810", "906", "947", "989"),
        "Minnesota" to listOf("218", "320", "507", "612", "651", "763", "952"),
        "Mississippi" to listOf("228", "601", "662", "769"),
        "Missouri" to listOf("314", "417", "573", "636", "660", "816"),
        "Montana" to listOf("406"),
        "Nebraska" to listOf("308", "402", "531"),
        "Nevada" to listOf("702", "725", "775"),
        "New Hampshire" to listOf("603"),
        "New Jersey" to listOf("201", "551", "609", "732", "848", "856", "862", "908", "973"),
        "New Mexico" to listOf("505", "575"),
        "New York" to listOf("212", "315", "332", "347", "516", "518", "585", "607", "631", "646", "680", "716", "718", "845", "914", "917", "929", "934"),
        "North Carolina" to listOf("252", "336", "704", "828", "910", "919", "980", "984"),
        "North Dakota" to listOf("701"),
        "Ohio" to listOf("216", "220", "234", "330", "380", "419", "440", "513", "567", "614", "740", "937"),
        "Oklahoma" to listOf("405", "539", "580", "918"),
        "Oregon" to listOf("458", "503", "541", "971"),
        "Pennsylvania" to listOf("215", "267", "272", "412", "484", "570", "610", "717", "724", "814", "878"),
        "Rhode Island" to listOf("401"),
        "South Carolina" to listOf("803", "843", "864"),
        "South Dakota" to listOf("605"),
        "Tennessee" to listOf("423", "615", "629", "731", "865", "901", "931"),
        "Texas" to listOf("210", "214", "254", "281", "325", "346", "361", "409", "430", "432", "469", "512", "682", "713", "737", "806", "817", "830", "832", "903", "915", "936", "940", "956", "972", "979"),
        "Utah" to listOf("385", "435", "801"),
        "Vermont" to listOf("802"),
        "Virginia" to listOf("276", "434", "540", "571", "703", "757", "804"),
        "Washington" to listOf("206", "253", "360", "425", "509", "564"),
        "West Virginia" to listOf("304", "681"),
        "Wisconsin" to listOf("262", "414", "534", "608", "715", "920"),
        "Wyoming" to listOf("307"),
    )
}
