package app.linkpoint.core.inventory

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventorySaleType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AisClientTest {

    @Test
    fun testTransportThrowsCapabilityUnavailableOn405And501() = runBlocking {
        val transport405 = OkHttpAisTransport { method, _, _, _ ->
            AisHttpResponse(405, "Method Not Allowed")
        }
        val transport501 = OkHttpAisTransport { method, _, _, _ ->
            AisHttpResponse(501, "Not Implemented")
        }

        try {
            transport405.execute("MOVE", "http://grid.example/ais/category/123")
            fail("Expected AisCapabilityUnavailableException for HTTP 405")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(405, e.statusCode)
            assertTrue(e.message!!.contains("MOVE"))
        }

        try {
            transport501.execute("COPY", "http://grid.example/ais/category/123")
            fail("Expected AisCapabilityUnavailableException for HTTP 501")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(501, e.statusCode)
            assertTrue(e.message!!.contains("COPY"))
        }
    }

    @Test
    fun testAisClientThrowsCapabilityUnavailableExceptionOnUnsupportedOperations() = runBlocking {
        var transportCalls = 0
        val transport = OkHttpAisTransport { _, _, _, _ ->
            transportCalls++
            AisHttpResponse(405, "Method Not Allowed")
        }
        val aisClient = AisClient(transport, "http://grid.example/ais")

        try {
            aisClient.copyCategory("folder-1", "folder-2")
            fail("Expected AisCapabilityUnavailableException")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(501, e.statusCode)
        }
        assertEquals("copyCategory must not send WebDAV COPY over transport", 0, transportCalls)

        try {
            aisClient.moveCategory("folder-1", "folder-2")
            fail("Expected AisCapabilityUnavailableException")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(405, e.statusCode)
        }
        assertEquals(1, transportCalls)
    }

    @Test
    fun testPostInventoryDeserializesEmbeddedPayloadUsingTypedModels() = runBlocking {
        val jsonResponseBody = """
            {
              "_embedded": {
                "items": [
                  {
                    "item_id": "item-uuid-9999",
                    "name": "New Item",
                    "asset_id": "asset-uuid-8888"
                  }
                ]
              }
            }
        """.trimIndent()

        var capturedUrl = ""
        var capturedBody: String? = null
        var capturedHeaders: Map<String, String> = emptyMap()
        val transport = OkHttpAisTransport { _, url, body, headers ->
            capturedUrl = url
            capturedBody = body
            capturedHeaders = headers
            AisHttpResponse(200, jsonResponseBody)
        }
        val aisClient = AisClient(transport, "http://grid.example/ais")

        val resultId = aisClient.postInventory("folder-1", """{"name":"New Item"}""")
        assertEquals("item-uuid-9999", resultId)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, capturedHeaders["Content-Type"])
        assertTrue(capturedUrl.startsWith("http://grid.example/ais/category/folder-1?tid="))
        UUID.fromString(capturedUrl.substringAfter("?tid="))
        val parsed = Llsd.parseXml(capturedBody!!).asLlsdMap()!!
        assertEquals("New Item", parsed["name"])
    }

    @Test
    fun testPostInventoryDeserializesEmbeddedLinkUsingTypedModels() = runBlocking {
        val jsonResponseBody = """
            {
              "_embedded": {
                "links": [
                  {
                    "item_id": "link-item-uuid-7777",
                    "target_id": "target-uuid-6666"
                  }
                ]
              }
            }
        """.trimIndent()

        val transport = OkHttpAisTransport { _, _, _, _ ->
            AisHttpResponse(200, jsonResponseBody)
        }
        val aisClient = AisClient(transport, "http://grid.example/ais")

        val resultId = aisClient.postInventory("folder-1", """{"target":"6666"}""")
        assertEquals("link-item-uuid-7777", resultId)
    }

    @Test
    fun testPostInventoryHandlesCustomVendorMapFormatFallback() = runBlocking {
        val jsonResponseBody = """
            {
              "_embedded": {
                "custom_item_key": [
                  {
                    "item_id": "custom-vendor-id-1234"
                  }
                ]
              }
            }
        """.trimIndent()

        val transport = OkHttpAisTransport { _, _, _, _ ->
            AisHttpResponse(200, jsonResponseBody)
        }
        val aisClient = AisClient(transport, "http://grid.example/ais")

        val resultId = aisClient.postInventory("folder-1", """{"name":"Custom"}""")
        assertEquals("custom-vendor-id-1234", resultId)
    }

    @Test
    fun testRenameMovePurgeAndEscapedFolderCreation() = runBlocking {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val headersSeen = mutableListOf<Map<String, String>>()
        val targetFolderUuid = "00000000-0000-4000-8000-000000000009"
        val transport = OkHttpAisTransport { method, url, body, headers ->
            calls += Triple(method, url, body)
            headersSeen += headers
            when {
                method == "POST" -> AisHttpResponse(
                    201,
                    """{"category_id":"parent-1","_embedded":{"categories":[{"category_id":"created-cat-001","name":"Quotes \" & \\ Folder"}]}}""",
                )

                else -> AisHttpResponse(200, """{"id":"ok-id"}""")
            }
        }
        val aisClient = AisClient(transport, "http://grid.example/ais/")
        val parentUuid = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val targetUuid = UUID.fromString("00000000-0000-4000-8000-000000000009")

        val createdId = aisClient.createFolder(parentUuid.toString(), """Quotes " & <Folder>""", -1)
        assertEquals("created-cat-001", createdId)
        assertEquals("POST", calls[0].first)
        assertTrue(calls[0].second.startsWith("http://grid.example/ais/category/$parentUuid?tid="))
        UUID.fromString(calls[0].second.substringAfter("?tid="))
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[0]["Content-Type"])
        val createMap = Llsd.parseXml(calls[0].third!!).asLlsdMap()!!
        val categories = createMap["categories"].asLlsdList()!!
        assertEquals(1, categories.size)
        val folderEntry = categories.single().asLlsdMap()!!
        assertEquals("""Quotes " & <Folder>""", folderEntry["name"])
        assertEquals(-1, folderEntry["folder_type"])
        assertEquals(-1, folderEntry["type_default"])
        assertEquals(parentUuid, folderEntry["parent_id"])

        aisClient.renameFolder("created-cat-001", "Renamed Folder")
        assertEquals("PATCH", calls[1].first)
        assertEquals("http://grid.example/ais/category/created-cat-001", calls[1].second)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[1]["Content-Type"])
        assertEquals(mapOf("name" to "Renamed Folder"), Llsd.parseXml(calls[1].third!!).asLlsdMap())

        aisClient.renameItem("item-42", "Renamed Notecard")
        assertEquals("PATCH", calls[2].first)
        assertEquals("http://grid.example/ais/item/item-42", calls[2].second)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[2]["Content-Type"])
        assertEquals(mapOf("name" to "Renamed Notecard"), Llsd.parseXml(calls[2].third!!).asLlsdMap())

        aisClient.moveCategory("created-cat-001", targetUuid.toString())
        assertEquals("PATCH", calls[3].first)
        assertEquals("http://grid.example/ais/category/created-cat-001", calls[3].second)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[3]["Content-Type"])
        assertNull(headersSeen[3]["Destination"])
        assertEquals(mapOf("parent_id" to targetUuid), Llsd.parseXml(calls[3].third!!).asLlsdMap())

        aisClient.moveItem("item-42", targetUuid.toString())
        assertEquals("PATCH", calls[4].first)
        assertEquals("http://grid.example/ais/item/item-42", calls[4].second)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[4]["Content-Type"])
        assertNull(headersSeen[4]["Destination"])
        assertEquals(mapOf("parent_id" to targetUuid), Llsd.parseXml(calls[4].third!!).asLlsdMap())

        aisClient.moveItem("item-42", targetUuid.toString(), "Moved & Renamed")
        assertEquals("PATCH", calls[5].first)
        assertEquals("http://grid.example/ais/item/item-42", calls[5].second)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[5]["Content-Type"])
        assertNull(headersSeen[5]["Destination"])
        assertEquals(
            mapOf("parent_id" to targetUuid, "name" to "Moved & Renamed"),
            Llsd.parseXml(calls[5].third!!).asLlsdMap(),
        )

        val linkTargetUuid = UUID.fromString("10000000-0000-4000-8000-000000000042")
        aisClient.createLink(parentUuid.toString(), linkTargetUuid.toString(), 24, 18, "Outfit Link", "Linked shirt")
        assertEquals("POST", calls[6].first)
        assertTrue(calls[6].second.startsWith("http://grid.example/ais/category/$parentUuid?tid="))
        UUID.fromString(calls[6].second.substringAfter("?tid="))
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[6]["Content-Type"])
        val links = Llsd.parseXml(calls[6].third!!).asLlsdMap()!!["links"].asLlsdList()!!
        val linkEntry = links.single().asLlsdMap()!!
        assertEquals(linkTargetUuid, linkEntry["linked_id"])
        assertEquals(24, linkEntry["type"])
        assertEquals(18, linkEntry["inv_type"])
        assertEquals("Outfit Link", linkEntry["name"])
        assertEquals("Linked shirt", linkEntry["desc"])

        aisClient.postInventory(parentUuid.toString(), """{"name":"Posted Item","type":7}""")
        assertEquals("POST", calls[7].first)
        assertTrue(calls[7].second.startsWith("http://grid.example/ais/category/$parentUuid?tid="))
        UUID.fromString(calls[7].second.substringAfter("?tid="))
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, headersSeen[7]["Content-Type"])
        val postedMap = Llsd.parseXml(calls[7].third!!).asLlsdMap()!!
        assertEquals("Posted Item", postedMap["name"])
        assertEquals(7, postedMap["type"])

        assertTrue(aisClient.purgeFolder("trash-folder-14"))
        assertEquals("DELETE", calls[8].first)
        assertEquals("http://grid.example/ais/category/trash-folder-14/children", calls[8].second)
        assertTrue("AisClient must never send WebDAV MOVE", calls.none { it.first == "MOVE" })
    }

    @Test
    fun createFolderRejectsResponsesWithoutANewFolderId() = runBlocking {
        val responses = mutableListOf(
            AisHttpResponse(201, ""),
            AisHttpResponse(201, """{"category_id":"parent-1"}"""),
        )
        val client = AisClient(
            OkHttpAisTransport { _, _, _, _ -> responses.removeAt(0) },
            "http://grid.example/ais",
        )

        repeat(2) {
            try {
                client.createFolder("parent-1", "New Folder")
                fail("A successful create response must identify the new folder.")
            } catch (e: AisHttpException) {
                assertEquals(201, e.statusCode)
                assertTrue(e.message!!.contains("new folder ID"))
            }
        }
    }

    @Test
    fun testCreateFolderExtractsCategoryIdFromLlsdXmlResponseWithRootParentId() = runBlocking {
        val parentId = "00000000-0000-0000-0000-000000000001"
        val childId = "11111111-2222-3333-4444-555555555555"
        val llsdXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <llsd>
              <map>
                <key>category_id</key>
                <uuid>$parentId</uuid>
                <key>name</key>
                <string>My Inventory</string>
                <key>_embedded</key>
                <map>
                  <key>categories</key>
                  <map>
                    <key>$childId</key>
                    <map>
                      <key>category_id</key>
                      <uuid>$childId</uuid>
                      <key>name</key>
                      <string>SL Subfolder</string>
                    </map>
                  </map>
                </map>
              </map>
            </llsd>
        """.trimIndent()
        val transport = OkHttpAisTransport { _, _, _, _ -> AisHttpResponse(200, llsdXml) }
        val aisClient = AisClient(transport, "https://sim.agni.lindenlab.com:12043/cap/ais")
        val id = aisClient.createFolder(parentId, "SL Subfolder")
        assertEquals(childId, id)
    }

    @Test
    fun testCreateLinkSendsLlsdXmlWithTidAndPrefersEmbeddedLinkId() = runBlocking {
        val cofId = "00000000-0000-4000-8000-000000000046"
        val targetId = "10000000-0000-4000-8000-000000000010"
        val createdLinkId = "20000000-0000-4000-8000-000000000099"
        val llsdResponse = Llsd.toXml(
            mapOf(
                "category_id" to UUID.fromString(cofId),
                "_embedded" to mapOf(
                    "links" to mapOf(
                        createdLinkId to mapOf(
                            "item_id" to UUID.fromString(createdLinkId),
                            "linked_id" to UUID.fromString(targetId),
                        ),
                    ),
                ),
            ),
        )
        var seenMethod = ""
        var seenUrl = ""
        var seenBody = ""
        var seenHeaders: Map<String, String> = emptyMap()
        val transport = OkHttpAisTransport { method, url, body, headers ->
            seenMethod = method
            seenUrl = url
            seenBody = body.orEmpty()
            seenHeaders = headers
            AisHttpResponse(200, llsdResponse)
        }
        val aisClient = AisClient(transport, "https://sim.agni.lindenlab.com:12043/cap/ais")

        val linkId = aisClient.createLink(
            folderId = cofId,
            targetId = targetId,
            assetType = 24,
            invType = 18,
            name = "Silk Gloves",
            description = "Worn gloves",
        )

        assertEquals(createdLinkId, linkId)
        assertEquals("POST", seenMethod)
        assertTrue(seenUrl.startsWith("https://sim.agni.lindenlab.com:12043/cap/ais/category/$cofId?tid="))
        UUID.fromString(seenUrl.substringAfter("?tid="))
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, seenHeaders["Content-Type"])
        val parsed = Llsd.parseXml(seenBody).asLlsdMap()!!
        val linkEntry = parsed["links"].asLlsdList()!!.single().asLlsdMap()!!
        assertEquals(UUID.fromString(targetId), linkEntry["linked_id"])
        assertEquals(24, linkEntry["type"])
        assertEquals(18, linkEntry["inv_type"])
        assertEquals("Silk Gloves", linkEntry["name"])
        assertEquals("Worn gloves", linkEntry["desc"])
    }

    @Test
    fun testJsonHalResponsesPreferEmbeddedIdsOverRootCategoryId() = runBlocking {
        val parentId = "00000000-0000-4000-8000-000000000001"
        val mapCategoryJson = """
            {
              "category_id": "$parentId",
              "_embedded": {
                "categories": {
                  "cat-child-map": { "category_id": "cat-child-map" }
                }
              }
            }
        """.trimIndent()
        val linkJson = """
            {
              "category_id": "$parentId",
              "_embedded": {
                "links": [{ "item_id": "link-child-1" }]
              }
            }
        """.trimIndent()
        val itemJson = """
            {
              "category_id": "$parentId",
              "_embedded": {
                "items": [{ "item_id": "item-child-1" }]
              }
            }
        """.trimIndent()

        val responses = ArrayDeque(listOf(mapCategoryJson, linkJson, itemJson))
        val client = AisClient(
            OkHttpAisTransport { _, _, _, _ -> AisHttpResponse(200, responses.removeFirst()) },
            "http://grid.example/ais",
        )

        assertEquals("cat-child-map", client.createFolder(parentId, "Subfolder"))
        assertEquals("link-child-1", client.createLink(parentId, "target-1", name = "Link"))
        assertEquals("item-child-1", client.postInventory(parentId, """{"name":"Item"}"""))
    }

    @Test
    fun testUrlConnectionHttpSupportsLlsdXmlPatchOverLoopbackSocket() = runBlocking {
        java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val seenRequestLines = java.util.concurrent.CopyOnWriteArrayList<String>()
            val seenContentTypes = java.util.concurrent.CopyOnWriteArrayList<String>()
            val seenDestinations = java.util.concurrent.CopyOnWriteArrayList<String>()
            val seenBodies = java.util.concurrent.CopyOnWriteArrayList<String>()
            val worker = Thread {
                repeat(2) {
                    server.accept().use { client ->
                        val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val reqLine = reader.readLine().orEmpty()
                        seenRequestLines += reqLine
                        var contentLength = 0
                        while (true) {
                            val header = reader.readLine() ?: break
                            if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = header.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                            if (header.startsWith("Content-Type:", ignoreCase = true)) {
                                seenContentTypes += header.substringAfter(':').trim()
                            }
                            if (header.startsWith("Destination:", ignoreCase = true)) {
                                seenDestinations += header.substringAfter(':').trim()
                            }
                        }
                        if (contentLength > 0) {
                            val chars = CharArray(contentLength)
                            var offset = 0
                            while (offset < contentLength) {
                                val read = reader.read(chars, offset, contentLength - offset)
                                if (read <= 0) break
                                offset += read
                            }
                            seenBodies += String(chars, 0, offset)
                        }
                        val respBody = Llsd.toXml(mapOf("id" to "loopback-ok")).toByteArray(Charsets.UTF_8)
                        val out = client.getOutputStream()
                        out.write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/llsd+xml\r\nContent-Length: ${respBody.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(respBody)
                        out.flush()
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            val http = app.linkpoint.core.net.UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val base = "http://127.0.0.1:${server.localPort}/ais"
            val ais = AisClient(HttpAisTransport(http), base)

            assertEquals("loopback-ok", ais.renameFolder("cat-1", "Updated"))
            assertEquals("loopback-ok", ais.moveItem("item-9", "cat-2"))
            worker.join(3000)

            assertEquals("PATCH /ais/category/cat-1 HTTP/1.1", seenRequestLines[0])
            assertEquals("PATCH /ais/item/item-9 HTTP/1.1", seenRequestLines[1])
            assertTrue(seenContentTypes[0].startsWith(AisClient.CONTENT_TYPE_LLSD_XML))
            assertTrue(seenContentTypes[1].startsWith(AisClient.CONTENT_TYPE_LLSD_XML))
            assertTrue("Loopback PATCH moves must not send Destination headers", seenDestinations.isEmpty())
            assertEquals(mapOf("name" to "Updated"), Llsd.parseXml(seenBodies[0]).asLlsdMap())
            assertEquals(mapOf("parent_id" to "cat-2"), Llsd.parseXml(seenBodies[1]).asLlsdMap())
        }
    }

    @Test
    fun testCopyItemThrows501WithoutCallingTransport() = runBlocking {
        var transportCalls = 0
        val transport = OkHttpAisTransport { _, _, _, _ ->
            transportCalls++
            AisHttpResponse(200, """{"_embedded":{"items":[{"item_id":"copied-item-5555"}]}}""")
        }
        val aisClient = AisClient(transport, "http://grid.example/ais/")

        try {
            aisClient.copyItem("item-42", "target-folder-9", "Denim Jacket Copy")
            fail("Expected AisCapabilityUnavailableException(501) for copyItem")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(501, e.statusCode)
        }
        assertEquals("copyItem must not send WebDAV COPY over transport", 0, transportCalls)
    }

    @Test
    fun testUpdateItemPropertiesSendsLlsdXmlWithUuidGroupId() = runBlocking {
        val groupUuid = UUID.fromString("33333333-4444-4000-8000-555555555555")
        var seenMethod = ""
        var seenUrl = ""
        var seenBody = ""
        var seenHeaders: Map<String, String> = emptyMap()
        val transport = OkHttpAisTransport { method, url, body, headers ->
            seenMethod = method
            seenUrl = url
            seenBody = body.orEmpty()
            seenHeaders = headers
            AisHttpResponse(200, """{"item_id":"item-42"}""")
        }
        val aisClient = AisClient(transport, "http://grid.example/ais/")

        val resultId = aisClient.updateItemProperties(
            itemId = "item-42",
            update = InventoryItemPropertiesUpdate(
                name = "Jacket <Deluxe> & Co",
                description = "Updated description",
                nextOwnerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
                groupMask = InventoryPermissions.PERM_COPY,
                everyoneMask = 0L,
                saleType = InventorySaleType.COPY,
                salePrice = 250,
                groupId = groupUuid,
                groupOwned = true,
            ),
        )

        assertEquals("item-42", resultId)
        assertEquals("PATCH", seenMethod)
        assertEquals("http://grid.example/ais/item/item-42", seenUrl)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, seenHeaders["Content-Type"])
        assertTrue("group_id must be encoded as LLSD <uuid>", seenBody.contains("<key>group_id</key><uuid>$groupUuid</uuid>"))

        val parsed = Llsd.parseXml(seenBody).asLlsdMap()!!
        assertEquals("Jacket <Deluxe> & Co", parsed["name"])
        assertEquals("Updated description", parsed["desc"])
        val permissions = parsed["permissions"].asLlsdMap()!!
        assertEquals((InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(), permissions["next_owner_mask"])
        assertEquals(InventoryPermissions.PERM_COPY.toInt(), permissions["group_mask"])
        assertEquals(0, permissions["everyone_mask"])
        assertEquals(groupUuid, permissions["group_id"])
        assertEquals(true, permissions["is_owner_group"])
        val saleInfo = parsed["sale_info"].asLlsdMap()!!
        assertEquals(InventorySaleType.COPY, saleInfo["sale_type"])
        assertEquals(250, saleInfo["sale_price"])
    }

    @Test
    fun testCreateLinksBatchesIntoSinglePostAndMatchesOutOfOrderJsonLinks() = runBlocking {
        val calls = mutableListOf<Triple<String, String, Pair<String?, Map<String, String>>>>()
        val transport = OkHttpAisTransport { method, url, body, headers ->
            calls += Triple(method, url, body to headers)
            // Return links out of order, mixing target_id and linked_id
            AisHttpResponse(
                201,
                """
                {
                  "_embedded": {
                    "links": [
                      {"item_id": "link-3", "linked_id": "target-3"},
                      {"item_id": "link-1", "target_id": "target-1"},
                      {"id": "link-2", "linked_id": "target-2"}
                    ]
                  }
                }
                """.trimIndent(),
            )
        }
        val aisClient = AisClient(transport, "http://grid.example/ais/")
        val requests = listOf(
            AisLinkRequest(targetId = "target-1", assetType = 24, invType = 18, name = "Shirt", description = "Blue"),
            AisLinkRequest(targetId = "target-2", assetType = 24, invType = 6, name = "Ring"),
            AisLinkRequest(targetId = "target-3", assetType = 25, invType = 8, name = "Base Outfit"),
        )

        val ids = aisClient.createLinks("cof-1", requests)
        assertEquals(listOf("link-1", "link-2", "link-3"), ids)
        assertEquals(1, calls.size)
        assertEquals("POST", calls[0].first)
        assertTrue(calls[0].second.startsWith("http://grid.example/ais/category/cof-1?tid="))
        UUID.fromString(calls[0].second.substringAfter("?tid="))
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, calls[0].third.second["Content-Type"])
        val parsed = Llsd.parseXml(calls[0].third.first!!).asLlsdMap()!!
        val links = parsed["links"].asLlsdList()!!
        assertEquals(3, links.size)
        assertEquals("target-1", links[0].asLlsdMap()!!["linked_id"])
        assertEquals("target-2", links[1].asLlsdMap()!!["linked_id"])
        assertEquals("target-3", links[2].asLlsdMap()!!["linked_id"])
        assertEquals(25, links[2].asLlsdMap()!!["type"])
    }

    @Test
    fun testCreateLinksMatchesLlsdXmlAndFallsBackPositionallyOrToNull() = runBlocking {
        val llsdXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <llsd>
              <map>
                <key>_embedded</key>
                <map>
                  <key>links</key>
                  <map>
                    <key>aaaa0000-0000-4000-8000-000000000002</key>
                    <map>
                      <key>item_id</key>
                      <uuid>aaaa0000-0000-4000-8000-000000000002</uuid>
                      <key>linked_id</key>
                      <uuid>11110000-0000-4000-8000-000000000002</uuid>
                    </map>
                    <key>aaaa0000-0000-4000-8000-000000000001</key>
                    <map>
                      <key>item_id</key>
                      <uuid>aaaa0000-0000-4000-8000-000000000001</uuid>
                      <key>target_id</key>
                      <uuid>11110000-0000-4000-8000-000000000001</uuid>
                    </map>
                  </map>
                </map>
              </map>
            </llsd>
        """.trimIndent()
        val transport = OkHttpAisTransport { _, _, _, _ -> AisHttpResponse(201, llsdXml) }
        val aisClient = AisClient(transport, "http://grid.example/ais")
        val ids = aisClient.createLinks(
            "cof-1",
            listOf(
                AisLinkRequest("11110000-0000-4000-8000-000000000001", name = "Item 1"),
                AisLinkRequest("11110000-0000-4000-8000-000000000002", name = "Item 2"),
                AisLinkRequest("11110000-0000-4000-8000-000000000003", name = "Item 3"),
            ),
        )
        assertEquals(
            listOf(
                "aaaa0000-0000-4000-8000-000000000001",
                "aaaa0000-0000-4000-8000-000000000002",
                null, // never fall back to targetId when omitted
            ),
            ids,
        )

        // Positional fallback when server omits target_id / linked_id
        val posTransport = OkHttpAisTransport { _, _, _, _ ->
            AisHttpResponse(201, """{"_embedded":{"links":[{"item_id":"pos-1"},{"item_id":"pos-2"}]}}""")
        }
        val posClient = AisClient(posTransport, "http://grid.example/ais")
        assertEquals(
            listOf("pos-1", "pos-2"),
            posClient.createLinks(
                "cof-1",
                listOf(
                    AisLinkRequest("t-1", name = "A"),
                    AisLinkRequest("t-2", name = "B"),
                ),
            ),
        )
    }

    @Test
    fun testCreateLinksChunksOversizedBatchesAndSkipsEmptyList() = runBlocking {
        var postCount = 0
        val transport = OkHttpAisTransport { method, _, _, _ ->
            assertEquals("POST", method)
            postCount++
            AisHttpResponse(201, "")
        }
        val aisClient = AisClient(transport, "http://grid.example/ais", maxLinksPerBatch = 50)

        assertTrue(aisClient.createLinks("cof-1", emptyList()).isEmpty())
        assertEquals(0, postCount)

        val requests = (1..120).map { i -> AisLinkRequest(targetId = "target-$i", name = "Item $i") }
        val ids = aisClient.createLinks("cof-1", requests)
        assertEquals(120, ids.size)
        assertEquals(3, postCount) // ceil(120 / 50) = 3
        assertTrue(ids.all { it == null })
    }

    @Test
    fun testGetItemSendsHttpGetWithLlsdAcceptHeaderAndReturnsBody() = runBlocking {
        val calls = mutableListOf<Triple<String, String, Map<String, String>>>()
        val llsdBody = """
            <?xml version="1.0" encoding="UTF-8"?>
            <llsd><map><key>item_id</key><uuid>11111111-2222-3333-4444-555555555555</uuid></map></llsd>
        """.trimIndent()
        val transport = OkHttpAisTransport { method, url, _, headers ->
            calls += Triple(method, url, headers)
            AisHttpResponse(200, llsdBody)
        }
        val aisClient = AisClient(transport, "http://grid.example/ais/")

        val body = aisClient.getItem("11111111-2222-3333-4444-555555555555")
        assertEquals(llsdBody, body)
        assertEquals(1, calls.size)
        assertEquals("GET", calls[0].first)
        assertEquals("http://grid.example/ais/item/11111111-2222-3333-4444-555555555555", calls[0].second)
        assertEquals("application/llsd+xml", calls[0].third["Accept"])
    }

    @Test
    fun testGetItemThrowsHttpExceptionOn404() = runBlocking {
        val transport = OkHttpAisTransport { _, _, _, _ ->
            AisHttpResponse(404, "Not Found")
        }
        val aisClient = AisClient(transport, "http://grid.example/ais")

        try {
            aisClient.getItem("missing-item-id")
            fail("Expected AisHttpException for GET HTTP 404")
        } catch (e: AisHttpException) {
            assertEquals(404, e.statusCode)
        }
    }

    @Test
    fun createLinkExtractsNewLinkIdAndRejectsBlankOrTargetIdResponses() = runBlocking {
        val targetId = "11111111-2222-3333-4444-555555555555"
        val serverLinkId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val responses = mutableListOf(
            AisHttpResponse(201, """{"_embedded":{"links":[{"item_id":"$serverLinkId","target_id":"$targetId"}]}}"""),
            AisHttpResponse(201, ""),
            AisHttpResponse(200, "{}"),
            AisHttpResponse(200, """{"item_id":"$targetId"}"""),
        )
        val client = AisClient(
            OkHttpAisTransport { _, _, _, _ -> responses.removeAt(0) },
            "http://grid.example/ais",
        )

        val created = client.createLink("cof-folder-1", targetId, name = "Red Shirt")
        assertEquals(serverLinkId, created)

        val expectedStatuses = listOf(201, 200, 200)
        for (expectedStatus in expectedStatuses) {
            try {
                client.createLink("cof-folder-1", targetId, name = "Red Shirt")
                fail("createLink must reject responses that omit a distinct new link ID")
            } catch (e: AisHttpException) {
                assertEquals(expectedStatus, e.statusCode)
                assertTrue(e.message!!.contains("new link ID"))
            }
        }
    }

    @Test
    fun testUpdateItemPropertiesSendsLlsdXmlWithAllFields() = runBlocking {
        val itemId = "11111111-2222-3333-4444-555555555555"
        val groupId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        var capturedMethod = ""
        var capturedUrl = ""
        var capturedBody: String? = null
        var capturedHeaders: Map<String, String> = emptyMap()
        val transport = OkHttpAisTransport { method, url, body, headers ->
            capturedMethod = method
            capturedUrl = url
            capturedBody = body
            capturedHeaders = headers
            AisHttpResponse(200, """{"item_id":"$itemId"}""")
        }
        val client = AisClient(transport, "http://grid.example/ais/")
        val update = app.linkpoint.core.model.InventoryItemPropertiesUpdate(
            name = "Mesh Jacket <v2> & Trim",
            description = "Tailored jacket",
            nextOwnerMask = 0x00082000L,
            groupMask = 0x00008000L,
            everyoneMask = 0L,
            saleType = 2,
            salePrice = 250,
            groupId = groupId,
            groupOwned = true,
        )

        val result = client.updateItemProperties(itemId, update)

        assertEquals(itemId, result)
        assertEquals("PATCH", capturedMethod)
        assertEquals("http://grid.example/ais/item/$itemId", capturedUrl)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, capturedHeaders["Content-Type"])
        val parsed = Llsd.parseXml(capturedBody!!).asLlsdMap()!!
        assertEquals("Mesh Jacket <v2> & Trim", parsed["name"])
        assertEquals("Tailored jacket", parsed["desc"])
        val perms = parsed["permissions"].asLlsdMap()!!
        assertEquals(0x00082000, perms["next_owner_mask"])
        assertEquals(0x00008000, perms["group_mask"])
        assertEquals(0, perms["everyone_mask"])
        assertEquals(groupId, perms["group_id"])
        assertEquals(true, perms["is_owner_group"])
        val saleInfo = parsed["sale_info"].asLlsdMap()!!
        assertEquals(2, saleInfo["sale_type"])
        assertEquals(250, saleInfo["sale_price"])
    }
}
