package us.snakepit.agynt.microapp

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import us.snakepit.agynt.MainActivity
import us.snakepit.agynt.R

/**
 * Creates Android launcher pinned shortcuts for saved micro-apps via
 * [ShortcutManagerCompat], launching [MainActivity] directly into the
 * full-screen micro-app runner.
 */
object MicroAppShortcutHelper {
    const val ACTION_LAUNCH_MICROAPP = "us.snakepit.agynt.action.LAUNCH_MICROAPP"

    fun shortcutIdFor(appId: String): String = "microapp_${MicroAppStore.requireValidAppId(appId)}"

    fun buildLaunchIntent(context: Context, appId: String): Intent {
        val safeId = MicroAppStore.requireValidAppId(appId)
        return Intent(context, MainActivity::class.java).apply {
            action = ACTION_LAUNCH_MICROAPP
            putExtra(MainActivity.EXTRA_LAUNCH_MICROAPP_ID, safeId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    fun buildShortcutInfo(context: Context, app: MicroAppRecord): ShortcutInfoCompat {
        val label = app.title.ifBlank { "Micro-App" }.take(25)
        val longLabel = app.title.ifBlank { "Micro-App" }.take(50)
        return ShortcutInfoCompat.Builder(context, shortcutIdFor(app.id))
            .setShortLabel(label)
            .setLongLabel(longLabel)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(buildLaunchIntent(context, app.id))
            .build()
    }

    fun isPinningSupported(context: Context): Boolean =
        runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }.getOrDefault(false)

    fun requestPinShortcut(context: Context, app: MicroAppRecord): Boolean {
        if (!isPinningSupported(context)) return false
        return runCatching {
            val info = buildShortcutInfo(context, app)
            ShortcutManagerCompat.requestPinShortcut(context, info, null)
        }.getOrDefault(false)
    }
}
