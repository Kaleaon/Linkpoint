package app.linkpoint.viewer.world

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import app.linkpoint.viewer.world.gles.GlesPresentationPacingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowDisplayManager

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
        override var supportsPresentationTime: Boolean = false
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
        val appliedSwapIntervals: MutableList<Int> = mutableListOf()
        val recordedPresentationTimestamps: MutableList<Long?> = mutableListOf()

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

        override fun setSwapInterval(interval: Int): Boolean {
            if (!isInitialized || !hasWindowSurface) return false
            appliedSwapIntervals += interval.coerceAtLeast(1)
            return true
        }

        override fun swapBuffersStatus(presentationTimeNanos: Long?): GlesEglStatus {
            swapStatusCalls++
            recordedPresentationTimestamps += presentationTimeNanos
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
        var addCallbackCalls: Int = 0
        var removeCallbackCalls: Int = 0

        override fun addCallback(callback: SurfaceHolder.Callback) {
            addCallbackCalls++
        }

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

    private class FakeSurfaceView(
        context: Context,
        private val fakeHolder: FakeSurfaceHolder,
        var fakeDisplay: Display?,
    ) : SurfaceView(context) {
        override fun getHolder(): SurfaceHolder = fakeHolder

        override fun getDisplay(): Display? = fakeDisplay
    }

    private fun addSecondaryDisplay(refreshRateHz: Float): Display {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val displayId = ShadowDisplayManager.addDisplay("w1920dp-h1080dp")
        val display = checkNotNull(displayManager.getDisplay(displayId)) {
            "Expected secondary display $displayId"
        }
        Shadows.shadowOf(display).setRefreshRate(refreshRateHz)
        return display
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
        settings: PlanetRenderSettings = PlanetRenderSettings.DEFAULT,
        performanceHintController: RenderPerformanceHintController? = null,
    ): GlesPlanetRenderer {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val session = LocalWorldSession(PlanetParams(seed = 42L), "Tester")
        return GlesPlanetRenderer(
            context = context,
            session = session,
            settings = settings,
            input = { MoveInput.NONE },
            glContext = glContext,
            glOps = glOps,
            autoLoadMeshes = false,
            performanceHintController = performanceHintController ?: RenderPerformanceHintController.create(context),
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

    @Test
    fun `attachSurface tracks secondary display detaches prior surface and propagates display on surfaceCreated and surfaceChanged`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (tex1, surface1) = createValidSurface()
        val (tex2, surface2) = createValidSurface()
        val holder1 = FakeSurfaceHolder(surface1)
        val holder2 = FakeSurfaceHolder(surface2)
        val secondaryDisplay120 = addSecondaryDisplay(120f)
        val secondaryDisplay90 = addSecondaryDisplay(90f)
        val surfaceView1 = FakeSurfaceView(context, holder1, fakeDisplay = null)
        val surfaceView2 = FakeSurfaceView(context, holder2, fakeDisplay = secondaryDisplay120)

        try {
            // 1. Initial attach before window attachment (sv.display == null) safely keeps default display.
            renderer.attachSurface(surfaceView1)
            assertEquals(1, holder1.addCallbackCalls)
            assertEquals(0, holder1.removeCallbackCalls)
            assertEquals(60f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
            assertTrue(renderer.vsyncDirty)

            // 2. Display becomes available before surfaceCreated; surfaceCreated forwards attachedSurface.display.
            surfaceView1.fakeDisplay = secondaryDisplay120
            renderer.surfaceCreated(holder1)
            assertEquals(120f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)

            // 3. Re-attaching a new SurfaceView detaches the previous surface holder callback.
            renderer.attachSurface(surfaceView2)
            assertEquals(1, holder1.removeCallbackCalls)
            assertEquals(1, holder2.addCallbackCalls)
            assertEquals(120f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)

            // 4. surfaceChanged picks up a display change on the hosted SurfaceView.
            surfaceView2.fakeDisplay = secondaryDisplay90
            renderer.surfaceChanged(holder2, 0, 1920, 1080)
            assertEquals(90f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
            assertFalse("syncVSyncAndDisplayInfo clears vsyncDirty", renderer.vsyncDirty)
        } finally {
            renderer.destroy()
            surface1.release()
            tex1.release()
            surface2.release()
            tex2.release()
        }
    }

    @Test
    fun `surfaceCreated CONTEXT_LOST branch propagates attachedSurface display and direct surfaceCreated falls back to default display`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val secondaryDisplay120 = addSecondaryDisplay(120f)
        val surfaceView = FakeSurfaceView(context, holder, fakeDisplay = null)

        try {
            renderer.attachSurface(surfaceView)
            surfaceView.fakeDisplay = secondaryDisplay120
            glContext.nextAttachStatus = GlesEglStatus.CONTEXT_LOST

            renderer.surfaceCreated(holder)

            assertEquals(120f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }

        // Direct surfaceCreated without attachSurface falls back cleanly to Display.DEFAULT_DISPLAY.
        val fallbackRenderer = createRenderer(FakeGlesPlanetContext(), RecordingGlOps())
        val (fallbackTex, fallbackSurface) = createValidSurface()
        val fallbackHolder = FakeSurfaceHolder(fallbackSurface)
        try {
            fallbackRenderer.surfaceCreated(fallbackHolder)
            assertEquals(60f, fallbackRenderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
        } finally {
            fallbackRenderer.destroy()
            fallbackSurface.release()
            fallbackTex.release()
        }
    }

    @Test
    fun `updateDisplay handles null safely and ignores calls after destroy`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val secondaryDisplay120 = addSecondaryDisplay(120f)
        val secondaryDisplay90 = addSecondaryDisplay(90f)
        val surfaceView = FakeSurfaceView(context, holder, fakeDisplay = null)

        try {
            renderer.attachSurface(surfaceView)
            renderer.surfaceCreated(holder)
            assertFalse("vsyncDirty cleared by surfaceCreated sync", renderer.vsyncDirty)

            // Null display is a safe no-op and does not dirty vsync.
            renderer.updateDisplay(null)
            assertEquals(60f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
            assertFalse(renderer.vsyncDirty)

            // Non-null display updates telemetry and marks vsyncDirty.
            renderer.updateDisplay(secondaryDisplay120)
            assertEquals(120f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
            assertTrue(renderer.vsyncDirty)

            // destroy() detaches callback and guards subsequent attachSurface / updateDisplay calls.
            renderer.destroy()
            assertTrue(holder.removeCallbackCalls >= 1)
            val addCallsBefore = holder.addCallbackCalls

            renderer.attachSurface(surfaceView)
            assertEquals(addCallsBefore, holder.addCallbackCalls)

            renderer.updateDisplay(secondaryDisplay90)
            assertEquals(120f, renderer.displayPowerMonitor.telemetry.value.refreshRateHz, 0.01f)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `doFrame schedules monotonic presentation timestamps for 30 FPS and 24 FPS caps and bypasses uncapped`() {
        val glContext = FakeGlesPlanetContext().apply { supportsPresentationTime = true }
        val glOps = RecordingGlOps()
        val renderer = createRenderer(
            glContext = glContext,
            glOps = glOps,
            settings = PlanetRenderSettings(frameRateCap = FrameRateCap.FPS_30),
        )
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)

        try {
            renderer.surfaceCreated(holder)
            assertEquals("Swap interval stays 1 when presentation time is supported", listOf(1), glContext.appliedSwapIntervals)

            val period30 = GlesPresentationPacingPolicy.targetFramePeriodNanos(30f)
            renderer.doFrame(1_000_000_000L)
            renderer.doFrame(1_033_333_333L)
            renderer.doFrame(1_066_666_666L)

            assertEquals(3, glContext.recordedPresentationTimestamps.size)
            val ts0 = glContext.recordedPresentationTimestamps[0]!!
            val ts1 = glContext.recordedPresentationTimestamps[1]!!
            val ts2 = glContext.recordedPresentationTimestamps[2]!!
            assertEquals(period30, ts1 - ts0)
            assertEquals(period30, ts2 - ts1)

            // Switching to 24 FPS resets anchor and paces at 41.67 ms intervals.
            renderer.updateSettings(PlanetRenderSettings(frameRateCap = FrameRateCap.FPS_24))
            val period24 = GlesPresentationPacingPolicy.targetFramePeriodNanos(24f)
            renderer.doFrame(2_000_000_000L)
            renderer.doFrame(2_050_000_000L)
            val ts24a = glContext.recordedPresentationTimestamps[3]!!
            val ts24b = glContext.recordedPresentationTimestamps[4]!!
            assertEquals(period24, ts24b - ts24a)

            // Context loss resets the pacing anchor so the next frame re-anchors cleanly.
            renderer.handleContextLost(surface)
            renderer.doFrame(3_000_000_000L)
            val tsAfterRecovery = glContext.recordedPresentationTimestamps[5]!!
            assertTrue("Recovered frame should re-anchor near 3_000_000_000L", tsAfterRecovery >= 3_000_000_000L)

            // Uncapped native refresh rate bypasses presentation timestamp injection (passes null).
            renderer.updateSettings(PlanetRenderSettings(frameRateCap = FrameRateCap.AUTO, vsyncMode = VSyncMode.LOW_LATENCY))
            renderer.doFrame(3_050_000_000L)
            assertNull("Uncapped LOW_LATENCY must pass null presentation timestamp", glContext.recordedPresentationTimestamps.last())
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `falls back to dynamic setSwapInterval when EGL_ANDROID_presentation_time is absent`() {
        val glContext = FakeGlesPlanetContext().apply { supportsPresentationTime = false }
        val glOps = RecordingGlOps()
        val renderer = createRenderer(
            glContext = glContext,
            glOps = glOps,
            settings = PlanetRenderSettings(frameRateCap = FrameRateCap.FPS_30),
        )
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)

        try {
            renderer.surfaceCreated(holder)
            assertEquals(
                "30 FPS on 60 Hz must forward swap interval 2 when presentation time is unsupported",
                2,
                glContext.appliedSwapIntervals.last(),
            )

            renderer.doFrame(1_000_000_000L)
            assertNull(
                "No presentation timestamp should be passed when extension is unsupported",
                glContext.recordedPresentationTimestamps.single(),
            )

            // Switching to uncapped restores swap interval 1.
            renderer.updateSettings(PlanetRenderSettings(frameRateCap = FrameRateCap.AUTO, vsyncMode = VSyncMode.LOW_LATENCY))
            renderer.doFrame(1_050_000_000L)
            assertEquals(1, glContext.appliedSwapIntervals.last())
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `GlesPlanetRenderer updates ADPF target FPS and power efficiency, reports frame durations, and closes session on destroy`() {
        val updatedTargets = mutableListOf<Long>()
        val preferPowerCalls = mutableListOf<Boolean>()
        val reportedWorkDurations = mutableListOf<Triple<Long, Long, Long>>()
        var closeCount = 0
        val fakeSession = object : PerformanceHintSessionAdapter {
            override fun reportActualWorkDuration(actualDurationNanos: Long) = Unit

            override fun reportActualWorkDuration(
                totalDurationNanos: Long,
                cpuDurationNanos: Long,
                gpuDurationNanos: Long,
                workPeriodStartTimestampNanos: Long,
            ) {
                reportedWorkDurations += Triple(totalDurationNanos, cpuDurationNanos, gpuDurationNanos)
            }

            override fun updateTargetWorkDuration(targetDurationNanos: Long) {
                updatedTargets += targetDurationNanos
            }

            override fun setPreferPowerEfficiency(enabled: Boolean) {
                preferPowerCalls += enabled
            }

            override fun close() {
                closeCount++
            }
        }
        val adpfController = RenderPerformanceHintController(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            sessionFactory = { _, _ -> fakeSession },
            tidProvider = { 7001 },
        )
        val glContext = FakeGlesPlanetContext().apply { supportsPresentationTime = true }
        val glOps = RecordingGlOps()
        val renderer = createRenderer(
            glContext = glContext,
            glOps = glOps,
            settings = PlanetRenderSettings(frameRateCap = FrameRateCap.AUTO),
            performanceHintController = adpfController,
        )
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)

        try {
            renderer.surfaceCreated(holder)
            assertTrue("ADPF session should be active after surfaceCreated", adpfController.isActive)
            assertTrue("Initial normal mode should not enable preferPowerEfficiency", preferPowerCalls.isEmpty())

            // Rendering a frame reports structured CPU + GPU duration to ADPF.
            renderer.doFrame(1_000_000_000L)
            assertEquals(1, reportedWorkDurations.size)
            val (totalNs, cpuNs, gpuNs) = reportedWorkDurations.single()
            assertTrue("Reported total duration must be positive", totalNs > 0L)
            assertTrue("Reported CPU duration must be non-negative", cpuNs >= 0L)
            assertTrue("Reported GPU duration must be non-negative", gpuNs >= 0L)

            // Entering Battery Saver updates target FPS to 30 and enables preferPowerEfficiency.
            renderer.updateSettings(PlanetRenderSettings(batterySaverEnabled = true))
            renderer.doFrame(1_050_000_000L)
            assertEquals(listOf(true), preferPowerCalls)
            assertTrue(
                "Battery Saver should update ADPF target work duration to 30 FPS",
                updatedTargets.contains(RenderPerformanceHintController.targetWorkDurationNanosForFps(30f)),
            )

            // Leaving Battery Saver resets preferPowerEfficiency to false.
            renderer.updateSettings(PlanetRenderSettings(batterySaverEnabled = false))
            renderer.doFrame(1_100_000_000L)
            assertEquals(listOf(true, false), preferPowerCalls)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
        assertFalse("ADPF session must be closed after destroy()", adpfController.isActive)
        assertEquals(1, closeCount)
    }

    @Test
    fun `doFrame recovers from SURFACE_ERROR on makeCurrentWindowStatus and swapBuffersStatus without destroying GL resources`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)
        val meshes = createMeshes()

        try {
            renderer.surfaceCreated(holder)
            renderer.onMeshesLoaded(meshes)
            assertEquals(1, glContext.attachStatusCalls)
            assertEquals(0, glContext.detachCalls)
            assertEquals(1, glOps.compileCalls)
            assertEquals(listOf(24, 6, 3), glOps.uploadedIndexCounts)
            assertFalse("vsyncDirty cleared by surfaceCreated sync", renderer.vsyncDirty)

            // 1. SURFACE_ERROR on makeCurrentWindowStatus() in doFrame().
            glContext.nextMakeCurrentStatus = GlesEglStatus.SURFACE_ERROR
            renderer.doFrame(100_000_000L)

            assertEquals("broken surface detached on makeCurrent SURFACE_ERROR", 1, glContext.detachCalls)
            assertEquals("valid surface re-attached on makeCurrent SURFACE_ERROR", 2, glContext.attachStatusCalls)
            assertEquals("EGL context must not be destroyed on SURFACE_ERROR", 0, glContext.destroyCalls)
            assertEquals("shader program preserved across SURFACE_ERROR recovery", 1, glOps.compileCalls)
            assertEquals("meshes preserved without re-upload", listOf(24, 6, 3), glOps.uploadedIndexCounts)
            assertTrue("no glDeleteBuffers on SURFACE_ERROR", glOps.deletedBuffers.isEmpty())
            assertTrue("no glDeleteProgram on SURFACE_ERROR", glOps.deletedPrograms.isEmpty())
            assertTrue("window surface restored after recovery", glContext.hasWindowSurface)
            assertSame(surface, glContext.lastAttachedSurface)
            assertTrue("vsyncDirty flagged after surface recovery", renderer.vsyncDirty)
            assertTrue("surfaceScaleDirty flagged after surface recovery", renderer.surfaceScaleDirty)

            // Next frame renders normally without recreating resources.
            renderer.doFrame(200_000_000L)
            assertEquals(1, glContext.swapStatusCalls)
            assertFalse("vsyncDirty cleared on subsequent healthy frame", renderer.vsyncDirty)

            // 2. SURFACE_ERROR on swapBuffersStatus() in doFrame().
            glContext.nextSwapStatus = GlesEglStatus.SURFACE_ERROR
            renderer.doFrame(300_000_000L)

            assertEquals("broken surface detached on swap SURFACE_ERROR", 2, glContext.detachCalls)
            assertEquals("valid surface re-attached on swap SURFACE_ERROR", 3, glContext.attachStatusCalls)
            assertEquals("EGL context must not be destroyed on swap SURFACE_ERROR", 0, glContext.destroyCalls)
            assertEquals("shader program preserved across swap SURFACE_ERROR recovery", 1, glOps.compileCalls)
            assertTrue("window surface restored after swap recovery", glContext.hasWindowSurface)
            assertTrue("vsyncDirty flagged after swap surface recovery", renderer.vsyncDirty)
            assertTrue("surfaceScaleDirty flagged after swap surface recovery", renderer.surfaceScaleDirty)

            // Subsequent frame swaps cleanly again.
            renderer.doFrame(400_000_000L)
            assertEquals(3, glContext.swapStatusCalls)
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `doFrame SURFACE_ERROR escalates to handleContextLost when reattach returns CONTEXT_LOST`() {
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

            glContext.nextMakeCurrentStatus = GlesEglStatus.SURFACE_ERROR
            glContext.nextAttachStatus = GlesEglStatus.CONTEXT_LOST
            renderer.doFrame(100_000_000L)

            assertEquals("window surface detached before re-attach attempt", 1, glContext.detachCalls)
            assertEquals("re-attach attempted once via attachWindowSurfaceStatus", 2, glContext.attachStatusCalls)
            assertEquals("CONTEXT_LOST on re-attach escalates to glContext.destroy()", 1, glContext.destroyCalls)
            assertEquals("handleContextLost re-attaches window surface", 1, glContext.attachWindowCalls)
            assertTrue("window surface restored by context-loss recovery", glContext.hasWindowSurface)
            assertEquals("shader recompiled on recreated context", 2, glOps.compileCalls)
            assertEquals(
                "retained meshes re-uploaded after escalation",
                listOf(24, 6, 3, 24, 6, 3),
                glOps.uploadedIndexCounts,
            )
            assertTrue("no glDeleteBuffers issued during context-loss escalation", glOps.deletedBuffers.isEmpty())
            assertTrue("no glDeleteProgram issued during context-loss escalation", glOps.deletedPrograms.isEmpty())
        } finally {
            renderer.destroy()
            surface.release()
            tex.release()
        }
    }

    @Test
    fun `doFrame SURFACE_ERROR stays cleanly detached when surface is invalid or immediate reattach fails`() {
        // Case 1: Released (invalid) surface stays detached without attempting re-attach or spinning.
        val invalidCtx = FakeGlesPlanetContext()
        val invalidOps = RecordingGlOps()
        val invalidRenderer = createRenderer(invalidCtx, invalidOps)
        val (tex1, surface1) = createValidSurface()
        val holder1 = FakeSurfaceHolder(surface1)

        try {
            invalidRenderer.surfaceCreated(holder1)
            surface1.release()
            assertFalse(surface1.isValid)

            invalidCtx.nextMakeCurrentStatus = GlesEglStatus.SURFACE_ERROR
            invalidRenderer.doFrame(100_000_000L)

            assertEquals("broken surface detached", 1, invalidCtx.detachCalls)
            assertEquals("no re-attach attempted for invalid surface", 1, invalidCtx.attachStatusCalls)
            assertEquals("GL context preserved on pbuffer", 0, invalidCtx.destroyCalls)
            assertFalse("window surface remains detached", invalidCtx.hasWindowSurface)

            val makeCurrentBefore = invalidCtx.makeCurrentStatusCalls
            invalidRenderer.doFrame(200_000_000L)
            assertEquals(
                "subsequent doFrame must skip cleanly while detached",
                makeCurrentBefore,
                invalidCtx.makeCurrentStatusCalls,
            )
        } finally {
            invalidRenderer.destroy()
            tex1.release()
        }

        // Case 2: Valid surface whose immediate re-attach fails stays detached to prevent tight retry loops.
        val failingCtx = FakeGlesPlanetContext()
        val failingOps = RecordingGlOps()
        val failingRenderer = createRenderer(failingCtx, failingOps)
        val (tex2, surface2) = createValidSurface()
        val holder2 = FakeSurfaceHolder(surface2)

        try {
            failingRenderer.surfaceCreated(holder2)
            failingCtx.nextSwapStatus = GlesEglStatus.SURFACE_ERROR
            failingCtx.nextAttachStatus = GlesEglStatus.SURFACE_ERROR
            failingRenderer.doFrame(100_000_000L)

            assertEquals("broken surface detached", 1, failingCtx.detachCalls)
            assertEquals("single immediate re-attach attempted", 2, failingCtx.attachStatusCalls)
            assertEquals("GL context preserved on pbuffer", 0, failingCtx.destroyCalls)
            assertFalse("window surface stays detached after failed immediate re-attach", failingCtx.hasWindowSurface)

            val makeCurrentBefore = failingCtx.makeCurrentStatusCalls
            val attachBefore = failingCtx.attachStatusCalls
            failingRenderer.doFrame(200_000_000L)
            assertEquals("no tight retry loop on subsequent frame", makeCurrentBefore, failingCtx.makeCurrentStatusCalls)
            assertEquals("no repeated attach attempts until SurfaceHolder callback", attachBefore, failingCtx.attachStatusCalls)
        } finally {
            failingRenderer.destroy()
            surface2.release()
            tex2.release()
        }
    }

    @Test
    fun `handleSurfaceError is a no-op after destroy`() {
        val glContext = FakeGlesPlanetContext()
        val glOps = RecordingGlOps()
        val renderer = createRenderer(glContext, glOps)
        val (tex, surface) = createValidSurface()
        val holder = FakeSurfaceHolder(surface)

        try {
            renderer.surfaceCreated(holder)
            renderer.destroy()
            val detachBefore = glContext.detachCalls
            val attachBefore = glContext.attachStatusCalls

            renderer.handleSurfaceError(surface)

            assertEquals("destroyed renderer must not detach surface", detachBefore, glContext.detachCalls)
            assertEquals("destroyed renderer must not re-attach surface", attachBefore, glContext.attachStatusCalls)
        } finally {
            surface.release()
            tex.release()
        }
    }
}
