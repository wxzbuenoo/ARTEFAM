package com.wxzbuenoo.jarvis

import android.content.Context
import java.util.Calendar

/**
 * Autoevolução segura (v25) — pedido do Lucas: "alguma configuração
 * que faça ele evoluir solo, tipo ele se autoprojeta e evolui".
 *
 * O que ele faz de verdade, sozinho, com o uso:
 *  - aprende comandos frequentes e os horários em que o Lucas pede;
 *  - aprende preferências faladas ("prefiro...", "fala mais curto")
 *    e correções ("quis dizer lanterna" vira atalho aprendido);
 *  - aprende atalhos ensinados ("quando eu falar X, faz Y");
 *  - registra tudo o que aprendeu ("o que você aprendeu");
 *  - se autoprojeta: revisa os aprendizados e PROPÕE o próximo
 *    upgrade ("evoluir agora"). Mudança grande só com o "sim" dele:
 *    ajuste de configuração ele aplica na hora do sim; ideia de
 *    código novo entra na fila da Gi para a próxima versão.
 *
 * Limites duros, sem exceção:
 *  - NUNCA reescreve o próprio código no celular;
 *  - NUNCA muda permissões, nunca gasta, nunca manda mensagem a
 *    terceiros, nunca mexe em conta sozinho;
 *  - só aprende de comando que o Lucas deu depois de chamar
 *    "JARVIS" (ou pelo painel) — conversa do ambiente, nunca;
 *  - guarda categorias/horários/contagens, não transcrição do que
 *    ele fala (atalho/preferência que ele ensina, sim, porque é o
 *    que ele pediu para guardar). Tudo só no aparelho.
 *  - interruptor por voz: "desliga a evolução" para de aprender.
 */
object Evolution {

    private const val PREFS = "jarvis_evolution"

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- Interruptor ----------

    /** Ligada por padrão: foi o Lucas que pediu para ele evoluir solo. */
    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("enabled", true)

    fun setEnabled(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean("enabled", value).apply()
        refreshState(ctx)
    }

    fun isEvolutionCommand(command: String): Boolean =
        command.contains("evolucao") || command.contains("evoluir") ||
            command.contains("evolui") || command.contains("o que voce aprendeu") ||
            command.contains("o que aprendeu") || command.contains("aprendizados") ||
            command.contains("propoe uma melhoria") ||
            command.contains("sugere um upgrade") ||
            command.contains("sugere uma melhoria") ||
            command.contains("upgrade pra gi") ||
            command.contains("upgrade para a gi") ||
            command.contains("upgrades pra gi") ||
            command.contains("status dos upgrades") ||
            command.contains("meus upgrades") ||
            command.contains("propostas de upgrade")

    // ---------- Categorias (puro, testável) ----------

    /** Categoria de um comando já normalizado (sem acento). */
    fun categorize(command: String): String = when {
        command.contains("resumo") || command.contains("briefing") -> "resumo"
        command.contains("artefam") || command.contains("orcamento") ||
            command.contains("painel de tv") || command.contains("marcenaria") -> "artefam"
        command.contains("cotacao") || command.contains("bolsa") ||
            command.contains("pix") || command.contains("invest") ||
            command.contains("selic") || command.contains("dividendo") ||
            command.contains("financa") -> "financas"
        command.contains("tarefa") || command.contains("compromisso") ||
            command.contains("lembrete") || command.contains("timer") ||
            command.contains("alarme") -> "tarefas"
        command.contains("clima") || command.contains("tempo la fora") -> "clima"
        command.contains("lanterna") || command.contains("volume") ||
            command.contains("brilho") || command.contains("nao perturbe") ||
            command.contains("abre o") || command.contains("abrir") ||
            command.contains("bluetooth") || command.contains("bateria") -> "celular"
        command.contains("virus") || command.contains("seguranca") -> "seguranca"
        command.contains("lembra que") || command.contains("anota") ||
            command.contains("memoria") -> "memoria"
        command.contains("pra gi") || command.contains("para a gi") -> "gi"
        command.contains("que horas") || command.contains("que dia") -> "horas"
        command.contains("pontuacao") || command.contains("pontuar") -> "pontuacao"
        else -> "perguntas"
    }

