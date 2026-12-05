package dev.tvos.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo

data class AppItem(val label: String, val pkg: String, val launch: Intent, val system: Boolean)

/**
 * [dock]: the carousel, in the saved order (the primary apps first until you rearrange; apps installed later join
 * at the end). [system]: everything else that can be launched (system apps, store stubs, tools), reachable from
 * TV OS settings > System apps.
 */
class AppLists(val dock: List<AppItem>, val system: List<AppItem>)

object AppRepository {
    private const val ORDER_KEY = "order"
    private const val HIDDEN_KEY = "hidden"

    /**
     * The stock home screens and Google TV's setup wizard: on Fire TV opening Amazon Home only bounces through Home on
     * Fire back here; on Google TV they are switched off once TV OS is the home screen.
     */
    private val NEVER = setOf("com.amazon.tv.launcher", "com.google.android.apps.tv.launcherx", "com.google.android.tungsten.setupwraith")

    fun load(ctx: Context): AppLists {
        val pm = ctx.packageManager
        val res = ctx.resources
        val hidden = res.getStringArray(R.array.hidden_packages).toSet() + NEVER + ctx.packageName
        val primary = res.getStringArray(R.array.primary_packages).toList()
        val media = res.getStringArray(R.array.media_packages).toSet()
        val utilities = res.getStringArray(R.array.utility_packages).toSet()
        val removed = hidden(ctx)

        fun query(category: String): List<ResolveInfo> =
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)

        // Leanback activities first so TV-ready entry points win over phone launchers.
        val entries = (query(Intent.CATEGORY_LEANBACK_LAUNCHER) + query(Intent.CATEGORY_LAUNCHER))
            .filter { it.activityInfo.packageName !in hidden }
            .distinctBy { it.activityInfo.packageName }
            .map {
                val ai = it.activityInfo
                val app = ai.applicationInfo
                val item = AppItem(
                    label = it.loadLabel(pm).toString(),
                    pkg = ai.packageName,
                    launch = Intent(Intent.ACTION_MAIN)
                        .setClassName(ai.packageName, ai.name)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                    system = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                )
                item to (ai.packageName !in removed && (ai.packageName in primary || inDock(app, media, utilities)))
            }
            .sortedBy { it.first.label.lowercase() }

        val dock = ordered(ctx, entries.filter { it.second }.map { it.first }, primary)
        val system = entries.filter { !it.second }.map { it.first }
        return AppLists(dock, system)
    }

    /**
     * The carousel shows what you installed, plus the streaming apps the box came with ([media]), never the tools
     * ([utilities]). A preinstalled non-Amazon app that has since been updated (a store stub replaced by the real
     * app) counts as installed; a stub that never was stays out, as do the system's own services.
     */
    private fun inDock(ai: ApplicationInfo, media: Set<String>, utilities: Set<String>): Boolean {
        val pkg = ai.packageName
        if (pkg in utilities) return false
        if (pkg in media) return true
        if (ai.flags and ApplicationInfo.FLAG_SYSTEM == 0) return true
        val updated = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
        return updated && !pkg.startsWith("com.amazon.") && !pkg.startsWith("com.android.")
    }

    /** Saved order first; apps installed since then join at the end. Before any rearranging, primary apps lead. */
    private fun ordered(ctx: Context, apps: List<AppItem>, primary: List<String>): List<AppItem> {
        val saved = prefs(ctx).getString(ORDER_KEY, null)?.split(",")?.filter { it.isNotEmpty() }
        val base = saved ?: primary
        val byPkg = apps.associateBy { it.pkg }
        return base.mapNotNull { byPkg[it] } + apps.filter { it.pkg !in base }
    }

    /**
     * Swap [pkg] with its neighbour one step left (-1) or right (+1) and save the order. In an endless circle
     * ([wrap]) the ends wrap; in a plain row an app at an end stays put. Returns the two places swapped (indexes in
     * [current]), or null if nothing moved.
     */
    fun move(ctx: Context, pkg: String, delta: Int, current: List<AppItem>, wrap: Boolean = true): Pair<Int, Int>? {
        val order = current.map { it.pkg }.toMutableList()
        val i = order.indexOf(pkg)
        if (i < 0 || order.size < 2) return null
        val raw = i + delta
        if (!wrap && (raw < 0 || raw >= order.size)) return null
        val j = (raw % order.size + order.size) % order.size
        order[i] = order[j].also { order[j] = order[i] }
        prefs(ctx).edit().putString(ORDER_KEY, order.joinToString(",")).apply()
        return i to j
    }

    /** Apps taken off the dock (built-in ones can't be uninstalled): still in TV OS settings > System apps. */
    fun hidden(ctx: Context): Set<String> =
        prefs(ctx).getString(HIDDEN_KEY, null)?.split(",")?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    fun hide(ctx: Context, pkg: String) {
        prefs(ctx).edit().putString(HIDDEN_KEY, (hidden(ctx) + pkg).joinToString(",")).apply()
    }

    fun unhideAll(ctx: Context) {
        prefs(ctx).edit().remove(HIDDEN_KEY).apply()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
}
