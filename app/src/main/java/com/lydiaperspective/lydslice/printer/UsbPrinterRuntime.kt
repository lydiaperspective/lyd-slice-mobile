package com.lydiaperspective.lydslice.printer

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Process-wide USB session shared by the Print UI and its foreground print service.
 * The screen must not close this connection when it leaves composition.
 */
object UsbPrinterRuntime {
    @Volatile private var instance: UsbPrinterConnection? = null

    fun connection(context: Context): UsbPrinterConnection =
        instance ?: synchronized(this) {
            instance ?: UsbPrinterConnection(context.applicationContext).also { instance = it }
        }

    val isConnected = MutableStateFlow(false)
    val isPrinting = MutableStateFlow(false)
    val isPaused = MutableStateFlow(false)
    val progress = MutableStateFlow(0f)
    val message = MutableStateFlow("No print transfer running")
    val error = MutableStateFlow<String?>(null)
    val pauseState = MutableStateFlow(false)
    val currentLayer = MutableStateFlow(0)
    val totalLayers = MutableStateFlow(0)
    val estimatedPrintTimeSeconds = MutableStateFlow<Long?>(null)
    val printStartedAtElapsedRealtime = MutableStateFlow<Long?>(null)
    val acknowledgedCommands = MutableStateFlow(0)
    val totalCommands = MutableStateFlow(0)
    val resumeAvailable = MutableStateFlow(false)
    val resumeGcodeFingerprint = MutableStateFlow<String?>(null)
    val recoveryState = MutableStateFlow<GCodeStateSnapshot?>(null)
}
