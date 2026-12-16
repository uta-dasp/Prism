// Adapted from Dot-Play 0c73d0cf, dustMotion.ts and DustLyrics.tsx.
// Copyright (c) 2026 Ansh Bhatt. MIT license included in the app's open-source notices.
package com.prism.music.ui.tv.kinetic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val FIELD = 448
private const val WORD = 512
private const val GROUP = 1024
private const val MASK_W = 320
private const val MASK_H = 96
private const val TAU = 6.2831853f

// One shared sine table keeps the field and dissolve paths cheap on 32-bit CPUs.
private val wave = FloatArray(2048) { sin(it * TAU / 2048) }
private fun sine(angle: Float) = wave[(angle * (2048 / TAU)).toInt() and 2047]
private fun cosine(angle: Float) = wave[((angle * (2048 / TAU)).toInt() + 512) and 2047]

/** Same mulberry32 sequence on every seek, with the high 24 bits kept for float precision. */
private class DustRandom(var seed: Int) {
    fun next(): Float {
        seed += 0x6d2b79f5
        var x = seed
        x = (x xor (x ushr 15)) * (x or 1)
        x = x xor (x + (x xor (x ushr 7)) * (x or 61))
        return ((x xor (x ushr 14)) ushr 8) / 16777216f
    }
}

/**
 * A wide anti-aliased drawPoints call can expand to a path for every grain on the
 * RenderThread. A soft sprite is four triangles sharing a bright centre. The falloff
 * also supplies the bloom, so a 512-grain cloud needs just one indexed mesh.
 */
private class DustMesh {
    private val xy = FloatArray(WORD * 10)
    // Allow the full float count for platform bounds checks. Only each fifth color
    // is populated, so the four outside vertices remain transparent.
    private val colors = IntArray(WORD * 10)
    private val indices = ShortArray(WORD * 12).apply {
        for (i in 0 until WORD) {
            val center = 5 * i
            for (side in 0..3) {
                val start = 12 * i + 3 * side
                this[start] = center.toShort()
                this[start + 1] = (center + side + 1).toShort()
                this[start + 2] = (center + (side + 1) % 4 + 1).toShort()
            }
        }
    }
    private val brush = Paint()

    /** Offsets and counts are in x,y floats, as for drawPoints. */
    fun draw(canvas: Canvas, points: FloatArray, offset: Int, count: Int, color: Int, alpha: Int, radius: Float) {
        if (count <= 0 || alpha <= 0) return
        if (Build.VERSION.SDK_INT < 29 && canvas.isHardwareAccelerated) {
            // Android 8 and 9 only support drawVertices on a software canvas.
            brush.color = color
            brush.alpha = alpha
            brush.strokeWidth = radius
            canvas.drawPoints(points, offset, count, brush)
            return
        }
        val n = count / 2
        val rgba = (color and 0x00ffffff) or (alpha shl 24)
        for (i in 0 until n) {
            val x = points[offset + 2 * i]
            val y = points[offset + 2 * i + 1]
            val j = i * 10
            colors[i * 5] = rgba
            xy[j] = x
            xy[j + 1] = y
            xy[j + 2] = x - radius
            xy[j + 3] = y - radius
            xy[j + 4] = x + radius
            xy[j + 5] = y - radius
            xy[j + 6] = x + radius
            xy[j + 7] = y + radius
            xy[j + 8] = x - radius
            xy[j + 9] = y + radius
        }
        brush.color = Color.WHITE
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, n * 10, xy, 0, null, 0, colors, 0, indices, 0, n * 12, brush)
    }
}

/**
 * Three slots hold the outgoing group, the current words and the next group. Each has up to
 * three rows. The mask is shared and never uploaded. Screen-space points are sent to Canvas
 * in batches so a frame never creates one Android drawing command per particle.
 */
