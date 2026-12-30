package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationSourcesTest {
    private val all = listOf("passive", "network", "gps", "fused")
    private val now = 1_798_628_895_000L
    private val uptime = 2_103_500_000_000L

    @Test fun android11KeepsGpsAvailableWhenNetworkIsSilent() {
        assertEquals(listOf("network", "gps"), locationSources(all, fused = null, fine = true))
        assertEquals(listOf("gps"), locationSources(listOf("gps"), fused = null, fine = true))
        assertEquals(listOf("network"), locationSources(listOf("network"), fused = null, fine = true))
    }

    @Test fun newerDevicesPreferFusedAndCanFallBackToNetworkWhenItIsAbsent() {
        assertEquals(listOf("fused", "gps"), locationSources(all, "fused", fine = true))
        assertEquals(listOf("network", "gps"), locationSources(listOf("network", "gps"), "fused", fine = true))
    }

    @Test fun approximatePermissionNeverSelectsGpsEvenForTheCache() {
        assertEquals(listOf("network"), locationSources(all, fused = null, fine = false))
        assertEquals(listOf("fused"), locationSources(all, "fused", fine = false))
        assertTrue(locationSources(listOf("gps"), fused = null, fine = false).isEmpty())
        assertTrue(locationSources(listOf("passive"), "fused", fine = true).isEmpty())
        assertTrue(locationSources(emptyList(), fused = null, fine = true).isEmpty())
    }

    @Test fun normalElapsedTimeWinsEvenIfWallTimeChanges() {
        assertEquals(uptime - 10L, fixTimeNanos(uptime - 10L, now - 90_000, uptime, now, true))
        assertEquals(uptime, fixTimeNanos(uptime, now + 90_000, uptime, now, false))
    }

    @Test fun fixesExpireAtFifteenMinutesAndCannotBeInTheFuture() {
        assertTrue(recentFix(uptime - 900_000_000_000L + 1, uptime))
        assertFalse(recentFix(uptime - 900_000_000_000L, uptime))
        assertFalse(recentFix(uptime + 1, uptime))
        assertFalse(recentFix(0, 1))
        assertFalse(recentFix(-1, 1))
    }

    @Test fun android11GpsInUnixNanosecondsKeepsItsActualAge() {
        val utc = now - 47_561L
        assertEquals(uptime - 47_561_000_000L, fixTimeNanos(utc * 1_000_000L, utc, uptime, now, true))
        assertNull(fixTimeNanos(utc * 1_000_000L, utc, uptime, now, false))
        val expired = now - 900_000L
        assertNull(fixTimeNanos(expired * 1_000_000L, expired, uptime, now, true))
    }

    @Test fun unrelatedFutureAndPreBootTimestampsAreRejected() {
        assertNull(fixTimeNanos(uptime + 1L, now, uptime, now, true))
        assertNull(fixTimeNanos((now + 1) * 1_000_000L, now + 1, uptime, now, true))
        assertNull(fixTimeNanos(now * 1_000_000L, now - 9_000, uptime, now, true))
        assertNull(fixTimeNanos((now - 600) * 1_000_000L, now - 600, 500_000_000, now, true))
        assertNull(fixTimeNanos(0, now, uptime, now, true))
    }
}
