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
- **Cérebro**: perguntas gerais vão para a mesma rota gratuita da página
  (Kilo Gateway, modelos `:free`, sem chave nem cadastro), com fila de
  modelos de reserva e respostas de 1–2 frases. Se o serviço estiver no
  limite, ele avisa curto: "Cérebro ocupado agora, senhor."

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
- **Reconhecimento de voz**: usa o reconhecedor do Android (Google).
  Em ambiente barulhento ou com o celular no bolso, ele pode não ouvir o
  chamado. Alguns aparelhos exigem internet para reconhecer fala.
- **Cérebro gratuito tem limite**: os modelos `:free` do Kilo Gateway têm
  limite de uso por hora. Estourando, ele responde "cérebro ocupado" e os
  comandos locais continuam funcionando.
- **Privacidade**: com o plantão ligado, o microfone fica aberto e o áudio
  vai para o reconhecedor de voz do Android. As perguntas ao cérebro vão
  para o Kilo Gateway. Não fale senha nem dado sensível perto dele.

## Estrutura

```
jarvis-android/
├── app/src/main/
│   ├── AndroidManifest.xml        permissões + serviço de microfone
│   └── java/com/wxzbuenoo/jarvis/
│       ├── MainActivity.kt        painel HUD, ajustes, temas
│       ├── CoreView.kt            núcleo animado (Canvas)
│       ├── JarvisService.kt       plantão: escuta, sentinela, fala, comandos
│       ├── JarvisState.kt         estado compartilhado serviço ↔ painel
│       ├── Prefs.kt               memória, anotações e ajustes salvos
│       ├── BootReceiver.kt        religa o plantão ao ligar o celular
│       └── Brain.kt               cérebro gratuito (Kilo Gateway :free)
└── .github/workflows/build-apk.yml
```

## Próximos passos (ideias)

- Visão: mostrar uma foto e ele analisar.
- Despertador com briefing falado ao acordar.
- Contas de corte completas da Artefam por voz.
