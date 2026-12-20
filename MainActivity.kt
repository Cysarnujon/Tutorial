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
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import java.util.Locale

class MainActivity : Activity() {
    private val bg = Color.parseColor("#0D1526")
    private val card = Color.parseColor("#16233C")
    private val card2 = Color.parseColor("#1B2A47")
    private val stroke = Color.parseColor("#2A3C5E")
    private val accent = Color.parseColor("#3B82F6")
    private val textMain = Color.parseColor("#E8EEF7")
    private val textMuted = Color.parseColor("#9AA8BE")

    private lateinit var tutorials: MutableList<Tutorial>
    private var current: Tutorial? = null
    private lateinit var done: MutableSet<String>
    private val expanded = mutableSetOf<Int>()
    private lateinit var webView: WebView
    private lateinit var playerTitle: TextView
    private lateinit var playerFallback: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var chatBox: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var questionField: EditText
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var onHome = true
    private var voiceForSearch = false
    private lateinit var searchField: EditText
    private lateinit var homeStatus: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tutorials = TutorialStore.loadTutorials(this)
        done = TutorialStore.doneSet(this)
        // Abre na tela inicial; resultado só depois da pesquisa.
        showHome()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int = 12, strokeColor: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }
    private fun label(text: String, size: Float = 13f, color: Int = textMain, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            includeFontPadding = false
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    private fun oneLine(tv: TextView) = tv.apply {
        setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
    }
    /** Botão compacto: sem a altura mínima gigante do Button padrão. */
    private fun smallButton(text: String, size: Float = 12f, selected: Boolean = false, onClick: () -> Unit) =
        Button(this).apply {
            this.text = text; isAllCaps = false; textSize = size; includeFontPadding = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            stateListAnimator = null
            setTextColor(if (selected) Color.WHITE else textMuted)
            background = rounded(if (selected) accent else card, 16, stroke)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { onClick() }
        }
    private fun icon(kind: IconKind, sizeDp: Int, tint: Int = Color.parseColor("#C7D2E4")) =
        IconView(this, kind, tint).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
    private fun iconButton(kind: IconKind, desc: String, boxed: Boolean = true, onClick: () -> Unit) =
        FrameLayout(this).apply {
            contentDescription = desc; isClickable = true; isFocusable = true
            background = if (boxed) rounded(card, 10, stroke) else null
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(4) }
            addView(IconView(this@MainActivity, kind).apply {
                layoutParams = FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER)
            })
            setOnClickListener { onClick() }
        }
    /** Chip compacto com ícone desenhado + texto (sem emoji). */
    private fun iconChip(kind: IconKind, text: String, size: Float = 12.5f,
                         filled: Boolean = false, onClick: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            background = rounded(if (filled) accent else card, 17, if (filled) accent else stroke)
            setPadding(dp(12), 0, dp(13), 0)
            addView(icon(kind, 16, if (filled) Color.WHITE else textMain))
            addView(oneLine(label(text, size, if (filled) Color.WHITE else textMain))
                .apply { setPadding(dp(6), 0, 0, 0) })
            setOnClickListener { onClick() }
        }

    private fun rootLayout(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(bg)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            WindowInsets.CONSUMED
        }
        return root
    }

    /** Topo compacto: robô + título numa linha. Inicial: pessoa/histórico. Resultado: salvos/histórico/menu. */
    private fun topBar(home: Boolean): LinearLayout {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        if (!home) top.addView(iconButton(IconKind.BACK, "Voltar para a tela inicial", boxed = false) { showHome() }
            .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = 0 })
        top.addView(FrameLayout(this).apply {
            background = rounded(card2, 9, stroke)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            addView(IconView(this@MainActivity, IconKind.ROBOT).apply {
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            })
        })
        top.addView(oneLine(label("TutorialAI Chatbot", 17f, textMain, true)).apply {
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (home) {
            top.addView(iconButton(IconKind.PERSON, "Salvos e configurações", boxed = false) { showProfileMenu() })
            top.addView(iconButton(IconKind.HISTORY, "Histórico", boxed = false) { showHistory() })
        } else {
            top.addView(iconButton(IconKind.BOOKMARK, "Tutoriais salvos") { showSaved() })
            top.addView(iconButton(IconKind.HISTORY, "Histórico") { showHistory() })
            val menuBtn = iconButton(IconKind.MORE, "Mais opções", boxed = false) { }
            menuBtn.setOnClickListener { showMenu(menuBtn) }
            top.addView(menuBtn)
        }
        return top
    }

    private fun showProfileMenu() {
        AlertDialog.Builder(this).setTitle("TutorialAI")
            .setItems(arrayOf("Tutoriais salvos", "Adicionar tutorial", "IA do chatbot")) { _, which ->
                when (which) { 0 -> showSaved(); 1 -> showAddTutorial(); else -> showAiSettings() }
            }.setNegativeButton("Fechar", null).show()
    }

    /** Tela inicial igual à foto: resultado só aparece depois da pesquisa. */
    private fun showHome() {
        onHome = true
        if (::webView.isInitialized) webView.loadUrl("about:blank")
        val root = rootLayout()
        root.addView(topBar(home = true))

        val center = LinearLayout(this).apply {
            // Bloco centralizado verticalmente entre o topo e a barra de pesquisa.
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(24), dp(10), dp(24), dp(10))
        }
        // Robô azul redondo desenhado em Canvas, com brilho e sparkles.
        center.addView(IconView(this, IconKind.ROBOT_BIG).apply {
            layoutParams = LinearLayout.LayoutParams(dp(138), dp(138))
                .apply { topMargin = dp(14) }
        })
        center.addView(label("O que você quer\naprender hoje?", 27f, textMain, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, 0); setLineSpacing(0f, 1.12f)
        })
        center.addView(label("Aprenda com passo a passo interativo e\nvídeos do YouTube", 14f, textMuted).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0); setLineSpacing(0f, 1.2f)
        })
        val chips = listOf(
            IconKind.BULB to "Como criar API", IconKind.PYTHON to "Python",
            IconKind.PALETTE to "Figma", IconKind.BOLT to "React")
        var chipRow: LinearLayout? = null
        chips.forEachIndexed { i, (kind, chip) ->
            if (i % 2 == 0) {
                chipRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = dp(if (i == 0) 20 else 8) }
                }
                center.addView(chipRow)
            }
            chipRow!!.addView(iconChip(kind, chip, 12.5f) { search(chip) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
                    .apply { marginStart = dp(4); marginEnd = dp(4) }
            })
        }
        // Caminho honesto quando a pesquisa não casa com tutorial salvo.
        homeStatus = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = rounded(card, 14, stroke); setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(20) }
        }
        center.addView(homeStatus)
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; isFillViewport = true
        }
        scroll.addView(center)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Embaixo fixo: pesquisar ou colar link, acima dos botões do Android.
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(12))
            setBackgroundColor(bg)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, 24, accent); setPadding(dp(13), 0, dp(3), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        }
        row.addView(icon(IconKind.SEARCH, 18, textMuted))
        searchField = EditText(this).apply {
            hint = "Pesquisar ou colar link do YouTube..."
            setHintTextColor(textMuted); setTextColor(textMain); textSize = 13f
            includeFontPadding = false; background = null
            setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(8), 0, dp(4), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_SEND) {
                    search(text.toString()); true
                } else false
            }
        }
        row.addView(searchField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(iconButton(IconKind.MIC, "Pesquisar por voz", boxed = false) {
            voiceForSearch = true; startVoice()
        })
        row.addView(sendButton("Pesquisar") { search(searchField.text.toString()) })
        bottom.addView(row)
        root.addView(bottom)
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun sendButton(desc: String, onClick: () -> Unit) = FrameLayout(this).apply {
        contentDescription = desc; isClickable = true; isFocusable = true
        background = rounded(accent, 19)
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(2) }
        addView(IconView(this@MainActivity, IconKind.SEND, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER)
        })
        setOnClickListener { onClick() }
    }

    /** Pesquisa da tela inicial: link abre o vídeo; texto casa com salvo ou mostra o caminho honesto. */
    private fun search(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) { toast("Pesquise um tema ou cole um link do YouTube."); return }
        val videoId = TutorialLogic.parseYouTubeId(q)
        if (videoId != null) {
            val existing = tutorials.firstOrNull { it.videoId == videoId }
            if (existing != null) { openTutorial(existing); return }
            val t = Tutorial("t-${System.currentTimeMillis()}",
                "Tutorial do YouTube", videoId,
                listOf(TutorialChapter("Início", 0, listOf(
                    TutorialStep("Assista ao vídeo e edite os capítulos no menu de opções, em Editar capítulos")))))
            tutorials.add(0, t); TutorialStore.saveTutorials(this, tutorials)
            openTutorial(t)
            fetchVideoTitle(t)
            return
        }
        val match = TutorialLogic.findMatchingTutorial(tutorials, q)
        if (match != null) { openTutorial(match); return }
        showNoMatch(q)
    }

    private fun showNoMatch(query: String) {
        if (!::homeStatus.isInitialized) return
        homeStatus.removeAllViews(); homeStatus.visibility = View.VISIBLE
        val provider = AiKeyStore.provider(this)
        val hasKey = !AiKeyStore.loadKey(this, provider).isNullOrEmpty()
        homeStatus.addView(label("Ainda não tenho um tutorial de “$query”.", 14f, textMain, true))
        homeStatus.addView(label(
            "Não vou inventar um vídeo. Escolha o caminho: buscar no YouTube e colar o link aqui, " +
            if (hasKey) "ou gerar os tópicos com a IA ativa (${if (provider == "nvidia") "NVIDIA" else "Gemini"})."
            else "ou colar sua chave Gemini/NVIDIA no ícone de pessoa, em IA do chatbot, para gerar os tópicos.",
            12.5f, textMuted).apply { setPadding(0, dp(6), 0, 0); setLineSpacing(0f, 1.2f) })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        btnRow.addView(iconChip(IconKind.PLAY, "Buscar no YouTube", 12.5f) {
            val url = "https://www.youtube.com/results?search_query=" +
                Uri.encode("$query tutorial passo a passo")
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            toast("Escolha o vídeo, copie o link e cole aqui na barra de pesquisa.")
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
        })
        if (hasKey) btnRow.addView(iconChip(IconKind.ROBOT, "Gerar tópicos com IA", 12.5f, filled = true) {
            generateWithAi(query)
        }.apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(8) }
        })
        homeStatus.addView(btnRow)
    }

    private fun generateWithAi(query: String) {
        val provider = AiKeyStore.provider(this)
        val key = AiKeyStore.loadKey(this, provider) ?: return
        homeStatus.removeAllViews()
        homeStatus.addView(label("Gerando tópicos de “$query” com a IA…", 13.5f, textMain))
        Thread {
            try {
                val chapters = AiClient.generateChapters(provider, key, query)
                runOnUiThread {
                    val t = Tutorial("t-${System.currentTimeMillis()}",
                        query.replaceFirstChar { it.uppercase() }, "", chapters)
                    tutorials.add(0, t); TutorialStore.saveTutorials(this, tutorials)
                    openTutorial(t)
                    toast("Tópicos gerados. Cole um link do YouTube no menu de opções, em Editar, para ligar o vídeo.")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    showNoMatch(query)
                    toast(e.message ?: "A IA falhou ao gerar os tópicos.")
                }
            }
        }.start()
    }

    /** Título real do vídeo colado, via oEmbed público (sem chave). */
    private fun fetchVideoTitle(t: Tutorial) {
        Thread {
            try {
                val url = java.net.URL("https://www.youtube.com/oembed?url=" +
                    java.net.URLEncoder.encode("https://www.youtube.com/watch?v=${t.videoId}", "UTF-8") +
                    "&format=json")
                val conn = url.openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000; conn.readTimeout = 8000
                if (conn.responseCode in 200..299) {
                    val title = org.json.JSONObject(
                        conn.inputStream.bufferedReader().readText()).optString("title")
                    if (title.isNotBlank()) runOnUiThread {
                        val idx = tutorials.indexOfFirst { it.id == t.id }
                        if (idx >= 0) {
                            val updated = tutorials[idx].copy(title = title)
                            tutorials[idx] = updated
                            TutorialStore.saveTutorials(this, tutorials)
                            if (current?.id == t.id) { current = updated; renderContent() }
                        }
                    }
                }
            } catch (e: Exception) { /* mantém título genérico */ }
        }.start()
    }

    private fun openTutorial(t: Tutorial) {
        current = t; expanded.clear(); expanded += 0
        showResult()
    }

    /** Tela de resultado (depois da pesquisa): player fixo + tópicos + chatbot. */
    private fun showResult() {
        onHome = false
        val root = rootLayout()
        root.addView(topBar(home = false))

        // Player FIXO no topo (não rola junto): só tópicos/capítulos rolam.
        val playerBox = FrameLayout(this).apply {
            background = rounded(Color.BLACK, 10)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, playerHeight())
                .apply { marginStart = dp(14); marginEnd = dp(14) }
        }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.domStorageEnabled = true
            setBackgroundColor(Color.BLACK)
            addJavascriptInterface(object {
                @JavascriptInterface fun onPlayerError(code: Int) {
                    runOnUiThread { showPlayerFallback(code) }
                }
            }, "Android")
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
        playerBox.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Título do vídeo sobreposto, como no mockup (sem bloquear o player).
        playerTitle = label("", 13f, Color.WHITE, true).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(8), dp(34), dp(8))
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            isClickable = false; isFocusable = false
        }
        playerBox.addView(playerTitle, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        playerBox.addView(FrameLayout(this).apply {
            contentDescription = "Abrir no YouTube"; isClickable = true; isFocusable = true
            addView(IconView(this@MainActivity, IconKind.EXTERNAL, Color.WHITE).apply {
                layoutParams = FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER)
            })
            setOnClickListener { openInYouTube() }
        }, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP or Gravity.END))
        // Capa + abrir no YouTube quando o embed é bloqueado (erro 152/150/101).
        playerFallback = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            visibility = View.GONE; setBackgroundColor(Color.parseColor("#101A2E"))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { openInYouTube() }
        }
        playerBox.addView(playerFallback, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(playerBox)

        // Área rolável: tópicos + capítulos.
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Embaixo fixo: Perguntar ao Chatbot + barra de pesquisa.
        val askArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(10))
            setBackgroundColor(bg)
        }
        val askHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        askHead.addView(oneLine(label("Perguntar ao Chatbot", 14.5f, textMain, true)))
        askHead.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, 12, stroke); setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(8) }
            addView(icon(IconKind.BULB, 13))
            addView(oneLine(label("Dica: pergunte 'Como resolver erro 404?'", 10.5f, textMuted))
                .apply { setPadding(dp(4), 0, 0, 0) })
        })
        askArea.addView(askHead)
        chatBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120))
        }
        chatScroll.addView(chatBox)
        askArea.addView(chatScroll)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, 23, stroke); setPadding(dp(11), 0, dp(3), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
                .apply { topMargin = dp(8) }
        }
        row.addView(icon(IconKind.ROBOT, 22))
        questionField = EditText(this).apply {
            hint = "Tire dúvidas sobre o vídeo ou pesquise tópicos..."
            setHintTextColor(textMuted); setTextColor(textMain); textSize = 13.5f
            includeFontPadding = false; background = null
            setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(8), 0, dp(4), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { askChatbot(); true } else false
            }
        }
        row.addView(questionField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(iconButton(IconKind.MIC, "Falar pergunta", boxed = false) { voiceForSearch = false; startVoice() })
        row.addView(sendButton("Enviar pergunta") { askChatbot() })
        askArea.addView(row)
        root.addView(askArea)
        setContentView(root)
        root.requestApplyInsets()
        renderContent()
        loadVideo(current, 0)
    }

    private fun playerHeight(): Int {
        val w = resources.displayMetrics.widthPixels - dp(28)
        val h16x9 = w * 9 / 16
        val cap = (resources.displayMetrics.heightPixels * 0.42).toInt()
        return minOf(h16x9, cap)
    }

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add("Adicionar tutorial")
            menu.add("Editar capítulos")
            menu.add("Abrir no YouTube")
            menu.add("IA do chatbot")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Adicionar tutorial" -> showAddTutorial()
                    "Editar capítulos" -> showEditChapters()
                    "Abrir no YouTube" -> openInYouTube()
                    else -> showAiSettings()
                }
                true
            }
            show()
        }
    }

    private fun openInYouTube() {
        val t = current
        if (t != null && t.videoId.isNotEmpty())
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${t.videoId}")))
        else toast("Este tutorial ainda não tem vídeo ligado.")
    }

    /** Só tópicos/capítulos: o player fixo não é recriado nem recarregado. */
    private fun renderContent() {
        content.removeAllViews()
        val t = current
        playerTitle.text = t?.title ?: ""
        if (t == null) {
            content.addView(label("Nenhum tutorial ainda. Volte e pesquise um tema ou cole um link.", 13f, textMuted))
            return
        }
        content.addView(oneLine(label(
            "Tópicos do Tutorial (Clique para pular no vídeo)", 14f, textMain, true)))
        // Chips pequenos roláveis.
        val chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        t.chapters.forEachIndexed { i, c ->
            chips.addView(smallButton(c.title.take(24), 12f, i in expanded) {
                seekTo(c.startSeconds); expanded += i; renderContent()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) }
            })
        }
        chipsScroll.addView(chips)
        content.addView(chipsScroll)

        // Capítulos compactos numerados, tempo à direita.
        t.chapters.forEachIndexed { i, c ->
            val open = i in expanded
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(if (open) card2 else card, 12, if (open) accent else stroke)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) }
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(oneLine(label("%02d. %s".format(i + 1, c.title), 14f, textMain, true)),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(label("(${TutorialLogic.formatTime(c.startSeconds)})", 12f, textMuted)
                .apply { setPadding(dp(8), 0, 0, 0) })
            head.addView(icon(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN, 17, textMuted)
                .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4) })
            head.setOnClickListener {
                seekTo(c.startSeconds)
                if (open) expanded -= i else expanded += i
                renderContent()
            }
            box.addView(head)
            if (open) {
                c.steps.forEachIndexed { si, step ->
                    val stepRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(2), dp(7), 0, 0)
                    }
                    stepRow.addView(label("•  Passo ${si + 1}: ${step.text}", 12.5f, textMain)
                        .apply { setLineSpacing(0f, 1.15f) },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (step.command != null) {
                        stepRow.addView(smallButton("Copiar Comando", 11f) { copyText(step.command) }
                            .apply {
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(28))
                                    .apply { marginStart = dp(8) }
                            })
                    }
                    box.addView(stepRow)
                }
                val key = "${t.id}:$i"
                val checkRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), dp(9), 0, 0)
                    setOnClickListener {
                        if (key in done) done -= key else done += key
                        TutorialStore.saveDone(this@MainActivity, done)
                        renderContent()
                    }
                }
                checkRow.addView(icon(
                    if (key in done) IconKind.CHECK_ON else IconKind.CHECK_OFF, 20, textMuted))
                checkRow.addView(label("Concluído", 13f, textMain).apply { setPadding(dp(6), 0, 0, 0) })
                box.addView(checkRow)
            }
            content.addView(box)
        }
    }

    private fun showPlayerFallback(code: Int) {
        if (!::playerFallback.isInitialized) return
        val t = current ?: return
        playerFallback.removeAllViews()
        playerFallback.addView(icon(IconKind.PLAY, 46, Color.WHITE))
        playerFallback.addView(label(
            "Este vídeo não toca incorporado (erro $code).\nToque para assistir no YouTube.",
            13.5f, textMain).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) })
        playerFallback.addView(smallButton("Assistir o vídeo no YouTube", 13f) { openInYouTube() }
            .apply {
                setTextColor(Color.BLACK); background = rounded(Color.WHITE, 18)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { topMargin = dp(12) }
            })
        // Capa do vídeo atrás do aviso.
        if (t.videoId.isNotEmpty()) {
            webView.loadDataWithBaseURL(null,
                "<body style='margin:0;background:#000'><img src='https://i.ytimg.com/vi/${t.videoId}/hqdefault.jpg' " +
                "style='width:100%;height:100%;object-fit:cover;opacity:.45'></body>",
                "text/html", "utf-8", null)
        }
        playerFallback.visibility = View.VISIBLE
    }

    private fun loadVideo(t: Tutorial?, startSeconds: Int) {
        if (!::webView.isInitialized) return
        playerTitle.text = t?.title ?: ""
        if (::playerFallback.isInitialized) playerFallback.visibility = View.GONE
        if (t == null || t.videoId.isEmpty()) {
            webView.loadDataWithBaseURL(null,
                "<body style='background:#000;color:#9AA8BE;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100%;margin:0'>" +
                "<div style='text-align:center;font-size:14px'>Sem vídeo ligado ainda.<br>Pesquise no YouTube ou cole um link no menu de opções, em Editar capítulos.</div></body>",
                "text/html", "utf-8", null)
            return
        }
        // IFrame API oficial: seekTo por capítulo e onError (152/150/101 = embed bloqueado).
        val html = """
            <html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>html,body{margin:0;padding:0;background:#000;height:100%}#player{width:100%;height:100%}</style>
            <script src="https://www.youtube.com/iframe_api"></script>
            </head><body><div id="player"></div>
            <script>
            var player;
            function onYouTubeIframeAPIReady(){
              player=new YT.Player('player',{videoId:'${t.videoId}',
                playerVars:{rel:0,playsinline:1,start:$startSeconds},
                events:{onError:function(e){Android.onPlayerError(e.data);}}});
            }
            function seekTo(s){if(player&&player.seekTo){player.seekTo(s,true);player.playVideo();}}
            </script></body></html>""".trimIndent()
        webView.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "utf-8", null)
    }

    private fun seekTo(seconds: Int) {
        val t = current ?: return
        if (t.videoId.isEmpty()) {
            toast("Ligue um vídeo do YouTube para pular para ${TutorialLogic.formatTime(seconds)}.")
            return
        }
        if (::playerFallback.isInitialized && playerFallback.visibility == View.VISIBLE) {
            // Embed bloqueado: abre no YouTube já no tempo do capítulo.
            startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/watch?v=${t.videoId}&t=${seconds}s")))
            return
        }
        webView.evaluateJavascript("seekTo($seconds)", null)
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
            background = rounded(if (who == "Você") card2 else card, 12)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) }
        }
        box.addView(label(who, 10.5f, accent, true))
        box.addView(label(text, 13f, textMain).apply { setPadding(0, dp(2), 0, 0) })
        chatBox.addView(box)
        while (chatBox.childCount > 6) chatBox.removeViewAt(0)
        chatScroll.visibility = View.VISIBLE
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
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
                "Cole sua chave Gemini ou NVIDIA no menu de opções, em IA do chatbot, para respostas mais livres.")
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
            if (!text.isNullOrEmpty()) {
                if (voiceForSearch) { searchField.setText(text); search(text) }
                else { questionField.setText(text); askChatbot() }
            }
        }
    }

    private fun field(hint: String, multi: Boolean = false, initial: String = "") = EditText(this).apply {
        this.hint = hint; setText(initial); setTextColor(textMain); setHintTextColor(textMuted)
        textSize = 14f; background = rounded(card, 10); setPadding(dp(12), dp(10), dp(12), dp(10))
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
                openTutorial(t)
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
                current = updated; if (onHome) openTutorial(updated) else { renderContent(); loadVideo(updated, 0) }
            }
            .setNeutralButton("Excluir") { _, _ ->
                tutorials.removeAll { it.id == t.id }
                if (tutorials.isEmpty()) tutorials += TutorialLogic.sampleTutorial()
                TutorialStore.saveTutorials(this, tutorials)
                current = null; showHome()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun showSaved() {
        val names = tutorials.map { it.title }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Tutoriais salvos")
            .setItems(names) { _, which ->
                openTutorial(tutorials[which])
            }
            .setPositiveButton("Adicionar") { _, _ -> showAddTutorial() }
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
            geminiBtn.text = "Gemini"; nvidiaBtn.text = "NVIDIA"
            geminiBtn.background = rounded(if (provider == "gemini") accent else card, 16, stroke)
            nvidiaBtn.background = rounded(if (provider == "nvidia") accent else card, 16, stroke)
            geminiBtn.setTextColor(if (provider == "gemini") Color.WHITE else textMuted)
            nvidiaBtn.setTextColor(if (provider == "nvidia") Color.WHITE else textMuted)
            val has = !AiKeyStore.loadKey(this, provider).isNullOrEmpty()
            keyF.hint = if (has) "Chave salva (cole outra para trocar)" else "Cole a chave da IA ativa"
        }
        geminiBtn = smallButton("Gemini", 13f) { provider = "gemini"; refresh() }
            .apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)) }
        nvidiaBtn = smallButton("NVIDIA", 13f) { provider = "nvidia"; refresh() }
            .apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
                    .apply { marginStart = dp(8) }
            }
        toggleRow.addView(geminiBtn); toggleRow.addView(nvidiaBtn)
        refresh()
        AlertDialog.Builder(this).setTitle("IA do chatbot")
            .setView(dialogBox(info, toggleRow, keyF,
                label("Gemini: aistudio.google.com/apikey\nNVIDIA: build.nvidia.com, Generate API Key", 12f, textMuted)))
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
        if (!onHome) { showHome(); return }
        super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}

