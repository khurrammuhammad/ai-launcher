package app.tiffin.launcher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings

/** One tap from "the phone changed your home app" to Android's question, and on to our home screen. It has nothing to show itself. */
class BackActivity : Activity() {
    private var asked = 0L

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        asked = b?.getLong("asked") ?: 0L
        if (QuickAction.isHome(this)) return done()
        if (b == null) {
            asked = SystemClock.elapsedRealtime()
            @Suppress("DEPRECATION") try { startActivityForResult(QuickAction.homeRequest(this), 1) } catch (_: Exception) { settings() }
        }
    }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putLong("asked", asked) }

    @Deprecated("Deprecated in Java") override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (QuickAction.isHome(this)) done()
        // After "Don't ask again" Android answers by itself, without showing anything.
        else if (SystemClock.elapsedRealtime() - asked < 700) settings()
        else finish()
    }

    private fun settings() { Ask.open(this, Intent(Settings.ACTION_HOME_SETTINGS)); finish() }

    private fun done() {
        Hold.check(this)
        try { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        finish()
    }
}
