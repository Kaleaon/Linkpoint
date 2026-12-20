package app.linkpoint.core.scene

/**
 * Pure-Kotlin parser for Filament `.mat` material definition files so they can be compiled
 * directly into mobile `.filamat` binary payloads on Android via `filamat-android`'s
 * `MaterialBuilder` without requiring an offline desktop `matc` binary.
 */
data class ParsedMatParameter(
    val type: String,
    val name: String,
    val format: String? = null,
    val precision: String? = null,
    val arraySize: Int? = null,
)

data class ParsedMatFile(
    val name: String,
    val shadingModel: String = "lit",
    val reflections: String = "default",
    val blending: String = "opaque",
    val transparency: String = "default",
    val vertexDomain: String = "object",
    val culling: String = "back",
    val doubleSided: Boolean = false,
    val depthWrite: Boolean? = null,
    val depthCulling: Boolean = true,
    val colorWrite: Boolean = true,
    val flipUV: Boolean = true,
    val linearFog: Boolean = false,
    val maskThreshold: Float? = null,
    val postLightingBlending: String? = null,
    val specularAntiAliasing: Boolean = false,
    val specularAntiAliasingVariance: Float? = null,
    val specularAntiAliasingThreshold: Float? = null,
    val specularAmbientOcclusion: String? = null,
    val multiBounceAmbientOcclusion: Boolean = false,
    val variantFilter: List<String> = emptyList(),
    val requires: List<String> = emptyList(),
    val variables: List<String> = emptyList(),
    val parameters: List<ParsedMatParameter> = emptyList(),
    val vertexCode: String? = null,
    val fragmentCode: String,
)

object MatFileParser {
    private val includeDirectiveRegex = Regex("""^\s*//!include\s+(\S+)\s*$""")
    private val keyValRegex = Regex("""(\w+)\s*:\s*([A-Za-z0-9_.\-]+)""")
    private val paramBlockRegex = Regex("""\{([^{}]*)\}""")

    /**
     * Expand `//!include <file>` directives in [source] using [resolveInclude], matching
     * `tools/compile_materials.sh` so runtime `.mat` compilation and shader unit tests
     * see the exact same expanded source that `matc` compiles.
     */
    fun expandIncludes(
        source: String,
        resolveInclude: (String) -> String?,
    ): String {
        val sb = StringBuilder(source.length)
        val lines = source.lines()
        for ((index, line) in lines.withIndex()) {
            val match = includeDirectiveRegex.matchEntire(line)
            if (match != null) {
                val incName = match.groupValues[1].trim('"')
                val incContent = resolveInclude(incName)
                    ?: throw IllegalArgumentException("Include file '$incName' referenced by //!include not found")
                sb.append(incContent)
                if (!incContent.endsWith('\n')) sb.append('\n')
                sb.append('\n')
            } else {
                sb.append(line)
                if (index < lines.lastIndex) sb.append('\n')
            }
        }
        return sb.toString()
    }

