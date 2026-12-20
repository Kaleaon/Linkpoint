package app.linkpoint.viewer.data

import androidx.core.content.edit
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpLocalServer
import app.linkpoint.core.mcp.McpPolicyController

// Local MCP Server & Phase 1 Studio preferences.
// All non-secret preference keys are backed by PrefsKeyRegistry.

internal fun Prefs.readMcpEnabled(): Boolean = sp.getBoolean("mcp_enabled", false)

internal fun Prefs.writeMcpEnabled(value: Boolean) {
    sp.edit { putBoolean("mcp_enabled", value) }
}

internal fun Prefs.readMcpAppFunctionsEnabled(): Boolean = sp.getBoolean("mcp_app_functions_enabled", true)

internal fun Prefs.writeMcpAppFunctionsEnabled(value: Boolean) {
    sp.edit { putBoolean("mcp_app_functions_enabled", value) }
}

internal fun Prefs.readExternalRoutineIntentEnabled(): Boolean = sp.getBoolean("external_routine_intent_enabled", false)

internal fun Prefs.writeExternalRoutineIntentEnabled(value: Boolean) {
    sp.edit { putBoolean("external_routine_intent_enabled", value) }
}

internal fun Prefs.readMcpLanEnabled(): Boolean = sp.getBoolean("mcp_lan_enabled", false)

internal fun Prefs.writeMcpLanEnabled(value: Boolean) {
    sp.edit { putBoolean("mcp_lan_enabled", value) }
}

internal fun Prefs.readMcpAccessScope(): McpAccessScope {
    val saved = sp.getString("mcp_access_scope", null)
    val parsed = saved?.let { raw ->
        runCatching { McpAccessScope.valueOf(raw) }.getOrNull()
    }
    if (parsed != null) return parsed
    return if (mcpLanEnabled) {
        McpAccessScope.LAN
    } else {
        McpAccessScope.LOOPBACK
    }
}

internal fun Prefs.writeMcpAccessScope(value: McpAccessScope) {
    sp.edit {
        putString("mcp_access_scope", value.name)
        putBoolean(
            "mcp_lan_enabled",
            value == McpAccessScope.LAN || value == McpAccessScope.REMOTE_PUBLIC,
        )
    }
}

internal fun Prefs.readMcpPublicEndpointUrl(): String = sp.getString("mcp_public_endpoint_url", "")?.trim().orEmpty()

internal fun Prefs.writeMcpPublicEndpointUrl(value: String) {
    sp.edit { putString("mcp_public_endpoint_url", value.trim().take(512)) }
}

internal fun Prefs.readMcpRelayUrl(): String = sp.getString("mcp_relay_url", "")?.trim().orEmpty()

internal fun Prefs.writeMcpRelayUrl(value: String) {
    sp.edit { putString("mcp_relay_url", value.trim().take(512)) }
}

internal fun Prefs.readMcpPort(): Int = sp.getInt("mcp_port", McpLocalServer.DEFAULT_PORT).coerceIn(1024, 65535)

internal fun Prefs.writeMcpPort(value: Int) {
    sp.edit { putInt("mcp_port", value.coerceIn(1024, 65535)) }
}

internal fun Prefs.readMcpApprovalTimeoutMs(): Long = sp.getLong(
    "mcp_approval_timeout_ms",
    McpPolicyController.DEFAULT_APPROVAL_TIMEOUT_MS,
).coerceIn(
    McpPolicyController.MIN_APPROVAL_TIMEOUT_MS,
    McpPolicyController.MAX_APPROVAL_TIMEOUT_MS,
)

internal fun Prefs.writeMcpApprovalTimeoutMs(value: Long) {
    sp.edit {
        putLong(
            "mcp_approval_timeout_ms",
            value.coerceIn(
                McpPolicyController.MIN_APPROVAL_TIMEOUT_MS,
                McpPolicyController.MAX_APPROVAL_TIMEOUT_MS,
            ),
        )
    }
}

internal fun Prefs.readOrGenerateMcpBearerToken(): String {
    secrets.get(Prefs.MCP_BEARER_TOKEN).takeIf { it.length >= 16 }?.let { return it }
    val generated = McpLocalServer.generateBearerToken()
    secrets.put(Prefs.MCP_BEARER_TOKEN, generated)
    return generated
}

internal fun Prefs.rotateMcpBearerTokenInternal(): String {
    val generated = McpLocalServer.generateBearerToken()
    secrets.put(Prefs.MCP_BEARER_TOKEN, generated)
    return generated
}

internal fun Prefs.readOrGenerateMcpRelayToken(): String {
    val existingBearer = secrets.get(Prefs.MCP_BEARER_TOKEN)
    secrets.get(Prefs.MCP_RELAY_TOKEN)
        .takeIf { it.length >= 16 && it != existingBearer }
        ?.let { return it }
    return rotateMcpRelayTokenWithBearer(existingBearer)
}

