package com.upappllc.lettalk.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The iPhone's export file (Data & Storage), so a file made on one kind of phone can be read on the other. */
object TranslationFile {
    const val MAX_BYTES = 5 * 1024 * 1024

    fun write(history: List<Translated>): String = JSONObject().put("translations", JSONArray(history.map {
        JSONObject().put("id", it.id).put("sourceText", it.source).put("translatedText", it.result)
            .put("sourceLanguage", it.from).put("targetLanguage", it.to)
            // Whole seconds: the iPhone can't read a time with fractions.
            .put("timestamp", Instant.ofEpochMilli(it.at).truncatedTo(ChronoUnit.SECONDS).toString())
    })).toString(2)

    /** Null when it isn't such a file. Entries that are damaged, or in a language Let Talk for Android doesn't have, are left out. */
    fun read(text: String): List<Translated>? {
        val rows = runCatching { JSONObject(text).getJSONArray("translations") }.getOrNull() ?: return null
        return (0 until rows.length()).mapNotNull { i ->
            val o = rows.optJSONObject(i) ?: return@mapNotNull null
            val source = o.str("sourceText")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val result = o.str("translatedText")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val from = Languages.named(o.str("sourceLanguage"))?.code ?: return@mapNotNull null
            val to = Languages.named(o.str("targetLanguage"))?.code ?: return@mapNotNull null
            val at = runCatching { Instant.parse(o.getString("timestamp")).toEpochMilli() }.getOrNull() ?: System.currentTimeMillis()
            Translated(java.util.UUID.randomUUID().toString(), source, result, from, to, at)
        }
    }
}
