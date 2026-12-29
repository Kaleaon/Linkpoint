package app.linkpoint.core.scene

import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import java.util.UUID

/**
 * Decodes the simulator's object messages into [ObjectChange]s. Layouts follow the official
 * message template and the open-source libopenmetaverse decoder.
 */
object ObjectDecoder {
    private const val CUT = 0.00002f

    val MESSAGE_IDS = setOf(Msg.ObjectUpdate, Msg.ObjectUpdateCompressed, Msg.ObjectUpdateCached, Msg.ImprovedTerseObjectUpdate, Msg.KillObject)

    fun decode(id: Int, body: ByteArray): List<ObjectChange> = try {
        when (id) {
            Msg.ObjectUpdate -> full(body)
            Msg.ObjectUpdateCompressed -> compressed(body)
            Msg.ImprovedTerseObjectUpdate -> terse(body)
            Msg.ObjectUpdateCached -> cached(body)
            Msg.KillObject -> kill(body)
            else -> emptyList()
        }
    } catch (_: IllegalArgumentException) {
        emptyList() // truncated or malformed: drop the message rather than guess
    } catch (_: IndexOutOfBoundsException) {
        emptyList()
    }

    private fun kill(body: ByteArray): List<ObjectChange> {
        val r = WireReader(body)
        return List(r.u8()) { ObjectChange.Killed(r.u32()) }
    }

    private fun cached(body: ByteArray): List<ObjectChange> {
        val r = WireReader(body)
        r.u64()
        r.u16()
        val n = r.u8()
        val entries = List(n) {
            CachedObjectRef(
                localId = r.u32(),
                crc = r.u32(),
                updateFlags = r.u32(),
            )
        }
        return if (entries.isEmpty()) emptyList() else listOf(ObjectChange.NeedsFull(entries))
    }

