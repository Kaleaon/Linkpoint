package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.LIGHT_DEFAULT_CUTOFF
import app.linkpoint.core.scene.LIGHT_DEFAULT_FALLOFF
import app.linkpoint.core.scene.LIGHT_DEFAULT_RADIUS
import app.linkpoint.core.scene.LIGHT_MAX_CUTOFF
import app.linkpoint.core.scene.LIGHT_MAX_FALLOFF
import app.linkpoint.core.scene.LIGHT_MAX_RADIUS
import app.linkpoint.core.scene.LIGHT_MIN_CUTOFF
import app.linkpoint.core.scene.LIGHT_MIN_FALLOFF
import app.linkpoint.core.scene.LIGHT_MIN_RADIUS
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.ObjectPhysicsData
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Pure JVM logic helpers for the Build Studio Features tab (point light, light projector,
 * flexible path, and physics shape / extra physics).
 */
internal object BuildStudioFeaturesLogic {
    const val UNKNOWN_VALUE = "—"

    const val PROJECTOR_MIN_FOV = 0f
    const val PROJECTOR_MAX_FOV = 3f
    const val PROJECTOR_MIN_FOCUS = -20f
    const val PROJECTOR_MAX_FOCUS = 20f
    const val PROJECTOR_MIN_AMBIANCE = 0f
    const val PROJECTOR_MAX_AMBIANCE = 1f

    const val FLEX_MIN_SOFTNESS = 0
    const val FLEX_MAX_SOFTNESS = 3
    const val FLEX_MIN_GRAVITY = -10f
    const val FLEX_MAX_GRAVITY = 10f
    const val FLEX_MIN_DRAG = 0f
    const val FLEX_MAX_DRAG = 10f
    const val FLEX_MIN_WIND = 0f
    const val FLEX_MAX_WIND = 10f
    const val FLEX_MIN_TENSION = 0f
    const val FLEX_MAX_TENSION = 10f
    const val FLEX_MIN_FORCE = -10f
    const val FLEX_MAX_FORCE = 10f

    val DEFAULT_BUILD_LIGHT = LightParams(
        colorR = 1f,
        colorG = 1f,
        colorB = 1f,
        intensity = 1f,
        radius = LIGHT_DEFAULT_RADIUS,
        falloff = LIGHT_DEFAULT_FALLOFF,
        cutoff = LIGHT_DEFAULT_CUTOFF,
    )

    /**
     * Determines whether the current resident has modify permission for the selected object.
     * Delegates to [ObjectPermissionsLogic.canModifyObject] so UI tabs and `ViewerSession`
     * share one permission rule.
     */
    fun canModifyObject(
        inspectInfo: ObjectPropertiesInfo?,
        agentId: UUID?,
        activeGroupId: UUID?,
    ): Boolean = ObjectPermissionsLogic.canModifyObject(inspectInfo, agentId, activeGroupId)

    /** Parse a locale-formatted decimal and clamp it to `[min, max]`, returning null on invalid text. */
    fun parseClampedFloat(
        raw: String,
        min: Float,
        max: Float,
        locale: Locale = Locale.getDefault(),
    ): Float? = LocaleFormatters.parseFloat(raw, locale)?.coerceIn(min, max)

    /** Build clamped [LightParams]. */
    fun buildLightParams(
        r: Float,
        g: Float,
        b: Float,
        intensity: Float,
        radius: Float,
        falloff: Float,
        cutoff: Float,
    ): LightParams = LightParams(
        colorR = r.coerceIn(0f, 1f),
        colorG = g.coerceIn(0f, 1f),
        colorB = b.coerceIn(0f, 1f),
        intensity = intensity.coerceIn(0f, 1f),
        radius = radius.coerceIn(LIGHT_MIN_RADIUS, LIGHT_MAX_RADIUS),
        falloff = falloff.coerceIn(LIGHT_MIN_FALLOFF, LIGHT_MAX_FALLOFF),
        cutoff = cutoff.coerceIn(LIGHT_MIN_CUTOFF, LIGHT_MAX_CUTOFF),
    )

    /** Build clamped [LightImageParams] if [textureUuidRaw] parses to a non-null UUID. */
    fun buildLightImageParams(
        textureUuidRaw: String,
        fov: Float,
        focus: Float,
        ambiance: Float,
    ): LightImageParams? {
        val uuid = BuildStudioTextureLogic.parseRequiredUuid(textureUuidRaw) ?: return null
        if (uuid.mostSignificantBits == 0L && uuid.leastSignificantBits == 0L) return null
        return LightImageParams(
            texture = uuid,
            fov = fov.coerceIn(PROJECTOR_MIN_FOV, PROJECTOR_MAX_FOV),
            focus = focus.coerceIn(PROJECTOR_MIN_FOCUS, PROJECTOR_MAX_FOCUS),
            ambiance = ambiance.coerceIn(PROJECTOR_MIN_AMBIANCE, PROJECTOR_MAX_AMBIANCE),
        )
    }

