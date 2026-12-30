package com.flowcam.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "photo_records")
data class PhotoRecordEntity(
    @PrimaryKey
    val id: String,
    val mediaStoreUri: String,
    val thumbnailPath: String? = null,
    val createdAtEpochMs: Long,
    val aspectRatio: String,
    val filterId: String,
    val filmStyleId: String,
    val captionText: String = "",
    val locationLabel: String = "",
    val weatherLabel: String = "",
    val backNote: String = "",
    val gradingParamsJson: String = "{}",
    @ColumnInfo(defaultValue = "")
    val signatureStrokesJson: String = "",
    @ColumnInfo(defaultValue = "0") val framedAspectRatio: Float = 0f,
    val privateSourcePath: String? = null,
    @ColumnInfo(defaultValue = "0") val isFavorite: Boolean = false
)

@Entity(tableName = "photo_wall_items")
data class PhotoWallItemEntity(
    @PrimaryKey
    val itemId: String,
    val photoRecordId: String,
    val wallType: String,
    val offsetX: Float,
    val offsetY: Float,
    val rotationDegrees: Float,
    val scale: Float,
    val zIndex: Int,
    val decorationType: String = "NONE"
)


val PhotoRecordEntity.displayRatio: Float
    get() = framedAspectRatio.takeIf { it > 0f } ?: 1f
