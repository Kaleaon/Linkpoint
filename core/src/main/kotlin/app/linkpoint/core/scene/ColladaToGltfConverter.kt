package app.linkpoint.core.scene

import app.linkpoint.core.diagnostics.MeshAssetDiagnosticReport
import app.linkpoint.core.diagnostics.MeshAssetDiagnostics
import app.linkpoint.core.diagnostics.MeshAssetSourceKind
import app.linkpoint.core.util.XmlSupport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Options controlling how Collada (`.dae`) geometry is normalized during conversion to glTF 2.0.
 */
data class ColladaToGltfOptions(
    /**
     * When true, converts `Z_UP` (Second Life / Blender Collada) or `X_UP` geometry into glTF 2.0's
     * canonical right-handed `Y_UP` coordinate system (`(x, y, z) -> (x, z, -y)` for `Z_UP`).
     */
    val convertToYUp: Boolean = true,
    /** When true, applies the Collada `<asset><unit meter="..."/>` scale factor so coordinates are in meters. */
    val applyUnitScale: Boolean = true,
)

/** Simple PBR material extracted from Collada `<library_effects>` / `<library_materials>`. */
data class ColladaMaterialInfo(
    val id: String,
    val name: String,
    val baseColorFactor: FloatArray = floatArrayOf(1f, 1f, 1f, 1f),
    val metallicFactor: Float = 0f,
    val roughnessFactor: Float = 0.85f,
    val emissiveFactor: FloatArray = floatArrayOf(0f, 0f, 0f),
)

/**
 * Full result of converting a Collada (`.dae`) document into a spec-compliant glTF 2.0 binary (`.glb`)
 * plus inspectable JSON manifest, pre-flight 3D mesh diagnostics, and decoded [MeshUploadEncoder.ParsedModel].
 */
data class ColladaConversionResult(
    val modelName: String,
    val sourceUpAxis: String,
    val unitMeterScale: Float,
    val authoringTool: String,
    val convertedToYUp: Boolean,
    val appliedUnitScale: Boolean,
    val materials: List<ColladaMaterialInfo>,
    val gltfJson: String,
    val glbBytes: ByteArray,
    val parsedModel: MeshUploadEncoder.ParsedModel,
    val diagnostics: MeshAssetDiagnosticReport,
    val conversionMs: Long,
) {
    val submeshCount: Int get() = parsedModel.submeshes.size
    val totalVertices: Int get() = parsedModel.totalVertices
    val totalTriangles: Int get() = parsedModel.totalTriangles
}

/**
 * Pure-Kotlin Collada 1.4/1.5 (`.dae`) to glTF 2.0 Binary (`.glb`) converter.
 *
 * Parses `<asset>`, `<library_materials>`, `<library_effects>`, and `<library_geometries>`
 * (`<triangles>` and `<polylist>`), applies optional axis/unit normalization, packs 4-byte-aligned
 * `POSITION`, `NORMAL`, `TEXCOORD_0`, and index accessors into a valid `.glb` container, and runs
 * [MeshAssetDiagnostics] so callers can surface reversed normals or inverted UVs prior to grid upload.
 */
object ColladaToGltfConverter {

    private const val GLB_MAGIC = 0x46546C67 // "glTF"
    private const val GLB_VERSION = 2
    private const val CHUNK_JSON = 0x4E4F534A // "JSON"
    private const val CHUNK_BIN = 0x004E4942 // "BIN\0"

    private const val COMPONENT_UNSIGNED_SHORT = 5123
    private const val COMPONENT_UNSIGNED_INT = 5125
    private const val COMPONENT_FLOAT = 5126

    private const val TARGET_ARRAY_BUFFER = 34962
    private const val TARGET_ELEMENT_ARRAY_BUFFER = 34963

    private val prettyJson = Json { prettyPrint = true }

    private data class PrimitiveWithMaterial(
        val submesh: MeshUploadEncoder.SubmeshInput,
        val materialIndex: Int?,
    )

