package pt.tiago.horas

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Previsão do tempo do DIA INTEIRO em Lamego (e até ao fim do serviço, se passar da meia-noite),
 * no mesmo modelo das imagens das 6h e das 18h: temperatura, probabilidade de chuva (%) e
 * quantidade (mm), rajadas, nascer/pôr do sol e avisos. As horas de serviço ficam destacadas a amarelo.
 * - Cada alerta (18h da véspera e 1 hora antes do serviço) sai logo, mesmo sem internet.
 * - A previsão é pedida nesse momento, por isso é sempre a mais recente; com internet junta-se
 *   ao alerta, sem internet vem numa segunda notificação assim que a ligação voltar.
 * - Na app, a imagem aparece todo o dia (até à meia-noite, ou até ao fim do serviço).
 */
object Previsao {
    private const val LAT = 41.097
    private const val LON = -7.808
    private const val AREA_IPMA = "VIS"   // distrito de Viseu
    /** Se a previsão chegar até 3 minutos depois do alerta, junta-se à mesma notificação. */
    private const val JUNTAR_MS = 3 * 60 * 1000L
    private const val ID_SEGUNDA = 500_000
    private val LOCAL get() = if (COLEGAS) "Lamego" else "Lamego e Figueira"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    class Servico(val nome: String, val inicio: LocalDateTime, val fim: LocalDateTime)
    class Hora(val t: LocalDateTime, val temp: Double, val chuva: Int, val mm: Double, val codigo: Int,
               val vento: Double, val rajada: Double, val dia: Boolean)
    class Aviso(val nivel: String, val tipo: String, val inicio: LocalDateTime, val fim: LocalDateTime)
    class Dia(val d: LocalDate, val horas: List<Hora>, val avisos: List<Aviso>, val servicos: List<Servico>,
              val max: Double, val min: Double, val mm: Double, val nascer: LocalTime?, val por: LocalTime?,
              val feita: LocalDateTime)

    /* ---------- serviços do dia ---------- */

    private fun hora(x: String): LocalTime? = try {
        val p = x.trim().split(":"); LocalTime.of(p[0].toInt() % 24, p.getOrNull(1)?.toInt() ?: 0)
    } catch (e: Exception) { null }

    private fun periodo(d: LocalDate, e: String, s: String): Pair<LocalDateTime, LocalDateTime>? {
        val he = hora(e) ?: return null; val hs = hora(s) ?: return null
        val ini = d.atTime(he)
        var fim = d.atTime(hs)
        if (!fim.isAfter(ini)) fim = fim.plusDays(1)   // ex.: 16h–24h, 22h–06h
        return ini to fim
    }

    fun hh(t: LocalDateTime, saida: Boolean = false): String {
        val h = if (saida && t.hour == 0 && t.minute == 0) 24 else t.hour
        return "${h}h" + if (t.minute == 0) "" else "%02d".format(t.minute)
    }

    fun servicos(ctx: Context, d: LocalDate): List<Servico> {
        Codigos.carregar(ctx)
        val out = mutableListOf<Servico>()
        Alertas.lerTurno(ctx, d)?.takeIf { it.trabalha }?.let { t ->
            periodo(d, t.entrada, t.saida)?.let { (i, f) ->
                val n = Regex("""(?:PO|AT)([123])""").find(Codigos.slot(t.codigo))?.groupValues?.get(1)
                out += Servico(if (n != null) "Turno $n (${t.codigo})" else "Turno ${t.codigo}", i, f)
            }
        }
        Alertas.extras(ctx, d).forEach { (tipo, e, s) ->
            periodo(d, e, s)?.let { (i, f) ->
                val local = Alertas.detalheExtra(ctx, d, tipo).first
                out += Servico(if (local.isNotBlank()) "$tipo · $local" else tipo, i, f)
            }
        }
        return out.sortedBy { it.inicio }
    }

    /** Fim do último serviço do dia (null = sem serviço). */
    fun fimDoDia(ctx: Context, d: LocalDate): LocalDateTime? = servicos(ctx, d).maxOfOrNull { it.fim }

    /** Até quando a previsão deste dia interessa: meia-noite, ou o fim do serviço se for mais tarde. */
    fun fimJanela(ctx: Context, d: LocalDate): LocalDateTime {
        val meiaNoite = d.plusDays(1).atStartOfDay()
        val fs = fimDoDia(ctx, d) ?: return meiaNoite
        return if (fs.isAfter(meiaNoite)) fs else meiaNoite
    }

    /* ---------- pedir a previsão (espera pela internet) ---------- */

