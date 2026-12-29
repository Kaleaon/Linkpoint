package app.linkpoint.core

import java.io.File

/**
 * Static scanner preventing `:app` production code from introducing unguarded `.launch(...)` calls
 * on Storage Access Framework (SAF), `GetContent`, or Photo Picker `ActivityResultLauncher`
 * instances.
 *
 * Devices without a system document or photo picker (such as XR headsets, minimal AOSP builds, and
 * restricted work profiles) throw [android.content.ActivityNotFoundException] from raw `.launch()`.
 * All such launches must go through `safeLaunch(...)` in
 * `app.linkpoint.viewer.ui.ActivityResultLauncherExt.kt`.
 */
object SafAndPhotoPickerLaunchScanner {

    data class Violation(
        val filePath: String,
        val lineNumber: Int,
        val launcherName: String,
        val line: String,
    ) {
        override fun toString(): String = "$filePath:$lineNumber: unguarded .launch(...) on SAF/Photo Picker launcher '$launcherName'. " +
            "Use safeLaunch(...) from ActivityResultLauncherExt.kt -> ${line.trim()}"
    }

    private val PICKER_CONTRACT_NAMES = listOf(
        "OpenDocument",
        "OpenMultipleDocuments",
        "OpenDocumentTree",
        "CreateDocument",
        "GetContent",
        "GetMultipleContents",
        "PickVisualMedia",
        "PickMultipleVisualMedia",
    ).joinToString("|")

    private val LAUNCHER_DECLARATION_REGEX = Regex(
        """\b(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::[^=]+)?=\s*(?:rememberLauncherForActivityResult|registerForActivityResult)\s*\(""",
    )

    private val PICKER_CONTRACT_REGEX = Regex(
        """\b(?:ActivityResultContracts\s*\.\s*)?(?:$PICKER_CONTRACT_NAMES)\s*\(""",
    )

    private val PICK_VISUAL_MEDIA_REQUEST_LAUNCH_REGEX = Regex(
        """\b([A-Za-z_][A-Za-z0-9_]*)\s*\.\s*launch\s*\(\s*PickVisualMediaRequest\s*\(""",
    )

    fun resolveAppMainRoot(): File {
        val candidates = listOf(
            File("src/main/kotlin"),
            File("app/src/main/kotlin"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/kotlin from ${File(".").absolutePath}")
    }

    fun scanDirectory(mainRoot: File): List<Violation> {
        val violations = mutableListOf<Violation>()
        mainRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relativePath = file.relativeTo(mainRoot).path.replace('\\', '/')
                violations += scanSource(relativePath, file.readText())
            }
        return violations
    }

    fun scanSource(
        filePath: String,
        source: String,
    ): List<Violation> {
        val sanitized = maskCommentsAndStrings(source)
        val rawLines = source.lines()
        val pickerLauncherNames = linkedSetOf<String>()

        for (match in LAUNCHER_DECLARATION_REGEX.findAll(sanitized)) {
            val launcherName = match.groupValues[1]
            val openParenIndex = match.range.last
            val args = extractParenthesizedContent(sanitized, openParenIndex) ?: continue
            if (PICKER_CONTRACT_REGEX.containsMatchIn(args)) {
                pickerLauncherNames += launcherName
            }
        }

        val violations = mutableListOf<Violation>()
        val seenLines = hashSetOf<Pair<Int, String>>()

        for (launcherName in pickerLauncherNames) {
            val rawLaunchRegex = Regex("""\b${Regex.escape(launcherName)}\s*\.\s*launch\s*\(""")
            for (match in rawLaunchRegex.findAll(sanitized)) {
                val lineNumber = countNewlinesBefore(source, match.range.first) + 1
                if (seenLines.add(lineNumber to launcherName)) {
                    violations += Violation(
                        filePath = filePath,
                        lineNumber = lineNumber,
                        launcherName = launcherName,
                        line = rawLines.getOrElse(lineNumber - 1) { "" },
                    )
                }
            }
        }

        // Also catch raw .launch(PickVisualMediaRequest(...)) even if the launcher was passed in as a parameter.
        for (match in PICK_VISUAL_MEDIA_REQUEST_LAUNCH_REGEX.findAll(sanitized)) {
            val launcherName = match.groupValues[1]
            val lineNumber = countNewlinesBefore(source, match.range.first) + 1
            if (seenLines.add(lineNumber to launcherName)) {
                violations += Violation(
                    filePath = filePath,
                    lineNumber = lineNumber,
                    launcherName = launcherName,
                    line = rawLines.getOrElse(lineNumber - 1) { "" },
                )
            }
        }

        return violations.sortedBy { it.lineNumber }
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

    private fun extractParenthesizedContent(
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
