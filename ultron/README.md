# ULTRON v2

Recriado do zero em 2026-12-22 a pedido do Lu ("Recria e coloca o
nome dela de Ultron"), depois do JARVIS v36 nao escutar direito.
Nome pessoal dele; "Ultron" tambem e Marvel — marca propria antes
da Play Store.

## Arquitetura simples
- Notebook: UM arquivo (`ultron.py`) ouve em segundo plano
  (Vosk leve offline, "Ultron" transcrito "outro"), pensa na
  cascata gratuita sem chave (OVH rodando modelos -> Grex -> Kilo -> TokenZero -> Pollinations -> LLM7, cooldown+cache), fala na voz do
  filme (Edge Antonio grave, catalogo por voz), serve painel
  reator limpo e /health com estado + tentativas pra Gi conferir.
- Celular: app minimo, ouvido/boca finos (reconhecedor Android
  pt-BR permanente, janela de conversa 45 s), cerebro/voz do
  notebook via Tailscale; sem notebook, basico local.
- Um instalador (`INSTALAR-ULTRON.bat`), autoupdate dos dois
  lados pelo repositorio, um numero de versao so.

## Instalar (notebook)
Baixar o zip, extrair, rodar INSTALAR-ULTRON.bat. Ele para o
JARVIS antigo, copia, instala bibliotecas a vista, cria atalhos,
liga e abre o painel. Teste: voz normal, "Ultron, que horas sao?"
