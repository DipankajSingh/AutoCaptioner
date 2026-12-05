package com.dipdev.aiautocaptioner.core.whisper

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

sealed class WhisperException(message: String) : Exception(message) {
    class ModelNotFound(path: String) : WhisperException("Model file not found: $path")
    class ModelLoadFailed : WhisperException("Could not load the AI model")
}

class WhisperEngine(private val context: Context) {

    companion object {
        private const val TAG = "WhisperEngine"

        init {
            NativeLibLoader.loadWhisperLibrary()
        }

        /**
         * Calculates reduced audio context size for clips <= 30 seconds (E4.6).
         * Delegates to AudioContextCalculator.
         */
        fun calculateAudioCtx(sampleCount: Int, sampleRate: Int = 16000): Int =
            com.dipdev.aiautocaptioner.core.audio.AudioContextCalculator.calculate(sampleCount, sampleRate)
    }


    @Volatile private var nativeHandle: Long = 0L
    @Volatile private var loadedModelPath: String? = null
    @Volatile private var loadedFlashAttention: Boolean? = null

    @Volatile var lastDetectedLanguage: String? = null
        private set

    private val engineMutex = Mutex()


    private external fun loadModel(modelPath: String, flashAttn: Boolean = true): Long
    private external fun freeModel(handle: Long)
    private external fun getDetectedLanguage(handle: Long): String?
    private external fun getNativeTimings(handle: Long): FloatArray?
    private external fun getSystemInfo(): String?
    private external fun cancelNativeTranscription()
    private external fun transcribeWithTimestamps(
        handle: Long,
        audioData: FloatArray,
        language: String,
        translateToEnglish: Boolean,
        nThreads: Int,
        audioCtx: Int = 0,
        temperatureInc: Float = 0.2f,
        beamSize: Int = DecodingPolicy.GREEDY_BEAM_SIZE,
        entropyThold: Float = DecodingPolicy.DEFAULT_ENTROPY_THOLD,
        logprobThold: Float = DecodingPolicy.DEFAULT_LOGPROB_THOLD,
        noSpeechThold: Float = DecodingPolicy.DEFAULT_NO_SPEECH_THOLD,
        vadEnabled: Boolean = false,
        vadModelPath: String? = null,
        initialPrompt: String? = null,
        listener: ProgressListener? = null,
        segmentListener: SegmentListener? = null
    ): ByteArray?

    @Keep
    fun interface ProgressListener {
        @Keep
        fun onProgress(progress: Int)
    }

    @Keep
    fun interface SegmentListener {
        @Keep
        fun onSegment(textBytes: ByteArray, startMs: Long, endMs: Long)
    }

    suspend fun initialize(modelFile: File, flashAttention: Boolean = true) {
        withContext(Dispatchers.IO) {
            engineMutex.withLock {
                if (!modelFile.exists()) {
                    Log.e(TAG, "Model file does not exist")
                    throw WhisperException.ModelNotFound(modelFile.name)
                }

                if (nativeHandle != 0L &&
                    loadedModelPath == modelFile.absolutePath &&
                    loadedFlashAttention == flashAttention
                ) {
                    return@withLock
                }

                if (nativeHandle != 0L) {
                    freeModel(nativeHandle)
                    nativeHandle = 0L
                    loadedModelPath = null
                    loadedFlashAttention = null
                }

                val handle = loadModel(modelFile.absolutePath, flashAttention)
                if (handle == 0L) {
                    Log.e(TAG, "Failed to initialise model")
                    throw WhisperException.ModelLoadFailed()
                }
                nativeHandle = handle
                loadedModelPath = modelFile.absolutePath
                loadedFlashAttention = flashAttention
            }
        }
    }


