package app.linkpoint.wear.ui

import androidx.annotation.ColorInt
import androidx.compose.ui.graphics.Color
import app.linkpoint.core.tools.PresenceStatus

/**
 * Shared accessible color palette for the `:wear` companion UI and Wear Tile.
 *
 * All status foreground colors ([ONLINE_ARGB], [AWAY_ARGB], [BUSY_ARGB], [OFFLINE_ARGB],
 * [ERROR_ARGB]) meet WCAG AA (>= 4.5:1) contrast against both [CARD_SURFACE_ARGB] and
 * [TILE_BACKGROUND_ARGB].
 */
object WearStatusPalette {
    @ColorInt
    const val ONLINE_ARGB: Int = 0xFF4CAF50.toInt()

    @ColorInt
    const val AWAY_ARGB: Int = 0xFFCC7A00.toInt()

    @ColorInt
    const val BUSY_ARGB: Int = 0xFFCC7A00.toInt()

    @ColorInt
    const val OFFLINE_ARGB: Int = 0xFF8C97A8.toInt()

    @ColorInt
    const val ERROR_ARGB: Int = 0xFFFF8A80.toInt()

    @ColorInt
    const val CARD_SURFACE_ARGB: Int = 0xFF171A21.toInt()

    @ColorInt
    const val TILE_BACKGROUND_ARGB: Int = 0xFF000000.toInt()

    @ColorInt
    const val TEXT_PRIMARY_ARGB: Int = 0xFFF3F6FA.toInt()

    @ColorInt
    const val TEXT_SECONDARY_ARGB: Int = 0xFFB6C0D0.toInt()

    @ColorInt
    const val TEXT_ON_AMBER_ARGB: Int = 0xFF000000.toInt()

    @ColorInt
    const val VOICE_LIVE_ARGB: Int = 0xFF238650.toInt()

    @ColorInt
    const val VOICE_MUTED_ARGB: Int = 0xFF5A6577.toInt()

    @ColorInt
    const val CHIP_SURFACE_ARGB: Int = 0xFF283142.toInt()

    @ColorInt
    const val CHIP_DISABLED_ARGB: Int = 0xFF1E2430.toInt()

    @ColorInt
    const val DANGER_ARGB: Int = 0xFFB71C1C.toInt()

    val Online: Color = Color(ONLINE_ARGB)
    val Away: Color = Color(AWAY_ARGB)
    val Busy: Color = Color(BUSY_ARGB)
    val Offline: Color = Color(OFFLINE_ARGB)
    val Error: Color = Color(ERROR_ARGB)
    val CardSurface: Color = Color(CARD_SURFACE_ARGB)
    val TextPrimary: Color = Color(TEXT_PRIMARY_ARGB)
    val TextSecondary: Color = Color(TEXT_SECONDARY_ARGB)
    val TextOnAmber: Color = Color(TEXT_ON_AMBER_ARGB)
    val VoiceLive: Color = Color(VOICE_LIVE_ARGB)
    val VoiceMuted: Color = Color(VOICE_MUTED_ARGB)
    val Danger: Color = Color(DANGER_ARGB)

    @ColorInt
    fun statusArgb(connected: Boolean, presenceStatus: PresenceStatus): Int = when {
        !connected -> OFFLINE_ARGB
        presenceStatus == PresenceStatus.AWAY -> AWAY_ARGB
        presenceStatus == PresenceStatus.BUSY -> BUSY_ARGB
        else -> ONLINE_ARGB
    }

    fun statusColor(connected: Boolean, presenceStatus: PresenceStatus): Color = Color(statusArgb(connected, presenceStatus))
}
