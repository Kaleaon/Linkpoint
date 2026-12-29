package app.linkpoint.viewer.data

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

/**
 * Compact 3D vector stored inside an [OutfitAppearanceSnapshot].
 */
data class SnapshotVec3(
    val x: Float,
    val y: Float,
    val z: Float,
) {
    fun toVec3(): Vec3 = Vec3(x, y, z)

    companion object {
        val ZERO = SnapshotVec3(0f, 0f, 0f)

        fun from(v: Vec3): SnapshotVec3 = SnapshotVec3(
            x = if (v.x.isFinite()) v.x else 0f,
            y = if (v.y.isFinite()) v.y else 0f,
            z = if (v.z.isFinite()) v.z else 0f,
        )
    }
}

/**
 * Compact quaternion stored inside an [OutfitAppearanceSnapshot].
 */
data class SnapshotQuat(
    val x: Float,
    val y: Float,
    val z: Float,
    val w: Float,
) {
    fun toQuat(): Quat = Quat(x, y, z, w)

    companion object {
        val IDENTITY = SnapshotQuat(0f, 0f, 0f, 1f)

        fun from(q: Quat): SnapshotQuat = SnapshotQuat(
            x = if (q.x.isFinite()) q.x else 0f,
            y = if (q.y.isFinite()) q.y else 0f,
            z = if (q.z.isFinite()) q.z else 0f,
            w = if (q.w.isFinite()) q.w else 1f,
        )
    }
}

/**
 * Persisted non-HUD attachment (root or child linkset prim) in an [OutfitAppearanceSnapshot].
 */
data class SnapshotAttachment(
    val localId: Long,
    val parentId: Long,
    val fullId: UUID? = null,
    val attachmentPoint: Int = 0,
    val attachItemId: UUID? = null,
    val position: SnapshotVec3 = SnapshotVec3.ZERO,
    val rotation: SnapshotQuat = SnapshotQuat.IDENTITY,
    val scale: SnapshotVec3 = SnapshotVec3(0.5f, 0.5f, 0.5f),
    val sculptAssetId: UUID? = null,
    val sculptType: Int = 0,
    val textureEntryBytes: ByteArray = ByteArray(0),
    val materialIds: List<UUID> = emptyList(),
    val primParams: PrimParams = PrimParams(),
    val isAnimesh: Boolean = false,
) {
    val sculptInfo: SculptInfo?
        get() = sculptAssetId?.let { SculptInfo(assetId = it, type = sculptType) }

    override fun equals(other: Any?): Boolean = other is SnapshotAttachment &&
        localId == other.localId &&
        parentId == other.parentId &&
        fullId == other.fullId &&
        attachmentPoint == other.attachmentPoint &&
        attachItemId == other.attachItemId &&
        position == other.position &&
        rotation == other.rotation &&
        scale == other.scale &&
        sculptAssetId == other.sculptAssetId &&
        sculptType == other.sculptType &&
        textureEntryBytes.contentEquals(other.textureEntryBytes) &&
        materialIds == other.materialIds &&
        primParams == other.primParams &&
        isAnimesh == other.isAnimesh

    override fun hashCode(): Int {
        var h = localId.hashCode()
        h = 31 * h + parentId.hashCode()
        h = 31 * h + (fullId?.hashCode() ?: 0)
        h = 31 * h + attachmentPoint
        h = 31 * h + (attachItemId?.hashCode() ?: 0)
        h = 31 * h + position.hashCode()
        h = 31 * h + rotation.hashCode()
        h = 31 * h + scale.hashCode()
        h = 31 * h + (sculptAssetId?.hashCode() ?: 0)
        h = 31 * h + sculptType
        h = 31 * h + textureEntryBytes.contentHashCode()
        h = 31 * h + materialIds.hashCode()
        h = 31 * h + primParams.hashCode()
        h = 31 * h + isAnimesh.hashCode()
        return h
    }
}

/**
 * Distinct asset UUIDs referenced by an [OutfitAppearanceSnapshot], grouped by disk cache kind.
 */
