package com.dipdev.aiautocaptioner.core.whisper

/**
 * Temperature fallback policy for Whisper decoding (E5.1).
 * Controls `params.temperature` and `params.temperature_inc` in whisper.cpp.
 *
 * Policies:
 * - `"default"`: Standard whisper.cpp fallback (temp = 0.0, step = 0.2 -> retries at 0.2, 0.4, 0.6, 0.8, 1.0).
 * - `"reduced"`: Fewer fallback passes (temp = 0.0, step = 0.4 -> retries at 0.4, 0.8).
 * - `"single_pass"`: Greedy single-pass decoding without temperature retries (temp = 0.0, step = 0.0).
 */
object FallbackPolicy {

    const val POLICY_DEFAULT = "default"
    const val POLICY_REDUCED = "reduced"
    const val POLICY_SINGLE_PASS = "single_pass"

    data class Config(
        val policyName: String,
        val initialTemperature: Float,
        val temperatureInc: Float
    )

    fun resolve(policyName: String?): Config {
        return when (policyName?.trim()?.lowercase()) {
            POLICY_REDUCED -> Config(
                policyName = POLICY_REDUCED,
                initialTemperature = 0.0f,
                temperatureInc = 0.4f
            )
            POLICY_SINGLE_PASS -> Config(
                policyName = POLICY_SINGLE_PASS,
                initialTemperature = 0.0f,
                temperatureInc = 0.0f
            )
            else -> Config(
                policyName = POLICY_DEFAULT,
                initialTemperature = 0.0f,
                temperatureInc = 0.2f
            )
        }
    }
}
