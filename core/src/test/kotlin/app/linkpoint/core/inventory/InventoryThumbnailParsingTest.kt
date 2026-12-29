package app.linkpoint.core.inventory

import app.linkpoint.core.createTestViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID

class InventoryThumbnailParsingTest {

    private val noopHttp = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(200, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(200, ByteArray(0))
    }

    @Test
    fun parseLlsdThumbnailIdHandlesValidMapNilEmptyAndMissing() {
        val thumbUuid = UUID.fromString("11111111-2222-4333-8444-555555555555")

        assertEquals(thumbUuid, parseLlsdThumbnailId(mapOf("asset_id" to thumbUuid)))
        assertEquals(thumbUuid, parseLlsdThumbnailId(mapOf("asset_id" to thumbUuid.toString())))
        assertEquals(thumbUuid, parseLlsdThumbnailId(thumbUuid))
        assertEquals(thumbUuid, parseLlsdThumbnailId(thumbUuid.toString()))

        assertNull(parseLlsdThumbnailId(null))
        assertNull(parseLlsdThumbnailId(emptyMap<String, Any?>()))
        assertNull(parseLlsdThumbnailId(mapOf("asset_id" to Llsd.NIL_UUID)))
        assertNull(parseLlsdThumbnailId(mapOf("asset_id" to Llsd.NIL_UUID.toString())))
        assertNull(parseLlsdThumbnailId(mapOf("asset_id" to "")))
        assertNull(parseLlsdThumbnailId(mapOf("asset_id" to "not-a-uuid")))
    }

    @Test
    fun parseInventorySkeletonExtractsFolderThumbnailIdAndHandlesEmptyOrNil() {
        val rootId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val outfitWithThumbId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
        val outfitEmptyThumbId = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc")
        val outfitNilThumbId = UUID.fromString("dddddddd-dddd-4ddd-8ddd-dddddddddddd")
        val thumbAssetId = UUID.fromString("12345678-1234-4234-8234-123456789abc")

        val skeleton = listOf(
            mapOf(
                "folder_id" to rootId.toString(),
                "parent_id" to Llsd.NIL_UUID.toString(),
                "name" to "My Inventory",
                "type_default" to 8,
                "version" to 1,
            ),
            mapOf(
                "folder_id" to outfitWithThumbId.toString(),
                "parent_id" to rootId.toString(),
                "name" to "Cyberpunk Neon",
                "type_default" to 47,
                "version" to 3,
                "thumbnail" to mapOf("asset_id" to thumbAssetId),
            ),
            mapOf(
                "folder_id" to outfitEmptyThumbId.toString(),
                "parent_id" to rootId.toString(),
                "name" to "Cleared Outfit",
                "type_default" to 47,
                "version" to 2,
                "thumbnail" to emptyMap<String, Any>(),
            ),
            mapOf(
                "folder_id" to outfitNilThumbId.toString(),
                "parent_id" to rootId.toString(),
                "name" to "Nil Thumb Outfit",
                "type_default" to 47,
                "version" to 2,
                "thumbnail" to mapOf("asset_id" to Llsd.NIL_UUID.toString()),
            ),
        )

        val folders = LoginClient.parseInventorySkeleton(skeleton).associateBy { it.id }

        assertNull(folders.getValue(rootId).thumbnailId)
        assertEquals(thumbAssetId, folders.getValue(outfitWithThumbId).thumbnailId)
        assertNull(folders.getValue(outfitEmptyThumbId).thumbnailId)
        assertNull(folders.getValue(outfitNilThumbId).thumbnailId)
    }

    @Test
    fun parseLlsdInventoryItemExtractsThumbnailIdAndHandlesEmptyOrNil() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val parentId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
            val ownerId = UUID.fromString("99999999-0000-4000-8000-000000000009")
            val itemWithThumbId = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002")
            val itemEmptyThumbId = UUID.fromString("cccccccc-0000-4000-8000-000000000003")
            val itemNilThumbId = UUID.fromString("dddddddd-0000-4000-8000-000000000004")
            val thumbAssetId = UUID.fromString("eeeeeeee-0000-4000-8000-000000000005")

            val parsedWithThumb = session.parseLlsdInventoryItem(
                mapOf(
                    "item_id" to itemWithThumbId,
                    "parent_id" to parentId,
                    "owner_id" to ownerId,
                    "name" to "Cyber Jacket",
                    "type" to 5,
                    "inv_type" to 18,
                    "thumbnail" to mapOf("asset_id" to thumbAssetId),
                ),
            )
            val parsedEmptyThumb = session.parseLlsdInventoryItem(
                mapOf(
                    "item_id" to itemEmptyThumbId,
                    "parent_id" to parentId,
                    "owner_id" to ownerId,
                    "name" to "Plain Shirt",
                    "type" to 5,
                    "inv_type" to 18,
                    "thumbnail" to emptyMap<String, Any>(),
                ),
            )
            val parsedNilThumb = session.parseLlsdInventoryItem(
                mapOf(
                    "item_id" to itemNilThumbId,
                    "parent_id" to parentId,
                    "owner_id" to ownerId,
                    "name" to "Nil Shirt",
                    "type" to 5,
                    "inv_type" to 18,
                    "thumbnail" to mapOf("asset_id" to Llsd.NIL_UUID),
                ),
            )

