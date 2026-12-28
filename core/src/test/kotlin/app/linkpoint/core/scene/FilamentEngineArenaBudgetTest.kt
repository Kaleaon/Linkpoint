package app.linkpoint.core.scene

import app.linkpoint.core.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilamentEngineArenaBudgetTest {
    private val gib: Long = 1024L * 1024L * 1024L
    private val mib: Long = 1024L * 1024L

    @Test
    fun `STANDARD and HIGH_END non-constrained profiles preserve Filament 1_81_1 default arenas`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (workload in FilamentEngineWorkload.entries) {
                val budget = FilamentEngineArenaBudget.resolve(
                    deviceTier = tier,
                    workload = workload,
                    isLowRamDevice = false,
                    totalDeviceRamBytes = 8L * gib,
                    maxHeapBytes = 512L * mib,
                )
                assertEquals(FilamentEngineArenaBudget.DEFAULT, budget)
                assertTrue(budget.useFilamentDefaults)
                assertEquals(64L, budget.resourceAllocatorCacheSizeMB)
                assertEquals(0L, budget.driverHandleArenaSizeMB)
                assertEquals(8L, budget.effectiveDriverHandleArenaSizeMB)
                assertEquals(3L, budget.commandBufferSizeMB)
                assertEquals(3L, budget.perRenderPassArenaSizeMB)
                assertEquals(2L, budget.perFrameCommandsSizeMB)
                assertEquals(80L, budget.estimatedTotalArenaMB)
            }
        }
    }

    @Test
    fun `CONSTRAINED tier reduces arena headroom by at least 50 percent for WORLD and 75 percent for PLANET`() {
        val defaultTotal = FilamentEngineArenaBudget.DEFAULT.estimatedTotalArenaMB

        val world = FilamentEngineArenaBudget.resolve(
            deviceTier = DeviceTier.CONSTRAINED,
            workload = FilamentEngineWorkload.WORLD,
        )
        assertFalse(world.useFilamentDefaults)
        assertTrue(
            "Constrained WORLD arena (${world.estimatedTotalArenaMB} MiB) must be <= 50% of default ($defaultTotal MiB)",
            world.estimatedTotalArenaMB * 2L <= defaultTotal,
        )
        assertTrue(world.resourceAllocatorCacheSizeMB < FilamentEngineArenaBudget.DEFAULT.resourceAllocatorCacheSizeMB)
        assertTrue(world.effectiveDriverHandleArenaSizeMB < FilamentEngineArenaBudget.DEFAULT.effectiveDriverHandleArenaSizeMB)
        assertTrue(world.commandBufferSizeMB < FilamentEngineArenaBudget.DEFAULT.commandBufferSizeMB)
        assertTrue(world.perRenderPassArenaSizeMB < FilamentEngineArenaBudget.DEFAULT.perRenderPassArenaSizeMB)
        assertTrue(world.perFrameCommandsSizeMB < FilamentEngineArenaBudget.DEFAULT.perFrameCommandsSizeMB)
        assertTrue(world.perRenderPassArenaSizeMB >= world.perFrameCommandsSizeMB)
        assertTrue(world.commandBufferSizeMB >= FilamentEngineArenaBudget.MIN_COMMAND_BUFFER_MB)
        assertTrue(world.perFrameCommandsSizeMB >= FilamentEngineArenaBudget.MIN_PER_FRAME_COMMANDS_MB)

        val planet = FilamentEngineArenaBudget.resolve(
            deviceTier = DeviceTier.CONSTRAINED,
            workload = FilamentEngineWorkload.PLANET,
        )
        assertFalse(planet.useFilamentDefaults)
        assertTrue(
            "Constrained PLANET arena (${planet.estimatedTotalArenaMB} MiB) must be <= 25% of default ($defaultTotal MiB)",
            planet.estimatedTotalArenaMB * 4L <= defaultTotal,
        )
        assertTrue(
            "Constrained PLANET arena (${planet.estimatedTotalArenaMB} MiB) must be strictly smaller than WORLD (${world.estimatedTotalArenaMB} MiB)",
            planet.estimatedTotalArenaMB < world.estimatedTotalArenaMB,
        )
        assertTrue(planet.perRenderPassArenaSizeMB >= planet.perFrameCommandsSizeMB)
        assertTrue(planet.commandBufferSizeMB >= FilamentEngineArenaBudget.MIN_COMMAND_BUFFER_MB)
        assertTrue(planet.perFrameCommandsSizeMB >= FilamentEngineArenaBudget.MIN_PER_FRAME_COMMANDS_MB)
        val dressingRoom = FilamentEngineArenaBudget.resolve(
            deviceTier = DeviceTier.CONSTRAINED,
            workload = FilamentEngineWorkload.DRESSING_ROOM,
        )
        assertFalse(dressingRoom.useFilamentDefaults)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_DRESSING_ROOM, dressingRoom)
        assertTrue(
            "Constrained DRESSING_ROOM arena (${dressingRoom.estimatedTotalArenaMB} MiB) must be <= 25% of default ($defaultTotal MiB)",
            dressingRoom.estimatedTotalArenaMB * 4L <= defaultTotal,
        )
        assertTrue(
            "Constrained DRESSING_ROOM arena (${dressingRoom.estimatedTotalArenaMB} MiB) must be strictly smaller than WORLD (${world.estimatedTotalArenaMB} MiB)",
            dressingRoom.estimatedTotalArenaMB < world.estimatedTotalArenaMB,
        )
        assertTrue(dressingRoom.perRenderPassArenaSizeMB >= dressingRoom.perFrameCommandsSizeMB)
        assertTrue(dressingRoom.commandBufferSizeMB >= FilamentEngineArenaBudget.MIN_COMMAND_BUFFER_MB)
        assertTrue(dressingRoom.perFrameCommandsSizeMB >= FilamentEngineArenaBudget.MIN_PER_FRAME_COMMANDS_MB)
    }

    @Test
    fun `low-RAM, 4 GiB or less RAM, and sub-512 MiB heap trigger constrained budgets even on STANDARD tier`() {
        val constrainedSignals = listOf(
            Triple(true, 6L * gib, 512L * mib),
            Triple(false, 4L * gib, 512L * mib),
            Triple(false, 2L * gib, 512L * mib),
            Triple(false, 6L * gib, 256L * mib),
        )
        for ((lowRam, totalRam, maxHeap) in constrainedSignals) {
            val world = FilamentEngineArenaBudget.resolve(
                deviceTier = DeviceTier.STANDARD,
                workload = FilamentEngineWorkload.WORLD,
                isLowRamDevice = lowRam,
                totalDeviceRamBytes = totalRam,
                maxHeapBytes = maxHeap,
            )
            assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD, world)
            assertTrue(world.estimatedTotalArenaMB < FilamentEngineArenaBudget.DEFAULT.estimatedTotalArenaMB)

            val planet = FilamentEngineArenaBudget.resolve(
                deviceTier = DeviceTier.STANDARD,
                workload = FilamentEngineWorkload.PLANET,
                isLowRamDevice = lowRam,
                totalDeviceRamBytes = totalRam,
                maxHeapBytes = maxHeap,
            )
            assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET, planet)
            assertTrue(planet.estimatedTotalArenaMB < world.estimatedTotalArenaMB)

            val dressingRoom = FilamentEngineArenaBudget.resolve(
                deviceTier = DeviceTier.STANDARD,
                workload = FilamentEngineWorkload.DRESSING_ROOM,
                isLowRamDevice = lowRam,
                totalDeviceRamBytes = totalRam,
                maxHeapBytes = maxHeap,
            )
            assertEquals(FilamentEngineArenaBudget.CONSTRAINED_DRESSING_ROOM, dressingRoom)
            assertTrue(dressingRoom.estimatedTotalArenaMB < world.estimatedTotalArenaMB)
        }
    }
}
