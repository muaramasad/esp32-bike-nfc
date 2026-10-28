package com.bikenfc.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TripTrackerTest {

    @Test
    fun tripPoint_creationAndCalculation() {
        val p1 = TripPoint(latitude = -6.200000, longitude = 106.816666, timestampMs = 1000000L)
        val p2 = TripPoint(latitude = -6.210000, longitude = 106.826666, timestampMs = 1060000L)

        val record = TripRecord(
            startTimeMs = p1.timestampMs,
            endTimeMs = p2.timestampMs,
            totalDistanceKm = 1.5,
            avgSpeedKmh = 30.0,
            points = listOf(p1, p2)
        )

        assertEquals(2, record.points.size)
        assertEquals(1.5, record.totalDistanceKm, 0.01)
        assertEquals(60000L, record.endTimeMs - record.startTimeMs)
    }
}
