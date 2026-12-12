package com.kreckapps.hapticinterface.communication

import java.util.ArrayDeque

/**
 * Conservative grbl/grblHAL character-counting file streamer.
 *
 * This class deliberately owns only file streaming at this stage. The next
 * integration step will make it the single command arbiter for pendant,
 * console and job traffic so acknowledgements cannot be attributed to the
 * wrong command source.
 */
class GrblJobStreamer(
    private val transport: GrblTransport,
    private val onStateChanged: (State) -> Unit,
    private val onProgressChanged: (Progress) -> Unit,
    private val onMessage: (String) -> Unit,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val onPendingCommandsAbandoned: (String) -> Unit = {}
) {
    enum class State {
        NO_FILE,
        READY,
        STREAMING,
        PAUSED,
        TOOL_CHANGE,
        COMPLETED,
        STOPPED,
        ERROR
    }

    data class Progress(
        val fileName: String = "",
        val currentSourceLine: Int = 0,
        val totalSourceLines: Int = 0,
        val sentCommands: Int = 0,
        val totalCommands: Int = 0,
        val acknowledgedCommands: Int = 0
    ) {
        val fraction: Float
            get() = if (totalCommands == 0) 0f
            else acknowledgedCommands.toFloat() / totalCommands.toFloat()
    }

    private data class InFlight(
        val lineIndex: Int,
        val byteCount: Int,
        val isToolChange: Boolean
    )

    companion object {
        // Standard Grbl RX buffer is 128 bytes. Keep a margin for firmware
        // variants and bridge framing until the controller's buffer size is
        // discovered and verified.
        private const val TX_WINDOW_BYTES = 96
        private const val JOG_CANCEL = 0x85
        private const val TOOL_CHANGE_ACK = 0xA3
        private const val CYCLE_START = 0x81
        private const val FEED_HOLD = 0x82
        private const val STOP = 0x19
        private const val STATUS_TIMEOUT_MILLIS = 2_000L
    }

    private var program: GCodeProgram? = null
    private var state = State.NO_FILE
    private var nextLineIndex = 0
    private var acknowledgedCommands = 0
    private var acknowledgedSourceLine = 0
    private var inFlightBytes = 0
    private val inFlight = ArrayDeque<InFlight>()
    private var toolChangeLineIndex: Int? = null
    private var toolAckSent = false
    private var awaitingToolExit = false
    private var awaitingCycleStart = false
    private var lastMachineState = "Unknown"
    private var lastStatusAtMillis: Long? = null
    private var supportsToolChange: Boolean? = null

    val currentState: State get() = state
    val loadedProgram: GCodeProgram? get() = program
    val isStreaming: Boolean get() = state == State.STREAMING
    val isToolChangePending: Boolean get() = state == State.TOOL_CHANGE
    val isAwaitingCycleStart: Boolean get() = awaitingCycleStart

    /**
     * Returns null only when the loaded job is eligible to start.
     * An old Idle report is not sufficient after a disconnect or interruption.
     */
    fun preflightIssue(): String? {
        val loaded = program ?: return "Select a G-code file first."
        if (!transport.isConnected()) return "Connect to the controller before starting a job."
        if (state != State.READY && state != State.STOPPED && state != State.COMPLETED) {
            return "The job is not in a startable state."
        }
        if (loaded.lines.isEmpty()) return "The selected file contains no G-code blocks."
        val oversizedLine = loaded.lines.firstOrNull { it.byteCount > TX_WINDOW_BYTES }
        if (oversizedLine != null) {
            return "Source line ${oversizedLine.sourceLineNumber} is longer than the ${TX_WINDOW_BYTES}-byte streaming limit."
        }
        val statusTime = lastStatusAtMillis
            ?: return "Waiting for a fresh controller status report."
        if (nowMillis() - statusTime > STATUS_TIMEOUT_MILLIS) {
            return "Controller status is stale. Wait for a fresh status report before starting."
        }
        if (!lastMachineState.equals("Idle", ignoreCase = true)) {
            return "The controller must report Idle before a job can start (currently $lastMachineState)."
        }
        if (loaded.lines.any { it.isToolChange } && supportsToolChange != true) {
            return "This file contains M6, but the controller has not confirmed the grblHAL TC capability. Reconnect and verify the extended firmware report before running it."
        }
        return null
    }

    val canStart: Boolean
        get() = (state == State.READY || state == State.STOPPED || state == State.COMPLETED) &&
            preflightIssue() == null

    fun load(newProgram: GCodeProgram) {
        if (state == State.STREAMING || state == State.PAUSED || state == State.TOOL_CHANGE) {
            onMessage("Stop the current job before loading another file.")
            return
        }
        program = newProgram
        resetTransferState()
        setState(State.READY)
        publishProgress()
        onMessage("Loaded ${newProgram.fileName}: ${newProgram.commandCount} G-code blocks.")
    }

    /** Clear the loaded job and its progress without sending anything to the controller. */
    fun clear() {
        if (state == State.STREAMING || state == State.PAUSED || state == State.TOOL_CHANGE) {
            onMessage("Stop the current job before closing the file.")
            return
        }
        program = null
        resetTransferState()
        setState(State.NO_FILE)
        publishProgress()
        onMessage("Program closed.")
    }

    fun start() {
        val loaded = program ?: run {
            onMessage(preflightIssue() ?: "Select a G-code file first.")
            return
        }
        val issue = preflightIssue()
        if (issue != null) {
            onMessage(issue)
            return
        }
        if (state == State.STOPPED || state == State.COMPLETED) resetTransferState()
        if (loaded.lines.isEmpty()) {
            setState(State.COMPLETED)
            onMessage("The selected file contains no G-code blocks.")
            return
        }

        setState(State.STREAMING)
        onMessage("Streaming ${loaded.fileName}...")
        pump()
    }

    /**
     * Pause is a controller feed hold. It does not grant pendant-jog
     * permission; the UI must keep jogging disabled while state is Hold.
     */
    fun pause() {
        if (state != State.STREAMING) return
        if (transport.sendRealtimeByte(FEED_HOLD)) {
            setState(State.PAUSED)
            onMessage("Feed hold requested.")
        } else {
            fail("Could not send feed hold.")
        }
    }

    fun resume() {
        if (state == State.TOOL_CHANGE) {
            completeToolChange()
            return
        }
        if (state != State.PAUSED || awaitingCycleStart) return
        if (transport.sendRealtimeByte(CYCLE_START)) {
            awaitingCycleStart = true
            // Stay in PAUSED until a status report confirms that the
            // controller has actually left Hold. The UI shows "Resuming…".
            onMessage("Cycle start requested; waiting for the controller to resume.")
        } else {
            fail("Could not send cycle start.")
        }
    }

    /**
     * Called when a parsed real-time report reports the Tool state.
     * File transmission is stopped before the tool-change acknowledgement
     * is sent. The operator can then change the tool and use pendant controls.
     */
    fun onMachineState(machineState: String) {
        val normalized = machineState.substringBefore(':').trim()
        lastMachineState = normalized
        lastStatusAtMillis = nowMillis()
        if (normalized.equals("Alarm", ignoreCase = true)) {
            handleControllerAlarm("Controller reports an alarm state.")
            return
        }

        if (normalized.equals("Tool", ignoreCase = true)) {
            if (state == State.STREAMING || state == State.PAUSED) {
                setState(State.TOOL_CHANGE)
                if (!toolAckSent) {
                    if (transport.sendRealtimeByte(TOOL_CHANGE_ACK)) {
                        toolAckSent = true
                        onMessage("Manual tool change: streaming suspended. Jogging is available.")
                    } else {
                        fail("Tool change detected, but acknowledgement could not be sent.")
                    }
                }
            }
            return
        }

        if (normalized.equals("Hold", ignoreCase = true)) {
            // The controller is authoritative: a feed hold must always put
            // the sender in its paused UI state, including externally issued holds.
            if (state == State.STREAMING) setState(State.PAUSED)
            return
        }

        val controllerCanRun = normalized.equals("Run", ignoreCase = true) ||
            normalized.equals("Idle", ignoreCase = true) ||
            normalized.equals("Jog", ignoreCase = true)

        if (awaitingCycleStart && controllerCanRun) {
            awaitingCycleStart = false
            if (state == State.PAUSED) setState(State.STREAMING)
            if (state == State.STREAMING) pump()
        }

        if (awaitingToolExit && controllerCanRun) {
            awaitingToolExit = false
            toolAckSent = false
            toolChangeLineIndex = null
            if (state == State.TOOL_CHANGE) {
                setState(State.STREAMING)
                onMessage("Tool change completed. Resuming the program.")
                pump()
            }
        }
    }

    /**
     * The operator invokes this only after the tool has been changed and any
     * required touch-off/offset operation has been completed.
     */
    fun completeToolChange() {
        if (state != State.TOOL_CHANGE || awaitingToolExit) return
        awaitingToolExit = true
        if (!transport.sendRealtimeByte(CYCLE_START)) {
            awaitingToolExit = false
            fail("Could not resume after the tool change.")
            return
        }
        onMessage("Tool change completion sent; waiting for controller to leave Tool state.")
    }

    fun onTransportDisconnected() {
        onPendingCommandsAbandoned("Controller disconnected")
        val jobWasActive = state == State.STREAMING ||
            state == State.PAUSED || state == State.TOOL_CHANGE
        resetTransferState()
        lastMachineState = "Disconnected"
        lastStatusAtMillis = null
        supportsToolChange = null
        if (jobWasActive) {
            setState(State.ERROR)
            onMessage("Connection lost during a job. The controller's execution position is unknown; inspect the machine before doing anything else.")
        }
    }

    fun stop() {
        if (state != State.STREAMING && state != State.PAUSED &&
            state != State.TOOL_CHANGE
        ) return

        // Stop is a grblHAL real-time command, distinct from soft reset.
        if (!transport.sendRealtimeByte(STOP)) {
            fail("Could not send stop command.")
            return
        }
        onPendingCommandsAbandoned("Job stopped")
        lastMachineState = "Resetting"
        lastStatusAtMillis = null
        resetTransferState()
        setState(State.STOPPED)
        onMessage("Job stopped. The previous execution position is not resumable; inspect the machine and start again from the beginning only when safe.")
    }

    /**
     * Feed each incoming controller message to this method. Only call it
     * from the central connection message dispatcher.
     */
    fun onMessageReceived(message: String) {
        when {
            message.startsWith("ALARM:", ignoreCase = true) ->
                handleControllerAlarm("$message. Clear the alarm at the controller and verify the machine before starting a new job.")
            message.startsWith("Grbl", ignoreCase = true) ->
                handleControllerReset("Controller reset detected ($message). The interrupted job was abandoned; inspect the machine and restart from the beginning only when safe.")
            message.startsWith("[NEWOPT:", ignoreCase = true) -> {
                val options = message.substringAfter(':').substringBefore(']')
                    .split(',')
                    .map { it.trim().uppercase() }
                    .toSet()
                supportsToolChange = "TC" in options
            }
            message == "ok" -> acknowledge(error = false, response = message)
            message.startsWith("error:", ignoreCase = true) ->
                acknowledge(error = true, response = message)
            message.startsWith("<") -> {
                val machineState = message.removePrefix("<").substringBefore('|')
                onMachineState(machineState)
            }
        }
    }

    private fun handleControllerAlarm(message: String) {
        val alreadyHandlingAlarm = state == State.ERROR && lastMachineState == "Alarm"
        lastMachineState = "Alarm"
        lastStatusAtMillis = nowMillis()
        if (alreadyHandlingAlarm) return
        onPendingCommandsAbandoned("Controller alarm")
        inFlight.clear()
        inFlightBytes = 0
        awaitingToolExit = false
        awaitingCycleStart = false
        toolChangeLineIndex = null
        toolAckSent = false
        setState(State.ERROR)
        publishProgress()
        onMessage(message)
    }

    private fun handleControllerReset(message: String) {
        val interrupted = state == State.STREAMING || state == State.PAUSED ||
            state == State.TOOL_CHANGE || state == State.ERROR
        lastMachineState = "Unknown"
        lastStatusAtMillis = null
        onPendingCommandsAbandoned("Controller reset")
        resetTransferState()
        if (interrupted) {
            setState(if (program == null) State.NO_FILE else State.STOPPED)
            onMessage(message)
        } else {
            onMessage("$message Wait for a fresh Idle status before starting.")
        }
    }

    private fun acknowledge(error: Boolean, response: String) {
        val pending = if (inFlight.isEmpty()) null else inFlight.removeFirst()
        if (pending != null) {
            inFlightBytes = (inFlightBytes - pending.byteCount).coerceAtLeast(0)
            if (error) {
                fail("Controller rejected source line ${program?.lines?.getOrNull(pending.lineIndex)?.sourceLineNumber ?: "?"}: $response")
                return
            }
            acknowledgedCommands++
            val acknowledgedLine = program?.lines?.getOrNull(pending.lineIndex)
            acknowledgedLine?.let {
                acknowledgedSourceLine = it.sourceLineNumber
            }

            // grblHAL intentionally skips M6 when the requested tool is
            // already active. In that case it returns the M6 "ok" without
            // ever reporting the Tool state. Treat that acknowledgement as
            // completion of the no-op M6 so the job does not remain stuck
            // behind the tool-change barrier. If Tool was reported, state is
            // TOOL_CHANGE and the normal operator handshake remains in force.
            if (pending.isToolChange &&
                state == State.STREAMING &&
                toolChangeLineIndex == pending.lineIndex
            ) {
                // No Tool state followed the M6 acknowledgement, so grblHAL
                // likely skipped the change because the requested tool is
                // already active. Do not continue automatically: request a
                // feed hold and wait for the operator to explicitly Cycle Start.
                toolChangeLineIndex = null
                toolAckSent = false
                if (transport.sendRealtimeByte(FEED_HOLD)) {
                    setState(State.PAUSED)
                    onMessage("Tool change skipped: this tool appears to already be in the spindle. Feed hold requested. Verify the tool, then press Resume / Cycle Start to continue.")
                } else {
                    fail("M6 was acknowledged without a Tool state, and feed hold could not be sent. Stop and inspect the machine before continuing.")
                    return
                }
            }

            publishProgress()
        } else if (state == State.STREAMING || state == State.TOOL_CHANGE) {
            // An acknowledgement without a tracked file block indicates that
            // another command source is currently sharing the serial stream.
            onMessage("Unmatched controller acknowledgement; command arbitration is required before mixed traffic.")
        }

        if (state == State.STREAMING) pump()
        checkForCompletion()
    }

    private fun pump() {
        if (state != State.STREAMING || awaitingCycleStart) return
        val loaded = program ?: return

        // M6 is a hard streaming barrier. Do not send subsequent file blocks
        // until the Tool state has been acknowledged and then exited.
        if (toolChangeLineIndex != null) return

        while (nextLineIndex < loaded.lines.size) {
            val line = loaded.lines[nextLineIndex]

            // Drain all preceding blocks before sending M6. This gives the
            // tool-change command a clean boundary and prevents file blocks
            // after it from entering the controller's receive buffer.
            if (line.isToolChange && inFlight.isNotEmpty()) return

            if (inFlightBytes + line.byteCount > TX_WINDOW_BYTES) return

            if (!transport.sendCommand(line.command)) {
                fail("Could not transmit source line ${line.sourceLineNumber}.")
                return
            }

            inFlight.addLast(
                InFlight(
                    lineIndex = nextLineIndex,
                    byteCount = line.byteCount,
                    isToolChange = line.isToolChange
                )
            )
            inFlightBytes += line.byteCount
            nextLineIndex++
            if (line.isToolChange) {
                toolChangeLineIndex = nextLineIndex - 1
                // Do not transmit any following file blocks until the Tool
                // state is reported and the operator completes the change.
                return
            }
            publishProgress()
        }

        checkForCompletion()
    }

    private fun checkForCompletion() {
        val loaded = program ?: return
        if (state == State.STREAMING &&
            nextLineIndex >= loaded.lines.size &&
            inFlight.isEmpty() &&
            !awaitingToolExit
        ) {
            setState(State.COMPLETED)
            onMessage("Program transfer and execution acknowledgements completed.")
        }
    }

    private fun resetTransferState() {
        nextLineIndex = 0
        acknowledgedCommands = 0
        acknowledgedSourceLine = 0
        inFlightBytes = 0
        inFlight.clear()
        toolChangeLineIndex = null
        toolAckSent = false
        awaitingToolExit = false
        awaitingCycleStart = false
        publishProgress()
    }

    private fun publishProgress() {
        val loaded = program
        onProgressChanged(
            Progress(
                fileName = loaded?.fileName.orEmpty(),
                currentSourceLine = acknowledgedSourceLine,
                totalSourceLines = loaded?.sourceLineCount ?: 0,
                sentCommands = nextLineIndex,
                totalCommands = loaded?.commandCount ?: 0,
                acknowledgedCommands = acknowledgedCommands
            )
        )
    }

    private fun setState(newState: State) {
        if (state == newState) return
        state = newState
        onStateChanged(newState)
    }

    private fun fail(message: String) {
        onPendingCommandsAbandoned("Job error")
        inFlight.clear()
        inFlightBytes = 0
        awaitingToolExit = false
        awaitingCycleStart = false
        setState(State.ERROR)
        publishProgress()
        onMessage(message)
    }
}
