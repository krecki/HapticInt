package com.kreckapps.hapticinterface.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kreckapps.hapticinterface.model.MachineUnits
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private const val DEFAULT_MPG_BATCH_WINDOW_MS = 50
private const val MIN_MPG_BATCH_WINDOW_MS = 10
private const val MAX_MPG_BATCH_WINDOW_MS = 200

@Composable
fun MPGScreen(
    position: Int,
    onPositionChanged: (Int) -> Unit,
    resolution: String,
    onResolutionChanged: (String) -> Unit,
    axis: String,
    onAxisChanged: (String) -> Unit,
    displayUnits: MachineUnits,
    onJogRequest: (Char, Double, Double, MachineUnits) -> Unit,
    onJogCancel: () -> Unit
) {
    val resolutionOptions = if (displayUnits == MachineUnits.MILLIMETERS) {
        listOf("0.01", "0.1", "1.0")
    } else {
        listOf("0.0005", "0.005", "0.05")
    }
    val mpgFeedRate = if (displayUnits == MachineUnits.MILLIMETERS) {
        2500.0
    } else {
        2500.0 / 25.4
    }

    LaunchedEffect(displayUnits) {
        if (resolution !in resolutionOptions) onResolutionChanged(resolutionOptions.first())
    }

    val displayedResolution = resolution.takeIf { it in resolutionOptions } ?: resolutionOptions.first()

    // Temporary tuning controls: batching is enabled by default, but can be
    // disabled to compare against one fixed-step $J= command per detent.
    var accumulateDetents by remember { mutableStateOf(true) }
    var batchWindowMs by remember { mutableIntStateOf(DEFAULT_MPG_BATCH_WINDOW_MS) }
    val batchScope = rememberCoroutineScope()
    var pendingDetents by remember { mutableIntStateOf(0) }
    var flushJob by remember { mutableStateOf<Job?>(null) }

    fun flushAccumulatedJog() {
        val detents = pendingDetents
        pendingDetents = 0
        flushJob?.cancel()
        flushJob = null
        if (detents == 0) return

        val stepDistance = displayedResolution.toDoubleOrNull() ?: return
        onJogRequest(
            axis.first(),
            stepDistance * detents,
            mpgFeedRate,
            displayUnits
        )
    }

    fun queueDetents(detents: Int) {
        if (detents == 0) return
        pendingDetents += detents
        if (flushJob == null) {
            flushJob = batchScope.launch {
                delay(batchWindowMs.toLong())
                flushAccumulatedJog()
            }
        }
    }

    LaunchedEffect(accumulateDetents, batchWindowMs, axis, displayUnits, displayedResolution) {
        flushJob?.cancel()
        flushJob = null
        pendingDetents = 0
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                horizontalAlignment = Alignment.Start
            ) {
                OptionButtons(
                    options = listOf("X", "Y", "Z"),
                    selected = axis,
                    onSelected = onAxisChanged,
                    compact = true
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 8.dp))

        Box(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                horizontalAlignment = Alignment.Start
            ) {
                OptionButtons(
                    options = resolutionOptions,
                    selected = displayedResolution,
                    onSelected = onResolutionChanged,
                    compact = true
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 8.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = accumulateDetents,
                onCheckedChange = { enabled ->
                    if (!enabled) flushAccumulatedJog()
                    accumulateDetents = enabled
                }
            )
            Text(
                text = "Accumulate detents",
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "${batchWindowMs} ms",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Window",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall
            )
            Slider(
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                value = batchWindowMs.toFloat(),
                onValueChange = { batchWindowMs = it.toInt() },
                valueRange = MIN_MPG_BATCH_WINDOW_MS.toFloat()..MAX_MPG_BATCH_WINDOW_MS.toFloat(),
                steps = (MAX_MPG_BATCH_WINDOW_MS - MIN_MPG_BATCH_WINDOW_MS) / 10 - 1,
                enabled = accumulateDetents
            )
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 8.dp))

        RotaryWheel(
            position = position,
            onPositionChanged = onPositionChanged,
            onDetents = { detents ->
                if (accumulateDetents) {
                    queueDetents(detents)
                } else {
                    val distance = displayedResolution.toDoubleOrNull()
                    if (distance != null && distance > 0.0) {
                        repeat(kotlin.math.abs(detents)) {
                            onJogRequest(
                                axis.first(),
                                distance * if (detents > 0) 1 else -1,
                                mpgFeedRate,
                                displayUnits
                            )
                        }
                    }
                }
            },
            onDragFinished = {
                if (accumulateDetents) flushAccumulatedJog()
                onJogCancel()
            },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )
    }
}

