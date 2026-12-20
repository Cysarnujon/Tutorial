package com.nexus.tutorial

import java.net.URLEncoder
import java.text.Normalizer

data class TutorialStep(val text: String, val command: String? = null)
data class TutorialChapter(
    val title: String,
    val startSeconds: Int,
    val steps: List<TutorialStep> = emptyList()
)
data class Tutorial(
    val id: String,
    val title: String,
    val videoId: String,
    val chapters: List<TutorialChapter>,
    /** Tema pesquisado quando o vídeo foi salvo (ajuda a achar o curso). */
    val topic: String = "",
    /** Lugar reconhecido pela IA na hierarquia (vazio = regras por palavra-chave). */
    val courseId: String = "",
    val moduleTitle: String = "",
    val lessonTitle: String = ""
)

/** Decisão da pesquisa da tela inicial, testável sem Android. */
sealed class SearchDecision {
    object Empty : SearchDecision()
    data class Video(val videoId: String) : SearchDecision()
    data class Match(val tutorial: Tutorial) : SearchDecision()
    /** Texto sem tutorial salvo: abre direto os vídeos dentro do app, sem cartão. */
    data class DirectSearch(val query: String) : SearchDecision()
}

object TutorialLogic {
    fun parseYouTubeId(input: String): String? {
        val s = input.trim()
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(s)) return s
        val patterns = listOf(
            Regex("(?:youtube\\.com/(?:watch\\?[^#]*v=|embed/|shorts/|live/))([A-Za-z0-9_-]{11})"),
            Regex("(?:youtu\\.be/)([A-Za-z0-9_-]{11})")
        )
        for (p in patterns) p.find(s)?.let { return it.groupValues[1] }
        return null
    }

    /** Resultados carregados na WebView interna; nenhum caminho abre o app/site fora do APK. */
    fun internalSearchUrl(query: String): String =
        "https://m.youtube.com/results?search_query=" +
            URLEncoder.encode("$query tutorial passo a passo", "UTF-8")

    /**
     * Host do player incorporado (player direto, nunca página do YouTube).
     * Tentativa 0: youtube.com. Tentativa 1: youtube-nocookie.com, para o
     * caso de o primeiro host ser recusado; dono que desligou a incorporação
     * bloqueia os dois, e aí a tela mostra capa + "Buscar outro vídeo".
     */
    fun embedHost(attempt: Int): String =
        if (attempt >= 1) "https://www.youtube-nocookie.com" else "https://www.youtube.com"

    /** Próxima tentativa de player após erro, ou null se já tentou os dois hosts. */
    fun nextEmbedAttempt(currentAttempt: Int, errorCode: Int): Int? =
        if (currentAttempt == 0 && (isEmbedBlockedError(errorCode) || errorCode == 5)) 1 else null

    /** Erros do player incorporado que indicam reprodução fora do embed bloqueada pelo dono. */
    fun isEmbedBlockedError(code: Int): Boolean = code == 101 || code == 150 || code == 152

    fun formatTime(totalSeconds: Int): String {
        val s = totalSeconds.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }

    private fun timeToSeconds(h: String?, m: String, sec: String): Int =
        (h?.toIntOrNull() ?: 0) * 3600 + m.toInt() * 60 + sec.toInt()

    /** Capítulos da descrição: linhas "01:15 Título" ou "1:02:03 - Título". */
    fun parseChaptersFromDescription(description: String): List<TutorialChapter> {
        val re = Regex("""(?:^|\s)(?:(\d+):)?([0-5]?\d):([0-5]\d)\s*[-–—:.]?\s*(.+)$""")
        val out = mutableListOf<TutorialChapter>()
        for (raw in description.lines()) {
            val line = raw.trim().trim('-', '•', '*', ' ')
            val m = re.find(line) ?: continue
            val title = m.groupValues[4].trim().trim('-', '–', '—', ':', ' ')
            if (title.length < 2) continue
            out += TutorialChapter(title, timeToSeconds(m.groupValues[1].ifEmpty { null }, m.groupValues[2], m.groupValues[3]))
        }
        return out.distinctBy { it.startSeconds }.sortedBy { it.startSeconds }
    }

    /**
     * Cadastro manual, uma linha por capítulo:
     * 01:15 Título | Passo um; Passo dois $ npm init -y; Passo três
     * O trecho depois de $ vira o comando copiável daquele passo.
     */
    fun parseManualChapters(text: String): List<TutorialChapter> {
        val chapters = mutableListOf<TutorialChapter>()
        for (raw in text.lines()) {
            val line = raw.trim(); if (line.isEmpty()) continue
            val head = line.substringBefore('|').trim()
            val m = Regex("""^(?:(\d+):)?([0-5]?\d):([0-5]\d)\s+(.+)$""").find(head)
            val title: String; val seconds: Int
            if (m != null) {
                seconds = timeToSeconds(m.groupValues[1].ifEmpty { null }, m.groupValues[2], m.groupValues[3])
                title = m.groupValues[4].trim()
            } else { seconds = chapters.lastOrNull()?.startSeconds?.plus(60) ?: 0; title = head }
            val stepsText = if (line.contains('|')) line.substringAfter('|') else ""
            val steps = stepsText.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
                if (part.contains('$')) TutorialStep(part.substringBefore('$').trim(), part.substringAfter('$').trim().ifEmpty { null })
                else TutorialStep(part, extractCommand(part))
            }
            chapters += TutorialChapter(title, seconds, steps)
        }
        return chapters.sortedBy { it.startSeconds }
    }

    fun manualChaptersText(chapters: List<TutorialChapter>): String = chapters.joinToString("\n") { c ->
        val steps = c.steps.joinToString("; ") { s -> if (s.command != null) "${s.text} $ ${s.command}" else s.text }
        "${formatTime(c.startSeconds)} ${c.title}" + if (steps.isNotEmpty()) " | $steps" else ""
    }

    /** Comando entre aspas simples depois de palavras como rode/execute, ou linha de terminal conhecida. */
    fun extractCommand(text: String): String? {
        Regex("""'([^']{2,})'""").find(text)?.let { cand ->
            val c = cand.groupValues[1].trim()
            val starters = listOf("npm ", "npx ", "node ", "git ", "cd ", "mkdir", "yarn ", "pnpm ", "pip ", "python", "./", "sudo ", "docker", "curl ")
            if (starters.any { c.startsWith(it) }) return c
        }
        return null
    }

    fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    /** Resposta local: busca nos capítulos/passos. Null = não achou no conteúdo. */
    fun localAnswer(tutorial: Tutorial, question: String): String? {
        val stop = setOf("como", "que", "qual", "para", "pra", "com", "sem", "uma", "um", "o", "a", "de", "do", "da", "em", "no", "na", "e", "eu", "me", "isso", "esse", "essa", "fazer", "faz")
        val words = normalize(question).split(Regex("[^a-z0-9]+")).filter { it.length > 2 && it !in stop }
        if (words.isEmpty()) return null
        data class Hit(val score: Int, val chapter: TutorialChapter, val step: TutorialStep?)
        val hits = mutableListOf<Hit>()
        for (c in tutorial.chapters) {
            val titleN = normalize(c.title)
            var score = words.count { titleN.contains(it) } * 2
            if (score > 0) hits += Hit(score, c, null)
            for (s in c.steps) {
                val textN = normalize(s.text + " " + (s.command ?: ""))
                score = words.count { textN.contains(it) }
                if (score > 0) hits += Hit(score, c, s)
            }
        }
        val best = hits.sortedByDescending { it.score }.take(3)
        if (best.isEmpty()) return null
        val sb = StringBuilder("Pelo conteúdo do tutorial:\n")
        for (h in best) {
            sb.append("• [${formatTime(h.chapter.startSeconds)}] ${h.chapter.title}")
            if (h.step != null) {
                sb.append(" — ${h.step.text}")
                if (h.step.command != null) sb.append("\n  Comando: ${h.step.command}")
            }
            sb.append("\n")
        }
        sb.append("Toque no capítulo para pular o vídeo até lá.")
        return sb.toString().trim()
    }

    /**
     * Pesquisa por texto na tela inicial: casa com tutorial salvo/exemplo
     * pelo título e capítulos (sem acento). Null = não achou; a pesquisa
     * então abre direto os vídeos dentro do app, sem cartão intermediário.
     */
    fun findMatchingTutorial(tutorials: List<Tutorial>, query: String): Tutorial? {
        val q = normalize(query).trim()
        if (q.isEmpty()) return null
        val words = q.split(Regex("[^a-z0-9]+")).filter { it.length > 2 }
        var best: Tutorial? = null; var bestScore = 0
        for (t in tutorials) {
            val hay = normalize(t.title + " " + t.chapters.joinToString(" ") { it.title })
            var score = words.count { hay.contains(it) }
            if (hay.contains(q)) score += 3
            // Sinônimos dos chips da tela inicial.
            if (q.contains("api") && hay.contains("api")) score += 2
            if (score > bestScore) { bestScore = score; best = t }
        }
        return if (bestScore >= 2 || (words.size == 1 && bestScore >= 1)) best else null
    }

    /**
     * Um único caminho para lupa, botão enviar, Enter do teclado, chips e voz:
     * vazio avisa, link abre o player, texto casa com salvo ou vai direto aos vídeos.
     */
    fun decideSearch(tutorials: List<Tutorial>, raw: String): SearchDecision {
        val q = raw.trim()
        if (q.isEmpty()) return SearchDecision.Empty
        parseYouTubeId(q)?.let { return SearchDecision.Video(it) }
        findMatchingTutorial(tutorials, q)?.let { return SearchDecision.Match(it) }
        return SearchDecision.DirectSearch(q)
    }

    fun sampleTutorial(): Tutorial = Tutorial(
        id = "exemplo-node-express",
        title = "Como criar uma API REST com Node.js e Express (Passo a Passo)",
        // Vídeo real amplamente incorporado (JavaScript Mastery). O anterior
        // (Ck6jeo-aKPU) deu erro 152-4 no aparelho: incorporação bloqueada.
        // Se um vídeo bloquear o embed nos dois hosts, capa + Buscar outro vídeo.
        videoId = "l8WPWK9mS5M",
        chapters = listOf(
            TutorialChapter("Instalar Node.js & Dependências", 75, listOf(
                TutorialStep("Baixe o Node.js v20 LTS no site oficial"),
                TutorialStep("Rode 'npm init -y' no terminal para criar o package.json", "npm init -y"),
                TutorialStep("Instale as dependências: 'npm install express dotenv'", "npm install express dotenv")
            )),
            TutorialChapter("Configurar o Servidor Express", 270, listOf(
                TutorialStep("Crie o arquivo index.js"),
                TutorialStep("Importe o express e crie o app", "const express = require('express');"),
                TutorialStep("Suba o servidor na porta 3000", "node index.js")
            )),
            TutorialChapter("Criar as Rotas da API (GET, POST)", 495, listOf(
                TutorialStep("Rota GET retornando JSON"),
                TutorialStep("Rota POST recebendo o corpo da requisição"),
                TutorialStep("Trate erro 404 para rota não encontrada")
            )),
            TutorialChapter("Testar no Postman / Insomnia", 760, listOf(
                TutorialStep("Teste o GET e confira o status 200"),
                TutorialStep("Teste o POST com um corpo JSON"),
                TutorialStep("Confira as respostas e os códigos de erro")
            ))
        )
    )
}

