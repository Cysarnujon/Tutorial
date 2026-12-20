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
        // FL Studio não é o topo: o curso é Música, e Produção Musical e
        // Home Studio são ramos SEPARADOS (coisas diferentes, sem título
        // composto com barra).
        assertEquals("Música", course.title)
        assertFalse(course.title.contains("/"))
        assertEquals(listOf("Produção Musical", "Home Studio"),
            course.branches.map { it.title })
        assertEquals(listOf("DAWs", "Teoria musical", "Composição e arranjo",
            "Mixagem e masterização"),
            course.branches[0].branches.map { it.title })
        val daws = course.branches[0].branches[0]
        assertEquals(listOf("FL Studio", "Ableton Live", "Reaper", "Logic Pro",
            "Cubase", "Studio One", "Pro Tools"),
            daws.branches.map { it.title })
        val flBranch = daws.branches[0]
        assertEquals(12, flBranch.modules.size)
        assertEquals("Primeiros passos", flBranch.modules[0].title)
        assertEquals("Ritmo e batida", flBranch.modules[1].title)
        assertEquals(1, course.savedCount)
        assertTrue(course.plannedCount >= 100)
        // A aula salva cai no lugar certo do conteúdo, não na ordem de salvar.
        val saved = course.modules.flatMap { it.lessons }.filter { it.tutorial != null }
        assertEquals(1, saved.size)
        assertEquals("Ritmo e batida", saved[0].moduleTitle)
        assertEquals("Produção Musical · DAWs · FL Studio", saved[0].branchTitle)
        // Numeração dentro do ramo do FL Studio, não da árvore inteira.
        assertEquals(7, saved[0].number)
        // O resto é estrutura pesquisável, sem vídeo ainda, pelo nome da aula.
        val placeholders = course.modules.flatMap { it.lessons }.filter { it.tutorial == null }
        assertEquals(course.plannedCount - 1, placeholders.size)
        assertTrue(placeholders.all { it.searchQuery.startsWith(it.title) })
        assertTrue(flBranch.modules.flatMap { it.lessons }
            .filter { it.tutorial == null }
            .all { it.searchQuery.contains("FL Studio") })
        assertEquals(
            "Música · Produção Musical · DAWs · FL Studio · Ritmo e batida · Aula 07",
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
        // Regras genéricas também em árvore: antes, durante e depois.
        assertEquals(listOf("Fundamentos de Violão", "Prática de Violão",
            "Avançado em Violão"), courses[0].branches.map { it.title })
        assertEquals(
            listOf("Primeiros passos", "Fundamentos", "Prática", "Aprofundamento", "Avançado"),
            courses[0].modules.map { it.title })
        val saved = courses[0].modules.flatMap { it.lessons }.single { it.tutorial != null }
        assertEquals("Fundamentos", saved.moduleTitle)
    }

    @Test fun oldSavedTutorialsMigrateWithoutLosingChapters() {
        // Exemplo antigo (sem topic) vira aula de Desenvolvimento Web,
        // no ramo Back-end > API, capítulos intactos.
        val sample = TutorialLogic.sampleTutorial()
        val courses = CourseLogic.buildCourses(listOf(sample))
        assertEquals("Desenvolvimento Web", courses[0].title)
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
        // Python não é o topo: o curso é Programação, Python é o ramo.
        assertEquals("Programação", rec!!.courseTitle)
        assertEquals("Linguagens > Python", rec.branchTitle)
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

    // Print do Fernando: "Produção Musical com FL Studio" (1 de 15) e
    // "Produção Musical no FL Studio" (1 de 13) eram DOIS cursos da mesma
    // matéria. Tem que ser um curso só, completo, com módulos limpos.
    private fun flStudioRecognition(course: String, module: String, lesson: String,
                                    structure: String) = AiLogic.parseRecognition("""
        CURSO: $course
        MODULO: $module
        AULA: $lesson
        ESTRUTURA:
        $structure
        TOPICOS:
        00:00 Começo | Passo um
        02:00 Meio | Passo dois
    """.trimIndent())!!

    @Test fun duplicateAiCourseNamesMergeIntoOneCompleteCourse() {
        val first = flStudioRecognition(
            "Produção Musical com FL Studio", "Módulo 2", "Usando o step sequencer", """
            - Módulo 1 (mais básico): Conhecendo a interface; Configurando o áudio; Ajustando o BPM
            - Módulo 2: Criando o primeiro pattern; Usando o step sequencer; Organizando o rack
            - Módulo 3: Introdução ao piano roll; Criando melodias
            """.trimIndent())
        val second = flStudioRecognition(
            "Produção Musical no FL Studio", "Mixagem", "Mixando os canais", """
            - Primeiros passos: Instalando o FL Studio; Conhecer a interface
            - Ritmo e batida: Ritmo e divisão de tempo; Montando a batida
            - Mixagem: Mixando os canais; Masterização e exportar
            """.trimIndent())
        // Nome variante, mesma matéria: mesmo id de curso.
        assertEquals(first.plan.id, second.plan.id)
        assertEquals("ia-producao-musical", first.plan.id)
        assertEquals(CourseLogic.subjectKey("Produção Musical com FL Studio"),
            CourseLogic.subjectKey("Produção Musical no FL Studio"))

        val v1 = savedVideo("fl-a", "Step sequencer no FL Studio", "produção musical")
            .copy(chapters = first.chapters, courseId = "ia-producao-musical-com-fl-studio",
                moduleTitle = "Módulo 2", lessonTitle = first.lessonTitle)
        val v2 = savedVideo("fl-b", "Mixagem no FL Studio", "FL Studio")
            .copy(chapters = second.chapters, courseId = "ia-producao-musical-no-fl-studio",
                moduleTitle = second.moduleTitle, lessonTitle = second.lessonTitle)
        // Planos guardados com os ids/nomes antigos duplicados.
        val storedFirst = first.plan.copy(id = "ia-producao-musical-com-fl-studio",
            title = "Produção Musical com FL Studio")
        val storedSecond = second.plan.copy(id = "ia-producao-musical-no-fl-studio",
            title = "Produção Musical no FL Studio")
        val courses = CourseLogic.buildCourses(listOf(v1, v2),
            listOf(storedFirst, storedSecond))
        assertEquals(1, courses.size)
        val course = courses[0]
        assertEquals("Música", course.title)
        assertEquals(2, course.savedCount)
        // Completo: união das duas hierarquias (+ mapa pronto longo), sem duplicar aula.
        assertTrue(course.plannedCount >= 100)
        val plannedTitles = course.modules.flatMap { it.lessons }
            .map { TutorialLogic.normalize(it.title) }
        assertEquals(plannedTitles.size, plannedTitles.distinct().size)
        // Módulo com nome do assunto, nunca "Módulo 1 — Módulo 1 (mais básico)".
        assertTrue(course.modules.none {
            it.title.contains("Módulo") || it.title.contains("básico)")
        })
        // Árvore completa: Produção Musical e Home Studio como ramos
        // separados dentro de Música, outras DAWs ao lado do FL.
        assertEquals(listOf("Produção Musical", "Home Studio"),
            course.branches.map { it.title })
        assertTrue(course.branches[0].branches[0].branches.any {
            it.title == "Ableton Live" })
        assertTrue(course.modules.any { it.title == "Ritmo e batida" })
        // Os dois vídeos salvos estão no mesmo curso, na ordem do conteúdo.
        val savedIds = course.modules.flatMap { it.lessons }
            .filter { it.tutorial != null }.map { it.tutorial!!.id }
        assertEquals(listOf("fl-a", "fl-b"), savedIds)
    }

    @Test fun migrationMergesStoredDuplicatesPreservingVideos() {
        val first = flStudioRecognition(
            "Produção Musical com FL Studio", "Módulo 1 (mais básico)",
            "Conhecendo a interface", """
            - Módulo 1 (mais básico): Conhecendo a interface; Configurando o áudio
            - Módulo 2: Criando o primeiro pattern
            """.trimIndent())
        val second = flStudioRecognition(
            "Produção Musical no FL Studio", "Ritmo e batida",
            "Ritmo e divisão de tempo", """
            - Primeiros passos: Instalando o FL Studio
            - Ritmo e batida: Ritmo e divisão de tempo; Montando a batida
            """.trimIndent())
        val v1 = savedVideo("fl-a", "Interface do FL Studio", "FL Studio")
            .copy(chapters = first.chapters, courseId = "ia-producao-musical-com-fl-studio",
                moduleTitle = "Módulo 1 (mais básico)", lessonTitle = first.lessonTitle)
        val v2 = savedVideo("fl-b", "Ritmo no FL Studio", "FL Studio")
            .copy(chapters = second.chapters, courseId = "ia-producao-musical-no-fl-studio",
                moduleTitle = second.moduleTitle, lessonTitle = second.lessonTitle)
        val stored = listOf(
            first.plan.copy(id = "ia-producao-musical-com-fl-studio",
                title = "Produção Musical com FL Studio"),
            second.plan.copy(id = "ia-producao-musical-no-fl-studio",
                title = "Produção Musical no FL Studio"))
        val (tutorials, plans) = CourseLogic.migrateCourses(listOf(v1, v2), stored)
        assertEquals(1, plans.size)
        // Migração: curso antigo de FL Studio vira ramo do assunto maior.
        assertEquals("Música", plans[0].title)
        assertTrue(CourseLogic.branchTitles(plans[0]).containsAll(
            listOf("Produção Musical", "Home Studio", "DAWs", "FL Studio",
                "Ableton Live")))
        // Vídeos reapontados para o curso único, capítulos intactos
        // (concluído é por id do tutorial, que não muda).
        assertTrue(tutorials.all { it.courseId == plans[0].id })
        assertEquals(v1.chapters, tutorials[0].chapters)
        assertEquals(v2.chapters, tutorials[1].chapters)
        assertEquals("Primeiros passos", tutorials[0].moduleTitle)
        assertEquals("Ritmo e batida", tutorials[1].moduleTitle)
        assertEquals("Produção Musical > DAWs > FL Studio", tutorials[0].branchTitle)
        assertEquals("Produção Musical > DAWs > FL Studio", tutorials[1].branchTitle)
        // E a tela mostra um curso só com os dois vídeos.
        val courses = CourseLogic.buildCourses(tutorials, plans)
        assertEquals(1, courses.size)
        assertEquals(2, courses[0].savedCount)
    }

    @Test fun aiExpansionFillsGapsAroundRelatedContent() {
        // Curso existente sem teoria nem repertório; vídeo novo traz os dois
        // assuntos relacionados e o curso EXPANDE preenchendo as lacunas,
        // na ordem de aprendizado, sem perder o que já tinha.
        val existing = AiLogic.parseRecognition("""
            CURSO: Violão
            MODULO: Ritmo e levadas
            AULA: Levada de samba no violão
            ESTRUTURA:
            - Primeiros passos: Conhecer o violão; Primeiros acordes
            - Ritmo e levadas: Batida básica; Levada de samba no violão
            TOPICOS:
            00:00 O padrão da levada | Ouça a contagem
        """.trimIndent())!!.plan
        val incoming = AiLogic.parseRecognition("""
            CURSO: Curso de Violão
            MODULO: Teoria musical
            AULA: Escalas e campo harmônico
            ESTRUTURA:
            - Primeiros passos: Conhecer o violão; Primeiros acordes
            - Teoria musical: Notas no braço do violão; Escalas e campo harmônico
            - Ritmo e levadas: Batida básica; Levada de samba no violão
            - Repertório: Tocar a primeira música completa
            TOPICOS:
            00:00 O campo harmônico | Monte os acordes da tonalidade
        """.trimIndent())!!.plan
        val merged = CourseLogic.mergeAiPlan(existing, incoming)
        assertEquals("Violão", merged.title)
        assertEquals(
            listOf("Primeiros passos", "Teoria musical", "Ritmo e levadas", "Repertório"),
            merged.modules.map { it.title })
        assertTrue(merged.modules[1].lessons.any { it.title == "Notas no braço do violão" })
        assertTrue(merged.modules[2].lessons.any { it.title == "Levada de samba no violão" })
    }

    @Test fun rulesExpansionAddsRelatedModuleWithSurroundingLessons() {
        // Sem IA: assunto relacionado novo (sound design) expande o curso
        // de FL Studio com as aulas que faltam ao redor do vídeo salvo.
        val ritmo = savedVideo("fl1", "Ritmo e Divisão de Tempo (Tutorial FL Studio #5)",
            "FL Studio")
        val soundDesign = savedVideo("fl9", "Sound design com Serum no FL Studio",
            "FL Studio sound design")
        val courses = CourseLogic.buildCourses(listOf(ritmo, soundDesign))
        assertEquals(1, courses.size)
        val course = courses[0]
        val expansion = course.modules.firstOrNull {
            it.title.contains("Sound design", ignoreCase = true)
        }
        assertNotNull(expansion)
        // O curso completo já tem o módulo: o vídeo cai nele, com as
        // aulas planejadas ao redor ainda sem vídeo.
        assertTrue(expansion!!.lessons.size >= 6)
        assertTrue(expansion.lessons.any { it.tutorial?.id == "fl9" })
        assertTrue(expansion.lessons.any { it.tutorial == null })
        // No lugar certo: depois do ritmo, antes da mixagem do FL.
        val titles = course.modules.map { it.title }
        assertTrue(titles.indexOf(expansion.title) <
            titles.indexOf("Mixagem no FL Studio"))
        assertTrue(titles.indexOf(expansion.title) >
            titles.indexOf("Ritmo e batida"))
    }

    @Test fun moduleNamesAreCleanedAndInferred() {
        assertEquals("", CourseLogic.cleanModuleTitle("Módulo 1 (mais básico)"))
        assertEquals("", CourseLogic.cleanModuleTitle("Módulo 2"))
        assertEquals("Ritmo e batida",
            CourseLogic.cleanModuleTitle("Módulo 2 — Ritmo e batida"))
        assertEquals("Primeiros passos",
            CourseLogic.cleanModuleTitle("Primeiros passos"))
        // Dois nomes diferentes da mesma matéria caem num curso só.
        assertEquals(AiLogic.courseIdFor("Produção Musical com FL Studio"),
            AiLogic.courseIdFor("Produção Musical no FL Studio"))
        assertEquals(AiLogic.courseIdFor("Curso de Violão"),
            AiLogic.courseIdFor("Violão para iniciantes"))
    }

    @Test fun emptyLessonSearchesByLessonNameWithSubjectContext() {
        // Tocar numa aula sem vídeo pesquisa o nome da aula + matéria,
        // nunca só o nome do curso.
        assertEquals("Ajustando o BPM FL Studio",
            CourseLogic.lessonSearchQuery("FL Studio", "Ajustando o BPM"))
        assertEquals("Primeiros acordes Violão",
            CourseLogic.lessonSearchQuery("Violão", "Primeiros acordes"))
        // Matéria já citada na aula não duplica.
        assertEquals("Instalar e configurar o FL Studio",
            CourseLogic.lessonSearchQuery("FL Studio", "Instalar e configurar o FL Studio"))
        // Na tela do curso, o placeholder carrega essa consulta.
        val fl = savedVideo("fl1", "Ritmo e Divisão de Tempo (Tutorial FL Studio #5)",
            "bom FL Studio")
        val course = CourseLogic.buildCourses(listOf(fl))[0]
        val placeholder = course.modules.flatMap { it.lessons }
            .first { it.title == "Montar a batida com drums" }
        assertNull(placeholder.tutorial)
        assertEquals("Montar a batida com drums FL Studio", placeholder.searchQuery)
        assertTrue(course.modules.flatMap { it.lessons }
            .filter { it.tutorial == null }
            .all { it.searchQuery.startsWith(it.title) })
    }

    @Test fun otherDawJoinsSameBigCourseAsSiblingBranch() {
        // Vídeo de outra DAW: mesmo curso grande, ramo irmão do FL Studio.
        val fl = savedVideo("fl1", "Ritmo e Divisão de Tempo (Tutorial FL Studio #5)",
            "FL Studio")
        val ableton = savedVideo("ab1", "Ableton Live para iniciante: conhecer a interface",
            "Ableton")
        val home = savedVideo("hs1", "Como montar um home studio barato", "home studio")
        val courses = CourseLogic.buildCourses(listOf(fl, ableton, home))
        assertEquals(1, courses.size)
        val course = courses[0]
        assertEquals("Música", course.title)
        assertEquals(3, course.savedCount)
        val savedByBranch = course.modules.flatMap { it.lessons }
            .filter { it.tutorial != null }
            .associate { it.tutorial!!.id to it.branchTitle }
        assertEquals("Produção Musical · DAWs · FL Studio", savedByBranch["fl1"])
        assertEquals("Produção Musical · DAWs · Ableton Live", savedByBranch["ab1"])
        assertEquals("Home Studio", savedByBranch["hs1"])
    }

    @Test fun knownToolsSitUnderBiggerSubject() {
        fun courseOf(title: String, topic: String): CourseView =
            CourseLogic.buildCourses(listOf(savedVideo("x", title, topic)))[0]
        val python = courseOf("Laços for e while em Python", "Python")
        assertEquals("Programação", python.title)
        assertEquals("Linguagens · Python",
            python.modules.flatMap { it.lessons }.single { it.tutorial != null }.branchTitle)
        val figma = courseOf("Auto Layout no Figma", "Figma")
        assertEquals("Design", figma.title)
        assertEquals("Ferramentas · Figma",
            figma.modules.flatMap { it.lessons }.single { it.tutorial != null }.branchTitle)
        val excel = courseOf("PROCV no Excel passo a passo", "Excel")
        assertEquals("Office", excel.title)
        assertEquals("Planilhas · Excel",
            excel.modules.flatMap { it.lessons }.single { it.tutorial != null }.branchTitle)
        val react = courseOf("Props e estado useState no React", "React")
        assertEquals("Desenvolvimento Web", react.title)
        assertEquals("Front-end · React",
            react.modules.flatMap { it.lessons }.single { it.tutorial != null }.branchTitle)
        val kotlin = courseOf("Telas e layouts com Jetpack Compose Kotlin", "Kotlin")
        assertEquals("Desenvolvimento Mobile", kotlin.title)
        assertEquals("Android (Kotlin)",
            kotlin.modules.flatMap { it.lessons }.single { it.tutorial != null }.branchTitle)
    }

    @Test fun aiPromptAsksBiggerSubjectForAnyField() {
        // Lógica geral: qualquer vídeo/assunto/matéria, inclusive nova.
        val prompt = AiLogic.buildPrompt(
            savedVideo("x1", "Stockfish: analisar partidas", "xadrez"))
        assertTrue(prompt.contains("qualquer vídeo, qualquer assunto, qualquer"))
        assertTrue(prompt.contains("ASSUNTO MAIOR"))
        assertTrue(prompt.contains("irmãos"))
        assertTrue(prompt.contains("antes"))
        assertTrue(prompt.contains("depois"))
        assertTrue(prompt.contains("matéria nova"))
        assertTrue(prompt.contains("RAMO:"))
        // Tópicos detalhados e enrolação marcada para pular.
        assertTrue(prompt.contains("DETALHADOS"))
        assertTrue(prompt.contains("passo a passo"))
        assertTrue(prompt.contains("Pular: propaganda/intro"))
        // Sem legenda: estimado, sem fingir precisão.
        assertTrue(prompt.contains("Sem legenda pública acessível"))
        // Curso completo sem limite pequeno e sem título composto com barra.
        assertTrue(prompt.contains("100"))
        assertTrue(prompt.contains("sem limite pequeno"))
        assertTrue(prompt.contains("RAMOS SEPARADOS"))
        assertTrue(prompt.contains("NUNCA junte coisas diferentes"))
        assertFalse(prompt.contains("6 a 14 linhas"))
        assertFalse(prompt.contains("2 a 4 aulas por módulo"))
    }

    @Test fun aiNewFieldOutsideMapsBuildsWholeTree() {
        // Matéria nova sem mapa pronto (xadrez/Stockfish): a IA monta a
        // árvore do campo maior, com irmãos ao lado e antes/depois.
        val rec = AiLogic.parseRecognition("""
            CURSO: Jogos de estratégia
            RAMO: Xadrez > Ferramentas digitais
            MODULO: Análise com engine
            AULA: Analisar partidas com Stockfish
            ESTRUTURA:
            - Fundamentos dos jogos de tabuleiro > Primeiros passos: Regras e objetivo; Notação e registro
            - Xadrez > Fundamentos: Movimentos das peças; Aberturas essenciais
            - Xadrez > Ferramentas digitais > Análise com engine: Instalar o Stockfish; Analisar partidas com Stockfish
            - Damas > Fundamentos: Movimentos e capturas; Estratégia básica
            - Go > Fundamentos: Território e capturas; Primeiras partidas
            - Xadrez > Avançado: Finais de partida; Preparação de torneio
            TOPICOS:
            00:00-01:10 Pular: propaganda/intro | Trecho de enrolação, pule para o próximo tópico
            01:10 Instalar o Stockfish | Baixe a versão mais recente; Extraia o arquivo; Abra a engine no programa de xadrez
            03:40 Analisar a partida | Importe o PGN da partida; Ligue a análise; Compare os três melhores lances
        """.trimIndent())!!
        assertEquals("Jogos de estratégia", rec.courseTitle)
        assertEquals("Xadrez > Ferramentas digitais", rec.branchTitle)
        assertEquals("Análise com engine", rec.moduleTitle)
        val branches = CourseLogic.branchTitles(rec.plan)
        assertTrue(branches.containsAll(listOf("Xadrez", "Damas", "Go",
            "Ferramentas digitais")))
        // Capítulo de pular com faixa exata, e passos detalhados preservados.
        val skip = rec.chapters[0]
        assertTrue(skip.skip)
        assertEquals("Pular: propaganda/intro", skip.title)
        assertEquals(0, skip.startSeconds)
        assertEquals(70, skip.endSeconds)
        assertEquals(listOf(0 to 70), TutorialLogic.skipRanges(rec.chapters))
        assertEquals(3, rec.chapters[1].steps.size)
        assertEquals(3, rec.chapters[2].steps.size)
        // O vídeo salvo cai no ramo certo da árvore nova.
        val saved = savedVideo("x1", "Stockfish: analisar partidas", "xadrez")
            .copy(chapters = rec.chapters, courseId = rec.plan.id,
                branchTitle = rec.branchTitle, moduleTitle = rec.moduleTitle,
                lessonTitle = rec.lessonTitle, topicsSource = "legenda")
        val courses = CourseLogic.buildCourses(listOf(saved), listOf(rec.plan))
        assertEquals(1, courses.size)
        assertEquals("Jogos de estratégia", courses[0].title)
        val lesson = courses[0].modules.flatMap { it.lessons }
            .single { it.tutorial != null }
        assertEquals("Xadrez · Ferramentas digitais", lesson.branchTitle)
    }

    @Test fun genericRulesExpansionAddsSiblingBranch() {
        // Sem IA e sem mapa: assunto relacionado novo vira ramo irmão na
        // árvore genérica, antes do avançado, sem criar curso separado.
        val base = savedVideo("v1", "Acordes básicos no violão", "violão")
        val related = savedVideo("v2", "Fingerstyle no violão para iniciantes",
            "violão fingerstyle")
        val courses = CourseLogic.buildCourses(listOf(base, related))
        assertEquals(1, courses.size)
        val titles = courses[0].branches.map { it.title }
        assertTrue(titles.any { it.contains("Fingerstyle", ignoreCase = true) })
        assertTrue(titles.indexOfFirst { it.contains("Fingerstyle", ignoreCase = true) } <
            titles.indexOf("Avançado em Violão"))
        val saved = courses[0].modules.flatMap { it.lessons }
            .filter { it.tutorial != null }.map { it.tutorial!!.id }
        assertEquals(setOf("v1", "v2"), saved.toSet())
    }

    @Test fun skipChaptersParseAndRanges() {
        // IA marca enrolação com faixa; descrição com "se inscreva" também.
        val chapters = TutorialLogic.parseManualChapters("""
            00:00-01:20 Pular: propaganda/intro | Pule para o próximo tópico
            01:20 Conteúdo de verdade | Faça o passo um; Faça o passo dois
            05:00-05:45 Pular: patrocínio | Anúncio do patrocinador
            05:45 Continua o conteúdo | Passo final
        """.trimIndent())
        assertEquals(4, chapters.size)
        assertTrue(chapters[0].skip)
        assertEquals(80, chapters[0].endSeconds)
        assertFalse(chapters[1].skip)
        assertEquals(listOf(0 to 80, 300 to 345),
            TutorialLogic.skipRanges(chapters))
        // Ida e volta pelo editor preserva a faixa.
        val again = TutorialLogic.parseManualChapters(
            TutorialLogic.manualChaptersText(chapters))
        assertEquals(chapters.map { it.title to it.endSeconds },
            again.map { it.title to it.endSeconds })
        val fromDesc = TutorialLogic.parseChaptersFromDescription("""
            00:00 Vinheta e se inscreva no canal
            01:30 Começa o tutorial
        """.trimIndent())
        assertTrue(fromDesc[0].skip)
        assertEquals(listOf(0 to 90), TutorialLogic.skipRanges(fromDesc))
        // Aula sobre marketing de verdade não é marcada para pular.
        assertFalse(TutorialLogic.isSkipChapterTitle("Criar propaganda para redes sociais"))
    }

    @Test fun captionTracksChooseBestAndParseFormats() {
        val playerJson = """
            {"videoDetails":{"shortDescription":"Descrição do vídeo\ncom tempos"},
             "captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[
              {"baseUrl":"https://www.youtube.com/api/timedtext?v=x\u0026lang=en","name":{"simpleText":"English"},"languageCode":"en","kind":"asr"},
              {"baseUrl":"https://www.youtube.com/api/timedtext?v=x\u0026lang=pt","name":{"simpleText":"Português (automática)"},"languageCode":"pt","kind":"asr"},
              {"baseUrl":"https://www.youtube.com/api/timedtext?v=x\u0026lang=pt-BR","name":{"simpleText":"Português"},"languageCode":"pt-BR"}
             ]}}}
        """.trimIndent()
        val tracks = CaptionLogic.parseCaptionTracks(playerJson)
        assertEquals(3, tracks.size)
        assertEquals("Descrição do vídeo\ncom tempos",
            CaptionLogic.parseShortDescription(playerJson))
        val chosen = CaptionLogic.chooseTrack(tracks)!!
        // Português manual ganha da automática e do inglês.
        assertEquals("pt-BR", chosen.languageCode)
        assertFalse(chosen.automatic)
        assertTrue(chosen.baseUrl.contains("&lang=pt-BR"))

        val json3 = """{"events":[
            {"tStartMs":0,"dDurationMs":4000,"segs":[{"utf8":"Fala aí, se inscreva no canal"}]},
            {"tStartMs":80000,"dDurationMs":3000,"segs":[{"utf8":"Agora o conteúdo "},{"utf8":"de verdade"}]}
        ]}"""
        val fromJson3 = CaptionLogic.parseTranscript(json3)
        assertEquals(2, fromJson3.size)
        assertEquals(0, fromJson3[0].startSeconds)
        assertEquals(80, fromJson3[1].startSeconds)
        assertEquals("Agora o conteúdo de verdade", fromJson3[1].text)

        val xml = """<transcript>
            <text start="0" dur="4.5">Intro enrolada &amp; propaganda</text>
            <text start="65.2" dur="3">Passo um do tutorial</text>
        </transcript>"""
        val fromXml = CaptionLogic.parseTranscript(xml)
        assertEquals(2, fromXml.size)
        assertEquals("Intro enrolada & propaganda", fromXml[0].text)
        assertEquals(65, fromXml[1].startSeconds)

        val srv3 = """<timedtext><body>
            <p t="1000" d="2000"><s>Primeira fala</s></p>
            <p t="90000" d="2500"><s>Conteúdo</s> <s>principal</s></p>
        </body></timedtext>"""
        val fromSrv3 = CaptionLogic.parseTranscript(srv3)
        assertEquals(2, fromSrv3.size)
        assertEquals(90, fromSrv3[1].startSeconds)

        val vtt = """
            WEBVTT

            00:00.000 --> 00:04.000
            Vinheta do canal

            01:20.000 --> 01:24.000
            Começa o passo a passo
        """.trimIndent()
        val fromVtt = CaptionLogic.parseTranscript(vtt)
        assertEquals(2, fromVtt.size)
        assertEquals(80, fromVtt[1].startSeconds)

        // Lista timedtext antiga como reserva.
        val list = CaptionLogic.parseTimedTextTrackList(
            """<transcript_list><track lang_code="pt" kind="asr" name=""/></transcript_list>""",
            "dQw4w9WgXcQ")
        assertEquals(1, list.size)
        assertTrue(list[0].automatic)
        assertTrue(list[0].baseUrl.contains("lang=pt"))
    }

    @Test fun transcriptForPromptKeepsExactTimes() {
        val segments = listOf(
            CaptionSegment(0, 5, "Fala aí pessoal, se inscreva no canal"),
            CaptionSegment(5, 12, "e ativa o sininho para não perder nada"),
            CaptionSegment(80, 86, "Agora sim, abra o programa e clique em novo projeto"),
            CaptionSegment(86, 92, "e escolha o modelo em branco"))
        val formatted = CaptionLogic.formatForPrompt(segments)
        assertTrue(formatted.contains("[00:00-00:12]"))
        assertTrue(formatted.contains("se inscreva"))
        assertTrue(formatted.contains("[01:20-01:32]"))
        // Prompt com transcrição pede tempos exatos da legenda.
        val prompt = AiLogic.buildPrompt(
            savedVideo("t1", "Tutorial qualquer", "tema"), transcript = formatted)
        assertTrue(prompt.contains("TRANSCRIÇÃO da legenda pública"))
        assertTrue(prompt.contains("[01:20-01:32]"))
        assertTrue(prompt.contains("tempos exatos"))
    }

    @Test fun formatTimeWorks() {
        assertEquals("01:15", TutorialLogic.formatTime(75))
        assertEquals("12:40", TutorialLogic.formatTime(760))
        assertEquals("1:02:03", TutorialLogic.formatTime(3723))
    }

    @Test fun compositeCourseTitleBecomesBiggerFieldWithSeparateBranches() {
        // "Produção Musical / Home Studio" são coisas diferentes: título
        // vira o campo maior (Música) e cada uma é um ramo separado.
        assertEquals("Música",
            CourseLogic.cleanCourseTitle("Produção Musical / Home Studio"))
        assertEquals("Office", CourseLogic.cleanCourseTitle("Planilhas / Office"))
        assertFalse(CourseLogic.cleanCourseTitle("Desenho / Pintura").contains("/"))
        val rec = AiLogic.parseRecognition("""
            CURSO: Produção Musical / Home Studio
            RAMO: Produção Musical > DAWs > FL Studio
            MODULO: Ritmo e batida
            AULA: Ritmo e divisão de tempo
            ESTRUTURA:
            - Produção Musical > DAWs > FL Studio > Ritmo e batida: Ritmo e divisão de tempo; Montar a batida com drums
            - Home Studio > Equipamentos: Montar o home studio; Interface, microfone e fone
            TOPICOS:
            00:00 Ritmo e divisão de tempo | Ajuste o BPM; Marque os tempos no step sequencer
        """.trimIndent())!!
        assertEquals("Música", rec.courseTitle)
        assertFalse(rec.plan.title.contains("/"))
        assertEquals(listOf("Produção Musical", "Home Studio"),
            rec.plan.branches.map { it.title })
        assertEquals("Produção Musical > DAWs > FL Studio", rec.branchTitle)
        // Migração do plano guardado com título composto preserva o vídeo.
        val stored = rec.plan.copy(title = "Produção Musical / Home Studio")
        val video = savedVideo("fl1", "Ritmo e Divisão de Tempo (Tutorial FL Studio #5)",
            "FL Studio").copy(chapters = rec.chapters, courseId = rec.plan.id,
            branchTitle = "DAWs > FL Studio", moduleTitle = rec.moduleTitle,
            lessonTitle = rec.lessonTitle)
        val (tutorials, plans) = CourseLogic.migrateCourses(listOf(video), listOf(stored))
        assertEquals("Música", plans[0].title)
        assertEquals(rec.chapters, tutorials[0].chapters)
        assertEquals("Produção Musical > DAWs > FL Studio", tutorials[0].branchTitle)
    }

    @Test fun aiLongCourseWithManyLessonsIsAcceptedWithoutCut() {
        // Curso de verdade: 25 módulos x 6 aulas = 150 aulas, sem corte
        // de linhas, módulos nem aulas por módulo no parser/fusão.
        fun recognition(modules: IntRange, lessonsPerModule: Int,
                        lessonOffset: Int = 0): AiRecognition {
            val structure = modules.joinToString("\n") { m ->
                val lessons = (1..lessonsPerModule).joinToString("; ") { l ->
                    "Conteúdo detalhado %03d".format(lessonOffset + (m - 1) * 6 + l)
                }
                "- Observação > Área %02d: %s".format(m, lessons)
            }
            return AiLogic.parseRecognition("""
                CURSO: Astronomia
                RAMO: Observação
                MODULO: Área 01
                AULA: Conteúdo detalhado 001
                ESTRUTURA:
                $structure
                TOPICOS:
                00:00 Começo | Passo um detalhado
            """.trimIndent())!!
        }
        val rec = recognition(1..25, 6)
        assertEquals("Astronomia", rec.courseTitle)
        assertEquals(25, rec.plan.modules.size)
        assertEquals(150, rec.plan.modules.sumOf { it.lessons.size })
        // Expansão posterior também sem teto: módulo passa de 10 aulas e
        // o curso passa de 25 módulos, preservando o que já existia.
        val incoming = AiLogic.parseRecognition("""
            CURSO: Astronomia
            RAMO: Observação
            MODULO: Área 01
            AULA: Conteúdo detalhado 001
            ESTRUTURA:
            - Observação > Área 01: ${(157..166).joinToString("; ") {
                "Conteúdo detalhado %03d".format(it) }}
            - Observação > Área 26: ${(151..156).joinToString("; ") {
                "Conteúdo detalhado %03d".format(it) }}
            TOPICOS:
            00:00 Começo | Passo um detalhado
        """.trimIndent())!!.plan
        val merged = CourseLogic.mergeAiPlan(rec.plan, incoming)
        assertEquals(26, merged.modules.size)
        assertEquals(16, merged.modules.first { it.title == "Área 01" }.lessons.size)
        assertEquals(166, merged.modules.sumOf { it.lessons.size })
    }

    @Test fun knownMapsAreLongCompleteCourses() {
        // Mapas prontos são cursos completos e longos, não resumos.
        val counts = CourseLogic.knownCourses.associate {
            it.title to it.modules.sumOf { m -> m.lessons.size }
        }
        assertTrue(counts.getValue("Música") >= 150)
        assertTrue(counts.values.all { it >= 80 })
        assertTrue(CourseLogic.knownCourses.none { it.title.contains("/") })
        val fl = CourseLogic.knownCourses.first { it.title == "Música" }
            .branches.first { it.title == "Produção Musical" }
            .children.first { it.title == "DAWs" }
            .children.first { it.title == "FL Studio" }
        assertTrue(fl.allModules.sumOf { it.lessons.size } >= 60)
        // Estrutura genérica também é longa.
        assertTrue(CourseLogic.genericPlan("Violão").modules
            .sumOf { it.lessons.size } >= 30)
    }

    @Test fun treeIsCachedAndFastToRebuild() {
        // Performance: montar os cursos de novo com os mesmos dados reusa
        // o resultado guardado (mesma instância), sem remontar a árvore.
        val fl = Tutorial("cache-fl", "Ritmo e Divisão de Tempo (Tutorial FL Studio #5)",
            "abc12345678", listOf(TutorialChapter("Início", 0)), topic = "bom FL Studio")
        val tutorials = listOf(fl, TutorialLogic.sampleTutorial())
        val first = CourseLogic.buildCourses(tutorials, emptyList())
        val second = CourseLogic.buildCourses(tutorials, emptyList())
        assertSame(first, second)
        // Normalização sem regex: acento some, palavra inteira casa.
        assertEquals("producao musical", TutorialLogic.normalize("Produção Musical"))
        assertTrue(TutorialLogic.containsPhrase("aula de mixagem no fl", "mixagem"))
        assertFalse(TutorialLogic.containsPhrase("sequencia ritmica", "eq"))
        // Vídeo novo invalida o cache e aparece, sem perder o que existia.
        val more = tutorials + Tutorial("cache-novo", "Mixagem de voz no FL Studio",
            "def12345678", listOf(TutorialChapter("Início", 0)), topic = "FL Studio")
        val third = CourseLogic.buildCourses(more, emptyList())
        assertNotSame(first, third)
        assertEquals(2, third.first { it.title == "Música" }.savedCount)
    }

    @Test fun categoryMappingPromptAndParser() {
        // Mapeamento da categoria principal do início ao fim.
        val prompt = AiAssistantLogic.buildCategoryPrompt("Música")
        assertTrue(prompt.contains("MAPEAMENTO COMPLETO"))
        assertTrue(prompt.contains("do início ao fim"))
        assertTrue(prompt.contains("primeiro fundamento"))
        assertTrue(prompt.contains("mais avançado"))
        assertTrue(prompt.contains("100"))
        val plan = AiAssistantLogic.parseCategoryPlan("""
            CURSO: Música
            ESTRUTURA:
            - Produção Musical > DAWs > FL Studio > Primeiros passos: Instalar e configurar; Conhecer a interface
            - Produção Musical > DAWs > FL Studio > Ritmo e batida: Ritmo e divisão de tempo; Montar a batida
            - Home Studio > Equipamentos: Interface e microfone; Monitores de áudio
            - Teoria musical > Fundamentos: Notas e escalas; Acordes
        """.trimIndent(), "Música")!!
        assertEquals("Música", plan.title)
        assertTrue(plan.modules.sumOf { it.lessons.size } >= 8)
        assertTrue(CourseLogic.branchTitles(plan).contains("Home Studio"))
        assertTrue(CourseLogic.branchTitles(plan).contains("FL Studio"))
        assertNull(AiAssistantLogic.parseCategoryPlan("sem estrutura nenhuma", ""))
    }

    @Test fun aiAssistantActionsAreParsedAndExecuted() {
        // Ícone de IA: pedir para ela fazer coisas no app.
        val map = AiAssistantLogic.parseAssistantReply("""
            ACAO: mapear
            ALVO: música
            RESPOSTA: Vou mapear a categoria música do início ao fim.
        """.trimIndent())
        assertEquals(AiAction.MapCategory("música"), map.action)
        assertTrue(map.answer.contains("mapear"))
        assertEquals(AiAction.GenerateTopics, AiAssistantLogic.parseAssistantReply(
            "ACAO: gerar_topicos\nALVO:\nRESPOSTA: Gerando.").action)
        assertEquals(AiAction.Open("mixagem"), AiAssistantLogic.parseAssistantReply(
            "ACAO: abrir\nALVO: mixagem\nRESPOSTA: Achando.").action)
        assertEquals(AiAction.None, AiAssistantLogic.parseAssistantReply(
            "O céu é azul por causa da dispersão da luz.").action)
        // Pedido claro reconhecido localmente (reserva).
        assertEquals(AiAction.MapCategory("música"),
            AiAssistantLogic.localAction("mapeia a categoria música"))
        assertEquals(AiAction.MapCategory("violão"),
            AiAssistantLogic.localAction("monta um curso de violão"))
        assertEquals(AiAction.GenerateTopics,
            AiAssistantLogic.localAction("gera os tópicos desse vídeo"))
        assertEquals(AiAction.Open("mixagem"),
            AiAssistantLogic.localAction("acha a aula de mixagem"))
        assertNull(AiAssistantLogic.localAction("por que o céu é azul?"))
        val prompt = AiAssistantLogic.buildAssistantPrompt("mapeia a categoria música")
        assertTrue(prompt.contains("ACAO:"))
        assertTrue(prompt.contains("mapear uma categoria"))
    }

    @Test fun corruptedPrimaryRecoversFromBackup() {
        // Principal corrompido, reserva boa: recupera da reserva e avisa.
        val parse: (String) -> List<String>? = { raw ->
            if (raw.startsWith("ok:")) listOf(raw.removePrefix("ok:")) else null
        }
        val recovered = DataRecovery.choose("{quebrado", "ok:curso", parse)
        assertEquals(DataRecovery.Source.BACKUP, recovered.source)
        assertEquals(listOf("curso"), recovered.value)
        assertTrue(recovered.recoveredFromBackup)
        // Principal bom manda, reserva nem é olhada.
        val primary = DataRecovery.choose("ok:principal", "{quebrado", parse)
        assertEquals(DataRecovery.Source.PRIMARY, primary.source)
        assertEquals(listOf("principal"), primary.value)
        // Primeiro uso: vazio não é corrupção.
        assertEquals(DataRecovery.Source.EMPTY,
            DataRecovery.choose(null, "", parse).source)
        // Os dois corrompidos: avisa, não inventa valor.
        val both = DataRecovery.choose("{a", "{b", parse)
        assertEquals(DataRecovery.Source.BOTH_CORRUPT, both.source)
        assertNull(both.value)
        assertTrue(both.bothCorrupt)
    }

    @Test fun backupRotationNeverContaminatesGoodReserve() {
        val parse: (String) -> String? = { if (it.startsWith("ok")) it else null }
        // Principal íntegro vira reserva antes de sobrescrever.
        assertTrue(DataRecovery.shouldRotateBackup("ok:velho", "ok:novo", parse))
        // Principal corrompido NÃO sobrescreve a reserva boa.
        assertFalse(DataRecovery.shouldRotateBackup("{quebrado", "ok:novo", parse))
        // Sem mudança ou sem principal: nada a rotacionar.
        assertFalse(DataRecovery.shouldRotateBackup("ok:igual", "ok:igual", parse))
        assertFalse(DataRecovery.shouldRotateBackup(null, "ok:novo", parse))
    }

    @Test fun corruptedJsonParsesToNullNotEmpty() {
        assertNull(TutorialStore.parseTutorialsJson("{quebrado"))
        assertNull(TutorialStore.parseTutorialsJson("[]"))
        assertNull(TutorialStore.parseTutorialsJson("nao e json"))
        assertNull(TutorialStore.parseAiPlansJson("{quebrado"))
        assertEquals(0, TutorialStore.parseAiPlansJson("[]")!!.size)
        assertNull(TutorialStore.parseBackupJson("{quebrado"))
        assertNull(TutorialStore.parseBackupJson(
            "{\"app\":\"Outro\",\"tutorials\":[]}"))
    }

    @Test fun backupExportImportRoundTripAndMergeKeepsEverything() {
        val sample = TutorialLogic.sampleTutorial()
        val json = TutorialStore.exportBackupJson(
            listOf(sample), emptyList(), setOf("aula-1"), listOf("pergunta"))
        val back = TutorialStore.parseBackupJson(json)
        assertNotNull(back)
        assertEquals(sample.id, back!!.tutorials[0].id)
        assertEquals(sample.chapters.size, back.tutorials[0].chapters.size)
        assertEquals(setOf("aula-1"), back.done)
        assertEquals(listOf("pergunta"), back.history)
        // Mesclar: importado vence no mesmo id, só-local não some.
        val localOnly = sample.copy(id = "local", title = "Só local")
        val importedNewer = sample.copy(title = "Versão do backup")
        val merged = DataRecovery.mergeTutorials(
            listOf(sample, localOnly), listOf(importedNewer))
        assertEquals(2, merged.size)
        assertEquals("Versão do backup", merged.first { it.id == sample.id }.title)
        assertTrue(merged.any { it.id == "local" })
    }
}
