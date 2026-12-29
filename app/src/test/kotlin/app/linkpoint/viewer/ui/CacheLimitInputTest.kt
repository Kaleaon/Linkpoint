package app.linkpoint.viewer.ui

import app.linkpoint.core.cache.AssetCacheManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class CacheLimitInputTest {

    @Test
    fun parsesGbInputsUpTo100GbAndRejectsOutOfRange() {
        assertEquals(256, CacheLimitInputCodec.parseToMb("0.25", inGb = true))
        assertEquals(1536, CacheLimitInputCodec.parseToMb("1.5", inGb = true))
        assertEquals(2048, CacheLimitInputCodec.parseToMb("2", inGb = true))
        assertEquals(AssetCacheManager.MAX_TOTAL_CACHE_MB, CacheLimitInputCodec.parseToMb("100", inGb = true))
        assertEquals(10240, CacheLimitInputCodec.parseToMb("10,0", inGb = true))

        assertNull(CacheLimitInputCodec.parseToMb("0.1", inGb = true))
        assertNull(CacheLimitInputCodec.parseToMb("100.1", inGb = true))
        assertNull(CacheLimitInputCodec.parseToMb("-5", inGb = true))
        assertNull(CacheLimitInputCodec.parseToMb("abc", inGb = true))
        assertNull(CacheLimitInputCodec.parseToMb("", inGb = true))
    }

    @Test
    fun parsesMbInputsUpTo102400MbAndFormatsCleanly() {
        assertEquals(256, CacheLimitInputCodec.parseToMb("256", inGb = false))
        assertEquals(4096, CacheLimitInputCodec.parseToMb("4096", inGb = false))
        assertEquals(102_400, CacheLimitInputCodec.parseToMb("102400", inGb = false))

        assertNull(CacheLimitInputCodec.parseToMb("128", inGb = false))
        assertNull(CacheLimitInputCodec.parseToMb("102401", inGb = false))

        assertEquals("2", CacheLimitInputCodec.formatForInput(2048, inGb = true, locale = Locale.US))
        assertEquals("1.5", CacheLimitInputCodec.formatForInput(1536, inGb = true, locale = Locale.US))
        assertEquals("100", CacheLimitInputCodec.formatForInput(102_400, inGb = true, locale = Locale.US))
        assertEquals("2048", CacheLimitInputCodec.formatForInput(2048, inGb = false, locale = Locale.US))

        val germanFormatted = CacheLimitInputCodec.formatForInput(1536, inGb = true, locale = Locale.GERMANY)
        assertEquals("1,5", germanFormatted)
        assertEquals(1536, CacheLimitInputCodec.parseToMb(germanFormatted, inGb = true))
        assertEquals("2", CacheLimitInputCodec.formatForInput(2048, inGb = true, locale = Locale.GERMANY))

        // Arabic-Indic digits and Arabic decimal separator
        assertEquals(1536, CacheLimitInputCodec.parseToMb("١٫٥", inGb = true))
        assertEquals(256, CacheLimitInputCodec.parseToMb("٢٥٦", inGb = false))
        val arabicFormatted = CacheLimitInputCodec.formatForInput(1536, inGb = true, locale = Locale.forLanguageTag("ar-EG"))
        assertEquals(1536, CacheLimitInputCodec.parseToMb(arabicFormatted, inGb = true))

        // Multiple decimal separators rejected
        assertNull(CacheLimitInputCodec.parseToMb("1,2,3", inGb = true))
        assertNull(CacheLimitInputCodec.parseToMb("1.2,3", inGb = true))
    }
}
