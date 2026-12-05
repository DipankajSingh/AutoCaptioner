package com.dipdev.aiautocaptioner.core.whisper

/**
 * Decoding strategy and hallucination-control configuration for Whisper (E5.6 & E5.7).
 *
 * - E5.6 (Beam Search): Greedy decoding (`beamSize <= 1`) vs. beam search (`beamSize in 2..5`).
 * - E5.7 (Hallucination Controls): Whisper entropy, average log-probability, and no-speech thresholds.
 */
object DecodingPolicy {

    const val GREEDY_BEAM_SIZE = 1
    const val MIN_BEAM_SIZE = 2
    const val MAX_BEAM_SIZE = 5

    const val DEFAULT_ENTROPY_THOLD = 2.4f
    const val DEFAULT_LOGPROB_THOLD = -1.0f
    const val DEFAULT_NO_SPEECH_THOLD = 0.6f

    data class Config(
        val useBeamSearch: Boolean,
        val beamSize: Int,
        val entropyThold: Float,
        val logprobThold: Float,
        val noSpeechThold: Float
    )

    /**
     * Resolves and clamps decoding strategy and hallucination-control thresholds.
     *
     * @param beamSize Requested beam width (`<= 1` uses greedy; `>= 2` enables beam search clamped to `[2, 5]`).
     * @param entropyThold Whisper gzip compression / entropy failure threshold (default `2.4f`).
     * @param logprobThold Average token log-probability threshold (default `-1.0f`).
     * @param noSpeechThold Silence probability threshold clamped to `[0.0f, 1.0f]` (default `0.6f`).
     */
    fun resolve(
        beamSize: Int = GREEDY_BEAM_SIZE,
        entropyThold: Float = DEFAULT_ENTROPY_THOLD,
        logprobThold: Float = DEFAULT_LOGPROB_THOLD,
        noSpeechThold: Float = DEFAULT_NO_SPEECH_THOLD
    ): Config {
        val useBeamSearch = beamSize >= MIN_BEAM_SIZE
        val effectiveBeamSize = if (useBeamSearch) {
            beamSize.coerceIn(MIN_BEAM_SIZE, MAX_BEAM_SIZE)
        } else {
            GREEDY_BEAM_SIZE
        }

        val safeEntropy = if (entropyThold.isFinite() && entropyThold > 0f) {
            entropyThold
        } else {
            DEFAULT_ENTROPY_THOLD
        }

        val safeLogprob = if (logprobThold.isFinite() && logprobThold <= 0f) {
            logprobThold
        } else {
            DEFAULT_LOGPROB_THOLD
        }

        val safeNoSpeech = if (noSpeechThold.isFinite()) {
            noSpeechThold.coerceIn(0.0f, 1.0f)
        } else {
            DEFAULT_NO_SPEECH_THOLD
        }

        return Config(
            useBeamSearch = useBeamSearch,
            beamSize = effectiveBeamSize,
            entropyThold = safeEntropy,
            logprobThold = safeLogprob,
            noSpeechThold = safeNoSpeech
        )
    }
}
