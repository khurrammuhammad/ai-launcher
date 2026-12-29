package app.tiffin.launcher

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent

/**
 * A service's own chat page in a sheet over the launcher. It is the user's browser, where they are already signed in, so it works with whatever plan they pay for.
 * AI Launcher only opens the page: it can't see what is on it, and never has the user's password.
 */
object Sites {
    /** The page, and the same page with a question already typed for those that take one. */
    private val all = linkedMapOf(
        Service.CLAUDE to ("https://claude.ai/new" to "https://claude.ai/new?q="),
        Service.OPENAI to ("https://chatgpt.com/" to "https://chatgpt.com/?q="),
        Service.COPILOT to ("https://copilot.microsoft.com/" to "https://copilot.microsoft.com/?q="),
        Service.GROK to ("https://grok.com/" to "https://grok.com/?q="),
        Service.GEMINI to ("https://gemini.google.com/app" to ""),
        Service.PERPLEXITY to ("https://www.perplexity.ai/" to "https://www.perplexity.ai/search?q="),
    )
    val list get() = all.keys.toList()
    /** The ones among the models: their makers don't let other apps use a subscription, so the question goes to their page. */
    val picks = listOf(Service.CLAUDE, Service.GROK)

    /** Long questions don't fit in an address. */
    fun fits(s: Service, q: String) = all[s]?.second?.isNotEmpty() == true && Uri.encode(q).length < 6000
    fun address(s: Service, q: String) = all.getValue(s).let { (page, asks) -> if (q.isEmpty() || !fits(s, q)) page else asks + Uri.encode(q) }

    fun open(act: Activity, s: Service, question: String = "") {
        val q = question.trim()
        if (q.isNotEmpty() && !fits(s, q)) {
            act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Question", q))
            tell(act, "Question copied. Paste it in ${s.app}")
        }
        show(act, address(s, q), true)
    }

    /** Opens [url] in the user's own browser, on top of this screen. A [sheet] leaves a strip of the screen in view and can be pulled up. */
    fun show(act: Activity, url: String, sheet: Boolean) {
        val b = CustomTabsIntent.Builder().setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK).setShowTitle(true).setShareState(CustomTabsIntent.SHARE_STATE_OFF)
            .setDefaultColorSchemeParams(CustomTabColorSchemeParams.Builder().setToolbarColor(0xFF14171D.toInt()).setNavigationBarColor(0xFF14171D.toInt()).build())
        val m = act.windowManager.currentWindowMetrics.bounds
        if (sheet) b.setInitialActivityHeightPx((m.height() * 0.88f).toInt()).setToolbarCornerRadiusDp(16)
        val i = b.build().intent.setData(Uri.parse(url))
        // Named, so that the address doesn't open in the service's app, which has its own sign-in.
        browser(act)?.let { i.setPackage(it) }
        try { @Suppress("DEPRECATION") act.startActivityForResult(i, REQ) }
        catch (_: Exception) { try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { tell(act, "No browser to open this with") } }
    }

    /** The browser the user has chosen, or null when they haven't. */
    private fun browser(ctx: Context): String? = ctx.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), 0)?.activityInfo?.packageName?.takeIf { it != "android" }

    private fun tell(act: Activity, s: String) = android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_LONG).show()
    private const val REQ = 41
}
