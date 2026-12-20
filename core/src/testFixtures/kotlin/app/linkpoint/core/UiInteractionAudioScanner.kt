package app.linkpoint.core

import java.io.File

/**
 * Static scanner enforcing zero raw Compose `.clickable`, `.selectable`, and `.toggleable`
 * modifiers across `app/src/main/kotlin/app/linkpoint/viewer/ui/` outside the core audio
 * primitive files.
 *
 * Interactive controls in screen and component code must route through `Modifier.audioClickable`,
 * `Modifier.audioCombinedClickable`, `Modifier.audioSelectable`, `Modifier.audioToggleable`,
 * or shared themed primitives (`ThemedSwitchRow`, `ThemedCheckboxRow`, `ThemedTab`, etc.) so
 * every tap, selection, and toggle emits consistent semantic UI interaction audio.
 */
object UiInteractionAudioScanner {

    val ALLOWED_AUDIO_PRIMITIVE_FILES: Set<String> = setOf(
        "components/LinkpointUiAudio.kt",
        "components/AccessibleControls.kt",
        "components/ThemedControls.kt",
    )

    data class Violation(
        val filePath: String,
        val lineNumber: Int,
        val modifierName: String,
        val line: String,
    ) {
        override fun toString(): String = "$filePath:$lineNumber: raw .$modifierName(...) bypasses Linkpoint UI interaction audio. " +
            "Use Modifier.audio${modifierName.replaceFirstChar { it.uppercaseChar() }} " +
            "or a shared Themed* control -> ${line.trim()}"
    }

    private val RAW_MODIFIER_REGEX = Regex("""\.(clickable|selectable|toggleable)\s*[\(\{]""")

    fun resolveUiRoot(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/kotlin/app/linkpoint/viewer/ui from ${File(".").absolutePath}")
    }

    fun scanDirectory(uiRoot: File): List<Violation> {
        val violations = mutableListOf<Violation>()
        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(uiRoot).path }
            .forEach { file ->
                val relativePath = file.relativeTo(uiRoot).path.replace('\\', '/')
                violations += scanSource(relativePath, file.readText())
            }
        return violations
    }

    fun scanSource(
        relativePath: String,
        source: String,
    ): List<Violation> {
        val normalizedPath = relativePath.replace('\\', '/')
        if (normalizedPath in ALLOWED_AUDIO_PRIMITIVE_FILES) {
            return emptyList()
        }
        val sanitized = maskCommentsAndStrings(source)
        val rawLines = source.lines()
        val violations = mutableListOf<Violation>()

        for (match in RAW_MODIFIER_REGEX.findAll(sanitized)) {
            val modifierName = match.groupValues[1]
            val lineNumber = countNewlinesBefore(source, match.range.first) + 1
            violations += Violation(
                filePath = normalizedPath,
                lineNumber = lineNumber,
                modifierName = modifierName,
                line = rawLines.getOrElse(lineNumber - 1) { "" },
            )
        }
        return violations
    }

    private fun countNewlinesBefore(
        source: String,
        index: Int,
    ): Int {
        var count = 0
        for (i in 0 until index.coerceAtMost(source.length)) {
            if (source[i] == '\n') count++
        }
        return count
    }

    private fun maskCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                c == '/' && next == '/' -> {
                    out.append("  ")
                    i += 2
                    while (i < n && source[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }

                c == '/' && next == '*' -> {
                    out.append("  ")
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        when {
                            source[i] == '/' && i + 1 < n && source[i + 1] == '*' -> {
                                depth++
                                out.append("  ")
                                i += 2
                            }

                            source[i] == '*' && i + 1 < n && source[i + 1] == '/' -> {
                                depth--
                                out.append("  ")
                                i += 2
                            }

                            source[i] == '\n' -> {
                                out.append('\n')
                                i++
                            }

                            else -> {
                                out.append(' ')
                                i++
                            }
                        }
                    }
                }

                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    out.append("   ")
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

                c == '"' -> {
                    out.append(' ')
                    i++
                    while (i < n) {
                        val ch = source[i]
                        if (ch == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else if (ch == '"') {
                            out.append(' ')
                            i++
                            break
                        } else {
                            out.append(if (ch == '\n') '\n' else ' ')
                            i++
                        }
                    }
                }

                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }
}
