package com.lydiaperspective.lydslice.ui

import android.net.Uri
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.io.FileInputStream
import java.io.File
import kotlinx.coroutines.launch
import com.lydiaperspective.lydslice.engine.SlicingEngineRegistry
import com.lydiaperspective.lydslice.engine.SliceRequest
import com.lydiaperspective.lydslice.engine.OrcaSlicerEngine
import com.lydiaperspective.lydslice.engine.StlPlateComposer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lydiaperspective.lydslice.data.ModelPlacement
import com.lydiaperspective.lydslice.data.PrintProfile
import com.lydiaperspective.lydslice.data.PrintProfileStore
import com.lydiaperspective.lydslice.data.PrintSettings
import com.lydiaperspective.lydslice.data.MarlinRoboProfile
import com.lydiaperspective.lydslice.data.PrinterProfile
import com.lydiaperspective.lydslice.data.PrinterProfileStore
import java.util.UUID
import kotlin.math.roundToInt

private enum class AppTab(val label: String) {
    Workspace("Workspace"), Print("Print"), Settings("Settings"), Printer("Printer")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LydSliceApp() {
    val calibrationRunning by com.lydiaperspective.lydslice.printer.UsbPrinterRuntime.isCalibrating.collectAsState()
    val calibrationView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(calibrationRunning) {
        if (calibrationRunning) calibrationView.keepScreenOn = true
        onDispose {
            if (calibrationRunning) calibrationView.keepScreenOn = false
        }
    }
    var selectedTab by remember { mutableStateOf(AppTab.Workspace) }
    val models = remember { mutableStateListOf<ModelPlacement>() }
    val localModelFiles = remember { mutableStateMapOf<String, File>() }
    var platePreviewFile by remember { mutableStateOf<File?>(null) }
    var arranging by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val orcaEngine = remember(context) { OrcaSlicerEngine(context.applicationContext) }
    SlicingEngineRegistry.engine = orcaEngine
    var settings by remember { mutableStateOf(PrintSettings()) }
    var slicing by remember { mutableStateOf(false) }
    var sliceProgress by remember { mutableStateOf(0f) }
    var sliceMessage by remember { mutableStateOf("Ready to slice") }
    var sliceDetails by remember { mutableStateOf("") }
    var sliceError by remember { mutableStateOf<String?>(null) }
    var sliceWarnings by remember { mutableStateOf<List<String>>(emptyList()) }
    var completedGcodePath by remember { mutableStateOf<String?>(null) }
    var pendingGcodeName by remember { mutableStateOf("print.gcode") }
    val scope = rememberCoroutineScope()
    val gcodeExporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/x-gcode")
    ) { destination ->
        val sourcePath = completedGcodePath
        if (destination != null && sourcePath != null) {
            runCatching {
                context.contentResolver.openOutputStream(destination)?.use { output ->
                    FileInputStream(File(sourcePath)).use { input -> input.copyTo(output) }
                } ?: error("Android could not open the selected export destination.")
            }.onSuccess {
                sliceMessage = "G-code exported successfully."
                sliceError = null
            }.onFailure {
                sliceError = "Export failed: ${it.message ?: "Unable to write the G-code file."}"
            }
        }
    }
    val builtInPrinterProfiles = remember { PrinterProfileStore.builtInProfiles() }
    val customPrinterProfiles = remember {
        mutableStateListOf<PrinterProfile>().apply { addAll(PrinterProfileStore.loadCustom(context)) }
    }
    var activePrinter by remember {
        mutableStateOf((builtInPrinterProfiles + customPrinterProfiles).firstOrNull {
            it.id == PrinterProfileStore.selectedId(context)
        } ?: builtInPrinterProfiles.first())
    }
    val builtInProfiles = remember(activePrinter.firmwareMode) {
        PrintProfileStore.builtInProfiles(activePrinter.firmwareMode == MarlinRoboProfile.FIRMWARE_MODE)
    }
    val customProfiles = remember(activePrinter.id) {
        mutableStateListOf<PrintProfile>().apply {
            addAll(PrintProfileStore.loadCustom(context, activePrinter.id))
        }
    }

