package app.lawnchair

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeatherTest {
    private fun Any.field(key: String) = javaClass.getDeclaredField(key).apply { isAccessible = true }

    @Test fun render() {
        val dir = File("render").apply { mkdirs() }
        val wallpaper = checkNotNull(BitmapFactory.decodeFile("fixtures/mountains.jpg"))
        val view = AeWeatherView(RuntimeEnvironment.getApplication())
        fun set(key: String, value: Any) = view.field(key).set(view, value)
        fun exact(n: Int) = View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY)
        view.measure(exact(900),exact(781))
        view.layout(0,0,900,781)
        set("clockText","16:28")
        set("dateText","Понедельник, 28 декабря")
        set("city","Новосибирск")
        set("tempText","−14°")
        set("detail","Снег  ·  По ощущениям −19°")
        set("weather",73)
        set("wind",4f)
        set("animate",true)
        set("hourly", listOf(-14,-15,-16,-16,-17).mapIndexed { i,t ->
            AeHour(0,t,listOf(73,73,3,2,2)[i],i<3) to "${17+i}:00"
        })
        val glass = view.field("glass").get(view)!!
        val update = glass.javaClass.getDeclaredMethod("update", Bitmap::class.java).apply { isAccessible = true }
        fun render(name: String): Bitmap {
            val result = wallpaper.copy(Bitmap.Config.ARGB_8888,true)
            view.draw(Canvas(result))
            File(dir,"$name.png").outputStream().use { result.compress(Bitmap.CompressFormat.PNG,100,it) }
            return result
        }
        update.invoke(glass,AeGlassState.blur(wallpaper))
        val current = render("glass")
        val frames = File("frames").apply { mkdirs() }
        set("gust",6f)
        for (i in 0 until 300) {
            set("elapsed",i/30f)
            val frame = wallpaper.copy(Bitmap.Config.ARGB_8888,true)
            view.draw(Canvas(frame))
            File(frames,"%03d.jpg".format(i)).outputStream().use {
                frame.compress(Bitmap.CompressFormat.JPEG,96,it)
            }
            frame.recycle()
        }
        set("elapsed",0f)
        set("shade",0)
        val clear = render("zero")
        set("shade",40)
        AeGlassState.status = "Матовое стекло · Нет связи с Shizuku"
        update.invoke(glass,null as Any?)
        val matte = render("matte")
        check(matte.getPixel(320,555) != current.getPixel(320,555))
        val reference = checkNotNull(BitmapFactory.decodeFile("fixtures/reference.png"))
        val report = File(dir,"metrics.txt")
        for (x in listOf(120,320,480,600,740)) {
            val y = 555
            report.appendText("x=$x y=$y zero=%08x glass=%08x reference=%08x\n".format(
                clear.getPixel(x,y),current.getPixel(x,y),reference.getPixel(x,y)))
        }
        check(clear.getPixel(320,555) != current.getPixel(320,555))
        var error = 0L
        var samples = 0
        for (y in listOf(396, 420, 523, 555, 610, 735)) {
            for (x in 110..785) {
                if (y == 420 && x !in 245..500) continue
                if (y == 523 && x < 245) continue
                val a = current.getPixel(x,y)
                val b = reference.getPixel(x,y)
                for (offset in listOf(0,8,16)) {
                    error += kotlin.math.abs(((a shr offset) and 255) - ((b shr offset) and 255))
                    samples++
                }
            }
        }
        val mean = error.toDouble()/samples
        report.appendText("Mean RGB error on background strips = $mean over $samples channels\n")
        update.invoke(glass,AeGlassState.blur(wallpaper))
        for ((i,code) in listOf(0,2,3,45,51,63,82,73,75,95,99,67).withIndex()) {
            set("clockText","%02d:%02d".format(i*2, i*5))
            set("day",i%2==0)
            set("weather",code)
            set("elapsed",i*.55f)
            set("tilt",if (i%2==0) -.8f else .8f)
            render("scene-$code")
        }
        check(mean < 3.0) { "Background differs from video by $mean levels per channel" }
    }
}
