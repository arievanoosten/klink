package nl.thuis.deurbel

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** De deurbel antwoordt, maar weigert (bijvoorbeeld een verkeerd wachtwoord). */
class BaichuanWeigering(val status: Int) : IOException("status $status")

/**
 * Het eigen protocol van Reolink (poort 9000), alleen voor de volumes. Deurbellen geven die niet via hun webadres.
 * Het wachtwoord gaat nooit leesbaar over de lijn: alleen een hash met een eenmalige sleutel van de deurbel.
 */
class Baichuan(private val adres: String, private val gebruiker: String, private val wachtwoord: String, private val poort: Int = 9000) : AutoCloseable {
    private val s = Socket()
    private var teller = 0
    private var sleutel: ByteArray? = null

    private fun verbind() {
        s.connect(InetSocketAddress(adres, poort), 5000)
        s.soTimeout = 6000
        val nonce = waarde(stuur(1, kort = true), "nonce") ?: throw IOException("geen sleutel ontvangen")
        sleutel = hash("$nonce-$wachtwoord").take(16).toByteArray()
        stuur(1, "$KOP<body>\n<LoginUser version=\"1.1\">\n<userName>${hash(gebruiker + nonce)}</userName>\n<password>${hash(wachtwoord + nonce)}</password>\n<userVer>1</userVer>\n</LoginUser>\n" +
            "<LoginNet version=\"1.1\">\n<type>LAN</type>\n<udpPort>0</udpPort>\n</LoginNet>\n</body>\n")
    }

    fun volumes(): Volumes { if (sleutel == null) verbind(); return uit(stuur(264, kanaal = true)) }

    /** De deurbel wil het hele blok terug; daarom eerst lezen en alleen de gevraagde waarde vervangen. */
    fun zet(spreek: Int?, bel: Int?): Volumes {
        if (sleutel == null) verbind()
        var x = stuur(264, kanaal = true)
        spreek?.let { x = vervang(x, "talkAndReplyVolume", it) }
        bel?.let { x = vervang(x, "visitorVolume", it) }
        stuur(265, x, kanaal = true)
        return uit(stuur(264, kanaal = true))
    }

    override fun close() {
        if (sleutel != null) runCatching { stuur(2, "$KOP<body>\n<LoginUser version=\"1.1\">\n<userVer>1</userVer>\n</LoginUser>\n</body>\n") }
        runCatching { s.close() }
    }

    private fun stuur(opdracht: Int, tekst: String = "", kanaal: Boolean = false, kort: Boolean = false): String {
        val open = opdracht == 1
        val wie = if (kanaal) 1 else 250
        val ext = if (kanaal) versleutel("$KOP<Extension version=\"1.1\">\n<channelId>0</channelId>\n</Extension>\n".toByteArray(), wie, open) else ByteArray(0)
        val lijf = versleutel(tekst.toByteArray(), wie, open)
        val nr = wie or (++teller shl 8)
        val kop = getal(MAGISCH) + getal(opdracht) + getal(ext.size + lijf.size) + getal(nr) +
            if (kort) byteArrayOf(0x12, 0xdc.toByte(), 0x14, 0x65) else byteArrayOf(0, 0, 0x14, 0x64) + getal(ext.size)
        s.getOutputStream().apply { write(kop + ext + lijf); flush() }
        return wacht(opdracht, nr, open)
    }

    /** De deurbel stuurt tussendoor ook meldingen; die slaan we over. */
    private fun wacht(opdracht: Int, nr: Int, open: Boolean): String {
        val i = DataInputStream(s.getInputStream())
        val tot = System.nanoTime() + 8_000_000_000
        while (System.nanoTime() < tot) {
            val k = ByteArray(20).also { i.readFully(it) }
            if (lees(k, 0) != MAGISCH) throw IOException("onbekend antwoord")
            val lang = !(k[18].toInt() == 0x14 && k[19].toInt() == 0x66)
            val grens = if (lang) lees(ByteArray(4).also { i.readFully(it) }, 0) else 0
            val maat = lees(k, 8)
            if (maat !in 0..4_000_000) throw IOException("onbekend antwoord")
            val b = ByteArray(maat).also { i.readFully(it) }
            if (lees(k, 4) != opdracht || lees(k, 12) != nr) continue
            val status = (k[16].toInt() and 255) or ((k[17].toInt() and 255) shl 8)
            if (lang && status !in listOf(200, 201, 300)) throw BaichuanWeigering(status)
            val deel = if (grens in 1 until maat) listOf(b.copyOf(grens), b.copyOfRange(grens, maat)) else listOf(b)
            return deel.joinToString("") { ontsleutel(it, k[12].toInt() and 255, open) }
        }
        throw IOException("geen antwoord")
    }

    private fun versleutel(b: ByteArray, wie: Int, open: Boolean) = if (b.isEmpty()) b else if (open) schuif(b, wie) else aes(Cipher.ENCRYPT_MODE, b)
    private fun ontsleutel(b: ByteArray, wie: Int, open: Boolean): String {
        if (b.isEmpty()) return ""
        val eerst = if (open) schuif(b, wie) else aes(Cipher.DECRYPT_MODE, b)
        val t = String(eerst)
        return if (open || t.startsWith("<?xml")) t else String(schuif(b, wie)).takeIf { it.startsWith("<?xml") } ?: t
    }
    private fun aes(m: Int, b: ByteArray) = aes(m, sleutel!!, b)

    companion object {
        private const val KOP = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n"
        private const val MAGISCH = 0x0abcdef0
        private val XOR = intArrayOf(0x1f, 0x2d, 0x3c, 0x4b, 0x5a, 0x69, 0x78, 0xff)

        fun schuif(b: ByteArray, wie: Int) = ByteArray(b.size) { (b[it].toInt() xor XOR[(wie + it) % 8] xor wie).toByte() }
        fun aes(m: Int, sleutel: ByteArray, b: ByteArray): ByteArray =
            Cipher.getInstance("AES/CFB/NoPadding").run { init(m, SecretKeySpec(sleutel, "AES"), IvParameterSpec("0123456789abcdef".toByteArray())); doFinal(b) }
        fun hash(t: String) = MessageDigest.getInstance("MD5").digest(t.toByteArray()).joinToString("") { "%02X".format(it) }.take(31)
        fun getal(v: Int) = ByteArray(4) { (v ushr (8 * it)).toByte() }
        fun lees(b: ByteArray, p: Int) = (0..3).sumOf { (b[p + it].toInt() and 255) shl (8 * it) }
        fun waarde(x: String, naam: String) = Regex("<$naam>([^<]*)</$naam>").find(x)?.groupValues?.get(1)?.trim()
        private fun vervang(x: String, naam: String, v: Int) = x.replace(Regex("<$naam>[^<]*</$naam>"), "<$naam>$v</$naam>")
        private fun uit(x: String) = Volumes(waarde(x, "talkAndReplyVolume")?.toIntOrNull(), waarde(x, "visitorVolume")?.toIntOrNull())
    }
}
