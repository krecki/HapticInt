package com.kreckapps.hapticinterface.communication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrblProtocolEngineTest {

    private class FakeTransport : GrblTransport {
        val commands = mutableListOf<String>()
        val realtime = mutableListOf<Int>()
        var connected = true

        override fun isConnected() = connected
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
    fun acknowledgementsReturnToTheCommandOwnerInFifoOrder() {
        val physical = FakeTransport()
        val engine = GrblProtocolEngine(physical)
        val pendantReplies = mutableListOf<String>()
        val jobReplies = mutableListOf<String>()
        engine.setListener(GrblProtocolEngine.Source.PENDANT) { pendantReplies += it }
        engine.setListener(GrblProtocolEngine.Source.JOB) { jobReplies += it }

        engine.endpoint(GrblProtocolEngine.Source.PENDANT).sendCommand("\$G")
        engine.endpoint(GrblProtocolEngine.Source.JOB).sendCommand("G1 X1 F100")

        engine.onIncoming("ok")
        engine.onIncoming("error:2")

        assertEquals(listOf("ok"), pendantReplies)
        assertEquals(listOf("error:2"), jobReplies)
        assertEquals(0, engine.pendingCommandCount())
    }

    @Test
    fun realtimeBytesDoNotConsumeAcknowledgementSlots() {
        val physical = FakeTransport()
        val engine = GrblProtocolEngine(physical)
        val jobReplies = mutableListOf<String>()
        engine.setListener(GrblProtocolEngine.Source.JOB) { jobReplies += it }

        engine.endpoint(GrblProtocolEngine.Source.JOB).sendCommand("G0 X0")
        assertTrue(engine.endpoint(GrblProtocolEngine.Source.PENDANT).sendRealtimeByte(0x85))
        engine.onIncoming("ok")

        assertEquals(listOf("ok"), jobReplies)
        assertEquals(listOf(0x85), physical.realtime)
        assertEquals(0, engine.pendingCommandCount())
    }
    @Test
    fun acknowledgementsAreLoggedWithTheirCommandSource() {
        val physical = FakeTransport()
        val traffic = mutableListOf<String>()
        val engine = GrblProtocolEngine(physical, onTraffic = { traffic += it })

        engine.endpoint(GrblProtocolEngine.Source.JOB).sendCommand("G0 X20")
        engine.onIncoming("ok")
        engine.endpoint(GrblProtocolEngine.Source.CONSOLE).sendCommand("\$G")
        engine.onIncoming("error:2")

        assertTrue(traffic.contains("→ [JOB] G0 X20"))
        assertTrue(traffic.contains("← [JOB] ok"))
        assertTrue(traffic.contains("→ [CONSOLE] \$G"))
        assertTrue(traffic.contains("← [CONSOLE] error:2"))
    }


    @Test
    fun mpgAcknowledgementsAreRoutedToTheirOwnSource() {
        val physical = FakeTransport()
        val engine = GrblProtocolEngine(physical)
        val mpgReplies = mutableListOf<String>()
        val jobReplies = mutableListOf<String>()
        engine.setListener(GrblProtocolEngine.Source.MPG) { mpgReplies += it }
        engine.setListener(GrblProtocolEngine.Source.JOB) { jobReplies += it }

        engine.endpoint(GrblProtocolEngine.Source.MPG).sendCommand("\$J=G91 X1 F2500")
        engine.endpoint(GrblProtocolEngine.Source.JOB).sendCommand("G1 X10 F500")
        engine.onIncoming("ok")
        engine.onIncoming("ok")

        assertEquals(listOf("ok"), mpgReplies)
        assertEquals(listOf("ok"), jobReplies)
        assertEquals(0, engine.pendingCommandCount())
    }

}
