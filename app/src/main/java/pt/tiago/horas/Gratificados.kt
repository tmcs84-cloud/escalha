package pt.tiago.horas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.time.LocalDate
import kotlin.coroutines.resume
import kotlin.math.abs

/** Um gratificado da folha: dia, horas, sítio e os números dos militares. */
data class Gratificado(
    val data: LocalDate,
    val entrada: String,
    val saida: String,
    val local: String,
    val militares: List<String>,
    val obs: String,
    /** Nomes que vêm ao lado dos números na folha (número → nome), quando os há. */
    val nomes: Map<String, String> = emptyMap()
)

/**
 * Lê a "Relação de Gratificados" (PDF do Excel ou foto da folha).
 * Cada bloco começa no cabeçalho "DATA" e tem: data (06/nov), entidade e local, horário (14H00/18H00),
 * números dos militares (2 ou 3 algarismos) e observações (ex.: "J 2895").
 */
object Gratificados {

    private val MESES = listOf("jan", "fev", "mar", "abr", "mai", "jun", "jul", "ago", "set", "out", "nov", "dez")
    /** Meses também em inglês (a folha às vezes traz "19dec", "21DEC"). */
    private val MESES_EN = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private fun mesDe(t: String): Int {
        val m = t.lowercase().take(3)
        return MESES.indexOf(m).takeIf { it >= 0 }?.plus(1) ?: (MESES_EN.indexOf(m) + 1)
    }
    private val INICIO_BLOCO = Regex("""(?m)^\s*DATA\b""")
    /** "06/nov", "06-nov", "19dec", "21DEC", "6 dez"… */
    private val DATA_MES = Regex("""(?i)\b(\d{1,2})\s*[/.-]?\s*(jan|fev|feb|mar|abr|apr|mai|may|jun|jul|ago|aug|set|sep|out|oct|nov|dez|dec)[a-z]*\b""")
    /** "06/11", "06-11-2026"… */
    private val DATA_NUM = Regex("""\b(\d{1,2})[/.-](\d{1,2})(?:[/.-](\d{2,4}))?\b""")
    private val HORAS = Regex("""(?i)\b(\d{1,2})\s*[h:]\s*(\d{2})?\s*(?:/|-|–|às|as|a)\s*(\d{1,2})\s*[h:]\s*(\d{2})?""")
    /** Observações: letra seguida de número grande (ex.: "J 2895"). */
    private val OBS = Regex("""\b[A-Za-z]\s?\d{4,}\b""")
    /** Números dos militares: 2 ou 3 algarismos (ex.: o Gomes é o 40). */
    private val NUMS = Regex("""\b\d{2,3}\b""")
    private val CABECALHO = Regex("""(?i)\b(rela[cç][aã]o de gratificados|data|entidade|local|hor[aá]rio|patrulha|militares|obs:?)\b""")

    private fun copiar(ctx: Context, uri: Uri): File {
        val f = File(ctx.cacheDir, "gratificados_" + System.currentTimeMillis())
        ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            ?: throw Exception("Não consegui abrir o ficheiro.")
        return f
    }

    private fun ePdf(ctx: Context, uri: Uri, f: File) =
        ctx.contentResolver.getType(uri) == "application/pdf" || f.readBytes().take(4).toByteArray().decodeToString() == "%PDF"

    /** Texto escrito dentro do PDF: pela posição na folha (como se vê) ou pela ordem em que está guardado. */
    private fun textoPdf(ctx: Context, f: File, ordenar: Boolean): String = try {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        PDDocument.load(f).use { PDFTextStripper().apply { sortByPosition = ordenar }.getText(it) }
    } catch (e: Exception) { "" }

    /** Leitura da imagem das páginas do PDF (como se fosse uma foto). */
    private suspend fun ocrPdf(f: File): String = try {
        val sb = StringBuilder()
        PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
            for (i in 0 until minOf(5, r.pageCount)) r.openPage(i).use { p ->
                val bmp = Bitmap.createBitmap(p.width * 2, p.height * 2, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                sb.append(ocr(bmp)).append('\n')
            }
        }
        sb.toString()
    } catch (e: Exception) { "" }

    /** Texto do ficheiro: PDF (texto do próprio PDF, ou leitura da imagem) ou foto. */
    suspend fun lerTexto(ctx: Context, uri: Uri): String {
        val f = copiar(ctx, uri)
        try {
            if (ePdf(ctx, uri, f)) return textoPdf(ctx, f, true).ifBlank { ocrPdf(f) }
            val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: throw Exception("O ficheiro não é um PDF nem uma imagem.")
            return ocr(bmp)
        } finally {
            f.delete()
        }
    }

