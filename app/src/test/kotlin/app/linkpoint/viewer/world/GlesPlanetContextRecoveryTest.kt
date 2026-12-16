package app.linkpoint.viewer.world

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.worlds.LocalWorldSession
import app.linkpoint.core.worlds.MoveInput
import app.linkpoint.core.worlds.PlanetMesh
import app.linkpoint.core.worlds.PlanetParams
import app.linkpoint.viewer.world.gles.GlesEglStatus
import app.linkpoint.viewer.world.gles.GlesPlanetContext
import app.linkpoint.viewer.world.gles.GlesPlanetGlOps
import app.linkpoint.viewer.world.gles.GlesPlanetMeshBuffers
import app.linkpoint.viewer.world.gles.GlesPlanetRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Behavioral Robolectric unit tests verifying [GlesPlanetRenderer] EGL_CONTEXT_LOST recovery,
 * surface re-attachment, offscreen fallback initialization, mesh retention across context loss,
 * and teardown cleanup.
 */
@RunWith(RobolectricTestRunner::class)
class GlesPlanetContextRecoveryTest {

    private class FakeGlesPlanetContext : GlesPlanetContext {
        override var isInitialized: Boolean = false
        override var hasWindowSurface: Boolean = false
        override var lastError: String? = null

        var nextAttachStatus: GlesEglStatus = GlesEglStatus.OK
        var attachWindowSuccess: Boolean = true
        var initializeSuccess: Boolean = true
        var nextMakeCurrentStatus: GlesEglStatus = GlesEglStatus.OK
        var nextSwapStatus: GlesEglStatus = GlesEglStatus.OK

        var initializeCalls: Int = 0
        var attachStatusCalls: Int = 0
        var attachWindowCalls: Int = 0
        var detachCalls: Int = 0
        var makeCurrentStatusCalls: Int = 0
        var swapStatusCalls: Int = 0
        var destroyCalls: Int = 0
        var lastAttachedSurface: Surface? = null

        override fun initialize(): Boolean {
            initializeCalls++
            if (initializeSuccess) {
                isInitialized = true
                return true
            }
            lastError = "init failed"
            return false
        }

        override fun attachWindowSurfaceStatus(surface: Surface): GlesEglStatus {
            attachStatusCalls++
            val status = nextAttachStatus
            nextAttachStatus = GlesEglStatus.OK
            if (status == GlesEglStatus.OK) {
                isInitialized = true
                hasWindowSurface = true
                lastAttachedSurface = surface
            } else {
                lastError = "attach status $status"
            }
            return status
        }

        override fun attachWindowSurface(surface: Surface): Boolean {
            attachWindowCalls++
            if (attachWindowSuccess) {
                isInitialized = true
                hasWindowSurface = true
                lastAttachedSurface = surface
                return true
            }
            lastError = "attach failed"
            return false
        }

        override fun detachWindowSurface() {
            detachCalls++
            hasWindowSurface = false
        }

        override fun makeCurrentWindowStatus(): GlesEglStatus {
            makeCurrentStatusCalls++
            val status = nextMakeCurrentStatus
            nextMakeCurrentStatus = GlesEglStatus.OK
            if (status != GlesEglStatus.OK) {
                lastError = "makeCurrent $status"
            }
            return status
        }

        override fun makeCurrentWindow(): Boolean = makeCurrentWindowStatus() == GlesEglStatus.OK

        override fun makeCurrentOffscreenStatus(): GlesEglStatus = if (isInitialized) GlesEglStatus.OK else GlesEglStatus.NOT_READY

        override fun makeCurrentOffscreen(): Boolean = isInitialized

        override fun swapBuffersStatus(): GlesEglStatus {
            swapStatusCalls++
            val status = nextSwapStatus
            nextSwapStatus = GlesEglStatus.OK
            if (status != GlesEglStatus.OK) {
                lastError = "swap $status"
            }
            return status
        }

        override fun destroy() {
            destroyCalls++
            isInitialized = false
            hasWindowSurface = false
            lastAttachedSurface = null
        }
    }

    private class RecordingGlOps : GlesPlanetGlOps {
        private var nextProgramId = 1
        private var nextBufferId = 10

        var compileCalls: Int = 0
        val uploadedIndexCounts: MutableList<Int> = mutableListOf()
        val deletedBuffers: MutableList<GlesPlanetMeshBuffers> = mutableListOf()
        val deletedPrograms: MutableList<Int> = mutableListOf()

        override fun compileProgram(vsSrc: String, fsSrc: String): Int {
            compileCalls++
            return nextProgramId++
        }

        override fun uploadMesh(
            positions: FloatArray,
            normals: FloatArray,
            indices: IntArray,
        ): GlesPlanetMeshBuffers {
            uploadedIndexCounts += indices.size
            val vbo = nextBufferId++
            val ibo = nextBufferId++
            return GlesPlanetMeshBuffers(vboId = vbo, iboId = ibo, indexCount = indices.size)
        }

