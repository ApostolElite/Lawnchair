package app.lawnchair

import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Process
import android.util.AtomicFile
import android.util.Log
import android.view.IWindowManager
import android.view.WindowManagerGlobal
import androidx.annotation.RequiresApi
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.abs
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper

/** Optional, read-only wallpaper source. Access is explicitly enabled in the Shizuku manager. */
@RequiresApi(35)
internal class WallpaperLayer(context: Context) {
    private val cache = AtomicFile(File(context.noBackupFilesDir, "home-wallpaper-current"))

    var shouldSave = false
        private set
    var failure = "Кадр обоев недоступен"
        private set

    private fun unavailable(message: String): Pair<Int, Bitmap>? {
        failure = message
        return null
    }

    fun load(id: Int): Bitmap? = synchronized(lock) {
        try {
            DataInputStream(cache.openRead()).use { input ->
                if (input.readInt() != id) return null
                BitmapFactory.decodeStream(input)?.also { it.prepareToDraw() }
            }
        } catch (_: FileNotFoundException) {
            null
        } catch (e: IOException) {
            Log.w(TAG, "Cannot read cached wallpaper", e)
            null
        }
    }

    fun save(id: Int, bitmap: Bitmap) = synchronized(lock) {
        try {
            val output = cache.startWrite()
            try {
                DataOutputStream(output).writeInt(id)
                if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 94, output)) {
                    throw IOException("Wallpaper encoding failed")
                }
                cache.finishWrite(output)
                Log.i(TAG, "Updated private wallpaper frame")
            } catch (e: Exception) {
                cache.failWrite(output)
                throw e
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot save wallpaper frame", e)
        }
    }

    fun capture(
        manager: WallpaperManager,
        width: Int,
        height: Int,
        previousId: Int,
        previous: Bitmap?,
    ): Pair<Int, Bitmap>? {
        try {
            failure = "Android не вернул слой обоев"
            if (width !in 2..2160 || height !in 2..4800) return unavailable("Недоступен размер экрана")
            if (!Shizuku.pingBinder()) return unavailable("Нет связи с Shizuku")
            if (Shizuku.getUid() != Process.SHELL_UID ||
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
            ) return unavailable("Нужен доступ Shizuku через ADB")
            val id = manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
            if (id < 0) return unavailable("Не удалось определить обои")

            // Ask WindowManager for the wallpaper layer only. Never take a display screenshot.
            val binder = WindowManagerGlobal.getWindowManagerService()?.asBinder() ?: return null
            val windowManager = IWindowManager.Stub.asInterface(ShizukuBinderWrapper(binder))
            val layer = windowManager?.screenshotWallpaper() ?: return null
            val bitmap = try {
                if (layer.width != width || layer.height != height) {
                    Log.w(TAG, "Unexpected wallpaper size ${layer.width}x${layer.height}")
                    return unavailable("Размер слоя обоев не совпадает с экраном")
                }
                val software = if (layer.config == Bitmap.Config.HARDWARE) {
                    layer.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                } else {
                    layer
                }
                try {
                    Bitmap.createScaledBitmap(software, width / 2, height / 2, true)
                } finally {
                    if (software !== layer) software.recycle()
                }
            } finally {
                layer.recycle()
            }
            val old = previous?.takeIf { previousId == id }
            val change = difference(bitmap, old)
            if (change < 0) {
                bitmap.recycle()
                return unavailable("Получен пустой кадр обоев")
            }
            shouldSave = old == null || change >= 512 * 3 * 7
            bitmap.prepareToDraw()
            return id to bitmap
        } catch (e: Exception) {
            // Permission can be revoked or the service can stop during the IPC.
            Log.w(TAG, "Wallpaper layer unavailable", e)
        } catch (e: LinkageError) {
            Log.w(TAG, "Unsupported wallpaper API", e)
        }
        return null
    }

    // Ignore blank startup buffers and small differences from animation or compression.
    private fun difference(bitmap: Bitmap, previous: Bitmap?): Int {
        val old = previous?.takeIf { it.width == bitmap.width && it.height == bitmap.height }
        var lit = 0
        var difference = 0
        for (row in 0 until 32) {
            for (column in 0 until 16) {
                val x = (2 * column + 1) * bitmap.width / 32
                val y = (2 * row + 1) * bitmap.height / 64
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) > 240 && (pixel and 0x00f8f8f8) != 0) lit++
                if (old == null) continue
                val last = old.getPixel(x, y)
                difference += abs(Color.red(pixel) - Color.red(last)) +
                    abs(Color.green(pixel) - Color.green(last)) + abs(Color.blue(pixel) - Color.blue(last))
            }
        }
        return if (lit < 16) -1 else if (old == null) Int.MAX_VALUE else difference
    }

    private companion object {
        const val TAG = "HomeWallpaperFrame"
        val lock = Any()
    }
}
