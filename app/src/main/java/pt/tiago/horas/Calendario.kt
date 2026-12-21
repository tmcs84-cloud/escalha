package pt.tiago.horas

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Uma nota do dia guardada como evento no Google Calendar.
 * hora = null → evento de dia inteiro, sem alarme.
 * avisos = minutos de antecedência (0 = na hora, 60 = 1 h antes, 1440 = 1 dia antes…).
 */
data class NotaCal(
    val id: Long = 0,
    val data: LocalDate,
    val texto: String,
    val hora: LocalTime? = null,
    val avisos: List<Int> = emptyList(),
    /** Chave fixa da nota (guardada na descrição do evento): liga a nota aos anexos no Drive. */
    val chave: String = "",
    /** false = evento criado diretamente no Google Calendar (não pela app). */
    val daApp: Boolean = true,
    /** Evento que se repete (aniversários, etc.): só se muda no Google Calendar. */
    val repete: Boolean = false,
    /** true = a app apaga sozinha o evento no dia seguinte (do telemóvel e do Google Calendar). */
    val apagarDepois: Boolean = false
)

/**
 * As notas da app vivem no Google Calendar (através do calendário do telemóvel, que sincroniza com o Google).
 * Mostram-se as notas criadas pela app (levam a marca na descrição) e também os eventos
 * criados diretamente no Google Calendar, no mesmo calendário: passam nos dois sentidos.
 */
object Calendario {
    const val CONTA = "tmcs84@gmail.com"
    const val MARCA = "[Controlo de Horas]"
    /** Marca na descrição: apagar sozinho depois de passar. */
    const val APAGAR = "[apagar-depois]"

    fun temPermissao(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** O calendário principal da conta (o que tem o próprio email como nome). */
    fun calendarioId(ctx: Context): Long? {
        if (COLEGAS) return calendarioPrincipal(ctx)
        val proj = arrayOf(Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.OWNER_ACCOUNT, Calendars.CALENDAR_DISPLAY_NAME, Calendars.CALENDAR_ACCESS_LEVEL)
        ctx.contentResolver.query(Calendars.CONTENT_URI, proj, "${Calendars.ACCOUNT_NAME} = ?", arrayOf(CONTA), null)?.use { c ->
            var outro: Long? = null
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val dono = c.getString(2) ?: ""
                val nome = c.getString(3) ?: ""
                val acesso = c.getInt(4)
                if (dono.equals(CONTA, true) || nome.equals(CONTA, true)) return id
                if (outro == null && acesso >= Calendars.CAL_ACCESS_OWNER) outro = id
            }
            return outro
        }
        return null
    }

