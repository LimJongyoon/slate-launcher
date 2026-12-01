package com.slate.launcher.code

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView

/**
 * A thin terminal-style scrollbar on the right edge of the app list. It shows while the list
 * moves and fades out after a moment; drag the thumb (or tap the track) to jump. While
 * dragging, a small `[42/189]`-style position tag rides next to the thumb.
 */
@SuppressLint("ViewConstructor")
class TermScrollBar(context: Context, private val scroll: ScrollView) : View(context) {

    var typeface: Typeface? = null
        set(v) { field = v; label.typeface = v }

    /** Rows of the list, for the position tag (null hides the tag). */
    var rowCount: () -> Int? = { null }

    private val d = resources.displayMetrics.density
    private val green = Color.parseColor("#16C60C")
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2A2A") }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = green }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textSize = 11 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = green }
    private var dragging = false
    private val hide = Runnable { if (!dragging) animate().alpha(0f).setDuration(350).start() }

    init {
        alpha = 0f
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> reveal() }
    }

    private fun content() = scroll.getChildAt(0)?.height ?: 0
    private fun viewport() = scroll.height - scroll.paddingTop - scroll.paddingBottom
    private fun maxScroll() = (content() - viewport()).coerceAtLeast(0)
    fun scrollable() = maxScroll() > 0

    fun reveal() {
        if (!scrollable()) return
        removeCallbacks(hide)
        animate().cancel()
        alpha = 1f
        invalidate()
        postDelayed(hide, 1100)
    }

    private fun thumbRect(): RectF {
        val pad = 6 * d
        val h = height - 2 * pad
        val th = (h * viewport().toFloat() / content().coerceAtLeast(1)).coerceIn(28 * d, h)
        val top = pad + (h - th) * (scroll.scrollY.toFloat() / maxScroll().coerceAtLeast(1))
        val w = if (dragging) 6 * d else 3 * d
        val right = width - 4 * d
        return RectF(right - w, top, right, top + th)
    }

    override fun onDraw(canvas: Canvas) {
        if (!scrollable()) return
        val r = thumbRect()
        val x = r.centerX()
        canvas.drawRect(x - 0.5f * d, 6 * d, x + 0.5f * d, height - 6 * d, track)
        canvas.drawRoundRect(r, 3 * d, 3 * d, thumb)
        if (dragging) {
            val rows = rowCount() ?: return
            val frac = scroll.scrollY.toFloat() / maxScroll().coerceAtLeast(1)
            val at = (1 + frac * (rows - 1)).toInt().coerceIn(1, rows)
            val text = "$at/$rows"
            val tw = label.measureText(text) + 12 * d
            val th = label.textSize + 8 * d
            val cy = r.centerY().coerceIn(th / 2, height - th / 2)
            val box = RectF(r.left - 10 * d - tw, cy - th / 2, r.left - 10 * d, cy + th / 2)
            canvas.drawRoundRect(box, 4 * d, 4 * d, tagBg)
            canvas.drawText(text, box.centerX(), cy + label.textSize / 3, label)
        }
    }

    private fun jumpTo(y: Float) {
        val pad = 6 * d
        val r = thumbRect()
        val travel = (height - 2 * pad - r.height()).coerceAtLeast(1f)
        val frac = ((y - pad - r.height() / 2) / travel).coerceIn(0f, 1f)
        scroll.scrollTo(0, (frac * maxScroll()).toInt())
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!scrollable()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Only the strip at the very edge is ours; elsewhere the list gets the touch.
                if (e.x < width - 22 * d) return false
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                reveal(); jumpTo(e.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) jumpTo(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                invalidate()
                reveal()
            }
        }
        return dragging
    }
}
