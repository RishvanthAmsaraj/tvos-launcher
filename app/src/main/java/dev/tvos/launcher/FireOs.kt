package dev.tvos.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * Fire OS specifics, checked on a Fire TV Stick running Fire OS 7.7.1.7.
 *
 * The Settings loop: the generic android.settings.SETTINGS action goes through a placeholder activity to Amazon's
 * Home screen, and Home on Fire then sends Amazon Home straight back to the launcher, so Settings never shows.
 * Amazon's full Settings grid is its own activity in the launcher package (not the Home activity), so starting it by
 * name opens Settings directly, Home on Fire leaves it alone, and Back returns here.
 *
 * The category screens in com.amazon.tv.settings.v2 are not an alternative: half of them (Display & Sounds,
 * Accessibility, Preferences, My Account) need an Amazon signature permission no third-party app can hold.
 */
object FireOs {
    private var cached: Boolean? = null

    fun isFireTv(c: Context): Boolean = cached ?: (
        c.packageManager.hasSystemFeature("amazon.hardware.fire_tv") || Build.MANUFACTURER.equals("Amazon", ignoreCase = true)
        ).also { cached = it }

    private val SETTINGS_GRID = ComponentName("com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.MainSettingsActivity")
    private const val ACTION_QUICK_MENU = "com.amazon.device.settings.action.SHOW_HUD"

    /** Fire TV: Amazon's Settings grid, in a fresh task so it never reopens on a stale sub-screen. Elsewhere: system Settings. */
    fun settings(c: Context): Intent {
        if (isFireTv(c)) {
            val grid = Intent().setComponent(SETTINGS_GRID)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (grid.resolveActivity(c.packageManager) != null) return grid
        }
        return Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Amazon's quick menu (Profiles, Apps, Sleep, Mirroring, Settings), what holding Home shows. Null off Fire TV. */
    fun quickMenu(c: Context): Intent? =
        Intent(ACTION_QUICK_MENU).takeIf { isFireTv(c) && it.resolveActivity(c.packageManager) != null }
}
