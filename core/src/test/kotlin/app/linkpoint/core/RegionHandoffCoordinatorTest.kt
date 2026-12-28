package app.linkpoint.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RegionHandoffCoordinatorTest {
    private val targetA = RegionHandoffTarget("127.0.0.1", 9000, "http://caps.test/a/seed")
    private val targetB = RegionHandoffTarget("127.0.0.1", 9001, "http://caps.test/b/seed")
    private val targetC = RegionHandoffTarget("127.0.0.1", 9002, "http://caps.test/c/seed")

    @Test
    fun duplicateInFlightAndActiveTargetsAreSuppressed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = RegionHandoffCoordinator()
            coordinator.recordActiveDestination(targetA)

            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val runs = AtomicInteger(0)
            val acceptedCount = AtomicInteger(0)

            val first = coordinator.submit(
                scope = scope,
                target = targetB,
                onAccepted = { acceptedCount.incrementAndGet() },
            ) {
                runs.incrementAndGet()
                started.complete(Unit)
                release.await()
                true
            }
            assertTrue(first is RegionHandoffDecision.Started)
            withTimeout(3_000) { started.await() }
            assertEquals(targetB, coordinator.inFlightDestination())
            assertEquals(targetA, coordinator.activeDestination())

            // Duplicate while in-flight is suppressed without invoking onAccepted or block.
            val dupInFlight = coordinator.submit(
                scope = scope,
                target = targetB,
                onAccepted = { acceptedCount.incrementAndGet() },
            ) {
                runs.incrementAndGet()
                true
            }
            assertEquals(
                RegionHandoffDecision.Suppressed(RegionHandoffSuppressionReason.IN_FLIGHT),
                dupInFlight,
            )

            // Crossing back to the recorded active origin while the handoff away from it is
            // still in flight is a genuine cross-back, not a duplicate: the active record is
            // stale until the in-flight handoff completes. It must start (cancelling the
            // superseded in-flight handoff), or the session is stranded in targetB because
            // the reliable CrossedRegion packet is acked/deduped and never redelivered.
            val crossBack = coordinator.submit(
                scope = scope,
                target = targetA,
                onAccepted = { acceptedCount.incrementAndGet() },
            ) {
                runs.incrementAndGet()
                true
            }
            assertTrue(crossBack is RegionHandoffDecision.Started)
            assertEquals(
                targetB,
                (crossBack as RegionHandoffDecision.Started).cancelledPriorTarget,
            )

            crossBack.job.join()
            (first as RegionHandoffDecision.Started).job.join()
            assertTrue(first.job.isCancelled)
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetA, coordinator.activeDestination())

            // Late duplicate after completion is suppressed as ALREADY_ACTIVE.
            val dupAfterComplete = coordinator.submit(
                scope = scope,
                target = targetA,
                onAccepted = { acceptedCount.incrementAndGet() },
            ) {
                runs.incrementAndGet()
                true
            }
            assertEquals(
                RegionHandoffDecision.Suppressed(RegionHandoffSuppressionReason.ALREADY_ACTIVE),
                dupAfterComplete,
            )

            assertEquals(2, runs.get())
            assertEquals(2, acceptedCount.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun differentDestinationCancelsPriorInFlightJobWithoutClearingNewInFlightState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = RegionHandoffCoordinator()
            val firstStarted = CompletableDeferred<Unit>()
            val firstCancelled = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val releaseSecond = CompletableDeferred<Unit>()

            val first = coordinator.submit(scope = scope, target = targetB) {
                firstStarted.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                    true
                } catch (ce: CancellationException) {
                    firstCancelled.complete(Unit)
                    throw ce
                }
            } as RegionHandoffDecision.Started

            withTimeout(3_000) { firstStarted.await() }

            val second = coordinator.submit(scope = scope, target = targetC) {
                secondStarted.complete(Unit)
                releaseSecond.await()
                true
            } as RegionHandoffDecision.Started

            assertEquals(targetB, second.cancelledPriorTarget)
            withTimeout(3_000) { firstCancelled.await() }
            first.job.join()
            withTimeout(3_000) { secondStarted.await() }

            // Prior job's finally must NOT have cleared targetC's in-flight slot.
            assertEquals(targetC, coordinator.inFlightDestination())
            assertEquals(
                RegionHandoffDecision.Suppressed(RegionHandoffSuppressionReason.IN_FLIGHT),
                coordinator.submit(scope = scope, target = targetC) { true },
            )

            releaseSecond.complete(Unit)
            second.job.join()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetC, coordinator.activeDestination())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun failureAndCancellationClearInFlightStateSoRetryProceeds() = runBlocking {
        val uncaught = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            synchronized(uncaught) {
                val _ = uncaught.add(throwable)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
        try {
            val coordinator = RegionHandoffCoordinator()
            coordinator.recordActiveDestination(targetA)

            // 1. Returning false clears in-flight state and leaves active destination at targetA.
            val failedAttempt = coordinator.submit(scope = scope, target = targetB) { handoff ->
                handoff.clearInFlight()
                assertNull(coordinator.inFlightDestination())
                false
            } as RegionHandoffDecision.Started
            failedAttempt.job.join()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetA, coordinator.activeDestination())

            // 2. Throwing an exception clears in-flight state.
            val throwingAttempt = coordinator.submit(scope = scope, target = targetB) {
                throw IllegalStateException("simulated handshake failure")
            } as RegionHandoffDecision.Started
            throwingAttempt.job.join()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetA, coordinator.activeDestination())
            synchronized(uncaught) {
                assertEquals(1, uncaught.size)
                assertTrue(uncaught.single() is IllegalStateException)
                assertEquals("simulated handshake failure", uncaught.single().message)
            }

            // 3. Explicit cancellation clears in-flight state.
            val started = CompletableDeferred<Unit>()
            val _ = coordinator.submit(scope = scope, target = targetB) {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
                true
            }
            withTimeout(3_000) { started.await() }
            coordinator.cancelInFlightAndJoin()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetA, coordinator.activeDestination())

            // 4. Subsequent retry to targetB executes and succeeds.
            val retryAttempt = coordinator.submit(scope = scope, target = targetB) { true } as RegionHandoffDecision.Started
            retryAttempt.job.join()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetB, coordinator.activeDestination())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resetClearsActiveAndInFlightStateAndCancelsRunningJob() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = RegionHandoffCoordinator()
            coordinator.recordActiveDestination(targetA)

            val started = CompletableDeferred<Unit>()
            val _ = coordinator.submit(scope = scope, target = targetB) {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
                true
            }
            withTimeout(3_000) { started.await() }

            val cancelledJob = coordinator.reset()
            assertNotNull(cancelledJob)
            cancelledJob!!.join()
            assertNull(coordinator.activeDestination())
            assertNull(coordinator.inFlightDestination())

            // After reset, submitting targetA again is accepted.
            val afterReset = coordinator.submit(scope = scope, target = targetA) { true } as RegionHandoffDecision.Started
            afterReset.job.join()
            assertEquals(targetA, coordinator.activeDestination())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun supersededHandoffReturningTrueAfterNewerCompletesDoesNotOverwriteActiveTarget() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releaseFirst = CountDownLatch(1)
        try {
            val coordinator = RegionHandoffCoordinator()
            coordinator.recordActiveDestination(targetA)

            val firstEntered = CompletableDeferred<Unit>()
            val first = coordinator.submit(scope = scope, target = targetB) {
                firstEntered.complete(Unit)
                assertTrue(releaseFirst.await(3, TimeUnit.SECONDS))
                true
            } as RegionHandoffDecision.Started

            withTimeout(3_000) { firstEntered.await() }

            // Supersede targetB with targetC and let targetC complete before targetB exits block.
            val second = coordinator.submit(scope = scope, target = targetC) { true } as RegionHandoffDecision.Started
            assertEquals(targetB, second.cancelledPriorTarget)
            second.job.join()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetC, coordinator.activeDestination())

            // Release the superseded targetB coroutine so it returns true and enters finally.
            releaseFirst.countDown()
            first.job.join()

            assertNull(coordinator.inFlightDestination())
            assertEquals(targetC, coordinator.activeDestination())

            // A subsequent handoff to targetB must be accepted rather than suppressed as ALREADY_ACTIVE.
            val retryB = coordinator.submit(scope = scope, target = targetB) { true }
            assertTrue(retryB is RegionHandoffDecision.Started)
            (retryB as RegionHandoffDecision.Started).job.join()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetB, coordinator.activeDestination())
        } finally {
            releaseFirst.countDown()
            scope.cancel()
        }
    }

    @Test
    fun supersededHandoffReturningTrueWhileNewerInFlightPreservesInFlightAndActiveTarget() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releaseFirst = CountDownLatch(1)
        try {
            val coordinator = RegionHandoffCoordinator()
            coordinator.recordActiveDestination(targetA)

            val firstEntered = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val releaseSecond = CompletableDeferred<Unit>()

            val first = coordinator.submit(scope = scope, target = targetB) {
                firstEntered.complete(Unit)
                assertTrue(releaseFirst.await(3, TimeUnit.SECONDS))
                true
            } as RegionHandoffDecision.Started

            withTimeout(3_000) { firstEntered.await() }

            val second = coordinator.submit(scope = scope, target = targetC) {
                secondStarted.complete(Unit)
                releaseSecond.await()
                true
            } as RegionHandoffDecision.Started
            assertEquals(targetB, second.cancelledPriorTarget)
            withTimeout(3_000) { secondStarted.await() }

            // Release the superseded targetB coroutine while targetC is still in flight.
            releaseFirst.countDown()
            first.job.join()

            assertEquals(targetC, coordinator.inFlightDestination())
            assertEquals(targetA, coordinator.activeDestination())

            releaseSecond.complete(Unit)
            second.job.join()
            assertNull(coordinator.inFlightDestination())
            assertEquals(targetC, coordinator.activeDestination())
        } finally {
            releaseFirst.countDown()
            scope.cancel()
        }
    }
}
