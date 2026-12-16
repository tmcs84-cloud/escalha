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
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Previsão do tempo para as horas de cada serviço (turno, gratificado, tribunal), em Lamego.
 * - O alerta das 18h sai sempre, mesmo sem internet (Alertas).
 * - Com internet às 18h, a previsão entra na mesma notificação (texto + imagem).
 * - Sem internet, a previsão vem numa segunda notificação assim que a ligação voltar,
 *   mesmo durante o serviço; depois de o serviço acabar já não é enviada.
 */
object Previsao {
    private const val LAT = 41.097
    private const val LON = -7.808
    private const val LOCAL = "📍 Lamego, Portugal"
    private const val AREA_IPMA = "VIS"   // distrito de Viseu
    /** Se a previsão chegar até 3 minutos depois do alerta, junta-se à mesma notificação. */
    private const val JUNTAR_MS = 3 * 60 * 1000L
    private const val ID_SEGUNDA = 500_000

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    class Servico(val nome: String, val inicio: LocalDateTime, val fim: LocalDateTime)
    class Hora(val t: LocalDateTime, val temp: Double, val chuva: Int, val codigo: Int, val vento: Double, val rajada: Double, val dia: Boolean)
    class Aviso(val nivel: String, val tipo: String, val inicio: LocalDateTime, val fim: LocalDateTime)
    class Bloco(val s: Servico, val horas: List<Hora>, val avisos: List<Aviso>)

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

    private fun hh(t: LocalDateTime, saida: Boolean = false): String {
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

    /* ---------- pedir a previsão (espera pela internet) ---------- */

    /** Marca a previsão do dia d: corre logo que houver Wi-Fi ou dados móveis. */
    fun pedir(ctx: Context, d: LocalDate, notificar: Boolean = true) {
        if (servicos(ctx, d).isEmpty()) return   // folga: sem previsão
        // A previsão só existe para os próximos 15 dias.
        if (d.isAfter(LocalDate.now().plusDays(15))) return
        val pedido = OneTimeWorkRequestBuilder<PrevisaoWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 2, TimeUnit.MINUTES)
            .setInputData(workDataOf("dia" to d.toString(), "notificar" to notificar))
            .build()
        // Só para ver na app (sem notificação): não estraga um pedido com notificação que esteja à espera.
        WorkManager.getInstance(ctx).enqueueUniqueWork("previsao-$d",
            if (notificar) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, pedido)
    }

    /** O alerta das 18h acabou de sair: guarda a hora para a previsão se poder juntar a ele. */
    fun alertaMostrado(ctx: Context, d: LocalDate) {
        prefs(ctx).edit().putString("alertaMostrado", "$d|${System.currentTimeMillis()}").apply()
    }

    private fun juntarAoAlerta(ctx: Context, d: LocalDate): Boolean {
        val v = prefs(ctx).getString("alertaMostrado", "") ?: ""
        val ms = v.substringAfter("|", "").toLongOrNull() ?: return false
        return v.substringBefore("|") == d.toString() && System.currentTimeMillis() - ms in 0..JUNTAR_MS
    }

    /* ---------- dados (Open-Meteo e IPMA) ---------- */

