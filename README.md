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
  vídeo ainda com o capítulo genérico "Início", o app busca a **legenda
  pública do vídeo** (manual do criador ou automática do YouTube, com
  tempos, sem chave e sem baixar áudio) e manda a transcrição para a IA
  gerar tópicos **detalhados passo a passo** do que é dito/feito em cada
  parte — ação exata, onde clicar, o que digitar/configurar, valor usado,
  comandos/valores quando houver — e marcar trechos de **enrolação,
  propaganda, patrocínio, vinheta e "se inscreva"** como capítulos
  **"Pular: ..."** com início e fim. Se o vídeo não tiver legenda
  pública acessível, os tópicos são estimados pelo título/descrição e a
  tela avisa ("sem legenda, tópicos estimados"). Na tela do vídeo há o
  botão **Gerar tópicos com IA**. Sem chave, nada muda e o app não fica
  pedindo chave: valem as regras.
- **Ícone de IA no lugar da lupa** na barra de pesquisa: abre a conversa
  com a IA para mandar mensagem, perguntar qualquer coisa e pedir para
  ela **fazer coisas no app** — "mapeia a categoria música", "monta um
  curso de violão", "gera os tópicos desse vídeo", "acha a aula de
  mixagem", "pesquisa vídeos de ..." — com microfone e atalhos rápidos.
  A IA responde e executa o que é executável (mapear, gerar tópicos,
  pesquisar, abrir curso/aula). Sem chave, explica onde colar a chave.
- **Mapear categoria com IA** (botão em Meus cursos, dentro de cada
  curso ou pedindo no ícone de IA): a IA faz o mapeamento da categoria
  principal **do início ao fim** — árvore completa do campo, do primeiro
  fundamento ao nível mais avançado, com pré-requisitos antes, ramos
  irmãos ao lado e próximos passos depois, sem buraco, podendo passar
  de 100 aulas. A estrutura fica guardada no aparelho, funde com o curso
  que já existe do mesmo campo e continua expandindo com vídeos novos.
- **Botão FOCO** na tela do vídeo (ícone de alvo desenhado, ao lado de
  gerar tópicos): ligado, o player pula sozinho os trechos "Pular" e vai
  direto ao conteúdo, com aviso curto "Pulando propaganda...";
  desligado, vídeo normal. Padrão desligado, estado guardado no
  aparelho, alterna na hora inclusive durante a reprodução. Tocar num
  capítulo "Pular" também salta o trecho.
- **Meus cursos** (ícone de marcador, menu de opções ou ícone de pessoa
  na inicial): hierarquia de conteúdo com o **assunto maior acima da
  ferramenta**, em qualquer vídeo/assunto/matéria — produção musical é
  só o exemplo. O curso é o campo maior e dentro dele há **ramos** (o
  que vem antes, depois e ao lado), módulos e aulas numeradas na ordem
  de aprendizado, **sem título composto com barra**: coisa diferente é
  ramo separado. Exemplo: o curso é **Música** e dentro dele
  **Produção Musical** (DAWs — FL Studio, Ableton Live, Reaper, Logic
  Pro, Cubase, Studio One, Pro Tools —, teoria musical, composição,
  mixagem e masterização) e **Home Studio** (equipamentos, acústica,
  gravação) são ramos distintos — home studio faz parte da música, mas
  não vai junto no título. Vídeo de FL Studio cai em Produção Musical >
  DAWs > FL Studio e vídeo de outra DAW entra no mesmo curso grande, no
  ramo irmão. Idem Python dentro de Programação, Figma dentro de
  Design, Excel dentro de Office, API/Node e React dentro de
  Desenvolvimento Web, Android/Kotlin
  dentro de Desenvolvimento Mobile. Com a chave ativa, a IA sempre
  identifica o assunto maior acima, os irmãos e o antes/depois e monta a
  árvore completa daquele campo — inclusive matéria nova sem mapa
  pronto — reusando e expandindo a árvore guardada para cima e para os
  lados, sem lacunas e sem curso duplicado. **Curso completo sem limite
  pequeno**: quando a IA monta um curso, é curso de verdade, detalhado,
  podendo passar de **100 aulas** — sem teto de linhas, módulos ou aulas
  por módulo no prompt, no parser ou na fusão, e com saída longa da IA
  para a estrutura não vir cortada. Os mapas prontos também são cursos
  longos e completos (Música passa de 200 aulas planejadas; os demais
  passam de 80), não resumos de 13/15 aulas; as regras fazem o mesmo nos
  mapas prontos e, no tema genérico, com ramos de fundamentos, prática e
  avançado (assunto relacionado novo vira ramo irmão). Mesmo com **um
  vídeo só** salvo, a árvore inteira já aparece: a aula salva no lugar
  certo e o resto como "Ainda sem vídeo — pesquisar" (tocar pesquisa
  pelo nome da aula dentro do app e o vídeo escolhido entra naquela
  aula). Na tela do vídeo, a faixa mostra o caminho completo
  ("Música · Produção Musical · DAWs · FL Studio · Ritmo e batida
  · Aula 07"). Cursos antigos/duplicados se fundem e migram
  automaticamente ao abrir o app, sem perder vídeo, capítulos nem
  concluído. A tela é **preguiçosa**: só cabeçalhos de curso aparecem;
  ramo, módulo e linhas de aula só são montados ao abrir, fechar só
  esconde, e marcar concluído atualiza só aquela linha. Migração, fusão
  e montagem da árvore rodam fora da thread principal, com cache da
  árvore montada — curso de 200+ aulas não trava mais a tela.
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
- Legenda só quando o vídeo tem uma pública acessível: legenda manual
  do criador ou automática do YouTube quando gerada e liberada. Vídeo
  sem legenda, com legenda desligada pelo dono, privado, com bloqueio
  de idade/login ou faixa que não baixa cai no estimado por
  título/descrição, com aviso na tela — aí os tempos podem não bater
  exatamente. Legenda automática pode ouvir errado nomes, comandos e
  valores (os tempos são os da legenda, as palavras podem falhar).
  Transcrição muito longa é agrupada e cortada num limite para caber no
  pedido à IA. Nenhum áudio é baixado e o app não faz reconhecimento de
  fala próprio. Sem chave, capítulos automáticos dependem da descrição
  ter os tempos. Chave recusada ou limite gratuito atingido mostram
  aviso curto e o que já existe não é apagado.
- Sem chave de IA, o chatbot só sabe o que está nos capítulos/passos.

## Build

Fontes Kotlin na raiz; `.github/workflows/gerar-apk.yml` monta o projeto
Gradle, roda os testes JVM e gera o APK (artifact `tutorial-release`).
Pacote `com.nexus.tutorial`, minSdk 24, compile/target 35.

## Dados e assinatura

Os dados salvos (tutoriais, cursos, concluído, histórico) têm cópia de
reserva automática: se o arquivo principal corromper, a reserva é
restaurada com aviso na tela, sem zerar nada em silêncio. No ícone de
pessoa (ou menu do vídeo) > **Backup dos dados** dá para exportar um
arquivo JSON e importar de volta (mesclar ou substituir). A chave de
IA não entra no backup: ela é criptografada com chave deste aparelho.

O APK é assinado com chave fixa vinda dos Secrets do repositório
(`TUTORIAL_KEYSTORE_BASE64`, `TUTORIAL_KEYSTORE_PASSWORD`,
`TUTORIAL_KEY_ALIAS`, `TUTORIAL_KEY_PASSWORD`) e o `versionCode` cresce
a cada build (`github.run_number`), então build novo instala por cima
sem perder dados. Sem os secrets, o workflow avisa e cai para a
assinatura debug.
