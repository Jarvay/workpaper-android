package jarvay.workpaper.compose.settings

import android.app.ActivityManager
import android.content.Context
import android.content.Context.ACTIVITY_SERVICE
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import jarvay.workpaper.R
import jarvay.workpaper.compose.Route
import jarvay.workpaper.compose.components.CustomIconButton
import jarvay.workpaper.compose.components.DropdownPreference
import jarvay.workpaper.compose.components.LocalSimpleSnackbar
import jarvay.workpaper.compose.components.SimpleDialog
import jarvay.workpaper.data.preferences.SettingsPreferencesKeys
import jarvay.workpaper.others.GestureEvent
import jarvay.workpaper.ui.theme.SCREEN_HORIZONTAL_PADDING
import jarvay.workpaper.viewModel.SettingsViewModel
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.SwitchPreference
import kotlin.math.roundToInt

@Composable
fun LiveWallpaperSettingsScreen(
    onNavigate: (Route) -> Unit, viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    val simpleSnackbar = LocalSimpleSnackbar.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var accessibilityDialogShow by remember {
        mutableStateOf(false)
    }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = stringResource(id = R.string.drawer_menu_settings),
                navigationIcon = {
                    CustomIconButton(
                        imageVector = MiuixIcons.Back,
                        onClick = { onNavigate(Route.Home) })
                },
                actions = {})
        },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(scrollState)
                .padding(it)
                .fillMaxWidth()
                .padding(horizontal = SCREEN_HORIZONTAL_PADDING),
        ) {
            Card {
                SwitchPreference(
                    title = stringResource(id = R.string.settings_item_use_live_wallpaper),
                    checked = settings.useLiveWallpaper,
                    onCheckedChange = { c ->
                        val activityManager = context.getSystemService(
                            ACTIVITY_SERVICE
                        ) as ActivityManager
                        val configInfo = activityManager.deviceConfigurationInfo
                        if (configInfo.reqGlEsVersion < 0x20000) {
                            simpleSnackbar.show(R.string.settings_opengles2_not_supported)
                            return@SwitchPreference
                        }

                        viewModel.update(SettingsPreferencesKeys.USE_LIVE_WALLPAPER, c)
                        if (c) {
                            simpleSnackbar.show(R.string.settings_live_wallpaper_tips)
                        }
                    })

                SwitchPreference(
                    title = stringResource(id = R.string.settings_item_allow_wallpaper_scrolling),
                    checked = settings.wallpaperScrollable,
                    onCheckedChange = { c ->
                        viewModel.update(SettingsPreferencesKeys.WALLPAPER_SCROLLABLE, c)
                    })

                SwitchPreference(
                    title = stringResource(id = R.string.settings_item_live_wallpaper_transition),
                    checked = settings.imageTransition,
                    onCheckedChange = { c ->
                        viewModel.update(SettingsPreferencesKeys.IMAGE_TRANSITION, c)
                    })

                SwitchPreference(
                    title = stringResource(id = R.string.settings_item_visibility_ripple),
                    checked = settings.visibilityRipple,
                    onCheckedChange = { c ->
                        viewModel.update(SettingsPreferencesKeys.VISIBILITY_RIPPLE, c)
                    })

                if (settings.visibilityRipple) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            modifier = Modifier.weight(1f),
                            text = stringResource(id = R.string.settings_item_visibility_ripple_strength)
                        )
                        Slider(
                            modifier = Modifier.weight(1.2f),
                            value = settings.visibilityRippleStrength.toFloat(),
                            onValueChange = { value ->
                                viewModel.update(
                                    SettingsPreferencesKeys.VISIBILITY_RIPPLE_STRENGTH,
                                    value.roundToInt().coerceIn(0, 200)
                                )
                            },
                            valueRange = 0f..200f,
                            steps = 19,
                            height = 24.dp
                        )
                        Text(
                            modifier = Modifier.widthIn(40.dp),
                            text = settings.visibilityRippleStrength.toString()
                        )
                    }
                }

                SwitchPreference(
                    title = stringResource(id = R.string.settings_item_video_wallpaper_reset_on_screen_off),
                    checked = settings.videoResetProgressOnScreenOff,
                    onCheckedChange = { c ->
                        viewModel.update(
                            SettingsPreferencesKeys.VIDEO_RESET_PROGRESS_ON_SCREEN_OFF, c
                        )
                    })

                DropdownPreference(
                    title = stringResource(id = R.string.settings_item_live_wallpaper_double_tap),
                    items = GestureEvent.entries.map { item -> stringResource(item.labelResId) },
                    selectedIndex = GestureEvent.entries.indexOfFirst { item -> item.name == settings.doubleTapEvent }
                        .coerceAtLeast(0),
                    onSelectedIndexChange = { index ->
                        val event = GestureEvent.entries.getOrNull(index)
                            ?: return@DropdownPreference
                        if (event == GestureEvent.LOCK_SCREEN) {
                            if (android.os.Build.VERSION.SDK_INT < 28) {
                                simpleSnackbar.show(R.string.settings_accessibility_lock_screen_requires_android_9)
                                return@DropdownPreference
                            }

                            val accessibilityManager =
                                context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
                            val enabledServices =
                                accessibilityManager.getEnabledAccessibilityServiceList(
                                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC
                                )
                            val isAccessibilityEnabled = enabledServices.any { service ->
                                service.resolveInfo.serviceInfo.packageName == context.packageName && service.resolveInfo.serviceInfo.name == jarvay.workpaper.service.LockAccessibilityService::class.java.name
                            }

                            if (!isAccessibilityEnabled) {
                                accessibilityDialogShow = true
                                return@DropdownPreference
                            }
                        }

                        viewModel.update(
                            SettingsPreferencesKeys.DOUBLE_TAP_EVENT, event.name
                        )
                    })
            }
        }
    }

    SimpleDialog(
        title = stringResource(id = R.string.permission_request_device_admin),
        show = accessibilityDialogShow,
        onDismissRequest = { accessibilityDialogShow = false }) {
        val intent = android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        accessibilityDialogShow = false
    }
}