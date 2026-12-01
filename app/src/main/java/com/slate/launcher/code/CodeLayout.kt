package com.slate.launcher.code

import android.content.Context
import android.content.pm.ApplicationInfo
import com.slate.launcher.AppInfo
import com.slate.launcher.Folder
import com.slate.launcher.HomeItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The One UI layout imported from `oneui_layout.json` (pushed into this app's external files
 * dir), plus the "syntax highlighting": every app gets a color from the category (One UI
 * folder) it belongs to, so similar apps share a color the way tokens of one kind do in code.
 *
 * Entries reference apps by their launcher label, resolved against the live app list on every
 * render, so a reinstall or update never breaks the layout.
 */
object CodeLayout {

    const val MODE_HOME = "home"   // `ls ~`  - the One UI home screen
    const val MODE_ALL = "all"     // `ls -a` - the One UI apps screen

    private sealed class Entry {
        data class App(val label: String) : Entry()
        data class Dir(val name: String, val labels: List<String>) : Entry()
    }

    private class Layout(
        val home: List<Entry>,
        val dock: List<Entry>,
        val drawer: List<Entry>,
        val widgets: JSONArray,
        val mtime: Long,
        val path: String,
    )

    private var cached: Layout? = null

    /** Terminal palette, one color per category. Unknown folder names fall back by hash. */
    private val palette = mapOf(
        "돈" to "#F9F1A5",
        "쇼핑" to "#E74856",
        "이동" to "#3B78FF",
        "여행" to "#61D6D6",
        "SNS" to "#C586C0",
        "소셜" to "#C586C0",
        "밥" to "#F7A35C",
        "전기충전" to "#16C60C",
        "도파민" to "#FF79C6",
        "일해야지" to "#9CDCFE",
        "Google" to "#9CDCFE",
        "Microsoft" to "#9CDCFE",
        "바코드" to "#D7BA7D",
        "굿락" to "#8A8A8A",
        "Samsung" to "#8A8A8A",
        "휴지통" to "#6E6E6E",
    )
    private val fallbackPalette = listOf("#B5CEA8", "#CE9178", "#4EC9B0", "#DCDCAA", "#569CD6")

    /**
     * Folders named after a vendor (Google/, Samsung/...) say nothing about what an app does,
     * so their members (and apps in no folder) get a finer per-app category instead.
     */
    private val vendorFolders = setOf("Google", "Microsoft", "Samsung", "굿락", "휴지통")

