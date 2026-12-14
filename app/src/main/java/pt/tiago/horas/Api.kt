package pt.tiago.horas

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

open class ApiException(msg: String) : Exception(msg)

/** Não houve ligação (sem internet ou sem resposta do Google): a alteração pode ficar à espera. */
class SemRedeException(msg: String) : ApiException(msg)

/** Fala com o script da folha (Google Apps Script) por HTTPS. */
class Api(private val url: String, private val key: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun call(action: String, params: JSONObject = JSONObject()): JSONObject =
        withContext(Dispatchers.IO) {
            params.put("action", action)
            params.put("key", key)
            val body = params.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder().url(url).post(body).build()
            val text = try {
                client.newCall(req).execute().use { resp ->
                    val t = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) throw ApiException("O servidor respondeu ${resp.code}.")
                    t
                }
            } catch (e: ApiException) {
                throw e
            } catch (e: Exception) {
                throw SemRedeException("Sem ligação à internet ou ao Google (${e.javaClass.simpleName}).")
            }
            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                throw ApiException(
                    "Resposta inesperada do Google. Confirma o URL e se a implementação está para \"Qualquer pessoa\"."
                )
            }
            if (!json.optBoolean("ok")) throw ApiException(json.optString("error", "Erro desconhecido."))
            json
        }
}
