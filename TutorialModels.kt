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

    // Normalizar era chamado milhares de vezes ao montar a árvore (211+
    // aulas) e compilava regex a cada vez: travava o aparelho. Agora é
    // mapa de acentos + cache LRU, sem regex nem Normalizer no caminho quente.
    private val normalizeCache = object : LinkedHashMap<String, String>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) =
            size > 4000
    }
    private val accentMap = mapOf(
        'à' to "a", 'á' to "a", 'â' to "a", 'ã' to "a", 'ä' to "a", 'å' to "a",
        'è' to "e", 'é' to "e", 'ê' to "e", 'ë' to "e",
        'ì' to "i", 'í' to "i", 'î' to "i", 'ï' to "i",
        'ò' to "o", 'ó' to "o", 'ô' to "o", 'õ' to "o", 'ö' to "o",
        'ù' to "u", 'ú' to "u", 'û' to "u", 'ü' to "u",
        'ç' to "c", 'ñ' to "n", 'ý' to "y", 'ÿ' to "y", 'æ' to "ae", 'œ' to "oe")

    fun normalize(s: String): String {
        synchronized(normalizeCache) { normalizeCache[s]?.let { return it } }
        val out = buildString(s.length) {
            for (raw in s) {
                val c = raw.lowercaseChar()
                val mapped = accentMap[c]
                when {
                    mapped != null -> append(mapped)
                    c.code in 0x300..0x36f -> Unit // marca combinante solta
                    else -> append(c)
                }
            }
        }
        synchronized(normalizeCache) { normalizeCache[s] = out }
        return out
    }

    /** Palavras [a-z0-9] de um texto já normalizado, sem regex. */
    fun wordsOf(normalized: String): List<String> {
        val out = mutableListOf<String>(); var start = -1
        for (i in normalized.indices) {
            val c = normalized[i]
            val word = c in 'a'..'z' || c in '0'..'9'
            if (word && start < 0) start = i
            if (!word && start >= 0) { out += normalized.substring(start, i); start = -1 }
        }
        if (start >= 0) out += normalized.substring(start)
        return out
    }

    /** Frase como palavra inteira no texto normalizado, sem compilar regex. */
    fun containsPhrase(normalizedText: String, normalizedPhrase: String): Boolean {
        if (normalizedPhrase.isEmpty()) return false
        var from = 0
        while (true) {
            val idx = normalizedText.indexOf(normalizedPhrase, from)
            if (idx < 0) return false
            val beforeOk = idx == 0 || normalizedText[idx - 1] !in 'a'..'z' &&
                normalizedText[idx - 1] !in '0'..'9'
            val end = idx + normalizedPhrase.length
            val afterOk = end >= normalizedText.length ||
                normalizedText[end] !in 'a'..'z' && normalizedText[end] !in '0'..'9'
            if (beforeOk && afterOk) return true
            from = idx + 1
        }
    }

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
 * aprendizado. FL Studio não é o topo: acima dele estão Música,
 * o ramo Produção Musical e, dentro dele, o ramo DAWs, com as outras DAWs ao lado.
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
    /** Módulos deste ramo e dos filhos, na ordem da árvore (calculado uma vez). */
    val allModules: List<PlannedModule> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        modules + children.flatMap { it.allModules }
    }
}

data class CoursePlan(
    val id: String,
    val title: String,
    val matchKeywords: List<String>,
    val branches: List<PlannedBranch>
) {
    // Acessores da árvore são preguiçosos e guardados: antes cada acesso
    // a modules/paths/keywords remontava a árvore inteira (211+ aulas),
    // e o placement acessava isso dentro de laços — travada na certa.
    /** Todos os módulos da árvore, na ordem (ramo a ramo, básico -> avançado). */
    val modules: List<PlannedModule> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        branches.flatMap { it.allModules }
    }

    /** Caminhos de ramo de cada módulo, na mesma ordem de [modules]. */
    val moduleBranchPaths: List<List<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val out = mutableListOf<List<String>>()
        fun walk(branch: PlannedBranch, path: List<String>) {
            val here = if (branch.title.isBlank()) path else path + branch.title
            repeat(branch.modules.size) { out += here }
            branch.children.forEach { walk(it, here) }
        }
        branches.forEach { walk(it, emptyList()) }
        out
    }

    /** Palavras-chave dos ramos de cada módulo, na mesma ordem de [modules]. */
    val moduleBranchKeywords: List<List<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val out = mutableListOf<List<String>>()
        fun walk(branch: PlannedBranch, keywords: List<String>) {
            val here = keywords + branch.keywords +
                listOf(TutorialLogic.normalize(branch.title)).filter { it.isNotBlank() }
            repeat(branch.modules.size) { out += here.distinct() }
            branch.children.forEach { walk(it, here) }
        }
        branches.forEach { walk(it, emptyList()) }
        out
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
    val allModules: List<CourseModuleView> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        modules + branches.flatMap { it.allModules }
    }
}
data class CourseView(
    val id: String,
    val title: String,
    val branches: List<CourseBranchView>,
    val savedCount: Int,
    val plannedCount: Int
) {
    /** Todos os módulos da árvore, na ordem (calculado uma vez). */
    val modules: List<CourseModuleView> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        branches.flatMap { it.allModules }
    }
}

object CourseLogic {
    private fun lesson(title: String, vararg keywords: String) =
        PlannedLesson(title, keywords.toList())
    private fun module(title: String, vararg lessons: PlannedLesson) =
        PlannedModule(title, lessons.toList())
    /**
     * Módulo de mapa longo: só os títulos das aulas, palavras-chave
     * derivadas das palavras do título. É o que permite mapa pronto ser
     * curso completo de verdade (100+ aulas), não resumo de 13/15.
     */
    private fun moduleLessons(title: String, vararg lessonTitles: String) =
        PlannedModule(title, lessonTitles.map { lessonTitle ->
            PlannedLesson(lessonTitle, TutorialLogic.normalize(lessonTitle)
                .split(Regex("[^a-z0-9]+"))
                .filter { it.length > 2 && it !in setOf("para", "com", "sem",
                    "uma", "dos", "das", "de", "do", "da", "em", "no", "na",
                    "e", "o", "a", "ao", "como", "que", "seu", "sua") }
                .distinct())
        })
    /** Ramo com módulos próprios (ex.: "Home Studio", "Teoria musical"). */
    private fun branch(title: String, keywords: List<String>,
                       vararg modules: PlannedModule) =
        PlannedBranch(title, keywords, modules.toList())
    /** Ramo que agrupa ramos irmãos (ex.: "DAWs" -> FL Studio, Ableton...). */
    private fun branchGroup(title: String, keywords: List<String>,
                            vararg children: PlannedBranch) =
        PlannedBranch(title, keywords, children = children.toList())

    // ---- Caches da árvore (performance, sem perder nada) ----
    // Normalizar/fundir planos e montar os cursos custava centenas de ms
    // no desktop e segundos no aparelho, e rodava a cada toque (abrir
    // curso, marcar concluído, mostrar onde a aula está). Com os mesmos
    // objetos de entrada, o resultado guardado é reusado; qualquer vídeo
    // ou plano novo/trocado muda a identidade e invalida sozinho.
    private var normalizeCacheIn: List<CoursePlan>? = null
    private var normalizeCacheOut: List<CoursePlan>? = null
    private var buildCacheTutorials: List<Tutorial>? = null
    private var buildCachePlans: List<CoursePlan>? = null
    private var buildCacheOut: List<CourseView>? = null
    private val canonicalCache =
        java.util.Collections.synchronizedMap(java.util.IdentityHashMap<CoursePlan, CoursePlan>())

    private fun <T> sameObjects(a: List<T>?, b: List<T>): Boolean =
        a != null && a.size == b.size && a.indices.all { a[it] === b[it] }