/**
 * Estrutura de curso: cada vídeo salvo vira uma AULA de um CURSO,
 * organizado por hierarquia de conteúdo (curso -> módulos -> aulas),
 * na ordem de aprendizado (básico -> avançado). Não é por número no
 * título nem por ordem de salvamento.
 *
 * Mesmo com UM vídeo salvo, a hierarquia inteira do curso já aparece:
 * a aula salva no lugar certo e os demais módulos/aulas como estrutura
 * ("ainda sem vídeo — pesquisar", tocável para pesquisar aquele tema).
 *
 * Sem IA obrigatória: temas conhecidos têm mapa de conteúdo próprio e
 * a classificação é por palavras-chave do título/tema pesquisado;
 * tema desconhecido ganha a estrutura genérica de aprendizado.
 * A classificação é derivada (nada muda no que já está salvo), então
 * tutoriais antigos viram aulas nos cursos certos sem perder nada.
 */
data class PlannedLesson(val title: String, val keywords: List<String>)
data class PlannedModule(val title: String, val lessons: List<PlannedLesson>)
data class CoursePlan(
    val id: String,
    val title: String,
    val matchKeywords: List<String>,
    val modules: List<PlannedModule>
)

/** Aula na tela do curso: tutorial salvo, ou estrutura ainda sem vídeo. */
data class CourseLesson(
    val number: Int,
    val moduleTitle: String,
    val title: String,
    val tutorial: Tutorial?,
    val searchQuery: String
)
data class CourseModuleView(val title: String, val lessons: List<CourseLesson>)
data class CourseView(
    val id: String,
    val title: String,
    val modules: List<CourseModuleView>,
    val savedCount: Int,
    val plannedCount: Int
)

object CourseLogic {
    private fun lesson(title: String, vararg keywords: String) =
        PlannedLesson(title, keywords.toList())
    private fun module(title: String, vararg lessons: PlannedLesson) =
        PlannedModule(title, lessons.toList())

