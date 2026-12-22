# Servidor do agente JARVIS (super IA, v29)

O cérebro fora do celular: memória própria, conhecimento da Artefam e da
rotina do Lucas, ferramentas (tarefas, anotações, orçamento Artefam por
m², resumo, agentes) e skills, com personalidade do JARVIS do filme e
respostas curtas. O app Android é boca/ouvido fino.

## Rodar (PC de casa, Raspberry Pi, mini PC — Python 3, sem instalar nada)

```bash
JARVIS_TOKEN=um-segredo-so-do-lucas python3 jarvis_server.py
```

- Porta padrão 8765 (`JARVIS_PORT` muda).
- Sem o token certo (`Authorization: Bearer ...`), nada responde.
- Memória em `jarvis_memory.json` ao lado do script, só na máquina dele.
  Pedidos não são publicados nem vão para log.
- Para o celular alcançar de fora de casa, expor com HTTPS (ex.: túnel
  ou reverse proxy) — nunca abrir a porta crua na internet sem token.

## Conectar o app

Toque longo no núcleo do JARVIS → endereço do servidor + token → Salvar.
Comando de voz **"JARVIS, servidor"** diz se está online. Sem servidor
configurado ou alcançável, o app usa o cérebro na nuvem direto com o
mesmo conhecimento — nada quebra.

## Limite honesto

O ambiente da Gi (VM) não aceita conexões de entrada, então um servidor
sempre ligado lá dentro não é alcançável pelo celular. Por isso o
servidor é este programa pronto e testado para rodar numa máquina do
Lucas; enquanto ele não roda, a rota na nuvem segura o serviço.

## v27 — agentes em paralelo

