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
    private val CABECALHO = Regex("""(?i)\b(rela[cç][aã]o de gratificados|data|entidade|local|hor[aá]rio|patrulha|militares|obs:?)\b""")

    /** Texto do ficheiro: PDF (texto do próprio PDF, ou leitura da imagem) ou foto. */
    suspend fun lerTexto(ctx: Context, uri: Uri): String {
        val tipo = ctx.contentResolver.getType(uri) ?: ""
        val f = File(ctx.cacheDir, "gratificados_" + System.currentTimeMillis())
        ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            ?: throw Exception("Não consegui abrir o ficheiro.")
        try {
            if (tipo == "application/pdf" || f.readBytes().take(4).toByteArray().decodeToString() == "%PDF") {
                PDFBoxResourceLoader.init(ctx.applicationContext)
                val txt = try { PDDocument.load(f).use { PDFTextStripper().apply { sortByPosition = true }.getText(it) } } catch (e: Exception) { "" }
                if (txt.isNotBlank()) return txt
                val sb = StringBuilder()
                PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
                    for (i in 0 until minOf(5, r.pageCount)) r.openPage(i).use { p ->
                        val bmp = Bitmap.createBitmap(p.width * 2, p.height * 2, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        sb.append(ocr(bmp)).append('\n')
                    }
                }
                return sb.toString()
            }
            val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: throw Exception("O ficheiro não é um PDF nem uma imagem.")
            return ocr(bmp)
        } finally {
            f.delete()
        }
    }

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

    fun ler(texto: String): List<Gratificado> {
        // Divide em blocos pelo cabeçalho "DATA".
        val blocos = texto.split(Regex("""(?m)^\s*DATA\b""")).drop(if (texto.trimStart().startsWith("DATA")) 0 else 1)
            .ifEmpty { listOf(texto) }
        val out = mutableListOf<Gratificado>()
        for (b0 in blocos) {
            var b = b0
            // "06/nov", "06-nov", "19dec", "21DEC", "6 dez"…
            val dm = Regex("""(?i)\b(\d{1,2})\s*[/.-]?\s*(jan|fev|feb|mar|abr|apr|mai|may|jun|jul|ago|aug|set|sep|out|oct|nov|dez|dec)[a-z]*\b""").find(b)
            val dn = Regex("""\b(\d{1,2})[/.-](\d{1,2})(?:[/.-](\d{2,4}))?\b""").find(b)
            val data = when {
                dm != null -> comAno(dm.groupValues[1].toInt(), mesDe(dm.groupValues[2]))
                dn != null -> {
                    val a = dn.groupValues[3].toIntOrNull()?.let { if (it < 100) 2000 + it else it }
                    try { if (a != null) LocalDate.of(a, dn.groupValues[2].toInt(), dn.groupValues[1].toInt())
                          else comAno(dn.groupValues[1].toInt(), dn.groupValues[2].toInt()) } catch (e: Exception) { null }
                }
                else -> null
            } ?: continue
            (dm ?: dn)?.let { b = b.replace(it.value, " ") }
            val hm = Regex("""(?i)\b(\d{1,2})\s*[h:]\s*(\d{2})?\s*(?:/|-|–|às|as|a)\s*(\d{1,2})\s*[h:]\s*(\d{2})?""").find(b) ?: continue
            b = b.replace(hm.value, " ")
            val entrada = hora(hm.groupValues[1], hm.groupValues[2])
            val saida = hora(hm.groupValues[3], hm.groupValues[4])
            // Observações: letra seguida de número grande (ex.: "J 2895").
            val obsR = Regex("""\b[A-Za-z]\s?\d{4,}\b""")
            val obs = obsR.findAll(b).joinToString(" ") { it.value }
            b = b.replace(obsR, " ")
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
            // Números dos militares: 2 ou 3 algarismos (ex.: o Gomes é o 40).
            val nums = Regex("""\b\d{2,3}\b""")
            val militares = nums.findAll(b).map { it.value }.distinct().sortedBy { it.toInt() }.toList() // por ordem de número
            b = b.replace(nums, " ").replace(CABECALHO, " ")
            val partes = b.lines().map { it.replace(Regex("""\s+"""), " ").trim() }.filter { it.length >= 2 }.distinct()
            out.add(Gratificado(data, entrada, saida, partes.joinToString(" · "), militares, obs, nomes.filterKeys { it in militares }))
        }
        return out
    }
}
