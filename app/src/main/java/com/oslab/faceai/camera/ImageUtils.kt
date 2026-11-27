package com.oslab.faceai.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

/**
 * Utility for converting CameraX YUV_420_888 ImageProxy frames into upright,
 * horizontally mirrored (front-camera) ARGB_8888 Bitmaps and compact JPEG payloads for Binder IPC.
 */
object ImageUtils {

    /**
     * Converts CameraX ImageProxy to upright, front-camera mirrored Bitmap.
     * Supports both RGBA_8888 (when CameraX OUTPUT_IMAGE_FORMAT_RGBA_8888 is enabled)
     * and standard YUV_420_888 fallback.
     */
    fun imageProxyToUprightMirroredBitmap(
        imageProxy: ImageProxy,
        mirrorHorizontal: Boolean = true
    ): Bitmap {
        val rawBitmap = if (imageProxy.format == android.graphics.PixelFormat.RGBA_8888) {
            rgbaImageProxyToBitmap(imageProxy)
        } else {
            yuvImageProxyToBitmap(imageProxy)
        }

        val rotation = imageProxy.imageInfo.rotationDegrees
        if (rotation == 0 && !mirrorHorizontal) {
            return rawBitmap
        }

        val matrix = Matrix()
        if (rotation != 0) {
            matrix.postRotate(rotation.toFloat())
        }
        if (mirrorHorizontal) {
            // Mirror horizontally after rotating upright so coordinates match front camera preview
            matrix.postScale(-1f, 1f)
        }
        val transformed = Bitmap.createBitmap(
            rawBitmap,
            0,
            0,
            rawBitmap.width,
            rawBitmap.height,
            matrix,
            true
        )
        if (transformed !== rawBitmap) {
            rawBitmap.recycle()
        }
        return transformed
    }

    private fun rgbaImageProxyToBitmap(imageProxy: ImageProxy): Bitmap {
        val plane = imageProxy.planes[0]
        val buffer = plane.buffer
        buffer.rewind()
        val width = imageProxy.width
        val height = imageProxy.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedBitmap = Bitmap.createBitmap(
            width + rowPadding / pixelStride,
            height,
            Bitmap.Config.ARGB_8888
        )
        paddedBitmap.copyPixelsFromBuffer(buffer)
        return if (rowPadding == 0) {
            paddedBitmap
        } else {
            val cropped = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
            paddedBitmap.recycle()
            cropped
        }
    }

    private fun yuvImageProxyToBitmap(imageProxy: ImageProxy): Bitmap {
        val nv21 = yuv420888ToNv21(imageProxy)
        val yuvImage = YuvImage(nv21, ImageFormat.NV21, imageProxy.width, imageProxy.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, imageProxy.width, imageProxy.height), 92, out)
        val bytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun yuv420888ToNv21(image: ImageProxy): ByteArray {
        val width = image.width
        val height = image.height
        val ySize = width * height
        val uvSize = width * height / 4
        val nv21 = ByteArray(ySize + uvSize * 2)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var pos = 0
        if (yPixelStride == 1 && yRowStride == width) {
            yBuffer.get(nv21, 0, ySize)
            pos = ySize
        } else {
            val row = ByteArray(yRowStride)
            for (r in 0 until height) {
                yBuffer.position(r * yRowStride)
                val toRead = minOf(yRowStride, yBuffer.remaining())
                yBuffer.get(row, 0, toRead)
                for (c in 0 until width) {
                    nv21[pos++] = row[c * yPixelStride]
                }
            }
        }

        val uvRowStride = vPlane.rowStride
        val uvPixelStride = vPlane.pixelStride
        val uvHeight = height / 2
        val uvWidth = width / 2
        for (r in 0 until uvHeight) {
            for (c in 0 until uvWidth) {
                val offset = r * uvRowStride + c * uvPixelStride
                nv21[pos++] = vBuffer.get(offset)
                nv21[pos++] = uBuffer.get(offset)
            }
        }
        return nv21
    }

    fun compressBitmapForIpc(bitmap: Bitmap, quality: Int = 85): ByteArray {
        val baos = ByteArrayOutputStream(32 * 1024)
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        return baos.toByteArray()
    }
}
