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
 * Alertas da escala: às 18h da véspera, diz o serviço do dia seguinte e com quem.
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

    /** Local e números dos colegas de um serviço a mais (vindos da folha dos gratificados). */
    fun detalheExtra(ctx: Context, d: LocalDate, tipo: String): Pair<String, List<String>> {
        val o = try { JSONObject(prefs(ctx).getString("extras", "{}") ?: "{}") } catch (e: Exception) { return "" to emptyList() }
        val a = o.optJSONArray(d.toString()) ?: return "" to emptyList()
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { x ->
            if (x.optString("t") == tipo) return x.optString("l") to (x.optJSONArray("c")?.let { c -> (0 until c.length()).map { c.optString(it) } } ?: emptyList())
        }
        return "" to emptyList()
    }

    /** Número → "Nome número", a partir das escalas importadas (ex.: "123" → "Silva 123"). */
    fun nomeDoNumero(ctx: Context, numero: String): String {
        val o = try { JSONObject(prefs(ctx).getString("colegas", "{}") ?: "{}") } catch (e: Exception) { return numero }
        for (k in o.keys()) {
            val a = o.optJSONArray(k) ?: continue
            for (i in 0 until a.length()) {
                val r = a.optJSONArray(i)?.optString(0) ?: continue
                if (r == numero || r.endsWith(" $numero")) return r
            }
        }
        return numero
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

    private fun numeroTurno(cod: String) = Regex("""(?:PO|AT)([123])""").find(cod.uppercase().replace(" ", ""))?.groupValues?.get(1)

    /** Ex.: "AT3: Silva 123 · PO3: Costa 456". null se não houver escala com colegas para esse dia. */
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
     * Ex.: ["AT3: eu", "PO3: Costa 456", "PO3: Silva 123"]. null se não houver escala com colegas.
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

    private fun lerTurno(ctx: Context, d: LocalDate): DiaEscala? {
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

    /** (título, texto) do alerta para o dia d; null se não houver nada a dizer. */
    fun texto(ctx: Context, d: LocalDate): Pair<String, String>? {
        val p = prefs(ctx)
        val numero = p.getString("numeroEscala", NUMERO_PADRAO) ?: NUMERO_PADRAO
        val t = lerTurno(ctx, d)
        val folgaSeq = t == null && Folgas.eFolga(d, Folgas.ler(p.getString("segundasFolga", null)))
        val semana = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.forLanguageTag("pt-PT"))
        val quando = "Amanhã, $semana ${"%02d/%02d".format(d.dayOfMonth, d.monthValue)}"
        val o_que = when {
            t == null -> if (folgaSeq) "folga" else if (extras(ctx, d).isEmpty()) return null else ""
            t.trabalha -> "${t.codigo} das ${h(t.entrada)} às ${h(t.saida, saida = true)}"
            t.eFerias -> "férias"
            t.codigo == FOLGA_EXTRA -> "folga extra"
            else -> "folga (${t.codigo})"
        }
        val ex = extras(ctx, d)
        val col = colegasTxt(ctx, d, numero, t)
        val extraTxt = ex.joinToString("") { (tipo, e, s) ->
            val (local, cols) = detalheExtra(ctx, d, tipo)
            " + $tipo" + (if (e.isNotBlank() && s.isNotBlank()) " das ${h(e)} às ${h(s, saida = true)}" else "") +
                (if (local.isNotBlank()) " em $local" else "") +
                (cols.filter { it != numero }.takeIf { it.isNotEmpty() }?.let { c -> " (com " + juntar(c.map { nomeDoNumero(ctx, it) }) + ")" } ?: "")
        }
        val o_que2 = if (t == null && !folgaSeq && ex.isNotEmpty()) extraTxt.removePrefix(" + ") else o_que + extraTxt
        val corpo = when {
            col == null -> if (t?.trabalha == true) "Sem colegas na escala (importa o PDF do mês para os ver)." else "Bom descanso."
            t?.trabalha == true -> "Com: $col"
            else -> "Também de folga: $col"
        }
        return "$quando: $o_que2" to corpo
    }

    /* ---------- notificação ---------- */

    private fun criarCanal(ctx: Context) = Sons.criarCanal(ctx, TipoSom.ESCALA)

    /** Mostra o alerta do dia d (o serviço de d). */
    fun mostrar(ctx: Context, d: LocalDate): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val (titulo, corpo) = texto(ctx, d) ?: return false
        criarCanal(ctx)
        val abrir = PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, canal(ctx))
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(titulo)
            .setContentText(corpo)
            .setStyle(NotificationCompat.BigTextStyle().bigText(corpo))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(abrir)
            // Fica no telemóvel até o Tiago a apagar (deslizar para o lado).
            .setAutoCancel(false)
            .build()
        return try { NotificationManagerCompat.from(ctx).notify(d.toEpochDay().toInt(), n); true } catch (e: SecurityException) { false }
    }

    /* ---------- agendamento ---------- */

    /** Marca o próximo alerta para as 18h (hoje, se ainda não passou; senão amanhã). */
    fun agendar(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val agora = LocalDateTime.now()
        var quando = agora.toLocalDate().atTime(LocalTime.of(HORA, 0))
        if (!quando.isAfter(agora)) quando = quando.plusDays(1)
        val ms = quando.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val pi = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, AlertaReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        }
    }
}

/** Às 18h: mostra o serviço de amanhã e marca o alerta do dia seguinte. Também volta a marcar depois de reiniciar o telemóvel. */
class AlertaReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            Alertas.mostrar(ctx, LocalDate.now().plusDays(1))
        }
        Alertas.agendar(ctx)
    }
}
