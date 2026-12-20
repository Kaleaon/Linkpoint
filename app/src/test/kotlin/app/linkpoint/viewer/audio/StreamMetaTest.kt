package app.linkpoint.viewer.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamMetaTest {

    private val playing = StreamMeta(
        nowPlaying = "DJ Luna - Midnight Synth",
        station = "Neon Radio",
        resolvedUrl = "https://radio.example.com:8000/live",
        bitrateKbps = 128,
    )

    @Test
    fun firstCandidateKeepsProbeDiscoveredStation() {
        val probed = StreamMeta(
            station = "Neon Radio",
            resolvedUrl = "https://radio.example.com:8000/live",
        )
        assertEquals(
            probed,
            probed.forCandidate("https://radio.example.com:8000/live", reopening = false),
        )
    }

    @Test
    fun fallbackCandidateClearsPreviousEndpointMetadata() {
        assertEquals(
            StreamMeta(resolvedUrl = "https://mirror.example.com:8000/live"),
            playing.forCandidate("https://mirror.example.com:8000/live", reopening = true),
        )
    }

    @Test
    fun reconnectToSameEndpointDropsTrackButKeepsStation() {
        val reopened = playing.forCandidate(
            "https://radio.example.com:8000/live",
            reopening = true,
        )
        assertNull(reopened.nowPlaying)
        assertEquals("Neon Radio", reopened.station)
        assertEquals(128, reopened.bitrateKbps)
        assertEquals("https://radio.example.com:8000/live", reopened.resolvedUrl)
    }

    @Test
    fun icyTitleTrimsAndEmptyTitleClearsNowPlaying() {
        assertEquals(
            "DJ Luna - Midnight Synth",
            StreamMeta().withIcyTitle("  DJ Luna - Midnight Synth  ").nowPlaying,
        )
        assertNull(playing.withIcyTitle("").nowPlaying)
        assertNull(playing.withIcyTitle("   ").nowPlaying)
        assertNull(playing.withIcyTitle(null).nowPlaying)
        assertEquals("Neon Radio", playing.withIcyTitle("").station)
    }
}
