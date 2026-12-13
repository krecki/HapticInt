package com.kreckapps.hapticinterface.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.kreckapps.hapticinterface.communication.ToolpathPreview
import com.kreckapps.hapticinterface.communication.ToolpathPoint
import com.kreckapps.hapticinterface.model.MachineStatus
import com.kreckapps.hapticinterface.model.MachineTravel
import kotlin.math.*

@Composable
fun Machine3DViewer(
    status: MachineStatus,
    travel: MachineTravel,
    preview: ToolpathPreview?,
    currentSourceLine: Int,
    modifier: Modifier = Modifier
) {
    var yaw by remember { mutableFloatStateOf(-0.72f) }
    var pitch by remember { mutableFloatStateOf(0.58f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

    val scheme = MaterialTheme.colorScheme
    // An unset $23 bit homes toward + and places zero at the positive end;
    // a set bit homes toward - and places zero at the negative end.
    val xMin = if (travel.homingDirectionMask and 1 == 0) -travel.xMm else 0.0
    val yMin = if (travel.homingDirectionMask and 2 == 0) -travel.yMm else 0.0
    val zMin = if (travel.homingDirectionMask and 4 == 0) -travel.zMm else 0.0
    val xMax = if (travel.homingDirectionMask and 1 == 0) 0.0 else travel.xMm
    val yMax = if (travel.homingDirectionMask and 2 == 0) 0.0 else travel.yMm
    val zMax = if (travel.homingDirectionMask and 4 == 0) 0.0 else travel.zMm

    val wcoMatchesProgram = preview?.coordinateSystems?.let {
        it.isEmpty() || (it.size == 1 && it.first() == status.position.activeWcs)
    } ?: true

    // Fit the combined machine envelope and loaded path so neither is clipped.
    val viewBounds = remember(preview, travel, status.position.activeWcs, status.position.wcoX, status.position.wcoY, status.position.wcoZ) {
        val bounds = doubleArrayOf(xMin, xMax, yMin, yMax, zMin, zMax)
        val ox = if (wcoMatchesProgram) status.position.wcoX ?: 0.0 else 0.0
        val oy = if (wcoMatchesProgram) status.position.wcoY ?: 0.0 else 0.0
        val oz = if (wcoMatchesProgram) status.position.wcoZ ?: 0.0 else 0.0
        preview?.segments?.forEach { segment ->
            val start = segment.start
            val end = segment.end
            val sx = start.x + ox; val sy = start.y + oy; val sz = start.z + oz
            val ex = end.x + ox; val ey = end.y + oy; val ez = end.z + oz
            bounds[0] = minOf(bounds[0], sx, ex); bounds[1] = maxOf(bounds[1], sx, ex)
            bounds[2] = minOf(bounds[2], sy, ey); bounds[3] = maxOf(bounds[3], sy, ey)
            bounds[4] = minOf(bounds[4], sz, ez); bounds[5] = maxOf(bounds[5], sz, ez)
        }
        bounds
    }
    // Camera/orbit target: center of the XY work area, slightly below the
    // middle of Z travel. This puts the pivot near the table/workpiece rather
    // than in the middle of the empty machine volume, while keeping it exactly
    // at the center of the viewer as the camera orbits.
    // Before connection, orbit around the machine envelope. Once the
    // controller reports a valid WCO, use that WCS origin in machine space.
    // WCO is the machine-coordinate location of the active work origin.
    val hasWorkOrigin = status.connected &&
        status.position.machinePositionKnown &&
        status.position.wcoX != null &&
        status.position.wcoY != null &&
        status.position.wcoZ != null
    val viewCenterX = if (hasWorkOrigin) status.position.wcoX!! else (xMin + xMax) / 2.0
    val viewCenterY = if (hasWorkOrigin) status.position.wcoY!! else (yMin + yMax) / 2.0
    val viewCenterZ = if (hasWorkOrigin) status.position.wcoZ!! else zMin + (zMax - zMin) * 0.35

    // Cache projected toolpath geometry in machine-space screen coordinates.
    // The cached Paths are rebuilt only when the program, progress, WCO, or camera
    // orientation changes; ordinary redraws and MPos updates reuse them.
    val offsetX = if (wcoMatchesProgram) status.position.wcoX ?: 0.0 else 0.0
    val offsetY = if (wcoMatchesProgram) status.position.wcoY ?: 0.0 else 0.0
    val offsetZ = if (wcoMatchesProgram) status.position.wcoZ ?: 0.0 else 0.0
    val toolpathPaths = remember(
        preview, yaw, pitch,
        viewCenterX, viewCenterY, viewCenterZ, offsetX, offsetY, offsetZ
    ) {
        val paths = List(2) { Path() }
        val lastSegmentIndices = IntArray(2) { -2 }
        fun projectCached(point: ToolpathPoint): Offset {
            // Swap X/Y in the viewer projection so the red X and green Y
            // axes occupy each other's former screen directions.
            val px = (point.y + offsetY - viewCenterY).toFloat()
            val py = (point.x + offsetX - viewCenterX).toFloat()
            val pz = (point.z + offsetZ - viewCenterZ).toFloat()
            val rx = px * cos(yaw) - py * sin(yaw)
            val ry = px * sin(yaw) + py * cos(yaw)
            val vertical = pz * cos(pitch) - ry * sin(pitch)
            return Offset(rx, -vertical)
        }
        preview?.segments?.forEachIndexed { index, segment ->
            val pathIndex = if (segment.rapid) 0 else 1
            val path = paths[pathIndex]
            val start = projectCached(segment.start)
            val end = projectCached(segment.end)
            if (lastSegmentIndices[pathIndex] == index - 1) {
                path.lineTo(end.x, end.y)
            } else {
                path.moveTo(start.x, start.y)
                path.lineTo(end.x, end.y)
            }
            lastSegmentIndices[pathIndex] = index
        }
        paths
    }

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Machine preview", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${travel.xMm.pretty()} × ${travel.yMm.pretty()} × ${travel.zMm.pretty()} mm",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { yaw = 0f; pitch = 1.52f; panX = 0f; panY = 0f }) { Text("Top") }
                TextButton(onClick = { yaw = 0f; pitch = 0.02f; panX = 0f; panY = 0f }) { Text("Front") }
                TextButton(onClick = { yaw = 1.55f; pitch = 0.02f; panX = 0f; panY = 0f }) { Text("Side") }
                TextButton(onClick = { yaw = -0.72f; pitch = 0.58f; panX = 0f; panY = 0f }) { Text("Iso") }
            }
        }

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = scheme.surfaceVariant
        ) {
            Canvas(
                modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var previousCount = 0
                        var previousCentroid = Offset.Zero
                        var previousSpan = 0f
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            when {
                                pressed.size == 1 -> {
                                    val position = pressed.first().position
                                    if (previousCount == 1) {
                                        val delta = position - previousCentroid
                                        // Horizontal finger movement rotates around the vertical axis.
                                        yaw -= delta.x * 0.009f
                                        // Vertical finger movement keeps the existing intuitive direction.
                                        pitch = (pitch + delta.y * 0.008f).coerceIn(-1.45f, 1.45f)
                                    }
                                    previousCentroid = position
                                    previousSpan = 0f
                                }
                                pressed.size >= 2 -> {
                                    val centroid = Offset(
                                        pressed.sumOf { it.position.x.toDouble() }.toFloat() / pressed.size,
                                        pressed.sumOf { it.position.y.toDouble() }.toFloat() / pressed.size
                                    )
                                    val span = pressed.indices.sumOf { i ->
                                        if (i == 0) 0.0 else hypot(
                                            (pressed[i].position.x - pressed[0].position.x).toDouble(),
                                            (pressed[i].position.y - pressed[0].position.y).toDouble()
                                        )
                                    }.toFloat() / (pressed.size - 1)
                                    if (previousCount >= 2) {
                                        panX += centroid.x - previousCentroid.x
                                        panY += centroid.y - previousCentroid.y
                                        if (previousSpan > 0f && span > 0f) {
                                            // Keep the point under the two-finger centroid fixed
                                            // while scaling, so the pinch zooms toward that spot.
                                            val requestedZoom = (zoom * (span / previousSpan)).coerceIn(0.35f, 12f)
                                            val zoomFactor = requestedZoom / zoom
                                            // panX/panY are offsets from the Canvas center,
                                            // while pointer positions are Canvas-local coordinates.
                                            // Convert both into the same coordinate space before
                                            // preserving the world point beneath the pinch centroid.
                                            val canvasCenterX = size.width / 2f
                                            val canvasCenterY = size.height / 2f
                                            panX = (centroid.x - canvasCenterX) -
                                                ((centroid.x - canvasCenterX) - panX) * zoomFactor
                                            panY = (centroid.y - canvasCenterY) -
                                                ((centroid.y - canvasCenterY) - panY) * zoomFactor
                                            zoom = requestedZoom
                                        }
                                    }
                                    previousCentroid = centroid
                                    previousSpan = span
                                }
                            }
                            pressed.forEach { if (it.positionChanged()) it.consume() }
                            previousCount = pressed.size
                        } while (pressed.isNotEmpty())
                    }
                }
            ) {
                val centerX = size.width / 2f + panX
                val centerY = size.height / 2f + panY
                val largest = maxOf(viewBounds[1] - viewBounds[0], viewBounds[3] - viewBounds[2], viewBounds[5] - viewBounds[4], 1.0).toFloat()
                val scale = minOf(size.width, size.height) * 0.72f / largest / 1.55f * zoom

                fun project(point: ToolpathPoint): Offset {
                    val px = (point.y - viewCenterY).toFloat()
                    val py = (point.x - viewCenterX).toFloat()
                    val pz = (point.z - viewCenterZ).toFloat()
                    val rx = px * cos(yaw) - py * sin(yaw)
                    val ry = px * sin(yaw) + py * cos(yaw)
                    val vertical = pz * cos(pitch) - ry * sin(pitch)
                    val horizontal = rx
                    return Offset(centerX + horizontal * scale, centerY - vertical * scale)
                }
                fun point(x: Double, y: Double, z: Double) = ToolpathPoint(x, y, z)
                fun projectToolpath(pathPoint: ToolpathPoint): Offset {
                    val px = (pathPoint.y + offsetY - viewCenterY).toFloat()
                    val py = (pathPoint.x + offsetX - viewCenterX).toFloat()
                    val pz = (pathPoint.z + offsetZ - viewCenterZ).toFloat()
                    val rx = px * cos(yaw) - py * sin(yaw)
                    val ry = px * sin(yaw) + py * cos(yaw)
                    val vertical = pz * cos(pitch) - ry * sin(pitch)
                    return Offset(centerX + rx * scale, centerY - vertical * scale)
                }
                fun line(a: ToolpathPoint, b: ToolpathPoint, color: androidx.compose.ui.graphics.Color, width: Float) {
                    drawLine(color, project(a), project(b), strokeWidth = width, cap = StrokeCap.Round)
                }

                val gridColor = scheme.outlineVariant.copy(alpha = 0.55f)
                val frameColor = scheme.onSurfaceVariant.copy(alpha = 0.9f)
                val x0 = xMin; val x1 = xMax
                val y0 = yMin; val y1 = yMax
                val z0 = zMin; val z1 = zMax

                // Floor grid on the machine's XY travel plane.
                for (i in 0..4) {
                    val fx = i / 4.0
                    val fy = i / 4.0
                    val gx = x0 + (x1 - x0) * fx
                    val gy = y0 + (y1 - y0) * fy
                    line(point(gx, y0, z0), point(gx, y1, z0), gridColor, 1f)
                    line(point(x0, gy, z0), point(x1, gy, z0), gridColor, 1f)
                }

                val corners = listOf(
                    point(x0,y0,z0), point(x1,y0,z0), point(x1,y1,z0), point(x0,y1,z0),
                    point(x0,y0,z1), point(x1,y0,z1), point(x1,y1,z1), point(x0,y1,z1)
                )
                val edges = listOf(
                    0 to 1, 1 to 2, 2 to 3, 3 to 0,
                    4 to 5, 5 to 6, 6 to 7, 7 to 4,
                    0 to 4, 1 to 5, 2 to 6, 3 to 7
                )
                edges.forEach { (a,b) -> line(corners[a], corners[b], frameColor, 2f) }

                // Reuse cached paths rather than projecting and rebuilding every
                // toolpath segment on every Canvas redraw.
                val rapidColor = Color(0xFFFFB74D)
                val cuttingColor = Color(0xFF26A69A)
                withTransform({
                    translate(centerX, centerY)
                    scale(scale, scale, pivot = Offset.Zero)
                }) {
                    drawPath(toolpathPaths[0], rapidColor, style = Stroke(1.7f / scale, cap = StrokeCap.Round))
                    drawPath(toolpathPaths[1], cuttingColor, style = Stroke(1.8f / scale, cap = StrokeCap.Round))
                }

                // Machine axes originate at the negative-travel corner
                // (normally MPos -204, -204, -204 on the default envelope).
                val axisOrigin = point(x0, y0, z0)
                val axisLengthX = (x1 - x0) * 0.22
                val axisLengthY = (y1 - y0) * 0.22
                val axisLengthZ = (z1 - z0) * 0.22
                val axisXEnd = project(point(x0 + axisLengthX, y0, z0))
                val axisYEnd = project(point(x0, y0 + axisLengthY, z0))
                val axisZEnd = project(point(x0, y0, z0 + axisLengthZ))
                val axisStart = project(axisOrigin)
                drawLine(Color.Red, axisStart, axisXEnd, 4f, cap = StrokeCap.Round)
                drawLine(Color.Green, axisStart, axisYEnd, 4f, cap = StrokeCap.Round)
                drawLine(Color.Blue, axisStart, axisZEnd, 4f, cap = StrokeCap.Round)
                if (status.connected && status.position.machinePositionKnown) {
                    val mx = status.position.machineX
                    val my = status.position.machineY
                    val mz = status.position.machineZ
                    val marker = project(point(mx, my, mz))
                    // The magenta dot marks MPos; the shaft extends from it
                    // along the positive machine Z axis.
                    // Keep the spindle shaft at its full display length even when
                    // the current machine position is at or beyond the Z envelope.
                    val spindleLength = (travel.zMm * 0.12).coerceAtLeast(12.0)
                    val spindleTop = project(point(mx, my, mz + spindleLength))
                    drawLine(Color.Magenta, marker, spindleTop, 6f, cap = StrokeCap.Round)
                    drawCircle(Color.Magenta, radius = 5f, center = marker)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Surface(color = scheme.tertiary, shape = RoundedCornerShape(4.dp), modifier = Modifier.size(9.dp)) {}
                    Text("Rapid", style = MaterialTheme.typography.labelSmall)
                    Surface(color = scheme.primary, shape = RoundedCornerShape(4.dp), modifier = Modifier.size(9.dp)) {}
                    Text("Cutting", style = MaterialTheme.typography.labelSmall)
                    Surface(color = Color.Magenta, shape = RoundedCornerShape(4.dp), modifier = Modifier.size(9.dp)) {}
                    Text("Spindle Z", style = MaterialTheme.typography.labelSmall)
                }
                Text(
                    when {
                        !status.connected -> "Controller disconnected"
                        !status.position.machinePositionKnown -> "Machine position unavailable — waiting for MPos"
                        else -> "MPos  X ${status.position.machineX.pretty()}  Y ${status.position.machineY.pretty()}  Z ${status.position.machineZ.pretty()} mm"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                if (preview == null) Text("Load a G-code file to show its toolpath.", style = MaterialTheme.typography.labelSmall)
                else Text("${preview.segments.size} toolpath segments", style = MaterialTheme.typography.labelSmall)
                if (preview != null && (!wcoMatchesProgram || status.position.wcoX == null)) Text("Toolpath is shown in program coordinates until the matching WCS offset is available.", style = MaterialTheme.typography.labelSmall)
            }
            Text(
                "Drag to rotate · two fingers to pan and pinch to zoom",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant
            )
            TextButton(onClick = { zoom = 1f; panX = 0f; panY = 0f }) { Text("Reset view") }
        }
        preview?.warnings?.firstOrNull()?.let { warning ->
            Text(warning, color = scheme.tertiary, style = MaterialTheme.typography.labelSmall)
        }
        if (!travel.allReported) {
            Text("Using 204 mm defaults for travel settings not yet reported by grblHAL.", style = MaterialTheme.typography.labelSmall, color = scheme.tertiary)
        }
        if (!travel.homingDirectionReported) {
            Text("Homing direction is unknown; envelope orientation is provisional.", style = MaterialTheme.typography.labelSmall, color = scheme.tertiary)
        }
    }
}

private fun Double.pretty(): String = if (abs(this - round(this)) < 0.0001) round(this).toLong().toString() else "%.1f".format(this)
