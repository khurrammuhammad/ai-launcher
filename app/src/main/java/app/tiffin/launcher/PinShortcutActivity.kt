package app.tiffin.launcher

import android.app.Activity
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Bundle
import android.widget.Toast

/** Receives "add to home screen" requests for shortcuts, e.g. from Chrome's "Add to Home screen". */
class PinShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val la = getSystemService(LAUNCHER_APPS_SERVICE) as LauncherApps
            val req = la.getPinItemRequest(intent)
            if (req != null && req.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT) {
                val si = req.shortcutInfo!!
                val store = Store.get(this)
                val um = getSystemService(USER_SERVICE) as android.os.UserManager
                val serial = um.getSerialNumberForUser(si.userHandle)
                val dup = store.items.any { it.type == "shortcut" && it.pkg == si.`package` && it.sid == si.id && it.user == serial }
                if (dup) {
                    req.accept()
                    Toast.makeText(this, "Already on your home screen", Toast.LENGTH_SHORT).show()
                } else {
                    val item = Item(store.nextId(), "shortcut", "home", 0, 0).apply {
                        pkg = si.`package`; sid = si.id; user = serial
                        label = (si.shortLabel ?: si.longLabel)?.toString()
                    }
                    if (store.addShortcutItem(item)) {
                        req.accept()
                        Toast.makeText(this, "Added ${item.label ?: "shortcut"} to the home screen", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Home screen is full", Toast.LENGTH_SHORT).show()
                    }
                }
                if (!HomeActivity.toFront(this)) startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Set AI Launcher as your home app to add shortcuts", Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