    private fun full(body: ByteArray): List<ObjectChange> {
        val r = WireReader(body)
        r.u64()
        r.u16()
        val n = r.u8()
        val out = ArrayList<ObjectChange>(n)
        repeat(n) {
            val localId = r.u32()
            val state = r.u8()
            val fullId = r.uuid()
            val crc = r.u32()
            val pcode = r.u8()
            r.u8()
            val clickAction = r.u8()
            val scale = vec(r.vec3())
            val motion = r.bin1()
            val parent = r.u32()
            val flags = r.u32()
            val pathCurve = r.u8()
            val profileCurve = r.u8()
            val pathBegin = r.u16()
            val pathEnd = r.u16()
            val pathScaleX = r.u8()
            val pathScaleY = r.u8()
            val shearX = r.u8().toByte().toInt()
            val shearY = r.u8().toByte().toInt()
            val twist = r.u8().toByte().toInt()
            val twistBegin = r.u8().toByte().toInt()
            val radius = r.u8().toByte().toInt()
            val taperX = r.u8().toByte().toInt()
            val taperY = r.u8().toByte().toInt()
            val revolutions = r.u8()
            val skew = r.u8().toByte().toInt()
            val profileBegin = r.u16()
            val profileEnd = r.u16()
            val hollow = r.u16()
            val te = r.bin2()
            val taBytes = r.bin1() // texture entry, texture animation
            val nameValueBytes = r.bin2()
            val dataBytes = r.bin2() // name values, data
            val treeSpecies = if (PCode.isFoliage(pcode) && dataBytes.isNotEmpty()) {
                dataBytes[0].toInt() and 0xFF
            } else {
                null
            }
            val attachItemId = parseAttachItemId(nameValueBytes)
            val text = r.str1()
            val textColorBytes = r.bytes(4)
            val textColor = if (text.isNotEmpty()) {
                packRgbaToArgb(textColorBytes)
            } else {
                SimObject.DEFAULT_TEXT_COLOR
            }
            val mediaUrl = r.str1() // text, text colour, media url (the x-mv: version string, design §6 Phase 5)
            val ps = r.bin1()
            val extra = r.bin1()
            val soundId = r.uuid()
            val soundOwner = r.uuid()
            val soundGain = r.f32()
            val soundFlags = r.u8()
            val soundRadius = r.f32()
            r.u8()
            r.vec3()
            r.vec3() // joint

            val m = motionBlock(motion)
            val ex = parseExtra(extra)
            out += ObjectChange.Full(
                SimObject(
                    localId = localId, fullId = fullId, parentId = parent, attachmentPoint = AttachmentPoint.fromState(state), attachItemId = attachItemId, pcode = pcode, treeSpecies = treeSpecies, clickAction = clickAction, scale = scale,
                    position = m.position ?: Vec3.ZERO, rotation = m.rotation ?: Quat.IDENTITY,
                    velocity = m.velocity, acceleration = m.acceleration, angularVelocity = m.angularVelocity,
                    collisionPlane = m.collisionPlane,
                    params = PrimParams(
                        pathCurve, profileCurve,
                        pathBegin * CUT, (50000 - pathEnd) * CUT,
                        (200 - pathScaleX) * 0.01f, (200 - pathScaleY) * 0.01f,
                        shearX * 0.01f, shearY * 0.01f, twist * 0.01f, twistBegin * 0.01f, radius * 0.01f,
                        taperX * 0.01f, taperY * 0.01f, revolutions * 0.015f + 1f, skew * 0.01f,
                        profileBegin * CUT, (50000 - profileEnd) * CUT, hollow * CUT,
                    ),
                    textures = TextureEntry.parse(te), materialIds = ex.materialIds, light = ex.light, lightImage = ex.lightImage,
                    reflectionProbe = ex.reflectionProbe,
                    sculpt = ex.sculpt, hasFlexible = ex.flexible, flexible = ex.flexibleParams,
                    textureAnim = if (taBytes.isNotEmpty()) TextureAnimParams.parse(taBytes) else null,
                    isAnimesh = ex.isAnimesh,
                    mediaVersion = mediaUrl.ifEmpty { null },
                    text = text.ifEmpty { null },
                    textColor = textColor,
                    particles = if (ps.isNotEmpty()) ParticleParams.parse(ps) else null,
                    updateFlags = flags,
                    sound = sound(soundId, soundGain, soundFlags, soundRadius, soundOwner),
                    crc = crc,
                ),
            )
        }
        return out
    }

    private fun terse(body: ByteArray): List<ObjectChange> {
        val r = WireReader(body)
        r.u64()
        r.u16()
        val n = r.u8()
        val out = ArrayList<ObjectChange>(n)
        repeat(n) {
            val d = r.bin1()
            val te = r.bin2()
            val c = Bytes(d)
            val localId = c.u32()
            val state = c.u8()
            val avatar = c.u8() != 0
            val collisionPlane = if (avatar) Vec4(c.f32(), c.f32(), c.f32(), c.f32()) else null
            val pos = Vec3(c.f32(), c.f32(), c.f32())
            val vel = Vec3(c.u16f(-128f, 128f), c.u16f(-128f, 128f), c.u16f(-128f, 128f))
            val acc = Vec3(c.u16f(-64f, 64f), c.u16f(-64f, 64f), c.u16f(-64f, 64f))
            val rot = Quat(c.u16f(-1f, 1f), c.u16f(-1f, 1f), c.u16f(-1f, 1f), c.u16f(-1f, 1f)).normalized()
            val angVel = if (c.pos + 6 <= d.size) {
                Vec3(c.u16f(-64f, 64f), c.u16f(-64f, 64f), c.u16f(-64f, 64f))
            } else {
                Vec3.ZERO
            }
            val tex = if (te.size > 4) TextureEntry.parse(te, 4, te.size - 4) else null
            out += ObjectChange.Motion(
                localId = localId,
                position = pos,
                rotation = rot,
                isAvatar = avatar,
                textures = tex,
                velocity = vel,
                acceleration = acc,
                angularVelocity = angVel,
                collisionPlane = collisionPlane,
                attachmentPoint = AttachmentPoint.fromState(state),
            )
        }
        return out
    }

