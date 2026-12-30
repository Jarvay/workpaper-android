package jarvay.workpaper.viewModel

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size
import com.blankj.utilcode.util.LogUtils
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import jarvay.workpaper.Workpaper
import jarvay.workpaper.data.album.Album
import jarvay.workpaper.data.album.AlbumRepository
import jarvay.workpaper.data.wallpaper.Wallpaper
import jarvay.workpaper.data.wallpaper.WallpaperRepository
import jarvay.workpaper.others.STATE_IN_STATED
import jarvay.workpaper.others.SUPPORTED_WALLPAPER_TYPES_PREFIX
import jarvay.workpaper.others.wallpaperType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel(assistedFactory = AlbumDetailViewModel.Factory::class)
class AlbumDetailViewModel @AssistedInject constructor(
    private val repository: AlbumRepository,
    private val wallpaperRepository: WallpaperRepository,
    private val workpaper: Workpaper,
    @Assisted private val albumId: Long,
) : ViewModel() {

    private val imageRatioCache = mutableMapOf<String, Float>()
    private var fallbackImageLoader: ImageLoader? = null

    val albumWithWallpapers = repository.getAlbumWithWallpapers(albumId = albumId).stateIn(
        viewModelScope, STATE_IN_STATED, null
    )
    val album = repository.getAlbum(albumId = albumId).stateIn(
        viewModelScope, STATE_IN_STATED, null
    )

    val loading = MutableStateFlow(false)

    init {
        if (workpaper.loadingAlbumIdSet.value.contains(albumId)) {
            loading.value = true
        }
        viewModelScope.launch {
            workpaper.loadingAlbumIdSet.collect {
                loading.value = it.contains(albumId)
            }
        }
    }

    fun deleteWallpapers(wallpaperIds: List<Long>) {
        if (albumWithWallpapers.value != null) {
            viewModelScope.launch {
                wallpaperRepository.delete(wallpaperIds)
            }
        }
    }

    fun emptyAlbum() {
        viewModelScope.launch {
            wallpaperRepository.deleteByAlbumId(albumId = albumId)
        }
    }

    private suspend fun addWallpapers(wallpapers: List<Wallpaper>) {
        wallpaperRepository.insert(wallpapers)
    }

    private fun setLoading(flag: Boolean) {
        loading.value = flag
        workpaper.loadingAlbumIdSet.update { set ->
            set.toMutableSet().apply {
                if (flag) add(albumId) else remove(albumId)
            }
        }
    }

    fun addFromUris(context: Context, uris: List<Uri>) {
        setLoading(true)
        val takeFlags: Int =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val chunks = uris.chunked(WALLPAPER_INSERT_CHUNK_SIZE)
                chunks.forEach { chunk ->
                    val newWallpapers = mutableListOf<Wallpaper>()

                    chunk.forEach { uri ->
                        try {
                            context.contentResolver.takePersistableUriPermission(uri, takeFlags)
                        } catch (_: SecurityException) {
                            return@forEach
                        }
                        val permissions = context.contentResolver.persistedUriPermissions
                        if (permissions.any { it.uri == uri }) {
                            val file = DocumentFile.fromSingleUri(context, uri)
                            file?.let {
                                val ratio = getImageRatio(context, uri)
                                newWallpapers.add(
                                    Wallpaper(
                                        contentUri = uri.toString(),
                                        type = wallpaperType(it.type ?: ""),
                                        albumId = albumId,
                                        ratio = ratio
                                    )
                                )
                            }
                        }
                    }

                    addWallpapers(newWallpapers)
                }
            } finally {
                setLoading(false)
            }
        }
    }

    fun addWallpapersFromFolder(context: Context, file: DocumentFile) {
        setLoading(true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val chunks = getWallpapersInDir(context, file).chunked(WALLPAPER_INSERT_CHUNK_SIZE)
                chunks.forEach { chunk ->
                    val wallpapers = mutableListOf<Wallpaper>()
                    chunk.forEach { wallpaper ->
                        wallpapers.add(
                            wallpaper.copy(
                                albumId = albumId,
                                ratio = getImageRatio(context = context, wallpaper.contentUri.toUri())
                            )
                        )
                    }
                    addWallpapers(wallpapers = wallpapers)
                }
            } finally {
                setLoading(false)
            }
        }
    }

    fun updateWallpapersByDirs(context: Context) {
        if (loading.value) return

        albumWithWallpapers.value?.album?.let {
            val dirs = it.dirs ?: emptyList()
            if (dirs.isEmpty()) return

            viewModelScope.launch(Dispatchers.IO) {
                setLoading(true)
                try {
                    val oldWallpapers = albumWithWallpapers.value?.wallpapers ?: emptyList()
                    val newWallpapers = mutableListOf<Wallpaper>()
                    for (dir in dirs) {
                        val documentFile = DocumentFile.fromTreeUri(context, dir.toUri())
                            ?: continue
                        newWallpapers.addAll(
                            getWallpapersInDir(
                                context, documentFile, skipGettingRatio = true
                            )
                        )
                    }

                    if (oldWallpapers.isNotEmpty()) {
                        val toDeleteIds = mutableListOf<Long>()
                        oldWallpapers.forEach { old ->
                            val shouldDelete =
                                newWallpapers.none { new -> new.contentUri == old.contentUri }
                            if (shouldDelete) {
                                toDeleteIds.add(old.wallpaperId)
                            }
                        }
                        deleteWallpapers(toDeleteIds)
                    }

                    val toAddList = mutableListOf<Wallpaper>()
                    newWallpapers.forEach { new ->
                        val shouldAdd = oldWallpapers.none { old -> old.contentUri == new.contentUri }
                        if (shouldAdd) {
                            toAddList.add(new)
                        }
                    }
                    val chunks = toAddList.chunked(WALLPAPER_INSERT_CHUNK_SIZE)
                    chunks.forEach { chunk ->
                        val wallpapers = mutableListOf<Wallpaper>()
                        chunk.forEach { wallpaper ->
                            wallpapers.add(
                                wallpaper.copy(
                                    albumId = albumId, ratio = getImageRatio(
                                        context = context, wallpaper.contentUri.toUri()
                                    )
                                )
                            )
                        }

                        addWallpapers(wallpapers)
                    }
                } finally {
                    setLoading(false)
                }
            }
        }
    }

    fun update(item: Album) {
        viewModelScope.launch {
            repository.update(item)
        }
    }

    fun addDir(uri: String) {
        album.value?.let {
            val dirs = (it.dirs ?: emptyList()).toMutableList()
            if (!dirs.contains(uri)) {
                dirs.add(uri)
            }
            update(it.copy(dirs = dirs))
        }
    }

    fun removeDir(uri: String) {
        album.value?.let {
            val dirs = (it.dirs ?: emptyList()).toMutableList()
            dirs.remove(uri)
            update(it.copy(dirs = dirs))
        }
    }

    private suspend fun getWallpapersInDir(
        context: Context,
        documentFile: DocumentFile,
        result: MutableList<Wallpaper> = mutableListOf(),
        skipGettingRatio: Boolean = false
    ): MutableList<Wallpaper> {
        for (item in documentFile.listFiles()) {
            if (item.isDirectory) {
                getWallpapersInDir(context, item, result)
            } else if (item.isFile) {
                val ratio = if (skipGettingRatio) null else getImageRatio(context, item.uri)
                val mimeType = item.type ?: continue

                val supported = SUPPORTED_WALLPAPER_TYPES_PREFIX.any {
                    mimeType.startsWith(it)
                }
                if (!supported) continue
                result.add(
                    Wallpaper(
                        contentUri = item.uri.toString(),
                        type = wallpaperType(mimeType),
                        ratio = ratio
                    )
                )
            }
        }

        return result
    }

    private suspend fun getImageRatio(context: Context, uri: Uri): Float? =
        withContext(Dispatchers.IO) {
            val uriString = uri.toString()

            imageRatioCache[uriString]?.let { return@withContext it }

            try {
                val projection =
                    arrayOf(MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT)
                context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val widthIndex = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                        val heightIndex = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)

                        if (widthIndex != -1 && heightIndex != -1) {
                            val width = cursor.getInt(widthIndex)
                            val height = cursor.getInt(heightIndex)

                            if (height > 0) {
                                val ratio = width.toFloat() / height
                                imageRatioCache[uriString] = ratio
                                return@withContext ratio
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                LogUtils.e("MediaStore query failed for $uri", e)
            }

            try {
                val options = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }

                context.contentResolver.openInputStream(uri)?.use { inputStream ->
                    BitmapFactory.decodeStream(inputStream, null, options)

                    if (options.outHeight > 0 && options.outWidth > 0) {
                        val ratio = options.outWidth.toFloat() / options.outHeight
                        imageRatioCache[uriString] = ratio
                        return@withContext ratio
                    }
                }
            } catch (e: Exception) {
                LogUtils.e("BitmapFactory bounds decode failed for $uri", e)
            }

            try {
                val loader = fallbackImageLoader ?: ImageLoader(context.applicationContext)
                    .also { fallbackImageLoader = it }
                val request = ImageRequest.Builder(context)
                    .data(uri)
                    .size(Size.ORIGINAL)
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()

                val image = loader.execute(request).image
                if (image is BitmapImage && image.height > 0) {
                    val ratio = image.width.toFloat() / image.height
                    imageRatioCache[uriString] = ratio
                    image.bitmap.recycle()
                    return@withContext ratio
                }
            } catch (e: Exception) {
                LogUtils.e("Full image load failed for $uri", e)
            }

            null
        }

    companion object {
        private const val WALLPAPER_INSERT_CHUNK_SIZE = 5

        fun releasePermissions(context: Context, contentUri: Uri) {
            val flags: Int =
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val contentResolver = context.contentResolver
            contentResolver.releasePersistableUriPermission(contentUri, flags)
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(albumId: Long): AlbumDetailViewModel
    }
}