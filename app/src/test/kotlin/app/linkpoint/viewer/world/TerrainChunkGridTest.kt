package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TerrainChunkGridTest {

    @Test
    fun chunkGridCoversFullRegionWithUshortIndexLimits() {
        var totalQuads = 0
        for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
            for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                val b = TerrainChunkGrid.chunkBounds(cx, cy)
                assertTrue("width <= 33", b.width <= 33)
                assertTrue("height <= 33", b.height <= 33)
                assertTrue("vertexCount fits USHORT (<= 65535)", b.vertexCount <= 1089)
                assertTrue("triangleCount <= 2048", b.triangleCount <= 2048)
                val expectedXEnd = if (cx == TerrainChunkGrid.CHUNKS_PER_EDGE - 1) 255 else (cx + 1) * 32
                val expectedYEnd = if (cy == TerrainChunkGrid.CHUNKS_PER_EDGE - 1) 255 else (cy + 1) * 32
                assertEquals(cx * 32, b.xStart)
                assertEquals(expectedXEnd, b.xEnd)
                assertEquals(cy * 32, b.yStart)
                assertEquals(expectedYEnd, b.yEnd)
                totalQuads += (b.width - 1) * (b.height - 1)
            }
        }
        assertEquals(255 * 255, totalQuads)
    }

    @Test
    fun adjacentChunksShareIdenticalSeamPositionsUvsAndNormals() {
        val n = Heightmap.SIZE
        val heights = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            22f + 6f * sin(x * 0.07f) + 4f * cos(y * 0.09f) + 0.03f * x * y / n
        }

        // Verify vertical seam between chunk (2, 3) and chunk (3, 3) at x = 96.
        val leftMesh = TerrainChunkGrid.buildChunkMesh(heights, 2, 3)
        val rightMesh = TerrainChunkGrid.buildChunkMesh(heights, 3, 3)
        val leftBounds = TerrainChunkGrid.chunkBounds(2, 3)
        val rightBounds = TerrainChunkGrid.chunkBounds(3, 3)
        assertEquals(leftBounds.xEnd, rightBounds.xStart)
        for (lj in 0 until leftBounds.height) {
            val leftVert = lj * leftBounds.width + (leftBounds.width - 1)
            val rightVert = lj * rightBounds.width
            for (c in 0 until 3) {
                assertEquals(leftMesh.positions[leftVert * 3 + c], rightMesh.positions[rightVert * 3 + c], 1e-6f)
                assertEquals(leftMesh.normals[leftVert * 3 + c], rightMesh.normals[rightVert * 3 + c], 1e-6f)
            }
            for (c in 0 until 2) {
                assertEquals(leftMesh.uvs[leftVert * 2 + c], rightMesh.uvs[rightVert * 2 + c], 1e-6f)
            }
        }

        // Verify horizontal seam between chunk (2, 3) and chunk (2, 4) at y = 128.
        val topMesh = TerrainChunkGrid.buildChunkMesh(heights, 2, 4)
        val topBounds = TerrainChunkGrid.chunkBounds(2, 4)
        assertEquals(leftBounds.yEnd, topBounds.yStart)
        for (li in 0 until leftBounds.width) {
            val bottomVert = (leftBounds.height - 1) * leftBounds.width + li
            val topVert = li
            for (c in 0 until 3) {
                assertEquals(leftMesh.positions[bottomVert * 3 + c], topMesh.positions[topVert * 3 + c], 1e-6f)
                assertEquals(leftMesh.normals[bottomVert * 3 + c], topMesh.normals[topVert * 3 + c], 1e-6f)
            }
            for (c in 0 until 2) {
                assertEquals(leftMesh.uvs[bottomVert * 2 + c], topMesh.uvs[topVert * 2 + c], 1e-6f)
            }
        }
    }

    @Test
    fun dirtyChunksForPatchesMatchesExactNormalAndVertexDependencies() {
        val patchesPerEdge = Heightmap.PATCHES_PER_EDGE
        val n = Heightmap.SIZE
        for (py in 0 until patchesPerEdge) {
            for (px in 0 until patchesPerEdge) {
                val dirtyPatches = BooleanArray(patchesPerEdge * patchesPerEdge)
                dirtyPatches[py * patchesPerEdge + px] = true
                val actual = TerrainChunkGrid.dirtyChunksForPatches(dirtyPatches)

                // Brute-force check which chunks read any sample inside patch (px, py)
                // for either vertex height or central-difference normal calculation.
                val pxStart = px * 16
                val pxEnd = pxStart + 15
                val pyStart = py * 16
                val pyEnd = pyStart + 15
                val expected = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
                for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                    for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                        val b = TerrainChunkGrid.chunkBounds(cx, cy)
                        var affected = false
                        outer@ for (j in b.yStart..b.yEnd) {
                            val jDown = maxOf(j - 1, 0)
                            val jUp = minOf(j + 1, n - 1)
                            for (i in b.xStart..b.xEnd) {
                                val iLeft = maxOf(i - 1, 0)
                                val iRight = minOf(i + 1, n - 1)
                                val hitsCenter = i in pxStart..pxEnd && j in pyStart..pyEnd
                                val hitsHoriz = (iLeft in pxStart..pxEnd || iRight in pxStart..pxEnd) && j in pyStart..pyEnd
                                val hitsVert = i in pxStart..pxEnd && (jDown in pyStart..pyEnd || jUp in pyStart..pyEnd)
                                if (hitsCenter || hitsHoriz || hitsVert) {
                                    affected = true
                                    break@outer
                                }
                            }
                        }
                        expected[TerrainChunkGrid.chunkIndex(cx, cy)] = affected
                    }
                }
                assertArrayEquals("Dirty chunk mask mismatch for patch ($px, $py)", expected, actual)
                assertTrue("Single patch should dirty at most 4 chunks", actual.count { it } <= 4)
            }
        }
    }

    @Test
    fun steppedChunkMeshesPreserveBoundsSeamsAndReduceTriangles() {
        val n = Heightmap.SIZE
        val heights = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            22f + 6f * sin(x * 0.07f) + 4f * cos(y * 0.09f)
        }

        val interiorCounts = HashMap<Int, Int>()
        val edgeCounts = HashMap<Int, Int>()
        for (step in listOf(1, 2, 4)) {
            val expectedSamples = 32 / step + 1
            for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                    val b = TerrainChunkGrid.chunkBounds(cx, cy)
                    val mesh = TerrainChunkGrid.buildChunkMesh(heights, cx, cy, step = step)
                    val expectedW = (b.xEnd - b.xStart + step - 1) / step + 1
                    val expectedH = (b.yEnd - b.yStart + step - 1) / step + 1
                    val expectedVerts = TerrainChunkGrid.chunkVertexCount(expectedW, expectedH)
                    val expectedIndices = TerrainChunkGrid.chunkIndexCount(expectedW, expectedH)
                    assertEquals(expectedVerts, mesh.vertexCount)
                    assertEquals(expectedIndices, mesh.indices.size)
                    assertTrue(mesh.vertexCount <= 65535)
                    assertTrue(mesh.indices.all { it in 0 until mesh.vertexCount })
                    assertTrue(mesh.normals.all { it.isFinite() })

                    // First surface vertex sits at (xStart, yStart) and last surface vertex reaches exact (xEnd, yEnd).
                    assertEquals(b.xStart.toFloat(), mesh.positions[0], 1e-6f)
                    assertEquals(b.yStart.toFloat(), mesh.positions[1], 1e-6f)
                    val lastSurface = (expectedW * expectedH - 1) * 3
                    assertEquals(b.xEnd.toFloat(), mesh.positions[lastSurface], 1e-6f)
                    assertEquals(b.yEnd.toFloat(), mesh.positions[lastSurface + 1], 1e-6f)
                }
            }

            // Seam continuity between chunks (2, 3) and (3, 3) holds at every stride.
            val leftMesh = TerrainChunkGrid.buildChunkMesh(heights, 2, 3, step = step)
            val rightMesh = TerrainChunkGrid.buildChunkMesh(heights, 3, 3, step = step)
            for (lj in 0 until expectedSamples) {
                val leftVert = lj * expectedSamples + (expectedSamples - 1)
                val rightVert = lj * expectedSamples
                for (c in 0 until 3) {
                    assertEquals(leftMesh.positions[leftVert * 3 + c], rightMesh.positions[rightVert * 3 + c], 1e-6f)
                    assertEquals(leftMesh.normals[leftVert * 3 + c], rightMesh.normals[rightVert * 3 + c], 1e-6f)
                }
            }
            interiorCounts[step] = leftMesh.indices.size / 3
            edgeCounts[step] = TerrainChunkGrid.buildChunkMesh(heights, 7, 7, step = step).indices.size / 3
        }

        assertTrue(interiorCounts[4]!! < interiorCounts[2]!!)
        assertTrue(interiorCounts[2]!! < interiorCounts[1]!!)
        assertTrue(edgeCounts[4]!! < edgeCounts[2]!!)
        assertTrue(edgeCounts[2]!! < edgeCounts[1]!!)
    }

    @Test
    fun terrainLodPolicySelectsStrideByPresetBudgetAndEs2Floor() {
        // High-end presets under FULL budget keep full 1m terrain resolution.
        for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
            assertEquals(
                TerrainLodPolicy.STEP_FULL,
                TerrainLodPolicy.selectStep(preset.lodFactor, AdaptiveFrameGovernor.BudgetTier.FULL),
            )
        }

        // Lower presets step down under FULL budget.
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectStep(GraphicsPreset.MID.lodFactor, AdaptiveFrameGovernor.BudgetTier.FULL),
        )
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectStep(GraphicsPreset.LOW_MID.lodFactor, AdaptiveFrameGovernor.BudgetTier.FULL),
        )
        assertEquals(
            TerrainLodPolicy.STEP_COARSE,
            TerrainLodPolicy.selectStep(GraphicsPreset.LOW.lodFactor, AdaptiveFrameGovernor.BudgetTier.FULL),
        )

        // Adaptive budget tiers step down even on ULTRA.
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectStep(GraphicsPreset.ULTRA.lodFactor * 0.84f, AdaptiveFrameGovernor.BudgetTier.BALANCED),
        )
        assertEquals(
            TerrainLodPolicy.STEP_COARSE,
            TerrainLodPolicy.selectStep(GraphicsPreset.ULTRA.lodFactor * 0.68f, AdaptiveFrameGovernor.BudgetTier.CONSERVE),
        )

        // OpenGL ES 2.0 enforces minStep >= 2 even on ULTRA + FULL.
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectStep(
                GraphicsPreset.ULTRA.lodFactor,
                AdaptiveFrameGovernor.BudgetTier.FULL,
                minStep = TerrainLodPolicy.STEP_MEDIUM,
            ),
        )
    }

    @Test
    fun terrainLodPolicyAssignsDistanceRingsWithHysteresisBudgetTierAndMinStep() {
        val ultraLod = GraphicsPreset.ULTRA.lodFactor
        val full = AdaptiveFrameGovernor.BudgetTier.FULL

        // Initial ring assignment (no previousStep): near <= 64m -> 1, mid <= 128m -> 2, far > 128m -> 4.
        assertEquals(TerrainLodPolicy.STEP_FULL, TerrainLodPolicy.selectChunkStep(0f, ultraLod, full))
        assertEquals(TerrainLodPolicy.STEP_FULL, TerrainLodPolicy.selectChunkStep(64f, ultraLod, full))
        assertEquals(TerrainLodPolicy.STEP_MEDIUM, TerrainLodPolicy.selectChunkStep(65f, ultraLod, full))
        assertEquals(TerrainLodPolicy.STEP_MEDIUM, TerrainLodPolicy.selectChunkStep(128f, ultraLod, full))
        assertEquals(TerrainLodPolicy.STEP_COARSE, TerrainLodPolicy.selectChunkStep(129f, ultraLod, full))

        // Hysteresis around near/mid boundary (64m +/- 8m): no thrashing inside [56m, 72m].
        assertEquals(
            TerrainLodPolicy.STEP_FULL,
            TerrainLodPolicy.selectChunkStep(70f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_FULL),
        )
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectChunkStep(73f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_FULL),
        )
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectChunkStep(58f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_MEDIUM),
        )
        assertEquals(
            TerrainLodPolicy.STEP_FULL,
            TerrainLodPolicy.selectChunkStep(55f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_MEDIUM),
        )

        // Hysteresis around mid/far boundary (128m +/- 8m): no thrashing inside [120m, 136m].
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectChunkStep(135f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_MEDIUM),
        )
        assertEquals(
            TerrainLodPolicy.STEP_COARSE,
            TerrainLodPolicy.selectChunkStep(137f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_MEDIUM),
        )
        assertEquals(
            TerrainLodPolicy.STEP_COARSE,
            TerrainLodPolicy.selectChunkStep(122f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_COARSE),
        )
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectChunkStep(119f, ultraLod, full, previousStep = TerrainLodPolicy.STEP_COARSE),
        )

        // BudgetTier and ES2 minStep clamp the finest allowed stride even at distance = 0m.
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectChunkStep(0f, ultraLod, AdaptiveFrameGovernor.BudgetTier.BALANCED),
        )
        assertEquals(
            TerrainLodPolicy.STEP_COARSE,
            TerrainLodPolicy.selectChunkStep(0f, ultraLod, AdaptiveFrameGovernor.BudgetTier.CONSERVE),
        )
        assertEquals(
            TerrainLodPolicy.STEP_MEDIUM,
            TerrainLodPolicy.selectChunkStep(0f, ultraLod, full, minStep = TerrainLodPolicy.STEP_MEDIUM),
        )

        // Shadow casting distance gating with hysteresis around 96m +/- 8m.
        assertTrue(TerrainLodPolicy.shouldCastShadows(96f, previouslyCasting = null))
        assertFalse(TerrainLodPolicy.shouldCastShadows(97f, previouslyCasting = null))
        assertTrue(TerrainLodPolicy.shouldCastShadows(103f, previouslyCasting = true))
        assertFalse(TerrainLodPolicy.shouldCastShadows(105f, previouslyCasting = true))
        assertFalse(TerrainLodPolicy.shouldCastShadows(90f, previouslyCasting = false))
        assertTrue(TerrainLodPolicy.shouldCastShadows(87f, previouslyCasting = false))
    }

    @Test
    fun skirtGeometryPreservesBorderNormalsUvsAdaptsToSlopeAndCutsFarTriangles() {
        val n = Heightmap.SIZE
        // Flat coastal region for minimal skirt drop check.
        val flatHeights = FloatArray(n * n) { 20.5f }
        val flatMesh = TerrainChunkGrid.buildChunkMesh(flatHeights, 2, 2, step = TerrainLodPolicy.STEP_FULL)
        val w = 33
        val h = 33
        val surfaceVerts = w * h
        assertEquals(TerrainChunkGrid.chunkVertexCount(w, h), flatMesh.vertexCount)
        assertTrue("Skirted chunk must fit 16-bit USHORT", flatMesh.vertexCount <= 65535)
        assertTrue(flatMesh.indices.all { it in 0 until flatMesh.vertexCount })

        // Verify south skirt vertices drop by MIN_SKIRT_DEPTH_METERS on flat terrain and copy normals/UVs.
        for (li in 0 until w) {
            val topVert = li
            val botVert = surfaceVerts + li
            assertEquals(flatMesh.positions[topVert * 3], flatMesh.positions[botVert * 3], 1e-6f)
            assertEquals(flatMesh.positions[topVert * 3 + 1], flatMesh.positions[botVert * 3 + 1], 1e-6f)
            val drop = flatMesh.positions[topVert * 3 + 2] - flatMesh.positions[botVert * 3 + 2]
            assertEquals(TerrainChunkGrid.MIN_SKIRT_DEPTH_METERS, drop, 1e-5f)
            for (c in 0 until 3) {
                assertEquals(flatMesh.normals[topVert * 3 + c], flatMesh.normals[botVert * 3 + c], 1e-6f)
            }
            for (c in 0 until 2) {
                assertEquals(flatMesh.uvs[topVert * 2 + c], flatMesh.uvs[botVert * 2 + c], 1e-6f)
            }
        }

        // Steep cliff terrain must increase skirt drop to hide cracks (bounded by MAX_SKIRT_DEPTH_METERS).
        val cliffHeights = FloatArray(n * n) { idx ->
            val x = idx % n
            if (x >= 96) 30f else 20f
        }
        val cliffMesh = TerrainChunkGrid.buildChunkMesh(cliffHeights, 3, 2, step = TerrainLodPolicy.STEP_MEDIUM)
        val w2 = 17
        val h2 = 17
        val westSkirtStart = w2 * h2 + 2 * w2
        val topWestVert = 0
        val botWestVert = westSkirtStart
        val cliffDrop = cliffMesh.positions[topWestVert * 3 + 2] - cliffMesh.positions[botWestVert * 3 + 2]
        assertTrue("Steep cliff skirt drop ($cliffDrop) must exceed flat minimum", cliffDrop > 1.0f)
        assertTrue(
            "Steep cliff skirt drop ($cliffDrop) must stay <= MAX_SKIRT_DEPTH_METERS",
            cliffDrop <= TerrainChunkGrid.MAX_SKIRT_DEPTH_METERS + 1e-5f,
        )

        // Verify far chunk (step = 4) submits 75% to 93.7% fewer triangles than near chunk (step = 1).
        val nearTriangles = TerrainChunkGrid.buildChunkMesh(flatHeights, 2, 2, step = TerrainLodPolicy.STEP_FULL).indices.size / 3
        val farTriangles = TerrainChunkGrid.buildChunkMesh(flatHeights, 2, 2, step = TerrainLodPolicy.STEP_COARSE).indices.size / 3
        val reduction = 1f - (farTriangles.toFloat() / nearTriangles.toFloat())
        assertTrue(
            "Far chunk triangle reduction ($reduction) should be between 75% and 93.7%",
            reduction in 0.75f..0.937f,
        )
    }

    @Test
    fun resolveShadowRadiusMetersScalesWithDrawDistanceShadowStateDeviceTierBudgetAndBatterySaver() {
        // Disabled shadows always return 0m regardless of draw distance or tier.
        assertEquals(
            0f,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 256f,
                deviceTier = DeviceTier.HIGH_END,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
                shadowsEnabled = false,
            ),
            0f,
        )

        // Non-finite and non-positive draw distances clamp cleanly to 0m without NaN.
        for (invalidDist in listOf(0f, -64f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val radius = TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = invalidDist,
                deviceTier = DeviceTier.STANDARD,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
                shadowsEnabled = true,
            )
            assertEquals("Expected 0f for drawDistance=$invalidDist", 0f, radius, 0f)
            assertTrue("Radius must be finite for drawDistance=$invalidDist", radius.isFinite())
        }

        // Standard/High-end FULL scales by 0.65x draw distance and caps at 96m.
        assertEquals(
            96f,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 256f,
                deviceTier = DeviceTier.HIGH_END,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
                shadowsEnabled = true,
            ),
            1e-5f,
        )
        assertEquals(
            65f,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 100f,
                deviceTier = DeviceTier.STANDARD,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
                shadowsEnabled = true,
            ),
            1e-5f,
        )

        // Tighter caps under BALANCED (64m), CONSTRAINED (48m), and CONSERVE / Battery Saver (32m).
        assertEquals(
            TerrainLodPolicy.BALANCED_SHADOW_CAST_DISTANCE_METERS,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 256f,
                deviceTier = DeviceTier.STANDARD,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                batterySaverEnabled = false,
                shadowsEnabled = true,
            ),
            1e-5f,
        )
        assertEquals(
            TerrainLodPolicy.CONSTRAINED_SHADOW_CAST_DISTANCE_METERS,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 256f,
                deviceTier = DeviceTier.CONSTRAINED,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                batterySaverEnabled = false,
                shadowsEnabled = true,
            ),
            1e-5f,
        )
        assertEquals(
            TerrainLodPolicy.CONSERVE_SHADOW_CAST_DISTANCE_METERS,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 256f,
                deviceTier = DeviceTier.HIGH_END,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
                batterySaverEnabled = false,
                shadowsEnabled = true,
            ),
            1e-5f,
        )
        assertEquals(
            TerrainLodPolicy.CONSERVE_SHADOW_CAST_DISTANCE_METERS,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 256f,
                deviceTier = DeviceTier.HIGH_END,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = true,
                shadowsEnabled = true,
            ),
            1e-5f,
        )

        // Short draw distance still governs below tier caps (e.g. 40m * 0.65 = 26m < 32m).
        assertEquals(
            26f,
            TerrainLodPolicy.resolveShadowRadiusMeters(
                drawDistanceMeters = 40f,
                deviceTier = DeviceTier.CONSTRAINED,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
                batterySaverEnabled = true,
                shadowsEnabled = true,
            ),
            1e-5f,
        )
    }

    @Test
    fun shouldCastShadowsDisablesImmediatelyOnZeroNegativeOrNonFiniteRadiusWithoutHysteresisLeakage() {
        for (disabledRadius in listOf(0f, -12f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertFalse(
                "Null prior must not cast for radius=$disabledRadius",
                TerrainLodPolicy.shouldCastShadows(
                    distance = 0f,
                    previouslyCasting = null,
                    shadowRadiusMeters = disabledRadius,
                ),
            )
            assertFalse(
                "Previously casting chunk at 0m must bypass 8m hysteresis for radius=$disabledRadius",
                TerrainLodPolicy.shouldCastShadows(
                    distance = 0f,
                    previouslyCasting = true,
                    shadowRadiusMeters = disabledRadius,
                ),
            )
            assertFalse(
                "Previously non-casting chunk at 0m must stay disabled for radius=$disabledRadius",
                TerrainLodPolicy.shouldCastShadows(
                    distance = 0f,
                    previouslyCasting = false,
                    shadowRadiusMeters = disabledRadius,
                ),
            )
        }
    }

    @Test
    fun resolveMaxChunksPerFrameMatchesTierBudgetAndBatterySaverPolicy() {
        assertEquals(
            FilamentTerrainChunkController.DEFAULT_MAX_CHUNKS_PER_FRAME,
            FilamentTerrainChunkController.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            FilamentTerrainChunkController.DEFAULT_MAX_CHUNKS_PER_FRAME,
            FilamentTerrainChunkController.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.STANDARD,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            FilamentTerrainChunkController.BALANCED_MAX_CHUNKS_PER_FRAME,
            FilamentTerrainChunkController.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.STANDARD,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            FilamentTerrainChunkController.CONSTRAINED_MAX_CHUNKS_PER_FRAME,
            FilamentTerrainChunkController.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.CONSTRAINED,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            FilamentTerrainChunkController.CONSTRAINED_MAX_CHUNKS_PER_FRAME,
            FilamentTerrainChunkController.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            FilamentTerrainChunkController.CONSTRAINED_MAX_CHUNKS_PER_FRAME,
            FilamentTerrainChunkController.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = true,
            ),
        )
    }
}
