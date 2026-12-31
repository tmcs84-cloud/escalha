package pt.tiago.horas

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Despertador dos turnos: toca sem parar (volume dos alarmes) até se carregar em "Parar".
 * Cada turno (1, 2, 3) tem a sua hora de relógio, escolhida pela pessoa, porque a hora a que se entra
 * pode não ser a da escala. Ex.: turno 1 (00h–08h) com alarme às 22:00 toca na véspera.
 * Os outros serviços (outro horário, gratificado, tribunal) tocam uns minutos antes do início.
 */
object AlarmesTurno {
    const val CHAVE = "alarmesTurnos"
    const val TOCAR = "pt.tiago.horas.ALARME_TURNO"
    val HORAS_BASE = mapOf("1" to "22:00", "2" to "07:00", "3" to "15:00")

    data class Conf(
        val ligado: Map<String, Boolean> = emptyMap(),
        val hora: Map<String, String> = HORAS_BASE,
        val outros: Boolean = false,
        val minutosOutros: Int = 60
    )

    data class Toque(val quando: LocalDateTime, val nome: String, val inicio: LocalDateTime)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    fun ler(ctx: Context): Conf {
        val o = try { JSONObject(prefs(ctx).getString(CHAVE, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        return Conf(
            ligado = HORAS_BASE.keys.associateWith { o.optBoolean("on$it") },
            hora = HORAS_BASE.mapValues { (n, base) -> o.optString("h$n").takeIf { hora(it) != null } ?: base },
            outros = o.optBoolean("outros"),
            minutosOutros = o.optInt("min", 60)
        )
    }

    fun gravar(ctx: Context, c: Conf) {
        val o = JSONObject().put("outros", c.outros).put("min", c.minutosOutros)
        HORAS_BASE.keys.forEach { o.put("on$it", c.ligado[it] == true).put("h$it", c.hora[it]) }
        prefs(ctx).edit().putString(CHAVE, o.toString()).apply()
        agendar(ctx)
    }

    private fun hora(x: String): LocalTime? = try { LocalTime.parse(x) } catch (_: Exception) { null }

    /** A última vez que o relógio marca [h] antes de [inicio] (pode ser na véspera). */
    fun antesDe(inicio: LocalDateTime, h: LocalTime): LocalDateTime {
        val q = inicio.toLocalDate().atTime(h)
        return if (q.isBefore(inicio)) q else q.minusDays(1)
    }

    /** Todos os toques dos próximos dias, por ordem. */
    fun toques(ctx: Context, c: Conf = ler(ctx)): List<Toque> {
        val resp = respostas(ctx)
        if (!c.outros && c.ligado.values.none { it } && resp.length() == 0) return emptyList()
        Codigos.carregar(ctx)
        val hoje = LocalDate.now()
        val out = mutableListOf<Toque>()
        fun outro(nome: String, d: LocalDate, e: String) {
            val ini = hora(e)?.let { d.atTime(it) } ?: return
            // A hora escolhida para esse dia manda; "-" = sem alarme nesse dia.
            val r = resp.optString(chaveDia(d, e))
            if (r == SEM) return
            hora(r)?.let { h -> out += Toque(antesDe(ini, h), nome, ini); return }
            if (!c.outros) return
            out += Toque(ini.minusMinutes(c.minutosOutros.toLong()), nome, ini)
        }
        for (i in 0L..45L) {
            val d = hoje.plusDays(i)
            Alertas.lerTurno(ctx, d)?.takeIf { it.trabalha }?.let { t ->
                val n = Regex("""^(?:PO|AT)([123])$""").find(Codigos.slot(t.codigo))?.groupValues?.get(1)
                if (n == null) outro(t.codigo, d, t.entrada)
                else if (c.ligado[n] == true) {
                    var ini = d.atTime(hora(t.entrada) ?: LocalTime.of((n.toInt() - 1) * 8, 0))
                    // Turno 1 com entrada mudada para a noite (ex.: 23:00): é a noite da véspera.
                    if (n == "1" && ini.hour >= 12) ini = ini.minusDays(1)
                    out += Toque(antesDe(ini, hora(c.hora.getValue(n))!!), "Turno $n (${t.codigo})", ini)
                }
            }
            Alertas.extras(ctx, d).forEach { (tipo, e, _) -> outro(tipo, d, e) }
        }
        return out.sortedBy { it.quando }
    }

    /* ---------- horários diferentes dos turnos 1, 2 e 3: a hora do alarme pergunta-se ---------- */

    const val CHAVE_DIAS = "alarmesDias"
    const val SEM = "-"

    private fun chaveDia(d: LocalDate, entrada: String) = "$d|$entrada"

    private fun respostas(ctx: Context): JSONObject =
        try { JSONObject(prefs(ctx).getString(CHAVE_DIAS, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    /** Um horário por perguntar: os mesmos turnos juntam-se numa só pergunta; cada gratificado tem a sua. */
    data class Pergunta(val nome: String, val entrada: String, val saida: String, val dias: List<LocalDate>, val hora: String, val ligado: Boolean)

    /**
     * Serviços a partir de hoje com horário diferente dos turnos 1, 2 e 3.
     * soPorResponder: deixa de fora os dias em que a hora do alarme já foi escolhida.
     */
    fun perguntas(ctx: Context, soPorResponder: Boolean, serve: (dia: LocalDate, extra: String?) -> Boolean = { _, _ -> true }): List<Pergunta> {
        Codigos.carregar(ctx)
        val resp = respostas(ctx)
        val c = ler(ctx)
        val agora = LocalDateTime.now()
        // A última hora escolhida para a mesma entrada serve de sugestão; senão, 1 hora antes.
        val anterior = mutableMapOf<String, String>()
        resp.keys().asSequence().toList().sorted().forEach { k -> if (resp.optString(k) != SEM) anterior[k.substringAfter("|")] = resp.optString(k) }
        val turnos = mutableListOf<Pergunta>(); val extras = mutableListOf<Pergunta>()
        fun ver(d: LocalDate, nome: String, e: String, s: String, extra: String?) {
            val h = hora(e) ?: return
            if (!d.atTime(h).isAfter(agora) || !serve(d, extra)) return
            val r = resp.optString(chaveDia(d, e))
            if (soPorResponder && r.isNotBlank()) return
            val sug = hora(r)?.toString() ?: anterior[e] ?: h.minusHours(1).toString()
            (if (extra == null) turnos else extras) += Pergunta(nome, e, s, listOf(d), sug,
                if (r.isNotBlank()) r != SEM else soPorResponder || c.outros)
        }
        for (i in 0L..62L) {
            val d = LocalDate.now().plusDays(i)
            Alertas.lerTurno(ctx, d)?.takeIf { it.trabalha }?.let { t ->
                if (!Regex("""^(?:PO|AT)[123]$""").matches(Codigos.slot(t.codigo))) ver(d, t.codigo, t.entrada, t.saida, null)
            }
            Alertas.extras(ctx, d).forEach { (tipo, e, s) ->
                val local = Alertas.detalheExtra(ctx, d, tipo).first
                ver(d, if (local.isBlank()) tipo else "$tipo · $local", e, s, tipo)
            }
        }
        val juntos = turnos.groupBy { it.copy(dias = emptyList()) }.map { (p, l) -> p.copy(dias = l.flatMap { it.dias }) }
        return (juntos + extras).sortedBy { it.dias.first() }
    }

    fun responder(ctx: Context, l: List<Pergunta>) {
        val o = respostas(ctx)
        // Os dias que já passaram há mais de 2 meses deixam de interessar.
        val limite = LocalDate.now().minusDays(60).toString()
        o.keys().asSequence().toList().filter { it < limite }.forEach { o.remove(it) }
        l.forEach { p -> p.dias.forEach { d -> o.put(chaveDia(d, p.entrada), if (p.ligado) p.hora else SEM) } }
        prefs(ctx).edit().putString(CHAVE_DIAS, o.toString()).apply()
        agendar(ctx)
    }

    fun proximo(ctx: Context, c: Conf = ler(ctx)): Toque? {
        val agora = LocalDateTime.now()
        return toques(ctx, c).firstOrNull { it.quando.isAfter(agora) }
    }

    /** Marca só o próximo; ao tocar, marca-se o seguinte. */
    fun agendar(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val base = Intent(ctx, AlarmeTurnoReceiver::class.java).setAction(TOCAR)
        val t = proximo(ctx)
        if (t == null) {
            PendingIntent.getBroadcast(ctx, 5, base, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it) }
            return
        }
        val pi = PendingIntent.getBroadcast(ctx, 5, base.putExtra("quando", t.quando.toString()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val ms = t.quando.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val abrir = PendingIntent.getActivity(ctx, 8_000_001, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try { am.setAlarmClock(AlarmManager.AlarmClockInfo(ms, abrir), pi) }
        catch (_: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi) }
    }

    /* ---------- som ---------- */

    fun som(ctx: Context): Uri? = prefs(ctx).getString("somAlarmeTurno", null)?.let { Uri.parse(it) }

    fun mudarSom(ctx: Context, u: Uri?) {
        prefs(ctx).edit().apply { if (u == null) remove("somAlarmeTurno") else putString("somAlarmeTurno", u.toString()) }.apply()
    }

    fun nomeSom(ctx: Context): String = som(ctx)?.let {
        try { RingtoneManager.getRingtone(ctx, it)?.getTitle(ctx) } catch (_: Exception) { null }
    } ?: "Som normal dos alarmes"

    fun tocarJa(ctx: Context, nome: String, detalhe: String) {
        ContextCompat.startForegroundService(ctx, Intent(ctx, AlarmeService::class.java)
            .putExtra("nome", nome).putExtra("detalhe", detalhe))
    }
}

class AlarmeTurnoReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        try {
            val q = try { LocalDateTime.parse(intent.getStringExtra("quando")) } catch (_: Exception) { null }
            // Só toca se o serviço ainda existir (pode ter mudado entretanto).
            val t = if (q == null) null else AlarmesTurno.toques(ctx).firstOrNull { it.quando == q }
            if (t != null) AlarmesTurno.tocarJa(ctx, t.nome,
                "Na escala: ${Alertas.tituloDia(t.inicio.toLocalDate())}, às ${Previsao.hh(t.inicio)}")
        } finally {
            AlarmesTurno.agendar(ctx)
        }
    }
}

/** Toca o som em ciclo e vibra, até "Parar" (ou 10 minutos, para não gastar a bateria). */
class AlarmeService : Service() {
    companion object {
        const val PARAR = "pt.tiago.horas.PARAR_ALARME"
        private const val CANAL = "alarme_turno"
        private const val ID = 900_002
        private const val ID_PERDIDO = 900_003
        private const val MAXIMO = 10 * 60_000L

        /** O que está a tocar (nome, detalhe); null = nada. */
        var aTocar by mutableStateOf<Pair<String, String>?>(null)
            private set

        fun parar(ctx: Context) { ctx.stopService(Intent(ctx, AlarmeService::class.java)) }
    }

    private var leitor: MediaPlayer? = null
    private var acordado: PowerManager.WakeLock? = null
    private val relogio = Handler(Looper.getMainLooper())
    private val desistir = Runnable { perdido(); stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == PARAR) { stopSelf(); return START_NOT_STICKY }
        val nome = intent.getStringExtra("nome") ?: "Turno"
        val detalhe = intent.getStringExtra("detalhe") ?: ""
        aTocar = nome to detalhe
        val n = notificacao(nome, detalhe)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, n)
        NotificationManagerCompat.from(this).cancel(ID_PERDIDO)
        if (acordado == null) acordado = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "horas:alarme").apply { acquire(MAXIMO + 5_000) }
        tocar()
        vibrar()
        relogio.removeCallbacks(desistir)
        relogio.postDelayed(desistir, MAXIMO)
        return START_NOT_STICKY
    }

    private fun canal() {
        val ch = NotificationChannel(CANAL, "Alarme dos turnos", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Toca até carregares em Parar"
            setSound(null, null)          // o som é tocado pelo serviço, em ciclo
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun notificacao(nome: String, detalhe: String): Notification {
        canal()
        val abrir = PendingIntent.getActivity(this, 8_000_002,
            Intent(this, AlarmeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val parar = PendingIntent.getService(this, 8_000_003,
            Intent(this, AlarmeService::class.java).setAction(PARAR),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("⏰ $nome")
            .setContentText(detalhe)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(abrir)
            .setFullScreenIntent(abrir, true)
            .setDeleteIntent(parar)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Parar", parar)
            .build()
    }

    private fun tocar() {
        leitor?.release(); leitor = null
        val sons = listOfNotNull(AlarmesTurno.som(this),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        // Se um som já não existir (ex.: foi apagado), passa ao seguinte.
        for (u in sons) {
            val m = MediaPlayer()
            try {
                m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                m.setDataSource(this, u)
                m.isLooping = true
                m.prepare()
                m.start()
                leitor = m
                return
            } catch (_: Exception) { m.release() }
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrar() {
        try {
            (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 700, 600), 0),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        } catch (_: Exception) {}
    }

    /** Tocou 10 minutos sem ninguém parar: fica o aviso na barra, sem som. */
    private fun perdido() {
        val (nome, detalhe) = aTocar ?: return
        val n = NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("O alarme tocou e ninguém o parou: $nome")
            .setContentText(detalhe).setSilent(true).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, 8_000_001, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        try { NotificationManagerCompat.from(this).notify(ID_PERDIDO, n) } catch (_: SecurityException) {}
    }

    @Suppress("DEPRECATION")
    override fun onDestroy() {
        relogio.removeCallbacks(desistir)
        leitor?.release(); leitor = null
        try { (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel() } catch (_: Exception) {}
        acordado?.let { if (it.isHeld) it.release() }; acordado = null
        aTocar = null
        super.onDestroy()
    }
}
