package app.linkpoint.core.scene

import app.linkpoint.core.llsd.LlsdBinary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import kotlin.io.encoding.Base64
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Parses Collada (`.dae`) and binary glTF 2.0 (`.glb`) 3D models into submeshes and encodes them
 * into the Second Life / OpenSim `LLMesh` binary format so they can be uploaded to inventory
 * and previewed/decoded identically via [LlMesh].
 */
object MeshUploadEncoder {

    data class SubmeshInput(
        val name: String,
        val positions: FloatArray,
        val normals: FloatArray,
        val uvs: FloatArray,
        val indices: IntArray,
    )

    data class ParsedModel(
        val name: String,
        val submeshes: List<SubmeshInput>,
    ) {
        val totalTriangles: Int get() = submeshes.sumOf { it.indices.size / 3 }
        val totalVertices: Int get() = submeshes.sumOf { it.positions.size / 3 }
    }

    /** Full multi-LOD + convex-hull physics LLMesh package and per-LOD telemetry. */
    data class EncodedMeshPackage(
        val llMeshBytes: ByteArray,
        val highTriangles: Int,
        val mediumTriangles: Int,
        val lowTriangles: Int,
        val lowestTriangles: Int,
        val physicsHullVertices: Int,
        val boundsSize: FloatArray,
    )

