package com.kreckapps.hapticinterface.communication

import com.kreckapps.hapticinterface.model.MachineStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrblStatusParserTest {

    @Test
    fun reportsHomedStateAndKnownMachinePosition() {
        val parsed = GrblStatusParser.parseStatusReport(
            "<Idle|MPos:12.0,34.0,56.0|H:1>",
            MachineStatus(connected = true)
        )!!

        assertEquals(true, parsed.homed)
        assertTrue(parsed.position.machinePositionKnown)
        assertEquals(12.0, parsed.position.machineX, 0.0001)
    }

    @Test
    fun reportsNotHomedAndPreservesAxisMaskSuffix() {
        val parsed = GrblStatusParser.parseStatusReport(
            "<Idle|MPos:0,0,0|H:0,7>",
            MachineStatus(connected = true)
        )!!

        assertEquals(false, parsed.homed)
    }

    @Test
    fun retainsLastHomedStateWhenStatusOmitsHField() {
        val parsed = GrblStatusParser.parseStatusReport(
            "<Idle|MPos:1,2,3>",
            MachineStatus(connected = true, homed = true)
        )!!

        assertTrue(parsed.homed == true)
    }

    @Test
    fun doesNotMarkPositionKnownWhenOnlyWorkPositionIsReported() {
        val parsed = GrblStatusParser.parseStatusReport(
            "<Idle|WPos:1,2,3>",
            MachineStatus(connected = true)
        )!!

        assertFalse(parsed.position.machinePositionKnown)
    }
}
