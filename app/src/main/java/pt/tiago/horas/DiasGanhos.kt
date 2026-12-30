package pt.tiago.horas

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Dia extra ganho no serviço: o dia em que se ganhou, o dia em que se gozou (null = ainda por gozar)
 * e uma nota com o motivo. Ficam na preferência "diasGanhos", que entra na cópia do Google Drive.
 */
data class DiaGanho(
    val id: Long,
    val ganho: LocalDate,
    val gozado: LocalDate? = null,
    val nota: String = "",
    /** A folga extra do dia gozado foi posta no calendário por este registo (sai com ele). */
    val marcou: Boolean = false
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("ganho", ganho.toString())
        .put("gozado", gozado?.toString() ?: "").put("nota", nota).put("marcou", marcou)
}

object DiasGanhos {
    const val CHAVE = "diasGanhos"
    private val fmt = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun data(d: LocalDate): String = d.format(fmt)

    fun ler(s: String?): List<DiaGanho> {
        val a = try { JSONArray(s ?: "[]") } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val g = dataOuNull(o.optString("ganho")) ?: return@mapNotNull null
            DiaGanho(o.optLong("id"), g, dataOuNull(o.optString("gozado")), o.optString("nota"), o.optBoolean("marcou"))
        }.sortedByDescending { it.ganho }
    }

    fun texto(l: List<DiaGanho>): String = JSONArray(l.map { it.json() }).toString()
}
