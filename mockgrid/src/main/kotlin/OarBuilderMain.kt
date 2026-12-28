import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.mock.FaceSpec
import app.linkpoint.core.mock.Wire
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.ExtendedMeshFlags
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.PARAMS_RENDER_MATERIAL
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.renderMaterialPayload
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import kotlin.io.encoding.Base64
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Writes deterministic, self-contained OpenSim region archives (OAR).
 *
 * Legacy default test OAR (15 objects, 6 embedded assets, 1 parcel):
 *   ./gradlew :mockgrid:runOar --args="/tmp/linkpoint-test.oar"
 *
 * Reference workload profiles:
 *   ./gradlew :mockgrid:runOar --args="--profile sparse-baseline --seed 1337 /tmp/sparse.oar"
 *   ./gradlew :mockgrid:runOar --args="--profile dense-pbr --seed 1337 /tmp/dense-pbr.oar"
 *   ./gradlew :mockgrid:runOar --args="--profile crowded-avatars --seed 1337 /tmp/crowded.oar"
 *   ./gradlew :mockgrid:runOar --args="--profile teleport-churn --seed 1337 --region-index 0 /tmp/churn-0.oar"
 */
internal const val DEFAULT_OAR_SEED: Long = 1337L
private const val DETERMINISTIC_MTIME_SECONDS: Long = 1700000000L

internal enum class OarWorkloadProfile(
    val cliName: String,
    val description: String,
) {
    DEFAULT("default", "Legacy 15-object protocol verification OAR"),
    SPARSE_BASELINE("sparse-baseline", "Low-object baseline region with basic prims, minimal textures, and one parcel"),
    DENSE_PBR("dense-pbr", "High-density region with multi-LOD meshes, complex prims, linksets, and glTF PBR materials"),
    CROWDED_AVATARS("crowded-avatars", "Avatar gathering region with rigged meshes, BoM wearables, and Animesh objects"),
    TELEPORT_CHURN("teleport-churn", "Multi-region teleport workload with region-disjoint textures for cache turnover"),
    ;

    companion object {
        val CANONICAL: List<OarWorkloadProfile> =
            listOf(SPARSE_BASELINE, DENSE_PBR, CROWDED_AVATARS, TELEPORT_CHURN)

        fun fromCliName(raw: String): OarWorkloadProfile = entries.firstOrNull { it.cliName.equals(raw.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException(
                "Unknown OAR workload profile '$raw'. Expected one of: ${entries.joinToString(", ") { it.cliName }}",
            )
    }
}

internal data class OarBuildConfig(
    val out: File,
    val profile: OarWorkloadProfile = OarWorkloadProfile.DEFAULT,
    val seed: Long = DEFAULT_OAR_SEED,
    val regionIndex: Int = 0,
)

internal data class OarBuildResult(
    val profile: OarWorkloadProfile,
    val seed: Long,
    val regionIndex: Int,
    val rootObjectCount: Int,
    val totalPrimCount: Int,
    val assetCount: Int,
    val outputBytes: Long,
)

private fun id(n: Int) = UUID.fromString("a0a0a0a0-0000-4000-8000-%012d".format(n))

private fun deterministicUuid(key: String): UUID = UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8))

private val TEX_CHECKER = id(1)
private val TEX_PLASMA = id(2)
private val TEX_SCULPT = id(3)
private val MESH_PYRAMID = id(10)
private val SOUND_TONE = id(20)
private val PARCEL_ID = UUID.fromString("a1a1a1a1-0000-4000-8000-000000000001")

// overwritten by --merge's default owner handling when absent
private val OWNER = UUID.fromString("61f927f7-4cab-4d62-9bd3-37d7d6968dd8")

private class Tar {
    val out = ByteArrayOutputStream()

