package com.flowcam.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 纯 JVM 生命周期状态校验：覆盖 EGL 初始化失败回滚、重试、延迟归还输入资源不双释放等边界。
 */
internal class EglResourceLifecycleModel(
    private val failInitAtStep: () -> Int = { 0 }
) {
    private val released = AtomicBoolean(false)
    private var eglInitialized = false
    private var eglFailed = false
    private var displayInitialized = false
    private var contextCreated = false
    private var pbufferCreated = false
    private var programsCreated = false
    private val activeInputs = linkedSetOf<String>()
    private val disposedInputs = hashSetOf<String>()

    var cleanupCount = 0
        private set
    var terminatedDisplays = 0
        private set
    var threadQuit = false
        private set

    fun activeInputCount(): Int = activeInputs.size
    fun hasLeakedEglHandles(): Boolean = displayInitialized || contextCreated || pbufferCreated || programsCreated

    fun resetSession(allowRetry: Boolean) {
        if (allowRetry && eglFailed && !eglInitialized) {
            eglFailed = false
        }
    }

    fun tryInitAndProvideInput(inputId: String): Boolean {
        if (released.get()) return false
        if (!ensureInit()) return false
        activeInputs.add(inputId)
        return true
    }

    private fun ensureInit(): Boolean {
        if (eglInitialized) return true
        if (eglFailed) return false
        return try {
            val failStep = failInitAtStep()
            displayInitialized = true
            if (failStep == 1) error("fail after eglInitialize")
            contextCreated = true
            if (failStep == 2) error("fail after eglCreateContext")
            pbufferCreated = true
            if (failStep == 3) error("fail after pbuffer")
            programsCreated = true
            if (failStep == 4) error("fail after shader link")
            eglInitialized = true
            true
        } catch (_: Throwable) {
            destroyEgl()
            eglFailed = true
            false
        }
    }

    fun onInputReturned(inputId: String) {
        if (!disposedInputs.add(inputId)) return // 防止 double-release
        activeInputs.remove(inputId)
        if (released.get() && activeInputs.isEmpty() && !threadQuit) {
            destroyEgl()
            threadQuit = true
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        if (activeInputs.isEmpty()) {
            destroyEgl()
            threadQuit = true
        }
    }

    private fun destroyEgl() {
        cleanupCount++
        if (displayInitialized) {
            terminatedDisplays++
        }
        programsCreated = false
        pbufferCreated = false
        contextCreated = false
        displayInitialized = false
        eglInitialized = false
    }
}

class FilmSurfaceProcessorLifecycleTest {

    @Test
    fun partialEglInitFailureCleansAllHandlesAndAllowsCleanRetry() {
        var failStep = 3
        val model = EglResourceLifecycleModel { failStep }

        assertFalse(model.tryInitAndProvideInput("req-1"))
        assertFalse("Partial EGL handles must be cleaned on init failure", model.hasLeakedEglHandles())
        assertEquals(1, model.cleanupCount)
        assertEquals(1, model.terminatedDisplays)

        // 重试前先解除 eglFailed
        failStep = 0
        model.resetSession(allowRetry = true)
        assertTrue(model.tryInitAndProvideInput("req-2"))
        assertEquals(1, model.activeInputCount())

        // release 时输入尚未归还，线程不得提前退出
        model.release()
        assertFalse(model.threadQuit)
        // release 后拒绝新输入
        assertFalse(model.tryInitAndProvideInput("req-3"))

        // CameraX 延迟归还输入后才完成 EGL 销毁与线程退出；重复归还不触发 double-release
        model.onInputReturned("req-2")
        model.onInputReturned("req-2")
        assertEquals(0, model.activeInputCount())
        assertFalse(model.hasLeakedEglHandles())
        assertTrue(model.threadQuit)
        assertEquals(2, model.cleanupCount)
    }
}
