package jarvay.workpaper.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.rule.Rule
import jarvay.workpaper.data.rule.RuleRepository
import jarvay.workpaper.data.rule.RuleWithRelation
import jarvay.workpaper.data.style.StyleRepository
import jarvay.workpaper.others.STATE_IN_STATED
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = RuleFormViewModel.Factory::class)
class RuleFormViewModel @AssistedInject constructor(
    private val repository: RuleRepository,
    styleRepository: StyleRepository,
    @Assisted private val ruleId: Long?,
    val workpaper: Workpaper,
) : ViewModel() {
    private val mutableRuleWithRelation = MutableStateFlow<RuleWithRelation?>(null)
    val ruleWithRelation: StateFlow<RuleWithRelation?> = mutableRuleWithRelation

    val styles = styleRepository.allStyles.stateIn(
        viewModelScope,
        STATE_IN_STATED,
        emptyList()
    )

    init {
        if (ruleId != null) {
            viewModelScope.launch(Dispatchers.IO) {
                mutableRuleWithRelation.value = repository.findRuleById(ruleId)
            }
        }
    }

    fun insert(item: Rule) {
        viewModelScope.launch {
            repository.insert(item)
        }
    }

    fun update(item: Rule) {
        viewModelScope.launch {
            repository.update(item)
        }
    }

    suspend fun exists(startHour: Int, startMinute: Int, days: List<Int>, ruleId: Long? = null): Boolean {
        return repository.exists(startHour, startMinute, days, ruleId)
    }

    @AssistedFactory
    interface Factory {
        fun create(ruleId: Long?): RuleFormViewModel
    }
}