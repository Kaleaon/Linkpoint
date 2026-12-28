package app.linkpoint.viewer.ui

import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.LandStatEntry
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.data.OfflineOutfitEntry
import app.linkpoint.viewer.data.OutfitLookbookStore
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale
import java.util.UUID

/**
 * Multi-locale behavioral collation tests covering all five migrated list controllers:
 * Friends ([filterAndSortFriends]), Groups ([GroupListSortFilter.filterAndSort]),
 * Radar ([RadarFilterSortLogic.filterAndSortAvatars] and [RadarFilterSortLogic.sortObjectsForRadar]),
 * Routines ([buildRoutineOutfitOptions]), and Ledger ([TransactionsLogic.computeTopRecipients]).
 */
class LocaleCollationListSortingTest {

    private data class LocaleCollationCase(
        val tag: String,
        val unsorted: List<String>,
        val expectedAscending: List<String>,
    )

    private val sevenLocaleCases = listOf(
        LocaleCollationCase(
            tag = "de",
            unsorted = listOf("Zebra", "Äpfel", "Alpha"),
            expectedAscending = listOf("Alpha", "Äpfel", "Zebra"),
        ),
        LocaleCollationCase(
            tag = "fr",
            unsorted = listOf("Zèbre", "Éclair", "Café"),
            expectedAscending = listOf("Café", "Éclair", "Zèbre"),
        ),
        LocaleCollationCase(
            tag = "es",
            unsorted = listOf("Zapato", "Árbol", "Casa"),
            expectedAscending = listOf("Árbol", "Casa", "Zapato"),
        ),
        LocaleCollationCase(
            tag = "pt-BR",
            unsorted = listOf("Zebra", "Águia", "Casa"),
            expectedAscending = listOf("Águia", "Casa", "Zebra"),
        ),
        LocaleCollationCase(
            tag = "ru",
            unsorted = listOf("Яна", "Елена", "Ёжик"),
            expectedAscending = listOf("Ёжик", "Елена", "Яна"),
        ),
        LocaleCollationCase(
            tag = "zh-CN",
            unsorted = listOf("深圳", "上海", "北京"),
            expectedAscending = listOf("北京", "上海", "深圳"),
        ),
        LocaleCollationCase(
            tag = "ar",
            unsorted = listOf("زيد", "أمل", "بدر"),
            expectedAscending = listOf("أمل", "بدر", "زيد"),
        ),
    )

    private fun uuidForIndex(index: Int): UUID = UUID.fromString("00000000-0000-0000-0000-%012d".format(Locale.ROOT, index + 1))

    @Test
    fun friendsSortUsesLocaleCollationAcrossSevenLocalesAndPreservesBlankLastAndUuidTieBreak() {
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)
            val blankId = uuidForIndex(99)
            val friends = case.unsorted.mapIndexed { idx, name ->
                Friend(id = uuidForIndex(idx), name = name, online = true, rightsGiven = 0, rightsHas = 0)
            } + Friend(id = blankId, name = "   ", online = true, rightsGiven = 0, rightsHas = 0)

            val asc = filterAndSortFriends(
                friends = friends,
                activePeopleSubView = "all",
                searchQuery = "",
                sortOrder = FriendSortOrder.NAME_ASC,
                locale = locale,
            )
            assertEquals("Friends NAME_ASC mismatch for ${case.tag}", case.expectedAscending, asc.take(3).map { it.name })
            assertEquals("Blank friend must stay last in NAME_ASC for ${case.tag}", blankId, asc.last().id)

            val desc = filterAndSortFriends(
                friends = friends,
                activePeopleSubView = "all",
                searchQuery = "",
                sortOrder = FriendSortOrder.NAME_DESC,
                locale = locale,
            )
            assertEquals("Friends NAME_DESC mismatch for ${case.tag}", case.expectedAscending.reversed(), desc.take(3).map { it.name })
            assertEquals("Blank friend must stay last in NAME_DESC for ${case.tag}", blankId, desc.last().id)

