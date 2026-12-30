package jarvay.workpaper.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.blankj.utilcode.util.LogUtils
import dagger.hilt.android.AndroidEntryPoint
import jarvay.workpaper.Workpaper
import jarvay.workpaper.others.LOG_TAG
import jarvay.workpaper.others.launchWithPendingResult
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

@AndroidEntryPoint
class WallpaperReceiver : BroadcastReceiver() {
    @Inject
    lateinit var workpaper: Workpaper

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return

        launchWithPendingResult(Dispatchers.IO) {
            val isChangeByManual = intent.getBooleanExtra(FLAG_CHANGE_BY_MANUAL, false)
            if (isChangeByManual) {
                // After process death the in-memory rule is lost; restore it first,
                // then use the cached or generated wallpaper.
                workpaper.restoreCurrentRuleIfNeeded()
                val next = workpaper.getNextWallpaper()
                if (next == null) {
                    LogUtils.w(LOG_TAG, "Next wallpaper is null")
                    return@launchWithPendingResult
                }
                workpaper.setNextWallpaper(next.copy(isManual = true))
            }

            workpaper.enqueueWallpaperChange()
            LogUtils.i(LOG_TAG, "WallpaperWork enqueue")
        }
    }

    companion object {
        const val FLAG_CHANGE_BY_MANUAL = "flagChangeByManual"
    }
}