
package com.kreckapps.hapticinterface.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kreckapps.hapticinterface.communication.PendantBluetoothManager
import com.kreckapps.hapticinterface.communication.PendantCommandController
import com.kreckapps.hapticinterface.communication.GrblJobStreamer
import com.kreckapps.hapticinterface.communication.GrblProtocolEngine
import com.kreckapps.hapticinterface.communication.GrblTransport
import com.kreckapps.hapticinterface.communication.PendantUsbSerialManager
import com.kreckapps.hapticinterface.model.MachineStatus
import com.kreckapps.hapticinterface.model.CoordinateDisplayMode
import com.kreckapps.hapticinterface.model.MachineUnits
import com.kreckapps.hapticinterface.model.MachineTravel
import kotlinx.coroutines.delay

private enum class ControllerConnectionType { BLUETOOTH, USB }

@Composable
fun PendantConnectionPanel(
    modifier: Modifier = Modifier,
    onMachineStatusChanged: (MachineStatus) -> Unit,
    onMachineTravelChanged: (MachineTravel) -> Unit,
    onZeroAxisActionAvailable: (((Char) -> Unit)?) -> Unit,
    onSetAxisActionAvailable: (((Char, Double) -> Unit)?) -> Unit,
    onMoveAxisActionAvailable: (((Char, Double, CoordinateDisplayMode, MachineUnits) -> Unit)?) -> Unit,
    onSelectWcsActionAvailable: (((String) -> Unit)?) -> Unit,
    onIncrementalJogActionAvailable:
        (((Char, Double, Double, MachineUnits) -> Unit)?) -> Unit,
    onContinuousJogStartActionAvailable:
        (((String, Double, MachineUnits) -> Unit)?) -> Unit,
    onStopJogActionAvailable: ((() -> Unit)?) -> Unit,
    onJogModeConfigurationAvailable: (((Int, Double, Double) -> Unit)?) -> Unit,
    onCommandBusyChanged: (Boolean) -> Unit,
    onJobStreamerAvailable: (GrblJobStreamer?) -> Unit,
    onJobStateChanged: (GrblJobStreamer.State) -> Unit,
    onJobProgressChanged: (GrblJobStreamer.Progress) -> Unit,
    onJobMessageChanged: (String) -> Unit,
    onConsoleMessagesChanged: (List<String>) -> Unit,
    onConsoleSendActionAvailable: (((String) -> Unit)?) -> Unit,
    onConsoleClearActionAvailable: ((() -> Unit)?) -> Unit,
    expanded: Boolean,
    displayUnits: MachineUnits,
    onDisplayUnitsChanged: (MachineUnits) -> Unit,
    activeWcs: String,
    coordinateCommandBusy: Boolean
) {
    val context = LocalContext.current

    val latestStatusCallback = rememberUpdatedState(onMachineStatusChanged)
    val latestTravelCallback = rememberUpdatedState(onMachineTravelChanged)
    val latestZeroAxisCallback = rememberUpdatedState(onZeroAxisActionAvailable)
    val latestSetAxisCallback = rememberUpdatedState(onSetAxisActionAvailable)
    val latestMoveAxisCallback = rememberUpdatedState(onMoveAxisActionAvailable)
    val latestSelectWcsCallback = rememberUpdatedState(onSelectWcsActionAvailable)
    val latestIncrementalJogCallback =
        rememberUpdatedState(onIncrementalJogActionAvailable)
    val latestContinuousJogCallback =
        rememberUpdatedState(onContinuousJogStartActionAvailable)
    val latestStopJogCallback =
        rememberUpdatedState(onStopJogActionAvailable)
    val latestBusyCallback = rememberUpdatedState(onCommandBusyChanged)
    val latestJobStreamerCallback = rememberUpdatedState(onJobStreamerAvailable)
    val latestJobStateCallback = rememberUpdatedState(onJobStateChanged)
    val latestJobProgressCallback = rememberUpdatedState(onJobProgressChanged)
    val latestJobMessageCallback = rememberUpdatedState(onJobMessageChanged)
    val latestConsoleMessagesCallback = rememberUpdatedState(onConsoleMessagesChanged)

    val bluetoothManager = remember {
        PendantBluetoothManager(context.applicationContext)
    }
    val usbManager = remember {
        PendantUsbSerialManager(context.applicationContext)
    }
    var connectionType by remember { mutableStateOf(ControllerConnectionType.USB) }
    val activeTransport: GrblTransport = if (connectionType == ControllerConnectionType.BLUETOOTH) {
        bluetoothManager
    } else {
        usbManager
    }

    var connectionState by remember {
        mutableStateOf(
            PendantBluetoothManager.ConnectionState.DISCONNECTED
        )
    }

    var connectionMessage by remember {
        mutableStateOf("Not connected")
    }

    var commandBusy by remember {
        mutableStateOf(false)
    }

    val consoleMessages = remember { mutableStateListOf<String>() }
    var machineTravel by remember { mutableStateOf(MachineTravel()) }
    val protocolEngine = remember(activeTransport) {
        GrblProtocolEngine(
            physicalTransport = activeTransport,
            onDiagnostic = { diagnostic -> connectionMessage = diagnostic },
            onTraffic = { entry ->
                fun isRealtimeTraffic(value: String): Boolean =
                    (value.startsWith("← <") && value.contains("|")) ||
                        value.contains("<RT ")

                consoleMessages.add(entry)

                // Status polling is frequent. Keep a short realtime window
                // without allowing it to evict useful command history.
                while (consoleMessages.count { !isRealtimeTraffic(it) } > 300) {
                    val oldestCommand = consoleMessages.indexOfFirst { !isRealtimeTraffic(it) }
                    if (oldestCommand >= 0) consoleMessages.removeAt(oldestCommand) else break
                }
                while (consoleMessages.count { isRealtimeTraffic(it) } > 100) {
                    val oldestRealtime = consoleMessages.indexOfFirst { isRealtimeTraffic(it) }
                    if (oldestRealtime >= 0) consoleMessages.removeAt(oldestRealtime) else break
                }
                latestConsoleMessagesCallback.value(consoleMessages.toList())
            }
        )
    }

    val commandController = remember(protocolEngine) {
        PendantCommandController(
            transport = protocolEngine.endpoint(GrblProtocolEngine.Source.PENDANT),

            onStatusChanged = { newStatus ->
                latestStatusCallback.value(newStatus)
            },

            onMessageChanged = { message ->
                connectionMessage = message
            },

            onBusyChanged = { busy ->
                commandBusy = busy
                // Publish immediately to the parent UI. Do not rely on a
                // later recomposition (such as opening the connection panel)
                // to propagate the enabled state of coordinate controls.
                latestBusyCallback.value(busy)
            }
        )
    }

    val jobStreamer = remember(protocolEngine, commandController) {
        GrblJobStreamer(
            transport = protocolEngine.endpoint(GrblProtocolEngine.Source.JOB),
            onStateChanged = { state ->
                commandController.setJobStreaming(
                    state == GrblJobStreamer.State.STREAMING ||
                        state == GrblJobStreamer.State.PAUSED ||
                        state == GrblJobStreamer.State.TOOL_CHANGE
                )
                latestJobStateCallback.value(state)
            },
            onProgressChanged = { progress -> latestJobProgressCallback.value(progress) },
            onMessage = { message -> latestJobMessageCallback.value(message) },
            onPendingCommandsAbandoned = { reason -> protocolEngine.reset(reason) }
        )
    }

    val consoleSendAction: (String) -> Unit = remember(protocolEngine, jobStreamer) {
        { command: String ->
            if (jobStreamer.currentState == GrblJobStreamer.State.STREAMING ||
                jobStreamer.currentState == GrblJobStreamer.State.PAUSED ||
                jobStreamer.currentState == GrblJobStreamer.State.TOOL_CHANGE
            ) {
                connectionMessage = "Console commands are disabled while a program is running or feed-held."
            } else if (commandController.isBusy) {
                connectionMessage = "Console commands are disabled while a pendant operation is being verified."
            } else if (!protocolEngine.endpoint(GrblProtocolEngine.Source.CONSOLE).sendCommand(command)) {
                connectionMessage = "Console command could not be sent."
            }
        }
    }

    val consoleClearAction: () -> Unit = remember {
        {
            consoleMessages.clear()
            latestConsoleMessagesCallback.value(emptyList())
        }
    }

    // Publish the existing coordinate actions.
    val zeroAxisAction = remember(commandController) {
        { axis: Char ->
            commandController.zeroWorkAxis(axis)
        }
    }

    val setAxisAction = remember(commandController) {
        { axis: Char, value: Double ->
            commandController.setWorkAxis(axis, value)
        }
    }

    val moveAxisAction = remember(commandController) {
        { axis: Char, target: Double, mode: CoordinateDisplayMode, units: MachineUnits ->
            commandController.moveAxisToPosition(axis, target, mode, units)
        }
    }

    val selectWcsAction = remember(commandController) {
        { wcs: String -> commandController.selectWorkCoordinateSystem(wcs) }
    }

    // Publish the incremental jog action.
    val incrementalJogAction = remember(commandController) {
        { axis: Char, distance: Double, feedRate: Double, units: MachineUnits ->
            commandController.jogIncrement(
                axis,
                distance,
                feedRate,
                units
            )
        }
    }

    // Publish the continuous jog start action.
    val continuousJogStartAction = remember(commandController) {
        { direction: String, feedRate: Double, units: MachineUnits ->
            commandController.startContinuousJog(
                direction,
                feedRate,
                units
            )
        }
    }

    val jogModeConfigurationAction = remember(commandController) {
        { mode: Int, stepMm: Double, feedMmMin: Double ->
            commandController.configureJogMode(mode, stepMm, feedMmMin)
        }
    }

    // Publish the jog stop action.
    val stopJogAction = remember(commandController) {
        {
            commandController.stopJog()
        }
    }

    SideEffect {
        latestZeroAxisCallback.value(zeroAxisAction)
        latestSetAxisCallback.value(setAxisAction)
        latestMoveAxisCallback.value(moveAxisAction)
        latestSelectWcsCallback.value(selectWcsAction)
        latestIncrementalJogCallback.value(incrementalJogAction)
        latestContinuousJogCallback.value(continuousJogStartAction)
        latestStopJogCallback.value(stopJogAction)
        onJogModeConfigurationAvailable(jogModeConfigurationAction)
        latestBusyCallback.value(commandBusy)
        latestJobStreamerCallback.value(jobStreamer)
        latestConsoleMessagesCallback.value(consoleMessages.toList())
        onConsoleSendActionAvailable(consoleSendAction)
        onConsoleClearActionAvailable(consoleClearAction)
    }

    // Request Bluetooth permission when needed on Android 12+.
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && connectionType == ControllerConnectionType.BLUETOOTH) {
            bluetoothManager.connect()
        } else if (!granted) {
            connectionMessage = "Bluetooth permission was denied."
        }
    }

    // Route either physical connection into the same protocol engine.
    DisposableEffect(bluetoothManager, usbManager, activeTransport, protocolEngine, commandController, jobStreamer) {
        protocolEngine.setListener(GrblProtocolEngine.Source.PENDANT) { message ->
            commandController.handleMessage(message)
        }
        protocolEngine.setListener(GrblProtocolEngine.Source.JOB) { message ->
            jobStreamer.onMessageReceived(message)
        }
        protocolEngine.setListener(GrblProtocolEngine.Source.CONSOLE) { message ->
            // Capture axis travel values from the controller's $ report.
            val trimmedMessage = message.trim()
            if (trimmedMessage.startsWith("[PARAM:_homed_state=")) {
                val homedValue = trimmedMessage.substringAfter("=").substringBefore("]").toIntOrNull()
                if (homedValue == 0 || homedValue == 1) {
                    commandController.updateHomedState(homedValue == 1)
                }
            }
            val setting = trimmedMessage.removePrefix("$")
            val parts = setting.split("=", limit = 2)
            val settingNumber = parts.getOrNull(0)
            val value = parts.getOrNull(1)?.substringBefore(" ")?.substringBefore("(")?.trim()?.toDoubleOrNull()
            if (settingNumber in setOf("23", "130", "131", "132") && value != null && value.isFinite() && (if (settingNumber == "23") value >= 0.0 && value <= 7.0 else value > 0.0 && value <= 100000.0)) {
                machineTravel = when (settingNumber) {
                    "130" -> machineTravel.copy(xMm = value, xReported = true)
                    "131" -> machineTravel.copy(yMm = value, yReported = true)
                    "132" -> machineTravel.copy(zMm = value, zReported = true)
                    "23" -> machineTravel.copy(homingDirectionMask = value.toInt(), homingDirectionReported = true)
                    else -> machineTravel
                }
                latestTravelCallback.value(machineTravel)
            }
        }

        fun handleConnectionState(
            state: PendantBluetoothManager.ConnectionState,
            message: String
        ) {
            connectionState = state
            connectionMessage = message
            when (state) {
                PendantBluetoothManager.ConnectionState.CONNECTED -> {
                                        commandController.updateConnection(true)
                    commandController.initializeControllerState()
                    // Queue the settings report behind the initial modal handshake.
                    protocolEngine.endpoint(GrblProtocolEngine.Source.CONSOLE).sendCommand("\$\$")
                    protocolEngine.endpoint(GrblProtocolEngine.Source.CONSOLE).sendCommand("\$#=_homed_state")
                }
                PendantBluetoothManager.ConnectionState.DISCONNECTED,
                PendantBluetoothManager.ConnectionState.ERROR -> {
                                        protocolEngine.reset("$connectionType disconnected")
                    commandController.updateConnection(false)
                    jobStreamer.onTransportDisconnected()
                }
                PendantBluetoothManager.ConnectionState.CONNECTING -> Unit
            }
        }

        bluetoothManager.listener = object : PendantBluetoothManager.Listener {
            override fun onConnectionStateChanged(
                state: PendantBluetoothManager.ConnectionState,
                message: String
            ) = handleConnectionState(state, message)

            override fun onMessageReceived(message: String) {
                if (connectionType == ControllerConnectionType.BLUETOOTH) {
                    protocolEngine.onIncoming(message)
                }
            }
        }

        usbManager.listener = object : PendantUsbSerialManager.Listener {
            override fun onConnectionStateChanged(
                state: PendantBluetoothManager.ConnectionState,
                message: String
            ) = handleConnectionState(state, message)

            override fun onMessageReceived(message: String) {
                if (connectionType == ControllerConnectionType.USB) {
                    protocolEngine.onIncoming(message)
                }
            }
        }

        onDispose {
            latestTravelCallback.value(MachineTravel())
            latestZeroAxisCallback.value(null)
            latestSetAxisCallback.value(null)
            latestMoveAxisCallback.value(null)
            latestSelectWcsCallback.value(null)
            latestIncrementalJogCallback.value(null)
            latestContinuousJogCallback.value(null)
            latestStopJogCallback.value(null)
            onJogModeConfigurationAvailable(null)
            latestBusyCallback.value(false)
            latestJobStreamerCallback.value(null)
            onConsoleSendActionAvailable(null)
            onConsoleClearActionAvailable(null)

            protocolEngine.setListener(GrblProtocolEngine.Source.PENDANT, null)
            protocolEngine.setListener(GrblProtocolEngine.Source.JOB, null)
            protocolEngine.setListener(GrblProtocolEngine.Source.CONSOLE, null)
            protocolEngine.reset("Connection panel disposed")
            commandController.releaseResources()
            bluetoothManager.listener = null
            usbManager.listener = null
        }
    }

    DisposableEffect(bluetoothManager, usbManager) {
        onDispose {
            bluetoothManager.release()
            usbManager.release()
        }
    }

    // Position polling is independent of modal-state synchronization.
    // $G is requested only during the controlled connection/WCS handshakes,
    // when the normal protocol stream is active.
    LaunchedEffect(connectionState) {
        if (
            connectionState ==
            PendantBluetoothManager.ConnectionState.CONNECTED
        ) {
            while (true) {
                activeTransport.sendRealtime('?')
                delay(100)
            }
        }
    }

    fun connectOrDisconnect() {
        if (
            connectionState ==
            PendantBluetoothManager.ConnectionState.CONNECTED
        ) {
            if (connectionType == ControllerConnectionType.BLUETOOTH) {
                bluetoothManager.disconnect()
            } else {
                usbManager.disconnect()
            }
            return
        }

        if (
            connectionState ==
            PendantBluetoothManager.ConnectionState.CONNECTING
        ) {
            return
        }

        val permissionGranted =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    context.checkSelfPermission(
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED

        if (connectionType == ControllerConnectionType.USB) {
            usbManager.connect()
        } else if (permissionGranted) {
            bluetoothManager.connect()
        } else {
            permissionLauncher.launch(
                Manifest.permission.BLUETOOTH_CONNECT
            )
        }
    }

    if (expanded) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(12.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PanelSectionTitle(
                text = "Settings",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = connectionType == ControllerConnectionType.USB,
                    onClick = {
                        if (connectionState == PendantBluetoothManager.ConnectionState.DISCONNECTED ||
                            connectionState == PendantBluetoothManager.ConnectionState.ERROR
                        ) {
                            connectionType = ControllerConnectionType.USB
                            connectionState = PendantBluetoothManager.ConnectionState.DISCONNECTED
                            connectionMessage = "USB selected."
                        }
                    },
                    enabled = connectionState != PendantBluetoothManager.ConnectionState.CONNECTED &&
                        connectionState != PendantBluetoothManager.ConnectionState.CONNECTING,
                    label = { Text("USB") }
                )
                FilterChip(
                    selected = connectionType == ControllerConnectionType.BLUETOOTH,
                    onClick = {
                        if (connectionState == PendantBluetoothManager.ConnectionState.DISCONNECTED ||
                            connectionState == PendantBluetoothManager.ConnectionState.ERROR
                        ) {
                            connectionType = ControllerConnectionType.BLUETOOTH
                            connectionState = PendantBluetoothManager.ConnectionState.DISCONNECTED
                            connectionMessage = "Bluetooth selected."
                        }
                    },
                    enabled = connectionState != PendantBluetoothManager.ConnectionState.CONNECTED &&
                        connectionState != PendantBluetoothManager.ConnectionState.CONNECTING,
                    label = { Text("Bluetooth") }
                )
            }
            if (connectionType == ControllerConnectionType.USB &&
                connectionState != PendantBluetoothManager.ConnectionState.CONNECTED
            ) {
                Text(
                    "Connect the tablet directly to the controller using a data-capable USB cable or OTG adapter. The controller may reboot when USB serial opens.",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (connectionState) {
                    PendantBluetoothManager.ConnectionState.CONNECTING -> {
                        PanelActionChip(
                            text = "Connecting…",
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.weight(1f),
                            containerColor = PendantColors.actionNeutralContainer,
                            labelColor = PendantColors.onActionNeutralContainer,
                            minHeight = 48.dp
                        )
                    }
                    PendantBluetoothManager.ConnectionState.CONNECTED -> {
                        PanelActionChip(
                            text = "Disconnect",
                            onClick = { connectOrDisconnect() },
                            modifier = Modifier.weight(1f),
                            containerColor = PendantColors.actionDangerContainer,
                            labelColor = PendantColors.onActionDangerContainer,
                            minHeight = 48.dp
                        )
                    }
                    else -> {
                        PanelActionChip(
                            text = "Connect",
                            onClick = { connectOrDisconnect() },
                            modifier = Modifier.weight(1f),
                            containerColor = PendantColors.actionPrimaryContainer,
                            labelColor = PendantColors.onActionPrimaryContainer,
                            minHeight = 48.dp
                        )
                    }
                }
                PanelActionChip(
                    text = "Home Machine",
                    onClick = { commandController.homeMachine() },
                    modifier = Modifier.weight(1f),
                    containerColor = PendantColors.actionSecondaryContainer,
                    labelColor = PendantColors.onActionSecondaryContainer,
                    minHeight = 48.dp
                )
            }

            HorizontalDivider()
            PanelSectionTitle(
                text = "Display Units",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
            OptionButtons(
                options = listOf("Inch", "mm"),
                selected = if (displayUnits == MachineUnits.INCHES) "Inch" else "mm",
                onSelected = {
                    onDisplayUnitsChanged(if (it == "Inch") MachineUnits.INCHES else MachineUnits.MILLIMETERS)
                },
                modifier = Modifier.fillMaxWidth(),
                compact = true
            )
            HorizontalDivider()
            PanelSectionTitle(
                text = "Work Coordinate System",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
            OptionButtons(
                options = listOf("G54", "G55", "G56", "G57", "G58", "G59"),
                selected = activeWcs,
                onSelected = { selectWcsAction(it) },
                modifier = Modifier.fillMaxWidth(),
                compact = true,
                enabled = !coordinateCommandBusy && connectionState == PendantBluetoothManager.ConnectionState.CONNECTED
            )
            HorizontalDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Connection: $connectionMessage",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (commandBusy) {
                    Text(
                        "Pendant operation in progress…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}