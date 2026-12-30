package jarvay.workpaper.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.blankj.utilcode.util.LogUtils
import dagger.hilt.android.AndroidEntryPoint
import jarvay.workpaper.AlarmType
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.preferences.RunningPreferencesKeys
import jarvay.workpaper.data.preferences.RunningPreferencesRepository
import jarvay.workpaper.data.rule.RuleRepository
import jarvay.workpaper.others.LOG_TAG
import jarvay.workpaper.others.launchWithPendingResult
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

@AndroidEntryPoint
class RuleReceiver : BroadcastReceiver() {
    @Inject
    lateinit var ruleRepository: RuleRepository

    @Inject
    lateinit var runningPreferencesRepository: RunningPreferencesRepository

    @Inject
    lateinit var workpaper: Workpaper

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return

        val ruleId = intent.getLongExtra(RULE_ID_KEY, -1)
        launchWithPendingResult(Dispatchers.IO) {
            val ruleWithRelation = ruleRepository.findRuleById(ruleId)
            if (ruleWithRelation == null) {
                LogUtils.i(LOG_TAG, "Can not find rule where id=$ruleId")
                return@launchWithPendingResult
            }

            workpaper.applyRule(ruleWithRelation)
            workpaper.cancelAlarm(AlarmType.REPEAT)
            runningPreferencesRepository.update(RunningPreferencesKeys.LAST_INDEX, -1)

            workpaper.generateNextWallpaper()?.let {
                workpaper.setNextWallpaper(it)
            }
            context.sendBroadcast(Intent(context, WallpaperReceiver::class.java))

            if (ruleWithRelation.rule.changeByTiming) {
                workpaper.scheduleRepeatAlarm(ruleWithRelation.rule)
            }

            context.sendBroadcast(Intent(context, NextRuleReceiver::class.java))
        }
    }

    companion object {
        const val RULE_ID_KEY = "ruleId"
    }
}