    private fun compressed(body: ByteArray): List<ObjectChange> {
        val r = WireReader(body)
        r.u64()
        r.u16()
        val n = r.u8()
        val out = ArrayList<ObjectChange>(n)
        repeat(n) {
            val updateFlags = r.u32()
            val data = r.bin2()
            parseCompressed(data, updateFlags)?.let { out += ObjectChange.Full(it) }
        }
        return out
    }

    private fun parseCompressed(d: ByteArray, updateFlags: Long): SimObject? {
        val c = Bytes(d)
        try {
            val fullId = c.uuid()
            val localId = c.u32()
            val pcode = c.u8()
            val state = c.u8()
            val crc = c.u32()
            c.u8()
            val clickAction = c.u8() // material, click action
            val scale = Vec3(c.f32(), c.f32(), c.f32())
            val pos = Vec3(c.f32(), c.f32(), c.f32())
            val rot = Quat.fromPacked(c.f32(), c.f32(), c.f32())
            val flags = c.u32()
            val ownerId = c.uuid()
            val angVel = if (flags and 0x80 != 0L) Vec3(c.f32(), c.f32(), c.f32()) else Vec3.ZERO
            val parent = if (flags and 0x20 != 0L) c.u32() else 0L
            var treeSpecies: Int? = null
            if (flags and 0x02 != 0L) {
                val speciesByte = c.u8()
                if (PCode.isFoliage(pcode)) {
                    treeSpecies = speciesByte
                }
            } else if (flags and 0x01 != 0L) {
                val scratchLen = c.u8()
                if (scratchLen > 0) {
                    val firstByte = c.u8()
                    if (PCode.isFoliage(pcode)) {
                        treeSpecies = firstByte
                    }
                    if (scratchLen > 1) c.skip(scratchLen - 1)
                }
            }
            var text: String? = null
            var textColor = SimObject.DEFAULT_TEXT_COLOR
            if (flags and 0x04 != 0L) {
                text = c.cstring()
                textColor = packRgbaToArgb(c.u8(), c.u8(), c.u8(), c.u8())
            }
            var mediaVersion: String? = null
            if (flags and 0x200 != 0L) mediaVersion = c.cstring().ifEmpty { null } // media url (the x-mv: version string, design §6 Phase 5)
            var particles: ParticleParams? = null
            if (flags and 0x08 != 0L) {
                // The block is 86 bytes in the legacy layout; newer systems are larger. Try the legacy size first.
                particles = ParticleParams.parse(d, c.pos, c.pos + ParticleParams.LEGACY_SIZE)
                c.skip(ParticleParams.LEGACY_SIZE)
            }
            val ex = parseExtraAt(c)
            var sound: ObjectSound? = null
            if (flags and 0x10 != 0L) {
                val sid = c.uuid()
                val g = c.f32()
                val f = c.u8()
                val rad = c.f32()
                sound = sound(sid, g, f, rad, null)
            }
            val nameValues = if (flags and 0x100 != 0L) c.cstring() else null
            val attachItemId = nameValues?.let(::parseAttachItemId)
            val pathCurve = c.u8()
            val pathBegin = c.u16()
            val pathEnd = c.u16()
            val sx = c.u8()
            val sy = c.u8()
            val shx = c.s8()
            val shy = c.s8()
            val tw = c.s8()
            val twb = c.s8()
            val ro = c.s8()
            val tx = c.s8()
            val ty = c.s8()
            val rev = c.u8()
            val sk = c.s8()
            val profileCurve = c.u8()
            val pb = c.u16()
            val pe = c.u16()
            val ph = c.u16()
            val teLen = c.u32().toInt()
            val te = TextureEntry.parse(d, c.pos, minOf(teLen, d.size - c.pos))
            if (teLen > 0 && c.pos + teLen <= d.size) c.skip(teLen)
            var textureAnim: TextureAnimParams? = null
            if ((flags and 0x40L) != 0L && c.pos + 4 <= d.size) {
                val taLen = c.u32().toInt()
                if (taLen >= 16 && c.pos + taLen <= d.size) {
                    textureAnim = TextureAnimParams.parse(d.copyOfRange(c.pos, c.pos + taLen))
                }
            }
            return SimObject(
                localId = localId, fullId = fullId, parentId = parent, attachmentPoint = AttachmentPoint.fromState(state), attachItemId = attachItemId, pcode = pcode, treeSpecies = treeSpecies, clickAction = clickAction, scale = scale, position = pos, rotation = rot.normalized(),
                angularVelocity = angVel,
                params = PrimParams(
                    pathCurve, profileCurve, pathBegin * CUT, (50000 - pathEnd) * CUT,
                    (200 - sx) * 0.01f, (200 - sy) * 0.01f, shx * 0.01f, shy * 0.01f, tw * 0.01f, twb * 0.01f, ro * 0.01f,
                    tx * 0.01f, ty * 0.01f, rev * 0.015f + 1f, sk * 0.01f, pb * CUT, (50000 - pe) * CUT, ph * CUT,
                ),
                textures = te, materialIds = ex.materialIds, light = ex.light, lightImage = ex.lightImage,
                reflectionProbe = ex.reflectionProbe,
                sculpt = ex.sculpt, hasFlexible = ex.flexible, flexible = ex.flexibleParams,
                textureAnim = textureAnim, isAnimesh = ex.isAnimesh,
                ownerId = ownerId.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L },
                mediaVersion = mediaVersion, text = text?.ifEmpty { null },
                textColor = textColor,
                particles = particles, updateFlags = updateFlags, sound = sound, crc = crc,
            )
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
    }

