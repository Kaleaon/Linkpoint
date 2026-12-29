package app.linkpoint.viewer.world

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behavioral unit tests for [FilamentBatchScope] and [EntityBatchBuffer]:
 * - Re-entrant local transform transaction depth tracking (only outermost opens/commits).
 * - Exception cleanup in `finally` blocks so `TransformManager` is never left open.
 * - `EntityBatchBuffer` capacity growth, zero-entity filtering, exact-length flush sizing,
 *   buffer reuse across frames, and `removeIfPresent`.
 * - Remove-before-destroy ordering in `flushRemoveAndDestroy`.
 */
class FilamentBatchScopeTest {

    @Test
    fun `outermost local transform transaction opens and commits once and returns value`() {
        val events = mutableListOf<String>()
        val scope = FilamentBatchScope(
            openTransaction = { events += "open" },
            commitTransaction = { events += "commit" },
        )

        assertFalse(scope.isInLocalTransformTransaction)
        val result = scope.withLocalTransformTransaction {
            assertTrue(scope.isInLocalTransformTransaction)
            events += "body"
            42
        }

        assertEquals(42, result)
        assertFalse(scope.isInLocalTransformTransaction)
        assertEquals(listOf("open", "body", "commit"), events)
    }

    @Test
    fun `re-entrant nested transactions only open and commit on outermost scope`() {
        val events = mutableListOf<String>()
        val scope = FilamentBatchScope(
            openTransaction = { events += "open" },
            commitTransaction = { events += "commit" },
        )

        scope.withLocalTransformTransaction {
            events += "outer-start"
            assertTrue(scope.isInLocalTransformTransaction)
            scope.withLocalTransformTransaction {
                events += "mid-start"
                assertTrue(scope.isInLocalTransformTransaction)
                scope.withLocalTransformTransaction {
                    events += "inner"
                    assertTrue(scope.isInLocalTransformTransaction)
                }
                assertTrue(scope.isInLocalTransformTransaction)
                events += "mid-end"
            }
            assertTrue(scope.isInLocalTransformTransaction)
            events += "outer-end"
        }

        assertFalse(scope.isInLocalTransformTransaction)
        assertEquals(
            listOf("open", "outer-start", "mid-start", "inner", "mid-end", "outer-end", "commit"),
            events,
        )
    }

    @Test
    fun `exception inside nested transaction still commits outermost and resets depth`() {
        val events = mutableListOf<String>()
        val scope = FilamentBatchScope(
            openTransaction = { events += "open" },
            commitTransaction = { events += "commit" },
        )

        val caught = assertThrows(IllegalStateException::class.java) {
            scope.withLocalTransformTransaction {
                events += "outer"
                scope.withLocalTransformTransaction {
                    events += "inner"
                    throw IllegalStateException("boom")
                }
            }
        }

        assertEquals("boom", caught.message)
        assertFalse(scope.isInLocalTransformTransaction)
        assertEquals(listOf("open", "outer", "inner", "commit"), events)

        // Subsequent transaction works cleanly after recovery.
        scope.withLocalTransformTransaction {
            events += "recovered"
        }
        assertFalse(scope.isInLocalTransformTransaction)
        assertEquals(listOf("open", "outer", "inner", "commit", "open", "recovered", "commit"), events)
    }

    @Test
    fun `exception in openTransaction does not leave depth incremented or invoke commit`() {
        var commitCount = 0
        val scope = FilamentBatchScope(
            openTransaction = { throw IllegalStateException("open-failed") },
            commitTransaction = { commitCount++ },
        )

        val caught = assertThrows(IllegalStateException::class.java) {
            scope.withLocalTransformTransaction {
                // Should not execute.
            }
        }

        assertEquals("open-failed", caught.message)
        assertFalse(scope.isInLocalTransformTransaction)
        assertEquals(0, commitCount)
    }

    @Test
    fun `entity batch buffer skips zero entities, grows capacity, and flushes exact-length arrays`() {
        val batch = EntityBatchBuffer(initialCapacity = 2)
        assertTrue(batch.isEmpty())
        assertEquals(2, batch.capacity)

        batch.add(0)
        assertTrue(batch.isEmpty())

        batch.add(10)
        batch.add(20)
        batch.add(30) // triggers growth from 2 -> 4
        assertEquals(3, batch.size)
        assertEquals(4, batch.capacity)
        assertTrue(batch.isNotEmpty())

        val flushed = mutableListOf<IntArray>()
        batch.flush { entities -> flushed += entities.copyOf() }

        assertTrue(batch.isEmpty())
        assertEquals(1, flushed.size)
        assertArrayEquals(intArrayOf(10, 20, 30), flushed[0])

        // Flushing an empty buffer is a no-op.
        batch.flush { entities -> flushed += entities.copyOf() }
        assertEquals(1, flushed.size)
    }

    @Test
    fun `entity batch buffer reuses backing array without growth on steady-state full flushes`() {
        val batch = EntityBatchBuffer(initialCapacity = 4)
        var firstArray: IntArray? = null
        var secondArray: IntArray? = null

        for (id in 1..4) batch.add(id)
        batch.flush { entities -> firstArray = entities }

        for (id in 5..8) batch.add(id)
        batch.flush { entities -> secondArray = entities }

        assertTrue("Full-capacity flush should reuse backing IntArray", firstArray === secondArray)
        assertArrayEquals(intArrayOf(5, 6, 7, 8), secondArray)
    }

    @Test
    fun `entity batch buffer removeIfPresent drops queued entities while preserving order`() {
        val batch = EntityBatchBuffer(initialCapacity = 4)
        batch.add(101)
        batch.add(102)
        batch.add(103)
        batch.add(102)
        batch.removeIfPresent(102)
        batch.removeIfPresent(999) // no-op

        var flushed: IntArray? = null
        batch.flush { entities -> flushed = entities }

        assertArrayEquals(intArrayOf(101, 103), flushed)
        assertTrue(batch.isEmpty())
    }

    @Test
    fun `entity batch buffer resets size even when flush consumer throws`() {
        val batch = EntityBatchBuffer(initialCapacity = 4)
        batch.add(7)
        batch.add(8)

        val caught = assertThrows(RuntimeException::class.java) {
            batch.flush { throw RuntimeException("scene-failed") }
        }

        assertEquals("scene-failed", caught.message)
        assertTrue(batch.isEmpty())
    }

    @Test
    fun `flushRemoveAndDestroy removes entire batch from scene before destroying any entity`() {
        val events = mutableListOf<String>()
        val batch = EntityBatchBuffer(initialCapacity = 4)
        batch.add(11)
        batch.add(12)
        batch.add(0)
        batch.add(13)

        batch.flushRemoveAndDestroy(
            removeBatch = { entities ->
                events += "removeBatch:${entities.joinToString(",")}"
            },
            destroyEntity = { ent ->
                events += "destroy:$ent"
            },
        )

        assertTrue(batch.isEmpty())
        assertEquals(
            listOf(
                "removeBatch:11,12,13",
                "destroy:11",
                "destroy:12",
                "destroy:13",
            ),
            events,
        )
    }

    @Test
    fun `flushRemoveAndDestroy is a no-op when batch is empty`() {
        val events = mutableListOf<String>()
        val batch = EntityBatchBuffer(initialCapacity = 4)

        batch.flushRemoveAndDestroy(
            removeBatch = { events += "removeBatch" },
            destroyEntity = { events += "destroy:$it" },
        )

        assertTrue(events.isEmpty())
    }
}
