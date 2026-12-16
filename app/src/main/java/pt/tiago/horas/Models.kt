package pt.tiago.horas

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

val PT: Locale = Locale.forLanguageTag("pt-PT")

enum class Estado(val texto: String) { Pago("Pago"), Parcial("Pago em parte"), PorPagar("Por pagar") }

/** Um dia de trabalho (uma linha do separador Registos). */
data class Dia(
    val row: Int = 0,
    val data: String,
    val me: String = "", val ms: String = "",
    val te: String = "", val ts: String = "",
    /** Horas metidas à mão (minutos), quando não se usam os relógios. */
    val minutosDiretos: Int = 0,
    val valorHora: Double = 10.0,
    val recebido: Double = 0.0,
    val notas: String = ""
) {
    val dData: LocalDate? get() = dataOuNull(data)
    val usaRelogios get() = me.isNotBlank() || te.isNotBlank()
    val minutosManha get() = periodo(me, ms)
    val minutosTarde get() = periodo(te, ts)
    val minutos get() = if (usaRelogios) minutosManha + minutosTarde else minutosDiretos
    val valor get() = arred(minutos / 60.0 * valorHora)
    val falta get() = maxOf(0.0, arred(valor - recebido))
    val estado: Estado
        get() = when {
            valor <= 0.0 || recebido >= valor - 0.005 -> Estado.Pago
            recebido > 0.0 -> Estado.Parcial
            else -> Estado.PorPagar
        }

    companion object {
        fun from(o: JSONObject) = Dia(
            row = o.optInt("row"),
            data = o.optString("data"),
            me = o.optString("me"), ms = o.optString("ms"),
            te = o.optString("te"), ts = o.optString("ts"),
            minutosDiretos = o.optInt("minutos"),
            valorHora = if (o.isNull("valorHora")) 0.0 else o.optDouble("valorHora", 0.0),
            recebido = o.optDouble("recebido", 0.0).let { if (it.isNaN()) 0.0 else it },
            notas = o.optString("notas")
        )
    }
}

/** Um dia em que se conta ir trabalhar (ainda sem horas). */
data class Previsto(val data: String, val notas: String = "") {
    val dData: LocalDate? get() = dataOuNull(data)
    companion object {
        fun from(o: JSONObject) = Previsto(o.optString("data"), o.optString("notas"))
    }
}

const val MARCA_NOTA = "[nota] "

/** A nota de um dia sem horas (ex.: um dia que ainda não chegou). */
data class NotaDia(val data: String, val notas: String = "") {
    companion object {
        fun from(o: JSONObject) = NotaDia(o.optString("data"), o.optString("notas"))
    }
}

/** Um pagamento recebido do patrão, repartido pelos dias por pagar. */
data class Pagamento(
    val row: Int, val data: String, val valor: Double, val notas: String,
    val sobrou: Double, val partes: List<Pair<String, Double>>,
    /** "bonus" (o que sobra fica para mim) ou "adiantamento" (paga os próximos dias). */
    val tipo: String = "bonus"
) {
    val adiantamento get() = tipo == "adiantamento"
    val dData: LocalDate? get() = dataOuNull(data)

    companion object {
        fun from(o: JSONObject) = Pagamento(
            row = o.optInt("row"), data = o.optString("data"),
            valor = o.optDouble("valor", 0.0), notas = o.optString("notas"),
            sobrou = o.optDouble("sobrou", 0.0),
            tipo = o.optString("tipo", "bonus"),
            partes = o.optString("reparticao").split(";").mapNotNull { s ->
                val p = s.split("=")
                if (p.size == 2) p[1].toDoubleOrNull()?.let { p[0] to it } else null
            }
        )
    }
}

/** Uma parte da simulação: quanto vai para cada dia e se fica pago. */
data class Parte(val dia: Dia, val poe: Double, val ficaPago: Boolean)

