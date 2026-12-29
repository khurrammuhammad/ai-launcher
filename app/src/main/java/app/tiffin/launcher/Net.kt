package app.tiffin.launcher

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One warning line on the home screen: what it says and the colour of its dot. */
class Notice(val text: String, val dot: Int)

class Weather(
    val temp: Double, val feels: Double, val code: Int, val day: Boolean, val place: String, val ts: Long,
    /** US air quality index, or -1 when it is not known. */
    val aqi: Int = -1,
    /** Wind gusts in km/h. */
    val gusts: Double = 0.0,
    /** Start of the hour the air quality reading is for, or 0. */
    val aqiTime: Long = 0L,
    /** The hours ahead: start, temperature, weather code, chance of rain and 1 for daylight, with commas between them and a semicolon after each hour. */
    val hours: String = ""
) {
    class Hour(val at: Long, val temp: Double, val rain: Int, val emoji: String)

    fun ahead(now: Long): List<Hour> = hours.split(';').mapNotNull { h ->
        val v = h.split(','); val at = v[0].toLongOrNull()
        if (v.size < 5 || at == null || at < now - HOUR / 2) null
        else Hour(at, v[1].toDoubleOrNull() ?: return@mapNotNull null, v[3].toIntOrNull() ?: 0, Weather(0.0, 0.0, v[2].toIntOrNull() ?: 0, v[4] == "1", "", 0L).emoji())
    }

    fun toJson() = JSONObject().apply {
        put("t", temp); put("f", feels); put("c", code); put("d", day); put("p", place); put("ts", ts); put("aqi", aqi); put("g", gusts); put("at", aqiTime); put("h", hours)
    }.toString()

    fun condition(): String = when (code) {
        0 -> if (day) "Clear sky" else "Clear night"
        1 -> "Mainly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55 -> "Drizzle"
        56, 57 -> "Freezing drizzle"
        61 -> "Light rain"
        63 -> "Rain"
        65 -> "Heavy rain"
        66, 67 -> "Freezing rain"
        71 -> "Light snow"
        73 -> "Snow"
        75 -> "Heavy snow"
        77 -> "Snow grains"
        80, 81 -> "Rain showers"
        82 -> "Violent showers"
        85, 86 -> "Snow showers"
        95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm, hail"
        else -> "Unknown"
    }

    fun emoji(): String = when (code) {
        0 -> if (day) "☀️" else "🌙"
        1, 2 -> if (day) "⛅" else "☁️"
        3 -> "☁️"
        45, 48 -> "🌫️"
        51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> "🌧️"
        71, 73, 75, 77, 85, 86 -> "❄️"
        95, 96, 99 -> "⛈️"
        else -> "🌡️"
    }

    /** A short warning for dangerous weather, or null. */
    fun severe(): Notice? = when (code) {
        95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm with hail"
        65 -> "Heavy rain"
        82 -> "Violent rain showers"
        66, 67 -> "Freezing rain"
        75, 86 -> "Heavy snow"
        else -> if (gusts >= 75) "Very strong winds" else null
    }?.let { Notice(it, ORANGE) }

    /** The air quality index for the hour [now] is in, or -1. A reading from an earlier hour does not count. */
    fun aqiAt(now: Long) = if (aqi >= 0 && now - aqiTime in -CLOCK_SLACK until HOUR + SERVER_LAG) aqi else -1

    /** The air quality warning, or null while the air is fine or the reading is not from this hour. */
    fun airWarning(sensitive: Boolean, now: Long): Notice? = airLine(aqiAt(now), sensitive)

    fun withAir(a: Air) = Weather(temp, feels, code, day, place, ts, a.aqi, gusts, a.time, hours)

    companion object {
        /** The US index levels that get a line: the first and last reading of each. The top one is open ended. */
        val AIR_LEVELS = listOf(101 to 150, 151 to 200, 201 to 300, 301 to null)

        /** The line for an air quality index, or null when it gets none. */
        fun airLine(aqi: Int, sensitive: Boolean): Notice? = when {
            aqi >= 301 -> Notice("Air quality: hazardous", PURPLE)
            aqi >= 201 -> Notice("Air quality: very unhealthy", RED)
            aqi >= 151 -> Notice("Air quality: unhealthy", ORANGE)
            aqi >= 101 && sensitive -> Notice("Air quality: unhealthy for sensitive groups", AMBER)
            else -> null
        }

        const val HOUR = 3_600_000L
        /** How far the phone's clock may run behind the server's. */
        private const val CLOCK_SLACK = 5 * 60_000L
        /** Gives the server a moment to move on to the new hour before it is asked for it. */
        private const val SERVER_LAG = 15_000L
        private const val AMBER = 0xFFFFCB3D.toInt()
        private const val ORANGE = 0xFFFF8A2B.toInt()
        private const val RED = 0xFFF4505C.toInt()
        private const val PURPLE = 0xFFB583FF.toInt()

        fun from(json: String?): Weather? = try {
            val o = JSONObject(json ?: return null)
            Weather(o.getDouble("t"), o.getDouble("f"), o.getInt("c"), o.getBoolean("d"), o.getString("p"), o.getLong("ts"), o.optInt("aqi", -1), o.optDouble("g", 0.0), o.optLong("at", 0L), o.optString("h"))
        } catch (_: Exception) {
            null
        }
    }
}

