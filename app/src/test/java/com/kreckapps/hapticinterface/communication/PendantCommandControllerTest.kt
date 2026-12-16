package com.kreckapps.hapticinterface.communication

import com.kreckapps.hapticinterface.model.CoordinateDisplayMode
import com.kreckapps.hapticinterface.model.MachineUnits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PendantCommandControllerTest {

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

    private class FakeTimeoutScheduler : PendantCommandTimeoutScheduler {
        override fun schedule(delayMillis: Long, action: () -> Unit) = Unit
        override fun cancel() = Unit
        override fun cancelAll() = Unit
    }

    private data class Fixture(
        val transport: FakeTransport,
        val controller: PendantCommandController
    )

    private fun fixture(units: String = "G21"): Fixture {
        val transport = FakeTransport()
        val controller = PendantCommandController(
            transport = transport,
            onStatusChanged = {},
            onMessageChanged = {},
            onBusyChanged = {},
            timeoutScheduler = FakeTimeoutScheduler()
        )
        controller.updateConnection(true)
        controller.handleMessage("<Idle|WCS:G54|MPos:0,0,0|WPos:0,0,0>")
        controller.handleMessage("[GC:$units G90 G54]")
        return Fixture(transport, controller)
    }

    @Test
    fun incrementalJogUsesStandardGrblJogCommandWithSignedDistanceAndFeed() {
        val fixture = fixture()

        fixture.controller.jogIncrement('x', 10.0, 1250.0, MachineUnits.MILLIMETERS)
        fixture.controller.jogIncrement('Y', -2.5, 500.0, MachineUnits.MILLIMETERS)

        assertEquals(
            listOf("\$J=G91 X10 F1250", "\$J=G91 Y-2.5 F500"),
            fixture.transport.commands
        )
        assertTrue(fixture.transport.realtime.isEmpty())
    }

    @Test
    fun jogCommandConvertsMetricInputsToControllerInchUnits() {
        val fixture = fixture(units = "G20")

        fixture.controller.jogIncrement('X', 25.4, 50.8, MachineUnits.MILLIMETERS)

        assertEquals(listOf("\$J=G91 X1 F2"), fixture.transport.commands)
    }

    @Test
    fun continuousJogUsesStandardJogCommandAndCancelSendsRawRealtimeByte() {
        val fixture = fixture()

        fixture.controller.startContinuousJog("-Z", 1000.0, MachineUnits.MILLIMETERS)
        fixture.controller.stopJog()

        assertEquals(listOf("\$J=G91 Z-220 F1000"), fixture.transport.commands)
        assertEquals(listOf(0x85), fixture.transport.realtime)
    }

    @Test
    fun zeroAxisUsesG10L20WithActiveWorkCoordinateSystem() {
        val fixture = fixture()

        fixture.controller.zeroWorkAxis('x')

        assertEquals(listOf("G10 L20 P1 X0"), fixture.transport.commands)
    }

    @Test
    fun setAxisUsesCurrentControllerUnitsAndG10L20() {
        val fixture = fixture(units = "G20")

        fixture.controller.setWorkAxis('y', 0.5)

        assertEquals(listOf("G10 L20 P1 Y0.5"), fixture.transport.commands)
    }

    @Test
    fun selectingWorkCoordinateSystemSendsStandardGCode() {
        val fixture = fixture()

        fixture.controller.selectWorkCoordinateSystem("G59")

        assertEquals(listOf("G59"), fixture.transport.commands)
    }

    @Test
    fun homingSendsStandardGrblHomingCommand() {
        val fixture = fixture()

        fixture.controller.homeMachine()

        assertEquals(listOf("\$H"), fixture.transport.commands)
    }

    @Test
    fun workCoordinateMoveQueriesModalStateThenSendsAbsoluteRapidMove() {
        val fixture = fixture()

        fixture.controller.moveAxisToPosition(
            axis = 'X',
            target = 10.0,
            coordinateMode = CoordinateDisplayMode.WORK,
            displayUnits = MachineUnits.MILLIMETERS
        )
        fixture.controller.handleMessage("[GC:G21 G90 G54]")

        assertEquals(listOf("\$G", "G90 G0 X10"), fixture.transport.commands)
    }

    @Test
    fun machineCoordinateMoveUsesG53() {
        val fixture = fixture()

        fixture.controller.moveAxisToPosition(
            axis = 'Z',
            target = 25.4,
            coordinateMode = CoordinateDisplayMode.MACHINE,
            displayUnits = MachineUnits.MILLIMETERS
        )
        fixture.controller.handleMessage("[GC:G21 G90 G54]")

        assertEquals(listOf("\$G", "G90 G53 G0 Z25.4"), fixture.transport.commands)
    }

    @Test
    fun pendantControlsUseStandardGCodeAndCoreRealtimeCommandsOnly() {
        val jogFixture = fixture()
        jogFixture.controller.jogIncrement('X', 1.0, 500.0, MachineUnits.MILLIMETERS)
        jogFixture.controller.stopJog()

        val zeroFixture = fixture()
        zeroFixture.controller.zeroWorkAxis('X')

        val wcsFixture = fixture()
        wcsFixture.controller.selectWorkCoordinateSystem("G55")

        assertEquals(listOf("\$J=G91 X1 F500"), jogFixture.transport.commands)
        assertEquals(listOf(0x85), jogFixture.transport.realtime)
        assertEquals(listOf("G10 L20 P1 X0"), zeroFixture.transport.commands)
        assertEquals(listOf("G55"), wcsFixture.transport.commands)
    }

    @Test
    fun queuedMpgTestKeepsFixedOneMillimeterCommandsAndRefillsOnAck() {
        val fixture = fixture()

        repeat(5) {
            fixture.controller.jogIncrement(
                'X',
                1.0,
                2500.0,
                MachineUnits.MILLIMETERS,
                queuedMpgTest = true
            )
        }

        assertEquals(
            List(4) { "\$J=G91 X1 F2500" },
            fixture.transport.commands
        )

        fixture.controller.handleMpgResponse("ok")

        assertEquals(
            List(5) { "\$J=G91 X1 F2500" },
            fixture.transport.commands
        )
    }

}
