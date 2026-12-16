package app.linkpoint.core.scene

import app.linkpoint.core.llsd.asLlsdMap
import java.util.UUID

/**
 * Second Life / OpenSim `ExtraPhysics` block for `ObjectFlagUpdate` (`Low 94`) and
 * `GetObjectPhysicsData` capability responses.
 */
data class ObjectPhysicsData(
    val physicsShapeType: Int = PHYSICS_SHAPE_PRIM,
    val density: Float = DEFAULT_DENSITY,
    val friction: Float = DEFAULT_FRICTION,
    val restitution: Float = DEFAULT_RESTITUTION,
    val gravityMultiplier: Float = DEFAULT_GRAVITY_MULTIPLIER,
) {
    /** Returns a copy with all fields clamped to simulator protocol bounds. */
    fun clamped(): ObjectPhysicsData = ObjectPhysicsData(
        physicsShapeType = when (physicsShapeType) {
            PHYSICS_SHAPE_PRIM, PHYSICS_SHAPE_NONE, PHYSICS_SHAPE_CONVEX_HULL -> physicsShapeType
            else -> PHYSICS_SHAPE_PRIM
        },
        density = (if (density.isFinite()) density else DEFAULT_DENSITY).coerceIn(MIN_DENSITY, MAX_DENSITY),
        friction = (if (friction.isFinite()) friction else DEFAULT_FRICTION).coerceIn(MIN_FRICTION, MAX_FRICTION),
        restitution = (if (restitution.isFinite()) restitution else DEFAULT_RESTITUTION).coerceIn(MIN_RESTITUTION, MAX_RESTITUTION),
        gravityMultiplier = (if (gravityMultiplier.isFinite()) gravityMultiplier else DEFAULT_GRAVITY_MULTIPLIER)
            .coerceIn(MIN_GRAVITY_MULTIPLIER, MAX_GRAVITY_MULTIPLIER),
    )

    companion object {
        const val PHYSICS_SHAPE_PRIM = 0
        const val PHYSICS_SHAPE_NONE = 1
        const val PHYSICS_SHAPE_CONVEX_HULL = 2

        const val MIN_DENSITY = 1f
        const val DEFAULT_DENSITY = 1000f
        const val MAX_DENSITY = 22587f

        const val MIN_FRICTION = 0f
        const val DEFAULT_FRICTION = 0.6f
        const val MAX_FRICTION = 255f

        const val MIN_RESTITUTION = 0f
        const val DEFAULT_RESTITUTION = 0.5f
        const val MAX_RESTITUTION = 1f

        const val MIN_GRAVITY_MULTIPLIER = -1f
        const val DEFAULT_GRAVITY_MULTIPLIER = 1f
        const val MAX_GRAVITY_MULTIPLIER = 28f

        val DEFAULT = ObjectPhysicsData()

        /**
         * Parses a single object's physics entry from a `GetObjectPhysicsData` LLSD response map.
         * Accepts either the top-level map keyed by object UUID or an already-unwrapped entry map.
         */
        fun parseFromLlsdResponse(root: Any?, objectId: UUID): ObjectPhysicsData? {
            val map = root.asLlsdMap() ?: return null
            val key = objectId.toString()
            val entry = (
                map[key]
                    ?: map.entries.firstOrNull { (k, _) -> k.equals(key, ignoreCase = true) }?.value
                ).asLlsdMap()
                ?: map.takeIf { hasPhysicsKeys(it) }
                ?: return null
            return parseEntry(entry)
        }

        private fun hasPhysicsKeys(map: Map<String, Any?>): Boolean = map.containsKey("PhysicsShapeType") || map.containsKey("physics_shape_type")

        private fun parseEntry(entry: Map<String, Any?>): ObjectPhysicsData? {
            val shapeType = readInt(entry, "PhysicsShapeType", "physics_shape_type") ?: return null
            val density = readFloat(entry, "Density", "density") ?: DEFAULT_DENSITY
            val friction = readFloat(entry, "Friction", "friction") ?: DEFAULT_FRICTION
            val restitution = readFloat(entry, "Restitution", "restitution") ?: DEFAULT_RESTITUTION
            val gravity = readFloat(entry, "GravityMultiplier", "gravity_multiplier") ?: DEFAULT_GRAVITY_MULTIPLIER
            return ObjectPhysicsData(
                physicsShapeType = shapeType,
                density = density,
                friction = friction,
                restitution = restitution,
                gravityMultiplier = gravity,
            ).clamped()
        }

        private fun readInt(map: Map<String, Any?>, vararg keys: String): Int? {
            for (k in keys) {
                when (val v = map[k]) {
                    is Number -> return v.toInt()
                    is String -> v.toIntOrNull()?.let { return it }
                }
            }
            return null
        }

        private fun readFloat(map: Map<String, Any?>, vararg keys: String): Float? {
            for (k in keys) {
                when (val v = map[k]) {
                    is Number -> return v.toFloat().takeIf { it.isFinite() }
                    is String -> v.toFloatOrNull()?.takeIf { it.isFinite() }?.let { return it }
                }
            }
            return null
        }
    }
}
