package app.linkpoint.core

import app.linkpoint.core.env.ParcelEnvironment
import app.linkpoint.core.env.ParcelEnvironmentTracker
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parcel environment (design §6, W-4; session 215). Pins the pure URL rule
 * (the viewer appends `?parcelid=<id>` only for a valid parcel LocalID,
 * `llenvironment.cpp:1990-1995`, cf58687 — the region request carries no
 * query) and the fetch dedupe (one fetch per parcel id, plus one region
 * fetch; a same-parcel environment-version change re-fetches). The
 * session-level behaviour (region entry fetches the region environment, the
 * sim-pushed ParcelProperties re-fetches it for the parcel) lives in
 * ParcelEnvironmentSessionTest — a MockGrid socket test, in the standing
 * socket set that cannot run in this sandbox.
 */
class ParcelEnvironmentTest {

    @Test fun regionRequestCarriesNoQuery() {
        assertEquals("http://caps.test/env", ParcelEnvironment.environmentUrl("http://caps.test/env", null))
        assertEquals("http://caps.test/env", ParcelEnvironment.environmentUrl("http://caps.test/env", -1))
    }

    @Test fun parcelRequestAppendsLocalId() {
        assertEquals("http://caps.test/env?parcelid=0", ParcelEnvironment.environmentUrl("http://caps.test/env", 0))
        assertEquals("http://caps.test/env?parcelid=3", ParcelEnvironment.environmentUrl("http://caps.test/env", 3))
        assertEquals("http://caps.test/env?parcelid=42", ParcelEnvironment.environmentUrl("http://caps.test/env", 42))
    }

    @Test fun trackerFetchesEachParcelOnce() {
        val t = ParcelEnvironmentTracker()
        assertTrue(t.shouldFetch(null))
        assertFalse(t.shouldFetch(null))
        assertTrue(t.shouldFetch(3))
        assertFalse(t.shouldFetch(3))
        assertTrue(t.shouldFetch(5))
        assertFalse(t.shouldFetch(5))
        assertFalse(t.shouldFetch(null))
    }

    @Test fun trackerRefetchesOnRegionChange() {
        val t = ParcelEnvironmentTracker()
        assertTrue(t.shouldFetch(null))
        assertTrue(t.shouldFetch(3))
        t.reset()
        assertTrue(t.shouldFetch(null))
        assertTrue(t.shouldFetch(3))
    }

    @Test fun trackerRefetchesOnSameParcelVersionChange() {
        val t = ParcelEnvironmentTracker()
        assertTrue(t.shouldFetch(3, 0))
        assertFalse(t.shouldFetch(3, 0))
        // The parcel's environment was edited: same parcel, new version.
        assertTrue(t.shouldFetch(3, 1))
        assertFalse(t.shouldFetch(3, 1))
        // A parcel using the region settings (-1) re-fetches only on a real change.
        assertTrue(t.shouldFetch(3, -1))
        assertFalse(t.shouldFetch(3, -1))
    }

    @Test fun trackerIgnoresAVersionSeenForTheFirstTime() {
        // The block was absent on the first ParcelProperties and appears only
        // on the repeat: the fetch at the parcel change already returned that
        // version's environment, so no second fetch is owed.
        val t = ParcelEnvironmentTracker()
        assertTrue(t.shouldFetch(3))
        assertFalse(t.shouldFetch(3, 0))
        // …but a later change from the now-known version does re-fetch.
        assertTrue(t.shouldFetch(3, 1))
    }
}