    private val http by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    private fun get(url: String): String {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            return r.body?.string() ?: throw java.io.IOException("vazio")
        }
    }

    private fun horas(d: LocalDate): List<Hora> {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$LAT&longitude=$LON" +
            "&hourly=temperature_2m,precipitation_probability,weather_code,wind_speed_10m,wind_gusts_10m,is_day" +
            "&timezone=Europe%2FLisbon&start_date=$d&end_date=${d.plusDays(1)}"
        val h = JSONObject(get(url)).getJSONObject("hourly")
        val t = h.getJSONArray("time")
        fun n(a: JSONArray, i: Int) = if (a.isNull(i)) 0.0 else a.optDouble(i, 0.0)
        val te = h.getJSONArray("temperature_2m"); val pp = h.getJSONArray("precipitation_probability")
        val wc = h.getJSONArray("weather_code"); val ws = h.getJSONArray("wind_speed_10m")
        val wg = h.getJSONArray("wind_gusts_10m"); val dia = h.getJSONArray("is_day")
        return (0 until t.length()).map { i ->
            Hora(LocalDateTime.parse(t.getString(i)), n(te, i), n(pp, i).roundToInt(), n(wc, i).toInt(), n(ws, i), n(wg, i), n(dia, i) > 0.5)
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

    /** Vai buscar tudo e faz os blocos de cada serviço. */
    fun obter(ctx: Context, d: LocalDate): List<Bloco> {
        val todos = horas(d)
        val avs = avisos()
        return servicos(ctx, d).map { s ->
            val ini = s.inicio.withMinute(0)
            val hs = todos.filter { !it.t.isBefore(ini) && it.t.isBefore(s.fim) }
            Bloco(s, hs, avs.filter { it.inicio.isBefore(s.fim) && it.fim.isAfter(s.inicio) })
        }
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

    /** Linhas do resumo de um bloco (para a imagem). */
    private fun linhas(b: Bloco): List<String> {
        if (b.horas.isEmpty()) return listOf("Sem previsão para estas horas")
        val l = mutableListOf<String>()
        l += "🌡️ Mín. ${graus(b.horas.minOf { it.temp })} · Máx. ${graus(b.horas.maxOf { it.temp })}"
        val maxChuva = b.horas.maxOf { it.chuva }
        val inicioChuva = b.horas.firstOrNull { it.chuva >= 40 }
        l += when {
            maxChuva < 20 -> "💧 Sem chuva prevista"
            inicioChuva != null -> "💧 Chuva $maxChuva% a partir das ${hh(inicioChuva.t)}"
            else -> "💧 Chuva pouco provável ($maxChuva%)"
        }
        val vento = b.horas.maxOf { it.vento }.roundToInt()
        val rajada = b.horas.maxOf { it.rajada }.roundToInt()
        l += "💨 Vento até $vento km/h" + if (rajada >= 50) " (rajadas $rajada km/h)" else ""
        if (b.horas.any { it.codigo == 45 || it.codigo == 48 }) l += "🌫️ Nevoeiro"
        if (b.horas.minOf { it.temp } <= 1.0) l += "❄️ Risco de geada"
        return l
    }

    /** Resumo numa linha, ex.: "🌧️ 4°–8°, chuva 70% a partir das 19h, vento 30 km/h · ⚠️ Aviso amarelo de chuva". */
    fun resumo(b: Bloco): String {
        if (b.horas.isEmpty()) return "sem previsão"
        val pior = b.horas.maxByOrNull { gravidade(it.codigo) * 10 + if (it.dia) 1 else 0 }!!
        val p = mutableListOf("${icone(pior.codigo, pior.dia)} ${graus(b.horas.minOf { it.temp })}–${graus(b.horas.maxOf { it.temp })}")
        val maxChuva = b.horas.maxOf { it.chuva }
        val inicioChuva = b.horas.firstOrNull { it.chuva >= 40 }
        p += when {
            maxChuva < 20 -> "sem chuva"
            inicioChuva != null -> "chuva $maxChuva% a partir das ${hh(inicioChuva.t)}"
            else -> "chuva $maxChuva%"
        }
        val rajada = b.horas.maxOf { it.rajada }.roundToInt()
        p += "vento ${b.horas.maxOf { it.vento }.roundToInt()} km/h" + if (rajada >= 50) " (rajadas $rajada)" else ""
        if (b.horas.any { it.codigo == 45 || it.codigo == 48 }) p += "nevoeiro"
        if (b.horas.minOf { it.temp } <= 1.0) p += "risco de geada"
        var txt = p.joinToString(", ")
        b.avisos.forEach { a -> txt += " · ⚠️ Aviso ${nivelTxt(a.nivel)} de ${a.tipo.lowercase()}" }
        return txt
    }

    fun resumoTodos(bs: List<Bloco>): String =
        if (bs.size == 1) resumo(bs[0]) else bs.joinToString("\n") { "${it.s.nome}: ${resumo(it)}" }

    /* ---------- imagem ---------- */

    private const val L = 1200
    private const val M = 48f

    private fun pincel(tam: Float, cor: Int, negrito: Boolean = false, centro: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = tam; color = cor
        typeface = if (negrito) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        if (centro) textAlign = Paint.Align.CENTER
    }

    private val tracejado = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9AA5B1"); strokeWidth = 3f; style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private fun corAviso(n: String) = when (n) {
        "yellow" -> Color.parseColor("#F2C200"); "orange" -> Color.parseColor("#F28C00"); "red" -> Color.parseColor("#D93025")
        else -> Color.GRAY
    }

    /** Colunas a mostrar: no máximo 12 (de 2 em 2 horas se o serviço for comprido). */
    private fun colunas(hs: List<Hora>): List<Hora> {
        val passo = ceil(hs.size / 12.0).toInt().coerceAtLeast(1)
        return hs.filterIndexed { i, _ -> i % passo == 0 }
    }

    private const val ALT_TOPO = 150
    private const val ALT_TITULO = 76
    private const val ALT_FAIXA = 250
    private const val ALT_LINHA = 54
    private const val ALT_AVISO = 84
    private const val ALT_TRACO = 34

    private fun alturaBloco(b: Bloco) = ALT_TITULO + ALT_TRACO + ALT_FAIXA + ALT_TRACO + linhas(b).size * ALT_LINHA + 16 +
        (if (b.avisos.isNotEmpty()) ALT_TRACO + b.avisos.size * ALT_AVISO else 0)

    fun desenhar(d: LocalDate, bs: List<Bloco>): Bitmap {
        val alt = ALT_TOPO + bs.sumOf { ALT_TRACO + alturaBloco(it) } + 24
        val bmp = Bitmap.createBitmap(L, alt, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.parseColor("#F7F9FC"))
        val escuro = Color.parseColor("#1F2933"); val cinza = Color.parseColor("#616E7C"); val azul = Color.parseColor("#1E6FD9")
        fun traco(y: Float) = c.drawLine(M, y, L - M, y, tracejado)

        // Topo: local e dia.
        c.drawText(LOCAL, M, 70f, pincel(48f, escuro, true))
        val semana = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.forLanguageTag("pt-PT"))
        c.drawText("Previsão para $semana ${"%02d/%02d".format(d.dayOfMonth, d.monthValue)}", M, 122f, pincel(34f, cinza))
        var y = ALT_TOPO.toFloat()

        for (b in bs) {
            traco(y + ALT_TRACO / 2f); y += ALT_TRACO
            // Serviço e horas.
            c.drawText("${b.s.nome} · ${hh(b.s.inicio)}–${hh(b.s.fim, saida = true)}", M, y + 52f, pincel(40f, escuro, true))
            y += ALT_TITULO
            traco(y + ALT_TRACO / 2f); y += ALT_TRACO

            // Faixa: ícone, hora por baixo, temperatura (e chuva, se houver).
            val cols = colunas(b.horas)
            if (cols.isEmpty()) {
                c.drawText("Sem dados para estas horas", L / 2f, y + ALT_FAIXA / 2f, pincel(34f, cinza, centro = true))
            } else {
                val w = (L - 2 * M) / cols.size
                cols.forEachIndexed { i, h ->
                    val x = M + w * i + w / 2
                    c.drawText(icone(h.codigo, h.dia), x, y + 78f, pincel(64f, escuro, centro = true))
                    c.drawText(hh(h.t), x, y + 128f, pincel(30f, cinza, centro = true))
                    c.drawText(graus(h.temp), x, y + 176f, pincel(36f, escuro, true, centro = true))
                    if (h.chuva >= 20) c.drawText("${h.chuva}%", x, y + 220f, pincel(28f, azul, centro = true))
                }
            }
            y += ALT_FAIXA
            traco(y + ALT_TRACO / 2f); y += ALT_TRACO

            // Resumo.
            linhas(b).forEach { t -> c.drawText(t, M, y + 40f, pincel(34f, escuro)); y += ALT_LINHA }
            y += 16

            // Avisos do IPMA, com a cor do aviso.
            if (b.avisos.isNotEmpty()) {
                traco(y + ALT_TRACO / 2f); y += ALT_TRACO
                b.avisos.forEach { a ->
                    val r = RectF(M, y + 8f, L - M, y + ALT_AVISO - 8f)
                    c.drawRoundRect(r, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = corAviso(a.nivel) })
                    val ate = "até ${hh(a.fim)} de ${"%02d/%02d".format(a.fim.dayOfMonth, a.fim.monthValue)}"
                    val cor = if (a.nivel == "yellow") escuro else Color.WHITE
                    c.drawText("⚠️ Aviso ${nivelTxt(a.nivel)} · ${a.tipo} · $ate", M + 24f, y + 54f, pincel(32f, cor, true))
                    y += ALT_AVISO
                }
            }
        }
        return bmp
    }

    /* ---------- guardar e ver na app ---------- */

    fun ficheiro(ctx: Context, d: LocalDate) = File(File(ctx.filesDir, "previsao").apply { mkdirs() }, "$d.png")

    fun guardar(ctx: Context, d: LocalDate, bmp: Bitmap) {
        FileOutputStream(ficheiro(ctx, d)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // Escalha: guarda só as de hoje em diante (depois do serviço a imagem já não aparece), para a app não pesar.
        val limite = LocalDate.now()
        File(ctx.filesDir, "previsao").listFiles()?.forEach { f ->
            val dia = try { LocalDate.parse(f.nameWithoutExtension) } catch (e: Exception) { null }
            if (dia != null && dia.isBefore(limite)) f.delete()
        }
    }

    /** Fim do último serviço do dia (null = sem serviço). */
    fun fimDoDia(ctx: Context, d: LocalDate): LocalDateTime? = servicos(ctx, d).maxOfOrNull { it.fim }

    fun lerImagem(ctx: Context, d: LocalDate): Bitmap? = ficheiro(ctx, d).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /* ---------- notificação ---------- */

    /** Versão mais pequena para a notificação (as notificações não aceitam imagens muito grandes). */
    private fun paraNotificacao(b: Bitmap): Bitmap {
        val w = 720; val h = (b.height * w.toFloat() / b.width).roundToInt()
        return Bitmap.createScaledBitmap(b, w, h, true).copy(Bitmap.Config.RGB_565, false)
    }

    fun notificar(ctx: Context, d: LocalDate, bs: List<Bloco>, bmp: Bitmap) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        Sons.criarCanal(ctx, TipoSom.ESCALA)
        val prev = resumoTodos(bs)
        val abrir = PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val juntar = juntarAoAlerta(ctx, d)
        val (titulo, texto, id) = if (juntar) {
            // Mesma notificação do alerta das 18h: turno + colegas + previsão.
            val (t, corpo) = Alertas.texto(ctx, d) ?: ("Serviço de amanhã" to "")
            Triple(t, if (corpo.isBlank()) prev else "$corpo\n$prev", d.toEpochDay().toInt())
        } else {
            val quando = if (d == LocalDate.now()) "hoje" else "amanhã"
            Triple("Tempo no teu serviço de $quando", bs.joinToString("\n") { "${it.s.nome} (${hh(it.s.inicio)}–${hh(it.s.fim, saida = true)}): ${resumo(it)}" },
                d.toEpochDay().toInt() + ID_SEGUNDA)
        }
        val b = NotificationCompat.Builder(ctx, Sons.canal(ctx, TipoSom.ESCALA))
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(titulo)
            .setContentText(prev)
            .setStyle(NotificationCompat.BigPictureStyle().bigPicture(paraNotificacao(bmp)).setSummaryText(texto))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(juntar)   // ao juntar ao alerta, não toca outra vez
            .setContentIntent(abrir)
        // Fica na barra e no ecrã bloqueado até carregar em "Entendi".
        val n = Avisos.fixa(b, ctx, id).build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }
}

/** Corre quando houver internet (Wi-Fi ou dados móveis): previsão em texto e imagem para as horas do serviço. */
class PrevisaoWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val d = inputData.getString("dia")?.let { try { LocalDate.parse(it) } catch (e: Exception) { null } } ?: return@withContext Result.success()
        val sv = Previsao.servicos(ctx, d)
        // Folga, ou o serviço já acabou: já não interessa.
        if (sv.isEmpty() || sv.maxOf { it.fim }.isBefore(LocalDateTime.now())) return@withContext Result.success()
        try {
            val blocos = Previsao.obter(ctx, d).filter { it.s.fim.isAfter(LocalDateTime.now()) }
            if (blocos.isEmpty()) return@withContext Result.success()
            val bmp = Previsao.desenhar(d, blocos)
            Previsao.guardar(ctx, d, bmp)
            if (inputData.getBoolean("notificar", true)) Previsao.notificar(ctx, d, blocos, bmp)
            Result.success()
        } catch (e: Exception) {
            // Falhou (ex.: internet fraca): tenta outra vez daqui a pouco, enquanto o serviço não acabar.
            if (sv.maxOf { it.fim }.isBefore(LocalDateTime.now())) Result.success() else Result.retry()
        }
    }
}
