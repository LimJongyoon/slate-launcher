package com.slate.launcher.code

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * A webcam standing on the top edge of the home window (the monitor), drawn in the same flat
 * style as the stand, keyboard and mouse: #2A2A2A body, a 1-2dp lit top edge, a hard
 * near-black shadow thrown down-left, and a tiny light in the mouse wheel's red.
 * Tap it to open the camera (wired in MainActivity).
 *
 * The view is a little bigger than the drawing so it has a comfortable touch target;
 * [place] positions it so the body floats just above the window's top edge and only the clip's small lip hangs over it.
 */
class WebcamView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var scale = 1f

    private val d get() = resources.displayMetrics.density * scale
    private val pad get() = PAD_DP * d
    private val bodyW get() = BODY_W_DP * d
    private val bodyH get() = BODY_H_DP * d

    /** Width/height the view needs at the current scale. */
    fun viewW() = (bodyW + 2 * pad).toInt()
    fun viewH() = (pad + bodyH + (GAP_DP + LIP_DP) * d).toInt()

    /** Left/top (in the parent's coordinates) that put the cam centred on [cx], on [monitorTop]. */
    fun leftFor(cx: Float) = (cx - viewW() / 2f).toInt()
    fun topFor(monitorTop: Float) = (monitorTop - pad - bodyH - GAP_DP * d).toInt()

    fun setScale(s: Float) {
        if (s == scale) return
        scale = s
        requestLayout(); invalidate()
    }

    override fun onDraw(c: Canvas) {
        val d = d
        val sx = -3 * d
        val sy = 3.5f * d                          // shadow offset, down-left like the stand
        val body = RectF(pad, pad, pad + bodyW, pad + bodyH)
        val cx = body.centerX()
        val clipW = bodyW * 0.42f
        val clip = RectF(cx - clipW / 2, body.bottom - 2 * d, cx + clipW / 2, body.bottom + (GAP_DP + LIP_DP) * d)
        val r = bodyH / 2

        // Shadows first.
        p.color = SHADOW
        // The body's shadow stops at its own bottom so the gap above the window stays clear.
        c.save()
        c.clipRect(0f, 0f, width.toFloat(), body.bottom)
        c.drawRoundRect(RectF(body).apply { offset(sx, sy) }, r, r, p)
        c.restore()

        // Lip: the clip's front flap, hanging just over the window's top edge like a real one.
        p.color = BODY_DARK
        c.drawRoundRect(clip, 2 * d, 2 * d, p)
        p.color = HIGHLIGHT
        c.drawRect(clip.left, body.bottom, clip.left + 1.5f * d, clip.bottom - 1.5f * d, p)

        // Body: a pill with a lit top edge.
        p.color = BODY
        c.drawRoundRect(body, r, r, p)
        p.color = HIGHLIGHT
        c.drawRoundRect(
            RectF(body.left + r, body.top, body.right - r, body.top + 2 * d), d, d, p,
        )

        // Lens: dark ring, glass, and a small glint.
        val ly = body.centerY() + 0.5f * d
        p.color = HIGHLIGHT
        c.drawCircle(cx, ly, bodyH * 0.36f, p)
        p.color = SHADOW
        c.drawCircle(cx, ly, bodyH * 0.27f, p)
        p.color = LENS
        c.drawCircle(cx, ly, bodyH * 0.15f, p)
        p.color = GLINT
        c.drawCircle(cx - bodyH * 0.09f, ly - bodyH * 0.09f, 0.9f * d, p)

        // Activity light on the right, like the stand's power light; a mic grille on the left.
        p.color = ACCENT
        c.drawCircle(body.right - r, ly, 1.6f * d, p)
        p.color = BODY_DARK
        for (i in 0..2) c.drawCircle(body.left + r - 2.5f * d + i * 2.5f * d, ly, 0.8f * d, p)
    }

    companion object {
        private const val PAD_DP = 8f
        private const val BODY_W_DP = 56f
        private const val BODY_H_DP = 18f
        /** How far the clip's lip hangs over the window's top edge. */
        private const val LIP_DP = 3f
        /** Space between the body and the window's top edge (the clip bridges it). */
        private const val GAP_DP = 2.5f

        private val BODY = Color.parseColor("#2A2A2A")
        private val BODY_DARK = Color.parseColor("#222224")
        private val HIGHLIGHT = Color.parseColor("#38383B")
        private val SHADOW = Color.parseColor("#0B0A0E")
        private val LENS = Color.parseColor("#1C2A44")
        private val GLINT = Color.parseColor("#8FA3C8")
        private val ACCENT = Color.parseColor("#E0244F")
    }
}
