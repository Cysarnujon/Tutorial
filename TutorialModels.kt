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
    val chapters: List<TutorialChapter>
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
