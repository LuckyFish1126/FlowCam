package com.flowcam.feature.capture

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class ExportQueueTest {

    @Test
    fun moreThanFourTasksOverflowToSpoolAndDrainWithoutLoss() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val startedFirst = CompletableDeferred<Unit>()
        val spoolIds = Collections.synchronizedList(mutableListOf<String>())
        val published = Collections.synchronizedList(mutableListOf<String>())

        val coordinator = ExportQueueCoordinator<String, String>(
            maxInMemory = 4,
            dispatcher = Dispatchers.Default,
            executeInMemory = { id ->
                if (id == "s1") {
                    startedFirst.complete(Unit)
                    gate.await()
                }
                spoolIds.remove(id)
                published.add("mem:$id")
                "ok:$id"
            },
            idOf = { it },
            listPendingSpoolIds = { spoolIds.toList() },
            executeSpoolRecovery = { id ->
                spoolIds.remove(id)
                published.add("spool:$id")
                "recovered:$id"
            }
        )

        val ids = (1..7).map { "s$it" }
        spoolIds.addAll(ids)

        // 先入队 s1 并卡住消费者，再连续塞入 s2..s7，验证内存队列严格不超过 4
        assertTrue(coordinator.enqueue("s1"))
        startedFirst.await()
        assertTrue(coordinator.enqueue("s2"))
        assertTrue(coordinator.enqueue("s3"))
        assertTrue(coordinator.enqueue("s4"))
        assertTrue(coordinator.enqueue("s5"))
        assertFalse("5th queued item beyond in-flight must spill to spool", coordinator.enqueue("s6"))
        assertFalse("6th queued item beyond in-flight must spill to spool", coordinator.enqueue("s7"))
        assertTrue("In-memory queue peak must stay <= 4", coordinator.peakInMemorySize <= 4)

        gate.complete(Unit)
        coordinator.awaitIdleForTest()

        assertEquals(7, published.size)
        assertTrue(published.any { it == "spool:s6" })
        assertTrue(published.any { it == "spool:s7" })
        assertTrue(spoolIds.isEmpty())
    }

    @Test
    fun duplicateWakeupForSameIdDoesNotDoublePublish() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val executions = Collections.synchronizedList(mutableListOf<String>())

        val coordinator = ExportQueueCoordinator<String, String>(
            maxInMemory = 4,
            dispatcher = Dispatchers.Default,
            executeInMemory = { id ->
                started.complete(Unit)
                gate.await()
                executions.add(id)
                id
            },
            idOf = { it },
            listPendingSpoolIds = { emptyList() },
            executeSpoolRecovery = { id ->
                executions.add("recover:$id")
                id
            }
        )

        assertTrue(coordinator.enqueue("dup-1"))
        started.await()
        // 同 ID 重复入队或延迟唤醒应被去重忽略
        assertFalse(coordinator.enqueue("dup-1"))
        coordinator.scheduleSpoolRecovery("dup-1")
        gate.complete(Unit)
        coordinator.awaitIdleForTest()

        assertEquals(listOf("dup-1"), executions)
    }

    @Test
    fun listenerUnregisterStopsCallbacksAndExceptionsDoNotStallQueue() = runBlocking {
        val received = Collections.synchronizedList(mutableListOf<String>())
        val errors = Collections.synchronizedList(mutableListOf<String>())
        val listener = object : ExportQueueCoordinator.Listener<String> {
            override fun onExportSuccess(id: String, result: String) {
                received.add(id)
            }
            override fun onExportFailure(id: String, error: Throwable) {
                errors.add(id)
            }
        }

        val completed = Collections.synchronizedList(mutableListOf<String>())
        val coordinator = ExportQueueCoordinator<String, String>(
            maxInMemory = 4,
            dispatcher = Dispatchers.Default,
            executeInMemory = { id ->
                if (id == "bad") throw IllegalStateException("disk error")
                completed.add(id)
                "ok:$id"
            },
            idOf = { it },
            listPendingSpoolIds = { emptyList() },
            executeSpoolRecovery = { null }
        )

        coordinator.addListener(listener)
        coordinator.enqueue("bad")
        coordinator.enqueue("good-1")
        coordinator.awaitIdleForTest()

        assertEquals(listOf("bad"), errors)
        assertEquals(listOf("good-1"), received)

        // 注销监听者后不再收到回调，但队列依然正常完成后续任务
        coordinator.removeListener(listener)
        coordinator.enqueue("good-2")
        coordinator.awaitIdleForTest()

        assertEquals(listOf("good-1", "good-2"), completed)
        assertEquals(listOf("good-1"), received)
    }

    @Test
    fun interleavedEditBeforeAndDuringExportIsPreserved() = runBlocking {
        val edits = ConcurrentHashMap<String, String>()
        val committed = ConcurrentHashMap<String, String>()
        val midPublish = CompletableDeferred<Unit>()
        val resumePublish = CompletableDeferred<Unit>()

        val coordinator = ExportQueueCoordinator<String, String>(
            maxInMemory = 4,
            dispatcher = Dispatchers.Default,
            executeInMemory = { id ->
                val before = edits[id]
                midPublish.complete(Unit)
                resumePublish.await()
                committed[id] = before ?: "default"
                edits.remove(id, before)
                // 模拟导出完成瞬间读取临界新编辑补写
                edits[id]?.let { latest ->
                    committed[id] = latest
                    edits.remove(id, latest)
                }
                committed.getValue(id)
            },
            idOf = { it },
            listPendingSpoolIds = { emptyList() },
            executeSpoolRecovery = { null }
        )

        edits["shot-1"] = "first-caption"
        coordinator.enqueue("shot-1")
        midPublish.await()
        // 导出进行到一半时用户修改了配文
        edits["shot-1"] = "latest-caption"
        resumePublish.complete(Unit)
        coordinator.awaitIdleForTest()

        assertEquals("latest-caption", committed["shot-1"])
        assertTrue(edits.isEmpty())
    }
}
