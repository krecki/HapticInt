package com.kreckapps.hapticinterface.communication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GCodeProgramTest {

    @Test
    fun omitsBlankAndCommentOnlyLinesButPreservesSourceNumbers() {
        val program = GCodeProgram.parse(
            "sample.nc",
            "; header\n\nG21 (metric)\n(only a comment)\nG90"
        )

        assertEquals(3, program.sourceLineCount)
        assertEquals(listOf(3, 5), program.lines.map { it.sourceLineNumber })
        assertEquals("G21 (metric)", program.lines[0].command)
        assertEquals("G90", program.lines[1].command)
    }

    @Test
    fun detectsM6WithOptionalZeroAndAdjacentWords() {
        val program = GCodeProgram.parse(
            "tools.nc",
            "T1 M6\nT2M06\nM60\nG1 X6"
        )

        assertEquals(listOf(true, true, false, false), program.lines.map { it.isToolChange })
    }

    @Test
    fun ignoresM6InsideComments() {
        val program = GCodeProgram.parse(
            "comments.nc",
            "G1 X1 (M6 is mentioned here)\nG1 X2 ; M6 here too"
        )

        assertTrue(program.lines.all { !it.isToolChange })
    }

    @Test
    fun countsUtf8BytesIncludingLineFeed() {
        val program = GCodeProgram.parse("bytes.nc", "G1 X1\nG1 Y2")
        assertEquals(
            program.lines.sumOf { it.command.toByteArray(Charsets.UTF_8).size + 1 },
            program.totalBytes
        )
        assertFalse(program.lines.isEmpty())
    }

    @Test
    fun rejectsUnclosedParenthesisCommentsWithSourceLine() {
        try {
            GCodeProgram.parse("malformed.nc", "G1 X1\nG1 X2 (unfinished")
            throw AssertionError("Expected malformed comment to be rejected.")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("source line 2"))
        }
    }

    @Test
    fun rejectsUnmatchedClosingParenthesis() {
        try {
            GCodeProgram.parse("malformed.nc", "G1 X1)")
            throw AssertionError("Expected unmatched parenthesis to be rejected.")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("source line 1"))
        }
    }
}
