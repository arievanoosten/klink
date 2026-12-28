package nl.thuis.deurbel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Instellingen van één klink ([id]), en wat voor alle klinken op deze telefoon geldt. Inloggegevens staan versleuteld met een sleutel uit de Android Keystore. */
open class Opslag(ctx: Context, val id: String = Klinken.gekozen(ctx)) {
    private val p = ctx.getSharedPreferences("deurbel", Context.MODE_PRIVATE)

    private val voor = if (id.isEmpty()) "" else "$id."

    var url: String by Tekst("url", samen = true)
    /** Adres (IP of naam) en inlog van de deurbel zelf. */
    var deurbel: String by Tekst("deurbel")
    var gebruiker: String by Tekst("gebruiker", "admin")
    var vingerafdruk: String by Tekst("vingerafdruk")
    var naam: String by Tekst("naam", "Voordeur")
    var knop: String by Tekst("knop")
    var toestel: String by Tekst("toestel", samen = true)
    /** Het slot in Home Assistant, of leeg als er geen is gekozen. */
    var slot: String by Tekst("slot")
    var slotNaam: String by Tekst("slotNaam")
    /** Een deurcontact in Home Assistant, of leeg. */
    var contact: String by Tekst("contact")
    var contactNaam: String by Tekst("contactNaam")

    /** Hoe hard de bezoeker jou moet horen. Klink zet de deurbel hierop zodra je gaat praten. */
    var stemVolume: Int
        get() = p.getInt(voor + "stemVolume", 80)
        set(v) = p.edit().putInt(voor + "stemVolume", v).apply()

    /** Openen met een code in plaats van met de klink. */
    var metCode: Boolean
        get() = p.getBoolean(voor + "metCode", false)
        set(v) = p.edit().putBoolean(voor + "metCode", v).apply()

    /** Laatste keer dat er werd aangebeld. De foto blijft op deze telefoon. */
    var gebeld: Long
        get() = p.getLong(voor + "gebeld", 0)
        set(v) = p.edit().putLong(voor + "gebeld", v).apply()
    var gebeldOpgenomen: Boolean
        get() = p.getBoolean(voor + "gebeldOpgenomen", false)
        set(v) = p.edit().putBoolean(voor + "gebeldOpgenomen", v).apply()
    val foto = java.io.File(ctx.filesDir, if (id.isEmpty()) "laatste.jpg" else "laatste-$id.jpg")

    var klaar: Boolean
        get() = p.getBoolean(voor + "klaar", false)
        set(v) = p.edit().putBoolean(voor + "klaar", v).apply()

    /** Geheim dat Home Assistant meestuurt, zodat andere apps geen oproep kunnen namaken. */
    val sleutel: String
        get() = p.getString("sleutel", null) ?: ("k" + ByteArray(16).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }).also { p.edit().putString("sleutel", it).apply() }

    open var verversToken: String? by Geheim("token")
    var wachtwoord: String? by Geheim(voor + "wachtwoord")

    /** Extra beelden bij deze deur, naast de deurbel zelf. */
    val bronnen: List<Bron> get() = p.getString(voor + "bronnen", null)?.let { JSONArray(it) }?.let { a -> List(a.length()) { Bron.uit(a.getJSONObject(it)) } } ?: emptyList()
    private fun zetBronnen(l: List<Bron>) = p.edit().putString(voor + "bronnen", JSONArray(l.map { it.json() }).toString()).apply()
    fun bronWachtwoord(b: Bron): String = p.getString(voor + "bron." + b.id, null)?.let { runCatching { ontsleutel(it) }.getOrNull() } ?: ""
    fun voegBronToe(b: Bron, wachtwoord: String) {
        p.edit().putString(voor + "bron." + b.id, versleutel(wachtwoord)).apply()
        zetBronnen(bronnen + b)
    }
    fun wisBron(b: Bron) { zetBronnen(bronnen - b); p.edit().remove(voor + "bron." + b.id).apply(); if (startBeeld == b.id) startBeeld = Bron.DEURBEL }

    /** Welk beeld groot in de deur op het startscherm staat. */
    var startBeeld: String by Tekst("startBeeld")

    /** Alleen wat bij deze klink hoort; het adres van Home Assistant en deze telefoon blijven. */
    internal fun wis() {
        val e = p.edit()
        p.all.keys.filter { if (id.isEmpty()) it !in SAMEN && !Regex("k\\d+\\..*").matches(it) else it.startsWith(voor) }.forEach { e.remove(it) }
        e.apply(); foto.delete()
    }

    private companion object { val SAMEN = setOf("url", "toestel", "token", "sleutel", "klinken", "gekozen") }

    private inner class Geheim(val k: String) {
        operator fun getValue(o: Any?, x: Any?): String? = p.getString(k, null)?.let { runCatching { ontsleutel(it) }.getOrNull() }
        operator fun setValue(o: Any?, x: Any?, v: String?) = p.edit().apply { if (v == null) remove(k) else putString(k, versleutel(v)) }.apply()
    }

    private fun aes(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("ha", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder("ha", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
        }.generateKey()
    }

    private fun versleutel(t: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes()) }
        return Base64.encodeToString(c.iv + c.doFinal(t.toByteArray()), Base64.NO_WRAP)
    }

    private fun ontsleutel(t: String): String {
        val b = Base64.decode(t, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    private inner class Tekst(k: String, val std: String = "", samen: Boolean = false) {
        private val k = if (samen) k else voor + k
        operator fun getValue(o: Any?, x: Any?): String = p.getString(k, std) ?: std
        operator fun setValue(o: Any?, x: Any?, v: String) = p.edit().putString(k, v).apply()
    }
}
