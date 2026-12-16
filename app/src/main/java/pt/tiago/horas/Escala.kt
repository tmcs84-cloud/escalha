package pt.tiago.horas

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

/** Uma letra do PDF com a sua posição na página. */
class Letra(val c: String, val x0: Float, val x1: Float, val y: Float) {
    val xc get() = (x0 + x1) / 2
}

/** O que a escala diz para um dia. entrada/saida vazias = descanso ou folga (sem horas). */
/** Código dos dias de férias marcados à mão. */
const val FERIAS = "Férias"

/** Código das folgas extra marcadas à mão num dia. */
const val FOLGA_EXTRA = "Folga"

data class DiaEscala(val data: LocalDate, val codigo: String, val entrada: String, val saida: String) {
    val trabalha get() = entrada.isNotBlank() && saida.isNotBlank()
    val minutos get() = if (trabalha) periodo(entrada, saida) else 0
    /** Férias marcadas à mão ou LF na escala. */
    val eFerias get() = codigo == FERIAS || codigo == "LF"
}

/** A escala da GNR lida do PDF: as letras ficam guardadas para se poder mudar o número sem reler. */
class Escala(private val letras: List<Letra>, private val texto: String) {

    private class Linha(val y: Float, val letras: MutableList<Letra>)
    private class Palavra(var t: String, val x0: Float, var x1: Float)

    private val linhas: List<Linha> by lazy {
        val out = mutableListOf<Linha>()
        for (l in letras.sortedBy { it.y }) {
            val ult = out.lastOrNull()
            if (ult != null && abs(ult.y - l.y) < 3f) ult.letras.add(l) else out.add(Linha(l.y, mutableListOf(l)))
        }
        out
    }

    private fun palavras(l: Linha): List<Palavra> = palavras(l.letras)

    private fun palavras(letras: List<Letra>): List<Palavra> {
        val out = mutableListOf<Palavra>()
        for (c in letras.sortedBy { it.x0 }) {
            val ult = out.lastOrNull()
            if (ult != null && c.x0 - ult.x1 < 2f) { ult.t += c.c; ult.x1 = c.x1 } else out.add(Palavra(c.c, c.x0, c.x1))
        }
        return out
    }

    /** Centro de cada coluna de dia (1..31), tirado da linha de cabeçalho com os números dos dias. */
    private val colunas: Map<Int, Float> by lazy {
        var melhor = emptyList<Palavra>()
        for (l in linhas) {
            val nums = palavras(l).filter { it.t.toIntOrNull()?.let { n -> n in 1..31 } == true }
            if (nums.size > melhor.size) melhor = nums
        }
        if (melhor.size < 28) emptyMap() else melhor.associate { it.t.toInt() to (it.x0 + it.x1) / 2 }
    }

    /**
     * Palavras da coluna dos nomes (antes do dia 1). Corta letra a letra, para um número
     * colado ao primeiro dia (ex.: "3072PO2") não se perder.
     */
    private fun esquerda(l: Linha, limite: Float): List<Palavra> = palavras(l.letras.filter { it.xc < limite })

    /** Mês da escala ("DEZEMBRO 2026"); se não encontrar, null. */
    val mes: YearMonth? by lazy {
        val m = Regex("(JANEIRO|FEVEREIRO|MAR[CÇ]O|ABRIL|MAIO|JUNHO|JULHO|AGOSTO|SETEMBRO|OUTUBRO|NOVEMBRO|DEZEMBRO)\\s*(\\d{4})")
            .find(texto.uppercase()) ?: return@lazy null
        val n = listOf("JANEIRO", "FEVEREIRO", "MARCO", "ABRIL", "MAIO", "JUNHO", "JULHO", "AGOSTO",
            "SETEMBRO", "OUTUBRO", "NOVEMBRO", "DEZEMBRO").indexOf(m.groupValues[1].replace('Ç', 'C')) + 1
        YearMonth.of(m.groupValues[2].toInt(), n)
    }

    val valida get() = colunas.isNotEmpty()

    /** Os dias da pessoa com este número (ex.: 921). Lista vazia se o número não estiver na escala. */
    fun dias(numero: String, mesEscala: YearMonth): List<DiaEscala> {
        val col = colunas
        if (col.size < 2) return emptyList()
        val passo = ((col[col.keys.max()]!! - col[col.keys.min()]!!) / (col.keys.max() - col.keys.min())).let { abs(it) }
        val limite = col[1]!! - passo / 2
        val linha = linhas.firstOrNull { l -> esquerda(l, limite).any { it.t == numero.trim() } } ?: return emptyList()
        val porDia = sortedMapOf<Int, String>()
        for (c in linha.letras.sortedBy { it.x0 }) {
            if (c.xc < limite) continue
            val d = col.minByOrNull { abs(it.value - c.xc) }!!.key
            porDia[d] = (porDia[d] ?: "") + c.c
        }
        return porDia.mapNotNull { (d, cod) ->
            if (d > mesEscala.lengthOfMonth()) return@mapNotNull null
            val (e, s) = horasDoCodigo(cod)
            DiaEscala(mesEscala.atDay(d), cod.trim().uppercase(), e, s)
        }
    }