data class OutfitReferencedAssets(
    val meshIds: Set<UUID>,
    val sculptIds: Set<UUID>,
    val textureIds: Set<UUID>,
    val materialIds: Set<UUID>,
    val animationIds: Set<UUID>,
)

/**
 * Result of hydrating an [OutfitAppearanceSnapshot] into an isolated offline [SceneStore].
 */
data class HydratedOfflineAvatar(
    val avatarLocalId: Long,
    val avatarFullId: UUID,
    val attachmentLocalIds: List<Long>,
)

/**
 * Per-account offline outfit appearance snapshot captured during a connected session so the
 * Offline Companion Hub 3D dressing room can reconstruct the resident's avatar shape, Bakes on
 * Mesh textures, and worn rigged/static attachments purely from local disk caches.
 */
data class OutfitAppearanceSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val folderId: UUID,
    val gridKey: String,
    val capturedAtMs: Long,
    val avatarId: UUID,
    val avatarScale: SnapshotVec3 = SnapshotVec3(0.45f, 0.6f, 1.85f),
    val appearanceVersion: Int = 1,
    val cofVersion: Int = 0,
    val hoverHeight: SnapshotVec3 = SnapshotVec3.ZERO,
    val visualParams: ByteArray = ByteArray(0),
    val persistedVisualParams: ByteArray = visualParams,
    val textureEntryBytes: ByteArray = ByteArray(0),
    val bakedSlotTextures: Map<Int, UUID> = emptyMap(),
    val animations: List<UUID> = emptyList(),
    val attachments: List<SnapshotAttachment> = emptyList(),
) {
    /**
     * Collects all distinct non-null mesh, sculpt, texture (BoM baked + attachment faces), glTF
     * material, and animation UUIDs referenced by this snapshot.
     */
    fun referencedAssets(): OutfitReferencedAssets {
        val meshIds = LinkedHashSet<UUID>()
        val sculptIds = LinkedHashSet<UUID>()
        val textureIds = LinkedHashSet<UUID>()
        val materialIds = LinkedHashSet<UUID>()
        val animationIds = LinkedHashSet<UUID>()

        fun addTextureIfConcrete(id: UUID?) {
            if (id == null ||
                id == FaceAppearance.NULL_ID ||
                id == FaceAppearance.BLANK_ID ||
                AvatarTextureSlots.isUnsetTexture(id) ||
                AvatarTextureSlots.isInvisibleTexture(id) ||
                AvatarTextureSlots.isBomSentinel(id)
            ) {
                return
            }
            val _ = textureIds.add(id)
        }

        val parsedAvatarTe = if (textureEntryBytes.isNotEmpty()) {
            runCatching { TextureEntry.parse(textureEntryBytes) }.getOrNull()
        } else {
            null
        }
        val synthAppearance = AvatarAppearanceState(
            avatarId = avatarId,
            textures = parsedAvatarTe,
            textureEntryBytes = textureEntryBytes,
            visualParams = visualParams,
            appearanceVersion = appearanceVersion,
            cofVersion = cofVersion,
            hoverHeight = hoverHeight.toVec3(),
            authoritativeTexturesReceived = parsedAvatarTe != null,
            authoritativeAppearanceReceived = true,
            persistedVisualParams = persistedVisualParams,
        )

        for ((_, texId) in bakedSlotTextures) {
            addTextureIfConcrete(texId)
        }
        for (slot in AvatarTextureSlots.BAKED_INDEX_TO_SLOT) {
            addTextureIfConcrete(AvatarAppearanceResolver.bakedTextureFor(slot, synthAppearance, parsedAvatarTe))
        }

        for (att in attachments) {
            att.sculptInfo?.let { sculpt ->
                when (sculpt.kind) {
                    SculptKind.MESH -> {
                        val _ = meshIds.add(sculpt.assetId)
                    }

                    SculptKind.SCULPT -> {
                        val _ = sculptIds.add(sculpt.assetId)
                    }

                    SculptKind.NONE -> Unit
                }
            }
            for (matId in att.materialIds) {
                if (matId != FaceAppearance.NULL_ID) {
                    val _ = materialIds.add(matId)
                }
            }
            if (att.textureEntryBytes.isNotEmpty()) {
                val te = runCatching { TextureEntry.parse(att.textureEntryBytes) }.getOrNull()
                if (te != null) {
                    val resolvedDefault = AvatarAppearanceResolver.resolveTexture(te.default.textureId, synthAppearance, parsedAvatarTe)
                    addTextureIfConcrete(resolvedDefault.textureId)
                    for (faceIdx in te.explicitFaces) {
                        val resolvedFace = AvatarAppearanceResolver.resolveTexture(te.face(faceIdx).textureId, synthAppearance, parsedAvatarTe)
                        addTextureIfConcrete(resolvedFace.textureId)
                    }
                }
            }
        }

        for (animId in animations) {
            if (animId != FaceAppearance.NULL_ID) {
                val _ = animationIds.add(animId)
            }
        }

        return OutfitReferencedAssets(
            meshIds = meshIds,
            sculptIds = sculptIds,
            textureIds = textureIds,
            materialIds = materialIds,
            animationIds = animationIds,
        )
    }

    /**
     * Populates an isolated offline [SceneStore] with the avatar object, its [AvatarAppearanceState],
     * and all persisted worn attachments parented to the avatar.
     */
    fun hydrateIntoScene(scene: SceneStore): HydratedOfflineAvatar {
        val avatarLocalId = OFFLINE_AVATAR_LOCAL_ID
        val parsedAvatarTe = if (textureEntryBytes.isNotEmpty()) {
            runCatching { TextureEntry.parse(textureEntryBytes) }.getOrNull()
        } else {
            null
        }
        val avatarObj = SimObject(
            localId = avatarLocalId,
            fullId = avatarId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = avatarScale.toVec3(),
            textures = parsedAvatarTe,
        )
        scene.putObject(avatarObj)
        val _ = scene.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = textureEntryBytes,
            visualParams = visualParams,
            appearanceVersion = appearanceVersion.coerceAtLeast(1),
            cofVersion = cofVersion,
            hoverHeight = hoverHeight.toVec3(),
            authoritative = true,
            enforceMonotonicCofVersion = false,
            persistedVisualParams = persistedVisualParams,
        )

        val localIdRemap = HashMap<Long, Long>(attachments.size + 1)
        localIdRemap[0L] = avatarLocalId
        // Assign deterministic localIds starting above OFFLINE_AVATAR_LOCAL_ID so root and child
        // linkset attachments preserve parent-child links cleanly.
        var nextLocalId = OFFLINE_ATTACHMENT_BASE_LOCAL_ID
        for (att in attachments) {
            localIdRemap[att.localId] = nextLocalId++
        }

        val rootAttachmentSourceIds = attachments.mapTo(HashSet()) { it.localId }
        val insertedIds = ArrayList<Long>(attachments.size)
        for (att in attachments) {
            val mappedLocalId = localIdRemap[att.localId] ?: continue
            val mappedParentId = if (att.parentId in rootAttachmentSourceIds) {
                localIdRemap[att.parentId] ?: avatarLocalId
            } else {
                avatarLocalId
            }
            val parsedTe = if (att.textureEntryBytes.isNotEmpty()) {
                runCatching { TextureEntry.parse(att.textureEntryBytes) }.getOrNull()
            } else {
                null
            }
            val simObj = SimObject(
                localId = mappedLocalId,
                fullId = att.fullId,
                parentId = mappedParentId,
                attachmentPoint = att.attachmentPoint,
                attachItemId = att.attachItemId,
                pcode = PCode.PRIM,
                position = att.position.toVec3(),
                rotation = att.rotation.toQuat(),
                scale = att.scale.toVec3(),
                params = att.primParams,
                textures = parsedTe,
                materialIds = att.materialIds,
                sculpt = att.sculptInfo,
                isAnimesh = att.isAnimesh,
            )
            scene.putObject(simObj)
            val _ = insertedIds.add(mappedLocalId)
        }

        return HydratedOfflineAvatar(
            avatarLocalId = avatarLocalId,
            avatarFullId = avatarId,
            attachmentLocalIds = insertedIds,
        )
    }

    override fun equals(other: Any?): Boolean = other is OutfitAppearanceSnapshot &&
        schemaVersion == other.schemaVersion &&
        folderId == other.folderId &&
        gridKey == other.gridKey &&
        capturedAtMs == other.capturedAtMs &&
        avatarId == other.avatarId &&
        avatarScale == other.avatarScale &&
        appearanceVersion == other.appearanceVersion &&
        cofVersion == other.cofVersion &&
        hoverHeight == other.hoverHeight &&
        visualParams.contentEquals(other.visualParams) &&
        persistedVisualParams.contentEquals(other.persistedVisualParams) &&
        textureEntryBytes.contentEquals(other.textureEntryBytes) &&
        bakedSlotTextures == other.bakedSlotTextures &&
        animations == other.animations &&
        attachments == other.attachments

    override fun hashCode(): Int {
        var h = schemaVersion
        h = 31 * h + folderId.hashCode()
        h = 31 * h + gridKey.hashCode()
        h = 31 * h + capturedAtMs.hashCode()
        h = 31 * h + avatarId.hashCode()
        h = 31 * h + avatarScale.hashCode()
        h = 31 * h + appearanceVersion
        h = 31 * h + cofVersion
        h = 31 * h + hoverHeight.hashCode()
        h = 31 * h + visualParams.contentHashCode()
        h = 31 * h + persistedVisualParams.contentHashCode()
        h = 31 * h + textureEntryBytes.contentHashCode()
        h = 31 * h + bakedSlotTextures.hashCode()
        h = 31 * h + animations.hashCode()
        h = 31 * h + attachments.hashCode()
        return h
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val OFFLINE_AVATAR_LOCAL_ID: Long = 1_000_001L
        const val OFFLINE_ATTACHMENT_BASE_LOCAL_ID: Long = 1_000_100L
        const val MAX_SNAPSHOT_ATTACHMENTS: Int = 256
        const val MAX_SNAPSHOT_ANIMATIONS: Int = 16

        /**
         * Captures a self-contained [OutfitAppearanceSnapshot] for [folderId] from the live
         * connected [scene], including avatar shape parameters, Bakes on Mesh textures, and all
         * non-HUD worn attachments (root + child linkset prims).
         */
        fun captureFromScene(
            folderId: UUID,
            gridKey: String,
            selfAvatar: SimObject,
            appearance: AvatarAppearanceState?,
            scene: SceneStore,
            capturedAtMs: Long = System.currentTimeMillis(),
        ): OutfitAppearanceSnapshot? {
            val avatarFullId = selfAvatar.fullId ?: appearance?.avatarId ?: return null
            val avatarLocalId = selfAvatar.localId

            val teBytes = when {
                appearance != null && appearance.textureEntryBytes.isNotEmpty() -> appearance.textureEntryBytes.copyOf()
                appearance?.textures != null -> runCatching { appearance.textures!!.serialize() }.getOrElse { ByteArray(0) }
                selfAvatar.textures != null -> runCatching { selfAvatar.textures!!.serialize() }.getOrElse { ByteArray(0) }
                else -> ByteArray(0)
            }
            val bakedSlots = LinkedHashMap<Int, UUID>()
            for (slot in AvatarTextureSlots.BAKED_INDEX_TO_SLOT) {
                val resolved = AvatarAppearanceResolver.bakedTextureFor(slot, appearance, selfAvatar.textures)
                if (resolved != null && !AvatarTextureSlots.isUnsetTexture(resolved) && !AvatarTextureSlots.isInvisibleTexture(resolved)) {
                    bakedSlots[slot] = resolved
                }
            }

            val allObjects = scene.snapshot()
            val byLocalId = HashMap<Long, SimObject>(allObjects.size)
            for (obj in allObjects) {
                byLocalId[obj.localId] = obj
            }

            // Collect non-HUD attachment roots parented to selfAvatar, plus their child linkset prims.
            val rootAttachments = ArrayList<SimObject>()
            val rootIds = HashSet<Long>()
            for (obj in allObjects) {
                if (obj.isAvatar) continue
                if (obj.parentId == avatarLocalId && !AttachmentPoint.isHud(obj.attachmentPoint)) {
                    val _ = rootAttachments.add(obj)
                    val _ = rootIds.add(obj.localId)
                }
            }
            val collected = ArrayList<SimObject>(rootAttachments.size * 2)
            collected.addAll(rootAttachments)
            for (obj in allObjects) {
                if (obj.isAvatar || obj.localId in rootIds) continue
                if (obj.parentId in rootIds) {
                    val _ = collected.add(obj)
                }
            }

            val attachments = collected
                .take(MAX_SNAPSHOT_ATTACHMENTS)
                .map { obj ->
                    val serializedTe = obj.textures?.let { te ->
                        runCatching { te.serialize() }.getOrElse { ByteArray(0) }
                    } ?: ByteArray(0)
                    SnapshotAttachment(
                        localId = obj.localId,
                        parentId = obj.parentId,
                        fullId = obj.fullId,
                        attachmentPoint = obj.attachmentPoint,
                        attachItemId = obj.attachItemId,
                        position = SnapshotVec3.from(obj.position),
                        rotation = SnapshotQuat.from(obj.rotation),
                        scale = SnapshotVec3.from(obj.scale),
                        sculptAssetId = obj.sculpt?.assetId,
                        sculptType = obj.sculpt?.type ?: 0,
                        textureEntryBytes = serializedTe,
                        materialIds = obj.materialIds,
                        primParams = obj.params,
                        isAnimesh = obj.isAnimesh,
                    )
                }

            val visualParams = appearance?.visualParams?.copyOf() ?: ByteArray(0)
            val persistedVisualParams = appearance?.persistedVisualParams?.copyOf() ?: visualParams.copyOf()
            val anims = appearance?.animations.orEmpty()
                .filter { it != FaceAppearance.NULL_ID }
                .distinct()
                .take(MAX_SNAPSHOT_ANIMATIONS)

            return OutfitAppearanceSnapshot(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                folderId = folderId,
                gridKey = gridKey.trim(),
                capturedAtMs = capturedAtMs,
                avatarId = avatarFullId,
                avatarScale = SnapshotVec3.from(selfAvatar.scale),
                appearanceVersion = appearance?.appearanceVersion ?: 1,
                cofVersion = appearance?.cofVersion ?: 0,
                hoverHeight = SnapshotVec3.from(appearance?.hoverHeight ?: Vec3.ZERO),
                visualParams = visualParams,
                persistedVisualParams = persistedVisualParams,
                textureEntryBytes = teBytes,
                bakedSlotTextures = bakedSlots,
                animations = anims,
                attachments = attachments,
            )
        }
    }
}

