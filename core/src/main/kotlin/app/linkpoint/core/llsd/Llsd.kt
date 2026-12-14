package app.linkpoint.core.llsd

import app.linkpoint.core.util.XmlSupport
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.util.Base64
import java.util.UUID
import javax.xml.parsers.SAXParserFactory

/**
 * LLSD (Linden Lab Structured Data) in its XML form, as used by capabilities and the event queue.
 *
 * Values map to plain Kotlin types: undef -> null, boolean -> Boolean, integer -> Int,
 * real -> Double, string/uri -> String, uuid -> UUID, date -> [LlsdDate], binary -> ByteArray,
 * map -> Map<String, Any?>, array -> List<Any?>.
 */
data class LlsdDate(val iso: String)

object Llsd {
    private const val LEXICAL_HANDLER_PROPERTY = "http://xml.org/sax/properties/lexical-handler"
    internal const val MAX_DEPTH = 64

    private val saxFactory: ThreadLocal<SAXParserFactory> = ThreadLocal.withInitial {
        XmlSupport.newHardenedSaxParserFactory()
    }

    fun parseXml(xml: String): Any? = parseXml(InputSource(StringReader(xml)))

    fun parseXml(bytes: ByteArray): Any? = parseXml(InputSource(ByteArrayInputStream(bytes)))

    private fun parseXml(input: InputSource): Any? {
        val handler = LlsdHandler()
        val reader = saxFactory.get().newSAXParser().xmlReader
        reader.contentHandler = handler
        reader.errorHandler = handler
        reader.entityResolver = handler
        try {
            reader.setProperty(LEXICAL_HANDLER_PROPERTY, handler)
        } catch (_: Exception) {
            /* parser does not support lexical-handler property */
        }
        reader.parse(input)
        return handler.rootValue
    }

    private sealed class Frame {
        class MapFrame : Frame() {
            val map = LinkedHashMap<String, Any?>()
            var expectKey = true
            var currentKey: String? = null
        }

        class ArrayFrame : Frame() {
            val list = ArrayList<Any?>()
        }
    }

    private class LlsdHandler : DefaultHandler2() {
        private val stack = ArrayList<Frame>()
        private val textBuf = StringBuilder()
        private var seenRoot = false
        private var hasRootValue = false
        private var skipDepth = 0
        private var leafTag: String? = null
        var rootValue: Any? = null
            private set

