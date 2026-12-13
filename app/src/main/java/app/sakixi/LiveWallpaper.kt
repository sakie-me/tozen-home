package app.sakixi

import android.app.WallpaperColors
import android.content.SharedPreferences
import android.graphics.Color
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder

/**
 * "Matching wallpaper": the theme's background colour, drawn live; repaints on theme change.
 * Always reports the same colours to Android, so Material You colours never change with the theme
 * and Android does not restart every app on each change.
 */
class LiveWallpaper : WallpaperService() {
    override fun onCreateEngine(): Engine = WallpaperEngine()

    inner class WallpaperEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
        private val prefs = getSharedPreferences("theme", MODE_PRIVATE)

        override fun onCreate(h: SurfaceHolder) { super.onCreate(h); prefs.registerOnSharedPreferenceChangeListener(this) }
        override fun onDestroy() { prefs.unregisterOnSharedPreferenceChangeListener(this); super.onDestroy() }
        /** Theme picked here or received from Tozen Phone (same prefs file). */
        override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) = draw()
        override fun onVisibilityChanged(visible: Boolean) { if (visible) draw() }
        override fun onSurfaceChanged(h: SurfaceHolder, format: Int, w: Int, height: Int) { super.onSurfaceChanged(h, format, w, height); draw() }
        override fun onSurfaceRedrawNeeded(h: SurfaceHolder) = draw()
        override fun onComputeColors(): WallpaperColors = WallpaperColors(Color.valueOf(0xFF0A0A0A.toInt()), null, null)

        private fun draw() {
            // Read the saved theme without loading it into Palette: the open home screen must still see itself as stale.
            val background = Palette.backgroundOf(Palette.savedId(this@LiveWallpaper))
            runCatching {
                val c = surfaceHolder.lockHardwareCanvas() ?: return
                try { c.drawColor(background) } finally { surfaceHolder.unlockCanvasAndPost(c) }
            }
        }
    }
}
