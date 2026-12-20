package app.linkpoint.core.scene

/**
 * The attachment points an object can be worn on (Lumiya heritage:
 * `SLAttachmentPoint` — the same 56-point table the official viewer carries,
 * ids 31–38 are the HUD points). Only the identity of each point lives here —
 * name, whether it is a HUD point, and for HUD points the screen anchor the
 * point names. Bone offsets for the body points belong to the skeleton work,
 * not to this table.
 *
 * An attached object's point travels in the ObjectUpdate **State** byte with
 * its nibbles swapped (Lumiya's `attachmentIDFromState`: the high nibble is
 * the low half of the point id and vice versa), which is why a point like
 * Center (35 = 0x23) arrives as state byte 0x32. The decode is only
 * meaningful for objects actually attached to an avatar; the renderer and
 * [HudLayout] apply it to attachment roots only.
 */
data class AttachmentPoint(
    val id: Int,
    val name: String,
    val isHud: Boolean,
    /** Screen anchor of a HUD point, in HUD space: y is horizontal (positive = left), z is vertical (positive = up). */
    val anchorY: Float = 0f,
    val anchorZ: Float = 0f,
) {
    companion object {
        const val HUD_CENTER_2 = 31
        const val HUD_TOP_RIGHT = 32
        const val HUD_TOP = 33
        const val HUD_TOP_LEFT = 34
        const val HUD_CENTER = 35
        const val HUD_BOTTOM_LEFT = 36
        const val HUD_BOTTOM = 37
        const val HUD_BOTTOM_RIGHT = 38

        private fun body(id: Int, name: String) = AttachmentPoint(id, name, false)
        private fun hud(id: Int, name: String, y: Float, z: Float) = AttachmentPoint(id, name, true, y, z)

        val ALL: List<AttachmentPoint> = listOf(
            body(1, "Chest"), body(2, "Skull"), body(3, "Left Shoulder"), body(4, "Right Shoulder"),
            body(5, "Left Hand"), body(6, "Right Hand"), body(7, "Left Foot"), body(8, "Right Foot"),
            body(9, "Spine"), body(10, "Pelvis"), body(11, "Mouth"), body(12, "Chin"),
            body(13, "Left Ear"), body(14, "Right Ear"), body(15, "Left Eyeball"), body(16, "Right Eyeball"),
            body(17, "Nose"), body(18, "R Upper Arm"), body(19, "R Forearm"), body(20, "L Upper Arm"),
            body(21, "L Forearm"), body(22, "Right Hip"), body(23, "R Upper Leg"), body(24, "R Lower Leg"),
            body(25, "Left Hip"), body(26, "L Upper Leg"), body(27, "L Lower Leg"), body(28, "Stomach"),
            body(29, "Left Pec"), body(30, "Right Pec"),
            hud(HUD_CENTER_2, "Center 2", 0f, 0f),
            hud(HUD_TOP_RIGHT, "Top Right", -0.5f, 0.5f),
            hud(HUD_TOP, "Top", 0f, 0.5f),
            hud(HUD_TOP_LEFT, "Top Left", 0.5f, 0.5f),
            hud(HUD_CENTER, "Center", 0f, 0f),
            hud(HUD_BOTTOM_LEFT, "Bottom Left", 0.5f, -0.5f),
            hud(HUD_BOTTOM, "Bottom", 0f, -0.5f),
            hud(HUD_BOTTOM_RIGHT, "Bottom Right", -0.5f, -0.5f),
            body(39, "Neck"), body(40, "Avatar Center"), body(41, "Left Ring Finger"), body(42, "Right Ring Finger"),
            body(43, "Tail Base"), body(44, "Tail Tip"), body(45, "Left Wing"), body(46, "Right Wing"),
            body(47, "Jaw"), body(48, "Alt Left Ear"), body(49, "Alt Right Ear"), body(50, "Alt Left Eye"),
            body(51, "Alt Right Eye"), body(52, "Tongue"), body(53, "Groin"), body(54, "Left Hind Foot"),
            body(55, "Right Hind Foot"),
        )

        private val byId: Map<Int, AttachmentPoint> = ALL.associateBy { it.id }

        /**
         * The 14 `mHead`-descendant attachment point IDs from [AvatarRig.ATTACHMENT_ANCHORS]:
         * Skull (2), Mouth (11), Chin (12), Left Ear (13), Right Ear (14), Left Eyeball (15),
         * Right Eyeball (16), Nose (17), Jaw (47), Alt Left Ear (48), Alt Right Ear (49),
         * Alt Left Eye (50), Alt Right Eye (51), and Tongue (52).
         */
        val HEAD_REGION_IDS: Set<Int> = setOf(
            2, 11, 12, 13, 14, 15, 16, 17, 47, 48, 49, 50, 51, 52,
        )

        /** The point for [id], or null when the id names no point (0 = not attached). */
        fun of(id: Int): AttachmentPoint? = byId[id]

        fun isHud(id: Int): Boolean = byId[id]?.isHud == true

        /** Returns true when [id] is one of the 14 head-region attachment points hidden in head-only Mouselook mode. */
        fun isHeadRegion(id: Int): Boolean = id in HEAD_REGION_IDS

        /** Decode the attachment point from an ObjectUpdate State byte (nibble swap + 0x7F mask). */
        fun fromState(state: Int): Int {
            val s = state and 0xFF
            return (((s and 0xF0) shr 4) or ((s and 0x0F) shl 4)) and 0x7F
        }
    }
}
