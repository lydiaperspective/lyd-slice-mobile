package com.lydiaperspective.lydslice.printer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.lydiaperspective.lydslice.MainActivity
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class UsbPrintService : Service() {
    companion object {
        const val ACTION_START = "com.lydiaperspective.lydslice.action.START_USB_PRINT"
        const val ACTION_PAUSE = "com.lydiaperspective.lydslice.action.PAUSE_USB_PRINT"
        const val ACTION_RESUME = "com.lydiaperspective.lydslice.action.RESUME_USB_PRINT"
        const val ACTION_STOP = "com.lydiaperspective.lydslice.action.STOP_USB_PRINT"
        const val EXTRA_GCODE_PATH = "gcode_path"
        const val EXTRA_START_AFTER_COMMANDS = "start_after_commands"
        private const val CHANNEL_ID = "usb_printing"
        private const val NOTIFICATION_ID = 4107
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var printJob: Job? = null
    private var temperatureJob: Job? = null
    @Volatile private var stopping = false
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var connection: UsbPrinterConnection

    override fun onCreate() {
        super.onCreate()
        connection = UsbPrinterRuntime.connection(this)
        val saved = getSharedPreferences("usb_print_recovery", MODE_PRIVATE)
        UsbPrinterRuntime.acknowledgedCommands.value = saved.getInt("acknowledged", 0)
        UsbPrinterRuntime.totalCommands.value = saved.getInt("total", 0)
        UsbPrinterRuntime.resumeAvailable.value = saved.getBoolean("available", false)
        UsbPrinterRuntime.resumeGcodeFingerprint.value = saved.getString("fingerprint", null)
        UsbPrinterRuntime.recoveryState.value = GCodeStateSnapshot.fromJson(saved.getString("state", null))
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val path = intent.getStringExtra(EXTRA_GCODE_PATH)
                if (path.isNullOrBlank()) {
                    UsbPrinterRuntime.error.value = "No G-code file was provided to the print service."
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val startAfter = intent.getIntExtra(EXTRA_START_AFTER_COMMANDS, 0).coerceAtLeast(0)
                startAsForeground()
                if (printJob?.isActive != true) startPrint(File(path), startAfter, startId)
            }
            ACTION_PAUSE -> {
                UsbPrinterRuntime.pauseState.value = true
                UsbPrinterRuntime.isPaused.value = true
                UsbPrinterRuntime.message.value = "Pausing after the current acknowledged command…"
                updateNotification()
            }
            ACTION_RESUME -> {
                UsbPrinterRuntime.pauseState.value = false
                UsbPrinterRuntime.isPaused.value = false
                UsbPrinterRuntime.message.value = "Resuming G-code transfer…"
                updateNotification()
            }
            ACTION_STOP -> if (UsbPrinterRuntime.isPrinting.value) stopPrint(startId) else stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        acquireWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LydSlice:UsbPrint")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun startPrint(file: File, startAfterCommands: Int, startId: Int) {
        if (!UsbPrinterRuntime.tryBeginPrint()) {
            UsbPrinterRuntime.error.value = "Printer is disconnected or busy with bed alignment."
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return
        }
        UsbPrinterRuntime.error.value = null
        UsbPrinterRuntime.isPaused.value = false
        UsbPrinterRuntime.pauseState.value = false
        UsbPrinterRuntime.progress.value = 0f
        UsbPrinterRuntime.acknowledgedCommands.value = startAfterCommands
        UsbPrinterRuntime.resumeAvailable.value = startAfterCommands > 0
        UsbPrinterRuntime.resumeGcodeFingerprint.value = sha256(file)
        if (startAfterCommands == 0) UsbPrinterRuntime.recoveryState.value = GCodeStateSnapshot()
        UsbPrinterRuntime.totalCommands.value = runCatching {
            file.useLines { lines -> lines.count { line ->
                val command = line.substringBefore(';').trim()
                command.isNotEmpty() && !command.startsWith('(') && command != "%"
            } }
        }.getOrDefault(0)
        saveRecoveryCheckpoint()
        UsbPrinterRuntime.currentLayer.value = 0
        UsbPrinterRuntime.totalLayers.value = 0
        UsbPrinterRuntime.estimatedPrintTimeSeconds.value = readEstimatedPrintSeconds(file)
        UsbPrinterRuntime.printStartedAtElapsedRealtime.value = SystemClock.elapsedRealtime()
        UsbPrinterRuntime.message.value = "Sending G-code…"
        updateNotification()
        temperatureJob?.cancel()
        temperatureJob = serviceScope.launch {
            while (UsbPrinterRuntime.isPrinting.value) {
                runCatching { connection.queryTemperature() }
                kotlinx.coroutines.delay(15_000L)
            }
        }
        printJob = serviceScope.launch {
            try {
                connection.streamGcode(
                    file, UsbPrinterRuntime.pauseState, startAfterCommands, UsbPrinterRuntime.recoveryState.value
                ) { done, total, snapshot ->
                    UsbPrinterRuntime.recoveryState.value = snapshot
                    UsbPrinterRuntime.acknowledgedCommands.value = done
                    UsbPrinterRuntime.totalCommands.value = total
                    UsbPrinterRuntime.resumeAvailable.value = done > 0 && done < total
                    UsbPrinterRuntime.progress.value = done.toFloat() / total.coerceAtLeast(1)
                    UsbPrinterRuntime.message.value = "Sent $done of $total commands"
                    // Persist frequently enough that a cable reset or process death loses very little state.
                    if (done % 10 == 0) saveRecoveryCheckpoint()
                    updateNotification()
                }
                UsbPrinterRuntime.progress.value = 1f
                UsbPrinterRuntime.resumeAvailable.value = false
                UsbPrinterRuntime.message.value = "G-code transfer complete"
                saveRecoveryCheckpoint()
            } catch (cancelled: CancellationException) {
                UsbPrinterRuntime.message.value = "Transfer cancelled"
                throw cancelled
            } catch (failure: Exception) {
                UsbPrinterRuntime.error.value = failure.message ?: "G-code transfer failed."
                UsbPrinterRuntime.message.value = "Transfer stopped at acknowledged command ${UsbPrinterRuntime.acknowledgedCommands.value}"
                UsbPrinterRuntime.resumeAvailable.value =
                    UsbPrinterRuntime.acknowledgedCommands.value > 0 &&
                        UsbPrinterRuntime.acknowledgedCommands.value < UsbPrinterRuntime.totalCommands.value
                saveRecoveryCheckpoint()
            } finally {
                temperatureJob?.cancel()
                temperatureJob = null
                if (!stopping) finishPrint(startId)
            }
        }
    }

    private fun sha256(file: File): String {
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

    private fun saveRecoveryCheckpoint() {
        getSharedPreferences("usb_print_recovery", MODE_PRIVATE).edit()
            .putInt("acknowledged", UsbPrinterRuntime.acknowledgedCommands.value)
            .putInt("total", UsbPrinterRuntime.totalCommands.value)
            .putBoolean("available", UsbPrinterRuntime.resumeAvailable.value)
            .putString("fingerprint", UsbPrinterRuntime.resumeGcodeFingerprint.value)
            .putString("state", UsbPrinterRuntime.recoveryState.value?.toJson())
            .commit()
    }

    private fun stopPrint(startId: Int) {
        UsbPrinterRuntime.message.value = "Stopping transfer and requesting heater shutdown…"
        UsbPrinterRuntime.pauseState.value = false
        stopping = true
        printJob?.cancel()
        printJob = serviceScope.launch {
            connection.requestSafeHeaterShutdown()
            UsbPrinterRuntime.message.value = "Transfer stopped; heater-off requests sent"
            finishPrint(startId)
        }
    }

    private fun finishPrint(startId: Int) {
        stopping = false
        UsbPrinterRuntime.isPrinting.value = false
        UsbPrinterRuntime.printStartedAtElapsedRealtime.value = null
        UsbPrinterRuntime.isPaused.value = false
        UsbPrinterRuntime.pauseState.value = false
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }


    private fun readEstimatedPrintSeconds(file: File): Long? {
        val header = runCatching {
            file.useLines { lines ->
                lines.firstOrNull { it.contains("estimated printing time", ignoreCase = true) }
            }
        }.getOrNull() ?: return null
        val value = header.substringAfter('=').trim()
        val match = Regex("(?:(\\d+)h)?\\s*(?:(\\d+)m)?\\s*(?:(\\d+)s)?")
            .matchEntire(value) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: 0L
        val minutes = match.groupValues[2].toLongOrNull() ?: 0L
        val seconds = match.groupValues[3].toLongOrNull() ?: 0L
        return (hours * 3600 + minutes * 60 + seconds).takeIf { it > 0L }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "USB printing", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps an active USB printer job running and shows its progress."
                setShowBadge(false)
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, UsbPrintService::class.java).setAction(action)
        return PendingIntent.getService(
            this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val paused = UsbPrinterRuntime.isPaused.value
        val progress = (UsbPrinterRuntime.progress.value * 100).toInt().coerceIn(0, 100)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Lyd Slice · USB print")
            .setContentText(UsbPrinterRuntime.message.value)
            .setContentIntent(openApp)
            .setOngoing(UsbPrinterRuntime.isPrinting.value)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, progress, false)
        if (UsbPrinterRuntime.isPrinting.value) {
            builder.addAction(
                if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                if (paused) "Resume" else "Pause",
                serviceAction(if (paused) ACTION_RESUME else ACTION_PAUSE, 1)
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", serviceAction(ACTION_STOP, 2))
        }
        return builder.build()
    }

    private fun updateNotification() {
        if (UsbPrinterRuntime.isPrinting.value) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
