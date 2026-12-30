package jarvay.workpaper

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.MutablePreferences
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import jarvay.workpaper.data.album.AlbumWithWallpapers
import jarvay.workpaper.data.preferences.RunningPreferencesKeys
import jarvay.workpaper.data.preferences.RunningPreferencesRepository
import jarvay.workpaper.data.preferences.SettingsPreferencesRepository
import jarvay.workpaper.data.rule.Rule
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
import jarvay.workpaper.worker.WallpaperWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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

    val imageUri = MutableStateFlow<String?>(null)
    val videoUri = MutableStateFlow<String?>(null)

    val loadingAlbumIdSet = MutableStateFlow<MutableSet<Long>>(mutableSetOf())

    suspend fun restart() {
        stop()

        start()
    }

    suspend fun start() {
        val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()
        val i = Intent(context, WorkpaperService::class.java)
        // Foreground only when notifications are enabled; otherwise plain
        // startService avoids the FGS "did not start in time" crash.
        if (settings.enableNotification) {
            ContextCompat.startForegroundService(context, i)
        } else {
            context.startService(i)
        }

        runningPreferencesRepository.update(RunningPreferencesKeys.RUNNING, true)

        if (settings.useLiveWallpaper) {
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
        WorkManager.getInstance(context).cancelUniqueWork(WALLPAPER_CHANGE_WORK_NAME)

        runningPreferencesRepository.update {
            it[RunningPreferencesKeys.LAST_INDEX] = -1
            it[RunningPreferencesKeys.LAST_WALLPAPER] = ""
            it[RunningPreferencesKeys.CURRENT_VIDEO_CONTENT_URI] = ""
            it[RunningPreferencesKeys.CURRENT_RULE_ID] = -1L
            it[RunningPreferencesKeys.RUNNING] = false
        }

        nextWallpaper.value = null
        val i = Intent(context, UpdateActionWidgetReceiver::class.java)
        context.sendBroadcast(i)

        val intent = Intent(context, WorkpaperService::class.java)
        context.stopService(intent)
    }

    suspend fun applyRule(ruleWithRelation: RuleWithRelation) {
        currentRuleId.value = ruleWithRelation.rule.ruleId
        wallpapers = ruleWithRelation.albums.fold<AlbumWithWallpapers, MutableList<Wallpaper>>(
            mutableListOf()
        ) { acc, album ->
            acc.addAll(album.wallpapers.map { it })
            acc
        }.apply {
            if (ruleWithRelation.rule.random) shuffle()
        }
        runningPreferencesRepository.update(
            RunningPreferencesKeys.CURRENT_RULE_ID,
            ruleWithRelation.rule.ruleId
        )
    }

    suspend fun restoreCurrentRuleIfNeeded(): Boolean {
        if (currentRuleId.value >= 0 && currentRuleWithRelation.first() != null) return true
        val persistedRuleId =
            runningPreferencesRepository.runningPreferencesFlow.first().currentRuleId
        if (persistedRuleId < 0) return false

        val ruleWithRelation = ruleRepository.findRuleById(persistedRuleId) ?: return false
        applyRule(ruleWithRelation)

        // currentRuleWithRelation is derived asynchronously via stateIn +
        // flatMapLatest; reading it right after applyRule may still yield a stale
        // null. Wait for it to settle so downstream (Worker/Receiver) does not
        // mistake it for "no rule".
        withTimeoutOrNull(FLOW_SETTLE_TIMEOUT_MS) {
            currentRuleWithRelation.first { it != null }
        }
        return true
    }

    fun enqueueWallpaperChange() {
        val request = OneTimeWorkRequestBuilder<WallpaperWorker>().build()
        WorkManager.getInstance(context)
            .beginUniqueWork(WALLPAPER_CHANGE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
            .enqueue()
    }

    fun scheduleRepeatAlarm(rule: Rule) {
        val interval = rule.interval.toLong() * 60L * 1000L
        if (interval <= 0L) return

        cancelAlarm(AlarmType.REPEAT)
        val pendingIntent = getPendingIntent(AlarmType.REPEAT)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = SystemClock.elapsedRealtime() + interval
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                pendingIntent
            )
        }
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
        val cached = nextWallpaper.value
        if (cached != null) return cached

        // When the cache is empty (e.g. a race on currentRuleWithRelation makes
        // RuleReceiver's pre-cache fail), the generated result must be written back.
        // Otherwise WallpaperWorker calls generateNextWallpaper() again after applying,
        // still computing from index=-1 and getting the same wallpaper, so the second
        // wallpaper ends up equal to the first.
        val generated = generateNextWallpaper() ?: return null
        setNextWallpaper(generated)
        return generated
    }

    fun setNextWallpaper(next: NextWallpaper) {
        val current = nextWallpaper.value
        if (current?.wallpaper == next.wallpaper && current.isManual == next.isManual) return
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
        // On a cache miss (e.g. recovery after process death), continue the
        // sequence from the persisted LAST_INDEX instead of restarting from 0.
        val index = startIndex ?: nextWallpaper.value?.index
            ?: runningPreferencesRepository.runningPreferencesFlow.first().lastIndex
        val tmpRuleId = ruleId ?: this.currentRuleId.value

        if (tmpRuleId < 0) return null

        if (wallpapers.isEmpty()) return null

        var nextIndex = nextIndex(index)
        var wallpaper = wallpapers[nextIndex]

        val useLiveWallpaper =
            settingsPreferencesRepository.settingsPreferencesFlow.first().useLiveWallpaper
        var attempts = 0
        while (!useLiveWallpaper && wallpaper.type == WallpaperType.VIDEO && attempts < wallpapers.size) {
            nextIndex = nextIndex(nextIndex)
            wallpaper = wallpapers[nextIndex]
            attempts++
        }
        if (!useLiveWallpaper && wallpaper.type == WallpaperType.VIDEO) return null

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

        val size = getScreenSize(context)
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

    suspend fun handleBitmapStyle(bitmap: Bitmap): Bitmap {
        val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()
        val ruleWithRelation = currentRuleWithRelation.first() ?: return bitmap
        if (ruleWithRelation.rule.noStyle) return bitmap

        val defaultStyle = styleRepository.findById(settings.defaultStyleId)
        val style = ruleWithRelation.style ?: defaultStyle ?: return bitmap

        val hasEffect = style.blurRadius > 0 || style.noisePercent > 0 ||
                style.brightness != 50 || style.contrast != 50 || style.saturation != 50
        if (!hasEffect) return bitmap

        // JNI reads pixels without mutating the input; only copy when the bitmap
        // cannot be read directly (e.g. immutable or hardware config).
        var result = if (bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.isMutable) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, true)
        }

        if (style.blurRadius > 0) {
            result = result.blur(style.blurRadius)
        }
        if (style.noisePercent > 0) {
            result = result.noise(style.noisePercent)
        }
        return result.effect(
            brightness = style.brightness,
            contrast = style.contrast,
            saturation = style.saturation
        )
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

    companion object {
        const val WALLPAPER_CHANGE_WORK_NAME = "wallpaper_change"
        const val FLOW_SETTLE_TIMEOUT_MS = 3_000L
    }
}