    /** Versão dos colegas: o calendário principal da primeira conta Google do telemóvel. */
    private fun calendarioPrincipal(ctx: Context): Long? {
        val proj = arrayOf(Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.OWNER_ACCOUNT, Calendars.CALENDAR_ACCESS_LEVEL, Calendars.IS_PRIMARY)
        ctx.contentResolver.query(Calendars.CONTENT_URI, proj, "${Calendars.ACCOUNT_TYPE} = ?", arrayOf("com.google"), null)?.use { c ->
            var outro: Long? = null
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val conta = c.getString(1) ?: ""
                val dono = c.getString(2) ?: ""
                if (c.getInt(4) == 1 || (conta.isNotBlank() && dono.equals(conta, true))) return id
                if (outro == null && c.getInt(3) >= Calendars.CAL_ACCESS_OWNER) outro = id
            }
            return outro
        }
        return null
    }

    private fun msDia(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** Notas entre duas datas (inclusive): as da app e os eventos postos à mão no Google Calendar. */
    fun ler(ctx: Context, de: LocalDate, ate: LocalDate): List<NotaCal> {
        if (!temPermissao(ctx)) return emptyList()
        val cal = calendarioId(ctx) ?: return emptyList()
        val ini = msDia(de.minusDays(1))
        val fim = msDia(ate.plusDays(2))
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, ini); ContentUris.appendId(it, fim)
        }.build()
        val proj = arrayOf(Instances.EVENT_ID, Instances.TITLE, Instances.DESCRIPTION, Instances.BEGIN,
            Instances.ALL_DAY, Instances.RRULE, Instances.RDATE, Instances.ORIGINAL_ID)
        val base = "${Instances.CALENDAR_ID} = ?"
        val cursor = try {
            ctx.contentResolver.query(uri, proj, "$base AND ${Events.DELETED} = 0", arrayOf(cal.toString()), "${Instances.BEGIN} ASC")
        } catch (_: Exception) {
            ctx.contentResolver.query(uri, proj, base, arrayOf(cal.toString()), "${Instances.BEGIN} ASC")
        }
        val out = mutableListOf<NotaCal>()
        cursor?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val titulo = c.getString(1) ?: ""
                val desc = c.getString(2) ?: ""
                val daApp = desc.contains(MARCA)
                val chave = Regex("""\[nota:([a-z0-9]+)]""").find(desc)?.groupValues?.get(1) ?: ""
                val apagarDepois = desc.contains(APAGAR)
                val resto = desc.replace(MARCA, "").replace(APAGAR, "").replace(Regex("""\[nota:[a-z0-9]+]"""), "").trim()
                val inicio = Instant.ofEpochMilli(c.getLong(3))
                val diaInteiro = c.getInt(4) == 1
                val repete = !c.getString(5).isNullOrBlank() || !c.getString(6).isNullOrBlank() || !c.isNull(7)
                val (data, hora) = if (diaInteiro) inicio.atZone(ZoneOffset.UTC).toLocalDate() to null
                else inicio.atZone(ZoneId.systemDefault()).let { it.toLocalDate() to it.toLocalTime().withSecond(0).withNano(0) }
                if (data.isBefore(de) || data.isAfter(ate)) continue
                val texto = (if (resto.isBlank()) titulo else "$titulo\n$resto").ifBlank { "(sem título)" }
                out.add(NotaCal(id, data, texto, hora, avisos(ctx, id), chave, daApp, repete, apagarDepois))
            }
        }
        return out
    }

    private fun avisos(ctx: Context, evento: Long): List<Int> {
        val out = mutableListOf<Int>()
        ctx.contentResolver.query(Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES),
            "${Reminders.EVENT_ID} = ?", arrayOf(evento.toString()), null)?.use { c ->
            while (c.moveToNext()) out.add(c.getInt(0))
        }
        return out.distinct().sorted()
    }

    /** Cria ou altera a nota no calendário. Devolve o id do evento. */
    fun guardar(ctx: Context, n: NotaCal): Long {
        val cal = calendarioId(ctx) ?: throw Exception(if (COLEGAS) "Não encontrei nenhuma conta Google com calendário neste telemóvel." else "Não encontrei o calendário $CONTA neste telemóvel.")
        // Eventos já existentes (ex.: criados no Google Calendar) mantêm a duração que tinham.
        var duracao = 30 * 60_000L
        if (n.id > 0) ctx.contentResolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, n.id),
            arrayOf(Events.DTSTART, Events.DTEND, Events.ALL_DAY), null, null, null)?.use { c ->
            if (c.moveToFirst() && c.getInt(2) == 0 && !c.isNull(1)) {
                val d = c.getLong(1) - c.getLong(0)
                if (d > 0) duracao = d
            }
        }
        val linhas = n.texto.trim().lines()
        val titulo = linhas.first().ifBlank { "Nota" }
        val resto = linhas.drop(1).joinToString("\n").trim()
        val v = ContentValues().apply {
            put(Events.CALENDAR_ID, cal)
            put(Events.TITLE, titulo)
            val chave = n.chave.ifBlank { Anexos.novaChave() }
            put(Events.DESCRIPTION, (if (resto.isNotBlank()) "$resto\n\n" else "") + MARCA + " [nota:$chave]" + if (n.apagarDepois) " $APAGAR" else "")
            if (n.hora != null) {
                val ms = n.data.atTime(n.hora).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                put(Events.DTSTART, ms)
                put(Events.DTEND, ms + duracao)
                put(Events.EVENT_TIMEZONE, ZoneId.systemDefault().id)
                put(Events.ALL_DAY, 0)
            } else {
                put(Events.DTSTART, msDia(n.data))
                put(Events.DTEND, msDia(n.data.plusDays(1)))
                put(Events.EVENT_TIMEZONE, "UTC")
                put(Events.ALL_DAY, 1)
            }
            put(Events.HAS_ALARM, if (n.hora != null && n.avisos.isNotEmpty()) 1 else 0)
        }
        val id = if (n.id > 0) {
            ctx.contentResolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, n.id), v, null, null)
            n.id
        } else {
            val uri = ctx.contentResolver.insert(Events.CONTENT_URI, v) ?: throw Exception("O calendário não aceitou a nota.")
            ContentUris.parseId(uri)
        }
        // Avisos: apaga os antigos e põe os escolhidos (só com hora marcada).
        ctx.contentResolver.delete(Reminders.CONTENT_URI, "${Reminders.EVENT_ID} = ?", arrayOf(id.toString()))
        if (n.hora != null) n.avisos.distinct().forEach { m ->
            ctx.contentResolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
                put(Reminders.EVENT_ID, id)
                put(Reminders.MINUTES, m)
                put(Reminders.METHOD, Reminders.METHOD_ALERT)
            })
        }
        return id
    }

    fun apagar(ctx: Context, id: Long) {
        ctx.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null)
    }

    /**
     * Apaga os eventos marcados com "Apagar sozinho no dia seguinte" cujo dia já passou
     * (ex.: evento no dia 1 às 16h → apagado a partir do dia 2). Sai do telemóvel e do Google Calendar.
     * Os eventos que se repetem nunca se apagam. Devolve quantos apagou.
     */
    fun limparPassados(ctx: Context): Int {
        if (!temPermissao(ctx)) return 0
        val hoje = LocalDate.now()
        val velhos = try { ler(ctx, hoje.minusDays(90), hoje.minusDays(1)) } catch (_: Exception) { return 0 }
        var n = 0
        velhos.filter { it.apagarDepois && !it.repete && it.data.isBefore(hoje) }.map { it.id }.distinct().forEach { id ->
            try { apagar(ctx, id); n++ } catch (_: Exception) {}
        }
        return n
    }
}
