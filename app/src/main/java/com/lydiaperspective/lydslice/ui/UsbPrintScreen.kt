package com.lydiaperspective.lydslice.ui

import android.hardware.usb.UsbDevice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.lydiaperspective.lydslice.printer.UsbPrinterConnection
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@Composable
fun UsbPrintScreen(
    modifier: Modifier = Modifier,
    currentGcodePath: String?,
    currentPrinterName: String
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val connection = remember(context) { UsbPrinterConnection(context) }
    val scope = rememberCoroutineScope()
    val log by connection.log.collectAsState()
    val temperature by connection.lastTemperature.collectAsState()
    var devices by remember { mutableStateOf(emptyList<UsbDevice>()) }
    var connected by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Connect the printer using a USB OTG adapter.") }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var baudRate by remember { mutableStateOf("115200") }
    var gcodeFile by remember { mutableStateOf<File?>(null) }
    var gcodeName by remember { mutableStateOf<String?>(null) }
    var printJob by remember { mutableStateOf<Job?>(null) }
    var printProgress by remember { mutableStateOf(0f) }
    var printMessage by remember { mutableStateOf("No print transfer running") }
    var printPaused by remember { mutableStateOf(false) }
    var showStartConfirmation by remember { mutableStateOf(false) }
    var showStopConfirmation by remember { mutableStateOf(false) }
    val pauseState = remember { MutableStateFlow(false) }

    val gcodePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val name = context.contentResolver.query(
                    uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: "print.gcode"
                val file = File(context.cacheDir, "usb-print-" + System.currentTimeMillis() + ".gcode")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                } ?: kotlin.error("Android could not read the selected G-code file.")
                require(file.length() > 0L) { "The selected G-code file is empty." }
                gcodeFile = file
                gcodeName = name
                status = "Loaded " + name
                connectionError = null
            }.onFailure { connectionError = it.message ?: "Could not open G-code file." }
        }
    }

    SideEffect { hostView.keepScreenOn = printJob?.isActive == true }
    DisposableEffect(connection) {
        onDispose {
            hostView.keepScreenOn = false
            connection.close()
        }
    }
    LaunchedEffect(Unit) {
        devices = connection.availableDevices()
    }

    if (showStartConfirmation) {
        AlertDialog(
            onDismissRequest = { showStartConfirmation = false },
            title = { Text("Start USB print?") },
            text = {
                Text(
                    "Send " + (gcodeName ?: gcodeFile?.name ?: "the selected file") +
                        " to " + currentPrinterName + "? Inspect the G-code and verify the printer, build plate, " +
                        "temperatures and first-layer setup before starting. The app sends the selected file as-is, including any homing, probing and temperature commands already present in its start G-code."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showStartConfirmation = false
                    val file = gcodeFile ?: return@Button
                    if (!connected || printJob?.isActive == true) return@Button
                    printProgress = 0f
                    printPaused = false
                    pauseState.value = false
                    printMessage = "Sending G-code…"
                    connectionError = null
                    printJob = scope.launch {
                        try {
                            connection.streamGcode(file, pauseState) { done, total ->
                                printProgress = done.toFloat() / total.coerceAtLeast(1)
                                printMessage = "Sent " + done + " of " + total + " commands"
                            }
                            printProgress = 1f
                            printMessage = "G-code transfer complete"
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            printMessage = "Transfer cancelled"
                            throw cancelled
                        } catch (failure: Exception) {
                            connectionError = failure.message ?: "G-code transfer failed."
                            printMessage = "Transfer stopped"
                        }
                    }
                }) { Text("Start transfer") }
            },
            dismissButton = {
                TextButton(onClick = { showStartConfirmation = false }) { Text("Not yet") }
            }
        )
    }

    if (showStopConfirmation) {
        AlertDialog(
            onDismissRequest = { showStopConfirmation = false },
            title = { Text("Stop sending G-code?") },
            text = {
                Text(
                    "This stops sending remaining commands and requests the heaters and fan to turn off. " +
                        "Commands already buffered by the printer may still finish. This is not an emergency stop."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showStopConfirmation = false
                    printJob?.cancel()
                    printJob = null
                    printPaused = false
                    pauseState.value = false
                    scope.launch { connection.requestSafeHeaterShutdown() }
                }) { Text("Stop transfer") }
            },
            dismissButton = {
                TextButton(onClick = { showStopConfirmation = false }) { Text("Continue") }
            }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("USB printing", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Direct USB serial connection. Use a compatible USB OTG adapter. Only one host application should control the printer at a time.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (connected) "Connected: " + (connection.connectedDeviceName ?: "USB printer")
                        else "Printer disconnected",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(status, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            devices = connection.availableDevices()
                            status = if (devices.isEmpty()) "No supported USB serial devices found."
                                else "Found " + devices.size + " USB serial device(s)."
                        }) { Text("Refresh devices") }
                        if (connected) {
                            Button(enabled = printJob?.isActive != true, onClick = {
                                scope.launch {
                                    connection.disconnect()
                                    connected = false
                                    status = "Disconnected"
                                }
                            }) { Text("Disconnect") }
                        }
                    }
                }
            }
        }
        items(devices, key = { it.deviceId }) { device ->
            Card {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(device.productName ?: "USB serial device", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "VID " + device.vendorId.toString(16).uppercase() + " · PID " +
                            device.productId.toString(16).uppercase() + " · " + device.deviceName,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (!connected) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = baudRate,
                                onValueChange = { value ->
                                    if (value.all(Char::isDigit) && value.length <= 6) baudRate = value
                                },
                                label = { Text("Baud rate") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            Button(onClick = {
                                scope.launch {
                                    try {
                                        val rate = baudRate.toInt()
                                        require(rate in 9_600..1_000_000) { "Enter a valid baud rate." }
                                        if (!connection.hasPermission(device)) {
                                            connection.requestPermission(device)
                                            status = "Approve Android's USB permission prompt, then tap Connect again."
                                        } else {
                                            connection.connect(device, rate)
                                            connected = true
                                            status = "Connected. Check firmware communication before printing."
                                            connectionError = null
                                        }
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Could not connect to USB printer."
                                    }
                                }
                            }) { Text("Connect") }
                        }
                    }
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Communication check", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Firmware identification and temperature queries only; these do not command axis movement.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = connected && printJob?.isActive != true, onClick = {
                            scope.launch {
                                runCatching { connection.queryFirmware() }
                                    .onSuccess { status = it.joinToString(" · ").take(400) }
                                    .onFailure { connectionError = it.message ?: "Firmware query failed." }
                            }
                        }) { Text("Identify (M115)") }
                        OutlinedButton(enabled = connected && printJob?.isActive != true, onClick = {
                            scope.launch {
                                runCatching { connection.queryTemperature() }
                                    .onSuccess { status = it.joinToString(" · ").take(400) }
                                    .onFailure { connectionError = it.message ?: "Temperature query failed." }
                            }
                        }) { Text("Temperatures (M105)") }
                    }
                    temperature?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("G-code file", style = MaterialTheme.typography.titleMedium)
                    if (currentGcodePath != null && File(currentGcodePath).isFile) {
                        OutlinedButton(enabled = printJob?.isActive != true, onClick = {
                            gcodeFile = File(currentGcodePath)
                            gcodeName = File(currentGcodePath).name
                            status = "Using the currently sliced G-code."
                            connectionError = null
                        }) { Text("Use current slice: " + File(currentGcodePath).name) }
                    }
                    OutlinedButton(enabled = printJob?.isActive != true, onClick = {
                        gcodePicker.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                    }) { Text("Choose G-code file") }
                    Text(gcodeName ?: "No G-code file selected", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Print transfer", style = MaterialTheme.typography.titleMedium)
                    Text(printMessage, style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { printProgress }, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = connected && gcodeFile != null && printJob?.isActive != true,
                            onClick = { showStartConfirmation = true }
                        ) { Text("Start print") }
                        OutlinedButton(
                            enabled = printJob?.isActive == true && !printPaused,
                            onClick = {
                                printPaused = true
                                pauseState.value = true
                                printMessage = "Pausing after the current command…"
                            }
                        ) { Text("Pause") }
                        OutlinedButton(
                            enabled = printJob?.isActive == true && printPaused,
                            onClick = {
                                printPaused = false
                                pauseState.value = false
                                printMessage = "Resuming G-code transfer…"
                            }
                        ) { Text("Resume") }
                        OutlinedButton(
                            enabled = printJob?.isActive == true,
                            onClick = { showStopConfirmation = true }
                        ) { Text("Stop") }
                    }
                }
            }
        }
        connectionError?.let { message ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(message, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("USB log", style = MaterialTheme.typography.titleMedium)
                    log.takeLast(18).forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
