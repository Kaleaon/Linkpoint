package app.linkpoint.viewer

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.data.SavedAccountProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

class InboundShareAndShortcutsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    // ---- InboundShareParser: SLURL extraction --------------------------------------------------

    @Test
    fun extractsSecondLifeSlurlFromChatMessage() {
        val text = "Meet me here! secondlife://Ahern/128/128/30. Bring snacks!"
        val result = InboundShareParser.parseSend(
            mimeType = "text/plain",
            streamUriString = null,
            sharedText = text,
        )
        assertTrue(result is InboundShareResult.SharedSlurl)
        assertEquals("secondlife://Ahern/128/128/30", (result as InboundShareResult.SharedSlurl).slurl)
    }

    @Test
    fun extractsSlAndHopSchemesFromSharedText() {
        val slResult = InboundShareParser.parseSend(
            mimeType = "text/plain",
            streamUriString = null,
            sharedText = "Check out sl://Sandbox%20Cordova/64/64/25!",
        )
        assertEquals(
            "sl://Sandbox%20Cordova/64/64/25",
            (slResult as InboundShareResult.SharedSlurl).slurl,
        )

        val hopResult = InboundShareParser.parseSend(
            mimeType = "text/plain",
            streamUriString = null,
            sharedText = "OpenSim party at hop://hg.osgrid.org:80/Wright%20Plaza/128/128/25)",
        )
        assertEquals(
            "hop://hg.osgrid.org:80/Wright%20Plaza/128/128/25",
            (hopResult as InboundShareResult.SharedSlurl).slurl,
        )
    }

    @Test
    fun extractsMapsSecondLifeUrlAndIgnoresUnrelatedWebLinksFirst() {
        val text = "Look at https://example.com/info and teleport via https://maps.secondlife.com/secondlife/Help%20Island/128/128/24."
        val result = InboundShareParser.parseSend(
            mimeType = "text/plain",
            streamUriString = null,
            sharedText = text,
        )
        assertTrue(result is InboundShareResult.SharedSlurl)
        assertEquals(
            "https://maps.secondlife.com/secondlife/Help%20Island/128/128/24",
            (result as InboundShareResult.SharedSlurl).slurl,
        )
    }

    @Test
    fun extractsBareMapsSecondLifeSlurlWithoutScheme() {
        val text = "Come visit maps.secondlife.com/secondlife/Ahern/128/128/30!"
        val extracted = InboundShareParser.extractFirstSlurl(text)
        assertEquals("https://maps.secondlife.com/secondlife/Ahern/128/128/30", extracted)
    }

    @Test
    fun fallsBackToSharedTextWhenNoSlurlPresent() {
        val result = InboundShareParser.parseSend(
            mimeType = "text/plain",
            streamUriString = null,
            sharedText = "Build checklist: align prims and bake lighting.",
            sharedSubject = "Build Notes",
        )
        assertTrue(result is InboundShareResult.SharedText)
        val shared = result as InboundShareResult.SharedText
        assertEquals("Build checklist: align prims and bake lighting.", shared.text)
        assertEquals("Build Notes", shared.subject)
    }

    // ---- InboundShareParser: Image URI validation ----------------------------------------------

    @Test
    fun acceptsContentAndFileImageUris() {
        val contentResult = InboundShareParser.parseSend(
            mimeType = "image/jpeg",
            streamUriString = "content://media/external/images/media/42",
            sharedText = null,
        )
        assertTrue(contentResult is InboundShareResult.SharedImage)
        assertEquals(
            "content://media/external/images/media/42",
            (contentResult as InboundShareResult.SharedImage).uriString,
        )

        val fileResult = InboundShareParser.parseSend(
            mimeType = "image/png",
            streamUriString = "file:///storage/emulated/0/Pictures/sunset.png",
            sharedText = null,
        )
        assertTrue(fileResult is InboundShareResult.SharedImage)
    }

    @Test
    fun rejectsInvalidOrUnsupportedImageUris() {
        val missing = InboundShareParser.parseSend(
            mimeType = "image/png",
            streamUriString = null,
            sharedText = null,
        )
        assertTrue(missing is InboundShareResult.InvalidUri)

        val blank = InboundShareParser.parseSend(
            mimeType = "image/webp",
            streamUriString = "   ",
            sharedText = null,
        )
        assertTrue(blank is InboundShareResult.InvalidUri)

        val httpUri = InboundShareParser.parseSend(
            mimeType = "image/jpeg",
            streamUriString = "https://example.com/photo.jpg",
            sharedText = null,
        )
        assertTrue(httpUri is InboundShareResult.InvalidUri)

        val jsUri = InboundShareParser.parseSend(
            mimeType = "image/*",
            streamUriString = "javascript:alert(1)",
            sharedText = null,
        )
        assertTrue(jsUri is InboundShareResult.InvalidUri)
    }

    // ---- InboundShareStager: copy & size limit -------------------------------------------------

    @Test
    fun stagesImageBytesWithinLimitAndRejectsOversizedStreams() {
        val okFile = File(tempFolder.root, "ok.png")
        val okBytes = ByteArray(1024) { 0x5A }
        val okResult = InboundShareStager.stageStream(
            input = ByteArrayInputStream(okBytes),
            targetFile = okFile,
            displayName = "sunset_skybox.png",
            maxBytes = 2048L,
        )
        assertTrue(okResult is StagedShareImageResult.Ready)
        assertEquals(1024L, (okResult as StagedShareImageResult.Ready).byteSize)
        assertTrue(okFile.exists())

        val tooLargeFile = File(tempFolder.root, "too_large.png")
        val oversizedBytes = ByteArray(4096) { 0x11 }
        val tooLargeResult = InboundShareStager.stageStream(
            input = ByteArrayInputStream(oversizedBytes),
            targetFile = tooLargeFile,
            displayName = "huge.png",
            maxBytes = 2048L,
        )
        assertTrue(tooLargeResult is StagedShareImageResult.TooLarge)
        assertFalse("Oversized staged file must be deleted", tooLargeFile.exists())

        val emptyFile = File(tempFolder.root, "empty.png")
        val emptyResult = InboundShareStager.stageStream(
            input = ByteArrayInputStream(ByteArray(0)),
            targetFile = emptyFile,
            displayName = "empty.png",
            maxBytes = 2048L,
        )
        assertTrue(emptyResult is StagedShareImageResult.Error)
        assertFalse("Empty staged file must be deleted", emptyFile.exists())
    }

    // ---- LauncherShortcutPlanner: 4-shortcut cap, ordering & credential safety -----------------

    @Test
    fun capsTotalShortcutsAtFourAndOrdersAccountBeforeLandmark() {
        val olderAccount = SavedAccountProfile(
            gridKey = "agni",
            gridLabel = "Second Life",
            residentName = "Older Alt",
            lastLoginMs = 1_000L,
        )
        val newestAccount = SavedAccountProfile(
            gridKey = "osgrid",
            gridLabel = "OSGrid",
            residentName = "Recent Resident",
            lastLoginMs = 5_000L,
        )
        val lm1Asset = UUID.randomUUID()
        val lm2Asset = UUID.randomUUID()
        val landmarks = listOf(
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = UUID.randomUUID(),
                name = "Top Favorite Plaza",
                assetId = lm1Asset,
                assetType = 3,
                invType = 3,
                description = "",
            ),
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = UUID.randomUUID(),
                name = "Second Landmark",
                assetId = lm2Asset,
                assetType = 3,
                invType = 3,
                description = "",
            ),
        )

        val dynamic = LauncherShortcutPlanner.planDynamicShortcuts(
            savedAccounts = listOf(olderAccount, newestAccount),
            favoriteLandmarks = landmarks,
            maxTotalShortcuts = 10,
        )

        assertEquals(2, dynamic.size)
        assertTrue(
            LauncherShortcutPlanner.STATIC_SHORTCUT_COUNT + dynamic.size <= LauncherShortcutPlanner.MAX_TOTAL_SHORTCUTS,
        )

        val first = dynamic[0]
        assertEquals(LauncherShortcutActions.ID_DYNAMIC_SAVED_ACCOUNT, first.id)
        assertEquals(LauncherShortcutActions.ACTION_SWITCH_ACCOUNT, first.action)
        assertEquals("Recent Resident", first.shortLabel)
        assertEquals(0, first.rank)
        assertEquals(
            setOf(LauncherShortcutActions.EXTRA_GRID_KEY, LauncherShortcutActions.EXTRA_RESIDENT_NAME),
            first.extras.keys,
        )
        assertEquals("osgrid", first.extras[LauncherShortcutActions.EXTRA_GRID_KEY])
        assertEquals("Recent Resident", first.extras[LauncherShortcutActions.EXTRA_RESIDENT_NAME])

        val second = dynamic[1]
        assertEquals(LauncherShortcutActions.ID_DYNAMIC_FAVORITE_LANDMARK, second.id)
        assertEquals(LauncherShortcutActions.ACTION_TELEPORT_LANDMARK, second.action)
        assertEquals("Top Favorite Plaza", second.shortLabel)
        assertEquals(1, second.rank)
        assertEquals(lm1Asset.toString(), second.extras[LauncherShortcutActions.EXTRA_LANDMARK_ASSET_ID])
    }

    @Test
    fun respectsTighterLauncherCapAndParsesShortcutActions() {
        val account = SavedAccountProfile(
            gridKey = "agni",
            gridLabel = "Second Life",
            residentName = "Kalea Resident",
            lastLoginMs = 2_000L,
        )
        val landmark = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Home Dock",
            assetId = UUID.randomUUID(),
            assetType = 3,
            invType = 3,
            description = "",
        )

        val cappedAtThree = LauncherShortcutPlanner.planDynamicShortcuts(
            savedAccounts = listOf(account),
            favoriteLandmarks = listOf(landmark),
            maxTotalShortcuts = 3,
        )
        assertEquals(1, cappedAtThree.size)
        assertEquals(LauncherShortcutActions.ID_DYNAMIC_SAVED_ACCOUNT, cappedAtThree[0].id)

        val cappedAtTwo = LauncherShortcutPlanner.planDynamicShortcuts(
            savedAccounts = listOf(account),
            favoriteLandmarks = listOf(landmark),
            maxTotalShortcuts = 2,
        )
        assertTrue(cappedAtTwo.isEmpty())

        assertEquals(
            LauncherShortcutAction.TeleportHome,
            LauncherShortcutPlanner.parseShortcutAction(LauncherShortcutActions.ACTION_TELEPORT_HOME),
        )
        assertEquals(
            LauncherShortcutAction.UploadTexture,
            LauncherShortcutPlanner.parseShortcutAction(LauncherShortcutActions.ACTION_UPLOAD_TEXTURE),
        )
        assertEquals(
            LauncherShortcutAction.SwitchAccount("agni", "Kalea Resident"),
            LauncherShortcutPlanner.parseShortcutAction(
                action = LauncherShortcutActions.ACTION_SWITCH_ACCOUNT,
                gridKey = "agni",
                residentName = "Kalea Resident",
            ),
        )
        assertNull(
            LauncherShortcutPlanner.parseShortcutAction(
                action = LauncherShortcutActions.ACTION_TELEPORT_LANDMARK,
                landmarkAssetId = "not-a-uuid",
                landmarkName = "Broken",
            ),
        )
    }

    @Test
    fun plansDynamicShortcutsWithLocalizedLongLabelFormattersAndTruncation() {
        val account = SavedAccountProfile(
            gridKey = "agni",
            gridLabel = "Second Life",
            residentName = "Kalea Resident",
            lastLoginMs = 3_000L,
        )
        val landmark = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Ahern Welcome Hub",
            assetId = UUID.randomUUID(),
            assetType = 3,
            invType = 3,
            description = "",
        )

        val localizedSpecs = LauncherShortcutPlanner.planDynamicShortcuts(
            savedAccounts = listOf(account),
            favoriteLandmarks = listOf(landmark),
            formatSwitchAccountLongLabel = { resident, grid -> "$resident（$grid）に切り替え" },
            formatTeleportLandmarkLongLabel = { name -> "$name へテレポート" },
        )

        assertEquals(2, localizedSpecs.size)
        assertEquals("Kalea Resident", localizedSpecs[0].shortLabel)
        assertEquals("Kalea Resident（Second Life）に切り替え", localizedSpecs[0].longLabel)
        assertEquals("Ahern Welcome Hub", localizedSpecs[1].shortLabel)
        assertEquals("Ahern Welcome Hub へテレポート", localizedSpecs[1].longLabel)

        val longNameLandmark = landmark.copy(
            name = "Very Long Favorite Landmark Name That Exceeds Maximum Shortcut Label Length",
        )
        val truncatedSpecs = LauncherShortcutPlanner.planDynamicShortcuts(
            savedAccounts = emptyList(),
            favoriteLandmarks = listOf(longNameLandmark),
            formatTeleportLandmarkLongLabel = { name -> "الانتقال إلى $name" },
        )
        assertEquals(1, truncatedSpecs.size)
        assertTrue(truncatedSpecs[0].longLabel.startsWith("الانتقال إلى "))
        assertTrue(truncatedSpecs[0].longLabel.endsWith("…"))
        assertTrue(truncatedSpecs[0].longLabel.length <= 48)
    }

    // ---- Manifest & shortcuts.xml integrity ----------------------------------------------------

    @Test
    fun manifestDeclaresActionSendFiltersAndShortcutsMetadata() {
        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val activities = doc.getElementsByTagName("activity")
        var foundImageSend = false
        var foundTextSend = false
        var foundShortcutsMeta = false

        for (i in 0 until activities.length) {
            val activity = activities.item(i)
            if (activity.attributes?.getNamedItem("android:name")?.nodeValue != ".MainActivity") continue
            val children = activity.childNodes
            for (j in 0 until children.length) {
                val child = children.item(j)
                when (child.nodeName) {
                    "intent-filter" -> {
                        var hasSend = false
                        var hasDefault = false
                        val mimeTypes = mutableSetOf<String>()
                        for (k in 0 until child.childNodes.length) {
                            val node = child.childNodes.item(k)
                            val attrs = node.attributes ?: continue
                            when (node.nodeName) {
                                "action" -> if (attrs.getNamedItem("android:name")?.nodeValue == "android.intent.action.SEND") {
                                    hasSend = true
                                }

                                "category" -> if (attrs.getNamedItem("android:name")?.nodeValue == "android.intent.category.DEFAULT") {
                                    hasDefault = true
                                }

                                "data" -> attrs.getNamedItem("android:mimeType")?.nodeValue?.let { mimeTypes += it }
                            }
                        }
                        if (hasSend && hasDefault) {
                            if ("image/*" in mimeTypes) foundImageSend = true
                            if ("text/plain" in mimeTypes) foundTextSend = true
                        }
                    }

                    "meta-data" -> {
                        val attrs = child.attributes
                        val name = attrs?.getNamedItem("android:name")?.nodeValue
                        val resource = attrs?.getNamedItem("android:resource")?.nodeValue
                        if (name == "android.app.shortcuts" && resource == "@xml/shortcuts") {
                            foundShortcutsMeta = true
                        }
                    }
                }
            }
        }

        assertTrue("ACTION_SEND image/* filter must be declared", foundImageSend)
        assertTrue("ACTION_SEND text/plain filter must be declared", foundTextSend)
        assertTrue("android.app.shortcuts meta-data must reference @xml/shortcuts", foundShortcutsMeta)

        val shortcutsFile = resolveAppFile("src/main/res/xml/shortcuts.xml")
        assertTrue("shortcuts.xml must exist", shortcutsFile.exists())
        val shortcutsDoc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(shortcutsFile)
        val shortcutNodes = shortcutsDoc.getElementsByTagName("shortcut")
        assertEquals(LauncherShortcutPlanner.STATIC_SHORTCUT_COUNT, shortcutNodes.length)
        val ids = (0 until shortcutNodes.length).mapNotNull { idx ->
            shortcutNodes.item(idx).attributes?.getNamedItem("android:shortcutId")?.nodeValue
        }.toSet()
        assertNotNull(ids)
        assertTrue(LauncherShortcutActions.ID_STATIC_TELEPORT_HOME in ids)
        assertTrue(LauncherShortcutActions.ID_STATIC_UPLOAD_TEXTURE in ids)
    }
}
