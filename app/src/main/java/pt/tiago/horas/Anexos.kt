package pt.tiago.horas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.Normalizer
import java.util.UUID
import kotlin.coroutines.resume

/** Um ficheiro anexado a uma nota (foto, PDF…). Fica no Google Drive; até lá, só no telemóvel. */
data class Anexo(
    val data: String,
    val nota: String,      // chave da nota (fica na descrição do evento do calendário)
    val titulo: String,
    val nome: String,
    val tipo: String,
    val id: String = "",   // id no Drive ("" = ainda não foi enviado)
    val url: String = "",
    val texto: String = "",
    val classe: String = "",
    val caminho: String = "" // cópia no telemóvel
) {
    val eImagem get() = tipo.startsWith("image/")
    val ePdf get() = tipo == "application/pdf"

    companion object {
        fun from(o: JSONObject) = Anexo(
            o.optString("data"), o.optString("nota"), o.optString("titulo"), o.optString("nome"),
            o.optString("tipo"), o.optString("id"), o.optString("url"), o.optString("texto"), o.optString("classe")
        )
    }
}

object Anexos {

    private fun pasta(ctx: Context) = File(ctx.filesDir, "anexos").apply { mkdirs() }

    private fun nomeDe(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "anexo"
    }

    /**
     * Copia o ficheiro escolhido para dentro da app. As fotos são reduzidas (lado maior até 2000 px)
     * para irem depressa para o Drive. Devolve (caminho, nome, tipo).
     */
    fun copiar(ctx: Context, uri: Uri, nomeDado: String? = null): Triple<String, String, String> {
        val tipo = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
        var nome = nomeDado ?: nomeDe(ctx, uri)
        if (tipo.startsWith("image/")) {
            val bmp = lerImagem(ctx, uri)
            if (bmp != null) {
                val f = File(pasta(ctx), UUID.randomUUID().toString() + ".jpg")
                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                if (!nome.lowercase().endsWith(".jpg") && !nome.lowercase().endsWith(".jpeg")) nome = nome.substringBeforeLast('.') + ".jpg"
                return Triple(f.absolutePath, nome, "image/jpeg")
            }
        }
        val ext = nome.substringAfterLast('.', "").let { if (it.isBlank()) "" else ".$it" }
        val f = File(pasta(ctx), UUID.randomUUID().toString() + ext)
        ctx.contentResolver.openInputStream(uri)?.use { i -> FileOutputStream(f).use { o -> i.copyTo(o) } }
            ?: throw Exception("Não consegui abrir o ficheiro.")
        return Triple(f.absolutePath, nome, tipo)
    }

    private fun lerImagem(ctx: Context, uri: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
                val maior = maxOf(info.size.width, info.size.height)
                if (maior > 2000) {
                    val f = 2000f / maior
                    dec.setTargetSize((info.size.width * f).toInt(), (info.size.height * f).toInt())
                }
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var amostra = 1
            while (maxOf(o.outWidth, o.outHeight) / amostra > 2000) amostra *= 2
            ctx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = amostra })
            }
        }
    } catch (e: Exception) { null }

    /* ---------- ler o texto ---------- */

    private suspend fun ocr(bmp: Bitmap): String = suspendCancellableCoroutine { cont ->
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            .process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { cont.resume(it.text) }
            .addOnFailureListener { cont.resume("") }
    }

    /** Lê o texto de uma foto ou de um PDF, no próprio telemóvel. */
    suspend fun lerTexto(ctx: Context, caminho: String, tipo: String): String {
        val f = File(caminho)
        return try {
            when {
                tipo.startsWith("image/") -> BitmapFactory.decodeFile(caminho)?.let { ocr(it) } ?: ""
                tipo == "application/pdf" -> {
                    // 1.º o texto que o PDF já traz; se não trouxer (PDF digitalizado), lê as primeiras páginas como imagem.
                    PDFBoxResourceLoader.init(ctx.applicationContext)
                    val txt = try { PDDocument.load(f).use { PDFTextStripper().apply { endPage = 5 }.getText(it) } } catch (e: Exception) { "" }
                    if (txt.isNotBlank()) txt else {
                        val sb = StringBuilder()
                        PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
                            for (i in 0 until minOf(3, r.pageCount)) r.openPage(i).use { p ->
                                val bmp = Bitmap.createBitmap(p.width * 2, p.height * 2, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                sb.append(ocr(bmp)).append('\n')
                            }
                        }
                        sb.toString()
                    }
                }
                tipo.startsWith("text/") -> f.readText().take(20000)
                else -> ""
            }.trim()
        } catch (e: Exception) { "" }
    }

    /* ---------- classificar ---------- */

    fun semAcentos(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    /** Classificação simples a partir do texto lido: tipo de documento, loja, total, data e NIF. */
    fun classificar(texto: String, nome: String): String {
        val t = semAcentos(texto)
        val partes = mutableListOf<String>()
        when {
            "garantia" in t -> partes.add("Garantia")
            Regex("fatura|factura|fatura-recibo|fatura simplificada").containsMatchIn(t) -> partes.add("Fatura")
            "recibo" in t -> partes.add("Recibo")
            "talao" in t || "talão" in texto.lowercase() -> partes.add("Talão")
            Regex("orcamento|orçamento").containsMatchIn(t) -> partes.add("Orçamento")
            "contrato" in t -> partes.add("Contrato")
            texto.isBlank() -> partes.add(if (nome.lowercase().endsWith(".pdf")) "Documento" else "Fotografia")
            else -> partes.add("Documento")
        }
        // Loja: a primeira linha com letras (normalmente o cabeçalho).
        texto.lines().map { it.trim() }.firstOrNull { l -> l.length in 3..40 && l.count { it.isLetter() } >= 3 }
            ?.let { partes.add(it) }
        Regex("total[^0-9\\n]{0,20}(\\d{1,6}[.,]\\d{2})").findAll(t).lastOrNull()?.groupValues?.get(1)
            ?.let { partes.add("Total ${it.replace('.', ',')} €") }
        Regex("\\b(\\d{2}[/.-]\\d{2}[/.-]\\d{4}|\\d{4}-\\d{2}-\\d{2})\\b").find(texto)?.value?.let { partes.add(it) }
        Regex("nif[^0-9]{0,10}(\\d{9})").find(t)?.groupValues?.get(1)?.let { partes.add("NIF $it") }
        return partes.joinToString(" · ")
    }

    /** O conteúdo do ficheiro em base64, para enviar ao script. */
    fun base64(caminho: String): String =
        android.util.Base64.encodeToString(File(caminho).readBytes(), android.util.Base64.NO_WRAP)

    fun novaChave(): String = UUID.randomUUID().toString().replace("-", "").take(10)
}
