package com.flowcam.core.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * FlowCam 核心 11 态有限状态机（FSM）。
 * 禁止使用多个相互冲突的布尔变量控制核心交互与动画阶段。
 */
sealed interface FlowCamState {
    /** 1. 顶部流体胶囊收起态 */
    data object Collapsed : FlowCamState

    /** 2. 用户跟手拖动胶囊/取景器形变中 */
    data class Dragging(val progress: Float) : FlowCamState

    /** 3. 松手后弹簧动画自动展开或回弹中 */
    data class Expanding(
        val targetExpanded: Boolean,
        val initialProgress: Float
    ) : FlowCamState

    /** 4. 完整腰平取景器实时预览态 */
    data object Preview : FlowCamState

    /** 5. 参数/滤镜/二维调色调整态 */
    data class Adjusting(val activePanel: AdjustmentPanel) : FlowCamState

    /** 6. 快门触发与拍照捕获态 */
    data class Capturing(val captureId: String) : FlowCamState

    /** 7. 拍立得机械吐片动画态 */
    data class Ejecting(
        val captureId: String,
        val progress: Float = 0f
    ) : FlowCamState

    /** 8. 相纸渐进显影态 */
    data class Developing(
        val captureId: String,
        val durationSeconds: Int,
        val progress: Float = 0f
    ) : FlowCamState

    /** 9. 成品拍立得照片交互预览/签名/导出态 */
    data class Reviewing(val captureId: String) : FlowCamState

    /** 10. 独立相册与照片墙管理态 */
    data class Gallery(val returnToExpanded: Boolean = true) : FlowCamState

    /** 11. 异常恢复态 */
    data class Error(
        val code: FlowCamErrorCode,
        val message: String,
        val recoverable: Boolean = true
    ) : FlowCamState
}

sealed interface FlowCamEvent {
    data object TapCapsule : FlowCamEvent
    data class StartDrag(val initialProgress: Float) : FlowCamEvent
    data class UpdateDrag(val progress: Float) : FlowCamEvent
    data class ReleaseDrag(
        val progress: Float,
        val velocityY: Float
    ) : FlowCamEvent
    data object AnimationSettled : FlowCamEvent
    data object CollapseCapsule : FlowCamEvent
    data class OpenAdjustment(val panel: AdjustmentPanel) : FlowCamEvent
    data object CloseAdjustment : FlowCamEvent
    data class TriggerShutter(val captureId: String) : FlowCamEvent
    data object CaptureFrameReady : FlowCamEvent
    data class UpdateEjectionProgress(val progress: Float) : FlowCamEvent
    data class EjectionCompleted(val developingDurationSeconds: Int) : FlowCamEvent
    data class UpdateDevelopmentProgress(val progress: Float) : FlowCamEvent
    data object DevelopmentCompleted : FlowCamEvent
    data object ReturnToPreview : FlowCamEvent
    data object OpenGallery : FlowCamEvent
    data object CloseGallery : FlowCamEvent
    data class ReportError(
        val code: FlowCamErrorCode,
        val message: String,
        val recoverable: Boolean = true
    ) : FlowCamEvent
    data object RecoverFromError : FlowCamEvent
}

object FlowCamStateMachine {
    private const val EXPAND_PROGRESS_THRESHOLD = 0.52f
    private const val FLING_VELOCITY_THRESHOLD = 650f

