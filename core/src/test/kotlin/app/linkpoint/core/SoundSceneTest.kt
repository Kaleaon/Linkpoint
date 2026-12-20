package app.linkpoint.core

import app.linkpoint.core.audio.*
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.scene.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SoundSceneTest {
    private class Call(val op: String, val channel: Int, val soundId: UUID? = null, val loop: Boolean = false, val left: Float = 0f, val right: Float = 0f)

    private class FakeBackend : SoundBackend {
        val calls = ArrayList<Call>()
        override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
            calls += Call("play", channel, soundId, loop, left, right)
        }
        override fun setVolume(channel: Int, left: Float, right: Float) {
            calls += Call("vol", channel, left = left, right = right)
        }
        override fun stop(channel: Int) {
            calls += Call("stop", channel)
        }
        fun plays() = calls.filter { it.op == "play" }
        fun stops() = calls.filter { it.op == "stop" }
        fun clear() = calls.clear()
    }

    private class FakeAssets : SoundAssets {
        val ready = HashSet<UUID>()
        val requested = ArrayList<UUID>()
        override fun request(soundId: UUID) {
            requested += soundId
        }
        override fun isReady(soundId: UUID) = soundId in ready
    }

    private val a = UUID.fromString("5a5a5a5a-0000-4000-8000-00000000000a")
    private val b = UUID.fromString("5a5a5a5a-0000-4000-8000-00000000000b")
    private val c = UUID.fromString("5a5a5a5a-0000-4000-8000-00000000000c")

    private val backend = FakeBackend()
    private val assets = FakeAssets()
    private var now = 1_000L
    private val sounds = SoundScene(backend, assets, { now })
    private val world = SceneStore()
    private val here = Listener(Vec3(100f, 100f, 30f), Vec3(1f, 0f, 0f))

    private fun put(spec: ObjectSpec) {
        world.process(Received(Msg.ObjectUpdate, ObjectPackets.full(spec)))
    }
    private fun emitter(local: Long, x: Float, y: Float, sound: ObjectSound, parent: Long = 0, z: Float = 30f) = put(ObjectSpec(local, position = Vec3(x, y, z), parent = parent, sound = sound))
    private fun loop(id: UUID, gain: Float = 1f, radius: Float = 0f) = ObjectSound(id, gain, SoundFlags.LOOP, radius)
    private fun once(id: UUID, gain: Float = 1f) = ObjectSound(id, gain, 0, 0f)
    private fun fullId(local: Long) = world.get(local)!!.fullId!!

    // ---- looping object sounds -----------------------------------------------------------------

    @Test fun aLoopingSoundStartsOnceItsDataIsThereAndIsPlacedInSpace() {
        emitter(1, 105f, 100f, loop(a))
        sounds.tick(here, world)
        assertTrue("nothing plays before the sound has arrived", backend.plays().isEmpty())
        assertEquals("but it is requested", listOf(a), assets.requested.distinct())

        assets.ready += a
        sounds.tick(here, world)
        val p = backend.plays().single()
        assertEquals(a, p.soundId)
        assertTrue(p.loop)
        val expected = SpatialAudio.spatialize(here, Vec3(105f, 100f, 30f), 1f)
        assertEquals(expected.left, p.left, 1e-5f)
        assertEquals(expected.right, p.right, 1e-5f)
        assertEquals(1, sounds.activeChannels)
    }

    @Test fun aRunningLoopFollowsTheListener() {
        assets.ready += a
        emitter(1, 110f, 100f, loop(a))
        sounds.tick(here, world)
        backend.clear()
        sounds.tick(Listener(Vec3(108f, 100f, 30f), Vec3(1f, 0f, 0f)), world)
        val v = backend.calls.single()
        assertEquals("vol", v.op)
        assertEquals(SpatialAudio.spatialize(Listener(Vec3(108f, 100f, 30f)), Vec3(110f, 100f, 30f), 1f).left, v.left, 1e-5f)
        assertTrue("it is no longer restarted each tick", backend.plays().isEmpty())
    }

    @Test fun turningTheListenerChangesTheMixWithoutRestarting() {
        assets.ready += a
        emitter(1, 100f, 90f, loop(a)) // 10 m to the south
        sounds.tick(Listener.atYaw(here.position, 0f), world)
        val facingEast = backend.plays().single()
        assertTrue("south is the right-hand side when facing east", facingEast.right > facingEast.left)
        backend.clear()
        sounds.tick(Listener.atYaw(here.position, Math.PI.toFloat()), world) // now facing west
        val turned = backend.calls.single()
        assertTrue("and the left when facing west", turned.left > turned.right)
    }

    @Test fun aSoundGoingOutOfRangeStopsAndComesBackWhenInRangeAgain() {
        assets.ready += a
        emitter(1, 100f, 100f, loop(a, radius = 20f))
        sounds.tick(here, world)
        assertEquals(1, sounds.activeChannels)
        sounds.tick(Listener(Vec3(160f, 100f, 30f)), world)
        assertEquals(0, sounds.activeChannels)
        assertEquals(1, backend.stops().size)
        backend.clear()
        sounds.tick(here, world)
        assertEquals("it starts again", 1, backend.plays().size)
    }

    @Test fun aKilledObjectsSoundStops() {
        assets.ready += a
        emitter(1, 101f, 100f, loop(a))
        sounds.tick(here, world)
        world.process(Received(Msg.KillObject, app.linkpoint.core.net.WireWriter().u8(1).u32(1).toByteArray()))
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
        assertEquals(1, backend.stops().size)
    }

    @Test fun theStopFlagStopsALoop() {
        assets.ready += a
        emitter(1, 101f, 100f, loop(a))
        sounds.tick(here, world)
        emitter(1, 101f, 100f, ObjectSound(a, 1f, SoundFlags.LOOP or SoundFlags.STOP, 0f))
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
    }

    @Test fun clearingTheSoundStopsIt() {
        assets.ready += a
        emitter(1, 101f, 100f, loop(a))
        sounds.tick(here, world)
        put(ObjectSpec(1, position = Vec3(101f, 100f, 30f))) // an update with no sound
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
    }

    @Test fun anObjectSwitchingSoundsSwapsTheChannel() {
        assets.ready += a
        assets.ready += b
        emitter(1, 101f, 100f, loop(a))
        sounds.tick(here, world)
        backend.clear()
        emitter(1, 101f, 100f, loop(b))
        sounds.tick(here, world)
        assertEquals(1, backend.stops().size)
        assertEquals(b, backend.plays().single().soundId)
        assertEquals(1, sounds.activeChannels)
    }

    @Test fun aLinkedChildSoundsFromItsParentsWorldPosition() {
        assets.ready += a
        put(ObjectSpec(10, position = Vec3(120f, 100f, 30f))) // root, 20 m east
        emitter(11, 0f, 0f, loop(a), parent = 10, z = 0f) // child at the root's origin
        sounds.tick(here, world)
        val p = backend.plays().single()
        assertEquals(SpatialAudio.spatialize(here, Vec3(120f, 100f, 30f), 1f).left, p.left, 1e-4f)
    }

    @Test fun anOrphanedChildWithAnUnknownParentIsSilent() {
        assets.ready += a
        emitter(11, 0f, 0f, loop(a), parent = 99)
        sounds.tick(here, world)
        assertTrue(backend.plays().isEmpty())
    }

    // ---- play-once object sounds ---------------------------------------------------------------

    @Test fun aPlayOnceObjectSoundPlaysOnceNotEveryTick() {
        assets.ready += a
        emitter(1, 101f, 100f, once(a))
        sounds.tick(here, world)
        val first = backend.plays().single()
        assertFalse(first.loop)
        sounds.onChannelFinished(first.channel)
        backend.clear()
        repeat(3) { sounds.tick(here, world) }
        assertTrue("it has played; the object still carries the sound but it must not replay", backend.plays().isEmpty())
    }

    @Test fun aPlayOnceSoundPlaysAgainAfterItWasClearedAndSetAgain() {
        assets.ready += a
        emitter(1, 101f, 100f, once(a))
        sounds.tick(here, world)
        sounds.onChannelFinished(backend.plays().single().channel)
        put(ObjectSpec(1, position = Vec3(101f, 100f, 30f)))
        sounds.tick(here, world)
        backend.clear()
        emitter(1, 101f, 100f, once(a))
        sounds.tick(here, world)
        assertEquals(1, backend.plays().size)
    }

    // ---- one-shots ---------------------------------------------------------------------------

    @Test fun aTriggeredSoundPlaysOnceAtItsPlace() {
        assets.ready += a
        sounds.onEvent(SoundEvent.Trigger(a, UUID.randomUUID(), UUID.randomUUID(), Vec3(103f, 100f, 30f), 0.5f))
        sounds.tick(here, world)
        val p = backend.plays().single()
        assertFalse(p.loop)
        assertEquals(SpatialAudio.spatialize(here, Vec3(103f, 100f, 30f), 0.5f).left, p.left, 1e-5f)
        sounds.onChannelFinished(p.channel)
        backend.clear()
        repeat(3) { sounds.tick(here, world) }
        assertTrue(backend.plays().isEmpty())
    }

    @Test fun aTriggeredSoundWaitsForItsDataThenPlays() {
        sounds.onEvent(SoundEvent.Trigger(a, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
        sounds.tick(here, world)
        assertTrue(backend.plays().isEmpty())
        assertTrue(a in assets.requested)
        now += 2_000
        assets.ready += a
        sounds.tick(here, world)
        assertEquals(1, backend.plays().size)
    }

    @Test fun aTriggeredSoundWhoseDataNeverComesIsDroppedNotPlayedLate() {
        sounds.onEvent(SoundEvent.Trigger(a, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
        sounds.tick(here, world)
        now += SoundScene.ONE_SHOT_PATIENCE_MS + 1
        assets.ready += a
        sounds.tick(here, world)
        assertTrue("a bang that arrives long after the event is worse than none", backend.plays().isEmpty())
    }

    @Test fun aTriggeredSoundOutOfEarshotIsDiscarded() {
        assets.ready += a
        sounds.onEvent(SoundEvent.Trigger(a, UUID.randomUUID(), UUID.randomUUID(), Vec3(250f, 250f, 30f), 1f))
        sounds.tick(here, world)
        sounds.tick(Listener(Vec3(250f, 249f, 30f)), world) // we walk up to where it went off
        assertTrue(backend.plays().isEmpty())
    }

    @Test fun twoTriggersOfTheSameSoundBothPlay() {
        assets.ready += a
        repeat(2) { sounds.onEvent(SoundEvent.Trigger(a, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f)) }
        sounds.tick(here, world)
        assertEquals(2, backend.plays().size)
        assertEquals(2, backend.plays().map { it.channel }.toSet().size)
    }

    // ---- attached-sound messages ---------------------------------------------------------------

    @Test fun anAttachedSoundMessagePlaysAtTheObjectsPosition() {
        assets.ready += a
        put(ObjectSpec(5, position = Vec3(104f, 100f, 30f)))
        sounds.onEvent(SoundEvent.Attached(a, fullId(5), 0.7f, SoundFlags.LOOP))
        sounds.tick(here, world)
        val p = backend.plays().single()
        assertTrue(p.loop)
        assertEquals(SpatialAudio.spatialize(here, Vec3(104f, 100f, 30f), 0.7f).left, p.left, 1e-5f)
    }

    @Test fun anAttachedStopMessageStopsIt() {
        assets.ready += a
        put(ObjectSpec(5, position = Vec3(104f, 100f, 30f)))
        sounds.onEvent(SoundEvent.Attached(a, fullId(5), 1f, SoundFlags.LOOP))
        sounds.tick(here, world)
        sounds.onEvent(SoundEvent.Attached(a, fullId(5), 1f, SoundFlags.STOP))
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
    }

    @Test fun anAttachedSoundForAnObjectNotYetSeenWaitsForIt() {
        assets.ready += a
        val future = UUID(0x1234, 6) // the id ObjectSpec(6) will get
        sounds.onEvent(SoundEvent.Attached(a, future, 1f, SoundFlags.LOOP))
        sounds.tick(here, world)
        assertTrue(backend.plays().isEmpty())
        now += SoundScene.ATTACHED_WAIT_TIMEOUT_MS // still within 60-second wait window
        put(ObjectSpec(6, position = Vec3(103f, 100f, 30f)))
        sounds.tick(here, world)
        assertEquals(1, backend.plays().size)
    }

    @Test fun aResolvedAttachedSoundIsEvictedImmediatelyAfterKillObject() {
        assets.ready += a
        put(ObjectSpec(7, position = Vec3(103f, 100f, 30f)))
        val id = fullId(7)
        sounds.onEvent(SoundEvent.Attached(a, id, 1f, SoundFlags.LOOP))
        sounds.onEvent(SoundEvent.GainChange(id, 0.25f))
        sounds.tick(here, world)
        assertEquals(1, backend.plays().size)
        assertEquals(1, sounds.activeChannels)

        // KillObject removes the object; next tick must stop the channel and evict the attached entry + gain change
        world.process(Received(Msg.KillObject, app.linkpoint.core.net.WireWriter().u8(1).u32(7).toByteArray()))
        backend.clear()
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
        assertEquals(1, backend.stops().size)

        // If the same object UUID reappears later without a new AttachedSound, the evicted entry must not replay
        backend.clear()
        put(ObjectSpec(7, position = Vec3(103f, 100f, 30f)))
        sounds.tick(here, world)
        assertTrue("evicted attached sound must not replay when object reappears", backend.plays().isEmpty())

        // A fresh sound on the object must use its own gain (stale gainChange was cleared on eviction)
        emitter(7, 103f, 100f, loop(a, gain = 1f))
        sounds.tick(here, world)
        val expectedFull = SpatialAudio.spatialize(here, Vec3(103f, 100f, 30f), 1f).left
        assertEquals(expectedFull, backend.plays().single().left, 1e-5f)
    }

    @Test fun anUnseenAttachedSoundExpiresAfterSixtySecondsAndClearsGainChanges() {
        assets.ready += a
        val future = UUID(0x1234, 8) // the id ObjectSpec(8) will get
        sounds.onEvent(SoundEvent.Attached(a, future, 1f, SoundFlags.LOOP))
        sounds.onEvent(SoundEvent.GainChange(future, 0.2f))
        sounds.tick(here, world)
        assertTrue(backend.plays().isEmpty())

        // Advance past the 60-second expiration threshold and tick so the unseen entry expires
        now += SoundScene.ATTACHED_WAIT_TIMEOUT_MS + 1
        sounds.tick(here, world)
        assertTrue(backend.plays().isEmpty())

        // Object arrives after expiration: expired AttachedSound must not play
        put(ObjectSpec(8, position = Vec3(103f, 100f, 30f)))
        sounds.tick(here, world)
        assertTrue("expired attached sound must not play when object arrives late", backend.plays().isEmpty())

        // Subsequent object sound must not inherit the expired GainChange
        emitter(8, 103f, 100f, loop(a, gain = 1f))
        sounds.tick(here, world)
        val expectedFull = SpatialAudio.spatialize(here, Vec3(103f, 100f, 30f), 1f).left
        assertEquals(expectedFull, backend.plays().single().left, 1e-5f)
    }

    @Test fun aGainChangeAdjustsAPlayingSound() {
        assets.ready += a
        emitter(1, 102f, 100f, loop(a))
        sounds.tick(here, world)
        val full = backend.plays().single().left
        backend.clear()
        sounds.onEvent(SoundEvent.GainChange(fullId(1), 0.25f))
        sounds.tick(here, world)
        assertEquals(full * 0.25f, backend.calls.single().left, 1e-5f)
    }

    @Test fun preloadRequestsTheSoundsWithoutPlayingThem() {
        sounds.onEvent(SoundEvent.Preload(listOf(a, b)))
        assertEquals(listOf(a, b), assets.requested)
        sounds.tick(here, world)
        assertTrue(backend.calls.isEmpty())
    }

    // ---- limits and controls -------------------------------------------------------------------

    @Test fun onlyTheLoudestSoundsGetChannels() {
        assets.ready += listOf(a, b, c)
        sounds.maxChannels = 2
        emitter(1, 110f, 100f, loop(a)) // 10 m
        emitter(2, 103f, 100f, loop(b)) // 3 m
        emitter(3, 106f, 100f, loop(c)) // 6 m
        sounds.tick(here, world)
        assertEquals(setOf(b, c), backend.plays().map { it.soundId }.toSet())
        // walk next to the first: it displaces the quietest
        backend.clear()
        sounds.tick(Listener(Vec3(109f, 100f, 30f)), world)
        assertEquals(setOf(a), backend.plays().map { it.soundId }.toSet())
        assertEquals(1, backend.stops().size)
        assertEquals(2, sounds.activeChannels)
    }

    @Test fun masterVolumeScalesEverythingAndZeroSilences() {
        assets.ready += a
        emitter(1, 102f, 100f, loop(a))
        sounds.masterVolume = 0.5f
        sounds.tick(here, world)
        val half = backend.plays().single().left
        assertEquals(SpatialAudio.spatialize(here, Vec3(102f, 100f, 30f), 1f).left * 0.5f, half, 1e-5f)
        sounds.masterVolume = 0f
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
    }

    @Test fun disablingStopsEverythingAndEnablingResumesLoops() {
        assets.ready += a
        emitter(1, 102f, 100f, loop(a))
        sounds.tick(here, world)
        sounds.enabled = false
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
        backend.clear()
        sounds.enabled = true
        sounds.tick(here, world)
        assertEquals(1, backend.plays().size)
    }

    @Test fun stopAllSilencesAndForgets() {
        assets.ready += a
        emitter(1, 102f, 100f, loop(a))
        sounds.onEvent(SoundEvent.Trigger(a, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
        sounds.tick(here, world)
        sounds.stopAll()
        assertEquals(0, sounds.activeChannels)
        backend.clear()
        world.clear()
        sounds.tick(here, world)
        assertTrue("a trigger from before stopAll must not play later", backend.plays().isEmpty())
    }

    @Test fun aFinishedChannelNumberFromTheBackendIsIgnoredIfUnknown() {
        sounds.onChannelFinished(12345) // must not throw
        assertEquals(0, sounds.activeChannels)
    }

    @Test fun slowBackendStopDoesNotBlockOnChannelFinishedAndNeverDeadlocks() {
        val localWorld = SceneStore()
        val localAssets = FakeAssets().apply {
            ready += a
            ready += b
        }
        val inSlowStop = java.util.concurrent.CountDownLatch(1)
        val allowStopFinish = java.util.concurrent.CountDownLatch(1)
        val backendLock = Any()

        lateinit var sceneUnderTest: SoundScene
        val slowBackend = object : SoundBackend {
            val active = HashSet<Int>()
            override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
                synchronized(backendLock) { active += channel }
            }
            override fun setVolume(channel: Int, left: Float, right: Float) = Unit
            override fun stop(channel: Int) {
                synchronized(backendLock) {
                    active -= channel
                    inSlowStop.countDown()
                    // Hold backendLock while another thread calls onChannelFinished: if tick() held
                    // SoundScene.lock during stop(), onChannelFinished would stall or AB-BA deadlock.
                    allowStopFinish.await(2, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
        }
        sceneUnderTest = SoundScene(slowBackend, localAssets, { now })

        // Start two one-shot sounds so tick(outOfRange) will call slowBackend.stop(...)
        localWorld.process(Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(1, position = Vec3(101f, 100f, 30f), sound = loop(a, radius = 10f)))))
        sceneUnderTest.tick(here, localWorld)
        assertEquals(1, sceneUnderTest.activeChannels)

        // Worker thread triggers backend.stop() on a thread simulating DefaultDispatcher
        val worker = Thread {
            sceneUnderTest.tick(Listener(Vec3(250f, 250f, 30f)), localWorld)
        }
        worker.start()
        assertTrue("tick() should reach backend.stop()", inSlowStop.await(2, java.util.concurrent.TimeUnit.SECONDS))

        // While worker is paused inside backend.stop() holding backendLock, main thread calls
        // onChannelFinished(); SoundScene.lock must remain uncontended and return immediately!
        val callbackDone = java.util.concurrent.CountDownLatch(1)
        val callbackThread = Thread {
            sceneUnderTest.onChannelFinished(999)
            callbackDone.countDown()
        }
        callbackThread.start()
        try {
            assertTrue(
                "onChannelFinished must not block while backend.stop() executes",
                callbackDone.await(1, java.util.concurrent.TimeUnit.SECONDS),
            )
        } finally {
            allowStopFinish.countDown()
        }
        worker.join(2000)
        callbackThread.join(2000)
        assertFalse("worker thread should have finished", worker.isAlive)
        assertFalse("callback thread should have finished", callbackThread.isAlive)
    }

    @Test fun dispatchesListenerPoseAndChannelSpatialStateAlongsideStereoFallback() {
        val poses = ArrayList<Listener>()
        val spatialUpdates = ArrayList<Pair<Int, ChannelSpatialState>>()
        val spatialBackend = object : SoundBackend {
            var plays = 0
            var volumes = 0
            override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
                plays++
            }
            override fun setVolume(channel: Int, left: Float, right: Float) {
                volumes++
            }
            override fun stop(channel: Int) = Unit
            override fun setListenerPose(listener: Listener) {
                poses += listener
            }
            override fun setChannelSpatial(channel: Int, spatial: ChannelSpatialState) {
                spatialUpdates += channel to spatial
            }
        }
        val localAssets = FakeAssets().apply { ready += a }
        val localScene = SoundScene(spatialBackend, localAssets, { now })
        val localWorld = SceneStore()
        localWorld.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(ObjectSpec(1, position = Vec3(100f, 95f, 32f), sound = loop(a))),
            ),
        )

        localScene.tick(here, localWorld)
        assertEquals(1, spatialBackend.plays)
        assertEquals(1, poses.size)
        assertEquals(here, poses.single())
        val firstSpatial = spatialUpdates.single().second
        assertEquals(Vec3(100f, 95f, 32f), firstSpatial.worldPosition)
        assertEquals(5f, firstSpatial.relativeRight, 1e-4f)
        assertEquals(0f, firstSpatial.relativeForward, 1e-4f)
        assertEquals(2f, firstSpatial.relativeUp, 1e-4f)

        // Turn the listener 180 degrees to face west: the same south emitter moves to the left (-5).
        val facingWest = Listener.atYaw(here.position, Math.PI.toFloat())
        localScene.tick(facingWest, localWorld)
        assertEquals(1, spatialBackend.volumes)
        assertEquals(2, poses.size)
        assertEquals(facingWest, poses.last())
        val turnedSpatial = spatialUpdates.last().second
        assertEquals(-5f, turnedSpatial.relativeRight, 1e-3f)
        assertEquals(2f, turnedSpatial.relativeUp, 1e-3f)
    }

    @Test fun pauseStopsActiveChannelsSuppressesFetchesAndShotsAndResumeRestoresLoops() {
        assets.ready += a
        assets.ready += b
        emitter(1, 102f, 100f, loop(a))
        put(ObjectSpec(2, position = Vec3(103f, 100f, 30f)))
        val attachedObjId = fullId(2)
        sounds.onEvent(SoundEvent.Attached(b, attachedObjId, 0.8f, SoundFlags.LOOP))
        sounds.onEvent(SoundEvent.GainChange(attachedObjId, 0.4f))
        sounds.tick(here, world)
        assertEquals(2, sounds.activeChannels)
        assertEquals(2, sounds.activeSources.size)

        backend.clear()
        assets.requested.clear()

        // Pause: stops all active channels, clears shots and activeSources.
        sounds.pause()
        assertEquals(0, sounds.activeChannels)
        assertTrue(sounds.activeSources.isEmpty())
        assertEquals(0, sounds.pendingShotCount)
        assertEquals(2, backend.stops().size)

        // While paused, Trigger, Attached, and Preload must emit zero assets.request() calls
        // and leave shots empty, while preserving attached & gainChange metadata.
        val uncachedTrigger = UUID.randomUUID()
        val uncachedAttached = UUID.randomUUID()
        val uncachedPreload = UUID.randomUUID()
        put(ObjectSpec(3, position = Vec3(104f, 100f, 30f)))
        val attachedWhilePausedObjId = fullId(3)

        sounds.onEvent(SoundEvent.Trigger(uncachedTrigger, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
        sounds.onEvent(SoundEvent.Attached(uncachedAttached, attachedWhilePausedObjId, 0.9f, SoundFlags.LOOP))
        sounds.onEvent(SoundEvent.GainChange(attachedWhilePausedObjId, 0.5f))
        sounds.onEvent(SoundEvent.Preload(listOf(uncachedPreload)))

        assertTrue("paused scene must emit zero SoundFetcher.request() calls", assets.requested.isEmpty())
        assertEquals("paused scene must keep shots empty", 0, sounds.pendingShotCount)

        // A stray tick while paused must also not play or request anything.
        backend.clear()
        sounds.tick(here, world)
        assertTrue(backend.plays().isEmpty())
        assertTrue(assets.requested.isEmpty())

        // Resume: looping object sound and previously attached sound restore on the first foreground tick,
        // and the newly attached sound from while paused is requested/played without playing dropped triggers.
        assets.ready += uncachedAttached
        backend.clear()
        sounds.resume()
        sounds.tick(here, world)

        val resumedIds = backend.plays().map { it.soundId }.toSet()
        assertEquals(setOf(a, b, uncachedAttached), resumedIds)
        assertEquals(3, sounds.activeChannels)
        assertEquals(3, sounds.activeSources.size)
        assertFalse("dropped trigger must not play on resume", uncachedTrigger in resumedIds)
        assertFalse("dropped trigger must not be requested on resume", uncachedTrigger in assets.requested)
        assertFalse("dropped preload must not be requested on resume", uncachedPreload in assets.requested)
    }

    // ---- sound UUID blacklisting, rolling history, stop actions, and deduplication -------------

    @Test fun blacklistedSoundUuidIsBlockedInObjectAttachedAndOneShotAndStopsActiveChannelOnNextTick() {
        val blacklisted = HashSet<UUID>()
        val localSounds = SoundScene(
            backend = backend,
            assets = assets,
            clock = { now },
            blacklistedSoundIds = { blacklisted.toSet() },
        )
        assets.ready += listOf(a, b, c)

        // Start a looping object sound, then blacklist it: next tick stops it immediately.
        emitter(1, 102f, 100f, loop(a))
        localSounds.tick(here, world)
        assertEquals(1, localSounds.activeChannels)
        assertEquals(1, backend.plays().size)

        blacklisted += a
        backend.clear()
        localSounds.tick(here, world)
        assertEquals(0, localSounds.activeChannels)
        assertEquals(1, backend.stops().size)
        assertTrue(backend.plays().isEmpty())

        // Blacklisted Attached sound and Trigger one-shot never play or request assets.
        blacklisted += b
        blacklisted += c
        val uncachedBlacklisted = UUID.randomUUID()
        blacklisted += uncachedBlacklisted
        assets.requested.clear()

        put(ObjectSpec(2, position = Vec3(103f, 100f, 30f)))
        localSounds.onEvent(SoundEvent.Attached(b, fullId(2), 1f, SoundFlags.LOOP))
        localSounds.onEvent(SoundEvent.Trigger(c, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
        localSounds.onEvent(SoundEvent.Trigger(uncachedBlacklisted, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
        localSounds.onEvent(SoundEvent.Preload(listOf(uncachedBlacklisted)))
        localSounds.tick(here, world)

        assertEquals(0, localSounds.activeChannels)
        assertTrue("blacklisted sounds must never play", backend.plays().isEmpty())
        assertFalse("blacklisted sound must not be requested", uncachedBlacklisted in assets.requested)

        // Removing a from blacklist allows the looping sound to resume on the next tick.
        val _ = blacklisted.remove(a)
        localSounds.tick(here, world)
        assertEquals(1, localSounds.activeChannels)
        assertEquals(a, backend.plays().single().soundId)
    }

    @Test fun rollingHistoryRecordsObjectAttachedAndOneShotSoundsAndRetainsFinishedOneShot() {
        assets.ready += listOf(a, b, c)

        // 1. Object looping sound
        emitter(1, 105f, 100f, loop(a))
        sounds.tick(here, world)

        // 2. Attached sound on an object
        now += 1_000L
        put(ObjectSpec(2, position = Vec3(103f, 100f, 30f)))
        sounds.onEvent(SoundEvent.Attached(b, fullId(2), 0.9f, SoundFlags.LOOP))
        sounds.tick(here, world)

        // 3. One-shot Trigger from an avatar (objectId == ownerId)
        now += 1_000L
        val avatarId = UUID.randomUUID()
        sounds.onEvent(SoundEvent.Trigger(c, avatarId, avatarId, Vec3(102f, 100f, 30f), 1f))
        sounds.tick(here, world)

        val shotPlay = backend.plays().last { it.soundId == c }
        assertEquals(3, sounds.soundHistory.size)
        val shotEntryWhilePlaying = sounds.soundHistory.first()
        assertEquals(c, shotEntryWhilePlaying.soundId)
        assertEquals(SoundSourceCategory.AVATAR, shotEntryWhilePlaying.sourceCategory)
        assertEquals(Vec3(102f, 100f, 30f), shotEntryWhilePlaying.worldPosition)
        assertEquals(2f, shotEntryWhilePlaying.distanceMeters, 1e-3f)
        assertFalse(shotEntryWhilePlaying.looping)
        assertTrue(shotEntryWhilePlaying.active)
        assertEquals(3_000L, shotEntryWhilePlaying.timestampMs)

        // After one-shot finishes, it remains in soundHistory with active == false.
        sounds.onChannelFinished(shotPlay.channel)
        val shotEntryAfterFinish = sounds.soundHistory.first { it.soundId == c }
        assertFalse(shotEntryAfterFinish.active)
        assertEquals(3, sounds.soundHistory.size)

        // Object and attached entries remain active and categorized as OBJECT.
        val objEntry = sounds.soundHistory.first { it.soundId == a }
        val attachedEntry = sounds.soundHistory.first { it.soundId == b }
        assertTrue(objEntry.active)
        assertTrue(objEntry.looping)
        assertEquals(SoundSourceCategory.OBJECT, objEntry.sourceCategory)
        assertTrue(attachedEntry.active)
        assertTrue(attachedEntry.looping)
        assertEquals(SoundSourceCategory.OBJECT, attachedEntry.sourceCategory)
    }

    @Test fun rollingHistoryIsBoundedToMaxEntriesAndClearedOnStopAll() {
        val cappedScene = SoundScene(
            backend = backend,
            assets = assets,
            clock = { now },
            maxHistoryEntries = 3,
        )
        val ids = List(5) { UUID.randomUUID() }
        assets.ready += ids

        for ((index, soundId) in ids.withIndex()) {
            now += 100L
            cappedScene.onEvent(SoundEvent.Trigger(soundId, UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
            cappedScene.tick(here, world)
            val play = backend.plays().last()
            cappedScene.onChannelFinished(play.channel)
            assertTrue(cappedScene.soundHistory.size <= 3)
            if (index >= 2) {
                assertEquals(3, cappedScene.soundHistory.size)
            }
        }

        // Newest 3 sounds retained in newest-first order.
        assertEquals(listOf(ids[4], ids[3], ids[2]), cappedScene.soundHistory.map { it.soundId })

        // stopAll clears history (region change / disconnect lifecycle).
        cappedScene.stopAll()
        assertTrue(cappedScene.soundHistory.isEmpty())
    }

    @Test fun stopSoundAndStopActiveSoundsSilenceLoopsAndOneShotsWithoutClearingHistory() {
        assets.ready += listOf(a, b)
        emitter(1, 102f, 100f, loop(a))
        emitter(2, 104f, 100f, loop(b))
        sounds.tick(here, world)
        assertEquals(2, sounds.activeChannels)
        assertEquals(2, sounds.soundHistory.size)

        // Stop only sound a: a stops and stays stopped on next tick, b keeps playing, history is preserved.
        backend.clear()
        sounds.stopSound(a)
        assertEquals(1, sounds.activeChannels)
        assertEquals(1, backend.stops().size)
        assertFalse(sounds.soundHistory.first { it.soundId == a }.active)
        assertTrue(sounds.soundHistory.first { it.soundId == b }.active)

        backend.clear()
        sounds.tick(here, world)
        assertEquals(1, sounds.activeChannels)
        assertTrue("manually stopped loop must not restart on next tick", backend.plays().isEmpty())

        // Stop all active sounds: all channels stop, history remains intact with active == false.
        backend.clear()
        sounds.stopActiveSounds()
        assertEquals(0, sounds.activeChannels)
        assertEquals(1, backend.stops().size)
        assertEquals(2, sounds.soundHistory.size)
        assertTrue(sounds.soundHistory.none { it.active })

        backend.clear()
        sounds.tick(here, world)
        assertEquals(0, sounds.activeChannels)
        assertTrue("stopped loops must remain stopped on subsequent ticks", backend.plays().isEmpty())
    }

    @Test fun filterSoundHistoryFiltersBySourceCategoryAndDeduplicatesRepeatedAssets() {
        val entries = listOf(
            SoundHistoryEntry(
                id = 4L,
                soundId = a,
                objectId = UUID.randomUUID(),
                ownerId = UUID.randomUUID(),
                label = "Gesture Pop",
                sourceCategory = SoundSourceCategory.AVATAR,
                worldPosition = Vec3(101f, 100f, 30f),
                distanceMeters = 1f,
                looping = false,
                active = false,
                timestampMs = 4_000L,
            ),
            SoundHistoryEntry(
                id = 3L,
                soundId = b,
                objectId = UUID.randomUUID(),
                ownerId = UUID.randomUUID(),
                label = "Fountain Loop",
                sourceCategory = SoundSourceCategory.OBJECT,
                worldPosition = Vec3(105f, 100f, 30f),
                distanceMeters = 5f,
                looping = true,
                active = true,
                timestampMs = 3_000L,
            ),
            SoundHistoryEntry(
                id = 2L,
                soundId = a,
                objectId = UUID.randomUUID(),
                ownerId = UUID.randomUUID(),
                label = "Gesture Pop",
                sourceCategory = SoundSourceCategory.AVATAR,
                worldPosition = Vec3(101f, 100f, 30f),
                distanceMeters = 1f,
                looping = false,
                active = true,
                timestampMs = 2_000L,
            ),
            SoundHistoryEntry(
                id = 1L,
                soundId = b,
                objectId = UUID.randomUUID(),
                ownerId = UUID.randomUUID(),
                label = "Fountain Loop",
                sourceCategory = SoundSourceCategory.OBJECT,
                worldPosition = Vec3(105f, 100f, 30f),
                distanceMeters = 5f,
                looping = true,
                active = false,
                timestampMs = 1_000L,
            ),
        )

        assertEquals(4, filterSoundHistory(entries, SoundExplorerFilter.ALL, deduplicateRepeatedAssets = false).size)
        assertEquals(
            listOf(4L, 2L),
            filterSoundHistory(entries, SoundExplorerFilter.AVATARS, deduplicateRepeatedAssets = false).map { it.id },
        )
        assertEquals(
            listOf(3L, 1L),
            filterSoundHistory(entries, SoundExplorerFilter.OBJECTS, deduplicateRepeatedAssets = false).map { it.id },
        )

        val dedupAll = filterSoundHistory(entries, SoundExplorerFilter.ALL, deduplicateRepeatedAssets = true)
        assertEquals(listOf(4L, 3L), dedupAll.map { it.id })
        assertTrue("active flag is preserved when an older duplicate is still active", dedupAll.first { it.id == 4L }.active)
        assertTrue(dedupAll.first { it.id == 3L }.active)
    }

    // ---- local HUD non-spatial bypass ----------------------------------------------------------

    private class SpatialTrackingBackend : SoundBackend {
        data class PlayCall(
            val channel: Int,
            val soundId: UUID,
            val loop: Boolean,
            val left: Float,
            val right: Float,
            val nonSpatial: Boolean,
        )

        data class VolumeCall(
            val channel: Int,
            val left: Float,
            val right: Float,
        )

        val plays = ArrayList<PlayCall>()
        val volumes = ArrayList<VolumeCall>()
        val stops = ArrayList<Int>()
        val spatialUpdates = ArrayList<Pair<Int, ChannelSpatialState>>()
        val poseUpdates = ArrayList<Pair<Int, SpatialSourcePose>>()

        override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
            plays += PlayCall(channel, soundId, loop, left, right, nonSpatial = false)
        }

        override fun play(
            channel: Int,
            soundId: UUID,
            loop: Boolean,
            left: Float,
            right: Float,
            nonSpatial: Boolean,
        ) {
            plays += PlayCall(channel, soundId, loop, left, right, nonSpatial = nonSpatial)
        }

        override fun setVolume(channel: Int, left: Float, right: Float) {
            volumes += VolumeCall(channel, left, right)
        }

        override fun stop(channel: Int) {
            stops += channel
        }

        override fun setChannelSpatial(channel: Int, spatial: ChannelSpatialState) {
            spatialUpdates += channel to spatial
        }

        override fun setSourcePose(channel: Int, pose: SpatialSourcePose) {
            poseUpdates += channel to pose
        }

        fun clear() {
            plays.clear()
            volumes.clear()
            stops.clear()
            spatialUpdates.clear()
            poseUpdates.clear()
        }
    }

    @Test fun localHudRootAndChildPrimsPlayCenteredAtFullVolumeAt50mAnd150mAcrossAllEntryPoints() {
        val selfAvatarId = UUID.fromString("11111111-0000-4000-8000-000000000001")
        val hudRootId = UUID.fromString("11111111-0000-4000-8000-000000000010")
        val hudChildLoopId = UUID.fromString("11111111-0000-4000-8000-000000000011")
        val hudChildOnceId = UUID.fromString("11111111-0000-4000-8000-000000000012")
        val hudChildAttachedId = UUID.fromString("11111111-0000-4000-8000-000000000013")
        val hudChildTriggerId = UUID.fromString("11111111-0000-4000-8000-000000000014")
        val d = UUID.fromString("5a5a5a5a-0000-4000-8000-00000000000d")

        val localBackend = SpatialTrackingBackend()
        val localAssets = FakeAssets().apply { ready += listOf(a, b, c, d) }
        val localWorld = SceneStore()
        val localScene = SoundScene(
            backend = localBackend,
            assets = localAssets,
            clock = { now },
            localAvatarId = { selfAvatarId },
        )
        localScene.masterVolume = 0.8f

        val avatarPos = Vec3(100f, 100f, 30f)
        localWorld.putForTest(
            SimObject(
                localId = 100L,
                fullId = selfAvatarId,
                pcode = PCode.AVATAR,
                position = avatarPos,
            ),
        )
        // HUD root with looping sound and tight sound radius (should still bypass radius & distance)
        localWorld.putForTest(
            SimObject(
                localId = 101L,
                fullId = hudRootId,
                parentId = 100L,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                position = Vec3.ZERO,
                sound = loop(a, gain = 0.75f, radius = 3f),
            ),
        )
        // HUD child with looping sound
        localWorld.putForTest(
            SimObject(
                localId = 102L,
                fullId = hudChildLoopId,
                parentId = 101L,
                position = Vec3.ZERO,
                sound = loop(b, gain = 0.5f, radius = 2f),
            ),
        )
        // HUD child with play-once sound
        localWorld.putForTest(
            SimObject(
                localId = 103L,
                fullId = hudChildOnceId,
                parentId = 101L,
                position = Vec3.ZERO,
                sound = once(c, gain = 0.6f),
            ),
        )
        // HUD child for SoundEvent.Attached
        localWorld.putForTest(
            SimObject(
                localId = 104L,
                fullId = hudChildAttachedId,
                parentId = 101L,
                position = Vec3.ZERO,
            ),
        )
        // HUD child for SoundEvent.Trigger
        localWorld.putForTest(
            SimObject(
                localId = 105L,
                fullId = hudChildTriggerId,
                parentId = 101L,
                position = Vec3.ZERO,
            ),
        )

        localScene.onEvent(SoundEvent.Attached(d, hudChildAttachedId, 0.9f, SoundFlags.LOOP))
        localScene.onEvent(SoundEvent.Trigger(a, hudChildTriggerId, selfAvatarId, avatarPos, 0.7f))

        // Camera 50 m away and facing perpendicular so a spatial sound would pan hard and attenuate strongly.
        val listener50m = Listener(Vec3(150f, 100f, 30f), Vec3(0f, 1f, 0f))
        localScene.tick(listener50m, localWorld)

        assertEquals(5, localBackend.plays.size)
        for (play in localBackend.plays) {
            assertTrue("Expected nonSpatial=true for HUD play $play", play.nonSpatial)
            assertEquals("Expected centered stereo for HUD play $play", play.left, play.right, 1e-6f)
        }
        assertTrue("Non-spatial HUD channels must not emit ChannelSpatialState", localBackend.spatialUpdates.isEmpty())
        assertTrue("Non-spatial HUD channels must not emit SpatialSourcePose", localBackend.poseUpdates.isEmpty())

        val bySoundAndLoop = localBackend.plays.associateBy { Triple(it.soundId, it.loop, it.left) }
        assertTrue(Triple(a, true, 0.75f * 0.8f) in bySoundAndLoop)
        assertTrue(Triple(b, true, 0.5f * 0.8f) in bySoundAndLoop)
        assertTrue(Triple(c, false, 0.6f * 0.8f) in bySoundAndLoop)
        assertTrue(Triple(d, true, 0.9f * 0.8f) in bySoundAndLoop)
        assertTrue(Triple(a, false, 0.7f * 0.8f) in bySoundAndLoop)
        for (info in localScene.activeSources) {
            assertEquals("HUD source distance should be 0f", 0f, info.distanceMeters, 1e-6f)
        }

        // Move camera 150 m away (beyond 96 m spatial maxDistance) and fire another trigger on HUD root.
        localBackend.clear()
        localScene.onEvent(SoundEvent.Trigger(b, hudRootId, selfAvatarId, avatarPos, 1f))
        val listener150m = Listener(Vec3(250f, 100f, 30f), Vec3(0f, -1f, 0f))
        localScene.tick(listener150m, localWorld)

        // All 3 looping HUD sounds stay alive at constant centered gain, plus the new 150 m HUD trigger plays.
        assertEquals(1, localBackend.plays.size)
        val triggerPlay = localBackend.plays.single()
        assertTrue(triggerPlay.nonSpatial)
        assertEquals(0.8f, triggerPlay.left, 1e-5f)
        assertEquals(0.8f, triggerPlay.right, 1e-5f)
        assertEquals(3, localBackend.volumes.size)
        for (vol in localBackend.volumes) {
            assertEquals(vol.left, vol.right, 1e-6f)
            assertTrue("Looping HUD volume must remain audible at 150 m", vol.left >= 0.4f - 1e-5f)
        }
        assertTrue("Non-spatial HUD updates must not emit ChannelSpatialState", localBackend.spatialUpdates.isEmpty())
        assertTrue("Non-spatial HUD updates must not emit SpatialSourcePose", localBackend.poseUpdates.isEmpty())
    }

    @Test fun localBodyAttachmentsAndOtherAvatarsAttachmentsStillSpatializeNormally() {
        val selfAvatarId = UUID.fromString("22222222-0000-4000-8000-000000000001")
        val otherAvatarId = UUID.fromString("22222222-0000-4000-8000-000000000002")
        val selfBodyAttachId = UUID.fromString("22222222-0000-4000-8000-000000000010")
        val otherBodyAttachId = UUID.fromString("22222222-0000-4000-8000-000000000020")
        val otherHudAttachId = UUID.fromString("22222222-0000-4000-8000-000000000021")

        val localBackend = SpatialTrackingBackend()
        val localAssets = FakeAssets().apply { ready += listOf(a, b, c) }
        val localWorld = SceneStore()
        val localScene = SoundScene(
            backend = localBackend,
            assets = localAssets,
            clock = { now },
            localAvatarId = { selfAvatarId },
        )

        val selfPos = Vec3(100f, 90f, 30f) // 10 m south of listener at (100, 100, 30) facing +X (right ear)
        val otherPos = Vec3(100f, 110f, 30f) // 10 m north of listener (left ear)
        localWorld.putForTest(SimObject(localId = 200L, fullId = selfAvatarId, pcode = PCode.AVATAR, position = selfPos))
        localWorld.putForTest(SimObject(localId = 201L, fullId = otherAvatarId, pcode = PCode.AVATAR, position = otherPos))

        // Local avatar non-HUD body attachment (Chest = 1)
        localWorld.putForTest(
            SimObject(
                localId = 210L,
                fullId = selfBodyAttachId,
                parentId = 200L,
                attachmentPoint = 1,
                position = Vec3.ZERO,
                sound = loop(a, gain = 1f),
            ),
        )
        // Other avatar body attachment (Chest = 1)
        localWorld.putForTest(
            SimObject(
                localId = 220L,
                fullId = otherBodyAttachId,
                parentId = 201L,
                attachmentPoint = 1,
                position = Vec3.ZERO,
                sound = loop(b, gain = 1f),
            ),
        )
        // Other avatar HUD attachment (must NOT be treated as local HUD)
        localWorld.putForTest(
            SimObject(
                localId = 221L,
                fullId = otherHudAttachId,
                parentId = 201L,
                attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
                position = Vec3.ZERO,
                sound = loop(c, gain = 1f),
            ),
        )

        localScene.tick(here, localWorld)

        assertEquals(3, localBackend.plays.size)
        val bySound = localBackend.plays.associateBy { it.soundId }
        val selfBody = bySound.getValue(a)
        val otherBody = bySound.getValue(b)
        val otherHud = bySound.getValue(c)

        assertFalse(selfBody.nonSpatial)
        assertFalse(otherBody.nonSpatial)
        assertFalse(otherHud.nonSpatial)

        val expectedSelf = SpatialAudio.spatialize(here, selfPos, 1f)
        val expectedOther = SpatialAudio.spatialize(here, otherPos, 1f)
        assertEquals(expectedSelf.left, selfBody.left, 1e-5f)
        assertEquals(expectedSelf.right, selfBody.right, 1e-5f)
        assertTrue("Local body attachment south of east-facing listener should pan right", selfBody.right > selfBody.left)

        assertEquals(expectedOther.left, otherBody.left, 1e-5f)
        assertEquals(expectedOther.right, otherBody.right, 1e-5f)
        assertTrue("Other avatar attachment north of east-facing listener should pan left", otherBody.left > otherBody.right)

        assertEquals(expectedOther.left, otherHud.left, 1e-5f)
        assertEquals(expectedOther.right, otherHud.right, 1e-5f)
        assertEquals(3, localBackend.spatialUpdates.size)
        assertEquals(3, localBackend.poseUpdates.size)
    }

    @Test fun mutedLocalHudObjectsRemainSilentAndRespectMasterVolumeAndPause() {
        val selfAvatarId = UUID.fromString("33333333-0000-4000-8000-000000000001")
        val hudRootId = UUID.fromString("33333333-0000-4000-8000-000000000010")
        val hudChildId = UUID.fromString("33333333-0000-4000-8000-000000000011")
        val muted = HashSet<UUID>()

        val localBackend = SpatialTrackingBackend()
        val localAssets = FakeAssets().apply { ready += listOf(a, b) }
        val localWorld = SceneStore()
        val localScene = SoundScene(
            backend = localBackend,
            assets = localAssets,
            clock = { now },
            mutedIds = { muted },
            localAvatarId = { selfAvatarId },
        )

        val avatarPos = Vec3(100f, 100f, 30f)
        localWorld.putForTest(SimObject(localId = 300L, fullId = selfAvatarId, pcode = PCode.AVATAR, position = avatarPos))
        localWorld.putForTest(
            SimObject(
                localId = 301L,
                fullId = hudRootId,
                parentId = 300L,
                attachmentPoint = AttachmentPoint.HUD_BOTTOM,
                position = Vec3.ZERO,
                sound = loop(a, gain = 1f),
            ),
        )
        localWorld.putForTest(
            SimObject(
                localId = 302L,
                fullId = hudChildId,
                parentId = 301L,
                position = Vec3.ZERO,
                sound = loop(b, gain = 1f),
            ),
        )

        // Mute the HUD root and fire a trigger from it; only unmuted child plays.
        muted += hudRootId
        localScene.onEvent(SoundEvent.Trigger(a, hudRootId, selfAvatarId, avatarPos, 1f))
        localScene.tick(Listener(Vec3(250f, 100f, 30f)), localWorld)
        assertEquals(1, localBackend.plays.size)
        assertEquals(b, localBackend.plays.single().soundId)
        assertTrue(localBackend.plays.single().nonSpatial)

        // Pause stops the active HUD channel.
        localBackend.clear()
        localScene.pause()
        assertEquals(0, localScene.activeChannels)
        assertEquals(1, localBackend.stops.size)

        // Resume restores it, then masterVolume = 0 silences it.
        localBackend.clear()
        localScene.resume()
        localScene.tick(Listener(Vec3(250f, 100f, 30f)), localWorld)
        assertEquals(1, localBackend.plays.size)

        localScene.masterVolume = 0f
        localScene.tick(Listener(Vec3(250f, 100f, 30f)), localWorld)
        assertEquals(0, localScene.activeChannels)
    }

    // ---- muted spatial radar telemetry ---------------------------------------------------------

    @Test fun mutedTelemetryReportsRightBearingWithoutPlayingOrRequestingAssets() {
        sounds.enabled = false
        sounds.telemetryEnabled = true
        // Listener at (100, 100, 30) facing +X (east); -Y (south) is to the listener's right (+PI/2).
        emitter(1, 100f, 90f, loop(a, gain = 1f), z = 30f)

        sounds.tick(here, world)

        assertTrue("SoundBackend.play must never be called while muted", backend.plays().isEmpty())
        assertTrue("SoundBackend.setVolume must never be called while muted", backend.calls.none { it.op == "vol" })
        assertTrue("Sound assets must not be requested during muted telemetry", assets.requested.isEmpty())
        assertEquals(0, sounds.activeChannels)

        val info = sounds.activeSources.single()
        assertEquals(a, info.soundId)
        assertEquals((Math.PI / 2.0).toFloat(), info.azimuthRad, 0.05f)
        assertEquals(0f, info.elevationRad, 0.05f)
        assertEquals(SoundSourceCategory.OBJECT, info.sourceCategory)
        assertFalse(info.nonSpatial)
        assertTrue(info.loudness > 0f)
    }

    @Test fun mutedTelemetryStopsExistingChannelsAndRespectsMuteAndBlacklist() {
        val muted = HashSet<UUID>()
        val blacklisted = HashSet<UUID>()
        val localBackend = FakeBackend()
        val localAssets = FakeAssets()
        val localScene = SoundScene(
            backend = localBackend,
            assets = localAssets,
            clock = { now },
            mutedIds = { muted },
            blacklistedSoundIds = { blacklisted },
        )

        localAssets.ready += a
        emitter(1, 105f, 100f, loop(a))
        emitter(2, 100f, 95f, loop(b))
        localScene.tick(here, world)
        assertEquals(1, localScene.activeChannels)

        // Mute audio while enabling radar telemetry: active channel stops, telemetry tracks unmuted emitters.
        localBackend.clear()
        localAssets.requested.clear()
        localScene.masterVolume = 0f
        localScene.telemetryEnabled = true
        localScene.tick(here, world)

        assertEquals(1, localBackend.stops().size)
        assertTrue(localBackend.plays().isEmpty())
        assertTrue(localBackend.calls.none { it.op == "vol" })
        assertTrue(localAssets.requested.isEmpty())
        assertEquals(2, localScene.activeSources.size)

        // Muting object 1 and blacklisting sound b hides both from telemetry.
        muted += fullId(1)
        blacklisted += b
        localScene.tick(here, world)
        assertTrue(localScene.activeSources.isEmpty())

        // Disabling telemetry (e.g., SoundRadarMode.OFF or Zen mode) clears telemetry.
        muted.clear()
        blacklisted.clear()
        localScene.telemetryEnabled = false
        localScene.tick(here, world)
        assertTrue(localScene.activeSources.isEmpty())
    }

    @Test fun mutedTelemetryExcludesLocalHudAndHandlesOneShotWithoutFetchingAssets() {
        val selfAvatarId = UUID.fromString("5a5a5a5a-0000-4000-8000-0000000000e1")
        val hudRootId = UUID.fromString("5a5a5a5a-0000-4000-8000-0000000000e2")
        val localWorld = SceneStore()
        val localBackend = FakeBackend()
        val localAssets = FakeAssets()
        val localScene = SoundScene(
            backend = localBackend,
            assets = localAssets,
            clock = { now },
            localAvatarId = { selfAvatarId },
        )
        localScene.enabled = false
        localScene.telemetryEnabled = true

        val avatarPos = Vec3(100f, 100f, 30f)
        localWorld.putForTest(SimObject(localId = 400L, fullId = selfAvatarId, pcode = PCode.AVATAR, position = avatarPos))
        localWorld.putForTest(
            SimObject(
                localId = 401L,
                fullId = hudRootId,
                parentId = 400L,
                attachmentPoint = AttachmentPoint.HUD_BOTTOM,
                position = Vec3.ZERO,
                sound = loop(a, gain = 1f),
            ),
        )

        // Trigger a 3D one-shot above and in front of the listener (+X, +Z).
        localScene.onEvent(SoundEvent.Trigger(b, UUID.randomUUID(), UUID.randomUUID(), Vec3(105f, 100f, 35f), 1f))
        localScene.tick(here, localWorld)

        assertTrue("Zero asset requests during muted telemetry", localAssets.requested.isEmpty())
        assertTrue("Zero backend plays during muted telemetry", localBackend.plays().isEmpty())
        val single = localScene.activeSources.single()
        assertEquals("Local HUD sound excluded; only 3D one-shot reported", b, single.soundId)
        assertEquals(0f, single.azimuthRad, 0.05f)
        assertEquals((Math.PI / 4.0).toFloat(), single.elevationRad, 0.05f)
        assertFalse(single.looping)

        // Subsequent tick after one-shot was emitted no longer repeats the consumed shot.
        localScene.tick(here, localWorld)
        assertTrue(localScene.activeSources.isEmpty())
    }
}
