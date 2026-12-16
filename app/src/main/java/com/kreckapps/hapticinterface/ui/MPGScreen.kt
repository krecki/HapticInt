package com.kreckapps.hapticinterface.ui

import android.os.SystemClock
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

private const val MPG_MAX_FEED_MM_MIN = 2500.0
private const val MPG_AXIS_ACCEL_MM_PER_SEC2 = 100.0
private const val MAX_AUTO_DETENTS_PER_SECOND = 10f
private const val AUTO_MIN_STEP_MM = 0.01
private const val AUTO_RATE_RESET_MS = 350L
private const val AUTO_RATE_FILTER_OLD_WEIGHT = 0.25f
private const val AUTO_JOG_BATCH_WINDOW_MS = 50L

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
        listOf("0.01", "0.1", "1.0", "Auto")
    } else {
        listOf("0.0005", "0.005", "0.05", "Auto")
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
    val autoStepSelected = displayedResolution == "Auto"

    // Auto mode coalesces detents over a short window into one finite $J=
    // segment. This reduces planner restarts while retaining responsive input.
    val autoBatchScope = rememberCoroutineScope()
    var pendingAutoDetents by remember { mutableIntStateOf(0) }
    var autoFlushJob by remember { mutableStateOf<Job?>(null) }
    var lastAutoSampleTimeMs by remember { mutableLongStateOf(0L) }
    var filteredAutoDetentsPerSecond by remember { mutableFloatStateOf(0f) }

    fun nextAutoStepMm(detentCount: Int): Double {
        val now = SystemClock.elapsedRealtime()
        val elapsedMs = if (lastAutoSampleTimeMs > 0L) now - lastAutoSampleTimeMs else 0L
        val measuredRate = if (elapsedMs in 1..AUTO_RATE_RESET_MS) {
            (kotlin.math.abs(detentCount) * 1000.0 / elapsedMs)
                .toFloat().coerceIn(0f, 60f)
        } else {
            0f
        }

        filteredAutoDetentsPerSecond = when {
            elapsedMs > AUTO_RATE_RESET_MS -> 0f
            measuredRate <= 0f -> filteredAutoDetentsPerSecond
            filteredAutoDetentsPerSecond <= 0f -> measuredRate
            else -> filteredAutoDetentsPerSecond * AUTO_RATE_FILTER_OLD_WEIGHT +
                measuredRate * (1f - AUTO_RATE_FILTER_OLD_WEIGHT)
        }
        lastAutoSampleTimeMs = now

        val maxFeedMmPerSecond = MPG_MAX_FEED_MM_MIN / 60.0
        val filteredRate = filteredAutoDetentsPerSecond.toDouble().coerceAtLeast(0.0)
        val mappedRate = filteredRate.coerceAtMost(MAX_AUTO_DETENTS_PER_SECOND.toDouble())
        val speedMappedStepMm = maxFeedMmPerSecond * mappedRate /
            (MAX_AUTO_DETENTS_PER_SECOND * MAX_AUTO_DETENTS_PER_SECOND)
        // Above the mapping's 10-detent/sec range, reduce distance per detent
        // so the requested distance rate cannot exceed the configured max feed.
        val feedLimitedStepMm = if (filteredRate > 0.0) {
            maxFeedMmPerSecond / filteredRate
        } else {
            AUTO_MIN_STEP_MM
        }
        val accelerationStoppingDistanceMm = maxFeedMmPerSecond * maxFeedMmPerSecond /
            (2.0 * MPG_AXIS_ACCEL_MM_PER_SEC2)

        return minOf(speedMappedStepMm, feedLimitedStepMm)
            .coerceIn(AUTO_MIN_STEP_MM, accelerationStoppingDistanceMm)
    }

    fun flushAutoJog() {
        val detents = pendingAutoDetents
        if (detents == 0) return

        pendingAutoDetents = 0
        autoFlushJob?.cancel()
        autoFlushJob = null

        val stepMm = nextAutoStepMm(detents)
        val distanceMm = stepMm * detents
        val distance = if (displayUnits == MachineUnits.MILLIMETERS) {
            distanceMm
        } else {
            distanceMm / 25.4
        }
        onJogRequest(axis.first(), distance, mpgFeedRate, displayUnits)
    }

    fun queueAutoDetents(detents: Int) {
        if (detents == 0) return
        pendingAutoDetents += detents
        if (autoFlushJob == null) {
            autoFlushJob = autoBatchScope.launch {
                delay(AUTO_JOG_BATCH_WINDOW_MS)
                flushAutoJog()
            }
        }
    }

    LaunchedEffect(autoStepSelected, axis, displayUnits) {
        autoFlushJob?.cancel()
        autoFlushJob = null
        pendingAutoDetents = 0
        lastAutoSampleTimeMs = 0L
        filteredAutoDetentsPerSecond = 0f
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

        RotaryWheel(
            position = position,
            onPositionChanged = onPositionChanged,
            onDetents = { detents ->
                if (autoStepSelected) {
                    queueAutoDetents(detents)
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
                if (autoStepSelected) flushAutoJog()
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
