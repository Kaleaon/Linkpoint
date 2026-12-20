package app.linkpoint.core.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Pure-JVM Android 17 platform AppFunctions schema generator and catalog filter.
 *
 * Projects every non-destructive tool in [McpCatalog.TOOLS] (reusing
 * [QuickRoutineRunner.isToolAllowedInRoutine] and additionally excluding `run_app_test_suite`)
 * plus the dynamic [RUN_QUICK_ROUTINE_TOOL_NAME] function into the platform AppFunctions v2 XML
 * asset (`assets/app_functions_v2.xml`) without KSP or Android SDK dependencies in `:core`.
 */
object McpAppFunctionsSchema {
    const val FUNCTION_ID_PREFIX: String = "app.linkpoint.viewer.mcp."
    const val RUN_QUICK_ROUTINE_TOOL_NAME: String = "run_quick_routine"
    const val RUN_QUICK_ROUTINE_FUNCTION_ID: String = "${FUNCTION_ID_PREFIX}$RUN_QUICK_ROUTINE_TOOL_NAME"
    const val SCHEMA_CATEGORY: String = "linkpoint_mcp"
    const val SCHEMA_VERSION: Long = 1L
    const val ASSET_FILE_NAME: String = "app_functions_v2.xml"

    /** Tools excluded from on-device AppFunctions even though they are not WORLD_BUILD. */
    val EXCLUDED_TOOL_NAMES: Set<String> = setOf("run_app_test_suite")

    private const val TYPE_BOOLEAN = 1
    private const val TYPE_DOUBLE = 4
    private const val TYPE_INT = 7
    private const val TYPE_STRING = 8

    /**
     * Returns `true` iff [tool] is safe to expose to Android 17 on-device agents via AppFunctions.
     * Enforces the same non-destructive boundary as [QuickRoutineRunner.isToolAllowedInRoutine]
     * (never [McpToolCategory.WORLD_BUILD] or [McpToolDefinition.requireConfirmationFloor]) and
     * additionally excludes [EXCLUDED_TOOL_NAMES] (`run_app_test_suite`).
     */
    fun isToolExposedToAppFunctions(tool: McpToolDefinition): Boolean = tool.category != McpToolCategory.WORLD_BUILD &&
        !tool.requireConfirmationFloor &&
        tool.name !in EXCLUDED_TOOL_NAMES

    /**
     * Returns `true` iff [toolName] is a known [McpCatalog.TOOLS] entry that passes both
     * [QuickRoutineRunner.isToolAllowedInRoutine] and [EXCLUDED_TOOL_NAMES].
     */
    fun isToolExposedToAppFunctions(toolName: String): Boolean = QuickRoutineRunner.isToolAllowedInRoutine(toolName) &&
        toolName !in EXCLUDED_TOOL_NAMES

    /** Returns all safe MCP tools from [tools] projected to Android 17 AppFunctions. */
    fun exposedMcpTools(tools: List<McpToolDefinition> = McpCatalog.TOOLS): List<McpToolDefinition> = tools.filter(::isToolExposedToAppFunctions)

    /** Canonical platform AppFunction identifier for an MCP tool or [RUN_QUICK_ROUTINE_TOOL_NAME]. */
    fun functionIdForTool(toolName: String): String = "$FUNCTION_ID_PREFIX$toolName"

    /**
     * Resolves an incoming platform AppFunction identifier (either full
     * `app.linkpoint.viewer.mcp.<name>` or bare `<name>`) to a permitted MCP tool name or
     * [RUN_QUICK_ROUTINE_TOOL_NAME], returning `null` for unknown or excluded tools.
     */
    fun toolNameFromFunctionId(functionId: String): String? {
        val candidate = functionId.trim().removePrefix(FUNCTION_ID_PREFIX)
        if (candidate.isEmpty()) return null
        if (candidate == RUN_QUICK_ROUTINE_TOOL_NAME) return RUN_QUICK_ROUTINE_TOOL_NAME
        return if (isToolExposedToAppFunctions(candidate)) candidate else null
    }

    /** Returns all platform AppFunction IDs (exposed safe MCP tools + [RUN_QUICK_ROUTINE_FUNCTION_ID]). */
    fun allFunctionIds(tools: List<McpToolDefinition> = McpCatalog.TOOLS): List<String> = exposedMcpTools(tools).map { functionIdForTool(it.name) } + RUN_QUICK_ROUTINE_FUNCTION_ID

