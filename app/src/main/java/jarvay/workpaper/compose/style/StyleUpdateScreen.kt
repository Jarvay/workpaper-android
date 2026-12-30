package jarvay.workpaper.compose.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import jarvay.workpaper.compose.Route
import jarvay.workpaper.viewModel.StyleFormViewModel

@Composable
fun StyleUpdateScreen(
    styleId: Long,
    onNavigate: (Route) -> Unit,
    viewModel: StyleFormViewModel = hiltViewModel { factory: StyleFormViewModel.Factory ->
        factory.create(styleId)
    },
) {
    val values by viewModel.style.collectAsStateWithLifecycle()
    if (values == null) return

    StyleForm(
        onNavigate = onNavigate,
        values = values
    ) { style ->
        viewModel.update(style.copy())
        onNavigate(Route.Home)
    }
}