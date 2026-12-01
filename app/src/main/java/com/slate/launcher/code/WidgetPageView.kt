package com.slate.launcher.code

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.SizeF
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.flexbox.FlexDirection
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One widget window: [id] is the widget on top, [stacked] the others in the same window (a
 * One UI style stack, swiped through sideways). Height in dp, width as % of the page (windows
 * < 100% sit side by side), and [dxDp]/[dyDp] how far the user dragged it from that spot.
 */
data class PlacedWidget(
    val id: Int,
    val heightDp: Int,
    val widthPct: Int = 100,
    val dxDp: Int = 0,
    val dyDp: Int = 0,
    val stacked: List<Int> = emptyList(),
) {
    val ids: List<Int> get() = listOf(id) + stacked

    /** This window minus one widget of its stack; null when that was the last one. */
    fun without(member: Int): PlacedWidget? {
        val rest = ids - member
        return if (rest.isEmpty()) null else copy(id = rest[0], stacked = rest.drop(1))
    }
}

/**
 * Widget placement per page, kept in its own prefs file so Slate's backup format is untouched.
 * Each window is `id[+id…]:height:width[:dx:dy]`; older entries without the extra parts load
 * as unstacked, unmoved windows.
 */
class WidgetStore(context: Context) {
    private val sp = context.getSharedPreferences("slate_code_widgets", Context.MODE_PRIVATE)

    fun load(page: String): MutableList<PlacedWidget> =
        (sp.getString(page, "") ?: "").split(",").mapNotNull { token ->
            val parts = token.split(":")
            val ids = parts.getOrNull(0).orEmpty().split("+").mapNotNull { it.toIntOrNull() }
            if (ids.isEmpty()) return@mapNotNull null
            PlacedWidget(
                id = ids[0],
                heightDp = parts.getOrNull(1)?.toIntOrNull() ?: 140,
                widthPct = parts.getOrNull(2)?.toIntOrNull()?.coerceIn(20, 100) ?: 100,
                dxDp = parts.getOrNull(3)?.toIntOrNull() ?: 0,
                dyDp = parts.getOrNull(4)?.toIntOrNull() ?: 0,
                stacked = ids.drop(1),
            )
        }.toMutableList()

    fun save(page: String, list: List<PlacedWidget>) {
        sp.edit().putString(
            page,
            list.joinToString(",") {
                "${it.ids.joinToString("+")}:${it.heightDp}:${it.widthPct}:${it.dxDp}:${it.dyDp}"
            }
        ).apply()
    }
}

/**
 * A wrapping area of real Android app widgets, each in its own floating app window (not a
 * terminal): a rounded card with a title bar carrying the widget's name. The host hides the
 * terminal chrome around this page, so the windows hang straight on the desk.
 *
 * - Long-press a window and drag: it moves (and stays there).
 * - Drop it onto another window: they become one stack; swipe sideways inside it to flip.
 * - Long-press without dragging: the widget menu (resize / move / unstack / remove).
 * - Tap the title bar: opens the widget's app. Long-press empty space: add a widget.
 */
