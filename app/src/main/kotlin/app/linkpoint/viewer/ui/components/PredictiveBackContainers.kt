package app.linkpoint.viewer.ui.components

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import app.linkpoint.viewer.theme.LocalLinkpointMotion
import app.linkpoint.viewer.theme.MotionResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pure visual transform values for a right-docked overlay drawer during predictive back.
 */
data class DrawerBackTransform(
    val translationX: Float,
    val scrimAlpha: Float,
)

/**
 * Pure visual transform values for a modal bottom sheet or dialog during predictive back.
 */
data class SheetBackTransform(
    val translationY: Float,
    val scale: Float,
    val alpha: Float,
)

/**
 * Pure visual transform values for a sub-screen or full-screen overlay during predictive back.
 */
data class ContentHostBackTransform(
    val translationX: Float,
    val scale: Float,
    val alpha: Float,
)

/**
 * Pure, JVM-testable transform calculations for Linkpoint's predictive back preview containers.
 *
 * When [reducedMotion] is `true` (system animator duration scale == 0 or in-app Reduce Motion),
 * all intermediate transforms clamp to identity so dismissal remains an instant state transition.
 */
object PredictiveBackDefaults {
    const val DRAWER_MAX_SLIDE_FRACTION: Float = 0.45f
    const val DRAWER_MAX_SCRIM_FADE_FRACTION: Float = 0.75f
    const val SHEET_MAX_TRANSLATION_FRACTION: Float = 0.14f
    const val SHEET_MIN_TRANSLATION_PX: Float = 48f
    const val SHEET_MAX_SCALE_REDUCTION: Float = 0.06f
    const val SHEET_MAX_ALPHA_REDUCTION: Float = 0.12f
    const val CONTENT_MAX_TRANSLATION_FRACTION: Float = 0.12f
    const val CONTENT_MAX_SCALE_REDUCTION: Float = 0.05f
    const val CONTENT_MAX_ALPHA_REDUCTION: Float = 0.08f

    fun computeDrawerTransform(
        progress: Float,
        widthPx: Float,
        baseScrimAlpha: Float,
        reducedMotion: Boolean,
    ): DrawerBackTransform {
        val safeBaseAlpha = baseScrimAlpha.coerceIn(0f, 1f)
        if (reducedMotion) {
            return DrawerBackTransform(
                translationX = 0f,
                scrimAlpha = safeBaseAlpha,
            )
        }
        val clamped = progress.coerceIn(0f, 1f)
        val safeWidth = widthPx.coerceAtLeast(0f)
        return DrawerBackTransform(
            translationX = safeWidth * DRAWER_MAX_SLIDE_FRACTION * clamped,
            scrimAlpha = (safeBaseAlpha * (1f - clamped * DRAWER_MAX_SCRIM_FADE_FRACTION)).coerceIn(0f, 1f),
        )
    }

    fun computeSheetTransform(
        progress: Float,
        heightPx: Float,
        reducedMotion: Boolean,
    ): SheetBackTransform {
        if (reducedMotion) {
            return SheetBackTransform(
                translationY = 0f,
                scale = 1f,
                alpha = 1f,
            )
        }
        val clamped = progress.coerceIn(0f, 1f)
        val travel = (heightPx.coerceAtLeast(0f) * SHEET_MAX_TRANSLATION_FRACTION)
            .coerceAtLeast(SHEET_MIN_TRANSLATION_PX)
        return SheetBackTransform(
            translationY = travel * clamped,
            scale = 1f - (SHEET_MAX_SCALE_REDUCTION * clamped),
            alpha = 1f - (SHEET_MAX_ALPHA_REDUCTION * clamped),
        )
    }

