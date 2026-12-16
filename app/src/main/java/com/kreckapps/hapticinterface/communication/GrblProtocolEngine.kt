package com.kreckapps.hapticinterface.communication

import java.util.ArrayDeque

/**
 * Single owner of the grblHAL byte stream. Ordinary line-command replies are
 * untagged, so FIFO ownership is the only reliable way to route ok/error.
 */
class GrblProtocolEngine(
    private val physicalTransport: GrblTransport,
    private val onDiagnostic: (String) -> Unit = {},
    private val onTraffic: (String) -> Unit = {}
) {
    enum class Source { PENDANT, JOB, MPG, CONSOLE }

    private data class PendingCommand(val source: Source, val command: String)

    private val pending = ArrayDeque<PendingCommand>()
    private val listeners = mutableMapOf<Source, (String) -> Unit>()
    private val endpoints = Source.values().associateWith { Endpoint(it) }

    @Synchronized
    fun endpoint(source: Source): GrblTransport = endpoints.getValue(source)

    @Synchronized
    fun setListener(source: Source, listener: ((String) -> Unit)?) {
        if (listener == null) listeners.remove(source) else listeners[source] = listener
    }

    fun isConnected(): Boolean = physicalTransport.isConnected()

    /** Feed every complete controller message here exactly once. */
    fun onIncoming(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return

        if (trimmed.equals("ok", ignoreCase = true) ||
            trimmed.startsWith("error:", ignoreCase = true)
        ) {
            val routed = synchronized(this) {
                if (pending.isEmpty()) null
                else {
                    val command = pending.removeFirst()
                    command to listeners[command.source]
                }
            }
            val source = routed?.first?.source?.name ?: "UNMATCHED"
            onTraffic("← [$source] $trimmed")
            val callback = routed?.second
            if (callback == null) {
                onDiagnostic("Unmatched controller response: $trimmed")
            } else {
                callback(trimmed)
            }
            return
        }

        onTraffic("← $trimmed")
        val callbacks = synchronized(this) { listeners.values.toList() }
        callbacks.forEach { it(trimmed) }
    }

    @Synchronized
    fun reset(reason: String = "Connection reset") {
        val abandoned = pending.size
        pending.clear()
        if (abandoned > 0) {
            onDiagnostic("$reason: discarded $abandoned outstanding command acknowledgement(s).")
        }
    }

    @Synchronized
    fun pendingCommandCount(): Int = pending.size

    private inner class Endpoint(private val source: Source) : GrblTransport {
        override fun isConnected(): Boolean = physicalTransport.isConnected()

        override fun sendCommand(command: String): Boolean {
            val normalized = command.trimEnd('\r', '\n')
            if (normalized.isEmpty() || normalized.contains('\n') || normalized.contains('\r')) {
                onDiagnostic("Rejected invalid multi-line command from $source.")
                return false
            }

            // Keep queue insertion and the physical write in the same critical
            // section so concurrent senders cannot reorder the FIFO.
            synchronized(this@GrblProtocolEngine) {
                pending.addLast(PendingCommand(source, normalized))
                if (!physicalTransport.sendCommand(normalized)) {
                    pending.removeLastOccurrence(PendingCommand(source, normalized))
                    onDiagnostic("Transport rejected command from $source: $normalized")
                    return false
                }
            }
            onTraffic("→ [${source.name}] $normalized")
            return true
        }

        override fun sendRealtimeByte(value: Int): Boolean {
            val sent = physicalTransport.sendRealtimeByte(value)
            if (sent) {
                onTraffic("→ [${source.name}] <RT 0x${value.toString(16).uppercase().padStart(2, '0')}>")
            }
            return sent
        }

        override fun sendRealtime(character: Char): Boolean {
            val sent = physicalTransport.sendRealtime(character)
            if (sent) {
                val rendered = if (character.isISOControl()) {
                    "0x${character.code.toString(16).uppercase()}"
                } else character.toString()
                onTraffic("→ [${source.name}] <RT $rendered>")
            }
            return sent
        }
    }
}
