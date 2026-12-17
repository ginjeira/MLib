package app.spotygram

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class Wave3UiStringsTest {
    private fun projectRoot(): File {
        var current: File? = File("").absoluteFile
        repeat(5) {
            val candidate = current ?: return@repeat
            if (File(candidate, "shared/src/main/kotlin/app/spotygram").isDirectory) return candidate
            current = candidate.parentFile
        }
        error("Could not locate the project root from ${File("").absolutePath}")
    }

    private fun strings(file: File): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as org.w3c.dom.Element
            result[element.getAttribute("name")] = element.textContent
        }
        return result
    }

    @Test
    fun wave3MixAndCueStringsMatchRequiredPtAndEnglishWording() {
        val root = projectRoot()
        val english = strings(File(root, "shared/src/main/res/values/strings.xml"))
        val portuguese = strings(File(root, "shared/src/main/res/values-pt-rPT/strings.xml"))
        val expectedEnglish =
            mapOf(
                "mix_next_now" to "Mix Next Now",
                "mix_preparing" to "Preparing mix...",
                "mix_finish" to "Finish mix",
                "mix_next_now_description" to
                    "Mix the next track into the current track now",
                "mix_preparing_description" to
                    "Preparing the next mix. Tap again to skip now",
                "mix_finish_description" to
                    "Finish the current mix and move to the next track now",
                "mix_failed" to "Mix failed",
                "mix_failed_description" to
                    "The last mix did not start. Tap to try again",
                "cue_ready" to "Next ready (Cue ✓)",
                "cue_preparing" to "Preparing next...",
                "cue_failed" to "Next cue failed — retry",
                "cue_stalled" to "Next cue stalled — retry",
                "cue_retry" to "Retry",
                "cue_unavailable" to "Next unavailable",
                "cue_deck_label" to "Next (Deck B)",
                "cue_accessibility" to "Next on Deck B: %1\$s. %2\$s",
                "cue_action_accessibility" to
                    "Next on Deck B: %1\$s. %2\$s. Action: %3\$s",
            )
        val expectedPortuguese =
            mapOf(
                "mix_next_now" to "Misturar Próxima Agora",
                "mix_preparing" to "A preparar mistura...",
                "mix_finish" to "Terminar mistura",
                "mix_next_now_description" to
                    "Misturar agora a faixa seguinte na faixa atual",
                "mix_preparing_description" to
                    "A preparar a próxima mistura. Toque novamente para saltar agora",
                "mix_finish_description" to
                    "Terminar a mistura atual e avançar agora para a faixa seguinte",
                "mix_failed" to "Mistura falhou",
                "mix_failed_description" to
                    "A última mistura não iniciou. Toque para tentar novamente",
                "cue_ready" to "Próxima pronta (Cue ✓)",
                "cue_preparing" to "A preparar próxima...",
                "cue_failed" to "Cue da próxima falhou — tentar novamente",
                "cue_stalled" to "Cue da próxima bloqueado — tentar novamente",
                "cue_retry" to "Tentar novamente",
                "cue_unavailable" to "Próxima indisponível",
                "cue_deck_label" to "Próxima (Deck B)",
                "cue_accessibility" to "Próxima no Deck B: %1\$s. %2\$s",
                "cue_action_accessibility" to
                    "Próxima no Deck B: %1\$s. %2\$s. Ação: %3\$s",
            )
        expectedEnglish.forEach { (key, value) -> assertEquals(key, value, english[key]) }
        expectedPortuguese.forEach { (key, value) -> assertEquals(key, value, portuguese[key]) }
        assertEquals(expectedEnglish.keys, expectedPortuguese.keys)
    }
}
