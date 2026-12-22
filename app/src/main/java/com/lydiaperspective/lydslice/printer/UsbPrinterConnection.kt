package com.lydiaperspective.lydslice.printer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.Closeable
import java.nio.charset.Charset
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/** USB serial transport with line-by-line firmware acknowledgement handling. */
class UsbPrinterConnection(context: Context) : Closeable {
    companion object {
        const val ACTION_USB_PERMISSION = "com.lydiaperspective.lydslice.USB_PERMISSION"
        private const val READ_TIMEOUT_MS = 250
        private const val WRITE_TIMEOUT_MS = 2_000
        private const val COMMAND_TIMEOUT_MS = 20_000L
        private const val PORT_STARTUP_SETTLE_MS = 2_500L
        private const val FIRMWARE_HANDSHAKE_TIMEOUT_MS = 15_000L
    }

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val preferences = appContext.getSharedPreferences("usb_printer_connection", Context.MODE_PRIVATE)

    private fun baudPreferenceKey(device: UsbDevice): String =
        "baud_${device.vendorId}_${device.productId}_${device.deviceName}"

    fun savedBaudRate(device: UsbDevice): Int? =
        preferences.getInt(baudPreferenceKey(device), 0).takeIf { it > 0 }

    private fun baudCandidates(device: UsbDevice, preferred: Int): List<Int> {
        val saved = savedBaudRate(device)
        // Always honor the rate entered in the connection screen first.
        return listOfNotNull(preferred.takeIf { it > 0 }, saved, 250000, 115200, 57600, 38400, 19200, 9600, 230400)
            .distinct()
    }
    private val readerExecutor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    private val commandMutex = Mutex()
    private val incoming = Channel<String>(Channel.UNLIMITED)

    @Volatile private var port: UsbSerialPort? = null
    @Volatile private var usbConnection: UsbDeviceConnection? = null
    @Volatile var connectedDeviceName: String? = null
        private set

    val log = MutableStateFlow<List<String>>(emptyList())
    val lastTemperature = MutableStateFlow<String?>(null)

    fun availableDevices(): List<UsbDevice> =
        UsbSerialProber.getDefaultProber().findAllDrivers(usbManager).map { it.device }

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    fun requestPermission(device: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val permissionIntent = PendingIntent.getBroadcast(appContext, device.deviceId, intent, flags)
        usbManager.requestPermission(device, permissionIntent)
    }

