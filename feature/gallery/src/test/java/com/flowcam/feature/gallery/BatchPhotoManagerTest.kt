package com.flowcam.feature.gallery

import com.flowcam.core.common.BatchItemIssue
import com.flowcam.core.common.BatchProgressBus
import com.flowcam.core.common.BatchTaskKind
import com.flowcam.feature.instantfilm.InstantFilmMetadata
import com.flowcam.feature.instantfilm.InstantFilmSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class BatchPhotoManagerTest {

    @Test
    fun metadataPatchOnlyOverwritesEnabledFieldsAndSupportsExplicitClear() {
        val original = InstantFilmSession(
            captureId = "p1",
            savedMediaUri = "file:///p1.jpg",
            aspectRatioLabel = "3:4",
            aspectRatioFloat = 0.75f,
            filterName = "胶片",
            styleId = "classic_white",
            metadata = InstantFilmMetadata(
                dateText = "2026-12-29",
                caption = "旧配文",
                weatherText = "多云",
                locationText = "上海",
                backNote = "旧备注"
            )
        )
        val patch = BatchMetadataPatch(
            applyCaption = false,
            caption = "不应写入",
            applyLocation = true,
            location = "  杭州  ",
            applyWeather = true,
            weather = "", // 开启且留空 = 显式清空
            applyBackNote = false,
            backNote = "不应覆盖"
        )
        val updated = patch.applyTo(original)
        assertEquals("旧配文", updated.metadata.caption)
        assertEquals("杭州", updated.metadata.locationText)
        assertEquals("", updated.metadata.weatherText)
        assertEquals("旧备注", updated.metadata.backNote)
    }

    @Test
    fun batchTracksDoneSkippedFailedAndRetriesOnlyFailedItems() = runBlocking {
        BatchProgressBus.clear()
        var notifications = 0
        var secondRun = false
        val manager = BatchPhotoManager(
            appContext = null,
            library = null,
            dispatcher = Dispatchers.Unconfined,
            notifier = BatchNotifier(
                post = { _, _, _, _, _ -> notifications++ },
                clearAll = {}
            )
        )

        lateinit var runBatch: (List<String>) -> Unit
        runBatch = { ids ->
            manager.launchBatch(
                kind = BatchTaskKind.RESTYLE,
                photoIds = ids,
                retryFactory = runBatch
            ) { id ->
                when (id) {
                    "ok1" -> RedrawOneResult.Success
                    "skip1" -> RedrawOneResult.Skipped("无私有底片，无法重绘")
                    "fail1" -> if (!secondRun) RedrawOneResult.Failed("空间不足") else RedrawOneResult.Success
                    else -> RedrawOneResult.Success
                }
            }
        }

        runBatch(listOf("ok1", "skip1", "fail1"))
        manager.awaitIdleForTest()

        val first = manager.state.value
        assertFalse(first.running)
        assertEquals(3, first.total)
        assertEquals(1, first.done)
        assertEquals(1, first.skipped)
        assertEquals(1, first.failed)
        assertTrue(first.canRetryFailed)
        assertEquals(listOf("fail1"), first.failedItems.map { it.photoId })
        assertEquals(listOf("skip1"), first.skippedItems.map { it.photoId })
        assertEquals("无私有底片，无法重绘", first.skippedItems.first().reason)
        assertTrue(notifications >= 4)
        assertEquals(first, BatchProgressBus.state.value)

        // 重试仅执行失败项 fail1，不再重跑 ok1/skip1
        secondRun = true
        assertTrue(manager.retryFailed())
        manager.awaitIdleForTest()

        val retried = manager.state.value
        assertEquals(1, retried.total)
        assertEquals(1, retried.done)
        assertEquals(0, retried.failed)
        assertEquals(0, retried.skipped)
        assertFalse(retried.canRetryFailed)
        manager.dismissReport()
        assertFalse(BatchProgressBus.state.value.isActiveOrHasReport)
    }

    @Test
    fun singleAndBatchShareGateAndUnexpectedErrorEndsTask() = runBlocking {
        var lastTitle = ""
        val manager = BatchPhotoManager(
            appContext = null,
            library = null,
            dispatcher = Dispatchers.Unconfined,
            notifier = BatchNotifier(
                post = { title, _, _, _, _ -> lastTitle = title },
                clearAll = {}
            )
        )
        assertTrue(manager.operationInProgress.compareAndSet(false, true))
        assertFalse(manager.launchBatch(BatchTaskKind.EXPORT_PNG, listOf("busy")) { RedrawOneResult.Success })
        manager.operationInProgress.set(false)
        assertTrue(manager.launchBatch(BatchTaskKind.EXPORT_PNG, listOf("bad", "unprocessed")) {
            throw AssertionError("注入单项异常")
        })
        manager.awaitIdleForTest()

        assertFalse(manager.isRunning())
        assertFalse(manager.state.value.cancelled)
        assertTrue(manager.state.value.summaryText.contains("异常中断"))
        assertTrue(lastTitle.contains("异常中断"))
        assertEquals("bad", manager.state.value.failedItems.single().photoId)
        assertFalse(manager.operationInProgress.get())
        assertTrue(manager.launchBatch(BatchTaskKind.EXPORT_PNG, listOf("again")) { RedrawOneResult.Success })
        manager.awaitIdleForTest()
        assertEquals(1, manager.state.value.done)
        manager.dismissReport()
    }

    @Test
    fun cancelBetweenItemsPreservesCompletedWorkAndRejectsOverlap() = runBlocking {
        BatchProgressBus.clear()
        val gate = CompletableDeferred<Unit>()
        val startedFirst = CompletableDeferred<Unit>()
        val processed = mutableListOf<String>()

        val manager = BatchPhotoManager(
            appContext = null,
            library = null,
            dispatcher = Dispatchers.Default,
            notifier = BatchNotifier(post = { _, _, _, _, _ -> }, clearAll = {})
        )

        val launched = manager.launchBatch(
            kind = BatchTaskKind.EXPORT_PNG,
            photoIds = listOf("a", "b", "c")
        ) { id ->
            processed.add(id)
            if (id == "a") {
                startedFirst.complete(Unit)
                gate.await()
            }
            RedrawOneResult.Success
        }
        assertTrue(launched)
        startedFirst.await()

        // 运行期间拒绝并发启动第二个批量任务
        assertFalse(manager.launchBatch(BatchTaskKind.RESTYLE, listOf("x")) { RedrawOneResult.Success })

        assertFalse(manager.operationInProgress.compareAndSet(false, true))

        // 请求取消并放行当前正在处理的第 1 张，后续 b/c 应被跳过不再执行
        manager.cancelActiveBatch()
        gate.complete(Unit)
        manager.awaitIdleForTest()

        val finalState = manager.state.value
        assertFalse(finalState.running)
        assertTrue(finalState.cancelled)
        assertEquals(1, finalState.done)
        assertEquals(listOf("a"), processed)
        manager.dismissReport()
    }

    @Test
    fun startupRecoveryNeverAutoRunsDeleteAndSupportsAbandonAndResume() = runBlocking {
        val dir = Files.createTempDirectory("flowcam-batch-mgr").toFile()
        try {
            val store = BatchJobStore(dir)
            val savedDelete = PersistedBatchJob(
                taskId = "del-1",
                kind = BatchTaskKind.DELETE_SYSTEM,
                photoIds = listOf("p1", "p2", "p3"),
                doneIds = listOf("p1"),
                failedItems = emptyList(),
                skippedItems = emptyList()
            )
            store.save(savedDelete)

            var clearedOnStartup = 0
            var recoveredPending = 0
            val manager = BatchPhotoManager(
                appContext = null,
                library = null,
                dispatcher = Dispatchers.Unconfined,
                jobStore = store,
                notifier = BatchNotifier(post = { _, _, _, _, _ -> }, clearAll = { clearedOnStartup++ }),
                recoverPendingPrints = { recoveredPending++; true }
            )

            // 启动检查不自动运行永久删除，只暴露 pendingRecovery 给 UI
            manager.checkPendingRecovery()
            assertEquals(1, clearedOnStartup)
            assertFalse(manager.isRunning())
            assertEquals("del-1", manager.pendingRecovery.value?.taskId)
            assertEquals(listOf("p2", "p3"), manager.pendingRecovery.value?.remainingIds)

            // 放弃后清理持久化任务并进入已放弃终态
            manager.abandonPendingBatch()
            manager.awaitIdleForTest()
            assertNull(manager.pendingRecovery.value)
            assertNull(store.loadPending())
            assertTrue(manager.state.value.summaryText.contains("已放弃"))

            // 模拟 EXPORT_PNG 中途强杀：beforeResume 失败时必须阻止重复导出并保留恢复卡片
            val savedExport = PersistedBatchJob(
                taskId = "png-task-1",
                kind = BatchTaskKind.EXPORT_PNG,
                photoIds = listOf("a", "b", "c"),
                doneIds = listOf("a"),
                skippedItems = listOf(BatchItemIssue("s0", "无底片"))
            )
            store.save(savedExport)
            val executed = mutableListOf<String>()
            val blocked = manager.launchPersistedBatch(
                job = savedExport,
                beforeResume = { false }
            ) { id ->
                executed.add(id)
                RedrawOneResult.Success
            }
            assertTrue(blocked)
            manager.awaitIdleForTest()
            assertTrue(executed.isEmpty())
            assertNotNull(manager.pendingRecovery.value)
            assertNotNull(store.loadPending())

            // beforeResume 成功后只执行剩余 b、c，跳过已完成的 a
            assertTrue(
                manager.launchPersistedBatch(
                    job = savedExport,
                    beforeResume = { recoveredPending++; true }
                ) { id ->
                    executed.add(id)
                    RedrawOneResult.Success
                }
            )
            manager.awaitIdleForTest()
            assertEquals(listOf("b", "c"), executed)
            assertEquals(3, manager.state.value.done)
            assertEquals(1, recoveredPending)
            assertNull(store.loadPending())
            assertNull(manager.pendingRecovery.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deterministicBatchPngRecordIdIsStableAndUniquePerTaskAndPhoto() {
        val id1 = deterministicBatchPngRecordId("task-A", "photo-1")
        val id2 = deterministicBatchPngRecordId("task-A", "photo-1")
        val otherPhoto = deterministicBatchPngRecordId("task-A", "photo-2")
        val otherTask = deterministicBatchPngRecordId("task-B", "photo-1")
        assertEquals(id1, id2)
        assertNotEquals(id1, otherPhoto)
        assertNotEquals(id1, otherTask)
    }
}
