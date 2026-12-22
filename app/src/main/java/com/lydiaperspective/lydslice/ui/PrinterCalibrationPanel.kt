package com.lydiaperspective.lydslice.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lydiaperspective.lydslice.data.PrinterProfile
import com.lydiaperspective.lydslice.printer.UsbPrinterRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Read-only first stage of the guided hardware setup.
 *
 * It deliberately does not issue homing, probing, movement, EEPROM-write,
 * or motor-control commands. Motion calibration is gated on verified
 * firmware-specific procedures in a later stage.
 */
@Composable
internal fun PrinterCalibrationPanel(profile: PrinterProfile) {
    val profileId = profile.id
    val profileName = profile.name
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connection = remember(context) { UsbPrinterRuntime.connection(context) }
    val connected by UsbPrinterRuntime.isConnected.collectAsState()
    val printing by UsbPrinterRuntime.isPrinting.collectAsState()
    val scanning by UsbPrinterRuntime.isCalibrating.collectAsState()
    var running by remember { mutableStateOf(false) }
    var pendingExportText by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Connect the printer in the Print tab, then run the read-only checks.") }
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember(profileId) {
        mutableStateOf(
            context.getSharedPreferences("printer_calibration", 0)
                .getString(profileId, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        )
    }
    val bedPointNames = listOf("Front left", "Front right", "Center", "Rear left", "Rear right")
    val bedMeasurements = remember(profileId) {
        val saved = context.getSharedPreferences("printer_bed_level", 0)
            .getString(profileId, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        mutableStateListOf(*bedPointNames.map { saved?.optString(it, "").orEmpty() }.toTypedArray())
    }
    val numericBedValues = bedMeasurements.map { it.toDoubleOrNull() }
    val completeBedMeasurements = numericBedValues.all { it != null }
    val bedSpread = if (completeBedMeasurements) {
        (numericBedValues.filterNotNull().maxOrNull()!! - numericBedValues.filterNotNull().minOrNull()!!)
    } else null
    val centerGap = numericBedValues.getOrNull(2)


    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val textToExport = pendingExportText
        pendingExportText = null
        if (uri != null && textToExport != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                            it.write(textToExport)
                        } ?: error("Android could not open the selected destination.")
                    }
                    status = "Diagnostic report exported successfully."
                    error = null
                } catch (failure: Exception) {
                    error = failure.message ?: "Could not save the diagnostic report."
                    status = "Diagnostic export failed."
                }
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Guided printer setup", style = MaterialTheme.typography.titleLarge)
            Text(
                "Stage 1 · Read-only firmware diagnostics for $profileName",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                if (connected) "USB printer connected" else "USB printer not connected · Open the Print tab to connect",
                color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            Button(
                onClick = {
                    scope.launch {
                        running = true
                        error = null
                        status = "Reading firmware and printer configuration…"
                        try {
                            val values = withContext(Dispatchers.IO) {
                                val firmware = connection.sendCommand("M115")
                                val endstops = connection.sendCommand("M119")
                                val settings = connection.sendCommand("M503", 30_000L)
                                val position = connection.sendCommand("M114")
                                val temperature = connection.sendCommand("M105", 10_000L)
                                JSONObject().apply {
                                    put("profileId", profileId)
                                    put("profileName", profileName)
                                    put("capturedAt", System.currentTimeMillis())
                                    put("M115", firmware.joinToString("\n"))
                                    put("M119", endstops.joinToString("\n"))
                                    put("M503", settings.joinToString("\n"))
                                    put("M114", position.joinToString("\n"))
                                    put("M105", temperature.joinToString("\n"))
                                }
                            }
                            context.getSharedPreferences("printer_calibration", 0)
                                .edit().putString(profileId, values.toString()).apply()
                            report = values
                            status = "Diagnostics completed and saved to this printer profile."
                        } catch (failure: Exception) {
                            error = failure.message ?: "The printer diagnostics could not be completed."
                            status = "Diagnostics incomplete. Check the USB connection and try again."
                        } finally {
                            running = false
                        }
                    }
                },
                enabled = connected && !running && !printing && !scanning,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (running) CircularProgressIndicator() else Text("Run read-only diagnostics")
            }
            OutlinedButton(
                onClick = {
                    val saved = report ?: return@OutlinedButton
                    val capturedAt = java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss z",
                        java.util.Locale.getDefault()
                    ).format(java.util.Date(saved.optLong("capturedAt")))
                    pendingExportText = buildString {
                        appendLine("Lyd Slice - Read-only printer diagnostics")
                        appendLine("Printer profile: ${saved.optString("profileName", profileName)}")
                        appendLine("Profile ID: ${saved.optString("profileId", profileId)}")
                        appendLine("Captured: $capturedAt")
                        appendLine()
                        listOf("M115" to "Firmware identification", "M119" to "Endstop status",
                            "M503" to "Stored printer configuration", "M114" to "Current position",
                            "M105" to "Temperature readings").forEach { (command, label) ->
                            appendLine("=== $label ($command) ===")
                            appendLine(saved.optString(command).replace("\\\n", "\n").ifBlank { "No response recorded" })
                            appendLine()
                        }
                        appendLine("=== Manual bed-level measurements ===")
                        val bedSaved = context.getSharedPreferences("printer_bed_level", 0)
                            .getString(profileId, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
                        bedPointNames.forEach { point ->
                            appendLine("$point: ${bedSaved?.optString(point, "Not measured") ?: "Not measured"} mm")
                        }
                        appendLine("Note: Bed-level measurements are user-entered physical readings, not firmware probe data. A global Z offset cannot correct a tilted bed.")
                        appendLine()
                        appendLine("Note: These are firmware-reported readings, not verified physical travel limits or a calibrated nozzle-to-bed offset.")
                    }
                    val safeName = saved.optString("profileName", "printer")
                        .replace(Regex("[^A-Za-z0-9._-]+"), "-")
                        .trim('-')
                        .ifBlank { "printer" }
                    exportLauncher.launch("printer-diagnostics-$safeName.txt")
                },
                enabled = report != null && !running,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Export diagnostics (.txt)") }
            OutlinedButton(
                onClick = {
                    report = null
                    context.getSharedPreferences("printer_calibration", 0)
                        .edit().remove(profileId).apply()
                    status = "Saved diagnostic report cleared."
                    error = null
                },
                enabled = report != null && !running,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Clear saved diagnostic report") }
            Text(status, style = MaterialTheme.typography.bodySmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            report?.let { saved ->
                val firmware = saved.optString("M115")
                val endstops = saved.optString("M119")
                val settings = saved.optString("M503")
                val position = saved.optString("M114")
                val temperature = saved.optString("M105")
                Text("Saved results", style = MaterialTheme.typography.titleMedium)
                DiagnosticResult("Firmware (M115)", firmware)
                DiagnosticResult("Endstops (M119)", endstops)
                DiagnosticResult("Configuration (M503)", settings)
                DiagnosticResult("Position (M114)", position)
                DiagnosticResult("Temperature (M105)", temperature)
                val endstopStates = Regex("""([a-zA-Z0-9_]+):\s*(TRIGGERED|OPEN)""")
                    .findAll(endstops)
                    .associate { it.groupValues[1].lowercase() to it.groupValues[2].uppercase() }
                val steps = Regex("""M92\s+([^\r\n]+)""").find(settings)?.groupValues?.get(1).orEmpty()
                val maxFeed = Regex("""M203\s+([^\r\n]+)""").find(settings)?.groupValues?.get(1).orEmpty()
                val acceleration = Regex("""M201\s+([^\r\n]+)""").find(settings)?.groupValues?.get(1).orEmpty()
                Text("Printable-area and motion review", style = MaterialTheme.typography.titleMedium)
                DiagnosticResult(
                    "Configured build envelope",
                    "X ${profile.bedWidthMm} mm × Y ${profile.bedDepthMm} mm × Z ${profile.buildHeightMm} mm (${profile.buildPlateShape}). These are profile values; XY usable area and Z clearance still need physical verification."
                )
                DiagnosticResult(
                    "Endstop states reported by firmware",
                    if (endstopStates.isEmpty()) "Could not parse endstop states. Review the raw M119 response above."
                    else endstopStates.entries.joinToString(" · ") { "${it.key}: ${it.value}" }
                )
                DiagnosticResult("Axis steps/mm (M92)", steps.ifBlank { "Not parsed from M503" })
                DiagnosticResult("Maximum feed rates (M203)", maxFeed.ifBlank { "Not parsed from M503" })
                DiagnosticResult("Acceleration limits (M201)", acceleration.ifBlank { "Not parsed from M503" })
                val unknownEndstops = listOf("x_min", "y_min", "z_min").filterNot(endstopStates::containsKey)
                Text(
                    if (unknownEndstops.isEmpty())
                        "All three minimum endstop inputs were reported. Their correct triggered/open behavior and homing direction have not yet been verified."
                    else
                        "Missing parsed endstop inputs: ${unknownEndstops.joinToString()}. Check firmware support and review the raw M119 response.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    "Firmware-reported settings are not proof of physical travel limits. The usable bed area must be confirmed independently, including clips/protectors and nozzle clearance. Do not treat an OPEN/TRIGGERED reading as correct until the corresponding switch is safely tested during the guided endstop stage.",

                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Bed level assessment", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Record the measured nozzle-to-bed gap at five points after the printer is safely positioned at each point. Use the same feeler gauge or measuring method and units at every point; do not force the gauge or nozzle. This manual assessment does not move the printer. Use Automatic bed alignment above for a supervised G29 scan on the LYD firmware.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    bedPointNames.forEachIndexed { index, point ->
                        OutlinedTextField(
                            value = bedMeasurements[index],
                            onValueChange = { value ->
                                if (value.isBlank() || value.matches(Regex("[0-9]{0,3}(?:\\.[0-9]{0,3})?"))) {
                                    bedMeasurements[index] = value
                                }
                            },
                            label = { Text("$point gap (mm)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (bedSpread != null) {
                        DiagnosticResult("Measured point-to-point variation", "%.3f mm".format(java.util.Locale.US, bedSpread))
                        bedPointNames.forEachIndexed { index, point ->
                            val reading = numericBedValues[index]!!
                            val offset = reading - centerGap!!
                            DiagnosticResult(point, "%.3f mm (%.3f mm vs center)".format(java.util.Locale.US, reading, offset))
                        }
                        Text(
                            "Compare the measured spread with the repeatability of your measuring method and the printer's mechanical requirements. If the points differ, correct the bed mechanically and repeat these measurements before Z-offset calibration.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text("Enter all five measurements to calculate point-to-point variation and offsets relative to the center.", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        onClick = {
                            val values = JSONObject().apply {
                                bedPointNames.forEachIndexed { index, point -> put(point, bedMeasurements[index]) }
                                put("savedAt", System.currentTimeMillis())
                            }
                            context.getSharedPreferences("printer_bed_level", 0)
                                .edit().putString(profileId, values.toString()).apply()
                            status = "Bed-level measurements saved to this printer profile."
                            error = null
                        },
                        enabled = bedMeasurements.any { it.isNotBlank() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save bed measurements") }
                    Text(
                        "Important: these measurements assess bed-plane variation only. They do not set Z offset. Adjusting Z offset changes the overall nozzle height; it cannot correct a bed that is tilted or warped. Z-offset calibration remains a separate verified step.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                "Stage 1 is read-only. It collects firmware data and compares it with the selected profile. Physical endstop activation, safe homing, printable-area measurement, gantry clearance, bed-levelling and Z-offset checks remain separate supervised stages; the app will not mark the printer ready based on firmware values alone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DiagnosticResult(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(
            value.ifBlank { "No response recorded" },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
