package com.upappllc.lettalk.data

import org.json.JSONObject

/**
 * profiles.settings is shared with the iPhone app, and the iPhone reads it all or nothing: one missing name and it ignores
 * everything (Swift's Codable, SettingsManager.swift `AppSettings`), then writes its own over it. So whatever Android saves
 * is always complete. Only what is missing is filled in, with the iPhone's own starting values.
 */
object IphoneSettings {
    fun complete(settings: JSONObject): JSONObject {
        fill(settings, JSONObject(DEFAULTS).put("language", AppState.language).put("lastUpdated", nowIso()))
        return settings
    }

    private fun fill(into: JSONObject, from: JSONObject) {
        for (key in from.keys()) {
            val wanted = from.get(key)
            if (wanted is JSONObject) fill(into.optJSONObject(key) ?: JSONObject().also { into.put(key, it) }, wanted)
            else if (into.isNull(key)) into.put(key, wanted)
        }
    }

    private const val DEFAULTS = """{
        "theme":"system","sourceLanguage":"auto","targetLanguage":"es",
        "notifications":{"messages":true,"calls":true,"translations":true,"push":true},
        "privacy":{"showOnlineStatus":true,"allowCalls":true,"allowMessages":true,"shareLocation":false},
        "audio":{"volume":0.8,"ringtone":"default","vibration":true,"speakerMode":false},
        "video":{"quality":"high","autoStart":false,"mirrorFrontCamera":true},
        "translation":{"autoTranslate":true,"provider":"openAI","voiceEnabled":true,"confidence":0.8},
        "chatBubbles":{"sentColor":"blue","receivedColor":"green","cornerRadius":16,"fontSize":16},
        "callInterface":{"background":"dark","buttonColor":"blue","textColor":"white","showWaveform":true}
    }"""
}
