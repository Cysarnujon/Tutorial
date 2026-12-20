package com.nexus.tutorial

import org.junit.Assert.*
import org.junit.Test

class TutorialTest {
    @Test fun parseYouTubeLinks() {
        assertEquals("dQw4w9WgXcQ", TutorialLogic.parseYouTubeId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=10s"))
        assertEquals("dQw4w9WgXcQ", TutorialLogic.parseYouTubeId("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", TutorialLogic.parseYouTubeId("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", TutorialLogic.parseYouTubeId("dQw4w9WgXcQ"))
        assertNull(TutorialLogic.parseYouTubeId("https://exemplo.com/video"))
    }

    @Test fun chaptersFromDescription() {
        val desc = """
            Neste vídeo criamos uma API.
            00:00 Introdução
            01:15 Instalar Node.js
            04:30 - Configurar o Servidor
            1:02:03 Considerações finais
            texto sem tempo
        """.trimIndent()
        val ch = TutorialLogic.parseChaptersFromDescription(desc)
        assertEquals(4, ch.size)
        assertEquals(75, ch[1].startSeconds)
        assertEquals("Configurar o Servidor", ch[2].title)
        assertEquals(3723, ch[3].startSeconds)
    }

    @Test fun manualChaptersWithCommands() {
        val ch = TutorialLogic.parseManualChapters(
            "01:15 Instalar | Baixe o Node; Rode no terminal \$ npm init -y\n04:30 Servidor | Suba \$ node index.js")
        assertEquals(2, ch.size)
        assertEquals("npm init -y", ch[0].steps[1].command)
        assertEquals("node index.js", ch[1].steps[0].command)
        // ida e volta pelo editor
        val again = TutorialLogic.parseManualChapters(TutorialLogic.manualChaptersText(ch))
        assertEquals(ch[0].title, again[0].title)
        assertEquals("npm init -y", again[0].steps[1].command)
    }

    @Test fun extractCommandFromStep() {
        assertEquals("npm install express dotenv",
            TutorialLogic.extractCommand("Instale as dependências: 'npm install express dotenv'"))
        assertNull(TutorialLogic.extractCommand("Baixe o Node.js no site oficial"))
    }

    @Test fun localAnswerFindsStepAndCommand() {
        val t = TutorialLogic.sampleTutorial()
        val a = TutorialLogic.localAnswer(t, "como instalo as dependências?")
        assertNotNull(a)
        assertTrue(a!!.contains("npm install express dotenv"))
        assertNull(TutorialLogic.localAnswer(t, "qual a capital da França?"))
    }

    @Test fun sampleHasRealVideo() {
        assertTrue(TutorialLogic.sampleTutorial().videoId.isNotEmpty())
        // Vídeo que deu erro 152-4 no aparelho não volta como exemplo.
        assertNotEquals("Ck6jeo-aKPU", TutorialLogic.sampleTutorial().videoId)
    }

    @Test fun searchMatchesSavedOrNothing() {
        val list = listOf(TutorialLogic.sampleTutorial())
        assertNotNull(TutorialLogic.findMatchingTutorial(list, "Como criar API"))
        assertNotNull(TutorialLogic.findMatchingTutorial(list, "api rest express"))
        assertNull(TutorialLogic.findMatchingTutorial(list, "Python"))
        assertNull(TutorialLogic.findMatchingTutorial(list, "Figma"))
        assertNull(TutorialLogic.findMatchingTutorial(list, ""))
    }

    @Test fun formatTimeWorks() {
        assertEquals("01:15", TutorialLogic.formatTime(75))
        assertEquals("12:40", TutorialLogic.formatTime(760))
        assertEquals("1:02:03", TutorialLogic.formatTime(3723))
    }
}
