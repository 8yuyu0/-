package com.oslab.faceai.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.oslab.faceai.model.FaceTemplate
import com.oslab.faceai.model.RecognitionResult
import java.io.File
import java.util.UUID
import kotlin.math.sqrt

/**
 * Local offline face template repository with user consent tracking,
 * duplicate name & duplicate identity detection, cosine similarity matching,
 * unknown identity rejection, and template deletion.
 */
class FaceTemplateRepository(context: Context) {

    private val storageFile = File(context.filesDir, "face_templates.json")
    private val gson = Gson()
    private val lock = Any()
    private val templates = mutableListOf<FaceTemplate>()

    init {
        loadFromDisk()
    }

    sealed class DuplicateCheckResult {
        data object Ok : DuplicateCheckResult()
        data class DuplicateName(val existing: FaceTemplate) : DuplicateCheckResult()
        data class DuplicateFace(val existing: FaceTemplate, val similarity: Float) : DuplicateCheckResult()
    }

    fun getAllTemplates(): List<FaceTemplate> = synchronized(lock) {
        templates.toList()
    }

    fun count(): Int = synchronized(lock) { templates.size }

    /**
     * Checks whether the name already exists OR the face embedding closely matches
     * an already-registered person (duplicate registration handling).
     */
    fun checkDuplicate(
        name: String,
        embedding: FloatArray,
        duplicateFaceThreshold: Float = 0.65f
    ): DuplicateCheckResult = synchronized(lock) {
        val normalizedName = name.trim()
        val byName = templates.firstOrNull { it.name.equals(normalizedName, ignoreCase = true) }
        if (byName != null) {
            return DuplicateCheckResult.DuplicateName(byName)
        }
        val normEmb = l2Normalize(embedding)
        var best: FaceTemplate? = null
        var bestSim = -1f
        for (tpl in templates) {
            val sim = cosineSimilarity(normEmb, tpl.embedding)
            if (sim > bestSim) {
                bestSim = sim
                best = tpl
            }
        }
        if (best != null && bestSim >= duplicateFaceThreshold) {
            return DuplicateCheckResult.DuplicateFace(best, bestSim)
        }
        DuplicateCheckResult.Ok
    }

    /**
     * Registers a new consented user or updates an existing template (averaging & re-normalizing).
     */
    fun registerOrUpdate(
        name: String,
        embedding: FloatArray,
        consentAccepted: Boolean,
        overwriteExistingId: String? = null
    ): FaceTemplate = synchronized(lock) {
        require(consentAccepted) { "必须获得用户明确同意后才能注册人脸模板" }
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "姓名不能为空" }
        val normEmb = l2Normalize(embedding)

        if (overwriteExistingId != null) {
            val idx = templates.indexOfFirst { it.id == overwriteExistingId }
            if (idx >= 0) {
                val old = templates[idx]
                // Blend old and new normalized embedding for robustness, then L2 normalize
                val merged = FloatArray(normEmb.size) { i ->
                    (old.embedding.getOrElse(i) { 0f } * old.sampleCount + normEmb[i]) / (old.sampleCount + 1)
                }
                val updated = old.copy(
                    name = cleanName,
                    embedding = l2Normalize(merged),
                    registeredAtMs = System.currentTimeMillis(),
                    consentAccepted = true,
                    sampleCount = old.sampleCount + 1
                )
                templates[idx] = updated
                saveToDisk()
                return updated
            }
        }

        val created = FaceTemplate(
            id = UUID.randomUUID().toString().substring(0, 8),
            name = cleanName,
            embedding = normEmb,
            registeredAtMs = System.currentTimeMillis(),
            consentAccepted = true,
            sampleCount = 1
        )
        templates.add(0, created)
        saveToDisk()
        created
    }

    fun deleteById(id: String): Boolean = synchronized(lock) {
        val removed = templates.removeAll { it.id == id }
        if (removed) saveToDisk()
        removed
    }

    fun clearAll() = synchronized(lock) {
        templates.clear()
        saveToDisk()
    }

    /**
     * Cosine similarity matching against all stored templates; rejects unknown identities below threshold.
     */
    fun match(embedding: FloatArray, threshold: Float): RecognitionResult = synchronized(lock) {
        val normEmb = l2Normalize(embedding)
        if (templates.isEmpty()) {
            return RecognitionResult(
                matchedName = null,
                templateId = null,
                similarity = 0f,
                isKnown = false,
                embedding = normEmb
            )
        }
        var bestTpl: FaceTemplate? = null
        var bestSim = -1f
        for (tpl in templates) {
            val sim = cosineSimilarity(normEmb, tpl.embedding)
            if (sim > bestSim) {
                bestSim = sim
                bestTpl = tpl
            }
        }
        val isKnown = bestTpl != null && bestSim >= threshold
        RecognitionResult(
            matchedName = if (isKnown) bestTpl?.name else null,
            templateId = if (isKnown) bestTpl?.id else null,
            similarity = bestSim.coerceIn(-1f, 1f),
            isKnown = isKnown,
            embedding = normEmb
        )
    }

    private fun loadFromDisk() = synchronized(lock) {
        if (!storageFile.exists()) return
        try {
            val json = storageFile.readText(Charsets.UTF_8)
            val type = object : TypeToken<List<FaceTemplate>>() {}.type
            val loaded: List<FaceTemplate>? = gson.fromJson(json, type)
            templates.clear()
            if (loaded != null) {
                templates.addAll(loaded)
            }
        } catch (_: Exception) {
            templates.clear()
        }
    }

    private fun saveToDisk() {
        try {
            storageFile.writeText(gson.toJson(templates), Charsets.UTF_8)
        } catch (_: Exception) {
            // Ignore write errors in restricted storage
        }
    }

    companion object {
        fun l2Normalize(vec: FloatArray): FloatArray {
            var sumSq = 0.0
            for (v in vec) sumSq += v * v
            val norm = sqrt(sumSq).toFloat().coerceAtLeast(1e-12f)
            return FloatArray(vec.size) { i -> vec[i] / norm }
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            val n = minOf(a.size, b.size)
            if (n == 0) return 0f
            var dot = 0f
            var na = 0f
            var nb = 0f
            for (i in 0 until n) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            val denom = sqrt((na * nb).toDouble()).toFloat().coerceAtLeast(1e-12f)
            return dot / denom
        }
    }
}