    fun categoryLabel(cat: String): String = when (cat) {
        "resumo" -> "resumo do dia"
        "artefam" -> "Artefam e orçamentos"
        "financas" -> "finanças e Pix"
        "tarefas" -> "tarefas e lembretes"
        "clima" -> "clima"
        "celular" -> "controle do celular"
        "seguranca" -> "segurança do celular"
        "memoria" -> "memória e anotações"
        "gi" -> "pedidos pra Gi"
        "horas" -> "hora e data"
        "pontuacao" -> "prática de pontuação"
        else -> "perguntas livres"
    }

    /** Comando que não pode virar atalho aprendido, por segurança. */
    fun unsafeAction(action: String): Boolean {
        val blocked = listOf(
            "pix", "paga", "compra", "transfere", "senha", "permissao",
            "apaga", "desinstala", "manda mensagem", "envia mensagem",
            "whatsapp", "formata", "restaura de fabrica"
        )
        return action.isBlank() || action.length > 80 ||
            blocked.any { action.contains(it) }
    }

    /**
     * "quando eu falar X faz Y" / "quando eu disser X, Y" ->
     * (gatilho, ação). Null se não for ensinamento de atalho.
     */
    fun parseAliasTeaching(command: String): Pair<String, String>? {
        val prefixes = listOf(
            "quando eu falar ", "quando eu disser ", "quando eu pedir ",
            "se eu falar ", "se eu disser "
        )
        for (prefix in prefixes) {
            if (!command.startsWith(prefix)) continue
            val rest = command.removePrefix(prefix).trim()
            val separators = listOf(" faz ", " faca ", " executa ", " entao ")
            for (sep in separators) {
                val idx = rest.indexOf(sep)
                if (idx > 0) {
                    val trigger = rest.substring(0, idx).trim()
                    val action = rest.substring(idx + sep.length).trim()
                    if (trigger.isNotBlank() && !unsafeAction(action)) {
                        return trigger to action
                    }
                    return null
                }
            }
            return null
        }
        return null
    }

    /** Correção falada: "quis dizer X" devolve X; senão null. */
    fun parseCorrection(command: String): String? {
        for (marker in listOf("quis dizer ", "eu quis dizer ", "era pra ser ")) {
            val idx = command.indexOf(marker)
            if (idx >= 0) {
                val target = command.substring(idx + marker.length).trim()
                if (target.isNotBlank() && !unsafeAction(target)) return target
            }
        }
        return null
    }

    fun isCorrection(command: String): Boolean =
        parseCorrection(command) != null ||
            command.startsWith("nao e isso") || command.startsWith("ta errado") ||
            command.startsWith("esta errado") || command.contains("corrige isso")

    /** Preferência de estilo falada: "curto", "detalhado" ou null. */
    fun parseStylePreference(command: String): String? = when {
        command.contains("fala menos") || command.contains("mais curto") ||
            command.contains("responde curto") || command.contains("sem explicar") ||
            command.contains("para de explicar") -> "curto"
        command.contains("explica mais") || command.contains("mais detalhe") ||
            command.contains("responde completo") -> "detalhado"
        else -> null
    }

    /** "prefiro X" / "eu gosto de X" -> X (curto), senão null. */
    fun parsePreference(command: String): String? {
        for (prefix in listOf("prefiro ", "eu prefiro ", "gosto de ", "eu gosto de ")) {
            if (command.startsWith(prefix)) {
                val value = command.removePrefix(prefix).trim()
                if (value.isNotBlank() && value.length <= 60) return value
            }
        }
        return null
    }

    // ---------- Estatísticas: categoria -> contagem e horários ----------

    data class Stat(var count: Int = 0, val hours: IntArray = IntArray(24)) {
        fun topHour(): Int = hours.indices.maxByOrNull { hours[it] } ?: -1
        fun topHourCount(): Int = hours.maxOrNull() ?: 0
    }

