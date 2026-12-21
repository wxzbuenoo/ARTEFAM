package com.wxzbuenoo.jarvis

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Modo finanças (v24) — pedido do Lucas: "IA de trader que tenta
 * prever o que vai subir ou descer na bolsa".
 *
 * Versão segura e honesta do pedido:
 *  - NINGUÉM prevê a bolsa. Este módulo nunca promete previsão e
 *    nunca recomenda comprar ou vender um ativo específico.
 *  - O que ele faz de verdade: explica conceitos simples, lê
 *    cotação/variação atual e tendência PASSADA (30 dias) de um
 *    ativo, mostra o risco (quanto oscilou) e simula aportes
 *    (ex.: os 10% de cada Pix na LIG) com hipótese explícita.
 *  - Lucas é menor, Conta Kids: investimento é com o responsável.
 *    Nada aqui movimenta dinheiro nem abre conta.
 *
 * Fontes gratuitas sem chave (testadas em 21/12/2026):
 *  - Yahoo Finance chart (cotação + série de 1 mês; pode atrasar);
 *  - brapi.dev como reserva para ações brasileiras;
 *  - Banco Central (SGS) para Selic e dólar PTAX.
 * Se a fonte falhar, ele diz que não conseguiu — nunca inventa número.
 */
object Finance {

    private val ptBr = Locale("pt", "BR")

    private fun money(v: Double): String =
        "R$ " + String.format(ptBr, "%.2f", v)

    private fun pct(v: Double): String =
        (if (v > 0) "mais " else if (v < 0) "menos " else "") +
            String.format(ptBr, "%.1f", abs(v)) + " por cento"

    /** Empresas/ativos falados pelo nome -> símbolo de cotação. */
    private val names = listOf(
        "ibovespa" to "^BVSP", "bolsa hoje" to "^BVSP", "indice bovespa" to "^BVSP",
        "petrobras" to "PETR4.SA", "vale" to "VALE3.SA",
        "itau" to "ITUB4.SA", "bradesco" to "BBDC4.SA",
        "banco do brasil" to "BBAS3.SA", "magalu" to "MGLU3.SA",
        "magazine luiza" to "MGLU3.SA", "ambev" to "ABEV3.SA",
        "weg" to "WEGE3.SA", "nubank" to "ROXO34.SA",
        "apple" to "AAPL", "microsoft" to "MSFT", "tesla" to "TSLA",
        "amazon" to "AMZN", "google" to "GOOGL", "nvidia" to "NVDA",
        "bitcoin" to "BTC-USD", "ethereum" to "ETH-USD",
        "dolar" to "BRL=X"
    )

