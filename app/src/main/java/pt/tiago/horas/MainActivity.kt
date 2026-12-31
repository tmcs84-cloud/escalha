package pt.tiago.horas

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import pt.tiago.horas.ui.App
import pt.tiago.horas.ui.NovidadesDialogo
import pt.tiago.horas.ui.Tema

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val pedirAvisos = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Tema { App(vm); NovidadesDialogo() } }
        if (savedInstanceState == null) receber(intent)
        // Alertas da escala: pede para mostrar notificações e marca o das 18h.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            pedirAvisos.launch(Manifest.permission.POST_NOTIFICATIONS)
        Alertas.agendar(this)
        Tarefas.reagendar(this)
        AvisoMuros.reagendar(this)
        NovaVersao.agendar(this)
        if (savedInstanceState == null) NovaVersao.verificarJa(this)
        pedirBateria()
    }

    /** Uma vez: pede para tirar a app da poupança de bateria, para o alerta e a previsão chegarem a horas. */
    private fun pedirBateria() {
        if (COLEGAS) return
        val p = getSharedPreferences("config", MODE_PRIVATE)
        if (p.getBoolean("pediuBateria", false)) return
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        p.edit().putBoolean("pediuBateria", true).apply()
        try {
            startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {}
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receber(intent)
    }

    /** Escala em PDF partilhada de outra app (ex.: WhatsApp). */
    private fun receber(i: Intent?) {
        // Pergunta dos muros: "Sim, confirmo" guarda as horas previstas; "Alterar horas" abre o dia para corrigir.
        i?.getStringExtra("muros")?.let { acao ->
            val d = i.getStringExtra("dia")?.let { dataOuNull(it) } ?: return
            vm.aPesquisar = false
            when (acao) {
                "sim" -> vm.confirmarMuros(d)
                "nao" -> vm.recusarMuros(d)
                else -> vm.alterarMuros(d)
            }
            i.removeExtra("muros")
            return
        }
        // Toque na notificação do alerta da escala ou da previsão: abre o dia, já com a previsão do tempo.
        i?.getStringExtra("previsao")?.let { dia ->
            i.removeExtra("previsao")
            dataOuNull(dia)?.let { vm.abrirPrevisao(it) }
            return
        }
        // Toque na notificação de uma tarefa: abre o separador das tarefas.
        if (i?.getBooleanExtra("abrirTarefas", false) == true) {
            vm.recarregarTarefas()
            vm.emEdicao = null
            vm.aPesquisar = false
            vm.irParaTarefas = true
            return
        }
        val uri: Uri? = when (i?.action) {
            Intent.ACTION_SEND ->
                if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> i.data
            else -> null
        }
        // A app vê sozinha se é a escala ou a folha dos gratificados.
        uri?.let { vm.importarFicheiro(it) }
    }

    override fun onResume() {
        super.onResume()
        // Alarme a tocar: mostra logo o botão "Parar".
        if (AlarmeService.aTocar != null) startActivity(Intent(this, AlarmeActivity::class.java))
    }

    override fun onRestart() {
        super.onRestart()
        vm.recarregarTarefas()
        if (vm.configurado && vm.emEdicao == null) vm.carregar()
    }
}
