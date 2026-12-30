package jarvay.workpaper.compose.rule

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import jarvay.workpaper.R
import jarvay.workpaper.compose.Route
import jarvay.workpaper.compose.components.LocalSimpleSnackbar
import jarvay.workpaper.viewModel.RuleFormViewModel

@Composable
fun RuleUpdateScreen(
    ruleId: Long,
    onNavigate: (Route) -> Unit,
    viewModel: RuleFormViewModel = hiltViewModel { factory: RuleFormViewModel.Factory ->
        factory.create(ruleId)
    }
) {
    val simpleSnackbar = LocalSimpleSnackbar.current
    val scope = rememberCoroutineScope()
    val ruleWithRelation by viewModel.ruleWithRelation.collectAsStateWithLifecycle()

    if (ruleWithRelation == null) return

    val rule = ruleWithRelation?.rule

    RuleForm(
        onNavigate = onNavigate,
        values = ruleWithRelation,
        viewModel = viewModel,
    ) { r ->
        rule?.let {
            scope.launch {
                val exists = viewModel.exists(r.startHour, r.startMinute, r.days, rule.ruleId)
                if (exists) {
                    simpleSnackbar.show(R.string.rule_conflicts_tips)
                    return@launch
                }
                viewModel.update(r.copy(ruleId = rule.ruleId))
                onNavigate(Route.Home)
            }
        }
    }
}