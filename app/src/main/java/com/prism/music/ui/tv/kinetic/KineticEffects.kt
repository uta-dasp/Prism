// Adapted from Dot-Play 0c73d0cf, FisheyeLyrics.tsx and fisheye.ts.
// Copyright (c) 2026 Ansh Bhatt. MIT license included in the app's open-source notices.
package com.prism.music.ui.tv.kinetic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextDirectionHeuristics
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Owned by one visible lyrics scene. Never reads the clock or schedules its own frames. */
internal class KineticEffects {
    private var optics: Lens? = null
    private var dust: KineticDust? = null
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

    fun draw(
        canvas: Canvas, width: Int, height: Int, timeline: KTimeline, active: Int, timeMs: Long,
        lens: Boolean, accent: Int, amount: Float, beat: Float, typeface: Typeface,
        mood: KineticMood = KineticMood.POP,
    ) {
        if (width <= 0 || height <= 0 || active !in timeline.words.indices) return
        val isLens = lens && !timeline.lineOnly
        val cache = if (isLens) {
            dust = null
            optics ?: Lens().also { optics = it }
        } else {
            optics = null
            dust ?: KineticDust().also { dust = it }
        }
        if (!cache.matches(timeline, width, height, typeface, mood)) {
            text.setFontVariationSettings(null)
            text.typeface = typeface
            cache.reset(timeline, width, height, text, mood)
        }
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        cache.draw(canvas, active, timeMs, accent, amount.coerceIn(0f, 1f), beat.coerceIn(0f, 1f))
        canvas.restore()
    }
}

internal fun kineticEase(v: Float): Float {
    val x = v.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

internal class EffectRow(val index: Int, val text: String, var font: Float, val tracking: Float, val icon: Path?) {
    val rtl = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)
    var width = 0f
    var height = 0f
    var y = 0f
    var baseline = 0f
    var ink = 0f

    fun setFont(paint: Paint) {
        paint.textSize = font
        paint.letterSpacing = tracking
    }

    fun measure(paint: Paint, box: Rect, lens: Boolean) {
        setFont(paint)
        paint.getTextBounds(text, 0, text.length, box)
        val asc = max(-box.top.toFloat(), font * 0.71f)
        val desc = max(box.bottom.toFloat(), 0f)
        baseline = (asc - desc) / 2f
        ink = max(1f, paint.measureText(text))
        width = if (lens) ink + (if (icon != null) 1.51f else 0.56f) * font else ink
        height = asc + desc + font * (if (lens) 0.36f else 0.34f)
    }
}

internal class EffectGroup(val start: Int, val rows: Array<EffectRow>) {
    val end = start + rows.lastIndex
}

// Lens and Dust use the same emphasis rules, which differ from Edit's focal-word choices.
private val stackFillers = (
    "the a an and or but i to of in on at it is my me you we so oh " +
        "i'm im it's its as by be do up no if am are was your our he she his her they them yeah ooh ah uh na la"
    ).split(" ").toSet()

internal abstract class KineticStacks(private val lens: Boolean) {
    protected lateinit var timeline: KTimeline
    protected lateinit var paint: Paint
    private var face: Typeface? = null
    private lateinit var mood: KineticMood
    private val bounds = Rect()
    protected var width = 0f
    protected var height = 0f
    protected val words get() = timeline.words
    protected val lineMode get() = timeline.lineOnly

    fun matches(t: KTimeline, w: Int, h: Int, f: Typeface, m: KineticMood): Boolean =
        ::timeline.isInitialized && timeline === t && width == w.toFloat() && height == h.toFloat() && face == f && mood == m

    open fun reset(t: KTimeline, w: Int, h: Int, p: Paint, m: KineticMood) {
        timeline = t
        width = w.toFloat()
        height = h.toFloat()
        paint = p
        face = p.typeface
        mood = m
        // Configure the heavy display cut once, before measuring any row. Variable
        // families support the exact weight. Static fallbacks use Android's bold cut.
        val weight = when (mood) {
            KineticMood.POP -> 900
            KineticMood.ELECTRONIC -> 800
            KineticMood.INDIE -> 700
            KineticMood.ROMANTIC -> 600
            else -> 400
        }
        if (weight > 400 && !paint.setFontVariationSettings("'wght' $weight")) {
            paint.typeface = Typeface.create(face, if (mood == KineticMood.ROMANTIC) Typeface.BOLD_ITALIC else Typeface.BOLD)
        }
    }

    abstract fun draw(canvas: Canvas, active: Int, timeMs: Long, accent: Int, amount: Float, beat: Float)

