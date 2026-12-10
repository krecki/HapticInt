package com.kreckapps.hapticinterface.communication

/**
 * Byte-stream transport contract shared by Bluetooth SPP and future USB
 * serial implementations. The grblHAL protocol layer must not care which
 * physical link is active.
 */
interface GrblTransport {
    fun isConnected(): Boolean
    fun sendCommand(command: String): Boolean
    fun sendRealtimeByte(value: Int): Boolean
    fun sendRealtime(character: Char): Boolean
}
