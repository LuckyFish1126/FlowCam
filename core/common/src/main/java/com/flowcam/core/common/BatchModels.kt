package com.flowcam.core.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 批量相册后台任务类型 */
enum class BatchTaskKind(val label: String) {
    RESTYLE("批量换相纸"),
    EDIT_METADATA("批量改背面与配文"),
    EXPORT_PNG("批量导出 PNG"),
    DELETE_SYSTEM("批量永久删除")
}

/** 批量任务中被跳过或失败的单张明细 */
data class BatchItemIssue(
    val photoId: String,
    val reason: String
)

/**
 * 批量任务状态机（应用级托管，退出相册后仍继续运行，支持张间取消与失败清单重试）。
 */
data class BatchState(
    val taskId: String = "",
    val kind: BatchTaskKind? = null,
    val running: Boolean = false,
    val cancelled: Boolean = false,
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val failedItems: List<BatchItemIssue> = emptyList(),
    val skippedItems: List<BatchItemIssue> = emptyList(),
    val summaryText: String = "",
    val canRetryFailed: Boolean = false
) {
    val processed: Int get() = done + failed + skipped
    val progressFraction: Float get() = if (total <= 0) 0f else (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    val isActiveOrHasReport: Boolean get() = kind != null && (running || total > 0)
}

/** 跨页面共享批量任务进度总线（供 CaptureScreen 轻量进度胶囊实时感知，零跨 feature 模块耦合） */
object BatchProgressBus {
    private val _state = MutableStateFlow(BatchState())
    val state: StateFlow<BatchState> = _state.asStateFlow()

    fun update(state: BatchState) {
        _state.value = state
    }

    fun clear() {
        _state.value = BatchState()
    }
}
