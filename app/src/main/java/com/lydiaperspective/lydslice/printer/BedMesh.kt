package com.lydiaperspective.lydslice.printer

import com.lydiaperspective.lydslice.data.MarlinRoboProfile
import kotlin.math.abs

/**
 * Marlin bilinear output is rows of increasing Y (front to back), columns
 * increasing X (left to right). Values are offsets from the probe datum,
 * not absolute clearance and not independent screw measurements.
 */
data class BedMesh(val rows: List<List<Double>>) {
    init {
        require(rows.size == 3 && rows.all { row ->
            row.size == 3 && row.all { it.isFinite() && abs(it) <= 20.0 }
        }) { "Expected nine finite bilinear probe readings." }
    }

    val minimum = rows.flatten().minOrNull()!!
    val maximum = rows.flatten().maxOrNull()!!
    val spread = maximum - minimum
    val left = rows.map { it.first() }.average()
    val right = rows.map { it.last() }.average()
    val front = rows.first().average()
    val rear = rows.last().average()
    val xTilt = right - left
    val yTilt = rear - front
    val average = rows.flatten().average()
    // Least-squares planar fit on an evenly spaced, symmetric 3×3 grid.
    val residuals = rows.mapIndexed { y, row ->
        row.mapIndexed { x, value ->
            value - (average + (x - 1) * xTilt / 2 + (y - 1) * yTilt / 2)
        }
    }
    val nonPlanarSpread = residuals.flatten().let { it.maxOrNull()!! - it.minOrNull()!! }

    /** Predicted gantry correction only IF the X slope is entirely gantry tilt. */
    fun estimatedTurns(screwSpacingMm: Double): Double {
        require(screwSpacingMm.isFinite() && screwSpacingMm > 0)
        return abs(xTilt) * screwSpacingMm /
            (MarlinRoboProfile.PROBE_SPAN_MM * MarlinRoboProfile.Z_LEAD_MM)
    }

    companion object {
        private val heading = Regex("^Bilinear Leveling Grid:\\s*$", RegexOption.IGNORE_CASE)
        private val columns = Regex("^0\\s+1\\s+2$")
        private val number = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")

        /** Accept a fresh complete G29 report only. Never substitute cached M420 data. */
        fun parse(lines: List<String>): BedMesh {
            val start = lines.indexOfLast { heading.matches(it.trim()) }
            require(start >= 0) { "G29 did not return a fresh bilinear leveling grid." }
            val grid = mutableListOf<List<Double>>()
            var headerSeen = false
            for (raw in lines.drop(start + 1)) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("echo:busy:", true) ||
                    line.startsWith("T:", true) || line.startsWith("T0:", true) ||
                    line.startsWith("B:", true)) continue
                if (!headerSeen) {
                    require(columns.matches(line)) { "Expected a 3-column Marlin grid." }
                    headerSeen = true
                    continue
                }
                val fields = line.split(Regex("\\s+"))
                require(fields.size == 4 && fields[0] == grid.size.toString()) {
                    "G29 returned an incomplete or unexpected mesh row."
                }
                require(fields.drop(1).all(number::matches)) { "Invalid mesh value." }
                grid.add(fields.drop(1).map { it.toDouble() })
                if (grid.size == 3) return BedMesh(grid)
            }
            error("G29 returned fewer than nine probe readings.")
        }

        fun confirmedAdjustment(leftGapMm: Double, rightGapMm: Double): ScrewAdjustment {
            require(leftGapMm.isFinite() && rightGapMm.isFinite() &&
                leftGapMm >= 0 && rightGapMm >= 0)
            val difference = rightGapMm - leftGapMm
            return ScrewAdjustment(
                higherSide = when {
                    difference > 0 -> "right"
                    difference < 0 -> "left"
                    else -> "neither"
                },
                distanceMm = abs(difference),
                turns = abs(difference) / MarlinRoboProfile.Z_LEAD_MM
            )
        }
    }
}

data class ScrewAdjustment(val higherSide: String, val distanceMm: Double, val turns: Double) {
    val degrees get() = 360 * turns
}
