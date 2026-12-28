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
    }

    override fun onCreate() {
        super.onCreate()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val store = Store.get(c)
                if (Rank.morningReset(store)) Handler(Looper.getMainLooper()).post { onReset?.invoke() }
            }
        }
        Sync.start(this)
        registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_NOT_EXPORTED)
    }
}
