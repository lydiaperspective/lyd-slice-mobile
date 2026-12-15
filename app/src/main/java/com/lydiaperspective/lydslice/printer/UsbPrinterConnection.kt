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
    }

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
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

    suspend fun connect(device: UsbDevice, baudRate: Int) = withContext(Dispatchers.IO) {
        check(usbManager.hasPermission(device)) {
            "Android USB permission has not been granted. Approve the USB prompt and tap Connect again."
        }
        disconnect()
        val driver = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
            .firstOrNull { it.device.deviceId == device.deviceId }
            ?: error("No supported USB serial driver was found for this device.")
        val connection = usbManager.openDevice(device)
            ?: error("Android could not open the USB device.")
        try {
            val serial = driver.ports.firstOrNull()
                ?: error("The USB adapter did not expose a serial port.")
            serial.open(connection)
            serial.setParameters(baudRate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            usbConnection = connection
            port = serial
            connectedDeviceName = "USB " + device.vendorId.toString(16) + ":" + device.productId.toString(16)
            UsbPrinterRuntime.isConnected.value = true
            running.set(true)
            startReader(serial)
            appendLog("Connected at " + baudRate + " baud.")
        } catch (failure: Exception) {
            runCatching { connection.close() }
            throw failure
        }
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
        "G28", "G29" -> 3 * 60 * 1_000L
        "M400" -> 2 * 60 * 1_000L
        else -> COMMAND_TIMEOUT_MS
    }

    suspend fun sendCommand(command: String, timeoutMs: Long = timeoutForCommand(command)): List<String> =
        commandMutex.withLock {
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
                        val reply = incoming.receive()
                        replies += reply
                        if (reply.startsWith("Resend:", true) ||
                            reply.startsWith("Error:", true) || reply.startsWith("!!")
                        ) error("Printer reported: " + reply)
                        if (Pattern.matches("(?i)^ok(?:\\s.*)?$", reply)) break
                    }
                }
                replies
            }
        }

    suspend fun queryFirmware(): List<String> = sendCommand("M115")
    suspend fun queryTemperature(): List<String> = sendCommand("M105", 10_000L)

    suspend fun streamGcode(
        file: File,
        paused: StateFlow<Boolean>,
        onProgress: (Int, Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0L) { "Select a non-empty G-code file." }
        val total = BufferedReader(FileReader(file)).useLines { lines ->
            lines.count { normalizeLine(it) != null }
        }
        require(total > 0) { "The selected file contains no G-code commands." }
        var completed = 0
        var pauseDrained = false
        BufferedReader(FileReader(file)).use { reader ->
            while (true) {
                val raw = reader.readLine() ?: break
                val command = normalizeLine(raw) ?: continue
                if (paused.value && !pauseDrained) {
                    sendCommand("M400")
                    pauseDrained = true
                }
                paused.first { !it }
                pauseDrained = false
                sendCommand(command)
                completed++
                onProgress(completed, total)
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
