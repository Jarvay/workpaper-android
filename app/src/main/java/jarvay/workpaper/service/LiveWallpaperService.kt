package jarvay.workpaper.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import androidx.lifecycle.lifecycleScope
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
import jarvay.workpaper.wallpaper.DepthMapManager
import jarvay.workpaper.wallpaper.WallpaperRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds


@AndroidEntryPoint
class LiveWallpaperService : WallpaperService(), LifecycleOwner {
    @Inject
    lateinit var workpaper: Workpaper

    @Inject
    lateinit var depthMapManager: DepthMapManager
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

        private var sensorManager: SensorManager? = null
        private var rotationSensor: Sensor? = null
        private var baseRoll = 0f
        private var basePitch = 0f
        private var baseSet = false
        private var lastTiltX = 0f
        private var lastTiltY = 0f
        private var sensorRegistered = false
        private var sensorLogCounter = 0
        private val rotationMatrix = FloatArray(9)
        private val orientation = FloatArray(3)
        private val sensorEventListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (event == null || event.sensor != rotationSensor) return
                if (!settings.parallaxEnabled || !settings.useLiveWallpaper) return

                // Rotation vector (quaternion) -> rotation matrix -> Euler angles, gyro-fused for stable 3-axis attitude
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                SensorManager.getOrientation(rotationMatrix, orientation)
                val roll = orientation[2]   // left/right tilt
                val pitch = orientation[1]  // forward/backward tilt

                // Use the attitude at registration time as the baseline and take relative deltas
                if (!baseSet) {
                    baseRoll = roll
                    basePitch = pitch
                    baseSet = true
                }
                var deltaRoll = roll - baseRoll
                var deltaPitch = pitch - basePitch
                // Handle ±π wrap-around
                if (deltaRoll > Math.PI) deltaRoll -= (2 * Math.PI).toFloat()
                if (deltaRoll < -Math.PI) deltaRoll += (2 * Math.PI).toFloat()
                if (deltaPitch > Math.PI) deltaPitch -= (2 * Math.PI).toFloat()
                if (deltaPitch < -Math.PI) deltaPitch += (2 * Math.PI).toFloat()

                val alpha = 0.15f
                lastTiltX = lastTiltX * (1 - alpha) + deltaRoll * alpha
                lastTiltY = lastTiltY * (1 - alpha) + deltaPitch * alpha

                // Reference tilt threshold in radians at sensitivity 1.0 (about 52°). The user's
                // sensitivity setting scales it: higher sensitivity -> a smaller tilt reaches full parallax.
                val baseMaxTiltRad = 0.90f
                val sensitivity = settings.parallaxSensitivity.coerceIn(0.5f, 2.0f)
                val x = (lastTiltX / baseMaxTiltRad * sensitivity).coerceIn(-1f, 1f)
                val y = (-lastTiltY / baseMaxTiltRad * sensitivity).coerceIn(-1f, 1f)
                renderer?.imageRenderer?.setParallaxOffset(x, y)
                surfaceView?.requestRender()
                if (sensorLogCounter++ % 40 == 0) {
                    LogUtils.d(LOG_TAG, "parallax offset: roll=$roll pitch=$pitch -> x=$x y=$y")
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        init {
            setTouchEventsEnabled(true)

            sensorManager = this@LiveWallpaperService.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

            MainScope().launch {
                workpaper.settingsPreferencesRepository.settingsPreferencesFlow.collect {
                    settings = it
                    renderer?.imageRenderer?.setParallaxEnabled(it.parallaxEnabled)
                    updateSensorRegistration(isVisible)
                }
            }
        }

        private val screenStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null || context == null) return