    val stlPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        uris.forEach { uri ->
            val id = UUID.randomUUID().toString()
            val displayName = getDisplayFileName(context, uri)
            runCatching {
                val directory = File(context.filesDir, "models").apply { mkdirs() }
                val localFile = File(directory, "$id.stl")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    localFile.outputStream().use { output -> input.copyTo(output) }
                } ?: error("Unable to read the selected STL file.")
                require(localFile.length() >= 84L) { "The selected STL file is empty or incomplete." }
                localModelFiles[id] = localFile
                models.add(ModelPlacement(id = id, displayName = displayName, uri = Uri.fromFile(localFile).toString()))
            }.onFailure { error ->
                sliceError = "Could not import $displayName: ${error.message ?: "Unknown file error"}"
            }
        }
        if (uris.isNotEmpty()) {
            platePreviewFile = null
            sliceError = null
            completedGcodePath = null
            sliceWarnings = emptyList()
            sliceDetails = ""
            sliceMessage = "Arranging build plate…"
            if (models.isNotEmpty()) {
                scope.launch {
                    arranging = true
                    runCatching {
                        val arranged = withContext(Dispatchers.IO) {
                            StlPlateComposer.arrange(context, models.toList(), activePrinter)
                        }
                        models.clear()
                        models.addAll(arranged)
                        platePreviewFile = withContext(Dispatchers.IO) {
                            StlPlateComposer.compose(
                                context, arranged, activePrinter,
                                File(context.cacheDir, "plate-preview.stl")
                            )
                        }
                        sliceMessage = "Build plate ready · ${models.size} model(s)"
                        sliceError = null
                    }.onFailure { error ->
                        sliceError = error.message ?: "Could not arrange the imported models."
                        sliceMessage = "Build plate needs attention"
                    }
                    arranging = false
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = {
                Column {
                    Text("Lyd Slice", fontWeight = FontWeight.Bold)
                    Text("Mobile 3D printing studio", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            })
        },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = {
                            Icon(
                                imageVector = when (tab) {
                                    AppTab.Workspace -> Icons.Default.ViewInAr
                                    AppTab.Print -> Icons.Default.Print
                                    AppTab.Settings, AppTab.Printer -> Icons.Default.Settings
                                },
                                contentDescription = tab.label
                            )
                        },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrintingReadinessBanner()
            Box(Modifier.weight(1f)) {
        when (selectedTab) {
            AppTab.Workspace -> WorkspaceScreen(
                modifier = Modifier, models = models,
                onImport = { stlPicker.launch(arrayOf("model/stl", "application/sla", "application/octet-stream", "*/*")) },
                modelPreviewFile = platePreviewFile?.takeIf { it.isFile } ?: models.firstOrNull()?.let { localModelFiles[it.id] },
                gcodePreviewFile = completedGcodePath?.let(::File),
                onPreviewError = { message -> sliceError = "Toolpath preview unavailable: $message" },
                onModelChange = { changed ->
                    val index = models.indexOfFirst { it.id == changed.id }
                    if (index >= 0) {
                        models[index] = changed
                        platePreviewFile = null
                        completedGcodePath = null
                        sliceMessage = "Model placement changed. Slice again to update G-code."
                        scope.launch {
                            val result = runCatching {
                                withContext(Dispatchers.IO) {
                                    StlPlateComposer.compose(context, models.toList(), activePrinter,
                                        File(context.cacheDir, "plate-preview.stl"))
                                }
                            }
                            result.onSuccess {
                                platePreviewFile = it
                                sliceError = null
                            }.onFailure {
                                sliceError = it.message ?: "Could not update the plate preview."
                            }
                        }
                    }
                },
                onRemove = {
                    models.remove(it)
                    localModelFiles.remove(it.id)?.delete()
                    platePreviewFile = null
                    completedGcodePath = null
                    sliceWarnings = emptyList()
                    sliceError = null
                    sliceMessage = "Model list changed. Arrange the plate before slicing."
                },
                arranging = arranging,
                onAutoArrange = {
                    if (models.isNotEmpty()) scope.launch {
                        arranging = true
                        platePreviewFile = null
                        completedGcodePath = null
                        sliceError = null
                        sliceMessage = "Arranging build plate…"
                        runCatching {
                            val arranged = withContext(Dispatchers.IO) {
                                StlPlateComposer.arrange(context, models.toList(), activePrinter)
                            }
                            models.clear()
                            models.addAll(arranged)
                            platePreviewFile = withContext(Dispatchers.IO) {
                                StlPlateComposer.compose(context, arranged, activePrinter,
                                    File(context.cacheDir, "plate-preview.stl"))
                            }
                            sliceMessage = "Build plate arranged · ${models.size} model(s)"
                        }.onFailure { error ->
                            sliceError = error.message ?: "Automatic arrangement failed."
                            sliceMessage = "Arrangement failed"
                        }
                        arranging = false
                    }
                },
                printer = activePrinter,
                isSlicing = slicing,
                sliceProgress = sliceProgress,
                sliceMessage = sliceMessage,
                sliceDetails = sliceDetails,
                sliceError = sliceError,
                sliceWarnings = sliceWarnings,
                hasGcode = completedGcodePath != null,
                onSlice = {
                    val engine = SlicingEngineRegistry.engine
                    if (engine == null) {
                        sliceError = "No slicing engine is connected yet. STL files cannot be converted to printable G-code in this app build."
                        sliceMessage = "Slicing unavailable"
                        sliceDetails = ""
                        sliceWarnings = emptyList()
                        completedGcodePath = null
                    } else if (models.isEmpty()) {
                        sliceError = "Import at least one STL model before slicing."
                    } else {
                        scope.launch {
                            slicing = true
                            sliceProgress = 0f
                            sliceError = null
                            sliceWarnings = emptyList()
                            sliceDetails = ""
                            completedGcodePath = null
                            sliceMessage = "Preparing models…"
                            try {
                                val result = engine.slice(
                                    SliceRequest(models.toList(), activePrinter, settings)
                                ) { progress ->
                                    sliceProgress = progress.coerceIn(0f, 1f)
                                    sliceMessage = "Slicing model…"
                                }
                                val output = File(result.gcodeFilePath)
                                require(output.isFile && output.length() > 0L) {
                                    "The slicing engine did not produce a non-empty G-code file."
                                }
                                completedGcodePath = output.absolutePath
                                sliceWarnings = result.warnings
                                sliceDetails = buildList {
                                    add("Profile: ${settings.material} · ${"%.2f".format(settings.layerHeightMm)} mm layers · ${settings.printSpeedMmPerSecond} mm/s · ${settings.infillPercent}% infill")
                                    result.estimatedPrintTimeSeconds?.let { seconds ->
                                        val hours = seconds / 3600
                                        val minutes = (seconds % 3600) / 60
                                        add("Estimated print time: " + if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m")
                                    }
                                    result.filamentUsedMm?.let { millimeters ->
                                        add("Estimated filament: ${"%.1f".format(millimeters / 1000f)} m")
                                    }
                                }.joinToString(" · ")
                                sliceProgress = 1f
                                sliceMessage = "Slicing complete"
                                pendingGcodeName = models.firstOrNull()?.displayName
                                    ?.substringBeforeLast('.', models.first().displayName)
                                    ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                                    ?.plus(".gcode") ?: "print.gcode"
                            } catch (error: Exception) {
                                sliceError = error.message ?: "An unexpected slicing error occurred."
                                sliceMessage = "Slicing failed"
                            } finally {
                                slicing = false
                            }
                        }
                    }
                },
                onExport = { gcodeExporter.launch(pendingGcodeName) }
            )
            AppTab.Print -> UsbPrintScreen(
                modifier = Modifier,
                currentGcodePath = completedGcodePath,
                currentPrinterName = activePrinter.name
            )
            AppTab.Settings -> SettingsScreen(
                modifier = Modifier, settings = settings, printer = activePrinter,
                onSettingsChange = {
                    settings = it
                    completedGcodePath = null
                    sliceWarnings = emptyList()
                    sliceDetails = ""
                    sliceMessage = "Print settings changed. Slice again to update G-code."
                },
                profiles = builtInProfiles + customProfiles,
                printerProfiles = builtInPrinterProfiles + customPrinterProfiles,
                onCopyProfile = { source, destinationId ->
                    val destinationProfiles = PrintProfileStore.loadCustom(context, destinationId).toMutableList()
                    destinationProfiles.add(source.copy(
                        id = UUID.randomUUID().toString(),
                        name = source.name + " (Copy)",
                        isBuiltIn = false
                    ))
                    PrintProfileStore.saveCustom(context, destinationId, destinationProfiles)
                    if (destinationId == activePrinter.id) {
                        customProfiles.clear()
                        customProfiles.addAll(destinationProfiles)
                    }
                },
                onApplyProfile = {
                    settings = it.settings
                    completedGcodePath = null
                    sliceDetails = ""
                    sliceMessage = "Print profile changed. Slice again to update G-code."
                },
                onSaveProfile = { name ->
                    val index = customProfiles.indexOfFirst { it.name.equals(name, ignoreCase = true) }
                    val profile = if (index >= 0) customProfiles[index].copy(name = name.trim(), settings = settings)
                        else PrintProfile(name.trim(), settings)
                    if (index >= 0) customProfiles[index] = profile else customProfiles.add(profile)
                    PrintProfileStore.saveCustom(context, activePrinter.id, customProfiles.toList())
                },
                onDeleteProfile = {
                    customProfiles.remove(it)
                    PrintProfileStore.saveCustom(context, activePrinter.id, customProfiles.toList())
                }
            )
            AppTab.Printer -> PrinterScreen(
                modifier = Modifier,
                profile = activePrinter,
                profiles = builtInPrinterProfiles + customPrinterProfiles,
                onSelectProfile = {
                    activePrinter = it
                    customProfiles.clear()
                    customProfiles.addAll(PrintProfileStore.loadCustom(context, it.id))
                    platePreviewFile = null
                    completedGcodePath = null
                    sliceDetails = ""
                    sliceMessage = "Printer changed. Slice again to update G-code."
                    PrinterProfileStore.saveSelectedId(context, it.id)
                },
                onProfileChange = { edited ->
                    val previousPrinterId = activePrinter.id
                    val updated = if (activePrinter.isBuiltIn) edited.copy(
                        id = UUID.randomUUID().toString(),
                        name = if (edited.name != activePrinter.name) edited.name else activePrinter.name + " (Custom)",
                        isBuiltIn = false
                    ) else edited.copy(isBuiltIn = false)
                    if (previousPrinterId != updated.id) {
                        PrintProfileStore.saveCustom(context, updated.id, customProfiles.toList())
                    }
                    activePrinter = updated
                    platePreviewFile = null
                    completedGcodePath = null
                    sliceDetails = ""
                    sliceMessage = "Printer configuration changed. Slice again to update G-code."
                    val index = customPrinterProfiles.indexOfFirst { it.id == updated.id }
                    if (index >= 0) customPrinterProfiles[index] = updated else customPrinterProfiles.add(updated)
                    PrinterProfileStore.saveCustom(context, customPrinterProfiles.toList())
                    PrinterProfileStore.saveSelectedId(context, updated.id)
                },
                onAddCustom = { profileName ->
                    val template = activePrinter
                    val created = template.copy(
                        id = UUID.randomUUID().toString(),
                        name = profileName,
                        isBuiltIn = false
                    )
                    completedGcodePath = null
                    sliceDetails = ""
                    sliceMessage = "Printer changed. Slice again to update G-code."
                    customPrinterProfiles.add(created)
                    activePrinter = created
                    platePreviewFile = null
                    PrinterProfileStore.saveCustom(context, customPrinterProfiles.toList())
                    PrinterProfileStore.saveSelectedId(context, created.id)
                },
                onDeleteCustom = {
                    PrintProfileStore.deleteForPrinter(context, it.id)
                    customPrinterProfiles.remove(it)
                    PrinterProfileStore.saveCustom(context, customPrinterProfiles.toList())
                    if (activePrinter.id == it.id) {
                        activePrinter = builtInPrinterProfiles.first()
                        PrinterProfileStore.saveSelectedId(context, activePrinter.id)
                    }
                }
            )
        }
            }
        }
    }
}


@Composable
private fun PrintingReadinessBanner() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val powerManager = remember(context) { context.getSystemService(PowerManager::class.java) }
    var refreshKey by remember { mutableStateOf(0) }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var batteryExempt by remember {
        mutableStateOf(powerManager.isIgnoringBatteryOptimizations(context.packageName))
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
        refreshKey++
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshKey++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(refreshKey) {
        notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        batteryExempt = powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    if (notificationsGranted && batteryExempt) return

    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Finish app setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "Allow notifications and disable battery optimization so USB print monitoring can keep running reliably while the screen is off.",
                style = MaterialTheme.typography.bodySmall
            )
            if (!notificationsGranted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Notifications", fontWeight = FontWeight.Medium)
                        Text("Needed for the active-print status and controls.", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }) { Text("Allow") }
                }
            }
            if (!batteryExempt) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Battery optimization", fontWeight = FontWeight.Medium)
                        Text("Set Lyd Slice to unrestricted / not optimized.", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${context.packageName}")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure {
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }) { Text("Configure") }
                }
            }
            Text(
                "Android still asks for USB access when you connect the printer. Also turn off system Power saving while printing and, on devices with app sleep controls, keep Lyd Slice out of Sleeping / Deep sleeping apps. These settings improve reliability but cannot guarantee every device manufacturer will keep a print alive.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun getDisplayFileName(context: android.content.Context, uri: Uri): String {
    val queriedName = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0) cursor.getString(nameIndex) else null
                } else null
            }
    }.getOrNull()

    return queriedName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.takeIf { it.isNotBlank() }
        ?: "STL model"
}

