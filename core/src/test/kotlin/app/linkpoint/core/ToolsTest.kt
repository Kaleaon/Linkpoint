package app.linkpoint.core

import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.tools.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ToolsTest {
    @Test fun icsHasRequiredFieldsAndCrlf() {
        val s = Ics.build(IcsEvent("id-1", "Party, music; fun", Instant.parse("2026-01-02T03:04:05Z"), Instant.parse("2026-01-02T04:04:05Z"), "line1\nline2", reminders = listOf(10), stamp = Instant.parse("2026-01-01T00:00:00Z")))
        assertTrue(s.contains("DTSTART:20260102T030405Z\r\n"))
        assertTrue(s.contains("SUMMARY:Party\\, music\\; fun\r\n"))
        assertTrue(s.contains("DESCRIPTION:line1\\nline2"))
        assertTrue(s.contains("TRIGGER:-PT10M"))
        assertTrue(s.endsWith("END:VCALENDAR\r\n"))
    }

    @Test fun icsRejectsBadTimesAndFoldsLongLines() {
        assertThrows(IllegalArgumentException::class.java) { Ics.build(IcsEvent("x", "s", Instant.EPOCH, Instant.EPOCH)) }
        val folded = Ics.fold("DESCRIPTION:" + "é".repeat(100))
        assertTrue(folded.split("\r\n").all { it.toByteArray().size <= 75 })
        assertEquals("Hello-World.ics", Ics.fileName("Hello World!"))
    }

    @Test fun mapTilesAreCentredAndClipped() {
        val t = MapTiles.around(1, 1, 1)
        assertEquals(9, t.size)
        assertTrue(t.single { it.center }.let { it.x == 1 && it.y == 1 })
        assertEquals(4, MapTiles.around(0, 0, 1).size)
        assertEquals("Moderate", MapTiles.ratingName(21))
        assertEquals("Unknown", MapTiles.ratingName(null))
    }

    @Test fun linksAreValidated() {
        assertEquals("https://t.me/some_user", (Contacts.normalizeLink(LinkService.TELEGRAM, "@some_user") as LinkResult.Ok).link.url)
        assertEquals(LinkResult.Error(LinkValidationError.INVALID_TELEGRAM_USERNAME), Contacts.normalizeLink(LinkService.TELEGRAM, "ab"))
        assertNull((Contacts.normalizeLink(LinkService.DISCORD, "some.name") as LinkResult.Ok).link.url)
        assertEquals(LinkResult.Error(LinkValidationError.UNSUPPORTED_WEB_SCHEME), Contacts.normalizeLink(LinkService.WEB, "javascript:alert(1)"))
        assertEquals(LinkResult.Error(LinkValidationError.URL_CREDENTIALS_NOT_ALLOWED), Contacts.normalizeLink(LinkService.WEB, "https://user:pw@example.com"))
        assertEquals(LinkResult.Error(LinkValidationError.EMPTY_VALUE), Contacts.normalizeLink(LinkService.DISCORD, "   "))
        assertEquals(LinkResult.Error(LinkValidationError.INVALID_DISCORD_IDENTIFIER), Contacts.normalizeLink(LinkService.DISCORD, "https://discord.gg/!"))
        assertEquals(LinkResult.Error(LinkValidationError.INVALID_WEB_ADDRESS), Contacts.normalizeLink(LinkService.WEB, "https://"))
        assertEquals("example.com/a", (Contacts.normalizeLink(LinkService.WEB, "example.com/a") as LinkResult.Ok).link.label)
    }

    @Test fun storedContactsAreSanitised() {
        val c = Contact("id1", " Ann ", "n", listOf(ContactLink(LinkService.WEB, "x", "javascript:1"), ContactLink(LinkService.WEB, "ok", "https://a.b")), 1, 2)
        val out = Contacts.decode(Contacts.encode(listOf(c, c.copy(id = " "), c.copy(id = "id1"))))
        assertEquals(1, out.size)
        assertEquals("Ann", out[0].name)
        assertEquals(1, out[0].links.size)
        assertTrue(Contacts.decode("not json").isEmpty())
    }

    @Test fun slurlParserDecodesSchemesEncodedNamesAndHopGridHosts() {
        val sl = SlurlParser.parse("secondlife://Welcome%20Hub/100/200/35")!!
        assertEquals("Welcome Hub", sl.region)
        assertEquals(100, sl.x)
        assertEquals(200, sl.y)
        assertEquals(35, sl.z)
        assertNull(sl.gridHost)
        assertEquals("uri:Welcome Hub&100&200&35", sl.toStartLocationUri())

        val legacySl = SlurlParser.parse("sl://St.%20Martin%27s/64/32/28")!!
        assertEquals("St. Martin's", legacySl.region)
        assertEquals(64, legacySl.x)
        assertEquals(32, legacySl.y)
        assertEquals(28, legacySl.z)

        val appTp = SlurlParser.parse("secondlife:///app/teleport/Sandbox%20Cordova/42/88/30")!!
        assertEquals("Sandbox Cordova", appTp.region)
        assertEquals(42, appTp.x)
        assertEquals(88, appTp.y)
        assertEquals(30, appTp.z)

        val webMap = SlurlParser.parse("https://maps.secondlife.com/secondlife/Bay%20City%20-%20Morton/128/64/25?title=Bay")!!
        assertEquals("Bay City - Morton", webMap.region)
        assertEquals(128, webMap.x)
        assertEquals(64, webMap.y)
        assertEquals(25, webMap.z)

        val hop = SlurlParser.parse("hop://grid.osgrid.org:8002/Wright%20Plaza/128/128/24")!!
        assertEquals("Wright Plaza", hop.region)
        assertEquals(128, hop.x)
        assertEquals(128, hop.y)
        assertEquals(24, hop.z)
        assertEquals("grid.osgrid.org:8002", hop.gridHost)
        assertEquals("osgrid", SlurlParser.matchKnownGridKey(hop.gridHost))
        assertEquals("uri:Wright Plaza&128&128&24", hop.toStartLocationUri())
    }

    @Test fun slurlParserClampsCoordinatesAndFallsBackToPlainRegions() {
        val high = SlurlParser.parse("secondlife://Ahern/300/999/5000")!!
        assertEquals(255, high.x)
        assertEquals(255, high.y)
        assertEquals(4095, high.z)
        assertEquals("uri:Ahern&255&255&4095", high.toStartLocationUri())

        val low = SlurlParser.parse("Ahern/-15/-1/-200")!!
        assertEquals(0, low.x)
        assertEquals(0, low.y)
        assertEquals(0, low.z)
        assertEquals("uri:Ahern&0&0&0", low.toStartLocationUri())

        val coordString = SlurlParser.parse("Welcome%20Hub/90/180/45")!!
        assertEquals("Welcome Hub", coordString.region)
        assertEquals(90, coordString.x)
        assertEquals(180, coordString.y)
        assertEquals(45, coordString.z)

        val plain = SlurlParser.parse("  Ahern  ")!!
        assertEquals("Ahern", plain.region)
        assertEquals(128, plain.x)
        assertEquals(128, plain.y)
        assertEquals(30, plain.z)
        assertEquals("uri:Ahern&128&128&30", plain.toStartLocationUri())
        assertNull(SlurlParser.parseUrl("Ahern"))
        assertNull(SlurlParser.parseUrl("Ahern/128/128/30"))
    }

    @Test fun slurlParserRejectsNonLocationLinksAndMalformedInputs() {
        assertNull(SlurlParser.parse(""))
        assertNull(SlurlParser.parse("   "))
        assertNull(SlurlParser.parse("secondlife:///app/agent/1234/about"))
        assertNull(SlurlParser.parse("sl:///app/chat/0/hello"))
        assertNull(SlurlParser.parse("hop://grid.osgrid.org:8002/"))
        assertNull(SlurlParser.parse("hop:///Region/128/128/30"))
        assertNull(SlurlParser.parse("https://example.com/secondlife/Ahern/128/128/30"))
        assertNull(SlurlParser.parse("https://evil.example/?next=maps.secondlife.com/secondlife/Ahern"))
        assertNull(SlurlParser.parse("javascript:alert(1)"))
        assertNull(SlurlParser.parse("Ahern/notacoord"))
        assertNull(SlurlParser.parse("Ahern/1/2/3/4"))
        assertNull(SlurlParser.parse("<script>"))
    }

    @Test fun slurlStartUriRoundTripsThroughNormalizeStartWithoutChangingPresets() {
        assertEquals("home", LoginClient.normalizeStart("home"))
        assertEquals("last", LoginClient.normalizeStart("last"))

        val parsed = SlurlParser.parse("hop://login.kitely.com:8002/Kitely%20Welcome%20Center/127.6/64.2")!!
        assertEquals("Kitely Welcome Center", parsed.region)
        assertEquals(128, parsed.x)
        assertEquals(64, parsed.y)
        assertEquals(30, parsed.z)
        assertEquals("login.kitely.com:8002", parsed.gridHost)
        assertEquals("kitely", SlurlParser.matchKnownGridKey(parsed.gridHost))

        val startUri = parsed.toStartLocationUri()
        assertEquals("uri:Kitely Welcome Center&128&64&30", startUri)
        assertEquals(startUri, LoginClient.normalizeStart(startUri))
        assertEquals(parsed.copy(gridHost = null), SlurlParser.parse(startUri))
    }
}
