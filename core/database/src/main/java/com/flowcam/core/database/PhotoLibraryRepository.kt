package com.flowcam.core.database

import android.content.Context
import androidx.room.withTransaction
import com.flowcam.core.database.dao.PhotoRecordDao
import com.flowcam.core.database.dao.PhotoWallDao
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.PhotoWallItemEntity
import kotlinx.coroutines.flow.Flow

interface PhotoLibraryRepository {
    fun observePhotos(): Flow<List<PhotoRecordEntity>>
    fun observeFavoritePhotos(): Flow<List<PhotoRecordEntity>>
    fun observeWallItems(wallType: String): Flow<List<PhotoWallItemEntity>>
    suspend fun getAllPhotosOnce(): List<PhotoRecordEntity>
    suspend fun getPhotoById(photoId: String): PhotoRecordEntity?
    suspend fun getPhotosByIds(photoIds: List<String>): List<PhotoRecordEntity>
    suspend fun getWallItemsForPhoto(photoId: String): List<PhotoWallItemEntity>
    suspend fun getWallItemsForPhotos(photoIds: List<String>): List<PhotoWallItemEntity>
    suspend fun savePhotoRecord(record: PhotoRecordEntity)
    suspend fun fillRatio(id: String, ratio: Float)
    suspend fun forgetSource(path: String)
    suspend fun setFavorite(photoIds: List<String>, favorite: Boolean): Int
    /** 原子取反单张照片的收藏状态，并在事务内返回更新后的收藏布尔值（记录不存在返回 null） */
    suspend fun toggleFavorite(photoId: String): Boolean?
    suspend fun updateExisting(record: PhotoRecordEntity): Int
    /** 原子删除照片记录并连带清理照片墙关联行，避免孤儿记录 */
    suspend fun removePhotoRecord(photoId: String)
    /** 批量原子清理幽灵/多选照片记录及对应照片墙关联行 */
    suspend fun removePhotoRecords(photoIds: List<String>)
    /** 撤销删除时一并恢复照片记录及其原有照片墙排版项 */
    suspend fun restorePhotoRecordWithWallItems(record: PhotoRecordEntity, wallItems: List<PhotoWallItemEntity>)
    /** 批量撤销删除时在单一事务中恢复全部照片记录及墙面排版项 */
    suspend fun restorePhotoRecordsWithWallItems(records: List<PhotoRecordEntity>, wallItems: List<PhotoWallItemEntity>)
    suspend fun saveWallItem(item: PhotoWallItemEntity)
    suspend fun saveWallItems(items: List<PhotoWallItemEntity>)
    suspend fun removeWallItem(itemId: String)

    companion object {
        fun create(context: Context): PhotoLibraryRepository {
            val db = FlowCamDatabase.create(context)
            return LocalPhotoLibraryRepository(
                database = db,
                photoRecordDao = db.photoRecordDao(),
                photoWallDao = db.photoWallDao()
            )
        }
    }
}

class LocalPhotoLibraryRepository(
    private val database: FlowCamDatabase? = null,
    private val photoRecordDao: PhotoRecordDao,
    private val photoWallDao: PhotoWallDao
) : PhotoLibraryRepository {
    override fun observePhotos(): Flow<List<PhotoRecordEntity>> = photoRecordDao.observeAll()

    override fun observeFavoritePhotos(): Flow<List<PhotoRecordEntity>> = photoRecordDao.observeFavorites()

    override fun observeWallItems(wallType: String): Flow<List<PhotoWallItemEntity>> =
        photoWallDao.observeWall(wallType)

    override suspend fun getAllPhotosOnce(): List<PhotoRecordEntity> = photoRecordDao.getAllOnce()

    override suspend fun getPhotoById(photoId: String): PhotoRecordEntity? =
        photoRecordDao.getById(photoId)

    override suspend fun getPhotosByIds(photoIds: List<String>): List<PhotoRecordEntity> {
        if (photoIds.isEmpty()) return emptyList()
        return photoIds.chunked(200).flatMap { photoRecordDao.getByIds(it) }
    }

    override suspend fun getWallItemsForPhoto(photoId: String): List<PhotoWallItemEntity> =
        photoWallDao.getByPhotoRecordId(photoId)

    override suspend fun getWallItemsForPhotos(photoIds: List<String>): List<PhotoWallItemEntity> {
        if (photoIds.isEmpty()) return emptyList()
        return photoIds.chunked(200).flatMap { photoWallDao.getByPhotoRecordIds(it) }
    }

    override suspend fun fillRatio(id: String, ratio: Float) = photoRecordDao.fillRatio(id, ratio)
    override suspend fun forgetSource(path: String) = photoRecordDao.forgetSource(path)
    override suspend fun setFavorite(photoIds: List<String>, favorite: Boolean): Int {
        if (photoIds.isEmpty()) return 0
        val action: suspend () -> Int = {
            photoIds.chunked(200).sumOf { photoRecordDao.setFavoriteByIds(it, favorite) }
        }
        val db = database
        return if (db != null) db.withTransaction { action() } else action()
    }

    override suspend fun toggleFavorite(photoId: String): Boolean? {
        val action: suspend () -> Boolean? = {
            val updated = photoRecordDao.toggleFavoriteAtomic(photoId)
            if (updated == 1) photoRecordDao.getById(photoId)?.isFavorite else null
        }
        val db = database
        return if (db != null) db.withTransaction { action() } else action()
    }
    override suspend fun updateExisting(record: PhotoRecordEntity) = photoRecordDao.updateExisting(record)

    override suspend fun savePhotoRecord(record: PhotoRecordEntity) {
        photoRecordDao.upsert(record)
    }

    override suspend fun removePhotoRecord(photoId: String) {
        val action: suspend () -> Unit = {
            photoWallDao.deleteByPhotoRecordId(photoId)
            photoRecordDao.deleteById(photoId)
        }
        val db = database
        if (db != null) db.withTransaction { action() } else action()
    }

    override suspend fun removePhotoRecords(photoIds: List<String>) {
        if (photoIds.isEmpty()) return
        val action: suspend () -> Unit = {
            photoIds.chunked(200).forEach { batch ->
                photoWallDao.deleteByPhotoRecordIds(batch)
                photoRecordDao.deleteByIds(batch)
            }
        }
        val db = database
        if (db != null) db.withTransaction { action() } else action()
    }

    override suspend fun restorePhotoRecordWithWallItems(
        record: PhotoRecordEntity,
        wallItems: List<PhotoWallItemEntity>
    ) {
        val action: suspend () -> Unit = {
            photoRecordDao.upsert(record)
            if (wallItems.isNotEmpty()) {
                photoWallDao.upsertAll(wallItems)
            }
        }
        val db = database
        if (db != null) db.withTransaction { action() } else action()
    }

    override suspend fun restorePhotoRecordsWithWallItems(
        records: List<PhotoRecordEntity>,
        wallItems: List<PhotoWallItemEntity>
    ) {
        if (records.isEmpty()) return
        val action: suspend () -> Unit = {
            photoRecordDao.upsertAll(records)
            if (wallItems.isNotEmpty()) {
                photoWallDao.upsertAll(wallItems)
            }
        }
        val db = database
        if (db != null) db.withTransaction { action() } else action()
    }

    override suspend fun saveWallItem(item: PhotoWallItemEntity) {
        photoWallDao.upsert(item)
    }

    override suspend fun saveWallItems(items: List<PhotoWallItemEntity>) {
        if (items.isNotEmpty()) photoWallDao.upsertAll(items)
    }

    override suspend fun removeWallItem(itemId: String) {
        photoWallDao.deleteById(itemId)
    }
}