    // Formato guardado: uma linha por categoria
    // "categoria|total|h0,h1,...,h23" (só no aparelho).
    fun encodeStats(stats: Map<String, Stat>): String =
        stats.entries.joinToString("\n") { (cat, s) ->
            "$cat|${s.count}|" + s.hours.joinToString(",")
        }

    fun decodeStats(raw: String): MutableMap<String, Stat> {
        val out = mutableMapOf<String, Stat>()
        for (line in raw.lines()) {
            val parts = line.split("|")
            if (parts.size != 3) continue
            val hours = parts[2].split(",").mapNotNull { it.toIntOrNull() }
            if (hours.size != 24) continue
            out[parts[0]] = Stat(parts[1].toIntOrNull() ?: 0, hours.toIntArray())
        }
        return out
    }

    private fun stats(ctx: Context): MutableMap<String, Stat> =
        decodeStats(prefs(ctx).getString("stats", "") ?: "")

    private fun saveStats(ctx: Context, stats: Map<String, Stat>) =
        prefs(ctx).edit().putString("stats", encodeStats(stats)).apply()

    // ---------- Registro do que aprendeu ----------

    private fun learnings(ctx: Context): MutableList<String> =
        (prefs(ctx).getString("learnings", "") ?: "")
            .lines().filter { it.isNotBlank() }.toMutableList()

    private fun addLearning(ctx: Context, text: String) {
        val list = learnings(ctx)
        if (list.lastOrNull() == text) return
        list.add(text)
        prefs(ctx).edit()
            .putString("learnings", list.takeLast(40).joinToString("\n"))
            .apply()
    }

    fun learnedCount(ctx: Context): Int = learnings(ctx).size

    // ---------- Atalhos aprendidos ----------

    fun aliases(ctx: Context): Map<String, String> =
        (prefs(ctx).getString("aliases", "") ?: "").lines()
            .mapNotNull { line ->
                val idx = line.indexOf("=>")
                if (idx <= 0) null
                else line.substring(0, idx) to line.substring(idx + 2)
            }.toMap()

    private fun saveAlias(ctx: Context, trigger: String, action: String) {
        val map = aliases(ctx).toMutableMap()
        map[trigger] = action
        prefs(ctx).edit().putString(
            "aliases",
            map.entries.toList().takeLast(30).joinToString("\n") { "${it.key}=>${it.value}" }
        ).apply()
    }

    /** Se o comando é um atalho aprendido, devolve a ação dele. */
    fun aliasAction(ctx: Context, command: String): String? =
        if (enabled(ctx)) aliases(ctx)[command] else null

    // ---------- Preferências aprendidas ----------

    fun style(ctx: Context): String = prefs(ctx).getString("style", "") ?: ""
    fun preferences(ctx: Context): List<String> =
        (prefs(ctx).getString("preferences", "") ?: "")
            .lines().filter { it.isNotBlank() }
    fun corrections(ctx: Context): Int = prefs(ctx).getInt("corrections", 0)
    fun totalCommands(ctx: Context): Int = prefs(ctx).getInt("total", 0)

    private var lastCommand: String = ""