/**
 * Dependency-free JSON codec for persisting [OutfitAppearanceSnapshot] files under
 * [OutfitLookbookStore].
 */
object OutfitAppearanceSnapshotCodec {
    private val encoder: Base64.Encoder = Base64.getEncoder()
    private val decoder: Base64.Decoder = Base64.getDecoder()

    fun encode(snapshot: OutfitAppearanceSnapshot): String {
        val root = JSONObject()
        val _ = root.put("v", snapshot.schemaVersion)
        val _ = root.put("folderId", snapshot.folderId.toString())
        val _ = root.put("gridKey", snapshot.gridKey)
        val _ = root.put("capturedAtMs", snapshot.capturedAtMs)
        val _ = root.put("avatarId", snapshot.avatarId.toString())
        val _ = root.put("avatarScale", encodeVec3(snapshot.avatarScale))
        val _ = root.put("appearanceVersion", snapshot.appearanceVersion)
        val _ = root.put("cofVersion", snapshot.cofVersion)
        val _ = root.put("hoverHeight", encodeVec3(snapshot.hoverHeight))
        if (snapshot.visualParams.isNotEmpty()) {
            val _ = root.put("visualParams", encoder.encodeToString(snapshot.visualParams))
        }
        if (snapshot.persistedVisualParams.isNotEmpty() && !snapshot.persistedVisualParams.contentEquals(snapshot.visualParams)) {
            val _ = root.put("persistedVisualParams", encoder.encodeToString(snapshot.persistedVisualParams))
        }
        if (snapshot.textureEntryBytes.isNotEmpty()) {
            val _ = root.put("textureEntry", encoder.encodeToString(snapshot.textureEntryBytes))
        }
        if (snapshot.bakedSlotTextures.isNotEmpty()) {
            val slotsObj = JSONObject()
            for ((slot, uuid) in snapshot.bakedSlotTextures) {
                val _ = slotsObj.put(slot.toString(), uuid.toString())
            }
            val _ = root.put("bakedSlots", slotsObj)
        }
        if (snapshot.animations.isNotEmpty()) {
            val animArr = JSONArray()
            for (animId in snapshot.animations) {
                val _ = animArr.put(animId.toString())
            }
            val _ = root.put("animations", animArr)
        }
        val attArr = JSONArray()
        for (att in snapshot.attachments.take(OutfitAppearanceSnapshot.MAX_SNAPSHOT_ATTACHMENTS)) {
            val o = JSONObject()
            val _ = o.put("localId", att.localId)
            val _ = o.put("parentId", att.parentId)
            att.fullId?.let { val _ = o.put("fullId", it.toString()) }
            val _ = o.put("attachPt", att.attachmentPoint)
            att.attachItemId?.let { val _ = o.put("attachItemId", it.toString()) }
            val _ = o.put("pos", encodeVec3(att.position))
            val _ = o.put("rot", encodeQuat(att.rotation))
            val _ = o.put("scale", encodeVec3(att.scale))
            att.sculptAssetId?.let {
                val _ = o.put("sculptId", it.toString())
                val _ = o.put("sculptType", att.sculptType)
            }
            if (att.textureEntryBytes.isNotEmpty()) {
                val _ = o.put("te", encoder.encodeToString(att.textureEntryBytes))
            }
            if (att.materialIds.isNotEmpty()) {
                val mats = JSONArray()
                for (m in att.materialIds) {
                    val _ = mats.put(m.toString())
                }
                val _ = o.put("mats", mats)
            }
            if (att.primParams != PrimParams()) {
                val _ = o.put("prim", encodePrimParams(att.primParams))
            }
            if (att.isAnimesh) {
                val _ = o.put("animesh", true)
            }
            val _ = attArr.put(o)
        }
        val _ = root.put("attachments", attArr)
        return root.toString()
    }