    /**
     * 纯函数状态转移表：确保所有非法跳转被安全忽略，不产生中间脏状态。
     */
    fun reduce(current: FlowCamState, event: FlowCamEvent): FlowCamState {
        if (event is FlowCamEvent.ReportError) {
            return FlowCamState.Error(
                code = event.code,
                message = event.message,
                recoverable = event.recoverable
            )
        }

        return when (current) {
            FlowCamState.Collapsed -> when (event) {
                FlowCamEvent.TapCapsule -> FlowCamState.Expanding(
                    targetExpanded = true,
                    initialProgress = 0f
                )
                is FlowCamEvent.StartDrag -> FlowCamState.Dragging(
                    progress = event.initialProgress.coerceIn(0f, 1f)
                )
                FlowCamEvent.OpenGallery -> FlowCamState.Gallery(returnToExpanded = false)
                else -> current
            }

            is FlowCamState.Dragging -> when (event) {
                is FlowCamEvent.UpdateDrag -> FlowCamState.Dragging(
                    progress = event.progress.coerceIn(0f, 1f)
                )
                is FlowCamEvent.ReleaseDrag -> {
                    val clamped = event.progress.coerceIn(0f, 1f)
                    val shouldExpand = when {
                        event.velocityY > FLING_VELOCITY_THRESHOLD -> true
                        event.velocityY < -FLING_VELOCITY_THRESHOLD -> false
                        else -> clamped >= EXPAND_PROGRESS_THRESHOLD
                    }
                    FlowCamState.Expanding(
                        targetExpanded = shouldExpand,
                        initialProgress = clamped
                    )
                }
                else -> current
            }

            is FlowCamState.Expanding -> when (event) {
                // 支持动画中途被手指再次接管（跟手中断）
                is FlowCamEvent.StartDrag -> FlowCamState.Dragging(
                    progress = event.initialProgress.coerceIn(0f, 1f)
                )
                FlowCamEvent.AnimationSettled -> if (current.targetExpanded) {
                    FlowCamState.Preview
                } else {
                    FlowCamState.Collapsed
                }
                else -> current
            }

            FlowCamState.Preview -> when (event) {
                FlowCamEvent.CollapseCapsule -> FlowCamState.Expanding(
                    targetExpanded = false,
                    initialProgress = 1f
                )
                is FlowCamEvent.StartDrag -> FlowCamState.Dragging(
                    progress = event.initialProgress.coerceIn(0f, 1f)
                )
                is FlowCamEvent.OpenAdjustment -> FlowCamState.Adjusting(event.panel)
                is FlowCamEvent.TriggerShutter -> FlowCamState.Capturing(event.captureId)
                FlowCamEvent.OpenGallery -> FlowCamState.Gallery(returnToExpanded = true)
                else -> current
            }

            is FlowCamState.Adjusting -> when (event) {
                is FlowCamEvent.StartDrag -> FlowCamState.Dragging(event.initialProgress.coerceIn(0f, 1f))
                is FlowCamEvent.OpenAdjustment -> FlowCamState.Adjusting(event.panel)
                FlowCamEvent.CloseAdjustment -> FlowCamState.Preview
                is FlowCamEvent.TriggerShutter -> FlowCamState.Capturing(event.captureId)
                FlowCamEvent.CollapseCapsule -> FlowCamState.Expanding(
                    targetExpanded = false,
                    initialProgress = 1f
                )
                FlowCamEvent.OpenGallery -> FlowCamState.Gallery(returnToExpanded = true)
                else -> current
            }

            is FlowCamState.Capturing -> when (event) {
                FlowCamEvent.CaptureFrameReady -> FlowCamState.Ejecting(
                    captureId = current.captureId,
                    progress = 0f
                )
                FlowCamEvent.ReturnToPreview -> FlowCamState.Preview
                else -> current
            }

            is FlowCamState.Ejecting -> when (event) {
                is FlowCamEvent.UpdateEjectionProgress -> current.copy(
                    progress = event.progress.coerceIn(0f, 1f)
                )
                is FlowCamEvent.EjectionCompleted -> FlowCamState.Developing(
                    captureId = current.captureId,
                    durationSeconds = event.developingDurationSeconds.coerceAtLeast(1),
                    progress = 0f
                )
                FlowCamEvent.ReturnToPreview -> FlowCamState.Preview
                else -> current
            }

            is FlowCamState.Developing -> when (event) {
                is FlowCamEvent.UpdateDevelopmentProgress -> current.copy(
                    progress = event.progress.coerceIn(0f, 1f)
                )
                FlowCamEvent.DevelopmentCompleted -> FlowCamState.Reviewing(current.captureId)
                FlowCamEvent.ReturnToPreview -> FlowCamState.Preview
                else -> current
            }

            is FlowCamState.Reviewing -> when (event) {
                FlowCamEvent.ReturnToPreview -> FlowCamState.Preview
                FlowCamEvent.OpenGallery -> FlowCamState.Gallery(returnToExpanded = true)
                else -> current
            }

            is FlowCamState.Gallery -> when (event) {
                FlowCamEvent.CloseGallery -> if (current.returnToExpanded) {
                    FlowCamState.Preview
                } else {
                    FlowCamState.Collapsed
                }
                else -> current
            }

            is FlowCamState.Error -> when (event) {
                FlowCamEvent.RecoverFromError -> if (current.recoverable) {
                    FlowCamState.Preview
                } else {
                    FlowCamState.Collapsed
                }
                else -> current
            }
        }
    }
}

class FlowCamStateStore(
    initialState: FlowCamState = FlowCamState.Preview
) {
    private val _state = MutableStateFlow(initialState)
    val state: StateFlow<FlowCamState> = _state.asStateFlow()

    fun dispatch(event: FlowCamEvent): FlowCamState {
        val next = FlowCamStateMachine.reduce(_state.value, event)
        _state.value = next
        return next
    }
}