    /**
     * Generates the Android 17 platform AppFunctions v2 XML schema document for all safe tools
     * in [tools] plus the dynamic `run_quick_routine` function.
     */
    fun generateXml(tools: List<McpToolDefinition> = McpCatalog.TOOLS): String {
        val safeTools = exposedMcpTools(tools)
        val sb = StringBuilder(16 * 1024)
        sb.appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
        sb.appendLine("<appfunctions>")
        for (tool in safeTools) {
            appendToolFunction(
                sb = sb,
                functionId = functionIdForTool(tool.name),
                schemaName = tool.name,
                enabledByDefault = tool.defaultPermission != McpToolPermission.OFF,
                displayName = tool.title,
                description = tool.description,
                inputSchema = tool.inputSchema,
            )
        }
        appendToolFunction(
            sb = sb,
            functionId = RUN_QUICK_ROUTINE_FUNCTION_ID,
            schemaName = RUN_QUICK_ROUTINE_TOOL_NAME,
            enabledByDefault = true,
            displayName = "Run Quick Routine",
            description = "Execute a saved built-in or custom Linkpoint Quick Routine by routineId or routineName.",
            inputSchema = runQuickRoutineInputSchema(),
        )
        sb.appendLine("</appfunctions>")
        return sb.toString()
    }

    private fun runQuickRoutineInputSchema(): JsonObject = JsonObject(
        mapOf(
            "type" to kotlinx.serialization.json.JsonPrimitive("object"),
            "properties" to JsonObject(
                mapOf(
                    "routineId" to JsonObject(mapOf("type" to kotlinx.serialization.json.JsonPrimitive("string"))),
                    "routineName" to JsonObject(mapOf("type" to kotlinx.serialization.json.JsonPrimitive("string"))),
                ),
            ),
        ),
    )

    private fun appendToolFunction(
        sb: StringBuilder,
        functionId: String,
        schemaName: String,
        enabledByDefault: Boolean,
        displayName: String,
        description: String,
        inputSchema: JsonObject,
    ) {
        val properties = (inputSchema["properties"] as? JsonObject).orEmpty()
        val requiredSet = (inputSchema["required"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toSet()
            .orEmpty()

        sb.appendLine("    <appfunction>")
        sb.appendLine("        <id>${escapeXml(functionId)}</id>")
        sb.appendLine("        <enabledByDefault>$enabledByDefault</enabledByDefault>")
        sb.appendLine("        <scope>global</scope>")
        sb.appendLine("        <schemaCategory>${escapeXml(SCHEMA_CATEGORY)}</schemaCategory>")
        sb.appendLine("        <schemaName>${escapeXml(schemaName)}</schemaName>")
        sb.appendLine("        <schemaVersion>$SCHEMA_VERSION</schemaVersion>")
        sb.appendLine("        <displayName>${escapeXml(displayName)}</displayName>")
        sb.appendLine("        <description>${escapeXml(description)}</description>")
        if (properties.isNotEmpty()) {
            sb.appendLine("        <parameters>")
            for ((paramName, rawSchema) in properties) {
                val jsonType = runCatching {
                    rawSchema.jsonObject["type"]?.jsonPrimitive?.contentOrNull
                }.getOrNull() ?: "string"
                val typeCode = mapJsonTypeToAppFunctionTypeCode(jsonType)
                val isRequired = paramName in requiredSet
                sb.appendLine("            <parameter>")
                sb.appendLine("                <name>${escapeXml(paramName)}</name>")
                sb.appendLine("                <isRequired>$isRequired</isRequired>")
                sb.appendLine("                <dataTypeMetadata>")
                sb.appendLine("                    <type>$typeCode</type>")
                sb.appendLine("                    <isNullable>${!isRequired}</isNullable>")
                sb.appendLine("                </dataTypeMetadata>")
                sb.appendLine("            </parameter>")
            }
            sb.appendLine("        </parameters>")
        }
        sb.appendLine("        <response>")
        sb.appendLine("            <valueType>")
        sb.appendLine("                <type>$TYPE_STRING</type>")
        sb.appendLine("                <isNullable>false</isNullable>")
        sb.appendLine("            </valueType>")
        sb.appendLine("        </response>")
        sb.appendLine("    </appfunction>")
    }

    internal fun mapJsonTypeToAppFunctionTypeCode(jsonType: String): Int = when (jsonType.lowercase()) {
        "boolean" -> TYPE_BOOLEAN
        "integer" -> TYPE_INT
        "number" -> TYPE_DOUBLE
        else -> TYPE_STRING
    }

    internal fun escapeXml(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}

/**
 * Pure-JVM CLI invoked by `:app`'s Gradle task to emit `app_functions_v2.xml` from
 * [McpCatalog.TOOLS] at build time without KSP.
 */
object McpAppFunctionsSchemaGeneratorCli {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.isNotEmpty() && args[0].isNotBlank()) {
            "Usage: McpAppFunctionsSchemaGeneratorCli <output-xml-path>"
        }
        val outputFile = File(args[0])
        outputFile.parentFile?.mkdirs()
        outputFile.writeText(McpAppFunctionsSchema.generateXml(), Charsets.UTF_8)
    }
}
