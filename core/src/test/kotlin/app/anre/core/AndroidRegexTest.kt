package app.anre.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * На телефоне выражения разбирает ICU, а не Java, и незакрытая экранированием «}» для него — ошибка:
 * в тестах всё работает, а на устройстве падает. Поэтому такие скобки ищем прямо в исходниках.
 */
class AndroidRegexTest {
    private fun strayBrace(re: String): Boolean {
        var inClass = false
        var open = 0
        var i = 0
        while (i < re.length) {
            when (re[i]) {
                '\\' -> { if (re.getOrNull(i + 1) in setOf('p', 'P', 'x') && re.getOrNull(i + 2) == '{') i = re.indexOf('}', i) else i++ }
                '[' -> if (!inClass) { inClass = true; if (re.getOrNull(i + 1) == '^') i++; if (re.getOrNull(i + 1) == ']') i++ }
                ']' -> inClass = false
                '{' -> if (!inClass) open++
                '}' -> if (!inClass && --open < 0) return true
            }
            i++
        }
        return open != 0
    }

    @Test fun patternsSuitAndroid() {
        assertTrue(strayBrace("""\{[^}]*\?}"""))
        assertTrue(!strayBrace("""\{[^}]*\?\}a{1,2}\p{L}[{}]"""))
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val sources = listOf("core/src/main", "app/src/main").flatMap { File(root, it).walk().filter { f -> f.extension == "kt" } }
        val literal = Regex("Regex\\(\\s*\"\"\"(.*?)\"\"\"", RegexOption.DOT_MATCHES_ALL)
        val found = sources.flatMap { f -> literal.findAll(f.readText()).map { f.name to it.groupValues[1] } }
        assertTrue(found.size > 25, "нашлось только ${found.size}")
        assertEquals(emptyList(), found.filter { strayBrace(it.second) })
    }
}
