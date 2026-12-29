package app.linkpoint.core.scene

import app.linkpoint.core.util.XmlSupport
import org.w3c.dom.Document
import org.w3c.dom.Element
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Shared XXE-hardened Collada (`.dae`) DOM parser for [ColladaToGltfConverter] and [MeshUploadEncoder].
 *
 * Decodes `<library_geometries>` (`<source>`, `<vertices>` `POSITION`/`NORMAL`/`TEXCOORD`,
 * `<triangles>`, and `<polylist>` with fan-triangulation and corner deduplication) once so
 * both pipelines stay in lockstep.
 */
internal object ColladaDomParser {

    internal data class ParsedPrimitive(
        val name: String,
        val materialSymbol: String,
        val positions: FloatArray,
        val normals: FloatArray?,
        val uvs: FloatArray,
        val indices: IntArray,
    )

    internal fun parseDocument(xmlBytes: ByteArray, wrapErrors: Boolean = true): Document {
        if (!wrapErrors) {
            return XmlSupport.parseDocument(xmlBytes)
        }
        return try {
            XmlSupport.parseDocument(xmlBytes)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Collada (.dae) XML: ${e.message ?: "parse error"}", e)
        }
    }

    internal fun parseGeometries(doc: Document): List<ParsedPrimitive> {
        val primitives = ArrayList<ParsedPrimitive>()
        val geometries = doc.getElementsByTagName("geometry")
        for (gIdx in 0 until geometries.length) {
            val geomEl = geometries.item(gIdx) as? Element ?: continue
            val geomName = geomEl.getAttribute("name").ifBlank {
                geomEl.getAttribute("id").ifBlank { "Geometry #$gIdx" }
            }
            val meshEl = XmlSupport.firstChildByTag(geomEl, "mesh") ?: continue

            val floatArrays = HashMap<String, Pair<FloatArray, Int>>() // sourceId -> (floats, stride)
            for (src in XmlSupport.childElementsByTag(meshEl, "source")) {
                val srcId = src.getAttribute("id")
                val fa = XmlSupport.firstChildByTag(src, "float_array")?.textContent.orEmpty()
                val floats = parseFloatList(fa)
                val accessor = XmlSupport.firstChildByTag(
                    XmlSupport.firstChildByTag(src, "technique_common"),
                    "accessor",
                )
                val stride = accessor?.getAttribute("stride")?.toIntOrNull() ?: 3
                if (srcId.isNotBlank() && floats.isNotEmpty()) {
                    floatArrays[srcId] = floats to stride
                }
            }

            // Map <vertices id="..."> -> underlying POSITION / NORMAL / TEXCOORD source ids
            val vertexPosMap = HashMap<String, String>()
            val vertexNormMap = HashMap<String, String>()
            val vertexUvMap = HashMap<String, String>()
            for (vertsEl in XmlSupport.childElementsByTag(meshEl, "vertices")) {
                val vid = vertsEl.getAttribute("id")
                if (vid.isBlank()) continue
                for (inp in XmlSupport.childElementsByTag(vertsEl, "input")) {
                    val ref = inp.getAttribute("source").removePrefix("#")
                    if (ref.isBlank()) continue
                    when (inp.getAttribute("semantic")) {
                        "POSITION" -> vertexPosMap[vid] = ref
                        "NORMAL" -> vertexNormMap[vid] = ref
                        "TEXCOORD" -> if (vid !in vertexUvMap) vertexUvMap[vid] = ref
                    }
                }
            }

            val primGroups = XmlSupport.childElementsByTag(meshEl, "triangles") +
                XmlSupport.childElementsByTag(meshEl, "polylist")
            for ((pIdx, pg) in primGroups.withIndex()) {
                val inputs = XmlSupport.childElementsByTag(pg, "input")
                if (inputs.isEmpty()) continue
                var maxOffset = 0
                var posSrcId: String? = null
                var posOffset = -1
                var normSrcId: String? = null
                var normOffset = -1
                var uvSrcId: String? = null
                var uvOffset = -1
                var uvFromPrimitive = false
                for (inp in inputs) {
                    val sem = inp.getAttribute("semantic")
                    val off = inp.getAttribute("offset").toIntOrNull() ?: 0
                    maxOffset = max(maxOffset, off)
                    val rawSrc = inp.getAttribute("source").removePrefix("#")
                    when (sem) {
                        "VERTEX" -> {
                            posSrcId = vertexPosMap[rawSrc] ?: rawSrc
                            posOffset = off
                            if (normSrcId == null && rawSrc in vertexNormMap) {
                                normSrcId = vertexNormMap[rawSrc]
                                normOffset = off
                            }
                            if (uvSrcId == null && rawSrc in vertexUvMap) {
                                uvSrcId = vertexUvMap[rawSrc]
                                uvOffset = off
                            }
                        }

                        "POSITION" -> {
                            posSrcId = rawSrc
                            posOffset = off
                        }

                        "NORMAL" -> {
                            normSrcId = rawSrc
                            normOffset = off
                        }

                        "TEXCOORD" -> if (!uvFromPrimitive) {
                            uvSrcId = rawSrc
                            uvOffset = off
                            uvFromPrimitive = true
                        }
                    }
                }
                val posData = posSrcId?.let { floatArrays[it] } ?: continue
                val normData = normSrcId?.let { floatArrays[it] }
                val uvData = uvSrcId?.let { floatArrays[it] }
                val stride = maxOffset + 1

                val pText = XmlSupport.firstChildByTag(pg, "p")?.textContent.orEmpty()
                val rawIndices = parseIntList(pText)
                if (rawIndices.size < stride * 3) continue

                val vcountList = if (pg.tagName == "polylist") {
                    parseIntList(XmlSupport.firstChildByTag(pg, "vcount")?.textContent.orEmpty())
                } else {
                    IntArray(0)
                }

                // Expand and fan-triangulate polylist / triangles into indexed vertices
                val cornerCount = rawIndices.size / stride
                val triCorners = ArrayList<Int>(cornerCount)
                if (vcountList.isEmpty()) {
                    for (c in 0 until cornerCount - (cornerCount % 3)) triCorners += c
                } else {
                    var cursor = 0
                    for (vc in vcountList) {
                        if (vc < 0 || cursor + vc > cornerCount) break
                        for (k in 1 until vc - 1) {
                            triCorners += cursor
                            triCorners += cursor + k
                            triCorners += cursor + k + 1
                        }
                        cursor += vc
                    }
                }
                if (triCorners.size < 3) continue

                val vertKeyMap = LinkedHashMap<String, Int>()
                val outPos = ArrayList<Float>()
                val outNorm = ArrayList<Float>()
                val outUv = ArrayList<Float>()
                val outIdx = IntArray(triCorners.size)

                for ((i, corner) in triCorners.withIndex()) {
                    val base = corner * stride
                    val pi = rawIndices[base + posOffset]
                    val ni = if (normOffset >= 0) rawIndices[base + normOffset] else -1
                    val ui = if (uvOffset >= 0) rawIndices[base + uvOffset] else -1
                    val key = "$pi/$ni/$ui"
                    val mapped = vertKeyMap.getOrPut(key) {
                        val idx = vertKeyMap.size
                        val pStride = posData.second
                        outPos += posData.first.getOrElse(pi * pStride) { 0f }
                        outPos += posData.first.getOrElse(pi * pStride + 1) { 0f }
                        outPos += posData.first.getOrElse(pi * pStride + 2) { 0f }

                        if (normData != null && ni >= 0) {
                            val nStride = normData.second
                            outNorm += normData.first.getOrElse(ni * nStride) { 0f }
                            outNorm += normData.first.getOrElse(ni * nStride + 1) { 0f }
                            outNorm += normData.first.getOrElse(ni * nStride + 2) { 1f }
                        }
                        if (uvData != null && ui >= 0) {
                            val uStride = uvData.second
                            outUv += uvData.first.getOrElse(ui * uStride) { 0f }
                            outUv += uvData.first.getOrElse(ui * uStride + 1) { 0f }
                        }
                        idx
                    }
                    outIdx[i] = mapped
                }

                val posArr = outPos.toFloatArray()
                val normArr = if (outNorm.size == posArr.size) outNorm.toFloatArray() else null
                val uvArr = if (outUv.size == (posArr.size / 3) * 2) {
                    outUv.toFloatArray()
                } else {
                    FloatArray((posArr.size / 3) * 2)
                }

                primitives += ParsedPrimitive(
                    name = "$geomName #$pIdx",
                    materialSymbol = pg.getAttribute("material"),
                    positions = posArr,
                    normals = normArr,
                    uvs = uvArr,
                    indices = outIdx,
                )
            }
        }
        return primitives
    }

