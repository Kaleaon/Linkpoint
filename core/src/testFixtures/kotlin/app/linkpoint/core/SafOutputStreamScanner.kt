package app.linkpoint.core

import java.io.File

/**
 * Static scanner preventing `:app` production code from introducing unguarded single-argument
 * `ContentResolver.openOutputStream(uri)` calls.
 *
 * On Android 10+ (API 29+, `:app`'s `minSdk`), single-argument `openOutputStream(uri)` defaults
 * to mode `"w"`, which does not truncate existing Storage Access Framework documents and leaves
 * trailing bytes when a shorter export overwrites a longer file. All SAF exports must delegate
 * to `SafDocumentWriter` (which opens streams with `"wt"`).
 */
object SafOutputStreamScanner {

    data class Violation(
        val filePath: String,
        val lineNumber: Int,
        val line: String,
    ) {
        override fun toString(): String = "$filePath:$lineNumber: single-argument openOutputStream(uri) omits \"wt\" truncation mode. " +
            "Use SafDocumentWriter (or explicit \"wt\" mode) -> ${line.trim()}"
    }

    /**
     * Documented fresh `MediaStore` pending-insert call sites that create brand-new rows
     * (`IS_PENDING = 1`) rather than overwriting existing SAF documents. Each entry caps the
     * maximum number of single-argument `openOutputStream(uri)` calls allowed in that file so
     * any newly introduced unguarded call in the same file still fails CI.
     */
    val MEDIASTORE_PENDING_INSERT_ALLOWLIST: Map<String, Int> = mapOf(
        // BugReportExporter.saveMarkdownToDownloads + saveBytesToDownloads (MediaStore.Downloads IS_PENDING=1)
        "app/linkpoint/viewer/diagnostics/BugReportExporter.kt" to 2,
        // GridConsoleLogic.exportLogsToDownloads (MediaStore.Downloads IS_PENDING=1)
        "app/linkpoint/viewer/ui/DestinationScreens.kt" to 1,
        // SnapshotCapture.saveImageToMediaStore (MediaStore.Images IS_PENDING=1)
        "app/linkpoint/viewer/world/SnapshotCapture.kt" to 1,
        // ViewportVideoRecorder.saveVideoFileToMediaStore (MediaStore.Video IS_PENDING=1)
        "app/linkpoint/viewer/world/ViewportVideoRecorder.kt" to 1,
    )

    private val OPEN_OUTPUT_STREAM_CALL_REGEX = Regex("""\bopenOutputStream\s*\(""")

    fun resolveAppMainRoot(): File {
        val candidates = listOf(
            File("src/main/kotlin"),
            File("app/src/main/kotlin"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/kotlin from ${File(".").absolutePath}")
    }

    fun scanDirectory(
        mainRoot: File,
        allowlist: Map<String, Int> = MEDIASTORE_PENDING_INSERT_ALLOWLIST,
    ): List<Violation> {
        val violations = mutableListOf<Violation>()
        mainRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relativePath = file.relativeTo(mainRoot).path.replace('\\', '/')
                val found = scanSource(relativePath, file.readText())
                val allowedCount = allowlist[relativePath] ?: 0
                if (found.size > allowedCount) {
                    violations += found
                }
            }
        return violations
    }

    fun scanSource(
        filePath: String,
        source: String,
    ): List<Violation> {
        val sanitized = maskCommentsAndStrings(source)
        val rawLines = source.lines()
        val violations = mutableListOf<Violation>()

        for (match in OPEN_OUTPUT_STREAM_CALL_REGEX.findAll(sanitized)) {
            val openParenIndex = match.range.last
            val args = extractCallArguments(sanitized, openParenIndex) ?: continue
            if (countTopLevelArguments(args) == 1) {
                val lineNumber = countNewlinesBefore(source, match.range.first) + 1
                val rawLine = rawLines.getOrElse(lineNumber - 1) { "" }
                violations += Violation(
                    filePath = filePath,
                    lineNumber = lineNumber,
                    line = rawLine,
                )
            }
        }
        return violations
    }

    private fun maskCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        val n = source.length
        var i = 0
        while (i < n) {
            val ch = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                // Line comment
                ch == '/' && next == '/' -> {
                    while (i < n && source[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }

                // Block comment (Kotlin supports nested block comments)
                ch == '/' && next == '*' -> {
                    var depth = 1
                    out.append("  ")
                    i += 2
                    while (i < n && depth > 0) {
                        val cur = source[i]
                        val nxt = if (i + 1 < n) source[i + 1] else '\u0000'
                        when {
                            cur == '/' && nxt == '*' -> {
                                depth++
                                out.append("  ")
                                i += 2
                            }

                            cur == '*' && nxt == '/' -> {
                                depth--
                                out.append("  ")
                                i += 2
                            }

                            else -> {
                                out.append(if (cur == '\n') '\n' else ' ')
                                i++
                            }
                        }
                    }
                }

                // Triple-quoted string literal
                ch == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    out.append("S  ")
                    i += 3
                    while (i < n) {
                        if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            out.append("   ")
                            i += 3
                            break
                        }
                        out.append(if (source[i] == '\n') '\n' else ' ')
                        i++
                    }
                }

                // Single-line string literal
                ch == '"' -> {
                    out.append('S')
                    i++
                    while (i < n) {
                        val cur = source[i]
                        if (cur == '\\' && i + 1 < n) {
                            out.append(' ')
                            out.append(if (source[i + 1] == '\n') '\n' else ' ')
                            i += 2
                        } else if (cur == '"') {
                            out.append(' ')
                            i++
                            break
                        } else {
                            out.append(if (cur == '\n') '\n' else ' ')
                            i++
                        }
                    }
                }

                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun extractCallArguments(
        sanitized: String,
        openParenIndex: Int,
    ): String? {
        var depth = 0
        var i = openParenIndex
        while (i < sanitized.length) {
            when (sanitized[i]) {
                '(' -> depth++

                ')' -> {
                    depth--
                    if (depth == 0) {
                        return sanitized.substring(openParenIndex + 1, i)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun countTopLevelArguments(args: String): Int {
        if (args.isBlank()) return 0
        var parenDepth = 0
        var bracketDepth = 0
        var braceDepth = 0
        var count = 0
        var hasContentInCurrentArg = false

        for (ch in args) {
            when (ch) {
                '(' -> {
                    parenDepth++
                    hasContentInCurrentArg = true
                }

                ')' -> parenDepth = (parenDepth - 1).coerceAtLeast(0)

                '[' -> {
                    bracketDepth++
                    hasContentInCurrentArg = true
                }

                ']' -> bracketDepth = (bracketDepth - 1).coerceAtLeast(0)

                '{' -> {
                    braceDepth++
                    hasContentInCurrentArg = true
                }

                '}' -> braceDepth = (braceDepth - 1).coerceAtLeast(0)

                ',' -> {
                    if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                        if (hasContentInCurrentArg) {
                            count++
                            hasContentInCurrentArg = false
                        }
                    }
                }

                else -> {
                    if (!ch.isWhitespace()) {
                        hasContentInCurrentArg = true
                    }
                }
            }
        }
        if (hasContentInCurrentArg) {
            count++
        }
        return count
    }

    private fun countNewlinesBefore(
        text: String,
        offset: Int,
    ): Int {
        var newlines = 0
        for (i in 0 until offset.coerceAtMost(text.length)) {
            if (text[i] == '\n') newlines++
        }
        return newlines
    }
}