    /**
     * Todos os militares da escala: para cada dia, (nome e número, código). Ex.: "Santos 918" → AT3.
     * Uma linha conta como militar se tiver um número de 3 ou 4 algarismos antes da coluna do dia 1.
     */
    fun todos(mesEscala: YearMonth): Map<LocalDate, List<Pair<String, String>>> {
        val col = colunas
        if (col.size < 2) return emptyMap()
        val passo = ((col[col.keys.max()]!! - col[col.keys.min()]!!) / (col.keys.max() - col.keys.min())).let { abs(it) }
        val limite = col[1]!! - passo / 2
        // Números de 2 a 4 algarismos (ex.: "Gomes 40", "Correia 3072").
        val numero = Regex("\\d{2,4}")
        val out = mutableMapOf<LocalDate, MutableList<Pair<String, String>>>()
        for (l in linhas) {
            val esq = esquerda(l, limite)
            val iNum = esq.indexOfLast { numero.matches(it.t) }
            val rotulo = if (iNum >= 0) {
                val nome = esq.getOrNull(iNum - 1)?.t?.takeIf { it.any(Char::isLetter) }
                listOfNotNull(nome, esq[iNum].t).joinToString(" ")
            } else {
                // Militar só com nome, sem número (ex.: "Ferreira"): conta se tiver códigos nos dias.
                val ws = esq.map { it.t }.filter { w -> w.any(Char::isLetter) }
                if (ws.isEmpty() || ws.any { it.uppercase() in CABECALHOS } || l.letras.none { it.xc >= limite }) continue
                ws.joinToString(" ")
            }
            val porDia = sortedMapOf<Int, String>()
            for (c in l.letras.sortedBy { it.x0 }) {
                if (c.xc < limite) continue
                val d = col.minByOrNull { abs(it.value - c.xc) }!!.key
                porDia[d] = (porDia[d] ?: "") + c.c
            }
            porDia.forEach { (d, cod) ->
                if (d <= mesEscala.lengthOfMonth() && cod.isNotBlank())
                    out.getOrPut(mesEscala.atDay(d)) { mutableListOf() }.add(rotulo to cod.trim().uppercase())
            }
        }
        return out
    }

    companion object {
        /** Palavras da coluna dos nomes que não são militares (cabeçalhos e totais). */
        private val CABECALHOS = setOf("APELIDO", "NOME", "Nº", "N°", "NO", "N.º", "TOTAL", "TOTAIS", "GUARDA", "POSTO", "MILITAR", "MILITARES")

        fun ler(ctx: Context, uri: Uri): Escala {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            val letras = mutableListOf<Letra>()
            val texto = ctx.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Não consegui abrir o ficheiro." }
                PDDocument.load(input).use { doc ->
                    val leitor = object : PDFTextStripper() {
                        override fun writeString(text: String?, posicoes: MutableList<TextPosition>?) {
                            posicoes?.forEach { p ->
                                val u = p.unicode ?: return@forEach
                                if (u.isBlank()) return@forEach
                                letras.add(Letra(u, p.xDirAdj, p.xDirAdj + p.widthDirAdj, p.yDirAdj))
                            }
                            super.writeString(text, posicoes)
                        }
                    }
                    leitor.sortByPosition = true
                    leitor.startPage = 1
                    leitor.endPage = 1
                    leitor.getText(doc)
                }
            }
            return Escala(letras, texto)
        }
    }
}

/**
 * Horas de cada código da escala:
 * turno 1 (PO1/AT1) 00:00–08:00, turno 2 08:00–16:00, turno 3 16:00–00:00;
 * horários escritos ("9/17", "13/21", "8/14") contam com essas horas;
 * DSO, DSC, DC, LF e o resto são descanso, sem horas.
 */
/**
 * Nomes dos quadrados AT/PO ajustados à escala: se a escala passar a escrever outro código
 * (ex.: "PA1" em vez de "AT1"), o quadrado AT1 pode ter esse nome e a app trata "PA1" como AT1
 * (horas, colegas do mesmo turno, alertas e previsão).
 */
object Codigos {
    /** código escrito na escala (maiúsculas, sem espaços) → quadrado (AT1, PO3…) */
    @Volatile var mapa: Map<String, String> = emptyMap()
    /** horário mudado à mão de cada quadrado */
    @Volatile var horas: Map<String, Pair<String, String>> = emptyMap()

    fun carregar(ctx: android.content.Context) {
        val o = try { org.json.JSONObject(ctx.getSharedPreferences("config", android.content.Context.MODE_PRIVATE)
            .getString("horasTurnos", "{}") ?: "{}") } catch (e: Exception) { org.json.JSONObject() }
        val m = mutableMapOf<String, String>(); val h = mutableMapOf<String, Pair<String, String>>()
        o.keys().forEach { slot ->
            val x = o.optJSONObject(slot) ?: return@forEach
            x.optString("n").uppercase().replace(" ", "").takeIf { it.isNotBlank() }?.let { m[it] = slot }
            if (x.optString("e").isNotBlank() && x.optString("s").isNotBlank()) h[slot] = x.optString("e") to x.optString("s")
        }
        mapa = m; horas = h
    }

    /** "PA1" → "AT1" se o quadrado AT1 se chamar PA1; senão fica igual. */
    fun slot(cod: String): String { val c = cod.uppercase().replace(" ", ""); return mapa[c] ?: c }
}

fun horasDoCodigo(codigo: String): Pair<String, String> {
    val c = Codigos.slot(codigo)
    Codigos.horas[c]?.let { return it }
    Regex("""(\d{1,2})(?::(\d{2}))?[/\-](\d{1,2})(?::(\d{2}))?""").find(c)?.let { m ->
        val h1 = m.groupValues[1].toInt(); val h2 = m.groupValues[3].toInt()
        if (h1 in 0..24 && h2 in 0..24) {
            val e = "%02d:%s".format(h1 % 24, m.groupValues[2].ifEmpty { "00" })
            val s = "%02d:%s".format(h2 % 24, m.groupValues[4].ifEmpty { "00" })
            return e to s
        }
    }
    return when (Regex("""(?:PO|AT)([123])""").find(c)?.groupValues?.get(1)) {
        "1" -> "00:00" to "08:00"
        "2" -> "08:00" to "16:00"
        "3" -> "16:00" to "00:00"
        else -> "" to ""
    }
}