    /** Build clamped [FlexibleParams] from slider states and locale-formatted force X/Y/Z strings. */
    fun buildFlexibleParams(
        softness: Int,
        gravity: Float,
        drag: Float,
        wind: Float,
        tension: Float,
        forceXRaw: String,
        forceYRaw: String,
        forceZRaw: String,
        locale: Locale = Locale.getDefault(),
    ): FlexibleParams? {
        val fx = parseClampedFloat(forceXRaw, FLEX_MIN_FORCE, FLEX_MAX_FORCE, locale) ?: return null
        val fy = parseClampedFloat(forceYRaw, FLEX_MIN_FORCE, FLEX_MAX_FORCE, locale) ?: return null
        val fz = parseClampedFloat(forceZRaw, FLEX_MIN_FORCE, FLEX_MAX_FORCE, locale) ?: return null
        return FlexibleParams(
            softness = softness.coerceIn(FLEX_MIN_SOFTNESS, FLEX_MAX_SOFTNESS),
            gravity = gravity.coerceIn(FLEX_MIN_GRAVITY, FLEX_MAX_GRAVITY),
            drag = drag.coerceIn(FLEX_MIN_DRAG, FLEX_MAX_DRAG),
            wind = wind.coerceIn(FLEX_MIN_WIND, FLEX_MAX_WIND),
            tension = tension.coerceIn(FLEX_MIN_TENSION, FLEX_MAX_TENSION),
            force = Vec3(fx, fy, fz),
        )
    }

