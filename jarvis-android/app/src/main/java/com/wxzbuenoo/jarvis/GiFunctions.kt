package com.wxzbuenoo.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Funções estilo Gi (v8) — só somando, sem mudar nada do que já existia.
 *
 * Central de tarefas, registro de investimento (Pix/aportes, só registro,
 * nunca movimenta dinheiro) e prática de pontuação. Tudo guardado no
 * aparelho, nas mesmas SharedPreferences do resto do JARVIS.
 */
object GiFunctions {

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)

    // ---------- Tarefas / compromissos ----------

    data class Task(
        val id: String,
        val text: String,
        val createdAt: Long,
        var dueAt: Long = 0L, // 0 = sem hora marcada
        var done: Boolean = false
    )

    fun tasks(ctx: Context): MutableList<Task> {
        val raw = prefs(ctx).getString("gi_tasks", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Task(
                    id = o.optString("id"),
                    text = o.optString("text"),
                    createdAt = o.optLong("createdAt"),
                    dueAt = o.optLong("dueAt"),
                    done = o.optBoolean("done")
                )
            }.filter { it.text.isNotBlank() }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun saveTasks(ctx: Context, list: List<Task>) {
        val arr = JSONArray()
        list.takeLast(60).forEach { t ->
            arr.put(
                JSONObject()
                    .put("id", t.id).put("text", t.text)
                    .put("createdAt", t.createdAt).put("dueAt", t.dueAt)
                    .put("done", t.done)
            )
        }
        prefs(ctx).edit().putString("gi_tasks", arr.toString()).apply()
    }

    fun addTask(ctx: Context, text: String, dueAt: Long = 0L): Task {
        val task = Task(
            id = "t-" + System.currentTimeMillis().toString(36),
            text = text.trim(),
            createdAt = System.currentTimeMillis(),
            dueAt = dueAt
        )
        val list = tasks(ctx); list.add(task); saveTasks(ctx, list)
        return task
    }

    fun openTasks(ctx: Context): List<Task> =
        tasks(ctx).filter { !it.done }
            .sortedWith(compareBy({ if (it.dueAt == 0L) Long.MAX_VALUE else it.dueAt }, { it.createdAt }))

    /** Tarefas abertas de hoje (com hora hoje ou sem hora). */
    fun todayTasks(ctx: Context): List<Task> {
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_YEAR) to cal.get(Calendar.YEAR)
        return openTasks(ctx).filter { t ->
            if (t.dueAt == 0L) true else {
                val c = Calendar.getInstance().apply { timeInMillis = t.dueAt }
                (c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)) == today ||
                    t.dueAt < System.currentTimeMillis()
            }
        }
    }

    /** Conclui a tarefa aberta que contém o termo (ou a primeira, se vazio). */
    fun completeTask(ctx: Context, term: String): Task? {
        val list = tasks(ctx)
        val target = if (term.isBlank()) list.firstOrNull { !it.done }
        else list.firstOrNull { !it.done && it.text.lowercase().contains(term.lowercase()) }
        target?.let { it.done = true; saveTasks(ctx, list) }
        return target
    }

    fun clearDoneTasks(ctx: Context): Int {
        val list = tasks(ctx); val before = list.size
        list.removeAll { it.done }; saveTasks(ctx, list)
        return before - list.size
    }

    fun dueText(task: Task): String =
        if (task.dueAt == 0L) ""
        else " às " + SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date(task.dueAt))

    /**
     * Extrai "às 18h", "as 18:30", "18 horas" do comando normalizado.
     * Devolve (texto sem a hora, horário de hoje em ms ou 0).
     */
    fun extractDue(command: String): Pair<String, Long> {
        val m = Regex("""\b(?:as|a|para as|pra as)?\s*(\d{1,2})(?:[:h](\d{2}))?\s*(?:h|horas|hora)?\b""")
            .findAll(command).lastOrNull {
                val h = it.groupValues[1].toIntOrNull() ?: -1
                h in 0..23 && (it.value.contains("h") || it.value.contains(":") ||
                    it.value.trimStart().startsWith("as ") || it.value.contains("hora"))
            } ?: return command to 0L
        val hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis < System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        val text = command.removeRange(m.range).replace(Regex("\\s+"), " ").trim()
            .removeSuffix(" as").removeSuffix(" a").trim()
        return text to cal.timeInMillis
    }

    // ---------- Investimento (só registro) ----------

    data class MoneyEntry(
        val id: String,
        val kind: String, // pix | aporte
        val amount: Double,
        val at: Long,
        val note: String = ""
    ) {
        /** 10% do Pix para a LIG Liquidez (regra do Lucas). */
        val tenPercent: Double get() = if (kind == "pix") amount * 0.10 else 0.0
    }

    fun money(ctx: Context): MutableList<MoneyEntry> {
        val raw = prefs(ctx).getString("gi_money", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                MoneyEntry(
                    id = o.optString("id"), kind = o.optString("kind", "pix"),
                    amount = o.optDouble("amount"), at = o.optLong("at"),
                    note = o.optString("note")
                )
            }.filter { it.amount > 0 }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun addMoney(ctx: Context, kind: String, amount: Double, note: String = ""): MoneyEntry {
        val entry = MoneyEntry(
            id = "m-" + System.currentTimeMillis().toString(36),
            kind = kind, amount = amount, at = System.currentTimeMillis(), note = note.trim()
        )
        val list = money(ctx); list.add(entry)
        val arr = JSONArray()
        list.takeLast(120).forEach { e ->
            arr.put(
                JSONObject().put("id", e.id).put("kind", e.kind)
                    .put("amount", e.amount).put("at", e.at).put("note", e.note)
            )
        }
        prefs(ctx).edit().putString("gi_money", arr.toString()).apply()
        return entry
    }

    private fun thisMonth(entries: List<MoneyEntry>): List<MoneyEntry> {
        val cal = Calendar.getInstance()
        val month = cal.get(Calendar.MONTH) to cal.get(Calendar.YEAR)
        return entries.filter {
            val c = Calendar.getInstance().apply { timeInMillis = it.at }
            (c.get(Calendar.MONTH) to c.get(Calendar.YEAR)) == month
        }
    }

    /** Totais do mês: Pix recebidos, 10% para a LIG, aportes registrados. */
    fun monthTotals(ctx: Context): Triple<Double, Double, Double> {
        val month = thisMonth(money(ctx))
        val pix = month.filter { it.kind == "pix" }.sumOf { it.amount }
        val ten = month.filter { it.kind == "pix" }.sumOf { it.tenPercent }
        val aportes = month.filter { it.kind == "aporte" }.sumOf { it.amount }
        return Triple(pix, ten, aportes)
    }

    fun moneyText(value: Double): String =
        "R$ " + String.format(Locale("pt", "BR"), "%.2f", value)

    // ---------- Prática de pontuação ----------

    data class Exercise(val spoken: String, val correct: String, val hint: String)

    // Foco do Lucas: dois-pontos antes de lista, vírgula desnecessária,
    // ponto final (e vírgulas da lista).
    val exercises = listOf(
        Exercise(
            "pra hoje só faltam três coisas postar o vídeo tomar banho e sair",
            "Pra hoje só faltam três coisas: postar o vídeo, tomar banho e sair.",
            "dois-pontos antes da lista, vírgula entre os itens e ponto final"
        ),
        Exercise(
            "parabéns pelo móvel que você entregou hoje o cliente ficou muito feliz",
            "Parabéns pelo móvel que você entregou hoje. O cliente ficou muito feliz.",
            "nada de vírgula depois de parabéns, e ponto final"
        ),
        Exercise(
            "depois do almoço vou descansar um pouco ou adiantar o trabalho",
            "Depois do almoço vou descansar um pouco ou adiantar o trabalho.",
            "sem vírgula antes do ou, porque é você quem escolhe"
        ),
        Exercise(
            "pra montar o guarda-roupa ainda faltam três peças a lateral o fundo e as portas",
            "Pra montar o guarda-roupa ainda faltam três peças: a lateral, o fundo e as portas.",
            "dois-pontos antes da lista e vírgula entre os itens"
        ),
        Exercise(
            "hoje eu vou escolher entre jogar bola ou ficar em casa estudando",
            "Hoje eu vou escolher entre jogar bola ou ficar em casa estudando.",
            "sem vírgula antes do ou e ponto final"
        ),
        Exercise(
            "pra gravar o vídeo só faltam três coisas luz boa celular carregado e o produto na mão",
            "Pra gravar o vídeo só faltam três coisas: luz boa, celular carregado e o produto na mão.",
            "dois-pontos, vírgula da lista e ponto final"
        ),
        Exercise(
            "parabéns pelo seu aniversário te desejo muita saúde e felicidade",
            "Parabéns pelo seu aniversário. Te desejo muita saúde e felicidade.",
            "sem vírgula depois de parabéns"
        ),
        Exercise(
            "pra marmita de amanhã só faltam três coisas arroz frango e salada",
            "Pra marmita de amanhã só faltam três coisas: arroz, frango e salada.",
            "dois-pontos antes da lista"
        )
    )

    fun currentExerciseIndex(ctx: Context): Int =
        prefs(ctx).getInt("gi_punct_index", 0).mod(exercises.size)

    fun nextExercise(ctx: Context): Exercise {
        val idx = currentExerciseIndex(ctx)
        prefs(ctx).edit().putInt("gi_punct_index", idx + 1).apply()
        return exercises[idx]
    }

    fun pendingExercise(ctx: Context): Exercise? {
        val idx = prefs(ctx).getInt("gi_punct_pending", -1)
        return if (idx in exercises.indices) exercises[idx] else null
    }

    fun setPendingExercise(ctx: Context, exercise: Exercise?) {
        prefs(ctx).edit()
            .putInt("gi_punct_pending", exercise?.let { exercises.indexOf(it) } ?: -1)
            .apply()
    }

    private fun stripPunctuation(text: String): String =
        text.lowercase(Locale("pt", "BR"))
            .replace(Regex("[^a-zà-ÿ0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    /**
     * Corrige a resposta falada. Como a resposta vem por voz, o reconhecedor
     * pode ou não escrever a pontuação; a correção confere o que dá:
     * palavras certas, dois-pontos/vírgulas/ponto quando vieram escritos.
     * Devolve texto curto para falar.
     */
    fun correctAnswer(exercise: Exercise, answerRaw: String): String {
        val answer = answerRaw.trim()
        val wordsOk = stripPunctuation(answer) == stripPunctuation(exercise.correct)
        val hasFinalPeriod = answer.endsWith(".")
        val needsColon = exercise.correct.contains(":")
        val hasColon = answer.contains(":")
        val correctCommas = exercise.correct.count { it == ',' }
        val answerCommas = answer.count { it == ',' }
        return when {
            wordsOk && hasFinalPeriod && (!needsColon || hasColon) &&
                answerCommas >= correctCommas ->
                "Perfeito, senhor. ${exercise.correct}"
            !wordsOk ->
                "Quase, senhor. O certo é: ${exercise.correct} Lembre: ${exercise.hint}."
            needsColon && !hasColon ->
                "Faltou o dois-pontos antes da lista, senhor. O certo é: ${exercise.correct}"
            !hasFinalPeriod ->
                "Faltou o ponto final, senhor. O certo é: ${exercise.correct}"
            answerCommas < correctCommas ->
                "Faltou vírgula na lista, senhor. O certo é: ${exercise.correct}"
            else -> "Quase, senhor. O certo é: ${exercise.correct} Lembre: ${exercise.hint}."
        }
    }
}
