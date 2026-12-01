package com.slate.launcher.code

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.OverScroller
import kotlin.math.abs

/**
 * Minimal horizontal pager: every child is one full-width page. Horizontal drags are taken
 * from the children once they are clearly sideways, so vertical list scrolling, taps and
 * long-presses inside a page keep working.
 */
class HomePager @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    var onPageChanged: ((Int) -> Unit)? = null

    var currentPage = 0
        private set

    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4
    private var velocity: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false
    private var pendingInitialPage = -1
    private var lastWidth = 0

    fun setInitialPage(page: Int) {
        // currentPage must be right immediately: the host styles its tabs from it before the
        // first layout pass, and only the scroll offset has to wait for a width.
        currentPage = page
        if (width == 0) pendingInitialPage = page else snapTo(page, animate = false)
    }

    fun snapTo(page: Int, animate: Boolean = true) {
        val target = page.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        val dx = target * width - scrollX
        if (animate) {
            scroller.startScroll(scrollX, 0, dx, 0, 280)
            postInvalidateOnAnimation()
        } else {
            scroller.forceFinished(true)
            scrollTo(target * width, 0)
        }
        if (target != currentPage) {
            currentPage = target
            onPageChanged?.invoke(target)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        for (i in 0 until childCount) {
            getChildAt(i).layout(i * w, 0, (i + 1) * w, b - t)
        }
        if (pendingInitialPage >= 0 && w > 0) {
            val p = pendingInitialPage
            pendingInitialPage = -1
            currentPage = p
            scrollTo(p * w, 0)
        } else if (w > 0 && w != lastWidth) {
            // Window resized (e.g. move/resize mode): any running snap was computed for the
            // old width, so drop it and pin the current page exactly.
            scroller.forceFinished(true)
            scrollTo(currentPage * w, 0)
        } else if (changed && w > 0 && scroller.isFinished) {
            scrollTo(currentPage * w, 0)
        }
        lastWidth = w
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, 0)
            postInvalidateOnAnimation()
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; lastX = ev.x
                // A touch during a running snap is NOT taken from the children: a quick
                // vertical swipe right after a page switch must still reach the list / the
                // screen gestures. The snap keeps going until this turns into a sideways drag.
                dragging = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(ev)
                val dx = ev.x - downX
                val dy = ev.y - downY
                // Decide at the plain touch slop: the app list (ScrollView) claims a drag at
                // the same slop, so waiting for 1.5x let quick slightly-diagonal swipes in
                // Apps get stolen as list scrolls.
                if (!dragging && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.2f &&
                    // A widget stack (itself a pager) under the finger flips first; only at
                    // its first/last widget does the swipe change this pager's page.
                    !childCanScroll(this, dx.toInt(), downX, downY)
                ) {
                    dragging = true
                    scroller.forceFinished(true)
                    lastX = ev.x
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) {
                    velocity?.recycle(); velocity = null
                }
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (velocity == null) velocity = VelocityTracker.obtain()
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; lastX = ev.x
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(ev.x - downX) > touchSlop) {
                    dragging = true
                    scroller.forceFinished(true)
                }
                if (dragging) {
                    val delta = (lastX - ev.x).toInt()
                    val max = (childCount - 1) * width
                    // Rubber-band at the ends.
                    val next = scrollX + delta
                    val damped = if (next < 0 || next > max) scrollX + delta / 3 else next
                    scrollTo(damped, 0)
                    lastX = ev.x
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vt = velocity
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                val base = if (width > 0) scrollX.toFloat() / width else 0f
                val target = when {
                    // Not a drag (a tap on empty space, maybe mid-snap): keep the page.
                    !dragging -> currentPage
                    vx < -minFling -> currentPage + 1
                    vx > minFling -> currentPage - 1
                    else -> Math.round(base)
                }
                dragging = false
                vt?.recycle(); velocity = null
                snapTo(target)
            }
        }
        return true
    }

    fun pageView(index: Int): View? = getChildAt(index)

    /** As a nested pager (a widget stack): it can scroll while there is a page that way. */
    override fun canScrollHorizontally(direction: Int): Boolean =
        if (direction > 0) currentPage < childCount - 1 else currentPage > 0

    /** Is there a view under ([x], [y]) inside [v] that scrolls sideways against [dx]? */
    private fun childCanScroll(v: ViewGroup, dx: Int, x: Float, y: Float): Boolean {
        for (i in v.childCount - 1 downTo 0) {
            val c = v.getChildAt(i)
            if (c.visibility != VISIBLE) continue
            val cx = x + v.scrollX - c.left - c.translationX
            val cy = y + v.scrollY - c.top - c.translationY
            if (cx < 0 || cy < 0 || cx >= c.width || cy >= c.height) continue
            if (c.canScrollHorizontally(-dx)) return true
            if (c is ViewGroup && childCanScroll(c, dx, cx, cy)) return true
        }
        return false
    }
}
