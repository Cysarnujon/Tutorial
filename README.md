# TutorialAI Chatbot

App Android pessoal: assistir tutorial do YouTube com capítulos clicáveis,
passos com botão **Copiar Comando**, progresso "Concluído" e um chatbot que
responde pelo conteúdo do tutorial (e com IA opcional).

## Como funciona

- **Tela inicial** igual à foto: robô azul, "O que você quer aprender
  hoje?", chips (Como criar API, Python, Figma, React) e barra fixa
  "Pesquisar ou colar link do YouTube...". **Resultado só depois da
  pesquisa**: link colado abre aquele vídeo; texto que casa com tutorial
  salvo abre ele; sem casamento, a tela oferece resultados de vídeos
  **dentro do app** (tocar num vídeo abre o tutorial aqui) ou gerar
  tópicos com a IA ativa — sem inventar vídeo e sem abrir link externo.
  Voltar retorna à inicial.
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
  **Gemini ou NVIDIA** colada em menu de opções, em IA do chatbot (criptografada só no aparelho, uma IA
  por vez, padrão do Nexa), responde com IA usando o conteúdo do tutorial
  como contexto.
- Tutorial de exemplo (API REST Node/Express) pré-carregado **já com
  vídeo real ligado**, editável em menu de opções, em Editar capítulos.
- Tutoriais, progresso e histórico de perguntas ficam só no aparelho.

## Limites honestos

- Vídeo sempre dentro do APK: o player usa o embed oficial e, se o dono
  bloqueou a incorporação (erros 101/150/152), tenta a página do vídeo
  numa WebView interna, com os capítulos pulando o tempo nos dois modos.
  Se nem assim tocar (ex.: vídeo privado/removido ou bloqueio da página),
  aparece a capa com aviso honesto e opção de buscar outro vídeo no app —
  nenhum caminho abre o app/site externo.
- Capítulos automáticos dependem da descrição ter os tempos; sem isso,
  cadastre manualmente. Não há transcrição automática do áudio.
- Sem chave de IA, o chatbot só sabe o que está nos capítulos/passos.

## Build

Fontes Kotlin na raiz; `.github/workflows/gerar-apk.yml` monta o projeto
Gradle, roda os testes JVM e gera o APK (artifact `tutorial-release`).
Pacote `com.nexus.tutorial`, minSdk 24, compile/target 35.
