package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.net.toUri
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** Standard Second Life / OpenSim profile and classified bitflags. */
object ProfileFlagBits {
    const val ALLOW_PUBLISH: Long = 0x01L
    const val MATURE_PUBLISH: Long = 0x02L
    const val ONLINE: Long = 0x10L

    const val CLASSIFIED_MATURE: Int = 0x02
    const val CLASSIFIED_AUTO_RENEW: Int = 0x20
}

/** Standard Second Life / OpenSim classified directory categories (1..9). */
enum class ClassifiedCategory(val id: Int, val label: String, @param:StringRes val labelRes: Int) {
    SHOPPING(1, "Shopping", labelRes = R.string.enum_classified_category_shopping),
    LAND_RENTAL(2, "Land Rental", labelRes = R.string.enum_classified_category_land_rental),
    PROPERTY_RENTAL(3, "Property Rental", labelRes = R.string.enum_classified_category_property_rental),
    SPECIAL_ATTRACTION(4, "Special Attraction", labelRes = R.string.enum_classified_category_special_attraction),
    NEW_PRODUCTS(5, "New Products", labelRes = R.string.enum_classified_category_new_products),
    EMPLOYMENT(6, "Employment", labelRes = R.string.enum_classified_category_employment),
    WANTED(7, "Wanted", labelRes = R.string.enum_classified_category_wanted),
    SERVICE(8, "Service", labelRes = R.string.enum_classified_category_service),
    PERSONAL(9, "Personal", labelRes = R.string.enum_classified_category_personal),
    ;

    companion object {
        fun fromId(id: Int): ClassifiedCategory = entries.firstOrNull { it.id == id } ?: SHOPPING
    }
}

/** Parses an optional UUID string; returns `Result.success(null)` when blank or zero-UUID. */
internal fun parseOptionalUuid(raw: String): Result<UUID?> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return Result.success(null)
    return runCatching {
        val parsed = UUID.fromString(trimmed)
        parsed.takeUnless { it == Messages.NULL_UUID }
    }
}

/** Validates and normalizes an external web URL to safe `http://` or `https://` schemes only. */
internal fun parseSafeHttpUri(raw: String): Uri? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val normalized = if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        trimmed
    } else if (!trimmed.contains("://") && trimmed.contains('.')) {
        "https://$trimmed"
    } else {
        return null
    }
    val uri = runCatching { normalized.toUri() }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    return if ((scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()) uri else null
}

/** Converts Second Life global coordinates into local region coordinates `(0..255, 0..255, z)`. */
internal fun globalToLocalCoords(posGlobalX: Double, posGlobalY: Double, posGlobalZ: Double): Triple<Float, Float, Float> {
    val lx = (((posGlobalX % 256.0) + 256.0) % 256.0).toFloat()
    val ly = (((posGlobalY % 256.0) + 256.0) % 256.0).toFloat()
    return Triple(lx, ly, posGlobalZ.toFloat())
}

internal fun formatGlobalLocation(simName: String, posGlobalX: Double, posGlobalY: Double, posGlobalZ: Double): String {
    val (lx, ly, lz) = globalToLocalCoords(posGlobalX, posGlobalY, posGlobalZ)
    return "$simName (${lx.toInt()}, ${ly.toInt()}, ${lz.toInt()})"
}

internal fun copyTextToClipboard(context: Context, label: String, text: String): Boolean = runCatching {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    true
}.getOrDefault(false)

/**
 * Decodes and renders an in-world Second Life texture (profile portrait, First Life photo,
 * or Pick/Classified snapshot) using [ViewerHost.textures], flipping bottom-up GPU rows back
 * to top-down UI orientation off the main thread.
 */
@Composable
internal fun ProfileTexturePreview(
    host: ViewerHost,
    textureId: UUID?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    isAvatarPortrait: Boolean = false,
    previewSize: Dp = 88.dp,
) {
    val cs = MaterialTheme.colorScheme
    val validId = textureId?.takeUnless { it == Messages.NULL_UUID }
    val maxDimensionPx = with(LocalDensity.current) { previewSize.roundToPx().coerceAtLeast(1) }
    var imageBitmap by remember(validId, maxDimensionPx) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(validId, maxDimensionPx) {
        imageBitmap = null
        if (validId == null) return@LaunchedEffect
        val decoded = host.textures.awaitTexture(validId) ?: return@LaunchedEffect
        imageBitmap = withContext(Dispatchers.Default) {
            decoded.toUiBitmap(maxDimensionPx)?.asImageBitmap()
        }
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerHighest,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = modifier,
    ) {
        val bmp = imageBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isAvatarPortrait) Icons.Filled.Person else Icons.Filled.Image,
                    contentDescription = contentDescription,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

internal const val DEFAULT_PROFILE_PREVIEW_MAX_PX = 256

internal fun TextureData.toUiBitmap(
    maxDimensionPx: Int = DEFAULT_PROFILE_PREVIEW_MAX_PX,
): Bitmap? {
    if (pixelFormat != TexturePixelFormat.RGBA8) return null
    if (levels.isEmpty() || width <= 0 || height <= 0) return null
    val targetPx = maxDimensionPx.coerceAtLeast(1)

    var firstValidLevel = -1
    var coveringLevel = -1
    var validLevelCount = 0
    for (levelIndex in levels.indices) {
        val raw = levels[levelIndex]
        val lw = levelWidth(levelIndex)
        val lh = levelHeight(levelIndex)
        val requiredBytes = lw.toLong() * lh.toLong() * 4L
        if (raw.isEmpty() || requiredBytes <= 0L || raw.size.toLong() < requiredBytes) continue
        if (firstValidLevel < 0) firstValidLevel = levelIndex
        validLevelCount += 1
        if (lw >= targetPx && lh >= targetPx) {
            coveringLevel = levelIndex
        }
    }
    val selectedLevel = if (coveringLevel >= 0) coveringLevel else firstValidLevel
    if (selectedLevel < 0) return null

    val raw = levels[selectedLevel]
    val lw = levelWidth(selectedLevel)
    val lh = levelHeight(selectedLevel)
    val rowBytes = lw * 4
    val totalBytes = rowBytes * lh
    val pixelBytes = if (isTopDown) {
        if (raw.size == totalBytes) raw else raw.copyOf(totalBytes)
    } else {
        ByteArray(totalBytes).also { flipped ->
            for (y in 0 until lh) {
                val srcOffset = (lh - 1 - y) * rowBytes
                raw.copyInto(flipped, destinationOffset = y * rowBytes, startIndex = srcOffset, endIndex = srcOffset + rowBytes)
            }
        }
    }

    return runCatching {
        val bmp = createBitmap(lw, lh)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(pixelBytes))
        if (validLevelCount == 1 && max(lw, lh) > targetPx) {
            val scale = targetPx.toFloat() / max(lw, lh).toFloat()
            val dstW = (lw * scale).roundToInt().coerceIn(1, targetPx)
            val dstH = (lh * scale).roundToInt().coerceIn(1, targetPx)
            val scaled = bmp.scale(dstW, dstH)
            if (scaled !== bmp && !bmp.isRecycled) {
                bmp.recycle()
            }
            scaled
        } else {
            bmp
        }
    }.getOrNull()
}
