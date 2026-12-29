package app.linkpoint.viewer.data

import app.linkpoint.core.cache.GridCacheKey
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.io.encoding.Base64

/** Identifies the notecard target a persisted draft belongs to. */
sealed interface NotecardDraftKey {
    /** Stable, filesystem-safe storage stem identifying this target. */
    val storageKey: String

    data class Edit(val itemId: UUID) : NotecardDraftKey {
        override val storageKey: String = "edit-$itemId"
    }

    data class Create(val folderId: UUID) : NotecardDraftKey {
        override val storageKey: String = "create-$folderId"
    }
}

/**
 * Serializable unsaved notecard draft persisted per account.
 *
 * Intentionally carries title and body text only: raw embedded-item blocks
 * stay in memory for the active edit session and are never written to disk.
 */
data class NotecardDraft(
    val targetKey: String,
    val title: String,
    val bodyText: String,
    val updatedAtMs: Long,
) {
    constructor(
        key: NotecardDraftKey,
        title: String,
        bodyText: String,
        updatedAtMs: Long,
    ) : this(key.storageKey, title, bodyText, updatedAtMs)

    /** True when the draft contains user edits beyond the initial editor state. */
    fun hasMeaningfulChanges(
        isCreate: Boolean,
        defaultTitle: String,
        initialBody: String,
    ): Boolean {
        if (isCreate) {
            return bodyText.isNotBlank() || title != defaultTitle
        }
        return bodyText != initialBody
    }
}

/**
 * Grid- and account-scoped atomic disk store for unsaved notecard drafts.
 *
 * Canonical account scopes (`<gridCacheKey>_<64-hex-sha256>`) live under
 * `<rootDir>/<gridCacheKey>/<accountHash>/<storageKey>.draft`, matching
 * [LindenLedgerStore] and [ChatLogStore]. Non-canonical keys fall back to
 * `<rootDir>/<accountHash>/<storageKey>.draft`, where `<accountHash>` is a
 * truncated SHA-256 of the caller's account key so no raw account name reaches
 * the filesystem. Legacy flat drafts for canonical accounts are lazily migrated
 * into the grid-partitioned directory on access, and empty legacy directories
 * are pruned. Writes go to a sibling temp file and are renamed into place, so
 * a crash mid-save leaves either the previous draft or none, never a torn file.
 * Loads fail closed: absent, unreadable, corrupt, or target-mismatched content
 * returns null instead of throwing.
 */