    fun decode(raw: String?): OutfitAppearanceSnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val version = root.optInt("v", 0)
            if (version != OutfitAppearanceSnapshot.CURRENT_SCHEMA_VERSION) return null
            val folderId = UUID.fromString(root.getString("folderId"))
            val avatarId = UUID.fromString(root.getString("avatarId"))
            val gridKey = root.optString("gridKey", "").trim()
            val capturedAtMs = root.optLong("capturedAtMs", 0L)
            val avatarScale = decodeVec3(root.optJSONArray("avatarScale"), SnapshotVec3(0.45f, 0.6f, 1.85f))
            val appearanceVersion = root.optInt("appearanceVersion", 1)
            val cofVersion = root.optInt("cofVersion", 0)
            val hoverHeight = decodeVec3(root.optJSONArray("hoverHeight"), SnapshotVec3.ZERO)
            val visualParams = decodeBase64(root.optString("visualParams", ""))
            val persistedVisualParams = if (root.has("persistedVisualParams")) {
                decodeBase64(root.optString("persistedVisualParams", ""))
            } else {
                visualParams.copyOf()
            }
            val textureEntryBytes = decodeBase64(root.optString("textureEntry", ""))

            val bakedSlots = LinkedHashMap<Int, UUID>()
            root.optJSONObject("bakedSlots")?.let { slotsObj ->
                val keys = slotsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val slot = key.toIntOrNull() ?: continue
                    val uuid = runCatching { UUID.fromString(slotsObj.optString(key, "")) }.getOrNull() ?: continue
                    bakedSlots[slot] = uuid
                }
            }

            val animations = ArrayList<UUID>()
            root.optJSONArray("animations")?.let { animArr ->
                for (i in 0 until minOf(animArr.length(), OutfitAppearanceSnapshot.MAX_SNAPSHOT_ANIMATIONS)) {
                    runCatching { UUID.fromString(animArr.optString(i, "")) }.getOrNull()?.let { animations.add(it) }
                }
            }

            val attachments = ArrayList<SnapshotAttachment>()
            root.optJSONArray("attachments")?.let { attArr ->
                val count = minOf(attArr.length(), OutfitAppearanceSnapshot.MAX_SNAPSHOT_ATTACHMENTS)
                for (i in 0 until count) {
                    val o = attArr.optJSONObject(i) ?: continue
                    val localId = o.optLong("localId", 0L)
                    if (localId == 0L) continue
                    val parentId = o.optLong("parentId", 0L)
                    val fullId = o.optString("fullId", "").takeIf { it.isNotEmpty() }?.let {
                        runCatching { UUID.fromString(it) }.getOrNull()
                    }
                    val attachPt = o.optInt("attachPt", 0)
                    val attachItemId = o.optString("attachItemId", "").takeIf { it.isNotEmpty() }?.let {
                        runCatching { UUID.fromString(it) }.getOrNull()
                    }
                    val pos = decodeVec3(o.optJSONArray("pos"), SnapshotVec3.ZERO)
                    val rot = decodeQuat(o.optJSONArray("rot"))
                    val scale = decodeVec3(o.optJSONArray("scale"), SnapshotVec3(0.5f, 0.5f, 0.5f))
                    val sculptId = o.optString("sculptId", "").takeIf { it.isNotEmpty() }?.let {
                        runCatching { UUID.fromString(it) }.getOrNull()
                    }
                    val sculptType = o.optInt("sculptType", 0)
                    val teBytes = decodeBase64(o.optString("te", ""))
                    val mats = ArrayList<UUID>()
                    o.optJSONArray("mats")?.let { matArr ->
                        for (mIdx in 0 until matArr.length()) {
                            runCatching { UUID.fromString(matArr.optString(mIdx, "")) }.getOrNull()?.let { mats.add(it) }
                        }
                    }
                    val primParams = o.optJSONObject("prim")?.let(::decodePrimParams) ?: PrimParams()
                    val isAnimesh = o.optBoolean("animesh", false)
                    val _ = attachments.add(
                        SnapshotAttachment(
                            localId = localId,
                            parentId = parentId,
                            fullId = fullId,
                            attachmentPoint = attachPt,
                            attachItemId = attachItemId,
                            position = pos,
                            rotation = rot,
                            scale = scale,
                            sculptAssetId = sculptId,
                            sculptType = sculptType,
                            textureEntryBytes = teBytes,
                            materialIds = mats,
                            primParams = primParams,
                            isAnimesh = isAnimesh,
                        ),
                    )
                }
            }

            OutfitAppearanceSnapshot(
                schemaVersion = version,
                folderId = folderId,
                gridKey = gridKey,
                capturedAtMs = capturedAtMs,
                avatarId = avatarId,
                avatarScale = avatarScale,
                appearanceVersion = appearanceVersion,
                cofVersion = cofVersion,
                hoverHeight = hoverHeight,
                visualParams = visualParams,
                persistedVisualParams = persistedVisualParams,
                textureEntryBytes = textureEntryBytes,
                bakedSlotTextures = bakedSlots,
                animations = animations,
                attachments = attachments,
            )
        }.getOrNull()
    }

    private fun decodeBase64(raw: String): ByteArray {
        if (raw.isEmpty()) return ByteArray(0)
        return runCatching { decoder.decode(raw) }.getOrElse { ByteArray(0) }
    }

    private fun encodeVec3(v: SnapshotVec3): JSONArray = JSONArray().apply {
        val _ = put(v.x.toDouble())
        val _ = put(v.y.toDouble())
        val _ = put(v.z.toDouble())
    }

    private fun decodeVec3(arr: JSONArray?, fallback: SnapshotVec3): SnapshotVec3 {
        if (arr == null || arr.length() < 3) return fallback
        val x = arr.optDouble(0, fallback.x.toDouble()).toFloat()
        val y = arr.optDouble(1, fallback.y.toDouble()).toFloat()
        val z = arr.optDouble(2, fallback.z.toDouble()).toFloat()
        return SnapshotVec3(
            x = if (x.isFinite()) x else fallback.x,
            y = if (y.isFinite()) y else fallback.y,
            z = if (z.isFinite()) z else fallback.z,
        )
    }

    private fun encodeQuat(q: SnapshotQuat): JSONArray = JSONArray().apply {
        val _ = put(q.x.toDouble())
        val _ = put(q.y.toDouble())
        val _ = put(q.z.toDouble())
        val _ = put(q.w.toDouble())
    }

    private fun decodeQuat(arr: JSONArray?): SnapshotQuat {
        if (arr == null || arr.length() < 4) return SnapshotQuat.IDENTITY
        val x = arr.optDouble(0, 0.0).toFloat()
        val y = arr.optDouble(1, 0.0).toFloat()
        val z = arr.optDouble(2, 0.0).toFloat()
        val w = arr.optDouble(3, 1.0).toFloat()
        return SnapshotQuat(
            x = if (x.isFinite()) x else 0f,
            y = if (y.isFinite()) y else 0f,
            z = if (z.isFinite()) z else 0f,
            w = if (w.isFinite()) w else 1f,
        )
    }

    private fun encodePrimParams(p: PrimParams): JSONObject = JSONObject().apply {
        val _ = put("pc", p.pathCurve)
        val _ = put("prc", p.profileCurve)
        val _ = put("pb", p.pathBegin.toDouble())
        val _ = put("pe", p.pathEnd.toDouble())
        val _ = put("psx", p.pathScaleX.toDouble())
        val _ = put("psy", p.pathScaleY.toDouble())
        val _ = put("sx", p.shearX.toDouble())
        val _ = put("sy", p.shearY.toDouble())
        val _ = put("tw", p.twist.toDouble())
        val _ = put("twb", p.twistBegin.toDouble())
        val _ = put("ro", p.radiusOffset.toDouble())
        val _ = put("tx", p.taperX.toDouble())
        val _ = put("ty", p.taperY.toDouble())
        val _ = put("rev", p.revolutions.toDouble())
        val _ = put("sk", p.skew.toDouble())
        val _ = put("prb", p.profileBegin.toDouble())
        val _ = put("pre", p.profileEnd.toDouble())
        val _ = put("prh", p.profileHollow.toDouble())
    }

    private fun decodePrimParams(o: JSONObject): PrimParams = PrimParams(
        pathCurve = o.optInt("pc", 0x10),
        profileCurve = o.optInt("prc", 1),
        pathBegin = o.optDouble("pb", 0.0).toFloat(),
        pathEnd = o.optDouble("pe", 1.0).toFloat(),
        pathScaleX = o.optDouble("psx", 1.0).toFloat(),
        pathScaleY = o.optDouble("psy", 1.0).toFloat(),
        shearX = o.optDouble("sx", 0.0).toFloat(),
        shearY = o.optDouble("sy", 0.0).toFloat(),
        twist = o.optDouble("tw", 0.0).toFloat(),
        twistBegin = o.optDouble("twb", 0.0).toFloat(),
        radiusOffset = o.optDouble("ro", 0.0).toFloat(),
        taperX = o.optDouble("tx", 0.0).toFloat(),
        taperY = o.optDouble("ty", 0.0).toFloat(),
        revolutions = o.optDouble("rev", 1.0).toFloat(),
        skew = o.optDouble("sk", 0.0).toFloat(),
        profileBegin = o.optDouble("prb", 0.0).toFloat(),
        profileEnd = o.optDouble("pre", 1.0).toFloat(),
        profileHollow = o.optDouble("prh", 0.0).toFloat(),
    )
}
