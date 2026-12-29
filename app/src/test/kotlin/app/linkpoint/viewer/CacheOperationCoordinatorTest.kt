package app.linkpoint.viewer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class CacheOperationCoordinatorTest {

    @Test
    fun overlappingOperationIsRejectedByMutexWithoutQueueingDuplicateWork() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = CacheOperationCoordinator(scope = scope, ioDispatcher = Dispatchers.Default)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val firstExecutions = AtomicInteger(0)
            val secondExecutions = AtomicInteger(0)

            val firstAccepted = coordinator.launchGuarded(
                runningLabel = "Clearing Second Life cache...",
                failureFallback = "Clear failed",
            ) {
                firstExecutions.incrementAndGet()
                started.complete(Unit)
                release.await()
                "Cleared Second Life cache."
            }
            assertTrue("First operation should acquire mutex", firstAccepted)
            assertEquals(
                CacheOperationState.Running("Clearing Second Life cache..."),
                coordinator.state.value,
            )

            withTimeout(2_000L) { started.await() }

            val secondAccepted = coordinator.launchGuarded(
                runningLabel = "Clearing all grid caches...",
                failureFallback = "Clear failed",
            ) {
                secondExecutions.incrementAndGet()
                "Cleared all grid caches."
            }
            assertFalse("Overlapping operation must be rejected immediately", secondAccepted)
            assertEquals(
                CacheOperationState.Running("Clearing Second Life cache..."),
                coordinator.state.value,
            )

            release.complete(Unit)
            withTimeout(2_000L) {
                while (coordinator.state.value is CacheOperationState.Running) {
                    kotlinx.coroutines.yield()
                }
            }

            assertEquals(
                CacheOperationState.Succeeded("Cleared Second Life cache."),
                coordinator.state.value,
            )
            assertEquals(1, firstExecutions.get())
            assertEquals(0, secondExecutions.get())

            // After completion, mutex is unlocked and a new operation can run.
            val thirdCompleted = CompletableDeferred<Unit>()
            val thirdAccepted = coordinator.launchGuarded(
                runningLabel = "Purging older cached assets...",
                failureFallback = "Purge failed",
            ) {
                thirdCompleted.complete(Unit)
                "Cache maintenance complete."
            }
            assertTrue("Subsequent operation after completion should be accepted", thirdAccepted)
            withTimeout(2_000L) { thirdCompleted.await() }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun failedOperationTransitionsToFailedStateAndUnlocksMutex() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = CacheOperationCoordinator(scope = scope, ioDispatcher = Dispatchers.Default)
            val accepted = coordinator.launchGuarded(
                runningLabel = "Clearing Local Sounds cache...",
                failureFallback = "Could not clear Local Sounds cache.",
            ) {
                throw IOException("Permission denied deleting cache file")
            }
            assertTrue(accepted)

            withTimeout(2_000L) {
                while (coordinator.state.value is CacheOperationState.Running) {
                    kotlinx.coroutines.yield()
                }
            }

            assertEquals(
                CacheOperationState.Failed("Permission denied deleting cache file"),
                coordinator.state.value,
            )

            // Blank exception message uses failureFallback.
            val fallbackAccepted = coordinator.launchGuarded(
                runningLabel = "Clearing all grid caches...",
                failureFallback = "Could not clear all grid caches.",
            ) {
                throw IOException("   ")
            }
            assertTrue("Mutex must be unlocked after failure", fallbackAccepted)

            withTimeout(2_000L) {
                while (coordinator.state.value is CacheOperationState.Running) {
                    kotlinx.coroutines.yield()
                }
            }

            assertEquals(
                CacheOperationState.Failed("Could not clear all grid caches."),
                coordinator.state.value,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationResetsStateToIdleAndUnlocksMutex() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = CacheOperationCoordinator(scope = scope, ioDispatcher = Dispatchers.Default)
            val accepted = coordinator.launchGuarded(
                runningLabel = "Moving cache...",
                failureFallback = "Move failed",
            ) {
                throw CancellationException("cancelled")
            }
            assertTrue(accepted)

            withTimeout(2_000L) {
                while (coordinator.state.value is CacheOperationState.Running) {
                    kotlinx.coroutines.yield()
                }
            }

            assertEquals(CacheOperationState.Idle, coordinator.state.value)

            val nextAccepted = coordinator.launchGuarded(
                runningLabel = "Purging...",
                failureFallback = "Purge failed",
            ) {
                "Done"
            }
            assertTrue("Mutex must be unlocked after CancellationException", nextAccepted)
        } finally {
            scope.cancel()
        }
    }
}
