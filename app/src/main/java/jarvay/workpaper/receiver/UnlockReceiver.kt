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
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
class UnlockReceiver : BroadcastReceiver() {
    @Inject
    lateinit var workpaper: Workpaper

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return

        val action = intent.action
        if (action != Intent.ACTION_USER_PRESENT) return

        launchWithPendingResult(Dispatchers.IO) {
            if (!workpaper.isRunning()) return@launchWithPendingResult

            if (!workpaper.restoreCurrentRuleIfNeeded()) {
                LogUtils.i(LOG_TAG, "Current rule is null, skip")
                return@launchWithPendingResult
            }

            val ruleAlbums = workpaper.currentRuleWithRelation.first() ?: return@launchWithPendingResult
            if (ruleAlbums.rule.changeWhileUnlock) {
                val i = Intent(context, WallpaperReceiver::class.java)
                context.sendBroadcast(i)
            }
        }
    }
}