    fun add(
        name: String,
        data: ByteArray,
        mtimeSeconds: Long = DETERMINISTIC_MTIME_SECONDS,
    ) {
        val h = ByteArray(512)

        fun put(
            off: Int,
            s: String,
        ) = s.toByteArray().copyInto(h, off)
        put(0, name)
        put(100, "0000644\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(data.size))
        put(136, "%011o\u0000".format(mtimeSeconds))
        put(156, "0")
        put(257, "ustar\u000000")
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        put(148, "%06o\u0000 ".format(h.sumOf { it.toInt() and 0xFF }))
        out.write(h)
        out.write(data)
        out.write(ByteArray((512 - data.size % 512) % 512))
    }

    fun finish(): ByteArray {
        out.write(ByteArray(1024))
        return out.toByteArray()
    }
}

private class Prim(
    val name: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val sx: Float = 1f,
    val sy: Float = 1f,
    val sz: Float = 1f,
    val profileCurve: Int = 1,
    val pathCurve: Int = 16,
    val hollow: Int = 0,
    val twist: Int = 0,
    val taper: Int = 0,
    val faces: ByteArray? = null,
    val sculpt: Pair<UUID, Int>? = null,
    val text: String = "",
    val particles: ByteArray? = null,
    val children: List<Prim> = emptyList(),
    /** (sound, gain, flags, radius): what the prim plays; flags 1 = loop. */
    val sound: Triple<UUID, Float, Pair<Int, Float>>? = null,
    /** Per-face glTF PBR material asset UUIDs encoded in ExtraParams PARAMS_RENDER_MATERIAL (0x80). */
    val materialIds: List<UUID> = emptyList(),
    /** When true, emits ExtraParams PARAMS_EXTENDED_MESH (0x70) with FLAG_ANIMESH. */
    val isAnimesh: Boolean = false,
)

private fun b64(b: ByteArray) = Base64.Default.encode(b)

private fun guid(u: UUID) = "<Guid>$u</Guid>"

private fun xmlEscape(s: String): String = s
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("'", "&apos;")

private fun vec(
    tag: String,
    x: Float,
    y: Float,
    z: Float,
) = "<$tag><X>$x</X><Y>$y</Y><Z>$z</Z></$tag>"

private fun buildExtraParams(p: Prim): ByteArray? {
    val blocks = ArrayList<Pair<Int, ByteArray>>()
    p.sculpt?.let { (tex, type) ->
        val data =
            ByteBuffer
                .allocate(17)
                .putLong(tex.mostSignificantBits)
                .putLong(tex.leastSignificantBits)
                .put(type.toByte())
                .array()
        blocks += 0x30 to data
    }
    if (p.isAnimesh) {
        val flagsBytes =
            ByteBuffer
                .allocate(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(ExtendedMeshFlags.FLAG_ANIMESH.toInt())
                .array()
        blocks += ExtendedMeshFlags.EXTRA_PARAM_EXTENDED_MESH to flagsBytes
    }
    if (p.materialIds.isNotEmpty()) {
        blocks += PARAMS_RENDER_MATERIAL to renderMaterialPayload(p.materialIds)
    }
    if (blocks.isEmpty()) return null
    val totalBytes = 1 + blocks.sumOf { 2 + 4 + it.second.size }
    val buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
    buf.put(blocks.size.toByte())
    for ((type, payload) in blocks) {
        buf.putShort(type.toShort())
        buf.putInt(payload.size)
        buf.put(payload)
    }
    return buf.array()
}

private fun part(
    p: Prim,
    rootPos: Triple<Float, Float, Float>,
    isRoot: Boolean,
    link: Int,
    uuidNamespace: String,
): String {
    val uuid = deterministicUuid("$uuidNamespace-prim-${p.name}")
    val shape = StringBuilder("<Shape>")
    shape.append("<ProfileCurve>${p.profileCurve}</ProfileCurve>")
    p.faces?.let { shape.append("<TextureEntry>${b64(it)}</TextureEntry>") }
    shape.append(
        "<PathBegin>0</PathBegin><PathCurve>${p.pathCurve}</PathCurve><PathEnd>0</PathEnd><PathRadiusOffset>0</PathRadiusOffset>",
    )
    shape.append(
        "<PathRevolutions>0</PathRevolutions><PathScaleX>100</PathScaleX><PathScaleY>100</PathScaleY><PathShearX>0</PathShearX><PathShearY>0</PathShearY><PathSkew>0</PathSkew>",
    )
    shape.append(
        "<PathTaperX>${p.taper}</PathTaperX><PathTaperY>${p.taper}</PathTaperY><PathTwist>${p.twist}</PathTwist><PathTwistBegin>${-p.twist}</PathTwistBegin>",
    )
    shape.append(
        "<PCode>9</PCode><ProfileBegin>0</ProfileBegin><ProfileEnd>0</ProfileEnd><ProfileHollow>${p.hollow}</ProfileHollow><State>0</State>",
    )
    shape.append(
        "<ProfileShape>${when (p.profileCurve and 7) {
            0 -> "Circle"
            1 -> "Square"
            2 -> "IsometricTriangle"
            3 -> "EquilateralTriangle"
            4 -> "RightTriangle"
            else -> "HalfCircle"
        }}</ProfileShape><HollowShape>Same</HollowShape>",
    )
    if (p.sculpt != null) {
        val (tex, type) = p.sculpt
        shape.append("<SculptTexture>${guid(tex)}</SculptTexture><SculptType>$type</SculptType>")
    } else {
        shape.append(
            "<SculptTexture><Guid>00000000-0000-0000-0000-000000000000</Guid></SculptTexture><SculptType>0</SculptType>",
        )
    }
    buildExtraParams(p)?.let { extra ->
        shape.append("<ExtraParams>${b64(extra)}</ExtraParams>")
    }
    shape.append("</Shape>")
    val pos =
        if (isRoot) {
            vec("OffsetPosition", rootPos.first, rootPos.second, rootPos.third)
        } else {
            vec("OffsetPosition", p.x, p.y, p.z)
        }
    return buildString {
        append(
            "<SceneObjectPart xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">",
        )
        append(
            "<AllowedDrop>false</AllowedDrop><CreatorID>${guid(OWNER)}</CreatorID><FolderID>${guid(uuid)}</FolderID><InventorySerial>0</InventorySerial><TaskInventory />",
        )
        append(
            "<UUID>${guid(uuid)}</UUID><LocalId>0</LocalId><Name>${xmlEscape(p.name)}</Name><Material>3</Material><PassTouches>false</PassTouches><RegionHandle>0</RegionHandle>",
        )
        append("<ScriptAccessPin>0</ScriptAccessPin>")
        append(vec("GroupPosition", rootPos.first, rootPos.second, rootPos.third))
        append(pos)
        append("<RotationOffset><X>0</X><Y>0</Y><Z>0</Z><W>1</W></RotationOffset>")
        append(vec("Velocity", 0f, 0f, 0f))
        append(vec("AngularVelocity", 0f, 0f, 0f))
        append(vec("Acceleration", 0f, 0f, 0f))
        append(
            "<Description /><Color><R>0</R><G>0</G><B>0</B><A>0</A></Color><Text>${xmlEscape(p.text)}</Text><SitName /><TouchName />",
        )
        append("<LinkNum>$link</LinkNum><ClickAction>0</ClickAction>")
        append(shape)
        append(vec("Scale", p.sx, p.sy, p.sz))
        append("<SitTargetOrientation><X>0</X><Y>0</Y><Z>0</Z><W>1</W></SitTargetOrientation>")
        append(vec("SitTargetPosition", 0f, 0f, 0f))
        append("<SitTargetOrientationLL><X>0</X><Y>0</Y><Z>0</Z><W>1</W></SitTargetOrientationLL>")
        append(vec("SitTargetPositionLL", 0f, 0f, 0f))
        append(
            "<ParentID>0</ParentID><CreationDate>$DETERMINISTIC_MTIME_SECONDS</CreationDate><Category>0</Category><SalePrice>0</SalePrice><ObjectSaleType>0</ObjectSaleType><OwnershipCost>0</OwnershipCost>",
        )
        append(
            "<GroupID>${guid(UUID(0, 0))}</GroupID><OwnerID>${guid(OWNER)}</OwnerID><LastOwnerID>${guid(OWNER)}</LastOwnerID>",
        )
        append(
            "<BaseMask>2147483647</BaseMask><OwnerMask>2147483647</OwnerMask><GroupMask>0</GroupMask><EveryoneMask>0</EveryoneMask><NextOwnerMask>2147483647</NextOwnerMask>",
        )
        append(
            "<Flags>None</Flags><CollisionSound>${guid(UUID(0, 0))}</CollisionSound><CollisionSoundVolume>0</CollisionSoundVolume>",
        )
        p.particles?.let { append("<ParticleSystem>${b64(it)}</ParticleSystem>") }
        p.sound?.let { (snd, gain, fr) ->
            append(
                "<SoundID>${guid(snd)}</SoundID><SoundGain>$gain</SoundGain><SoundFlags>${fr.first}</SoundFlags><SoundRadius>${fr.second}</SoundRadius>",
            )
        }
        append("</SceneObjectPart>")
    }
}