    /**
     * Aprende com um comando que o Lucas deu (já normalizado).
     * Silencioso: nunca fala por conta disso. Devolve uma nota curta
     * quando aprendeu algo novo na hora (atalho/preferência), para o
     * serviço confirmar curto; senão null.
     */
    fun record(ctx: Context, command: String): String? {
        if (!enabled(ctx) || command.isBlank()) return null
        if (isEvolutionCommand(command)) return null
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val p = prefs(ctx)
        p.edit().putInt("total", totalCommands(ctx) + 1).apply()

        // Ensinamento de atalho: "quando eu falar X faz Y".
        parseAliasTeaching(command)?.let { (trigger, action) ->
            saveAlias(ctx, trigger, action)
            addLearning(ctx, "atalho aprendido: \"$trigger\" vira \"$action\"")
            refreshState(ctx)
            return "Aprendido, senhor. Quando falar \"$trigger\", eu faço \"$action\"."
        }

        // Correção: aprende a não repetir e, se deu para ligar com o
        // comando anterior, guarda o atalho certo.
        if (isCorrection(command)) {
            p.edit().putInt("corrections", corrections(ctx) + 1).apply()
            val target = parseCorrection(command)
            if (target != null && lastCommand.isNotBlank() &&
                lastCommand != command && !unsafeAction(lastCommand)
            ) {
                saveAlias(ctx, lastCommand, target)
                addLearning(
                    ctx,
                    "correção aprendida: \"$lastCommand\" quer dizer \"$target\""
                )
                refreshState(ctx)
                return "Corrigido e aprendido, senhor. Da próxima, \"$lastCommand\" vira \"$target\"."
            }
            addLearning(ctx, "correção registrada; vou conferir antes de repetir")
            refreshState(ctx)
            return null
        }

        // Preferência de estilo e preferência falada.
        parseStylePreference(command)?.let { style ->
            p.edit().putString("style", style).apply()
            addLearning(
                ctx,
                if (style == "curto") "prefere respostas curtas, sem explicação"
                else "prefere respostas mais completas"
            )
            refreshState(ctx)
            return if (style == "curto") "Entendido, senhor. Curto e direto."
            else "Entendido, senhor. Respostas mais completas."
        }
        parsePreference(command)?.let { pref ->
            val list = preferences(ctx).toMutableList()
            if (pref !in list) {
                list.add(pref)
                p.edit().putString(
                    "preferences", list.takeLast(20).joinToString("\n")
                ).apply()
                addLearning(ctx, "preferência: $pref")
                refreshState(ctx)
                return "Guardado, senhor."
            }
        }

        // Frequência e horário do tipo de comando.
        val cat = categorize(aliases(ctx)[command] ?: command)
        val all = stats(ctx)
        val stat = all.getOrPut(cat) { Stat() }
        stat.count++
        stat.hours[hour]++
        saveStats(ctx, all)
        lastCommand = command
        // Marcos de aprendizado: registra quando um hábito se forma.
        if (stat.count == 3 || stat.count == 5 || stat.count == 10 ||
            stat.count == 25
        ) {
            val top = stat.topHour()
            addLearning(
                ctx,
                "hábito: pede ${categoryLabel(cat)} com frequência" +
                    if (top >= 0 && stat.topHourCount() >= 2)
                        ", mais por volta das ${top}h" else ""
            )
        }
        refreshState(ctx)
        return null
    }

    // ---------- Sugestão pelo hábito (ajuste sozinho, reversível) ----------

    /**
     * Se neste horário o Lucas costuma pedir algo, sugere curto.
     * No máximo uma vez por dia por categoria; só sugere, não executa.
     */
    fun habitSuggestion(ctx: Context): String? {
        if (!enabled(ctx)) return null
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        val all = stats(ctx)
        val candidate = all.entries
            .filter { (_, s) -> s.count >= 4 && s.hours[hour] >= 3 }
            .maxByOrNull { it.value.hours[hour] } ?: return null
        val key = "suggested_${candidate.key}_$day"
        if (prefs(ctx).getBoolean(key, false)) return null
        prefs(ctx).edit().putBoolean(key, true).apply()
        return "Senhor, por esse horário o senhor costuma pedir " +
            "${categoryLabel(candidate.key)}. Quer que eu faça agora?"
    }

    // ---------- Autoprojeção: proposta de próximo upgrade ----------

    data class Proposal(val kind: String, val text: String, val detail: String)

