package jarvay.workpaper

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import dagger.hilt.android.qualifiers.ApplicationContext
import jarvay.workpaper.data.preferences.RunningPreferencesKeys
import jarvay.workpaper.data.preferences.RunningPreferencesRepository
import jarvay.workpaper.data.preferences.SettingsPreferencesRepository
import jarvay.workpaper.data.rule.RuleRepository
import jarvay.workpaper.data.rule.RuleWithRelation
import jarvay.workpaper.data.rule.RuleWithRelationToSort
import jarvay.workpaper.data.rule.WallpaperSource
import jarvay.workpaper.data.style.StyleRepository
import jarvay.workpaper.data.wallpaper.Wallpaper
import jarvay.workpaper.data.wallpaper.WallpaperType
import jarvay.workpaper.data.webWallpaperApi.WebWallpaperApi
import jarvay.workpaper.others.blur
import jarvay.workpaper.others.downloadImage
import jarvay.workpaper.others.effect
import jarvay.workpaper.others.getScreenSize
import jarvay.workpaper.others.noise
import jarvay.workpaper.others.nextRule
import jarvay.workpaper.others.prevRule
import jarvay.workpaper.receiver.RuleReceiver
import jarvay.workpaper.receiver.UpdateActionWidgetReceiver
import jarvay.workpaper.receiver.WallpaperReceiver
import jarvay.workpaper.service.LiveWallpaperService
import jarvay.workpaper.service.WorkpaperService
import jarvay.workpaper.wallpaper.DepthMapManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class AlarmType(val value: Int) {
    REPEAT(1), RULE(2)
}

data class NextWallpaper(
    var index: Int,
    var wallpaper: Wallpaper,
    var isManual: Boolean,
)

