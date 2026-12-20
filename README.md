# TutorialAI Chatbot

App Android pessoal: assistir tutorial do YouTube com capítulos clicáveis,
passos com botão **Copiar Comando**, progresso "Concluído" e um chatbot que
responde pelo conteúdo do tutorial (e com IA opcional).

## Como funciona

- **Tela inicial** igual à foto: robô azul, "O que você quer aprender
  hoje?", chips (Como criar API, Python, Figma, React) e barra fixa
  "Pesquisar ou colar link do YouTube...". **Resultado só depois da
  pesquisa**: link colado abre aquele vídeo no player; texto que casa com
  tutorial salvo abre ele; sem casamento, a pesquisa vai **direto** aos
  vídeos **dentro do app** (sem cartão intermediário; tocar num vídeo abre
  o tutorial aqui) — sem abrir link externo. Voltar retorna à inicial.
- **Tela de resultado**: topo compacto "TutorialAI Chatbot"
  numa linha com ícones pequenos (salvos/histórico/menu de opções), player YouTube
  **fixo no topo** com o título sobreposto (só tópicos/capítulos rolam),
  chips pequenos e capítulos compactos numerados com tempo. Adicionar/
  editar/IA ficam no menu menu de opções. Insets respeitam barra de status, botões do
  Android e teclado.
- **Capítulos**: tocar no capítulo ou no chip pula o vídeo para aquele
  instante. Capítulo aberto mostra os passos numerados, **Copiar Comando**
  nos passos com comando e checkbox **Concluído** (persistido).
- **Adicionar tutorial**: cole o link do YouTube. Capítulos vêm da
  descrição colada (linhas `01:15 Título`) ou do cadastro manual:
  `01:15 Título | Passo um; Passo dois $ npm init -y` (depois do `$`
  é o comando copiável). Editar/excluir em menu de opções, em Editar capítulos.
- **Chatbot**: campo embaixo com microfone. Sem chave, responde buscando
  nos capítulos/passos e diz honestamente quando não acha. Com chave
  **Gemini ou NVIDIA** colada no ícone de pessoa (ou menu de opções), em
  **IA do chatbot** — com **Salvar** e **Testar chave**, que confirma na
  hora se a chave funciona — responde com IA usando o conteúdo do
  tutorial como contexto. Uma IA por vez, chave criptografada só no aparelho.
- **IA reconhece e faz os tópicos** (com chave ativa): ao salvar/abrir um
  vídeo ainda com o capítulo genérico "Início", a IA gera os **tópicos**
  (capítulos com tempo estimado, passos e comandos) a partir do
  título/descrição/tema e reconhece **curso, módulo e aula** do vídeo,
  montando a hierarquia da matéria mesmo se for matéria nova. A estrutura
  gerada fica guardada no aparelho e é reusada nos próximos vídeos do
  curso. Na tela do vídeo há o botão **Gerar tópicos com IA** (mostra
  "Gerando tópicos com IA..." sem travar a tela). Sem chave, nada muda e
  o app não fica pedindo chave: valem as regras.
- **Meus cursos** (ícone de marcador, menu de opções ou ícone de pessoa
  na inicial): cada vídeo salvo vira uma **aula** de um **curso**,
  organizado por hierarquia de conteúdo (curso -> módulos -> aulas) na
  ordem de aprendizado, do básico ao avançado — não por número no título
  nem por ordem de salvamento. Mesmo com **um vídeo só** salvo, a
  estrutura inteira do curso já aparece: a aula salva no lugar certo e
  os demais módulos/aulas como "Ainda sem vídeo — pesquisar" (tocar
  pesquisa aquele tema dentro do app e o vídeo escolhido entra naquela
  aula). Aula salva abre player + tópicos; o marcador de concluído da
  aula marca todos os capítulos dela. Na tela do vídeo, uma faixa mostra
  o lugar da aula ("Curso FL Studio · Ritmo e batida · Aula 03").
  Classificação sem IA obrigatória: temas conhecidos (FL Studio, Python,
  API/Node, React, Figma, JavaScript, Android/Kotlin, Excel) têm mapa de
  conteúdo próprio e o vídeo entra por palavras-chave do título/tema
  pesquisado; tema desconhecido ganha a estrutura genérica (Primeiros
  passos, Fundamentos, Prática, Aprofundamento, Avançado). **Um curso só
  por matéria**: a identidade é a matéria normalizada, não o nome exato
  que a IA gerou ("Produção Musical com FL Studio" e "Produção Musical
  no FL Studio" são o mesmo curso), e cursos duplicados já guardados se
  fundem automaticamente ao abrir o app, unindo módulos/aulas sem perder
  vídeo, capítulos nem concluído. Vídeo novo da mesma matéria completa o
  curso; se traz assunto relacionado que a hierarquia ainda não tinha, o
  curso **expande**: os módulos/aulas que faltam entram antes/depois na
  ordem de aprendizado, preenchendo as lacunas para ficar completo, em
  vez de criar curso separado — vale para a IA e para as regras. Nome de
  módulo é o assunto ("Módulo 1 — Primeiros passos"), nunca
  "Módulo 1 — Módulo 1 (mais básico)". Tutoriais já salvos viram aulas
  automaticamente, sem perder capítulos/concluído.
- Tutorial de exemplo (API REST Node/Express) pré-carregado **já com
  vídeo real ligado**, editável em menu de opções, em Editar capítulos.
- Tutoriais, progresso e histórico de perguntas ficam só no aparelho.

## Limites honestos

- Vídeo sempre dentro do APK e sempre como **player direto** (embed limpo
  16:9), nunca como página do YouTube: tenta o host youtube.com e, se a
  incorporação for recusada (erros 101/150/152), o host
  youtube-nocookie.com. Dono que desligou a incorporação bloqueia os dois
  hosts — nesse caso aparece a capa do vídeo na área do player, aviso
  curto e botão **Buscar outro vídeo**. Nenhum caminho abre fora do app.
- Sem chave, capítulos automáticos dependem da descrição ter os tempos.
  Com chave, os tempos dos tópicos gerados são estimados pela IA a partir
  do título/descrição (não há transcrição automática do áudio), então
  podem não bater exatamente com o vídeo. Chave recusada ou limite
  gratuito atingido mostram aviso curto e o que já existe não é apagado.
- Sem chave de IA, o chatbot só sabe o que está nos capítulos/passos.

## Build

Fontes Kotlin na raiz; `.github/workflows/gerar-apk.yml` monta o projeto
Gradle, roda os testes JVM e gera o APK (artifact `tutorial-release`).
Pacote `com.nexus.tutorial`, minSdk 24, compile/target 35.
