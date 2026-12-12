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
        val clock: LongArray
    )

    private fun fixture(): Fixture {
        val transport = FakeTransport()
        val messages = mutableListOf<String>()
        val clock = longArrayOf(10_000L)
        val streamer = GrblJobStreamer(
            transport = transport,
            onStateChanged = {},
            onProgressChanged = {},
            onMessage = { messages += it },
            nowMillis = { clock[0] }
        )
        return Fixture(transport, streamer, messages, clock)
    }

    @Test
    fun preflightRequiresFreshIdleStatus() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("simple.nc", "G1 X1"))

        assertTrue(fixture.streamer.preflightIssue()!!.contains("Waiting for a fresh"))

        fixture.streamer.onMachineState("Idle")
        assertNull(fixture.streamer.preflightIssue())
        assertTrue(fixture.streamer.canStart)

        fixture.clock[0] += 2_001L
        assertTrue(fixture.streamer.preflightIssue()!!.contains("stale"))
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
    fun preflightRequiresControllerToBeIdle() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("running.nc", "G1 X1"))
        fixture.streamer.onMachineState("Run")

        assertTrue(fixture.streamer.preflightIssue()!!.contains("must report Idle"))
        fixture.streamer.start()
        assertTrue(fixture.transport.commands.isEmpty())
    }

    @Test
    fun preflightRejectsAnEmptyProgram() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("empty.nc", "; only a comment"))
        fixture.streamer.onMachineState("Idle")

        assertTrue(fixture.streamer.preflightIssue()!!.contains("no G-code blocks"))
        assertFalse(fixture.streamer.canStart)
    }

    @Test
    fun transportWriteFailureMovesJobToError() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("write-error.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.transport.rejectCommands = true

        fixture.streamer.start()

        assertEquals(GrblJobStreamer.State.ERROR, fixture.streamer.currentState)
        assertTrue(fixture.messages.any { it.contains("Could not transmit source line 1") })
    }

    @Test
    fun pauseWaitsForControllerToLeaveHoldBeforeStreamingAgain() {
        val fixture = fixture()
        val source = (1..30).joinToString("\n") { "G1 X1" }
        fixture.streamer.load(GCodeProgram.parse("pause.nc", source))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        assertEquals(16, fixture.transport.commands.size)
        fixture.streamer.pause()
        fixture.streamer.onMessageReceived("ok")
        assertEquals(16, fixture.transport.commands.size)

        fixture.streamer.onMachineState("Hold")
        fixture.streamer.resume()
        fixture.streamer.onMachineState("Hold")
        assertEquals(16, fixture.transport.commands.size)

        // Once the controller reports Run, the sender may refill the
        // transmit window. One acknowledgement above freed room for one block.
        fixture.streamer.onMachineState("Run")
        assertEquals(17, fixture.transport.commands.size)
        assertEquals(GrblJobStreamer.State.STREAMING, fixture.streamer.currentState)
    }

    @Test
    fun resumeKeepsPausedStateUntilControllerLeavesHold() {
        val fixture = fixture()
        var latestState = GrblJobStreamer.State.NO_FILE
        val streamer = GrblJobStreamer(
            transport = fixture.transport,
            onStateChanged = { latestState = it },
            onProgressChanged = {},
            onMessage = {},
            nowMillis = { fixture.clock[0] }
        )
        streamer.load(GCodeProgram.parse("resume.nc", "G1 X1"))
        streamer.onMachineState("Idle")
        streamer.start()
        streamer.onMachineState("Hold")
        streamer.resume()

        assertEquals(GrblJobStreamer.State.PAUSED, latestState)
        assertTrue(streamer.isAwaitingCycleStart)

        streamer.onMachineState("Hold")
        assertEquals(GrblJobStreamer.State.PAUSED, latestState)

        streamer.onMachineState("Run")
        assertEquals(GrblJobStreamer.State.STREAMING, latestState)
        assertFalse(streamer.isAwaitingCycleStart)
    }

    @Test
    fun toolChangeActsAsAStreamingBarrier() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("tool.nc", "G1 X1\nT1 M6\nG1 X2"))
        fixture.streamer.onMessageReceived("[NEWOPT:ENUMS,TC]")
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        assertEquals(listOf("G1 X1"), fixture.transport.commands)
        fixture.streamer.onMessageReceived("ok")
        assertEquals(listOf("G1 X1", "T1 M6"), fixture.transport.commands)

        fixture.streamer.onMachineState("Tool")
        assertEquals(GrblJobStreamer.State.TOOL_CHANGE, fixture.streamer.currentState)
        assertEquals(0xA3, fixture.transport.realtime.last())

        fixture.streamer.completeToolChange()
        assertEquals(0x81, fixture.transport.realtime.last())
        assertEquals(2, fixture.transport.commands.size)

        fixture.streamer.onMachineState("Idle")
        assertEquals(listOf("G1 X1", "T1 M6", "G1 X2"), fixture.transport.commands)
    }

    @Test
    fun m6AcknowledgedWithoutToolStateIsTreatedAsAlreadyActiveTool() {
        val fixture = fixture()
        fixture.streamer.load(
            GCodeProgram.parse("same-tool.nc", "T4 M6\nG1 X2")
        )
        fixture.streamer.onMessageReceived("[NEWOPT:ENUMS,TC]")
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        assertEquals(listOf("T4 M6"), fixture.transport.commands)
        assertEquals(GrblJobStreamer.State.STREAMING, fixture.streamer.currentState)

        // When T4 is already active, grblHAL returns ok without reporting
        // Tool. The sender must hold and wait for explicit operator approval.
        fixture.streamer.onMessageReceived("ok")

        assertEquals(listOf("T4 M6"), fixture.transport.commands)
        assertEquals(0x82, fixture.transport.realtime.last())
        assertEquals(GrblJobStreamer.State.PAUSED, fixture.streamer.currentState)
        assertTrue(
            fixture.messages.any {
                it.contains("this tool appears to already be in the spindle")
            }
        )

        // Only Cycle Start releases the hold and allows the next block through.
        fixture.streamer.resume()
        assertEquals(0x81, fixture.transport.realtime.last())
        fixture.streamer.onMachineState("Hold")
        assertEquals(listOf("T4 M6"), fixture.transport.commands)
        fixture.streamer.onMachineState("Idle")
        assertEquals(listOf("T4 M6", "G1 X2"), fixture.transport.commands)
        assertEquals(GrblJobStreamer.State.STREAMING, fixture.streamer.currentState)
    }

    @Test
    fun previewProgressUsesAcknowledgedLineRatherThanSentWindow() {
        val fixture = fixture()
        var latestProgress = GrblJobStreamer.Progress()
        val streamer = GrblJobStreamer(
            transport = fixture.transport,
            onStateChanged = {},
            onProgressChanged = { latestProgress = it },
            onMessage = {},
            nowMillis = { fixture.clock[0] }
        )
        streamer.load(GCodeProgram.parse("highlight.nc", "G1 X1\nG1 X2\nG1 X3"))
        streamer.onMachineState("Idle")
        streamer.start()

        // All three short blocks are sent, but none has been acknowledged.
        assertEquals(0, latestProgress.currentSourceLine)
        assertEquals(3, latestProgress.sentCommands)

        streamer.onMessageReceived("ok")
        assertEquals(1, latestProgress.currentSourceLine)
        assertEquals(1, latestProgress.acknowledgedCommands)
    }

    @Test
    fun controllerHoldAlwaysChangesStreamingUiToPaused() {
        val fixture = fixture()
        var latestState = GrblJobStreamer.State.NO_FILE
        val streamer = GrblJobStreamer(
            transport = fixture.transport,
            onStateChanged = { latestState = it },
            onProgressChanged = {},
            onMessage = {},
            nowMillis = { fixture.clock[0] }
        )
        streamer.load(GCodeProgram.parse("hold.nc", "G1 X1"))
        streamer.onMachineState("Idle")
        streamer.start()

        assertEquals(GrblJobStreamer.State.STREAMING, latestState)
        streamer.onMachineState("Hold")
        assertEquals(GrblJobStreamer.State.PAUSED, latestState)
    }

    @Test
    fun completedProgramCanBeStartedAgainFromTheBeginning() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("finished.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        fixture.streamer.onMessageReceived("ok")
        assertEquals(GrblJobStreamer.State.COMPLETED, fixture.streamer.currentState)
        assertTrue(fixture.streamer.canStart)

        fixture.streamer.start()
        assertEquals(GrblJobStreamer.State.STREAMING, fixture.streamer.currentState)
        assertEquals(listOf("G1 X1", "G1 X1"), fixture.transport.commands)
    }

    @Test
    fun disconnectDuringStreamingMarksExecutionPositionUnknown() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("disconnect.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()
        fixture.transport.connected = false
        fixture.streamer.onTransportDisconnected()

        assertEquals(GrblJobStreamer.State.ERROR, fixture.streamer.currentState)
        assertTrue(fixture.messages.any { it.contains("execution position is unknown") })
        assertTrue(fixture.streamer.preflightIssue()!!.contains("Connect"))
    }

    @Test
    fun controllerResetDuringJobAbandonsTransferAndRequiresFreshIdle() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("reset.nc", "G1 X1\nG1 X2"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        fixture.streamer.onMessageReceived("GrblHAL 1.1f reset")

        assertEquals(GrblJobStreamer.State.STOPPED, fixture.streamer.currentState)
        assertTrue(fixture.messages.any { it.contains("Controller reset detected") })
        assertTrue(fixture.streamer.preflightIssue()!!.contains("fresh controller status"))
        fixture.streamer.onMachineState("Idle")
        assertNull(fixture.streamer.preflightIssue())
    }

    @Test
    fun controllerAlarmMovesJobToErrorAndPreventsRestart() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("alarm.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        fixture.streamer.onMessageReceived("ALARM:1")

        assertEquals(GrblJobStreamer.State.ERROR, fixture.streamer.currentState)
        assertTrue(fixture.messages.any { it.contains("ALARM:1") })
        assertTrue(fixture.streamer.preflightIssue()!!.contains("startable state"))
    }

    @Test
    fun controllerAlarmStatusReportAlsoMovesJobToError() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("alarm-status.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()

        fixture.streamer.onMachineState("Alarm:1")

        assertEquals(GrblJobStreamer.State.ERROR, fixture.streamer.currentState)
    }

    @Test
    fun stopAbandonsOutstandingProtocolAcknowledgements() {
        val fixture = fixture()
        val abandoned = mutableListOf<String>()
        val streamer = GrblJobStreamer(
            transport = fixture.transport,
            onStateChanged = {},
            onProgressChanged = {},
            onMessage = {},
            nowMillis = { fixture.clock[0] },
            onPendingCommandsAbandoned = { abandoned += it }
        )
        streamer.load(GCodeProgram.parse("stop.nc", "G1 X1"))
        streamer.onMachineState("Idle")
        streamer.start()

        streamer.stop()

        assertEquals(GrblJobStreamer.State.STOPPED, streamer.currentState)
        assertTrue(abandoned.any { it.contains("Job stopped") })
        assertEquals(0x19, fixture.transport.realtime.last())
        assertTrue(streamer.preflightIssue()!!.contains("fresh controller status"))
    }

    @Test
    fun repeatedResumeDoesNotSendDuplicateCycleStart() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("duplicate-resume.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()
        fixture.streamer.onMachineState("Hold")

        fixture.streamer.resume()
        fixture.streamer.resume()

        assertEquals(listOf(0x81), fixture.transport.realtime)
        assertTrue(fixture.streamer.isAwaitingCycleStart)
    }

    @Test
    fun resumeDoesNotRestartStreamingUntilControllerReportsRunnableState() {
        val fixture = fixture()
        fixture.streamer.load(GCodeProgram.parse("door.nc", "G1 X1"))
        fixture.streamer.onMachineState("Idle")
        fixture.streamer.start()
        fixture.streamer.onMachineState("Hold")
        fixture.streamer.resume()

        fixture.streamer.onMachineState("Door")

        assertEquals(GrblJobStreamer.State.PAUSED, fixture.streamer.currentState)
        assertTrue(fixture.streamer.isAwaitingCycleStart)
        assertEquals(listOf("G1 X1"), fixture.transport.commands)
    }
}
