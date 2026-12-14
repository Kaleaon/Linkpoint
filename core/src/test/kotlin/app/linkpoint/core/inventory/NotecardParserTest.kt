package app.linkpoint.core.inventory

import org.junit.Assert.assertEquals
import org.junit.Test

class NotecardParserTest {

    @Test
    fun extractsMultiByteUtf8BodyFromLindenTextVersion2WithoutTrailingBrace() {
        val expected = "Café naïve — 東京タワー — 🚀✨\nSecond line with } braces { inside body!"
        val encoded = NotecardParser.encodeLindenNotecard(expected)
        val actual = NotecardParser.extractBodyText(encoded)
        assertEquals(expected, actual)
    }

    @Test
    fun handlesEmbeddedItemsBlockWithNestedBracesBeforeOuterTextLength() {
        val body = "Rules of the region:\n1. Be kind.\n2. Have fun!"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val header = """
            Linden text version 2
            {
            LLEmbeddedItems version 1
            {
            count 1
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	11111111-2222-3333-4444-555555555555
            	name	Embedded Landmark|
            	}
            }
            }
            Text length ${bodyBytes.size}
        """.trimIndent() + "\n"
        val wire = header.toByteArray(Charsets.UTF_8) + bodyBytes + "\n}\n".toByteArray(Charsets.UTF_8)

        assertEquals(body, NotecardParser.extractBodyText(wire))
    }

    @Test
    fun handlesCrlfLineEndingsAndEmptyNotecard() {
        val emptyWire = "Linden text version 1\r\n{\r\nText length 0\r\n}\r\n".toByteArray(Charsets.UTF_8)
        assertEquals("", NotecardParser.extractBodyText(emptyWire))

        val crlfBody = "Line A\r\nLine B"
        val crlfBytes = crlfBody.toByteArray(Charsets.UTF_8)
        val crlfWire = ("Linden text version 2\r\n{\r\nLLEmbeddedItems version 1\r\n{\r\ncount 0\r\n}\r\nText length ${crlfBytes.size}\r\n")
            .toByteArray(Charsets.US_ASCII) + crlfBytes + "\r\n}\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals("Line A\nLine B", NotecardParser.extractBodyText(crlfWire))
    }

    @Test
    fun fallsBackToPlainUtf8WhenNoLindenHeaderPresent() {
        val plain = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "Plain OpenSim text asset — привет!".toByteArray(Charsets.UTF_8)
        assertEquals("Plain OpenSim text asset — привет!", NotecardParser.extractBodyText(plain))
    }
}
