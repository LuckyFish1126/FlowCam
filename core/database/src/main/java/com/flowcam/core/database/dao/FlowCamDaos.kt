package com.flowcam.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.PhotoWallItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoRecordDao {
    @Query("SELECT * FROM photo_records ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<PhotoRecordEntity>>

    @Query("SELECT * FROM photo_records WHERE isFavorite = 1 ORDER BY createdAtEpochMs DESC")
    fun observeFavorites(): Flow<List<PhotoRecordEntity>>

    @Query("SELECT * FROM photo_records ORDER BY createdAtEpochMs DESC")
    suspend fun getAllOnce(): List<PhotoRecordEntity>

    @Query("SELECT * FROM photo_records WHERE id = :photoId LIMIT 1")
    suspend fun getById(photoId: String): PhotoRecordEntity?

    @Query("SELECT * FROM photo_records WHERE id IN (:photoIds)")
    suspend fun getByIds(photoIds: List<String>): List<PhotoRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: PhotoRecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(records: List<PhotoRecordEntity>)

    @androidx.room.Query("UPDATE photo_records SET framedAspectRatio = :ratio WHERE id = :id AND framedAspectRatio = 0")
    suspend fun fillRatio(id: String, ratio: Float)

    @androidx.room.Query("UPDATE photo_records SET privateSourcePath = NULL WHERE privateSourcePath = :path")
    suspend fun forgetSource(path: String)

    @Query("UPDATE photo_records SET isFavorite = :favorite WHERE id IN (:photoIds)")
    suspend fun setFavoriteByIds(photoIds: List<String>, favorite: Boolean): Int

    /** 单条原子取反收藏状态，避免界面捕获旧 isFavorite 造成并发误覆盖 */
    @Query("UPDATE photo_records SET isFavorite = 1 - isFavorite WHERE id = :id")
    suspend fun toggleFavoriteAtomic(id: String): Int

    @androidx.room.Update
    suspend fun updateExisting(record: PhotoRecordEntity): Int

    @Query("DELETE FROM photo_records WHERE id = :photoId")
    suspend fun deleteById(photoId: String)

    @Query("DELETE FROM photo_records WHERE id IN (:photoIds)")
    suspend fun deleteByIds(photoIds: List<String>)
}

@Dao
interface PhotoWallDao {
    @Query("SELECT * FROM photo_wall_items WHERE wallType = :wallType ORDER BY zIndex ASC")
    fun observeWall(wallType: String): Flow<List<PhotoWallItemEntity>>

    @Query("SELECT * FROM photo_wall_items WHERE photoRecordId = :photoId")
    suspend fun getByPhotoRecordId(photoId: String): List<PhotoWallItemEntity>

    @Query("SELECT * FROM photo_wall_items WHERE photoRecordId IN (:photoIds)")
    suspend fun getByPhotoRecordIds(photoIds: List<String>): List<PhotoWallItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: PhotoWallItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<PhotoWallItemEntity>)

    @Query("DELETE FROM photo_wall_items WHERE itemId = :itemId")
    suspend fun deleteById(itemId: String)

    @Query("DELETE FROM photo_wall_items WHERE photoRecordId = :photoId")
    suspend fun deleteByPhotoRecordId(photoId: String)

    @Query("DELETE FROM photo_wall_items WHERE photoRecordId IN (:photoIds)")
    suspend fun deleteByPhotoRecordIds(photoIds: List<String>)
}