    // kind: "config:manha:<hora>" aplica ajuste ao aprovar;
    //       "config:curto" idem; "upgrade" entra na fila da Gi.
    fun propose(ctx: Context): Proposal {
        val all = stats(ctx)
        val top = all.entries.maxByOrNull { it.value.count }
        val total = totalCommands(ctx)
        return when {
            top != null && top.value.count >= 4 &&
                top.key == "resumo" && top.value.topHour() in 5..11 &&
                !Prefs.morningEnabled(ctx) -> Proposal(
                "config:manha:${top.value.topHour()}",
                "O senhor pede resumo de manhã com frequência. " +
                    "Posso deixar o resumo da manhã automático às " +
                    "${top.value.topHour()}h. Aprova, senhor?",
                "resumo da manhã automático às ${top.value.topHour()}h"
            )
            corrections(ctx) >= 3 && style(ctx) != "curto" -> Proposal(
                "config:curto",
                "O senhor já me corrigiu ${corrections(ctx)} vezes. " +
                    "Posso deixar minhas respostas ainda mais curtas e " +
                    "diretas. Aprova, senhor?",
                "respostas mais curtas e diretas"
            )
            top != null && top.value.count >= 5 -> Proposal(
                "upgrade",
                "O que o senhor mais usa é ${categoryLabel(top.key)} " +
                    "(${top.value.count} vezes). Meu próximo upgrade " +
                    "proposto: deixar ${categoryLabel(top.key)} ainda " +
                    "mais rápido, com atalho de uma palavra. Se aprovar, " +
                    "mando a ideia pra fila da Gi pra próxima versão; " +
                    "eu não reescrevo meu código sozinho. Aprova, senhor?",
                "upgrade: atalho rápido para ${categoryLabel(top.key)}"
            )
            total >= 10 -> Proposal(
                "upgrade",
                "Já aprendi com $total comandos seus, senhor. Meu " +
                    "próximo upgrade proposto: um comando novo baseado " +
                    "no que o senhor mais pede. Se aprovar, mando a " +
                    "ideia pra fila da Gi pra próxima versão. Aprova, senhor?",
                "upgrade: comando novo pelo hábito de uso"
            )
            else -> Proposal(
                "upgrade",
                "Ainda estou aprendendo seus hábitos, senhor: " +
                    "$total comando(s) até agora. Meu próximo upgrade " +
                    "proposto: continuar observando e propor de novo " +
                    "quando um hábito se formar. Nada muda sem seu sim. " +
                    "Aprova, senhor?",
                "upgrade: seguir aprendendo e propor de novo"
            )
        }
    }

    fun savePendingProposal(ctx: Context, proposal: Proposal) {
        prefs(ctx).edit()
            .putString("pending_kind", proposal.kind)
            .putString("pending_detail", proposal.detail)
            .putLong("pending_at", System.currentTimeMillis())
            .apply()
        refreshState(ctx)
    }

    /** Proposta esperando o sim (vale 15 minutos). */
    fun pendingProposal(ctx: Context): Proposal? {
        val p = prefs(ctx)
        val kind = p.getString("pending_kind", "") ?: ""
        if (kind.isBlank()) return null
        if (System.currentTimeMillis() - p.getLong("pending_at", 0L) >
            15 * 60_000L
        ) {
            clearPendingProposal(ctx)
            return null
        }
        return Proposal(kind, "", p.getString("pending_detail", "") ?: "")
    }

    fun clearPendingProposal(ctx: Context) {
        prefs(ctx).edit().remove("pending_kind").remove("pending_detail")
            .remove("pending_at").apply()
        refreshState(ctx)
    }

    /**
     * Aplica a proposta aprovada. Configuração: aplica aqui, na hora.
     * Upgrade de código: NUNCA aqui — devolve o texto para entrar na
     * fila da Gi (próxima versão, com a Gi compilando e o Lucas
     * instalando). Devolve (fala curta, textoPraGi ou null).
     */
    fun applyApproved(ctx: Context, proposal: Proposal): Pair<String, String?> {
        clearPendingProposal(ctx)
        return when {
            proposal.kind.startsWith("config:manha:") -> {
                val hour = proposal.kind.removePrefix("config:manha:")
                    .toIntOrNull() ?: 7
                Prefs.setMorningTime(ctx, hour, 0)
                Prefs.setMorningEnabled(ctx, true)
                addLearning(ctx, "evolução aprovada: ${proposal.detail}")
                refreshState(ctx)
                "Feito, senhor. Resumo da manhã automático às ${hour}h. " +
                    "Para desligar, diga desliga o resumo da manhã." to null
            }
            proposal.kind == "config:curto" -> {
                prefs(ctx).edit().putString("style", "curto").apply()
                addLearning(ctx, "evolução aprovada: ${proposal.detail}")
                refreshState(ctx)
                "Feito, senhor. Curto e direto daqui pra frente." to null
            }
            else -> {
                addLearning(ctx, "evolução aprovada: ${proposal.detail}")
                addUpgradeProposal(ctx, proposal.detail, "aprovado pelo senhor", "aprovada")
                refreshState(ctx)
                "Guardado, senhor. Diga manda upgrade pra Gi que eu " +
                    "preparo o envio; a Gi coloca na próxima versão." to null
            }
        }
    }

