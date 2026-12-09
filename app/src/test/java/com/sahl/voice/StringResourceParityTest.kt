package com.sahl.voice

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class StringResourceParityTest {
    private fun resources(folder: String): Map<String,String> {
        val file = File("src/main/res/$folder/strings.xml")
        val factory = DocumentBuilderFactory.newInstance().apply { setFeature("http://apache.org/xml/features/disallow-doctype-decl",true) }
        val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("string")
        val result = mutableMapOf<String,String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val key = node.attributes.getNamedItem("name").nodeValue
            assertFalse("Duplicate key: $key",result.containsKey(key))
            result[key] = node.textContent
        }
        return result
    }
    @Test fun englishArabicKeysAndFormatPlaceholdersMatch() {
        val english = resources("values"); val arabic = resources("values-ar")
        assertTrue(english.isNotEmpty()); assertEquals(english.keys,arabic.keys)
        val placeholder = Regex("%(?:[0-9]+\\$)?[-#+ 0,(]*[0-9]*(?:\\.[0-9]+)?[a-zA-Z%]")
        english.forEach { (key,value) ->
            assertEquals(key,placeholder.findAll(value).map { it.value }.sorted().toList(),placeholder.findAll(arabic.getValue(key)).map { it.value }.sorted().toList())
        }
    }
}