@SuppressLint("ViewConstructor")
class WidgetPageView(
    context: Context,
    val pageKey: String,
    private val host: AppWidgetHost,
    private val store: WidgetStore,
    private val typeface: Typeface?,
    private val onAddRequested: (pageKey: String) -> Unit,
    /** [member] is the widget showing on top of the window's stack. */
    private val onWidgetMenu: (pageKey: String, index: Int, member: Int) -> Unit,
    /** True while a window is being dragged, so the screen's swipe gestures stay out of it. */
    private val onDragging: (Boolean) -> Unit = {},
) : ScrollView(context) {

    private val grid = FlexboxLayout(context).apply {
        flexDirection = FlexDirection.ROW
        flexWrap = FlexWrap.WRAP
        // Each window's own transparent padding is the margin: nothing extra here, so a
        // single window fills the page edge to edge.
        setPadding(0, 0, 0, 0)
        clipChildren = false
    }

    private class Win(
        val shell: WindowShell,
        val border: GradientDrawable,
        val index: Int,
        val stack: HomePager,
        val ids: List<Int>,
    )

    private val windows = mutableListOf<Win>()
    private val awm = AppWidgetManager.getInstance(context)

    /** Which widget of a stack is on top, by the window's first id. Lives as long as the view. */
    private val shown = mutableMapOf<Int, Int>()
    private var dropTarget: Win? = null

    init {
        isFillViewport = true
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        grid.isLongClickable = true
        grid.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onAddRequested(pageKey); true
        }
        rebuild()
    }

    fun rebuild() {
        grid.removeAllViews()
        windows.clear()
        dropTarget = null
        val list = store.load(pageKey)
        if (list.isEmpty()) {
            grid.addView(emptyWindow(), FlexboxLayout.LayoutParams(0, dp(160)).apply {
                flexBasisPercent = 1f
            })
        }
        list.forEachIndexed { index, placed ->
            val members = placed.ids.mapNotNull { id -> awm.getAppWidgetInfo(id)?.let { id to it } }
            if (members.isEmpty()) return@forEachIndexed
            val win = appWindow(index, placed, members)
            windows += win
            grid.addView(win.shell, paramsFor(placed))
            win.shell.tag = placed.heightDp
            win.shell.translationX = dp(placed.dxDp).toFloat()
            win.shell.translationY = dp(placed.dyDp).toFloat()
        }
    }

    private fun widgetFrame(id: Int, info: AppWidgetProviderInfo): WidgetFrame {
        val hv = host.createView(context.applicationContext, id, info)
        hv.setPadding(0, 0, 0, 0)
        val frame = WidgetFrame(context)
        frame.setPadding(dp(2), dp(2), dp(2), dp(2))
        // The widget's own default size: smaller frames scale it down instead of cutting.
        frame.designMinW = info.minWidth
        frame.designMinH = info.minHeight
        frame.addView(hv, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        frame.onSized = { wPx, hPx ->
            val d = resources.displayMetrics.density
            val w = wPx / d
            val h = hPx / d
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                hv.updateAppWidgetSize(Bundle(), listOf(SizeF(w, h)))
            } else {
                @Suppress("DEPRECATION")
                hv.updateAppWidgetSize(null, w.toInt(), h.toInt(), w.toInt(), h.toInt())
            }
        }
        return frame
    }

    /**
     * One window: a rounded card with its own title bar (traffic lights + the widget's name +
     * stack dots) and the widget(s) filling the body. The transparent outer padding is the gap
     * between windows and leaves room for the drop shadow.
     */
    private fun appWindow(
        index: Int,
        placed: PlacedWidget,
        members: List<Pair<Int, AppWidgetProviderInfo>>,
    ): Win {
        val labels = members.map { (_, info) ->
            runCatching { info.loadLabel(context.packageManager) }.getOrNull()
                ?: info.provider.packageName
        }
        val pkgs = members.map { it.second.provider.packageName }

        val border = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor(WINDOW_BODY_COLOR))
            setStroke(dp(1), Color.parseColor(WINDOW_BORDER_COLOR))
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = border
            clipToOutline = true
            elevation = dp(8).toFloat()
        }
        val stack = HomePager(context)
        members.forEach { (id, info) ->
            stack.addView(widgetFrame(id, info), ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        val first = placed.id
        val startAt = members.indexOfFirst { it.first == shown[first] }.coerceAtLeast(0)
        stack.setInitialPage(startAt)

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            background = LayerDrawable(arrayOf(
                ColorDrawable(Color.parseColor(TITLE_BAR_COLOR)),
                ColorDrawable(Color.parseColor(TITLE_BAR_HIGHLIGHT)),
            )).apply {
                setLayerHeight(1, dp(1))
                setLayerGravity(1, Gravity.TOP)
            }
            setOnClickListener {
                context.packageManager.getLaunchIntentForPackage(pkgs[stack.currentPage])?.let {
                    runCatching { context.startActivity(it) }
                }
            }
        }
        val dotsView = TextView(context).apply {
            text = SpannableStringBuilder("●  ●  ●").apply {
                listOf(0 to "#FF5F56", 3 to "#FFBD2E", 6 to "#27C93F").forEach { (i, c) ->
                    setSpan(ForegroundColorSpan(Color.parseColor(c)), i, i + 1, 0)
                }
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        }
        bar.addView(dotsView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val title = TextView(context).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#BBBBBB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = this@WidgetPageView.typeface
        }
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Right side: the stack's page dots, or an empty block balancing the traffic lights
        // so the title stays centred.
        dotsView.measure(0, 0)
        val pageDots = TextView(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            minWidth = dotsView.measuredWidth
        }
        bar.addView(pageDots, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        fun showPage(p: Int) {
            title.text = labels.getOrNull(p) ?: ""
            shown[first] = members[p].first
            if (members.size > 1) {
                pageDots.text = SpannableStringBuilder().apply {
                    members.indices.forEach { i ->
                        val st = length
                        append(if (i == p) "●" else "○")
                        setSpan(ForegroundColorSpan(
                            Color.parseColor(if (i == p) "#DDDDDD" else "#6A6A76")
                        ), st, st + 1, 0)
                        if (i < members.size - 1) append(" ")
                    }
                }
            }
        }
        showPage(startAt)
        stack.onPageChanged = { showPage(it) }

        card.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(TITLE_BAR_DP)
        ))
        card.addView(stack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        lateinit var win: Win
        val shell = WindowShell(context, object : WindowShell.Listener {
            override fun onLift(shell: WindowShell) {
                onDragging(true)
                border.setStroke(dp(2), Color.parseColor(LIFT_COLOR))
            }
            override fun onDrag(shell: WindowShell) = dragged(win)
            override fun onDrop(shell: WindowShell, moved: Boolean) {
                onDragging(false)
                border.setStroke(dp(1), Color.parseColor(WINDOW_BORDER_COLOR))
                dropped(win, moved)
            }
        }).apply {
            val g = dp(WINDOW_GAP_DP)
            setPadding(g, g, g, g)
            clipToPadding = false
            addView(card, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        win = Win(shell, border, index, stack, members.map { it.first })
        return win
    }

    /** Keep the dragged window on the page and light up the window it would stack onto. */
    private fun dragged(win: Win) {
        val s = win.shell
        val maxX = (grid.width - s.width).coerceAtLeast(0)
        val maxY = (maxOf(grid.height, height) - s.height).coerceAtLeast(0)
        s.translationX = (s.left + s.translationX).coerceIn(0f, maxX.toFloat()) - s.left
        s.translationY = (s.top + s.translationY).coerceIn(0f, maxY.toFloat()) - s.top
        val cx = s.left + s.translationX + s.width / 2f
        val cy = s.top + s.translationY + s.height / 2f
        val target = windows.firstOrNull { o ->
            o !== win &&
                cx >= o.shell.left + o.shell.translationX &&
                cx < o.shell.left + o.shell.translationX + o.shell.width &&
                cy >= o.shell.top + o.shell.translationY &&
                cy < o.shell.top + o.shell.translationY + o.shell.height
        }
        if (target !== dropTarget) {
            dropTarget?.border?.setStroke(dp(1), Color.parseColor(WINDOW_BORDER_COLOR))
            target?.border?.setStroke(dp(3), Color.parseColor(STACK_COLOR))
            if (target != null) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            dropTarget = target
        }
    }

    private fun dropped(win: Win, moved: Boolean) {
        val target = dropTarget
        dropTarget = null
        val list = store.load(pageKey)
        val me = list.getOrNull(win.index) ?: return rebuild()
        when {
            target != null -> {
                // Stack: the dragged window's widgets join the target's and show on top.
                val other = list.getOrNull(target.index) ?: return rebuild()
                list[target.index] = other.copy(stacked = other.stacked + me.ids)
                list.removeAt(win.index)
                shown[other.id] = me.id
                store.save(pageKey, list)
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                post { rebuild() }
            }
            moved -> {
                val d = resources.displayMetrics.density
                list[win.index] = me.copy(
                    dxDp = (win.shell.translationX / d).roundToInt(),
                    dyDp = (win.shell.translationY / d).roundToInt(),
                )
                store.save(pageKey, list)
            }
            else -> onWidgetMenu(pageKey, win.index, win.ids[win.stack.currentPage])
        }
    }

    /** No widgets yet: a dashed placeholder window saying how to add one. */
    private fun emptyWindow() = FrameLayout(context).apply {
        val g = dp(WINDOW_GAP_DP)
        setPadding(g, g, g, g)
        addView(TextView(context).apply {
            text = "빈 곳을 길게 눌러 위젯 추가"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8A8A96"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = this@WidgetPageView.typeface
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(0x66, 0x16, 0x16, 0x1A))
                setStroke(
                    dp(1), Color.parseColor(WINDOW_BORDER_COLOR), dp(8).toFloat(), dp(5).toFloat()
                )
            }
        }, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    /**
     * 0:widgets: the last window (the schedule) takes exactly the height the page has left,
     * so it is as big as it can be without running off the bottom. Smaller than its design
     * size the widget is scaled, not cropped (see WidgetFrame), so it always shows whole.
     */
    var fillLast = false

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!fillLast) return
        val last = windows.lastOrNull()?.shell ?: return
        val lp = last.layoutParams as? FlexboxLayout.LayoutParams ?: return
        val room = height - grid.paddingBottom - last.top - lp.bottomMargin
        if (room < dp(80)) return
        if (abs(lp.height - room) > dp(2)) {
            lp.height = room
            post { last.layoutParams = lp }
        }
    }

    /** Live preview while the size dialog is open; nothing is saved here. */
    fun previewSize(index: Int, heightDp: Int, widthPct: Int) {
        val win = windows.firstOrNull { it.index == index } ?: return
        win.shell.layoutParams = paramsFor(PlacedWidget(0, heightDp, widthPct))
    }

    private fun paramsFor(p: PlacedWidget) =
        FlexboxLayout.LayoutParams(0, dp(p.heightDp)).apply {
            // No margins: two 50% windows must fit one row exactly. The gap between them is
            // each window's own transparent padding instead (see appWindow()).
            flexBasisPercent = p.widthPct / 100f - 0.002f
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val WINDOW_GAP_DP = 5
        const val TITLE_BAR_DP = 24
        const val TITLE_BAR_COLOR = "#2C2C34"
        const val TITLE_BAR_HIGHLIGHT = "#4A4A56"
        const val WINDOW_BORDER_COLOR = "#44444F"
        const val WINDOW_BODY_COLOR = "#EB16161A"
        const val LIFT_COLOR = "#8A8A96"
        const val STACK_COLOR = "#16C60C"
    }
}

