package com.lydiaperspective.lydslice.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.lydiaperspective.lydslice.printer.UsbPrinterConnection
import com.lydiaperspective.lydslice.printer.UsbPrinterRuntime
import com.lydiaperspective.lydslice.printer.UsbPrintService
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.SystemClock

@Composable
fun UsbPrintScreen(
    modifier: Modifier = Modifier,
    currentGcodePath: String?,
    currentPrinterName: String
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val connection = remember(context) { UsbPrinterRuntime.connection(context) }
    val scope = rememberCoroutineScope()
    val log by connection.log.collectAsState()
    val temperature by connection.lastTemperature.collectAsState()
    var devices by remember { mutableStateOf(emptyList<UsbDevice>()) }
    val connected by UsbPrinterRuntime.isConnected.collectAsState()
    var status by remember { mutableStateOf("Connect the printer using a USB OTG adapter.") }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var baudRate by remember { mutableStateOf("250000") }
    var autoDetectBaud by remember { mutableStateOf(true) }
    var gcodeFile by remember { mutableStateOf<File?>(null) }
    var gcodeName by remember { mutableStateOf<String?>(null) }
    var toolpathLayers by remember { mutableStateOf<List<List<ToolpathSegment>>>(emptyList()) }
    var selectedPreviewLayer by remember { mutableStateOf(0f) }
    var selectedGcodeEstimateSeconds by remember { mutableStateOf<Long?>(null) }
    var selectedGcodeFingerprint by remember { mutableStateOf<String?>(null) }
    val resumeGcodeFingerprint by UsbPrinterRuntime.resumeGcodeFingerprint.collectAsState()
    val recoveryState by UsbPrinterRuntime.recoveryState.collectAsState()
    val loadToolpath: (File) -> Unit = { file ->
        scope.launch {
            toolpathLayers = withContext(Dispatchers.IO) { readToolpathLayers(file) }
            selectedGcodeEstimateSeconds = withContext(Dispatchers.IO) { readGcodeEstimateSeconds(file) }
            selectedGcodeFingerprint = withContext(Dispatchers.IO) { sha256File(file) }
            selectedPreviewLayer = 0f
        }
    }
    val isPrinting by UsbPrinterRuntime.isPrinting.collectAsState()
    val isCalibrating by UsbPrinterRuntime.isCalibrating.collectAsState()
    val printProgress by UsbPrinterRuntime.progress.collectAsState()
    val currentLayer by UsbPrinterRuntime.currentLayer.collectAsState()
    val totalLayers by UsbPrinterRuntime.totalLayers.collectAsState()
    val estimatedPrintSeconds by UsbPrinterRuntime.estimatedPrintTimeSeconds.collectAsState()
    val printStartedAt by UsbPrinterRuntime.printStartedAtElapsedRealtime.collectAsState()
    var elapsedPrintSeconds by remember { mutableStateOf(0L) }
    val printMessage by UsbPrinterRuntime.message.collectAsState()
    val printPaused by UsbPrinterRuntime.isPaused.collectAsState()
    val serviceError by UsbPrinterRuntime.error.collectAsState()
    LaunchedEffect(isPrinting, printStartedAt) {
        val startedAt = printStartedAt
        if (startedAt != null) {
            while (isPrinting) {
                elapsedPrintSeconds = ((SystemClock.elapsedRealtime() - startedAt) / 1000L).coerceAtLeast(0L)
                delay(1_000L)
            }
            elapsedPrintSeconds = ((SystemClock.elapsedRealtime() - startedAt) / 1000L).coerceAtLeast(0L)
        }
    }
    var pendingStartFile by remember { mutableStateOf<File?>(null) }
    var pendingStartResumeCount by remember { mutableStateOf(0) }
    var showStartConfirmation by remember { mutableStateOf(false) }
    var showContinueConfirmation by remember { mutableStateOf(false) }
    var resumeAfterCommands by remember { mutableStateOf("") }
    val acknowledgedCommands by UsbPrinterRuntime.acknowledgedCommands.collectAsState()
    val totalCommands by UsbPrinterRuntime.totalCommands.collectAsState()
    LaunchedEffect(selectedGcodeFingerprint, resumeGcodeFingerprint, acknowledgedCommands) {
        if (selectedGcodeFingerprint != null &&
            selectedGcodeFingerprint == resumeGcodeFingerprint && acknowledgedCommands > 0) {
            resumeAfterCommands = acknowledgedCommands.toString()
        }
    }
    val resumeAvailable by UsbPrinterRuntime.resumeAvailable.collectAsState()
    var showStopConfirmation by remember { mutableStateOf(false) }
    var jogStep by remember { mutableStateOf(1.0) }
    var pendingHome by remember { mutableStateOf<String?>(null) }
    var manualControlBusy by remember { mutableStateOf(false) }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val file = pendingStartFile
        val resumeCount = pendingStartResumeCount
        pendingStartFile = null
        pendingStartResumeCount = 0
        if (granted && file != null) {
            val intent = Intent(context, UsbPrintService::class.java)
                .setAction(UsbPrintService.ACTION_START)
                .putExtra(UsbPrintService.EXTRA_GCODE_PATH, file.absolutePath)
                .putExtra(UsbPrintService.EXTRA_START_AFTER_COMMANDS, resumeCount)
            ContextCompat.startForegroundService(context, intent)
        } else if (!granted) {
            connectionError = "Notification permission is needed so Android can show the active print notification. Enable notifications for Lyd Slice and try again."
        }
    }

    fun startBackgroundPrint(file: File, resumeCount: Int = 0) {
        if (UsbPrinterRuntime.isCalibrating.value) {
            connectionError = "Bed alignment owns the USB printer. Wait for completion."
            return
        }
        val intent = Intent(context, UsbPrintService::class.java)
            .setAction(UsbPrintService.ACTION_START)
            .putExtra(UsbPrintService.EXTRA_GCODE_PATH, file.absolutePath)
            .putExtra(UsbPrintService.EXTRA_START_AFTER_COMMANDS, resumeCount)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartFile = file
            pendingStartResumeCount = resumeCount
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ContextCompat.startForegroundService(context, intent)
        }
    }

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
                loadToolpath(file)
                gcodeName = name
                status = "Loaded " + name
                connectionError = null
            }.onFailure { connectionError = it.message ?: "Could not open G-code file." }
        }
    }

    SideEffect { hostView.keepScreenOn = isPrinting || isCalibrating }
    DisposableEffect(connection) {
        onDispose { hostView.keepScreenOn = UsbPrinterRuntime.isCalibrating.value }
    }
    LaunchedEffect(Unit) {
        devices = connection.availableDevices()
        val saved = context.getSharedPreferences("usb_print_recovery", 0)
        if (!isPrinting) {
            UsbPrinterRuntime.acknowledgedCommands.value = saved.getInt("acknowledged", 0)
            UsbPrinterRuntime.totalCommands.value = saved.getInt("total", 0)
            UsbPrinterRuntime.resumeAvailable.value = saved.getBoolean("available", false)
            UsbPrinterRuntime.resumeGcodeFingerprint.value = saved.getString("fingerprint", null)
            UsbPrinterRuntime.recoveryState.value =
                com.lydiaperspective.lydslice.printer.GCodeStateSnapshot.fromJson(saved.getString("state", null))
        }
    }
    LaunchedEffect(resumeAvailable, acknowledgedCommands) {
        if (resumeAvailable && resumeAfterCommands.isBlank() && acknowledgedCommands > 0) {
            resumeAfterCommands = acknowledgedCommands.toString()
        }
    }

    LaunchedEffect(connected, isPrinting, isCalibrating) {
        if (connected && !isPrinting && !isCalibrating) {
            while (connected && !isPrinting && !isCalibrating) {
                runCatching { connection.queryTemperature() }
                delay(5_000L)
            }
        }
    }

    if (pendingHome != null) {
        val axis = pendingHome!!
        AlertDialog(
            onDismissRequest = { pendingHome = null },
            title = { Text(if (axis == "Z") "Home Z axis?" else "Home X and Y axes?") },
            text = {
                Text(
                    if (axis == "Z") {
                        "The Robo 3D R1 Plus uses a Z endstop arrangement that has behaved unexpectedly before. Make sure the bed and nozzle area are clear, keep your hand near the printer's power switch, and watch the entire homing movement. Do not proceed if the Z switch or carriage position looks abnormal."
                    } else {
                        "Make sure the X/Y travel area is clear and watch the printer while it homes. Stop if an axis moves in the wrong direction or contacts an obstruction."
                    }
                )
            },
            confirmButton = {
                Button(onClick = {
                    val target = pendingHome ?: return@Button
                    pendingHome = null
                    scope.launch {
                        manualControlBusy = true
                        try {
                            connection.sendCommand(if (target == "Z") "G28 Z" else "G28 X Y", 180_000L)
                            status = "Homing " + target + " completed."
                            connectionError = null
                        } catch (failure: Exception) {
                            connectionError = failure.message ?: "Homing command failed."
                        } finally {
                            manualControlBusy = false
                        }
                    }
                }) { Text("Home axis") }
            },
            dismissButton = {
                TextButton(onClick = { pendingHome = null }) { Text("Cancel") }
            }
        )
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
                    if (!connected || isPrinting || isCalibrating) return@Button
                    connectionError = null
                    startBackgroundPrint(file)
                }) { Text("Start transfer") }
            },
            dismissButton = {
                TextButton(onClick = { showStartConfirmation = false }) { Text("Not yet") }
            }
        )
    }

    if (showContinueConfirmation) {
        val resumeCount = resumeAfterCommands.toIntOrNull()
        AlertDialog(
            onDismissRequest = { showContinueConfirmation = false },
            title = { Text("Continue from command?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Continue after the selected number of acknowledged G-code commands. The default is the last command acknowledged by the app: $acknowledgedCommands of $totalCommands.")
                    if ((resumeAvailable || acknowledgedCommands > 0) && gcodeFile != null) {
                        Text(
                            if (selectedGcodeFingerprint == resumeGcodeFingerprint)
                                "Selected G-code matches the interrupted job."
                            else
                                "To continue, select the exact same G-code file used for the interrupted job.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (selectedGcodeFingerprint == resumeGcodeFingerprint)
                                MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                    OutlinedTextField(
                        value = resumeAfterCommands,
                        onValueChange = { value -> if (value.isEmpty() || value.all(Char::isDigit)) resumeAfterCommands = value },
                        label = { Text("Commands to skip") },
                        singleLine = true
                    )
                    Text(
                        "Only continue if the printer stayed powered, did not reset or move, and the part is still firmly attached. Reconnect does not prove the printer retained its coordinates. Confirm the nozzle/bed temperatures manually. Do not home, jog, or run the file's start G-code again. If the printer reset, moved, or lost position, do not use this option.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        "The app restores G90/G91, M82/M83 and the previous absolute E coordinate where it can. It cannot reconstruct every firmware state or know which queued moves physically completed. Choose a slightly earlier safe checkpoint only if you understand the risk of repeating those moves.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = connected && !isPrinting && !isCalibrating && gcodeFile != null && resumeCount != null &&
                        resumeCount in 1 until totalCommands,
                    onClick = {
                        showContinueConfirmation = false
                        val file = gcodeFile ?: return@Button
                        connectionError = null
                        startBackgroundPrint(file, resumeCount!!)
                    }
                ) { Text("Continue transfer") }
            },
            dismissButton = {
                TextButton(onClick = { showContinueConfirmation = false }) { Text("Cancel") }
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
                    context.startService(Intent(context, UsbPrintService::class.java).setAction(UsbPrintService.ACTION_STOP))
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
                            Button(enabled = !isPrinting && !isCalibrating, onClick = {
                                scope.launch {
                                    connection.disconnect()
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
                    if (!connected && !isCalibrating) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Auto-detect baud rate", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (autoDetectBaud) "Try the entered rate first, then test other common rates."
                                    else "Only try the baud rate entered below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = autoDetectBaud, onCheckedChange = { autoDetectBaud = it })
                        }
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
                                            status = if (autoDetectBaud)
                                                "Trying " + rate + " baud first, then detecting if needed…"
                                            else
                                                "Trying only " + rate + " baud…"
                                            val detectedRate = connection.connect(device, rate, autoDetectBaud)
                                            baudRate = detectedRate.toString()
                                            status = if (autoDetectBaud)
                                                "Connected and verified at " + detectedRate + " baud. This rate is saved for this USB device."
                                            else
                                                "Connected and verified at your entered rate of " + detectedRate + " baud."
                                            connectionError = null
                                        }
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Could not connect to USB printer."
                                    }
                                }
                            }) { Text(if (autoDetectBaud) "Auto-connect" else "Connect") }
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
                        OutlinedButton(enabled = connected && !isPrinting && !isCalibrating, onClick = {
                            scope.launch {
                                runCatching { connection.queryFirmware() }
                                    .onSuccess { status = it.joinToString(" · ").take(400) }
                                    .onFailure { connectionError = it.message ?: "Firmware query failed." }
                            }
                        }) { Text("Identify (M115)") }
                        OutlinedButton(enabled = connected && !isPrinting && !isCalibrating, onClick = {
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
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Print monitor", style = MaterialTheme.typography.titleMedium)
                    val layerFraction = if (totalLayers > 0) currentLayer.toFloat() / totalLayers.toFloat() else 0f
                    val layerProgress = layerFraction.coerceIn(0f, 1f)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TemperatureReadout("Nozzle", temperature, "T", Modifier.weight(1f))
                        TemperatureReadout("Bed", temperature, "B", Modifier.weight(1f))
                    }
                    if (temperature == null) {
                        Text("Temperature readings will appear after the first M105 response.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.HorizontalDivider()
                    Text("Layer visualizer", style = MaterialTheme.typography.titleSmall)
                    if (toolpathLayers.isNotEmpty()) {
                        val previewIndex = selectedPreviewLayer.toInt().coerceIn(0, toolpathLayers.lastIndex)
                        Text("Toolpath preview · layer ${previewIndex + 1} of ${toolpathLayers.size}",
                            style = MaterialTheme.typography.bodyMedium)
                        ToolpathLayerCanvas(
                            segments = toolpathLayers[previewIndex],
                            modifier = Modifier.fillMaxWidth().height(210.dp)
                        )
                        if (toolpathLayers.size > 1) {
                            Slider(
                                value = selectedPreviewLayer.coerceIn(0f, toolpathLayers.lastIndex.toFloat()),
                                onValueChange = { selectedPreviewLayer = it },
                                valueRange = 0f..toolpathLayers.lastIndex.toFloat(),
                                steps = (toolpathLayers.size - 2).coerceAtLeast(0)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Extrusion path", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                            Text("Travel move", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    } else {
                        Text("Select a G-code file to load its layer toolpaths.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (totalLayers > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
                            repeat(24) { index ->
                                val segmentEnd = (index + 1).toFloat() / 24f
                                Box(
                                    Modifier.weight(1f).height(24.dp).background(
                                        if (segmentEnd <= layerProgress) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant,
                                        MaterialTheme.shapes.extraSmall
                                    )
                                )
                            }
                        }
                        Text(
                            "G-code sent through layer $currentLayer of $totalLayers",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "This tracks commands sent to the printer, not confirmed nozzle position; the printer may still be executing buffered moves.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            if (isPrinting) "Waiting for layer markers in the G-code…" else "Layer information appears when a print starts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    androidx.compose.material3.HorizontalDivider()
                    Text("Print time", style = MaterialTheme.typography.titleSmall)
                    val totalEstimateSeconds = estimatedPrintSeconds ?: selectedGcodeEstimateSeconds
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Transfer elapsed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(formatPrintDuration(elapsedPrintSeconds), style = MaterialTheme.typography.titleMedium)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Estimated total", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(totalEstimateSeconds?.let(::formatPrintDuration) ?: "Unavailable", style = MaterialTheme.typography.titleMedium)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Est. remaining", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                if (isPrinting) totalEstimateSeconds?.let { formatPrintDuration((it - elapsedPrintSeconds).coerceAtLeast(0L)) } ?: "—" else "—",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    }
                    if (isPrinting && printPaused) {
                        Text("Print transfer paused", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelMedium)
                    }
                    if (totalEstimateSeconds != null) {
                        Text(
                            if (isPrinting) "Remaining time is a slicer-based estimate while G-code is being sent. The printer may still be processing buffered commands."
                            else "G-code transfer time is shown above. The app does not yet detect when the printer physically finishes the queued print.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Manual movement", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Use only while connected and not printing. Verify the travel area is clear and supervise every movement.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = { pendingHome = "XY" }
                        ) { Text("Home X / Y") }
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = { pendingHome = "Z" }
                        ) { Text("Home Z") }
                    }
                    Text("Jog distance", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.1, 1.0, 10.0).forEach { step ->
                            if (jogStep == step) {
                                Button(onClick = { jogStep = step }, enabled = !manualControlBusy) {
                                    Text(if (step == 0.1) "0.1 mm" else "${step.toInt()} mm")
                                }
                            } else {
                                OutlinedButton(onClick = { jogStep = step }, enabled = !manualControlBusy) {
                                    Text(if (step == 0.1) "0.1 mm" else "${step.toInt()} mm")
                                }
                            }
                        }
                    }
                    Text("X / Y movement", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = {
                                scope.launch {
                                    manualControlBusy = true
                                    try {
                                        connection.sendCommand("G91")
                                        try {
                                            connection.sendCommand("G1 Y${jogStep} F1800")
                                        } finally {
                                            connection.sendCommand("G90")
                                        }
                                        status = "Moved Y +${jogStep} mm"
                                        connectionError = null
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Jog movement failed."
                                    } finally { manualControlBusy = false }
                                }
                            }
                        ) { Text("Y +  ↑") }
                        Spacer(Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = {
                                scope.launch {
                                    manualControlBusy = true
                                    try {
                                        connection.sendCommand("G91")
                                        try {
                                            connection.sendCommand("G1 X-${jogStep} F1800")
                                        } finally {
                                            connection.sendCommand("G90")
                                        }
                                        status = "Moved X -${jogStep} mm"
                                        connectionError = null
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Jog movement failed."
                                    } finally { manualControlBusy = false }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("X −  ←") }
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = {
                                scope.launch {
                                    manualControlBusy = true
                                    try {
                                        connection.sendCommand("G91")
                                        try {
                                            connection.sendCommand("G1 X${jogStep} F1800")
                                        } finally {
                                            connection.sendCommand("G90")
                                        }
                                        status = "Moved X +${jogStep} mm"
                                        connectionError = null
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Jog movement failed."
                                    } finally { manualControlBusy = false }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("X +  →") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = {
                                scope.launch {
                                    manualControlBusy = true
                                    try {
                                        connection.sendCommand("G91")
                                        try {
                                            connection.sendCommand("G1 Y-${jogStep} F1800")
                                        } finally {
                                            connection.sendCommand("G90")
                                        }
                                        status = "Moved Y -${jogStep} mm"
                                        connectionError = null
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Jog movement failed."
                                    } finally { manualControlBusy = false }
                                }
                            }
                        ) { Text("Y −  ↓") }
                        Spacer(Modifier.weight(1f))
                    }
                    Text("Z movement", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = {
                                scope.launch {
                                    manualControlBusy = true
                                    try {
                                        connection.sendCommand("G91")
                                        try {
                                            connection.sendCommand("G1 Z${jogStep} F180")
                                        } finally {
                                            connection.sendCommand("G90")
                                        }
                                        status = "Moved Z +${jogStep} mm"
                                        connectionError = null
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Z jog failed."
                                    } finally { manualControlBusy = false }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Z +  ↑") }
                        OutlinedButton(
                            enabled = connected && !isPrinting && !isCalibrating && !manualControlBusy,
                            onClick = {
                                scope.launch {
                                    manualControlBusy = true
                                    try {
                                        connection.sendCommand("G91")
                                        try {
                                            connection.sendCommand("G1 Z-${jogStep} F180")
                                        } finally {
                                            connection.sendCommand("G90")
                                        }
                                        status = "Moved Z -${jogStep} mm"
                                        connectionError = null
                                    } catch (failure: Exception) {
                                        connectionError = failure.message ?: "Z jog failed."
                                    } finally { manualControlBusy = false }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Z −  ↓") }
                    }
                    if (manualControlBusy) {
                        Text("Sending movement command…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("G-code file", style = MaterialTheme.typography.titleMedium)
                    if (currentGcodePath != null && File(currentGcodePath).isFile) {
                        OutlinedButton(enabled = !isPrinting && !isCalibrating, onClick = {
                            gcodeFile = File(currentGcodePath)
                            loadToolpath(File(currentGcodePath))
                            gcodeName = File(currentGcodePath).name
                            status = "Using the currently sliced G-code."
                            connectionError = null
                        }) { Text("Use current slice: " + File(currentGcodePath).name) }
                    }
                    OutlinedButton(enabled = !isPrinting && !isCalibrating, onClick = {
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
                    if (acknowledgedCommands > 0) {
                        Text(
                            "Last acknowledged checkpoint: $acknowledgedCommands of $totalCommands commands",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    recoveryState?.let { state ->
                        Text(
                            "Saved file coordinates, not a live motion-sensor reading. Verify the bed and nozzle have not moved before continuing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            "Last acknowledged G-code position · X ${state.x?.let { "%.2f".format(it) } ?: "?"}  " +
                                "Y ${state.y?.let { "%.2f".format(it) } ?: "?"}  " +
                                "Z ${state.z?.let { "%.2f".format(it) } ?: "?"}  " +
                                "E ${state.e?.let { "%.2f".format(it) } ?: "?"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Modes: ${if (state.absoluteAxes) "absolute XYZ" else "relative XYZ"} · " +
                                "${if (state.absoluteExtrusion) "absolute E" else "relative E"} · " +
                                "Tool T${state.activeTool} · Layer ${state.layer}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Targets: hotend ${state.hotendTarget?.let { "$it°C" } ?: "unknown"} · " +
                                "bed ${state.bedTarget?.let { "$it°C" } ?: "unknown"} · " +
                                "fan ${state.fanSpeed?.toString() ?: "unknown"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LinearProgressIndicator(progress = { printProgress }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = resumeAfterCommands,
                        onValueChange = { value -> if (value.isEmpty() || value.all(Char::isDigit)) resumeAfterCommands = value },
                        label = { Text("Continue after command number") },
                        placeholder = { Text(acknowledgedCommands.toString()) },
                        supportingText = { Text("Use the last acknowledged count as a starting point; adjust only if you know the printer's queued motion state.") },
                        singleLine = true,
                        enabled = !isPrinting && !isCalibrating,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = connected && gcodeFile != null && !isPrinting && !isCalibrating,
                            onClick = { showStartConfirmation = true }
                        ) { Text("Start print") }
                        OutlinedButton(
                            enabled = connected && gcodeFile != null && !isPrinting && !isCalibrating &&
                                (resumeAvailable || acknowledgedCommands > 0) &&
                                selectedGcodeFingerprint != null && selectedGcodeFingerprint == resumeGcodeFingerprint &&
                                resumeAfterCommands.toIntOrNull()?.let { it in 1 until totalCommands } == true,
                            onClick = { showContinueConfirmation = true }
                        ) { Text("Continue from command") }
                        OutlinedButton(
                            enabled = isPrinting && !printPaused,
                            onClick = {
                                context.startService(Intent(context, UsbPrintService::class.java).setAction(UsbPrintService.ACTION_PAUSE))
                            }
                        ) { Text("Pause") }
                        OutlinedButton(
                            enabled = isPrinting && printPaused,
                            onClick = {
                                context.startService(Intent(context, UsbPrintService::class.java).setAction(UsbPrintService.ACTION_RESUME))
                            }
                        ) { Text("Resume") }
                        OutlinedButton(
                            enabled = isPrinting,
                            onClick = { showStopConfirmation = true }
                        ) { Text("Stop") }
                    }
                }
            }
        }
        (connectionError ?: serviceError)?.let { message ->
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


private fun sha256File(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun parseTemperature(line: String?, sensor: String): Pair<String, String?>? {
    if (line.isNullOrBlank()) return null
    val normalized = line.replace(" ", "")
    val match = Regex(
        Regex.escape(sensor) + "(?:0)?:([0-9]+(?:\\.[0-9]+)?)(?:/([0-9]+(?:\\.[0-9]+)?))?"
    ).find(normalized) ?: return null
    return match.groupValues[1] to match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
}

@Composable
private fun TemperatureReadout(
    label: String,
    response: String?,
    sensor: String,
    modifier: Modifier = Modifier
) {
    val values = parseTemperature(response, sensor)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(values?.first?.let { "$it °C" } ?: "— °C", style = MaterialTheme.typography.titleLarge)
        Text("Actual", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Target: ${values?.second ?: "—"} °C", style = MaterialTheme.typography.bodyMedium)
    }
}

private fun formatPrintDuration(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val remainder = seconds % 60
    return if (hours > 0) "%dh %02dm".format(hours, minutes)
    else if (minutes > 0) "%dm %02ds".format(minutes, remainder)
    else "%ds".format(remainder)
}


private data class ToolpathSegment(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val extrusion: Boolean
)

private fun readToolpathLayers(file: File): List<List<ToolpathSegment>> {
    val layers = mutableListOf<List<ToolpathSegment>>()
    var layer = mutableListOf<ToolpathSegment>()
    var sawLayerMarker = false
    var x = 0.0
    var y = 0.0
    var e = 0.0
    var absolutePositioning = true
    var absoluteExtrusion = true
    val layerMarker = Regex("^\\s*;\\s*(?:LAYER_CHANGE|LAYER\\s*:\\s*\\d+)", RegexOption.IGNORE_CASE)
    val axisPattern = Regex("([XYE])([-+]?[0-9]*\\.?[0-9]+)", RegexOption.IGNORE_CASE)

    file.forEachLine { raw ->
        if (layerMarker.containsMatchIn(raw)) {
            if (sawLayerMarker) {
                if (layer.isNotEmpty()) layers.add(layer)
                layer = mutableListOf()
            }
            sawLayerMarker = true
            return@forEachLine
        }
        val command = raw.substringBefore(';').trim()
        when (command.uppercase()) {
            "G90" -> { absolutePositioning = true; return@forEachLine }
            "G91" -> { absolutePositioning = false; return@forEachLine }
            "M82" -> { absoluteExtrusion = true; return@forEachLine }
            "M83" -> { absoluteExtrusion = false; return@forEachLine }
        }
        if (command.startsWith("G92", true)) {
            axisPattern.findAll(command).forEach { match ->
                val value = match.groupValues[2].toDoubleOrNull() ?: return@forEach
                when (match.groupValues[1].uppercase()) {
                    "X" -> x = value
                    "Y" -> y = value
                    "E" -> e = value
                }
            }
            return@forEachLine
        }
        if (!(command.startsWith("G0 ", true) || command.startsWith("G1 ", true) ||
                command.equals("G0", true) || command.equals("G1", true))) return@forEachLine
        var nextX = x
        var nextY = y
        var nextE = e
        axisPattern.findAll(command).forEach { match ->
            val value = match.groupValues[2].toDoubleOrNull() ?: return@forEach
            when (match.groupValues[1].uppercase()) {
                "X" -> nextX = if (absolutePositioning) value else x + value
                "Y" -> nextY = if (absolutePositioning) value else y + value
                "E" -> nextE = if (absoluteExtrusion) value else e + value
            }
        }
        if (nextX != x || nextY != y) {
            val isExtrusion = if (absoluteExtrusion) nextE > e + 0.00001 else nextE > e + 0.00001
            layer.add(ToolpathSegment(x.toFloat(), y.toFloat(), nextX.toFloat(), nextY.toFloat(), isExtrusion))
        }
        x = nextX
        y = nextY
        e = nextE
    }
    if (layer.isNotEmpty()) layers.add(layer)
    return layers
}

@Composable
private fun ToolpathLayerCanvas(segments: List<ToolpathSegment>, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val travel = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val surface = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier.background(surface, MaterialTheme.shapes.medium)) {
        if (segments.isEmpty()) return@Canvas
        val minX = segments.minOf { minOf(it.startX, it.endX) }
        val maxX = segments.maxOf { maxOf(it.startX, it.endX) }
        val minY = segments.minOf { minOf(it.startY, it.endY) }
        val maxY = segments.maxOf { maxOf(it.startY, it.endY) }
        val spanX = (maxX - minX).coerceAtLeast(0.1f)
        val spanY = (maxY - minY).coerceAtLeast(0.1f)
        val scale = minOf((size.width - 24f) / spanX, (size.height - 24f) / spanY)
        val offsetX = (size.width - spanX * scale) / 2f
        val offsetY = (size.height - spanY * scale) / 2f
        segments.forEach { segment ->
            val start = Offset(
                offsetX + (segment.startX - minX) * scale,
                size.height - offsetY - (segment.startY - minY) * scale
            )
            val end = Offset(
                offsetX + (segment.endX - minX) * scale,
                size.height - offsetY - (segment.endY - minY) * scale
            )
            drawLine(
                color = if (segment.extrusion) primary else travel,
                start = start,
                end = end,
                strokeWidth = if (segment.extrusion) 2.2f else 1.0f
            )
        }
    }
}


private fun readGcodeEstimateSeconds(file: File): Long? {
    val header = runCatching {
        file.useLines { lines -> lines.firstOrNull { it.contains("estimated printing time", ignoreCase = true) } }
    }.getOrNull() ?: return null
    val match = Regex("(?:(\\\\d+)h)?\\\\s*(?:(\\\\d+)m)?\\\\s*(?:(\\\\d+)s)?")
        .matchEntire(header.substringAfter('=').trim()) ?: return null
    val hours = match.groupValues[1].toLongOrNull() ?: 0L
    val minutes = match.groupValues[2].toLongOrNull() ?: 0L
    val seconds = match.groupValues[3].toLongOrNull() ?: 0L
    return (hours * 3600 + minutes * 60 + seconds).takeIf { it > 0L }
}
