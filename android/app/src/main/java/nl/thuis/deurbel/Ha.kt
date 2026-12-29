package nl.thuis.deurbel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

open class HaFout(m: String) : Exception(m)

/** Home Assistant heeft de opdracht ontvangen en afgewezen. */
class HaWeigering(m: String) : HaFout(m)

/** Home Assistant wekt deze telefoon en bedient het slot. Beeld en geluid lopen er niet langs. */
class Ha(private val o: Opslag) {
    companion object {
        val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()

        // Home Assistant staat een terugkeeradres toe op dezelfde host als de client_id: zijn eigen adres.
        fun clientId(url: String) = "$url/"
        fun terug(url: String) = "$url/?deurbel_app=1"
        fun inlogUrl(url: String) = "$url/auth/authorize?response_type=code&client_id=" +
            URLEncoder.encode(clientId(url), "UTF-8") + "&redirect_uri=" + URLEncoder.encode(terug(url), "UTF-8")
    }

    private var ws: WebSocket? = null
    private var pas = ""
    @Volatile var leeft = false
        private set
    private val nr = AtomicInteger()
    /** Krijgt de toestand per apparaat zodra die verandert. */
    var bijStaat: ((String, String) -> Unit)? = null
    var bijWeg: (() -> Unit)? = null
    private val wacht = ConcurrentHashMap<Int, CompletableDeferred<Any?>>()

    private suspend fun token(vararg v: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val f = FormBody.Builder().add("client_id", clientId(o.url)).apply { v.forEach { add(it.first, it.second) } }.build()
        http.newCall(Request.Builder().url("${o.url}/auth/token").post(f).build()).execute().use {
            if (it.code == 400 || it.code == 403) throw HaFout("Je bent uitgelogd. Log opnieuw in bij Instellingen, Home Assistant.")
            if (!it.isSuccessful) throw HaFout("Home Assistant gaf fout ${it.code}.")
            JSONObject(it.body!!.string())
        }
    }

    suspend fun wisselCode(code: String) {
        o.verversToken = token("grant_type" to "authorization_code", "code" to code).getString("refresh_token")
    }

    private suspend fun toegang(): String {
        val r = o.verversToken ?: throw HaFout("Je bent nog niet ingelogd.")
        return token("grant_type" to "refresh_token", "refresh_token" to r).getString("access_token")
    }

    suspend fun verbind() {
        val t = toegang().also { pas = it }
        val klaar = CompletableDeferred<Unit>()
        ws = http.newWebSocket(Request.Builder().url("${o.url}/api/websocket").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = JSONObject(text)
                when (m.getString("type")) {
                    "auth_required" -> webSocket.send(JSONObject().put("type", "auth").put("access_token", t).toString())
                    "auth_ok" -> { leeft = true; klaar.complete(Unit) }
                    "auth_invalid" -> klaar.completeExceptionally(HaFout("Home Assistant weigert de inlog."))
                    "event" -> m.optJSONObject("event")?.let { e ->
                        e.optJSONObject("a")?.let { a -> a.keys().forEach { k -> bijStaat?.invoke(k, a.getJSONObject(k).optString("s")) } }
                        e.optJSONObject("c")?.let { a -> a.keys().forEach { k -> a.getJSONObject(k).optJSONObject("+")?.optString("s")?.takeIf { it.isNotEmpty() }?.let { bijStaat?.invoke(k, it) } } }
                        e.optJSONArray("r")?.let { r -> repeat(r.length()) { i -> bijStaat?.invoke(r.getString(i), "unavailable") } }
                    }
                    "result" -> wacht.remove(m.getInt("id"))?.let {
                        if (m.optBoolean("success")) it.complete(m.opt("result"))
                        else it.completeExceptionally(HaWeigering(m.optJSONObject("error")?.optString("message") ?: "Onbekende fout"))
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = weg(t.message)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = weg(reason)

            private fun weg(waarom: String?) {
                leeft = false
                val f = HaFout("Geen verbinding met Home Assistant" + if (waarom.isNullOrBlank()) "." else ": $waarom")
                klaar.completeExceptionally(f)
                wacht.values.forEach { it.completeExceptionally(f) }
                wacht.clear()
                bijWeg?.invoke()
            }
        })
        opTijd { klaar.await() }
    }

    private suspend fun <T : Any> opTijd(blok: suspend () -> T?): T? {
        var klaar = false
        val r = withTimeoutOrNull(10_000) { blok().also { klaar = true } }
        if (!klaar) throw HaFout("Home Assistant antwoordt niet op tijd.")
        return r
    }

    private fun stuur(m: JSONObject, id: Int) {
        if (ws?.send(m.put("id", id).toString()) != true) throw HaFout("Geen verbinding met Home Assistant.")
    }

    suspend fun vraag(type: String, vararg v: Pair<String, Any?>): Any? {
        val id = nr.incrementAndGet()
        val d = CompletableDeferred<Any?>().also { wacht[id] = it }
        stuur(JSONObject().put("type", type).apply { v.forEach { put(it.first, it.second) } }, id)
        return opTijd { d.await() }
    }

    /** De toestand van één apparaat, zoals "open" of "locked". */
    suspend fun staat(entiteit: String): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("${o.url}/api/states/$entiteit").header("Authorization", "Bearer $pas").build()).execute().use {
            if (!it.isSuccessful) throw HaFout("Home Assistant gaf fout ${it.code}.")
            JSONObject(it.body!!.string()).getString("state")
        }
    }

    fun sluit() {
        leeft = false
        ws?.close(1000, null)
        ws = null
    }

    suspend fun lijst(type: String): List<JSONObject> = (vraag(type) as JSONArray).let { a -> List(a.length()) { a.getJSONObject(it) } }

    /** Start een dienst zonder op het einde te wachten. */
    fun dienstLos(domein: String, dienst: String, data: JSONObject, entiteit: String) = stuur(
        JSONObject().put("type", "call_service").put("domain", domein).put("service", dienst).put("service_data", data)
            .put("target", JSONObject().put("entity_id", entiteit)), nr.incrementAndGet()
    )

    /** Haalt een automation weer weg. Bestaat hij al niet meer, dan is het ook goed. */
    suspend fun wisAutomation(id: String) {
        val t = toegang()
        withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url("${o.url}/api/config/automation/config/$id").header("Authorization", "Bearer $t").delete().build()).execute().use {
                if (it.code == 401 || it.code == 403) throw HaFout("Verwijderen kan alleen met een beheerder van Home Assistant.")
                if (!it.isSuccessful && it.code !in listOf(400, 404)) throw HaFout("De oproep verwijderen lukte niet (fout ${it.code}).")
            }
        }
    }

    /** Maakt of vervangt een automation (alleen voor beheerders van Home Assistant). */
    suspend fun zetAutomation(id: String, a: JSONObject) {
        val t = toegang()
        withContext(Dispatchers.IO) {
            http.newCall(
                Request.Builder().url("${o.url}/api/config/automation/config/$id").header("Authorization", "Bearer $t")
                    .post(a.toString().toRequestBody("application/json".toMediaType())).build()
            ).execute().use {
                if (it.code == 401 || it.code == 403) throw HaFout("Koppelen kan alleen met een beheerder van Home Assistant.")
                if (!it.isSuccessful) throw HaFout("De oproep instellen lukte niet (fout ${it.code}).")
            }
        }
    }
}
