package pt.tiago.horas

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Alertas da escala: todos os dias às 18h, o serviço do dia seguinte e com quem;
 * e outra vez 1 hora antes de cada serviço. Cada alerta leva a previsão do tempo mais recente.
 * Os colegas juntam-se pelo número do turno (AT3 com PO3, AT2 com PO2, AT1 com PO1).
 * Cada alerta fica até ser apagado à mão.
 */
object Alertas {
    private fun canal(ctx: Context) = Sons.canal(ctx, TipoSom.ESCALA)
    private const val HORA = 18

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    /* ---------- serviços extra (gratificado, tribunal) ---------- */

    /** Serviços a mais num dia, além do turno: ex. Gratificado 9:00–13:00, Tribunal 10:00–12:00. */
    fun extras(ctx: Context, d: LocalDate): List<Triple<String, String, String>> {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return emptyList() }
        val a = o.optJSONArray(d.toString()) ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Triple(it.optString("t"), it.optString("e"), it.optString("s")) } }
    }

    /** Todos os dias com serviços a mais. */
    fun diasComExtras(ctx: Context): List<LocalDate> {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return emptyList() }
        return o.keys().asSequence().toList().mapNotNull { dataOuNull(it) }
    }

    /** Liga, desliga ou muda um serviço a mais. O local e os colegas (da folha dos gratificados) mantêm-se. */
    fun mudarExtra(ctx: Context, d: LocalDate, tipo: String, ligado: Boolean, entrada: String, saida: String,
                   local: String? = null, colegas: List<String>? = null) {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        val a = o.optJSONArray(d.toString()) ?: JSONArray()
        val novo = JSONArray()
        var antigo: JSONObject? = null
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optString("t") == tipo) antigo = it else novo.put(it) }
        if (ligado) novo.put((antigo ?: JSONObject()).put("t", tipo).put("e", entrada).put("s", saida).apply {
            if (local != null) put("l", local)
            if (colegas != null) put("c", JSONArray(colegas))
        })
        if (novo.length() == 0) o.remove(d.toString()) else o.put(d.toString(), novo)
        prefs(ctx).edit().putString("extras", o.toString()).apply()
    }

    /* ---------- texto livre do dia (ex.: "Contactar o senhor Y, gratificado na rua X") ---------- */

    /** Texto escrito no quadro da GNR nesse dia ("" = nenhum). Na versão 1.37 havia um por serviço: aparecem juntos. */
    fun textoGnr(ctx: Context, d: LocalDate): String {
        val o = try { JSONObject(prefs(ctx).getString("textosGnr", "{}") ?: "{}") } catch (e: Exception) { return "" }
        val x = o.optJSONObject(d.toString()) ?: return o.optString(d.toString())
        return x.keys().asSequence().toList().map { x.optString(it) }.filter { it.isNotBlank() }.joinToString("\n")
    }

    fun guardarTextoGnr(ctx: Context, d: LocalDate, texto: String) {
        val o = try { JSONObject(prefs(ctx).getString("textosGnr", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        if (texto.isBlank()) o.remove(d.toString()) else o.put(d.toString(), texto.trim())
        prefs(ctx).edit().putString("textosGnr", o.toString()).apply()
    }

    /** Gratificado feito por troca: número do colega que o devia fazer (null = não é troca). */
    fun trocaGratificado(ctx: Context, d: LocalDate): String? {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return null }
        val a = o.optJSONArray(d.toString()) ?: return null
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { x ->
            if (x.optString("t") == "Gratificado") return x.optString("tr").takeIf { it.isNotBlank() }
        }
        return null
    }

    /** Marca (ou tira, com null) a troca no gratificado desse dia. */
    fun marcarTrocaGratificado(ctx: Context, d: LocalDate, com: String?) {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return }
        val a = o.optJSONArray(d.toString()) ?: return
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { x ->
            if (x.optString("t") == "Gratificado") { if (com == null) x.remove("tr") else x.put("tr", com) }
        }
        prefs(ctx).edit().putString("extras", o.toString()).apply()
    }

    /** Valor (total, em euros) de um serviço a mais desse dia; 0 = sem valor posto. */
    fun valorExtra(ctx: Context, d: LocalDate, tipo: String): Double {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return 0.0 }
        val a = o.optJSONArray(d.toString()) ?: return 0.0
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { x -> if (x.optString("t") == tipo) return x.optDouble("v", 0.0) }
        return 0.0
    }

    fun guardarValorExtra(ctx: Context, d: LocalDate, tipo: String, valor: Double) {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return }
        val a = o.optJSONArray(d.toString()) ?: return
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { x ->
            if (x.optString("t") == tipo) { if (valor > 0) x.put("v", valor) else x.remove("v") }
        }
        prefs(ctx).edit().putString("extras", o.toString()).apply()
    }

    /** Local e números dos colegas de um serviço a mais (vindos da folha dos gratificados). */
    fun detalheExtra(ctx: Context, d: LocalDate, tipo: String): Pair<String, List<String>> {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return "" to emptyList() }
        val a = o.optJSONArray(d.toString()) ?: return "" to emptyList()
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { x ->
            if (x.optString("t") == tipo) return x.optString("l") to (x.optJSONArray("c")?.let { c -> (0 until c.length()).map { c.optString(it) } } ?: emptyList())
        }
        return "" to emptyList()
    }

    /**
     * Número → "Nome número" (ex.: "918" → "Santos 918"): procura nas escalas importadas
     * e, se não estiver lá, nos nomes guardados de escalas antigas e das folhas dos gratificados.
     */
    fun nomeDoNumero(ctx: Context, numero: String): String {
        val n = numero.trim()
        val o = try { JSONObject(prefs(ctx).getString("colegas", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        for (k in o.keys()) {
            val a = o.optJSONArray(k) ?: continue
            for (i in 0 until a.length()) {
                val r = a.optJSONArray(i)?.optString(0) ?: continue
                if (r == n || r.endsWith(" $n")) return r
            }
        }
        val nomes = try { JSONObject(prefs(ctx).getString("nomesMilitares", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        nomes.optString(n).takeIf { it.isNotBlank() }?.let { return "$it $n" }
        return n
    }

    /** Guarda nomes de militares (número → nome) para sempre, para aparecerem com nome mesmo fora da escala do mês. */
    fun guardarNomes(ctx: Context, m: Map<String, String>) {
        if (m.isEmpty()) return
        val o = try { JSONObject(prefs(ctx).getString("nomesMilitares", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        m.forEach { (num, nome) -> if (num.isNotBlank() && nome.isNotBlank()) o.put(num.trim(), nome.trim()) }
        prefs(ctx).edit().putString("nomesMilitares", o.toString()).apply()
    }

    /* ---------- colegas ---------- */

    fun guardarColegas(ctx: Context, m: YearMonth, todos: Map<LocalDate, List<Pair<String, String>>>) {
        val o = try { JSONObject(prefs(ctx).getString("colegas", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        // Tira o mês antigo e os meses com mais de um ano.
        val limite = LocalDate.now().minusYears(1)
        o.keys().asSequence().toList().forEach { k ->
            val d = dataOuNull(k)
            if (d == null || YearMonth.from(d) == m || d.isBefore(limite)) o.remove(k)
        }
        todos.forEach { (d, lista) ->
            val a = JSONArray()
            lista.forEach { (nome, cod) -> a.put(JSONArray().put(nome).put(cod)) }
            o.put(d.toString(), a)
        }
        prefs(ctx).edit().putString("colegas", o.toString()).apply()
        // "Santos 918" → 918 = Santos (fica guardado mesmo depois de o mês sair).
        guardarNomes(ctx, todos.values.flatten().mapNotNull { (nome, _) ->
            Regex("""^(.*\S)\s+(\d{2,4})$""").find(nome.trim())?.let { it.groupValues[2] to it.groupValues[1] }
        }.toMap())
    }

    /** Como está no PDF (sem trocas). */
    fun todosDoPdf(ctx: Context, d: LocalDate): List<Pair<String, String>> {
        val o = try { JSONObject(prefs(ctx).getString("colegas", "{}") ?: "{}") } catch (e: Exception) { return emptyList() }
        val a = o.optJSONArray(d.toString()) ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { it.optString(0) to it.optString(1) } }
    }

    /** O meu código nesse dia segundo o PDF (antes de qualquer troca). */
    fun meuCodigoPdf(ctx: Context, d: LocalDate, meuNumero: String): String? =
        todosDoPdf(ctx, d).firstOrNull { it.first.endsWith(" ${meuNumero.trim()}") || it.first == meuNumero.trim() }?.second

    /* ---------- trocas de serviço com colegas ---------- */

    private fun lerTrocas(ctx: Context): JSONObject =
        try { JSONObject(prefs(ctx).getString("trocas", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    /** Troca nesse dia: o colega fica com o meu código do PDF. */
    fun registarTroca(ctx: Context, d: LocalDate, colega: String, codigoDele: String) {
        val o = lerTrocas(ctx).put(d.toString(), JSONObject().put("com", colega).put("codigo", codigoDele))
        prefs(ctx).edit().putString("trocas", o.toString()).apply()
    }

    fun tirarTroca(ctx: Context, d: LocalDate) {
        val o = lerTrocas(ctx); o.remove(d.toString())
        prefs(ctx).edit().putString("trocas", o.toString()).apply()
    }

    /** Com quem troquei nesse dia (null = sem troca). */
    fun trocaDoDia(ctx: Context, d: LocalDate): String? = lerTrocas(ctx).optJSONObject(d.toString())?.optString("com")?.takeIf { it.isNotBlank() }

    /** O serviço de todos nesse dia, já com a troca feita (o colega fica com o meu código do PDF). */
    private fun todosDoDia(ctx: Context, d: LocalDate): List<Pair<String, String>> {
        val l = todosDoPdf(ctx, d)
        val t = lerTrocas(ctx).optJSONObject(d.toString()) ?: return l
        val com = t.optString("com"); val cod = t.optString("codigo")
        return l.map { if (it.first == com && cod.isNotBlank()) it.first to cod else it }
    }

    private fun numeroTurno(cod: String) = Regex("""(?:PO|AT)([123])""").find(Codigos.slot(cod))?.groupValues?.get(1)

    /** Ex.: "AT3: Santos 918 · PO3: Gonçalves 986". null se não houver escala com colegas para esse dia. */
    fun colegasTxt(ctx: Context, d: LocalDate, meuNumero: String, meu: DiaEscala?): String? {
        if (meu == null || meu.codigo == FERIAS || meu.codigo == FOLGA_EXTRA) return null
        val outros = todosDoDia(ctx, d).filter { !it.first.endsWith(" ${meuNumero.trim()}") && it.first != meuNumero.trim() }
        if (outros.isEmpty()) return null
        val n = numeroTurno(meu.codigo)
        val mesmos = if (n != null) outros.filter { numeroTurno(it.second) == n } else outros.filter { it.second == meu.codigo }
        if (mesmos.isEmpty()) return "Ninguém mais neste turno"
        return mesmos.groupBy { it.second }.toSortedMap()
            .map { (cod, l) -> "$cod: " + juntar(l.map { it.first }) }.joinToString(" · ")
    }

    /**
     * Uma linha por pessoa, para o quadro da GNR, a começar por mim ("eu").
     * Ex.: ["AT3: eu", "PO3: Soares 530", "PO3: Santos 918"]. null se não houver escala com colegas.
     */
    fun colegasLinhas(ctx: Context, d: LocalDate, meuNumero: String, meu: DiaEscala?): List<String>? =
        linhasDe(todosDoDia(ctx, d), meuNumero, meu)

    /** Para ver antes de guardar: como ficaria com este turno e esta troca (trocaCom = colega que fica com o meu turno do PDF). */
    fun colegasLinhasPrevia(ctx: Context, d: LocalDate, meuNumero: String, meu: DiaEscala?, trocaCom: String?): List<String>? {
        val pdf = todosDoPdf(ctx, d)
        val meuPdf = meuCodigoPdf(ctx, d, meuNumero)
        val todos = if (trocaCom != null && meuPdf != null) pdf.map { if (it.first == trocaCom) it.first to meuPdf else it } else pdf
        return linhasDe(todos, meuNumero, meu)
    }

    private fun linhasDe(todos: List<Pair<String, String>>, meuNumero: String, meu: DiaEscala?): List<String>? {
        if (meu == null || meu.codigo == FERIAS || meu.codigo == FOLGA_EXTRA) return null
        val outros = todos.filter { !it.first.endsWith(" ${meuNumero.trim()}") && it.first != meuNumero.trim() }
        if (outros.isEmpty()) return null
        val n = numeroTurno(meu.codigo)
        val mesmos = if (n != null) outros.filter { numeroTurno(it.second) == n } else outros.filter { it.second == meu.codigo }
        // Uma linha por pessoa: eu primeiro, depois os do meu código, depois os outros.
        val ordem = mesmos.sortedWith(compareBy({ it.second != meu.codigo }, { it.second }))
        return listOf("${meu.codigo}: eu") + ordem.map { "${it.second}: ${it.first}" }
    }

    private fun juntar(l: List<String>) = if (l.size <= 1) l.joinToString() else l.dropLast(1).joinToString(", ") + " e " + l.last()

    /* ---------- texto do alerta ---------- */

    fun lerTurno(ctx: Context, d: LocalDate): DiaEscala? {
        val o = try { JSONObject(prefs(ctx).getString("turnos", "{}") ?: "{}") } catch (e: Exception) { return null }
        val t = o.optJSONObject(d.toString()) ?: return null
        return DiaEscala(d, t.optString("c"), t.optString("e"), t.optString("s"))
    }

    /** "16:00" → "16h", "07:30" → "7h30"; à saída, "00:00" → "24h". */
    private fun h(x: String, saida: Boolean = false): String {
        val hh = x.substringBefore(":").toIntOrNull() ?: return x
        val mm = x.substringAfter(":", "00")
        val horas = if (saida && hh == 0 && mm == "00") 24 else hh
        return "${horas}h" + if (mm == "00") "" else mm
    }

    /** "Amanhã, quarta-feira 16/12/2026" (ou "Hoje, …"). */
    fun tituloDia(d: LocalDate): String {
        val semana = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.forLanguageTag("pt-PT"))
        val data = "%02d/%02d/%d".format(d.dayOfMonth, d.monthValue, d.year)
        val hoje = LocalDate.now()
        return when (d) {
            hoje.plusDays(1) -> "Amanhã, $semana $data"
            hoje -> "Hoje, $semana $data"
            else -> semana.replaceFirstChar { it.uppercase() } + " $data"
        }
    }

    private fun agrupar(l: List<Pair<String, String>>) =
        l.groupBy { it.second }.toSortedMap().map { (cod, g) -> "$cod: " + juntar(g.map { it.first }) }.joinToString(" · ")

    /**
     * (título, texto) do alerta para o dia d; null se não houver nada a dizer.
     * 1.ª linha (título): "Amanhã, quarta-feira 16/12/2026"
     * 2.ª linha: o AT  (ex.: "AT3 das 16h às 24h", ou "AT3: Gonçalves 986" se eu for o PO)
     * 3.ª linha: o PO  (ex.: "Com: PO3: Soares 530 e Santos 918", ou "PO3 das 16h às 24h" se eu for o PO)
     */
    fun texto(ctx: Context, d: LocalDate): Pair<String, String>? {
        Codigos.carregar(ctx)
        val p = prefs(ctx)
        val numero = p.getString("numeroEscala", NUMERO_PADRAO) ?: NUMERO_PADRAO
        val t = lerTurno(ctx, d)
        val folgaSeq = t == null && Folgas.eFolga(d, Folgas.ler(p.getString("segundasFolga", null)))
        val ex = extras(ctx, d)
        val nota = textoGnr(ctx, d)
        if (t == null && !folgaSeq && ex.isEmpty() && nota.isBlank()) return null
        val linhas = mutableListOf<String>()
        val horas = if (t?.trabalha == true) " das ${h(t.entrada)} às ${h(t.saida, saida = true)}" else ""
        val n = t?.let { numeroTurno(it.codigo) }
        val cod = t?.codigo?.uppercase()?.replace(" ", "") ?: ""
        when {
            t != null && t.trabalha && n != null -> {
                val outros = todosDoDia(ctx, d).filter { !it.first.endsWith(" ${numero.trim()}") && it.first != numero.trim() }
                    .filter { numeroTurno(it.second) == n }
                val ats = outros.filter { Codigos.slot(it.second).startsWith("AT") }
                val pos = outros.filter { Codigos.slot(it.second).startsWith("PO") }
                if (Codigos.slot(cod).startsWith("AT")) {
                    linhas += "${t.codigo}$horas" + if (ats.isNotEmpty()) " (também ${agrupar(ats)})" else ""
                    linhas += if (pos.isNotEmpty()) "Com: ${agrupar(pos)}" else if (outros.isEmpty() && todosDoDia(ctx, d).isEmpty())
                        "Sem colegas na escala (importa o PDF do mês para os ver)." else "Sem PO neste turno"
                } else {
                    linhas += if (ats.isNotEmpty()) "${agrupar(ats)}$horas" else "Sem AT neste turno"
                    linhas += "${t.codigo}$horas (eu)" + if (pos.isNotEmpty()) ", com ${agrupar(pos)}" else ""
                }
            }
            t != null && t.trabalha -> {
                linhas += "${t.codigo}$horas"
                colegasTxt(ctx, d, numero, t)?.let { linhas += "Com: $it" }
            }
            t != null -> {
                linhas += when {
                    t.eFerias -> "Férias"
                    t.codigo == FOLGA_EXTRA -> "Folga extra"
                    else -> "Folga (${t.codigo})"
                }
                colegasTxt(ctx, d, numero, t)?.let { linhas += "Também de folga: $it" } ?: run { if (ex.isEmpty()) linhas += "Bom descanso." }
            }
            folgaSeq -> { linhas += "Folga"; if (ex.isEmpty()) linhas += "Bom descanso." }
        }
        ex.forEach { (tipo, e, s) ->
            val (local, cols) = detalheExtra(ctx, d, tipo)
            linhas += "+ $tipo" + (if (e.isNotBlank() && s.isNotBlank()) " das ${h(e)} às ${h(s, saida = true)}" else "") +
                (if (local.isNotBlank()) " em $local" else "") +
                (cols.filter { it != numero }.takeIf { it.isNotEmpty() }?.let { c -> " (com " + juntar(c.map { nomeDoNumero(ctx, it) }) + ")" } ?: "") +
                (if (tipo == "Gratificado") trocaGratificado(ctx, d)?.let { " ⇄ troca com ${nomeDoNumero(ctx, it)}" } ?: "" else "")
        }
        if (nota.isNotBlank()) linhas += "📝 $nota"
        trocaDoDia(ctx, d)?.let { com -> linhas += "🔁 Troca com $com" }
        return tituloDia(d) to linhas.joinToString("\n")
    }

    /* ---------- notificação ---------- */

    private fun criarCanal(ctx: Context) = Sons.criarCanal(ctx, TipoSom.ESCALA)

    /**
     * Mostra o alerta do dia d (o serviço de d). Sai todos os dias, mesmo sem serviço marcado.
     * aviso: título do alerta de 1 hora antes do serviço (ex.: "⏰ Daqui a 1 hora: Turno 3 (AT3) às 16h").
     */
    fun mostrar(ctx: Context, d: LocalDate, aviso: String? = null): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val (dia, linhas) = texto(ctx, d) ?: (tituloDia(d) to "Sem serviço marcado na app.")
        val titulo = aviso ?: dia
        val corpo = if (aviso != null) "$dia\n$linhas" else linhas
        criarCanal(ctx)
        // Ao tocar: abre a app nesse dia, já com a previsão do tempo em ecrã inteiro.
        val abrir = PendingIntent.getActivity(ctx, 7_000_000 + d.toEpochDay().toInt(),
            Intent(ctx, MainActivity::class.java).putExtra("previsao", d.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val id = d.toEpochDay().toInt()
        // O alerta do dia anterior já não interessa (se o serviço desse dia já acabou): sai, com a previsão desse dia.
        val ontem = d.minusDays(1)
        if (Previsao.fimDoDia(ctx, ontem)?.isAfter(LocalDateTime.now()) != true) { Avisos.tirar(ctx, id - 1); Avisos.tirar(ctx, id - 1 + 500_000) }
        // A previsão só pedida antes (sem internet) deixa de interessar: vem uma nova, junta a este alerta.
        Avisos.tirar(ctx, id + 500_000)
        val b = NotificationCompat.Builder(ctx, canal(ctx))
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(titulo)
            .setContentText(corpo.lines().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(corpo))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(abrir)
        // Fica na barra e no ecrã bloqueado até carregar em "Entendi".
        val n = Avisos.fixa(b, ctx, id, android.R.drawable.ic_menu_my_calendar).build()
        val ok = try { NotificationManagerCompat.from(ctx).notify(id, n); true } catch (e: SecurityException) { false }
        if (ok) Previsao.alertaMostrado(ctx, d, titulo, corpo)
        // Previsão do tempo pedida agora (a mais recente); vem quando houver internet (logo, se já houver).
        Previsao.pedir(ctx, d)
        return ok
    }

    /* ---------- agendamento ---------- */

    const val ANTES = "pt.tiago.horas.ANTES_DO_SERVICO"
    const val FOLGA = "pt.tiago.horas.TEMPO_FOLGA"
    const val LIMPAR = "pt.tiago.horas.LIMPAR_EVENTOS"
    /** Hora do alerta do tempo nos dias sem serviço (folgas). */
    const val HORA_FOLGA = 8

    private fun alarme(ctx: Context, ms: Long, pi: PendingIntent) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        }
    }

    /** Marca o alerta de 1 hora antes do próximo serviço (turno, gratificado ou tribunal). */
    private fun agendarAntes(ctx: Context) {
        val agora = LocalDateTime.now()
        val hoje = agora.toLocalDate()
        val prox = (0..2).flatMap { i -> val d = hoje.plusDays(i.toLong()); Previsao.servicos(ctx, d).map { d to it } }
            .filter { it.second.inicio.minusHours(1).isAfter(agora) }
            .minByOrNull { it.second.inicio }
        val am = ctx.getSystemService(AlarmManager::class.java)
        val base = Intent(ctx, AlertaReceiver::class.java).setAction(ANTES)
        if (prox == null) {
            PendingIntent.getBroadcast(ctx, 2, base, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it) }
            return
        }
        val (d, s) = prox
        val pi = PendingIntent.getBroadcast(ctx, 2,
            base.putExtra("dia", d.toString()).putExtra("inicio", s.inicio.toString()).putExtra("nome", s.nome),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        alarme(ctx, s.inicio.minusHours(1).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pi)
    }

    /** Nos dias sem serviço (folgas): alerta com a previsão do tempo às 8h desse dia. */
    private fun agendarFolga(ctx: Context) {
        val agora = LocalDateTime.now()
        val prox = (0..15).map { agora.toLocalDate().plusDays(it.toLong()) }
            .firstOrNull { d -> d.atTime(HORA_FOLGA, 0).isAfter(agora) && Previsao.servicos(ctx, d).isEmpty() }
        val am = ctx.getSystemService(AlarmManager::class.java)
        val base = Intent(ctx, AlertaReceiver::class.java).setAction(FOLGA)
        if (prox == null) {
            PendingIntent.getBroadcast(ctx, 3, base, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it) }
            return
        }
        val pi = PendingIntent.getBroadcast(ctx, 3, base.putExtra("dia", prox.toString()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        alarme(ctx, prox.atTime(HORA_FOLGA, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pi)
    }

    /** Marca o próximo alerta das 18h (hoje, se ainda não passou; senão amanhã), o de 1 hora antes do próximo serviço
     *  e o do tempo na manhã da próxima folga. */
    fun agendar(ctx: Context) {
        try { AlarmesTurno.agendar(ctx) } catch (_: Exception) {}
        agendarAntes(ctx)
        agendarFolga(ctx)
        // Logo a seguir à meia-noite: apaga os eventos de ontem marcados para apagar sozinhos.
        val meia = LocalDate.now().plusDays(1).atTime(0, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        alarme(ctx, meia, PendingIntent.getBroadcast(ctx, 4, Intent(ctx, AlertaReceiver::class.java).setAction(LIMPAR),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        val agora = LocalDateTime.now()
        var quando = agora.toLocalDate().atTime(LocalTime.of(HORA, 0))
        if (!quando.isAfter(agora)) quando = quando.plusDays(1)
        val ms = quando.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val pi = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, AlertaReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        alarme(ctx, ms, pi)
    }
}

/**
 * Às 18h: mostra o serviço de amanhã (todos os dias) com a previsão do tempo.
 * 1 hora antes de cada serviço: mostra outra vez o serviço, com a previsão desse momento.
 * Depois marca os alertas seguintes. Também volta a marcar depois de reiniciar o telemóvel.
 */
class AlertaReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        try {
            if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) NovaVersao.atualizada(ctx)
            NovaVersao.agendar(ctx)
        } catch (_: Exception) {}
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> { try { Calendario.limparPassados(ctx) } catch (_: Exception) {} }
            Alertas.LIMPAR -> { try { Calendario.limparPassados(ctx) } catch (_: Exception) {} }
            Alertas.ANTES -> {
                val d = intent.getStringExtra("dia")?.let { dataOuNull(it) }
                val ini = try { LocalDateTime.parse(intent.getStringExtra("inicio")) } catch (e: Exception) { null }
                // Só se o serviço ainda existir à mesma hora (pode ter mudado entretanto).
                val s = if (d != null && ini != null) Previsao.servicos(ctx, d).firstOrNull { it.inicio == ini } else null
                if (d != null && s != null) Alertas.mostrar(ctx, d, "⏰ Daqui a 1 hora: ${s.nome} às ${Previsao.hh(s.inicio)}")
            }
            Alertas.FOLGA -> {
                val d = intent.getStringExtra("dia")?.let { dataOuNull(it) }
                // Só se o dia continuar sem serviço (pode ter sido marcado entretanto).
                if (d != null && Previsao.servicos(ctx, d).isEmpty()) Alertas.mostrar(ctx, d, "🌤️ Folga: previsão do tempo para hoje")
            }
            // O alerta sai sempre, mesmo sem internet; a previsão vem quando houver internet.
            else -> Alertas.mostrar(ctx, LocalDate.now().plusDays(1))
        }
        Alertas.agendar(ctx)
    }
}
