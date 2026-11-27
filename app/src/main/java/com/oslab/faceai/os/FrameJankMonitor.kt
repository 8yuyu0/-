package com.oslab.faceai.os

import android.view.Choreographer
import java.util.concurrent.atomic.AtomicLong

/**
 * Monitors UI Main Thread rendering smoothness via Choreographer.FrameCallback.
 * Counts frames whose vsync-to-vsync interval exceeds 24ms (~dropped frame at 60Hz).
 */
class FrameJankMonitor {

    private var running = false
    private var lastFrameNs = 0L
    private val totalFrames = AtomicLong(0L)
    private val jankFrames = AtomicLong(0L)

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastFrameNs != 0L) {
                val deltaMs = (frameTimeNanos - lastFrameNs) / 1_000_000.0
                totalFrames.incrementAndGet()
                if (deltaMs > 24.0) {
                    jankFrames.incrementAndGet()
                }
            }
            lastFrameNs = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start() {
        if (running) return
        running = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun stop() {
        running = false
        lastFrameNs = 0L
        Choreographer.getInstance().removeFrameCallback(callback)
    }

    fun reset() {
        totalFrames.set(0L)
        jankFrames.set(0L)
    }

    fun getTotalFrames(): Long = totalFrames.get()
    fun getJankFrames(): Long = jankFrames.get()
}
