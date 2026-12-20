package app.linkpoint.core

import app.linkpoint.core.scene.ColladaToGltfConverter
import app.linkpoint.core.scene.ColladaToGltfOptions
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshUploadEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.encoding.Base64
import kotlin.math.abs

class ColladaToGltfConverterTest {

    private val sampleZUpCollada = """
        <?xml version="1.0" encoding="utf-8"?>
        <COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
          <asset>
            <contributor>
              <authoring_tool>Blender 4.2</authoring_tool>
            </contributor>
            <unit name="centimeter" meter="0.01"/>
            <up_axis>Z_UP</up_axis>
          </asset>
          <library_effects>
            <effect id="Mat-effect">
              <profile_COMMON>
                <technique sid="common">
                  <phong>
                    <diffuse>
                      <color>0.2 0.6 0.8 1.0</color>
                    </diffuse>
                    <shininess>
                      <float>64.0</float>
                    </shininess>
                  </phong>
                </technique>
              </profile_COMMON>
            </effect>
          </library_effects>
          <library_materials>
            <material id="Mat-material" name="TealPaint">
              <instance_effect url="#Mat-effect"/>
            </material>
          </library_materials>
          <library_geometries>
            <geometry id="Tri-mesh" name="TriMesh">
              <mesh>
                <source id="Tri-pos">
                  <float_array id="Tri-pos-array" count="9">0 0 100 100 0 100 0 200 100</float_array>
                  <technique_common>
                    <accessor source="#Tri-pos-array" count="3" stride="3">
                      <param name="X" type="float"/>
                      <param name="Y" type="float"/>
                      <param name="Z" type="float"/>
                    </accessor>
                  </technique_common>
                </source>
                <source id="Tri-nrm">
                  <float_array id="Tri-nrm-array" count="3">0 0 1</float_array>
                  <technique_common>
                    <accessor source="#Tri-nrm-array" count="1" stride="3">
                      <param name="X" type="float"/>
                      <param name="Y" type="float"/>
                      <param name="Z" type="float"/>
                    </accessor>
                  </technique_common>
                </source>
                <source id="Tri-uv">
                  <float_array id="Tri-uv-array" count="6">0 0 1 0 0 1</float_array>
                  <technique_common>
                    <accessor source="#Tri-uv-array" count="3" stride="2">
                      <param name="S" type="float"/>
                      <param name="T" type="float"/>
                    </accessor>
                  </technique_common>
                </source>
                <vertices id="Tri-verts">
                  <input semantic="POSITION" source="#Tri-pos"/>
                </vertices>
                <triangles material="Mat-material" count="1">
                  <input semantic="VERTEX" source="#Tri-verts" offset="0"/>
                  <input semantic="NORMAL" source="#Tri-nrm" offset="1"/>
                  <input semantic="TEXCOORD" source="#Tri-uv" offset="2"/>
                  <p>0 0 0 1 0 1 2 0 2</p>
                </triangles>
              </mesh>
            </geometry>
          </library_geometries>
        </COLLADA>
    """.trimIndent().toByteArray(Charsets.UTF_8)

