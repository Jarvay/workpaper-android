package jarvay.workpaper.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.preferences.RunningPreferencesRepository
import jarvay.workpaper.data.preferences.SettingsPreferencesRepository
import jarvay.workpaper.others.launchWithPendingResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
class GenWallpaperReceiver : BroadcastReceiver() {
    @Inject
    lateinit var workpaper: Workpaper

    @Inject
    lateinit var runningPreferencesRepository: RunningPreferencesRepository

    @Inject
    lateinit var settingsPreferencesRepository: SettingsPreferencesRepository

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null || context == null) return

        if (intent.action != ACTION_NEXT_WALLPAPER) return

        launchWithPendingResult(Dispatchers.IO) {
            // After process death the in-memory rule is lost; restore it first,
            // then use the cached or generate the next wallpaper.
            workpaper.restoreCurrentRuleIfNeeded()
            val next = workpaper.generateNextWallpaper() ?: return@launchWithPendingResult
            workpaper.setNextWallpaper(next.copy(isManual = true))

            val settings = settingsPreferencesRepository.settingsPreferencesFlow.first()
            if (settings.enableNotification) {
                val notificationIntent = Intent(context, NotificationReceiver::class.java)
                notificationIntent.action = NotificationReceiver.ACTION_NOTIFICATION_UPDATE
                context.sendBroadcast(notificationIntent)
            }
        }
    }

    companion object {
        const val ACTION_NEXT_WALLPAPER = "workpaper_action_next_wallpaper"
    }
}