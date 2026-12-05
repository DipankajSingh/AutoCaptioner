package com.dipdev.aiautocaptioner.core.whisper

import com.dipdev.aiautocaptioner.core.benchmark.BenchConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodingPolicyTest {

    @Test
    fun `default resolution uses greedy decoding and standard whisper thresholds`() {
        val cfg = DecodingPolicy.resolve()
        assertFalse(cfg.useBeamSearch)
        assertEquals(DecodingPolicy.GREEDY_BEAM_SIZE, cfg.beamSize)
        assertEquals(2.4f, cfg.entropyThold, 0.0001f)
        assertEquals(-1.0f, cfg.logprobThold, 0.0001f)
        assertEquals(0.6f, cfg.noSpeechThold, 0.0001f)
    }

    @Test
    fun `beamSize leq 1 disables beam search and normalizes to 1`() {
        listOf(-2, 0, 1).forEach { requested ->
            val cfg = DecodingPolicy.resolve(beamSize = requested)
            assertFalse("beamSize=$requested should stay greedy", cfg.useBeamSearch)
            assertEquals(1, cfg.beamSize)
        }
    }

    @Test
    fun `beamSize 2 to 5 enables beam search without altering valid width`() {
        for (beam in 2..5) {
            val cfg = DecodingPolicy.resolve(beamSize = beam)
            assertTrue("beamSize=$beam should enable beam search", cfg.useBeamSearch)
            assertEquals(beam, cfg.beamSize)
        }
    }

    @Test
    fun `beamSize above 5 is clamped to max beam size 5`() {
        val cfg = DecodingPolicy.resolve(beamSize = 10)
        assertTrue(cfg.useBeamSearch)
        assertEquals(5, cfg.beamSize)
    }

    @Test
    fun `hallucination thresholds clamp and guard non-finite or invalid inputs`() {
        val clampedNoSpeech = DecodingPolicy.resolve(noSpeechThold = 1.5f)
        assertEquals(1.0f, clampedNoSpeech.noSpeechThold, 0.0001f)

        val negativeNoSpeech = DecodingPolicy.resolve(noSpeechThold = -0.2f)
        assertEquals(0.0f, negativeNoSpeech.noSpeechThold, 0.0001f)

        val invalidAll = DecodingPolicy.resolve(
            entropyThold = Float.NaN,
            logprobThold = 0.5f,
            noSpeechThold = Float.POSITIVE_INFINITY
        )
        assertEquals(DecodingPolicy.DEFAULT_ENTROPY_THOLD, invalidAll.entropyThold, 0.0001f)
        assertEquals(DecodingPolicy.DEFAULT_LOGPROB_THOLD, invalidAll.logprobThold, 0.0001f)
        assertEquals(DecodingPolicy.DEFAULT_NO_SPEECH_THOLD, invalidAll.noSpeechThold, 0.0001f)
    }

    @Test
    fun `valid custom hallucination thresholds pass through verbatim`() {
        val cfg = DecodingPolicy.resolve(
            beamSize = 3,
            entropyThold = 2.0f,
            logprobThold = -0.7f,
            noSpeechThold = 0.45f
        )
        assertTrue(cfg.useBeamSearch)
        assertEquals(3, cfg.beamSize)
        assertEquals(2.0f, cfg.entropyThold, 0.0001f)
        assertEquals(-0.7f, cfg.logprobThold, 0.0001f)
        assertEquals(0.45f, cfg.noSpeechThold, 0.0001f)
    }

    @Test
    fun `BenchConfig exposes beamSize and hallucination thresholds with expected defaults`() {
        val defaults = BenchConfig()
        assertEquals(1, defaults.beamSize)
        assertEquals(2.4f, defaults.entropyThold, 0.0001f)
        assertEquals(-1.0f, defaults.logprobThold, 0.0001f)
        assertEquals(0.6f, defaults.noSpeechThold, 0.0001f)

        val accurate = BenchConfig(
            beamSize = 4,
            entropyThold = 2.1f,
            logprobThold = -0.8f,
            noSpeechThold = 0.5f
        )
        assertEquals(4, accurate.beamSize)
        assertEquals(2.1f, accurate.entropyThold, 0.0001f)
        assertEquals(-0.8f, accurate.logprobThold, 0.0001f)
        assertEquals(0.5f, accurate.noSpeechThold, 0.0001f)
    }
}
