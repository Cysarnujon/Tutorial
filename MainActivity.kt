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
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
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

    // Começam vazios e são preenchidos pela leitura inicial em segundo
    // plano: ler o JSON grande na thread principal travava a abertura.
    private var tutorials: MutableList<Tutorial> = mutableListOf()
    /** Hierarquias de curso geradas pela IA e guardadas no aparelho. */
    private var aiPlans: MutableList<CoursePlan> = mutableListOf()
    private var dataLoaded = false
    private var historyCache: MutableList<String> = mutableListOf()
    /** Vídeo gerando tópicos agora (tela mostra o aviso, sem travar). */
    private var generatingTopicsId: String? = null
    /** Geração automática tentada nesta sessão, para não gastar cota em loop. */
    private val aiAttemptedIds = mutableSetOf<String>()
    private var current: Tutorial? = null
    private var done: MutableSet<String> = mutableSetOf()
    private val expanded = mutableSetOf<Int>()
    private lateinit var webView: WebView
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
    private lateinit var homeScroll: ScrollView
    private var searchResultsWebView: WebView? = null
    private var onSearchResults = false
    private var onCourses = false
    private var coursesReturnToResult = false
    private val expandedCourses = mutableSetOf<String>()
    private val expandedBranches = mutableSetOf<String>()
    private val expandedModules = mutableSetOf<String>()
    private lateinit var coursesContainer: LinearLayout
    private var coursesGeneration = 0
    private var onAiAssistant = false
    private var aiReturnToResult = false
    private var voiceForAi = false
    private lateinit var aiChatBox: LinearLayout
    private lateinit var aiChatScroll: ScrollView
    private lateinit var aiField: EditText
    private val aiMessages = mutableListOf<Pair<String, String>>()
    private var mappingCategory: String? = null
    private var placementGeneration = 0
    /** Tema da pesquisa em andamento: vira o curso do vídeo salvo. */
    private var pendingTopic = ""
    private var openingSearchVideoId: String? = null
    // embed = player incorporado limpo; blocked = embed não permitiu tocar;
    // none = tutorial sem vídeo. Nunca página do YouTube.
    private var playerMode = "none"
    private var embedAttempt = 0
    private var pendingSeekSeconds = 0
    private var playerLoadGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Abre na tela inicial; resultado só depois da pesquisa. A
        // leitura inicial do JSON e a migração/fusão da árvore (211+
        // aulas) rodam fora da thread principal: antes travavam a
        // abertura do app. Se o JSON principal estiver corrompido, a
        // cópia de reserva é restaurada e o aviso aparece aqui.
        showHome()
        TutorialStore.loadAllAsync(this) { loaded ->
            runOnUiThread {
                tutorials = loaded.tutorials
                aiPlans = loaded.aiPlans
                done = loaded.done
                historyCache = TutorialStore.history(this)
                dataLoaded = true
                if (loaded.notice != null) {
                    AlertDialog.Builder(this)
                        .setTitle("Dados recuperados")
                        .setMessage(loaded.notice)
                        .setPositiveButton("Entendi", null).show()
                }
                scheduleMigration(tutorials.toList(), aiPlans.toList())
            }
        }
    }

    /** Ações que usam os dados salvos esperam a leitura inicial terminar. */
    private fun dataReady(): Boolean {
        if (dataLoaded) return true
        toast("Carregando seus dados salvos, um instante...")
        return false
    }

    /**
     * Migração em segundo plano: cursos duplicados da mesma matéria se
     * fundem num só, completo, sem perder vídeo/capítulos/concluído.
     * Se o usuário salvar algo enquanto ela roda, roda de novo sobre o
     * estado atual — nada do que ele fez é sobrescrito.
     */
    private fun scheduleMigration(snapshotTutorials: List<Tutorial>,
                                  snapshotPlans: List<CoursePlan>) {
        Thread {
            val (migratedTutorials, migratedPlans) =
                CourseLogic.migrateCourses(snapshotTutorials, snapshotPlans)
            runOnUiThread {
                val unchanged = tutorials.size == snapshotTutorials.size &&
                    tutorials.indices.all { tutorials[it] === snapshotTutorials[it] } &&
                    aiPlans.size == snapshotPlans.size &&
                    aiPlans.indices.all { aiPlans[it] === snapshotPlans[it] }
                if (!unchanged) {
                    scheduleMigration(tutorials.toList(), aiPlans.toList())
                    return@runOnUiThread
                }
                if (migratedTutorials != tutorials || migratedPlans != aiPlans) {
                    val currentId = current?.id
                    tutorials = migratedTutorials.toMutableList()
                    aiPlans = migratedPlans.toMutableList()
                    if (currentId != null)
                        current = tutorials.firstOrNull { it.id == currentId } ?: current
                    TutorialStore.saveTutorials(this, tutorials)
                    TutorialStore.saveAiPlans(this, aiPlans)
                    if (onCourses) renderCoursesAsync()
                }
            }
        }.start()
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
    private fun iconButton(kind: IconKind, desc: String, boxed: Boolean = true,
                           touchDp: Int = 36, iconDp: Int = 21, onClick: () -> Unit) =
        FrameLayout(this).apply {
            contentDescription = desc; isClickable = true; isFocusable = true
            background = if (boxed) rounded(card, 10, stroke) else null
            layoutParams = LinearLayout.LayoutParams(dp(touchDp), dp(touchDp)).apply { marginStart = dp(4) }
            addView(IconView(this@MainActivity, kind).apply {
                // O desenho não rouba o toque: quem recebe o clique é o botão.
                isClickable = false; isFocusable = false
                layoutParams = FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER)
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

    private fun rootLayout(edgeToEdgeHorizontal: Boolean = false): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(bg)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                // Na tela do vídeo, o player encosta nas laterais da tela;
                // topo, tópicos e chatbot mantêm suas próprias margens.
                v.setPadding(
                    if (edgeToEdgeHorizontal) 0 else bars.left,
                    bars.top,
                    if (edgeToEdgeHorizontal) 0 else bars.right,
                    bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    if (edgeToEdgeHorizontal) 0 else insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    if (edgeToEdgeHorizontal) 0 else insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom)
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
            top.addView(iconButton(IconKind.BOOKMARK, "Meus cursos") { showCourses(fromResult = true) })
            top.addView(iconButton(IconKind.HISTORY, "Histórico") { showHistory() })
            val menuBtn = iconButton(IconKind.MORE, "Mais opções", boxed = false) { }
            menuBtn.setOnClickListener { showMenu(menuBtn) }
            top.addView(menuBtn)
        }
        return top
    }

    private fun showProfileMenu() {
        AlertDialog.Builder(this).setTitle("TutorialAI")
            .setItems(arrayOf("Meus cursos", "Adicionar tutorial", "IA do chatbot",
                "Backup dos dados")) { _, which ->
                when (which) {
                    0 -> showCourses(fromResult = false)
                    1 -> showAddTutorial()
                    2 -> showAiSettings()
                    else -> showBackupMenu()
                }
            }.setNegativeButton("Fechar", null).show()
    }

    /** Tela inicial igual à foto: resultado só aparece depois da pesquisa. */
    private fun showHome() {
        onHome = true
        onCourses = false
        onAiAssistant = false
        onSearchResults = false
        openingSearchVideoId = null
        playerLoadGeneration++
        playerMode = "none"
        searchResultsWebView?.destroy()
        searchResultsWebView = null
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
        homeScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; isFillViewport = true
        }
        homeScroll.addView(center)
        root.addView(homeScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Embaixo fixo: pesquisar ou colar link, acima dos botões do Android.
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(12))
            setBackgroundColor(bg)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, 24, accent); setPadding(dp(6), 0, dp(3), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        }
        // No lugar da lupa, o ícone de IA: abre a conversa com a IA para
        // mandar mensagem, perguntar e pedir para ela fazer coisas no app.
        row.addView(iconButton(IconKind.AI, "Conversar com a IA", boxed = false,
            touchDp = 40, iconDp = 21) { showAiAssistant() }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT)
        })
        searchField = EditText(this).apply {
            hint = "Pesquisar ou colar link do YouTube..."
            setHintTextColor(textMuted); setTextColor(textMain); textSize = 13f
            includeFontPadding = false; background = null
            setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(2), 0, dp(4), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE) {
                    submitSearch(); true
                } else false
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                    submitSearch(); true
                } else false
            }
        }
        row.addView(searchField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(iconButton(IconKind.MIC, "Pesquisar por voz", boxed = false,
            touchDp = 44) {
            voiceForSearch = true; voiceForAi = false; startVoice()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { marginStart = dp(2) }
        })
        row.addView(sendButton("Pesquisar") { submitSearch() })
        bottom.addView(row)
        root.addView(bottom)
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun sendButton(desc: String, sizeDp: Int = 42, onClick: () -> Unit) = FrameLayout(this).apply {
        contentDescription = desc; isClickable = true; isFocusable = true
        background = rounded(accent, sizeDp / 2)
        // Área de toque confortável, quase a altura toda da barra.
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { marginStart = dp(2) }
        addView(IconView(this@MainActivity, IconKind.SEND, Color.WHITE).apply {
            isClickable = false; isFocusable = false
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        })
        setOnClickListener { onClick() }
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }
    private fun showKeyboard(field: EditText) {
        field.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Lupa, botão enviar e Enter passam todos por aqui. */
    private fun submitSearch() {
        if (::searchField.isInitialized) search(searchField.text.toString())
    }

    /** Pesquisa da tela inicial: link/salvo abre o player; texto novo vai direto aos vídeos. */
    private fun search(raw: String) {
        if (!dataReady()) return
        when (val decision = TutorialLogic.decideSearch(tutorials, raw)) {
            is SearchDecision.Empty -> {
                // Aviso claro na tela (não só toast) e teclado aberto no campo.
                toast("Digite o que quer aprender ou cole um link")
                if (onHome && ::homeStatus.isInitialized) {
                    homeStatus.removeAllViews(); homeStatus.visibility = View.VISIBLE
                    homeStatus.addView(label("Digite o que quer aprender ou cole um link",
                        14f, textMain, true))
                    homeStatus.addView(label(
                        "Exemplo: “Python”, “Como criar API” ou o link de um vídeo do YouTube.",
                        12.5f, textMuted).apply { setPadding(0, dp(6), 0, 0) })
                    scrollHomeToStatus()
                }
                if (::searchField.isInitialized) showKeyboard(searchField)
            }
            is SearchDecision.Video -> {
                if (::searchField.isInitialized) hideKeyboard(searchField)
                val videoId = decision.videoId
                val existing = tutorials.firstOrNull { it.videoId == videoId }
                if (existing != null) { openTutorial(existing); return }
                val t = Tutorial("t-${System.currentTimeMillis()}",
                    "Tutorial do YouTube", videoId,
                    listOf(TutorialChapter("Início", 0, listOf(
                        TutorialStep("Assista ao vídeo e edite os capítulos no menu de opções, em Editar capítulos")))))
                tutorials.add(0, t); TutorialStore.saveTutorials(this, tutorials)
                openTutorial(t)
                fetchVideoTitle(t)
            }
            is SearchDecision.Match -> {
                if (::searchField.isInitialized) hideKeyboard(searchField)
                openTutorial(decision.tutorial)
            }
            is SearchDecision.DirectSearch -> {
                // Sem cartão intermediário: pesquisou, já abre os vídeos no app.
                if (::searchField.isInitialized) hideKeyboard(searchField)
                showInternalSearch(decision.query)
            }
        }
    }

    private fun scrollHomeToStatus() {
        if (::homeScroll.isInitialized)
            homeScroll.post { homeScroll.fullScroll(View.FOCUS_DOWN) }
    }

    /**
     * Resultados dentro do APK, sem chave: a página de busca roda numa WebView
     * interna e tocar num vídeo é interceptado para abrir o tutorial aqui.
     * Nenhuma navegação sai para o app/site externo.
     */
    private fun showInternalSearch(query: String, topic: String = query) {
        pendingTopic = topic
        onHome = false
        onCourses = false
        onAiAssistant = false
        onSearchResults = true
        openingSearchVideoId = null
        playerLoadGeneration++
        playerMode = "none"
        if (::webView.isInitialized) webView.loadUrl("about:blank")
        val root = rootLayout()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(14), dp(4))
        }
        header.addView(iconButton(IconKind.BACK, "Voltar para a tela inicial", boxed = false) { showHome() }
            .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = 0 })
        header.addView(oneLine(label("Vídeos de “$query”", 16f, textMain, true)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        root.addView(label("Toque num vídeo para abrir o tutorial aqui dentro do app.",
            12.5f, textMuted).apply { setPadding(dp(14), 0, dp(14), dp(8)) })
        val results = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            setBackgroundColor(bg)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    handleInternalSearchNavigation(request.url)
                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                    handleInternalSearchNavigation(Uri.parse(url))
                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    // A busca é uma página única: tocar no vídeo pode trocar a URL
                    // sem passar pelo shouldOverrideUrlLoading.
                    captureSearchVideo(url)
                }
            }
        }
        searchResultsWebView = results
        root.addView(results, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        root.requestApplyInsets()
        results.loadUrl(TutorialLogic.internalSearchUrl(query))
    }

    private fun isAllowedInternalHost(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        return host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtu.be" || host == "accounts.google.com" ||
            host == "consent.google.com"
    }

    private fun captureSearchVideo(url: String): Boolean {
        val videoId = TutorialLogic.parseYouTubeId(url) ?: return false
        if (!url.contains("/watch") && !url.contains("/shorts/") &&
            !url.contains("/live/") && !url.contains("youtu.be/")) return false
        if (openingSearchVideoId == videoId) return true
        openingSearchVideoId = videoId
        // Posta para não destruir a WebView no meio do callback de navegação.
        val target = searchResultsWebView
        if (target != null) target.post { openSearchResult(videoId) }
        else runOnUiThread { openSearchResult(videoId) }
        return true
    }

    private fun handleInternalSearchNavigation(uri: Uri): Boolean {
        if (captureSearchVideo(uri.toString())) return true
        val scheme = uri.scheme?.lowercase()
        if ((scheme == "http" || scheme == "https") && isAllowedInternalHost(uri)) return false
        // intent://, market://, vnd.youtube:// e qualquer outro destino ficam bloqueados.
        toast("Tudo fica dentro do app. Toque num vídeo da lista.")
        return true
    }

    private fun openSearchResult(videoId: String) {
        val existing = tutorials.firstOrNull { it.videoId == videoId }
        if (existing != null) { openTutorial(existing); return }
        val t = Tutorial("t-${System.currentTimeMillis()}",
            "Tutorial do YouTube", videoId,
            listOf(TutorialChapter("Início", 0, listOf(
                TutorialStep("Assista ao vídeo e edite os capítulos no menu de opções, em Editar capítulos")))),
            topic = pendingTopic)
        tutorials.add(0, t); TutorialStore.saveTutorials(this, tutorials)
        openTutorial(t)
        fetchVideoTitle(t)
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
                            if (current?.id == t.id) current = updated
                            if (onCourses) renderCoursesAsync()
                            else if (current?.id == t.id && ::content.isInitialized) renderContent()
                            // Com o título real e chave ativa, a IA já faz os
                            // tópicos e reconhece o curso deste vídeo salvo.
                            maybeAutoGenerateTopics(updated)
                        }
                    }
                }
            } catch (e: Exception) {
                // Mantém título genérico; com tema pesquisado a IA ainda reconhece.
                runOnUiThread { maybeAutoGenerateTopics(t) }
            }
        }.start()
    }

    /** IA ativa e chave dela, ou null sem chave (aí valem só as regras). */
    private fun activeAi(): Pair<String, String>? {
        val provider = AiKeyStore.provider(this)
        val key = AiKeyStore.loadKey(this, provider)
        return if (key.isNullOrEmpty()) null else provider to key
    }

    /**
     * Com chave ativa, abrir/salvar um vídeo ainda com o capítulo genérico
     * gera os tópicos e reconhece o curso sozinho, sem travar a tela.
     * Sem chave não pede nada: fica como está. Uma tentativa por sessão;
     * o botão "Gerar tópicos com IA" tenta de novo quando ele quiser.
     */
    private fun maybeAutoGenerateTopics(t: Tutorial, description: String = "") {
        if (activeAi() == null) return
        if (t.id == "exemplo-node-express") return // exemplo: só pelo botão
        if (!CourseLogic.hasGenericChapters(t) && t.courseId.isNotEmpty()) return
        if (t.id in aiAttemptedIds || generatingTopicsId == t.id) return
        if (t.title == "Tutorial do YouTube" && t.topic.isBlank() &&
            description.isBlank()) return // espera o título real chegar
        aiAttemptedIds += t.id
        generateTopicsWithAi(t, description,
            replaceChapters = CourseLogic.hasGenericChapters(t), automatic = true)
    }

    /**
     * IA faz os tópicos e reconhece curso/módulo/aula, guardando a
     * estrutura no aparelho para reusar nos próximos vídeos do curso.
     */
    private fun generateTopicsWithAi(t: Tutorial, description: String = "",
                                     replaceChapters: Boolean = true,
                                     automatic: Boolean = false) {
        val (provider, key) = activeAi() ?: run {
            if (!automatic) {
                toast("Cole sua chave Gemini ou NVIDIA para a IA fazer os tópicos.")
                showAiSettings()
            }
            return
        }
        if (generatingTopicsId == t.id) return
        generatingTopicsId = t.id
        if (current?.id == t.id && ::content.isInitialized && !onHome && !onCourses)
            renderContent()
        // Curso que já existe do mesmo campo (IA ou mapa pronto): a IA
        // reusa e expande essa árvore, sem inventar nome variante nem
        // curso separado para ferramenta irmã.
        val foundPlan = CourseLogic.planFor(t, aiPlans)
        val existingPlan = if (foundPlan.id.startsWith("ia-") ||
            CourseLogic.knownCourses.any { it.id == foundPlan.id }) foundPlan else null
        Thread {
            // Transcrição de verdade: legenda pública do vídeo com tempos,
            // quando ele tem uma acessível. Sem legenda, estimado pelo
            // título/descrição — e a tela avisa, sem fingir precisão.
            // A fusão da árvore também roda aqui fora: na thread principal
            // ela travava a tela com curso de 211+ aulas.
            val fetched = CaptionClient.fetchTranscript(t.videoId)
            val transcript = fetched?.let {
                CaptionLogic.formatForPrompt(it.segments)
            } ?: ""
            val fullDescription = description.ifBlank { fetched?.description ?: "" }
            val result = try {
                val rec = AiClient.recognize(provider, key, t,
                    fullDescription, existingPlan, transcript)
                // Um curso só por assunto maior: funde com o que já existe
                // do mesmo campo e expande a árvore para cima e para os lados.
                val merged = CourseLogic.mergeAiPlan(existingPlan, rec.plan)
                val mergedModuleIdx = merged.modules.indexOfFirst { mod ->
                    mod.lessons.any {
                        TutorialLogic.normalize(it.title) ==
                            TutorialLogic.normalize(rec.lessonTitle)
                    }
                }
                val mergedModule = merged.modules.getOrNull(mergedModuleIdx)?.title
                    ?: rec.moduleTitle
                val mergedBranch = merged.moduleBranchPaths
                    .getOrNull(mergedModuleIdx)?.joinToString(" > ")
                    ?: rec.branchTitle
                Result.success(Triple(rec, merged,
                    Triple(mergedModule, mergedBranch, transcript.isNotBlank())))
            } catch (e: Exception) {
                Result.failure(e)
            }
            runOnUiThread {
                if (generatingTopicsId == t.id) generatingTopicsId = null
                result.onSuccess { (rec, merged, extra) ->
                    val (mergedModule, mergedBranch, usedTranscript) = extra
                    aiPlans.removeAll {
                        CourseLogic.subjectKey(it.title) ==
                            CourseLogic.subjectKey(merged.title) ||
                            CourseLogic.branchTitles(merged).any { branch ->
                                CourseLogic.subjectKey(branch) ==
                                    CourseLogic.subjectKey(it.title)
                            }
                    }
                    aiPlans.add(0, merged)
                    TutorialStore.saveAiPlans(this, aiPlans)
                    val idx = tutorials.indexOfFirst { it.id == t.id }
                    if (idx >= 0) {
                        val old = tutorials[idx]
                        val updated = old.copy(
                            chapters = if (replaceChapters) rec.chapters else old.chapters,
                            topic = old.topic.ifBlank { merged.title },
                            courseId = merged.id,
                            branchTitle = mergedBranch,
                            moduleTitle = mergedModule,
                            lessonTitle = rec.lessonTitle,
                            topicsSource = if (usedTranscript) "legenda" else "estimado")
                        tutorials[idx] = updated
                        TutorialStore.saveTutorials(this, tutorials)
                        if (current?.id == t.id) {
                            current = updated
                            expanded.clear(); expanded += 0
                            // Faixas de pular novas valem já nesta reprodução.
                            if (::webView.isInitialized && playerMode == "embed")
                                webView.evaluateJavascript(
                                    "updateSkipRanges(${skipRangesJs(updated)})", null)
                        }
                    }
                    toast("Tópicos prontos: ${merged.title}" +
                        (if (mergedBranch.isNotBlank()) " · ${mergedBranch.replace(" > ", " · ")}" else "") +
                        " · $mergedModule" +
                        if (usedTranscript) " (com a legenda do vídeo)"
                        else " (sem legenda, tópicos estimados)")
                }.onFailure { e ->
                    toast(e.message ?: "A IA não conseguiu gerar os tópicos.")
                }
                if (onCourses) renderCoursesAsync()
                else if (current?.id == t.id && ::content.isInitialized && !onHome)
                    renderContent()
            }
        }.start()
    }

    private fun openTutorial(t: Tutorial) {
        current = t; expanded.clear(); expanded += 0
        showResult()
        maybeAutoGenerateTopics(t)
    }

    /** Tela de resultado (depois da pesquisa): player fixo + tópicos + chatbot. */
    private fun showResult() {
        onHome = false
        onCourses = false
        onAiAssistant = false
        onSearchResults = false
        openingSearchVideoId = null
        searchResultsWebView?.destroy()
        searchResultsWebView = null
        val root = rootLayout(edgeToEdgeHorizontal = true)
        root.addView(topBar(home = false))

        // Player FIXO no topo (não rola junto), grande e encostado nas
        // laterais como no YouTube: 100% da largura, altura 16:9 e
        // cantos retos, sem margem nem bordinha.
        val playerBox = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                playerHeightForWidth(resources.displayMetrics.widthPixels))
            addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
                val width = right - left
                // Ao girar/redimensionar, mantém exatamente largura x 9/16.
                if (width > 0 && width != oldRight - oldLeft) {
                    val targetHeight = playerHeightForWidth(width)
                    val params = view.layoutParams
                    if (params.height != targetHeight) {
                        params.height = targetHeight
                        view.layoutParams = params
                    }
                }
            }
        }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.domStorageEnabled = true
            setBackgroundColor(Color.BLACK)
            setPadding(0, 0, 0, 0)
            overScrollMode = View.OVER_SCROLL_NEVER
            addJavascriptInterface(object {
                @JavascriptInterface fun onPlayerError(code: Int, generation: Int) {
                    runOnUiThread { handlePlayerError(code, generation) }
                }
                @JavascriptInterface fun onFocusSkip() {
                    runOnUiThread { onFocusSkip() }
                }
            }, "Android")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    handlePlayerNavigation(request)
                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                    handlePlayerNavigation(null, Uri.parse(url))
            }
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
        // Sem título nosso sobre o player: o próprio embed já mostra
        // título/canal, então nada fica duplicado por cima do vídeo.
        // Capa + aviso curto se o vídeo não permitir tocar no player incorporado.
        playerFallback = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            visibility = View.GONE; setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding(dp(16), dp(12), dp(16), dp(12))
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
            background = rounded(card, 23, stroke); setPadding(dp(6), 0, dp(3), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
                .apply { topMargin = dp(8) }
        }
        row.addView(iconButton(IconKind.ROBOT, "Perguntar ao chatbot", boxed = false,
            touchDp = 40, iconDp = 22) {
            if (::questionField.isInitialized) showKeyboard(questionField)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT)
        })
        questionField = EditText(this).apply {
            hint = "Tire dúvidas sobre o vídeo ou pesquise tópicos..."
            setHintTextColor(textMuted); setTextColor(textMain); textSize = 13.5f
            includeFontPadding = false; background = null
            setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(2), 0, dp(4), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEARCH) {
                    askChatbot(); true
                } else false
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                    askChatbot(); true
                } else false
            }
        }
        row.addView(questionField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(iconButton(IconKind.MIC, "Falar pergunta", boxed = false,
            touchDp = 44) { voiceForSearch = false; voiceForAi = false; startVoice() }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { marginStart = dp(2) }
        })
        row.addView(sendButton("Enviar pergunta", sizeDp = 40) { askChatbot() })
        askArea.addView(row)
        root.addView(askArea)
        setContentView(root)
        root.requestApplyInsets()
        renderContent()
        loadVideo(current, 0)
    }

    /** Altura do player proporcional à largura total: 16:9, sem teto. */
    private fun playerHeightForWidth(width: Int): Int = width * 9 / 16

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add("Meus cursos")
            menu.add("Adicionar tutorial")
            menu.add("Editar capítulos")
            menu.add("IA do chatbot")
            menu.add("Backup dos dados")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Meus cursos" -> showCourses(fromResult = true)
                    "Adicionar tutorial" -> showAddTutorial()
                    "Editar capítulos" -> showEditChapters()
                    "Backup dos dados" -> showBackupMenu()
                    else -> showAiSettings()
                }
                true
            }
            show()
        }
    }

    /** Só tópicos/capítulos: o player fixo não é recriado nem recarregado. */
    private fun renderContent() {
        content.removeAllViews()
        val t = current
        if (t == null) {
            content.addView(label("Nenhum tutorial ainda. Volte e pesquise um tema ou cole um link.", 13f, textMuted))
            return
        }
        // Lugar da aula na hierarquia do curso; tocar abre Meus cursos.
        // Calculado fora da thread principal (montar a árvore na tela do
        // vídeo travava); a faixa aparece quando fica pronta.
        val placementRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            background = rounded(card, 10, stroke)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(10) }
            addView(icon(IconKind.BOOKMARK, 15, accent))
            addView(oneLine(label("", 12.5f, textMain, true))
                .apply { setPadding(dp(7), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(icon(IconKind.CHEVRON_DOWN, 15, textMuted))
            setOnClickListener { showCourses(fromResult = true) }
        }
        content.addView(placementRow)
        val placementGen = ++placementGeneration
        val placementTutorials = tutorials.toList()
        val placementPlans = aiPlans.toList()
        Thread {
            val place = CourseLogic.placementLabel(placementTutorials, t, placementPlans)
            runOnUiThread {
                if (place != null && placementGen == placementGeneration &&
                    current?.id == t.id && placementRow.parent != null) {
                    (placementRow.getChildAt(1) as TextView).text = place
                    placementRow.visibility = View.VISIBLE
                }
            }
        }.start()
        // Botões visíveis: IA faz os tópicos/reconhece o curso, e o FOCO
        // pula enrolação/marketing/intro sozinho quando ligado.
        val generating = generatingTopicsId == t.id
        val focusOn = focusEnabled()
        val hasSkip = TutorialLogic.skipRanges(t.chapters).isNotEmpty()
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(6) }
            addView(iconChip(IconKind.BULB,
                if (generating) "Gerando tópicos com IA..." else "Gerar tópicos com IA",
                12.5f, filled = !generating) {
                if (!generating) generateTopicsWithAi(t)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
                alpha = if (generating) 0.6f else 1f
            })
            addView(iconChip(IconKind.FOCUS,
                if (focusOn) "FOCO ligado" else "FOCO",
                13f, filled = focusOn) {
                val nowOn = !focusEnabled()
                setFocusEnabled(nowOn)
                toast(if (nowOn)
                    if (hasSkip) "FOCO ligado: pulando enrolação e propaganda."
                    else "FOCO ligado. Gere os tópicos com IA para marcar a enrolação."
                else "FOCO desligado: vídeo normal.")
                renderContent()
            }.apply {
                contentDescription = "Botão foco: pular enrolação e propaganda"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
                    .apply { marginStart = dp(8) }
            })
            if (generating) addView(label(
                "Buscando a legenda e montando os tópicos...", 12f, textMuted)
                .apply { setPadding(dp(9), 0, 0, 0) })
        })
        // Origem dos tópicos, honesta: legenda com tempos exatos ou estimado.
        if (t.topicsSource.isNotBlank()) content.addView(label(
            if (t.topicsSource == "legenda")
                "Tópicos feitos com a legenda do vídeo (tempos exatos)."
            else "Sem legenda pública acessível: tópicos estimados pelo título/descrição.",
            11.5f, textMuted).apply { setPadding(0, 0, 0, dp(8)) })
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
                // Capítulo de pular: tocar salta o trecho de enrolação.
                seekTo(chapterSeekTarget(t, i)); expanded += i; renderContent()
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
            val isSkip = c.skip || TutorialLogic.isSkipChapterTitle(c.title)
            head.addView(oneLine(label("%02d. %s".format(i + 1, c.title), 14f,
                if (isSkip) textMuted else textMain, true)),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(label(
                if (c.endSeconds > c.startSeconds)
                    "(${TutorialLogic.formatTime(c.startSeconds)}-${TutorialLogic.formatTime(c.endSeconds)})"
                else "(${TutorialLogic.formatTime(c.startSeconds)})",
                12f, textMuted)
                .apply { setPadding(dp(8), 0, 0, 0) })
            head.addView(icon(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN, 17, textMuted)
                .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4) })
            head.setOnClickListener {
                seekTo(chapterSeekTarget(t, i))
                if (open) expanded -= i else expanded += i
                renderContent()
            }
            box.addView(head)
            if (open) {
                if (isSkip) box.addView(label(
                    "Trecho de enrolação: com o FOCO ligado, o player pula sozinho.",
                    12f, textMuted).apply { setPadding(dp(2), dp(7), 0, 0) })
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

    private fun handlePlayerError(code: Int, generation: Int) {
        if (generation != playerLoadGeneration || onHome || onSearchResults) return
        val t = current ?: return
        // Player direto sempre: se o embed do youtube.com for bloqueado, tenta
        // uma vez o host youtube-nocookie. Se também bloquear, capa + aviso.
        val next = TutorialLogic.nextEmbedAttempt(embedAttempt, code)
        if (next != null && t.videoId.isNotEmpty()) {
            loadVideo(t, pendingSeekSeconds, next)
            return
        }
        showPlayerFallback(code)
    }

    /** Nenhuma navegação do player sai do APK nem vira página do YouTube. */
    private fun handlePlayerNavigation(request: WebResourceRequest?, uri: Uri = request!!.url): Boolean {
        if (request != null && !request.isForMainFrame) return false
        // Link dentro do embed (logo/título) não troca a página nem sai do app.
        toast("O vídeo fica dentro do app.")
        return true
    }

    private fun showPlayerFallback(code: Int) {
        if (!::playerFallback.isInitialized) return
        val t = current ?: return
        playerMode = "blocked"
        playerLoadGeneration++
        playerFallback.removeAllViews()
        playerFallback.addView(icon(IconKind.PLAY, 40, Color.WHITE))
        playerFallback.addView(label(
            "Este vídeo não permite tocar no player do app.",
            13f, textMain).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0); setLineSpacing(0f, 1.15f)
            })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        actions.addView(smallButton("Buscar outro vídeo", 12.5f, selected = true) {
            showInternalSearch(t.title)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
        })
        playerFallback.addView(actions)
        // Capa do vídeo atrás do aviso.
        if (t.videoId.isNotEmpty()) {
            webView.loadDataWithBaseURL(null,
                "<body style='margin:0;padding:0;background:#000;overflow:hidden'><img src='https://i.ytimg.com/vi/${t.videoId}/hqdefault.jpg' " +
                "style='width:100%;height:100%;display:block;object-fit:cover;opacity:.45'></body>",
                "text/html", "utf-8", null)
        }
        playerFallback.visibility = View.VISIBLE
    }

    /**
     * Botão FOCO: ligado, o player pula sozinho enrolação/marketing/intro
     * e vai direto ao conteúdo; desligado, vídeo normal. Padrão desligado
     * (ele liga quando quer foco), estado guardado no aparelho e alterna
     * na hora, inclusive durante a reprodução.
     */
    private fun focusEnabled(): Boolean =
        getSharedPreferences("tutorialai", Context.MODE_PRIVATE)
            .getBoolean("focus_mode", false)

    private fun setFocusEnabled(enabled: Boolean) {
        getSharedPreferences("tutorialai", Context.MODE_PRIVATE).edit()
            .putBoolean("focus_mode", enabled).apply()
        if (::webView.isInitialized && playerMode == "embed")
            webView.evaluateJavascript("setAutoSkip($enabled)", null)
    }

    private var lastSkipToastAt = 0L

    /** Aviso curto quando o FOCO pula um trecho (sem repetir em rajada). */
    private fun onFocusSkip() {
        val now = System.currentTimeMillis()
        if (now - lastSkipToastAt < 4000) return
        lastSkipToastAt = now
        Toast.makeText(this, "Pulando propaganda...", Toast.LENGTH_SHORT).show()
    }

    private fun skipRangesJs(t: Tutorial?): String =
        TutorialLogic.skipRanges(t?.chapters.orEmpty())
            .joinToString(",", "[", "]") { "[${it.first},${it.second}]" }

    private fun loadVideo(t: Tutorial?, startSeconds: Int, attempt: Int = 0) {
        if (!::webView.isInitialized) return
        pendingSeekSeconds = startSeconds.coerceAtLeast(0)
        embedAttempt = attempt
        playerLoadGeneration++
        val generation = playerLoadGeneration
        if (::playerFallback.isInitialized) playerFallback.visibility = View.GONE
        if (t == null || t.videoId.isEmpty()) {
            playerMode = "none"
            webView.loadDataWithBaseURL(null,
                "<body style='background:#000;color:#9AA8BE;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100%;margin:0'>" +
                "<div style='text-align:center;font-size:14px'>Sem vídeo ligado ainda.<br>Volte e pesquise um tema, ou cole um link no menu de opções, em Editar capítulos.</div></body>",
                "text/html", "utf-8", null)
            return
        }
        playerMode = "embed"
        // Player direto e limpo (IFrame API): seekTo por capítulo e onError.
        // Tentativa 0 = youtube.com; se bloquear, tentativa 1 = youtube-nocookie.
        val host = TutorialLogic.embedHost(attempt)
        val html = """
            <html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>html,body{margin:0;padding:0;background:#000;width:100%;height:100%;overflow:hidden}#player,iframe{width:100%!important;height:100%!important;display:block;border:0}</style>
            <script src="https://www.youtube.com/iframe_api"></script>
            </head><body><div id="player"></div>
            <script>
            var player; var pendingSeek=$pendingSeekSeconds;
            var autoSkip=${focusEnabled()};
            var skipRanges=${skipRangesJs(t)};
            function onYouTubeIframeAPIReady(){
              player=new YT.Player('player',{width:'100%',height:'100%',videoId:'${t.videoId}',host:'$host',
                playerVars:{rel:0,playsinline:1,start:$pendingSeekSeconds},
                events:{
                  onReady:function(e){
                    if(pendingSeek>0){e.target.seekTo(pendingSeek,true);}
                    setInterval(checkSkip,400);
                  },
                  onError:function(e){Android.onPlayerError(e.data,$generation);}
                }});
            }
            function checkSkip(){
              if(!autoSkip||!player||!player.getCurrentTime)return;
              var now=player.getCurrentTime();
              for(var i=0;i<skipRanges.length;i++){
                var start=skipRanges[i][0], end=skipRanges[i][1];
                if(now>=start&&(end<0||now<end-0.3)){
                  var target=end<0?Math.max(start,player.getDuration()-1):end;
                  if(target>now+0.3){player.seekTo(target,true);Android.onFocusSkip();}
                  break;
                }
              }
            }
            function setAutoSkip(v){autoSkip=v;}
            function updateSkipRanges(r){skipRanges=r;}
            function seekTo(s){
              pendingSeek=s;
              if(player&&player.seekTo){player.seekTo(s,true);player.playVideo();}
            }
            </script></body></html>""".trimIndent()
        webView.loadDataWithBaseURL(host, html, "text/html", "utf-8", null)
    }

    /** Tocar num capítulo de pular salta o trecho; nos outros, vai ao início. */
    private fun chapterSeekTarget(t: Tutorial, index: Int): Int {
        val chapter = t.chapters.getOrNull(index) ?: return 0
        if (!chapter.skip && !TutorialLogic.isSkipChapterTitle(chapter.title))
            return chapter.startSeconds
        return when {
            chapter.endSeconds > chapter.startSeconds -> chapter.endSeconds
            index + 1 < t.chapters.size -> t.chapters[index + 1].startSeconds
            else -> chapter.startSeconds
        }
    }

    private fun seekTo(seconds: Int) {
        val t = current ?: return
        if (t.videoId.isEmpty()) {
            toast("Ligue um vídeo para pular para ${TutorialLogic.formatTime(seconds)}.")
            return
        }
        pendingSeekSeconds = seconds.coerceAtLeast(0)
        if (playerMode == "blocked") {
            toast("Este vídeo não permite tocar no player do app. Use Buscar outro vídeo.")
        } else {
            webView.evaluateJavascript("seekTo($pendingSeekSeconds)", null)
        }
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
        if (q.isEmpty()) {
            // Antes voltava em silêncio e parecia botão sem função.
            toast("Digite sua pergunta ou toque no microfone")
            showKeyboard(questionField)
            return
        }
        val t = current ?: run { toast("Adicione um tutorial primeiro."); return }
        hideKeyboard(questionField)
        questionField.setText("")
        addChat("Você", q)
        historyCache.add(0, "${t.title} — $q")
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
        if (resultCode == RESULT_OK && data?.data != null &&
            (requestCode == 1001 || requestCode == 1002)) {
            if (requestCode == 1001) writeBackupTo(data.data!!)
            else readBackupFrom(data.data!!)
            return
        }
        if (requestCode == 42 && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!text.isNullOrEmpty()) {
                when {
                    voiceForAi -> { aiField.setText(text); sendAiMessage() }
                    voiceForSearch -> { searchField.setText(text); search(text) }
                    else -> { questionField.setText(text); askChatbot() }
                }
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
                // Com chave, a IA reconhece curso/módulo/aula usando também a
                // descrição; capítulo manual/da descrição não é apagado.
                maybeAutoGenerateTopics(t, descF.text.toString())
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

    /**
     * Meus cursos: cada vídeo salvo é uma aula na árvore do assunto maior
     * (curso -> ramos -> módulos -> aulas). Mesmo com um vídeo só, a
     * árvore inteira aparece, com os ramos irmãos; aula ainda sem vídeo
     * pesquisa pelo nome dela.
     */
    private fun showCourses(fromResult: Boolean) {
        if (!dataReady()) return
        onHome = false
        onSearchResults = false
        onAiAssistant = false
        onCourses = true
        coursesReturnToResult = fromResult && current != null
        openingSearchVideoId = null
        playerLoadGeneration++
        playerMode = "none"
        searchResultsWebView?.destroy()
        searchResultsWebView = null
        if (::webView.isInitialized) webView.loadUrl("about:blank")
        val root = rootLayout()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(14), dp(4))
        }
        header.addView(iconButton(IconKind.BACK, "Voltar", boxed = false) { leaveCourses() }
            .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = 0 })
        header.addView(icon(IconKind.BOOKMARK, 20, accent))
        header.addView(oneLine(label("Meus cursos", 17f, textMain, true))
            .apply { setPadding(dp(7), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(smallButton("Adicionar", 12.5f) { showAddTutorial() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
        })
        root.addView(header)
        root.addView(label("Cada vídeo salvo vira uma aula na árvore do assunto maior: " +
            "ramos, módulos e aulas na ordem de aprendizado.",
            12.5f, textMuted).apply { setPadding(dp(14), 0, dp(14), dp(4)) })
        // Mapeamento completo da categoria principal, do início ao fim.
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(2), dp(14), dp(8))
            addView(iconChip(IconKind.AI, "Mapear categoria com IA", 12.5f,
                filled = true) { showMapCategoryDialog() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
            })
        })
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        coursesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(14), dp(14))
        }
        scroll.addView(coursesContainer)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        root.requestApplyInsets()
        renderCoursesAsync()
    }

    private fun leaveCourses() {
        if (coursesReturnToResult && current != null) showResult() else showHome()
    }

    /**
     * Monta os cursos fora da thread principal e só desenha os
     * cabeçalhos: ramo, módulo e aulas só são montados quando abertos.
     * Antes, abrir Meus cursos criava as 211+ linhas de aula de uma vez
     * (e remontava tudo a cada toque) — era a travada.
     */
    private fun renderCoursesAsync() {
        if (!::coursesContainer.isInitialized || !onCourses) return
        val generation = ++coursesGeneration
        val snapshotTutorials = tutorials.toList()
        val snapshotPlans = aiPlans.toList()
        if (coursesContainer.childCount == 0) {
            coursesContainer.addView(label("Carregando cursos...", 13f, textMuted)
                .apply { setPadding(0, dp(12), 0, 0) })
        }
        Thread {
            val courses = CourseLogic.buildCourses(snapshotTutorials, snapshotPlans)
            runOnUiThread {
                if (!onCourses || generation != coursesGeneration ||
                    !::coursesContainer.isInitialized) return@runOnUiThread
                // Abre expandido o curso da aula atual (ou o primeiro) e o
                // caminho até ela, sem montar o resto da árvore.
                if (expandedCourses.isEmpty()) {
                    val currentCourse = courses.firstOrNull { c ->
                        c.modules.any { m -> m.lessons.any { it.tutorial?.id == current?.id } }
                    } ?: courses.firstOrNull()
                    currentCourse?.let { course ->
                        expandedCourses += course.id
                        expandPathToCurrent(course)
                    }
                }
                renderCourseHeaders(courses)
            }
        }.start()
    }

    /** Marca expandidos só os ramos/módulo do caminho até a aula atual. */
    private fun expandPathToCurrent(course: CourseView) {
        val currentId = current?.id ?: return
        fun walk(branch: CourseBranchView, path: List<String>): Boolean {
            val here = if (branch.title.isBlank()) path else path + branch.title
            for (mod in branch.modules) {
                if (mod.lessons.any { it.tutorial?.id == currentId }) {
                    var prefix = course.id
                    for (segment in here) {
                        prefix += "|" + segment
                        expandedBranches += prefix
                    }
                    expandedModules += prefix + "|M:" + mod.title
                    return true
                }
            }
            return branch.branches.any { walk(it, here) }
        }
        course.branches.any { walk(it, emptyList()) }
    }

    private fun renderCourseHeaders(courses: List<CourseView>) {
        coursesContainer.removeAllViews()
        for (course in courses) coursesContainer.addView(courseBox(course))
    }

    /** Caixa do curso: cabeçalho sempre; ramos só quando aberto. */
    private fun courseBox(course: CourseView): LinearLayout {
        var open = course.id in expandedCourses
        var childrenBuilt = false
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 14, if (open) accent else stroke)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        val childrenBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (open) View.VISIBLE else View.GONE
        }
        fun buildChildren() {
            if (childrenBuilt) return
            childrenBuilt = true
            childrenBox.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, dp(2))
                addView(iconChip(IconKind.AI,
                    "Mapear esta categoria do início ao fim", 12f) {
                    mapCategoryWithAi(course.title)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
                })
            })
            for (branch in course.branches)
                childrenBox.addView(branchView(course.id, branch, 0, course.id))
        }
        val chevron = icon(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN,
            18, textMuted)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            setOnClickListener {
                open = !open
                if (open) { expandedCourses += course.id; buildChildren() }
                else expandedCourses -= course.id
                childrenBox.visibility = if (open) View.VISIBLE else View.GONE
                box.background = rounded(card, 14, if (open) accent else stroke)
                chevron.setKind(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN)
            }
        }
        head.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(oneLine(label("Curso ${course.title}", 15.5f, textMain, true)))
            addView(label(
                "${course.savedCount} de ${course.plannedCount} aulas com vídeo salvo",
                12f, textMuted).apply { setPadding(0, dp(3), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chevron)
        box.addView(head)
        box.addView(childrenBox)
        if (open) buildChildren()
        return box
    }

    /**
     * Ramo preguiçoso: cabeçalho tocável; filhos e módulos só são
     * montados na primeira abertura, e fechar só esconde (sem remontar).
     */
    private fun branchView(courseId: String, branch: CourseBranchView,
                           depth: Int, parentKey: String): LinearLayout {
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (branch.title.isBlank()) {
            // Módulos direto no curso: cabeçalhos de módulo, aulas preguiçosas.
            branch.modules.forEachIndexed { mi, mod ->
                container.addView(moduleView(parentKey, mi, mod, depth))
            }
            for (child in branch.branches)
                container.addView(branchView(courseId, child, depth, parentKey))
            return container
        }
        val key = parentKey + "|" + branch.title
        var open = key in expandedBranches
        var childrenBuilt = false
        val childrenBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (open) View.VISIBLE else View.GONE
        }
        fun buildChildren() {
            if (childrenBuilt) return
            childrenBuilt = true
            val childDepth = depth + 1
            branch.modules.forEachIndexed { mi, mod ->
                childrenBox.addView(moduleView(key, mi, mod, childDepth))
            }
            for (child in branch.branches)
                childrenBox.addView(branchView(courseId, child, childDepth, key))
        }
        val lessonCount = branch.allModules.sumOf { it.lessons.size }
        val savedCount = branch.allModules.sumOf { mod ->
            mod.lessons.count { it.tutorial != null }
        }
        val chevron = icon(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN,
            16, textMuted)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            setPadding(dp(depth * 14), dp(if (depth == 0) 13 else 10), 0, dp(2))
            setOnClickListener {
                open = !open
                if (open) { expandedBranches += key; buildChildren() }
                else expandedBranches -= key
                childrenBox.visibility = if (open) View.VISIBLE else View.GONE
                chevron.setKind(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN)
            }
        }
        head.addView(oneLine(label(branch.title,
            if (depth == 0) 14f else 13f,
            if (depth == 0) accent else textMain, true)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(label("$savedCount/$lessonCount", 11f, textMuted))
        head.addView(chevron.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4)
        })
        container.addView(head)
        container.addView(childrenBox)
        if (open) buildChildren()
        return container
    }

    /** Módulo preguiçoso: as linhas de aula só nascem ao abrir o módulo. */
    private fun moduleView(parentKey: String, moduleIndex: Int,
                           mod: CourseModuleView, depth: Int): LinearLayout {
        val key = parentKey + "|M:" + mod.title
        var open = key in expandedModules
        var lessonsBuilt = false
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val lessonsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (open) View.VISIBLE else View.GONE
        }
        fun buildLessons() {
            if (lessonsBuilt) return
            lessonsBuilt = true
            for (lesson in mod.lessons)
                lessonsBox.addView(lessonRow(lesson, indentDp = depth * 14))
        }
        val savedCount = mod.lessons.count { it.tutorial != null }
        val chevron = icon(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN,
            15, textMuted)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            setPadding(dp(depth * 14), dp(10), 0, dp(2))
            setOnClickListener {
                open = !open
                if (open) { expandedModules += key; buildLessons() }
                else expandedModules -= key
                lessonsBox.visibility = if (open) View.VISIBLE else View.GONE
                chevron.setKind(if (open) IconKind.CHEVRON_UP else IconKind.CHEVRON_DOWN)
            }
        }
        head.addView(oneLine(label("Módulo ${moduleIndex + 1} — ${mod.title}",
            12.5f, accent, true)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(label("$savedCount/${mod.lessons.size}", 11f, textMuted))
        head.addView(chevron.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(4)
        })
        container.addView(head)
        container.addView(lessonsBox)
        if (open) buildLessons()
        return container
    }

    /** Linha da aula: salva abre o player; sem vídeo, pesquisa o nome dela no app. */
    private fun lessonRow(lesson: CourseLesson, indentDp: Int = 0): LinearLayout {
        val saved = lesson.tutorial
        var isDone = saved != null && CourseLogic.lessonDone(saved, done)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            background = rounded(if (saved != null) card2 else bg, 10, stroke)
            setPadding(dp(9), dp(8), dp(9), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6); marginStart = dp(indentDp) }
            setOnClickListener {
                if (saved != null) openTutorial(saved)
                // Pesquisa pelo nome da aula (+ ramo); o tema guardado é a
                // própria consulta, para o vídeo escolhido cair nesta aula.
                else showInternalSearch(lesson.searchQuery, topic = lesson.searchQuery)
            }
        }
        val statusLabel = label("", 11.5f, textMuted).apply { setPadding(0, dp(3), 0, 0) }
        fun refreshDone() {
            statusLabel.text = when {
                saved == null -> "Ainda sem vídeo — pesquisar"
                isDone -> "Vídeo salvo · concluída"
                else -> "Vídeo salvo"
            }
        }
        // Concluído da aula: tocar marca/desmarca todos os capítulos dela,
        // atualizando só esta linha (sem remontar a árvore inteira).
        val checkIcon = IconView(this,
            if (isDone) IconKind.CHECK_ON else IconKind.CHECK_OFF,
            if (saved != null) textMuted else stroke).apply {
            isClickable = false; isFocusable = false
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        }
        row.addView(FrameLayout(this).apply {
            contentDescription = if (saved != null) "Marcar aula como concluída" else "Aula ainda sem vídeo"
            isClickable = saved != null; isFocusable = saved != null
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            addView(checkIcon)
            if (saved != null) setOnClickListener {
                val keys = saved.chapters.indices.map { "${saved.id}:$it" }
                isDone = !isDone
                if (isDone) done.addAll(keys) else done.removeAll(keys.toSet())
                TutorialStore.saveDone(this@MainActivity, done)
                checkIcon.setKind(if (isDone) IconKind.CHECK_ON else IconKind.CHECK_OFF)
                refreshDone()
            }
        })
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(oneLine(label("Aula %02d — %s".format(lesson.number, lesson.title),
                13.5f, if (saved != null) textMain else textMuted, saved != null)))
            addView(statusLabel)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        refreshDone()
        row.addView(icon(if (saved != null) IconKind.PLAY else IconKind.SEARCH, 18,
            if (saved != null) accent else textMuted))
        return row
    }

    /** Diálogo para mapear uma categoria principal do início ao fim. */
    private fun showMapCategoryDialog() {
        val categoryF = field("Categoria principal (ex.: Música, Programação, Violão)")
        AlertDialog.Builder(this).setTitle("Mapear categoria com IA")
            .setView(dialogBox(
                label("A IA mapeia a categoria do início ao fim: árvore completa " +
                    "do campo, do primeiro fundamento ao mais avançado, sem buraco.",
                    13f, textMuted).apply { setLineSpacing(0f, 1.2f) },
                categoryF))
            .setPositiveButton("Mapear") { _, _ ->
                val category = categoryF.text.toString().trim()
                if (category.isEmpty()) toast("Digite a categoria para mapear.")
                else mapCategoryWithAi(category)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    /**
     * IA mapeia a categoria principal do início ao fim e guarda a árvore
     * completa no aparelho, fundindo com o curso que já existe do mesmo
     * campo (expandindo, sem apagar vídeo/capítulos/concluído).
     * [onDone] recebe a mensagem de resultado (para a conversa com a IA).
     */
    private fun mapCategoryWithAi(category: String,
                                  onDone: ((String) -> Unit)? = null) {
        val (provider, key) = activeAi() ?: run {
            val msg = "Cole sua chave Gemini ou NVIDIA para a IA mapear a categoria."
            toast(msg); onDone?.invoke(msg); showAiSettings()
            return
        }
        if (mappingCategory != null) {
            val msg = "Já estou mapeando $mappingCategory. Espera terminar."
            toast(msg); onDone?.invoke(msg)
            return
        }
        mappingCategory = category
        toast("Mapeando $category do início ao fim com a IA...")
        val snapshotPlans = aiPlans.toList()
        Thread {
            // Curso que já existe do campo: árvore da IA guardada ou mapa
            // pronto — a IA reusa e completa, sem criar curso separado.
            val existingAi = CourseLogic.normalizeAiPlans(snapshotPlans)
                .firstOrNull { plan ->
                    CourseLogic.subjectKey(plan.title) ==
                        CourseLogic.subjectKey(category) ||
                        CourseLogic.branchTitles(plan).any {
                            CourseLogic.subjectKey(it) ==
                                CourseLogic.subjectKey(category)
                        }
                }
            val existing = existingAi ?: CourseLogic.knownSubjectOf(category)
            val result = try {
                val incoming = AiClient.mapCategory(provider, key, category, existing)
                // Fusão pesada fora da tela.
                Result.success(CourseLogic.mergeAiPlan(existing, incoming))
            } catch (e: Exception) {
                Result.failure(e)
            }
            runOnUiThread {
                mappingCategory = null
                result.onSuccess { merged ->
                    aiPlans.removeAll {
                        CourseLogic.subjectKey(it.title) ==
                            CourseLogic.subjectKey(merged.title) ||
                            CourseLogic.branchTitles(merged).any { branch ->
                                CourseLogic.subjectKey(branch) ==
                                    CourseLogic.subjectKey(it.title)
                            }
                    }
                    aiPlans.add(0, merged)
                    TutorialStore.saveAiPlans(this, aiPlans)
                    val lessons = merged.modules.sumOf { it.lessons.size }
                    val msg = "Categoria mapeada do início ao fim: Curso " +
                        "${merged.title}, $lessons aulas na árvore completa."
                    toast(msg)
                    onDone?.invoke(msg)
                    if (onCourses) renderCoursesAsync()
                }.onFailure { e ->
                    val msg = e.message ?: "A IA não conseguiu mapear a categoria."
                    toast(msg)
                    onDone?.invoke(msg)
                }
            }
        }.start()
    }

    /**
     * Conversa com a IA pelo ícone no lugar da lupa: mandar mensagem,
     * perguntar e pedir para ela fazer alguma coisa no app (mapear a
     * categoria, montar curso, gerar tópicos, pesquisar, abrir aula).
     */
    private fun showAiAssistant() {
        if (!dataReady()) return
        aiReturnToResult = !onHome && current != null && !onCourses
        onHome = false
        onCourses = false
        onSearchResults = false
        onAiAssistant = true
        openingSearchVideoId = null
        playerLoadGeneration++
        if (::webView.isInitialized) webView.loadUrl("about:blank")
        searchResultsWebView?.destroy()
        searchResultsWebView = null
        val root = rootLayout()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(14), dp(4))
        }
        header.addView(iconButton(IconKind.BACK, "Voltar", boxed = false) {
            leaveAiAssistant()
        }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = 0 })
        header.addView(icon(IconKind.AI, 22, accent))
        header.addView(oneLine(label("IA do TutorialAI", 17f, textMain, true))
            .apply { setPadding(dp(7), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        root.addView(label("Mande mensagem, pergunte ou peça para ela fazer algo: " +
            "\"mapeia a categoria música\", \"monta um curso de violão\", " +
            "\"gera os tópicos desse vídeo\", \"acha a aula de mixagem\".",
            12.5f, textMuted).apply {
                setPadding(dp(14), 0, dp(14), dp(8)); setLineSpacing(0f, 1.2f)
            })
        // Atalhos rápidos dos pedidos mais comuns.
        val quickScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(14), 0, dp(14), dp(8))
        }
        val quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Mapeia a categoria música", "Monta um curso de violão",
            "Gera os tópicos desse vídeo", "Acha a aula de mixagem")
            .forEach { suggestion ->
                quick.addView(smallButton(suggestion, 12f) {
                    aiField.setText(suggestion); sendAiMessage()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
                        .apply { marginEnd = dp(6) }
                })
            }
        quickScroll.addView(quick)
        root.addView(quickScroll)

        aiChatBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(2), dp(14), dp(10))
        }
        aiChatScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        aiChatScroll.addView(aiChatBox)
        root.addView(aiChatScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (aiMessages.isEmpty()) {
            aiMessages += "IA" to if (activeAi() == null)
                "Oi! Para eu conversar e fazer coisas no app, cole sua chave " +
                    "Gemini ou NVIDIA no ícone de pessoa, em IA do chatbot."
            else "Oi! Pergunte qualquer coisa ou peça: mapear uma categoria " +
                "do início ao fim, montar um curso, gerar os tópicos do vídeo, " +
                "pesquisar ou abrir uma aula."
        }
        for ((who, text) in aiMessages) addAiBubble(who, text, scroll = false)
        aiChatScroll.post { aiChatScroll.fullScroll(View.FOCUS_DOWN) }

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(12))
            setBackgroundColor(bg)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, 24, accent); setPadding(dp(6), 0, dp(3), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        }
        row.addView(iconButton(IconKind.AI, "IA do TutorialAI", boxed = false,
            touchDp = 40, iconDp = 21) {
            if (::aiField.isInitialized) showKeyboard(aiField)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT)
        })
        aiField = EditText(this).apply {
            hint = "Mensagem para a IA..."
            setHintTextColor(textMuted); setTextColor(textMain); textSize = 13.5f
            includeFontPadding = false; background = null
            setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(2), 0, dp(4), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE) {
                    sendAiMessage(); true
                } else false
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                    sendAiMessage(); true
                } else false
            }
        }
        row.addView(aiField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(iconButton(IconKind.MIC, "Falar com a IA", boxed = false,
            touchDp = 44) {
            voiceForAi = true; voiceForSearch = false; startVoice()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { marginStart = dp(2) }
        })
        row.addView(sendButton("Enviar para a IA") { sendAiMessage() })
        bottom.addView(row)
        root.addView(bottom)
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun leaveAiAssistant() {
        if (aiReturnToResult && current != null) showResult() else showHome()
    }

    /** Bolha da conversa com a IA, acrescentada sem remontar a tela. */
    private fun addAiBubble(who: String, text: String, scroll: Boolean = true,
                            actionLabel: String? = null,
                            onAction: (() -> Unit)? = null) {
        val mine = who == "Você"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(if (mine) card2 else card, 12, stroke)
            setPadding(dp(11), dp(8), dp(11), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(7) }
        }
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            if (!mine) addView(icon(IconKind.AI, 14, accent))
            addView(label(who, 10.5f, accent, true)
                .apply { setPadding(if (mine) 0 else dp(5), 0, 0, 0) })
        })
        box.addView(label(text, 13.5f, textMain).apply {
            setPadding(0, dp(3), 0, 0); setLineSpacing(0f, 1.2f)
        })
        if (actionLabel != null && onAction != null) {
            box.addView(smallButton(actionLabel, 12.5f, selected = true) { onAction() }
                .apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
                        .apply { topMargin = dp(8) }
                })
        }
        aiChatBox.addView(box)
        if (scroll) aiChatScroll.post { aiChatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun sendAiMessage() {
        if (!::aiField.isInitialized) return
        val request = aiField.text.toString().trim()
        if (request.isEmpty()) {
            toast("Digite uma mensagem ou toque no microfone")
            showKeyboard(aiField)
            return
        }
        hideKeyboard(aiField)
        aiField.setText("")
        aiMessages += "Você" to request
        addAiBubble("Você", request)
        val ai = activeAi()
        if (ai == null) {
            // Sem chave, explica onde colar — e pedido claro ainda pode
            // abrir a configuração direto, sem fingir que executou.
            val msg = "Sem chave eu não consigo conversar nem executar. " +
                "Cole sua chave Gemini ou NVIDIA no ícone de pessoa, em IA do chatbot."
            aiMessages += "IA" to msg
            addAiBubble("IA", msg, actionLabel = "Colar minha chave") { showAiSettings() }
            return
        }
        val (provider, key) = ai
        addAiBubble("IA", "Pensando...")
        val thinking = aiChatBox.getChildAt(aiChatBox.childCount - 1)
        val snapshotTutorials = tutorials.toList()
        val snapshotPlans = aiPlans.toList()
        val currentTitle = current?.title ?: ""
        Thread {
            // Resumo dos cursos fora da tela (montar a árvore pode pesar).
            val summary = try {
                CourseLogic.buildCourses(snapshotTutorials, snapshotPlans)
                    .joinToString("; ") {
                        "${it.title} (${it.savedCount}/${it.plannedCount} aulas com vídeo)"
                    }
            } catch (e: Exception) { "" }
            val reply = try {
                val text = AiClient.chat(provider, key,
                    AiAssistantLogic.buildAssistantPrompt(request, summary, currentTitle))
                val parsed = AiAssistantLogic.parseAssistantReply(text)
                // IA respondeu sem ação mas o pedido era claro: executa o pedido.
                if (parsed.action == AiAction.None)
                    AiAssistantLogic.localAction(request)
                        ?.let { parsed.copy(action = it) } ?: parsed
                else parsed
            } catch (e: Exception) {
                val local = AiAssistantLogic.localAction(request)
                if (local != null) AiAssistantReply(
                    "A IA não respondeu agora, mas entendi o pedido e vou executar.",
                    local)
                else AiAssistantReply(
                    e.message ?: "A IA não respondeu. Tente de novo.", AiAction.None)
            }
            runOnUiThread {
                if (thinking.parent == aiChatBox) aiChatBox.removeView(thinking)
                aiMessages += "IA" to reply.answer
                addAiBubble("IA", reply.answer)
                executeAiAction(reply.action)
            }
        }.start()
    }

    /** Executa o que a IA decidiu (ou o pedido claro) dentro do app. */
    private fun executeAiAction(action: AiAction) {
        when (action) {
            is AiAction.None -> Unit
            is AiAction.MapCategory -> {
                val msg = "Mapeando ${action.category} do início ao fim..."
                aiMessages += "IA" to msg
                addAiBubble("IA", msg)
                mapCategoryWithAi(action.category) { result ->
                    aiMessages += "IA" to result
                    if (onAiAssistant) addAiBubble("IA", result,
                        actionLabel = "Ver em Meus cursos") { showCourses(fromResult = false) }
                }
            }
            is AiAction.GenerateTopics -> {
                val t = current
                if (t == null) {
                    val msg = "Abra um vídeo primeiro e eu gero os tópicos dele."
                    aiMessages += "IA" to msg
                    addAiBubble("IA", msg)
                } else {
                    generateTopicsWithAi(t)
                    openTutorial(t)
                }
            }
            is AiAction.Search -> search(action.query)
            is AiAction.Open -> openCourseOrLesson(action.query)
        }
    }

    /** "Acha a aula de mixagem" / "abre o curso de música", sem travar a tela. */
    private fun openCourseOrLesson(query: String) {
        val snapshotTutorials = tutorials.toList()
        val snapshotPlans = aiPlans.toList()
        Thread {
            val courses = CourseLogic.buildCourses(snapshotTutorials, snapshotPlans)
            val normQuery = TutorialLogic.normalize(query)
            val words = TutorialLogic.wordsOf(normQuery).filter { it.length > 2 }
            fun score(text: String): Int {
                val norm = TutorialLogic.normalize(text)
                return words.count { norm.contains(it) } +
                    if (norm.contains(normQuery)) 3 else 0
            }
            val course = courses.maxByOrNull { score(it.title) }
                ?.takeIf { score(it.title) > 0 }
            var bestLesson: CourseLesson? = null
            var bestScore = 0
            for (c in courses) for (mod in c.modules) for (lesson in mod.lessons) {
                val lessonScore = score(lesson.title) * 2 + score(mod.title) +
                    score(lesson.branchTitle)
                if (lessonScore > bestScore) { bestScore = lessonScore; bestLesson = lesson }
            }
            runOnUiThread {
                val lesson = bestLesson
                when {
                    lesson?.tutorial != null && bestScore >= 2 ->
                        openTutorial(lesson.tutorial)
                    lesson != null && bestScore >= 2 ->
                        showInternalSearch(lesson.searchQuery, topic = lesson.searchQuery)
                    course != null -> {
                        expandedCourses += course.id
                        showCourses(fromResult = false)
                    }
                    else -> search(query)
                }
            }
        }.start()
    }

    private fun showHistory() {
        val h = historyCache
        AlertDialog.Builder(this).setTitle("Histórico de perguntas")
            .setMessage(if (h.isEmpty()) "Nenhuma pergunta ainda." else h.joinToString("\n\n"))
            .setPositiveButton("Fechar", null).show()
    }

    /**
     * Backup dos dados: exportar gera um arquivo JSON (tutoriais,
     * cursos, concluído, histórico) para guardar onde quiser; importar
     * mescla ou substitui sem apagar o estado anterior (ele vira a
     * cópia de reserva automática). A chave de IA não vai no arquivo:
     * ela é criptografada com chave deste aparelho.
     */
    private fun showBackupMenu() {
        if (!dataReady()) return
        AlertDialog.Builder(this).setTitle("Backup dos dados")
            .setMessage("Exportar salva um arquivo com seus tutoriais, cursos, " +
                "aulas concluídas e histórico. Importar lê esse arquivo de volta. " +
                "A chave de IA não entra no backup (fica só neste aparelho).")
            .setItems(arrayOf("Exportar backup", "Importar backup")) { _, which ->
                if (which == 0) {
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "application/json"
                        putExtra(Intent.EXTRA_TITLE, "tutorialai-backup.json")
                    }
                    try { startActivityForResult(intent, 1001) }
                    catch (e: Exception) { toast("Não consegui abrir o seletor de arquivos.") }
                } else {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    try { startActivityForResult(intent, 1002) }
                    catch (e: Exception) { toast("Não consegui abrir o seletor de arquivos.") }
                }
            }.setNegativeButton("Fechar", null).show()
    }

    private fun writeBackupTo(uri: Uri) {
        val json = TutorialStore.exportBackupJson(
            tutorials.toList(), aiPlans.toList(), done.toSet(), historyCache.toList())
        Thread {
            val ok = try {
                contentResolver.openOutputStream(uri)?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                } != null
            } catch (e: Exception) { false }
            runOnUiThread {
                toast(if (ok) "Backup exportado: ${tutorials.size} tutoriais e " +
                    "${aiPlans.size} cursos salvos no arquivo."
                else "Não consegui gravar o arquivo de backup.")
            }
        }.start()
    }

    private fun readBackupFrom(uri: Uri) {
        Thread {
            val raw = try {
                contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
            } catch (e: Exception) { null }
            val backup = raw?.let { TutorialStore.parseBackupJson(it) }
            runOnUiThread {
                if (backup == null) {
                    toast("Esse arquivo não é um backup válido do TutorialAI. " +
                        "Nada foi alterado.")
                    return@runOnUiThread
                }
                AlertDialog.Builder(this).setTitle("Importar backup")
                    .setMessage("O arquivo tem ${backup.tutorials.size} tutoriais, " +
                        "${backup.aiPlans.size} cursos e ${backup.done.size} aulas " +
                        "concluídas.\n\nMesclar junta com o que já está no app " +
                        "sem perder nada. Substituir troca tudo pelo backup " +
                        "(o estado atual vira a cópia de reserva).")
                    .setPositiveButton("Mesclar") { _, _ -> applyBackup(backup, merge = true) }
                    .setNeutralButton("Substituir tudo") { _, _ -> applyBackup(backup, merge = false) }
                    .setNegativeButton("Cancelar", null).show()
            }
        }.start()
    }

    private fun applyBackup(backup: BackupData, merge: Boolean) {
        if (merge) {
            tutorials = DataRecovery.mergeTutorials(tutorials, backup.tutorials)
                .toMutableList()
            aiPlans = DataRecovery.mergePlans(aiPlans, backup.aiPlans).toMutableList()
            done = (done + backup.done).toMutableSet()
            historyCache = (backup.history + historyCache).distinct()
                .take(50).toMutableList()
        } else {
            tutorials = backup.tutorials.toMutableList()
            aiPlans = backup.aiPlans.toMutableList()
            done = backup.done.toMutableSet()
            historyCache = backup.history.take(50).toMutableList()
        }
        current = null
        TutorialStore.saveImported(this, tutorials, aiPlans, done, historyCache)
        scheduleMigration(tutorials.toList(), aiPlans.toList())
        toast("Backup importado: ${tutorials.size} tutoriais e ${aiPlans.size} cursos.")
        showHome()
    }

    private fun showAiSettings() {
        var provider = AiKeyStore.provider(this)
        val info = label(
            "Cole sua chave: a IA passa a fazer os tópicos dos vídeos salvos " +
            "e a reconhecer o curso, o módulo e a aula de cada um. " +
            "Uma IA por vez, chave criptografada só neste aparelho.",
            13f, textMuted).apply { setLineSpacing(0f, 1.2f) }
        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        val keyF = field("Cole a chave da IA ativa")
        val status = label("", 12.5f, textMuted).apply { setPadding(0, dp(9), 0, 0) }
        lateinit var geminiBtn: Button; lateinit var nvidiaBtn: Button
        lateinit var testBtn: Button
        fun providerName() = if (provider == "nvidia") "NVIDIA" else "Gemini"
        fun refresh() {
            geminiBtn.text = "Gemini"; nvidiaBtn.text = "NVIDIA"
            geminiBtn.background = rounded(if (provider == "gemini") accent else card, 16, stroke)
            nvidiaBtn.background = rounded(if (provider == "nvidia") accent else card, 16, stroke)
            geminiBtn.setTextColor(if (provider == "gemini") Color.WHITE else textMuted)
            nvidiaBtn.setTextColor(if (provider == "nvidia") Color.WHITE else textMuted)
            val has = !AiKeyStore.loadKey(this, provider).isNullOrEmpty()
            keyF.hint = if (has) "Chave salva (cole outra para trocar)" else "Cole a chave da IA ativa"
            status.text = if (has) "Chave ${providerName()} salva neste aparelho."
                else "Sem chave ${providerName()} salva ainda."
            status.setTextColor(textMuted)
        }
        geminiBtn = smallButton("Gemini", 13f) { provider = "gemini"; refresh() }
            .apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)) }
        nvidiaBtn = smallButton("NVIDIA", 13f) { provider = "nvidia"; refresh() }
            .apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
                    .apply { marginStart = dp(8) }
            }
        toggleRow.addView(geminiBtn); toggleRow.addView(nvidiaBtn)
        // Testar salva a chave colada e confirma na hora se ela funciona.
        testBtn = smallButton("Testar chave", 13f, selected = true) {
            val typed = keyF.text.toString().trim()
            if (typed.isNotEmpty()) {
                AiKeyStore.setProvider(this, provider)
                AiKeyStore.saveKey(this, provider, typed)
            }
            val key = typed.ifEmpty { AiKeyStore.loadKey(this, provider) ?: "" }
            if (key.isEmpty()) {
                status.text = "Cole a chave ${providerName()} primeiro."
                status.setTextColor(textMuted)
                return@smallButton
            }
            val testingProvider = provider
            testBtn.isEnabled = false
            status.text = "Testando a chave ${providerName()}..."
            status.setTextColor(textMuted)
            Thread {
                val error = try { AiClient.testKey(testingProvider, key); null }
                    catch (e: Exception) { e.message ?: "A IA não respondeu." }
                runOnUiThread {
                    testBtn.isEnabled = true
                    if (error == null) {
                        AiKeyStore.setProvider(this, testingProvider)
                        status.text = "Chave funcionando. A IA já faz os tópicos " +
                            "e reconhece o curso dos vídeos que você salvar."
                        status.setTextColor(accent)
                        toast("Chave ${if (testingProvider == "nvidia") "NVIDIA" else "Gemini"} funcionando.")
                    } else {
                        status.text = error
                        status.setTextColor(textMain)
                    }
                }
            }.start()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { topMargin = dp(10) }
        }
        refresh()
        AlertDialog.Builder(this).setTitle("IA do chatbot")
            .setView(ScrollView(this).apply {
                addView(dialogBox(info, toggleRow, keyF, testBtn, status,
                    label("Gemini: aistudio.google.com/apikey\nNVIDIA: build.nvidia.com, Generate API Key",
                        12f, textMuted).apply { setPadding(0, dp(9), 0, 0) }))
            })
            .setPositiveButton("Salvar") { _, _ ->
                AiKeyStore.setProvider(this, provider)
                val k = keyF.text.toString().trim()
                if (k.isNotEmpty()) AiKeyStore.saveKey(this, provider, k)
                val has = !AiKeyStore.loadKey(this, provider).isNullOrEmpty()
                toast(if (has) "IA ativa: ${providerName()}. Salve um vídeo e ela faz os tópicos."
                    else "Sem chave: o app continua pelas regras, sem IA.")
            }
            .setNeutralButton("Apagar chave") { _, _ ->
                AiKeyStore.deleteKey(this, provider); toast("Chave apagada.")
            }
            .setNegativeButton("Cancelar", null).show()
    }

    override fun onBackPressed() {
        if (fullscreenView != null) { webView.webChromeClient?.onHideCustomView(); return }
        if (onSearchResults) {
            val results = searchResultsWebView
            if (results != null && results.canGoBack()) results.goBack() else showHome()
            return
        }
        if (onAiAssistant) { leaveAiAssistant(); return }
        if (onCourses) { leaveCourses(); return }
        if (!onHome) { showHome(); return }
        super.onBackPressed()
    }

    override fun onDestroy() {
        searchResultsWebView?.destroy()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}