/**
 * The outer box of one window. Hold it still for a long-press and it lifts (bigger, above
 * the rest); dragging then moves it. Before the long-press fires every touch belongs to the
 * widget inside, so taps, scrolling and stack swipes work as usual.
 */
@SuppressLint("ViewConstructor")
class WindowShell(context: Context, private val listener: Listener) : FrameLayout(context) {
    interface Listener {
        fun onLift(shell: WindowShell)
        fun onDrag(shell: WindowShell)
        fun onDrop(shell: WindowShell, moved: Boolean)
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val timeout = ViewConfiguration.getLongPressTimeout().toLong()
    private var downX = 0f
    private var downY = 0f
    private var startTx = 0f
    private var startTy = 0f
    private var lifted = false
    private var moved = false

    private val lift = Runnable {
        lifted = true
        moved = false
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        parent?.requestDisallowInterceptTouchEvent(true)
        translationZ = 24 * resources.displayMetrics.density
        animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start()
        listener.onLift(this)
    }

    private fun begin(ev: MotionEvent) {
        lifted = false
        moved = false
        downX = ev.rawX; downY = ev.rawY
        startTx = translationX; startTy = translationY
        removeCallbacks(lift)
        postDelayed(lift, timeout)
    }

    private fun land(moved: Boolean) {
        lifted = false
        translationZ = 0f
        animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        listener.onDrop(this, moved)
    }

