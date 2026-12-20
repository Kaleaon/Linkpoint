package app.linkpoint.core.inventory

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySaleType
import app.linkpoint.core.model.InventoryState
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

        val landmarkAssetId = UUID.fromString("12345678-1234-1234-1234-1234567890ab")
        assertEquals(landmarkAssetId, parsed.embeddedItems[0].assetId)
        assertNotNull(parsed.embeddedItems[0].rawInvItemBlock)
        assertEquals(
            NotecardEmbeddedItem(
                extCharIndex = 0,
                itemId = landmarkId,
                name = "Café 東京 Landmark {VIP}",
                description = "Visit our main hall — 日本!",
                assetType = 3,
                invType = 3,
                assetId = landmarkAssetId,
                rawInvItemBlock = parsed.embeddedItems[0].rawInvItemBlock,
            ),
            parsed.embeddedItems[0],
        )
        assertNull(parsed.embeddedItems[1].assetId)
        assertNotNull(parsed.embeddedItems[1].rawInvItemBlock)
        assertEquals(
            NotecardEmbeddedItem(
                extCharIndex = 1,
                itemId = demoId,
                name = "Velvet Jacket Demo ✨",
                description = "Try before you buy",
                assetType = 6,
                invType = 6,
                assetId = null,
                rawInvItemBlock = parsed.embeddedItems[1].rawInvItemBlock,
            ),
            parsed.embeddedItems[1],
        )
        assertNull(parsed.embeddedItems[2].assetId)
        assertNotNull(parsed.embeddedItems[2].rawInvItemBlock)
        assertEquals(
            NotecardEmbeddedItem(
                extCharIndex = 2,
                itemId = posterId,
                name = "Event Poster Texture",
                description = "",
                assetType = 0,
                invType = 15,
                assetId = null,
                rawInvItemBlock = parsed.embeddedItems[2].rawInvItemBlock,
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
    fun serializesEmbeddedItemsMatchingLindenFormatAndSanitizesPipeAndNewlines() {
        val itemId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val parentId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val assetId = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val creatorId = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val ownerId = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val landmark = InventoryItem(
            id = itemId,
            parentId = parentId,
            name = "VIP | Hall\nMain",
            assetType = 3,
            invType = 3,
            description = "Line 1\r\nLine 2 | Pipe",
            assetId = assetId,
            flags = 0x12,
            creatorId = creatorId,
            ownerId = ownerId,
            baseMask = 0x7FFFFFFFL,
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
            groupMask = 0L,
            everyoneMask = 0L,
            nextOwnerMask = InventoryItem.PERM_COPY,
            saleType = InventorySaleType.COPY,
            salePrice = 50,
            creationDate = 1700001234,
        )

        val embedded = listOf(NotecardParser.fromInventoryItem(landmark, extCharIndex = 0))
        val serialized = NotecardParser.serializeEmbeddedItems(embedded)
        val wireText = serialized.toString(Charsets.UTF_8)

        assertTrue(wireText.startsWith("LLEmbeddedItems version 1\n{\ncount 1\n"))
        assertTrue(wireText.contains("ext char index 0\n"))
        assertTrue(wireText.contains("inv_item\t0\n"))
        assertTrue(wireText.contains("item_id\t$itemId\n"))
        assertTrue(wireText.contains("parent_id\t$parentId\n"))
        assertTrue(wireText.contains("permissions 0\n"))
        assertTrue(wireText.contains("base_mask\t7fffffff\n"))
        assertTrue(wireText.contains("owner_mask\t0000a000\n"))
        assertTrue(wireText.contains("next_owner_mask\t00008000\n"))
        assertTrue(wireText.contains("asset_id\t$assetId\n"))
        assertTrue(wireText.contains("type\tlandmark\n"))
        assertTrue(wireText.contains("inv_type\tlandmark\n"))
        assertTrue(wireText.contains("flags\t00000012\n"))
        assertTrue(wireText.contains("sale_info\t0\n"))
        assertTrue(wireText.contains("sale_type\tcopy\n"))
        assertTrue(wireText.contains("sale_price\t50\n"))
        assertTrue(wireText.contains("name\tVIP   Hall Main|\n"))
        assertTrue(wireText.contains("desc\tLine 1 Line 2   Pipe|\n"))
        assertTrue(wireText.contains("creation_date\t1700001234\n"))

        val encoded = NotecardParser.encodeLindenNotecard("Visit \uDBC0\uDC00", serialized)
        val reparsed = NotecardParser.parse(encoded)
        assertEquals("Visit \uDBC0\uDC00", reparsed.bodyText)
        assertEquals(1, reparsed.embeddedItemCount)
        assertEquals(1, reparsed.embeddedItems.size)
        val parsedItem = reparsed.embeddedItems.single()
        assertEquals(0, parsedItem.extCharIndex)
        assertEquals(itemId, parsedItem.itemId)
        assertEquals(assetId, parsedItem.assetId)
        assertEquals(3, parsedItem.assetType)
        assertEquals(3, parsedItem.invType)
        assertEquals("VIP   Hall Main", parsedItem.name)
        assertEquals("Line 1 Line 2   Pipe", parsedItem.description)
    }

    @Test
    fun appendAndRemoveSynchronizePrivateUseMarkersAndReindexRemainingItems() {
        val itemA = InventoryItem(
            id = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111"),
            parentId = UUID.randomUUID(),
            name = "Landmark A",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.fromString("aaaaaaaa-2222-4222-8222-222222222222"),
        )
        val itemB = InventoryItem(
            id = UUID.fromString("bbbbbbbb-1111-4111-8111-111111111111"),
            parentId = UUID.randomUUID(),
            name = "Poster B",
            assetType = 0,
            invType = 0,
            description = "",
            assetId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222"),
        )
        val itemC = InventoryItem(
            id = UUID.fromString("cccccccc-1111-4111-8111-111111111111"),
            parentId = UUID.randomUUID(),
            name = "Sound C",
            assetType = 1,
            invType = 1,
            description = "",
            assetId = UUID.fromString("cccccccc-2222-4222-8222-222222222222"),
        )

        val (body1, items1) = NotecardParser.appendEmbeddedItem("Check: ", emptyList(), itemA)
        assertEquals("Check: \uDBC0\uDC00", body1)
        assertEquals(listOf(0), items1.map { it.extCharIndex })

        val (body2, items2) = NotecardParser.appendEmbeddedItem("$body1 + ", items1, itemB)
        assertEquals("Check: \uDBC0\uDC00 + \uDBC0\uDC01", body2)
        assertEquals(listOf(0, 1), items2.map { it.extCharIndex })

        val (body3, items3) = NotecardParser.appendEmbeddedItem("$body2 + ", items2, itemC)
        assertEquals("Check: \uDBC0\uDC00 + \uDBC0\uDC01 + \uDBC0\uDC02", body3)
        assertEquals(listOf(0, 1, 2), items3.map { it.extCharIndex })

        // Remove the middle item (index 1, Poster B): its marker disappears and Sound C re-indexes 2 -> 1.
        val (bodyAfterRemove, itemsAfterRemove) = NotecardParser.removeEmbeddedItem(body3, items3, removeIndex = 1)
        assertEquals("Check: \uDBC0\uDC00 +  + \uDBC0\uDC01", bodyAfterRemove)
        assertEquals(listOf(0, 1), itemsAfterRemove.map { it.extCharIndex })
        assertEquals(listOf("Landmark A", "Sound C"), itemsAfterRemove.map { it.name })
        assertEquals(
            "Check: [Landmark A] +  + [Sound C]",
            NotecardParser.formatBodyForDisplay(bodyAfterRemove, itemsAfterRemove),
        )
    }

    @Test
    fun appendNeverClaimsOrphanBodyMarkerIndexAndRemoveKeepsSharedMarkerForSurvivor() {
        val added = InventoryItem(
            id = UUID.fromString("dddddddd-1111-4111-8111-111111111111"),
            parentId = UUID.randomUUID(),
            name = "Added",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.fromString("dddddddd-2222-4222-8222-222222222222"),
        )
        // Body marker #1 has no embedded entry (orphan). Appending must
        // skip index 1 instead of claiming the orphan position.
        val (bodyAfterAppend, itemsAfterAppend) = NotecardParser.appendEmbeddedItem(
            "Orphan: \uDBC0\uDC01 + ",
            emptyList(),
            added,
        )
        assertEquals(listOf(2), itemsAfterAppend.map { it.extCharIndex })
        assertEquals("Orphan: \uDBC0\uDC01 + \uDBC0\uDC02", bodyAfterAppend)

        // Two entries share ext index 0 (malformed block). Removing the
        // first must keep the shared marker for the survivor, re-indexed
        // to its new position, instead of deleting the marker outright.
        val shared = listOf(
            NotecardEmbeddedItem(
                extCharIndex = 0,
                itemId = UUID.fromString("11111111-1111-4111-8111-111111111111"),
                name = "First",
                assetType = 3,
                invType = 3,
            ),
            NotecardEmbeddedItem(
                extCharIndex = 0,
                itemId = UUID.fromString("22222222-2222-4222-8222-222222222222"),
                name = "Survivor",
                assetType = 3,
                invType = 3,
            ),
            NotecardEmbeddedItem(
                extCharIndex = 1,
                itemId = UUID.fromString("33333333-3333-4333-8333-333333333333"),
                name = "Tail",
                assetType = 3,
                invType = 3,
            ),
        )
        val (bodyAfterRemove, itemsAfterRemove) = NotecardParser.removeEmbeddedItem(
            "A \uDBC0\uDC00 B \uDBC0\uDC01",
            shared,
            removeIndex = 0,
        )
        assertEquals(listOf("Survivor", "Tail"), itemsAfterRemove.map { it.name })
        assertEquals(listOf(0, 1), itemsAfterRemove.map { it.extCharIndex })
        assertEquals("A \uDBC0\uDC00 B \uDBC0\uDC01", bodyAfterRemove)
        assertEquals(
            "A [Survivor] B [Tail]",
            NotecardParser.formatBodyForDisplay(bodyAfterRemove, itemsAfterRemove),
        )
    }

    @Test
    fun losslessRoundTripPreservesUnmodifiedLegacyInvItemBlockWhenAppendingNewItem() {
        val legacyId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val legacyBlock = """
            LLEmbeddedItems version 1
            {
            count 1
            {
            ext char index 0
            inv_item	0
            	{
            	item_id	$legacyId
            	custom_sim_tag	preserve-me-verbatim
            	asset_id	12345678-1234-1234-1234-1234567890ab
            	type	landmark
            	inv_type	landmark
            	name	Legacy Landmark|
            	desc	Original|
            	}
            }
            }
        """.trimIndent()
        val body = "Legacy: \uDBC0\uDC00"
        val wire = "Linden text version 2\n{\n$legacyBlock\nText length ${body.toByteArray(Charsets.UTF_8).size}\n"
            .toByteArray(Charsets.UTF_8) + body.toByteArray(Charsets.UTF_8) + "\n}\n".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parse(wire)
        val newTex = InventoryItem(
            id = UUID.fromString("99999999-1111-4111-8111-111111111111"),
            parentId = UUID.randomUUID(),
            name = "Added Texture",
            assetType = 0,
            invType = 0,
            description = "Promo",
            assetId = UUID.fromString("88888888-1111-4111-8111-111111111111"),
        )
        val (updatedBody, updatedItems) = NotecardParser.appendEmbeddedItem(parsed.bodyText, parsed.embeddedItems, newTex)
        val serialized = NotecardParser.serializeEmbeddedItems(updatedItems)
        val serializedText = serialized.toString(Charsets.UTF_8)

        assertTrue(
            "Unmodified legacy inv_item metadata must be preserved verbatim",
            serializedText.contains("\tcustom_sim_tag\tpreserve-me-verbatim\n"),
        )
        val reparsed = NotecardParser.parse(NotecardParser.encodeLindenNotecard(updatedBody, serialized))
        assertEquals(2, reparsed.embeddedItems.size)
        assertEquals(legacyId, reparsed.embeddedItems[0].itemId)
        assertEquals(newTex.id, reparsed.embeddedItems[1].itemId)
    }

    @Test
    fun embedEligibilityRejectsLinksTrashLibraryNoCopyAndNoTransfer() {
        val rootId = UUID.randomUUID()
        val normalFolderId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val libraryRootId = UUID.randomUUID()
        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                normalFolderId to InventoryFolder(normalFolderId, rootId, "Objects", 6, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                libraryRootId to InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
            ),
        )
        val eligible = InventoryItem(
            id = UUID.randomUUID(),
            parentId = normalFolderId,
            name = "Full Perm Landmark",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
        )
        assertNull(NotecardParser.embedEligibilityError(state, eligible))
        assertNotNull(NotecardParser.embedEligibilityError(state, eligible.copy(assetType = 24)))
        assertNotNull(NotecardParser.embedEligibilityError(state, eligible.copy(parentId = trashId)))
        assertNotNull(NotecardParser.embedEligibilityError(state, eligible.copy(parentId = libraryRootId)))
        assertNotNull(NotecardParser.embedEligibilityError(state, eligible.copy(ownerMask = InventoryItem.PERM_TRANSFER)))
        assertNotNull(NotecardParser.embedEligibilityError(state, eligible.copy(ownerMask = InventoryItem.PERM_COPY)))
        assertNotNull(NotecardParser.embedEligibilityError(state, eligible.copy(ownerMask = 0L)))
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
