package dev.konraditurbe.osmosis.core

import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.NodeList

class StringResourcesTest {
    private val res = File("src/main/res")
    private val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    private val localeFolder = Regex("values-[a-z]{2}(-r[A-Z]{2})?")
    private val placeholder = Regex("""%%|%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[tT]?[a-zA-Z]""")

    private fun NodeList.elements() = (0 until length).asSequence().mapNotNull { item(it) as? Element }

    private fun Element.placeholders(): List<String> {
        var position = 0
        return placeholder.findAll(textContent).map { match ->
            val format = match.value
            if ('$' in format || format == "%%") format else "${++position}:$format"
        }.sorted().toList()
    }

    @Test fun translationsCoverSupportedLocales() {
        val errors = mutableListOf<String>()
        val configured = System.getProperty("openAction.locales").split(',').map { it.replace("-r", "-") }.toSet()
        val properties = Properties()
        res.resolve("resources.properties").inputStream().use { properties.load(it) }
        val defaultLocale = properties.getProperty("unqualifiedResLocale")
        if (defaultLocale != "en") errors += "Expected English default resources, got $defaultLocale"
        val resources = mutableMapOf<String, MutableMap<String, Element>>()
        for (dir in res.listFiles()!!.filter { it.isDirectory && it.name.startsWith("values") }) {
            val locale = dir.name.removePrefix("values-").replace("-r", "-")
            val entries = if (dir.name == "values" || localeFolder.matches(dir.name)) {
                resources.getOrPut(locale) { mutableMapOf() }
            } else null
            for (file in dir.listFiles()!!.filter { it.extension == "xml" }) {
                val doc = parser.parse(file)
                for (element in doc.getElementsByTagName("*").elements()) {
                    if (element.getAttributeNS("http://schemas.android.com/tools", "ignore").contains("MissingTranslation")) {
                        errors += "$file: MissingTranslation suppressed on ${element.getAttribute("name")}"
                    }
                }
                if (entries == null) continue
                for (element in doc.documentElement.childNodes.elements()) {
                    when (element.tagName) {
                        "string", "string-array", "plurals" -> entries[element.getAttribute("name")] = element
                    }
                }
            }
        }
        val defaults = resources.remove("values")!!
        val locales = resources.keys + defaultLocale
        if (configured != locales) errors += "Configured locales: $configured; resource locales: $locales"
        for ((name, original) in defaults) {
            if (original.getAttribute("translatable") == "false") continue
            for ((locale, translations) in resources) {
                val translated = translations[name]
                when {
                    translated == null || translated.tagName != original.tagName -> errors += "$locale: missing $name"
                    original.tagName == "string" && original.placeholders() != translated.placeholders() ->
                        errors += "$locale: $name placeholders differ"
                    original.tagName == "string-array" && original.getElementsByTagName("item").length !=
                        translated.getElementsByTagName("item").length -> errors += "$locale: $name item count differs"
                }
            }
        }
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
    }
}
