package com.lydiaperspective.lydslice.printer

import org.json.JSONObject

/**
 * Best-effort interpretation of modal G-code state at an acknowledged command.
 * Coordinates are logical coordinates reported by the file, not a live position probe.
 */
data class GCodeStateSnapshot(
    val x: Double? = null,
    val y: Double? = null,
    val z: Double? = null,
    val e: Double? = null,
    val feedRate: Double? = null,
    val absoluteAxes: Boolean = true,
    val absoluteExtrusion: Boolean = true,
    val unitsInMillimeters: Boolean = true,
    val hotendTarget: Double? = null,
    val bedTarget: Double? = null,
    val fanSpeed: Int? = null,
    val activeTool: Int = 0,
    val speedFactor: Double? = null,
    val flowFactor: Double? = null,
    val layer: Int = 0,
    val acknowledgedCommand: Int = 0,
    val capturedAtEpochMs: Long = System.currentTimeMillis()
) {
    fun toJson(): String = JSONObject().apply {
        putNullable("x", x); putNullable("y", y); putNullable("z", z); putNullable("e", e)
        putNullable("feedRate", feedRate)
        put("absoluteAxes", absoluteAxes); put("absoluteExtrusion", absoluteExtrusion)
        put("unitsInMillimeters", unitsInMillimeters)
        putNullable("hotendTarget", hotendTarget); putNullable("bedTarget", bedTarget)
        putNullable("fanSpeed", fanSpeed); put("activeTool", activeTool)
        putNullable("speedFactor", speedFactor); putNullable("flowFactor", flowFactor)
        put("layer", layer); put("acknowledgedCommand", acknowledgedCommand)
        put("capturedAtEpochMs", capturedAtEpochMs)
    }.toString()

    companion object {
        private fun JSONObject.putNullable(key: String, value: Number?) {
            if (value == null) put(key, JSONObject.NULL) else put(key, value)
        }

        fun fromJson(json: String?): GCodeStateSnapshot? = runCatching {
            if (json.isNullOrBlank()) return null
            val o = JSONObject(json)
            fun number(key: String): Double? = if (o.isNull(key)) null else o.optDouble(key).takeIf { it.isFinite() }
            GCodeStateSnapshot(
                x = number("x"), y = number("y"), z = number("z"), e = number("e"),
                feedRate = number("feedRate"),
                absoluteAxes = o.optBoolean("absoluteAxes", true),
                absoluteExtrusion = o.optBoolean("absoluteExtrusion", true),
                unitsInMillimeters = o.optBoolean("unitsInMillimeters", true),
                hotendTarget = number("hotendTarget"), bedTarget = number("bedTarget"),
                fanSpeed = if (o.isNull("fanSpeed")) null else o.optInt("fanSpeed"),
                activeTool = o.optInt("activeTool", 0),
                speedFactor = number("speedFactor"), flowFactor = number("flowFactor"),
                layer = o.optInt("layer"), acknowledgedCommand = o.optInt("acknowledgedCommand"),
                capturedAtEpochMs = o.optLong("capturedAtEpochMs", System.currentTimeMillis())
            )
        }.getOrNull()
    }
}

/** Stateful parser used only for recovery metadata; it never sends motion to the printer. */
class GCodeStateTracker {
    private var state = GCodeStateSnapshot()

    fun accept(raw: String, commandNumber: Int = state.acknowledgedCommand + 1): GCodeStateSnapshot {
        val isLayerMarker = Regex("^\\s*;\\s*(?:LAYER_CHANGE|LAYER\\s*:)").containsMatchIn(raw)
        val command = raw.substringBefore(';').trim()
        if (command.isEmpty() || command.startsWith('(') || command == "%") {
            if (isLayerMarker) state = state.copy(layer = state.layer + 1, acknowledgedCommand = commandNumber,
                capturedAtEpochMs = System.currentTimeMillis())
            return state
        }
        val upper = command.uppercase()
        val code = upper.substringBefore(' ')
        val args = Regex("([A-Z])\\s*([-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))")
            .findAll(upper).associate { it.groupValues[1] to it.groupValues[2].toDouble() }

        var next = state.copy(acknowledgedCommand = commandNumber)
        when (code) {
            "G90" -> next = next.copy(absoluteAxes = true)
            "G91" -> next = next.copy(absoluteAxes = false)
            "M82" -> next = next.copy(absoluteExtrusion = true)
            "M83" -> next = next.copy(absoluteExtrusion = false)
            "G20" -> next = next.copy(unitsInMillimeters = false)
            "G21" -> next = next.copy(unitsInMillimeters = true)
        }
        val scale = if (next.unitsInMillimeters) 1.0 else 25.4
        if (code == "G92") {
            next = next.copy(
                x = args["X"]?.times(scale) ?: next.x,
                y = args["Y"]?.times(scale) ?: next.y,
                z = args["Z"]?.times(scale) ?: next.z,
                e = args["E"]?.times(scale) ?: next.e
            )
        } else if (code == "G0" || code == "G00" || code == "G1" || code == "G01") {
            fun axis(letter: String, old: Double?, absolute: Boolean): Double? {
                val value = args[letter]?.times(scale) ?: return old
                return if (absolute) value else (old ?: 0.0) + value
            }
            next = next.copy(
                x = axis("X", next.x, next.absoluteAxes),
                y = axis("Y", next.y, next.absoluteAxes),
                z = axis("Z", next.z, next.absoluteAxes),
                e = axis("E", next.e, next.absoluteExtrusion),
                feedRate = args["F"]?.let { it * scale } ?: next.feedRate
            )
        }
        when (code) {
            "M104", "M109" -> if (args.containsKey("S")) next = next.copy(hotendTarget = args["S"])
            "M140", "M190" -> if (args.containsKey("S")) next = next.copy(bedTarget = args["S"])
            "M106" -> next = next.copy(fanSpeed = args["S"]?.toInt()?.coerceIn(0, 255) ?: 255)
            "M107" -> next = next.copy(fanSpeed = 0)
            "M220" -> next = next.copy(speedFactor = args["S"])
            "M221" -> next = next.copy(flowFactor = args["S"])
            "T0", "T1", "T2", "T3", "T4", "T5" -> next = next.copy(activeTool = code.drop(1).toInt())
        }
        state = next.copy(capturedAtEpochMs = System.currentTimeMillis())
        return state
    }

    fun snapshot(): GCodeStateSnapshot = state
}
