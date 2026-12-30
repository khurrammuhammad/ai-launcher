package app.tiffin.launcher

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper

/** Listens for unlocks so the layout can reset the first time the phone is unlocked after 4 AM. */
class App : Application() {
    companion object {
        /** Set by the home screen so it can animate to the fresh layout. */
        @Volatile var onReset: (() -> Unit)? = null

        /** True from a restart until the phone is unlocked for the first time. Nothing that was saved can be read before that. */
        fun locked(c: Context) = !c.getSystemService(android.os.UserManager::class.java).isUserUnlocked

        fun whenUnlocked(c: Context, then: () -> Unit) {
            val app = c.applicationContext
            var done = false
            val r = object : BroadcastReceiver() {
                override fun onReceive(x: Context, i: Intent?) {
                    if (done) return
                    done = true
                    app.unregisterReceiver(this)
                    then()
                }
            }
            app.registerReceiver(r, IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED)
            // It may have been unlocked just before anyone was listening.
            if (!locked(c)) Handler(Looper.getMainLooper()).post { r.onReceive(app, null) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Slips.watch(this)
        if (locked(this)) whenUnlocked(this) { begin() } else begin()
    }

    private fun begin() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                Hold.check(c)
                val store = Store.get(c)
                if (Rank.morningReset(store)) Handler(Looper.getMainLooper()).post { onReset?.invoke() }
            }
        }
        Hold.start(this)
        Sync.start(this)
        Updates.start(this)
        Watches.start(this)
        registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_NOT_EXPORTED)
    }
}
