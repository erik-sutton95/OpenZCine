package com.opencapture.openzcine

import android.os.PowerManager
import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidThermalPolicyTest {
    @Test
    fun `host thermal statuses map monotonically to the shared tiers`() {
        assertEquals(AndroidThermalTier.NOMINAL, androidThermalTierFor(PowerManager.THERMAL_STATUS_NONE))
        assertEquals(AndroidThermalTier.FAIR, androidThermalTierFor(PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(AndroidThermalTier.FAIR, androidThermalTierFor(PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(AndroidThermalTier.SERIOUS, androidThermalTierFor(PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(AndroidThermalTier.CRITICAL, androidThermalTierFor(PowerManager.THERMAL_STATUS_CRITICAL))
        assertEquals(AndroidThermalTier.CRITICAL, androidThermalTierFor(PowerManager.THERMAL_STATUS_SHUTDOWN))
    }

    @Test
    fun `scope cadence follows shared sparse dense and thermal shedding`() {
        assertEquals(40_000_000L, scopePeriodNanos(1, AndroidThermalTier.NOMINAL))
        assertEquals(100_000_000L, scopePeriodNanos(3, AndroidThermalTier.NOMINAL))
        assertEquals(100_000_000L, scopePeriodNanos(4, AndroidThermalTier.FAIR))
        assertEquals(120_000_000L, scopePeriodNanos(1, AndroidThermalTier.SERIOUS))
        assertEquals(500_000_000L, scopePeriodNanos(5, AndroidThermalTier.CRITICAL))
    }

    @Test
    fun `battery saver sheds scopes like a serious device without loosening a hotter one`() {
        assertEquals(120_000_000L, scopePeriodNanos(1, AndroidThermalTier.NOMINAL, powerSave = true))
        assertEquals(300_000_000L, scopePeriodNanos(3, AndroidThermalTier.FAIR, powerSave = true))
        assertEquals(120_000_000L, scopePeriodNanos(1, AndroidThermalTier.SERIOUS, powerSave = true))
        assertEquals(500_000_000L, scopePeriodNanos(5, AndroidThermalTier.CRITICAL, powerSave = true))
        assertEquals(40_000_000L, scopePeriodNanos(1, AndroidThermalTier.NOMINAL, powerSave = false))
    }
}
