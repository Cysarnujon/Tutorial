# TutorialAI Chatbot

App Android pessoal: assistir tutorial do YouTube com capítulos clicáveis,
passos com botão **Copiar Comando**, progresso "Concluído" e um chatbot que
responde pelo conteúdo do tutorial (e com IA opcional).

## Como funciona

- **Tela principal** igual ao mockup: topo "TutorialAI Chatbot" com
  salvos/histórico/configurações, player YouTube embutido (WebView embed,
  com tela cheia), título, chips de tópicos e capítulos numerados com tempo.
- **Capítulos**: tocar no capítulo ou no chip pula o vídeo para aquele
  instante. Capítulo aberto mostra os passos numerados, **Copiar Comando**
  nos passos com comando e checkbox **Concluído** (persistido).
- **Adicionar tutorial**: cole o link do YouTube. Capítulos vêm da
  descrição colada (linhas `01:15 Título`) ou do cadastro manual:
  `01:15 Título | Passo um; Passo dois $ npm init -y` (depois do `$`
  é o comando copiável). Editar/excluir em ✏️.
- **Chatbot**: campo embaixo com microfone. Sem chave, responde buscando
  nos capítulos/passos e diz honestamente quando não acha. Com chave
  **Gemini ou NVIDIA** colada em ⚙️ (criptografada só no aparelho, uma IA
  por vez, padrão do Nexa), responde com IA usando o conteúdo do tutorial
  como contexto.
- Tutorial de exemplo (API REST Node/Express) pré-carregado e editável:
  cole o link do vídeo em ✏️ para ligar o player.
- Tutoriais, progresso e histórico de perguntas ficam só no aparelho.

## Limites honestos

- O player é o embed oficial do YouTube: vídeo com incorporação desativada
  pelo dono não toca embutido (use "Abrir no YouTube").
- Capítulos automáticos dependem da descrição ter os tempos; sem isso,
  cadastre manualmente. Não há transcrição automática do áudio.
- Sem chave de IA, o chatbot só sabe o que está nos capítulos/passos.

## Build

Fontes Kotlin na raiz; `.github/workflows/gerar-apk.yml` monta o projeto
Gradle, roda os testes JVM e gera o APK (artifact `tutorial-release`).
Pacote `com.nexus.tutorial`, minSdk 24, compile/target 35.
