package app.spotygram

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalizationGuardTest {
    private fun projectRoot(): File {
        var current: File? = File("").absoluteFile
        repeat(5) {
            val candidate = current ?: return@repeat
            if (File(candidate, "shared/src/main/kotlin/app/spotygram").isDirectory) return candidate
            current = candidate.parentFile
        }
        error("Could not locate the project root from ${File("").absolutePath}")
    }

    @Test
    fun sharedKotlinHasNoFormerUserFacingPortugueseLiterals() {
        val root = File(projectRoot(), "shared/src/main/kotlin")
        val forbidden =
            listOf(
                "Artista Desconhecido",
                "Pesquisa cancelada",
                "Obtenção cancelada",
                "Wikipédia (CC BY-SA)",
            )
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("No shared Kotlin sources found", files.isNotEmpty())
        files.forEach { file ->
            val text = file.readText()
            forbidden.forEach { literal ->
                assertTrue(
                    "${file.relativeTo(root)} still contains user-facing Portuguese literal: $literal",
                    !text.contains(literal, ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun englishAndPortugueseResourcesHaveIdenticalKeys() {
        val root = projectRoot()
        val english = keys(File(root, "shared/src/main/res/values/strings.xml"))
        val portuguese = keys(File(root, "shared/src/main/res/values-pt-rPT/strings.xml"))
        assertEquals(portuguese, english)
    }

    @Test
    fun englishAndPortugueseResourcesHaveIdenticalPlaceholders() {
        val root = projectRoot()
        val english = placeholders(File(root, "shared/src/main/res/values/strings.xml"))
        val portuguese = placeholders(File(root, "shared/src/main/res/values-pt-rPT/strings.xml"))
        assertEquals(portuguese, english)
    }

    private fun keys(file: File): Set<String> {
        assertTrue("Missing resources: ${file.path}", file.isFile)
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.documentElement.childNodes
        val names = mutableListOf<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? org.w3c.dom.Element ?: continue
            if (element.tagName == "string" || element.tagName == "plurals") {
                names += "${element.tagName}:${element.getAttribute("name")}"
            }
        }
        assertEquals("Duplicate resource keys in ${file.name}", names.size, names.distinct().size)
        return names.toSet()
    }

    private fun placeholders(file: File): Map<String, Set<String>> {
        assertTrue("Missing resources: ${file.path}", file.isFile)
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("string")
        val pattern = Regex("%(\\d+)\\$[a-zA-Z]")
        val result = linkedMapOf<String, Set<String>>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as org.w3c.dom.Element
            val found = pattern.findAll(element.textContent).map { it.value }.toSet()
            result[element.getAttribute("name")] = found
        }
        return result
    }
}
