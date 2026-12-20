package pt.tiago.horas

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Muros: uma hora depois do fim do horário previsto, pergunta se as horas foram trabalhadas.
 * "Sim" guarda logo as horas (e o dinheiro a receber); "Alterar horas" abre o dia para corrigir; "Não" tira a previsão do calendário.
 */
object AvisoMuros {
    private const val BASE = 700_000
    fun idNotificacao(d: LocalDate) = BASE + d.toEpochDay().toInt()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    private fun hora(x: String): LocalTime? = try {
        val p = x.trim().split(":"); LocalTime.of(p[0].toInt() % 24, p.getOrNull(1)?.toInt() ?: 0)
    } catch (e: Exception) { null }

    /** Horário previsto (entrada, saída) de cada dia. */
    fun previstos(ctx: Context): Map<LocalDate, Pair<String, String>> {
        val o = try { JSONObject(prefs(ctx).getString("previstoHoras", "{}") ?: "{}") } catch (e: Exception) { return emptyMap() }
        val m = mutableMapOf<LocalDate, Pair<String, String>>()
        o.keys().forEach { k ->
            val d = dataOuNull(k) ?: return@forEach
            val x = o.optJSONObject(k) ?: return@forEach
            val e = x.optString("e"); val s = x.optString("s")
            if (e.isNotBlank() && s.isNotBlank()) m[d] = e to s
        }
        return m
    }

    /** Quando perguntar: uma hora depois da saída prevista. */
    fun quando(d: LocalDate, e: String, s: String): LocalDateTime? {
        val he = hora(e) ?: return null; val hs = hora(s) ?: return null
        var fim = d.atTime(hs)
        if (!hs.isAfter(he)) fim = fim.plusDays(1)
        return fim.plusHours(1)
    }

    private fun pi(ctx: Context, d: LocalDate, i: Intent? = null) =
        PendingIntent.getBroadcast(ctx, idNotificacao(d), i ?: Intent(ctx, AvisoMurosReceiver::class.java).setAction("perguntar"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Tira as perguntas antigas e marca as dos dias previstos que ainda estão para vir. */
    fun reagendar(ctx: Context) {
        if (COLEGAS) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        prefs(ctx).getStringSet("alarmesMuros", emptySet())!!.forEach { k ->
            dataOuNull(k)?.let { am.cancel(pi(ctx, it)) }
        }
        val agora = LocalDateTime.now()
        val marcados = mutableSetOf<String>()
        previstos(ctx).forEach { (d, h) ->
            val q = quando(d, h.first, h.second) ?: return@forEach
            if (!q.isAfter(agora)) return@forEach
            val ms = q.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val p = pi(ctx, d, Intent(ctx, AvisoMurosReceiver::class.java).setAction("perguntar").putExtra("dia", d.toString()))
            try {
                if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p)
            } catch (e: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p)
            }
            marcados += d.toString()
        }
        prefs(ctx).edit().putStringSet("alarmesMuros", marcados).apply()
    }

    /** O dia já tem horas guardadas? (vê a cópia da folha no telemóvel) */
    private fun jaTemHoras(ctx: Context, d: LocalDate): Boolean = try {
        val a = JSONObject(prefs(ctx).getString("cache", "{}") ?: "{}").optJSONArray("dias")
        a != null && (0 until a.length()).any { a.optJSONObject(it)?.optString("data") == d.toString() }
    } catch (e: Exception) { false }

    fun perguntar(ctx: Context, d: LocalDate) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val (e, s) = previstos(ctx)[d] ?: return
        if (jaTemHoras(ctx, d)) return
        Sons.criarCanal(ctx, TipoSom.NOTAS)
        val id = idNotificacao(d)
        val min = periodo(e, s)
        val valor = arred(min / 60.0 * prefs(ctx).getFloat("valorHora", 10f))
        fun abrir(acao: String, codigo: Int) = PendingIntent.getActivity(ctx, codigo,
            Intent(ctx, MainActivity::class.java).putExtra("muros", acao).putExtra("dia", d.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val texto = "Previsto a ${"%02d/%02d/%d".format(d.dayOfMonth, d.monthValue, d.year)} das $e às $s " +
            "(${horasTxt(min)} · ${euros(valor)}).\nTrabalhaste estas horas?"
        val b = NotificationCompat.Builder(ctx, Sons.canal(ctx, TipoSom.NOTAS))
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Muros: trabalhaste as horas previstas?")
            .setContentText(texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(abrir("alterar", id + 2))
            .setOngoing(true)
            .setAutoCancel(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.checkbox_on_background, "Sim, confirmo", abrir("sim", id + 1))
            .addAction(android.R.drawable.ic_menu_edit, "Alterar horas", abrir("alterar", id + 2))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Não fui", abrir("nao", id + 3))
        try { NotificationManagerCompat.from(ctx).notify(id, b.build()) } catch (_: SecurityException) {}
    }
}

class AvisoMurosReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> AvisoMuros.reagendar(ctx)
            "perguntar" -> intent.getStringExtra("dia")?.let { dataOuNull(it) }?.let { AvisoMuros.perguntar(ctx, it) }
        }
    }
}
