package app.tiffin.launcher

import android.content.Intent
import android.text.format.DateUtils
import android.widget.LinearLayout
import android.widget.Toast
import java.util.concurrent.Executors

/** What went wrong lately, in full, with one button that shares it. */
class SlipsActivity : PageActivity() {
    override fun title() = "Problems"
    private val worker = Executors.newSingleThreadExecutor()
    private var all: List<Slips.Slip>? = null

    override fun onResume() { super.onResume(); read() }
    override fun onDestroy() { super.onDestroy(); worker.shutdown() }

    private fun read() = worker.execute {
        val l = Slips.all(applicationContext)
        runOnUiThread { if (!isDestroyed) { all = l; build() } }
    }

    override fun fill(col: LinearLayout) {
        if (!QuickAction.isHome(this)) card(col, null) { link("Make AI Launcher your home app", "The Home button opens another one now") { startActivity(Intent(this@SlipsActivity, BackActivity::class.java)) } }
        card(col, null) {
            toggle("Tell me when the home app changes", "Some phones go back to their own home screen by themselves. The notification brings AI Launcher back with one tap.", Hold.tells(this@SlipsActivity)) {
                if (it && !Hold.mayTell(this@SlipsActivity)) Hold.askToTell(this@SlipsActivity) else Hold.tells(this@SlipsActivity, it)
            }
        }
        val l = all ?: return
        if (l.isEmpty()) { note(col, "Nothing has gone wrong lately."); return }
        val text = Slips.report(this, l)
        card(col, "Lately") {
            for (s in l.take(20)) row(s.what, DateUtils.formatDateTime(this@SlipsActivity, s.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH))
        }
        card(col, null) {
            link("Share the report", "", false) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "AI Launcher report").putExtra(Intent.EXTRA_TEXT, text.take(60_000)), null))
            }
            link("Clear", "", false) { Slips.clear(this@SlipsActivity); read() }
        }
        note(col, "It stays on this phone unless you share it. This is all of it: the version, the phone's model, the times, and the places in AI Launcher's code. No names, messages, chats or keys.")
        card(col, "The report") {
            box.addView(text(this@SlipsActivity, text.take(20_000), 12f, look.sub).apply { setPadding(dpi(18), dpi(12), dpi(18), dpi(12)); setTextIsSelectable(true) })
        }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (code != Hold.TELL || r.isEmpty()) return
        if (Hold.mayTell(this)) Hold.tells(this, true) else Toast.makeText(this, "Notifications are off for AI Launcher", Toast.LENGTH_SHORT).show()
        build()
    }
}
