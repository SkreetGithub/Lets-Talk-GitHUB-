package com.upappllc.lettalk.call

import com.upappllc.lettalk.data.AppState

/**
 * Settings › Audio & Video › Video Quality, with the iPhone's names. The camera takes the size it has that is closest.
 * Used from the next time the camera starts. Group calls set their own size (docs/GROUP_CALLS_SPEC.md).
 */
enum class VideoQuality(val id: String, val title: String, val width: Int, val height: Int) {
    Low("low", "Low (240p)", 320, 240),
    Medium("medium", "Medium (480p)", 640, 480),
    High("high", "High (720p)", 1280, 720),
    Ultra("ultra", "Ultra (1080p)", 1920, 1080);

    companion object {
        val current: VideoQuality get() = entries.firstOrNull { it.id == AppState.videoQuality } ?: High
    }
}
