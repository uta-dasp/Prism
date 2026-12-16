// Adapted from Dot-Play kineticMotion.ts and songMood.ts (0c73d0cf).
// Copyright (c) 2026 Ansh Bhatt. MIT license, see the Dot-Play notice in assets/licenses.
package com.prism.music.ui.tv.kinetic

import com.prism.music.ui.tv.kinetic.KEntrance.*
import com.prism.music.ui.tv.kinetic.KLayout.*
import com.prism.music.ui.tv.kinetic.KMove.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sign
import kotlin.math.sin

enum class KEntrance { CUT, SLAM, PUNCH, RISE, SNAP, SOFT, DROP, ZOOM, SKEW, FLIP, STRETCH }
enum class KLayout { STACK, HERO, LADDER, STAIR, SPLIT, SIDE }
enum class KMove { SWAY, PUSH, PULL, RISE, DUTCH }
enum class KTier { HERO, MAIN, SMALL }

data class KRow(val from: Int, val to: Int, val chars: Float, val tier: KTier, val heavy: Boolean)

/** All indices are inclusive. Align and shift run from 0 (left/top) to 2 (right/bottom). */
data class KCard(
    val from: Int, val to: Int, val startMs: Long, val endMs: Long,
    val layout: KLayout, val move: KMove, val align: Int, val shift: Int, val tilt: Boolean,
    val hero: Int, val ghost: Int, val whip: Boolean, val rows: List<KRow>,
)

data class KMotion(val entrance: KEntrance, val durMs: Long, val leadMs: Long, val dir: Int, val holdMs: Long)

data class KCamera(
    val x: Float = 0f, val y: Float = 0f, val tilt: Float = 0f, val roll: Float = 0f, val scale: Float = 1f,
)

// FNV-1a over UTF-16 code units, interpreted as unsigned for the reference layout selection.
fun hash32(i: Int, text: String): Long {
    var h = 0x811c9dc5.toInt() xor i
    for (ch in text) h = (h xor ch.code) * 0x01000193
    return h.toLong() and 0xffffffffL
}

private val fillers = "the a an and or but i to of in on at it is my me you we so oh la na yeah uh im i'm ka ki ke ko se hai ho toh bhi".split(" ").toSet()
private val nonWord = Regex("""[^\p{L}\p{N}\p{M}']""")
private val letter = Regex("""[\p{L}\p{N}\p{M}]""")
private val wide = Regex("""[\u1100-\u11ff\u2e80-\ua4cf\uac00-\ud7af\uf900-\ufaff\ufe30-\ufe4f\uff00-\uff60\uffe0-\uffe6]""")

fun letterCount(text: String): Int = letter.findAll(text).count()

fun isFiller(text: String): Boolean = letterCount(text) <= 2 || text.lowercase().replace(nonWord, "") in fillers

fun glyphUnits(text: String): Float = text.codePointCount(0, text.length) + 0.55f * wide.findAll(text).count()

private val presets = mapOf(
    KineticMood.HIPHOP to listOf(CUT, SLAM, STRETCH, ZOOM, DROP),
    KineticMood.ROMANTIC to listOf(SOFT, KEntrance.RISE, FLIP),
    KineticMood.ROCK to listOf(SLAM, PUNCH, DROP, SKEW, CUT),
    KineticMood.POP to listOf(PUNCH, KEntrance.RISE, ZOOM, DROP, FLIP),
    KineticMood.ELECTRONIC to listOf(CUT, STRETCH, SKEW, ZOOM),
    KineticMood.INDIE to listOf(SOFT, KEntrance.RISE, CUT),
    KineticMood.DESI to listOf(PUNCH, KEntrance.RISE, ZOOM, DROP, SLAM),
    KineticMood.SUFI to listOf(SOFT, KEntrance.RISE),
)

private val layouts = mapOf(
    KineticMood.HIPHOP to setOf(HERO, SIDE, STACK),
    KineticMood.ROMANTIC to setOf(STACK),
    KineticMood.ROCK to setOf(HERO, STAIR, STACK),
    KineticMood.ELECTRONIC to setOf(SPLIT, STAIR, STACK),
    KineticMood.INDIE to setOf(LADDER, STACK),
    KineticMood.SUFI to setOf(STACK),
)

private fun DoubleArray.median(size: Int = this.size): Double {
    if (size == 0) return 0.0
    sort(0, size)
    return (this[size / 2] + this[(size - 1) / 2]) / 2.0
}

private fun smooth(u: Double) = u * u * (3 - 2 * u)
private const val IDLE = 0.25 // half-turns per second
private const val RAMP = 0.75