    private val concepts = listOf(
        listOf("day trade", "daytrade") to
            "Day trade é comprar e vender no mesmo dia tentando lucrar com oscilação pequena, senhor. A maioria perde dinheiro nisso; não é caminho pra guardar os dez por cento do Pix.",
        listOf("tesouro selic") to
            "Tesouro Selic é emprestar dinheiro pro governo rendendo perto da Selic, senhor. É dos investimentos mais seguros e dá pra resgatar em dia útil, mas na Conta Kids é com o responsável.",
        listOf("lig") to
            "A LIG Liquidez rende uma parte do CDI com resgate diário, senhor. É onde vão os dez por cento de cada Pix; o aporte é seu, com o responsável, no app do Inter.",
        listOf("selic") to
            "Selic é a taxa básica de juros do Brasil, senhor. Ela manda no rendimento de Tesouro Selic, CDB e LIG: Selic alta, renda fixa rende mais.",
        listOf("cdi") to
            "CDI é a taxa que os bancos usam entre si, colada na Selic, senhor. Quando um investimento rende oitenta e cinco por cento do CDI, rende oitenta e cinco por cento dessa taxa.",
        listOf("ipca", "inflacao") to
            "IPCA mede a inflação, senhor: quanto os preços subiram. Se seu dinheiro rende menos que o IPCA, ele perde poder de compra mesmo crescendo no número.",
        listOf("dividendo") to
            "Dividendo é parte do lucro que a empresa distribui a quem tem a ação, senhor. Não é garantido: empresa sem lucro pode não pagar nada.",
        listOf("fundo imobiliario", "fii") to
            "Fundo imobiliário junta dinheiro de muita gente pra investir em imóveis, senhor. Costuma pagar rendimento mensal, mas a cota oscila na bolsa e pode cair.",
        listOf("etf") to
            "ETF é um fundo negociado na bolsa que segue um índice, senhor: uma cota só espalha o dinheiro por várias empresas. Oscila junto com o mercado, sem promessa de ganho.",
        listOf("renda fixa") to
            "Renda fixa é emprestar dinheiro com regra de rendimento conhecida antes, senhor, como Tesouro, CDB e LIG. Risco menor, ganho menor, e sem susto de bolsa.",
        listOf("renda variavel") to
            "Renda variável é o que oscila sem regra garantida, senhor, como ações. Pode render mais no longo prazo e pode cair forte no caminho.",
        listOf("juros compostos") to
            "Juros compostos são juros sobre juros, senhor: o rendimento de hoje rende amanhã também. É por isso que aporte pequeno todo mês cresce com o tempo.",
        listOf("diversificacao", "diversificar") to
            "Diversificar é não pôr tudo num lugar só, senhor. Se um investimento cai, os outros seguram; é proteção, não garantia de lucro.",
        listOf("acao", "acoes") to
            "Ação é um pedacinho de uma empresa, senhor. O preço sobe e desce conforme o mercado acha que ela vale; ninguém sabe o preço de amanhã.",
        listOf("bolsa") to
            "A bolsa é o mercado onde ações são compradas e vendidas, senhor. Preço muda o dia todo por notícia, lucro e humor do mercado; prever o próximo movimento, ninguém prevê."
    )

    private fun tickerOf(command: String): String? {
        for ((name, symbol) in names) {
            if (command.contains(name)) return symbol
        }
        // Código falado/escrito tipo petr4, vale3, bbas3, mxrf11.
        val m = Regex("""\b([a-z]{4}\d{1,2})\b""").find(command) ?: return null
        return m.groupValues[1].uppercase(ptBr) + ".SA"
    }

    /** O reconhecedor às vezes escreve número por extenso. */
    private fun digits(command: String): String {
        val words = mapOf(
            "dois" to "2", "duas" to "2",
            "tres" to "3", "quatro" to "4", "cinco" to "5", "seis" to "6",
            "sete" to "7", "oito" to "8", "nove" to "9", "dez" to "10",
            "onze" to "11", "doze" to "12", "quinze" to "15",
            "vinte" to "20", "trinta" to "30", "cinquenta" to "50",
            "cem" to "100", "duzentos" to "200",
            "quinhentos" to "500", "mil" to "1000"
        )
        var out = command
            .replace(Regex("""\bum ano\b"""), "1 ano")
            .replace(Regex("""\bum mes\b"""), "1 mes")
        for ((word, digit) in words) {
            out = out.replace(Regex("""\b$word\b"""), digit)
        }
        return out
    }

    private fun numbers(command: String): List<Double> =
        Regex("""\d+(?:[.,]\d+)?""").findAll(digits(command))
            .mapNotNull { it.value.replace(',', '.').toDoubleOrNull() }
            .toList()

