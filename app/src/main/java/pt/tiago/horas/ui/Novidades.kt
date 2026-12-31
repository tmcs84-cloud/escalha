package pt.tiago.horas.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pt.tiago.horas.BuildConfig
import pt.tiago.horas.COLEGAS

/**
 * Resumo das alterações, mostrado uma vez ao abrir a app depois de a atualizar.
 * Em cada versão nova: acrescentar aqui o versionCode e o que mudou (e pôr o mesmo no "texto" do aviso.json).
 */
private val NOVIDADES = listOf(
    44 to "Calendário das folgas do ano em PDF, para imprimir ou guardar.",
    45 to "Importar as notas do Google Calendar.",
    47 to "A data do dia aparece numa caixa amarela.",
    48 to "O gratificado aparece numa só linha: tu primeiro e depois quem está contigo.",
    49 to "A app avisa quando houver uma versão nova e mostra o resumo das alterações.",
    50 to (if (COLEGAS) "A previsão do tempo volta a aparecer dentro de cada dia. Toca na imagem para a ver em ecrã inteiro."
        else "A previsão do tempo em ecrã inteiro já não fica cortada no fundo."),
    51 to "Ao escolher uma data, a semana começa à segunda-feira, como nos outros calendários da app.",
    52 to "Dias ganhos: regista o dia extra que ganhaste, quando o gozaste e o motivo (no menu e dentro de cada dia).",
    53 to "Os dias em que ganhaste um dia extra têm uma estrela turquesa no calendário.",
    54 to "Alarme dos turnos (no menu): liga cada turno e escolhe a hora a que toca. Toca até carregares em Parar.",
    55 to "Ao importar a escala ou os gratificados, a app pergunta a hora do alarme dos serviços com horário diferente dos turnos 1, 2 e 3.",
)

@Composable
fun NovidadesDialogo() {
    val ctx = LocalContext.current
    var linhas by rememberSaveable { mutableStateOf(ArrayList(porVer(ctx))) }
    if (linhas.isEmpty()) return
    val fechar = {
        ctx.getSharedPreferences("novaVersao", Context.MODE_PRIVATE).edit().putInt("vista", BuildConfig.VERSION_CODE).apply()
        linhas = ArrayList()
    }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("O que mudou na versão ${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                linhas.forEach { Text("•  $it") }
            }
        },
        confirmButton = { Button(onClick = fechar) { Text("Entendi") } }
    )
}

/** Alterações desde a última versão que esta pessoa viu (nada numa instalação nova). */
private fun porVer(ctx: Context): List<String> {
    val p = ctx.getSharedPreferences("novaVersao", Context.MODE_PRIVATE)
    if (!p.contains("vista")) {
        val nova = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { it.firstInstallTime == it.lastUpdateTime } } catch (_: Exception) { false }
        if (nova) { p.edit().putInt("vista", BuildConfig.VERSION_CODE).apply(); return emptyList() }
    }
    // Quem atualiza de uma versão sem este resumo: os colegas estavam na 1.42 e o Tiago na 1.46.
    val vista = p.getInt("vista", if (COLEGAS) 43 else 47)
    return NOVIDADES.filter { it.first > vista && it.first <= BuildConfig.VERSION_CODE }.map { it.second }
}
