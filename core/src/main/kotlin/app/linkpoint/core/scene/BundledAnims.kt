package app.linkpoint.core.scene

import java.security.MessageDigest
import java.util.UUID

/**
 * Static manifest of bundled Second Life built-in binary `.anim` assets, packed into the
 * single resource `core/src/main/resources/avatar/anims.pack` (regenerate with
 * `tools/avatar/pack_bundled_anims.py`) so the 27 individual files do not count against
 * the 999-file minimal import-build budget (docs/IMPORT-BUILD.md).
 *
 * Built-in animation UUIDs are decoded locally via [AnimDecoder.decode] so avatars playing
 * standard Second Life locomotion, posture, typing, and presence animations blend through
 * [AnimationPlayer] with zero `ViewerAsset` HTTP 404 requests.
 */
object BundledAnims {
    private const val PACK_RESOURCE_PATH = "/avatar/anims.pack"
    private const val PACK_MAGIC = "LINKPOINT-ANIMS-PACK-1"

    /** Maps canonical built-in Second Life animation UUIDs to bundled `.anim` filenames. */
    val MANIFEST: Map<UUID, String> = mapOf(
        // Stands
        UUID.fromString("2408fe9e-df1d-1d7d-f4ff-1384fa7b350f") to "stand.anim", // ANIM_AGENT_STAND
        UUID.fromString("15468e00-3400-bb66-cecc-646d7c14458e") to "stand_1.anim", // ANIM_AGENT_STAND_1
        UUID.fromString("370f3a20-6ca6-9971-848c-9a01bc42ed3c") to "stand_2.anim", // ANIM_AGENT_STAND_2
        UUID.fromString("42b46214-4b44-79ae-deb8-0df61424ff4b") to "stand_3.anim", // ANIM_AGENT_STAND_3
        UUID.fromString("f22fed8b-a5ed-2c93-64d5-bdd8b93c889f") to "stand_4.anim", // ANIM_AGENT_STAND_4
        UUID.fromString("3da1d753-028a-5446-24f3-9c9b856d9422") to "standup.anim", // ANIM_AGENT_STANDUP
        // Walks & runs
        UUID.fromString("6ed24bd8-91aa-4b12-ccc7-c97c857ab4e0") to "walk.anim", // ANIM_AGENT_WALK
        UUID.fromString("f5fc7433-043d-e819-8298-f519a119b688") to "walk.anim", // ANIM_AGENT_FEMALE_WALK
        UUID.fromString("3147d815-6338-b932-f011-16b56d9ac18b") to "walk.anim", // ANIM_AGENT_WALK_ADJUST
        UUID.fromString("05ddbff8-aaa9-92a1-2b74-8fe77a29b445") to "run.anim", // ANIM_AGENT_RUN
        UUID.fromString("33339176-7ddc-9397-94a4-bf3403cbc8f5") to "run.anim", // ANIM_AGENT_FEMALE_RUN_NEW
        // Sits
        UUID.fromString("1a5fe8ac-a804-8a5d-7cbd-56bd83184568") to "sit.anim", // ANIM_AGENT_SIT
        UUID.fromString("b1709c8d-ecd3-54a1-4f28-d55ac0840782") to "sit.anim", // ANIM_AGENT_SIT_FEMALE
        UUID.fromString("245f3c54-f1c0-bf2e-811f-4d8eed254016") to "sit.anim", // ANIM_AGENT_SIT_GENERIC
        UUID.fromString("1c7600d6-661f-b87b-efe2-d7421eb93c86") to "sit_ground.anim", // ANIM_AGENT_SIT_GROUND
        UUID.fromString("a2e76fcd-9360-4f6d-a924-000000000003") to "sit_ground.anim", // ANIM_AGENT_SIT_GROUND_CONSTRAINED
        // Flight & hover
        UUID.fromString("aec4610c-757f-bc4e-c092-c6e9caf18daf") to "fly.anim", // ANIM_AGENT_FLY
        UUID.fromString("2b5a38b2-5e00-3a97-a495-4c826bc443e6") to "flyslow.anim", // ANIM_AGENT_FLYSLOW
        UUID.fromString("4ae8016b-31b9-03bb-c401-b1ea941db41d") to "hover.anim", // ANIM_AGENT_HOVER
        UUID.fromString("62c5de58-cb33-5743-3d07-9e4cd4352864") to "hover_up.anim", // ANIM_AGENT_HOVER_UP
        UUID.fromString("20f063ea-8306-2562-0b07-5c853b37b31e") to "hover_down.anim", // ANIM_AGENT_HOVER_DOWN
        // Crouch, fall, jump, land
        UUID.fromString("201f3fdf-cb1f-dbec-201f-7333e328ae7c") to "crouch.anim", // ANIM_AGENT_CROUCH
        UUID.fromString("47f5f6fb-22e5-ae44-f871-73aaaf4a6022") to "crouchwalk.anim", // ANIM_AGENT_CROUCHWALK
        UUID.fromString("666307d9-a860-572d-6fd4-c3ab8865c094") to "falldown.anim", // ANIM_AGENT_FALLDOWN
        UUID.fromString("7a4e87fe-de39-6fcb-6223-024b00893244") to "pre_jump.anim", // ANIM_AGENT_PRE_JUMP
        UUID.fromString("2305bd75-1ca9-b03b-1faa-b176b8a8c49e") to "jump.anim", // ANIM_AGENT_JUMP
        UUID.fromString("7a17b059-12b2-41b1-570a-186368b6aa6f") to "land.anim", // ANIM_AGENT_LAND
        UUID.fromString("f4f00d6e-b9fe-9292-f4cb-0ae06ea58d57") to "soft_land.anim", // ANIM_AGENT_MEDIUM_LAND
        // Turns, typing, presence
        UUID.fromString("56e0ba0d-4a9f-7f27-6117-32f2ebbf6135") to "turn_left.anim", // ANIM_AGENT_TURNLEFT
        UUID.fromString("2d6daa51-3192-6794-8e2e-a15f8338ec30") to "turn_right.anim", // ANIM_AGENT_TURNRIGHT
        UUID.fromString("c541c47f-e0c0-058b-ad1a-d6ae3a4584d9") to "type.anim", // ANIM_AGENT_TYPE
        UUID.fromString("fd037134-85d4-f241-72c6-4f42164fedee") to "away.anim", // ANIM_AGENT_AWAY
        UUID.fromString("efcf670c-2d18-8128-973a-034ebc806b67") to "busy.anim", // ANIM_AGENT_BUSY
    )

