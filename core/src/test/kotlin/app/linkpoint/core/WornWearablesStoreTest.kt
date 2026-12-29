package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class WornWearablesStoreTest {

    private fun wearable(
        type: WearableType,
        name: String = type.label,
        itemId: UUID = UUID.randomUUID(),
        assetId: UUID = UUID.randomUUID(),
    ): WornWearable = WornWearable(
        wearableType = type,
        itemId = itemId,
        assetId = assetId,
        name = name,
    )

    @Test
    fun readOnlyStateFlowsExposeCommittedWearablesAndSyncState() {
        val store = WornWearablesStore()
        assertFalse("wornWearables must be exposed as a read-only StateFlow", store.wornWearables is MutableStateFlow<*>)
        assertFalse("wearablesSynced must be exposed as a read-only StateFlow", store.wearablesSynced is MutableStateFlow<*>)
        assertTrue(store.wornWearables.value.isEmpty())
        assertFalse(store.isSyncedFromServer)
        assertFalse(store.wearablesSynced.value)
        assertEquals(1L, store.currentSerial())

        val shape = wearable(WearableType.SHAPE, "Base Shape")
        val triggerLegacy = store.applyServerUpdate(
            serialNum = 5L,
            isCircuitConnected = true,
        ) {
            mapOf(WearableType.SHAPE to listOf(shape))
        }

        assertTrue(triggerLegacy)
        assertTrue(store.isSyncedFromServer)
        assertTrue(store.wearablesSynced.value)
        assertEquals(mapOf(WearableType.SHAPE to listOf(shape)), store.wornWearables.value)
        assertEquals(6L, store.currentSerial())
    }

    @Test
    fun applyServerUpdateRejectsStaleSerialsAndHandlesDeferredInitialSyncAndRegionChange() {
        val store = WornWearablesStore()
        val shape1 = wearable(WearableType.SHAPE, "Shape 1")
        val shape2 = wearable(WearableType.SHAPE, "Shape 2")
        val shape3 = wearable(WearableType.SHAPE, "Shape 3")

        // Early AgentWearablesUpdate before CONNECTED defers legacy sync until resolveInitialSyncAction.
        val earlyTrigger = store.applyServerUpdate(serialNum = 10L, isCircuitConnected = false) {
            mapOf(WearableType.SHAPE to listOf(shape1))
        }
        assertFalse(earlyTrigger)
        assertTrue(store.isSyncedFromServer)
        assertEquals(11L, store.currentSerial())

        val initialDecision = store.resolveInitialSyncAction { true }
        assertFalse(initialDecision.sendWearablesRequest)
        assertTrue(initialDecision.triggerDeferredWearablesSync)

        // Second call has no pending deferred sync.
        val secondDecision = store.resolveInitialSyncAction { true }
        assertFalse(secondDecision.sendWearablesRequest)
        assertFalse(secondDecision.triggerDeferredWearablesSync)

        // Stale serial (< 10) must be ignored without invoking buildWearables.
        var builderInvoked = false
        val staleApplied = store.applyServerUpdate(serialNum = 9L, isCircuitConnected = true) {
            builderInvoked = true
            mapOf(WearableType.SHAPE to listOf(shape2))
        }
        assertFalse(staleApplied)
        assertFalse(builderInvoked)
        assertEquals(listOf(shape1), store.wornWearables.value[WearableType.SHAPE])

        // After region change, serial tracking resets so a lower serial from the new sim is accepted.
        store.resetServerSerialForRegionChange()
        val newRegionApplied = store.applyServerUpdate(serialNum = 2L, isCircuitConnected = true) {
            mapOf(WearableType.SHAPE to listOf(shape3))
        }
        assertTrue(newRegionApplied)
        assertEquals(listOf(shape3), store.wornWearables.value[WearableType.SHAPE])
        // Outgoing wearableSerial never regresses.
        assertEquals(11L, store.currentSerial())
    }

    @Test
    fun unsyncedLocalMutationDoesNotTransmitOrAdvanceSerial() {
        val store = WornWearablesStore()
        val transmitted = CopyOnWriteArrayList<Map<WearableType, List<WornWearable>>>()
        val shirt = wearable(WearableType.SHIRT, "Shirt")

        val _ = store.updateAndTransmit(transmit = { snap ->
            transmitted.add(snap)
            true
        }) { current ->
            current + (WearableType.SHIRT to listOf(shirt))
        }

        assertEquals(listOf(shirt), store.wornWearables.value[WearableType.SHIRT])
        assertTrue("Must not transmit before server sync", transmitted.isEmpty())
        assertEquals(1L, store.currentSerial())
    }

    @Test
    fun resetAtomicallyClearsStateFlagsAndSerial() {
        val store = WornWearablesStore()
        val shape = wearable(WearableType.SHAPE, "Shape")
        val _ = store.applyServerUpdate(serialNum = 41L, isCircuitConnected = true) {
            mapOf(WearableType.SHAPE to listOf(shape))
        }
        assertEquals(42L, store.currentSerial())
        assertTrue(store.isSyncedFromServer)
        assertTrue(store.wearablesSynced.value)

        store.reset()

        assertTrue(store.wornWearables.value.isEmpty())
        assertFalse(store.isSyncedFromServer)
        assertFalse(store.wearablesSynced.value)
        assertEquals(1L, store.currentSerial())

        // Serial 0 is accepted after reset.
        val shapeAfter = wearable(WearableType.SHAPE, "New Session Shape")
        val applied = store.applyServerUpdate(serialNum = 0L, isCircuitConnected = true) {
            mapOf(WearableType.SHAPE to listOf(shapeAfter))
        }
        assertTrue(applied)
        assertEquals(listOf(shapeAfter), store.wornWearables.value[WearableType.SHAPE])
    }

    @Test
    fun concurrentLocalMutationsPreserveAllSlotAndLayerUpdatesWithoutLostWrites() {
        val store = WornWearablesStore()
        val baseShape = wearable(WearableType.SHAPE, "Base Shape")
        val _ = store.applyServerUpdate(serialNum = 1L, isCircuitConnected = true) {
            mapOf(WearableType.SHAPE to listOf(baseShape))
        }

        val distinctSlots = listOf(
            WearableType.SHIRT,
            WearableType.PANTS,
            WearableType.SHOES,
            WearableType.SOCKS,
            WearableType.JACKET,
            WearableType.GLOVES,
            WearableType.UNDERSHIRT,
            WearableType.UNDERPANTS,
            WearableType.SKIRT,
            WearableType.ALPHA,
            WearableType.UNIVERSAL,
        )
        val expectedBySlot = distinctSlots.associateWith { wearable(it, "Item-${it.name}") }
        val expectedTattoos = (1..12).map { wearable(WearableType.TATTOO, "Tattoo-$it") }

        val totalTasks = distinctSlots.size + expectedTattoos.size
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(totalTasks)
        val failure = AtomicReference<Throwable?>(null)
        val pool = Executors.newFixedThreadPool(8)
        val transmittedCount = AtomicInteger(0)

        try {
            for ((slot, item) in expectedBySlot) {
                val _ = pool.submit {
                    try {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        val _ = store.updateAndTransmit(transmit = {
                            transmittedCount.incrementAndGet()
                            true
                        }) { current ->
                            val updated = LinkedHashMap(current)
                            updated[slot] = listOf(item)
                            updated
                        }
                    } catch (t: Throwable) {
                        val _ = failure.compareAndSet(null, t)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            for (tattoo in expectedTattoos) {
                val _ = pool.submit {
                    try {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        val _ = store.updateAndTransmit(transmit = {
                            transmittedCount.incrementAndGet()
                            true
                        }) { current ->
                            val updated = LinkedHashMap(current)
                            updated[WearableType.TATTOO] = current[WearableType.TATTOO].orEmpty() + tattoo
                            updated
                        }
                    } catch (t: Throwable) {
                        val _ = failure.compareAndSet(null, t)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            startGate.countDown()
            assertTrue("Concurrent mutations did not finish in time", doneLatch.await(15, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent mutation failed", it) }

            val finalState = store.wornWearables.value
            assertEquals(listOf(baseShape), finalState[WearableType.SHAPE])
            for ((slot, item) in expectedBySlot) {
                assertEquals("Lost write for slot $slot", listOf(item), finalState[slot])
            }
            val finalTattoos = finalState[WearableType.TATTOO].orEmpty()
            assertEquals("Lost layer writes in TATTOO slot", expectedTattoos.size, finalTattoos.size)
            assertEquals(expectedTattoos.map { it.itemId }.toSet(), finalTattoos.map { it.itemId }.toSet())
            assertEquals(totalTasks, transmittedCount.get())
            assertEquals(2L + totalTasks, store.currentSerial())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun concurrentServerUpdateCofReconcileAndLocalMutationsPreserveUpdates() {
        val store = WornWearablesStore()
        val shape = wearable(WearableType.SHAPE, "Shape")
        val tattooA = wearable(WearableType.TATTOO, "Tattoo A")
        val tattooB = wearable(WearableType.TATTOO, "Tattoo B")
        val _ = store.applyServerUpdate(serialNum = 1L, isCircuitConnected = true) {
            mapOf(
                WearableType.SHAPE to listOf(shape),
                WearableType.TATTOO to listOf(tattooA, tattooB),
            )
        }

        val shirt = wearable(WearableType.SHIRT, "Concurrent Shirt")
        val pants = wearable(WearableType.PANTS, "Concurrent Pants")
        val jacket = wearable(WearableType.JACKET, "Concurrent Jacket")

        val iterations = 40
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(4)
        val failure = AtomicReference<Throwable?>(null)
        val pool = Executors.newFixedThreadPool(4)

        try {
            // Thread 1: Repeated COF reconciliations flipping tattoo order back to [tattooB, tattooA].
            val _ = pool.submit {
                try {
                    assertTrue(startGate.await(5, TimeUnit.SECONDS))
                    repeat(iterations) {
                        val _ = store.reconcileWithCof(shouldSkip = { false }) { current ->
                            val tattoos = current[WearableType.TATTOO].orEmpty()
                            if (tattoos.size == 2 && tattoos[0].itemId == tattooA.itemId) {
                                LinkedHashMap(current).apply {
                                    put(WearableType.TATTOO, listOf(tattooB, tattooA))
                                }
                            } else {
                                current
                            }
                        }
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            // Thread 2: Repeated local shape/shirt mutations.
            val _ = pool.submit {
                try {
                    assertTrue(startGate.await(5, TimeUnit.SECONDS))
                    repeat(iterations) { idx ->
                        val _ = store.updateAndTransmit(transmit = { true }) { current ->
                            val updated = LinkedHashMap(current)
                            updated[WearableType.SHIRT] = listOf(shirt.copy(name = "Shirt-$idx"))
                            updated
                        }
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            // Thread 3: Repeated local pants + jacket mutations.
            val _ = pool.submit {
                try {
                    assertTrue(startGate.await(5, TimeUnit.SECONDS))
                    repeat(iterations) { idx ->
                        val _ = store.updateAndTransmit(transmit = { true }) { current ->
                            val updated = LinkedHashMap(current)
                            updated[WearableType.PANTS] = listOf(pants.copy(name = "Pants-$idx"))
                            updated[WearableType.JACKET] = listOf(jacket.copy(name = "Jacket-$idx"))
                            updated
                        }
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            // Thread 4: Simulator AgentWearablesUpdate that preserves existing clothing slots while updating SHAPE asset.
            val _ = pool.submit {
                try {
                    assertTrue(startGate.await(5, TimeUnit.SECONDS))
                    repeat(iterations) { idx ->
                        val _ = store.applyServerUpdate(
                            serialNum = 2L + idx,
                            isCircuitConnected = true,
                        ) { existing ->
                            val merged = LinkedHashMap(existing)
                            merged[WearableType.SHAPE] = listOf(shape.copy(name = "SimShape-$idx"))
                            merged
                        }
                    }
                } catch (t: Throwable) {
                    val _ = failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            startGate.countDown()
            assertTrue(doneLatch.await(15, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent interleave failed", it) }

            val finalState = store.wornWearables.value
            assertEquals("Shirt-$iterations".replace("$iterations", "${iterations - 1}"), finalState[WearableType.SHIRT]?.singleOrNull()?.name)
            assertEquals("Pants-${iterations - 1}", finalState[WearableType.PANTS]?.singleOrNull()?.name)
            assertEquals("Jacket-${iterations - 1}", finalState[WearableType.JACKET]?.singleOrNull()?.name)
            assertEquals("SimShape-${iterations - 1}", finalState[WearableType.SHAPE]?.singleOrNull()?.name)
            assertEquals(setOf(tattooA.itemId, tattooB.itemId), finalState[WearableType.TATTOO].orEmpty().map { it.itemId }.toSet())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun outgoingTransmissionsStrictlyMatchCommitOrderUnderConcurrency() {
        val store = WornWearablesStore()
        val shape = wearable(WearableType.SHAPE, "Shape")
        val _ = store.applyServerUpdate(serialNum = 1L, isCircuitConnected = true) {
            mapOf(WearableType.SHAPE to listOf(shape))
        }

        val commitCounter = AtomicInteger(0)
        val commitOrder = CopyOnWriteArrayList<Int>()
        val transmittedOrder = CopyOnWriteArrayList<Pair<Int, Map<WearableType, List<WornWearable>>>>()

        val threads = 8
        val opsPerThread = 25
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)
        val pool = Executors.newFixedThreadPool(threads)

        try {
            for (t in 0 until threads) {
                val _ = pool.submit {
                    try {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        repeat(opsPerThread) {
                            var mySeq = -1
                            val _ = store.updateAndTransmit(
                                transmit = { snapshot ->
                                    transmittedOrder.add(mySeq to snapshot)
                                    true
                                },
                            ) { current ->
                                mySeq = commitCounter.incrementAndGet()
                                commitOrder.add(mySeq)
                                val updated = LinkedHashMap(current)
                                updated[WearableType.SHIRT] = listOf(wearable(WearableType.SHIRT, "Commit-$mySeq"))
                                updated
                            }
                        }
                    } catch (e: Throwable) {
                        val _ = failure.compareAndSet(null, e)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            startGate.countDown()
            assertTrue(doneLatch.await(15, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Ordering stress test failed", it) }

            val totalOps = threads * opsPerThread
            assertEquals(totalOps, commitOrder.size)
            assertEquals(totalOps, transmittedOrder.size)

            // Every transmission must occur in the exact same sequence as its commit,
            // and its payload must match that commit's wearable name (no earlier snapshot overtaking a newer one).
            for (i in 0 until totalOps) {
                val expectedSeq = commitOrder[i]
                val (txSeq, txSnapshot) = transmittedOrder[i]
                assertEquals("Packet $i transmitted out of commit order", expectedSeq, txSeq)
                assertEquals("Commit-$expectedSeq", txSnapshot[WearableType.SHIRT]?.singleOrNull()?.name)
            }

            // Final transmitted snapshot must exactly equal the final store state.
            assertEquals(store.wornWearables.value, transmittedOrder.last().second)
        } finally {
            pool.shutdownNow()
        }
    }

    private class WearablesFakeSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val nowWearing = CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val activitySignal = TestSignal()

        @Volatile var running = true
        private var seq = 0
        private var client: java.net.SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(4096)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1000L * 256L))
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.AgentIsNowWearing -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val n = r.u8()
                        val _ = nowWearing.add(List(n) { r.uuid() to r.u8() })
                        activitySignal.signal()
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun inject(m: Outgoing) = send(m)

        @Synchronized
        private fun send(m: Outgoing, zero: Boolean = false) {
            val dest = client ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val pkt = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            socket.send(DatagramPacket(pkt, pkt.size, dest))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(500)
        }
    }

    private fun noopHttp() = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    @Test
    fun viewerSessionConcurrentWearablesMutationsPreserveAllSlotsAndTransmitInOrder() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()

        val shape = wearable(WearableType.SHAPE, "Starter Shape")
        val skin = wearable(WearableType.SKIN, "Starter Skin")
        val hair = wearable(WearableType.HAIR, "Starter Hair")
        val eyes = wearable(WearableType.EYES, "Starter Eyes")
        val initialGloves = wearable(WearableType.GLOVES, "Initial Gloves")

        val slotsToEquip = listOf(
            WearableType.SHIRT,
            WearableType.PANTS,
            WearableType.SHOES,
            WearableType.SOCKS,
            WearableType.JACKET,
            WearableType.UNDERSHIRT,
        )
        val itemsToEquip = slotsToEquip.map { slot ->
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = clothingId,
                name = "Concurrent ${slot.label}",
                assetType = 5,
                invType = 18,
                description = "",
                assetId = UUID.randomUUID(),
                flags = slot.code,
            )
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WearablesFakeSim().use { sim ->
            val session = createTestViewerSession(
                scope = scope,
                http = noopHttp(),
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            assertFalse(
                "ViewerSession.wornWearables must be exposed as a read-only StateFlow",
                session.wornWearables is MutableStateFlow<*>,
            )
            try {
                val login = LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 42,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "",
                    firstName = "Store",
                    lastName = "Tester",
                    regionX = 256000,
                    regionY = 256000,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = rootId.toString(),
                    mfaHash = null,
                    raw = emptyMap(),
                    inventorySkeleton = listOf(
                        InventoryFolder(rootId, null, "My Inventory", 8, 1),
                        InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
                        InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                    ),
                )
                session.connect(login)
                val _ = session.state.awaitState(timeoutMs = 3_000L, what = "CONNECTED") {
                    it == ConnectionState.CONNECTED
                }

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(clothingId to itemsToEquip, cofId to emptyList()),
                    loaded = setOf(clothingId, cofId),
                )

                sim.inject(
                    Messages.agentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(shape, skin, hair, eyes, initialGloves),
                    ),
                )
                val _ = session.wornWearables.awaitState(timeoutMs = 2_000L, what = "initial wearables synced") {
                    it[WearableType.GLOVES]?.singleOrNull()?.itemId == initialGloves.itemId
                }

                // Concurrently equip 6 distinct clothing slots, take off GLOVES, and run COF reconciliation.
                val startGate = CountDownLatch(1)
                val doneLatch = CountDownLatch(itemsToEquip.size + 2)
                val failure = AtomicReference<Throwable?>(null)
                val pool = Executors.newFixedThreadPool(8)
                try {
                    for (item in itemsToEquip) {
                        val _ = pool.submit {
                            try {
                                assertTrue(startGate.await(5, TimeUnit.SECONDS))
                                val result = session.wearItemResult(item, replace = true)
                                assertTrue("Expected wearItemResult success for ${item.name}, got $result", result.isSuccess)
                            } catch (t: Throwable) {
                                val _ = failure.compareAndSet(null, t)
                            } finally {
                                doneLatch.countDown()
                            }
                        }
                    }
                    val _ = pool.submit {
                        try {
                            assertTrue(startGate.await(5, TimeUnit.SECONDS))
                            val result = session.takeOffWearableResult(WearableType.GLOVES)
                            assertTrue("Expected takeOffWearableResult success, got $result", result.isSuccess)
                        } catch (t: Throwable) {
                            val _ = failure.compareAndSet(null, t)
                        } finally {
                            doneLatch.countDown()
                        }
                    }
                    val _ = pool.submit {
                        try {
                            assertTrue(startGate.await(5, TimeUnit.SECONDS))
                            repeat(10) {
                                session.reconcileWornWearablesWithCof()
                            }
                        } catch (t: Throwable) {
                            val _ = failure.compareAndSet(null, t)
                        } finally {
                            doneLatch.countDown()
                        }
                    }

                    startGate.countDown()
                    assertTrue(doneLatch.await(15, TimeUnit.SECONDS))
                    failure.get()?.let { throw AssertionError("Concurrent ViewerSession wearable mutation failed", it) }
                } finally {
                    pool.shutdownNow()
                }

                val expectedTotalPackets = itemsToEquip.size + 1
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "all AgentIsNowWearing packets") {
                    sim.nowWearing.size >= expectedTotalPackets
                }

                // Every equipped slot must be present and GLOVES must be removed — zero lost writes.
                val finalWearables = session.wornWearables.value
                assertTrue("GLOVES should have been removed", finalWearables[WearableType.GLOVES].isNullOrEmpty())
                for ((slot, item) in slotsToEquip.zip(itemsToEquip)) {
                    assertEquals(
                        "Lost wearable update for $slot",
                        item.id,
                        finalWearables[slot]?.singleOrNull()?.itemId,
                    )
                }

                // The final AgentIsNowWearing packet on the wire must match the final committed snapshot.
                val lastPacketNonNull = sim.nowWearing.last().filter { it.first != Messages.NULL_UUID }.toSet()
                val expectedFinalPairs = finalWearables.values.flatten().map { it.itemId to it.wearableType.code }.toSet()
                assertEquals(
                    "Final AgentIsNowWearing packet must match final committed wearable snapshot",
                    expectedFinalPairs,
                    lastPacketNonNull,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