    /** Fine categories: colour + package fragments that put an app in it. First match wins. */
    private val fineCategories: List<Pair<String, List<String>>> = listOf(
        // AI assistants - teal
        "#4EC9B0" to listOf("anthropic", "openai", "apps.bard", "facebook.stella", "bixby", "copilot"),
        // Dev / network / remote - sage
        "#B5CEA8" to listOf("github", "anydesk", "wireguard", "protonvpn", "wakeonlan", "wakdev.wdnfc",
            "figma", "sidescreen", "io.appground.blek", "kr.vck", "humax", "sampleapp"),
        // Notes / tasks / calendar / study - light blue
        "#9CDCFE" to listOf("notion", "todoist", "timetree", "keep", "app.notes", "app.reminder",
            "flexcil", "rememberapp", "ichi2.anki", "thedaybefore", "calendar", "editors.", "officehub",
            "sketchbook", "voicenote", "slack"),
        // Cloud / files - blue
        "#569CD6" to listOf("dropbox", "apps.docs", "dubox", "skydrive", "myfiles", "easymover"),
        // Web / search / translate - khaki
        "#DCDCAA" to listOf("chrome", "sbrowser", "nhn.android.search", "googlequicksearchbox",
            "translator", "interpreter", "adblock", "betafish"),
        // Messaging / calls / mail - purple
        "#C586C0" to listOf("kakao.talk", "messaging", "dialer", "contacts", "whatsapp", "line.android",
            "tencent.mm", "discord", "apps.dynamite", "tachyon", "zoom", "gm", "outlook"),
        // Social / community / dating - coral
        "#CE9178" to listOf("instagram", "pinterest", "linkedin", "bumble", "somoim", "munto",
            "hellotalk", "navercafe", "game.android.community"),
        // Video / music / games - pink
        "#FF79C6" to listOf("youtube", "netflix", "spotify", "videos", "coupang.mobile.play", "nexon",
            "oculus", "guitartuna", "galaxydefense", "app.fm", "songpal", "earphone"),
        // Camera / photos / beauty - gold
        "#E5C07B" to listOf("camera", "gallery3d", "apps.photos", "gorgeous", "peachy"),
        // Food / drink - orange
        "#F7A35C" to listOf("kfc", "vivino", "burgerking", "starbucks", "hollys", "eats", "elandeats",
            "pling"),
        // Shopping - red
        "#E74856" to listOf("costco", "uniqlo", "gmarket", "navershopping", "coupang.mobile", "musinsa",
            "temu", "aliexpress", "ssg", "iparkmall", "emart", "gs25", "wisely"),
        // Money / tax / property - pale yellow
        "#F9F1A5" to listOf("toss", "bank", "sbanking", "hyundaicard", "binance", "dunamu", "jobis.szs",
            "shinhaninvest", "spay", "allproperty", "wsbfarm", "smartcare", "banksalad", "m.hi.co.kr"),
        // Travel - cyan
        "#61D6D6" to listOf("getyourguide", "windfinder", "airbnb", "booking", "agoda", "ctrip", "koreanair",
            "aeromexico", "hanatour", "yanolja", "goodchoice", "travelwallet"),
        // Getting around / car - blue
        "#3B78FF" to listOf("grabtaxi", "ubercab", "kakao.taxi", "tesla", "maps", "nmap", "daum.android.map",
            "tmap", "kimgisa", "parkingshare"),
        // Health / fitness / ID - green
        "#89D185" to listOf("shealth", "severance", "spoany", "mobileid", "watchmanager"),
        // Home / IoT - soft violet
        "#B4A7F5" to listOf("oneconnect", "shome", "app.find"),
        // Tools - light grey
        "#C8C8C8" to listOf("calculator", "clockpackage"),
        // System / tweaks / stores - grey
        "#8A8A8A" to listOf("settings", "vending", "samsungapps", "routine", "goodlock", "keyscafe",
            "themedesigner", "notilus", "soundassistant", "sidegesturepad", "gts", "voc",
            "samsung.sec.android.prd", "v3mobile", "com.tms"),
    )

    /** Exact label overrides, for apps whose package name gives nothing away. */
    private val fineByLabel = mapOf(
        "One UI로 돌아가기" to "#8A8A8A",
    )

    private fun fineColor(app: AppInfo): String? {
        fineByLabel[app.name]?.let { return it }
        val pkg = app.packageName.lowercase()
        return fineCategories.firstOrNull { (_, keys) ->
            keys.any { k -> if (k == "gm") pkg == "com.google.android.gm" else k in pkg }
        }?.first
    }

    fun file(context: Context): File? =
        ScreenPrefs.layoutFile(context)

    fun mode(context: Context): String =
        prefs(context).getString("ls_mode", MODE_HOME) ?: MODE_HOME

    fun setMode(context: Context, mode: String) {
        prefs(context).edit().putString("ls_mode", mode).apply()
    }

    fun isActive(context: Context): Boolean = load(context) != null

    fun colorForFolderName(name: String): String =
        palette[name] ?: fallbackPalette[Math.floorMod(name.hashCode(), fallbackPalette.size)]

    /** Category color for an app, or null to use the normal text color. */
    fun colorFor(context: Context, app: AppInfo): String? {
        if (app.packageName in brandPackages) brandColor(context, app.packageName)?.let { return it }
        val layout = load(context)
        var vendor: String? = null
        if (layout != null) {
            // Drawer folders are the canonical categories; home folders fill the gaps.
            for (e in layout.drawer + layout.home + layout.dock) {
                if (e is Entry.Dir && app.name in e.labels) {
                    if (e.name in vendorFolders) { if (vendor == null) vendor = e.name; continue }
                    return colorForFolderName(e.name)
                }
            }
        }
        return fineColor(app) ?: heuristicColor(context, app) ?: vendor?.let { colorForFolderName(it) }
    }

