package com.flowcam.feature.gallery

import com.flowcam.core.database.entity.PhotoRecordEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class GalleryDateGroupsTest {
    private fun photo(id: String, timestamp: String) = PhotoRecordEntity(
        id = id,
        mediaStoreUri = "content://media/$id",
        createdAtEpochMs = Instant.parse(timestamp).toEpochMilli(),
        aspectRatio = "3:4",
        filterId = "ORIGINAL",
        filmStyleId = "classic_white"
    )

    @Test
    fun timelineAndCalendarUseLocalMidnightAndPreserveRepositoryOrder() {
        val photos = listOf(
            photo("new", "2026-12-29T16:10:00Z"),
            photo("midnight", "2026-12-29T16:00:00Z"),
            photo("older", "2026-12-29T15:59:59Z")
        )
        val groups = groupGalleryByDate(photos, ZoneOffset.ofHours(8))
        val day = LocalDate.of(2026, 12, 30)
        assertEquals(listOf(day, day.minusDays(1)), groups.keys.toList())
        assertEquals(listOf("new", "midnight"), groups.getValue(day).map { it.id })
        assertEquals(photos, groups.values.flatten())
        assertEquals(1, groupGalleryByDate(photos, ZoneOffset.UTC).size)
    }
}
