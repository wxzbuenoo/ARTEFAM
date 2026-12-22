# JARVIS Android 🤖

Aplicativo de verdade do JARVIS do Lucas: fica **de plantão em segundo plano**
(foreground service com notificação fixa), ouvindo o microfone. É só chamar
**"JARVIS"** que ele acorda e responde falando em português, chamando o Lucas
de **"senhor"**, com respostas curtas e sem explicação.

É o irmão aplicativo da página JARVIS (que fica na pasta `jarvis/` deste
repositório). A página só ouve com a tela aberta; este app ouve com o
aplicativo fechado e a tela desligada.

## O que ele faz

- **Plantão permanente**: foreground service do tipo microfone, notificação
  fixa "JARVIS de plantão" com botão **Desligar**.
- **Sentinela**: ignora conversa e barulho; só acorda ao ouvir "JARVIS"
  (aceita grafias que o reconhecedor costuma devolver: jarviz, jarves...).
  Chamando já com o comando ("JARVIS, que horas são?") ele executa direto.
  Depois de acordar, aceita as próximas ordens sem chamar de novo por
  40 segundos. "Pode descansar" volta ao plantão na hora.
- **Fala em pt-BR** (TextToSpeech do Android), pausando a escuta enquanto
  fala para não ouvir a própria voz.
- **Comandos locais** (sem internet): que horas são, que dia é hoje,
  bateria, status, quem é você, timer de X minutos/segundos/horas,
  "me lembra em X minutos", "cancela o timer", briefing do dia
  (hora, data, clima de Várzea Paulista via Open-Meteo e bateria),
  diagnóstico e comandos.
- **Painel de controle (v2)**: a tela do app é um HUD com estado do
  plantão (sentinela/acordado/falando/pensando), telemetria (bateria,
  microfone, cérebro), último comando, última resposta, protocolos
  ativos com contagem regressiva, botões rápidos (Briefing, Diagnóstico,
  Timer 5 min, Comandos) e registro das últimas interações.
- **Sem apito (v2)**: o beep do reconhecedor de voz sai no stream de
  sistema a cada reinício do loop de escuta; durante o plantão esse
  stream fica mudo e é restaurado ao desligar (a voz do JARVIS sai no
  stream de música e continua audível). Reinícios têm backoff e a fala
  usa fila, sem cortar respostas no meio.
- **Visual impecável (v3)**: ícone adaptativo do núcleo, splash de
  inicialização, núcleo animado reagindo ao estado (sentinela pulsando,
  acordado brilhando, falando com onda de voz, pensando girando), HUD
  organizado com feedback nos botões, **tema armadura** vermelho/dourado
  ("ativar armadura" ou interruptor no painel) e **modo econômico**
  visual (tela preta, brilho reduzido).
- **Memória permanente (v3)**: "lembra que...", "o que você lembra?",
  "esquece..." e anotações ("anota que...", "minhas anotações"), salvos
  no aparelho e usados pelo cérebro nas respostas.
- **Ajustes de voz (v3)**: velocidade e tom por controles no painel,
  salvos no aparelho.
- **Modo Artefam (v3)**: contas de marcenaria por voz (área em m² e
  preço por m²) e "WhatsApp da Artefam" abre a conversa de orçamentos
  (11) 96182-9897, sem enviar nada sozinho.
- **Contas locais (v3)**: aritmética, porcentagem, conversões
  (cm/m/mm/polegadas), dado, moeda e sorteio, sem internet.
- **Plantão no boot (v3)**: opção no painel para religar o plantão ao
  ligar o celular, só se estava ligado antes. Alguns aparelhos podem
  recusar o microfone logo no boot; nesse caso é ligar pelo painel.
- **Notificação com ações (v3)**: botões **Briefing** e **Desligar**
  direto na notificação fixa.
- **Microfone melhor (v4)**: prefere o reconhecedor **on-device**
  (Android 13+, quando o aparelho suporta) — não apita, não depende de
  rede e acorda já no resultado parcial, então o comando falado logo
  após o nome não se perde. Se o on-device não estiver disponível ou
  falhar (sem pacote de idioma), cai sozinho para o reconhecedor padrão.
  Grafias do nome são toleradas (jarviz, jarviss, charvis...), entre as
  alternativas ele prefere a que contém o chamado, e as janelas de
  silêncio são longas para não cortar no meio da frase.
- **Anti-apito reforçado (v4)**: além de preferir o reconhecedor que não
  apita, durante o plantão os streams que o beep usa (sistema,
  notificação e DTMF) ficam mudos — **nunca** o alarme nem a voz do
  JARVIS. Efeito colateral: sons de sistema/notificação ficam mudos com
  o plantão ligado; tudo é restaurado ao desligar (mesmo se o serviço
  for morto, o app restaura ao abrir). Dá para desligar no interruptor
  **Silenciar apito do microfone** no painel, se preferir os sons.
- **Painel bonito (v4)**: fundo HUD com grade e brilho, núcleo maior com
  anéis segmentados contra-girando que reage ao nível real da voz,
  **medidor de microfone ao vivo** com indicação "ouvindo o senhor" e o
  texto parcial sendo ouvido, cartões com degradê e bordas luminosas.
- **Não escuta outros apps (v5)**: se o YouTube ou outro app estiver
  tocando áudio/vídeo, o JARVIS **pausa a escuta sozinho** para não
  acordar ouvindo o vídeo, e volta a ouvir quando o som para (espera
  ~2,5s de silêncio para não ligar/desligar em pausa curta entre vídeos
  ou anúncio). O painel mostra o estado **IGNORANDO**, a notificação
  avisa "escuta pausada", e dá para desligar no interruptor
  **Ignorar quando outro app toca** (ligado por padrão) ou por voz:
  "JARVIS, ignora outros apps" / "JARVIS, escuta mesmo com vídeo".
  A própria voz do JARVIS nunca dispara a pausa.
- **Atualização dentro do app (v6)**: painel **ATUALIZAÇÃO** com versão
  instalada, última verificação e estado; botão **Verificar atualização**,
  comando de voz "JARVIS, verificar atualização" e verificação automática
  1x por dia (interruptor no painel). Ele consulta o arquivo de versão
  `jarvis-android/update.json` deste repositório (endereço configurável no
  painel). Havendo versão nova, ele avisa falando e por notificação.
  **Baixar e instalar** baixa o APK com barra de progresso, confere
  pacote/versão (e o sha256, se o update.json trouxer) e abre o instalador
  do sistema — o Lucas só confirma, porque o Android não deixa nenhum app
  se instalar sozinho. Limite honesto: o APK **não** fica publicado por
  padrão; enquanto o campo `apkUrl` do update.json estiver vazio, ele só
  avisa que há versão nova. O download automático liga quando a Gi
  preencher o `apkUrl` com o link temporário da versão, ou quando o Lucas
  colar um link de APK direto no painel.
- **Apito depois de acordado (v6)**: o Lucas relatou que, depois de
  acordar, o reconhecedor reiniciava ouvindo o ambiente e apitava a cada
  reinício. Agora a sessão acordada é longa (janelas de silêncio maiores,
  reinício calmo com backoff maior quando o erro é só silêncio), a fala do
  ambiente não renova a janela acordada para sempre (teto de ~60s por
  chamado), o mute dos streams do beep é reaplicado a cada início de
  escuta e o stream de toque é mutado só por um instante no ligar/desligar
  do reconhecedor (sem silenciar ligações). O reconhecedor on-device, que
  não apita, continua sendo o preferido. O diagnóstico fala quantos
  reinícios de escuta houve na sessão.
- **Privacidade da escuta (v6)**: painel **PRIVACIDADE DA ESCUTA** com
  duas opções. **Sentinela (pelo nome)**, padrão: para acordar pelo nome,
  o celular escuta só a palavra "JARVIS" (igual "Ok Google"); enquanto ele
  não chamar, nada do que for ouvido é processado, guardado ou mostrado —
  sem texto parcial no painel, sem registro, sem cérebro. **Só no botão**:
  microfone totalmente desligado até tocar no núcleo, no botão **Falar
  agora** ou na ação **Falar** da notificação; depois da conversa, desliga
  de novo sozinho. Por voz: "JARVIS, só no botão" / "JARVIS, modo
  sentinela". A pausa quando outro app toca (v5) continua valendo.
- **Bluetooth (v6)**: painel **BLUETOOTH** com estado
  (ligado/desligado), aparelhos pareados e quais estão conectados no
  perfil de áudio (fone/caixinha); tocar num aparelho abre a tela
  Bluetooth do Android. Por voz: "JARVIS, quais aparelhos bluetooth?",
  "conectar bluetooth" e "desconectar bluetooth". Limite honesto: o
  Android não tem API pública para um app comum conectar/desconectar
  fone A2DP direto, então a confirmação é na tela do sistema. Permissão
  `BLUETOOTH_CONNECT` pedida ao tocar em **Abrir Bluetooth**.
- **Conexão com a Gi (v7) — etapa 1 da super IA**: o JARVIS vira a boca e
  o ouvido no celular e repassa para a Gi (que roda na nuvem, com as
  contas e ferramentas do Lucas) os pedidos que exigem isso. Por voz:
  **"JARVIS, pede pra Gi ..."** guarda o pedido numa fila local
  (pendente/enviado/respondido, visível no painel **CONEXÃO COM A GI**);
  **"envia pra Gi"** abre a tela de compartilhar do Android com o pedido
  pronto — o Lucas escolhe o aplicativo da Gi e confirma, é ele quem
  envia; colando a resposta dela no painel, o JARVIS fala a resposta.
  **"Resposta da Gi"** e **"pedidos pra Gi"** consultam a fila por voz.
  Limite honesto: hoje **não existe API pública da Muse/Gi** para um app
  de celular mandar pedidos e receber respostas sozinho, então nada sai
  do aparelho automaticamente nesta etapa. O mecanismo de envio
  automático já está pronto, mas **desligado por padrão**: um endereço
  HTTPS configurável no painel (endpoint) que, se o Lucas aprovar e
  preencher, recebe cada pedido por `POST` JSON
  `{"id","text","createdAt","source":"jarvis-android"}` (a resposta pode
  trazer `{"reply":"..."}`) e devolve respostas pendentes em
  `GET <endereço>?ids=id1,id2` →
  `{"responses":[{"id":"...","reply":"..."}]}`. Sem endereço aprovado,
  nenhum dado sai do celular por aqui. Nenhuma senha ou credencial do
  Lucas fica guardada neste mecanismo.