    /**
     * Converts Collada `.dae` XML bytes into a glTF 2.0 `.glb` container and inspectable metadata.
     * Throws [IllegalArgumentException] when the XML is malformed or contains no triangle geometry.
     */
    fun convert(
        daeBytes: ByteArray,
        fileName: String = "mesh.dae",
        options: ColladaToGltfOptions = ColladaToGltfOptions(),
    ): ColladaConversionResult {
        val startedNs = System.nanoTime()
        require(daeBytes.isNotEmpty()) { "Collada (.dae) payload is empty" }

        val doc = ColladaDomParser.parseDocument(daeBytes, wrapErrors = true)

        // 1. Parse <asset> metadata
        val assetEl = doc.getElementsByTagName("asset").item(0) as? Element
        val upAxis = XmlSupport.firstChildByTag(assetEl, "up_axis")?.textContent?.trim()?.uppercase().orEmpty()
            .ifBlank { "Y_UP" }
        val unitMeter = XmlSupport.firstChildByTag(assetEl, "unit")?.getAttribute("meter")?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f } ?: 1f
        val contributorEl = XmlSupport.firstChildByTag(assetEl, "contributor")
        val authoringTool = XmlSupport.firstChildByTag(contributorEl, "authoring_tool")?.textContent?.trim().orEmpty()
            .ifBlank { "Unknown" }

        val scale = if (options.applyUnitScale) unitMeter else 1f
        val rotateZUp = options.convertToYUp && upAxis == "Z_UP"
        val rotateXUp = options.convertToYUp && upAxis == "X_UP"

        // 2. Parse <library_effects> and <library_materials>
        val effectsById = parseEffects(doc.getElementsByTagName("effect"))
        val materials = ArrayList<ColladaMaterialInfo>()
        val materialIndexById = LinkedHashMap<String, Int>()
        val matNodes = doc.getElementsByTagName("material")
        for (i in 0 until matNodes.length) {
            val matEl = matNodes.item(i) as? Element ?: continue
            val matId = matEl.getAttribute("id").ifBlank { continue }
            val matName = matEl.getAttribute("name").ifBlank { matId }
            val instEffect = XmlSupport.firstChildByTag(matEl, "instance_effect")
            val effectId = instEffect?.getAttribute("url")?.removePrefix("#").orEmpty()
            val effectInfo = effectsById[effectId]
            val info = ColladaMaterialInfo(
                id = matId,
                name = matName,
                baseColorFactor = effectInfo?.baseColorFactor ?: floatArrayOf(1f, 1f, 1f, 1f),
                metallicFactor = effectInfo?.metallicFactor ?: 0f,
                roughnessFactor = effectInfo?.roughnessFactor ?: 0.85f,
                emissiveFactor = effectInfo?.emissiveFactor ?: floatArrayOf(0f, 0f, 0f),
            )
            materialIndexById[matId] = materials.size
            if (matName.isNotBlank() && matName !in materialIndexById) {
                materialIndexById[matName] = materials.size
            }
            materials += info
        }

        // Also map material symbol -> target id from <bind_material><instance_material>
        val symbolToMaterialIdx = HashMap<String, Int>()
        val instMats = doc.getElementsByTagName("instance_material")
        for (i in 0 until instMats.length) {
            val im = instMats.item(i) as? Element ?: continue
            val symbol = im.getAttribute("symbol")
            val target = im.getAttribute("target").removePrefix("#")
            val idx = materialIndexById[target]
            if (symbol.isNotBlank() && idx != null) {
                symbolToMaterialIdx[symbol] = idx
            }
        }

        // 3. Parse <library_geometries>
        val primitives = ColladaDomParser.parseGeometries(doc).map { prim ->
            val posArr = transformVec3Array(
                prim.positions,
                scale = scale,
                rotateZUp = rotateZUp,
                rotateXUp = rotateXUp,
            )
            val normArr = if (prim.normals != null) {
                val rotatedNormals = transformVec3Array(
                    prim.normals,
                    scale = 1f,
                    rotateZUp = rotateZUp,
                    rotateXUp = rotateXUp,
                )
                normalizeVec3Array(rotatedNormals, fallback = Vec3(0f, 1f, 0f))
            } else {
                computeSmoothNormals(posArr, prim.indices, fallback = Vec3(0f, 1f, 0f))
            }
            val matIdx = symbolToMaterialIdx[prim.materialSymbol] ?: materialIndexById[prim.materialSymbol]
            PrimitiveWithMaterial(
                submesh = MeshUploadEncoder.SubmeshInput(prim.name, posArr, normArr, prim.uvs, prim.indices),
                materialIndex = matIdx,
            )
        }

        require(primitives.isNotEmpty()) { "Collada file contains no triangulated mesh geometry" }