    fun computeContentHostTransform(
        progress: Float,
        swipeEdge: Int,
        widthPx: Float,
        reducedMotion: Boolean,
    ): ContentHostBackTransform {
        if (reducedMotion) {
            return ContentHostBackTransform(
                translationX = 0f,
                scale = 1f,
                alpha = 1f,
            )
        }
        val clamped = progress.coerceIn(0f, 1f)
        val direction = if (swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
        val safeWidth = widthPx.coerceAtLeast(0f)
        return ContentHostBackTransform(
            translationX = direction * safeWidth * CONTENT_MAX_TRANSLATION_FRACTION * clamped,
            scale = 1f - (CONTENT_MAX_SCALE_REDUCTION * clamped),
            alpha = 1f - (CONTENT_MAX_ALPHA_REDUCTION * clamped),
        )
    }

    fun computeZenChromePreviewAlpha(
        progress: Float,
        reducedMotion: Boolean,
    ): Float {
        if (reducedMotion) return 0f
        return progress.coerceIn(0f, 1f)
    }
}

/**
 * Reusable state holder for driving progressive predictive-back visuals with spring-back
 * recovery on [CancellationException] and reduced-motion clamping.
 */
@Stable
class PredictiveBackPreviewState(
    private val resetScope: CoroutineScope,
) {
    private val progressAnimatable = Animatable(0f)
    private var resetJob: Job? = null

    var swipeEdge: Int by mutableIntStateOf(BackEventCompat.EDGE_LEFT)
        private set

    val progress: Float
        get() = progressAnimatable.value

    suspend fun onEvent(
        event: BackEventCompat,
        reducedMotion: Boolean,
        previewEnabled: Boolean = true,
        onProgressChanged: ((Float) -> Unit)? = null,
    ) {
        resetJob?.cancel()
        resetJob = null
        swipeEdge = event.swipeEdge
        val target = if (reducedMotion || !previewEnabled) {
            0f
        } else {
            event.progress.coerceIn(0f, 1f)
        }
        progressAnimatable.snapTo(target)
        onProgressChanged?.invoke(target)
    }

    suspend fun onCompleted(onProgressChanged: ((Float) -> Unit)? = null) {
        resetJob?.cancel()
        resetJob = null
        progressAnimatable.snapTo(0f)
        onProgressChanged?.invoke(0f)
    }

    fun onCancelled(
        reducedMotion: Boolean,
        previewEnabled: Boolean = true,
        animationSpec: FiniteAnimationSpec<Float> = MotionResolver.default().settleSpec(),
        onProgressChanged: ((Float) -> Unit)? = null,
    ) {
        resetJob?.cancel()
        resetJob = resetScope.launch {
            if (reducedMotion || !previewEnabled) {
                progressAnimatable.snapTo(0f)
                onProgressChanged?.invoke(0f)
            } else {
                val _ = progressAnimatable.animateTo(
                    targetValue = 0f,
                    animationSpec = animationSpec,
                ) {
                    onProgressChanged?.invoke(value)
                }
                onProgressChanged?.invoke(0f)
            }
        }
    }

    suspend fun resetImmediate(onProgressChanged: ((Float) -> Unit)? = null) {
        resetJob?.cancel()
        resetJob = null
        if (progressAnimatable.value != 0f) {
            progressAnimatable.snapTo(0f)
        }
        onProgressChanged?.invoke(0f)
    }
}

@Composable
fun rememberPredictiveBackPreviewState(): PredictiveBackPreviewState {
    val scope = rememberCoroutineScope()
    return remember(scope) { PredictiveBackPreviewState(scope) }
}

/**
 * Modifier applying [PredictiveBackDefaults.computeSheetTransform] to an overlay or bottom sheet
 * driven by a shared [progress] value.
 */
fun Modifier.predictiveBackSheetPreview(
    progress: Float,
    reducedMotion: Boolean,
): Modifier {
    if (progress <= 0f || reducedMotion) return this
    return graphicsLayer {
        val transform = PredictiveBackDefaults.computeSheetTransform(
            progress = progress,
            heightPx = size.height,
            reducedMotion = false,
        )
        translationY = transform.translationY
        scaleX = transform.scale
        scaleY = transform.scale
        alpha = transform.alpha
        transformOrigin = TransformOrigin(0.5f, 1f)
    }
}

/**
 * Predictive-back container for right-docked overlay drawers (e.g., Places, Notification Center).
 * Slides the panel toward the right edge and optionally fades a scrim as the user swipes back,
 * springing cleanly back to `0f` if the gesture is cancelled.
 */
@Composable
fun PredictiveBackDrawerContainer(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    scrimColor: Color = Color.Unspecified,
    onProgressChanged: ((Float) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val motion = LocalLinkpointMotion.current
    val reducedMotion = rememberReducedMotionEnabled() || motion.isMotionCollapsed
    val previewState = rememberPredictiveBackPreviewState()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnProgressChanged by rememberUpdatedState(onProgressChanged)

    LaunchedEffect(enabled) {
        if (!enabled) {
            previewState.resetImmediate(currentOnProgressChanged)
        }
    }

    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        try {
            progressFlow.collect { event ->
                previewState.onEvent(
                    event = event,
                    reducedMotion = reducedMotion,
                    onProgressChanged = currentOnProgressChanged,
                )
            }
            currentOnDismiss()
            previewState.onCompleted(currentOnProgressChanged)
        } catch (e: CancellationException) {
            previewState.onCancelled(
                reducedMotion = reducedMotion,
                animationSpec = motion.settleSpec(),
                onProgressChanged = currentOnProgressChanged,
            )
            throw e
        }
    }

    val currentProgress = previewState.progress

    if (scrimColor != Color.Unspecified) {
        val scrimAlpha = PredictiveBackDefaults.computeDrawerTransform(
            progress = currentProgress,
            widthPx = 0f,
            baseScrimAlpha = scrimColor.alpha,
            reducedMotion = reducedMotion,
        ).scrimAlpha
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor.copy(alpha = scrimAlpha)),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val transform = PredictiveBackDefaults.computeDrawerTransform(
                            progress = currentProgress,
                            widthPx = size.width,
                            baseScrimAlpha = scrimColor.alpha,
                            reducedMotion = reducedMotion,
                        )
                        translationX = transform.translationX
                    },
                content = content,
            )
        }
    } else {
        Box(
            modifier = modifier.graphicsLayer {
                val transform = PredictiveBackDefaults.computeDrawerTransform(
                    progress = currentProgress,
                    widthPx = size.width,
                    baseScrimAlpha = 1f,
                    reducedMotion = reducedMotion,
                )
                translationX = transform.translationX
            },
            content = content,
        )
    }
}

