package com.kreckapps.hapticinterface.communication

import java.util.ArrayDeque

/**
 * Single owner of the grblHAL byte stream.
 *
 * Every line command is tagged with its origin before it is written. Because
 * grbl/grblHAL replies to ordinary line commands with untagged "ok"/"error"
 * lines, acknowledgements are routed to the oldest outstanding command.
 * Real-time bytes are deliberately not placed in the acknowledgement queue.
 */
class GrblProtocolEngine(
    private val physicalTransport: GrblTransport,
    private val onDiagnostic: (String) -> Unit = {}
) {
    enum class Source { PENDANT, JOB, CONSOLE }

    private data class PendingCommand(
        val source: Source,
        val command: String
    )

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

    /**
     * Feed each complete line/report from the physical transport here exactly
     * once. Status/modal/capability reports are broadcast; ok/error responses
     * are consumed by the source that owns the oldest pending line command.
     */
    fun onIncoming(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return

        if (trimmed.equals("ok", ignoreCase = true) ||
            trimmed.startsWith("error:", ignoreCase = true)
        ) {
            val owner = synchronized(this) {
                if (pending.isEmpty()) null else pending.removeFirst().source
            }
            if (owner == null) {
                onDiagnostic("Unmatched controller response: $trimmed")
            } else {
                listeners[owner]?.invoke(trimmed)
            }
            return
        }

        val callbacks = synchronized(this) { listeners.values.toList() }
        callbacks.forEach { it(trimmed) }
    }

    /** Clear pending acknowledgements when a physical connection is lost/reset. */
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

            synchronized(this@GrblProtocolEngine) {
                pending.addLast(PendingCommand(source, normalized))
            }

            if (!physicalTransport.sendCommand(normalized)) {
                synchronized(this@GrblProtocolEngine) {
                    val last = pending.lastOrNull()
                    if (last?.source == source && last.command == normalized) {
                        pending.removeLast()
                    } else {
                        // A failed write should be rare; do not leave an
                        // acknowledgement slot that could steal a later reply.
                        pending.removeLastOccurrence(PendingCommand(source, normalized))
                    }
                }
                onDiagnostic("Transport rejected command from $source: $normalized")
                return false
            }
            return true
        }

        override fun sendRealtimeByte(value: Int): Boolean =
            physicalTransport.sendRealtimeByte(value)

        override fun sendRealtime(character: Char): Boolean =
            physicalTransport.sendRealtime(character)
    }
}
