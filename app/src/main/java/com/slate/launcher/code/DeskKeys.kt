package com.slate.launcher.code

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import org.json.JSONObject
import kotlin.math.hypot

/**
 * Keyboard shortcuts on the desk: the keyboard in the background picture gets real letters.
 * A key with an app assigned is "engraved" (letter in the app's category colour, soft
 * backlight) and opens that app when tapped.
 *
 * Key centres are modelled on the picture's QWERTY layout, in its own pixel space
 * ([IMG_W]×[IMG_H]), and mapped to the screen with the background's current matrix, so
 * moving or zooming the background carries the keys along.
 */
object DeskKeys {
    // background.png (1080×2520): the keyboard is tilted about -32°. Each keycap's centre
    // was found by segmenting the caps in the picture (centroid of each cap), not modelled.
    private const val IMG_W = 1080f
    private const val IMG_H = 2520f
    const val ANGLE = -32.2f
    const val CAP = 33f                  // keycap size, picture px

    private val measured = mapOf(
        'Q' to (221.1f to 1923.0f), 'W' to (255.9f to 1901.0f), 'E' to (290.7f to 1879.0f),
        'R' to (325.5f to 1857.0f), 'T' to (360.4f to 1835.0f), 'Y' to (395.3f to 1813.1f),
        'U' to (429.6f to 1791.0f), 'I' to (464.5f to 1769.4f), 'O' to (499.3f to 1747.4f),
        'P' to (534.2f to 1725.5f),
        'A' to (260.4f to 1947.3f), 'S' to (295.3f to 1925.2f), 'D' to (330.1f to 1903.3f),
        'F' to (365.0f to 1881.3f), 'G' to (399.9f to 1859.3f), 'H' to (434.7f to 1837.3f),
        'J' to (469.1f to 1815.7f), 'K' to (503.9f to 1793.7f), 'L' to (538.7f to 1771.7f),
        'Z' to (265.5f to 1993.5f), 'X' to (300.4f to 1971.5f), 'C' to (334.9f to 1949.5f),
        'V' to (369.6f to 1927.5f), 'B' to (404.4f to 1905.6f), 'N' to (439.3f to 1883.5f),
        'M' to (474.1f to 1861.5f),
    )

    /** The mouse (LED at 888,1971; body below it): tapping it opens the whole-phone search. */
    val mouse: Pair<Float, Float> = 885f / IMG_W to 2035f / IMG_H
    const val MOUSE_R = 75f

    /** Letter → centre as a fraction of the picture (so a resampled bitmap still lines up). */
    val centres: Map<Char, Pair<Float, Float>> =
        measured.mapValues { (_, p) -> p.first / IMG_W to p.second / IMG_H }

    private val defaults = linkedMapOf(
        'P' to "com.samsung.android.dialer",        // Phone
        'M' to "com.samsung.android.messaging",     // Messages
        'L' to "jp.naver.line.android",             // LINE
        'W' to "com.whatsapp",                      // WhatsApp
        'K' to "com.kakao.talk",                    // KakaoTalk
        'N' to "com.locnall.KimGiSa",               // Kakao Navi
    )

    private fun prefs(c: Context) = c.getSharedPreferences("slate_code", Context.MODE_PRIVATE)

    /** Only meaningful on the keyboard picture; a newly picked photo turns this off. */
    fun enabled(c: Context) = prefs(c).getBoolean("desk_keys_enabled", true)
    fun setEnabled(c: Context, on: Boolean) =
        prefs(c).edit().putBoolean("desk_keys_enabled", on).apply()

    fun load(c: Context): MutableMap<Char, String> {
        val raw = prefs(c).getString(KEY, null)
        if (raw == null) {
            val pm = c.packageManager
            val seeded = defaults.filterValues { pm.getLaunchIntentForPackage(it) != null }
            save(c, seeded)
            return seeded.toMutableMap()
        }
        return runCatching {
            val o = JSONObject(raw)
            o.keys().asSequence().mapNotNull { k ->
                k.firstOrNull()?.let { it to o.getString(k) }
            }.toMap().toMutableMap()
        }.getOrDefault(mutableMapOf())
    }

    fun save(c: Context, map: Map<Char, String>) {
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k.toString(), v) }
        prefs(c).edit().putString(KEY, o.toString()).apply()
    }

    // v2: the communication set (phone, messages, LINE, WhatsApp, KakaoTalk, Kakao Navi).
    private const val KEY = "desk_keys_v2"
}

