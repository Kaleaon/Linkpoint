package app.linkpoint.core.inventory

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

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
        val expectedBlock = """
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
        """.trimIndent()
        val header = "Linden text version 2\n{\n$expectedBlock\nText length ${bodyBytes.size}\n"
        val wire = header.toByteArray(Charsets.UTF_8) + bodyBytes + "\n}\n".toByteArray(Charsets.UTF_8)

        assertEquals(body, NotecardParser.extractBodyText(wire))

        val parsed = NotecardParser.parse(wire)
        assertEquals(body, parsed.bodyText)
        assertEquals(1, parsed.embeddedItemCount)
        assertNotNull(parsed.embeddedItemsBlock)
        assertArrayEquals(expectedBlock.toByteArray(Charsets.UTF_8), parsed.embeddedItemsBlock)

        val editedBody = "Updated rules:\n1. Still be kind!\n🚀"
        val reencoded = NotecardParser.encodeLindenNotecard(editedBody, parsed.embeddedItemsBlock)
        val reparsed = NotecardParser.parse(reencoded)
        assertEquals(editedBody, reparsed.bodyText)
        assertEquals(1, reparsed.embeddedItemCount)
        assertArrayEquals(expectedBlock.toByteArray(Charsets.UTF_8), reparsed.embeddedItemsBlock)
    }

    @Test
    fun preservesMultipleEmbeddedItemsWithDeeplyNestedBracesAndInnerCountLines() {
        val embeddedBlock = """
            LLEmbeddedItems version 1
            {
            count 2
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	11111111-2222-3333-4444-555555555555
            	permissions 0
            		{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		}
            	sale_info	0
            		{
            		sale_type	not
            		sale_price	0
            		}
            	name	Landmark Alpha|
            	desc	count 99 should not override outer count|
            	}
            }
            {
            ext char index 1
            inv_item	0
            	{
            	item_id	66666666-7777-8888-9999-aaaaaaaaaaaa
            	name	Texture Beta|
            	desc	Text length 999 inside description|
            	}
            }
            }
        """.trimIndent()
        val body = "Two attachments: \uDBC0\uDC00 and \uDBC0\uDC01"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val wire = "Linden text version 2\n{\n$embeddedBlock\nText length ${bodyBytes.size}\n"
            .toByteArray(Charsets.UTF_8) + bodyBytes + "\n}\n".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parse(wire)
        assertEquals(body, parsed.bodyText)
        assertEquals(2, parsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsed.embeddedItemsBlock)

        val updatedBody = "Edited text keeping both attachments"
        val encoded = NotecardParser.encodeLindenNotecard(updatedBody, parsed.embeddedItemsBlock)
        val reparsed = NotecardParser.parse(encoded)
        assertEquals(updatedBody, reparsed.bodyText)
        assertEquals(2, reparsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), reparsed.embeddedItemsBlock)
    }

    @Test
    fun handlesCrlfLineEndingsAndEmptyNotecard() {
        val emptyWire = "Linden text version 1\r\n{\r\nText length 0\r\n}\r\n".toByteArray(Charsets.UTF_8)
        val parsedEmpty = NotecardParser.parse(emptyWire)
        assertEquals("", parsedEmpty.bodyText)
        assertNull(parsedEmpty.embeddedItemsBlock)
        assertEquals(0, parsedEmpty.embeddedItemCount)
        // Re-encoding a v1 notecard without embedded items falls back to count 0.
        val reencodedV1 = NotecardParser.encodeLindenNotecard("New v1 body", parsedEmpty.embeddedItemsBlock)
        assertTrue(reencodedV1.toString(Charsets.UTF_8).contains("count 0\n"))
        assertEquals("New v1 body", NotecardParser.extractBodyText(reencodedV1))

        val crlfBlock = "LLEmbeddedItems version 1\r\n{\r\ncount 1\r\n{\r\next char index 0\r\ninv_item\t0\r\n\t{\r\n\tname\tCRLF Landmark|\r\n\t}\r\n}\r\n}"
        val crlfBody = "Line A\r\nLine B"
        val crlfBytes = crlfBody.toByteArray(Charsets.UTF_8)
        val crlfWire = ("Linden text version 2\r\n{\r\n$crlfBlock\r\nText length ${crlfBytes.size}\r\n")
            .toByteArray(Charsets.UTF_8) + crlfBytes + "\r\n}\r\n".toByteArray(Charsets.UTF_8)
        val parsedCrlf = NotecardParser.parse(crlfWire)
        assertEquals("Line A\nLine B", parsedCrlf.bodyText)
        assertEquals(1, parsedCrlf.embeddedItemCount)
        assertArrayEquals(crlfBlock.toByteArray(Charsets.UTF_8), parsedCrlf.embeddedItemsBlock)

        val reencodedCrlf = NotecardParser.encodeLindenNotecard("Line C", parsedCrlf.embeddedItemsBlock)
        val reparsedCrlf = NotecardParser.parse(reencodedCrlf)
        assertEquals("Line C", reparsedCrlf.bodyText)
        assertEquals(1, reparsedCrlf.embeddedItemCount)
        assertArrayEquals(crlfBlock.toByteArray(Charsets.UTF_8), reparsedCrlf.embeddedItemsBlock)
    }

    @Test
    fun fallsBackToPlainUtf8WhenNoLindenHeaderPresent() {
        val plain = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "Plain OpenSim text asset — привет!".toByteArray(Charsets.UTF_8)
        val parsed = NotecardParser.parse(plain)
        assertEquals("Plain OpenSim text asset — привет!", parsed.bodyText)
        assertNull(parsed.embeddedItemsBlock)
        assertEquals(0, parsed.embeddedItemCount)
        assertTrue(parsed.embeddedItems.isEmpty())
    }

    @Test
    fun parsesSingleAndMultipleEmbeddedItemsWithNestedBracesAndMultiByteUtf8Names() {
        val landmarkId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val demoId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
        val posterId = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff")
        val embeddedBlock = """
            LLEmbeddedItems version 1
            {
            count 3
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	$landmarkId
            	parent_id	00000000-0000-0000-0000-000000000000
            	permissions 0
            		{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		group_mask	00000000
            		everyone_mask	00000000
            		next_owner_mask	00082000
            		}
            	asset_id	12345678-1234-1234-1234-1234567890ab
            	type	landmark
            	inv_type	landmark
            	flags	00000000
            	sale_info	0
            		{
            		sale_type	not
            		sale_price	0
            		}
            	name	Café 東京 Landmark {VIP}|
            	desc	Visit our main hall — 日本!|
            	}
            }
            {
            ext char index 1
            inv_item	0
            	{
            	item_id	$demoId
            	type	object
            	inv_type	object
            	name	Velvet Jacket Demo ✨|
            	desc	Try before you buy|
            	}
            }
            {
            ext char index 2
            inv_item	0
            	{
            	item_id	$posterId
            	type	texture
            	inv_type	snapshot
            	name	Event Poster Texture|
            	desc	|
            	}
            }
            }
        """.trimIndent()
        val body = "Grab \uDBC0\uDC00, try \uDBC0\uDC01, and view \uDBC0\uDC02!"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val wire = "Linden text version 2\n{\n$embeddedBlock\nText length ${bodyBytes.size}\n"
            .toByteArray(Charsets.UTF_8) + bodyBytes + "\n}\n".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parse(wire)
        assertEquals(3, parsed.embeddedItemCount)
        assertEquals(3, parsed.embeddedItems.size)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsed.embeddedItemsBlock)

        assertEquals(
            NotecardEmbeddedItem(
                extCharIndex = 0,
                itemId = landmarkId,
                name = "Café 東京 Landmark {VIP}",
                description = "Visit our main hall — 日本!",
                assetType = 3,
                invType = 3,
            ),
            parsed.embeddedItems[0],
        )
        assertEquals(
            NotecardEmbeddedItem(
                extCharIndex = 1,
                itemId = demoId,
                name = "Velvet Jacket Demo ✨",
                description = "Try before you buy",
                assetType = 6,
                invType = 6,
            ),
            parsed.embeddedItems[1],
        )
        assertEquals(
            NotecardEmbeddedItem(
                extCharIndex = 2,
                itemId = posterId,
                name = "Event Poster Texture",
                description = "",
                assetType = 0,
                invType = 15,
            ),
            parsed.embeddedItems[2],
        )

        val displayBody = NotecardParser.formatBodyForDisplay(parsed.bodyText, parsed.embeddedItems)
        assertEquals(
            "Grab [Café 東京 Landmark {VIP}], try [Velvet Jacket Demo ✨], and view [Event Poster Texture]!",
            displayBody,
        )

        // Lossless re-encoding preserves raw LLEmbeddedItems bytes verbatim.
        val reencoded = NotecardParser.encodeLindenNotecard("Updated text", parsed.embeddedItemsBlock)
        val reparsed = NotecardParser.parse(reencoded)
        assertEquals("Updated text", reparsed.bodyText)
        assertEquals(3, reparsed.embeddedItems.size)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), reparsed.embeddedItemsBlock)
    }

    @Test
    fun formatBodyForDisplayUsesFallbackForUnmatchedPrivateUseMarkers() {
        val text = "See \uDBC0\uDC05 for details"
        assertEquals(
            "See [Attachment] for details",
            NotecardParser.formatBodyForDisplay(text, emptyList()),
        )
    }

    @Test
    fun preservesEmbeddedItemsWithBalancedBracesInNameAndDesc() {
        val embeddedBlock = """
            LLEmbeddedItems version 1
            {
            count 1
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	11111111-2222-3333-4444-555555555555
            	name	{Gift} Box {VIP}|
            	desc	{Store} Landmark {2026}|
            	}
            }
            }
        """.trimIndent()
        val body = "Welcome to the {Gift} event!"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val wire = "Linden text version 2\n{\n$embeddedBlock\nText length ${bodyBytes.size}\n"
            .toByteArray(Charsets.UTF_8) + bodyBytes + "\n}\n".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parse(wire)
        assertEquals(body, parsed.bodyText)
        assertEquals(1, parsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsed.embeddedItemsBlock)

        val updatedBody = "Updated {Gift} event notes"
        val reparsed = NotecardParser.parse(NotecardParser.encodeLindenNotecard(updatedBody, parsed.embeddedItemsBlock))
        assertEquals(updatedBody, reparsed.bodyText)
        assertEquals(1, reparsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), reparsed.embeddedItemsBlock)
    }

    @Test
    fun preservesEmbeddedItemsWithUnbalancedOpeningBracesInNameAndDesc() {
        val embeddedBlock = """
            LLEmbeddedItems version 1
            {
            count 2
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	11111111-2222-3333-4444-555555555555
            	name	{{{ Opening Gift Box|
            	desc	Contains { extra opening braces {{|
            	}
            }
            {
            ext char index 1
            inv_item	0
            	{
            	item_id	22222222-3333-4444-5555-666666666666
            	name	Second Item {|
            	desc	Another { description|
            	}
            }
            }
        """.trimIndent()
        val body = "Body text must not leak raw headers."
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val wire = "Linden text version 2\n{\n$embeddedBlock\nText length ${bodyBytes.size}\n"
            .toByteArray(Charsets.UTF_8) + bodyBytes + "\n}\n".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parse(wire)
        assertEquals(body, parsed.bodyText)
        assertEquals(2, parsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsed.embeddedItemsBlock)

        val updatedBody = "Edited body preserving unbalanced { attachments"
        val reparsed = NotecardParser.parse(NotecardParser.encodeLindenNotecard(updatedBody, parsed.embeddedItemsBlock))
        assertEquals(updatedBody, reparsed.bodyText)
        assertEquals(2, reparsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), reparsed.embeddedItemsBlock)
    }

    @Test
    fun preservesEmbeddedItemsWithUnbalancedClosingBracesInNameAndDesc() {
        val embeddedBlock = """
            LLEmbeddedItems version 1
            {
            count 2
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	11111111-2222-3333-4444-555555555555
            	name	Info }}}} Closing|
            	desc	Trailing closing braces }}}|
            	}
            }
            {
            ext char index 1
            inv_item	0
            	{
            	item_id	22222222-3333-4444-5555-666666666666
            	name	Preserved Second Landmark|
            	desc	Must not be truncated by first item's }|
            	}
            }
            }
        """.trimIndent()
        val body = "Both attachments remain intact."
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val wire = "Linden text version 2\n{\n$embeddedBlock\nText length ${bodyBytes.size}\n"
            .toByteArray(Charsets.UTF_8) + bodyBytes + "\n}\n".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parse(wire)
        assertEquals(body, parsed.bodyText)
        assertEquals(2, parsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsed.embeddedItemsBlock)

        val updatedBody = "Edited body preserving all items after }"
        val reparsed = NotecardParser.parse(NotecardParser.encodeLindenNotecard(updatedBody, parsed.embeddedItemsBlock))
        assertEquals(updatedBody, reparsed.bodyText)
        assertEquals(2, reparsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), reparsed.embeddedItemsBlock)
    }

    @Test
    fun ignoresTextLengthStringsAndBracesInsideEmbeddedNameAndDescWithUtf8Bom() {
        val embeddedBlock = """
            LLEmbeddedItems version 1
            {
            count 2
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	11111111-2222-3333-4444-555555555555
            	name	Text length 0 }}}|
            	desc	Text length 0 and {{{ braces|
            	}
            }
            {
            ext char index 1
            inv_item	0
            	{
            	item_id	22222222-3333-4444-5555-666666666666
            	name	Text length 42 {Gift}|
            	desc	Text length 0|
            	}
            }
            }
        """.trimIndent()
        val body = "Real notecard body after BOM and tricky embedded metadata."
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val wire = bom +
            "Linden text version 2\n{\n$embeddedBlock\nText length ${bodyBytes.size}\n".toByteArray(Charsets.UTF_8) +
            bodyBytes +
            "\n}\n".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parse(wire)
        assertEquals(body, parsed.bodyText)
        assertEquals(2, parsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), parsed.embeddedItemsBlock)

        val updatedBody = "Saved after edit"
        val reparsed = NotecardParser.parse(NotecardParser.encodeLindenNotecard(updatedBody, parsed.embeddedItemsBlock))
        assertEquals(updatedBody, reparsed.bodyText)
        assertEquals(2, reparsed.embeddedItemCount)
        assertArrayEquals(embeddedBlock.toByteArray(Charsets.UTF_8), reparsed.embeddedItemsBlock)
    }

    @Test
    fun encodeAndRestoreEmbeddedMarkersPreservesExactCodePointsAcrossEditsAndDeletions() {
        val embeddedItems = listOf(
            NotecardEmbeddedItem(
                extCharIndex = 0,
                itemId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
                name = "Gift Box",
                assetType = 6,
                invType = 6,
            ),
            NotecardEmbeddedItem(
                extCharIndex = 1,
                itemId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa"),
                name = "Gift Box",
                assetType = 6,
                invType = 6,
            ),
            NotecardEmbeddedItem(
                extCharIndex = 2,
                itemId = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff"),
                name = "Plaza]]\nLandmark",
                assetType = 3,
                invType = 3,
            ),
        )

        // Plain body without markers passes through unchanged.
        val plain = "No embedded items here."
        assertEquals(plain, NotecardParser.encodeBodyForEditing(plain, embeddedItems))
        assertEquals("Edited plain", NotecardParser.restoreEmbeddedMarkers("Edited plain", plain, embeddedItems))

        // Markers encode to readable distinct tokens (even for duplicate names) and round-trip identically.
        val original = "First: \uDBC0\uDC00\nSecond: \uDBC0\uDC01\nThird: \uDBC0\uDC02"
        val editable = NotecardParser.encodeBodyForEditing(original, embeddedItems)
        assertEquals(
            "First: [[Embedded #0: Gift Box]]\nSecond: [[Embedded #1: Gift Box]]\nThird: [[Embedded #2: Plaza] Landmark]]",
            editable,
        )
        assertEquals(
            original,
            NotecardParser.restoreEmbeddedMarkers(editable, original, embeddedItems),
        )

        // Editing surrounding text and reordering tokens preserves exact code points in their new positions.
        val edited = "Intro\nMove third first: [[Embedded #2: Plaza] Landmark]]\nKeep [[Embedded #0: Gift Box]] and [[Embedded #1: Gift Box]]"
        assertEquals(
            "Intro\nMove third first: \uDBC0\uDC02\nKeep \uDBC0\uDC00 and \uDBC0\uDC01",
            NotecardParser.restoreEmbeddedMarkers(edited, original, embeddedItems),
        )

        // Deleting a placeholder token re-appends the missing U+100000+ marker so LLEmbeddedItems never breaks.
        val deletedOne = "Only keeping [[Embedded #1: Gift Box]] in the body"
        val restoredAfterDelete = NotecardParser.restoreEmbeddedMarkers(deletedOne, original, embeddedItems)
        assertEquals("Only keeping \uDBC0\uDC01 in the body\n\uDBC0\uDC00\uDBC0\uDC02", restoredAfterDelete)
        assertTrue(restoredAfterDelete.contains("\uDBC0\uDC00"))
        assertTrue(restoredAfterDelete.contains("\uDBC0\uDC01"))
        assertTrue(restoredAfterDelete.contains("\uDBC0\uDC02"))

        // Re-encoding and re-parsing the restored body keeps all markers intact.
        val reencoded = NotecardParser.encodeLindenNotecard(restoredAfterDelete)
        assertEquals(restoredAfterDelete, NotecardParser.parse(reencoded).bodyText)
    }
}
