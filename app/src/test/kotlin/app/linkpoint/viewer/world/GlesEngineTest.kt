package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ui.resolveShadowBackendCapability
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesLightUniform
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesVersionPolicy
import app.linkpoint.viewer.world.gles.SHADER_TIME_WRAP_SECONDS
import app.linkpoint.viewer.world.gles.wrapGlesShaderTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for Linkpoint's selectable OpenGL ES 3.0 / ES 2.0 viewer engine:
 * preference keys, GLSL shader catalog invariants, draw-list sorting & light selection,
 * and UI/settings architecture guardrails.
 */
class GlesEngineTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun renderEngineBackendDefaultsToFilamentAndRoundTripsKeys() {
        assertEquals(RenderEngineBackend.FILAMENT, RenderEngineBackend.DEFAULT)
        assertEquals(RenderEngineBackend.FILAMENT, RenderEngineBackend.byKey(null))
        assertEquals(RenderEngineBackend.FILAMENT, RenderEngineBackend.byKey("unknown"))
        assertEquals(RenderEngineBackend.FILAMENT, RenderEngineBackend.byKey("filament"))
        assertEquals(RenderEngineBackend.OPENGL_ES, RenderEngineBackend.byKey("opengl_es"))
        assertEquals(RenderEngineBackend.OPENGL_ES, RenderEngineBackend.byKey("OPENGL_ES"))
    }

    @Test
    fun glesVersionPolicyLabelsAndHardwareSkinningCapabilities() {
        assertEquals("GLES 3.0", GlesVersionPolicy.engineLabel(3))
        assertEquals("GLES 2.0", GlesVersionPolicy.engineLabel(2))
        assertTrue(GlesVersionPolicy.supportsGpuSkinning(3, 512))
        assertFalse(GlesVersionPolicy.supportsGpuSkinning(2, 512))
        assertFalse(GlesVersionPolicy.supportsGpuSkinning(3, 128))
    }

    @Test
    fun shaderCatalogProvidesCompleteEs3AndEs2PairsForEveryProgram() {
        assertEquals(13, GlesShaderProgramId.entries.size)
        for (id in GlesShaderProgramId.entries) {
            val es3 = GlesShaderCatalog.shaderPair(id, useEs3 = true)
            val es2 = GlesShaderCatalog.shaderPair(id, useEs3 = false)

            assertTrue("${id.name} ES3 VS must declare #version 300 es", es3.vertexSource.startsWith("#version 300 es"))
            assertTrue(
                "${id.name} ES3 FS must declare #version 300 es",
                es3.fragmentSource.startsWith("#version 300 es"),
            )
            assertTrue("${id.name} ES2 VS must declare #version 100", es2.vertexSource.startsWith("#version 100"))
            assertTrue("${id.name} ES2 FS must declare #version 100", es2.fragmentSource.startsWith("#version 100"))

            assertTrue(
                "${id.name} ES3 FS must declare out fragColor",
                es3.fragmentSource.contains("out vec4 fragColor"),
            )
            assertTrue("${id.name} ES2 FS must write gl_FragColor", es2.fragmentSource.contains("gl_FragColor"))

            val combinedEs3 = es3.vertexSource + "\n" + es3.fragmentSource
            val combinedEs2 = es2.vertexSource + "\n" + es2.fragmentSource
            for (u in GlesShaderCatalog.requiredUniforms(id)) {
                assertTrue("${id.name} ES3 missing uniform $u", combinedEs3.contains(u))
                assertTrue("${id.name} ES2 missing uniform $u", combinedEs2.contains(u))
            }
            for (u in GlesShaderCatalog.requiredEs3Uniforms(id)) {
                assertTrue("${id.name} ES3 missing ES3-only uniform $u", combinedEs3.contains(u))
            }
            for (a in GlesShaderCatalog.requiredAttributes(id)) {
                assertTrue("${id.name} ES3 missing attribute $a", es3.vertexSource.contains(a))
                assertTrue("${id.name} ES2 missing attribute $a", es2.vertexSource.contains(a))
            }
        }
    }

    @Test
    fun shaderCatalogEnforcesDialectTokensVersionHeaderAndEs2IsolationForAllPrograms() {
        for (id in GlesShaderProgramId.entries) {
            val es3 = GlesShaderCatalog.shaderPair(id, useEs3 = true)
            val es2 = GlesShaderCatalog.shaderPair(id, useEs3 = false)

            assertEquals("${id.name} ES3 label", "gles30", es3.glslVersionLabel)
            assertEquals("${id.name} ES2 label", "gles20", es2.glslVersionLabel)

            // Line 1 must be the exact #version directive with zero leading blank lines or whitespace.
            assertEquals("${id.name} ES3 VS line 1", "#version 300 es", es3.vertexSource.lineSequence().first())
            assertEquals("${id.name} ES3 FS line 1", "#version 300 es", es3.fragmentSource.lineSequence().first())
            assertEquals("${id.name} ES2 VS line 1", "#version 100", es2.vertexSource.lineSequence().first())
            assertEquals("${id.name} ES2 FS line 1", "#version 100", es2.fragmentSource.lineSequence().first())

            // ES 3.0 dialect checks: no ES 2.0 keywords or legacy built-ins.
            assertFalse("${id.name} ES3 VS must not use attribute", es3.vertexSource.contains("attribute "))
            assertFalse("${id.name} ES3 VS must not use varying", es3.vertexSource.contains("varying "))
            assertFalse("${id.name} ES3 FS must not use varying", es3.fragmentSource.contains("varying "))
            assertFalse("${id.name} ES3 FS must not use gl_FragColor", es3.fragmentSource.contains("gl_FragColor"))
            assertFalse("${id.name} ES3 FS must not use texture2D(", es3.fragmentSource.contains("texture2D("))
            assertTrue("${id.name} ES3 VS must declare in attributes", es3.vertexSource.contains("in vec"))
            assertTrue("${id.name} ES3 FS must assign fragColor", es3.fragmentSource.contains("fragColor ="))

            // ES 2.0 dialect and fallback isolation checks: no ES 3.0 UBOs, derivatives, shadow maps, or texture(.
            assertTrue("${id.name} ES2 VS must declare attribute", es2.vertexSource.contains("attribute "))
            assertFalse("${id.name} ES2 FS must not declare out vec4 fragColor", es2.fragmentSource.contains("out vec4 fragColor"))
            val combinedEs2 = es2.vertexSource + "\n" + es2.fragmentSource
            assertFalse("${id.name} ES2 must not use FrameUniforms", combinedEs2.contains("FrameUniforms"))
            assertFalse("${id.name} ES2 must not use BoneUniforms", combinedEs2.contains("BoneUniforms"))
            assertFalse("${id.name} ES2 must not use dFdx(", combinedEs2.contains("dFdx("))
            assertFalse("${id.name} ES2 must not use uShadowMap", combinedEs2.contains("uShadowMap"))
            assertFalse("${id.name} ES2 must not use ES3 texture(", combinedEs2.contains("texture("))
        }

        // Rigged shaders must preserve ES3 (56) vs ES2 (24) bone budgets.
        for (riggedId in listOf(GlesShaderProgramId.RIGGED_MESH, GlesShaderProgramId.SHADOW_RIGGED)) {
            val es3Vs = GlesShaderCatalog.shaderPair(riggedId, useEs3 = true).vertexSource
            val es2Vs = GlesShaderCatalog.shaderPair(riggedId, useEs3 = false).vertexSource
            assertTrue("${riggedId.name} ES3 must size uBones to MAX_GPU_BONES_ES3", es3Vs.contains("uBones[${GlesShaderCatalog.MAX_GPU_BONES_ES3}]"))
            assertTrue("${riggedId.name} ES3 must wrap uBones in BoneUniforms", es3Vs.contains("BoneUniforms"))
            assertTrue("${riggedId.name} ES2 must size uBones to MAX_GPU_BONES_ES2", es2Vs.contains("uBones[${GlesShaderCatalog.MAX_GPU_BONES_ES2}]"))
        }

        // Preserve intentional ES3 vs ES2 visual/math divergences.
        val skyEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.SKY, useEs3 = true).fragmentSource
        val skyEs2 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.SKY, useEs3 = false).fragmentSource
        assertTrue("SKY ES3 must include hash21 star field", skyEs3.contains("hash21("))
        assertFalse("SKY ES2 must omit hash21 star field", skyEs2.contains("hash21("))

        val terrainEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = true).fragmentSource
        val terrainEs2 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = false).fragmentSource
        assertTrue("TERRAIN ES3 must include hemispherical ambient modulation", terrainEs3.contains("mix(0.78, 1.12, hemi)"))
        assertFalse("TERRAIN ES2 must omit hemispherical ambient modulation", terrainEs2.contains("mix(0.78, 1.12, hemi)"))

        val waterEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.WATER, useEs3 = true).fragmentSource
        val waterEs2 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.WATER, useEs3 = false).fragmentSource
        assertTrue("WATER ES3 must use 96.0 specular power", waterEs3.contains("96.0) * 0.95"))
        assertTrue("WATER ES2 must use 64.0 specular power", waterEs2.contains("64.0) * 0.85"))
    }

    @Test
    fun litGlesShadersUseInverseTransposeNormalsOnBothEsVersions() {
        for (program in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            for (useEs3 in listOf(true, false)) {
                val source = GlesShaderCatalog.shaderPair(program, useEs3).vertexSource
                assertTrue(source.contains("cross(y, z) * normal.x"))
                assertTrue(source.contains("transformNormal(uModel"))
                assertFalse(source.contains("mat3(uModel) *"))
            }
        }
    }

    @Test
    fun drawListPlannerSortsOpaqueFrontToBackAndTransparentBackToFront() {
        val identity = FloatArray(16)
        val items =
            listOf(
                GlesDrawItem(
                    localId = 1,
                    mesh = "opaque_far",
                    modelMatrix = identity,
                    textureGlId = 2,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    isTransparent = false,
                    distSq = 100f,
                ),
                GlesDrawItem(
                    localId = 2,
                    mesh = "opaque_near",
                    modelMatrix = identity,
                    textureGlId = 1,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    isTransparent = false,
                    distSq = 4f,
                ),
                GlesDrawItem(
                    localId = 3,
                    mesh = "alpha_near",
                    modelMatrix = identity,
                    textureGlId = 3,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 0.5f,
                    isTransparent = true,
                    distSq = 9f,
                ),
                GlesDrawItem(
                    localId = 4,
                    mesh = "alpha_far",
                    modelMatrix = identity,
                    textureGlId = 4,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 0.5f,
                    isTransparent = true,
                    distSq = 64f,
                ),
                GlesDrawItem(
                    localId = 5,
                    mesh = "rigged_mid",
                    modelMatrix = identity,
                    textureGlId = 5,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    isTransparent = false,
                    isRigged = true,
                    distSq = 25f,
                ),
            )

        val buckets = GlesDrawListPlanner.planDrawLists(items)
        assertEquals(listOf("opaque_near", "opaque_far", "rigged_mid"), buckets.opaque.map { it.mesh })
        assertEquals(listOf("alpha_far", "alpha_near"), buckets.transparent.map { it.mesh })
    }

    @Test
    fun lightSelectorCapsAtMaxPointLightsAndFiltersInactiveLights() {
        val eye = Vec3(100f, 100f, 25f)
        val candidates =
            (1..12).map { i ->
                GlesLightUniform(
                    x = 100f + i * 2f,
                    y = 100f,
                    z = 25f,
                    radius = 10f,
                    r = 1f,
                    g = 0.9f,
                    b = 0.8f,
                    intensity = 1f,
                )
            } +
                listOf(
                    GlesLightUniform(100f, 100f, 25f, radius = 0f, r = 1f, g = 1f, b = 1f, intensity = 1f),
                    GlesLightUniform(100f, 100f, 25f, radius = 10f, r = 1f, g = 1f, b = 1f, intensity = 0f),
                )

        val selected = GlesDrawListPlanner.selectNearestLights(candidates, eye)
        assertEquals(GlesShaderCatalog.MAX_POINT_LIGHTS, selected.size)
        assertEquals(102f, selected.first().x, 0.001f)
        assertEquals(116f, selected.last().x, 0.001f)
    }

    @Test
    fun uiAndSettingsWireSelectableOpenGlEsEngineCleanly() {
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val graphics = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt")

        val probe = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/RenderBackendProbe.kt")

        assertTrue(
            "WorldScreen must instantiate engines via RenderBackendProbe",
            worldScreen.contains("RenderBackendProbe.createEngineWithFallback("),
        )
        assertTrue(
            "RenderBackendProbe must construct GlesWorldRenderer on OpenGL ES",
            probe.contains("GlesWorldRenderer("),
        )
        assertTrue("RenderBackendProbe must construct WorldRenderer on Filament", probe.contains("WorldRenderer("))
        assertTrue(
            "WorldScreen must hold renderer as WorldRenderEngine",
            worldScreen.contains("val renderer: WorldRenderEngine"),
        )
        assertFalse(
            "Root must not tear down WorldScreen via key(renderEngineBackend)",
            root.contains("key(renderEngineBackend)"),
        )
        assertTrue(
            "WorldScreen must key inner AndroidView on renderEngineBackend and filamentGraphicsApi",
            worldScreen.contains("key(renderEngineBackend, filamentGraphicsApi)"),
        )
        assertTrue(
            "WorldScreen must transfer camera and HUD state on engine swap",
            worldScreen.contains("engine.cameraRig.copyFrom(previous.cameraRig)") &&
                worldScreen.contains("engine.restoreHudLayout("),
        )
        assertTrue(
            "GraphicsSettingsSection must expose RenderEngineBackend radio selector",
            graphics.contains("settings_render_engine_"),
        )
        assertTrue(
            "GraphicsSettingsSection must use ThemedRadioRow for engine options",
            graphics.contains("ThemedRadioRow("),
        )
        assertFalse("GraphicsSettingsSection must not hardcode Color(0x literals", graphics.contains("Color(0x"))
    }

    @Test
    fun riggedMeshShadersStayWithinEs3UniformBudgetAndWireBomParity() {
        // uBones[N] (4*N) + uViewProj (4) + uModel (4) + uUvTransform (1) + uUvRot (1) <= 256 ES 3.0 minimum.
        val es3VertexUniformVectors = GlesShaderCatalog.MAX_GPU_BONES_ES3 * 4 + 10
        assertTrue(
            "ES3 RIGGED_MESH vertex uniform count ($es3VertexUniformVectors) must stay <= 256",
            es3VertexUniformVectors <= 256,
        )

        for (useEs3 in listOf(true, false)) {
            val rigged = GlesShaderCatalog.shaderPair(GlesShaderProgramId.RIGGED_MESH, useEs3 = useEs3)
            val label = if (useEs3) "ES3" else "ES2"
            assertTrue(
                "$label RIGGED_MESH must round joint indices with + 0.5",
                rigged.vertexSource.contains("aJoints.x + 0.5"),
            )
            assertTrue(
                "$label RIGGED_MESH must enforce affine w = 1.0 before uModel",
                rigged.vertexSource.contains("uModel * vec4(skinnedPos, 1.0)"),
            )
            assertTrue(
                "$label RIGGED_MESH must guard normal normalization against zero length",
                rigged.vertexSource.contains("transformedLength > 1e-5"),
            )
        }

        val shaderLib = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesShaderLibrary.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue("GlesProgram.uniform must fall back to array [0] lookup", shaderLib.contains("\"\$name[0]\""))
        assertTrue(
            "GlesWorldRenderer must require all faces rigged for GPU skinning",
            glesRenderer.contains("decoded.faces.all { it.isRigged }"),
        )
        assertTrue(
            "GlesWorldRenderer must map classic avatar body faces via FACE_TO_BAKED_SLOT",
            glesRenderer.contains("AvatarBodyMesh.FACE_TO_BAKED_SLOT"),
        )
        assertTrue(
            "GlesWorldRenderer must resolve BoM textures via AvatarAppearanceResolver",
            glesRenderer.contains("AvatarAppearanceResolver.resolveTexture("),
        )
        assertTrue(
            "GlesWorldRenderer must apply shared transparent-face hiding",
            glesRenderer.contains("WorldRenderOptimization.shouldHideTransparentFace("),
        )
    }

    private fun readCanonicalMat(name: String): String {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates =
            listOfNotNull(
                prop?.let { java.io.File(it, name) },
                java.io.File("materials/$name"),
                java.io.File("../materials/$name"),
            )
        val file =
            candidates.firstOrNull { it.isFile }
                ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun auroraMaterialsAndControlsHaveBackendParityContracts() {
        val auroraMat = MatFileParser.parse(readCanonicalMat("aurora_sky.mat"))
        assertEquals("aurora_sky", auroraMat.name)
        assertEquals("unlit", auroraMat.shadingModel)
        assertEquals("add", auroraMat.blending)
        assertEquals(listOf("direction"), auroraMat.variables)
        assertTrue(auroraMat.parameters.any { it.name == "uAuroraStrength" })

        val godRaysMat = MatFileParser.parse(readCanonicalMat("god_rays.mat"))
        assertEquals("god_rays", godRaysMat.name)
        assertEquals("unlit", godRaysMat.shadingModel)
        assertEquals("add", godRaysMat.blending)
        assertEquals(listOf("uv0"), godRaysMat.requires)
        assertTrue(godRaysMat.parameters.any { it.name == "uRayStrength" })

        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val graphics = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt")
        val phototools = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PhototoolsDrawer.kt")
        val filamentRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")

        assertTrue("WorldScreen must expose quick Hover chip", worldScreen.contains("world_hover_chip"))
        assertTrue(
            "WorldScreen must sync auroraSettings",
            worldScreen.contains("renderer.auroraSettings = auroraSettings"),
        )
        assertTrue(
            "GraphicsSettingsSection must toggle progressive avatar streaming",
            graphics.contains("settings_progressive_avatar_toggle"),
        )
        assertTrue("GraphicsSettingsSection must toggle god rays", graphics.contains("settings_god_rays_toggle"))
        assertTrue(
            "PhototoolsDrawer must expose Force Sky Aurora Preview",
            phototools.contains("phototools_aurora_preview"),
        )
        assertTrue(
            "Filament WorldRenderer must evaluate AuroraAtmosphere",
            filamentRenderer.contains("AuroraAtmosphere.evaluate("),
        )
        assertTrue(
            "GLES GlesWorldRenderer must evaluate AuroraAtmosphere",
            glesRenderer.contains("AuroraAtmosphere.evaluate("),
        )
    }

    @Test
    fun riggedMeshSupportsFullbrightAndSharedPoolKeysCompactedBoneLimits() {
        assertEquals(56, GlesShaderCatalog.MAX_GPU_BONES_ES3)
        for (useEs3 in listOf(true, false)) {
            val rigged = GlesShaderCatalog.shaderPair(GlesShaderProgramId.RIGGED_MESH, useEs3 = useEs3)
            val label = if (useEs3) "ES3" else "ES2"
            assertTrue(
                "$label RIGGED_MESH fragment shader must declare uFullbright",
                rigged.fragmentSource.contains("uniform float uFullbright;"),
            )
            assertTrue(
                "$label RIGGED_MESH fragment shader must blend lit vs fullbright",
                rigged.fragmentSource.contains("mix(shaded, base.rgb, clamp(uFullbright, 0.0, 1.0))"),
            )
        }
        assertTrue(
            "RIGGED_MESH requiredUniforms must include uFullbright",
            "uFullbright" in GlesShaderCatalog.requiredUniforms(GlesShaderProgramId.RIGGED_MESH),
        )

        val assetId = java.util.UUID.randomUUID()
        val keyFilament =
            app.linkpoint.viewer.world.shared.SharedGeometryKey.RiggedMesh(
                assetId,
                "high_lod",
                63,
                maxBonesLimit = 255,
            )
        val keyEs3 =
            app.linkpoint.viewer.world.shared.SharedGeometryKey.RiggedMesh(
                assetId,
                "high_lod",
                31,
                maxBonesLimit = 56,
            )
        val keyEs2 =
            app.linkpoint.viewer.world.shared.SharedGeometryKey.RiggedMesh(
                assetId,
                "high_lod",
                19,
                maxBonesLimit = 24,
            )
        assertFalse(keyFilament == keyEs3)
        assertFalse(keyEs3 == keyEs2)
    }

    @Test
    fun glesEs3ShadersImplementGltfPbrAndPcfShadowsWithGracefulEs2Fallback() {
        for (program in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            val es3Fs = GlesShaderCatalog.shaderPair(program, useEs3 = true).fragmentSource
            val es2Fs = GlesShaderCatalog.shaderPair(program, useEs3 = false).fragmentSource

            assertTrue(
                "${program.name} ES3 must compute derivative cotangent frame",
                es3Fs.contains("cotangentFrame(") && es3Fs.contains("dFdx(") && es3Fs.contains("dFdy("),
            )
            assertTrue("${program.name} ES3 must support KHR_texture_transform", es3Fs.contains("khrUv("))
            assertTrue(
                "${program.name} ES3 khrUv must use glTF KHR_texture_transform rotation sign",
                es3Fs.contains("return vec2(kuv.x * rot.x + kuv.y * rot.y, -kuv.x * rot.y + kuv.y * rot.x) + xform.xy;"),
            )
            assertTrue(
                "${program.name} ES3 must sample PBR normal/ORM/emissive maps",
                es3Fs.contains("uNormalMap") && es3Fs.contains("uMetallicRoughnessMap") &&
                    es3Fs.contains("uEmissiveMap"),
            )
            assertTrue(
                "${program.name} ES3 must flip normals for double-sided back faces",
                es3Fs.contains("gl_FrontFacing"),
            )
            assertTrue(
                "${program.name} ES3 must sample directional PCF shadow map",
                es3Fs.contains("sampleShadowPcf(") && es3Fs.contains("uShadowMap"),
            )

            assertTrue("${program.name} ES2 fallback must support uEmissiveFactor", es2Fs.contains("uEmissiveFactor"))
            assertFalse("${program.name} ES2 fallback must not use dFdx derivatives", es2Fs.contains("dFdx("))
            assertFalse("${program.name} ES2 fallback must not bind ES3 shadow map", es2Fs.contains("uShadowMap"))
        }

        val terrainEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = true).fragmentSource
        val terrainEs2 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = false).fragmentSource
        assertTrue(
            "TERRAIN ES3 must sample directional PCF shadow map",
            terrainEs3.contains("sampleShadowPcf(") && terrainEs3.contains("uShadowMap"),
        )
        assertFalse("TERRAIN ES2 fallback must not bind ES3 shadow map", terrainEs2.contains("uShadowMap"))

        val shadowDepthEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.SHADOW_DEPTH, useEs3 = true).vertexSource
        val shadowRiggedEs3 =
            GlesShaderCatalog
                .shaderPair(
                    GlesShaderProgramId.SHADOW_RIGGED,
                    useEs3 = true,
                ).vertexSource
        assertTrue(
            "SHADOW_DEPTH must project with uLightViewProj * (uModel * ...)",
            shadowDepthEs3.contains("uLightViewProj * (uModel *"),
        )
        assertTrue(
            "SHADOW_RIGGED must skin joints before uLightViewProj",
            shadowRiggedEs3.contains("aJoints.x + 0.5") && shadowRiggedEs3.contains("uLightViewProj * (uModel *"),
        )
    }

    @Test
    fun glesPbrAndShadowPipelineContractsAreWiredEndToEnd() {
        val probe = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/RenderBackendProbe.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val envPasses = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesEnvironmentPasses.kt")
        val diagnostics = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesSceneDiagnostics.kt")
        val graphics = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt")

        assertTrue(
            "RenderBackendProbe must pass materialFetcher to GlesWorldRenderer",
            probe.contains("materialFetcher = materialFetcher"),
        )
        assertTrue(
            "GlesWorldRenderer must resolve glTF 2.0 PBR materials via ResolvedPbr.resolve",
            glesRenderer.contains("ResolvedPbr.resolve("),
        )
        assertTrue(
            "GlesWorldRenderer must preload PBR materials in predictive preload",
            glesRenderer.contains("peekMaterial = { id -> materialFetcher?.peek(id) }"),
        )
        assertTrue(
            "GlesWorldRenderer must render directional sun shadow map before scene pass",
            glesRenderer.contains("env.renderSunShadowMap("),
        )
        assertTrue(
            "GlesWorldRenderer must toggle face culling for doubleSided materials",
            glesRenderer.contains("!item.doubleSided"),
        )
        assertTrue(
            "GlesEnvironmentPasses must gate shadow pass on sunShadowsEnabled and batterySaverEnabled",
            envPasses.contains("sunShadowsEnabled(shadowDetail)") && envPasses.contains("batterySaverEnabled"),
        )
        assertTrue("GlesEnvironmentPasses must size shadow map via blurHappySize", envPasses.contains("blurHappySize("))
        assertTrue(
            "GlesSceneDiagnostics must report resolved pbrAlphaMode",
            diagnostics.contains("pbrAlphaMode = d.appliedPbrAlphaMode.getOrNull(i)"),
        )
        assertTrue(
            "GraphicsSettingsSection must expose OpenGL ES lighting status pill",
            graphics.contains("settings_lighting_gles_status"),
        )
    }

    @Test
    fun shadowBackendCapabilityGatesOptionsPerActiveEngine() {
        val filament =
            resolveShadowBackendCapability(
                RenderBackendStatus(
                    requestedBackend = RenderEngineBackend.FILAMENT,
                    activeBackend = RenderEngineBackend.FILAMENT,
                    detectedGlesMajor = 3,
                    detectedGlesMinor = 2,
                ),
            )
        assertFalse(filament.isGlesActive)
        assertFalse(filament.isGles2Only)
        assertTrue(filament.sunMoonEnabled)
        assertTrue(filament.projectorsEnabled)
        assertEquals(null, filament.sunMoonBadge)
        assertEquals(null, filament.projectorsBadge)
        assertEquals(null, filament.statusLine)
        assertEquals(2, filament.effectiveSelectedDetail(2))

        val gles3 =
            resolveShadowBackendCapability(
                RenderBackendStatus(
                    requestedBackend = RenderEngineBackend.OPENGL_ES,
                    activeBackend = RenderEngineBackend.OPENGL_ES,
                    detectedGlesMajor = 3,
                    detectedGlesMinor = 2,
                ),
            )
        assertTrue(gles3.isGlesActive)
        assertFalse(gles3.isGles2Only)
        assertTrue(gles3.sunMoonEnabled)
        assertFalse(gles3.projectorsEnabled)
        assertEquals(null, gles3.sunMoonBadge)
        assertEquals("Filament only", gles3.projectorsBadge)
        assertTrue(gles3.statusLine?.contains("OpenGL ES 3.2") == true)
        assertTrue(gles3.statusLine?.contains("glTF 2.0 PBR active") == true)
        assertEquals(1, gles3.effectiveSelectedDetail(2))
        assertEquals(0, gles3.effectiveSelectedDetail(0))

        val gles2 =
            resolveShadowBackendCapability(
                RenderBackendStatus(
                    requestedBackend = RenderEngineBackend.OPENGL_ES,
                    activeBackend = RenderEngineBackend.OPENGL_ES,
                    detectedGlesMajor = 2,
                    detectedGlesMinor = 0,
                ),
            )
        assertTrue(gles2.isGlesActive)
        assertTrue(gles2.isGles2Only)
        assertFalse(gles2.sunMoonEnabled)
        assertFalse(gles2.projectorsEnabled)
        assertEquals("ES 3.0+", gles2.sunMoonBadge)
        assertEquals("Filament only", gles2.projectorsBadge)
        assertTrue(gles2.statusLine?.contains("OpenGL ES 2.0") == true)
        assertEquals(0, gles2.effectiveSelectedDetail(2))
        assertEquals(0, gles2.effectiveSelectedDetail(1))
    }

    @Test
    fun shaderCatalogAppliesSelectiveHighpQualifiersWithEs2GuardAndMediumpDefault() {
        for (id in GlesShaderProgramId.entries) {
            val es3Fs = GlesShaderCatalog.shaderPair(id, useEs3 = true).fragmentSource
            val es2Fs = GlesShaderCatalog.shaderPair(id, useEs3 = false).fragmentSource

            // Default fragment precision remains mediump on both ES 3.0 and ES 2.0.
            assertTrue("${id.name} ES3 FS must default to precision mediump float", es3Fs.contains("precision mediump float;"))
            assertFalse("${id.name} ES3 FS must not set global precision highp float", es3Fs.contains("precision highp float;"))
            assertTrue("${id.name} ES2 FS must default to precision mediump float", es2Fs.contains("precision mediump float;"))
            assertFalse("${id.name} ES2 FS must not set global precision highp float", es2Fs.contains("precision highp float;"))

            // ES 2.0 fragment shaders must never emit bare highp outside the GL_FRAGMENT_PRECISION_HIGH guard.
            val bareHighpLines =
                es2Fs
                    .lineSequence()
                    .filter { line ->
                        line.contains("highp") && line.trim() != "#define HIGHP highp"
                    }.toList()
            assertTrue(
                "${id.name} ES2 FS must not emit unguarded highp: $bareHighpLines",
                bareHighpLines.isEmpty(),
            )
            if (es2Fs.contains("HIGHP")) {
                assertTrue(
                    "${id.name} ES2 FS must guard HIGHP with GL_FRAGMENT_PRECISION_HIGH",
                    es2Fs.contains("#ifdef GL_FRAGMENT_PRECISION_HIGH") &&
                        es2Fs.contains("#define HIGHP highp") &&
                        es2Fs.contains("#define HIGHP mediump"),
                )
            }
        }

        // Depth sampling and linearization in POST_BLOOM.
        for (useEs3 in listOf(true, false)) {
            val q = if (useEs3) "highp" else "HIGHP"
            val label = if (useEs3) "ES3" else "ES2"
            val postFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.POST_BLOOM, useEs3 = useEs3).fragmentSource
            assertTrue("$label POST_BLOOM must qualify uDepthTex", postFs.contains("uniform $q sampler2D uDepthTex;"))
            assertTrue("$label POST_BLOOM must qualify uCameraNearFar", postFs.contains("uniform $q vec2 uCameraNearFar;"))
            assertTrue(
                "$label POST_BLOOM must qualify uDofFocusDistance",
                postFs.contains("uniform $q float uDofFocusDistance;"),
            )
            assertTrue(
                "$label POST_BLOOM must qualify linearizeDepth",
                postFs.contains("$q float linearizeDepth($q float rawDepth)"),
            )
            assertTrue(
                "$label POST_BLOOM must qualify computeCoc depth intermediates",
                postFs.contains("$q float rawDepth =") &&
                    postFs.contains("$q float linearD = linearizeDepth(rawDepth);") &&
                    postFs.contains("$q float distDelta = abs(linearD - uDofFocusDistance);"),
            )
            assertTrue(
                "$label POST_BLOOM color grading must remain default mediump",
                postFs.contains("vec3 applyCinematicGrade(vec3 hdr)"),
            )
        }

        // World-space coordinates, FrameUniforms, tangent-frame derivatives, and shadow PCF in lit shaders.
        assertEquals(108, GlesShaderCatalog.FRAME_UBO_FLOATS)
        for (program in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            val es3Fs = GlesShaderCatalog.shaderPair(program, useEs3 = true).fragmentSource
            val es2Fs = GlesShaderCatalog.shaderPair(program, useEs3 = false).fragmentSource

            assertTrue("${program.name} ES3 must qualify vWorldPos", es3Fs.contains("in highp vec3 vWorldPos;"))
            assertTrue(
                "${program.name} ES3 FrameUniforms must qualify world-space fields",
                es3Fs.contains("highp mat4 uViewProj;") &&
                    es3Fs.contains("highp vec4 uCameraPosCount;") &&
                    es3Fs.contains("highp vec4 uLightPosRange[${GlesShaderCatalog.MAX_POINT_LIGHTS}];"),
            )
            assertTrue(
                "${program.name} ES3 cotangentFrame must evaluate inputs and derivatives in highp",
                es3Fs.contains("mat3 cotangentFrame(vec3 N, highp vec3 p, highp vec2 uv)") &&
                    es3Fs.contains("highp vec3 dp1 = dFdx(p);") &&
                    es3Fs.contains("highp vec3 dp2 = dFdy(p);") &&
                    es3Fs.contains("highp vec2 duv1 = dFdx(uv);") &&
                    es3Fs.contains("highp vec2 duv2 = dFdy(uv);") &&
                    es3Fs.contains("highp float invmax = inversesqrt("),
            )
            assertTrue(
                "${program.name} ES3 shadows must qualify uniforms and sampleShadowPcf in highp",
                es3Fs.contains("uniform highp sampler2D uShadowMap;") &&
                    es3Fs.contains("uniform highp mat4 uLightViewProj;") &&
                    es3Fs.contains("uniform highp vec4 uShadowParams;") &&
                    es3Fs.contains("float sampleShadowPcf(highp vec3 worldPos, float ndl)") &&
                    es3Fs.contains("highp vec4 lightClip = uLightViewProj * vec4(worldPos, 1.0);") &&
                    es3Fs.contains("highp vec3 proj =") &&
                    es3Fs.contains("highp float bias ="),
            )
            assertTrue(
                "${program.name} ES3 PBR BRDF must remain default mediump",
                es3Fs.contains("vec3 evalPbrLight(vec3 N, vec3 V, vec3 L, vec3 radiance, vec3 albedo, float metallic, float roughness)"),
            )

            assertTrue("${program.name} ES2 must qualify vWorldPos", es2Fs.contains("varying HIGHP vec3 vWorldPos;"))
            assertTrue("${program.name} ES2 must qualify uCameraPos", es2Fs.contains("uniform HIGHP vec3 uCameraPos;"))
            assertTrue(
                "${program.name} ES2 must qualify uLightPosRange",
                es2Fs.contains("uniform HIGHP vec4 uLightPosRange[${GlesShaderCatalog.MAX_POINT_LIGHTS}];"),
            )
        }

        // TERRAIN world-space coordinates and ES 3.0 shadows.
        for (useEs3 in listOf(true, false)) {
            val q = if (useEs3) "highp" else "HIGHP"
            val vIn = if (useEs3) "in" else "varying"
            val label = if (useEs3) "ES3" else "ES2"
            val terrainFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = useEs3).fragmentSource
            assertTrue("$label TERRAIN must qualify vWorldPos", terrainFs.contains("$vIn $q vec3 vWorldPos;"))
            assertTrue("$label TERRAIN must qualify uCameraPos", terrainFs.contains("uniform $q vec3 uCameraPos;"))
            if (useEs3) {
                assertTrue(
                    "ES3 TERRAIN must qualify shadow uniforms and sampleShadowPcf in highp",
                    terrainFs.contains("uniform highp mat4 uLightViewProj;") &&
                        terrainFs.contains("uniform highp sampler2D uShadowMap;") &&
                        terrainFs.contains("uniform highp vec4 uShadowParams;") &&
                        terrainFs.contains("float sampleShadowPcf(highp vec3 worldPos, float ndl)"),
                )
            }
        }

        // PRIM_UNLIT and WEATHER_PRECIP world-space coordinates.
        for (useEs3 in listOf(true, false)) {
            val q = if (useEs3) "highp" else "HIGHP"
            val vIn = if (useEs3) "in" else "varying"
            val label = if (useEs3) "ES3" else "ES2"

            val unlitFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PRIM_UNLIT, useEs3 = useEs3).fragmentSource
            assertTrue("$label PRIM_UNLIT must qualify vWorldPos", unlitFs.contains("$vIn $q vec3 vWorldPos;"))
            if (useEs3) {
                assertTrue("ES3 PRIM_UNLIT FrameUniforms must qualify uCameraPosCount", unlitFs.contains("highp vec4 uCameraPosCount;"))
            } else {
                assertTrue("ES2 PRIM_UNLIT must qualify uCameraPos", unlitFs.contains("uniform HIGHP vec3 uCameraPos;"))
            }

            val precipFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.WEATHER_PRECIP, useEs3 = useEs3).fragmentSource
            assertTrue("$label WEATHER_PRECIP must qualify vWorldPos", precipFs.contains("$vIn $q vec3 vWorldPos;"))
            assertTrue("$label WEATHER_PRECIP must qualify uCameraPos", precipFs.contains("uniform $q vec3 uCameraPos;"))
        }

        // Time-driven shaders: WATER, SKY, and GOD_RAYS.
        for (useEs3 in listOf(true, false)) {
            val q = if (useEs3) "highp" else "HIGHP"
            val vIn = if (useEs3) "in" else "varying"
            val label = if (useEs3) "ES3" else "ES2"

            val waterFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.WATER, useEs3 = useEs3).fragmentSource
            assertTrue("$label WATER must qualify vWorldPos", waterFs.contains("$vIn $q vec3 vWorldPos;"))
            assertTrue("$label WATER must qualify uCameraPos", waterFs.contains("uniform $q vec3 uCameraPos;"))
            assertTrue("$label WATER must qualify uTime", waterFs.contains("uniform $q float uTime;"))
            assertTrue(
                "$label WATER must qualify wave coordinates",
                waterFs.contains("$q vec2 p = vWorldPos.xy * 0.085;") &&
                    waterFs.contains("$q vec2 uv1 =") &&
                    waterFs.contains("$q vec2 uv2 ="),
            )

            val skyFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.SKY, useEs3 = useEs3).fragmentSource
            assertTrue("$label SKY must qualify uTime", skyFs.contains("uniform $q float uTime;"))
            assertTrue("$label SKY must qualify cloud UV phase", skyFs.contains("$q vec2 cuv ="))

            val godRaysFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.GOD_RAYS, useEs3 = useEs3).fragmentSource
            assertTrue("$label GOD_RAYS must qualify uTime", godRaysFs.contains("uniform $q float uTime;"))
            assertTrue(
                "$label GOD_RAYS must qualify shaft phase coordinates",
                godRaysFs.contains("$q float phase1 =") &&
                    godRaysFs.contains("$q float phase2 =") &&
                    godRaysFs.contains("$q float phase3 ="),
            )
        }
    }

    @Test
    fun shaderTimeWrappingBoundsGpuUniformsWithoutAlteringMonotonicElapsedSeconds() {
        assertEquals(3600f, SHADER_TIME_WRAP_SECONDS, 0f)
        assertEquals(0f, wrapGlesShaderTime(0f), 1e-5f)
        assertEquals(123.5f, wrapGlesShaderTime(123.5f), 1e-5f)
        assertEquals(0f, wrapGlesShaderTime(3600f), 1e-5f)
        assertEquals(42.25f, wrapGlesShaderTime(3600f * 10f + 42.25f), 1e-3f)
        assertEquals(3599f, wrapGlesShaderTime(-1f), 1e-5f)
        assertEquals(0f, wrapGlesShaderTime(Float.NaN), 0f)
        assertEquals(0f, wrapGlesShaderTime(Float.POSITIVE_INFINITY), 0f)

        val rendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue(
            "GlesWorldRenderer must keep monotonic elapsedSeconds accumulation",
            rendererSrc.contains("elapsedSeconds += dt"),
        )
        assertTrue(
            "GlesWorldRenderer must keep monotonic elapsedSeconds for flexi-prim deformation",
            rendererSrc.contains("flex.deformFace(baseFlex[i], elapsedSeconds)"),
        )
        assertTrue(
            "GlesWorldRenderer must wrap elapsedSeconds for shader time uploads",
            rendererSrc.contains("val shaderTimeSeconds = wrapGlesShaderTime(elapsedSeconds)"),
        )
        assertTrue(
            "GlesWorldRenderer must pass bounded shaderTimeSeconds to sky, water, weather, and god rays",
            rendererSrc.contains("timeSeconds = shaderTimeSeconds") &&
                rendererSrc.contains("post?.drawGodRays(lib[GlesShaderProgramId.GOD_RAYS], aurora, shaderTimeSeconds, vpAspect)"),
        )
    }
}