    /**
     * Verifies the user-entered serial rate first; optionally tries common rates with a read-only M115 handshake.
     * The selected rate is persisted only after a complete firmware acknowledgement.
     */
    suspend fun connect(device: UsbDevice, preferredBaudRate: Int, autoDetect: Boolean = true): Int = withContext(Dispatchers.IO) {
        check(!UsbPrinterRuntime.isCalibrating.value) { "Bed alignment is running." }
        check(usbManager.hasPermission(device)) {
            "Android USB permission has not been granted. Approve the USB prompt and tap Connect again."
        }
        disconnect()
        val driver = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
            .firstOrNull { it.device.deviceId == device.deviceId }
            ?: error("No supported USB serial driver was found for this device.")
        val candidates = if (autoDetect) baudCandidates(device, preferredBaudRate) else listOf(preferredBaudRate)
        var lastFailure: Exception? = null

        for (baud in candidates) {
            var connection: UsbDeviceConnection? = null
            var serial: UsbSerialPort? = null
            try {
                connection = usbManager.openDevice(device)
                    ?: error("Android could not open the USB device.")
                serial = driver.ports.firstOrNull()
                    ?: error("The USB adapter did not expose a serial port.")
                serial.open(connection)
                serial.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)

                while (incoming.tryReceive().isSuccess) { }
                usbConnection = connection
                port = serial
                connectedDeviceName = "USB " + device.vendorId.toString(16) + ":" + device.productId.toString(16)
                running.set(true)
                startReader(serial)

                // Some printer controllers reset or take several seconds to initialize
                // their serial interface after USB opens. Allow the port to settle before
                // sending the firmware-identification handshake.
                appendLog("USB port opened at " + baud + " baud; waiting for printer serial interface…")
                kotlinx.coroutines.delay(PORT_STARTUP_SETTLE_MS)
                if (autoDetect) {
                    appendLog("Testing baud rate " + baud + " with M115 (up to 15 seconds)…")
                    sendCommand("M115", FIRMWARE_HANDSHAKE_TIMEOUT_MS)
                } else {
                    // In manual mode, keep this exact baud rate open and continue
                    // checking for the printer indefinitely. Do not fall through to
                    // another rate just because the controller is slow to respond.
                    var attempt = 0
                    while (true) {
                        check(running.get()) {
                            "The USB serial connection was lost while waiting for the printer."
                        }
                        attempt++
                        appendLog(
                            "Waiting for printer response at " + baud +
                                " baud (attempt " + attempt + ")…"
                        )
                        try {
                            sendCommand("M115", FIRMWARE_HANDSHAKE_TIMEOUT_MS)
                            break
                        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                            check(running.get()) {
                                "The USB serial connection was lost while waiting for the printer."
                            }
                            appendLog("No response yet; keeping the connection open and trying again.")
                            kotlinx.coroutines.delay(1_000L)
                        }
                    }
                }

                preferences.edit().putInt(baudPreferenceKey(device), baud).apply()
                UsbPrinterRuntime.isConnected.value = true
                appendLog("Connected and verified at " + baud + " baud.")
                return@withContext baud
            } catch (failure: Exception) {
                lastFailure = failure
                appendLog(baud.toString() + " baud did not respond: " + (failure.message ?: "no firmware reply"))
                running.set(false)
                runCatching { serial?.close() }
                runCatching { connection?.close() }
                if (port === serial) port = null
                if (usbConnection === connection) usbConnection = null
                connectedDeviceName = null
                UsbPrinterRuntime.isConnected.value = false
                kotlinx.coroutines.delay(300)
                while (incoming.tryReceive().isSuccess) { }
            }
        }

