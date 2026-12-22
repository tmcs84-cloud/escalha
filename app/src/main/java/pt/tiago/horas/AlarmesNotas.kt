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
import java.time.LocalDate
import java.time.ZoneId

/**
 * Alarmes das notas dados pela própria app (com o som escolhido na app).
 * Os avisos do Google Calendar continuam lá: tocam os dois.
 */
object AlarmesNotas {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    private fun pi(ctx: Context, codigo: Int, i: Intent? = null, criar: Boolean = true): PendingIntent? =
        PendingIntent.getBroadcast(ctx, codigo, i ?: Intent(ctx, NotaAlarmeReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or if (criar) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE)

    /** Tira os alarmes antigos e marca os de todas as notas com hora (só os que ainda estão para vir). */
    fun reagendar(ctx: Context, notas: List<NotaCal>) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        prefs(ctx).getStringSet("alarmesNotas", emptySet())!!.forEach { c ->
            c.toIntOrNull()?.let { codigo -> pi(ctx, codigo, criar = false)?.let { am.cancel(it); it.cancel() } }
        }
        val agora = System.currentTimeMillis()
        val marcados = mutableSetOf<String>()
        for (n in notas) {
            if (!n.daApp) continue  // os eventos do Google Calendar já têm os avisos do próprio calendário
            val h = n.hora ?: continue
            val inicio = n.data.atTime(h).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            for (m in n.avisos) {
                val quando = inicio - m * 60_000L
                if (quando <= agora) continue
                val codigo = (n.id * 31 + m).hashCode()
                val i = Intent(ctx, NotaAlarmeReceiver::class.java)
                    .putExtra("id", n.id).putExtra("texto", n.texto).putExtra("data", n.data.toString())
                    .putExtra("hora", "%02d:%02d".format(h.hour, h.minute)).putExtra("antes", m)
                val p = pi(ctx, codigo, i)!!
                try {
                    if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, p)
                    else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, p)
                } catch (e: SecurityException) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, p)
                }
                marcados.add(codigo.toString())
            }
        }
        prefs(ctx).edit().putStringSet("alarmesNotas", marcados).apply()
    }

    /** Lê as notas do calendário e volta a marcar tudo (usado depois de reiniciar o telemóvel). */
    fun reagendarDoCalendario(ctx: Context) {
        if (!Calendario.temPermissao(ctx)) return
        val hoje = LocalDate.now()
        try { reagendar(ctx, Calendario.ler(ctx, hoje.minusDays(1), hoje.plusYears(1))) } catch (_: Exception) {}
    }

    private fun antesTxt(m: Int) = when {
        m == 0 -> "Agora"
        m % 10080 == 0 -> "Daqui a ${m / 10080} semana" + if (m / 10080 > 1) "s" else ""
        m % 1440 == 0 -> if (m == 1440) "Amanhã" else "Daqui a ${m / 1440} dias"
        m % 60 == 0 -> "Daqui a ${m / 60} h"
        else -> "Daqui a $m min"
    }

    fun mostrar(ctx: Context, i: Intent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        Sons.criarCanal(ctx, TipoSom.NOTAS)
        val texto = i.getStringExtra("texto") ?: return
        val data = i.getStringExtra("data")?.let { dataOuNull(it) }
        val hora = i.getStringExtra("hora") ?: ""
        val antes = i.getIntExtra("antes", 0)
        val titulo = texto.lines().first()
        val quando = (data?.let { "%02d/%02d".format(it.dayOfMonth, it.monthValue) } ?: "") + " às $hora"
        val abrir = PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val corpo = "${antesTxt(antes)}: $quando" + texto.lines().drop(1).joinToString("\n").let { if (it.isBlank()) "" else "\n$it" }
        val id = (i.getLongExtra("id", 0) * 31 + antes).hashCode()
        val b = NotificationCompat.Builder(ctx, Sons.canal(ctx, TipoSom.NOTAS))
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(titulo)
            .setContentText(corpo)
            .setStyle(NotificationCompat.BigTextStyle().bigText(corpo))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(abrir)
        // Fica na barra e no ecrã bloqueado até carregar em "Entendi".
        val n = Avisos.fixa(b, ctx, id, android.R.drawable.ic_popup_reminder).build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }
}

class NotaAlarmeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            AlarmesNotas.reagendarDoCalendario(ctx)
        } else AlarmesNotas.mostrar(ctx, intent)
    }
}
