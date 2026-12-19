package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class AssetCacheManagerErrorReportingTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-cache-errors-test").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun clearBucketThrowsIoExceptionWhenDiskFileDeletionFails() {
        val manager = AssetCacheManager(initialRootDir = tempRoot, initialGridKey = "agni")
        manager.sounds.put("sound-key", ByteArray(64) { 1 })
        manager.sounds.deleteFileAction = { false }

        try {
            manager.clearBucket(CacheBucket.SOUNDS)
            fail("Expected IOException when bucket file deletion fails")
        } catch (e: IOException) {
            assertTrue(
                "Expected failure message to mention deletion failure, got: ${e.message}",
                e.message.orEmpty().contains("Failed to delete"),
            )
        }
    }

    @Test
    fun clearBucketThrowsIoExceptionWhenExternalClearerThrows() {
        val manager = AssetCacheManager(
            initialRootDir = tempRoot,
            initialGridKey = "agni",
            externalClearer = { bucket ->
                if (bucket == CacheBucket.STREAMING) {
                    throw IOException("Streaming cache locked")
                }
            },
        )

        try {
            manager.clearBucket(CacheBucket.STREAMING)
            fail("Expected IOException when externalClearer fails")
        } catch (e: IOException) {
            assertEquals("Streaming cache locked", e.message)
        }
    }

    @Test
    fun clearAllStillClearsOtherBucketsBeforeThrowingIoException() {
        val manager = AssetCacheManager(initialRootDir = tempRoot, initialGridKey = "agni")
        manager.sounds.put("s1", ByteArray(32) { 2 })
        manager.textures.put("t1", ByteArray(48) { 3 })
        manager.sounds.deleteFileAction = { false }

        try {
            manager.clearAll()
            fail("Expected IOException when one bucket fails to clear")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("Failed to clear"))
        }

        assertEquals("Unaffected bucket should still be cleared", 0L, manager.textures.bytesUsed())
        assertTrue(
            "Unaffected bucket directory should have no .dat files remaining",
            manager.textures.directory().listFiles().orEmpty().none { it.name.endsWith(".dat") },
        )
    }

    @Test
    fun clearGridThrowsIoExceptionWhenInactiveGridDirectoryDeletionFails() {
        val manager = AssetCacheManager(initialRootDir = tempRoot, initialGridKey = "agni")
        val inactiveDir = manager.gridDirectory("osgrid").apply { mkdirs() }
        File(inactiveDir, "sample.dat").writeBytes(ByteArray(32) { 4 })
        manager.deleteTreeAction = { false }

        try {
            manager.clearGrid("osgrid")
            fail("Expected IOException when inactive grid deletion fails")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("osgrid"))
        }
        assertTrue("Directory should remain when deleteTreeAction returns false", inactiveDir.exists())
    }

    @Test
    fun clearAllGridsThrowsIoExceptionWhenInactiveOrLegacyDeletionFails() {
        val manager = AssetCacheManager(initialRootDir = tempRoot, initialGridKey = "agni")
        val inactiveDir = manager.gridDirectory("kitely").apply { mkdirs() }
        File(inactiveDir, "mesh.dat").writeBytes(ByteArray(32) { 5 })
        manager.deleteTreeAction = { false }

        try {
            manager.clearAllGrids()
            fail("Expected IOException when inactive grid deletion fails during clearAllGrids")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("kitely"))
        }
    }

    @Test
    fun configureLocationCompletesCutoverAndReportsCleanupWarningWhenOldRootDeletionFails() {
        val oldRoot = File(tempRoot, "internal").apply { mkdirs() }
        val newRoot = File(tempRoot, "external")
        val manager = AssetCacheManager(initialRootDir = oldRoot, initialGridKey = "agni")
        manager.sounds.put("s1", ByteArray(32) { 6 })
        manager.textures.put("t1", ByteArray(32) { 7 })
        manager.deleteTreeAction = { false }

        val result = manager.configureLocation(newRoot, isExternal = true, clearOldLocation = true)

        assertTrue(result.changed)
        assertEquals(1, result.cleanupWarnings.size)
        assertTrue(
            "Expected cleanup warning to mention old root directory, got: ${result.cleanupWarnings}",
            result.cleanupWarnings.single().contains("Failed to remove previous cache directory"),
        )
        assertEquals(newRoot.absolutePath, manager.baseRootDirectory().absolutePath)
        val expectedGridRoot = File(File(newRoot, AssetCacheManager.GRIDS_DIR_NAME), "agni")
        assertEquals(expectedGridRoot.absolutePath, manager.rootDirectory().absolutePath)
        assertTrue(manager.overview().externalLocation)
        for ((bucket, cache) in manager.allDiskCaches()) {
            assertEquals(
                "Bucket ${bucket.dirName} must point to the new root",
                File(expectedGridRoot, bucket.dirName).absolutePath,
                cache.directory().absolutePath,
            )
        }
        assertFalse(manager.overview().totalBytesUsed < 0L)
    }

    @Test
    fun initialExternalLocationTrueReportsExternalLocationOnStartup() {
        val externalRoot = File(tempRoot, "external-startup").apply { mkdirs() }
        val manager = AssetCacheManager(
            initialRootDir = externalRoot,
            initialGridKey = "agni",
            initialExternalLocation = true,
        )

        assertTrue(manager.initialOverview().externalLocation)
        assertTrue(manager.overview().externalLocation)
    }

    @Test
    fun configureLocationThrowsIoExceptionWithoutMutatingStateWhenTargetCreationFails() {
        val oldRoot = File(tempRoot, "internal-keep").apply { mkdirs() }
        val blockedTarget = File(tempRoot, "blocked-external").apply { writeText("not-a-directory") }
        val manager = AssetCacheManager(
            initialRootDir = oldRoot,
            initialGridKey = "agni",
            initialExternalLocation = false,
        )
        val originalGridRoot = manager.rootDirectory().absolutePath
        var targetPreparedCalled = false

        try {
            val _ = manager.configureLocation(
                newRootDir = blockedTarget,
                isExternal = true,
                clearOldLocation = true,
                onTargetPrepared = { targetPreparedCalled = true },
            )
            fail("Expected IOException when target root cannot be created as a directory")
        } catch (e: IOException) {
            assertTrue(
                "Expected error message to mention directory creation failure, got: ${e.message}",
                e.message.orEmpty().contains("Could not create"),
            )
        }

        assertFalse("onTargetPrepared must not run when target preparation fails", targetPreparedCalled)
        assertEquals(oldRoot.absolutePath, manager.baseRootDirectory().absolutePath)
        assertEquals(originalGridRoot, manager.rootDirectory().absolutePath)
        assertFalse(manager.overview().externalLocation)
        for ((bucket, cache) in manager.allDiskCaches()) {
            assertEquals(
                "Bucket ${bucket.dirName} must remain on original root",
                File(originalGridRoot, bucket.dirName).absolutePath,
                cache.directory().absolutePath,
            )
        }
    }

    @Test
    fun configureLocationSamePathSyncsExternalFlagWithoutRunningPreparationHook() {
        val root = File(tempRoot, "same-root").apply { mkdirs() }
        val manager = AssetCacheManager(
            initialRootDir = root,
            initialGridKey = "agni",
            initialExternalLocation = false,
        )
        var targetPreparedCalled = false

        val result = manager.configureLocation(
            newRootDir = root,
            isExternal = true,
            clearOldLocation = true,
            onTargetPrepared = { targetPreparedCalled = true },
        )

        assertFalse(result.changed)
        assertTrue(result.cleanupWarnings.isEmpty())
        assertFalse(targetPreparedCalled)
        assertTrue(manager.overview().externalLocation)
    }
}
