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
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Lista de tarefas: cada tarefa tem um visto (feita) e, se quiseres, um alarme com som.
 * Fica no telemóvel (preferência "tarefas") e vai também para a folha, como os dados da GNR,
 * para se recuperar se a app for apagada e instalada de novo.
 */
data class Tarefa(
    val id: Long,
    val texto: String,
    val feita: Boolean = false,
    /** Dia e hora do alarme (null = sem alarme). */
    val alarme: LocalDateTime? = null,
    val criada: Long = System.currentTimeMillis()
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("texto", texto).put("feita", feita)
        .put("alarme", alarme?.toString() ?: "").put("criada", criada)

    companion object {
        fun from(o: JSONObject) = Tarefa(
            id = o.optLong("id"),
            texto = o.optString("texto"),
            feita = o.optBoolean("feita"),
            alarme = o.optString("alarme").takeIf { it.isNotBlank() }?.let {
                try { LocalDateTime.parse(it) } catch (_: Exception) { null }
            },
            criada = o.optLong("criada")
        )
    }
}

object Tarefas {
    const val CHAVE = "tarefas"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    fun ler(ctx: Context): List<Tarefa> = ler(prefs(ctx).getString(CHAVE, null))

    fun ler(s: String?): List<Tarefa> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { Tarefa.from(a.getJSONObject(it)) }.filter { it.texto.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    fun gravar(ctx: Context, l: List<Tarefa>) {
        prefs(ctx).edit().putString(CHAVE, JSONArray(l.map { it.json() }).toString()).commit()
        reagendar(ctx, l)
    }

    fun marcarFeita(ctx: Context, id: Long) {
        gravar(ctx, ler(ctx).map { if (it.id == id) it.copy(feita = true) else it })
        NotificationManagerCompat.from(ctx).cancel(codigo(id))
    }

    private fun codigo(id: Long) = ("tarefa$id").hashCode()

    private fun pi(ctx: Context, codigo: Int, i: Intent? = null, criar: Boolean = true): PendingIntent? =
        PendingIntent.getBroadcast(ctx, codigo, i ?: Intent(ctx, TarefaAlarmeReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or if (criar) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE)

    /** Tira os alarmes antigos e marca os das tarefas por fazer que ainda estão para vir. */
    fun reagendar(ctx: Context, l: List<Tarefa> = ler(ctx)) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        prefs(ctx).getStringSet("alarmesTarefas", emptySet())!!.forEach { c ->
            c.toIntOrNull()?.let { cod -> pi(ctx, cod, criar = false)?.let { am.cancel(it); it.cancel() } }
        }
        val agora = System.currentTimeMillis()
        val marcados = mutableSetOf<String>()
        for (t in l) {
            if (t.feita) continue
            val quando = t.alarme?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: continue
            if (quando <= agora) continue
            val cod = codigo(t.id)
            val i = Intent(ctx, TarefaAlarmeReceiver::class.java).setAction("tocar")
                .putExtra("id", t.id).putExtra("texto", t.texto)
            val p = pi(ctx, cod, i)!!
            try {
                if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, p)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, p)
            } catch (e: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, p)
            }
            marcados.add(cod.toString())
        }
        prefs(ctx).edit().putStringSet("alarmesTarefas", marcados).apply()
    }

    fun mostrar(ctx: Context, i: Intent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val id = i.getLongExtra("id", 0)
        // Se entretanto ficou feita ou foi apagada, não toca.
        val t = ler(ctx).firstOrNull { it.id == id } ?: return
        if (t.feita) return
        Sons.criarCanal(ctx, TipoSom.TAREFAS)
        val abrir = PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).putExtra("abrirTarefas", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val feito = PendingIntent.getBroadcast(ctx, codigo(id) + 1,
            Intent(ctx, TarefaAlarmeReceiver::class.java).setAction("feito").putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(ctx, Sons.canal(ctx, TipoSom.TAREFAS))
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Tarefa: ${t.texto.lines().first()}")
            .setContentText(t.texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(t.texto))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(abrir)
            .addAction(android.R.drawable.checkbox_on_background, "Feito ✓", feito)
        // Fica na barra e no ecrã bloqueado até carregar em "Entendi" (ou "Feito").
        val n = Avisos.fixa(b, ctx, codigo(id), android.R.drawable.ic_popup_reminder).build()
        try { NotificationManagerCompat.from(ctx).notify(codigo(id), n) } catch (_: SecurityException) {}
    }
}

class TarefaAlarmeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Tarefas.reagendar(ctx)
            "feito" -> Tarefas.marcarFeita(ctx, intent.getLongExtra("id", 0))
            else -> Tarefas.mostrar(ctx, intent)
        }
    }
}
