package pt.tiago.horas.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import pt.tiago.horas.*
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset

fun abrirLink(ctx: Context, url: String) {
    if (url.isBlank()) return
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(ctx, "Não há nenhuma aplicação para abrir o link.", Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun barra() = TopAppBarDefaults.topAppBarColors(
    containerColor = Petroleo, titleContentColor = Color.White,
    navigationIconContentColor = Color.White, actionIconContentColor = Color.White
)

@Composable
fun App(vm: AppViewModel) {
    var config by remember { mutableStateOf(if (COLEGAS) false else !vm.configurado) }
    when {
        config && COLEGAS -> NumeroNaEscala(vm, podeVoltar = vm.numeroEscala.isNotBlank()) { config = false }
        config -> Configuracao(vm, podeVoltar = vm.configurado) { config = false }
        vm.aPesquisar -> {
            BackHandler { vm.aPesquisar = false }
            Pesquisa(vm)
        }
        vm.emEdicao != null -> {
            BackHandler { vm.emEdicao = null }
            EditorDia(vm, vm.emEdicao!!)
        }
        vm.aContar -> {
            BackHandler { vm.aContar = false }
            EcraContagem(vm)
        }
        else -> Principal(vm) { config = true }
    }
    if (!config) PrimeiraVez(vm)
    vm.escala?.let { DialogoEscala(vm, it) }
    vm.gratificadosLidos?.let { DialogoGratificados(vm, it) }
    if (vm.alarmesPorPerguntar.isNotEmpty() && vm.escala == null && vm.gratificadosLidos == null)
        DialogoPerguntarAlarmes(vm.alarmesPorPerguntar, "A que horas é o alarme?") { vm.alarmesPorPerguntar = emptyList() }
    vm.ocupado?.let { msg ->
        Dialog(onDismissRequest = {}) {
            Card {
                Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(msg)
                }
            }
        }
    }
    vm.erro?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.erro = null },
            confirmButton = { TextButton(onClick = { vm.erro = null }) { Text("OK") } },
            title = { Text("Atenção") },
            text = { Text(msg) }
        )
    }
}

/* ---------------- configuração ---------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Configuracao(vm: AppViewModel, podeVoltar: Boolean, voltar: () -> Unit) {
    var url by remember { mutableStateOf(vm.url) }
    var chave by remember { mutableStateOf(vm.key) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Ligação à folha") },
            navigationIcon = {
                if (podeVoltar) IconButton(onClick = voltar) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") }
            },
            colors = barra()
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Cola aqui o URL da aplicação Web do script (acaba em /exec) e a chave secreta que apareceu ao executar \"configurar\".",
                style = MaterialTheme.typography.bodyMedium
            )
            OutlinedTextField(url, { url = it }, label = { Text("URL do script") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(chave, { chave = it }, label = { Text("Chave secreta") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Button(
                onClick = { vm.guardarConfig(url, chave) { voltar() } },
                enabled = url.startsWith("https://") && chave.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Testar e guardar") }
        }
    }
}

/** Versão dos colegas: em vez da ligação à folha, só se pede o número na escala. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NumeroNaEscala(vm: AppViewModel, podeVoltar: Boolean, voltar: () -> Unit) {
    var num by remember { mutableStateOf(vm.numeroEscala) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("O teu número na escala") },
            navigationIcon = {
                if (podeVoltar) IconButton(onClick = voltar) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") }
            },
            colors = barra()
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Escreve o teu número tal como aparece na escala do posto (por exemplo, 921). " +
                    "A app usa-o para encontrar a tua linha quando importares a escala em PDF.",
                style = MaterialTheme.typography.bodyMedium
            )
            OutlinedTextField(num, { num = it.filter { ch -> ch.isDigit() } }, label = { Text("Número na escala") },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Text(
                "Tudo o que guardares fica só neste telemóvel. As notas vão para o calendário da tua conta Google.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = { vm.mudarNumeroEscala(num); voltar() },
                enabled = num.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Guardar") }
        }
    }
}

/**
 * Versão dos colegas, na primeira vez que se abre: uma pergunta de cada vez.
 * 1) o número na escala; 2) uma segunda-feira em que a folga é só esse dia (antes ou depois de hoje).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrimeiraVez(vm: AppViewModel) {
    // -1 = ainda por decidir: no Controlo de Horas espera que os dados da folha acabem de chegar
    // (numa reinstalação, o número e as folgas podem vir de lá).
    var passo by remember { mutableStateOf(-1) }
    val ctxPv = LocalContext.current
    val prefsPv = remember { ctxPv.getSharedPreferences("config", android.content.Context.MODE_PRIVATE) }
    // 3.º passo: autorização do Google Calendar (para as notas), pedida logo a seguir, uma vez.
    fun depoisCal() = if (!Calendario.temPermissao(ctxPv) && !prefsPv.getBoolean("pediuCalendario", false)) 3 else 0
    // Escalha: antes do calendário, propõe guardar a cópia no Google Drive (uma vez).
    fun depois() = if (COLEGAS && vm.ficheiroCopia.isBlank() && !prefsPv.getBoolean("pediuCopia", false)) 4 else depoisCal()
    val criarCopia = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { vm.definirFicheiroCopia(it) }
        passo = depoisCal()
    }
    val reporCopia = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.reporCopiaFicheiro(it) { prefsPv.edit().putBoolean("pediuCopia", true).apply(); passo = when { !vm.temNumero() -> 1; !vm.temFolgas() -> 2; else -> depoisCal() } } }
    }
    if (passo == 4) AlertDialog(
        onDismissRequest = {},
        title = { Text("Guardar cópia no Google Drive") },
        text = { Text("Escolhe o Google Drive e guarda o ficheiro \"Escalha-copia\". A app atualiza-o sozinha sempre que mudas alguma coisa " +
                "(sem internet, atualiza quando a internet voltar). Se reinstalares a app, escolhes esse ficheiro e volta tudo.") },
        confirmButton = { TextButton(onClick = {
            prefsPv.edit().putBoolean("pediuCopia", true).apply()
            criarCopia.launch("Escalha-copia.json")
        }) { Text("Escolher onde guardar") } },
        dismissButton = { TextButton(onClick = { prefsPv.edit().putBoolean("pediuCopia", true).apply(); passo = depoisCal() }) { Text("Agora não") } }
    )
    val pedirCal = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.recarregarNotasCal() }
    LaunchedEffect(passo) {
        if (passo == 3) {
            prefsPv.edit().putBoolean("pediuCalendario", true).apply()
            passo = 0
            pedirCal.launch(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR))
        }
    }
    LaunchedEffect(vm.configurado, vm.aCarregar) {
        if (passo == -1 && (COLEGAS || (vm.configurado && !vm.aCarregar))) {
            if (!COLEGAS) kotlinx.coroutines.delay(1500)
            if (!vm.aCarregar) passo = when { !vm.temNumero() -> 1; !vm.temFolgas() -> 2; else -> depois() }
        }
    }
    if (passo == 1) {
        var num by remember { mutableStateOf(vm.numeroEscala) }
        AlertDialog(
            onDismissRequest = {},
            title = { Text(if (COLEGAS) "Bem-vindo à Escalha" else "Bem-vindo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Qual é o teu número na escala do posto? (por exemplo, 921)")
                    OutlinedTextField(num, { num = it.filter { ch -> ch.isDigit() } }, label = { Text("O teu número") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = {
                TextButton(enabled = num.isNotBlank(), onClick = {
                    vm.mudarNumeroEscala(num)
                    passo = if (!vm.temFolgas()) 2 else depois()
                }) { Text("OK") }
            },
            dismissButton = if (COLEGAS) { { TextButton(onClick = { reporCopia.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) }) {
                Text("Já tinha: repor cópia do Drive") } } } else null
        )
    }
    if (passo == 2) SemanaSegunda {
        // Qualquer segunda-feira serve, antes ou depois de hoje: a sequência repete-se de 5 em 5 semanas.
        val st = rememberDatePickerState(
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = deMillis(utcTimeMillis).dayOfWeek == java.time.DayOfWeek.MONDAY
            }
        )
        DatePickerDialog(
            onDismissRequest = {},
            confirmButton = {
                TextButton(enabled = st.selectedDateMillis != null, onClick = {
                    st.selectedDateMillis?.let { vm.mudarFolgas(deMillis(it)) }
                    passo = depois()
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { passo = depois() }) { Text("Saltar") } }
        ) {
            Column {
                Text(
                    "Escolhe uma segunda-feira em que folgas só esse dia (pode ser antes ou depois de hoje). " +
                        "A partir dela a app marca as tuas folgas: fim de semana, sexta, quinta e sexta, " +
                        "quarta e quinta, terça e quarta, segunda…",
                    Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
                DatePicker(st, showModeToggle = false, title = null, headline = null)
            }
        }
    }
}

/** Escolher o concelho (feriado municipal), o Carnaval, e ver os feriados do ano. */
@Composable
private fun DialogoFeriados(vm: AppViewModel, ano: Int, fechar: () -> Unit) {
    var conc by remember { mutableStateOf(Feriados.concelho) }
    var carn by remember { mutableStateOf(Feriados.carnaval) }
    var outroTxt by remember { mutableStateOf(Feriados.outroDia?.let { "%02d/%02d".format(it.dayOfMonth, it.monthValue) } ?: "") }
    var abrirLista by remember { mutableStateOf(false) }
    fun lerOutro(): java.time.MonthDay? = Regex("""^\s*(\d{1,2})\s*/\s*(\d{1,2})\s*$""").find(outroTxt)?.let {
        try { java.time.MonthDay.of(it.groupValues[2].toInt(), it.groupValues[1].toInt()) } catch (_: Exception) { null }
    }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Feriados") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Os feriados nacionais são calculados pela app, todos os anos. Escolhe o concelho para juntar o feriado municipal.",
                    style = MaterialTheme.typography.bodySmall)
                Box {
                    OutlinedButton(onClick = { abrirLista = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Concelho: " + conc.ifBlank { "nenhum" })
                    }
                    DropdownMenu(expanded = abrirLista, onDismissRequest = { abrirLista = false }) {
                        (listOf("") + Feriados.CONCELHOS + Feriados.OUTRO).forEach { c ->
                            DropdownMenuItem(text = { Text(c.ifBlank { "Nenhum (só nacionais)" }) }, onClick = { conc = c; abrirLista = false })
                        }
                    }
                }
                if (conc == Feriados.OUTRO) OutlinedTextField(outroTxt, { outroTxt = it }, singleLine = true,
                    label = { Text("Dia do feriado municipal (dd/mm)") }, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(carn, { carn = it })
                    Text("Contar o Carnaval como feriado")
                }
                HorizontalDivider()
                Text("Feriados de $ano", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Feriados.doAno(ano).forEach { (d, nome) ->
                    Row {
                        Text(dataCurta(d), Modifier.width(64.dp), color = CorFimSemana, fontWeight = FontWeight.SemiBold)
                        Text(nome, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = conc != Feriados.OUTRO || lerOutro() != null, onClick = {
                vm.mudarFeriados(conc, carn, if (conc == Feriados.OUTRO) lerOutro() else null); fechar()
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = fechar) { Text("Fechar") } }
    )
}

/* ---------------- ecrã principal: o calendário ---------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Principal(vm: AppViewModel, abrirConfig: () -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var mudarValor by remember { mutableStateOf(false) }
    var mudarFolgas by remember { mutableStateOf(false) }
    var imprimirFolgas by remember { mutableStateOf(false) }
    var verCalendarios by remember { mutableStateOf(false) }
    var marcarFerias by remember { mutableStateOf(false) }
    var verGanhos by remember { mutableStateOf(false) }
    var verAlarmes by remember { mutableStateOf(false) }
    if (verAlarmes) DialogoAlarmesTurno { verAlarmes = false }
    var verFeriados by remember { mutableStateOf(false) }
    var mudarNumero by remember { mutableStateOf(false) }
    var confirmarPago by remember { mutableStateOf(false) }
    var receber by remember { mutableStateOf(false) }
    var anular by remember { mutableStateOf<Pagamento?>(null) }
    // 0 = mês, 1 = ano, 2 = contas
    var vista by remember { mutableStateOf(if (vm.irParaTarefas) 3 else 0) }
    BackHandler(enabled = vista != 0) { vista = 0 }
    // Toque na notificação de uma tarefa: vai para o separador das tarefas.
    LaunchedEffect(vm.irParaTarefas) {
        if (vm.irParaTarefas) { vista = 3; vm.irParaTarefas = false }
    }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.aviso) {
        vm.aviso?.let {
            snack.showSnackbar(it, withDismissAction = true)
            vm.aviso = null
        }
    }
    val escolherPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importarEscala(it) }
    }
    var desfazerEscala by remember { mutableStateOf(false) }
    if (desfazerEscala) AlertDialog(
        onDismissRequest = { desfazerEscala = false },
        title = { Text("Desfazer a última escala?") },
        text = { Text("Os turnos, colegas e trocas voltam a ficar como estavam antes de importares a escala de ${vm.escalaDesfazivel}.") },
        confirmButton = { TextButton(onClick = { desfazerEscala = false; vm.desfazerUltimaEscala() }) { Text("Desfazer", color = CorPorPagar) } },
        dismissButton = { TextButton(onClick = { desfazerEscala = false }) { Text("Cancelar") } }
    )
    val escolherGratificados = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importarGratificados(it) }
    }
    val mes = vm.mes
    val doMes = vm.diasDoMes(mes)
    val t = totais(doMes)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (COLEGAS) "Escalha" else "Controlo de Horas") },
                actions = {
                    TextButton(onClick = { vm.abrir(LocalDate.now()) }) {
                        Icon(Icons.Filled.Add, null, tint = Color.White)
                        Text("Hoje", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    IconButton(onClick = { escolherPdf.launch(arrayOf("application/pdf")) }) {
                        Icon(Icons.Filled.UploadFile, "Importar escala (PDF)")
                    }
                    IconButton(onClick = { vm.aPesquisar = true }) { Icon(Icons.Filled.Search, "Pesquisar nas notas") }
                    if (!COLEGAS) IconButton(onClick = { vm.carregar() }) { Icon(Icons.Filled.Refresh, "Atualizar") }
                    var recuperar by remember { mutableStateOf(false) }
                    var copiaDrive by remember { mutableStateOf(false) }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Mais") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        vm.escalaDesfazivel?.let { mesD ->
                            DropdownMenuItem(text = { Text("Desfazer a última escala ($mesD)") },
                                leadingIcon = { Icon(Icons.Filled.Undo, null) },
                                onClick = { menu = false; desfazerEscala = true })
                        }
                        DropdownMenuItem(text = { Text("Contagem dos turnos") },
                            leadingIcon = { Icon(Icons.Filled.Leaderboard, null) },
                            onClick = { menu = false; vm.contagemMes = vm.mes; vm.aContar = true })
                        DropdownMenuItem(text = { Text("Alarme dos turnos") },
                            leadingIcon = { Icon(Icons.Filled.Alarm, null) },
                            onClick = { menu = false; verAlarmes = true })
                        DropdownMenuItem(text = { Text("Importar gratificados (PDF ou foto)") },
                            leadingIcon = { Icon(Icons.Filled.LocalPolice, null) },
                            onClick = { menu = false; escolherGratificados.launch(arrayOf("application/pdf", "image/*")) })
                        DropdownMenuItem(text = { Text("Férias") },
                            leadingIcon = { Icon(Icons.Filled.BeachAccess, null) },
                            onClick = { menu = false; marcarFerias = true })
                        val porGozar = vm.diasGanhos.count { it.gozado == null }
                        DropdownMenuItem(text = { Text("Dias ganhos" + if (porGozar > 0) " ($porGozar por gozar)" else "") },
                            leadingIcon = { Icon(Icons.Filled.EventAvailable, null) },
                            onClick = { menu = false; verGanhos = true })
                        DropdownMenuItem(text = { Text("Feriados (${Feriados.concelho.ifBlank { "só nacionais" }})") },
                            leadingIcon = { Icon(Icons.Filled.Celebration, null) },
                            onClick = { menu = false; verFeriados = true })
                        DropdownMenuItem(text = { Text("Folgas: mudar a sequência") },
                            leadingIcon = { Icon(Icons.Filled.EventBusy, null) },
                            onClick = { menu = false; mudarFolgas = true })
                        DropdownMenuItem(text = { Text("Google Calendar: importar notas") },
                            leadingIcon = { Icon(Icons.Filled.Sync, null) },
                            onClick = { menu = false; verCalendarios = true })
                        DropdownMenuItem(text = { Text("Imprimir ou guardar as folgas do ano") },
                            leadingIcon = { Icon(Icons.Filled.Print, null) },
                            onClick = { menu = false; imprimirFolgas = true })
                        if (vm.turnos.values.any { YearMonth.from(it.data) == vm.mes && it.codigo != FERIAS && it.codigo != FOLGA_EXTRA })
                            DropdownMenuItem(text = { Text("Apagar a escala deste mês") },
                                leadingIcon = { Icon(Icons.Filled.DeleteSweep, null) },
                                onClick = { menu = false; vm.apagarEscala(vm.mes) })
                        DropdownMenuItem(text = { Text("Importar escala (PDF)") },
                            leadingIcon = { Icon(Icons.Filled.UploadFile, null) },
                            onClick = { menu = false; escolherPdf.launch(arrayOf("application/pdf")) })
                        DropdownMenuItem(text = { Text("O meu número na escala (${vm.numeroEscala.ifBlank { "—" }})") },
                            leadingIcon = { Icon(Icons.Filled.Badge, null) },
                            onClick = { menu = false; mudarNumero = true })
                        if (COLEGAS) DropdownMenuItem(text = { Text("Cópia no Google Drive") },
                            leadingIcon = { Icon(Icons.Filled.CloudDownload, null) },
                            onClick = { menu = false; copiaDrive = true })
                        if (!COLEGAS) DropdownMenuItem(text = { Text("Valor por hora (${euros(vm.valorHora)})") },
                            leadingIcon = { Icon(Icons.Filled.Euro, null) },
                            onClick = { menu = false; mudarValor = true })
                        if (!COLEGAS && vm.urlFolha.isNotBlank()) DropdownMenuItem(text = { Text("Abrir a folha") },
                            leadingIcon = { Icon(Icons.Filled.TableChart, null) },
                            onClick = { menu = false; abrirLink(ctx, vm.urlFolha) })
                        if (!COLEGAS) DropdownMenuItem(text = { Text("Ligação à folha") },
                            leadingIcon = { Icon(Icons.Filled.Settings, null) },
                            onClick = { menu = false; abrirConfig() })
                        if (!COLEGAS) DropdownMenuItem(text = { Text("Recuperar do Google Drive") },
                            leadingIcon = { Icon(Icons.Filled.CloudDownload, null) },
                            onClick = { menu = false; recuperar = true })
                    }
                    if (copiaDrive) DialogoCopiaDrive(vm) { copiaDrive = false }
                    if (recuperar) AlertDialog(
                        onDismissRequest = { recuperar = false },
                        title = { Text("Recuperar do Google Drive?") },
                        text = { Text("A app vai buscar a cópia guardada na folha do Google Drive: escalas, colegas, trocas, " +
                                "gratificados, tarefas, horários dos quadrados, horas dos muros, pagamentos e notas. " +
                                "O que está agora no telemóvel é substituído por essa cópia.") },
                        confirmButton = { TextButton(onClick = { recuperar = false; vm.recuperarTudo() }) { Text("Recuperar") } },
                        dismissButton = { TextButton(onClick = { recuperar = false }) { Text("Cancelar") } }
                    )
                },
                colors = barra()
            )
        },
        snackbarHost = { SnackbarHost(snack) }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (vm.aCarregar) LinearProgressIndicator(Modifier.fillMaxWidth())
            // Sem internet: a app continua a funcionar com os dados guardados no telemóvel.
            // Faixa vermelha; sem internet fica a piscar.
            if (vm.semRede || vm.pendentes > 0) {
                val pisca = androidx.compose.animation.core.rememberInfiniteTransition(label = "semRede")
                val alfa by pisca.animateFloat(
                    initialValue = 1f, targetValue = 0.25f, label = "alfa",
                    animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                        androidx.compose.animation.core.tween(700),
                        androidx.compose.animation.core.RepeatMode.Reverse
                    )
                )
                Text(
                    buildString {
                        append(if (vm.semRede) "Sem internet · a usar os dados guardados no telemóvel" else "A enviar para a folha…")
                        if (vm.pendentes > 0) append(" · ${vm.pendentes} " + if (vm.pendentes == 1) "alteração por enviar" else "alterações por enviar")
                    },
                    // Só a caixa vermelha pisca; as letras ficam sempre pretas e bem visíveis.
                    Modifier.fillMaxWidth()
                        .background(Color(0xFFD32F2F).copy(alpha = if (vm.semRede) alfa else 1f)).padding(horizontal = 12.dp, vertical = 6.dp),
                    color = Color.Black, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    fontWeight = FontWeight.Bold
                )
            }
            TabRow(selectedTabIndex = vista) {
                val porFazer = vm.tarefas.count { !it.feita }
                listOf("Mês", "Ano", "Contas", "Tarefas").forEachIndexed { i, nome ->
                    if (!(COLEGAS && i == 2)) Tab(selected = vista == i, onClick = { vista = i }, text = {
                        if (i == 3 && porFazer > 0) BadgedBox(badge = { Badge { Text("$porFazer") } }) { Text(nome) }
                        else Text(nome)
                    })
                }
            }
            if (vista == 3) {
                VistaTarefas(vm)
                return@Column
            }
            if (vista == 1) {
                VistaAno(vm) { m -> vm.mes = m; vista = 0 }
                return@Column
            }
            var arrastoMes by remember { mutableStateOf(0f) }
            Column(
                Modifier.fillMaxSize()
                    .then(if (vista == 0) Modifier.pointerInput(mes) {
                        // Vista do mês: deslizar o dedo para a esquerda = mês seguinte; para a direita = mês anterior.
                        detectHorizontalDragGestures(
                            onDragStart = { arrastoMes = 0f },
                            onDragEnd = {
                                if (arrastoMes <= -120f) vm.mes = mes.plusMonths(1)
                                else if (arrastoMes >= 120f) vm.mes = mes.minusMonths(1)
                                arrastoMes = 0f
                            },
                            onDragCancel = { arrastoMes = 0f }
                        ) { ch, dx -> ch.consume(); arrastoMes += dx }
                    } else Modifier)
                    .graphicsLayer { translationX = arrastoMes * 0.3f }
                    .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (vista == 0) 8.dp else 12.dp)
            ) {
                // mês
                Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { vm.mes = mes.minusMonths(1) }) { Icon(Icons.Filled.ChevronLeft, "Mês anterior") }
                    Text(
                        mesTxt(mes.atDay(1)), Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold
                    )
                    IconButton(onClick = { vm.mes = mes.plusMonths(1) }) { Icon(Icons.Filled.ChevronRight, "Mês seguinte") }
                }
                val emAtraso = arred(vm.dias.filter { it.dData?.isBefore(mes.atDay(1)) == true }.sumOf { it.falta })
                val aReceber = arred(t.falta + emAtraso)
                if (!COLEGAS) Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Total a receber", style = MaterialTheme.typography.labelLarge)
                            if (emAtraso > 0.0) Text("Inclui ${euros(emAtraso)} de meses anteriores",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Text(euros(aReceber), fontSize = 24.sp, fontWeight = FontWeight.Bold,
                            color = if (aReceber > 0) CorPorPagar else CorPago)
                    }
                }
                if (vista == 0) {
                Calendario(vm, mes)
                Legenda()
                OutlinedButton(onClick = { vm.contagemMes = vm.mes; vm.aContar = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Leaderboard, null); Spacer(Modifier.width(8.dp)); Text("Contagem dos turnos da GNR")
                }
                val nPrev = vm.previstosDoMes(mes).size
                if (!COLEGAS && nPrev > 0) Text(
                    if (nPrev == 1) "1 dia previsto para trabalhar" else "$nPrev dias previstos para trabalhar",
                    color = CorPrevisto, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
                )
                if (!COLEGAS) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { receber = true },
                        modifier = Modifier.weight(1f).height(52.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CorPago)) {
                        Icon(Icons.Filled.Payments, null); Spacer(Modifier.width(6.dp))
                        Text("Recebi um pagamento", textAlign = TextAlign.Center, lineHeight = 16.sp)
                    }
                }
                } else {
                CartaoTotais("Total do mês", t, emAtraso = emAtraso)
                val bonusMes = vm.bonusDoMes(mes)
                // O bónus só aparece no mês em que foi recebido.
                if (bonusMes > 0.0) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinhaValor("Bónus recebido neste mês", euros(bonusMes), forte = true, cor = CorPago)
                    }
                }
                if (vm.adiantado > 0.0) Text(
                    "Tens ${euros(vm.adiantado)} adiantados: pagam sozinhos os próximos dias que meteres.",
                    color = CorPago, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
                )
                Button(onClick = { receber = true },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CorPago)) {
                    Icon(Icons.Filled.Payments, null); Spacer(Modifier.width(8.dp)); Text("Recebi um pagamento")
                }
                ListaPagamentos(vm, mes) { anular = it }
                if (t.falta > 0.0) {
                    OutlinedButton(onClick = { confirmarPago = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.DoneAll, null); Spacer(Modifier.width(8.dp)); Text("Marcar o mês todo como pago")
                    }
                }
                MesesDoAno(vm, mes.year) { m -> vm.mes = m }
                }
                Spacer(Modifier.height(if (vista == 0) 8.dp else 24.dp))
            }
        }
    }
    if (receber) DialogoPagamento(vm, fechar = { receber = false })
    anular?.let { p ->
        AlertDialog(
            onDismissRequest = { anular = null },
            title = { Text("Anular este pagamento?") },
            text = { Text("O pagamento de ${euros(p.valor)} sai e os dias que ele pagou voltam a ficar por pagar.") },
            confirmButton = { TextButton(onClick = { anular = null; vm.apagarPagamento(p) }) { Text("Anular", color = CorPorPagar) } },
            dismissButton = { TextButton(onClick = { anular = null }) { Text("Cancelar") } }
        )
    }
    if (mudarFolgas) DialogoFolgas(vm) { mudarFolgas = false }
    if (verCalendarios) DialogoCalendarios(vm) { verCalendarios = false }
    // Em dezembro propõe logo o ano seguinte.
    if (imprimirFolgas) DialogoImprimirFolgas(vm, LocalDate.now().plusMonths(1).year) { imprimirFolgas = false }
    if (marcarFerias) DialogoFerias(vm) { marcarFerias = false }
    if (verGanhos) DialogoDiasGanhos(vm) { verGanhos = false }
    if (verFeriados) DialogoFeriados(vm, vm.mes.year) { verFeriados = false }
    if (mudarNumero) {
        var num by remember { mutableStateOf(vm.numeroEscala) }
        AlertDialog(
            onDismissRequest = { mudarNumero = false },
            title = { Text("O meu número na escala") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Se o teu número mudar, escreve aqui o novo. Vale para as próximas escalas que importares.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(num, { num = it.filter { ch -> ch.isDigit() } }, label = { Text("Número") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = {
                TextButton(enabled = num.isNotBlank(), onClick = {
                    vm.mudarNumeroEscala(num); mudarNumero = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { mudarNumero = false }) { Text("Cancelar") } }
        )
    }
    if (mudarValor) DialogoValorHora(vm.valorHora, fechar = { mudarValor = false }) { vm.mudarValorHora(it) }
    if (confirmarPago) {
        AlertDialog(
            onDismissRequest = { confirmarPago = false },
            title = { Text("Marcar como pago?") },
            text = { Text("Todos os dias de ${mesTxt(mes.atDay(1)).lowercase()} ficam pagos na totalidade (${euros(t.valor)}).") },
            confirmButton = { TextButton(onClick = { confirmarPago = false; vm.pagarMes(mes) }) { Text("Sim, está pago") } },
            dismissButton = { TextButton(onClick = { confirmarPago = false }) { Text("Cancelar") } }
        )
    }
}

@Composable
fun CartaoTotais(titulo: String, t: Totais, destaque: Boolean = false, emAtraso: Double = 0.0) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (destaque) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(titulo, style = MaterialTheme.typography.labelLarge)
                    Text(horasTxt(t.minutos), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    if (t.dias == 1) "1 dia" else "${t.dias} dias",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            HorizontalDivider()
            LinhaValor("Recebido", euros(t.recebido), cor = CorPago)
            if (emAtraso > 0.0) LinhaValor("Por receber de meses anteriores", euros(emAtraso), cor = CorPorPagar)
            val falta = arred(t.falta + emAtraso)
            LinhaValor("Falta receber", euros(falta), forte = true, cor = if (falta > 0) CorPorPagar else CorPago)
        }
    }
}

@Composable
fun LinhaValor(rotulo: String, valor: String, forte: Boolean = false, cor: Color = Color.Unspecified) {
    Row(Modifier.fillMaxWidth()) {
        Text(rotulo, Modifier.weight(1f), fontWeight = if (forte) FontWeight.Bold else FontWeight.Normal)
        Text(valor, color = cor, fontWeight = if (forte) FontWeight.Bold else FontWeight.Medium)
    }
}

private val NOMES_DIAS = listOf("S", "T", "Q", "Q", "S", "S", "D")

/** Fins de semana: número a vermelho e fundo levemente avermelhado. */
private val CorFimSemana = Color(0xFFD32F2F)
/** Fins de semana e feriados: mesma cor avermelhada. */
private fun fimDeSemana(d: LocalDate) = d.dayOfWeek.value >= 6 || Feriados.eFeriado(d)

@Composable
private fun Calendario(vm: AppViewModel, mes: YearMonth) {
    val hoje = LocalDate.now()
    val primeiro = mes.atDay(1)
    val vazios = primeiro.dayOfWeek.value - 1
    val total = mes.lengthOfMonth()
    val semanas = (vazios + total + 6) / 7
    val ganhos = vm.diasGanhos.map { it.ganho }.toSet()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth()) {
                NOMES_DIAS.forEachIndexed { i, it ->
                    Text(it, Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (i >= 5) FontWeight.Bold else FontWeight.Normal,
                        color = if (i >= 5) CorFimSemana else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            for (s in 0 until semanas) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (c in 0 until 7) {
                        val n = s * 7 + c - vazios + 1
                        if (n < 1 || n > total) {
                            Spacer(Modifier.weight(1f).height(62.dp))
                        } else {
                            val d = mes.atDay(n)
                            CelulaDia(d, vm.dia(d), vm.previsto(d) != null, d == hoje, Modifier.weight(1f), vm.eFolga(d), vm.turno(d), vm.previsto(d)?.notas?.isNotBlank() == true || vm.notaSolta(d).isNotBlank() || vm.notasCalDia(d).isNotEmpty(),
                                vm.extras(d).joinToString("") { "+" + it.first.take(1) + if (it.first == "Gratificado" && vm.trocaGratificado(d) != null) "⇄" else "" },
                                vm.horasPrevisto(d)?.let { (e, s) -> "${horaCurta(e)}-${horaCurta(s)}" } ?: "",
                                troca = vm.trocaDoDia(d) != null, ganho = d in ganhos) { vm.abrir(d) }
                        }
                    }
                }
            }
        }
    }
}