    /**
     * Lê a folha de várias maneiras e fica com a leitura mais completa:
     * 1) texto do PDF pela posição na folha; 2) texto do PDF pela ordem em que está guardado;
     * 3) leitura da imagem (OCR), só se as outras não chegarem. Cada texto é lido por blocos e por colunas.
     * Devolve (texto lido, gratificados).
     */
    suspend fun lerFicheiro(ctx: Context, uri: Uri): Pair<String, List<Gratificado>> {
        val f = copiar(ctx, uri)
        try {
            val leituras = mutableListOf<Pair<String, List<Gratificado>>>()
            fun melhor() = leituras.maxByOrNull { pontos(it.second) }  // em empate fica a primeira
            if (ePdf(ctx, uri, f)) {
                for (ordenar in listOf(true, false)) textoPdf(ctx, f, ordenar).takeIf { it.isNotBlank() }?.let { leituras += it to ler(it) }
                val m = melhor()
                // A leitura da imagem é mais lenta: só se o texto não chegar (ou o PDF não tiver texto nenhum).
                val falta = m == null || (!completo(m.first, m.second) && m.first.lowercase().contains("gratific"))
                if (falta) ocrPdf(f).takeIf { it.isNotBlank() }?.let { leituras += it to ler(it) }
            } else {
                val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: throw Exception("O ficheiro não é um PDF nem uma imagem.")
                ocr(bmp).let { leituras += it to ler(it) }
            }
            return melhor() ?: ("" to emptyList())
        } finally {
            f.delete()
        }
    }

    /** Mais pontos = leitura melhor: gratificados com militares valem mais. */
    private fun pontos(l: List<Gratificado>) =
        l.count { it.militares.isNotEmpty() } * 1000 + l.size * 100 + l.sumOf { it.militares.size }

    /** Leitura completa: tantos gratificados como cabeçalhos "DATA", todos com militares. */
    private fun completo(texto: String, l: List<Gratificado>) =
        l.isNotEmpty() && l.all { it.militares.isNotEmpty() } && l.size >= INICIO_BLOCO.findAll(texto).count()

    private suspend fun ocr(bmp: Bitmap): String = suspendCancellableCoroutine { cont ->
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { cont.resume(it.text) }
            .addOnFailureListener { cont.resume("") }
    }

    /** O ano mais perto de hoje para um dia/mês sem ano. */
    private fun comAno(dia: Int, mes: Int, hoje: LocalDate = LocalDate.now()): LocalDate? =
        listOf(hoje.year - 1, hoje.year, hoje.year + 1)
            .mapNotNull { a -> try { LocalDate.of(a, mes, dia) } catch (e: Exception) { null } }
            .minByOrNull { abs(it.toEpochDay() - hoje.toEpochDay()) }

    private fun hora(h: String, m: String?) = "%02d:%02d".format(h.toInt() % 24, (m?.toIntOrNull() ?: 0))

    private val CARGOS = setOf("guarda", "cabo", "sargento", "cmdt", "comandante", "militar", "militares", "posto", "gnr", "data",
        "entidade", "local", "horario", "horário", "patrulha", "obs", "sr", "sra", "tenente", "alferes", "capitao", "capitão", "principal",
        "chefe", "ajudante", "mor", "cab", "gd", "sarg")
    private fun eCargo(p: String) = p.lowercase() in CARGOS || CABECALHO.matches(p)
    private fun bonito(p: String) = p.lowercase().replaceFirstChar { it.uppercase() }

