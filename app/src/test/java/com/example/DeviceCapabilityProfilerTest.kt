package com.example

import com.example.ai.DeviceCapabilityProfiler
import com.example.ai.DeviceHardwareProfile
import com.example.ai.ModelTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCapabilityProfilerTest {

    private fun gb(value: Double): Long = (value * 1024.0 * 1024.0 * 1024.0).toLong()

    @Test
    fun `selects appropriate model tier across 4GB 6GB 8GB and 12GB devices`() {
        val base = DeviceHardwareProfile(
            totalRamBytes = gb(3.7),
            availableRamBytes = gb(1.8),
            isLowRamDevice = false,
            freeStorageBytes = gb(20.0),
            is64Bit = true,
            isPowerSaveMode = false,
            thermalStatus = 0,
            socModel = "TestSoC"
        )

        assertEquals(ModelTier.COMPACT, DeviceCapabilityProfiler.recommend(base).recommended.tier)
        assertEquals(ModelTier.STANDARD, DeviceCapabilityProfiler.recommend(base.copy(totalRamBytes = gb(5.6))).recommended.tier)
        assertEquals(ModelTier.BALANCED, DeviceCapabilityProfiler.recommend(base.copy(totalRamBytes = gb(7.5))).recommended.tier)
        assertEquals(ModelTier.FLAGSHIP, DeviceCapabilityProfiler.recommend(base.copy(totalRamBytes = gb(11.4))).recommended.tier)
    }

    @Test
    fun `low ram flag caps recommendation at compact`() {
        val profile = DeviceHardwareProfile(
            totalRamBytes = gb(8.0),
            availableRamBytes = gb(2.0),
            isLowRamDevice = true,
            freeStorageBytes = gb(32.0),
            is64Bit = true,
            isPowerSaveMode = false,
            thermalStatus = 0,
            socModel = "Test"
        )
        val rec = DeviceCapabilityProfiler.recommend(profile)
        assertEquals(ModelTier.COMPACT, rec.recommended.tier)
    }

    @Test
    fun `insufficient storage steps down tier or flags storage requirement`() {
        val flagshipWithSmallFreeSpace = DeviceHardwareProfile(
            totalRamBytes = gb(12.0),
            availableRamBytes = gb(6.0),
            isLowRamDevice = false,
            freeStorageBytes = gb(1.6),
            is64Bit = true,
            isPowerSaveMode = false,
            thermalStatus = 0,
            socModel = "Test"
        )
        val recStepDown = DeviceCapabilityProfiler.recommend(flagshipWithSmallFreeSpace)
        assertEquals(ModelTier.STANDARD, recStepDown.recommended.tier)
        assertTrue(recStepDown.hasEnoughStorage)

        val tinyStorage = flagshipWithSmallFreeSpace.copy(freeStorageBytes = gb(0.4))
        val recBlocked = DeviceCapabilityProfiler.recommend(tinyStorage)
        assertEquals(ModelTier.COMPACT, recBlocked.recommended.tier)
        assertFalse(recBlocked.hasEnoughStorage)
    }

    @Test
    fun `warns on 32-bit device and stays quiet on modern 64-bit device`() {
        val ok = DeviceHardwareProfile(gb(7.6), gb(3.5), false, gb(20.0), true, false, 0, "Snapdragon")
        assertNull(DeviceCapabilityProfiler.recommend(ok).lowMemoryWarning)

        val arm32 = ok.copy(is64Bit = false)
        assertNotNull(DeviceCapabilityProfiler.recommend(arm32).lowMemoryWarning)
    }
}
