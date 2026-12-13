package com.kreckapps.hapticinterface.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.withFrameNanos
import java.util.Locale
import kotlin.math.roundToInt
import com.kreckapps.hapticinterface.model.MachineUnits

private const val UNIFIED_MAX_FEED_MM_MIN = 2500f

@Composable
fun UnifiedJogScreen(
    activeJog: String?,
    onJogChanged: (String?) -> Unit,
    speed: Float,
    onSpeedChanged: (Float) -> Unit,
    holdToRun: Boolean,
    onHoldToRunChanged: (Boolean) -> Unit,
    incremental: Boolean,
    onIncrementalChanged: (Boolean) -> Unit,
    axisSteps: Map<String, String>,
    onStepChanged: (String, String) -> Unit,
    displayUnits: MachineUnits,
    onJogRequest: (String, Double, MachineUnits) -> Unit,
    onIncrementalJog: (Char, Double, Double, MachineUnits) -> Unit,
    onStopJog: () -> Unit
) {
    val unitLabel = if (displayUnits == MachineUnits.MILLIMETERS) "mm" else "in"
    val feedUnit = if (displayUnits == MachineUnits.MILLIMETERS) "mm/min" else "in/min"
    val isMetric = displayUnits == MachineUnits.MILLIMETERS
    val minFeedRate = if (isMetric) 25f else 1f
    val maxFeedRate = if (isMetric) UNIFIED_MAX_FEED_MM_MIN else 98f
    val safeSpeed = speed.roundToInt().toFloat().coerceIn(minFeedRate, maxFeedRate)
    val focusManager = LocalFocusManager.current

    Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            OptionButtons(
                options = listOf("Hold to Run", "Tap to Toggle", "Incremental"),
                selected = if (incremental) "Incremental" else if (holdToRun) "Hold to Run" else "Tap to Toggle",
                onSelected = { selected ->
                    if (activeJog != null) {
                        onStopJog()
                        onJogChanged(null)
                    }
                    focusManager.clearFocus()
                    onIncrementalChanged(selected == "Incremental")
                    if (selected != "Incremental") onHoldToRunChanged(selected == "Hold to Run")
                },
                compact = true
            )
            if (incremental) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("X", "Y", "Z").forEach { axis ->
                        var fieldValue by remember(axis) {
                            mutableStateOf(TextFieldValue(axisSteps[axis] ?: if (isMetric) "10" else "0.375"))
                        }
                        var hasFocus by remember(axis) { mutableStateOf(false) }
                        LaunchedEffect(axisSteps[axis]) {
                            val external = axisSteps[axis]
                            if (external != null && external != fieldValue.text) fieldValue = TextFieldValue(external)
                        }
                        LaunchedEffect(hasFocus) {
                            if (hasFocus) {
                                withFrameNanos { }
                                fieldValue = fieldValue.copy(selection = TextRange(0, fieldValue.text.length))
                            }
                        }
                        OutlinedTextField(
                            value = fieldValue,
                            onValueChange = { value ->
                                if (value.text.matches(Regex("[0-9]*\\.?[0-9]*"))) {
                                    fieldValue = value
                                    onStepChanged(axis, value.text)
                                }
                            },
                            modifier = Modifier.weight(1f).height(58.dp).onFocusChanged { hasFocus = it.isFocused },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall,
                            label = { Text("$axis ($unitLabel)", fontSize = 11.sp) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() })
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Slider(
                    value = safeSpeed,
                    onValueChange = { focusManager.clearFocus(); onSpeedChanged(it) },
                    valueRange = minFeedRate..maxFeedRate,
                    modifier = Modifier.weight(1f)
                )
                Column(
                    modifier = Modifier.width(76.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = String.format(Locale.US, "%.0f", safeSpeed),
                        modifier = Modifier.fillMaxWidth(),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = feedUnit,
                        modifier = Modifier.fillMaxWidth(),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 8.dp))

        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentAlignment = Alignment.Center
        ) {
            JogPad(
                modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = 0.90f, scaleY = 0.90f),
                activeJog = activeJog,
                onJogChanged = { direction ->
                    onJogChanged(direction)
                    if (direction == null) onStopJog()
                    else onJogRequest(direction, safeSpeed.toDouble(), displayUnits)
                },
                holdToRun = holdToRun,
                incremental = incremental,
                onIncrementalJog = { direction ->
                    focusManager.clearFocus()
                    val axis = direction.last()
                    val step = axisSteps[axis.toString()] ?: if (isMetric) "10" else "0.375"
                    val stepValue = step.toDoubleOrNull()
                    if (stepValue != null && stepValue.isFinite() && stepValue > 0.0) {
                        val signed = if (direction.startsWith("-")) -stepValue else stepValue
                        onIncrementalJog(axis, signed, safeSpeed.toDouble(), displayUnits)
                    }
                },
                onStop = {
                    focusManager.clearFocus()
                    if (!holdToRun && !incremental) {
                        // In Tap to Toggle mode, clear the UI latch as well as
                        // sending jog cancel. The null callback sends the cancel.
                        onJogChanged(null)
                    } else {
                        onStopJog()
                    }
                }
            )
        }
    }
}