    fun parse(source: String): ParsedMatFile {
        val cleaned = stripComments(source)
        val materialBody = extractBlock(cleaned, "material")
            ?: throw IllegalArgumentException("Missing 'material { ... }' block in .mat source")
        val vertexBody = extractBlock(cleaned, "vertex")?.trim()?.takeIf { it.isNotEmpty() }
        val fragmentBody = extractBlock(cleaned, "fragment")?.trim()
            ?: throw IllegalArgumentException("Missing 'fragment { ... }' block in .mat source")

        val scalars = HashMap<String, String>()
        val variantFilter = ArrayList<String>()
        val requires = ArrayList<String>()
        val variables = ArrayList<String>()
        val parameters = ArrayList<ParsedMatParameter>()

        val variantFilterArray = extractArray(materialBody, "variantFilter")
        if (variantFilterArray != null) {
            variantFilterArray.split(',')
                .map { it.trim().trim('"', '\'') }
                .filter { it.isNotEmpty() }
                .forEach { variantFilter += it }
        }

        val reqArray = extractArray(materialBody, "requires")
        if (reqArray != null) {
            reqArray.split(',')
                .map { it.trim().trim('"', '\'') }
                .filter { it.isNotEmpty() }
                .forEach { requires += it }
        }

        val varsArray = extractArray(materialBody, "variables")
        if (varsArray != null) {
            varsArray.split(',')
                .map { it.trim().trim('"', '\'') }
                .filter { it.isNotEmpty() }
                .forEach { variables += it }
        }

        val paramsArray = extractArray(materialBody, "parameters")
        if (paramsArray != null) {
            for (match in paramBlockRegex.findAll(paramsArray)) {
                val fields = HashMap<String, String>()
                for (kv in keyValRegex.findAll(match.groupValues[1])) {
                    fields[kv.groupValues[1].trim()] = kv.groupValues[2].trim().trim('"', '\'')
                }
                val rawType = fields["type"] ?: continue
                val name = fields["name"] ?: continue
                val bracketStart = rawType.indexOf('[')
                val (baseType, arrSize) = if (bracketStart > 0 && rawType.endsWith(']')) {
                    rawType.substring(0, bracketStart) to rawType.substring(bracketStart + 1, rawType.length - 1).toIntOrNull()
                } else {
                    rawType to null
                }
                parameters += ParsedMatParameter(
                    type = baseType,
                    name = name,
                    format = fields["format"],
                    precision = fields["precision"],
                    arraySize = arrSize,
                )
            }
        }

        // Remove array blocks before scanning top-level scalar key:value properties.
        val bodyWithoutArrays = stripBrackets(materialBody)
        for (kv in keyValRegex.findAll(bodyWithoutArrays)) {
            val k = kv.groupValues[1].trim()
            val v = kv.groupValues[2].trim().trim('"', '\'')
            scalars[k] = v
        }

        return ParsedMatFile(
            name = scalars["name"] ?: "unnamed",
            shadingModel = scalars["shadingModel"] ?: "lit",
            reflections = scalars["reflections"] ?: "default",
            blending = scalars["blending"] ?: "opaque",
            transparency = scalars["transparency"] ?: "default",
            vertexDomain = scalars["vertexDomain"] ?: "object",
            culling = scalars["culling"] ?: "back",
            doubleSided = scalars["doubleSided"]?.equals("true", ignoreCase = true) ?: false,
            depthWrite = scalars["depthWrite"]?.let { it.equals("true", ignoreCase = true) },
            depthCulling = scalars["depthCulling"]?.equals("true", ignoreCase = true) ?: true,
            colorWrite = scalars["colorWrite"]?.equals("true", ignoreCase = true) ?: true,
            flipUV = scalars["flipUV"]?.equals("true", ignoreCase = true) ?: true,
            linearFog = scalars["linearFog"]?.equals("true", ignoreCase = true) ?: false,
            maskThreshold = scalars["maskThreshold"]?.toFloatOrNull(),
            postLightingBlending = scalars["postLightingBlending"],
            specularAntiAliasing = scalars["specularAntiAliasing"]?.equals("true", ignoreCase = true) ?: false,
            specularAntiAliasingVariance = scalars["specularAntiAliasingVariance"]?.toFloatOrNull(),
            specularAntiAliasingThreshold = scalars["specularAntiAliasingThreshold"]?.toFloatOrNull(),
            specularAmbientOcclusion = scalars["specularAmbientOcclusion"],
            multiBounceAmbientOcclusion = scalars["multiBounceAmbientOcclusion"]?.equals("true", ignoreCase = true) ?: false,
            variantFilter = variantFilter,
            requires = requires,
            variables = variables,
            parameters = parameters,
            vertexCode = vertexBody,
            fragmentCode = fragmentBody,
        )
    }

    private fun stripComments(src: String): String {
        val sb = StringBuilder(src.length)
        var i = 0
        var inString = false
        while (i < src.length) {
            val c = src[i]
            if (c == '"' && (i == 0 || src[i - 1] != '\\')) {
                inString = !inString
                sb.append(c)
                i++
            } else if (!inString && c == '/' && i + 1 < src.length && src[i + 1] == '/') {
                i += 2
                while (i < src.length && src[i] != '\n') i++
            } else if (!inString && c == '/' && i + 1 < src.length && src[i + 1] == '*') {
                i += 2
                while (i + 1 < src.length && !(src[i] == '*' && src[i + 1] == '/')) i++
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun extractBlock(src: String, blockName: String): String? {
        val match = Regex("""\b$blockName\s*\{""").find(src) ?: return null
        val startBrace = match.range.last
        var depth = 0
        var i = startBrace
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++

                '}' -> {
                    depth--
                    if (depth == 0) {
                        return src.substring(startBrace + 1, i)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun extractArray(src: String, key: String): String? {
        val match = Regex("""\b$key\s*:\s*\[""").find(src) ?: return null
        val startBracket = match.range.last
        var depth = 0
        var i = startBracket
        while (i < src.length) {
            when (src[i]) {
                '[' -> depth++

                ']' -> {
                    depth--
                    if (depth == 0) {
                        return src.substring(startBracket + 1, i)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun stripBrackets(src: String): String {
        val sb = StringBuilder(src.length)
        var depth = 0
        for (c in src) {
            when (c) {
                '[' -> depth++
                ']' -> if (depth > 0) depth--
                else -> if (depth == 0) sb.append(c)
            }
        }
        return sb.toString()
    }
}
