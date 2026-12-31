package pt.tiago.horas

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pt.tiago.horas.ui.CorPorPagar
import pt.tiago.horas.ui.Petroleo
import pt.tiago.horas.ui.Tema
import java.time.LocalTime

/** Ecrã do alarme: aparece por cima do ecrã bloqueado, com o botão "Parar". */
class AlarmeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            Tema {
                val a = AlarmeService.aTocar
                // Parado (aqui ou na notificação): fecha.
                LaunchedEffect(a) { if (a == null) finish() }
                var agora by remember { mutableStateOf(LocalTime.now()) }
                LaunchedEffect(Unit) { while (true) { agora = LocalTime.now(); delay(1000) } }
                Column(
                    Modifier.fillMaxSize().background(Petroleo).padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("%02d:%02d".format(agora.hour, agora.minute), color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Bold)
                    Text(a?.first ?: "", color = Color.White, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text(a?.second ?: "", color = Color.White, fontSize = 18.sp, textAlign = TextAlign.Center)
                    Button(
                        onClick = { AlarmeService.parar(this@AlarmeActivity); finish() },
                        modifier = Modifier.fillMaxWidth().padding(top = 32.dp).height(96.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CorPorPagar, contentColor = Color.White)
                    ) { Text("Parar", fontSize = 32.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}
