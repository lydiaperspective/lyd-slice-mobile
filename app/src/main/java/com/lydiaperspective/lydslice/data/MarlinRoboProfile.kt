package com.lydiaperspective.lydslice.data

/** Configuration pinned to LYD Robo3D R1+ Marlin 2.1.3 (v0.2.1).
 * Keep firmware EEPROM settings authoritative: a slicer must not reset M851 or
 * raise controller safety limits. This is a profile, not a firmware flash.
 */
object MarlinRoboProfile {
    const val ID = "robo3d-r1-plus"
    const val FIRMWARE_MODE = "lyd-marlin-2.1.3"
    const val LEGACY_MODE = "legacy-m565"
    const val GENERIC_MODE = "generic"
    const val PROBE_SPAN_MM = 200.0
    const val Z_LEAD_MM = 4.0
    const val MAX_NOZZLE_C = 260
    const val MAX_BED_C = 100
    const val MAX_XY_SPEED = 150
    const val PRINT_ACCELERATION = 800
    const val TRAVEL_ACCELERATION = 1000
    const val RETRACT_ACCELERATION = 1000
    const val MAX_Z_SPEED = 5
    const val MAX_E_SPEED = 25
    const val MAX_VOLUMETRIC_PLA = 9.0

    val start = """
        ; LYD Robo R1+ / Marlin 2.1.3
        ; Use the calibrated M851 offset already stored in the printer.
        G21
        G90
        M83
        M140 S[bed_temperature_initial_layer_single]
        M104 S150
        M190 S[bed_temperature_initial_layer_single]
        G28
        G29
        M104 S[nozzle_temperature_initial_layer]
        M109 S[nozzle_temperature_initial_layer]
        M83
        G92 E0
    """.trimIndent()

    val prime = """
        ; Verify this purge path is clear of bed clips and protectors.
        G1 Z5 F300
        G1 X5 Y5 F5000
        G1 Z0.30 F300
        G1 X80 E5 F600
        G1 Z5 F300
        G92 E0
        M107
    """.trimIndent()

    val end = """
        ; Finish moves before shutting down; leave Z enabled to avoid gantry drift.
        M400
        M104 S0
        M140 S0
        M107
        M84 X Y E
    """.trimIndent()

    fun motionSettings(settings: PrintSettings): Map<String, String> {
        val speed = settings.printSpeedMmPerSecond
        return mapOf(
            "outer_wall_speed" to (speed * 0.65).toInt().coerceAtLeast(1).toString(),
            "inner_wall_speed" to speed.toString(),
            "sparse_infill_speed" to speed.toString(),
            "internal_solid_infill_speed" to minOf(speed, 55).toString(),
            "top_surface_speed" to minOf(speed, 35).toString(),
            "gap_infill_speed" to minOf(speed, 30).toString(),
            "bridge_speed" to minOf(speed, 25).toString(),
            "support_speed" to minOf(speed, 55).toString(),
            "support_interface_speed" to minOf(speed, 30).toString(),
            "travel_speed" to "120",
            "default_acceleration" to PRINT_ACCELERATION.toString(),
            "outer_wall_acceleration" to "500",
            "inner_wall_acceleration" to PRINT_ACCELERATION.toString(),
            "travel_acceleration" to TRAVEL_ACCELERATION.toString(),
            "initial_layer_acceleration" to "300",
            "machine_max_speed_x" to MAX_XY_SPEED.toString(),
            "machine_max_speed_y" to MAX_XY_SPEED.toString(),
            "machine_max_speed_z" to MAX_Z_SPEED.toString(),
            "machine_max_speed_e" to MAX_E_SPEED.toString(),
            "machine_max_acceleration_x" to "1000",
            "machine_max_acceleration_y" to "1000",
            "machine_max_acceleration_z" to "100",
            "machine_max_acceleration_e" to "3000",
            "machine_max_acceleration_extruding" to PRINT_ACCELERATION.toString(),
            "machine_max_acceleration_retracting" to RETRACT_ACCELERATION.toString(),
            "machine_max_acceleration_travel" to TRAVEL_ACCELERATION.toString(),
            "machine_max_jerk_x" to "8",
            "machine_max_jerk_y" to "8",
            "machine_max_jerk_z" to "0.4",
            "machine_max_jerk_e" to "5",
            "filament_max_volumetric_speed" to if (settings.material.equals("PLA", true)) MAX_VOLUMETRIC_PLA.toInt().toString() else "7",
            "sparse_infill_pattern" to "gyroid"
        )
    }
}
