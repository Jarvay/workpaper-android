package jarvay.workpaper

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.blankj.utilcode.util.LogUtils
import dagger.hilt.android.HiltAndroidApp
import jarvay.workpaper.data.preferences.RunningPreferencesRepository
import jarvay.workpaper.data.preferences.SettingsPreferencesRepository
import jarvay.workpaper.others.LOG_TAG
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject


@HiltAndroidApp
class MainApplication : Application(), Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var runningPreferencesRepository: RunningPreferencesRepository

    @Inject
    lateinit var settingsPreferencesRepository: SettingsPreferencesRepository

    @Inject
    lateinit var workpaper: Workpaper

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) android.util.Log.DEBUG else android.util.Log.ERROR)
            .build()

    private fun initLogUtils() {
        LogUtils.getConfig().apply {
            saveDays = 7
            setConsoleSwitch(true)
            isLog2FileSwitch = false
        }
    }

    override fun onCreate() {
        super.onCreate()

        applicationScope.launch {
            settingsPreferencesRepository.settingsPreferencesFlow.collect {
                LogUtils.getConfig().apply {
                    isLog2FileSwitch = it.enableLog
                }
            }
        }

        initLogUtils()

        applicationScope.launch {
            val runningPreferences = runningPreferencesRepository.runningPreferencesFlow.first()
            if (runningPreferences.running) {
                // On Android 12+, when the process is woken in the background by an
                // alarm / unlock / Worker, startForegroundService may throw
                // ForegroundServiceStartNotAllowedException; catch it to avoid a crash.
                try {
                    workpaper.start()
                } catch (e: Exception) {
                    LogUtils.e(LOG_TAG, "Auto-start workpaper failed", e)
                }
            }
        }
    }
}
