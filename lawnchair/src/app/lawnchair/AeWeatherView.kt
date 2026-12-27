package app.lawnchair

import android.content.*
import android.graphics.*
import android.hardware.*
import android.os.*
import android.view.View
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

class AeWeatherView(context: Context) : View(context), SensorEventListener,
    SharedPreferences.OnSharedPreferenceChangeListener {
    private val prefs = context.getSharedPreferences(WEATHER_PREFS, 0)
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotation = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val matrix = FloatArray(9)
    private val rect = Rect()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val normal = Typeface.create("sans-serif", Typeface.NORMAL)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val ru = Locale.forLanguageTag("ru-RU")
    private val cityZone = TimeZone.getTimeZone("Asia/Novosibirsk")
    private var forecast: AeForecast? = null
    private var visible = false
    private var running = false
    private var listening = false
    private var baseline = Float.NaN
    private var tilt = 0f
    private var fps = 0
    private var animate = false
    private var weather = -1
    private var day = true
    private var wind = 0f
    private var gust = 0f
    private var strength = 60
    private var particles = true
    private var shade = 45
    private var clockSize = 100
    private var clockText = ""
    private var dateText = ""
    private var tempText = ""
    private var detail = ""
    private var city = ""
    private var hourly = emptyList<Pair<AeHour,String>>()
    private var lastTick = 0L
    private var elapsed = 0f
    private val drops = List(155) {
        floatArrayOf(RandomHolder.nextFloat() * 900, RandomHolder.nextFloat() * 900, RandomHolder.nextFloat())
    }
    private val frame = object : Runnable {
        override fun run() {
            if (!running || !animate) return
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastTick).coerceIn(0L, 100L) / 1000f
            lastTick = now
            elapsed += dt
            if (isWet()) {
                val speed = breeze()
                for (p in drops) {
                    val depth = .55f + p[2]
                    p[0] = (p[0] + (speed + 12 * sin(elapsed * 2 + p[2] * 25)) * dt * depth + 900) % 900
                    p[1] = (p[1] + fall() * dt * depth) % 900
                }
            }
            invalidate()
            postDelayed(this, 1000L / fps)
        }
    }
    private val check = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || !visible || !hasWindowFocus()) return
            val active = power.isInteractive && getGlobalVisibleRect(rect) && rect.width() > width / 2 &&
                ancestorsVisible()
            if (active) {
                val now = System.currentTimeMillis()
                if (!running || now / 60000 != minute) {
                    running = true
                    update()
                    AeWeatherData.refresh(context)
                }
                configure()
            } else stop()
            postDelayed(this, 1000)
        }
    }
    private var minute = -1L
    private fun ancestorsVisible(): Boolean {
        var node: View? = this
        while (node != null) {
            if (node.alpha < .1f || node.visibility != VISIBLE) return false
            node = node.parent as? View
        }
        return true
    }
    init {
        setOnClickListener {
            context.startActivity(Intent(context, AeWeatherSettings::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    private fun restart() {
        removeCallbacks(check)
        stop()
        if (visible && hasWindowFocus() && isAttachedToWindow) post(check)
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        restart()
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        restart()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(this)
        readCache()
        update()
        restart()
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(check)
        stop()
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        super.onDetachedFromWindow()
    }
    private fun readCache() {
        forecast = prefs.getString("forecast", null)?.let { runCatching { AeWeatherData.parse(it) }.getOrNull() }
    }
    override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
        if (key == "forecast") readCache()
        update()
        restart()
    }
    private fun stop() {
        running = false
        animate = false
        removeCallbacks(frame)
        if (listening) sensors.unregisterListener(this)
        listening = false
        baseline = Float.NaN
        tilt = 0f
    }
    private fun configure() {
        val saving = power.isPowerSaveMode || (prefs.getBoolean("save", true) &&
            battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..20)
        fps = if (saving || !android.animation.ValueAnimator.areAnimatorsEnabled()) 0 else prefs.getInt("fps",24)
        val effects = fps > 0 && prefs.getBoolean("effects", true) && weather >= 0
        if (effects && !isWet()) fps = min(fps, 12)
        if (effects != animate) {
            animate = effects
            removeCallbacks(frame)
            if (effects) {
                lastTick = SystemClock.uptimeMillis()
                post(frame)
            }
            invalidate()
        }
        val sensor = rotation
        if (fps > 0 && prefs.getBoolean("tilt", true) && sensor != null) {
            if (!listening) listening = sensors.registerListener(this, sensor, 1000000 / fps)
        } else if (listening) {
            sensors.unregisterListener(this)
            listening = false
            baseline = Float.NaN
            tilt = 0f
            invalidate()
        }
    }
    override fun onSensorChanged(event: SensorEvent) {
        if (!listening) return
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        if (baseline.isNaN()) baseline = matrix[6]
        val next = ((matrix[6] - baseline) * 2.8f).coerceIn(-1f, 1f)
        if (abs(next - tilt) > .025f) {
            tilt += (next - tilt) * .32f
            if (!animate) invalidate()
        }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun update() {
        val now = System.currentTimeMillis()
        minute = now / 60000
        val zone = if (prefs.getBoolean("cityTime", false)) cityZone else TimeZone.getDefault()
        val date = Date(now)
        clockText = SimpleDateFormat("HH:mm", ru).apply { timeZone = zone }.format(date)
        dateText = SimpleDateFormat("EEEE, d MMMM", ru).apply { timeZone = zone }.format(date).replaceFirstChar { it.uppercase() }
        val f = forecast
        val demo = prefs.getInt("scene",-1)
        val stale = f != null && now - f.now.epoch > 3 * 3600000
        weather = if (demo >= 0) demo else f?.now?.code ?: -1
        day = f?.now?.day ?: true
        val lateral = -sin((f?.direction ?: 0) * PI.toFloat() / 180)
        wind = when {
            demo == 75 -> 11f
            demo >= 0 -> 3f
            else -> (f?.wind ?: 0f) * lateral
        }
        gust = if (demo >= 0) 8f else ((f?.gust ?: 0f) - (f?.wind ?: 0f)).coerceAtLeast(0f) * abs(lateral)
        strength = prefs.getInt("strength", 60)
        particles = prefs.getBoolean("particles", true)
        shade = prefs.getInt("shade",45)
        clockSize = prefs.getInt("clock",100)
        city = if (demo >= 0) "Предпросмотр" else if (stale) "Новосибирск · архив" else "Новосибирск"
        tempText = if (demo >= 0) "—" else f?.let { temp(it.now.temp) } ?: "—"
        val condition = when (weather) {
            0 -> "Ясно"
            1,2 -> "Малооблачно"
            3 -> "Облачно"
            45,48 -> "Туман"
            51,53,55 -> "Морось"
            56,57,66,67 -> "Ледяной дождь"
            61,63,65 -> "Дождь"
            71,73,75,77,85,86 -> if (weather == 75 && (demo >= 0 || (f?.wind ?: 0f) >= 7f)) "Метель" else "Снег"
            80,81,82 -> "Ливень"
            95 -> "Гроза"
            96,99 -> "Град"
            else -> if (prefs.contains("failed")) "Нет связи · нажми для настроек" else "Загрузка прогноза…"
        }
        detail = if (demo >= 0 || f == null) condition else condition + "  ·  Ощущается " + temp(f.feels)
        val format = SimpleDateFormat("HH:mm",ru).apply { timeZone = zone }
        hourly = f?.hours.orEmpty().filter { it.epoch > now }.take(5).map { it to format.format(Date(it.epoch)) }
        val summary = hourly.joinToString(", ") { (hour, time) -> "$time ${temp(hour.temp)}" }
        contentDescription = listOf(clockText, dateText, city, tempText, detail, summary, "Настройки погоды")
            .filter { it.isNotBlank() }.joinToString(", ")
        invalidate()
    }
    private fun temp(t: Int) = t.toString().replace('-', '−') + "°"
    private fun isWet() = weather >= 51
    private fun snow(code: Int) = code in 71..77 || code == 85 || code == 86
    private fun fall() = when {
        snow(weather) -> 112f
        weather == 96 || weather == 99 -> 420f
        weather < 60 -> 300f
        else -> 645f
    }
    private fun breeze() = (wind + sign(wind) * gust * (.5f + .5f * sin(elapsed * 1.3f)).pow(3))
        .coerceIn(-22f,22f) * 18f

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, max: Float,
                     align: Paint.Align = Paint.Align.CENTER, thin: Boolean = false) {
        brush.color = Color.WHITE
        brush.textAlign = align
        brush.typeface = if (thin) light else normal
        brush.textSize = size
        val w = brush.measureText(s)
        if (w > max) brush.textSize = size * max / w
        brush.setShadowLayer(7f, tilt * 2, 3f, 0x88031630.toInt())
        c.drawText(s,x,y,brush)
        brush.clearShadowLayer()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = min(width / 900f, height / 850f)
        if (scale <= 0f) return
        canvas.save()
        canvas.translate((width - scale * 900) / 2, (height - scale * 850) / 2)
        canvas.scale(scale,scale)
        if (animate && particles && isWet()) {
            val count = when (weather) {
                51,61,71,80 -> strength / 2
                65,75,82,86,99 -> strength * 3 / 2
                else -> strength
            }
            val slope = breeze() / fall()
            for (i in 0 until count.coerceAtMost(drops.size)) {
                val p = drops[i]
                if (p[1] > 420) continue
                brush.color = Color.argb((65 + p[2]*95).toInt(), 231,244,255)
                if (snow(weather) || weather == 99 || weather == 96) {
                    canvas.drawCircle(p[0],p[1],1.3f+p[2]*2.6f,brush)
                } else {
                    brush.strokeWidth = 1.6f
                    canvas.drawLine(p[0],p[1],p[0]+slope*20,p[1]+20,brush)
                }
            }
        }
        text(canvas,clockText,450+tilt*7,284f,clockSize*2.88f,838f,thin=true)
        text(canvas,dateText,450+tilt*2,367f,45f,810f)
        brush.color = Color.argb(shade*255/100, 8,25,48)
        canvas.drawRoundRect(22f,422f,878f,833f,65f,65f,brush)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 1.6f
        brush.color = 0x55ffffff
        canvas.drawRoundRect(22f,422f,878f,833f,65f,65f,brush)
        brush.style = Paint.Style.FILL
        if (weather >= 0) icon(canvas,143f,516f,1.12f,weather,day,true)
        text(canvas,tempText,219f,555f,89f,186f,Paint.Align.LEFT,true)
        text(canvas,city,825f,511f,40f,414f,Paint.Align.RIGHT)
        text(canvas,detail,825f,561f,31f,414f,Paint.Align.RIGHT)
        brush.color = 0x44ffffff
        canvas.drawRect(79f,608f,821f,610f,brush)
        hourly.forEachIndexed { i, (h, time) ->
            val x = 138f + i*156
            text(canvas,time,x,662f,31f,143f)
            icon(canvas,x,718f,.59f,h.code,h.day,false)
            text(canvas,temp(h.temp),x,795f,39f,143f)
        }
        canvas.restore()
    }
    private fun icon(c: Canvas, x: Float, y: Float, size: Float, code: Int, daylight: Boolean, live: Boolean) {
        val t = if (live && animate) elapsed else 0f
        val dx = 5 * sin(t*1.1f)
        c.save()
        c.translate(x+dx,y)
        c.scale(size,size)
        if (code in 0..2) {
            c.save()
            if (code != 0) c.translate(25f,-19f)
            if (daylight) {
                brush.color = 0xffffce62.toInt()
                c.rotate(t*9)
                brush.strokeWidth = 5f
                repeat(10) {
                    c.drawLine(0f,35f,0f,46f,brush)
                    c.rotate(36f)
                }
                c.drawCircle(0f,0f,27f,brush)
            } else {
                brush.color = 0xffffe8b6.toInt()
                c.drawCircle(0f,0f,34f,brush)
                brush.color = 0x28a6784d
                c.drawCircle(-10f,8f,9f,brush)
                c.drawCircle(12f,-11f,6f,brush)
            }
            c.restore()
        }
        if (code == 45 || code == 48) {
            repeat(4) { i ->
                val u = sin(t+i)*12
                brush.color = 0xccdeeaff.toInt()
                c.drawRoundRect(u-47,i*19f-33,u+47,i*19f-23,5f,5f,brush)
            }
        } else if (code > 0) {
            if (code >= 51) {
                val frozen = snow(code) || code == 56 || code == 57 || code == 66 || code == 67 || code == 96 || code == 99
                repeat(8) { i ->
                    val phase = (t*(if (snow(code)) .65f else 1.65f) + i*.371f) % 1f
                    val u = (i*37%78)-39f + if (live && animate) breeze().coerceIn(-180f,180f)*.16f*phase else 0f
                    val v = phase*58+10
                    brush.color = Color.argb((min(1f,(1-phase)*4)*255).toInt(),211,237,255)
                    if (frozen) c.drawCircle(u,v,3.8f,brush)
                    else {
                        brush.strokeWidth = 3.5f
                        val drift = if (live && animate) breeze() * 11f / fall() else 0f
                        c.drawLine(u,v,u+drift,v+11,brush)
                    }
                }
            }
            brush.color = Color.WHITE
            brush.shader = cloud
            c.drawRoundRect(-53f,-17f,53f,22f,20f,20f,brush)
            c.drawCircle(-10f,-12f,30f,brush)
            c.drawCircle(20f,-5f,22f,brush)
            brush.shader = null
            if (code >= 95) {
                brush.color = if (t % 4 < .25f) Color.WHITE else 0xffffca59.toInt()
                brush.strokeWidth = 8f
                c.drawLine(8f,13f,-8f,35f,brush)
                c.drawLine(-8f,35f,8f,35f,brush)
                c.drawLine(8f,35f,-6f,57f,brush)
            }
        }
        c.restore()
    }
    private val cloud = LinearGradient(0f,-43f,0f,22f,Color.WHITE,0xffa4c5ea.toInt(),Shader.TileMode.CLAMP)
    private companion object {
        val RandomHolder = Random()
    }
}