internal class KineticDust : KineticStacks(false) {
    private class Cloud {
        val targets = FloatArray(WORD * 2)
        val dx = FloatArray(WORD)
        val dy = FloatArray(WORD)
        val delay = FloatArray(WORD)
        val duration = FloatArray(WORD)
        val lag = FloatArray(WORD)
        val rise = FloatArray(WORD)
        val phase = FloatArray(WORD)
        var count = -1
        var budget = 0
        var scale = 1f
        var crisp = 0f
    }

    private class Slot {
        var group: EffectGroup? = null
        val clouds = Array(3) { Cloud() }
        var dissolveAt = 0L
    }

    private val slots = Array(3) { Slot() }
    private val mask = Bitmap.createBitmap(MASK_W, MASK_H, Bitmap.Config.ARGB_8888)
    private val surface = Canvas(mask)
    private val pixels = IntArray(MASK_W * MASK_H)
    private val rng = DustRandom(0x2f6e2b1)
    private val mesh = DustMesh()
    private val points = FloatArray(WORD * 2)
    private val field = FloatArray(FIELD * 5) { rng.next() }
    private var unit = 1f
    private var lastBeat = -2_000L
    private var prevBeat = -2_000L
    private var prevMs = -1L
    private var lastLevel = 0f
    private lateinit var ripples: BooleanArray

    override fun reset(t: KTimeline, w: Int, h: Int, p: Paint, m: KineticMood) {
        super.reset(t, w, h, p, m)
        for (slot in slots) slot.group = null
        unit = min(width / 1280f, height / 720f).coerceIn(0.65f, 1.8f)
        var sent = -400L
        ripples = BooleanArray(words.size) { i ->
            val word = words[i]
            val fires = (!lineMode || word.first) && word.startMs - sent >= 334L
            if (fires) sent = word.startMs
            fires
        }
        prevMs = -1L
    }

    // The three consecutive groups rotate through three slots. A seek can jump directly
    // into an arbitrary group. Never depend on its previous frame having been drawn.
    private fun acquire(index: Int, keep1: Slot? = null, keep2: Slot? = null): Slot {
        val range = timeline.group(index)
        for (slot in slots) if (slot.group?.start == range.first) return slot
        val slot = slots.first { it !== keep1 && it !== keep2 }
        val group = layout(index)
        slot.group = group
        val last = words[group.end]
        val after = words.getOrNull(group.end + 1)?.startMs ?: Long.MAX_VALUE
        slot.dissolveAt = if (after - last.endMs > 2500 && (last.last || after == Long.MAX_VALUE)) {
            min(after, max(last.endMs + 300, last.startMs + 1200))
        } else after
        val area = group.rows.sumOf { (it.width * it.height).toDouble() }.toFloat().coerceAtLeast(1f)
        for (i in group.rows.indices) {
            val row = group.rows[i]
            val cloud = slot.clouds[i]
            val gap = if (lineMode) after - words[group.start].startMs else
                (words.getOrNull(row.index + 1)?.startMs ?: Long.MAX_VALUE) - words[row.index].startMs
            cloud.count = -1
            cloud.scale = (0.55f * gap / 560f).coerceIn(0.2f, 1f)
            cloud.crisp = min(450 * cloud.scale, (0.7f * gap).coerceIn(100f, 420f))
            cloud.budget = (min(WORD.toFloat(), GROUP * row.width * row.height / area) *
                (gap / 500f).coerceIn(0.4f, 1f)).toInt().coerceIn(1, WORD)
        }
        return slot
    }

