package com.upappllc.lettalk.call

import java.text.Normalizer
import java.util.Locale

/**
 * Which of my words were not sent yet.
 *
 * The recognizer hands over everything it heard since it started, up to a minute, and often changes an earlier word, a capital
 * or a comma. Comparing whole texts then sent that whole minute again: the other person heard it twice and it was paid for twice.
 * So compare word by word (desktop: webapp/src/core/calls/newWords.ts).
 *  - A change in the last few words goes out again from that word on, so the other person hears the right one.
 *  - A change further back does not: only what comes after the words already sent.
 */
object NewWords {
    /** A corrected word this close to the end is worth saying again. */
    private const val RECENT = 8

    private class Word(val key: String, val at: Int)

    fun of(sent: String, text: String): String {
        val a = words(sent)
        val b = words(text)
        val start = firstNew(a, b)
        return if (start < b.size) text.substring(b[start].at).trim() else ""
    }

    private fun firstNew(a: List<Word>, b: List<Word>): Int {
        var same = 0
        while (same < a.size && same < b.size && a[same].key == b[same].key) same++
        if (same == b.size || a.size - same <= RECENT) return same
        // The change is far back. Find the last three words that were sent (a correction can add or remove a word or two).
        for (shift in intArrayOf(0, 1, -1, 2, -2, 3, -3)) {
            val end = a.size + shift
            if (end in 3..b.size && (1..3).all { a[a.size - it].key == b[end - it].key }) return end
        }
        // Not there. Mostly the same words: still the same talk. Otherwise the recognizer began a new text by itself: all of it is new.
        val known = a.mapTo(HashSet()) { it.key }
        val sameTalk = b.count { it.key in known } * 2 >= minOf(a.size, b.size)
        return if (sameTalk) maxOf(same, a.size - RECENT) else 0
    }

    private fun words(text: String): List<Word> {
        val out = ArrayList<Word>()
        var from = -1
        fun close(end: Int) {
            if (from >= 0) add(out, text, from, end)
            from = -1
        }
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            val next = i + Character.charCount(c)
            when {
                Character.isWhitespace(c) || Character.isSpaceChar(c) -> close(i)
                noSpaces(c) -> { close(i); add(out, text, i, next) }
                from < 0 -> from = i
            }
            i = next
        }
        close(text.length)
        return out
    }

    private fun add(out: MutableList<Word>, text: String, from: Int, to: Int) {
        val key = Normalizer.normalize(text.substring(from, to), Normalizer.Form.NFC).lowercase(Locale.ROOT).filterNot(::isPunctuation)
        if (key.isNotEmpty()) out += Word(key, from)
    }

    /** Japanese and Chinese have no spaces: there every character counts as a word. */
    private fun noSpaces(c: Int) = when (Character.UnicodeScript.of(c)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
        else -> false
    }

    private fun isPunctuation(c: Char) = when (Character.getType(c).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
        else -> false
    }
}
