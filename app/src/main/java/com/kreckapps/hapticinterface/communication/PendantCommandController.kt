
package com.kreckapps.hapticinterface.communication

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.kreckapps.hapticinterface.model.MachineStatus
import com.kreckapps.hapticinterface.model.MachineUnits
import com.kreckapps.hapticinterface.model.CoordinateDisplayMode
import com.kreckapps.hapticinterface.model.DistanceMode
import java.math.BigDecimal
import kotlin.math.abs

/**
 * Schedules controller-operation timeouts. Injectable so command-format tests
 * can exercise the controller without Android's main Looper.
 */
interface PendantCommandTimeoutScheduler {
    fun schedule(delayMillis: Long, action: () -> Unit)
    fun cancel()
    fun cancelAll()
}

private class MainThreadPendantTimeoutScheduler : PendantCommandTimeoutScheduler {
    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    override fun schedule(delayMillis: Long, action: () -> Unit) {
        cancel()
        pending = Runnable(action)
        handler.postDelayed(pending!!, delayMillis)
    }

    override fun cancel() {
        pending?.let(handler::removeCallbacks)
        pending = null
    }

    override fun cancelAll() {
        handler.removeCallbacksAndMessages(null)
        pending = null
    }
}

class PendantCommandController(
    private val transport: GrblTransport,
    private val mpgTransport: GrblTransport = transport,
    private val onStatusChanged: (MachineStatus) -> Unit,
    private val onMessageChanged: (String) -> Unit,
    private val onBusyChanged: (Boolean) -> Unit,
    private val timeoutScheduler: PendantCommandTimeoutScheduler =
        MainThreadPendantTimeoutScheduler()
) {

    private enum class Stage {
        IDLE,
        WAITING_FOR_INITIAL_MODAL,
        WAITING_FOR_GO_TO_ZERO_MODAL_REPORT,
        WAITING_FOR_DISTANCE_MODE_RESTORE,
        WAITING_FOR_DISTANCE_MODE_VERIFY,
        WAITING_FOR_COMMAND,
        WAITING_FOR_MODAL_REPORT,
        WAITING_FOR_POSITION_REPORT,
        WAITING_FOR_HOMING_REPORT
    }

    private enum class Operation {
        SELECT_WCS,
        ZERO_AXIS,
        SET_AXIS,
        GO_TO_ZERO_AXIS,
        GO_TO_POSITION,
        HOME_MACHINE
    }
    companion object {
        private val VALID_WCS = listOf(
            "G54", "G55", "G56",
            "G57", "G58", "G59"
        )

        private val VALID_AXES = listOf('X', 'Y', 'Z')

        private const val JOG_CANCEL = 0x85

        private const val POSITION_TOLERANCE = 0.001

        private const val CONTINUOUS_JOG_DISTANCE_MM = 220.0

        private const val MAX_FEED_MM_MIN = 2500.0
        private const val MM_PER_INCH = 25.4
    }

    private var stage = Stage.IDLE
    private var currentStatus = MachineStatus()

    private var operation: Operation? = null
    private var requestedWcs: String? = null
    private var requestedAxis: Char? = null
    private var requestedValue: Double? = null
    private var requestedFeedRateMmMin: Double? = null
    private var originalDistanceMode: DistanceMode? = null
    private var requestedCoordinateMode: CoordinateDisplayMode = CoordinateDisplayMode.WORK

    // True while the continuous direction key is held by the UI.
    private var continuousJogActive = false
    private val mpgJogQueue = MpgJogCommandQueue(
        mpgTransport,
        onMessage = onMessageChanged,
        onTrace = { event -> Log.d("MPG_DIAG", event) }
    )

    // Blocks operations until the controller's modal state has been read.
    private var controlStateUncertain = false
    private var jobStreaming = false

    val isBusy: Boolean
        get() = stage != Stage.IDLE

    fun setJobStreaming(active: Boolean) {
        jobStreaming = active
    }

    fun updateHomedState(homed: Boolean) {
        currentStatus = currentStatus.copy(homed = homed)
        onStatusChanged(currentStatus)
    }

    // ------------------------------------------------
    // Connection and incoming messages
    // ------------------------------------------------

    fun updateConnection(connected: Boolean) {
        currentStatus = currentStatus.copy(
            connected = connected,
            // No MPG/keypad mode handover is used by the direct serial sender.
            pendantInControl = null,
            homed = null,
            machineState = if (connected) {
                currentStatus.machineState
            } else {
                "Disconnected"
            },
            // Do not reuse the previous connection's G20/G21 state. The
            // fresh $G report must establish units for this connection.
            position = if (connected) {
                currentStatus.position.copy(
                    modalStateKnown = false,
                    distanceMode = null,
                    machinePositionKnown = false,
                    wcoX = null,
                    wcoY = null,
                    wcoZ = null
                )
            } else {
                currentStatus.position
            }
        )

        onStatusChanged(currentStatus)

        if (!connected && stage != Stage.IDLE) {
            cancelTimeout()
            clearOperationState()
            stage = Stage.IDLE
            controlStateUncertain = true
            onBusyChanged(false)

            onMessageChanged(
                "Connection lost during pendant operation. " +
                        "Controller mode is uncertain. Check the controller."
            )
        }
    }

    /**
     * Establish the controller's modal state on each serial connection before
     * enabling controls that depend on the active units or distance mode.
     */
    fun initializeControllerState() {
        if (!currentStatus.connected || stage != Stage.IDLE) return

        controlStateUncertain = true
        stage = Stage.WAITING_FOR_INITIAL_MODAL
        onBusyChanged(true)
        onMessageChanged("Synchronizing with grblHAL...")

        // grblHAL may not emit a startup banner when a sender connects.
        // Request a full real-time report, then query the parser modal state.
        if (!transport.sendRealtime(0x87.toChar())) {
            markControlUncertain("Could not request controller status.")
            return
        }
        if (!transport.sendCommand("\$I+")) {
            markControlUncertain("Could not request grblHAL capability information.")
            return
        }
        if (!transport.sendCommand("\$G")) {
            markControlUncertain("Could not request controller modal state.")
            return
        }

        startTimeout(4000) {
            markControlUncertain("Timed out synchronizing controller state.")
        }
    }

    fun handleMessage(message: String) {
        when {
            message.startsWith("<") -> {
                handleStatusReport(message)
            }

            message.startsWith("[GC:") -> {
                handleModalReport(message)
            }

            message == "ok" -> {
                handleCommandAccepted()
            }

            message.startsWith("error:") -> {
                handleCommandError(message)
            }
        }
    }

    // ------------------------------------------------
    // Work coordinate system selection
    // ------------------------------------------------

    fun selectWorkCoordinateSystem(wcs: String) {
        if (wcs !in VALID_WCS) {
            onMessageChanged("Invalid coordinate system.")
            return
        }

        if (!canStartOperation()) return

        if (currentStatus.position.activeWcs == wcs) {
            onMessageChanged("$wcs is already active.")
            return
        }

        operation = Operation.SELECT_WCS
        requestedWcs = wcs
        requestedAxis = null
        requestedValue = null

        beginControlHandover("Requesting pendant control...")
    }

    // ------------------------------------------------
    // Zero work-coordinate axes
    // ------------------------------------------------

    fun zeroWorkAxis(axis: Char) {
        val normalizedAxis = axis.uppercaseChar()

        if (normalizedAxis !in VALID_AXES) {
            onMessageChanged("Invalid axis.")
            return
        }

        if (!canStartOperation()) return

        val wcs = currentStatus.position.activeWcs

        if (wcs !in VALID_WCS) {
            onMessageChanged("Active work coordinate system is invalid.")
            return
        }

        operation = Operation.ZERO_AXIS
        requestedWcs = wcs
        requestedAxis = normalizedAxis
        requestedValue = 0.0

        beginControlHandover(
            "Requesting pendant control to zero $normalizedAxis..."
        )
    }

    // ------------------------------------------------
    // Set work-coordinate axes
    // ------------------------------------------------

    fun setWorkAxis(axis: Char, value: Double) {
        val normalizedAxis = axis.uppercaseChar()

        if (normalizedAxis !in VALID_AXES) {
            onMessageChanged("Invalid axis.")
            return
        }

        if (!value.isFinite()) {
            onMessageChanged("Please enter a valid coordinate value.")
            return
        }

        if (!canStartOperation()) return

        val wcs = currentStatus.position.activeWcs

        if (wcs !in VALID_WCS) {
            onMessageChanged("Active work coordinate system is invalid.")
            return
        }

        operation = Operation.SET_AXIS
        requestedWcs = wcs
        requestedAxis = normalizedAxis
        // Keep requested coordinates in millimeters internally, matching
        // the units used by incoming MPos/WPos status reports.
        requestedValue = toMillimeters(value, currentStatus.position.units)

        beginControlHandover(
            "Requesting pendant control to set $normalizedAxis..."
        )
    }

    // ------------------------------------------------
    // Absolute rapid moves in the currently displayed coordinate system
    // ------------------------------------------------

    fun moveAxisToPosition(
        axis: Char,
        target: Double,
        coordinateMode: CoordinateDisplayMode,
        displayUnits: MachineUnits
    ) {
        val normalizedAxis = axis.uppercaseChar()
        if (normalizedAxis !in VALID_AXES) {
            onMessageChanged("Invalid axis.")
            return
        }
        if (!target.isFinite()) {
            onMessageChanged("Please enter a valid target coordinate.")
            return
        }
        if (!canStartOperation()) return
        if (currentStatus.machineState != "Idle") {
            onMessageChanged("Absolute positioning moves are available only while Idle.")
            return
        }
        if (!currentStatus.position.modalStateKnown ||
            currentStatus.position.distanceMode == null
        ) {
            onMessageChanged("Controller modal state is not known. Synchronize before moving.")
            return
        }
        if (coordinateMode == CoordinateDisplayMode.WORK &&
            currentStatus.position.activeWcs !in VALID_WCS
        ) {
            onMessageChanged("Active work coordinate system is invalid.")
            return
        }

        operation = Operation.GO_TO_POSITION
        requestedWcs = currentStatus.position.activeWcs
        requestedAxis = normalizedAxis
        requestedValue = toMillimeters(target, displayUnits)
        requestedCoordinateMode = coordinateMode
        beginControlHandover("Requesting pendant control for $normalizedAxis rapid move...")
    }

    // ------------------------------------------------
    // Home machine
    // ------------------------------------------------

    fun homeMachine() {
        if (!canStartOperation()) return
        if (currentStatus.machineState != "Idle") {
            onMessageChanged("Homing is available only while Idle.")
            return
        }

        operation = Operation.HOME_MACHINE
        requestedWcs = null
        requestedAxis = null
        requestedValue = null

        beginControlHandover(
            "Requesting pendant control to start homing..."
        )
    }

    // ------------------------------------------------
    // Direct and queued grblHAL jogging
    // ------------------------------------------------

    /**
     * Sends one fixed-distance incremental jog. The MPG test option routes it
     * through a separate acknowledgement-driven queue.
     */
    fun jogIncrement(
        axis: Char,
        distance: Double,
        feedRate: Double,
        units: MachineUnits,
        queuedMpgTest: Boolean = false
    ) {
        val detentTimeMs = System.nanoTime() / 1_000_000L
        Log.d("MPG_DIAG", "DETENT t=${detentTimeMs}ms axis=${axis.uppercaseChar()} distance=$distance feed=$feedRate units=$units queued=$queuedMpgTest")
        val normalizedAxis = axis.uppercaseChar()
        if (normalizedAxis !in VALID_AXES) {
            onMessageChanged("Invalid jog axis.")
            return
        }
        if (!distance.isFinite() || distance == 0.0 ||
            !validateJogDistance(distance, units) ||
            !validateFeedRate(feedRate, units)) return
        if (!canSendDirectJog()) return

        val distanceMm = toMillimeters(abs(distance), units)
        val feedRateMmMin = toMillimeters(feedRate, units)
            .coerceAtMost(MAX_FEED_MM_MIN)
        if (queuedMpgTest) {
            mpgJogQueue.enqueue(
                buildGrblJogCommand(normalizedAxis, distance < 0.0, distanceMm, feedRateMmMin)
            )
        } else {
            sendGrblJog(
                axis = normalizedAxis,
                negative = distance < 0.0,
                distanceMm = distanceMm,
                feedRateMmMin = feedRateMmMin,
                continuous = false
            )
        }
    }

    /**
     * Continuous mode uses a long finite grblHAL jog. Releasing the direction
     * control sends grblHAL's realtime jog-cancel byte.
     */
    fun startContinuousJog(
        direction: String,
        feedRate: Double,
        units: MachineUnits
    ) {
        val normalized = direction.trim().uppercase()
        if (normalized.length != 2 ||
            (normalized[0] != '+' && normalized[0] != '-') ||
            normalized[1] !in VALID_AXES) {
            onMessageChanged("Invalid jog direction.")
            return
        }
        if (!validateFeedRate(feedRate, units) || !canSendDirectJog()) return

        continuousJogActive = true

        sendGrblJog(
            axis = normalized[1],
            negative = normalized[0] == '-',
            distanceMm = CONTINUOUS_JOG_DISTANCE_MM,
            feedRateMmMin = toMillimeters(feedRate, units)
                .coerceAtMost(MAX_FEED_MM_MIN),
            continuous = true
        )
    }

    /**
     * Releasing a continuous jog sends cancel immediately. Controller status
     * reports are deliberately not part of the jog command pipeline.
     */
    fun stopJog() {
        // Send jog cancel even if the latest status report is stale.
        continuousJogActive = false
        if (!currentStatus.connected) {
            onMessageChanged("Cannot send jog cancel: pendant is disconnected.")
            return
        }

        if (!mpgJogQueue.cancel()) {
            if (transport.sendRealtimeByte(JOG_CANCEL)) {
                onMessageChanged("Jog cancel sent.")
            } else {
                onMessageChanged("Could not send jog cancel.")
            }
        }
    }

    private fun canSendDirectJog(): Boolean {
        if (!currentStatus.connected) {
            onMessageChanged("Controller is not connected.")
            return false
        }
        if (jobStreaming &&
            currentStatus.machineState != "Tool" &&
            currentStatus.machineState != "Jog"
        ) {
            onMessageChanged("Pendant controls are locked while a G-code job is active, except during M6 tool changes.")
            return false
        }
        if (controlStateUncertain) {
            onMessageChanged("Controller state is not synchronized yet.")
            return false
        }
        if (stage != Stage.IDLE || operation != null) {
            onMessageChanged("Another pendant operation is in progress.")
            return false
        }
        if (currentStatus.machineState != "Idle" &&
            currentStatus.machineState != "Tool" &&
            currentStatus.machineState != "Jog"
        ) {
            onMessageChanged("Jogging is available only while Idle, already jogging, or during an M6 tool change.")
            return false
        }
        return true
    }

    private fun sendGrblJog(
        axis: Char,
        negative: Boolean,
        distanceMm: Double,
        feedRateMmMin: Double,
        continuous: Boolean
    ) {
        // Use grblHAL's standard jog parser on the main serial stream.
        val command = buildGrblJogCommand(axis, negative, distanceMm, feedRateMmMin)

        if (!transport.sendCommand(command)) {
            onMessageChanged("Failed to send grblHAL jog command.")
            return
        }
        onMessageChanged(if (continuous) "Continuous $axis jog started." else "$axis step jog sent.")
    }

    private fun buildGrblJogCommand(
        axis: Char,
        negative: Boolean,
        distanceMm: Double,
        feedRateMmMin: Double
    ): String {
        // $J= commands are incremental regardless of the active G90/G91 mode.
        val modalUnits = currentStatus.position.units
        val distance = if (modalUnits == MachineUnits.INCHES) {
            distanceMm / MM_PER_INCH
        } else distanceMm
        val feed = if (modalUnits == MachineUnits.INCHES) {
            feedRateMmMin / MM_PER_INCH
        } else feedRateMmMin
        val signedDistance = if (negative) -distance else distance
        return "\$J=G91 $axis${formatNumber(signedDistance)} F${formatNumber(feed)}"
    }

    /** MPG-source acknowledgements are routed independently from job acknowledgements. */
    fun handleMpgResponse(response: String) {
        mpgJogQueue.handleResponse(response)
    }

    fun resetMpgQueue() {
        mpgJogQueue.reset()
    }

    // ------------------------------------------------
    // Common operation checks
    // ------------------------------------------------

    private fun canStartOperation(): Boolean {
        if (stage != Stage.IDLE) {
            onMessageChanged("Another pendant operation is in progress.")
            return false
        }
        if (controlStateUncertain) {
            onMessageChanged("Controller state is not synchronized yet.")
            return false
        }
        if (!currentStatus.connected) {
            onMessageChanged("Controller is not connected.")
            return false
        }
        if (jobStreaming && currentStatus.machineState != "Tool") {
            onMessageChanged("Pendant controls are locked while a G-code job is active, except during M6 tool changes.")
            return false
        }
        if (currentStatus.machineState != "Idle" &&
            currentStatus.machineState != "Tool"
        ) {
            onMessageChanged("This control is available only while Idle or during an M6 tool change.")
            return false
        }
        return true
    }

    private fun validateJogDistance(
        distance: Double,
        units: MachineUnits
    ): Boolean {
        val distanceMm = toMillimeters(abs(distance), units)
        if (distanceMm < 0.001 || distanceMm > 1000.0) {
            onMessageChanged(
                "Jog distance must be between 0.001 and 1000 mm " +
                        "(0.00004 and 39.37 inches)."
            )
            return false
        }
        return true
    }

    private fun validateFeedRate(
        feedRate: Double,
        units: MachineUnits
    ): Boolean {
        if (!feedRate.isFinite() || feedRate <= 0.0) {
            onMessageChanged("Feed rate must be greater than zero.")
            return false
        }

        // Compare feed rate in the controller's internal mm/min units.
        // The inch slider is capped at 98 in/min (2489.2 mm/min).
        val feedRateMmMin = toMillimeters(feedRate, units)
        if (feedRateMmMin > MAX_FEED_MM_MIN + 0.001) {
            val maximum = if (units == MachineUnits.MILLIMETERS) {
                MAX_FEED_MM_MIN
            } else {
                98.0
            }
            onMessageChanged(
                "Feed rate exceeds the pendant limit of " +
                        "${formatNumber(maximum)} ${unitName(units)}/min."
            )
            return false
        }

        return true
    }

    // ------------------------------------------------
    // Begin a serialized pendant operation
    // ------------------------------------------------

    private fun beginControlHandover(message: String) {
        // There is no MPG/keypad handover on the main grblHAL serial stream.
        // Commands are sent directly and serialized by this controller.
        onBusyChanged(true)
        onMessageChanged(message)
        sendPendingCommand()
    }

    // ------------------------------------------------
    // Incoming status report
    // ------------------------------------------------

    private fun handleStatusReport(report: String) {
        val updated = GrblStatusParser.parseStatusReport(
            report,
            currentStatus
        ) ?: return

        currentStatus = updated
        onStatusChanged(currentStatus)

        when (stage) {
            Stage.WAITING_FOR_MODAL_REPORT -> {
                if (currentStatus.position.activeWcs == requestedWcs) {
                    releaseControl(
                        "$requestedWcs selected successfully."
                    )
                }
            }

            Stage.WAITING_FOR_POSITION_REPORT -> {
                verifyRequestedAxis()
            }

            Stage.WAITING_FOR_HOMING_REPORT -> {
                when (currentStatus.machineState) {
                    "Idle" -> {
                        releaseControl("Homing cycle completed.")
                    }

                    "Alarm" -> {
                        releaseControl(
                            "Homing ended in an alarm state. " +
                                    "Check the controller."
                        )
                    }
                }
            }

            else -> Unit
        }
    }

    // ------------------------------------------------
    // Incoming modal report
    // ------------------------------------------------

    private fun handleModalReport(report: String) {
        currentStatus = GrblStatusParser.parseModalReport(
            report,
            currentStatus
        )

        onStatusChanged(currentStatus)

        if (stage == Stage.WAITING_FOR_GO_TO_ZERO_MODAL_REPORT) {
            val mode = currentStatus.position.distanceMode
            if (mode == null) {
                markControlUncertain("Controller did not report G90/G91. Move was not started.")
            } else {
                originalDistanceMode = mode
                sendGoToZeroMove()
            }
            return
        }

        if (stage == Stage.WAITING_FOR_DISTANCE_MODE_VERIFY) {
            if (currentStatus.position.distanceMode == DistanceMode.INCREMENTAL) {
                releaseControl("Rapid move completed; original G91 mode restored and verified.")
            } else {
                markControlUncertain("Controller did not confirm restoration of G91. Check controller mode.")
            }
            return
        }

        if (stage == Stage.WAITING_FOR_INITIAL_MODAL &&
            currentStatus.position.modalStateKnown
        ) {
            controlStateUncertain = false
            releaseControl("Controller units synchronized.")
            return
        }

        if (
            stage == Stage.WAITING_FOR_MODAL_REPORT &&
            currentStatus.position.activeWcs == requestedWcs
        ) {
            releaseControl(
                "$requestedWcs selected successfully."
            )
        }
    }

    // ------------------------------------------------
    // Send coordinate / homing command
    // ------------------------------------------------

    private fun sendPendingCommand() {
        if (operation == Operation.GO_TO_ZERO_AXIS || operation == Operation.GO_TO_POSITION) {
            stage = Stage.WAITING_FOR_GO_TO_ZERO_MODAL_REPORT
            onMessageChanged("Checking G90/G91 before absolute rapid move...")
            if (!transport.sendCommand("\$G")) {
                releaseControl("Could not read the current G90/G91 mode. Go to zero was not started.")
                return
            }
            startTimeout(4000) {
                releaseControl("Timed out reading G90/G91. Go to zero was not started.")
            }
            return
        }

        stage = Stage.WAITING_FOR_COMMAND

        val command = when (operation) {
            Operation.SELECT_WCS -> {
                val wcs = requestedWcs ?: return

                onMessageChanged(
                    "Pendant has control. Selecting $wcs..."
                )

                wcs
            }

            Operation.ZERO_AXIS,
            Operation.SET_AXIS,
            Operation.GO_TO_ZERO_AXIS, Operation.GO_TO_POSITION -> {
                val wcs = requestedWcs ?: return

                val pNumber = when (wcs) {
                    "G54" -> 1
                    "G55" -> 2
                    "G56" -> 3
                    "G57" -> 4
                    "G58" -> 5
                    "G59" -> 6
                    else -> {
                        releaseControl("Invalid work coordinate system.")
                        return
                    }
                }

                val axis = requestedAxis ?: run {
                    releaseControl("No axis was selected.")
                    return
                }

                val value = requestedValue ?: run {
                    releaseControl("No coordinate value was supplied.")
                    return
                }

                // G10 L20 uses the controller's modal G20/G21 units,
                // while requestedValue is kept in millimeters for status
                // verification.
                val commandValue = if (
                    operation == Operation.SET_AXIS &&
                    currentStatus.position.units == MachineUnits.INCHES
                ) value / MM_PER_INCH else value
                val formattedValue = BigDecimal.valueOf(commandValue)
                    .stripTrailingZeros()
                    .toPlainString()

                if (operation == Operation.ZERO_AXIS) {
                    onMessageChanged(
                        "Pendant has control. Zeroing $wcs $axis..."
                    )
                } else {
                    onMessageChanged(
                        "Pendant has control. Setting $wcs $axis " +
                                "to $formattedValue..."
                    )
                }

                "G10 L20 P$pNumber $axis$formattedValue"
            }

            Operation.HOME_MACHINE -> {
                onMessageChanged(
                    "Pendant has control. Homing machine..."
                )
                "\$H"
            }

            else -> return
        }

        if (!transport.sendCommand(command)) {
            releaseControl("Failed to send controller command.")
            return
        }

        startTimeout(5000) {
            releaseControl(
                "Timed out waiting for the controller response."
            )
        }
    }

    private fun sendGoToZeroMove() {
        val axis = requestedAxis ?: run {
            releaseControl("No axis was selected.")
            return
        }
        val targetMm = requestedValue ?: run {
            releaseControl("No target coordinate was supplied.")
            return
        }
        val target = if (currentStatus.position.units == MachineUnits.INCHES) {
            targetMm / MM_PER_INCH
        } else targetMm
        val coordinateCommand = if (requestedCoordinateMode == CoordinateDisplayMode.MACHINE) {
            "G53 G0 $axis${formatNumber(target)}"
        } else {
            "G0 $axis${formatNumber(target)}"
        }
        stage = Stage.WAITING_FOR_COMMAND
        val coordinateLabel = if (requestedCoordinateMode == CoordinateDisplayMode.MACHINE) {
            "machine"
        } else {
            "work (${requestedWcs})"
        }
        onMessageChanged("Pendant has control. Rapid moving $axis to ${formatNumber(target)} in $coordinateLabel coordinates...")
        if (!transport.sendCommand("G90 $coordinateCommand")) {
            restoreDistanceModeOrMarkUncertain("Failed to send absolute rapid move.")
            return
        }
        startTimeout(600000) {
            markControlUncertain("Timed out waiting for rapid move. Check position and G90/G91 before continuing.")
        }
    }

    private fun restoreDistanceModeOrMarkUncertain(message: String) {
        if (originalDistanceMode == DistanceMode.INCREMENTAL) {
            stage = Stage.WAITING_FOR_DISTANCE_MODE_RESTORE
            onMessageChanged("$message Attempting to restore G91...")
            if (!transport.sendCommand("G91")) {
                markControlUncertain("$message Could not restore G91. Check controller mode.")
                return
            }
            startTimeout(4000) {
                markControlUncertain("$message Timed out restoring G91. Check controller mode.")
            }
        } else {
            releaseControl(message)
        }
    }

    private fun toMillimeters(value: Double, units: MachineUnits): Double =
        if (units == MachineUnits.MILLIMETERS) value else value * MM_PER_INCH

    // ------------------------------------------------
    // Command acknowledgement
    // ------------------------------------------------

    private fun handleCommandAccepted() {
        if (stage == Stage.WAITING_FOR_DISTANCE_MODE_RESTORE) {
            stage = Stage.WAITING_FOR_DISTANCE_MODE_VERIFY
            onMessageChanged("G91 accepted. Verifying restored distance mode...")
            if (!transport.sendCommand("\$G")) {
                markControlUncertain("G91 was accepted, but its restoration could not be verified. Check controller mode.")
                return
            }
            startTimeout(4000) {
                markControlUncertain("Timed out verifying restored G91. Check controller mode.")
            }
            return
        }
        if (stage != Stage.WAITING_FOR_COMMAND) return

        when (operation) {
            Operation.SELECT_WCS -> {
                stage = Stage.WAITING_FOR_MODAL_REPORT

                onMessageChanged(
                    "Command accepted. Verifying coordinate system..."
                )

                if (!transport.sendCommand("\$G")) {
                    releaseControl(
                        "Could not verify the active coordinate system."
                    )
                    return
                }

                startTimeout(4000) {
                    releaseControl(
                        "Timed out verifying the active coordinate system."
                    )
                }
            }

            Operation.ZERO_AXIS,
            Operation.SET_AXIS,
            Operation.GO_TO_ZERO_AXIS,
            Operation.GO_TO_POSITION -> {
                stage = Stage.WAITING_FOR_POSITION_REPORT

                val axis = requestedAxis ?: '?'

                onMessageChanged(
                    "Coordinate command accepted. Verifying $axis position..."
                )

                if (!transport.sendRealtime('?')) {
                    releaseControl(
                        "Could not request position verification."
                    )
                    return
                }

                startTimeout(if (operation == Operation.GO_TO_ZERO_AXIS || operation == Operation.GO_TO_POSITION) 600000 else 4000) {
                    if (operation == Operation.GO_TO_ZERO_AXIS || operation == Operation.GO_TO_POSITION) {
                        markControlUncertain("Timed out waiting for the rapid move to finish. Check position and G90/G91 before continuing.")
                    } else {
                        releaseControl(
                            "Timed out verifying the $axis coordinate."
                        )
                    }
                }
            }

            Operation.HOME_MACHINE -> {
                stage = Stage.WAITING_FOR_HOMING_REPORT

                onMessageChanged(
                    "Homing command accepted. Verifying machine state..."
                )

                if (!transport.sendRealtime('?')) {
                    releaseControl(
                        "Could not request homing status."
                    )
                    return
                }

                startTimeout(120000) {
                    releaseControl(
                        "Homing was accepted, but its final state " +
                                "could not be confirmed."
                    )
                }
            }

            else -> Unit
        }
    }

    // ------------------------------------------------
    // Verify requested work coordinate
    // ------------------------------------------------

    private fun verifyRequestedAxis() {
        if (stage != Stage.WAITING_FOR_POSITION_REPORT) return

        if (currentStatus.position.activeWcs != requestedWcs) {
            return
        }

        val axis = requestedAxis ?: return
        val expectedValue = requestedValue ?: return

        val actualValue = if (requestedCoordinateMode == CoordinateDisplayMode.MACHINE) {
            when (axis) {
                'X' -> currentStatus.position.machineX
                'Y' -> currentStatus.position.machineY
                'Z' -> currentStatus.position.machineZ
                else -> return
            }
        } else {
            when (axis) {
                'X' -> currentStatus.position.workX
                'Y' -> currentStatus.position.workY
                'Z' -> currentStatus.position.workZ
                else -> return
            }
        }

        // A G-code acknowledgement means the command was accepted, not that
        // the axis has physically finished moving. For coordinate-setting
        // operations, Tool is also a valid stationary state during M6.
        if (currentStatus.machineState != "Idle" &&
            currentStatus.machineState != "Tool"
        ) return

        if (abs(actualValue - expectedValue) <= POSITION_TOLERANCE) {
            if ((operation == Operation.GO_TO_ZERO_AXIS || operation == Operation.GO_TO_POSITION) &&
                originalDistanceMode == DistanceMode.INCREMENTAL
            ) {
                restoreDistanceModeOrMarkUncertain("$axis reached the requested coordinate.")
                return
            }
            val message = when (operation) {
                Operation.ZERO_AXIS -> "$requestedWcs $axis successfully set to zero."
                Operation.GO_TO_ZERO_AXIS -> "$axis reached coordinate zero."
                Operation.GO_TO_POSITION -> "$axis reached the requested position."
                else -> "$requestedWcs $axis successfully set to $expectedValue."
            }

            releaseControl(message)
        }
    }

    // ------------------------------------------------
    // Complete a pendant operation
    // ------------------------------------------------

    private fun releaseControl(message: String) {
        // The main serial stream remains the controller's command stream;
        // there is no MPG mode to release or toggle back.
        continuousJogActive = false
        controlStateUncertain = false
        finish(message)
    }

    // ------------------------------------------------
    // Controller errors
    // ------------------------------------------------

    private fun handleCommandError(error: String) {
        if (stage == Stage.IDLE) return

        if (stage == Stage.WAITING_FOR_DISTANCE_MODE_RESTORE) {
            markControlUncertain("Controller rejected G91 restoration ($error). Check controller mode.")
            return
        }

        if ((operation == Operation.GO_TO_ZERO_AXIS || operation == Operation.GO_TO_POSITION) &&
            originalDistanceMode == DistanceMode.INCREMENTAL
        ) {
            restoreDistanceModeOrMarkUncertain("Controller rejected the rapid move ($error).")
            return
        }
        releaseControl("Controller rejected the command ($error).")
    }

    // ------------------------------------------------
    // Timeout handling
    // ------------------------------------------------

    private fun startTimeout(
        milliseconds: Long,
        action: () -> Unit
    ) {
        cancelTimeout()

        timeoutScheduler.schedule(milliseconds, action)
    }

    private fun cancelTimeout() {
        timeoutScheduler.cancel()
    }

    // ------------------------------------------------
    // Finish / uncertain state
    // ------------------------------------------------

    private fun finish(message: String) {
        cancelTimeout()
        clearOperationState()
        stage = Stage.IDLE

        onBusyChanged(false)
        controlStateUncertain = false
        onMessageChanged(message)
    }

    private fun markControlUncertain(message: String) {
        cancelTimeout()

        controlStateUncertain = true
        continuousJogActive = false

        clearOperationState()
        stage = Stage.IDLE

        onBusyChanged(false)
        onMessageChanged(message)
    }

    private fun clearOperationState() {
        requestedWcs = null
        requestedAxis = null
        requestedValue = null
        requestedFeedRateMmMin = null
        originalDistanceMode = null
        requestedCoordinateMode = CoordinateDisplayMode.WORK
        operation = null
        continuousJogActive = false
    }

    // ------------------------------------------------
    // Formatting helpers
    // ------------------------------------------------

    private fun formatNumber(value: Double): String {
        return BigDecimal.valueOf(value)
            .stripTrailingZeros()
            .toPlainString()
    }

    private fun unitName(units: MachineUnits): String {
        return if (units == MachineUnits.MILLIMETERS) "mm" else "in"
    }

    // ------------------------------------------------
    // Resource cleanup
    // ------------------------------------------------

    fun releaseResources() {
        cancelTimeout()

        // Best-effort cleanup if the app is destroyed during a continuous jog.
        if (continuousJogActive) transport.sendRealtimeByte(JOG_CANCEL)
        mpgJogQueue.cancel()
        mpgJogQueue.reset()



        clearOperationState()
        stage = Stage.IDLE

        timeoutScheduler.cancelAll()
    }
}
