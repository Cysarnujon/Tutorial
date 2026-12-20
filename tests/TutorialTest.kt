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

    @Test fun searchButtonDecision() {
        val list = listOf(TutorialLogic.sampleTutorial())
        // Campo vazio ou só espaços: avisa, não fica sem função.
        assertTrue(TutorialLogic.decideSearch(list, "") is SearchDecision.Empty)
        assertTrue(TutorialLogic.decideSearch(list, "   ") is SearchDecision.Empty)
        // Link colado abre o player; texto casa com o exemplo; resto vai direto aos vídeos.
        val video = TutorialLogic.decideSearch(list, "https://youtu.be/dQw4w9WgXcQ")
        assertTrue(video is SearchDecision.Video)
        assertEquals("dQw4w9WgXcQ", (video as SearchDecision.Video).videoId)
        assertTrue(TutorialLogic.decideSearch(list, "Como criar API") is SearchDecision.Match)
        val none = TutorialLogic.decideSearch(list, "  bom FL Studio  ")
        assertTrue(none is SearchDecision.DirectSearch)
        assertEquals("bom FL Studio", (none as SearchDecision.DirectSearch).query)
    }

    @Test fun playbackAndSearchStayInsideApp() {
        // Pesquisa sem tutorial salvo abre direto os resultados dentro do APK.
        assertEquals(
            "https://m.youtube.com/results?search_query=Python+tutorial+passo+a+passo",
            TutorialLogic.internalSearchUrl("Python"))
        // Tocar num resultado interno captura o ID para abrir o player no app.
        assertEquals("dQw4w9WgXcQ", TutorialLogic.parseYouTubeId(
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ&pp=ygUQcHl0aG9u"))
        // Player direto: primeiro youtube.com, depois youtube-nocookie; nunca página.
        assertEquals("https://www.youtube.com", TutorialLogic.embedHost(0))
        assertEquals("https://www.youtube-nocookie.com", TutorialLogic.embedHost(1))
        assertEquals(1, TutorialLogic.nextEmbedAttempt(0, 101))
        assertEquals(1, TutorialLogic.nextEmbedAttempt(0, 150))
        assertEquals(1, TutorialLogic.nextEmbedAttempt(0, 152))
        assertEquals(1, TutorialLogic.nextEmbedAttempt(0, 5))
        // Já tentou os dois hosts (ou erro não é de incorporação): capa + aviso.
        assertNull(TutorialLogic.nextEmbedAttempt(1, 152))
        assertNull(TutorialLogic.nextEmbedAttempt(0, 100))
        assertNull(TutorialLogic.nextEmbedAttempt(0, 2))
        assertTrue(TutorialLogic.isEmbedBlockedError(101))
        assertTrue(TutorialLogic.isEmbedBlockedError(150))
        assertTrue(TutorialLogic.isEmbedBlockedError(152))
        assertFalse(TutorialLogic.isEmbedBlockedError(100))
    }

    private fun savedVideo(id: String, title: String, topic: String = "") = Tutorial(
        id, title, "dQw4w9WgXcQ",
        listOf(TutorialChapter("Início", 0, listOf(TutorialStep("Assista ao vídeo")))), topic)

    @Test fun oneSavedVideoBuildsWholeCourseHierarchy() {
        // Um vídeo só (o do print do Fernando) já monta o curso inteiro.
        val fl = savedVideo("fl1", "Ritmo e Divisão de Tempo (Tutorial FL Studio #5)", "bom FL Studio")
        val courses = CourseLogic.buildCourses(listOf(fl))
        assertEquals(1, courses.size)
        val course = courses[0]
        assertEquals("FL Studio", course.title)
        assertEquals(5, course.modules.size)
        assertEquals("Primeiros passos", course.modules[0].title)
        assertEquals("Ritmo e batida", course.modules[1].title)
        assertEquals(1, course.savedCount)
        assertTrue(course.plannedCount > 10)
        // A aula salva cai no lugar certo do conteúdo, não na ordem de salvar.
        val saved = course.modules.flatMap { it.lessons }.filter { it.tutorial != null }
        assertEquals(1, saved.size)
        assertEquals("Ritmo e batida", saved[0].moduleTitle)
        assertEquals(3, saved[0].number)
        // O resto é estrutura pesquisável, sem vídeo ainda.
        val placeholders = course.modules.flatMap { it.lessons }.filter { it.tutorial == null }
        assertEquals(course.plannedCount - 1, placeholders.size)
        assertTrue(placeholders.all { it.searchQuery.contains("FL Studio") })
        assertEquals("Curso FL Studio · Ritmo e batida · Aula 03",
            CourseLogic.placementLabel(listOf(fl), fl))
    }

    @Test fun sameThemeJoinsSameCourseInLearningOrder() {
        // Salva o avançado primeiro: a ordem continua básico -> avançado,
        // sem duplicar o curso.
        val master = savedVideo("fl2", "Masterização no FL Studio: exportar a música", "FL Studio")
        val ritmo = savedVideo("fl1", "Ritmo e Divisão de Tempo (Tutorial FL Studio #5)", "FL Studio")
        val intro = savedVideo("fl3", "FL Studio para iniciante: conhecer a interface", "FL Studio")
        val courses = CourseLogic.buildCourses(listOf(master, ritmo, intro))
        assertEquals(1, courses.size)
        val savedNumbers = courses[0].modules.flatMap { it.lessons }
            .filter { it.tutorial != null }.map { it.tutorial!!.id }
        assertEquals(listOf("fl3", "fl1", "fl2"), savedNumbers)
    }

    @Test fun unknownThemeGetsGenericLearningStructure() {
        val v = savedVideo("v1", "Acordes básicos no violão", "violão")
        val courses = CourseLogic.buildCourses(listOf(v))
        assertEquals(1, courses.size)
        assertEquals("Violão", courses[0].title)
        assertEquals(
            listOf("Primeiros passos", "Fundamentos", "Prática", "Aprofundamento", "Avançado"),
            courses[0].modules.map { it.title })
        val saved = courses[0].modules.flatMap { it.lessons }.single { it.tutorial != null }
        assertEquals("Fundamentos", saved.moduleTitle)
    }

    @Test fun oldSavedTutorialsMigrateWithoutLosingChapters() {
        // Exemplo antigo (sem topic) vira aula do curso de API, capítulos intactos.
        val sample = TutorialLogic.sampleTutorial()
        val courses = CourseLogic.buildCourses(listOf(sample))
        assertEquals("API com Node.js e Express", courses[0].title)
        val lesson = courses[0].modules.flatMap { it.lessons }.single { it.tutorial != null }
        assertEquals(sample.chapters, lesson.tutorial!!.chapters)
        // Concluído da aula = todos os capítulos marcados.
        val done = sample.chapters.indices.map { "${sample.id}:$it" }.toSet()
        assertTrue(CourseLogic.lessonDone(sample, done))
        assertFalse(CourseLogic.lessonDone(sample, done - "${sample.id}:0"))
        assertFalse(CourseLogic.lessonDone(sample, emptySet()))
    }

    @Test fun aiRecognitionParsesTopicsAndHierarchy() {
        // Matéria nova (sem mapa pronto): a IA monta tópicos + hierarquia.
        val text = """
            CURSO: Violão
            MODULO: Ritmo e levadas
            AULA: Levada de samba no violão
            ESTRUTURA:
            - Primeiros passos: Conhecer o violão; Primeiros acordes
            - Ritmo e levadas: Batida básica; Levada de samba no violão; Levada de bossa nova
            - Repertório: Tocar a primeira música completa
            TOPICOS:
            00:00 O padrão da levada | Ouça a contagem; Marque o tempo com o pé
            02:10 Mão direita passo a passo | Polegar no baixo; Dedos nas cordas agudas
            05:40 Juntando com os acordes | Troque de acorde sem parar a levada
        """.trimIndent()
        val rec = AiLogic.parseRecognition(text)
        assertNotNull(rec)
        assertEquals("Violão", rec!!.courseTitle)
        assertEquals("Ritmo e levadas", rec.moduleTitle)
        assertEquals("ia-violao", rec.plan.id)
        assertEquals(3, rec.plan.modules.size)
        assertEquals(3, rec.chapters.size)
        assertEquals(130, rec.chapters[1].startSeconds)
        assertEquals(2, rec.chapters[1].steps.size)
        // A aula reconhecida existe na estrutura guardada.
        assertTrue(rec.plan.modules[1].lessons.any { it.title == rec.lessonTitle })
    }

    @Test fun aiRecognitionToleratesMarkdownAndCommands() {
        val text = """
            Claro! Aqui está:
            **CURSO:** Python
            **MÓDULO:** Fundamentos
            **AULA:** Laços for e while
            **ESTRUTURA:**
            - Primeiros passos: Instalar o Python; Primeiros comandos
            - Fundamentos: Condicionais; Laços for e while
            **TÓPICOS:**
            00:00 Para que servem os laços | Repete sem copiar código
            01:30 O for na prática | Rode o exemplo ${'$'} python lacos.py; Mude o limite
        """.trimIndent()
        val rec = AiLogic.parseRecognition(text)
        assertNotNull(rec)
        assertEquals("Python", rec!!.courseTitle)
        assertEquals("Fundamentos", rec.moduleTitle)
        assertEquals("python lacos.py", rec.chapters[1].steps[0].command)
        // Sem curso ou sem tópicos: nada utilizável, não apaga o que existe.
        assertNull(AiLogic.parseRecognition("desculpe, não consegui"))
        assertNull(AiLogic.parseRecognition("CURSO: Python\nsem topicos aqui"))
        assertNull(AiLogic.parseRecognition("TOPICOS:\n00:00 Intro | Passo"))
    }

    @Test fun aiPlanIsReusedForNextVideosOfCourse() {
        val rec = AiLogic.parseRecognition("""
            CURSO: Violão
            MODULO: Ritmo e levadas
            AULA: Levada de samba no violão
            ESTRUTURA:
            - Primeiros passos: Conhecer o violão; Primeiros acordes
            - Ritmo e levadas: Batida básica; Levada de samba no violão
            TOPICOS:
            00:00 O padrão da levada | Ouça a contagem
        """.trimIndent())!!
        val first = savedVideo("v1", "Levada de samba no violão", "violão")
            .copy(chapters = rec.chapters, courseId = rec.plan.id,
                moduleTitle = rec.moduleTitle, lessonTitle = rec.lessonTitle)
        // Próximo vídeo do curso, ainda sem reconhecimento próprio:
        // reusa a estrutura guardada em vez da genérica.
        val next = savedVideo("v2", "Primeiros acordes no violão para iniciantes", "violão")
        val courses = CourseLogic.buildCourses(listOf(first, next), listOf(rec.plan))
        assertEquals(1, courses.size)
        assertEquals("Violão", courses[0].title)
        assertEquals(listOf("Primeiros passos", "Ritmo e levadas"),
            courses[0].modules.map { it.title })
        val saved = courses[0].modules.flatMap { it.lessons }
            .filter { it.tutorial != null }.map { it.tutorial!!.id }
        assertEquals(listOf("v2", "v1"), saved)
        assertEquals("Curso Violão · Ritmo e levadas · Aula 04",
            CourseLogic.placementLabel(listOf(first, next), first, listOf(rec.plan)))
        // Juntar estrutura nova não apaga módulos/aulas já guardados.
        val bigger = AiLogic.parseRecognition("""
            CURSO: Violão
            MODULO: Repertório
            AULA: Primeira música completa
            ESTRUTURA:
            - Primeiros passos: Conhecer o violão; Afinar o violão
            - Repertório: Primeira música completa
            TOPICOS:
            00:00 A música inteira | Toque junto
        """.trimIndent())!!
        val merged = CourseLogic.mergeAiPlan(rec.plan, bigger.plan)
        assertEquals(3, merged.modules.size)
        assertTrue(merged.modules[0].lessons.any { it.title == "Primeiros acordes" })
        assertTrue(merged.modules[0].lessons.any { it.title == "Afinar o violão" })
        assertTrue(merged.modules[1].lessons.any { it.title == "Levada de samba no violão" })
    }

    @Test fun genericChaptersAreWhatAiReplaces() {
        assertTrue(CourseLogic.hasGenericChapters(savedVideo("g1", "Qualquer vídeo")))
        assertFalse(CourseLogic.hasGenericChapters(TutorialLogic.sampleTutorial()))
    }

    @Test fun formatTimeWorks() {
        assertEquals("01:15", TutorialLogic.formatTime(75))
        assertEquals("12:40", TutorialLogic.formatTime(760))
        assertEquals("1:02:03", TutorialLogic.formatTime(3723))
    }
}