    suspend fun transcribeWithWordTimestamps(
        samples: FloatArray,
        language: String = "en",
        translateToEnglish: Boolean = false,
        initialPrompt: String? = null,
        audioCtx: Int = 0,
        vadEnabled: Boolean = false,
        vadModelPath: String? = null,
        threadOverride: Int = 0,
        fallbackPolicy: String = FallbackPolicy.POLICY_DEFAULT,
        beamSize: Int = DecodingPolicy.GREEDY_BEAM_SIZE,
        entropyThold: Float = DecodingPolicy.DEFAULT_ENTROPY_THOLD,
        logprobThold: Float = DecodingPolicy.DEFAULT_LOGPROB_THOLD,
        noSpeechThold: Float = DecodingPolicy.DEFAULT_NO_SPEECH_THOLD,
        onProgress: ((Int) -> Unit)? = null,
        onSegmentDecoded: ((text: String, startMs: Long, endMs: Long) -> Unit)? = null
    ): List<WordTimestamp> {
        val whisperLang = WhisperLanguages.whisperCode(language)
        val fallbackConfig = FallbackPolicy.resolve(fallbackPolicy)
        val decodingConfig = DecodingPolicy.resolve(
            beamSize = beamSize,
            entropyThold = entropyThold,
            logprobThold = logprobThold,
            noSpeechThold = noSpeechThold
        )
        return withContext(Dispatchers.IO) {
            engineMutex.withLock {
                val handle = nativeHandle
                if (handle == 0L) return@withContext emptyList()
                val listener = onProgress?.let { ProgressListener { progress -> it(progress) } }
                val segListener = onSegmentDecoded?.let { cb -> SegmentListener { textBytes, startMs, endMs -> cb(String(textBytes, Charsets.UTF_8), startMs, endMs) } }
                val rawBytes = transcribeWithTimestamps(
                    handle = handle,
                    audioData = samples,
                    language = whisperLang,
                    translateToEnglish = translateToEnglish,
                    nThreads = getOptimalThreads(threadOverride),
                    audioCtx = audioCtx,
                    temperatureInc = fallbackConfig.temperatureInc,
                    beamSize = decodingConfig.beamSize,
                    entropyThold = decodingConfig.entropyThold,
                    logprobThold = decodingConfig.logprobThold,
                    noSpeechThold = decodingConfig.noSpeechThold,
                    vadEnabled = vadEnabled,
                    vadModelPath = vadModelPath,
                    initialPrompt = initialPrompt,
                    listener = listener,
                    segmentListener = segListener
                ) ?: return@withContext emptyList()

                lastDetectedLanguage = getDetectedLanguage(handle)
                
                val rawString = String(rawBytes, Charsets.UTF_8)
                val entries = rawString.split("\n")
                
                entries.mapNotNull { entry ->
                    if (entry.isBlank()) return@mapNotNull null
                    val parts = entry.split("\t")
                    if (parts.size != 4) return@mapNotNull null
                    WordTimestamp(
                        word = parts[0].trim(),
                        startTimeMs = parts[1].toLongOrNull() ?: return@mapNotNull null,
                        endTimeMs = parts[2].toLongOrNull() ?: return@mapNotNull null,
                        confidence = parts[3].toFloatOrNull() ?: 1.0f
                    )
                }.filter { it.word.trim().isNotBlank() && !it.word.startsWith("[") }
            }
        }
    }

    data class WordTimestamp(
        val word: String,
        val startTimeMs: Long,
        val endTimeMs: Long,
        val confidence: Float
    )

    data class WhisperNativeTimings(
        val sampleMs: Float,
        val encodeMs: Float,
        val decodeMs: Float,
        val batchdMs: Float,
        val promptMs: Float
    )

    fun getTimings(): WhisperNativeTimings? {
        val handle = nativeHandle
        if (handle == 0L) return null
        val raw = getNativeTimings(handle) ?: return null
        if (raw.size < 5) return null
        return WhisperNativeTimings(raw[0], raw[1], raw[2], raw[3], raw[4])
    }

    fun getCompiledSystemInfo(): String {
        return getSystemInfo() ?: "unknown"
    }

    fun cancelTranscription() {
        Log.i(TAG, "Requesting native transcription cancellation...")
        cancelNativeTranscription()
    }

    fun isReady(): Boolean = nativeHandle != 0L

    fun getOptimalThreads(threadOverride: Int = 0): Int {
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        } else {
            PowerManager.THERMAL_STATUS_NONE
        }
        return ThreadPolicy.computeThreads(
            cpuInfo = com.dipdev.aiautocaptioner.core.diagnostics.CpuCapability.current,
            thermalStatus = thermalStatus,
            threadOverride = threadOverride
        )
    }


    suspend fun release() {
        withContext(Dispatchers.IO) {
            engineMutex.withLock {
                val handle = nativeHandle
                if (handle != 0L) {
                    nativeHandle = 0L
                    loadedModelPath = null
                    loadedFlashAttention = null
                    freeModel(handle)
                }
            }
        }
    }


}