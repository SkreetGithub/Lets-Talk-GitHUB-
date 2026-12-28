package com.upappllc.lettalk.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import com.upappllc.lettalk.data.AppState

/**
 * Settings › Appearance › Chat & Call Style, with the iPhone's names (`id` is what is saved with the account).
 * The colors are darker shades than the iPhone's, because white letters stand on them.
 */
enum class BubbleColor(val id: String, val title: String, val color: Color) {
    Blue("blue", "Blue", Color(0xFF1E6AE1)),
    Green("green", "Green", Color(0xFF1B7A34)),
    Purple("purple", "Purple", Color(0xFF9333C4)),
    Orange("orange", "Orange", Color(0xFFB85000)),
    Red("red", "Red", Color(0xFFCF2A1E)),
    Pink("pink", "Pink", Color(0xFFC2255C)),
    Teal("teal", "Teal", Color(0xFF007A8C)),
    Indigo("indigo", "Indigo", Color(0xFF5856D6));

    companion object {
        fun named(id: String?): BubbleColor? = entries.firstOrNull { it.id == id }
        val current: BubbleColor get() = named(AppState.bubbleColor) ?: Blue
    }
}

/** Behind a voice call. "Light" is a middle gray, like on the iPhone: the letters and buttons on it are white. */
enum class CallBackground(val id: String, val title: String, val color: Color) {
    Dark("dark", "Dark", Color(0xFF16161D)),
    Light("light", "Light", Color(0xFF595959)),
    Blue("blue", "Blue", BubbleColor.Blue.color),
    Purple("purple", "Purple", BubbleColor.Purple.color),
    Green("green", "Green", BubbleColor.Green.color),
    Red("red", "Red", BubbleColor.Red.color),
    Orange("orange", "Orange", BubbleColor.Orange.color),
    Pink("pink", "Pink", BubbleColor.Pink.color),
    Teal("teal", "Teal", BubbleColor.Teal.color),
    Indigo("indigo", "Indigo", BubbleColor.Indigo.color),
    Mint("mint", "Mint", Color(0xFF00796B)),
    Yellow("yellow", "Yellow", Color(0xFF8A6500)),
    Gray("gray", "Gray", Color(0xFF5C5C61));

    val brush: Brush get() = if (this == Dark) LT.CallGradient else SolidColor(color)

    companion object {
        fun named(id: String?): CallBackground? = entries.firstOrNull { it.id == id }
        val current: CallBackground get() = named(AppState.callBackground) ?: Dark
    }
}