    // Sample a small raster of the same shaped string and baseline used by the crisp pass.
    // Reservoir sampling keeps an unbiased, deterministic subset of opaque pixels.
    private fun sample(row: EffectRow, cloud: Cloud) {
        row.setFont(paint)
        paint.color = Color.WHITE
        val frameW = row.width + row.font * 0.2f
        val s = min(MASK_W / frameW, MASK_H / row.height)
        val w = (frameW * s).toInt().coerceIn(1, MASK_W)
        val h = (row.height * s).toInt().coerceIn(1, MASK_H)
        mask.eraseColor(Color.TRANSPARENT)
        surface.save()
        surface.scale(s, s)
        surface.drawText(row.text, row.font * 0.1f, row.height / 2 + row.baseline, paint)
        surface.restore()
        mask.getPixels(pixels, 0, w, 0, 0, w, h)
        val seed = (row.index + 1) * 0x9e3779b9.toInt()
        rng.seed = seed
        var count = 0
        val x0 = (width - frameW) * 0.5f
        val y0 = row.y - row.height * 0.5f
        for (n in 0 until w * h) {
            if (pixels[n] >= 0) continue // high alpha bit
            val pick = if (count < cloud.budget) count else (rng.next() * (count + 1)).toInt()
            count++
            if (pick >= cloud.budget) continue
            cloud.targets[2 * pick] = x0 + (n % w + 0.5f) / s
            cloud.targets[2 * pick + 1] = y0 + (n / w + 0.5f) / s
        }
        cloud.count = min(count, cloud.budget)
        rng.seed = seed xor 0x5bd1e995
        for (i in 0 until cloud.count) {
            val angle = rng.next() * TAU
            val d = width * (0.25f + 0.3f * rng.next())
            cloud.dx[i] = cosine(angle) * d
            cloud.dy[i] = sine(angle) * d * 0.75f + d * 0.3f
            val r = rng.next()
            cloud.delay[i] = 140f * r * r
            cloud.duration[i] = 300f + 120f * rng.next()
            val edge = max(abs(cloud.targets[2 * i] - width * 0.5f) / frameW,
                abs(cloud.targets[2 * i + 1] - row.y) / row.height)
            cloud.lag[i] = 0.2f * (0.7f * (1 - 2 * edge) + 0.3f * rng.next())
            cloud.rise[i] = 60f + 80f * rng.next()
            cloud.phase[i] = TAU * rng.next()
        }
    }

    private fun prepare(slot: Slot): Boolean {
        val rows = slot.group?.rows ?: return false
        for (i in rows.indices) {
            if (slot.clouds[i].count >= 0) continue
            sample(rows[i], slot.clouds[i])
            return true
        }
        return false
    }

