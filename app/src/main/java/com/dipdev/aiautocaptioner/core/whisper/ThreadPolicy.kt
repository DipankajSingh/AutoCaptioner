package com.dipdev.aiautocaptioner.core.whisper

import android.os.PowerManager
import com.dipdev.aiautocaptioner.core.diagnostics.CpuCapabilityInfo

/**
 * Thread selection policy for Whisper transcription (E5.2).
 * On ARM big.LITTLE architectures, spawning more worker threads than available big/performance
 * cores forces execution onto slow efficiency cores, creating severe thread-barrier
 * synchronization latency.
 *
 * This policy computes:
 * 1. Base threads = big core count (capped at 4 to leave UI/OS headroom).
 * 2. Reduces threads progressively under thermal throttling to prevent hardware clock drops.
 * 3. Respects explicit user / benchmark thread overrides while guarding against thermal emergencies.
 */
object ThreadPolicy {

    // Known ARM Cortex little / efficiency core parts
    private val LITTLE_CORE_PARTS = setOf(
        "0xd03", // Cortex-A53
        "0xd04", // Cortex-A35
        "0xd05", // Cortex-A55
        "0xd46", // Cortex-A510
        "0xd47"  // Cortex-A520
    )

    // Known ARM Cortex big / performance & prime cores
    private val BIG_CORE_PARTS = setOf(
        "0xd07", // Cortex-A57
        "0xd08", // Cortex-A72
        "0xd09", // Cortex-A73
        "0xd0a", // Cortex-A75
        "0xd0b", // Cortex-A78
        "0xd0c", // Cortex-A76
        "0xd0d", // Cortex-A77
        "0xd41", // Cortex-A710
        "0xd42", // Cortex-A715
        "0xd43", // Cortex-A720
        "0xd44", // Cortex-A725
        "0xd48", // Cortex-X1
        "0xd4c", // Cortex-X2
        "0xd4e", // Cortex-X3
        "0xd4f", // Cortex-X4
        "0xd80"  // Cortex-X925
    )

    /**
     * Determines the optimal number of worker threads for Whisper inference.
     *
     * @param cpuInfo Hardware capability and core topology.
     * @param thermalStatus Thermal status code (matches android.os.PowerManager.THERMAL_STATUS_*).
     * @param threadOverride Explicit override from BenchConfig or user settings (0 = auto).
     */
    fun computeThreads(
        cpuInfo: CpuCapabilityInfo,
        thermalStatus: Int = PowerManager.THERMAL_STATUS_NONE,
        threadOverride: Int = 0
    ): Int {
        // In severe thermal emergencies, always throttle to 1 thread regardless of override
        if (thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            return 1
        }

        // If explicit override is given and valid, apply moderate thermal reduction if needed
        if (threadOverride > 0) {
            return when (thermalStatus) {
                PowerManager.THERMAL_STATUS_LIGHT -> maxOf(1, threadOverride - 1)
                PowerManager.THERMAL_STATUS_MODERATE -> maxOf(1, threadOverride / 2)
                else -> threadOverride
            }
        }

        val bigCores = countBigCores(cpuInfo)
        val baseThreads = if (bigCores > 0) {
            // Cap at 4 big cores to leave headroom for UI/render thread & audio pipeline
            minOf(bigCores, 4)
        } else {
            // Fallback if CPU part identification is unavailable:
            // For 8+ cores: assume 4 big cores. For 6 cores: assume 2. For <= 4 cores: use coreCount.
            when {
                cpuInfo.coreCount >= 8 -> 4
                cpuInfo.coreCount >= 6 -> 2
                else -> maxOf(1, cpuInfo.coreCount)
            }
        }

        return when (thermalStatus) {
            PowerManager.THERMAL_STATUS_LIGHT -> maxOf(1, baseThreads - 1)
            PowerManager.THERMAL_STATUS_MODERATE -> maxOf(1, baseThreads / 2)
            else -> baseThreads
        }
    }

    /**
     * Counts the number of big / performance cores based on cpuParts.
     */
    fun countBigCores(cpuInfo: CpuCapabilityInfo): Int {
        if (cpuInfo.cpuParts.isEmpty()) return 0
        var count = 0
        for (part in cpuInfo.cpuParts) {
            val normalized = part.trim().lowercase()
            if (BIG_CORE_PARTS.contains(normalized)) {
                count++
            }
        }
        return count
    }
}