    /** Mapas de conteúdo dos temas conhecidos, do básico ao avançado. */
    val knownCourses: List<CoursePlan> = listOf(
        // "Produção musical" é a mesma matéria do FL Studio para o Fernando:
        // vídeo de produção entra neste curso e o completa, sem curso separado.
        CoursePlan("fl-studio", "FL Studio",
            listOf("fl studio", "fruity loops", "producao musical", "producao de musica"), listOf(
            module("Primeiros passos",
                lesson("Instalar e configurar o FL Studio", "instalar", "configurar", "configurando", "configuracao", "setup", "audio", "primeiros passos"),
                lesson("Conhecer a interface", "interface", "conhecer", "conhecendo", "channel rack", "rack", "playlist", "iniciante", "comecar", "introducao")),
            module("Ritmo e batida",
                lesson("Ritmo e divisão de tempo", "ritmo", "divisao de tempo", "compasso", "bpm", "metronomo", "tempo"),
                lesson("Montar a batida com drums", "batida", "drums", "bateria", "kick", "hi hat", "hihat", "percussao", "beat", "pattern", "step sequencer", "sequencer"),
                lesson("Groove, swing e humanização", "groove", "swing", "humaniz")),
            module("Melodia e harmonia",
                lesson("Piano Roll e melodias", "piano roll", "melodia"),
                lesson("Acordes, escalas e progressões", "acorde", "escala", "progressao", "harmonia", "campo harmonico"),
                lesson("Baixo e 808", "baixo", "808", "bass", "sub")),
            module("Produção e arranjo",
                lesson("Samples e loops", "sample", "samples", "loop", "loops", "chop"),
                lesson("Arranjo e estrutura da música", "arranjo", "estrutura", "drop", "intro", "build"),
                lesson("Automações e efeitos", "automacao", "efeito", "efeitos", "reverb", "delay", "plugin", "plugins")),
            module("Mixagem e finalização",
                lesson("Mixagem no mixer", "mixagem", "mixer", "equalizacao", "compressor", "eq", "mix"),
                lesson("Masterização e exportar a música", "masterizacao", "master", "exportar", "render", "finalizar"))
        )),
        CoursePlan("python", "Python", listOf("python"), listOf(
            module("Primeiros passos",
                lesson("Instalar o Python e o editor", "instalar", "instalacao", "vs code", "vscode", "configurar"),
                lesson("Primeiros comandos e variáveis", "variavel", "variaveis", "print", "primeiros comandos", "introducao", "iniciante", "comecar")),
            module("Fundamentos",
                lesson("Tipos de dados e operadores", "tipos de dados", "operadores", "string", "strings", "numero", "numeros"),
                lesson("Condicionais if/else", "condicional", "condicionais", "if else", "if/else"),
                lesson("Laços for e while", "laco", "lacos", "for", "while", "repeticao")),
            module("Estruturas e funções",
                lesson("Listas, tuplas e dicionários", "lista", "listas", "tupla", "dicionario", "dicionarios"),
                lesson("Funções", "funcao", "funcoes"),
                lesson("Arquivos e módulos", "arquivo", "arquivos", "modulo", "modulos", "import")),
            module("Prática e projetos",
                lesson("Orientação a objetos", "orientacao a objetos", "classe", "classes", "objeto", "poo"),
                lesson("Projeto prático completo", "projeto", "automacao", "web scraping", "api", "django", "flask")),
            module("Avançado",
                lesson("Tópicos avançados e boas práticas", "avancado", "decorator", "decorators", "generator", "async", "testes"))
        )),
        CoursePlan("api-node", "API com Node.js e Express",
            listOf("api rest", "node.js", "nodejs", "express", "node"), listOf(
            module("Primeiros passos",
                lesson("Instalar Node.js e dependências", "instalar", "dependencia", "dependencias", "npm init", "npm install"),
                lesson("Configurar o servidor Express", "servidor", "configurar o servidor", "porta", "index.js")),
            module("Rotas e dados",
                lesson("Criar as rotas da API (GET, POST)", "rota", "rotas", "get", "post", "endpoint", "endpoints"),
                lesson("Banco de dados e CRUD", "banco de dados", "crud", "mongodb", "postgres", "mysql", "prisma")),
            module("Prática",
                lesson("Criar uma API REST completa", "criar uma api", "criar api", "api rest completa", "api completa"),
                lesson("Testar no Postman / Insomnia", "postman", "insomnia", "testar")),
            module("Avançado",
                lesson("Autenticação e segurança", "autenticacao", "jwt", "login", "seguranca", "token"),
                lesson("Publicar a API (deploy)", "deploy", "publicar", "hospedar", "render", "railway"))
        )),
        CoursePlan("react", "React", listOf("react", "reactjs", "react.js"), listOf(
            module("Primeiros passos",
                lesson("Criar o projeto e conhecer a estrutura", "criar projeto", "vite", "estrutura", "instalar", "introducao", "iniciante"),
                lesson("Componentes e JSX", "componente", "componentes", "jsx")),
            module("Fundamentos",
                lesson("Props e estado (useState)", "props", "usestate", "estado"),
                lesson("Listas, eventos e formulários", "lista", "listas", "evento", "eventos", "formulario", "formularios"),
                lesson("useEffect e consumo de API", "useeffect", "consumir api", "fetch", "axios")),
            module("Prática",
                lesson("Rotas com React Router", "router", "rotas", "navegacao"),
                lesson("Projeto prático completo", "projeto", "crud", "aplicacao completa")),
            module("Avançado",
                lesson("Contexto, hooks avançados e performance", "context", "contexto", "hooks", "performance", "avancado"))
        )),
        CoursePlan("figma", "Figma", listOf("figma"), listOf(
            module("Primeiros passos",
                lesson("Conhecer a interface do Figma", "interface", "conhecer", "iniciante", "introducao", "comecar"),
                lesson("Formas, texto e cores", "formas", "texto", "cores", "tipografia")),
            module("Layout",
                lesson("Auto Layout", "auto layout", "autolayout"),
                lesson("Componentes e variantes", "componente", "componentes", "variante", "variantes")),
            module("Prática",
                lesson("Criar uma tela de aplicativo", "tela", "aplicativo", "app", "mobile", "ui design"),
                lesson("Protótipo clicável", "prototipo", "prototipacao", "interacao")),
            module("Avançado",
                lesson("Design system e handoff", "design system", "handoff", "dev mode", "avancado"))
        )),
        CoursePlan("javascript", "JavaScript", listOf("javascript", "js "), listOf(
            module("Primeiros passos",
                lesson("Primeiros comandos e variáveis", "variavel", "variaveis", "console", "introducao", "iniciante", "comecar"),
                lesson("Tipos de dados e operadores", "tipos de dados", "operadores", "string", "strings")),
            module("Fundamentos",
                lesson("Condicionais e laços", "condicional", "condicionais", "laco", "lacos", "for", "while"),
                lesson("Funções", "funcao", "funcoes", "arrow"),
                lesson("Arrays e objetos", "array", "arrays", "objeto", "objetos")),
            module("Prática",
                lesson("DOM: mexer na página", "dom", "pagina", "evento", "eventos", "html"),
                lesson("Projeto prático completo", "projeto", "jogo", "aplicacao")),
            module("Avançado",
                lesson("Assíncrono: promessas e fetch", "assincrono", "promise", "promessas", "fetch", "async", "avancado"))
        )),
        CoursePlan("kotlin-android", "Android com Kotlin",
            listOf("kotlin", "android studio", "jetpack compose"), listOf(
            module("Primeiros passos",
                lesson("Instalar o Android Studio e criar o projeto", "instalar", "android studio", "criar projeto", "primeiro app"),
                lesson("Conhecer a estrutura do projeto", "estrutura", "activity", "introducao", "iniciante")),
            module("Fundamentos",
                lesson("Telas e layouts", "layout", "layouts", "tela", "telas", "compose", "xml"),
                lesson("Botões, cliques e navegação", "botao", "botoes", "clique", "navegacao", "intent")),
            module("Prática",
                lesson("Listas e dados", "lista", "listas", "recyclerview", "room", "banco de dados"),
                lesson("Projeto prático completo", "projeto", "aplicativo completo", "app completo")),
            module("Avançado",
                lesson("Publicar na Play Store", "play store", "publicar", "apk", "aab", "avancado"))
        )),
        CoursePlan("excel", "Excel", listOf("excel", "planilha", "planilhas"), listOf(
            module("Primeiros passos",
                lesson("Conhecer a interface e as células", "interface", "celula", "celulas", "iniciante", "introducao", "comecar"),
                lesson("Formatação básica", "formatacao", "formatar", "cores", "bordas")),
            module("Fórmulas",
                lesson("Fórmulas essenciais (SOMA, MÉDIA, SE)", "formula", "formulas", "soma", "media", "funcao se"),
                lesson("PROCV / PROCX e referências", "procv", "procx", "referencia", "referencias")),
            module("Prática",
                lesson("Tabelas e gráficos", "tabela", "tabelas", "grafico", "graficos", "dinamica"),
                lesson("Planilha prática completa", "planilha completa", "controle", "orcamento", "projeto")),
            module("Avançado",
                lesson("Macros e VBA", "macro", "macros", "vba", "avancado", "power query", "dashboard"))
        ))
    )

    /** Estrutura genérica de aprendizado para tema sem mapa próprio. */
    fun genericPlan(courseTitle: String): CoursePlan {
        val name = courseTitle.trim().ifEmpty { "Novo tema" }
        return CoursePlan(
            id = "generico-" + TutorialLogic.normalize(name).replace(Regex("[^a-z0-9]+"), "-").trim('-'),
            title = name,
            matchKeywords = emptyList(),
            modules = listOf(
                module("Primeiros passos",
                    lesson("Introdução a $name", "introducao", "iniciante", "comecar", "primeiros passos", "o que e", "conhecer"),
                    lesson("Instalar e configurar", "instalar", "instalacao", "configurar", "configuracao", "setup")),
                module("Fundamentos",
                    lesson("Conceitos essenciais", "conceito", "conceitos", "fundamento", "fundamentos", "basico", "basicos", "essencial", "essenciais"),
                    lesson("Ferramentas principais", "ferramenta", "ferramentas", "interface", "recursos")),
                module("Prática",
                    lesson("Praticar passo a passo", "pratica", "praticar", "exercicio", "passo a passo", "tutorial"),
                    lesson("Criar o primeiro projeto", "projeto", "criar", "primeiro", "montar")),
                module("Aprofundamento",
                    lesson("Técnicas intermediárias", "intermediario", "tecnica", "tecnicas", "aprofundar"),
                    lesson("Erros comuns e soluções", "erro", "erros", "problema", "problemas", "solucao", "corrigir")),
                module("Avançado",
                    lesson("Técnicas avançadas", "avancado", "profissional", "master", "completo"),
                    lesson("Projeto final completo", "projeto final", "final", "completo", "do zero ao"))
            )
        )
    }