            assertEquals(thumbAssetId, parsedWithThumb?.thumbnailId)
            assertNull(parsedEmptyThumb?.thumbnailId)
            assertNull(parsedNilThumb?.thumbnailId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun parseLlsdInventoryItemParsesLlsdDateIsoBinaryEpochAndFallbackCrc32() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val parentId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000011")
            val ownerId = UUID.fromString("99999999-0000-4000-8000-000000000019")
            val itemId = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000012")
            val assetId = UUID.fromString("cccccccc-0000-4000-8000-000000000013")

            fun parseWithCreatedAt(createdAt: Any?) = session.parseLlsdInventoryItem(
                buildMap {
                    put("item_id", itemId)
                    put("parent_id", parentId)
                    put("owner_id", ownerId)
                    put("asset_id", assetId)
                    put("name", "Dated Item")
                    put("type", 5)
                    put("inv_type", 18)
                    if (createdAt != null) {
                        put("created_at", createdAt)
                    }
                },
            )

            // XML LLSD <date> -> LlsdDate ISO-8601 (whole seconds, fractional seconds, padded whitespace)
            val expectedIsoEpoch = Instant.parse("2026-04-01T12:34:56Z").epochSecond.toInt()
            val xmlItemMap = Llsd.parseXml(
                """
                <llsd>
                  <map>
                    <key>item_id</key><uuid>$itemId</uuid>
                    <key>parent_id</key><uuid>$parentId</uuid>
                    <key>owner_id</key><uuid>$ownerId</uuid>
                    <key>asset_id</key><uuid>$assetId</uuid>
                    <key>name</key><string>XML Dated Item</string>
                    <key>type</key><integer>5</integer>
                    <key>inv_type</key><integer>18</integer>
                    <key>created_at</key><date>2026-04-01T12:34:56Z</date>
                  </map>
                </llsd>
                """.trimIndent(),
            ).asLlsdMap()
            assertNotNull(xmlItemMap)
            val parsedFromXml = session.parseLlsdInventoryItem(xmlItemMap!!)
            assertNotNull(parsedFromXml)
            assertEquals(expectedIsoEpoch, parsedFromXml!!.creationDate)

            // Fallback CRC32 when crc is absent must reflect the parsed creationDate, not 0.
            assertEquals(parsedFromXml.computeCrc32(), parsedFromXml.crc32)
            assertNotEquals(parsedFromXml.copy(creationDate = 0).computeCrc32(), parsedFromXml.crc32)

            val parsedFractionalIso = parseWithCreatedAt(LlsdDate("  2026-04-01T12:34:56.789Z  "))
            assertEquals(expectedIsoEpoch, parsedFractionalIso?.creationDate)

            // Binary LLSD 'd' tag -> LlsdDate(b.double.toString()) (scientific and decimal forms)
            val binaryDateBytes = ByteBuffer.allocate(9)
                .put('d'.code.toByte())
                .putDouble(1_700_000_000.0)
                .array()
            val binaryDate = LlsdBinary.parse(binaryDateBytes).value
            assertEquals(LlsdDate("1.7E9"), binaryDate)
            assertEquals(1_700_000_000, parseWithCreatedAt(binaryDate)?.creationDate)
            assertEquals(1_712_345_678, parseWithCreatedAt(LlsdDate("1712345678.5"))?.creationDate)
            assertEquals(1_712_345_678, parseWithCreatedAt(LlsdDate(" 1712345678 "))?.creationDate)

            // Empty, non-finite, malformed, and missing/null values safely fall back to 0.
            assertEquals(0, parseWithCreatedAt(LlsdDate(""))?.creationDate)
            assertEquals(0, parseWithCreatedAt(LlsdDate("   "))?.creationDate)
            assertEquals(0, parseWithCreatedAt(LlsdDate("NaN"))?.creationDate)
            assertEquals(0, parseWithCreatedAt(LlsdDate("Infinity"))?.creationDate)
            assertEquals(0, parseWithCreatedAt(LlsdDate("-Infinity"))?.creationDate)
            assertEquals(0, parseWithCreatedAt(LlsdDate("not-a-date"))?.creationDate)
            assertEquals(0, parseWithCreatedAt(null)?.creationDate)

            // Existing Number, Instant, and String inputs keep working.
            assertEquals(1_700_000_123, parseWithCreatedAt(1_700_000_123)?.creationDate)
            assertEquals(1_700_000_456, parseWithCreatedAt(1_700_000_456L)?.creationDate)
            assertEquals(1_700_000_789, parseWithCreatedAt(Instant.ofEpochSecond(1_700_000_789L))?.creationDate)
            assertEquals(1_700_001_000, parseWithCreatedAt("1700001000")?.creationDate)
            assertEquals(expectedIsoEpoch, parseWithCreatedAt("2026-04-01T12:34:56Z")?.creationDate)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun folderMergePreservesPriorThumbnailIdWhenOmittedFromSubsequentFetch() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val rootId = UUID.fromString("10000000-0000-4000-8000-000000000001")
            val outfitId = UUID.fromString("10000000-0000-4000-8000-000000000002")
            val thumbId = UUID.fromString("20000000-0000-4000-8000-000000000003")

            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(
                    InventoryFolder(
                        id = outfitId,
                        parentId = rootId,
                        name = "Cyberpunk Neon",
                        typeDefault = 47,
                        version = 1,
                        thumbnailId = thumbId,
                    ),
                ),
                newItems = mapOf(rootId to emptyList()),
            )
            assertEquals(thumbId, session.inventory.value.folders[outfitId]?.thumbnailId)

            // Subsequent fetch without thumbnail metadata (e.g. UDP) must preserve prior thumbnailId.
            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(
                    InventoryFolder(
                        id = outfitId,
                        parentId = rootId,
                        name = "Cyberpunk Neon",
                        typeDefault = 47,
                        version = 2,
                        thumbnailId = null,
                    ),
                ),
                newItems = mapOf(rootId to emptyList()),
            )
            assertEquals(thumbId, session.inventory.value.folders[outfitId]?.thumbnailId)
        } finally {
            scope.cancel()
        }
    }
}
