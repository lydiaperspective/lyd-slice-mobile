package com.lydiaperspective.lydslice.printer

import com.lydiaperspective.lydslice.data.MarlinRoboProfile
import com.lydiaperspective.lydslice.data.PrintSettings
import org.junit.Assert.*
import org.junit.Test

class BedMeshTest {
    @Test fun parsesRealFirmwareOutputWithBusyAndAutoTemperature() {
        val mesh = BedMesh.parse(listOf(
            "echo:busy: processing", "T:15.35 /0.00 B:16.17 /0.00 @:0 B@:0",
            "Bilinear Leveling Grid:", "      0      1      2",
            "  0 -0.419 -0.082 -0.262", "echo:busy: processing",
            "  1 -0.249 -0.004 -0.791", "  2 -0.229 -0.010 -0.635",
            "echo:Settings Stored (597 bytes; crc 51404)",
            "//action:notification Settings Stored", "ok P15 B3"
        ))
        assertEquals(-0.419, mesh.rows[0][0], 0.0001)
        assertEquals(-0.635, mesh.rows[2][2], 0.0001)
        assertEquals(0.787, mesh.spread, 0.0001)
        assertEquals(-0.791, mesh.minimum, 0.0001)
        assertTrue(mesh.xTilt < 0)
        assertTrue(mesh.nonPlanarSpread > 0.15)
    }

    @Test fun separatesPlanarSlopeFromWarp() {
        val mesh = BedMesh(listOf(listOf(-0.3, -0.1, 0.1), listOf(-0.2, 0.0, 0.2), listOf(-0.1, 0.1, 0.3)))
        assertEquals(0.4, mesh.xTilt, 0.0001)
        assertEquals(0.2, mesh.yTilt, 0.0001)
        assertEquals(0.0, mesh.nonPlanarSpread, 0.0001)
        assertEquals(0.15, mesh.estimatedTurns(300.0), 0.0001)
    }

    @Test fun flatMeshDoesNotSuggestAdjustmentEvenWithGlobalOffset() {
        val mesh = BedMesh(List(3) { List(3) { 1.0 } })
        assertEquals(0.0, mesh.spread, 0.0)
        assertEquals(0.0, mesh.estimatedTurns(300.0), 0.0)
    }

    @Test fun malformedOrMissingMeshesAreRejected() {
        val invalid = listOf(
            listOf("ok P15 B3"),
            listOf("Bilinear Leveling Grid:", "0 1 2", "0 0 0 0", "1 0 0 0", "ok"),
            listOf("Bilinear Leveling Grid:", "0 1 2", "0 0 NaN 0", "1 0 0 0", "2 0 0 0"),
            listOf("Bilinear Leveling Grid:", "0 1 2", "0 0 0 0", "2 0 0 0", "1 0 0 0"),
            listOf("Bilinear Leveling Grid:", "0 1", "0 0 0", "1 0 0")
        )
        invalid.forEach { assertTrue(runCatching { BedMesh.parse(it) }.isFailure) }
    }

    @Test fun caliperCorrectionUsesFourMillimeterLead() {
        val right = BedMesh.confirmedAdjustment(50.0, 50.5)
        assertEquals("right", right.higherSide)
        assertEquals(0.5, right.distanceMm, 0.0001)
        assertEquals(45.0, right.degrees, 0.0001)
        assertEquals("left", BedMesh.confirmedAdjustment(50.5, 50.0).higherSide)
        assertEquals("neither", BedMesh.confirmedAdjustment(50.0, 50.0).higherSide)
        assertTrue(runCatching { BedMesh.confirmedAdjustment(Double.NaN, 50.0) }.isFailure)
    }

    @Test fun modernStartKeepsEepromProbeOffsetAndHomesBeforeLeveling() {
        val commands = MarlinRoboProfile.start.lines().map { it.substringBefore(';').trim() }
        assertFalse(commands.any { it.startsWith("M565") || it.startsWith("M851") || it.startsWith("M500") })
        assertTrue(commands.indexOf("G28") < commands.indexOf("G29"))
        assertTrue(commands.indexOfFirst { it.startsWith("M190") } < commands.indexOf("G28"))
        assertTrue(commands.indexOfFirst { it.startsWith("M109") } > commands.indexOf("G29"))
        assertTrue(MarlinRoboProfile.prime.contains("G92 E0"))
        assertEquals("5", MarlinRoboProfile.motionSettings(PrintSettings())["machine_max_speed_z"])
    }
}
