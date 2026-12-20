package com.nexus.tutorial

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Tutoriais, progresso e histórico salvos só no aparelho (SharedPreferences + JSON). */
object TutorialStore {
    private const val PREFS = "tutorialai"

    // Salvar serializava a árvore inteira (211+ aulas) na thread
    // principal a cada toque. Agora a escrita roda numa fila única fora
    // da tela, na ordem dos pedidos, com cópia do que foi salvo: nada se
    // perde e a tela não trava esperando JSON.
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun loadTutorials(ctx: Context): MutableList<Tutorial> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tutorials", null)
        if (raw.isNullOrEmpty()) return mutableListOf(TutorialLogic.sampleTutorial())
        return try {
            val arr = JSONArray(raw); val out = mutableListOf<Tutorial>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i); val chs = mutableListOf<TutorialChapter>()
                val ca = o.optJSONArray("chapters") ?: JSONArray()
                for (j in 0 until ca.length()) {
                    val c = ca.getJSONObject(j); val steps = mutableListOf<TutorialStep>()
                    val sa = c.optJSONArray("steps") ?: JSONArray()
                    for (k in 0 until sa.length()) {
                        val s = sa.getJSONObject(k)
                        steps += TutorialStep(s.optString("text"), s.optString("command").ifEmpty { null })
                    }
                    chs += TutorialChapter(c.optString("title"), c.optInt("start"), steps,
                        c.optBoolean("skip", TutorialLogic.isSkipChapterTitle(c.optString("title"))),
                        c.optInt("end", -1))
                }
                // "topic"/"branchTitle" não existem nos salvos antigos: viram ""
                // e o lugar na árvore é achado pelo título, sem perder nada.
                out += Tutorial(o.optString("id"), o.optString("title"), o.optString("videoId"), chs,
                    o.optString("topic"), o.optString("courseId"),
                    o.optString("branchTitle"),
                    o.optString("moduleTitle"), o.optString("lessonTitle"),
                    o.optString("topicsSource"))
            }
            if (out.isEmpty()) mutableListOf(TutorialLogic.sampleTutorial())
            else out.map {
                // Exemplo salvo por versão antiga: sem vídeo ou com o vídeo que
                // deu erro 152-4 no aparelho -> troca pelo vídeo atual do exemplo.
                if (it.id == "exemplo-node-express" &&
                    (it.videoId.isEmpty() || it.videoId == "Ck6jeo-aKPU"))
                    it.copy(videoId = TutorialLogic.sampleTutorial().videoId) else it
            }.toMutableList()
        } catch (e: Exception) { mutableListOf(TutorialLogic.sampleTutorial()) }
    }

    fun saveTutorials(ctx: Context, list: List<Tutorial>) {
        val snapshot = list.toList()
        val appCtx = ctx.applicationContext
        io.execute { saveTutorialsNow(appCtx, snapshot) }
    }

    private fun saveTutorialsNow(ctx: Context, list: List<Tutorial>) {
        val arr = JSONArray()
        for (t in list) {
            val o = JSONObject().put("id", t.id).put("title", t.title).put("videoId", t.videoId)
                .put("topic", t.topic).put("courseId", t.courseId)
                .put("branchTitle", t.branchTitle)
                .put("moduleTitle", t.moduleTitle).put("lessonTitle", t.lessonTitle)
                .put("topicsSource", t.topicsSource)
            val ca = JSONArray()
            for (c in t.chapters) {
                val co = JSONObject().put("title", c.title).put("start", c.startSeconds)
                    .put("skip", c.skip).put("end", c.endSeconds)
                val sa = JSONArray()
                for (s in c.steps) sa.put(JSONObject().put("text", s.text).put("command", s.command ?: ""))
                ca.put(co.put("steps", sa))
            }
            arr.put(o.put("chapters", ca))
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("tutorials", arr.toString()).apply()
    }

    fun doneSet(ctx: Context): MutableSet<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("done", emptySet())!!.toMutableSet()

    fun saveDone(ctx: Context, done: Set<String>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet("done", done).apply()
    }

    fun history(ctx: Context): MutableList<String> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("history", "") ?: ""
        return raw.lines().filter { it.isNotBlank() }.toMutableList()
    }

    fun addHistory(ctx: Context, entry: String) {
        val h = history(ctx); h.add(0, entry)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("history", h.take(50).joinToString("\n")).apply()
    }

    /**
     * Árvores de curso geradas pela IA, guardadas para reusar/expandir no
     * campo. Formato antigo (só "modules", sem ramos) continua lendo:
     * vira ramo sem título e a migração põe os módulos no ramo certo da
     * árvore do assunto maior, sem perder vídeo/capítulos/concluído.
     */
    fun loadAiPlans(ctx: Context): MutableList<CoursePlan> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("ai_courses", null)
        if (raw.isNullOrEmpty()) return mutableListOf()
        return try {
            val arr = JSONArray(raw); val out = mutableListOf<CoursePlan>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val match = mutableListOf<String>()
                val ka = o.optJSONArray("matchKeywords") ?: JSONArray()
                for (n in 0 until ka.length()) match += ka.optString(n)
                val branchesArray = o.optJSONArray("branches")
                val branches = if (branchesArray != null) {
                    (0 until branchesArray.length()).map {
                        branchFromJson(branchesArray.getJSONObject(it))
                    }
                } else {
                    listOf(PlannedBranch("",
                        modules = modulesFromJson(o.optJSONArray("modules"))))
                }
                out += CoursePlan(o.optString("id"), o.optString("title"), match, branches)
            }
            out
        } catch (e: Exception) { mutableListOf() }
    }

    private fun modulesFromJson(ma: JSONArray?): List<PlannedModule> {
        if (ma == null) return emptyList()
        val modules = mutableListOf<PlannedModule>()
        for (j in 0 until ma.length()) {
            val m = ma.getJSONObject(j); val lessons = mutableListOf<PlannedLesson>()
            val la = m.optJSONArray("lessons") ?: JSONArray()
            for (k in 0 until la.length()) {
                val l = la.getJSONObject(k)
                val kw = mutableListOf<String>()
                val ka = l.optJSONArray("keywords") ?: JSONArray()
                for (n in 0 until ka.length()) kw += ka.optString(n)
                lessons += PlannedLesson(l.optString("title"), kw)
            }
            modules += PlannedModule(m.optString("title"), lessons)
        }
        return modules
    }

    private fun branchFromJson(o: JSONObject): PlannedBranch {
        val keywords = mutableListOf<String>()
        val ka = o.optJSONArray("keywords") ?: JSONArray()
        for (n in 0 until ka.length()) keywords += ka.optString(n)
        val children = mutableListOf<PlannedBranch>()
        val ca = o.optJSONArray("children") ?: JSONArray()
        for (n in 0 until ca.length()) children += branchFromJson(ca.getJSONObject(n))
        return PlannedBranch(o.optString("title"), keywords,
            modulesFromJson(o.optJSONArray("modules")), children)
    }

    private fun modulesToJson(modules: List<PlannedModule>): JSONArray {
        val ma = JSONArray()
        for (m in modules) {
            val la = JSONArray()
            for (l in m.lessons) la.put(JSONObject().put("title", l.title)
                .put("keywords", JSONArray(l.keywords)))
            ma.put(JSONObject().put("title", m.title).put("lessons", la))
        }
        return ma
    }

    private fun branchToJson(branch: PlannedBranch): JSONObject {
        val ca = JSONArray()
        for (child in branch.children) ca.put(branchToJson(child))
        return JSONObject().put("title", branch.title)
            .put("keywords", JSONArray(branch.keywords))
            .put("modules", modulesToJson(branch.modules))
            .put("children", ca)
    }

    fun saveAiPlans(ctx: Context, plans: List<CoursePlan>) {
        val snapshot = plans.toList()
        val appCtx = ctx.applicationContext
        io.execute { saveAiPlansNow(appCtx, snapshot) }
    }

    private fun saveAiPlansNow(ctx: Context, plans: List<CoursePlan>) {
        val arr = JSONArray()
        for (p in plans) {
            val ba = JSONArray()
            for (b in p.branches) ba.put(branchToJson(b))
            arr.put(JSONObject().put("id", p.id).put("title", p.title)
                .put("matchKeywords", JSONArray(p.matchKeywords))
                .put("branches", ba))
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("ai_courses", arr.toString()).apply()
    }
}