    // ---------- Falas ----------

    fun learnedSpeech(ctx: Context): String {
        if (!enabled(ctx)) {
            return "Evolução desligada, senhor. Não estou aprendendo " +
                "nada novo. Diga liga a evolução para voltar."
        }
        val all = stats(ctx)
        val top = all.entries.sortedByDescending { it.value.count }.take(3)
        val parts = mutableListOf<String>()
        parts.add(
            "Aprendi com ${totalCommands(ctx)} comando(s) seus, senhor."
        )
        if (top.isNotEmpty()) {
            parts.add(
                "O que o senhor mais pede: " + top.joinToString(", ") {
                    "${categoryLabel(it.key)} (${it.value.count})"
                } + "."
            )
            val habit = top.firstOrNull {
                it.value.topHourCount() >= 2
            }
            if (habit != null) {
                parts.add(
                    "${categoryLabel(habit.key)} costuma ser por volta " +
                        "das ${habit.value.topHour()}h."
                )
            }
        }
        val aliasCount = aliases(ctx).size
        if (aliasCount > 0) {
            parts.add("$aliasCount atalho(s) aprendido(s).")
        }
        if (style(ctx) == "curto") parts.add("Respostas curtas, como o senhor prefere.")
        if (style(ctx) == "detalhado") parts.add("Respostas mais completas, como o senhor prefere.")
        preferences(ctx).takeLast(2).forEach { parts.add("Preferência: $it.") }
        if (corrections(ctx) > 0) {
            parts.add("${corrections(ctx)} correção(ões) registrada(s).")
        }
        learnings(ctx).takeLast(2).forEach { parts.add("Último aprendizado: $it.") }
        val waiting = upgradeProposals(ctx)
            .count { it.status == "proposta" || it.status == "aprovada" }
        if (waiting > 0) {
            parts.add("$waiting proposta(s) de upgrade esperando; diga manda upgrade pra Gi.")
        }
        if (totalCommands(ctx) == 0) {
            return "Ainda nada, senhor. Use comigo que eu aprendo seus " +
                "hábitos, atalhos e preferências sozinho."
        }
        return parts.joinToString(" ")
    }

    fun evolveNowSpeech(ctx: Context): String {
        if (!enabled(ctx)) {
            return "Evolução desligada, senhor. Diga liga a evolução " +
                "e eu volto a aprender e a me projetar."
        }
        val proposal = propose(ctx)
        savePendingProposal(ctx, proposal)
        val queued = refreshUpgradeQueue(ctx)
        val learned = learnedCount(ctx)
        return "Revisado, senhor: ${totalCommands(ctx)} comando(s), " +
            "$learned aprendizado(s) registrado(s), " +
            "$queued proposta(s) de upgrade na fila. " + proposal.text
    }

    /** Linha de contexto para o cérebro ajustar a resposta ao hábito. */
    fun contextLine(ctx: Context): String {
        if (!enabled(ctx)) return ""
        val parts = mutableListOf<String>()
        if (style(ctx) == "curto") parts.add("ele prefere resposta curta e direta")
        if (style(ctx) == "detalhado") parts.add("ele prefere resposta mais completa")
        preferences(ctx).takeLast(3).forEach { parts.add("preferência dele: $it") }
        val top = stats(ctx).entries.maxByOrNull { it.value.count }
        if (top != null && top.value.count >= 4) {
            parts.add("ele pede ${categoryLabel(top.key)} com frequência")
        }
        return if (parts.isEmpty()) ""
        else "Autoevolução (aprendido do uso): " + parts.joinToString("; ") + "."
    }