/** Ícones desenhados em Canvas (sem emoji, sem imagem externa). Grade 24x24. */
enum class IconKind {
    ROBOT, ROBOT_BIG, PERSON, HISTORY, BOOKMARK, MORE, BACK, SEARCH, MIC, SEND,
    BULB, PYTHON, PALETTE, BOLT, PLAY, CHEVRON_UP, CHEVRON_DOWN,
    CHECK_ON, CHECK_OFF, FOCUS, AI
}

class IconView(context: Context, private var kind: IconKind,
               private val tint: Int = Color.parseColor("#C7D2E4")) : View(context) {
    /** Troca o desenho no lugar (chevron/concluído) sem remontar a tela. */
    fun setKind(newKind: IconKind) { kind = newKind; invalidate() }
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
            IconKind.AI -> {
                // Sparkles de IA desenhados: estrela de 4 pontas + menor.
                fill.color = Color.parseColor("#38BDF8")
                val big = android.graphics.Path().apply {
                    moveTo(10f, 2.6f)
                    quadTo(10.8f, 8.2f, 16.4f, 9f)
                    quadTo(10.8f, 9.8f, 10f, 15.4f)
                    quadTo(9.2f, 9.8f, 3.6f, 9f)
                    quadTo(9.2f, 8.2f, 10f, 2.6f)
                    close()
                }
                canvas.drawPath(big, fill)
                fill.color = Color.parseColor("#BAE6FD")
                val small = android.graphics.Path().apply {
                    moveTo(18.6f, 13.2f)
                    quadTo(19.1f, 16.7f, 22.4f, 17.2f)
                    quadTo(19.1f, 17.7f, 18.6f, 21.2f)
                    quadTo(18.1f, 17.7f, 14.8f, 17.2f)
                    quadTo(18.1f, 16.7f, 18.6f, 13.2f)
                    close()
                }
                canvas.drawPath(small, fill)
                canvas.drawCircle(19.2f, 5.4f, 1.25f, fill)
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
            IconKind.FOCUS -> {
                // Alvo: círculos concêntricos + ponto central + marcas.
                stroke.color = tint; stroke.strokeWidth = 1.8f
                canvas.drawCircle(12f, 12f, 8.6f, stroke)
                canvas.drawCircle(12f, 12f, 4.8f, stroke)
                fill.color = tint
                canvas.drawCircle(12f, 12f, 1.9f, fill)
                val ticks = android.graphics.Path().apply {
                    moveTo(12f, 1.6f); lineTo(12f, 4.6f)
                    moveTo(12f, 19.4f); lineTo(12f, 22.4f)
                    moveTo(1.6f, 12f); lineTo(4.6f, 12f)
                    moveTo(19.4f, 12f); lineTo(22.4f, 12f)
                }
                canvas.drawPath(ticks, stroke)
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
