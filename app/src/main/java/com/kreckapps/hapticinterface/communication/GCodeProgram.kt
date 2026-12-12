package com.kreckapps.hapticinterface.communication

import java.nio.charset.StandardCharsets

/**
 * Parsed G-code file retained with its original source line numbers.
 *
 * Blank lines and comment-only lines are omitted from the transmission list,
 * but sourceLineNumber always refers to the original file.
 */
data class GCodeLine(
    val sourceLineNumber: Int,
    val command: String,
    val byteCount: Int,
    val isToolChange: Boolean
)

data class GCodeProgram(
    val fileName: String,
    val lines: List<GCodeLine>,
    val sourceLineCount: Int
) {
    val commandCount: Int get() = lines.size
    val totalBytes: Int get() = lines.sumOf { it.byteCount }

    companion object {
        private val toolChangePattern =
            Regex("(?i)M0*6(?![0-9.])")

        fun parse(fileName: String, source: String): GCodeProgram {
            val normalized = source.removePrefix("\uFEFF")
            val sourceLines = normalized
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')

            val commands = sourceLines.mapIndexedNotNull { index, raw ->
                val command = raw.trim()
                val codeWithoutComments = stripComments(command, index + 1).trim()
                if (codeWithoutComments.isEmpty()) {
                    null
                } else {
                    GCodeLine(
                        sourceLineNumber = index + 1,
                        // Keep comments in the transmitted block. grblHAL
                        // ignores ordinary comments, and MSG comments may be
                        // useful to the operator during a job.
                        command = command,
                        // One LF terminator is transmitted with each block.
                        byteCount = command.toByteArray(StandardCharsets.UTF_8).size + 1,
                        isToolChange = toolChangePattern.containsMatchIn(codeWithoutComments)
                    )
                }
            }

            return GCodeProgram(
                fileName = fileName,
                lines = commands,
                sourceLineCount = sourceLines.size
            )
        }

        /**
         * Removes semicolon and parenthesis comments while preserving
         * characters outside comments. Nested parenthesis comments are
         * tolerated because some CAM post-processors emit them.
         */
        private fun stripComments(line: String, sourceLineNumber: Int): String {
            val output = StringBuilder(line.length)
            var parenthesisDepth = 0
            var inSemicolonComment = false

            for (character in line) {
                when {
                    inSemicolonComment -> Unit
                    parenthesisDepth > 0 && character == '(' -> parenthesisDepth++
                    parenthesisDepth > 0 && character == ')' -> parenthesisDepth--
                    parenthesisDepth > 0 -> Unit
                    character == ';' -> inSemicolonComment = true
                    character == '(' -> parenthesisDepth = 1
                    character == ')' -> throw IllegalArgumentException(
                        "Unmatched ')' in source line $sourceLineNumber."
                    )
                    else -> output.append(character)
                }
            }

            if (parenthesisDepth > 0) {
                throw IllegalArgumentException(
                    "Unclosed parenthesis comment in source line $sourceLineNumber."
                )
            }
            return output.toString()
        }
    }
}
