package app.linkpoint.core.net

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ExperiencePermissionDecision
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.ExperienceSummary
import java.net.URLEncoder
import java.util.UUID

/** Parsed simulator `ExperienceMessage` notice delivered via `EventQueueGet`. */
data class ExperienceNotice(
    val message: String,
    val experienceId: UUID? = null,
    val experienceName: String = "",
    val objectId: UUID? = null,
    val objectName: String = "",
    val modal: Boolean = false,
)

/**
 * Pure LLSD parsers and encoders for Second Life Experience `EventQueueGet` events
 * (`ExperiencePermissionRequest`, `ExperienceMessage`) and HTTP capabilities
 * (`GetExperienceInfo`, `UpdateAgentExperiences`).
 */
object ExperienceProtocol {

    private val NIL_UUID: UUID = UUID(0L, 0L)

    /**
     * Parses an `EventQueueGet` `ExperiencePermissionRequest` event body.
     * Returns `null` when no valid non-null `experience_id` is present.
     */
    fun parseExperiencePermissionRequest(
        body: Map<String, Any?>,
        receivedAtMs: Long,
    ): ExperiencePermissionPrompt? {
        val data = unwrapEventMap(body)
        val experienceId = parseUuid(
            data["experience_id"]
                ?: data["ExperienceID"]
                ?: data["public_id"]
                ?: body["experience_id"]
                ?: body["ExperienceID"],
        ) ?: return null

        val objectId = parseUuid(
            data["object_id"]
                ?: data["ObjectID"]
                ?: data["task_id"]
                ?: data["TaskID"]
                ?: data["source_id"],
        )
        val objectName = firstNonBlankString(
            data["object_name"],
            data["ObjectName"],
            data["task_name"],
        )
        val ownerId = parseUuid(
            data["owner_id"]
                ?: data["OwnerID"]
                ?: data["agent_id"]
                ?: data["AgentID"],
        )
        val ownerName = firstNonBlankString(
            data["owner_name"],
            data["OwnerName"],
        )
        val experienceName = firstNonBlankString(
            data["experience_name"],
            data["ExperienceName"],
            data["name"],
            data["Name"],
        )
        val description = firstNonBlankString(
            data["description"],
            data["Description"],
        )
        val permissionMessage = firstNonBlankString(
            data["message"],
            data["Message"],
            data["permission_text"],
            data["permission"],
        )

        return ExperiencePermissionPrompt(
            experienceId = experienceId,
            objectId = objectId,
            objectName = objectName,
            ownerId = ownerId,
            ownerName = ownerName,
            experienceName = experienceName,
            description = description,
            permissionMessage = permissionMessage,
            receivedAt = receivedAtMs,
        )
    }

    /**
     * Parses an `EventQueueGet` `ExperienceMessage` event body.
     * Returns `null` when no non-blank message text is present.
     */
    fun parseExperienceMessage(body: Map<String, Any?>): ExperienceNotice? {
        val data = unwrapEventMap(body)
        val message = firstNonBlankString(
            data["Message"],
            data["message"],
            body["Message"],
            body["message"],
            data["text"],
            data["Text"],
        )
        if (message.isBlank()) return null

        val experienceId = parseUuid(
            data["experience_id"]
                ?: data["ExperienceID"]
                ?: body["experience_id"]
                ?: body["ExperienceID"],
        )
        val experienceName = firstNonBlankString(
            data["experience_name"],
            data["ExperienceName"],
            body["experience_name"],
            body["ExperienceName"],
        )
        val objectId = parseUuid(
            data["object_id"]
                ?: data["ObjectID"]
                ?: body["object_id"]
                ?: body["ObjectID"],
        )
        val objectName = firstNonBlankString(
            data["object_name"],
            data["ObjectName"],
            body["object_name"],
            body["ObjectName"],
        )
        val modalRaw = data["Modal"] ?: data["modal"] ?: body["Modal"] ?: body["modal"]
        val modal = when (modalRaw) {
            is Boolean -> modalRaw
            is Number -> modalRaw.toInt() != 0
            else -> false
        }

        return ExperienceNotice(
            message = message,
            experienceId = experienceId,
            experienceName = experienceName,
            objectId = objectId,
            objectName = objectName,
            modal = modal,
        )
    }

