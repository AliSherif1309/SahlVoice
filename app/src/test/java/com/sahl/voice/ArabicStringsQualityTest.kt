package com.sahl.voice

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ArabicStringsQualityTest {
    private fun read(folder: String): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val nodes = factory.newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings.xml")).getElementsByTagName("string")
        val strings = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val key = node.attributes.getNamedItem("name").nodeValue
            assertFalse("Duplicate resource: $key", strings.containsKey(key))
            strings[key] = node.textContent
        }
        return strings
    }

    @Test fun parityAndPlaceholders() {
        val en = read("values")
        val ar = read("values-ar")
        assertTrue(en.isNotEmpty())
        assertEquals(en.keys, ar.keys)
        val format = Regex("%(?:[0-9]+\\$)?[-#+ 0,(]*[0-9]*(?:\\.[0-9]+)?[a-zA-Z%]")
        en.forEach { (key, value) ->
            assertEquals(key, format.findAll(value).map { it.value }.sorted().toList(),
                format.findAll(ar.getValue(key)).map { it.value }.sorted().toList())
        }
    }

    @Test fun orthographyAndPunctuation() {
        val corrections = mapOf(
            "اعدادات" to "إعدادات", "الاعدادات" to "الإعدادات",
            "اشعارات" to "إشعارات", "الاشعارات" to "الإشعارات",
            "اضافة" to "إضافة", "اضافه" to "إضافة", "الغاء" to "إلغاء",
            "اغلاق" to "إغلاق", "انشاء" to "إنشاء", "ايقاف" to "إيقاف",
            "اظهار" to "إظهار", "اخفاء" to "إخفاء", "اعادة" to "إعادة",
            "ارسال" to "إرسال", "الارسال" to "الإرسال",
            "اذن" to "إذن", "امس" to "أمس", "او" to "أو",
            "اكثر" to "أكثر", "اقل" to "أقل", "افضل" to "أفضل",
            "اسبوع" to "أسبوع", "اخرى" to "أخرى",
            "علي" to "على", "الي" to "إلى", "الى" to "إلى",
            "حتي" to "حتى", "متي" to "متى", "قائمه" to "قائمة",
            "نسخه" to "نسخة", "مهمه" to "مهمة", "عاده" to "عادة"
        )
        read("values-ar").forEach { (key, value) ->
            val plain = value.replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
            val words = Regex("[\\u0621-\\u064A]+").findAll(plain).map { it.value }.toSet()
            corrections.forEach { (wrong, right) ->
                assertFalse("$key: use $right instead of $wrong", wrong in words)
            }
            if (words.isNotEmpty()) {
                // Ignore formatter tokens and URL syntax, not Arabic sentence punctuation.
                val prose = plain.replace(Regex("https?://\\S+"), "")
                    .replace(Regex("%(?:[0-9]+\\$)?[-#+ 0,(]*[0-9]*(?:\\.[0-9]+)?[a-zA-Z%]"), "")
                assertFalse("$key: use Arabic punctuation (، ؟ ؛)", prose.any { it in ",?;" })
            }
        }
    }

    @Test fun canonicalSahlLabels() {
        val ar = read("values-ar")
        mapOf("system" to "افتراضي النظام", "save" to "حفظ", "cancel" to "إلغاء",
            "updates" to "التحديثات", "update_check" to "التحقق من التحديثات",
            "union_title" to "اتحاد سهل").forEach { (key, expected) ->
            assertEquals(key, expected, ar[key])
        }
    }
}