    // ---------- Identidade do curso: UMA matéria = UM curso ----------
    // O nome que a IA inventa varia ("Produção Musical com FL Studio" x
    // "Produção Musical no FL Studio"); a identidade é a matéria
    // normalizada, não o nome exato. Vídeo novo da mesma matéria completa
    // o curso que já existe, e assunto relacionado expande a hierarquia.

    private val subjectFiller = setOf("curso", "tutorial", "aula", "aulas", "de", "do",
        "da", "dos", "das", "com", "no", "na", "nos", "nas", "em", "para", "pra", "por",
        "e", "o", "a", "os", "as", "um", "uma", "como", "aprender", "iniciante",
        "iniciantes", "completo", "completa", "passo", "bom", "boa", "melhor", "guia")

    /** Matéria conhecida citada no texto (FL Studio, Python, React...), se houver. */
    fun knownSubjectOf(text: String): CoursePlan? {
        val norm = TutorialLogic.normalize(text)
        return knownCourses.firstOrNull { plan ->
            plan.matchKeywords.any { kw ->
                Regex("(?<![a-z0-9])" + Regex.escape(kw) + "(?![a-z0-9])")
                    .containsMatchIn(norm)
            }
        }
    }

    /**
     * Chave da matéria: "Produção Musical com FL Studio" e "Produção
     * Musical no FL Studio" caem na mesma chave (fl-studio); "Curso de
     * Violão" e "Violão para iniciantes" também (violao).
     */
    fun subjectKey(text: String): String {
        knownSubjectOf(text)?.let { return it.id }
        val words = TutorialLogic.normalize(text).split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() && it !in subjectFiller }
            .distinct()
        return words.joinToString(" ")
            .ifEmpty { TutorialLogic.normalize(text).trim() }
    }

    /** Nome de módulo limpo: sem "Módulo 1 —", sem "(mais básico)". */
    fun cleanModuleTitle(raw: String): String {
        var s = raw.trim().trim('*', '`', '#', ' ')
        s = s.replace(Regex("(?i)^m[oó]dulo\\s*\\d*\\s*[-–—:.]?\\s*"), "")
        s = s.replace(Regex("(?i)\\(\\s*(mais\\s+)?(b[aá]sico|iniciante|intermedi[aá]rio|avan[cç]ado)\\s*\\)"), "")
        s = s.replace(Regex("(?i)\\s*[-–—]\\s*(mais\\s+)?(b[aá]sico|iniciante|intermedi[aá]rio|avan[cç]ado)\\s*$"), "")
        s = s.trim(' ', '-', '–', '—', ':', '.')
        if (TutorialLogic.normalize(s) in setOf("", "basico", "mais basico", "iniciante",
                "intermediario", "avancado")) return ""
        return s.replaceFirstChar { it.uppercase() }
    }

    /** Nome de aula limpo: sem "Aula 03 —" na frente. */
    fun cleanLessonTitle(raw: String): String {
        val s = raw.trim().trim('*', '`', ' ')
            .replace(Regex("(?i)^aula\\s*\\d*\\s*[-–—:.]?\\s*"), "")
            .trim(' ', '-', '–', '—', ':', '.')
        return s.replaceFirstChar { it.uppercase() }
    }

    private fun stem(word: String): String {
        var w = word
        for (suffix in listOf("ando", "endo", "indo")) {
            if (w.length > suffix.length + 3 && w.endsWith(suffix)) {
                w = w.dropLast(suffix.length); break
            }
        }
        if (w.length > 5 && (w.endsWith("ar") || w.endsWith("er") || w.endsWith("ir")))
            w = w.dropLast(2)
        if (w.length > 4 && w.endsWith("s")) w = w.dropLast(1)
        return w
    }

    private fun significantStems(title: String): Set<String> =
        TutorialLogic.normalize(title).split(Regex("[^a-z0-9]+"))
            .filter { it.length > 2 && it !in subjectFiller }
            .map { stem(it) }.toSet()

    /** Aulas com o mesmo assunto, mesmo com redação diferente, são a mesma aula. */
    private fun sameLesson(a: String, b: String): Boolean {
        if (TutorialLogic.normalize(a) == TutorialLogic.normalize(b)) return true
        val sa = significantStems(a); val sb = significantStems(b)
        if (sa.isEmpty() || sb.isEmpty()) return false
        val inter = sa.intersect(sb).size
        return inter > 0 && (sa.containsAll(sb) || sb.containsAll(sa) ||
            inter.toDouble() / sa.union(sb).size >= 0.5)
    }

    /** Posição de aprendizado de um módulo pelo nome (para expandir no lugar certo). */
    private fun moduleRank(title: String): Int {
        val n = TutorialLogic.normalize(title)
        return when {
            listOf("primeiros passos", "introducao", "iniciante", "comecando",
                "conhecer", "conhecendo").any { n.contains(it) } -> 0
            listOf("fundamento", "basico", "conceito", "essencial").any { n.contains(it) } -> 1
            listOf("avancado", "master", "finalizacao", "profissional", "projeto final")
                .any { n.contains(it) } -> 5
            listOf("pratica", "projeto", "repertorio", "aplicacao", "producao",
                "arranjo", "aprofundamento", "intermediario").any { n.contains(it) } -> 4
            else -> 3
        }
    }

    /**
     * Módulo sem nome de conteúdo ("Módulo 2"): o nome vem das aulas dele
     * (pattern/step sequencer -> "Ritmo e batida") ou da posição no curso.
     */
    private fun inferModuleTitle(subject: String, lessons: List<PlannedLesson>,
                                 index: Int, total: Int): String {
        val known = knownCourses.firstOrNull { it.id == subject }
        if (known != null) {
            val text = TutorialLogic.normalize(lessons.joinToString(" ") { it.title })
            var best: PlannedModule? = null; var bestScore = 0
            for (mod in known.modules) {
                val score = keywordScore(text, mod.lessons.flatMap { it.keywords })
                if (score > bestScore) { bestScore = score; best = mod }
            }
            if (best != null && bestScore > 0) return best.title
        }
        return when {
            index == 0 -> "Primeiros passos"
            total > 2 && index == total - 1 -> "Avançado"
            else -> listOf("Primeiros passos", "Fundamentos", "Prática",
                "Aprofundamento", "Avançado")[index.coerceAtMost(4)]
        }
    }

    /** Um plano com nome/id canônicos da matéria e módulos com nome limpo. */
    private fun canonicalPlan(plan: CoursePlan): CoursePlan {
        val subject = subjectKey(plan.title)
        val known = knownCourses.firstOrNull { it.id == subject }
        val title = known?.title ?: cleanCourseName(plan.title).ifEmpty { plan.title }
        val modules = mutableListOf<PlannedModule>()
        plan.modules.forEachIndexed { index, mod ->
            val lessons = mod.lessons
                .map { it.copy(title = cleanLessonTitle(it.title)) }
                .filter { it.title.isNotEmpty() }
                .fold(mutableListOf<PlannedLesson>()) { acc, lesson ->
                    if (acc.none { sameLesson(it.title, lesson.title) }) acc += lesson
                    acc
                }
            if (lessons.isEmpty()) return@forEachIndexed
            val name = cleanModuleTitle(mod.title).ifEmpty {
                inferModuleTitle(subject, lessons, index, plan.modules.size)
            }
            val existing = modules.firstOrNull {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(name)
            }
            if (existing == null) {
                modules += PlannedModule(name, lessons)
            } else {
                val merged = existing.lessons.toMutableList()
                for (lesson in lessons)
                    if (merged.none { sameLesson(it.title, lesson.title) }) merged += lesson
                modules[modules.indexOf(existing)] = existing.copy(lessons = merged)
            }
        }
        return CoursePlan(
            id = "ia-" + subject.replace(' ', '-'),
            title = title,
            matchKeywords = (plan.matchKeywords + (known?.matchKeywords ?: emptyList()) +
                listOf(TutorialLogic.normalize(plan.title), TutorialLogic.normalize(title)) +
                subject.split(' ')).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            modules = modules)
    }

    /**
     * Une duas hierarquias da mesma matéria numa só, completa e sem lacunas:
     * módulos/aulas que só um lado tinha entram no lugar certo da ordem de
     * aprendizado (entre os vizinhos conhecidos, ou pela posição do assunto),
     * sem duplicar aula com redação diferente. É assim que o curso EXPANDE
     * quando chega conteúdo relacionado novo, em vez de criar curso separado.
     */
    private fun mergeStructures(base: CoursePlan, incoming: CoursePlan): CoursePlan {
        val modules = base.modules.map { it.copy(lessons = it.lessons.toList()) }
            .toMutableList()
        fun findModule(mod: PlannedModule): Int {
            val name = TutorialLogic.normalize(mod.title)
            var idx = modules.indexOfFirst { TutorialLogic.normalize(it.title) == name }
            if (idx >= 0) return idx
            idx = modules.indexOfFirst {
                val other = TutorialLogic.normalize(it.title)
                (other.length >= 4 && name.contains(other)) ||
                    (name.length >= 4 && other.contains(name))
            }
            if (idx >= 0) return idx
            // Mesmo módulo com outro nome: aulas em comum denunciam.
            return modules.indexOfFirst { existing ->
                existing.lessons.any { a -> mod.lessons.any { b -> sameLesson(a.title, b.title) } }
            }
        }
        incoming.modules.forEachIndexed { incomingIndex, mod ->
            val found = findModule(mod)
            if (found < 0) {
                if (modules.size >= 10) return@forEachIndexed
                // Entre os vizinhos que a estrutura nova conhece, se houver;
                // senão pela posição do assunto na ordem de aprendizado.
                val prev = incoming.modules.take(incomingIndex)
                    .lastOrNull { findModule(it) >= 0 }?.let { findModule(it) }
                val next = incoming.modules.drop(incomingIndex + 1)
                    .firstOrNull { findModule(it) >= 0 }?.let { findModule(it) }
                val rank = moduleRank(mod.title)
                val byRank = modules.indexOfFirst { moduleRank(it.title) > rank }
                    .let { if (it < 0) modules.size else it }
                val at = when {
                    prev != null && next != null && next > prev -> next
                    prev != null -> maxOf(prev + 1, byRank).coerceAtMost(modules.size)
                    next != null -> minOf(next, byRank)
                    else -> byRank
                }
                modules.add(at.coerceIn(0, modules.size),
                    mod.copy(lessons = mod.lessons.take(10)))
            } else {
                val lessons = modules[found].lessons.toMutableList()
                var cursor = 0
                for (lesson in mod.lessons) {
                    val existingIdx = lessons.indexOfFirst { sameLesson(it.title, lesson.title) }
                    if (existingIdx >= 0) {
                        cursor = existingIdx + 1
                    } else if (lessons.size < 10) {
                        lessons.add(cursor.coerceAtMost(lessons.size), lesson)
                        cursor++
                    }
                }
                modules[found] = modules[found].copy(lessons = lessons)
            }
        }
        return base.copy(
            matchKeywords = (base.matchKeywords + incoming.matchKeywords).distinct(),
            modules = modules)
    }

    /**
     * Migração e normalização das hierarquias guardadas: cursos duplicados
     * da mesma matéria se fundem num só (a hierarquia mais completa é a
     * base e a outra completa as lacunas), nomes de módulo são limpos e,
     * em matéria conhecida, o mapa pronto completa o que a IA não pôs.
     */
    fun normalizeAiPlans(plans: List<CoursePlan>): List<CoursePlan> {
        val bySubject = linkedMapOf<String, MutableList<CoursePlan>>()
        for (plan in plans) bySubject.getOrPut(subjectKey(plan.title)) { mutableListOf() } += plan
        return bySubject.map { (subject, group) ->
            val canonical = group.map { canonicalPlan(it) }
                .sortedByDescending { p -> p.modules.sumOf { it.lessons.size } }
            var merged = canonical.first()
            for (other in canonical.drop(1)) merged = mergeStructures(merged, other)
            val known = knownCourses.firstOrNull { it.id == subject }
            if (known != null) merged = mergeStructures(merged, canonicalPlan(known))
            merged
        }
    }

    /**
     * Migração automática ao abrir o app: funde os cursos duplicados já
     * guardados e reaponta cada vídeo salvo para o curso único da matéria,
     * com módulo limpo. Vídeo, capítulos e concluído não mudam (o progresso
     * é por id do tutorial, que fica o mesmo).
     */
    fun migrateCourses(tutorials: List<Tutorial>,
                       aiPlans: List<CoursePlan>): Pair<List<Tutorial>, List<CoursePlan>> {
        val normalized = normalizeAiPlans(aiPlans)
        if (normalized.isEmpty()) {
            return tutorials.map {
                if (it.moduleTitle.isNotBlank())
                    it.copy(moduleTitle = cleanModuleTitle(it.moduleTitle)) else it
            } to normalized
        }
        val updated = tutorials.map { t ->
            val plan = planFor(t, aiPlans)
            if (!plan.id.startsWith("ia-")) {
                if (t.moduleTitle.isNotBlank())
                    t.copy(moduleTitle = cleanModuleTitle(t.moduleTitle)) else t
            } else {
                val module = plan.modules.firstOrNull { mod ->
                    mod.lessons.any { sameLesson(it.title, t.lessonTitle) } ||
                        (t.lessonTitle.isBlank() &&
                            mod.lessons.any { sameLesson(it.title, t.title) })
                } ?: plan.modules.firstOrNull {
                    TutorialLogic.normalize(it.title) ==
                        TutorialLogic.normalize(cleanModuleTitle(t.moduleTitle))
                }
                t.copy(
                    courseId = plan.id,
                    moduleTitle = module?.title ?: cleanModuleTitle(t.moduleTitle),
                    lessonTitle = cleanLessonTitle(t.lessonTitle).ifEmpty { t.lessonTitle })
            }
        }
        return updated to normalized
    }

    private fun textOf(t: Tutorial): String =
        TutorialLogic.normalize(t.topic + " " + t.title)

    private fun keywordScore(text: String, keywords: List<String>): Int =
        // Palavra inteira: "eq" não casa dentro de "sequência", "for" não casa em "formação".
        keywords.sumOf { kw ->
            if (Regex("(?<![a-z0-9])" + Regex.escape(kw) + "(?![a-z0-9])").containsMatchIn(text))
                kw.length else 0
        }

    /**
     * Curso de um tutorial: um curso por matéria. A estrutura da IA
     * guardada (já fundida por matéria) tem prioridade e é reusada nos
     * próximos vídeos; depois tema conhecido pelo título/tema; senão a
     * estrutura genérica. Nome variante da IA nunca cria curso novo.
     */
    fun planFor(t: Tutorial, aiPlans: List<CoursePlan> = emptyList()): CoursePlan {
        val normalized = normalizeAiPlans(aiPlans)
        // Vídeo já reconhecido: o id antigo aponta para a matéria, e a
        // matéria aponta para o curso único já fundido.
        val rawById = aiPlans.firstOrNull { it.id == t.courseId && t.courseId.isNotEmpty() }
        if (rawById != null) {
            normalized.firstOrNull { subjectKey(it.title) == subjectKey(rawById.title) }
                ?.let { return it }
        }
        normalized.firstOrNull { it.id == t.courseId && t.courseId.isNotEmpty() }
            ?.let { return it }
        // Mesma matéria pelo tema/título: completa o curso que já existe.
        knownSubjectOf(t.topic + " " + t.title)?.let { known ->
            normalized.firstOrNull { subjectKey(it.title) == known.id }?.let { return it }
        }
        if (t.topic.isNotBlank()) {
            val key = subjectKey(t.topic)
            normalized.firstOrNull { subjectKey(it.title) == key }?.let { return it }
        }
        var aiBest: CoursePlan? = null; var aiBestScore = 0
        for (plan in normalized) {
            val score = keywordScore(textOf(t), plan.matchKeywords)
            if (score > aiBestScore) { aiBestScore = score; aiBest = plan }
        }
        if (aiBest != null && aiBestScore > 0) return aiBest
        val text = textOf(t) + " " + TutorialLogic.normalize(t.chapters.joinToString(" ") { it.title })
        var best: CoursePlan? = null; var bestScore = 0
        for (plan in knownCourses) {
            // Título/tema pesam mais que capítulos.
            val score = keywordScore(textOf(t), plan.matchKeywords) * 3 +
                keywordScore(text, plan.matchKeywords)
            if (score > bestScore) { bestScore = score; best = plan }
        }
        if (best != null && bestScore > 0) return best
        return genericPlan(courseTitleFor(t))
    }

    /** Nome do curso genérico a partir do tema pesquisado ou do título limpo. */
    fun courseTitleFor(t: Tutorial): String {
        val fromTopic = cleanCourseName(t.topic)
        if (fromTopic.isNotEmpty()) return fromTopic
        val cleaned = cleanCourseName(
            t.title.substringBefore("(").substringBefore("|").substringBefore("-"))
        return cleaned.ifEmpty { "Meus tutoriais" }
    }

    private fun cleanCourseName(raw: String): String {
        var s = raw.trim()
        val noise = listOf("tutorial", "curso", "aula", "como", "aprender", "passo a passo",
            "para iniciantes", "iniciante", "completo", "bom", "de", "do", "da")
        // Remove ruído só das pontas, sem mutilar o nome do tema.
        var changed = true
        while (changed && s.isNotEmpty()) {
            changed = false
            val norm = TutorialLogic.normalize(s)
            for (n in noise) {
                if (norm.startsWith("$n ")) { s = s.drop(n.length).trim(); changed = true }
                if (TutorialLogic.normalize(s).endsWith(" $n")) {
                    s = s.dropLast(n.length).trim(); changed = true
                }
            }
        }
        s = s.trim(' ', '-', ':', '#').take(48).trim()
        return if (s.isEmpty()) "" else s.replaceFirstChar { it.uppercase() }
    }

    /**
     * Lugar da aula na hierarquia: módulo/aula planejada de maior
     * casamento de palavras-chave no título/tema (capítulos desempatam).
     * Sem casamento, entra pelo nível (iniciante/avançado) ou no começo,
     * como aula extra daquele módulo — nunca some da estrutura.
     */
    private fun placement(plan: CoursePlan, t: Tutorial): Pair<Int, Int> {
        // Lugar reconhecido pela IA: vale onde ela colocou a aula, mesmo
        // depois da fusão dos duplicados (módulo já com nome limpo).
        if (t.moduleTitle.isNotBlank() || t.lessonTitle.isNotBlank()) {
            val cleanModule = cleanModuleTitle(t.moduleTitle)
            val mi = plan.modules.indexOfFirst {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(cleanModule)
            }
            if (mi >= 0) {
                val li = plan.modules[mi].lessons.indexOfFirst {
                    sameLesson(it.title, t.lessonTitle)
                }
                if (li >= 0) return mi to li
                if (t.courseId.isNotBlank() && t.lessonTitle.isNotBlank())
                    return mi to plan.modules[mi].lessons.size
            }
            // A aula existe na estrutura fundida, em outro módulo: é lá.
            plan.modules.forEachIndexed { m, mod ->
                val li = mod.lessons.indexOfFirst { sameLesson(it.title, t.lessonTitle) }
                if (li >= 0 && t.lessonTitle.isNotBlank()) return m to li
            }
        }
        val titleText = textOf(t)
        val chapterText = TutorialLogic.normalize(t.chapters.joinToString(" ") { it.title })
        var bestModule = -1; var bestLesson = -1; var bestScore = 0
        plan.modules.forEachIndexed { mi, mod ->
            mod.lessons.forEachIndexed { li, planned ->
                val score = keywordScore(titleText, planned.keywords) * 3 +
                    keywordScore(chapterText, planned.keywords)
                if (score > bestScore) { bestScore = score; bestModule = mi; bestLesson = li }
            }
        }
        if (bestModule >= 0) return bestModule to bestLesson
        val levelModule = when {
            listOf("avancado", "profissional", "master").any { titleText.contains(it) } ->
                plan.modules.lastIndex
            listOf("intermediario").any { titleText.contains(it) } ->
                (plan.modules.size / 2).coerceAtLeast(0)
            else -> 0
        }
        // Aula extra: depois das aulas planejadas daquele módulo.
        return levelModule to plan.modules[levelModule].lessons.size
    }

    /**
     * Assunto relacionado que o vídeo traz e a hierarquia ainda não tem
     * (ex.: "Sound design com Serum" num curso de FL Studio). Null quando
     * o título/tema não diz um assunto novo de verdade.
     */
    private fun expansionSubtopic(plan: CoursePlan, t: Tutorial): String? {
        val generic = setOf("minha", "meu", "sua", "seu", "musica", "video", "novo",
            "nova", "esse", "essa", "isso", "parte", "episodio", "ep", "fazer",
            "criar", "usar", "usando", "tutorial", "aula", "curso", "iniciante",
            "avancado", "profissional", "completo", "basico", "primeiros", "passos")
        val courseWords = (significantStems(plan.title) +
            plan.matchKeywords.flatMap { significantStems(it) }).toSet()
        val source = if (t.topic.isNotBlank() &&
            significantStems(t.topic).any { it !in courseWords }) t.topic else t.title
        val words = TutorialLogic.normalize(source)
            .substringBefore("(").substringBefore("|")
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length > 2 && it !in subjectFiller && it !in generic &&
                stem(it) !in courseWords }
            .distinct().take(4)
        if (words.isEmpty()) return null
        val covered = plan.modules.flatMap { mod ->
            listOf(mod.title) + mod.lessons.map { it.title }
        }.flatMap { significantStems(it) }.toSet()
        if (words.all { stem(it) in covered }) return null
        return words.joinToString(" ").replaceFirstChar { it.uppercase() }
    }

    /**
     * Expansão pelas regras: vídeo salvo com assunto relacionado que a
     * hierarquia não tinha ganha um módulo novo no lugar certo da ordem
     * de aprendizado, com as aulas que faltam ao redor dele (fundamentos
     * antes, prática depois) — o curso cresce completo, sem lacuna e
     * sem virar curso separado.
     */
    private fun expandPlanForExtras(plan: CoursePlan,
                                    saved: List<Tutorial>): CoursePlan {
        var expanded = plan
        for (t in saved) {
            val (mi, li) = placement(expanded, t)
            if (li < expanded.modules[mi].lessons.size) continue // já tem lugar
            val subtopic = expansionSubtopic(expanded, t) ?: continue
            val lessonTitle = cleanLessonTitle(t.lessonTitle).ifEmpty { t.title }
            val existingIdx = expanded.modules.indexOfFirst {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(subtopic)
            }
            val modules = expanded.modules.toMutableList()
            if (existingIdx >= 0) {
                val lessons = modules[existingIdx].lessons.toMutableList()
                if (lessons.none { sameLesson(it.title, lessonTitle) }) {
                    // Antes da aula de prática que fecha o módulo expandido.
                    val at = (lessons.size - 1).coerceAtLeast(0)
                    lessons.add(at, PlannedLesson(lessonTitle,
                        AiLogic.lessonKeywords(lessonTitle)))
                    modules[existingIdx] = modules[existingIdx].copy(lessons = lessons)
                }
            } else {
                val keywords = TutorialLogic.normalize(subtopic)
                    .split(Regex("[^a-z0-9]+")).filter { it.length > 2 }
                val newModule = PlannedModule(subtopic, listOf(
                    PlannedLesson("Fundamentos de ${subtopic.lowercase()}", emptyList()),
                    PlannedLesson(lessonTitle, keywords),
                    PlannedLesson("Prática de ${subtopic.lowercase()}", emptyList())))
                val text = textOf(t)
                val at = when {
                    listOf("avancado", "profissional", "master").any { text.contains(it) } ->
                        if (modules.isNotEmpty() &&
                            moduleRank(modules.last().title) >= 5)
                            modules.lastIndex else modules.size
                    listOf("iniciante", "basico", "primeiros passos")
                        .any { text.contains(it) } -> minOf(1, modules.size)
                    modules.size >= 3 -> modules.lastIndex
                    else -> modules.size
                }
                modules.add(at, newModule)
            }
            expanded = expanded.copy(modules = modules)
        }
        return expanded
    }

    /**
     * Monta os cursos a partir dos tutoriais salvos: UM curso por matéria,
     * mesmo se os vídeos foram reconhecidos com nomes variantes. Um vídeo
     * só já gera a hierarquia inteira; vídeo novo da mesma matéria entra
     * no módulo certo e, se trouxer assunto relacionado novo, expande o
     * curso preenchendo as lacunas. Ordem é a do conteúdo, não a de salvar.
     */
    fun buildCourses(tutorials: List<Tutorial>,
                     aiPlans: List<CoursePlan> = emptyList()): List<CourseView> {
        val normalized = normalizeAiPlans(aiPlans)
        // Agrupa pela matéria, não pelo id/nome exato do plano.
        val bySubject = linkedMapOf<String,
            Pair<MutableList<CoursePlan>, MutableList<Tutorial>>>()
        for (t in tutorials) {
            val plan = planFor(t, aiPlans)
            val group = bySubject.getOrPut(subjectKey(plan.title)) {
                mutableListOf<CoursePlan>() to mutableListOf()
            }
            if (group.first.none { it.id == plan.id }) group.first += plan
            group.second += t
        }
        return bySubject.values.map { (plans, saved) ->
            val base = if (plans.size == 1) plans.first()
                else normalizeAiPlans(plans).first()
            // Estrutura da IA da mesma matéria completa o curso, mesmo se
            // algum vídeo caiu no mapa pronto/genérico.
            val aiPlan = normalized.firstOrNull {
                subjectKey(it.title) == subjectKey(base.title)
            }
            val complete = if (aiPlan != null && aiPlan.id != base.id)
                mergeStructures(canonicalPlan(base), aiPlan) else base
            val plan = expandPlanForExtras(complete, saved)
            // (módulo, aula planejada) -> tutoriais salvos naquele lugar.
            val placed = mutableMapOf<Pair<Int, Int>, MutableList<Tutorial>>()
            for (t in saved) placed.getOrPut(placement(plan, t)) { mutableListOf() } += t
            var number = 0
            val modules = plan.modules.mapIndexed { mi, mod ->
                val lessons = mutableListOf<CourseLesson>()
                mod.lessons.forEachIndexed { li, planned ->
                    val here = placed[mi to li].orEmpty()
                    if (here.isEmpty()) {
                        lessons += CourseLesson(++number, mod.title, planned.title, null,
                            lessonSearchQuery(plan.title, planned.title))
                    } else {
                        // Mais de um vídeo no mesmo lugar: todos viram aula, na ordem.
                        for (t in here) lessons += CourseLesson(++number, mod.title, t.title, t,
                            lessonSearchQuery(plan.title, planned.title))
                    }
                }
                // Aulas extras (sem lugar planejado) fecham o módulo.
                for (t in placed[mi to mod.lessons.size].orEmpty())
                    lessons += CourseLesson(++number, mod.title, t.title, t,
                        lessonSearchQuery(plan.title, t.title))
                CourseModuleView(mod.title, lessons)
            }
            CourseView(plan.id, plan.title, modules,
                savedCount = saved.size,
                plannedCount = plan.modules.sumOf { it.lessons.size })
        }.sortedWith(compareByDescending<CourseView> { it.savedCount }.thenBy { it.title })
    }

    /**
     * Pesquisa de aula ainda sem vídeo: pelo NOME DA AULA, com a matéria
     * de contexto no fim ("Ajustando o BPM FL Studio") — nunca só pelo
     * nome do curso, que traz qualquer vídeo da matéria.
     */
    fun lessonSearchQuery(courseTitle: String, lessonTitle: String): String {
        val lesson = cleanLessonTitle(lessonTitle).ifEmpty { lessonTitle.trim() }
        val lessonWords = TutorialLogic.normalize(lesson)
            .split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        val context = courseTitle.trim().split(Regex("\\s+"))
            .filter { TutorialLogic.normalize(it) !in lessonWords }
        return (listOf(lesson) + context).joinToString(" ").trim()
    }

    /** Onde uma aula salva está: "Curso FL Studio · Ritmo e batida · Aula 03". */
    fun placementLabel(tutorials: List<Tutorial>, tutorial: Tutorial,
                       aiPlans: List<CoursePlan> = emptyList()): String? {
        for (course in buildCourses(tutorials, aiPlans)) {
            for (mod in course.modules) {
                for (lesson in mod.lessons) {
                    if (lesson.tutorial?.id == tutorial.id)
                        return "Curso ${course.title} · ${mod.title} · Aula %02d".format(lesson.number)
                }
            }
        }
        return null
    }

    /**
     * Junta a estrutura que a IA gerou agora com a do curso que já existe
     * da mesma matéria: um curso só, completo. Módulos/aulas novos de
     * assunto relacionado entram no lugar certo da ordem de aprendizado,
     * preenchendo lacunas — o curso expande em vez de duplicar ou só
     * encaixar no que já existia. Nome variante da IA não cria curso novo.
     */
    fun mergeAiPlan(existing: CoursePlan?, incoming: CoursePlan): CoursePlan {
        val plans = listOfNotNull(existing, incoming)
        val subject = subjectKey(incoming.title)
        return normalizeAiPlans(plans).firstOrNull { subjectKey(it.title) == subject }
            ?: normalizeAiPlans(plans).first()
    }

    /** Capítulo genérico de vídeo recém-salvo ("Início"), que a IA substitui. */
    fun hasGenericChapters(t: Tutorial): Boolean =
        t.chapters.isEmpty() || (t.chapters.size == 1 &&
            TutorialLogic.normalize(t.chapters[0].title) == "inicio")

    /** Aula concluída = todos os capítulos marcados (progresso já existente). */
    fun lessonDone(t: Tutorial, done: Set<String>): Boolean =
        t.chapters.isNotEmpty() && t.chapters.indices.all { "${t.id}:$it" in done }
}

