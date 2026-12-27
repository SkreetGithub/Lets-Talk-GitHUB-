package com.upappllc.lettalk.data

import org.json.JSONObject

/** A "location" message: `latitude,longitude`, as the iPhone writes and reads it. Null when it isn't a place on Earth. */
data class SharedPlace(val latitude: Double, val longitude: Double) {
    val content: String get() = "$latitude,$longitude"

    companion object {
        fun from(content: String): SharedPlace? {
            val parts = content.split(",")
            if (parts.size != 2) return null
            val lat = parts[0].trim().toDoubleOrNull() ?: return null
            val lng = parts[1].trim().toDoubleOrNull() ?: return null
            return if (lat in -90.0..90.0 && lng in -180.0..180.0) SharedPlace(lat, lng) else null   // also refuses NaN
        }
    }
}

/**
 * A "contact" message: the iPhone's `Contact` as JSON. The iPhone refuses to show it unless id, name, phone and
 * email are all there as text (Contact.swift, init(from:)), so they are always written, even empty.
 */
object SharedContact {
    fun toContent(c: Contact): String = JSONObject()
        .put("id", c.id).put("name", c.name).put("phone", c.number).put("email", c.email).put("isOnline", false)
        .putOpt("userId", c.userId).toString()

    fun from(content: String): Contact? = runCatching {
        val o = JSONObject(content)
        Contact(o.optString("id"), o.str("name") ?: "", o.str("phone") ?: "", o.str("email") ?: "", o.str("userId")?.lowercase())
    }.getOrNull()?.takeIf { it.name.isNotBlank() || it.number.isNotBlank() }
}

/** What the chat list and notifications say for a message that isn't text (English key for `t`), or null for text. */
fun messageLabel(type: String?): String? = when (type) {
    "image" -> "Photo"
    "video" -> "Video"
    "audio" -> "Voice Message"
    "file" -> "Document"
    "location" -> "Location"
    "contact" -> "Contact"
    else -> null
}
