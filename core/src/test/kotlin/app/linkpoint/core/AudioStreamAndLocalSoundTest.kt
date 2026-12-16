package app.linkpoint.core

import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundAssets
import app.linkpoint.core.audio.SoundBackend
import app.linkpoint.core.audio.SoundEvent
import app.linkpoint.core.audio.SoundScene
import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.UUID

class AudioStreamAndLocalSoundTest {

    @Test
    fun streamUrlResolverUnpacksPlsM3uXspfHlsAndShoutcastCandidates() {
        val pls = """
            [playlist]
            NumberOfEntries=2
            File1=http://radio.example.com:8000/stream
            Title1=SL Jazz Club
            File2=http://backup.example.com:8000/stream
        """.trimIndent()
        val parsedPls = StreamUrlResolver.parsePlaylistBody(pls, "http://radio.example.com/listen.pls")
        assertNotNull(parsedPls)
        assertEquals("http://radio.example.com:8000/stream", parsedPls!!.streamUrl)
        assertEquals(listOf("http://backup.example.com:8000/stream"), parsedPls.fallbackUrls)
        assertEquals("SL Jazz Club", parsedPls.playlistTitle)
        assertFalse(parsedPls.isHls)

        val m3u = """
            #EXTM3U
            #EXTINF:-1,Ambient Chill FM
            https://stream.example.org/ambient.mp3
        """.trimIndent()
        val parsedM3u = StreamUrlResolver.parsePlaylistBody(m3u, "https://stream.example.org/listen.m3u")
        assertNotNull(parsedM3u)
        assertEquals("https://stream.example.org/ambient.mp3", parsedM3u!!.streamUrl)
        assertEquals("Ambient Chill FM", parsedM3u.playlistTitle)
        assertFalse(parsedM3u.isHls)

        val hlsManifest = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            segment0.ts
        """.trimIndent()
        val parsedHls = StreamUrlResolver.parsePlaylistBody(hlsManifest, "https://cdn.example.org/live/index.m3u8")
        assertNotNull(parsedHls)
        assertTrue(parsedHls!!.isHls)
        assertEquals("https://cdn.example.org/live/index.m3u8", parsedHls.streamUrl)

        val shoutcast = StreamUrlResolver.buildCandidates("http://dj.example.com:8040")
        assertEquals("http://dj.example.com:8040", shoutcast.streamUrl)
        assertEquals(listOf("http://dj.example.com:8040/;"), shoutcast.fallbackUrls)

        assertFalse(StreamUrlResolver.isPlayableHttpUrl("file:///etc/passwd"))
        assertTrue(StreamUrlResolver.isPlayableHttpUrl("https://stream.example.com/live"))

        assertTrue(StreamUrlResolver.isPermanentHttpFailure(404))
        assertTrue(StreamUrlResolver.isPermanentHttpFailure(410))
        assertTrue(StreamUrlResolver.isPermanentHttpFailure(403))
        assertFalse(StreamUrlResolver.isPermanentHttpFailure(503))
        assertTrue(StreamUrlResolver.looksLikePlaylistContentType("audio/x-scpls; charset=utf-8"))
        assertTrue(StreamUrlResolver.looksLikePlaylistContentType("application/vnd.apple.mpegurl"))
        assertTrue(StreamUrlResolver.isHtmlContentType("text/html; charset=UTF-8"))
        assertFalse(StreamUrlResolver.isHtmlContentType("audio/mpeg"))
    }

    @Test
    fun soundSceneSilencesMutedObjectsAndPublishesActiveSources() {
        val played = ArrayList<UUID>()
        val backend = object : SoundBackend {
            override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
                played += soundId
            }
            override fun setVolume(channel: Int, left: Float, right: Float) {}
            override fun stop(channel: Int) {}
        }
        val assets = object : SoundAssets {
            override fun request(soundId: UUID) {}
            override fun isReady(soundId: UUID) = true
        }
        val mutedObj = UUID.randomUUID()
        val audibleObj = UUID.randomUUID()
        val mutedSound = UUID.randomUUID()
        val audibleSound = UUID.randomUUID()
        val mutedSet = mutableSetOf(mutedObj)

        val soundScene = SoundScene(backend, assets, mutedIds = { mutedSet })
        soundScene.onEvent(SoundEvent.Trigger(mutedSound, mutedObj, UUID(0, 0), Vec3(10f, 10f, 20f), 1.0f))
        soundScene.onEvent(SoundEvent.Trigger(audibleSound, audibleObj, UUID(0, 0), Vec3(12f, 10f, 20f), 0.9f))

        soundScene.tick(Listener.atYaw(Vec3(10f, 10f, 20f), 0f), SceneStore())

        assertFalse("Muted object's sound must not play", mutedSound in played)
        assertTrue("Audible object's sound must play", audibleSound in played)
        assertEquals(1, soundScene.activeSources.size)
        assertEquals(audibleSound, soundScene.activeSources[0].soundId)
    }

    @Test
    fun streamUrlResolverRejectsPrivateLocalAndUserinfoTargets() {
        // Required acceptance criteria checks
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://127.0.0.1:8080/admin"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[::ffff:10.0.0.1]/stream.mp3"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://localhost:9000/listen.pls"))
        assertTrue(StreamUrlResolver.isPlayableHttpUrl("https://icecast.example.org/radio.ogg"))

        // Additional loopback, link-local, RFC 1918, CGNAT, unique-local, multicast, 0.0.0.0/8, .local, userinfo
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://127.0.0.1:8000/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://localhost/live"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://localhost./live"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://sub.localhost/live"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://printer.local/stream.mp3"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://printer.local./stream.mp3"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[::1]:8000/"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[::]/"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[::ffff:127.0.0.1]/"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[::ffff:192.168.1.1]/"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[::ffff:7f00:1]/"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://169.254.169.254/latest/meta-data/"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://10.0.0.1/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://172.16.0.1/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://192.168.1.1/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://100.64.0.1/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://100.127.255.254/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://0.0.0.0:8000/"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://0.1.2.3/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://224.0.0.1/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://255.255.255.255/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[fc00::1]/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[fd12:3456:789a::1]/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[fe80::1]/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[ff02::1]/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://user:pass@icecast.example.org/radio.ogg"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://@icecast.example.org/radio.ogg"))
        // Obfuscated IPv4 encodings (decimal, hex, octal, shortened)
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://2130706433/admin"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://0x7f000001/admin"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://0177.0.0.1/admin"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://127.1/admin"))

        // Leading-zero embedded IPv4 octets in IPv6 literals must be rejected fail-closed
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[::ffff:0177.0.0.1]/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[64:ff9b::0177.0.0.1]/stream"))
        assertFalse(StreamUrlResolver.isPlayableHttpUrl("http://[64:ff9b::093.184.216.34]/stream"))

        // Public IPv4 & IPv6 literals remain allowed
        assertTrue(StreamUrlResolver.isPlayableHttpUrl("http://93.184.216.34:8000/stream"))
        assertTrue(StreamUrlResolver.isPlayableHttpUrl("https://[2606:4700:4700::1111]/stream.ogg"))
        assertTrue(StreamUrlResolver.isPublicAddress(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))))
        assertFalse(StreamUrlResolver.isPublicAddress(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))))
    }

    @Test
    fun playlistParsersDropPrivateAndLocalEntries() {
        val pls = """
            [playlist]
            NumberOfEntries=4
            File1=http://127.0.0.1:8000/internal
            File2=http://192.168.1.1/lan.mp3
            File3=http://speaker.local/stream
            File4=https://icecast.example.org/radio.ogg
            Title1=Mixed Playlist
        """.trimIndent()
        val parsedPls = StreamUrlResolver.parsePlaylistBody(pls, "https://icecast.example.org/listen.pls")
        assertNotNull(parsedPls)
        assertEquals("https://icecast.example.org/radio.ogg", parsedPls!!.streamUrl)
        assertTrue(parsedPls.fallbackUrls.isEmpty())

        val privateOnlyM3u = """
            #EXTM3U
            http://127.0.0.1:8080/secret
            http://[::1]:8080/secret
            http://localhost/secret
        """.trimIndent()
        assertNull(StreamUrlResolver.parsePlaylistBody(privateOnlyM3u, "https://icecast.example.org/listen.m3u"))

        val privateHls = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            segment0.ts
        """.trimIndent()
        assertNull(StreamUrlResolver.parsePlaylistBody(privateHls, "http://127.0.0.1:8000/live.m3u8"))

        val xspf = """
            <playlist>
              <trackList>
                <track><location>http://169.254.169.254/latest/meta-data/</location></track>
                <track><location>https://cdn.example.org/live.mp3</location></track>
              </trackList>
            </playlist>
        """.trimIndent()
        val parsedXspf = StreamUrlResolver.parsePlaylistBody(xspf, "https://cdn.example.org/listen.xspf")
        assertNotNull(parsedXspf)
        assertEquals("https://cdn.example.org/live.mp3", parsedXspf!!.streamUrl)
    }
}