    // Measure the entire group once. Dust positions stay fixed as the words arrive.
    protected fun layout(index: Int): EffectGroup {
        val range = timeline.group(index)
        val base = if (lens) min(height * 0.16f, width * 0.13f) else min(height * 0.15f, width * 0.12f)
        val maxWidth = width * if (lens) 0.8f else 0.82f
        val maxHeight = height * if (lens) 0.88f else 0.86f
        val rows = Array(range.last - range.first + 1) { offset ->
            val i = range.first + offset
            val raw = words[i].text
            val text = when (mood) {
                KineticMood.HIPHOP, KineticMood.ROCK, KineticMood.ELECTRONIC -> raw.uppercase()
                else -> raw
            }
            val key = raw.lowercase().filter { it.isLetter() || it == '\'' }
            val count = key.count { it.isLetter() }
            val tier = when {
                lineMode -> 1f
                count <= 2 || key in stackFillers -> 0.62f
                count >= 6 -> if (lens) 1.25f else 1.2f
                else -> 1f
            }
            // Keep Indic headlines and cursive joins intact.
            val tracking = if (joinedScript(text)) 0f else when (mood) {
                KineticMood.HIPHOP -> 0.01f
                KineticMood.ROCK, KineticMood.POP -> -0.02f
                KineticMood.ELECTRONIC -> 0.04f
                KineticMood.ROMANTIC -> -0.01f
                else -> 0f
            }
            val row = EffectRow(i, text, base * tier, tracking, if (lens) lyricIcon(raw) else null)
            row.measure(paint, bounds, lens)
            if (row.width > maxWidth) {
                row.font *= maxWidth / row.width
                row.measure(paint, bounds, lens)
            }
            row
        }
        // A whole line has a common size even if one of its rows is shorter.
        if (lineMode) {
            val font = rows.minOf { it.font }
            for (row in rows) {
                row.font = font
                row.measure(paint, bounds, lens)
            }
        }
        var total = rows.sumOf { it.height.toDouble() }.toFloat()
        if (total > maxHeight) {
            for (row in rows) {
                row.font *= maxHeight / total
                row.measure(paint, bounds, lens)
            }
            total = rows.sumOf { it.height.toDouble() }.toFloat()
        }
        var top = if (lens) 0f else (height - total) / 2
        for (row in rows) {
            row.y = top + row.height / 2
            top += row.height
        }
        return EffectGroup(range.first, rows)
    }
}

/**
 * Four reusable textures, at most 4 MiB together. The current word has a second, lit copy
 * for the fill. Only newly arriving and newly completed words need to be rasterized.
 */
private class Lens : KineticStacks(true) {
    private class Tile {
        private var bitmap: Bitmap? = null
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var key: EffectRow? = null
        private var color = 0
        private var mode = -1

        fun get(row: EffectRow, accent: Int, state: Int, text: Paint): Bitmap {
            val tile = bitmap ?: Bitmap.createBitmap(1024, 256, Bitmap.Config.ARGB_8888).also { bitmap = it }
            if (row === key && accent == color && mode == state) return tile
            tile.eraseColor(Color.TRANSPARENT)
            val c = Canvas(tile)
            c.scale(tile.width / row.width, tile.height / row.height)
            val box = row.ink + 0.56f * row.font
            val cy = row.height / 2
            brush.color = accent
            if (state != PAST) {
                val pad = row.font * 0.06f
                val r = row.font * 0.08f
                brush.style = Paint.Style.FILL
                c.drawRoundRect(0f, pad, box, row.height - pad, r, r, brush)
            }
            row.setFont(text)
            text.color = if (state == PAST) accent else 0xff0b0b0d.toInt()
            text.alpha = if (state == DIM) 140 else 255
            c.drawText(row.text, row.font * 0.28f, cy + row.baseline, text)
            if (row.icon != null) {
                val size = row.font * 0.7f
                c.translate(box + row.font * 0.25f, cy - size / 2)
                c.scale(size / 24f, size / 24f)
                brush.style = Paint.Style.STROKE
                brush.strokeWidth = 2.25f
                brush.strokeCap = Paint.Cap.ROUND
                brush.strokeJoin = Paint.Join.ROUND
                c.drawPath(row.icon, brush)
            }
            key = row
            mode = state
            color = accent
            return tile
        }
    }

    private var group: EffectGroup? = null
    private val tiles = Array(4) { Tile() }
    private val mesh = FloatArray((COLS + 1) * (ROWS + 1) * 2)
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    override fun reset(t: KTimeline, w: Int, h: Int, p: Paint, m: KineticMood) {
        super.reset(t, w, h, p, m)
        group = null
    }

