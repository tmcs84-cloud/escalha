package pt.tiago.horas

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.YearMonth

/**
 * Calendário anual das folgas numa folha A4 ao alto (12 meses, 3 por linha), em PDF:
 * para imprimir logo ou guardar e imprimir depois. Não leva turnos, notas nem muros.
 */
object CalendarioPdf {
    enum class Tipo { NADA, FOLGA, FERIAS }

    private const val LARGURA = 595
    private const val ALTURA = 842
    private const val MARGEM = 26f
    private val MESES = listOf("Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho",
        "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro")
    private val DIAS = listOf("S", "T", "Q", "Q", "S", "S", "D")

    private const val COR_FOLGA = 0xFFC2185B.toInt()
    private const val COR_FERIAS = 0xFFFDD835.toInt()
    private const val COR_FDS = 0xFFE9ECF1.toInt()
    private const val COR_TEXTO = 0xFF1B1B1F.toInt()
    private const val COR_LEVE = 0xFF5F6368.toInt()

    fun nomeFicheiro(ano: Int) = "Folgas $ano.pdf"

    fun criar(ano: Int, numero: String, tipo: (LocalDate) -> Tipo, feriados: Map<LocalDate, String>): ByteArray {
        val doc = PdfDocument()
        try {
            val pag = doc.startPage(PdfDocument.PageInfo.Builder(LARGURA, ALTURA, 1).create())
            desenhar(pag.canvas, ano, numero, tipo, feriados)
            doc.finishPage(pag)
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }

    private fun desenhar(c: Canvas, ano: Int, numero: String, tipo: (LocalDate) -> Tipo, feriados: Map<LocalDate, String>) {
        val normal = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val negrito = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val letra = Paint(Paint.ANTI_ALIAS_FLAG)
        val fundo = Paint(Paint.ANTI_ALIAS_FLAG)
        val linha = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f; color = COR_TEXTO }
        fun texto(t: String, x: Float, y: Float, tam: Float, cor: Int = COR_TEXTO, forte: Boolean = false, alinhar: Paint.Align = Paint.Align.LEFT) {
            letra.textSize = tam; letra.color = cor; letra.typeface = if (forte) negrito else normal; letra.textAlign = alinhar
            c.drawText(t, x, y, letra)
        }

        c.drawColor(0xFFFFFFFF.toInt())
        texto("Calendário das folgas $ano", MARGEM, 42f, 20f, forte = true)
        if (numero.isNotBlank()) texto("N.º $numero", LARGURA - MARGEM, 42f, 13f, COR_LEVE, alinhar = Paint.Align.RIGHT)

        val espaco = 14f
        val largMes = (LARGURA - 2 * MARGEM - 2 * espaco) / 3
        val largDia = largMes / 7
        val altDia = 22f
        var folgas = 0
        var ferias = 0
        for (m in 1..12) {
            val x0 = MARGEM + ((m - 1) % 3) * (largMes + espaco)
            val y0 = 60f + ((m - 1) / 3) * 176f
            texto(MESES[m - 1], x0 + 2f, y0 + 11f, 11.5f, forte = true)
            for (i in 0..6) texto(DIAS[i], x0 + largDia * (i + 0.5f), y0 + 23f, 7.5f, COR_LEVE, i >= 5, Paint.Align.CENTER)
            val mes = YearMonth.of(ano, m)
            val vazios = mes.atDay(1).dayOfWeek.value - 1
            for (n in 1..mes.lengthOfMonth()) {
                val d = mes.atDay(n)
                val col = (vazios + n - 1) % 7
                val lin = (vazios + n - 1) / 7
                val r = RectF(x0 + col * largDia + 1f, y0 + 27f + lin * altDia + 1f, x0 + (col + 1) * largDia - 1f, y0 + 27f + (lin + 1) * altDia - 1f)
                val t = tipo(d)
                val cor = when (t) {
                    Tipo.FOLGA -> { folgas++; COR_FOLGA }
                    Tipo.FERIAS -> { ferias++; COR_FERIAS }
                    Tipo.NADA -> if (col >= 5) COR_FDS else null
                }
                if (cor != null) { fundo.color = cor; c.drawRoundRect(r, 3f, 3f, fundo) }
                if (feriados.containsKey(d)) {
                    val dentro = RectF(r).apply { inset(0.6f, 0.6f) }
                    c.drawRoundRect(dentro, 3f, 3f, linha)
                }
                texto("$n", r.centerX(), r.centerY() + 3.5f, 10f, if (t == Tipo.FOLGA) 0xFFFFFFFF.toInt() else COR_TEXTO,
                    t != Tipo.NADA || feriados.containsKey(d), Paint.Align.CENTER)
            }
        }

        // Legenda, com o total de dias.
        var x = MARGEM
        val yL = 776f
        fun item(t: String, cor: Int?, contorno: Boolean = false) {
            val q = RectF(x, yL - 8.5f, x + 11f, yL + 1.5f)
            if (cor != null) { fundo.color = cor; c.drawRoundRect(q, 2f, 2f, fundo) }
            if (contorno) c.drawRoundRect(q, 2f, 2f, linha)
            texto(t, x + 15f, yL, 9f)
            x += 15f + letra.measureText(t) + 18f
        }
        item("Folga ($folgas dias)", COR_FOLGA)
        if (ferias > 0) item("Férias ($ferias dias marcados)", COR_FERIAS)
        item("Fim de semana", COR_FDS)
        item("Feriado", null, true)

        // Feriados por extenso, partidos em linhas.
        var y = 792f
        var atual = ""
        letra.textSize = 7.5f; letra.typeface = normal
        for ((d, nome) in feriados.toSortedMap()) {
            val f = "${d.dayOfMonth}/${d.monthValue} $nome"
            val junto = if (atual.isEmpty()) f else "$atual  ·  $f"
            letra.textSize = 7.5f; letra.typeface = normal
            if (letra.measureText(junto) > LARGURA - 2 * MARGEM) {
                texto(atual, MARGEM, y, 7.5f, COR_LEVE); y += 10.5f; atual = f
            } else atual = junto
        }
        if (atual.isNotEmpty()) texto(atual, MARGEM, y, 7.5f, COR_LEVE)
    }

    /** Abre o ecrã de impressão do Android (impressora ou "Guardar como PDF"). */
    fun imprimir(ctx: Context, ano: Int, pdf: ByteArray) {
        val pm = ctx.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            ?: throw Exception("Este telemóvel não tem impressão. Usa \"Guardar PDF\".")
        val adaptador = object : PrintDocumentAdapter() {
            override fun onLayout(antes: PrintAttributes?, novo: PrintAttributes?, cancelar: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
                if (cancelar?.isCanceled == true) { cb.onLayoutCancelled(); return }
                cb.onLayoutFinished(PrintDocumentInfo.Builder(nomeFicheiro(ano))
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build(), antes != novo)
            }
            override fun onWrite(paginas: Array<out PageRange>?, destino: ParcelFileDescriptor, cancelar: CancellationSignal?, cb: WriteResultCallback) {
                try {
                    FileOutputStream(destino.fileDescriptor).use { it.write(pdf) }
                    cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    cb.onWriteFailed(e.message)
                }
            }
        }
        pm.print("Folgas $ano", adaptador, PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4.asPortrait()).build())
    }
}
