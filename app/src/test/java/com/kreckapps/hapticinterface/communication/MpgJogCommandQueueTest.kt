package com.kreckapps.hapticinterface.communication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpgJogCommandQueueTest {
    private class FakeTransport : GrblTransport {
        val commands = mutableListOf<String>()
        val realtime = mutableListOf<Int>()
        override fun isConnected() = true
        override fun sendCommand(command: String): Boolean {
            commands += command
            return true
        }
        override fun sendRealtimeByte(value: Int): Boolean {
            realtime += value
            return true
        }
        override fun sendRealtime(character: Char): Boolean {
            realtime += character.code
            return true
        }
    }

    @Test
    fun sendsOnlyWindowAndRefillsAsAcknowledgementsArrive() {
        val transport = FakeTransport()
        val queue = MpgJogCommandQueue(transport, windowSize = 3)

        repeat(5) { queue.enqueue("\$J=G91 X1 F2500") }

        assertEquals(3, transport.commands.size)
        assertEquals(2, queue.pendingCount)
        assertEquals(3, queue.inFlightCount)

        queue.handleResponse("ok")

        assertEquals(4, transport.commands.size)
        assertEquals(1, queue.pendingCount)
        assertEquals(3, queue.inFlightCount)
    }

    @Test
    fun cancelDropsUnsentCommandsAndSendsRealtimeJogCancel() {
        val transport = FakeTransport()
        val queue = MpgJogCommandQueue(transport, windowSize = 2)

        repeat(4) { queue.enqueue("\$J=G91 X1 F2500") }
        assertTrue(queue.cancel())

        assertEquals(2, transport.commands.size)
        assertEquals(0, queue.pendingCount)
        assertEquals(2, queue.inFlightCount)
        assertEquals(listOf(0x85), transport.realtime)

        queue.handleResponse("ok")
        queue.handleResponse("ok")
        assertEquals(0, queue.inFlightCount)
        assertFalse(queue.cancel())
    }

    @Test
    fun rejectedCommandClearsWaitingQueueAndCancelsJog() {
        val transport = FakeTransport()
        val queue = MpgJogCommandQueue(transport, windowSize = 1)

        repeat(3) { queue.enqueue("\$J=G91 X1 F2500") }
        queue.handleResponse("error:9")

        assertEquals(1, transport.commands.size)
        assertEquals(0, queue.pendingCount)
        assertEquals(listOf(0x85), transport.realtime)
    }
}