    /** Parse a `.glb` (magic `glTF`), `.gltf` (glTF 2.0 JSON), or `.dae` (Collada XML) payload into normalized submeshes. */
    fun parseModel(bytes: ByteArray, fileName: String = "mesh.dae"): ParsedModel {
        val isGlb = bytes.size >= 12 &&
            bytes[0] == 0x67.toByte() && bytes[1] == 0x6C.toByte() &&
            bytes[2] == 0x54.toByte() && bytes[3] == 0x46.toByte()
        val lower = fileName.lowercase()
        val startsWithJson = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() } == '{'.code.toByte()
        return when {
            isGlb || lower.endsWith(".glb") -> parseGlb(bytes, fileName)
            lower.endsWith(".gltf") || startsWithJson -> parseGltfJson(bytes, fileName)
            else -> parseCollada(bytes, fileName)
        }
    }

    /**
     * Encode [ParsedModel] into a Second Life / OpenSim `LLMesh` binary asset containing
     * `high_lod`, `medium_lod`, `low_lod`, `lowest_lod`, and `physics_convex` blocks.
     */
    fun encodeToLlMesh(model: ParsedModel): ByteArray = encodeMultiLodPackage(model).llMeshBytes

    /**
     * Generate multi-LOD (`high_lod`, `medium_lod`, `low_lod`, `lowest_lod`) and convex-hull
     * physics (`physics_convex`) blocks and pack them into a single Second Life `LLMesh` binary.
     */
    fun encodeMultiLodPackage(model: ParsedModel): EncodedMeshPackage {
        require(model.submeshes.isNotEmpty()) { "Model contains no triangle geometry" }

        val highSubs = model.submeshes
        val mediumSubs = highSubs.map { decimateSubmesh(it, targetRatio = 0.50f, gridCells = 24) }
        val lowSubs = mediumSubs.map { decimateSubmesh(it, targetRatio = 0.50f, gridCells = 12) }
        val lowestSubs = lowSubs.map { decimateSubmesh(it, targetRatio = 0.40f, gridCells = 6) }

        val highBlock = deflate(LlsdBinary.encode(encodeSubmeshList(highSubs)))
        val mediumBlock = deflate(LlsdBinary.encode(encodeSubmeshList(mediumSubs)))
        val lowBlock = deflate(LlsdBinary.encode(encodeSubmeshList(lowSubs)))
        val lowestBlock = deflate(LlsdBinary.encode(encodeSubmeshList(lowestSubs)))

        val (physicsBlock, hullVertCount, boundsSize) = buildPhysicsConvexBlock(highSubs)

        var offset = 0
        val headerMap = linkedMapOf<String, Any?>(
            "version" to 1,
            "creator" to "Linkpoint Mesh Uploader",
        )
        val blocks = listOf(
            "high_lod" to highBlock,
            "medium_lod" to mediumBlock,
            "low_lod" to lowBlock,
            "lowest_lod" to lowestBlock,
            "physics_convex" to physicsBlock,
        )
        for ((key, block) in blocks) {
            headerMap[key] = linkedMapOf("offset" to offset, "size" to block.size)
            offset += block.size
        }

        val header = LlsdBinary.encode(headerMap)
        val out = ByteArray(header.size + offset)
        var cursor = 0
        header.copyInto(out, destinationOffset = cursor, startIndex = 0, endIndex = header.size)
        cursor += header.size
        for ((_, block) in blocks) {
            block.copyInto(out, destinationOffset = cursor, startIndex = 0, endIndex = block.size)
            cursor += block.size
        }

        return EncodedMeshPackage(
            llMeshBytes = out,
            highTriangles = highSubs.sumOf { it.indices.size / 3 },
            mediumTriangles = mediumSubs.sumOf { it.indices.size / 3 },
            lowTriangles = lowSubs.sumOf { it.indices.size / 3 },
            lowestTriangles = lowestSubs.sumOf { it.indices.size / 3 },
            physicsHullVertices = hullVertCount,
            boundsSize = boundsSize,
        )
    }

    /**
     * Build the `asset_resources` LLSD map (`wholeModelToLLSD`) sent in `NewFileAgentInventory`
     * step 1 for mesh uploads per Official Viewer `llmeshrepository.cpp`.
     */
    fun buildAssetResources(
        model: ParsedModel,
        llMeshBytes: ByteArray,
        boundsSize: FloatArray = floatArrayOf(1f, 1f, 1f),
        embeddedTextures: List<ByteArray> = emptyList(),
    ): Map<String, Any?> {
        val sx = boundsSize.getOrElse(0) { 1f }.coerceAtLeast(0.01f).toDouble()
        val sy = boundsSize.getOrElse(1) { 1f }.coerceAtLeast(0.01f).toDouble()
        val sz = boundsSize.getOrElse(2) { 1f }.coerceAtLeast(0.01f).toDouble()
        val faceList = model.submeshes.mapIndexed { idx, _ ->
            linkedMapOf<String, Any?>(
                "diffuse_color" to listOf(1.0, 1.0, 1.0, 1.0),
                "fullbright" to false,
                "image" to if (idx < embeddedTextures.size) idx else -1,
            )
        }
        val instance = linkedMapOf<String, Any?>(
            "mesh" to 0,
            "mesh_name" to model.name.take(63),
            "position" to listOf(0.0, 0.0, 0.0),
            "rotation" to listOf(0.0, 0.0, 0.0, 1.0),
            "scale" to listOf(sx, sy, sz),
            "face_list" to faceList,
            "physics_shape_type" to 2, // PRIM_PHYSICS_SHAPE_CONVEX
        )
        return linkedMapOf(
            "metric" to "MUT_Unspecified",
            "mesh_list" to listOf(llMeshBytes),
            "texture_list" to embeddedTextures,
            "instance_list" to listOf(instance),
        )
    }

    private fun encodeSubmeshList(submeshes: List<SubmeshInput>): List<Map<String, Any?>> = submeshes.map { sm ->
        val vertCount = sm.positions.size / 3
        require(vertCount > 0 && vertCount <= 65535) { "Submesh vertex count $vertCount out of bounds (1..65535)" }
        require(sm.indices.size >= 3) { "Submesh has no triangles" }

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (i in 0 until vertCount) {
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
        if (maxX - minX < 1e-6f) maxX = minX + 1e-4f
        if (maxY - minY < 1e-6f) maxY = minY + 1e-4f
        if (maxZ - minZ < 1e-6f) maxZ = minZ + 1e-4f

        var minU = 0f
        var minV = 0f
        var maxU = 1f
        var maxV = 1f
        if (sm.uvs.size >= vertCount * 2) {
            minU = Float.POSITIVE_INFINITY
            minV = Float.POSITIVE_INFINITY
            maxU = Float.NEGATIVE_INFINITY
            maxV = Float.NEGATIVE_INFINITY
            for (i in 0 until vertCount) {
                val u = sm.uvs[i * 2]
                val v = sm.uvs[i * 2 + 1]
                if (u < minU) minU = u
                if (v < minV) minV = v
                if (u > maxU) maxU = u
                if (v > maxV) maxV = v
            }
        }
        if (maxU - minU < 1e-6f) maxU = minU + 1f
        if (maxV - minV < 1e-6f) maxV = minV + 1f

        val posBytes = ByteArray(vertCount * 6)
        val normBytes = ByteArray(vertCount * 6)
        val uvBytes = ByteArray(vertCount * 4)
        for (i in 0 until vertCount) {
            putU16(posBytes, i * 6, quantize(sm.positions[i * 3], minX, maxX))
            putU16(posBytes, i * 6 + 2, quantize(sm.positions[i * 3 + 1], minY, maxY))
            putU16(posBytes, i * 6 + 4, quantize(sm.positions[i * 3 + 2], minZ, maxZ))

            val nx = sm.normals.getOrElse(i * 3) { 0f }
            val ny = sm.normals.getOrElse(i * 3 + 1) { 0f }
            val nz = sm.normals.getOrElse(i * 3 + 2) { 1f }
            putU16(normBytes, i * 6, quantize(nx.coerceIn(-1f, 1f), -1f, 1f))
            putU16(normBytes, i * 6 + 2, quantize(ny.coerceIn(-1f, 1f), -1f, 1f))
            putU16(normBytes, i * 6 + 4, quantize(nz.coerceIn(-1f, 1f), -1f, 1f))

            val u = sm.uvs.getOrElse(i * 2) { 0f }
            val v = sm.uvs.getOrElse(i * 2 + 1) { 0f }
            putU16(uvBytes, i * 4, quantize(u, minU, maxU))
            putU16(uvBytes, i * 4 + 2, quantize(v, minV, maxV))
        }

        val triCountAligned = sm.indices.size - (sm.indices.size % 3)
        val triBytes = ByteArray(triCountAligned * 2)
        for (i in 0 until triCountAligned) {
            putU16(triBytes, i * 2, sm.indices[i].coerceIn(0, vertCount - 1))
        }

        linkedMapOf<String, Any?>(
            "PositionDomain" to linkedMapOf(
                "Min" to listOf(minX.toDouble(), minY.toDouble(), minZ.toDouble()),
                "Max" to listOf(maxX.toDouble(), maxY.toDouble(), maxZ.toDouble()),
            ),
            "Position" to posBytes,
            "Normal" to normBytes,
            "TexCoord0Domain" to linkedMapOf(
                "Min" to listOf(minU.toDouble(), minV.toDouble()),
                "Max" to listOf(maxU.toDouble(), maxV.toDouble()),
            ),
            "TexCoord0" to uvBytes,
            "TriangleList" to triBytes,
        )
    }

    /**
     * Clean-room spatial vertex-clustering LOD decimation.
     * Collapses nearby vertices within a 3D quantization grid and drops degenerate triangles while
     * preserving at least one valid triangle per submesh.
     */
    private fun decimateSubmesh(sm: SubmeshInput, targetRatio: Float, gridCells: Int): SubmeshInput {
        val triCount = sm.indices.size / 3
        if (triCount <= 2) return sm
        val targetTris = max(1, (triCount * targetRatio).roundToInt())
        val vertCount = sm.positions.size / 3

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (i in 0 until vertCount) {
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
        val spanX = max(maxX - minX, 1e-4f)
        val spanY = max(maxY - minY, 1e-4f)
        val spanZ = max(maxZ - minZ, 1e-4f)

        val cellToCluster = LinkedHashMap<Long, Int>()
        val vertToCluster = IntArray(vertCount)
        val sumPos = ArrayList<Float>()
        val sumNorm = ArrayList<Float>()
        val sumUv = ArrayList<Float>()
        val counts = ArrayList<Int>()

        for (i in 0 until vertCount) {
            val x = sm.positions[i * 3]
            val y = sm.positions[i * 3 + 1]
            val z = sm.positions[i * 3 + 2]
            val gx = (((x - minX) / spanX) * gridCells).toInt().coerceIn(0, gridCells)
            val gy = (((y - minY) / spanY) * gridCells).toInt().coerceIn(0, gridCells)
            val gz = (((z - minZ) / spanZ) * gridCells).toInt().coerceIn(0, gridCells)
            val key = (gx.toLong() shl 40) or (gy.toLong() shl 20) or gz.toLong()
            val cid = cellToCluster.getOrPut(key) {
                val id = counts.size
                sumPos += 0f
                sumPos += 0f
                sumPos += 0f
                sumNorm += 0f
                sumNorm += 0f
                sumNorm += 0f
                sumUv += 0f
                sumUv += 0f
                counts += 0
                id
            }
            vertToCluster[i] = cid
            sumPos[cid * 3] += x
            sumPos[cid * 3 + 1] += y
            sumPos[cid * 3 + 2] += z
            sumNorm[cid * 3] += sm.normals.getOrElse(i * 3) { 0f }
            sumNorm[cid * 3 + 1] += sm.normals.getOrElse(i * 3 + 1) { 0f }
            sumNorm[cid * 3 + 2] += sm.normals.getOrElse(i * 3 + 2) { 1f }
            sumUv[cid * 2] += sm.uvs.getOrElse(i * 2) { 0f }
            sumUv[cid * 2 + 1] += sm.uvs.getOrElse(i * 2 + 1) { 0f }
            counts[cid] = counts[cid] + 1
        }

        val keptIndices = ArrayList<Int>(targetTris * 3)
        val seenTris = HashSet<Long>()
        var t = 0
        while (t + 2 < sm.indices.size) {
            val a = vertToCluster[sm.indices[t].coerceIn(0, vertCount - 1)]
            val b = vertToCluster[sm.indices[t + 1].coerceIn(0, vertCount - 1)]
            val c = vertToCluster[sm.indices[t + 2].coerceIn(0, vertCount - 1)]
            if (a != b && b != c && a != c) {
                val triKey = (min(a, min(b, c)).toLong() shl 32) or (max(a, max(b, c)).toLong() shl 16) or (a + b + c).toLong()
                if (seenTris.add(triKey)) {
                    keptIndices += a
                    keptIndices += b
                    keptIndices += c
                }
            }
            t += 3
        }

        // If clustering didn't reduce enough, stride-subsample remaining triangles down to targetTris.
        val finalIndices = if (keptIndices.size >= 3) {
            val keptTriCount = keptIndices.size / 3
            if (keptTriCount > targetTris) {
                val step = keptTriCount.toFloat() / targetTris.toFloat()
                val sub = IntArray(targetTris * 3)
                for (k in 0 until targetTris) {
                    val srcTri = (k * step).toInt().coerceIn(0, keptTriCount - 1)
                    sub[k * 3] = keptIndices[srcTri * 3]
                    sub[k * 3 + 1] = keptIndices[srcTri * 3 + 1]
                    sub[k * 3 + 2] = keptIndices[srcTri * 3 + 2]
                }
                sub
            } else {
                keptIndices.toIntArray()
            }
        } else {
            // Fall back to keeping the first triangle from the original submesh.
            return SubmeshInput(
                name = sm.name,
                positions = sm.positions,
                normals = sm.normals,
                uvs = sm.uvs,
                indices = intArrayOf(sm.indices[0], sm.indices[1], sm.indices[2]),
            )
        }

        val clusterCount = counts.size
        val outPos = FloatArray(clusterCount * 3)
        val outNorm = FloatArray(clusterCount * 3)
        val outUv = FloatArray(clusterCount * 2)
        for (i in 0 until clusterCount) {
            val inv = 1f / counts[i].coerceAtLeast(1)
            outPos[i * 3] = sumPos[i * 3] * inv
            outPos[i * 3 + 1] = sumPos[i * 3 + 1] * inv
            outPos[i * 3 + 2] = sumPos[i * 3 + 2] * inv

            val nx = sumNorm[i * 3]
            val ny = sumNorm[i * 3 + 1]
            val nz = sumNorm[i * 3 + 2]
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            if (len > 1e-6f) {
                outNorm[i * 3] = nx / len
                outNorm[i * 3 + 1] = ny / len
                outNorm[i * 3 + 2] = nz / len
            } else {
                outNorm[i * 3 + 2] = 1f
            }

            outUv[i * 2] = sumUv[i * 2] * inv
            outUv[i * 2 + 1] = sumUv[i * 2 + 1] * inv
        }

        return SubmeshInput(
            name = sm.name,
            positions = outPos,
            normals = outNorm,
            uvs = outUv,
            indices = finalIndices,
        )
    }

    /**
     * Build a compact 3D convex-hull `physics_convex` block (`Min`, `Max`, quantized `BoundingVerts`)
     * by collecting extremal vertices along 26 cardinal/diagonal directions (plus AABB corners if needed).
     */
    private fun buildPhysicsConvexBlock(submeshes: List<SubmeshInput>): Triple<ByteArray, Int, FloatArray> {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        val allVerts = ArrayList<FloatArray>()
        for (sm in submeshes) {
            val count = sm.positions.size / 3
            for (i in 0 until count) {
                val x = sm.positions[i * 3]
                val y = sm.positions[i * 3 + 1]
                val z = sm.positions[i * 3 + 2]
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (z < minZ) minZ = z
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
                if (z > maxZ) maxZ = z
                allVerts += floatArrayOf(x, y, z)
            }
        }
        val sizeX = (maxX - minX).coerceAtLeast(1e-4f)
        val sizeY = (maxY - minY).coerceAtLeast(1e-4f)
        val sizeZ = (maxZ - minZ).coerceAtLeast(1e-4f)
        if (maxX - minX < 1e-6f) maxX = minX + 1e-4f
        if (maxY - minY < 1e-6f) maxY = minY + 1e-4f
        if (maxZ - minZ < 1e-6f) maxZ = minZ + 1e-4f

        // Collect unique extremal hull vertices along 26 unit directions (all combinations of -1, 0, +1).
        val hullSet = LinkedHashMap<String, FloatArray>()
        for (dx in -1..1) {
            for (dy in -1..1) {
                for (dz in -1..1) {
                    if (dx == 0 && dy == 0 && dz == 0) continue
                    var bestDot = Float.NEGATIVE_INFINITY
                    var best: FloatArray? = null
                    for (v in allVerts) {
                        val dot = v[0] * dx + v[1] * dy + v[2] * dz
                        if (dot > bestDot) {
                            bestDot = dot
                            best = v
                        }
                    }
                    if (best != null) {
                        val qx = quantize(best[0], minX, maxX)
                        val qy = quantize(best[1], minY, maxY)
                        val qz = quantize(best[2], minZ, maxZ)
                        hullSet.putIfAbsent("$qx:$qy:$qz", best)
                    }
                }
            }
        }

        // Ensure at least 4 hull vertices (pad with AABB corners for tiny/flat meshes).
        if (hullSet.size < 4) {
            val corners = listOf(
                floatArrayOf(minX, minY, minZ),
                floatArrayOf(maxX, minY, minZ),
                floatArrayOf(minX, maxY, minZ),
                floatArrayOf(minX, minY, maxZ),
            )
            for (c in corners) {
                val qx = quantize(c[0], minX, maxX)
                val qy = quantize(c[1], minY, maxY)
                val qz = quantize(c[2], minZ, maxZ)
                hullSet.putIfAbsent("$qx:$qy:$qz", c)
            }
        }

        val hullVerts = hullSet.values.toList()
        val vertBytes = ByteArray(hullVerts.size * 6)
        for ((i, v) in hullVerts.withIndex()) {
            putU16(vertBytes, i * 6, quantize(v[0], minX, maxX))
            putU16(vertBytes, i * 6 + 2, quantize(v[1], minY, maxY))
            putU16(vertBytes, i * 6 + 4, quantize(v[2], minZ, maxZ))
        }

        val physMap = linkedMapOf<String, Any?>(
            "Min" to listOf(minX.toDouble(), minY.toDouble(), minZ.toDouble()),
            "Max" to listOf(maxX.toDouble(), maxY.toDouble(), maxZ.toDouble()),
            "BoundingVerts" to vertBytes,
        )
        val compressed = deflate(LlsdBinary.encode(physMap))
        return Triple(compressed, hullVerts.size, floatArrayOf(sizeX, sizeY, sizeZ))
    }

    fun parseCollada(xmlBytes: ByteArray, fileName: String = "mesh.dae"): ParsedModel {
        val doc = ColladaDomParser.parseDocument(xmlBytes, wrapErrors = false)
        val submeshes = ColladaDomParser.parseGeometries(doc).map { prim ->
            val normArr = prim.normals ?: ColladaDomParser.computeNormals(
                prim.positions,
                prim.indices,
                fallbackY = 0f,
                fallbackZ = 1f,
            )
            SubmeshInput(prim.name, prim.positions, normArr, prim.uvs, prim.indices)
        }
        return ParsedModel(fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "ColladaMesh" }, submeshes)
    }

    fun parseGlb(bytes: ByteArray, fileName: String = "model.glb"): ParsedModel {
        require(bytes.size >= 20) { "GLB file too small" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        require(magic == 0x46546C67) { "Not a valid binary glTF (.glb) file" }
        buf.int // version
        buf.int // total length

        var jsonText: String? = null
        var binChunk: ByteArray? = null
        while (buf.remaining() >= 8) {
            val chunkLen = buf.int
            val chunkType = buf.int
            require(chunkLen >= 0 && chunkLen <= buf.remaining()) { "Truncated GLB chunk" }
            val data = ByteArray(chunkLen)
            buf.get(data)
            when (chunkType) {
                0x4E4F534A -> jsonText = data.toString(Charsets.UTF_8)
                0x004E4942 -> binChunk = data
            }
        }
        val jsonStr = jsonText ?: throw IllegalArgumentException("GLB missing JSON chunk")
        val bin = binChunk ?: ByteArray(0)
        return parseGltfDocument(jsonStr, listOf(bin), fileName)
    }

    /** Parse a standalone `.gltf` JSON file whose `buffers[].uri` uses embedded base64 `data:` URIs. */
    fun parseGltfJson(bytes: ByteArray, fileName: String = "model.gltf"): ParsedModel {
        val jsonStr = bytes.toString(Charsets.UTF_8)
        val root = Json.parseToJsonElement(jsonStr).jsonObject
        val buffersArr = root["buffers"]?.jsonArray.orEmpty()
        val decodedBuffers = buffersArr.map { elem ->
            val uri = elem.jsonObject["uri"]?.jsonPrimitive?.content.orEmpty()
            val marker = ";base64,"
            val idx = uri.indexOf(marker)
            if (uri.startsWith("data:") && idx >= 0) {
                Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
                    .decode(uri.substring(idx + marker.length).trim())
            } else {
                throw IllegalArgumentException(
                    "External .bin buffers in .gltf files are not self-contained. Export as binary .glb or embedded .gltf.",
                )
            }
        }
        return parseGltfDocument(jsonStr, decodedBuffers, fileName)
    }

    private fun parseGltfDocument(jsonStr: String, buffers: List<ByteArray>, fileName: String): ParsedModel {
        val root = Json.parseToJsonElement(jsonStr).jsonObject
        val accessors = root["accessors"]?.jsonArray.orEmpty()
        val bufferViews = root["bufferViews"]?.jsonArray.orEmpty()
        val meshes = root["meshes"]?.jsonArray.orEmpty()
        val submeshes = ArrayList<SubmeshInput>()

        fun readFloats(accessorIdx: Int, components: Int): FloatArray? {
            val acc = accessors.getOrNull(accessorIdx)?.jsonObject ?: return null
            val bvIdx = acc["bufferView"]?.jsonPrimitive?.intOrNull ?: return null
            val bv = bufferViews.getOrNull(bvIdx)?.jsonObject ?: return null
            val bufIdx = bv["buffer"]?.jsonPrimitive?.intOrNull ?: 0
            val bin = buffers.getOrNull(bufIdx) ?: return null
            val viewOffset = bv["byteOffset"]?.jsonPrimitive?.intOrNull ?: 0
            val accOffset = acc["byteOffset"]?.jsonPrimitive?.intOrNull ?: 0
            val byteStride = bv["byteStride"]?.jsonPrimitive?.intOrNull ?: (components * 4)
            val count = acc["count"]?.jsonPrimitive?.int ?: return null
            val out = FloatArray(count * components)
            val bBuf = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val base = viewOffset + accOffset + i * byteStride
                if (base + components * 4 > bin.size) break
                for (c in 0 until components) {
                    out[i * components + c] = bBuf.getFloat(base + c * 4)
                }
            }
            return out
        }

        fun readIndices(accessorIdx: Int): IntArray? {
            val acc = accessors.getOrNull(accessorIdx)?.jsonObject ?: return null
            val bvIdx = acc["bufferView"]?.jsonPrimitive?.intOrNull ?: return null
            val bv = bufferViews.getOrNull(bvIdx)?.jsonObject ?: return null
            val bufIdx = bv["buffer"]?.jsonPrimitive?.intOrNull ?: 0
            val bin = buffers.getOrNull(bufIdx) ?: return null
            val viewOffset = bv["byteOffset"]?.jsonPrimitive?.intOrNull ?: 0
            val accOffset = acc["byteOffset"]?.jsonPrimitive?.intOrNull ?: 0
            val count = acc["count"]?.jsonPrimitive?.int ?: return null
            val compType = acc["componentType"]?.jsonPrimitive?.int ?: return null
            val out = IntArray(count)
            val bBuf = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                when (compType) {
                    5121 -> out[i] = bin.getOrElse(viewOffset + accOffset + i) { 0 }.toInt() and 0xFF

                    5123 -> {
                        val pos = viewOffset + accOffset + i * 2
                        if (pos + 2 <= bin.size) out[i] = bBuf.getShort(pos).toInt() and 0xFFFF
                    }

                    5125 -> {
                        val pos = viewOffset + accOffset + i * 4
                        if (pos + 4 <= bin.size) out[i] = bBuf.getInt(pos)
                    }
                }
            }
            return out
        }

        for ((mIdx, mElem) in meshes.withIndex()) {
            val mObj = mElem.jsonObject
            val mName = mObj["name"]?.jsonPrimitive?.content ?: "Mesh #$mIdx"
            val primitives = mObj["primitives"]?.jsonArray.orEmpty()
            for ((pIdx, pElem) in primitives.withIndex()) {
                val pObj = pElem.jsonObject
                val attrs = pObj["attributes"]?.jsonObject ?: continue
                val posIdx = attrs["POSITION"]?.jsonPrimitive?.intOrNull ?: continue
                val positions = readFloats(posIdx, 3) ?: continue
                val vertCount = positions.size / 3
                val indices = pObj["indices"]?.jsonPrimitive?.intOrNull?.let(::readIndices)
                    ?: IntArray(vertCount) { it }
                val normals = attrs["NORMAL"]?.jsonPrimitive?.intOrNull?.let { readFloats(it, 3) }
                    ?: computeSmoothNormals(positions, indices)
                val uvs = attrs["TEXCOORD_0"]?.jsonPrimitive?.intOrNull?.let { readFloats(it, 2) }
                    ?: FloatArray(vertCount * 2)
                submeshes += SubmeshInput("$mName #$pIdx", positions, normals, uvs, indices)
            }
        }
        return ParsedModel(fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "GltfMesh" }, submeshes)
    }

    private fun quantize(v: Float, minV: Float, maxV: Float): Int {
        val span = maxV - minV
        if (span <= 1e-7f) return 0
        return (((v - minV) / span).coerceIn(0f, 1f) * 65535f).roundToInt().coerceIn(0, 65535)
    }

    private fun putU16(dst: ByteArray, offset: Int, v: Int) {
        dst[offset] = (v and 0xFF).toByte()
        dst[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun deflate(raw: ByteArray): ByteArray {
        val def = Deflater()
        return try {
            def.setInput(raw)
            def.finish()
            val out = ByteArrayOutputStream(raw.size)
            val buf = ByteArray(4096)
            while (!def.finished()) {
                val n = def.deflate(buf)
                if (n > 0) out.write(buf, 0, n) else break
            }
            out.toByteArray()
        } finally {
            def.end()
        }
    }
}
