package jarvay.workpaper.compose.album

import android.annotation.SuppressLint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import jarvay.workpaper.R
import jarvay.workpaper.data.album.Album
import jarvay.workpaper.viewModel.AlbumListViewModel

@SuppressLint("LocalContextGetResourceValueCall")
@Composable
fun AlbumCreateDialog(
    show: Boolean,
    viewModel: AlbumListViewModel = hiltViewModel(),
    onDismissRequest: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var errorMessage by remember {
        mutableStateOf<String?>(null)
    }

    if (show) {
        AlbumFormDialog(
            onDismissRequest = onDismissRequest,
            errorMessage = errorMessage,
            onChange = {
                if (errorMessage != null) {
                    errorMessage = ""
                }
            },
            onConfirm = {
                scope.launch {
                    if (viewModel.existsByName(it)) {
                        errorMessage = context.getString(R.string.album_name_exists)
                    } else {
                        viewModel.insert(Album(name = it, dirs = emptyList()))
                        onDismissRequest()
                    }
                }
            }
        )
    }
}