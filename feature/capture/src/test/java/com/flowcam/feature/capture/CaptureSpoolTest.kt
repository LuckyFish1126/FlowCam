package com.flowcam.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CaptureSpoolTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun failedLedgerCleanupBlocksRepublishUntilAllOutputsGone() {
        val pending = tempFolder.newFolder("ledger")
        val old = listOf("content://media/101", "content://media/102", "content://media/103")
        val photos = old.toMutableSet()
        val calls = mutableListOf<String>()
        var blocked = true
        val spool = CaptureSpool(pending, tempFolder.newFolder("bad")) { uri ->
            calls += uri
            when {
                blocked && uri == old[0] -> false
                blocked && uri == old[1] -> throw SecurityException()
                else -> photos.remove(uri) || uri !in photos
            }
        }
        val id = "pending"
        File(pending, "$id.json").writeText("{}")
        spool.file(id).writeBytes(byteArrayOf(1))
        old.forEach { spool.track(id, it) }
        assertEquals(2, spool.clearLedgerUris(id))
        assertEquals(old, calls)
        spool.quarantine(id, "仍有成品尚未删除")
        assertEquals(listOf(id), spool.pending())
        assertTrue(spool.file(id).exists())
        assertTrue(File(pending, "$id.uris").exists())
        blocked = false
        assertEquals(0, spool.clearLedgerUris(id))
        assertTrue(photos.isEmpty())
        assertFalse(File(pending, "$id.uris").exists())
        assertEquals(0, spool.clearLedgerUris(id))
    }

    @Test
    fun committedLedgerMustNeverDeletePublishedOutputs() {
        val pending = tempFolder.newFolder("committed")
        var calls = 0
        val spool = CaptureSpool(pending, tempFolder.newFolder("bad")) { calls++; true }
        spool.track("published", "content://media/104")
        spool.complete("published")
        assertEquals(0, calls)
        assertFalse(File(pending, "published.uris").exists())
    }

    @Test
    fun quarantinePreservesNonEmptySourceAndRemovesPendingJob() {
        val pendingDir = tempFolder.newFolder("pending")
        val corruptedDir = tempFolder.newFolder("corrupted")
        val spool = CaptureSpool(pendingDir, corruptedDir) { true }

        val id = "shot-corrupt-1"
        File(pendingDir, "$id.json").writeText("{broken json")
        spool.file(id).writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02))

        assertEquals(listOf(id), spool.pending())
        assertEquals(1, spool.incrementAttempts(id))
        assertEquals(2, spool.incrementAttempts(id))
        assertEquals(3, spool.incrementAttempts(id))

        spool.quarantine(id, "corrupt_job_json")

        assertTrue("Quarantined job must no longer appear in pending", spool.pending().isEmpty())
        assertFalse(spool.file(id).exists())
        val savedCorrupt = File(corruptedDir, "shot-$id.jpg")
        assertTrue("Non-empty raw bytes should be preserved in corrupted dir", savedCorrupt.exists())
        assertEquals(4L, savedCorrupt.length())
        assertTrue(File(corruptedDir, "$id.reason.txt").readText().contains("corrupt_job_json"))
    }

    @Test
    fun quarantineDeletesEmptySourceAndCompleteCleansAllArtifacts() {
        val pendingDir = tempFolder.newFolder("pending2")
        val corruptedDir = tempFolder.newFolder("corrupted2")
        val spool = CaptureSpool(pendingDir, corruptedDir) { true }

        val emptyId = "shot-empty"
        File(pendingDir, "$emptyId.json").writeText("{}")
        spool.file(emptyId).writeBytes(ByteArray(0))
        spool.quarantine(emptyId, "empty")
        assertFalse("0-byte file should not clutter corrupted dir", File(corruptedDir, "shot-$emptyId.jpg").exists())
        assertTrue(spool.pending().isEmpty())

        val okId = "shot-ok"
        File(pendingDir, "$okId.json").writeText("{}")
        File(pendingDir, "$okId.json.tmp").writeText("{}")
        spool.file(okId).writeBytes(byteArrayOf(1, 2, 3))
        spool.incrementAttempts(okId)
        spool.complete(okId)
        assertTrue(spool.pending().isEmpty())
        assertFalse(spool.file(okId).exists())
        assertFalse(File(pendingDir, "$okId.json.tmp").exists())
    }
}