    /** Pack 4 wire RGBA bytes (`[r, g, b, a]`) into an ARGB `Int` (`0xAARRGGBB`). */
    private fun packRgbaToArgb(rgba: ByteArray): Int = if (rgba.size >= 4) {
        packRgbaToArgb(
            rgba[0].toInt() and 0xFF,
            rgba[1].toInt() and 0xFF,
            rgba[2].toInt() and 0xFF,
            rgba[3].toInt() and 0xFF,
        )
    } else {
        SimObject.DEFAULT_TEXT_COLOR
    }

    private fun packRgbaToArgb(r: Int, g: Int, b: Int, a: Int): Int = ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    /** A sound is only present when the simulator names one (a nil id means "no sound"). */
    private fun sound(id: UUID, gain: Float, flags: Int, radius: Float, owner: UUID?): ObjectSound? = if (id.mostSignificantBits == 0L && id.leastSignificantBits == 0L) {
        null
    } else {
        ObjectSound(id, gain.coerceIn(0f, 1f), flags, radius.coerceAtLeast(0f), owner)
    }

    /**
     * Extract `AttachItemID` UUID from a Second Life `NameValue` payload (lines of the form
     * `AttachItemID STRING RW SV <uuid>`). Returns null if absent, malformed, or nil UUID.
     */
    internal fun parseAttachItemId(nameValueBytes: ByteArray): UUID? {
        if (nameValueBytes.isEmpty()) return null
        var len = nameValueBytes.size
        while (len > 0 && nameValueBytes[len - 1].toInt() == 0) len--
        if (len == 0) return null
        return parseAttachItemId(String(nameValueBytes, 0, len, Charsets.UTF_8))
    }