@Singleton
class Workpaper @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    @Inject
    lateinit var ruleRepository: RuleRepository

    @Inject
    lateinit var runningPreferencesRepository: RunningPreferencesRepository

    @Inject
    lateinit var settingsPreferencesRepository: SettingsPreferencesRepository

    @Inject
    lateinit var styleRepository: StyleRepository

    @Inject
    lateinit var depthMapManager: DepthMapManager

    private val scope = MainScope()

    val currentRuleId = MutableStateFlow<Long>(-1)
    val nextRuleId = MutableStateFlow<Long>(-1)

    @OptIn(ExperimentalCoroutinesApi::class)
    val currentRuleWithRelation: StateFlow<RuleWithRelation?> = currentRuleId
        .flatMapLatest { ruleId ->
            if (ruleId >= 0) ruleRepository.findRuleByIdFlow(ruleId) else flowOf(null)
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    var nextWallpaper: MutableStateFlow<NextWallpaper?> = MutableStateFlow(null)
    var nextWallpaperTime: Long = 0
    var nextRuleTime: Long = 0

    var wallpapers: List<Wallpaper> = emptyList()

    var lastWallpaperWorkerId: UUID? = null

    val imageUri = MutableStateFlow<String?>(null)
    val videoUri = MutableStateFlow<String?>(null)
    val depthMapReady = MutableStateFlow<String?>(null)

    /** Notifies the live wallpaper service to reload the depth map for the given uri */
    fun notifyDepthMapReady(contentUri: String) {
        depthMapReady.value = contentUri
    }

    val loadingAlbumIdSet = MutableStateFlow<MutableSet<Long>>(mutableSetOf())

    suspend fun restart() {
        stop()

        start()
    }

    suspend fun start() {
        val i = Intent(context, WorkpaperService::class.java)
        context.startService(i)

        runningPreferencesRepository.apply {
            update(RunningPreferencesKeys.RUNNING, true)
        }

        if (settingsPreferencesRepository.settingsPreferencesFlow.first().useLiveWallpaper) {
            context.startActivity(
                Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                    WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(
                        context, LiveWallpaperService::class.java
                    )
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    suspend fun stop() {
        currentRuleId.value = -1
        nextRuleId.value = -1

        imageUri.value = null
        videoUri.value = null

        cancelAllAlarm()

        runningPreferencesRepository.apply {
            update(RunningPreferencesKeys.LAST_INDEX, -1)
            update(RunningPreferencesKeys.LAST_WALLPAPER, "")
            update(RunningPreferencesKeys.CURRENT_VIDEO_CONTENT_URI, "")
            update(RunningPreferencesKeys.RUNNING, false)
        }

        nextWallpaper.value = null
        val i = Intent(context, UpdateActionWidgetReceiver::class.java)
        context.sendBroadcast(i)

        val intent = Intent(context, WorkpaperService::class.java)
        context.stopService(intent)
    }

    private fun cancelAllAlarm() {
        AlarmType.entries.forEach {
            cancelAlarm(it)
        }
    }

    private fun getIntent(type: AlarmType): Intent {
        val i = Intent()
        return i.apply {
            when (type) {
                AlarmType.REPEAT -> {
                    i.setClass(context, WallpaperReceiver::class.java)
                }

                AlarmType.RULE -> {
                    i.setClass(context, RuleReceiver::class.java)
                }
            }
        }
    }

    fun getPendingIntent(type: AlarmType): PendingIntent {
        return PendingIntent.getBroadcast(
            context,
            type.value,
            getIntent(type = type),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun cancelAlarm(type: AlarmType) {
        val pendingIntent = getPendingIntent(type)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()
    }

    suspend fun isRunning(
    ): Boolean {
        return runningPreferencesRepository.runningPreferencesFlow.first().running
    }

    suspend fun getNextWallpaper(): NextWallpaper? {
        return if (nextWallpaper.value == null) generateNextWallpaper() else nextWallpaper.value
    }

    fun setNextWallpaper(next: NextWallpaper) {
        if (nextWallpaper.value?.wallpaper == next.wallpaper) return
        nextWallpaper.value = next

        val intent = Intent(context, UpdateActionWidgetReceiver::class.java)
        context.sendBroadcast(intent)
    }

    suspend fun generateNextWallpaper(
        startIndex: Int? = null, isManual: Boolean = false, ruleId: Long? = null
    ): NextWallpaper? {
        val ruleWithRelation = currentRuleWithRelation.first() ?: return null
        val rule = ruleWithRelation.rule

        if (rule.wallpaperSource == WallpaperSource.WEB_API) {
            return generateNextWebWallpaper(isManual, rule.webWallpaperApi)
        }

        return generateNextAlbumWallpaper(startIndex, isManual, ruleId)
    }

    private suspend fun generateNextAlbumWallpaper(
        startIndex: Int?, isManual: Boolean, ruleId: Long?
    ): NextWallpaper? {
        val index = startIndex ?: nextWallpaper.value?.index ?: -1
        val tmpRuleId = ruleId ?: this.currentRuleId.value

        if (tmpRuleId < 0) return null

        if (wallpapers.isEmpty()) return null

        var nextIndex = nextIndex(index)
        var wallpaper = wallpapers[nextIndex]

        val useLiveWallpaper =
            settingsPreferencesRepository.settingsPreferencesFlow.first().useLiveWallpaper
        while (!useLiveWallpaper && wallpaper.type == WallpaperType.VIDEO) {
            nextIndex = nextIndex(nextIndex)
            wallpaper = wallpapers[nextIndex]
        }

        return NextWallpaper(
            index = nextIndex,
            wallpaper = wallpapers[nextIndex],
            isManual = isManual,
        )
    }

    private suspend fun generateNextWebWallpaper(
        isManual: Boolean, webWallpaperApi: WebWallpaperApi
    ): NextWallpaper? = withContext(Dispatchers.IO) {
        val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()
        if (settings.downloadOnlyOnWifi && !isWifiConnected()) {
            return@withContext nextWallpaper.value
        }

        val size = getScreenSize()
        val imageUrl = webWallpaperApi.getApi().getImageUrl(size.width, size.height)

        val uri = downloadImage(context = context, url = imageUrl) ?: return@withContext null

        val wallpaper = Wallpaper(
            contentUri = uri.toString(),
            type = WallpaperType.IMAGE,
            ratio = null,
        )

        NextWallpaper(
            index = -1,
            wallpaper = wallpaper,
            isManual = isManual,
        )
    }

    fun isWifiConnected(): Boolean {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    suspend fun getRuleToApply(): RuleWithRelation? {
        val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()
        val forcedRule = ruleRepository.findRuleById(settings.forcedUsedRuleId)

        val list = ruleRepository.allRules.first()

        val prevRule = if (forcedRule != null) {
            RuleWithRelationToSort(
                ruleWithRelation = forcedRule,
                sortValue = 0,
                day = 0
            )
        } else {
            prevRule(list)
        }

        return if (prevRule != null && settings.startWithPrevRule) {
            prevRule.ruleWithRelation
        } else {
            nextRule(list)?.ruleWithRelation
        }
    }

    suspend fun shouldBlockStartForWifi(): Boolean {
        val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()
        if (!settings.downloadOnlyOnWifi) return false

        val ruleToApply = getRuleToApply() ?: return false
        if (ruleToApply.rule.wallpaperSource != WallpaperSource.WEB_API) return false

        return !isWifiConnected()
    }

    /**
     * Pre-generates the depth map for the given wallpaper (used by parallax wallpapers).
     * Runs only when parallax is enabled, live wallpaper mode is on, the type is image, and the model is available.
     */
    suspend fun prepareDepthMap(contentUri: String) = withContext(Dispatchers.IO) {
        val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()
        if (!depthMapManager.shouldGenerate(
                isParallaxEnabled = settings.parallaxEnabled,
                isLive = settings.useLiveWallpaper,
                isImage = true
            )
        ) return@withContext
        // Notify the live wallpaper service to reload the depth texture after generation; notify even when cached (the service may have just been recreated)
        if (depthMapManager.getCached(contentUri) == null) {
            depthMapManager.generate(contentUri)
        }
        notifyDepthMapReady(contentUri)
    }

    suspend fun handleBitmapStyle(bitmap: Bitmap): Bitmap {
        var result = bitmap.copy(Bitmap.Config.ARGB_8888, true)

        val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()

        val defaultStyle = styleRepository.findById(settings.defaultStyleId)
        val ruleWithRelation = currentRuleWithRelation.first() ?: return result

        if (!ruleWithRelation.rule.noStyle) {
            val style = defaultStyle ?: ruleWithRelation.style
            style?.let {
                if (style.blurRadius > 0) {
                    result = result.blur(style.blurRadius)
                }
                if (style.noisePercent > 0) {
                    result = result.noise(style.noisePercent)
                }
                result = result.effect(
                    brightness = style.brightness,
                    contrast = style.contrast,
                    saturation = style.saturation
                )
            }
        }

        return result
    }

    private suspend fun nextIndex(currentIndex: Int): Int {
        val ruleWithRelation = currentRuleWithRelation.first()

        if (currentIndex + 1 >= wallpapers.size) {
            if (ruleWithRelation?.rule?.random == true) {
                wallpapers = wallpapers.shuffled()
            }
            return 0
        } else {
            return currentIndex + 1
        }
    }
}