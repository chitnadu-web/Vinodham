package com.devxrohan.nuvora

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Selector
import java.util.IdentityHashMap

internal class NuvioDom {
    private class Page(val root: Document) {
        val nodes = mutableMapOf<String, Element>()
        private val ids = IdentityHashMap<Element, String>()

        fun register(element: Element): String = ids.getOrPut(element) {
            "n${nodes.size + 1}".also { nodes[it] = element }
        }
    }

    private val pages = linkedMapOf<String, Page>()
    private var counter = 0

    private fun JSONObject.textValue(key: String): String? =
        optString(key).takeIf { !isNull(key) && it.isNotBlank() }

    fun handle(channel: String, request: JSONObject): String {
        val page = pages[request.optString("doc")]
        val nodeId = request.optString("node")
        val ids = request.optJSONArray("nodes")?.let { array ->
            (0 until array.length()).map { array.optString(it) }
        }.orEmpty()
        val selector = request.textValue("selector").orEmpty()
        return when (channel) {
            "nuvio_dom_load" -> {
                val html = request.optString("html")
                require(html.length <= 2 * 1024 * 1024) { "HTML document is too large" }
                val id = "d${++counter}"
                pages[id] = Page(Jsoup.parse(html).apply { outputSettings().prettyPrint(false) })
                if (pages.size > 16) pages.remove(pages.keys.first())
                id
            }
            "nuvio_dom_query" -> array(page?.let { query(it, request.textValue("context"), selector) }.orEmpty())
            "nuvio_dom_filter" -> array(page?.let {
                ids.filter { id -> it.nodes[id]?.let { node -> matches(node, selector) } == true }
            }.orEmpty())
            "nuvio_dom_relation" -> array(page?.let {
                relations(it, ids, request.optString("kind"), selector)
            }.orEmpty())
            "nuvio_dom_tag" -> array(ids.map { page?.nodes?.get(it)?.normalName().orEmpty() })
            "nuvio_dom_describe" -> array(ids.mapNotNull { id ->
                page?.nodes?.get(id)?.let { element ->
                    JSONObject().put("id", id).put("tag", element.normalName()).put("text", elementText(element))
                        .put("attrs", JSONObject(element.attributes().associate { it.key to it.value }))
                }
            })
            "nuvio_dom_attr" -> {
                val name = request.optString("name")
                val node = page?.nodes?.get(nodeId)
                if (node != null && node.hasAttr(name)) node.attr(name) else "__NUVIO_NONE__"
            }
            "nuvio_dom_remove" -> {
                ids.forEach { id -> page?.nodes?.get(id)?.takeIf { it.parent() != null }?.remove() }
                ""
            }
            "nuvio_dom_html" -> if (nodeId.isEmpty()) page?.root?.outerHtml().orEmpty()
                else page?.nodes?.get(nodeId)?.html().orEmpty()
            "nuvio_dom_text" -> if (ids.isEmpty()) page?.root?.body()?.wholeText().orEmpty()
                else ids.joinToString("") { page?.nodes?.get(it)?.let(::elementText).orEmpty() }
            else -> ""
        }
    }

    private val quotedTextSelector = Regex(
        """(?i)(:contains(?:Own)?\()\s*(?:"((?:\\.|[^"\\])*)"|'((?:\\.|[^'\\])*)')\s*\)"""
    )

    private val dataTextSelector = Regex("""(?i)(\b(?:script|style)(?:[.#][\w-]+|\[[^\]]*])*)\s*:contains\(""")

    private fun elementText(element: Element): String =
        if (element.normalName() in setOf("script", "style")) element.data() else element.wholeText()

    private fun normalizeSelector(selector: String): String {
        val quoted = quotedTextSelector.replace(selector) { match ->
            val text = (match.groups[2]?.value ?: match.groups[3]?.value.orEmpty())
                .replace(Regex("""\\(.)"""), "$1")
            val escaped = buildString {
                text.forEach { character ->
                    if (character in listOf('\\', '(', ')', '\'', '"')) append('\\')
                    append(character)
                }
            }
            match.groupValues[1] + escaped + ")"
        }
        return dataTextSelector.replace(quoted) { match -> match.groupValues[1] + ":containsData(" }
    }

    private fun query(page: Page, context: String?, selector: String): List<String> {
        val scope = if (context.isNullOrEmpty()) page.root else page.nodes[context] ?: return emptyList()
        if (selector.isBlank() || selector.length > 4096) return emptyList()
        return try {
            scope.select(normalizeSelector(selector)).asSequence().filter { it !== scope }.map(page::register).toList()
        } catch (_: Selector.SelectorParseException) {
            emptyList()
        }
    }

    private fun matches(node: Element, selector: String): Boolean {
        if (selector.isBlank()) return true
        if (selector.length > 4096) return false
        return try { node.`is`(normalizeSelector(selector)) } catch (_: Selector.SelectorParseException) { false }
    }

    private fun relations(page: Page, ids: List<String>, kind: String, selector: String): List<String> {
        val nodes = ids.mapNotNull { page.nodes[it] }
        if (kind == "index") return nodes.map { if (it.parent() == null) "-1" else it.elementSiblingIndex().toString() }
        return nodes.asSequence().flatMap { element ->
            val relatives: Sequence<Element> = when (kind) {
                "parent" -> sequenceOf(element.parent()).filterNotNull()
                "parents" -> generateSequence(element.parent()) { it.parent() }
                "closest" -> generateSequence(element) { it.parent() }.filter { matches(it, selector) }.take(1)
                "children" -> element.children().asSequence()
                "next" -> sequenceOf(element.nextElementSibling()).filterNotNull()
                "nextAll" -> generateSequence(element.nextElementSibling()) { it.nextElementSibling() }
                "prev" -> sequenceOf(element.previousElementSibling()).filterNotNull()
                "prevAll" -> generateSequence(element.previousElementSibling()) { it.previousElementSibling() }
                "siblings" -> element.siblingElements().asSequence()
                else -> emptySequence()
            }
            relatives.filter { it !is Document && matches(it, selector) }
        }.map(page::register).distinct().toList()
    }

    private fun array(values: List<*>) = JSONArray(values).toString()
}
