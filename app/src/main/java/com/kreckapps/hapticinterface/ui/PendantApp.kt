package com.kreckapps.hapticinterface.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.kreckapps.hapticinterface.model.CoordinateDisplayMode
import com.kreckapps.hapticinterface.model.MachineStatus
import com.kreckapps.hapticinterface.model.MachineTravel
import com.kreckapps.hapticinterface.model.MachineUnits
import com.kreckapps.hapticinterface.communication.GrblJobStreamer
import com.kreckapps.hapticinterface.communication.GCodeProgram
import com.kreckapps.hapticinterface.communication.ToolpathPreviewParser
import com.kreckapps.hapticinterface.communication.ToolpathPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MM_PER_INCH = 25.4f
private const val MAX_FEED_MM_MIN = 2500f

@Composable
fun PendantApp() {
    var selectedMode by remember { mutableIntStateOf(0) }
    var selectedLandscapeMode by remember { mutableIntStateOf(0) }
    var selectedLandscapeView by remember { mutableIntStateOf(2) }
    var landscapeSplit by remember { mutableFloatStateOf(0.58f) }



    var incrementalJogMode by remember { mutableStateOf(false) }
    var topPanelExpanded by remember { mutableStateOf(false) }

    // MPG settings and state
    var mpgPosition by remember { mutableIntStateOf(0) }
    var mpgResolution by remember { mutableStateOf("0.01") }
    var mpgAxis by remember { mutableStateOf("X") }

    // One shared feed rate, always stored internally in mm/min.
    var jogFeedRateMmMin by remember {
        mutableFloatStateOf(1250f)
    }

    // Continuous jogging settings
    var holdToRun by remember { mutableStateOf(true) }
    var activeJog by remember { mutableStateOf<String?>(null) }

    // Coordinate display selection
    var coordinateDisplayMode by remember {
        mutableStateOf(CoordinateDisplayMode.WORK)
    }

    // Display units are initialized from the first valid modal report.
    var displayUnits by remember {
        mutableStateOf(MachineUnits.INCHES)
    }

    var displayUnitsInitialized by remember {
        mutableStateOf(false)
    }

    // Live machine information
    var machineStatus by remember {
        mutableStateOf(MachineStatus())
    }

    var machineTravel by remember { mutableStateOf(MachineTravel()) }
    var loadedProgram by remember { mutableStateOf<GCodeProgram?>(null) }
    var toolpathPreview by remember { mutableStateOf<ToolpathPreview?>(null) }

    // Parsing a long NC file can be CPU-intensive. Keep it off the UI thread
    // so loading a program does not freeze tab navigation or touch input.
    LaunchedEffect(loadedProgram) {
        val program = loadedProgram
        toolpathPreview = if (program == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                ToolpathPreviewParser.parse(program)
            }
        }
    }

    // Actions supplied by the connection panel
    var zeroAxisAction by remember {
        mutableStateOf<((Char) -> Unit)?>(null)
    }

    var setAxisAction by remember {
        mutableStateOf<((Char, Double) -> Unit)?>(null)
    }

    var selectWcsAction by remember { mutableStateOf<((String) -> Unit)?>(null) }

    var moveAxisAction by remember {
        mutableStateOf<((Char, Double, CoordinateDisplayMode, MachineUnits) -> Unit)?>(null)
    }

    var incrementalJogAction by remember {
        mutableStateOf<
                ((Char, Double, Double, MachineUnits) -> Unit)?
                >(null)
    }

    var continuousJogStartAction by remember {
        mutableStateOf<
                ((String, Double, MachineUnits) -> Unit)?
                >(null)
    }

    var stopJogAction by remember {
        mutableStateOf<(() -> Unit)?>(null)
    }

    var jogModeConfigurationAction by remember {
        mutableStateOf<((Int, Double, Double) -> Unit)?>(null)
    }

    var wasConnected by remember { mutableStateOf(false) }

    var coordinateCommandBusy by remember {
        mutableStateOf(false)
    }

    var jobStreamer by remember { mutableStateOf<GrblJobStreamer?>(null) }
    var jobState by remember { mutableStateOf(GrblJobStreamer.State.NO_FILE) }
    var jobProgress by remember { mutableStateOf(GrblJobStreamer.Progress()) }
    var jobMessage by remember { mutableStateOf("Select a G-code file to begin.") }
    var consoleMessages by remember { mutableStateOf<List<String>>(emptyList()) }
    var consoleSendAction by remember { mutableStateOf<((String) -> Unit)?>(null) }
    var consoleClearAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    // Incremental jogging step sizes remain independent per axis.
    val axisSteps = remember {
        mutableStateMapOf(
            "X" to "0.375",
            "Y" to "0.375",
            "Z" to "0.375"
        )
    }
    val customStepAxes = remember { mutableStateListOf<String>() }

    var lastIncrementalCommand by remember {
        mutableStateOf("No jog command yet")
    }

    // Convert the shared internal feed rate to the selected display units.
    val displayedFeedRate = if (
        displayUnits == MachineUnits.MILLIMETERS
    ) {
        (jogFeedRateMmMin / 25f).roundToInt() * 25f
    } else {
        (jogFeedRateMmMin / MM_PER_INCH).roundToInt().toFloat()
    }

    val maximumDisplayedFeedRate = if (
        displayUnits == MachineUnits.MILLIMETERS
    ) MAX_FEED_MM_MIN else 98f

    val minimumDisplayedFeedRate = if (
        displayUnits == MachineUnits.MILLIMETERS
    ) 25f else 1f

    fun updateDisplayedFeedRate(value: Float) {
        val increment = if (displayUnits == MachineUnits.MILLIMETERS) 25f else 1f
        val safeValue = (value / increment).roundToInt() * increment
        val clampedValue = safeValue.coerceIn(
            minimumDisplayedFeedRate,
            maximumDisplayedFeedRate
        )
        jogFeedRateMmMin = if (displayUnits == MachineUnits.MILLIMETERS) {
            clampedValue
        } else {
            clampedValue * MM_PER_INCH
        }
    }

    fun stopActiveJog() {
        if (activeJog != null) {
            stopJogAction?.invoke()
            activeJog = null
        }
    }

    val renderMode: @Composable (Int, Modifier) -> Unit = { mode, contentModifier ->
        Box(modifier = contentModifier) {
            when (mode) {
                                    0 -> MPGScreen(
                                        position = mpgPosition,
                                        onPositionChanged = { mpgPosition = it },
                                        resolution = mpgResolution,
                                        onResolutionChanged = { mpgResolution = it },
                                        axis = mpgAxis,
                                        onAxisChanged = { mpgAxis = it },
                                        displayUnits = displayUnits,
                                        onJogRequest = { axis, distance, feedRate, units ->
                                            lastIncrementalCommand = "MPG $axis detent: $distance at $feedRate ($units)"
                                            incrementalJogAction?.invoke(axis, distance, feedRate, units)
                                        },
                                        onJogCancel = { stopJogAction?.invoke() }
                                    )
                                    1 -> UnifiedJogScreen(
                                        activeJog = activeJog,
                                        onJogChanged = { activeJog = it },
                                        speed = displayedFeedRate,
                                        onSpeedChanged = { updateDisplayedFeedRate(it) },
                                        holdToRun = holdToRun,
                                        onHoldToRunChanged = { holdToRun = it; activeJog = null },
                                        incremental = incrementalJogMode,
                                        onIncrementalChanged = { incrementalJogMode = it },
                                        axisSteps = axisSteps,
                                        onStepChanged = { axis, value ->
                                            axisSteps[axis] = value
                                            if (axis !in customStepAxes) customStepAxes.add(axis)
                                        },
                                        displayUnits = displayUnits,
                                        onJogRequest = { direction, feedRate, units ->
                                            lastIncrementalCommand = "Continuous jog requested: $direction at $feedRate ($units)"
                                            continuousJogStartAction?.invoke(direction, feedRate, units)
                                        },
                                        onIncrementalJog = { axis, distance, feedRate, units ->
                                            lastIncrementalCommand = "Requested $axis move: $distance at $feedRate ($units)"
                                            incrementalJogAction?.invoke(axis, distance, feedRate, units)
                                        },
                                        onStopJog = {
                                            lastIncrementalCommand = "Jog stop requested"
                                            stopJogAction?.invoke()
                                        }
                                    )
                                    2 -> Machine3DViewer(
                                        status = machineStatus,
                                        travel = machineTravel,
                                        preview = toolpathPreview,
                                        currentSourceLine = jobProgress.currentSourceLine,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    3 -> Column(
                                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text("Display Units", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            OptionButtons(
                                                options = listOf("Inch", "mm"),
                                                selected = if (displayUnits == MachineUnits.INCHES) "Inch" else "mm",
                                                onSelected = {
                                                    val units = if (it == "Inch") MachineUnits.INCHES else MachineUnits.MILLIMETERS
                                                    if (units != displayUnits) {
                                                        listOf("X", "Y", "Z").forEach { axis ->
                                                            if (axis !in customStepAxes) axisSteps[axis] = if (units == MachineUnits.MILLIMETERS) "10" else "0.375"
                                                        }
                                                    }
                                                    displayUnits = units
                                                    displayUnitsInitialized = true
                                                },
                                                modifier = Modifier.weight(1f), compact = true
                                            )
                                        }
                                        HorizontalDivider()
                                        Text("Work Coordinate System", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        OptionButtons(
                                            options = listOf("G54", "G55", "G56", "G57", "G58", "G59"),
                                            selected = machineStatus.position.activeWcs,
                                            onSelected = { selectWcsAction?.invoke(it) },
                                            modifier = Modifier.fillMaxWidth(), compact = true,
                                            enabled = !coordinateCommandBusy
                                        )
                                        HorizontalDivider()
                                        Text("Go to Position", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        MoveToPositionScreen(
                                            status = machineStatus,
                                            coordinateMode = coordinateDisplayMode,
                                            displayUnits = displayUnits,
                                            enabled = !coordinateCommandBusy,
                                            onMove = { axis, target -> moveAxisAction?.invoke(axis, target, coordinateDisplayMode, displayUnits) },
                                            onMoveToZero = { axis -> moveAxisAction?.invoke(axis, 0.0, coordinateDisplayMode, displayUnits) }
                                        )
                                    }
                                    4 -> GCodeSenderScreen(
                                        streamer = jobStreamer,
                                        state = jobState,
                                        progress = jobProgress,
                                        message = jobMessage,
                                        connected = machineStatus.connected,
                                        initialProgram = loadedProgram,
                                        consoleMessages = consoleMessages,
                                        onSendConsoleCommand = { command -> consoleSendAction?.invoke(command) },
                                        onClearConsole = { consoleClearAction?.invoke() },
                                        onProgramLoaded = { loadedProgram = it }
                                    )
                                }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 42.dp, bottom = 12.dp)
        ) {
            val isLandscape = maxWidth > maxHeight
            val availableWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
            if (!isLandscape) {
                Column(Modifier.fillMaxSize()) {
                    PositionDisplay(
                        status = machineStatus, displayMode = coordinateDisplayMode,
                        onDisplayModeChanged = { coordinateDisplayMode = it },
                        showSelectors = false, showCoordinateModeInTitle = true,
                        displayUnits = displayUnits,
                        onDisplayUnitsChanged = { units ->
                            if (units != displayUnits) listOf("X", "Y", "Z").forEach { axis ->
                                if (axis !in customStepAxes) axisSteps[axis] = if (units == MachineUnits.MILLIMETERS) "10" else "0.375"
                            }
                            displayUnits = units; displayUnitsInitialized = true
                        },
                        zeroXEnabled = !coordinateCommandBusy,
                        onZeroAxis = { axis -> zeroAxisAction?.invoke(axis) },
                        onSetAxis = { axis, value -> setAxisAction?.invoke(axis, value) }
                    )
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))) {
                        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            ModeTab("MPG", selectedMode == 0, Modifier.weight(1f)) { stopActiveJog(); selectedMode = 0 }
                            ModeTab("Jog", selectedMode == 1, Modifier.weight(1f)) { stopActiveJog(); selectedMode = 1 }
                            ModeTab("Position", selectedMode == 3, Modifier.weight(1f)) { stopActiveJog(); selectedMode = 3 }
                            ModeTab("3D", selectedMode == 2, Modifier.weight(1f)) { stopActiveJog(); selectedMode = 2 }
                            ModeTab("G-code", selectedMode == 4, Modifier.weight(1f)) { stopActiveJog(); selectedMode = 4 }
                        }
                        renderMode(selectedMode, Modifier.weight(1f).fillMaxWidth().padding(8.dp)
                            .pointerInput(selectedMode) {
                                var dragTotal = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { dragTotal = 0f },
                                    onHorizontalDrag = { change, amount -> dragTotal += amount; change.consume() },
                                    onDragEnd = {
                                        val tabOrder = listOf(0, 1, 3, 2, 4)
                                        val tabIndex = tabOrder.indexOf(selectedMode).coerceAtLeast(0)
                                        if (dragTotal < -70f) { stopActiveJog(); selectedMode = tabOrder[(tabIndex + 1).coerceAtMost(tabOrder.lastIndex)] }
                                        else if (dragTotal > 70f) { stopActiveJog(); selectedMode = tabOrder[(tabIndex - 1).coerceAtLeast(0)] }
                                    }
                                )
                            })
                    }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxHeight().weight(landscapeSplit).padding(end = 5.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ModeTab("3D", selectedLandscapeView == 2, Modifier.weight(1f)) { selectedLandscapeView = 2 }
                            ModeTab("G-code", selectedLandscapeView == 4, Modifier.weight(1f)) { selectedLandscapeView = 4 }
                        }
                        Surface(Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                            renderMode(selectedLandscapeView, Modifier.fillMaxSize().padding(8.dp))
                        }
                    }
                    Box(Modifier.fillMaxHeight().width(10.dp).pointerInput(availableWidthPx) {
                        detectHorizontalDragGestures { change, dragAmount ->
                            landscapeSplit = (landscapeSplit + dragAmount / availableWidthPx).coerceIn(0.40f, 0.75f)
                            change.consume()
                        }
                    }, contentAlignment = Alignment.Center) {
                        Box(Modifier.width(3.dp).fillMaxHeight(0.72f).clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.outlineVariant))
                    }
                    Column(Modifier.fillMaxHeight().weight(1f - landscapeSplit).padding(start = 5.dp)) {
                        PositionDisplay(
                            status = machineStatus, displayMode = coordinateDisplayMode,
                            onDisplayModeChanged = { coordinateDisplayMode = it },
                            showSelectors = false, showCoordinateModeInTitle = true, compact = true,
                            displayUnits = displayUnits,
                            onDisplayUnitsChanged = { units ->
                                if (units != displayUnits) listOf("X", "Y", "Z").forEach { axis ->
                                    if (axis !in customStepAxes) axisSteps[axis] = if (units == MachineUnits.MILLIMETERS) "10" else "0.375"
                                }
                                displayUnits = units; displayUnitsInitialized = true
                            },
                            zeroXEnabled = !coordinateCommandBusy,
                            onZeroAxis = { axis -> zeroAxisAction?.invoke(axis) },
                            onSetAxis = { axis, value -> setAxisAction?.invoke(axis, value) }
                        )
                        Spacer(Modifier.height(6.dp))
                        Column(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))) {
                            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                ModeTab("MPG", selectedLandscapeMode == 0, Modifier.weight(1f)) { stopActiveJog(); selectedLandscapeMode = 0 }
                                ModeTab("Jog", selectedLandscapeMode == 1, Modifier.weight(1f)) { stopActiveJog(); selectedLandscapeMode = 1 }
                                ModeTab("Position", selectedLandscapeMode == 3, Modifier.weight(1f)) { stopActiveJog(); selectedLandscapeMode = 3 }
                            }
                            renderMode(selectedLandscapeMode, Modifier.weight(1f).fillMaxWidth().padding(8.dp))
                        }
                    }
                }
            }
        }

        if (topPanelExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable {
                        topPanelExpanded = false
                    }
            )
        }

        PendantConnectionPanel(
            modifier = Modifier.align(Alignment.TopCenter),
            expanded = topPanelExpanded,
            onExpandedChange = { topPanelExpanded = it },
                onMachineTravelChanged = { machineTravel = it },
                onMachineStatusChanged = { newStatus ->
                    machineStatus = newStatus

                    if (!newStatus.connected) {
                        wasConnected = false
                        displayUnitsInitialized = false
                    } else {
                        if (!wasConnected) {
                            wasConnected = true
                            displayUnitsInitialized = false
                        }
                        // Adopt controller units once after connecting.
                        // Thereafter the display-units selector is user-owned;
                        // ordinary status reports must not undo a manual choice.
                        if (
                            !displayUnitsInitialized &&
                            newStatus.position.modalStateKnown
                        ) {
                            val controllerUnits = newStatus.position.units
                            if (controllerUnits != displayUnits) {
                                listOf("X", "Y", "Z").forEach { axis ->
                                    if (axis !in customStepAxes) {
                                        axisSteps[axis] = if (controllerUnits == MachineUnits.MILLIMETERS) "10" else "0.375"
                                    }
                                }
                            }
                            displayUnits = controllerUnits
                            displayUnitsInitialized = true
                        }
                    }
                },

                onZeroAxisActionAvailable = { action ->
                    zeroAxisAction = action
                },

                onSetAxisActionAvailable = { action ->
                    setAxisAction = action
                },

                onMoveAxisActionAvailable = { action ->
                    moveAxisAction = action
                },

                onSelectWcsActionAvailable = { action ->
                    selectWcsAction = action
                },

                onIncrementalJogActionAvailable = { action ->
                    incrementalJogAction = action
                },

                onContinuousJogStartActionAvailable = { action ->
                    continuousJogStartAction = action
                },

                onStopJogActionAvailable = { action ->
                    stopJogAction = action
                },

                onJogModeConfigurationAvailable = { action ->
                    jogModeConfigurationAction = action
                },

                onCommandBusyChanged = { busy ->
                    coordinateCommandBusy = busy
                },
                onJobStreamerAvailable = { jobStreamer = it },
                onJobStateChanged = { jobState = it },
                onJobProgressChanged = { jobProgress = it },
                onJobMessageChanged = { jobMessage = it },
                onConsoleMessagesChanged = { consoleMessages = it },
                onConsoleSendActionAvailable = { consoleSendAction = it },
                onConsoleClearActionAvailable = { action -> consoleClearAction = action }
            )



    }
}
