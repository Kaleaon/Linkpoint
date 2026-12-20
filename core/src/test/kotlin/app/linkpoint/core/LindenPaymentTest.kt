package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectPayPrice
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PaymentSubmissionResult
import app.linkpoint.core.model.PaymentValidationResult
import app.linkpoint.core.model.PaymentValidator
import app.linkpoint.core.model.UploadQuoteExpiredException
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.UrlConnectionHttp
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Conformance, pre-flight validation, and end-to-end session tests for L$ payments:
 * - `RequestPayPrice` (Low 161) / `PayPriceReply` (Low 162) (`llSetPayPrice` / `llfloaterpay.cpp`)
 * - `RequestObjectPropertiesFamily` (Medium 5) / `ObjectPropertiesFamily` (Medium 9)
 * - `MoneyTransferRequest` (Low 311) & `MoneyBalanceRequest` (Low 313) / `MoneyBalanceReply` (Low 314)
 * - Positive integer (`>= 1`) and session balance (`<= balance`) validation before any packet leaves
 */
class LindenPaymentTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    @Test
    fun requestPayPriceAndPayPriceReplyFollowMasterMessageTemplate() {
        val objectId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val req = Messages.requestPayPrice(objectId)
        assertEquals(Msg.RequestPayPrice, req.id)
        assertTrue(req.reliable)
        // RequestPayPrice has a single ObjectData block containing ONLY ObjectID (16 bytes).
        assertEquals(16, req.body.size)
        assertEquals(objectId, WireReader(req.body).uuid())

        // Scripted vendor configured via llSetPayPrice(PAY_HIDE, [50, 100, PAY_HIDE, PAY_DEFAULT])
        val replyBody = WireWriter()
            .uuid(objectId)
            .s32(ObjectPayPrice.PAY_HIDE)
            .u8(4)
            .s32(50)
            .s32(100)
            .s32(ObjectPayPrice.PAY_HIDE)
            .s32(ObjectPayPrice.PAY_DEFAULT)
            .toByteArray()

        val raw = PacketCodec.decode(PacketCodec.encode(1, 0, Msg.PayPriceReply, replyBody))
        val decoded = Messages.parse(raw.messageId, raw.body)
        assertTrue(decoded is Incoming.PayPriceReply)
        val reply = decoded as Incoming.PayPriceReply
        val pp = ObjectPayPrice(reply.objectId, reply.defaultPayPrice, reply.buttons)
        assertEquals(objectId, pp.objectId)
        assertEquals(ObjectPayPrice.PAY_HIDE, pp.defaultPayPrice)
        assertFalse(pp.allowCustomAmount)
        assertNull(pp.suggestedCustomAmount)
        // Slot 0 = 50, Slot 1 = 100, Slot 2 = PAY_HIDE (hidden), Slot 3 = PAY_DEFAULT -> DEFAULT_BUTTONS[3] = 20
        assertEquals(listOf(50, 100, 20), pp.visiblePresetButtons)
        assertTrue(pp.isPayable)
    }

    @Test
    fun objectPayPriceHonorsDefaultCustomAndFullyHiddenModes() {
        val obj = UUID.randomUUID()

        // Default unconfigured prim: PAY_DEFAULT (-2) everywhere -> [1, 5, 10, 20] + custom input allowed
        val defaults = ObjectPayPrice(
            objectId = obj,
            defaultPayPrice = ObjectPayPrice.PAY_DEFAULT,
            rawButtons = listOf(
                ObjectPayPrice.PAY_DEFAULT,
                ObjectPayPrice.PAY_DEFAULT,
                ObjectPayPrice.PAY_DEFAULT,
                ObjectPayPrice.PAY_DEFAULT,
            ),
        )
        assertTrue(defaults.allowCustomAmount)
        assertNull(defaults.suggestedCustomAmount)
        assertEquals(listOf(1, 5, 10, 20), defaults.visiblePresetButtons)
        assertTrue(defaults.isPayable)

        // Tip jar with pre-filled custom L$ 25 and custom presets [25, 50, 100, 250]
        val tipJar = ObjectPayPrice(
            objectId = obj,
            defaultPayPrice = 25,
            rawButtons = listOf(25, 50, 100, 250),
        )
        assertTrue(tipJar.allowCustomAmount)
        assertEquals(25, tipJar.suggestedCustomAmount)
        assertEquals(listOf(25, 50, 100, 250), tipJar.visiblePresetButtons)
        assertTrue(tipJar.isPayable)

        // Locked object: PAY_HIDE (-1) on custom amount AND all 4 buttons -> non-payable
        val locked = ObjectPayPrice(
            objectId = obj,
            defaultPayPrice = ObjectPayPrice.PAY_HIDE,
            rawButtons = listOf(
                ObjectPayPrice.PAY_HIDE,
                ObjectPayPrice.PAY_HIDE,
                ObjectPayPrice.PAY_HIDE,
                ObjectPayPrice.PAY_HIDE,
            ),
        )
        assertFalse(locked.allowCustomAmount)
        assertTrue(locked.visiblePresetButtons.isEmpty())
        assertFalse(locked.isPayable)
    }

    @Test
    fun objectPropertiesFamilyAndMoneyBalanceTransactionInfoDecodeCleanly() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val objectId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()

        val req = Messages.requestObjectPropertiesFamily(agentId, sessionId, objectId, 0x1234L)
        assertEquals(Msg.RequestObjectPropertiesFamily, req.id)
        val reqReader = WireReader(req.body)
        assertEquals(agentId, reqReader.uuid())
        assertEquals(sessionId, reqReader.uuid())
        assertEquals(0x1234L, reqReader.u32())
        assertEquals(objectId, reqReader.uuid())

        val famBody = WireWriter()
            .u32(0x1234L)
            .uuid(objectId)
            .uuid(ownerId)
            .uuid(UUID(0, 0))
            .also { w -> repeat(5) { w.u32(0x7FFFFFFFL) } }
            .s32(75)
            .u8(2)
            .s32(0)
            .u32(0)
            .uuid(ownerId)
            .str1("Crystal Tip Jar")
            .str1("Thank you for supporting live music!")
            .toByteArray()
        val famRaw = PacketCodec.decode(PacketCodec.encode(2, 0, Msg.ObjectPropertiesFamily, famBody))
        val fam = Messages.parse(famRaw.messageId, famRaw.body) as Incoming.ObjectPropertiesFamily
        assertEquals(objectId, fam.objectId)
        assertEquals(ownerId, fam.ownerId)
        assertEquals(UUID(0, 0), fam.groupId)
        assertEquals("Crystal Tip Jar", fam.name)
        assertEquals("Thank you for supporting live music!", fam.description)

        // MoneyBalanceReply with full TransactionInfo block
        val txId = UUID.randomUUID()
        val destId = UUID.randomUUID()
        val balBody = WireWriter()
            .uuid(agentId)
            .uuid(txId)
            .bool(true)
            .s32(950)
            .s32(0)
            .s32(0)
            .str1("You paid L$50 to Friendly Pal.")
            .s32(PaymentValidator.TRANS_GIFT)
            .uuid(agentId)
            .bool(false)
            .uuid(destId)
            .bool(false)
            .s32(50)
            .str1("Concert tip")
            .toByteArray()
        val mbRaw = PacketCodec.decode(PacketCodec.encode(3, 0, Msg.MoneyBalanceReply, balBody))
        val mb = Messages.parse(mbRaw.messageId, mbRaw.body) as Incoming.MoneyBalance
        assertEquals(txId, mb.transactionId)
        assertTrue(mb.success)
        assertEquals(950, mb.balance)
        assertEquals("You paid L$50 to Friendly Pal.", mb.description)
        assertEquals(PaymentValidator.TRANS_GIFT, mb.transactionType)
        assertEquals(agentId, mb.sourceId)
        assertEquals(destId, mb.destId)
        assertEquals(50, mb.amount)
        assertEquals("Concert tip", mb.itemDescription)

        // Legacy short MoneyBalanceReply without TransactionInfo still decodes without throwing
        val shortBody = WireWriter()
            .uuid(agentId)
            .uuid(UUID(0, 0))
            .bool(true)
            .s32(420)
            .s32(0)
            .s32(0)
            .str1("")
            .toByteArray()
        val shortRaw = PacketCodec.decode(PacketCodec.encode(4, 0, Msg.MoneyBalanceReply, shortBody))
        val shortMb = Messages.parse(shortRaw.messageId, shortRaw.body) as Incoming.MoneyBalance
        assertEquals(420, shortMb.balance)
        assertEquals(0, shortMb.amount)
    }

    @Test
    fun validatorRejectsNonPositiveDecimalsOverflowOverBalanceAndHiddenCustomInput() {
        val self = UUID.randomUUID()
        val other = UUID.randomUUID()

        assertNull(PaymentValidator.parsePositiveAmount(""))
        assertNull(PaymentValidator.parsePositiveAmount("0"))
        assertNull(PaymentValidator.parsePositiveAmount("-5"))
        assertNull(PaymentValidator.parsePositiveAmount("12.5"))
        assertNull(PaymentValidator.parsePositiveAmount("999999999999999"))
        assertEquals(1, PaymentValidator.parsePositiveAmount("1"))
        assertEquals(250, PaymentValidator.parsePositiveAmount(" 250 "))

        assertEquals(
            PaymentValidationResult.EmptyAmount,
            PaymentValidator.validate(null, rawInputEmpty = true, currentBalance = 500, isResident = true, targetId = other, selfId = self),
        )
        assertEquals(
            PaymentValidationResult.InvalidAmount,
            PaymentValidator.validate(0, rawInputEmpty = false, currentBalance = 500, isResident = true, targetId = other, selfId = self),
        )
        assertEquals(
            PaymentValidationResult.InvalidAmount,
            PaymentValidator.validate(-10, rawInputEmpty = false, currentBalance = 500, isResident = true, targetId = other, selfId = self),
        )
        assertEquals(
            PaymentValidationResult.BalanceUnavailable,
            PaymentValidator.validate(10, rawInputEmpty = false, currentBalance = null, isResident = true, targetId = other, selfId = self),
        )
        assertEquals(
            PaymentValidationResult.InsufficientBalance(available = 100, requested = 101),
            PaymentValidator.validate(101, rawInputEmpty = false, currentBalance = 100, isResident = true, targetId = other, selfId = self),
        )
        assertEquals(
            PaymentValidationResult.SelfTransferNotAllowed,
            PaymentValidator.validate(10, rawInputEmpty = false, currentBalance = 500, isResident = true, targetId = self, selfId = self),
        )

        val fixedVendor = ObjectPayPrice(other, defaultPayPrice = ObjectPayPrice.PAY_HIDE, rawButtons = listOf(75, -1, -1, -1))
        assertEquals(
            PaymentValidationResult.CustomAmountHidden,
            PaymentValidator.validate(
                amount = 75,
                rawInputEmpty = false,
                currentBalance = 500,
                isResident = false,
                targetId = other,
                selfId = self,
                payPrice = fixedVendor,
                usingCustomInput = true,
            ),
        )
        assertEquals(
            PaymentValidationResult.Valid(75),
            PaymentValidator.validate(
                amount = 75,
                rawInputEmpty = false,
                currentBalance = 500,
                isResident = false,
                targetId = other,
                selfId = self,
                payPrice = fixedVendor,
                usingCustomInput = false,
            ),
        )

        // Multi-byte UTF-8 truncation never splits a 4-byte emoji or exceeds 254 bytes
        val longEmoji = "💎".repeat(100) // 400 UTF-8 bytes
        val sanitized = PaymentValidator.sanitizeDescription(longEmoji)
        val encodedBytes = sanitized.toByteArray(Charsets.UTF_8)
        assertTrue(encodedBytes.size <= PaymentValidator.MAX_DESCRIPTION_BYTES)
        assertEquals(252, encodedBytes.size) // 63 * 4 bytes
        assertFalse(sanitized.contains('\uFFFD'))
    }

    @Test
    fun localGuardrailsBlockInvalidPaymentsBeforeAnyPacketIsTransmitted() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 99,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "",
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
            val target = UUID.randomUUID()

            // Before simulator sends MoneyBalanceReply, balance is null -> rejected locally
            val noBalance = s.submitConfirmedPayment(target, "Vendor", amount = 10, isResident = false)
            assertEquals(PaymentSubmissionResult.Rejected(PaymentValidationResult.BalanceUnavailable), noBalance)

            // Simulator reports balance = 100 L$
            sim.inject(
                Outgoing(
                    Msg.MoneyBalanceReply,
                    WireWriter().uuid(sim.agent).uuid(UUID(0, 0)).bool(true).s32(100).s32(0).s32(0).str1("").toByteArray(),
                    true,
                ),
            )
            val _ = s.balance.awaitState(what = "balance 100") { it == 100 }

            // Reject 0, negative, over-balance (101), and self-payment locally
            assertEquals(
                PaymentSubmissionResult.Rejected(PaymentValidationResult.InvalidAmount),
                s.submitConfirmedPayment(target, "Pal", amount = 0, isResident = true),
            )
            assertEquals(
                PaymentSubmissionResult.Rejected(PaymentValidationResult.InvalidAmount),
                s.submitConfirmedPayment(target, "Pal", amount = -5, isResident = true),
            )
            assertEquals(
                PaymentSubmissionResult.Rejected(PaymentValidationResult.InsufficientBalance(100, 101)),
                s.submitConfirmedPayment(target, "Pal", amount = 101, isResident = true),
            )
            assertEquals(
                PaymentSubmissionResult.Rejected(PaymentValidationResult.SelfTransferNotAllowed),
                s.submitConfirmedPayment(sim.agent, "Test Resident", amount = 10, isResident = true),
            )
            assertThrows(IllegalArgumentException::class.java) {
                s.payObject(target, amount = 500, isResident = false)
            }

            delay(120)
            // Zero MoneyTransferRequest packets were ever sent over the wire!
            assertFalse(sim.received.contains(Msg.MoneyTransferRequest))
            assertTrue(s.paymentNotices.value.isEmpty())

            s.logout()
            scope.cancel()
        }
    }

    @Test
    fun mockGridVendorPayPriceAndConfirmedPaymentsUpdateBalanceAndSessionHistory() = runBlocking {
        MockGrid().start().use { grid ->
            val vendorId = UUID.fromString("bbbbbbbb-1111-2222-3333-444444444444")
            val friendId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
            grid.payPriceConfigs[vendorId] = ObjectPayPrice.PAY_HIDE to listOf(25, 50, ObjectPayPrice.PAY_HIDE, 100)
            grid.objectMetadata[vendorId] = Triple(friendId, "Neon Synth Vendor", "Limited edition synth")

            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val login = LoginClient.login(
                http,
                LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "pay-test"),
            )
            val s = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login)
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            val _ = s.balance.awaitState(what = "initial balance") { it == 1234 }

            // 1. Query PayPriceReply + ObjectPropertiesFamily + owner UUIDNameReply
            val payPrice = s.requestObjectPayPrice(vendorId)
            assertNotNull(payPrice)
            assertFalse(payPrice!!.allowCustomAmount)
            assertEquals(listOf(25, 50, 100), payPrice.visiblePresetButtons)
            val _ = s.knownNames.awaitStateValue(what = "vendor & owner names") {
                val objName = s.knownName(vendorId)
                val ownerName = s.knownObjectOwnerName(vendorId)
                if (objName == "Neon Synth Vendor" && ownerName == "Friendly Pal") objName to ownerName else null
            }

            // Custom input is blocked because vendor set PAY_HIDE on DefaultPayPrice
            val blockedCustom = s.submitConfirmedPayment(
                targetId = vendorId,
                targetName = "Neon Synth Vendor",
                amount = 50,
                isResident = false,
                usingCustomInput = true,
            )
            assertEquals(PaymentSubmissionResult.Rejected(PaymentValidationResult.CustomAmountHidden), blockedCustom)
            assertTrue(grid.moneyTransfers.isEmpty())

            // 2. Confirmed preset vendor payment (50 L$, TRANS_PAY_OBJECT = 5008)
            val vendorSent = s.submitConfirmedPayment(
                targetId = vendorId,
                targetName = "Neon Synth Vendor",
                amount = 50,
                isResident = false,
                ownerName = s.knownObjectOwnerName(vendorId),
                usingCustomInput = false,
            )
            assertTrue(vendorSent is PaymentSubmissionResult.Sent)
            val _ = s.balance.awaitState(what = "balance after vendor payment") { it == 1184 }
            assertEquals(1, grid.moneyTransfers.size)
            assertEquals(PaymentValidator.TRANS_PAY_OBJECT, grid.moneyTransfers[0].transactionType)
            assertEquals(50, grid.moneyTransfers[0].amount)
            assertEquals(vendorId, grid.moneyTransfers[0].destId)

            val confirmedVendorNotice = s.paymentNotices.awaitStateValue(what = "confirmed vendor notice") { list ->
                list.firstOrNull {
                    it.targetId == vendorId && it.status == PaymentStatus.CONFIRMED
                }
            }
            assertEquals(PaymentDirection.OUTGOING, confirmedVendorNotice.direction)
            assertEquals("Neon Synth Vendor", confirmedVendorNotice.targetName)
            assertEquals("Friendly Pal", confirmedVendorNotice.ownerName)
            assertEquals(50, confirmedVendorNotice.amount)
            assertEquals(1184, confirmedVendorNotice.balanceAfter)

            // 3. Confirmed resident gift payment (84 L$, TRANS_GIFT = 5001) with note
            val giftSent = s.submitConfirmedPayment(
                targetId = friendId,
                targetName = "Friendly Pal",
                amount = 84,
                isResident = true,
                description = "Thanks for the synth!",
                usingCustomInput = true,
            )
            assertTrue(giftSent is PaymentSubmissionResult.Sent)
            val _ = s.balance.awaitState(what = "balance after gift payment") { it == 1100 }
            assertEquals(2, grid.moneyTransfers.size)
            assertEquals(PaymentValidator.TRANS_GIFT, grid.moneyTransfers[1].transactionType)
            assertEquals("Thanks for the synth!", grid.moneyTransfers[1].description)

            // 4. Refreshing balance explicitly via MoneyBalanceRequest updates balance when grid balance changes
            val seqBeforeChange = s.balanceReplySequence.value
            grid.currentBalance = 1500
            s.refreshBalance()
            val _ = s.balance.awaitState(what = "refreshed balance 1500") { it == 1500 }
            val seqAfterChange = s.balanceReplySequence.awaitState(what = "balanceReplySequence after change") { it > seqBeforeChange }

            // 5. Refreshing balance when the amount is unchanged still advances balanceReplySequence
            s.refreshBalance()
            val seqAfterSameBalance = s.balanceReplySequence.awaitState(what = "balanceReplySequence after identical balance") { it > seqAfterChange }
            assertEquals(1500, s.balance.value)
            assertTrue("balanceReplySequence must be strictly monotonic", seqAfterSameBalance > seqAfterChange)

            s.logout()
            scope.cancel()
        }
    }

    @Test
    fun groupOwnedObjectResolvesGroupOwnerNameForPaymentConfirmation() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 101,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "",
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
            val vendorId = UUID.randomUUID()
            val groupId = UUID.randomUUID()

            // Simulator reports group-owned object via ObjectPropertiesFamily (OwnerID = nil, GroupID = groupId)
            val famBody = WireWriter()
                .u32(0L)
                .uuid(vendorId)
                .uuid(UUID(0, 0))
                .uuid(groupId)
                .also { w -> repeat(5) { w.u32(0x7FFFFFFFL) } }
                .s32(0)
                .u8(0)
                .s32(0)
                .u32(0)
                .uuid(groupId)
                .str1("Guild Donation Box")
                .str1("Supports region tier")
                .toByteArray()
            sim.inject(Outgoing(Msg.ObjectPropertiesFamily, famBody, true))
            val _ = s.objectOwners.awaitState(what = "objectOwners populated") { vendorId in it }
            val _ = s.groupOwnedObjects.awaitState(what = "groupOwnedObjects populated") { vendorId in it }
            assertEquals("Group-owned", s.knownObjectOwnerName(vendorId))

            // Once UUIDGroupNameReply arrives, knownObjectOwnerName resolves "<Group Name> (Group)"
            val groupReply = WireWriter()
                .u8(1)
                .uuid(groupId)
                .str1("Creators Guild")
                .toByteArray()
            sim.inject(Outgoing(Msg.UUIDGroupNameReply, groupReply, true))
            // Follow with an ordered UUIDNameReply barrier so knownNames emits once UUIDGroupNameReply is processed.
            val barrierId = UUID.randomUUID()
            val barrierReply = WireWriter()
                .u8(1)
                .uuid(barrierId)
                .str1("Sync")
                .str1("Barrier")
                .toByteArray()
            sim.inject(Outgoing(Msg.UUIDNameReply, barrierReply, true))
            val _ = s.knownNames.awaitState(what = "UUIDGroupNameReply barrier") { barrierId in it }
            assertEquals("Creators Guild (Group)", s.knownObjectOwnerName(vendorId))
            assertEquals("Guild Donation Box", s.knownNames.value[vendorId])

            s.logout()
            scope.cancel()
        }
    }

    @Test
    fun meshUploadQuoteParsesDynamicPriceFreeOpenSimAndExpiredUploader() = runBlocking {
        assertTrue("Caps.WANTED must request MeshUploadFlag", "MeshUploadFlag" in Caps.WANTED)

        val expectedAssetId = UUID.fromString("99999999-aaaa-bbbb-cccc-dddddddddddd")
        var nextQuotePrice = 27
        var uploaderStatus = 200

        val http = FakeHttp { url, _ ->
            when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "NewFileAgentInventory" to "http://sim.test/cap/upload",
                            "MeshUploadFlag" to "http://sim.test/cap/mesh_flag",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/cap/upload" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "state" to "upload",
                            "uploader" to "http://sim.test/cap/uploader/once",
                            "upload_price" to nextQuotePrice,
                            "resource_cost" to 3.5,
                            "mesh_streaming_cost" to 2.1,
                            "physics_cost" to 1.4,
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/cap/uploader/once" -> if (uploaderStatus == 200) {
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "new_asset" to expectedAssetId,
                            ),
                        ).toByteArray(),
                    )
                } else {
                    HttpResponse(uploaderStatus, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 102,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "http://sim.test/seed",
                    firstName = "Mesh",
                    lastName = "Builder",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )
            val _ = s.capabilities.awaitState(what = "upload capability loaded") { s.hasUploadCapability() }

            // 1. Dynamic mesh fee quote (L$27) does NOT upload bytes yet and does NOT hardcode 10
            val meshBytes = byteArrayOf(1, 2, 3, 4, 5)
            val quote = s.requestMeshUploadQuote(name = "Sculpted Chair", llMeshBytes = meshBytes)
            assertEquals(27, quote.uploadPrice)
            assertEquals("http://sim.test/cap/uploader/once", quote.uploaderUrl)
            assertEquals(3.5, quote.resourceCost ?: 0.0, 1e-6)
            assertEquals(2.1, quote.downloadCost ?: 0.0, 1e-6)
            assertEquals(1.4, quote.physicsCost ?: 0.0, 1e-6)
            assertFalse(
                "Quoting must not POST raw bytes to uploader URL yet",
                http.requests.any { it.first == "http://sim.test/cap/uploader/once" },
            )
            val quoteReqBody = http.requests.last { it.first == "http://sim.test/cap/upload" }.second
            val quoteReqMap = Llsd.parseXml(quoteReqBody.toByteArray(Charsets.UTF_8)).asLlsdMap()!!
            assertNull("Mesh quote must not hardcode expected_upload_cost = 10", quoteReqMap["expected_upload_cost"])

            // 2. Confirmed upload commits directly to the quoted uploaderUrl without re-quoting
            val uploaded = s.uploadMeshModel(name = "Sculpted Chair", llMeshBytes = meshBytes, quote = quote)
            assertEquals(expectedAssetId, uploaded.assetId)
            assertEquals(1, http.requests.count { it.first == "http://sim.test/cap/upload" })
            assertEquals(1, http.requests.count { it.first == "http://sim.test/cap/uploader/once" })

            // 3. Free OpenSimulator grid returning upload_price = 0 preserves 0 instead of falling back to 10
            nextQuotePrice = 0
            val freeQuote = s.requestMeshUploadQuote(name = "OpenSim Crate", llMeshBytes = meshBytes)
            assertEquals(0, freeQuote.uploadPrice)

            // 4. Expired uploader URL (HTTP 410) throws UploadQuoteExpiredException
            uploaderStatus = 410
            val expiredError = runCatching {
                s.completeAssetUpload(freeQuote, meshBytes)
            }.exceptionOrNull()
            assertTrue(
                "Expected UploadQuoteExpiredException on HTTP 410, got $expiredError",
                expiredError is UploadQuoteExpiredException,
            )

            s.logout()
            scope.cancel()
        }
    }
}
