package jarvay.workpaper.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.AndroidEntryPoint
import jarvay.workpaper.Workpaper
import jarvay.workpaper.glance.ActionWidget
import jarvay.workpaper.others.launchWithPendingResult
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

@AndroidEntryPoint
class UpdateActionWidgetReceiver : BroadcastReceiver() {
    @Inject
    lateinit var workpaper: Workpaper

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return

        launchWithPendingResult(Dispatchers.IO) {
            ActionWidget().updateAll(context)
        }
    }
}