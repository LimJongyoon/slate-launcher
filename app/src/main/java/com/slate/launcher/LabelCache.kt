package com.slate.launcher

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide cache of main-profile app labels.
 *
 * [AppRepository.getAllApps] runs several times on every return to home (the home list, the
 * desk keys, the unfolded apps window), and each pass used to call [ResolveInfo.loadLabel] for
 * every launcher activity - ~190 resource loads on the main thread, the stutter when coming
 * back from an app. The package query itself still runs every time (it is what tells us what
 * is installed); only the label text is remembered.
 *
 * A package's labels are dropped when LauncherApps reports it added, removed or changed
 * (updates, enable/disable, locale-specific resources); everything is dropped on a locale
 * change. A long backstop TTL covers any callback that never arrives.
 */
object LabelCache {
    private const val TTL_MS = 30 * 60_000L

    private data class Entry(val label: String, val at: Long)

    private val labels = ConcurrentHashMap<String, Entry>()
    @Volatile private var locale: Locale? = null
    @Volatile private var registered = false

    fun label(context: Context, info: ResolveInfo, pm: PackageManager): String {
        ensureRegistered(context)
        val now = Locale.getDefault()
        if (now != locale) { labels.clear(); locale = now }
        val key = info.activityInfo.packageName + "/" + info.activityInfo.name
        val t = android.os.SystemClock.elapsedRealtime()
        labels[key]?.let { if (t - it.at < TTL_MS) return it.label }
        return info.loadLabel(pm).toString().also { labels[key] = Entry(it, t) }
    }

    /** How long one launcher-activity query is shared (one return to home's worth of callers). */
    private const val QUERY_SHARE_MS = 1_000L

    @Volatile private var query: List<ResolveInfo>? = null
    @Volatile private var queryAt = 0L

    /**
     * The launcher-activity query, shared by callers within [QUERY_SHARE_MS] of each other.
     * An empty result (a transient package-manager failure) is never shared, and any package
     * change drops the shared copy at once.
     */
    fun launcherActivities(context: Context, load: () -> List<ResolveInfo>): List<ResolveInfo> {
        ensureRegistered(context)
        val t = android.os.SystemClock.elapsedRealtime()
        query?.let { if (t - queryAt < QUERY_SHARE_MS) return it }
        return load().also {
            if (it.isNotEmpty()) { query = it; queryAt = t } else query = null
        }
    }

    private fun dropPackage(pkg: String) {
        query = null
        val prefix = "$pkg/"
        labels.keys.removeAll { it.startsWith(prefix) }
    }

    private fun ensureRegistered(context: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            val la = context.applicationContext
                .getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return
            runCatching {
                la.registerCallback(object : LauncherApps.Callback() {
                    override fun onPackageRemoved(p: String, u: UserHandle) = dropPackage(p)
                    override fun onPackageAdded(p: String, u: UserHandle) = dropPackage(p)
                    override fun onPackageChanged(p: String, u: UserHandle) = dropPackage(p)
                    override fun onPackagesAvailable(ps: Array<out String>, u: UserHandle, r: Boolean) =
                        ps.forEach { dropPackage(it) }
                    override fun onPackagesUnavailable(ps: Array<out String>, u: UserHandle, r: Boolean) =
                        ps.forEach { dropPackage(it) }
                }, Handler(Looper.getMainLooper()))
                registered = true
            }
        }
    }
}
