package pt.tiago.horas

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Folgas da escala (DSO/DSC). A sequência repete-se de 5 em 5 semanas:
 * fim de semana; na semana seguinte sexta; depois quinta e sexta; quarta e quinta;
 * terça e quarta; segunda; e volta ao fim de semana.
 *
 * Cada "mudança" é uma segunda-feira em que a folga é só nesse dia. A sequência conta a partir
 * dela e vale desde a semana anterior (a da folga de terça e quarta) até à mudança seguinte.
 */
object Folgas {
    /** Ciclo de 35 dias a começar numa sexta (F = folga, w = serviço). A segunda sozinha está no índice 17. */
    private const val CICLO = "FwwwwFFwwwwFFwwwwFwwwwFFwwwwFwwwwwF"
    private const val SEGUNDA_NO_CICLO = 17

    /** Segunda-feira de folga que confere com a escala de dezembro de 2026 e o calendário de 2027. */
    val PADRAO: LocalDate = LocalDate.of(2026, 12, 14)

    /** Antes disto não marca nada. */
    private val DESDE: LocalDate = LocalDate.of(2026, 12, 1)

    fun eFolga(d: LocalDate, segundas: List<LocalDate>): Boolean {
        if (d.isBefore(DESDE) || segundas.isEmpty()) return false
        val ordenadas = segundas.sorted()
        // A mudança que vale para este dia: a última que começa (uma semana antes da segunda) até ele.
        val m = ordenadas.lastOrNull { !d.isBefore(it.minusDays(7)) } ?: ordenadas.first()
        val i = Math.floorMod(ChronoUnit.DAYS.between(m, d).toInt() + SEGUNDA_NO_CICLO, CICLO.length)
        return CICLO[i] == 'F'
    }

    fun texto(lista: List<LocalDate>) = lista.sorted().joinToString(",")
    fun ler(s: String?): List<LocalDate> =
        s.orEmpty().split(",").mapNotNull { dataOuNull(it) }.filter { it.dayOfWeek == DayOfWeek.MONDAY }
            .ifEmpty { if (COLEGAS) emptyList() else listOf(PADRAO) }
}
