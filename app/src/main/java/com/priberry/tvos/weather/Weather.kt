package com.priberry.tvos.weather

import com.priberry.tvos.R
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The weather, from Open-Meteo (free, no account, no key). Only the place's coordinates are sent.
 *
 * One request brings two days of hourly temperatures and conditions plus each day's high and low.
 * The answer is kept on the TV, so the home shows the last forecast at once, even offline, and only
 * asks again every half hour.
 */
object Weather {
    /** How often a forecast is fetched again. */
    const val EVERY_MS = 30 * 60 * 1000L

    enum class Icon { CLEAR_DAY, CLEAR_NIGHT, PARTLY_DAY, PARTLY_NIGHT, CLOUDY, FOG, RAIN, SNOW, STORM }

    /** The key of the hour [ms] falls in, in the forecast's own format ("2026-12-15T09:00"). */
    fun hourKey(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US).format(Date(ms))

    fun glyph(icon: Icon): Int = when (icon) {
        Icon.CLEAR_DAY -> R.drawable.ph_sun
        Icon.CLEAR_NIGHT -> R.drawable.ph_moon
        Icon.PARTLY_DAY -> R.drawable.ph_cloud_sun
        Icon.PARTLY_NIGHT -> R.drawable.ph_cloud_moon
        Icon.CLOUDY -> R.drawable.ph_cloud
        Icon.FOG -> R.drawable.ph_cloud_fog
        Icon.RAIN -> R.drawable.ph_cloud_rain
        Icon.SNOW -> R.drawable.ph_cloud_snow
        Icon.STORM -> R.drawable.ph_cloud_lightning
    }

    /** WMO weather code (what Open-Meteo reports) to a short description and an icon. */
    internal fun describe(code: Int, day: Boolean): Pair<String, Icon> = when (code) {
        0 -> (if (day) "Sunny" else "Clear") to (if (day) Icon.CLEAR_DAY else Icon.CLEAR_NIGHT)
        1 -> "Mostly clear" to (if (day) Icon.CLEAR_DAY else Icon.CLEAR_NIGHT)
        2 -> "Partly cloudy" to (if (day) Icon.PARTLY_DAY else Icon.PARTLY_NIGHT)
        3 -> "Cloudy" to Icon.CLOUDY
        45, 48 -> "Fog" to Icon.FOG
        51, 53, 55 -> "Drizzle" to Icon.RAIN
        56, 57 -> "Freezing drizzle" to Icon.RAIN
        61 -> "Light rain" to Icon.RAIN
        63 -> "Rain" to Icon.RAIN
        65 -> "Heavy rain" to Icon.RAIN
        66, 67 -> "Freezing rain" to Icon.RAIN
        71 -> "Light snow" to Icon.SNOW
        73 -> "Snow" to Icon.SNOW
        75 -> "Heavy snow" to Icon.SNOW
        77 -> "Snow grains" to Icon.SNOW
        80 -> "Showers" to Icon.RAIN
        81 -> "Heavy showers" to Icon.RAIN
        82 -> "Violent showers" to Icon.RAIN
        85, 86 -> "Snow showers" to Icon.SNOW
        95 -> "Thunderstorm" to Icon.STORM
        96, 99 -> "Thunderstorm, hail" to Icon.STORM
        else -> "Cloudy" to Icon.CLOUDY
    }
}

/** One hour's weather, with that day's high and low. Temperatures in whole degrees Celsius. */
class Reading(val temp: Int, val text: String, val icon: Weather.Icon, val high: Int, val low: Int)

/** A forecast: readings by hour key (see [Weather.hourKey]). */
class Forecast(private val hours: Map<String, Reading>) {
    fun readingAt(hourKey: String): Reading? = hours[hourKey]

    companion object {
        /** Reads Open-Meteo's answer. Throws JSONException if it isn't the shape asked for. */
        @Throws(JSONException::class)
        fun parse(json: String): Forecast {
            val root = JSONObject(json)
            val hourly = root.getJSONObject("hourly")
            val daily = root.getJSONObject("daily")
            val highs = HashMap<String, Int>()
            val lows = HashMap<String, Int>()
            val days = daily.getJSONArray("time")
            val max = daily.getJSONArray("temperature_2m_max")
            val min = daily.getJSONArray("temperature_2m_min")
            for (i in 0 until days.length()) {
                if (max.isNull(i) || min.isNull(i)) continue
                highs[days.getString(i)] = Math.round(max.getDouble(i)).toInt()
                lows[days.getString(i)] = Math.round(min.getDouble(i)).toInt()
            }
            val times = hourly.getJSONArray("time")
            val temps = hourly.getJSONArray("temperature_2m")
            val codes = hourly.getJSONArray("weather_code")
            val isDay = hourly.getJSONArray("is_day")
            val hours = HashMap<String, Reading>()
            for (i in 0 until times.length()) {
                if (temps.isNull(i) || codes.isNull(i)) continue
                val key = times.getString(i)
                val date = key.substringBefore('T')
                val t = Math.round(temps.getDouble(i)).toInt()
                val (text, icon) = Weather.describe(codes.getInt(i), isDay.optInt(i, 1) == 1)
                hours[key] = Reading(t, text, icon, highs[date] ?: t, lows[date] ?: t)
            }
            if (hours.isEmpty()) throw JSONException("No hours in the forecast")
            return Forecast(hours)
        }
    }
}

/** Fetches forecasts and keeps the last one per place in [dir]. */
class WeatherSource(private val dir: File, private val http: Http) {

    private fun file(lat: Double, lon: Double) =
        File(dir, String.format(Locale.US, "weather-%.3f,%.3f.json", lat, lon))

    /** The forecast kept on the TV for this place, or null if there is none (or it can't be read). */
    fun cached(lat: Double, lon: Double): Forecast? = try {
        file(lat, lon).takeIf { it.exists() }?.let { Forecast.parse(it.readText()) }
    } catch (e: Exception) {
        null
    }

    /** How old the kept forecast is, in ms; very large when there is none. */
    fun age(lat: Double, lon: Double, now: Long): Long {
        val f = file(lat, lon)
        return if (f.exists()) now - f.lastModified() else Long.MAX_VALUE
    }

    /** Asks Open-Meteo now, keeps the answer, and returns it. */
    @Throws(IOException::class)
    fun fetch(lat: Double, lon: Double): Forecast {
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                "&hourly=temperature_2m,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min" +
                "&timezone=auto&forecast_days=2",
            lat, lon,
        )
        val json = http.getString(url)
        val forecast = try {
            Forecast.parse(json)
        } catch (e: JSONException) {
            throw IOException("The forecast couldn't be read", e)
        }
        // Written whole, then moved into place, so a half-written file is never read back.
        val target = file(lat, lon)
        val part = File(dir, target.name + ".part")
        part.writeText(json)
        if (!part.renameTo(target)) {
            target.delete()
            part.renameTo(target)
        }
        return forecast
    }
}
