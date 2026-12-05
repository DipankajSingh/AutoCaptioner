package com.dipdev.aiautocaptioner.core.benchmark

import org.json.JSONObject

/**
 * Benchmark configuration for running performance and accuracy tests on Whisper transcription.
 */
data class BenchConfig(
    val modelId: String = "tiny.en",
    val threads: Int = 0,
    val flashAttention: Boolean = true,
    val fallbackPolicy: String = "default",
    val beamSize: Int = 1,
    val entropyThold: Float = 2.4f,
    val logprobThold: Float = -1.0f,
    val noSpeechThold: Float = 0.6f,
    val vadEnabled: Boolean = false,
    val vadModelPath: String = "",
    val resamplerV2: Boolean = false,
    val normalize: Boolean = false,
    val audioCtx: Int = 0,
    val audioCtxReduction: Boolean = false,
    val iterations: Int = 3,
    val language: String = "en",
    val translateToEnglish: Boolean = false
) {
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("modelId", modelId)
            put("threads", threads)
            put("flashAttention", flashAttention)
            put("fallbackPolicy", fallbackPolicy)
            put("beamSize", beamSize)
            put("entropyThold", entropyThold.toDouble())
            put("logprobThold", logprobThold.toDouble())
            put("noSpeechThold", noSpeechThold.toDouble())
            put("vadEnabled", vadEnabled)
            put("vadModelPath", vadModelPath)
            put("resamplerV2", resamplerV2)
            put("normalize", normalize)
            put("audioCtx", audioCtx)
            put("audioCtxReduction", audioCtxReduction)
            put("iterations", iterations)
            put("language", language)
            put("translateToEnglish", translateToEnglish)
        }
    }

    companion object {
        fun fromJson(jsonStr: String): BenchConfig {
            val json = JSONObject(jsonStr)
            return BenchConfig(
                modelId = json.optString("modelId", "tiny.en"),
                threads = json.optInt("threads", 0),
                flashAttention = json.optBoolean("flashAttention", true),
                fallbackPolicy = json.optString("fallbackPolicy", "default"),
                beamSize = json.optInt("beamSize", 1),
                entropyThold = json.optDouble("entropyThold", 2.4).toFloat(),
                logprobThold = json.optDouble("logprobThold", -1.0).toFloat(),
                noSpeechThold = json.optDouble("noSpeechThold", 0.6).toFloat(),
                vadEnabled = json.optBoolean("vadEnabled", false),
                vadModelPath = json.optString("vadModelPath", ""),
                resamplerV2 = json.optBoolean("resamplerV2", false),
                normalize = json.optBoolean("normalize", false),
                audioCtx = json.optInt("audioCtx", 0),
                audioCtxReduction = json.optBoolean("audioCtxReduction", false),
                iterations = json.optInt("iterations", 3),
                language = json.optString("language", "en"),
                translateToEnglish = json.optBoolean("translateToEnglish", false)
            )
        }
    }
}
