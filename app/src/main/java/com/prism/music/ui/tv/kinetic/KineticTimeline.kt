// Adapted from Dot-Play kineticWords.ts, interlude.ts, fisheye.ts and songMood.ts (0c73d0cf).
// Copyright (c) 2026 Ansh Bhatt. MIT license, see the Dot-Play notice in assets/licenses.
package com.prism.music.ui.tv.kinetic

import com.prism.music.data.lyrics.LyricLine
import kotlin.math.min

enum class KineticStyle { AUTO, EDIT, LENS, DUST, TYPEWRITER, FADE, CASCADE }
enum class KineticMood { HIPHOP, ROMANTIC, ROCK, POP, ELECTRONIC, INDIE, DESI, SUFI }

fun KineticMood.autoStyle(): KineticStyle = when (this) {
    KineticMood.HIPHOP, KineticMood.ROCK, KineticMood.SUFI -> KineticStyle.EDIT
    KineticMood.ROMANTIC -> KineticStyle.FADE
    KineticMood.INDIE -> KineticStyle.TYPEWRITER
    KineticMood.POP, KineticMood.ELECTRONIC, KineticMood.DESI -> KineticStyle.LENS
}

fun KineticMood.amount(lively: Boolean): Float {
    val base = when (this) {
        KineticMood.HIPHOP -> 0.8f
        KineticMood.ROMANTIC -> 0.35f
        KineticMood.ROCK -> 0.7f
        KineticMood.POP, KineticMood.ELECTRONIC -> 0.6f
        KineticMood.INDIE -> 0.3f
        KineticMood.DESI -> 0.55f
        KineticMood.SUFI -> 0.2f
    }
    return if (lively) min(1f, base * 1.6f) else base
}

// Order is significant. For instance "indie rock" is Rock, "dream pop" is Indie.
private val genres = listOf(
    KineticMood.HIPHOP to Regex("""hip hop|hip-hop|hiphop|\brap\b|trap|drill|grime|gangsta"""),
    KineticMood.SUFI to Regex("sufi|qawwali|devotional|bhajan|ghazal|kirtan|gurbani"),
    KineticMood.ROCK to Regex("""rock|metal|punk|grunge|\bemo\b|hardcore"""),
    KineticMood.ELECTRONIC to Regex("""electro|\bedm\b|house|techno|trance|dubstep|drum and bass|dnb|synthwave|future bass"""),
    KineticMood.ROMANTIC to Regex("romantic|love|ballad|soul|r&b|rnb|rhythm and blues|slow jam|jazz"),
    KineticMood.INDIE to Regex("indie|folk|acoustic|lo-fi|lofi|singer-songwriter|singer/songwriter|alternative|chill|ambient|dream pop|bedroom pop"),
    KineticMood.DESI to Regex("bollywood|filmi|hindi|punjabi|bhangra|desi|indian|tamil|telugu|malayalam|kannada|marathi|bengali|gujarati"),
    KineticMood.POP to Regex("pop|dance|latin|reggaeton"),
)

fun detectMood(words: List<KWord>, genre: String?): KineticMood {
    val tag = genre?.lowercase()
    if (!tag.isNullOrBlank()) genres.firstOrNull { it.second.containsMatchIn(tag) }?.let { return it.first }
    if (words.isEmpty()) return KineticMood.POP
    // The nine major Indic script blocks from Devanagari through Malayalam.
    if (words.count { w -> w.text.any { it in '\u0900'..'\u0d7f' } } * 2 > words.size) return KineticMood.DESI
    val span = words.last().endMs - words.first().startMs
    if (span <= 0) return KineticMood.POP
    val rate = 1000.0 * words.size / span
    return when {
        rate >= 2.8 -> KineticMood.HIPHOP
        rate < 1.3 -> KineticMood.ROMANTIC
        else -> KineticMood.POP
    }
}

data class KWord(
    val text: String, val startMs: Long, val endMs: Long, val line: Int,
    val first: Boolean = false, val last: Boolean = false,
) {
    fun progress(timeMs: Long): Float =
        ((timeMs - startMs).toFloat() / (endMs - startMs).coerceAtLeast(50L)).coerceIn(0f, 1f)
}

/** All indices point back to Prism lines. Only the display timeline is sorted and split. */
class KTimeline internal constructor(val words: List<KWord>, val lineOnly: Boolean, private val mood: KineticMood?) {
    // Auto first inspects the words to choose a mood. Delay motion planning until that
    // decision, then finish it on the same worker before publishing the timeline.
    private val track by if (mood == null) lazy { KMotionTrack(words, null) } else lazyOf(KMotionTrack(words, mood))
    val cards: List<KCard> get() = track.cards
    val motion: List<KMotion> get() = track.motion
    val accent: FloatArray get() = track.accent
    fun withMood(mood: KineticMood): KTimeline = if (mood == this.mood) this else KTimeline(words, lineOnly, mood)

    private val ranges = Array(words.size) { IntRange.EMPTY }
    private val groups = Array(words.size) { IntRange.EMPTY }

    init {
        var start = 0
        while (start < words.size) {
            var end = start + 1
            while (end < words.size && words[end].line == words[start].line) end++
            val line = start until end
            for (i in line step 3) {
                val group = i until min(i + 3, end)
                for (j in group) {
                    ranges[j] = line
                    groups[j] = group
                }
            }
            start = end
        }
    }

    fun lineRange(word: Int): IntRange = ranges.getOrNull(word) ?: IntRange.EMPTY
    fun group(word: Int): IntRange = groups.getOrNull(word) ?: IntRange.EMPTY
    fun cardIndex(word: Int): Int = track.cardOf.getOrElse(word) { -1 }
    fun active(timeMs: Long): Int = indexAt(timeMs, false)
    fun leadIndex(timeMs: Long): Int = indexAt(timeMs, true)
    fun camera(timeMs: Long, amount: Float = 1f): KCamera = track.camera(timeMs, active(timeMs), amount)
    fun wordHit(timeMs: Long): Float = track.wordHit(timeMs, active(timeMs))

