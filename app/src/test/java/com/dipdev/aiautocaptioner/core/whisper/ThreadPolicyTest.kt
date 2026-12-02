package com.dipdev.aiautocaptioner.core.whisper

import android.os.PowerManager
import com.dipdev.aiautocaptioner.core.diagnostics.CpuCapabilityInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class ThreadPolicyTest {

    private fun createCpuInfo(
        cpuParts: List<String>,
        coreCount: Int = cpuParts.size
    ): CpuCapabilityInfo {
        return CpuCapabilityInfo(
            features = emptySet(),
            cpuParts = cpuParts,
            coreCount = coreCount,
            hasAsimddp = false,
            hasFphp = false,
            hasAsimdhp = false,
            hasI8mm = false,
            hasBf16 = false,
            hasSve = false,
            isArmv82Supported = false,
            manufacturer = "Test",
            model = "TestModel",
            hardware = "TestHardware",
            board = "TestBoard",
            sdkInt = 34
        )
    }

    @Test
    fun `dimensity 7050 with 2 big A78 cores allocates exactly 2 threads`() {
        // Dimensity 7050 (MT6835): 6x Cortex-A55 (0xd05) + 2x Cortex-A78 (0xd0b)
        val dimensity7050 = createCpuInfo(
            cpuParts = listOf("0xd05", "0xd05", "0xd05", "0xd05", "0xd05", "0xd05", "0xd0b", "0xd0b")
        )

        assertEquals(2, ThreadPolicy.countBigCores(dimensity7050))
        assertEquals(2, ThreadPolicy.computeThreads(dimensity7050, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(1, ThreadPolicy.computeThreads(dimensity7050, PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(1, ThreadPolicy.computeThreads(dimensity7050, PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(1, ThreadPolicy.computeThreads(dimensity7050, PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(1, ThreadPolicy.computeThreads(dimensity7050, PowerManager.THERMAL_STATUS_CRITICAL))
    }

    @Test
    fun `helio P70 with 4 big A73 cores allocates exactly 4 threads`() {
        // Helio P70 (MT6771): 4x Cortex-A53 (0xd03) + 4x Cortex-A73 (0xd09)
        val helioP70 = createCpuInfo(
            cpuParts = listOf("0xd03", "0xd03", "0xd03", "0xd03", "0xd09", "0xd09", "0xd09", "0xd09")
        )

        assertEquals(4, ThreadPolicy.countBigCores(helioP70))
        assertEquals(4, ThreadPolicy.computeThreads(helioP70, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(3, ThreadPolicy.computeThreads(helioP70, PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(2, ThreadPolicy.computeThreads(helioP70, PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(1, ThreadPolicy.computeThreads(helioP70, PowerManager.THERMAL_STATUS_SEVERE))
    }

    @Test
    fun `flagship chip with 5 big and prime cores is capped at 4 threads for system headroom`() {
        // 1x Cortex-X3 (0xd4e) + 4x Cortex-A715 (0xd42) + 3x Cortex-A510 (0xd46)
        val flagship = createCpuInfo(
            cpuParts = listOf("0xd4e", "0xd42", "0xd42", "0xd42", "0xd42", "0xd46", "0xd46", "0xd46")
        )

        assertEquals(5, ThreadPolicy.countBigCores(flagship))
        // Capped at 4 base threads
        assertEquals(4, ThreadPolicy.computeThreads(flagship, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(3, ThreadPolicy.computeThreads(flagship, PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(2, ThreadPolicy.computeThreads(flagship, PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(1, ThreadPolicy.computeThreads(flagship, PowerManager.THERMAL_STATUS_SEVERE))
    }

    @Test
    fun `fallback when cpuParts is empty uses core count heuristic`() {
        val unknown8Core = createCpuInfo(cpuParts = emptyList(), coreCount = 8)
        assertEquals(4, ThreadPolicy.computeThreads(unknown8Core, PowerManager.THERMAL_STATUS_NONE))

        val unknown6Core = createCpuInfo(cpuParts = emptyList(), coreCount = 6)
        assertEquals(2, ThreadPolicy.computeThreads(unknown6Core, PowerManager.THERMAL_STATUS_NONE))

        val unknown4Core = createCpuInfo(cpuParts = emptyList(), coreCount = 4)
        assertEquals(4, ThreadPolicy.computeThreads(unknown4Core, PowerManager.THERMAL_STATUS_NONE))

        val unknown2Core = createCpuInfo(cpuParts = emptyList(), coreCount = 2)
        assertEquals(2, ThreadPolicy.computeThreads(unknown2Core, PowerManager.THERMAL_STATUS_NONE))
    }

    @Test
    fun `explicit thread override is respected but bounded by thermal throttle`() {
        val cpu = createCpuInfo(
            cpuParts = listOf("0xd05", "0xd05", "0xd05", "0xd05", "0xd05", "0xd05", "0xd0b", "0xd0b")
        )

        // Normal: override 6 threads
        assertEquals(6, ThreadPolicy.computeThreads(cpu, PowerManager.THERMAL_STATUS_NONE, threadOverride = 6))
        // Light: 6 - 1 = 5
        assertEquals(5, ThreadPolicy.computeThreads(cpu, PowerManager.THERMAL_STATUS_LIGHT, threadOverride = 6))
        // Moderate: 6 / 2 = 3
        assertEquals(3, ThreadPolicy.computeThreads(cpu, PowerManager.THERMAL_STATUS_MODERATE, threadOverride = 6))
        // Severe: emergency throttle to 1
        assertEquals(1, ThreadPolicy.computeThreads(cpu, PowerManager.THERMAL_STATUS_SEVERE, threadOverride = 6))
    }
}
