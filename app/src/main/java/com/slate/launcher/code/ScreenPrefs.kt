package com.slate.launcher.code

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * Folded (cover) and unfolded (inner) screens are set up independently: font size, home apps,
 * widgets, window place, colors... Each screen has its own copy of every settings file. The
 * cover screen keeps the original files; the inner screen's are the same names + [SUFFIX].
 *
 * Activities route [Context.getSharedPreferences] through [map] (see MainActivity /
 * SettingsActivity), so everything built on an activity context lands in the right copy
 * without knowing about screens. On first run the cover files are copied over once, so both
 * screens start from the same setup and drift apart from there.
 *
 * Shared on purpose: `slate_device_prefs` (PIN and other device-only state) and the desk
 * picture itself.
 */
object ScreenPrefs {

    private const val SUFFIX = "__inner"
    private const val FLAG = "screens_split_v1"
    private val PER_SCREEN = setOf("slate_prefs", "slate_code", "slate_code_widgets")

    fun isInner(context: Context): Boolean =
        context.resources.configuration.smallestScreenWidthDp >= 600

    fun name(base: String, inner: Boolean): String =
        if (inner && base in PER_SCREEN) base + SUFFIX else base

    /** The prefs file [base] stands for on the screen [context] is showing on. */
    fun map(context: Context, base: String): String =
        name(base, runCatching { isInner(context) }.getOrDefault(false))

    /** A screen's copy, read straight from the app context (no screen routing). */
    fun raw(context: Context, base: String, inner: Boolean): SharedPreferences =
        context.applicationContext.getSharedPreferences(name(base, inner), Context.MODE_PRIVATE)

    fun layoutFile(context: Context, inner: Boolean = isInner(context)): File? =
        context.getExternalFilesDir(null)?.let {
            File(it, if (inner) "oneui_layout$SUFFIX.json" else "oneui_layout.json")
        }

    /** Once: give the inner screen a copy of the current (cover) setup. */
    fun migrate(context: Context) {
        val app = context.applicationContext
        val flags = app.getSharedPreferences("slate_device_prefs", Context.MODE_PRIVATE)
        if (flags.getBoolean(FLAG, false)) return
        for (base in PER_SCREEN) {
            val from = app.getSharedPreferences(base, Context.MODE_PRIVATE)
            val to = app.getSharedPreferences(base + SUFFIX, Context.MODE_PRIVATE).edit()
            to.clear()
            for ((k, v) in from.all) {
                when (v) {
                    is String -> to.putString(k, v)
                    is Int -> to.putInt(k, v)
                    is Long -> to.putLong(k, v)
                    is Float -> to.putFloat(k, v)
                    is Boolean -> to.putBoolean(k, v)
                    is Set<*> -> to.putStringSet(k, v.filterIsInstance<String>().toSet())
                }
            }
            to.commit()
        }
        runCatching {
            val src = layoutFile(app, inner = false)
            val dst = layoutFile(app, inner = true)
            if (src != null && dst != null && src.exists()) src.copyTo(dst, overwrite = true)
        }
        flags.edit().putBoolean(FLAG, true).commit()
    }

    /** True when the other screen still shows [widgetId], so it must not be deleted. */
    fun otherScreenUses(context: Context, widgetId: Int): Boolean {
        val other = raw(context, "slate_code_widgets", !isInner(context))
        val id = widgetId.toString()
        return other.all.values.any { v ->
            (v as? String).orEmpty().split(",").any { token ->
                token.substringBefore(":").split("+").any { it == id }
            }
        }
    }
}
