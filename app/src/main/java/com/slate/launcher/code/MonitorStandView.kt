package com.slate.launcher.code

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Unfolded: the stand the wide terminal window (the monitor) sits on, drawn onto the desk
 * picture in the same flat style as its keyboard and mouse - #2A2A2A body like the mouse, a
 * hard near-black shadow thrown down-left like theirs. Drawing only.
 */
class MonitorStandView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var monitor: RectF? = null
    private var scale = 1f

    fun setMonitor(r: RectF, scale: Float = 1f) {
        if (r == monitor && scale == this.scale) return
        monitor = RectF(r)
        this.scale = scale
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = monitor ?: return
        drawStand(canvas, r, resources.displayMetrics.density, scale)
    }

    companion object {
        private val BODY = Color.parseColor("#2A2A2A")
        private val BODY_DARK = Color.parseColor("#222224")
        private val HIGHLIGHT = Color.parseColor("#38383B")
        private val SHADOW = Color.parseColor("#0B0A0E")
        private val ACCENT = Color.parseColor("#E0244F")   // the mouse wheel's red

        /** The stand under [monitor] (screen coordinates); also used for the lock wallpaper. */
        fun drawStand(c: Canvas, monitor: RectF, density: Float, scale: Float = 1f) {
            // [scale] < 1: the cover screen's smaller stand.
            val d = density * scale
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val cx = monitor.centerX()
            val neckH = (monitor.height() * 0.17f * scale).coerceIn(44 * d, 96 * d)
            val neckTopW = (monitor.width() * 0.055f * scale).coerceIn(26 * d, 60 * d)
            val neckBotW = neckTopW * 1.35f
            val baseW = (monitor.width() * 0.30f * scale).coerceIn(140 * d, 360 * d)
            val baseH = 13 * d
            val top = monitor.bottom - 6 * d          // tucked behind the window's bottom edge
            val neckBottom = monitor.bottom + neckH
            val sx = -5 * d
            val sy = 6 * d                            // shadow offset, down-left like the rest

            fun neck(dx: Float, dy: Float) = Path().apply {
                moveTo(cx - neckTopW / 2 + dx, top + dy)
                lineTo(cx + neckTopW / 2 + dx, top + dy)
                lineTo(cx + neckBotW / 2 + dx, neckBottom + dy)
                lineTo(cx - neckBotW / 2 + dx, neckBottom + dy)
                close()
            }
            val base = RectF(cx - baseW / 2, neckBottom - 2 * d, cx + baseW / 2, neckBottom - 2 * d + baseH)

            // Shadows first, so neither part's shadow lands on the other.
            p.color = SHADOW
            c.drawPath(neck(sx, sy), p)
            c.drawRoundRect(RectF(base).apply { offset(sx, sy) }, baseH / 2, baseH / 2, p)

            // Neck: body with a lit left face and a cable notch.
            p.color = BODY
            c.drawPath(neck(0f, 0f), p)
            p.color = HIGHLIGHT
            c.save()
            c.clipPath(neck(0f, 0f))
            c.drawRect(cx - neckBotW / 2, top, cx - neckBotW / 2 + 3 * d, neckBottom, p)
            c.restore()
            p.color = BODY_DARK
            val notchW = neckTopW * 0.36f
            val notchTop = top + neckH * 0.38f
            c.drawRoundRect(
                RectF(cx - notchW / 2, notchTop, cx + notchW / 2, notchTop + neckH * 0.26f),
                notchW / 2, notchW / 2, p,
            )

            // Base plate: body, top highlight, and a tiny power light in the mouse's red.
            p.color = BODY
            c.drawRoundRect(base, baseH / 2, baseH / 2, p)
            p.color = HIGHLIGHT
            c.drawRoundRect(
                RectF(base.left + baseH / 2, base.top, base.right - baseH / 2, base.top + 2.5f * d),
                d, d, p,
            )
            p.color = ACCENT
            c.drawCircle(base.right - baseH * 1.1f, base.centerY() + d, 1.8f * d, p)
        }
    }
}
