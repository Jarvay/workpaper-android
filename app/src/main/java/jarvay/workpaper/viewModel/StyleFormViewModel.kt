package jarvay.workpaper.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import jarvay.workpaper.data.style.Style
import jarvay.workpaper.data.style.StyleRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = StyleFormViewModel.Factory::class)
class StyleFormViewModel @AssistedInject constructor(
    private val repository: StyleRepository,
    @Assisted private val styleId: Long?,
) : ViewModel() {
    private val mutableStyle = MutableStateFlow<Style?>(null)
    val style: StateFlow<Style?> = mutableStyle

    init {
        viewModelScope.launch(Dispatchers.IO) {
            mutableStyle.value = repository.findById(styleId ?: -1)
        }
    }

    fun insert(item: Style) {
        viewModelScope.launch {
            repository.insert(item)
        }
    }

    fun update(item: Style) {
        viewModelScope.launch {
            repository.update(item)
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(styleId: Long?): StyleFormViewModel
    }
}