/** Integrate the changing swing velocity. Gaps longer than 1.5 seconds coast at idle in the middle. */
private fun sweep(v0: Double, v1: Double, gap: Double, elapsed: Double): Double {
    if (gap <= 0.0) return 0.0
    val t = elapsed.coerceIn(0.0, gap)
    if (gap <= 1.5) return t * (v0 + (v1 - v0) * t / (2 * gap))
    if (t <= RAMP) return t * (v0 + (IDLE - v0) * t / (2 * RAMP))
    val first = RAMP * (v0 + IDLE) / 2
    if (t <= gap - RAMP) return first + (t - RAMP) * IDLE
    val last = t - (gap - RAMP)
    return first + (gap - 2 * RAMP) * IDLE + last * (IDLE + (v1 - IDLE) * last / (2 * RAMP))
}

private val KWord.duration get() = endMs - startMs

/** Built off the UI thread. The camera only needs the precomputed phase at the current word. */
internal class KMotionTrack(private val words: List<KWord>, mood: KineticMood?) {
    private val n = words.size
    private val gap = DoubleArray(n) { i ->
        if (i + 1 < n) (words[i + 1].startMs - words[i].startMs) / 1000.0
        else max(300L, words[i].duration) / 1000.0
    }
    private val energy = FloatArray(n)
    private val velocity = DoubleArray(n + 1)
    private val nudge = DoubleArray(n)
    private val phase = DoubleArray(n + 1)
    val accent = FloatArray(n)
    val cardOf = IntArray(n)
    val cards = ArrayList<KCard>()
    val motion = ArrayList<KMotion>(n)

    init {
        if (n > 0) {
            val byLine = words.groupBy { it.line }
            val interval = tempo(byLine)
            val lengths = IntArray(n) { letterCount(words[it].text) }
            val filler = BooleanArray(n) { isFiller(words[it].text) }
            val widths = FloatArray(n) { max(1f, glyphUnits(words[it].text)) }
            score(byLine, lengths, filler)
            buildCards(mood, lengths, filler, widths)
            buildEntrances(mood, interval)
        }
    }

    private fun tempo(byLine: Map<Int, List<KWord>>): DoubleArray {
        // Evenly split lines with abutting pieces do not supply a reliable tempo.
        val synthetic = byLine.filterValues { line ->
            line.size > 1 && line.indices.all { i ->
                abs(line[i].duration - line[0].duration) <= 1 &&
                    (i == line.lastIndex || abs(line[i + 1].startMs - line[i].endMs) <= 1)
            }
        }
        val valid = BooleanArray(n) { words[it].line !in synthetic && gap[it] in 0.03..1.5 }
        var held = 0.5
        var rate = 0.0
        val interval = DoubleArray(n) { i ->
            if (valid[i]) held = gap[i].coerceIn(0.12, 1.5)
            rate = if (i == 0) 1 / held else rate + 0.35 * (1 / held - rate)
            energy[i] = smooth(((rate - 1) / 3).coerceIn(0.0, 1.0)).toFloat()
            held
        }

        // Smooth in log space, anticipating the next four words. Simultaneous words share speed.
        val window = DoubleArray(8)
        var typical = 0.5
        var logSpeed = 0.0
        for (i in words.indices) {
            var count = 0
            for (k in max(0, i - 3)..min(n - 1, i + 4)) if (valid[k]) window[count++] = gap[k]
            if (count >= 3) typical = window.median(count)
            val target = -ln((4 * typical).coerceIn(0.5, 3.2))
            if (i == 0) logSpeed = target
            else if (gap[i - 1] >= 0.03) logSpeed += 0.4 * (target - logSpeed)
            velocity[i] = exp(logSpeed)
        }
        velocity[n] = IDLE

        for (i in words.indices) {
            val g = gap[i]
            val advance = sweep(velocity[i], velocity[i + 1], g, g)
            val next = phase[i] + advance
            if (i + 1 < n && words[i + 1].first && g >= 0.5) {
                // Gently land a new line on a reversal, keeping the phase monotonic.
                val up = min(0.5, 0.4 * advance)
                val slowest = minOf(velocity[i], velocity[i + 1], if (g > 1.5) IDLE else Double.POSITIVE_INFINITY)
                val down = min(up, 0.5 * slowest * g)
                nudge[i] = (floor(next) + 0.5 - next).coerceIn(-down, up)
            }
            phase[i + 1] = next + nudge[i]
        }
        return interval
    }

    private fun score(byLine: Map<Int, List<KWord>>, lengths: IntArray, filler: BooleanArray) {
        val typical = DoubleArray(n) { words[it].duration.toDouble() }.median()
        val reference = byLine.mapValues { (_, line) ->
            if (line.size < 3) typical else DoubleArray(line.size) { line[it].duration.toDouble() }.median()
        }
        for (i in words.indices) {
            if (filler[i]) continue
            val w = words[i]
            var value = 0.0
            if (w.duration >= 1.6 * reference.getValue(w.line) && w.duration >= 450L) value += 0.5
            if (w.first) value += 0.3
            if (w.last) value += 0.2
            if (lengths[i] >= 7) value += 0.15
            if (i > 0 && gap[i - 1] > 1.5) value += 0.3
            accent[i] = value.toFloat()
        }
    }

