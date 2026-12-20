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
  indicador de microfone em uso. O serviço precisa ser ligado com o app
  aberto na tela — ele não pode se ligar sozinho depois de reiniciar o
  celular; é só abrir o app e tocar em **Ligar plantão** de novo.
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
│       ├── MainActivity.kt        tela: núcleo, botão de plantão, permissões
│       ├── JarvisService.kt       plantão: escuta, sentinela, fala, comandos
│       └── Brain.kt               cérebro gratuito (Kilo Gateway :free)
└── .github/workflows/build-apk.yml
```

## Próximos passos (ideias)

- Memória permanente ("lembra que...") salva no aparelho.
- Modo Artefam: contas de corte e orçamento por voz.
- Briefing de bom dia com clima de Várzea Paulista.
- Acordar sozinho ao ligar o celular (limitado pelas regras do Android
  para microfone em segundo plano).
- Ícone e visual HUD mais perto do filme.
