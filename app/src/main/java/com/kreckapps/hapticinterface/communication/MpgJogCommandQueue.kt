package com.kreckapps.hapticinterface.communication

import java.util.ArrayDeque

/**
 * Independent acknowledgement-driven queue for the MPG test mode.
 *
 * Commands remain 1 mm (or equivalent display-unit) incremental jogs.
 * A small window is kept in flight so grblHAL can plan consecutive moves
 * without the app flooding the controller's receive buffer.
 */
class MpgJogCommandQueue(
    private val transport: GrblTransport,
    private val windowSize: Int = DEFAULT_WINDOW_SIZE,
    private val onMessage: (String) -> Unit = {},
    private val onTrace: (String) -> Unit = {}
) {
    companion object {
        const val DEFAULT_WINDOW_SIZE = 4
        private const val JOG_CANCEL = 0x85
    }

    private val waiting = ArrayDeque<String>()
    private val sentAtNanos = ArrayDeque<Long>()
    private var inFlight = 0

    val pendingCount: Int get() = waiting.size
    val inFlightCount: Int get() = inFlight

    fun enqueue(command: String) {
        if (command.isBlank() || command.contains('\n') || command.contains('\r')) return
        waiting.addLast(command)
        onTrace("ENQUEUE t=${nowMs()}ms pending=${waiting.size} inFlight=$inFlight command=$command")
        pump()
    }

    /** Returns true when a queued MPG session was cancelled and byte 0x85 sent. */
    fun cancel(): Boolean {
        val hadWork = waiting.isNotEmpty() || inFlight > 0
        waiting.clear()
        if (!hadWork) return false
        if (transport.sendRealtimeByte(JOG_CANCEL)) {
            onMessage("Queued MPG jog cancelled.")
        } else {
            onMessage("Could not send queued MPG jog cancel.")
        }
        return true
    }

    fun handleResponse(response: String) {
        if (inFlight == 0) return
        inFlight--
        val sentAt = if (sentAtNanos.isEmpty()) null else sentAtNanos.removeFirst()
        val latency = sentAt?.let { (System.nanoTime() - it) / 1_000_000.0 }
        onTrace("ACK t=${nowMs()}ms latencyMs=${latency?.let { "%.2f".format(java.util.Locale.US, it) } ?: "?"} response=$response pending=${waiting.size} inFlight=$inFlight")
        if (response.startsWith("error:", ignoreCase = true)) {
            waiting.clear()
            onMessage("Controller rejected an MPG jog command: $response")
            // Stop any portion of the queued jog that the controller accepted.
            transport.sendRealtimeByte(JOG_CANCEL)
            return
        }
        pump()
    }

    fun reset() {
        waiting.clear()
        sentAtNanos.clear()
        inFlight = 0
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    private fun pump() {
        while (inFlight < windowSize && waiting.isNotEmpty()) {
            val command = waiting.removeFirst()
            if (!transport.sendCommand(command)) {
                waiting.clear()
                onMessage("Failed to transmit queued MPG jog command.")
                return
            }
            inFlight++
            val sentAt = System.nanoTime()
            sentAtNanos.addLast(sentAt)
            onTrace("TX t=${nowMs()}ms pending=${waiting.size} inFlight=$inFlight command=$command")
        }
    }
}
