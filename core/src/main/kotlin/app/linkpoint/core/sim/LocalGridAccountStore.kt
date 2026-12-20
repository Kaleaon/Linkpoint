package app.linkpoint.core.sim

import app.linkpoint.core.login.LoginClient
import java.io.File
import java.util.Properties
import java.util.UUID

/** Summary of a local resident account persisted in `residents.properties`. */
data class LocalGridAccountInfo(
    val id: UUID,
    val rootFolderId: UUID,
    val firstName: String,
    val lastName: String,
    val passwordHash: String? = null,
) {
    val fullName: String get() = "$firstName $lastName"
    val hasCustomPassword: Boolean get() = !passwordHash.isNullOrBlank()
}

/**
 * Thread-safe persistence helper for local sandbox resident accounts (`residents.properties`).
 *
 * Format per property value:
 * - Legacy 4-field format: `uuid|rootUuid|first|last`
 * - Extended 5-field format: `uuid|rootUuid|first|last|passwordHash`
 */
object LocalGridAccountStore {
    private val lock = Any()

    fun listAccounts(storageFile: File): List<LocalGridAccountInfo> = synchronized(lock) {
        readMap(storageFile).values.sortedBy { it.fullName.lowercase() }
    }

    fun createAccount(
        storageFile: File,
        firstName: String,
        lastName: String,
        password: String? = null,
    ): LocalGridAccountInfo = synchronized(lock) {
        val cleanFirst = normalizeName(firstName, "Resident")
        val cleanLast = normalizeName(lastName, "Visitor")
        val key = accountKey(cleanFirst, cleanLast)
        val map = readMap(storageFile)
        val existing = map[key]
        require(existing == null) { "Account '$cleanFirst $cleanLast' already exists." }
        val hash = password?.takeIf { it.isNotBlank() }?.let { LoginClient.hashPassword(it) }
        val created = LocalGridAccountInfo(
            id = UUID.randomUUID(),
            rootFolderId = UUID.randomUUID(),
            firstName = cleanFirst,
            lastName = cleanLast,
            passwordHash = hash,
        )
        map[key] = created
        writeMap(storageFile, map)
        created
    }

    fun resetPassword(
        storageFile: File,
        firstName: String,
        lastName: String,
        newPassword: String,
    ): LocalGridAccountInfo = synchronized(lock) {
        val cleanFirst = normalizeName(firstName, "Resident")
        val cleanLast = normalizeName(lastName, "Visitor")
        require(newPassword.isNotBlank()) { "New password must not be blank." }
        val key = accountKey(cleanFirst, cleanLast)
        val map = readMap(storageFile)
        val existing = map[key]
            ?: throw IllegalArgumentException("Account '$cleanFirst $cleanLast' not found.")
        val updated = existing.copy(passwordHash = LoginClient.hashPassword(newPassword))
        map[key] = updated
        writeMap(storageFile, map)
        updated
    }

    fun accountKey(firstName: String, lastName: String): String = "${firstName.trim().lowercase()} ${lastName.trim().lowercase()}"

    private fun normalizeName(input: String, fallback: String): String = input.trim().replace(Regex("\\s+"), "").replace('|', '_').ifEmpty { fallback }

    internal fun parseLine(display: String): LocalGridAccountInfo? {
        val fields = display.split('|')
        if (fields.size >= 4) {
            val id = runCatching { UUID.fromString(fields[0]) }.getOrNull()
            val root = runCatching { UUID.fromString(fields[1]) }.getOrNull()
            if (id != null && root != null && fields[2].isNotBlank() && fields[3].isNotBlank()) {
                val hash = fields.getOrNull(4)?.takeIf { it.isNotBlank() }
                return LocalGridAccountInfo(
                    id = id,
                    rootFolderId = root,
                    firstName = fields[2],
                    lastName = fields[3],
                    passwordHash = hash,
                )
            }
        }
        return null
    }

    internal fun formatLine(info: LocalGridAccountInfo): String = if (info.passwordHash.isNullOrBlank()) {
        "${info.id}|${info.rootFolderId}|${info.firstName}|${info.lastName}"
    } else {
        "${info.id}|${info.rootFolderId}|${info.firstName}|${info.lastName}|${info.passwordHash}"
    }

    private fun readMap(storageFile: File): LinkedHashMap<String, LocalGridAccountInfo> {
        val result = LinkedHashMap<String, LocalGridAccountInfo>()
        if (!storageFile.isFile) return result
        val values = Properties()
        storageFile.inputStream().use(values::load)
        for ((key, value) in values) {
            val name = key.toString()
            if (name.isBlank()) continue
            val parsed = parseLine(value.toString())
            if (parsed != null) {
                result[name] = parsed
            }
        }
        return result
    }

    private fun writeMap(storageFile: File, map: Map<String, LocalGridAccountInfo>) {
        storageFile.parentFile?.mkdirs()
        val values = Properties()
        map.forEach { (key, info) -> values[key] = formatLine(info) }
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.outputStream().use { values.store(it, "Linkpoint local region residents") }
        if (!tmp.renameTo(storageFile)) {
            tmp.copyTo(storageFile, overwrite = true)
            val _ = tmp.delete()
        }
    }
}
