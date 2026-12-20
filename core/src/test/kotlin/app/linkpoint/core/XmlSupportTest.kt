package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.XmlRpc
import app.linkpoint.core.scene.ColladaToGltfConverter
import app.linkpoint.core.scene.MeshUploadEncoder
import app.linkpoint.core.util.XmlSupport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import kotlin.io.encoding.Base64

class XmlSupportTest {

    private val xxeLlsdPayload = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE llsd [
          <!ENTITY xxe SYSTEM "file:///etc/passwd">
        ]>
        <llsd><string>&xxe;</string></llsd>
    """.trimIndent()

    private val xxeXmlRpcResponse = """
        <?xml version="1.0"?>
        <!DOCTYPE methodResponse [
          <!ENTITY xxe SYSTEM "file:///etc/passwd">
        ]>
        <methodResponse><params><param><value><string>&xxe;</string></value></param></params></methodResponse>
    """.trimIndent()

    private val xxeXmlRpcCall = """
        <?xml version="1.0"?>
        <!DOCTYPE methodCall [
          <!ENTITY xxe SYSTEM "file:///etc/passwd">
        ]>
        <methodCall><methodName>login_to_simulator</methodName><params><param><value><string>&xxe;</string></value></param></params></methodCall>
    """.trimIndent()

    private val xxeGridInfo = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE gridinfo [
          <!ENTITY xxe SYSTEM "file:///etc/passwd">
        ]>
        <gridinfo><gridnick>&xxe;</gridnick><login>https://grid.example.com/</login></gridinfo>
    """.trimIndent()

    private val xxeCollada = """
        <?xml version="1.0" encoding="utf-8"?>
        <!DOCTYPE COLLADA [
          <!ENTITY xxe SYSTEM "file:///etc/passwd">
        ]>
        <COLLADA version="1.4.1"><asset><contributor><authoring_tool>&xxe;</authoring_tool></contributor></asset></COLLADA>
    """.trimIndent()

    private val minimalCollada = """
        <?xml version="1.0" encoding="utf-8"?>
        <COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
          <asset><up_axis>Y_UP</up_axis></asset>
          <library_geometries>
            <geometry id="tri" name="Triangle">
              <mesh>
                <source id="pos">
                  <float_array id="pos-arr" count="9">0 0 0 1 0 0 0 1 0</float_array>
                  <technique_common><accessor source="#pos-arr" count="3" stride="3"/></technique_common>
                </source>
                <vertices id="verts"><input semantic="POSITION" source="#pos"/></vertices>
                <triangles count="1">
                  <input semantic="VERTEX" source="#verts" offset="0"/>
                  <p>0 1 2</p>
                </triangles>
              </mesh>
            </geometry>
          </library_geometries>
        </COLLADA>
    """.trimIndent()

