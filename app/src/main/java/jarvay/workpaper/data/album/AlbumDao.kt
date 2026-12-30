package jarvay.workpaper.data.album

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AlbumDao {
    @Transaction
    @Query(
        """
        SELECT * FROM albums
        """
    )
    fun findAll(): Flow<List<AlbumWithWallpapers>>

    @Transaction
    @Query(
        """
        SELECT * FROM albums WHERE id = :id
        """
    )
    fun findFlowById(id: Long): Flow<AlbumWithWallpapers>

    @Query(
        """
        SELECT * FROM albums WHERE id = :id
        """
    )
    fun findAlbumFlowById(id: Long): Flow<Album>

    @Transaction
    @Query(
        """
        SELECT * FROM albums 
        WHERE albums.id = :id
    """
    )
    suspend fun findById(id: Long): AlbumWithWallpapers?


    @Query("SELECT EXISTS (SELECT * FROM albums WHERE name=:name )")
    suspend fun existsByName(name: String): Boolean

    @Query("SELECT EXISTS (SELECT * FROM albums WHERE name=:name AND id != :albumId)")
    suspend fun exists(name: String, albumId: Long): Boolean

    @Insert
    suspend fun insert(item: Album)

    @Update
    suspend fun update(item: Album)

    @Delete
    suspend fun delete(item: Album)
}
