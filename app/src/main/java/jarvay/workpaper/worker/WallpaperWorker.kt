package jarvay.workpaper.worker

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.datastore.preferences.core.MutablePreferences
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.blankj.utilcode.util.LogUtils
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.preferences.RunningPreferencesKeys
import jarvay.workpaper.data.preferences.RunningPreferencesRepository
import jarvay.workpaper.data.preferences.SettingsPreferences
import jarvay.workpaper.data.preferences.SettingsPreferencesRepository
import jarvay.workpaper.data.wallpaper.Wallpaper
import jarvay.workpaper.data.wallpaper.WallpaperType
import jarvay.workpaper.others.audioManager
import jarvay.workpaper.others.bitmapFromContentUri
import jarvay.workpaper.others.getWallpaperSize
import jarvay.workpaper.others.scaleFixedRatio
import jarvay.workpaper.receiver.NotificationReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Calendar
import javax.inject.Inject

@HiltWorker
class WallpaperWorker @AssistedInject constructor(
    @Assisted val context: Context,
    @Assisted params: WorkerParameters,
) : CoroutineWorker(context, params) {
    @Inject
    lateinit var workpaper: Workpaper

    @Inject
    lateinit var runningPreferencesRepository: RunningPreferencesRepository

    @Inject
    lateinit var settingPreferencesRepository: SettingsPreferencesRepository

    private suspend fun setImageWallpaper(
        wallpaper: Wallpaper,
        settings: SettingsPreferences
    ): Boolean {
        if (context.audioManager().isMusicActive && settings.disableWhenPlayingAudio) {
            return false
        }

        val lastWallpaper =
            runningPreferencesRepository.runningPreferencesFlow.first().lastWallpaper
        if (lastWallpaper == wallpaper.contentUri && !settings.useLiveWallpaper) return false

        val wallpaperUri = wallpaper.contentUri.toUri()
        val wallpaperSize = getWallpaperSize(applicationContext)

        var bitmap = bitmapFromContentUri(
            wallpaperUri,
            applicationContext,
            maxWidth = wallpaperSize.width,
            maxHeight = wallpaperSize.height
        )

        bitmap?.let {
            bitmap = it.scaleFixedRatio(
                targetWidth = wallpaperSize.width,
                targetHeight = wallpaperSize.height,
                useMin = !settings.useLiveWallpaper,
            )

            val wallpaperManager = WallpaperManager.getInstance(applicationContext)
            if (!settings.useLiveWallpaper) {
                bitmap = workpaper.handleBitmapStyle(bitmap)

                if (!settings.alsoSetLockWallpaper) {
                    wallpaperManager.setBitmap(bitmap, null, false, WallpaperManager.FLAG_SYSTEM)
                } else {
                    wallpaperManager.setBitmap(bitmap)
                }
            } else {
                workpaper.imageUri.value = wallpaper.contentUri
                // Keep image/video URIs mutually exclusive so the engine always
                // knows which one is current.
                workpaper.videoUri.value = null
            }
        }

        return true
    }

    private suspend fun setVideoWallpaper(wallpaper: Wallpaper) {
        val currentContentUri =
            runningPreferencesRepository.runningPreferencesFlow.first().currentVideoContentUri
        if (wallpaper.contentUri == currentContentUri) {
            return
        }

        runningPreferencesRepository.update(
            RunningPreferencesKeys.CURRENT_VIDEO_CONTENT_URI,
            wallpaper.contentUri
        )

        // Keep image/video URIs mutually exclusive so the engine always knows
        // which one is current.
        workpaper.imageUri.value = null
        workpaper.videoUri.value = wallpaper.contentUri
    }

    private fun sendNotification() {
        val intent = Intent(context, NotificationReceiver::class.java)
        intent.setAction(NotificationReceiver.ACTION_NOTIFICATION_UPDATE)
        context.sendBroadcast(intent)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!workpaper.isRunning()) return@withContext Result.success()
        if (!workpaper.restoreCurrentRuleIfNeeded()) {
            LogUtils.w("Current rule is null")
            return@withContext Result.success()
        }

        val settings = settingPreferencesRepository.settingsPreferencesFlow.first()
        val ruleWithRelation = workpaper.currentRuleWithRelation.first()
            ?: return@withContext Result.success()
        val nextWallpaper = workpaper.getNextWallpaper()
        if (nextWallpaper == null) {
            // All-video album (non-live-wallpaper mode) or generation failed:
            // reschedule the repeat alarm to keep the timing chain alive.
            val rule = ruleWithRelation.rule
            if (rule.changeByTiming) {
                workpaper.scheduleRepeatAlarm(rule)
            }
            return@withContext Result.success()
        }

        val success: Boolean
        when (nextWallpaper.wallpaper.type) {
            WallpaperType.IMAGE -> {
                runningPreferencesRepository.update(
                    RunningPreferencesKeys.CURRENT_VIDEO_CONTENT_URI,
                    ""
                )
                success = setImageWallpaper(
                    wallpaper = nextWallpaper.wallpaper,
                    settings = settings
                )
            }

            WallpaperType.VIDEO -> {
                success = if (settings.useLiveWallpaper) {
                    setVideoWallpaper(wallpaper = nextWallpaper.wallpaper)
                    true
                } else false
            }
        }

        val rule = ruleWithRelation.rule
        if (!success) {
            if (rule.changeByTiming) {
                workpaper.scheduleRepeatAlarm(rule)
            }
            return@withContext Result.success()
        }

        runningPreferencesRepository.update {
            it[RunningPreferencesKeys.LAST_INDEX] = nextWallpaper.index
            it[RunningPreferencesKeys.LAST_WALLPAPER] = nextWallpaper.wallpaper.contentUri
        }

        workpaper.generateNextWallpaper()?.let {
            workpaper.setNextWallpaper(it)
        }

        if (!nextWallpaper.isManual && rule.changeByTiming) {
            val calendar = Calendar.getInstance()
            calendar.add(Calendar.MINUTE, rule.interval)
            workpaper.nextWallpaperTime = calendar.timeInMillis
            workpaper.scheduleRepeatAlarm(rule)
        } else if (!rule.changeByTiming) {
            workpaper.nextWallpaperTime = 0
        }

        if (settings.enableNotification) {
            sendNotification()
        }

        Result.success()
    }
}