/** O que a IA reconheceu de um vídeo: tópicos + lugar na hierarquia do curso. */
data class AiRecognition(
    val courseTitle: String,
    val moduleTitle: String,
    val lessonTitle: String,
    val plan: CoursePlan,
    val chapters: List<TutorialChapter>
)

/**
 * IA reconhece e faz os tópicos (chave do próprio Fernando, uma por vez).
 * Um único pedido gera: os TÓPICOS do vídeo (capítulos com tempo estimado,
 * passos e comandos) e a HIERARQUIA da matéria (curso -> módulos -> aulas,
 * básico -> avançado) com o lugar desta aula nela — mesmo matéria nova.
 * A estrutura gerada fica guardada no aparelho e é reusada nos próximos
 * vídeos do curso. Sem chave, nada disso roda: valem as regras atuais.
 */
object AiLogic {
    fun buildPrompt(t: Tutorial, description: String = "",
                    existingPlan: CoursePlan? = null): String = buildString {
        append("Você organiza tutoriais em vídeo em cursos. Analise este vídeo:\n")
        append("Título: ${t.title}\n")
        if (t.topic.isNotBlank()) append("Tema pesquisado: ${t.topic}\n")
        if (description.isNotBlank())
            append("Descrição do vídeo:\n${description.take(3000)}\n")
        if (!CourseLogic.hasGenericChapters(t)) {
            append("Capítulos já conhecidos:\n")
            for (c in t.chapters)
                append("${TutorialLogic.formatTime(c.startSeconds)} ${c.title}\n")
        }
        if (existingPlan != null) {
            append("\nEste curso já existe no aparelho e é UM curso só desta matéria. ")
            append("Em CURSO, responda exatamente \"${existingPlan.title}\" — não invente ")
            append("nome variante nem crie outro curso da mesma matéria. Reuse estes ")
            append("módulos e aulas; se este vídeo traz assunto relacionado que ainda ")
            append("não está na estrutura, EXPANDA o curso: acrescente os módulos/aulas ")
            append("que faltam antes/depois, na ordem de aprendizado, preenchendo as ")
            append("lacunas para o curso ficar completo:\n")
            append("Curso: ${existingPlan.title}\n")
            for (m in existingPlan.modules)
                append("- ${m.title}: ${m.lessons.joinToString("; ") { it.title }}\n")
        }
        append("\nResponda SOMENTE neste formato exato, em português, sem texto fora dele:\n")
        append("CURSO: nome curto da matéria/curso\n")
        append("MODULO: assunto do módulo deste vídeo (sem escrever \"Módulo 1\")\n")
        append("AULA: nome curto desta aula\n")
        append("ESTRUTURA:\n")
        append("- Primeiros passos: Aula um; Aula dois; Aula três\n")
        append("- Assunto seguinte: Aula quatro; Aula cinco\n")
        append("TOPICOS:\n")
        append("00:00 Título do tópico | Passo um; Passo dois \$ comando (se houver)\n")
        append("02:30 Próximo tópico | Passo um; Passo dois\n")
        append("\nRegras: estrutura completa da matéria, sem lacunas, com 3 a 6 módulos ")
        append("do básico ao avançado e 2 a 4 aulas por módulo; nome de módulo é o ")
        append("assunto (\"Ritmo e batida\"), nunca \"Módulo 1\"/\"Módulo 2\"; a aula deste ")
        append("vídeo tem que estar na estrutura, no módulo certo. ")
        append("Tópicos: 4 a 8 capítulos do vídeo, tempos crescentes começando em 00:00 ")
        append("(estimados pelo conteúdo, ou os da descrição se houver), ")
        append("2 a 4 passos curtos por capítulo e comando depois de \$ só quando houver comando de verdade.")
    }

