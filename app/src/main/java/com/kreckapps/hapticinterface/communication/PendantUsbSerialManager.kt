package com.kreckapps.hapticinterface.communication

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android USB-host serial transport for CP210x/CH340/CDC adapters.
 *
 * Uses 115200 8-N-1, matching the ESP32 grblHAL UART. The CP210x driver
 * initializes DTR/RTS to their inactive states when opening the port; it does
 * not send a deliberate reset pulse, but a board's auto-reset circuit may
 * still react to USB attachment/opening and must be checked during testing.
 */
class PendantUsbSerialManager(context: Context) : GrblTransport {

    companion object {
        private const val ACTION_USB_PERMISSION =
            "com.kreckapps.hapticinterface.USB_PERMISSION"
        private const val BAUD_RATE = 115200
        private const val READ_TIMEOUT_MS = 100
        private const val WRITE_TIMEOUT_MS = 1000
    }

    interface Listener {
        fun onConnectionStateChanged(
            state: PendantBluetoothManager.ConnectionState,
            message: String
        )
        fun onMessageReceived(message: String)
    }

    var listener: Listener? = null

    private val appContext = context.applicationContext
    private val usbManager =
        appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val writeLock = Any()
    private val reading = AtomicBoolean(false)

    @Volatile private var port: UsbSerialPort? = null
    @Volatile private var connecting = false
    @Volatile private var permissionReceiverRegistered = false

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(
                UsbManager.EXTRA_PERMISSION_GRANTED, false
            )
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }

            unregisterPermissionReceiver()
            if (granted && device != null) {
                executor.execute { openDevice(device) }
            } else {
                connecting = false
                reportState(
                    PendantBluetoothManager.ConnectionState.ERROR,
                    "USB permission was denied."
                )
            }
        }
    }

    private fun reportState(
        state: PendantBluetoothManager.ConnectionState,
        message: String
    ) {
        mainHandler.post { listener?.onConnectionStateChanged(state, message) }
    }

    private fun reportMessage(message: String) {
        mainHandler.post { listener?.onMessageReceived(message) }
    }

    fun connect() {
        if (port != null || connecting) return
        connecting = true
        reportState(
            PendantBluetoothManager.ConnectionState.CONNECTING,
            "Searching for a USB serial controller..."
        )

        executor.execute {
            try {
                val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
                if (drivers.isEmpty()) {
                    throw IOException(
                        "No supported USB serial device found. Check the OTG cable and CP2102 connection."
                    )
                }
                if (drivers.size > 1) {
                    throw IOException(
                        "More than one USB serial device is connected. Disconnect the extras and retry."
                    )
                }

                val device = drivers.first().device
                if (usbManager.hasPermission(device)) {
                    openDevice(device)
                } else {
                    requestPermission(device)
                }
            } catch (e: Exception) {
                connecting = false
                reportState(
                    PendantBluetoothManager.ConnectionState.ERROR,
                    e.message ?: "USB serial connection failed."
                )
            }
        }
    }

    private fun requestPermission(device: android.hardware.usb.UsbDevice) {
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(
                permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(permissionReceiver, filter)
        }
        permissionReceiverRegistered = true

        val permissionIntent = PendingIntent.getBroadcast(
            appContext,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        usbManager.requestPermission(device, permissionIntent)
    }

    private fun unregisterPermissionReceiver() {
        if (permissionReceiverRegistered) {
            try {
                appContext.unregisterReceiver(permissionReceiver)
            } catch (_: IllegalArgumentException) {
            }
            permissionReceiverRegistered = false
        }
    }

    private fun openDevice(device: android.hardware.usb.UsbDevice) {
        var candidate: UsbSerialPort? = null
        var openedConnection: android.hardware.usb.UsbDeviceConnection? = null
        try {
            val driver = UsbSerialProber.getDefaultProber()
                .findAllDrivers(usbManager)
                .firstOrNull { it.device.deviceId == device.deviceId }
                ?: throw IOException("USB serial device is no longer available.")

            val connection = usbManager.openDevice(device)
                ?: throw IOException("Android could not open the USB device.")
            openedConnection = connection

            candidate = driver.ports.firstOrNull()
                ?: throw IOException("The USB serial device has no serial ports.")

            candidate.open(connection)
            candidate.setParameters(
                BAUD_RATE,
                8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE
            )

            port = candidate
            connecting = false
            reading.set(true)
            reportState(
                PendantBluetoothManager.ConnectionState.CONNECTED,
                "Connected over USB serial (115200 baud)."
            )
            readMessages(candidate)
        } catch (e: Exception) {
            try { candidate?.close() } catch (_: IOException) {}
            if (candidate == null) openedConnection?.close()
            connecting = false
            reportState(
                PendantBluetoothManager.ConnectionState.ERROR,
                e.message ?: "Could not open USB serial port."
            )
        } finally {
            if (candidate != null && port === candidate) {
                port = null
                reading.set(false)
                try { candidate?.close() } catch (_: IOException) {}
                reportState(
                    PendantBluetoothManager.ConnectionState.DISCONNECTED,
                    "USB serial disconnected."
                )
            }
        }
    }

    private fun readMessages(activePort: UsbSerialPort) {
        val buffer = StringBuilder()
        var receivingStatus = false
        val bytes = ByteArray(256)

        while (reading.get() && port === activePort) {
            val count = try {
                activePort.read(bytes, READ_TIMEOUT_MS)
            } catch (e: IOException) {
                break
            }
            for (i in 0 until count) {
                val character = (bytes[i].toInt() and 0xff).toChar()
                when {
                    character == '<' -> {
                        buffer.clear()
                        buffer.append(character)
                        receivingStatus = true
                    }
                    receivingStatus -> {
                        buffer.append(character)
                        if (character == '>') {
                            reportMessage(buffer.toString())
                            buffer.clear()
                            receivingStatus = false
                        }
                    }
                    character == '\n' -> {
                        val message = buffer.toString().trim()
                        if (message.isNotEmpty()) reportMessage(message)
                        buffer.clear()
                    }
                    character != '\r' -> buffer.append(character)
                }
            }
        }
    }

    override fun isConnected(): Boolean = port != null && reading.get()

    override fun sendCommand(command: String): Boolean {
        val bytes = (command + "\n").toByteArray(Charsets.UTF_8)
        return write(bytes)
    }

    override fun sendRealtimeByte(value: Int): Boolean {
        if (value !in 0..255) return false
        return write(byteArrayOf(value.toByte()))
    }

    override fun sendRealtime(character: Char): Boolean =
        write(byteArrayOf(character.code.toByte()))

    private fun write(bytes: ByteArray): Boolean {
        return try {
            synchronized(writeLock) {
                val activePort = port ?: return false
                activePort.write(bytes, WRITE_TIMEOUT_MS)
            }
            true
        } catch (_: IOException) {
            false
        }
    }

    fun disconnect() {
        connecting = false
        reading.set(false)
        unregisterPermissionReceiver()
        val oldPort = port
        port = null
        try { oldPort?.close() } catch (_: IOException) {}
        reportState(
            PendantBluetoothManager.ConnectionState.DISCONNECTED,
            "USB serial disconnected."
        )
    }

    fun release() {
        disconnect()
        executor.shutdownNow()
    }
}