    @Test
    fun parseDocumentRejectsDoctypeAndXxePayloads() {
        assertThrows(SAXParseException::class.java) {
            XmlSupport.parseDocument(xxeLlsdPayload.toByteArray(Charsets.UTF_8))
        }
        val simpleDoctype = "<!DOCTYPE root><root/>"
        assertThrows(SAXParseException::class.java) {
            XmlSupport.parseDocument(simpleDoctype.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun newHardenedSaxParserFactoryEnforcesXxeHardeningAndParsesValidXml() {
        val factory = XmlSupport.newHardenedSaxParserFactory()
        assertFalse(factory.isNamespaceAware)
        assertTrue(factory.getFeature("http://apache.org/xml/features/disallow-doctype-decl"))
        assertFalse(factory.getFeature("http://xml.org/sax/features/external-general-entities"))
        assertFalse(factory.getFeature("http://xml.org/sax/features/external-parameter-entities"))
        assertFalse(factory.getFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd"))

        assertThrows(SAXParseException::class.java) {
            factory.newSAXParser().parse(InputSource(StringReader(xxeLlsdPayload)), DefaultHandler())
        }
        assertThrows(SAXParseException::class.java) {
            factory.newSAXParser().parse(InputSource(StringReader("<!DOCTYPE root><root/>")), DefaultHandler())
        }

        val seenTags = ArrayList<String>()
        factory.newSAXParser().parse(
            InputSource(StringReader("<root><child>ok</child></root>")),
            object : DefaultHandler() {
                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String?,
                    attributes: Attributes?,
                ) {
                    seenTags += qName.orEmpty().ifEmpty { localName.orEmpty() }
                }
            },
        )
        assertEquals(listOf("root", "child"), seenTags)
    }

    @Test
    fun childElementHelpersTraverseDirectChildrenOnly() {
        val xml = """
            <root>
              <!-- comment ignored -->
              text ignored
              <item id="1"><item id="nested"/></item>
              <other>hello</other>
              <item id="2"/>
            </root>
        """.trimIndent()
        val root = XmlSupport.parseDocument(xml.toByteArray(Charsets.UTF_8)).documentElement

        val allChildren = XmlSupport.childElements(root)
        assertEquals(listOf("item", "other", "item"), allChildren.map { it.tagName })

        val firstItem = XmlSupport.firstChildByTag(root, "item")
        assertNotNull(firstItem)
        assertEquals("1", firstItem!!.getAttribute("id"))

        val items = XmlSupport.childElementsByTag(root, "item")
        assertEquals(listOf("1", "2"), items.map { it.getAttribute("id") })

        assertNull(XmlSupport.firstChildByTag(root, "missing"))
        assertNull(XmlSupport.firstChildByTag(null, "item"))
        assertTrue(XmlSupport.childElements(null).isEmpty())
        assertTrue(XmlSupport.childElementsByTag(null, "item").isEmpty())
    }

    @Test
    fun escapeXmlHandlesDefaultAndQuoteModes() {
        assertEquals("", XmlSupport.escapeXml(""))
        assertEquals("plain text 123", XmlSupport.escapeXml("plain text 123"))
        assertEquals(
            "a &amp; b &lt;tag&gt; \"quoted\" 'single'",
            XmlSupport.escapeXml("a & b <tag> \"quoted\" 'single'"),
        )
        assertEquals(
            "a &amp; b &lt;tag&gt; &quot;quoted&quot; &apos;single&apos;",
            XmlSupport.escapeXml("a & b <tag> \"quoted\" 'single'", escapeQuotes = true),
        )
    }

    @Test
    fun llsdRejectsXxeAndRoundTripsEscapedStrings() {
        assertThrows(SAXParseException::class.java) {
            Llsd.parseXml(xxeLlsdPayload)
        }

        val payload = mapOf(
            "key<&>" to "value & <xml> \"quotes\" 'apos'",
            "list" to listOf("<a>", "b&c"),
        )
        val xml = Llsd.toXml(payload)
        assertFalse(xml.contains("<xml>"))
        assertTrue(xml.contains("&amp;"))
        assertTrue(xml.contains("&lt;xml&gt;"))

        val decoded = Llsd.parseXml(xml) as Map<*, *>
        assertEquals("value & <xml> \"quotes\" 'apos'", decoded["key<&>"])
        assertEquals(listOf("<a>", "b&c"), decoded["list"])
    }

    @Test
    fun xmlRpcRejectsXxeAndEscapesSpecialCharacters() {
        val responseErr = assertThrows(IllegalArgumentException::class.java) {
            XmlRpc.parseResponse(xxeXmlRpcResponse)
        }
        assertTrue(responseErr.message!!.contains("not valid XML"))

        val callErr = assertThrows(IllegalArgumentException::class.java) {
            XmlRpc.parseMethodCall(xxeXmlRpcCall)
        }
        assertTrue(callErr.message!!.contains("not valid XML"))

        val callXml = XmlRpc.methodCall("login&<test>", mapOf("k<1>" to "a & b > c"))
        assertTrue(callXml.contains("login&amp;&lt;test&gt;"))
        val parsedCall = XmlRpc.parseMethodCall(callXml)
        assertEquals("login&<test>", parsedCall.method)
        assertEquals(mapOf("k<1>" to "a & b > c"), parsedCall.parameters.single())

        val respXml = XmlRpc.methodResponse(mapOf("msg" to "ok <1> & 2"))
        assertEquals(mapOf("msg" to "ok <1> & 2"), XmlRpc.parseResponse(respXml))
    }

    @Test
    fun loginGridInfoRejectsXxeAndFallsBackOnNonXmlHtml() {
        assertNull(LoginClient.parseGridInfoXml(xxeGridInfo))

        val nonXmlMfaHtml = """
            <!DOCTYPE html>
            <html><body><form action="/mfa"><input name="token" type="text"><br></form></body></html>
        """.trimIndent()
        assertNull(LoginClient.parseGridInfoXml(nonXmlMfaHtml))

        val validGridInfo = """
            <gridinfo>
              <gridnick>osgrid</gridnick>
              <gridname>OSGrid</gridname>
              <login>https://login.osgrid.org/</login>
            </gridinfo>
        """.trimIndent()
        val parsed = LoginClient.parseGridInfoXml(validGridInfo)
        assertNotNull(parsed)
        assertEquals("osgrid", parsed!!.gridNick)
        assertEquals("OSGrid", parsed.gridName)
        assertEquals("https://login.osgrid.org/", parsed.loginUrl)
    }

    @Test
    fun colladaParsersRejectXxeAndPreserveConverterErrorWrapping() {
        assertThrows(SAXParseException::class.java) {
            MeshUploadEncoder.parseCollada(xxeCollada.toByteArray(Charsets.UTF_8))
        }

        val convertErr = assertThrows(IllegalArgumentException::class.java) {
            ColladaToGltfConverter.convert(xxeCollada.toByteArray(Charsets.UTF_8))
        }
        assertTrue(convertErr.message!!.startsWith("Invalid Collada (.dae) XML:"))

        val model = MeshUploadEncoder.parseCollada(minimalCollada.toByteArray(Charsets.UTF_8))
        assertEquals(1, model.submeshes.size)
        assertEquals(1, model.totalTriangles)

        val converted = ColladaToGltfConverter.convert(minimalCollada.toByteArray(Charsets.UTF_8))
        assertEquals(1, converted.submeshCount)
        assertEquals(1, converted.totalTriangles)
    }

    @Test
    fun llsdXmlEnforcesMaxNestingDepthOf64() {
        fun nestedArrays(depth: Int): String = buildString {
            append("<llsd>")
            repeat(depth) { append("<array>") }
            append("<integer>42</integer>")
            repeat(depth) { append("</array>") }
            append("</llsd>")
        }

        fun nestedMaps(depth: Int): String = buildString {
            append("<llsd>")
            repeat(depth) { append("<map><key>k</key>") }
            append("<string>ok</string>")
            repeat(depth) { append("</map>") }
            append("</llsd>")
        }

        fun nestedSkipped(depth: Int): String = buildString {
            append("<llsd><string>")
            repeat(depth) { append("<x>") }
            repeat(depth) { append("</x>") }
            append("</string></llsd>")
        }

        // Depth 64 must still parse cleanly.
        assertNotNull(Llsd.parseXml(nestedArrays(Llsd.MAX_DEPTH)))
        assertNotNull(Llsd.parseXml(nestedMaps(Llsd.MAX_DEPTH)))
        assertEquals("", Llsd.parseXml(nestedSkipped(Llsd.MAX_DEPTH)))

        // Depth 65 must fail fast with IllegalArgumentException.
        assertThrows(IllegalArgumentException::class.java) {
            Llsd.parseXml(nestedArrays(Llsd.MAX_DEPTH + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Llsd.parseXml(nestedMaps(Llsd.MAX_DEPTH + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Llsd.parseXml(nestedSkipped(Llsd.MAX_DEPTH + 1))
        }
    }

    @Test
    fun llsdAndXmlRpcDecodeMultiLineAndUnpaddedMimeBase64() {
        val raw = ByteArray(64) { i -> (i * 3 + 7).toByte() }
        val encoded = Base64.Default.encode(raw)
        val multiLinePadded = encoded.chunked(16).joinToString("\r\n  ")
        val multiLineUnpadded = encoded.trimEnd('=').chunked(16).joinToString("\n ")

        val roundTripped = Llsd.parseXml(Llsd.toXml(raw)) as ByteArray
        assertArrayEquals(raw, roundTripped)

        val llsdPadded = Llsd.parseXml("<llsd><binary encoding=\"base64\">\n  $multiLinePadded\n</binary></llsd>") as ByteArray
        assertArrayEquals(raw, llsdPadded)

        val llsdUnpadded = Llsd.parseXml("<llsd><binary encoding=\"base64\">$multiLineUnpadded</binary></llsd>") as ByteArray
        assertArrayEquals(raw, llsdUnpadded)

        val xmlRpcPadded = XmlRpc.parseResponse(
            "<methodResponse><params><param><value><base64>\n$multiLinePadded\n</base64></value></param></params></methodResponse>",
        ) as ByteArray
        assertArrayEquals(raw, xmlRpcPadded)

        val xmlRpcUnpadded = XmlRpc.parseResponse(
            "<methodResponse><params><param><value><base64>$multiLineUnpadded</base64></value></param></params></methodResponse>",
        ) as ByteArray
        assertArrayEquals(raw, xmlRpcUnpadded)
    }
}