@Composable
private fun WorkspaceScreen(
    modifier: Modifier = Modifier,
    models: List<ModelPlacement>,
    modelPreviewFile: File?,
    gcodePreviewFile: File?,
    onPreviewError: (String) -> Unit,
    onImport: () -> Unit,
    onRemove: (ModelPlacement) -> Unit,
    onModelChange: (ModelPlacement) -> Unit,
    printer: PrinterProfile,
    isSlicing: Boolean,
    arranging: Boolean,
    onAutoArrange: () -> Unit,
    sliceProgress: Float,
    sliceMessage: String,
    sliceDetails: String,
    sliceError: String?,
    sliceWarnings: List<String>,
    hasGcode: Boolean,
    onSlice: () -> Unit,
    onExport: () -> Unit
) {
    var previewProgress by remember(gcodePreviewFile) { mutableStateOf(1f) }
    var editingModel by remember { mutableStateOf<ModelPlacement?>(null) }
    var pendingRemoval by remember { mutableStateOf<ModelPlacement?>(null) }
    var selectedModelId by remember(models.firstOrNull()?.id) { mutableStateOf(models.firstOrNull()?.id) }
    var movementPlane by remember { mutableStateOf("XY") }
    if (pendingRemoval != null) {
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove model?") },
            text = { Text("Remove ${pendingRemoval!!.displayName} from this build plate? The imported file will also be removed from this app's local model cache.") },
            confirmButton = {
                Button(onClick = { pendingRemoval?.let(onRemove); pendingRemoval = null }) { Text("Remove") }
            },
            dismissButton = { OutlinedButton(onClick = { pendingRemoval = null }) { Text("Cancel") } }
        )
    }
    if (editingModel != null) {
        ModelTransformDialog(model = editingModel!!, printer = printer,
            onDismiss = { editingModel = null },
            onApply = { changed -> onModelChange(changed); editingModel = null })
    }
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Build plate", style = MaterialTheme.typography.titleLarge)
                Text(printer.name + " · X " + printer.bedWidthMm + " × Y " + printer.bedDepthMm + " × Z " + printer.buildHeightMm + " mm",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = onImport) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(" Import STL")
            }
        }
        Card(
            Modifier.fillMaxWidth().weight(1f),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            val viewerObjects = models.mapNotNull { model ->
                val path = Uri.parse(model.uri).path ?: model.uri
                val file = File(path)
                if (!file.isFile) return@mapNotNull null
                ViewerModelObject(
                    objectId = model.id,
                    file = file,
                    transform = ModelTransform(
                        // The 3D viewer always uses a bed-centred scene. Convert lower-left
                        // printer coordinates into that scene; centre-origin profiles need no offset.
                        positionX = model.xMm.toDouble() + if (printer.originAtCenter) printer.bedWidthMm / 2.0 else 0.0,
                        positionY = model.yMm.toDouble() + if (printer.originAtCenter) printer.bedDepthMm / 2.0 else 0.0,
                        positionZ = model.zMm.toDouble(),
                        rotationXDegrees = model.rotationXDegrees.toDouble(),
                        rotationYDegrees = model.rotationYDegrees.toDouble(),
                        rotationDegrees = model.rotationZDegrees.toDouble()
                    )
                )
            }
            if (viewerObjects.isNotEmpty()) {
                ModelViewer(
                    modelFile = null,
                    gcodeFile = gcodePreviewFile,
                    transform = ModelTransform(
                        positionX = printer.bedWidthMm / 2.0,
                        positionY = printer.bedDepthMm / 2.0
                    ),
                    bedWidth = printer.bedWidthMm.toDouble(),
                    bedDepth = printer.bedDepthMm.toDouble(),
                    bedHeight = printer.buildHeightMm.toDouble(),
                    mode = ViewerMode.MODEL,
                    toolpathProgress = previewProgress,
                    darkTheme = true,
                    onSceneState = {},
                    onError = onPreviewError,
                    viewerHeight = null,
                    modifier = Modifier.fillMaxSize(),
                    modelObjects = viewerObjects,
                    selectedObjectId = selectedModelId,
                    onObjectSelected = { selectedModelId = it.objectId },
                    onObjectTransformChanged = { change ->
                        models.firstOrNull { it.id == change.objectId }?.let { model ->
                            onModelChange(model.copy(
                                // Convert the bed-centred viewer coordinates back to the printer origin.
                                xMm = (change.transform.positionX - if (printer.originAtCenter) printer.bedWidthMm / 2.0 else 0.0).toFloat(),
                                yMm = (change.transform.positionY - if (printer.originAtCenter) printer.bedDepthMm / 2.0 else 0.0).toFloat(),
                                zMm = change.transform.positionZ.toFloat(),
                                rotationXDegrees = change.transform.rotationXDegrees.toFloat(),
                                rotationYDegrees = change.transform.rotationYDegrees.toFloat(),
                                rotationZDegrees = change.transform.rotationDegrees.toFloat()
                            ))
                        }
                    }
                )
            } else {
                Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.ViewInAr, contentDescription = null, modifier = Modifier.size(52.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("3D build-plate preview", style = MaterialTheme.typography.titleMedium)
                        Text("Import an STL to inspect it in 3D.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (models.isNotEmpty()) {
            Text(
                "Drag a model to move it · drag the empty plate to orbit · pinch to zoom",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val selectedPlacement = models.firstOrNull { it.id == selectedModelId }
        if (selectedPlacement != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Move selected model · 1 mm", style = MaterialTheme.typography.titleSmall)
                    Text("Axis movement", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf("X−", "X+", "Y−", "Y+", "Z−", "Z+").forEach { direction ->
                            OutlinedButton(
                                onClick = {
                                    val delta = if (direction.endsWith("−")) -1f else 1f
                                    val changed = when (direction.first()) {
                                        'X' -> selectedPlacement.copy(xMm = selectedPlacement.xMm + delta)
                                        'Y' -> selectedPlacement.copy(yMm = selectedPlacement.yMm + delta)
                                        else -> selectedPlacement.copy(zMm = (selectedPlacement.zMm + delta).coerceAtLeast(0f))
                                    }
                                    onModelChange(changed)
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp)
                            ) { Text(direction) }
                        }
                    }
                    Text("Plane movement", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("XY", "XZ", "YZ").forEach { plane ->
                            if (movementPlane == plane) {
                                Button(onClick = { movementPlane = plane }, modifier = Modifier.weight(1f)) { Text(plane) }
                            } else {
                                OutlinedButton(onClick = { movementPlane = plane }, modifier = Modifier.weight(1f)) { Text(plane) }
                            }
                        }
                    }
                    val planeAxes = when (movementPlane) {
                        "XZ" -> 'X' to 'Z'
                        "YZ" -> 'Y' to 'Z'
                        else -> 'X' to 'Y'
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(-1f to "−U", 1f to "+U", -1f to "−V", 1f to "+V").forEachIndexed { index, pair ->
                            OutlinedButton(
                                onClick = {
                                    val axis = if (index < 2) planeAxes.first else planeAxes.second
                                    val delta = pair.first
                                    val changed = when (axis) {
                                        'X' -> selectedPlacement.copy(xMm = selectedPlacement.xMm + delta)
                                        'Y' -> selectedPlacement.copy(yMm = selectedPlacement.yMm + delta)
                                        else -> selectedPlacement.copy(zMm = (selectedPlacement.zMm + delta).coerceAtLeast(0f))
                                    }
                                    onModelChange(changed)
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp)
                            ) { Text(pair.second) }
                        }
                    }
                    Text("Selected: ${selectedPlacement.displayName}. Moves are checked against the build volume when the plate is composed or sliced.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (gcodePreviewFile != null) {
            Text("Toolpath preview · ${(previewProgress * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium)
            Slider(value = previewProgress, onValueChange = { previewProgress = it })
        }
        if (isSlicing || sliceMessage != "Ready to slice" || sliceError != null || sliceWarnings.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isSlicing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(sliceMessage, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        if (isSlicing) Text("${(sliceProgress * 100).roundToInt()}%")
                    }
                    if (isSlicing) LinearProgressIndicator(
                        progress = { sliceProgress }, modifier = Modifier.fillMaxWidth()
                    )
                    sliceError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (sliceDetails.isNotBlank()) {
                        Text(sliceDetails, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    sliceWarnings.forEach { warning ->
                        Text("Warning: $warning", color = MaterialTheme.colorScheme.error)
                    }
                    if (hasGcode && !isSlicing) {
                        Button(onClick = onExport, modifier = Modifier.fillMaxWidth()) {
                            Text("Export G-code")
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAutoArrange,
                Modifier.weight(1f), enabled = !isSlicing && !arranging && models.isNotEmpty()) {
                if (arranging) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Settings, contentDescription = null)
                Text(if (arranging) " Arranging…" else " Auto arrange")
            }
            Button(onClick = onSlice, Modifier.weight(1f),
                enabled = models.isNotEmpty() && !isSlicing && !arranging) {
                if (isSlicing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text("Slice")
            }
        }
        Text("Auto arrange tests six upright/sideways/upside-down orientations, preferring a broad flat bed-contact face and then a lower model height. It is a geometry heuristic; it does not yet simulate support needs or compare actual slice times.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Models", style = MaterialTheme.typography.titleMedium)
        if (models.isEmpty()) {
            Text("Import one or more STL files to begin.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(models, key = { it.id }) { model ->
                    Card {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.ViewInAr, contentDescription = null)
                            Text(model.displayName, Modifier.weight(1f).padding(start = 10.dp), maxLines = 1)
                            IconButton(onClick = { editingModel = model }) {
                                Icon(Icons.Default.Edit, contentDescription = "Move or rotate model")
                            }
                            IconButton(onClick = { pendingRemoval = model }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove model")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelTransformDialog(
    model: ModelPlacement,
    printer: PrinterProfile,
    onDismiss: () -> Unit,
    onApply: (ModelPlacement) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var x by remember(model.id) { mutableStateOf(model.xMm.toString()) }
    var y by remember(model.id) { mutableStateOf(model.yMm.toString()) }
    var z by remember(model.id) { mutableStateOf(model.zMm.toString()) }
    var rx by remember(model.id) { mutableStateOf(model.rotationXDegrees.toString()) }
    var ry by remember(model.id) { mutableStateOf(model.rotationYDegrees.toString()) }
    var rz by remember(model.id) { mutableStateOf(model.rotationZDegrees.toString()) }
    var levelError by remember(model.id) { mutableStateOf<String?>(null) }
    val values = listOf(x, y, z, rx, ry, rz).map { it.toFloatOrNull() }
    val valid = values.all { it != null && it.isFinite() }
    fun adjust(current: String, delta: Float, update: (String) -> Unit) {
        val value = current.toFloatOrNull() ?: 0f
        update("%.2f".format(java.util.Locale.US, value + delta).trimEnd('0').trimEnd('.'))
    }
    @Composable
    fun NudgeRow(label: String, value: String, onValue: (String) -> Unit, steps: List<Float>, suffix: String) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            OutlinedTextField(
                value = value, onValueChange = onValue,
                label = { Text(label) }, singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                steps.forEach { step ->
                    OutlinedButton(
                        onClick = { adjust(value, -step, onValue) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("-$step$suffix") }
                    OutlinedButton(
                        onClick = { adjust(value, step, onValue) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("+$step$suffix") }
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move and rotate model") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(model.displayName, style = MaterialTheme.typography.labelMedium)
                Text(
                    "Adjust the model centre in printer coordinates. Use the quick buttons for small moves or enter exact values.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                NudgeRow("X position (mm)", x, { x = it }, listOf(1f, 10f), " mm")
                NudgeRow("Y position (mm)", y, { y = it }, listOf(1f, 10f), " mm")
                NudgeRow("Z lift (mm)", z, { z = it }, listOf(1f), " mm")
                OutlinedButton(
                    onClick = {
                        val result = runCatching { StlPlateComposer.levelToBuildPlate(context, model) }
                        result.onSuccess {
                            levelError = null
                            onApply(it)
                        }.onFailure {
                            levelError = it.message ?: "Could not level this model."
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Level model and place on build plate")
                }
                levelError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text("Rotation", style = MaterialTheme.typography.titleSmall)
                NudgeRow("Rotate X (degrees)", rx, { rx = it }, listOf(15f, 90f), "°")
                NudgeRow("Rotate Y (degrees)", ry, { ry = it }, listOf(15f, 90f), "°")
                NudgeRow("Rotate Z (degrees)", rz, { rz = it }, listOf(15f, 90f), "°")
                Text(
                    "Build volume: ${printer.bedWidthMm} × ${printer.bedDepthMm} × ${printer.buildHeightMm} mm. Placement is validated when the plate is composed or sliced.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val parsed = values.map { it!! }
                onApply(model.copy(
                    xMm = parsed[0], yMm = parsed[1], zMm = parsed[2],
                    rotationXDegrees = parsed[3], rotationYDegrees = parsed[4],
                    rotationZDegrees = parsed[5]
                ))
            }, enabled = valid) { Text("Apply") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SettingsScreen(
    modifier: Modifier = Modifier,
    settings: PrintSettings,
    printer: PrinterProfile,
    onSettingsChange: (PrintSettings) -> Unit,
    profiles: List<PrintProfile>,
    printerProfiles: List<PrinterProfile>,
    onCopyProfile: (PrintProfile, String) -> Unit,
    onApplyProfile: (PrintProfile) -> Unit,
    onSaveProfile: (String) -> Unit,
    onDeleteProfile: (PrintProfile) -> Unit
) {
    var showProfileMenu by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var profileName by remember { mutableStateOf("") }
    var copyingProfile by remember { mutableStateOf<PrintProfile?>(null) }
    var pendingDeleteProfile by remember { mutableStateOf<PrintProfile?>(null) }
    var copyTargetId by remember(printer.id) { mutableStateOf(printerProfiles.firstOrNull { it.id != printer.id }?.id.orEmpty()) }
    var showCopyTargets by remember { mutableStateOf(false) }
    val warning = settingsWarning(settings, printer)

    if (pendingDeleteProfile != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            title = { Text("Delete print profile?") },
            text = { Text("Delete the custom print profile '${pendingDeleteProfile!!.name}' from ${printer.name}? This cannot be undone.") },
            confirmButton = {
                Button(onClick = { pendingDeleteProfile?.let(onDeleteProfile); pendingDeleteProfile = null }) { Text("Delete") }
            },
            dismissButton = { OutlinedButton(onClick = { pendingDeleteProfile = null }) { Text("Cancel") } }
        )
    }
    if (copyingProfile != null) {
        AlertDialog(
            onDismissRequest = { copyingProfile = null },
            title = { Text("Copy print profile") },
            text = {
                Column {
                    Text("Copy ${copyingProfile!!.name} to another printer. The original remains with ${printer.name}.")
                    Box {
                        OutlinedButton(onClick = { showCopyTargets = true },
                            enabled = printerProfiles.any { it.id != printer.id }) {
                            Text(printerProfiles.firstOrNull { it.id == copyTargetId }?.name ?: "Choose printer")
                        }
                        androidx.compose.material3.DropdownMenu(showCopyTargets, { showCopyTargets = false }) {
                            printerProfiles.filter { it.id != printer.id }.forEach { target ->
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(target.name) },
                                    onClick = { copyTargetId = target.id; showCopyTargets = false }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { onCopyProfile(copyingProfile!!, copyTargetId); copyingProfile = null },
                    enabled = copyTargetId.isNotBlank()) { Text("Copy") }
            },
            dismissButton = { OutlinedButton(onClick = { copyingProfile = null }) { Text("Cancel") } }
        )
    }
    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save print profile") },
            text = {
                OutlinedTextField(value = profileName, onValueChange = { profileName = it },
                    label = { Text("Profile name") }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    if (profileName.isNotBlank()) {
                        onSaveProfile(profileName.trim())
                        showSaveDialog = false
                    }
                }, enabled = profileName.isNotBlank()) { Text("Save") }
            },
            dismissButton = { OutlinedButton(onClick = { showSaveDialog = false }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Print profiles", style = MaterialTheme.typography.headlineSmall)
            Text("Profiles saved here belong to ${printer.name}. Switching printers shows that printer's own saved profiles.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box {
                OutlinedButton(onClick = { showProfileMenu = true }) {
                    Text("Choose profile · ${profiles.size} available")
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = showProfileMenu, onDismissRequest = { showProfileMenu = false }
                ) {
                    profiles.forEach { profile ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = {
                                Column {
                                    Text(profile.name)
                                    Text("${profile.settings.layerHeightMm} mm · ${profile.settings.printSpeedMmPerSecond} mm/s",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            onClick = { onApplyProfile(profile); showProfileMenu = false }
                        )
                    }
                }
            }
            Button(onClick = { profileName = ""; showSaveDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(" Save current settings as profile")
            }
            Text("Built-in presets are starting points, not validated guarantees for every filament brand or modified printer.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Text("Material", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("PLA", "ABS").forEach { material ->
                    FilterChip(
                        selected = settings.material == material,
                        onClick = {
                            onSettingsChange(settings.copy(
                                material = material,
                                nozzleTemperatureC = if (material == "PLA") 205 else 240,
                                bedTemperatureC = if (material == "PLA") 60 else 95,
                                coolingFanPercent = if (material == "PLA") 100 else 0
                            ))
                        },
                        label = { Text(material) }
                    )
                }
            }
            if (settings.material == "ABS") {
                Text(
                    "ABS safety: printing can release irritating fumes and fine particles. Use only with suitable ventilation and follow the filament maker's safety guidance. This printer is not assumed to have an enclosure.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        item {
            Text("Quality ↔ speed", style = MaterialTheme.typography.titleMedium)
            Text(when {
                settings.qualityBalance < 30f -> "Detail priority"
                settings.qualityBalance > 70f -> "Speed priority"
                else -> "Balanced"
            }, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            Slider(value = settings.qualityBalance.coerceIn(0f, 100f), onValueChange = { value ->
                val position = value / 100f
                val layer = (0.08f + position * 0.22f)
                val speed = (25f + position * 30f).roundToInt()
                onSettingsChange(settings.copy(
                    qualityBalance = value,
                    layerHeightMm = (layer * 100f).roundToInt() / 100f,
                    printSpeedMmPerSecond = speed
                ))
            }, valueRange = 0f..100f)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Higher detail", style = MaterialTheme.typography.labelSmall)
                Text("Faster prints", style = MaterialTheme.typography.labelSmall)
            }
            Text("Adjusts layer height and print speed together. Fine-tune either value below.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (warning != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Print setting warning", fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer)
                        Text(warning, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }
        item {
            Text("Bed adhesion & first layers", style = MaterialTheme.typography.titleLarge)
            Text("Tune the settings that matter most while the print is bonding to the bed. Start conservatively and change one value at a time.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            var adhesionMenu by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { adhesionMenu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Adhesion: ${settings.buildPlateAdhesion}")
                }
                androidx.compose.material3.DropdownMenu(adhesionMenu, { adhesionMenu = false }) {
                    listOf("None", "Skirt", "Brim", "Raft").forEach { type ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(type) },
                            onClick = { onSettingsChange(settings.copy(buildPlateAdhesion = type)); adhesionMenu = false }
                        )
                    }
                }
            }
            when (settings.buildPlateAdhesion) {
                "Brim" -> SettingSlider("Brim width", "${"%.1f".format(settings.brimWidthMm)} mm",
                    settings.brimWidthMm, 0f, 15f) {
                    onSettingsChange(settings.copy(brimWidthMm = (it * 2f).roundToInt() / 2f))
                }
                "Raft" -> SettingSlider("Raft layers", settings.raftLayers.toString(),
                    settings.raftLayers.toFloat(), 1f, 6f) {
                    onSettingsChange(settings.copy(raftLayers = it.roundToInt().coerceIn(1, 6)))
                }
                "Skirt" -> SettingSlider("Skirt loops", settings.skirtLoops.toString(),
                    settings.skirtLoops.toFloat(), 0f, 10f) {
                    onSettingsChange(settings.copy(skirtLoops = it.roundToInt()))
                }
            }
            SettingSlider("First-layer flow", "${settings.firstLayerFlowPercent}%",
                settings.firstLayerFlowPercent.toFloat(), 80f, 120f) {
                onSettingsChange(settings.copy(firstLayerFlowPercent = it.roundToInt()))
            }
            SettingSlider("First-layer infill speed", "${settings.initialLayerInfillSpeedMmPerSecond} mm/s",
                settings.initialLayerInfillSpeedMmPerSecond.toFloat(), 5f, 40f) {
                onSettingsChange(settings.copy(initialLayerInfillSpeedMmPerSecond = it.roundToInt()))
            }
            SettingSlider("Fan-off layers", settings.firstLayerFanOffLayers.toString(),
                settings.firstLayerFanOffLayers.toFloat(), 0f, 5f) {
                onSettingsChange(settings.copy(firstLayerFanOffLayers = it.roundToInt()))
            }
            Text("The part-cooling fan stays off for the selected number of initial layers, then uses the normal part-cooling setting. This controls fan-off layers rather than arbitrary fan percentages for each individual layer.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingSlider("First-layer speed", "${settings.initialLayerSpeedMmPerSecond} mm/s",
                settings.initialLayerSpeedMmPerSecond.toFloat(), 5f, 40f) {
                onSettingsChange(settings.copy(initialLayerSpeedMmPerSecond = it.roundToInt()))
            }
        }
        item {
            SettingSlider("Layer height", "${"%.2f".format(settings.layerHeightMm)} mm",
                settings.layerHeightMm, 0.05f, 0.32f) {
                onSettingsChange(settings.copy(layerHeightMm = (it * 100f).roundToInt() / 100f))
            }
        }
        item {
            SettingSlider("Infill", "${settings.infillPercent}%", settings.infillPercent.toFloat(), 0f, 100f) {
                onSettingsChange(settings.copy(infillPercent = it.roundToInt()))
            }
            Text("More infill uses more material and time; it does not replace adequate wall thickness.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            SettingSlider("Print speed", "${settings.printSpeedMmPerSecond} mm/s",
                settings.printSpeedMmPerSecond.toFloat(), 10f, 100f) {
                onSettingsChange(settings.copy(printSpeedMmPerSecond = it.roundToInt()))
            }
        }
        item {
            Text("Supports", style = MaterialTheme.typography.titleLarge)
            Text("Tree supports can reduce material and contact area on many models, though the best choice depends on geometry.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ProfileSwitch("Enable supports", settings.supportEnabled) {
                onSettingsChange(settings.copy(supportEnabled = it))
            }
            var supportTypeMenu by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { supportTypeMenu = true }, enabled = settings.supportEnabled,
                    modifier = Modifier.fillMaxWidth()) {
                    Text("Support type: " + when (settings.supportType) {
                        "normal" -> "Normal"
                        "tree(manual)" -> "Tree (manual)"
                        else -> "Tree (automatic)"
                    })
                }
                androidx.compose.material3.DropdownMenu(supportTypeMenu, { supportTypeMenu = false }) {
                    listOf(
                        "tree(auto)" to "Tree (automatic)",
                        "tree(manual)" to "Tree (manual)",
                        "normal" to "Normal"
                    ).forEach { (value, label) ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                onSettingsChange(settings.copy(supportType = value))
                                supportTypeMenu = false
                            }
                        )
                    }
                }
            }
        }
        item {
            SettingSlider("Wall count", settings.wallCount.toString(), settings.wallCount.toFloat(), 1f, 6f) {
                onSettingsChange(settings.copy(wallCount = it.roundToInt().coerceIn(1, 6)))
            }
        }
        item {
            SettingSlider("Nozzle temperature", "${settings.nozzleTemperatureC} °C",
                settings.nozzleTemperatureC.toFloat(), 170f, printer.maxNozzleTemperatureC.toFloat()) {
                onSettingsChange(settings.copy(nozzleTemperatureC = it.roundToInt()))
            }
        }
        if (printer.heatedBed) {
            item {
                SettingSlider("Bed temperature", "${settings.bedTemperatureC} °C",
                    settings.bedTemperatureC.toFloat(), 0f, printer.maxBedTemperatureC.toFloat()) {
                    onSettingsChange(settings.copy(bedTemperatureC = it.roundToInt()))
                }
            }
        }
        item {
            SettingSlider("Part cooling fan", "${settings.coolingFanPercent}%",
                settings.coolingFanPercent.toFloat(), 0f, 100f) {
                onSettingsChange(settings.copy(coolingFanPercent = it.roundToInt()))
            }
        }
        items(profiles.filterNot { it.isBuiltIn }) { profile ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { copyingProfile = profile }, modifier = Modifier.weight(1f),
                    enabled = printerProfiles.any { it.id != printer.id }) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text(" Copy ${profile.name} to another printer")
                }
                IconButton(onClick = { pendingDeleteProfile = profile }) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete print profile")
                }
            }
        }
    }
}

private fun settingsWarning(settings: PrintSettings, printer: PrinterProfile): String? {
    if (settings.material == "ABS" && !printer.heatedBed)
        return "ABS commonly needs a heated build plate to reduce warping. The selected printer profile has no heated bed."
    if (settings.material == "PLA") {
        if (settings.nozzleTemperatureC !in 190..210)
            return "Robo's PLA guidance is 190–210°C. Outside this range, extrusion or stringing may worsen. Check your filament maker's label."
        if (printer.heatedBed && settings.bedTemperatureC !in 50..70)
            return "Robo's PLA bed guidance is 50–70°C. A large deviation can contribute to adhesion problems or deformation."
        if (settings.coolingFanPercent < 30)
            return "Low part cooling can reduce PLA detail and bridging quality. Reduce it only to troubleshoot a specific issue."
    } else {
        if (settings.nozzleTemperatureC !in 230..250)
            return "Robo's ABS guidance is 230–250°C. Confirm the filament's own range and your hot-end condition."
        if (printer.heatedBed && settings.bedTemperatureC !in 80..100)
            return "Robo's ABS bed guidance is 80–100°C. Too little bed heat can increase warping and poor adhesion."
        if (settings.coolingFanPercent > 20)
            return "Robo warns that ABS is prone to warping and recommends little or no part cooling. High fan speed may increase lifting."
    }
    if (settings.layerHeightMm > 0.30f)
        return "This exceeds Robo's documented 0.30 mm layer-height range. Detail and layer consistency may suffer."
    if (settings.printSpeedMmPerSecond > 60)
        return "Above 60 mm/s is outside this app's conservative R1 Plus starting range. Motion or extrusion may become inconsistent."
    if (settings.initialLayerSpeedMmPerSecond > 30)
        return "A fast first layer can reduce bed adhesion. Robo recommends a slower first layer when adhesion is unreliable."
    if (settings.firstLayerFlowPercent !in 95..105)
        return "First-layer flow is outside the conservative 95–105% range. Excess flow can make the first layer rough; too little can weaken bonding. Check bed cleanliness and Z offset before compensating with flow."
    if (settings.qualityBalance > 80f)
        return "Strong speed priority trades away visible detail and can make extrusion less consistent."
    return null
}

@Composable
private fun SettingSlider(
    label: String,
    valueLabel: String,
    value: Float,
    rangeStart: Float,
    rangeEnd: Float,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Text(valueLabel, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(rangeStart, rangeEnd), onValueChange = onValueChange,
            valueRange = rangeStart..rangeEnd)
    }
}

@Composable
private fun PrinterScreen(
    modifier: Modifier = Modifier,
    profile: PrinterProfile,
    profiles: List<PrinterProfile>,
    onSelectProfile: (PrinterProfile) -> Unit,
    onProfileChange: (PrinterProfile) -> Unit,
    onAddCustom: (String) -> Unit,
    onDeleteCustom: (PrinterProfile) -> Unit
) {
    var printerMenu by remember { mutableStateOf(false) }
    var shapeMenu by remember { mutableStateOf(false) }
    var flavorMenu by remember { mutableStateOf(false) }
    var nozzleMenu by remember { mutableStateOf(false) }
    var confirmDeletePrinter by remember { mutableStateOf(false) }
    var showCreateProfileDialog by remember { mutableStateOf(false) }
    var newProfileName by remember { mutableStateOf("") }
    var createProfileError by remember { mutableStateOf<String?>(null) }
    if (showCreateProfileDialog) {
        AlertDialog(
            onDismissRequest = {
                showCreateProfileDialog = false
                createProfileError = null
            },
            title = { Text("Create printer profile") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Give this printer a name. The new profile starts with the currently selected printer's settings, which you can review and edit below.")
                    OutlinedTextField(
                        value = newProfileName,
                        onValueChange = {
                            newProfileName = it
                            createProfileError = null
                        },
                        label = { Text("Profile name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    createProfileError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val name = newProfileName.trim()
                    when {
                        name.isBlank() -> createProfileError = "Enter a name for this printer profile."
                        profiles.any { it.name.equals(name, ignoreCase = true) } ->
                            createProfileError = "A printer profile with that name already exists."
                        else -> {
                            onAddCustom(name)
                            newProfileName = ""
                            createProfileError = null
                            showCreateProfileDialog = false
                        }
                    }
                }) { Text("Create profile") }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    showCreateProfileDialog = false
                    createProfileError = null
                }) { Text("Cancel") }
            }
        )
    }
    if (confirmDeletePrinter) {
        AlertDialog(
            onDismissRequest = { confirmDeletePrinter = false },
            title = { Text("Delete printer profile?") },
            text = { Text("Delete '${profile.name}' and its saved custom print profiles? This cannot be undone. Built-in printer presets cannot be deleted.") },
            confirmButton = {
                Button(onClick = { onDeleteCustom(profile); confirmDeletePrinter = false }) { Text("Delete") }
            },
            dismissButton = { OutlinedButton(onClick = { confirmDeletePrinter = false }) { Text("Cancel") } }
        )
    }
    val nozzleChoices = listOf(0.2f, 0.25f, 0.3f, 0.4f, 0.5f, 0.6f, 0.8f, 1.0f)
    LazyColumn(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Printer setup", style = MaterialTheme.typography.headlineSmall)
            Text("Choose a preset or create a custom machine. Editing a built-in preset creates a separate custom copy.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box {
                OutlinedButton(onClick = { printerMenu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(profile.name)
                }
                androidx.compose.material3.DropdownMenu(printerMenu, { printerMenu = false }) {
                    profiles.forEach { preset ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(preset.name + if (preset.isBuiltIn) " · Built-in" else " · Custom") },
                            onClick = { onSelectProfile(preset); printerMenu = false }
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    newProfileName = if (profile.name.contains("Robo 3D R1 Plus", ignoreCase = true))
                        "My Robo 3D R1 Plus" else "My ${profile.name}"
                    showCreateProfileDialog = true
                }) { Icon(Icons.Default.Add, null); Text(" Add printer") }
                if (!profile.isBuiltIn) OutlinedButton(onClick = { confirmDeletePrinter = true }) {
                    Icon(Icons.Default.Delete, null); Text(" Delete")
                }
            }
            Text(if (profile.isBuiltIn) "Built-in preset · edits are saved as a custom profile."
                else "Custom profile · edits are saved automatically.",
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = profile.name,
                onValueChange = { onProfileChange(profile.copy(name = it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Printer profile name") },
                singleLine = true
            )
        }
        item {
            BedAlignmentPanel(profile)
        }
        item {
            PrinterCalibrationPanel(profile)
        }
        item {
            Text("Build volume", style = MaterialTheme.typography.titleLarge)
            PrinterNumberField("X width (mm)", profile.bedWidthMm) { onProfileChange(profile.copy(bedWidthMm = it.coerceAtLeast(1f))) }
            PrinterNumberField("Y depth (mm)", profile.bedDepthMm) { onProfileChange(profile.copy(bedDepthMm = it.coerceAtLeast(1f))) }
            PrinterNumberField("Z height (mm)", profile.buildHeightMm) { onProfileChange(profile.copy(buildHeightMm = it.coerceAtLeast(1f))) }
            if (profile.firmwareMode == MarlinRoboProfile.FIRMWARE_MODE) Text(
                "LYD Marlin axis travel is X 220 × Y 220 × Z 200 mm. The XY values here are only a provisional print-area envelope: measure the protected bed's usable surface and set X/Y to that area before printing near the edges.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            Box {
                OutlinedButton(onClick = { shapeMenu = true }) { Text("Build plate shape: " + profile.buildPlateShape) }
                androidx.compose.material3.DropdownMenu(shapeMenu, { shapeMenu = false }) {
                    listOf("Rectangular", "Circular", "Custom").forEach { shape ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(shape) },
                            onClick = { onProfileChange(profile.copy(buildPlateShape = shape)); shapeMenu = false }
                        )
                    }
                }
            }
            ProfileSwitch("Origin at center (0,0)", profile.originAtCenter) { onProfileChange(profile.copy(originAtCenter = it)) }
            ProfileSwitch("Heated bed", profile.heatedBed) { onProfileChange(profile.copy(heatedBed = it)) }
            ProfileSwitch("Heated build volume / chamber", profile.heatedBuildVolume) { onProfileChange(profile.copy(heatedBuildVolume = it)) }
            if (!profile.heatedBed) Text("This printer has no heated bed. Bed temperature must not be used by generated machine code.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            if (profile.firmwareMode == MarlinRoboProfile.LEGACY_MODE) Text(
                "Legacy SRAMP profile. Do not use these travel settings with the new LYD Marlin firmware.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall
            )
        }
        item {
            Text("Extruders and nozzle", style = MaterialTheme.typography.titleLarge)
            PrinterNumberField("Number of extruders", profile.extruderCount.toFloat()) {
                onProfileChange(profile.copy(extruderCount = it.toInt().coerceIn(1, 4)))
            }
            Text("Supported nozzle sizes (select all that apply)", style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(nozzleChoices) { size ->
                    FilterChip(
                        selected = profile.nozzleDiametersMm.any { kotlin.math.abs(it - size) < 0.001f },
                        onClick = {
                            val values = profile.nozzleDiametersMm.toMutableList()
                            val index = values.indexOfFirst { kotlin.math.abs(it - size) < 0.001f }
                            if (index >= 0 && values.size > 1) values.removeAt(index) else if (index < 0) values.add(size)
                            val sorted = values.sorted()
                            val active = if (sorted.contains(profile.activeNozzleDiameterMm)) profile.activeNozzleDiameterMm else sorted.first()
                            onProfileChange(profile.copy(nozzleDiametersMm = sorted, activeNozzleDiameterMm = active))
                        }, label = { Text(size.toString()) }
                    )
                }
            }
            Box {
                OutlinedButton(onClick = { nozzleMenu = true }) {
                    Text("Installed nozzle: " + profile.activeNozzleDiameterMm + " mm")
                }
                androidx.compose.material3.DropdownMenu(nozzleMenu, { nozzleMenu = false }) {
                    profile.nozzleDiametersMm.forEach { size ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(size.toString() + " mm") },
                            onClick = { onProfileChange(profile.copy(activeNozzleDiameterMm = size)); nozzleMenu = false }
                        )
                    }
                }
            }
            PrinterNumberField("Filament diameter (mm)", profile.filamentDiameterMm) {
                onProfileChange(profile.copy(filamentDiameterMm = it.coerceAtLeast(0.1f)))
            }
            PrinterNumberField("Maximum nozzle temperature (°C)", profile.maxNozzleTemperatureC.toFloat()) {
                onProfileChange(profile.copy(maxNozzleTemperatureC = it.toInt().coerceIn(0, 500)))
            }
            PrinterNumberField("Maximum bed temperature (°C)", profile.maxBedTemperatureC.toFloat()) {
                onProfileChange(profile.copy(maxBedTemperatureC = it.toInt().coerceIn(0, 200)))
            }
            if (profile.firmwareMode == MarlinRoboProfile.LEGACY_MODE) {
                PrinterNumberField("Legacy M565 Z-probe offset magnitude (mm)", profile.zProbeOffsetMm) {
                    onProfileChange(profile.copy(zProbeOffsetMm = it.coerceIn(0f, 10f)))
                }
                Text("Legacy SRAMP only. If you upgraded to LYD Marlin 2.1.3, select the updated built-in printer profile, then copy your custom print settings.")
            } else if (profile.firmwareMode == MarlinRoboProfile.FIRMWARE_MODE) {
                Text("LYD Marlin: the calibrated M851 probe offset is stored on the printer. Start G-code does not change it. Motion limits: XY 150, Z 5, E 25 mm/s; print/travel acceleration 800/1000 mm/s².")
            }
        }
        item {
            Text("Machine settings", style = MaterialTheme.typography.titleLarge)
            Box {
                OutlinedButton(onClick = { flavorMenu = true }) { Text("G-code flavor: " + profile.gcodeFlavor) }
                androidx.compose.material3.DropdownMenu(flavorMenu, { flavorMenu = false }) {
                    listOf("Marlin", "Marlin 2", "RepRapFirmware", "Repetier", "Klipper").forEach { flavor ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(flavor) },
                            onClick = { onProfileChange(profile.copy(gcodeFlavor = flavor)); flavorMenu = false }
                        )
                    }
                }
            }
            Text("Printhead clearance (mm)", style = MaterialTheme.typography.titleMedium)
            PrinterNumberField("X min", profile.headXMinMm) { onProfileChange(profile.copy(headXMinMm = it)) }
            PrinterNumberField("Y min", profile.headYMinMm) { onProfileChange(profile.copy(headYMinMm = it)) }
            PrinterNumberField("X max", profile.headXMaxMm) { onProfileChange(profile.copy(headXMaxMm = it)) }
            PrinterNumberField("Y max", profile.headYMaxMm) { onProfileChange(profile.copy(headYMaxMm = it)) }
            PrinterNumberField("Gantry height (mm)", profile.gantryHeightMm) { onProfileChange(profile.copy(gantryHeightMm = it)) }
        }
        item {
            Text("Start and end G-code", style = MaterialTheme.typography.titleLarge)
            Text("These scripts are inserted into exported G-code. The R1+ preset includes G29 for firmware bed leveling; change it only if your printer's firmware or leveling setup differs.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(profile.startGcode, { onProfileChange(profile.copy(startGcode = it)) },
                modifier = Modifier.fillMaxWidth(), label = { Text("Machine start G-code") }, minLines = 4)
            OutlinedTextField(profile.nozzlePrepGcode, { onProfileChange(profile.copy(nozzlePrepGcode = it)) },
                modifier = Modifier.fillMaxWidth(), label = { Text("Nozzle purge / wipe G-code (optional)") }, minLines = 3)
            Text(if (profile.firmwareMode == MarlinRoboProfile.FIRMWARE_MODE)
                "The R1+ preset includes a front-edge purge line (X5–80, Y5). Verify that path is over the usable bed surface and clear of clips before printing; adjust it here if your bed/protector differs. No cleaning brush is assumed."
                else "This runs after the start sequence. Only enter moves for a verified clear area or an installed wipe brush. No physical nozzle brush is assumed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(profile.endGcode, { onProfileChange(profile.copy(endGcode = it)) },
                modifier = Modifier.fillMaxWidth(), label = { Text("Machine end G-code") }, minLines = 4)
        }
    }
}

@Composable
private fun PrinterNumberField(label: String, value: Float, onValueChange: (Float) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { next -> text = next; next.toFloatOrNull()?.let(onValueChange) },
        modifier = Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true
    )
}

@Composable
private fun ProfileSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