    internal fun parseFloatList(raw: String): FloatArray {
        if (raw.isBlank()) return FloatArray(0)
        val list = ArrayList<Float>()
        for (tok in raw.trim().split(Regex("\\s+"))) {
            tok.toFloatOrNull()?.let { list += it }
        }
        return list.toFloatArray()
    }

    internal fun parseIntList(raw: String): IntArray {
        if (raw.isBlank()) return IntArray(0)
        val list = ArrayList<Int>()
        for (tok in raw.trim().split(Regex("\\s+"))) {
            tok.toIntOrNull()?.let { list += it }
        }
        return list.toIntArray()
    }

    internal fun normalizeVec3Array(
        n: FloatArray,
        fallbackX: Float = 0f,
        fallbackY: Float = 1f,
        fallbackZ: Float = 0f,
    ): FloatArray {
        var i = 0
        while (i + 2 < n.size) {
            val l = sqrt(n[i] * n[i] + n[i + 1] * n[i + 1] + n[i + 2] * n[i + 2])
            if (l > 1e-12f) {
                n[i] /= l
                n[i + 1] /= l
                n[i + 2] /= l
            } else {
                n[i] = fallbackX
                n[i + 1] = fallbackY
                n[i + 2] = fallbackZ
            }
            i += 3
        }
        return n
    }

    internal fun computeNormals(
        p: FloatArray,
        idx: IntArray,
        fallbackX: Float = 0f,
        fallbackY: Float = 1f,
        fallbackZ: Float = 0f,
    ): FloatArray {
        val n = FloatArray(p.size)
        var i = 0
        while (i + 2 < idx.size) {
            val a = idx[i] * 3
            val b = idx[i + 1] * 3
            val c = idx[i + 2] * 3
            if (a + 2 < p.size && b + 2 < p.size && c + 2 < p.size) {
                val ux = p[b] - p[a]
                val uy = p[b + 1] - p[a + 1]
                val uz = p[b + 2] - p[a + 2]
                val vx = p[c] - p[a]
                val vy = p[c + 1] - p[a + 1]
                val vz = p[c + 2] - p[a + 2]
                val nx = uy * vz - uz * vy
                val ny = uz * vx - ux * vz
                val nz = ux * vy - uy * vx
                for (q in intArrayOf(a, b, c)) {
                    n[q] += nx
                    n[q + 1] += ny
                    n[q + 2] += nz
                }
            }
            i += 3
        }
        return normalizeVec3Array(n, fallbackX, fallbackY, fallbackZ)
    }
}
