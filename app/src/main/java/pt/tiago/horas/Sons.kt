package pt.tiago.horas

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri

/**
 * Sons dos avisos da app, cada tipo com o seu canal: "escala" (alerta das 18h) e "notas" (alarmes das notas).
 * O Android não deixa mudar o som de um canal, por isso ao escolher outro som cria-se um canal novo.
 */
enum class TipoSom(val chaveCanal: String, val chaveSom: String, val base: String, val nome: String, val descricao: String) {
    ESCALA("canalEscala", "somEscala", "escala", "Serviço do dia seguinte", "Às 18h da véspera: turno e colegas da GNR"),
    NOTAS("canalNotas", "somNotas", "notas", "Alarmes das notas", "Avisos das notas do dia"),
    TAREFAS("canalTarefas", "somTarefas", "tarefas", "Alarmes das tarefas", "Avisos das tarefas por fazer")
}

object Sons {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    fun canal(ctx: Context, t: TipoSom): String = prefs(ctx).getString(t.chaveCanal, t.base) ?: t.base

    fun somEscolhido(ctx: Context, t: TipoSom): Uri? = prefs(ctx).getString(t.chaveSom, null)?.let { Uri.parse(it) }

    fun nomeSom(ctx: Context, t: TipoSom): String = somEscolhido(ctx, t)?.let {
        try { RingtoneManager.getRingtone(ctx, it)?.getTitle(ctx) } catch (e: Exception) { null }
    } ?: "Som normal das notificações"

    fun criarCanal(ctx: Context, t: TipoSom) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val id = canal(ctx, t)
        if (nm.getNotificationChannel(id) == null) {
            val ch = NotificationChannel(id, t.nome, NotificationManager.IMPORTANCE_HIGH).apply { description = t.descricao }
            somEscolhido(ctx, t)?.let { ch.setSound(it, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()) }
            nm.createNotificationChannel(ch)
        }
    }

    fun mudarSom(ctx: Context, t: TipoSom, som: Uri?) {
        ctx.getSystemService(NotificationManager::class.java).deleteNotificationChannel(canal(ctx, t))
        prefs(ctx).edit()
            .putString(t.chaveCanal, t.base + "_" + System.currentTimeMillis())
            .apply { if (som == null) remove(t.chaveSom) else putString(t.chaveSom, som.toString()) }
            .apply()
        criarCanal(ctx, t)
    }
}
