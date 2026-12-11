package com.kreckapps.hapticinterface.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kreckapps.hapticinterface.communication.GCodeProgram
import com.kreckapps.hapticinterface.communication.GrblJobStreamer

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
    var consoleExpanded by remember { mutableStateOf(false) }
    var consoleDraft by remember { mutableStateOf("") }
    var showRealtimeTraffic by remember { mutableStateOf(false) }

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
            Text(fileError!!, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Program preview", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { consoleExpanded = !consoleExpanded }) {
                Text(if (consoleExpanded) "Hide console" else "Console (" + consoleMessages.size + ")")
            }
        }

        if (consoleExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FilterChip(
                        selected = showRealtimeTraffic,
                        onClick = { showRealtimeTraffic = !showRealtimeTraffic },
                        label = { Text("Realtime", style = MaterialTheme.typography.labelSmall) }
                    )
                    TextButton(
                        onClick = onClearConsole,
                        enabled = consoleMessages.isNotEmpty()
                    ) { Text("Clear") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = consoleDraft,
                        onValueChange = { consoleDraft = it.replace("\n", "").replace("\r", "") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        enabled = connected,
                        placeholder = { Text("Enter grblHAL command") },
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = {
                            val command = consoleDraft.trim()
                            if (command.isNotEmpty() && !command.contains('\n') && !command.contains('\r')) {
                                onSendConsoleCommand(command)
                                consoleDraft = ""
                            }
                        },
                        enabled = connected && consoleDraft.isNotBlank()
                    ) { Text("Send") }
                }
                val visibleConsoleMessages = if (showRealtimeTraffic) {
                    consoleMessages
                } else {
                    consoleMessages.filterNot { entry ->
                        val incomingStatusReport = entry.startsWith("← <") && entry.contains("|")
                        val realtimeCommand = entry.contains("<RT ")
                        incomingStatusReport || realtimeCommand
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    reverseLayout = true,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(visibleConsoleMessages.takeLast(100).asReversed()) { entry ->
                        Text(
                            entry,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (entry.startsWith("error:", ignoreCase = true))
                                MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Divider()
        val lines = loadedProgram?.lines.orEmpty()
        if (lines.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Select an .nc, .gcode or .tap file to preview it.")
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(lines) { index, line ->
                    val isCurrent = line.sourceLineNumber == progress.currentSourceLine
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
                            Text(
                                line.command,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (line.isToolChange) {
                                Text("M6", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                }
            }
        }
    }
}