private fun group(
    p: Prim,
    uuidNamespace: String,
): String {
    val root = Triple(p.x, p.y, p.z)
    return buildString {
        append("<SceneObjectGroup><RootPart>")
        append(part(p, root, true, 0, uuidNamespace))
        append("</RootPart>")
        if (p.children.isEmpty()) {
            append("<OtherParts />")
        } else {
            append("<OtherParts>")
            p.children.forEachIndexed { i, c ->
                append("<Part>")
                append(part(c, root, false, i + 2, uuidNamespace))
                append("</Part>")
            }
            append("</OtherParts>")
        }
        append("</SceneObjectGroup>")
    }
}

private fun landData(
    parcelId: UUID,
    parcelName: String,
    mediaTextureId: UUID,
): String {
    val bitmap = b64(ByteArray(512) { 0xFF.toByte() }) // 64 x 64 four-metre cells, all ours

    // Unlike object files, parcel files hold plain UUID text, "true"/"false" booleans and a named status.
    fun u(x: UUID) = x.toString()
    return "<?xml version=\"1.0\" encoding=\"utf-8\"?><LandData>" +
        "<Area>65536</Area><AuctionID>0</AuctionID><AuthBuyerID>${u(UUID(0, 0))}</AuthBuyerID>" +
        "<Category>-1</Category><ClaimDate>$DETERMINISTIC_MTIME_SECONDS</ClaimDate><ClaimPrice>0</ClaimPrice>" +
        "<GlobalID>${u(parcelId)}</GlobalID><GroupID>${u(UUID(0, 0))}</GroupID><IsGroupOwned>false</IsGroupOwned><Bitmap>$bitmap</Bitmap>" +
        "<Description>Parcel with test media</Description><Flags>64</Flags><LandingType>0</LandingType>" +
        "<Name>${xmlEscape(parcelName)}</Name><Status>0</Status><LocalID>1</LocalID>" +
        "<MediaAutoScale>1</MediaAutoScale><MediaID>${u(mediaTextureId)}</MediaID>" +
        "<MediaURL>http://media.test/linkpoint-clip.mp4</MediaURL>" +
        "<MusicURL>http://radio.test/linkpoint-stream.mp3</MusicURL>" +
        "<MediaDesc>Linkpoint test media</MediaDesc><MediaType>video/mp4</MediaType>" +
        "<MediaW>320</MediaW><MediaH>240</MediaH><MediaLoop>true</MediaLoop>" +
        "<OwnerID>${u(OWNER)}</OwnerID><PassHours>0</PassHours><PassPrice>0</PassPrice><SalePrice>0</SalePrice>" +
        "<SnapshotID>${u(UUID(0, 0))}</SnapshotID>" +
        "<UserLocation>&lt;128, 128, 25&gt;</UserLocation><UserLookAt>&lt;1, 0, 0&gt;</UserLookAt><Dwell>0</Dwell><OtherCleanTime>0</OtherCleanTime></LandData>"
}

private fun bundledResource(name: String): ByteArray = object {}.javaClass.getResourceAsStream("/mock/$name")?.readBytes()
    ?: error("Missing bundled mock resource /mock/$name")

private fun proceduralJ2kTexture(
    seed: Long,
    tag: String,
    size: Int = 64,
    components: Int = 3,
): ByteArray {
    val rng = Random(seed xor (tag.hashCode().toLong() * 0x9E3779B97F4A7C15UL.toLong()))
    val rBase = rng.nextInt(180) + 40
    val gBase = rng.nextInt(180) + 40
    val bBase = rng.nextInt(180) + 40
    val freqX = rng.nextInt(4) + 1
    val freqY = rng.nextInt(4) + 1
    val tile = (rng.nextInt(3) + 1) * 4
    val pixels = ByteArray(size * size * components)
    var idx = 0
    for (y in 0 until size) {
        for (x in 0 until size) {
            val checker = (((x / tile) + (y / tile)) and 1) == 0
            val wave = ((x * freqX + y * freqY) * 255 / (size * (freqX + freqY))).coerceIn(0, 255)
            val r = if (checker) (rBase + wave / 3).coerceIn(0, 255) else (255 - rBase + wave / 4).coerceIn(0, 255)
            val g = if (checker) (gBase + (255 - wave) / 3).coerceIn(0, 255) else (gBase / 2 + wave / 2).coerceIn(0, 255)
            val b = if (checker) (bBase + wave / 4).coerceIn(0, 255) else (255 - bBase + wave / 5).coerceIn(0, 255)
            pixels[idx++] = r.toByte()
            pixels[idx++] = g.toByte()
            pixels[idx++] = b.toByte()
            if (components == 4) {
                pixels[idx++] = (if (checker) 255 else 180).toByte()
            }
        }
    }
    return J2kEncoder.encode(
        width = size,
        height = size,
        components = components,
        pixels = pixels,
        options = J2kEncodeOptions(maxDimension = size, resizeToPowerOfTwo = true),
    ).bytes
}

private fun deflateBytes(data: ByteArray): ByteArray {
    val deflater = Deflater()
    deflater.setInput(data)
    deflater.finish()
    val out = ByteArrayOutputStream()
    val buf = ByteArray(2048)
    while (!deflater.finished()) {
        val count = deflater.deflate(buf)
        if (count > 0) out.write(buf, 0, count)
    }
    deflater.end()
    return out.toByteArray()
}

private fun packU16Le(values: IntArray): ByteArray {
    val buf = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (v in values) buf.putShort(v.toShort())
    return buf.array()
}

/**
 * Generates a deterministic multi-LOD LLMesh binary with all four LOD blocks
 * (`high_lod`, `medium_lod`, `low_lod`, `lowest_lod`) that decodes cleanly through `LlMesh.decode`.
 */
