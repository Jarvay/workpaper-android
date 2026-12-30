package jarvay.workpaper.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory.Options
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.service.wallpaper.WallpaperService
import android.util.Size
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.SurfaceHolder
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.common.util.UnstableApi
import com.blankj.utilcode.util.LogUtils
import dagger.hilt.android.AndroidEntryPoint
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.preferences.DEFAULT_SETTINGS
import jarvay.workpaper.data.preferences.SettingsPreferences
import jarvay.workpaper.data.wallpaper.WallpaperType
import jarvay.workpaper.others.GestureEvent
import jarvay.workpaper.others.LOG_TAG
import jarvay.workpaper.others.bitmapFromContentUri
import jarvay.workpaper.others.centerCrop
import jarvay.workpaper.others.scaleFixedRatio
import jarvay.workpaper.others.wechatIntent
import jarvay.workpaper.receiver.WallpaperReceiver
import jarvay.workpaper.wallpaper.WallpaperRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds


@AndroidEntryPoint
class LiveWallpaperService : WallpaperService(), LifecycleOwner {
    @Inject
    lateinit var workpaper: Workpaper
    private var prevImageUri: String? = null
    private var surfaceSize = Size(0, 0)
    override val lifecycle: Lifecycle
        field = LifecycleRegistry(this)


