package pt.tiago.horas

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Aviso de versão nova, só à ordem do Tiago.
 * A app lê o ficheiro aviso.json do espaço público da Escalha de 3 em 3 horas (e quando se abre).
 * Só há notificação se "versao" for maior do que o versionCode instalado, e uma vez por cada aviso:
 * para repetir o aviso da mesma versão, aumentar "envio".
 * Publicar uma versão NÃO avisa ninguém: é preciso mudar o aviso.json.
 */
object NovaVersao {
    private const val FICHEIRO = "https://raw.githubusercontent.com/tmcs84-cloud/escalha/main/aviso.json"
    private const val CANAL = "nova_versao"
    private const val ID = 900_001

    // Os endereços estão fixos na app: o ficheiro do aviso não os pode mudar.
    private val APK = if (COLEGAS) "https://github.com/tmcs84-cloud/escalha/releases/download/escalha/Escalha.apk"
        else "https://github.com/tmcs84-cloud/Despesas-ponte/releases/download/horas/ControloHoras.apk"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("novaVersao", Context.MODE_PRIVATE)

    private fun rede() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Deixa marcada a verificação de 3 em 3 horas (mantém-se depois de reiniciar o telemóvel). */
    fun agendar(ctx: Context) {
        val p = PeriodicWorkRequestBuilder<NovaVersaoWorker>(3, TimeUnit.HOURS).setConstraints(rede()).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("nova-versao", ExistingPeriodicWorkPolicy.KEEP, p)
    }

    /** Verifica já (ao abrir a app). */
    fun verificarJa(ctx: Context) {
        val p = OneTimeWorkRequestBuilder<NovaVersaoWorker>().setConstraints(rede()).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("nova-versao-ja", ExistingWorkPolicy.KEEP, p)
    }

    /** A app foi atualizada: o aviso antigo já não interessa. */
    fun atualizada(ctx: Context) = Avisos.tirar(ctx, ID)

    /** Lê o aviso e, se for para uma versão mais nova do que esta, mostra-o. */
    fun verificar(ctx: Context) {
        val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
        val txt = http.newCall(Request.Builder().url(FICHEIRO).header("Cache-Control", "no-cache").build()).execute().use { r ->
            if (!r.isSuccessful) return
            r.body?.string() ?: return
        }
        val o = JSONObject(txt).optJSONObject(if (COLEGAS) "escalha" else "horas") ?: return
        val versao = o.optInt("versao")
        if (versao <= BuildConfig.VERSION_CODE) return
        val chave = "$versao/${o.optInt("envio", 1)}"
        if (prefs(ctx).getString("mostrado", "") == chave) return
        if (mostrar(ctx, o.optString("nome"), o.optString("texto"))) prefs(ctx).edit().putString("mostrado", chave).apply()
    }

    private fun mostrar(ctx: Context, nome: String, texto: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CANAL, "Nova versão da app", NotificationManager.IMPORTANCE_HIGH))
        val app = ctx.getString(R.string.app_name)
        val corpo = (if (texto.isBlank()) "" else "O que mudou:\n$texto\n\n") +
            "Carrega em \"Instalar\", abre o ficheiro descarregado e instala por cima, sem desinstalar a antiga."
        val instalar = PendingIntent.getActivity(ctx, ID,
            Intent(Intent.ACTION_VIEW, Uri.parse(APK)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val icone = android.R.drawable.stat_sys_download_done
        val b = NotificationCompat.Builder(ctx, CANAL)
            .setSmallIcon(icone)
            .setContentTitle("Nova versão da app $app" + if (nome.isBlank()) "" else " ($nome)")
            .setContentText(corpo)
            .setStyle(NotificationCompat.BigTextStyle().bigText(corpo))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(instalar)
            .addAction(icone, "Instalar", instalar)
        return try { NotificationManagerCompat.from(ctx).notify(ID, Avisos.fixa(b, ctx, ID, icone).build()); true }
        catch (_: SecurityException) { false }
    }
}

class NovaVersaoWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Falhou (ex.: internet fraca): fica para a próxima verificação.
        try { NovaVersao.verificar(applicationContext) } catch (_: Exception) {}
        Result.success()
    }
}
