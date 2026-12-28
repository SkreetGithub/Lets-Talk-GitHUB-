package com.upappllc.lettalk.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Forest
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.WbTwilight
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.upappllc.lettalk.data.AppState

/**
 * Settings › Appearance: the iPhone's ten themes, with its names (`id` is what is saved with the account).
 * The iPhone's own accent colors are too pale for white letters; `solid` is a darker shade of the same color
 * (white letters on it), `onDark` a light one for buttons and links on the dark screens.
 */
enum class AppTheme(
    val id: String, val title: String, val dark: Boolean?, val solid: Color, val onDark: Color, val swatch: List<Color>, val icon: ImageVector,
) {
    Light("light", "Light", false, LT.Blue, LT.BlueOnDark, listOf(Color(0xFFFFB300), Color(0xFFE08A00)), Icons.Filled.LightMode),
    Dark("dark", "Dark", true, LT.Blue, LT.BlueOnDark, listOf(Color(0xFF48484A), Color(0xFF1C1C1E)), Icons.Filled.DarkMode),
    System("system", "System", null, LT.Blue, LT.BlueOnDark, listOf(Color(0xFF8E8E93), Color(0xFF636366)), Icons.Filled.Settings),
    Ocean("ocean", "Ocean", null, Color(0xFF007A8C), Color(0xFF40C8E0), listOf(Color(0xFF007AFF), Color(0xFF30B0C7)), Icons.Filled.WaterDrop),
    Sunset("sunset", "Sunset", null, Color(0xFFB85000), Color(0xFFFF9F0A), listOf(Color(0xFFFF9500), Color(0xFFFF2D55), Color(0xFFAF52DE)), Icons.Filled.WbTwilight),
    Forest("forest", "Forest", null, Color(0xFF1B7A34), Color(0xFF30D158), listOf(Color(0xFF34C759), Color(0xFF1B7A34)), Icons.Filled.Forest),
    Lavender("lavender", "Lavender", null, Color(0xFF9333C4), Color(0xFFD29BFF), listOf(Color(0xFFAF52DE), Color(0xFFFF6FA0)), Icons.Filled.AutoAwesome),
    Fire("fire", "Fire", null, Color(0xFFCF2A1E), Color(0xFFFF7A70), listOf(Color(0xFFFF3B30), Color(0xFFFF9500)), Icons.Filled.LocalFireDepartment),
    Arctic("arctic", "Arctic", false, Color(0xFF0B769B), Color(0xFF64D2FF), listOf(Color(0xFF5AC8FA), Color(0xFF0B769B)), Icons.Filled.AcUnit),
    Cosmic("cosmic", "Cosmic", true, Color(0xFF5856D6), Color(0xFFA5A3FF), listOf(Color(0xFFAF52DE), Color(0xFF3634A3)), Icons.Filled.Star);

    /** A color theme also changes buttons, switches and the tab bar. */
    val colored: Boolean get() = this != Light && this != Dark && this != System

    companion object {
        fun named(id: String?): AppTheme? = entries.firstOrNull { it.id == id }
        val current: AppTheme get() = named(AppState.theme) ?: System
    }
}

/** Dark screens now? The chosen theme decides; System (and the colors that work both ways) follow the phone. */
@Composable
fun appIsDark(): Boolean = AppTheme.current.dark ?: isSystemInDarkTheme()