    @Test
    fun convertsColladaToValidGlbWithAxisAndUnitNormalizationAndMaterial() {
        val res = ColladaToGltfConverter.convert(
            daeBytes = sampleZUpCollada,
            fileName = "crate_mesh.dae",
            options = ColladaToGltfOptions(convertToYUp = true, applyUnitScale = true),
        )

        assertEquals("crate_mesh", res.modelName)
        assertEquals("Z_UP", res.sourceUpAxis)
        assertEquals(0.01f, res.unitMeterScale)
        assertEquals("Blender 4.2", res.authoringTool)
        assertTrue(res.convertedToYUp)
        assertTrue(res.appliedUnitScale)
        assertEquals(1, res.submeshCount)
        assertEquals(3, res.totalVertices)
        assertEquals(1, res.totalTriangles)
        assertEquals(1, res.materials.size)
        assertEquals("TealPaint", res.materials[0].name)

        // Verify valid GLB header and 4-byte alignment
        assertTrue(res.glbBytes.size >= 28)
        assertEquals(0, res.glbBytes.size % 4)
        val bb = ByteBuffer.wrap(res.glbBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, bb.int) // "glTF"
        assertEquals(2, bb.int) // glTF 2.0
        assertEquals(res.glbBytes.size, bb.int)

        // Verify JSON manifest contents
        val root = Json.parseToJsonElement(res.gltfJson).jsonObject
        assertEquals("2.0", root["asset"]!!.jsonObject["version"]!!.jsonPrimitive.content)
        val materialsJson = root["materials"]!!.jsonArray
        assertEquals(1, materialsJson.size)
        val baseColor = materialsJson[0].jsonObject["pbrMetallicRoughness"]!!
            .jsonObject["baseColorFactor"]!!.jsonArray
        assertTrue(abs(baseColor[0].jsonPrimitive.float - 0.2f) < 1e-4f)
        assertTrue(abs(baseColor[1].jsonPrimitive.float - 0.6f) < 1e-4f)
        assertTrue(abs(baseColor[2].jsonPrimitive.float - 0.8f) < 1e-4f)

        // Verify Z-up -> Y-up + 0.01 scale transform:
        // Original vertex 2: (0, 200, 100) * 0.01 = (0, 2, 1) -> Z_UP to Y_UP (x, z, -y) = (0, 1, -2)
        val roundTripped = MeshUploadEncoder.parseGlb(res.glbBytes, "crate_mesh.glb")
        assertEquals(1, roundTripped.submeshes.size)
        val pos = roundTripped.submeshes[0].positions
        assertTrue(abs(pos[6] - 0f) < 1e-4f)
        assertTrue(abs(pos[7] - 1f) < 1e-4f)
        assertTrue(abs(pos[8] - (-2f)) < 1e-4f)

        // Verify LLMesh encoding and LlMesh decoding round-trip
        val llBytes = MeshUploadEncoder.encodeToLlMesh(roundTripped)
        val decoded = LlMesh.decode(llBytes)
        assertEquals(1, decoded.faces.size)
        assertEquals(3, decoded.faces[0].vertexCount)
        assertTrue(res.diagnostics.isHealthy)
    }

    @Test
    fun respectsDisabledAxisAndScaleOptions() {
        val res = ColladaToGltfConverter.convert(
            daeBytes = sampleZUpCollada,
            fileName = "raw.dae",
            options = ColladaToGltfOptions(convertToYUp = false, applyUnitScale = false),
        )
        assertFalse(res.convertedToYUp)
        assertFalse(res.appliedUnitScale)
        val pos = res.parsedModel.submeshes[0].positions
        // Original vertex 2 stays (0, 200, 100)
        assertTrue(abs(pos[6] - 0f) < 1e-3f)
        assertTrue(abs(pos[7] - 200f) < 1e-3f)
        assertTrue(abs(pos[8] - 100f) < 1e-3f)
    }

    @Test
    fun meshUploadEncoderParsesEmbeddedGltfJson() {
        val posBuf = ByteBuffer.allocate(3 * 3 * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0f)
            putFloat(0f)
            putFloat(0f)
            putFloat(1f)
            putFloat(0f)
            putFloat(0f)
            putFloat(0f)
            putFloat(1f)
            putFloat(0f)
        }.array()
        val b64 = Base64.Default.encode(posBuf)
        val gltfJson = """
            {
              "asset": { "version": "2.0" },
              "buffers": [{ "uri": "data:application/octet-stream;base64,$b64", "byteLength": ${posBuf.size} }],
              "bufferViews": [{ "buffer": 0, "byteOffset": 0, "byteLength": ${posBuf.size} }],
              "accessors": [{ "bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3" }],
              "meshes": [{ "name": "EmbeddedTri", "primitives": [{ "attributes": { "POSITION": 0 } }] }]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsed = MeshUploadEncoder.parseModel(gltfJson, "embedded.gltf")
        assertEquals("embedded", parsed.name)
        assertEquals(1, parsed.submeshes.size)
        assertEquals(3, parsed.totalVertices)
        assertEquals(1, parsed.totalTriangles)
        val ll = MeshUploadEncoder.encodeToLlMesh(parsed)
        val decoded = LlMesh.decode(ll)
        assertEquals(1, decoded.faces.size)
        assertEquals(3, decoded.faces[0].indices.size)
    }

    @Test
    fun meshUploadEncoderParsesEmbeddedGltfJsonWithUnpaddedBase64Uri() {
        // 38 bytes (36 bytes of 3 VEC3 floats + 2 trailing pad bytes) is not a multiple of 3,
        // so standard Base64 requires '==' padding; stripping padding verifies optional-padding decode.
        val posBuf = ByteBuffer.allocate(3 * 3 * 4 + 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0f)
            putFloat(0f)
            putFloat(0f)
            putFloat(1f)
            putFloat(0f)
            putFloat(0f)
            putFloat(0f)
            putFloat(1f)
            putFloat(0f)
        }.array()
        val unpaddedB64 = Base64.Default.withPadding(Base64.PaddingOption.ABSENT).encode(posBuf)
        assertFalse(unpaddedB64.endsWith("="))
        val gltfJson = """
            {
              "asset": { "version": "2.0" },
              "buffers": [{ "uri": "data:application/octet-stream;base64,$unpaddedB64", "byteLength": ${posBuf.size} }],
              "bufferViews": [{ "buffer": 0, "byteOffset": 0, "byteLength": 36 }],
              "accessors": [{ "bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3" }],
              "meshes": [{ "name": "UnpaddedTri", "primitives": [{ "attributes": { "POSITION": 0 } }] }]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsed = MeshUploadEncoder.parseModel(gltfJson, "unpadded.gltf")
        assertEquals("unpadded", parsed.name)
        assertEquals(1, parsed.submeshes.size)
        assertEquals(3, parsed.totalVertices)
        assertEquals(1, parsed.totalTriangles)
    }