    private fun farFromDown(ev: MotionEvent) =
        abs(ev.rawX - downX) > slop || abs(ev.rawY - downY) > slop

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(ev)
            MotionEvent.ACTION_MOVE -> if (!lifted && farFromDown(ev)) removeCallbacks(lift)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!lifted) removeCallbacks(lift)
        }
        return lifted
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            // Reached when nothing inside took the touch (the gap around the card).
            MotionEvent.ACTION_DOWN -> begin(ev)
            MotionEvent.ACTION_MOVE -> {
                if (!lifted) {
                    if (farFromDown(ev)) removeCallbacks(lift)
                } else {
                    if (!moved && farFromDown(ev)) moved = true
                    if (moved) {
                        translationX = startTx + (ev.rawX - downX)
                        translationY = startTy + (ev.rawY - downY)
                        listener.onDrag(this)
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(lift)
                if (lifted) land(moved)
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(lift)
                if (lifted) {
                    translationX = startTx; translationY = startTy
                    land(moved = false)
                }
            }
        }
        return true
    }
}

/**
 * Holds one widget at One UI's sizing: the widget is laid out at least at its own default size
 * ([designMinW]×[designMinH], px) and then scaled down as a whole to fit the frame, centred.
 * So shrinking a widget makes everything in it smaller instead of cutting it off. Above the
 * default size it simply gets the real space (and is told so, to pick a bigger layout).
 */