            val status = filterAndSortFriends(
                friends = friends,
                activePeopleSubView = "all",
                searchQuery = "",
                sortOrder = FriendSortOrder.STATUS,
                locale = locale,
            )
            assertEquals("Friends STATUS mismatch for ${case.tag}", case.expectedAscending, status.take(3).map { it.name })
            assertEquals("Blank friend must stay last in STATUS for ${case.tag}", blankId, status.last().id)
        }

        // Tie-break by UUID when names compare equal under Collator.SECONDARY
        val idLow = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val idHigh = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val tied = filterAndSortFriends(
            friends = listOf(
                Friend(id = idHigh, name = "alice", online = true, rightsGiven = 0, rightsHas = 0),
                Friend(id = idLow, name = "Alice", online = true, rightsGiven = 0, rightsHas = 0),
            ),
            activePeopleSubView = "all",
            searchQuery = "",
            sortOrder = FriendSortOrder.NAME_ASC,
            locale = Locale.GERMANY,
        )
        assertEquals(listOf(idLow, idHigh), tied.map { it.id })
    }

    @Test
    fun groupsSortUsesLocaleCollationAcrossSevenLocalesAndPreservesUuidTieBreak() {
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)
            val groups = case.unsorted.mapIndexed { idx, name ->
                GroupInfo(id = uuidForIndex(idx), name = name, acceptNotices = true)
            }

            val sorted = GroupListSortFilter.filterAndSort(
                groups = groups,
                sortMode = GroupListSortMode.ALPHABETICAL,
                locale = locale,
            )
            assertEquals("Groups ALPHABETICAL mismatch for ${case.tag}", case.expectedAscending, sorted.map { it.name })
        }

        // Tie-break by UUID when group names compare equal under Collator.SECONDARY
        val idLow = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val idHigh = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val tied = GroupListSortFilter.filterAndSort(
            groups = listOf(
                GroupInfo(id = idHigh, name = "builders", acceptNotices = true),
                GroupInfo(id = idLow, name = "Builders", acceptNotices = true),
            ),
            sortMode = GroupListSortMode.ALPHABETICAL,
            locale = Locale.GERMANY,
        )
        assertEquals(listOf(idLow, idHigh), tied.map { it.id })
    }

    @Test
    fun radarAvatarsAndObjectsSortUseLocaleCollationAcrossSevenLocalesWithBlankLast() {
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)
            val blankAvatarId = uuidForIndex(99)
            val avatars = case.unsorted.mapIndexed { idx, name ->
                NearbyAvatar(id = uuidForIndex(idx), name = " $name ", x = 128, y = 128, z = 25, distance = 10.0)
            } + NearbyAvatar(id = blankAvatarId, name = "   ", x = 128, y = 128, z = 25, distance = 5.0)

            val sortedAvatars = RadarFilterSortLogic.filterAndSortAvatars(
                avatars = avatars,
                query = "",
                filter = RadarAvatarFilter.ALL,
                sort = RadarAvatarSort.NAME,
                friendIds = emptySet(),
                selfX = 128f,
                selfY = 128f,
                selfZ = 25f,
                hideNames = false,
                hideLocation = false,
                locale = locale,
            )
            assertEquals(
                "Radar avatars NAME mismatch for ${case.tag}",
                case.expectedAscending,
                sortedAvatars.take(3).map { it.name?.trim() },
            )
            assertEquals("Blank avatar must stay last for ${case.tag}", blankAvatarId, sortedAvatars.last().id)

            val objects = case.unsorted.mapIndexed { idx, name ->
                AreaSearchItem(
                    localId = (idx + 1).toLong(),
                    fullId = uuidForIndex(idx),
                    name = name,
                    hoverText = null,
                    ownerName = null,
                    isAvatar = false,
                    isAttachment = false,
                    isScripted = false,
                    isLight = false,
                    distanceMeters = 12f,
                    worldPos = Vec3(128f, 128f, 25f),
                )
            } + AreaSearchItem(
                localId = 999L,
                fullId = uuidForIndex(99),
                name = "",
                hoverText = null,
                ownerName = null,
                isAvatar = false,
                isAttachment = false,
                isScripted = false,
                isLight = false,
                distanceMeters = 2f,
                worldPos = Vec3(128f, 128f, 25f),
            )

            val sortedObjects = RadarFilterSortLogic.sortObjectsForRadar(
                items = objects,
                sort = RadarObjectSort.NAME,
                selfZ = 25f,
                hideLocation = false,
                locale = locale,
            )
            assertEquals(
                "Radar objects NAME mismatch for ${case.tag}",
                case.expectedAscending,
                sortedObjects.take(3).map { it.name },
            )
            assertEquals("Blank object must stay last for ${case.tag}", 999L, sortedObjects.last().localId)
        }
    }

    @Test
    fun routinesOutfitsSortUsesLocaleCollationAcrossSevenLocales() {
        val myOutfitsId = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000000")
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)
            val folders = buildMap {
                put(myOutfitsId, InventoryFolder(id = myOutfitsId, parentId = null, name = "My Outfits", typeDefault = 48, version = 1))
                case.unsorted.forEachIndexed { idx, name ->
                    val id = uuidForIndex(idx)
                    put(id, InventoryFolder(id = id, parentId = myOutfitsId, name = name, typeDefault = 47, version = 1))
                }
            }
            val inventory = InventoryState(folders = folders, rootId = myOutfitsId)

            val options = buildRoutineOutfitOptions(
                inventory = inventory,
                myOutfitsId = myOutfitsId,
                locale = locale,
            )
            assertEquals(
                "Routines outfits mismatch for ${case.tag}",
                case.expectedAscending,
                options.map { it.name },
            )
        }
    }

    @Test
    fun ledgerTopRecipientsBreaksOutflowTiesWithLocaleCollationAcrossSevenLocales() {
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)
            val notices = case.unsorted.mapIndexed { idx, name ->
                PaymentNotice(
                    id = (idx + 1).toLong(),
                    direction = PaymentDirection.OUTGOING,
                    status = PaymentStatus.CONFIRMED,
                    targetId = uuidForIndex(idx),
                    targetName = name,
                    isResident = true,
                    amount = 100,
                    timestampMs = 1_700_000_000_000L + idx,
                )
            }

            val top = TransactionsLogic.computeTopRecipients(
                notices = notices,
                limit = 5,
                locale = locale,
            )
            assertEquals(
                "Ledger top recipients tie-break mismatch for ${case.tag}",
                case.expectedAscending,
                top.map { it.name },
            )
        }
    }

    private fun testItem(
        id: UUID,
        parentId: UUID,
        name: String,
        assetType: Int,
        invType: Int = 0,
        assetId: UUID = id,
        flags: Int = 0,
    ): InventoryItem = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = invType,
        description = "",
        assetId = assetId,
        flags = flags,
    )

    @Test
    fun inventoryActionLogicSortersUseLocaleCollationAcrossSevenLocales() {
        val rootId = UUID.fromString("10000000-0000-0000-0000-000000000000")
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)
            val folders = buildMap {
                put(rootId, InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1))
                case.unsorted.forEachIndexed { idx, name ->
                    val id = uuidForIndex(idx)
                    put(id, InventoryFolder(id = id, parentId = rootId, name = name, typeDefault = -1, version = 1))
                }
            }
            val items = case.unsorted.mapIndexed { idx, name ->
                testItem(
                    id = uuidForIndex(idx + 10),
                    parentId = rootId,
                    name = name,
                    assetType = InventoryActionLogic.ASSET_OBJECT,
                    assetId = uuidForIndex(idx + 100),
                )
            }
            val settingsItems = case.unsorted.mapIndexed { idx, name ->
                testItem(
                    id = uuidForIndex(idx + 30),
                    parentId = rootId,
                    name = name,
                    assetType = InventoryActionLogic.ASSET_SETTINGS,
                    assetId = uuidForIndex(idx + 130),
                )
            }
            val state = InventoryState(
                folders = folders,
                items = mapOf(rootId to (items + settingsItems)),
                rootId = rootId,
                loaded = setOf(rootId),
            )

            assertEquals(
                "directChildren mismatch for ${case.tag}",
                case.expectedAscending,
                InventoryActionLogic.directChildren(state, rootId, locale = locale).map { it.name },
            )
            assertEquals(
                "sortItemsByOrder NAME_ASC mismatch for ${case.tag}",
                case.expectedAscending,
                InventoryActionLogic.sortItemsByOrder(items, InventorySortOrder.NAME_ASC, locale = locale).map { it.name },
            )
            assertEquals(
                "itemNameComparator descending mismatch for ${case.tag}",
                case.expectedAscending.reversed(),
                items.sortedWith(InventoryActionLogic.itemNameComparator(locale = locale, descending = true)).map { it.name },
            )
            assertEquals(
                "sortItemsByOrder NEWEST_FIRST tie-break mismatch for ${case.tag}",
                case.expectedAscending,
                InventoryActionLogic.sortItemsByOrder(items, InventorySortOrder.NEWEST_FIRST, locale = locale).map { it.name },
            )
            assertEquals(
                "selectTopAttachableItems mismatch for ${case.tag}",
                case.expectedAscending,
                InventoryActionLogic.selectTopAttachableItems(mapOf(rootId to items), limit = 3, locale = locale).map { it.name },
            )
            assertEquals(
                "collectSettingsItems mismatch for ${case.tag}",
                case.expectedAscending,
                InventoryActionLogic.collectSettingsItems(state, locale = locale).map { it.name },
            )
            val resolved = InventoryActionLogic.resolveVisibleEntries(
                state = state,
                currentFolderId = rootId,
                query = "",
                filter = InventoryFilterState(),
                wornWearables = emptyMap(),
                wornAttachmentIds = emptySet(),
                selectedAssetTypes = emptySet(),
                sortOrder = InventorySortOrder.NAME_ASC,
                locale = locale,
            )
            assertEquals(
                "resolveVisibleEntries folders mismatch for ${case.tag}",
                case.expectedAscending,
                resolved.folders.map { it.name },
            )
        }
    }

    @Test
    fun boundedTopNHeapsDoNotEvictAccentedItemsWhenWorstElementIsAscii() {
        val rootId = UUID.fromString("11000000-0000-0000-0000-000000000000")
        val de = Locale.forLanguageTag("de")
        val items = listOf(
            testItem(id = uuidForIndex(0), parentId = rootId, name = "Beta", assetType = InventoryActionLogic.ASSET_OBJECT),
            testItem(id = uuidForIndex(1), parentId = rootId, name = "Zebra", assetType = InventoryActionLogic.ASSET_OBJECT),
            testItem(id = uuidForIndex(2), parentId = rootId, name = "Äpfel", assetType = InventoryActionLogic.ASSET_OBJECT),
            testItem(id = uuidForIndex(3), parentId = rootId, name = "Alpha", assetType = InventoryActionLogic.ASSET_OBJECT),
        )
        val topTwoAttachable = InventoryActionLogic.selectTopAttachableItems(
            items = mapOf(rootId to items),
            limit = 2,
            locale = de,
        )
        assertEquals(listOf("Alpha", "Äpfel"), topTwoAttachable.map { it.name })

        val state = InventoryState(
            folders = mapOf(rootId to InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)),
            items = mapOf(rootId to items),
            rootId = rootId,
            loaded = setOf(rootId),
        )
        val topTwoBuildCandidates = filterAddToTaskInventoryCandidates(
            inventoryState = state,
            query = "",
            limit = 2,
            locale = de,
        )
        assertEquals(listOf("Alpha", "Äpfel"), topTwoBuildCandidates.map { it.name })
    }

    @Test
    fun inventoryAndTexturePickersUseLocaleCollationAcrossSevenLocales() {
        val rootId = UUID.fromString("12000000-0000-0000-0000-000000000000")
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)
            val textureItems = case.unsorted.mapIndexed { idx, name ->
                testItem(
                    id = uuidForIndex(idx + 10),
                    parentId = rootId,
                    name = name,
                    assetType = InventoryActionLogic.ASSET_TEXTURE,
                    assetId = uuidForIndex(idx + 200),
                )
            }
            val state = InventoryState(
                folders = mapOf(rootId to InventoryFolder(id = rootId, parentId = null, name = "Textures", typeDefault = 0, version = 1)),
                items = mapOf(rootId to textureItems),
                rootId = rootId,
                loaded = setOf(rootId),
            )

            assertEquals(
                "BuildStudioTextureLogic.filterPickerEntries mismatch for ${case.tag}",
                case.expectedAscending,
                BuildStudioTextureLogic.filterPickerEntries(
                    state = state,
                    currentFolderId = rootId,
                    assetType = InventoryActionLogic.ASSET_TEXTURE,
                    query = "",
                    locale = locale,
                ).items.map { it.name },
            )
            assertEquals(
                "InventorySharePickerLogic.filterEntries mismatch for ${case.tag}",
                case.expectedAscending,
                InventorySharePickerLogic.filterEntries(
                    state = state,
                    currentFolderId = rootId,
                    query = "",
                    locale = locale,
                ).items.map { it.name },
            )
            assertEquals(
                "NotecardAttachmentPickerLogic.filterEntries mismatch for ${case.tag}",
                case.expectedAscending,
                NotecardAttachmentPickerLogic.filterEntries(
                    state = state,
                    currentFolderId = rootId,
                    query = "",
                    locale = locale,
                ).items.map { it.name },
            )
            assertEquals(
                "projectInventoryTextures mismatch for ${case.tag}",
                case.expectedAscending,
                projectInventoryTextures(mapOf(rootId to textureItems), locale = locale).textures.map { it.name },
            )
            assertEquals(
                "collectProfilePickerTextures mismatch for ${case.tag}",
                case.expectedAscending,
                collectProfilePickerTextures(state, locale = locale).map { it.displayName },
            )
        }
    }

    @Test
    fun landmarksNoticesLookbookWardrobeEstateAndChatSortersUseLocaleCollationAcrossSevenLocales() {
        val rootId = UUID.fromString("13000000-0000-0000-0000-000000000000")
        val groupId = UUID.fromString("14000000-0000-0000-0000-000000000000")
        for (case in sevenLocaleCases) {
            val locale = Locale.forLanguageTag(case.tag)

            // WorldMapLandmarksLogic
            val landmarkItems = case.unsorted.mapIndexed { idx, name ->
                testItem(
                    id = uuidForIndex(idx),
                    parentId = rootId,
                    name = name,
                    assetType = 3,
                    assetId = uuidForIndex(idx + 50),
                )
            }
            val landmarkState = InventoryState(
                folders = mapOf(rootId to InventoryFolder(id = rootId, parentId = null, name = "Landmarks", typeDefault = 3, version = 1)),
                items = mapOf(rootId to landmarkItems),
                rootId = rootId,
            )
            assertEquals(
                "WorldMapLandmarksLogic mismatch for ${case.tag}",
                case.expectedAscending,
                WorldMapLandmarksLogic.buildDisplayList(
                    resolved = emptyMap(),
                    favorites = emptyList(),
                    allLandmarks = landmarkItems,
                    inv = landmarkState,
                    locale = locale,
                ).map { it.name },
            )

            // GroupNoticeSortFilter
            val notices = case.unsorted.mapIndexed { idx, name ->
                GroupNoticeSummary(
                    groupId = groupId,
                    noticeId = uuidForIndex(idx),
                    timestamp = 1_700_000_000L,
                    fromName = name,
                    subject = name,
                    hasAttachment = false,
                    assetType = -1,
                )
            }
            assertEquals(
                "GroupNoticeSortFilter SUBJECT_ASC mismatch for ${case.tag}",
                case.expectedAscending,
                GroupNoticeSortFilter.filterAndSort(notices, sortMode = GroupNoticeSortMode.SUBJECT_ASC, locale = locale).map { it.subject },
            )
            assertEquals(
                "GroupNoticeSortFilter SENDER_ASC mismatch for ${case.tag}",
                case.expectedAscending,
                GroupNoticeSortFilter.filterAndSort(notices, sortMode = GroupNoticeSortMode.SENDER_ASC, locale = locale).map { it.fromName },
            )

            // OutfitLookbookStore
            val offlineOutfits = case.unsorted.mapIndexed { idx, name ->
                OfflineOutfitEntry(
                    folderId = uuidForIndex(idx),
                    name = name,
                    itemCount = 5,
                    isPinned = false,
                    hasThumbnail = true,
                )
            }
            assertEquals(
                "OutfitLookbookStore mismatch for ${case.tag}",
                case.expectedAscending,
                OutfitLookbookStore.sortOfflineOutfitsWithPinnedFirst(offlineOutfits, locale = locale).map { it.name },
            )

            // BomLayerManagerLogic
            val wardrobeItems = case.unsorted.mapIndexed { idx, name ->
                testItem(
                    id = uuidForIndex(idx),
                    parentId = rootId,
                    name = name,
                    assetType = 5,
                    invType = 18,
                    flags = WearableType.SHIRT.code,
                )
            }
            val wardrobeState = InventoryState(
                folders = mapOf(rootId to InventoryFolder(id = rootId, parentId = null, name = "Clothing", typeDefault = 5, version = 1)),
                items = mapOf(rootId to wardrobeItems),
                rootId = rootId,
            )
            assertEquals(
                "BomLayerManagerLogic mismatch for ${case.tag}",
                case.expectedAscending,
                BomLayerManagerLogic.collectWardrobeCandidates(
                    inv = wardrobeState,
                    wornWearableIds = emptySet(),
                    attachedIds = emptySet(),
                    locale = locale,
                ).map { it.item.name },
            )

            // EstateTopObjectsState
            val estateEntries = case.unsorted.mapIndexed { idx, name ->
                LandStatEntry(
                    taskLocalId = (idx + 1).toLong(),
                    taskId = uuidForIndex(idx),
                    locationX = 128f,
                    locationY = 128f,
                    locationZ = 25f,
                    score = 1.5f,
                    taskName = name,
                    ownerName = "Owner",
                )
            }
            assertEquals(
                "EstateTopObjectsState NAME_ASC mismatch for ${case.tag}",
                case.expectedAscending,
                EstateTopObjectsState.filterAndSort(
                    entries = estateEntries,
                    filterText = "",
                    sortOrder = LandStatSortOrder.NAME_ASC,
                    locale = locale,
                ).map { it.taskName },
            )

            // buildGroupRosterParticipants
            val rosterLines = case.unsorted.mapIndexed { idx, name ->
                GroupChatEntry(
                    id = (idx + 1).toLong(),
                    groupId = groupId,
                    fromId = uuidForIndex(idx),
                    fromName = name,
                    text = "hello",
                    timestampMs = 1_700_000_000_000L,
                )
            }
            assertEquals(
                "buildGroupRosterParticipants mismatch for ${case.tag}",
                case.expectedAscending,
                buildGroupRosterParticipants(
                    lines = rosterLines,
                    friends = emptyList(),
                    nearby = emptyList(),
                    contacts = emptyList(),
                    mutedIds = emptySet(),
                    selfId = null,
                    locale = locale,
                ).map { it.name },
            )

            // buildInboundShareConversations (tie-break by displayName when timestamps match)
            val imThreads = case.unsorted.mapIndexed { idx, name ->
                ImThreadSummary(
                    peerId = uuidForIndex(idx),
                    peerName = name,
                    preview = "hi",
                    lastTimestampMs = 1_700_000_000_000L,
                )
            }
            assertEquals(
                "buildInboundShareConversations mismatch for ${case.tag}",
                case.expectedAscending,
                buildInboundShareConversations(
                    imThreads = imThreads,
                    imsBySession = emptyMap(),
                    selfId = null,
                    knownNames = emptyMap(),
                    friends = emptyList(),
                    mutedIds = emptySet(),
                    groups = emptyList(),
                    groupChat = emptyMap(),
                    activeGroupSessions = emptySet(),
                    locale = locale,
                ).map { it.displayName },
            )
        }
    }

    @Test
    fun dynamicDefaultLocaleSwitchesReSortImmediatelyWithoutRestart() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("de"))
            val deGroups = GroupListSortFilter.filterAndSort(
                groups = listOf(
                    GroupInfo(id = uuidForIndex(0), name = "Zebra", acceptNotices = true),
                    GroupInfo(id = uuidForIndex(1), name = "Äpfel", acceptNotices = true),
                ),
                sortMode = GroupListSortMode.ALPHABETICAL,
            )
            assertEquals(listOf("Äpfel", "Zebra"), deGroups.map { it.name })

            val deItems = InventoryActionLogic.sortItemsByOrder(
                items = listOf(
                    testItem(id = uuidForIndex(0), parentId = uuidForIndex(9), name = "Zebra", assetType = 0),
                    testItem(id = uuidForIndex(1), parentId = uuidForIndex(9), name = "Äpfel", assetType = 0),
                ),
                sortOrder = InventorySortOrder.NAME_ASC,
            )
            assertEquals(listOf("Äpfel", "Zebra"), deItems.map { it.name })

            Locale.setDefault(Locale.forLanguageTag("ru"))
            val ruFriends = filterAndSortFriends(
                friends = listOf(
                    Friend(id = uuidForIndex(0), name = "Яна", online = true, rightsGiven = 0, rightsHas = 0),
                    Friend(id = uuidForIndex(1), name = "Ёжик", online = true, rightsGiven = 0, rightsHas = 0),
                ),
                activePeopleSubView = "all",
                searchQuery = "",
                sortOrder = FriendSortOrder.NAME_ASC,
            )
            assertEquals(listOf("Ёжик", "Яна"), ruFriends.map { it.name })

            val ruOutfits = OutfitLookbookStore.sortOfflineOutfitsWithPinnedFirst(
                listOf(
                    OfflineOutfitEntry(folderId = uuidForIndex(0), name = "Яна", itemCount = 1, isPinned = false, hasThumbnail = true),
                    OfflineOutfitEntry(folderId = uuidForIndex(1), name = "Ёжик", itemCount = 1, isPinned = false, hasThumbnail = true),
                ),
            )
            assertEquals(listOf("Ёжик", "Яна"), ruOutfits.map { it.name })
        } finally {
            Locale.setDefault(previous)
        }
    }
}
