package app.tiffin.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore

/** The first start: an empty home screen, and the phone's own default apps in the dock. */
object Seed {
    fun run(store: Store, deleteWidgetId: (Int) -> Unit) {
        if (AppRepo.apps.isEmpty()) return
        for (it in store.all()) if (it.type == "widget") deleteWidgetId(it.widgetId)
        store.items.clear()
        var slot = 0
        for (e in defaults(store.ctx)) store.items.add(Item(store.nextId(), "app", "dock", slot++, 0).apply { pkg = e.pkg; cls = e.cls; user = e.serial })
        val now = System.currentTimeMillis()
        store.clearLaunchCounts()
        store.resetTs = now; store.rankTs = now; store.resetDay = Rank.dayKey(now)
        store.layoutGen = 2
        store.migrated = 1
        store.save()
    }

    /** Nothing to carry over: every install of this build starts from [run]. */
    fun migrate(@Suppress("UNUSED_PARAMETER") store: Store) {}

    private fun defaults(ctx: Context): List<AppEntry> {
        fun main(category: String) = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, category)
        return listOf(
            Intent(Intent.ACTION_DIAL),
            main(Intent.CATEGORY_APP_CONTACTS),
            main(Intent.CATEGORY_APP_MESSAGING),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE),
        ).mapNotNull { find(ctx, it) }.distinctBy { it.key }
    }

    private fun find(ctx: Context, i: Intent): AppEntry? {
        val pm = ctx.packageManager
        val me = AppRepo.serialOfMe(ctx)
        val pkgs = listOfNotNull(pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName) +
            pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName }
        for (p in pkgs) AppRepo.apps.firstOrNull { it.pkg == p && it.serial == me }?.let { return it }
        return null
    }
}
