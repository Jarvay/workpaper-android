package jarvay.workpaper.viewModel

import android.content.Context
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.album.Album
import jarvay.workpaper.data.album.AlbumRepository
import jarvay.workpaper.data.album.AlbumWithWallpapers
import jarvay.workpaper.data.rule.RuleRepository
import jarvay.workpaper.data.wallpaper.WallpaperRepository
import jarvay.workpaper.others.STATE_IN_STATED
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AlbumListViewModel @Inject constructor(
    private val repository: AlbumRepository,
    private val ruleRepository: RuleRepository,
    private val wallpaperRepository: WallpaperRepository,
    val workpaper: Workpaper,
) : ViewModel() {
    val allAlbums = repository.allAlbums.stateIn(
        viewModelScope,
        STATE_IN_STATED,
        emptyList()
    )

    fun insert(item: Album) {
        viewModelScope.launch {
            repository.insert(item)
        }
    }

    fun update(item: Album) {
        viewModelScope.launch {
            repository.update(item)
        }
    }

    fun delete(item: AlbumWithWallpapers, context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.delete(item.album)

            wallpaperRepository.delete(item.wallpapers.map { it.wallpaperId })

            val persistedUriPermissions = context.contentResolver.persistedUriPermissions

            item.wallpapers.forEach {
                val contentUri = it.contentUri
                val exists = wallpaperRepository.existsByContentUri(contentUri)
                val persisted = persistedUriPermissions.any { permissionUri ->
                    permissionUri.uri.toString() == contentUri
                }
                if (!exists && persisted) {
                    AlbumDetailViewModel.releasePermissions(
                        context = context,
                        contentUri = contentUri.toUri(),
                    )
                }
            }
        }
    }

    suspend fun isUsing(albumId: Long): Boolean {
        return ruleRepository.isAlbumUsing(albumId)
    }

    suspend fun existsByName(name: String): Boolean {
        return repository.existsByName(name)
    }

    suspend fun exists(name: String, albumId: Long): Boolean {
        return repository.exists(name, albumId)
    }
}