/**
 * Predictive-back container for modal sheets and dialogs that translates downward and scales
 * slightly during swipe progress before committing dismissal.
 */
@Composable
fun PredictiveBackSheetContainer(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onProgressChanged: ((Float) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val motion = LocalLinkpointMotion.current
    val reducedMotion = rememberReducedMotionEnabled() || motion.isMotionCollapsed
    val previewState = rememberPredictiveBackPreviewState()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnProgressChanged by rememberUpdatedState(onProgressChanged)

    LaunchedEffect(enabled) {
        if (!enabled) {
            previewState.resetImmediate(currentOnProgressChanged)
        }
    }

    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        try {
            progressFlow.collect { event ->
                previewState.onEvent(
                    event = event,
                    reducedMotion = reducedMotion,
                    onProgressChanged = currentOnProgressChanged,
                )
            }
            currentOnDismiss()
            previewState.onCompleted(currentOnProgressChanged)
        } catch (e: CancellationException) {
            previewState.onCancelled(
                reducedMotion = reducedMotion,
                animationSpec = motion.settleSpec(),
                onProgressChanged = currentOnProgressChanged,
            )
            throw e
        }
    }

    Box(
        modifier = modifier.predictiveBackSheetPreview(
            progress = previewState.progress,
            reducedMotion = reducedMotion,
        ),
        content = content,
    )
}

/**
 * Predictive-back container for sub-screens and full-screen overlays that shifts content
 * horizontally according to [BackEventCompat.swipeEdge] and scales gently during swipe progress.
 */
@Composable
fun PredictiveBackContentHost(
    enabled: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    previewEnabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val motion = LocalLinkpointMotion.current
    val reducedMotion = rememberReducedMotionEnabled() || motion.isMotionCollapsed
    val previewState = rememberPredictiveBackPreviewState()
    val currentOnBack by rememberUpdatedState(onBack)

    LaunchedEffect(enabled, previewEnabled) {
        if (!enabled || !previewEnabled) {
            previewState.resetImmediate()
        }
    }

    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        try {
            progressFlow.collect { event ->
                previewState.onEvent(
                    event = event,
                    reducedMotion = reducedMotion,
                    previewEnabled = previewEnabled,
                )
            }
            currentOnBack()
            previewState.onCompleted()
        } catch (e: CancellationException) {
            previewState.onCancelled(
                reducedMotion = reducedMotion,
                previewEnabled = previewEnabled,
                animationSpec = motion.settleSpec(),
            )
            throw e
        }
    }

    val currentProgress = previewState.progress
    val currentEdge = previewState.swipeEdge

    Box(
        modifier = modifier.graphicsLayer {
            if (currentProgress > 0f && !reducedMotion && previewEnabled) {
                val transform = PredictiveBackDefaults.computeContentHostTransform(
                    progress = currentProgress,
                    swipeEdge = currentEdge,
                    widthPx = size.width,
                    reducedMotion = false,
                )
                translationX = transform.translationX
                scaleX = transform.scale
                scaleY = transform.scale
                alpha = transform.alpha
            }
        },
        content = content,
    )
}
