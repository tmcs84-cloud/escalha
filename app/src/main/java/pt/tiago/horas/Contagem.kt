package pt.tiago.horas

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime

/** Um turno, gratificado, tribunal, folga… de um dia, para a contagem. */
data class Marcado(val data: LocalDate, val nome: String, val minutos: Int, val eServico: Boolean, val aMais: Boolean, val feito: Boolean,
                   val valor: Double = 0.0)

/** Uma linha da contagem: todos os dias com o mesmo nome (AT1, PO2, 8/16, Gratificado…). */
data class LinhaContagem(val nome: String, val dias: List<Marcado>) {
    val feitos = dias.count { it.feito }
    val porFazer = dias.size - feitos
    val minutosFeitos = dias.filter { it.feito }.sumOf { it.minutos }
    val valorFeito = dias.filter { it.feito }.sumOf { it.valor }
    val valorPorFazer = dias.filter { !it.feito }.sumOf { it.valor }
}

/** Contagem de tudo o que está marcado na GNR: turnos, serviços a mais, folgas e férias. */
object Contagem {

    private val SEM_SERVICO = setOf("DSO", "DSC", "DC", "FOLGA")
    private val SLOT = Regex("""(AT|PO)[123]""")

    /** Um serviço só conta como feito depois da hora de saída (sem horas: quando o dia acabar). */
    private fun acabou(d: LocalDate, e: String, s: String, agora: LocalDateTime): Boolean {
        val he = minutosDe(e); val hs = minutosDe(s)
        if (he == null || hs == null) return d.isBefore(agora.toLocalDate())
        val saida = d.atStartOfDay().plusMinutes((hs + if (hs <= he) 24 * 60 else 0).toLong())
        return !saida.isAfter(agora)
    }

    private fun horas(e: String, s: String) = if (e.isNotBlank() && s.isNotBlank()) periodo(e, s) else 0

    fun tudo(ctx: Context, turnos: Collection<DiaEscala>, nomeDoSlot: (String) -> String, agora: LocalDateTime): List<Marcado> {
        val out = mutableListOf<Marcado>()
        turnos.forEach { t ->
            val slot = Codigos.slot(t.codigo)
            val descanso = !t.trabalha && (t.eFerias || slot in SEM_SERVICO)
            val nome = when {
                t.eFerias -> "Férias (inclui LF)"
                SLOT.matches(slot) -> nomeDoSlot(slot).ifBlank { slot }
                // Horários postos à mão: cada horário conta em separado.
                t.codigo == "Outro" -> "Outro ${t.entrada}–${t.saida}"
                else -> t.codigo.trim()
            }
            out += Marcado(t.data, nome, t.minutos, !descanso, false,
                if (descanso) !t.data.isAfter(agora.toLocalDate()) else acabou(t.data, t.entrada, t.saida, agora))
        }
        Alertas.diasComExtras(ctx).forEach { d ->
            Alertas.extras(ctx, d).forEach { (tipo, e, s) -> out += Marcado(d, tipo, horas(e, s), true, true, acabou(d, e, s, agora),
                Alertas.valorExtra(ctx, d, tipo)) }
        }
        return out
    }

    /** Junta por nome: AT1, AT2, AT3, PO1, PO2, PO3 primeiro; depois os outros, por ordem alfabética. */
    fun linhas(l: List<Marcado>, ordemSlots: List<String>): List<LinhaContagem> =
        l.groupBy { it.nome }.map { (n, x) -> LinhaContagem(n, x.sortedBy { it.data }) }
            .sortedWith(compareBy({ ordemSlots.indexOf(it.nome).let { i -> if (i < 0) 99 else i } }, { it.nome.lowercase() }))
}
