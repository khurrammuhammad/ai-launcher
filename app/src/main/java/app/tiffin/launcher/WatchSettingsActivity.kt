package app.tiffin.launcher

import android.content.Intent
import android.os.PowerManager
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** How AI Watch works for all watches at once. */
class WatchSettingsActivity : PageActivity() {
    override fun title() = "AI Watch"
    private var deep = false
    private fun plan() { val app = applicationContext; Thread { try { WatchRun.plan(app); WatchTell.flush(app) } catch (_: Exception) {} }.start() }

    override fun fill(col: LinearLayout) {
        val all = Watches.all(store); val now = System.currentTimeMillis()
        card(col, null) {
            toggle("AI Watch", "Looks at what you asked for, in the background", store.watchOn) { store.watchOn = it; plan(); build() }
            link("Your watches", if (all.isEmpty()) "None yet" else "${all.count { it.live }} running") { startActivity(WatchActivity.of(this@WatchSettingsActivity)) }
        }
        card(col, "Telling you") {
            link("Notifications", if (Hold.mayTell(this@WatchSettingsActivity)) "On" else "Off") { Ask.open(this@WatchSettingsActivity, Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)) }
            link("Morning summary", clock(store.watchMorning), false) { time(store.watchMorning) { store.watchMorning = it; plan(); build() } }
            link("Evening summary", clock(store.watchEvening), false) { time(store.watchEvening) { store.watchEvening = it; plan(); build() } }
            toggle("Quiet at night", "What comes in at night waits until the morning", store.watchQuiet) { store.watchQuiet = it; plan(); build() }
            if (store.watchQuiet) { link("From", clock(store.watchQuietFrom), false) { time(store.watchQuietFrom) { store.watchQuietFrom = it; plan(); build() } }; link("Until", clock(store.watchQuietTo), false) { time(store.watchQuietTo) { store.watchQuietTo = it; plan(); build() } } }
        }
        card(col, "Battery and data") {
            toggle("Use mobile data", null, store.watchMobile) { store.watchMobile = it; plan(); build() }
            if (store.watchMobile) toggle("Shops and web pages on mobile data", "They are the big ones, often a few MB each time", store.watchHeavy) { store.watchHeavy = it; plan() }
            toggle("Wait when the battery is low", null, store.watchSaver) { store.watchSaver = it; plan() }
        }
        card(col, "History") {
            choice("Keep it for", listOf("30 days", "90 days", "A year"), listOf(30, 90, 365).indexOf(store.watchKeep)) { store.watchKeep = listOf(30, 90, 365)[it] }
            link("Clear all history", "", true) { MaterialAlertDialogBuilder(this@WatchSettingsActivity).setTitle("Clear all history?").setMessage("Every value and change that was kept on this phone goes. Your watches go on.").setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ -> val app = applicationContext; Thread { try { Watches.forget(app) } catch (_: Exception) {} }.start(); Toast.makeText(this@WatchSettingsActivity, "History cleared", Toast.LENGTH_SHORT).show() }.show() }
        }
        card(col, null) { toggle("Suggest things to watch", "Such as a rate, right after you converted it", store.watchHints) { store.watchHints = it } }
        card(col, null) {
            link("How it's doing", if (deep) "Hide" else "Show", false) { deep = !deep; build() }
            if (deep) {
                row("Last round", if (WatchRun.lastRun(this@WatchSettingsActivity) == 0L) "None yet" else WatchWords.ago(WatchRun.lastRun(this@WatchSettingsActivity), now) + ", " + WatchRun.lastWord(this@WatchSettingsActivity))
                row("Next round", WatchRun.nextRun(this@WatchSettingsActivity).let { if (it == 0L) "None planned" else WatchWords.ahead(it, now) + ". Android picks the moment" })
                for (w in all) Watches.live(w.id)?.state?.takeIf { it.trouble.isNotEmpty() && w.live }?.let { row(w.name, it.trouble) }
                val pm = getSystemService(PowerManager::class.java)
                row("Battery", if (getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted) "This phone doesn't let AI Launcher work in the background. Allow it in the app's battery settings" else if (pm.isPowerSaveMode) "Battery saver is on, so looks can be late" else "Nothing holds it back")
            }
        }
        note(col, "Your watches are part of your backup. What they saw stays on this phone. Sites only get the address or topic you watch, never who you are. AI is used only when you ask for it.")
    }
}