    @Test
    fun rejectsEmptyOrInvalidColladaXml() {
        assertThrows(IllegalArgumentException::class.java) {
            ColladaToGltfConverter.convert(ByteArray(0), "empty.dae")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ColladaToGltfConverter.convert("<COLLADA><library_geometries/></COLLADA>".toByteArray(), "nogeom.dae")
        }
    }

    @Test
    fun forwardsNormalsAndUvsDeclaredInsideVerticesForBothParsers() {
        // Triangle lies in the XY plane (geometric normal = (0, 0, 1)), while <vertices> supplies
        // custom tilted normals and non-zero UVs so any dropped attribute is immediately detected.
        val dae = """
            <?xml version="1.0" encoding="utf-8"?>
            <COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
              <asset>
                <up_axis>Y_UP</up_axis>
              </asset>
              <library_geometries>
                <geometry id="VertAttr-mesh" name="VertAttr">
                  <mesh>
                    <source id="pos-src">
                      <float_array id="pos-arr" count="9">0 0 0  1 0 0  0 1 0</float_array>
                      <technique_common><accessor source="#pos-arr" count="3" stride="3"/></technique_common>
                    </source>
                    <source id="nrm-src">
                      <float_array id="nrm-arr" count="9">0 1 0  0 1 0  1 0 0</float_array>
                      <technique_common><accessor source="#nrm-arr" count="3" stride="3"/></technique_common>
                    </source>
                    <source id="uv-src">
                      <float_array id="uv-arr" count="6">0.25 0.5  0.75 0.5  0.5 0.9</float_array>
                      <technique_common><accessor source="#uv-arr" count="3" stride="2"/></technique_common>
                    </source>
                    <vertices id="verts">
                      <input semantic="POSITION" source="#pos-src"/>
                      <input semantic="NORMAL" source="#nrm-src"/>
                      <input semantic="TEXCOORD" source="#uv-src"/>
                    </vertices>
                    <triangles count="1">
                      <input semantic="VERTEX" source="#verts" offset="0"/>
                      <p>0 1 2</p>
                    </triangles>
                  </mesh>
                </geometry>
              </library_geometries>
            </COLLADA>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val encoderParsed = MeshUploadEncoder.parseCollada(dae, "vert_attr.dae")
        val converterResult = ColladaToGltfConverter.convert(
            daeBytes = dae,
            fileName = "vert_attr.dae",
            options = ColladaToGltfOptions(convertToYUp = false, applyUnitScale = false),
        )

        for (submesh in listOf(encoderParsed.submeshes.single(), converterResult.parsedModel.submeshes.single())) {
            assertEquals(3, submesh.positions.size / 3)
            assertEquals(3, submesh.indices.size)
            // Vertex 0 normal: (0, 1, 0) instead of computed (0, 0, 1)
            assertEquals(0f, submesh.normals[0], 1e-4f)
            assertEquals(1f, submesh.normals[1], 1e-4f)
            assertEquals(0f, submesh.normals[2], 1e-4f)
            // Vertex 2 normal: (1, 0, 0)
            assertEquals(1f, submesh.normals[6], 1e-4f)
            assertEquals(0f, submesh.normals[7], 1e-4f)
            assertEquals(0f, submesh.normals[8], 1e-4f)
            // UVs forwarded from <vertices>
            assertEquals(0.25f, submesh.uvs[0], 1e-4f)
            assertEquals(0.5f, submesh.uvs[1], 1e-4f)
            assertEquals(0.75f, submesh.uvs[2], 1e-4f)
            assertEquals(0.5f, submesh.uvs[3], 1e-4f)
            assertEquals(0.5f, submesh.uvs[4], 1e-4f)
            assertEquals(0.9f, submesh.uvs[5], 1e-4f)
        }
    }

    @Test
    fun fanTriangulatesPolylistWithPerPrimitiveAndVerticesInputsAndSkipsDegeneratePolygons() {
        // Includes:
        // - A quad (vcount=4) that fan-triangulates to 2 triangles
        // - A degenerate 2-vertex polygon (vcount=2) that must be skipped
        // - A trailing polygon (vcount=3) with incomplete corner indices that must be ignored cleanly
        val dae = """
            <?xml version="1.0" encoding="utf-8"?>
            <COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
              <asset>
                <up_axis>Y_UP</up_axis>
              </asset>
              <library_geometries>
                <geometry id="Poly-mesh" name="PolyQuad">
                  <mesh>
                    <source id="pos-src">
                      <float_array id="pos-arr" count="12">0 0 0  1 0 0  1 1 0  0 1 0</float_array>
                      <technique_common><accessor source="#pos-arr" count="4" stride="3"/></technique_common>
                    </source>
                    <source id="nrm-src">
                      <float_array id="nrm-arr" count="3">0 0 -1</float_array>
                      <technique_common><accessor source="#nrm-arr" count="1" stride="3"/></technique_common>
                    </source>
                    <source id="uv-src">
                      <float_array id="uv-arr" count="8">0 0  1 0  1 1  0 1</float_array>
                      <technique_common><accessor source="#uv-arr" count="4" stride="2"/></technique_common>
                    </source>
                    <vertices id="verts">
                      <input semantic="POSITION" source="#pos-src"/>
                      <input semantic="TEXCOORD" source="#uv-src"/>
                    </vertices>
                    <polylist count="3">
                      <input semantic="VERTEX" source="#verts" offset="0"/>
                      <input semantic="NORMAL" source="#nrm-src" offset="1"/>
                      <vcount>4 2 3</vcount>
                      <p>0 0 1 0 2 0 3 0  0 0 1 0  0 0 1</p>
                    </polylist>
                  </mesh>
                </geometry>
              </library_geometries>
            </COLLADA>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val encoderParsed = MeshUploadEncoder.parseCollada(dae, "poly_quad.dae")
        val converterResult = ColladaToGltfConverter.convert(
            daeBytes = dae,
            fileName = "poly_quad.dae",
            options = ColladaToGltfOptions(convertToYUp = false, applyUnitScale = false),
        )

        for (submesh in listOf(encoderParsed.submeshes.single(), converterResult.parsedModel.submeshes.single())) {
            assertEquals("PolyQuad #0", submesh.name)
            assertEquals(4, submesh.positions.size / 3)
            assertEquals(6, submesh.indices.size) // 2 triangles from the quad; degenerate and truncated polygons skipped
            // Per-primitive NORMAL (0, 0, -1) preserved
            assertEquals(0f, submesh.normals[0], 1e-4f)
            assertEquals(0f, submesh.normals[1], 1e-4f)
            assertEquals(-1f, submesh.normals[2], 1e-4f)
            // <vertices> TEXCOORD preserved for all 4 quad corners
            assertEquals(1f, submesh.uvs[4], 1e-4f)
            assertEquals(1f, submesh.uvs[5], 1e-4f)
            assertEquals(0f, submesh.uvs[6], 1e-4f)
            assertEquals(1f, submesh.uvs[7], 1e-4f)
        }
    }

