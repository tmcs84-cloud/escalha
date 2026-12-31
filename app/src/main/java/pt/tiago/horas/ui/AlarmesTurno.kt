package pt.tiago.horas.ui

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import pt.tiago.horas.Alertas
import pt.tiago.horas.AlarmesTurno

private val TURNOS = listOf("1" to "00h às 08h", "2" to "08h às 16h", "3" to "16h às 24h")

/** Escolher, para cada turno, se há alarme e a que horas toca. Fica logo guardado. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DialogoAlarmesTurno(fechar: () -> Unit) {
    val ctx = LocalContext.current
    var c by remember { mutableStateOf(AlarmesTurno.ler(ctx)) }
    var nomeSom by remember { mutableStateOf(AlarmesTurno.nomeSom(ctx)) }
    fun mudar(n: AlarmesTurno.Conf) { c = n; AlarmesTurno.gravar(ctx, n) }
    val escolherSom = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            val u: Uri? = if (Build.VERSION.SDK_INT >= 33) r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                else @Suppress("DEPRECATION") r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            AlarmesTurno.mudarSom(ctx, u)
            nomeSom = AlarmesTurno.nomeSom(ctx)
        }
    }
    var diferentes by remember { mutableStateOf<List<AlarmesTurno.Pergunta>?>(null) }
    diferentes?.let { l -> DialogoPerguntarAlarmes(l, "Alarme dos outros serviços") { diferentes = null } }
    val pequeno = MaterialTheme.typography.bodySmall
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Alarme dos turnos") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Liga o turno e escolhe a hora a que queres o alarme. Toca nos dias em que tens esse turno, até carregares em Parar.", style = pequeno)
                TURNOS.forEach { (n, horas) ->
                    val on = c.ligado[n] == true
                    val h = c.hora.getValue(n)
                    // No turno 1 a hora escolhida é quase sempre da noite anterior: diz-se sempre em que dia toca.
                    val inicio = java.time.LocalDate.now().atTime((n.toInt() - 1) * 8, 0)
                    val vespera = AlarmesTurno.antesDe(inicio, java.time.LocalTime.parse(h)).toLocalDate() != inicio.toLocalDate()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Turno $n", fontWeight = FontWeight.Bold)
                            Text(horas, style = pequeno)
                            Text(if (on) (if (vespera) "Toca na véspera" else "Toca no próprio dia") else "Desligado", style = pequeno,
                                color = if (on) CorPago else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BotaoHora("Alarme", h, Modifier.width(100.dp)) { x ->
                            if (x.isNotBlank()) mudar(c.copy(hora = c.hora + (n to x), ligado = c.ligado + (n to true)))
                        }
                        Switch(on, { mudar(c.copy(ligado = c.ligado + (n to it))) })
                    }
                    HorizontalDivider()
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Outros serviços", fontWeight = FontWeight.Bold)
                        Text("Outro horário, gratificado e tribunal", style = pequeno)
                    }
                    Switch(c.outros, { mudar(c.copy(outros = it)) })
                }
                if (c.outros) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30 to "30 min antes", 60 to "1 h antes", 90 to "1 h 30 antes", 120 to "2 h antes").forEach { (m, r) ->
                        FilterChip(selected = c.minutosOutros == m, onClick = { mudar(c.copy(minutosOutros = m)) }, label = { Text(r) })
                    }
                }
                TextButton(onClick = { diferentes = AlarmesTurno.perguntas(ctx, soPorResponder = false) }) { Text("Escolher a hora, serviço a serviço") }
                HorizontalDivider()
                val p = remember(c, diferentes) { AlarmesTurno.proximo(ctx, c) }
                Text(
                    if (p != null) "Próximo alarme: ${Alertas.tituloDia(p.quando.toLocalDate())}, às %02d:%02d · ${p.nome}".format(p.quando.hour, p.quando.minute)
                    else if (c.outros || c.ligado.values.any { it }) "Não há nenhum destes turnos marcado nos próximos dias."
                    else "Nenhum alarme ligado.",
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(onClick = {
                    escolherSom.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Som do alarme dos turnos")
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, AlarmesTurno.som(ctx)))
                }) { Text("Som: $nomeSom") }
                TextButton(onClick = { AlarmesTurno.tocarJa(ctx, "Experiência do alarme", "É assim que o alarme toca.") }) { Text("Experimentar agora") }
                // O que no telemóvel pode impedir o alarme de se ouvir ou de se ver.
                val nm = ctx.getSystemService(NotificationManager::class.java)
                if (ctx.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0)
                    Text("⚠️ O volume dos alarmes do telemóvel está a zero: não se vai ouvir.", color = CorPorPagar, style = pequeno)
                if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled())
                    TextButton(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                    }) { Text("⚠️ Autorizar as notificações, para veres o botão Parar", color = CorPorPagar) }
                if (Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent())
                    TextButton(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}")))
                    }) { Text("⚠️ Autorizar o alarme em ecrã inteiro", color = CorPorPagar) }
            }
        },
        confirmButton = { TextButton(onClick = fechar) { Text("Pronto") } }
    )
}

/** Uma linha por cada horário diferente dos turnos 1, 2 e 3: a hora do alarme, ou sem alarme. */
@Composable
internal fun DialogoPerguntarAlarmes(inicial: List<AlarmesTurno.Pergunta>, titulo: String, fechar: () -> Unit) {
    val ctx = LocalContext.current
    var l by remember(inicial) { mutableStateOf(inicial) }
    val pequeno = MaterialTheme.typography.bodySmall
    AlertDialog(
        // Carregar fora não fecha, para a pergunta não se perder sem querer.
        onDismissRequest = {},
        title = { Text(titulo) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (l.isEmpty()) "Não há serviços marcados com horário diferente dos turnos 1, 2 e 3."
                    else "Estes serviços têm um horário diferente dos turnos 1, 2 e 3. Escolhe a hora do alarme de cada um.", style = pequeno)
                l.forEachIndexed { i, p ->
                    fun mudar(n: AlarmesTurno.Pergunta) { l = l.mapIndexed { j, x -> if (j == i) n else x } }
                    val inicio = p.dias.first().atTime(java.time.LocalTime.parse(p.entrada))
                    val vespera = AlarmesTurno.antesDe(inicio, java.time.LocalTime.parse(p.hora)).toLocalDate() != inicio.toLocalDate()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(p.nome, fontWeight = FontWeight.Bold)
                            Text("${p.entrada} às ${p.saida}", style = pequeno)
                            Text((if (p.dias.size == 1) "Dia " else "Dias ") + p.dias.joinToString(", ") { "%02d/%02d".format(it.dayOfMonth, it.monthValue) }, style = pequeno)
                            Text(if (!p.ligado) "Sem alarme" else if (vespera) "Toca na véspera" else "Toca no próprio dia", style = pequeno,
                                color = if (p.ligado) CorPago else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BotaoHora("Alarme", p.hora, Modifier.width(100.dp)) { x -> if (x.isNotBlank()) mudar(p.copy(hora = x, ligado = true)) }
                        Switch(p.ligado, { mudar(p.copy(ligado = it)) })
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = { AlarmesTurno.responder(ctx, l); fechar() }) { Text(if (l.isEmpty()) "Fechar" else "Guardar") } },
        dismissButton = { if (l.isNotEmpty()) TextButton(onClick = fechar) { Text("Agora não") } }
    )
}
