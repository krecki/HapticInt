package com.kreckapps.hapticinterface.communication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ToolpathPreviewParserTest {

    @Test
    fun parsesRapidAndCuttingMovesInAbsoluteMode() {
        val program = GCodeProgram.parse("moves.nc", "G21 G90\nG0 X10 Y5\nG1 Z-2 F100")
        val preview = ToolpathPreviewParser.parse(program)

        assertEquals(2, preview.segments.size)
        assertTrue(preview.segments[0].rapid)
        assertFalse(preview.segments[1].rapid)
        assertEquals(10.0, preview.segments[0].end.x, 0.0001)
        assertEquals(-2.0, preview.segments[1].end.z, 0.0001)
    }

    @Test
    fun appliesIncrementalMovesAndInchConversion() {
        val program = GCodeProgram.parse("incremental.nc", "G20 G91\nG1 X1\nG21\nG1 Y25.4")
        val preview = ToolpathPreviewParser.parse(program)

        assertEquals(2, preview.segments.size)
        assertEquals(25.4, preview.segments[0].end.x, 0.0001)
        assertEquals(25.4, preview.segments[1].end.x, 0.0001)
        assertEquals(25.4, preview.segments[1].end.y, 0.0001)
    }

    @Test
    fun approximatesCounterclockwiseIjArcWithMultipleSegments() {
        val program = GCodeProgram.parse("arc.nc", "G21 G90 G17\nG0 X10 Y0\nG3 X0 Y10 I-10 J0")
        val preview = ToolpathPreviewParser.parse(program)
        val arc = preview.segments.drop(1)

        assertEquals(24, arc.size)
        assertTrue(arc.all { !it.rapid })
        assertTrue(abs(arc.last().end.x) < 0.0001)
        assertEquals(10.0, arc.last().end.y, 0.0001)
    }

    @Test
    fun keepsOriginalSourceLineNumbersOnExpandedArcSegments() {
        val program = GCodeProgram.parse("source.nc", "G21\nG0 X10\nG2 X10 I-10 J0")
        val preview = ToolpathPreviewParser.parse(program)

        assertTrue(preview.segments.isNotEmpty())
        assertTrue(preview.segments.drop(1).all { it.sourceLineNumber == 3 })
    }
    @Test
    fun omitsCannedDrillingCycleMovesAndWarns() {
        val program = GCodeProgram.parse(
            "cycle.nc",
            "G21 G90\nG0 X0 Y0\nG81 X10 Y10 Z-5 R1\nG80\nG1 X20"
        )
        val preview = ToolpathPreviewParser.parse(program)

        assertEquals(2, preview.segments.size)
        assertTrue(preview.warnings.any { it.contains("Canned drilling cycles") })
        assertEquals(20.0, preview.segments.last().end.x, 0.0001)
    }

}
