package app.lawnchair

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal const val WEATHER_PREFS = "ae_weather"
internal data class AeHour(val epoch: Long, val temp: Int, val code: Int, val day: Boolean)
internal data class AeForecast(
    val now: AeHour, val feels: Int, val wind: Float, val gust: Float,
    val direction: Int, val hours: List<AeHour>, val mmPerHour: Float? = null,
)

internal object AeWeatherData {
    private const val URL_BASE = "https://api.open-meteo.com/v1/forecast?latitude=55.03&longitude=82.92" +
        "&timezone=Asia%2FNovosibirsk&timeformat=unixtime&wind_speed_unit=ms&forecast_days=2" +
        "&current=temperature_2m,apparent_temperature,weather_code,is_day,wind_speed_10m,wind_direction_10m,wind_gusts_10m,precipitation" +
        "&hourly=temperature_2m,weather_code,is_day"
    private val busy = AtomicBoolean()
    @Volatile private var retry = 0L

    fun parse(raw: String): AeForecast {
        val root = JSONObject(raw)
        val c = root.getJSONObject("current")
        val h = root.getJSONObject("hourly")
        val hours = List(h.getJSONArray("time").length()) { i ->
            AeHour(h.getJSONArray("time").getLong(i) * 1000,
                h.getJSONArray("temperature_2m").getDouble(i).roundToInt(),
                h.getJSONArray("weather_code").getInt(i), h.getJSONArray("is_day").getInt(i) == 1)
        }
        require(hours.size >= 6)
        val interval = c.optInt("interval",0)
        val rate = c.optDouble("precipitation").takeIf { it.isFinite() && it >= 0 && interval > 0 }
            ?.let { (it * 3600 / interval).toFloat() }
        return AeForecast(AeHour(c.getLong("time") * 1000, c.getDouble("temperature_2m").roundToInt(),
            c.getInt("weather_code"), c.getInt("is_day") == 1),
            c.getDouble("apparent_temperature").roundToInt(), c.getDouble("wind_speed_10m").toFloat(),
            c.getDouble("wind_gusts_10m").toFloat(), c.getInt("wind_direction_10m"), hours, rate)
    }

    fun refresh(context: Context, force: Boolean = false) {
        val p = context.applicationContext.getSharedPreferences(WEATHER_PREFS, 0)
        val now = System.currentTimeMillis()
        if (!force && (now < retry || now - p.getLong("updated", 0) in 0 until
                p.getInt("interval", 60) * 60000L)) return
        if (!busy.compareAndSet(false, true)) return
        Thread({
            try {
                val conn = URL(URL_BASE).openConnection() as HttpURLConnection
                val raw = try {
                    conn.connectTimeout = 8000
                    conn.readTimeout = 10000
                    conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
                parse(raw)
                p.edit().putString("forecast", raw).putLong("updated", now).remove("failed").apply()
                retry = 0
            } catch (e: Exception) {
                retry = now + 600000
                p.edit().putLong("failed", now).apply()
                Log.w("AeWeather", "Forecast unavailable: " + e.javaClass.simpleName)
            } finally {
                busy.set(false)
            }
        }, "AE forecast").start()
    }
}
