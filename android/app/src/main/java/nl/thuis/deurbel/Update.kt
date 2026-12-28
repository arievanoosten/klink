package nl.thuis.deurbel

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Een uitgave op GitHub. [sha] is de controlesom die GitHub opgeeft, of leeg. */
data class Uitgave(val versie: String, val url: String, val grootte: Long, val sha: String)

/**
 * Zoekt nieuwe versies bij de uitgaven op GitHub en laat Android ze installeren. Er wordt niets over de gebruiker verstuurd.
 * Android weigert zelf elke update die niet met dezelfde sleutel is ondertekend als de geïnstalleerde app.
 */
object Update {
    const val PROJECT = "arievanoosten/klink"
    private val vorm = Regex("""\d{4}\.\d{2}\.\d{2}-\d{4}""")

    /** Uitkomst van de installatie, als die niet lukte. */
    var melding by mutableStateOf<String?>(null)

    fun versie(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""

    /** De nieuwste uitgave met een APK die nieuwer is dan [huidig]. Versies als 2026.12.28-1907 staan als tekst al op volgorde. */
    fun kies(json: String, huidig: String): Uitgave? {
        val a = JSONArray(json)
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.optBoolean("draft") }.mapNotNull { r ->
            val v = r.getString("tag_name").removePrefix("v")
            val b = r.getJSONArray("assets")
            val apk = (0 until b.length()).map { b.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") }
            if (apk == null || !vorm.matches(v)) null
            else Uitgave(v, apk.getString("browser_download_url"), apk.getLong("size"), apk.optString("digest").substringAfter("sha256:", ""))
        }.maxByOrNull { it.versie }?.takeIf { it.versie > huidig }
    }

    suspend fun zoek(ctx: Context): Uitgave? = withContext(Dispatchers.IO) {
        try {
            Ha.http.newCall(Request.Builder().url("https://api.github.com/repos/$PROJECT/releases?per_page=20").header("Accept", "application/vnd.github+json").build())
                .execute().use {
                    if (it.code == 403 || it.code == 429) throw HaFout("GitHub laat even geen nieuwe vragen toe. Probeer het over een uur opnieuw.")
                    if (!it.isSuccessful) throw HaFout("GitHub gaf fout ${it.code} bij het zoeken naar een update.")
                    kies(it.body!!.string(), versie(ctx))
                }
        } catch (e: IOException) { throw HaFout("GitHub is niet bereikbaar. Heeft je telefoon internet?") }
    }

    /** Haalt de APK op, controleert hem en opent het installatievenster van Android. */
    suspend fun installeer(ctx: Context, u: Uitgave, voortgang: (Int) -> Unit) = withContext(Dispatchers.IO) {
        melding = null
        val f = File(ctx.cacheDir, "update.apk")
        try {
            val som = MessageDigest.getInstance("SHA-256")
            var n = 0L
            try {
                Ha.http.newCall(Request.Builder().url(u.url).build()).execute().use { r ->
                    if (!r.isSuccessful) throw HaFout("De update ophalen lukte niet (fout ${r.code}).")
                    f.outputStream().use { uit ->
                        val buf = ByteArray(64 * 1024); val ein = r.body!!.byteStream()
                        while (true) {
                            val x = ein.read(buf); if (x < 0) break
                            uit.write(buf, 0, x); som.update(buf, 0, x); n += x
                            if (u.grootte > 0) voortgang((n * 100 / u.grootte).toInt().coerceAtMost(100))
                        }
                    }
                }
            } catch (e: IOException) { throw HaFout("Het ophalen van de update is afgebroken. Probeer het opnieuw.") }
            val sha = som.digest().joinToString("") { "%02x".format(it) }
            if (n != u.grootte || (u.sha.isNotEmpty() && sha != u.sha)) throw HaFout("De update is beschadigd binnengekomen. Probeer het opnieuw.")
            try {
                val pi = ctx.packageManager.packageInstaller
                val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(ctx.packageName); setSize(n)
                })
                pi.openSession(id).use { s ->
                    s.openWrite("klink", 0, n).use { uit -> f.inputStream().use { it.copyTo(uit) }; s.fsync(uit) }
                    // Android vult de uitkomst in dit bericht in, dus het moet aanpasbaar zijn. Het gaat alleen naar onze eigen ontvanger.
                    val vlag = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    s.commit(PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateOntvanger::class.java), vlag).intentSender)
                }
            } catch (e: IOException) { throw HaFout("Er is te weinig ruimte om de update te installeren.") }
        } finally { f.delete() }
    }
}

class UpdateOntvanger : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            PackageInstaller.STATUS_FAILURE_BLOCKED -> Update.melding = "Je telefoon blokkeert de installatie. Kijk bij Beveiliging in de Android-instellingen."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> Update.melding = "Deze update hoort niet bij de geïnstalleerde app. Installeer Klink opnieuw vanaf GitHub."
            PackageInstaller.STATUS_FAILURE_STORAGE -> Update.melding = "Er is te weinig ruimte om de update te installeren."
            else -> Update.melding = "De update installeren lukte niet."
        }
    }
}
