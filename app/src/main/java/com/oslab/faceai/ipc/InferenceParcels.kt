package com.oslab.faceai.ipc

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Parcelable IPC request sent over Android Binder from Main Process -> :ai_inference Service Process.
 * Carries JPEG-encoded upright/mirrored frame bytes (well below Binder's 1MB transaction buffer limit)
 * plus IPC request metadata (requestId, clientPid, clientSendTimeNs).
 */
@Parcelize
data class InferenceRequestParcel(
    val requestId: Long,
    val clientPid: Int,
    val clientSendTimeNs: Long,
    val frameWidth: Int,
    val frameHeight: Int,
    val jpegBytes: ByteArray,
    val runRecognition: Boolean,
    val runRecogOnSpoof: Boolean,
    val inferenceThreads: Int
) : Parcelable {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InferenceRequestParcel) return false
        return requestId == other.requestId && clientPid == other.clientPid
    }

    override fun hashCode(): Int = requestId.hashCode()
}

@Parcelize
data class DetectedFaceParcel(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Float,
    val landmarks: FloatArray // 10 floats: [x0, y0, x1, y1, x2, y2, x3, y3, x4, y4]
) : Parcelable {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DetectedFaceParcel) return false
        return left == other.left && top == other.top && right == other.right && bottom == other.bottom
    }

    override fun hashCode(): Int = left.hashCode()
}

/**
 * Parcelable IPC reply returned from :ai_inference Service Process -> Main Process.
 */
@Parcelize
data class InferenceResultParcel(
    val requestId: Long,
    val servicePid: Int,
    val serviceTid: Int,
    val serviceThreadName: String,
    val serviceReceiveTimeNs: Long,
    val serviceReplyTimeNs: Long,
    val faces: List<DetectedFaceParcel>,
    val primaryFaceIndex: Int,
    val hasLiveness: Boolean,
    val livenessRealScore: Float,
    val livenessSpoofScore: Float,
    val livenessLabel: Int, // 1 = real, 0/2 = spoof
    val embedding: FloatArray?, // 512-D L2-normalized EdgeFace-XXS vector
    val detectMs: Float,
    val alignMs: Float,
    val livenessMs: Float,
    val recognitionMs: Float,
    val totalComputeMs: Float,
    val serviceMemoryPssKb: Int,
    val errorMessage: String?
) : Parcelable {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InferenceResultParcel) return false
        return requestId == other.requestId && servicePid == other.servicePid
    }

    override fun hashCode(): Int = requestId.hashCode()
}

@Parcelize
data class ServiceStatusParcel(
    val servicePid: Int,
    val serviceTid: Int,
    val modelsLoaded: Boolean,
    val modelLoadError: String?,
    val inferenceThreads: Int,
    val totalRequestsHandled: Long,
    val memoryPssKb: Int
) : Parcelable
