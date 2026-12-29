package jarvay.workpaper.compose.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jarvay.workpaper.BuildConfig
import jarvay.workpaper.R
import jarvay.workpaper.compose.Route
import jarvay.workpaper.compose.components.CustomIconButton
import jarvay.workpaper.compose.components.LocalMainActivityModel
import jarvay.workpaper.compose.components.LocalSimpleSnackbar
import jarvay.workpaper.compose.components.SimpleDialog
import jarvay.workpaper.request.response.UpdatingLogItem
import jarvay.workpaper.ui.theme.SCREEN_HORIZONTAL_PADDING
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun AboutScreen(onNavigate: (Route) -> Unit) {
    val simpleSnackbar = LocalSimpleSnackbar.current
    val mainActivityViewModel = LocalMainActivityModel.current
    val checkingUpdate by mainActivityViewModel.checkingUpdate.observeAsState(initial = false)

    var updateLogDialogShow by remember { mutableStateOf(false) }
    var loadingUpdateLog by remember { mutableStateOf(false) }
    var updateLogs by remember { mutableStateOf(emptyList<UpdatingLogItem>()) }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = stringResource(id = R.string.settings_item_about),
                navigationIcon = {
                    CustomIconButton(
                        imageVector = MiuixIcons.Back,
                        onClick = { onNavigate(Route.Home) })
                }
            )
        }
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .padding(contentPadding)
                .navigationBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = SCREEN_HORIZONTAL_PADDING, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.about_app_icon),
                contentDescription = null,
                modifier = Modifier.size(96.dp)
            )

            Text(
                text = stringResource(id = R.string.app_name),
                style = MiuixTheme.textStyles.title1,
                color = MiuixTheme.colorScheme.primary
            )

            Text(
                text = BuildConfig.VERSION_NAME,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.secondary
            )

            TextButton(
                modifier = Modifier.width(200.dp),
                text = stringResource(
                    id = if (checkingUpdate) {
                        R.string.about_checking_update
                    } else {
                        R.string.about_check_update
                    }
                ),
                enabled = !checkingUpdate,
                onClick = {
                    if (checkingUpdate) return@TextButton
                    mainActivityViewModel.checkUpdate(
                        onError = {
                            simpleSnackbar.show(R.string.tips_check_update_failed)
                        }) {
                        if (!it) {
                            simpleSnackbar.show(R.string.tips_no_new_version)
                        }
                    }
                }
            )

            Text(
                modifier = Modifier.clickable(enabled = !loadingUpdateLog) {
                    loadingUpdateLog = true
                    mainActivityViewModel.loadUpdatingLogs(
                        onSuccess = { logs ->
                            updateLogs = logs
                            loadingUpdateLog = false
                            updateLogDialogShow = true
                        },
                        onError = {
                            loadingUpdateLog = false
                            simpleSnackbar.show(R.string.tips_load_update_log_failed)
                        }
                    )
                },
                text = stringResource(
                    id = if (loadingUpdateLog) {
                        R.string.about_loading_update_log
                    } else {
                        R.string.about_update_log
                    }
                ),
                color = if (loadingUpdateLog) {
                    MiuixTheme.colorScheme.secondary
                } else {
                    MiuixTheme.colorScheme.primary
                },
                fontSize = 14.sp
            )

            if (checkingUpdate) {
                LinearProgressIndicator(modifier = Modifier.width(200.dp))
            }
        }
    }

    SimpleDialog(
        show = updateLogDialogShow,
        title = stringResource(id = R.string.about_update_log),
        hideDismissButton = true,
        confirmButtonText = stringResource(id = R.string.close),
        content = {
            LazyColumn(
                modifier = Modifier.height(320.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(items = updateLogs, key = { it.versionName }) { log ->
                    Text(text = log.versionName)
                    Text(
                        modifier = Modifier.padding(top = 4.dp),
                        text = log.desc
                    )
                }
            }
        },
        onDismissRequest = { updateLogDialogShow = false },
        onConfirm = {}
    )
}
