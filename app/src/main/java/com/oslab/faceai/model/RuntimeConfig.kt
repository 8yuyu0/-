package com.oslab.faceai.model

/**
 * Execution process topology for OS IPC comparison experiments.
 */
enum class ProcessMode(val displayName: String) {
    SINGLE_PROCESS("单进程 (Local In-Process)"),
    DUAL_PROCESS_IPC("双进程 (Binder AIDL IPC)")
}

/**
 * Producer-consumer synchronization & backpressure policy.
 */
enum class QueuePolicy(val displayName: String) {
    BOUNDED_SEMAPHORE_DROP("有界信号量限流 + 丢帧 (Bounded Semaphore)"),
    UNBOUNDED_QUEUE_NO_THROTTLE("无界排队缓冲 (Unbounded Queue 对比)")
}

/**
 * Connection state of the remote :ai_inference service process.
 */
enum class IpcConnectionState(val label: String) {
    LOCAL_MODE("单进程本地模式"),
    CONNECTING("正在连接 :ai_inference..."),
    CONNECTED("已连接 (Binder 正常)"),
    DISCONNECTED("进程断连 (等待重连)"),
    RECONNECTING("断连重连中..."),
    FAILED("连接/超时失败")
}

/**
 * Runtime tunable configuration exposed in the OS Monitor & Controls tab.
 */
data class RuntimeConfig(
    val processMode: ProcessMode = ProcessMode.DUAL_PROCESS_IPC,
    val queuePolicy: QueuePolicy = QueuePolicy.BOUNDED_SEMAPHORE_DROP,
    val workerPoolSize: Int = 2,          // 1, 2, or 4 worker threads
    val ortIntraOpThreads: Int = 2,       // 1, 2, or 4 ORT threads
    val maxInFlightPermits: Int = 2,      // Semaphore initial permits: 1, 2, or 4
    val similarityThreshold: Float = 0.45f,
    val livenessThreshold: Float = 0.55f,
    val runRecognitionOnSpoof: Boolean = false, // Liveness-before-Recognition security gate
    val singleFaceOnly: Boolean = true
)