/** Segunda cor dos dias com troca de serviço. */
private val CorTroca = Color(0xFFEF6C00)

/** Cor que destaca o dia de hoje no calendário. */
private val CorHoje = Color(0xFF6A1B9A)

@Composable
private fun CelulaDia(d: LocalDate, dia: Dia?, previsto: Boolean, hoje: Boolean, modifier: Modifier, folga: Boolean, turno: DiaEscala?, notaPrevista: Boolean = false, extras: String = "", prevHoras: String = "", troca: Boolean = false, ganho: Boolean = false, abrir: () -> Unit) {
    // Hoje: redondo (círculo), com as mesmas cores do serviço; os outros dias em retângulo.
    val forma = if (hoje) RoundedCornerShape(percent = 50) else RoundedCornerShape(8.dp)
    val g0 = gnrDoDia(folga, turno)
    // Gratificado / tribunal: "+G" / "+T" ao lado do turno (ou sozinhos, se não houver turno).
    val g = if (extras.isBlank()) g0 else g0.copy(
        rotulo = (g0.rotulo ?: "") + (if (g0.rotulo == null) extras.removePrefix("+") else extras),
        fundo = if (g0.fundo == Color.Transparent) CorServico else g0.fundo,
        texto = if (g0.fundo == Color.Transparent) Color.White else g0.texto)
    val temNota = (dia?.notas ?: "").isNotBlank() || notaPrevista
    // O lápis da nota fica fora do recorte do dia, desenhado por cima da linha (também na oval de hoje).
    Box(modifier.height(62.dp)) {
    val m = Modifier.matchParentSize().clip(forma)
        .border(if (hoje) 3.5.dp else 1.5.dp, if (hoje) CorHoje else Color(0xFF6B6B6B), forma)
    Column(m.clickable(onClick = abrir)) {
        // 1.ª faixa: o dia do mês (fins de semana com fundo avermelhado).
        val fds = fimDeSemana(d)
        Box(Modifier.fillMaxWidth().weight(1f).background(if (fds) CorFimSemana.copy(alpha = 0.14f) else Color.Transparent),
            contentAlignment = Alignment.Center) {
            if (hoje) {
                // Hoje: o número num círculo cheio, bem à vista.
                Box(Modifier.size(22.dp).clip(CircleShape).background(CorHoje), contentAlignment = Alignment.Center) {
                    Text("${d.dayOfMonth}", color = Color.White, fontSize = 13.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold)
                }
            } else Text("${d.dayOfMonth}", fontSize = 13.sp, lineHeight = 14.sp,
                color = if (fds) CorFimSemana else Color.Unspecified,
                fontWeight = if (fds) FontWeight.Bold else FontWeight.Normal)
        }
        // 2.ª faixa: a GNR (serviço, folga ou férias), com a sua cor.
        // Só aparece se houver alguma coisa da GNR nesse dia.
        g.rotulo?.let {
            LinhaSeparadora()
            Box(Modifier.fillMaxWidth().weight(1f).background(g.fundo), contentAlignment = Alignment.Center) {
                // Dia com troca: a faixa da GNR fica dividida ao meio (na vertical) em duas cores.
                if (troca) Row(Modifier.matchParentSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(g.fundo))
                    Box(Modifier.weight(1f).fillMaxHeight().background(CorTroca))
                }
                Text(if (troca) "⇄$it" else it, color = g.texto, fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        // 3.ª faixa: os muros (horas com a cor do pagamento, ou previsto).
        val (fm, tm, rm) = when {
            dia != null -> Triple(corEstado(dia.estado), Color.White, horasTxt(dia.minutos))
            previsto -> Triple(CorPrevisto.copy(alpha = 0.18f), CorPrevisto, prevHoras.ifBlank { "Prev." })
            else -> Triple(Color.Transparent, Color.Unspecified, null)
        }
        // Só aparece se houver horas dos muros ou previsão.
        rm?.let {
            LinhaSeparadora()
            Box(Modifier.fillMaxWidth().weight(1f).background(fm), contentAlignment = Alignment.Center) {
                Text(it, color = tm, fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
    // Lápis da nota: por cima de tudo, com um contorno branco para se ver bem sobre a linha.
    if (temNota) Box(
        Modifier.align(Alignment.TopEnd).padding(1.dp).size(16.dp).clip(CircleShape).background(Color.White)
            .padding(1.dp).clip(CircleShape).background(CorNota).clickable(onClick = abrir),
        contentAlignment = Alignment.Center
    ) { Icon(Icons.Filled.Edit, "Tem nota", tint = Color.White, modifier = Modifier.size(10.dp)) }
    // Estrela turquesa: neste dia ganhei um dia extra.
    if (ganho) Box(
        Modifier.align(Alignment.TopStart).padding(1.dp).size(18.dp).clip(CircleShape).background(Color.White)
            .padding(1.dp).clip(CircleShape).background(CorGanho).clickable(onClick = abrir),
        contentAlignment = Alignment.Center
    ) { Icon(Icons.Filled.Star, "Ganhei um dia extra", tint = CorGanhoTexto, modifier = Modifier.size(13.dp)) }
    }
}

/** Linha fina que separa os serviços dentro do dia (dia do mês · GNR · muros). */
@Composable
private fun LinhaSeparadora() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF6B6B6B)))
}

/** Como a GNR pinta um dia: fundo, cor do texto e rótulo (AT3, Folga, Férias…). */
private data class GnrDia(val fundo: Color, val texto: Color, val rotulo: String?)

@Composable
private fun gnrDoDia(folga: Boolean, turno: DiaEscala?): GnrDia = when {
    turno != null && turno.trabalha -> GnrDia(CorServico, Color.White,
        if (turno.codigo == "Outro") "${horaCurta(turno.entrada)}-${horaCurta(turno.saida)}" else turno.codigo)
    turno?.eFerias == true -> GnrDia(CorFerias, CorFeriasTexto, "Férias")
    turno?.codigo == FOLGA_EXTRA -> GnrDia(CorFolga, Color.White, "Extra")
    folga -> GnrDia(CorFolga, Color.White, turno?.codigo ?: "Folga")
    else -> GnrDia(Color.Transparent, MaterialTheme.colorScheme.onSurface, null)
}

/** "07:00" → "7", "07:30" → "7:30". */
private fun horaCurta(h: String): String {
    val p = h.trim().split(":")
    val hh = p.getOrNull(0)?.toIntOrNull() ?: return h
    val mm = p.getOrNull(1)?.toIntOrNull() ?: 0
    return if (mm == 0) "$hh" else "$hh:${"%02d".format(mm)}"
}

/* ---------------- ano inteiro: os 12 meses em pequenino ---------------- */

@Composable
private fun VistaAno(vm: AppViewModel, abrirMes: (YearMonth) -> Unit) {
    var ano by remember { mutableStateOf(vm.mes.year) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { ano-- }) { Icon(Icons.Filled.ChevronLeft, "Ano anterior") }
            Text("$ano", Modifier.weight(1f), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { ano++ }) { Icon(Icons.Filled.ChevronRight, "Ano seguinte") }
        }
        Legenda()
        var imprimir by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { imprimir = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Print, null); Spacer(Modifier.width(8.dp)); Text("Imprimir ou guardar as folgas")
        }
        if (imprimir) DialogoImprimirFolgas(vm, ano) { imprimir = false }
        for (linha in 0 until 6) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (c in 0 until 2) {
                    val m = YearMonth.of(ano, linha * 2 + c + 1)
                    MiniMes(vm, m, Modifier.weight(1f)) { abrirMes(m) }
                }
            }
        }
        Text("Toca num mês para o abrir.", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun MiniMes(vm: AppViewModel, mes: YearMonth, modifier: Modifier, abrir: () -> Unit) {
    val hoje = LocalDate.now()
    val vazios = mes.atDay(1).dayOfWeek.value - 1
    val total = mes.lengthOfMonth()
    val semanas = (vazios + total + 6) / 7
    val t = totais(vm.diasDoMes(mes))
    val ganhos = vm.diasGanhos.map { it.ganho }.toSet()
    Card(modifier.clickable(onClick = abrir)) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(mesTxt(mes.atDay(1)).substringBefore(" ").replaceFirstChar { it.uppercase() },
                fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth()) {
                NOMES_DIAS.forEachIndexed { i, it ->
                    Text(it, Modifier.weight(1f), textAlign = TextAlign.Center, fontSize = 9.sp,
                        fontWeight = if (i >= 5) FontWeight.Bold else FontWeight.Normal,
                        color = if (i >= 5) CorFimSemana else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            for (s in 0 until 6) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    for (c in 0 until 7) {
                        val n = s * 7 + c - vazios + 1
                        if (s >= semanas || n < 1 || n > total) {
                            Spacer(Modifier.weight(1f).height(22.dp))
                        } else {
                            val d = mes.atDay(n)
                            val dia = vm.dia(d)
                            val previsto = dia == null && vm.previsto(d) != null
                            val g = gnrDoDia(vm.eFolga(d), vm.turno(d))
                            val forma = if (d == hoje) RoundedCornerShape(percent = 50) else RoundedCornerShape(4.dp)
                            val corMuros = when {
                                dia != null -> corEstado(dia.estado)
                                previsto -> CorPrevisto
                                else -> null
                            }
                            var m = Modifier.weight(1f).height(22.dp).clip(forma)
                            if (d == hoje) m = m.border(2.dp, CorHoje, forma)
                            else if (d in ganhos) m = m.border(2.5.dp, CorGanho, forma)
                            Column(m) {
                                // Em cima a GNR (cor do dia), em baixo uma faixa com a cor dos muros.
                                val fds = fimDeSemana(d) && g.fundo == Color.Transparent
                                Box(Modifier.fillMaxWidth().weight(1f)
                                    .background(if (fds) CorFimSemana.copy(alpha = 0.14f) else g.fundo), contentAlignment = Alignment.Center) {
                                    Text("$n", fontSize = 9.sp, lineHeight = 10.sp, maxLines = 1,
                                        color = if (fds) CorFimSemana else g.texto,
                                        fontWeight = if (fimDeSemana(d)) FontWeight.Bold else FontWeight.Normal)
                                }
                                if (corMuros != null) Box(Modifier.fillMaxWidth().height(6.dp).background(corMuros))
                            }
                        }
                    }
                }
            }
            Text(if (t.dias > 0) "${horasTxt(t.minutos)} · ${euros(t.valor)}" else " ",
                fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/* ---------------- contagem dos turnos da GNR ---------------- */

/** Quantos AT1, PO2, gratificados, tribunais, folgas… no mês, no ano ou desde sempre. Tocar numa linha mostra os dias. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun EcraContagem(vm: AppViewModel) {
    val todos = vm.marcados()
    val slots = listOf("AT1", "AT2", "AT3", "PO1", "PO2", "PO3").map { vm.horasTurnoNome(it).ifBlank { it } }
    var aberta by remember { mutableStateOf<String?>(null) }
    val p = vm.contagemPeriodo
    Scaffold(topBar = {
        TopAppBar(title = { Text("Contagem dos turnos") },
            navigationIcon = { IconButton(onClick = { vm.aContar = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
            colors = barra())
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "Ano", 0 to "Mês", 2 to "Tudo").forEach { (i, n) ->
                    FilterChip(selected = p == i, onClick = { vm.contagemPeriodo = i }, label = { Text(n) })
                }
            }
            if (p < 2) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val passo = if (p == 0) 1L else 12L
                IconButton(onClick = { vm.contagemMes = vm.contagemMes.minusMonths(passo) }) { Icon(Icons.Filled.ChevronLeft, "Anterior") }
                Text(if (p == 0) mesTxt(vm.contagemMes.atDay(1)) else "${vm.contagemMes.year}", Modifier.weight(1f),
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                IconButton(onClick = { vm.contagemMes = vm.contagemMes.plusMonths(passo) }) { Icon(Icons.Filled.ChevronRight, "Seguinte") }
            }
            if (todos.isEmpty()) Text("Nada marcado na GNR neste período.")
            @Composable
            fun Seccao(titulo: String, l: List<Marcado>, comHoras: Boolean) {
                if (l.isEmpty()) return
                val linhas = Contagem.linhas(l, slots)
                Text(titulo, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text("", Modifier.weight(1f))
                            Text("Feitos", Modifier.width(64.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium)
                            Text("Por fazer", Modifier.width(72.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium)
                        }
                        linhas.forEach { x ->
                            HorizontalDivider()
                            val chave = "$titulo/${x.nome}"
                            Row(Modifier.fillMaxWidth().clickable { aberta = if (aberta == chave) null else chave }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(x.nome, fontWeight = FontWeight.SemiBold)
                                    if (comHoras && x.minutosFeitos > 0) Text(horasTxt(x.minutosFeitos) + " feitas", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (x.valorFeito > 0) Text("Valor: ${euros(x.valorFeito)}", style = MaterialTheme.typography.bodyMedium,
                                        color = CorPago, fontWeight = FontWeight.SemiBold)
                                    if (x.valorPorFazer > 0) Text("Por fazer: ${euros(x.valorPorFazer)}", style = MaterialTheme.typography.bodySmall)
                                }
                                Text("${x.feitos}", Modifier.width(64.dp), textAlign = TextAlign.End, fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleMedium)
                                Text("${x.porFazer}", Modifier.width(72.dp), textAlign = TextAlign.End,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (aberta == chave) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                x.dias.forEach { m ->
                                    AssistChip(onClick = { vm.abrir(m.data) }, label = {
                                        Text("%02d/%02d".format(m.data.dayOfMonth, m.data.monthValue) + (if (p == 2) "/${m.data.year}" else "") +
                                            (if (m.valor > 0) " · ${euros(m.valor)}" else "") + if (m.feito) " ✓" else "")
                                    })
                                }
                            }
                        }
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            val min = linhas.sumOf { it.minutosFeitos }
                            Text("Total" + if (comHoras && min > 0) " (${horasTxt(min)} feitas)" else "", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Text("${linhas.sumOf { it.feitos }}", Modifier.width(64.dp), textAlign = TextAlign.End, fontWeight = FontWeight.Bold)
                            Text("${linhas.sumOf { it.porFazer }}", Modifier.width(72.dp), textAlign = TextAlign.End)
                        }
                    }
                }
            }
            Seccao("Turnos", todos.filter { it.eServico && !it.aMais }, true)
            Seccao("Gratificados, tribunais e outros a mais", todos.filter { it.aMais }, true)
            Seccao("Folgas e férias", todos.filter { !it.eServico }, false)
            if (todos.isNotEmpty()) Text("Toca numa linha para ver os dias. Um serviço passa a feito depois da hora de saída. " +
                "Só conta o que está marcado na app; as folgas da sequência que não vieram na escala não entram.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Resumo de cada mês do ano: horas, valor, recebido e o que falta. */
@Composable
private fun MesesDoAno(vm: AppViewModel, ano: Int, abrir: (YearMonth) -> Unit) {
    val meses = (1..12).map { YearMonth.of(ano, it) }.map { it to totais(vm.diasDoMes(it)) }
        .filter { it.second.dias > 0 || vm.bonusDoMes(it.first) > 0 }
    if (meses.isEmpty()) return
    val tAno = totais(vm.dias.filter { it.dData?.year == ano })
    Text("Meses de $ano", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            meses.forEachIndexed { i, (m, t) ->
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { abrir(m) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(mesTxt(m.atDay(1)).replaceFirstChar { it.uppercase() }, fontWeight = FontWeight.Medium)
                        Text("Recebido ${euros(t.recebido)}", style = MaterialTheme.typography.bodySmall, color = CorPago)
                        val b = vm.bonusDoMes(m)
                        if (b > 0) Text("Bónus ${euros(b)}", style = MaterialTheme.typography.bodySmall, color = CorPago)
                        if (t.falta > 0) Text("Falta receber ${euros(t.falta)}",
                            style = MaterialTheme.typography.bodySmall, color = CorPorPagar)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(horasTxt(t.minutos), fontWeight = FontWeight.Bold)
                        Text(euros(t.valor), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            HorizontalDivider()
            LinhaValor("Ano: ${horasTxt(tAno.minutos)}", euros(tAno.valor), forte = true)
            LinhaValor("Recebido no ano", euros(tAno.recebido), cor = CorPago)
            LinhaValor("Falta receber no ano", euros(tAno.falta), cor = if (tAno.falta > 0) CorPorPagar else CorPago)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Legenda() {
    @Composable
    fun Item(texto: String, bola: @Composable () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            bola()
            Spacer(Modifier.width(5.dp))
            Text(texto, style = MaterialTheme.typography.bodySmall)
        }
    }
    @Composable
    fun Quadrado(c: Color) = Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(c))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Text("GNR", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            Item("Serviço") { Quadrado(CorServico) }
            Item("Folga") { Quadrado(CorFolga) }
            Item("Férias") { Quadrado(CorFerias) }
            Item("Dia ganho") { Icon(Icons.Filled.Star, null, tint = CorGanho, modifier = Modifier.size(16.dp)) }
        }
        if (!COLEGAS) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Text("Muros", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            listOf(Estado.Pago, Estado.Parcial, Estado.PorPagar).forEach { e ->
                Item(e.texto) { Box(Modifier.size(12.dp).clip(CircleShape).background(corEstado(e))) }
            }
            Item("Previsto") { Box(Modifier.size(12.dp).clip(CircleShape).border(2.dp, CorPrevisto, CircleShape)) }
        }
    }
}

/** Total de cada semana (de segunda a domingo) que toca no mês. */
@Composable
private fun Semanas(vm: AppViewModel, mes: YearMonth) {
    var ini = inicioSemana(mes.atDay(1))
    val fim = mes.atEndOfMonth()
    val linhas = mutableListOf<Pair<LocalDate, Totais>>()
    while (!ini.isAfter(fim)) {
        linhas.add(ini to totais(vm.diasEntre(ini, ini.plusDays(6))))
        ini = ini.plusWeeks(1)
    }
    Text("Total por semana", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            linhas.forEachIndexed { i, (a, t) ->
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${dataCurta(a)} – ${dataCurta(a.plusDays(6))}", fontWeight = FontWeight.Medium)
                        if (t.dias > 0) Text(
                            if (t.falta > 0) "Falta receber ${euros(t.falta)}" else "Tudo pago",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (t.falta > 0) CorPorPagar else CorPago
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(horasTxt(t.minutos), fontWeight = FontWeight.Bold)
                        Text(euros(t.valor), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun nomeDia(d: LocalDate) =
    d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, PT).replaceFirstChar { it.uppercase() }

/** Recebi dinheiro: mete o valor e vê logo que dias ficam pagos. */
@Composable
private fun DialogoPagamento(vm: AppViewModel, fechar: () -> Unit) {
    var txt by remember { mutableStateOf("") }
    var notas by remember { mutableStateOf("") }
    var data by remember { mutableStateOf(LocalDate.now()) }
    var adiantamento by remember { mutableStateOf(false) }
    val v = numero(txt)
    val (partes, sobra) = repartir(vm.dias, v ?: 0.0)
    val faltaTudo = arred(vm.dias.sumOf { it.falta })
    Dialog(onDismissRequest = fechar) {
        Card {
            Column(
                Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Recebi um pagamento", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("Em dívida: ${euros(faltaTudo)}. O dinheiro paga primeiro os dias mais antigos.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(txt, { txt = it }, label = { Text("Quanto recebeste (€)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                CampoData(data) { data = it }
                OutlinedTextField(notas, { notas = it }, label = { Text("Nota (ex.: dinheiro, transferência)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                if (partes.isNotEmpty() || sobra > 0) {
                    HorizontalDivider()
                    Text("Fica assim:", fontWeight = FontWeight.SemiBold)
                    partes.forEach { p ->
                        val d = p.dia.dData!!
                        val resto = arred(p.dia.falta - p.poe)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape)
                                .background(corEstado(if (p.ficaPago) Estado.Pago else Estado.Parcial)))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${nomeDia(d)}, ${dataCurta(d)} · ${horasTxt(p.dia.minutos)}", fontWeight = FontWeight.Medium)
                                Text(if (p.ficaPago) "Fica pago" else "Fica a faltar ${euros(resto)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (p.ficaPago) CorPago else CorParcial)
                            }
                            Text(euros(p.poe), fontWeight = FontWeight.SemiBold)
                        }
                    }
                    val depois = arred(faltaTudo - (v ?: 0.0) + sobra)
                    LinhaValor("Continua em dívida", euros(depois), forte = true,
                        cor = if (depois > 0) CorPorPagar else CorPago)
                    if (sobra > 0) {
                        HorizontalDivider()
                        Text("Sobram ${euros(sobra)}. O que fazer com eles?", fontWeight = FontWeight.SemiBold)
                        Row(Modifier.fillMaxWidth().clickable { adiantamento = false }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = !adiantamento, onClick = { adiantamento = false })
                            Column {
                                Text("Bónus", fontWeight = FontWeight.Medium)
                                Text("Ficam para mim, não contam para os próximos dias.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Row(Modifier.fillMaxWidth().clickable { adiantamento = true }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = adiantamento, onClick = { adiantamento = true })
                            Column {
                                Text("Adiantamento", fontWeight = FontWeight.Medium)
                                Text("Pagam sozinhos os próximos dias de trabalho.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = fechar) { Text("Cancelar") }
                    Button(enabled = v != null && v > 0, onClick = {
                        fechar(); vm.registarPagamento(v!!, data, notas.trim(), adiantamento && sobra > 0)
                    }) { Text("Registar") }
                }
            }
        }
    }
}

/** Histórico dos pagamentos recebidos neste mês, com os dias que cada um pagou. */
@Composable
private fun ListaPagamentos(vm: AppViewModel, mes: YearMonth, anular: (Pagamento) -> Unit) {
    val lista = vm.pagamentos.filter { p -> p.dData?.let { YearMonth.from(it) == mes } == true }
    Text("Pagamentos recebidos", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (lista.isEmpty()) Text("Nenhum pagamento neste mês.", Modifier.padding(vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            lista.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${dataCurta(p.dData!!)} · ${euros(p.valor)}", fontWeight = FontWeight.Bold)
                            if (p.notas.isNotBlank()) Text(p.notas, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { anular(p) }) { Icon(Icons.Filled.Delete, "Anular", tint = CorPorPagar) }
                    }
                    p.partes.forEach { (data, v) ->
                        val d = dataOuNull(data) ?: return@forEach
                        val dia = vm.dia(d)
                        Row(Modifier.fillMaxWidth()) {
                            Text("  ${nomeDia(d)}, ${dataCurta(d)}" + (dia?.let { " · ${horasTxt(it.minutos)}" } ?: ""),
                                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(euros(v), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (p.sobrou > 0) Text(
                        if (p.adiantamento) "  Adiantamento por usar: ${euros(p.sobrou)}" else "  Bónus: ${euros(p.sobrou)}",
                        style = MaterialTheme.typography.bodySmall, color = CorPago, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun DialogoValorHora(atual: Double, fechar: () -> Unit, guardar: (Double) -> Unit) {
    var txt by remember { mutableStateOf(numeroCampo(atual)) }
    val v = numero(txt)
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Valor por hora") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("É o valor que aparece nos dias novos. Os dias já guardados ficam com o valor que tinham.")
                OutlinedTextField(txt, { txt = it }, label = { Text("€ por hora") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        },
        confirmButton = { TextButton(enabled = v != null && v >= 0, onClick = { fechar(); guardar(v!!) }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = fechar) { Text("Cancelar") } }
    )
}

/* ---------------- editor de um dia ---------------- */

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun EditorDia(vm: AppViewModel, inicial: Dia) {
    var dataTxt by remember(inicial) { mutableStateOf(inicial.data) }
    var me by remember(inicial) { mutableStateOf(inicial.me) }
    var ms by remember(inicial) { mutableStateOf(inicial.ms) }
    var te by remember(inicial) { mutableStateOf(inicial.te) }
    var ts by remember(inicial) { mutableStateOf(inicial.ts) }
    var horasTxtCampo by remember(inicial) { mutableStateOf(if (inicial.usaRelogios) "" else horasCampo(inicial.minutosDiretos)) }
    var vhTxt by remember(inicial) { mutableStateOf(numeroCampo(inicial.valorHora)) }
    var recTxt by remember(inicial) { mutableStateOf(if (inicial.recebido > 0) numeroCampo(inicial.recebido) else "") }
    var notas by remember(inicial) { mutableStateOf(inicial.notas) }
    var confirmarApagar by remember { mutableStateOf(false) }
    val trazerNotas = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    // Põe a caixa das notas à vista (por cima do teclado).
    fun mostrarNotas(espera: Long) { scope.launch { delay(espera); trazerNotas.bringIntoView() } }

    val atual = Dia(
        row = inicial.row, data = dataTxt, me = me, ms = ms, te = te, ts = ts,
        minutosDiretos = lerHoras(horasTxtCampo),
        valorHora = numero(vhTxt) ?: 0.0, recebido = numero(recTxt) ?: 0.0, notas = notas.trim()
    )
    val d = atual.dData ?: LocalDate.now()
    val manhaIncompleta = me.isNotBlank() != ms.isNotBlank()
    val tardeIncompleta = te.isNotBlank() != ts.isNotBlank()
    val podeGuardar = atual.minutos > 0 && !manhaIncompleta && !tardeIncompleta && numero(vhTxt) != null
    // Dia ainda sem horas: dá para guardar só a nota (ou apagá-la).
    val notaAntes = inicial.notas.trim()
    val soNota = inicial.row == 0 && atual.minutos == 0 && !manhaIncompleta && !tardeIncompleta &&
            (notas.trim().isNotEmpty() || notaAntes.isNotEmpty()) && notas.trim() != notaAntes
    // Dia já guardado a que se tiraram as horas todas: apaga as horas e mantém as notas.
    val semHoras = inicial.row > 0 && atual.minutos == 0 && !manhaIncompleta && !tardeIncompleta

    // Deslizar o dedo para a esquerda/direita: passa ao dia seguinte/anterior.
    var arrasto by remember(inicial) { mutableStateOf(0f) }
    // Previsão do tempo em ecrã inteiro: fica por cima deste ecrã (null = fechada).
    val ecraCheio = remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    val limiteArrasto = with(androidx.compose.ui.platform.LocalDensity.current) { 90.dp.toPx() }
    Scaffold(topBar = {
        CenterAlignedTopAppBar(
            // A data fica fixa no topo, ao centro.
            title = {
                val semana = d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.forLanguageTag("pt-PT"))
                    .replaceFirstChar { it.uppercase() }
                // Dentro de uma caixa amarela com os limites a preto, para se ver bem.
                Text("$semana ${"%02d/%02d/%d".format(d.dayOfMonth, d.monthValue, d.year)}",
                    Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFFFEB3B))
                        .border(2.dp, Color.Black, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    color = Color.Black, fontSize = 17.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            },
            navigationIcon = { IconButton(onClick = { vm.emEdicao = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
            actions = {
                if (inicial.row > 0) IconButton(onClick = { confirmarApagar = true }) { Icon(Icons.Filled.Delete, "Apagar") }
            },
            colors = barra()
        )
    }) { pad ->
        Column(
            // imePadding: o ecrã encolhe quando o teclado abre, para nada ficar escondido.
            Modifier.padding(pad).imePadding()
                .pointerInput(d) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            when {
                                arrasto <= -limiteArrasto -> vm.abrir(d.plusDays(1))    // para a esquerda: dia seguinte
                                arrasto >= limiteArrasto -> vm.abrir(d.minusDays(1))    // para a direita: dia anterior
                            }
                            arrasto = 0f
                        },
                        onDragCancel = { arrasto = 0f }
                    ) { ch, dx -> ch.consume(); arrasto += dx }
                }
                .graphicsLayer { translationX = arrasto * 0.35f; alpha = 1f - (kotlin.math.abs(arrasto) / (limiteArrasto * 4)).coerceAtMost(0.4f) }
                .padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            NavegarDias(vm, d)
            CampoData(d) { nova ->
                // Se esse dia já estiver registado, abre-o; senão muda só a data.
                val existente = vm.dia(nova)
                if (existente != null && existente.row != inicial.row) vm.emEdicao = existente
                else dataTxt = nova.toString()
            }

            Feriados.nome(d)?.let { nome ->
                Text("Feriado: $nome", Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(CorFimSemana.copy(alpha = 0.14f)).padding(horizontal = 12.dp, vertical = 8.dp),
                    color = CorFimSemana, fontWeight = FontWeight.Bold)
            }
            vm.trocaDoDia(d)?.let { com ->
                val t = vm.turno(d)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CorTroca.copy(alpha = 0.15f))
                    .border(1.5.dp, CorTroca, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("⇄", color = CorTroca, fontWeight = FontWeight.Bold, fontSize = 22.sp); Spacer(Modifier.width(10.dp))
                    Text("Dia com troca de serviço: trocaste com $com. No PDF estavas ${vm.meuCodigoPdf(d) ?: "?"}" +
                            (t?.let { ", ficaste com ${it.codigo}" } ?: "") + ".",
                        color = Color(0xFF5D2A00), fontWeight = FontWeight.SemiBold)
                }
            }
            AvisoDiaGanho(vm, d)
            CartaoGnr(vm, d)
            BotoesDiaGanho(vm, d)
            PrevisaoDoDia(vm, d, ecraCheio)

            if (!COLEGAS) Quadro("Muros", "horas pagas", Icons.Filled.Construction, Petroleo, apagar = {
                if (inicial.row > 0) vm.apagarHoras(inicial.data, notas.trim())
                else {
                    me = ""; ms = ""; te = ""; ts = ""; horasTxtCampo = ""
                    if (vm.previsto(d) != null) vm.marcarPrevisto(dataTxt, false, notas.trim())
                }
            }) {
            // dia previsto (só para dias ainda sem horas)
            if (inicial.row == 0) {
                val jaPrevisto = vm.previsto(d) != null
                Card(
                    colors = CardDefaults.cardColors(containerColor = CorPrevisto.copy(alpha = 0.10f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (jaPrevisto) "Este dia está marcado como previsto." else "Ainda não trabalhaste neste dia?",
                            fontWeight = FontWeight.SemiBold, color = CorPrevisto
                        )
                        Text(
                            if (jaPrevisto) "Quando o trabalhares, mete as horas e guarda: deixa de estar previsto."
                            else "Marca-o como previsto para saberes que contas ir trabalhar. Não conta para as horas nem para o dinheiro.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        // Horário previsto: escolhe-se antes ou depois de marcar; num dia já previsto, muda logo.
                        val hp = vm.horasPrevisto(d)
                        var pE by remember(d, hp) { mutableStateOf(hp?.first ?: "") }
                        var pS by remember(d, hp) { mutableStateOf(hp?.second ?: "") }
                        Text("Horário previsto", style = MaterialTheme.typography.labelLarge, color = CorPrevisto)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BotaoHora("Das", pE, Modifier.weight(1f)) { pE = it; if (jaPrevisto) vm.definirHorasPrevisto(d, pE, pS) }
                            BotaoHora("Às", pS, Modifier.weight(1f)) { pS = it; if (jaPrevisto) vm.definirHorasPrevisto(d, pE, pS) }
                        }
                        OutlinedButton(
                            onClick = {
                                if (!jaPrevisto) vm.definirHorasPrevisto(d, pE, pS) else vm.definirHorasPrevisto(d, "", "")
                                vm.marcarPrevisto(dataTxt, !jaPrevisto, notas.trim())
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(if (jaPrevisto) Icons.Filled.EventBusy else Icons.Filled.EventAvailable, null, tint = CorPrevisto)
                            Spacer(Modifier.width(8.dp))
                            Text(if (jaPrevisto) "Tirar de previsto" else "Vou trabalhar neste dia", color = CorPrevisto)
                        }
                    }
                }
            }

            // relógios
            run {
                run {
                    LinhaRelogio("Manhã", me, ms, atual.minutosManha, { me = it; horasTxtCampo = "" }, { ms = it; horasTxtCampo = "" })
                    LinhaRelogio("Tarde", te, ts, atual.minutosTarde, { te = it; horasTxtCampo = "" }, { ts = it; horasTxtCampo = "" })
                    if (manhaIncompleta || tardeIncompleta) Text(
                        "Falta a hora de " + if ((me.isNotBlank() && ms.isBlank()) || (te.isNotBlank() && ts.isBlank())) "saída." else "entrada.",
                        color = CorPorPagar, style = MaterialTheme.typography.bodySmall
                    )
                    if (!atual.usaRelogios) {
                        Text("Ou mete só o total de horas do dia:", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            horasTxtCampo, { horasTxtCampo = it }, label = { Text("Horas (ex.: 1 ou 1,5)") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                        )
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Total do dia", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Text(horasTxt(atual.minutos), fontSize = 26.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                    if (inicial.row > 0) OutlinedButton(
                        onClick = { me = ""; ms = ""; te = ""; ts = ""; horasTxtCampo = "" },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Limpar as horas (as notas ficam)", color = CorPorPagar) }
                }
            }
            // Só as horas: o pagamento e as notas ficam como estavam guardados.
            val horasMudaram = me != inicial.me || ms != inicial.ms || te != inicial.te || ts != inicial.ts ||
                lerHoras(horasTxtCampo) != (if (inicial.usaRelogios) 0 else inicial.minutosDiretos) || dataTxt != inicial.data
            BotaoGuardarQuadro(if (semHoras) "Guardar sem horas" else "Guardar horas",
                horasMudaram && !manhaIncompleta && !tardeIncompleta && (atual.minutos > 0 || semHoras), Petroleo) {
                if (semHoras) vm.apagarHoras(inicial.data, inicial.notas)
                else vm.guardar(atual.copy(
                    recebido = inicial.recebido, notas = inicial.notas,
                    valorHora = if (inicial.row > 0) inicial.valorHora else (numero(vhTxt) ?: vm.valorHora)
                ))
            }
            }

            // pagamento
            if (!COLEGAS) Quadro("Pagamento", null, Icons.Filled.Euro, CorPago, apagar = {
                recTxt = ""
                // Só mexe no recebido: o resto do dia fica como estava guardado.
                if (inicial.row > 0) vm.guardar(inicial.copy(recebido = 0.0))
            }) {
                run {
                    if (atual.minutos > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Estado", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        EtiquetaEstado(atual.estado)
                    }
                    OutlinedTextField(
                        vhTxt, { vhTxt = it }, label = { Text("€ por hora") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    LinhaValor("${horasTxt(atual.minutos)} × ${euros(atual.valorHora)}", euros(atual.valor), forte = true)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            recTxt, { recTxt = it }, label = { Text("Recebido (€)") }, singleLine = true,
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                        )
                        FilledTonalButton(onClick = { recTxt = numeroCampo(atual.valor) }, enabled = atual.valor > 0) { Text("Pago tudo") }
                    }
                    LinhaValor("Falta receber", euros(atual.falta), forte = true, cor = if (atual.falta > 0) CorPorPagar else CorPago)
                    // Só o pagamento (valor por hora e recebido): as horas e as notas ficam como estavam guardadas.
                    val pagMudou = numero(vhTxt) != inicial.valorHora || (numero(recTxt) ?: 0.0) != inicial.recebido
                    if (inicial.row == 0) Text("Guarda primeiro as horas no quadro Muros.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BotaoGuardarQuadro("Guardar pagamento", inicial.row > 0 && pagMudou && numero(vhTxt) != null, CorPago) {
                        vm.guardar(inicial.copy(valorHora = numero(vhTxt) ?: inicial.valorHora, recebido = numero(recTxt) ?: 0.0))
                    }
                    val pags = vm.pagamentosDoDia(inicial.data)
                    if (pags.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Quando foi pago:", style = MaterialTheme.typography.labelLarge)
                        pags.forEach { (p, v) ->
                            Column(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${euros(v)} pagos a ${dataCurta(p.dData!!)}", Modifier.weight(1f),
                                        fontWeight = FontWeight.SemiBold, color = CorPago)
                                }
                                Text("Num pagamento de ${euros(p.valor)}" +
                                        (if (p.adiantamento) " (dinheiro adiantado)" else if (p.sobrou > 0) " (com ${euros(p.sobrou)} de bónus)" else ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // O caixote do quadro só apaga a nota antiga (guardada na app); cada nota do calendário tem o seu.
            Quadro("Notas do dia", null, Icons.Filled.EditNote, CorNota, apagar = if (notaAntes.isEmpty()) null else ({
                notas = ""
                when {
                    // Só mexe nas notas: as horas e o pagamento ficam como estavam guardados.
                    inicial.row > 0 -> vm.guardar(inicial.copy(notas = ""))
                    else -> vm.guardarNota(dataTxt, "")
                }
            })) {
                // Nota antiga, escrita antes das notas irem para o calendário: fica só na app.
                if (notaAntes.isNotEmpty() || notas.isNotBlank()) {
                    Text("Nota guardada só na app", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        notas, { notas = it; mostrarNotas(30) }, placeholder = { Text("Escreve o que quiseres sobre este dia…") },
                        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(trazerNotas)
                            .onFocusEvent { if (it.isFocused) mostrarNotas(400) },
                        minLines = 3,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                    )
                    BotaoGuardarQuadro(if (notas.isBlank()) "Apagar nota" else "Guardar nota", notas.trim() != notaAntes, CorNota) {
                        if (inicial.row > 0) vm.guardar(inicial.copy(notas = notas.trim())) else vm.guardarNota(dataTxt, notas.trim())
                    }
                }
                NotasCalendario(vm, d)
            }

            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirmarApagar) {
        AlertDialog(
            onDismissRequest = { confirmarApagar = false },
            title = { Text("Apagar as horas deste dia?") },
            text = { Text("As horas e o pagamento de ${dataLonga(d)} saem da folha." +
                    if (notas.isNotBlank()) " As notas ficam guardadas." else "") },
            confirmButton = { TextButton(onClick = { confirmarApagar = false; vm.apagarHoras(inicial.data, notas.trim()) }) { Text("Apagar", color = CorPorPagar) } },
            dismissButton = { TextButton(onClick = { confirmarApagar = false }) { Text("Cancelar") } }
        )
    }
    ecraCheio.value?.invoke()
}

@Composable
private fun EtiquetaEstado(e: Estado) {
    Text(
        e.texto, color = Color.White, style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(corEstado(e)).padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

/** Um "relógio": entrada e saída, com o subtotal à direita. */
@Composable
private fun LinhaRelogio(
    titulo: String, entrada: String, saida: String, minutos: Int,
    mudarEntrada: (String) -> Unit, mudarSaida: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(titulo, Modifier.weight(1f), fontWeight = FontWeight.Medium)
            if (minutos > 0) Text(horasTxt(minutos), fontWeight = FontWeight.SemiBold)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BotaoHora("Entrada", entrada, Modifier.weight(1f), mudarEntrada)
            BotaoHora("Saída", saida, Modifier.weight(1f), mudarSaida)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BotaoHora(rotulo: String, valor: String, modifier: Modifier, mudar: (String) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { aberto = true }, modifier = modifier.height(56.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(rotulo, style = MaterialTheme.typography.labelSmall)
            Text(valor.ifBlank { "--:--" }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    if (aberto) {
        val ini = minutosDe(valor)
        val st = rememberTimePickerState(
            initialHour = ini?.div(60) ?: if (rotulo == "Entrada") 8 else 17,
            initialMinute = ini?.rem(60) ?: 0,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { aberto = false },
            title = { Text(rotulo) },
            text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(st) } },
            confirmButton = {
                TextButton(onClick = {
                    mudar(st.hour.toString().padStart(2, '0') + ":" + st.minute.toString().padStart(2, '0'))
                    aberto = false
                }) { Text("OK") }
            },
            dismissButton = {
                Row {
                    if (valor.isNotBlank()) TextButton(onClick = { mudar(""); aberto = false }) { Text("Limpar") }
                    TextButton(onClick = { aberto = false }) { Text("Cancelar") }
                }
            }
        )
    }
}

private fun paraMillis(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun deMillis(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CampoData(d: LocalDate, mudar: (LocalDate) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { aberto = true }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        Icon(Icons.Filled.CalendarMonth, null); Spacer(Modifier.width(8.dp))
        Text(dataLonga(d), fontSize = 16.sp)
    }
    if (aberto) SemanaSegunda {
        val st = rememberDatePickerState(initialSelectedDateMillis = paraMillis(d))
        DatePickerDialog(
            onDismissRequest = { aberto = false },
            confirmButton = {
                TextButton(onClick = {
                    st.selectedDateMillis?.let { mudar(deMillis(it)) }
                    aberto = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { aberto = false }) { Text("Cancelar") } }
        ) { DatePicker(st, showModeToggle = true) }
    }
}


/* ---------------- importar a escala da GNR ---------------- */

@Composable
private fun DialogoEscala(vm: AppViewModel, escala: Escala) {
    var numero by remember { mutableStateOf(vm.numeroEscala) }
    val lista = remember(numero, escala) { escala.dias(numero, vm.mesEscala) }
    val servico = lista.filter { it.trabalha }
    // Alterações em relação ao que já estava (sem contar férias, folgas extra e trocas marcadas à mão, que ficam).
    var rever by remember { mutableStateOf<List<Pair<DiaEscala, DiaEscala>>?>(null) }
    var pos by remember { mutableStateOf(0) }
    var manter by remember { mutableStateOf(setOf<LocalDate>()) }
    // Dias corrigidos à mão antes de guardar (o que escolheres fica em vez do PDF).
    var corrigidos by remember(escala) { mutableStateOf(mapOf<LocalDate, DiaEscala>()) }
    var corrigir by remember { mutableStateOf<LocalDate?>(null) }
    fun alteracoes() = lista.mapNotNull { novo ->
        if (novo.data in corrigidos) return@mapNotNull null // já corrigido à mão
        val antigo = vm.turno(novo.data) ?: return@mapNotNull null
        if (antigo.codigo == FERIAS || antigo.codigo == FOLGA_EXTRA || vm.trocaDoDia(novo.data) != null) return@mapNotNull null
        if (antigo.codigo == novo.codigo && antigo.entrada == novo.entrada && antigo.saida == novo.saida) null else antigo to novo
    }
    fun guardarComDecisoes() {
        val final = lista.map { n -> corrigidos[n.data] ?: if (n.data in manter) (vm.turno(n.data) ?: n) else n }
        vm.mudarNumeroEscala(numero)
        vm.guardarEscala(final)
    }
    fun txt(x: DiaEscala) = x.codigo + if (x.entrada.isNotBlank()) " (${x.entrada}–${x.saida})" else ""
    rever?.let { l ->
        val (antigo, novo) = l[pos]
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Alteração ${pos + 1} de ${l.size}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(dataLonga(novo.data), fontWeight = FontWeight.Bold)
                    Text("Antes: ${txt(antigo)}", color = CorPorPagar)
                    Text("Agora: ${txt(novo)}", color = CorServico, fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (pos + 1 < l.size) pos++ else { rever = null; guardarComDecisoes() }
                }) { Text("OK") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { corrigir = novo.data }) { Text("Alterar") }
                    TextButton(onClick = {
                        manter = manter + novo.data
                        if (pos + 1 < l.size) pos++ else { rever = null; guardarComDecisoes() }
                    }) { Text("Manter o antigo") }
                }
            }
        )
    }
    // Escolher à mão o serviço de um dia (a partir da lista ou de uma alteração).
    corrigir?.let { dia ->
        val opcoes = listOf("AT1" to ("00:00" to "08:00"), "AT2" to ("08:00" to "16:00"), "AT3" to ("16:00" to "00:00"),
            "PO1" to ("00:00" to "08:00"), "PO2" to ("08:00" to "16:00"), "PO3" to ("16:00" to "00:00"),
            "DSO" to ("" to ""), "DC" to ("" to ""), FOLGA_EXTRA to ("" to ""), FERIAS to ("" to ""))
        AlertDialog(
            onDismissRequest = { corrigir = null },
            title = { Text("Corrigir ${dataCurta(dia)}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    opcoes.chunked(4).forEach { linha ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            linha.forEach { (c, h) ->
                                OutlinedButton(onClick = {
                                    corrigidos = corrigidos + (dia to DiaEscala(dia, c, h.first, h.second))
                                    corrigir = null
                                    // Numa alteração em revisão, a correção conta como resposta e passa à seguinte.
                                    rever?.let { l -> if (l[pos].second.data == dia) { if (pos + 1 < l.size) pos++ else { rever = null; guardarComDecisoes() } } }
                                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(2.dp)) { Text(c, fontSize = 12.sp, maxLines = 1) }
                            }
                            repeat(4 - linha.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    if (dia in corrigidos) TextButton(onClick = { corrigidos = corrigidos - dia; corrigir = null }) {
                        Text("Voltar ao que diz o PDF", color = CorPorPagar)
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { corrigir = null }) { Text("Cancelar") } }
        )
    }
    AlertDialog(
        onDismissRequest = { vm.fecharEscala() },
        title = { Text("Escala de ${mesTxt(vm.mesEscala.atDay(1))}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(numero, { numero = it.filter { c -> c.isDigit() } }, label = { Text("O meu número na escala") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (lista.isEmpty()) {
                    Text("Não encontrei o número $numero nesta escala.", color = CorPorPagar)
                } else {
                    Text("${servico.size} dias de serviço. Fica só marcado no calendário: não conta horas nem dinheiro.",
                        style = MaterialTheme.typography.bodySmall)
                    // Cabeçalho das colunas (fica fixo; a lista desliza por baixo).
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(CorServico).padding(vertical = 4.dp, horizontal = 4.dp)) {
                        Text("Dia", Modifier.width(60.dp), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("Código", Modifier.width(56.dp), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("Horas", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                        Text("Carrega num dia para o corrigir antes de guardar.", style = MaterialTheme.typography.bodySmall)
                        lista.forEach { d0 ->
                            // O que corrigiste à mão aparece no lugar do PDF, a negrito e com ✎.
                            val d = corrigidos[d0.data] ?: d0
                            val corrigido = d0.data in corrigidos
                            val cor = if (corrigido) CorServico else if (d.trabalha) Color.Unspecified else CorFolgaTexto
                            Row(Modifier.fillMaxWidth().clickable { corrigir = d0.data }.padding(vertical = 3.dp)) {
                                Text("${d.data.dayOfMonth} ${nomeDia(d.data).take(3)}", Modifier.width(60.dp), color = cor)
                                Text(d.codigo, Modifier.width(56.dp), color = cor, fontWeight = FontWeight.SemiBold)
                                Text((if (d.trabalha) "${d.entrada}–${d.saida}" else if (d.eFerias) "férias" else "folga") + if (corrigido) "  ✎" else "",
                                    color = cor, fontSize = 13.sp, fontWeight = if (corrigido) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = lista.isNotEmpty(), onClick = {
                // Se a escala nova muda dias que já estavam marcados, confirma-se cada alteração com OK.
                val alt = alteracoes()
                if (alt.isEmpty()) guardarComDecisoes() else { manter = emptySet(); pos = 0; rever = alt }
            }) { Text("Guardar escala") }
        },
        dismissButton = { TextButton(onClick = { vm.fecharEscala() }) { Text("Cancelar") } }
    )
}

/* ---------------- Google Calendar: que calendários entram e para onde vão as notas ---------------- */

@Composable
private fun DialogoCalendarios(vm: AppViewModel, fechar: () -> Unit) {
    val ctx = LocalContext.current
    var perm by remember { mutableStateOf(Calendario.temPermissao(ctx)) }
    val pedir = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        perm = Calendario.temPermissao(ctx); if (perm) vm.recarregarNotasCal()
    }
    if (!perm) {
        AlertDialog(
            onDismissRequest = fechar,
            title = { Text("Google Calendar") },
            text = { Text("A app precisa de acesso ao calendário para trazer e guardar as notas. Se o pedido não aparecer, " +
                    "liga a permissão Calendário nas definições do telemóvel, em Aplicações.") },
            confirmButton = { TextButton(onClick = {
                pedir.launch(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR))
            }) { Text("Dar acesso") } },
            dismissButton = { TextButton(onClick = fechar) { Text("Fechar") } }
        )
        return
    }
    val cals = remember { Calendario.todos(ctx) }
    var ler by remember { mutableStateOf(Calendario.escolhidos(ctx)) }
    var destino by remember { mutableStateOf(Calendario.calendarioId(ctx)) }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Google Calendar") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (cals.isEmpty()) Text("Não encontrei nenhuma conta Google com calendário neste telemóvel.")
                else {
                    Text("Trazer para a app", fontWeight = FontWeight.Bold)
                    cals.groupBy { it.conta }.forEach { (conta, lista) ->
                        Text(conta, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        lista.forEach { k ->
                            val fixo = k.id == destino
                            Row(Modifier.fillMaxWidth().clickable(enabled = !fixo) { ler = if (k.id in ler) ler - k.id else ler + k.id },
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(k.id in ler || fixo, { v -> ler = if (v) ler + k.id else ler - k.id }, enabled = !fixo)
                                Text(k.nome + if (k.podeEscrever) "" else " (só leitura)")
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Text("Guardar as notas novas em", fontWeight = FontWeight.Bold)
                    cals.filter { it.podeEscrever }.forEach { k ->
                        Row(Modifier.fillMaxWidth().clickable { destino = k.id }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(k.id == destino, { destino = k.id })
                            Column {
                                Text(k.nome)
                                if (k.nome != k.conta) Text(k.conta, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Text("Entram os eventos dos últimos 5 anos e dos próximos 3. Depois fica ligado: o que mudares num lado muda no outro.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(enabled = cals.isNotEmpty(), onClick = {
            vm.importarCalendarios(ler + setOfNotNull(destino), destino); fechar()
        }) { Text("Importar") } },
        dismissButton = { TextButton(onClick = fechar) { Text("Fechar") } }
    )
}

/* ---------------- imprimir ou guardar o calendário anual das folgas ---------------- */

@Composable
private fun DialogoImprimirFolgas(vm: AppViewModel, anoInicial: Int, fechar: () -> Unit) {
    val ctx = LocalContext.current
    var ano by remember { mutableStateOf(anoInicial) }
    fun pdf(): ByteArray = CalendarioPdf.criar(ano, vm.numeroEscala, { d ->
        when {
            vm.turno(d)?.eFerias == true -> CalendarioPdf.Tipo.FERIAS
            vm.eFolga(d) -> CalendarioPdf.Tipo.FOLGA
            else -> CalendarioPdf.Tipo.NADA
        }
    }, Feriados.doAno(ano))
    val guardar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) {
            try {
                (ctx.contentResolver.openOutputStream(uri) ?: throw Exception("não consegui abrir o ficheiro")).use { it.write(pdf()) }
                Toast.makeText(ctx, "Calendário das folgas de $ano guardado.", Toast.LENGTH_LONG).show()
                fechar()
            } catch (e: Exception) {
                Toast.makeText(ctx, "Não consegui guardar: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
        }
    }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Calendário das folgas") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { ano-- }) { Icon(Icons.Filled.ChevronLeft, "Ano anterior") }
                    Text("$ano", Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { ano++ }) { Icon(Icons.Filled.ChevronRight, "Ano seguinte") }
                }
                Text("Os 12 meses numa folha A4 na vertical, com as folgas, as férias e os feriados.", style = MaterialTheme.typography.bodySmall)
                if (ano <= 2026) Text("Antes de dezembro de 2026 a app não tem a sequência das folgas.",
                    style = MaterialTheme.typography.bodySmall, color = CorPorPagar)
                Button(onClick = {
                    try { CalendarioPdf.imprimir(ctx, ano, pdf()); fechar() }
                    catch (e: Exception) { Toast.makeText(ctx, "Não consegui imprimir: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show() }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Print, null); Spacer(Modifier.width(8.dp)); Text("Imprimir agora")
                }
                OutlinedButton(onClick = {
                    try { guardar.launch(CalendarioPdf.nomeFicheiro(ano)) }
                    catch (_: ActivityNotFoundException) { Toast.makeText(ctx, "Este telemóvel não deixa escolher onde guardar.", Toast.LENGTH_LONG).show() }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Save, null); Spacer(Modifier.width(8.dp)); Text("Guardar PDF para depois")
                }
            }
        },
        confirmButton = { TextButton(onClick = fechar) { Text("Fechar") } }
    )
}

/* ---------------- mudar a sequência das folgas ---------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DialogoFolgas(vm: AppViewModel, fechar: () -> Unit) = SemanaSegunda {
    val ultima = vm.segundasFolga.maxOrNull() ?: Folgas.PADRAO
    // Começa o calendário na próxima segunda-feira.
    val sugestao = remember {
        var d = LocalDate.now()
        while (d.dayOfWeek != java.time.DayOfWeek.MONDAY) d = d.plusDays(1)
        d
    }
    val st = rememberDatePickerState(
        initialSelectedDateMillis = paraMillis(sugestao),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = deMillis(utcTimeMillis).dayOfWeek == java.time.DayOfWeek.MONDAY
        }
    )
    DatePickerDialog(
        onDismissRequest = fechar,
        confirmButton = {
            TextButton(enabled = st.selectedDateMillis != null, onClick = {
                st.selectedDateMillis?.let { vm.mudarFolgas(deMillis(it)) }
                fechar()
            }) { Text("Usar esta segunda") }
        },
        dismissButton = { TextButton(onClick = fechar) { Text("Cancelar") } }
    ) {
        Column {
            Text(
                "Escolhe a segunda-feira em que folgas só esse dia. A app refaz as folgas a partir daí " +
                    "(e da terça e quarta da semana antes), para sempre: fim de semana, sexta, quinta e sexta, " +
                    "quarta e quinta, terça e quarta, segunda… As folgas de antes ficam como estavam. " +
                    "Agora conta a partir de ${dataCurta(ultima)} de ${ultima.year}.",
                Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp),
                style = MaterialTheme.typography.bodyMedium
            )
            DatePicker(st, showModeToggle = false, title = null, headline = null)
        }
    }
}


/* ---------------- férias ---------------- */

@Composable
private fun DialogoFerias(vm: AppViewModel, fechar: () -> Unit) {
    var de by remember { mutableStateOf(LocalDate.now()) }
    var ate by remember { mutableStateOf(LocalDate.now().plusDays(6)) }
    // true = marcar férias; false = apagar férias (se te enganaste).
    var marcar by remember { mutableStateOf(true) }
    var paraApagar by remember { mutableStateOf<Pair<LocalDate, LocalDate>?>(null) }
    val periodos = vm.periodosFerias()
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Férias") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(marcar, { marcar = true }, label = { Text("Marcar férias") }, modifier = Modifier.weight(1f))
                    FilterChip(!marcar, { marcar = false }, label = { Text("Apagar férias") }, modifier = Modifier.weight(1f))
                }
                Text("Primeiro dia", style = MaterialTheme.typography.labelLarge)
                CampoData(de) { de = it; if (ate.isBefore(it)) ate = it }
                Text("Último dia", style = MaterialTheme.typography.labelLarge)
                CampoData(ate) { ate = it }
                // Carnaval: ver se está ligado e ligar/desligar aqui mesmo.
                val dataCarn = Feriados.pascoa(de.year).minusDays(47)
                Row(Modifier.fillMaxWidth().clickable { vm.mudarCarnaval(!Feriados.carnaval) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Carnaval como feriado", fontWeight = FontWeight.SemiBold)
                        Text((if (Feriados.carnaval) "Ligado" else "Desligado") + " · Carnaval de ${de.year}: ${dataCurta(dataCarn)}" +
                            (if (Feriados.carnaval) " (não conta como férias)" else " (conta como férias)"),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(Feriados.carnaval, { vm.mudarCarnaval(it) })
                }
                if (marcar && !ate.isBefore(de)) {
                    val n = Feriados.diasFerias(de, ate)
                    val fer = Feriados.nacionaisEmSemana(de, ate)
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CorFerias).padding(10.dp)) {
                        Text("Contam $n ${if (n == 1) "dia" else "dias"} de férias", color = CorFeriasTexto,
                            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text("Fins de semana, feriados nacionais e o feriado municipal não contam.", color = CorFeriasTexto,
                            style = MaterialTheme.typography.bodySmall)
                        fer.forEach { (d, nome) ->
                            Text("• ${dataCurta(d)} – $nome (não conta)", color = CorFeriasTexto, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(if (marcar) "Ficam marcadas no calendário, sem horas nem dinheiro."
                    else "Esses dias voltam ao que a escala dizia (ou ficam sem turno).",
                    style = MaterialTheme.typography.bodySmall)
                // Férias já marcadas: apagar um período inteiro com o caixote.
                if (periodos.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Férias marcadas", style = MaterialTheme.typography.labelLarge)
                    periodos.groupBy { it.first.year }.toSortedMap().forEach { (ano, ps) ->
                        val tot = ps.sumOf { (a, b) -> Feriados.diasFerias(a, b) }
                        Text("Total em $ano: $tot ${if (tot == 1) "dia" else "dias"} de férias", fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    periodos.forEach { (a, b) ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CorFerias).padding(start = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            val nd = Feriados.diasFerias(a, b)
                            Text((if (a == b) dataCurta(a) else "${dataCurta(a)} a ${dataCurta(b)}") + "  ($nd ${if (nd == 1) "dia" else "dias"})",
                                Modifier.weight(1f), color = CorFeriasTexto, fontWeight = FontWeight.SemiBold)
                            IconButton(onClick = { paraApagar = a to b }) { Icon(Icons.Filled.Delete, "Apagar estas férias", tint = CorPorPagar) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.ferias(de, ate, marcar); fechar() }) {
                Text(if (marcar) "Marcar férias" else "Apagar férias", color = if (marcar) Color.Unspecified else CorPorPagar)
            }
        },
        dismissButton = { TextButton(onClick = fechar) { Text("Cancelar") } }
    )
    paraApagar?.let { (a, b) ->
        AlertDialog(
            onDismissRequest = { paraApagar = null },
            title = { Text("Apagar estas férias?") },
            text = { Text(if (a == b) "Dia ${dataCurta(a)}." else "De ${dataCurta(a)} a ${dataCurta(b)}.") },
            confirmButton = { TextButton(onClick = { paraApagar = null; vm.ferias(a, b, false) }) { Text("Apagar", color = CorPorPagar) } },
            dismissButton = { TextButton(onClick = { paraApagar = null }) { Text("Cancelar") } }
        )
    }
}


/* ---------------- dias extra ganhos ---------------- */

/** Um dia ganho: quando o ganhei, quando o gozei e porquê. Toca para mudar. */
@Composable
private fun LinhaDiaGanho(g: DiaGanho, mudar: () -> Unit) {
    val cor = if (g.gozado == null) CorTroca else CorFolga
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(cor.copy(alpha = 0.12f))
        .border(1.dp, cor, RoundedCornerShape(10.dp)).clickable(onClick = mudar).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text("Ganho a ${DiasGanhos.data(g.ganho)}", fontWeight = FontWeight.Bold)
        Text(g.gozado?.let { "Gozado a ${DiasGanhos.data(it)}" } ?: "Por gozar", fontWeight = FontWeight.SemiBold, color = if (g.gozado == null) CorTroca else Color.Unspecified)
        if (g.nota.isNotBlank()) Text(g.nota, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Menu "Dias ganhos": quantos ganhei, quantos já gozei e a lista. */
@Composable
private fun DialogoDiasGanhos(vm: AppViewModel, fechar: () -> Unit) {
    var editar by remember { mutableStateOf<DiaGanho?>(null) }
    val l = vm.diasGanhos
    val porGozar = l.filter { it.gozado == null }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Dias ganhos") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (l.isEmpty()) Text("Ainda não tens dias ganhos. Carrega em \"Juntar\" para pores o primeiro.")
                else {
                    Text("Por gozar: ${porGozar.size}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text("Ganhei: ${l.size}  ·  Gozei: ${l.size - porGozar.size}", style = MaterialTheme.typography.bodyMedium)
                    // Primeiro os que faltam gozar.
                    (porGozar + l.filter { it.gozado != null }).forEach { g -> LinhaDiaGanho(g) { editar = g } }
                    Text("Toca num dia para o mudar ou apagar.", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { editar = DiaGanho(System.currentTimeMillis(), LocalDate.now()) }) { Text("Juntar") } },
        dismissButton = { TextButton(onClick = fechar) { Text("Fechar") } }
    )
    editar?.let { g -> DialogoEditarDiaGanho(vm, g) { editar = null } }
}

@Composable
private fun DialogoEditarDiaGanho(vm: AppViewModel, g: DiaGanho, fechar: () -> Unit) {
    val existe = vm.diasGanhos.any { it.id == g.id }
    var ganho by remember(g.id) { mutableStateOf(g.ganho) }
    var gozado by remember(g.id) { mutableStateOf(g.gozado) }
    var nota by remember(g.id) { mutableStateOf(g.nota) }
    var marcar by remember(g.id) { mutableStateOf(g.gozado == null || g.marcou) }
    var apagar by remember(g.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text(if (existe) "Dia ganho" else "Novo dia ganho") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Dia em que ganhei", style = MaterialTheme.typography.labelLarge)
                CampoData(ganho) { ganho = it }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Já tem dia para gozar", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Switch(gozado != null, { gozado = if (it) (g.gozado ?: LocalDate.now()) else null })
                }
                gozado?.let { dg ->
                    Text("Dia em que gozei (ou vou gozar)", style = MaterialTheme.typography.labelLarge)
                    CampoData(dg) { gozado = it }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Pôr esse dia como folga extra no calendário", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(marcar, { marcar = it })
                    }
                }
                OutlinedTextField(nota, { nota = it }, label = { Text("Porque ganhei este dia") }, minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                if (existe) TextButton(onClick = { apagar = true }) {
                    Icon(Icons.Filled.Delete, null, tint = CorPorPagar); Spacer(Modifier.width(6.dp)); Text("Apagar este dia ganho", color = CorPorPagar)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.guardarDiaGanho(g.copy(ganho = ganho, gozado = gozado, nota = nota), marcar); fechar() }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = fechar) { Text("Cancelar") } }
    )
    if (apagar) AlertDialog(
        onDismissRequest = { apagar = false },
        title = { Text("Apagar este dia ganho?") },
        text = { Text("Ganho a ${DiasGanhos.data(g.ganho)}." + if (g.marcou) " A folga extra que pôs no calendário também sai." else "") },
        confirmButton = { TextButton(onClick = { apagar = false; vm.apagarDiaGanho(g); fechar() }) { Text("Apagar", color = CorPorPagar) } },
        dismissButton = { TextButton(onClick = { apagar = false }) { Text("Cancelar") } }
    )
}

/** No cimo do dia, numa caixa turquesa: ganhei (ou gozo) um dia extra neste dia. Toca para mudar. */
@Composable
private fun AvisoDiaGanho(vm: AppViewModel, d: LocalDate) {
    var editar by remember(d) { mutableStateOf<DiaGanho?>(null) }
    vm.diasGanhos.filter { it.ganho == d || it.gozado == d }.forEach { g ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CorGanho).clickable { editar = g }
            .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Star, null, tint = CorGanhoTexto); Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(if (g.ganho == d) "Ganhaste um dia extra neste dia" else "Neste dia gozas um dia extra",
                    color = CorGanhoTexto, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text(if (g.ganho == d) (g.gozado?.let { "Gozado a ${DiasGanhos.data(it)}" } ?: "Ainda por gozar") else "Ganho a ${DiasGanhos.data(g.ganho)}",
                    color = CorGanhoTexto, fontWeight = FontWeight.SemiBold)
                if (g.nota.isNotBlank()) Text(g.nota, color = CorGanhoTexto)
            }
        }
    }
    editar?.let { g -> DialogoEditarDiaGanho(vm, g) { editar = null } }
}

/** Dentro do dia: a barra para registar um dia ganho e a lista de todos. */
@Composable
private fun BotoesDiaGanho(vm: AppViewModel, d: LocalDate) {
    var editar by remember(d) { mutableStateOf<DiaGanho?>(null) }
    var verTodos by remember(d) { mutableStateOf(false) }
    val jaTem = vm.diasGanhos.any { it.ganho == d }
    Column(Modifier.fillMaxWidth()) {
        Button(onClick = { editar = DiaGanho(System.currentTimeMillis(), d) }, modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = CorGanho, contentColor = CorGanhoTexto)) {
            Icon(Icons.Filled.Star, null); Spacer(Modifier.width(8.dp))
            Text(if (jaTem) "Ganhei mais um dia extra neste dia" else "Ganhei um dia extra neste dia", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        if (vm.diasGanhos.isNotEmpty()) TextButton(onClick = { verTodos = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Ver todos os dias ganhos (${vm.diasGanhos.count { it.gozado == null }} por gozar)")
        }
    }
    editar?.let { g -> DialogoEditarDiaGanho(vm, g) { editar = null } }
    if (verTodos) DialogoDiasGanhos(vm) { verTodos = false }
}


/* ---------------- turno da GNR no editor do dia (não conta dinheiro) ---------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CartaoGnr(vm: AppViewModel, d: LocalDate) {
    val tGuardado = vm.turno(d)
    val folga = vm.eFolga(d)
    val extrasGuardados = vm.extras(d)
    val trocaGuardada = vm.trocaDoDia(d)
    // Rascunho: podes experimentar turnos e trocas à vontade; só fica quando carregas em "Guardar GNR".
    var tRasc by remember(d, tGuardado) { mutableStateOf(tGuardado) }
    var trocaCom by remember(d, tGuardado, trocaGuardada) { mutableStateOf(trocaGuardada) }
    var exRasc by remember(d, extrasGuardados) { mutableStateOf(extrasGuardados) }
    // Texto livre do dia.
    val textoGuardado = vm.textoGnr(d)
    var texto by remember(d, textoGuardado) { mutableStateOf(textoGuardado) }
    // Valor do gratificado, em euros (total desse gratificado).
    val valorGuardado = vm.valorGratificado(d)
    var valorTxt by remember(d, valorGuardado) {
        mutableStateOf(if (valorGuardado > 0) "%.2f".format(java.util.Locale.ROOT, valorGuardado).removeSuffix(".00").replace('.', ',') else "")
    }
    val valorMal = valorTxt.isNotBlank() && valorTxt.replace(',', '.').toDoubleOrNull() == null
    val valorGrat = if (exRasc.any { it.first == "Gratificado" }) arred(valorTxt.replace(',', '.').toDoubleOrNull() ?: 0.0) else 0.0
    val t = tRasc
    val mudou = t != tGuardado || trocaCom != trocaGuardada || exRasc != extrasGuardados || texto.trim() != textoGuardado ||
        (!valorMal && valorGrat != valorGuardado)
    var outroE by remember(d) { mutableStateOf(if (t?.codigo == "Outro") t.entrada else "") }
    var outroS by remember(d) { mutableStateOf(if (t?.codigo == "Outro") t.saida else "") }
    var pedirTroca by remember(d) { mutableStateOf<Pair<DiaEscala, List<String>>?>(null) }
    // Troca escolhida na caixa amarela, à espera de confirmação: (o meu turno novo, colega, o meu turno do PDF).
    var confirmarTroca by remember(d) { mutableStateOf<Triple<DiaEscala, String, String>?>(null) }
    confirmarTroca?.let { (novo, com, meu) ->
        AlertDialog(
            onDismissRequest = { confirmarTroca = null },
            title = { Text("Fazer a troca?") },
            text = { Text("Ficas ${novo.codigo} e $com fica com o teu $meu, a ${dataCurta(d)}.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmarTroca = null
                    tRasc = novo; trocaCom = com
                    vm.guardarGnr(d, novo, com, exRasc, texto, valorGrat)
                }) { Text("Confirmar troca") }
            },
            dismissButton = { TextButton(onClick = { confirmarTroca = null }) { Text("Cancelar") } }
        )
    }
    pedirTroca?.let { (novo, colegas) ->
        AlertDialog(
            onDismissRequest = { pedirTroca = null },
            title = { Text("Trocaste com quem?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("No PDF estavas ${vm.meuCodigoPdf(d)}. Quem estava ${novo.codigo} fica com o teu turno.")
                    colegas.forEach { c ->
                        TextButton(onClick = { pedirTroca = null; tRasc = novo; trocaCom = c }, modifier = Modifier.fillMaxWidth()) {
                            Text(c, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    TextButton(onClick = { pedirTroca = null; tRasc = novo; trocaCom = null }, modifier = Modifier.fillMaxWidth()) {
                        Text("Ninguém, só mudar o meu turno", modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pedirTroca = null }) { Text("Cancelar") } }
        )
    }
    Quadro("GNR", "não conta para o dinheiro", Icons.Filled.Shield, CorServico,
        apagar = if (tGuardado != null || extrasGuardados.isNotEmpty() || textoGuardado.isNotBlank()) ({ vm.apagarGnrDia(d) }) else null) {
            // O turno numa caixa com a cor da GNR (serviço, folga ou férias).
            val g = gnrDoDia(folga, t)
            val fundoTurno = if (g.fundo == Color.Transparent) MaterialTheme.colorScheme.surfaceVariant else g.fundo
            val textoTurno = if (g.fundo == Color.Transparent) MaterialTheme.colorScheme.onSurfaceVariant else g.texto
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(fundoTurno).padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    when {
                        t == null -> if (folga) "Folga (da sequência)" else "Sem turno marcado"
                        t.trabalha -> "${t.codigo} das ${t.entrada} às ${t.saida}"
                        t.codigo == FOLGA_EXTRA -> "Folga extra"
                        t.eFerias -> "Férias"
                        else -> "${t.codigo} (folga)"
                    } + exRasc.joinToString("") { (tipo, e, s) -> "\n+ $tipo" + (if (e.isNotBlank() && s.isNotBlank()) " das $e às $s" else "") +
                        (if (tipo == "Gratificado" && valorGrat > 0) " · ${euros(valorGrat)}" else "") } +
                        (if (texto.isNotBlank()) "\n📝 ${texto.trim()}" else ""),
                    color = textoTurno, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium
                )
            }
            // Uma linha por pessoa: eu primeiro, depois os colegas.
            if (mudou) Text("Por guardar: carrega em \"Guardar GNR\" para ficar.", color = CorPorPagar, fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium)
            trocaCom?.let { com ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Troca com $com (no PDF estavas ${vm.meuCodigoPdf(d) ?: "?"})", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium, color = CorServico, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = {
                        // Desfazer a troca: volto ao meu serviço do PDF (com as horas dele), não fico com o do colega.
                        tRasc = vm.meuCodigoPdf(d)?.let { pdf -> horasDoCodigo(pdf).let { (e, s) -> DiaEscala(d, pdf, e, s) } }
                        trocaCom = null
                    }) { Text("Desfazer", color = CorPorPagar) }
                }
            }
            // Numa caixa amarela, para se ver bem quem está de serviço comigo.
            vm.linhasDoQuadro(d, t, trocaCom, exRasc.map { it.first })?.let { linhas ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFFFFF59D))
                        .border(1.dp, Color(0xFFF9A825), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val doPdf = vm.meuCodigoPdf(d)
                    // Num turno que não é o meu no PDF, os colegas desse turno podem ser escolhidos para a troca.
                    val podeTrocar = t != null && doPdf != null && t.codigo != doPdf && trocaCom == null && t.codigo != FERIAS
                    // A ver outro turno (sem troca): mostra só os militares desse turno, sem mim.
                    linhas.filter { !(podeTrocar && it.endsWith(": eu")) }.forEach { l ->
                        val cod = l.substringBefore(":").trim()
                        val nome = l.substringAfter(": ", "").trim()
                        // Qualquer colega deste turno (AT ou PO): fico com o código dele e ele com o meu do PDF.
                        val escolhivel = podeTrocar && nome != "eu" && nome.isNotBlank() && cod != doPdf && !cod.startsWith("Grat.")
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                                .then(if (escolhivel) Modifier.background(Color(0xFFFFE082)).clickable {
                                    val (e, sa) = vm.horasTurno(cod).takeIf { it.first.isNotBlank() } ?: ((t?.entrada ?: "") to (t?.saida ?: ""))
                                    confirmarTroca = Triple(DiaEscala(d, cod, e, sa), nome, doPdf ?: "")
                                } else Modifier)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(l, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Color(0xFF3E2723), fontWeight = FontWeight.Medium)
                            if (escolhivel) Text("Trocar", color = CorServico, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    if (podeTrocar && linhas.any { !it.endsWith(": eu") && !it.startsWith("Grat.") && it.substringBefore(":").trim() != doPdf })
                        Text("Para trocar, carrega no nome do colega.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF5D4037))
                }
            }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            TextButton(onClick = {
                if (!vm.mostrarAlerta(d)) android.widget.Toast.makeText(ctx,
                    "Não deu para mostrar: falta a autorização de notificações ou não há serviço neste dia.",
                    android.widget.Toast.LENGTH_LONG).show()
            }) { Icon(Icons.Filled.NotificationsActive, null); Spacer(Modifier.width(6.dp)); Text("Ver o alerta deste dia") }
            EscolherSom(TipoSom.ESCALA, "Som do alerta das 18h")
            var verAlarmes by remember { mutableStateOf(false) }
            TextButton(onClick = { verAlarmes = true }) {
                Icon(Icons.Filled.Alarm, null); Spacer(Modifier.width(6.dp)); Text("Alarme dos turnos")
            }
            if (verAlarmes) DialogoAlarmesTurno { verAlarmes = false }
            var verEscala by remember { mutableStateOf(false) }
            if (vm.escalaDoDia(d).isNotEmpty()) TextButton(onClick = { verEscala = true }) {
                Icon(Icons.Filled.Groups, null); Spacer(Modifier.width(6.dp)); Text("Ver a escala de todos neste dia")
            }
            if (verEscala) DialogoEscalaTodos(vm, d) { verEscala = false }
            // 16 quadradinhos, 4 por linha: AT1 AT2 AT3 Folga / PO1 PO2 PO3 Férias /
            // Gratificado Tribunal + 6 à medida (em branco até os configurares).
            // Carregar marca; voltar a carregar desmarca. Os à medida: carregar e manter para configurar.
            var configurar by remember { mutableStateOf<Int?>(null) }
            // Quadrado AT/PO a que se está a mudar o horário (carregar e manter).
            var horarioDe by remember { mutableStateOf<String?>(null) }
            @OptIn(ExperimentalFoundationApi::class)
            @Composable
            fun Quadrado(rotulo: String, sel: Boolean, mod: Modifier, vazio: Boolean = false, manter: (() -> Unit)? = null, onClick: () -> Unit) {
                val forma = RoundedCornerShape(8.dp)
                Box(
                    mod.height(44.dp).clip(forma)
                        .background(if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, forma)
                        .border(1.dp, if (vazio) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.outline, forma)
                        .combinedClickable(onClick = onClick, onLongClick = manter),
                    contentAlignment = Alignment.Center
                ) {
                    if (vazio) Icon(Icons.Filled.Add, "Configurar quadrado", tint = MaterialTheme.colorScheme.outline)
                    else Text(rotulo, fontWeight = FontWeight.SemiBold, fontSize = if (rotulo.length > 8) 11.sp else 14.sp, maxLines = 1,
                        color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                }
            }
            val ex = exRasc
            fun alternarExtra(tipo: String, e: String = "", s: String = "") {
                val sel = ex.any { it.first == tipo }
                exRasc = if (sel) ex.filter { it.first != tipo } else (ex + Triple(tipo, e, s)).sortedBy { it.first }
            }
            listOf("AT", "PO").forEach { tipo ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("1", "2", "3").forEach { n ->
                        val c = tipo + n
                        val (e, sa) = vm.horasTurno(c)
                        val codEscala = vm.horasTurnoNome(c).ifBlank { c }
                        val sel = t?.let { Codigos.slot(it.codigo) } == c
                        Quadrado(codEscala, sel, Modifier.weight(1f), manter = { horarioDe = c }) {
                            // Só mostra quem está nesse turno; a troca faz-se carregando no nome do colega.
                            if (sel) { tRasc = null; trocaCom = null }
                            else { tRasc = DiaEscala(d, codEscala, e, sa); trocaCom = null }
                        }
                    }
                    if (tipo == "AT") {
                        val sel = t?.codigo == FOLGA_EXTRA
                        Quadrado("Folga", sel, Modifier.weight(1f)) { tRasc = if (sel) null else DiaEscala(d, FOLGA_EXTRA, "", ""); trocaCom = null }
                    } else {
                        val sel = t?.codigo == FERIAS
                        Quadrado("Férias", sel, Modifier.weight(1f)) { tRasc = if (sel) null else DiaEscala(d, FERIAS, "", ""); trocaCom = null }
                    }
                }
            }
            // Linhas 3 e 4: Gratificado, Tribunal e os 6 à medida.
            val celulas: List<@Composable RowScope.() -> Unit> = listOf<@Composable RowScope.() -> Unit>(
                { Quadrado("Gratificado", ex.any { it.first == "Gratificado" }, Modifier.weight(1f)) { alternarExtra("Gratificado") } },
                { Quadrado("Tribunal", ex.any { it.first == "Tribunal" }, Modifier.weight(1f)) { alternarExtra("Tribunal") } }
            ) + vm.quadrados.mapIndexed { i, q ->
                val f: @Composable RowScope.() -> Unit = {
                    if (q.nome.isBlank()) Quadrado("", false, Modifier.weight(1f), vazio = true, manter = { configurar = i }) { configurar = i }
                    else {
                        val sel = if (q.tipo == "turno") t?.codigo == q.nome else ex.any { it.first == q.nome }
                        Quadrado(q.nome, sel, Modifier.weight(1f), manter = { configurar = i }) {
                            if (q.tipo == "turno") { tRasc = if (sel) null else DiaEscala(d, q.nome, q.entrada, q.saida); trocaCom = null }
                            else alternarExtra(q.nome, q.entrada, q.saida)
                        }
                    }
                }
                f
            }
            celulas.chunked(4).forEach { linha ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { linha.forEach { it() } }
            }
            Text("Os quadrados com + são para configurares: carrega neles. Para mudar o horário de um AT ou PO, " +
                    "ou um quadrado já configurado, carrega e mantém.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            configurar?.let { i -> DialogoQuadrado(vm, i) { configurar = null } }
            horarioDe?.let { cod ->
                DialogoHorarioTurno(vm, cod, fechar = { horarioDe = null }) { e, sa ->
                    // Se este dia tem esse turno, passa logo a ter o horário novo.
                    t?.let { tt ->
                        if (Codigos.slot(tt.codigo) == cod) tRasc = tt.copy(
                            codigo = vm.horasTurnoNome(cod).ifBlank { cod },
                            entrada = e.ifBlank { tt.entrada }, saida = sa.ifBlank { tt.saida })
                    }
                }
            }
            fun mudarEx(tipo: String, e: String, s: String) { exRasc = exRasc.map { if (it.first == tipo) Triple(tipo, e, s) else it } }
            ex.forEach { (tipo, e0, s0) ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tipo, Modifier.width(92.dp), fontWeight = FontWeight.SemiBold)
                    BotaoHora("Entrada", e0, Modifier.weight(1f)) { mudarEx(tipo, it, s0) }
                    BotaoHora("Saída", s0, Modifier.weight(1f)) { mudarEx(tipo, e0, it) }
                }
                if (tipo == "Gratificado") OutlinedTextField(value = valorTxt, onValueChange = { v -> valorTxt = v.filter { it.isDigit() || it == ',' || it == '.' } },
                    label = { Text("Valor do gratificado (€)") }, singleLine = true, isError = valorMal, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                val (local, cols) = vm.detalheExtra(d, tipo)
                if (tipo == "Gratificado") vm.trocaGratificado(d)?.let { com ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CorTroca.copy(alpha = 0.15f))
                        .border(1.5.dp, CorTroca, RoundedCornerShape(10.dp)).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("⇄ Gratificado trocado com ${vm.nomeDoNumero(com)}", Modifier.weight(1f),
                            color = Color(0xFF5D2A00), fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = { vm.desfazerTrocaGratificado(d) }) { Text("Desfazer troca", color = CorPorPagar) }
                    }
                }
                if (local.isNotBlank()) Text("📍 $local", style = MaterialTheme.typography.bodyMedium)
                cols.filter { it != vm.numeroEscala }.takeIf { it.isNotEmpty() }?.let { c ->
                    Text("Com: " + c.sortedBy { it.toIntOrNull() ?: 0 }.joinToString(", ") { vm.nomeDoNumero(it) }, style = MaterialTheme.typography.bodyMedium)
                }
            }
            OutlinedTextField(value = texto, onValueChange = { texto = it }, label = { Text("Texto") },
                minLines = 2, modifier = Modifier.fillMaxWidth())
            Text("Outro horário", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BotaoHora("Entrada", outroE, Modifier.weight(1f)) { outroE = it }
                BotaoHora("Saída", outroS, Modifier.weight(1f)) { outroS = it }
                TextButton(enabled = outroE.isNotBlank() && outroS.isNotBlank(),
                    onClick = { tRasc = DiaEscala(d, "Outro", outroE, outroS); trocaCom = null }) { Text("Pôr") }
            }
            if (t != null) TextButton(onClick = { tRasc = null; trocaCom = null }) { Text("Tirar o turno deste dia", color = CorPorPagar) }
            BotaoGuardarQuadro("Guardar GNR", mudou, CorServico) { vm.guardarGnr(d, t, trocaCom, exRasc, texto, valorGrat) }
    }
}

/** Setinhas para passar ao dia anterior/seguinte sem voltar ao mês. */
@Composable
private fun NavegarDias(vm: AppViewModel, d: LocalDate) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(onClick = { vm.abrir(d.minusDays(1)) }) {
            Icon(Icons.Filled.ChevronLeft, null); Text("Dia ${d.minusDays(1).dayOfMonth}")
        }
        Text("deslizar ⇆", Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FilledTonalButton(onClick = { vm.abrir(d.plusDays(1)) }) {
            Text("Dia ${d.plusDays(1).dayOfMonth}"); Icon(Icons.Filled.ChevronRight, null)
        }
    }
}

/** Um quadro bem definido: faixa colorida com o título e moldura da mesma cor. */
@Composable
private fun Quadro(titulo: String, subtitulo: String?, icone: androidx.compose.ui.graphics.vector.ImageVector, cor: Color,
                   apagar: (() -> Unit)? = null, conteudo: @Composable ColumnScope.() -> Unit) {
    val forma = RoundedCornerShape(14.dp)
    var confirmar by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(forma).border(2.dp, cor, forma).background(MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().background(cor).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icone, null, tint = Color.White); Spacer(Modifier.width(10.dp))
            Text(titulo, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            subtitulo?.let { Text(it, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall) }
            if (apagar != null) IconButton(onClick = { confirmar = true }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Delete, "Apagar $titulo", tint = Color.White)
            }
        }
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = conteudo)
    }
    if (confirmar && apagar != null) AlertDialog(
        onDismissRequest = { confirmar = false },
        title = { Text("Apagar o quadro $titulo?") },
        text = { Text("Apaga só o que está no quadro $titulo deste dia. O resto fica como está.") },
        confirmButton = { TextButton(onClick = { confirmar = false; apagar() }) { Text("Apagar", color = CorPorPagar) } },
        dismissButton = { TextButton(onClick = { confirmar = false }) { Text("Cancelar") } }
    )
}


/* ---------------- notas no Google Calendar ---------------- */

private val OPCOES_AVISO = listOf(
    0 to "Na hora", 15 to "15 min antes", 30 to "30 min antes", 60 to "1 h antes",
    120 to "2 h antes", 1440 to "1 dia antes", 2880 to "2 dias antes", 10080 to "1 semana antes"
)

/** As notas do dia que estão no Google Calendar, uma caixa cada, e o botão para juntar mais. */
@Composable
private fun NotasCalendario(vm: AppViewModel, d: LocalDate) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var perm by remember { mutableStateOf(Calendario.temPermissao(ctx)) }
    val pedir = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { perm = Calendario.temPermissao(ctx); if (perm) vm.recarregarNotasCal() }
    if (!perm) {
        Text("Para as notas irem para o Google Calendar, a app precisa de acesso ao calendário.",
            style = MaterialTheme.typography.bodyMedium)
        Button(onClick = {
            pedir.launch(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR))
        }, modifier = Modifier.fillMaxWidth()) { Text("Dar acesso ao calendário") }
        return
    }
    val lista = vm.notasCalDia(d)
    var novas by remember(d) { mutableStateOf(if (lista.isEmpty()) 1 else 0) }
    lista.forEach { n -> key(n.id) { CaixaNota(vm, n) {} } }
    repeat(novas) { i -> key("nova$i") { CaixaNota(vm, NotaCal(data = d, texto = "")) { novas = (novas - 1).coerceAtLeast(0) } } }
    OutlinedButton(onClick = { novas++ }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("Nota")
    }
    EscolherSom(TipoSom.NOTAS, "Som dos alarmes das notas")
}

/** Uma nota: texto, alarme (hora) e avisos com antecedência. Guarda e apaga no Google Calendar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaixaNota(vm: AppViewModel, n: NotaCal, fechar: () -> Unit) {
    var texto by remember(n) { mutableStateOf(n.texto) }
    var hora by remember(n) { mutableStateOf(n.hora?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "") }
    var avisos by remember(n) { mutableStateOf(n.avisos.toSet().ifEmpty { setOf(0) }) }
    var apagarDepois by remember(n) { mutableStateOf(n.apagarDepois) }
    var confirmar by remember { mutableStateOf(false) }
    // Ficheiros escolhidos numa nota nova, antes de a guardar (vão com ela ao carregar em "Guardar nota").
    var porAnexar by remember(n) { mutableStateOf<List<Pair<android.net.Uri, String?>>>(emptyList()) }
    val horaLida = hora.takeIf { it.isNotBlank() }?.let { java.time.LocalTime.parse(it) }
    val mudou = texto.trim() != n.texto.trim() || horaLida != n.hora || apagarDepois != n.apagarDepois ||
        (horaLida != null && avisos != n.avisos.toSet().ifEmpty { setOf(0) })
    val forma = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().clip(forma).border(1.5.dp, CorNota, forma)) {
    // Faixa de cima com o caixote à direita, como nos outros quadros.
    Row(Modifier.fillMaxWidth().background(CorNota).padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.EditNote, null, tint = Color.White, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
        Text(when { n.id == 0L -> "Nota nova"; !n.daApp -> "Do Google Calendar"; else -> "Nota no calendário" } + (if (n.calendario.isNotBlank()) " · ${n.calendario}" else ""), color = Color.White,
            fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (!n.repete && !n.soLer) IconButton(onClick = { if (n.id > 0) confirmar = true else fechar() }, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.Delete, "Apagar nota", tint = Color.White)
        }
    }
    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (n.repete || n.soLer) {
            // Eventos que se repetem: mostram-se, mas mudam-se no Google Calendar (para não estragar a série).
            Text(n.texto, style = MaterialTheme.typography.bodyLarge)
            n.hora?.let { Text("Às %02d:%02d".format(it.hour, it.minute), style = MaterialTheme.typography.bodyMedium) }
            Text(if (n.soLer) "Calendário só de leitura: não se muda na app." else "Evento que se repete: muda-o no Google Calendar.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        OutlinedTextField(
            texto, { texto = it }, placeholder = { Text("Escreve a nota…") },
            modifier = Modifier.fillMaxWidth(), minLines = 2,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Alarm, null, tint = CorNota); Spacer(Modifier.width(8.dp))
            BotaoHora("Alarme", hora, Modifier.weight(1f)) { hora = it }
        }
        if (horaLida != null) {
            Text("Avisar:", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OPCOES_AVISO.forEach { (min, rotulo) ->
                    FilterChip(
                        selected = min in avisos,
                        onClick = { avisos = if (min in avisos) avisos - min else avisos + min },
                        label = { Text(rotulo) }
                    )
                }
            }
        } else Text("Sem alarme: fica como evento de dia inteiro.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Apagar sozinho depois de passar (da app e do Google Calendar).
        Row(Modifier.fillMaxWidth().clickable { apagarDepois = !apagarDepois }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Delete, null, tint = CorNota); Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Apagar sozinho no dia seguinte", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text("Depois de passar, sai da app e do Google Calendar.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(apagarDepois, { apagarDepois = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Button(
                enabled = texto.isNotBlank() && (mudou || n.id == 0L),
                onClick = {
                    val nova = NotaCal(n.id, n.data, texto.trim(), horaLida,
                        if (horaLida != null) avisos.sorted() else emptyList(), n.chave, n.daApp, apagarDepois = apagarDepois)
                    if (n.id == 0L && porAnexar.isNotEmpty()) vm.guardarNotaComAnexos(nova, porAnexar)
                    else vm.guardarNotaCal(nova)
                    fechar()
                },
                colors = ButtonDefaults.buttonColors(containerColor = CorNota)
            ) { Icon(Icons.Filled.Check, null); Spacer(Modifier.width(6.dp)); Text("Guardar nota") }
        }
        if (!COLEGAS) AnexosDaNota(vm, n, porAnexar, { porAnexar = porAnexar + it }, { porAnexar = porAnexar - it })
    }
    }
    if (confirmar) AlertDialog(
        onDismissRequest = { confirmar = false },
        title = { Text("Apagar esta nota?") },
        text = { Text("Sai da app e do Google Calendar." +
            if (vm.anexosDaNota(n.chave).isNotEmpty()) " Os anexos desta nota também vão para o lixo do Google Drive." else "") },
        confirmButton = { TextButton(onClick = { confirmar = false; vm.apagarNotaCal(n.id); fechar() }) { Text("Apagar", color = CorPorPagar) } },
        dismissButton = { TextButton(onClick = { confirmar = false }) { Text("Cancelar") } }
    )
}


/** Botão para escolher o som do alerta das 18h (abre a lista de sons do telemóvel). */
@Composable
private fun EscolherSom(tipo: TipoSom, titulo: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var nome by remember { mutableStateOf(Sons.nomeSom(ctx, tipo)) }
    val escolher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) {
            val som: android.net.Uri? = if (android.os.Build.VERSION.SDK_INT >= 33)
                r.data?.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI, android.net.Uri::class.java)
            else @Suppress("DEPRECATION") r.data?.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            Sons.mudarSom(ctx, tipo, som)
            nome = Sons.nomeSom(ctx, tipo)
        }
    }
    TextButton(onClick = {
        escolher.launch(android.content.Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_ALL)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, titulo)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Sons.somEscolhido(ctx, tipo))
        })
    }) { Icon(Icons.Filled.MusicNote, null); Spacer(Modifier.width(6.dp)); Text("$titulo: $nome") }
}


/* ---------------- anexos das notas ---------------- */

/** Abre um anexo: no Drive se já lá estiver, senão a cópia do telemóvel. */
private fun abrirAnexo(ctx: android.content.Context, a: Anexo) {
    try {
        val i = if (a.url.isNotBlank()) android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(a.url))
        else {
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".ficheiros", java.io.File(a.caminho))
            android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, a.tipo)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        android.widget.Toast.makeText(ctx, "Não há nenhuma app para abrir este ficheiro.", android.widget.Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun LinhaAnexo(a: Anexo, apagar: (() -> Unit)?, ctx: android.content.Context) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CorNota.copy(alpha = 0.10f))
            .clickable { abrirAnexo(ctx, a) }.padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(when { a.eImagem -> Icons.Filled.Image; a.ePdf -> Icons.Filled.PictureAsPdf; else -> Icons.Filled.AttachFile },
            null, tint = CorNota)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(a.nome, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (a.classe.isNotBlank()) Text(a.classe, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            if (a.id.isBlank()) Text("Ainda só no telemóvel · vai para o Drive", style = MaterialTheme.typography.labelSmall, color = CorPorPagar)
        }
        if (apagar != null) IconButton(onClick = apagar) { Icon(Icons.Filled.Delete, "Apagar anexo", tint = CorPorPagar) }
    }
}

/** Anexos de uma nota guardada: lista, tirar foto e escolher ficheiro (foto, captura de ecrã, PDF…). */
@Composable
private fun AnexosDaNota(
    vm: AppViewModel, n: NotaCal,
    porAnexar: List<Pair<android.net.Uri, String?>> = emptyList(),
    juntar: (Pair<android.net.Uri, String?>) -> Unit = {},
    tirar: (Pair<android.net.Uri, String?>) -> Unit = {}
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val nova = n.id == 0L
    var paraApagar by remember { mutableStateOf<Anexo?>(null) }
    var fotoUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val escolher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) { if (nova) juntar(uri to null) else vm.anexar(n, uri) } }
    val tirarFoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture()
    ) { ok ->
        val u = fotoUri
        val nome = "Foto ${java.time.LocalDateTime.now().toString().take(16).replace('T', ' ').replace(':', 'h')}.jpg"
        if (ok && u != null) { if (nova) juntar(u to nome) else vm.anexar(n, u, nome) }
    }
    val lista = vm.anexosDaNota(n.chave)
    if (lista.isNotEmpty() || porAnexar.isNotEmpty()) Text("Anexos", style = MaterialTheme.typography.labelLarge)
    lista.forEach { a -> LinhaAnexo(a, { paraApagar = a }, ctx) }
    // Nota nova: os ficheiros escolhidos ficam aqui até guardares a nota.
    porAnexar.forEach { p ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CorNota.copy(alpha = 0.10f)).padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.AttachFile, null, tint = CorNota); Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(p.second ?: (p.first.lastPathSegment?.substringAfterLast('/') ?: "Ficheiro"), fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text("Vai com a nota quando a guardares", style = MaterialTheme.typography.labelSmall, color = CorPorPagar)
            }
            IconButton(onClick = { tirar(p) }) { Icon(Icons.Filled.Close, "Tirar", tint = CorPorPagar) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val pasta = java.io.File(ctx.cacheDir, "fotos").apply { mkdirs() }
            val f = java.io.File(pasta, "foto_${System.currentTimeMillis()}.jpg")
            val u = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".ficheiros", f)
            fotoUri = u
            tirarFoto.launch(u)
        }, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.PhotoCamera, null); Spacer(Modifier.width(6.dp)); Text("Foto") }
        OutlinedButton(onClick = { escolher.launch(arrayOf("image/*", "application/pdf", "*/*")) }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.AttachFile, null); Spacer(Modifier.width(6.dp)); Text("Ficheiro")
        }
    }
    paraApagar?.let { a ->
        AlertDialog(
            onDismissRequest = { paraApagar = null },
            title = { Text("Apagar este anexo?") },
            text = { Text("${a.nome} sai da nota e vai para o lixo do Google Drive.") },
            confirmButton = { TextButton(onClick = { paraApagar = null; vm.apagarAnexo(a) }) { Text("Apagar", color = CorPorPagar) } },
            dismissButton = { TextButton(onClick = { paraApagar = null }) { Text("Cancelar") } }
        )
    }
}

/* ---------------- pesquisa nas notas e anexos ---------------- */

private data class Achado(val data: LocalDate, val titulo: String, val texto: String, val anexos: List<Anexo>)

/** Pesquisa por palavras em todas as notas (calendário e antigas) e no texto lido dos anexos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Pesquisa(vm: AppViewModel) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var q by remember { mutableStateOf("") }
    val todos = remember(vm.notasCal, vm.anexos, vm.dias, vm.notasSoltas, vm.previstos) {
        val l = mutableListOf<Achado>()
        val usados = mutableSetOf<Anexo>()
        vm.notasCal.values.flatten().forEach { n ->
            val ax = vm.anexosDaNota(n.chave); usados += ax
            l += Achado(n.data, n.texto.lines().first(), n.texto, ax)
        }
        // Anexos cuja nota não está no calendário carregado.
        (vm.anexos - usados).groupBy { it.data + "|" + it.nota }.forEach { (_, ax) ->
            dataOuNull(ax.first().data)?.let { l += Achado(it, ax.first().titulo, "", ax) }
        }
        vm.dias.filter { it.notas.isNotBlank() }.forEach { d -> d.dData?.let { l += Achado(it, d.notas.lines().first(), d.notas, emptyList()) } }
        vm.notasSoltas.forEach { s -> dataOuNull(s.data)?.let { l += Achado(it, s.notas.lines().first(), s.notas, emptyList()) } }
        vm.previstos.filter { it.notas.isNotBlank() }.forEach { p -> p.dData?.let { l += Achado(it, p.notas.lines().first(), p.notas, emptyList()) } }
        l.sortedByDescending { it.data }
    }
    val palavras = Anexos.semAcentos(q).split(Regex("\\s+")).filter { it.isNotBlank() }
    val achados = if (palavras.isEmpty()) emptyList() else todos.filter { a ->
        val tudo = Anexos.semAcentos(a.titulo + " " + a.texto + " " + a.anexos.joinToString(" ") { it.nome + " " + it.titulo + " " + it.classe + " " + it.texto })
        palavras.all { it in tudo }
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Pesquisar nas notas") }, colors = barra(),
            navigationIcon = { IconButton(onClick = { vm.aPesquisar = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } }
        )
    }) { pad ->
        Column(Modifier.padding(pad).imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                q, { q = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                placeholder = { Text("Ex.: televisão, fatura, Worten…") }
            )
            if (palavras.isNotEmpty()) Text(
                if (achados.isEmpty()) "Nada encontrado." else "${achados.size} " + if (achados.size == 1) "nota encontrada" else "notas encontradas",
                style = MaterialTheme.typography.labelLarge
            )
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                achados.forEach { a ->
                    val forma = RoundedCornerShape(12.dp)
                    Column(
                        Modifier.fillMaxWidth().clip(forma).border(1.5.dp, CorNota, forma)
                            .clickable { vm.aPesquisar = false; vm.abrir(a.data) }.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(dataLonga(a.data), style = MaterialTheme.typography.labelLarge, color = CorNota)
                        Text(a.titulo, fontWeight = FontWeight.Bold)
                        a.texto.lines().drop(1).joinToString(" ").takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        }
                        a.anexos.forEach { ax -> LinhaAnexo(ax, null, ctx) }
                    }
                }
            }
        }
    }
}


/* ---------------- folha dos gratificados ---------------- */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DialogoGratificados(vm: AppViewModel, lista: List<Gratificado>) {
    val meu = vm.numeroEscala.trim()
    val meus = lista.filter { meu in it.militares }
    // Por defeito, só os gratificados em que estou (podes escolher outros).
    var escolhidos by remember(lista) { mutableStateOf(meus.toSet()) }
    // Gratificados que faço por troca: gratificado → número do colega que o devia fazer.
    var trocas by remember(lista) { mutableStateOf(mapOf<Gratificado, String>()) }
    AlertDialog(
        onDismissRequest = { vm.gratificadosLidos = null },
        title = { Text("Gratificados") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    (if (meus.isEmpty()) "Encontrei ${lista.size} gratificado(s), mas o teu número ($meu) não aparece em nenhum. Podes escolher à mão."
                    else "Estás em ${meus.size} de ${lista.size}. Marca os que queres guardar.") +
                        " Se fores fazer o gratificado de um colega (troca), toca no nome dele.",
                    style = MaterialTheme.typography.bodySmall
                )
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lista.forEach { g ->
                        val sel = g in escolhidos
                        val forma = RoundedCornerShape(10.dp)
                        Row(
                            Modifier.fillMaxWidth().clip(forma)
                                .background(if (meu in g.militares) Color(0xFFFFF59D) else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { escolhidos = if (sel) escolhidos - g else escolhidos + g }.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(sel, { escolhidos = if (sel) escolhidos - g else escolhidos + g })
                            Column(Modifier.weight(1f)) {
                                Text("${dataCurta(g.data)} · ${g.entrada}–${g.saida}", fontWeight = FontWeight.Bold)
                                if (g.local.isNotBlank()) Text("📍 ${g.local}", style = MaterialTheme.typography.bodySmall)
                                if (meu in g.militares) Text(g.militares.joinToString(", ") { if (it == meu) "eu" else vm.nomeDoNumero(it) },
                                    style = MaterialTheme.typography.bodySmall)
                                else FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    g.militares.forEach { n ->
                                        val esc = trocas[g] == n
                                        Text((if (esc) "⇄ eu em vez de " else "") + vm.nomeDoNumero(n),
                                            Modifier.clip(RoundedCornerShape(8.dp))
                                                .background(if (esc) CorTroca else MaterialTheme.colorScheme.surface)
                                                .border(1.dp, if (esc) CorTroca else MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                                                .clickable {
                                                    trocas = if (esc) trocas - g else trocas + (g to n)
                                                    if (!esc) escolhidos = escolhidos + g
                                                }
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            color = if (esc) Color.White else MaterialTheme.colorScheme.onSurface,
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = escolhidos.isNotEmpty(), onClick = { vm.guardarGratificados(escolhidos.toList(), trocas.filterKeys { it in escolhidos }) }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = { vm.gratificadosLidos = null }) { Text("Cancelar") } }
    )
}


/** Botão "Guardar" de cada quadro: só o que está nesse quadro fica guardado. */
@Composable
private fun BotaoGuardarQuadro(texto: String, ativo: Boolean, cor: Color, guardar: () -> Unit) {
    Button(
        onClick = guardar, enabled = ativo, modifier = Modifier.fillMaxWidth().height(48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = cor)
    ) { Icon(Icons.Filled.Check, null); Spacer(Modifier.width(8.dp)); Text(texto) }
}


/* ---------------- tarefas: visto e alarme ---------------- */

private fun quandoTxt(q: java.time.LocalDateTime): String {
    val hoje = LocalDate.now()
    val dia = when (q.toLocalDate()) {
        hoje -> "Hoje"
        hoje.plusDays(1) -> "Amanhã"
        else -> "%02d/%02d".format(q.dayOfMonth, q.monthValue)
    }
    return "$dia %02d:%02d".format(q.hour, q.minute)
}

@Composable
private fun VistaTarefas(vm: AppViewModel) {
    var nova by remember { mutableStateOf("") }
    var alarmeDe by remember { mutableStateOf<Tarefa?>(null) }
    var editar by remember { mutableStateOf<Tarefa?>(null) }
    var limpar by remember { mutableStateOf(false) }
    val porFazer = vm.tarefas.filter { !it.feita }
    val feitas = vm.tarefas.filter { it.feita }
    fun juntar() { if (nova.isNotBlank()) { vm.novaTarefa(nova); nova = "" } }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            when {
                vm.tarefas.isEmpty() -> "Ainda não há tarefas."
                porFazer.isEmpty() -> "Tudo feito! ✓"
                else -> "${porFazer.size} por fazer · ${feitas.size} feita" + if (feitas.size == 1) "" else "s"
            },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = if (vm.tarefas.isNotEmpty() && porFazer.isEmpty()) CorPago else Color.Unspecified
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                nova, { nova = it }, placeholder = { Text("Nova tarefa…") },
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { juntar() })
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = { juntar() }, enabled = nova.isNotBlank(), modifier = Modifier.size(52.dp)) {
                Icon(Icons.Filled.Add, "Juntar tarefa")
            }
        }
        porFazer.forEach { t -> key(t.id) { LinhaTarefa(vm, t, { alarmeDe = t }, { editar = t }) } }
        if (feitas.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Feitas", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = CorPago)
                TextButton(onClick = { limpar = true }) {
                    Icon(Icons.Filled.DeleteSweep, null); Spacer(Modifier.width(4.dp)); Text("Apagar as feitas")
                }
            }
            feitas.forEach { t -> key(t.id) { LinhaTarefa(vm, t, { alarmeDe = t }, { editar = t }) } }
        }
        Spacer(Modifier.height(4.dp))
        EscolherSom(TipoSom.TAREFAS, "Som dos alarmes das tarefas")
        Spacer(Modifier.height(16.dp))
    }
    alarmeDe?.let { t -> DialogoAlarmeTarefa(t, fechar = { alarmeDe = null }) { vm.alarmeTarefa(t, it) } }
    editar?.let { t -> DialogoEditarTarefa(vm, t) { editar = null } }
    if (limpar) AlertDialog(
        onDismissRequest = { limpar = false },
        title = { Text("Apagar as tarefas feitas?") },
        text = { Text("Saem da lista as ${feitas.size} tarefas com visto.") },
        confirmButton = { TextButton(onClick = { limpar = false; vm.apagarFeitas() }) { Text("Apagar", color = CorPorPagar) } },
        dismissButton = { TextButton(onClick = { limpar = false }) { Text("Cancelar") } }
    )
}

/** Uma tarefa: visto à esquerda, texto e, à frente, o botão do alarme. */
@Composable
private fun LinhaTarefa(vm: AppViewModel, t: Tarefa, abrirAlarme: () -> Unit, abrirEditar: () -> Unit) {
    val passou = t.alarme?.isBefore(java.time.LocalDateTime.now()) == true
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (t.feita) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = t.feita, onCheckedChange = { vm.marcarTarefa(t, it) },
                colors = CheckboxDefaults.colors(checkedColor = CorPago)
            )
            Column(Modifier.weight(1f).clickable { abrirEditar() }.padding(vertical = 10.dp)) {
                Text(
                    t.texto,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (t.feita) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
                    color = if (t.feita) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
                )
            }
            if (!t.feita) {
                val q = t.alarme
                if (q != null) {
                    AssistChip(
                        onClick = abrirAlarme,
                        label = { Text(quandoTxt(q), fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(if (passou) Icons.Filled.AlarmOff else Icons.Filled.Alarm, null,
                            tint = if (passou) CorPorPagar else CorNota, modifier = Modifier.size(18.dp)) }
                    )
                } else IconButton(onClick = abrirAlarme) {
                    Icon(Icons.Filled.AlarmAdd, "Pôr alarme", tint = CorNota)
                }
            }
        }
    }
}

/** Escolher o dia e a hora do alarme de uma tarefa. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DialogoAlarmeTarefa(t: Tarefa, fechar: () -> Unit, guardar: (java.time.LocalDateTime?) -> Unit) {
    val base = t.alarme ?: java.time.LocalDateTime.now().plusHours(1).withMinute(0)
    var dia by remember { mutableStateOf(base.toLocalDate()) }
    val st = rememberTimePickerState(initialHour = base.hour, initialMinute = base.minute, is24Hour = true)
    val quando = dia.atTime(st.hour, st.minute)
    val noPassado = !quando.isAfter(java.time.LocalDateTime.now())
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Alarme da tarefa") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(t.texto, fontWeight = FontWeight.SemiBold)
                CampoData(dia) { dia = it }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(st) }
                if (noPassado) Text("Essa hora já passou: escolhe outra.", color = CorPorPagar,
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !noPassado, onClick = { guardar(quando); fechar() }) { Text("Marcar") }
        },
        dismissButton = {
            Row {
                if (t.alarme != null) TextButton(onClick = { guardar(null); fechar() }) { Text("Tirar alarme", color = CorPorPagar) }
                TextButton(onClick = fechar) { Text("Cancelar") }
            }
        }
    )
}

@Composable
private fun DialogoEditarTarefa(vm: AppViewModel, t: Tarefa, fechar: () -> Unit) {
    var texto by remember { mutableStateOf(t.texto) }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Tarefa") },
        text = {
            OutlinedTextField(texto, { texto = it }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        },
        confirmButton = {
            TextButton(enabled = texto.isNotBlank(), onClick = { vm.editarTarefa(t, texto); fechar() }) { Text("Guardar") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { vm.apagarTarefa(t); fechar() }) { Text("Apagar", color = CorPorPagar) }
                TextButton(onClick = fechar) { Text("Cancelar") }
            }
        }
    )
}


/** Configurar um dos 6 quadrados à medida do quadro da GNR. */
@Composable
private fun DialogoQuadrado(vm: AppViewModel, i: Int, fechar: () -> Unit) {
    val q = vm.quadrados[i]
    var nome by remember { mutableStateOf(q.nome) }
    var tipo by remember { mutableStateOf(q.tipo.ifBlank { "extra" }) }
    var e by remember { mutableStateOf(q.entrada) }
    var s by remember { mutableStateOf(q.saida) }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Configurar quadrado") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(nome, { nome = it.take(14) }, label = { Text("Nome (ex.: Escolta, Formação)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(tipo == "extra", { tipo = "extra" }, label = { Text("Serviço a mais") }, modifier = Modifier.weight(1f))
                    FilterChip(tipo == "turno", { tipo = "turno" }, label = { Text("Turno") }, modifier = Modifier.weight(1f))
                }
                Text(if (tipo == "turno") "Substitui o turno do dia (como AT1 ou PO2)." else "Junta-se ao turno do dia (como o Gratificado).",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BotaoHora("Entrada", e, Modifier.weight(1f)) { e = it }
                    BotaoHora("Saída", s, Modifier.weight(1f)) { s = it }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = nome.isNotBlank(), onClick = {
                vm.configurarQuadrado(i, AppViewModel.QuadradoCfg(nome.trim(), tipo, e, s)); fechar()
            }) { Text("Guardar") }
        },
        dismissButton = {
            Row {
                if (q.nome.isNotBlank()) TextButton(onClick = { vm.configurarQuadrado(i, AppViewModel.QuadradoCfg()); fechar() }) {
                    Text("Limpar", color = CorPorPagar)
                }
                TextButton(onClick = fechar) { Text("Cancelar") }
            }
        }
    )
}

/** Imagem da previsão do tempo do dia inteiro (igual às imagens das 6h e das 18h). Toca para ver maior. */
@Composable
private fun PrevisaoDoDia(vm: AppViewModel, d: LocalDate, ecraCheio: MutableState<(@Composable () -> Unit)?>) {
    val ctx = LocalContext.current
    // Aparece o dia todo (com ou sem serviço), até à meia-noite ou até ao fim do serviço, se for mais tarde.
    val fim = remember(d) { pt.tiago.horas.Previsao.fimJanela(ctx, d) }
    if (!fim.isAfter(java.time.LocalDateTime.now()) || d.isAfter(LocalDate.now().plusDays(15))) return
    // Sem previsão, ou já com mais de 1 hora: pede uma nova, só para ver aqui (sem notificação).
    // Enquanto o dia estiver aberto, volta a ver de 15 em 15 minutos, para estar sempre atualizada.
    LaunchedEffect(d) {
        while (true) {
            val f = pt.tiago.horas.Previsao.ficheiro(ctx, d)
            if (!f.exists() || !pt.tiago.horas.Previsao.temBlocos(ctx, d) || System.currentTimeMillis() - f.lastModified() > 3600 * 1000L)
                pt.tiago.horas.Previsao.pedir(ctx, d, notificar = false)
            delay(15 * 60 * 1000L)
        }
    }
    // Vai vendo se a previsão chegou (ex.: depois de carregar em "Ver o alerta deste dia").
    val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, d) {
        while (true) {
            val b = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { pt.tiago.horas.Previsao.lerImagem(ctx, d)?.asImageBitmap() }
            if (b != null && value == null) value = b
            delay(3000)
            if (value != null) {
                // Atualiza se chegar uma previsão mais recente.
                val f = pt.tiago.horas.Previsao.ficheiro(ctx, d)
                val antes = f.lastModified()
                delay(3000)
                if (f.lastModified() != antes) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { pt.tiago.horas.Previsao.lerImagem(ctx, d)?.asImageBitmap() }
            }
        }
    }
    val imagem = img ?: return
    // Barra da hora atual, por cima da imagem: anda a cada minuto (só no dia, ou turno, que está a decorrer).
    val blocos = remember(imagem) { pt.tiago.horas.Previsao.lerBlocos(ctx, d, imagem.height) }
    val barra = barraAgora(blocos)
    var grande by remember(d) { mutableStateOf(false) }
    // Veio do toque na notificação: abre logo a previsão em ecrã inteiro.
    LaunchedEffect(vm.verPrevisao, d) {
        if (vm.verPrevisao == d) { grande = true; vm.verPrevisao = null }
    }
    Text("Previsão do tempo (dia inteiro)", fontWeight = FontWeight.Bold)
    androidx.compose.foundation.Image(imagem, "Previsão do tempo",
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { grande = true }.then(barra),
        contentScale = androidx.compose.ui.layout.ContentScale.FillWidth)
    // Não usa uma janela à parte (Dialog): no Android 15 ficava descaída e cortava o fundo da imagem.
    DisposableEffect(grande, imagem) {
        ecraCheio.value = if (grande) { { ImagemComZoom(imagem, barraAgora(blocos)) { grande = false } } } else null
        onDispose { ecraCheio.value = null }
    }
}

/** Desenha a barra da hora atual por cima da imagem da previsão. */
@Composable
private fun barraAgora(blocos: List<pt.tiago.horas.Previsao.Bloco>): Modifier {
    fun minuto() = java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
    // Vê as horas de 5 em 5 segundos (acerta logo ao voltar à app); só redesenha quando muda o minuto.
    val agora = produceState(minuto()) { while (true) { value = minuto(); delay(5000) } }
    return Modifier.drawWithContent {
        drawContent()
        drawIntoCanvas { pt.tiago.horas.Previsao.desenharAgora(it.nativeCanvas, size.width, blocos, agora.value) }
    }
}

/**
 * Imagem em ecrã inteiro com zoom: dois dedos para aumentar/diminuir (até caber toda), um dedo para mexer,
 * toque duplo para aumentar ali (ou voltar ao tamanho normal). Fecha no ✕ ou no botão de voltar.
 * A imagem fica entre a barra de cima e os botões do telemóvel, sem nada por cima dela.
 */
@Composable
private fun ImagemComZoom(imagem: androidx.compose.ui.graphics.ImageBitmap, barra: Modifier, fechar: () -> Unit) {
    BackHandler { fechar() }
    val foco = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(Unit) { foco.clearFocus() }   // fecha o teclado, se estiver aberto
    val margens = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .pointerInput(Unit) { detectTapGestures { } }) {   // os toques não passam para o ecrã de trás
        Row(Modifier.fillMaxWidth().background(Petroleo)
            .windowInsetsPadding(margens.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Previsão do tempo", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("Um dedo para andar · dois dedos para zoom", color = Color.White, fontSize = 12.sp)
            }
            IconButton(onClick = fechar) { Icon(Icons.Filled.Close, "Fechar", tint = Color.White) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)
            .windowInsetsPadding(margens.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .clipToBounds()) {
            val bw = constraints.maxWidth.toFloat(); val bh = constraints.maxHeight.toFloat()
            val ih = bw * imagem.height / imagem.width   // altura da imagem com a largura do ecrã
            val minimo = (bh / ih).coerceIn(0.2f, 1f)    // com este tamanho vê-se a imagem toda
            var s by remember(bw, bh) { mutableStateOf(1f) }
            var tx by remember(bw, bh) { mutableStateOf(0f) }
            var ty by remember(bw, bh) { mutableStateOf(if (ih < bh) (bh - ih) / 2 else 0f) }
            // Não deixa a imagem sair do ecrã (se for mais pequena que o ecrã, fica ao centro).
            fun limitar() {
                val cw = bw * s; val ch = ih * s
                tx = if (cw <= bw) (bw - cw) / 2 else tx.coerceIn(bw - cw, 0f)
                ty = if (ch <= bh) (bh - ch) / 2 else ty.coerceIn(bh - ch, 0f)
            }
            fun zoom(cx: Float, cy: Float, nova: Float) {
                val n = nova.coerceIn(minimo, 6f); val f = n / s
                tx = cx - (cx - tx) * f; ty = cy - (cy - ty) * f; s = n
                limitar()
            }
            val dens = androidx.compose.ui.platform.LocalDensity.current
            Box(Modifier.fillMaxSize()
                .pointerInput(bw, bh, ih) {
                    detectTransformGestures { c, pan, z, _ ->
                        tx += pan.x; ty += pan.y
                        zoom(c.x, c.y, s * z)
                    }
                }
                .pointerInput(bw, bh, ih) {
                    detectTapGestures(onDoubleTap = { p ->
                        if (s > 1.05f || s < 0.95f) zoom(p.x, p.y, 1f) else zoom(p.x, p.y, 2.5f)
                    })
                }) {
                androidx.compose.foundation.Image(imagem, "Previsão do tempo",
                    Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                        .requiredSize(with(dens) { bw.toDp() }, with(dens) { ih.toDp() })
                        .graphicsLayer {
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                            scaleX = s; scaleY = s; translationX = tx; translationY = ty
                        }.then(barra),
                    contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
            }
        }
    }
}

/** Escala de toda a gente num dia: setas ou deslizar o dedo para passar ao dia anterior/seguinte. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DialogoEscalaTodos(vm: AppViewModel, inicio: LocalDate, fechar: () -> Unit) {
    var dv by remember(inicio) { mutableStateOf(inicio) }
    var arrasto by remember { mutableStateOf(0f) }
    // Militar tocado num gratificado (gratificado, número dele) e escolha de quem fica no lugar dele.
    var trocarGrat by remember { mutableStateOf<Pair<Gratificado, String>?>(null) }
    var escolherOutro by remember { mutableStateOf<Pair<Gratificado, String>?>(null) }
    val meuN = vm.numeroEscala.trim()
    trocarGrat?.let { (g, n) ->
        val souEu = n == meuN
        AlertDialog(
            onDismissRequest = { trocarGrat = null },
            title = { Text(if (souEu) "O teu gratificado" else vm.nomeDoNumero(n)) },
            text = { Text("${dataCurta(g.data)} ${g.data.year} · ${g.entrada}–${g.saida}" + (if (g.local.isNotBlank()) " · ${g.local}" else "") +
                    "\n\n" + (if (souEu) "Podes passá-lo a outro militar (da escala ou não). Sai do teu dia."
                    else "Podes fazê-lo tu (troca) ou pôr outro militar no lugar de ${vm.nomeDoNumero(n)}.")) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (!souEu && meuN !in g.militares) TextButton(onClick = { vm.trocarGratificado(g, n); trocarGrat = null }) { Text("Faço eu (troca)") }
                    TextButton(onClick = { escolherOutro = g to n; trocarGrat = null }) {
                        Text(if (souEu) "Passar a outro militar…" else "Pôr outro militar…")
                    }
                    TextButton(onClick = { trocarGrat = null }) { Text("Cancelar") }
                }
            }
        )
    }
    escolherOutro?.let { (g, n) ->
        var escrito by remember(g, n) { mutableStateOf("") }
        val ja = g.militares.toSet()
        val opcoes = vm.militaresDoMes(g.data).filter { vm.numeroDe(it) !in ja && vm.numeroDe(it) != n }
        AlertDialog(
            onDismissRequest = { escolherOutro = null },
            title = { Text("Quem fica no lugar de ${if (n == meuN) "ti" else vm.nomeDoNumero(n)}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(escrito, { escrito = it.take(30) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Outro militar (nome e número)") }, placeholder = { Text("ex.: Silva 455") })
                    if (escrito.isNotBlank()) TextButton(onClick = { vm.substituirNoGratificado(g, n, escrito); escolherOutro = null }) {
                        Text("Pôr \"${escrito.trim()}\"")
                    }
                    Text("Ou escolhe da escala:", style = MaterialTheme.typography.labelLarge)
                    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                        opcoes.forEach { m ->
                            val eu = vm.numeroDe(m) == meuN
                            Text(if (eu) "eu ($m)" else m, Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                                .clickable { vm.substituirNoGratificado(g, n, m); escolherOutro = null }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                                fontWeight = if (eu) FontWeight.Bold else FontWeight.Normal)
                        }
                        if (opcoes.isEmpty()) Text("Não há escala importada deste mês.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { escolherOutro = null }) { Text("Cancelar") } }
        )
    }
    AlertDialog(
        onDismissRequest = fechar,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { dv = dv.minusDays(1) }) { Icon(Icons.Filled.ChevronLeft, "Dia anterior") }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Escala", style = MaterialTheme.typography.labelLarge)
                    Text("${dataCurta(dv)} ${dv.year}", textAlign = TextAlign.Center)
                }
                IconButton(onClick = { dv = dv.plusDays(1) }) { Icon(Icons.Filled.ChevronRight, "Dia seguinte") }
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { arrasto = 0f },
                            onDragEnd = {
                                // Deslizar para a esquerda: dia seguinte; para a direita: dia anterior.
                                if (arrasto < -80f) dv = dv.plusDays(1) else if (arrasto > 80f) dv = dv.minusDays(1)
                                arrasto = 0f
                            }
                        ) { _: androidx.compose.ui.input.pointer.PointerInputChange, dx: Float -> arrasto += dx }
                    }
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val lista = vm.escalaDoDia(dv)
                if (lista.isEmpty()) Text("Não há escala importada para este dia.", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp), textAlign = TextAlign.Center)
                lista.forEach { (cod, nome) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                        .background(if (nome == "eu") Color(0xFFFFF59D) else Color.Transparent).padding(horizontal = 6.dp, vertical = 3.dp)) {
                        Text(cod, Modifier.width(120.dp), fontWeight = FontWeight.Bold, color = CorServico)
                        Text(nome, fontWeight = if (nome == "eu") FontWeight.Bold else FontWeight.Normal)
                    }
                }
                val meu = vm.numeroEscala.trim()
                vm.gratificadosDoDiaLista(dv).forEach { g ->
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Text("Gratificado ${g.entrada}–${g.saida}" + (if (g.local.isNotBlank()) " · ${g.local}" else ""),
                        fontWeight = FontWeight.Bold, color = CorServico)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        g.militares.forEach { n ->
                            val eu = n == meu
                            Text(if (eu) "eu" else vm.nomeDoNumero(n), Modifier.clip(RoundedCornerShape(8.dp))
                                .background(if (eu) Color(0xFFFFF59D) else Color.Transparent)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                                .clickable { trocarGrat = g to n }.padding(horizontal = 8.dp, vertical = 4.dp),
                                fontWeight = if (eu) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                    if (meu in g.militares && vm.trocaGratificado(dv) != null) Text("⇄ por troca com ${vm.nomeDoNumero(vm.trocaGratificado(dv)!!)}",
                        color = CorTroca, style = MaterialTheme.typography.bodySmall)
                    Text("Toca num militar para fazeres tu o gratificado dele ou pores outro no lugar.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Desliza para o lado para mudar de dia.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = fechar) { Text("Fechar") } }
    )
}

/** Mudar o horário de um quadrado AT/PO (ex.: AT1 das 01:00 às 09:00). Fica para os próximos dias em que o escolheres. */
@Composable
private fun DialogoHorarioTurno(vm: AppViewModel, cod: String, fechar: () -> Unit, mudou: (String, String) -> Unit) {
    val (e0, s0) = vm.horasTurno(cod)
    var e by remember { mutableStateOf(e0) }
    var s by remember { mutableStateOf(s0) }
    var nome by remember { mutableStateOf(vm.horasTurnoNome(cod)) }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Quadrado $cod") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = nome, onValueChange = { nome = it.take(12) }, singleLine = true,
                    label = { Text("Nome como aparece na escala") }, placeholder = { Text(cod) },
                    modifier = Modifier.fillMaxWidth())
                Text("Se a escala passar a escrever outro código para este turno (ex.: \"PA1\" em vez de \"$cod\"), " +
                        "escreve-o aqui. A app passa a ler esse código da escala como $cod: mesmas horas, colegas do mesmo turno, " +
                        "alertas e previsão. Vazio = $cod.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BotaoHora("Entrada", e, Modifier.weight(1f)) { e = it }
                    BotaoHora("Saída", s, Modifier.weight(1f)) { s = it }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = (e.isNotBlank() && s.isNotBlank()) || nome.isNotBlank(), onClick = {
                vm.definirHorasTurno(cod, e, s, nome)
                val (pe, ps) = vm.horasTurno(cod); mudou(pe, ps); fechar()
            }) { Text("Guardar") }
        },
        dismissButton = {
            Row {
                if (vm.horasTurnoMudadas(cod)) TextButton(onClick = {
                    vm.definirHorasTurno(cod, "", "", "")
                    val (pe, ps) = vm.horasTurno(cod); mudou(pe, ps); fechar()
                }) { Text("Repor", color = CorPorPagar) }
                TextButton(onClick = fechar) { Text("Cancelar") }
            }
        }
    )
}


/**
 * Calendários de escolher datas com a semana de segunda a domingo, seja qual for a língua do telemóvel.
 * NÃO usar pt-PT: nos dados regionais do Android a semana de Portugal começa ao domingo.
 * O português da Suíça tem os mesmos nomes e formato das datas, mas começa à segunda.
 */
@Composable
private fun SemanaSegunda(conteudo: @Composable () -> Unit) {
    val base = androidx.compose.ui.platform.LocalConfiguration.current
    val pt = remember(base) {
        android.content.res.Configuration(base).apply { setLocale(java.util.Locale("pt", "CH")) }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalConfiguration provides pt) { conteudo() }
}


/** Escalha: onde fica a cópia no Google Drive, guardar já, escolher outro ficheiro ou repor. */
@Composable
private fun DialogoCopiaDrive(vm: AppViewModel, fechar: () -> Unit) {
    val criar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { vm.definirFicheiroCopia(it) }; fechar()
    }
    var confirmarRepor by remember { mutableStateOf(false) }
    val repor = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.reporCopiaFicheiro(it) }; fechar()
    }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text("Cópia no Google Drive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when {
                    vm.ficheiroCopia.isBlank() -> "Ainda não tens cópia. Escolhe o Google Drive e guarda o ficheiro \"Escalha-copia\"."
                    vm.copiaPendente -> "Há mudanças à espera de internet. Vão para o Drive sozinhas quando a internet voltar."
                    vm.copiaQuando > 0 -> "Cópia em dia. Última vez: " + java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale("pt", "PT")).format(java.util.Date(vm.copiaQuando)) + "."
                    else -> "Ficheiro escolhido."
                })
                Text("Se reinstalares a app, carrega em \"Repor cópia\" e escolhe esse ficheiro: volta tudo (escala, folgas, férias, dias ganhos, trocas, gratificados e tarefas).",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { criar.launch("Escalha-copia.json") }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (vm.ficheiroCopia.isBlank()) "Escolher onde guardar" else "Guardar noutro ficheiro")
                }
                OutlinedButton(onClick = { confirmarRepor = true }, modifier = Modifier.fillMaxWidth()) { Text("Repor cópia") }
            }
        },
        confirmButton = { TextButton(onClick = fechar) { Text("Fechar") } }
    )
    if (confirmarRepor) AlertDialog(
        onDismissRequest = { confirmarRepor = false },
        title = { Text("Repor a cópia?") },
        text = { Text("O que está agora no telemóvel é substituído pelo que está no ficheiro.") },
        confirmButton = { TextButton(onClick = { confirmarRepor = false; repor.launch(arrayOf("*/*")) }) { Text("Escolher ficheiro", color = CorPorPagar) } },
        dismissButton = { TextButton(onClick = { confirmarRepor = false }) { Text("Cancelar") } }
    )
}