private fun multiLodMesh(variant: Int): ByteArray {
    fun buildLodBlock(sides: Int): ByteArray {
        val verts = ArrayList<Triple<Float, Float, Float>>()
        val tris = ArrayList<Int>()
        val radiusTop =
            when (variant % 4) {
                0 -> 0.42f

                // column
                1 -> 0.10f

                // tapered obelisk
                2 -> 0.25f

                // faceted crystal
                else -> 0.35f // beveled pillar
            }
        val radiusBot = 0.45f
        val twistRad = (variant % 4) * 0.25f

        for (i in 0 until sides) {
            val a0 = (2.0 * PI * i / sides).toFloat()
            val a1 = (2.0 * PI * ((i + 1) % sides) / sides).toFloat()
            val b0x = cos(a0) * radiusBot
            val b0y = sin(a0) * radiusBot
            val b1x = cos(a1) * radiusBot
            val b1y = sin(a1) * radiusBot
            val t0x = cos(a0 + twistRad) * radiusTop
            val t0y = sin(a0 + twistRad) * radiusTop
            val t1x = cos(a1 + twistRad) * radiusTop
            val t1y = sin(a1 + twistRad) * radiusTop

            val base = verts.size
            verts += Triple(b0x, b0y, -0.5f)
            verts += Triple(b1x, b1y, -0.5f)
            verts += Triple(t0x, t0y, 0.5f)
            verts += Triple(t1x, t1y, 0.5f)
            tris += listOf(base, base + 1, base + 2, base + 1, base + 3, base + 2)
        }
        // Top and bottom caps
        val topCenter = verts.size
        verts += Triple(0f, 0f, 0.5f)
        val botCenter = verts.size
        verts += Triple(0f, 0f, -0.5f)
        for (i in 0 until sides) {
            val a0 = (2.0 * PI * i / sides).toFloat()
            val a1 = (2.0 * PI * ((i + 1) % sides) / sides).toFloat()
            val t0 = verts.size
            verts += Triple(cos(a0 + twistRad) * radiusTop, sin(a0 + twistRad) * radiusTop, 0.5f)
            verts += Triple(cos(a1 + twistRad) * radiusTop, sin(a1 + twistRad) * radiusTop, 0.5f)
            tris += listOf(topCenter, t0, t0 + 1)

            val b0 = verts.size
            verts += Triple(cos(a0) * radiusBot, sin(a0) * radiusBot, -0.5f)
            verts += Triple(cos(a1) * radiusBot, sin(a1) * radiusBot, -0.5f)
            tris += listOf(botCenter, b0 + 1, b0)
        }

        fun quant(v: Float): Int = (((v + 0.5f) / 1f) * 65535f).roundToInt().coerceIn(0, 65535)
        val pos = IntArray(verts.size * 3)
        for (i in verts.indices) {
            pos[i * 3] = quant(verts[i].first)
            pos[i * 3 + 1] = quant(verts[i].second)
            pos[i * 3 + 2] = quant(verts[i].third)
        }
        val submesh =
            listOf(
                mapOf(
                    "Position" to packU16Le(pos),
                    "TriangleList" to packU16Le(tris.toIntArray()),
                    "PositionDomain" to
                        mapOf(
                            "Min" to listOf(-0.5, -0.5, -0.5),
                            "Max" to listOf(0.5, 0.5, 0.5),
                        ),
                ),
            )
        return deflateBytes(LlsdBinary.encode(submesh))
    }

    val lodSpecs =
        listOf(
            "high_lod" to buildLodBlock(16),
            "medium_lod" to buildLodBlock(10),
            "low_lod" to buildLodBlock(6),
            "lowest_lod" to buildLodBlock(4),
        )
    val headerMap = LinkedHashMap<String, Any>()
    var offset = 0
    for ((name, block) in lodSpecs) {
        headerMap[name] = mapOf("offset" to offset, "size" to block.size)
        offset += block.size
    }
    val headerBytes = LlsdBinary.encode(headerMap)
    val out = ByteArrayOutputStream(headerBytes.size + offset)
    out.write(headerBytes)
    for ((_, block) in lodSpecs) out.write(block)
    return out.toByteArray()
}

private fun encodeGltfMaterialAsset(material: GltfMaterial): ByteArray = LlsdBinary.encode(
    mapOf(
        "version" to "1.1",
        "type" to GltfMaterial.ASSET_TYPE,
        "data" to material.toGltfJson(),
    ),
)

private data class WorkloadSpec(
    val prims: List<Prim>,
    val assets: Map<String, ByteArray>,
    val parcelId: UUID,
    val parcelName: String,
    val parcelMediaTextureId: UUID,
    val uuidNamespace: String,
)

