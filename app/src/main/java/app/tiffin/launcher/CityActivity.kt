package app.tiffin.launcher

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.json.JSONObject
import java.net.URLEncoder

/** A one-line text box in the style of the cards. */
fun PageActivity.field(col: LinearLayout, hint: String, value: String, type: Int, changed: (String) -> Unit): EditText {
    val e = EditText(this).apply {
        this.hint = hint
        setText(value)
        setSelection(text.length)
        setSingleLine(true)
        inputType = type
        imeOptions = EditorInfo.IME_ACTION_DONE
        textSize = 17f
        setTextColor(look.text)
        setHintTextColor(look.muted)
        background = rect(0x1FFFFFFF, dp(20f))
        setPadding(dpi(18), 0, dpi(18), 0)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) = changed(s.toString())
        })
    }
    col.addView(e, LinearLayout.LayoutParams(-1, dpi(56)).apply { bottomMargin = dpi(10) })
    return e
}

/** Finds a city by name with Open-Meteo's own search. Only the letters typed here are sent. */
fun PageActivity.cityBox(col: LinearLayout, picked: () -> Unit) {
    val main = Handler(Looper.getMainLooper())
    val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    var turn = 0
    fun show(q: String, list: List<Place>?) {
        results.removeAllViews()
        when {
            list == null -> note(results, "Couldn't search. Check your connection and try again.")
            list.isEmpty() -> note(results, "No place called “$q”.")
            else -> card(results, null) {
                for (p in list) link(p.name!!.substringBefore(','), p.name.substringAfter(", ", "")) {
                    hideKeyboard()
                    store.city = p
                    picked()
                }
            }
        }
    }
    val input = field(col, "City or town", "", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS) { s ->
        val q = s.trim()
        val mine = ++turn
        main.removeCallbacksAndMessages(null)
        if (q.length < 2) { results.removeAllViews(); return@field }
        main.postDelayed({
            Thread {
                val list = try { findCity(q) } catch (_: Exception) { null }
                main.post { if (mine == turn && !isDestroyed) show(q, list) }
            }.start()
        }, 450)
    }
    input.contentDescription = "City for weather"
    col.addView(results)
}

private fun findCity(q: String): List<Place> {
    val o = JSONObject(Net.get("https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(q, "UTF-8")}&count=6&language=en&format=json"))
    val a = o.optJSONArray("results") ?: return emptyList()
    return (0 until a.length()).map { a.getJSONObject(it) }.map { r ->
        val name = listOf(r.getString("name"), r.optString("admin1"), r.optString("country")).filter { it.isNotEmpty() }.distinct().joinToString(", ").replace('|', ' ')
        Place(r.getDouble("latitude"), r.getDouble("longitude"), name)
    }.distinctBy { it.name }
}

fun PageActivity.hideKeyboard() {
    getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(window.decorView.windowToken, 0)
}

class CityActivity : PageActivity() {
    override fun title() = "City for weather"
    override fun fill(col: LinearLayout) {
        card(col, null) {
            link("Use my location", if (locationWorks(this@CityActivity)) "On" else if (Ask.LOCATION.on(this@CityActivity)) "Location is switched off on this phone" else "Off") {
                if (Ask.LOCATION.on(this@CityActivity) && !locationWorks(this@CityActivity)) Ask.open(this@CityActivity, Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                else startActivity(ExplainActivity.of(this@CityActivity, Ask.LOCATION))
            }
            store.city?.let { c -> link("${c.name?.substringBefore(',')}", "Remove", false) { store.city = null; build() } }
        }
        note(col, if (locationWorks(this)) "The weather follows your approximate location. A city is only used when location is off or can't be found." else "Weather and air quality are for this city.")
        cityBox(col) { build() }
    }
}