internal fun Prefs.rotateMcpRelayTokenInternal(): String = rotateMcpRelayTokenWithBearer(secrets.get(Prefs.MCP_BEARER_TOKEN))

private fun Prefs.rotateMcpRelayTokenWithBearer(existingBearer: String): String {
    var generated = McpLocalServer.generateBearerToken()
    while (generated == existingBearer) {
        generated = McpLocalServer.generateBearerToken()
    }
    secrets.put(Prefs.MCP_RELAY_TOKEN, generated)
    return generated
}

internal fun Prefs.readOrGenerateExternalRoutineTriggerToken(): String {
    val existingBearer = secrets.get(Prefs.MCP_BEARER_TOKEN)
    val existingRelay = secrets.get(Prefs.MCP_RELAY_TOKEN)
    secrets.get(Prefs.EXTERNAL_ROUTINE_TRIGGER_TOKEN)
        .takeIf { it.length >= 16 && it != existingBearer && it != existingRelay }
        ?.let { return it }
    return rotateExternalRoutineTriggerTokenInternal()
}

internal fun Prefs.rotateExternalRoutineTriggerTokenInternal(): String {
    val existingBearer = secrets.get(Prefs.MCP_BEARER_TOKEN)
    val existingRelay = secrets.get(Prefs.MCP_RELAY_TOKEN)
    var generated = McpLocalServer.generateBearerToken()
    while (generated == existingBearer || generated == existingRelay) {
        generated = McpLocalServer.generateBearerToken()
    }
    secrets.put(Prefs.EXTERNAL_ROUTINE_TRIGGER_TOKEN, generated)
    return generated
}

internal fun Prefs.readMcpToolPermissions(): Map<String, String> {
    val raw = sp.getString("mcp_tool_permissions", null).orEmpty()
    if (raw.isBlank()) return emptyMap()
    return raw.split(';').mapNotNull { entry ->
        val idx = entry.indexOf('=')
        if (idx > 0) entry.substring(0, idx) to entry.substring(idx + 1) else null
    }.toMap()
}

internal fun Prefs.writeMcpToolPermissions(perms: Map<String, String>) {
    val encoded = perms.entries.joinToString(";") { "${it.key}=${it.value}" }
    sp.edit { putString("mcp_tool_permissions", encoded) }
}

internal fun Prefs.readAutomationCustomRoutinesJson(gridScope: String = activeGridCacheKey): String {
    val scope = resolveGridScope(gridScope)
    val canonicalKey = "${Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_V2_PREFIX}$scope"
    if (sp.contains(canonicalKey)) {
        return sp.getString(canonicalKey, "").orEmpty()
    }
    if (sp.contains(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_LEGACY)) {
        val legacy = sp.getString(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_LEGACY, "").orEmpty()
        sp.edit {
            if (legacy.isNotBlank()) {
                putString(canonicalKey, legacy)
            }
            remove(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_LEGACY)
        }
        return legacy
    }
    return ""
}

internal fun Prefs.writeAutomationCustomRoutinesJson(
    encoded: String,
    gridScope: String = activeGridCacheKey,
) {
    val scope = resolveGridScope(gridScope)
    val canonicalKey = "${Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_V2_PREFIX}$scope"
    sp.edit {
        putString(canonicalKey, encoded)
        if (sp.contains(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_LEGACY)) {
            remove(Prefs.KEY_AUTOMATION_CUSTOM_ROUTINES_LEGACY)
        }
    }
}

internal fun Prefs.readAutomationRulesJson(gridScope: String = activeGridCacheKey): String {
    val scope = resolveGridScope(gridScope)
    val canonicalKey = "${Prefs.KEY_AUTOMATION_RULES_V2_PREFIX}$scope"
    if (sp.contains(canonicalKey)) {
        return sp.getString(canonicalKey, "").orEmpty()
    }
    if (sp.contains(Prefs.KEY_AUTOMATION_RULES_LEGACY)) {
        val legacy = sp.getString(Prefs.KEY_AUTOMATION_RULES_LEGACY, "").orEmpty()
        sp.edit {
            if (legacy.isNotBlank()) {
                putString(canonicalKey, legacy)
            }
            remove(Prefs.KEY_AUTOMATION_RULES_LEGACY)
        }
        return legacy
    }
    return ""
}

internal fun Prefs.writeAutomationRulesJson(
    encoded: String,
    gridScope: String = activeGridCacheKey,
) {
    val scope = resolveGridScope(gridScope)
    val canonicalKey = "${Prefs.KEY_AUTOMATION_RULES_V2_PREFIX}$scope"
    sp.edit {
        putString(canonicalKey, encoded)
        if (sp.contains(Prefs.KEY_AUTOMATION_RULES_LEGACY)) {
            remove(Prefs.KEY_AUTOMATION_RULES_LEGACY)
        }
    }
}
