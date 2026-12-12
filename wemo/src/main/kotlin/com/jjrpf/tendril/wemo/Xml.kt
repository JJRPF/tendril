package com.jjrpf.tendril.wemo

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** Small XML helpers on the JDK's DOM parser, which Android has too. */
internal object Xml {
    fun parse(text: String): Element {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        // Devices never send a DOCTYPE: refuse one, so no entity is ever resolved. Not every
        // parser knows every feature (Android's knows few), so each is best effort.
        for ((feature, on) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
        )) {
            try {
                factory.setFeature(feature, on)
            } catch (_: Exception) {
            }
        }
        val builder = factory.newDocumentBuilder()
        builder.setErrorHandler(null)
        // Some firmware puts whitespace before the declaration, which the parser refuses.
        return builder.parse(InputSource(StringReader(text.trimStart()))).documentElement
    }

    fun escape(value: String): String = buildString(value.length) {
        for (c in value) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }
}

internal val Node.localNameOrName: String get() = localName ?: nodeName.substringAfter(':')

internal fun Element.children(): List<Element> {
    val out = ArrayList<Element>()
    val nodes = childNodes
    for (i in 0 until nodes.length) {
        val n = nodes.item(i)
        if (n is Element) out += n
    }
    return out
}

internal fun Element.child(name: String): Element? = children().firstOrNull { it.localNameOrName == name }

internal fun Element.childText(name: String): String? = child(name)?.textContent?.trim()
