package com.lydiaperspective.lydslice.ui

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
internal fun PrinterCalibrationPanel(profileId: String, profileName: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connection = remember(context) { UsbPrinterRuntime.connection(context) }
    val connected by UsbPrinterRuntime.isConnected.collectAsState()
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Connect the printer in the Print tab, then run the read-only checks.") }
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember(profileId) {
        mutableStateOf(
            context.getSharedPreferences("printer_calibration", 0)
                .getString(profileId, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        )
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
                                    put("M115", firmware.joinToString("\\n"))
                                    put("M119", endstops.joinToString("\\n"))
                                    put("M503", settings.joinToString("\\n"))
                                    put("M114", position.joinToString("\\n"))
                                    put("M105", temperature.joinToString("\\n"))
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
                enabled = connected && !running,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (running) CircularProgressIndicator() else Text("Run read-only diagnostics")
            }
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
                Text(
                    "These are firmware-reported readings, not verified physical travel limits or a calibrated nozzle-to-bed offset.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Text(
                "This stage never moves the printer. Homing, probing, travel-limit measurement and Z-offset calibration will only be added after the firmware-specific motion procedure is verified.",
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