    private fun field(canvas: Canvas, active: Int, t: Long, y: Float, color: Int, amount: Float, beat: Float) {
        if (prevMs < 0 || t < prevMs || t - prevMs > 500) {
            lastBeat = -2000L
            prevBeat = -2000L
            lastLevel = 0f
        }
        if (beat > 0.55f && lastLevel <= 0.55f && t - lastBeat >= 334L) {
            prevBeat = lastBeat
            lastBeat = t
        }
        prevMs = t
        lastLevel = beat
        var j = active
        var onset = lastBeat
        var prior = prevBeat
        if (t - onset > 1200) {
            while (j >= 0 && !ripples[j]) j--
            onset = words.getOrNull(j)?.startMs ?: -2000L
            j--
            while (j >= 0 && !ripples[j]) j--
            prior = words.getOrNull(j)?.startMs ?: -2000L
        }
        val age = (t - onset) * 0.001f
        val age2 = (t - prior) * 0.001f
        val push = 18 * amount * unit * (1f - kineticEase(age / 1.2f))
        val push2 = 18 * amount * unit * (1f - kineticEase(age2 / 1.2f))
        val word = words[active]
        val radius = min(width, height) * 0.45f
        val seconds = t * 0.001f
        val well = if (word.endMs - word.startMs > 600) {
            kineticEase((t - word.startMs) / 300f) * (1 - kineticEase((t - word.endMs) / 600f))
        } else 0f
        val held = min(4f, (min(t, word.endMs) - word.startMs) / 1000f)
        val cx = width / 2f
        val bass = 16f * beat * amount * unit
        for (i in 0 until FIELD) {
            val k = i * 5
            val a = (6f + field[k + 2] * 8f) * unit
            val phase = TAU * field[k + 3]
            val p = TAU * seconds / (20f + 20f * field[k + 4])
            var dx = field[k] * width - cx + a * (0.7f * sine(p + phase) + 0.3f * sine(p / 0.57f + phase * 1.7f))
            var dy = field[k + 1] * height - y + a * (0.7f * cosine(p / 1.21f + phase * 1.3f) +
                0.3f * cosine(p / 0.71f + phase * 2.3f))
            val r = max(1f, sqrt(dx * dx + dy * dy))
            if (well > 0f && r < radius) {
                val f = kineticEase(1 - r / radius) * well
                val angle = 0.25f * held * f
                val pull = 1f - min(0.5f, 20f * unit * f / r)
                val x = dx
                dx = (x * cosine(angle) - dy * sine(angle)) * pull
                dy = (x * sine(angle) + dy * cosine(angle)) * pull
            }
            val x = r / unit
            val extra = (push * kineticEase(1f - abs(x - age * 700f) / 115f) +
                push2 * kineticEase(1f - abs(x - age2 * 700f) / 115f)) / r
            points[2 * i] = cx + dx * (1 + extra) + bass * 0.35f * sine(dy * 0.017f + seconds * 1.7f + phase)
            points[2 * i + 1] = y + dy * (1 + extra) + bass * sine(dx * 0.012f + seconds * 2.2f + phase)
        }
        mesh.draw(canvas, points, 0, FIELD, color, 88, max(1f, 1.8f * unit))
        mesh.draw(canvas, points, FIELD, FIELD, ColorUtils.blendARGB(color, Color.WHITE, 0.55f),
            (105 + beat * 35).toInt(), 3f * unit)
    }

    // Collect the moving points, splitting the unsung and sung particles into opposite
    // ends of the same array. Each side is drawn as one batch regardless of point count.
    private fun particles(
        canvas: Canvas, row: EffectRow, cloud: Cloud, age: Float, dis: Float, color: Int,
        alpha: Float, beat: Float, fillX: Float,
    ) {
        val lift = (dis - 120) * 0.001f
        val flight = age / cloud.scale
        var lit = 0
        var dim = points.size
        for (i in 0 until cloud.count) {
            var x = cloud.targets[2 * i]
            var y = cloud.targets[2 * i + 1]
            val beforeEdge = if (row.rtl) x >= fillX else x <= fillX
            if (flight < 560f) {
                val u = (flight - cloud.delay[i]) / cloud.duration[i]
                if (u < 0f) continue
                if (u < 1f) {
                    val z = 1f - u
                    val f = z * z * (2.25f * z - 1.25f)
                    x += cloud.dx[i] * f
                    y += cloud.dy[i] * f
                }
            }
            val dt = lift - cloud.lag[i]
            if (dt > 0f) {
                val s = dt / 1.6f
                if (s >= 1f) continue
                val a = 36 * unit * s * sqrt(s)
                val dx = a * (sine(y * 0.021f + dt * 1.9f + cloud.phase[i]) +
                    0.5f * sine(y * 0.047f - x * 0.013f + dt * 3.1f))
                y += a * 0.6f * (cosine(x * 0.017f + dt * 1.4f + cloud.phase[i]) +
                    0.5f * cosine(x * 0.039f + dt * 2.6f)) - unit * cloud.rise[i] * dt * (1 + 0.5f * dt)
                x += dx
            }
            if (beforeEdge) {
                points[lit++] = x
                points[lit++] = y
            } else {
                points[--dim] = y
                points[--dim] = x
            }
        }
        val progress = ((lift - 0.08f) / 1.6f).coerceIn(0f, 1f)
        val brightness = alpha * min(1f, flight / 135f) * (1 - kineticEase(progress))
        val px = 4.1f * unit * (1f - 0.4f * progress)
        mesh.draw(canvas, points, 0, lit, color, (255f * brightness).toInt(), px * (1f + 0.15f * beat))
        mesh.draw(canvas, points, dim, points.size - dim, color, (140f * brightness).toInt(), px)
    }

