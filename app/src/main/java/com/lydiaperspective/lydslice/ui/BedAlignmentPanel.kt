package com.lydiaperspective.lydslice.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lydiaperspective.lydslice.data.MarlinRoboProfile
import com.lydiaperspective.lydslice.data.PrinterProfile
import com.lydiaperspective.lydslice.printer.BedCalibration
import com.lydiaperspective.lydslice.printer.BedMesh
import com.lydiaperspective.lydslice.printer.UsbPrinterRuntime
import java.util.Locale
import kotlin.math.abs

private fun mm(value: Double) = "%.3f mm".format(Locale.US, value)
private fun signed(value: Double) = "%+.3f".format(Locale.US, value)
private fun angle(turns: Double) = "%.1f° (%.3f turns)".format(Locale.US, turns * 360, turns)

@Composable
internal fun BedAlignmentPanel(profile: PrinterProfile) {
    if (profile.firmwareMode != MarlinRoboProfile.FIRMWARE_MODE) return
    val context = LocalContext.current
    val connected by UsbPrinterRuntime.isConnected.collectAsState()
    val printing by UsbPrinterRuntime.isPrinting.collectAsState()
    val scanning by UsbPrinterRuntime.isCalibrating.collectAsState()
    val state by UsbPrinterRuntime.calibration.collectAsState()
    val ownScan = state.profileId == profile.id
    var targetText by remember(profile.id) { mutableStateOf("60") }
    var confirmed by remember(profile.id) { mutableStateOf(false) }
    var showConfirmation by remember(profile.id) { mutableStateOf(false) }
    var spanText by remember(profile.id) { mutableStateOf("") }
    var leftGap by remember(profile.id) { mutableStateOf("") }
    var rightGap by remember(profile.id) { mutableStateOf("") }
    var launchError by remember(profile.id) { mutableStateOf<String?>(null) }
    val target = targetText.toIntOrNull()?.takeIf { it in 0..minOf(profile.maxBedTemperatureC, MarlinRoboProfile.MAX_BED_C) }
    val mesh = if (ownScan) state.mesh else null

    if (showConfirmation) {
        AlertDialog(
            onDismissRequest = { showConfirmation = false },
            title = { Text("Heat, home and probe the bed?") },
            text = { Text("This moves the printer and may heat the glass bed. Stay with the printer, keep fingers and tools clear, and be ready to switch off power if motion or probing is abnormal. The firmware may automatically store the new mesh. Homing invalidates interrupted-print recovery. The app does not change probe offset or motor tuning.") },
            confirmButton = {
                Button(onClick = {
                    showConfirmation = false
                    if (target == null || !BedCalibration.start(context, profile.id, target)) {
                        launchError = "Printer is disconnected or busy. Reconnect or wait until the job finishes."
                    } else {
                        launchError = null
                        confirmed = false
                        leftGap = ""
                        rightGap = ""
                    }
                }) { Text("Start supervised scan") }
            },
            dismissButton = { TextButton(onClick = { showConfirmation = false }) { Text("Cancel") } }
        )
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Automatic bed alignment", style = MaterialTheme.typography.titleLarge)
            Text("LYD Marlin 2.1.3 · 3 × 3 probe mesh", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Connect the printer directly by USB in Print. Disconnect OctoPrint. Run a fresh scan with a clean, cold nozzle and both probe switches seated.")
            OutlinedTextField(
                value = targetText,
                onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) targetText = it },
                label = { Text("Bed temperature (°C; 0 = unheated)") },
                enabled = !scanning && !printing,
                singleLine = true,
                isError = target == null,
                modifier = Modifier.fillMaxWidth()
            )
            Text("For PLA, use 60°C. Heated scans wait for a stable bed for 3 minutes, then home and probe.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = confirmed, onCheckedChange = { confirmed = it }, enabled = !scanning && !printing)
                Text("Bed and axes are clear; homing and both Z switches have been tested. I will supervise the entire scan.", Modifier.weight(1f))
            }
            Button(
                onClick = { showConfirmation = true },
                enabled = connected && !printing && !scanning && confirmed && target != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (mesh != null) "Run a new G29 scan" else "Run G29 bed scan") }
            if (scanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                OutlinedButton(
                    onClick = { BedCalibration.requestStop() },
                    enabled = !state.cancelRequested,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (state.cancelRequested) "Stopping after current step…" else "Stop after current command") }
                Text("Stop waits for the current command to acknowledge. For abnormal movement or heating, use the physical power switch immediately.", color = MaterialTheme.colorScheme.error)
            }
            if (ownScan || scanning) {
                Text(state.status, color = if (state.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            } else if (!connected) Text("USB printer not connected.", color = MaterialTheme.colorScheme.error)
            if (printing) Text("Wait until the print has finished.")
            launchError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            mesh?.let { data ->
                Text("Bed height map · measured at ${state.bedTarget}°C target", style = MaterialTheme.typography.titleMedium)
                MeshMap(data)
                Text("Peak-to-valley: ${mm(data.spread)}  ·  Non-planar residual: ${mm(data.nonPlanarSpread)}")
                Text("Right − left: ${signed(data.xTilt)} mm  ·  Rear − front: ${signed(data.yTilt)} mm")
                if (abs(data.xTilt) <= 0.10) {
                    Text("Little left/right tilt across the probed bed. Check the physical gantry before adjusting.")
                } else {
                    val side = if (data.xTilt > 0) "right" else "left"
                    Text("The $side bed edge reads higher relative to the nozzle. If the bed is flat, the gantry may be lower on that side. Check using a caliper before turning a lead screw.")
                    OutlinedTextField(
                        value = spanText,
                        onValueChange = { spanText = it },
                        label = { Text("Measured lead-screw center spacing (mm, optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val span = spanText.toDoubleOrNull()?.takeIf { it.isFinite() && it in 200.0..500.0 }
                    if (span != null && abs(data.xTilt) <= 3.0) {
                        val turns = data.estimatedTurns(span)
                        Text("If the whole left/right slope is from the gantry: raise the $side gantry end by ${mm(turns * MarlinRoboProfile.Z_LEAD_MM)} (rotation ${angle(turns)}). This is an estimate, not a verified correction.", fontWeight = FontWeight.Medium)
                    } else Text("Enter the measured distance between screw centers for an estimate. If X tilt exceeds 3 mm, inspect the gantry and switches instead of applying a large correction.")
                }
                if (abs(data.yTilt) > 0.10) {
                    val side = if (data.yTilt > 0) "rear" else "front"
                    Text("Front/back tilt: the $side reads higher. Inspect bed mounting, Y guide rods and protector. Turning one Z screw cannot correct a front/back tilt.")
                }
                if (data.nonPlanarSpread > 0.15) {
                    Text("The readings depart from a flat plane. Check for debris, bed seating, warp or inconsistent probing before adjusting screws.", color = MaterialTheme.colorScheme.error)
                }
                Text("Mesh heights are relative probe offsets, not absolute nozzle gaps. A global M851 offset does not remove tilt or warp.")
            }

            Text("Verify gantry with a caliper", style = MaterialTheme.typography.titleMedium)
            Text("After cooling, raise the gantry using normal printer controls. Power off and disconnect USB/power. Measure from the bed to the underside of the same horizontal guide rod at both ends, using identical positions and technique.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(leftGap, { leftGap = it }, label = { Text("Left (mm)") },
                    singleLine = true, modifier = Modifier.weight(1f), enabled = !scanning && !printing)
                OutlinedTextField(rightGap, { rightGap = it }, label = { Text("Right (mm)") },
                    singleLine = true, modifier = Modifier.weight(1f), enabled = !scanning && !printing)
            }
            val left = leftGap.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..300.0 }
            val right = rightGap.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..300.0 }
            if (left != null && right != null) {
                val correction = BedMesh.confirmedAdjustment(left, right)
                if (correction.distanceMm <= 0.10) {
                    Text("Gap difference: ${mm(correction.distanceMm)} · within the suggested 0.10 mm starting tolerance.", color = MaterialTheme.colorScheme.primary)
                } else if (correction.distanceMm > 3.0) {
                    Text("Large discrepancy (${mm(correction.distanceMm)}). Recheck measurement positions, switch seating and gantry binding before turning a lead screw.", color = MaterialTheme.colorScheme.error)
                } else {
                    Text("Lower the ${correction.higherSide} gantry end by ${mm(correction.distanceMm)}. Turn that lead screw approximately ${angle(correction.turns)} in the lowering direction, checking in small increments.", fontWeight = FontWeight.Medium)
                }
            }
            Text("Stock TR8×4 lead: 4 mm/full revolution, 9° per 0.10 mm. Turn slowly by hand; don't force the switches or bend the bed. Re-measure, reconnect and run a fresh scan; check the first layer separately.")
        }
    }
}

@Composable
private fun MeshMap(mesh: BedMesh) {
    val scale = maxOf(0.10, mesh.rows.flatten().maxOf { abs(it - mesh.average) })
    Text("REAR / +Y", style = MaterialTheme.typography.labelMedium, modifier = Modifier.fillMaxWidth())
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        mesh.rows.asReversed().forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { value ->
                    val relative = value - mesh.average
                    val hue = if (relative >= 0) Color(0xFFB45309) else Color(0xFF2563EB)
                    val alpha = (abs(relative) / scale).coerceIn(0.0, 1.0).toFloat() * 0.38f + 0.07f
                    Box(
                        Modifier.weight(1f).heightIn(min = 54.dp)
                            .background(hue.copy(alpha = alpha), RoundedCornerShape(8.dp))
                            .padding(5.dp), contentAlignment = Alignment.Center
                    ) { Text(signed(value), fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("LEFT / X−", style = MaterialTheme.typography.labelSmall)
        Text("FRONT / Y−", style = MaterialTheme.typography.labelSmall)
        Text("RIGHT / X+", style = MaterialTheme.typography.labelSmall)
    }
    Text("Values in mm · warm = higher than mesh mean, blue = lower", style = MaterialTheme.typography.bodySmall)
}
