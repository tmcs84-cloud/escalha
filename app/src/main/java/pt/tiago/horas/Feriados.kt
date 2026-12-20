package pt.tiago.horas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDate
import java.time.MonthDay

/**
 * Feriados de Portugal, calculados no telemóvel para qualquer ano (sem internet).
 * Nacionais: datas fixas + os que dependem da Páscoa (Sexta-feira Santa, Páscoa, Corpo de Deus).
 * Municipal: o do concelho escolhido. Carnaval: opcional (não é feriado obrigatório).
 */
object Feriados {

    /** Concelho escolhido ("" = nenhum) e se o Carnaval conta. Mudam o calendário logo. */
    var concelho by mutableStateOf("Lamego")
    var carnaval by mutableStateOf(false)
    /** Concelho "Outro": dia e mês escritos à mão. */
    var outroDia by mutableStateOf<MonthDay?>(null)

    const val OUTRO = "Outro (escolher o dia)"

    /** Feriado municipal de cada concelho: dia fixo, ou dias a contar da Páscoa (Ascensão = +39). */
    private sealed class Data {
        data class Fixa(val mes: Int, val dia: Int) : Data()
        data class DaPascoa(val dias: Long) : Data()
    }

    private val MUNICIPAIS: Map<String, Pair<Data, String>> = linkedMapOf(
        "Lamego" to (Data.Fixa(9, 8) to "Feriado municipal de Lamego"),
        "Aveiro" to (Data.Fixa(5, 12) to "Feriado municipal de Aveiro"),
        "Beja" to (Data.DaPascoa(39) to "Feriado municipal de Beja (Ascensão)"),
        "Braga" to (Data.Fixa(6, 24) to "Feriado municipal de Braga (São João)"),
        "Bragança" to (Data.Fixa(8, 22) to "Feriado municipal de Bragança"),
        "Castelo Branco" to (Data.DaPascoa(39) to "Feriado municipal de Castelo Branco (Ascensão)"),
        "Coimbra" to (Data.Fixa(7, 4) to "Feriado municipal de Coimbra (Rainha Santa)"),
        "Évora" to (Data.Fixa(6, 29) to "Feriado municipal de Évora (São Pedro)"),
        "Faro" to (Data.Fixa(9, 7) to "Feriado municipal de Faro"),
        "Guarda" to (Data.Fixa(11, 27) to "Feriado municipal da Guarda"),
        "Leiria" to (Data.Fixa(5, 22) to "Feriado municipal de Leiria"),
        "Lisboa" to (Data.Fixa(6, 13) to "Feriado municipal de Lisboa (Santo António)"),
        "Portalegre" to (Data.Fixa(5, 23) to "Feriado municipal de Portalegre"),
        "Porto" to (Data.Fixa(6, 24) to "Feriado municipal do Porto (São João)"),
        "Santarém" to (Data.Fixa(3, 19) to "Feriado municipal de Santarém (São José)"),
        "Setúbal" to (Data.Fixa(9, 15) to "Feriado municipal de Setúbal"),
        "Viana do Castelo" to (Data.Fixa(8, 20) to "Feriado municipal de Viana do Castelo"),
        "Vila Real" to (Data.Fixa(6, 13) to "Feriado municipal de Vila Real (Santo António)"),
        "Viseu" to (Data.Fixa(9, 21) to "Feriado municipal de Viseu (São Mateus)"),
    )
    val CONCELHOS: List<String> = MUNICIPAIS.keys.toList()

    /** Domingo de Páscoa (cálculo de Meeus/Jones/Butcher, calendário gregoriano). */
    fun pascoa(ano: Int): LocalDate {
        val a = ano % 19; val b = ano / 100; val c = ano % 100
        val d = b / 4; val e = b % 4; val f = (b + 8) / 25; val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4; val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val mes = (h + l - 7 * m + 114) / 31
        val dia = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(ano, mes, dia)
    }

    private val cache = HashMap<String, Map<LocalDate, String>>()

    /** Todos os feriados do ano, com o nome. */
    fun doAno(ano: Int): Map<LocalDate, String> {
        val chave = "$ano|$concelho|$carnaval|$outroDia"
        cache[chave]?.let { return it }
        val p = pascoa(ano)
        val m = sortedMapOf<LocalDate, String>()
        fun f(mes: Int, dia: Int, nome: String) { m[LocalDate.of(ano, mes, dia)] = nome }
        f(1, 1, "Ano Novo")
        m[p.minusDays(2)] = "Sexta-feira Santa"
        m[p] = "Páscoa"
        f(4, 25, "Dia da Liberdade")
        f(5, 1, "Dia do Trabalhador")
        m[p.plusDays(60)] = "Corpo de Deus"
        f(6, 10, "Dia de Portugal")
        f(8, 15, "Assunção de Nossa Senhora")
        f(10, 5, "Implantação da República")
        f(11, 1, "Dia de Todos os Santos")
        f(12, 1, "Restauração da Independência")
        f(12, 8, "Imaculada Conceição")
        f(12, 25, "Natal")
        if (carnaval) m.putIfAbsent(p.minusDays(47), "Carnaval")
        val mun = MUNICIPAIS[concelho]
        when {
            mun != null -> {
                val dia = when (val x = mun.first) {
                    is Data.Fixa -> LocalDate.of(ano, x.mes, x.dia)
                    is Data.DaPascoa -> p.plusDays(x.dias)
                }
                m.putIfAbsent(dia, mun.second)
            }
            concelho == OUTRO && outroDia != null -> outroDia?.let {
                if (it.isValidYear(ano)) m.putIfAbsent(it.atYear(ano), "Feriado municipal")
            }
        }
        return m.also { cache[chave] = it }
    }

    private val NACIONAIS = setOf("Ano Novo", "Sexta-feira Santa", "Páscoa", "Dia da Liberdade", "Dia do Trabalhador",
        "Corpo de Deus", "Dia de Portugal", "Assunção de Nossa Senhora", "Implantação da República",
        "Dia de Todos os Santos", "Restauração da Independência", "Imaculada Conceição", "Natal", "Carnaval")

    /** Feriado ativo nesse dia: nacionais, o municipal do concelho e o Carnaval se estiver ligado. */
    fun nacional(d: LocalDate): String? = doAno(d.year)[d]

    /** Dias de férias gastos entre a e b: sem sábados, domingos nem feriados nacionais ativos. */
    fun diasFerias(a: LocalDate, b: LocalDate): Int {
        var n = 0; var d = a
        while (!d.isAfter(b)) {
            val fds = d.dayOfWeek == java.time.DayOfWeek.SATURDAY || d.dayOfWeek == java.time.DayOfWeek.SUNDAY
            if (!fds && nacional(d) == null) n++
            d = d.plusDays(1)
        }
        return n
    }

    /** Feriados nacionais em dias de semana entre a e b (os que não contam como férias). */
    fun nacionaisEmSemana(a: LocalDate, b: LocalDate): List<Pair<LocalDate, String>> {
        val out = mutableListOf<Pair<LocalDate, String>>(); var d = a
        while (!d.isAfter(b)) {
            val fds = d.dayOfWeek == java.time.DayOfWeek.SATURDAY || d.dayOfWeek == java.time.DayOfWeek.SUNDAY
            if (!fds) nacional(d)?.let { out.add(d to it) }
            d = d.plusDays(1)
        }
        return out
    }

    fun nome(d: LocalDate): String? = doAno(d.year)[d]
    fun eFeriado(d: LocalDate): Boolean = nome(d) != null
}
