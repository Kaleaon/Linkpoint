package app.linkpoint.wear

import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.wear.ui.WearStatusPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class WearStatusPaletteContrastTest {
    private val wcagAaMinContrast = 4.5

    @Test
    fun `status palette exposes unified accessible hex tokens`() {
        assertEquals(0xFF4CAF50.toInt(), WearStatusPalette.statusArgb(connected = true, PresenceStatus.ONLINE))
        assertEquals(0xFFCC7A00.toInt(), WearStatusPalette.statusArgb(connected = true, PresenceStatus.AWAY))
        assertEquals(0xFFCC7A00.toInt(), WearStatusPalette.statusArgb(connected = true, PresenceStatus.BUSY))
        assertEquals(0xFF8C97A8.toInt(), WearStatusPalette.statusArgb(connected = false, PresenceStatus.ONLINE))
    }

    @Test
    fun `every status and feedback text color meets WCAG AA contrast on TitleCard and Tile surfaces`() {
        val foregrounds = listOf(
            "Online" to WearStatusPalette.ONLINE_ARGB,
            "Away" to WearStatusPalette.AWAY_ARGB,
            "Busy" to WearStatusPalette.BUSY_ARGB,
            "Offline" to WearStatusPalette.OFFLINE_ARGB,
            "Error" to WearStatusPalette.ERROR_ARGB,
            "Primary text" to WearStatusPalette.TEXT_PRIMARY_ARGB,
            "Secondary text" to WearStatusPalette.TEXT_SECONDARY_ARGB,
        )
        val backgrounds = listOf(
            "TitleCard surface" to WearStatusPalette.CARD_SURFACE_ARGB,
            "Tile background" to WearStatusPalette.TILE_BACKGROUND_ARGB,
        )

        for ((fgName, fgArgb) in foregrounds) {
            for ((bgName, bgArgb) in backgrounds) {
                val ratio = contrastRatio(fgArgb, bgArgb)
                assertTrue(
                    "$fgName (#${fgArgb.toUInt().toString(16)}) on $bgName (#${bgArgb.toUInt().toString(16)}) " +
                        "has contrast $ratio, expected >= $wcagAaMinContrast",
                    ratio >= wcagAaMinContrast,
                )
            }
        }

        val amberLabelRatio = contrastRatio(WearStatusPalette.TEXT_ON_AMBER_ARGB, WearStatusPalette.AWAY_ARGB)
        assertTrue(
            "Text on Away/Busy chip has contrast $amberLabelRatio, expected >= $wcagAaMinContrast",
            amberLabelRatio >= wcagAaMinContrast,
        )
    }

    private fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(argb: Int): Double {
        val r = linearizeChannel(((argb shr 16) and 0xFF) / 255.0)
        val g = linearizeChannel(((argb shr 8) and 0xFF) / 255.0)
        val b = linearizeChannel((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun linearizeChannel(channel: Double): Double = if (channel <= 0.03928) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}