        val modelName = fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "ColladaMesh" }
        val (gltfJson, glbBytes) = packGlb(modelName, primitives, materials)
        val parsedModel = MeshUploadEncoder.ParsedModel(modelName, primitives.map { it.submesh })

        // Run pre-flight 3D asset diagnostics (reversed normals, inverted UVs, degenerate geometry).
        val diagFaces = primitives.mapIndexed { idx, p ->
            MeshFace(
                faceIndex = idx,
                positions = p.submesh.positions,
                normals = p.submesh.normals,
                uvs = p.submesh.uvs,
                indices = p.submesh.indices,
            )
        }
        val diagnostics = MeshAssetDiagnostics.analyzeAsset(
            assetId = "local:$fileName",
            name = modelName,
            sourceKind = MeshAssetSourceKind.LLMESH,
            lod = "HIGH",
            faces = diagFaces,
        )

        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        return ColladaConversionResult(
            modelName = modelName,
            sourceUpAxis = upAxis,
            unitMeterScale = unitMeter,
            authoringTool = authoringTool,
            convertedToYUp = rotateZUp || rotateXUp,
            appliedUnitScale = options.applyUnitScale && unitMeter != 1f,
            materials = materials,
            gltfJson = gltfJson,
            glbBytes = glbBytes,
            parsedModel = parsedModel,
            diagnostics = diagnostics,
            conversionMs = elapsedMs,
        )
    }

    private data class BufferViewDef(val byteOffset: Int, val byteLength: Int, val target: Int)
    private data class AccessorDef(
        val bufferView: Int,
        val componentType: Int,
        val count: Int,
        val type: String,
        val min: List<Float>? = null,
        val max: List<Float>? = null,
    )

    private fun packGlb(
        modelName: String,
        primitives: List<PrimitiveWithMaterial>,
        materials: List<ColladaMaterialInfo>,
    ): Pair<String, ByteArray> {
        val binOut = ByteArrayOutputStream()
        val bufferViews = ArrayList<BufferViewDef>()
        val accessors = ArrayList<AccessorDef>()

        fun padBinTo4() {
            val rem = binOut.size() % 4
            if (rem != 0) {
                repeat(4 - rem) { binOut.write(0) }
            }
        }

        fun appendFloats(arr: FloatArray, target: Int): Int {
            padBinTo4()
            val offset = binOut.size()
            val bb = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in arr) bb.putFloat(v)
            binOut.write(bb.array())
            val bvIdx = bufferViews.size
            bufferViews += BufferViewDef(offset, arr.size * 4, target)
            return bvIdx
        }

        fun appendIndices(indices: IntArray, maxVert: Int): Pair<Int, Int> {
            padBinTo4()
            val offset = binOut.size()
            return if (maxVert <= 65535) {
                val bb = ByteBuffer.allocate(indices.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in indices) bb.putShort(i.coerceIn(0, 65535).toShort())
                binOut.write(bb.array())
                val bvIdx = bufferViews.size
                bufferViews += BufferViewDef(offset, indices.size * 2, TARGET_ELEMENT_ARRAY_BUFFER)
                bvIdx to COMPONENT_UNSIGNED_SHORT
            } else {
                val bb = ByteBuffer.allocate(indices.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (i in indices) bb.putInt(i.coerceAtLeast(0))
                binOut.write(bb.array())
                val bvIdx = bufferViews.size
                bufferViews += BufferViewDef(offset, indices.size * 4, TARGET_ELEMENT_ARRAY_BUFFER)
                bvIdx to COMPONENT_UNSIGNED_INT
            }
        }

        data class GltfPrimRef(
            val posAccessor: Int,
            val normAccessor: Int,
            val uvAccessor: Int,
            val idxAccessor: Int,
            val materialIdx: Int?,
        )

        val primRefs = ArrayList<GltfPrimRef>(primitives.size)
        for (prim in primitives) {
            val sm = prim.submesh
            val vCount = sm.positions.size / 3
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var maxZ = Float.NEGATIVE_INFINITY
            for (i in 0 until vCount) {
                val x = sm.positions[i * 3]
                val y = sm.positions[i * 3 + 1]
                val z = sm.positions[i * 3 + 2]
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (z < minZ) minZ = z
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
                if (z > maxZ) maxZ = z
            }
            if (!minX.isFinite()) {
                minX = 0f
                minY = 0f
                minZ = 0f
                maxX = 0f
                maxY = 0f
                maxZ = 0f
            }

            val posBv = appendFloats(sm.positions, TARGET_ARRAY_BUFFER)
            val posAcc = accessors.size
            accessors += AccessorDef(
                bufferView = posBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC3",
                min = listOf(minX, minY, minZ),
                max = listOf(maxX, maxY, maxZ),
            )

            val normBv = appendFloats(sm.normals, TARGET_ARRAY_BUFFER)
            val normAcc = accessors.size
            accessors += AccessorDef(
                bufferView = normBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC3",
            )

            val uvBv = appendFloats(sm.uvs, TARGET_ARRAY_BUFFER)
            val uvAcc = accessors.size
            accessors += AccessorDef(
                bufferView = uvBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC2",
            )

            val (idxBv, idxCompType) = appendIndices(sm.indices, (vCount - 1).coerceAtLeast(0))
            val idxAcc = accessors.size
            accessors += AccessorDef(
                bufferView = idxBv,
                componentType = idxCompType,
                count = sm.indices.size,
                type = "SCALAR",
            )

            primRefs += GltfPrimRef(posAcc, normAcc, uvAcc, idxAcc, prim.materialIndex)
        }

        padBinTo4()
        val binBytes = binOut.toByteArray()

        val gltfRoot = buildJsonObject {
            putJsonObject("asset") {
                put("version", "2.0")
                put("generator", "Linkpoint Collada-to-glTF Converter")
            }
            put("scene", 0)
            putJsonArray("scenes") {
                addJsonObject {
                    put("name", modelName)
                    putJsonArray("nodes") { add(0) }
                }
            }
            putJsonArray("nodes") {
                addJsonObject {
                    put("name", modelName)
                    put("mesh", 0)
                }
            }
            putJsonArray("meshes") {
                addJsonObject {
                    put("name", modelName)
                    putJsonArray("primitives") {
                        for (pr in primRefs) {
                            addJsonObject {
                                putJsonObject("attributes") {
                                    put("POSITION", pr.posAccessor)
                                    put("NORMAL", pr.normAccessor)
                                    put("TEXCOORD_0", pr.uvAccessor)
                                }
                                put("indices", pr.idxAccessor)
                                put("mode", 4) // TRIANGLES
                                pr.materialIdx?.let { put("material", it) }
                            }
                        }
                    }
                }
            }
            if (materials.isNotEmpty()) {
                putJsonArray("materials") {
                    for (m in materials) {
                        addJsonObject {
                            put("name", m.name)
                            putJsonObject("pbrMetallicRoughness") {
                                putJsonArray("baseColorFactor") {
                                    for (c in m.baseColorFactor) add(JsonPrimitive(c))
                                }
                                put("metallicFactor", m.metallicFactor)
                                put("roughnessFactor", m.roughnessFactor)
                            }
                            if (m.emissiveFactor.any { it > 0.001f }) {
                                putJsonArray("emissiveFactor") {
                                    for (c in m.emissiveFactor) add(JsonPrimitive(c))
                                }
                            }
                        }
                    }
                }
            }
            putJsonArray("buffers") {
                addJsonObject {
                    put("byteLength", binBytes.size)
                }
            }
            putJsonArray("bufferViews") {
                for (bv in bufferViews) {
                    addJsonObject {
                        put("buffer", 0)
                        put("byteOffset", bv.byteOffset)
                        put("byteLength", bv.byteLength)
                        put("target", bv.target)
                    }
                }
            }
            putJsonArray("accessors") {
                for (acc in accessors) {
                    addJsonObject {
                        put("bufferView", acc.bufferView)
                        put("componentType", acc.componentType)
                        put("count", acc.count)
                        put("type", acc.type)
                        acc.min?.let { mins ->
                            put("min", buildJsonArray { mins.forEach { add(JsonPrimitive(it)) } })
                        }
                        acc.max?.let { maxs ->
                            put("max", buildJsonArray { maxs.forEach { add(JsonPrimitive(it)) } })
                        }
                    }
                }
            }
        }

        val compactJsonBytes = gltfRoot.toString().toByteArray(Charsets.UTF_8)
        val jsonPadding = (4 - (compactJsonBytes.size % 4)) % 4
        val paddedJsonLen = compactJsonBytes.size + jsonPadding
        val totalLen = 12 + 8 + paddedJsonLen + 8 + binBytes.size

        val glb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        glb.putInt(GLB_MAGIC)
        glb.putInt(GLB_VERSION)
        glb.putInt(totalLen)

        // JSON chunk (padded with ASCII space 0x20 per glTF 2.0 spec §4.4.2.2)
        glb.putInt(paddedJsonLen)
        glb.putInt(CHUNK_JSON)
        glb.put(compactJsonBytes)
        repeat(jsonPadding) { glb.put(0x20.toByte()) }

        // BIN chunk (already 4-byte padded with 0x00)
        glb.putInt(binBytes.size)
        glb.putInt(CHUNK_BIN)
        glb.put(binBytes)

        val readableJson = prettyJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), gltfRoot)
        return readableJson to glb.array()
    }

    private fun parseEffects(effectNodes: org.w3c.dom.NodeList): Map<String, ColladaMaterialInfo> {
        val out = HashMap<String, ColladaMaterialInfo>()
        for (i in 0 until effectNodes.length) {
            val eff = effectNodes.item(i) as? Element ?: continue
            val id = eff.getAttribute("id").ifBlank { continue }
            val profile = XmlSupport.firstChildByTag(eff, "profile_COMMON") ?: continue
            val tech = XmlSupport.firstChildByTag(profile, "technique") ?: continue
            val shader = XmlSupport.firstChildByTag(tech, "phong")
                ?: XmlSupport.firstChildByTag(tech, "blinn")
                ?: XmlSupport.firstChildByTag(tech, "lambert")
                ?: XmlSupport.firstChildByTag(tech, "constant")
                ?: continue
            val diffuseColor = XmlSupport.firstChildByTag(XmlSupport.firstChildByTag(shader, "diffuse"), "color")
                ?.textContent?.let(ColladaDomParser::parseFloatList)
            val emissionColor = XmlSupport.firstChildByTag(XmlSupport.firstChildByTag(shader, "emission"), "color")
                ?.textContent?.let(ColladaDomParser::parseFloatList)
            val shininess = XmlSupport.firstChildByTag(XmlSupport.firstChildByTag(shader, "shininess"), "float")
                ?.textContent?.trim()?.toFloatOrNull()
            val baseColor = if (diffuseColor != null && diffuseColor.size >= 3) {
                floatArrayOf(
                    diffuseColor[0].coerceIn(0f, 1f),
                    diffuseColor[1].coerceIn(0f, 1f),
                    diffuseColor[2].coerceIn(0f, 1f),
                    diffuseColor.getOrElse(3) { 1f }.coerceIn(0f, 1f),
                )
            } else {
                floatArrayOf(1f, 1f, 1f, 1f)
            }
            val emissive = if (emissionColor != null && emissionColor.size >= 3) {
                floatArrayOf(
                    emissionColor[0].coerceIn(0f, 1f),
                    emissionColor[1].coerceIn(0f, 1f),
                    emissionColor[2].coerceIn(0f, 1f),
                )
            } else {
                floatArrayOf(0f, 0f, 0f)
            }
            // Convert Collada Phong/Blinn shininess (0..128) to approximate PBR roughness (1..0.15)
            val roughness = if (shininess != null && shininess >= 0f) {
                (1f - (shininess.coerceIn(0f, 128f) / 128f) * 0.85f).coerceIn(0.15f, 1f)
            } else {
                0.85f
            }
            out[id] = ColladaMaterialInfo(
                id = id,
                name = id,
                baseColorFactor = baseColor,
                metallicFactor = 0f,
                roughnessFactor = roughness,
                emissiveFactor = emissive,
            )
        }
        return out
    }

    private fun transformVec3Array(
        src: FloatArray,
        scale: Float,
        rotateZUp: Boolean,
        rotateXUp: Boolean,
    ): FloatArray {
        val dst = FloatArray(src.size)
        var i = 0
        while (i + 2 < src.size) {
            val x = src[i] * scale
            val y = src[i + 1] * scale
            val z = src[i + 2] * scale
            when {
                rotateZUp -> {
                    // Right-handed Z-up -> Y-up (-90° around X): (x, y, z) -> (x, z, -y)
                    dst[i] = x
                    dst[i + 1] = z
                    dst[i + 2] = -y
                }

                rotateXUp -> {
                    // Right-handed X-up -> Y-up (+90° around Z): (x, y, z) -> (-y, x, z)
                    dst[i] = -y
                    dst[i + 1] = x
                    dst[i + 2] = z
                }

                else -> {
                    dst[i] = x
                    dst[i + 1] = y
                    dst[i + 2] = z
                }
            }
            i += 3
        }
        return dst
    }
}
