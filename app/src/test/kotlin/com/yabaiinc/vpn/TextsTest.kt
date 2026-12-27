package com.yabaiinc.vpn

import com.yabaiinc.vpn.ui.size
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TextsTest {
    private val sources = listOf(File("src/main/kotlin"), File("../core/src/main/kotlin")).flatMap { it.walk().filter { file -> file.extension == "kt" } }
        .associate { it.name to it.readText() }
    private val quoted = Regex("\"((?:[^\"\\\\\n]|\\\\.)*)\"")

    /** Every text the user can get to see. */
    private fun shown(): Set<String> {
        val found = HashSet<String>()
        for ((_, text) in sources) {
            for (call in Regex("\\b(?:tr|N_)\\(").findAll(text)) { // Up to the values, which follow a comma.
                var depth = 1
                var at = call.range.last + 1
                val start = at
                var inside = false
                while (depth > 0 && !(depth == 1 && !inside && text[at] == ',')) {
                    when (text[at]) {
                        '\\' -> at++
                        '"' -> inside = !inside
                        '(' -> if (!inside) depth++
                        ')' -> if (!inside) depth--
                    }
                    at++
                }
                quoted.findAll(text.substring(start, at)).mapTo(found) { it.groupValues[1] }
            }
        }
        for (name in listOf("Tunnel.kt", "Tls.kt", "Controller.kt", "Phone.kt")) {
            for (line in sources.getValue(name).lines()) if (Regex("TunnelError\\(|problem = |NOT_ALLOWED = |LOST = |then |else \"").containsMatchIn(line)) {
                quoted.findAll(line).map { it.groupValues[1] }.filter { ' ' in it && it.endsWith('.') }.forEach(found::add)
            }
        }
        return found.map { it.replace("\\n", "\n") }.filterNot { it.isEmpty() || it == "\$" }.toSet() + listOf("Connection", "Connection problems")
    }

    @Test
    fun `every text is translated into every language`() {
        val texts = shown()
        assertTrue("$texts", texts.size > 60)
        val places = Regex("\\{(\\w+)\\}")
        for (file in File("src/main/assets/languages").listFiles()!!) {
            val language = Json.parseToJsonElement(file.readText()).jsonObject
            assertTrue(language.getValue("countries").jsonObject.size > 90)
            if (file.name == "en.json") continue
            val known = language.getValue("texts").jsonObject.mapValues { it.value.jsonPrimitive.content }
            assertEquals(file.name, emptySet<String>(), texts - known.keys)
            for ((key, value) in known) {
                assertEquals("${file.name}: $key", places.findAll(key).map { it.value }.toSet(), places.findAll(value).map { it.value }.toSet())
            }
        }
    }

    @Test
    fun `amounts are short`() {
        assertEquals(listOf("0 KB", "12 KB", "1.5 MB", "150 MB", "2.0 GB"), listOf(0L, 12_300, 1_500_000, 150_000_000, 2_000_000_000).map(::size))
    }
}
