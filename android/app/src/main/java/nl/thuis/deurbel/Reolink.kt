package nl.thuis.deurbel

import android.annotation.SuppressLint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

data class Volumes(val spreek: Int?, val bel: Int?)

/** Instellingen van de deurbel, rechtstreeks via zijn eigen webadres (https). */
class Reolink(private val o: Opslag, private val koppelen: Boolean = false) {
    private var token: String? = null
    private var gezien: String? = null

    /**
     * De deurbel heeft een zelfgemaakt certificaat, dat geen enkele instantie kan bevestigen. Bij het koppelen onthouden we de
     * vingerafdruk; daarna accepteren we alleen nog precies dat certificaat. Zo gaat het wachtwoord nooit naar een ander apparaat.
     */
    @SuppressLint("CustomX509TrustManager")
    private val vertrouw = object : X509TrustManager {
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = throw CertificateException()
        override fun checkServerTrusted(c: Array<out X509Certificate>, a: String?) {
            val v = MessageDigest.getInstance("SHA-256").digest(c[0].encoded).joinToString("") { "%02x".format(it) }
            if (!koppelen && v != o.vingerafdruk) throw CertificateException("ander certificaat")
            gezien = v
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    private val http = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(vertrouw), null) }.socketFactory, vertrouw)
        // De naam in het certificaat zegt niets bij een IP-adres; de vingerafdruk hierboven is de controle.
        .hostnameVerifier { h, _ -> h == o.deurbel }.build()

    private fun roep(cmd: String, param: JSONObject, actie: Int = 0): JSONObject {
        val t = token?.let { "&token=$it" } ?: ""
        val b = JSONArray().put(JSONObject().put("cmd", cmd).put("action", actie).put("param", param)).toString()
        val tekst = try {
            http.newCall(Request.Builder().url("https://${o.deurbel}/cgi-bin/api.cgi?cmd=$cmd$t").post(b.toRequestBody("application/json".toMediaType())).build())
                .execute().use { it.body!!.string() }
        } catch (e: javax.net.ssl.SSLException) {
            throw HaFout("De deurbel heeft een ander certificaat dan bij het koppelen. Koppel hem opnieuw als je hem hebt vervangen of bijgewerkt.")
        } catch (e: java.io.IOException) { throw HaFout("De deurbel is niet bereikbaar. Zet buitenshuis je VPN aan en controleer of je bij het netwerk van de deurbel kunt.") }
        val r = runCatching { JSONArray(tekst).getJSONObject(0) }.getOrNull() ?: throw HaFout("De deurbel geeft een onbekend antwoord.")
        if (r.optInt("code", -1) != 0) {
            if (cmd == "Login") throw HaFout("De deurbel weigert deze gebruikersnaam of dit wachtwoord.")
            throw HaFout("De deurbel weigert deze opdracht (${r.optJSONObject("error")?.optString("detail") ?: cmd}).")
        }
        return r.optJSONObject("value") ?: JSONObject()
    }

    private suspend fun <T> metInlog(doe: () -> T): T = withContext(Dispatchers.IO) {
        token = roep("Login", JSONObject().put("User", JSONObject().put("userName", o.gebruiker).put("password", o.wachtwoord ?: "")))
            .getJSONObject("Token").getString("name")
        try { doe() } finally { runCatching { roep("Logout", JSONObject()) }; token = null }
    }

    private fun lees(): Volumes = roep("GetAudioCfg", JSONObject().put("channel", 0)).optJSONObject("AudioCfg").let { a ->
        fun g(k: String) = if (a != null && a.has(k)) a.getInt(k) else null
        Volumes(g("talkAndReplyVolume"), g("visitorVolume"))
    }

    /** Deurbellen geven hun volumes via poort 9000; andere modellen soms alleen via hun webadres. */
    private suspend fun volume(eigen: (Baichuan) -> Volumes, web: () -> Volumes): Volumes = withContext(Dispatchers.IO) {
        var reden = "De deurbel geeft zijn volumes niet door."
        try {
            val v = Baichuan(o.deurbel, o.gebruiker, o.wachtwoord ?: "").use(eigen)
            if (v.spreek != null || v.bel != null) return@withContext v
        } catch (e: BaichuanWeigering) {
            reden = if (e.status == 401) "De deurbel weigert deze gebruikersnaam of dit wachtwoord voor de volumes." else "De deurbel weigert de volumes (${e.status})."
        } catch (e: java.io.IOException) { reden = "De volumes zijn niet te bereiken (poort 9000 van de deurbel: ${e.message ?: "geen verbinding"})." }
        val v = try { metInlog(web) } catch (e: HaFout) { throw HaFout("$reden ${e.message}") }
        if (v.spreek == null && v.bel == null) throw HaFout(reden)
        v
    }

    suspend fun volumes(): Volumes = volume({ it.volumes() }, { lees() })

    /** Past één volume aan en leest het terug, zodat het scherm laat zien wat de deurbel echt heeft. */
    suspend fun zet(spreek: Int? = null, bel: Int? = null): Volumes = volume({ it.zet(spreek, bel) }, {
        val a = JSONObject().put("channel", 0)
        spreek?.let { a.put("talkAndReplyVolume", it) }
        bel?.let { a.put("visitorVolume", it) }
        roep("SetAudioCfg", JSONObject().put("AudioCfg", a))
        lees()
    })

    /** Controleert adres en wachtwoord, onthoudt het certificaat en kijkt of terugpraten wordt aangeboden. */
    suspend fun koppel(): String {
        metInlog { }
        return withContext(Dispatchers.IO) {
            val r = Rtsp(o.deurbel, 554, "h264Preview_01_sub", o.gebruiker, o.wachtwoord ?: "")
            val s = try { r.verbind(); r.beschrijf(true) } catch (e: RtspFout) { throw HaFout(e.message!!) }
            catch (e: java.io.IOException) { throw HaFout("Inloggen lukt, maar het beeld niet. Zet in de Reolink-app RTSP aan bij de poortinstellingen.") } finally { r.sluit() }
            o.vingerafdruk = gezien ?: throw HaFout("Het certificaat van de deurbel is niet gelezen.")
            s.joinToString { (if (it.terug) "praten " else it.soort + " ") + it.codec }
        }
    }
}