private fun buildDefaultWorkloadSpec(): WorkloadSpec {
    val checker = Wire.textureEntry(FaceSpec(TEX_CHECKER, repeatU = 2f, repeatV = 2f))
    val plasma =
        Wire.textureEntry(
            FaceSpec(TEX_PLASMA),
            mapOf(
                1 to FaceSpec(TEX_CHECKER),
                2 to FaceSpec(color = floatArrayOf(1f, 0.2f, 0.2f, 1f)),
            ),
        )
    val glow = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.2f, 1f, 0.4f, 0.6f), fullbright = true, glow = 0.4f))
    val z = 30f
    val cx = 128f
    val cy = 128f
    val prims =
        listOf(
            Prim("Box", cx + 6, cy, z, 2f, 2f, 2f, faces = checker),
            Prim("Cylinder", cx + 6, cy + 4, z, 1.5f, 1.5f, 3f, profileCurve = 0, faces = plasma),
            Prim("Sphere", cx + 6, cy + 8, z, 2f, 2f, 2f, profileCurve = 5, pathCurve = 32, faces = checker),
            Prim("Torus", cx + 6, cy - 4, z, 3f, 3f, 1f, profileCurve = 0, pathCurve = 32, faces = plasma),
            Prim(
                "Hollow twisted box",
                cx + 6,
                cy - 8,
                z,
                2f,
                2f,
                4f,
                hollow = 50000,
                twist = 90,
                taper = 40,
                faces = plasma,
            ),
            Prim("Triangle prism", cx + 10, cy, z, 2f, 2f, 2f, profileCurve = 3, faces = checker),
            Prim("Glow cube (alpha)", cx + 10, cy + 4, z, 1.5f, 1.5f, 1.5f, faces = glow),
            Prim(
                "Sculpt sphere",
                cx + 10,
                cy - 4,
                z,
                3f,
                3f,
                3f,
                profileCurve = 0,
                sculpt = TEX_SCULPT to 1,
                faces = plasma,
            ),
            Prim(
                "LLMesh pyramid",
                cx + 10,
                cy + 8,
                z,
                3f,
                3f,
                3f,
                profileCurve = 0,
                sculpt = MESH_PYRAMID to 5,
                faces = checker,
            ),
            Prim(
                "Rigged limb mesh",
                cx + 10,
                cy - 8,
                z,
                1f,
                1f,
                3f,
                profileCurve = 0,
                sculpt = Wire.RIGGED_LIMB_ID to 5,
                faces = checker,
            ),
            // A looping speaker (audible within a 30 m cube) and a quiet chime that can only be heard from close by (3 m cube).
            Prim("Speaker", cx - 6, cy, z, 1f, 1f, 1f, faces = glow, sound = Triple(SOUND_TONE, 0.8f, 1 to 30f)),
            Prim("Chime", cx - 6, cy + 20, z, 0.5f, 0.5f, 0.5f, faces = glow, sound = Triple(SOUND_TONE, 1f, 1 to 3f)),
            Prim(
                "Linkset root",
                cx + 14,
                cy,
                z,
                2f,
                2f,
                1f,
                faces = checker,
                children =
                listOf(
                    Prim("Linkset child A", 0f, 0f, 1.5f, 1f, 1f, 2f, profileCurve = 0, faces = plasma),
                    Prim(
                        "Linkset child B",
                        1.5f,
                        0f,
                        0f,
                        1f,
                        1f,
                        1f,
                        profileCurve = 5,
                        pathCurve = 32,
                        faces = glow,
                    ),
                ),
            ),
            Prim("Sign", cx + 14, cy + 6, z, 1f, 1f, 1f, text = "Linkpoint test", faces = checker),
            Prim(
                "Particles",
                cx + 14,
                cy - 6,
                z,
                0.5f,
                0.5f,
                0.5f,
                faces = glow,
                particles = Wire.particleBlock(textureId = TEX_PLASMA),
            ),
        )
    val assets =
        linkedMapOf(
            "assets/${TEX_CHECKER}_texture.jp2" to bundledResource("checker.j2k"),
            "assets/${TEX_PLASMA}_texture.jp2" to bundledResource("tex_plasma.j2k"),
            "assets/${TEX_SCULPT}_texture.jp2" to bundledResource("sculpt_sphere.j2k"),
            "assets/${MESH_PYRAMID}_mesh.llmesh" to Wire.pyramidMesh(),
            "assets/${Wire.RIGGED_LIMB_ID}_mesh.llmesh" to Wire.riggedLimbMesh(),
            "assets/${SOUND_TONE}_sound.ogg" to bundledResource("tone.ogg"),
        )
    return WorkloadSpec(
        prims = prims,
        assets = assets,
        parcelId = PARCEL_ID,
        parcelName = "Linkpoint media parcel",
        parcelMediaTextureId = TEX_CHECKER,
        uuidNamespace = "default",
    )
}

private fun buildSparseBaselineSpec(
    seed: Long,
    regionIndex: Int,
): WorkloadSpec {
    val ns = "sparse-baseline-$seed-$regionIndex"
    val assets = LinkedHashMap<String, ByteArray>()
    val texIds =
        List(3) { i ->
            val u = deterministicUuid("$ns-tex-$i")
            assets["assets/${u}_texture.jp2"] = proceduralJ2kTexture(seed, "$ns-tex-$i", size = 64)
            u
        }
    val face0 = Wire.textureEntry(FaceSpec(texIds[0], repeatU = 2f, repeatV = 2f))
    val face1 = Wire.textureEntry(FaceSpec(texIds[1]))
    val face2 = Wire.textureEntry(FaceSpec(texIds[2], color = floatArrayOf(0.9f, 0.95f, 1f, 1f)))

    val cx = 128f
    val cy = 128f
    val z = 28f
    val prims =
        listOf(
            Prim("Baseline Floor", cx, cy, z - 2f, 24f, 24f, 0.5f, faces = face0),
            Prim("Baseline Box A", cx - 6f, cy - 4f, z, 2f, 2f, 2f, faces = face1),
            Prim("Baseline Box B", cx + 6f, cy - 4f, z, 2f, 2f, 2f, faces = face2),
            Prim("Baseline Cylinder", cx - 6f, cy + 4f, z, 1.5f, 1.5f, 3f, profileCurve = 0, faces = face1),
            Prim("Baseline Sphere", cx + 6f, cy + 4f, z, 2f, 2f, 2f, profileCurve = 5, pathCurve = 32, faces = face2),
            Prim("Baseline Torus", cx, cy + 8f, z, 2.5f, 2.5f, 0.8f, profileCurve = 0, pathCurve = 32, faces = face0),
            Prim("Baseline Pillar NW", cx - 10f, cy + 10f, z + 1f, 1f, 1f, 4f, faces = face0),
            Prim("Baseline Pillar NE", cx + 10f, cy + 10f, z + 1f, 1f, 1f, 4f, faces = face0),
            Prim("Baseline Pillar SW", cx - 10f, cy - 10f, z + 1f, 1f, 1f, 4f, faces = face0),
            Prim("Baseline Pillar SE", cx + 10f, cy - 10f, z + 1f, 1f, 1f, 4f, faces = face0),
            Prim(
                "Baseline Linkset",
                cx,
                cy - 8f,
                z,
                3f,
                1.5f,
                1f,
                faces = face1,
                children =
                listOf(
                    Prim("Baseline Linkset Top", 0f, 0f, 1.2f, 2f, 1f, 1f, faces = face2),
                    Prim("Baseline Linkset Cap", 0f, 0f, 2.2f, 1f, 1f, 0.5f, profileCurve = 0, faces = face0),
                ),
            ),
            Prim("Baseline Sign", cx, cy, z + 3f, 2f, 0.2f, 1f, text = "Sparse Baseline (seed=$seed)", faces = face2),
        )
    return WorkloadSpec(
        prims = prims,
        assets = assets,
        parcelId = deterministicUuid("$ns-parcel"),
        parcelName = "Sparse Baseline Parcel",
        parcelMediaTextureId = texIds[0],
        uuidNamespace = ns,
    )
}

