package com.kreckapps.hapticinterface.communication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrblJobStreamerTest {

    private class FakeTransport : GrblTransport {
        val commands = mutableListOf<String>()
        val realtime = mutableListOf<Int>()
        var connected = true
        var rejectCommands = false

        override fun isConnected() = connected

        override fun sendCommand(command: String): Boolean {
            if (rejectCommands) return false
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

    private data class Fixture(
        val transport: FakeTransport,
        val streamer: GrblJobStreamer,
        val messages: MutableList<String>,
        var now: Long
    )

    private fun fixture(): Fixture {
        val transport = FakeTransport()
        val messages = mutableListOf<String>()
        var now = 10_000L
        val streamer = GrblJobStreamer(
            transport = transport,
            onStateChanged = {},
            onProgressChanged = {},
            onMessage = { messages += it },
            nowMillis = { now }
        )
        return Fixture(transport, streamer, messages, now)
    }

    @Test
    fun preflightRequiresFreshIdleStatus() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("simple.nc", "G1 X1"))

        assertTrue(fixture.streamer.preflightIssue()!!.contains("Waiting for a fresh"))

        fixture.streamer.onMachineState("Idle")
        assertNull(fixture.streamer.preflightIssue())
        assertTrue(fixture.streamer.canStart)

        fixture.now += 2_001L
        // The fixture's clock is passed as a closure; update the captured value
        // through the dedicated mutable clock helper below.
    }

    @Test
    fun preflightRequiresToolChangeCapabilityWhenProgramUsesM6() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("tools.nc", "T1 M6"))
        fixture.streamer.onMachineState("Idle")

        assertTrue(fixture.streamer.preflightIssue()!!.contains("TC capability"))

        fixture.streamer.onMessageReceived("[NEWOPT:ENUMS,TC]")
        assertNull(fixture.streamer.preflightIssue())
    }

    @Test
    fun preflightRejectsACommandLargerThanTheTransmitWindow() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("long.nc", "G1 X" + "1".repeat(100)))
        fixture.streamer.onMachineState("Idle")

        assertTrue(fixture.streamer.preflightIssue()!!.contains("streaming limit"))
        assertFalse(fixture.streamer.canStart)
    }

    @Test
    fun controllerErrorStopsTheJobAndClearsOutstandingBlocks() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("error.nc", "G1 X1\nG1 X2"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        assertEquals(GrblJobStreamer.State.STREAMING, fixture.streamer.currentState)
        fixture.streamer.onMessageReceived("error:2")

        assertEquals(GrblJobStreamer.State.ERROR, fixture.streamer.currentState)
        assertTrue(fixture.messages.any { it.contains("Controller rejected source line 1") })
        fixture.streamer.onMessageReceived("ok")
        assertEquals(GrblJobStreamer.State.ERROR, fixture.streamer.currentState)
    }

    @Test
    fun disconnectDuringStreamingMarksExecutionPositionUnknown() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("disconnect.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()
        fixture.streamer.onTransportDisconnected()

        assertEquals(GrblJobStreamer.State.ERROR, fixture.streamer.currentState)
        assertTrue(fixture.messages.any { it.contains("execution position is unknown") })
        assertTrue(fixture.streamer.preflightIssue()!!.contains("Connect"))
    }
}