    // Last onset <= time, including simultaneous cues. Lead never exceeds half the previous gap.
    private fun indexAt(timeMs: Long, early: Boolean): Int {
        var lo = -1
        var hi = words.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            val lead = if (early) motion[mid].leadMs else 0L
            if (words[mid].startMs - lead <= timeMs) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Both interludes return -1 outside their visible interval and retire 400 ms before vocals. */
    fun introProgress(timeMs: Long): Float {
        val first = words.firstOrNull()?.startMs ?: return -1f
        if (first < 2000L || timeMs >= first - 400L) return -1f
        return timeMs.coerceAtLeast(0L).toFloat() / (first - 400L)
    }

    fun breakProgress(timeMs: Long): Float {
        val i = active(timeMs)
        if (i < 0 || i >= words.lastIndex) return -1f
        val gap = words[i + 1].startMs - words[i].endMs
        val elapsed = timeMs - words[i].endMs
        if (gap < 3000L || elapsed < 600L || elapsed >= gap - 400L) return -1f
        return (elapsed - 600L).toFloat() / (gap - 1000L)
    }
}

private fun LyricLine.sung() = !isGap && text.any { !it.isWhitespace() && it !in "♪♫♩♬" }
private val spaces = Regex("""\s+""")

fun buildTimeline(lines: List<LyricLine>, mood: KineticMood? = null): KTimeline {
    val lineOnly = lines.none { it.sung() && it.words.any { w -> w.text.isNotBlank() } }
    val result = ArrayList<KWord>()
    for ((index, line) in lines.withIndex()) {
        if (!line.sung()) continue
        val start = line.timeMs
        val end = if (line.endMs > start) line.endMs else start + 2000L
        val begin = result.size
        if (!lineOnly && line.words.isNotEmpty()) {
            // Providers can put the space before or after the syllable. Without explicit
            // boundaries each timed piece stays distinct (particularly important for CJK).
            val first = line.words.indexOfFirst { it.text.isNotBlank() }
            val last = line.words.indexOfLast { it.text.isNotBlank() }
            val marked = (first until last).any { i ->
                line.words[i].text.lastOrNull()?.isWhitespace() == true ||
                    line.words[i + 1].text.firstOrNull()?.isWhitespace() == true
            }
            var boundary = true
            for (w in line.words) {
                val text = w.text.trim()
                if (text.isEmpty()) {
                    boundary = boundary || w.text.isNotEmpty()
                    continue
                }
                val stop = if (w.endMs > w.startMs) w.endMs else w.startMs + 300L
                if (marked && !boundary && !w.text.first().isWhitespace()) {
                    val prev = result.last()
                    result[result.lastIndex] = prev.copy(text = prev.text + text, endMs = maxOf(stop, prev.endMs))
                } else {
                    result.add(KWord(text, w.startMs, stop, index, first = result.size == begin))
                }
                boundary = w.text.last().isWhitespace()
            }
            if (result.size > begin) {
                result[result.lastIndex] = result.last().copy(last = true)
                continue
            }
        }
        val text = line.text.trim()
        val tokens = text.split(spaces)
        if (lineOnly) {
            val rows = balancedRows(tokens, if (text.length <= 18) 1 else if (text.length <= 36) 2 else 3)
            for ((k, row) in rows.withIndex()) {
                val at = min(start + k * 60L, end - 1L)
                result.add(KWord(row, at, end, index, k == 0, k == rows.lastIndex))
            }
        } else {
            // Only fill gaps in mixed tracks. Never invent word timing for a whole LRC song.
            fun at(i: Int) = start + (end - start) * i / tokens.size
            for ((k, token) in tokens.withIndex()) {
                result.add(KWord(token, at(k), at(k + 1), index, k == 0, k == tokens.lastIndex))
            }
        }
    }
    result.sortBy { it.startMs }
    return KTimeline(result, lineOnly, mood)
}

// Minimize longest row, then spread. For a fixed first split, the best second split is
// adjacent to the remaining text's midpoint. Avoid a quadratic search on malformed long lines.
private fun balancedRows(tokens: List<String>, count: Int): List<String> {
    val rows = min(tokens.size, count)
    if (rows == 1) return listOf(tokens.joinToString(" "))
    val prefix = IntArray(tokens.size + 1)
    for (i in tokens.indices) prefix[i + 1] = prefix[i] + tokens[i].length + 1
    var best = Long.MAX_VALUE
    var first = 1
    var second = tokens.size
    fun score(i: Int, j: Int) {
        val a = prefix[i] - 1L
        val b = prefix[j] - prefix[i] - 1L
        val c = if (rows == 3) prefix.last() - prefix[j] - 1L else 0L
        val value = maxOf(a, b, c) * 10000L + a * a + b * b + c * c
        if (value < best) {
            best = value
            first = i
            second = j
        }
    }
    var mid = 2
    for (i in 1..tokens.size - rows + 1) {
        if (rows == 2) score(i, tokens.size) else {
            mid = maxOf(i + 1, mid)
            while (mid < tokens.size - 1 && prefix[mid] - prefix[i] < prefix.last() - prefix[mid]) mid++
            if (mid > i + 1) score(i, mid - 1)
            score(i, mid)
        }
    }
    val result = mutableListOf(tokens.subList(0, first).joinToString(" "), tokens.subList(first, second).joinToString(" "))
    if (rows == 3) result.add(tokens.subList(second, tokens.size).joinToString(" "))
    return result
}
