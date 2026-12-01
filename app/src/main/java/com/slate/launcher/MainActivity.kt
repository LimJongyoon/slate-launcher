package com.slate.launcher

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.view.ScaleGestureDetector
import android.widget.ImageView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.slate.launcher.code.CodeLayout
import com.slate.launcher.code.HomePager
import com.slate.launcher.code.HomeSwitch
import com.slate.launcher.code.PlacedWidget
import com.slate.launcher.code.WidgetPageView
import com.slate.launcher.code.WidgetStore
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), com.slate.launcher.code.CodeHost {

    private lateinit var prefs: PreferencesManager

    // ── Slate Code (terminal) ────────────────────────────────────
    private val codePrefs by lazy { getSharedPreferences("slate_code", Context.MODE_PRIVATE) }
    private lateinit var pager: HomePager
    private lateinit var monitor: LinearLayout
    private lateinit var root: FrameLayout
    private lateinit var statusRight: TextView
    private lateinit var promptTop: TextView
    private lateinit var promptBottom: TextView
    private lateinit var codeInput: android.widget.EditText
    private var appsMode = false
    private val tabs = mutableListOf<TextView>()
    private val windowNames = listOf("widgets", "~", "dash")
    private val widgetPages = mutableMapOf<String, WidgetPageView>()
    private lateinit var widgetHost: AppWidgetHost
    private lateinit var widgetStore: WidgetStore
    private var codeTypeface: Typeface? = null
    private var barsTop = 0
    private var barsBottom = 0
    private var imeBottom = 0
    private var batteryPct = -1
    private var receiversRegistered = false
    private var editOverlay: FrameLayout? = null
    private val ui = Handler(Looper.getMainLooper())
    private var cursorOn = true
    private val blink = object : Runnable {
        override fun run() {
            cursorOn = !cursorOn
            updatePrompts()
            ui.postDelayed(this, 530)
        }
    }

    // Unfolded (layout-sw600dp): a second window on the right that always lists every app.
    private var dual = false
    private var appsRoot: FrameLayout? = null
    private var appsMonitor: LinearLayout? = null
    private var appsInput: android.widget.EditText? = null
    private var appsPromptTop: TextView? = null
    private var appsPromptBottom: TextView? = null
    private var appsStatusRight: TextView? = null
    private var appsBarsTop = 0
    private var appsBarsBottom = 0

    // Own background image: moved/zoomed by the user, drawn under everything.
    private lateinit var screenFrame: FrameLayout
    private lateinit var bgImage: ImageView
    private lateinit var deskKeys: com.slate.launcher.code.DeskKeysView
    private lateinit var monitorStand: com.slate.launcher.code.MonitorStandView
    private lateinit var webcam: com.slate.launcher.code.WebcamView
    private var deskEditOverlay: FrameLayout? = null
    private var bgBitmap: Bitmap? = null
    private var bgMtime = 0L
    private var bgOverlay: FrameLayout? = null
    private val pickBackground = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                bgFile().outputStream().use { input.copyTo(it) }
            }
            // The engraved keys only line up with the keyboard picture.
            com.slate.launcher.code.DeskKeys.setEnabled(this, false)
            codePrefs.edit().putFloat(bgKey("dx", false), 0f).putFloat(bgKey("dy", false), 0f)
                .putFloat(bgKey("scale", false), 1f)
                .putFloat(bgKey("dx", true), 0f).putFloat(bgKey("dy", true), 0f)
                .putFloat(bgKey("scale", true), 1f).apply()
            loadBackground()
            syncLockWallpaper(announce = false)
        }.onFailure { Toast.makeText(this, "이미지를 불러오지 못했어요", Toast.LENGTH_SHORT).show() }
    }

    private var pendingPage: String? = null
    private var pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingSpec: JSONObject? = null
    private val widgetQueue = ArrayDeque<JSONObject>()

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (level >= 0 && scale > 0) batteryPct = level * 100 / scale
            }
            updateStatusBar()
        }
    }

    /** Folded and unfolded keep separate settings: see code.ScreenPrefs. */
    override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
        super.getSharedPreferences(com.slate.launcher.code.ScreenPrefs.map(this, name), mode)

    override fun onCreate(savedInstanceState: Bundle?) {
        com.slate.launcher.code.ScreenPrefs.migrate(this)
        prefs = PreferencesManager(this)
        // No restored fragments: folding/unfolding swaps layouts (one window ↔ two), and a
        // fragment restored into a container the new layout lacks would crash. Everything
        // here is rebuilt from prefs anyway (stateNotNeeded).
        super.onCreate(null)

        // Skip redirect if Slate is already set as the default launcher. This covers the
        // race window where Android fires the HOME intent immediately after the user
        // accepts the role, before OnboardingActivity's onResume has set the flag.
        if (!prefs.onboardingComplete && !isDefaultLauncher()) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        // After onboarding, whose theme cards write colors of their own.
        seedCodeDefaults()
        seedCodeDefaultsV2()
        widgetHost = AppWidgetHost(applicationContext, WIDGET_HOST_ID)
        widgetStore = WidgetStore(this)
        setContentView(R.layout.activity_main)
        setupCodeWindow()
        applySystemBarColors()
    }

    override fun onStart() {
        super.onStart()
        if (::widgetHost.isInitialized) runCatching { widgetHost.startListening() }
    }

    override fun onStop() {
        super.onStop()
        if (::widgetHost.isInitialized) runCatching { widgetHost.stopListening() }
        // Leaving home (an app was opened): come back to the home grid, not the app list.
        exitAppsMode()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Home pressed while already home: home grid, apps window, top of the list.
        if (::pager.isInitialized && Intent.ACTION_MAIN == intent.action) {
            exitAppsMode()
            pager.snapTo(1)
            // Coming back from an app, onResume is about to rebuild the list anyway; only a
            // Home press while already home (no onResume follows) refreshes here.
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                refreshAppList()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (prefs.followSystemTheme) {
            val nightMode = resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK
            val isDark = nightMode == android.content.res.Configuration.UI_MODE_NIGHT_YES
            // Dark → preset 2 (#101010/#808080), Light → preset 3 (#d0d0d0/#263238)
            val targetBg = if (isDark) "#101010" else "#d0d0d0"
            val targetText = if (isDark) "#808080" else "#263238"
            if (prefs.backgroundColor != targetBg || prefs.appTextColor != targetText) {
                prefs.backgroundColor = targetBg
                prefs.appTextColor = targetText
            }
        }
        applySystemBarColors()
        if (::pager.isInitialized) {
            loadBackground()
            if (!codePrefs.getBoolean("lock_synced_v9", false)) syncLockWallpaper(announce = false)
            styleCodeWindow()
            // After the first frame: the keys already show their last state, and this pass
            // (app list + colours) would otherwise delay the return to home.
            ui.post { refreshDeskKeys() }
            registerTickReceivers()
            updateStatusBar()
            ui.removeCallbacks(blink)
            ui.postDelayed(blink, 530)
            ui.postDelayed({ maybeImportWidgets() }, 700)
        }
        requestedOrientation = if (prefs.lockOrientation)
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        // Show the one-time guided tour (or resume an interrupted one). No-op if the user has
        // already completed or skipped at the current tour version.
        GuidedTourManager.resumeIfPending(this, prefs)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(blink)
        if (receiversRegistered) {
            runCatching { unregisterReceiver(tickReceiver) }
            receiversRegistered = false
        }
    }

    override fun onDestroy() {
        // Prevent android.view.WindowLeaked if a tour dialog is showing during config change.
        GuidedTourManager.dismissActive()
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ── Look ─────────────────────────────────────────────────────

    /** Terminal defaults, applied once. Every value stays editable in Slate's Settings. */
    private fun seedCodeDefaults() {
        if (codePrefs.getBoolean("seeded_terminal", false)) return
        prefs.followSystemTheme = false
        prefs.homescreenView = PreferencesManager.VIEW_FLOW
        prefs.textAlignment = "left"
        prefs.backgroundColor = "#0C0C0C"
        prefs.appTextColor = "#CCCCCC"
        prefs.folderTextColor = null
        prefs.folderStyle = PreferencesManager.FOLDER_STYLE_SLASH
        prefs.fontFamily = "gf:d2coding"
        prefs.fontWeight = 400
        prefs.maxFontSize = 15
        prefs.minFontSize = 15
        prefs.lineSpacing = 6
        prefs.wordSpacing = 2
        codePrefs.edit().putBoolean("seeded_terminal", true).apply()
    }

    /** v2 look: centred lines, JetBrains Mono + Plex KR. Applied once on top of the above. */
    private fun seedCodeDefaultsV2() {
        if (codePrefs.getBoolean("seeded_terminal_v2", false)) return
        prefs.textAlignment = "center"
        prefs.fontFamily = "gf:jbm_plex"
        prefs.fontWeight = 400
        prefs.lineSpacing = 7
        CodeLayout.setMode(this, CodeLayout.MODE_HOME)
        codePrefs.edit().putBoolean("seeded_terminal_v2", true).apply()
    }

    private fun setupCodeWindow() {
        screenFrame = findViewById(R.id.screenFrame)
        bgImage = findViewById(R.id.bgImage)
        deskKeys = findViewById(R.id.deskKeys)
        monitorStand = findViewById(R.id.monitorStand)
        webcam = findViewById(R.id.webcam)
        screenFrame.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) screenFrame.post { applyBackgroundMatrix() }
        }
        root = findViewById(R.id.codeRoot)
        monitor = findViewById(R.id.monitor)
        pager = findViewById(R.id.pager)
        statusRight = findViewById(R.id.statusRight)
        promptTop = findViewById(R.id.promptTop)
        promptBottom = findViewById(R.id.promptBottom)
        codeTypeface = Typography.buildTypeface(this, prefs.fontFamily, prefs.fontWeight)

        // tmux windows double as page switcher.
        val tabBar = findViewById<LinearLayout>(R.id.tabBar)
        windowNames.forEachIndexed { i, _ ->
            val tab = TextView(this).apply {
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(6), 0, dp(6), 0)
                setOnClickListener { pager.snapTo(i) }
            }
            tabs += tab
            tabBar.addView(tab, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }

        widgetPages["left"] = makeWidgetPage("left").apply { fillLast = true }
        widgetPages["right"] = makeWidgetPage("right")
        findViewById<FrameLayout>(R.id.leftPage).addView(widgetPages["left"])
        findViewById<FrameLayout>(R.id.rightPage).addView(widgetPages["right"])

        pager.onPageChanged = { onPage(it) }
        pager.setInitialPage(1)

        // No tap-to-search on the list or the desk: only the bottom prompt line takes typing.
        setupCodeInput()
        findViewById<View>(R.id.windowMenu).setOnClickListener { showWindowMenu() }
        // Title bar long-press: move/resize the window. The traffic-light dots on its left:
        // tap for the phone's own Settings (long-press still moves the window).
        findViewById<View>(R.id.titleBar).setOnLongClickListener { enterEditMode(); true }
        findViewById<View>(R.id.dots).apply {
            setOnClickListener {
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            setOnLongClickListener { enterEditMode(); true }
        }
        // The webcam on top of the window opens the camera app.
        webcam.setOnClickListener { openCamera() }

        // Edge-to-edge: wallpaper fills the screen, the root pads itself out of the system
        // bars, and children get insets with the bars removed (the fragment would otherwise
        // pad for a status bar it is nowhere near). The keyboard shrinks the window instead.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            barsTop = bars.top
            barsBottom = bars.bottom
            imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            v.post { layoutMonitor() }
            WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.NONE)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .build()
        }
        monitor.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ ->
            if (r - l != or_ - ol) monitor.post { updateStatusBar() }
        }
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) root.post { layoutMonitor() }
        }
        if (findViewById<View?>(R.id.appsRoot) != null) setupAppsPane()
        styleCodeWindow()
        onPage(1)
        // Desk picture from the very first frame (fold/unfold rebuilds this screen).
        loadBackground()
    }

    /**
     * Unfolded: the right half is a second monitor - the same desk picture and a terminal
     * window placed like the left one, always listing every app, with its own `grep` line.
     */
    private fun setupAppsPane() {
        dual = true
        appsRoot = findViewById(R.id.appsRoot)
        appsMonitor = findViewById(R.id.appsMonitor)
        appsInput = findViewById(R.id.appsInput)
        appsPromptTop = findViewById(R.id.appsPromptTop)
        appsPromptBottom = findViewById(R.id.appsPromptBottom)
        appsStatusRight = findViewById(R.id.appsStatusRight)
        val input = appsInput!!
        val r = appsRoot!!

        ViewCompat.setOnApplyWindowInsetsListener(r) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            appsBarsTop = bars.top
            appsBarsBottom = bars.bottom
            imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            v.post { layoutMonitor() }
            WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.NONE)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .build()
        }
        r.addOnLayoutChangeListener { _, l, t, rr, b, ol, ot, or_, ob ->
            if (rr - l != or_ - ol || b - t != ob - ot) r.post { layoutMonitor() }
        }
        appsMonitor!!.addOnLayoutChangeListener { _, l, _, rr, _, ol, _, or_, _ ->
            if (rr - l != or_ - ol) appsMonitor?.post { updateStatusBar() }
        }

        findViewById<View>(R.id.appsPromptRow).setOnClickListener { focusAppsInput() }
        appsPromptBottom!!.setOnClickListener { focusAppsInput() }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                appsList()?.setCodeQuery(s?.toString().orEmpty())
            }
        })
        input.setOnEditorActionListener { _, _, _ -> appsList()?.launchFirstMatch(); true }
        input.setOnFocusChangeListener { _, _ -> updatePrompts(); layoutMonitor() }
        findViewById<View>(R.id.appsTitleBar).setOnLongClickListener { enterEditMode(); true }
    }

    private fun appsList() =
        supportFragmentManager.findFragmentById(R.id.appsFragmentContainer) as? AppDrawerFragment

    private fun focusAppsInput() {
        val input = appsInput ?: return
        input.requestFocus()
        WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime())
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        updatePrompts()
    }

    /** Clear the right window's grep. Returns false if there was nothing to clear. */
    private fun resetAppsPane(): Boolean {
        val input = appsInput ?: return false
        val busy = input.text.isNotEmpty() || input.hasFocus()
        if (input.text.isNotEmpty()) input.setText("")
        if (input.hasFocus()) {
            input.clearFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(input.windowToken, 0)
        }
        appsList()?.showAllApps(true)
        updatePrompts()
        return busy
    }

    /** One slider for the app names (and the folder popups), applied live. */
    @SuppressLint("SetTextI18n")
    private fun showTextSizeDialog() {
        val start = prefs.maxFontSize
        var size = start
        val label = TextView(this).apply {
            textSize = 15f
            typeface = codeTypeface
            setPadding(dp(4), 0, 0, dp(4))
        }
        fun show() { label.text = "글씨 크기  ${size}sp" }
        show()
        val bar = SeekBar(this).apply {
            termTint()
            max = 26 - 10
            progress = size - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    size = p + 10
                    show()
                    prefs.maxFontSize = size
                    prefs.minFontSize = size
                    refreshAppList()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(label); addView(bar)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("글씨 크기")
            .setView(box)
            .setPositiveButton("확인", null)
            .setNegativeButton("취소") { _, _ ->
                prefs.maxFontSize = start; prefs.minFontSize = start; refreshAppList()
            }
            .create()
        // Bottom, no dim: the list stays visible while sliding.
        dialog.window?.apply { setGravity(Gravity.BOTTOM); setDimAmount(0f) }
        dialog.show()
    }

    /** Terminal-friendly fonts, each previewed in itself. */
    private fun showFontDialog() {
        val fonts = listOf(
            "gf:jbm_plex" to "JetBrains Mono + Plex KR",
            "gf:nanum_gothic_coding" to "나눔고딕코딩",
            "gf:d2coding" to "D2Coding",
            // Only fonts bundled in the app: downloadable ones (e.g. Cutive Mono) silently
            // fall back to the system font when the download isn't available.
        )
        val sample = "  ~$ ls  카카오톡 Chrome 여행/ 0123"
        val adapter = object : android.widget.ArrayAdapter<Pair<String, String>>(
            this, android.R.layout.simple_list_item_1, fonts
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (super.getView(position, convertView, parent) as TextView)
                val (key, label) = fonts[position]
                tv.text = (if (key == prefs.fontFamily) "✓ " else "") + label + "\n" + sample
                tv.typeface = Typography.buildTypeface(this@MainActivity, key, 400)
                tv.textSize = 15f
                tv.setPadding(dp(20), dp(12), dp(20), dp(12))
                return tv
            }
        }
        AlertDialog.Builder(this)
            .setTitle("폰트")
            .setAdapter(adapter) { _, which ->
                prefs.fontFamily = fonts[which].first
                prefs.fontWeight = 400
                styleCodeWindow()
                recreate()
            }
            .show()
    }

    private fun refreshAppList() {
        (supportFragmentManager.findFragmentById(R.id.fragmentContainer) as? AppDrawerFragment)
            ?.refreshFromHost()
        if (dual) appsList()?.refreshFromHost()
    }

    // ── Geometry ─────────────────────────────────────────────────

    private fun availW() = (root.width - root.paddingLeft - root.paddingRight).coerceAtLeast(1)
    private fun availH() = (root.height - root.paddingTop - root.paddingBottom).coerceAtLeast(1)

    /**
     * The unfolded inner screen is its own monitor: one wide window over a desk of its own, so
     * its window place and background offsets are kept apart from the cover screen's.
     */
    private val wide: Boolean
        get() = resources.configuration.smallestScreenWidthDp >= 600

    private fun geoKey(key: String, inner: Boolean = wide) = if (inner) "geo_in_$key" else "geo_$key"
    private fun bgKey(key: String, inner: Boolean = wide) = if (inner) "bg_in_$key" else "bg_$key"

    private fun geo(key: String, def: Float, inner: Boolean = wide) = codePrefs.getFloat(
        geoKey(key, inner),
        if (!inner) def else when (key) { "h" -> DEF_H_IN; "y" -> DEF_Y_IN; else -> def }
    )

    /**
     * Place the window from the saved fractions. The keyboard never changes its size: if the
     * keyboard would cover the window's bottom (the input line), the window slides up just
     * enough, and slides back when the keyboard goes.
     */
    private fun layoutMonitor() {
        if (root.width == 0 || editOverlay != null) return
        // Unfolded: whichever window owns the focused input line slides above the keyboard.
        val rightTyping = appsInput?.hasFocus() == true
        val shift = placeWindow(monitor, root, barsTop, barsBottom, lift = !rightTyping, hug = if (dual) Gravity.END else 0)
        placeStand(shift)
        val ar = appsRoot ?: return
        val am = appsMonitor ?: return
        if (ar.width == 0) return
        placeWindow(am, ar, appsBarsTop, appsBarsBottom, lift = rightTyping, hug = Gravity.START)
    }

    /** [win] at the saved fractions of [container]; the same fractions place both windows. */
    /**
     * [hug] (unfolded only): Gravity.END pushes the window against the screen's centre from
     * the left half, Gravity.START from the right half, so the two read as one dual monitor.
     */
    private fun placeWindow(
        win: View, container: FrameLayout, top: Int, bottom: Int, lift: Boolean, hug: Int = 0,
    ): Int {
        val aw = (container.width - container.paddingLeft - container.paddingRight).coerceAtLeast(1)
        val ah = (container.height - container.paddingTop - container.paddingBottom).coerceAtLeast(1)
        val lp = win.layoutParams as FrameLayout.LayoutParams
        val w = (aw * geo("w", DEF_W)).toInt()
        val half = dp(DUAL_GAP_DP) / 2
        val x = when {
            hug == Gravity.END -> (aw - w - half).coerceAtLeast(0)
            hug == Gravity.START -> half
            codePrefs.getBoolean(geoKey("centered"), false) -> (aw - w) / 2
            else -> (aw * geo("x", DEF_X)).toInt()
        }
        val y = (ah * geo("y", DEF_Y)).toInt()
        val h = (ah * geo("h", DEF_H)).toInt()
        if (lp.width != w || lp.height != h || lp.leftMargin != x || lp.topMargin != y ||
            lp.gravity != (Gravity.TOP or Gravity.START)
        ) {
            lp.width = w; lp.height = h; lp.leftMargin = x; lp.topMargin = y
            lp.gravity = Gravity.TOP or Gravity.START
            win.layoutParams = lp
        }
        val keyboardUp = lift && imeBottom > bottom
        val shift = if (keyboardUp) {
            val windowBottom = container.paddingTop + y + h
            val keyboardTop = container.height - imeBottom
            val overlap = windowBottom + dp(6) - keyboardTop
            overlap.coerceIn(0, container.paddingTop + y - top + dp(4).coerceAtLeast(0))
        } else 0
        win.animate().translationY(-shift.toFloat()).setDuration(160).start()
        return shift
    }

    /**
     * A monitor stand under the window, standing on the desk picture (smaller on the cover
     * screen). It follows the window and its slide above the keyboard.
     */
    private fun placeStand(shift: Int) {
        val stand = monitorStand
        if (editOverlay != null) {
            stand.visibility = View.GONE
            webcam.visibility = View.GONE
            return
        }
        val lp = monitor.layoutParams as FrameLayout.LayoutParams
        val left = (root.paddingLeft + lp.leftMargin).toFloat()
        val top = (root.paddingTop + lp.topMargin).toFloat()
        stand.setMonitor(
            android.graphics.RectF(left, top, left + lp.width, top + lp.height),
            scale = if (wide) 1f else COVER_STAND_SCALE,
        )
        stand.visibility = View.VISIBLE
        stand.animate().translationY(-shift.toFloat()).setDuration(160).start()
        placeWebcam(left + lp.width / 2f, top, shift)
    }

    /** The webcam, centred on the window's top edge; follows the window like the stand. */
    private fun placeWebcam(cx: Float, monitorTop: Float, shift: Int) {
        val cam = webcam
        cam.setScale(if (wide) 1f else COVER_STAND_SCALE)
        val clp = cam.layoutParams as FrameLayout.LayoutParams
        val w = cam.viewW(); val h = cam.viewH()
        val x = cam.leftFor(cx); val y = cam.topFor(monitorTop)
        if (clp.width != w || clp.height != h || clp.leftMargin != x || clp.topMargin != y) {
            clp.width = w; clp.height = h; clp.leftMargin = x; clp.topMargin = y
            cam.layoutParams = clp
        }
        cam.visibility = View.VISIBLE
        cam.animate().translationY(-shift.toFloat()).setDuration(160).start()
    }

    /**
     * Opens the phone's own camera app straight away. With other camera apps installed the
     * plain intent shows an "open with" chooser, so the built-in (system) one is picked first.
     */
    private fun openCamera() {
        val still = Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        val system = runCatching {
            packageManager.queryIntentActivities(still, 0).firstOrNull {
                it.activityInfo.applicationInfo.flags and
                    android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
            }
        }.getOrNull()
        val intents = listOfNotNull(
            system?.let {
                Intent(still).setClassName(it.activityInfo.packageName, it.activityInfo.name)
            },
            system?.let { packageManager.getLaunchIntentForPackage(it.activityInfo.packageName) },
            still,
            Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE),
        )
        for (i in intents) {
            val ok = runCatching {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (ok) return
        }
        Toast.makeText(this, "카메라 앱을 찾을 수 없어요", Toast.LENGTH_SHORT).show()
    }

    /**
     * Move/resize mode: drag the window to move it, drag the ◢ corner to resize (both
     * directions). Saved as fractions of the screen so it survives rotation and the two
     * Fold screens keep their own proportions.
     */
    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun enterEditMode() {
        if (editOverlay != null) return
        pager.snapTo(1)
        val green = Color.parseColor("#16C60C")
        val ov = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(0x99, 0x06, 0x1A, 0x06))
                setStroke(dp(2), green, dp(10).toFloat(), dp(6).toFloat())
            }
        }
        val hint = TextView(this).apply {
            text = "아무 곳이나 끌기 → 창 이동\n오른쪽 아래 ◢ 끌기 → 크기 조절"
            setTextColor(green); textSize = 14f; gravity = Gravity.CENTER
            typeface = codeTypeface
            setLineSpacing(0f, 1.3f)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.argb(0xEE, 0x0C, 0x0C, 0x0C))
                setStroke(dp(1), green)
            }
        }
        ov.addView(hint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, action: () -> Unit) = TextView(this).apply {
            text = label; textSize = 15f; typeface = codeTypeface
            setTextColor(Color.BLACK)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(green) }
            setOnClickListener { action() }
        }
        buttons.addView(button("완료") { exitEditMode(save = true) })
        buttons.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        val centerButton = button("가운데") {}
        buttons.addView(centerButton)
        buttons.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        buttons.addView(button("초기화") {
            codePrefs.edit().remove(geoKey("x")).remove(geoKey("y")).remove(geoKey("w")).remove(geoKey("h"))
                .remove(geoKey("centered")).apply()
            exitEditMode(save = false)
        })
        ov.addView(buttons, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(40) })
        val handle = TextView(this).apply {
            text = "◢"; textSize = 34f; setTextColor(green)
            setPadding(dp(16), dp(10), dp(6), dp(0))
        }
        ov.addView(handle, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ))

        val lp = monitor.layoutParams as FrameLayout.LayoutParams
        root.addView(ov, FrameLayout.LayoutParams(lp.width, lp.height).apply {
            gravity = Gravity.TOP or Gravity.START; leftMargin = lp.leftMargin; topMargin = lp.topMargin
        })
        editOverlay = ov
        webcam.visibility = View.GONE

        // Centre guide: a dashed vertical line down the middle of the screen, shown while
        // the window is snapped to the horizontal centre.
        val guide = View(this).apply {
            setBackgroundColor(Color.argb(0xCC, 0x16, 0xC6, 0x0C))
            visibility = View.GONE
        }
        root.addView(guide, FrameLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = availW() / 2 - dp(1)
        })
        centerGuide = guide
        val snap = dp(18)
        fun centredX(w: Int) = (availW() - w) / 2

        fun apply(w: Int, h: Int, x: Int, y: Int) {
            for (v in listOf<View>(monitor, ov)) {
                val p = v.layoutParams as FrameLayout.LayoutParams
                p.width = w; p.height = h; p.leftMargin = x; p.topMargin = y
                v.layoutParams = p
            }
            val centred = x == centredX(w)
            if (centred && guide.visibility != View.VISIBLE) {
                guide.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            guide.visibility = if (centred) View.VISIBLE else View.GONE
        }
        var sx = 0f; var sy = 0f; var sw = 0; var sh = 0; var sl = 0; var st = 0
        fun begin(e: MotionEvent) {
            val p = monitor.layoutParams as FrameLayout.LayoutParams
            sx = e.rawX; sy = e.rawY; sw = p.width; sh = p.height; sl = p.leftMargin; st = p.topMargin
        }
        centerButton.setOnClickListener {
            val p = monitor.layoutParams as FrameLayout.LayoutParams
            apply(p.width, p.height, centredX(p.width), p.topMargin)
        }
        ov.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> begin(e)
                MotionEvent.ACTION_MOVE -> {
                    var x = (sl + (e.rawX - sx).toInt()).coerceIn(0, (availW() - sw).coerceAtLeast(0))
                    // Magnetic centre: close enough snaps exactly onto it.
                    if (kotlin.math.abs(x - centredX(sw)) < snap) x = centredX(sw)
                    val y = (st + (e.rawY - sy).toInt()).coerceIn(0, (availH() - sh).coerceAtLeast(0))
                    apply(sw, sh, x, y)
                }
            }
            true
        }
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> begin(e)
                MotionEvent.ACTION_MOVE -> {
                    val h = (sh + (e.rawY - sy).toInt()).coerceIn(dp(220), availH() - st)
                    if (sl == centredX(sw)) {
                        // A centred window stays centred: it grows on both sides.
                        val w = (sw + 2 * (e.rawX - sx).toInt()).coerceIn(dp(200), availW())
                        apply(w, h, centredX(w), st)
                    } else {
                        val w = (sw + (e.rawX - sx).toInt()).coerceIn(dp(200), availW() - sl)
                        apply(w, h, sl, st)
                    }
                }
            }
            true
        }
    }

    private var centerGuide: View? = null

    private fun exitEditMode(save: Boolean) {
        val ov = editOverlay ?: return
        if (save) {
            val p = monitor.layoutParams as FrameLayout.LayoutParams
            codePrefs.edit()
                .putBoolean(geoKey("centered"), p.leftMargin == (availW() - p.width) / 2)
                .putFloat(geoKey("x"), p.leftMargin.toFloat() / availW())
                .putFloat(geoKey("y"), p.topMargin.toFloat() / availH())
                .putFloat(geoKey("w"), p.width.toFloat() / availW())
                .putFloat(geoKey("h"), p.height.toFloat() / availH())
                .apply()
        }
        root.removeView(ov)
        centerGuide?.let { root.removeView(it) }
        centerGuide = null
        editOverlay = null
        layoutMonitor()
        // The lock screen draws the window where home has it.
        if (save) syncLockWallpaper(announce = false)
    }

    private fun styleCodeWindow() {
        codeTypeface = Typography.buildTypeface(this, prefs.fontFamily, prefs.fontWeight)
        monitorFrame = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.parseColor(WINDOW_BORDER_COLOR))
        }
        // Widget pages: the whole monitor shows - a dark screen inside a bezel the color of the
        // stand - so the widget windows sit on a screen, not in the air over the desk.
        monitorBare = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor(SCREEN_FILL))
            setStroke(dp(5), Color.parseColor(BEZEL_COLOR))
        }
        monitor.background = monitorFrame
        applyWindowTint()
        monitor.clipToOutline = true
        findViewById<View>(R.id.titleBar).background = titleBarDrawable()
        findViewById<View>(R.id.tmuxBar).setBackgroundColor(Color.parseColor("#16C60C"))

        val dots = SpannableStringBuilder("●  ●  ●")
        listOf(0 to "#FF5F56", 3 to "#FFBD2E", 6 to "#27C93F").forEach { (i, c) ->
            dots.setSpan(ForegroundColorSpan(Color.parseColor(c)), i, i + 1, 0)
        }
        findViewById<TextView>(R.id.dots).text = dots
        findViewById<TextView>(R.id.windowTitle).apply {
            text = "$USER@$HOST: ~"
            setTextColor(Color.parseColor("#BBBBBB")); typeface = codeTypeface
        }
        findViewById<TextView>(R.id.windowMenu).setTextColor(Color.parseColor("#BBBBBB"))
        listOf(promptTop, promptBottom, statusRight).forEach { it.typeface = codeTypeface }
        findViewById<TextView>(R.id.tmuxSession).apply {
            text = "[$HOST]"
            setTextColor(Color.BLACK); typeface = codeTypeface
        }
        statusRight.setTextColor(Color.BLACK)
        tabs.forEach { it.typeface = codeTypeface }
        styleCodeInput()
        styleAppsPane(dots)
        onPage(pager.currentPage)
        layoutMonitor()
    }

    /** The right window wears the same chrome as the left one, tinted like "all apps". */
    /**
     * Window title bar: a step lighter than the desk (#1E1E22) so the window's top edge never
     * melts into the wallpaper, with a 1dp highlight along the top.
     */
    private fun titleBarDrawable() = android.graphics.drawable.LayerDrawable(arrayOf(
        android.graphics.drawable.ColorDrawable(Color.parseColor(TITLE_BAR_COLOR)),
        android.graphics.drawable.ColorDrawable(Color.parseColor(TITLE_BAR_HIGHLIGHT)),
    )).apply {
        setLayerHeight(1, dp(1))
        setLayerGravity(1, Gravity.TOP)
    }

    private fun styleAppsPane(dots: CharSequence) {
        val am = appsMonitor ?: return
        am.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.parseColor(WINDOW_BORDER_COLOR))
            // Unfolded apps window: near-black, a hair lighter than the home window.
            setColor(withAlpha(Color.parseColor("#121212"), 0xEB))
        }
        am.clipToOutline = true
        findViewById<View>(R.id.appsTitleBar).background = titleBarDrawable()
        findViewById<View>(R.id.appsTmuxBar).setBackgroundColor(Color.parseColor("#16C60C"))
        findViewById<TextView>(R.id.appsDots).text = dots
        findViewById<TextView>(R.id.appsWindowTitle).apply {
            text = "$USER@$HOST: ~/apps"
            setTextColor(Color.parseColor("#BBBBBB")); typeface = codeTypeface
        }
        findViewById<TextView>(R.id.appsTmuxSession).apply {
            text = "[$HOST]"
            setTextColor(Color.BLACK); typeface = codeTypeface
        }
        findViewById<TextView>(R.id.appsTab).apply {
            text = "1:apps*"
            setTextColor(Color.BLACK)
            setTypeface(codeTypeface, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#3BE04A"))
        }
        listOfNotNull(appsPromptTop, appsPromptBottom, appsStatusRight).forEach { it.typeface = codeTypeface }
        appsStatusRight?.setTextColor(Color.BLACK)
        appsInput?.apply {
            typeface = codeTypeface
            setTextColor(Color.parseColor("#E5E5E5"))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                textCursorDrawable = GradientDrawable().apply {
                    setColor(Color.parseColor("#CCCCCC"))
                    setSize(dp(8), 1)
                }
            }
        }
    }

    private fun onPage(page: Int) {
        tabs.forEachIndexed { i, tab ->
            val active = i == page
            tab.text = "$i:${windowNames[i]}" + if (active) "*" else ""
            tab.setTextColor(Color.BLACK)
            tab.setTypeface(codeTypeface, if (active) Typeface.BOLD else Typeface.NORMAL)
            tab.setBackgroundColor(if (active) Color.parseColor("#3BE04A") else Color.TRANSPARENT)
        }
        // The `$ ls` line belongs to the apps window; widget windows print their own.
        if (::promptTop.isInitialized) {
            promptTop.visibility = if (page == 1) View.VISIBLE else View.GONE
        }
        // Widget windows (0:widgets, 2:dash) are not terminals: the title bar, prompt line,
        // dock pane, tmux bar and the window frame itself all go, and each widget draws its
        // own app window straight on the desk (see WidgetPageView). Only 1:~ is a terminal.
        val terminal = page == 1
        val chrome = if (terminal) View.VISIBLE else View.GONE
        listOf(R.id.titleBar, R.id.promptRow, R.id.tmuxBar).forEach {
            findViewById<View?>(it)?.visibility = chrome
        }
        findViewById<View?>(R.id.dockPane)?.let { pane ->
            val hasDock = (findViewById<ViewGroup?>(R.id.dockRow)?.childCount ?: 0) > 0
            pane.visibility = if (terminal && hasDock) View.VISIBLE else View.GONE
        }
        if (::monitor.isInitialized && monitorFrame != null) {
            monitor.background = if (terminal) monitorFrame else monitorBare
        }
        updatePrompts()
        updateStatusBar()
    }

    override fun dockAllowed(): Boolean = !::pager.isInitialized || pager.currentPage == 1

    private fun prompt(sb: SpannableStringBuilder, path: String) {
        fun part(s: String, c: String, bold: Boolean = false) {
            val st = sb.length; sb.append(s)
            sb.setSpan(ForegroundColorSpan(Color.parseColor(c)), st, sb.length, 0)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), st, sb.length, 0)
        }
        part("$USER@$HOST", "#16C60C", bold = true)
        part(":", "#CCCCCC")
        part(path, "#3B78FF", bold = true)
        part("$ ", "#CCCCCC")
    }

    private fun updatePrompts() {
        if (!::promptTop.isInitialized) return
        promptTop.text = SpannableStringBuilder().also {
            prompt(it, "~")
            val st = it.length
            it.append(if (appsMode) "ls -a ~/apps" else "ls")
            it.setSpan(ForegroundColorSpan(Color.parseColor("#E5E5E5")), st, it.length, 0)
            val st2 = it.length
            it.append(if (appsMode) "   # ↑ 닫기" else if (dual) "   # → 전체 앱" else "   # ↓ 전체 앱")
            it.setSpan(ForegroundColorSpan(Color.parseColor("#5A5A5A")), st2, it.length, 0)
        }
        // Exactly one blinking cursor: the fake ▌ here, unless the real input caret is live.
        val typing = appsMode && ::codeInput.isInitialized && codeInput.hasFocus()
        promptBottom.text = SpannableStringBuilder().also {
            if (appsMode) {
                fun part(s: String, c: String, bold: Boolean = false) {
                    val st = it.length; it.append(s)
                    it.setSpan(ForegroundColorSpan(Color.parseColor(c)), st, it.length, 0)
                    if (bold) it.setSpan(StyleSpan(Typeface.BOLD), st, it.length, 0)
                }
                part("~/apps", "#3B78FF", bold = true)
                part(" $ ", "#CCCCCC")
                part("grep ", "#16C60C")
            } else {
                val path = when (pager.currentPage) { 0 -> "~/widgets"; 2 -> "~/dash"; else -> "~" }
                prompt(it, path)
            }
            if (!typing) {
                val st = it.length
                it.append(if (cursorOn) "▌" else " ")
                it.setSpan(ForegroundColorSpan(Color.parseColor("#CCCCCC")), st, it.length, 0)
            }
        }
        updateAppsPrompts()
    }

    /** Right window: `ls -a ~/apps` above, `~/apps $ grep ▌` below. */
    private fun updateAppsPrompts() {
        val top = appsPromptTop ?: return
        val bottom = appsPromptBottom ?: return
        fun SpannableStringBuilder.part(s: String, c: String, bold: Boolean = false) {
            val st = length; append(s)
            setSpan(ForegroundColorSpan(Color.parseColor(c)), st, length, 0)
            if (bold) setSpan(StyleSpan(Typeface.BOLD), st, length, 0)
        }
        top.text = SpannableStringBuilder().also {
            prompt(it, "~")
            it.part("ls -a ~/apps", "#E5E5E5")
            it.part("   # ← 홈", "#5A5A5A")
        }
        val typing = appsInput?.hasFocus() == true
        bottom.text = SpannableStringBuilder().also {
            it.part("~/apps", "#3B78FF", bold = true)
            it.part(" $ ", "#CCCCCC")
            it.part("grep ", "#16C60C")
            if (!typing && appsInput?.text.isNullOrEmpty()) it.part(if (cursorOn) "▌" else " ", "#CCCCCC")
        }
    }

    // ── Apps mode (CodeHost) ─────────────────────────────────────

    override fun enterAppsMode(keyboard: Boolean) {
        if (!::codeInput.isInitialized) return
        // Unfolded: every app is already on the right; asking for them means "search there".
        if (dual) { focusAppsInput(); return }
        // One UI: Apps is its own full-screen window sliding down from the top.
        appList()?.let { it.showAppsWindow(keyboard); return }
        if (!appsMode) {
            appsMode = true
            pager.snapTo(1)
            appList()?.showAllApps(true)
            codeInput.visibility = View.VISIBLE
            applyWindowTint()
        }
        if (keyboard) {
            // The field was GONE a moment ago: let it lay out before taking focus, then ask
            // for the keyboard through the insets controller (reliable on Android 11+).
            codeInput.postDelayed({
                codeInput.requestFocus()
                WindowCompat.getInsetsController(window, codeInput)
                    .show(WindowInsetsCompat.Type.ime())
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(codeInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }, 120)
        }
        updatePrompts()
    }

    override fun exitAppsMode(): Boolean {
        if (appList()?.closeAppsWindow() == true) return true
        if (dual && !appsMode) return resetAppsPane()
        if (!appsMode || !::codeInput.isInitialized) return false
        appsMode = false
        codeInput.setText("")
        codeInput.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(codeInput.windowToken, 0)
        codeInput.visibility = View.GONE
        appList()?.showAllApps(false)
        applyWindowTint()
        updatePrompts()
        return true
    }

    /** Home grid: the near-black terminal. All apps: a touch lighter, so the two never blur. */
    private fun applyWindowTint() {
        if (!::monitor.isInitialized) return
        val home = MainActivity.parseColorSafe(prefs.backgroundColor)
        val color = if (appsMode) Color.parseColor("#1F1F1F") else home
        monitorFrame?.setColor(withAlpha(color, 0xEB))
    }

    /** The terminal window's frame (1:~) and the invisible one widget pages wear instead. */
    private var monitorFrame: GradientDrawable? = null
    private var monitorBare: GradientDrawable? = null

    private fun appList() =
        supportFragmentManager.findFragmentById(R.id.fragmentContainer) as? AppDrawerFragment

    @SuppressLint("WrongConstant")
    override fun openNotifications() {
        runCatching {
            val service = getSystemService("statusbar") ?: return
            Class.forName("android.app.StatusBarManager")
                .getMethod("expandNotificationsPanel").invoke(service)
        }
    }

    // ── One UI gestures over the whole screen ────────────────────
    //
    // The app list (window 1:~) handles its own swipes because it knows its scroll position.
    // Everything else - the wallpaper around the window, the title/prompt/tmux bars, the
    // widget windows - comes through here: up = all apps, down = notifications (or close
    // all apps), left/right on the desk = switch window.

    private var screenGestureActive = false
    private var gestureStartedOnDesk = false

    private val screenGestures by lazy {
        android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean =
                gestureStartedOnDesk && tapDeskKey(e)
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val start = e1 ?: return false
                val dx = e2.rawX - start.rawX
                val dy = e2.rawY - start.rawY
                val ax = kotlin.math.abs(dx)
                val ay = kotlin.math.abs(dy)
                if (ay > ax * 1.3f && ay > dp(48) && kotlin.math.abs(vy) > 600) {
                    // In a widget window, a list that can still scroll gets the swipe.
                    val page = widgetPageAt(start)
                    if (page != null && page.canScrollVertically(if (dy < 0) 1 else -1)) return false
                    // Only a swipe DOWN opens Apps; swipe up just leaves Apps if it's open.
                    if (dy < 0) return exitAppsMode()
                    if (!exitAppsMode()) enterAppsMode(keyboard = false)
                    return true
                }
                if (gestureStartedOnDesk && ax > ay * 1.3f && ax > dp(60) && kotlin.math.abs(vx) > 600) {
                    pager.snapTo(pager.currentPage + if (dx < 0) 1 else -1)
                    return true
                }
                return false
            }
        })
    }

    private fun isInside(v: View, e: MotionEvent): Boolean {
        val loc = IntArray(2).also { v.getLocationOnScreen(it) }
        return e.rawX >= loc[0] && e.rawX < loc[0] + v.width &&
            e.rawY >= loc[1] && e.rawY < loc[1] + v.height
    }

    private fun widgetPageAt(e: MotionEvent): WidgetPageView? {
        if (!isInside(pager, e)) return null
        return when (pager.currentPage) {
            0 -> widgetPages["left"]
            2 -> widgetPages["right"]
            else -> null
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::pager.isInitialized && editOverlay == null && bgOverlay == null &&
            deskEditOverlay == null
        ) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                // The app list (window 1) does its own; everything else is ours.
                val onList = pager.currentPage == 1 && isInside(pager, ev)
                // Unfolded right monitor: its app list scrolls and swipes on its own.
                val onApps = appsMonitor?.let { isInside(it, ev) } == true
                screenGestureActive = !onList && !onApps
                gestureStartedOnDesk = !isInside(monitor, ev) && !onApps
            }
            if (screenGestureActive && windowDragging) {
                // Hand the detector a cancel once so the drag never ends as a fling.
                screenGestureActive = false
                screenGestures.onTouchEvent(MotionEvent.obtain(ev).apply {
                    action = MotionEvent.ACTION_CANCEL
                })
            }
            if (screenGestureActive) screenGestures.onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun setupCodeInput() {
        codeInput = findViewById(R.id.codeInput)
        findViewById<View>(R.id.promptRow).setOnClickListener { enterAppsMode(keyboard = true) }
        promptBottom.setOnClickListener { enterAppsMode(keyboard = true) }
        codeInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (appsMode) appList()?.setCodeQuery(s?.toString().orEmpty())
            }
        })
        codeInput.setOnEditorActionListener { _, _, _ -> appList()?.launchFirstMatch(); true }
        codeInput.setOnFocusChangeListener { _, _ -> updatePrompts() }
    }

    private fun styleCodeInput() {
        if (!::codeInput.isInitialized) return
        codeInput.typeface = codeTypeface
        codeInput.setTextColor(Color.parseColor("#E5E5E5"))
        codeInput.setHintTextColor(Color.parseColor("#5A5A5A"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            codeInput.textCursorDrawable = GradientDrawable().apply {
                setColor(Color.parseColor("#CCCCCC"))
                setSize(dp(8), 1)
            }
        }
    }

    private fun updateStatusBar() {
        if (!::statusRight.isInitialized) return
        val now = Date()
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        val day = SimpleDateFormat("dd-MMM", Locale.ENGLISH).format(now)
        val batt = if (batteryPct >= 0) "⚡$batteryPct%  " else ""
        // A narrow window drops the session name and the date so all three tabs fit.
        val compact = monitor.width in 1 until dp(440)
        findViewById<View>(R.id.tmuxSession).visibility = if (compact) View.GONE else View.VISIBLE
        statusRight.text = if (compact) "$batt$time" else "$batt$time $day"
        val am = appsMonitor ?: return
        val appsCompact = am.width in 1 until dp(300)
        findViewById<View>(R.id.appsTmuxSession).visibility = if (appsCompact) View.GONE else View.VISIBLE
        appsStatusRight?.text = if (appsCompact) "$batt$time" else "$batt$time $day"
    }

    private fun registerTickReceivers() {
        if (receiversRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        // System broadcasts only; the sticky battery intent arrives immediately.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(tickReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(tickReceiver, filter)
        }
        receiversRegistered = true
    }

    private fun showWindowMenu() {
        val actions: List<Pair<String, () -> Unit>> = listOf(
            "글씨 크기" to { showTextSizeDialog() },
            "폰트 바꾸기" to { showFontDialog() },
            "창 위치·크기 조절" to { enterEditMode() },
            "배경 위치·크기 조절" to { enterBackgroundMode() },
            "잠금화면 배경 맞추기" to { syncLockWallpaper(announce = true) },
            "위젯 추가 → 0:widgets" to { pager.snapTo(0); requestAddWidget("left") },
            "위젯 추가 → 2:dash" to { pager.snapTo(2); requestAddWidget("right") },
            "키보드 단축키 편집" to { enterDeskEditMode() },
            "One UI 배치 다시 불러오기" to {
                CodeLayout.invalidate()
                val ok = CodeLayout.isActive(this)
                Toast.makeText(this,
                    if (ok) "One UI 배치를 불러왔어요" else "oneui_layout.json 이 없어요",
                    Toast.LENGTH_SHORT).show()
                refreshAppList()
            },
            "One UI 위젯 다시 가져오기" to {
                CodeLayout.forgetWidgetsImported(this)
                maybeImportWidgets()
            },
            "One UI로 돌아가기" to { HomeSwitch.openHomePicker(this) },
        )
        // Grouped like a terminal's help output; dividers are comments, not choices.
        val groups = listOf(0..1, 2..4, 5..6, 7..7, 8..10)
        val rows = mutableListOf<Pair<CharSequence, (() -> Unit)?>>()
        val headers = listOf("# 보기", "# 화면", "# 위젯", "# 책상", "# One UI")
        groups.forEachIndexed { g, range ->
            rows += SpannableStringBuilder(headers[g]).apply {
                setSpan(ForegroundColorSpan(Color.parseColor("#6A9955")), 0, length, 0)
            } to null
            range.forEach { i ->
                val (label, action) = actions[i]
                rows += SpannableStringBuilder("› ").apply {
                    setSpan(ForegroundColorSpan(Color.parseColor("#16C60C")), 0, 1, 0)
                    append(label)
                } to action
            }
        }
        val adapter = object : android.widget.ArrayAdapter<CharSequence>(
            this, android.R.layout.simple_list_item_1, rows.map { it.first }
        ) {
            override fun isEnabled(position: Int) = rows[position].second != null
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    val header = rows[position].second == null
                    typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.nanum_gothic_coding)
                    textSize = if (header) 12f else 15f
                    minHeight = if (header) dp(30) else dp(44)
                    setPadding(dp(22), if (header && position > 0) dp(10) else 0, dp(22), 0)
                }
        }
        AlertDialog.Builder(this)
            .setTitle("$USER@$HOST:~$ menu")
            .setAdapter(adapter) { _, which -> rows[which].second?.invoke() }
            .show()
    }

    // ── Background image ─────────────────────────────────────────

    private fun bgFile() = File(getExternalFilesDir(null) ?: filesDir, "background.img")

    /** (Re)load the background image if it changed; hide it when there is none. */
    private fun loadBackground() {
        val f = bgFile()
        if (!f.exists()) {
            bgBitmap = null
            bgImage.setImageDrawable(null)
            bgImage.visibility = View.GONE
            screenFrame.background = null
            deskKeys.setMatrix(null, 0, 0)
            return
        }
        if (bgBitmap == null || bgMtime != f.lastModified()) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 2200) sample *= 2
            bgBitmap = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
                inSampleSize = sample
            })
            bgMtime = f.lastModified()
            bgImage.setImageBitmap(bgBitmap)
        }
        applyBackgroundMatrix()
    }

    /**
     * Fit the image to the screen width, then apply the user's zoom and offset. The space it
     * uncovers is filled with a color sampled from the image's top edge, so a dark wallpaper
     * shifted down just grows its own dark sky.
     */
    private fun applyBackgroundMatrix(
        dxF: Float = codePrefs.getFloat(bgKey("dx"), 0f),
        dyF: Float = codePrefs.getFloat(bgKey("dy"), 0f),
        scaleF: Float = codePrefs.getFloat(bgKey("scale"), 1f),
    ) {
        val bmp = bgBitmap ?: return
        val vw = screenFrame.width
        val vh = screenFrame.height
        if (vw == 0 || vh == 0) return
        // An image made for the folded cover screen would look wrong stretched over the
        // unfolded inner screen (very different shape): fall back to the system wallpaper.
        // Unfolded, the one desk picture spans both monitors instead (see backgroundMatrix).
        val ratio = (bmp.height.toFloat() / bmp.width) / (vh.toFloat() / vw)
        if (!wide && (ratio < 0.7f || ratio > 1.4f)) {
            bgImage.visibility = View.GONE
            screenFrame.background = null
            deskKeys.setMatrix(null, 0, 0)
            return
        }
        val m = backgroundMatrix(bmp, vw, vh, dxF, dyF, scaleF)
        bgImage.imageMatrix = m
        bgImage.visibility = View.VISIBLE
        deskKeys.setMatrix(
            if (com.slate.launcher.code.DeskKeys.enabled(this)) m else null, bmp.width, bmp.height
        )
        // Folded: sample the top edge (a picture shifted down grows its own sky). Unfolded:
        // the desk runs on past the left and right edges of the picture, so sample an edge.
        val fill = if (wide) bmp.getPixel(2, (bmp.height * 0.3f).toInt())
        else bmp.getPixel(bmp.width / 2, (bmp.height * 0.07f).toInt().coerceIn(0, bmp.height - 1))
        screenFrame.setBackgroundColor(fill or 0xFF000000.toInt())
    }

    /**
     * Folded: fit the picture to the screen width. Unfolded: one desk for both monitors - fit
     * to the height and centre it, so the keyboard and mouse sit in the middle between them.
     */
    private fun backgroundMatrix(
        bmp: Bitmap, vw: Int, vh: Int, dxF: Float, dyF: Float, scaleF: Float,
        fitHeight: Boolean = wide,
    ): Matrix {
        val s = (if (fitHeight) vh.toFloat() / bmp.height else vw.toFloat() / bmp.width) * scaleF
        return Matrix().apply {
            setScale(s, s)
            postTranslate((vw - bmp.width * s) / 2f + dxF * vw, dyF * vh)
        }
    }

    /** The desk exactly as home draws it, at a given screen size (no keys, no windows). */
    private fun renderDesk(bmp: Bitmap, w: Int, h: Int, unfolded: Boolean): Bitmap {
        val fill = if (unfolded) bmp.getPixel(2, (bmp.height * 0.3f).toInt())
        else bmp.getPixel(bmp.width / 2, (bmp.height * 0.07f).toInt().coerceIn(0, bmp.height - 1))
        val m = backgroundMatrix(
            bmp, w, h,
            codePrefs.getFloat(bgKey("dx", unfolded), 0f), codePrefs.getFloat(bgKey("dy", unfolded), 0f),
            codePrefs.getFloat(bgKey("scale", unfolded), 1f), fitHeight = unfolded
        )
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(fill or 0xFF000000.toInt())
                drawBitmap(bmp, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }
        }
    }

    /** Text piece of a lock-screen line: (text, color, bold). */
    private data class Seg(val text: String, val color: String, val bold: Boolean = false)

    private fun promptSegs(path: String) = listOf(
        Seg("$USER@$HOST", "#16C60C", true), Seg(":", "#CCCCCC"), Seg(path, "#3B78FF", true),
        Seg("$ ", "#CCCCCC"),
    )

    /**
     * The terminal window(s) on the lock wallpaper, exactly where home puts them, so locking
     * and unlocking only swap what is inside. The window is left empty in the middle: that is
     * where One UI's own clock goes (`$ date` prints it).
     */
    private fun drawLockWindows(c: Canvas, w: Int, h: Int, unfolded: Boolean) {
        // System bars aren't known for the screen not in use: the folded/unfolded values seen
        // live are reused when we have them, else typical One UI heights.
        val live = unfolded == wide
        val top = if (live && barsTop > 0) barsTop else dp(32)
        val bottom = if (live && barsBottom > 0) barsBottom else dp(24)
        fun rect(left: Int, right: Int, @Suppress("UNUSED_PARAMETER") hug: Int): android.graphics.RectF {
            val aw = right - left
            val ah = h - top - bottom
            val ww = aw * geo("w", DEF_W, unfolded)
            val x = when {
                codePrefs.getBoolean(geoKey("centered", unfolded), false) -> (aw - ww) / 2f
                else -> aw * geo("x", DEF_X, unfolded)
            }
            val y = top + ah * geo("y", DEF_Y, unfolded)
            return android.graphics.RectF(left + x, y, left + x + ww, y + ah * geo("h", DEF_H, unfolded))
        }
        if (!unfolded) {
            // Cover lock screen only: One UI stacks notifications from about 44% down and they
            // can't be moved, so the window ends just above them (the clock is placed by hand).
            val r = rect(0, w, 0).apply {
                this.bottom = minOf(this.bottom, h * codePrefs.getFloat("lock_cover_bottom", 0.42f))
                    .coerceAtLeast(this.top + dp(150))
            }
            drawLockWindow(c, r, "$USER@$HOST: ~",
                promptSegs("~") + Seg("date", "#E5E5E5"), "0:lock*")
        } else {
            // One wide monitor on its stand, like home.
            val r = rect(0, w, 0)
            com.slate.launcher.code.MonitorStandView.drawStand(c, r, resources.displayMetrics.density)
            drawLockWindow(c, r, "$USER@$HOST: ~",
                promptSegs("~") + Seg("date", "#E5E5E5"), "0:lock*")
        }
    }

    private fun drawLockWindow(
        c: Canvas, r: android.graphics.RectF, title: String, firstLine: List<Seg>,
        tab: String, comment: String? = null,
    ) {
        val d = resources.displayMetrics.density
        val sp = resources.displayMetrics.scaledDensity
        val radius = 10 * d
        val tf = codeTypeface ?: Typeface.MONOSPACE
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val save = c.save()
        val clip = android.graphics.Path().apply {
            addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW)
        }
        c.clipPath(clip)
        // Body, title bar, tmux bar.
        paint.color = withAlpha(parseColorSafe(prefs.backgroundColor), 0xEB)
        c.drawRect(r, paint)
        val titleH = 30 * d
        val tmuxH = 24 * d
        paint.color = Color.parseColor(TITLE_BAR_COLOR)
        c.drawRect(r.left, r.top, r.right, r.top + titleH, paint)
        paint.color = Color.parseColor(TITLE_BAR_HIGHLIGHT)
        c.drawRect(r.left, r.top, r.right, r.top + d, paint)
        paint.color = Color.parseColor("#16C60C")
        c.drawRect(r.left, r.bottom - tmuxH, r.right, r.bottom, paint)
        c.restoreToCount(save)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = Color.parseColor(WINDOW_BORDER_COLOR)
        c.drawRoundRect(r, radius, radius, paint)
        paint.style = Paint.Style.FILL

        fun text(segs: List<Seg>, x: Float, baseline: Float, size: Float): Float {
            var cx = x
            paint.textSize = size * sp
            segs.forEach { s ->
                paint.typeface = Typeface.create(tf, if (s.bold) Typeface.BOLD else Typeface.NORMAL)
                paint.color = Color.parseColor(s.color)
                c.drawText(s.text, cx, baseline, paint)
                cx += paint.measureText(s.text)
            }
            return cx
        }
        // Traffic lights + centred title.
        val midTitle = r.top + titleH / 2
        listOf("#FF5F56", "#FFBD2E", "#27C93F").forEachIndexed { i, col ->
            paint.color = Color.parseColor(col)
            c.drawCircle(r.left + 12 * d + 4 * d + i * 15 * d, midTitle, 4 * d, paint)
        }
        paint.textSize = 12 * sp
        paint.typeface = tf
        val tw = paint.measureText(title)
        text(listOf(Seg(title, "#BBBBBB")), r.centerX() - tw / 2, midTitle + 4 * sp, 12f)

        // `$ date` on top; the clock area is left open; a waiting prompt at the bottom.
        val padX = 14 * d
        val end = text(firstLine, r.left + padX, r.top + titleH + 8 * d + 13 * sp, 13f)
        if (comment != null) text(listOf(Seg("   $comment", "#5A5A5A")), end, r.top + titleH + 8 * d + 13 * sp, 13f)
        text(promptSegs("~") + Seg("█", "#CCCCCC"), r.left + padX, r.bottom - tmuxH - 14 * d, 13f)

        // tmux status line.
        val tmuxBase = r.bottom - tmuxH / 2 + 4 * sp
        val afterSession = text(listOf(Seg("[$HOST]", "#000000")), r.left + 8 * d, tmuxBase, 11f)
        paint.textSize = 11 * sp
        paint.typeface = Typeface.create(tf, Typeface.BOLD)
        val tabW = paint.measureText(tab) + 12 * d
        paint.color = Color.parseColor("#3BE04A")
        if (tab.endsWith("*")) c.drawRect(afterSession + 6 * d, r.bottom - tmuxH, afterSession + 6 * d + tabW, r.bottom, paint)
        text(listOf(Seg(tab, "#000000", tab.endsWith("*"))), afterSession + 12 * d, tmuxBase, 11f)
        paint.textSize = 11 * sp
        paint.typeface = tf
        val lock = "locked"
        text(listOf(Seg(lock, "#000000")), r.right - 8 * d - paint.measureText(lock), tmuxBase, 11f)
    }

    /**
     * Lock screens wear the same desk, placed like home: the cover screen's and the inner
     * screen's lock wallpapers are separate on One UI (SUB/MAIN display bits), so each gets
     * its own picture. Falls back to the plain lock flag if those bits are refused.
     */
    private fun syncLockWallpaper(announce: Boolean) {
        val bmp = bgBitmap ?: run {
            if (announce) Toast.makeText(this, "배경 이미지가 없어요", Toast.LENGTH_SHORT).show()
            return
        }
        val app = applicationContext
        // Each screen keeps its own setup (code.ScreenPrefs), so each one only redraws its own
        // lock screen, from its own settings: the screen in use now.
        val inner = wide
        val (w, h) = if (inner) INNER_W to INNER_H else COVER_W to COVER_H
        val display = if (inner) SEM_DISPLAY_MAIN else SEM_DISPLAY_SUB
        Thread {
            val wm = WallpaperManager.getInstance(app)
            val pic = renderDesk(bmp, w, h, unfolded = inner)
            // The system (home) wallpaper is the bare desk: it shows through the launcher's
            // transparent window while it is rebuilt on fold/unfold and in app transitions,
            // so the old picture never flashes up.
            runCatching { wm.setBitmap(pic, null, true, WallpaperManager.FLAG_SYSTEM or display) }
            drawLockWindows(Canvas(pic), w, h, unfolded = inner)
            // A copy to look at (the system keeps its own out of reach).
            val dir = getExternalFilesDir(null)
            if (dir != null) runCatching {
                File(dir, if (inner) "lock_inner.png" else "lock_cover.png").outputStream()
                    .use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            val ok = runCatching {
                wm.setBitmap(pic, null, true, WallpaperManager.FLAG_LOCK or display)
            }.recoverCatching {
                if (!inner) wm.setBitmap(pic, null, true, WallpaperManager.FLAG_LOCK) else throw it
            }.isSuccess
            pic.recycle()
            if (ok) codePrefs.edit().putBoolean("lock_synced_v9", true).apply()
            if (announce) ui.post {
                Toast.makeText(app,
                    if (ok) "잠금화면 배경을 맞췄어요" else "잠금화면 배경을 바꾸지 못했어요",
                    Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /**
     * Background mode: the terminal hides, drag moves the picture, pinch zooms it.
     * 사진 선택 swaps the picture, 완료 saves, 초기화 puts it back where it started.
     */
    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun enterBackgroundMode() {
        if (bgOverlay != null) return
        exitEditMode(save = false)
        monitor.visibility = View.INVISIBLE
        appsMonitor?.visibility = View.INVISIBLE
        monitorStand.alpha = 0f
        webcam.visibility = View.GONE
        val green = Color.parseColor("#16C60C")
        var dx = codePrefs.getFloat(bgKey("dx"), 0f)
        var dy = codePrefs.getFloat(bgKey("dy"), 0f)
        var scale = codePrefs.getFloat(bgKey("scale"), 1f)

        val ov = FrameLayout(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(0xE6, 0x0C, 0x0C, 0x0C))
                setStroke(dp(1), green)
            }
        }
        panel.addView(TextView(this).apply {
            text = if (bgBitmap != null) "끌기 → 배경 이동   ·   두 손가락 → 확대/축소"
            else "아직 배경 이미지가 없어요. '사진 선택'으로 골라 주세요"
            setTextColor(green); textSize = 13f; typeface = codeTypeface; gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, action: () -> Unit) = TextView(this).apply {
            text = label; textSize = 15f; typeface = codeTypeface
            setTextColor(Color.BLACK)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(green) }
            setOnClickListener { action() }
        }
        fun gap() = View(this).also { row.addView(it, LinearLayout.LayoutParams(dp(8), 1)) }
        row.addView(button("사진 선택") {
            pickBackground.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
            exitBackgroundMode()
        })
        gap()
        row.addView(button("초기화") {
            dx = 0f; dy = 0f; scale = 1f
            applyBackgroundMatrix(dx, dy, scale)
        })
        gap()
        row.addView(button("완료") {
            codePrefs.edit().putFloat(bgKey("dx"), dx).putFloat(bgKey("dy"), dy)
                .putFloat(bgKey("scale"), scale).apply()
            exitBackgroundMode()
            syncLockWallpaper(announce = false)
        })
        panel.addView(row)
        ov.addView(panel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = barsBottom + dp(24) })

        val scaler = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                scale = (scale * d.scaleFactor).coerceIn(0.5f, 3f)
                applyBackgroundMatrix(dx, dy, scale)
                return true
            }
        })
        var lastX = 0f; var lastY = 0f
        ov.setOnTouchListener { _, e ->
            scaler.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = e.rawX; lastY = e.rawY }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_POINTER_DOWN -> {
                    lastX = e.rawX; lastY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> if (!scaler.isInProgress && e.pointerCount == 1) {
                    dx += (e.rawX - lastX) / screenFrame.width
                    dy += (e.rawY - lastY) / screenFrame.height
                    dx = dx.coerceIn(-1f, 1f); dy = dy.coerceIn(-1f, 1f)
                    lastX = e.rawX; lastY = e.rawY
                    applyBackgroundMatrix(dx, dy, scale)
                }
            }
            true
        }
        screenFrame.addView(ov, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        bgOverlay = ov
    }

    // ── Desk keyboard shortcuts ──────────────────────────────────

    override fun onNotificationsChanged() = refreshDeskKeys()

    /** Rebuild letter → (app, colour, notification) from the saved assignments. */
    private fun refreshDeskKeys() {
        if (!::deskKeys.isInitialized) return
        // Turned off: nothing is drawn on the keyboard, so skip the app-list pass entirely.
        if (!com.slate.launcher.code.DeskKeys.enabled(this)) return
        val map = com.slate.launcher.code.DeskKeys.load(this)
        val apps = runCatching { AppRepository(this, prefs).getAllApps() }.getOrDefault(emptyList())
        val notif = SlateNotificationService.highlightedKeys(prefs.ignoreSilentNotifications)
        deskKeys.typeface = codeTypeface
        deskKeys.assigned = map.mapNotNull { (ch, pkg) ->
            val app = apps.firstOrNull { it.packageName == pkg } ?: return@mapNotNull null
            val color = CodeLayout.colorFor(this, app)
                ?.let { MainActivity.parseColorSafe(it, Color.WHITE) } ?: Color.parseColor("#E5E5E5")
            ch to com.slate.launcher.code.DeskKeysView.Assigned(pkg, color, app.key in notif)
        }.toMap()
    }

    /** A tap on the desk: open the app on that key, with a key-press and a scale-up launch. */
    private fun tapDeskKey(e: MotionEvent): Boolean {
        val loc = IntArray(2).also { deskKeys.getLocationOnScreen(it) }
        val ch = deskKeys.keyAt(e.rawX - loc[0], e.rawY - loc[1])
        if (ch == null) {
            // The mouse: One UI's own search (settings, contacts, files, messages...).
            if (!deskKeys.mouseAt(e.rawX - loc[0], e.rawY - loc[1])) return false
            deskKeys.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            runCatching {
                startActivity(Intent(Intent.ACTION_SEARCH).apply {
                    component = ComponentName(
                        "com.sec.android.app.launcher",
                        "com.sec.android.app.launcher.search.SearchActivity"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }.onFailure { Toast.makeText(this, "폰 전체 검색을 열 수 없어요", Toast.LENGTH_SHORT).show() }
            return true
        }
        val pkg = deskKeys.assigned[ch]?.pkg ?: return false
        deskKeys.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        deskKeys.press(ch)
        deskKeys.postDelayed({
            deskKeys.press(null)
            val intent = packageManager.getLaunchIntentForPackage(pkg)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return@postDelayed
            val r = deskKeys.keyBounds(ch)
            val opts = r?.let {
                android.app.ActivityOptions.makeScaleUpAnimation(deskKeys, it.left, it.top, it.width(), it.height())
            }
            runCatching { startActivity(intent, opts?.toBundle()) }
        }, 110)
        return true
    }

    /**
     * Edit the desk keys: the terminal steps aside, every letter shows faintly, and a tap on a
     * key assigns, changes or clears its app.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun enterDeskEditMode() {
        if (deskEditOverlay != null) return
        if (deskKeys.width == 0 || !com.slate.launcher.code.DeskKeys.enabled(this) || bgBitmap == null) {
            Toast.makeText(this, "키보드 배경 이미지에서만 쓸 수 있어요", Toast.LENGTH_SHORT).show()
            return
        }
        exitAppsMode()
        monitor.visibility = View.INVISIBLE
        appsMonitor?.visibility = View.INVISIBLE
        monitorStand.alpha = 0f
        webcam.visibility = View.GONE
        deskKeys.editMode = true
        val green = Color.parseColor("#16C60C")
        val ov = FrameLayout(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.rgb(0x12, 0x12, 0x12))
                setStroke(dp(1), green)
            }
        }
        panel.addView(TextView(this).apply {
            text = "$ bind-key\n키를 눌러 앱을 지정하세요"
            setTextColor(green); textSize = 14f; typeface = codeTypeface; gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        })
        panel.addView(TextView(this).apply {
            text = "완료"; textSize = 15f; typeface = codeTypeface
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            setPadding(dp(22), dp(8), dp(22), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(green) }
            setOnClickListener { exitDeskEditMode() }
        })
        ov.addView(panel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = barsTop + dp(120) })
        ov.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val loc = IntArray(2).also { deskKeys.getLocationOnScreen(it) }
                deskKeys.keyAt(e.rawX - loc[0], e.rawY - loc[1])?.let { editDeskKey(it) }
            }
            true
        }
        screenFrame.addView(ov, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        deskEditOverlay = ov
    }

    private fun exitDeskEditMode() {
        deskEditOverlay?.let { screenFrame.removeView(it) }
        deskEditOverlay = null
        deskKeys.editMode = false
        monitor.visibility = View.VISIBLE
        appsMonitor?.visibility = View.VISIBLE
        monitorStand.alpha = 1f
        webcam.visibility = View.VISIBLE
        refreshDeskKeys()
    }

    private fun editDeskKey(ch: Char) {
        val map = com.slate.launcher.code.DeskKeys.load(this)
        val current = map[ch]
        if (current == null) { pickAppForKey(ch); return }
        val label = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(current, 0)).toString()
        }.getOrDefault(current)
        AlertDialog.Builder(this)
            .setTitle("$ bind-key $ch   # $label")
            .setItems(arrayOf("› 다른 앱으로 바꾸기", "› 지우기")) { _, which ->
                if (which == 0) pickAppForKey(ch)
                else {
                    map.remove(ch)
                    com.slate.launcher.code.DeskKeys.save(this, map)
                    refreshDeskKeys()
                }
            }
            .show()
    }

    /** Searchable app list (type to filter), terminal-styled by the dialog theme. */
    private fun pickAppForKey(ch: Char) {
        val apps = AppRepository(this, prefs).getAllApps().sortedBy { it.name.lowercase() }
        var shown = apps
        val mono = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.nanum_gothic_coding)
        val adapter = object : android.widget.ArrayAdapter<String>(
            this, android.R.layout.simple_list_item_1, shown.map { it.name }.toMutableList()
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    typeface = mono; textSize = 15f
                }
        }
        val search = android.widget.EditText(this).apply {
            hint = "grep 앱 이름…"
            setSingleLine()
            typeface = mono
        }
        val list = android.widget.ListView(this).apply { this.adapter = adapter }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), 0)
            addView(search)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("$ bind-key $ch")
            .setView(box)
            .setNegativeButton("취소", null)
            .create()
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString().orEmpty()
                shown = apps.filter { it.name.contains(q, ignoreCase = true) }
                adapter.clear(); adapter.addAll(shown.map { it.name })
            }
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            val app = shown.getOrNull(pos) ?: return@setOnItemClickListener
            val map = com.slate.launcher.code.DeskKeys.load(this)
            map[ch] = app.packageName
            com.slate.launcher.code.DeskKeys.save(this, map)
            refreshDeskKeys()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun exitBackgroundMode() {
        bgOverlay?.let { screenFrame.removeView(it) }
        bgOverlay = null
        monitor.visibility = View.VISIBLE
        appsMonitor?.visibility = View.VISIBLE
        monitorStand.alpha = 1f
        webcam.visibility = View.VISIBLE
        applyBackgroundMatrix()
    }

    // ── Widgets ──────────────────────────────────────────────────

    private fun makeWidgetPage(key: String) = WidgetPageView(
        context = this,
        pageKey = key,
        host = widgetHost,
        store = widgetStore,
        typeface = codeTypeface,
        onAddRequested = { requestAddWidget(it) },
        onWidgetMenu = { page, index, member -> showWidgetMenu(page, index, member) },
        onDragging = { windowDragging = it },
    )

    /** A widget window is being dragged: the screen's swipe gestures keep out of it. */
    private var windowDragging = false

    /** First run with a layout file: bring over the One UI home widgets, one prompt each. */
    private fun maybeImportWidgets() {
        if (isFinishing || !CodeLayout.isActive(this) || CodeLayout.widgetsImported(this)) return
        if (pendingPage != null) return
        CodeLayout.markWidgetsImported(this)
        widgetQueue.clear()
        widgetQueue.addAll(CodeLayout.widgetSpecs(this))
        processWidgetQueue()
    }

    private fun processWidgetQueue() {
        val awm = AppWidgetManager.getInstance(this)
        while (true) {
            val spec = widgetQueue.removeFirstOrNull() ?: return
            val cn = ComponentName.unflattenFromString(spec.optString("provider")) ?: continue
            val info = awm.installedProviders.firstOrNull { it.provider == cn } ?: continue
            pendingSpec = spec
            bindWidget(spec.optString("page", "left"), info)
            return
        }
    }

    private fun requestAddWidget(page: String) {
        val awm = AppWidgetManager.getInstance(this)
        val providers = awm.installedProviders
            .map { info ->
                val app = runCatching {
                    packageManager.getApplicationLabel(
                        packageManager.getApplicationInfo(info.provider.packageName, 0)
                    ).toString()
                }.getOrDefault(info.provider.packageName)
                Triple(app, info.loadLabel(packageManager) ?: "", info)
            }
            .sortedWith(compareBy({ it.first.lowercase() }, { it.second.lowercase() }))
        if (providers.isEmpty()) {
            Toast.makeText(this, "추가할 수 있는 위젯이 없어요", Toast.LENGTH_SHORT).show()
            return
        }
        // Step 1, like One UI: pick the app (icon, name, how many widgets it has).
        val byApp = providers.groupBy { it.first }.toList()
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = byApp.size
            override fun getItem(p: Int) = byApp[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convertView: View?, parent: ViewGroup): View {
                val (app, list) = byApp[p]
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(18), dp(10), dp(18), dp(10))
                    addView(ImageView(context), LinearLayout.LayoutParams(dp(36), dp(36)))
                    addView(TextView(context).apply { textSize = 15f; setPadding(dp(14), 0, 0, 0) },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(context).apply { textSize = 13f; alpha = 0.6f })
                }
                (row.getChildAt(0) as ImageView).setImageDrawable(runCatching {
                    packageManager.getApplicationIcon(list.first().third.provider.packageName)
                }.getOrNull())
                (row.getChildAt(1) as TextView).text = app
                (row.getChildAt(2) as TextView).text = "${list.size}"
                return row
            }
        }
        AlertDialog.Builder(this)
            .setTitle("위젯 추가")
            .setAdapter(adapter) { _, which ->
                val (app, list) = byApp[which]
                showWidgetPreviews(page, app, list.map { it.third })
            }
            .show()
    }

    /** Step 2: that app's widgets, each shown as it will look, with its default size. */
    @SuppressLint("SetTextI18n")
    private fun showWidgetPreviews(page: String, app: String, infos: List<AppWidgetProviderInfo>) {
        val d = resources.displayMetrics.density
        val maxPreviewW = (resources.displayMetrics.widthPixels * 0.72f).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(12))
        }
        var dialog: AlertDialog? = null
        infos.forEach { info ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(10), dp(12), dp(10), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.argb(0x22, 0xFF, 0xFF, 0xFF))
                }
                isClickable = true
                setOnClickListener {
                    dialog?.dismiss()
                    pendingSpec = null
                    bindWidget(page, info)
                }
            }
            card.addView(widgetPreview(info, maxPreviewW))
            card.addView(TextView(this).apply {
                text = "${info.loadLabel(packageManager) ?: app}   " +
                    "${(info.minWidth / d).toInt()}×${(info.minHeight / d).toInt()}"
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            })
            column.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) })
        }
        val scroll = android.widget.ScrollView(this).apply { addView(column) }
        dialog = AlertDialog.Builder(this)
            .setTitle(app)
            .setView(scroll)
            .setNegativeButton("뒤로") { _, _ -> requestAddWidget(page) }
            .create()
        dialog.show()
    }

    /**
     * What a widget looks like before adding it: its live preview layout on Android 12+ when
     * it has one, else its preview image, else the app icon. Kept within [maxW], aspect intact.
     */
    private fun widgetPreview(info: AppWidgetProviderInfo, maxW: Int): View {
        val wantW = info.minWidth.coerceAtLeast(dp(120))
        val wantH = info.minHeight.coerceAtLeast(dp(60))
        val s = minOf(1f, maxW.toFloat() / wantW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.previewLayout != 0) {
            runCatching {
                val rv = android.widget.RemoteViews(info.provider.packageName, info.previewLayout)
                val holder = FrameLayout(this)
                val v = rv.apply(this, holder)
                holder.addView(v, FrameLayout.LayoutParams(wantW, wantH))
                v.pivotX = 0f; v.pivotY = 0f; v.scaleX = s; v.scaleY = s
                return FrameLayout(this).apply {
                    addView(holder, FrameLayout.LayoutParams(wantW, wantH))
                    layoutParams = LinearLayout.LayoutParams((wantW * s).toInt(), (wantH * s).toInt())
                    clipChildren = true
                }
            }
        }
        val img = runCatching { info.loadPreviewImage(this, resources.displayMetrics.densityDpi) }.getOrNull()
            ?: runCatching { info.loadIcon(this, resources.displayMetrics.densityDpi) }.getOrNull()
        return ImageView(this).apply {
            setImageDrawable(img)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            maxWidth = maxW
            maxHeight = dp(260)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun bindWidget(page: String, info: AppWidgetProviderInfo) {
        val awm = AppWidgetManager.getInstance(this)
        val id = widgetHost.allocateAppWidgetId()
        pendingPage = page
        pendingWidgetId = id
        if (awm.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)) {
            configureOrFinish(id, info)
        } else {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_BIND)
        }
    }

    private fun configureOrFinish(id: Int, info: AppWidgetProviderInfo) {
        val optional = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) != 0
        if (info.configure != null && !optional) {
            try {
                widgetHost.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIG, null)
                return
            } catch (_: Exception) {
                // Fall through: place it unconfigured rather than lose it.
            }
        }
        finishAddWidget(id)
    }

    private fun finishAddWidget(id: Int) {
        val page = pendingPage ?: return
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id)
        val d = resources.displayMetrics.density
        val spec = pendingSpec
        val h = spec?.optInt("heightDp", 0)?.takeIf { it > 0 }
            ?: ((info?.minHeight ?: 0) / d).toInt().coerceIn(110, 400)
        val w = spec?.optInt("widthPct", 100) ?: 100
        val list = widgetStore.load(page)
        list += PlacedWidget(id, h, w)
        widgetStore.save(page, list)
        widgetPages[page]?.rebuild()
        clearPending()
        processWidgetQueue()
    }

    private fun failAddWidget(id: Int) {
        runCatching { widgetHost.deleteAppWidgetId(id) }
        clearPending()
        processWidgetQueue()
    }

    private fun clearPending() {
        pendingPage = null
        pendingSpec = null
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val id = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId)
            ?: pendingWidgetId
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        when (requestCode) {
            REQ_BIND -> if (resultCode == RESULT_OK) {
                val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id)
                if (info != null) configureOrFinish(id, info) else failAddWidget(id)
            } else {
                failAddWidget(id)
            }
            REQ_CONFIG -> if (resultCode == RESULT_OK) finishAddWidget(id) else failAddWidget(id)
        }
    }

    /**
     * Long-press menu of a widget window. [member] is the widget on top of the window's stack:
     * unstacking and deleting act on that one; the rest act on the whole window.
     */
    private fun showWidgetMenu(page: String, index: Int, member: Int) {
        val list = widgetStore.load(page)
        val placed = list.getOrNull(index) ?: return
        val stacked = placed.ids.size > 1
        val moved = placed.dxDp != 0 || placed.dyDp != 0
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "크기 조절 (너비·높이)" to { showWidgetSizeDialog(page, index) }
        if (moved) actions += "위치 초기화" to {
            list[index] = placed.copy(dxDp = 0, dyDp = 0)
            saveWidgets(page, list)
        }
        if (stacked) actions += "스택에서 꺼내기" to {
            // The shown widget leaves the stack as its own window right after it.
            list[index] = placed.without(member) ?: placed
            list.add(index + 1, PlacedWidget(member, placed.heightDp, placed.widthPct))
            saveWidgets(page, list)
        }
        actions += "앞으로 이동" to {
            if (index > 0) list.add(index - 1, list.removeAt(index))
            saveWidgets(page, list)
        }
        actions += "뒤로 이동" to {
            if (index < list.size - 1) list.add(index + 1, list.removeAt(index))
            saveWidgets(page, list)
        }
        actions += "다른 창으로 이동" to {
            val other = if (page == "left") "right" else "left"
            list.removeAt(index)
            widgetStore.save(other, widgetStore.load(other).apply {
                add(placed.copy(dxDp = 0, dyDp = 0))
            })
            widgetPages[other]?.rebuild()
            saveWidgets(page, list)
        }
        actions += (if (stacked) "이 위젯 삭제" else "삭제") to {
            val rest = placed.without(member)
            if (rest == null) list.removeAt(index) else list[index] = rest
            if (!com.slate.launcher.code.ScreenPrefs.otherScreenUses(this, member)) {
                widgetHost.deleteAppWidgetId(member)
            }
            saveWidgets(page, list)
        }
        AlertDialog.Builder(this)
            .setTitle(AppWidgetManager.getInstance(this).getAppWidgetInfo(member)
                ?.loadLabel(packageManager) ?: "위젯")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    private fun saveWidgets(page: String, list: List<PlacedWidget>) {
        widgetStore.save(page, list)
        widgetPages[page]?.rebuild()
    }

    /** Two sliders with live preview; the dialog sits at the bottom so the widget stays visible. */
    @SuppressLint("SetTextI18n")
    private fun showWidgetSizeDialog(page: String, index: Int) {
        val list = widgetStore.load(page)
        val placed = list.getOrNull(index) ?: return
        var h = placed.heightDp
        var w = placed.widthPct
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val wLabel = TextView(this)
        val hLabel = TextView(this)
        fun labels() { wLabel.text = "너비  $w%"; hLabel.text = "높이  ${h}dp" }
        labels()
        val wBar = SeekBar(this).apply { max = 80; progress = w - 20; termTint() }
        val hBar = SeekBar(this).apply { max = 460; progress = h - 60; termTint() }
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                w = (wBar.progress + 20) / 5 * 5
                h = hBar.progress + 60
                labels()
                widgetPages[page]?.previewSize(index, h, w)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        wBar.setOnSeekBarChangeListener(listener)
        hBar.setOnSeekBarChangeListener(listener)
        box.addView(wLabel); box.addView(wBar); box.addView(hLabel); box.addView(hBar)
        val dialog = AlertDialog.Builder(this)
            .setTitle("위젯 크기")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                list[index] = placed.copy(heightDp = h, widthPct = w)
                widgetStore.save(page, list)
                widgetPages[page]?.rebuild()
            }
            .setNegativeButton("취소") { _, _ -> widgetPages[page]?.rebuild() }
            .setOnCancelListener { widgetPages[page]?.rebuild() }
            .create()
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM)
            setDimAmount(0f)
        }
        dialog.show()
    }

    // ── System bars ──────────────────────────────────────────────

    private fun applySystemBarColors() {
        // Bars float over the wallpaper; the terminal window draws its own chrome.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        if (prefs.hideStatusBar) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun withAlpha(color: Int, alpha: Int) =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** Terminal-green slider, whatever theme it was created under. */
    private fun SeekBar.termTint() {
        val green = android.content.res.ColorStateList.valueOf(Color.parseColor("#16C60C"))
        thumbTintList = green
        progressTintList = green
        progressBackgroundTintList =
            android.content.res.ColorStateList.valueOf(Color.parseColor("#3A3A3A"))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun isDefaultLauncher(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            return roleManager.isRoleHeld(RoleManager.ROLE_HOME)
        }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = packageManager.resolveActivity(
            intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
        )
        return info?.activityInfo?.packageName == packageName
    }

    companion object {
        private const val WIDGET_HOST_ID = 0x5C0DE
        private const val REQ_BIND = 7101
        private const val REQ_CONFIG = 7102
        private const val USER = "limjy"
        private const val HOST = "fold7"
        private const val DEF_X = 0.03f
        private const val DEF_Y = 0.01f
        private const val DEF_W = 0.94f
        private const val DEF_H = 0.62f
        // Unfolded: a lower window leaves room for the stand and the keyboard below it.
        private const val DEF_Y_IN = 0.02f
        private const val DEF_H_IN = 0.46f
        private const val COVER_STAND_SCALE = 0.85f
        // Galaxy Z Fold7 screens, for the lock wallpapers of the screen not currently in use.
        private const val COVER_W = 1080
        private const val COVER_H = 2520
        private const val INNER_W = 1968
        private const val INNER_H = 2184
        // One UI wallpaper "which" bits: MAIN = inner screen, SUB = cover screen.
        private const val SEM_DISPLAY_MAIN = 4
        private const val SEM_DISPLAY_SUB = 16
        // Unfolded: the gap between the two monitors, like two bezels side by side.
        private const val DUAL_GAP_DP = 10
        // Window chrome, set off from the desk picture's dark grey.
        private const val TITLE_BAR_COLOR = "#2C2C34"
        private const val TITLE_BAR_HIGHLIGHT = "#4A4A56"
        private const val WINDOW_BORDER_COLOR = "#44444F"
        // Widget pages: the bare monitor (bezel matches the stand, see MonitorStandView).
        private const val SCREEN_FILL = "#0A0A0C"
        private const val BEZEL_COLOR = "#2A2A2A"

        fun parseColorSafe(hex: String, fallback: Int = Color.BLACK): Int = try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            fallback
        }

        fun isColorLight(color: Int): Boolean {
            val r = Color.red(color) / 255.0
            val g = Color.green(color) / 255.0
            val b = Color.blue(color) / 255.0
            val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
            return luminance > 0.5
        }

        fun applyColorToLockscreen(context: Context, colorInt: Int): Boolean {
            return try {
                val wm = WallpaperManager.getInstance(context)
                val size = wm.desiredMinimumWidth.coerceAtLeast(1) to
                        wm.desiredMinimumHeight.coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawRect(
                    0f, 0f, size.first.toFloat(), size.second.toFloat(),
                    Paint().apply { color = colorInt }
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    wm.setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK)
                } else {
                    wm.setBitmap(bitmap)
                }
                bitmap.recycle()
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
