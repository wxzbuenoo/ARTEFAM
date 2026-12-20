# Servidor do agente JARVIS (super IA, v21)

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
