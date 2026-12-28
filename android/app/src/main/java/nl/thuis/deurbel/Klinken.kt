package nl.thuis.deurbel

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Een extra beeldbron naast de deurbel. Alleen beeld: geluid en praten lopen altijd via de deurbel. */
data class Bron(val id: String, val naam: String, val host: String, val poort: Int, val pad: String, val gebruiker: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("naam", naam).put("host", host).put("poort", poort).put("pad", pad).put("gebruiker", gebruiker)

    companion object {
        /** Dit is de deurbel zelf in lijsten met bronnen. */
        const val DEURBEL = ""
        const val MEEST = 3

        fun uit(j: JSONObject) = Bron(j.getString("id"), j.getString("naam"), j.getString("host"), j.getInt("poort"), j.getString("pad"), j.optString("gebruiker"))
    }
}

/** Van deze merken weten we waar het beeld staat; dan is alleen het IP-adres nodig. Steeds het kleine beeld, dat start snel. */
enum class Merk(val naam: String, val pad: String) {
    REOLINK("Reolink", "h264Preview_01_sub"),
    DAHUA("Dahua", "cam/realmonitor?channel=1&subtype=1"),
    HIKVISION("Hikvision", "Streaming/Channels/102"),
    TAPO("Tapo", "stream2"),
    ANDER("Ander merk", "");

    /** Geeft de bron en het wachtwoord, of null als het adres niet klopt. Bij een ander merk mag de inlog ook in het adres staan. */
    fun bron(id: String, naam: String, adres: String, gebruiker: String, wachtwoord: String): Pair<Bron, String>? {
        val a = adres.trim()
        if (this != ANDER) {
            val h = a.substringAfter("://").trimEnd('/')
            return if (NAAM.matches(h)) Bron(id, naam, h, 554, pad, gebruiker) to wachtwoord else null
        }
        val u = runCatching { URI(a) }.getOrNull() ?: return null
        if (u.scheme != "rtsp" || u.host == null) return null
        val wie = u.userInfo
        return Bron(id, naam, u.host, if (u.port > 0) u.port else 554, u.rawPath.orEmpty().removePrefix("/") + (u.rawQuery?.let { "?$it" } ?: ""),
            gebruiker.ifEmpty { wie?.substringBefore(":") ?: "" }) to wachtwoord.ifEmpty { wie?.substringAfter(":", "") ?: "" }
    }

    private companion object { val NAAM = Regex("[A-Za-z0-9.-]+") }
}

/** De klinken op deze telefoon: elke klink is één deur met zijn eigen deurbel, slot en beeldbronnen. De eerste heeft een leeg kenmerk. */
object Klinken {
    private fun p(ctx: Context) = ctx.getSharedPreferences("deurbel", Context.MODE_PRIVATE)

    fun lijst(ctx: Context): List<String> = p(ctx).getString("klinken", null)?.let { JSONArray(it) }?.let { a -> List(a.length()) { a.getString(it) } } ?: listOf("")

    fun gekozen(ctx: Context): String = lijst(ctx).let { l -> p(ctx).getString("gekozen", "").takeIf { it in l } ?: l.first() }
    fun kies(ctx: Context, id: String) = p(ctx).edit().putString("gekozen", id).apply()

    fun nieuwId(ctx: Context): String = generateSequence(2) { it + 1 }.map { "k$it" }.first { it !in lijst(ctx) }

    fun voegToe(ctx: Context, id: String) { val l = lijst(ctx); if (id !in l) bewaar(ctx, l + id) }

    /** Haalt een klink weg met alles wat erbij hoort. De laatste blijft altijd staan. */
    fun wis(ctx: Context, id: String) {
        val l = lijst(ctx)
        if (id in l) { if (l.size < 2) return; bewaar(ctx, l - id) }
        Opslag(ctx, id).wis()
    }

    private fun bewaar(ctx: Context, l: List<String>) = p(ctx).edit().putString("klinken", JSONArray(l).toString()).apply()
}
