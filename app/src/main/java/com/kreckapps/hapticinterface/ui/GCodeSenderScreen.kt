package com.kreckapps.hapticinterface.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kreckapps.hapticinterface.communication.GCodeProgram
import com.kreckapps.hapticinterface.communication.GrblJobStreamer

private enum class GCodeWorkspace { PROGRAM, CONSOLE }

private fun isStatusReportEntry(entry: String): Boolean =
    entry.startsWith("← <") && entry.contains("|")

private fun realtimeCommandDescription(entry: String): String? {
    if (!entry.startsWith("→") || !entry.contains("<RT ")) return null
    val command = entry.substringAfter("<RT ").substringBefore(">").trim()
    return when (command.uppercase()) {
        "?", "0X3F" -> "status query"
        "!", "0X21" -> "feed hold"
        "~", "0X7E" -> "cycle start / resume"
        "0X18" -> "soft reset"
        "0X84" -> "safety door"
        "0X85" -> "jog cancel"
        else -> null
    }
}

@Composable
fun GCodeSenderScreen(
    streamer: GrblJobStreamer?,
    state: GrblJobStreamer.State,
    progress: GrblJobStreamer.Progress,
    message: String,
    connected: Boolean,
    initialProgram: GCodeProgram? = null,
    consoleMessages: List<String> = emptyList(),
    onSendConsoleCommand: (String) -> Unit = {},
    onClearConsole: () -> Unit = {},
    onProgramLoaded: (GCodeProgram?) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isLoadingFile by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<GCodeProgram?>(initialProgram) }
    LaunchedEffect(initialProgram) { if (preview != initialProgram) preview = initialProgram }
    val loadedProgram = preview ?: streamer?.loadedProgram
    LaunchedEffect(loadedProgram) { onProgramLoaded(loadedProgram) }
    var fileError by remember { mutableStateOf<String?>(null) }
    var consoleDraft by remember { mutableStateOf("") }
    var showStatusReports by remember { mutableStateOf(false) }
    var workspace by remember { mutableStateOf(GCodeWorkspace.CONSOLE) }

    val normalConsoleCount = consoleMessages.count { !isStatusReportEntry(it) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && !isLoadingFile) {
            val name = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.substringAfterLast(':')
                ?.takeIf { it.isNotBlank() }
                ?: "G-code program"
            isLoadingFile = true
            scope.launch {
                try {
                    val source = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            ?: throw IllegalStateException("Could not open the selected file.")
                    }
                    val parsed = withContext(Dispatchers.Default) {
                        GCodeProgram.parse(name, source)
                    }
                    preview = parsed
                    onProgramLoaded(parsed)
                    fileError = null
                    streamer?.load(parsed)
                    workspace = GCodeWorkspace.PROGRAM
                } catch (error: Exception) {
                    fileError = error.message ?: "Unable to read the selected file."
                } finally {
                    isLoadingFile = false
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (workspace == GCodeWorkspace.PROGRAM) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val canChangeFile = state != GrblJobStreamer.State.STREAMING &&
                state != GrblJobStreamer.State.PAUSED &&
                state != GrblJobStreamer.State.TOOL_CHANGE
            Button(
                onClick = { filePicker.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
                enabled = canChangeFile && !isLoadingFile
            ) {
                Text(if (isLoadingFile) "Loading…" else "Open NC file")
            }
            if (loadedProgram != null) {
                OutlinedButton(
                    onClick = {
                        preview = null
                        streamer?.clear()
                        onProgramLoaded(null)
                        fileError = null
                    },
                    enabled = canChangeFile && !isLoadingFile
                ) {
                    Text("Close")
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = loadedProgram?.fileName ?: "No file selected",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1
                )
                loadedProgram?.let { program ->
                    Text(
                        text = "${program.commandCount} blocks · ${program.totalBytes} bytes · ${program.lines.count { it.isToolChange }} tool changes",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }

        }

        if (workspace == GCodeWorkspace.PROGRAM && fileError != null) {
            Text(
                fileError!!,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        val preflightIssue = if (workspace == GCodeWorkspace.PROGRAM && (state == GrblJobStreamer.State.READY ||
            state == GrblJobStreamer.State.STOPPED ||
            state == GrblJobStreamer.State.COMPLETED)
        ) streamer?.preflightIssue() else null

        if (preflightIssue != null) {
            Text(
                text = preflightIssue,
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
                GrblJobStreamer.State.STOPPED,
                GrblJobStreamer.State.COMPLETED -> {
                    Button(
                        onClick = { streamer?.start() },
                        enabled = connected && streamer?.canStart == true,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (state == GrblJobStreamer.State.COMPLETED) "Start Again" else "Start")
                    }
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
                        enabled = streamer?.isAwaitingCycleStart != true,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (streamer?.isAwaitingCycleStart == true) "Resuming…" else "Resume")
                    }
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

        if (workspace == GCodeWorkspace.PROGRAM) {
        LinearProgressIndicator(
            progress = progress.fraction.coerceIn(0f, 1f),
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = "${progress.acknowledgedCommands} / ${progress.totalCommands} blocks acknowledged" +
                if (progress.totalSourceLines > 0) " · source line ${progress.currentSourceLine} / ${progress.totalSourceLines}" else "",
            style = MaterialTheme.typography.labelSmall
        )
        }

        if (workspace == GCodeWorkspace.PROGRAM || state != GrblJobStreamer.State.NO_FILE) {
            Text(
                text = message.ifBlank { state.name.replace('_', ' ') },
                style = MaterialTheme.typography.bodySmall,
                color = if (state == GrblJobStreamer.State.ERROR)
                    MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Column(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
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
                    showStatusReports = showStatusReports,
                    onToggleStatusReports = { showStatusReports = !showStatusReports },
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
            val listState = rememberLazyListState()
            val scrollTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            val scrollThumbColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)
            val currentIndex = lines.indexOfFirst { it.sourceLineNumber == currentSourceLine }
            LaunchedEffect(currentIndex) {
                if (currentIndex >= 0) {
                    listState.animateScrollToItem(currentIndex)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().drawWithContent {
                    drawContent()
                    val total = listState.layoutInfo.totalItemsCount
                    val visible = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
                    if (total > visible) {
                        val trackX = size.width - 3.dp.toPx()
                        val trackTop = 2.dp.toPx()
                        val trackBottom = size.height - 2.dp.toPx()
                        val trackHeight = (trackBottom - trackTop).coerceAtLeast(1f)
                        val thumbHeight = (trackHeight * visible / total).coerceAtLeast(24.dp.toPx()).coerceAtMost(trackHeight)
                        val scrollRange = (total - visible).coerceAtLeast(1)
                        val scrollFraction = (listState.firstVisibleItemIndex.toFloat() / scrollRange).coerceIn(0f, 1f)
                        val thumbTop = trackTop + (trackHeight - thumbHeight) * scrollFraction
                        drawLine(
                            color = scrollTrackColor,
                            start = Offset(trackX, trackTop),
                            end = Offset(trackX, trackBottom),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = scrollThumbColor,
                            start = Offset(trackX, thumbTop),
                            end = Offset(trackX, thumbTop + thumbHeight),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                },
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
    showStatusReports: Boolean,
    onToggleStatusReports: () -> Unit,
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
                selected = showStatusReports,
                onClick = onToggleStatusReports,
                label = { Text("Status reports") }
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
        val visibleMessages = if (showStatusReports) messages else messages.filterNot(::isStatusReportEntry)
        SelectionContainer(
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                items(visibleMessages.takeLast(300).asReversed()) { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            entry,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (entry.contains("error:", ignoreCase = true))
                                MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        realtimeCommandDescription(entry)?.let { description ->
                            Text(
                                "· $description",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            }
        }
    }
}