    internal fun parseAttachItemId(nameValues: String): UUID? {
        if (nameValues.isEmpty()) return null
        for (rawLine in nameValues.lineSequence()) {
            val line = rawLine.trim().trimEnd('\u0000')
            if (!line.startsWith(NV_ATTACH_ITEM_ID)) continue
            if (line.length > NV_ATTACH_ITEM_ID.length && !line[NV_ATTACH_ITEM_ID.length].isWhitespace()) continue
            val parts = line.split(WHITESPACE_REGEX, limit = 5)
            val candidate = if (parts.size >= 5) parts[4].trim() else parts.lastOrNull()?.trim()
            if (candidate.isNullOrEmpty()) continue
            val parsed = runCatching { UUID.fromString(candidate) }.getOrNull() ?: continue
            if (parsed.mostSignificantBits == 0L && parsed.leastSignificantBits == 0L) continue
            return parsed
        }
        return null
    }

    private const val NV_ATTACH_ITEM_ID = "AttachItemID"
    private val WHITESPACE_REGEX = Regex("""\s+""")

    private class Extra(
        val sculpt: SculptInfo?,
        val flexible: Boolean,
        val flexibleParams: FlexibleParams? = null,
        val isAnimesh: Boolean = false,
        val materialIds: List<UUID> = emptyList(),
        val light: LightParams? = null,
        val lightImage: LightImageParams? = null,
        val reflectionProbe: ReflectionProbeParams? = null,
    )

    private fun parseExtra(b: ByteArray): Extra = if (b.isEmpty()) Extra(null, false) else parseExtraAt(Bytes(b))

    private fun parseExtraAt(c: Bytes): Extra {
        var sculpt: SculptInfo? = null
        var flexible = false
        var flexibleParams: FlexibleParams? = null
        var isAnimesh = false
        var materialIds: List<UUID> = emptyList()
        var light: LightParams? = null
        var lightImage: LightImageParams? = null
        var reflectionProbe: ReflectionProbeParams? = null
        val count = c.u8()
        repeat(count) {
            val type = c.u16()
            val len = c.u32().toInt()
            when (type) {
                FlexibleParams.EXTRA_PARAM_FLEXIBLE -> {
                    flexible = true
                    if (len >= 16 && c.pos + len <= c.d.size) {
                        flexibleParams = FlexibleParams.parse(c.d.copyOfRange(c.pos, c.pos + 16))
                    }
                }

                0x30, 0x60 -> if (len >= 17) {
                    val at = c.pos
                    sculpt = SculptInfo(c.uuidAt(at), c.byteAt(at + 16))
                }

                ExtendedMeshFlags.EXTRA_PARAM_EXTENDED_MESH -> if (len >= 4 && c.pos + len <= c.d.size) {
                    isAnimesh = ExtendedMeshFlags.isAnimesh(c.d.copyOfRange(c.pos, c.pos + len))
                }

                PARAMS_LIGHT -> if (len >= 16 && c.pos + len <= c.d.size) {
                    light = LightParams.parse(c.d.copyOfRange(c.pos, c.pos + 16))
                }

                PARAMS_LIGHT_IMAGE -> if (len >= 28 && c.pos + len <= c.d.size) {
                    lightImage = LightImageParams.parse(c.d.copyOfRange(c.pos, c.pos + 28))
                }

                PARAMS_RENDER_MATERIAL -> if (len >= 1 && c.pos + len <= c.d.size) {
                    materialIds = runCatching {
                        parseRenderMaterialParams(c.d.copyOfRange(c.pos, c.pos + len))
                    }.getOrDefault(emptyList())
                }

                PARAMS_REFLECTION_PROBE -> if (len >= REFLECTION_PROBE_PAYLOAD_SIZE && c.pos + len <= c.d.size) {
                    reflectionProbe = ReflectionProbeParams.parse(
                        c.d.copyOfRange(c.pos, c.pos + REFLECTION_PROBE_PAYLOAD_SIZE),
                    )
                }
            }
            c.skip(len)
        }
        return Extra(sculpt, flexible, flexibleParams, isAnimesh, materialIds, light, lightImage, reflectionProbe)
    }