    override fun onCreate() {
        super.onCreate()
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    @OptIn(UnstableApi::class)
    override fun onCreateEngine(): Engine {
        return LiveWallpaperEngine()
    }

    override fun onDestroy() {
        super.onDestroy()
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }

    @UnstableApi
    inner class LiveWallpaperEngine : Engine(), LifecycleOwner {
        override val lifecycle: Lifecycle
            field = LifecycleRegistry(this)
        private var surfaceView: GLWallpaperSurfaceView? = null
        private var renderer: WallpaperRenderer? = null
        private val player: MediaPlayer = MediaPlayer()
        private var resetOnScreenOff = false
        private var doubleTapEvent: GestureEvent = GestureEvent.NONE
        private var isScreenOn = true
        private var settings: SettingsPreferences = DEFAULT_SETTINGS

        private var currentBitmap: Bitmap? = null
        private var nextBitmap: Bitmap? = null

        // Wallpaper URIs already applied to this engine, used to skip redundant
        // re-application when the surface is (re)created.
        private var appliedImageUri: String? = null
        private var appliedVideoUri: String? = null

        // Engine-owned scope: launches collectors immediately (the engine's
        // LifecycleRegistry only ever receives CREATE/DESTROY, never STARTED) and
        // is cancelled in onDestroy to avoid leaking the bare MainScope.
        private val engineScope =
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        init {
            setTouchEventsEnabled(true)
        }

        private val screenStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null || context == null) return

                if (intent.action == Intent.ACTION_SCREEN_ON) {
                    isScreenOn = true
                    if (renderer?.wallpaperType == WallpaperType.VIDEO) {
                        onVideoVisibleChanged(isVisible)
                    }
                }
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    isScreenOn = false
                    onVideoVisibleChanged(visible = false)
                    try {
                        if (resetOnScreenOff) {
                            player.seekTo(0)
                        }
                    } catch (e: IllegalStateException) {
                        LogUtils.e(LOG_TAG, "Failed to handle screen off", e)
                    }
                }
            }
        }

        private val gestureListener = object : GestureDetector.SimpleOnGestureListener() {
            @RequiresApi(Build.VERSION_CODES.P)
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val result = super.onDoubleTap(e)

                when (doubleTapEvent) {
                    GestureEvent.NONE -> {

                    }

                    GestureEvent.CHANGE_WALLPAPER -> {
                        val intent =
                            Intent(this@LiveWallpaperService, WallpaperReceiver::class.java)
                        sendBroadcast(intent)
                    }

                    GestureEvent.LOCK_SCREEN -> {
                        LockAccessibilityService.lockScreen()
                    }

                    GestureEvent.OPEN_WECHAT -> {
                        startActivity(wechatIntent())
                    }

                    GestureEvent.OPEN_WECHAT_SCAN -> {
                        startActivity(wechatIntent(toScan = true))
                    }

                    GestureEvent.OPEN_ALIPAY_SCAN -> {
                        val uri = "alipayqr://platformapi/startapp?saId=10000007".toUri()
                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(intent)
                    }
                }

                return result
            }
        }
        private val gestureDetector = GestureDetector(this@LiveWallpaperService, gestureListener)

        init {
            player.apply {
                setVolume(0f, 0f)
                isLooping = true
            }
            engineScope.launch {
                workpaper.settingsPreferencesRepository.settingsPreferencesFlow.collect {
                    settings = it
                    resetOnScreenOff = it.videoResetProgressOnScreenOff
                    doubleTapEvent = try {
                        GestureEvent.valueOf(it.doubleTapEvent)
                    } catch (_: Exception) {
                        GestureEvent.NONE
                    }
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)

            val intentFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            ContextCompat.registerReceiver(
                this@LiveWallpaperService,
                screenStateReceiver,
                intentFilter,
                ContextCompat.RECEIVER_EXPORTED
            )

            engineScope.launch {
                workpaper.imageUri.distinctUntilChanged { old, new -> old == new }.collect {
                    if (it == null) return@collect
                    LogUtils.i(LOG_TAG, "On image uri", it)

                    withContext(Dispatchers.IO) {
                        setImageBitmap(it.toUri())
                    }
                }
            }
            engineScope.launch {
                workpaper.videoUri.distinctUntilChanged { old, new -> old == new }.collect {
                    if (it == null) return@collect
                    LogUtils.i(LOG_TAG, "On video uri", it)

                    changeVideoSource(it.toUri())
                }
            }

            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        override fun onDestroy() {
            super.onDestroy()
            engineScope.cancel()
            currentBitmap?.recycle()
            nextBitmap?.recycle()
            currentBitmap = null
            nextBitmap = null

            try {
                player.release()
            } catch (e: Exception) {
                LogUtils.e(LOG_TAG, "Failed to release player", e)
            }

            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            destroyRendererOnGlThread()
            unregisterReceiver(screenStateReceiver)
        }

        override fun onTouchEvent(event: MotionEvent?) {
            super.onTouchEvent(event)
            if (event == null) return
            gestureDetector.onTouchEvent(event)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)

            if (renderer == null) return

            when (renderer!!.wallpaperType) {
                WallpaperType.IMAGE -> {
                    onImageVisibleChanged()
                }

                WallpaperType.VIDEO -> {
                    onVideoVisibleChanged(visible)
                }
            }
        }

        private fun onImageVisibleChanged() {
            if (renderer == null) return
        }

        private fun onVideoVisibleChanged(visible: Boolean) {
            val active = visible && isScreenOn
            try {
                if (active) {
                    if (!player.isPlaying) player.start()
                } else {
                    if (player.isPlaying) player.pause()
                }
            } catch (e: IllegalStateException) {
                LogUtils.e(LOG_TAG, "Failed to change player state", e)
            }
            // Avoid 60fps GL redraws while the wallpaper is hidden or the screen is off.
            renderer?.setRenderingActive(active)
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            initSurfaceView()
            applyCurrentWallpaper()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder?) {
            super.onSurfaceDestroyed(holder)
            stopVideo()
            destroySurfaceView()
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int
        ) {
            super.onOffsetsChanged(
                xOffset, yOffset, xOffsetStep, yOffsetStep, xPixelOffset, yPixelOffset
            )
            if (renderer?.wallpaperType != WallpaperType.IMAGE ||
                !settings.wallpaperScrollable
            ) return

            renderer?.imageRenderer?.updateOffset(xOffset)
            surfaceView?.requestRender()
        }

        private suspend fun setImageBitmap(uri: Uri) {
            if (!surfaceHolder.surface.isValid) return

            renderer?.updateWallpaperType(WallpaperType.IMAGE)
            stopVideo()

            var newBitmap = loadBitmap(uri) ?: return
            newBitmap = workpaper.handleBitmapStyle(newBitmap)

            if (!settings.imageTransition) {
                currentBitmap?.recycle()
                currentBitmap = newBitmap
                renderer?.imageRenderer?.setBitmap(newBitmap)
                surfaceView?.requestRender()
                prevImageUri = uri.toString()
                appliedImageUri = uri.toString()
                appliedVideoUri = null
                return
            }

            val prevBitmap = currentBitmap ?: newBitmap
            nextBitmap = newBitmap
            prevImageUri = uri.toString()
            appliedImageUri = uri.toString()
            appliedVideoUri = null

            // The current texture already holds prevBitmap; re-uploading it
            // would copy the whole bitmap to the GPU again on every transition.
            if (currentBitmap == null) {
                renderer?.imageRenderer?.setBitmap(prevBitmap)
            }
            renderer?.imageRenderer?.setBitmap(nextBitmap!!, isNext = true)

            renderer?.imageRenderer?.startTransition()
            surfaceView?.requestRender()

            engineScope.launch {
                val transitionSteps = 20
                for (i in 0..transitionSteps) {
                    val alpha = i.toFloat() / transitionSteps
                    renderer?.imageRenderer?.updateTransitionAlpha(alpha)
                    surfaceView?.requestRender()
                    delay(15.milliseconds)
                }

                currentBitmap?.recycle()
                currentBitmap = nextBitmap
                nextBitmap = null
            }
        }

        private fun loadBitmap(uri: Uri?, options: Options = Options()): Bitmap? {
            if (uri == null) return null

            val originBitmap = bitmapFromContentUri(uri, this@LiveWallpaperService, options)
                ?: return null

            return if (surfaceSize.width > 0 && surfaceSize.height > 0) {
                originBitmap.scaleFixedRatio(
                    targetWidth = surfaceSize.width,
                    targetHeight = surfaceSize.height,
                    useMin = false
                ).let {
                    if (!settings.wallpaperScrollable) {
                        it.centerCrop(
                            targetWidth = surfaceSize.width,
                            targetHeight = surfaceSize.height
                        )
                    } else {
                        it
                    }
                }.also {
                    if (it != originBitmap) {
                        originBitmap.recycle()
                    }
                }
            } else {
                originBitmap
            }
        }

        private fun initSurfaceView() {
            if (surfaceView != null) return

            surfaceView = GLWallpaperSurfaceView(this@LiveWallpaperService)

            renderer = renderer ?: WallpaperRenderer(surfaceView!!)

            if (surfaceSize.width == 0) {
                engineScope.launch {
                    renderer!!.surfaceSize.collect {
                        if (it.width > 0) {
                            surfaceSize = Size(it.width, it.height)
                        }
                    }
                }
            }

            val width = surfaceHolder.surfaceFrame.width()
            val height = surfaceHolder.surfaceFrame.height()
            renderer!!.videoRenderer.setScreenSize(width, height)

            surfaceView!!.setEGLContextClientVersion(2)
            surfaceView!!.apply {
                setRenderer(renderer)
                preserveEGLContextOnPause = true
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
        }

        // GL objects must be deleted on the thread holding the current EGL
        // context; calling glDelete* from the main thread is a no-op and leaks
        // textures/programs/buffers until the context itself is destroyed.
        private fun destroyRendererOnGlThread() {
            val r = renderer ?: return
            val view = surfaceView
            if (view == null) {
                r.destroy()
                return
            }
            val latch = CountDownLatch(1)
            view.queueEvent {
                try {
                    r.destroy()
                } finally {
                    latch.countDown()
                }
            }
            try {
                if (!latch.await(1, TimeUnit.SECONDS)) {
                    LogUtils.w(LOG_TAG, "Timed out waiting for GL renderer destroy")
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        private fun destroySurfaceView() {
            destroyRendererOnGlThread()
            surfaceView?.detach()
            surfaceView = null
            renderer = null
            appliedImageUri = null
            appliedVideoUri = null
        }

        // Re-apply the current wallpaper once the surface is ready. A freshly
        // created engine (e.g. preview -> home) can miss the first StateFlow
        // emission of imageUri/videoUri because it fires before the surface is
        // valid; reading the current values here guarantees the wallpaper shows.
        private fun applyCurrentWallpaper() {
            val image = workpaper.imageUri.value
            val video = workpaper.videoUri.value
            if (image != null && image != appliedImageUri) {
                engineScope.launch {
                    withContext(Dispatchers.IO) { setImageBitmap(image.toUri()) }
                }
            } else if (video != null && video != appliedVideoUri) {
                changeVideoSource(video.toUri())
            }
        }

        private fun changeVideoSource(uri: Uri) {
            LogUtils.i(
                LOG_TAG,
                "fun changeVideoSource",
                "isVisible=$isVisible, isScreenOn=$isScreenOn"
            )

            if (renderer == null) return

            renderer!!.videoRenderer.setSourcePlayer(player)
            renderer!!.updateWallpaperType(WallpaperType.VIDEO)
            renderer!!.setRenderingActive(isVisible && isScreenOn)

            updateVideoInfo(uri)

            player.apply {
                reset()
                setVolume(0f, 0f)
                isLooping = true
                setDataSource(this@LiveWallpaperService, uri)
                setOnErrorListener { _, what, extra ->
                    LogUtils.e(LOG_TAG, "MediaPlayer error: what=$what, extra=$extra")
                    true
                }
                setOnPreparedListener {
                    if (isVisible && isScreenOn) {
                        it.start()
                        LogUtils.i(
                            LOG_TAG,
                            "isVisible=$isVisible, isScreenOn=$isScreenOn",
                            "player started"
                        )
                    } else {
                        LogUtils.i(
                            LOG_TAG,
                            "isVisible=$isVisible, isScreenOn=$isScreenOn",
                            "player not start"
                        )
                    }
                }

                prepareAsync()
            }

            prevImageUri = null
            appliedVideoUri = uri.toString()
            appliedImageUri = null
        }

        private fun stopVideo() {
            player.apply {
                if (isPlaying) {
                    stop()
                    LogUtils.i(LOG_TAG, "player stopped")
                }
            }
        }

        private fun updateVideoInfo(uri: Uri) {
            if (renderer == null) return

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this@LiveWallpaperService, uri)
                val rotation = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                )?.toIntOrNull() ?: 0
                val width = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                )?.toIntOrNull() ?: 0
                val height = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                )?.toIntOrNull() ?: 0
                renderer!!.videoRenderer.setVideoSizeAndRotation(
                    width = width, height = height, rotation = rotation
                )
            } finally {
                retriever.release()
            }
        }

        inner class GLWallpaperSurfaceView(
            context: Context
        ) : GLSurfaceView(context) {
            override fun getHolder(): SurfaceHolder {
                return surfaceHolder
            }

            fun detach() {
                onDetachedFromWindow()
            }
        }
    }
}