    fun contains(id: UUID): Boolean = id in MANIFEST

    /** Raw `.anim` bytes by bundled filename, parsed and SHA-256-verified once from the pack. */
    private val packEntries: Map<String, ByteArray> by lazy { loadPack() }

    /** Loads and decodes a bundled built-in animation via [AnimDecoder.decode], or `null` if unknown. */
    fun decode(id: UUID): KeyframeAnim? {
        val fileName = MANIFEST[id] ?: return null
        val bytes = packEntries[fileName] ?: return null
        return AnimDecoder.decode(bytes)
    }

    /**
     * Parses pack format v1: a [PACK_MAGIC] line, then per entry (sorted by filename) a
     * `<filename> <byte-length> <sha256-hex>` header line, the raw `.anim` bytes, and one
     * LF separator. Fails closed with an empty map on any structural or digest mismatch.
     */
    private fun loadPack(): Map<String, ByteArray> {
        val stream = BundledAnims::class.java.getResourceAsStream(PACK_RESOURCE_PATH) ?: return emptyMap()
        val blob = stream.use { it.readBytes() }
        var pos = 0

        fun readLine(): String? {
            var newline = -1
            for (i in pos until blob.size) {
                if (blob[i] == '\n'.code.toByte()) {
                    newline = i
                    break
                }
            }
            if (newline < 0) return null
            val line = String(blob, pos, newline - pos, Charsets.US_ASCII)
            pos = newline + 1
            return line
        }

        if (readLine() != PACK_MAGIC) return emptyMap()
        val entries = mutableMapOf<String, ByteArray>()
        while (pos < blob.size) {
            val header = readLine()?.split(" ") ?: return emptyMap()
            if (header.size != 3) return emptyMap()
            val (fileName, lengthText, expectedDigest) = header
            val length = lengthText.toIntOrNull() ?: return emptyMap()
            val end = pos + length
            if (length < 0 || end >= blob.size || blob[end] != '\n'.code.toByte()) return emptyMap()
            val data = blob.copyOfRange(pos, end)
            val digest = MessageDigest.getInstance("SHA-256").digest(data)
                .joinToString("") { "%02x".format(it) }
            if (digest != expectedDigest) return emptyMap()
            entries[fileName] = data
            pos = end + 1
        }
        return entries
    }
}