    private fun buildCards(mood: KineticMood?, lengths: IntArray, filler: BooleanArray, widths: FloatArray) {
        val preferred = mood?.let { layouts[it] }
        var from = 0
        while (from < n) {
            val e = energy[from]
            val cap = if (e < 0.35f) 3 else if (e < 0.7f) 4 else 6
            var to = from
            while (to + 1 < n) {
                val size = to - from + 1
                val next = words[to + 1]
                if (next.line != words[to].line || next.startMs - words[to].endMs > 600L ||
                    (accent[to] >= 0.5f && size >= 2) ||
                    (size >= cap && !(size == cap && next.last && accent[to + 1] < 0.5f))
                ) break
                to++
            }

            var hero = -1
            var longest = from
            for (i in from..to) {
                if (accent[i] >= 0.5f && (hero < 0 || accent[i] > accent[hero] ||
                        (accent[i] == accent[hero] && words[i].duration > words[hero].duration))
                ) hero = i
                if (lengths[i] > lengths[longest]) longest = i
                cardOf[i] = cards.size
            }

            val h = hash32(from, words[from].text)
            val count = to - from + 1
            val candidates = buildList {
                add(STACK)
                if (hero >= 0 && count <= 3) add(HERO)
                if (count in 3..5) {
                    add(LADDER)
                    add(STAIR)
                }
                if (count >= 4) add(SPLIT)
                if (hero >= 0 && count >= 3 && widths[hero] <= 10f) add(SIDE)
            }
            val last = cards.lastOrNull()
            val before = cards.getOrNull(cards.size - 2)
            val allowed = if (preferred == null) candidates else candidates.filter { it in preferred }
            val fresh = allowed.filter { it != last?.layout && it != before?.layout }
            val pool = fresh.ifEmpty { allowed }
            val layout = if (count <= 2 && HERO in fresh) HERO else pool[(h % pool.size).toInt()]
            var align = ((last?.align ?: 1) + 1 + (h % 2).toInt()) % 3
            if (layout == SIDE && align == 1) align = if ((h shr 7) % 2 == 1L) 0 else 2

            val push = layout == HERO || (hero >= 0 && words[hero].duration >= 600L)
            val move = if (push && last?.move != PUSH) PUSH else {
                val moves = when {
                    e < 0.35f -> listOf(PUSH, PULL, KMove.RISE, SWAY)
                    e < 0.7f -> listOf(SWAY, PUSH, PULL, DUTCH)
                    else -> listOf(SWAY, DUTCH, PULL, PUSH)
                }.filter { it != last?.move }
                moves[((h shr 9) % moves.size).toInt()]
            }

            cards.add(
                KCard(
                    from, to, words[from].startMs, words[to].endMs, layout, move, align,
                    shift = ((h shr 3) % 3).toInt(),
                    tilt = hero >= 0 && (h shr 5) % 4 == 0L,
                    hero = hero, ghost = if (hero >= 0) hero else longest, whip = e >= 0.3f,
                    rows = rows(from, to, hero, layout, filler, widths),
                ),
            )
            from = to + 1
        }
    }

    private fun rows(from: Int, to: Int, hero: Int, layout: KLayout, filler: BooleanArray, widths: FloatArray): List<KRow> {
        val rows = ArrayList<KRow>()
        val cap = when {
            layout == LADDER || layout == STAIR -> 1
            to - from + 1 <= 4 -> 2
            else -> 3
        }
        var i = from
        while (i <= to) {
            var width = widths[i]
            var end = i
            if (i != hero) {
                while (end < to && end + 1 != hero && end - i + 1 < cap && width + 1f + widths[end + 1] <= 14f) {
                    width += 1f + widths[++end]
                }
            }
            val tier = when {
                i == hero -> KTier.HERO
                layout == HERO || (i..end).all { filler[it] } -> KTier.SMALL
                else -> KTier.MAIN
            }
            val heavy = i == hero || (tier == KTier.MAIN && hash32(i, words[i].text) % 2 == 0L)
            rows.add(KRow(i, end, width, tier, heavy))
            i = end + 1
        }
        return rows
    }

