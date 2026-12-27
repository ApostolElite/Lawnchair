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
    private var pitch = 0f
    private var basePitch = Float.NaN
    private var fps = 0
    private var animate = false
    private var weather = -1
    private var day = true
    private var wind = 0f
    private var gust = 0f
    private var strength = 60
    private var particles = true
    private var shade = 40
    private var clockSize = 100
    private var clockText = ""
    private var dateText = ""
    private var tempText = ""
    private var detail = ""
    private var city = ""
    private var hourly = emptyList<Pair<AeHour,String>>()
    private var lastTick = 0L
    private var elapsed = 0f
    private var mmPerHour: Float? = null
    private var snowShift = 0f
    private var snowLift = 0f
    private val snowfall = AeSnow()
    private val drops = List(210) {
        floatArrayOf(RandomHolder.nextFloat() * 960, RandomHolder.nextFloat() * 860, RandomHolder.nextFloat())
    }
    private val frame = object : Runnable {
        override fun run() {
            if (!running || !animate) return
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastTick).coerceIn(0L, 100L) / 1000f
            lastTick = now
            advance(dt)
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
                val launcher = rootView.context as? LawnchairLauncher
                    ?: generateSequence(context) { (it as? ContextWrapper)?.baseContext }
                        .filterIsInstance<LawnchairLauncher>().firstOrNull()
                glass.update(if (prefs.getBoolean("useWallpaper",true)) launcher?.weatherFrame() else null)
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
        pitch = 0f
        basePitch = Float.NaN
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
            pitch = 0f
            basePitch = Float.NaN
            invalidate()
        }
    }
    // Integrate velocity so a change of tilt never repositions the whole field at once.
    internal fun advance(dt: Float) {
        elapsed += dt
        if (!particles || !isWet()) return
        if (snow(weather)) {
            snowShift = (snowShift - tilt * 165f * dt) % 960f
            snowLift = (snowLift + pitch * 36f * dt) % 1180f
            return
        }
        val speed = breeze()
        val vertical = fall()
        for (p in drops) {
            val depth = .75f + p[2]
            p[0] = (p[0] + (speed + 12 * sin(elapsed * 2 + p[2] * 25)) * dt * depth + 960) % 960
            p[1] = (p[1] + vertical * dt * depth) % 860
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!listening) return
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        if (baseline.isNaN()) baseline = matrix[6]
        val next = ((matrix[6] - baseline) * 2.8f).coerceIn(-1f, 1f)
        if (basePitch.isNaN()) basePitch = matrix[7]
        val vertical = ((matrix[7] - basePitch) * 2.8f).coerceIn(-1f, 1f)
        if (abs(next - tilt) > .025f || abs(vertical - pitch) > .025f) {
            pitch += (vertical - pitch) * .32f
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
        mmPerHour = if (demo < 0) f?.mmPerHour else null
        strength = prefs.getInt("strength", 60)
        particles = prefs.getBoolean("particles", true)
        shade = prefs.getInt("shade",40)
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
        detail = if (demo >= 0 || f == null) condition else condition + "  ·  По ощущениям " + temp(f.feels)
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
    private fun fall() = (1 + pitch * .25f) * when {
        snow(weather) -> 118f
        weather == 96 || weather == 99 -> 420f
        weather < 60 -> 300f
        else -> 645f
    }
    private fun breeze() = (wind + sign(wind) * gust * (.5f + .5f * sin(elapsed * 1.3f)).pow(3))
        .coerceIn(-22f,22f) * 18f - tilt * 345f

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, max: Float,
                     align: Paint.Align = Paint.Align.CENTER, thin: Boolean = false, color: Int = 0xfff6f9ff.toInt()) {
        brush.color = color
        brush.textAlign = align
        brush.typeface = if (thin) clockFace else normal
        brush.textScaleX = if (thin) .96f else if (size == 28f) 1.02f else .98f
        brush.textSize = size
        val w = brush.measureText(s)
        if (w > max) brush.textSize = size * max / w
        brush.setShadowLayer(6f, 0f, 2f, 0x88001331.toInt())
        c.drawText(s,x,y,brush)
        brush.textScaleX = 1f
        brush.clearShadowLayer()
    }

    private val glass = WeatherGlass()
    private inner class WeatherGlass {
        private val location = IntArray(2)
        private val destination = RectF()
        private val clip = Path().apply { addRoundRect(53f,435f,847f,815f,62f,62f,Path.Direction.CW) }
        private val rim = LinearGradient(60f,435f,840f,815f,
            intArrayOf(0x70eff8ff,0x27d7e4ff,0x55e0eaff),floatArrayOf(0f,.55f,1f),Shader.TileMode.CLAMP)
        private val frost = LinearGradient(53f,435f,847f,815f,0xcd52647e.toInt(),0xdf172844.toInt(),Shader.TileMode.CLAMP)
        private var blurred: Bitmap? = null
        private var notice = ""

        fun update(source: Bitmap?) {
            val message = if (source == null && prefs.getBoolean("useWallpaper",true) &&
                AeGlassState.status.startsWith("Матовое")) AeGlassState.status else ""
            if (blurred === source && notice == message) return
            notice = message
            blurred = source
            invalidate()
        }

        fun draw(c: Canvas, dx: Float, dy: Float, scale: Float) {
            if (notice.isNotEmpty()) text(c,notice,450f,411f,21f,760f)
            brush.color = Color.WHITE
            val bitmap = blurred
            if (bitmap == null) {
                brush.shader = frost
                c.drawPath(clip,brush)
                brush.shader = null
            } else {
                getLocationOnScreen(location)
                val left = (-location[0] - dx) / scale
                val top = (-location[1] - dy) / scale
                destination.set(left,top,left+rootView.width/scale,top+rootView.height/scale)
                c.save()
                c.clipPath(clip)
                brush.isFilterBitmap = true
                c.drawBitmap(bitmap,null,destination,brush)
                c.restore()
            }
            // Same tint, shadow and edge stops as Snow-Wind. No second white wash.
            brush.color = if (shade == 40) 0x6510213f else Color.argb(shade*255/100,16,33,63)
            // Canvas uses the supplied shadow alpha even on translucent fills.
            // Premultiply by the tint opacity to match the video renderer.
            if (shade > 0) brush.setShadowLayer(22f,0f,9f,Color.argb(brush.alpha/3,4,17,39))
            c.drawPath(clip,brush)
            brush.clearShadowLayer()
            brush.color = Color.WHITE
            brush.shader = rim
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = 1.6f
            c.drawPath(clip,brush)
            brush.style = Paint.Style.FILL
            brush.shader = null
        }
    }

    private val clockInks = Array(21) { i ->
        LinearGradient(390f+13*(i-10),65f,435f,310f,Color.WHITE,0xede1edff.toInt(),Shader.TileMode.CLAMP)
    }
    private val clockFace = if (Build.VERSION.SDK_INT >= 28) Typeface.create(normal,355,false) else light
    private val dial = Path()
    private var dialText = ""
    private val numeral = Path()
    private val bounds = RectF()
    private val placement = Matrix()
    private fun advance(digit: Char) = when (digit) {
        '1' -> 100.25f
        '4' -> 151.36f
        '7' -> 138.44f
        ':' -> 54.46f
        else -> 144.9f
    }

    // Cache the outlines once per minute so the two depth passes share the same dial.
    private fun layoutDial() {
        dialText = clockText
        dial.rewind()
        brush.typeface = clockFace
        brush.textAlign = Paint.Align.LEFT
        brush.textSize = 294f
        var span = 0f
        for (digit in clockText) span += advance(digit)
        var x = 445f - span/2
        for (i in clockText.indices) {
            val digit = clockText[i]
            val step = advance(digit)
            when (digit) {
                ':' -> {
                    dial.addCircle(x+32f,151f,13.8f,Path.Direction.CW)
                    dial.addCircle(x+32f,276f,13.8f,Path.Direction.CW)
                }
                '1' -> {
                    dial.moveTo(x+12,113f)
                    dial.cubicTo(x+36,105f,x+56,90f,x+74,76f)
                    dial.lineTo(x+80,76f)
                    dial.lineTo(x+80,287f)
                    dial.lineTo(x+61,287f)
                    dial.lineTo(x+61,103f)
                    dial.quadTo(x+40,120f,x+12,130f)
                    dial.close()
                }
                '6' -> {
                    dial.moveTo(x+131,84f)
                    dial.cubicTo(x+55,57f,x+17,126f,x+17,202f)
                    dial.cubicTo(x+17,258f,x+41,290f,x+81,290f)
                    dial.cubicTo(x+118,290f,x+143,261f,x+143,221f)
                    dial.cubicTo(x+143,155f,x+73,138f,x+37,186f)
                    dial.cubicTo(x+41,126f,x+71,77f,x+131,103f)
                    dial.close()
                    dial.moveTo(x+37,219f)
                    dial.cubicTo(x+37,198f,x+56,176f,x+81,176f)
                    dial.cubicTo(x+110,176f,x+124,197f,x+124,222f)
                    dial.cubicTo(x+124,250f,x+107,273f,x+81,273f)
                    dial.cubicTo(x+52,273f,x+37,246f,x+37,219f)
                    dial.close()
                }
                '2' -> {
                    dial.moveTo(x+22,97f)
                    dial.cubicTo(x+55,65f,x+131,67f,x+131,130f)
                    dial.cubicTo(x+131,202f,x+36,207f,x+33,270f)
                    dial.lineTo(x+136,270f)
                    dial.lineTo(x+136,287f)
                    dial.lineTo(x+14,287f)
                    dial.cubicTo(x+11,205f,x+112,187f,x+112,131f)
                    dial.cubicTo(x+112,84f,x+53,84f,x+22,118f)
                    dial.close()
                }
                else -> {
                    numeral.rewind()
                    brush.getTextPath(clockText,i,i+1,0f,0f,numeral)
                    numeral.computeBounds(bounds,true)
                    val target = when (digit) {
                        '4' -> 149f
                        '0','7' -> 131f
                        else -> 126f
                    }
                    val left = x + (step-target)/2 + 5
                    val baseline = if (digit == '4' || digit == '7') 287f else 290f
                    placement.setRectToRect(bounds,RectF(left,78f,left+target,baseline),Matrix.ScaleToFit.FILL)
                    dial.addPath(numeral,placement)
                }
            }
            x += step
        }
    }

    private fun drawClock(c: Canvas) {
        if (dialText != clockText) layoutDial()
        c.save()
        val zoom = clockSize / 100f
        c.translate(5*tilt,3*pitch)
        c.scale(zoom,zoom,450f,182f)
        c.save()
        c.translate(2*tilt,2+2*pitch)
        brush.setShadowLayer(17f,4*tilt,6+4*pitch,0x34020c25)
        brush.color = 0x8ab1c7e6.toInt()
        c.drawPath(dial,brush)
        brush.clearShadowLayer()
        c.restore()
        brush.color = Color.WHITE
        brush.shader = clockInks[(10+10*tilt).roundToInt().coerceIn(0,20)]
        c.drawPath(dial,brush)
        brush.shader = null
        c.restore()
    }

    internal fun particleCount(): Int {
        // Water equivalent per hour. Bound work for extreme downpours.
        mmPerHour?.let { rate ->
            val density = if (snow(weather)) 380f else 20f
            return (rate * density * strength / 60f).coerceIn(0f,if (snow(weather)) 900f else drops.size.toFloat()).roundToInt()
        }
        return when (weather) {
            71 -> strength * 5
            73,77,85 -> strength * 19 / 3
            75,86 -> strength * 9
            51,61,80 -> strength / 2
            65,82,99 -> strength * 2
            else -> strength
        }
    }

    private fun precipitation(c: Canvas) {
        val count = particleCount()
        if (snow(weather)) {
            snowfall.draw(c,brush,elapsed,count,wind,gust,snowShift,snowLift,tilt)
            return
        }
        val slope = breeze() / fall()
        for (i in 0 until count.coerceAtMost(drops.size)) {
            val p = drops[i]
            val x = p[0]-30
            val y = p[1]-20
            val z = p[2]
            if (x in 55f..845f && y in 437f..814f) continue
            val u = (x-450)/325
            val v = (y-213)/175
            val fade = 1f - .6f*exp(-(u*u*u*u*u*u + v*v*v*v*v*v))
            brush.color = Color.argb(((75+115*z)*fade).toInt(),244,251,255)
            if (weather == 99 || weather == 96) {
                val r = (if (z < .566f) .65f else if (z < .921f) 1.35f else 2.4f) * (.7f + (z*37)%1f)
                if (z > .566f) {
                    val alpha = brush.alpha
                    brush.alpha = alpha / 6
                    c.drawCircle(x,y,r*1.7f,brush)
                    brush.alpha = alpha
                }
                brush.strokeWidth = r*1.65f
                c.drawLine(x,y,x+slope*r,y+r*.7f,brush)
            } else {
                brush.strokeWidth = 1.6f
                c.drawLine(x,y,x+slope*20,y+20,brush)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = min(width / 900f, height / 768f)
        if (scale <= 0f) return
        val dx = (width - scale * 900) / 2
        val dy = (height - scale * 899) / 2
        canvas.save()
        canvas.translate(dx,dy)
        canvas.scale(scale,scale)
        brush.strokeCap = Paint.Cap.ROUND
        if (animate && particles && isWet()) precipitation(canvas)
        drawClock(canvas)
        text(canvas,dateText,450+tilt*3,370+2*pitch,44f,810f)
        canvas.translate(2*tilt,pitch)
        glass.draw(canvas,dx+2*tilt*scale,dy+pitch*scale,scale)
        if (weather >= 0) icon(canvas,155f,512f,1.1f,weather,day,true)
        text(canvas,tempText,242f,558f,88f,170f,Paint.Align.LEFT,true,Color.WHITE)
        text(canvas,city,790f,512f,38f,375f,Paint.Align.RIGHT,color=Color.WHITE)
        text(canvas,detail,790f,560f,28f,375f,Paint.Align.RIGHT,color=0xffe5efff.toInt())
        brush.color = 0x36d5e8ff
        canvas.drawRect(107f,599f,793f,600.25f,brush)
        hourly.forEachIndexed { i, (h, time) ->
            val x = 156f + i*147
            text(canvas,time,x,654f,29f,143f,color=0xffe3edff.toInt())
            icon(canvas,x,708f,.58f,h.code,h.day,false)
            text(canvas,temp(h.temp),x,777f,36f,143f)
        }
        canvas.restore()
    }

    private val cloud = LinearGradient(0f,-37f,6f,26f,
        intArrayOf(Color.WHITE,0xffd7e8ff.toInt(),0xff93b7e5.toInt()),
        floatArrayOf(0f,.52f,1f), Shader.TileMode.CLAMP)
    private val cloudPath = Path().apply {
        moveTo(-32f,21f)
        cubicTo(-62f,20f,-61f,-19f,-33f,-19f)
        cubicTo(-24f,-49f,15f,-46f,22f,-19f)
        cubicTo(54f,-24f,61f,19f,30f,21f)
        close()
    }
    private val moon = Path().apply {
        moveTo(40f,-51f)
        cubicTo(3f,-49f,5f,4f,43f,0f)
        cubicTo(55f,-1f,64f,-9f,65f,-21f)
        cubicTo(45f,-15f,31f,-33f,40f,-51f)
        close()
    }
    private val sun = RadialGradient(-8f,-12f,39f,0xfffff8ba.toInt(),0xffffac37.toInt(),Shader.TileMode.CLAMP)
    private val bolt = Path().apply {
        moveTo(0f,9f); lineTo(18f,9f); lineTo(4f,30f); lineTo(17f,30f)
        lineTo(-11f,58f); lineTo(-4f,38f); lineTo(-18f,38f); close()
    }

    private fun flake(c: Canvas, x: Float, y: Float, r: Float, angle: Float) {
        repeat(3) {
            val a = angle + it * 1.047198f
            val dx = r*cos(a)
            val dy = r*sin(a)
            c.drawLine(x-dx,y-dy,x+dx,y+dy,brush)
        }
    }

    private fun icon(c: Canvas, x: Float, y: Float, size: Float, code: Int, daylight: Boolean, live: Boolean) {
        val moving = live && animate
        val t = if (moving) elapsed else 0f
        c.save()
        val sway = if (snow(code)) (1-cos(t*.62831855f))*4*sign(wind) else 4*sin(t*.9f)
        c.translate(x+sway,y)
        c.scale(size,size)
        brush.color = Color.WHITE
        if (code in 0..2) {
            c.save()
            brush.setShadowLayer(14f,0f,0f,0x77ffd498)
            if (daylight) {
                if (code != 0) {
                    c.translate(31f,-23f)
                    c.scale(.75f,.75f)
                }
                brush.color = 0xffffce62.toInt()
                c.rotate(t*9)
                brush.strokeWidth = 5f
                repeat(10) {
                    c.drawLine(0f,35f,0f,46f,brush)
                    c.rotate(36f)
                }
                brush.shader = sun
                c.drawCircle(0f,0f,27f,brush)
                brush.shader = null
            } else {
                if (code == 0) {
                    c.scale(1.55f,1.55f)
                    c.translate(-39f,25f)
                }
                brush.color = 0xffffe2a6.toInt()
                c.drawPath(moon,brush)
            }
            brush.clearShadowLayer()
            c.restore()
        }
        if (code == 45 || code == 48) {
            brush.shader = cloud
            repeat(4) { i ->
                val u = sin(t+i)*12
                c.drawRoundRect(u-47,i*19f-33,u+47,i*19f-23,5f,5f,brush)
            }
            brush.shader = null
        } else if (code > 0) {
            if (code >= 51) {
                val ice = code == 56 || code == 57 || code == 66 || code == 67 || code == 96 || code == 99
                val drift = when {
                    !moving -> 0f
                    snow(code) -> (1-cos(t*.62831855f))*19*(wind/4).coerceIn(-1f,1f) - tilt*26f
                    else -> breeze().coerceIn(-180f,180f)*.18f
                }
                val amount = if (mmPerHour == null) 12 else
                    (particleCount() * 12f / (if (snow(code)) 380 else 60)).roundToInt().coerceIn(0,20)
                repeat(if (moving) amount else 3) { i ->
                    val phase = (t*(if (snow(code)) .6f + .1f*(i%3) else 1.65f) + i*.371f) % 1f
                    val u = if (moving) (i*37%85)-46f + drift*phase*phase + 2*sin(6*phase+i) else (i-1)*26f
                    val v = if (moving) 15.45f+58.18f*phase else if (i==1) 47f else 37f
                    val opacity = if (moving) minOf(1f,(1-phase)*5,phase*9) else 1f
                    brush.color = Color.argb((opacity*255).toInt(),231,246,255)
                    brush.strokeWidth = if (moving) 2.4f else 3.5f
                    when {
                        snow(code) && !moving -> flake(c,u,v,7f,1.57f)
                        snow(code) && i%3==0 -> flake(c,u,v,5f,i+phase*2)
                        snow(code) -> c.drawCircle(u,v,2.1f,brush)
                        ice -> c.drawCircle(u,v,4f,brush)
                        else -> c.drawLine(u,v-6,u+drift*.22f,v+6,brush)
                    }
                }
            }
            brush.color = Color.WHITE
            brush.color = 0xffc7dcf8.toInt()
            brush.setShadowLayer(7f,0f,5f,0x66081932)
            c.drawPath(cloudPath,brush)
            brush.clearShadowLayer()
            brush.shader = cloud
            c.drawPath(cloudPath,brush)
            brush.shader = null
            if (code >= 95) {
                brush.color = if (moving && t % 4 < .25f) Color.WHITE else 0xffffca59.toInt()
                c.drawPath(bolt,brush)
            }
        }
        c.restore()
    }
    private companion object {
        val RandomHolder = Random()
    }
}