    /** Este comando é do modo finanças? (antes do cérebro livre) */
    fun isFinance(command: String): Boolean {
        if (command.contains("modo financas") || command == "financas" ||
            command.contains("modo trader") || command.contains("me ajuda com financas") ||
            command.contains("ajuda com financas")
        ) return true
        if (command.contains("preve") || command.contains("previsao") ||
            command.contains("vai subir") || command.contains("vai descer") ||
            command.contains("vai cair") || command.contains("devo comprar") ||
            command.contains("devo vender") || command.contains("vale a pena comprar") ||
            command.contains("vale a pena vender") || command.contains("compra ou vende") ||
            command.contains("o que comprar na bolsa") ||
            command.contains("qual acao comprar")
        ) return true
        if (command.contains("simula") || command.contains("simulacao") ||
            (command.contains("quanto rende") && numbers(command).isNotEmpty())
        ) return true
        if (command.contains("cotacao") || command.contains("tendencia") ||
            command.contains("preco da acao") || command.contains("quanto esta") ||
            command.contains("como esta a bolsa") || command.contains("bolsa hoje") ||
            command.contains("ibovespa") ||
            ((command.contains("risco")) && tickerOf(command) != null)
        ) return true
        if ((command.contains("o que e") || command.contains("o que sao") ||
                command.contains("explica")) &&
            concepts.any { (keys, _) -> keys.any { command.contains(it) } }
        ) return true
        if (command.contains("quanto esta a selic") ||
            command.contains("taxa selic") || command.contains("selic hoje")
        ) return true
        return false
    }

    /** Resposta falada. Bloqueante (rede): chamar fora da thread principal. */
    fun answer(command: String): String {
        // 1) Pedido de previsão/recomendação: recusa honesta + o que dá.
        if (command.contains("preve") || command.contains("previsao") ||
            command.contains("vai subir") || command.contains("vai descer") ||
            command.contains("vai cair") || command.contains("devo comprar") ||
            command.contains("devo vender") || command.contains("vale a pena comprar") ||
            command.contains("vale a pena vender") || command.contains("compra ou vende") ||
            command.contains("o que comprar na bolsa") ||
            command.contains("qual acao comprar")
        ) {
            val ticker = tickerOf(command)
            val base = "Prever a bolsa ninguém prevê, senhor, e eu não recomendo comprar ou vender ativo específico. " +
                "Quem promete isso está vendendo ilusão."
            return if (ticker != null) base + " O que eu faço é mostrar a cotação e a tendência passada: " +
                quoteText(ticker)
            else base + " Posso mostrar cotação, tendência passada e risco de um ativo, e simular seus aportes."
        }

        // 2) Simulação de aportes (ex.: 10% do Pix na LIG).
        if (command.contains("simula") || command.contains("simulacao") ||
            command.contains("quanto rende")
        ) return simulate(command)

        // 3) Selic oficial do Banco Central.
        if (command.contains("selic") &&
            (command.contains("quanto") || command.contains("taxa") ||
                command.contains("hoje") || command.contains("atual"))
        ) {
            val selic = fetchSelic()
            return if (selic != null)
                "Selic em ${String.format(ptBr, "%.2f", selic)} por cento ao ano, senhor, pelo Banco Central. " +
                    "É ela que puxa o rendimento da LIG e do Tesouro Selic."
            else "Não consegui ler a Selic agora, senhor. Sem número inventado."
        }

        // 4) Conceitos simples.
        if (command.contains("o que e") || command.contains("o que sao") ||
            command.contains("explica")
        ) {
            for ((keys, text) in concepts) {
                if (keys.any { command.contains(it) }) return text
            }
        }

        // 5) Cotação / tendência passada / risco.
        val ticker = tickerOf(command)
        if (ticker != null) return quoteText(ticker)
        if (command.contains("cotacao") || command.contains("tendencia")) {
            return "De qual ativo, senhor? Diga, por exemplo: cotação da Petrobras, ou tendência do Ibovespa."
        }

        // 6) Modo finanças: o que ele faz, com o limite claro.
        return "Modo finanças, senhor: explico conceitos, mostro cotação e tendência passada de um ativo, " +
            "o risco dele, e simulo aportes como os dez por cento do Pix. Prever a bolsa ninguém prevê, " +
            "e investimento na Conta Kids é com o responsável. Experimente: cotação da Petrobras."
    }

    // ---------- Cotação + tendência passada + risco ----------

    private data class Quote(
        val symbol: String, val price: Double, val currency: String,
        val closes: List<Double>
    )

