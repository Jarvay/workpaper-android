package jarvay.workpaper.receiver

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.blankj.utilcode.util.LogUtils
import dagger.hilt.android.AndroidEntryPoint
import jarvay.workpaper.AlarmType
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.preferences.SettingsPreferencesRepository
import jarvay.workpaper.data.rule.RuleDao
import jarvay.workpaper.data.rule.RuleRepository
import jarvay.workpaper.data.rule.RuleWithRelationToSort
import jarvay.workpaper.others.LOG_TAG
import jarvay.workpaper.others.getCalendarWithRule
import jarvay.workpaper.others.launchWithPendingResult
import jarvay.workpaper.others.nextRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import java.util.Calendar
import javax.inject.Inject

@AndroidEntryPoint
class NextRuleReceiver : BroadcastReceiver() {
    @Inject
    lateinit var ruleDao: RuleDao

    @Inject
    lateinit var ruleRepository: RuleRepository

    @Inject
    lateinit var settingsPreferencesRepository: SettingsPreferencesRepository

    @Inject
    lateinit var workpaper: Workpaper

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null || context == null) return

        launchWithPendingResult(Dispatchers.IO) {
            val forcedRuleId =
                settingsPreferencesRepository.settingsPreferencesFlow.first().forcedUsedRuleId
            val forcedRuleWithRelation = ruleRepository.findRuleById(forcedRuleId)

            val list = ruleDao.findAll()
            val nextRule = if (forcedRuleWithRelation != null) {
                RuleWithRelationToSort(
                    ruleWithRelation = forcedRuleWithRelation,
                    sortValue = 0,
                    day = 0
                )
            } else {
                nextRule(list)
            }

            if (nextRule == null) {
                LogUtils.i(LOG_TAG, "Next rule is null")
                return@launchWithPendingResult
            }

            val calendar = getCalendarWithRule(nextRule.ruleWithRelation.rule, nextRule.day)
            val now = Calendar.getInstance().timeInMillis
            if (calendar.timeInMillis <= now) {
                calendar.add(Calendar.DATE, 7)
            }

            workpaper.nextRuleId.value = nextRule.ruleWithRelation.rule.ruleId

            val i = Intent(context, RuleReceiver::class.java)
            i.putExtra(RuleReceiver.RULE_ID_KEY, nextRule.ruleWithRelation.rule.ruleId)
            val pendingIntent = workpaper.getPendingIntent(AlarmType.RULE)

            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        calendar.timeInMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        calendar.timeInMillis,
                        pendingIntent
                    )
                }
                LogUtils.i(LOG_TAG, "Rule alarm added", calendar)
            } catch (e: SecurityException) {
                LogUtils.e(LOG_TAG, "Failed to set exact alarm", e.toString())
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    calendar.timeInMillis,
                    pendingIntent
                )
            }

            workpaper.nextRuleTime = calendar.timeInMillis
        }
    }
}
