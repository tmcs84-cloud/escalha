package pt.tiago.horas

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * As notificações da app ficam na barra e no ecrã bloqueado até se carregar em "Entendi".
 */
object Avisos {
    /** Botão "Entendi" que tira a notificação com este id. */
    fun entendi(ctx: Context, id: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, id, Intent(ctx, EntendiReceiver::class.java).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Deixa a notificação fixa (não sai ao tocar nem ao limpar) e visível com o telemóvel bloqueado. */
    fun fixa(b: NotificationCompat.Builder, ctx: Context, id: Int): NotificationCompat.Builder = b
        .setOngoing(true)
        .setAutoCancel(false)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .addAction(android.R.drawable.checkbox_on_background, "Entendi", entendi(ctx, id))

    fun tirar(ctx: Context, id: Int) = NotificationManagerCompat.from(ctx).cancel(id)
}

/** Carregou em "Entendi": a notificação sai. */
class EntendiReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getIntExtra("id", Int.MIN_VALUE)
        if (id != Int.MIN_VALUE) Avisos.tirar(ctx, id)
    }
}