/** A spot on the map. Without a name, it is looked up from the coordinates. */
class Place(val lat: Double, val lon: Double, val name: String?)

/** An air quality reading and the start of the hour it is for. */
class Air(val aqi: Int, val time: Long) {
    companion object { val NONE = Air(-1, 0L) }
}

object Net {
    fun get(url: String): String {
        // Only a server of the user's own may be reached without encryption, and that isn't done here.
        if (!url.startsWith("https://")) throw java.io.IOException("not https")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "AI-Launcher/1.0")
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Current weather from Open-Meteo (no API key). */
    fun weather(lat: Double, lon: Double, place: String, air: Air): Weather {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,apparent_temperature,weather_code,is_day,wind_gusts_10m" +
            "&hourly=temperature_2m,weather_code,precipitation_probability,is_day&forecast_hours=12&timeformat=unixtime&timezone=auto"
        val all = JSONObject(get(url))
        val cur = all.getJSONObject("current")
        val hours = all.optJSONObject("hourly")?.let { h ->
            fun col(k: String) = h.getJSONArray(k)
            (0 until col("time").length()).joinToString(";") { i -> "${col("time").getLong(i) * 1000},${col("temperature_2m").optDouble(i, 0.0)},${col("weather_code").optInt(i)},${col("precipitation_probability").optInt(i)},${col("is_day").optInt(i)}" }
        } ?: ""
        return Weather(
            cur.getDouble("temperature_2m"), cur.getDouble("apparent_temperature"),
            cur.getInt("weather_code"), cur.getInt("is_day") == 1, place, System.currentTimeMillis(),
            air.aqi, cur.optDouble("wind_gusts_10m", 0.0), air.time, hours
        )
    }

    /** The US air quality index for the current hour, from Open-Meteo (no API key). */
    fun airQuality(lat: Double, lon: Double): Air {
        val url = "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=$lat&longitude=$lon&current=us_aqi&timeformat=unixtime"
        val cur = JSONObject(get(url)).getJSONObject("current")
        return Air(cur.getDouble("us_aqi").toInt(), cur.getLong("time") * 1000L)
    }

    /** Returns the "rates" object of the USD base from open.er-api.com (no API key). */
    fun rates(): String {
        val o = JSONObject(get("https://open.er-api.com/v6/latest/USD"))
        if (o.optString("result") != "success") throw java.io.IOException("rates failed")
        return o.getJSONObject("rates").toString()
    }
}
