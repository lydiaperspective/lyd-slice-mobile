package com.lydiaperspective.lydslice.printer

import android.content.Context
import com.lydiaperspective.lydslice.data.MarlinRoboProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlin.math.abs

data class BedCalibrationState(
    val profileId: String? = null,
    val status: String = "Connect the printer in Print, then start a supervised scan.",
    val mesh: BedMesh? = null,
    val bedTarget: Int = 60,
    val error: Boolean = false,
    val cancelRequested: Boolean = false
)

/** Process-scoped so a tab switch cannot cancel G29 or abandon a heated bed.
 * This is not an unattended/background operation: keep the app and printer
 * in view. Power off the hardware immediately if motion is abnormal. */
object BedCalibration {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(context: Context, profileId: String, target: Int): Boolean {
        require(target in 0..MarlinRoboProfile.MAX_BED_C)
        if (!UsbPrinterRuntime.tryBeginCalibration()) return false
        val state = UsbPrinterRuntime.calibration
        state.value = BedCalibrationState(profileId, "Checking firmware…", bedTarget = target)
        val connection = UsbPrinterRuntime.connection(context)
        scope.launch {
            var transportHealthy = true
            var heaterRequested = false
            var result: BedMesh? = null
            var failure: String? = null
            var cancelled = false
            fun status(text: String) {
                // Preserve a stop request while changing stages.
                state.update { it.copy(status = text) }
            }
            fun checkStop() {
                if (state.value.cancelRequested) throw ScanStopped()
            }
            try {
                connection.withCalibrationCommands { command ->
                    suspend fun send(gcode: String): List<String> {
                        return try {
                            command(gcode)
                        } catch (e: Exception) {
                            transportHealthy = false
                            throw e
                        }
                    }
                    try {
                        val identity = send("M115").joinToString("\n")
                        require(identity.contains("FIRMWARE_NAME:Marlin 2.1.3") &&
                            identity.contains("MACHINE_TYPE:LYD Robo3D R1+") &&
                            identity.contains("Cap:AUTOLEVEL:1") &&
                            identity.contains("Cap:Z_PROBE:1")) {
                            "Connected firmware is not the verified LYD Marlin 2.1.3 R1+ target. No movement or heating was requested."
                        }
                        checkStop()
                        send("M400")
                        val temperature = send("M105").joinToString("\n")
                        val hotend = readTemperature(temperature, "T(?:0)?")
                        val bed = readTemperature(temperature, "B")
                        require(hotend.second == 0.0 && bed.second == 0.0 && hotend.first < 50.0) {
                            "Printer must be idle with heaters off and nozzle below 50°C before starting."
                        }
                        checkStop()
                        // Use nonblocking heating and bounded polls, rather than a
                        // long blocking M190, so Stop can work while heating.
                        heaterRequested = true
                        send("M140 S$target")
                        if (target > 0) {
                            var stableSince: Long? = null
                            val deadline = android.os.SystemClock.elapsedRealtime() + 15 * 60_000L
                            while (true) {
                                checkStop()
                                val reading = readTemperature(send("M105").joinToString("\n"), "B")
                                require(abs(reading.second - target) <= 0.5) { "Bed did not retain the selected target." }
                                val now = android.os.SystemClock.elapsedRealtime()
                                status("Heating/stabilizing bed: %.1f / %d°C".format(java.util.Locale.US, reading.first, target))
                                stableSince = if (abs(reading.first - target) <= 1.0) stableSince ?: now else null
                                if (stableSince != null && now - stableSince >= 180_000L) break
                                check(now < deadline) { "Bed did not stabilize within 15 minutes." }
                                delay(2_000L)
                            }
                        }
                        checkStop()
                        // Homing invalidates any previous resume coordinates.
                        context.applicationContext.getSharedPreferences("usb_print_recovery", 0)
                            .edit().putBoolean("available", false).remove("state")
                            .remove("fingerprint").remove("acknowledged").remove("total").apply()
                        UsbPrinterRuntime.resumeAvailable.value = false
                        UsbPrinterRuntime.recoveryState.value = null
                        UsbPrinterRuntime.resumeGcodeFingerprint.value = null
                        UsbPrinterRuntime.acknowledgedCommands.value = 0
                        UsbPrinterRuntime.totalCommands.value = 0
                        status("Homing all axes · watch the printer")
                        send("G21")
                        send("G90")
                        send("G28")
                        checkStop()
                        val endstops = send("M119").joinToString("\n")
                        require(Regex("(?im)^\\s*z_min:\\s*open\\s*$").containsMatchIn(endstops)) {
                            "Z endstop is not open after safe homing. Check both probe switches and brackets."
                        }
                        checkStop()
                        status("Probing nine points · G29 may take several minutes")
                        val response = send("G29")
                        checkStop()
                        result = BedMesh.parse(response)
                        send("M400")
                        checkStop()
                    } catch (_: ScanStopped) {
                        cancelled = true
                    } finally {
                        if (heaterRequested && transportHealthy) {
                            status("Switching off bed heater…")
                            send("M140 S0")
                            send("M104 S0")
                        }
                    }
                }
            } catch (e: Exception) {
                failure = e.message ?: "Calibration did not complete."
                if (!transportHealthy) {
                    connection.invalidateCalibrationConnection()
                    failure += " USB acknowledgement was lost or firmware rejected a command. Switch off printer power now, verify heaters/motion stopped, then reconnect. Do not retry blindly."
                }
            } finally {
                val complete = failure == null && !cancelled
                state.value = state.value.copy(
                    status = failure ?: if (cancelled) "Scan stopped at a command boundary. Check the printer before continuing."
                        else "Fresh mesh captured. Heater-off commands acknowledged. Let the printer cool before adjustment.",
                    mesh = if (complete) result else null,
                    error = failure != null,
                    cancelRequested = false
                )
                UsbPrinterRuntime.isCalibrating.value = false
            }
        }
        return true
    }

    fun requestStop() {
        if (UsbPrinterRuntime.isCalibrating.value) {
            val state = UsbPrinterRuntime.calibration
            state.update { it.copy(cancelRequested = true) }
        }
    }

    private fun readTemperature(response: String, channel: String): Pair<Double, Double> {
        val match = Regex("(?:^|\\s)$channel:\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*/\\s*([+-]?\\d+(?:\\.\\d+)?)")
            .find(response) ?: error("Could not read $channel temperature from M105.")
        return match.groupValues[1].toDouble() to match.groupValues[2].toDouble()
    }

    private class ScanStopped : Exception()
}
