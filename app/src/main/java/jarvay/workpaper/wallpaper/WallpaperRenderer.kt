package jarvay.workpaper.wallpaper

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Size
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import jarvay.workpaper.data.wallpaper.WallpaperType
import jarvay.workpaper.service.LiveWallpaperService
import kotlinx.coroutines.flow.MutableStateFlow
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class WallpaperRenderer @OptIn(UnstableApi::class) constructor
    (
    private val surfaceView: LiveWallpaperService.LiveWallpaperEngine.GLWallpaperSurfaceView
) : GLSurfaceView.Renderer {
    val imageRenderer = GLImageWallpaperRenderer()
    var videoRenderer = GLVideoWallpaperRenderer()
    var wallpaperType = WallpaperType.IMAGE

    val surfaceSize = MutableStateFlow(Size(0, 0))
    private var scale = 1.0f

    private var rippleStartTimeNanos = 0L
    private var rippleActive = false
    private var restoreRenderModeAfterRipple = false

    override fun onSurfaceCreated(gl10: GL10, p1: EGLConfig) {
        imageRenderer.onSurfaceCreated(gl10, p1)
        videoRenderer.onSurfaceCreated(gl10, p1)
    }

    override fun onSurfaceChanged(gl10: GL10, width: Int, height: Int) {
        surfaceSize.value = Size(width, height)
        imageRenderer.onSurfaceChanged(gl10, width, height)
        videoRenderer.onSurfaceChanged(gl10, width, height)
    }

    override fun onDrawFrame(gl10: GL10) {
        updateRippleProgress()

        if (scale != 1.0f) {
            val scaleWidth = (surfaceSize.value.width * scale).toInt()
            val scaleHeight = (surfaceSize.value.height * scale).toInt()
            val offsetX = (scaleWidth - surfaceSize.value.width) / 2
            val offsetY = (scaleHeight - surfaceSize.value.height) / 2

            GLES20.glViewport(
                -offsetX,
                -offsetY,
                scaleWidth,
                scaleHeight
            )
        }
        when (wallpaperType) {
            WallpaperType.IMAGE -> imageRenderer.onDrawFrame(gl10)
            WallpaperType.VIDEO -> videoRenderer.onDrawFrame(gl10)
        }
    }

    fun updateWallpaperType(type: WallpaperType) {
        wallpaperType = type
        surfaceView.renderMode = when {
            rippleActive -> GLSurfaceView.RENDERMODE_CONTINUOUSLY
            type == WallpaperType.IMAGE -> GLSurfaceView.RENDERMODE_WHEN_DIRTY
            else -> GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }

    fun startVisibilityRipple(strength: Float = 1f) {
        setRippleStrength(strength)
        rippleStartTimeNanos = SystemClock.elapsedRealtimeNanos()
        rippleActive = true
        restoreRenderModeAfterRipple =
            surfaceView.renderMode == GLSurfaceView.RENDERMODE_WHEN_DIRTY
        if (restoreRenderModeAfterRipple) {
            surfaceView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        imageRenderer.setRippleProgress(0f)
        videoRenderer.setRippleProgress(0f)
        surfaceView.requestRender()
    }

    fun setRippleStrength(strength: Float) {
        imageRenderer.setRippleStrength(strength)
        videoRenderer.setRippleStrength(strength)
    }

    fun cancelVisibilityRipple() {
        if (!rippleActive) return
        rippleActive = false
        imageRenderer.setRippleProgress(0f)
        videoRenderer.setRippleProgress(0f)
        restoreRenderModeIfNeeded()
        surfaceView.requestRender()
    }

    private fun updateRippleProgress() {
        if (!rippleActive) return

        val elapsedNanos = SystemClock.elapsedRealtimeNanos() - rippleStartTimeNanos
        val progress =
            (elapsedNanos.toDouble() / RIPPLE_DURATION_NANOS.toDouble()).toFloat().coerceIn(0f, 1f)
        imageRenderer.setRippleProgress(progress)
        videoRenderer.setRippleProgress(progress)

        if (progress >= 1f) {
            rippleActive = false
            restoreRenderModeIfNeeded()
            surfaceView.requestRender()
        }
    }

    private fun restoreRenderModeIfNeeded() {
        if (!restoreRenderModeAfterRipple) return
        surfaceView.renderMode = when (wallpaperType) {
            WallpaperType.IMAGE -> GLSurfaceView.RENDERMODE_WHEN_DIRTY
            WallpaperType.VIDEO -> GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        restoreRenderModeAfterRipple = false
    }

    fun destroy() {
        imageRenderer.onDestroy()
        videoRenderer.onDestroy()
    }

    companion object {
        private const val RIPPLE_DURATION_NANOS = 1150_000_000L
    }
}