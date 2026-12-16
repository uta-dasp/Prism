// Adapted from Dot-Play (0c73d0cf), KineticLyrics, FadeLyrics and CascadeLyrics.
// Copyright (c) 2026 Ansh Bhatt. MIT license, see the bundled open-source notices.
package com.prism.music.ui.tv.kinetic

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextDirectionHeuristics
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Each instance belongs to a single track, drawable area, style and mood. The previous and
 * current phrase share the same measured text across frames, including while they turn or fade.
 * All transforms are functions of the playhead so no animations keep running on pause.
 */
internal class KineticTypography(
    private val script: Typeface = Typeface.create("cursive", Typeface.NORMAL),
    private val heroTypeface: Typeface? = null,
    private val fadeSerif: Typeface? = null,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val haloPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dest = RectF()
    private val accelerating = PathInterpolator(.55f, 0f, 1f, .45f)
    private val landing = PathInterpolator(.2f, .8f, .3f, 1f)
    private val soften = PathInterpolator(.22f, 1f, .36f, 1f)
    private val turning = PathInterpolator(.3f, .8f, .3f, 1f)
    private val typewriter = KineticTypewriter()

    private lateinit var track: KTimeline
    private var target: Canvas? = null
    private val canvas get() = checkNotNull(target)
    private lateinit var base: Typeface
    private lateinit var style: KineticStyle
    private lateinit var mood: KineticMood
    private var w = 0f
    private var h = 0f
    private var unit = 0f
    private var active = -1
    private var now = 0L
    private var accent = Color.WHITE
    private var amount = 0f
    private var beat = 0f
    private val still get() = amount == 0f

    fun draw(
        canvas: Canvas, width: Int, height: Int, timeline: KTimeline, active: Int, timeMs: Long,
        style: KineticStyle, mood: KineticMood, accent: Int, amount: Float, beat: Float, typeface: Typeface,
    ) {
        if (active !in timeline.words.indices || width <= 0 || height <= 0) return
        w = width.toFloat()
        h = height.toFloat()
        unit = min(w, h)
        track = timeline
        this.active = active
        now = timeMs
        this.style = style
        this.mood = mood
        this.accent = accent
        this.amount = amount
        this.beat = beat
        base = typeface
        target = canvas
        val save = canvas.save()
        try {
            canvas.clipRect(0, 0, width, height)
            when (style) {
                KineticStyle.TYPEWRITER -> typewriter.draw(canvas, w, h, track, active, now, base, accent, still)
                KineticStyle.CASCADE -> cascade()
                KineticStyle.FADE, KineticStyle.EDIT -> cards()
                else -> Unit
            }
        } finally {
            canvas.restoreToCount(save)
            target = null
        }
    }

    private class Token(val index: Int, val text: String, val rtl: Boolean, var left: Float, var width: Float) {
        var halo: Bitmap? = null
        val ink = Stamp()
        val echo = Stamp()
        var ends: IntArray? = null
        var offsets: FloatArray? = null
    }

    private class Row(
        val words: List<Token>, val font: Typeface, val spacing: Float, val small: Boolean,
        val vertical: Boolean, val size: Float, val width: Float, val height: Float, val baseline: Float,
    ) {
        var x = 0f
        var y = 0f
    }

    private class Block(
        val key: Int, val rows: List<Row>, val hero: Int, val width: Float, val height: Float,
        val fit: Float, val ghost: String, val ghostSize: Float, val ghostWidth: Float,
    ) {
        val backdrop = Stamp()
        // Reserve 128 KiB for the single soft halo in an Edit block.
        var remaining = 1920 * 1024
    }

    // Under a changing perspective matrix, Android can convert large text and strokes
    // to new paths on every frame. Cache their coverage only. The palette, opacity,
    // sweep and motion still come from the current frame. Three blocks, 2 MiB each.
    private class Stamp {
        var tried = false
        var mask: Bitmap? = null
        val box = RectF()
    }

    private val bounds = Rect()
    private val source = Rect()
    private val ink = Paint()

    private fun rasterize(block: Block, stamp: Stamp, text: String, quality: Float, limit: Int) {
        stamp.tried = true
        val budget = min(limit, block.remaining)
        if (budget < 1024 || paint.textSize < 1f) return
        ink.set(paint)
        ink.color = Color.WHITE
        // Use the shaped glyph bounds as well as the advance. Italic swashes, accent
        // marks, and a fallback font for a different script can extend beyond either.
        ink.getTextBounds(text, 0, text.length, bounds)
        if (bounds.isEmpty) return
        val pad = maxOf(4f, ink.textSize * .06f, if (ink.style == Paint.Style.STROKE) ink.strokeWidth * 2 else 0f)
        val box = stamp.box
        box.set(
            minOf(0, bounds.left) - pad, bounds.top - pad,
            maxOf(ink.measureText(text), bounds.right.toFloat()) + pad, bounds.bottom + pad,
        )
        val scale = minOf(quality, sqrt(budget * .96f / (box.width() * box.height())), 1920f / maxOf(box.width(), box.height()))
        // For pathological lines fall back to native text instead of making more
        // textures, scaling a word to illegibility, or evicting still-visible words.
        if (scale < .24f) return
        val width = ((box.width() * scale).toInt() + 4) and -4
        val height = (box.height() * scale).toInt() + 1
        if (width * height > budget) return
        val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        block.remaining -= mask.allocationByteCount
        val surface = Canvas(mask)
        surface.scale(width / box.width(), height / box.height())
        surface.drawText(text, -box.left, -box.top, ink)
        mask.prepareToDraw()
        stamp.mask = mask
    }

    private fun drawStamp(
        block: Block, stamp: Stamp, text: String, x: Float = 0f, y: Float = 0f,
        quality: Float = 1f, limit: Int = 768 * 1024,
    ) {
        if (!stamp.tried) rasterize(block, stamp, text, quality, limit)
        val mask = stamp.mask
        if (mask == null) {
            canvas.drawText(text, x, y, paint)
            return
        }
        dest.set(stamp.box)
        dest.offset(x, y)
        haloPaint.color = paint.color
        canvas.drawBitmap(mask, null, dest, haloPaint)
    }

    // Crop the source texture instead of clipping a transformed path on RenderThread.
    private fun drawSweep(token: Token, position: Float) {
        val mask = token.ink.mask
        if (mask == null) {
            val pad = paint.textSize * .35f
            canvas.clipRect(if (token.rtl) position else -pad, -paint.textSize * 1.6f,
                if (token.rtl) token.width + pad else position, paint.textSize)
            canvas.drawText(token.text, 0f, 0f, paint)
            return
        }
        val box = token.ink.box
        val edge = (mask.width * ((position - box.left) / box.width()).fraction()).toInt()
        source.set(if (token.rtl) edge else 0, 0, if (token.rtl) mask.width else edge, mask.height)
        if (source.isEmpty) return
        dest.set(box)
        val border = box.left + box.width() * edge / mask.width
        if (token.rtl) dest.left = border else dest.right = border
        haloPaint.color = paint.color
        canvas.drawBitmap(mask, source, dest, haloPaint)
    }

    private val blocks = ArrayList<Block>(3)
    private val cascadeMode get() = style == KineticStyle.CASCADE
    private val fade get() = style == KineticStyle.FADE
    private val upper get() = mood == KineticMood.ROCK || mood == KineticMood.HIPHOP || mood == KineticMood.ELECTRONIC
    private val glow get() = mood == KineticMood.ROMANTIC || mood == KineticMood.ELECTRONIC || mood == KineticMood.SUFI

    /** In Cascade, combine every phrase belonging to the same lyric line into a single face. */
    private fun block(first: Int, last: Int = first): Block {
        for (i in blocks.indices) if (blocks[i].key == first) return blocks[i]
        if (blocks.size == 3) blocks.removeAt(0)
        val card = track.cards[first]
        val rows = ArrayList<Row>()
        var hero = -1
        var tall = 0f
        var wide = 0f
        for (i in first..last) {
            val part = track.cards[i]
            if (part.hero >= 0 && (hero < 0 || track.accent[part.hero] > track.accent[hero])) hero = part.hero
            for (r in part.rows) {
                val row = measureRow(r, part.layout)
                rows.add(row)
                if (row.vertical) continue
                if (tall > 0f) tall += unit * if (fade) .002f else .006f
                row.y = tall
                tall += row.height
                wide = maxOf(wide, row.width)
            }
        }
        val side = unit * .58f
        val available = when {
            cascadeMode -> side * .88f
            fade -> h * .86f
            else -> h * .68f
        }
        val fit = min(1f, available / tall.coerceAtLeast(1f))
        for (i in rows.indices) {
            val row = rows[i]
            if (row.vertical || cascadeMode) continue
            row.y -= tall / 2f
            row.x = -row.width / 2f
            if (fade) continue
            val align = if (card.layout == KLayout.SPLIT) {
                if (rows.size > 1) row.y += (available / fit - tall) * (i.toFloat() / rows.lastIndex - .5f)
                if (i * 2 < rows.size) 0 else 2
            } else card.align
            val inset = when (card.layout) {
                KLayout.LADDER -> i * .04f * w
                else -> 0f
            }
            if (align != 1) row.x = (align - 1) * (.37f * w / fit - inset - row.width / 2f) - row.width / 2f
            if (card.layout == KLayout.STAIR) row.x += (i - rows.lastIndex * .5f) * .05f * w
            row.x = row.x.coerceIn(-.38f * w / fit, .38f * w / fit - row.width)
        }
        val text = track.words[card.ghost].text
        val ghost = if (upper) text.uppercase() else text
        paint.typeface = base
        paint.textSize = .44f * unit
        paint.letterSpacing = 0f
        val ghostSize = paint.textSize * min(1f, 1.2f * w / paint.measureText(ghost).coerceAtLeast(1f))
        paint.textSize = ghostSize
        return Block(first, rows, hero, wide, tall, fit, ghost, ghostSize, paint.measureText(ghost)).also { blocks.add(it) }
    }

    private fun measureRow(row: KRow, layout: KLayout): Row {
        val hero = row.tier == KTier.HERO
        val small = row.tier == KTier.SMALL
        val vertical = style == KineticStyle.EDIT && layout == KLayout.SIDE && hero
        val maxSize = unit * when {
            cascadeMode -> if (hero) .20f else if (small) .046f else .10f
            fade -> if (hero) .24f else if (small) .042f else .12f
            vertical -> .18f
            hero -> if (layout == KLayout.HERO) .34f else .24f
            small -> .055f
            else -> .13f
        }
        val maxWidth = when {
            cascadeMode -> unit * .58f * .9f
            fade -> .76f * w
            vertical -> .68f * h
            layout == KLayout.SIDE -> .56f * w
            else -> .68f * w
        }
        val tokens = ArrayList<Token>(row.to - row.from + 1)
        val display = if (hero && style == KineticStyle.EDIT && mood == KineticMood.HIPHOP) heroTypeface else null
        var shaped = false
        for (i in row.from..row.to) {
            val raw = track.words[i].text
            val text = if ((style == KineticStyle.EDIT && upper && display == null) || (fade && small)) raw.uppercase() else raw
            shaped = shaped || joinedScript(text)
            tokens.add(Token(i, text, TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length), 0f, 0f))
        }
        val face = when {
            fade && (small || shaped || (hero && tokens.first().text.none { it.isLowerCase() })) -> fadeSerif ?: Typeface.SERIF
            fade && hero -> script
            fade -> base
            display != null && !shaped -> display
            hero || row.heavy || cascadeMode -> Typeface.create(base, base.style or Typeface.BOLD)
            else -> base
        }
        val spacing = when {
            shaped -> 0f
            fade -> if (small) .32f else 0f
            small -> .07f
            cascadeMode -> -.02f
            mood == KineticMood.ELECTRONIC -> .04f
            mood == KineticMood.HIPHOP -> .01f
            mood == KineticMood.ROCK || mood == KineticMood.POP -> -.02f
            else -> 0f
        }
        paint.typeface = face
        paint.letterSpacing = spacing
        paint.textSize = maxSize
        val gap = if (style == KineticStyle.EDIT) .28f else .26f
        var width = 0f
        for (token in tokens) {
            if (width > 0f) width += paint.textSize * gap
            token.left = width
            token.width = paint.measureText(token.text)
            width += token.width
        }
        val shrink = min(1f, maxWidth / width.coerceAtLeast(1f))
        val size = maxSize * shrink
        for (token in tokens) {
            if (tokens.first().rtl) token.left = width - token.left - token.width
            token.left *= shrink
            token.width *= shrink
        }
        paint.textSize = size
        val height = size * when {
            shaped -> 1.34f
            fade && hero -> 1.3f
            fade -> 1.08f
            else -> 1f
        }
        val baseline = (height - paint.descent() - paint.ascent()) * .5f
        return Row(tokens, face, spacing, small, vertical, size, width * shrink, height, baseline)
    }

    private fun Paint.useRow(row: Row) {
        typeface = row.font
        textSize = row.size
        letterSpacing = row.spacing
        style = Paint.Style.FILL
    }

    private fun elapsed(index: Int) = now - track.words[index].startMs + track.motion[index].leadMs
    private fun Float.fraction() = coerceIn(0f, 1f)
    private fun opacity(value: Float) = (255f * value.fraction()).toInt()

    // Homography of a plane rotated about its local X or Y axis. Reusing the same matrix
    // avoids needing bitmaps for the two cube faces, the camera tilt and the flip entrance.
    private val matrix = Matrix()
    private val coefficients = FloatArray(9).apply { this[8] = 1f }

    private fun fold(degrees: Float, horizontal: Boolean, depth: Float) {
        val angle = degrees * (.01745329252f)
        val shrink = cos(angle)
        val perspective = sin(angle) / depth
        coefficients[0] = if (horizontal) shrink else 1f
        coefficients[4] = if (horizontal) 1f else shrink
        coefficients[6] = if (horizontal) perspective else 0f
        coefficients[7] = if (horizontal) 0f else perspective
        matrix.setValues(coefficients)
        canvas.concat(matrix)
    }

    private fun cards() {
        val index = track.cardIndex(active)
        val card = track.cards[index]
        canvas.save()
        canvas.translate(w * .5f, h * .5f)
        var parallax = 0f
        if (!fade && !still) {
            val camera = track.camera(now, amount)
            parallax = camera.x * .01f * w
            val kick = amount * beat
            val scale = camera.scale + kick * if (mood == KineticMood.HIPHOP) .055f else .03f
            canvas.translate(4 * parallax, camera.y * .01f * h - kick * unit * .004f)
            fold(camera.tilt, true, w * 1.4f)
            canvas.rotate(camera.roll)
            canvas.scale(scale, scale)
        }
        if (!fade && mood == KineticMood.ROCK) {
            canvas.save()
            canvas.translate(-3f * parallax, 0f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = unit * .012f
            paint.color = accent
            for (i in dots.indices) {
                paint.alpha = (i + 1) * 5
                canvas.drawPoints(dots[i], paint)
            }
            paint.strokeCap = Paint.Cap.BUTT
            canvas.restore()
        }
        val age = elapsed(card.from)
        val duration = if (fade) 450 else 90
        if (index > 0 && age < duration && (fade || !still) && card.startMs - track.cards[index - 1].endMs < 3000L) {
            val t = accelerating.getInterpolation((age.toFloat() / duration).fraction())
            renderCard(index - 1, parallax, t, outgoing = true)
        }
        renderCard(index, parallax, 0f, outgoing = false)
        canvas.restore()
    }

    // Rock's halftone has a clear centre. Four precomputed rings need four draw calls.
    private val dots by lazy(LazyThreadSafetyMode.NONE) {
        val step = maxOf(unit * .032f, w / 90, h / 90)
        val cols = (.62f * w / step).toInt()
        val rows = (.62f * h / step).toInt()
        val groups = Array(4) { FloatArray(2 * (2 * cols + 1) * (2 * rows + 1)) }
        val count = IntArray(4)
        for (row in -rows..rows) for (col in -cols..cols) {
            val x = col * step
            val y = row * step
            val radius = x * x / (w * w) + y * y / (h * h)
            if (radius < .04f) continue
            val ring = min(3, ((radius - .04f) * 13f).toInt())
            groups[ring][count[ring]++] = x
            groups[ring][count[ring]++] = y
        }
        Array(4) { groups[it].copyOf(count[it]) }
    }

    private fun renderCard(index: Int, parallax: Float, exit: Float, outgoing: Boolean) {
        val card = track.cards[index]
        val block = block(index)
        val dir = track.motion[card.from].dir
        canvas.save()
        if (!fade) {
            if (!outgoing) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = unit * .002f
                paint.color = Color.WHITE
                paint.alpha = opacity(.1f * if (still) 1f else (elapsed(card.from) / 80f).fraction())
                paint.typeface = base
                paint.letterSpacing = 0f
                paint.textSize = block.ghostSize
                val x = (1 - card.align) * w * .18f - 3 * parallax - block.ghostWidth * .5f
                drawStamp(block, block.backdrop, block.ghost, x, paint.textSize * .35f, .5f, 256 * 1024)
            }
            val whip = if (card.whip && !still && !outgoing) 1f - soften.getInterpolation((elapsed(card.from) / 110f).fraction()) else 0f
            canvas.translate(dir * (.06f * whip - .05f * exit) * w, (card.shift - 1) * .06f * h)
            if (card.tilt && !still) canvas.rotate(-3f)
        } else if (!still) canvas.translate(0f, -.022f * unit * exit)
        val fit = block.fit * (if (fade) 1f else 1f - .03f * exit)
        canvas.scale(fit, fit)
        for (i in block.rows.indices) {
            val row = block.rows[i]
            canvas.save()
            if (row.vertical) {
                val dirSide = if (card.align == 0) 1f else -1f
                canvas.translate(dirSide * w * .35f / fit, 0f)
                canvas.rotate(90f * dirSide)
                canvas.translate(-row.width * .5f, -row.height * .5f)
            } else canvas.translate(row.x, row.y)
            paint.useRow(row)
            for (k in row.words.indices) {
                val token = row.words[k]
                if (token.index > active) break
                canvas.save()
                canvas.translate(token.left, row.baseline)
                val alpha = (1f - exit) * if (row.small) .76f else .98f
                val hero = token.index == block.hero
                if (fade) fadeWord(token, alpha, exit)
                else editWord(block, token, card.align, hero, alpha, parallax, outgoing)
                canvas.restore()
            }
            canvas.restore()
        }
        canvas.restore()
    }

    // A tiny pre-blurred alpha mask per word, reused for bass glow and both fade transitions.
    private fun halo(token: Token, color: Int, alpha: Float) {
        if (alpha < .005f) return
        val pad = .08f * unit
        val top = paint.ascent() - pad
        val width = token.width + pad * 2f
        val height = paint.descent() + pad - top
        val mask = token.halo ?: run {
            val scale = minOf(.25f, 396f / width, 315f / height)
            val bitmap = Bitmap.createBitmap((width * scale).toInt() + 1, (height * scale).toInt() + 1, Bitmap.Config.ALPHA_8)
            val ink = Paint(paint).apply {
                this.color = Color.WHITE
                textSize *= scale
                maskFilter = BlurMaskFilter(maxOf(.5f, .011f * unit * scale), BlurMaskFilter.Blur.NORMAL)
            }
            Canvas(bitmap).drawText(token.text, pad * scale, -top * scale, ink)
            token.halo = bitmap
            bitmap
        }
        dest.set(-pad, top, token.width + pad, top + height)
        haloPaint.color = color
        haloPaint.alpha = opacity(alpha)
        canvas.drawBitmap(mask, null, dest, haloPaint)
    }

    private fun fadeWord(token: Token, alpha: Float, exit: Float) {
        val fresh = token.index == active
        val t = if (fresh) soften.getInterpolation((elapsed(active) / 320f).fraction()) else 1f
        val dim = if (fresh) 1f else .8f
        val a = dim * alpha * t
        val softness = if (still) 0f else maxOf(exit, 1f - t)
        canvas.translate(0f, unit * .009f * softness)
        if (fresh && !still) halo(token, accent, (.58f + .4f * beat) * a)
        halo(token, Color.WHITE, a * softness)
        paint.color = Color.WHITE
        paint.alpha = opacity(a * (1f - softness))
        canvas.drawText(token.text, 0f, 0f, paint)
    }

    private fun editWord(block: Block, token: Token, align: Int, hero: Boolean, alpha: Float, depth: Float, outgoing: Boolean) {
        val i = token.index
        val current = i == active
        val motion = track.motion[i]
        val age = elapsed(i)
        val size = paint.textSize
        val color = if (hero) accent else Color.WHITE
        val lit = if (current) 1f else {
            val dim = if (mood == KineticMood.ROMANTIC) .62f else .5f
            dim + (1f - dim) * (1f - (elapsed(i + 1) / 120f).fraction())
        }
        var a = alpha * lit
        if (hero) {
            if (!still && motion.holdMs > 0L) {
                val s = 1f + .08f * landing.getInterpolation((age.toFloat() / motion.holdMs).fraction())
                canvas.scale(s, s, align * .5f * token.width, -.24f * size)
            }
            val p = if (still) 1f else soften.getInterpolation((age / 200f).fraction())
            val left = -.06f * size
            val full = token.width + .12f * size
            val x = left + if (token.rtl) full * (1f - p) else 0f
            paint.color = accent
            paint.alpha = opacity(a)
            val y = paint.descent() * .72f
            canvas.drawRect(x, y, x + full * p, y + size * .077f, paint)
        }
        if (!outgoing && !still) {
            paint.color = color
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(1f, unit * .001f)
            paint.alpha = opacity(.2f * a * (age / 120f).fraction())
            drawStamp(block, token.echo, token.text, unit * .009f - 1.6f * depth, unit * .009f, .67f, 128 * 1024)
            paint.style = Paint.Style.FILL
        }
        if (current && !still && age < motion.durMs) {
            a *= entrance(motion, (age.toFloat() / maxOf(1L, motion.durMs)).fraction(), token.width, size)
        }
        if (hero && glow && !still) halo(token, accent, .66f * a)
        paint.color = color
        paint.alpha = opacity(a)
        val progress = if (current) track.words[i].progress(now) else 1f
        if (progress < 1f) paint.alpha = opacity(a * .46f)
        drawStamp(block, token.ink, token.text)
        if (progress > 0f && progress < 1f) {
            val pad = size * .22f
            val position = if (token.rtl) (1f - progress) * token.width - pad else progress * token.width + pad
            paint.alpha = opacity(a)
            drawSweep(token, position)
        }
    }

    // The first 45% lands on the vocal, then the word rebounds and settles.
    private fun entrance(motion: KMotion, t: Float, width: Float, size: Float): Float {
        if (motion.entrance == KEntrance.CUT) return if (t < 1f) 0f else 1f
        val phase = if (t < .45f) 0 else if (t < .7f) 1 else 2
        val f = when (phase) {
            0 -> accelerating.getInterpolation(t / .45f)
            1 -> landing.getInterpolation((t - .45f) / .25f)
            else -> landing.getInterpolation((t - .7f) / .30f)
        }
        fun key(a: Float, b: Float, c: Float): Float = when (phase) {
            0 -> a + (b - a) * f
            1 -> b + (c - b) * f
            else -> c * (1f - f)
        }
        val dir = motion.dir
        val x = width * .5f
        val y = -size * .24f
        when (motion.entrance) {
            KEntrance.SLAM -> {
                canvas.translate(dir * size * key(.6f, -.035f, .012f), 0f)
                canvas.scale(1f + key(.25f, -.03f, .01f), 1f, x, y)
            }
            KEntrance.PUNCH, KEntrance.ZOOM, KEntrance.SNAP -> {
                val s = 1f + when (motion.entrance) {
                    KEntrance.PUNCH -> key(.5f, -.045f, .015f)
                    KEntrance.ZOOM -> key(-.8f, .06f, -.01f)
                    else -> {
                        canvas.rotate(key(-8f, 1.2f, -.4f), x, y)
                        key(.3f, -.035f, .01f)
                    }
                }
                canvas.scale(s, s, x, y)
            }
            KEntrance.RISE -> {
                canvas.clipRect(-size * .2f, -size * 1.2f, width + .2f * size, size * .4f)
                canvas.translate(0f, size * key(1.05f, -.05f, .015f))
            }
            KEntrance.DROP -> canvas.translate(0f, size * key(-.7f, .05f, -.015f))
            KEntrance.SOFT -> {
                val remaining = (1f - t) * (1f - t)
                canvas.translate(0f, .2f * remaining * size)
                val s = 1f - .04f * remaining
                canvas.scale(s, s, x, y)
                return .3f + .7f * (t / .45f).fraction()
            }
            KEntrance.SKEW -> {
                canvas.translate(dir * size * key(.5f, -.03f, 0f), 0f)
                canvas.skew(dir * key(-.445f, .052f, -.017f), 0f)
            }
            KEntrance.FLIP -> {
                canvas.translate(x, 0f)
                fold(key(-89f, 8f, -2f), false, unit)
                canvas.translate(-x, 0f)
            }
            KEntrance.STRETCH -> canvas.scale(1f + key(.3f, -.03f, .005f), 1f + key(-.95f, .07f, -.015f), x, 0f)
            KEntrance.CUT -> Unit
        }
        return 1f
    }

    // A face alternately leaves left and up. The hinge travels with the turn so the two
    // projections meet at the same edge all the way from the old line to the next one.
    private val faceOf by lazy(LazyThreadSafetyMode.NONE) {
        var face = -1
        IntArray(track.words.size) { i ->
            if (track.lineRange(i).first == i) face++
            face
        }
    }

    private fun turnLength(line: IntRange): Float =
        ((track.words[line.last].endMs - track.words[line.first].startMs) * .22f).coerceIn(160f, 500f)

    private fun joined(line: IntRange): Boolean = line.first > 0 &&
        track.words[line.first].startMs - track.words[line.first - 1].endMs < 3000L

    private fun cascade() {
        var line = track.lineRange(active)
        val next = track.lineRange(line.last + 1)
        if (!still && !next.isEmpty() && joined(next)) {
            val gap = track.words[next.first].startMs - track.words[line.last].endMs
            if (now >= track.words[next.first].startMs - min(turnLength(next), gap.toFloat())) line = next
        }
        val horizontal = faceOf[line.first] % 2 == 1
        val side = unit * .58f
        canvas.save()
        canvas.translate(w * .56f - side / 2f, h * .58f - side / 2f)
        var turn = 1f
        if (!still && joined(line)) {
            val previous = track.lineRange(line.first - 1)
            val gap = track.words[line.first].startMs - track.words[previous.last].endMs
            val duration = turnLength(line)
            val age = now - track.words[line.first].startMs + min(duration, maxOf(gap, track.motion[line.first].leadMs).toFloat())
            turn = turning.getInterpolation((age / duration).fraction())
            if (age < 250f && joined(previous)) {
                cubeFace(track.lineRange(previous.first - 1), !horizontal, side, 1f, true, .6f * (1f - age / 250f))
            }
            cubeFace(previous, horizontal, side, turn, true, 1f - .4f * turn)
        }
        cubeFace(line, horizontal, side, turn, false, 1f)
        canvas.restore()
    }

    private fun cubeFace(line: IntRange, horizontal: Boolean, side: Float, turn: Float, old: Boolean, alpha: Float) {
        val block = block(track.cardIndex(line.first), track.cardIndex(line.last))
        val pivot = side / 2f
        val hinge = side * (1f - turn)
        canvas.save()
        canvas.translate(if (horizontal) hinge else pivot, if (horizontal) pivot else hinge)
        fold(68f * (if (old) -turn else 1f - turn), horizontal, side * 2.4f)
        val offset = if (old) -side else 0f
        canvas.translate(if (horizontal) offset else -pivot, if (horizontal) -pivot else offset)
        val slide = if (old) turn else 0f
        val dx = if (horizontal) (side * .94f - block.width * block.fit) * slide else 0f
        val dy = if (horizontal) 0f else (side * .94f - block.height * block.fit) * slide
        canvas.translate(dx + .03f * side, dy + .03f * side)
        canvas.scale(block.fit, block.fit)
        for (r in block.rows.indices) {
            val row = block.rows[r]
            for (k in row.words.indices) {
                val token = row.words[k]
                if (!old && token.index > active) break
                paint.useRow(row)
                canvas.save()
                canvas.translate(token.left, row.y + row.baseline)
                val hollow = token.index == block.hero
                val strength = alpha * if (row.small) .75f else 1f
                paint.color = if (hollow) accent else Color.WHITE
                paint.alpha = opacity(strength)
                if (hollow) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = maxOf(1f, .035f * row.size)
                }
                if (token.index == active && !still && !old) {
                    cascadeLetters(block, token, row, strength)
                } else {
                    drawStamp(block, token.ink, token.text)
                }
                if (hollow && !joinedScript(token.text)) {
                    paint.typeface = script
                    paint.textSize = row.size * .30f
                    paint.style = Paint.Style.FILL
                    paint.letterSpacing = 0f
                    paint.alpha = opacity(strength)
                    canvas.translate(token.width - paint.measureText(token.text), row.size * .24f)
                    canvas.rotate(-8f)
                    drawStamp(block, token.echo, token.text)
                }
                canvas.restore()
            }
        }
        canvas.restore()
    }

    private fun cascadeLetters(block: Block, token: Token, row: Row, alpha: Float) {
        val age = elapsed(token.index)
        val lead = track.motion[token.index].leadMs
        val ends = token.ends ?: clusterEnds(token.text).also { token.ends = it }
        val step = ((lead + 50f) / ends.size).coerceIn(6f, 35f)
        // Let the font shape the full word once the letters settle. Very long strings
        // arrive together, just like joined scripts, to bound the per-frame work.
        if (ends.size > 32 || age >= 160f + ends.lastIndex * step) {
            drawStamp(block, token.ink, token.text)
            return
        }
        val offsets = token.offsets ?: FloatArray(ends.size) { i ->
            paint.measureText(token.text, 0, ends[i])
        }.also { token.offsets = it }
        var start = 0
        var x = 0f
        for (i in ends.indices) {
            val t = landing.getInterpolation(((age - i * step) / 160f).fraction())
            canvas.save()
            val cx = (x + offsets[i]) * .5f
            val cy = -.34f * row.size
            canvas.translate(0f, .35f * row.size * (1f - t))
            canvas.rotate(-14f * (1f - t), cx, cy)
            val scale = .8f + .2f * t
            canvas.scale(scale, scale, cx, cy)
            paint.alpha = opacity(alpha * (.4f + .6f * (t / .35f).fraction()))
            canvas.drawText(token.text, start, ends[i], x, 0f, paint)
            canvas.restore()
            start = ends[i]
            x = offsets[i]
        }
    }
}
