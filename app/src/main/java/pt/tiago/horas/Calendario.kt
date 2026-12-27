package pt.tiago.horas

import android.Manifest
import android.accounts.Account
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CalendarContract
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
    val apagarDepois: Boolean = false,
    /** Calendário só de leitura (feriados, aniversários, partilhados): a app mostra mas não muda. */
    val soLer: Boolean = false,
    /** Nome do calendário, quando não é aquele onde a app guarda as notas. */
    val calendario: String = ""
)

/** Um calendário Google que existe no telemóvel. */
data class CalGoogle(
    val id: Long,
    val nome: String,
    val conta: String,
    val podeEscrever: Boolean
)

/**
 * As notas da app vivem no Google Calendar (através do calendário do telemóvel, que sincroniza com o Google).
 * Mostram-se as notas criadas pela app (levam a marca na descrição) e também os eventos
 * criados diretamente no Google Calendar, nos calendários escolhidos: passam nos dois sentidos.
 * As notas novas vão para um só calendário (o de destino), que também se pode escolher.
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
        val escolhido = prefs(ctx).getLong("calDestino", 0L)
        if (escolhido > 0 && todos(ctx).any { it.id == escolhido && it.podeEscrever }) return escolhido
        return calendarioOmissao(ctx)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    /** Todos os calendários das contas Google deste telemóvel. */
    fun todos(ctx: Context): List<CalGoogle> {
        if (!temPermissao(ctx)) return emptyList()
        val out = mutableListOf<CalGoogle>()
        ctx.contentResolver.query(Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.CALENDAR_ACCESS_LEVEL),
            "${Calendars.ACCOUNT_TYPE} = ?", arrayOf("com.google"), null)?.use { c ->
            while (c.moveToNext()) {
                val conta = c.getString(2) ?: ""
                out.add(CalGoogle(c.getLong(0), (c.getString(1) ?: "").ifBlank { conta }, conta,
                    c.getInt(3) >= Calendars.CAL_ACCESS_CONTRIBUTOR))
            }
        }
        return out.sortedWith(compareBy({ it.conta }, { !it.podeEscrever }, { it.nome.lowercase() }))
    }

    /** Calendários de onde a app traz as notas. Por omissão: todos os da conta principal que não sejam só de leitura. */
    fun escolhidos(ctx: Context): Set<Long> {
        val existem = todos(ctx)
        val guardados = prefs(ctx).getStringSet("calLer", null)?.mapNotNull { it.toLongOrNull() }?.toSet()
            ?.filter { id -> existem.any { it.id == id } }?.toSet().orEmpty()
        val destino = calendarioId(ctx)
        // O calendário onde a app guarda as notas entra sempre: senão as notas da app desapareciam.
        if (guardados.isNotEmpty()) return guardados + setOfNotNull(destino)
        val conta = existem.firstOrNull { it.id == destino }?.conta
        return existem.filter { it.podeEscrever && it.conta == conta }.map { it.id }.toSet() + setOfNotNull(destino)
    }

    fun escolher(ctx: Context, ler: Set<Long>, destino: Long?) {
        prefs(ctx).edit().putStringSet("calLer", ler.map { it.toString() }.toSet())
            .apply { if (destino != null) putLong("calDestino", destino) }.apply()
    }

    /** Pede ao telemóvel para sincronizar já com o Google os calendários escolhidos (nos dois sentidos). */
    fun sincronizar(ctx: Context) {
        val ids = escolhidos(ctx)
        val cals = todos(ctx).filter { it.id in ids }
        cals.forEach { k ->
            // Um calendário com a sincronização desligada não recebe nem envia nada.
            try {
                ctx.contentResolver.update(ContentUris.withAppendedId(Calendars.CONTENT_URI, k.id),
                    ContentValues().apply { put(Calendars.SYNC_EVENTS, 1) }, null, null)
            } catch (_: Exception) {}
        }
        cals.map { it.conta }.distinct().forEach { conta ->
            try {
                ContentResolver.requestSync(Account(conta, "com.google"), CalendarContract.AUTHORITY, Bundle().apply {
                    putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                    putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
                })
            } catch (_: Exception) {}
        }
    }

    private fun calendarioOmissao(ctx: Context): Long? {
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
        val ids = escolhidos(ctx)
        if (ids.isEmpty()) return emptyList()
        val destino = calendarioId(ctx)
        val porId = todos(ctx).associateBy { it.id }
        val ini = msDia(de.minusDays(1))
        val fim = msDia(ate.plusDays(2))
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, ini); ContentUris.appendId(it, fim)
        }.build()
        val proj = arrayOf(Instances.EVENT_ID, Instances.TITLE, Instances.DESCRIPTION, Instances.BEGIN,
            Instances.ALL_DAY, Instances.RRULE, Instances.RDATE, Instances.ORIGINAL_ID, Instances.CALENDAR_ID)
        val base = "${Instances.CALENDAR_ID} IN (${ids.joinToString(",")})"
        val cursor = try {
            ctx.contentResolver.query(uri, proj, "$base AND ${Events.DELETED} = 0", null, "${Instances.BEGIN} ASC")
        } catch (_: Exception) {
            ctx.contentResolver.query(uri, proj, base, null, "${Instances.BEGIN} ASC")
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
                val k = porId[c.getLong(8)]
                out.add(NotaCal(id, data, texto, hora, emptyList(), chave, daApp, repete, apagarDepois,
                    soLer = k?.podeEscrever == false, calendario = if (k != null && k.id != destino) k.nome else ""))
            }
        }
        val av = avisos(ctx, out.map { it.id }.distinct())
        return out.map { n -> av[n.id]?.let { n.copy(avisos = it.distinct().sorted()) } ?: n }
    }

    /** Os avisos de muitos eventos de uma vez (um a um seria lento com anos de calendário). */
    private fun avisos(ctx: Context, eventos: List<Long>): Map<Long, List<Int>> {
        val out = HashMap<Long, MutableList<Int>>()
        eventos.chunked(400).forEach { parte ->
            ctx.contentResolver.query(Reminders.CONTENT_URI, arrayOf(Reminders.EVENT_ID, Reminders.MINUTES),
                "${Reminders.EVENT_ID} IN (${parte.joinToString(",")})", null, null)?.use { c ->
                while (c.moveToNext()) out.getOrPut(c.getLong(0)) { mutableListOf() }.add(c.getInt(1))
            }
        }
        return out
    }

    /** Cria ou altera a nota no calendário. Devolve o id do evento. */
    fun guardar(ctx: Context, n: NotaCal): Long {
        val cal = calendarioId(ctx) ?: throw Exception(if (COLEGAS) "Não encontrei nenhuma conta Google com calendário neste telemóvel." else "Não encontrei o calendário $CONTA neste telemóvel.")
        // Eventos já existentes (ex.: criados no Google Calendar) mantêm a duração que tinham.
        var duracao = 30 * 60_000L
        var diasInteiros = 1L
        if (n.id > 0) ctx.contentResolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, n.id),
            arrayOf(Events.DTSTART, Events.DTEND, Events.ALL_DAY), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(1)) {
                val d = c.getLong(1) - c.getLong(0)
                if (c.getInt(2) == 0) { if (d > 0) duracao = d }
                else diasInteiros = (d / 86_400_000L).coerceAtLeast(1)
            }
        }
        val linhas = n.texto.trim().lines()
        val titulo = linhas.first().ifBlank { "Nota" }
        val resto = linhas.drop(1).joinToString("\n").trim()
        val v = ContentValues().apply {
            // Um evento que já existe fica no calendário onde está.
            if (n.id <= 0) put(Events.CALENDAR_ID, cal)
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
                put(Events.DTEND, msDia(n.data.plusDays(diasInteiros)))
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
        velhos.filter { it.apagarDepois && !it.repete && !it.soLer && it.data.isBefore(hoje) }.map { it.id }.distinct().forEach { id ->
            try { apagar(ctx, id); n++ } catch (_: Exception) {}
        }
        return n
    }
}