    private fun drawGroup(
        canvas: Canvas, slot: Slot, active: Int, t: Long, accent: Int, reduce: Boolean, beat: Float,
    ) {
        val group = slot.group ?: return
        val dis = (t - slot.dissolveAt).toFloat()
        if (dis >= if (reduce) 150f else 1920f) return
        for (i in group.rows.indices) {
            val row = group.rows[i]
            val word = words[row.index]
            if (word.startMs > t) continue
            val cloud = slot.clouds[i]
            val age = (t - word.startMs).toFloat()
            val hand = if (lineMode || row.index >= active || row.index == group.end) 0f else
                kineticEase((t - words[row.index + 1].startMs) / 150f)
            val color = ColorUtils.blendARGB(accent, Color.WHITE, hand)
            val alpha = 1f - 0.12f * hand
            val progress = if (lineMode || row.index != active) 1f else word.progress(t)
            val x = (width - row.ink) / 2f
            val edge = x + row.ink * (if (row.rtl) 1f - progress else progress)
            val crisp = if (reduce) {
                kineticEase(age / 150f) * (1f - kineticEase(dis / 150f))
            } else {
                if (cloud.count < 0) sample(row, cloud)
                // This TV draws fewer particles than desktop. Bring a faint outline up
                // early so a fast word can already be read while the dust is landing.
                val hint = 0.34f * kineticEase(age / min(175f, cloud.crisp))
                val text = max(hint, kineticEase((age - cloud.crisp) / 180f))
                text * (1f - (dis / 120f).coerceIn(0f, 1f))
            }
            if (!reduce && crisp < 1f) {
                particles(canvas, row, cloud, age, dis, color, alpha * (1f - crisp), beat, edge)
            }
            if (crisp <= 0f) continue
            if (!reduce && (lineMode || beat > 0.1f) && cloud.count > 0) {
                val glow = (crisp * ((if (lineMode) 11 else 0) + 18 * beat)).toInt()
                mesh.draw(canvas, cloud.targets, 0, cloud.count * 2, color, glow, 10 * unit)
            }
            row.setFont(paint)
            paint.color = color
            val y = row.y + row.baseline
            val full = (255f * alpha * crisp).toInt()
            paint.alpha = if (progress < 1f) (full * 0.55f).toInt() else full
            canvas.drawText(row.text, x, y, paint)
            if (progress < 1f && progress > 0f) {
                canvas.save()
                if (row.rtl) canvas.clipRect(edge, 0f, width, height) else canvas.clipRect(0f, 0f, edge, height)
                paint.alpha = full
                canvas.drawText(row.text, x, y, paint)
                canvas.restore()
            }
        }
    }

    override fun draw(canvas: Canvas, active: Int, timeMs: Long, accent: Int, amount: Float, beat: Float) {
        val current = acquire(active)
        val group = current.group ?: return
        val old = if (group.start > 0 && timeMs - words[group.start].startMs < 1920L)
            acquire(group.start - 1, current) else null
        val reduce = amount <= 0f
        if (!reduce) {
            val y = if (lineMode) height / 2f else group.rows[active - group.start].y
            field(canvas, active, timeMs, y, accent, amount, beat)
        }
        if (old != null) drawGroup(canvas, old, active, timeMs, accent, reduce, beat)
        drawGroup(canvas, current, active, timeMs, accent, reduce, beat)
        // Spread upcoming mask work across frames. Never run a background worker while hidden.
        if (reduce || prepare(current) || group.end >= words.lastIndex) return
        if (words[group.end + 1].startMs - timeMs < 2000L) prepare(acquire(group.end + 1, current, old))
    }
}