    /** Pede a previsão do dia d, já: corre logo que houver Wi-Fi ou dados móveis, com os dados desse momento. */
    fun pedir(ctx: Context, d: LocalDate, notificar: Boolean = true) {
        // A previsão só existe para os próximos 15 dias.
        if (d.isAfter(LocalDate.now().plusDays(15))) return
        if (fimJanela(ctx, d).isBefore(LocalDateTime.now())) return
        val pedido = OneTimeWorkRequestBuilder<PrevisaoWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 2, TimeUnit.MINUTES)
            .setInputData(workDataOf("dia" to d.toString(), "notificar" to notificar))
            .build()
        // Só para ver na app (sem notificação): não estraga um pedido com notificação que esteja à espera.
        WorkManager.getInstance(ctx).enqueueUniqueWork("previsao-$d",
            if (notificar) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, pedido)
    }

    /** Um alerta acabou de sair: guarda-o para a previsão se juntar a ele (com o mesmo título e texto). */
    fun alertaMostrado(ctx: Context, d: LocalDate, titulo: String, corpo: String) {
        val o = JSONObject().put("d", d.toString()).put("ms", System.currentTimeMillis()).put("t", titulo).put("c", corpo)
        prefs(ctx).edit().putString("alertaMostrado", o.toString()).apply()
    }

    /** (título, texto) do alerta a que a previsão se junta; null se já passou muito tempo. */
    private fun alertaParaJuntar(ctx: Context, d: LocalDate): Pair<String, String>? {
        val o = try { JSONObject(prefs(ctx).getString("alertaMostrado", "") ?: "") } catch (e: Exception) { return null }
        if (o.optString("d") != d.toString()) return null
        if (System.currentTimeMillis() - o.optLong("ms") !in 0..JUNTAR_MS) return null
        return o.optString("t") to o.optString("c")
    }

    /* ---------- dados (Open-Meteo e IPMA) ---------- */

    private val http by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    private fun get(url: String): String {
        http.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            return r.body?.string() ?: throw java.io.IOException("vazio")
        }
    }

    private fun avisos(): List<Aviso> = try {
        val a = JSONArray(get("https://api.ipma.pt/open-data/forecast/warnings/warnings_www.json"))
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val nivel = o.optString("awarenessLevelID")
            if (o.optString("idAreaAviso") != AREA_IPMA || nivel == "green" || nivel.isBlank()) return@mapNotNull null
            Aviso(nivel, o.optString("awarenessTypeName"), LocalDateTime.parse(o.optString("startTime")), LocalDateTime.parse(o.optString("endTime")))
        }
    } catch (e: Exception) { emptyList() }   // sem avisos do IPMA, a previsão sai na mesma

    /** Vai buscar tudo para o dia d (dia inteiro + até ao fim do serviço). */
    fun obter(ctx: Context, d: LocalDate): Dia {
        val sv = servicos(ctx, d)
        val ini = d.atStartOfDay()
        val fim = fimJanela(ctx, d)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$LAT&longitude=$LON" +
            "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,is_day" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_sum,sunrise,sunset" +
            "&timezone=Europe%2FLisbon&start_date=$d&end_date=${fim.toLocalDate().let { if (it.isAfter(d)) it else d }}"
        val js = JSONObject(get(url))
        val h = js.getJSONObject("hourly")
        val t = h.getJSONArray("time")
        fun n(a: JSONArray, i: Int) = if (a.isNull(i)) 0.0 else a.optDouble(i, 0.0)
        val te = h.getJSONArray("temperature_2m"); val pp = h.getJSONArray("precipitation_probability")
        val pr = h.getJSONArray("precipitation"); val wc = h.getJSONArray("weather_code")
        val ws = h.getJSONArray("wind_speed_10m"); val wg = h.getJSONArray("wind_gusts_10m"); val di = h.getJSONArray("is_day")
        val horas = (0 until t.length()).map { i ->
            Hora(LocalDateTime.parse(t.getString(i)), n(te, i), n(pp, i).roundToInt(), n(pr, i), n(wc, i).toInt(),
                n(ws, i), n(wg, i), n(di, i) > 0.5)
        }.filter { !it.t.isBefore(ini) && it.t.isBefore(fim) }
        val dl = js.optJSONObject("daily")
        fun dv(k: String) = dl?.optJSONArray(k)?.let { if (it.isNull(0)) null else it.optDouble(0) }
        fun dt(k: String) = try { dl?.optJSONArray(k)?.optString(0)?.let { LocalDateTime.parse(it).toLocalTime() } } catch (e: Exception) { null }
        val doDia = horas.filter { it.t.toLocalDate() == d }.ifEmpty { horas }
        val avs = avisos().filter { it.inicio.isBefore(fim) && it.fim.isAfter(ini) }
        return Dia(d, horas, avs, sv,
            dv("temperature_2m_max") ?: doDia.maxOfOrNull { it.temp } ?: 0.0,
            dv("temperature_2m_min") ?: doDia.minOfOrNull { it.temp } ?: 0.0,
            dv("precipitation_sum") ?: doDia.sumOf { it.mm },
            dt("sunrise"), dt("sunset"), LocalDateTime.now())
    }

    /* ---------- resumo em texto ---------- */

    private fun gravidade(c: Int) = when (c) {
        in 95..99 -> 6; in 71..77, 85, 86 -> 5; in 61..67, in 80..82 -> 4; in 51..57 -> 3; 45, 48 -> 2; 2, 3 -> 1; else -> 0
    }

    fun icone(c: Int, dia: Boolean = true) = when (c) {
        0 -> if (dia) "☀️" else "🌙"
        1 -> if (dia) "🌤️" else "🌙"
        2 -> if (dia) "⛅" else "☁️"
        3 -> "☁️"
        45, 48 -> "🌫️"
        in 51..57 -> "🌦️"
        in 61..67, in 80..82 -> "🌧️"
        in 71..77, 85, 86 -> "🌨️"
        in 95..99 -> "⛈️"
        else -> "☁️"
    }

    private fun nivelTxt(n: String) = when (n) { "yellow" -> "amarelo"; "orange" -> "laranja"; "red" -> "vermelho"; else -> n }

    private fun graus(x: Double) = "${x.roundToInt()}°"

    private fun mmTxt(x: Double) = (if (x < 10) "%.1f".format(Locale.ROOT, x) else "${x.roundToInt()}").replace(".", ",")

    /** Resumo numa linha de umas horas, ex.: "🌧️ 4°–8°, chuva 70% a partir das 19h (2,4 mm), rajadas 55 km/h". */
    fun resumo(hs: List<Hora>): String {
        if (hs.isEmpty()) return "sem previsão"
        val pior = hs.maxByOrNull { gravidade(it.codigo) * 10 + if (it.dia) 1 else 0 }!!
        val p = mutableListOf("${icone(pior.codigo, pior.dia)} ${graus(hs.minOf { it.temp })}–${graus(hs.maxOf { it.temp })}")
        val maxChuva = hs.maxOf { it.chuva }
        val inicioChuva = hs.firstOrNull { it.chuva >= 40 }
        val mm = hs.sumOf { it.mm }
        p += when {
            maxChuva < 20 -> "sem chuva ($maxChuva%)"
            inicioChuva != null -> "chuva $maxChuva% a partir das ${hh(inicioChuva.t)}" + if (mm >= 0.1) " (${mmTxt(mm)} mm)" else ""
            else -> "chuva $maxChuva%"
        }
        p += "rajadas ${hs.maxOf { it.rajada }.roundToInt()} km/h"
        if (hs.any { it.codigo == 45 || it.codigo == 48 }) p += "nevoeiro"
        if (hs.minOf { it.temp } <= 1.0) p += "risco de geada"
        return p.joinToString(", ")
    }

    /** Texto da notificação: cada serviço com a sua previsão, depois o dia e os avisos. */
    fun resumoTexto(dia: Dia): String {
        val l = mutableListOf<String>()
        dia.servicos.forEach { s ->
            val hs = dia.horas.filter { !it.t.isBefore(s.inicio.withMinute(0)) && it.t.isBefore(s.fim) }
            l += "${s.nome} ${hh(s.inicio)}–${hh(s.fim, saida = true)}: ${resumo(hs)}"
        }
        l += "Dia: máx. ${graus(dia.max)} / mín. ${graus(dia.min)} · chuva ${dia.horas.maxOfOrNull { it.chuva } ?: 0}% · ${mmTxt(dia.mm)} mm"
        alertas(dia).forEach { l += "⚠️ ${it.first}" }
        return l.joinToString("\n")
    }

    /** Alertas do dia (como nas imagens das 6h e das 18h): avisos do IPMA e o que for perigoso, mesmo sem aviso. */
    fun alertas(dia: Dia): List<Pair<String, String>> {
        val l = mutableListOf<Pair<String, String>>()
        fun quando(a: Aviso): String {
            val f = if (a.fim.toLocalDate() != dia.d) " de ${"%02d/%02d".format(a.fim.dayOfMonth, a.fim.monthValue)}" else ""
            return "${hh(a.inicio)} às ${hh(a.fim, saida = true)}$f"
        }
        dia.avisos.sortedByDescending { listOf("yellow", "orange", "red").indexOf(it.nivel) }.forEach { a ->
            l += "${a.tipo}: aviso ${nivelTxt(a.nivel)}, ${quando(a)}" to a.nivel
        }
        val hs = dia.horas
        if (hs.isEmpty()) return l.take(4)
        val tipos = dia.avisos.joinToString(" ") { it.tipo.lowercase() }
        hs.maxByOrNull { it.rajada }?.takeIf { it.rajada >= 60 && "vento" !in tipos }?.let {
            l += "Vento: rajadas até ${it.rajada.roundToInt()} km/h (${hh(it.t)}, sem aviso)" to "alerta"
        }
        hs.firstOrNull { it.codigo in 95..99 }?.takeIf { "trovoada" !in tipos }?.let { l += "Trovoada possível a partir das ${hh(it.t)}" to "alerta" }
        hs.firstOrNull { it.codigo in 71..77 || it.codigo == 85 || it.codigo == 86 }?.takeIf { "neve" !in tipos }?.let {
            l += "Neve possível a partir das ${hh(it.t)}" to "alerta"
        }
        if (dia.mm >= 20 && "precipita" !in tipos && "chuva" !in tipos) l += "Chuva forte: ${mmTxt(dia.mm)} mm no dia" to "alerta"
        val minimo = hs.minOf { it.temp }
        if (minimo <= 1.0 && "frio" !in tipos) l += (if (minimo <= 0.0) "Geada: mín. ${graus(minimo)}" else "Risco de geada: mín. ${graus(minimo)}") to "alerta"
        hs.firstOrNull { it.codigo == 45 || it.codigo == 48 }?.takeIf { "nevoeiro" !in tipos }?.let { l += "Nevoeiro a partir das ${hh(it.t)}" to "alerta" }
        if (hs.maxOf { it.temp } >= 35 && "quente" !in tipos && "calor" !in tipos) l += "Calor: máx. ${graus(hs.maxOf { it.temp })}" to "alerta"
        return l.take(4)
    }

    /* ---------- desenho (mesmo modelo das imagens das 6h e das 18h) ---------- */

    private const val L = 1200
    private const val M = 48f
    private const val COLS = 12
    private val BG = Color.parseColor("#FCFCFB"); private val INK = Color.parseColor("#0B0B0B"); private val INK2 = Color.parseColor("#52514E")
    private val GRID = Color.parseColor("#E4E3DE")
    private val TEMP = Color.parseColor("#EB6834"); private val RAIN = Color.parseColor("#2A78D6"); private val RAIN_L = Color.parseColor("#A9CBF2")
    private val WIND = Color.parseColor("#1BAF7A"); private val WARN = Color.parseColor("#C0392B"); private val WARN_BG = Color.parseColor("#FDECEA")
    private val CLOUD = Color.parseColor("#9A9CA3"); private val SUN = Color.parseColor("#EDA100"); private val MOON = Color.parseColor("#6F73A8")
    // Horas de serviço a amarelo.
    private val SERV = Color.parseColor("#FFF0A0"); private val SERV_INK = Color.parseColor("#9A7400")
    private val POR = Color.parseColor("#E8590C")

    private fun pincel(tam: Float, cor: Int, negrito: Boolean = false, alinhar: Paint.Align = Paint.Align.LEFT) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = tam; color = cor; textAlign = alinhar
        typeface = if (negrito) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun cheio(cor: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cor; style = Paint.Style.FILL }

    private fun linha(cor: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cor; strokeWidth = w; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    private val tracejado = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BDBCB5"); strokeWidth = 2.5f; style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private fun corAviso(n: String) = when (n) {
        "yellow" -> Color.parseColor("#E0B000"); "orange" -> Color.parseColor("#F28C00"); "red" -> Color.parseColor("#D93025")
        else -> WARN
    }

    private fun tipo(c: Int, dia: Boolean) = when (c) {
        0, 1 -> if (dia) "sun" else "moon"
        2 -> if (dia) "sunc" else "moonc"
        45, 48 -> "fog"
        in 51..67, in 80..82 -> "rain"
        in 71..77, 85, 86 -> "snow"
        in 95..99 -> "storm"
        else -> "cloud"
    }

    /** Ícone desenhado (igual ao das imagens das 6h e das 18h). u = tamanho de uma unidade em px. */
    private fun desenharIcone(c: Canvas, cx: Float, cy: Float, k: String, fundo: Int, u: Float = 3.4f) {
        fun X(x: Float) = cx + x * u
        fun Y(y: Float) = cy - y * u
        fun circ(x: Float, y: Float, r: Float, cor: Int) = c.drawCircle(X(x), Y(y), r * u, cheio(cor))
        fun traco(x1: Float, y1: Float, x2: Float, y2: Float, cor: Int, w: Float) = c.drawLine(X(x1), Y(y1), X(x2), Y(y2), linha(cor, w * u * 0.75f))
        fun nuvem(dy: Float) {
            circ(-3f, dy, 3f, CLOUD); circ(1f, 2f + dy, 4f, CLOUD); circ(4.6f, dy, 2.8f, CLOUD)
            c.drawRect(X(-3f), Y(dy + 0.2f), X(4.6f), Y(dy - 3f), cheio(CLOUD))
        }
        when (k) {
            "sun" -> {
                circ(0f, 0f, 4f, SUN)
                for (i in 0 until 8) {
                    val a = i * Math.PI / 4
                    traco((5.4 * cos(a)).toFloat(), (5.4 * sin(a)).toFloat(), (7.4 * cos(a)).toFloat(), (7.4 * sin(a)).toFloat(), SUN, 1.2f)
                }
            }
            "moon", "moonc" -> { circ(-1f, 2f, 4f, MOON); circ(1f, 3.4f, 3.5f, fundo); if (k == "moonc") nuvem(-3f) }
            "sunc" -> { circ(-3f, 3f, 3.4f, SUN); nuvem(-2f) }
            "fog" -> for (yy in listOf(3f, 0f, -3f)) traco(-6f, yy, 6f, yy, CLOUD, 1.6f)
            else -> {
                nuvem(2f)
                for (xx in listOf(-3f, 0.8f, 4.4f)) {
                    if (k == "rain") traco(xx, -2.6f, xx - 1f, -6f, RAIN, 1.4f)
                    if (k == "snow") circ(xx, -4.6f, 1.1f, RAIN_L)
                }
                if (k == "storm") {
                    val p = Path()
                    listOf(1.5f to -1f, -1.5f to -4.6f, 0.4f to -4.6f, -1f to -8f, 3f to -3.6f, 1f to -3.6f).forEachIndexed { i, (x, y) ->
                        if (i == 0) p.moveTo(X(x), Y(y)) else p.lineTo(X(x), Y(y))
                    }
                    p.close(); c.drawPath(p, cheio(SUN))
                }
            }
        }
    }

    /** Símbolo do nascer (seta para cima) ou do pôr do sol (seta para baixo): meio sol sobre o horizonte. */
    private fun desenharSol(c: Canvas, cx: Float, cy: Float, nascer: Boolean, u: Float = 3f) {
        val cor = if (nascer) SUN else POR
        val hz = cy + 2f * u   // linha do horizonte
        c.drawArc(RectF(cx - 4f * u, hz - 4f * u, cx + 4f * u, hz + 4f * u), 180f, 180f, true, cheio(cor))
        for (i in 0..4) {
            val a = Math.PI * (i / 4.0)
            c.drawLine(cx + (5.4 * u * cos(a)).toFloat(), hz - (5.4 * u * sin(a)).toFloat(),
                cx + (7.4 * u * cos(a)).toFloat(), hz - (7.4 * u * sin(a)).toFloat(), linha(cor, 1.2f * u * 0.75f))
        }
        c.drawLine(cx - 8.5f * u, hz, cx + 8.5f * u, hz, linha(INK2, 0.9f * u))
        // Seta por baixo do horizonte.
        val ponta = if (nascer) hz + 1.6f * u else hz + 5.4f * u
        val base = if (nascer) hz + 4.4f * u else hz + 2.6f * u
        val p = Path().apply { moveTo(cx - 2.4f * u, base); lineTo(cx, ponta); lineTo(cx + 2.4f * u, base) }
        c.drawPath(p, linha(cor, 1.1f * u))
    }

    private val DIA_COR = Color.parseColor("#F6C443"); private val NOITE_COR = Color.parseColor("#2F3A6B")

    /**
     * Faixa do dia e da noite: amarela do nascer ao pôr do sol, azul-escura do pôr ao nascer do sol.
     * x0 = onde começa a primeira coluna; ini/fim = horas que a faixa cobre; pxMin = píxeis por minuto.
     */
    private fun desenharFaixa(c: Canvas, dia: Dia, x0: Float, ini: LocalDateTime, fim: LocalDateTime, pxMin: Float, y: Float, alt: Float,
                              colPx: Float) {
        val nasc = dia.nascer ?: return; val por = dia.por ?: return
        val cortes = mutableListOf(ini, fim)
        var d = ini.toLocalDate()
        while (!d.isAfter(fim.toLocalDate())) {
            listOf(d.atTime(nasc), d.atTime(por)).filter { it.isAfter(ini) && it.isBefore(fim) }.forEach { cortes += it }
            d = d.plusDays(1)
        }
        val pts = cortes.distinct().sorted()
        fun x(t: LocalDateTime) = x0 + java.time.Duration.between(ini, t).toMinutes() * pxMin
        val forma = Path().apply { addRoundRect(RectF(x(ini), y, x(fim), y + alt), alt / 2, alt / 2, Path.Direction.CW) }
        c.save(); c.clipPath(forma)
        for (i in 0 until pts.size - 1) {
            val a = pts[i]; val b = pts[i + 1]
            val meio = a.plusMinutes(java.time.Duration.between(a, b).toMinutes() / 2).toLocalTime()
            val eDia = !meio.isBefore(nasc) && meio.isBefore(por)
            c.drawRect(x(a), y, x(b), y + alt, cheio(if (eDia) DIA_COR else NOITE_COR))
            val larg = x(b) - x(a)
            val txt = if (eDia) "Dia" else "Noite"
            val pn = pincel(alt * 0.6f, if (eDia) INK else Color.WHITE, true, Paint.Align.CENTER)
            val meioX = (x(a) + x(b)) / 2
            val metade = pn.measureText(txt) / 2 + 8f
            val comTexto = larg > metade * 2 + 8f
            if (comTexto) c.drawText(txt, meioX, y + alt * 0.72f, pn)
            // Vários símbolos ao longo da faixa: um sol (de dia) ou uma lua (de noite) em cada coluna.
            val r = alt * 0.3f
            var k = 0
            while (true) {
                val cx = x(ini) + colPx * (k + 0.5f); k++
                if (cx > x(b)) break
                if (cx - r < x(a) + 3f || cx + r > x(b) - 3f) continue
                if (comTexto && kotlin.math.abs(cx - meioX) < metade + r) continue
                val cy = y + alt / 2
                if (eDia) {
                    val cor = Color.parseColor("#C77700")
                    c.drawCircle(cx, cy, r * 0.55f, cheio(cor))
                    for (j in 0 until 8) {
                        val ang = j * Math.PI / 4
                        c.drawLine(cx + (r * 0.8f * cos(ang)).toFloat(), cy + (r * 0.8f * sin(ang)).toFloat(),
                            cx + (r * 1.15f * cos(ang)).toFloat(), cy + (r * 1.15f * sin(ang)).toFloat(), linha(cor, r * 0.2f))
                    }
                } else {
                    c.drawCircle(cx, cy, r, cheio(Color.parseColor("#F2EBC9")))
                    c.drawCircle(cx + r * 0.5f, cy - r * 0.35f, r * 0.85f, cheio(NOITE_COR))
                }
            }
        }
        c.restore()
    }

    private fun hm(t: LocalTime) = "%02dh%02d".format(t.hour, t.minute)

    private fun hora2(t: LocalDateTime) = "%02dh".format(t.hour)

    /** Pinta o período de cada serviço, das horas exatas de entrada às de saída (x0 = hora ini; pxMin = píxeis por minuto). */
    private fun pintarServicos(c: Canvas, dia: Dia, x0: Float, ini: LocalDateTime, fim: LocalDateTime, pxMin: Float, y: Float, y2: Float, cor: Int) {
        fun x(t: LocalDateTime) = x0 + java.time.Duration.between(ini, t).toMinutes() * pxMin
        // Junta os períodos que se tocam ou sobrepõem, para a cor sair igual em todo o lado.
        val juntos = mutableListOf<Pair<LocalDateTime, LocalDateTime>>()
        dia.servicos.map { maxOf(it.inicio, ini) to minOf(it.fim, fim) }.filter { it.first.isBefore(it.second) }.sortedBy { it.first }.forEach { p ->
            val u = juntos.lastOrNull()
            if (u != null && !p.first.isAfter(u.second)) juntos[juntos.size - 1] = u.first to maxOf(u.second, p.second) else juntos += p
        }
        juntos.forEach { (a, b) -> c.drawRect(x(a), y, x(b), y2, cheio(cor)) }
    }

    /**
     * Horas por baixo dos ícones, escritas nas linhas entre colunas, como numa régua: o ícone entre 08h e 09h
     * é o tempo das 08h às 09h. Assim o amarelo do serviço começa e acaba mesmo na hora certa.
     */
    private fun escreverHoras(c: Canvas, dia: Dia, x0: Float, ini: LocalDateTime, colunas: Int, passo: Long, w: Float, y: Float, tam: Float) {
        for (k in 0..colunas) {
            val t = ini.plusHours(k * passo)
            val s = dia.servicos.any { !t.isBefore(it.inicio) && !t.isAfter(it.fim) }
            c.drawText(if (k == colunas && t.hour == 0) "24h" else hora2(t), x0 + w * k, y, pincel(tam, if (s) SERV_INK else INK2, s, Paint.Align.CENTER))
        }
    }

    private const val H_TOPO = 262
    private const val H_HORAS = 46
    private const val H_TIT = 58
    private const val H_SOL = 116    // linha do nascer / pôr do sol, por cima dos ícones
    private const val H_ICON = 120 + H_SOL
    private const val H_TEMP = 230
    private const val H_CHUVA = 220
    private const val H_VENTO = 210

    private const val H_CAB = 108   // "Das 00h às 12h" e, por baixo, espaço para a etiqueta da hora atual

    private fun alturaBloco() = H_CAB + H_ICON + H_HORAS + 3 * (H_TIT + H_HORAS) + H_TEMP + H_CHUVA + H_VENTO + 16

    /** Imagem completa do dia (para ver na app): blocos de 12 horas, como nas imagens das 6h e das 18h. */
    fun desenhar(dia: Dia, posicoes: MutableList<Bloco>? = null): Bitmap {
        val als = alertas(dia)
        val blocos = dia.horas.chunked(COLS)
        val hAlertas = if (als.isEmpty()) 0 else als.size * 56 + 24 + 20
        val hServ = 24 + max(1, dia.servicos.size) * 50 + 10
        val alt = H_TOPO + hAlertas + hServ + blocos.size * alturaBloco() + 80
        val bmp = Bitmap.createBitmap(L, alt, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(BG)
        var y = topo(c, dia)
        fun sep(yy: Float) = c.drawLine(M, yy, L - M, yy, tracejado)

        // Avisos.
        if (als.isNotEmpty()) {
            val bh = als.size * 56f + 24f
            c.drawRoundRect(RectF(M, y, L - M, y + bh), 24f, 24f, cheio(WARN_BG))
            als.forEachIndexed { i, (txt, nivel) ->
                val yy = y + 12f + i * 56f + 28f
                val p = Path().apply { moveTo(M + 26f, yy + 14f); lineTo(M + 62f, yy + 14f); lineTo(M + 44f, yy - 18f); close() }
                c.drawPath(p, cheio(corAviso(nivel)))
                c.drawText(txt, M + 84f, yy + 11f, pincel(30f, INK, negrito = nivel != "alerta"))
            }
            y += bh + 20f
        }

        // Serviços do dia (destacados a amarelo nos gráficos).
        sep(y); y += 24f
        if (dia.servicos.isEmpty()) {
            c.drawText("Sem serviço neste dia", M, y + 34f, pincel(32f, INK2)); y += 50f
        } else dia.servicos.forEach { s ->
            c.drawRoundRect(RectF(M, y + 8f, M + 34f, y + 38f), 8f, 8f, cheio(SERV))
            c.drawRoundRect(RectF(M, y + 8f, M + 34f, y + 38f), 8f, 8f, linha(SERV_INK, 3f))
            c.drawText("${s.nome} · ${hh(s.inicio)}–${hh(s.fim, saida = true)}", M + 52f, y + 34f, pincel(32f, INK, true))
            y += 50f
        }
        y += 10f

        // Blocos de 12 horas.
        val w = (L - 2 * M) / COLS
        fun xc(i: Int) = M + w * i + w / 2
        // O meio da coluna está dentro do serviço? (cor por trás dos ícones e dos números)
        val servico = { t: LocalDateTime -> t.plusMinutes(30).let { m -> dia.servicos.any { !m.isBefore(it.inicio) && m.isBefore(it.fim) } } }
        for (hs in blocos) {
            sep(y)
            val fimB = hs.last().t.plusHours(1)
            c.drawText("Das ${hora2(hs.first().t)} às ${if (fimB.hour == 0) "24h" else hora2(fimB)}" +
                if (hs.first().t.toLocalDate() != dia.d) " (dia ${hs.first().t.dayOfMonth})" else "",
                M, y + 46f, pincel(34f, INK, true))
            y += H_CAB
            val y0 = y
            val yFim = y + alturaBloco() - H_CAB - 16
            posicoes?.add(Bloco(hs.first().t, hs.size, y0, yFim, alt))
            // Fundo: horas de serviço (a amarelo).
            pintarServicos(c, dia, M, hs.first().t, fimB, w / 60f, y0, yFim,
                Color.argb(150, Color.red(SERV), Color.green(SERV), Color.blue(SERV)))
            fun horas(yy: Float) = escreverHoras(c, dia, M, hs.first().t, hs.size, 1, w, yy + 32f, 27f)
            // Nascer e pôr do sol, por cima do ícone da hora em que acontecem.
            hs.forEachIndexed { i, h ->
                listOf(dia.nascer to true, dia.por to false).forEach { (t, nascer) ->
                    if (t != null && h.t.toLocalDate() == dia.d && h.t.hour == t.hour) {
                        desenharSol(c, xc(i), y + 22f, nascer)
                        c.drawText(hm(t), xc(i), y + 68f, pincel(21f, if (nascer) SERV_INK else POR, true, Paint.Align.CENTER))
                    }
                }
            }
            // Faixa do dia e da noite.
            desenharFaixa(c, dia, M, hs.first().t, hs.last().t.plusHours(1), w / 60f, y + 78f, 30f, w)
            // Ícones.
            hs.forEachIndexed { i, h ->
                val fundo = if (servico(h.t)) SERV else BG
                desenharIcone(c, xc(i), y + H_SOL + (H_ICON - H_SOL) / 2f + 6f, tipo(h.codigo, h.dia), fundo)
            }
            y += H_ICON; horas(y); y += H_HORAS

            // Temperatura.
            sep(y + 4f); c.drawText("Temperatura (°C)", M, y + 42f, pincel(30f, INK, true)); y += H_TIT
            val tv = hs.map { it.temp }
            val lo = tv.min(); val hi = tv.max(); val pad = max(hi - lo, 4.0)
            val vMin = lo - 0.22 * pad; val vMax = hi + 0.5 * pad
            fun yt(v: Double) = (y + H_TEMP - (v - vMin) / (vMax - vMin) * H_TEMP).toFloat()
            val path = Path()
            tv.forEachIndexed { i, v -> if (i == 0) path.moveTo(xc(i), yt(v)) else path.lineTo(xc(i), yt(v)) }
            c.drawPath(path, linha(TEMP, 6f))
            tv.forEachIndexed { i, v ->
                c.drawCircle(xc(i), yt(v), 9f, cheio(TEMP)); c.drawCircle(xc(i), yt(v), 9f, linha(BG, 3f))
                c.drawText("${v.roundToInt()}°", xc(i), yt(v) - 20f, pincel(28f, INK, v.roundToInt() == hi.roundToInt(), Paint.Align.CENTER))
            }
            y += H_TEMP; horas(y); y += H_HORAS

            // Chuva: probabilidade (%) e quantidade (mm).
            sep(y + 4f); c.drawText("Chuva: probabilidade (%) e quantidade (mm)", M, y + 42f, pincel(30f, INK, true)); y += H_TIT
            fun yc(v: Double) = (y + H_CHUVA - v / 145.0 * H_CHUVA).toFloat()
            c.drawLine(M, yc(0.0), L - M, yc(0.0), linha(GRID, 2f).apply { strokeCap = Paint.Cap.BUTT })
            hs.forEachIndexed { i, h ->
                val forte = h.chuva >= 50
                if (h.chuva > 0) c.drawLine(xc(i), yc(0.0) - 11f, xc(i), kotlin.math.min(yc(h.chuva.toDouble()) + 11f, yc(0.0) - 11.01f), linha(if (forte) RAIN else RAIN_L, 22f))
                val topoBarra = if (h.chuva > 0) yc(h.chuva.toDouble()) else yc(0.0)
                c.drawText("${h.chuva}%", xc(i), topoBarra - 10f, pincel(25f, if (forte) INK else INK2, forte, Paint.Align.CENTER))
                if (h.mm >= 0.05) c.drawText(mmTxt(h.mm), xc(i), topoBarra - 40f, pincel(22f, RAIN, true, Paint.Align.CENTER))
            }
            y += H_CHUVA; horas(y); y += H_HORAS

            // Rajadas de vento.
            sep(y + 4f); c.drawText("Rajadas de vento (km/h)", M, y + 42f, pincel(30f, INK, true))
            c.drawText("- - -  alerta a partir de 60", L - M, y + 42f, pincel(24f, WARN, alinhar = Paint.Align.RIGHT)); y += H_TIT
            val gm = max(hs.maxOf { it.rajada }, 60.0) * 1.3
            fun yv(v: Double) = (y + H_VENTO - v / gm * H_VENTO).toFloat()
            c.drawLine(M, yv(0.0), L - M, yv(0.0), linha(GRID, 2f).apply { strokeCap = Paint.Cap.BUTT })
            c.drawLine(M, yv(60.0), L - M, yv(60.0), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = WARN; strokeWidth = 2f; style = Paint.Style.STROKE; pathEffect = DashPathEffect(floatArrayOf(12f, 9f), 0f)
            })
            hs.forEachIndexed { i, h ->
                val g = h.rajada.roundToInt()
                if (g > 0) c.drawLine(xc(i), yv(0.0) - 11f, xc(i), kotlin.math.min(yv(g.toDouble()) + 11f, yv(0.0) - 11.01f), linha(if (g >= 60) WARN else WIND, 22f))
                val ty = (if (g > 0) yv(g.toDouble()) else yv(0.0)) - 10f
                val fundo = if (servico(h.t)) SERV else BG
                c.drawText("$g", xc(i), ty, pincel(25f, fundo, g >= 60, Paint.Align.CENTER).apply { style = Paint.Style.STROKE; strokeWidth = 6f })
                c.drawText("$g", xc(i), ty, pincel(25f, INK, g >= 60, Paint.Align.CENTER))
            }
            y += H_VENTO; horas(y); y += H_HORAS + 16
        }

        sep(y + 6f)
        c.drawText("Atualizada às ${"%02d:%02d".format(dia.feita.hour, dia.feita.minute)} · Open-Meteo e avisos do IPMA (Viseu)",
            M, y + 52f, pincel(26f, INK2))
        return bmp
    }

    /* ---------- barra da hora atual (por cima da imagem, na app) ---------- */

    /** Onde está cada bloco de horas na imagem: hora em que começa, n.º de colunas (1 h cada), topo, fundo e altura da imagem. */
    data class Bloco(val ini: LocalDateTime, val colunas: Int, val y0: Float, val y1: Float, val altImagem: Int)

    private val AGORA = Color.parseColor("#D5006D")

    /** Desenha a barra "agora" num ecrã onde a imagem tem a largura larg. Fora das horas da imagem, não desenha nada. */
    fun desenharAgora(c: Canvas, larg: Float, blocos: List<Bloco>, agora: LocalDateTime) {
        val b = blocos.firstOrNull { !agora.isBefore(it.ini) && agora.isBefore(it.ini.plusHours(it.colunas.toLong())) } ?: return
        val x = M + java.time.Duration.between(b.ini, agora).toMinutes() * ((L - 2 * M) / COLS / 60f)
        c.save(); c.scale(larg / L, larg / L)
        c.drawLine(x, b.y0 - 4f, x, b.y1, linha(Color.WHITE, 20f))
        c.drawLine(x, b.y0 - 4f, x, b.y1, linha(AGORA, 12f))
        c.drawCircle(x, b.y1, 11f, cheio(AGORA))
        // Etiqueta com a hora, em cima da barra (sem sair da imagem).
        val txt = "%02d:%02d".format(agora.hour, agora.minute)
        val pt = pincel(36f, Color.WHITE, true, Paint.Align.CENTER)
        val meia = pt.measureText(txt) / 2 + 18f
        val cx = x.coerceIn(6f + meia, L - 6f - meia)
        c.drawRoundRect(RectF(cx - meia, b.y0 - 56f, cx + meia, b.y0 - 4f), 26f, 26f, cheio(AGORA))
        c.drawPath(Path().apply { moveTo(x - 16f, b.y0 - 6f); lineTo(x + 16f, b.y0 - 6f); lineTo(x, b.y0 + 16f); close() }, cheio(AGORA))
        c.drawText(txt, cx, b.y0 - 17f, pt)
        c.restore()
    }

    private fun ficheiroBlocos(ctx: Context, d: LocalDate) = File(ficheiro(ctx, d).parentFile, "$d.blocos")

    /** Imagens feitas antes desta versão não têm as posições: pede-se uma nova. */
    fun temBlocos(ctx: Context, d: LocalDate) = ficheiroBlocos(ctx, d).exists()

    fun lerBlocos(ctx: Context, d: LocalDate, altImagem: Int): List<Bloco> = try {
        ficheiroBlocos(ctx, d).readLines().filter { it.isNotBlank() }.map { l ->
            val p = l.split(" ")
            Bloco(LocalDateTime.parse(p[0]), p[1].toInt(), p[2].toFloat(), p[3].toFloat(), p[4].toInt())
        }.filter { it.altImagem == altImagem }
    } catch (e: Exception) { emptyList() }

    /** Topo comum: local, dia, máx./mín., chuva, nascer e pôr do sol. Devolve o y onde acaba. */
    private fun topo(c: Canvas, dia: Dia): Float {
        c.drawText(LOCAL, M, 66f, pincel(48f, INK, true))
        c.drawText(Alertas.tituloDia(dia.d) + " · atualizada às ${"%02d:%02d".format(dia.feita.hour, dia.feita.minute)}",
            M, 112f, pincel(29f, INK2))
        val stats = listOf(
            "Máx. / mín." to "${graus(dia.max)} / ${graus(dia.min)}",
            "Chuva · até ${dia.horas.filter { it.t.toLocalDate() == dia.d }.maxOfOrNull { it.chuva } ?: 0}%" to "${mmTxt(dia.mm)} mm",
            "Nascer do sol" to (dia.nascer?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "—"),
            "Pôr do sol" to (dia.por?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "—"))
        val cw = (L - 2 * M) / stats.size
        stats.forEachIndexed { i, (k, v) ->
            c.drawText(v, M + i * cw, 190f, pincel(42f, INK, true))
            c.drawText(k, M + i * cw, 228f, pincel(25f, INK2))
        }
        c.drawLine(M, 250f, L - M, 250f, tracejado)
        return H_TOPO.toFloat()
    }

    /** Cartão para a notificação (as notificações cortam imagens muito altas): o dia de 2 em 2 horas. */
    fun desenharCartao(dia: Dia): Bitmap {
        val als = alertas(dia)
        val alt = H_TOPO + (if (als.isEmpty()) 0 else 52) + 250 + 90
        val bmp = Bitmap.createBitmap(L, alt, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(BG)
        var y = topo(c, dia)
        if (als.isNotEmpty()) {
            c.drawText("⚠️ " + als.first().first + if (als.size > 1) " (+${als.size - 1})" else "", M, y + 34f, pincel(30f, WARN, true))
            y += 52f
        }
        val hs = dia.horas.filter { it.t.toLocalDate() == dia.d && it.t.hour % 2 == 0 }.ifEmpty { dia.horas }.take(COLS)
        val w = (L - 2 * M) / COLS
        val servico = { t: LocalDateTime -> t.plusHours(1).let { m -> dia.servicos.any { !m.isBefore(it.inicio) && m.isBefore(it.fim) } } }
        if (hs.isNotEmpty()) pintarServicos(c, dia, M, hs.first().t, hs.last().t.plusHours(2), w / 120f, y, y + 330f, SERV)
        hs.forEachIndexed { i, h ->
            val x = M + w * i + w / 2
            val fundo = if (servico(h.t)) SERV else BG
            // Nascer e pôr do sol por cima do ícone (cada coluna são 2 horas).
            listOf(dia.nascer to true, dia.por to false).forEach { (t, nascer) ->
                if (t != null && h.t.toLocalDate() == dia.d && (t.hour == h.t.hour || t.hour == h.t.hour + 1))
                    desenharSol(c, x, y + 24f, nascer, 2.6f)
            }
            desenharIcone(c, x, y + 140f, tipo(h.codigo, h.dia), fundo, 3f)
            c.drawText(graus(h.temp), x, y + 256f, pincel(32f, INK, true, Paint.Align.CENTER))
            c.drawText("${h.chuva}%", x, y + 300f, pincel(26f, if (h.chuva >= 50) RAIN else INK2, h.chuva >= 50, Paint.Align.CENTER))
        }
        if (hs.isNotEmpty()) escreverHoras(c, dia, M, hs.first().t, hs.size, 2, w, y + 210f, 26f)
        // Faixa do dia e da noite (cada coluna são 2 horas).
        if (hs.isNotEmpty()) desenharFaixa(c, dia, M, hs.first().t, hs.last().t.plusHours(2), w / 120f, y + 56f, 28f, w)
        return bmp
    }

    /* ---------- guardar e ver na app ---------- */

    fun ficheiro(ctx: Context, d: LocalDate) = File(File(ctx.filesDir, "previsao").apply { mkdirs() }, "$d.png")

    fun guardar(ctx: Context, d: LocalDate, bmp: Bitmap, blocos: List<Bloco>) {
        ficheiroBlocos(ctx, d).writeText(blocos.joinToString("\n") { "${it.ini} ${it.colunas} ${it.y0} ${it.y1} ${it.altImagem}" })
        // Escreve primeiro numa cópia e só depois troca, para a app nunca ler uma imagem a meio.
        val f = ficheiro(ctx, d)
        val tmp = File(f.parentFile, "$d.tmp")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(f)
        // Controlo de Horas: guarda os últimos 60 dias. Escalha: só de hoje em diante, para a app não pesar.
        val limite = if (COLEGAS) LocalDate.now() else LocalDate.now().minusDays(60)
        File(ctx.filesDir, "previsao").listFiles()?.forEach { x ->
            val dia = try { LocalDate.parse(x.nameWithoutExtension) } catch (e: Exception) { null }
            if (dia != null && dia.isBefore(limite)) x.delete()
        }
    }

    fun lerImagem(ctx: Context, d: LocalDate): Bitmap? = ficheiro(ctx, d).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /* ---------- notificação ---------- */

    fun notificar(ctx: Context, d: LocalDate, dia: Dia) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        Sons.criarCanal(ctx, TipoSom.ESCALA)
        val prev = resumoTexto(dia)
        // Ao tocar: abre a app nesse dia, já com a previsão do tempo em ecrã inteiro.
        val abrir = PendingIntent.getActivity(ctx, 7_000_000 + d.toEpochDay().toInt(),
            Intent(ctx, MainActivity::class.java).putExtra("previsao", d.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val alerta = alertaParaJuntar(ctx, d)
        val juntar = alerta != null
        val (titulo, texto, id) = if (alerta != null) {
            // Mesma notificação do alerta: serviço + colegas + previsão.
            Triple(alerta.first, if (alerta.second.isBlank()) prev else "${alerta.second}\n$prev", d.toEpochDay().toInt())
        } else {
            Triple("Tempo · ${Alertas.tituloDia(d)}", prev, d.toEpochDay().toInt() + ID_SEGUNDA)
        }
        val imagem = desenharCartao(dia).let {
            Bitmap.createScaledBitmap(it, 720, (it.height * 720f / it.width).roundToInt(), true)
        }
        val b = NotificationCompat.Builder(ctx, Sons.canal(ctx, TipoSom.ESCALA))
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(titulo)
            .setContentText(texto.lines().first())
            .setStyle(NotificationCompat.BigPictureStyle().bigPicture(imagem).setSummaryText(texto))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(juntar)   // ao juntar ao alerta, não toca outra vez
            .setContentIntent(abrir)
        // Fica na barra e no ecrã bloqueado até carregar em "Entendi".
        val n = Avisos.fixa(b, ctx, id, android.R.drawable.ic_menu_my_calendar, imagem).build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }
}

/** Corre quando houver internet (Wi-Fi ou dados móveis): vai buscar a previsão desse momento e faz a imagem do dia. */
class PrevisaoWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val d = inputData.getString("dia")?.let { try { LocalDate.parse(it) } catch (e: Exception) { null } } ?: return@withContext Result.success()
        // O dia (e o serviço) já acabou: já não interessa.
        if (Previsao.fimJanela(ctx, d).isBefore(LocalDateTime.now())) return@withContext Result.success()
        try {
            val dia = Previsao.obter(ctx, d)
            if (dia.horas.isEmpty()) return@withContext Result.success()
            val blocos = mutableListOf<Previsao.Bloco>()
            val imagem = Previsao.desenhar(dia, blocos)
            Previsao.guardar(ctx, d, imagem, blocos)
            if (inputData.getBoolean("notificar", true)) Previsao.notificar(ctx, d, dia)
            Result.success()
        } catch (e: Exception) {
            // Falhou (ex.: internet fraca): tenta outra vez daqui a pouco, enquanto o dia não acabar.
            if (Previsao.fimJanela(ctx, d).isBefore(LocalDateTime.now())) Result.success() else Result.retry()
        }
    }
}