class WidgetFrame(context: Context) : FrameLayout(context) {
    /** Called with the size the widget is actually laid out at (px), when it changes. */
    var onSized: ((Int, Int) -> Unit)? = null
    var designMinW = 0
    var designMinH = 0
    private var lastW = 0
    private var lastH = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val child = getChildAt(0) ?: return
        val innerW = (w - paddingLeft - paddingRight).coerceAtLeast(1)
        val innerH = (h - paddingTop - paddingBottom).coerceAtLeast(1)
        // One shrink factor, then lay the widget out at the frame's own proportions divided
        // by it: never below its design size in either direction (so nothing is cut off),
        // and once scaled it fills the frame edge to edge (no empty bands at the sides).
        val s = minOf(
            1f,
            if (designMinW > 0) innerW.toFloat() / designMinW else 1f,
            if (designMinH > 0) innerH.toFloat() / designMinH else 1f,
        )
        child.measure(
            MeasureSpec.makeMeasureSpec((innerW / s).toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((innerH / s).toInt(), MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = getChildAt(0) ?: return
        val innerW = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        val innerH = (height - paddingTop - paddingBottom).coerceAtLeast(1)
        val dw = child.measuredWidth
        val dh = child.measuredHeight
        child.layout(0, 0, dw, dh)
        val s = minOf(innerW.toFloat() / dw, innerH.toFloat() / dh, 1f)
        child.pivotX = 0f
        child.pivotY = 0f
        child.scaleX = s
        child.scaleY = s
        child.translationX = paddingLeft + (innerW - dw * s) / 2f
        child.translationY = paddingTop + (innerH - dh * s) / 2f
        if (dw != lastW || dh != lastH) {
            lastW = dw; lastH = dh
            onSized?.invoke(dw, dh)
        }
    }
}
