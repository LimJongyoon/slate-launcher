package com.slate.launcher.code

/** Implemented by the activity hosting the terminal window; the app list asks it to switch. */
interface CodeHost {
    /** Show every app (One UI apps screen); with [keyboard], focus the `grep` line too. */
    fun enterAppsMode(keyboard: Boolean)

    /** Back to the home grid. Returns false if apps mode was not on (nothing to do). */
    fun exitAppsMode(): Boolean

    /** Swipe down on home, as on One UI. */
    fun openNotifications()

    /** The set of apps with notifications changed (for the desk keys' red dots). */
    fun onNotificationsChanged() {}

    /** False while a window that hides the dock (0:widgets) is showing. */
    fun dockAllowed(): Boolean = true
}
