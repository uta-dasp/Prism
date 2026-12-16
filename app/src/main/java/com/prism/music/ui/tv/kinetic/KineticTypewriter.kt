// Adapted from Dot-Play (0c73d0cf), KineticLyrics.tsx and CascadeLyrics.tsx.
// Copyright (c) 2026 Ansh Bhatt. MIT license, see the bundled open-source notices.
package com.prism.music.ui.tv.kinetic

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.ceil
import kotlin.math.max

// Reveal joined scripts in one piece. A cut in the middle of a cluster can lose vowel marks.
internal fun joinedScript(text: String): Boolean = text.any {
    it in '\u0590'..'\u109f' || it in '\u1780'..'\u17ff' || it in '\u200c'..'\u200d' ||
        it in '\ua980'..'\ua9df' || it in '\ufb1d'..'\ufdff' || it in '\ufe70'..'\ufeff'
}

/** Character ends, in UTF-16 offsets usable by both Canvas and StaticLayout. */
internal fun clusterEnds(text: String): IntArray {
    if (joinedScript(text) || text.isEmpty()) return intArrayOf(text.length)
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    val cuts = IntArray(text.length)
    var count = 0
    var offset = iterator.next()
    while (offset != BreakIterator.DONE) {
        cuts[count++] = offset
        offset = iterator.next()
    }
    return cuts.copyOf(count)
}

/**
 * Layout both lines once, including all upcoming words. Keeping the layout intact lets
 * Android position the cursor with the right paragraph direction even in bilingual songs.
 */
internal class KineticTypewriter {
    private class Line(val range: IntRange, track: KTimeline, width: Int, size: Float, face: Typeface) {
        val starts = IntArray(range.count())
        val words = buildString {
            for (i in range) {
                if (isNotEmpty()) append(' ')
                starts[i - range.first] = length
                append(track.words[i].text)
            }
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size
            typeface = face
            color = Color.WHITE
            if (!joinedScript(words)) letterSpacing = .02f
        }
        val layout = StaticLayout.Builder.obtain(words, 0, words.length, paint, width)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(true)
            .build()
    }

    private var current: Line? = null
    private var previous: Line? = null
    private var revealing = -1
    private var ends = IntArray(0)
    private var shown = -1
    private var row = 0
    private var cursor = 0f
    private val visible = Path()
    private val caret = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(
        canvas: Canvas, width: Float, height: Float, track: KTimeline, active: Int,
        time: Long, face: Typeface, accent: Int, still: Boolean,
    ) {
        val unit = minOf(width, height)
        val size = unit * .08f
        val w = (width * .82f - size).toInt().coerceAtLeast(1)
        if (current == null || active !in current!!.range) {
            val range = track.lineRange(active)
            val bold = Typeface.create(face, Typeface.BOLD)
            current = Line(range, track, w, size, bold)
            previous = if (range.first > 0) Line(track.lineRange(range.first - 1), track, w, unit * .034f, face) else null
            revealing = -1
        }
        val line = current ?: return
        val layout = line.layout
        val word = track.words[active]
        if (revealing != active) {
            revealing = active
            ends = clusterEnds(word.text)
            shown = -1
        }
        val count = max(1, ceil(word.progress(time) * ends.size).toInt()).coerceAtMost(ends.size)
        val end = line.starts[active - line.range.first] + ends[count - 1]
        if (shown != end) {
            shown = end
            row = layout.getLineForOffset(max(0, end - 1))
            cursor = layout.getPrimaryHorizontal(end)
            visible.rewind()
            layout.getSelectionPath(0, end, visible)
        }
        // Keep a moving window for unusually long, wrapped lines.
        val first = (row - 3).coerceAtLeast(0)
        val last = minOf(first + 3, layout.lineCount - 1)
        val top = layout.getLineTop(first)
        val block = layout.getLineBottom(last) - top
        val y = (height - block) / 2f + .04f * unit
        val x = (width - w) / 2f
        previous?.let { prev ->
            prev.paint.alpha = 82
            canvas.save()
            canvas.translate(x, y - .024f * unit)
            canvas.clipRect(-size, -height * .16f, w + size, 0f)
            canvas.translate(0f, -prev.layout.height.toFloat())
            prev.layout.draw(canvas)
            canvas.restore()
        }
        val t = ((time - track.words[line.range.first].startMs) / 340f).coerceIn(0f, 1f)
        val drift = if (still) 0f else .4f * size * (1f - t) * (1f - t) * (1f - t)
        canvas.save()
        canvas.translate(x, y + drift - top)
        canvas.clipRect(-size, top.toFloat(), w + size, (top + block).toFloat())
        canvas.save()
        canvas.clipPath(visible)
        layout.draw(canvas)
        canvas.restore()
        if (still || (time % 1050L) < 525L) {
            val left = cursor + if (layout.getParagraphDirection(row) < 0) -.58f * size else .08f * size
            val bottom = layout.getLineBaseline(row) + .1f * size
            caret.color = accent
            canvas.drawRect(left, bottom - .92f * size, left + .5f * size, bottom, caret)
        }
        canvas.restore()
    }
}