/** Draws the engraved keys over the background picture. Never takes touches itself. */
class DeskKeysView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Letter → (package, colour, has notification). */
    data class Assigned(val pkg: String, val color: Int, val notif: Boolean)

    var assigned: Map<Char, Assigned> = emptyMap()
        set(v) { field = v; invalidate() }

    /** Edit mode: every letter is shown faintly so free keys can be picked. */
    var editMode = false
        set(v) { field = v; invalidate() }

    var typeface: Typeface? = null
        set(v) { field = v; letter.typeface = v; invalidate() }

    private var matrix: Matrix? = null
    private var bmpW = 0
    private var bmpH = 0
    private var pressed: Char? = null

    private val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0x70, 0, 0, 0) }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(0x55, 0x16, 0xC6, 0x0C)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF5F56") }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pt = FloatArray(2)

    /** The background's image→screen matrix, or null when the picture isn't shown. */
    fun setMatrix(m: Matrix?, bitmapW: Int, bitmapH: Int) {
        matrix = m?.let { Matrix(it) }
        bmpW = bitmapW; bmpH = bitmapH
        invalidate()
    }

    private fun scale(): Float {
        val m = matrix ?: return 0f
        val v = FloatArray(9); m.getValues(v)
        return v[Matrix.MSCALE_X] * (bmpW / 1080f)
    }

    /** Screen-space centre of a key (view coordinates). */
    private fun centre(ch: Char): Pair<Float, Float>? {
        val m = matrix ?: return null
        val (fx, fy) = DeskKeys.centres[ch] ?: return null
        pt[0] = fx * bmpW; pt[1] = fy * bmpH
        m.mapPoints(pt)
        return pt[0] to pt[1]
    }

    /** Which key is under (x, y) in view coordinates; in normal mode only assigned keys. */
    fun keyAt(x: Float, y: Float): Char? {
        if (matrix == null) return null
        val r = DeskKeys.CAP * scale() * 0.62f
        var best: Char? = null
        var bestD = Float.MAX_VALUE
        for (ch in DeskKeys.centres.keys) {
            if (!editMode && ch !in assigned) continue
            val (cx, cy) = centre(ch) ?: continue
            val d = hypot(x - cx, y - cy)
            if (d < r && d < bestD) { best = ch; bestD = d }
        }
        return best
    }

    /** Is (x, y) on the mouse in the picture? */
    fun mouseAt(x: Float, y: Float): Boolean {
        val m = matrix ?: return false
        pt[0] = DeskKeys.mouse.first * bmpW; pt[1] = DeskKeys.mouse.second * bmpH
        m.mapPoints(pt)
        return hypot(x - pt[0], y - pt[1]) < DeskKeys.MOUSE_R * scale()
    }

    /** Key rectangle on screen (axis-aligned bounds), for the launch animation. */
    fun keyBounds(ch: Char): android.graphics.Rect? {
        val (cx, cy) = centre(ch) ?: return null
        val h = (DeskKeys.CAP * scale() / 2).toInt()
        return android.graphics.Rect(cx.toInt() - h, cy.toInt() - h, cx.toInt() + h, cy.toInt() + h)
    }

    fun press(ch: Char?) { pressed = ch; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (matrix == null) return
        val s = scale()
        val cap = DeskKeys.CAP * s
        val half = cap / 2f
        val rect = RectF(-half, -half, half, half)
        val corner = cap * 0.16f
        letter.textSize = cap * 0.6f
        letter.alpha = 0xFF
        outline.strokeWidth = (1.2f * resources.displayMetrics.density).coerceAtLeast(1f)

        for (ch in DeskKeys.centres.keys) {
            val a = assigned[ch]
            if (a == null && !editMode) continue
            val (cx, cy) = centre(ch) ?: continue
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(DeskKeys.ANGLE)
            val down = pressed == ch
            if (down) canvas.scale(0.9f, 0.9f)

            if (a != null) {
                // An accent keycap: dark, backlit legend and rim in the app's colour.
                val r = Color.red(a.color); val g = Color.green(a.color); val b = Color.blue(a.color)
                glow.shader = null
                glow.style = Paint.Style.FILL
                glow.color = Color.argb(0x55, r, g, b)
                glow.maskFilter = null
                // Light spill around the cap (underglow).
                val spill = RectF(rect).apply { inset(-cap * 0.12f, -cap * 0.12f) }
                glow.shader = android.graphics.RadialGradient(
                    0f, 0f, cap * 0.85f,
                    Color.argb(0x50, r, g, b), Color.argb(0x00, r, g, b),
                    android.graphics.Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(spill, corner * 1.4f, corner * 1.4f, glow)
                glow.shader = null
                // The cap itself.
                glow.color = Color.rgb(0x16, 0x17, 0x1C)
                canvas.drawRoundRect(rect, corner, corner, glow)
                // Rim.
                rim.color = Color.argb(0xB0, r, g, b)
                rim.strokeWidth = cap * 0.045f
                canvas.drawRoundRect(rect, corner, corner, rim)
                // Legend.
                letter.color = a.color
                letter.setShadowLayer(cap * 0.18f, 0f, 0f, a.color)
                canvas.drawText(ch.toString(), 0f, letter.textSize * 0.36f, letter)
                letter.clearShadowLayer()
                if (a.notif) canvas.drawCircle(half * 0.6f, -half * 0.6f, cap * 0.1f, dot)
                if (editMode) canvas.drawRoundRect(spill, corner, corner, outline)
            } else {
                // Edit mode, free key: a faint letter to aim at.
                letter.color = Color.WHITE
                letter.alpha = 0x55
                canvas.drawText(ch.toString(), 0f, letter.textSize * 0.36f, letter)
            }
            if (down) canvas.drawRoundRect(rect, corner, corner, shade)
            canvas.restore()
        }
    }
}
