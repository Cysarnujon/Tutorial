package com.nexus.tutorial

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import java.util.Locale

class MainActivity : Activity() {
    private val bg = Color.parseColor("#0D1526")
    private val card = Color.parseColor("#16233C")
    private val card2 = Color.parseColor("#1B2A47")
    private val accent = Color.parseColor("#3B82F6")
    private val textMain = Color.parseColor("#E8EEF7")
    private val textMuted = Color.parseColor("#9AA8BE")

    private lateinit var tutorials: MutableList<Tutorial>
    private var current: Tutorial? = null
    private lateinit var done: MutableSet<String>
    private val expanded = mutableSetOf<Int>()
    private lateinit var webView: WebView
    private lateinit var content: LinearLayout
    private lateinit var chatBox: LinearLayout
    private lateinit var questionField: EditText
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tutorials = TutorialStore.loadTutorials(this)
        done = TutorialStore.doneSet(this)
        current = tutorials.firstOrNull()
        expanded += 0
        buildUi()
        loadVideo(current, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int = 14, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun label(text: String, size: Float = 15f, color: Int = textMain, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    private fun chipButton(text: String, selected: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 13f
        setTextColor(if (selected) Color.WHITE else textMuted)
        background = rounded(if (selected) accent else card, 20, Color.parseColor("#2A3C5E"))
        setPadding(dp(14), dp(6), dp(14), dp(6))
        setOnClickListener { onClick() }
    }
    private fun iconButton(text: String, desc: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; contentDescription = desc; isAllCaps = false; textSize = 16f
        setTextColor(textMain); background = rounded(card, 12)
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(bg)
        }
        // Topo igual ao mockup
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        top.addView(label("🤖  TutorialAI Chatbot", 20f, textMain, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(iconButton("🔖", "Tutoriais salvos") { showSaved() })
        top.addView(iconButton("🕘", "Histórico") { showHistory() })
        top.addView(iconButton("⚙️", "Configurações da IA") { showAiSettings() })
        root.addView(top)

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(16))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Perguntar ao Chatbot (fixo embaixo)
        val askArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(12))
            setBackgroundColor(bg)
        }
        val askHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        askHead.addView(label("Perguntar ao Chatbot", 16f, textMain, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        askHead.addView(label("💡 Dica: pergunte 'Como resolver erro 404?'", 11f, textMuted))
        askArea.addView(askHead)
        chatBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        askArea.addView(chatBox)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, 26, Color.parseColor("#2A3C5E")); setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        row.addView(label("🤖", 16f))
        questionField = EditText(this).apply {
            hint = "Tire dúvidas sobre o vídeo ou pesquise tópicos..."
            setHintTextColor(textMuted); setTextColor(textMain); textSize = 14f
            background = null; setSingleLine(false); maxLines = 3
        }
        row.addView(questionField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(iconButton("🎙️", "Falar pergunta") { startVoice() })
        row.addView(Button(this).apply {
            text = "➤"; contentDescription = "Enviar pergunta"; isAllCaps = false
            setTextColor(Color.WHITE); background = rounded(accent, 22)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(6) }
            setOnClickListener { askChatbot() }
        })
        askArea.addView(row)
        root.addView(askArea)
        setContentView(root)
        renderContent()
    }

    private fun renderContent() {
        content.removeAllViews()
        val t = current ?: run {
            content.addView(label("Nenhum tutorial ainda. Toque em + Adicionar tutorial.", 15f, textMuted))
            content.addView(addButton()); return
        }
        // Player
        val playerBox = FrameLayout(this).apply { background = rounded(Color.BLACK, 14) }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    fullscreenView = view; fullscreenCallback = callback
                    (window.decorView as FrameLayout).addView(view,
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                override fun onHideCustomView() {
                    fullscreenView?.let { (window.decorView as FrameLayout).removeView(it) }
                    fullscreenView = null; fullscreenCallback?.onCustomViewHidden()
                }
            }
        }
        val h = (resources.displayMetrics.widthPixels - dp(32)) * 9 / 16
        playerBox.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        content.addView(playerBox)
        content.addView(label(t.title, 17f, textMain, true).apply { setPadding(0, dp(12), 0, dp(4)) })
        if (t.videoId.isEmpty()) {
            content.addView(label("Tutorial de exemplo: cole o link do YouTube em ✏️ Editar para ligar o vídeo.", 12f, textMuted))
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(4)) }
        actions.addView(chipButton("＋ Adicionar tutorial") { showAddTutorial() })
        actions.addView(chipButton("✏️ Editar capítulos") { showEditChapters() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) }
        })
        actions.addView(chipButton("↗ Abrir no YouTube") {
            if (t.videoId.isNotEmpty()) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${t.videoId}")))
            else toast("Este tutorial ainda não tem vídeo ligado.")
        }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) } })
        content.addView(actions)

        content.addView(label("Tópicos do Tutorial (Clique para pular no vídeo)", 16f, textMain, true)
            .apply { setPadding(0, dp(14), 0, dp(8)) })
        // Chips de tópicos
        val chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        t.chapters.forEachIndexed { i, c ->
            chips.addView(chipButton(c.title.take(28), i in expanded) { seekTo(c.startSeconds); expanded += i; renderContentKeepVideo() }
                .apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) } })
        }
        chipsScroll.addView(chips)
        content.addView(chipsScroll)

        // Capítulos
        t.chapters.forEachIndexed { i, c ->
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(if (i in expanded) card2 else card, 14,
                    if (i in expanded) accent else Color.parseColor("#223354"))
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(10) }
            }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(label("%02d. %s".format(i + 1, c.title), 15f, textMain, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(label("(${TutorialLogic.formatTime(c.startSeconds)})", 13f, textMuted))
            head.addView(label(if (i in expanded) "  ∧" else "  ∨", 15f, textMuted))
            head.setOnClickListener {
                seekTo(c.startSeconds)
                if (i in expanded) expanded -= i else expanded += i
                renderContentKeepVideo()
            }
            box.addView(head)
            if (i in expanded) {
                c.steps.forEachIndexed { si, step ->
                    val stepRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(6), dp(8), 0, 0)
                    }
                    stepRow.addView(label("•  Passo ${si + 1}: ${step.text}", 14f, textMain),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (step.command != null) {
                        stepRow.addView(chipButton("Copiar Comando") { copyText(step.command) })
                    }
                    box.addView(stepRow)
                }
                val key = "${t.id}:$i"
                val check = CheckBox(this).apply {
                    text = "Concluído"; setTextColor(textMain); textSize = 14f
                    isChecked = key in done
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) done += key else done -= key
                        TutorialStore.saveDone(this@MainActivity, done)
                    }
                }
                box.addView(check)
            }
            content.addView(box)
        }
    }

    private fun addButton() = chipButton("＋ Adicionar tutorial") { showAddTutorial() }

    /** Re-renderiza sem recarregar o WebView (preserva reprodução). */
    private fun renderContentKeepVideo() {
        val old = if (::webView.isInitialized) webView else null
        val parent = old?.parent as? ViewGroup
        parent?.removeView(old)
        renderContent()
        // recoloca o player antigo no lugar do novo
        val newBox = content.getChildAt(0) as? FrameLayout ?: return
        if (old != null) {
            newBox.removeAllViews()
            webView = old
            newBox.addView(old, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.widthPixels - dp(32)) * 9 / 16))
        }
    }

    private fun loadVideo(t: Tutorial?, startSeconds: Int) {
        if (!::webView.isInitialized) return
        if (t == null || t.videoId.isEmpty()) {
            webView.loadDataWithBaseURL(null,
                "<body style='background:#000;color:#9AA8BE;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100%'>" +
                "<div style='text-align:center'>▶<br>Sem vídeo ligado ainda.<br>Adicione um tutorial com link do YouTube.</div></body>",
                "text/html", "utf-8", null)
            return
        }
        val url = "https://www.youtube.com/embed/${t.videoId}?enablejsapi=1&rel=0&playsinline=1&start=$startSeconds"
        webView.loadUrl(url)
    }

    private fun seekTo(seconds: Int) {
        val t = current ?: return
        if (t.videoId.isEmpty()) { toast("Ligue um vídeo do YouTube para pular para ${TutorialLogic.formatTime(seconds)}."); return }
        val js = "document.querySelector('iframe')?.contentWindow?.postMessage(JSON.stringify({event:'command',func:'seekTo',args:[$seconds,true]}),'*');" +
            "if(window.YT&&YT.Player){} " +
            "var f=document.getElementsByTagName('iframe')[0]; if(f){f.contentWindow.postMessage('{\"event\":\"command\",\"func\":\"seekTo\",\"args\":[$seconds,true]}','*');f.contentWindow.postMessage('{\"event\":\"command\",\"func\":\"playVideo\",\"args\":[]}','*');}"
        webView.evaluateJavascript(js, null)
        // Se o embed ainda não carregou, recarrega já no tempo certo.
        if (webView.url.isNullOrEmpty() || !webView.url!!.contains(t.videoId)) loadVideo(t, seconds)
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("comando", text))
        toast("Comando copiado: $text")
    }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun addChat(who: String, text: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(if (who == "Você") card2 else card, 14)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6); bottomMargin = dp(2) }
        }
        box.addView(label(who, 11f, accent, true))
        box.addView(label(text, 14f, textMain))
        chatBox.addView(box)
        while (chatBox.childCount > 6) chatBox.removeViewAt(0)
    }

    private fun askChatbot() {
        val q = questionField.text.toString().trim()
        if (q.isEmpty()) return
        val t = current ?: run { toast("Adicione um tutorial primeiro."); return }
        questionField.setText("")
        addChat("Você", q)
        TutorialStore.addHistory(this, "${t.title} — $q")
        val provider = AiKeyStore.provider(this)
        val key = AiKeyStore.loadKey(this, provider)
        if (key.isNullOrEmpty()) {
            val local = TutorialLogic.localAnswer(t, q)
            addChat("Chatbot", local ?: "Não achei isso no conteúdo deste tutorial. " +
                "Sem chave de IA, respondo só pelo que está nos capítulos e passos. " +
                "Cole sua chave Gemini ou NVIDIA em ⚙️ para respostas mais livres.")
            return
        }
        addChat("Chatbot", "Pensando…")
        Thread {
            val answer = try { AiClient.ask(provider, key, t, q) }
            catch (e: Exception) {
                val local = TutorialLogic.localAnswer(t, q)
                (e.message ?: "A IA falhou.") + if (local != null) "\n\n$local" else ""
            }
            runOnUiThread {
                if (chatBox.childCount > 0) chatBox.removeViewAt(chatBox.childCount - 1)
                addChat("Chatbot (${if (provider == "nvidia") "NVIDIA" else "Gemini"})", answer)
            }
        }.start()
    }

    private fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("pt", "BR"))
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Pergunte sobre o tutorial")
        }
        try { startActivityForResult(intent, 42) }
        catch (e: Exception) { toast("Reconhecimento de voz não disponível neste aparelho.") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42 && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!text.isNullOrEmpty()) { questionField.setText(text); askChatbot() }
        }
    }

    private fun field(hint: String, multi: Boolean = false, initial: String = "") = EditText(this).apply {
        this.hint = hint; setText(initial); setTextColor(textMain); setHintTextColor(textMuted)
        background = rounded(card, 10); setPadding(dp(12), dp(10), dp(12), dp(10))
        if (multi) { minLines = 4; gravity = Gravity.TOP }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
    }
    private fun dialogBox(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(6)); setBackgroundColor(bg)
        views.forEach { addView(it) }
    }

    private fun showAddTutorial() {
        val titleF = field("Título do tutorial")
        val linkF = field("Link do YouTube (youtube.com/watch?v=... ou youtu.be/...)")
        val descF = field("Descrição do vídeo (opcional): colo aqui e os capítulos com tempos são detectados", true)
        val manualF = field("Capítulos manuais (opcional), um por linha:\n01:15 Título | Passo um; Passo dois \$ npm init -y", true)
        AlertDialog.Builder(this).setTitle("Adicionar tutorial")
            .setView(ScrollView(this).apply { addView(dialogBox(titleF, linkF, descF, manualF)) })
            .setPositiveButton("Salvar") { _, _ ->
                val videoId = TutorialLogic.parseYouTubeId(linkF.text.toString())
                if (videoId == null) { toast("Link do YouTube não reconhecido."); return@setPositiveButton }
                var chapters = TutorialLogic.parseManualChapters(manualF.text.toString())
                if (chapters.isEmpty()) chapters = TutorialLogic.parseChaptersFromDescription(descF.text.toString())
                if (chapters.isEmpty()) chapters = listOf(TutorialChapter("Início", 0))
                val title = titleF.text.toString().trim().ifEmpty { "Tutorial $videoId" }
                val t = Tutorial("t-${System.currentTimeMillis()}", title, videoId, chapters)
                tutorials.add(0, t); TutorialStore.saveTutorials(this, tutorials)
                current = t; expanded.clear(); expanded += 0
                renderContent(); loadVideo(t, 0)
                toast("Tutorial salvo com ${chapters.size} capítulo(s).")
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun showEditChapters() {
        val t = current ?: return
        val titleF = field("Título", initial = t.title)
        val linkF = field("Link do YouTube", initial = if (t.videoId.isEmpty()) "" else "https://www.youtube.com/watch?v=${t.videoId}")
        val chaptersF = field("Capítulos: 01:15 Título | Passo; Passo \$ comando", true,
            TutorialLogic.manualChaptersText(t.chapters))
        AlertDialog.Builder(this).setTitle("Editar tutorial")
            .setView(ScrollView(this).apply { addView(dialogBox(titleF, linkF, chaptersF)) })
            .setPositiveButton("Salvar") { _, _ ->
                val videoId = TutorialLogic.parseYouTubeId(linkF.text.toString()) ?: t.videoId
                val updated = t.copy(
                    title = titleF.text.toString().trim().ifEmpty { t.title },
                    videoId = videoId,
                    chapters = TutorialLogic.parseManualChapters(chaptersF.text.toString()).ifEmpty { t.chapters })
                val idx = tutorials.indexOfFirst { it.id == t.id }
                if (idx >= 0) tutorials[idx] = updated
                TutorialStore.saveTutorials(this, tutorials)
                current = updated; renderContent(); loadVideo(updated, 0)
            }
            .setNeutralButton("Excluir") { _, _ ->
                tutorials.removeAll { it.id == t.id }
                if (tutorials.isEmpty()) tutorials += TutorialLogic.sampleTutorial()
                TutorialStore.saveTutorials(this, tutorials)
                current = tutorials.first(); expanded.clear(); expanded += 0
                renderContent(); loadVideo(current, 0)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun showSaved() {
        val names = tutorials.map { it.title }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Tutoriais salvos")
            .setItems(names) { _, which ->
                current = tutorials[which]; expanded.clear(); expanded += 0
                renderContent(); loadVideo(current, 0)
            }
            .setPositiveButton("＋ Adicionar") { _, _ -> showAddTutorial() }
            .setNegativeButton("Fechar", null).show()
    }

    private fun showHistory() {
        val h = TutorialStore.history(this)
        AlertDialog.Builder(this).setTitle("Histórico de perguntas")
            .setMessage(if (h.isEmpty()) "Nenhuma pergunta ainda." else h.joinToString("\n\n"))
            .setPositiveButton("Fechar", null).show()
    }

    private fun showAiSettings() {
        var provider = AiKeyStore.provider(this)
        val info = label("Uma IA por vez. A chave fica criptografada só neste aparelho.", 13f, textMuted)
        val toggleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val keyF = field("Cole a chave da IA ativa")
        lateinit var geminiBtn: Button; lateinit var nvidiaBtn: Button
        fun refresh() {
            geminiBtn.text = (if (provider == "gemini") "● " else "○ ") + "Gemini"
            nvidiaBtn.text = (if (provider == "nvidia") "● " else "○ ") + "NVIDIA"
            val has = !AiKeyStore.loadKey(this, provider).isNullOrEmpty()
            keyF.hint = if (has) "Chave salva (cole outra para trocar)" else "Cole a chave da IA ativa"
        }
        geminiBtn = chipButton("Gemini") { provider = "gemini"; refresh() }
        nvidiaBtn = chipButton("NVIDIA") { provider = "nvidia"; refresh() }
        toggleRow.addView(geminiBtn); toggleRow.addView(nvidiaBtn.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) }
        })
        refresh()
        AlertDialog.Builder(this).setTitle("⚙️ IA do chatbot")
            .setView(dialogBox(info, toggleRow, keyF,
                label("Gemini: aistudio.google.com/apikey\nNVIDIA: build.nvidia.com → Generate API Key", 12f, textMuted)))
            .setPositiveButton("Salvar") { _, _ ->
                AiKeyStore.setProvider(this, provider)
                val k = keyF.text.toString().trim()
                if (k.isNotEmpty()) AiKeyStore.saveKey(this, provider, k)
                toast("IA ativa: ${if (provider == "nvidia") "NVIDIA" else "Gemini"}")
            }
            .setNeutralButton("Apagar chave") { _, _ ->
                AiKeyStore.deleteKey(this, provider); toast("Chave apagada.")
            }
            .setNegativeButton("Cancelar", null).show()
    }

    override fun onBackPressed() {
        if (fullscreenView != null) { webView.webChromeClient?.onHideCustomView(); return }
        super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
