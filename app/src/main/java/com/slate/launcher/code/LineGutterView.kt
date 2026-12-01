package com.slate.launcher.code

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * Editor-style line numbers. Draws one number per visual row of [target]'s children, lined
 * up with each row's text baseline. Must share a parent (and therefore a coordinate space)
 * with [target].
 */
class LineGutterView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var target: ViewGroup? = null
        set(value) {
            field?.removeOnLayoutChangeListener(relayout)
            field = value
            value?.addOnLayoutChangeListener(relayout)
            invalidate()
        }

    private val relayout = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6E7681")
        textAlign = Paint.Align.RIGHT
        textSize = 12f * resources.displayMetrics.scaledDensity
    }

    fun setTypeface(tf: Typeface?) {
        paint.typeface = tf
        invalidate()
    }

    fun setTextSizeSp(sp: Float) {
        paint.textSize = sp * resources.displayMetrics.scaledDensity
        invalidate()
    }

    fun setNumberColor(color: Int) {
        paint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val t = target ?: return
        // Target may sit deeper in the tree than this view; walk up to our shared parent.
        var offsetY = -top
        var v: View = t
        while (true) {
            offsetY += v.top
            val p = v.parent as? View ?: break
            if (p === parent) break
            v = p
        }
        val x = width - paddingRight.toFloat()
        var line = 0
        var lastRowTop = Int.MIN_VALUE
        for (i in 0 until t.childCount) {
            val child = t.getChildAt(i)
            if (child.visibility != VISIBLE) continue
            if (child.top == lastRowTop) continue // same flow row
            lastRowTop = child.top
            line++
            val baseline = if (child is TextView && child.baseline > 0) {
                child.top + child.baseline
            } else {
                child.top + child.height / 2 + (paint.textSize / 3).toInt()
            }
            canvas.drawText(line.toString(), x, (offsetY + baseline).toFloat(), paint)
        }
    }
}
