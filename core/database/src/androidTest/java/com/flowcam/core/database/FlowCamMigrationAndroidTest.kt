package com.flowcam.core.database

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * 真实 Android Room v1 -> v2 -> v3 -> v4 全链无损迁移仪器测试：
 * - 从项目导出的 schemas/com.flowcam.core.database.FlowCamDatabase/1.json 读取真实 v1 建表 SQL；
 * - 插入历史照片记录与照片墙布局关联行；
 * - 通过 Room 依次执行 MIGRATION_1_2、MIGRATION_2_3、MIGRATION_3_4 并触发完整 v4 schema 校验；
 * - 核实历史数据完好保留、新增列默认值正确且单条原子收藏取反 SQL 正常生效；
 * - 使用随机独立测试库名并在 finally 清理，绝不触碰真实 flowcam.db。
 */
@RunWith(AndroidJUnit4::class)
class FlowCamMigrationAndroidTest {

    @Test
    fun migrateV1ToV4PreservesPhotosWallItemsAndValidatesSchema() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val testContext = instrumentation.context
        val dbName = "flowcam_migration_test_${UUID.randomUUID()}.db"

        try {
            val schema1Json = testContext.assets
                .open("com.flowcam.core.database.FlowCamDatabase/1.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val dbObj = JSONObject(schema1Json).getJSONObject("database")
            val entities = dbObj.getJSONArray("entities")
            val setupQueries = dbObj.getJSONArray("setupQueries")

            // 1. 按导出的 v1 schema 建立旧版 SQLite 数据库（version = 1）并写入历史用户数据
            val helper = object : SQLiteOpenHelper(targetContext, dbName, null, 1) {
                override fun onCreate(db: SQLiteDatabase) {
                    for (i in 0 until entities.length()) {
                        val entity = entities.getJSONObject(i)
                        val tableName = entity.getString("tableName")
                        val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
                        db.execSQL(createSql)
                    }
                    for (i in 0 until setupQueries.length()) {
                        db.execSQL(setupQueries.getString(i))
                    }
                }

                override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }

            helper.writableDatabase.use { db ->
                db.execSQL(
                    """
                    INSERT INTO photo_records (
                        id, mediaStoreUri, thumbnailPath, createdAtEpochMs,
                        aspectRatio, filterId, filmStyleId, captionText,
                        locationLabel, weatherLabel, backNote, gradingParamsJson
                    ) VALUES (
                        'legacy-p1', 'content://media/external/images/media/101', '/tmp/thumb.jpg', 1700000000000,
                        '3:4', 'film', 'classic_white', '海边日落',
                        '厦门', '晴', '第一卷胶片', '{"outputs":{"paper":"content://media/external/images/media/101"}}'
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO photo_wall_items (
                        itemId, photoRecordId, wallType, offsetX, offsetY,
                        rotationDegrees, scale, zIndex, decorationType
                    ) VALUES (
                        'wall-1', 'legacy-p1', 'DESK_SCATTER', 48.5, 96.0,
                        -4.5, 1.1, 3, 'MASKING_TAPE'
                    )
                    """.trimIndent()
                )
            }
            helper.close()

            // 2. 使用真实 Room Builder 加载全链迁移并打开 v4 数据库（触发 Room 完整表结构校验）
            val migratedDb = Room.databaseBuilder(targetContext, FlowCamDatabase::class.java, dbName)
                .addMigrations(
                    FlowCamDatabase.MIGRATION_1_2,
                    FlowCamDatabase.MIGRATION_2_3,
                    FlowCamDatabase.MIGRATION_3_4
                )
                .build()

            try {
                assertEquals(4, migratedDb.openHelper.readableDatabase.version)

                // 3. 核实历史照片所有原始字段及 v2/v3/v4 新增字段默认值完好无损
                val record = migratedDb.photoRecordDao().getById("legacy-p1")
                assertNotNull(record)
                requireNotNull(record)
                assertEquals("content://media/external/images/media/101", record.mediaStoreUri)
                assertEquals("/tmp/thumb.jpg", record.thumbnailPath)
                assertEquals(1700000000000L, record.createdAtEpochMs)
                assertEquals("3:4", record.aspectRatio)
                assertEquals("film", record.filterId)
                assertEquals("classic_white", record.filmStyleId)
                assertEquals("海边日落", record.captionText)
                assertEquals("厦门", record.locationLabel)
                assertEquals("晴", record.weatherLabel)
                assertEquals("第一卷胶片", record.backNote)
                assertEquals("", record.signatureStrokesJson)
                assertEquals(0f, record.framedAspectRatio, 0.0001f)
                assertNull(record.privateSourcePath)
                assertFalse(record.isFavorite)

                // 4. 核实照片墙关联数据完整保留
                val wallItems = migratedDb.photoWallDao().getByPhotoRecordId("legacy-p1")
                assertEquals(1, wallItems.size)
                val wall = wallItems.single()
                assertEquals("wall-1", wall.itemId)
                assertEquals("DESK_SCATTER", wall.wallType)
                assertEquals(48.5f, wall.offsetX, 0.001f)
                assertEquals(96.0f, wall.offsetY, 0.001f)
                assertEquals(-4.5f, wall.rotationDegrees, 0.001f)
                assertEquals(1.1f, wall.scale, 0.001f)
                assertEquals(3, wall.zIndex)
                assertEquals("MASKING_TAPE", wall.decorationType)

                // 5. 核实 E2 原子收藏取反 SQL 在真实 SQLite / Room 下正确执行
                val repo = LocalPhotoLibraryRepository(migratedDb, migratedDb.photoRecordDao(), migratedDb.photoWallDao())
                assertEquals(true, repo.toggleFavorite("legacy-p1"))
                assertTrue(migratedDb.photoRecordDao().getById("legacy-p1")!!.isFavorite)
                assertEquals(false, repo.toggleFavorite("legacy-p1"))
                assertFalse(migratedDb.photoRecordDao().getById("legacy-p1")!!.isFavorite)
                assertNull(repo.toggleFavorite("missing-id"))
            } finally {
                migratedDb.close()
            }
        } finally {
            targetContext.deleteDatabase(dbName)
        }
    }
}
