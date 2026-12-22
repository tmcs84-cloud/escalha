package pt.tiago.horas

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File

/**
 * As notificações da app ficam na barra e no ecrã bloqueado até se carregar em "Entendi".
 * Não são "ongoing", porque muitos telemóveis não contam essas no símbolo do ícone da app.
 * Se forem limpas sem carregar no botão, voltam a aparecer iguais e sem som.
 */
object Avisos {
    /** Botão "Entendi" que tira a notificação com este id. */
    fun entendi(ctx: Context, id: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, id, Intent(ctx, EntendiReceiver::class.java).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Deixa a notificação presa (volta se for limpa) e visível com o telemóvel bloqueado, com o botão "Entendi". */
    fun fixa(b: NotificationCompat.Builder, ctx: Context, id: Int, icone: Int, imagem: Bitmap? = null): NotificationCompat.Builder =
        prende(b.addAction(android.R.drawable.checkbox_on_background, "Entendi", entendi(ctx, id)), ctx, id, icone, imagem)

    /** O mesmo, sem o botão "Entendi" (para avisos que já têm os seus botões). */
    fun prende(b: NotificationCompat.Builder, ctx: Context, id: Int, icone: Int, imagem: Bitmap? = null): NotificationCompat.Builder {
        b.setAutoCancel(false).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        guardarImagem(ctx, id, imagem)
        return b.setDeleteIntent(apagada(ctx, id, dados(b, id, icone)))
    }

    fun tirar(ctx: Context, id: Int) {
        NotificationManagerCompat.from(ctx).cancel(id)
        ficheiro(ctx, id).delete()
    }

    /* ---------- voltar a pôr ---------- */

    private fun apagada(ctx: Context, id: Int, dados: Bundle): PendingIntent =
        PendingIntent.getBroadcast(ctx, id, Intent(ctx, ReporReceiver::class.java).putExtra("aviso", dados),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** O que é preciso para fazer a notificação outra vez (a imagem vai à parte, num ficheiro). */
    private fun dados(b: NotificationCompat.Builder, id: Int, icone: Int): Bundle {
        val n = b.build()
        val x = n.extras
        return Bundle().apply {
            putInt("id", id)
            putInt("icone", icone)
            putString("canal", NotificationCompat.getChannelId(n))
            putString("titulo", x.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString())
            putString("texto", x.getCharSequence(NotificationCompat.EXTRA_TEXT)?.toString())
            putString("longo", (x.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT)
                ?: x.getCharSequence(NotificationCompat.EXTRA_SUMMARY_TEXT))?.toString())
            putString("categoria", n.category)
            putParcelable("abrir", n.contentIntent)
            val botoes = (0 until NotificationCompat.getActionCount(n)).mapNotNull { NotificationCompat.getAction(n, it) }
            putInt("botoes", botoes.size)
            botoes.forEachIndexed { i, a ->
                putString("botao$i", a.title?.toString())
                putParcelable("acao$i", a.actionIntent)
            }
        }
    }

    @Suppress("DEPRECATION")
    fun repor(ctx: Context, d: Bundle) {
        val id = d.getInt("id")
        val canal = d.getString("canal") ?: return
        // Mudou o som entretanto: o canal antigo já não existe.
        if (ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(canal) == null) return
        val longo = d.getString("longo")
        val imagem = ficheiro(ctx, id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        val b = NotificationCompat.Builder(ctx, canal)
            .setSmallIcon(d.getInt("icone"))
            .setContentTitle(d.getString("titulo"))
            .setContentText(d.getString("texto"))
            .setStyle(if (imagem != null) NotificationCompat.BigPictureStyle().bigPicture(imagem).setSummaryText(longo)
                else NotificationCompat.BigTextStyle().bigText(longo))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(d.getString("categoria"))
            .setContentIntent(d.getParcelable<PendingIntent>("abrir"))
            .setAutoCancel(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setDeleteIntent(apagada(ctx, id, d))
        for (i in 0 until d.getInt("botoes"))
            b.addAction(android.R.drawable.checkbox_on_background, d.getString("botao$i"), d.getParcelable<PendingIntent>("acao$i"))
        try { NotificationManagerCompat.from(ctx).notify(id, b.build()) } catch (_: SecurityException) {}
    }

    private fun ficheiro(ctx: Context, id: Int) = File(File(ctx.cacheDir, "avisos").apply { mkdirs() }, "$id.png")

    private fun guardarImagem(ctx: Context, id: Int, imagem: Bitmap?) {
        val f = ficheiro(ctx, id)
        // Imagens de avisos com mais de 3 dias já não servem.
        f.parentFile?.listFiles()?.forEach { if (it.lastModified() < System.currentTimeMillis() - 3 * 86_400_000L) it.delete() }
        if (imagem == null) { f.delete(); return }
        try { f.outputStream().use { imagem.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: Exception) { f.delete() }
    }
}

/** Carregou em "Entendi": a notificação sai. */
class EntendiReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getIntExtra("id", Int.MIN_VALUE)
        if (id != Int.MIN_VALUE) Avisos.tirar(ctx, id)
    }
}

/** A notificação foi limpa sem carregar no botão: volta a aparecer, sem som. */
class ReporReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        intent.getBundleExtra("aviso")?.let { Avisos.repor(ctx, it) }
    }
}
