package com.oslab.faceai

import com.oslab.faceai.ai.LivenessTemporalSmoother
import com.oslab.faceai.ai.MiniFasNetLiveness
import com.oslab.faceai.ai.ScrfdDetector
import com.oslab.faceai.data.FaceTemplateRepository
import com.oslab.faceai.model.DetectedFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CoreLogicUnitTest {

    @Test
    fun testCosineSimilarityAndL2Normalize() {
        val a = floatArrayOf(3f, 4f)
        val b = floatArrayOf(6f, 8f)
        val c = floatArrayOf(-4f, 3f)

        val normA = FaceTemplateRepository.l2Normalize(a)
        assertEquals(0.6f, normA[0], 1e-5f)
        assertEquals(0.8f, normA[1], 1e-5f)

        assertEquals(1.0f, FaceTemplateRepository.cosineSimilarity(a, b), 1e-5f)
        assertEquals(0.0f, FaceTemplateRepository.cosineSimilarity(a, c), 1e-5f)
    }

    @Test
    fun testScrfdIoU() {
        val f1 = DetectedFace(0f, 0f, 100f, 100f, 0.95f, FloatArray(10))
        val f2 = DetectedFace(50f, 0f, 150f, 100f, 0.90f, FloatArray(10))
        // Intersection = 50*100 = 5000, Union = 10000 + 10000 - 5000 = 15000 => 1/3
        assertEquals(1f / 3f, ScrfdDetector.computeIoU(f1, f2), 1e-4f)
    }

    @Test
    fun testMiniFasNetSoftmaxAndTemporalSmoother() {
        val probs = MiniFasNetLiveness.softmax(floatArrayOf(0.5f, 2.5f, -0.5f))
        assertEquals(3, probs.size)
        assertTrue(abs(probs.sum() - 1.0f) < 1e-5f)
        assertTrue(probs[1] > probs[0] && probs[1] > probs[2])

        val smoother = LivenessTemporalSmoother(windowCapacity = 3)
        val r1 = smoother.update(0.80f, 0.20f, threshold = 0.55f)
        assertTrue(r1.isLive)
        val r2 = smoother.update(0.70f, 0.30f, threshold = 0.55f)
        assertEquals(0.75f, r2.smoothedRealScore, 1e-4f)
        // Single noisy frame shouldn't flip immediately when window average stays above threshold
        val r3 = smoother.update(0.30f, 0.70f, threshold = 0.55f)
        assertEquals(0.60f, r3.smoothedRealScore, 1e-4f)
        assertTrue(r3.isLive)
        // Sustained spoof frames flip to spoof
        smoother.update(0.20f, 0.80f, threshold = 0.55f)
        val r5 = smoother.update(0.10f, 0.90f, threshold = 0.55f)
        assertFalse(r5.isLive)
    }
}
