package app.lawnchair

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.*

/** Three depth planes and periodic gusts from the Snow-Wind design. */
internal class AeSnow {
    private var seed = 745
    private fun random(): Float {
        seed = seed * 1664525 + 1013904223
        return (seed.toLong() and 0xffffffffL) / 4294967296f
    }

    private class Flake(val z: Int, val x: Float, val y: Float, val r: Float,
                        val phase: Float, val cycles: Int, val opacity: Float)

    private val flakes = Array(900) { i ->
        val z = when (i % 380) {
            in 0..214 -> 0
            in 215..349 -> 1
            else -> 2
        }
        val radius = when (z) { 0 -> .65f; 1 -> 1.35f; else -> 2.4f }
        val alpha = when (z) { 0 -> .54f; 1 -> .8f; else -> .65f }
        Flake(z,random()*960,random()*1180,radius*(.7f+random()),random()*6.28f,
            2+(3*random()).toInt(),alpha*(.5f+.5f*random()))
    }

    fun draw(c: Canvas, paint: Paint, seconds: Float, count: Int, wind: Float, gust: Float,
             shift: Float, lift: Float, tilt: Float) {
        val u = seconds / 10
        val tau = 6.2831855f
        val lateral = (wind / 4).coerceIn(-2.6f,2.6f)
        val amplitude = (.55f + gust*.055f).coerceAtMost(.88f)
        for (i in 0 until count.coerceAtMost(flakes.size)) {
            // Interleave depths for light snow as well as heavy snow.
            val f = flakes[(i/380*380 + i%380*137%380) % flakes.size]
            val phase = tau*u + .09f*sin(f.phase) - .11f*f.z
            val drift = u - amplitude*sin(phase)/tau + .07f*sin(2*phase)/tau
            val wobble = f.phase + f.cycles*phase
            val dx = 960*drift*lateral*(if (f.z==2) 2 else 1)
            val x = ((f.x+dx+shift*(if (f.z==2) 2 else 1)+(6+f.z*4)*sin(wobble)+40)%960+960)%960-30
            val y = ((f.y+(1180*u+lift)*(f.z+1)+6*cos(wobble)+40)%1180+1180)%1180-30
            if (y < 0 || y > 855 || x !in -6f..906f || (x in 110f..790f && y in 440f..810f)) continue
            val a = (x-450)/325
            val b = (y-213)/175
            val alpha = f.opacity*(1-.6f*exp(-(a*a*a*a*a*a + b*b*b*b*b*b)))
            paint.color = Color.argb((255*alpha).roundToInt(),244,251,255)
            val bend = 1-cos(phase)
            val rx = f.r*.82f
            val ry = f.r*(1+.35f*bend)
            c.save()
            c.rotate(-37.24f*bend*lateral.coerceIn(-1f,1f)+tilt*40,x,y)
            c.drawOval(x-rx,y-ry,x+rx,y+ry,paint)
            c.restore()
            if (f.z > 0) {
                paint.alpha = (alpha*33).roundToInt()
                c.drawCircle(x,y,f.r*1.65f,paint)
            }
        }
    }
}