        error(
            "Could not establish printer communication at any tested baud rate (" +
                candidates.joinToString() + "). Last error: " +
                (lastFailure?.message ?: "no response from printer") +
                ". Check the USB cable/OTG adapter and close OctoPrint or any other host controlling the printer."
        )
    }

    private fun startReader(serial: UsbSerialPort) {
        readerExecutor.execute {
            val buffer = ByteArray(4096)
            val lineBuffer = StringBuilder()
            while (running.get()) {
                try {
                    val count = serial.read(buffer, READ_TIMEOUT_MS)
                    if (count <= 0) continue
                    for (index in 0 until count) {
                        val character = (buffer[index].toInt() and 0xff).toChar()
                        if (character == '\n' || character == '\r') {
                            val line = lineBuffer.toString().trim()
                            lineBuffer.setLength(0)
                            if (line.isNotEmpty()) {
                                appendLog("← " + line)
                                if (line.contains("T:", true) || line.contains("B:", true)) {
                                    lastTemperature.value = line
                                }
                                incoming.trySend(line)
                            }
                        } else if (!character.isISOControl() || character == '\t') {
                            if (lineBuffer.length < 4096) lineBuffer.append(character)
                        }
                    }
                } catch (failure: Exception) {
                    if (running.get()) appendLog("USB read error: " + (failure.message ?: "connection lost"))
                    running.set(false)
                    UsbPrinterRuntime.isConnected.value = false
                    break
                }
            }
        }
    }

    private fun appendLog(message: String) {
        log.value = (log.value + message).takeLast(150)
    }

    private fun timeoutForCommand(command: String): Long = when (command.trim().substringBefore(' ').uppercase()) {
        "M109", "M190" -> 15 * 60 * 1_000L
        "G28", "G29" -> 5 * 60 * 1_000L
        "M400" -> 2 * 60 * 1_000L
        else -> COMMAND_TIMEOUT_MS
    }

    suspend fun sendCommand(command: String, timeoutMs: Long = timeoutForCommand(command)): List<String> {
        check(!UsbPrinterRuntime.isCalibrating.value) { "Bed alignment owns the USB connection." }
        return commandMutex.withLock {
            check(!UsbPrinterRuntime.isCalibrating.value) { "Bed alignment owns the USB connection." }
            exchange(command, timeoutMs)
        }
    }

    /** Hold the transport for an entire calibration sequence; no polling,
     * printing, or manual commands can be interleaved between its steps. */
    internal suspend fun <T> withCalibrationCommands(
        block: suspend (suspend (String) -> List<String>) -> T
    ): T = commandMutex.withLock {
        check(UsbPrinterRuntime.isCalibrating.value && !UsbPrinterRuntime.isPrinting.value)
        block { command -> exchange(command, timeoutForCommand(command)) }
    }

    private suspend fun exchange(command: String, timeoutMs: Long): List<String> =
        withContext(Dispatchers.IO) {
            val serial = port ?: error("Printer is not connected.")
            check(running.get()) { "USB serial connection is not active." }
            val clean = command.trim()
            require(clean.isNotEmpty() && !clean.contains('\n') && !clean.contains('\r')) {
                "Expected exactly one G-code command."
            }
            while (incoming.tryReceive().isSuccess) { }
            appendLog("→ " + clean)
            serial.write((clean + "\n").toByteArray(Charset.forName("US-ASCII")), WRITE_TIMEOUT_MS)
            val replies = mutableListOf<String>()
            withTimeout(timeoutMs) {
                while (true) {
                    val reply = withTimeoutOrNull(1_000L) { incoming.receive() }
                    if (reply == null) {
                        check(running.get()) { "USB connection was lost while waiting for the printer." }
                        continue
                    }
                    replies += reply
                    if (reply.startsWith("Resend:", true) ||
                        reply.startsWith("Error:", true) || reply.startsWith("!!") ||
                        reply.startsWith("echo:Unknown command", true)
                    ) error("Printer reported: " + reply)
                    if (Pattern.matches("(?i)^ok(?:\\s.*)?$", reply)) break
                }
            }
            replies
        }

    suspend fun queryFirmware(): List<String> = sendCommand("M115")
    suspend fun queryTemperature(): List<String> = sendCommand("M105", 10_000L)

    suspend fun streamGcode(
        file: File,
        paused: StateFlow<Boolean>,
        startAfterCommands: Int = 0,
        recoveryState: GCodeStateSnapshot? = null,
        onProgress: (Int, Int, GCodeStateSnapshot) -> Unit
    ) = withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0L) { "Select a non-empty G-code file." }
        val total = BufferedReader(FileReader(file)).useLines { lines ->
            lines.count { normalizeLine(it) != null }
        }
        require(total > 0) { "The selected file contains no G-code commands." }
        require(startAfterCommands in 0 until total) {
            "Resume command must be between 0 and ${total - 1}; select a lower command number."
        }
        val layerMarker = Regex("^\\s*;\\s*(?:LAYER_CHANGE|LAYER\\s*:\\s*\\d+)", RegexOption.IGNORE_CASE)
        val totalLayers = BufferedReader(FileReader(file)).useLines { lines ->
            lines.count { layerMarker.containsMatchIn(it) }
        }
        UsbPrinterRuntime.currentLayer.value = 0
        UsbPrinterRuntime.totalLayers.value = totalLayers
        var completed = 0
        var commandIndex = 0
        var pauseDrained = false
        val stateTracker = GCodeStateTracker()
        var absoluteExtrusion = true
        var lastAbsoluteE: Double? = null
        // Reconstruct only the G-code modal modes and absolute E coordinate from the skipped prefix.
        if (startAfterCommands > 0) {
            BufferedReader(FileReader(file)).use { prefix ->
                while (commandIndex < startAfterCommands) {
                    val raw = prefix.readLine() ?: break
                    val command = normalizeLine(raw) ?: continue
                    commandIndex++
                    when (command.substringBefore(' ').uppercase()) {
                        "G90" -> sendCommand("G90")
                        "G91" -> sendCommand("G91")
                        "M82" -> { absoluteExtrusion = true; sendCommand("M82") }
                        "M83" -> { absoluteExtrusion = false; sendCommand("M83") }
                    }
                    if (absoluteExtrusion && (command.startsWith("G0", true) ||
                            command.startsWith("G1", true) || command.startsWith("G92", true))) {
                        Regex("E([-+]?[0-9]*\\.?[0-9]+)", RegexOption.IGNORE_CASE)
                            .find(command)?.groupValues?.get(1)?.toDoubleOrNull()?.let { lastAbsoluteE = it }
                    }
                }
            }
            if (absoluteExtrusion && lastAbsoluteE != null) {
                sendCommand("G92 E" + lastAbsoluteE.toString())
            }
            // Restore non-motion modal state from the last acknowledged checkpoint.
            // XYZ is deliberately not moved or redefined: the user must verify the
            // physical nozzle/bed state before continuing an interrupted print.
            recoveryState?.takeIf { it.acknowledgedCommand == startAfterCommands }?.let { saved ->
                sendCommand(if (saved.unitsInMillimeters) "G21" else "G20")
                sendCommand(if (saved.absoluteAxes) "G90" else "G91")
                sendCommand(if (saved.absoluteExtrusion) "M82" else "M83")
                if (saved.activeTool in 0..5) sendCommand("T${saved.activeTool}")
                saved.e?.let { sendCommand("G92 E$it") }
                saved.hotendTarget?.let { sendCommand("M104 S$it") }
                saved.bedTarget?.let { sendCommand("M140 S$it") }
                saved.fanSpeed?.let { if (it <= 0) sendCommand("M107") else sendCommand("M106 S$it") }
                saved.speedFactor?.let { sendCommand("M220 S$it") }
                saved.flowFactor?.let { sendCommand("M221 S$it") }
            }
        }
        UsbPrinterRuntime.currentLayer.value = 0
        commandIndex = 0
        BufferedReader(FileReader(file)).use { reader ->
            while (true) {
                val raw = reader.readLine() ?: break
                if (layerMarker.containsMatchIn(raw)) {
                    UsbPrinterRuntime.currentLayer.value =
                        (UsbPrinterRuntime.currentLayer.value + 1).coerceAtMost(totalLayers)
                    stateTracker.accept(raw, commandIndex)
                }
                val command = normalizeLine(raw) ?: continue
                commandIndex++
                if (commandIndex <= startAfterCommands) {
                    stateTracker.accept(raw, commandIndex)
                    continue
                }
                if (paused.value && !pauseDrained) {
                    sendCommand("M400")
                    pauseDrained = true
                }
                paused.first { !it }
                pauseDrained = false
                sendCommand(command)
                completed++
                val snapshot = stateTracker.accept(raw, commandIndex)
                onProgress(commandIndex, total, snapshot)
            }
        }
    }

    private fun normalizeLine(raw: String): String? {
        val command = raw.substringBefore(';').trim()
        if (command.isEmpty() || command.startsWith('(') || command == "%") return null
        return command
    }

    suspend fun requestSafeHeaterShutdown() {
        runCatching { sendCommand("M104 S0", 5_000L) }
        runCatching { sendCommand("M140 S0", 5_000L) }
        runCatching { sendCommand("M107", 5_000L) }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        check(!UsbPrinterRuntime.isCalibrating.value) { "Bed alignment is running." }
        disconnectPort()
    }

    /** A failed/timeout command can leave an outstanding stale acknowledgement.
     * Invalidate the connection rather than treating later replies as safe. */
    internal suspend fun invalidateCalibrationConnection() = withContext(Dispatchers.IO) {
        disconnectPort()
    }

    private fun disconnectPort() {
        running.set(false)
        runCatching { port?.close() }
        runCatching { usbConnection?.close() }
        port = null
        usbConnection = null
        connectedDeviceName = null
        UsbPrinterRuntime.isConnected.value = false
        appendLog("Disconnected.")
    }

    override fun close() {
        running.set(false)
        runCatching { port?.close() }
        runCatching { usbConnection?.close() }
        port = null
        usbConnection = null
        readerExecutor.shutdownNow()
    }
}