- **Cérebro**: perguntas gerais vão para a mesma rota gratuita da página
  (Kilo Gateway, modelos `:free`, sem chave nem cadastro), com fila de
  modelos de reserva e respostas de 1–2 frases. Se o serviço estiver no
  limite, ele avisa curto: "Cérebro ocupado agora, senhor."

- **Funções estilo Gi (v8)**: sistema e funções parecidas com a Gi, só
  somando, sem mudar nada do que já existia:
  - **Tarefas**: "nova tarefa ... às 18h", "minhas tarefas",
    "conclui a tarefa ...", painel **TAREFAS** (adicionar/concluir) e
    aviso falado na hora marcada.
  - **Resumo do dia**: hora, clima de Várzea Paulista, bateria,
    protocolos, tarefas de hoje, pedidos pendentes pra Gi e última
    anotação, curto.
  - **Investimento (só registro)**: "registra Pix de 50 reais" calcula
    os 10% pra LIG Liquidez e o total do mês; "registra aporte de
    10 reais"; "meu investimento"; painel com histórico. Nunca
    movimenta dinheiro.
  - **Prática de pontuação**: "prática de pontuação" fala uma frase sem
    pontuação; ele responde "resposta, ..." e o JARVIS corrige curto
    (dois-pontos antes de lista, vírgula desnecessária, ponto final).
  - **Atalhos pra Gi**: "orçamento Artefam", "post da Artefam",
    "resumo do Gmail", "interessados do Marketplace" entram na fila da
    ponte (v7), sem mudar a ponte. Painel **FUNÇÕES DA GI** com botões.
  - **Busca rápida**: "pesquisa ..." abre a busca no navegador com a
    pergunta (quem responde é o navegador, limite honesto).