    private fun dataDe(m: MatchResult, mes: Boolean): LocalDate? = try {
        if (mes) comAno(m.groupValues[1].toInt(), mesDe(m.groupValues[2]))
        else {
            val a = m.groupValues[3].toIntOrNull()?.let { if (it < 100) 2000 + it else it }
            if (a != null) LocalDate.of(a, m.groupValues[2].toInt(), m.groupValues[1].toInt())
            else comAno(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
    } catch (e: Exception) { null }

    /** O que sobra do texto (entidade e local), sem números nem cabeçalhos. */
    private fun sitio(t: String) = t.replace(NUMS, " ").replace(CABECALHO, " ").lines()
        .map { it.replace(Regex("""\s+"""), " ").trim() }.filter { it.length >= 2 }.distinct().joinToString(" · ")

    /** Lê o texto por blocos e por colunas e fica com a leitura mais completa (em empate, por blocos). */
    fun ler(texto: String): List<Gratificado> {
        val a = lerPorBlocos(texto)
        val b = try { lerPorColunas(texto) } catch (e: Exception) { emptyList() }
        return if (pontos(b) > pontos(a)) b else a
    }

    /** Cada bloco (do cabeçalho "DATA" ao seguinte) tem o dia, as horas e os números juntos. */
    private fun lerPorBlocos(texto: String): List<Gratificado> {
        // Divide em blocos pelo cabeçalho "DATA".
        val blocos = texto.split(INICIO_BLOCO).drop(if (texto.trimStart().startsWith("DATA")) 0 else 1)
            .ifEmpty { listOf(texto) }
        val out = mutableListOf<Gratificado>()
        for (b0 in blocos) {
            var b = b0
            val dm = DATA_MES.find(b)
            val dn = DATA_NUM.find(b)
            val data = when {
                dm != null -> dataDe(dm, true)
                dn != null -> dataDe(dn, false)
                else -> null
            } ?: continue
            (dm ?: dn)?.let { b = b.replace(it.value, " ") }
            val hm = HORAS.find(b) ?: continue
            b = b.replace(hm.value, " ")
            val entrada = hora(hm.groupValues[1], hm.groupValues[2])
            val saida = hora(hm.groupValues[3], hm.groupValues[4])
            val obs = OBS.findAll(b).joinToString(" ") { it.value }
            b = b.replace(OBS, " ")
            // Nomes ao lado dos números (ex.: "Pereira 727" ou "727 Pereira").
            val nomes = mutableMapOf<String, String>()
            // Só nomes escritos "Pereira" (não "ARMAMAR", "CIVIL"…: em maiúsculas costuma ser a entidade ou o local).
            val palavra = """([A-ZÀ-Ý][a-zà-ÿ]{2,})"""
            Regex("""$palavra\s*[-–(]?\s*(\d{2,3})\b""").findAll(b).forEach { m ->
                val nome = m.groupValues[1]
                if (!eCargo(nome)) nomes.putIfAbsent(m.groupValues[2], bonito(nome))
            }
            Regex("""\b(\d{2,3})\s*[-–)]?\s*$palavra""").findAll(b).forEach { m ->
                val nome = m.groupValues[2]
                if (!eCargo(nome)) nomes.putIfAbsent(m.groupValues[1], bonito(nome))
            }
            val militares = NUMS.findAll(b).map { it.value }.distinct().sortedBy { it.toInt() }.toList() // por ordem de número
            out.add(Gratificado(data, entrada, saida, sitio(b), militares, obs, nomes.filterKeys { it in militares }))
        }
        return out
    }

    /**
     * Quando o PDF guarda a folha "às colunas": primeiro todos os cabeçalhos com os números dos militares,
     * e só no fim as linhas com dia, entidade, local e horas (por outra ordem).
     * Junta cada grupo de números à sua linha pela ordem dos dias (as tabelas da folha vão por dia).
     */
    private fun lerPorColunas(texto: String): List<Gratificado> {
        val soNumeros = Regex("""^\s*(\d{2,3}\s*)+$""")
        val grupos = texto.split(INICIO_BLOCO).drop(1).map { bl ->
            bl.lines().filter { soNumeros.matches(it) }.flatMap { l -> NUMS.findAll(l).map { it.value }.toList() }.distinct()
        }.filter { it.isNotEmpty() }
        if (grupos.isEmpty()) return emptyList()
        // Linhas: cada dia até ao dia seguinte, com as horas lá dentro.
        val datas = (DATA_MES.findAll(texto).map { it to true } + DATA_NUM.findAll(texto).map { it to false })
            .mapNotNull { (m, mes) -> dataDe(m, mes)?.let { m to it } }  // só datas que existem (não "00/18" das horas)
            .sortedBy { it.first.range.first }.toList()
        data class Linha(val data: LocalDate, val e: String, val s: String, val local: String, val obs: String)
        val linhas = datas.mapIndexedNotNull { i, (m, data) ->
            val fim = datas.getOrNull(i + 1)?.first?.range?.first ?: texto.length
            var t = texto.substring(m.range.last + 1, fim)
            // Os números dos militares não fazem parte da linha: corta antes do cabeçalho seguinte.
            INICIO_BLOCO.find(t)?.let { t = t.substring(0, it.range.first) }
            val hm = HORAS.find(t) ?: return@mapIndexedNotNull null
            t = t.replace(hm.value, " ")
            val obs = OBS.findAll(t).joinToString(" ") { it.value }
            t = t.replace(OBS, " ")
            Linha(data, hora(hm.groupValues[1], hm.groupValues[2]), hora(hm.groupValues[3], hm.groupValues[4]),
                sitio(t.lines().filterNot { soNumeros.matches(it) }.joinToString("\n")), obs)
        }
        if (linhas.size != grupos.size) return emptyList()
        return linhas.sortedWith(compareBy({ it.data }, { it.e })).zip(grupos).map { (l, g) ->
            Gratificado(l.data, l.e, l.s, l.local, g.sortedBy { it.toInt() }, l.obs)
        }
    }
}
