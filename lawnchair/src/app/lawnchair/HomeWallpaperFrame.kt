package app.lawnchair

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import android.view.Display
import android.view.WindowInsets.Type
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Covers the gap before Wallpaper Engine presents its first frame on an app → Home return. */
@RequiresApi(35)
internal class HomeWallpaperFrame(private val launcher: LawnchairLauncher) {
    private val root = launcher.rootView
    private val manager = WallpaperManager.getInstance(launcher)
    private var wallpaperId = -1
    private var frame: Bitmap? = null
    fun weatherFrame(): Bitmap? = frame?.takeIf {
        root.width == it.width * 2 && root.height == it.height * 2 &&
            manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) == wallpaperId
    }

    private var fade: ValueAnimator? = null
    private val startFade = Runnable { fade?.start() }
    private var restoreUi: Runnable? = null
    private val auto = WallpaperLayer(launcher)
    private var refresh: Job? = null
    private var setupJob: Job? = null

    fun prepare() {
        setupJob = launcher.lifecycleScope.launch {
            try {
                val setup = withContext(Dispatchers.IO) {
                    if (manager.wallpaperInfo?.packageName != "io.wallpaperengine.weclient") return@withContext null
                    val id = manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
                    if (id < 0) return@withContext null
                    val cache = launcher.externalCacheDir
                    if (cache != null && File(cache, "prepare-wallpaper-frame").delete()) return@withContext id to null
                    val imported = cache?.let { File(it, "home-wallpaper-$id.png") }
                    val manual = if (imported?.isFile == true) loadFrame(imported, id) else null
                    (manual ?: auto.load(id) ?: loadFrame(null, id))?.let { id to it }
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

    private fun loadFrame(incoming: File?, id: Int): Bitmap? {
        val local = File(launcher.noBackupFilesDir, "home-wallpaper-$id.png")
        val source = if (incoming?.isFile == true) incoming else local
        if (!source.isFile) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, options)
        if (options.outWidth !in 1..2160 || options.outHeight !in 1..4800) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 2
        val bitmap = BitmapFactory.decodeFile(source.path, options) ?: return null
        if (source == incoming) {
            source.copyTo(local, overwrite = true)
            source.delete()
            auto.forget()
            Log.i(TAG, "Imported local Home wallpaper frame")
        }
        bitmap.prepareToDraw()
        return bitmap
    }

    // Manual fallback. The launcher never captures the screen. A local marker requests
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

    // A playlist can change without a new wallpaper ID or a colors callback.
    // Wait until Home is stable, then occasionally check again while it stays visible.
    fun onResume() {
        refresh?.cancel()
        refresh = launcher.lifecycleScope.launch {
            setupJob?.join()
            delay(1200)
            while (isActive) {
                if (canRefresh()) {
                    val width = root.width
                    val height = root.height
                    val previous = frame
                    val previousId = wallpaperId
                    val next = withContext(Dispatchers.IO) {
                        auto.capture(manager, width, height, previousId, previous)
                    }
                    if (next != null && canRefresh() && root.width == width && root.height == height &&
                        manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) == next.first
                    ) {
                        wallpaperId = next.first
                        frame = next.second
                        withContext(Dispatchers.IO) { auto.save(next.first, next.second) }
                    }
                }
                delay(60_000)
            }
        }
    }

    private fun canRefresh() =
        launcher.hasWindowFocus() && root.display?.displayId == Display.DEFAULT_DISPLAY &&
            root.alpha == 1f && fade == null && restoreUi == null &&
            launcher.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
            launcher.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true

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
        refresh?.cancel()
        refresh = null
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