/** Chave de IA criptografada (AES-GCM, AndroidKeyStore), só no aparelho. Uma IA por vez. */
object AiKeyStore {
    private const val PREFS = "tutorialai_ai"
    private const val ALIAS = "tutorialai_key"

    fun provider(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("provider", "gemini") ?: "gemini"

    fun setProvider(ctx: Context, p: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("provider", p).apply()
    }

    fun saveKey(ctx: Context, provider: String, key: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val data = cipher.iv + cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("key_$provider", Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }

    fun loadKey(ctx: Context, provider: String): String? {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("key_$provider", null) ?: return null
        return try {
            val data = Base64.decode(raw, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
            String(cipher.doFinal(data.copyOfRange(12, data.size)), Charsets.UTF_8)
        } catch (e: Exception) { null }
    }

    fun deleteKey(ctx: Context, provider: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("key_$provider").apply()
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }
}

/** Legenda pública buscada: transcrição com tempos + descrição, se houver. */
data class TranscriptFetch(
    val segments: List<CaptionSegment>,
    val languageCode: String,
    val automatic: Boolean,
    val description: String = ""
)

/**
 * Busca a legenda/transcrição PÚBLICA do vídeo, sem chave e sem baixar
 * áudio: faixas listadas pelo player (legenda manual do criador ou
 * automática do YouTube) e o texto com tempos. Só funciona quando o
 * vídeo tem legenda pública acessível; sem legenda, com legenda
 * desligada, privado ou com bloqueio de idade/login, retorna null e os
 * tópicos caem no estimado por título/descrição, com aviso na tela.
 * Bloqueante; chamar fora da thread principal.
 */
object CaptionClient {
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    fun fetchTranscript(videoId: String): TranscriptFetch? {
        if (videoId.isBlank()) return null
        var description = ""
        val tracks = mutableListOf<CaptionTrack>()
        // Player público: lista as faixas de legenda e a descrição.
        for (client in listOf("ANDROID" to "19.09.37", "WEB" to "2.20240726.00.00",
                "IOS" to "19.09.3")) {
            val json = playerResponse(videoId, client.first, client.second) ?: continue
            if (description.isBlank())
                description = CaptionLogic.parseShortDescription(json)
            tracks += CaptionLogic.parseCaptionTracks(json)
            if (tracks.isNotEmpty()) break
        }
        // Reserva: lista timedtext antiga.
        if (tracks.isEmpty()) {
            get("https://www.youtube.com/api/timedtext?v=$videoId&type=list")
                ?.let { tracks += CaptionLogic.parseTimedTextTrackList(it, videoId) }
        }
        val track = CaptionLogic.chooseTrack(tracks.distinctBy { it.baseUrl })
            ?: return null
        // Texto da faixa escolhida, nos formatos públicos com tempos.
        for (fmt in listOf("json3", "srv3", "vtt", "")) {
            val url = if (fmt.isEmpty()) track.baseUrl
                else track.baseUrl + (if (track.baseUrl.contains('?')) "&" else "?") +
                    "fmt=$fmt"
            val raw = get(url) ?: continue
            val segments = CaptionLogic.parseTranscript(raw)
            if (segments.isNotEmpty())
                return TranscriptFetch(segments, track.languageCode,
                    track.automatic, description)
        }
        return null
    }

    private fun playerResponse(videoId: String, clientName: String,
                               clientVersion: String): String? = try {
        val body = JSONObject()
            .put("context", JSONObject().put("client", JSONObject()
                .put("clientName", clientName)
                .put("clientVersion", clientVersion)
                .put("hl", "pt").put("gl", "BR")
                .put("androidSdkVersion", 30)))
            .put("videoId", videoId)
            .put("playbackContext", JSONObject().put("contentPlaybackContext",
                JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
            .put("racyCheckOk", true).put("contentCheckOk", true)
        val conn = URL("https://www.youtube.com/youtubei/v1/player")
            .openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 10000; conn.readTimeout = 15000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", UA)
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode in 200..299)
            conn.inputStream.bufferedReader().readText() else null
    } catch (e: Exception) { null }

    private fun get(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000; conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
        if (conn.responseCode in 200..299)
            conn.inputStream.bufferedReader().readText()
                .takeIf { it.isNotBlank() } else null
    } catch (e: Exception) { null }
}

object AiClient {
    /** Chamada bloqueante; chamar fora da thread principal. Retorna texto ou lança com mensagem honesta. */
    fun ask(provider: String, key: String, tutorial: Tutorial, question: String): String {
        val context = buildString {
            append("Você é o chatbot do tutorial \"${tutorial.title}\". Responda em português, curto, ")
            append("baseado nos capítulos e passos abaixo. Se não estiver no conteúdo, diga isso.\n")
            for (c in tutorial.chapters) {
                append("[${TutorialLogic.formatTime(c.startSeconds)}] ${c.title}\n")
                for (s in c.steps) append("- ${s.text}${s.command?.let { " (comando: $it)" } ?: ""}\n")
            }
            append("\nPergunta: $question")
        }
        return if (provider == "nvidia") askNvidia(key, context) else askGemini(key, context)
    }

    /** Testa a chave com um pedido mínimo. Bloqueante; fora da thread principal. */
    fun testKey(provider: String, key: String) {
        val text = if (provider == "nvidia") askNvidia(key, "Responda só: ok")
            else askGemini(key, "Responda só: ok")
        if (text.isBlank()) throw RuntimeException("A IA não retornou texto.")
    }

    /**
     * IA reconhece o vídeo e faz os tópicos + a hierarquia do curso.
     * Bloqueante; fora da thread principal. Lança com mensagem honesta e curta.
     */
    fun recognize(provider: String, key: String, tutorial: Tutorial,
                  description: String = "",
                  existingPlan: CoursePlan? = null,
                  transcript: String = ""): AiRecognition {
        val prompt = AiLogic.buildPrompt(tutorial, description, existingPlan, transcript)
        // Curso completo pode passar de 100 aulas: saída longa e mais
        // tempo de espera, para a estrutura não vir cortada no meio.
        val text = if (provider == "nvidia") askNvidia(key, prompt, 16384, 120000)
            else askGemini(key, prompt, 16384, 120000)
        return AiLogic.parseRecognition(text)
            ?: throw RuntimeException("A IA não retornou tópicos utilizáveis. Tente de novo.")
    }

    /** Conversa livre com a IA (ícone de IA). Bloqueante; fora da thread principal. */
    fun chat(provider: String, key: String, prompt: String): String =
        if (provider == "nvidia") askNvidia(key, prompt) else askGemini(key, prompt)

    /**
     * IA mapeia a categoria principal do início ao fim: árvore completa
     * do campo, sem buraco, podendo passar de 100 aulas. Bloqueante;
     * fora da thread principal. Lança com mensagem honesta e curta.
     */
    fun mapCategory(provider: String, key: String, category: String,
                    existingPlan: CoursePlan? = null): CoursePlan {
        val prompt = AiAssistantLogic.buildCategoryPrompt(category, existingPlan)
        val text = if (provider == "nvidia") askNvidia(key, prompt, 16384, 120000)
            else askGemini(key, prompt, 16384, 120000)
        return AiAssistantLogic.parseCategoryPlan(text, category)
            ?: throw RuntimeException(
                "A IA não retornou um mapeamento utilizável. Tente de novo.")
    }

    /** Gera tópicos/passos para uma pesquisa sem vídeo. Bloqueante; fora da thread principal. */
    fun generateChapters(provider: String, key: String, query: String): List<TutorialChapter> {
        val prompt = "Monte um tutorial passo a passo detalhado em português sobre: $query\n" +
            "Responda SOMENTE com 4 a 8 linhas neste formato exato, uma por capítulo:\n" +
            "MM:SS Título do capítulo | Passo concreto um; Passo concreto dois \$ comando (se houver)\n" +
            "Cada capítulo com 3 a 6 passos concretos e detalhados do que fazer: ação exata, " +
            "onde clicar/abrir, o que digitar ou configurar, valor ou ajuste usado e resultado " +
            "esperado. Nada de passo vago como \"assista\" ou \"configure\" sem dizer como; " +
            "comandos, códigos, atalhos e valores depois de \$, um por passo. " +
            "Tempos crescentes começando em 00:00. Sem texto fora das linhas."
        val text = if (provider == "nvidia") askNvidia(key, prompt) else askGemini(key, prompt)
        val chapters = TutorialLogic.parseManualChapters(text)
        if (chapters.isEmpty()) throw RuntimeException("A IA não retornou tópicos utilizáveis.")
        return chapters
    }

    private fun post(url: String, headers: Map<String, String>, body: JSONObject,
                     readTimeoutMs: Int = 30000): JSONObject {
        try { return postOrThrow(url, headers, body, readTimeoutMs) }
        catch (e: RuntimeException) { throw e }
        catch (e: Exception) {
            throw RuntimeException("Sem internet ou a IA não respondeu. Tente de novo.")
        }
    }

    private fun postOrThrow(url: String, headers: Map<String, String>, body: JSONObject,
                            readTimeoutMs: Int = 30000): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 20000
        conn.readTimeout = readTimeoutMs
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) throw RuntimeException(
            when (code) {
                429 -> "A IA bateu no limite gratuito por agora. Tente de novo mais tarde."
                400, 401, 403 -> "A chave foi recusada ($code). Confira a chave nas configurações."
                404 -> "Modelo não encontrado (404)."
                else -> "A IA respondeu erro $code."
            })
        return JSONObject(text)
    }

    private fun askGemini(key: String, prompt: String,
                          maxOutputTokens: Int? = null,
                          readTimeoutMs: Int = 30000): String {
        val body = JSONObject().put("contents", JSONArray().put(
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
        if (maxOutputTokens != null) body.put("generationConfig",
            JSONObject().put("maxOutputTokens", maxOutputTokens))
        val json = post(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
            mapOf("x-goog-api-key" to key), body, readTimeoutMs)
        return json.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
            ?.optString("text")?.takeIf { it.isNotBlank() }
            ?: throw RuntimeException("A IA não retornou texto.")
    }

    private fun askNvidia(key: String, prompt: String,
                          maxOutputTokens: Int? = null,
                          readTimeoutMs: Int = 30000): String {
        val body = JSONObject()
            .put("model", "nvidia/nemotron-3.5-lightning-30b-a3b")
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        if (maxOutputTokens != null) body.put("max_tokens", maxOutputTokens)
        val json = post("https://integrate.api.nvidia.com/v1/chat/completions",
            mapOf("Authorization" to "Bearer $key"), body, readTimeoutMs)
        return json.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content")?.takeIf { it.isNotBlank() }
            ?: throw RuntimeException("A IA não retornou texto.")
    }
}
