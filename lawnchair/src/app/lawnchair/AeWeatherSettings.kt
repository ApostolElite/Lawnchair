package app.lawnchair

import android.app.Activity
import android.appwidget.AppWidgetProvider
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*

class AeWeatherProvider : AppWidgetProvider()

internal val aeScenes = listOf("По прогнозу", "Ясно", "Облачно", "Туман", "Морось", "Дождь",
    "Ливень", "Снег", "Метель", "Гроза", "Град", "Ледяной дождь")
internal val aeCodes = intArrayOf(-1, 0, 3, 45, 51, 63, 82, 73, 75, 95, 99, 67)

class AeWeatherSettings : Activity(), SharedPreferences.OnSharedPreferenceChangeListener {
    private val prefs by lazy { getSharedPreferences(WEATHER_PREFS, 0) }
    private lateinit var status: TextView
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (22 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        setContentView(ScrollView(this).apply { addView(box) })
        fun label(s: String, size: Float = 16f) = TextView(this).apply {
            text = s
            textSize = size
            setPadding(0, 24, 0, 12)
            box.addView(this)
        }
        fun toggle(key: String, title: String, default: Boolean, changed: () -> Unit = {}) {
            box.addView(Switch(this).apply {
                text = title
                textSize = 17f
                minimumHeight = (50 * resources.displayMetrics.density).toInt()
                isChecked = prefs.getBoolean(key, default)
                setOnCheckedChangeListener { _, on ->
                    prefs.edit().putBoolean(key, on).apply()
                    changed()
                }
            })
        }
        fun select(key: String, title: String, values: List<Int>, default: Int, names: List<String>) {
            label(title)
            box.addView(Spinner(this).apply {
                adapter = ArrayAdapter(this@AeWeatherSettings, android.R.layout.simple_spinner_dropdown_item, names)
                setSelection(values.indexOf(prefs.getInt(key, default)).coerceAtLeast(0))
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                    override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, pos: Int, id: Long) {
                        prefs.edit().putInt(key, values[pos]).apply()
                    }
                }
            })
        }
        label("Часы и погода AE", 26f)
        toggle("moto", "Показывать вместо Moto «Минимум»", false)
        label("Новосибирск  ·  Open-Meteo.com", 18f)
        status = label("")
        val background = label("", 15f)
        fun showBackground() {
            background.text = if (prefs.getBoolean("useWallpaper", true)) AeGlassState.status
                else "Матовое стекло · выбран вручную"
        }
        showBackground()
        toggle("useWallpaper", "Стекло из текущих обоев", true) { showBackground() }
        box.addView(Button(this).apply {
            text = "Обновить прогноз"
            setOnClickListener {
                status.text = "Обновление…"
                AeWeatherData.refresh(applicationContext, true)
            }
        })
        label("Энергопотребление", 21f)
        select("fps", "Частота анимации", listOf(0, 12, 24, 30), 24,
            listOf("Статично", "12 кадров/с", "24 кадра/с", "30 кадров/с"))
        toggle("tilt", "Наклон влияет на объём и осадки", true)
        toggle("effects", "Анимация погоды", true)
        toggle("particles", "Осадки на фоне часов", true)
        toggle("save", "Остановить эффекты при заряде ≤ 20%", true)
        label("В системном энергосбережении и вне рабочего стола эффекты приостанавливаются.")
        select("interval", "Обновление при видимом виджете", listOf(30,60,120,360), 60,
            listOf("30 минут","1 час","2 часа","6 часов"))
        toggle("cityTime", "Часы и прогноз по времени Новосибирска", false)
        label("Если выключено, часы и прогноз используют время телефона.")
        label("Внешний вид", 21f)
        select("strength", "Множитель осадков по прогнозу", listOf(30,60,100), 60, listOf("50%","100%","167%"))
        select("shade", "Затемнение карточки", listOf(0,15,25,40,45,65,85), 40, listOf("0%","15%","25%","Как в видео · 39,6%","45%","65%","85%"))
        select("clock", "Размер часов", listOf(75,90,100,110), 100, listOf("75%","90%","100%","110%"))
        select("scene", "Предпросмотр эффектов", aeCodes.toList(), -1, aeScenes)
        label("Для реальной погоды выбери «По прогнозу». Данные © Open-Meteo, CC BY 4.0.")
        box.addView(Button(this).apply { text = "Готово"; setOnClickListener { finish() } })
        prefs.registerOnSharedPreferenceChangeListener(this)
        updateStatus()
    }

    private fun updateStatus() {
        val updated = prefs.getLong("updated", 0)
        val stamp = if (updated > 0) SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(updated)) else "нет данных"
        status.text = "Обновлено: " + stamp + if (prefs.contains("failed")) " · Ошибка сети" else ""
    }
    override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) = updateStatus()
    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        super.onDestroy()
    }
}