                if (intent.action == Intent.ACTION_SCREEN_ON) {
                    isScreenOn = true
                }
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    isScreenOn = false
                    try {
                        if (player.isPlaying) {
                            player.pause()
                        }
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
            lifecycleScope.launch {
                workpaper.settingsPreferencesRepository.settingsPreferencesFlow.collect {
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

            MainScope().launch {
                workpaper.imageUri.distinctUntilChanged { old, new -> old == new }.collect {
                    if (it == null) return@collect
                    LogUtils.i(LOG_TAG, "On image uri", it)

                    withContext(Dispatchers.IO) {
                        setImageBitmap(it.toUri())
                        // Self-heal: prepareDepthMap is a no-op when the cache already
                        // exists (or parallax is off), so it is safe to call on every load.
                        // This regenerates stale caches (e.g. after a cache version bump).
                        workpaper.prepareDepthMap(it)
                    }
                }
            }
            MainScope().launch {
                workpaper.depthMapReady.collect { uri ->
                    if (uri == null) return@collect
                    val currentUri = workpaper.imageUri.value
                    if (currentUri != uri) return@collect
                    withContext(Dispatchers.IO) {
                        loadDepthBitmap(uri.toUri())?.let {
                            renderer?.imageRenderer?.setDepthBitmap(it)
                            renderer?.imageRenderer?.setParallaxEnabled(settings.parallaxEnabled)
                            surfaceView?.requestRender()
                        }
                    }
                }
            }
            MainScope().launch {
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
            if (sensorRegistered) {
                sensorManager?.unregisterListener(sensorEventListener)
                sensorRegistered = false
            }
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
            renderer?.destroy()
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
                    updateSensorRegistration(visible)
                }

                WallpaperType.VIDEO -> {
                    onVideoVisibleChanged(visible)
                    updateSensorRegistration(false)
                }
            }
        }

        private fun updateSensorRegistration(visible: Boolean) {
            val shouldRegister = visible && settings.parallaxEnabled &&
                    settings.useLiveWallpaper && rotationSensor != null
            if (shouldRegister && !sensorRegistered) {
                baseSet = false
                lastTiltX = 0f
                lastTiltY = 0f
                sensorManager?.registerListener(
                    sensorEventListener,
                    rotationSensor,
                    SensorManager.SENSOR_DELAY_GAME
                )
                sensorRegistered = true
            } else if (!shouldRegister && sensorRegistered) {
                sensorManager?.unregisterListener(sensorEventListener)
                sensorRegistered = false
                renderer?.imageRenderer?.setParallaxOffset(0f, 0f)
            }
        }

        private fun onImageVisibleChanged() {
            if (renderer == null) return
        }

        private fun onVideoVisibleChanged(visible: Boolean) {
            try {
                if (visible) {
                    if (!player.isPlaying) player.start()
                } else {
                    if (player.isPlaying) player.pause()
                }
            } catch (e: IllegalStateException) {
                LogUtils.e(LOG_TAG, "Failed to change player state", e)
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            initSurfaceView()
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
                loadDepthBitmap(uri)?.let { renderer?.imageRenderer?.setDepthBitmap(it) }
                surfaceView?.requestRender()
                prevImageUri = uri.toString()
                return
            }

            val prevBitmap = currentBitmap ?: newBitmap
            nextBitmap = newBitmap

            // prev slot uses the previous image's depth map, next slot uses the new image's depth map
            val prevUri = prevImageUri?.toUri()
            loadDepthBitmap(prevUri)?.let { renderer?.imageRenderer?.setDepthBitmap(it) }
            loadDepthBitmap(uri)?.let { renderer?.imageRenderer?.setDepthBitmap(it, isNext = true) }

            prevImageUri = uri.toString()

            renderer?.imageRenderer?.setBitmap(prevBitmap)
            renderer?.imageRenderer?.setBitmap(nextBitmap!!, isNext = true)

            renderer?.imageRenderer?.setParallaxEnabled(settings.parallaxEnabled)
            renderer?.imageRenderer?.startTransition()
            surfaceView?.requestRender()

            lifecycleScope.launch {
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

        /** Loads the depth map and applies the same crop as the image so the UVs align */
        private fun loadDepthBitmap(uri: Uri?): Bitmap? {
            if (uri == null) return null
            if (!settings.parallaxEnabled) {
                LogUtils.d(LOG_TAG, "loadDepthBitmap: parallax disabled")
                return null
            }
            val depthFile = depthMapManager.getCached(uri.toString())
            if (depthFile == null) {
                LogUtils.w(LOG_TAG, "loadDepthBitmap: no cache for $uri (depth not generated?)")
                return null
            }
            val origin = android.graphics.BitmapFactory.decodeFile(depthFile.absolutePath) ?: return null
            LogUtils.i(LOG_TAG, "loadDepthBitmap: loaded ${origin.width}x${origin.height} from ${depthFile.name}")

            return if (surfaceSize.width > 0 && surfaceSize.height > 0) {
                origin.scaleFixedRatio(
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
                    if (it !== origin) origin.recycle()
                }
            } else {
                origin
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
                lifecycleScope.launch {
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

        private fun destroySurfaceView() {
            renderer?.destroy()
            surfaceView?.detach()
            surfaceView = null
            renderer = null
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