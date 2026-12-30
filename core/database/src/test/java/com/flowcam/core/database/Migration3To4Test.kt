package com.flowcam.core.database

import androidx.sqlite.db.SupportSQLiteDatabase
import com.flowcam.core.database.dao.PhotoRecordDao
import com.flowcam.core.database.dao.PhotoWallDao
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.PhotoWallItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class Migration3To4Test {

    private fun captureMigrationSql(migration: androidx.room.migration.Migration): List<String> {
        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0] as String)
            }
            null
        } as SupportSQLiteDatabase
        migration.migrate(fakeDb)
        return executedSql
    }

    @Test
    fun migration1To4ChainExecutesExpectedLosslessAlterTableSql() {
        assertEquals(1, FlowCamDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, FlowCamDatabase.MIGRATION_1_2.endVersion)
        val sql12 = captureMigrationSql(FlowCamDatabase.MIGRATION_1_2)
        assertEquals(1, sql12.size)
        assertTrue(sql12.first().contains("signatureStrokesJson TEXT NOT NULL DEFAULT ''"))

        assertEquals(2, FlowCamDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, FlowCamDatabase.MIGRATION_2_3.endVersion)
        val sql23 = captureMigrationSql(FlowCamDatabase.MIGRATION_2_3)
        assertEquals(2, sql23.size)
        assertTrue(sql23[0].contains("framedAspectRatio REAL NOT NULL DEFAULT 0"))
        assertTrue(sql23[1].contains("privateSourcePath TEXT"))

        assertEquals(3, FlowCamDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, FlowCamDatabase.MIGRATION_3_4.endVersion)
        val sql34 = captureMigrationSql(FlowCamDatabase.MIGRATION_3_4)
        assertEquals(1, sql34.size)
        assertTrue(sql34.first().contains("ALTER TABLE photo_records"))
        assertTrue(sql34.first().contains("isFavorite INTEGER NOT NULL DEFAULT 0"))
    }

    @Test
    fun toggleFavoriteUsesAtomicDaoFlipAndReturnsUpdatedState() = runBlocking {
        val store = linkedMapOf(
            "p1" to PhotoRecordEntity(
                id = "p1",
                mediaStoreUri = "file:///p1.jpg",
                createdAtEpochMs = 1L,
                aspectRatio = "1:1",
                filterId = "original",
                filmStyleId = "classic_white",
                isFavorite = false
            )
        )
        val fakeRecordDao = object : PhotoRecordDao {
            override fun observeAll(): Flow<List<PhotoRecordEntity>> = MutableStateFlow(store.values.toList())
            override fun observeFavorites(): Flow<List<PhotoRecordEntity>> = MutableStateFlow(store.values.filter { it.isFavorite })
            override suspend fun getAllOnce(): List<PhotoRecordEntity> = store.values.toList()
            override suspend fun getById(photoId: String): PhotoRecordEntity? = store[photoId]
            override suspend fun getByIds(photoIds: List<String>): List<PhotoRecordEntity> = photoIds.mapNotNull { store[it] }
            override suspend fun upsert(record: PhotoRecordEntity) { store[record.id] = record }
            override suspend fun upsertAll(records: List<PhotoRecordEntity>) { records.forEach { store[it.id] = it } }
            override suspend fun fillRatio(id: String, ratio: Float) = Unit
            override suspend fun forgetSource(path: String) = Unit
            override suspend fun setFavoriteByIds(photoIds: List<String>, favorite: Boolean): Int {
                var count = 0
                photoIds.forEach { id -> store[id]?.let { store[id] = it.copy(isFavorite = favorite); count++ } }
                return count
            }
            override suspend fun toggleFavoriteAtomic(id: String): Int {
                val cur = store[id] ?: return 0
                store[id] = cur.copy(isFavorite = !cur.isFavorite)
                return 1
            }
            override suspend fun updateExisting(record: PhotoRecordEntity): Int = if (store.containsKey(record.id)) { store[record.id] = record; 1 } else 0
            override suspend fun deleteById(photoId: String) { store.remove(photoId) }
            override suspend fun deleteByIds(photoIds: List<String>) { photoIds.forEach { store.remove(it) } }
        }
        val fakeWallDao = object : PhotoWallDao {
            override fun observeWall(wallType: String): Flow<List<PhotoWallItemEntity>> = MutableStateFlow(emptyList())
            override suspend fun getByPhotoRecordId(photoId: String): List<PhotoWallItemEntity> = emptyList()
            override suspend fun getByPhotoRecordIds(photoIds: List<String>): List<PhotoWallItemEntity> = emptyList()
            override suspend fun upsert(item: PhotoWallItemEntity) = Unit
            override suspend fun upsertAll(items: List<PhotoWallItemEntity>) = Unit
            override suspend fun deleteById(itemId: String) = Unit
            override suspend fun deleteByPhotoRecordId(photoId: String) = Unit
            override suspend fun deleteByPhotoRecordIds(photoIds: List<String>) = Unit
        }
        val repo = LocalPhotoLibraryRepository(null, fakeRecordDao, fakeWallDao)
        assertEquals(true, repo.toggleFavorite("p1"))
        assertEquals(false, repo.toggleFavorite("p1"))
        assertNull(repo.toggleFavorite("nonexistent"))
    }
}
