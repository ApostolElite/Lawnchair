package app.lawnchair

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.lifecycle.lifecycleScope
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
    private var glass: Bitmap? = null
    fun weatherFrame(): Bitmap? = glass?.takeIf { _ ->
        val current = frame ?: return null
        root.width == current.width * 2 && root.height == current.height * 2 &&
            manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) == wallpaperId
    }

    private var fade: ValueAnimator? = null
    private val startFade = Runnable { fade?.start() }
    private val auto = WallpaperLayer(launcher)
    private var refresh: Job? = null
    private var setupJob: Job? = null

    fun prepare() {
        // Only Home transitions may use a disk cache. Glass requires a successful live read.
        AeGlassState.status = "Проверяем доступ к обоям…"
        setupJob = launcher.lifecycleScope.launch {
            val id = manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
            if (id >= 0) {
                wallpaperId = id
                frame = withContext(Dispatchers.IO) { auto.load(id) }
            }
        }
    }

    private fun matte(reason: String) {
        glass = null
        AeGlassState.status = "Матовое стекло · $reason"
        Log.i(TAG, AeGlassState.status)
    }

    fun onResume() {
        refresh?.cancel()
        refresh = launcher.lifecycleScope.launch {
            setupJob?.join()
            delay(900)
            var attempts = 0
            while (isActive) {
                if (!canRefresh()) {
                    delay(1500)
                    continue
                }
                val width = root.width
                val height = root.height
                val previous = frame
                val previousId = wallpaperId
                val next = withContext(Dispatchers.IO) {
                    auto.capture(manager, width, height, previousId, previous)
                }
                if (!canRefresh()) {
                    delay(1500)
                    continue
                }
                if (next == null) {
                    matte(auto.failure)
                } else if (root.width != width || root.height != height ||
                    manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) != next.first
                ) {
                    matte("Обои изменились")
                } else {
                    val blurred = withContext(Dispatchers.Default) { AeGlassState.blur(next.second) }
                    wallpaperId = next.first
                    frame = next.second
                    glass = blurred
                    AeGlassState.status = "Стекло · слой обоев получен через Shizuku"
                    Log.i(TAG, AeGlassState.status)
                    if (auto.shouldSave) withContext(Dispatchers.IO) { auto.save(next.first, next.second) }
                }
                if (glass != null) attempts = 0
                delay(if (glass == null && attempts++ < 2) 3500L else 60_000L)
            }
        }
    }

    private fun canRefresh() =
        launcher.hasWindowFocus() && root.display?.displayId == Display.DEFAULT_DISPLAY &&
            root.alpha == 1f && fade == null &&
            launcher.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
            launcher.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true

    fun showWhileResuming() {
        val bitmap = frame ?: return
        if (root.background != null || !ValueAnimator.areAnimatorsEnabled()) return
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
    }

    private companion object {
        const val TAG = "HomeWallpaperFrame"
    }
}
