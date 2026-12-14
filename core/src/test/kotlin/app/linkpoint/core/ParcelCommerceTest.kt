package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.ParcelBuyAvailability
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelPurchaseSubmissionResult
import app.linkpoint.core.model.ParcelPurchaseValidationResult
import app.linkpoint.core.model.ParcelPurchaseValidator
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParcelCommerceTest {

    private fun sampleParcel(
        localId: Int = 12,
        flags: Long = ParcelFlags.FOR_SALE,
        salePrice: Int = 12_500,
        authBuyerId: UUID? = null,
        passPrice: Int = 0,
        passHours: Float = 0f,
    ) = ParcelInfo(
        localId = localId,
        name = "Emerald Cove Waterfront",
        description = "Waterfront parcel",
        areaSqm = 4096,
        ownerId = UUID.randomUUID(),
        maxPrims = 1406,
        totalPrims = 310,
        musicUrl = "",
        mediaUrl = "",
        parcelFlags = flags,
        salePrice = salePrice,
        passPrice = passPrice,
        passHours = passHours,
        authBuyerId = authBuyerId,
    )

    @Test
    fun checkAvailabilityEnforcesForSaleAndAuthorizedBuyer() {
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()

        assertEquals(
            ParcelBuyAvailability.NotForSale,
            ParcelPurchaseValidator.checkAvailability(sampleParcel(flags = 0L, salePrice = 500), selfId),
        )
        assertEquals(
            ParcelBuyAvailability.RestrictedToAnotherBuyer(otherId),
            ParcelPurchaseValidator.checkAvailability(sampleParcel(authBuyerId = otherId), selfId),
        )
        assertEquals(
            ParcelBuyAvailability.Available,
            ParcelPurchaseValidator.checkAvailability(sampleParcel(authBuyerId = selfId), selfId),
        )
        assertEquals(
            ParcelBuyAvailability.Available,
            ParcelPurchaseValidator.checkAvailability(sampleParcel(authBuyerId = null), selfId),
        )
    }

    @Test
    fun validatePurchaseBlocksInvalidForSaleBuyerBalanceCovenantAndGroupStates() {
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val covenantId = UUID.randomUUID()
        val officerGroup = GroupInfo(
            id = UUID.randomUUID(),
            name = "Coastal Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.GP_LAND_DEED,
            contribution = 512,
        )
        val memberGroup = GroupInfo(
            id = UUID.randomUUID(),
            name = "Bayview Yacht Club",
            acceptNotices = true,
            powers = 0L,
            contribution = 0,
        )

        // Not for sale blocked even if stale salePrice > 0
        assertEquals(
            ParcelPurchaseValidationResult.NotForSale,
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(flags = 0L, salePrice = 1000),
                selfId = selfId,
                currentBalance = 50_000,
                covenantId = Messages.NULL_UUID,
            ),
        )

        // Restricted to another buyer
        assertEquals(
            ParcelPurchaseValidationResult.RestrictedToAnotherBuyer(otherId),
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(authBuyerId = otherId),
                selfId = selfId,
                currentBalance = 50_000,
                covenantId = Messages.NULL_UUID,
            ),
        )

        // Non-zero covenant requires loaded + accepted
        assertEquals(
            ParcelPurchaseValidationResult.CovenantNotLoaded,
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(),
                selfId = selfId,
                currentBalance = 50_000,
                covenantId = covenantId,
                covenantLoaded = false,
                covenantAccepted = false,
            ),
        )
        assertEquals(
            ParcelPurchaseValidationResult.CovenantNotAccepted,
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(),
                selfId = selfId,
                currentBalance = 50_000,
                covenantId = covenantId,
                covenantLoaded = true,
                covenantAccepted = false,
            ),
        )

        // Balance unavailable or insufficient
        assertEquals(
            ParcelPurchaseValidationResult.BalanceUnavailable,
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(salePrice = 12_500),
                selfId = selfId,
                currentBalance = null,
                covenantId = covenantId,
                covenantLoaded = true,
                covenantAccepted = true,
            ),
        )
        val shortResult = ParcelPurchaseValidator.validatePurchase(
            parcel = sampleParcel(salePrice = 12_500),
            selfId = selfId,
            currentBalance = 10_000,
            covenantId = covenantId,
            covenantLoaded = true,
            covenantAccepted = true,
        )
        assertEquals(ParcelPurchaseValidationResult.InsufficientBalance(10_000, 12_500), shortResult)
        assertEquals(2_500, (shortResult as ParcelPurchaseValidationResult.InsufficientBalance).shortfall)

        // Group buy without selected group or without GP_LAND_DEED blocked
        assertEquals(
            ParcelPurchaseValidationResult.NoEligibleGroupSelected,
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(),
                selfId = selfId,
                currentBalance = 20_000,
                buyForGroup = true,
                selectedGroup = null,
                covenantId = Messages.NULL_UUID,
            ),
        )
        assertEquals(
            ParcelPurchaseValidationResult.MissingGroupLandDeedPower("Bayview Yacht Club"),
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(),
                selfId = selfId,
                currentBalance = 20_000,
                buyForGroup = true,
                selectedGroup = memberGroup,
                covenantId = Messages.NULL_UUID,
            ),
        )

        // Valid personal & group purchases
        assertEquals(
            ParcelPurchaseValidationResult.Valid(12_500),
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(authBuyerId = selfId),
                selfId = selfId,
                currentBalance = 18_420,
                buyForGroup = false,
                covenantId = covenantId,
                covenantLoaded = true,
                covenantAccepted = true,
            ),
        )
        assertEquals(
            ParcelPurchaseValidationResult.Valid(12_500),
            ParcelPurchaseValidator.validatePurchase(
                parcel = sampleParcel(),
                selfId = selfId,
                currentBalance = 18_420,
                buyForGroup = true,
                selectedGroup = officerGroup,
                covenantId = covenantId,
                covenantLoaded = true,
                covenantAccepted = true,
            ),
        )
    }

    @Test
    fun validatePassPurchaseChecksFlagPriceAndBalance() {
        assertEquals(
            ParcelPurchaseValidationResult.PassNotEnabled,
            ParcelPurchaseValidator.validatePassPurchase(
                parcel = sampleParcel(flags = ParcelFlags.FOR_SALE, passPrice = 50, passHours = 2f),
                currentBalance = 500,
            ),
        )
        assertEquals(
            ParcelPurchaseValidationResult.PassNotEnabled,
            ParcelPurchaseValidator.validatePassPurchase(
                parcel = sampleParcel(flags = ParcelFlags.USE_PASS_LIST, passPrice = 0, passHours = 2f),
                currentBalance = 500,
            ),
        )
        assertEquals(
            ParcelPurchaseValidationResult.BalanceUnavailable,
            ParcelPurchaseValidator.validatePassPurchase(
                parcel = sampleParcel(flags = ParcelFlags.USE_PASS_LIST, passPrice = 50, passHours = 2f),
                currentBalance = null,
            ),
        )
        assertEquals(
            ParcelPurchaseValidationResult.InsufficientBalance(25, 50),
            ParcelPurchaseValidator.validatePassPurchase(
                parcel = sampleParcel(flags = ParcelFlags.USE_PASS_LIST, passPrice = 50, passHours = 2f),
                currentBalance = 25,
            ),
        )
        assertEquals(
            ParcelPurchaseValidationResult.Valid(50),
            ParcelPurchaseValidator.validatePassPurchase(
                parcel = sampleParcel(flags = ParcelFlags.USE_PASS_LIST, passPrice = 50, passHours = 2f),
                currentBalance = 50,
            ),
        )
    }

    @Test
    fun parcelBuyPassEncodesExpectedWirePayload() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val msg = Messages.parcelBuyPass(agentId, sessionId, localId = 77)
        assertEquals(Msg.ParcelBuyPass, msg.id)
        assertTrue(msg.reliable)
        val r = WireReader(msg.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(77, r.s32())
        assertEquals(0, r.remaining)
    }

    @Test
    fun agentGroupDataUpdateDecodesPowersAndContribution() {
        val agentId = UUID.randomUUID()
        val officerGid = UUID.randomUUID()
        val memberGid = UUID.randomUUID()
        val insigniaId = UUID.randomUUID()

        val body = WireWriter()
            .uuid(agentId)
            .u8(2)
            .uuid(officerGid)
            .u64(GroupPowers.GP_LAND_DEED or (1L shl 37))
            .bool(true)
            .uuid(insigniaId)
            .s32(2048)
            .str1("Coastal Builders Guild")
            .uuid(memberGid)
            .u64(0L)
            .bool(false)
            .uuid(Messages.NULL_UUID)
            .s32(0)
            .str1("Bayview Yacht Club")
            .toByteArray()

        val decoded = Messages.parse(Msg.AgentGroupDataUpdate, body) as Incoming.AgentGroupData
        assertEquals(agentId, decoded.agentId)
        assertEquals(2, decoded.groups.size)

        val officer = decoded.groups[0]
        assertEquals(officerGid, officer.id)
        assertEquals("Coastal Builders Guild", officer.name)
        assertTrue(officer.acceptNotices)
        assertEquals(GroupPowers.GP_LAND_DEED or (1L shl 37), officer.powers)
        assertEquals(2048, officer.contribution)
        assertTrue(officer.canBuyLandForGroup)

        val member = decoded.groups[1]
        assertEquals(memberGid, member.id)
        assertEquals("Bayview Yacht Club", member.name)
        assertFalse(member.acceptNotices)
        assertEquals(0L, member.powers)
        assertEquals(0, member.contribution)
        assertFalse(member.canBuyLandForGroup)
    }

    @Test
    fun gridCurrencyUrlsArePopulatedForSecondLifeOnlyAndSanitizedOnCustomGrids() {
        assertTrue(Grid.AGNI.buyCurrencyUrl.startsWith("https://"))
        assertTrue(Grid.AGNI.transactionHistoryUrl.startsWith("https://"))
        assertTrue(Grid.ADITI.buyCurrencyUrl.startsWith("https://"))
        assertTrue(Grid.ADITI.transactionHistoryUrl.startsWith("https://"))

        assertEquals("", Grid.OSGRID.buyCurrencyUrl)
        assertEquals("", Grid.OSGRID.transactionHistoryUrl)
        assertEquals("", Grid.KITELY.buyCurrencyUrl)
        assertEquals("", Grid.KITELY.transactionHistoryUrl)
        assertEquals("", Grid.LOCAL.buyCurrencyUrl)
        assertEquals("", Grid.LOCAL.transactionHistoryUrl)

        val customHttps = Grid(
            key = LoginClient.customGridKey("https://commerce.example.org:8002/", "commerce"),
            label = "Commerce Grid",
            loginUrl = "https://commerce.example.org:8002/",
            buyCurrencyUrl = "https://commerce.example.org/buy-currency",
            transactionHistoryUrl = "https://commerce.example.org/history",
        )
        val customInsecure = Grid(
            key = LoginClient.customGridKey("http://insecure.example.org:8002/", "insecure"),
            label = "Insecure Grid",
            loginUrl = "http://insecure.example.org:8002/",
            buyCurrencyUrl = "http://insecure.example.org/buy",
            transactionHistoryUrl = "javascript:alert(1)",
        )
        val encoded = Grid.encodeCustomList(listOf(customHttps, customInsecure))
        val decoded = Grid.decodeCustomList(encoded)
        assertEquals(2, decoded.size)
        assertEquals("https://commerce.example.org/buy-currency", decoded[0].buyCurrencyUrl)
        assertEquals("https://commerce.example.org/history", decoded[0].transactionHistoryUrl)
        assertEquals("", decoded[1].buyCurrencyUrl)
        assertEquals("", decoded[1].transactionHistoryUrl)
    }

    @Test
    fun sessionGuardedGroupParcelBuyAndParcelBuyPassTransmitExpectedPacketsAndNotices() = runBlocking {
        FakeSim().use { sim ->
            val covenantId = UUID.randomUUID()
            val officerGroupId = UUID.randomUUID()
            val memberGroupId = UUID.randomUUID()
            val parcelOwnerId = UUID.randomUUID()
            val eqQueue = ScriptedEventQueue()
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 42,
                                "Name" to "Emerald Cove Waterfront",
                                "Desc" to "Waterfront lot",
                                "Area" to 4096,
                                "OwnerID" to parcelOwnerId,
                                "OwnerIsGroup" to true,
                                "AuthBuyerID" to sim.agent,
                                "ParcelFlags" to (ParcelFlags.FOR_SALE or ParcelFlags.USE_PASS_LIST).toInt(),
                                "SalePrice" to 12_500,
                                "PassPrice" to 75,
                                "PassHours" to 2.0,
                            ),
                        ),
                    ),
                ),
            )
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    if (url.contains("notecard_id=$covenantId")) {
                        val body = "Linden text version 2\n{\nLLEmbeddedItems version 1\n{\ncount 0\n}\nText length 17\nNo skyboxes below\n}\n"
                        return HttpResponse(200, body.toByteArray())
                    }
                    return HttpResponse(404, ByteArray(0))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url == "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://cap.test/eq",
                                "ViewerAsset" to "http://cap.test/asset",
                            ),
                        ).toByteArray(),
                    )

                    url == "http://cap.test/eq" -> eqQueue.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sessionId = UUID.randomUUID()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http = http, scope = scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = sessionId.toString(),
                    secureSessionId = "",
                    circuitCode = 99,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "http://cap.test/seed",
                    firstName = "Test",
                    lastName = "Resident",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )

            // Wait for ParcelProperties over EventQueue
            val p = session.parcel.awaitStateValue(what = "parcel 42") { it?.takeIf { parcel -> parcel.localId == 42 } }
            assertEquals(sim.agent, p.authBuyerId)
            assertTrue(p.ownerIsGroup)

            // Inject EstateCovenantReply, AgentGroupDataUpdate, and MoneyBalanceReply (20,000 L$)
            sim.inject(
                Outgoing(
                    Msg.EstateCovenantReply,
                    WireWriter().uuid(covenantId).u32(1700000000L).str1("Bayview Estates").uuid(parcelOwnerId).toByteArray(),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.AgentGroupDataUpdate,
                    WireWriter()
                        .uuid(sim.agent)
                        .u8(2)
                        .uuid(officerGroupId).u64(GroupPowers.GP_LAND_DEED).bool(true).uuid(Messages.NULL_UUID).s32(512).str1("Coastal Builders")
                        .uuid(memberGroupId).u64(0L).bool(true).uuid(Messages.NULL_UUID).s32(0).str1("Regular Club")
                        .toByteArray(),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.MoneyBalanceReply,
                    WireWriter().uuid(sim.agent).uuid(UUID(0, 0)).bool(true).s32(20_000).s32(0).s32(0).str1("").toByteArray(),
                    true,
                ),
            )
            val _ = session.estateCovenant.awaitState(what = "estate covenant") { it?.covenantId == covenantId }
            val _ = session.groups.awaitState(what = "groups") { it.size == 2 }
            val _ = session.balance.awaitState(what = "balance 20_000") { it == 20_000 }

            // Fetch covenant text via shared fetchNotecardTextByAssetId helper
            val covenantText = session.fetchNotecardTextByAssetId(covenantId)
            assertEquals("No skyboxes below", covenantText)

            // Unaccepted covenant and non-deed group are both rejected locally without sending ParcelBuy
            assertEquals(
                ParcelPurchaseSubmissionResult.Rejected(ParcelPurchaseValidationResult.CovenantNotAccepted),
                session.buyCurrentParcel(buyForGroup = false, covenantLoaded = true, covenantAccepted = false),
            )
            assertEquals(
                ParcelPurchaseSubmissionResult.Rejected(ParcelPurchaseValidationResult.MissingGroupLandDeedPower("Regular Club")),
                session.buyCurrentParcel(buyForGroup = true, groupId = memberGroupId, covenantLoaded = true, covenantAccepted = true),
            )
            delay(100)
            assertFalse(sim.received.contains(Msg.ParcelBuy))

            // Confirmed group buy succeeds, transmits ParcelBuy with isGroupOwned=true + groupId, logs notice, and requests balance
            val groupBuyResult = session.buyCurrentParcel(
                buyForGroup = true,
                groupId = officerGroupId,
                covenantLoaded = true,
                covenantAccepted = true,
            )
            assertTrue(groupBuyResult is ParcelPurchaseSubmissionResult.Sent)
            val buyBody = sim.awaitPacket(Msg.ParcelBuy)
            val br = WireReader(buyBody)
            assertEquals(sim.agent, br.uuid())
            assertEquals(sessionId, br.uuid())
            assertEquals(officerGroupId, br.uuid())
            assertTrue(br.bool()) // finalBuy
            assertTrue(br.bool()) // isGroupOwned
            assertFalse(br.bool()) // removeContribution
            assertEquals(42, br.s32()) // localId
            assertEquals(4096, br.s32()) // area
            assertEquals(12_500, br.s32()) // price

            // Confirmed Buy Pass transmits ParcelBuyPass, logs notice, and requests balance
            val passResult = session.buyParcelPass()
            assertTrue(passResult is ParcelPurchaseSubmissionResult.Sent)
            val passBody = sim.awaitPacket(Msg.ParcelBuyPass)
            val pr = WireReader(passBody)
            assertEquals(sim.agent, pr.uuid())
            assertEquals(sessionId, pr.uuid())
            assertEquals(42, pr.s32())

            assertEquals(2, session.paymentNotices.value.size)
            assertTrue(sim.received.contains(Msg.MoneyBalanceRequest))

            session.logout()
            eqQueue.close()
            scope.cancel()
        }
    }
}