@Composable
fun RotaryWheel(
    position: Int,
    onPositionChanged: (Int) -> Unit,
    onDetents: (Int) -> Unit,
    onDragFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val latestPosition by rememberUpdatedState(position)
    val latestPositionCallback by rememberUpdatedState(onPositionChanged)
    val latestDetentsCallback by rememberUpdatedState(onDetents)
    val latestDragFinished by rememberUpdatedState(onDragFinished)

    var accumulatedAngle by remember { mutableFloatStateOf(0f) }

    val safePulsesPerRev = 20
    val detentAngle = (2f * PI.toFloat()) / safePulsesPerRev

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        // Use 90% of the available space to leave a margin.
        val wheelSize = minOf(maxWidth, maxHeight) * 0.90f

        Box(
            modifier = Modifier
                .size(wheelSize)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(
                    width = 3.dp,
                    color = MaterialTheme.colorScheme.primary,
                    shape = CircleShape
                )
                .pointerInput(safePulsesPerRev) {
                    var dragPosition = latestPosition
                    var sentJogDuringDrag = false

                    detectDragGestures(
                        onDragStart = {
                            dragPosition = latestPosition
                            accumulatedAngle = 0f
                            sentJogDuringDrag = false
                        },
                        onDragEnd = {
                            if (sentJogDuringDrag) {
                                latestDragFinished()
                            }
                            accumulatedAngle = 0f
                        },
                        onDragCancel = {
                            if (sentJogDuringDrag) {
                                latestDragFinished()
                            }
                            accumulatedAngle = 0f
                        }
                    ) { change, _ ->
                        val center = Offset(
                            size.width / 2f,
                            size.height / 2f
                        )

                        val current = change.position - center
                        val previous = change.previousPosition - center

                        val currentAngle = atan2(current.y, current.x)
                        val previousAngle = atan2(previous.y, previous.x)

                        var delta = currentAngle - previousAngle

                        if (delta > PI) {
                            delta -= (2.0 * PI).toFloat()
                        }

                        if (delta < -PI) {
                            delta += (2.0 * PI).toFloat()
                        }

                        accumulatedAngle += delta

                        var detentsThisEvent = 0
                        while (accumulatedAngle >= detentAngle) {
                            dragPosition += 1
                            latestPositionCallback(dragPosition)
                            detentsThisEvent += 1
                            accumulatedAngle -= detentAngle
                            performAppHaptic(context, mpgDetent = true)
                        }

                        while (accumulatedAngle <= -detentAngle) {
                            dragPosition -= 1
                            latestPositionCallback(dragPosition)
                            detentsThisEvent -= 1
                            accumulatedAngle += detentAngle
                            performAppHaptic(context, mpgDetent = true)
                        }

                        if (detentsThisEvent != 0) {
                            latestDetentsCallback(detentsThisEvent)
                            sentJogDuringDrag = true
                        }

                        change.consume()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val tickColor = MaterialTheme.colorScheme.onSurface
            val markerColor = MaterialTheme.colorScheme.primary

            // Draw tick marks and numbered positions.
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationZ = position * (360f / safePulsesPerRev)
                    }
            ) {
                val center = Offset(
                    size.width / 2f,
                    size.height / 2f
                )

                val radius = size.minDimension * 0.43f

                val numberPaint = android.graphics.Paint().apply {
                    color = tickColor.toArgb()
                    textAlign = android.graphics.Paint.Align.CENTER
                    textSize = size.minDimension * 0.035f
                    isAntiAlias = true
                    typeface = android.graphics.Typeface.create(
                        android.graphics.Typeface.DEFAULT,
                        android.graphics.Typeface.NORMAL
                    )
                }

                val fontMetrics = numberPaint.fontMetrics
                val textOffset =
                    (fontMetrics.ascent + fontMetrics.descent) / 2f

                for (i in 0 until safePulsesPerRev) {
                    val angle =
                        (2.0 * PI * i / safePulsesPerRev) - PI / 2.0

                    val innerRadius =
                        if (i % 5 == 0) radius * 0.82f
                        else radius * 0.88f

                    val outerRadius = radius

                    val start = Offset(
                        center.x + cos(angle).toFloat() * innerRadius,
                        center.y + sin(angle).toFloat() * innerRadius
                    )

                    val end = Offset(
                        center.x + cos(angle).toFloat() * outerRadius,
                        center.y + sin(angle).toFloat() * outerRadius
                    )

                    // Draw tick mark.
                    drawLine(
                        color = tickColor,
                        start = start,
                        end = end,
                        strokeWidth =
                        if (i % 5 == 0) 3.dp.toPx() else 1.5.dp.toPx()
                    )

                    // Calculate number position.
                    val numberRadius = radius * 0.70f

                    val numberX =
                        center.x + cos(angle).toFloat() * numberRadius

                    val numberY =
                        center.y + sin(angle).toFloat() * numberRadius

                    // Rotate the number to align with its tick.
                    drawContext.canvas.nativeCanvas.save()

                    drawContext.canvas.nativeCanvas.rotate(
                        Math.toDegrees(angle).toFloat() + 90f,
                        numberX,
                        numberY
                    )

                    drawContext.canvas.nativeCanvas.drawText(
                        i.toString(),
                        numberX,
                        numberY - textOffset,
                        numberPaint
                    )

                    drawContext.canvas.nativeCanvas.restore()
                }
            }

            // Center label.
            Text(
                text = "MPG",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Fixed pointer at the top of the dial.
            Canvas(
                modifier = Modifier.fillMaxSize()
            ) {
                val cx = size.width / 2f
                val top = 2.dp.toPx()
                val bottom = 13.dp.toPx()
                val half = 6.dp.toPx()

                val marker = androidx.compose.ui.graphics.Path().apply {
                    moveTo(cx, bottom)
                    lineTo(cx - half, top)
                    lineTo(cx + half, top)
                    close()
                }

                drawPath(
                    marker,
                    color = markerColor
                )
            }
        }
    }
}
