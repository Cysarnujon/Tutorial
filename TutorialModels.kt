package com.nexus.tutorial

import java.net.URLEncoder
import java.text.Normalizer

data class TutorialStep(val text: String, val command: String? = null)
data class TutorialChapter(
    val title: String,
    val startSeconds: Int,
    val steps: List<TutorialStep> = emptyList(),
    /** Trecho de enrolação/propaganda marcado para pular (IA ou manual). */
    val skip: Boolean = false,
    /** Fim exato do trecho (legenda/IA), -1 = até o próximo capítulo. */
    val endSeconds: Int = -1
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
    /** Caminho de ramos, ex.: "DAWs > FL Studio" (vazio = direto no curso). */
    val branchTitle: String = "",
    val moduleTitle: String = "",
    val lessonTitle: String = "",
    /** Origem dos tópicos da IA: "legenda" (tempos exatos) ou "estimado". */
    val topicsSource: String = ""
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

    /**
     * Capítulo de enrolação/marketing para pular: a IA marca "Pular: ..."
     * (intro enrolada, propaganda, "se inscreva", patrocínio, vinheta).
     * Título que já diz isso com todas as letras também conta; aula sobre
     * marketing de verdade ("criar propaganda") não é marcada.
     */
    fun isSkipChapterTitle(title: String): Boolean {
        val n = normalize(title).trim()
        if (n.startsWith("pular") || n.startsWith("skip")) return true
        return listOf("enrolacao", "intro enrolada", "abertura enrolada",
            "vinheta", "patrocinio", "anuncio do patrocinador",
            "propaganda do canal", "publicidade do canal",
            "marketing do canal", "se inscreva", "inscreva-se",
            "inscreva se", "deixe o like", "ativa o sininho")
            .any { n.contains(it) }
    }

    /** Título de pular no formato único "Pular: propaganda/intro". */
    fun skipChapterTitle(title: String): String {
        val clean = title.trim().trim('-', '–', '—', ':', ' ')
        val n = normalize(clean)
        return if (n.startsWith("pular") || n.startsWith("skip"))
            "Pular: " + clean.substringAfter(':').trim()
                .ifEmpty { clean.removePrefix("Pular").removePrefix("pular").trim() }
                .ifEmpty { "enrolação" }
        else "Pular: " + clean.replaceFirstChar { it.lowercase() }
    }

    /**
     * Faixas para o player pular sozinho: do início do capítulo "Pular"
     * até o próximo capítulo. Fim -1 = até o fim do vídeo (outro final).
     */
    fun skipRanges(chapters: List<TutorialChapter>): List<Pair<Int, Int>> {
        val sorted = chapters.sortedBy { it.startSeconds }
        return sorted.mapIndexedNotNull { i, chapter ->
            if (!chapter.skip && !isSkipChapterTitle(chapter.title)) null
            else {
                // Fim exato da legenda/IA manda; senão até o próximo capítulo.
                val end = if (chapter.endSeconds > chapter.startSeconds)
                    chapter.endSeconds
                else sorted.getOrNull(i + 1)?.startSeconds ?: -1
                if (end == -1 || end > chapter.startSeconds)
                    chapter.startSeconds to end else null
            }
        }
    }

    /** Capítulos da descrição: linhas "01:15 Título" ou "1:02:03 - Título". */
    fun parseChaptersFromDescription(description: String): List<TutorialChapter> {
        val re = Regex("""(?:^|\s)(?:(\d+):)?([0-5]?\d):([0-5]\d)\s*[-–—:.]?\s*(.+)$""")
        val out = mutableListOf<TutorialChapter>()
        for (raw in description.lines()) {
            val line = raw.trim().trim('-', '•', '*', ' ')
            val m = re.find(line) ?: continue
            val rawTitle = m.groupValues[4].trim().trim('-', '–', '—', ':', ' ')
            if (rawTitle.length < 2) continue
            val skip = isSkipChapterTitle(rawTitle)
            val title = if (skip) skipChapterTitle(rawTitle) else rawTitle
            out += TutorialChapter(title,
                timeToSeconds(m.groupValues[1].ifEmpty { null }, m.groupValues[2], m.groupValues[3]),
                skip = skip)
        }
        return out.distinctBy { it.startSeconds }.sortedBy { it.startSeconds }
    }

    /**
     * Cadastro manual / tópicos da IA, uma linha por capítulo:
     * 01:15 Título | Passo um; Passo dois $ npm init -y; Passo três
     * 00:00-01:20 Pular: propaganda/intro | Pule para o próximo tópico
     * O trecho depois de $ vira o comando copiável daquele passo; a faixa
     * início-fim guarda o tempo exato (principalmente do trecho de pular).
     */
    fun parseManualChapters(text: String): List<TutorialChapter> {
        val chapters = mutableListOf<TutorialChapter>()
        for (raw in text.lines()) {
            val line = raw.trim(); if (line.isEmpty()) continue
            val head = line.substringBefore('|').trim()
            val m = Regex("""^(?:(\d+):)?([0-5]?\d):([0-5]\d)(?:\s*[-–—]\s*(?:(\d+):)?([0-5]?\d):([0-5]\d))?\s+(.+)$""").find(head)
            val rawTitle: String; val seconds: Int; var endSeconds = -1
            if (m != null) {
                seconds = timeToSeconds(m.groupValues[1].ifEmpty { null }, m.groupValues[2], m.groupValues[3])
                if (m.groupValues[5].isNotEmpty())
                    endSeconds = timeToSeconds(m.groupValues[4].ifEmpty { null },
                        m.groupValues[5], m.groupValues[6])
                rawTitle = m.groupValues[7].trim()
            } else { seconds = chapters.lastOrNull()?.startSeconds?.plus(60) ?: 0; rawTitle = head }
            val skip = isSkipChapterTitle(rawTitle)
            val title = if (skip) skipChapterTitle(rawTitle) else rawTitle
            val stepsText = if (line.contains('|')) line.substringAfter('|') else ""
            val steps = stepsText.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
                if (part.contains('$')) TutorialStep(part.substringBefore('$').trim(), part.substringAfter('$').trim().ifEmpty { null })
                else TutorialStep(part, extractCommand(part))
            }
            chapters += TutorialChapter(title, seconds, steps, skip,
                if (endSeconds > seconds) endSeconds else -1)
        }
        return chapters.sortedBy { it.startSeconds }
    }

    fun manualChaptersText(chapters: List<TutorialChapter>): String = chapters.joinToString("\n") { c ->
        val steps = c.steps.joinToString("; ") { s -> if (s.command != null) "${s.text} $ ${s.command}" else s.text }
        val range = if (c.endSeconds > c.startSeconds)
            "${formatTime(c.startSeconds)}-${formatTime(c.endSeconds)}"
        else formatTime(c.startSeconds)
        "$range ${c.title}" + if (steps.isNotEmpty()) " | $steps" else ""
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

/** Uma fala da legenda pública do vídeo, com tempo de início e fim. */
data class CaptionSegment(val startSeconds: Int, val endSeconds: Int, val text: String)

/** Faixa de legenda pública listada pelo player (manual ou automática). */
data class CaptionTrack(
    val baseUrl: String,
    val languageCode: String,
    val automatic: Boolean,
    val name: String = ""
)

/**
 * Transcrição de verdade a partir da legenda PÚBLICA do vídeo, quando ele
 * tem uma acessível sem chave: faixas listadas pelo player/timedtext e o
 * texto com tempos (json3, XML ou VTT). Nada de baixar áudio: só a
 * legenda que o próprio YouTube já publica para o vídeo. Vídeo sem
 * legenda, com legenda desligada pelo dono, privado ou com bloqueio de
 * idade/login pode não ter faixa acessível — aí os tópicos são estimados
 * pelo título/descrição e a tela avisa.
 */
object CaptionLogic {
    /** Desfaz escapes de string JSON (\\u0026, \\n, \\", \\/). */
    fun unescapeJson(raw: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val n = raw[i + 1]) {
                    'n' -> { out.append('\n'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    'b' -> { out.append('\b'); i += 2 }
                    'f' -> { out.append('\u000C'); i += 2 }
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            out.append(code.toChar()); i += 6
                        } else { out.append(n); i += 2 }
                    }
                    else -> { out.append(n); i += 2 }
                }
            } else { out.append(c); i++ }
        }
        return out.toString()
    }

    private fun jsonStringField(obj: String, field: String): String? =
        Regex(""""$field"\s*:\s*"((?:\\.|[^"\\])*)"""")
            .find(obj)?.groupValues?.get(1)?.let { unescapeJson(it) }

    /** Faixas de legenda da resposta do player (captions.captionTracks). */
    fun parseCaptionTracks(playerJson: String): List<CaptionTrack> {
        val start = playerJson.indexOf("\"captionTracks\"")
        if (start < 0) return emptyList()
        val arrayStart = playerJson.indexOf('[', start)
        if (arrayStart < 0) return emptyList()
        // Fecha o array respeitando strings e aninhamento.
        var depth = 0; var inString = false; var escaped = false; var end = -1
        for (i in arrayStart until playerJson.length) {
            val c = playerJson[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) { end = i; break } }
            }
        }
        if (end < 0) return emptyList()
        val array = playerJson.substring(arrayStart, end + 1)
        val tracks = mutableListOf<CaptionTrack>()
        var objStart = -1; depth = 0; inString = false; escaped = false
        for (i in array.indices) {
            val c = array[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> { if (depth == 0) objStart = i; depth++ }
                '}' -> {
                    depth--
                    if (depth == 0 && objStart >= 0) {
                        val obj = array.substring(objStart, i + 1)
                        val baseUrl = jsonStringField(obj, "baseUrl")
                        if (!baseUrl.isNullOrBlank()) tracks += CaptionTrack(
                            baseUrl = baseUrl,
                            languageCode = jsonStringField(obj, "languageCode") ?: "",
                            automatic = jsonStringField(obj, "kind") == "asr",
                            name = jsonStringField(obj, "simpleText") ?: "")
                        objStart = -1
                    }
                }
            }
        }
        return tracks
    }

    /** Descrição do vídeo da resposta do player, quando vem. */
    fun parseShortDescription(playerJson: String): String =
        jsonStringField(playerJson, "shortDescription") ?: ""

    /** Faixas da lista timedtext antiga (XML), como reserva. */
    fun parseTimedTextTrackList(xml: String, videoId: String): List<CaptionTrack> {
        val tracks = mutableListOf<CaptionTrack>()
        for (m in Regex("""<track\b([^>]*)/?>""").findAll(xml)) {
            val attrs = m.groupValues[1]
            fun attr(name: String): String =
                Regex("""$name="([^"]*)"""").find(attrs)?.groupValues?.get(1)
                    ?.let { unescapeXml(it) } ?: ""
            val lang = attr("lang_code")
            if (lang.isBlank()) continue
            val kind = attr("kind"); val name = attr("name")
            val url = buildString {
                append("https://www.youtube.com/api/timedtext?v=")
                append(videoId).append("&lang=").append(lang)
                if (kind.isNotBlank()) append("&kind=").append(kind)
                if (name.isNotBlank()) append("&name=")
                    .append(java.net.URLEncoder.encode(name, "UTF-8"))
            }
            tracks += CaptionTrack(url, lang, kind == "asr", name)
        }
        return tracks
    }

    /**
     * Melhor faixa: português manual, português automática, inglês
     * manual, inglês automática, qualquer manual, qualquer uma.
     */
    fun chooseTrack(tracks: List<CaptionTrack>): CaptionTrack? {
        if (tracks.isEmpty()) return null
        fun rank(track: CaptionTrack): Int {
            val lang = track.languageCode.lowercase()
            return when {
                lang.startsWith("pt") && !track.automatic -> 0
                lang.startsWith("pt") -> 1
                lang.startsWith("en") && !track.automatic -> 2
                lang.startsWith("en") -> 3
                !track.automatic -> 4
                else -> 5
            }
        }
        return tracks.minByOrNull { rank(it) }
    }

    fun unescapeXml(raw: String): String = raw
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace(Regex("""&#(\d+);""")) { it.groupValues[1].toIntOrNull()
            ?.toChar()?.toString() ?: "" }

    private fun cleanCaptionText(raw: String): String =
        unescapeXml(raw).replace(Regex("""<[^>]+>"""), " ")
            .replace(Regex("\\s+"), " ").trim()

    /** Legenda em qualquer formato público: json3, XML (text/p) ou VTT. */
    fun parseTranscript(raw: String): List<CaptionSegment> {
        val text = raw.trim()
        if (text.isEmpty()) return emptyList()
        val segments = when {
            text.startsWith("{") -> parseJson3(text)
            text.startsWith("WEBVTT") -> parseVtt(text)
            text.contains("<text ") || text.contains("<text>") -> parseXmlText(text)
            text.contains("<p ") || text.contains("<p>") -> parseSrv3(text)
            else -> emptyList()
        }
        return segments.filter { it.text.isNotBlank() }
            .sortedBy { it.startSeconds }
    }

    private fun parseJson3(json: String): List<CaptionSegment> {
        val out = mutableListOf<CaptionSegment>()
        // Cada evento: {"tStartMs":1234,"dDurationMs":2000,"segs":[{"utf8":"..."}]}
        for (m in Regex(""""tStartMs"\s*:\s*(\d+)""").findAll(json)) {
            val startMs = m.groupValues[1].toLongOrNull() ?: continue
            val tail = json.substring(m.range.last + 1,
                minOf(json.length, m.range.last + 4000))
            val durationMs = Regex(""""dDurationMs"\s*:\s*(\d+)""")
                .find(tail)?.groupValues?.get(1)?.toLongOrNull() ?: 2000
            val segsStart = tail.indexOf("\"segs\"")
            if (segsStart < 0) continue
            val segsEnd = tail.indexOf(']', segsStart)
            if (segsEnd < 0) continue
            val segs = tail.substring(segsStart, segsEnd)
            val spoken = Regex(""""utf8"\s*:\s*"((?:\\.|[^"\\])*)"""")
                .findAll(segs).joinToString("") { unescapeJson(it.groupValues[1]) }
            val clean = cleanCaptionText(spoken)
            if (clean.isBlank()) continue
            out += CaptionSegment((startMs / 1000).toInt(),
                ((startMs + durationMs) / 1000).toInt().coerceAtLeast((startMs / 1000).toInt()),
                clean)
        }
        return out
    }

    private fun parseXmlText(xml: String): List<CaptionSegment> {
        val out = mutableListOf<CaptionSegment>()
        for (m in Regex("""<text\b([^>]*)>(.*?)</text>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml)) {
            val attrs = m.groupValues[1]
            val start = Regex("""start="([\d.]+)"""").find(attrs)
                ?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val dur = Regex("""dur="([\d.]+)"""").find(attrs)
                ?.groupValues?.get(1)?.toDoubleOrNull() ?: 2.0
            val clean = cleanCaptionText(m.groupValues[2])
            if (clean.isBlank()) continue
            out += CaptionSegment(start.toInt(), (start + dur).toInt(), clean)
        }
        return out
    }

    private fun parseSrv3(xml: String): List<CaptionSegment> {
        val out = mutableListOf<CaptionSegment>()
        for (m in Regex("""<p\b([^>]*)>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml)) {
            val attrs = m.groupValues[1]
            val startMs = Regex("""\bt="(\d+)"""").find(attrs)
                ?.groupValues?.get(1)?.toLongOrNull() ?: continue
            val durMs = Regex("""\bd="(\d+)"""").find(attrs)
                ?.groupValues?.get(1)?.toLongOrNull() ?: 2000
            val clean = cleanCaptionText(m.groupValues[2])
            if (clean.isBlank()) continue
            out += CaptionSegment((startMs / 1000).toInt(),
                ((startMs + durMs) / 1000).toInt(), clean)
        }
        return out
    }

    private fun vttTime(raw: String): Int {
        val parts = raw.trim().replace(',', '.').split(':')
        return try {
            when (parts.size) {
                3 -> parts[0].toInt() * 3600 + parts[1].toInt() * 60 +
                    parts[2].toDouble().toInt()
                2 -> parts[0].toInt() * 60 + parts[1].toDouble().toInt()
                else -> 0
            }
        } catch (e: Exception) { 0 }
    }

    private fun parseVtt(vtt: String): List<CaptionSegment> {
        val out = mutableListOf<CaptionSegment>()
        val blocks = vtt.replace("\r\n", "\n").split(Regex("\n\\s*\n"))
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val cueIdx = lines.indexOfFirst { it.contains("-->") }
            if (cueIdx < 0) continue
            val times = lines[cueIdx].split("-->")
            if (times.size < 2) continue
            val start = vttTime(times[0])
            val end = vttTime(times[1].trim().substringBefore(' '))
            val clean = cleanCaptionText(lines.drop(cueIdx + 1).joinToString(" "))
            if (clean.isBlank()) continue
            out += CaptionSegment(start, end.coerceAtLeast(start), clean)
        }
        return out
    }

    /**
     * Transcrição para o prompt da IA: falas agrupadas em trechos de até
     * ~25 segundos, cada um com [início-fim] exatos da legenda, para ela
     * montar os tópicos e marcar a enrolação com tempo certo. Corta no
     * limite de caracteres avisando, sem inventar o resto.
     */
    fun formatForPrompt(segments: List<CaptionSegment>,
                        maxChars: Int = 30000): String {
        if (segments.isEmpty()) return ""
        val chunks = mutableListOf<CaptionSegment>()
        for (segment in segments) {
            val last = chunks.lastOrNull()
            if (last != null && segment.endSeconds - last.startSeconds <= 25 &&
                segment.startSeconds - last.endSeconds <= 3) {
                chunks[chunks.lastIndex] = last.copy(
                    endSeconds = maxOf(last.endSeconds, segment.endSeconds),
                    text = (last.text + " " + segment.text).trim())
            } else chunks += segment
        }
        val out = StringBuilder()
        for (chunk in chunks) {
            val line = "[${TutorialLogic.formatTime(chunk.startSeconds)}-" +
                "${TutorialLogic.formatTime(chunk.endSeconds)}] ${chunk.text}\n"
            if (out.length + line.length > maxChars) {
                out.append("[transcrição cortada aqui pelo tamanho; " +
                    "use o que veio e estime só o restante]\n")
                break
            }
            out.append(line)
        }
        return out.toString().trim()
    }
}

/**
 * Estrutura de curso: cada vídeo salvo vira uma AULA, organizada por
 * hierarquia de conteúdo com o ASSUNTO MAIOR acima da ferramenta:
 * curso (assunto maior) -> ramos -> módulos -> aulas, na ordem de
 * aprendizado. FL Studio não é o topo: acima dele estão Produção
 * Musical / Home Studio e o ramo DAWs, com as outras DAWs ao lado.
 * Não é por número no título nem por ordem de salvamento.
 *
 * Mesmo com UM vídeo salvo, a árvore inteira já aparece: a aula salva
 * no lugar certo e os ramos/módulos/aulas restantes como estrutura
 * ("ainda sem vídeo — pesquisar", tocável para pesquisar aquela aula).
 * Assunto relacionado novo EXPANDE a árvore para cima e para os lados
 * (níveis maiores e ramos irmãos que faltam), sem lacunas e sem criar
 * curso separado.
 *
 * Sem IA obrigatória: assuntos conhecidos têm mapa de conteúdo próprio
 * e a classificação é por palavras-chave do título/tema pesquisado;
 * tema desconhecido ganha a estrutura genérica de aprendizado. Com IA,
 * ela tem que saber o que é maior: posiciona o vídeo na árvore
 * completa do assunto, criando o que tem antes, depois e ao lado.
 * A classificação é derivada (nada muda no que já está salvo), então
 * tutoriais antigos viram aulas nos lugares certos sem perder nada:
 * o curso de FL Studio de antes vira ramo dentro de Produção Musical.
 */
data class PlannedLesson(val title: String, val keywords: List<String>)
data class PlannedModule(val title: String, val lessons: List<PlannedLesson>)

/**
 * Ramo da árvore (ex.: "DAWs", dentro dele "FL Studio", dentro dele os
 * módulos). Ramo sem título = módulos direto no curso (estrutura antiga
 * ou genérica). [keywords] identificam a ferramenta/assunto do ramo no
 * título do vídeo ("ableton", "fl studio"), para a aula cair no ramo
 * certo mesmo com módulo de mesmo nome em ramos diferentes.
 */
data class PlannedBranch(
    val title: String,
    val keywords: List<String> = emptyList(),
    val modules: List<PlannedModule> = emptyList(),
    val children: List<PlannedBranch> = emptyList()
) {
    /** Módulos deste ramo e dos filhos, na ordem da árvore. */
    val allModules: List<PlannedModule>
        get() = modules + children.flatMap { it.allModules }
}

data class CoursePlan(
    val id: String,
    val title: String,
    val matchKeywords: List<String>,
    val branches: List<PlannedBranch>
) {
    /** Todos os módulos da árvore, na ordem (ramo a ramo, básico -> avançado). */
    val modules: List<PlannedModule>
        get() = branches.flatMap { it.allModules }

    /** Caminhos de ramo de cada módulo, na mesma ordem de [modules]. */
    val moduleBranchPaths: List<List<String>>
        get() {
            val out = mutableListOf<List<String>>()
            fun walk(branch: PlannedBranch, path: List<String>) {
                val here = if (branch.title.isBlank()) path else path + branch.title
                repeat(branch.modules.size) { out += here }
                branch.children.forEach { walk(it, here) }
            }
            branches.forEach { walk(it, emptyList()) }
            return out
        }

    /** Palavras-chave dos ramos de cada módulo, na mesma ordem de [modules]. */
    val moduleBranchKeywords: List<List<String>>
        get() {
            val out = mutableListOf<List<String>>()
            fun walk(branch: PlannedBranch, keywords: List<String>) {
                val here = keywords + branch.keywords +
                    listOf(TutorialLogic.normalize(branch.title)).filter { it.isNotBlank() }
                repeat(branch.modules.size) { out += here.distinct() }
                branch.children.forEach { walk(it, here) }
            }
            branches.forEach { walk(it, emptyList()) }
            return out
        }
}

/** Aula na tela do curso: tutorial salvo, ou estrutura ainda sem vídeo. */
data class CourseLesson(
    val number: Int,
    val moduleTitle: String,
    val title: String,
    val tutorial: Tutorial?,
    val searchQuery: String,
    /** Caminho de ramos da aula, ex.: "DAWs · FL Studio" (vazio = direto no curso). */
    val branchTitle: String = ""
)
data class CourseModuleView(
    val title: String,
    val lessons: List<CourseLesson>,
    val branchTitle: String = ""
)
/** Ramo na tela: filhos e/ou módulos, espelhando a árvore do plano. */
data class CourseBranchView(
    val title: String,
    val branches: List<CourseBranchView> = emptyList(),
    val modules: List<CourseModuleView> = emptyList()
) {
    val allModules: List<CourseModuleView>
        get() = modules + branches.flatMap { it.allModules }
}
data class CourseView(
    val id: String,
    val title: String,
    val branches: List<CourseBranchView>,
    val savedCount: Int,
    val plannedCount: Int
) {
    /** Todos os módulos da árvore, na ordem. */
    val modules: List<CourseModuleView>
        get() = branches.flatMap { it.allModules }
}

object CourseLogic {
    private fun lesson(title: String, vararg keywords: String) =
        PlannedLesson(title, keywords.toList())
    private fun module(title: String, vararg lessons: PlannedLesson) =
        PlannedModule(title, lessons.toList())
    /** Ramo com módulos próprios (ex.: "Home Studio", "Teoria musical"). */
    private fun branch(title: String, keywords: List<String>,
                       vararg modules: PlannedModule) =
        PlannedBranch(title, keywords, modules.toList())
    /** Ramo que agrupa ramos irmãos (ex.: "DAWs" -> FL Studio, Ableton...). */
    private fun branchGroup(title: String, keywords: List<String>,
                            vararg children: PlannedBranch) =
        PlannedBranch(title, keywords, children = children.toList())

    /**
     * Mapas de conteúdo dos assuntos conhecidos, já com o assunto MAIOR
     * acima da ferramenta: o curso é a área (Produção Musical / Home
     * Studio, Programação, Design...), a ferramenta é um ramo dentro
     * dela, com os ramos irmãos ao lado. Um vídeo de outra DAW entra no
     * mesmo curso grande, no ramo dela, expandindo a árvore.
     */
    val knownCourses: List<CoursePlan> = listOf(
        CoursePlan("producao-musical", "Produção Musical / Home Studio",
            listOf("fl studio", "fruity loops", "ableton", "reaper", "logic pro",
                "cubase", "studio one", "pro tools", "daw", "daws", "home studio",
                "producao musical", "producao de musica", "mixagem", "masterizacao"),
            listOf(
            branch("Home Studio",
                listOf("home studio", "estudio em casa", "interface de audio",
                    "microfone condensador", "tratamento acustico"),
                module("Equipamentos",
                    lesson("Montar o home studio", "montar home studio", "home studio", "equipamentos", "estudio em casa", "montar o estudio"),
                    lesson("Interface, microfone e fone", "interface de audio", "microfone", "fone de ouvido", "monitor de audio", "caixa de som"),
                    lesson("Acústica do quarto/estúdio", "acustica", "tratamento acustico", "espuma acustica", "isolamento")),
                module("Gravação",
                    lesson("Gravar voz e instrumentos", "gravar voz", "gravacao de voz", "gravar instrumento", "gravando"),
                    lesson("Níveis, ganho e ruído", "ganho", "nivel de gravacao", "ruido", "clipping", "volume de gravacao"))),
            branchGroup("DAWs", listOf("daw", "daws"),
                branch("FL Studio", listOf("fl studio", "fruity loops"),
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
                        lesson("Masterização e exportar a música", "masterizacao", "master", "exportar", "render", "finalizar"))),
                branch("Ableton Live", listOf("ableton"),
                    module("Primeiros passos",
                        lesson("Conhecer a interface do Ableton", "interface", "session view", "arrangement", "iniciante", "introducao", "comecar"),
                        lesson("Criar o primeiro projeto no Ableton", "primeiro projeto", "criar projeto", "configurar", "audio")),
                    module("Produção no Ableton",
                        lesson("Clips, cenas e loops no Ableton", "clip", "clips", "cena", "cenas", "loop", "loops", "sample", "samples"),
                        lesson("Arranjo e automações no Ableton", "arranjo", "automacao", "efeito", "efeitos", "plugin", "plugins")),
                    module("Mixagem no Ableton",
                        lesson("Mixagem e masterização no Ableton", "mixagem", "mixer", "masterizacao", "exportar", "render"))),
                branch("Reaper", listOf("reaper"),
                    module("Primeiros passos",
                        lesson("Instalar e configurar o Reaper", "instalar", "configurar", "configuracao", "audio", "iniciante", "introducao"),
                        lesson("Conhecer a interface do Reaper", "interface", "conhecer", "conhecendo", "trilha", "trilhas")),
                    module("Gravação e edição no Reaper",
                        lesson("Gravar e editar no Reaper", "gravar", "gravacao", "editar", "edicao", "cortar"),
                        lesson("Mixagem no Reaper", "mixagem", "mixer", "efeito", "efeitos", "plugin", "plugins", "masterizacao", "exportar"))),
                branch("Logic Pro", listOf("logic pro"),
                    module("Primeiros passos",
                        lesson("Conhecer a interface do Logic Pro", "interface", "iniciante", "introducao", "comecar", "configurar"),
                        lesson("Gravar e produzir no Logic Pro", "gravar", "gravacao", "produzir", "beat", "arranjo")),
                    module("Mixagem no Logic Pro",
                        lesson("Mixagem e masterização no Logic Pro", "mixagem", "mixer", "masterizacao", "exportar", "bounce"))),
                branch("Cubase", listOf("cubase"),
                    module("Primeiros passos",
                        lesson("Conhecer a interface do Cubase", "interface", "iniciante", "introducao", "comecar", "configurar"),
                        lesson("Gravar e produzir no Cubase", "gravar", "gravacao", "produzir", "midi", "arranjo")),
                    module("Mixagem no Cubase",
                        lesson("Mixagem e masterização no Cubase", "mixagem", "mixer", "masterizacao", "exportar", "render")))),
            branch("Teoria musical", listOf("teoria musical", "teoria da musica"),
                module("Fundamentos da teoria",
                    lesson("Notas, escalas e tonalidade", "notas", "escala", "escalas", "tonalidade", "teoria musical"),
                    lesson("Acordes e campo harmônico", "acorde", "acordes", "campo harmonico", "harmonia", "progressao")),
                module("Ritmo e leitura",
                    lesson("Compasso e subdivisão", "compasso", "subdivisao", "ritmo", "metrica"),
                    lesson("Leitura rítmica e partitura", "partitura", "leitura ritmica", "leitura musical"))),
            branch("Mixagem e masterização", listOf("mixagem", "masterizacao"),
                module("Mixagem",
                    lesson("Equalização e compressão", "equalizacao", "compressor", "compressao", "eq"),
                    lesson("Reverb, delay e efeitos", "reverb", "delay", "efeito", "efeitos"),
                    lesson("Balanço, panorama e volume", "balanco", "panorama", "pan", "volume", "mixagem")),
                module("Masterização",
                    lesson("Loudness e limitador", "loudness", "limitador", "limiter", "masterizacao"),
                    lesson("Exportar e distribuir a música", "exportar", "distribuir", "streaming", "render")))
        )),
        CoursePlan("desenvolvimento-web", "Desenvolvimento Web",
            listOf("api rest", "node.js", "nodejs", "express", "node", "react",
                "reactjs", "react.js", "html", "css", "desenvolvimento web",
                "front-end", "frontend", "back-end", "backend", "full stack", "vue", "angular"),
            listOf(
            branch("Fundamentos da web", listOf("html", "css", "desenvolvimento web"),
                module("Páginas e estilos",
                    lesson("HTML: estrutura da página", "html", "tags", "estrutura da pagina"),
                    lesson("CSS: estilos e layout", "css", "flexbox", "grid", "estilos", "layout")),
                module("Como a web funciona",
                    lesson("HTTP, navegador e servidor", "http", "navegador", "servidor", "dns", "como a web funciona"),
                    lesson("Publicar um site", "publicar site", "hospedagem", "dominio", "deploy"))),
            branchGroup("Front-end", listOf("front-end", "frontend"),
                branch("React", listOf("react", "reactjs", "react.js"),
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
                        lesson("Contexto, hooks avançados e performance", "context", "contexto", "hooks", "performance", "avancado"))),
                branch("Vue", listOf("vue", "vue.js", "vuejs"),
                    module("Primeiros passos",
                        lesson("Criar o projeto e conhecer o Vue", "criar projeto", "vite", "introducao", "iniciante", "componente", "componentes"),
                        lesson("Reatividade e diretivas", "reatividade", "diretiva", "diretivas", "ref", "reactive")),
                    module("Prática",
                        lesson("Rotas e consumo de API no Vue", "router", "rotas", "fetch", "axios", "api"),
                        lesson("Projeto prático com Vue", "projeto", "crud", "aplicacao completa"))),
                branch("Angular", listOf("angular"),
                    module("Primeiros passos",
                        lesson("Criar o projeto e conhecer o Angular", "criar projeto", "introducao", "iniciante", "componente", "componentes"),
                        lesson("Templates e serviços", "template", "templates", "servico", "servicos", "injecao")),
                    module("Prática",
                        lesson("Rotas e consumo de API no Angular", "router", "rotas", "http", "api"),
                        lesson("Projeto prático com Angular", "projeto", "crud", "aplicacao completa")))),
            branchGroup("Back-end", listOf("back-end", "backend"),
                branch("API com Node.js e Express",
                    listOf("api rest", "node.js", "nodejs", "express", "node"),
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
                        lesson("Publicar a API (deploy)", "deploy", "publicar", "hospedar", "render", "railway"))),
                branch("Banco de dados", listOf("banco de dados", "sql", "mysql", "postgres", "mongodb"),
                    module("Fundamentos de dados",
                        lesson("Modelar tabelas e relacionamentos", "modelagem", "tabela", "tabelas", "relacionamento", "relacionamentos"),
                        lesson("Consultas SQL essenciais", "sql", "select", "consulta", "consultas", "join")),
                    module("Prática",
                        lesson("CRUD completo no banco", "crud", "inserir", "atualizar", "excluir"),
                        lesson("Banco na nuvem e backup", "nuvem", "backup", "supabase", "firebase"))))
        )),
        CoursePlan("programacao", "Programação",
            listOf("python", "javascript", "programacao", "logica de programacao",
                "algoritmos", "git", "github"),
            listOf(
            branch("Fundamentos", listOf("logica de programacao", "algoritmos", "programacao"),
                module("Lógica e algoritmos",
                    lesson("Lógica de programação", "logica", "algoritmo", "algoritmos", "fluxograma", "iniciante"),
                    lesson("Variáveis, condições e laços (conceitos)", "variavel", "variaveis", "condicional", "laco", "lacos")),
                module("Ferramentas do programador",
                    lesson("Git e GitHub", "git", "github", "commit", "repositorio"),
                    lesson("Terminal e editor de código", "terminal", "vs code", "vscode", "editor de codigo"))),
            branchGroup("Linguagens", listOf("linguagem de programacao", "linguagens"),
                branch("Python", listOf("python"),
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
                        lesson("Tópicos avançados e boas práticas", "avancado", "decorator", "decorators", "generator", "async", "testes"))),
                branch("JavaScript", listOf("javascript"),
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
                        lesson("Assíncrono: promessas e fetch", "assincrono", "promise", "promessas", "fetch", "async", "avancado"))),
                branch("Java", listOf("java"),
                    module("Primeiros passos",
                        lesson("Instalar o Java e primeiros comandos", "instalar", "jdk", "primeiros comandos", "introducao", "iniciante"),
                        lesson("Variáveis, condições e laços em Java", "variavel", "variaveis", "condicional", "laco", "lacos")),
                    module("Prática",
                        lesson("Orientação a objetos em Java", "orientacao a objetos", "classe", "classes", "objeto", "poo"),
                        lesson("Projeto prático em Java", "projeto", "aplicacao", "crud"))))
        )),
        CoursePlan("design", "Design",
            listOf("figma", "photoshop", "illustrator", "design", "ui design",
                "ux design", "identidade visual"),
            listOf(
            branch("Fundamentos do design", listOf("design", "identidade visual"),
                module("Princípios visuais",
                    lesson("Cores, tipografia e composição", "cores", "tipografia", "composicao", "teoria das cores"),
                    lesson("Identidade visual e marca", "identidade visual", "marca", "logo", "logotipo")),
                module("UI e UX",
                    lesson("UI: telas bonitas e consistentes", "ui", "ui design", "interface do usuario", "tela", "telas"),
                    lesson("UX: experiência do usuário", "ux", "ux design", "experiencia do usuario", "usabilidade", "pesquisa com usuarios"))),
            branchGroup("Ferramentas", listOf("ferramenta de design", "ferramentas de design"),
                branch("Figma", listOf("figma"),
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
                        lesson("Design system e handoff", "design system", "handoff", "dev mode", "avancado"))),
                branch("Photoshop", listOf("photoshop"),
                    module("Primeiros passos",
                        lesson("Conhecer a interface do Photoshop", "interface", "iniciante", "introducao", "comecar", "camadas"),
                        lesson("Seleção, máscara e ajustes", "selecao", "mascara", "ajustes", "retoque")),
                    module("Prática",
                        lesson("Criar uma arte completa", "arte", "banner", "social media", "thumbnail"),
                        lesson("Manipulação de imagem", "manipulacao", "montagem", "efeito", "efeitos"))),
                branch("Illustrator", listOf("illustrator"),
                    module("Primeiros passos",
                        lesson("Conhecer a interface do Illustrator", "interface", "iniciante", "introducao", "comecar", "vetor"),
                        lesson("Caneta, formas e texto", "caneta", "formas", "texto", "pen tool")),
                    module("Prática",
                        lesson("Criar um logotipo", "logo", "logotipo", "identidade visual"),
                        lesson("Ilustração vetorial completa", "ilustracao", "vetorial", "desenho"))))
        )),
        CoursePlan("desenvolvimento-mobile", "Desenvolvimento Mobile",
            listOf("kotlin", "android studio", "jetpack compose", "swift", "ios",
                "flutter", "react native", "desenvolvimento mobile"),
            listOf(
            branch("Fundamentos mobile", listOf("desenvolvimento mobile"),
                module("Como um app funciona",
                    lesson("Plataformas, lojas e publicação", "plataforma", "plataformas", "loja", "lojas", "publicacao", "android e ios"),
                    lesson("Telas, navegação e dados (conceitos)", "telas", "navegacao", "dados", "conceitos"))),
            branch("Android (Kotlin)", listOf("kotlin", "android studio", "jetpack compose", "android"),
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
                    lesson("Publicar na Play Store", "play store", "publicar", "apk", "aab", "avancado"))),
            branch("iOS (Swift)", listOf("swift", "ios", "xcode"),
                module("Primeiros passos",
                    lesson("Instalar o Xcode e criar o projeto", "instalar", "xcode", "criar projeto", "primeiro app", "introducao", "iniciante"),
                    lesson("Telas com SwiftUI", "swiftui", "tela", "telas", "layout", "layouts")),
                module("Prática",
                    lesson("Listas, navegação e dados no iOS", "lista", "listas", "navegacao", "dados"),
                    lesson("Publicar na App Store", "app store", "publicar", "avancado"))),
            branch("Flutter", listOf("flutter", "dart"),
                module("Primeiros passos",
                    lesson("Instalar o Flutter e criar o projeto", "instalar", "criar projeto", "primeiro app", "introducao", "iniciante"),
                    lesson("Widgets e telas", "widget", "widgets", "tela", "telas", "layout")),
                module("Prática",
                    lesson("Navegação e dados no Flutter", "navegacao", "dados", "api", "estado"),
                    lesson("Publicar o app Flutter", "publicar", "play store", "app store", "avancado")))
        )),
        CoursePlan("planilhas-office", "Planilhas / Office",
            listOf("excel", "planilha", "planilhas", "microsoft word", "powerpoint",
                "office", "google planilhas", "google docs", "google apresentacoes"),
            listOf(
            branchGroup("Planilhas", listOf("planilha", "planilhas"),
                branch("Excel", listOf("excel"),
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
                        lesson("Macros e VBA", "macro", "macros", "vba", "avancado", "power query", "dashboard"))),
                branch("Google Planilhas", listOf("google planilhas", "google sheets"),
                    module("Primeiros passos",
                        lesson("Conhecer o Google Planilhas", "interface", "celula", "celulas", "iniciante", "introducao", "comecar"),
                        lesson("Fórmulas no Google Planilhas", "formula", "formulas", "soma", "media", "funcao se", "procv")),
                    module("Prática",
                        lesson("Compartilhar e colaborar na planilha", "compartilhar", "colaborar", "permissao"),
                        lesson("Planilha prática completa", "planilha completa", "controle", "orcamento", "projeto")))),
            branchGroup("Documentos", listOf("documento", "documentos"),
                branch("Word", listOf("microsoft word", "word"),
                    module("Primeiros passos",
                        lesson("Conhecer a interface do Word", "interface", "iniciante", "introducao", "comecar", "documento"),
                        lesson("Formatação de texto e parágrafos", "formatacao", "paragrafo", "paragrafos", "fonte", "negrito")),
                    module("Prática",
                        lesson("Trabalho formatado nas normas", "abnt", "trabalho", "sumario", "normas"),
                        lesson("Mala direta e modelos", "mala direta", "modelo", "modelos", "curriculo")))),
            branchGroup("Apresentações", listOf("apresentacao", "apresentacoes", "slides"),
                branch("PowerPoint", listOf("powerpoint"),
                    module("Primeiros passos",
                        lesson("Conhecer a interface do PowerPoint", "interface", "iniciante", "introducao", "comecar", "slide", "slides"),
                        lesson("Temas, texto e imagens", "tema", "temas", "texto", "imagem", "imagens")),
                    module("Prática",
                        lesson("Apresentação completa e animada", "apresentacao completa", "animacao", "transicao", "projeto"))))
        ))
    )

    /**
     * Estrutura genérica para matéria sem mapa próprio, na mesma lógica
     * geral da árvore: o tema é o campo, com ramos do que vem antes
     * (fundamentos), durante (prática) e depois (avançado). Assunto
     * relacionado novo entra como ramo irmão entre eles (expansão), e
     * com IA ela sobe mais um nível: acha o assunto maior acima do tema
     * e os ramos irmãos ao lado, mesmo em matéria nova.
     */
    fun genericPlan(courseTitle: String): CoursePlan {
        val name = courseTitle.trim().ifEmpty { "Novo tema" }
        return CoursePlan(
            id = "generico-" + TutorialLogic.normalize(name).replace(Regex("[^a-z0-9]+"), "-").trim('-'),
            title = name,
            matchKeywords = listOf(TutorialLogic.normalize(name)),
            branches = listOf(
                branch("Fundamentos de $name", emptyList(),
                    module("Primeiros passos",
                        lesson("Introdução a $name", "introducao", "iniciante", "comecar", "primeiros passos", "o que e", "conhecer"),
                        lesson("Instalar e configurar", "instalar", "instalacao", "configurar", "configuracao", "setup")),
                    module("Fundamentos",
                        lesson("Conceitos essenciais", "conceito", "conceitos", "fundamento", "fundamentos", "basico", "basicos", "essencial", "essenciais"),
                        lesson("Ferramentas principais", "ferramenta", "ferramentas", "interface", "recursos"))),
                branch("Prática de $name", emptyList(),
                    module("Prática",
                        lesson("Praticar passo a passo", "pratica", "praticar", "exercicio", "passo a passo", "tutorial"),
                        lesson("Criar o primeiro projeto", "projeto", "criar", "primeiro", "montar")),
                    module("Aprofundamento",
                        lesson("Técnicas intermediárias", "intermediario", "tecnica", "tecnicas", "aprofundar"),
                        lesson("Erros comuns e soluções", "erro", "erros", "problema", "problemas", "solucao", "corrigir"))),
                branch("Avançado em $name", emptyList(),
                    module("Avançado",
                        lesson("Técnicas avançadas", "avancado", "profissional", "master", "completo"),
                        lesson("Projeto final completo", "projeto final", "final", "completo", "do zero ao")))
            )
        )
    }

    // ---------- Identidade do curso: UM assunto maior = UM curso ----------
    // O nome que a IA inventa varia ("Produção Musical com FL Studio" x
    // "Produção Musical no FL Studio") e a ferramenta não é o topo
    // ("FL Studio", "Ableton" e "Home Studio" são o mesmo curso grande);
    // a identidade é o assunto maior normalizado, não o nome exato.
    // Vídeo novo do mesmo campo completa o curso que já existe, e
    // assunto relacionado expande a árvore para cima e para os lados.

    private val subjectFiller = setOf("curso", "tutorial", "aula", "aulas", "de", "do",
        "da", "dos", "das", "com", "no", "na", "nos", "nas", "em", "para", "pra", "por",
        "e", "o", "a", "os", "as", "um", "uma", "como", "aprender", "iniciante",
        "iniciantes", "completo", "completa", "passo", "bom", "boa", "melhor", "guia")

    /** Assunto maior conhecido citado no texto (FL Studio/Ableton -> Produção Musical...). */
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
     * Chave do assunto maior: "Produção Musical com FL Studio", "FL
     * Studio" e "Ableton Live" caem na mesma chave (producao-musical);
     * "Curso de Violão" e "Violão para iniciantes" também (violao).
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

    /** Nome de ramo limpo: sem "Ramo 1 —", sem "(mais básico)". */
    fun cleanBranchTitle(raw: String): String =
        cleanModuleTitle(raw.replace(Regex("(?i)^ramo\\s*\\d*\\s*[-–—:.]?\\s*"), ""))

    /** Todos os títulos de ramo da árvore (ex.: DAWs, FL Studio, Home Studio). */
    fun branchTitles(plan: CoursePlan): List<String> {
        val out = mutableListOf<String>()
        fun walk(branch: PlannedBranch) {
            if (branch.title.isNotBlank()) out += branch.title
            branch.children.forEach { walk(it) }
        }
        plan.branches.forEach { walk(it) }
        return out
    }

    private fun sameBranchTitle(a: String, b: String): Boolean {
        val na = TutorialLogic.normalize(a); val nb = TutorialLogic.normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        return na == nb || (na.length >= 4 && nb.contains(na)) ||
            (nb.length >= 4 && na.contains(nb)) || sameLesson(a, b)
    }

    private fun cleanModules(modules: List<PlannedModule>, subject: String):
            List<PlannedModule> {
        val out = mutableListOf<PlannedModule>()
        modules.forEachIndexed { index, mod ->
            val lessons = mod.lessons
                .map { it.copy(title = cleanLessonTitle(it.title)) }
                .filter { it.title.isNotEmpty() }
                .fold(mutableListOf<PlannedLesson>()) { acc, lesson ->
                    if (acc.none { sameLesson(it.title, lesson.title) }) acc += lesson
                    acc
                }
            if (lessons.isEmpty()) return@forEachIndexed
            val name = cleanModuleTitle(mod.title).ifEmpty {
                inferModuleTitle(subject, lessons, index, modules.size)
            }
            val existing = out.firstOrNull {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(name)
            }
            if (existing == null) {
                out += PlannedModule(name, lessons)
            } else {
                val merged = existing.lessons.toMutableList()
                for (lesson in lessons)
                    if (merged.none { sameLesson(it.title, lesson.title) }) merged += lesson
                out[out.indexOf(existing)] = existing.copy(lessons = merged)
            }
        }
        return out
    }

    private fun canonicalBranch(branch: PlannedBranch, subject: String,
                                courseTitle: String): PlannedBranch? {
        var title = cleanBranchTitle(branch.title)
        // Ramo com o nome do próprio curso é o curso: desembrulha.
        if (TutorialLogic.normalize(title) == TutorialLogic.normalize(courseTitle))
            title = ""
        val modules = cleanModules(branch.modules, subject)
        val children = mergeBranchLists(emptyList(),
            branch.children.mapNotNull { canonicalBranch(it, subject, courseTitle) })
        if (modules.isEmpty() && children.isEmpty()) return null
        return PlannedBranch(
            title = title,
            keywords = (branch.keywords.map { TutorialLogic.normalize(it) } +
                listOf(TutorialLogic.normalize(title)))
                .filter { it.isNotBlank() }.distinct(),
            modules = modules,
            children = children)
    }

    /**
     * Um plano com nome/id canônicos do assunto maior e árvore limpa.
     * Ferramenta conhecida vira o curso grande dela: plano antigo
     * "FL Studio" (módulos soltos) passa a se chamar Produção Musical /
     * Home Studio, e a fusão com o mapa pronto põe os módulos dele no
     * ramo DAWs > FL Studio.
     */
    private fun canonicalPlan(plan: CoursePlan, forcedTitle: String? = null): CoursePlan {
        val subject = subjectKey(forcedTitle ?: plan.title)
        val known = knownCourses.firstOrNull { it.id == subject }
        val title = known?.title ?: forcedTitle
            ?: cleanCourseName(plan.title).ifEmpty { plan.title }
        val branches = mergeBranchLists(emptyList(),
            plan.branches.mapNotNull { canonicalBranch(it, subject, title) })
        val branchKeywords = mutableListOf<String>()
        fun collect(branch: PlannedBranch) {
            branchKeywords += branch.keywords
            branchKeywords += TutorialLogic.normalize(branch.title)
            branch.children.forEach { collect(it) }
        }
        branches.forEach { collect(it) }
        return CoursePlan(
            id = "ia-" + subject.replace(' ', '-'),
            title = title,
            matchKeywords = (plan.matchKeywords + (known?.matchKeywords ?: emptyList()) +
                listOf(TutorialLogic.normalize(plan.title), TutorialLogic.normalize(title)) +
                subject.split(' ') + branchKeywords)
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            branches = branches)
    }

    /** Une módulos de um mesmo ramo, sem duplicar aula com redação diferente. */
    private fun mergeModuleLists(base: List<PlannedModule>,
                                 incoming: List<PlannedModule>): List<PlannedModule> {
        val modules = base.map { it.copy(lessons = it.lessons.toList()) }.toMutableList()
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
            return modules.indexOfFirst { existing ->
                existing.lessons.any { a -> mod.lessons.any { b -> sameLesson(a.title, b.title) } }
            }
        }
        incoming.forEachIndexed { incomingIndex, mod ->
            val found = findModule(mod)
            if (found < 0) {
                if (modules.size >= 10) return@forEachIndexed
                val prev = incoming.take(incomingIndex)
                    .lastOrNull { findModule(it) >= 0 }?.let { findModule(it) }
                val next = incoming.drop(incomingIndex + 1)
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
        return modules
    }

    /** Caminho (índices) do ramo com esse título em qualquer nível da árvore. */
    private fun findBranchPath(branches: List<PlannedBranch>, title: String):
            List<Int>? {
        fun walk(list: List<PlannedBranch>, path: List<Int>, exact: Boolean): List<Int>? {
            list.forEachIndexed { i, branch ->
                val matches = if (exact)
                    TutorialLogic.normalize(branch.title) == TutorialLogic.normalize(title)
                else sameBranchTitle(branch.title, title)
                if (matches && branch.title.isNotBlank()) return path + i
                walk(branch.children, path + i, exact)?.let { return it }
            }
            return null
        }
        return walk(branches, emptyList(), exact = true)
            ?: walk(branches, emptyList(), exact = false)
    }

    private fun branchAtPath(branches: List<PlannedBranch>, path: List<Int>):
            PlannedBranch? {
        var list = branches; var found: PlannedBranch? = null
        for (i in path) {
            found = list.getOrNull(i) ?: return null
            list = found.children
        }
        return found
    }

    private fun updateBranchAt(branches: List<PlannedBranch>, path: List<Int>,
                               transform: (PlannedBranch) -> PlannedBranch):
            List<PlannedBranch> {
        if (path.isEmpty()) return branches
        return branches.mapIndexed { i, branch ->
            when {
                i != path.first() -> branch
                path.size == 1 -> transform(branch)
                else -> branch.copy(children =
                    updateBranchAt(branch.children, path.drop(1), transform))
            }
        }
    }

    /**
     * Onde um módulo solto (estrutura antiga, sem ramo) mora na árvore:
     * aulas em comum denunciam o módulo certo mesmo com nome igual em
     * ramos diferentes ("Primeiros passos" do FL x do Ableton).
     */
    private fun findModuleLocation(branches: List<PlannedBranch>,
                                   mod: PlannedModule): Pair<List<Int>, Int>? {
        data class Candidate(val path: List<Int>, val index: Int,
                             val overlap: Int, val exactName: Boolean)
        val candidates = mutableListOf<Candidate>()
        fun walk(list: List<PlannedBranch>, path: List<Int>) {
            list.forEachIndexed { i, branch ->
                branch.modules.forEachIndexed { mi, existing ->
                    val overlap = existing.lessons.count { a ->
                        mod.lessons.any { b -> sameLesson(a.title, b.title) }
                    }
                    val exact = TutorialLogic.normalize(existing.title) ==
                        TutorialLogic.normalize(mod.title)
                    if (overlap > 0 || exact) candidates += Candidate(path + i, mi, overlap, exact)
                }
                walk(branch.children, path + i)
            }
        }
        walk(branches, emptyList())
        val best = candidates.maxWithOrNull(
            compareBy<Candidate> { it.overlap }.thenBy { it.exactName }) ?: return null
        if (best.overlap == 0 && candidates.count { it.exactName } > 1) return null
        return best.path to best.index
    }

    /** Posição de um ramo na ordem do campo (antes/depois/ao lado). */
    private fun branchRank(title: String): Int {
        val n = TutorialLogic.normalize(title)
        return when {
            listOf("fundamento", "teoria", "primeiros passos", "home studio",
                "introducao").any { n.contains(it) } -> 1
            listOf("avancado", "mixagem", "masterizacao", "finalizacao", "profissional")
                .any { n.contains(it) } -> 5
            listOf("pratica", "producao", "repertorio", "aplicacao", "projeto")
                .any { n.contains(it) } -> 4
            else -> 3
        }
    }

    /** Módulos sem ramo entram no módulo certo da árvore, ou na raiz. */
    private fun mergeModulesIntoTree(branches: List<PlannedBranch>,
                                     modules: List<PlannedModule>): List<PlannedBranch> {
        var result = branches
        for (mod in modules) {
            val location = findModuleLocation(result, mod)
            result = if (location != null) {
                val (path, index) = location
                updateBranchAt(result, path) { branch ->
                    val merged = mergeModuleLists(listOf(branch.modules[index]), listOf(mod))
                    branch.copy(modules = branch.modules.mapIndexed { i, m ->
                        if (i == index) merged.first() else m
                    })
                }
            } else {
                val rootIdx = result.indexOfFirst { it.title.isBlank() }
                if (rootIdx >= 0) {
                    updateBranchAt(result, listOf(rootIdx)) { branch ->
                        branch.copy(modules = mergeModuleLists(branch.modules, listOf(mod)))
                    }
                } else {
                    val rank = moduleRank(mod.title)
                    val at = result.indexOfFirst { branchRank(it.title) > rank }
                        .let { if (it < 0) result.size else it }
                    result.toMutableList().apply {
                        add(at, PlannedBranch("", modules = listOf(mod)))
                    }
                }
            }
        }
        return result
    }

    /**
     * Une duas árvores do mesmo campo numa só, completa e sem lacunas:
     * ramo que só um lado tinha entra como irmão no lugar certo (antes,
     * depois ou ao lado), ramo conhecido em qualquer nível recebe o
     * conteúdo novo, e módulo solto acha o ramo dele pelas aulas. É
     * assim que o curso EXPANDE para cima e para os lados quando chega
     * assunto relacionado novo, em vez de criar curso separado.
     */
    private fun mergeBranchLists(base: List<PlannedBranch>,
                                 incoming: List<PlannedBranch>): List<PlannedBranch> {
        var result = base
        incoming.forEachIndexed { incomingIndex, branch ->
            if (branch.title.isBlank()) {
                result = mergeModulesIntoTree(result, branch.modules)
                result = mergeBranchLists(result, branch.children)
                return@forEachIndexed
            }
            val path = findBranchPath(result, branch.title)
            result = if (path != null) {
                updateBranchAt(result, path) { existing ->
                    existing.copy(
                        keywords = (existing.keywords + branch.keywords).distinct(),
                        modules = mergeModuleLists(existing.modules, branch.modules),
                        children = mergeBranchLists(existing.children, branch.children))
                }
            } else {
                if (result.size >= 12) return@forEachIndexed
                val prev = incoming.take(incomingIndex)
                    .lastOrNull { it.title.isNotBlank() &&
                        result.any { r -> sameBranchTitle(r.title, it.title) } }
                    ?.let { p -> result.indexOfFirst { sameBranchTitle(it.title, p.title) } }
                val next = incoming.drop(incomingIndex + 1)
                    .firstOrNull { it.title.isNotBlank() &&
                        result.any { r -> sameBranchTitle(r.title, it.title) } }
                    ?.let { p -> result.indexOfFirst { sameBranchTitle(it.title, p.title) } }
                val rank = branchRank(branch.title)
                val byRank = result.indexOfFirst {
                    it.title.isNotBlank() && branchRank(it.title) > rank
                }.let { if (it < 0) result.size else it }
                val at = when {
                    prev != null && next != null && next > prev -> next
                    prev != null -> maxOf(prev + 1, byRank).coerceAtMost(result.size)
                    next != null -> minOf(next, byRank)
                    else -> byRank
                }
                result.toMutableList().apply {
                    add(at.coerceIn(0, size), branch)
                }
            }
        }
        return result
    }

    private fun mergeStructures(base: CoursePlan, incoming: CoursePlan): CoursePlan =
        base.copy(
            matchKeywords = (base.matchKeywords + incoming.matchKeywords).distinct(),
            branches = mergeBranchLists(base.branches, incoming.branches))

    /** Dois planos são do mesmo campo? Mesmo assunto maior, ou um é ramo do outro. */
    private fun sameField(a: CoursePlan, b: CoursePlan): Boolean {
        if (subjectKey(a.title) == subjectKey(b.title)) return true
        fun titleIsBranch(plan: CoursePlan, other: CoursePlan): Boolean =
            branchTitles(plan).any {
                sameBranchTitle(it, other.title) ||
                    subjectKey(it) == subjectKey(other.title)
            }
        if (titleIsBranch(a, b) || titleIsBranch(b, a)) return true
        // Mesmo ramo com aulas em comum também denuncia o mesmo campo.
        val commonBranches = branchTitles(a).filter { ta ->
            branchTitles(b).any { tb -> sameBranchTitle(ta, tb) }
        }
        if (commonBranches.isEmpty()) return false
        return a.modules.flatMap { it.lessons }.any { la ->
            b.modules.flatMap { it.lessons }.any { lb -> sameLesson(la.title, lb.title) }
        }
    }

    /**
     * Migração e normalização das hierarquias guardadas: cursos do mesmo
     * campo se fundem num só, com o assunto maior no topo (a árvore mais
     * completa é a base e as outras completam as lacunas para cima e
     * para os lados), nomes limpos e, em campo conhecido, o mapa pronto
     * completa o que a IA não pôs — inclusive os ramos irmãos.
     */
    fun normalizeAiPlans(plans: List<CoursePlan>): List<CoursePlan> {
        if (plans.isEmpty()) return emptyList()
        val parent = IntArray(plans.size) { it }
        fun find(i: Int): Int = if (parent[i] == i) i else find(parent[i]).also { parent[i] = it }
        for (i in plans.indices) for (j in i + 1 until plans.size)
            if (sameField(plans[i], plans[j])) parent[find(j)] = find(i)
        val groups = plans.indices.groupBy { find(it) }.values
            .map { idx -> idx.map { plans[it] } }
        return groups.map { group ->
            val known = group.firstNotNullOfOrNull { knownSubjectOf(it.title) }
                ?: group.firstNotNullOfOrNull { plan ->
                    branchTitles(plan).firstNotNullOfOrNull { knownSubjectOf(it) }
                }
            // Base: a árvore que já contém as outras como ramo, ou a maior.
            val base = group.maxWithOrNull(compareBy<CoursePlan>(
                { plan -> group.count { other ->
                    other !== plan && branchTitles(plan).any {
                        sameBranchTitle(it, other.title)
                    } } },
                { it.branches.size },
                { p -> p.modules.sumOf { it.lessons.size } }))!!
            val finalTitle = known?.title
                ?: cleanCourseName(base.title).ifEmpty { base.title }
            // Campo conhecido: a árvore do mapa pronto é a base (assunto
            // maior e ramos irmãos no lugar certo) e o conteúdo da IA
            // entra nela, expandindo — nunca o contrário, que deixaria os
            // módulos soltos na raiz e os irmãos depois.
            var merged = if (known != null) canonicalPlan(known)
                else canonicalPlan(base, finalTitle)
            for (other in group) {
                if (known == null && other === base) continue
                merged = mergeStructures(merged, canonicalPlan(other))
            }
            merged.copy(
                id = "ia-" + subjectKey(finalTitle).replace(' ', '-'),
                title = finalTitle)
        }
    }

    /**
     * Migração automática ao abrir o app: o curso antigo da ferramenta
     * (FL Studio solto) vira ramo dentro do assunto maior (Produção
     * Musical / Home Studio > DAWs > FL Studio), os duplicados do mesmo
     * campo se fundem e cada vídeo salvo é reapontado para o lugar dele
     * na árvore, com ramo/módulo limpos. Vídeo, capítulos e concluído
     * não mudam (o progresso é por id do tutorial, que fica o mesmo).
     */
    fun migrateCourses(tutorials: List<Tutorial>,
                       aiPlans: List<CoursePlan>): Pair<List<Tutorial>, List<CoursePlan>> {
        val normalized = normalizeAiPlans(aiPlans)
        val updated = tutorials.map { t ->
            val plan = planFor(t, aiPlans)
            val isKnownOrAi = plan.id.startsWith("ia-") ||
                knownCourses.any { it.id == plan.id }
            if (!isKnownOrAi) {
                if (t.moduleTitle.isNotBlank() || t.branchTitle.isNotBlank())
                    t.copy(moduleTitle = cleanModuleTitle(t.moduleTitle),
                        branchTitle = t.branchTitle.split('>', '·')
                            .joinToString(" > ") { cleanBranchTitle(it) })
                else t
            } else {
                val (mi, li) = placement(plan, t)
                val module = plan.modules.getOrNull(mi)
                val path = plan.moduleBranchPaths.getOrNull(mi).orEmpty()
                t.copy(
                    courseId = when {
                        plan.id.startsWith("ia-") -> plan.id
                        t.courseId.startsWith("ia-") ->
                            "ia-" + subjectKey(plan.title).replace(' ', '-')
                        else -> t.courseId
                    },
                    branchTitle = path.joinToString(" > "),
                    moduleTitle = module?.title ?: cleanModuleTitle(t.moduleTitle),
                    lessonTitle = cleanLessonTitle(t.lessonTitle).ifEmpty {
                        module?.lessons?.getOrNull(li)?.title ?: t.lessonTitle
                    })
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
     * Curso de um tutorial: um curso por assunto maior. A árvore da IA
     * guardada (já fundida por campo) tem prioridade e é reusada nos
     * próximos vídeos — inclusive quando o vídeo é de um ramo dela
     * (outra DAW, outra ferramenta do mesmo campo); depois campo
     * conhecido pelo título/tema; senão a estrutura genérica.
     */
    fun planFor(t: Tutorial, aiPlans: List<CoursePlan> = emptyList()): CoursePlan {
        val normalized = normalizeAiPlans(aiPlans)
        fun planContaining(text: String): CoursePlan? = normalized.firstOrNull { plan ->
            subjectKey(plan.title) == subjectKey(text) ||
                branchTitles(plan).any {
                    sameBranchTitle(it, text) || subjectKey(it) == subjectKey(text)
                }
        }
        // Vídeo já reconhecido: o id antigo aponta para o campo, e o
        // campo aponta para o curso único já fundido na árvore maior.
        val rawById = aiPlans.firstOrNull { it.id == t.courseId && t.courseId.isNotEmpty() }
        if (rawById != null) planContaining(rawById.title)?.let { return it }
        normalized.firstOrNull { it.id == t.courseId && t.courseId.isNotEmpty() }
            ?.let { return it }
        // Mesmo campo pelo tema/título: completa o curso que já existe.
        knownSubjectOf(t.topic + " " + t.title)?.let { known ->
            normalized.firstOrNull { subjectKey(it.title) == known.id }?.let { return it }
        }
        if (t.topic.isNotBlank()) planContaining(t.topic)?.let { return it }
        if (t.branchTitle.isNotBlank()) {
            val leaf = t.branchTitle.split('>', '·').last().trim()
            planContaining(leaf)?.let { return it }
        }
        // Vídeo de um ramo da árvore guardada (ex.: outra DAW do curso).
        var branchBest: CoursePlan? = null; var branchBestScore = 0
        for (plan in normalized) {
            val score = keywordScore(textOf(t),
                branchTitles(plan).map { TutorialLogic.normalize(it) })
            if (score > branchBestScore) { branchBestScore = score; branchBest = plan }
        }
        if (branchBest != null && branchBestScore > 0) return branchBest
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
     * Lugar da aula na árvore: ramo/módulo/aula planejada de maior
     * casamento no título/tema (a ferramenta citada no título pesa para
     * o ramo dela; capítulos desempatam). Sem casamento, entra pelo
     * nível dentro do ramo da ferramenta, ou no começo, como aula extra
     * daquele módulo — nunca some da estrutura.
     */
    private fun placement(plan: CoursePlan, t: Tutorial): Pair<Int, Int> {
        val paths = plan.moduleBranchPaths
        val storedSegments = t.branchTitle.split('>', '·')
            .map { it.trim() }.filter { it.isNotEmpty() }
        fun pathMatches(mi: Int): Boolean {
            if (storedSegments.isEmpty()) return false
            val path = paths.getOrNull(mi).orEmpty()
            if (path.isEmpty()) return false
            // O caminho guardado pode ser o fim do caminho atual (a árvore cresceu).
            val tail = path.takeLast(storedSegments.size)
            return tail.size == storedSegments.size &&
                tail.zip(storedSegments).all { (a, b) -> sameBranchTitle(a, b) }
        }
        // Lugar reconhecido pela IA: vale onde ela colocou a aula, mesmo
        // depois de a árvore crescer para cima e para os lados.
        if (t.moduleTitle.isNotBlank() || t.lessonTitle.isNotBlank() ||
            storedSegments.isNotEmpty()) {
            val cleanModule = cleanModuleTitle(t.moduleTitle)
            val inBranch = plan.modules.indices.filter { pathMatches(it) }
            val searchOrder = inBranch + plan.modules.indices.filter { it !in inBranch }
            if (t.lessonTitle.isNotBlank()) {
                for (mi in searchOrder) {
                    val li = plan.modules[mi].lessons.indexOfFirst {
                        sameLesson(it.title, t.lessonTitle)
                    }
                    if (li >= 0) return mi to li
                }
            }
            val moduleCandidates = searchOrder.filter {
                cleanModule.isNotEmpty() &&
                    TutorialLogic.normalize(plan.modules[it].title) ==
                    TutorialLogic.normalize(cleanModule)
            }
            val mi = moduleCandidates.firstOrNull { it in inBranch }
                ?: moduleCandidates.singleOrNull()
                ?: moduleCandidates.firstOrNull()
            if (mi != null && t.courseId.isNotBlank() && t.lessonTitle.isNotBlank())
                return mi to plan.modules[mi].lessons.size
        }
        val titleText = textOf(t)
        val chapterText = TutorialLogic.normalize(t.chapters.joinToString(" ") { it.title })
        var bestModule = -1; var bestLesson = -1; var bestScore = 0
        plan.modules.forEachIndexed { mi, mod ->
            // A ferramenta/ramo citado no título puxa a aula para o ramo dele.
            val branchScore = keywordScore(titleText,
                plan.moduleBranchKeywords.getOrNull(mi).orEmpty()) * 2
            mod.lessons.forEachIndexed { li, planned ->
                val lessonScore = keywordScore(titleText, planned.keywords) * 3 +
                    keywordScore(chapterText, planned.keywords)
                // Bônus de ramo só desempata entre aulas que casaram:
                // sozinho, ele não transforma qualquer aula do ramo em lugar.
                val score = if (lessonScore > 0) lessonScore + branchScore else 0
                if (score > bestScore) { bestScore = score; bestModule = mi; bestLesson = li }
            }
        }
        if (bestModule >= 0 && bestScore > 0) return bestModule to bestLesson
        // Sem casamento de aula: nível dentro do ramo citado, se houver.
        val branchModules = plan.modules.indices.filter { mi ->
            pathMatches(mi) || keywordScore(titleText,
                plan.moduleBranchKeywords.getOrNull(mi).orEmpty()) > 0
        }
        val pool = branchModules.ifEmpty { plan.modules.indices.toList() }
        val levelModule = when {
            listOf("avancado", "profissional", "master").any { titleText.contains(it) } ->
                pool.last()
            listOf("intermediario").any { titleText.contains(it) } ->
                pool[pool.size / 2]
            else -> pool.first()
        }
        // Aula extra: depois das aulas planejadas daquele módulo.
        return levelModule to plan.modules[levelModule].lessons.size
    }

    /**
     * Assunto relacionado que o vídeo traz e a árvore ainda não tem
     * (ex.: "Sound design com Serum" no ramo do FL Studio). Null quando
     * o título/tema não diz um assunto novo de verdade.
     */
    private fun expansionSubtopic(plan: CoursePlan, t: Tutorial): String? {
        val generic = setOf("minha", "meu", "sua", "seu", "musica", "video", "novo",
            "nova", "esse", "essa", "isso", "parte", "episodio", "ep", "fazer",
            "criar", "usar", "usando", "tutorial", "aula", "curso", "iniciante",
            "avancado", "profissional", "completo", "basico", "primeiros", "passos")
        val courseWords = (significantStems(plan.title) +
            plan.matchKeywords.flatMap { significantStems(it) } +
            branchTitles(plan).flatMap { significantStems(it) }).toSet()
        val source = if (t.topic.isNotBlank() &&
            significantStems(t.topic).any { it !in courseWords }) t.topic else t.title
        val words = TutorialLogic.normalize(source)
            .substringBefore("(").substringBefore("|")
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length > 2 && it !in subjectFiller && it !in generic &&
                stem(it) !in courseWords }
            .distinct().take(4)
        if (words.isEmpty()) return null
        val covered = (branchTitles(plan) + plan.modules.flatMap { mod ->
            listOf(mod.title) + mod.lessons.map { it.title }
        }).flatMap { significantStems(it) }.toSet()
        if (words.all { stem(it) in covered }) return null
        return words.joinToString(" ").replaceFirstChar { it.uppercase() }
    }

    /**
     * Expansão pelas regras, em qualquer matéria: vídeo salvo com assunto
     * relacionado que a árvore não tinha ganha o lugar dele no ramo certo
     * (módulo novo dentro do ramo da ferramenta, ou ramo irmão novo no
     * campo genérico), com as aulas que faltam ao redor dele — a árvore
     * cresce completa, sem lacuna e sem virar curso separado.
     */
    private fun expandPlanForExtras(plan: CoursePlan,
                                    saved: List<Tutorial>): CoursePlan {
        var expanded = plan
        for (t in saved) {
            val (mi, li) = placement(expanded, t)
            if (li < expanded.modules[mi].lessons.size) {
                // Já tem lugar, mas o tema traz assunto relacionado novo
                // (ex.: "violão fingerstyle" no curso de violão): expande
                // como ramo/módulo irmão em vez de esconder numa aula
                // genérica de iniciante.
                val topicStems = significantStems(t.topic)
                val planStems = significantStems(expanded.title)
                if (!(topicStems.containsAll(planStems) &&
                        topicStems.size > planStems.size)) continue
            }
            val subtopic = expansionSubtopic(expanded, t) ?: continue
            val lessonTitle = cleanLessonTitle(t.lessonTitle).ifEmpty { t.title }
            val keywords = TutorialLogic.normalize(subtopic)
                .split(Regex("[^a-z0-9]+")).filter { it.length > 2 }
            val expansionLessons = listOf(
                PlannedLesson("Fundamentos de ${subtopic.lowercase()}", emptyList()),
                PlannedLesson(lessonTitle, keywords),
                PlannedLesson("Prática de ${subtopic.lowercase()}", emptyList()))
            val parentPath = expanded.moduleBranchPaths.getOrNull(mi).orEmpty()
            expanded = if (parentPath.isNotEmpty() &&
                !expanded.id.startsWith("generico-")) {
                // Dentro do ramo da ferramenta: módulo novo antes do
                // módulo de finalização/avançado daquele ramo.
                val path = findBranchPath(expanded.branches, parentPath.last())
                if (path == null) expanded else expanded.copy(
                    branches = updateBranchAt(expanded.branches, path) { branch ->
                        val existingIdx = branch.modules.indexOfFirst {
                            TutorialLogic.normalize(it.title) ==
                                TutorialLogic.normalize(subtopic)
                        }
                        if (existingIdx >= 0) {
                            val lessons = branch.modules[existingIdx].lessons.toMutableList()
                            if (lessons.none { sameLesson(it.title, lessonTitle) }) {
                                val at = (lessons.size - 1).coerceAtLeast(0)
                                lessons.add(at, PlannedLesson(lessonTitle,
                                    AiLogic.lessonKeywords(lessonTitle)))
                            }
                            branch.copy(modules = branch.modules.mapIndexed { i, m ->
                                if (i == existingIdx) m.copy(lessons = lessons) else m
                            })
                        } else {
                            val modules = branch.modules.toMutableList()
                            val text = textOf(t)
                            val at = when {
                                listOf("avancado", "profissional", "master")
                                    .any { text.contains(it) } ->
                                    if (modules.isNotEmpty() &&
                                        moduleRank(modules.last().title) >= 5)
                                        modules.lastIndex else modules.size
                                listOf("iniciante", "basico", "primeiros passos")
                                    .any { text.contains(it) } -> minOf(1, modules.size)
                                modules.size >= 3 -> modules.lastIndex
                                else -> modules.size
                            }
                            modules.add(at, PlannedModule(subtopic, expansionLessons))
                            branch.copy(modules = modules)
                        }
                    })
            } else {
                // Campo genérico: ramo irmão novo, antes do ramo avançado.
                val existingPath = findBranchPath(expanded.branches, subtopic)
                if (existingPath != null) {
                    expanded.copy(branches =
                        updateBranchAt(expanded.branches, existingPath) { branch ->
                            branch.copy(modules = mergeModuleLists(branch.modules,
                                listOf(PlannedModule(subtopic, expansionLessons))))
                        })
                } else {
                    val branches = expanded.branches.toMutableList()
                    val at = branches.indexOfFirst { branchRank(it.title) >= 5 }
                        .let { if (it < 0) branches.size else it }
                    branches.add(at, PlannedBranch(subtopic, keywords,
                        modules = listOf(PlannedModule(
                            "Fundamentos e prática", expansionLessons))))
                    expanded.copy(branches = branches)
                }
            }
        }
        return expanded
    }

    /**
     * Monta os cursos a partir dos tutoriais salvos: UM curso por assunto
     * maior, com a árvore inteira (ramos irmãos inclusive) mesmo com um
     * vídeo só. Vídeo novo do mesmo campo entra no ramo certo e, se
     * trouxer assunto relacionado novo, expande a árvore preenchendo as
     * lacunas. Numeração das aulas é dentro de cada ramo; ordem é a do
     * conteúdo, não a de salvar.
     */
    fun buildCourses(tutorials: List<Tutorial>,
                     aiPlans: List<CoursePlan> = emptyList()): List<CourseView> {
        val normalized = normalizeAiPlans(aiPlans)
        val bySubject = linkedMapOf<String,
            Pair<MutableList<CoursePlan>, MutableList<Tutorial>>>()
        for (t in tutorials) {
            val plan = planFor(t, aiPlans)
            // Tema genérico relacionado (ex.: "violão fingerstyle") entra
            // no curso do tema maior já existente ("violão"), como ramo
            // irmão — não vira curso separado.
            val existingKey = bySubject.entries.firstOrNull { (_, group) ->
                group.first.any { other ->
                    val a = subjectKey(plan.title).split(' ').toSet()
                    val b = subjectKey(other.title).split(' ').toSet()
                    a.isNotEmpty() && b.isNotEmpty() &&
                        (a.containsAll(b) || b.containsAll(a))
                }
            }?.key
            val group = bySubject.getOrPut(existingKey ?: subjectKey(plan.title)) {
                mutableListOf<CoursePlan>() to mutableListOf()
            }
            if (group.first.none { it.id == plan.id }) group.first += plan
            group.second += t
        }
        return bySubject.values.map { (plans, saved) ->
            val base = when {
                plans.size == 1 -> plans.first()
                // Vários planos genéricos relacionados: o tema maior
                // (título mais curto) é a base; o resto expande como ramo.
                plans.none { it.id.startsWith("ia-") } &&
                    plans.none { known -> knownCourses.any { it.id == known.id } } ->
                    plans.minByOrNull { subjectKey(it.title).split(' ').size }!!
                else -> normalizeAiPlans(plans).first()
            }
            // Árvore da IA do mesmo campo completa o curso, mesmo se algum
            // vídeo caiu no mapa pronto/genérico (ela já vem fundida com o
            // mapa pronto e com os planos guardados do campo).
            val aiPlan = normalized.firstOrNull { sameField(it, base) }
            val complete = aiPlan ?: base
            val plan = expandPlanForExtras(complete, saved)
            // (módulo, aula planejada) -> tutoriais salvos naquele lugar.
            val placed = mutableMapOf<Pair<Int, Int>, MutableList<Tutorial>>()
            for (t in saved) placed.getOrPut(placement(plan, t)) { mutableListOf() } += t
            var moduleIndex = 0
            val numberByBranch = mutableMapOf<String, Int>()
            fun moduleView(mod: PlannedModule, path: List<String>): CourseModuleView {
                val mi = moduleIndex++
                val branchTitle = path.joinToString(" · ")
                val context = path.lastOrNull() ?: plan.title
                fun nextNumber(): Int {
                    val key = path.joinToString(">")
                    val n = (numberByBranch[key] ?: 0) + 1
                    numberByBranch[key] = n
                    return n
                }
                val lessons = mutableListOf<CourseLesson>()
                mod.lessons.forEachIndexed { li, planned ->
                    val here = placed[mi to li].orEmpty()
                    if (here.isEmpty()) {
                        lessons += CourseLesson(nextNumber(), mod.title, planned.title, null,
                            lessonSearchQuery(context, planned.title), branchTitle)
                    } else {
                        // Mais de um vídeo no mesmo lugar: todos viram aula, na ordem.
                        for (t in here) lessons += CourseLesson(nextNumber(), mod.title,
                            t.title, t, lessonSearchQuery(context, planned.title), branchTitle)
                    }
                }
                // Aulas extras (sem lugar planejado) fecham o módulo.
                for (t in placed[mi to mod.lessons.size].orEmpty())
                    lessons += CourseLesson(nextNumber(), mod.title, t.title, t,
                        lessonSearchQuery(context, t.title), branchTitle)
                return CourseModuleView(mod.title, lessons, branchTitle)
            }
            fun branchView(branch: PlannedBranch, path: List<String>): CourseBranchView {
                val here = if (branch.title.isBlank()) path else path + branch.title
                // Mesma ordem de CoursePlan.modules: módulos, depois filhos.
                val modules = branch.modules.map { moduleView(it, here) }
                val children = branch.children.map { branchView(it, here) }
                return CourseBranchView(branch.title, children, modules)
            }
            CourseView(plan.id, plan.title,
                plan.branches.map { branchView(it, emptyList()) },
                savedCount = saved.size,
                plannedCount = plan.modules.sumOf { it.lessons.size })
        }.sortedWith(compareByDescending<CourseView> { it.savedCount }.thenBy { it.title })
    }

    /**
     * Pesquisa de aula ainda sem vídeo: pelo NOME DA AULA, com o ramo de
     * contexto no fim ("Ajustando o BPM FL Studio") — nunca só pelo nome
     * do curso grande, que traz qualquer vídeo do campo.
     */
    fun lessonSearchQuery(courseTitle: String, lessonTitle: String): String {
        val lesson = cleanLessonTitle(lessonTitle).ifEmpty { lessonTitle.trim() }
        val lessonWords = TutorialLogic.normalize(lesson)
            .split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        val context = courseTitle.trim().split(Regex("\\s+"))
            .filter { TutorialLogic.normalize(it) !in lessonWords }
        return (listOf(lesson) + context).joinToString(" ").trim()
    }

    /**
     * Onde uma aula salva está na árvore:
     * "Produção Musical / Home Studio · DAWs · FL Studio · Ritmo e batida · Aula 03".
     */
    fun placementLabel(tutorials: List<Tutorial>, tutorial: Tutorial,
                       aiPlans: List<CoursePlan> = emptyList()): String? {
        for (course in buildCourses(tutorials, aiPlans)) {
            for (mod in course.modules) {
                for (lesson in mod.lessons) {
                    if (lesson.tutorial?.id == tutorial.id) {
                        val head = if (lesson.branchTitle.isNotBlank())
                            "${course.title} · ${lesson.branchTitle}"
                        else "Curso ${course.title}"
                        return "$head · ${mod.title} · Aula %02d".format(lesson.number)
                    }
                }
            }
        }
        return null
    }

    /**
     * Junta a árvore que a IA gerou agora com a do curso que já existe do
     * mesmo campo: um curso só, completo. Ramos/módulos/aulas novos de
     * assunto relacionado entram no lugar certo — acima, antes, depois
     * ou ao lado — preenchendo lacunas. Nome variante ou ferramenta
     * irmã não cria curso novo.
     */
    fun mergeAiPlan(existing: CoursePlan?, incoming: CoursePlan): CoursePlan {
        if (existing == null) return normalizeAiPlans(listOf(incoming)).first()
        val normalized = normalizeAiPlans(listOf(existing, incoming))
        if (normalized.size == 1) return normalized.first()
        // O curso existente foi escolhido para este vídeo: é o mesmo
        // campo, mesmo se os nomes não denunciam. Funde forçado, com o
        // título de quem já contém o outro como ramo (o assunto maior).
        val incomingContainsExisting = branchTitles(incoming).any {
            sameBranchTitle(it, existing.title)
        }
        val finalTitle = if (incomingContainsExisting) incoming.title else existing.title
        val merged = mergeStructures(
            canonicalPlan(existing, finalTitle), canonicalPlan(incoming))
        return merged.copy(
            id = "ia-" + subjectKey(finalTitle).replace(' ', '-'),
            title = finalTitle)
    }

    /** Capítulo genérico de vídeo recém-salvo ("Início"), que a IA substitui. */
    fun hasGenericChapters(t: Tutorial): Boolean =
        t.chapters.isEmpty() || (t.chapters.size == 1 &&
            TutorialLogic.normalize(t.chapters[0].title) == "inicio")

    /** Aula concluída = todos os capítulos marcados (progresso já existente). */
    fun lessonDone(t: Tutorial, done: Set<String>): Boolean =
        t.chapters.isNotEmpty() && t.chapters.indices.all { "${t.id}:$it" in done }
}

/** O que a IA reconheceu de um vídeo: tópicos + lugar dele na árvore do campo. */
data class AiRecognition(
    val courseTitle: String,
    val moduleTitle: String,
    val lessonTitle: String,
    val plan: CoursePlan,
    val chapters: List<TutorialChapter>,
    /** Caminho de ramos, ex.: "DAWs > FL Studio" (vazio = direto no curso). */
    val branchTitle: String = ""
)

/**
 * IA reconhece e faz os tópicos (chave do próprio Fernando, uma por vez).
 * Um único pedido gera: os TÓPICOS do vídeo (capítulos com tempo estimado,
 * passos e comandos) e a ÁRVORE completa do campo — assunto maior acima
 * da ferramenta, ramos irmãos ao lado, o que vem antes e depois — com o
 * lugar desta aula nela. Vale para qualquer vídeo, qualquer assunto,
 * qualquer matéria, inclusive matéria nova sem mapa pronto: produção
 * musical/FL Studio é só um exemplo da lógica geral.
 * A árvore gerada fica guardada no aparelho e é reusada/expandida nos
 * próximos vídeos do campo. Sem chave, nada disso roda: valem as regras.
 */
object AiLogic {
    fun buildPrompt(t: Tutorial, description: String = "",
                    existingPlan: CoursePlan? = null,
                    transcript: String = ""): String = buildString {
        append("Você organiza tutoriais em vídeo em cursos, em qualquer assunto. ")
        append("Analise este vídeo:\n")
        append("Título: ${t.title}\n")
        if (t.topic.isNotBlank()) append("Tema pesquisado: ${t.topic}\n")
        if (description.isNotBlank())
            append("Descrição do vídeo:\n${description.take(3000)}\n")
        if (!CourseLogic.hasGenericChapters(t)) {
            append("Capítulos já conhecidos:\n")
            for (c in t.chapters)
                append("${TutorialLogic.formatTime(c.startSeconds)} ${c.title}\n")
        }
        if (transcript.isNotBlank()) {
            append("\nTRANSCRIÇÃO da legenda pública do vídeo, com tempos exatos ")
            append("de início-fim de cada trecho. É a sua fonte principal: monte ")
            append("os tópicos pelo que é realmente dito/feito, com os tempos ")
            append("exatos da transcrição, e marque a enrolação/propaganda com o ")
            append("início e o fim exatos do trecho:\n")
            append(transcript).append("\n")
        } else {
            append("\nSem legenda pública acessível deste vídeo: estime os tempos ")
            append("pelo título, descrição e capítulos, sem inventar precisão.\n")
        }
        append("\nLÓGICA GERAL, para qualquer vídeo, qualquer assunto, qualquer ")
        append("matéria — inclusive matéria nova, sem mapa pronto: você sempre ")
        append("identifica o ASSUNTO MAIOR acima do tema do vídeo. Uma ferramenta, ")
        append("programa, instrumento, técnica ou subtema quase nunca é o topo: ")
        append("acima dele existe o campo maior, ao lado existem os assuntos ")
        append("irmãos, antes existem os fundamentos/pré-requisitos e depois ")
        append("existem os próximos passos. Posicione o vídeo na árvore completa ")
        append("desse campo, criando os níveis maiores e os ramos irmãos que ")
        append("faltam, sem lacunas. Exemplo da lógica (produção musical é só um ")
        append("exemplo, não o limite): um vídeo de FL Studio não vira curso ")
        append("\"FL Studio\"; o curso é Produção Musical / Home Studio, com ramos ")
        append("Home Studio, DAWs (FL Studio, Ableton Live, Reaper e outras ao ")
        append("lado), Teoria musical e Mixagem e masterização, e o vídeo fica ")
        append("em DAWs > FL Studio, no módulo certo. Aplique o mesmo raciocínio ")
        append("a qualquer campo: linguagem dentro de Programação, ferramenta de ")
        append("desenho dentro de Design, instrumento dentro de Música, e assim ")
        append("por diante, mesmo que você nunca tenha visto a matéria.\n")
        if (existingPlan != null) {
            append("\nEste curso já existe no aparelho e é UM curso só deste campo. ")
            append("Em CURSO, responda exatamente \"${existingPlan.title}\" — não invente ")
            append("nome variante nem crie outro curso do mesmo campo. Reuse esta ")
            append("árvore; se este vídeo traz assunto relacionado que ainda não está ")
            append("nela, EXPANDA a árvore: acrescente os ramos/módulos/aulas que ")
            append("faltam acima, antes, depois ou ao lado, na ordem de aprendizado, ")
            append("preenchendo as lacunas para o curso ficar completo:\n")
            append("Curso: ${existingPlan.title}\n")
            existingPlan.modules.forEachIndexed { mi, m ->
                val path = existingPlan.moduleBranchPaths.getOrNull(mi).orEmpty()
                val prefix = (path + m.title).joinToString(" > ")
                append("- $prefix: ${m.lessons.joinToString("; ") { it.title }}\n")
            }
        }
        append("\nResponda SOMENTE neste formato exato, em português, sem texto fora dele:\n")
        append("CURSO: nome curto do assunto maior (o campo, não a ferramenta)\n")
        append("RAMO: caminho de ramos até o tema do vídeo, separado por > ")
        append("(ex.: DAWs > FL Studio); deixe vazio só se o vídeo for do campo inteiro\n")
        append("MODULO: assunto do módulo deste vídeo (sem escrever \"Módulo 1\")\n")
        append("AULA: nome curto desta aula\n")
        append("ESTRUTURA:\n")
        append("- Ramo anterior > Módulo: Aula um; Aula dois\n")
        append("- Ramo do vídeo > Sub-ramo > Primeiros passos: Aula três; Aula quatro\n")
        append("- Ramo do vídeo > Sub-ramo > Assunto seguinte: Aula cinco; Aula seis\n")
        append("- Ramo irmão > Módulo: Aula sete; Aula oito\n")
        append("- Ramo posterior > Módulo: Aula nove; Aula dez\n")
        append("TOPICOS:\n")
        append("00:00-01:20 Pular: propaganda/intro | Trecho de enrolação, pule para o próximo tópico\n")
        append("01:20 Título do tópico | Passo concreto um; Passo concreto dois \$ comando (se houver)\n")
        append("04:30 Próximo tópico | Passo concreto um; Passo concreto dois\n")
        append("\nRegras da estrutura: árvore completa do campo, sem lacunas, com ")
        append("o que vem antes (fundamentos), os ramos irmãos ao lado e o que vem ")
        append("depois (próximos passos/avançado); 6 a 14 linhas de estrutura, ")
        append("2 a 4 aulas por módulo; cada linha é o caminho ramo > sub-ramo > ")
        append("módulo; nome de ramo/módulo é o assunto (\"Ritmo e batida\"), nunca ")
        append("\"Módulo 1\"/\"Módulo 2\"; a aula deste vídeo tem que estar na ")
        append("estrutura, no ramo e módulo certos. Se o campo for pequeno e não ")
        append("tiver ramo acima, use ramos de fundamentos, prática e avançado. ")
        append("\nRegras dos tópicos — DETALHADOS, mostrando o passo a passo do ")
        append("assunto: 4 a 10 capítulos do vídeo, tempos crescentes (exatos da ")
        append("transcrição quando houver; senão estimados pelo conteúdo, ou os ")
        append("da descrição/capítulos se houver), cada um com ")
        append("3 a 6 passos CONCRETOS e detalhados do que fazer naquela parte: a ")
        append("ação exata, onde clicar/abrir, o que digitar ou configurar, o valor ")
        append("ou ajuste usado e o resultado esperado. Nada de título genérico nem ")
        append("passo vago como \"assista\", \"entenda\" ou \"configure\" sem dizer ")
        append("como; comandos, códigos, atalhos e valores vêm depois de \$ quando ")
        append("houver, um por passo. Separe os passos com ; e não use ; dentro do ")
        append("passo. ")
        append("\nENROLAÇÃO/MARKETING: reconheça as partes de enrolação do vídeo — ")
        append("intro enrolada, vinheta, propaganda, patrocínio/anúncio, \"se ")
        append("inscreva\", \"deixe o like\", divulgação de curso/produto do canal, ")
        append("despedida enrolada — e marque cada uma como capítulo próprio no ")
        append("formato \"MM:SS-MM:SS Pular: propaganda/intro\" (ou \"Pular: ")
        append("patrocínio\", \"Pular: se inscreva\"), com o início e o fim do ")
        append("trecho e um passo curto dizendo para pular até o próximo tópico. ")
        append("O capítulo seguinte começa onde o conteúdo de verdade volta. ")
        append("Com transcrição, use os tempos exatos dela para início e fim da ")
        append("enrolação; sem transcrição, estime pelo título, descrição e ")
        append("capítulos do vídeo, e se a descrição tiver os tempos, use ela. ")
        append("Não marque conteúdo de verdade como pular, mesmo se o assunto ")
        append("for marketing.")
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

    /** Id pelo assunto maior normalizado: nome variante/ferramenta cai no mesmo curso. */
    fun courseIdFor(courseTitle: String): String =
        "ia-" + CourseLogic.subjectKey(courseTitle)
            .replace(' ', '-').ifEmpty { "curso" }

    /** Caminho de ramos "DAWs > FL Studio" em segmentos limpos. */
    private fun parseBranchPath(raw: String): List<String> =
        raw.split('>', '›', '»')
            .map { CourseLogic.cleanBranchTitle(it.trim().trim('*', '`', ' ')) }
            .filter { it.isNotEmpty() }

    /** Insere um módulo no caminho de ramos da árvore que está sendo montada. */
    private fun insertModule(branches: List<PlannedBranch>, path: List<String>,
                             module: PlannedModule): List<PlannedBranch> {
        if (path.isEmpty()) {
            val rootIdx = branches.indexOfFirst { it.title.isBlank() }
            return if (rootIdx >= 0) branches.mapIndexed { i, branch ->
                if (i == rootIdx) branch.copy(modules = branch.modules + module)
                else branch
            } else branches + PlannedBranch("", modules = listOf(module))
        }
        val head = path.first()
        val idx = branches.indexOfFirst {
            TutorialLogic.normalize(it.title) == TutorialLogic.normalize(head)
        }
        return if (idx >= 0) branches.mapIndexed { i, branch ->
            if (i != idx) branch else if (path.size == 1)
                branch.copy(modules = branch.modules + module)
            else branch.copy(children = insertModule(branch.children, path.drop(1), module))
        } else branches + PlannedBranch(
            title = head,
            keywords = listOf(TutorialLogic.normalize(head)),
            modules = if (path.size == 1) listOf(module) else emptyList(),
            children = if (path.size == 1) emptyList()
                else insertModule(emptyList(), path.drop(1), module))
    }

    /**
     * Lê a resposta da IA tolerando markdown, acentos e texto extra:
     * só aproveita as linhas do formato. A estrutura pode vir em árvore
     * ("- DAWs > FL Studio > Ritmo e batida: aulas") ou no formato antigo
     * ("- Ritmo e batida: aulas", módulos direto no curso).
     * Null = não veio nada utilizável (sem curso ou sem tópicos), e a
     * tela avisa sem apagar o que existe.
     */
    fun parseRecognition(text: String): AiRecognition? {
        var course = ""; var branch = ""; var module = ""; var lesson = ""
        var branches = listOf<PlannedBranch>()
        var structureLines = 0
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
            val branchValue = fieldValue(line, "ramo", "ramos", "caminho")
            if (branchValue != null) { branch = branchValue; continue }
            val moduleValue = fieldValue(line, "modulo")
            if (moduleValue != null) { module = moduleValue; continue }
            val lessonValue = fieldValue(line, "aula")
            if (lessonValue != null) { lesson = lessonValue; continue }
            if (section == "estrutura" && line.contains(':')) {
                // Último segmento do caminho é o módulo; os anteriores, ramos.
                // Nome de módulo é o assunto; "Módulo 1 (mais básico)" é limpo
                // e o nome real é inferido das aulas na normalização.
                val segments = parseBranchPath(
                    line.substringBefore(':').trim().trim('*', '`', ' '))
                val modTitle = CourseLogic.cleanModuleTitle(segments.lastOrNull() ?: "")
                val path = segments.dropLast(1)
                val lessons = line.substringAfter(':').split(';', ',')
                    .map { CourseLogic.cleanLessonTitle(it.trim().trim('*', '`', '.', ' ')) }
                    .filter { it.length >= 2 }.distinct().take(8)
                if (lessons.isNotEmpty() && structureLines < 20) {
                    structureLines++
                    branches = insertModule(branches, path, PlannedModule(modTitle,
                        lessons.map { PlannedLesson(it, lessonKeywords(it)) }))
                }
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
        val branchPath = parseBranchPath(branch)
        // A aula deste vídeo tem que existir na árvore guardada, no ramo dela.
        val rawPlan = CoursePlan(
            id = courseIdFor(course),
            title = course,
            matchKeywords = listOf(TutorialLogic.normalize(course)),
            branches = branches)
        val lessonModuleIdx = rawPlan.modules.indexOfFirst { mod ->
            mod.lessons.any {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(lesson)
            }
        }
        val withLesson = if (lessonModuleIdx >= 0) rawPlan else rawPlan.copy(
            branches = insertModule(branches, branchPath, PlannedModule(
                module.ifEmpty { "Primeiros passos" },
                listOf(PlannedLesson(lesson, lessonKeywords(lesson))))))
        // Nome/id canônicos do assunto maior e árvore limpa; em campo
        // conhecido, o mapa pronto completa ramos irmãos e lacunas.
        val plan = CourseLogic.normalizeAiPlans(listOf(withLesson)).first()
        val finalIdx = plan.modules.indexOfFirst { mod ->
            mod.lessons.any {
                TutorialLogic.normalize(it.title) == TutorialLogic.normalize(lesson)
            }
        }
        val finalModule = plan.modules.getOrNull(finalIdx)?.title
            ?: module.ifEmpty { plan.modules.firstOrNull()?.title ?: "Primeiros passos" }
        val finalBranch = plan.moduleBranchPaths.getOrNull(finalIdx)
            ?.joinToString(" > ") ?: branchPath.joinToString(" > ")
        return AiRecognition(plan.title, finalModule, lesson, plan, chapters, finalBranch)
    }
}