class NotecardDraftStore(
    private val rootDir: File,
) {
    private val lock = Any()

    /** True when a draft file currently exists on disk for this key and account. */
    fun exists(
        accountKey: String,
        key: NotecardDraftKey,
    ): Boolean {
        val target = resolveFiles(accountKey, key) ?: return false
        return synchronized(lock) {
            if (target.primaryFile.isFile) {
                true
            } else {
                val legacy = target.legacyFile
                if (legacy != null && legacy.isFile) {
                    migrateLegacyFileLocked(legacy, target.primaryFile)
                    target.primaryFile.isFile || legacy.isFile
                } else {
                    false
                }
            }
        }
    }

    /**
     * Load a persisted draft for ([accountKey], [key]).
     * Returns null when absent, unreadable, corrupt, or mismatched against
     * [NotecardDraftKey.storageKey] (fail-closed, never throws).
     */
    fun load(
        accountKey: String,
        key: NotecardDraftKey,
    ): NotecardDraft? {
        val target = resolveFiles(accountKey, key) ?: return null
        return synchronized(lock) {
            val legacy = target.legacyFile
            if (!target.primaryFile.isFile && legacy != null && legacy.isFile) {
                migrateLegacyFileLocked(legacy, target.primaryFile)
            }
            val file = when {
                target.primaryFile.isFile -> target.primaryFile
                legacy != null && legacy.isFile -> legacy
                else -> return null
            }
            val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return null
            if (lines.size != FIELD_COUNT || lines[0] != MAGIC || lines[1] != key.storageKey) {
                return null
            }
            val updatedAtMs = lines[2].toLongOrNull() ?: return null
            val title = decodeField(lines[3]) ?: return null
            val body = decodeField(lines[4]) ?: return null
            if (body.length > MAX_BODY_CHARS) return null
            NotecardDraft(key.storageKey, title, body, updatedAtMs)
        }
    }

    /**
     * Atomically persist [draft] for ([accountKey], [key]).
     * Returns false for a blank account key, an over-cap body, or any IO
     * failure; a failed save never destroys a previously stored draft.
     */
    fun save(
        accountKey: String,
        key: NotecardDraftKey,
        draft: NotecardDraft,
    ): Boolean {
        if (draft.bodyText.length > MAX_BODY_CHARS) return false
        val target = resolveFiles(accountKey, key) ?: return false
        return synchronized(lock) {
            val saved = runCatching {
                val file = target.primaryFile
                val dir = file.parentFile ?: return false
                if (!dir.isDirectory && !dir.mkdirs()) return false
                val tmp = File(dir, file.name + TMP_SUFFIX)
                val content = listOf(
                    MAGIC,
                    key.storageKey,
                    draft.updatedAtMs.toString(),
                    encodeField(draft.title),
                    encodeField(draft.bodyText),
                ).joinToString(separator = "\n", postfix = "\n")
                tmp.writeText(content, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    val _ = file.delete()
                    if (!tmp.renameTo(file)) {
                        val _ = tmp.delete()
                        return false
                    }
                }
                true
            }.getOrDefault(false)
            if (saved) {
                val legacy = target.legacyFile
                if (legacy != null && legacy.exists()) {
                    val _ = runCatching { legacy.delete() }
                    pruneEmptyParents(legacy.parentFile)
                }
            }
            saved
        }
    }

    /** Delete any persisted draft for ([accountKey], [key]); missing succeeds. */
    fun clear(
        accountKey: String,
        key: NotecardDraftKey,
    ): Boolean {
        val target = resolveFiles(accountKey, key) ?: return false
        return synchronized(lock) {
            val primaryOk = runCatching { !target.primaryFile.exists() || target.primaryFile.delete() }.getOrDefault(false)
            if (primaryOk) {
                pruneEmptyParents(target.primaryFile.parentFile)
            }
            val legacy = target.legacyFile
            val legacyOk = if (legacy != null) {
                val deleted = runCatching { !legacy.exists() || legacy.delete() }.getOrDefault(false)
                if (deleted) {
                    pruneEmptyParents(legacy.parentFile)
                }
                deleted
            } else {
                true
            }
            primaryOk && legacyOk
        }
    }

    /** Delete all canonical and legacy draft directories for [accountKey] and prune empty parent dirs. */
    fun clearAccount(accountKey: String) {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return
        synchronized(lock) {
            val canonical = ChatLogStore.parseCanonicalAccountScope(normalized)
            if (canonical != null) {
                val canonicalDir = File(File(rootDir, canonical.first), canonical.second)
                if (canonicalDir.exists()) {
                    val _ = canonicalDir.deleteRecursively()
                    pruneEmptyParents(canonicalDir.parentFile)
                }
            }
            val legacyDir = File(rootDir, accountDirName(normalized))
            if (legacyDir.exists()) {
                val _ = legacyDir.deleteRecursively()
            }
        }
    }

    /**
     * Delete all drafts stored under `<rootDir>/<safeGrid>/`.
     * Rejects blank grid keys so [GridCacheKey.DEFAULT] is never accidentally purged.
     */
    fun clearGrid(gridCacheKey: String) {
        if (gridCacheKey.isBlank()) return
        val safeGrid = GridCacheKey.sanitize(gridCacheKey)
        synchronized(lock) {
            val gridDir = File(rootDir, safeGrid)
            if (gridDir.exists()) {
                val _ = gridDir.deleteRecursively()
            }
        }
    }

    /** Delete all persisted drafts across every grid and legacy directory. */
    fun clearAll() {
        synchronized(lock) {
            if (!rootDir.isDirectory) return
            val children = rootDir.listFiles() ?: return
            for (child in children) {
                val _ = child.deleteRecursively()
            }
        }
    }

    /** Per-grid draft bytes across canonical `<rootDir>/<gridCacheKey>/<accountHash>/` dirs. */
    fun perGridBytesOnDisk(): Map<String, Long> = synchronized(lock) {
        if (!rootDir.isDirectory) return emptyMap()
        val children = rootDir.listFiles() ?: return emptyMap()
        val byGrid = LinkedHashMap<String, Long>()
        for (child in children) {
            if (!child.isDirectory) continue
            val grandChildren = child.listFiles() ?: continue
            val gridKey = GridCacheKey.sanitize(child.name)
            var gridBytes = 0L
            for (grandChild in grandChildren) {
                if (!grandChild.isDirectory) continue
                gridBytes += draftFiles(grandChild).sumOf { it.length().coerceAtLeast(0L) }
            }
            if (gridBytes > 0L) {
                byGrid[gridKey] = (byGrid[gridKey] ?: 0L) + gridBytes
            }
        }
        byGrid
    }

    /**
     * Total bytes stored under unmigrated flat `<rootDir>/<accountDirName>/` directories
     * that cannot be attributed to a canonical `<gridCacheKey>` parent directory.
     */
    fun sharedLegacyBytesOnDisk(): Long = synchronized(lock) {
        if (!rootDir.isDirectory) return 0L
        val children = rootDir.listFiles() ?: return 0L
        var total = 0L
        for (child in children) {
            if (!child.isDirectory) continue
            total += draftFiles(child).sumOf { it.length().coerceAtLeast(0L) }
        }
        total
    }

    internal fun dirForAccount(accountKey: String): File? {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return null
        val canonical = ChatLogStore.parseCanonicalAccountScope(normalized)
        return if (canonical != null) {
            File(File(rootDir, canonical.first), canonical.second)
        } else {
            File(rootDir, accountDirName(normalized))
        }
    }

    private data class ResolvedDraftFiles(
        val primaryFile: File,
        val legacyFile: File?,
    )

    private fun resolveFiles(
        accountKey: String,
        key: NotecardDraftKey,
    ): ResolvedDraftFiles? {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return null
        val fileName = key.storageKey + FILE_SUFFIX
        val canonical = ChatLogStore.parseCanonicalAccountScope(normalized)
        return if (canonical != null) {
            val primaryDir = File(File(rootDir, canonical.first), canonical.second)
            val legacyDir = File(rootDir, accountDirName(normalized))
            ResolvedDraftFiles(
                primaryFile = File(primaryDir, fileName),
                legacyFile = File(legacyDir, fileName),
            )
        } else {
            val flatDir = File(rootDir, accountDirName(normalized))
            ResolvedDraftFiles(
                primaryFile = File(flatDir, fileName),
                legacyFile = null,
            )
        }
    }

    private fun migrateLegacyFileLocked(
        legacyFile: File,
        canonicalFile: File,
    ) {
        val canonicalDir = canonicalFile.parentFile ?: return
        if (!canonicalDir.isDirectory && !canonicalDir.mkdirs()) return
        var moved = runCatching { legacyFile.renameTo(canonicalFile) }.getOrDefault(false)
        if (!moved) {
            val tmp = File(canonicalDir, canonicalFile.name + TMP_SUFFIX)
            moved = runCatching {
                val _ = legacyFile.copyTo(tmp, overwrite = true)
                if (tmp.renameTo(canonicalFile)) {
                    val _ = legacyFile.delete()
                    true
                } else {
                    val _ = tmp.delete()
                    false
                }
            }.getOrElse {
                val _ = tmp.delete()
                false
            }
        }
        if (moved) {
            pruneEmptyParents(legacyFile.parentFile)
        }
    }

    private fun draftFiles(dir: File): List<File> {
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()?.filter { it.isFile && it.name.endsWith(FILE_SUFFIX) }.orEmpty()
    }

    private fun pruneEmptyParents(dir: File?) {
        var current = dir
        while (current != null && current != rootDir) {
            val children = current.listFiles()
            if (children == null || children.isNotEmpty()) break
            if (!current.delete()) break
            current = current.parentFile
        }
    }

    private fun encodeField(value: String): String = Base64.Default.encode(value.toByteArray(Charsets.UTF_8))

    private fun decodeField(value: String): String? = runCatching {
        String(Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(value), Charsets.UTF_8)
    }.getOrNull()

    companion object {
        const val FILE_SUFFIX: String = ".draft"

        /** Matches the editor's saveable-text cap; longer bodies are rejected, never truncated. */
        const val MAX_BODY_CHARS: Int = 131_072

        private const val MAGIC: String = "linkpoint-notecard-draft-v1"
        private const val FIELD_COUNT: Int = 5
        private const val TMP_SUFFIX: String = ".tmp"

        /** Truncated SHA-256 hex of the account key; no account name reaches disk. */
        internal fun accountDirName(accountKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(accountKey.toByteArray(Charsets.UTF_8))
            return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }.take(32)
        }
    }
}