/** Ícones desenhados em Canvas (sem emoji, sem imagem externa). Grade 24x24. */
enum class IconKind {
    ROBOT, ROBOT_BIG, PERSON, HISTORY, BOOKMARK, MORE, BACK, SEARCH, MIC, SEND,
    BULB, PYTHON, PALETTE, BOLT, PLAY, EXTERNAL, CHEVRON_UP, CHEVRON_DOWN,
    CHECK_ON, CHECK_OFF
}

class IconView(context: Context, private val kind: IconKind,
               private val tint: Int = Color.parseColor("#C7D2E4")) : View(context) {
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    private val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val s = minOf(width, height) / 24f
        canvas.save()
        canvas.translate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
        canvas.scale(s, s)
        stroke.strokeWidth = 1.7f
        when (kind) {
            IconKind.ROBOT -> drawRobot(canvas, big = false)
            IconKind.ROBOT_BIG -> drawRobot(canvas, big = true)
            IconKind.PERSON -> {
                stroke.color = tint
                canvas.drawCircle(12f, 8f, 3.6f, stroke)
                val p = android.graphics.Path().apply {
                    moveTo(4.5f, 20f); cubicTo(5.5f, 15.5f, 8.5f, 13.8f, 12f, 13.8f)
                    cubicTo(15.5f, 13.8f, 18.5f, 15.5f, 19.5f, 20f)
                }
                canvas.drawPath(p, stroke)
            }
            IconKind.HISTORY -> {
                stroke.color = tint
                val arc = android.graphics.Path().apply {
                    arcTo(android.graphics.RectF(4f, 4f, 20f, 20f), -60f, 300f)
                }
                canvas.drawPath(arc, stroke)
                val head = android.graphics.Path().apply {
                    moveTo(4.2f, 4.6f); lineTo(4.4f, 8.6f); lineTo(8.4f, 8.2f)
                }
                canvas.drawPath(head, stroke)
                val hands = android.graphics.Path().apply {
                    moveTo(12f, 7.5f); lineTo(12f, 12f); lineTo(15.2f, 14f)
                }
                canvas.drawPath(hands, stroke)
            }
            IconKind.BOOKMARK -> {
                stroke.color = tint
                val p = android.graphics.Path().apply {
                    moveTo(6.5f, 3.5f); lineTo(17.5f, 3.5f); lineTo(17.5f, 20.5f)
                    lineTo(12f, 16.2f); lineTo(6.5f, 20.5f); close()
                }
                canvas.drawPath(p, stroke)
            }
            IconKind.MORE -> {
                fill.color = tint
                listOf(5f, 12f, 19f).forEach { canvas.drawCircle(12f, it, 1.7f, fill) }
            }
            IconKind.BACK -> {
                stroke.color = tint
                val p = android.graphics.Path().apply {
                    moveTo(15f, 4.5f); lineTo(7.5f, 12f); lineTo(15f, 19.5f)
                }
                canvas.drawPath(p, stroke)
            }
            IconKind.SEARCH -> {
                stroke.color = tint
                canvas.drawCircle(10.5f, 10.5f, 6f, stroke)
                canvas.drawLine(15.2f, 15.2f, 20.5f, 20.5f, stroke)
            }
            IconKind.MIC -> {
                stroke.color = tint
                canvas.drawRoundRect(android.graphics.RectF(9f, 2.8f, 15f, 13.5f), 3f, 3f, stroke)
                val arc = android.graphics.Path().apply {
                    arcTo(android.graphics.RectF(5.5f, 6f, 18.5f, 19f), 0f, 180f)
                }
                canvas.drawPath(arc, stroke)
                canvas.drawLine(12f, 19f, 12f, 21.6f, stroke)
                canvas.drawLine(8.6f, 21.6f, 15.4f, 21.6f, stroke)
            }
            IconKind.SEND -> {
                fill.color = tint
                val p = android.graphics.Path().apply {
                    moveTo(3.5f, 11.2f); lineTo(20.5f, 3.8f); lineTo(14.8f, 20.5f)
                    lineTo(11.4f, 14.6f); close()
                }
                canvas.drawPath(p, fill)
                stroke.color = Color.parseColor("#3B82F6"); stroke.strokeWidth = 1.2f
                canvas.drawLine(11.4f, 14.6f, 20.5f, 3.8f, stroke)
            }
            IconKind.BULB -> {
                stroke.color = Color.parseColor("#FACC15")
                canvas.drawCircle(12f, 10f, 5.6f, stroke)
                canvas.drawLine(9.8f, 17.6f, 14.2f, 17.6f, stroke)
                canvas.drawLine(10.4f, 20.4f, 13.6f, 20.4f, stroke)
                fill.color = Color.parseColor("#FDE68A")
                canvas.drawCircle(12f, 10f, 2f, fill)
            }
            IconKind.PYTHON -> {
                // Duas cobrinhas entrelaçadas (azul/amarela), forma simplificada.
                fill.color = Color.parseColor("#38BDF8")
                canvas.drawRoundRect(android.graphics.RectF(5f, 3.5f, 15.5f, 13f), 3.4f, 3.4f, fill)
                fill.color = Color.parseColor("#FACC15")
                canvas.drawRoundRect(android.graphics.RectF(8.5f, 11f, 19f, 20.5f), 3.4f, 3.4f, fill)
                fill.color = Color.parseColor("#0D1526")
                canvas.drawCircle(9.4f, 7f, 1.15f, fill)
                canvas.drawCircle(14.6f, 17f, 1.15f, fill)
            }
            IconKind.PALETTE -> {
                stroke.color = Color.parseColor("#F59E0B")
                canvas.drawCircle(12f, 12f, 8.4f, stroke)
                fill.color = Color.parseColor("#EF4444"); canvas.drawCircle(8.4f, 9.4f, 1.6f, fill)
                fill.color = Color.parseColor("#38BDF8"); canvas.drawCircle(13.2f, 7.4f, 1.6f, fill)
                fill.color = Color.parseColor("#A78BFA"); canvas.drawCircle(16.4f, 11.6f, 1.6f, fill)
                fill.color = Color.parseColor("#34D399"); canvas.drawCircle(8f, 14.8f, 1.6f, fill)
            }
            IconKind.BOLT -> {
                fill.color = Color.parseColor("#FACC15")
                val p = android.graphics.Path().apply {
                    moveTo(13.4f, 2.6f); lineTo(5.4f, 13.4f); lineTo(10.8f, 13.4f)
                    lineTo(9.4f, 21.4f); lineTo(18.4f, 10.2f); lineTo(12.8f, 10.2f); close()
                }
                canvas.drawPath(p, fill)
            }
            IconKind.PLAY -> {
                stroke.color = tint
                canvas.drawCircle(12f, 12f, 9f, stroke)
                fill.color = tint
                val p = android.graphics.Path().apply {
                    moveTo(9.6f, 7.8f); lineTo(16.8f, 12f); lineTo(9.6f, 16.2f); close()
                }
                canvas.drawPath(p, fill)
            }
            IconKind.EXTERNAL -> {
                stroke.color = tint
                val p = android.graphics.Path().apply {
                    moveTo(9f, 4.5f); lineTo(19.5f, 4.5f); lineTo(19.5f, 15f)
                    moveTo(19.2f, 4.8f); lineTo(10f, 14f)
                    moveTo(18f, 13.5f); lineTo(18f, 19.5f); lineTo(4.5f, 19.5f); lineTo(4.5f, 6f); lineTo(10.5f, 6f)
                }
                canvas.drawPath(p, stroke)
            }
            IconKind.CHEVRON_UP, IconKind.CHEVRON_DOWN -> {
                stroke.color = tint
                val up = kind == IconKind.CHEVRON_UP
                val p = android.graphics.Path().apply {
                    if (up) { moveTo(5f, 15f); lineTo(12f, 8f); lineTo(19f, 15f) }
                    else { moveTo(5f, 9f); lineTo(12f, 16f); lineTo(19f, 9f) }
                }
                canvas.drawPath(p, stroke)
            }
            IconKind.CHECK_ON, IconKind.CHECK_OFF -> {
                val on = kind == IconKind.CHECK_ON
                if (on) {
                    fill.color = Color.parseColor("#3B82F6")
                    canvas.drawRoundRect(android.graphics.RectF(3.5f, 3.5f, 20.5f, 20.5f), 4f, 4f, fill)
                    stroke.color = Color.WHITE; stroke.strokeWidth = 2.2f
                    val p = android.graphics.Path().apply {
                        moveTo(7.4f, 12.6f); lineTo(10.6f, 15.8f); lineTo(16.8f, 8.4f)
                    }
                    canvas.drawPath(p, stroke)
                } else {
                    stroke.color = tint
                    canvas.drawRoundRect(android.graphics.RectF(3.5f, 3.5f, 20.5f, 20.5f), 4f, 4f, stroke)
                }
            }
        }
        canvas.restore()
    }

    /** Robô azul redondo: cabeça clara, olhos brancos, antena; no grande, corpo + brilho + sparkles. */
    private fun drawRobot(canvas: android.graphics.Canvas, big: Boolean) {
        val light = Color.parseColor("#7DD3FC")
        val mid = Color.parseColor("#38BDF8")
        val deep = Color.parseColor("#2563EB")
        if (big) {
            // Brilho atrás
            fill.color = Color.argb(46, 56, 189, 248)
            canvas.drawCircle(12f, 11.5f, 10.6f, fill)
            fill.color = Color.argb(30, 56, 189, 248)
            canvas.drawCircle(12f, 11.5f, 8.6f, fill)
            // Sparkles
            sparkle(canvas, 20.6f, 4.6f, 1.7f)
            sparkle(canvas, 3.2f, 8.6f, 1.15f)
            sparkle(canvas, 19.8f, 14.8f, 1f)
            // Corpo redondinho
            fill.color = mid
            canvas.drawRoundRect(android.graphics.RectF(7.6f, 16.2f, 16.4f, 22.6f), 3.4f, 3.4f, fill)
            fill.color = light
            canvas.drawRoundRect(android.graphics.RectF(9.6f, 17.4f, 14.4f, 21.6f), 2.4f, 2.4f, fill)
            // Bracinhos
            stroke.color = mid; stroke.strokeWidth = 1.9f
            canvas.drawLine(7.8f, 18.2f, 5.6f, 20.4f, stroke)
            canvas.drawLine(16.2f, 18.2f, 18.4f, 20.4f, stroke)
        }
        // Antena
        stroke.color = light; stroke.strokeWidth = if (big) 1.1f else 1.5f
        val top = if (big) 6.4f else 5.6f
        canvas.drawLine(12f, top, 12f, top - 2.4f, stroke)
        fill.color = light
        canvas.drawCircle(12f, top - 3.1f, if (big) 1.05f else 1.35f, fill)
        // Orelhas/fones
        fill.color = deep
        val headTop = if (big) 6.4f else 5.6f
        val headBottom = if (big) 16.6f else 19.6f
        canvas.drawRoundRect(android.graphics.RectF(3.6f, headTop + 2.6f, 5.8f, headBottom - 2.4f), 1.1f, 1.1f, fill)
        canvas.drawRoundRect(android.graphics.RectF(18.2f, headTop + 2.6f, 20.4f, headBottom - 2.4f), 1.1f, 1.1f, fill)
        // Cabeça arredondada azul clara com degradê simples (duas camadas)
        fill.color = mid
        canvas.drawRoundRect(android.graphics.RectF(5.2f, headTop, 18.8f, headBottom), 4.6f, 4.6f, fill)
        fill.color = light
        canvas.drawRoundRect(android.graphics.RectF(5.2f, headTop, 18.8f, headTop + (headBottom - headTop) * 0.55f), 4.6f, 4.6f, fill)
        // Visor escuro
        fill.color = Color.parseColor("#0B2A4A")
        canvas.drawRoundRect(android.graphics.RectF(7.2f, headTop + 2.2f, 16.8f, headBottom - 2f), 3.4f, 3.4f, fill)
        // Olhos brancos brilhantes
        fill.color = Color.WHITE
        val eyeY = headTop + (headBottom - headTop) * 0.46f
        canvas.drawCircle(10f, eyeY, if (big) 1.05f else 1.3f, fill)
        canvas.drawCircle(14f, eyeY, if (big) 1.05f else 1.3f, fill)
        // Sorriso
        stroke.color = Color.WHITE; stroke.strokeWidth = if (big) 0.95f else 1.25f
        val smile = android.graphics.Path().apply {
            arcTo(android.graphics.RectF(10.4f, eyeY + 0.6f, 13.6f, eyeY + 3.4f), 15f, 150f)
        }
        canvas.drawPath(smile, stroke)
    }

    private fun sparkle(canvas: android.graphics.Canvas, cx: Float, cy: Float, r: Float) {
        fill.color = Color.parseColor("#BAE6FD")
        val p = android.graphics.Path().apply {
            moveTo(cx, cy - r)
            quadTo(cx, cy, cx + r, cy)
            quadTo(cx, cy, cx, cy + r)
            quadTo(cx, cy, cx - r, cy)
            quadTo(cx, cy, cx, cy - r)
            close()
        }
        canvas.drawPath(p, fill)
    }
}
