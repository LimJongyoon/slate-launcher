package com.slate.launcher.code

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import kotlin.math.ln

/**
 * How much each app has been used lately, from the system's usage stats (every way an app was
 * opened counts, not just launches from here). Needs "usage access", granted once in Settings.
 */
object UsageRank {
    private const val WINDOW_MS = 14L * 24 * 60 * 60 * 1000
    private const val CACHE_MS = 30_000L

    @Volatile private var cachedAt = 0L
    @Volatile private var cached: Map<String, Float> = emptyMap()

    /** Last computed scores, without touching the system (safe on the main thread). */
    fun peek(): Map<String, Float> = cached

    fun hasAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Package → 0..1 over the last two weeks: half foreground time, half how many times it was
     * opened, each on a log scale against the top app (so a few heavy apps don't flatten
     * everything else). Empty without access.
     */
    fun scores(context: Context, force: Boolean = false): Map<String, Float> {
        val now = System.currentTimeMillis()
        if (!force && now - cachedAt < CACHE_MS) return cached
        cachedAt = now
        if (!hasAccess(context)) { cached = emptyMap(); return cached }
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val minutes = runCatching { usm.queryAndAggregateUsageStats(now - WINDOW_MS, now) }
            .getOrNull().orEmpty()
            .mapValues { it.value.totalTimeInForeground / 60_000f }
            .filter { it.value >= 1f && it.key != context.packageName }
        val opens = openCounts(usm, now - WINDOW_MS, now)
            .filter { it.key != context.packageName }
        fun logScale(m: Map<String, Float>): Map<String, Float> {
            val top = m.values.maxOrNull()?.takeIf { it > 0f } ?: return emptyMap()
            val logTop = ln(1f + top)
            return m.mapValues { (ln(1f + it.value) / logTop).coerceIn(0f, 1f) }
        }
        val time = logScale(minutes)
        val count = logScale(opens.mapValues { it.value.toFloat() })
        cached = (time.keys + count.keys).associateWith {
            0.5f * (time[it] ?: 0f) + 0.5f * (count[it] ?: 0f)
        }
        return cached
    }

    /**
     * Times each app was opened: one per switch INTO the app (moving between its own screens
     * doesn't count), from the system's event log.
     */
    private fun openCounts(usm: UsageStatsManager, from: Long, to: Long): Map<String, Int> {
        val events = runCatching { usm.queryEvents(from, to) }.getOrNull() ?: return emptyMap()
        val counts = HashMap<String, Int>()
        val e = android.app.usage.UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            @Suppress("DEPRECATION")
            if (e.eventType != android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) continue
            val pkg = e.packageName ?: continue
            if (pkg != last) counts[pkg] = (counts[pkg] ?: 0) + 1
            last = pkg
        }
        return counts
    }
}