Pedido composto (2+ partes reconhecíveis, ex.: "vê o clima, calcula
orçamento Artefam 2,20 por 2,52 e me fala uma cotação da Petrobras") é
quebrado pelo coordenador em subtarefas de especialistas (Clima,
Artefam, Finanças, Tarefas, Segurança, Gi, Cérebro) rodando ao mesmo
tempo — máx. 5, o resto espera na fila — e volta numa resposta só.
Frase comum com "e" ("lembra que gosto de futebol e pizza") não quebra.
Novas ferramentas sem chave: clima de Várzea Paulista (Open-Meteo) e
cotação (Petrobras, Vale, Ibovespa, dólar, bitcoin etc. via Yahoo);
se a fonte falhar, ele diz que falhou — nunca inventa número. Pedido de
previsão/compra/venda é recusado curto: ninguém prevê a bolsa.

Comandos de voz (status é a verdade do registro interno, nunca chute):

- "JARVIS, quantos agentes trabalhando" / "status dos agentes" /
  "quais agentes" — quem está rodando/na fila e as concluídas recentes.
- "JARVIS, cancela os agentes" — cancela a fila e descarta o resultado
  dos que estavam rodando.

Endpoints novos (com token): `GET /agents`, `POST /cancel-agents`.
`/health` mostra `version: 27`, agentes rodando e `local_brain`.
Cada subtarefa tem timeout de ~25s; se uma falhar, as outras entregam
e a falha é dita curto na mesma resposta.

### Cérebro local opcional (Ollama) — ligar depois, se quiser

Sem as variáveis abaixo, nada muda (cérebro na nuvem Kilo, como hoje).
Pra ligar um modelo local no próprio notebook:

1. Instale o Ollama e baixe um modelo **leve** (ex.: `ollama pull gemma3:4b`).
2. Defina antes de ligar o servidor:
   `JARVIS_LOCAL_BRAIN_URL=http://127.0.0.1:11434` e
   `JARVIS_LOCAL_BRAIN_MODEL=gemma3:4b`.
3. O servidor tenta o local primeiro (timeout curto) e cai pra nuvem
   sozinho se ele falhar ou demorar.

Antes de baixar modelo grande (tipo um de ~9,6 GB), confirme quanta RAM
o notebook tem: modelo pesado com vários agentes ao mesmo tempo pode
ficar mais lento que a nuvem, não mais rápido. Comece leve.

### Atualizar no notebook (Windows)

Até a v27: baixe o zip novo, extraia por cima da pasta atual (mantém
token e memória) e rode o arquivo **4-TESTAR-E-LIGAR-JARVIS.bat** —
sem precisar digitar o token de novo. Da v28 em diante o servidor se
atualiza sozinho (abaixo); o arquivo 4 continua servindo pra religar
na mão se algo travar.

## v28 — voz neural no servidor + autoatualização

- **Voz**: `POST /voz` (com token, corpo `{"text": "..."}`) devolve o
  mp3 do Antônio (`pt-BR-AntonioNeural`, rate -10%, pitch -4Hz, iguais
  ao app) gerado NO servidor via Edge Read Aloud v2, com cache em
  memória e em `voz_cache/` ao lado do script (frase repetida é
  instantânea). Resposta `audio/mpeg` com `X-Jarvis-Cache:
  edge|cache-memoria|cache-disco`; falha do Edge vira erro JSON honesto
  (502/504) pro celular cair pra reserva dele. Teto de 8s por frase e
  600 caracteres. O celular só toca — se a rede do aparelho bloquear o
  Edge, quem fala com a Microsoft é o notebook.
- **Autoatualização**: na subida (após 20s) e a cada 6h, busca este
  arquivo na URL fixa do repositório do Lucas
  (`raw.githubusercontent.com/wxzbuenoo/ARTEFAM/main/jarvis-android/server/jarvis_server.py`),
  exige `SERVER_VERSION` maior, tamanho plausível, compilar
  (py_compile) e **subir em porta reserva respondendo `/health`** com
  a versão nova (pré-voo, sem o token de verdade). Passou: backup em
  `jarvis_server.py.bak`, troca só o `jarvis_server.py`, reinicia e um
  vigia confere o `/health` por até 45s — se a versão nova não
  responder, ele restaura o backup e religa a antiga sozinho
  (rollback). Token, memória e cache nunca são tocados. Última
  atualização/check ficam em `jarvis_update_state.json` e no
  `GET /status` (com token; `/health` mostra `version`,
  `server_version`, `voz` e `auto_update`).
- **Desligar a autoatualização**: `JARVIS_NO_AUTO_UPDATE=1` no ambiente
  ou arquivo vazio `sem-auto-update.txt` ao lado do script (apagar o
  arquivo religa na próxima rodada, sem reiniciar).

## v29 — painel e voz no PC

`GET /painel` serve a página do painel (embutida neste arquivo,
`painel.html` é a fonte dela): reator ARC tela cheia com luz por
estado, relógio, status real e conversa por voz no Chrome do
notebook (Web Speech API pt-BR, sentinela na palavra JARVIS,
resposta falada pelo `POST /voz`). A página não contém o token:
ele é digitado uma vez e fica só no navegador; `/ask`, `/voz` e
`/status` continuam 401 sem token. No pacote Windows,
`5-ABRIR-PAINEL-JARVIS.bat` abre o painel e
`6-PAINEL-AO-LIGAR-O-PC.bat` é o opcional de abrir com o Windows.

## v30 — voz do filme, perfis e ouvinte nativo

- Voz padrão parecida com a do JARVIS do filme, sem clonagem:
  Antônio grave (-6%/-14%). Perfis por comando de voz ou
  `POST /voz-perfil {"perfil": "filme|normal|grave"}`; `POST /voz`
  aceita `perfil` opcional. Escolha em `voz-perfil.txt`.
- `jarvis_ouvinte.py`: ouvinte nativo Windows em segundo plano
  (Vosk small pt offline, ~52 MB disco, ~130 MB RAM), acorda só
  com "JARVIS", responde nas caixas do PC. `/health` traz
  `ouvinte_pc` e `voz_perfil`.