    /** Build clamped [ObjectPhysicsData] from shape type and locale-formatted numeric fields. */
    fun buildPhysicsData(
        shapeType: Int,
        densityRaw: String,
        frictionRaw: String,
        restitutionRaw: String,
        gravityRaw: String,
        locale: Locale = Locale.getDefault(),
    ): ObjectPhysicsData? {
        val density = parseClampedFloat(
            densityRaw,
            ObjectPhysicsData.MIN_DENSITY,
            ObjectPhysicsData.MAX_DENSITY,
            locale,
        ) ?: return null
        val friction = parseClampedFloat(
            frictionRaw,
            ObjectPhysicsData.MIN_FRICTION,
            ObjectPhysicsData.MAX_FRICTION,
            locale,
        ) ?: return null
        val restitution = parseClampedFloat(
            restitutionRaw,
            ObjectPhysicsData.MIN_RESTITUTION,
            ObjectPhysicsData.MAX_RESTITUTION,
            locale,
        ) ?: return null
        val gravity = parseClampedFloat(
            gravityRaw,
            ObjectPhysicsData.MIN_GRAVITY_MULTIPLIER,
            ObjectPhysicsData.MAX_GRAVITY_MULTIPLIER,
            locale,
        ) ?: return null
        return ObjectPhysicsData(
            physicsShapeType = shapeType,
            density = density,
            friction = friction,
            restitution = restitution,
            gravityMultiplier = gravity,
        ).clamped()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BuildStudioFeaturesTab(
    host: ViewerHost,
    selectedObject: SimObject,
    inspectInfo: ObjectPropertiesInfo?,
    inventoryState: InventoryState = InventoryState(),
    capabilities: Map<String, String>,
    isConnected: Boolean,
    disconnectedMsg: String,
    onOpenAssetPicker: (assetType: Int, title: String, onPicked: (UUID, String) -> Unit) -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onRecordFeatureEdit: (BuildFeaturesSnapshot, BuildFeaturesSnapshot) -> Unit = { _, _ -> },
    assetDisplayNames: Map<UUID, String> = emptyMap(),
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val activeGroupId by session.activeGroupId.collectAsState()
    val canModify = remember(inspectInfo, session.selfId, activeGroupId) {
        BuildStudioFeaturesLogic.canModifyObject(inspectInfo, session.selfId, activeGroupId)
    }
    val canEdit = isConnected && canModify

    val readOnlyMsg = stringResource(R.string.world_build_studio_features_read_only)
    val invalidNumberMsg = stringResource(R.string.world_build_studio_features_invalid_number)
    val invalidUuidMsg = stringResource(R.string.world_build_studio_invalid_uuid_error)
    val lightUpdatedMsg = stringResource(R.string.world_build_studio_features_light_updated)
    val lightDisabledMsg = stringResource(R.string.world_build_studio_features_light_disabled)
    val projectorUpdatedMsg = stringResource(R.string.world_build_studio_features_projector_updated)
    val projectorClearedMsg = stringResource(R.string.world_build_studio_features_projector_cleared)
    val projectorPickerTitle = stringResource(R.string.world_build_studio_features_projector_picker_title)
    val flexibleUpdatedMsg = stringResource(R.string.world_build_studio_features_flexible_updated)
    val flexibleDisabledMsg = stringResource(R.string.world_build_studio_features_flexible_disabled)
    val physicsUpdatedMsg = stringResource(R.string.world_build_studio_features_physics_updated)

    var localFeedback by remember(selectedObject.localId) {
        mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle)
    }

    fun reportFeedback(message: String, isError: Boolean = false) {
        localFeedback = if (isError) AsyncActionFeedback.Error(message) else AsyncActionFeedback.Success(message)
        onStatus(message, isError)
    }

    // ---- Point Light state ----
    val initialLight = selectedObject.light
    var committedLight by remember(selectedObject.localId, initialLight) {
        mutableStateOf(initialLight)
    }
    val initialProjector = selectedObject.lightImage
    var committedProjector by remember(selectedObject.localId, initialProjector) {
        mutableStateOf(initialProjector)
    }
    val initialFlexible = selectedObject.flexible
    var committedFlexible by remember(selectedObject.localId, initialFlexible) {
        mutableStateOf(initialFlexible)
    }
    var fetchedPhysics by remember(selectedObject.localId, selectedObject.physicsData) {
        mutableStateOf(selectedObject.physicsData)
    }

    fun currentFeaturesSnapshot(): BuildFeaturesSnapshot = BuildFeaturesSnapshot(
        light = committedLight,
        lightImage = committedProjector,
        flexible = committedFlexible,
        physicsData = fetchedPhysics ?: ObjectPhysicsData(),
    )

    val selectedObjectId = selectedObject.localId
    val resolvedLight = initialLight ?: BuildStudioFeaturesLogic.DEFAULT_BUILD_LIGHT
    var lightEnabled by remember(selectedObjectId, initialLight != null) { mutableStateOf(initialLight != null) }
    var lightR by remember(selectedObjectId, initialLight) { mutableFloatStateOf(resolvedLight.colorR) }
    var lightG by remember(selectedObjectId, initialLight) { mutableFloatStateOf(resolvedLight.colorG) }
    var lightB by remember(selectedObjectId, initialLight) { mutableFloatStateOf(resolvedLight.colorB) }
    var lightIntensity by remember(selectedObjectId, initialLight) { mutableFloatStateOf(resolvedLight.intensity) }
    var lightRadius by remember(selectedObjectId, initialLight) { mutableFloatStateOf(resolvedLight.radius) }
    var lightFalloff by remember(selectedObjectId, initialLight) { mutableFloatStateOf(resolvedLight.falloff) }
    var lightCutoff by remember(selectedObjectId, initialLight) { mutableFloatStateOf(resolvedLight.cutoff) }

    fun commitLight(enabled: Boolean) {
        val nextParams = if (enabled) {
            BuildStudioFeaturesLogic.buildLightParams(
                r = lightR,
                g = lightG,
                b = lightB,
                intensity = lightIntensity,
                radius = lightRadius,
                falloff = lightFalloff,
                cutoff = lightCutoff,
            )
        } else {
            null
        }
        val before = currentFeaturesSnapshot()
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { reportFeedback(it, isError = true) },
            ) {
                session.updateObjectLight(selectedObject.localId, nextParams)
            }
        ) {
            lightEnabled = enabled
            committedLight = nextParams
            onRecordFeatureEdit(before, before.copy(light = nextParams))
            reportFeedback(if (enabled) lightUpdatedMsg else lightDisabledMsg)
        }
    }

    // ---- Light Projector state ----
    val resolvedProjector = initialProjector ?: LightImageParams.DEFAULT
    val initialProjectorUuid = initialProjector?.takeIf { it.isSpotlight }?.texture?.toString().orEmpty()
    var projectorUuid by remember(selectedObjectId, initialProjector) {
        mutableStateOf(initialProjectorUuid)
    }
    var projectorUuidError by remember(selectedObjectId, initialProjector) {
        mutableStateOf<String?>(null)
    }
    var projectorFov by remember(selectedObjectId, initialProjector) {
        mutableFloatStateOf(resolvedProjector.fov)
    }
    var projectorFocus by remember(selectedObjectId, initialProjector) {
        mutableFloatStateOf(resolvedProjector.focus)
    }
    var projectorAmbiance by remember(selectedObjectId, initialProjector) {
        mutableFloatStateOf(resolvedProjector.ambiance)
    }

    fun commitProjector(uuidOverride: String = projectorUuid) {
        val params = BuildStudioFeaturesLogic.buildLightImageParams(
            textureUuidRaw = uuidOverride,
            fov = projectorFov,
            focus = projectorFocus,
            ambiance = projectorAmbiance,
        )
        if (params == null) {
            projectorUuidError = invalidUuidMsg
            reportFeedback(invalidUuidMsg, isError = true)
            return
        }
        projectorUuidError = null
        val before = currentFeaturesSnapshot()
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { reportFeedback(it, isError = true) },
            ) {
                session.updateObjectLightImage(selectedObject.localId, params)
            }
        ) {
            committedProjector = params
            onRecordFeatureEdit(before, before.copy(lightImage = params))
            reportFeedback(projectorUpdatedMsg)
        }
    }

    // ---- Flexible Path state ----
    val resolvedFlexible = initialFlexible ?: FlexibleParams()
    val resolvedFlexForce = resolvedFlexible.force
    var flexibleEnabled by remember(selectedObjectId, selectedObject.hasFlexible) {
        mutableStateOf(selectedObject.hasFlexible || initialFlexible != null)
    }
    var flexSoftness by remember(selectedObjectId, initialFlexible) {
        mutableIntStateOf(resolvedFlexible.softness)
    }
    var flexGravity by remember(selectedObjectId, initialFlexible) {
        mutableFloatStateOf(resolvedFlexible.gravity)
    }
    var flexDrag by remember(selectedObjectId, initialFlexible) {
        mutableFloatStateOf(resolvedFlexible.drag)
    }
    var flexWind by remember(selectedObjectId, initialFlexible) {
        mutableFloatStateOf(resolvedFlexible.wind)
    }
    var flexTension by remember(selectedObjectId, initialFlexible) {
        mutableFloatStateOf(resolvedFlexible.tension)
    }
    var flexForceX by remember(selectedObjectId, initialFlexible) {
        mutableStateOf(LocaleFormatters.formatTrimmedDecimal(resolvedFlexForce.x.toDouble(), 2))
    }
    var flexForceY by remember(selectedObjectId, initialFlexible) {
        mutableStateOf(LocaleFormatters.formatTrimmedDecimal(resolvedFlexForce.y.toDouble(), 2))
    }
    var flexForceZ by remember(selectedObjectId, initialFlexible) {
        mutableStateOf(LocaleFormatters.formatTrimmedDecimal(resolvedFlexForce.z.toDouble(), 2))
    }
    var flexForceError by remember(selectedObjectId, initialFlexible) { mutableStateOf(false) }

    fun commitFlexible(enabled: Boolean) {
        val before = currentFeaturesSnapshot()
        if (!enabled) {
            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { reportFeedback(it, isError = true) },
                ) {
                    session.updateObjectFlexible(selectedObject.localId, null)
                }
            ) {
                flexibleEnabled = false
                flexForceError = false
                committedFlexible = null
                onRecordFeatureEdit(before, before.copy(flexible = null))
                reportFeedback(flexibleDisabledMsg)
            }
            return
        }
        val params = BuildStudioFeaturesLogic.buildFlexibleParams(
            softness = flexSoftness,
            gravity = flexGravity,
            drag = flexDrag,
            wind = flexWind,
            tension = flexTension,
            forceXRaw = flexForceX,
            forceYRaw = flexForceY,
            forceZRaw = flexForceZ,
        )
        if (params == null) {
            flexForceError = true
            reportFeedback(invalidNumberMsg, isError = true)
            return
        }
        flexForceError = false
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { reportFeedback(it, isError = true) },
            ) {
                session.updateObjectFlexible(selectedObject.localId, params)
            }
        ) {
            flexibleEnabled = true
            committedFlexible = params
            onRecordFeatureEdit(before, before.copy(flexible = params))
            reportFeedback(flexibleUpdatedMsg)
        }
    }

    // ---- Physics state ----
    val hasPhysicsCap = !capabilities["GetObjectPhysicsData"].isNullOrBlank()
    val resolvedPhysics = fetchedPhysics ?: ObjectPhysicsData()
    var physicsShapeType by remember(selectedObjectId, fetchedPhysics) {
        mutableIntStateOf(resolvedPhysics.physicsShapeType)
    }
    var densityText by remember(selectedObjectId, fetchedPhysics) {
        mutableStateOf(
            LocaleFormatters.formatTrimmedDecimal(
                resolvedPhysics.density.toDouble(),
                1,
            ),
        )
    }
    var frictionText by remember(selectedObjectId, fetchedPhysics) {
        mutableStateOf(
            LocaleFormatters.formatTrimmedDecimal(
                resolvedPhysics.friction.toDouble(),
                2,
            ),
        )
    }
    var restitutionText by remember(selectedObjectId, fetchedPhysics) {
        mutableStateOf(
            LocaleFormatters.formatTrimmedDecimal(
                resolvedPhysics.restitution.toDouble(),
                2,
            ),
        )
    }
    var gravityMultText by remember(selectedObjectId, fetchedPhysics) {
        mutableStateOf(
            LocaleFormatters.formatTrimmedDecimal(
                resolvedPhysics.gravityMultiplier.toDouble(),
                2,
            ),
        )
    }
    var physicsNumberError by remember(selectedObjectId, fetchedPhysics) { mutableStateOf(false) }

    LaunchedEffect(selectedObject.localId, selectedObject.fullId, isConnected, hasPhysicsCap) {
        val fullId = selectedObject.fullId
        if (isConnected && hasPhysicsCap && fullId != null) {
            try {
                val loaded = session.requestObjectPhysicsData(fullId)
                if (loaded != null) {
                    fetchedPhysics = loaded
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun commitPhysics(shapeOverride: Int = physicsShapeType) {
        val data = BuildStudioFeaturesLogic.buildPhysicsData(
            shapeType = shapeOverride,
            densityRaw = densityText,
            frictionRaw = frictionText,
            restitutionRaw = restitutionText,
            gravityRaw = gravityMultText,
        )
        if (data == null) {
            physicsNumberError = true
            reportFeedback(invalidNumberMsg, isError = true)
            return
        }
        physicsNumberError = false
        val before = currentFeaturesSnapshot()
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { reportFeedback(it, isError = true) },
            ) {
                session.updateObjectPhysics(selectedObject.localId, data)
            }
        ) {
            physicsShapeType = data.physicsShapeType
            fetchedPhysics = data
            onRecordFeatureEdit(before, before.copy(physicsData = data))
            reportFeedback(physicsUpdatedMsg)
        }
    }

    val density = LocalLinkpointLook.current.densityTokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("build_features_tab"),
        verticalArrangement = Arrangement.spacedBy(density.sectionSpacing),
    ) {
        val bannerFeedback = when {
            !isConnected -> AsyncActionFeedback.Error(disconnectedMsg)
            !canModify -> AsyncActionFeedback.Error(readOnlyMsg)
            else -> localFeedback
        }
        LinkpointInlineStatusBanner(
            feedback = bannerFeedback,
            onDismiss = if (isConnected && canModify && localFeedback !is AsyncActionFeedback.Idle) {
                { localFeedback = AsyncActionFeedback.Idle }
            } else {
                null
            },
            testTag = "features_status_banner",
        )

        // ---- 1. Point Light ----
        ThemedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("features_light_card"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                ThemedSectionTitle(stringResource(R.string.world_build_studio_features_section_light))
                ThemedSwitchRow(
                    title = stringResource(R.string.world_build_studio_features_light_enable),
                    checked = lightEnabled,
                    enabled = canEdit,
                    onCheckedChange = { next -> commitLight(next) },
                    modifier = Modifier.testTag("features_light_toggle"),
                )
                if (lightEnabled) {
                    PbrColorCard(
                        title = stringResource(R.string.world_build_studio_features_light_color),
                        r = lightR,
                        g = lightG,
                        b = lightB,
                        enabled = canEdit,
                        onRChange = { lightR = it },
                        onGChange = { lightG = it },
                        onBChange = { lightB = it },
                        onCommit = { commitLight(true) },
                        testTagPrefix = "features_light_color",
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_light_intensity),
                        value = lightIntensity,
                        onValueChange = { lightIntensity = it },
                        valueRange = 0f..1f,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
                        onValueChangeFinished = { commitLight(true) },
                        modifier = Modifier.testTag("features_light_intensity"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_light_radius),
                        value = lightRadius,
                        onValueChange = { lightRadius = it },
                        valueRange = LIGHT_MIN_RADIUS..LIGHT_MAX_RADIUS,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatMeters(it) },
                        onValueChangeFinished = { commitLight(true) },
                        modifier = Modifier.testTag("features_light_radius"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_light_falloff),
                        value = lightFalloff,
                        onValueChange = { lightFalloff = it },
                        valueRange = LIGHT_MIN_FALLOFF..LIGHT_MAX_FALLOFF,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
                        onValueChangeFinished = { commitLight(true) },
                        modifier = Modifier.testTag("features_light_falloff"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_light_cutoff),
                        value = lightCutoff,
                        onValueChange = { lightCutoff = it },
                        valueRange = LIGHT_MIN_CUTOFF..LIGHT_MAX_CUTOFF,
                        enabled = canEdit,
                        valueFormatter = { "${LocaleFormatters.formatDecimal(it, decimals = 0)}°" },
                        onValueChangeFinished = { commitLight(true) },
                        modifier = Modifier.testTag("features_light_cutoff"),
                    )
                }
            }
        }

        // ---- 2. Light Projector ----
        ThemedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("features_projector_card"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                ThemedSectionTitle(stringResource(R.string.world_build_studio_features_section_projector))
                val resolvedProjectorName = remember(assetDisplayNames, projectorUuid) {
                    BuildStudioTextureLogic.resolveAssetDisplayName(
                        assetDisplayNames,
                        BuildStudioTextureLogic.parseRequiredUuid(projectorUuid),
                    )
                }
                if (resolvedProjectorName != null) {
                    Text(
                        text = resolvedProjectorName,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.primary,
                    )
                }
                ThemedTextField(
                    value = projectorUuid,
                    onValueChange = {
                        projectorUuid = it
                        projectorUuidError = null
                    },
                    label = { Text(stringResource(R.string.world_build_studio_features_projector_texture)) },
                    singleLine = true,
                    enabled = canEdit,
                    isError = projectorUuidError != null,
                    errorMessage = projectorUuidError,
                    supportingText = projectorUuidError?.let { err -> { Text(err) } },
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("features_projector_uuid"),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        enabled = canEdit,
                        variant = ThemedButtonVariant.OUTLINED,
                        onClick = {
                            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, projectorPickerTitle) { pickedId, _ ->
                                val pickedStr = pickedId.toString()
                                projectorUuid = pickedStr
                                commitProjector(pickedStr)
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("features_projector_pick"),
                    ) {
                        Text(stringResource(R.string.world_build_studio_features_projector_pick))
                    }
                    ThemedButton(
                        enabled = canEdit && projectorUuid.isNotBlank(),
                        onClick = { commitProjector() },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("features_projector_apply"),
                    ) {
                        Text(stringResource(R.string.world_build_studio_features_projector_apply))
                    }
                    ThemedButton(
                        enabled = canEdit && (projectorUuid.isNotBlank() || initialProjector?.isSpotlight == true),
                        variant = ThemedButtonVariant.TEXT,
                        onClick = {
                            val before = currentFeaturesSnapshot()
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { reportFeedback(it, isError = true) },
                                ) {
                                    session.updateObjectLightImage(selectedObject.localId, null)
                                }
                            ) {
                                projectorUuid = ""
                                projectorUuidError = null
                                committedProjector = null
                                onRecordFeatureEdit(before, before.copy(lightImage = null))
                                reportFeedback(projectorClearedMsg)
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("features_projector_clear"),
                    ) {
                        Text(stringResource(R.string.world_build_studio_features_projector_clear))
                    }
                }
                ThemedLabeledSlider(
                    label = stringResource(R.string.world_build_studio_features_projector_fov),
                    value = projectorFov,
                    onValueChange = { projectorFov = it },
                    valueRange = BuildStudioFeaturesLogic.PROJECTOR_MIN_FOV..BuildStudioFeaturesLogic.PROJECTOR_MAX_FOV,
                    enabled = canEdit,
                    valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
                    onValueChangeFinished = { if (projectorUuid.isNotBlank()) commitProjector() },
                    modifier = Modifier.testTag("features_projector_fov"),
                )
                ThemedLabeledSlider(
                    label = stringResource(R.string.world_build_studio_features_projector_focus),
                    value = projectorFocus,
                    onValueChange = { projectorFocus = it },
                    valueRange = BuildStudioFeaturesLogic.PROJECTOR_MIN_FOCUS..BuildStudioFeaturesLogic.PROJECTOR_MAX_FOCUS,
                    enabled = canEdit,
                    valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
                    onValueChangeFinished = { if (projectorUuid.isNotBlank()) commitProjector() },
                    modifier = Modifier.testTag("features_projector_focus"),
                )
                ThemedLabeledSlider(
                    label = stringResource(R.string.world_build_studio_features_projector_ambiance),
                    value = projectorAmbiance,
                    onValueChange = { projectorAmbiance = it },
                    valueRange = BuildStudioFeaturesLogic.PROJECTOR_MIN_AMBIANCE..BuildStudioFeaturesLogic.PROJECTOR_MAX_AMBIANCE,
                    enabled = canEdit,
                    valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
                    onValueChangeFinished = { if (projectorUuid.isNotBlank()) commitProjector() },
                    modifier = Modifier.testTag("features_projector_ambiance"),
                )
            }
        }

        // ---- 3. Flexible Path ----
        ThemedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("features_flexible_card"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                ThemedSectionTitle(stringResource(R.string.world_build_studio_features_section_flexible))
                ThemedSwitchRow(
                    title = stringResource(R.string.world_build_studio_features_flexible_enable),
                    checked = flexibleEnabled,
                    enabled = canEdit,
                    onCheckedChange = { next -> commitFlexible(next) },
                    modifier = Modifier.testTag("features_flexible_toggle"),
                )
                if (flexibleEnabled) {
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_flexible_softness),
                        value = flexSoftness.toFloat(),
                        onValueChange = { flexSoftness = it.roundToInt().coerceIn(0, 3) },
                        valueRange = 0f..3f,
                        steps = 2,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatInteger(it.roundToInt()) },
                        onValueChangeFinished = { commitFlexible(true) },
                        modifier = Modifier.testTag("features_flexible_softness"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_flexible_gravity),
                        value = flexGravity,
                        onValueChange = { flexGravity = it },
                        valueRange = BuildStudioFeaturesLogic.FLEX_MIN_GRAVITY..BuildStudioFeaturesLogic.FLEX_MAX_GRAVITY,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 1) },
                        onValueChangeFinished = { commitFlexible(true) },
                        modifier = Modifier.testTag("features_flexible_gravity"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_flexible_drag),
                        value = flexDrag,
                        onValueChange = { flexDrag = it },
                        valueRange = BuildStudioFeaturesLogic.FLEX_MIN_DRAG..BuildStudioFeaturesLogic.FLEX_MAX_DRAG,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 1) },
                        onValueChangeFinished = { commitFlexible(true) },
                        modifier = Modifier.testTag("features_flexible_drag"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_flexible_wind),
                        value = flexWind,
                        onValueChange = { flexWind = it },
                        valueRange = BuildStudioFeaturesLogic.FLEX_MIN_WIND..BuildStudioFeaturesLogic.FLEX_MAX_WIND,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 1) },
                        onValueChangeFinished = { commitFlexible(true) },
                        modifier = Modifier.testTag("features_flexible_wind"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_build_studio_features_flexible_tension),
                        value = flexTension,
                        onValueChange = { flexTension = it },
                        valueRange = BuildStudioFeaturesLogic.FLEX_MIN_TENSION..BuildStudioFeaturesLogic.FLEX_MAX_TENSION,
                        enabled = canEdit,
                        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 1) },
                        onValueChangeFinished = { commitFlexible(true) },
                        modifier = Modifier.testTag("features_flexible_tension"),
                    )
                    FeaturesNumericFieldsRow(
                        fields = listOf(
                            FeaturesNumericFieldSpec(
                                value = flexForceX,
                                onValueChange = {
                                    flexForceX = it
                                    flexForceError = false
                                },
                                label = stringResource(R.string.world_build_studio_features_flexible_force_x),
                                testTag = "features_flexible_force_x",
                            ),
                            FeaturesNumericFieldSpec(
                                value = flexForceY,
                                onValueChange = {
                                    flexForceY = it
                                    flexForceError = false
                                },
                                label = stringResource(R.string.world_build_studio_features_flexible_force_y),
                                testTag = "features_flexible_force_y",
                            ),
                            FeaturesNumericFieldSpec(
                                value = flexForceZ,
                                onValueChange = {
                                    flexForceZ = it
                                    flexForceError = false
                                },
                                label = stringResource(R.string.world_build_studio_features_flexible_force_z),
                                testTag = "features_flexible_force_z",
                            ),
                        ),
                        wideBreakpoint = 360.dp,
                        wideSpacing = 6.dp,
                        enabled = canEdit,
                        isError = flexForceError,
                        errorMessage = if (flexForceError) invalidNumberMsg else null,
                        host = host,
                    )
                    ThemedButton(
                        enabled = canEdit,
                        onClick = { commitFlexible(true) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("features_flexible_apply"),
                    ) {
                        Text(stringResource(R.string.world_build_studio_features_flexible_apply))
                    }
                }
            }
        }

        // ---- 4. Physics Shape Type & ExtraPhysics ----
        ThemedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("features_physics_card"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                ThemedSectionTitle(stringResource(R.string.world_build_studio_features_section_physics))
                val primLabel = stringResource(R.string.world_build_studio_features_physics_shape_prim)
                val convexLabel = stringResource(R.string.world_build_studio_features_physics_shape_convex)
                val noneLabel = stringResource(R.string.world_build_studio_features_physics_shape_none)
                val currentShapeLabel = when (fetchedPhysics?.physicsShapeType) {
                    ObjectPhysicsData.PHYSICS_SHAPE_PRIM -> primLabel
                    ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL -> convexLabel
                    ObjectPhysicsData.PHYSICS_SHAPE_NONE -> noneLabel
                    else -> BuildStudioFeaturesLogic.UNKNOWN_VALUE
                }
                Text(
                    text = stringResource(R.string.world_build_studio_features_physics_current, currentShapeLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("features_physics_current_shape"),
                )
                if (!hasPhysicsCap) {
                    Text(
                        text = stringResource(R.string.world_build_studio_features_physics_unavailable),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.testTag("features_physics_unavailable_note"),
                    )
                }
                Text(
                    text = stringResource(R.string.world_build_studio_features_physics_shape),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val shapes = listOf(
                        Triple(ObjectPhysicsData.PHYSICS_SHAPE_PRIM, primLabel, "features_physics_shape_prim"),
                        Triple(ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL, convexLabel, "features_physics_shape_convex"),
                        Triple(ObjectPhysicsData.PHYSICS_SHAPE_NONE, noneLabel, "features_physics_shape_none"),
                    )
                    for ((shapeCode, label, tag) in shapes) {
                        ThemedChip(
                            selected = physicsShapeType == shapeCode,
                            enabled = canEdit,
                            onClick = {
                                physicsShapeType = shapeCode
                                commitPhysics(shapeCode)
                            },
                            label = { Text(label) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(tag),
                        )
                    }
                }
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                BuildStudioPhysicsParamsSection(
                    densityText = densityText,
                    onDensityChange = {
                        densityText = it
                        physicsNumberError = false
                    },
                    frictionText = frictionText,
                    onFrictionChange = {
                        frictionText = it
                        physicsNumberError = false
                    },
                    restitutionText = restitutionText,
                    onRestitutionChange = {
                        restitutionText = it
                        physicsNumberError = false
                    },
                    gravityMultText = gravityMultText,
                    onGravityMultChange = {
                        gravityMultText = it
                        physicsNumberError = false
                    },
                    canEdit = canEdit,
                    physicsNumberError = physicsNumberError,
                    invalidNumberMsg = invalidNumberMsg,
                    host = host,
                    onCommitPhysics = { commitPhysics() },
                )
            }
        }
    }
}