        override fun deleteMeshBuffers(buffers: GlesPlanetMeshBuffers) {
            deletedBuffers += buffers
        }

        override fun deleteProgram(program: Int) {
            deletedPrograms += program
        }
    }

    private class FakeSurfaceHolder(private val surf: Surface) : SurfaceHolder {
        var removeCallbackCalls: Int = 0

        override fun addCallback(callback: SurfaceHolder.Callback) = Unit

        override fun removeCallback(callback: SurfaceHolder.Callback) {
            removeCallbackCalls++
        }

        override fun isCreating(): Boolean = false

        @Deprecated("Deprecated in SurfaceHolder")
        override fun setType(type: Int) = Unit

        override fun setFixedSize(width: Int, height: Int) = Unit

        override fun setSizeFromLayout() = Unit

        override fun setFormat(format: Int) = Unit

        override fun setKeepScreenOn(screenOn: Boolean) = Unit

        override fun lockCanvas(): Canvas? = null

        override fun lockCanvas(dirty: Rect?): Canvas? = null

        override fun unlockCanvasAndPost(canvas: Canvas?) = Unit

        override fun getSurfaceFrame(): Rect = Rect(0, 0, 100, 100)

        override fun getSurface(): Surface = surf
    }

    private fun createMeshes(): GeneratedPlanetMeshes {
        val terrain = PlanetMesh(
            positions = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f),
            normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
            uvs = FloatArray(6),
            indices = intArrayOf(0, 1, 2, 2, 1, 0),
            vertexCount = 3,
        )
        val sea = PlanetMesh(
            positions = floatArrayOf(0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f),
            normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
            uvs = FloatArray(6),
            indices = intArrayOf(0, 1, 2),
            vertexCount = 3,
        )
        return GeneratedPlanetMeshes(terrain = terrain, sea = sea)
    }

    private fun createRenderer(
        glContext: FakeGlesPlanetContext,
        glOps: RecordingGlOps,
    ): GlesPlanetRenderer {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val session = LocalWorldSession(PlanetParams(seed = 42L), "Tester")
        return GlesPlanetRenderer(
            context = context,
            session = session,
            settings = PlanetRenderSettings.DEFAULT,
            input = { MoveInput.NONE },
            glContext = glContext,
            glOps = glOps,
            autoLoadMeshes = false,
        )
    }

    private fun createValidSurface(): Pair<SurfaceTexture, Surface> {
        val texture = SurfaceTexture(0)
        return texture to Surface(texture)
    }

    @Test
    fun `surfaceCreated recovers from CONTEXT_LOST destroys old context reattaches and reuploads retained meshes`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val meshes = createMeshes()

        try {
            renderer.onMeshesLoaded(meshes)
            glContext.nextAttachStatus = GlesEglStatus.CONTEXT_LOST

            renderer.surfaceCreated(holder)

            assertEquals("glContext.destroy() called once during recovery", 1, glContext.destroyCalls)
            assertEquals("glContext.attachWindowSurface() called with recovery surface", 1, glContext.attachWindowCalls)
            assertSame(surface, glContext.lastAttachedSurface)
            assertTrue("hasWindowSurface restored after recovery", glContext.hasWindowSurface)
            assertEquals("shader compiled on recovered context", 1, glOps.compileCalls)
            assertEquals(
                "avatar (24), terrain (6), and sea (3) uploaded after recovery",
                listOf(24, 6, 3),
                glOps.uploadedIndexCounts,
            )
            assertTrue("no glDeleteBuffers issued during context-loss recovery", glOps.deletedBuffers.isEmpty())
            assertTrue("no glDeleteProgram issued during context-loss recovery", glOps.deletedPrograms.isEmpty())
            assertSame("retainedMeshes kept after upload", meshes, renderer.retainedMeshes)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `doFrame recovers from CONTEXT_LOST on makeCurrentWindowStatus and swapBuffersStatus while retaining meshes`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val meshes = createMeshes()

        try {
            renderer.surfaceCreated(holder)
            renderer.onMeshesLoaded(meshes)
            assertEquals(1, glOps.compileCalls)
            assertEquals(listOf(24, 6, 3), glOps.uploadedIndexCounts)

            // 1. CONTEXT_LOST on makeCurrentWindowStatus() in doFrame().
            glContext.nextMakeCurrentStatus = GlesEglStatus.CONTEXT_LOST
            renderer.doFrame(100_000_000L)

            assertEquals(1, glContext.destroyCalls)
            assertEquals(1, glContext.attachWindowCalls)
            assertEquals(2, glOps.compileCalls)
            assertEquals(listOf(24, 6, 3, 24, 6, 3), glOps.uploadedIndexCounts)
            assertTrue("no glDeleteBuffers on context loss", glOps.deletedBuffers.isEmpty())
            assertTrue("no glDeleteProgram on context loss", glOps.deletedPrograms.isEmpty())
            assertTrue("vsyncDirty flagged after recovery", renderer.vsyncDirty)

            // 2. CONTEXT_LOST on swapBuffersStatus() in doFrame().
            glContext.nextSwapStatus = GlesEglStatus.CONTEXT_LOST
            renderer.doFrame(200_000_000L)

            assertEquals(2, glContext.destroyCalls)
            assertEquals(2, glContext.attachWindowCalls)
            assertEquals(3, glOps.compileCalls)
            assertEquals(listOf(24, 6, 3, 24, 6, 3, 24, 6, 3), glOps.uploadedIndexCounts)
            assertTrue("no glDeleteBuffers on swap context loss", glOps.deletedBuffers.isEmpty())
            assertTrue("no glDeleteProgram on swap context loss", glOps.deletedPrograms.isEmpty())
            assertSame(meshes, renderer.retainedMeshes)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `onMeshesLoaded recovers from CONTEXT_LOST and uploads newly arrived meshes`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val meshes = createMeshes()

        try {
            renderer.surfaceCreated(holder)
            assertEquals(listOf(24), glOps.uploadedIndexCounts)

            glContext.nextMakeCurrentStatus = GlesEglStatus.CONTEXT_LOST
            renderer.onMeshesLoaded(meshes)

            assertEquals(1, glContext.destroyCalls)
            assertEquals(1, glContext.attachWindowCalls)
            assertEquals(2, glOps.compileCalls)
            assertEquals(listOf(24, 24, 6, 3), glOps.uploadedIndexCounts)
            assertTrue("no glDelete* called on lost context", glOps.deletedBuffers.isEmpty())
            assertSame(meshes, renderer.retainedMeshes)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `context loss before mesh load finishes rebuilds context and avatar then uploads meshes when ready`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val meshes = createMeshes()

        try {
            renderer.surfaceCreated(holder)
            assertNull(renderer.retainedMeshes)

            glContext.nextMakeCurrentStatus = GlesEglStatus.CONTEXT_LOST
            renderer.doFrame(100_000_000L)

            assertEquals(1, glContext.destroyCalls)
            assertEquals(2, glOps.compileCalls)
            assertEquals("only avatar uploaded before planet meshes arrive", listOf(24, 24), glOps.uploadedIndexCounts)

            renderer.onMeshesLoaded(meshes)
            assertEquals(listOf(24, 24, 6, 3), glOps.uploadedIndexCounts)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `handleContextLost initializes offscreen context when no valid surface exists`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)

        try {
            renderer.surfaceCreated(holder)
            surface.release()
            assertFalse(surface.isValid)

            renderer.handleContextLost()

            assertEquals(1, glContext.destroyCalls)
            assertEquals("attachWindowSurface skipped when surface invalid", 0, glContext.attachWindowCalls)
            assertEquals("offscreen initialize() called for background recovery", 1, glContext.initializeCalls)
            assertTrue("offscreen context ready for next surfaceCreated()", glContext.isInitialized)
            assertFalse("no window surface attached while invalid", glContext.hasWindowSurface)
        } finally {
            renderer.destroy()
            tex.release()
        }
    }

    @Test
    fun `surfaceCreated skips posting frame callback when recovery attach fails`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)

        try {
            glContext.nextAttachStatus = GlesEglStatus.CONTEXT_LOST
            glContext.attachWindowSuccess = false

            renderer.surfaceCreated(holder)

            assertEquals(1, glContext.destroyCalls)
            assertEquals(1, glContext.attachWindowCalls)
            assertFalse(glContext.hasWindowSurface)
            assertEquals("shader not compiled when attach fails", 0, glOps.compileCalls)

            // Subsequent doFrame skips drawing safely while hasWindowSurface is false.
            renderer.doFrame(100_000_000L)
            assertEquals(0, glContext.makeCurrentStatusCalls)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `resetGlHandles retains meshes and destroy clears retainedMeshes and deletes live GL resources`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val meshes = createMeshes()

        try {
            renderer.surfaceCreated(holder)
            renderer.onMeshesLoaded(meshes)

            // resetGlHandles() must preserve retainedMeshes so recovery can re-upload them.
            renderer.resetGlHandles()
            assertSame(meshes, renderer.retainedMeshes)
            assertTrue(glOps.deletedBuffers.isEmpty())

            // Next doFrame re-uploads program, avatar, terrain, and sea from retainedMeshes.
            renderer.doFrame(100_000_000L)
            assertNotNull(renderer.retainedMeshes)
            assertEquals(2, glOps.compileCalls)
            assertEquals(listOf(24, 6, 3, 24, 6, 3), glOps.uploadedIndexCounts)

            // destroy() clears retainedMeshes and frees live GL buffers, program, and EGL context.
            renderer.destroy()
            assertNull("destroy() clears retainedMeshes for GC", renderer.retainedMeshes)
            assertEquals("terrain, sea, and avatar buffers deleted on destroy()", 3, glOps.deletedBuffers.size)
            assertEquals("program deleted on destroy()", 1, glOps.deletedPrograms.size)
            assertEquals("glContext.destroy() called on destroy()", 1, glContext.destroyCalls)
        } finally {
            surface.release()
            tex.release()
        }
    }
}
