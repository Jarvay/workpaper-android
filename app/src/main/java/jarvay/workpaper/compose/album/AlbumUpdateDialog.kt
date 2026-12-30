package jarvay.workpaper.compose.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.navigation.compose.hiltViewModel
import kotlinx.coroutines.launch
import jarvay.workpaper.R
import jarvay.workpaper.data.album.Album
import jarvay.workpaper.viewModel.AlbumListViewModel

@Composable
fun AlbumUpdateDialog(
    show: Boolean,
    viewModel: AlbumListViewModel = hiltViewModel(),
    album: Album?,
    onDismissRequest: () -> Unit
) {
    val resources = LocalResources.current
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
            onConfirm = { newName ->
                album?.let {
                    scope.launch {
                        if (viewModel.exists(newName, album.albumId)) {
                            errorMessage = resources.getString(R.string.album_name_exists)
                        } else {
                            viewModel.update(album.copy(name = newName))
                            onDismissRequest()
                        }
                    }
                }
            }
        )
    }

}