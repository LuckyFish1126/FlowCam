package com.flowcam.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowCamStateMachineTest {
    @Test
    fun adjustCollapseReopenAndRetake() {
        val store = FlowCamStateStore()
        store.dispatch(FlowCamEvent.OpenAdjustment(AdjustmentPanel.COLOR_MATRIX_2D))
        assertEquals(FlowCamState.Dragging(1f),store.dispatch(FlowCamEvent.StartDrag(1f)))
        store.dispatch(FlowCamEvent.ReleaseDrag(.2f,-900f))
        store.dispatch(FlowCamEvent.AnimationSettled)
        store.dispatch(FlowCamEvent.OpenGallery)
        assertEquals(FlowCamState.Collapsed,store.dispatch(FlowCamEvent.CloseGallery))
        store.dispatch(FlowCamEvent.TapCapsule)
        store.dispatch(FlowCamEvent.AnimationSettled)
        store.dispatch(FlowCamEvent.TriggerShutter("a"))
        assertEquals(FlowCamState.Capturing("a"),store.dispatch(FlowCamEvent.TriggerShutter("b")))
        assertEquals(FlowCamState.Preview,store.dispatch(FlowCamEvent.ReturnToPreview))
    }


    @Test
    fun capsuleTapExpandsAndSettlesToPreview() {
        val expanding = FlowCamStateMachine.reduce(FlowCamState.Collapsed, FlowCamEvent.TapCapsule)
        assertEquals(FlowCamState.Expanding(targetExpanded = true, initialProgress = 0f), expanding)

        val preview = FlowCamStateMachine.reduce(expanding, FlowCamEvent.AnimationSettled)
        assertEquals(FlowCamState.Preview, preview)
    }

    @Test
    fun dragInterruptDuringExpandingSwitchesBackToDragging() {
        val expanding = FlowCamState.Expanding(targetExpanded = true, initialProgress = 0.2f)
        val interrupted = FlowCamStateMachine.reduce(expanding, FlowCamEvent.StartDrag(0.45f))
        assertEquals(FlowCamState.Dragging(0.45f), interrupted)
    }

    @Test
    fun releaseDragRespectsVelocityAndProgressThresholds() {
        val draggingLow = FlowCamState.Dragging(0.2f)
        val fastDown = FlowCamStateMachine.reduce(
            draggingLow,
            FlowCamEvent.ReleaseDrag(progress = 0.2f, velocityY = 900f)
        )
        assertEquals(FlowCamState.Expanding(targetExpanded = true, initialProgress = 0.2f), fastDown)

        val slowLow = FlowCamStateMachine.reduce(
            draggingLow,
            FlowCamEvent.ReleaseDrag(progress = 0.2f, velocityY = 100f)
        )
        assertEquals(FlowCamState.Expanding(targetExpanded = false, initialProgress = 0.2f), slowLow)
    }

    @Test
    fun fullInstantFilmCapturePipelineTransitionsInOrder() {
        val store = FlowCamStateStore(FlowCamState.Preview)

        assertTrue(store.dispatch(FlowCamEvent.TriggerShutter("shot_001")) is FlowCamState.Capturing)
        assertTrue(store.dispatch(FlowCamEvent.CaptureFrameReady) is FlowCamState.Ejecting)
        assertEquals(
            FlowCamState.Ejecting("shot_001", 0.5f),
            store.dispatch(FlowCamEvent.UpdateEjectionProgress(0.5f))
        )
        assertEquals(
            FlowCamState.Developing("shot_001", durationSeconds = 8, progress = 0f),
            store.dispatch(FlowCamEvent.EjectionCompleted(8))
        )
        assertEquals(
            FlowCamState.Reviewing("shot_001"),
            store.dispatch(FlowCamEvent.DevelopmentCompleted)
        )
        assertEquals(
            FlowCamState.Preview,
            store.dispatch(FlowCamEvent.ReturnToPreview)
        )
    }

    @Test
    fun errorCanOccurFromAnyStateAndRecoverCleanly() {
        val err = FlowCamStateMachine.reduce(
            FlowCamState.Capturing("shot_002"),
            FlowCamEvent.ReportError(
                code = FlowCamErrorCode.CAMERA_UNAVAILABLE,
                message = "Camera device disconnected"
            )
        )
        assertTrue(err is FlowCamState.Error)
        assertEquals(FlowCamState.Preview, FlowCamStateMachine.reduce(err, FlowCamEvent.RecoverFromError))
    }

    @Test
    fun thirtyContinuousExpandCollapseCyclesWithInterruptsStayDeterministic() {
        val store = FlowCamStateStore(FlowCamState.Collapsed)
        repeat(30) { cycle ->
            // 1. 交替使用点击展开、快速下拉展开、中途反向拖动再展开
            when (cycle % 3) {
                0 -> {
                    assertEquals(FlowCamState.Expanding(true, 0f), store.dispatch(FlowCamEvent.TapCapsule))
                    assertEquals(FlowCamState.Preview, store.dispatch(FlowCamEvent.AnimationSettled))
                }
                1 -> {
                    assertEquals(FlowCamState.Dragging(0.1f), store.dispatch(FlowCamEvent.StartDrag(0.1f)))
                    assertEquals(FlowCamState.Dragging(0.62f), store.dispatch(FlowCamEvent.UpdateDrag(0.62f)))
                    assertEquals(FlowCamState.Expanding(true, 0.62f), store.dispatch(FlowCamEvent.ReleaseDrag(0.62f, 200f)))
                    // 动画途中再次触摸接管并继续完成展开
                    assertEquals(FlowCamState.Dragging(0.75f), store.dispatch(FlowCamEvent.StartDrag(0.75f)))
                    assertEquals(FlowCamState.Expanding(true, 0.75f), store.dispatch(FlowCamEvent.ReleaseDrag(0.75f, 800f)))
                    assertEquals(FlowCamState.Preview, store.dispatch(FlowCamEvent.AnimationSettled))
                }
                else -> {
                    assertEquals(FlowCamState.Dragging(0.2f), store.dispatch(FlowCamEvent.StartDrag(0.2f)))
                    // 先反向拖回再快速下拉
                    assertEquals(FlowCamState.Dragging(0.08f), store.dispatch(FlowCamEvent.UpdateDrag(0.08f)))
                    assertEquals(FlowCamState.Expanding(true, 0.08f), store.dispatch(FlowCamEvent.ReleaseDrag(0.08f, 920f)))
                    assertEquals(FlowCamState.Preview, store.dispatch(FlowCamEvent.AnimationSettled))
                }
            }

            // 2. 收起并验证干净回到 Collapsed
            if (cycle % 2 == 0) {
                assertEquals(FlowCamState.Expanding(false, 1f), store.dispatch(FlowCamEvent.CollapseCapsule))
                assertEquals(FlowCamState.Collapsed, store.dispatch(FlowCamEvent.AnimationSettled))
            } else {
                assertEquals(FlowCamState.Dragging(0.85f), store.dispatch(FlowCamEvent.StartDrag(0.85f)))
                assertEquals(FlowCamState.Dragging(0.25f), store.dispatch(FlowCamEvent.UpdateDrag(0.25f)))
                assertEquals(FlowCamState.Expanding(false, 0.25f), store.dispatch(FlowCamEvent.ReleaseDrag(0.25f, -760f)))
                assertEquals(FlowCamState.Collapsed, store.dispatch(FlowCamEvent.AnimationSettled))
            }
        }
        assertEquals(FlowCamState.Collapsed, store.state.value)
    }

    @Test fun slowPullSnapsAtCalibratedThreshold() {
        for (p in listOf(.51f, .52f, .53f)) {
            val result = FlowCamStateMachine.reduce(FlowCamState.Dragging(p), FlowCamEvent.ReleaseDrag(p, 0f))
            assertEquals(FlowCamState.Expanding(p >= .52f, p), result)
        }
    }
}
