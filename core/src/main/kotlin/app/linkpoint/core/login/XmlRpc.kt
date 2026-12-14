package app.linkpoint.core.login

import app.linkpoint.core.util.XmlSupport
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.StringReader
import java.util.Base64
import javax.xml.parsers.SAXParserFactory

/**
 * The small slice of XML-RPC the login service speaks. Values map to Kotlin types:
 * string -> String, int/i4 -> Int, boolean -> Boolean, double -> Double, base64 -> ByteArray,
 * struct -> Map<String, Any?>, array -> List<Any?>.
 */
object XmlRpc {
    private const val LEXICAL_HANDLER_PROPERTY = "http://xml.org/sax/properties/lexical-handler"

    private val saxFactory: ThreadLocal<SAXParserFactory> = ThreadLocal.withInitial {
        XmlSupport.newHardenedSaxParserFactory()
    }

    data class MethodCall(val method: String, val parameters: List<Any?>)

    fun methodCall(method: String, struct: Map<String, Any?>): String {
        val sb = StringBuilder("<?xml version=\"1.0\"?>\n<methodCall>\n<methodName>")
        sb.append(escape(method)).append("</methodName>\n<params>\n<param>\n")
        writeValue(sb, struct)
        sb.append("\n</param>\n</params>\n</methodCall>\n")
        return sb.toString()
    }

    fun methodResponse(value: Any?): String = buildString {
        append("<?xml version=\"1.0\"?><methodResponse><params><param>")
        writeValue(this, value)
        append("</param></params></methodResponse>")
    }

    fun parseMethodCall(xml: String): MethodCall {
        val handler = XmlRpcHandler(expectResponse = false)
        parseWithSax(xml, handler)
        val method = handler.methodName ?: throw IllegalArgumentException("No XML-RPC method name")
        return MethodCall(method, handler.callParams)
    }

    private fun writeValue(sb: StringBuilder, v: Any?) {
        sb.append("<value>")
        when (v) {
            null -> sb.append("<string></string>")

            is Boolean -> sb.append("<boolean>").append(if (v) 1 else 0).append("</boolean>")

            is Int -> sb.append("<int>").append(v).append("</int>")

            is Double -> sb.append("<double>").append(v).append("</double>")

            is String -> sb.append("<string>").append(escape(v)).append("</string>")

            is Map<*, *> -> {
                sb.append("<struct>")
                for ((k, x) in v) {
                    sb.append("<member><name>").append(escape(k.toString())).append("</name>")
                    writeValue(sb, x)
                    sb.append("</member>")
                }
                sb.append("</struct>")
            }

            is Iterable<*> -> {
                sb.append("<array><data>")
                for (x in v) writeValue(sb, x)
                sb.append("</data></array>")
            }

            else -> throw IllegalArgumentException("Cannot encode ${v::class.simpleName} as XML-RPC")
        }
        sb.append("</value>")
    }

    class Fault(val code: Int, val text: String) : Exception("XML-RPC fault $code: $text")

    /** Parse a methodResponse. Returns the single result value; throws [Fault] for a fault response. */
    fun parseResponse(xml: String): Any? {
        val handler = XmlRpcHandler(expectResponse = true)
        parseWithSax(xml, handler)
        handler.fault?.let { throw it }
        if (!handler.hasResponseValue) throw IllegalArgumentException("No params in response")
        return handler.responseValue
    }