    private fun buildEntrances(mood: KineticMood?, interval: DoubleArray) {
        val preset = mood?.let { presets[it] }
        for (i in words.indices) {
            val card = cards[cardOf[i]]
            val step = interval[i]
            val entrance = when {
                i == card.hero -> SNAP
                energy[i] < 0.3f -> SOFT
                else -> {
                    val base = preset ?: when {
                        step < 0.16 || energy[i] > 0.75f -> listOf(CUT, STRETCH, ZOOM)
                        i == card.from -> listOf(SLAM, DROP, ZOOM)
                        else -> listOf(PUNCH, KEntrance.RISE, SLAM, DROP, SKEW, FLIP, STRETCH)
                    }
                    val pool = base.filter { it != motion.lastOrNull()?.entrance }
                    pool[(hash32(i, words[i].text) % pool.size).toInt()]
                }
            }
            val duration = when (entrance) {
                CUT -> 60.0
                SNAP -> (400 * step).coerceIn(140.0, 360.0)
                SOFT -> (500 * step).coerceIn(350.0, 600.0)
                STRETCH, ZOOM -> (300 * step).coerceIn(70.0, 220.0)
                else -> (350 * step).coerceIn(90.0, 320.0)
            }
            var lead = (0.45 * duration).coerceIn(30.0, 120.0).roundToLong()
            if (i > 0) lead = min(lead, (words[i].startMs - words[i - 1].startMs) / 2)
            val dir = if (cos(PI * phase[i]) >= 0) -1 else 1
            val hold = if (i == card.hero && words[i].duration >= 600L) {
                min(words[i].duration, (gap[i] * 1000).roundToLong())
            } else 0L
            motion.add(KMotion(entrance, duration.roundToLong(), lead, dir, hold))
        }
    }

    private fun heroHit(card: KCard, timeMs: Long): Double {
        if (card.hero < 0) return 0.0
        val elapsed = timeMs - words[card.hero].startMs
        return if (elapsed < 0) 0.0 else exp(-elapsed / 90.0)
    }

    fun wordHit(timeMs: Long, i: Int): Float {
        if (i < 0) return 0f
        val c = cards[cardOf[i]]
        val cut = 0.6 * energy[c.from] * exp((c.startMs - timeMs) / 90.0)
        return max(cut, heroHit(c, timeMs)).toFloat()
    }

    fun camera(timeMs: Long, i: Int, amount: Float): KCamera {
        if (n == 0 || amount <= 0f) return KCamera()
        val a = amount.coerceAtMost(1f)
        val phi: Double
        val e: Double
        if (i < 0) {
            val until = (words[0].startMs - timeMs) / 1000.0
            val r = min(until, RAMP)
            phi = -r * (velocity[0] + (IDLE - velocity[0]) * r / (2 * RAMP)) - (until - r) * IDLE
            e = energy[0].toDouble()
        } else {
            val t = (timeMs - words[i].startMs) / 1000.0
            val u = if (gap[i] > 0.0) (t / gap[i]).coerceIn(0.0, 1.0) else 1.0
            val tail = if (i == n - 1) max(0.0, t - gap[i]) * IDLE else 0.0
            phi = phase[i] + sweep(velocity[i], velocity[i + 1], gap[i], t) + nudge[i] * smooth(u) + tail
            e = energy[i] + (energy[min(i + 1, n - 1)] - energy[i]) * u
        }
        val s = sin(PI * phi)
        var x = sign(s) * abs(s).pow(1 - 0.25 * e) * (1 - 0.5 * e)
        val tilt = -x * 3.5
        var y = 0.0
        var roll = 0.0
        var scale = 1.0
        if (i >= 0) {
            val card = cards[cardOf[i]]
            val p = ((timeMs - card.startMs).toDouble() / max(400L, card.endMs - card.startMs)).coerceIn(0.0, 1.0)
            val eased = smooth(p)
            val kick = 0.03 * heroHit(card, timeMs)
            scale = when (card.move) {
                SWAY -> 1 + 0.05 * p + kick
                PUSH -> 1 + 0.08 * eased + kick
                PULL -> 1.08 - 0.08 * eased + kick
                KMove.RISE -> {
                    y = 2 - 4 * eased
                    1 + 0.05 * p
                }
                DUTCH -> {
                    roll = (if (card.align == 2) -2.5 else 2.5) * eased
                    1 + 0.05 * p + kick
                }
            }
            if (a >= 0.5f && card.hero >= 0 && energy[card.hero] >= 0.75f && timeMs >= words[card.hero].startMs) {
                val dt = (timeMs - words[card.hero].startMs) / 1000.0
                val shake = exp(-dt / 0.1)
                x += 0.05 * shake * sin(dt * 70)
                y += 0.3 * shake * sin(dt * 53)
            }
        }
        return KCamera(
            (x * a).toFloat(), (y * a).toFloat(), (tilt * a).toFloat(), (roll * a).toFloat(), (1 + (scale - 1) * a).toFloat(),
        )
    }
}
