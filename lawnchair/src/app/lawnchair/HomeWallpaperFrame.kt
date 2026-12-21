package app.lawnchair

import android.animation.ValueAnimator
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import android.view.WindowInsets.Type
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Covers the gap before Wallpaper Engine presents its first frame on an app → Home return. */
@RequiresApi(35)
internal class HomeWallpaperFrame(private val launcher: LawnchairLauncher) {
    private val root = launcher.rootView
    private val manager = WallpaperManager.getInstance(launcher)
    private var wallpaperId = -1
    private var frame: Bitmap? = null
    private var fade: ValueAnimator? = null
    private val startFade = Runnable { fade?.start() }
    private var restoreUi: Runnable? = null

    fun prepare() {
        launcher.lifecycleScope.launch {
            try {
                val setup = withContext(Dispatchers.IO) {
                    if (manager.wallpaperInfo?.packageName != "io.wallpaperengine.weclient") return@withContext null
                    val id = manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
                    if (id < 0) return@withContext null
                    val cache = launcher.externalCacheDir ?: return@withContext null
                    if (File(cache, "prepare-wallpaper-frame").delete()) return@withContext id to null
                    loadFrame(cache, id)?.let { id to it }
                } ?: return@launch
                wallpaperId = setup.first
                frame = setup.second
                if (frame == null) {
                    delay(1500)
                    exposeWallpaper()
                }
            } catch (e: IOException) {
                Log.w(TAG, "Cannot import Home wallpaper frame", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "Home wallpaper unavailable", e)
            }
        }
    }

    private fun loadFrame(cache: File, id: Int): Bitmap? {
        val incoming = File(cache, "home-wallpaper-$id.png")
        val local = File(launcher.noBackupFilesDir, incoming.name)
        val source = if (incoming.isFile) incoming else local
        if (!source.isFile) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, options)
        if (options.outWidth !in 1..2160 || options.outHeight !in 1..4800) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 2
        val bitmap = BitmapFactory.decodeFile(source.path, options) ?: return null
        if (source == incoming) {
            incoming.copyTo(local, overwrite = true)
            incoming.delete()
            Log.i(TAG, "Imported local Home wallpaper frame")
        }
        bitmap.prepareToDraw()
        return bitmap
    }

    // One-shot ADB setup. The launcher never captures the screen. A local marker requests
    // a short, unobstructed view for an on-device screencap into the app's cache.
    private fun exposeWallpaper() {
        if (!launcher.hasWindowFocus() || root.alpha != 1f) return
        val bars = launcher.window?.insetsController ?: return
        val insets = root.rootWindowInsets ?: return
        val restore = Runnable {
            root.alpha = 1f
            if (insets.isVisible(Type.statusBars())) bars.show(Type.statusBars())
            if (insets.isVisible(Type.navigationBars())) bars.show(Type.navigationBars())
            restoreUi = null
        }
        restoreUi = restore
        root.postDelayed(restore, 6000)
        root.alpha = 0f
        bars.hide(Type.systemBars())
        Log.i(TAG, "Wallpaper exposed for local setup")
    }

    fun showWhileResuming() {
        val bitmap = frame ?: return
        if (root.background != null || restoreUi != null || !ValueAnimator.areAnimatorsEnabled()) return
        if (root.width != bitmap.width * 2 || root.height != bitmap.height * 2) return
        if (manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) != wallpaperId) return

        val backdrop = BitmapDrawable(launcher.resources, bitmap).apply { setFilterBitmap(true) }
        root.background = backdrop
        fade = ValueAnimator.ofInt(255, 0).apply {
            duration = 140
            addUpdateListener { backdrop.alpha = it.animatedValue as Int }
            doOnEnd {
                if (root.background === backdrop) root.background = null
                fade = null
            }
        }
        // Animator duration scale also shortens startDelay. Wallpaper Engine needs
        // real time to produce its first buffer, regardless of animation speed.
        if (!root.postDelayed(startFade, 300L)) clear()
    }

    fun clear() {
        root.removeCallbacks(startFade)
        // end() also runs the cleanup listener if Home paused before start().
        fade?.end()
        restoreUi?.let {
            root.removeCallbacks(it)
            it.run()
        }
    }

    private companion object {
        const val TAG = "HomeWallpaperFrame"
    }
}