    private data class MotionData(
        val position: Vec3? = null,
        val rotation: Quat? = null,
        val velocity: Vec3 = Vec3.ZERO,
        val acceleration: Vec3 = Vec3.ZERO,
        val angularVelocity: Vec3 = Vec3.ZERO,
        val collisionPlane: Vec4? = null,
    )

    private fun motionBlock(m: ByteArray): MotionData {
        val c = Bytes(m)
        return when (m.size) {
            76, 60 -> {
                val plane = if (m.size == 76) Vec4(c.f32(), c.f32(), c.f32(), c.f32()) else null
                val p = Vec3(c.f32(), c.f32(), c.f32())
                val v = Vec3(c.f32(), c.f32(), c.f32())
                val a = Vec3(c.f32(), c.f32(), c.f32())
                val r = Quat.fromPacked(c.f32(), c.f32(), c.f32()).normalized()
                val av = Vec3(c.f32(), c.f32(), c.f32())
                MotionData(position = p, rotation = r, velocity = v, acceleration = a, angularVelocity = av, collisionPlane = plane)
            }

            48, 32 -> {
                val plane = if (m.size == 48) Vec4(c.f32(), c.f32(), c.f32(), c.f32()) else null
                val p = Vec3(c.u16f(-128f, 384f), c.u16f(-128f, 384f), c.u16f(-256f, 768f))
                val v = Vec3(c.u16f(-256f, 256f), c.u16f(-256f, 256f), c.u16f(-256f, 256f))
                val a = Vec3(c.u16f(-64f, 64f), c.u16f(-64f, 64f), c.u16f(-64f, 64f))
                val r = Quat(c.u16f(-1f, 1f), c.u16f(-1f, 1f), c.u16f(-1f, 1f), c.u16f(-1f, 1f)).normalized()
                val av = Vec3(c.u16f(-64f, 64f), c.u16f(-64f, 64f), c.u16f(-64f, 64f))
                MotionData(position = p, rotation = r, velocity = v, acceleration = a, angularVelocity = av, collisionPlane = plane)
            }

            else -> MotionData()
        }
    }

    private fun vec(v: FloatArray) = Vec3(v[0], v[1], v[2])

    /** Little-endian cursor over a byte array. */
    private class Bytes(val d: ByteArray) {
        var pos = 0
        fun u8(): Int = d[pos++].toInt() and 0xFF
        fun s8(): Int = d[pos++].toInt()
        fun byteAt(i: Int): Int = d[i].toInt() and 0xFF
        fun u16(): Int = u8() or (u8() shl 8)
        fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)
        fun f32(): Float = Float.fromBits(u32().toInt())
        fun skip(n: Int) {
            if (n < 0 || pos + n > d.size) throw IndexOutOfBoundsException()
            pos += n
        }

        /** Matches Second Life's `U16_to_F32` including zero-snap within one quantization step. */
        fun u16f(lo: Float, hi: Float): Float {
            val delta = hi - lo
            val v = u16() / 65535f * delta + lo
            val maxError = delta / 65535f
            return if (kotlin.math.abs(v) < maxError) 0f else v
        }
        fun uuid(): UUID {
            val u = uuidAt(pos)
            pos += 16
            return u
        }
        fun uuidAt(p: Int): UUID {
            var msb = 0L
            var lsb = 0L
            for (i in 0 until 8) msb = (msb shl 8) or (d[p + i].toLong() and 0xFF)
            for (i in 8 until 16) lsb = (lsb shl 8) or (d[p + i].toLong() and 0xFF)
            return UUID(msb, lsb)
        }
        fun cstring(): String {
            val start = pos
            while (d[pos].toInt() != 0) pos++
            val s = String(d, start, pos - start, Charsets.UTF_8)
            pos++
            return s
        }
    }
}
