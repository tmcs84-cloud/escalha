package pt.tiago.horas

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("config", Context.MODE_PRIVATE)

    /** Dia em que esta app foi instalada (muda quando é desinstalada e instalada de novo). */
    private val instalacao: Long = try {
        app.packageManager.getPackageInfo(app.packageName, 0).firstInstallTime
    } catch (_: Exception) { 0L }

    /* ---------- feriados ---------- */
    init { lerFeriados() }
    private fun lerFeriados() {
        Feriados.concelho = prefs.getString("feriadoConcelho", "Lamego") ?: "Lamego"
        // Guardado como texto ("true"/"false") para ir na cópia do Drive; versões antigas guardavam como sim/não.
        Feriados.carnaval = when (val c = prefs.all["feriadoCarnaval"]) { is Boolean -> c; is String -> c == "true"; else -> false }
        Feriados.outroDia = prefs.getString("feriadoOutro", null)?.let { try { java.time.MonthDay.parse(it) } catch (_: Exception) { null } }
    }
    fun mudarFeriados(concelho: String, carnaval: Boolean, outro: java.time.MonthDay?) {
        prefs.edit().putString("feriadoConcelho", concelho).putString("feriadoCarnaval", carnaval.toString())
            .putString("feriadoOutro", outro?.toString()).apply()
        lerFeriados()
        aviso = "Feriados atualizados."
    }

    /** Liga ou desliga o Carnaval como feriado (não conta como dia de férias quando está ligado). */
    fun mudarCarnaval(ligado: Boolean) {
        prefs.edit().putString("feriadoCarnaval", ligado.toString()).apply()
        lerFeriados()
    }

    var url by mutableStateOf(prefs.getString("url", "") ?: "")
        private set
    var key by mutableStateOf(prefs.getString("key", "") ?: "")
        private set
    val configurado get() = url.isNotBlank() && key.isNotBlank()

    var dias by mutableStateOf<List<Dia>>(emptyList())
        private set
    var pagamentos by mutableStateOf<List<Pagamento>>(emptyList())
        private set
    var previstos by mutableStateOf<List<Previsto>>(emptyList())
    var notasSoltas by mutableStateOf<List<NotaDia>>(emptyList())
        private set
    /** Anexos das notas (fotos, PDFs…) guardados no Google Drive. */
    var anexos by mutableStateOf<List<Anexo>>(emptyList())
        private set

    /** Ecrã de pesquisa aberto. */
    var aPesquisar by mutableStateOf(false)

    /** Ecrã da contagem dos turnos: aberto, período (0 = mês, 1 = ano, 2 = tudo) e mês/ano escolhido. */
    var aContar by mutableStateOf(false)
    var contagemPeriodo by mutableStateOf(1)
    var contagemMes by mutableStateOf(YearMonth.now())

    /** Tudo o que está marcado na GNR no período escolhido. */
    fun marcados(): List<Marcado> {
        versaoExtras
        return Contagem.tudo(getApplication(), turnos.values, { horasTurnoNome(it) }, java.time.LocalDateTime.now()).filter {
            when (contagemPeriodo) {
                0 -> YearMonth.from(it.data) == contagemMes
                1 -> it.data.year == contagemMes.year
                else -> true
            }
        }
    }

    fun anexosDaNota(chave: String): List<Anexo> = if (chave.isBlank()) emptyList() else anexos.filter { it.nota == chave }
    var valorHora by mutableStateOf(prefs.getFloat("valorHora", 10f).toDouble())
        private set
    var urlFolha by mutableStateOf(prefs.getString("folha", "") ?: "")
        private set

    var aCarregar by mutableStateOf(false)
        private set
    var ocupado by mutableStateOf<String?>(null)
        private set
    var erro by mutableStateOf<String?>(null)
    var aviso by mutableStateOf<String?>(null)

    /** Mês que aparece no calendário. */
    var mes by mutableStateOf(YearMonth.now())

    /** Dia aberto no editor (null = nenhum). */
    var emEdicao by mutableStateOf<Dia?>(null)

    private val porData get() = dias.associateBy { it.data }

    fun dia(d: LocalDate): Dia? = porData[d.toString()]

    fun previsto(d: LocalDate): Previsto? = previstos.firstOrNull { it.data == d.toString() }
    fun notaSolta(d: LocalDate): String = notasSoltas.firstOrNull { it.data == d.toString() }?.notas ?: ""

    fun previstosDoMes(m: YearMonth) =
        previstos.filter { p -> p.dData?.let { YearMonth.from(it) == m } == true && dia(p.dData!!) == null }

    fun diasDoMes(m: YearMonth) = dias.filter { it.dData?.let { d -> YearMonth.from(d) == m } == true }

    fun diasEntre(a: LocalDate, b: LocalDate) =
        dias.filter { it.dData?.let { d -> !d.isBefore(a) && !d.isAfter(b) } == true }

    private fun api() = Api(url.trim(), key.trim())

    /* ---------- sem internet ---------- */

    /** true quando a última tentativa de falar com a folha falhou por falta de rede. */
    var semRede by mutableStateOf(false)
        private set

    /** Alterações feitas sem internet, à espera de ir para a folha (pela ordem em que foram feitas). */
    private var fila: List<JSONObject> = lerFila()
    var pendentes by mutableStateOf(fila.size)
        private set

    private fun lerFila(): List<JSONObject> = try {
        val a = JSONArray(prefs.getString("fila", "[]") ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }
    } catch (e: Exception) { emptyList() }

    private fun gravarFila(l: List<JSONObject>) {
        fila = l
        pendentes = l.size
        prefs.edit().putString("fila", JSONArray(l).toString()).commit()
    }

    private val trinco = kotlinx.coroutines.sync.Mutex()

    /** Muda os dados no ecrã como a folha faria, para se ver logo a alteração feita sem internet. */
    private fun aplicarLocal(acao: String, p: JSONObject) {
        val data = p.optString("data")
        when (acao) {
            "guardarDia" -> {
                val antigo = dias.firstOrNull { it.data == data }
                val horas = p.optDouble("horas", 0.0)
                val novo = Dia(
                    row = antigo?.row ?: 0, data = data,
                    me = p.optString("me"), ms = p.optString("ms"), te = p.optString("te"), ts = p.optString("ts"),
                    minutosDiretos = (horas * 60).toInt(), valorHora = p.optDouble("valorHora", valorHora),
                    recebido = p.optDouble("recebido", 0.0), notas = p.optString("notas")
                )
                dias = (dias.filter { it.data != data } + novo).sortedBy { it.data }
                previstos = previstos.filter { it.data != data }
                notasSoltas = notasSoltas.filter { it.data != data }
            }
            "apagarDia" -> dias = dias.filter { it.data != data }
            "previsto" -> {
                val notas = p.optString("notas")
                previstos = previstos.filter { it.data != data }
                notasSoltas = notasSoltas.filter { it.data != data }
                if (p.optBoolean("marcar")) {
                    if (notas.startsWith(MARCA_NOTA)) notasSoltas = notasSoltas + NotaDia(data, notas.removePrefix(MARCA_NOTA))
                    else previstos = previstos + Previsto(data, notas)
                }
            }
            "valorHora" -> valorHora = p.optDouble("valor", valorHora)
            "anexo" -> anexos = anexos + Anexo(data, p.optString("nota"), p.optString("titulo"), p.optString("nome"),
                p.optString("tipo"), texto = p.optString("texto"), classe = p.optString("classe"), caminho = p.optString("caminho"))
            "apagarAnexo" -> anexos = anexos.filter { it.id != p.optString("id") }
            "pagarMes" -> {
                val m = p.optString("mes")
                dias = dias.map { if (it.data.startsWith(m)) it.copy(recebido = it.valor) else it }
            }
        }
    }

    /**
     * Envia uma alteração para a folha. Sem internet, guarda-a no telemóvel e mostra-a logo no ecrã.
     * Devolve true se foi para a folha, false se ficou à espera.
     */
    /** Sobe a cada alteração enviada: um "tudo" pedido antes dela já vem desatualizado e não é aplicado. */
    private var mudancas = 0

    private suspend fun enviar(acao: String, p: JSONObject): Boolean {
        // Versão dos colegas: não há folha, tudo fica só no telemóvel.
        if (COLEGAS) return true
        mudancas++
        // Primeiro vai o que estava à espera, para manter a ordem.
        if (fila.isNotEmpty()) sincronizarFila()
        if (fila.isEmpty()) {
            try {
                aplicar(api().call(acao, paraEnviar(acao, p)))
                semRede = false
                if (acao == "anexo") apagarCopia(p)
                return true
            } catch (e: SemRedeException) {
                semRede = true
            } catch (e: ApiException) {
                // Script antigo, sem anexos: o ficheiro fica guardado no telemóvel até o script ser atualizado.
                if (acao != "anexo" || e.message?.contains("desconhecida") != true) throw e
                erro = "O ficheiro ficou guardado no telemóvel. Para ir para o Google Drive, atualiza o script no computador (Code.gs novo e Nova versão)."
            }
        }
        if (acao == "apagarPagamento")
            throw ApiException("Para anular um pagamento é preciso internet. Tenta outra vez quando houver rede.")
        // O número da linha pode mudar até lá: a folha encontra o dia pela data.
        val guardar = JSONObject(p.toString()).apply { if (acao == "guardarDia") put("row", 0) }
        // A cópia dos dados da GNR só precisa da última versão.
        val antes = if (acao == "guardarLocal") fila.filter { it.optString("acao") != "guardarLocal" } else fila
        gravarFila(antes + JSONObject().put("acao", acao).put("p", guardar))
        aplicarLocal(acao, guardar)
        return false
    }

    /** Os anexos vão com o conteúdo do ficheiro (lido do telemóvel só na hora de enviar). */
    private fun paraEnviar(acao: String, p: JSONObject): JSONObject {
        val c = JSONObject(p.toString())
        if (acao == "anexo" && c.has("caminho")) {
            val f = java.io.File(c.optString("caminho"))
            if (!f.exists()) throw ApiException("O ficheiro ${c.optString("nome")} já não está no telemóvel.")
            c.put("conteudo", Anexos.base64(f.absolutePath))
            c.remove("caminho")
        }
        return c
    }

    /** Anexa um ficheiro a uma nota: lê o texto, classifica e envia para o Google Drive. */
    fun anexar(n: NotaCal, uri: Uri, nome: String? = null) {
        viewModelScope.launch {
            ocupado = "A ler o ficheiro…"
            try {
                val ctx = getApplication<Application>()
                // A nota precisa de uma chave fixa para ficar ligada aos anexos.
                var nota = n
                if (nota.chave.isBlank()) {
                    nota = nota.copy(chave = Anexos.novaChave())
                    withContext(Dispatchers.IO) { Calendario.guardar(ctx, nota) }
                    recarregarNotasCal()
                }
                val (caminho, nomeF, tipo) = withContext(Dispatchers.IO) { Anexos.copiar(ctx, uri, nome) }
                val texto = Anexos.lerTexto(ctx, caminho, tipo)
                val classe = Anexos.classificar(texto, nomeF)
                ocupado = "A enviar para o Google Drive…"
                val p = JSONObject().put("data", nota.data.toString()).put("nota", nota.chave)
                    .put("titulo", nota.texto.lines().first()).put("nome", nomeF).put("tipo", tipo)
                    .put("texto", texto.take(40000)).put("classe", classe).put("caminho", caminho)
                val foi = enviar("anexo", p)
                aviso = if (foi) "Anexo guardado no Google Drive: $classe" else "Anexo guardado no telemóvel: vai para o Drive quando possível."
            } catch (e: Exception) {
                erro = e.message
            } finally {
                ocupado = null
            }
        }
    }

    fun apagarAnexo(a: Anexo) {
        if (a.id.isBlank()) {
            // Ainda não tinha ido para o Drive: sai da fila e do telemóvel.
            gravarFila(fila.filter { it.optJSONObject("p")?.optString("caminho") != a.caminho })
            anexos = anexos.filter { it.caminho != a.caminho || it.id.isNotBlank() }
            try { java.io.File(a.caminho).delete() } catch (_: Exception) {}
            aviso = "Anexo apagado."
            return
        }
        executar("A apagar o anexo…", "apagarAnexo", JSONObject().put("id", a.id).put("data", a.data),
            "Anexo apagado (foi para o lixo do Drive).", fechar = false)
    }

    /** Envia para a folha as alterações feitas sem internet. Para ao primeiro sinal de falta de rede. */
    /** O ficheiro já está no Google Drive: apaga a cópia do telemóvel para a app não engordar. */
    private fun apagarCopia(p: JSONObject?) {
        val c = p?.optString("caminho") ?: return
        if (c.isNotBlank()) try { java.io.File(c).delete() } catch (_: Exception) {}
    }

    /**
     * Arrumação ao abrir: apaga as cópias de ficheiros que já não fazem falta
     * (já foram para o Drive, ou, na Escalha, cópias antigas que nunca eram usadas).
     * Fica só o que ainda está à espera de internet para ir para o Drive.
     */
    private fun limparCopias() {
        val ctx = getApplication<Application>()
        val emEspera = fila.mapNotNull { it.optJSONObject("p")?.optString("caminho")?.takeIf { c -> c.isNotBlank() } }.toSet()
        val limite = System.currentTimeMillis() - 10 * 60 * 1000L
        viewModelScope.launch(Dispatchers.IO) {
            java.io.File(ctx.filesDir, "anexos").listFiles()?.forEach { f ->
                if (f.isFile && f.absolutePath !in emEspera && f.lastModified() < limite) try { f.delete() } catch (_: Exception) {}
            }
        }
    }

    private suspend fun sincronizarFila() {
        trinco.lock()
        try {
            var resto = fila
            var ultima: JSONObject? = null
            while (resto.isNotEmpty()) {
                val item = resto.first()
                try {
                    ultima = api().call(item.optString("acao"), paraEnviar(item.optString("acao"), item.optJSONObject("p") ?: JSONObject()))
                    if (item.optString("acao") == "anexo") apagarCopia(item.optJSONObject("p"))
                } catch (e: SemRedeException) {
                    semRede = true
                    break
                } catch (e: ApiException) {
                    if (item.optString("acao") == "anexo" && e.message?.contains("desconhecida") == true) break // espera pelo script novo
                    erro = "Uma alteração feita sem internet não foi aceite pela folha: ${e.message}"
                } catch (e: Exception) {
                    // A folha não aceitou esta alteração: tira-a da fila para não bloquear as outras.
                    erro = "Uma alteração feita sem internet não foi aceite pela folha: ${e.message}"
                }
                resto = resto.drop(1)
                gravarFila(resto)
            }
            if (ultima != null && resto.isEmpty()) {
                aplicar(ultima)
                semRede = false
                aviso = "Alterações feitas sem internet enviadas para a folha."
            }
        } finally {
            trinco.unlock()
        }
    }

    private val rede = getApplication<Application>().getSystemService(android.net.ConnectivityManager::class.java)
    private val avisoRede = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            // Voltou a internet: envia o que ficou à espera e atualiza.
            viewModelScope.launch {
                if (COLEGAS) { if (copiaPendente) escreverCopiaFicheiro() }
                else if (fila.isNotEmpty() || semRede) carregar()
            }
        }
    }

    override fun onCleared() {
        try { rede?.unregisterNetworkCallback(avisoRede) } catch (_: Exception) {}
        try { getApplication<Application>().contentResolver.unregisterContentObserver(observadorCal) } catch (_: Exception) {}
        super.onCleared()
    }

    init {
        Codigos.carregar(getApplication())
        limparCopias()
        if (configurado) {
            // Mostra logo os últimos dados guardados no telemóvel (servem sem internet)…
            prefs.getString("cache", null)?.let { c -> try { aplicar(JSONObject(c), guardarCopia = false) } catch (_: Exception) {} }
            // …com as alterações que ainda estão à espera.
            fila.forEach { aplicarLocal(it.optString("acao"), it.optJSONObject("p") ?: JSONObject()) }
            carregar()
        }
        try { rede?.registerDefaultNetworkCallback(avisoRede) } catch (_: Exception) {}
    }

    fun guardarConfig(novoUrl: String, novaChave: String, ok: () -> Unit) {
        val u = limparUrl(novoUrl)
        val k = novaChave.trim()
        viewModelScope.launch {
            ocupado = "A testar a ligação…"
            try {
                Api(u, k).call("ping")
                prefs.edit().putString("url", u).putString("key", k).apply()
                url = u; key = k
                carregar()
                ok()
            } catch (e: Exception) {
                erro = e.message
            } finally {
                ocupado = null
            }
        }
    }

    /* ---------- cópia dos dados da GNR na folha (para recuperar ao reinstalar) ---------- */

    private val CHAVES_GNR = listOf("turnos", "colegas", "trocas", "extras", "textosGnr", "segundasFolga", "numeroEscala", Tarefas.CHAVE, "quadrados", "previstoHoras", "gratificadosTodos", "feriadoConcelho", "feriadoCarnaval", "feriadoOutro", "horasTurnos", "nomesMilitares", DiasGanhos.CHAVE, AlarmesTurno.CHAVE, AlarmesTurno.CHAVE_DIAS)
    private var aRestaurar = false
    private var copiaJob: kotlinx.coroutines.Job? = null


    /**
     * App acabada de instalar (ou reinstalada, ou com dados copiados de outro telemóvel):
     * enquanto não for buscar a cópia à folha, não envia nada, para não estragar a cópia boa do Drive.
     */
    private val novaInstalacao get() = prefs.getLong("instalacaoRestaurada", -1L) != instalacao

    /* ---------- Escalha: cópia num ficheiro do Google Drive (escolhido pela pessoa) ---------- */

    /** Ficheiro no Google Drive onde a Escalha guarda a cópia (vazio = ainda não escolhido). */
    var ficheiroCopia by mutableStateOf(prefs.getString("copiaUri", "") ?: "")
        private set
    /** Há mudanças que ainda não chegaram ao ficheiro (sem internet ou erro). */
    var copiaPendente by mutableStateOf(prefs.getBoolean("copiaPendente", false))
        private set
    var copiaQuando by mutableStateOf(prefs.getLong("copiaQuando", 0L))
        private set

    init {
        // Escalha: se ficou alguma mudança por guardar no Drive, tenta agora.
        if (COLEGAS && copiaPendente) viewModelScope.launch { escreverCopiaFicheiro() }
    }

    private fun marcarPendente(p: Boolean) {
        copiaPendente = p
        prefs.edit().putBoolean("copiaPendente", p).apply()
    }

    private suspend fun escreverCopiaFicheiro(): Boolean {
        val u = ficheiroCopia.takeIf { it.isNotBlank() }?.let { Uri.parse(it) } ?: return false
        val dados = JSONObject()
        CHAVES_GNR.forEach { k -> prefs.all[k]?.let { dados.put(k, it.toString()) } }
        val txt = JSONObject().put("app", "escalha").put("quando", System.currentTimeMillis()).put("dados", dados).toString()
        return try {
            withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openOutputStream(u, "wt")!!.use { it.write(txt.toByteArray()) }
            }
            marcarPendente(false)
            copiaQuando = System.currentTimeMillis()
            prefs.edit().putLong("copiaQuando", copiaQuando).apply()
            true
        } catch (_: SecurityException) {
            // App reinstalada: perdeu a autorização para esse ficheiro; é preciso escolhê-lo outra vez.
            ficheiroCopia = ""
            prefs.edit().remove("copiaUri").apply()
            marcarPendente(true)
            false
        } catch (_: Exception) {
            marcarPendente(true)
            false
        }
    }

    /** Escolheu (ou criou) o ficheiro da cópia no Google Drive: guarda logo tudo lá. */
    fun definirFicheiroCopia(uri: Uri) {
        val cr = getApplication<Application>().contentResolver
        try { cr.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
        ficheiroCopia = uri.toString()
        prefs.edit().putString("copiaUri", ficheiroCopia).apply()
        viewModelScope.launch {
            aviso = if (escreverCopiaFicheiro()) "Cópia guardada no Google Drive. A partir de agora atualiza-se sozinha."
            else "Ficou escolhido o ficheiro. A cópia vai para o Google Drive quando houver internet."
        }
    }

    /** App reinstalada: repõe tudo a partir do ficheiro da cópia no Google Drive. */
    fun reporCopiaFicheiro(uri: Uri, depois: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                val txt = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                }
                val dados = JSONObject(txt).optJSONObject("dados") ?: throw Exception("Este ficheiro não é uma cópia da Escalha.")
                restaurarGnr(dados, forcar = true)
                aviso = "Tudo reposto a partir da cópia do Google Drive."
                definirFicheiroCopia(uri)
                depois()
            } catch (e: Exception) {
                erro = "Não consegui ler a cópia: ${e.message ?: "sem internet?"}"
            }
        }
    }

    /** Envia para a folha (uns segundos depois da última mudança) os dados da GNR do telemóvel. */
    private fun copiaGnr() {
        if (COLEGAS) {
            if (aRestaurar) return
            marcarPendente(true)
            copiaJob?.cancel()
            copiaJob = viewModelScope.launch { delay(3000); escreverCopiaFicheiro() }
            return
        }
        if (!configurado || aRestaurar) return
        copiaJob?.cancel()
        copiaJob = viewModelScope.launch {
            delay(4000)
            if (novaInstalacao) return@launch
            val dados = JSONObject()
            CHAVES_GNR.forEach { k -> prefs.all[k]?.let { dados.put(k, it.toString()) } }
            if (dados.length() == 0) return@launch
            try { enviar("guardarLocal", JSONObject().put("dados", dados)) } catch (_: Exception) { /* script antigo */ }
        }
    }

    private val ouvirPrefs = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        // "Feito" carregado na notificação: a lista no ecrã acompanha.
        if (k == Tarefas.CHAVE) tarefas = Tarefas.ler(getApplication())
        if (k in CHAVES_GNR) copiaGnr()
    }

    private fun vazio(v: String?) = v.isNullOrBlank() || v == "{}" || v == "[]"

    /** App nova (ou reinstalada): vai buscar à folha os dados da GNR que o telemóvel não tem. */
    private fun restaurarGnr(local: JSONObject?, forcar: Boolean = false, primeira: Boolean = false): Boolean {
        if (local == null) return false
        val ed = prefs.edit()
        var algum = false
        for (k in CHAVES_GNR) {
            val doServidor = local.optString(k)
            val aqui = prefs.all[k]?.toString()
            if (vazio(doServidor)) continue
            if (k == Tarefas.CHAVE && primeira && !forcar) {
                // App reinstalada: junta as tarefas da folha às que já estiverem no telemóvel (nenhuma se perde).
                val doTel = Tarefas.ler(aqui)
                val juntas = Tarefas.ler(doServidor).filter { s -> doTel.none { it.id == s.id } } + doTel
                val novo = JSONArray(juntas.map { it.json() }).toString()
                if (novo != aqui) { ed.putString(k, novo); algum = true }
                continue
            }
            // Fora disso, as tarefas só vêm da folha quando o telemóvel nunca as teve (se apagares todas, não voltam).
            val podeRepor = forcar || (if (k == Tarefas.CHAVE) !prefs.contains(k) else vazio(aqui) || (k == "numeroEscala" && !prefs.contains(k)))
            if (podeRepor) {
                ed.putString(k, doServidor); algum = true
            }
        }
        if (!algum) return false
        aRestaurar = true
        ed.commit()
        turnos = lerTurnos()
        segundasFolga = Folgas.ler(prefs.getString("segundasFolga", null))
        numeroEscala = prefs.getString("numeroEscala", numeroEscala) ?: numeroEscala
        versaoExtras++
        tarefas = Tarefas.ler(getApplication())
        diasGanhos = DiasGanhos.ler(prefs.getString(DiasGanhos.CHAVE, null))
        quadrados = lerQuadrados()
        versaoPrev++
        aRestaurar = false
        Alertas.agendar(getApplication())
        Tarefas.reagendar(getApplication(), tarefas)
        AvisoMuros.reagendar(getApplication())
        aviso = "Dados recuperados do Google Drive (escalas, trocas, gratificados e tarefas)."
        return true
    }

    /**
     * "Recuperar do Google Drive": vai buscar à folha (no Drive) a cópia de tudo o que a app guarda no telemóvel
     * (escalas, colegas, trocas, gratificados, tarefas, quadrados…), as horas, pagamentos e notas,
     * e volta a ler as notas do Google Calendar. Substitui o que está no telemóvel.
     */
    fun recuperarTudo() {
        if (!configurado) { erro = "Primeiro liga a app à folha (URL e chave)."; return }
        viewModelScope.launch {
            ocupado = "A recuperar do Google Drive…"
            try {
                if (fila.isNotEmpty()) sincronizarFila()
                val r = api().call("tudo")
                aplicar(r, guardarCopia = true)
                val repos = restaurarGnr(r.optJSONObject("local"), forcar = true)
                recarregarNotasCal()
                aviso = if (repos) "Tudo recuperado do Google Drive: escalas, trocas, gratificados, tarefas, horas e notas."
                else "Não havia cópia da GNR na folha. Horas, pagamentos e notas foram atualizados."
            } catch (e: SemRedeException) {
                erro = "Sem internet. Tenta outra vez quando houver rede."
            } catch (e: Exception) {
                erro = e.message
            } finally {
                ocupado = null
            }
        }
    }

    private fun aplicar(r: JSONObject, guardarCopia: Boolean = true) {
        // Cópia dos dados no telemóvel, para a app funcionar sem internet.
        if (guardarCopia && r.has("dias")) prefs.edit().putString("cache", r.toString()).apply()
        val a = r.optJSONArray("dias") ?: JSONArray()
        dias = (0 until a.length()).map { Dia.from(a.getJSONObject(it)) }
        val p = r.optJSONArray("pagamentos") ?: JSONArray()
        pagamentos = (0 until p.length()).map { Pagamento.from(p.getJSONObject(it)) }.sortedByDescending { it.data }
        val pv = r.optJSONArray("previstos") ?: JSONArray()
        // Na folha "Previstos", as linhas que começam por "[nota] " são só notas de dias sem horas
        // (assim funciona sem ser preciso mudar o script).
        val todos = (0 until pv.length()).map { Previsto.from(pv.getJSONObject(it)) }
        previstos = todos.filter { !it.notas.startsWith(MARCA_NOTA) }
        val ns = r.optJSONArray("notas") ?: JSONArray()
        notasSoltas = todos.filter { it.notas.startsWith(MARCA_NOTA) }.map { NotaDia(it.data, it.notas.removePrefix(MARCA_NOTA)) } +
                (0 until ns.length()).map { NotaDia.from(ns.getJSONObject(it)) }
        val ax = r.optJSONArray("anexos") ?: JSONArray()
        // Os anexos ainda por enviar (sem internet) continuam a aparecer.
        val porEnviar = anexos.filter { it.id.isBlank() }
        anexos = (0 until ax.length()).map { Anexo.from(ax.getJSONObject(it)) } + porEnviar.filter { p -> fila.any { it.optJSONObject("p")?.optString("caminho") == p.caminho } }
        valorHora = r.optDouble("valorHora", valorHora)
        urlFolha = r.optString("folha", urlFolha)
        if (guardarCopia && (r.has("local") || r.has("dias"))) {
            val primeira = novaInstalacao
            restaurarGnr(r.optJSONObject("local"), primeira = primeira)
            if (primeira) {
                // Já foi buscar a cópia: a partir de agora o telemóvel volta a mandar as mudanças para a folha.
                prefs.edit().putLong("instalacaoRestaurada", instalacao).commit()
                copiaGnr()
            }
        }
        prefs.edit().putFloat("valorHora", valorHora.toFloat()).putString("folha", urlFolha).apply()
    }

    /* ---------- notas no Google Calendar ---------- */

    /** Notas da app guardadas no Google Calendar, por dia ("2026-12-16" → notas). */
    var notasCal by mutableStateOf<Map<String, List<NotaCal>>>(emptyMap())
        private set

    fun notasCalDia(d: LocalDate): List<NotaCal> = notasCal[d.toString()].orEmpty()

    fun recarregarNotasCal() {
        viewModelScope.launch {
            try {
                val hoje = LocalDate.now()
                val l = withContext(Dispatchers.IO) {
                    // Primeiro apaga os eventos já passados marcados para apagar sozinhos.
                    Calendario.limparPassados(getApplication())
                    Calendario.ler(getApplication(), hoje.minusYears(5), hoje.plusYears(3))
                }
                notasCal = l.groupBy { it.data.toString() }
                // A app também dá os alarmes das notas, com o seu próprio som.
                withContext(Dispatchers.IO) { // Só o próximo ano: o Android limita quantos alarmes uma app pode ter marcados.
                    AlarmesNotas.reagendar(getApplication(), l.filter { !it.data.isBefore(hoje.minusDays(1)) && !it.data.isAfter(hoje.plusYears(1)) }) }
            } catch (e: Exception) {
                erro = "Calendário: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /*
     * Quando o calendário do telemóvel muda (ex.: uma nota posta no Google Calendar que acabou de
     * sincronizar), a app volta a ler as notas sozinha, sem ser preciso fechar e abrir.
     */
    private var esperaCal: kotlinx.coroutines.Job? = null
    private val observadorCal = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            esperaCal?.cancel()
            esperaCal = viewModelScope.launch { delay(1500); recarregarNotasCal() }
        }
    }

    init {
        try {
            getApplication<Application>().contentResolver.registerContentObserver(
                android.provider.CalendarContract.Events.CONTENT_URI, true, observadorCal)
        } catch (_: Exception) {}
    }

    /** Guarda a escolha dos calendários, sincroniza com o Google e traz tudo para a app. */
    fun importarCalendarios(ler: Set<Long>, destino: Long?) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    Calendario.escolher(getApplication(), ler, destino)
                    Calendario.sincronizar(getApplication())
                }
                // O que ainda vier do Google entra sozinho (observadorCal), à medida que o telemóvel o recebe.
                aviso = "A sincronizar com o Google Calendar. As notas vão aparecendo nos dias."
            } catch (e: Exception) {
                erro = "Calendário: ${e.message ?: e.javaClass.simpleName}"
            }
            recarregarNotasCal()
        }
    }

    fun guardarNotaCal(n: NotaCal) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { Calendario.guardar(getApplication(), n) }
                aviso = "Nota guardada no Google Calendar."
            } catch (e: Exception) {
                erro = "Não consegui guardar a nota: ${e.message ?: e.javaClass.simpleName}"
            }
            recarregarNotasCal()
        }
    }

    /** Nota nova com ficheiros escolhidos antes de guardar: guarda a nota e depois anexa cada ficheiro. */
    fun guardarNotaComAnexos(n: NotaCal, ficheiros: List<Pair<Uri, String?>>) {
        val nota = n.copy(chave = n.chave.ifBlank { Anexos.novaChave() })
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { Calendario.guardar(getApplication(), nota) }
                aviso = "Nota guardada no Google Calendar."
            } catch (e: Exception) {
                erro = "Não consegui guardar a nota: ${e.message ?: e.javaClass.simpleName}"
                return@launch
            }
            recarregarNotasCal()
            ficheiros.forEach { (uri, nome) -> anexar(nota, uri, nome) }
        }
    }

    /** Apaga a nota do calendário e os seus anexos (vão para o lixo do Drive). */
    fun apagarNotaCal(id: Long) {
        val chave = notasCal.values.flatten().firstOrNull { it.id == id }?.chave ?: ""
        val seus = anexosDaNota(chave)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { Calendario.apagar(getApplication(), id) }
            } catch (e: Exception) {
                erro = "Não consegui apagar a nota: ${e.message ?: e.javaClass.simpleName}"
                recarregarNotasCal()
                return@launch
            }
            var falhou = false
            for (a in seus) {
                if (a.id.isBlank()) {
                    // Ainda não tinha ido para o Drive: sai da fila e do telemóvel.
                    gravarFila(fila.filter { it.optJSONObject("p")?.optString("caminho") != a.caminho })
                    anexos = anexos.filter { it.caminho != a.caminho || it.id.isNotBlank() }
                    try { java.io.File(a.caminho).delete() } catch (_: Exception) {}
                } else try {
                    enviar("apagarAnexo", JSONObject().put("id", a.id).put("data", a.data))
                } catch (e: Exception) { falhou = true }
            }
            aviso = when {
                falhou -> "Nota apagada, mas algum anexo não saiu do Drive."
                seus.isNotEmpty() -> "Nota apagada e ${seus.size} anexo(s) enviados para o lixo do Drive."
                else -> "Nota apagada."
            }
            recarregarNotasCal()
        }
    }

    fun carregar() {
        if (!configurado) { recarregarNotasCal(); return }
        recarregarNotasCal()
        viewModelScope.launch {
            aCarregar = true
            try {
                if (fila.isNotEmpty()) sincronizarFila()
                if (fila.isEmpty()) {
                    val antes = mudancas
                    val r = api().call("tudo")
                    // Se entretanto se guardou alguma coisa (ex.: "Sim" ou "Não" da notificação), estes dados já estão velhos.
                    if (antes == mudancas) aplicar(r)
                    // Por cima dos dados da folha, volta a pôr o que ainda está à espera.
                    semRede = false
                }
            } catch (e: SemRedeException) {
                semRede = true // fica com os dados guardados no telemóvel
            } catch (e: Exception) {
                erro = e.message
            } finally {
                aCarregar = false
            }
        }
    }

    /** Abre o dia no editor: o que já existe ou um dia novo. */
    /** Depois de guardar um quadro, o dia aberto passa a mostrar o que ficou guardado. */
    private fun refrescarEdicao(data: String) {
        val d = dias.firstOrNull { it.data == data }
        if (d != null) emEdicao = d else dataOuNull(data)?.let { abrir(it) }
    }

    /* ---------- o que cada militar está a fazer no dia ---------- */

    private fun eTrabalho(c: String) = Regex("""^(PO|AT)\d""").containsMatchIn(c.uppercase()) || Regex("""\d{1,2}\s*/\s*\d{1,2}""").containsMatchIn(c)
    private fun eFeriasCod(c: String) = c.uppercase().startsWith("LF") || c == FERIAS

    /** Todos os gratificados das folhas importadas (de todos os militares), por dia. */
    private fun guardarGratificadosTodos(l: List<Gratificado>) {
        val o = try { JSONObject(prefs.getString("gratificadosTodos", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        l.groupBy { it.data.toString() }.forEach { (d, gs) ->
            o.put(d, JSONArray().apply { gs.forEach { g ->
                put(JSONObject().put("e", g.entrada).put("s", g.saida).put("l", g.local).put("m", JSONArray(g.militares)))
            } })
        }
        prefs.edit().putString("gratificadosTodos", o.toString()).apply()
        Alertas.guardarNomes(getApplication(), l.flatMap { it.nomes.entries }.associate { it.key to it.value })
    }

    /* ---------- troca de gratificado: faço eu o gratificado de outro militar ---------- */

    /** Número do colega com quem troquei o gratificado desse dia (null = não é troca). */
    fun trocaGratificado(d: LocalDate): String? { versaoExtras; return Alertas.trocaGratificado(getApplication(), d) }

    /** Gratificados de um dia, tal como vieram da folha (para escolher um e fazer a troca). */
    fun gratificadosDoDiaLista(d: LocalDate): List<Gratificado> {
        versaoExtras
        val o = try { JSONObject(prefs.getString("gratificadosTodos", "{}") ?: "{}") } catch (e: Exception) { return emptyList() }
        val a = o.optJSONArray(d.toString()) ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { g ->
            val m = g.optJSONArray("m") ?: JSONArray()
            Gratificado(d, g.optString("e"), g.optString("s"), g.optString("l"), (0 until m.length()).map { m.optString(it) }, "")
        } }
    }

    /** Na lista de gratificados do dia, troca um número por outro (no gratificado com estas horas). */
    private fun trocarNaLista(d: LocalDate, e: String, s: String, de: String, para: String) {
        val o = try { JSONObject(prefs.getString("gratificadosTodos", "{}") ?: "{}") } catch (ex: Exception) { return }
        val a = o.optJSONArray(d.toString()) ?: return
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { g ->
            if (g.optString("e") == e && g.optString("s") == s) {
                val m = g.optJSONArray("m") ?: JSONArray()
                g.put("m", JSONArray((0 until m.length()).map { m.optString(it) }.map { if (it == de) para else it }))
            }
        }
        prefs.edit().putString("gratificadosTodos", o.toString()).apply()
    }

    /**
     * "Faço eu este gratificado": fico eu no lugar do colega (com = número dele).
     * Fica no meu dia como gratificado, marcado como troca, e na escala de todos apareço eu em vez dele.
     */
    fun trocarGratificado(g: Gratificado, com: String, avisar: Boolean = true) {
        val meu = numeroEscala.trim()
        val ctx = getApplication<Application>()
        val mil = g.militares.map { if (it == com) meu else it }.let { if (meu in it) it else it + meu }
        Alertas.mudarExtra(ctx, g.data, "Gratificado", true, g.entrada, g.saida, g.local, mil)
        Alertas.marcarTrocaGratificado(ctx, g.data, com)
        trocarNaLista(g.data, g.entrada, g.saida, com, meu)
        versaoExtras++
        Alertas.agendar(ctx)
        if (avisar) aviso = "Gratificado de ${dataCurta(g.data)}: fazes tu, em troca com ${nomeDoNumero(com)}."
    }

    /** Desfaz a troca: o gratificado volta para o colega e sai do meu dia. */
    fun desfazerTrocaGratificado(d: LocalDate) {
        val ctx = getApplication<Application>()
        val com = Alertas.trocaGratificado(ctx, d) ?: return
        val (e, s) = Alertas.extras(ctx, d).firstOrNull { it.first == "Gratificado" }?.let { it.second to it.third } ?: ("" to "")
        trocarNaLista(d, e, s, numeroEscala.trim(), com)
        Alertas.mudarExtra(ctx, d, "Gratificado", false, "", "")
        versaoExtras++
        Alertas.agendar(ctx)
        aviso = "Troca desfeita: o gratificado de ${dataCurta(d)} volta a ser de ${nomeDoNumero(com)}."
    }

    /** Todos os militares que aparecem na escala do mês desse dia ("Santos 918", …). */
    fun militaresDoMes(d: LocalDate): List<String> {
        val o = try { JSONObject(prefs.getString("colegas", "{}") ?: "{}") } catch (e: Exception) { return emptyList() }
        val m = YearMonth.from(d)
        val todos = linkedSetOf<String>()
        o.keys().forEach { k ->
            val dk = dataOuNull(k) ?: return@forEach
            if (YearMonth.from(dk) != m) return@forEach
            val a = o.optJSONArray(k) ?: return@forEach
            for (i in 0 until a.length()) a.optJSONArray(i)?.optString(0)?.takeIf { it.isNotBlank() }?.let { todos += it }
        }
        return todos.toList()
    }

    /** "Santos 918" → "918"; um nome sem número fica como está. */
    fun numeroDe(militar: String): String {
        val t = militar.trim()
        return Regex("""(\d{2,4})\s*$""").find(t)?.groupValues?.get(1)
            ?: Regex("""^(\d{2,4})\b""").find(t)?.groupValues?.get(1) ?: t
    }

    /**
     * Num gratificado, põe outro militar no lugar de um (de: número de quem sai; para: quem entra,
     * da escala ou escrito à mão, ex.: "Silva 455" ou só um nome).
     * Se entro eu, o gratificado passa para o meu dia (troca); se saio eu, sai do meu dia.
     */
    fun substituirNoGratificado(g: Gratificado, de: String, para: String) {
        val ctx = getApplication<Application>()
        val meu = numeroEscala.trim()
        val novo = numeroDe(para)
        // Guarda o nome de quem foi escrito à mão (ex.: "Silva 455"), para aparecer com nome.
        Regex("""^(.*\S)\s+(\d{2,4})$""").find(para.trim())?.let { Alertas.guardarNomes(ctx, mapOf(it.groupValues[2] to it.groupValues[1])) }
        if (novo == de) return
        when {
            novo == meu -> { trocarGratificado(g, de); return }
            de == meu -> {
                trocarNaLista(g.data, g.entrada, g.saida, de, novo)
                Alertas.mudarExtra(ctx, g.data, "Gratificado", false, "", "")
                aviso = "Gratificado de ${dataCurta(g.data)} passou para ${nomeDoNumero(novo)}."
            }
            else -> {
                trocarNaLista(g.data, g.entrada, g.saida, de, novo)
                // Se eu também estou nesse gratificado, atualiza os meus colegas.
                if (meu in g.militares) {
                    val (local, cols) = Alertas.detalheExtra(ctx, g.data, "Gratificado")
                    Alertas.mudarExtra(ctx, g.data, "Gratificado", true, g.entrada, g.saida, local, cols.map { if (it == de) novo else it })
                }
                aviso = "Gratificado de ${dataCurta(g.data)}: ${nomeDoNumero(novo)} no lugar de ${nomeDoNumero(de)}."
            }
        }
        versaoExtras++
        Alertas.agendar(ctx)
    }

    /** Gratificados de um dia: (horas e local, nomes dos militares). */
    fun gratificadosDoDia(d: LocalDate): List<Pair<String, List<String>>> {
        val o = try { JSONObject(prefs.getString("gratificadosTodos", "{}") ?: "{}") } catch (e: Exception) { return emptyList() }
        val a = o.optJSONArray(d.toString()) ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { g ->
            val m = g.optJSONArray("m") ?: JSONArray()
            ("${g.optString("e")}–${g.optString("s")}" + g.optString("l").let { if (it.isBlank()) "" else " · $it" }) to
                (0 until m.length()).map { j -> m.optString(j).let { n -> if (n == numeroEscala.trim()) "eu" else nomeDoNumero(n) } }
        } }
    }

    /**
     * Escala de toda a gente nesse dia (com as trocas): (o que está a fazer, nome), por ordem.
     * Quem também está num gratificado leva "+ Gratificado" à frente do serviço.
     */
    fun escalaDoDia(d: LocalDate): List<Pair<String, String>> {
        val com = trocaDoDia(d)
        val grat = gratificadosDoDia(d).flatMap { it.second }.toSet()
        val doDia = Alertas.todosDoPdf(getApplication(), d)
        // Todos os militares da escala desse mês: quem não tem nada escrito nesse dia aparece com "—".
        val semCodigo = militaresDoMes(d).filter { m -> doDia.none { it.first == m } }.map { it to "—" }
        return (doDia + semCodigo).map { (nome, cod) ->
            val eu = nome.endsWith(" ${numeroEscala.trim()}")
            val c = when {
                eu -> turno(d)?.codigo ?: cod
                com != null && nome == com -> meuCodigoPdf(d) ?: cod
                else -> cod
            }
            val quem = if (eu) "eu" else nome
            (if (quem in grat) "$c + Gratificado" else c) to quem
        }.sortedWith(compareBy({ ordemEscala(it.first).first }, { ordemEscala(it.first).second }, { it.second }))
    }

    /**
     * Ordem da "escala de todos": AT1, PO1, AT2, PO2, AT3, PO3; depois os outros serviços com horas
     * (8/16, 9/17, 13/21…, pela hora de entrada); depois os tribunais; depois o resto (DSO, DSC, LF…), e "—" no fim.
     */
    private fun ordemEscala(codigo: String): Pair<Int, String> {
        val c = codigo.substringBefore(" + ").trim()
        val s = Codigos.slot(c)
        Regex("""^(AT|PO)([123])""").find(s)?.let { m ->
            return (m.groupValues[2].toInt() * 2 - (if (m.groupValues[1] == "AT") 1 else 0)) to s
        }
        val u = c.uppercase()
        if ("TRIB" in u || u == "T" || u == "TR") return 20 to u
        Regex("""(\d{1,2})(?::(\d{2}))?\s*[/\-]\s*(\d{1,2})""").find(c)?.let { m ->
            return 10 to "%02d%s".format(m.groupValues[1].toInt(), m.groupValues[2].ifEmpty { "00" }) + u
        }
        return (if (c == "—" || c.isBlank()) 40 else 30) to u
    }

    /**
     * O que mostra a caixa amarela para o quadrado escolhido:
     * turno → quem está nesse horário; Folga → quem está de folga; Férias → quem está de férias;
     * Gratificado → quem está nos gratificados desse dia. Linhas "CÓDIGO: Nome".
     */
    fun linhasDoQuadro(d: LocalDate, meu: DiaEscala?, trocaCom: String?, extras: List<String>): List<String>? {
        val pdf = Alertas.todosDoPdf(getApplication(), d).filter { !it.first.endsWith(" ${numeroEscala.trim()}") }
        val base: List<String>? = when {
            meu == null -> null
            meu.codigo == FOLGA_EXTRA -> pdf.filter { !eTrabalho(it.second) && !eFeriasCod(it.second) }
                .sortedBy { it.second }.map { "${it.second}: ${it.first}" }.ifEmpty { null }
            meu.codigo == FERIAS -> pdf.filter { eFeriasCod(it.second) }.sortedBy { it.first }.map { "${it.second}: ${it.first}" }.ifEmpty { null }
            else -> colegasLinhasPrevia(d, meu, trocaCom)
        }
        val grat = if ("Gratificado" in extras) linhasGratificado(d) else emptyList()
        return if (base == null && grat.isEmpty()) null else (base ?: emptyList()) + grat
    }

    /**
     * O meu gratificado numa só linha: eu primeiro (com o meu número) e depois quem está comigo,
     * ex.: "Grat. 14:00–18:00 · LOCAL: Santos 921 + Santos 918".
     * Se eu não estiver em nenhum, uma linha por cada gratificado desse dia.
     */
    private fun linhasGratificado(d: LocalDate): List<String> {
        val todos = gratificadosDoDia(d)
        return todos.filter { "eu" in it.second }.ifEmpty { todos }.map { (onde, ms) ->
            val nomes = ms.distinct().sortedBy { it != "eu" }.map { if (it == "eu") nomeDoNumero(numeroEscala.trim()) else it }
            "Grat. $onde" + if (nomes.isEmpty()) "" else ": " + nomes.joinToString(" + ")
        }
    }

    fun colegasLinhasPrevia(d: LocalDate, meu: DiaEscala?, trocaCom: String?) =
        Alertas.colegasLinhasPrevia(getApplication(), d, numeroEscala, meu, trocaCom)

    /** Guarda o quadro da GNR de uma vez: turno (com troca, se houver) e serviços a mais. */
    fun guardarGnr(d: LocalDate, turno: DiaEscala?, trocaCom: String?, extras: List<Triple<String, String, String>>,
                   texto: String, valorGratificado: Double) {
        when {
            turno == null -> definirTurno(d, null)
            turno.codigo == FOLGA_EXTRA -> folgaExtra(d, true)
            turno.codigo == FERIAS -> ferias(d, d, true)
            trocaCom != null -> trocar(d, turno, trocaCom)
            else -> { Alertas.tirarTroca(getApplication(), d); definirTurno(d, turno) }
        }
        val antes = Alertas.extras(getApplication(), d).map { it.first }
        (antes + extras.map { it.first }).distinct().forEach { tipo ->
            val x = extras.firstOrNull { it.first == tipo }
            Alertas.mudarExtra(getApplication(), d, tipo, x != null, x?.second ?: "", x?.third ?: "")
        }
        Alertas.guardarTextoGnr(getApplication(), d, texto)
        Alertas.guardarValorExtra(getApplication(), d, "Gratificado", valorGratificado)
        versaoExtras++
        Alertas.agendar(getApplication())
        aviso = "GNR de ${dataCurta(d)} guardado."
    }

    /** Dia cuja previsão do tempo abre logo em ecrã inteiro (toque na notificação). */
    var verPrevisao by mutableStateOf<LocalDate?>(null)

    /** Toque na notificação do alerta ou da previsão: abre esse dia e a previsão do tempo. */
    fun abrirPrevisao(d: LocalDate) {
        aPesquisar = false
        abrir(d)
        verPrevisao = d
    }

    fun abrir(d: LocalDate) {
        emEdicao = dia(d) ?: Dia(data = d.toString(), valorHora = valorHora, notas = previsto(d)?.notas?.takeIf { it.isNotBlank() } ?: notaSolta(d))
    }

    private fun executar(msg: String, acao: String, params: JSONObject, depois: String, fechar: Boolean = true) {
        viewModelScope.launch {
            ocupado = msg
            try {
                val foi = enviar(acao, params)
                if (fechar) emEdicao = null
                else params.optString("data").takeIf { it.isNotBlank() && emEdicao != null }?.let { refrescarEdicao(it) }
                aviso = if (foi) depois else "Sem internet: ficou guardado no telemóvel e vai para a folha quando houver rede."
            } catch (e: Exception) {
                erro = e.message
            } finally {
                ocupado = null
            }
        }
    }

    fun guardar(d: Dia, fechar: Boolean = false) {
        val p = JSONObject()
            .put("row", d.row).put("data", d.data)
            .put("me", d.me).put("ms", d.ms).put("te", d.te).put("ts", d.ts)
            .put("horas", if (d.usaRelogios) 0.0 else d.minutosDiretos / 60.0)
            .put("valorHora", d.valorHora).put("recebido", d.recebido).put("notas", d.notas)
        executar("A guardar…", "guardarDia", p, "Guardado: ${horasTxt(d.minutos)} · ${euros(d.valor)}", fechar)
    }

    /** Marca (ou tira) um dia como previsto: conto ir trabalhar, ainda sem horas. */
    fun marcarPrevisto(data: String, marcar: Boolean, notas: String) {
        // Ao tirar de previsto, as notas não se perdem: ficam como nota do dia.
        val p = if (!marcar && notas.isNotBlank())
            JSONObject().put("data", data).put("marcar", true).put("notas", MARCA_NOTA + notas)
        else JSONObject().put("data", data).put("marcar", marcar).put("notas", notas)
        executar(if (marcar) "A marcar…" else "A tirar…", "previsto", p,
            if (marcar) "Dia marcado como previsto." else "Dia deixou de estar previsto.")
    }

    /** Guarda só a nota de um dia sem horas (se o dia for previsto, fica no previsto). */
    fun guardarNota(data: String, notas: String) {
        val d = dataOuNull(data)
        if (d != null && previsto(d) != null) {
            executar("A guardar…", "previsto", JSONObject().put("data", data).put("marcar", true).put("notas", notas),
                if (notas.isBlank()) "Nota apagada." else "Nota guardada.", fechar = false)
            return
        }
        executar("A guardar…", "previsto",
            JSONObject().put("data", data).put("marcar", notas.isNotBlank()).put("notas", MARCA_NOTA + notas),
            if (notas.isBlank()) "Nota apagada." else "Nota guardada.", fechar = false)
    }

    /** Tira as horas de um dia mas guarda as notas (ficam como nota do dia sem horas). */
    fun apagarHoras(data: String, notas: String) {
        viewModelScope.launch {
            ocupado = "A apagar…"
            try {
                var foi = enviar("apagarDia", JSONObject().put("data", data))
                if (notas.isNotBlank())
                    foi = enviar("previsto", JSONObject().put("data", data).put("marcar", true).put("notas", MARCA_NOTA + notas)) && foi
                refrescarEdicao(data)
                aviso = if (!foi) "Sem internet: ficou guardado no telemóvel e vai para a folha quando houver rede."
                else if (notas.isNotBlank()) "Horas apagadas. As notas ficaram guardadas." else "Dia apagado."
            } catch (e: Exception) {
                erro = e.message
            } finally {
                ocupado = null
            }
        }
    }

    fun apagar(d: Dia) {
        executar("A apagar…", "apagarDia", JSONObject().put("data", d.data), "Dia apagado.")
    }

    fun mudarValorHora(v: Double) {
        executar("A guardar…", "valorHora", JSONObject().put("valor", v),
            "Valor por hora: ${euros(v)}. Vale para os dias novos.", fechar = false)
    }

    /* ---------- folgas ---------- */

    /** Segundas-feiras de folga a partir das quais conta a sequência (a última manda). */
    var segundasFolga by mutableStateOf(Folgas.ler(prefs.getString("segundasFolga", null)))
        private set

    /** Mudou a sequência: a partir desta segunda (e da semana antes dela) conta de novo. */
    fun mudarFolgas(segunda: LocalDate) {
        segundasFolga = (segundasFolga.filter { it.isBefore(segunda) } + segunda).sorted()
        prefs.edit().putString("segundasFolga", Folgas.texto(segundasFolga)).apply()
        aviso = "Folgas refeitas a partir de ${dataCurta(segunda.minusDays(7))}."
    }

    /* ---------- escala da GNR (PDF) ---------- */

    /** Número da pessoa na escala (ex.: 921). */
    var numeroEscala by mutableStateOf(prefs.getString("numeroEscala", NUMERO_PADRAO) ?: NUMERO_PADRAO)
        private set

    /** Escala lida do PDF, à espera de confirmação (null = nenhuma). */
    var escala by mutableStateOf<Escala?>(null)
        private set
    var mesEscala by mutableStateOf(YearMonth.now())
        private set

    fun importarEscala(uri: Uri) {
        viewModelScope.launch {
            ocupado = "A ler a escala…"
            try {
                val e = withContext(Dispatchers.IO) { Escala.ler(getApplication(), uri) }
                if (!e.valida) throw Exception("Não encontrei os dias 1 a 31 neste PDF. É a escala da GNR?")
                mesEscala = e.mes ?: mes
                // Na Escalha não se guarda cópia: só se leem os dados.
                ficheiroImportado = if (COLEGAS) null else try { withContext(Dispatchers.IO) { Anexos.copiar(getApplication(), uri) } } catch (_: Exception) { null }
                escala = e
            } catch (e: Exception) {
                erro = "Não consegui ler a escala: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                ocupado = null
            }
        }
    }

    /** Perguntas da primeira vez: já há número na escala / já se escolheu a segunda-feira de folga? */
    fun temNumero() = prefs.contains("numeroEscala") && numeroEscala.isNotBlank()
    fun temFolgas() = prefs.contains("segundasFolga")

    fun mudarNumeroEscala(n: String) {
        numeroEscala = n.trim()
        prefs.edit().putString("numeroEscala", numeroEscala).apply()
    }

    fun fecharEscala() { escala = null }

    /**
     * Turnos da GNR por dia ("2026-12-15" → AT3 16:00–00:00). Ficam só no telemóvel:
     * não são horas dos muros, não contam para o dinheiro nem para os totais.
     */
    var turnos by mutableStateOf(lerTurnos())
        private set

    private fun lerTurnos(): Map<String, DiaEscala> {
        val o = try { JSONObject(prefs.getString("turnos", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        return o.keys().asSequence().mapNotNull { k ->
            val t = o.optJSONObject(k) ?: return@mapNotNull null
            val d = dataOuNull(k) ?: return@mapNotNull null
            k to DiaEscala(d, t.optString("c"), t.optString("e"), t.optString("s"))
        }.toMap()
    }

    private fun gravarTurnos(m: Map<String, DiaEscala>) {
        val o = JSONObject()
        m.forEach { (k, t) -> o.put(k, JSONObject().put("c", t.codigo).put("e", t.entrada).put("s", t.saida)) }
        prefs.edit().putString("turnos", o.toString()).apply()
        turnos = m
        // Férias, folgas e turnos apagados também mudam os alarmes.
        Alertas.agendar(getApplication())
    }

    fun turno(d: LocalDate): DiaEscala? = turnos[d.toString()]

    /** Colegas do mesmo turno (ou da mesma folga) nesse dia, tirados da escala em PDF. */
    fun colegas(d: LocalDate): String? = Alertas.colegasTxt(getApplication(), d, numeroEscala, turno(d))

    fun colegasLinhas(d: LocalDate): List<String>? = Alertas.colegasLinhas(getApplication(), d, numeroEscala, turno(d))

    /** "Ver o alerta deste dia": mostra o alerta e pede também a previsão do tempo (vem quando houver internet). */
    fun mostrarAlerta(d: LocalDate): Boolean {
        return Alertas.mostrar(getApplication(), d)
    }

    /** Folga: o que a escala diz (DSO, DSC, DC, LF…); sem escala para esse dia, a sequência das folgas. */
    fun eFolga(d: LocalDate): Boolean = turno(d)?.let { !it.trabalha } ?: Folgas.eFolga(d, segundasFolga)

    /** Guarda a escala do mês (substitui a que lá estava para esse mês). */
    /** Há uma importação de escala que se pode desfazer? (mês dela) */
    var escalaDesfazivel by mutableStateOf(prefs.getString("antesEscalaMes", null))
        private set

    /** Volta a pôr turnos, colegas e trocas como estavam antes da última escala importada. */
    fun desfazerUltimaEscala() {
        val mesTxtGuardado = prefs.getString("antesEscalaMes", null) ?: return
        val ed = prefs.edit()
        listOf("turnos", "colegas", "trocas").forEach { k ->
            val v = prefs.getString("antesEscala_$k", null)
            if (v == null) ed.remove(k) else ed.putString(k, v)
            ed.remove("antesEscala_$k")
        }
        ed.remove("antesEscalaMes").commit()
        turnos = lerTurnos()
        versaoExtras++
        escalaDesfazivel = null
        Alertas.agendar(getApplication())
        aviso = "Escala de $mesTxtGuardado desfeita: ficou tudo como estava antes de a importares."
    }

    fun guardarEscala(lista: List<DiaEscala>) {
        val m = mesEscala
        // Cópia de como estava, para poder desfazer esta importação.
        prefs.edit().apply {
            listOf("turnos", "colegas", "trocas").forEach { k ->
                val v = prefs.getString(k, null)
                if (v == null) remove("antesEscala_$k") else putString("antesEscala_$k", v)
            }
            putString("antesEscalaMes", mesTxt(m.atDay(1)))
        }.commit()
        escalaDesfazivel = mesTxt(m.atDay(1))
        val manuais = turnos.filterValues { YearMonth.from(it.data) == m && (it.codigo == FERIAS || it.codigo == FOLGA_EXTRA) }
        // Guarda também o serviço dos colegas, para os alertas da véspera.
        escala?.let { e -> try { Alertas.guardarColegas(getApplication(), m, e.todos(m)) } catch (_: Exception) {} }
        // Trocas feitas na app que o PDF novo ainda não traz: ficam como estavam.
        // Se o PDF novo já trouxer a troca, a troca da app deixa de ser precisa.
        val trocas = mutableMapOf<String, DiaEscala>()
        turnos.values.filter { YearMonth.from(it.data) == m }.forEach { t ->
            val com = Alertas.trocaDoDia(getApplication(), t.data) ?: return@forEach
            val noPdf = lista.firstOrNull { it.data == t.data }?.codigo
            if (noPdf != null && noPdf != t.codigo) {
                trocas[t.data.toString()] = t
                Alertas.registarTroca(getApplication(), t.data, com, noPdf)
            } else Alertas.tirarTroca(getApplication(), t.data)
        }
        val novo = turnos.filterValues { YearMonth.from(it.data) != m } + lista.associateBy { it.data.toString() } + manuais + trocas
        gravarTurnos(novo)
        Alertas.agendar(getApplication())
        escala = null
        mes = m
        guardarNoDrive("Escalas", m.atDay(1), "Escala ${mesTxt(m.atDay(1))}")
        aviso = "Escala de ${mesTxt(m.atDay(1))} guardada: ${lista.count { it.trabalha }} dias de serviço."
        perguntarAlarmes { d, extra -> extra == null && YearMonth.from(d) == m }
    }

    /** Horários diferentes dos turnos 1, 2 e 3 acabados de importar: a app pergunta a hora do alarme. */
    var alarmesPorPerguntar by mutableStateOf<List<AlarmesTurno.Pergunta>>(emptyList())

    private fun perguntarAlarmes(serve: (LocalDate, String?) -> Boolean) {
        alarmesPorPerguntar = try { AlarmesTurno.perguntas(getApplication(), soPorResponder = true, serve) } catch (_: Exception) { emptyList() }
    }

    /** Marca (ou tira) férias de um dia a outro. Ficam no calendário como os turnos, sem horas. */
    /** Períodos de férias marcados à mão (dias seguidos juntam-se num período). */
    fun periodosFerias(): List<Pair<LocalDate, LocalDate>> {
        val dias = turnos.values.filter { it.codigo == FERIAS }.map { it.data }.sorted()
        val out = mutableListOf<Pair<LocalDate, LocalDate>>()
        for (d in dias) {
            val ult = out.lastOrNull()
            if (ult != null && ult.second.plusDays(1) == d) out[out.size - 1] = ult.first to d else out.add(d to d)
        }
        return out
    }

    fun ferias(de: LocalDate, ate: LocalDate, marcar: Boolean) {
        val (a, b) = if (ate.isBefore(de)) ate to de else de to ate
        val m = turnos.toMutableMap()
        var d = a
        var n = 0
        while (!d.isAfter(b)) {
            val k = d.toString()
            if (marcar) m[k] = DiaEscala(d, FERIAS, "", "")
            else if (m[k]?.codigo == FERIAS) {
                // Volta ao que a escala em PDF dizia para esse dia (se houver); senão fica sem turno.
                val doPdf = meuCodigoPdf(d)
                if (doPdf != null && doPdf != FERIAS) {
                    val n1 = Regex("""(?:PO|AT)([123])""").find(Codigos.slot(doPdf))?.groupValues?.get(1)
                    val (e, s) = when (n1) { "1" -> "00:00" to "08:00"; "2" -> "08:00" to "16:00"; "3" -> "16:00" to "00:00"; else -> "" to "" }
                    m[k] = DiaEscala(d, doPdf, e, s)
                } else m.remove(k)
            }
            n++
            d = d.plusDays(1)
        }
        gravarTurnos(m)
        aviso = if (marcar) "Férias marcadas: $n dias (${dataCurta(a)} a ${dataCurta(b)})."
        else "Férias tiradas de ${dataCurta(a)} a ${dataCurta(b)}."
    }

    /** Mete à mão o turno da GNR num dia (null = tira o que lá estiver). */
    /** Colegas que no PDF têm esse código nesse dia (para escolher com quem foi a troca). */
    fun colegasComCodigo(d: LocalDate, codigo: String): List<String> =
        Alertas.todosDoPdf(getApplication(), d).filter { it.second == codigo && !it.first.endsWith(" ${numeroEscala.trim()}") }.map { it.first }

    fun meuCodigoPdf(d: LocalDate): String? = Alertas.meuCodigoPdf(getApplication(), d, numeroEscala)
    fun trocaDoDia(d: LocalDate): String? = Alertas.trocaDoDia(getApplication(), d)

    /** Troquei com um colega: fico com o código dele e ele fica com o meu do PDF. */
    fun trocar(d: LocalDate, novo: DiaEscala, colega: String?) {
        val meu = meuCodigoPdf(d)
        if (colega != null && meu != null) Alertas.registarTroca(getApplication(), d, colega, meu)
        else Alertas.tirarTroca(getApplication(), d)
        definirTurno(d, novo)
        if (colega != null) aviso = "Troca a ${dataCurta(d)}: ficas ${novo.codigo} e $colega fica $meu."
    }

    /** Serviços a mais no dia (gratificado, tribunal), cada um com as suas horas. */
    var versaoExtras by mutableStateOf(0)
        private set
    fun extras(d: LocalDate): List<Triple<String, String, String>> { versaoExtras; return Alertas.extras(getApplication(), d) }
    /** Valor posto no gratificado desse dia (0 = nenhum). */
    fun valorGratificado(d: LocalDate): Double { versaoExtras; return Alertas.valorExtra(getApplication(), d, "Gratificado") }
    /** Texto escrito no quadro da GNR nesse dia. */
    fun textoGnr(d: LocalDate): String { versaoExtras; return Alertas.textoGnr(getApplication(), d) }
    fun mudarExtra(d: LocalDate, tipo: String, ligado: Boolean, entrada: String = "", saida: String = "") {
        Alertas.mudarExtra(getApplication(), d, tipo, ligado, entrada, saida)
        versaoExtras++
    }

    fun detalheExtra(d: LocalDate, tipo: String): Pair<String, List<String>> { versaoExtras; return Alertas.detalheExtra(getApplication(), d, tipo) }
    fun nomeDoNumero(n: String) = Alertas.nomeDoNumero(getApplication(), n)

    /* ---------- folha dos gratificados ---------- */

    /** Gratificados lidos da folha, à espera de confirmação (null = nenhuma folha aberta). */
    var gratificadosLidos by mutableStateOf<List<Gratificado>?>(null)

    /** Ficheiro aberto de fora (ex.: WhatsApp): se for a folha dos gratificados vai para lá, senão é a escala. */
    fun importarFicheiro(uri: Uri) {
        viewModelScope.launch {
            ocupado = "A ler o ficheiro…"
            try {
                val tipo = getApplication<Application>().contentResolver.getType(uri) ?: ""
                // Lê a folha de várias maneiras (texto do PDF pela posição, pela ordem guardada e leitura da imagem).
                val (txt, lidos) = Gratificados.lerFicheiro(getApplication(), uri)
                val eGratificados = Anexos.semAcentos(txt).contains("gratificado")
                if (eGratificados || tipo.startsWith("image/")) {
                    // Na Escalha não se guarda cópia: só se leem os dados.
                ficheiroImportado = if (COLEGAS) null else try { withContext(Dispatchers.IO) { Anexos.copiar(getApplication(), uri) } } catch (_: Exception) { null }
                    val l = lidos
                    if (l.isEmpty()) erro = "Não encontrei gratificados neste ficheiro (dia e horário)."
                    else { gratificadosLidos = l; guardarGratificadosTodos(l) }
                } else {
                    ocupado = null
                    importarEscala(uri)
                }
            } catch (e: Exception) {
                erro = e.message
            } finally {
                ocupado = null
            }
        }
    }

    /** Cópia do último ficheiro importado (escala ou gratificados), para guardar no Drive. */
    private var ficheiroImportado: Triple<String, String, String>? = null

    /** Guarda o ficheiro importado no Drive, na pasta da app: Escalas ou Gratificados / ano / mês. */
    private fun guardarNoDrive(pasta: String, d: LocalDate, titulo: String) {
        val (caminho, nome, tipo) = ficheiroImportado ?: return
        ficheiroImportado = null
        viewModelScope.launch {
            try {
                enviar("anexo", JSONObject().put("data", d.toString()).put("nota", "").put("titulo", titulo)
                    .put("nome", nome).put("tipo", tipo).put("texto", "").put("classe", pasta.removeSuffix("s"))
                    .put("pasta", pasta).put("caminho", caminho))
            } catch (_: Exception) {}
        }
    }

    fun importarGratificados(uri: Uri) {
        viewModelScope.launch {
            ocupado = "A ler a folha dos gratificados…"
            try {
                // Na Escalha não se guarda cópia: só se leem os dados.
                ficheiroImportado = if (COLEGAS) null else try { withContext(Dispatchers.IO) { Anexos.copiar(getApplication(), uri) } } catch (_: Exception) { null }
                // Lê a folha de várias maneiras e fica com a leitura mais completa.
                val l = Gratificados.lerFicheiro(getApplication(), uri).second
                if (l.isEmpty()) erro = "Não encontrei gratificados nesta folha (dia e horário)."
                else { gratificadosLidos = l; guardarGratificadosTodos(l) }
            } catch (e: Exception) {
                erro = e.message
            } finally {
                ocupado = null
            }
        }
    }

    /** Guarda os gratificados escolhidos como "serviço a mais" nesses dias (com troca, se escolhida: gratificado → colega). */
    fun guardarGratificados(l: List<Gratificado>, trocas: Map<Gratificado, String> = emptyMap()) {
        l.forEach { g ->
            val com = trocas[g]
            if (com != null) trocarGratificado(g, com, avisar = false)
            else Alertas.mudarExtra(getApplication(), g.data, "Gratificado", true, g.entrada, g.saida, g.local, g.militares)
        }
        versaoExtras++
        gratificadosLidos = null
        Alertas.agendar(getApplication())
        val dias = l.map { it.data }.toSet()
        perguntarAlarmes { d, extra -> extra == "Gratificado" && d in dias }
        l.minByOrNull { it.data }?.let { guardarNoDrive("Gratificados", it.data, "Gratificados") }
        aviso = if (l.size == 1) "Gratificado de ${dataCurta(l[0].data)} guardado." else "${l.size} gratificados guardados."
    }

    /* ---------- horário dos dias previstos (muros) ---------- */

    var versaoPrev by mutableStateOf(0)
        private set

    /** Horário previsto para esse dia (entrada, saída), ou null. */
    fun horasPrevisto(d: LocalDate): Pair<String, String>? {
        versaoPrev
        val o = try { JSONObject(prefs.getString("previstoHoras", "{}") ?: "{}") } catch (e: Exception) { return null }
        val x = o.optJSONObject(d.toString()) ?: return null
        return (x.optString("e") to x.optString("s")).takeIf { it.first.isNotBlank() || it.second.isNotBlank() }
    }

    fun definirHorasPrevisto(d: LocalDate, entrada: String, saida: String) {
        val o = try { JSONObject(prefs.getString("previstoHoras", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        if (entrada.isBlank() && saida.isBlank()) o.remove(d.toString())
        else o.put(d.toString(), JSONObject().put("e", entrada).put("s", saida))
        prefs.edit().putString("previstoHoras", o.toString()).apply()
        versaoPrev++
        AvisoMuros.reagendar(getApplication())
    }

    /* ---------- muros: confirmar as horas previstas (vindo da notificação) ---------- */

    /** "Sim, confirmo": as horas previstas passam a horas trabalhadas (e o dinheiro a receber atualiza). */
    fun confirmarMuros(d: LocalDate) {
        Avisos.tirar(getApplication(), AvisoMuros.idNotificacao(d))
        if (dia(d) != null) { aviso = "${dataCurta(d)} já tinha horas guardadas."; abrir(d); return }
        val (e, s) = AvisoMuros.previstos(getApplication())[d] ?: horasPrevisto(d) ?: run { abrir(d); return }
        val notas = previsto(d)?.notas?.takeIf { it.isNotBlank() } ?: notaSolta(d)
        val novo = Dia(data = d.toString(), me = e, ms = s, valorHora = valorHora, notas = notas)
        definirHorasPrevisto(d, "", "")
        guardar(novo, fechar = true)
    }

    /** "Não fui": a previsão sai do calendário (as notas desse dia ficam como nota). Não conta horas nem dinheiro. */
    fun recusarMuros(d: LocalDate) {
        Avisos.tirar(getApplication(), AvisoMuros.idNotificacao(d))
        if (dia(d) != null) { aviso = "${dataCurta(d)} já tinha horas guardadas."; return }
        val notas = previsto(d)?.notas ?: ""
        definirHorasPrevisto(d, "", "")
        if (previsto(d) != null) marcarPrevisto(d.toString(), false, notas.trim())
        else executar("A tirar…", "previsto", JSONObject().put("data", d.toString()).put("marcar", false).put("notas", ""),
            "Dia deixou de estar previsto.")
        aviso = "${dataCurta(d)}: não foste trabalhar. A previsão saiu do calendário."
    }

    /** "Alterar horas": abre o dia com as horas previstas já postas, para corrigir (ex.: 3 h em vez de 5 h). */
    fun alterarMuros(d: LocalDate) {
        Avisos.tirar(getApplication(), AvisoMuros.idNotificacao(d))
        val ja = dia(d)
        if (ja != null) { emEdicao = ja; return }
        val (e, s) = AvisoMuros.previstos(getApplication())[d] ?: horasPrevisto(d) ?: ("" to "")
        val notas = previsto(d)?.notas?.takeIf { it.isNotBlank() } ?: notaSolta(d)
        emEdicao = Dia(data = d.toString(), me = e, ms = s, valorHora = valorHora, notas = notas)
        aviso = "Corrige as horas que trabalhaste e carrega em Guardar."
    }

    /* ---------- horários dos quadrados AT/PO (podem ser mudados) ---------- */

    var versaoHorasTurnos by mutableStateOf(0)
        private set

    /** Horário do quadrado (ex.: AT1 → 00:00–08:00), ou o que foi mudado à mão. */
    fun horasTurno(cod: String): Pair<String, String> {
        versaoHorasTurnos
        val o = try { JSONObject(prefs.getString("horasTurnos", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        o.optJSONObject(cod)?.let { x -> if (x.optString("e").isNotBlank() && x.optString("s").isNotBlank()) return x.optString("e") to x.optString("s") }
        return when (Regex("""([123])""").find(cod)?.value) {
            "1" -> "00:00" to "08:00"; "2" -> "08:00" to "16:00"; "3" -> "16:00" to "00:00"; else -> "" to ""
        }
    }

    fun horasTurnoMudadas(cod: String): Boolean {
        versaoHorasTurnos
        val o = try { JSONObject(prefs.getString("horasTurnos", "{}") ?: "{}") } catch (e: Exception) { return false }
        return o.has(cod)
    }

    /** Nome que aparece no quadrado (ex.: "Manhã"); vazio = aparece o código (AT1). */
    fun horasTurnoNome(cod: String): String {
        versaoHorasTurnos
        val o = try { JSONObject(prefs.getString("horasTurnos", "{}") ?: "{}") } catch (e: Exception) { return "" }
        return o.optJSONObject(cod)?.optString("n")?.trim() ?: ""
    }

    /**
     * Guarda o horário e o nome de um quadrado AT/PO. Tudo vazio = repõe o normal.
     * O código (AT1, PO3…) continua a ser o que conta para os turnos; o nome é só para mostrar.
     */
    fun definirHorasTurno(cod: String, entrada: String, saida: String, nome: String) {
        val o = try { JSONObject(prefs.getString("horasTurnos", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        val x = JSONObject()
        if (entrada.isNotBlank() && saida.isNotBlank()) x.put("e", entrada).put("s", saida)
        if (nome.isNotBlank()) x.put("n", nome.trim())
        if (x.length() == 0) o.remove(cod) else o.put(cod, x)
        prefs.edit().putString("horasTurnos", o.toString()).apply()
        Codigos.carregar(getApplication())
        versaoHorasTurnos++
        aviso = when {
            x.length() == 0 -> "$cod reposto."
            nome.isNotBlank() && entrada.isBlank() -> "$cod passa a chamar-se \"${nome.trim()}\", como na escala."
            else -> "$cod passa a ser das $entrada às $saida" + (if (nome.isNotBlank()) " (\"${nome.trim()}\")." else ".")
        }
    }

    /* ---------- quadrados configuráveis no quadro da GNR (6 em branco) ---------- */

    /** Um quadrado à medida: nome, "turno" (substitui o turno) ou "extra" (soma-se ao turno), e horas. */
    data class QuadradoCfg(val nome: String = "", val tipo: String = "extra", val entrada: String = "", val saida: String = "")

    private fun lerQuadrados(): List<QuadradoCfg> {
        val a = try { JSONArray(prefs.getString("quadrados", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }
        return (0 until 6).map { i ->
            a.optJSONObject(i)?.let { QuadradoCfg(it.optString("n"), it.optString("t", "extra"), it.optString("e"), it.optString("s")) } ?: QuadradoCfg()
        }
    }

    var quadrados by mutableStateOf(lerQuadrados())
        private set

    fun configurarQuadrado(i: Int, q: QuadradoCfg) {
        val l = quadrados.toMutableList().also { it[i] = q }
        prefs.edit().putString("quadrados", JSONArray().apply {
            l.forEach { put(JSONObject().put("n", it.nome).put("t", it.tipo).put("e", it.entrada).put("s", it.saida)) }
        }.toString()).apply()
        quadrados = l
    }

    /** Lixo do quadro GNR: apaga tudo desse dia — turno, troca, gratificado (desfaz a troca, se houver), tribunal e outros. */
    fun apagarGnrDia(d: LocalDate) {
        val ctx = getApplication<Application>()
        if (Alertas.trocaGratificado(ctx, d) != null) desfazerTrocaGratificado(d)
        Alertas.extras(ctx, d).forEach { (tipo, _, _) -> Alertas.mudarExtra(ctx, d, tipo, false, "", "") }
        Alertas.guardarTextoGnr(ctx, d, "")
        definirTurno(d, null)
        versaoExtras++
        Alertas.agendar(ctx)
        aviso = "GNR de ${dataCurta(d)} apagado (turno, gratificados e outros serviços)."
    }

    fun definirTurno(d: LocalDate, t: DiaEscala?) {
        // Voltar ao código do PDF (ou tirar o turno) desfaz a troca desse dia.
        if (t == null || t.codigo == meuCodigoPdf(d)) Alertas.tirarTroca(getApplication(), d)
        val m = turnos.toMutableMap()
        if (t == null) m.remove(d.toString()) else m[d.toString()] = t
        prefs.edit().remove("antesFolga_$d").apply()
        gravarTurnos(m)
        aviso = if (t == null) "Turno da GNR tirado de ${dataCurta(d)}."
        else if (t.trabalha) "GNR a ${dataCurta(d)}: ${t.codigo} (${t.entrada}–${t.saida})." else "GNR a ${dataCurta(d)}: ${t.codigo}."
    }

    /** Folga extra num dia (ou tira-a, voltando ao que a escala ou a sequência diziam). */
    fun folgaExtra(d: LocalDate, marcar: Boolean) {
        val m = turnos.toMutableMap()
        val k = d.toString()
        if (marcar) {
            // Guarda o que lá estava (turno da escala) para poder voltar atrás.
            val antes = m[k]?.takeIf { it.codigo != FOLGA_EXTRA }
            if (antes != null) prefs.edit().putString("antesFolga_$k", "${antes.codigo}|${antes.entrada}|${antes.saida}").apply()
            m[k] = DiaEscala(d, FOLGA_EXTRA, "", "")
        } else if (m[k]?.codigo == FOLGA_EXTRA) {
            val antes = prefs.getString("antesFolga_$k", null)?.split("|")
            if (antes != null && antes.size == 3) m[k] = DiaEscala(d, antes[0], antes[1], antes[2]) else m.remove(k)
            prefs.edit().remove("antesFolga_$k").apply()
        }
        gravarTurnos(m)
        aviso = if (marcar) "Folga extra marcada a ${dataCurta(d)}." else "Folga extra tirada de ${dataCurta(d)}."
    }

    /** Dias extra ganhos no serviço, do mais recente para o mais antigo. */
    var diasGanhos by mutableStateOf(DiasGanhos.ler(prefs.getString(DiasGanhos.CHAVE, null)))
        private set

    private fun gravarDiasGanhos(l: List<DiaGanho>) {
        diasGanhos = l.sortedByDescending { it.ganho }
        prefs.edit().putString(DiasGanhos.CHAVE, DiasGanhos.texto(diasGanhos)).apply()
    }

    /** Tira a folga extra que este registo pôs no calendário (se ainda lá estiver). */
    private fun desmarcarGozado(g: DiaGanho) {
        val d = g.gozado ?: return
        if (g.marcou && turno(d)?.codigo == FOLGA_EXTRA) folgaExtra(d, false)
    }

    /** Guarda um dia ganho (novo ou mudado). Com [marcar], o dia gozado fica como folga extra no calendário. */
    fun guardarDiaGanho(g: DiaGanho, marcar: Boolean) {
        diasGanhos.firstOrNull { it.id == g.id }?.let { desmarcarGozado(it) }
        var marcou = false
        val d = g.gozado
        // Se esse dia já é folga extra ou férias marcadas à mão, fica como está.
        if (d != null && marcar && turno(d)?.codigo.let { it != FOLGA_EXTRA && it != FERIAS }) {
            folgaExtra(d, true)
            marcou = true
        }
        gravarDiasGanhos(diasGanhos.filter { it.id != g.id } + g.copy(nota = g.nota.trim(), marcou = marcou))
        Alertas.agendar(getApplication())
        aviso = "Dia ganho a ${DiasGanhos.data(g.ganho)} guardado" + (d?.let { ", gozado a ${DiasGanhos.data(it)}." } ?: ", por gozar.")
    }

    fun apagarDiaGanho(g: DiaGanho) {
        desmarcarGozado(g)
        gravarDiasGanhos(diasGanhos.filter { it.id != g.id })
        Alertas.agendar(getApplication())
        aviso = "Dia ganho a ${DiasGanhos.data(g.ganho)} apagado."
    }

    /** Tira a escala de um mês (as férias e folgas extra marcadas à mão ficam). */
    fun apagarEscala(m: YearMonth) {
        gravarTurnos(turnos.filterValues { YearMonth.from(it.data) != m || it.codigo == FERIAS || it.codigo == FOLGA_EXTRA })
        aviso = "Escala de ${mesTxt(m.atDay(1))} apagada."
    }

    /** Pagamentos que tocaram num dia: (data do pagamento, quanto foi para esse dia). */
    fun pagamentosDoDia(data: String) = pagamentos.mapNotNull { p ->
        p.partes.firstOrNull { it.first == data }?.let { p to it.second }
    }

    /** Bónus recebidos (o que sobrou dos pagamentos marcados como bónus) num mês. */
    fun bonusDoMes(m: YearMonth) = arred(pagamentos.filter { !it.adiantamento && it.dData?.let { d -> YearMonth.from(d) == m } == true }.sumOf { it.sobrou })
    fun bonusDoAno(ano: Int) = arred(pagamentos.filter { !it.adiantamento && it.dData?.year == ano }.sumOf { it.sobrou })

    /** Dinheiro adiantado que ainda não pagou nenhum dia. */
    val adiantado get() = arred(pagamentos.filter { it.adiantamento }.sumOf { it.sobrou })

    fun registarPagamento(valor: Double, data: LocalDate, notas: String, adiantamento: Boolean) {
        val p = JSONObject().put("valor", valor).put("data", data.toString()).put("notas", notas)
            .put("tipo", if (adiantamento) "adiantamento" else "bonus")
        executar("A registar o pagamento…", "registarPagamento", p,
            "Pagamento de ${euros(valor)} registado.", fechar = false)
    }

    fun apagarPagamento(p: Pagamento) {
        executar("A anular o pagamento…", "apagarPagamento", JSONObject().put("row", p.row),
            "Pagamento anulado. Os dias voltaram a ficar como estavam.", fechar = false)
    }

    fun pagarMes(m: YearMonth) {
        executar("A marcar como pago…", "pagarMes", JSONObject().put("mes", m.toString()),
            "${mesTxt(m.atDay(1))} marcado como pago.", fechar = false)
    }
    /* ---------- tarefas (visto e alarme) ---------- */

    var tarefas by mutableStateOf(Tarefas.ler(app))
        private set

    /** Pedido para abrir o separador das tarefas (ex.: ao tocar na notificação). */
    var irParaTarefas by mutableStateOf(false)

    fun recarregarTarefas() { tarefas = Tarefas.ler(getApplication()) }

    private fun mudarTarefas(l: List<Tarefa>) {
        tarefas = l
        Tarefas.gravar(getApplication(), l)
    }

    fun novaTarefa(texto: String, alarme: java.time.LocalDateTime? = null) {
        val t = texto.trim()
        if (t.isEmpty()) return
        val id = maxOf(System.currentTimeMillis(), (tarefas.maxOfOrNull { it.id } ?: 0L) + 1)
        mudarTarefas(tarefas + Tarefa(id, t, alarme = alarme))
    }

    fun marcarTarefa(t: Tarefa, feita: Boolean) =
        mudarTarefas(tarefas.map { if (it.id == t.id) it.copy(feita = feita) else it })

    fun alarmeTarefa(t: Tarefa, quando: java.time.LocalDateTime?) {
        mudarTarefas(tarefas.map { if (it.id == t.id) it.copy(alarme = quando) else it })
        if (quando != null) aviso = "Alarme marcado para " +
            "%02d/%02d às %02d:%02d".format(quando.dayOfMonth, quando.monthValue, quando.hour, quando.minute) + "."
    }

    fun editarTarefa(t: Tarefa, texto: String) {
        if (texto.isBlank()) return
        mudarTarefas(tarefas.map { if (it.id == t.id) it.copy(texto = texto.trim()) else it })
    }

    fun apagarTarefa(t: Tarefa) = mudarTarefas(tarefas.filter { it.id != t.id })

    fun apagarFeitas() = mudarTarefas(tarefas.filter { !it.feita })

    // No fim: aqui já todos os campos existem.
    init {
        prefs.registerOnSharedPreferenceChangeListener(ouvirPrefs)
        // Primeira cópia dos dados da GNR para a folha (para quem já tinha a app).
        if (configurado) copiaGnr()
    }

}


/**
 * Limpa o URL colado: tira o "google.com/url?q=...&sa=E" que o Gmail acrescenta
 * aos links e tudo o que vier depois de "/exec".
 */
fun limparUrl(texto: String): String {
    var u = texto.trim().replace(Regex("\\s+"), "")
    if (u.contains("google.com/url") && u.contains("q=")) {
        u = u.substringAfter("q=").substringBefore("&")
        u = try { java.net.URLDecoder.decode(u, "UTF-8") } catch (e: Exception) { u }
    }
    if (u.contains("/exec")) u = u.substringBefore("/exec") + "/exec"
    return u

}
