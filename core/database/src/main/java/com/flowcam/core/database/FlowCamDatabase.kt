package com.flowcam.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flowcam.core.database.dao.PhotoRecordDao
import com.flowcam.core.database.dao.PhotoWallDao
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.PhotoWallItemEntity

@Database(
    entities = [PhotoRecordEntity::class, PhotoWallItemEntity::class],
    version = 4,
    exportSchema = true
)
abstract class FlowCamDatabase : RoomDatabase() {
    abstract fun photoRecordDao(): PhotoRecordDao
    abstract fun photoWallDao(): PhotoWallDao

    companion object {
        private const val DATABASE_NAME = "flowcam.db"

        /**
         * v1 -> v2 显式无损迁移：为 photo_records 增加手写签名持久化字段 signatureStrokesJson。
         * 严禁使用 fallbackToDestructiveMigration()，避免版本升级误清用户相册记录与照片墙布局。
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE photo_records ADD COLUMN signatureStrokesJson TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photo_records ADD COLUMN framedAspectRatio REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE photo_records ADD COLUMN privateSourcePath TEXT")
            }
        }

        /** v3 -> v4 显式无损迁移：增加收藏字段 isFavorite（默认 0） */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photo_records ADD COLUMN isFavorite INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun create(context: Context): FlowCamDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                FlowCamDatabase::class.java,
                DATABASE_NAME
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
        }
    }
}