private fun buildDensePbrSpec(
    seed: Long,
    regionIndex: Int,
): WorkloadSpec {
    val ns = "dense-pbr-$seed-$regionIndex"
    val assets = LinkedHashMap<String, ByteArray>()

    // 18 procedural J2K textures (used across TextureEntry and PBR material slots)
    val texIds =
        List(18) { i ->
            val u = deterministicUuid("$ns-tex-$i")
            val comps = if (i % 6 == 5) 4 else 3
            assets["assets/${u}_texture.jp2"] = proceduralJ2kTexture(seed, "$ns-tex-$i", size = 64, components = comps)
            u
        }

    // 4 distinct multi-LOD LLMesh assets
    val meshIds =
        List(4) { variant ->
            val u = deterministicUuid("$ns-mesh-$variant")
            assets["assets/${u}_mesh.llmesh"] = multiLodMesh(variant)
            u
        }

    // 1 sculpt map
    val sculptId = deterministicUuid("$ns-sculpt-0")
    assets["assets/${sculptId}_texture.jp2"] = bundledResource("sculpt_sphere.j2k")

    // 6 glTF 2.0 PBR materials referencing embedded textures
    val materialIds =
        List(6) { m ->
            val u = deterministicUuid("$ns-pbr-mat-$m")
            val baseTex = texIds[(m * 3) % texIds.size]
            val normalTex = texIds[(m * 3 + 1) % texIds.size]
            val mrTex = texIds[(m * 3 + 2) % texIds.size]
            val mat =
                GltfMaterial(
                    baseColor = floatArrayOf(0.85f, 0.75f + (m % 3) * 0.08f, 0.65f + (m % 2) * 0.2f, 1f),
                    metallicFactor = if (m % 2 == 0) 0.85f else 0.15f,
                    roughnessFactor = 0.2f + (m % 4) * 0.2f,
                    alphaMode = if (m == 5) AlphaMode.BLEND else AlphaMode.OPAQUE,
                    textures =
                    mapOf(
                        TextureSlot.BASE_COLOR to baseTex,
                        TextureSlot.NORMAL to normalTex,
                        TextureSlot.METALLIC_ROUGHNESS to mrTex,
                    ),
                )
            assets["assets/${u}_prmat.dat"] = encodeGltfMaterialAsset(mat)
            u
        }

    val prims = ArrayList<Prim>()
    val startX = 92f
    val startY = 92f
    val baseZ = 28f

    // 10x10 dense grid = 100 root objects (mix of multi-LOD meshes, complex prims, sculpts, and PBR materials)
    for (row in 0 until 10) {
        for (col in 0 until 10) {
            val idx = row * 10 + col
            val x = startX + col * 7.5f
            val y = startY + row * 7.5f
            val z = baseZ + (idx % 3) * 1.5f
            val texA = texIds[idx % texIds.size]
            val texB = texIds[(idx + 5) % texIds.size]
            val matId = materialIds[idx % materialIds.size]
            val faceEntry =
                Wire.textureEntry(
                    FaceSpec(texA, repeatU = 2f, repeatV = 2f),
                    mapOf(1 to FaceSpec(texB)),
                )
            val prim =
                when (idx % 5) {
                    0 ->
                        Prim(
                            name = "DenseMesh_${row}_$col",
                            x = x,
                            y = y,
                            z = z,
                            sx = 2.2f,
                            sy = 2.2f,
                            sz = 3.2f,
                            profileCurve = 0,
                            sculpt = meshIds[idx % meshIds.size] to 5,
                            faces = faceEntry,
                            materialIds = listOf(matId),
                        )

                    1 ->
                        Prim(
                            name = "DenseTwisted_${row}_$col",
                            x = x,
                            y = y,
                            z = z,
                            sx = 1.8f,
                            sy = 1.8f,
                            sz = 3.5f,
                            hollow = 40000,
                            twist = 60,
                            taper = 30,
                            faces = faceEntry,
                            materialIds = listOf(matId),
                        )

                    2 ->
                        Prim(
                            name = "DenseTorus_${row}_$col",
                            x = x,
                            y = y,
                            z = z,
                            sx = 2.4f,
                            sy = 2.4f,
                            sz = 1.0f,
                            profileCurve = 0,
                            pathCurve = 32,
                            faces = faceEntry,
                            materialIds = listOf(matId),
                        )

                    3 ->
                        Prim(
                            name = "DenseSculpt_${row}_$col",
                            x = x,
                            y = y,
                            z = z,
                            sx = 2.0f,
                            sy = 2.0f,
                            sz = 2.0f,
                            profileCurve = 0,
                            sculpt = sculptId to 1,
                            faces = faceEntry,
                        )

                    else ->
                        Prim(
                            name = "DensePbrBox_${row}_$col",
                            x = x,
                            y = y,
                            z = z,
                            sx = 2.0f,
                            sy = 2.0f,
                            sz = 2.0f,
                            faces = faceEntry,
                            materialIds = listOf(matId),
                        )
                }
            prims += prim
        }
    }

    // 20 multi-child linksets (3 prims each = 60 more prims, total 160 prims across 120 root objects)
    for (i in 0 until 20) {
        val x = 84f + (i % 10) * 9f
        val y = if (i < 10) 82f else 172f
        val z = baseZ
        val texA = texIds[(i * 2) % texIds.size]
        val texB = texIds[(i * 2 + 1) % texIds.size]
        val matId = materialIds[i % materialIds.size]
        val meshId = meshIds[i % meshIds.size]
        prims +=
            Prim(
                name = "DenseLinkset_$i",
                x = x,
                y = y,
                z = z,
                sx = 2.5f,
                sy = 2.5f,
                sz = 1.0f,
                faces = Wire.textureEntry(FaceSpec(texA)),
                materialIds = listOf(matId),
                children =
                listOf(
                    Prim(
                        name = "DenseLinkset_${i}_MeshChild",
                        x = 0f,
                        y = 0f,
                        z = 1.8f,
                        sx = 1.6f,
                        sy = 1.6f,
                        sz = 2.0f,
                        profileCurve = 0,
                        sculpt = meshId to 5,
                        faces = Wire.textureEntry(FaceSpec(texB)),
                        materialIds = listOf(matId),
                    ),
                    Prim(
                        name = "DenseLinkset_${i}_SphereChild",
                        x = 0f,
                        y = 0f,
                        z = 3.4f,
                        sx = 1.0f,
                        sy = 1.0f,
                        sz = 1.0f,
                        profileCurve = 5,
                        pathCurve = 32,
                        faces = Wire.textureEntry(FaceSpec(texA, fullbright = true, glow = 0.25f)),
                    ),
                ),
            )
    }

    return WorkloadSpec(
        prims = prims,
        assets = assets,
        parcelId = deterministicUuid("$ns-parcel"),
        parcelName = "Dense PBR & Mesh Benchmark Parcel",
        parcelMediaTextureId = texIds[0],
        uuidNamespace = ns,
    )
}

