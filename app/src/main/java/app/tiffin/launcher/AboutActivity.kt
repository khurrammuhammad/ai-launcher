package app.tiffin.launcher

import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.LinearLayout

class AboutActivity : PageActivity() {
    override fun title() = "About"

    override fun fill(col: LinearLayout) {
        col.addView(text(this, "AI Launcher", 34f, look.text).apply { typeface = Fonts.dot(this@AboutActivity); gravity = Gravity.CENTER; setPadding(0, dpi(18), 0, 0) }, LinearLayout.LayoutParams(-1, -2))
        col.addView(text(this, "Version ${versionOf(this)}", 15f, look.sub).apply { gravity = Gravity.CENTER; setPadding(0, dpi(4), 0, dpi(14)) }, LinearLayout.LayoutParams(-1, -2))
        card(col, "Data") {
            link("Rates by Exchange Rate API", "exchangerate-api.com") { web("https://www.exchangerate-api.com") }
            link("News", "The public feeds of BBC, The Guardian, ABC News, SBS News, The Times of India, The Hindu, The Verge, 9to5Google, Ars Technica, NASA and Variety, and Google News") { web("https://news.google.com/") }
            link("AI papers and news", "Hugging Face daily papers, and Hacker News search by Algolia") { web("https://huggingface.co/papers") }
            link("Weather and air quality data by Open-Meteo", "open-meteo.com, under CC BY 4.0") { web("https://open-meteo.com/") }
        }
        card(col, "Privacy") {
            row("No account, no ads, no tracking", "AI Launcher only goes online for the weather, air quality, city search, exchange rates, news, what you ask AI Watch to look at, the AI news list, model prices, new versions of itself, and the AI services you connect. Everything else stays on this phone.")
        }
        card(col, "Open source") {
            link("AI Launcher source code", "MIT licence, on GitHub") { web("https://github.com/khurrammuhammad/ai-launcher") }
            link("Built on Tiffin by Ha-roun", "MIT licence, on GitHub") { web("https://github.com/Ha-roun/tiffin-launcher") }
            link("Material icons, Material Components, AndroidX, Kotlin, the Anthropic Java SDK, OkHttp and Jackson", "Apache License 2.0") { web("https://www.apache.org/licenses/LICENSE-2.0") }
            link("DotGothic16 font", "SIL Open Font License 1.1, in full below") { web("https://github.com/fontworks-fonts/DotGothic16") }
        }
        val ofl = resources.openRawResource(R.raw.ofl).bufferedReader().use { it.readText() }
        card(col, "DotGothic16 font licence") {
            // The file is wrapped at 80 letters. Joining the lines lets it fit any screen.
            box.addView(text(this@AboutActivity, ofl.trim().replace(Regex("(?<!\\n)\\n(?!\\n)"), " "), 12.5f, look.sub).apply {
                setPadding(dpi(18), dpi(12), dpi(18), dpi(12))
                setTextIsSelectable(true)
            })
        }
    }

    private fun web(url: String) = Ask.open(this, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