    /**
     * Mapas de conteúdo dos assuntos conhecidos, já com o assunto MAIOR
     * acima da ferramenta: o curso é a área (Música,
     * Programação, Design...), sem título composto com barra: coisa
     * diferente é ramo separado (Produção Musical e Home Studio são
     * ramos distintos dentro de Música), a ferramenta é um ramo dentro
     * dela, com os ramos irmãos ao lado. Um vídeo de outra DAW entra no
     * mesmo curso grande, no ramo dela, expandindo a árvore.
     */
    val knownCourses: List<CoursePlan> = listOf(
        CoursePlan("producao-musical", "Música",
            listOf("fl studio", "fruity loops", "ableton", "reaper", "logic pro", "cubase", "studio one", "pro tools", "daw", "daws", "home studio", "producao musical", "producao de musica", "mixagem", "masterizacao", "musica"),
            listOf(
            branchGroup("Produção Musical", listOf("producao musical", "producao de musica"),
                branchGroup("DAWs", listOf("daw", "daws"),
                    branch("FL Studio", listOf("fl studio", "fruity loops"),
                        moduleLessons("Primeiros passos", "Instalar e configurar o FL Studio", "Configurar áudio, buffer e latência", "Conhecer a interface", "Organizar janelas e atalhos essenciais", "Criar e salvar o primeiro projeto", "Templates, backups e organização de arquivos"),
                        moduleLessons("Ritmo e batida", "Ritmo e divisão de tempo", "Ajustar BPM, compasso e metrônomo", "Step sequencer e Channel Rack", "Montar a batida com drums", "Programar hi-hats, claps e percussão", "Groove, swing e humanização", "Fills, viradas e variação rítmica"),
                        moduleLessons("Melodia e harmonia", "Escalas e tonalidade no FL Studio", "Acordes, escalas e progressões", "Criar melodias no Piano Roll", "Baixo e 808", "Contracanto e harmonias vocais", "Arpejos e sequências melódicas"),
                        moduleLessons("Piano Roll e MIDI", "Conhecer o Piano Roll", "Desenhar e editar notas MIDI", "Quantização e correção de tempo", "Velocidade, pitch e expressão MIDI", "Controlador MIDI e gravação ao vivo", "Automação de notas e parâmetros MIDI"),
                        moduleLessons("Samples e loops", "Samples e loops", "Cortar e fatiar samples", "Time stretch e pitch de samples", "Biblioteca de sons e organização", "Loops de bateria e textura", "Copyright e uso de samples"),
                        moduleLessons("Sound design e síntese", "Fundamentos de síntese sonora", "Osciladores, filtros e envelopes", "Criar timbres no Sytrus e no Harmor", "Layering de sons e texturas", "Efeitos criativos de sound design", "Salvar presets e bancos de sons"),
                        moduleLessons("Produção e arranjo", "Arranjo e estrutura da música", "Intro, verso, refrão e drop", "Transições e risers", "Automação de volume e filtros", "Variação e energia ao longo da música", "Referências e análise de músicas prontas"),
                        moduleLessons("Gravação e edição de áudio", "Gravar voz no FL Studio", "Gravar instrumentos e guitarra", "Comping e escolha de takes", "Cortar, alinhar e limpar áudios", "Correção de afinação vocal", "Time correction e edição rítmica"),
                        moduleLessons("Efeitos e processamento", "Equalização no Fruity Parametric EQ", "Compressão e dinâmica", "Reverb e delay criativos", "Saturação, distorção e chorus", "Sidechain e ducking", "Cadeia de efeitos por instrumento"),
                        moduleLessons("Automação e performance", "Automações e efeitos", "Clipes de automação avançados", "Controladores e performance ao vivo", "Fades, cortes e efeitos de transição", "Renderização de stems e pistas"),
                        moduleLessons("Mixagem no FL Studio", "Organizar o mixer e os canais", "Ganho, volume e panorama", "Equalização de cada elemento", "Compressão e controle de dinâmica", "Espaço com reverb e delay", "Mixagem de voz principal e backing"),
                        moduleLessons("Masterização e finalização", "Preparar a mix para masterização", "Masterização e exportar a música", "Loudness, limiter e true peak", "Exportar WAV, MP3 e stems", "Distribuir nas plataformas de streaming", "Revisar a música em outros aparelhos")),
                    branch("Ableton Live", listOf("ableton"),
                        moduleLessons("Primeiros passos no Ableton", "Conhecer a interface do Ableton", "Session View e Arrangement View", "Configurar áudio e MIDI no Ableton", "Criar o primeiro projeto no Ableton"),
                        moduleLessons("Produção no Ableton", "Clips, cenas e loops no Ableton", "Drum Rack e instrumentos do Ableton", "Arranjo e automações no Ableton", "Warping e edição de samples no Ableton"),
                        moduleLessons("Mixagem no Ableton", "Efeitos e racks do Ableton", "Mixagem e masterização no Ableton", "Exportar e renderizar no Ableton", "Performance ao vivo com Ableton")),
                    branch("Reaper", listOf("reaper"),
                        moduleLessons("Primeiros passos no Reaper", "Instalar e configurar o Reaper", "Conhecer a interface do Reaper", "Trilhas, pastas e roteamento no Reaper", "Atalhos e ações personalizadas no Reaper"),
                        moduleLessons("Gravação e edição no Reaper", "Gravar e editar no Reaper", "Comping e edição de takes no Reaper", "MIDI e instrumentos virtuais no Reaper", "Automação e envelopes no Reaper"),
                        moduleLessons("Mixagem no Reaper", "Mixagem no Reaper", "Plugins e efeitos no Reaper", "Masterização e exportar no Reaper", "Renderização e stems no Reaper")),
                    branch("Logic Pro", listOf("logic pro"),
                        moduleLessons("Primeiros passos no Logic Pro", "Conhecer a interface do Logic Pro", "Configurar áudio e MIDI no Logic Pro", "Criar o primeiro projeto no Logic Pro", "Biblioteca de sons do Logic Pro"),
                        moduleLessons("Produção no Logic Pro", "Gravar e produzir no Logic Pro", "Drummer e loops do Logic Pro", "Edição de áudio e flex time no Logic Pro", "Automação e arranjo no Logic Pro"),
                        moduleLessons("Mixagem no Logic Pro", "Mixagem no Logic Pro", "Efeitos e plugins do Logic Pro", "Masterização e bounce no Logic Pro", "Exportar stems no Logic Pro")),
                    branch("Cubase", listOf("cubase"),
                        moduleLessons("Primeiros passos no Cubase", "Conhecer a interface do Cubase", "Configurar áudio e MIDI no Cubase", "Criar o primeiro projeto no Cubase", "Janelas e espaços de trabalho do Cubase"),
                        moduleLessons("Produção no Cubase", "Gravar e produzir no Cubase", "Editor MIDI e Chord Track no Cubase", "Edição de áudio e VariAudio no Cubase", "Arranjo e automação no Cubase"),
                        moduleLessons("Mixagem no Cubase", "MixConsole e canais no Cubase", "Efeitos e plugins no Cubase", "Masterização e exportar no Cubase", "Stems e mixdown no Cubase")),
                    branch("Studio One", listOf("studio one"),
                        moduleLessons("Primeiros passos no Studio One", "Conhecer a interface do Studio One", "Configurar áudio e MIDI no Studio One", "Criar o primeiro projeto no Studio One", "Arraste de loops e instrumentos no Studio One"),
                        moduleLessons("Produção no Studio One", "Gravar e editar no Studio One", "Arranjo e Scratch Pads no Studio One", "Automação e efeitos no Studio One", "Mixagem e masterização no Studio One"),
                        moduleLessons("Finalização no Studio One", "Página de masterização do Studio One", "Exportar e distribuir no Studio One", "Stems e arquivos do projeto no Studio One", "Atalhos e fluxo rápido no Studio One")),
                    branch("Pro Tools", listOf("pro tools"),
                        moduleLessons("Primeiros passos no Pro Tools", "Conhecer a interface do Pro Tools", "Configurar áudio e sessão no Pro Tools", "Criar a primeira sessão no Pro Tools", "Edição e ferramentas do Pro Tools"),
                        moduleLessons("Gravação e edição no Pro Tools", "Gravar e editar no Pro Tools", "Playlists e comping no Pro Tools", "Elastic Audio e correção de tempo", "Automação no Pro Tools"),
                        moduleLessons("Mixagem no Pro Tools", "Mixagem no Pro Tools", "Plugins AAX e roteamento", "Masterização e bounce no Pro Tools", "Entrega de stems no Pro Tools"))),
                branch("Teoria musical", listOf("teoria musical", "teoria da musica"),
                    moduleLessons("Fundamentos da teoria", "Notas, escalas e tonalidade", "Intervalos e graus da escala", "Acordes e campo harmônico", "Progressões harmônicas essenciais"),
                    moduleLessons("Ritmo e leitura", "Compasso e subdivisão", "Leitura rítmica e partitura", "Síncope, contratempo e swing", "Polirritmia e compassos compostos"),
                    moduleLessons("Harmonia aplicada", "Funções harmônicas e cadências", "Modos gregos e escalas avançadas", "Rearmonização e acordes de empréstimo", "Melodia sobre harmonia complexa"),
                    moduleLessons("Composição e percepção", "Percepção auditiva e solfejo", "Tirar músicas de ouvido", "Estrutura e forma musical", "Arranjo para diferentes instrumentos")),
                branch("Composição e arranjo", listOf("composicao musical", "arranjo musical"),
                    moduleLessons("Ideias e melodias", "Criar melodias marcantes", "Motivos, frases e repetição", "Letra, melodia e prosódia", "Hooks e refrões memoráveis"),
                    moduleLessons("Harmonia e baixo", "Linhas de baixo que funcionam", "Acordes e condução de vozes", "Tensão, resolução e cadência", "Arranjos por gênero musical"),
                    moduleLessons("Estrutura da música", "Intro, verso e pré-refrão", "Refrão, ponte e drop", "Dinâmica e energia do arranjo", "Finalizar e revisar a composição")),
                branch("Mixagem e masterização", listOf("mixagem", "masterizacao"),
                    moduleLessons("Fundamentos da mixagem", "Ganho, volume e balanço", "Panorama e imagem estéreo", "Equalização e compressão", "Referências e monitoramento"),
                    moduleLessons("Efeitos e espaço", "Reverb, delay e efeitos", "Saturação e coloração sonora", "Modulação: chorus, flanger e phaser", "Sidechain e automação de efeitos"),
                    moduleLessons("Mixagem por elemento", "Mixagem de bateria e percussão", "Mixagem de baixo e graves", "Mixagem de voz e backing vocals", "Mixagem de guitarras e teclados"),
                    moduleLessons("Masterização", "Loudness e limitador", "Equalização e compressão de master", "Exportar e distribuir a música", "Formatos, metadados e plataformas"))),
            branch("Home Studio", listOf("home studio", "estudio em casa", "interface de audio", "microfone condensador", "tratamento acustico"),
                moduleLessons("Planejamento e equipamentos", "Montar o home studio", "Interface, microfone e fone", "Monitores de áudio e caixas de som", "Cabos, pedestais e acessórios essenciais", "Computador e desempenho para produção"),
                moduleLessons("Acústica do espaço", "Acústica do quarto e do estúdio", "Tratamento acústico e absorção", "Posicionar monitores e mesa", "Isolamento e ruído externo", "Medir e corrigir a sala"),
                moduleLessons("Gravação em casa", "Gravar voz e instrumentos", "Níveis, ganho e ruído", "Posição do microfone e captação", "Gravar guitarra, violão e teclado", "Eliminar ruídos e vazamentos"),
                moduleLessons("Monitoração e calibração", "Calibrar volume de monitoração", "Fone aberto, fechado e in-ear", "Ouvir a mix em vários aparelhos", "Referências e comparação A B"),
                moduleLessons("Organização e manutenção", "Organizar cabos e equipamentos", "Backup de projetos e arquivos", "Manutenção de microfones e instrumentos", "Ergonomia e rotina de estúdio"))
        )),
        CoursePlan("desenvolvimento-web", "Desenvolvimento Web",
            listOf("api rest", "node.js", "nodejs", "express", "node", "react", "reactjs", "react.js", "html", "css", "desenvolvimento web", "front-end", "frontend", "back-end", "backend", "full stack", "vue", "angular"),
            listOf(
            branch("Fundamentos da web", listOf("html", "css", "desenvolvimento web"),
                moduleLessons("Páginas e estilos", "HTML: estrutura da página", "Tags semânticas e acessibilidade", "CSS: estilos e layout", "Flexbox e Grid", "Responsividade e media queries"),
                moduleLessons("JavaScript no navegador", "Variáveis, funções e eventos na web", "DOM: selecionar e alterar elementos", "Formulários e validação no navegador", "Fetch e consumo de APIs", "Armazenamento local e cookies"),
                moduleLessons("Como a web funciona", "HTTP, navegador e servidor", "DNS, domínio e hospedagem", "HTTPS e certificados", "Publicar um site", "Performance e otimização de páginas"),
                moduleLessons("Ferramentas e fluxo de trabalho", "Git e GitHub para projetos web", "Editor de código e extensões", "Terminal e linha de comando", "NPM e gerenciamento de pacotes", "Testes e qualidade no front-end")),
            branchGroup("Front-end", listOf("front-end", "frontend"),
                branch("React", listOf("react", "reactjs", "react.js"),
                    moduleLessons("Primeiros passos no React", "Criar o projeto e conhecer a estrutura", "Componentes e JSX", "Props e composição de componentes", "Renderização condicional e listas", "Eventos e formulários no React"),
                    moduleLessons("Estado e efeitos no React", "Props e estado (useState)", "useEffect e consumo de API", "useRef, useMemo e useCallback", "Contexto e estado global", "Hooks personalizados"),
                    moduleLessons("Prática com React", "Rotas com React Router", "Formulários avançados e validação", "Autenticação no front-end", "Projeto prático completo em React", "Testes de componentes React"),
                    moduleLessons("Avançado em React", "Contexto, hooks avançados e performance", "Server components e renderização no servidor", "Otimização e code splitting", "Publicar aplicação React")),
                branch("Vue", listOf("vue", "vue.js", "vuejs"),
                    moduleLessons("Primeiros passos no Vue", "Criar o projeto e conhecer o Vue", "Reatividade e diretivas", "Componentes e props no Vue", "Eventos e formulários no Vue"),
                    moduleLessons("Prática com Vue", "Rotas e consumo de API no Vue", "Estado global com Pinia", "Projeto prático com Vue", "Publicar aplicação Vue")),
                branch("TypeScript", listOf("typescript"),
                    moduleLessons("Primeiros passos com TypeScript", "Tipos básicos e inferência", "Interfaces e tipos personalizados", "Funções tipadas e generics", "TypeScript com React e Node"),
                    moduleLessons("Prática com TypeScript", "Tipagem de APIs e formulários", "Enums, uniões e tipos utilitários", "Migrar projeto JavaScript para TypeScript", "Boas práticas de tipagem")),
                branch("Angular", listOf("angular"),
                    moduleLessons("Primeiros passos no Angular", "Criar o projeto e conhecer o Angular", "Templates e serviços", "Componentes e módulos no Angular", "Diretivas e pipes no Angular"),
                    moduleLessons("Prática com Angular", "Rotas e consumo de API no Angular", "Formulários reativos no Angular", "Projeto prático com Angular", "Publicar aplicação Angular"))),
            branchGroup("Back-end", listOf("back-end", "backend"),
                branch("API com Node.js e Express", listOf("api rest", "node.js", "nodejs", "express", "node"),
                    moduleLessons("Primeiros passos com Node", "Instalar Node.js e dependências", "Configurar o servidor Express", "NPM, pacotes e scripts", "Variáveis de ambiente e configuração", "Estrutura de pastas da API"),
                    moduleLessons("Rotas e dados", "Criar as rotas da API (GET, POST)", "Parâmetros, query e corpo da requisição", "Middlewares e tratamento de erros", "Validação de dados da API", "Banco de dados e CRUD"),
                    moduleLessons("Prática de API", "Criar uma API REST completa", "Testar no Postman / Insomnia", "Upload de arquivos na API", "Paginação, filtros e ordenação", "Documentar a API"),
                    moduleLessons("Avançado em API", "Autenticação e segurança", "JWT, sessões e permissões", "Cache e performance da API", "Publicar a API (deploy)", "Logs, monitoramento e testes da API")),
                branch("APIs e autenticação", listOf("api", "autenticacao", "jwt"),
                    moduleLessons("Desenhar uma API", "REST, recursos e verbos HTTP", "Status HTTP e respostas de erro", "Versionamento de API", "Documentação com OpenAPI"),
                    moduleLessons("Segurança da API", "Autenticação com JWT", "Autorização e permissões", "Rate limit e proteção contra abuso", "CORS e cabeçalhos de segurança")),
                branch("Banco de dados", listOf("banco de dados", "sql", "mysql", "postgres", "mongodb"),
                    moduleLessons("Fundamentos de dados", "Modelar tabelas e relacionamentos", "Consultas SQL essenciais", "Joins e agregações", "Índices e performance de consultas"),
                    moduleLessons("Prática de banco de dados", "CRUD completo no banco", "Transações e integridade", "Banco na nuvem e backup", "Migrações e versionamento do banco"))),
            branch("Publicação e DevOps", listOf("devops", "deploy", "docker"),
                moduleLessons("Publicar aplicações", "Deploy de front-end e back-end", "Variáveis de ambiente em produção", "Domínio, HTTPS e CDN", "CI e CD com GitHub Actions"),
                moduleLessons("Infraestrutura essencial", "Docker e contêineres", "Servidor Linux essencial", "Logs, monitoramento e alertas", "Backup e recuperação de aplicações"))
        )),
        CoursePlan("programacao", "Programação",
            listOf("python", "javascript", "programacao", "logica de programacao", "algoritmos", "git", "github"),
            listOf(
            branch("Fundamentos", listOf("logica de programacao", "algoritmos", "programacao"),
                moduleLessons("Lógica e algoritmos", "Lógica de programação", "Variáveis, condições e laços (conceitos)", "Estruturas de dados essenciais", "Algoritmos de busca e ordenação", "Complexidade e eficiência"),
                moduleLessons("Ferramentas do programador", "Git e GitHub", "Terminal e editor de código", "Depuração e leitura de erros", "Testes automatizados", "Organização e boas práticas de código"),
                moduleLessons("Estruturas de dados", "Listas, pilhas e filas", "Mapas, conjuntos e tabelas hash", "Árvores e grafos", "Recursão e divisão de problemas", "Ordenação e busca eficientes"),
                moduleLessons("Projeto e carreira", "Montar portfólio de programação", "Ler documentação e código alheio", "Entrevistas e desafios de código", "Trabalhar em equipe com Git", "Aprender uma linguagem nova")),
            branchGroup("Linguagens", listOf("linguagem de programacao", "linguagens"),
                branch("Python", listOf("python"),
                    moduleLessons("Primeiros passos em Python", "Instalar o Python e o editor", "Primeiros comandos e variáveis em Python", "Tipos de dados e operadores em Python", "Entrada, saída e formatação de texto", "Ambientes virtuais e pacotes"),
                    moduleLessons("Fundamentos", "Condicionais if/else", "Laços for e while", "Strings e métodos de texto", "Números, datas e aleatoriedade"),
                    moduleLessons("Estruturas e funções em Python", "Listas, tuplas e dicionários", "Funções em Python", "Arquivos e módulos", "Tratamento de exceções", "Compreensões de lista e geradores"),
                    moduleLessons("Prática e projetos em Python", "Orientação a objetos", "Projeto prático completo em Python", "Automação de tarefas com Python", "Web scraping e APIs com Python", "Análise de dados com Python"),
                    moduleLessons("Dados e automação em Python", "Planilhas e arquivos CSV com Python", "Pandas e análise de dados", "Gráficos e relatórios com Python", "Automação de navegador e tarefas", "Bots e integrações com Python"),
                    moduleLessons("Web com Python", "APIs com FastAPI e Flask", "Sites com Django", "Banco de dados com Python", "Autenticação em aplicações Python", "Publicar aplicação Python"),
                    moduleLessons("Avançado em Python", "Tópicos avançados e boas práticas", "Decoradores e geradores avançados", "Programação assíncrona em Python", "Testes e qualidade de código Python")),
                branch("JavaScript", listOf("javascript"),
                    moduleLessons("Primeiros passos em JavaScript", "Primeiros comandos e variáveis em JavaScript", "Tipos de dados e operadores em JavaScript", "Condicionais e laços", "Funções em JavaScript", "Arrays e objetos"),
                    moduleLessons("Prática com JavaScript", "DOM: mexer na página", "Eventos e formulários em JavaScript", "Projeto prático completo em JavaScript", "Módulos e pacotes JavaScript"),
                    moduleLessons("Ferramentas JavaScript", "NPM e pacotes JavaScript", "Bundlers e Vite", "Lint, formatação e qualidade", "TypeScript essencial", "Depuração no navegador"),
                    moduleLessons("Avançado em JavaScript", "Assíncrono: promessas e fetch", "Classes e orientação a objetos em JavaScript", "Closures e escopo avançado", "Testes em JavaScript")),
                branch("Java", listOf("java"),
                    moduleLessons("Primeiros passos em Java", "Instalar o Java e primeiros comandos", "Variáveis, condições e laços em Java", "Métodos e classes em Java", "Coleções e generics em Java"),
                    moduleLessons("Prática com Java", "Orientação a objetos em Java", "Projeto prático em Java", "Arquivos e banco de dados em Java", "Testes em Java"),
                    moduleLessons("Java para web", "APIs com Spring Boot", "Banco de dados com JPA", "Segurança em aplicações Java", "Publicar aplicação Java")),
                branch("C#", listOf("c#", "csharp", "dotnet", ".net"),
                    moduleLessons("Primeiros passos em C#", "Instalar o .NET e primeiros comandos", "Variáveis, condições e laços em C#", "Classes e objetos em C#", "Coleções e LINQ"),
                    moduleLessons("Prática com C#", "APIs com ASP.NET Core", "Banco de dados com Entity Framework", "Projeto prático em C#", "Testes em C#")))
        )),
        CoursePlan("design", "Design",
            listOf("figma", "photoshop", "illustrator", "design", "ui design", "ux design", "identidade visual"),
            listOf(
            branch("Fundamentos do design", listOf("design", "identidade visual"),
                moduleLessons("Princípios visuais", "Cores, tipografia e composição", "Hierarquia visual e contraste", "Grids, espaçamento e alinhamento", "Identidade visual e marca", "Teoria das cores aplicada"),
                moduleLessons("UI e UX", "UI: telas bonitas e consistentes", "UX: experiência do usuário", "Pesquisa com usuários", "Wireframes e fluxos de navegação", "Acessibilidade no design"),
                moduleLessons("Marca e portfólio", "Estratégia e posicionamento de marca", "Manual de identidade visual", "Portfólio de design que vende", "Apresentar projetos para clientes", "Precificação e trabalho freelancer")),
            branchGroup("Ferramentas", listOf("ferramenta de design", "ferramentas de design"),
                branch("Figma", listOf("figma"),
                    moduleLessons("Primeiros passos no Figma", "Conhecer a interface do Figma", "Formas, texto e cores", "Frames e organização de páginas", "Imagens, ícones e vetores no Figma", "Atalhos e fluxo rápido no Figma"),
                    moduleLessons("Layout no Figma", "Auto Layout", "Componentes e variantes", "Estilos de cor e tipografia", "Grades e responsividade no Figma"),
                    moduleLessons("Prática no Figma", "Criar uma tela de aplicativo", "Protótipo clicável", "Design de site completo no Figma", "Apresentar e compartilhar o projeto"),
                    moduleLessons("Protótipo avançado no Figma", "Interações e animações no Figma", "Protótipo de alta fidelidade", "Teste de usabilidade com protótipo", "Plugins essenciais do Figma", "Colaboração e comentários no Figma"),
                    moduleLessons("Avançado no Figma", "Design system e handoff", "Variáveis e temas no Figma", "Dev Mode e entrega para programadores")),
                branch("Photoshop", listOf("photoshop"),
                    moduleLessons("Primeiros passos no Photoshop", "Conhecer a interface do Photoshop", "Camadas e máscaras", "Seleção, máscara e ajustes", "Pincéis e ferramentas de retoque"),
                    moduleLessons("Prática no Photoshop", "Criar uma arte completa", "Manipulação de imagem", "Tratamento de foto profissional", "Artes para redes sociais"),
                    moduleLessons("Retoque avançado no Photoshop", "Frequência e textura da pele", "Correção de cor avançada", "Composição e luz realista", "Ações e automação no Photoshop", "Exportação para impressão e web")),
                branch("Illustrator", listOf("illustrator"),
                    moduleLessons("Primeiros passos no Illustrator", "Conhecer a interface do Illustrator", "Caneta, formas e texto", "Cores, degradês e padrões", "Camadas e organização vetorial"),
                    moduleLessons("Prática no Illustrator", "Criar um logotipo", "Ilustração vetorial completa", "Identidade visual completa", "Exportar arquivos vetoriais"),
                    moduleLessons("Vetor avançado no Illustrator", "Malhas e degradês complexos", "Tipografia vetorial e lettering", "Padrões e texturas vetoriais", "Preparar arte para impressão", "Ícones e sistema visual")),
                branch("Canva", listOf("canva"),
                    moduleLessons("Primeiros passos no Canva", "Conhecer a interface do Canva", "Modelos, elementos e fontes", "Artes para redes sociais no Canva", "Vídeos e animações no Canva"),
                    moduleLessons("Prática no Canva", "Identidade visual no Canva", "Apresentações no Canva", "Kit de marca e organização", "Trabalhar para clientes com Canva"))),
            branch("Motion design", listOf("motion design", "after effects", "animacao"),
                moduleLessons("Fundamentos de motion", "Princípios da animação", "Timing, easing e ritmo visual", "Storyboard e animatic", "Tipografia animada", "Transições e efeitos de movimento"),
                moduleLessons("Prática de motion", "Animação de logotipo", "Vídeo explicativo animado", "Motion para redes sociais", "Renderização e formatos de vídeo", "Portfólio de motion design")),
            branch("Design editorial", listOf("design editorial", "indesign", "diagramação", "diagramacao"),
                moduleLessons("Fundamentos editoriais", "Grid editorial e margens", "Tipografia para textos longos", "Revistas, livros e catálogos", "Imagens e legendas editoriais", "Preparar arquivo para gráfica"),
                moduleLessons("Prática editorial", "Diagramar um livro completo", "Revista digital e interativa", "E-book e publicação digital", "Revisão e fechamento de arquivo", "Portfólio editorial"))
        )),
        CoursePlan("desenvolvimento-mobile", "Desenvolvimento Mobile",
            listOf("kotlin", "android studio", "jetpack compose", "swift", "ios", "flutter", "react native", "desenvolvimento mobile"),
            listOf(
            branch("Fundamentos mobile", listOf("desenvolvimento mobile"),
                moduleLessons("Como um app funciona", "Plataformas, lojas e publicação", "Telas, navegação e dados (conceitos)", "Design de aplicativos móveis", "Testes em aparelhos reais"),
                moduleLessons("Produto e publicação", "Conta de desenvolvedor e lojas", "Ícone, telas e descrição do app", "Versões, atualizações e feedback", "Monetização de aplicativos"),
                moduleLessons("UX e arquitetura mobile", "UX para telas pequenas", "Arquitetura de aplicativos", "Offline, cache e sincronização", "Segurança e privacidade no app", "Analytics e métricas do aplicativo")),
            branch("Android (Kotlin)", listOf("kotlin", "android studio", "jetpack compose", "android"),
                moduleLessons("Primeiros passos no Android", "Instalar o Android Studio e criar o projeto", "Conhecer a estrutura do projeto", "Emulador e aparelho real", "Kotlin essencial para Android", "Recursos, temas e ícones do app"),
                moduleLessons("Fundamentos Android", "Telas e layouts", "Botões, cliques e navegação", "Jetpack Compose: telas declarativas", "Estado e recomposição no Compose", "Listas e rolagem no Android"),
                moduleLessons("Dados e recursos Android", "Listas e dados", "Banco de dados Room", "Consumo de API no Android", "Permissões, câmera e localização", "Notificações e tarefas em segundo plano"),
                moduleLessons("Compose avançado", "Animações no Jetpack Compose", "Temas e design system Android", "Navegação avançada no Compose", "Performance e recomposição", "Testes de interface Android"),
                moduleLessons("Recursos nativos Android", "Câmera e galeria no Android", "Localização e mapas no Android", "Bluetooth e sensores Android", "Widgets e atalhos Android", "Acessibilidade no Android"),
                moduleLessons("Prática e publicação Android", "Projeto prático completo", "Testes e depuração no Android", "Publicar na Play Store", "APK, AAB e assinatura do app")),
            branch("iOS (Swift)", listOf("swift", "ios", "xcode"),
                moduleLessons("Primeiros passos no iOS", "Instalar o Xcode e criar o projeto", "Telas com SwiftUI", "Swift essencial para iOS", "Estado e navegação no SwiftUI"),
                moduleLessons("Prática no iOS", "Listas, navegação e dados no iOS", "Consumo de API no iOS", "Publicar na App Store", "Testes e depuração no iOS"),
                moduleLessons("SwiftUI avançado", "Animações no SwiftUI", "Gestos e interações SwiftUI", "Temas e design system iOS", "Dados com SwiftData", "Testes de interface iOS"),
                moduleLessons("Recursos do iOS", "Notificações e widgets iOS", "Câmera, fotos e localização iOS", "Compras dentro do aplicativo iOS", "Acessibilidade no iOS", "Performance e bateria no iOS")),
            branch("Flutter", listOf("flutter", "dart"),
                moduleLessons("Primeiros passos no Flutter", "Instalar o Flutter e criar o projeto", "Widgets e telas", "Dart essencial para Flutter", "Layout e responsividade no Flutter"),
                moduleLessons("Prática no Flutter", "Navegação e dados no Flutter", "Estado e consumo de API no Flutter", "Publicar o app Flutter", "Testes e depuração no Flutter"),
                moduleLessons("Recursos do Flutter", "Animações no Flutter", "Câmera e permissões no Flutter", "Notificações no Flutter", "Temas e design system Flutter", "Performance no Flutter")),
            branch("React Native", listOf("react native"),
                moduleLessons("Primeiros passos no React Native", "Instalar e criar projeto React Native", "Componentes e telas React Native", "Navegação no React Native", "Estilos e layout React Native", "Estado e formulários React Native"),
                moduleLessons("Prática no React Native", "Consumo de API no React Native", "Recursos nativos e permissões", "Publicar nas lojas com React Native", "Testes e depuração React Native", "Projeto completo React Native"))
        )),
        CoursePlan("planilhas-office", "Office",
            listOf("excel", "planilha", "planilhas", "microsoft word", "powerpoint", "office", "google planilhas", "google docs", "google apresentacoes"),
            listOf(
            branchGroup("Planilhas", listOf("planilha", "planilhas"),
                branch("Excel", listOf("excel"),
                    moduleLessons("Primeiros passos no Excel", "Conhecer a interface e as células", "Formatação básica", "Inserir, editar e organizar dados", "Imprimir e configurar a planilha", "Atalhos essenciais do Excel"),
                    moduleLessons("Fórmulas no Excel", "Fórmulas essenciais (SOMA, MÉDIA, SE)", "PROCV / PROCX e referências", "Funções de texto e data", "Funções lógicas avançadas", "Validação de dados e listas suspensas"),
                    moduleLessons("Prática no Excel", "Tabelas e gráficos", "Tabela dinâmica e segmentação", "Planilha prática completa", "Controle financeiro no Excel", "Dashboards e indicadores"),
                    moduleLessons("Análise de dados no Excel", "Estatística essencial no Excel", "Cenários, metas e simulações", "Limpeza e organização de bases", "Relatórios automáticos no Excel", "Auditoria de fórmulas e erros"),
                    moduleLessons("Avançado no Excel", "Macros e VBA", "Power Query e tratamento de dados", "Power Pivot e modelo de dados", "Automação e relatórios avançados")),
                branch("Google Planilhas", listOf("google planilhas", "google sheets"),
                    moduleLessons("Primeiros passos no Google Planilhas", "Conhecer o Google Planilhas", "Fórmulas no Google Planilhas", "Formatação e organização de dados", "Gráficos no Google Planilhas"),
                    moduleLessons("Prática no Google Planilhas", "Compartilhar e colaborar na planilha", "Planilha prática completa no Google Planilhas", "Funções avançadas do Google Planilhas", "Automação com Apps Script"),
                    moduleLessons("Análise no Google Planilhas", "Tabelas dinâmicas no Google Planilhas", "Gráficos e dashboards online", "Importação e limpeza de dados", "Formulários ligados à planilha", "Relatórios compartilhados"))),
            branchGroup("Documentos", listOf("documento", "documentos"),
                branch("Word", listOf("microsoft word", "word"),
                    moduleLessons("Primeiros passos no Word", "Conhecer a interface do Word", "Formatação de texto e parágrafos", "Estilos, títulos e sumário", "Imagens, tabelas e cabeçalho"),
                    moduleLessons("Prática no Word", "Trabalho formatado nas normas", "Mala direta e modelos", "Currículo profissional no Word", "Revisão, comentários e controle de alterações"),
                    moduleLessons("Documentos longos no Word", "Seções, quebras e numeração", "Referências e bibliografia", "Legendas e listas de figuras", "Índice remissivo e campos", "Documento mestre e colaboração"))),
            branchGroup("Apresentações", listOf("apresentacao", "apresentacoes", "slides"),
                branch("PowerPoint", listOf("powerpoint"),
                    moduleLessons("Primeiros passos no PowerPoint", "Conhecer a interface do PowerPoint", "Temas, texto e imagens", "Layouts e mestres de slide", "Gráficos e tabelas em slides"),
                    moduleLessons("Prática no PowerPoint", "Apresentação completa e animada", "Transições e animações", "Apresentar com confiança", "Exportar e compartilhar apresentações"),
                    moduleLessons("Design de slides", "Storytelling em apresentações", "Slides limpos e legíveis", "Dados e gráficos em slides", "Modelos e identidade da apresentação", "Apresentação para vendas e aulas"))),
            branchGroup("Produtividade", listOf("produtividade", "outlook", "onenote"),
                branch("Outlook", listOf("outlook"),
                    moduleLessons("Primeiros passos no Outlook", "Organizar caixa de entrada", "Calendário e compromissos", "Contatos e tarefas", "Regras e automação de e-mails", "Assinatura e modelos de e-mail"),
                    moduleLessons("Prática no Outlook", "E-mail profissional eficiente", "Reuniões e convites", "Arquivos e busca avançada", "Segurança e spam", "Produtividade com Outlook")),
                branch("Google Docs", listOf("google docs", "documentos google"),
                    moduleLessons("Primeiros passos no Google Docs", "Criar e formatar documentos online", "Estilos, títulos e sumário online", "Comentários e colaboração em tempo real", "Histórico de versões", "Modelos de documentos online"),
                    moduleLessons("Prática no Google Docs", "Trabalho acadêmico online", "Currículo no Google Docs", "Documentos compartilhados com equipe", "Complementos e automação", "Exportar e imprimir documentos")))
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
        val name = cleanCourseTitle(courseTitle).ifEmpty { "Novo tema" }
        return CoursePlan(
            id = "generico-" + TutorialLogic.normalize(name).replace(Regex("[^a-z0-9]+"), "-").trim('-'),
            title = name,
            matchKeywords = listOf(TutorialLogic.normalize(name)),
            branches = listOf(
                branch("Fundamentos de $name", emptyList(),
                    moduleLessons("Primeiros passos",
                        "Introdução a $name", "Instalar e configurar",
                        "Conhecer as ferramentas de $name",
                        "Materiais e recursos para começar",
                        "Rotina de estudo e prática diária",
                        "Primeiros exercícios guiados"),
                    moduleLessons("Fundamentos",
                        "Conceitos essenciais e básicos de $name",
                        "Ferramentas principais de $name",
                        "Vocabulário e termos de $name",
                        "Erros comuns de iniciante",
                        "Técnicas fundamentais passo a passo",
                        "Revisão dos fundamentos")),
                branch("Prática de $name", emptyList(),
                    moduleLessons("Prática",
                        "Praticar passo a passo",
                        "Exercícios guiados de $name",
                        "Criar o primeiro projeto",
                        "Projetos práticos completos",
                        "Revisão, correção e melhoria",
                        "Desafios práticos semanais"),
                    moduleLessons("Aprofundamento",
                        "Técnicas intermediárias",
                        "Aprofundar os fundamentos de $name",
                        "Erros comuns e soluções",
                        "Estudos de caso comentados",
                        "Velocidade, precisão e fluência",
                        "Criatividade e estilo próprio")),
                branch("Avançado em $name", emptyList(),
                    moduleLessons("Avançado",
                        "Técnicas avançadas",
                        "Projeto final completo",
                        "Nível profissional em $name",
                        "Portfólio e carreira",
                        "Ensinar e compartilhar o que aprendeu",
                        "Atualização e aprendizado contínuo"))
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

    /** Assunto maior conhecido citado no texto (FL Studio/Ableton -> Música). */
    fun knownSubjectOf(text: String): CoursePlan? {
        val norm = TutorialLogic.normalize(text)
        return knownCourses.firstOrNull { plan ->
            plan.matchKeywords.any { kw -> TutorialLogic.containsPhrase(norm, kw) }
        }
    }

    /**
     * Chave do assunto maior: "Produção Musical com FL Studio", "FL
     * Studio" e "Ableton Live" caem na mesma chave (producao-musical);
     * "Curso de Violão" e "Violão para iniciantes" também (violao).
     */
    fun subjectKey(text: String): String {
        knownSubjectOf(text)?.let { return it.id }
        val words = TutorialLogic.wordsOf(TutorialLogic.normalize(text))
            .filter { it.isNotEmpty() && it !in subjectFiller }
            .distinct()
        return words.joinToString(" ")
            .ifEmpty { TutorialLogic.normalize(text).trim() }
    }

    /** Nome de módulo limpo: sem "Módulo 1 —", sem "(mais básico)". */
    fun cleanModuleTitle(raw: String): String {
        var s = raw.trim().trim('*', '`', '#', ' ')
        s = s.replace(Regex("(?i)^m[oó]dulo\\s*\\d*\\s*[-–—:.]?\\s*"), "")
        s = s.substringBefore('/').trim()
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

    /**
     * Título de curso limpo, UM assunto só: nunca nome composto com barra
     * juntando coisas diferentes ("Música" vira o
     * campo maior "Música", com Produção Musical e Home Studio como
     * RAMOS separados dentro dele; "Office" vira "Office").
     * Coisa diferente é ramo, não metade do título.
     */
    fun cleanCourseTitle(raw: String): String {
        knownSubjectOf(raw)?.let { return it.title }
        val first = raw.substringBefore('/').trim()
        return cleanCourseName(first).ifEmpty { first }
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

    private val stemsCache = object : LinkedHashMap<String, Set<String>>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Set<String>>) =
            size > 4000
    }
    private fun significantStems(title: String): Set<String> {
        synchronized(stemsCache) { stemsCache[title]?.let { return it } }
        val out = TutorialLogic.wordsOf(TutorialLogic.normalize(title))
            .filter { it.length > 2 && it !in subjectFiller }
            .map { stem(it) }.toSet()
        synchronized(stemsCache) { stemsCache[title] = out }
        return out
    }

    /** Aulas com o mesmo assunto, mesmo com redação diferente, são a mesma aula. */
    private fun sameLesson(a: String, b: String): Boolean {
        if (TutorialLogic.normalize(a) == TutorialLogic.normalize(b)) return true
        val sa = significantStems(a); val sb = significantStems(b)
        if (sa.isEmpty() || sb.isEmpty()) return false
        // Número diferente é aula diferente ("Conteúdo 001" x "002",
        // "Parte 1" x "Parte 2"), mesmo com o resto do título igual.
        val numbersA = sa.filter { it.all { c -> c.isDigit() } }.toSet()
        val numbersB = sb.filter { it.all { c -> c.isDigit() } }.toSet()
        if (numbersA.isNotEmpty() && numbersB.isNotEmpty() && numbersA != numbersB)
            return false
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
        if (na == nb || (na.length >= 4 && nb.contains(na)) ||
            (nb.length >= 4 && na.contains(nb))) return true
        // Redação parecida só com assunto de verdade dos dois lados:
        // "Home Studio" e "Studio One" NÃO são o ramo "FL Studio" só
        // porque compartilham a palavra "studio".
        return significantStems(a).size >= 2 && significantStems(b).size >= 2 &&
            sameLesson(a, b)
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
     * "FL Studio" (módulos soltos) passa a se chamar Música, e a fusão com o mapa pronto põe os módulos dele no
     * ramo DAWs > FL Studio.
     */
    private fun canonicalPlan(plan: CoursePlan, forcedTitle: String? = null): CoursePlan {
        // Mapa pronto canônico é sempre o mesmo: limpar/fundir as 211
        // aulas dele a cada normalização era o maior peso da travada.
        if (forcedTitle == null) canonicalCache[plan]?.let { return it }
        val out = canonicalPlanUncached(plan, forcedTitle)
        if (forcedTitle == null) canonicalCache[plan] = out
        return out
    }

    private fun canonicalPlanUncached(plan: CoursePlan, forcedTitle: String? = null): CoursePlan {
        val subject = subjectKey(forcedTitle ?: plan.title)
        val known = knownCourses.firstOrNull { it.id == subject }
        val title = known?.title ?: forcedTitle?.let { cleanCourseTitle(it) }
            ?: cleanCourseTitle(plan.title).ifEmpty { plan.title }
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
        // Índices calculados uma vez: antes findModule (que compara aula
        // a aula) rodava de novo para cada vizinho de cada módulo novo.
        val foundAtStart = incoming.map { findModule(it) }
        incoming.forEachIndexed { incomingIndex, mod ->
            val found = findModule(mod)
            if (found < 0) {
                val prev = (incomingIndex - 1 downTo 0)
                    .firstOrNull { foundAtStart[it] >= 0 }?.let { foundAtStart[it] }
                val next = (incomingIndex + 1 until incoming.size)
                    .firstOrNull { foundAtStart[it] >= 0 }?.let { foundAtStart[it] }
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
                    mod)
            } else {
                val lessons = modules[found].lessons.toMutableList()
                var cursor = 0
                for (lesson in mod.lessons) {
                    val existingIdx = lessons.indexOfFirst { sameLesson(it.title, lesson.title) }
                    if (existingIdx >= 0) {
                        cursor = existingIdx + 1
                    } else {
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
        synchronized(this) {
            if (sameObjects(normalizeCacheIn, plans)) return normalizeCacheOut!!
        }
        val out = normalizeAiPlansUncached(plans)
        synchronized(this) {
            normalizeCacheIn = plans.toList(); normalizeCacheOut = out
        }
        return out
    }

    private fun normalizeAiPlansUncached(plans: List<CoursePlan>): List<CoursePlan> {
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
                ?: cleanCourseTitle(base.title).ifEmpty { base.title }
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
     * (FL Studio solto) vira ramo dentro do assunto maior (Música > Produção
     * Musical > DAWs > FL Studio), os duplicados do mesmo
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
            if (TutorialLogic.containsPhrase(text, kw)) kw.length else 0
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
        val modules = plan.modules
        val paths = plan.moduleBranchPaths
        val branchKeywords = plan.moduleBranchKeywords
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
            val inBranch = modules.indices.filter { pathMatches(it) }
            val searchOrder = inBranch + modules.indices.filter { it !in inBranch }
            if (t.lessonTitle.isNotBlank()) {
                for (mi in searchOrder) {
                    val li = modules[mi].lessons.indexOfFirst {
                        sameLesson(it.title, t.lessonTitle)
                    }
                    if (li >= 0) return mi to li
                }
            }
            val moduleCandidates = searchOrder.filter {
                cleanModule.isNotEmpty() &&
                    TutorialLogic.normalize(modules[it].title) ==
                    TutorialLogic.normalize(cleanModule)
            }
            val mi = moduleCandidates.firstOrNull { it in inBranch }
                ?: moduleCandidates.singleOrNull()
                ?: moduleCandidates.firstOrNull()
            if (mi != null && t.courseId.isNotBlank() && t.lessonTitle.isNotBlank())
                return mi to modules[mi].lessons.size
        }
        val titleText = textOf(t)
        val chapterText = TutorialLogic.normalize(t.chapters.joinToString(" ") { it.title })
        var bestModule = -1; var bestLesson = -1; var bestScore = 0
        modules.forEachIndexed { mi, mod ->
            // A ferramenta/ramo citado no título puxa a aula para o ramo dele.
            val branchScore = keywordScore(titleText,
                branchKeywords.getOrNull(mi).orEmpty()) * 2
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
        val branchModules = modules.indices.filter { mi ->
            pathMatches(mi) || keywordScore(titleText,
                branchKeywords.getOrNull(mi).orEmpty()) > 0
        }
        val pool = branchModules.ifEmpty { modules.indices.toList() }
        val levelModule = when {
            listOf("avancado", "profissional", "master").any { titleText.contains(it) } ->
                pool.last()
            listOf("intermediario").any { titleText.contains(it) } ->
                pool[pool.size / 2]
            else -> pool.first()
        }
        // Aula extra: depois das aulas planejadas daquele módulo.
        return levelModule to modules[levelModule].lessons.size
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
        synchronized(this) {
            if (sameObjects(buildCacheTutorials, tutorials) &&
                sameObjects(buildCachePlans, aiPlans)) return buildCacheOut!!
        }
        val out = buildCoursesUncached(tutorials, aiPlans)
        synchronized(this) {
            buildCacheTutorials = tutorials.toList()
            buildCachePlans = aiPlans.toList()
            buildCacheOut = out
        }
        return out
    }

    private fun buildCoursesUncached(tutorials: List<Tutorial>,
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
     * "Música · Produção Musical · DAWs · FL Studio · Ritmo e batida · Aula 07".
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
        val finalTitle = cleanCourseTitle(
            if (incomingContainsExisting) incoming.title else existing.title)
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
        append("\"FL Studio\"; o curso é Música. Dentro dele, Produção Musical ")
        append("e Home Studio são RAMOS SEPARADOS: Home Studio faz parte da ")
        append("música, mas não vai junto no título do curso, porque são coisas ")
        append("diferentes — produção é fazer a música (DAWs como FL Studio, ")
        append("Ableton Live e Reaper ao lado, teoria, mixagem), home studio é o ")
        append("espaço e os equipamentos (interface, microfone, acústica, ")
        append("gravação). O vídeo fica em Produção Musical > DAWs > FL Studio, ")
        append("no módulo certo. NUNCA junte coisas diferentes num título só com ")
        append("barra (nada de \"Produção Musical / Home Studio\"): o título é UM ")
        append("assunto maior e cada coisa diferente vira um ramo separado dentro ")
        append("dele. Aplique o mesmo raciocínio ")
        append("a qualquer campo: linguagem dentro de Programação, ferramenta de ")
        append("desenho dentro de Design, instrumento dentro de Música, e assim ")
        append("por diante, mesmo que você nunca tenha visto a matéria.\n")
        if (existingPlan != null) {
            append("\nEste curso já existe no aparelho e é UM curso só deste campo. ")
            append("Em CURSO, responda exatamente ")
            append("\"${CourseLogic.cleanCourseTitle(existingPlan.title)}\" — não invente ")
            append("nome variante nem crie outro curso do mesmo campo. Reuse esta ")
            append("árvore; se este vídeo traz assunto relacionado que ainda não está ")
            append("nela, EXPANDA a árvore: acrescente os ramos/módulos/aulas que ")
            append("faltam acima, antes, depois ou ao lado, na ordem de aprendizado, ")
            append("preenchendo as lacunas para o curso ficar completo:\n")
            append("Curso: ${CourseLogic.cleanCourseTitle(existingPlan.title)} ")
            append("(${existingPlan.modules.sumOf { it.lessons.size }} aulas já ")
            append("guardadas; a lista abaixo é resumida para caber no pedido, ")
            append("mas a estrutura completa guardada é preservada na fusão — ")
            append("devolva a árvore completa do campo ou a expansão dela, sem ")
            append("apagar nem resumir o que já existe)\n")
            existingPlan.modules.forEachIndexed { mi, m ->
                val path = existingPlan.moduleBranchPaths.getOrNull(mi).orEmpty()
                val prefix = (path + m.title).joinToString(" > ")
                val shown = m.lessons.take(4).joinToString("; ") { it.title }
                val rest = if (m.lessons.size > 4)
                    "; ... (+${m.lessons.size - 4} aulas guardadas)" else ""
                append("- $prefix: $shown$rest\n")
            }
        }
        append("\nResponda SOMENTE neste formato exato, em português, sem texto fora dele:\n")
        append("CURSO: nome curto do assunto maior (o campo, não a ferramenta; ")
        append("UM assunto só, nunca título composto com barra juntando coisas ")
        append("diferentes — coisa diferente é ramo separado)\n")
        append("RAMO: caminho de ramos até o tema do vídeo, separado por > ")
        append("(ex.: Produção Musical > DAWs > FL Studio); deixe vazio só se o ")
        append("vídeo for do campo inteiro\n")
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
        append("\nRegras da estrutura: monte um CURSO DE VERDADE, completo e ")
        append("detalhado, sem limite pequeno: um curso completo pode ter 100 ")
        append("aulas ou mais e não fica limitado a 13/15 aulas nem a poucas ")
        append("linhas. Use quantos ramos, módulos e aulas a matéria pedir para ")
        append("cobrir o campo inteiro sem lacunas — o que vem antes ")
        append("(fundamentos), os ramos irmãos ao lado e o que vem depois ")
        append("(próximos passos/avançado) —, expandindo conforme vídeos novos ")
        append("chegam. Cada módulo tem quantas aulas o assunto dele pedir ")
        append("(geralmente 4 a 10, mais se necessário), cada aula com nome ")
        append("específico do conteúdo, nada de aula genérica para encher. ")
        append("Cada linha é o caminho ramo > sub-ramo > ")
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
                    .filter { it.length >= 2 }.distinct()
                if (lessons.isNotEmpty()) {
                    branches = insertModule(branches, path, PlannedModule(modTitle,
                        lessons.map { PlannedLesson(it, lessonKeywords(it)) }))
                }
            } else if (section == "topicos" ||
                Regex("""^\d{1,2}:\d{2}(:\d{2})?\s+\S""").containsMatchIn(line)) {
                topicLines += line
            }
        }
        val chapters = TutorialLogic.parseManualChapters(topicLines.joinToString("\n"))
            .distinctBy { it.startSeconds }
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

/** Ação que a IA do ícone pode executar dentro do app. */
sealed class AiAction {
    /** Mapear a categoria principal do início ao fim / montar o curso. */
    data class MapCategory(val category: String) : AiAction()
    /** Gerar os tópicos do vídeo aberto. */
    object GenerateTopics : AiAction()
    /** Pesquisar vídeos de um tema dentro do app. */
    data class Search(val query: String) : AiAction()
    /** Abrir curso/aula salva (ou pesquisar a aula planejada). */
    data class Open(val query: String) : AiAction()
    object None : AiAction()
}

data class AiAssistantReply(val answer: String, val action: AiAction)

/**
 * Conversa com a IA pelo ícone na barra de pesquisa: mandar mensagem,
 * perguntar e pedir para ela FAZER alguma coisa no app (mapear a
 * categoria, montar curso, gerar tópicos, pesquisar, abrir aula).
 * A IA responde em formato com a ação; o app executa o que é executável.
 */
object AiAssistantLogic {
    fun buildAssistantPrompt(request: String, contextSummary: String = "",
                             currentTutorialTitle: String = ""): String = buildString {
        append("Você é a IA do app TutorialAI Chatbot. O usuário pode conversar, ")
        append("perguntar qualquer coisa e pedir para você fazer coisas dentro do app: ")
        append("mapear uma categoria principal do início ao fim (árvore completa do ")
        append("campo), montar um curso de um tema, gerar os tópicos do vídeo aberto, ")
        append("pesquisar vídeos de um tema dentro do app, ou abrir um curso/aula. ")
        append("Responda em português, direto e curto.\n")
        if (contextSummary.isNotBlank())
            append("Cursos que já existem no aparelho: $contextSummary\n")
        if (currentTutorialTitle.isNotBlank())
            append("Vídeo aberto agora: $currentTutorialTitle\n")
        append("Pedido do usuário: $request\n\n")
        append("Responda SOMENTE neste formato exato:\n")
        append("ACAO: mapear | gerar_topicos | pesquisar | abrir | nenhuma\n")
        append("ALVO: categoria, tema, curso ou aula do pedido (vazio se não houver)\n")
        append("RESPOSTA: sua mensagem para o usuário, dizendo o que vai fazer ou a resposta da pergunta\n")
        append("Regras: \"mapeia a categoria música\", \"monta um curso de violão\", ")
        append("\"mapeia FL Studio do início ao fim\" = ACAO mapear, ALVO a categoria/tema. ")
        append("\"gera os tópicos desse vídeo\" = gerar_topicos. ")
        append("\"pesquisa vídeos de mixagem\" = pesquisar. ")
        append("\"abre o curso de música\", \"acha a aula de mixagem\" = abrir. ")
        append("Pergunta comum, sem ação no app = nenhuma, com a resposta em RESPOSTA.")
    }

    /** Lê a resposta da IA tolerando acentos/markdown; sem formato, vira só resposta. */
    fun parseAssistantReply(text: String): AiAssistantReply {
        var actionRaw = ""; var target = ""; val answerLines = mutableListOf<String>()
        var inAnswer = false
        for (raw in text.lines()) {
            val line = raw.trim().trim('*', '`', ' ')
            if (line.isEmpty()) continue
            val norm = TutorialLogic.normalize(line)
            when {
                norm.startsWith("acao:") -> {
                    actionRaw = TutorialLogic.normalize(line.substringAfter(':'))
                        .trim().replace(' ', '_'); inAnswer = false
                }
                norm.startsWith("alvo:") -> {
                    target = line.substringAfter(':').trim().trim('*', '`', '"', ' ')
                    inAnswer = false
                }
                norm.startsWith("resposta:") -> {
                    inAnswer = true
                    line.substringAfter(':').trim().takeIf { it.isNotEmpty() }
                        ?.let { answerLines += it }
                }
                inAnswer -> answerLines += line
            }
        }
        val answer = answerLines.joinToString("\n").trim()
            .ifEmpty { text.trim().take(1200) }
        val action = when {
            actionRaw.startsWith("mapear") || actionRaw.startsWith("montar") ||
                actionRaw.startsWith("curso") ->
                if (target.isNotBlank()) AiAction.MapCategory(target) else AiAction.None
            actionRaw.startsWith("gerar") -> AiAction.GenerateTopics
            actionRaw.startsWith("pesquisar") || actionRaw.startsWith("buscar") ->
                if (target.isNotBlank()) AiAction.Search(target) else AiAction.None
            actionRaw.startsWith("abrir") || actionRaw.startsWith("achar") ->
                if (target.isNotBlank()) AiAction.Open(target) else AiAction.None
            else -> AiAction.None
        }
        return AiAssistantReply(answer, action)
    }

    /**
     * Pedido claro reconhecido sem gastar IA (reserva se a IA falhar ou
     * responder fora do formato). Null = conversa/pergunta comum.
     */
    fun localAction(request: String): AiAction? {
        val norm = TutorialLogic.normalize(request).trim().trimEnd('.', '!', '?')
        fun after(vararg prefixes: String): String? {
            for (prefix in prefixes) {
                val idx = norm.indexOf(prefix)
                if (idx >= 0) {
                    val target = request.substring(
                        minOf(request.length, idx + prefix.length))
                        .trim().trim(':', '"', ' ')
                        .removePrefix("de ").removePrefix("do ").removePrefix("da ")
                        .removePrefix("a categoria ").removePrefix("categoria ")
                        .trim()
                    if (target.isNotBlank()) return target
                }
            }
            return null
        }
        if (listOf("mapeia", "mapear", "monta um curso", "montar um curso",
                "monta o curso", "cria um curso", "criar um curso",
                "mapeamento").any { norm.contains(it) }) {
            after("mapeia a categoria", "mapear a categoria", "mapeia", "mapear",
                "monta um curso de", "montar um curso de", "monta o curso de",
                "cria um curso de", "criar um curso de", "curso de")
                ?.let { return AiAction.MapCategory(it) }
        }
        if (norm.contains("topico") &&
            listOf("gera", "gerar", "cria", "criar", "faz", "fazer")
                .any { norm.contains(it) }) return AiAction.GenerateTopics
        if (listOf("pesquisa", "pesquisar", "busca", "buscar", "procura",
                "procurar").any { norm.startsWith(it) }) {
            after("pesquisa videos de", "pesquisa", "pesquisar", "busca",
                "buscar", "procura", "procurar")?.let { return AiAction.Search(it) }
        }
        if (listOf("abre", "abrir", "acha", "achar", "encontra", "encontrar")
                .any { norm.startsWith(it) }) {
            after("abre o curso de", "abre a aula de", "abre", "abrir",
                "acha a aula de", "acha", "achar", "encontra", "encontrar")
                ?.let { return AiAction.Open(it) }
        }
        return null
    }

    /**
     * Mapeamento da categoria principal do início ao fim: a IA monta a
     * árvore completa do campo, do primeiro fundamento ao nível mais
     * avançado, com o que vem antes, depois e ao lado, sem buraco.
     */
    fun buildCategoryPrompt(category: String,
                            existingPlan: CoursePlan? = null): String = buildString {
        append("Faça o MAPEAMENTO COMPLETO da categoria principal ")
        append("\"$category\", do início ao fim, em português.\n")
        append("Primeiro identifique o ASSUNTO MAIOR acima de \"$category\": se ")
        append("for uma ferramenta, programa, instrumento ou subtema, o curso é o ")
        append("campo maior acima dele, com os assuntos irmãos ao lado. Nunca ")
        append("junte coisas diferentes num título só com barra: o título é UM ")
        append("assunto maior e cada coisa diferente vira um ramo separado ")
        append("dentro dele (ex.: o curso é Música; Produção Musical e Home ")
        append("Studio são ramos separados, e FL Studio fica dentro de ")
        append("Produção Musical > DAWs, ao lado das outras DAWs).\n")
        append("Monte um CURSO DE VERDADE, completo e sem limite pequeno: do ")
        append("primeiro fundamento (o que a pessoa precisa antes de tudo) até o ")
        append("nível mais avançado/profissional, cobrindo o campo inteiro sem ")
        append("buraco e sem lacuna — pré-requisitos antes, ramos irmãos ao lado, ")
        append("próximos passos depois. Pode passar de 100 aulas; use quantos ")
        append("ramos, módulos e aulas a matéria pedir (geralmente 4 a 10 aulas ")
        append("por módulo, mais se necessário), cada aula com nome específico ")
        append("do conteúdo, nada de aula genérica para encher, na ordem de ")
        append("aprendizado do básico ao avançado.\n")
        if (existingPlan != null) {
            append("Este curso já existe no aparelho: em CURSO responda exatamente ")
            append("\"${CourseLogic.cleanCourseTitle(existingPlan.title)}\", reuse a ")
            append("árvore dele e COMPLETE o mapeamento do início ao fim, ")
            append("acrescentando os ramos/módulos/aulas que faltam sem apagar nem ")
            append("resumir o que já existe (")
            append("${existingPlan.modules.sumOf { it.lessons.size }} aulas já guardadas; ")
            append("resumo abaixo para caber no pedido):\n")
            existingPlan.modules.forEachIndexed { mi, m ->
                val path = existingPlan.moduleBranchPaths.getOrNull(mi).orEmpty()
                val prefix = (path + m.title).joinToString(" > ")
                val shown = m.lessons.take(4).joinToString("; ") { it.title }
                val rest = if (m.lessons.size > 4)
                    "; ... (+${m.lessons.size - 4} aulas guardadas)" else ""
                append("- $prefix: $shown$rest\n")
            }
        }
        append("\nResponda SOMENTE neste formato exato, sem texto fora dele:\n")
        append("CURSO: nome curto do assunto maior (UM assunto só, sem barra)\n")
        append("ESTRUTURA:\n")
        append("- Ramo anterior > Módulo: Aula um; Aula dois\n")
        append("- Ramo principal > Sub-ramo > Primeiros passos: Aula três; Aula quatro\n")
        append("- Ramo principal > Sub-ramo > Assunto seguinte: Aula cinco; Aula seis\n")
        append("- Ramo irmão > Módulo: Aula sete; Aula oito\n")
        append("- Ramo posterior > Módulo avançado: Aula nove; Aula dez\n")
        append("Cada linha é o caminho ramo > sub-ramo > módulo; nome de ")
        append("ramo/módulo é o assunto (\"Ritmo e batida\"), nunca \"Módulo 1\".")
    }

    /**
     * Lê o mapeamento da IA (CURSO + ESTRUTURA em árvore), tolerando
     * markdown/acentos. Null = nada utilizável; nada do que existe é apagado.
     */
    fun parseCategoryPlan(text: String, fallbackTitle: String = ""): CoursePlan? {
        var course = ""
        var branches = listOf<PlannedBranch>()
        var section = ""
        for (raw in text.lines()) {
            val line = raw.trim().trim('*', '#', '`', ' ')
                .replace(Regex("^[-•]\\s*"), "").trim()
            if (line.isEmpty()) continue
            val norm = TutorialLogic.normalize(line).trimEnd(':')
            when {
                norm == "estrutura" -> { section = "estrutura"; continue }
                norm == "topicos" || norm == "capitulos" -> { section = "topicos"; continue }
            }
            if (norm.startsWith("curso:")) {
                course = line.substringAfter(':').trim().trim('*', '`', '"', ' ')
                continue
            }
            if (section == "estrutura" && line.contains(':')) {
                val segments = line.substringBefore(':').split('>', '›', '»')
                    .map { CourseLogic.cleanBranchTitle(it.trim().trim('*', '`', ' ')) }
                    .filter { it.isNotEmpty() }
                if (segments.isEmpty()) continue
                val modTitle = CourseLogic.cleanModuleTitle(segments.last())
                val path = segments.dropLast(1)
                val lessons = line.substringAfter(':').split(';', ',')
                    .map { CourseLogic.cleanLessonTitle(it.trim().trim('*', '`', '.', ' ')) }
                    .filter { it.length >= 2 }.distinct()
                if (lessons.isNotEmpty()) {
                    branches = insertCategoryModule(branches, path,
                        PlannedModule(modTitle,
                            lessons.map { PlannedLesson(it, AiLogic.lessonKeywords(it)) }))
                }
            }
        }
        val title = course.ifEmpty { fallbackTitle.trim() }
        if (title.isEmpty() || branches.isEmpty()) return null
        val rawPlan = CoursePlan(
            id = AiLogic.courseIdFor(title),
            title = title,
            matchKeywords = listOf(TutorialLogic.normalize(title)),
            branches = branches)
        return CourseLogic.normalizeAiPlans(listOf(rawPlan)).first()
    }

    private fun insertCategoryModule(branches: List<PlannedBranch>, path: List<String>,
                                     module: PlannedModule): List<PlannedBranch> {
        if (path.isEmpty()) {
            val rootIdx = branches.indexOfFirst { it.title.isBlank() }
            return if (rootIdx >= 0) branches.mapIndexed { i, branch ->
                if (i == rootIdx) branch.copy(modules = branch.modules + module) else branch
            } else branches + PlannedBranch("", modules = listOf(module))
        }
        val head = path.first()
        val idx = branches.indexOfFirst {
            TutorialLogic.normalize(it.title) == TutorialLogic.normalize(head)
        }
        return if (idx >= 0) branches.mapIndexed { i, branch ->
            if (i != idx) branch else if (path.size == 1)
                branch.copy(modules = branch.modules + module)
            else branch.copy(children =
                insertCategoryModule(branch.children, path.drop(1), module))
        } else branches + PlannedBranch(
            title = head,
            keywords = listOf(TutorialLogic.normalize(head)),
            modules = if (path.size == 1) listOf(module) else emptyList(),
            children = if (path.size == 1) emptyList()
                else insertCategoryModule(emptyList(), path.drop(1), module))
    }
}

/**
 * Proteção dos dados salvos (JSON principal + cópia de reserva).
 * Lógica pura, sem Android, para testar corrupção/recuperação.
 *
 * Regras: principal íntegro manda; principal corrompido cai para a
 * reserva e avisa (nunca zera em silêncio); os dois corrompidos NÃO são
 * apagados — o chamador guarda o texto corrompido à parte e avisa.
 */
object DataRecovery {
    enum class Source { PRIMARY, BACKUP, EMPTY, BOTH_CORRUPT }

    data class Result<T>(val value: T?, val source: Source) {
        /** Houve recuperação da reserva: a tela deve avisar o usuário. */
        val recoveredFromBackup: Boolean get() = source == Source.BACKUP
        /** Principal e reserva ilegíveis: nada foi apagado, mas avisar. */
        val bothCorrupt: Boolean get() = source == Source.BOTH_CORRUPT
    }

    /**
     * [parse] devolve null quando o texto está corrompido. Texto vazio/
     * ausente não é corrupção: é primeiro uso (EMPTY, sem valor).
     */
    fun <T> choose(primaryRaw: String?, backupRaw: String?,
                   parse: (String) -> T?): Result<T> {
        val primary = primaryRaw?.takeIf { it.isNotBlank() }
        val backup = backupRaw?.takeIf { it.isNotBlank() }
        if (primary == null && backup == null) return Result(null, Source.EMPTY)
        if (primary != null) parse(primary)?.let { return Result(it, Source.PRIMARY) }
        if (backup != null) parse(backup)?.let { return Result(it, Source.BACKUP) }
        // Algo existia, mas nada legível: não inventar nem apagar.
        return Result(null, Source.BOTH_CORRUPT)
    }

    /**
     * Antes de sobrescrever: a cópia de reserva só recebe o principal
     * atual se ele estiver íntegro. Principal corrompido nunca contamina
     * a reserva boa.
     */
    fun <T> shouldRotateBackup(currentRaw: String?, newRaw: String,
                               parse: (String) -> T?): Boolean {
        val current = currentRaw?.takeIf { it.isNotBlank() } ?: return false
        if (current == newRaw) return false
        return parse(current) != null
    }

    /** Mesclar backup importado sem perder nada: importado vence no mesmo id. */
    fun mergeTutorials(existing: List<Tutorial>,
                       imported: List<Tutorial>): List<Tutorial> {
        val byId = LinkedHashMap<String, Tutorial>()
        for (t in existing) byId[t.id] = t
        for (t in imported) byId[t.id] = t
        // Importados primeiro (ordem do backup), depois os só-locais.
        val importedIds = imported.map { it.id }.toSet()
        return imported.map { byId.getValue(it.id) } +
            existing.filter { it.id !in importedIds }
    }

    fun mergePlans(existing: List<CoursePlan>,
                   imported: List<CoursePlan>): List<CoursePlan> {
        val byId = LinkedHashMap<String, CoursePlan>()
        for (p in existing) byId[p.id] = p
        for (p in imported) byId[p.id] = p
        val importedIds = imported.map { it.id }.toSet()
        return imported.map { byId.getValue(it.id) } +
            existing.filter { it.id !in importedIds }
    }
}