    private fun cleanLine(raw: String): String = raw.trim()
        .trim('*', '#', '`', ' ')
        .replace(Regex("^[-•]\\s*"), "")
        .trim()

    private fun fieldValue(line: String, vararg names: String): String? {
        val norm = TutorialLogic.normalize(line)
        for (name in names) {
            if (norm.startsWith("$name:")) return line.substringAfter(':').trim()
                .trim('*', '`', '"', ' ')
        }
        return null
    }

    private val stopWords = setOf("para", "com", "sem", "uma", "uns", "umas", "dos", "das",
        "de", "do", "da", "em", "no", "na", "nos", "nas", "e", "o", "a", "ao", "aos",
        "como", "que", "seu", "sua", "mais", "pelo", "pela")

    /** Palavras-chave de uma aula planejada, para casar vídeos futuros nela. */
    fun lessonKeywords(title: String): List<String> =
        TutorialLogic.normalize(title).split(Regex("[^a-z0-9]+"))
            .filter { it.length > 3 && it !in stopWords }.distinct()

    /** Id pela matéria normalizada: nome variante da IA cai no mesmo curso. */
    fun courseIdFor(courseTitle: String): String =
        "ia-" + CourseLogic.subjectKey(courseTitle)
            .replace(' ', '-').ifEmpty { "curso" }

