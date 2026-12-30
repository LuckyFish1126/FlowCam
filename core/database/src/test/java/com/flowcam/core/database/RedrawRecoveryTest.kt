package com.flowcam.core.database

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream

class RedrawRecoveryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun recovery(
        legacyRoot: File? = null,
        openOutput: (String) -> OutputStream = { File(it).outputStream() }
    ) = RedrawRecovery(
        recoveryDir = File(tempFolder.root, "recovery"),
        quarantineDir = File(tempFolder.root, "quarantine"),
        legacyBackupDir = legacyRoot,
        openInput = { File(it).inputStream() },
        openOutput = openOutput
    )

    @Test
    fun committedJournalOnlyCleansUpEvenIfRoomIsUnavailable() = runBlocking {
        val target = tempFolder.newFile("result.jpg").apply { writeText("旧图") }
        val recovery = recovery()
        recovery.createBackup("p", target.path, "current")
        target.writeText("已提交的新图")
        assertTrue(recovery.markCommitted("p"))
        assertFalse(File(tempFolder.root, "recovery/redraw-p.uri").exists())
        assertTrue(File(tempFolder.root, "recovery/redraw-p.done").exists())
        assertEquals(0, recovery.recoverAllPending { error("已提交日志无须查库") })
        assertEquals("已提交的新图", target.readText())
        assertTrue(recovery.pendingIds().isEmpty())
        assertFalse(recovery.backupFile("p").exists())
    }

    @Test
    fun crashBetweenRoomCommitAndJournalRenamePreservesNewBytes() = runBlocking {
        val target = tempFolder.newFile("result.jpg").apply { writeText("旧图") }
        val recovery = recovery()
        recovery.createBackup("p", target.path, "revision2")
        target.writeText("新图")
        assertEquals(0, recovery.recoverAllPending { throw IOException("暂时无法读取 Room") })
        assertEquals(listOf("p"), recovery.pendingIds())
        assertEquals(0, recovery.recoverAllPending { RedrawRecovery.Target(target.path, "revision2") })
        assertEquals("新图", target.readText())
        assertTrue(recovery.pendingIds().isEmpty())
    }

    @Test
    fun preparedJournalRollsBackWhenRoomStillHasPreviousRevision() = runBlocking {
        val target = tempFolder.newFile("result.jpg").apply { writeText("旧图") }
        val recovery = recovery()
        recovery.createBackup("p", target.path, "revision2")
        target.writeText("尚未提交的新图")
        assertEquals(1, recovery.recoverAllPending { RedrawRecovery.Target(target.path, "revision1") })
        assertEquals("旧图", target.readText())
        assertTrue(recovery.pendingIds().isEmpty())
    }

    @Test
    fun failedDataCleanupLeavesDoneMarkerUntilRetry() = runBlocking {
        val target = tempFolder.newFile("result.jpg").apply { writeText("旧图") }
        val recovery = recovery()
        recovery.createBackup("p", target.path, "current")
        target.writeText("新图")
        assertTrue(recovery.markCommitted("p"))
        // 非空目录无法 delete，模拟首次清理失败。
        val blocked = File(tempFolder.root, "recovery/redraw-p.tries").apply { mkdir() }
        val child = File(blocked, "child").apply { writeText("占用") }
        assertFalse(recovery.complete("p"))
        assertTrue(File(tempFolder.root, "recovery/redraw-p.done").exists())
        assertTrue(child.delete())
        assertEquals(0, recovery.recoverAllPending { null })
        assertEquals("新图", target.readText())
        assertTrue(recovery.pendingIds().isEmpty())
    }

    @Test
    fun orphanWithoutJournalIsIsolatedWithoutWritingTarget() = runBlocking {
        val recovery = recovery { error("孤立备份禁止写回") }
        val backup = recovery.backupFile("orphan-id")
        backup.parentFile!!.mkdirs()
        backup.writeText("未提交日志的备份")
        assertEquals(0, recovery.recoverAllPending { null })
        assertFalse(backup.exists())
        assertTrue(recovery.pendingIds().isEmpty())
        assertEquals(setOf("orphan-id"), recovery.protectedIds())
    }

    @Test
    fun quarantineFailureKeepsJournalAndOriginalBackup() = runBlocking {
        val target = tempFolder.newFile("target.jpg").apply { writeText("原图") }
        val recovery = recovery()
        recovery.createBackup("p", target.path, "current")
        val blocked = tempFolder.newFile("quarantine")
        assertEquals(0, recovery.recoverAllPending { null })
        assertEquals("原图", recovery.backupFile("p").readText())
        assertEquals(listOf("p"), recovery.pendingIds())
        assertTrue(blocked.delete())
        assertEquals(0, recovery.recoverAllPending { null })
        assertTrue(recovery.pendingIds().isEmpty())
        assertEquals(setOf("p"), recovery.protectedIds())
    }

    @Test
    fun crashMidOverwriteRestoresOriginalBytesAndTouchesMediaStore() = runBlocking {
        val recoveryDir = tempFolder.newFolder("redraw-recovery")
        val quarantineDir = tempFolder.newFolder("redraw-corrupted")
        val targetFile = File(tempFolder.root, "photo_original.jpg")
        val originalBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0x33, 0x44)
        targetFile.writeBytes(originalBytes)

        var touchedCount = 0
        val recovery = RedrawRecovery(
            recoveryDir = recoveryDir,
            quarantineDir = quarantineDir,
            openInput = { path -> File(path).inputStream() },
            openOutput = { path -> File(path).outputStream() },
            touchMediaStore = { touchedCount++ }
        )

        recovery.createBackup("p1", targetFile.absolutePath)
        assertEquals(listOf("p1"), recovery.pendingIds())

        // 模拟覆写中途进程被杀：原成品文件被截断损坏
        targetFile.writeBytes(byteArrayOf(0x00))

        val recovered = recovery.recoverAllPending { null }
        assertEquals(1, recovered)
        assertEquals(1, touchedCount)
        assertArrayEquals(originalBytes, targetFile.readBytes())
        assertTrue(recovery.pendingIds().isEmpty())
        assertFalse(recovery.backupFile("p1").exists())
    }

    @Test
    fun legacyFix4BackupInRootDirIsRecoveredOnStartup() = runBlocking {
        val recoveryDir = tempFolder.newFolder("redraw-recovery-legacy")
        val quarantineDir = tempFolder.newFolder("redraw-corrupted-legacy")
        val legacyRoot = tempFolder.newFolder("no-backup-root")
        val targetFile = File(tempFolder.root, "legacy_target.jpg")
        val goodBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x55, 0x66)
        targetFile.writeBytes(byteArrayOf(0x01))
        val legacyBackup = File(legacyRoot, "restore-old42.jpg")
        legacyBackup.writeBytes(goodBytes)

        val recovery = RedrawRecovery(
            recoveryDir = recoveryDir,
            quarantineDir = quarantineDir,
            legacyBackupDir = legacyRoot,
            openInput = { path -> File(path).inputStream() },
            openOutput = { path -> File(path).outputStream() }
        )

        val recovered = recovery.recoverAllPending { id ->
            if (id == "old42") RedrawRecovery.Target(targetFile.absolutePath, updatedAt = legacyBackup.lastModified() - 1) else null
        }
        assertEquals(1, recovered)
        assertArrayEquals(goodBytes, targetFile.readBytes())
        assertFalse(legacyBackup.exists())
    }

    @Test
    fun staleOrUnverifiableLegacyBackupsNeverOverwriteNewerPhotos() = runBlocking {
        val root = tempFolder.newFolder("legacy")
        val target = tempFolder.newFile("result.jpg").apply { writeText("新图") }
        val recovery = recovery(root)
        val times = listOf(0L, 1_000L, 2_000L)
        times.forEachIndexed { i, _ ->
            File(root, "restore-$i.jpg").apply {
                writeText("旧图")
                assertTrue(setLastModified(1_000L))
            }
        }
        assertEquals(0, recovery.recoverAllPending { RedrawRecovery.Target(target.path, updatedAt = times[it.toInt()]) })
        assertEquals("新图", target.readText())
        assertTrue(root.listFiles().orEmpty().isEmpty())
        assertEquals(setOf("0", "1", "2"), recovery.protectedIds())
    }

    @Test
    fun legacyRestoreStopsAfterThreeFailedWritesAcrossRestarts() = runBlocking {
        val root = tempFolder.newFolder("legacy")
        val file = File(root, "restore-old.jpg").apply { writeText("待回滚") }
        var writes = 0
        repeat(5) {
            val recovery = recovery(root) {
                writes++
                throw IOException("磁盘写入失败")
            }
            assertEquals(0, recovery.recoverAllPending { RedrawRecovery.Target("uri", updatedAt = 1L) })
        }
        assertEquals(3, writes)
        assertFalse(file.exists())
        assertTrue(File(tempFolder.root, "quarantine/restore-old.reason.txt").exists())
    }

    @Test
    fun repeatedWriteFailureQuarantinesBackupWithoutBlockingFutureRedraw() = runBlocking {
        val recoveryDir = tempFolder.newFolder("redraw-recovery-q")
        val quarantineDir = tempFolder.newFolder("redraw-corrupted-q")
        val targetFile = File(tempFolder.root, "disk_full.jpg")
        val originalBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x77, 0x88.toByte())
        targetFile.writeBytes(originalBytes)

        var failWrites = true
        val recovery = RedrawRecovery(
            recoveryDir = recoveryDir,
            quarantineDir = quarantineDir,
            openInput = { path -> File(path).inputStream() },
            openOutput = { path ->
                if (failWrites) throw IOException("ENOSPC simulated")
                File(path).outputStream()
            }
        )

        recovery.createBackup("p2", targetFile.absolutePath)
        repeat(RedrawRecovery.MAX_RECOVERY_ATTEMPTS) {
            assertEquals(0, recovery.recoverAllPending { null })
        }

        // 达到上限后应隔离至 corrupted，避免启动死循环并解除对后续重绘的阻塞
        assertTrue(recovery.pendingIds().isEmpty())
        assertTrue(File(quarantineDir, "restore-p2.reason.txt").exists())
        assertTrue(quarantineDir.listFiles().orEmpty().any { it.extension == "jpg" })

        failWrites = false
        val newBackup = recovery.createBackup("p2", targetFile.absolutePath)
        assertTrue(newBackup.isFile)
        recovery.complete("p2")
        assertTrue(recovery.pendingIds().isEmpty())
    }

    @Test
    fun failedBackupCreationLeavesNoDanglingJournalOrTempFiles() {
        val recoveryDir = tempFolder.newFolder("redraw-recovery-fail")
        val quarantineDir = tempFolder.newFolder("redraw-corrupted-fail")
        val recovery = RedrawRecovery(
            recoveryDir = recoveryDir,
            quarantineDir = quarantineDir,
            openInput = { throw IOException("permission denied") },
            openOutput = { throw IOException("unreachable") }
        )

        var failed = false
        try {
            recovery.createBackup("p3", "content://media/external/images/media/999")
        } catch (_: IOException) {
            failed = true
        }
        assertTrue(failed)
        assertTrue(recovery.pendingIds().isEmpty())
        assertTrue(recoveryDir.listFiles().orEmpty().isEmpty())
    }
}