    private fun quoteText(symbol: String): String {
        val q = fetchYahoo(symbol) ?: fetchBrapi(symbol)
            ?: return "Não consegui ler a cotação de ${symbol.removeSuffix(".SA")} agora, senhor. " +
                "Sem número inventado; tente de novo em instantes."
        val closes = q.closes.filter { it > 0 }
        val dayChange = if (closes.size >= 2)
            (closes.last() / closes[closes.size - 2] - 1) * 100 else 0.0
        val monthChange = if (closes.size >= 2)
            (closes.last() / closes.first() - 1) * 100 else 0.0
        // Risco em linguagem simples: oscilação típica diária do mês.
        val returns = closes.zipWithNext { a, b -> b / a - 1 }
        val vol = if (returns.size >= 3) {
            val mean = returns.average()
            sqrt(returns.sumOf { (it - mean).pow(2) } / returns.size) * 100
        } else 0.0
        val risk = when {
            vol >= 2.5 -> "risco alto: oscilou forte no mês"
            vol >= 1.2 -> "risco médio: oscilou bastante no mês"
            vol > 0 -> "oscilação mais calma no mês, sem garantia nenhuma"
            else -> "sem série suficiente para medir o risco"
        }
        val label = symbol.removeSuffix(".SA").removePrefix("^")
        val priceText = if (q.currency == "BRL" && symbol != "^BVSP") money(q.price)
            else String.format(ptBr, "%,.2f", q.price) +
                if (q.currency == "USD") " dólares" else " pontos"
        return "$label a $priceText, senhor: hoje ${pct(dayChange)}, " +
            "em trinta dias ${pct(monthChange)}. $risk. " +
            "Isso é o passado, não previsão."
    }

