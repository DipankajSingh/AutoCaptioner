package com.dipdev.aiautocaptioner.core.whisper

import com.dipdev.aiautocaptioner.core.benchmark.BenchConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackPolicyTest {

    @Test
    fun `default policy resolves to standard 0_2 temperature increment`() {
        val cfg = FallbackPolicy.resolve("default")
        assertEquals(FallbackPolicy.POLICY_DEFAULT, cfg.policyName)
        assertEquals(0.0f, cfg.initialTemperature, 0.0001f)
        assertEquals(0.2f, cfg.temperatureInc, 0.0001f)
    }

    @Test
    fun `reduced policy resolves to 0_4 temperature increment`() {
        val cfg = FallbackPolicy.resolve("reduced")
        assertEquals(FallbackPolicy.POLICY_REDUCED, cfg.policyName)
        assertEquals(0.0f, cfg.initialTemperature, 0.0001f)
        assertEquals(0.4f, cfg.temperatureInc, 0.0001f)
    }

    @Test
    fun `single_pass policy resolves to zero temperature increment`() {
        val cfg = FallbackPolicy.resolve("single_pass")
        assertEquals(FallbackPolicy.POLICY_SINGLE_PASS, cfg.policyName)
        assertEquals(0.0f, cfg.initialTemperature, 0.0001f)
        assertEquals(0.0f, cfg.temperatureInc, 0.0001f)
    }

    @Test
    fun `unknown or blank policy falls back safely to default`() {
        assertEquals(0.2f, FallbackPolicy.resolve(null).temperatureInc, 0.0001f)
        assertEquals(0.2f, FallbackPolicy.resolve("").temperatureInc, 0.0001f)
        assertEquals(0.2f, FallbackPolicy.resolve("invalid_mode").temperatureInc, 0.0001f)
        assertEquals(FallbackPolicy.POLICY_DEFAULT, FallbackPolicy.resolve("UNKNOWN").policyName)
    }

    @Test
    fun `policy resolution is case-insensitive and trims whitespace`() {
        assertEquals(0.4f, FallbackPolicy.resolve("  REDUCED ").temperatureInc, 0.0001f)
        assertEquals(0.0f, FallbackPolicy.resolve(" Single_Pass ").temperatureInc, 0.0001f)
    }

    @Test
    fun `BenchConfig exposes flashAttention and fallbackPolicy defaults and overrides`() {
        val defaults = BenchConfig()
        assertTrue(defaults.flashAttention)
        assertEquals("default", defaults.fallbackPolicy)

        val override = BenchConfig(flashAttention = false, fallbackPolicy = "single_pass")
        assertFalse(override.flashAttention)
        assertEquals("single_pass", override.fallbackPolicy)
    }
}
