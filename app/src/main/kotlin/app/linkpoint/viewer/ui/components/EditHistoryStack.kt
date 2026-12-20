package app.linkpoint.viewer.ui.components

/**
 * Pure-Kotlin bounded undo/redo history stack storing immutable state snapshots [T].
 *
 * Supports up to [maxCapacity] undoable edit transitions (storing up to `maxCapacity + 1`
 * snapshots including the initial baseline), evicts the oldest entries when capacity is exceeded,
 * truncates any redo branch whenever a new edit is pushed, and deduplicates consecutive identical
 * snapshots.
 */
class EditHistoryStack<T>(
    val maxCapacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(maxCapacity >= 1) { "maxCapacity must be >= 1, was $maxCapacity" }
    }

    private val entries = ArrayDeque<T>(maxCapacity + 1)
    private var cursor: Int = -1

    /** True when at least one prior snapshot can be restored via [undo]. */
    val canUndo: Boolean
        get() = cursor > 0

    /** True when at least one undone snapshot can be re-applied via [redo]. */
    val canRedo: Boolean
        get() = cursor in 0 until (entries.size - 1)

    /** Number of undo steps currently available. */
    val undoCount: Int
        get() = if (cursor > 0) cursor else 0

    /** Number of redo steps currently available. */
    val redoCount: Int
        get() = if (cursor >= 0) (entries.size - 1 - cursor).coerceAtLeast(0) else 0

    /** The snapshot at the current cursor, or `null` if the stack is empty. */
    val current: T?
        get() = if (cursor in entries.indices) entries[cursor] else null

    /** The next snapshot that would be re-applied by [redo], or `null` if [canRedo] is `false`. */
    val nextRedo: T?
        get() = if (canRedo) entries[cursor + 1] else null

    /** True when no snapshots are stored. */
    val isEmpty: Boolean
        get() = entries.isEmpty()

    /**
     * Appends [snapshot] at the current cursor, truncating any redo entries ahead of the cursor
     * and evicting the oldest entry if the undo step count would exceed [maxCapacity].
     *
     * Consecutive identical snapshots (`current == snapshot`) are ignored so repeated no-op calls
     * do not pollute history.
     */
    fun push(snapshot: T) {
        if (cursor in entries.indices && entries[cursor] == snapshot) {
            return
        }
        while (entries.size - 1 > cursor) {
            entries.removeLast()
        }
        entries.addLast(snapshot)
        cursor = entries.size - 1
        val maxStoredSnapshots = maxCapacity + 1
        while (entries.size > maxStoredSnapshots) {
            entries.removeFirst()
            cursor = (cursor - 1).coerceAtLeast(0)
        }
    }

    /**
     * Convenience helper for studio controllers: records an atomic transition from [before] to
     * [after]. Seeds [before] when the stack is empty (or diverges from [before]), then pushes
     * [after] if it differs from [before].
     */
    fun recordTransition(before: T, after: T) {
        if (before == after) return
        if (isEmpty || current != before) {
            push(before)
        }
        push(after)
    }

    /**
     * Moves the cursor back one step and returns the restored snapshot, or `null` if [canUndo] is
     * `false`.
     */
    fun undo(): T? {
        if (!canUndo) return null
        cursor -= 1
        return entries[cursor]
    }

    /**
     * Moves the cursor forward one step and returns the re-applied snapshot, or `null` if
     * [canRedo] is `false`.
     */
    fun redo(): T? {
        if (!canRedo) return null
        cursor += 1
        return entries[cursor]
    }

    /** Clears all stored snapshots and resets the cursor. */
    fun clear() {
        entries.clear()
        cursor = -1
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 50
    }
}