private fun buildCrowdedAvatarsSpec(
    seed: Long,
    regionIndex: Int,
): WorkloadSpec {
    val ns = "crowded-avatars-$seed-$regionIndex"
    val assets = LinkedHashMap<String, ByteArray>()

    // 10 deterministic textures (plaza surfaces + BoM/wearable skin/clothing bake textures)
    val texIds =
        List(10) { i ->
            val u = deterministicUuid("$ns-bom-tex-$i")
            assets["assets/${u}_texture.jp2"] = proceduralJ2kTexture(seed, "$ns-bom-tex-$i", size = 64)
            u
        }

    // 4 rigged LLMesh assets using standard Second Life skeleton joints
    val jointSets =
        listOf(
            listOf("mShoulderLeft", "mElbowLeft", "mWristLeft", "mHandThumb1Left"),
            listOf("mShoulderRight", "mElbowRight", "mWristRight", "mHandThumb1Right"),
            listOf("mPelvis", "mTorso", "mChest", "mNeck"),
            listOf("mHipLeft", "mKneeLeft", "mAnkleLeft", "mFootLeft"),
        )
    val riggedMeshIds =
        jointSets.mapIndexed { i, joints ->
            val u = if (i == 0) Wire.RIGGED_LIMB_ID else deterministicUuid("$ns-rigged-mesh-$i")
            assets["assets/${u}_mesh.llmesh"] = Wire.riggedLimbMesh(jointNames = joints)
            u
        }

    // 1 looping ambient sound
    val soundId = deterministicUuid("$ns-ambient-sound")
    assets["assets/${soundId}_sound.ogg"] = bundledResource("tone.ogg")

    val cx = 128f
    val cy = 128f
    val z = 28f
    val prims = ArrayList<Prim>()

    // Gathering plaza floor & stage linkset
    prims += Prim("Crowd Plaza Deck", cx, cy, z - 2f, 36f, 36f, 0.5f, faces = Wire.textureEntry(FaceSpec(texIds[0], repeatU = 6f, repeatV = 6f)))
    prims +=
        Prim(
            name = "Crowd Stage",
            x = cx,
            y = cy + 12f,
            z = z - 1f,
            sx = 12f,
            sy = 6f,
            sz = 1f,
            faces = Wire.textureEntry(FaceSpec(texIds[1])),
            children =
            listOf(
                Prim("Stage Backdrop", 0f, 2.5f, 3f, 12f, 0.3f, 5f, faces = Wire.textureEntry(FaceSpec(texIds[2]))),
                Prim("Stage Banner", 0f, 2.2f, 5.8f, 8f, 0.2f, 1f, text = "Crowded Avatar & Animesh Benchmark", faces = Wire.textureEntry(FaceSpec(texIds[3]))),
            ),
        )

    // 8 Animesh rigged figures arranged around the plaza
    for (i in 0 until 8) {
        val angle = (2.0 * PI * i / 8.0).toFloat()
        val ax = cx + cos(angle) * 9f
        val ay = cy + sin(angle) * 9f
        val meshId = riggedMeshIds[i % riggedMeshIds.size]
        val texId = texIds[(i + 2) % texIds.size]
        prims +=
            Prim(
                name = "AnimeshFigure_$i",
                x = ax,
                y = ay,
                z = z,
                sx = 1.0f,
                sy = 1.0f,
                sz = 2.2f,
                profileCurve = 0,
                sculpt = meshId to 5,
                faces = Wire.textureEntry(FaceSpec(texId)),
                text = "Animesh #$i",
                isAnimesh = true,
            )
    }

    // 8 rigged attachment display mannequins (BoM/wearable texture sets + rigged meshes)
    for (i in 0 until 8) {
        val angle = (2.0 * PI * (i + 0.5) / 8.0).toFloat()
        val rx = cx + cos(angle) * 14f
        val ry = cy + sin(angle) * 14f
        val meshId = riggedMeshIds[i % riggedMeshIds.size]
        val texId = texIds[(i + 4) % texIds.size]
        prims +=
            Prim(
                name = "RiggedAttachmentStand_$i",
                x = rx,
                y = ry,
                z = z,
                sx = 1.2f,
                sy = 1.2f,
                sz = 2.4f,
                profileCurve = 0,
                sculpt = meshId to 5,
                faces = Wire.textureEntry(FaceSpec(texId)),
            )
    }

    // Seating benches & ambient sound emitter
    for (i in 0 until 4) {
        val bx = cx + (if (i % 2 == 0) -12f else 12f)
        val by = cy + (if (i < 2) -10f else 4f)
        prims += Prim("Plaza Bench $i", bx, by, z - 1f, 3.5f, 1f, 0.7f, faces = Wire.textureEntry(FaceSpec(texIds[(i + 6) % texIds.size])))
    }
    prims +=
        Prim(
            name = "Plaza Ambient Speaker",
            x = cx,
            y = cy + 12f,
            z = z + 2f,
            sx = 0.8f,
            sy = 0.8f,
            sz = 0.8f,
            faces = Wire.textureEntry(FaceSpec(texIds[9], fullbright = true, glow = 0.2f)),
            sound = Triple(soundId, 0.5f, 1 to 25f),
        )

    return WorkloadSpec(
        prims = prims,
        assets = assets,
        parcelId = deterministicUuid("$ns-parcel"),
        parcelName = "Crowded Avatars & Animesh Plaza",
        parcelMediaTextureId = texIds[0],
        uuidNamespace = ns,
    )
}

