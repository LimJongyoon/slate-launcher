package com.slate.launcher.code

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/**
 * Switching between Slate Code and One UI Home.
 *
 * Android only lets an app ask to become the home app itself; no app can hand the role to
 * another one. So "use Slate Code" is a one-tap system prompt, and "back to One UI" opens the
 * system's default-home picker where One UI Home is one tap away.
 */
object HomeSwitch {

    fun openHomePicker(context: Context) {
        Toast.makeText(context, "'One UI 홈'을 선택하세요", Toast.LENGTH_LONG).show()
        val intents = listOf(
            Intent(Settings.ACTION_HOME_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in intents) {
            try {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
    }

    fun goHome(context: Context) {
        context.startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** Launcher entry "Slate Code 켜기": asks Android to make Slate Code the home app. */
class SwitchToSlateActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                @Suppress("DEPRECATION")
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ)
                return
            }
        }
        HomeSwitch.goHome(this)
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val held = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
        if (held) {
            HomeSwitch.goHome(this)
        } else {
            // The prompt was refused or suppressed (Android stops showing it after repeated
            // refusals): fall back to the system picker.
            Toast.makeText(this, "'Slate Code'를 선택하세요", Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        finish()
    }

    private companion object { const val REQ = 7201 }
}

/** Launcher entry "One UI로 돌아가기": opens the default-home picker. */
class SwitchToOneUiActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HomeSwitch.openHomePicker(this)
        finish()
    }
}
