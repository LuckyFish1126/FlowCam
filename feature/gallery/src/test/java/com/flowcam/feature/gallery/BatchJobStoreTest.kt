package com.flowcam.feature.gallery

import com.flowcam.core.common.BatchItemIssue
import com.flowcam.core.common.BatchTaskKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BatchJobStoreTest {

    @Test
    fun roundTripsRestyleAndMetadataPatchWithSpecialCharacters() {
        val dir = Files.createTempDirectory("flowcam-batch-store").toFile()
        try {
            val store = BatchJobStore(dir)
            val restyle = PersistedBatchJob(
                taskId = "restyle-1",
                kind = BatchTaskKind.RESTYLE,
                photoIds = listOf("p1", "p2", "p3"),
                doneIds = listOf("p1"),
                failedItems = listOf(BatchItemIssue("p2", "写入失败\t重试")),
                skippedItems = listOf(BatchItemIssue("p3", "无私有底片\n跳过")),
                targetStyleId = "black_cinema",
                stage = PersistedBatchJob.STAGE_RUNNING,
                updatedAtMs = 1_700_000_000L
            )
            store.save(restyle)
            val loadedRestyle = store.loadPending()
            assertEquals(restyle, loadedRestyle)

            val edit = PersistedBatchJob(
                taskId = "edit-2",
                kind = BatchTaskKind.EDIT_METADATA,
                photoIds = listOf("a", "b"),
                doneIds = emptyList(),
                metadataPatch = BatchMetadataPatch(
                    applyCaption = true,
                    caption = "秋日\t午后\\散步",
                    applyLocation = true,
                    location = "上海",
                    applyWeather = false,
                    weather = "",
                    applyBackNote = true,
                    backNote = "第一行\n第二行"
                ),
                stage = PersistedBatchJob.STAGE_RUNNING,
                updatedAtMs = 1_700_000_123L
            )
            store.save(edit)
            val loadedEdit = store.loadPending()
            assertEquals(edit, loadedEdit)

            store.clear()
            assertNull(store.loadPending())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun quarantinesCorruptBatchJobFileInsteadOfCrashing() {
        val dir = Files.createTempDirectory("flowcam-batch-corrupt").toFile()
        try {
            val store = BatchJobStore(dir)
            File(dir, "active-batch.v1").writeText("GARBAGE_TRUNCATED_FILE\nkind=UNKNOWN\n", Charsets.UTF_8)
            assertNull(store.loadPending())
            val files = dir.listFiles().orEmpty()
            assertNotNull(files.firstOrNull { it.name.startsWith("corrupted-batch-") })
            assertTrue(files.none { it.name == "active-batch.v1" })
        } finally {
            dir.deleteRecursively()
        }
    }
}
