package app.linkpoint.core

import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.METHOD_GLTF_MATERIAL_OVERRIDE
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.parseOverridePayload
import org.junit.Assert.*
import org.junit.Test

/**
 * GenericStreamingMessage 0x4175 codec arm + override store (design §6, step 3a).
 * The ViewerSession dispatch arm itself needs a live circuit, so it is covered by
 * the OpenSim live tests, not here; the parse + store halves it drives are JVM-tested.
 */
class GenericStreamingTest {
    private fun body(method: Int, data: ByteArray) =
        WireWriter().u16(method).bin2(data).toByteArray()

    private fun notationPayload(id: Int = 7) =
        "{'id':i$id,'te':[i0,i2],'od':[{'rf':r0.3},{}]}".toByteArray(Charsets.UTF_8)

    @Test fun genericStreamingParsesMethodAndData() {
        val data = notationPayload()
        val m = Messages.parse(Msg.GenericStreamingMessage, body(METHOD_GLTF_MATERIAL_OVERRIDE, data))
        assertTrue(m is Incoming.GenericStreaming)
        val g = m as Incoming.GenericStreaming
        assertEquals(0x4175, g.method)
        assertArrayEquals(data, g.data)
    }

    @Test fun unknownMethodStillParses() {
        // The parse arm is method-agnostic; the dispatch switch decides what to handle.
        val m = Messages.parse(Msg.GenericStreamingMessage, body(0x1234, byteArrayOf(1, 2, 3)))
        assertTrue(m is Incoming.GenericStreaming)
        assertEquals(0x1234, (m as Incoming.GenericStreaming).method)
    }

    @Test fun truncatedBodyIsUnhandled() {
        assertTrue(Messages.parse(Msg.GenericStreamingMessage, byteArrayOf(0x75)) is Incoming.Unhandled)
        assertTrue(Messages.parse(Msg.GenericStreamingMessage, byteArrayOf()) is Incoming.Unhandled)
    }

    @Test fun messageNumberIsHigh31() {
        assertEquals(31, Msg.GenericStreamingMessage)
    }

    @Test fun overrideStoreAppliesAndNullsAbsentFaces() {
        val store = SceneStore()
        store.applyOverride(parseOverridePayload(notationPayload()))
        val first = store.overridesFor(7L)
        assertNotNull(first)
        assertEquals(setOf(0, 2), first!!.keys)
        assertEquals(0.3f, first.getValue(0).roughnessFactor!!, 0.001f)
        // A second message listing only face 0 nulls the face-2 override (applyOverrideMessage).
        store.applyOverride(parseOverridePayload("{'id':i7,'te':[i0],'od':[{}]}".toByteArray(Charsets.UTF_8)))
        assertEquals(setOf(0), store.overridesFor(7L)!!.keys)
    }

    @Test fun overrideStoreCachesUnknownObjects() {
        // No object with local id 9 exists in the store, yet the override is kept —
        // the official viewer caches the entry before the object is found.
        val store = SceneStore()
        assertNull(store.get(9L))
        store.applyOverride(parseOverridePayload(notationPayload(9)))
        assertNotNull(store.overridesFor(9L))
    }

    @Test fun overrideStoreBumpsVersion() {
        val store = SceneStore()
        val before = store.version
        val beforeStructural = store.structuralVersion
        store.applyOverride(parseOverridePayload(notationPayload()))
        assertTrue(store.version > before)
        assertTrue(store.structuralVersion > beforeStructural)
    }

    @Test fun parseThenApplyRoundTrip() {
        val store = SceneStore()
        val m = Messages.parse(Msg.GenericStreamingMessage, body(METHOD_GLTF_MATERIAL_OVERRIDE, notationPayload())) as Incoming.GenericStreaming
        store.applyOverride(parseOverridePayload(m.data))
        val o = store.overridesFor(7L)!!.getValue(0)
        assertEquals(0.3f, o.roughnessFactor!!, 0.001f)
    }
}