@Composable
private fun BuildStudioPhysicsParamsSection(
    densityText: String,
    onDensityChange: (String) -> Unit,
    frictionText: String,
    onFrictionChange: (String) -> Unit,
    restitutionText: String,
    onRestitutionChange: (String) -> Unit,
    gravityMultText: String,
    onGravityMultChange: (String) -> Unit,
    canEdit: Boolean,
    physicsNumberError: Boolean,
    invalidNumberMsg: String,
    host: ViewerHost,
    onCommitPhysics: () -> Unit,
) {
    FeaturesNumericFieldsRow(
        fields = listOf(
            FeaturesNumericFieldSpec(
                value = densityText,
                onValueChange = onDensityChange,
                label = stringResource(R.string.world_build_studio_features_physics_density),
                testTag = "features_physics_density",
            ),
            FeaturesNumericFieldSpec(
                value = frictionText,
                onValueChange = onFrictionChange,
                label = stringResource(R.string.world_build_studio_features_physics_friction),
                testTag = "features_physics_friction",
            ),
        ),
        wideBreakpoint = 320.dp,
        wideSpacing = 8.dp,
        enabled = canEdit,
        isError = physicsNumberError,
        errorMessage = if (physicsNumberError) invalidNumberMsg else null,
        host = host,
    )
    FeaturesNumericFieldsRow(
        fields = listOf(
            FeaturesNumericFieldSpec(
                value = restitutionText,
                onValueChange = onRestitutionChange,
                label = stringResource(R.string.world_build_studio_features_physics_restitution),
                testTag = "features_physics_restitution",
            ),
            FeaturesNumericFieldSpec(
                value = gravityMultText,
                onValueChange = onGravityMultChange,
                label = stringResource(R.string.world_build_studio_features_physics_gravity),
                testTag = "features_physics_gravity",
            ),
        ),
        wideBreakpoint = 320.dp,
        wideSpacing = 8.dp,
        enabled = canEdit,
        isError = physicsNumberError,
        errorMessage = if (physicsNumberError) invalidNumberMsg else null,
        host = host,
    )
    ThemedButton(
        enabled = canEdit,
        onClick = onCommitPhysics,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("features_physics_apply"),
    ) {
        Text(stringResource(R.string.world_build_studio_features_physics_apply))
    }
}

private data class FeaturesNumericFieldSpec(
    val value: String,
    val onValueChange: (String) -> Unit,
    val label: String,
    val testTag: String,
)

@Composable
private fun FeaturesNumericFieldsRow(
    fields: List<FeaturesNumericFieldSpec>,
    wideBreakpoint: Dp,
    wideSpacing: Dp,
    enabled: Boolean,
    isError: Boolean,
    errorMessage: String?,
    host: ViewerHost,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth >= wideBreakpoint) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(wideSpacing),
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (field in fields) {
                    FeaturesNumericField(
                        field = field,
                        enabled = enabled,
                        isError = isError,
                        errorMessage = errorMessage,
                        host = host,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                for (field in fields) {
                    FeaturesNumericField(
                        field = field,
                        enabled = enabled,
                        isError = isError,
                        errorMessage = errorMessage,
                        host = host,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun FeaturesNumericField(
    field: FeaturesNumericFieldSpec,
    enabled: Boolean,
    isError: Boolean,
    errorMessage: String?,
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    ThemedTextField(
        value = field.value,
        onValueChange = field.onValueChange,
        label = { Text(field.label) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        errorMessage = errorMessage,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
            .worldTextInputFocus(host.worldInput)
            .testTag(field.testTag),
    )
}