/** Reparte um valor pelos dias por pagar, do mais antigo para o mais recente (igual ao script). */
fun repartir(dias: List<Dia>, valor: Double): Pair<List<Parte>, Double> {
    var resto = (valor * 100).roundToInt()
    val partes = mutableListOf<Parte>()
    for (d in dias.sortedBy { it.data }) {
        if (resto <= 0) break
        val falta = (d.falta * 100).roundToInt()
        if (falta <= 0) continue
        val poe = minOf(falta, resto)
        resto -= poe
        partes.add(Parte(d, poe / 100.0, poe >= falta))
    }
    return partes to resto / 100.0
}

/** Somas de um conjunto de dias (uma semana, um mês, um ano). */
data class Totais(val dias: Int, val minutos: Int, val valor: Double, val recebido: Double) {
    val falta get() = maxOf(0.0, arred(valor - recebido))
}

fun totais(lista: List<Dia>) = Totais(
    dias = lista.size,
    minutos = lista.sumOf { it.minutos },
    valor = arred(lista.sumOf { it.valor }),
    recebido = arred(lista.sumOf { minOf(it.recebido, it.valor) })
)

/* ---------- contas ---------- */

fun arred(v: Double) = (v * 100).roundToInt() / 100.0

/** "07:30" → 450 minutos; inválido → null */
fun minutosDe(h: String): Int? {
    val m = Regex("""^(\d{1,2}):(\d{2})$""").find(h.trim()) ?: return null
    val hh = m.groupValues[1].toInt()
    val mm = m.groupValues[2].toInt()
    if (hh > 23 || mm > 59) return null
    return hh * 60 + mm
}

/** Minutos entre a entrada e a saída. Se a saída for antes da entrada, passou da meia-noite. */
fun periodo(a: String, b: String): Int {
    val x = minutosDe(a) ?: return 0
    val y = minutosDe(b) ?: return 0
    val d = y - x
    return if (d <= 0) d + 1440 else d
}

/** 600 → "10h"; 570 → "9h30" */
fun horasTxt(min: Int): String {
    val h = min / 60
    val m = min % 60
    return if (m == 0) "${h}h" else "${h}h" + m.toString().padStart(2, '0')
}

/** "9,5" ou "9:30" ou "9h30" → minutos; vazio/inválido → 0 */
fun lerHoras(s: String): Int {
    val t = s.trim().lowercase().replace(" ", "")
    if (t.isEmpty()) return 0
    Regex("""^(\d{1,2})[:h](\d{1,2})?$""").find(t)?.let {
        val h = it.groupValues[1].toInt()
        val m = it.groupValues[2].ifEmpty { "0" }.toInt()
        return h * 60 + m
    }
    val n = t.removeSuffix("h").replace(',', '.').toDoubleOrNull() ?: return 0
    return (n * 60).roundToInt()
}

/** minutos → texto para o campo de horas ("1", "1,5") */
fun horasCampo(min: Int): String {
    if (min <= 0) return ""
    val h = min / 60.0
    return if (min % 60 == 0) (min / 60).toString() else String.format(PT, "%.2f", h).trimEnd('0').trimEnd(',')
}

fun euros(v: Double): String = String.format(PT, "%,.2f €", v)

fun numero(s: String): Double? = s.trim().replace("€", "").replace(" ", "").replace(',', '.').toDoubleOrNull()

fun numeroCampo(v: Double): String =
    if (v == Math.floor(v)) v.toLong().toString() else String.format(PT, "%.2f", v)

/* ---------- datas ---------- */

fun dataOuNull(s: String): LocalDate? = try { LocalDate.parse(s.trim()) } catch (e: Exception) { null }

private val fmtLonga = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM 'de' yyyy", PT)
private val fmtMes = DateTimeFormatter.ofPattern("MMMM 'de' yyyy", PT)
private val fmtCurta = DateTimeFormatter.ofPattern("d MMM", PT)

fun dataLonga(d: LocalDate) = d.format(fmtLonga).replaceFirstChar { it.uppercase() }
fun mesTxt(d: LocalDate) = d.format(fmtMes).replaceFirstChar { it.uppercase() }
fun dataCurta(d: LocalDate) = d.format(fmtCurta).replace(".", "")

fun inicioSemana(d: LocalDate): LocalDate = d.minusDays((d.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())
