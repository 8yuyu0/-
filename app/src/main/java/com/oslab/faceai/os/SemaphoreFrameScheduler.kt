package com.oslab.faceai.os

import android.os.Process
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import com.oslab.faceai.model.QueuePolicy
import com.oslab.faceai.model.RuntimeConfig
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * OS Producer-Consumer Frame Scheduler demonstrating:
 * 1. Explicit named AI Worker ThreadPoolExecutor (configurable 1 / 2 / 4 threads)
 * 2. Real java.util.concurrent.Semaphore for bounded in-flight concurrency control
 *    (intra-process thread synchronization; cross-process coordination uses Binder IPC)
 * 3. Guaranteed Semaphore permit release in finally/exception/timeout paths
 * 4. Switchable Bounded-Semaphore-Drop vs Unbounded-Queue policy for backpressure experiments
 */
class SemaphoreFrameScheduler(
    private val metrics: OsMetricsCollector
) {
    private val lock = Any()

    @Volatile private var currentConfig: RuntimeConfig = RuntimeConfig()
    @Volatile private var semaphore: Semaphore = Semaphore(2, true)
    @Volatile private var maxPermits: Int = 2
    @Volatile private var workQueue: LinkedBlockingQueue<Runnable> = LinkedBlockingQueue()
    @Volatile private var executor: ThreadPoolExecutor = createExecutor(2, workQueue)

    private val inFlightCount = AtomicInteger(0)
    private val activeWorkerCount = AtomicInteger(0)
    private val workerIdCounter = AtomicInteger(0)

    init {
        publishStats()
    }

    /**
     * Reconfigures thread pool size (1, 2, 4) and Semaphore permit count (1, 2, 4).
     */
    fun reconfigure(config: RuntimeConfig) = synchronized(lock) {
        val prev = currentConfig
        currentConfig = config
        if (prev.maxInFlightPermits != config.maxInFlightPermits || prev.queuePolicy != config.queuePolicy) {
            maxPermits = config.maxInFlightPermits.coerceIn(1, 8)
            semaphore = Semaphore(maxPermits, true)
        }
        if (prev.workerPoolSize != config.workerPoolSize) {
            val oldExecutor = executor
            workQueue = LinkedBlockingQueue()
            executor = createExecutor(config.workerPoolSize.coerceIn(1, 4), workQueue)
            oldExecutor.shutdown()
        }
        publishStats()
    }

    /**
     * Called by CameraX Analyzer (Producer thread).
     * Returns true if accepted for execution, false if dropped by Semaphore backpressure.
     */
    fun submitFrame(
        frameId: Long,
        onDrop: () -> Unit,
        task: (workerThreadName: String, workerTid: Int, inferenceStartNs: Long) -> Unit
    ): Boolean {
        val cfg = currentConfig
        val activeSemaphore = semaphore
        val activeExecutor = executor

        if (activeExecutor.isShutdown) {
            metrics.recordFrameDropped()
            onDrop()
            return false
        }

        if (cfg.queuePolicy == QueuePolicy.BOUNDED_SEMAPHORE_DROP) {
            // Bounded in-flight control using real Semaphore.tryAcquire()
            val acquired = activeSemaphore.tryAcquire()
            if (!acquired) {
                metrics.recordFrameDropped()
                publishStats()
                onDrop()
                return false
            }

            inFlightCount.incrementAndGet()
            publishStats()

            try {
                activeExecutor.execute {
                    runWorkerTask(frameId, activeSemaphore, releasePermit = true, task = task)
                }
            } catch (e: Exception) {
                // Guarantee permit release if executor rejects task
                inFlightCount.decrementAndGet()
                activeSemaphore.release()
                metrics.recordFrameDropped()
                publishStats()
                onDrop()
                Log.w(TAG, "Executor rejected frame #$frameId: ${e.message}")
                return false
            }
            return true
        } else {
            // Unbounded Queue mode (no Semaphore throttling) to demonstrate queueing backlog latency.
            // Guard with a high cap (64 frames) only to prevent Android OOM crash on low-RAM phones.
            if (workQueue.size >= UNBOUNDED_OOM_GUARD_CAP) {
                metrics.recordFrameDropped()
                publishStats()
                onDrop()
                return false
            }
            inFlightCount.incrementAndGet()
            publishStats()
            try {
                activeExecutor.execute {
                    runWorkerTask(frameId, activeSemaphore, releasePermit = false, task = task)
                }
            } catch (e: Exception) {
                inFlightCount.decrementAndGet()
                metrics.recordFrameDropped()
                publishStats()
                onDrop()
                return false
            }
            return true
        }
    }

    private fun runWorkerTask(
        frameId: Long,
        permitOwner: Semaphore,
        releasePermit: Boolean,
        task: (workerThreadName: String, workerTid: Int, inferenceStartNs: Long) -> Unit
    ) {
        val threadName = Thread.currentThread().name
        val tid = Process.myTid()
        val startNs = SystemClock.elapsedRealtimeNanos()
        activeWorkerCount.incrementAndGet()
        metrics.registerThread("AI-Worker ($threadName)", threadName, tid, "RUNNING #$frameId")
        publishStats()

        Trace.beginSection("AIWorker_Frame_$frameId")
        try {
            task(threadName, tid, startNs)
        } catch (t: Throwable) {
            Log.e(TAG, "Worker error on frame #$frameId", t)
            metrics.lastError = "Worker error: ${t.message}"
        } finally {
            Trace.endSection()
            activeWorkerCount.decrementAndGet()
            inFlightCount.decrementAndGet()
            if (releasePermit) {
                // CRITICAL: Always release Semaphore permit on normal, exception, or timeout paths
                permitOwner.release()
            }
            metrics.registerThread("AI-Worker ($threadName)", threadName, tid, "IDLE")
            publishStats()
        }
    }

    fun shutdown() = synchronized(lock) {
        executor.shutdownNow()
    }

    private fun publishStats() {
        metrics.updateSchedulerState(
            maxPermits = maxPermits,
            availablePermits = semaphore.availablePermits(),
            inFlight = inFlightCount.get().coerceAtLeast(0),
            pendingQueue = workQueue.size,
            activeWorkerCount = activeWorkerCount.get().coerceAtLeast(0)
        )
    }

    private fun createExecutor(poolSize: Int, queue: LinkedBlockingQueue<Runnable>): ThreadPoolExecutor {
        val factory = ThreadFactory { runnable ->
            val idx = workerIdCounter.incrementAndGet()
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
                runnable.run()
            }, "AI-Worker-$idx").apply {
                isDaemon = true
            }
        }
        return ThreadPoolExecutor(
            poolSize,
            poolSize,
            30L,
            TimeUnit.SECONDS,
            queue,
            factory
        ).apply {
            allowCoreThreadTimeOut(false)
        }
    }

    companion object {
        private const val TAG = "SemaphoreScheduler"
        private const val UNBOUNDED_OOM_GUARD_CAP = 64
    }
}
