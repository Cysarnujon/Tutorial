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
        CoursePlan("fl-studio", "FL Studio", listOf("fl studio", "fruity loops"), listOf(
            module("Primeiros passos",
                lesson("Instalar e configurar o FL Studio", "instalar", "configurar", "configuracao", "setup", "primeiros passos"),
                lesson("Conhecer a interface", "interface", "conhecer", "channel rack", "playlist", "iniciante", "comecar", "introducao")),
            module("Ritmo e batida",
                lesson("Ritmo e divisão de tempo", "ritmo", "divisao de tempo", "compasso", "bpm", "metronomo", "tempo"),
                lesson("Montar a batida com drums", "batida", "drums", "bateria", "kick", "hi hat", "hihat", "percussao", "beat"),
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

    private fun textOf(t: Tutorial): String =
        TutorialLogic.normalize(t.topic + " " + t.title)

    private fun keywordScore(text: String, keywords: List<String>): Int =
        // Palavra inteira: "eq" não casa dentro de "sequência", "for" não casa em "formação".
        keywords.sumOf { kw ->
            if (Regex("(?<![a-z0-9])" + Regex.escape(kw) + "(?![a-z0-9])").containsMatchIn(text))
                kw.length else 0
        }

    /**
     * Curso de um tutorial: estrutura gerada pela IA e guardada no aparelho
     * tem prioridade (reusada nos próximos vídeos do curso); depois tema
     * conhecido pelo título/tema; senão a estrutura genérica.
     */
    fun planFor(t: Tutorial, aiPlans: List<CoursePlan> = emptyList()): CoursePlan {
        aiPlans.firstOrNull { it.id == t.courseId && t.courseId.isNotEmpty() }?.let { return it }
        // Vídeo novo do mesmo curso: casa pelo nome do curso no tema/título.
        var aiBest: CoursePlan? = null; var aiBestScore = 0
        for (plan in aiPlans) {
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
        // Lugar reconhecido pela IA: vale exatamente onde ela colocou a aula.
        if (t.courseId == plan.id && t.moduleTitle.isNotBlank()) {
            val mi = plan.modules.indexOfFirst {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(t.moduleTitle)
            }
            if (mi >= 0) {
                val li = plan.modules[mi].lessons.indexOfFirst {
                    TutorialLogic.normalize(it.title) == TutorialLogic.normalize(t.lessonTitle)
                }
                return mi to if (li >= 0) li else plan.modules[mi].lessons.size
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
     * Monta os cursos a partir dos tutoriais salvos. Um vídeo só já gera
     * a hierarquia inteira; vídeo novo do mesmo tema entra no módulo
     * certo, sem duplicar curso. Ordem é a do conteúdo, não a de salvar.
     */
    fun buildCourses(tutorials: List<Tutorial>,
                     aiPlans: List<CoursePlan> = emptyList()): List<CourseView> {
        val byPlan = linkedMapOf<String, Pair<CoursePlan, MutableList<Tutorial>>>()
        for (t in tutorials) {
            val plan = planFor(t, aiPlans)
            byPlan.getOrPut(plan.id) { plan to mutableListOf() }.second += t
        }
        return byPlan.values.map { (plan, saved) ->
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
                            "${plan.title} ${planned.title}")
                    } else {
                        // Mais de um vídeo no mesmo lugar: todos viram aula, na ordem.
                        for (t in here) lessons += CourseLesson(++number, mod.title, t.title, t,
                            "${plan.title} ${planned.title}")
                    }
                }
                // Aulas extras (sem lugar planejado) fecham o módulo.
                for (t in placed[mi to mod.lessons.size].orEmpty())
                    lessons += CourseLesson(++number, mod.title, t.title, t, plan.title)
                CourseModuleView(mod.title, lessons)
            }
            CourseView(plan.id, plan.title, modules,
                savedCount = saved.size,
                plannedCount = plan.modules.sumOf { it.lessons.size })
        }.sortedWith(compareByDescending<CourseView> { it.savedCount }.thenBy { it.title })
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
     * Junta a estrutura que a IA gerou agora com a já guardada do curso:
     * módulos/aulas que já existiam ficam (na ordem deles), os novos entram
     * no fim do módulo certo. Assim o próximo vídeo reusa a mesma hierarquia
     * em vez de a IA redesenhar o curso a cada salvamento.
     */
    fun mergeAiPlan(existing: CoursePlan?, incoming: CoursePlan): CoursePlan {
        if (existing == null) return incoming
        val modules = existing.modules.map { it.copy(lessons = it.lessons.toMutableList()) }
            .toMutableList()
        for (mod in incoming.modules) {
            val target = modules.firstOrNull {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(mod.title)
            }
            if (target == null) {
                if (modules.size < 8) modules += mod.copy(lessons = mod.lessons.take(8))
            } else {
                val lessons = target.lessons.toMutableList()
                for (lesson in mod.lessons) {
                    if (lessons.none {
                            TutorialLogic.normalize(it.title) ==
                                TutorialLogic.normalize(lesson.title)
                        } && lessons.size < 8) lessons += lesson
                }
                modules[modules.indexOf(target)] = target.copy(lessons = lessons)
            }
        }
        return existing.copy(
            matchKeywords = (existing.matchKeywords + incoming.matchKeywords).distinct(),
            modules = modules)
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
            append("\nEste curso já existe no aparelho. Reuse exatamente estes ")
            append("módulos e aulas, só acrescentando se faltar algo:\n")
            append("Curso: ${existingPlan.title}\n")
            for (m in existingPlan.modules)
                append("- ${m.title}: ${m.lessons.joinToString("; ") { it.title }}\n")
        }
        append("\nResponda SOMENTE neste formato exato, em português, sem texto fora dele:\n")
        append("CURSO: nome curto da matéria/curso\n")
        append("MODULO: módulo deste vídeo na ordem de aprendizado\n")
        append("AULA: nome curto desta aula\n")
        append("ESTRUTURA:\n")
        append("- Módulo 1 (mais básico): Aula um; Aula dois; Aula três\n")
        append("- Módulo 2: Aula quatro; Aula cinco\n")
        append("TOPICOS:\n")
        append("00:00 Título do tópico | Passo um; Passo dois \$ comando (se houver)\n")
        append("02:30 Próximo tópico | Passo um; Passo dois\n")
        append("\nRegras: estrutura com 3 a 6 módulos do básico ao avançado, ")
        append("2 a 4 aulas por módulo, e a aula deste vídeo tem que estar na estrutura. ")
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

    fun courseIdFor(courseTitle: String): String =
        "ia-" + TutorialLogic.normalize(courseTitle)
            .replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "curso" }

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
                val modTitle = line.substringBefore(':').trim().trim('*', '`', ' ')
                val lessons = line.substringAfter(':').split(';', ',')
                    .map { it.trim().trim('*', '`', '.', ' ') }
                    .filter { it.length >= 2 }.distinct().take(8)
                if (modTitle.isNotEmpty() && lessons.isNotEmpty() && modules.size < 8)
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
        if (module.isEmpty()) module = modules.firstOrNull()?.title ?: "Primeiros passos"
        if (lesson.isEmpty()) lesson = chapters.first().title
        // A aula deste vídeo tem que existir na estrutura guardada.
        val mi = modules.indexOfFirst {
            TutorialLogic.normalize(it.title) == TutorialLogic.normalize(module)
        }
        if (mi < 0) {
            modules += PlannedModule(module,
                listOf(PlannedLesson(lesson, lessonKeywords(lesson))))
        } else if (modules[mi].lessons.none {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(lesson)
            }) {
            modules[mi] = modules[mi].copy(
                lessons = modules[mi].lessons +
                    PlannedLesson(lesson, lessonKeywords(lesson)))
        }
        val plan = CoursePlan(
            id = courseIdFor(course),
            title = course,
            matchKeywords = listOf(TutorialLogic.normalize(course)),
            modules = modules)
        return AiRecognition(course, module, lesson, plan, chapters)
    }
}
