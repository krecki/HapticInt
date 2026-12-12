package com.kreckapps.hapticinterface.communication

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class ToolpathPoint(val x: Double, val y: Double, val z: Double)

data class ToolpathSegment(
    val start: ToolpathPoint,
    val end: ToolpathPoint,
    val rapid: Boolean,
    val sourceLineNumber: Int
)

data class ToolpathPreview(
    val segments: List<ToolpathSegment>,
    val warnings: List<String> = emptyList(),
    val coordinateSystems: Set<String> = emptySet()
) {
    val isEmpty: Boolean get() = segments.isEmpty()
}

/**
 * Display-only modal G-code interpreter. It never sends commands to grblHAL.
 * Supports G0/G1, G2/G3 with IJK centers, G17/G18/G19, G20/G21 and G90/G91.
 * Unsupported arc radius (R) definitions are drawn as straight preview moves.
 */
object ToolpathPreviewParser {
    private enum class Plane { XY, XZ, YZ }

    private const val ARC_STEPS = 24
    private const val MM_PER_INCH = 25.4

    private val wordPattern = Regex("([A-Z])([+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+))", RegexOption.IGNORE_CASE)
    private val parenthesisCommentPattern = Regex("\\([^)]*\\)")

    fun parse(program: GCodeProgram): ToolpathPreview {
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var inches = false
        var absolute = true
        var plane = Plane.XY
        var motion = 0
        var cannedCycleActive = false
        val segments = mutableListOf<ToolpathSegment>()
        val warnings = linkedSetOf<String>()
        val coordinateSystems = linkedSetOf<String>()

        for (line in program.lines) {
            val clean = line.command
                .replace(parenthesisCommentPattern, "")
                .substringBefore(";")
                .uppercase()
            val words = wordPattern.findAll(clean).mapNotNull { match ->
                val letter = match.groupValues[1].firstOrNull() ?: return@mapNotNull null
                val value = match.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
                letter to value
            }.toList()
            if (words.isEmpty()) continue

            words.filter { it.first == 'G' }.forEach { (_, code) ->
                when (code) {
                    0.0, 1.0, 2.0, 3.0 -> motion = code.toInt()
                    17.0 -> plane = Plane.XY
                    18.0 -> plane = Plane.XZ
                    19.0 -> plane = Plane.YZ
                    20.0 -> inches = true
                    21.0 -> inches = false
                    54.0 -> coordinateSystems += "G54"
                    55.0 -> coordinateSystems += "G55"
                    56.0 -> coordinateSystems += "G56"
                    57.0 -> coordinateSystems += "G57"
                    58.0 -> coordinateSystems += "G58"
                    59.0 -> coordinateSystems += "G59"
                    80.0 -> cannedCycleActive = false
                    in 81.0..89.0 -> {
                        cannedCycleActive = true
                        warnings += "Canned drilling cycles are omitted from the 3D preview."
                    }
                    90.0 -> absolute = true
                    91.0 -> absolute = false
                }
            }

            val scale = if (inches) MM_PER_INCH else 1.0
            val values = words.groupBy({ it.first }, { it.second })
            fun word(letter: Char): Double? = values[letter]?.lastOrNull()?.times(scale)

            val start = ToolpathPoint(x, y, z)
            val targetX = word('X')?.let { if (absolute) it else x + it } ?: x
            val targetY = word('Y')?.let { if (absolute) it else y + it } ?: y
            val targetZ = word('Z')?.let { if (absolute) it else z + it } ?: z
            val end = ToolpathPoint(targetX, targetY, targetZ)
            val hasAxisWord = listOf('X', 'Y', 'Z').any { values.containsKey(it) }
            val hasArcCenterWord = listOf('I', 'J', 'K').any { values.containsKey(it) }
            val hasMoveWord = hasAxisWord || ((motion == 2 || motion == 3) && hasArcCenterWord)
            val unsupportedCoordinateMove = words.any {
                it.first == 'G' && it.second in setOf(10.0, 28.0, 30.0, 53.0, 92.0)
            }
            if (unsupportedCoordinateMove) {
                warnings += "G10/G28/G30/G53/G92 coordinate and reference moves are omitted from the 3D preview."
            }

            if (hasMoveWord && motion in 0..3 && !cannedCycleActive && !unsupportedCoordinateMove) {
                if (motion == 2 || motion == 3) {
                    val offsets = when (plane) {
                        Plane.XY -> word('I') to word('J')
                        Plane.XZ -> word('I') to word('K')
                        Plane.YZ -> word('J') to word('K')
                    }
                    val planeCoordinates = when (plane) {
                        Plane.XY -> listOf(x, y, z, targetX, targetY, targetZ)
                        Plane.XZ -> listOf(x, z, y, targetX, targetZ, targetY)
                        Plane.YZ -> listOf(y, z, x, targetY, targetZ, targetX)
                    }
                    val startU = planeCoordinates[0]
                    val startV = planeCoordinates[1]
                    val startW = planeCoordinates[2]
                    val endU = planeCoordinates[3]
                    val endV = planeCoordinates[4]
                    val endW = planeCoordinates[5]
                    val offsetU = offsets.first
                    val offsetV = offsets.second
                    if (offsetU == null || offsetV == null) {
                        warnings += "Line ${line.sourceLineNumber}: arc without IJK center is shown as a straight move."
                        segments += ToolpathSegment(start, end, false, line.sourceLineNumber)
                    } else {
                        val centerU = startU + offsetU
                        val centerV = startV + offsetV
                        val radius = hypot(startU - centerU, startV - centerV)
                        if (radius > 0.000001) {
                            val startAngle = atan2(startV - centerV, startU - centerU)
                            val endAngle = atan2(endV - centerV, endU - centerU)
                            var sweep = endAngle - startAngle
                            if (motion == 2) {
                                while (sweep >= 0.0) sweep -= 2.0 * PI
                            } else {
                                while (sweep <= 0.0) sweep += 2.0 * PI
                            }
                            if (hypot(endU - startU, endV - startV) < 0.000001) {
                                sweep = if (motion == 2) -2.0 * PI else 2.0 * PI
                            }
                            var previous = start
                            for (step in 1..ARC_STEPS) {
                                val fraction = step.toDouble() / ARC_STEPS
                                val angle = startAngle + sweep * fraction
                                val u = centerU + radius * cos(angle)
                                val v = centerV + radius * sin(angle)
                                val w = startW + (endW - startW) * fraction
                                val point = if (step == ARC_STEPS) end else when (plane) {
                                    Plane.XY -> ToolpathPoint(u, v, w)
                                    Plane.XZ -> ToolpathPoint(u, w, v)
                                    Plane.YZ -> ToolpathPoint(w, u, v)
                                }
                                segments += ToolpathSegment(previous, point, false, line.sourceLineNumber)
                                previous = point
                            }
                        } else {
                            warnings += "Line ${line.sourceLineNumber}: invalid arc radius; shown as a straight move."
                            segments += ToolpathSegment(start, end, false, line.sourceLineNumber)
                        }
                    }
                } else {
                    segments += ToolpathSegment(start, end, motion == 0, line.sourceLineNumber)
                }
            }

            if (!cannedCycleActive && !unsupportedCoordinateMove) {
                x = targetX
                y = targetY
                z = targetZ
            }
        }

        return ToolpathPreview(segments, warnings.toList(), coordinateSystems)
    }
}
