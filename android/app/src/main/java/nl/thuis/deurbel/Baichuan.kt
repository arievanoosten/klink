package nl.thuis.deurbel

import java.io.ByteArrayOutputStream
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

/** Zo wil de deurbel jouw stem hebben: [stap] monsters per blok, met [klok] monsters per seconde. */
class Spreekvorm(val klok: Int, val lengte: Int) { val stap = lengte + 1 }

/**
 * Het eigen protocol van Reolink (poort 9000), voor de volumes en om te praten. Deurbellen geven hun volumes niet via hun webadres, en
 * praten gaat langs deze weg veel sneller dan langs RTSP, waar de deurbel seconden geluid opspaart.
 * Het wachtwoord gaat nooit leesbaar over de lijn: alleen een hash met een eenmalige sleutel van de deurbel.
 */
class Baichuan(private val adres: String, private val gebruiker: String, private val wachtwoord: String, private val poort: Int = 9000) : AutoCloseable {
    private val s = Socket()
    private var teller = 0
    private var spreekNr = 0
    private var sleutel: ByteArray? = null

    private fun verbind() {
        s.connect(InetSocketAddress(adres, poort), 3000)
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

    /** Opent het praatkanaal. Daarna mag alleen [leegLezen], [spreek] en [klaarMetPraten] nog. */
    fun beginPraten(): Spreekvorm {
        if (sleutel == null) verbind()
        val kan = stuur(10, kanaal = true, wie = 0)
        val geluid = Regex("<audioConfig>.*?</audioConfig>", RegexOption.DOT_MATCHES_ALL).find(kan)?.value ?: throw IOException("geen praatkanaal")
        val klok = waarde(geluid, "sampleRate")?.toIntOrNull() ?: 0; val lengte = waarde(geluid, "lengthPerEncoder")?.toIntOrNull() ?: 0
        if (waarde(geluid, "audioType") != "adpcm" || klok !in 8000..48000 || lengte !in 64..8192 || lengte % 2 != 0) throw IOException("onbekend geluidsformaat")
        val vraag = "$KOP<body>\n<TalkConfig version=\"1.1\">\n<channelId>0</channelId>\n<duplex>${waarde(kan, "duplex") ?: "FDX"}</duplex>\n" +
            "<audioStreamMode>${waarde(kan, "audioStreamMode") ?: "followVideoStream"}</audioStreamMode>\n$geluid\n</TalkConfig>\n</body>\n"
        try { stuur(201, vraag, kanaal = true, wie = 0) } catch (e: BaichuanWeigering) {
            // 422: er staat nog een oud gesprek open. De app van Reolink sluit dat ook en vraagt het opnieuw.
            if (e.status != 422) throw e
            stuur(11, kanaal = true, wie = 0); stuur(201, vraag, kanaal = true, wie = 0)
        }
        s.tcpNoDelay = true
        s.sendBufferSize = 8192 // hapert de wifi, dan niet seconden geluid opsparen
        s.soTimeout = 0
        spreekNr = ++teller shl 8
        return Spreekvorm(klok, lengte)
    }

    /** De deurbel bevestigt elk blok; ongelezen antwoorden zouden de verbinding laten vollopen. */
    fun leegLezen() { val b = ByteArray(4096); val i = s.getInputStream(); while (i.read(b) >= 0) Unit }

    fun spreek(blok: ByteArray) {
        val media = ByteArrayOutputStream()
        media.write(getal(0x62773130)); media.write(getal((blok.size + 4) * 0x10001)); media.write(getal(0x0100 or (((blok.size - 4) / 2) shl 16)))
        media.write(blok); media.write(ByteArray((8 - blok.size % 8) % 8))
        val ext = aes(Cipher.ENCRYPT_MODE, "$KOP<Extension version=\"1.1\">\n<binaryData>1</binaryData>\n<channelId>0</channelId>\n</Extension>\n".toByteArray())
        schrijf(202, spreekNr, ext, media.toByteArray())
    }

    /** Geeft het praatkanaal vrij, zonder op antwoord te wachten: [leegLezen] leest nog mee. */
    fun klaarMetPraten() {
        runCatching {
            schrijf(11, ++teller shl 8, aes(Cipher.ENCRYPT_MODE, KANAAL.toByteArray()), ByteArray(0))
            Thread.sleep(300)
        }
        hak()
    }

    /** Verbreekt direct, ook als er nog een blok onderweg is. */
    fun hak() { runCatching { s.close() } }

    override fun close() {
        if (sleutel != null) runCatching { stuur(2, "$KOP<body>\n<LoginUser version=\"1.1\">\n<userVer>1</userVer>\n</LoginUser>\n</body>\n") }
        runCatching { s.close() }
    }

    private fun stuur(opdracht: Int, tekst: String = "", kanaal: Boolean = false, kort: Boolean = false, wie: Int = if (kanaal) 1 else 250): String {
        val open = opdracht == 1
        val ext = if (kanaal) versleutel(KANAAL.toByteArray(), wie, open) else ByteArray(0)
        val lijf = versleutel(tekst.toByteArray(), wie, open)
        val nr = wie or (++teller shl 8)
        schrijf(opdracht, nr, ext, lijf, kort)
        return wacht(opdracht, nr, open)
    }

    private fun schrijf(opdracht: Int, nr: Int, ext: ByteArray, lijf: ByteArray, kort: Boolean = false) = synchronized(s) {
        val kop = getal(MAGISCH) + getal(opdracht) + getal(ext.size + lijf.size) + getal(nr) +
            if (kort) byteArrayOf(0x12, 0xdc.toByte(), 0x14, 0x65) else byteArrayOf(0, 0, 0x14, 0x64) + getal(ext.size)
        s.getOutputStream().apply { write(kop + ext + lijf); flush() }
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
        private const val KANAAL = "$KOP<Extension version=\"1.1\">\n<channelId>0</channelId>\n</Extension>\n"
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

/** IMA-ADPCM (DVI): elk blok begint met het eerste monster en de stapgrootte, daarna 4 bits per monster, laagste helft eerst. */
class Adpcm {
    private var stap = 0

    fun blok(pcm: ShortArray): ByteArray {
        var v = pcm[0].toInt()
        val uit = ByteArray(4 + (pcm.size - 1) / 2)
        uit[0] = v.toByte(); uit[1] = (v shr 8).toByte(); uit[2] = stap.toByte()
        for (i in 1 until pcm.size) {
            val s = STAPPEN[stap]; var d = pcm[i] - v; var c = 0; var e = s shr 3
            if (d < 0) { c = 8; d = -d }
            if (d >= s) { c = c or 4; d -= s; e += s }
            if (d >= s shr 1) { c = c or 2; d -= s shr 1; e += s shr 1 }
            if (d >= s shr 2) { c = c or 1; e += s shr 2 }
            v = (if (c and 8 != 0) v - e else v + e).coerceIn(-32768, 32767)
            stap = (stap + VOLGENDE[c and 7]).coerceIn(0, 88)
            val p = 4 + (i - 1) / 2
            uit[p] = (uit[p].toInt() or (c shl (4 * ((i - 1) % 2)))).toByte()
        }
        return uit
    }

    companion object {
        val VOLGENDE = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
        val STAPPEN = intArrayOf(7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371,
            408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493,
            10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767)
    }
}

/**
 * De deurbel speelt alles af wat hij krijgt: loopt hij één keer achter, dan blijft hij achter. Daarom slaan we in stiltes
 * één op de vier blokken over; zo haalt hij het in zonder dat er een woord wegvalt.
 */
class Inhalen {
    private var stil = 0
    fun overslaan(pcm: ShortArray, klok: Int): Boolean {
        if (pcm.any { it > ZACHT || it < -ZACHT }) { stil = 0; return false }
        stil++
        return stil * pcm.size > klok * 3 / 10 && stil % 4 == 0 // eerst 300 ms rust, zodat een zacht woordeinde blijft
    }
    private companion object { const val ZACHT = 400 }
}