- **Voz JARVIS do filme (v8)**: predefinição um toque no painel ou
  "voz jarvis" — grave, calma, formal, frases do filme ("Pois não,
  senhor"), aproximação com o TTS do aparelho, sem clonar o ator.
  "Voz normal" volta.
- **Microfone sem cortes (v8)**: janela acordada de 60s, silêncio de
  8s antes de fechar a escuta, sessão mínima de 15s, fila de fala
  completa e anti-apito mantido.
- **Ícone reator arc (v8)**: desenho próprio inspirado no estilo
  (anel de luzes, triângulo no centro) com "JARVIS" no meio, adaptive
  icon + redondo.
- **Inteligência (v8)**: modelo gratuito maior primeiro na fila, prompt
  com contexto (hora, bateria, tarefas, anotações, pedidos pra Gi),
  entende gíria/comando bagunçado, lembra da conversa, timeouts mais
  curtos para responder mais rápido.
- **Prepara o Pix (v8)**: "prepara um Pix de 20 reais pra fulano
  chave ..." guarda valor/destinatário, copia a chave e abre o Inter.
  Nunca executa o Pix nem guarda senha; quem confirma é o Lucas, com
  biometria/responsável.
- **Voz JARVIS natural (v9)**: o Lucas pediu a personalidade do JARVIS
  do filme sem a voz robótica. A v8 forçava o tom grave demais (0,62) e
  era isso que soava robô. Agora o tom fica quase natural (0,90), o ritmo
  calmo (0,96), e o app escolhe sozinho a voz pt-BR mais humanizada do
  aparelho — voz de rede/neural do motor de TTS quando existe, depois
  qualidade alta e nome masculino — evitando vozes compactas/robóticas.
  Respostas longas são faladas frase a frase, com pausa natural entre
  elas, sem cortar. O cérebro ganhou a personalidade: calmo, educado,
  confiante, leve ironia britânica, frases como "Pois não, senhor",
  "Às suas ordens" e "Como desejar, senhor", sem explicação longa.
  Predefinição **VOZ JARVIS NATURAL** no painel **AJUSTES DE VOZ** (os
  controles de velocidade/tom continuam), por voz: "voz jarvis natural"
  ou "tira a voz robótica"; "voz normal" volta. Ligada por padrão na
  atualização. Limite honesto: quem fala é o motor de voz do aparelho —
  se ele só tiver voz compacta embutida (sem voz neural/de rede baixada),
  melhora o ritmo e o tom, mas o timbre continua o do aparelho; baixar a
  voz pt-BR de alta qualidade nas configurações de TTS do Android ajuda
  muito. Sem clonar a voz do ator.

- **Voz sempre ativa + painel simples (v10)**: o Lucas disse que a voz
  não tinha mudado e pediu a voz sempre ativa e o painel mais simples.
  Agora a voz JARVIS natural fica **sempre ligada** — reaplicada na
  inicialização, a cada início do plantão e a cada fala, mesmo se estava
  desligada antes ("voz normal" responde que ela fica sempre ativa). O
  painel **AJUSTES DE VOZ** mostra **qual voz está em uso**; se o aparelho
  só tiver voz compacta/robótica em português, ele diz isso em linguagem
  simples e o botão **BAIXAR VOZ DE ALTA QUALIDADE** abre a tela de voz
  (TTS) do Android para baixar a voz pt-BR de alta qualidade, que é o
  que tira o timbre robótico. **Painel simples**: a tela principal ficou
  limpa — núcleo, estado, microfone e botões grandes do essencial
  (**Ligar/Desligar plantão**, **Falar agora**, **Resumo do dia**,
  **Tarefas**, **Pedir pra Gi**) — e todo o resto (telemetria, comandos
  rápidos, privacidade, atualização, Bluetooth, conexão com a Gi,
  tarefas, investimento, funções da Gi, memória, ajustes de voz, Pix,
  modos e registro) ficou recolhido em **MAIS OPÇÕES**, expansível.
  Nada foi removido, só saiu da frente.

- **Controle do celular (v10)**: o Lucas pediu "total acesso a tudo do
  celular". Limite honesto: o Android não dá acesso total a um app comum
  e nada aqui contorna segurança. Por voz e por botões grandes no painel
  (**CONTROLE DO CELULAR** em Mais opções, lanterna e não perturbe também
  na tela principal): **lanterna** liga/desliga, **não perturbe**
  liga/desliga (permissão especial pedida na tela do sistema, explicada
  em linguagem simples), **volume** e **brilho** (brilho pede a permissão
  de alterar configurações), **abrir aplicativos pelo nome** ("abre o
  YouTube"), **alarme/despertador**, **câmera**, **onde eu estou**
  (localização só com permissão), **bateria e armazenamento**, e **ler
  notificações só se o Lucas autorizar** o acesso nas configurações
  (sem autorização, o JARVIS não vê notificação nenhuma). **Wi-Fi, modo
  avião e Bluetooth**: o Android não deixa um app comum ligar direto,
  então ele abre a tela certa para um toque do Lucas. **Ligar para
  contato, mandar WhatsApp e SMS**: sempre abre a tela com tudo pronto
  para ele conferir e confirmar — nunca liga nem envia sozinho.
  Contatos/localização só são usados com a permissão dele no painel.

## v11 — voz neural na nuvem, seletor de vozes e execução silenciosa

O Lucas reportou que a voz continuava robótica: o aparelho dele só tem
voz compacta no TTS. A v11 ataca a causa com **voz neural de verdade na
nuvem, gratuita e sem chave/cadastro** (`CloudVoice.kt`):

- Padrão: **Antônio** (pt-BR-AntonioNeural), voz masculina neural do
  serviço gratuito de leitura do Microsoft Edge, com ritmo calmo e tom
  levemente grave — personalidade do JARVIS do filme, sem clonar ator.
- Reserva automática, nesta ordem: voz natural pt-BR do Google
  Translate TTS (também sem chave) e, sem internet ou se a nuvem
  falhar, o TTS do aparelho. Nada trava e nenhuma resposta é cortada.
- **Cache local** das frases em mp3: confirmações comuns falam na hora
  e até sem internet depois da primeira vez.
- Só o texto da frase falada sai do aparelho, para o serviço de voz.
  Limite honesto: voz da nuvem precisa de internet e pode ter um
  pequeno atraso na primeira vez de cada frase; o painel mostra quem
  está falando (nuvem ou aparelho).
- **Seletor de vozes** (pedido do Lucas): em Mais opções → Ajustes de
  voz, lista de vozes da nuvem (Antônio, Francisca, Thalita, Duarte,
  Raquel, Google) e das vozes em português do aparelho. Tocar numa voz
  toca a prévia ("Pois não, senhor. Esta é a minha voz."); **USAR ESTA
  VOZ** salva a escolha, reaplicada em toda fala. Por voz:
  **"mudar a voz"** abre o painel no seletor.
- **Execução silenciosa** (pedido do Lucas): comando óbvio (lanterna,
  não perturbe, abrir app, volume, brilho, câmera, alarme) executa
  **sem resumo e sem explicação** — no máximo silêncio. Só fala quando
  ele pede informação (resumo do dia, clima, tarefas, pergunta) ou
  quando algo falha/precisa dele. Cérebro instruído a responder em no
  máximo 1 frase curta, sem recapitular o pedido dele.


## v12 — diagnóstico de segurança do celular (honesto)

O Lucas pediu um "sistema de captura de vírus" com diagnóstico geral e
limpeza. Limite honesto, escrito no painel: **um app comum não é
antivírus de verdade e não pode apagar vírus** — quem detecta vírus é o
**Play Protect** do Google. O JARVIS aponta os sinais suspeitos:

- Painel **SEGURANÇA DO CELULAR** (Mais opções) e comando de voz
  **"JARVIS, verifica vírus"** / **"diagnóstico de segurança"**.
  Resultado falado curto: quantos pontos de atenção e o principal;
  a lista completa fica no painel, em linguagem simples.
- Verifica: **apps instalados fora da Play Store**; **permissões
  perigosas** concedidas (SMS, registro de ligações, instalar outros
  apps); **acessibilidade ligada** (pode ler a tela e tocar por você);
  **apps que leem notificações**; **administrador do aparelho**;
  **sobrepor a tela**; resumo de quantos apps têm acesso a
  **microfone, câmera e localização**; **armazenamento** cheio,
  **bateria** e **versão do Android**/atualização de segurança.
- Cada app suspeito tem botões **CONFIGURAÇÕES** e **DESINSTALAR** —
  quem confirma é o Lucas, na tela do sistema. Nada é apagado sozinho.
- Botão **PLAY PROTECT** abre a verificação oficial do Google Play
  (por voz: "JARVIS, play protect").
- **Limpeza segura**: botão para limpar só o **cache do próprio
  JARVIS** (por voz: "limpa o cache") e lista dos **downloads grandes
  ou antigos** para o Lucas decidir — nenhum arquivo dele é apagado
  pelo app.
- Para enxergar os apps instalados, a v12 declara a permissão
  `QUERY_ALL_PACKAGES`; ela só é usada nesta verificação, no aparelho.


## v13 — microfone volta a ouvir, interrupção pelo nome e agentes em paralelo

O Lucas relatou em 20/12/2026: "o microfone dele não está pegando
mais. Ele não está mais respondendo". Causas prováveis achadas no
código e corrigidas, sem remover nada:

- **Watchdog do plantão**: a cada 4s ele confere se deveria estar
  ouvindo; se a escuta caiu (erro durante fala/pensamento era
  ignorado sem reinício, sessão morta sem sinal, fala/pensamento
  presos), religa sozinho com backoff e sem apito. Se o Android
  matou o plantão, abrir o app religa (se estava ligado).
- **Fallback de reconhecedor nos dois sentidos**: falhou 3 vezes
  seguidas num motor, troca on-device <-> padrão (Google) e registra
  qual está em uso no painel. Antes o on-device era banido para
  sempre na primeira falha e o padrão falhando não tinha volta.
- **Pausa por outro app com teto (15 min) e retomada garantida**:
  nunca fica preso pausado; se o vídeo ainda estiver tocando, pausa
  de novo em menos de 1s.
- **"Falar agora" sempre funciona**: limpa fala, pensamento, pausa e
  reconhecedor travados e abre sessão nova na hora.
- **Permissão de microfone**: sem ela o serviço não morre em
  silêncio — painel mostra "Microfone sem permissão" com botão
  **PERMITIR MICROFONE**, a notificação avisa, e ao conceder a escuta
  volta sozinha.
- **Estado claro no painel** em pt-BR simples: Ouvindo / Pausado
  porque outro app toca / Microfone sem permissão / Reiniciando
  escuta, com o último erro legível e o motor em uso.
- **Voz neural nunca trava a escuta**: timeout curto, geração de
  fala (thread atrasada não toca por cima da escuta nem mata a fala
  nova) e fallback para o TTS do aparelho.
- **Chamar "JARVIS" interrompe** (pedido do Lucas): durante fala ou
  pensamento a escuta fica só procurando o nome (com proteção contra
  o eco da própria voz); ao ouvir, cancela fala da nuvem e do
  aparelho, limpa a fila, cancela a resposta anterior em andamento
  e abre escuta imediata para o novo comando, sem resumo nem
  explicação. "JARVIS, para" só interrompe.
- **Agentes / tarefas em paralelo**: timer, lembrete, pedido pra Gi,
  anotação, briefing, resumo, clima, segurança e cérebro rodam como
  tarefas num só lugar — linha "Agentes rodando" na tela principal e
  painel **AGENTES / TAREFAS EM PARALELO** em Mais opções, com
  rodando/concluída/cancelada. Chamar "JARVIS" cancela só a tarefa
  atual falada; as de segundo plano continuam. Limite honesto: é um
  celular só — a voz fala uma coisa por vez e o cérebro gratuito
  responde uma pergunta por vez.
- **Voz do filme de verdade**: o Edge TTS estava quebrado (versão do
  cliente fixa antiga recusada pelo serviço). Versão e User-Agent
  atualizados juntos, cookie muid, timeout curto com disjuntor
  (falhou seguido, pula o Edge por 45 min e usa Google/aparelho),
  cache com a fonte real na chave e remoção da voz inexistente
  Thalita do seletor. Ao atualizar para a v13, a voz neural Antônio
  (calma, educada, confiante, "Pois não, senhor", sem clonar o ator)
  vira o padrão sempre ativa — quem ficou na voz robótica do
  aparelho sai dela; depois dá para trocar no seletor.
- **Modo proativo com limites** (pedido do Lucas): a partir das
  tarefas/compromissos que ele anotou no app, agenda sozinho lembrete
  30 min antes (interno e reversível), avisa compromisso em até 1h e
  sugere alarme perguntando curto ("quer que eu ative um alarme
  também?" — "sim" abre o despertador para ele confirmar), avisa
  bateria baixa, tarefa vencendo e pedido pra Gi parado há 2h.
  Interruptor em Mais opções → Modos, ou por voz "liga/desliga o
  proativo". Limites: nunca gasta, nunca manda mensagem a terceiros,
  nunca mexe em conta; agenda do celular só com autorização dele
  (não lida nesta versão); silêncio proativo de madrugada (23h-7h).
- **Instalação sem confusão**: entrega com nome único
  **`jarvis-v13.apk`** (cópia do `app-debug.apk`, mesma chave debug,
  instala por cima da v12). Apague os `app-debug` antigos dos
  Downloads antes — arquivo truncado/antigo era a provável causa do
  "App não instalado". O `update.json` traz link novo + sha256 para
  o atualizador interno conferir.

Teste rápido: instale, abra o app, ligue o plantão, chame
"JARVIS, que horas são?" — tem que responder falando. Depois peça
"JARVIS, briefing" e, no meio da fala, chame "JARVIS" de novo: ele
para na hora e ouve o próximo comando.

## v14 — só falar e ele responde (escuta permanente + voz neural garantida)

O Lucas reforçou em 20/12/2026: "eu não quero ter esse trabalho de
ficar ligando, desligando, apertando o botão pra poder falar com ele,
eu quero só falar e ele responder" — o print mostrava "ACORDADO —
ouvindo o senhor" com o nível do microfone parado — e "a voz ainda
está robótica arruma aquela voz, corrige logo".

Causa provável do mic parado: **sessão zumbi do reconhecedor** —
`startListening` era aceito e o painel dizia "ouvindo", mas a sessão
nunca entregava ready/RMS/parcial (comum no on-device sem pacote
pt-BR e com `EXTRA_PREFER_OFFLINE` forçado no motor padrão), e o
watchdog só percebia após 75s. Correções, sem remover nada:

- **Sessão sem sinal de vida morre rápido**: sem ready/RMS/parcial em
  6s (ou 12s sem nenhum sinal), a sessão é morta e religada em
  300ms; sessões mortas repetidas trocam o motor (on-device <->
  padrão). Watchdog a cada 2s. Painel nunca diz "ouvindo" de
  mentira: sem sinal, mostra "Ligando o microfone"/"Reiniciando".
- **pt-BR on-device conferido** via `checkRecognitionSupport`: sem
  idioma no aparelho, usa o motor padrão direto. Offline só é
  pedido no motor on-device.
- **Ciclo de escuta rápido no sentinela** (silêncio curto, volta a
  ouvir em ~300ms após silêncio) e janela generosa acordado;
  chamar "JARVIS" continua interrompendo e focando no novo comando.
- **Plantão liga sozinho**: ao abrir o app (silencioso), ao ligar o
  celular e depois de atualizar o APK (`MY_PACKAGE_REPLACED`), sem
  apertar nada — salvo se o Lucas desligou na mão. Permissão do
  microfone é pedida automaticamente uma vez, de forma clara.
- **Voz neural é a que fala**: ao atualizar, Antônio neural vira o
  padrão de novo (migração v14); frases comuns são pré-baixadas ao
  ligar o plantão (cache), então a primeira fala já sai neural;
  prazos da nuvem menores e espera maior antes de qualquer fallback
  (o fallback robótico não rouba a fala da nuvem); painel mostra
  "Falando agora por:" desde o início e, se cair para o aparelho,
  avisa explicitamente "nuvem falhou — voz robótica". Serviço
  Google testado daqui respondendo mp3 válido; o Edge não é
  alcançável do ambiente de build (bloqueio de rede), então no
  celular a ordem é Edge neural -> Google natural -> aparelho.

Entrega: **`jarvis-v14.apk`** (versionCode 14, mesma chave debug,
instala por cima da v13). Link válido até 22/12/2026 de manhã
(10:08 America/Sao_Paulo); renovar a cada versão:
https://muse.ai/files/1400109153196110/1754912422720952/ql1yfk777sjwfgvl8n01pdny/jarvis-v14.apk

Teste: instale por cima, abra o app uma vez (plantão liga sozinho),
saia do app e só fale "JARVIS, que horas são?" — sem apertar nada.

## v15 — painel simples, fala lenta, 6 agentes, IA própria

Pedidos do Lucas em 20/12/2026: painel ainda cheio, fala rápida
demais e difícil de conversar, JARVIS dizendo que não tinha mais de
um agente, e tirar o JARVIS do sistema da Gi — criar uma IA própria
para ele. Sem remover funções:

- **Painel minimalista**: tela principal só com núcleo, estado em uma
  frase simples ("Ouvindo você — é só chamar JARVIS", "Pode falar")
  e 4 botões grandes: **Plantão, Falar, Resumo, Mais**. Telemetria,
  medidor de mic e jargão saíram da frente (diagnóstico em Mais);
  Tarefas/Pedir pra Gi/Lanterna/Não perturbe viraram atalhos em Mais.
- **Fala lenta e natural**: voz neural Edge em -18% de ritmo, Google
  natural desacelerado na reprodução, TTS do aparelho em 0,82 e
  pausas de 550–850ms entre frases. Cache de voz renovado (chave
  nova) para não reutilizar áudio rápido antigo.
- **Escuta reforçada**: janela de conversa de 90s (teto +60s),
  silêncio de 9s/7s acordado antes de fechar, sessão mínima de 15s,
  wake word mais tolerante (jarv-/charv-/javis/jarbi). Dá tempo de
  falar devagar, sem cortar.
- **6 agentes nomeados, sempre ativos**: Agente Voz, Agente Celular,
  Agente Tarefas, Agente Artefam, Agente Segurança e Agente Gi —
  visíveis na tela principal e em Mais, trabalhando em paralelo.
  "JARVIS, quantos agentes" / "mostra os agentes" responde a lista
  real; o cérebro também sabe dos 6 e nunca diz que tem só um.
- **IA própria do Lucas**: cérebro gratuito direto no app, memória
  própria no aparelho, agentes próprios e personalidade do filme,
  funcionando sem depender da Gi e sem custo/cadastro. A ponte pra
  Gi vira só uma função opcional (Agente Gi), não o centro. Painel
  deixa claro: "sua IA própria · funciona sozinho".

Entrega: **`jarvis-v15.apk`** (versionCode 15, mesma chave debug,
instala por cima da v14). Link válido até 22/12/2026 de manhã
(10:24 America/Sao_Paulo); renovar a cada versão:
https://muse.ai/files/1400109153196110/2460502554752900/5ns4iiwpargcg2pkj6srw6v7/jarvis-v15.apk

Teste: instale por cima, abra o app (tela limpa, 6 agentes), saia e
fale devagar "JARVIS, quantos agentes você tem?" — ele responde a
lista, sem pressa.

## v16 — cérebro que responde, fala curta, voz natural de verdade

Lucas em 20/12/2026: "toda hora ele fala que o cérebro está ocupado,
está falando muito, a voz neural não funcionou". Causas achadas e
corrigidas, sem remover funções:

- **"Cérebro ocupado" era bug**: os modelos gratuitos são de
  raciocínio e gastavam o limite de tokens pensando, sem sobrar
  resposta — todos falhavam igual. Agora o Nemotron vai com
  raciocínio desligado (testado: responde completo em ~1s), Liquid
  sem thinking de reserva, timeout curto e troca automática.
  Se um dia falhar, ele diz "Não consegui agora, senhor" uma vez
  só e segue ouvindo — nunca repete "cérebro ocupado". Comandos
  locais nunca dependem do cérebro.
- **Falando muito**: resposta do cérebro cortada para no máximo
  1 frase curta (explicação pedida: até 3). Execução silenciosa
  mantida, sem resumo nem repetição.
- **Voz neural**: Edge e Google agora buscam ao mesmo tempo
  (corrida) — o Edge falhava devagar e o robô do aparelho roubava
  a fala. Frases comuns ("Pois não, senhor", "Feito, senhor"...)
  vêm embutidas no APK em voz natural: falam na hora, até sem
  internet. Painel continua dizendo quem está falando.

Entrega: **`jarvis-v16.apk`** (versionCode 16, mesma chave debug,
instala por cima da v15). Link válido até 22/12/2026 de manhã
(10:34 America/Sao_Paulo); renovar a cada versão:
https://muse.ai/files/1400109153196110/1709162313936529/1phhx6qcfxkx05cilfaffhgv/jarvis-v16.apk

Teste: instale por cima, abra uma vez e fale "JARVIS, me conta uma
coisa interessante" — resposta curta, voz natural, sem "cérebro
ocupado".


## v17 — painel bonito, microfone no máximo, notificação na hora

Lucas em 20/12/2026: "deixa o painel bonito, apresentável, bem da
hora", "sistema do microfone muito ruim, aprimorar o máximo" e
"quando chegar notificação, JARVIS já avisar na hora". Sem remover
funções, mantendo minimalista:

- **Visual estilo filme**: núcleo arc reactor animado (anel
  segmentado, triângulo central, brilho em camadas, pulso ao
  ouvir/falar e reação ao nível real do microfone), fundo escuro
  elegante com brilho, anéis, partículas e vinheta, tipografia
  limpa, estado em pílula, botões grandes arredondados com
  gradiente e toque com vida, 6 agentes como selos com ícone e cor
  própria, transições suaves ao abrir e ao expandir o Mais.
  Tela principal continua só núcleo + estado + 4 botões
  (Plantão, Falar, Resumo, Mais); Mais organizado e bonito também.
- **Microfone no máximo**: watchdog a cada 1s, sessão morta
  detectada em 4s (nunca "ouvindo" de mentira), sessões bem mais
  longas para falar devagar sem cortar e reiniciar menos (apitar
  menos), wake word mais tolerante ao jeito que o reconhecedor
  ouve em pt-BR, 8 alternativas, recuperação rápida nos erros
  (sentinela volta em ~180ms), sem rede troca para o motor do
  aparelho, anti-apito reforçado, janela acordada generosa e
  plantão ligando sozinho (mantido).
- **Notificação instantânea**: só com o acesso a notificações
  autorizado pelo Lucas (botão AUTORIZAR NOTIFICAÇÕES no painel,
  em Mais → Modos, se ainda não autorizou). Quando chega, avisa
  falado na hora e curto ("Mensagem de fulano no WhatsApp,
  senhor."), sem ler o conteúdo e sem responder sozinho.
  Interruptor "Avisar notificação na hora" no painel e por voz
  ("avisa as notificações na hora" / "para de avisar as
  notificações"). Ignora spam, silenciosas, fixas e a mesma
  conversa repetida; respeita o não perturbe; não interrompe
  conversa em andamento.

Entrega: **`jarvis-v17.apk`** (versionCode 17, mesma chave debug,
instala por cima da v16). Link válido até 22/12/2026 de manhã
(10:39 America/Sao_Paulo); renovar a cada versão:
https://muse.ai/files/1400109153196110/2243174533292920/ddh9ypu61weoup5o37hzoj8w/jarvis-v17.apk

Teste: instale por cima, abra o app (painel novo), saia e só fale
"JARVIS, que horas são?" — sem apertar nada. Depois autorize as
notificações em Mais → Modos e peça para alguém mandar mensagem:
ele avisa na hora.


## v18 — atualização sozinha, só minha voz, Artefam forte, resumo da manhã, bateria inteligente

Lucas aprovou em 20/12/2026 as cinco melhorias sugeridas. Sem
remover funções:

- **Atualização sozinha de verdade**: confere o update.json a cada
  6h, baixa o APK sozinho (SHA-256 conferido) e abre o instalador —
  só o toque de instalar é do Lucas, sem link no Chrome.
  Interruptor no painel (Mais → Atualização), ligado por padrão.
- **Só minha voz**: sensibilidade da wake word calibrada — "JARVIS,
  calibrar minha voz", chamar 3 vezes do jeito normal; chamado
  fraco/distante passa a ser ignorado. Limite honesto: não é
  biometria de voz (app comum não tem isso sem cadastro externo);
  com barulho pode recusar até o Lucas, e o botão Falar sempre
  funciona. Interruptor em Mais → Modos.
- **Artefam forte**: "orçamento Artefam painel 2,20 por 2,52 para
  William" calcula com o preço por m² salvo ("preço do metro
  Artefam 900" uma vez), guarda cliente/medidas ("clientes
  Artefam") e deixa texto pronto para WhatsApp — ele pergunta
  "Abro o WhatsApp?" e quem envia é o Lucas. Painel novo em Mais.
- **Resumo da manhã falado**: clima, tarefas de hoje, pedidos
  pendentes, bateria baixa e atualização nova, em ~30 segundos.
  "JARVIS, resumo da manhã" na hora, ou "resumo da manhã às 7"
  para falar sozinho no horário (interruptor e horário no painel).
- **Bateria inteligente**: tela apagada há 30+ min e sentinela
  quieto = escuta leve (sessões longas, menos reinícios), sem
  perder a wake word; acordou, volta ao normal. Interruptor em
  Mais → Modos, ligado por padrão.

Entrega: **`jarvis-v18.apk`** (versionCode 18, mesma chave debug,
instala por cima da v17). Link válido até 22/12/2026 às 11:59
America/Sao_Paulo; renovar a cada versão:
https://muse.ai/files/1400109153196110/1157253880353184/l0im5boe5p2gttprzyv0ll4l/jarvis-v18.apk

Teste: instale por cima e fale "JARVIS, resumo da manhã". Depois
"JARVIS, calibrar minha voz" e chame 3 vezes.


## v19 — painel limpo e fluido, sem Mais opções, voz quieta

Lucas pediu em 20/12/2026: tirar o "Mais opções" e toda a
informação que aparecia, manter só os comandos/funções por voz,
opções mais suaves, processamento melhor, painel bem fluido sem
travamento — e a voz deixa quieto, sem seletor de escolher voz.

- **Sem "Mais opções"**: a tela é só núcleo bonito, estado em frase
  simples, os 6 agentes e os botões **Plantão / Falar / Resumo**.
  Nada de listas longas de informação.
- **Toque só quando necessário**: um único botão simples aparece
  apenas quando precisa do toque dele — autorizar notificações,
  instalar atualização ou enviar pedido pra Gi (além de permitir
  microfone, quando falta). Fora isso, some.
- **Tudo continua por voz**: escuta, cérebro, 6 agentes, IA própria,
  notificação na hora, proativo, segurança, Artefam forte, resumo
  da manhã, bateria inteligente, atualização sozinha e execução
  silenciosa. "JARVIS, comandos" lista falado, curto e agrupado, o
  que ele sabe fazer.
- **Voz quieta**: seletor de vozes do painel e comando de trocar
  voz removidos. A voz atual fica fixa, exatamente como na v18.
- **Painel fluido**: a tela não atualiza mais os painéis antigos
  (que nem aparecem), não força redesenho do núcleo, só troca texto
  quando muda e abre mais rápido (splash curta). Toque instantâneo.
- **Processamento melhor**: o cérebro tenta primeiro o modelo que
  respondeu por último e pula por 60s quem acabou de falhar, com
  menos tokens e histórico menor — resposta mais rápida e sem
  bater no modelo quebrado a cada pergunta.

Entrega: **`jarvis-v19.apk`** (versionCode 19, mesma chave debug,
instala por cima da v18). Link válido até 22/12/2026 às 12:11
America/Sao_Paulo; renovar a cada versão:
https://muse.ai/files/1400109153196110/1848772262935455/ppz7g5vr5yk1y0vm986ortvz/jarvis-v19.apk

Teste: instale por cima, abra o app (tela limpa, sem Mais opções)
e fale "JARVIS, comandos".


## v20 — microfone corrigido e silêncio durante o processamento

Lucas pediu em 20/12/2026: o JARVIS não estava funcionando, o
microfone estava ruim, e ele quer tirar a voz durante o processo da
pergunta — bem curto e reto, só falar o necessário.

- **Microfone**: três causas atacadas. (1) Os silêncios de sessão
  longos demais (7–12s, escuta leve 20s) seguravam o resultado do
  comando por segundos depois de ele terminar de falar — parecia
  que não ouviu; agora 2,2–4s, com a janela acordada tolerando
  pausa no meio da frase. (2) O watchdog matava sessão saudável
  sem sinal de nível em 9s, religando/apitando e abrindo buracos
  na escuta; agora sessão pronta só é morta sem nenhum sinal por
  30s, e sessão que nunca deu sinal de vida em 6s. (3) Ajustes
  presos e invisíveis desde a v19 ("só no botão", "só minha voz"
  recusando o chamado, escuta leve da bateria inteligente) são
  destravados na atualização: volta sentinela pelo nome, sem
  recusa de chamado e sem escuta leve (religável por voz). Pausa
  por outro app com teto menor (3 min) e retomada mais rápida.
- **Silêncio durante o processamento**: nada de "pensando", resumo
  ou narrar o que está fazendo (baixando, verificando, abrindo).
  Chamou só o nome, ele fica em silêncio ouvindo. Só a resposta
  final, curta e direta: no máximo 2 frases curtas, salvo o que
  ele pediu longo de propósito (resumo, briefing, comandos,
  diagnóstico). Comando executado continua em silêncio ou com um
  "Feito, senhor" curto. Painel mostra "Trabalhando em silêncio".
- Mantidos: painel limpo e fluido sem Mais opções, sem seletor de
  voz, voz atual quieta, 6 agentes, IA própria, tudo por voz.

Entrega: **`jarvis-v20.apk`** (versionCode 20, mesma chave debug,
instala por cima da v19). Link válido até 22/12/2026 às 13:01
America/Sao_Paulo; renovar a cada versão:
https://muse.ai/files/1400109153196110/1700594975058813/fcvc0p7qnekjg7tbzd1ounj3/jarvis-v20.apk

Teste: instale por cima, abra uma vez e fale "JARVIS, que horas
são?" — silêncio enquanto ele trabalha e só a resposta final,
curta. Depois chame só "JARVIS": ele ouve em silêncio, sem falar.

## Como instalar no celular (jeito fácil)

1. Baixe o arquivo **`app-debug.apk`** (gerado na compilação, ver abaixo)
   para o celular.
2. Toque no arquivo. O Android vai pedir permissão para **instalar
   aplicativos de fontes desconhecidas** — permita para o app que você
   usou para abrir o arquivo (Arquivos/Chrome).
3. Instale e abra o **JARVIS**.
4. Permita **microfone** e **notificações** quando ele pedir.
5. Toque em **Ligar plantão**. Vai aparecer a notificação fixa
   "JARVIS de plantão".
6. Toque em **Liberar bateria sem restrição** e permita — isso evita que o
   Android mate o plantão para economizar bateria.
7. Pode fechar o aplicativo e desligar a tela. Chame **"JARVIS"**.

## Como compilar

### Opção 1 — GitHub Actions (sem instalar nada)

O workflow `.github/workflows/build-apk.yml` compila o APK sozinho a cada
push que mexe em `jarvis-android/`. Para baixar:

1. No GitHub, abra o repositório → aba **Actions**.
2. Abra a execução **Compilar APK do JARVIS** mais recente.
3. Baixe o artefato **jarvis-apk** (dentro dele está o `app-debug.apk`).

### Opção 2 — Android Studio

1. Instale o [Android Studio](https://developer.android.com/studio).
2. **Open** → escolha a pasta `jarvis-android/`.
3. Espere o Gradle sincronizar e clique em **Run** com o celular conectado
   (depuração USB ativada), ou **Build → Build APK(s)**.

### Opção 3 — Linha de comando

Precisa de JDK 17 e Android SDK (platform 35, build-tools 35):

```bash
cd jarvis-android
gradle assembleDebug   # ou ./gradlew assembleDebug, se tiver o wrapper
# APK em app/build/outputs/apk/debug/app-debug.apk
```


## v21 — Super IA (reconstrução, 20/12/2026)

Arquitetura nova, igual ao vídeo que o Lucas mandou (agente tipo Hermes):
o cérebro mora FORA do celular e o app é boca/ouvido fino.

- **Servidor do agente** (`server/jarvis_server.py`, Python puro, sem
  instalar nada): memória própria, conhecimento da Artefam e da rotina
  do Lucas, ferramentas (tarefas, anotações, orçamento Artefam por m²,
  resumo, agentes nomeados), skills e cérebro gratuito na nuvem.
  Canal autenticado por token que só o Lucas sabe; sem token, nada
  responde. Pedidos não são publicados nem vão para log. Testado:
  auth recusando sem token, memória persistindo, orçamento calculando
  e cérebro respondendo curto.
- **App fino**: wake word, escuta permanente, voz neural, painel limpo
  bonito fluido e comandos locais do celular (lanterna, não perturbe,
  abrir app) continuam locais e silenciosos. Toque longo no núcleo
  conecta o servidor (endereço + token guardados só no aparelho);
  comando "JARVIS, servidor" diz o status.
- **Sem servidor configurado/alcançável**: o app usa o cérebro na nuvem
  direto, já com o mesmo conhecimento da Artefam/rotina/skills — nada
  quebra, respostas curtas, silêncio durante o processamento.
- **Migração**: instala por cima (mesma chave), memória/anotações/
  tarefas/orçamentos preservados (mesmas chaves).
- **Limite honesto**: o ambiente da Gi (VM) não aceita conexões de
  entrada, então um servidor sempre ligado lá não é alcançável pelo
  celular. O servidor é o programa pronto para rodar numa máquina do
  Lucas (PC de casa/Raspberry); enquanto não roda, a nuvem segura.

## Limites honestos

- **Bateria**: microfone ouvindo o tempo todo gasta bateria de verdade.
  O plantão é para usar com o celular na tomada ou por períodos, não 24h
  fora da tomada.
- **O Android pode matar o serviço**: em aparelhos com economia de bateria
  agressiva (Xiaomi, Samsung, Motorola...), o sistema pode encerrar o
  plantão mesmo com notificação fixa. Liberar a bateria sem restrição
  (botão no app) ajuda muito, mas não é garantia absoluta.
- **Microfone em segundo plano**: o Android 14+ exige a permissão especial
  de foreground service de microfone (já declarada no app) e mostra um
  indicador de microfone em uso. Na v3 ele tenta religar o plantão ao
  ligar o celular (se estava ligado e a opção estiver ativa), mas alguns
  aparelhos recusam o microfone logo no boot; nesse caso é abrir o app e
  tocar em **Ligar plantão**.
- **Reconhecimento de voz**: na v4 ele prefere o reconhecedor on-device
  (Android 13+), que pode exigir o pacote de idioma pt-BR baixado nas
  configurações de voz do aparelho; sem ele, usa o reconhecedor do
  Google, que em alguns aparelhos exige internet. Em ambiente barulhento
  ou com o celular no bolso, ele pode não ouvir o chamado.
- **Apito**: o reconhecedor on-device não apita. No fallback do Google,
  o beep é silenciado mutando sistema/notificação/DTMF durante o
  plantão (interruptor no painel). Em aparelhos de alguns fabricantes o
  beep pode sair por outro caminho e ainda ser ouvido baixinho; nesse
  caso, o teste no aparelho é que confirma.
- **Cérebro gratuito tem limite**: os modelos `:free` do Kilo Gateway têm
  limite de uso por hora. Estourando, ele responde "cérebro ocupado" e os
  comandos locais continuam funcionando.
- **Outro app tocando (v5)**: o Android não diz *qual* app está tocando
  sem permissão extra, então a detecção é "há mídia tocando no aparelho"
  (YouTube, música, jogo). Enquanto o vídeo toca, chamar "JARVIS" não
  acorda — é o comportamento pedido; pause o vídeo ou desligue o
  interruptor no painel para falar com ele. Um vídeo que fale "JARVIS"
  bem no primeiro instante, antes da pausa, ainda pode acordá-lo uma vez.
- **Privacidade**: no modo sentinela, para acordar pelo nome o celular
  precisa escutar só a palavra "JARVIS" (igual "Ok Google"); antes do
  chamado, nada é processado, guardado ou mostrado pelo app, mas o áudio
  passa pelo reconhecedor de voz do Android. No modo **Só no botão**, o
  microfone fica totalmente desligado até o toque. Depois do chamado, as
  perguntas ao cérebro vão para o Kilo Gateway. Não fale senha nem dado
  sensível perto dele.
- **Atualização (v6)**: o app só baixa APK de link https, confere se é o
  mesmo aplicativo e uma versão mais nova antes de abrir o instalador, e
  pede a permissão "instalar aplicativos desconhecidos" para o próprio
  JARVIS na primeira vez. Sem `apkUrl` no update.json (padrão), não há
  download automático — só o aviso de versão nova.

## Estrutura

```
jarvis-android/
├── app/src/main/
│   ├── AndroidManifest.xml        permissões + serviço de microfone
│   └── java/com/wxzbuenoo/jarvis/
│       ├── MainActivity.kt        painel HUD, ajustes, temas
│       ├── CoreView.kt            núcleo animado (Canvas)
│       ├── MicMeterView.kt        medidor de nível do microfone
│       ├── HudBackgroundView.kt   fundo HUD (grade + brilho)
│       ├── JarvisService.kt       plantão: escuta, sentinela, fala, comandos
│       ├── JarvisState.kt         estado compartilhado serviço ↔ painel
│       ├── Prefs.kt               memória, anotações e ajustes salvos
│       ├── BootReceiver.kt        religa o plantão ao ligar o celular
│       ├── BluetoothHelper.kt     Bluetooth: estado, pareados, conectados
│       ├── PhoneControl.kt        controle do celular (lanterna, DND, apps...)
│       ├── JarvisNotificationListener.kt  notificações (só com autorização)
│       ├── SecurityCheck.kt       diagnóstico de segurança (v12)
│       ├── CloudVoice.kt          voz neural na nuvem (v11/v13)
│       ├── GiFunctions.kt         funções estilo Gi: tarefas, investimento, pontuação
│       ├── GiBridge.kt            ponte com a Gi: fila de pedidos + endpoint
│       ├── Updater.kt             atualização dentro do app (update.json)
│       ├── UpdateFileProvider.kt  entrega o APK baixado ao instalador
│       └── Brain.kt               cérebro gratuito (Kilo Gateway :free)
├── update.json                    arquivo de versão consultado pelo app
└── .github/workflows/build-apk.yml
```

## Super IA — plano da ponte JARVIS <-> Gi

O Lucas quer o JARVIS fazendo os dois trabalhos: boca/ouvido no celular
e a Gi como cérebro pesado na nuvem. Construção por etapas, cada uma só
avança com a aprovação dele:

1. **Etapa 1 (v7, feita)**: fila local de pedidos por voz, envio manual
   assistido pelo compartilhar do Android, resposta colada no painel e
   falada pelo JARVIS, mecanismo de endpoint HTTPS pronto e desligado.
2. **Etapa 2 (decisão do Lucas)**: escolher o canal automático. Opções
   reais, sem custo e sem expor credenciais: (a) continuar no manual
   assistido (zero risco, um toque dele por pedido); (b) a Gi montar um
   endereço de ponte próprio (endpoint) que ela lê nas verificações dela
   e responde — aí o Lucas aprova o endereço, liga o interruptor no
   painel e o envio/resposta viram automáticos, com o pedido viajando
   só para esse endereço; (c) se um dia a Muse abrir uma API/canal
   oficial para apps, migrar para ele. Nunca: guardar senha do Lucas no
   app, publicar pedidos em repositório público ou usar token dele
   embutido no APK.
3. **Etapa 3**: triagem inteligente — o JARVIS resolve sozinho o que é
   local (hora, timer, clima, contas, Artefam) e só repassa à Gi o que
   exige contas/ferramentas dela (Instagram, Gmail, Marketplace,
   arquivos), avisando antes de repassar qualquer coisa sensível.
4. **Etapa 4**: respostas proativas da Gi faladas pelo JARVIS (avisos de
   interessados, Pix, resumo do dia) — só com autorização explícita do
   Lucas para cada tipo de aviso.

## Próximos passos (ideias)

- Visão: mostrar uma foto e ele analisar.
- Despertador com briefing falado ao acordar.
- Contas de corte completas da Artefam por voz.

## v22 — voz do JARVIS real (só voz, 20/12/2026)

O Lucas aprovou a v21, mas a voz ainda não estava boa. Causa achada
e provada testando os serviços: em outubro/2026 a Microsoft migrou
o Edge Read Aloud para o handshake **v2**
(`api.msedgeservices.com`, token `Sec-MS-GEC` no formato
`<16 hex>-<64 hex>`) e o endpoint antigo passou a responder
**403**. Ou seja: a voz neural masculina (Antônio) nunca falava no
aparelho dele — caía para a voz do Google (feminina, desacelerada)
ou para o robô do aparelho. Pior: o cache do Google era devolvido
antes de tentar o neural, prendendo a voz errada para sempre.

Correção, sem mexer no resto da v21:

- Cliente de voz falando o protocolo **v2 de verdade** (token CS64 +
  SHA-256, endpoint novo). Testado daqui: v1 = 403, v2 = 101 +
  mp3 do Antônio em ~1,3s. Google (testado, mp3 válido) virou só
  reserva depois do neural; robô do aparelho, último caso.
- Voz masculina calma de mordomo do filme, sem clonar ator:
  Antônio neural, ritmo -10%, tom -4Hz (antes -18%/-6Hz arrastava),
  frases curtas e pausas naturais mantidas.
- Frases comuns **regeradas no Antônio** e embutidas no app (12
  frases): falam na hora, até sem internet, na voz certa.
- Cache novo (chave v22): áudio antigo da voz errada não é reusado;
  cache do Google nunca mais passa na frente do neural.
- Migração: quem ficou preso numa voz antiga do seletor volta para
  o Antônio neural sempre ativo. Painel mostra quem está falando
  já durante a fala.

## v23 — voz sem cortes entre frases (21/12/2026, madrugada)

Melhoria da madrugada, no núcleo (a voz da v22 ainda não foi
confirmada no aparelho, então nada de função nova solta). Dois
cortes reais achados no código da fala:

- **Buraco entre frases**: ele só buscava o áudio da próxima frase
  depois que a atual acabava — silêncio no meio da resposta. Agora
  a próxima frase é **pré-buscada enquanto a atual toca**, então a
  fala emenda com só a pausa natural de respiro.
- **Resto perdido**: se a nuvem falhasse numa frase do meio, o
  resto da resposta sumia calado. Agora ele tenta de novo uma vez
  (a rede estava viva segundos antes) e, se ainda assim não vier,
  **o resto sai na voz do aparelho** — resposta cortada, nunca. O
  painel diz honestamente quando isso acontece.
- A fonte da voz (neural/Google/embutida) agora anda junto com cada
  frase, então o painel e o ritmo mostram quem está falando de
  verdade mesmo com a pré-busca rodando.

Entrega: **`jarvis-v23.apk`** (versionCode 23, mesma chave debug,
instala por cima da v22; certificado conferido idêntico).
sha256 `521d7b794cf5834a8daa239ed1981f895f75c9c742e5da1bc584f1d63a33b426`.
O link temporário de download desta vez não saiu (o serviço
reiniciou no meio do upload e o resultado ficou incerto), então o
`apkUrl` do update.json ficou vazio: o app avisa da versão nova,
mas quem instala é o Lucas pelo arquivo recebido no chat. Só o
teste no aparelho confirma a voz sem cortes.

Teste: instale por cima, abra uma vez e fale "JARVIS, resumo da
manhã" — a fala longa tem que emendar frase com frase, sem buraco
e sem perder o final.

## v24 — modo finanças seguro (21/12/2026)

Pedido do Lucas: ajuda com finanças, "IA de trader que tenta prever
o que vai subir ou descer na bolsa". Entregue na versão segura e
honesta: **ninguém prevê a bolsa**, e o JARVIS nunca promete
previsão nem recomenda comprar/vender ativo específico (nem day
trade). Lucas é menor, Conta Kids: investimento é com o responsável,
e nada aqui movimenta dinheiro.

O que o modo finanças faz de verdade (`Finance.kt`, por voz, painel
limpo como estava, silêncio enquanto busca, resposta final curta):

- **Conceitos simples**: "o que é dividendo / Selic / CDI / IPCA /
  Tesouro Selic / LIG / fundo imobiliário / ETF / renda fixa /
  juros compostos / diversificação / day trade".
- **Cotação + tendência passada + risco**: "cotação da Petrobras",
  "tendência do Ibovespa", "risco da Vale", código falado tipo
  PETR4. Mostra preço, variação de hoje e de 30 dias e quanto
  oscilou no mês, sempre fechando com "isso é o passado, não
  previsão". Fontes gratuitas sem chave testadas em 21/12/2026:
  Yahoo Finance (cotação + série de 1 mês, pode atrasar), brapi.dev
  de reserva para ação brasileira e Banco Central (SGS) para a
  Selic ("quanto está a Selic"). Fonte fora do ar = ele diz que não
  conseguiu, sem inventar número.
- **Simulação de aportes**: "simula dez reais por mês por doze
  meses", "simula dez por cento de um Pix de duzentos reais",
  "quanto rende cem reais na LIG em um ano". A hipótese de taxa é
  sempre falada (LIG a 85% do CDI de hoje, via Selic do BCB, ou a
  taxa que ele falar) e fecha com "simulação não é promessa, e o
  aporte é com o responsável".
- **Pedido de previsão/recomendação** ("prevê o que vai subir",
  "devo comprar Petrobras?") recebe a recusa honesta e, se houver
  ativo no pedido, a cotação/tendência passada dele. A mesma trava
  entrou no prompt do cérebro do app e do servidor do agente.

Entrega: **`jarvis-v24.apk`** (versionCode 24, mesma chave debug,
instala por cima da v23). sha256
`b2eac5badd06897e36c2da6ad9ef51cb14031a5550429099375be723619bfa6d`.
Testado daqui: comandos locais de finanças (conceitos, recusa de
previsão, simulações) e as fontes de cotação/Selic respondendo;
cotação falada e voz só o aparelho confirma.

Teste: instale por cima e fale "JARVIS, cotação da Petrobras" e
"JARVIS, simula dez reais por mês por doze meses".

## v25 — autoevolução segura (21/12/2026)

Pedido do Lucas: "alguma configuração que faça ele evoluir solo,
tipo ele se autoprojeta e evolui" — e depois: o JARVIS pensa nos
upgrades, manda pra Gi, e a Gi já coloca. Entregue na versão
segura e honesta (`Evolution.kt`):

- **Aprende sozinho com o uso**: comandos frequentes e os horários
  em que o Lucas pede, preferências faladas ("prefiro...",
  "fala mais curto"), correções ("quis dizer lanterna" vira
  atalho aprendido) e atalhos ensinados ("quando eu falar modo
  trabalho, faz resumo do dia"). Atalho perigoso (Pix, apagar,
  senha, mensagem a terceiros) ele recusa aprender.
- **Ajusta sozinho o reversível**: atalhos passam a funcionar,
  o cérebro recebe as preferências aprendidas e, no horário em
  que o Lucas costuma pedir algo, ele sugere curto (no máximo uma
  vez por dia por categoria; só sugere, não executa).
- **Registra o que aprendeu**: "JARVIS, o que você aprendeu" fala
  hábitos, horários, atalhos, preferências e correções. Painel
  limpo como estava, com uma linha curta da evolução.
- **Se autoprojeta**: "JARVIS, evoluir agora" revisa os
  aprendizados e propõe o próximo passo. Mudança grande só com o
  "sim" dele: ajuste de configuração (ex.: resumo da manhã
  automático no horário do hábito) aplica na hora do sim.
- **Pensa nos upgrades e manda pra Gi**: a partir do uso e dos
  erros ele gera propostas de upgrade e guarda a fila com status
  (proposta / aprovada / na fila da Gi / enviada / respondida).
  "JARVIS, manda upgrade pra Gi" prepara o envio pela ponte
  existente — fila local + compartilhar manual, ou o endpoint que
  o Lucas mesmo aprovou. Sem credencial, sem publicar pedido,
  nada sai do celular sozinho; quem confirma o envio é o Lucas.
  "JARVIS, status dos upgrades" fala a fila. Quem implementa é a
  Gi, nas melhorias que o Lucas autorizou, na próxima versão.
- **Interruptor por voz**: "desliga a evolução" para de aprender;
  "liga a evolução" volta. "Apaga o que aprendeu" zera tudo.
- **Limites duros**: ele NUNCA reescreve o próprio código no
  celular, nunca muda permissões, nunca gasta, nunca manda
  mensagem a terceiros, nunca mexe em conta sozinho. Só aprende
  de comando dado depois de chamar "JARVIS" (ou pelo painel) —
  conversa do ambiente, nunca. Guarda categorias, horários e
  contagens no aparelho, não transcrição do que o Lucas fala
  (atalho/preferência que ele ensina, sim, porque ele pediu).

Entrega: **`jarvis-v25.apk`** (versionCode 25, mesma chave debug
da v24 — certificado conferido idêntico, instala por cima).
sha256
`04953cea15860877e7d9d90d8f1acd89c486e8ab4e12f05a6a3b7a44168f4df2`.
Testado daqui: lógica local de aprendizado (categorias, atalho
ensinado, atalho perigoso recusado, correção, preferência,
estatísticas) e compilação completa do APK. Aprendizado falado e
voz só o aparelho confirma.

Teste: instale por cima e fale "JARVIS, o que você aprendeu",
"JARVIS, evoluir agora" e "JARVIS, manda upgrade pra Gi".

## v26 — voz Antônio de verdade, conversa natural, painel com onda

Lucas testou a v25 com servidor online e a voz ainda saiu robótica,
o microfone cortava e ele pediu qualidade profissional.

Causas prováveis achadas no código:
- O aquecimento de frases disparava 10 frases x (Edge+Google) a cada
  plantão, embora todas já estejam embutidas no APK: martelava os
  serviços gratuitos, tomava limite/403 e acionava o disjuntor do
  Edge por 10 min — a fala de verdade caía no TTS do aparelho.
- O socket do Edge tentava um único endereço; com VPN (Tailscale
  ligado) o DNS pode devolver IPv6 sem rota e ele morria no timeout.
- O painel não mostrava a fonte da voz: não dava pra saber quem falou.

Correções:
- Aquecimento só do cache local das frases embutidas, zero rede.
- Edge tenta todos os endereços (IPv4 primeiro, SNI + verificação),
  uma segunda tentativa com token novo, espera de 6s com prioridade
  do neural, disjuntor de 45s (era 10 min), Google com cliente
  reserva, cache normalizado e migração que força Antônio neural.
- Painel limpo com uma linha de diagnóstico: "Voz: Antônio neural
  (nuvem/cache/embutida)", "Google natural" ou "aparelho — nuvem
  falhou (motivo)". Sem seletor de voz.
- Conversa natural: silêncios maiores acordado, pedaços da fala
  juntados e resposta só depois de 1,6s sem pedaço novo (parcial
  novo adia), sem cortar nem atropelar; sentinela estrito mantido;
  silêncio durante o processamento mantido.
- Painel de entrada com onda de voz ("boca") sob o título, reagindo
  ao mic e ao estado, fluida e leve.
- Saudação por horário ao chamar só "JARVIS", uma vez por período,
  com o hábito aprendido quando houver ("por esse horário o senhor
  costuma pedir..."), sem encher.

Entrega: **`jarvis-v26.apk`** (versionCode 26, mesma chave debug).
sha256
`8c099a9cf4ed87ec381c484ba837b42f7a58801437b247915dee22592f9ddfa9`.
Testado daqui: compilação completa, assinatura/versão conferidas,
conteúdo do dex conferido, Google TTS respondendo. Voz, microfone
e painel só o aparelho confirma.

Teste: instale por cima, abra o painel (onda de voz + linha "Voz:"),
fale "JARVIS" (saudação), depois "JARVIS, que horas são?" falando
devagar com pausa no meio e confira a linha "Voz:" no painel.

## v27 — agentes em paralelo de verdade, escuta que não para, só o reator

Pedido do Lucas (21/12 à noite, vídeo do OpenJarvis + El Gato):
vários agentes trabalhando ao mesmo tempo pra não sobrecarregar
um só, escuta sentinela que nunca para, e frente do painel só com
o reator ARC.

- **Coordenador de verdade** (celular e servidor): pedido composto
  ("vê o clima, calcula orçamento Artefam 2,20 por 2,52 e me fala
  uma cotação da Petrobras") quebra em subtarefas, despacha pros
  especialistas e roda concorrente (pool de 5, fila pro resto,
  timeout por subtarefa, falha parcial honesta), juntando numa
  resposta curta só. Funciona pelo celular mesmo com o servidor
  offline. Frase comum com "e" não quebra.
- **Status verdadeiro**: "status dos agentes" / "quantos agentes
  trabalhando" leem o registro real (rodando/fila/concluídas),
  celular + servidor. Chamar "JARVIS" no meio não cancela os
  agentes — só interrompe a fala; "cancela os agentes" cancela.
- **Escuta permanente**: outro app tocando não desliga mais a
  sentinela (só o nome acorda, vídeo não vira comando); erro/fim
  de sessão religa sempre, backoff curto com teto de 2s, sem
  desistir; watchdog não mata sessão saudável; reinício preso é
  forçado; se o Android matar o serviço, alarme de recuperação +
  START_STICKY + boot religam (salvo desligamento manual);
  migração destrava "só no botão"/"só minha voz"/escuta leve.
  Painel honesto: "Reconectando a escuta" quando cai.
- **Frente só o reator ARC**, grande, reagindo a ouvindo/
  pensando/falando pelo brilho. Sem botões, selos, linhas ou
  textos. Tudo por voz; toque no reator fala, toque longo conecta
  o servidor. Autorizações do Android só como tela do sistema.
- **"Que versão você está"** responde a versão real instalada
  (comando local; antes o cérebro chutou "V6").
- **"Revisão completa"** (o jarvis doctor): versão, servidor,
  voz, microfone, escuta de pé há quanto tempo e religadas,
  agentes, bloqueio da Vivo, palmas e conexões honestas
  (agenda/e-mail ainda não conectados, WhatsApp só notificações).
- **Bloqueio da Vivo**: triagem de chamadas recusando em silêncio
  o que é identificável (nome Vivo/telemarketing ou prefixo
  0303), nunca contato salvo nem emergência. Por voz: "liga o
  bloqueio da Vivo", "desliga...", "quantas ligações da Vivo você
  desligou". Precisa autorizar o papel de triagem uma vez (tela
  do sistema abre ao ligar por voz). Número comum sem
  identificação pode passar (0303 é opcional desde ago/2025);
  Não Me Perturbe é o complemento oficial.
- **Duas palmas pra acordar**: extra, DESLIGADO por padrão
  ("liga as palmas" / "desliga as palmas"), limiar alto pra não
  disparar com barulho da casa. Escuta permanente vem primeiro.
- **Cérebro local opcional pronto no servidor**
  (JARVIS_LOCAL_BRAIN_URL/MODEL, Ollama, fallback nuvem), sem
  instalar modelo pesado no notebook às cegas: confirmar RAM
  antes; modelo leve viável num i3 é da classe 3–4B quantizado.

Servidor: baixar o zip novo, extrair e rodar o arquivo
4-TESTAR-E-LIGAR-JARVIS.bat no notebook (ele copia o servidor
novo e religa; token continua o mesmo, sem digitar nada).

Entrega: **`jarvis-v27.apk`** (versionCode 27, mesma chave debug).
Testado daqui: compilação completa, lógica de quebra/bloqueio/
versão em teste JVM, servidor com 11 testes (concorrência real:
3 subtarefas de 0,6s em 0,67s). Voz, microfone, palmas e
triagem de chamadas só o aparelho do Lucas confirma.

Teste: instale por cima, deixe 30 min sem falar com a tela
apagada e chame "JARVIS, que horas são?" sem tocar no celular;
depois "JARVIS, vê o clima, calcula orçamento Artefam 2,20 por
2,52 e me fala uma cotação da Petrobras" e "JARVIS, que versão
você está".

## v28 — painel bonito com luz, rápido, voz pelo servidor, microfone e autoevolução (21/12/2026)

Relatos do Lucas na v27: painel "pior, só preto"; processamento
lento; voz robótica continua; microfone ruim (não ouve de longe,
corta a fala e fica quieto). E o pedido novo: ele não quer mais
instalar evolução manualmente — o JARVIS instala sozinho.

- **Painel**: a causa do preto era o fundo HUD criado mas
  `GONE` na v27, com fundo quase preto. Agora fundo azul profundo
  em degradê com brilho atrás do reator, reator grande (94% da
  menor dimensão) com halo em camadas, anel segmentado, anéis HUD
  contra-girando, partículas e núcleo branco quente. Estados pela
  luz, sem texto/botão: sentinela respira azul calmo; ouvindo ele
  falar, a luz acende forte com 48 barras reagindo ao nível real
  do microfone; pensando gira mais rápido em ciano/dourado;
  falando pulsa; reconectando pisca âmbar suave. Nunca preto.
- **Velocidade**: o maior gargalo era esperar silêncio — 6s de
  silêncio completo + 1,6s fixos juntando fragmentos. Agora
  silêncio de fim de fala ~1,3–2s (acordado) e junção inteligente
  (comando completo ~0,45s; frase terminando em conjunção espera
  mais, sem cortar). Cérebro: servidor que acabou de falhar não é
  tentado de novo em série; modelos da nuvem em corrida escalonada
  (segundo só entra se o primeiro passar de 1,2s — os dois juntos
  tomaram 429 do gateway gratuito no teste); cache de 10 min pra
  pergunta repetida; menos tokens; conexão reaproveitada. Medido
  na VM em 21/12: pergunta simples no cérebro gratuito ~0,8s.
  A revisão completa fala o tempo da última resposta.
- **Voz neural pelo servidor**: a voz Antônio continua podendo
  vir do celular (Edge direto), mas agora corre em paralelo com o
  notebook: `POST /voz` autenticado no `jarvis_server.py` gera o
  Antônio lá (cache por frase) e o celular só toca — se o serviço
  de voz bloqueia o celular/VPN, o notebook passa. Espera total da
  voz caiu de 6s+retry pra teto de 3,5s antes do Google natural;
  robô do aparelho só em último caso. A revisão completa diz qual
  fonte falou por último e o motivo concreto se caiu pra reserva.
  Testado na VM: `/voz` sem token 401; com token, MP3 válido
  (MPEG layer III, 48 kbps, 24 kHz); cache instantâneo.
- **Microfone**: reconhecedor padrão do Google primeiro (pt-BR de
  longe melhor no Galaxy dele), on-device como reserva automática;
  até 10 alternativas pontuadas (a que contém JARVIS/comando
  conhecido vence); variantes novas de pronúncia de longe (djavis,
  jarbis, garvis, jarvins, dja vis...) sem palavra comum da casa
  pra não disparar com TV; correção de comandos conhecidos
  (Artefam, revisão completa, versão, agentes, Vivo, orçamento);
  fragmentos juntados sem cortar; janela de conversa renova depois
  da resposta; se não entender, pede pra repetir curto em vez de
  ficar quieto. A revisão completa diz reconhecedor em uso e se a
  captação está chegando. Honesto: microfone de celular não ouve a
  casa toda igual filme — na mesa, sem capa tampando, capta bem
  melhor que no bolso.
- **Autoevolução de verdade (celular)**: ligada por padrão,
  autorizada pelo Lucas. O app confere o `update.json` sozinho,
  baixa, confere SHA-256 + pacote + mesma assinatura + versão
  maior e instala sozinho via PackageInstaller
  (`USER_ACTION_NOT_REQUIRED`, Android 12+) em momento ocioso —
  nunca no meio de conversa. Depois anuncia uma vez: "Atualizei
  pra versão X, senhor". Se o Android/Samsung pedir confirmação
  mesmo assim, ele avisa honesto e abre a tela uma vez, sem fingir
  que instalou. Única autorização: "instalar apps" pro JARVIS uma
  vez só, se ainda não estiver dada. Voz: "liga/desliga a evolução
  automática"; estado na revisão completa. A v28 é a última
  instalada pelo link; da v29 em diante, sozinho.
- **Autoevolução (notebook)**: o servidor se atualiza sozinho a
  partir do repositório do Lucas (versão maior, código que
  compila), com backup, reinício, conferência no `/health` e
  rollback automático se a versão nova não subir. Token e memória
  preservados. Desligar: `JARVIS_NO_AUTO_UPDATE=1` ou arquivo
  `sem-auto-update.txt`. Desta vez ainda é preciso rodar o arquivo
  4 uma última vez pra entrar a v28 no notebook; depois, sozinho.
- Build manual sem Gradle: `./build-manual.sh jarvis-v28.apk`
  (aapt2 + kotlinc + d8 + zipalign + apksigner, mesma chave debug).

## v29 — voz e painel no PC também (21/12/2026)

Pedido do Lucas: presença do JARVIS no notebook da marcenaria,
não só no celular.

- **Painel do PC** servido pelo próprio servidor em `GET /painel`,
  página embutida no `jarvis_server.py` (a autoatualização do
  notebook traz ela junto, sem arquivo solto): tela cheia estilo
  filme, reator ARC grande com luz por estado igual ao celular
  (esperando respira, ouvindo acende com barras reagindo ao nível
  real do microfone, pensando gira rápido em dourado, falando
  pulsa, reconectando âmbar), relógio/data discretos e status real
  (versão do servidor, agentes trabalhando, voz). Nada de preto.
- **Voz no PC**: reconhecimento do Chrome (Web Speech API, pt-BR)
  em sentinela — ignora a conversa até ouvir "JARVIS" (variantes
  djavis/garvis/jarbis valem), aceita comando na mesma frase ou na
  janela de 15s depois do nome, manda pro `/ask` e toca a resposta
  do `/voz` (Antônio) nas caixas do PC, chamando de senhor, curto,
  silêncio enquanto processa. Escuta religa sozinha se cair;
  enquanto ele fala, a escuta pausa pra não se ouvir. Sem
  reconhecimento no navegador: aviso honesto na tela + campo de
  texto como reserva. Permissão de microfone pedida uma vez,
  explicada em português simples.
- **Segurança**: a página do painel NÃO contém o token e não libera
  nada: `/ask`, `/voz` e `/status` continuam exigindo o token
  (401 sem ele, testado). O token é digitado uma vez no painel,
  conferido no `/status` e guardado só no `localStorage` do
  navegador do notebook; botão "trocar chave" apaga. Quem abrir o
  `/painel` pela rede privada sem a chave só vê o reator e o
  relógio — não conversa com o cérebro.
- **Hora/versão locais no servidor**: "que horas são" e "que versão
  você está" respondem a verdade local, sem cérebro inventando.
- **Abertura fácil**: `5-ABRIR-PAINEL-JARVIS.bat` no pacote Windows
  (religa o servidor se estiver parado, abre o painel no Chrome em
  tela cheia; Edge/navegador padrão como reserva) e
  `6-PAINEL-AO-LIGAR-O-PC.bat` opcional pra abrir junto com o
  Windows (rodar de novo desliga; nada forçado). Instalador e
  arquivo 4 copiam os dois pra pasta do servidor.
- **Celular v29** (teste da v28: "bem melhor, mas dá pra melhorar",
  voz menos robótica, mic melhor, "ainda tá lento", "falando sem
  eu chamar", resposta imediata):
  - **Sentinela estrito de verdade** (prioridade): janela de
    conversa de 90s virou 12s (teto 20s do chamado) e só 8s pra
    emendar depois da resposta; parcial com o nome só acende o
    painel, quem abre a janela é o resultado final; variantes
    apertadas (sem prefixo aberto jarv-/charv- que disparava com
    TV); eco da própria voz detectado por sobreposição de
    palavras e ignorado; "não entendi, repete" só com chamado
    confirmado há pouco; **proativo desligado por padrão**
    (migração única desliga quem tinha o padrão antigo; "liga o
    proativo" religa). Só fala chamado pelo nome ou em aviso
    autorizado: timer/lembrete pedido, notificação instantânea
    ligada, resumo da manhã ligado, anúncio da autoevolução.
    A revisão completa diz o motivo da última fala.
  - **Voz menos robótica**: Antônio com prosódia natural
    (rate -3% / pitch -2Hz no celular e no servidor; -10%/-4Hz
    arrastava e soava sintético), pausas de gente (320-550ms),
    menos junções de frase, Google sem desacelerar, TTS do
    aparelho quase natural, cache de voz novo (v29), frases
    embutidas regeneradas na prosódia nova, texto limpo pra voz
    (sem markdown/emoji, "R$ 50" vira "50 reais"). Neural continua
    sendo quem fala (servidor x Edge em corrida); revisão
    completa diz a fonte real e o motivo de qualquer queda.
  - **Resposta imediata (streaming de verdade)**: cérebro em
    fluxo — servidor `POST /ask-stream` (NDJSON) e nuvem direta
    (SSE do Kilo); a voz começa na primeira frase/cláusula
    enquanto o resto ainda gera, próxima pré-buscada enquanto a
    atual toca. Comando conhecido completo no parcial estável
    executa sem esperar o silêncio final. Fila de fragmentos
    200-600ms, silêncios do reconhecedor 0,9-1,4s. Medido local:
    primeiro pedaço falável do cérebro em 1,15-1,38s, voz da
    frase em ~1s; revisão completa fala o tempo até a primeira
    palavra. Comando local e frase comum: instantâneos
    (embutida/cache).
  - **Microfone**: silêncios mais curtos sem cortar (parciais e
    junção protegem a pausa), alternativas pontuadas e correção
    de comandos conhecidos mantidos, Google primeiro pra captar
    de longe. Celular na mesa, mic descoberto, capta melhor que
    no bolso — promessa honesta, sem milagre de filme.
  - Comando "abre o painel do PC" abre o painel do notebook no
    navegador; revisão completa menciona painel e voz no PC.
    Instala sozinho pela autoevolução da v28 (mesma chave, SHA
    conferido). Build confere versionCode manifest = gradle
    (armadilha achada: manifest preso na 28 gerava APK 28).
- Testes locais: palavra de ativação do painel 11/11; sentinela
  do celular 13/13 (conversa/TV/eco próprio não disparam, janela
  e follow-up fecham sozinhos); suíte do servidor 16/16
  (inclui streaming), `/painel` 200 sem token na página,
  `/ask`+`/ask-stream`+`/voz` sem token 401, `/voz` MP3 válido,
  streaming medido. Microfone/caixas do notebook e voz/mic/
  velocidade no celular só o Lucas confirma no aparelho.

## v30 — painel PC centrado, voz do filme, ouvinte nativo e perfis de voz

- **Painel PC corrigido**: o canvas não tinha tamanho CSS; com a
  escala do Windows (DPR > 1) o reator saía deslocado pra
  direita/baixo e cortado. Agora centralizado na área útil entre
  relógio e legenda, tamanho proporcional à menor dimensão.
- **Voz parecida com a do JARVIS do filme** (sem clonar ninguém —
  Lucas: "não precisa clonar, só deixe parecida"): Antônio
  brasileiro grave e calmo (-6%/-14%, ~122 Hz). Candidatas reais
  testadas pelo Edge v2: voz britânica lê português com fonética
  inglesa e perde entendimento; Duarte (Portugal) é mais grave
  mas com sotaque de lá.
- **Perfis de voz por comando** (sem seletor na tela): "JARVIS,
  voz do filme" (padrão), "JARVIS, voz normal" (Antônio natural),
  "JARVIS, voz grave" (Duarte). Escolha salva no aparelho e no
  servidor (`voz-perfil.txt`), vale pro celular e pro PC; a
  confirmação já sai na voz nova.
- **Ouvinte nativo no PC** (`server/jarvis_ouvinte.py`): escuta de
  verdade em segundo plano no Windows, sem depender da aba do
  painel. Modelo offline leve de português (Vosk small pt,
  ~52 MB em disco, ~130 MB de RAM), só acorda com "JARVIS",
  ignora o ambiente, manda o comando pro servidor local e
  responde nas caixas do PC. Inicia com o Windows, se recupera
  sozinho e se autoatualiza do repositório. Instalação uma vez
  pelo arquivo `7-LIGAR-OUVINTE-PC.bat` do pacote Windows
  (permitir microfone pra aplicativos da área de trabalho se o
  Windows pedir). Depois o painel é só a cara dele: pode fechar
  a aba que ele continua ouvindo.
- **Uso modesto** (Lucas: "só um pouco, o necessário"): ouvinte
  ~130 MB RAM / ~52 MB disco; cache de voz do servidor até 400
  frases (~6 MB); nada que trave o notebook da marcenaria.

## v33 — sincronização (trocar de celular sem perder nada) + fone como microfone

- **Sincronização de ajustes**: perfil de voz, apelidos de contato
  ("minha mãe é ..."), calibração do microfone, preferências,
  comandos aprendidos (atalhos/estilo/hábitos), fatos, anotações,
  tarefas, registro de dinheiro e Artefam sobem pro servidor do
  notebook (`jarvis_sync.json`, endpoints autenticados `/sync`) e
  descem ao conectar num celular novo com endereço+chave — celular
  novo baixa, nunca empurra os padrões por cima. Memória/notas/
  tarefas do cérebro já moravam no servidor. Senha, código e token
  NUNCA sincronizam (app não manda, servidor recusa). Permissões do
  Android são do aparelho novo, pedidas uma vez lá.
- **Backup**: foto completa (memória + ajustes) em
  `jarvis_backup.json`; automática antes de qualquer troca e por
  voz ("JARVIS, fazer backup"). "JARVIS, restaurar backup" pede
  confirmação falada e volta memória+ajustes pra última foto
  (restaurar também guarda a foto atual antes).
- **Fone como microfone** (Bluetooth/fio/USB): conectado, o fone
  vira o mic principal — Bluetooth abre a rota de chamada (SCO)
  pra acordar e conversar pelo fone, voz dele sai no fone com eco
  cancelado pelo sistema; desconectou, volta pro mic do celular
  sozinho. "JARVIS, qual microfone você tá usando" responde;
  "usar microfone do celular" devolve o fone pra música (com o
  SCO aberto, música cai pra qualidade de ligação — preço honesto
  de ouvir pelo fone), "usar microfone do fone" religa. Revisão
  completa diz qual mic tá em uso.