        override fun startDTD(name: String?, publicId: String?, systemId: String?): Unit = throw SAXException("DOCTYPE declarations are not allowed")

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("External entities are not allowed")

        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource = throw SAXException("External entities are not allowed")

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val tag = qName.orEmpty().ifEmpty { localName.orEmpty() }
            if (!seenRoot) {
                require(tag == "llsd") { "Not an LLSD document" }
                seenRoot = true
                return
            }
            if (skipDepth > 0) {
                require(stack.size + skipDepth < MAX_DEPTH) { "LLSD nesting depth exceeds limit ($MAX_DEPTH)" }
                skipDepth++
                return
            }
            if (stack.isEmpty() && hasRootValue) {
                require(stack.size + skipDepth < MAX_DEPTH) { "LLSD nesting depth exceeds limit ($MAX_DEPTH)" }
                skipDepth = 1
                return
            }
            if (leafTag != null) {
                require(stack.size + skipDepth < MAX_DEPTH) { "LLSD nesting depth exceeds limit ($MAX_DEPTH)" }
                skipDepth = 1
                return
            }
            val top = stack.lastOrNull()
            if (top is Frame.MapFrame && top.expectKey) {
                require(tag == "key") { "Expected <key> in LLSD map" }
                leafTag = "key"
                textBuf.setLength(0)
                return
            }
            when (tag) {
                "map" -> {
                    require(stack.size + skipDepth < MAX_DEPTH) { "LLSD nesting depth exceeds limit ($MAX_DEPTH)" }
                    stack.add(Frame.MapFrame())
                }

                "array" -> {
                    require(stack.size + skipDepth < MAX_DEPTH) { "LLSD nesting depth exceeds limit ($MAX_DEPTH)" }
                    stack.add(Frame.ArrayFrame())
                }

                "undef", "boolean", "integer", "real", "string", "uri", "uuid", "date", "binary" -> {
                    leafTag = tag
                    textBuf.setLength(0)
                }

                else -> throw IllegalArgumentException("Unknown LLSD element <$tag>")
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (leafTag != null && skipDepth == 0) {
                textBuf.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (skipDepth > 0) {
                skipDepth--
                return
            }
            val leaf = leafTag
            if (leaf != null) {
                leafTag = null
                if (leaf == "key") {
                    val mapFrame = stack.last() as Frame.MapFrame
                    mapFrame.currentKey = textBuf.toString()
                    mapFrame.expectKey = false
                    return
                }
                val text = textBuf.toString()
                val value: Any? = when (leaf) {
                    "undef" -> null
                    "boolean" -> text.trim().let { it == "1" || it.equals("true", true) }
                    "integer" -> text.trim().ifEmpty { "0" }.toLong().toInt()
                    "real" -> text.trim().ifEmpty { "0" }.toDouble()
                    "string" -> text
                    "uri" -> text
                    "uuid" -> text.trim().let { if (it.isEmpty()) NIL_UUID else UUID.fromString(it) }
                    "date" -> LlsdDate(text.trim())
                    "binary" -> Base64.getMimeDecoder().decode(text.trim())
                    else -> throw IllegalArgumentException("Unknown LLSD element <$leaf>")
                }
                deliver(value)
                return
            }
            if (stack.isNotEmpty()) {
                val frame = stack.removeAt(stack.lastIndex)
                val container: Any = when (frame) {
                    is Frame.MapFrame -> frame.map
                    is Frame.ArrayFrame -> frame.list
                }
                deliver(container)
            }
        }

        private fun deliver(value: Any?) {
            if (stack.isEmpty()) {
                rootValue = value
                hasRootValue = true
                return
            }
            when (val parent = stack.last()) {
                is Frame.MapFrame -> {
                    parent.map[parent.currentKey!!] = value
                    parent.currentKey = null
                    parent.expectKey = true
                }

                is Frame.ArrayFrame -> parent.list.add(value)
            }
        }
    }

    fun toXml(value: Any?): String {
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><llsd>")
        write(sb, value)
        return sb.append("</llsd>").toString()
    }

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("<undef />")

            is Boolean -> sb.append("<boolean>").append(if (v) "1" else "0").append("</boolean>")

            is Int -> sb.append("<integer>").append(v).append("</integer>")

            is Long -> sb.append("<integer>").append(v.toInt()).append("</integer>")

            is Double -> sb.append("<real>").append(v).append("</real>")

            is Float -> sb.append("<real>").append(v.toDouble()).append("</real>")

            is String -> sb.append("<string>").append(escape(v)).append("</string>")

            is UUID -> sb.append("<uuid>").append(v).append("</uuid>")

            is LlsdDate -> sb.append("<date>").append(escape(v.iso)).append("</date>")

            is ByteArray -> sb.append("<binary encoding=\"base64\">").append(Base64.getEncoder().encodeToString(v)).append("</binary>")

            is Map<*, *> -> {
                sb.append("<map>")
                for ((k, x) in v) {
                    sb.append("<key>").append(escape(k.toString())).append("</key>")
                    write(sb, x)
                }
                sb.append("</map>")
            }

            is Iterable<*> -> {
                sb.append("<array>")
                for (x in v) write(sb, x)
                sb.append("</array>")
            }

            else -> throw IllegalArgumentException("Cannot encode ${v::class.simpleName} as LLSD")
        }
    }

    private fun escape(s: String) = buildString(s.length) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(c)
            }
        }
    }

    val NIL_UUID: UUID = UUID(0, 0)
}

@Suppress("UNCHECKED_CAST")
fun Any?.asLlsdMap(): Map<String, Any?>? = this as? Map<String, Any?>

@Suppress("UNCHECKED_CAST")
fun Any?.asLlsdList(): List<Any?>? = this as? List<Any?>