private fun buildTeleportChurnSpec(
    seed: Long,
    regionIndex: Int,
): WorkloadSpec {
    val ns = "teleport-churn-$seed-r$regionIndex"
    val assets = LinkedHashMap<String, ByteArray>()

    // 28 distinct region-disjoint procedural J2K textures per region (regionIndex is baked into UUID + pixels)
    val texIds =
        List(28) { i ->
            val u = deterministicUuid("$ns-tex-$i")
            assets["assets/${u}_texture.jp2"] = proceduralJ2kTexture(seed + regionIndex * 9973L, "$ns-tex-$i", size = 64)
            u
        }

    // 2 region-specific multi-LOD meshes
    val meshIds =
        List(2) { m ->
            val u = deterministicUuid("$ns-mesh-$m")
            assets["assets/${u}_mesh.llmesh"] = multiLodMesh(regionIndex * 2 + m)
            u
        }

    val prims = ArrayList<Prim>()
    val cx = 128f
    val cy = 128f
    val z = 28f

    // 28 textured gallery billboards/pillars around the landing pad so every region texture is streamed immediately
    for (i in texIds.indices) {
        val ring = i / 14
        val slot = i % 14
        val angle = (2.0 * PI * slot / 14.0).toFloat()
        val radius = 10f + ring * 7f
        val px = cx + cos(angle) * radius
        val py = cy + sin(angle) * radius
        val pz = z + ring * 1.5f
        val nextTex = texIds[(i + 1) % texIds.size]
        val faceEntry =
            Wire.textureEntry(
                FaceSpec(texIds[i]),
                mapOf(1 to FaceSpec(nextTex)),
            )
        prims +=
            if (i % 7 == 0) {
                Prim(
                    name = "ChurnMesh_R${regionIndex}_$i",
                    x = px,
                    y = py,
                    z = pz,
                    sx = 2f,
                    sy = 2f,
                    sz = 3f,
                    profileCurve = 0,
                    sculpt = meshIds[(i / 7) % meshIds.size] to 5,
                    faces = faceEntry,
                )
            } else {
                Prim(
                    name = "ChurnPanel_R${regionIndex}_$i",
                    x = px,
                    y = py,
                    z = pz,
                    sx = 2.5f,
                    sy = 0.5f,
                    sz = 2.5f,
                    faces = faceEntry,
                )
            }
    }

    prims +=
        Prim(
            name = "ChurnLandingBeacon_R$regionIndex",
            x = cx,
            y = cy,
            z = z + 4f,
            sx = 1.5f,
            sy = 1.5f,
            sz = 1.5f,
            text = "Teleport Churn Region #$regionIndex",
            faces = Wire.textureEntry(FaceSpec(texIds[0], fullbright = true, glow = 0.3f)),
        )

    return WorkloadSpec(
        prims = prims,
        assets = assets,
        parcelId = deterministicUuid("$ns-parcel"),
        parcelName = "Teleport Churn Parcel R$regionIndex",
        parcelMediaTextureId = texIds[0],
        uuidNamespace = ns,
    )
}

internal fun parseOarArgs(args: Array<String>): OarBuildConfig {
    var profile = OarWorkloadProfile.DEFAULT
    var seed = DEFAULT_OAR_SEED
    var regionIndex = 0
    var outputPath: String? = null
    var i = 0
    while (i < args.size) {
        when (val arg = args[i]) {
            "--profile" -> {
                i++
                require(i < args.size) { "--profile requires a value" }
                profile = OarWorkloadProfile.fromCliName(args[i])
            }

            "--seed" -> {
                i++
                require(i < args.size) { "--seed requires a numeric value" }
                seed = args[i].toLongOrNull() ?: throw IllegalArgumentException("Invalid --seed value '${args[i]}'")
            }

            "--region-index" -> {
                i++
                require(i < args.size) { "--region-index requires an integer value" }
                regionIndex =
                    args[i].toIntOrNull()?.takeIf { it >= 0 }
                        ?: throw IllegalArgumentException("Invalid --region-index value '${args[i]}'")
            }

            "--output", "-o" -> {
                i++
                require(i < args.size) { "$arg requires a file path" }
                outputPath = args[i]
            }

            else -> {
                if (arg.startsWith("--")) {
                    throw IllegalArgumentException("Unknown argument: $arg")
                }
                outputPath = arg
            }
        }
        i++
    }
    val outFile = File(outputPath ?: "linkpoint-${profile.cliName}.oar")
    return OarBuildConfig(out = outFile, profile = profile, seed = seed, regionIndex = regionIndex)
}

fun main(args: Array<String>) {
    val config = parseOarArgs(args)
    val result = buildWorkloadOar(config)
    println(
        "wrote ${config.out.absolutePath} (${result.outputBytes} bytes, profile=${result.profile.cliName}, " +
            "seed=${result.seed}, regionIndex=${result.regionIndex}, objects=${result.rootObjectCount}, " +
            "prims=${result.totalPrimCount}, assets=${result.assetCount})",
    )
}

internal fun buildTestOar(out: File): Int = buildWorkloadOar(OarBuildConfig(out = out, profile = OarWorkloadProfile.DEFAULT)).rootObjectCount

internal fun buildWorkloadOar(config: OarBuildConfig): OarBuildResult {
    val spec =
        when (config.profile) {
            OarWorkloadProfile.DEFAULT -> buildDefaultWorkloadSpec()
            OarWorkloadProfile.SPARSE_BASELINE -> buildSparseBaselineSpec(config.seed, config.regionIndex)
            OarWorkloadProfile.DENSE_PBR -> buildDensePbrSpec(config.seed, config.regionIndex)
            OarWorkloadProfile.CROWDED_AVATARS -> buildCrowdedAvatarsSpec(config.seed, config.regionIndex)
            OarWorkloadProfile.TELEPORT_CHURN -> buildTeleportChurnSpec(config.seed, config.regionIndex)
        }
    val archiveId = deterministicUuid("archive-${config.profile.cliName}-${config.seed}-${config.regionIndex}")
    val tar = Tar()
    tar.add(
        "archive.xml",
        "<archive major_version=\"0\" minor_version=\"8\"><creation_info><datetime>$DETERMINISTIC_MTIME_SECONDS</datetime><id>$archiveId</id></creation_info><region_info><is_megaregion>false</is_megaregion></region_info></archive>"
            .toByteArray(),
    )
    for (p in spec.prims) {
        val uuid = deterministicUuid("${spec.uuidNamespace}-prim-${p.name}")
        tar.add(
            "objects/${p.name.replace(' ', '_')}_${p.x.toInt()}-${p.y.toInt()}-${p.z.toInt()}__$uuid.xml",
            ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" + group(p, spec.uuidNamespace)).toByteArray(),
        )
    }
    for ((entryName, payload) in spec.assets) {
        tar.add(entryName, payload)
    }
    tar.add(
        "landdata/${spec.parcelId}.xml",
        landData(spec.parcelId, spec.parcelName, spec.parcelMediaTextureId).toByteArray(),
    )
    config.out.parentFile?.let { parent ->
        if (!parent.exists()) {
            val _ = parent.mkdirs()
        }
    }
    config.out.outputStream().use { f -> GZIPOutputStream(f).use { it.write(tar.finish()) } }
    val totalPrims = spec.prims.sumOf { 1 + it.children.size }
    return OarBuildResult(
        profile = config.profile,
        seed = config.seed,
        regionIndex = config.regionIndex,
        rootObjectCount = spec.prims.size,
        totalPrimCount = totalPrims,
        assetCount = spec.assets.size,
        outputBytes = config.out.length(),
    )
}
