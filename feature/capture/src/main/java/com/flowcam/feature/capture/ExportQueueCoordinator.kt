package com.flowcam.feature.capture

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 有界内存导出队列协调器（D2 核心）：
 * - 内存排队上限固定为 [maxInMemory]（默认 4），超限任务不持有大对象、不派生无限等待协程，
 *   交由磁盘持久化 spool 串行补消费；
 * - 单一后台消费者协程顺序排空，对同一任务 ID 自动去重防止重复发布；
 * - 监听者可随时注销（供 ViewModel.onCleared 解绑），避免应用级单例持有已销毁的 ViewModel；
 * - 单条任务抛出异常不影响后续队列与 spool 持续消费。
 */
internal class ExportQueueCoordinator<T, R>(
    private val maxInMemory: Int = MAX_IN_MEMORY_QUEUE,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val executeInMemory: suspend (T) -> R,
    private val idOf: (T) -> String,
    private val listPendingSpoolIds: suspend () -> List<String>,
    private val executeSpoolRecovery: suspend (String) -> R?
) {
    interface Listener<R> {
        fun onExportSuccess(id: String, result: R)
        fun onExportFailure(id: String, error: Throwable)
    }

    companion object {
        const val MAX_IN_MEMORY_QUEUE = 4
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val queue = ArrayDeque<T>()
    private val trackedIds = HashSet<String>()
    private val lateRecoveryIds = ArrayDeque<String>()
    private var spoolOverflow = false
    private var workerJob: Job? = null

    private val listeners = CopyOnWriteArraySet<Listener<R>>()

    @Volatile
    var peakInMemorySize: Int = 0
        private set

    fun addListener(listener: Listener<R>) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener<R>) {
        listeners.remove(listener)
    }

    /**
     * 入队任务：内存队列未满（<4）时直接入队；已满时仅置 spool 溢出标志，由单消费者从磁盘串行恢复。
     * 返回 true 表示进入内存队列，false 表示溢出至磁盘 spool 或重复 ID 已忽略。
     */
    fun enqueue(item: T): Boolean {
        val id = idOf(item)
        val acceptedInMemory: Boolean
        synchronized(lock) {
            if (id in trackedIds) {
                return false
            }
            if (queue.size < maxInMemory) {
                queue.addLast(item)
                trackedIds.add(id)
                if (queue.size > peakInMemorySize) peakInMemorySize = queue.size
                acceptedInMemory = true
            } else {
                spoolOverflow = true
                acceptedInMemory = false
            }
            ensureWorkerLocked()
        }
        return acceptedInMemory
    }

    /** 唤醒磁盘 spool 恢复（如启动扫描或拍照超时后迟到落盘） */
    fun scheduleSpoolRecovery(specificId: String? = null) {
        synchronized(lock) {
            if (specificId != null) {
                if (specificId !in trackedIds && specificId !in lateRecoveryIds) {
                    lateRecoveryIds.addLast(specificId)
                }
            } else {
                spoolOverflow = true
            }
            ensureWorkerLocked()
        }
    }

    private fun ensureWorkerLocked() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch {
            drainLoop()
        }
    }

    private suspend fun drainLoop() {
        while (true) {
            // 1. 优先消费内存队列
            val nextItem: T? = synchronized(lock) {
                if (queue.isNotEmpty()) queue.removeFirst() else null
            }
            if (nextItem != null) {
                val id = idOf(nextItem)
                try {
                    val result = executeInMemory(nextItem)
                    notifySuccess(id, result)
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    notifyFailure(id, e)
                } finally {
                    synchronized(lock) { trackedIds.remove(id) }
                }
                continue
            }

            // 2. 处理点名延迟恢复任务（如拍照超时后迟到落盘）
            val lateId: String? = synchronized(lock) {
                while (lateRecoveryIds.isNotEmpty()) {
                    val candidate = lateRecoveryIds.removeFirst()
                    if (candidate !in trackedIds) {
                        trackedIds.add(candidate)
                        return@synchronized candidate
                    }
                }
                null
            }
            if (lateId != null) {
                runSpoolItem(lateId)
                continue
            }

            // 3. 若发生内存队列超限或启动恢复，扫描 spool 串行排空
            val shouldScanSpool = synchronized(lock) {
                if (spoolOverflow) {
                    spoolOverflow = false
                    true
                } else {
                    false
                }
            }
            if (shouldScanSpool) {
                val pending = runCatching { listPendingSpoolIds() }.getOrDefault(emptyList())
                for (id in pending) {
                    val claimed = synchronized(lock) {
                        if (id in trackedIds) false
                        else {
                            trackedIds.add(id)
                            true
                        }
                    }
                    if (claimed) {
                        runSpoolItem(id)
                    }
                }
                continue
            }

            // 4. 双队列皆空，原子检查退出
            val done = synchronized(lock) {
                if (queue.isEmpty() && lateRecoveryIds.isEmpty() && !spoolOverflow) {
                    workerJob = null
                    true
                } else {
                    false
                }
            }
            if (done) return
        }
    }

    private suspend fun runSpoolItem(id: String) {
        try {
            val result = executeSpoolRecovery(id)
            if (result != null) {
                notifySuccess(id, result)
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            notifyFailure(id, e)
        } finally {
            synchronized(lock) { trackedIds.remove(id) }
        }
    }

    private fun notifySuccess(id: String, result: R) {
        for (l in listeners) {
            runCatching { l.onExportSuccess(id, result) }
        }
    }

    private fun notifyFailure(id: String, error: Throwable) {
        for (l in listeners) {
            runCatching { l.onExportFailure(id, error) }
        }
    }

    internal suspend fun awaitIdleForTest() {
        while (true) {
            val job = synchronized(lock) { workerJob } ?: return
            job.join()
            val stillBusy = synchronized(lock) {
                queue.isNotEmpty() || lateRecoveryIds.isNotEmpty() || spoolOverflow || workerJob?.isActive == true
            }
            if (!stillBusy) return
        }
    }
}
