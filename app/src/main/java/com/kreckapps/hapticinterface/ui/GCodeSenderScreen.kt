package com.kreckapps.hapticinterface.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.consume
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.kreckapps.hapticinterface.communication.GCodeProgram
import com.kreckapps.hapticinterface.communication.GrblJobStreamer

private enum class GCodeWorkspace { PROGRAM, CONSOLE }

private fun isRealtimeConsoleEntry(entry: String): Boolean =
    (entry.startsWith("← <") && entry.contains("|")) || entry.contains("<RT ")

@Composable
fun GCodeSenderScreen(
    streamer: GrblJobStreamer?,
    state: GrblJobStreamer.State,
    progress: GrblJobStreamer.Progress,
    message: String,
    connected: Boolean,
    consoleMessages: List<String> = emptyList(),
    onSendConsoleCommand: (String) -> Unit = {},
    onClearConsole: () -> Unit = {}
) {
    val context = LocalContext.current
    var preview by remember { mutableStateOf<GCodeProgram?>(null) }
    val loadedProgram = preview ?: streamer?.loadedProgram
    var fileError by remember { mutableStateOf<String?>(null) }
    var consoleDraft by remember { mutableStateOf("") }
    var showRealtimeTraffic by remember { mutableStateOf(false) }
    var workspace by remember { mutableStateOf(GCodeWorkspace.PROGRAM) }
    var programPaneWeight by remember { mutableStateOf(0.56f) }

    val normalConsoleCount = consoleMessages.count { !isRealtimeConsoleEntry(it) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val source = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    ?: throw IllegalStateException("Could not open the selected file.")
                val name = uri.lastPathSegment
                    ?.substringAfterLast('/')
                    ?.substringAfterLast(':')
                    ?.takeIf { it.isNotBlank() }
                    ?: "G-code program"
                val parsed = GCodeProgram.parse(name, source)
                preview = parsed
                fileError = null
                streamer?.load(parsed)
                workspace = GCodeWorkspace.PROGRAM
            } catch (error: Exception) {
                fileError = error.message ?: "Unable to read the selected file."
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { filePicker.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
                enabled = state != GrblJobStreamer.State.STREAMING &&
                    state != GrblJobStreamer.State.TOOL_CHANGE
            ) {
                Text("Open NC file")
            }
            Text(
                text = loadedProgram?.fileName ?: "No file selected",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
                maxLines = 1
            )
        }

        if (fileError != null) {
            Text(
                fileError!!,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (state) {
                GrblJobStreamer.State.READY,
                GrblJobStreamer.State.STOPPED -> {
                    Button(
                        onClick = { streamer?.start() },
                        enabled = connected && streamer != null,
                        modifier = Modifier.weight(1f)
                    ) { Text("Start") }
                }
                GrblJobStreamer.State.STREAMING -> {
                    Button(
                        onClick = { streamer?.pause() },
                        modifier = Modifier.weight(1f)
                    ) { Text("Pause") }
                }
                GrblJobStreamer.State.PAUSED -> {
                    Button(
                        onClick = { streamer?.resume() },
                        modifier = Modifier.weight(1f)
                    ) { Text("Resume") }
                }
                GrblJobStreamer.State.TOOL_CHANGE -> {
                    Button(
                        onClick = { streamer?.completeToolChange() },
                        modifier = Modifier.weight(1f)
                    ) { Text("Tool change done") }
                }
                else -> {
                    Button(
                        onClick = { streamer?.start() },
                        enabled = false,
                        modifier = Modifier.weight(1f)
                    ) { Text("Start") }
                }
            }

            OutlinedButton(
                onClick = { streamer?.stop() },
                enabled = state == GrblJobStreamer.State.STREAMING ||
                    state == GrblJobStreamer.State.PAUSED ||
                    state == GrblJobStreamer.State.TOOL_CHANGE
            ) { Text("Stop") }
        }

        LinearProgressIndicator(
            progress = progress.fraction.coerceIn(0f, 1f),
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = "${progress.acknowledgedCommands} / ${progress.totalCommands} blocks acknowledged" +
                if (progress.totalSourceLines > 0) " · source line ${progress.currentSourceLine} / ${progress.totalSourceLines}" else "",
            style = MaterialTheme.typography.labelSmall
        )
        Text(
            text = message.ifBlank { state.name.replace('_', ' ') },
            style = MaterialTheme.typography.bodySmall,
            color = if (state == GrblJobStreamer.State.ERROR)
                MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant
        )

        BoxWithConstraints(
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            val wideLayout = maxWidth >= 840.dp

            if (wideLayout) {
                val density = LocalDensity.current
                val availableWidthPx = with(density) { maxWidth.toPx() }
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ProgramWorkspace(
                        program = loadedProgram,
                        currentSourceLine = progress.currentSourceLine,
                        modifier = Modifier.weight(programPaneWeight).fillMaxHeight()
                    )
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .fillMaxHeight()
                            .pointerInput(availableWidthPx) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    if (availableWidthPx > 0f) {
                                        programPaneWeight = (programPaneWeight + dragAmount.x / availableWidthPx)
                                            .coerceIn(0.30f, 0.70f)
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            modifier = Modifier.width(4.dp).height(40.dp),
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.outlineVariant
                        ) {}
                    }
                    ConsoleWorkspace(
                        messages = consoleMessages,
                        draft = consoleDraft,
                        onDraftChange = { consoleDraft = it },
                        showRealtimeTraffic = showRealtimeTraffic,
                        onToggleRealtimeTraffic = { showRealtimeTraffic = !showRealtimeTraffic },
                        connected = connected,
                        onSendCommand = {
                            val command = consoleDraft.trim()
                            if (command.isNotEmpty() && !command.contains("\n") && !command.contains("\r")) {
                                onSendConsoleCommand(command)
                                consoleDraft = ""
                            }
                        },
                        onClearConsole = onClearConsole,
                        modifier = Modifier.weight(1f - programPaneWeight).fillMaxHeight()
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = workspace == GCodeWorkspace.PROGRAM,
                            onClick = { workspace = GCodeWorkspace.PROGRAM },
                            label = { Text("Program") }
                        )
                        FilterChip(
                            selected = workspace == GCodeWorkspace.CONSOLE,
                            onClick = { workspace = GCodeWorkspace.CONSOLE },
                            label = { Text("Console ($normalConsoleCount)") }
                        )
                    }
                    HorizontalDivider()
                    when (workspace) {
                        GCodeWorkspace.PROGRAM -> ProgramWorkspace(
                            program = loadedProgram,
                            currentSourceLine = progress.currentSourceLine,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        GCodeWorkspace.CONSOLE -> ConsoleWorkspace(
                            messages = consoleMessages,
                            draft = consoleDraft,
                            onDraftChange = { consoleDraft = it },
                            showRealtimeTraffic = showRealtimeTraffic,
                            onToggleRealtimeTraffic = { showRealtimeTraffic = !showRealtimeTraffic },
                            connected = connected,
                            onSendCommand = {
                                val command = consoleDraft.trim()
                                if (command.isNotEmpty() && !command.contains("\n") && !command.contains("\r")) {
                                    onSendConsoleCommand(command)
                                    consoleDraft = ""
                                }
                            },
                            onClearConsole = onClearConsole,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun ProgramWorkspace(
    program: GCodeProgram?,
    currentSourceLine: Int,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Program preview", style = MaterialTheme.typography.titleSmall)
        val lines = program?.lines.orEmpty()
        if (lines.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Select an .nc, .gcode or .tap file to preview it.")
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(lines) { _, line ->
                    val isCurrent = line.sourceLineNumber == currentSourceLine
                    Surface(
                        color = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface,
                        tonalElevation = if (isCurrent) 2.dp else 0.dp
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                line.sourceLineNumber.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(line.command, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            if (line.isToolChange) {
                                Text("M6", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsoleWorkspace(
    messages: List<String>,
    draft: String,
    onDraftChange: (String) -> Unit,
    showRealtimeTraffic: Boolean,
    onToggleRealtimeTraffic: () -> Unit,
    connected: Boolean,
    onSendCommand: () -> Unit,
    onClearConsole: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            FilterChip(
                selected = showRealtimeTraffic,
                onClick = onToggleRealtimeTraffic,
                label = { Text("Realtime traffic") }
            )
            TextButton(onClick = onClearConsole, enabled = messages.isNotEmpty()) {
                Text("Clear history")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { onDraftChange(it.replace("\n", "").replace("\r", "")) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                enabled = connected,
                placeholder = { Text("Enter grblHAL command") },
                textStyle = MaterialTheme.typography.bodySmall
            )
            Button(onClick = onSendCommand, enabled = connected && draft.isNotBlank()) {
                Text("Send")
            }
        }
        val visibleMessages = if (showRealtimeTraffic) messages else messages.filterNot(::isRealtimeConsoleEntry)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            items(visibleMessages.takeLast(300).asReversed()) { entry ->
                Text(
                    entry,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.contains("error:", ignoreCase = true))
                        MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