    @Test
    fun primitiveLevelTexcoordOverridesVerticesTexcoordForBothParsers() {
        val dae = """
            <?xml version="1.0" encoding="utf-8"?>
            <COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
              <asset>
                <up_axis>Y_UP</up_axis>
              </asset>
              <library_geometries>
                <geometry id="UvOverride-mesh" name="UvOverride">
                  <mesh>
                    <source id="pos-src">
                      <float_array id="pos-arr" count="9">0 0 0  1 0 0  0 1 0</float_array>
                      <technique_common><accessor source="#pos-arr" count="3" stride="3"/></technique_common>
                    </source>
                    <source id="vert-uv-src">
                      <float_array id="vert-uv-arr" count="6">0.1 0.1  0.2 0.2  0.3 0.3</float_array>
                      <technique_common><accessor source="#vert-uv-arr" count="3" stride="2"/></technique_common>
                    </source>
                    <source id="prim-uv-src">
                      <float_array id="prim-uv-arr" count="6">0.25 0.75  0.5 0.5  0.9 0.1</float_array>
                      <technique_common><accessor source="#prim-uv-arr" count="3" stride="2"/></technique_common>
                    </source>
                    <source id="prim-uv2-src">
                      <float_array id="prim-uv2-arr" count="6">0.99 0.99  0.88 0.88  0.77 0.77</float_array>
                      <technique_common><accessor source="#prim-uv2-arr" count="3" stride="2"/></technique_common>
                    </source>
                    <vertices id="verts">
                      <input semantic="POSITION" source="#pos-src"/>
                      <input semantic="TEXCOORD" source="#vert-uv-src"/>
                    </vertices>
                    <triangles count="1">
                      <input semantic="VERTEX" source="#verts" offset="0"/>
                      <input semantic="TEXCOORD" source="#prim-uv-src" offset="1" set="0"/>
                      <input semantic="TEXCOORD" source="#prim-uv2-src" offset="2" set="1"/>
                      <p>0 0 0  1 1 1  2 2 2</p>
                    </triangles>
                  </mesh>
                </geometry>
              </library_geometries>
            </COLLADA>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val encoderSubmesh = MeshUploadEncoder.parseCollada(dae, "uv_override.dae").submeshes.single()
        val converterSubmesh = ColladaToGltfConverter.convert(
            daeBytes = dae,
            fileName = "uv_override.dae",
            options = ColladaToGltfOptions(convertToYUp = false, applyUnitScale = false),
        ).parsedModel.submeshes.single()

        for (submesh in listOf(encoderSubmesh, converterSubmesh)) {
            assertEquals(0.25f, submesh.uvs[0], 1e-4f)
            assertEquals(0.75f, submesh.uvs[1], 1e-4f)
            assertEquals(0.5f, submesh.uvs[2], 1e-4f)
            assertEquals(0.5f, submesh.uvs[3], 1e-4f)
            assertEquals(0.9f, submesh.uvs[4], 1e-4f)
            assertEquals(0.1f, submesh.uvs[5], 1e-4f)
        }
    }

    @Test
    fun negativeVcountInPolylistStopsCleanlyForBothParsers() {
        val dae = """
            <?xml version="1.0" encoding="utf-8"?>
            <COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
              <asset>
                <up_axis>Y_UP</up_axis>
              </asset>
              <library_geometries>
                <geometry id="NegVcount-mesh" name="NegVcount">
                  <mesh>
                    <source id="pos-src">
                      <float_array id="pos-arr" count="12">0 0 0  1 0 0  0 1 0  1 1 0</float_array>
                      <technique_common><accessor source="#pos-arr" count="4" stride="3"/></technique_common>
                    </source>
                    <vertices id="verts">
                      <input semantic="POSITION" source="#pos-src"/>
                    </vertices>
                    <polylist count="3">
                      <input semantic="VERTEX" source="#verts" offset="0"/>
                      <vcount>3 -2 3</vcount>
                      <p>0 1 2  1 2 3</p>
                    </polylist>
                  </mesh>
                </geometry>
              </library_geometries>
            </COLLADA>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val encoderSubmesh = MeshUploadEncoder.parseCollada(dae, "neg_vcount.dae").submeshes.single()
        val converterSubmesh = ColladaToGltfConverter.convert(
            daeBytes = dae,
            fileName = "neg_vcount.dae",
            options = ColladaToGltfOptions(convertToYUp = false, applyUnitScale = false),
        ).parsedModel.submeshes.single()

        for (submesh in listOf(encoderSubmesh, converterSubmesh)) {
            assertEquals(3, submesh.positions.size / 3)
            assertEquals(3, submesh.indices.size)
        }
    }
}