    /**
     * Lê a resposta da IA tolerando markdown, acentos e texto extra:
     * só aproveita as linhas do formato. Null = não veio nada utilizável
     * (sem curso ou sem tópicos), e a tela avisa sem apagar o que existe.
     */
    fun parseRecognition(text: String): AiRecognition? {
        var course = ""; var module = ""; var lesson = ""
        val modules = mutableListOf<PlannedModule>()
        val topicLines = mutableListOf<String>()
        var section = ""
        for (raw in text.lines()) {
            val line = cleanLine(raw)
            if (line.isEmpty()) continue
            val norm = TutorialLogic.normalize(line).trimEnd(':')
            when {
                norm == "estrutura" -> { section = "estrutura"; continue }
                norm == "topicos" || norm == "capitulos" -> { section = "topicos"; continue }
            }
            val courseValue = fieldValue(line, "curso")
            if (courseValue != null) { course = courseValue; continue }
            val moduleValue = fieldValue(line, "modulo")
            if (moduleValue != null) { module = moduleValue; continue }
            val lessonValue = fieldValue(line, "aula")
            if (lessonValue != null) { lesson = lessonValue; continue }
            if (section == "estrutura" && line.contains(':')) {
                // Nome de módulo é o assunto; "Módulo 1 (mais básico)" é limpo
                // e o nome real é inferido das aulas na normalização.
                val modTitle = CourseLogic.cleanModuleTitle(
                    line.substringBefore(':').trim().trim('*', '`', ' '))
                val lessons = line.substringAfter(':').split(';', ',')
                    .map { CourseLogic.cleanLessonTitle(it.trim().trim('*', '`', '.', ' ')) }
                    .filter { it.length >= 2 }.distinct().take(8)
                if (lessons.isNotEmpty() && modules.size < 8)
                    modules += PlannedModule(modTitle,
                        lessons.map { PlannedLesson(it, lessonKeywords(it)) })
            } else if (section == "topicos" ||
                Regex("""^\d{1,2}:\d{2}(:\d{2})?\s+\S""").containsMatchIn(line)) {
                topicLines += line
            }
        }
        val chapters = TutorialLogic.parseManualChapters(topicLines.joinToString("\n"))
            .distinctBy { it.startSeconds }.take(12)
        if (course.isEmpty() || chapters.isEmpty()) return null
        module = CourseLogic.cleanModuleTitle(module)
        lesson = CourseLogic.cleanLessonTitle(lesson).ifEmpty { chapters.first().title }
        // A aula deste vídeo tem que existir na estrutura guardada.
        val mi = modules.indexOfFirst {
            module.isNotEmpty() &&
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(module)
        }
        if (mi < 0) {
            val containing = modules.indexOfFirst { mod ->
                mod.lessons.any {
                    TutorialLogic.normalize(it.title) == TutorialLogic.normalize(lesson)
                }
            }
            if (containing < 0) {
                modules += PlannedModule(module,
                    listOf(PlannedLesson(lesson, lessonKeywords(lesson))))
            }
        } else if (modules[mi].lessons.none {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(lesson)
            }) {
            modules[mi] = modules[mi].copy(
                lessons = modules[mi].lessons +
                    PlannedLesson(lesson, lessonKeywords(lesson)))
        }
        // Nome/id canônicos da matéria e módulos com nome limpo/inferido;
        // em matéria conhecida, o mapa pronto completa as lacunas.
        val plan = CourseLogic.normalizeAiPlans(listOf(CoursePlan(
            id = courseIdFor(course),
            title = course,
            matchKeywords = listOf(TutorialLogic.normalize(course)),
            modules = modules))).first()
        val finalModule = plan.modules.firstOrNull { mod ->
            mod.lessons.any {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(lesson)
            }
        }?.title ?: module.ifEmpty { plan.modules.firstOrNull()?.title ?: "Primeiros passos" }
        return AiRecognition(plan.title, finalModule, lesson, plan, chapters)
    }
}
