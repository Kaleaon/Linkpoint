package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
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
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.ViewerHost
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Standard Second Life / OpenSim profile and classified bitflags. */
object ProfileFlagBits {
    const val ALLOW_PUBLISH: Long = 0x01L
    const val MATURE_PUBLISH: Long = 0x02L
    const val ONLINE: Long = 0x10L

    const val CLASSIFIED_MATURE: Int = 0x02
    const val CLASSIFIED_AUTO_RENEW: Int = 0x20
}

/** Standard Second Life / OpenSim classified directory categories (1..9). */
enum class ClassifiedCategory(val id: Int, val label: String) {
    SHOPPING(1, "Shopping"),
    LAND_RENTAL(2, "Land Rental"),
    PROPERTY_RENTAL(3, "Property Rental"),
    SPECIAL_ATTRACTION(4, "Special Attraction"),
    NEW_PRODUCTS(5, "New Products"),
    EMPLOYMENT(6, "Employment"),
    WANTED(7, "Wanted"),
    SERVICE(8, "Service"),
    PERSONAL(9, "Personal"),
    ;

    companion object {
        fun fromId(id: Int): ClassifiedCategory =
            entries.firstOrNull { it.id == id } ?: SHOPPING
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

internal fun copyTextToClipboard(context: Context, label: String, text: String): Boolean =
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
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
) {
    val cs = MaterialTheme.colorScheme
    val validId = textureId?.takeUnless { it == Messages.NULL_UUID }
    var imageBitmap by remember(validId) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(validId) {
        imageBitmap = null
        if (validId == null) return@LaunchedEffect
        val decoded = host.textures.awaitTexture(validId) ?: return@LaunchedEffect
        imageBitmap = withContext(Dispatchers.Default) {
            decoded.toUiBitmap()?.asImageBitmap()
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

private fun TextureData.toUiBitmap(): Bitmap? {
    val raw = levels.firstOrNull() ?: return null
    if (width <= 0 || height <= 0) return null
    val rowBytes = width * 4
    if (raw.size < rowBytes * height) return null
    val flipped = ByteArray(rowBytes * height)
    for (y in 0 until height) {
        val srcOffset = (height - 1 - y) * rowBytes
        System.arraycopy(raw, srcOffset, flipped, y * rowBytes, rowBytes)
    }
    return runCatching {
        val bmp = createBitmap(width, height)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(flipped))
        bmp
    }.getOrNull()
}