    // ---------- Fila de propostas de upgrade pra Gi (v25) ----------
    // O JARVIS pensa nos upgrades a partir do uso e dos erros,
    // guarda a fila aqui e, quando o Lucas manda ("manda upgrade
    // pra Gi"), prepara o envio pela ponte existente (fila local +
    // compartilhar manual, ou endpoint que ele mesmo aprovou).
    // Sem credencial, sem publicar pedido, nada sai sozinho.
    // Quem implementa é a Gi, nas melhorias que o Lucas autorizou.

    data class UpgradeProposal(
        val id: String,
        val detail: String,
        val reason: String,
        var status: String, // proposta | aprovada | na fila da Gi | enviada pra Gi | respondida
        val createdAt: Long,
        var giRequestId: String = ""
    )

    private fun cleanField(text: String): String =
        text.replace("|", "/").replace("\n", " ").trim().take(160)

    fun upgradeProposals(ctx: Context): MutableList<UpgradeProposal> {
        val raw = prefs(ctx).getString("upgrade_queue", "") ?: ""
        val list = raw.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size < 6) null else UpgradeProposal(
                id = parts[0], status = parts[1],
                createdAt = parts[2].toLongOrNull() ?: 0L,
                giRequestId = parts[3], detail = parts[4], reason = parts[5]
            )
        }.toMutableList()
        // Status acompanha a ponte com a Gi, sem inventar envio.
        val giQueue = GiBridge.queue(ctx).associateBy { it.id }
        var changed = false
        for (proposal in list) {
            val request = giQueue[proposal.giRequestId] ?: continue
            val synced = when (request.status) {
                "pendente" -> "na fila da Gi"
                "enviado" -> "enviada pra Gi"
                "respondido" -> "respondida"
                else -> proposal.status
            }
            if (synced != proposal.status) {
                proposal.status = synced
                changed = true
            }
        }
        if (changed) saveUpgradeProposals(ctx, list)
        return list
    }

    private fun saveUpgradeProposals(ctx: Context, list: List<UpgradeProposal>) {
        prefs(ctx).edit().putString(
            "upgrade_queue",
            list.takeLast(20).joinToString("\n") {
                listOf(
                    it.id, it.status, it.createdAt.toString(),
                    it.giRequestId, cleanField(it.detail), cleanField(it.reason)
                ).joinToString("|")
            }
        ).apply()
    }

    fun addUpgradeProposal(
        ctx: Context, detail: String, reason: String, status: String = "proposta"
    ): UpgradeProposal {
        val list = upgradeProposals(ctx)
        val existing = list.firstOrNull {
            it.detail.equals(detail, ignoreCase = true) && it.status != "respondida"
        }
        if (existing != null) {
            if (status == "aprovada" && existing.status == "proposta") {
                existing.status = "aprovada"
                saveUpgradeProposals(ctx, list)
            }
            return existing
        }
        val proposal = UpgradeProposal(
            id = "up-" + System.currentTimeMillis().toString(36),
            detail = detail, reason = reason, status = status,
            createdAt = System.currentTimeMillis()
        )
        list.add(proposal)
        saveUpgradeProposals(ctx, list)
        addLearning(ctx, "upgrade pensado: $detail")
        return proposal
    }

    /**
     * Pensa nos próximos upgrades a partir do uso e dos erros e
     * guarda os novos na fila (sem repetir os que já estão lá).
     * Devolve quantas propostas estão esperando envio/aprovação.
     */
    fun refreshUpgradeQueue(ctx: Context): Int {
        if (!enabled(ctx)) return 0
        val all = stats(ctx)
        val ideas = mutableListOf<Pair<String, String>>()
        val top = all.entries.maxByOrNull { it.value.count }
        if (top != null && top.value.count >= 5) {
            ideas.add(
                "atalho de uma palavra para ${categoryLabel(top.key)}" to
                    "é o que o senhor mais pede (${top.value.count} vezes)"
            )
        }
        if (corrections(ctx) >= 3) {
            ideas.add(
                "entender melhor quando o senhor corrige um comando" to
                    "${corrections(ctx)} correções registradas"
            )
        }
        val questions = all["perguntas"]?.count ?: 0
        if (questions >= 8) {
            ideas.add(
                "comandos locais novos para as perguntas que mais se repetem" to
                    "$questions perguntas livres; comando local responde na hora"
            )
        }
        if ((all["financas"]?.count ?: 0) >= 4) {
            ideas.add(
                "resumo de finanças falado, com cotação e os dez por cento do Pix" to
                    "finanças aparece com frequência"
            )
        }
        if ((all["artefam"]?.count ?: 0) >= 4) {
            ideas.add(
                "orçamento Artefam ainda mais rápido, lembrando o último cliente" to
                    "Artefam aparece com frequência"
            )
        }
        if ((all["tarefas"]?.count ?: 0) >= 4) {
            ideas.add(
                "revisão das tarefas no fim do dia, falada" to
                    "tarefas e lembretes aparecem com frequência"
            )
        }
        if (ideas.isEmpty() && totalCommands(ctx) >= 10) {
            ideas.add(
                "comando novo baseado no hábito de uso" to
                    "${totalCommands(ctx)} comandos aprendidos"
            )
        }
        ideas.forEach { (detail, reason) -> addUpgradeProposal(ctx, detail, reason) }
        refreshState(ctx)
        return upgradeProposals(ctx)
            .count { it.status == "proposta" || it.status == "aprovada" }
    }

    /**
     * Prepara o envio das propostas pela ponte com a Gi: cada uma
     * entra na fila local da Gi (nada sai do celular aqui) e o
     * status fica registrado. Quem confirma o envio é o Lucas, na
     * tela de compartilhar — ou o endpoint que ele mesmo aprovou.
     * Devolve quantas foram preparadas agora.
     */
    fun queueUpgradesForGi(ctx: Context): Int {
        refreshUpgradeQueue(ctx)
        val list = upgradeProposals(ctx)
        var prepared = 0
        for (proposal in list) {
            if (proposal.status != "proposta" && proposal.status != "aprovada") continue
            val request = GiBridge.add(
                ctx,
                "upgrade JARVIS pensado por ele a partir do uso " +
                    "(Lucas mandou enviar; Gi implementa nas melhorias " +
                    "autorizadas por ele): ${proposal.detail}. " +
                    "Motivo: ${proposal.reason}."
            )
            proposal.giRequestId = request.id
            proposal.status = "na fila da Gi"
            prepared++
        }
        if (prepared > 0) saveUpgradeProposals(ctx, list)
        refreshState(ctx)
        return prepared
    }

    fun upgradeStatusSpeech(ctx: Context): String {
        refreshUpgradeQueue(ctx)
        val list = upgradeProposals(ctx)
        if (list.isEmpty()) {
            return "Nenhuma proposta de upgrade ainda, senhor. " +
                "Use comigo que eu penso nos próximos sozinho."
        }
        val parts = list.takeLast(4).map { "${it.detail}: ${it.status}" }
        return "Upgrades, senhor: " + parts.joinToString("; ") + "."
    }

    fun clearAll(ctx: Context) {
        val wasEnabled = enabled(ctx)
        prefs(ctx).edit().clear().putBoolean("enabled", wasEnabled).apply()
        lastCommand = ""
        refreshState(ctx)
    }

    /** Linha curta e limpa para o painel (sem lista de informação). */
    fun refreshState(ctx: Context) {
        JarvisState.evolutionLine = when {
            !enabled(ctx) -> "Evolução desligada"
            pendingProposal(ctx) != null ->
                "Proposta de evolução esperando seu sim"
            upgradeProposals(ctx).any {
                it.status == "proposta" || it.status == "aprovada"
            } -> "Evolução ligada · upgrade pra mandar pra Gi"
            learnedCount(ctx) > 0 ->
                "Evolução ligada · ${learnedCount(ctx)} aprendizado(s)"
            else -> "Evolução ligada · aprendendo com você"
        }
    }
}