    /**
     * Parses a `GetExperienceInfo` LLSD response into an [ExperienceSummary].
     * Supports both the canonical `{"experience_keys": [ { ... } ]}` envelope and a flat map.
     */
    fun parseExperienceSummary(
        raw: Any?,
        requestedExperienceId: UUID,
    ): ExperienceSummary? {
        val rootMap = raw.asLlsdMap() ?: return null
        val keysList = rootMap["experience_keys"].asLlsdList()
        val entry = if (keysList != null) {
            keysList.mapNotNull { it.asLlsdMap() }.firstOrNull { m ->
                parseUuid(
                    m["public_id"]
                        ?: m["experience_id"]
                        ?: m["ExperienceID"]
                        ?: m["id"],
                ) == requestedExperienceId
            }
        } else {
            rootMap
        } ?: return null

        val parsedEntryId = parseUuid(
            entry["public_id"]
                ?: entry["experience_id"]
                ?: entry["ExperienceID"]
                ?: entry["id"],
        )
        if (parsedEntryId != null && parsedEntryId != requestedExperienceId) {
            return null
        }
        val experienceId = parsedEntryId ?: requestedExperienceId

        val name = firstNonBlankString(
            entry["name"],
            entry["Name"],
            entry["experience_name"],
            entry["ExperienceName"],
        )
        val description = firstNonBlankString(
            entry["description"],
            entry["Description"],
        )
        val ownerId = parseUuid(
            entry["agent_id"]
                ?: entry["owner_id"]
                ?: entry["OwnerID"],
        )
        val ownerName = firstNonBlankString(
            entry["owner_name"],
            entry["OwnerName"],
        )
        val groupId = parseUuid(entry["group_id"] ?: entry["GroupID"])
        val logoId = parseUuid(entry["logo"] ?: entry["logo_id"])
        val maturity = (entry["maturity"] as? Number)?.toInt() ?: 0
        val properties = (entry["properties"] as? Number)?.toInt() ?: 0
        val slurl = firstNonBlankString(entry["slurl"], entry["Slurl"])

        if (name.isBlank() && description.isBlank() && ownerId == null && ownerName.isBlank()) {
            return null
        }

        return ExperienceSummary(
            experienceId = experienceId,
            name = name,
            description = description,
            ownerId = ownerId,
            ownerName = ownerName,
            groupId = groupId,
            logoId = logoId,
            maturity = maturity,
            properties = properties,
            slurl = slurl,
        )
    }

    /**
     * Builds the `GetExperienceInfo` HTTP GET URL with the `experience_id` query parameter.
     */
    fun buildGetExperienceInfoUrl(capUrl: String, experienceId: UUID): String {
        val separator = if ('?' in capUrl) '&' else '?'
        val encodedId = URLEncoder.encode(experienceId.toString(), Charsets.UTF_8.name())
        return "$capUrl${separator}experience_id=$encodedId"
    }

    /**
     * Encodes the LLSD XML payload for `UpdateAgentExperiences`.
     * - [ExperiencePermissionDecision.ALLOW] -> `{"allowed": [<uuid>]}`
     * - [ExperiencePermissionDecision.BLOCK] -> `{"blocked": [<uuid>]}`
     * - [ExperiencePermissionDecision.IGNORE] -> `null` (local dismiss, no server write)
     */
    fun encodeUpdateAgentExperiencesPayload(
        experienceId: UUID,
        decision: ExperiencePermissionDecision,
    ): ByteArray? {
        val payloadMap = when (decision) {
            ExperiencePermissionDecision.ALLOW -> mapOf("allowed" to listOf(experienceId))
            ExperiencePermissionDecision.BLOCK -> mapOf("blocked" to listOf(experienceId))
            ExperiencePermissionDecision.IGNORE -> return null
        }
        return Llsd.toXml(payloadMap).toByteArray(Charsets.UTF_8)
    }

    private fun unwrapEventMap(body: Map<String, Any?>): Map<String, Any?> {
        val nested = (body["Data"] as? List<*>)?.firstOrNull().asLlsdMap()
            ?: body["Data"].asLlsdMap()
            ?: (body["AlertData"] as? List<*>)?.firstOrNull().asLlsdMap()
            ?: body["AlertData"].asLlsdMap()
            ?: (body["ExperienceData"] as? List<*>)?.firstOrNull().asLlsdMap()
            ?: body["ExperienceData"].asLlsdMap()
        return nested ?: body
    }

    private fun parseUuid(raw: Any?): UUID? = when (raw) {
        is UUID -> raw.takeUnless { it == NIL_UUID }

        is String -> raw.trim().takeIf { it.isNotEmpty() }?.let { str ->
            runCatching { UUID.fromString(str) }.getOrNull()?.takeUnless { it == NIL_UUID }
        }

        else -> null
    }

    private fun firstNonBlankString(vararg values: Any?): String {
        for (v in values) {
            val s = (v as? String)?.trim()
            if (!s.isNullOrEmpty()) return s
        }
        return ""
    }
}
