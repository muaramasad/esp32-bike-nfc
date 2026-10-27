package com.bikenfc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OilTrackerTest {

    @Test
    fun parseOdometerResponse_valid() {
        val result = OilCalculator.parseOdometerResponse("OK GETODO 15240\n")
        assertEquals(15240, result)
    }

    @Test
    fun parseOdometerResponse_error() {
        val result = OilCalculator.parseOdometerResponse("ERR MUST_CHANGE\n")
        assertNull(result)
    }

    @Test
    fun parseOdometerResponse_unknownCommand_backwardCompatibility() {
        val result1 = OilCalculator.parseOdometerResponse("ERR UNKNOWN_COMMAND\n")
        val result2 = OilCalculator.parseOdometerResponse("ERR BAD_CMD\n")
        val result3 = OilCalculator.parseOdometerResponse("ERR NOT_SUPPORTED\n")
        assertNull(result1)
        assertNull(result2)
        assertNull(result3)
    }

    @Test
    fun parseOdometerResponse_malformed() {
        val result = OilCalculator.parseOdometerResponse("OK GETODO\n")
        assertNull(result)
    }

    @Test
    fun calculateStatus_userExample_withLastChangeRecord() {
        // User example: Current odometer is 10000km, last change was 9000km, interval is 2000km.
        // Expected next oil change at 11000km, remaining = 1000km.
        val nowMs = 1700000000000L
        val lastRecord = OilChangeRecord(
            odometerKm = 9000,
            timestampMs = nowMs - (10L * 24 * 60 * 60 * 1000) // 10 days ago
        )

        val result = OilCalculator.calculateStatus(
            currentOdometerKm = 10000,
            intervalKm = 2000,
            intervalMonths = 2,
            lastRecord = lastRecord,
            nowMs = nowMs
        )

        assertEquals(11000, result.nextDueOdometerKm)
        assertEquals(1000, result.remainingKm)
        assertEquals(1000, result.distanceDrivenSinceChangeKm)
        assertEquals(OilHealthStatus.GOOD, result.status)
    }

    @Test
    fun calculateStatus_firstTimeSetup_noPastRecord() {
        // First time setup: Current odometer is 10000km, no past record logged yet.
        // Baseline = 10000km, Next change = 12000km, remaining = 2000km.
        val nowMs = 1700000000000L

        val result = OilCalculator.calculateStatus(
            currentOdometerKm = 10000,
            intervalKm = 2000,
            intervalMonths = 2,
            lastRecord = null,
            nowMs = nowMs
        )

        assertEquals(12000, result.nextDueOdometerKm)
        assertEquals(2000, result.remainingKm)
        assertEquals(0, result.distanceDrivenSinceChangeKm)
        assertEquals(OilHealthStatus.GOOD, result.status)
    }

    @Test
    fun calculateStatus_odometerIncrementsOnEsp32() {
        // Odometer increments on ESP32 to 10500km, last change was 9000km, interval 2000km.
        // Next due = 11000km, remaining = 500km, driven = 1500km.
        val nowMs = 1700000000000L
        val lastRecord = OilChangeRecord(
            odometerKm = 9000,
            timestampMs = nowMs - (10L * 24 * 60 * 60 * 1000)
        )

        val result = OilCalculator.calculateStatus(
            currentOdometerKm = 10500,
            intervalKm = 2000,
            intervalMonths = 2,
            lastRecord = lastRecord,
            nowMs = nowMs
        )

        assertEquals(11000, result.nextDueOdometerKm)
        assertEquals(500, result.remainingKm)
        assertEquals(1500, result.distanceDrivenSinceChangeKm)
        assertEquals(OilHealthStatus.GOOD, result.status)
    }

    @Test
    fun calculateStatus_DueSoonKm() {
        val nowMs = 1700000000000L
        val lastRecord = OilChangeRecord(
            odometerKm = 10000,
            timestampMs = nowMs - (10L * 24 * 60 * 60 * 1000)
        )

        val result = OilCalculator.calculateStatus(
            currentOdometerKm = 11800,
            intervalKm = 2000,
            intervalMonths = 2,
            lastRecord = lastRecord,
            nowMs = nowMs
        )

        assertEquals(OilHealthStatus.DUE_SOON, result.status)
        assertEquals(200, result.remainingKm)
    }

    @Test
    fun calculateStatus_OverdueKm() {
        val nowMs = 1700000000000L
        val lastRecord = OilChangeRecord(
            odometerKm = 10000,
            timestampMs = nowMs - (10L * 24 * 60 * 60 * 1000)
        )

        val result = OilCalculator.calculateStatus(
            currentOdometerKm = 12200,
            intervalKm = 2000,
            intervalMonths = 2,
            lastRecord = lastRecord,
            nowMs = nowMs
        )

        assertEquals(OilHealthStatus.OVERDUE, result.status)
        assertEquals(-200, result.remainingKm)
    }

    @Test
    fun calculateStatus_OverdueTime() {
        val nowMs = 1700000000000L
        val lastRecord = OilChangeRecord(
            odometerKm = 10000,
            timestampMs = nowMs - (70L * 24 * 60 * 60 * 1000) // 70 days ago (~2.3 months)
        )

        val result = OilCalculator.calculateStatus(
            currentOdometerKm = 10500, // KM is fine
            intervalKm = 2000,
            intervalMonths = 2, // 2 months interval
            lastRecord = lastRecord,
            nowMs = nowMs
        )

        assertEquals(OilHealthStatus.OVERDUE, result.status)
    }
}