    private fun strength(active: Int, t: Long, amount: Float): Float {
        if (amount <= 0f) return 0.10f
        val w = words[active]
        var breath = 0f
        for (j in max(0, active - 4)..active) {
            val lo = max(0, j - 4)
            val hi = min(words.lastIndex, j + 4)
            val span = words[hi].startMs - words[lo].startMs
            val weight = if (span > 0 && hi > lo) (span * 0.0015f / (hi - lo)).coerceIn(0.3f, 1f) else 0.75f
            val age = (t - words[j].startMs).toFloat()
            breath += 0.06f * weight * min(1f, age / 30f) * exp(-age / 160f)
        }
        val next = words.getOrNull(active + 1)?.startMs ?: Long.MAX_VALUE
        val idle = if (next - w.endMs > 2500) {
            min(kineticEase((t - w.endMs - 400) / 400f), kineticEase((next - t - 400) / 400f))
        } else 0f
        val drift = 0.18f + 0.03f * sin(t * 0.0010471976f)
        val hit = 0.04f * (1f - kineticEase((t - w.startMs) / 150f))
        return min(0.5f, 0.16f * (1f + amount) * (1f - idle) + drift * idle + breath + hit)
    }

    // Invert Dot-Play's sampling lens for Android's forward mesh. The centre magnification
    // is 1 / (1 - s). Two Newton steps solve the radial cubic without a per-pixel shader.
    private fun magnification(x: Float, y: Float, strength: Float): Float {
        val radius = min(width, height) * 0.48f
        val r2 = x * x + y * y
        val q = r2 / (radius * radius)
        val barrel = 1f / (1f + 0.16f * r2 / (width * width + height * height))
        if (q >= 1f) return barrel
        var k = 1f
        repeat(2) {
            val s = strength * q * k * k
            k -= (k * (1f - strength + s) - 1f) / (1f - strength + 3f * s)
        }
        return barrel * (1f + (k - 1f) * (1f - kineticEase((q - 0.72f) / 0.28f)))
    }

    override fun draw(canvas: Canvas, active: Int, timeMs: Long, accent: Int, amount: Float, beat: Float) {
        val prev = group
        val stack = if (prev != null && active in prev.start..prev.end) prev else layout(active).also { group = it }
        val word = words[active]
        val age = (timeMs - word.startMs).toFloat()
        val next = words.getOrNull(active + 1)
        val gap = next == null || (word.last && next.startMs - word.endMs > 2500)
        brush.alpha = if (gap) (255 - 127 * kineticEase((timeMs - word.endMs) / 400f)).toInt() else 255
        val strength = strength(active, timeMs, amount)
        val last = stack.rows[active - stack.start]
        val glide = if (amount > 0f && active > stack.start) last.height * 0.5f * exp(-age * 0.014f) else 0f
        val k = 1f - (age / 160f).coerceIn(0f, 1f)
        // The first frame of a tall third row has both an entrance and the stack's
        // upward glide left to run. Cap both at the safe edge of the TV viewport.
        val entrance = if (amount <= 0f) 1f else minOf(
            1f + 0.35f * k * k * k, width * 0.98f / last.width, (height * 0.98f - last.y) * 2f / last.height,
        ).coerceAtLeast(1f)
        val target = -(last.y + last.height * 0.5f) * 0.5f
        val top = min(target + glide, height * 0.49f - last.y - last.height * entrance * 0.5f)
        for (i in 0..active - stack.start) {
            val row = stack.rows[i]
            val past = row.index != active
            val pop = if (past) 1f else entrance
            val dy = top + row.y
            for (v in 0..ROWS) {
                val y = dy + (v.toFloat() / ROWS - 0.5f) * row.height * pop
                for (u in 0..COLS) {
                    val x = (u.toFloat() / COLS - 0.5f) * row.width * pop
                    val scale = magnification(x, y, strength)
                    val n = (v * (COLS + 1) + u) * 2
                    mesh[n] = width / 2f + x * scale
                    mesh[n + 1] = height / 2f + y * scale
                }
            }
            val tile = tiles[i].get(row, accent, if (past) PAST else DIM, paint)
            canvas.drawBitmapMesh(tile, COLS, ROWS, mesh, 0, null, 0, brush)
            if (past) continue
            val fill = word.progress(timeMs)
            if (fill <= 0f) continue
            val dx = (row.font * 0.28f + row.ink * (if (row.rtl) 1f - fill else fill) - row.width / 2) * pop
            val edge = width / 2f + dx * magnification(dx, dy, strength)
            canvas.save()
            if (row.rtl) canvas.clipRect(edge, 0f, width, height) else canvas.clipRect(0f, 0f, edge, height)
            val lit = tiles[3].get(row, accent, LIT, paint)
            canvas.drawBitmapMesh(lit, COLS, ROWS, mesh, 0, null, 0, brush)
            canvas.restore()
        }
    }

    companion object {
        private const val COLS = 24
        private const val ROWS = 8
        private const val PAST = 0
        private const val DIM = 1
        private const val LIT = 2
    }
}
