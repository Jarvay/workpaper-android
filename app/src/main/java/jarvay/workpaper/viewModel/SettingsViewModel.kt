package jarvay.workpaper.viewModel

import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.blankj.utilcode.util.LogUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.preferences.DEFAULT_SETTINGS
import jarvay.workpaper.data.preferences.SettingsPreferencesKeys
import jarvay.workpaper.data.preferences.SettingsPreferencesRepository
import jarvay.workpaper.others.STATE_IN_STATED
import jarvay.workpaper.wallpaper.DepthMapManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed class ParallaxSetupState {
    data object Idle : ParallaxSetupState()
    data class Downloading(val percent: Int) : ParallaxSetupState()
    data object Success : ParallaxSetupState()
    data object Failed : ParallaxSetupState()
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsPreferencesRepository,
    private val depthMapManager: DepthMapManager,
    private val workpaper: Workpaper
) : ViewModel() {
    var settings = repository.settingsPreferencesFlow.stateIn(
        viewModelScope,
        STATE_IN_STATED,
        DEFAULT_SETTINGS
    )

    private val mutableParallaxSetupState = MutableStateFlow<ParallaxSetupState>(ParallaxSetupState.Idle)
    val parallaxSetupState: StateFlow<ParallaxSetupState> = mutableParallaxSetupState.asStateFlow()

    fun consumeParallaxState() {
        mutableParallaxSetupState.value = ParallaxSetupState.Idle
    }

    fun <T> update(key: Preferences.Key<T>, value: T) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.update(
                key = key,
                value = value
            )
        }
    }

    /**
     * Toggles the parallax switch:
     * - Off: update the setting directly
     * - On: download and extract the model first if missing, and only update the setting after success
     */
    fun setParallaxEnabled(enabled: Boolean) {
        if (!enabled) {
            update(SettingsPreferencesKeys.PARALLAX_ENABLED, false)
            depthMapManager.clearCache()
            return
        }

        suspend fun prepareDepthForCurrent() {
            val currentUri = workpaper.imageUri.value ?: return
            withContext(Dispatchers.IO) {
                if (depthMapManager.getCached(currentUri) == null) {
                    depthMapManager.generate(currentUri)
                }
            }
            workpaper.notifyDepthMapReady(currentUri)
        }

        if (depthMapManager.isModelAvailable()) {
            update(SettingsPreferencesKeys.PARALLAX_ENABLED, true)
            viewModelScope.launch { prepareDepthForCurrent() }
            return
        }

        viewModelScope.launch {
            mutableParallaxSetupState.value = ParallaxSetupState.Downloading(0)
            val success = withContext(Dispatchers.IO) {
                depthMapManager.downloadModel { read, total ->
                    val percent = if (total > 0) (read * 100 / total).toInt() else 0
                    mutableParallaxSetupState.value = ParallaxSetupState.Downloading(percent)
                }
            }
            if (success) {
                update(SettingsPreferencesKeys.PARALLAX_ENABLED, true)
                prepareDepthForCurrent()
                mutableParallaxSetupState.value = ParallaxSetupState.Success
                LogUtils.i("SettingsViewModel", "Parallax model ready")
            } else {
                mutableParallaxSetupState.value = ParallaxSetupState.Failed
                LogUtils.e("SettingsViewModel", "Parallax model download failed")
            }
        }
    }
}