    private fun parseWithSax(xml: String, handler: XmlRpcHandler) {
        try {
            val reader = saxFactory.get().newSAXParser().xmlReader
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = handler
            try {
                reader.setProperty(LEXICAL_HANDLER_PROPERTY, handler)
            } catch (_: Exception) {
                /* parser does not support lexical-handler property */
            }
            reader.parse(InputSource(StringReader(xml)))
        } catch (e: Fault) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("The server's response was not valid XML", e)
        }
    }

    private sealed class Frame {
        class ValueFrame : Frame() {
            var hasChild = false
            var value: Any? = null
        }

        class StructFrame : Frame() {
            val map = LinkedHashMap<String, Any?>()
        }

        class MemberFrame : Frame() {
            var name: String? = null
            var value: Any? = null
            var hasValue = false
        }

        class ArrayFrame : Frame() {
            val list = ArrayList<Any?>()
            var inData = false
            var seenData = false
        }
    }

    private class XmlRpcHandler(private val expectResponse: Boolean) : DefaultHandler2() {
        private val stack = ArrayList<Frame>()
        private val textBuf = StringBuilder()
        private var seenRoot = false
        private var inParams = false
        private var inParam = false
        private var inFault = false
        private var leafTag: String? = null
        private var skipDepth = 0

        var methodName: String? = null
            private set
        val callParams = ArrayList<Any?>()
        var hasResponseValue = false
            private set
        var responseValue: Any? = null
            private set
        var fault: Fault? = null
            private set

        override fun startDTD(name: String?, publicId: String?, systemId: String?): Unit = throw SAXException("DOCTYPE declarations are not allowed")

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("External entities are not allowed")

        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource = throw SAXException("External entities are not allowed")

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val tag = qName.orEmpty().ifEmpty { localName.orEmpty() }
            if (!seenRoot) {
                if (expectResponse) {
                    require(tag == "methodResponse") { "Not an XML-RPC response" }
                } else {
                    require(tag == "methodCall") { "Not an XML-RPC method call" }
                }
                seenRoot = true
                return
            }
            if (skipDepth > 0) {
                skipDepth++
                return
            }
            if (leafTag != null) {
                skipDepth = 1
                return
            }

            val top = stack.lastOrNull()
            if (top == null) {
                when (tag) {
                    "methodName" -> if (!expectResponse && !inParams) {
                        leafTag = "methodName"
                        textBuf.setLength(0)
                    } else {
                        skipDepth = 1
                    }

                    "fault" -> if (expectResponse && !inParams && !inFault) {
                        inFault = true
                    } else {
                        skipDepth = 1
                    }

                    "params" -> if (!inParams && !inFault) {
                        inParams = true
                    } else {
                        skipDepth = 1
                    }

                    "param" -> if (inParams && !inParam) {
                        inParam = true
                    } else {
                        skipDepth = 1
                    }

                    "value" -> if (inParam || inFault) {
                        stack.add(Frame.ValueFrame())
                        textBuf.setLength(0)
                    } else {
                        skipDepth = 1
                    }

                    else -> skipDepth = 1
                }
                return
            }

            when (top) {
                is Frame.ValueFrame -> {
                    if (top.hasChild) {
                        skipDepth = 1
                        return
                    }
                    top.hasChild = true
                    textBuf.setLength(0)
                    when (tag) {
                        "struct" -> stack.add(Frame.StructFrame())

                        "array" -> stack.add(Frame.ArrayFrame())

                        "string", "int", "i4", "i8", "boolean", "double", "base64", "dateTime.iso8601", "nil" -> {
                            leafTag = tag
                        }

                        else -> throw IllegalArgumentException("Unknown XML-RPC type <$tag>")
                    }
                }

                is Frame.StructFrame -> {
                    if (tag == "member") {
                        stack.add(Frame.MemberFrame())
                    } else {
                        skipDepth = 1
                    }
                }

                is Frame.MemberFrame -> {
                    when (tag) {
                        "name" -> {
                            leafTag = "name"
                            textBuf.setLength(0)
                        }

                        "value" -> {
                            stack.add(Frame.ValueFrame())
                            textBuf.setLength(0)
                        }

                        else -> skipDepth = 1
                    }
                }

                is Frame.ArrayFrame -> {
                    when {
                        tag == "data" && !top.inData -> {
                            top.inData = true
                            top.seenData = true
                        }

                        tag == "value" && top.inData -> {
                            stack.add(Frame.ValueFrame())
                            textBuf.setLength(0)
                        }

                        else -> skipDepth = 1
                    }
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (skipDepth > 0) return
            if (leafTag != null) {
                textBuf.append(ch, start, length)
            } else {
                val top = stack.lastOrNull()
                if (top is Frame.ValueFrame && !top.hasChild) {
                    textBuf.append(ch, start, length)
                }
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
                val text = textBuf.toString()
                when (leaf) {
                    "methodName" -> {
                        if (methodName == null) methodName = text
                    }

                    "name" -> {
                        val member = stack.last() as Frame.MemberFrame
                        if (member.name == null) member.name = text
                    }

                    else -> {
                        val valueFrame = stack.last() as Frame.ValueFrame
                        valueFrame.value = decodeLeaf(leaf, text)
                    }
                }
                return
            }

            val tag = qName.orEmpty().ifEmpty { localName.orEmpty() }
            val top = stack.lastOrNull()
            if (top == null) {
                when (tag) {
                    "param" -> inParam = false

                    "params" -> inParams = false

                    "fault" -> {
                        if (inFault && fault == null) {
                            throw IllegalArgumentException("Malformed XML-RPC fault")
                        }
                        inFault = false
                    }
                }
                return
            }

            when (top) {
                is Frame.ArrayFrame -> {
                    if (tag == "data") {
                        top.inData = false
                        return
                    }
                    stack.removeAt(stack.lastIndex)
                    require(top.seenData) { "Missing <data> in XML-RPC array" }
                    (stack.last() as Frame.ValueFrame).value = top.list
                }

                is Frame.StructFrame -> {
                    stack.removeAt(stack.lastIndex)
                    (stack.last() as Frame.ValueFrame).value = top.map
                }

                is Frame.MemberFrame -> {
                    stack.removeAt(stack.lastIndex)
                    val memberName = top.name ?: throw IllegalArgumentException("Missing <name> in XML-RPC member")
                    require(top.hasValue) { "Missing <value> in XML-RPC member" }
                    (stack.last() as Frame.StructFrame).map[memberName] = top.value
                }

                is Frame.ValueFrame -> {
                    stack.removeAt(stack.lastIndex)
                    val decoded = if (top.hasChild) top.value else textBuf.toString()
                    deliverValue(decoded)
                }
            }
        }

        private fun deliverValue(value: Any?) {
            val parent = stack.lastOrNull()
            if (parent == null) {
                if (inFault) {
                    if (fault == null) {
                        val map = value as? Map<*, *>
                        fault = Fault(
                            (map?.get("faultCode") as? Int) ?: 0,
                            map?.get("faultString")?.toString() ?: "Unknown fault",
                        )
                    }
                } else if (inParam) {
                    if (expectResponse) {
                        if (!hasResponseValue) {
                            responseValue = value
                            hasResponseValue = true
                        }
                    } else {
                        callParams.add(value)
                    }
                }
                return
            }
            when (parent) {
                is Frame.MemberFrame -> {
                    if (!parent.hasValue) {
                        parent.value = value
                        parent.hasValue = true
                    }
                }

                is Frame.ArrayFrame -> parent.list.add(value)

                else -> {}
            }
        }

        private fun decodeLeaf(tag: String, text: String): Any? = when (tag) {
            "string" -> text
            "int", "i4", "i8" -> text.trim().toLongOrNull()?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it } ?: 0
            "boolean" -> text.trim() == "1" || text.trim().equals("true", true)
            "double" -> text.trim().toDoubleOrNull() ?: 0.0
            "base64" -> Base64.getMimeDecoder().decode(text.trim())
            "dateTime.iso8601" -> text.trim()
            "nil" -> null
            else -> throw IllegalArgumentException("Unknown XML-RPC type <$tag>")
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
}
