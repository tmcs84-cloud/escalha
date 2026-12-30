package pt.tiago.horas.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import pt.tiago.horas.Estado

val Petroleo = Color(0xFF1F4E5F)
val Ambar = Color(0xFFE0A030)

/* Cores dos dias no calendário. */
val CorPago = Color(0xFF2E7D32)
val CorParcial = Color(0xFFEF8F00)
val CorPorPagar = Color(0xFFC62828)
val CorPrevisto = Color(0xFF1565C0)
val CorFolga = Color(0xFFC2185B)
val CorFolgaTexto = Color(0xFF8E1B23)
val CorTurno = Color(0xFF455A64)
val CorServico = Color(0xFF283593)
val CorNota = Color(0xFFFF6F00)
val CorServicoTexto = Color(0xFF0D3C61)
/** Dias extra ganhos: turquesa, que não se usa em mais nada. O texto por cima é escuro. */
val CorGanho = Color(0xFF00BFA5)
val CorGanhoTexto = Color(0xFF00251F)
val CorFerias = Color(0xFFFDD835)
val CorFeriasTexto = Color(0xFF3E2C00)

fun corEstado(e: Estado): Color = when (e) {
    Estado.Pago -> CorPago
    Estado.Parcial -> CorParcial
    Estado.PorPagar -> CorPorPagar
}

private val Claro = lightColorScheme(
    primary = Petroleo, onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E6EC), onPrimaryContainer = Color(0xFF0B2630),
    secondary = Ambar, onSecondary = Color(0xFF231703),
    secondaryContainer = Color(0xFFF7E3BC), onSecondaryContainer = Color(0xFF2C1D05),
    background = Color(0xFFF5F3EE), surface = Color.White,
    surfaceVariant = Color(0xFFE9E6DF)
)

private val Escuro = darkColorScheme(
    primary = Color(0xFF8CC6D8), onPrimary = Color(0xFF07303D),
    primaryContainer = Color(0xFF1B4553), onPrimaryContainer = Color(0xFFD3E6EC),
    secondary = Color(0xFFF0BD5C), onSecondary = Color(0xFF2C1D05),
    secondaryContainer = Color(0xFF4A3410), onSecondaryContainer = Color(0xFFF7E3BC),
    background = Color(0xFF121617), surface = Color(0xFF1B2022),
    surfaceVariant = Color(0xFF283033)
)

@Composable
fun Tema(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Escuro else Claro, content = content)
}