    /** Apps drawn in their own icon's main color instead of the category palette. */
    private val brandPackages = setOf(
        "com.instagram.android",
        "com.anthropic.claude",
        "com.naver.labs.translator",      // Papago
        "com.kakao.talk",
        "com.samsung.android.dialer",     // 전화
        "com.anydesk.anydeskandroid",
        "com.nhn.android.search",         // NAVER
        "com.openai.chatgpt",
        "com.linkedin.android",
        "com.locnall.KimGiSa",            // 카카오내비
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.nhn.android.nmap",           // 네이버 지도
        "com.coupang.mobile.eats",        // 쿠팡이츠
    )
    private val brandCache = HashMap<String, String?>()

    /** The icon's dominant color, nudged lighter only if it would vanish on the dark window. */
    private fun brandColor(context: Context, pkg: String): String? = brandCache.getOrPut(pkg) {
        runCatching {
            // The app's own icon resource: getApplicationIcon() returns the theme's icon-pack
            // version (round frame, recolored), not the original.
            val pm = context.packageManager
            val icon = runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getResourcesForApplication(ai).getDrawableForDensity(ai.icon, android.util.DisplayMetrics.DENSITY_XXHIGH, null)
            }.getOrNull() ?: pm.getApplicationIcon(pkg)
            val size = 64
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            icon.setBounds(0, 0, size, size)
            icon.draw(canvas)
            val px = IntArray(size * size).also { bmp.getPixels(it, 0, size, 0, 0, size, size) }
            bmp.recycle()
            // Hue histogram over clearly colored pixels (24 buckets of 15°).
            val count = IntArray(24)
            val sumR = LongArray(24); val sumG = LongArray(24); val sumB = LongArray(24)
            var lightN = 0; var lightSum = 0L
            val hsv = FloatArray(3)
            for (c in px) {
                if (android.graphics.Color.alpha(c) < 200) continue
                android.graphics.Color.colorToHSV(c, hsv)
                if (hsv[1] >= 0.35f && hsv[2] >= 0.30f) {
                    val b = (hsv[0] / 15f).toInt().coerceIn(0, 23)
                    count[b]++
                    sumR[b] += android.graphics.Color.red(c).toLong()
                    sumG[b] += android.graphics.Color.green(c).toLong()
                    sumB[b] += android.graphics.Color.blue(c).toLong()
                } else if (hsv[2] >= 0.85f) {
                    lightN++; lightSum += (android.graphics.Color.red(c) + android.graphics.Color.green(c) + android.graphics.Color.blue(c)) / 3
                }
            }
            val best = count.indices.maxBy { count[it] }
            // Monochrome icon (ChatGPT): its light mark is the color.
            if (count[best] < px.size / 50) {
                if (lightN == 0) return@runCatching null
                val v = (lightSum / lightN).toInt()
                return@runCatching String.format("#%02X%02X%02X", v, v, v)
            }
            // The flat fill, not the average: most common exact color in the winning hue band
            // (averaging pulls in anti-aliased edges and muddies the color).
            val mode = px.filter { c ->
                android.graphics.Color.alpha(c) >= 200 && run {
                    android.graphics.Color.colorToHSV(c, hsv)
                    hsv[1] >= 0.35f && hsv[2] >= 0.30f && (hsv[0] / 15f).toInt().coerceIn(0, 23) == best
                }
            }.groupingBy { it and 0xF8F8F8 }.eachCount().maxBy { it.value }.key
            val pick = px.first { (it and 0xF8F8F8) == mode }
            var r = android.graphics.Color.red(pick)
            var g = android.graphics.Color.green(pick)
            var b = android.graphics.Color.blue(pick)
            // Keep it readable on the near-black terminal: lift very dark colors toward white.
            fun lum() = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
            var guard = 0
            while (lum() < 0.15 && guard++ < 20) {
                r += ((255 - r) * 0.12).toInt(); g += ((255 - g) * 0.12).toInt(); b += ((255 - b) * 0.12).toInt()
            }
            String.format("#%02X%02X%02X", r, g, b)
        }.getOrNull()
    }

    private fun heuristicColor(context: Context, app: AppInfo): String? {
        val pkg = app.packageName.lowercase()
        val money = listOf("bank", "card", "pay", "invest", "toss", "finance", "stock", "sbanking")
        if (money.any { it in pkg }) return palette["돈"]
        val info = runCatching {
            context.packageManager.getApplicationInfo(app.packageName, 0)
        }.getOrNull() ?: return null
        return when (info.category) {
            ApplicationInfo.CATEGORY_GAME,
            ApplicationInfo.CATEGORY_VIDEO,
            ApplicationInfo.CATEGORY_AUDIO -> palette["도파민"]
            ApplicationInfo.CATEGORY_SOCIAL -> palette["SNS"]
            ApplicationInfo.CATEGORY_MAPS -> palette["이동"]
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> palette["일해야지"]
            else -> null
        }
    }

    /**
     * The main list for the current mode, or null when no layout has been imported (Slate's
     * own list is used then). Folders are transient [Folder]s with a `code:` id: they are
     * never written to Slate's folder store, so its own folders and backups stay untouched.
     */
    fun homeItems(context: Context, allApps: List<AppInfo>): List<HomeItem>? =
        section(context, allApps, mode(context))

    /** The One UI home screen + dock, or null when no layout is imported. */
    fun homeSection(context: Context, allApps: List<AppInfo>): List<HomeItem>? =
        section(context, allApps, MODE_HOME)

    /** The One UI apps screen: its folders, then every other app A–Z. */
    fun allSection(context: Context, allApps: List<AppInfo>): List<HomeItem>? =
        section(context, allApps, MODE_ALL)

    /** Every layout folder (home and apps screen) whose name matches [query], for search. */
    fun foldersMatching(context: Context, allApps: List<AppInfo>, query: String): List<HomeItem.FolderItem> {
        val items = (allSection(context, allApps).orEmpty() + homeSection(context, allApps).orEmpty())
        return items.filterIsInstance<HomeItem.FolderItem>()
            .filter { it.folder.name.contains(query, ignoreCase = true) }
            .distinctBy { it.folder.name }
    }

    private fun section(context: Context, allApps: List<AppInfo>, mode: String): List<HomeItem>? {
        val layout = load(context) ?: return null
        val byLabel = allApps.groupBy { it.name }
        fun appsFor(labels: List<String>) = labels.mapNotNull { byLabel[it]?.firstOrNull() }
        fun toItems(entries: List<Entry>, prefix: String): List<HomeItem> = entries.mapNotNull { e ->
            when (e) {
                is Entry.App -> byLabel[e.label]?.firstOrNull()?.let { HomeItem.AppItem(it) }
                is Entry.Dir -> {
                    val members = appsFor(e.labels)
                    if (members.isEmpty()) null
                    else HomeItem.FolderItem(
                        Folder(
                            id = "code:$prefix:${e.name}",
                            name = e.name,
                            packages = members.map { it.key }.toMutableList(),
                            color = colorForFolderName(e.name),
                        ),
                        members.size
                    )
                }
            }
        }
        return if (mode == MODE_ALL) {
            val inFolders = layout.drawer.filterIsInstance<Entry.Dir>()
                .flatMap { it.labels }.toSet()
            toItems(layout.drawer, "all") +
                allApps.filter { it.name !in inFolders }
                    .sortedBy { it.name.lowercase() }
                    .map { HomeItem.AppItem(it) }
        } else if (mode == MODE_DOCK) {
            toItems(layout.dock, "dock")
        } else {
            // The dock lives in its own tmux pane now, not at the end of the list.
            toItems(layout.home, "home")
        }
    }

    const val MODE_DOCK = "dock"

    /** The One UI dock (bottom row), shown in the fixed tmux pane. */
    fun dockSection(context: Context, allApps: List<AppInfo>): List<HomeItem>? =
        section(context, allApps, MODE_DOCK)

    /**
     * One-time dock change the user asked for: 전화 · 메시지 · SNS/ · 카카오톡.
     * 메시지 comes out of the SNS folder, YT Music moves from the dock to the home screen.
     */
    fun migrateDockOnce(context: Context) {
        if (prefs(context).getBoolean("dock_v2", false)) return
        if (load(context) == null) return
        edit(context) { root ->
            val dock = root.optJSONArray("dock") ?: JSONArray()
            var sns: JSONObject? = null
            val rest = ArrayList<String>()
            for (i in 0 until dock.length()) when (val v = dock.get(i)) {
                is JSONObject -> if (v.optString("folder") == "SNS") sns = v
                is String -> rest += v
            }
            sns?.optJSONArray("apps")?.let { apps ->
                val left = JSONArray()
                for (j in 0 until apps.length()) apps.optString(j).let { if (it != "메시지") left.put(it) }
                sns!!.put("apps", left)
            }
            val newDock = JSONArray().put("전화").put("메시지")
            sns?.let { newDock.put(it) }
            newDock.put("카카오톡")
            root.put("dock", newDock)
            // Anything else that was in the dock (YT Music) goes to the end of the home screen.
            val home = root.optJSONArray("home") ?: JSONArray().also { root.put("home", it) }
            rest.filter { it != "전화" && it != "카카오톡" && it != "메시지" }.forEach { home.put(it) }
        }
        prefs(context).edit().putBoolean("dock_v2", true).apply()
    }

    fun isCodeFolder(folder: Folder) = folder.id.startsWith("code:")

    /** Widget specs from the layout: provider component string, page, height, width %. */
    fun widgetSpecs(context: Context): List<JSONObject> {
        val arr = load(context)?.widgets ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    // Keyed on the widgets section itself, not the file's mtime: renaming a folder or app
    // rewrites the file, and that must not bring the widget import (and its prompts) back.
    private fun widgetsHash(context: Context) = load(context)?.widgets?.toString()?.hashCode() ?: 0

    fun widgetsImported(context: Context): Boolean {
        val p = prefs(context)
        if (!p.contains("widgets_imported_hash") && p.getLong("widgets_imported_mtime", 0) != 0L) {
            // Imported under the old mtime key: carry that over instead of importing twice.
            markWidgetsImported(context)
            return true
        }
        return p.contains("widgets_imported_hash") &&
            p.getInt("widgets_imported_hash", 0) == widgetsHash(context)
    }

    fun markWidgetsImported(context: Context) {
        prefs(context).edit().putInt("widgets_imported_hash", widgetsHash(context)).apply()
    }

    fun forgetWidgetsImported(context: Context) {
        prefs(context).edit().remove("widgets_imported_hash").remove("widgets_imported_mtime").apply()
    }

    fun invalidate() { cached = null }

    // ── Edits written back to oneui_layout.json (One UI-style renames) ──

    /** "code:<section>:<name>" → section key in the JSON ("home"/"dock"/"drawer") and name. */
    private fun sectionOf(folderId: String): Pair<String, String>? {
        val parts = folderId.split(":", limit = 3)
        if (parts.size != 3 || parts[0] != "code") return null
        val key = when (parts[1]) { "home" -> "home"; "dock" -> "dock"; "all" -> "drawer"; else -> return null }
        return key to parts[2]
    }

    /** Rename one folder (the one you opened: home, dock or apps screen). */
    fun renameFolder(context: Context, folderId: String, newName: String): Boolean {
        val (key, old) = sectionOf(folderId) ?: return false
        return edit(context) { root ->
            val arr = root.optJSONArray(key) ?: return@edit
            for (i in 0 until arr.length()) {
                val o = arr.opt(i) as? JSONObject ?: continue
                if (o.optString("folder") == old) o.put("folder", newName)
            }
        }
    }

    /** An app was renamed: its label changes everywhere it appears in the layout. */
    fun renameApp(context: Context, oldLabel: String, newLabel: String): Boolean = edit(context) { root ->
        fun fix(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                when (val v = arr.opt(i)) {
                    is String -> if (v == oldLabel) arr.put(i, newLabel)
                    is JSONObject -> fix(v.optJSONArray("apps"))
                }
            }
        }
        listOf("home", "dock", "drawer").forEach { fix(root.optJSONArray(it)) }
    }

    /** Is this app on the home screen (directly, in the dock, or inside a home folder)? */
    fun isOnHome(context: Context, label: String): Boolean {
        val layout = load(context) ?: return false
        return (layout.home + layout.dock).any { e ->
            when (e) {
                is Entry.App -> e.label == label
                is Entry.Dir -> label in e.labels
            }
        }
    }

    /** One UI "Remove from Home": off the home screen and dock (folders too); still installed. */
    fun removeFromHome(context: Context, label: String): Boolean = edit(context) { root ->
        for (key in listOf("home", "dock")) {
            val arr = root.optJSONArray(key) ?: continue
            val kept = JSONArray()
            for (i in 0 until arr.length()) {
                when (val v = arr.opt(i)) {
                    is String -> if (v != label) kept.put(v)
                    is JSONObject -> {
                        val apps = v.optJSONArray("apps") ?: JSONArray()
                        val left = JSONArray()
                        for (j in 0 until apps.length()) apps.optString(j).let { if (it != label) left.put(it) }
                        if (left.length() > 0) kept.put(v.put("apps", left))  // empty folder goes
                    }
                    else -> kept.put(v)
                }
            }
            root.put(key, kept)
        }
    }

    /** One UI "Add to Home": appended at the end of the home screen (before the dock). */
    fun addToHome(context: Context, label: String): Boolean = edit(context) { root ->
        val arr = root.optJSONArray("home") ?: JSONArray().also { root.put("home", it) }
        arr.put(label)
    }

    /**
     * One UI drag on the home screen. Entries are "app:<label>" or "dir:<folder id>"; the home
     * screen and the dock are one list as drawn (dock last), and keep their sizes.
     * [into] = dropped onto a folder: the app goes inside it. Otherwise [from] is placed
     * before [to] (or after it when [after]).
     */
    fun moveOnHome(context: Context, from: String, to: String, after: Boolean, into: Boolean): Boolean =
        edit(context) { root ->
            val home = root.optJSONArray("home") ?: JSONArray()
            val dock = root.optJSONArray("dock") ?: JSONArray()
            val merged = ArrayList<Any>()
            for (i in 0 until home.length()) merged += home.get(i)
            for (i in 0 until dock.length()) merged += dock.get(i)
            // Folder ids carry their section ("code:home:x"); match on the folder name.
            fun matches(v: Any, id: String) = when {
                id.startsWith("app:") -> v is String && "app:$v" == id
                id.startsWith("dir:") -> v is JSONObject &&
                    v.optString("folder") == id.substringAfterLast(":")
                else -> false
            }
            val fi = merged.indexOfFirst { matches(it, from) }
            val ti = merged.indexOfFirst { matches(it, to) }
            if (fi < 0 || ti < 0 || fi == ti) return@edit
            val item = merged.removeAt(fi)
            if (into && item is String) {
                val target = merged.firstOrNull { matches(it, to) } as? JSONObject ?: run {
                    merged.add(fi, item); return@edit
                }
                (target.optJSONArray("apps") ?: JSONArray().also { target.put("apps", it) }).put(item)
            } else {
                var at = merged.indexOfFirst { matches(it, to) }
                if (after) at += 1
                merged.add(at.coerceIn(0, merged.size), item)
            }
            val dockSize = dock.length()
            val split = (merged.size - dockSize).coerceAtLeast(0)
            root.put("home", JSONArray(merged.subList(0, split)))
            root.put("dock", JSONArray(merged.subList(split, merged.size)))
        }

    private fun edit(context: Context, change: (JSONObject) -> Unit): Boolean {
        val f = file(context) ?: return false
        if (!f.exists()) return false
        return runCatching {
            val root = JSONObject(f.readText())
            change(root)
            f.writeText(root.toString(2))
            cached = null
            true
        }.getOrDefault(false)
    }

    private fun load(context: Context): Layout? {
        val f = file(context) ?: return null
        if (!f.exists()) { cached = null; return null }
        cached?.let { if (it.mtime == f.lastModified() && it.path == f.path) return it }
        return runCatching {
            val root = JSONObject(f.readText())
            Layout(
                home = parse(root.optJSONArray("home")),
                dock = parse(root.optJSONArray("dock")),
                drawer = parse(root.optJSONArray("drawer")),
                widgets = root.optJSONArray("widgets") ?: JSONArray(),
                mtime = f.lastModified(),
                path = f.path,
            )
        }.getOrNull().also { cached = it }
    }

    private fun parse(arr: JSONArray?): List<Entry> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            when (val v = arr.get(i)) {
                is String -> Entry.App(v)
                is JSONObject -> {
                    val apps = v.optJSONArray("apps") ?: JSONArray()
                    Entry.Dir(v.optString("folder"), (0 until apps.length()).map { apps.getString(it) })
                }
                else -> null
            }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("slate_code", Context.MODE_PRIVATE)
}
