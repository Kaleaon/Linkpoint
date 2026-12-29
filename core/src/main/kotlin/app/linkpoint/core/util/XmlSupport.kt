package app.linkpoint.core.util

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory

/**
 * Shared XML escaping helpers and `:core`-internal XXE-hardened DOM/SAX parsing and child-element traversal helpers.
 */
object XmlSupport {
    private val XXE_FEATURES = listOf(
        "http://apache.org/xml/features/disallow-doctype-decl" to true,
        "http://xml.org/sax/features/external-general-entities" to false,
        "http://xml.org/sax/features/external-parameter-entities" to false,
    )

    private val SAX_XXE_FEATURES = XXE_FEATURES + (
        "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
        )

    internal fun newSafeDocumentBuilder(): DocumentBuilder {
        val factory = DocumentBuilderFactory.newInstance()
        // Never resolve DTDs or external entities on untrusted XML inputs.
        for ((feature, value) in XXE_FEATURES) {
            val _ = runCatching { factory.setFeature(feature, value) }
        }
        factory.isExpandEntityReferences = false
        return factory.newDocumentBuilder()
    }

    internal fun newHardenedSaxParserFactory(): SAXParserFactory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = false
        val _ = runCatching { isXIncludeAware = false }
        // Never resolve DTDs or external entities on untrusted XML inputs.
        for ((feature, value) in SAX_XXE_FEATURES) {
            val _ = runCatching { setFeature(feature, value) }
        }
    }

    internal fun parseDocument(bytes: ByteArray): Document = newSafeDocumentBuilder().parse(ByteArrayInputStream(bytes))

    internal fun childElements(parent: Element?): List<Element> {
        parent ?: return emptyList()
        val out = ArrayList<Element>()
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element) out.add(node)
            node = node.nextSibling
        }
        return out
    }

    internal fun firstChildByTag(parent: Element?, tag: String): Element? {
        parent ?: return null
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element && node.tagName == tag) return node
            node = node.nextSibling
        }
        return null
    }

    internal fun childElementsByTag(parent: Element?, tag: String): List<Element> {
        parent ?: return emptyList()
        val out = ArrayList<Element>()
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element && node.tagName == tag) out.add(node)
            node = node.nextSibling
        }
        return out
    }

    fun escapeXml(text: String, escapeQuotes: Boolean = false): String = buildString(text.length) {
        for (c in text) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> if (escapeQuotes) append("&quot;") else append(c)
                '\'' -> if (escapeQuotes) append("&apos;") else append(c)
                else -> append(c)
            }
        }
    }
}
