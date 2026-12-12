package com.kreckapps.hapticinterface.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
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
            listOf(segment.start, segment.end).forEach { p ->
                val px = p.x + ox
                val py = p.y + oy
                val pz = p.z + oz
                bounds[0] = minOf(bounds[0], px); bounds[1] = maxOf(bounds[1], px)
                bounds[2] = minOf(bounds[2], py); bounds[3] = maxOf(bounds[3], py)
                bounds[4] = minOf(bounds[4], pz); bounds[5] = maxOf(bounds[5], pz)
            }
        }
        bounds
    }
    val viewCenterX = (viewBounds[0] + viewBounds[1]) / 2.0
    val viewCenterY = (viewBounds[2] + viewBounds[3]) / 2.0
    val viewCenterZ = (viewBounds[4] + viewBounds[5]) / 2.0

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
                    detectDragGestures { change, drag ->
                        change.consume()
                        yaw += drag.x * 0.009f
                        pitch = (pitch + drag.y * 0.008f).coerceIn(-1.45f, 1.45f)
                    }
                }
            ) {
                val centerX = size.width / 2f + panX
                val centerY = size.height / 2f + panY
                val largest = maxOf(viewBounds[1] - viewBounds[0], viewBounds[3] - viewBounds[2], viewBounds[5] - viewBounds[4], 1.0).toFloat()
                val scale = minOf(size.width, size.height) * 0.72f / largest / 1.55f * zoom

                fun project(point: ToolpathPoint): Offset {
                    val px = (point.x - viewCenterX).toFloat()
                    val py = (point.y - viewCenterY).toFloat()
                    val pz = (point.z - viewCenterZ).toFloat()
                    val rx = px * cos(yaw) - py * sin(yaw)
                    val ry = px * sin(yaw) + py * cos(yaw)
                    val vertical = pz * cos(pitch) - ry * sin(pitch)
                    val horizontal = rx
                    return Offset(centerX + horizontal * scale, centerY - vertical * scale)
                }
                fun point(x: Double, y: Double, z: Double) = ToolpathPoint(x, y, z)
                fun projectToolpath(pathPoint: ToolpathPoint): Offset {
                    val offsetX = if (wcoMatchesProgram) status.position.wcoX ?: 0.0 else 0.0
                    val offsetY = if (wcoMatchesProgram) status.position.wcoY ?: 0.0 else 0.0
                    val offsetZ = if (wcoMatchesProgram) status.position.wcoZ ?: 0.0 else 0.0
                    return project(ToolpathPoint(pathPoint.x + offsetX, pathPoint.y + offsetY, pathPoint.z + offsetZ))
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

                val rapidColor = scheme.tertiary
                val cutColor = scheme.primary
                preview?.segments?.forEach { segment ->
                    val completed = currentSourceLine > 0 && segment.sourceLineNumber <= currentSourceLine
                    val color = if (segment.rapid) rapidColor.copy(alpha = if (completed) 0.55f else 0.9f)
                        else cutColor.copy(alpha = if (completed) 0.45f else 1f)
                    drawLine(
                        color,
                        projectToolpath(segment.start),
                        projectToolpath(segment.end),
                        strokeWidth = if (segment.rapid) 2f else 3f,
                        cap = StrokeCap.Round
                    )
                }

                if (status.connected && status.homed == true && status.position.machinePositionKnown) {
                    val marker = project(point(status.position.machineX, status.position.machineY, status.position.machineZ))
                    drawCircle(scheme.error, radius = 7f, center = marker)
                    drawCircle(scheme.surface, radius = 3f, center = marker)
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
                    Surface(color = scheme.error, shape = RoundedCornerShape(50), modifier = Modifier.size(9.dp)) {}
                    Text("Tool", style = MaterialTheme.typography.labelSmall)
                }
                Text(
                    when {
                        !status.connected -> "Controller disconnected"
                        status.homed == false -> "Machine not homed — live marker hidden"
                        status.homed == null -> "Homing state unknown — live marker hidden"
                        !status.position.machinePositionKnown -> "Machine position unavailable — waiting for MPos"
                        else -> "MPos  X ${status.position.machineX.pretty()}  Y ${status.position.machineY.pretty()}  Z ${status.position.machineZ.pretty()} mm"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                if (preview == null) Text("Load a G-code file to show its toolpath.", style = MaterialTheme.typography.labelSmall)
                else Text("${preview.segments.size} preview segments", style = MaterialTheme.typography.labelSmall)
                if (preview != null && (!wcoMatchesProgram || status.position.wcoX == null)) Text("Toolpath is shown in program coordinates until the matching WCS offset is available.", style = MaterialTheme.typography.labelSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { panX -= 20f }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("←") }
                OutlinedButton(onClick = { panX += 20f }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("→") }
                OutlinedButton(onClick = { panY -= 20f }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("↑") }
                OutlinedButton(onClick = { panY += 20f }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("↓") }
                OutlinedButton(onClick = { zoom = (zoom / 1.2f).coerceAtLeast(0.35f) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text("−") }
                OutlinedButton(onClick = { zoom = (zoom * 1.2f).coerceAtMost(5f) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("+") }
                OutlinedButton(onClick = { zoom = 1f; panX = 0f; panY = 0f }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Fit") }
            }
        }
        if (preview?.warnings?.isNotEmpty() == true) {
            Text(preview.warnings.first(), color = scheme.tertiary, style = MaterialTheme.typography.labelSmall)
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