    private fun fetchYahoo(symbol: String): Quote? {
        return try {
        val url = "https://query1.finance.yahoo.com/v8/finance/chart/" +
            URLEncoder.encode(symbol, "UTF-8") + "?range=1mo&interval=1d"
        val root = JSONObject(httpGet(url) ?: return null)
        val result = root.optJSONObject("chart")?.optJSONArray("result")
            ?.optJSONObject(0) ?: return null
        val meta = result.optJSONObject("meta") ?: return null
        val price = meta.optDouble("regularMarketPrice", Double.NaN)
        if (price.isNaN() || price <= 0) return null
        val closesArr = result.optJSONObject("indicators")
            ?.optJSONArray("quote")?.optJSONObject(0)?.optJSONArray("close")
        val closes = mutableListOf<Double>()
        if (closesArr != null) {
            for (i in 0 until closesArr.length()) {
                val v = closesArr.optDouble(i, Double.NaN)
                if (!v.isNaN() && v > 0) closes.add(v)
            }
        }
        if (closes.isEmpty() || abs(closes.last() - price) / price > 0.001) {
            closes.add(price)
        }
        Quote(symbol, price, meta.optString("currency", "BRL"), closes)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchBrapi(symbol: String): Quote? {
        if (!symbol.endsWith(".SA")) return null
        return try {
            val code = symbol.removeSuffix(".SA")
            val url = "https://brapi.dev/api/quote/$code?range=1mo&interval=1d"
            val root = JSONObject(httpGet(url) ?: return null)
            val r = root.optJSONArray("results")?.optJSONObject(0) ?: return null
            val price = r.optDouble("regularMarketPrice", Double.NaN)
            if (price.isNaN() || price <= 0) return null
            val hist = r.optJSONArray("historicalDataPrice")
            val closes = mutableListOf<Double>()
            if (hist != null) {
                for (i in 0 until hist.length()) {
                    val v = hist.optJSONObject(i)?.optDouble("close", Double.NaN)
                        ?: Double.NaN
                    if (!v.isNaN() && v > 0) closes.add(v)
                }
            }
            if (closes.isEmpty()) closes.add(price)
            Quote(symbol, price, r.optString("currency", "BRL"), closes)
        } catch (_: Exception) {
            null
        }
    }

    /** Selic meta (% ao ano) — Banco Central, série SGS 432. */
    private fun fetchSelic(): Double? {
        return try {
        val text = httpGet(
            "https://api.bcb.gov.br/dados/serie/bcdata.sgs.432/dados/ultimos/1?formato=json"
        ) ?: return null
        val arr = org.json.JSONArray(text)
        arr.optJSONObject(arr.length() - 1)?.optString("valor")
            ?.replace(',', '.')?.toDoubleOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (JARVIS)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                .use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ---------- Simulação de aportes ----------

    /**
     * "simula 10 reais por mês por 12 meses", "simula aporte de 50
     * por mês durante 2 anos", "simula dez por cento de um pix de
     * 200", "quanto rende 100 reais na lig em 1 ano".
     * Hipótese de taxa sempre falada; resultado é simulação, não promessa.
     */
    private fun simulate(rawCommand: String): String {
        val command = digits(rawCommand)
        val nums = numbers(command)
        if (nums.isEmpty()) {
            return "Simulo, senhor: diga o valor e o tempo. Exemplo: simula dez reais por mês por doze meses."
        }
        // Taxa falada ("a 10 por cento ao ano") ou hipótese da LIG.
        var annualRate: Double? = null
        val rateMatch = Regex("""(\d+(?:[.,]\d+)?)\s*por cento""").find(command)
        val isTenPercentPix = command.contains("pix") &&
            (command.contains("dez por cento") || command.contains("10 por cento"))
        if (rateMatch != null && !isTenPercentPix) {
            annualRate = rateMatch.groupValues[1].replace(',', '.').toDoubleOrNull()
                ?.div(100)
        }
        val rateAssumption: String
        if (annualRate == null) {
            val selic = fetchSelic()
            // LIG ~85% do CDI; CDI fica colado na Selic (aprox. -0,10 p.p.).
            annualRate = if (selic != null) (selic - 0.10) * 0.85 / 100 else 0.10
            rateAssumption = if (selic != null)
                "hipótese de LIG a oitenta e cinco por cento do CDI de hoje"
            else "hipótese de dez por cento ao ano"
        } else {
            rateAssumption = "hipótese de " +
                String.format(ptBr, "%.1f", annualRate * 100) + " por cento ao ano"
        }

        // Prazo: anos/meses falados; padrão 12 meses.
        var months = 12
        val yearMatch = Regex("""(\d+)\s*anos?""").find(command)
        val monthMatch = Regex("""(\d+)\s*mes""").find(command)
        if (yearMatch != null) months = yearMatch.groupValues[1].toInt() * 12
        else if (monthMatch != null) months = monthMatch.groupValues[1].toInt()
        months = months.coerceIn(1, 600)

        // Valor: aporte mensal, valor único, ou 10% de um Pix.
        val monthly = command.contains("por mes") || command.contains("todo mes") ||
            command.contains("mensal")
        val amountNums = nums.filter { n ->
            // fora prazo e taxa já lidos
            n != yearMatch?.groupValues?.get(1)?.toDoubleOrNull() &&
                n != monthMatch?.groupValues?.get(1)?.toDoubleOrNull() &&
                (rateMatch == null || isTenPercentPix ||
                    n != rateMatch.groupValues[1].replace(',', '.').toDoubleOrNull())
        }
        val amount = if (isTenPercentPix) {
            // O valor do Pix é o último número (o 10 é a porcentagem).
            (amountNums.filter { it != 10.0 }.lastOrNull() ?: nums.last()) * 0.10
        } else {
            amountNums.firstOrNull() ?: nums.first()
        }

        val r = (1 + annualRate).pow(1.0 / 12) - 1
        val growth = (1 + r).pow(months)
        val (invested, total) = if (monthly) {
            val fv = if (r > 0) amount * ((growth - 1) / r) else amount * months
            (amount * months) to fv
        } else {
            amount to (amount * growth)
        }
        val period = if (months % 12 == 0 && months >= 12)
            "${months / 12} ano(s)" else "$months meses"
        val what = when {
            isTenPercentPix -> "Os dez por cento desse Pix, ${money(amount)}"
            monthly -> "${money(amount)} por mês"
            else -> money(amount)
        }
        return "$what em $period, senhor: guardado ${money(invested)}, " +
            "simulado ${money(total)} com $rateAssumption. " +
            "Simulação não é promessa, e o aporte é com o responsável."
    }
}
