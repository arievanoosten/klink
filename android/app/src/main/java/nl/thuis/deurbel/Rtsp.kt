package nl.thuis.deurbel

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/** Eén spoor uit de beschrijving (SDP) van de deurbel. [terug] = het spoor waarmee wij geluid naar de deurbel sturen. */
data class Spoor(val soort: String, val pt: Int, val codec: String, val klok: Int, val kanalen: Int, val fmtp: Map<String, String>, val adres: String, val terug: Boolean)

class RtspFout(m: String, val code: Int = 0) : IOException(m)

/** Kleine RTSP-client over één TCP-verbinding (beeld en geluid ertussendoor). Geen Android-code, zodat hij los te testen is. */
class Rtsp(private val host: String, private val poort: Int, private val pad: String, private val gebruiker: String, private val wachtwoord: String, private val wie: String = "De deurbel") {
    companion object {
        const val TERUGPRATEN = "www.onvif.org/ver20/backchannel"

        fun leesSdp(sdp: String, basis: String): List<Spoor> {
            val uit = ArrayList<Spoor>()
            for (blok in sdp.replace("\r", "").split("\nm=").drop(1)) {
                val r = ("m=$blok").lines()
                val m = r[0].removePrefix("m=").split(" ")
                val pt = m.getOrNull(3)?.toIntOrNull() ?: continue
                fun a(n: String) = r.firstOrNull { it.startsWith("a=$n:") }?.substringAfter(":")
                val kaart = r.firstOrNull { it.startsWith("a=rtpmap:$pt ") }?.substringAfter(" ")?.trim()?.split("/")
                    ?: when (pt) { 0 -> listOf("PCMU", "8000"); 8 -> listOf("PCMA", "8000"); else -> continue }
                val f = r.firstOrNull { it.startsWith("a=fmtp:$pt ") }?.substringAfter(" ")?.split(";")
                    ?.mapNotNull { x -> x.trim().split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].lowercase() to it[1] } }?.toMap() ?: emptyMap()
                val c = a("control") ?: ""
                uit += Spoor(m[0], pt, kaart[0].uppercase(), kaart.getOrNull(1)?.toIntOrNull() ?: 8000, kaart.getOrNull(2)?.toIntOrNull() ?: 1, f,
                    if (c.startsWith("rtsp://")) c else basis.trimEnd('/') + "/" + c, r.any { it.trim() == "a=sendonly" })
            }
            return uit
        }

        private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private val url = "rtsp://$host:$poort/$pad"
    private val sok = Socket()
    private lateinit var ein: InputStream
    private var nr = 0
    private var realm: String? = null
    private var nonce = ""
    private var sessie: String? = null
    private val slot = Any()
    private var laatsteLevensteken = 0L
    @Volatile private var dicht = false

    fun verbind() {
        sok.tcpNoDelay = true
        sok.connect(InetSocketAddress(host, poort), 6000)
        sok.soTimeout = 10_000
        ein = BufferedInputStream(sok.getInputStream(), 65536)
    }

    fun beschrijf(praten: Boolean): List<Spoor> {
        val (kop, tekst) = vraag("DESCRIBE", url, "Accept: application/sdp", if (praten) "Require: $TERUGPRATEN" else null)
        return leesSdp(tekst, kop["content-base"] ?: url)
    }

    /** Geeft het kanaal terug dat de deurbel toewijst: dat kan een ander zijn dan we vragen, en alleen daar luistert hij. */
    fun kies(s: Spoor, kanaal: Int): Int {
        val (kop, _) = vraag("SETUP", s.adres, "Transport: RTP/AVP/TCP;unicast;interleaved=$kanaal-${kanaal + 1}", if (s.terug) "Require: $TERUGPRATEN" else null)
        kop["session"]?.let { sessie = it.substringBefore(";").trim() }
        return Regex("interleaved=(\\d+)").find(kop["transport"] ?: "")?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..254 } ?: kanaal
    }

    fun speel(praten: Boolean) { vraag("PLAY", url, "Range: npt=0.000-", if (praten) "Require: $TERUGPRATEN" else null); laatsteLevensteken = System.nanoTime() }

    /** Leest tot [sluit]; geeft elk RTP-pakket van een even kanaal door. */
    fun lees(bij: (kanaal: Int, pakket: ByteArray) -> Unit) {
        while (!dicht) {
            val b = ein.read()
            if (b < 0) throw RtspFout("$wie heeft de verbinding verbroken.")
            if (b == '$'.code) {
                val k = ein.read(); val n = (ein.read() shl 8) or ein.read()
                val p = precies(n)
                if (k % 2 == 0) bij(k, p)
            } else if (b == 'R'.code) antwoord("R") // antwoord op een levensteken
            levensteken()
        }
    }

    private fun levensteken() {
        val nu = System.nanoTime()
        if (nu - laatsteLevensteken < 20_000_000_000L) return
        laatsteLevensteken = nu
        stuur("GET_PARAMETER", url)
    }

    fun zend(kanaal: Int, rtp: ByteArray) = synchronized(slot) {
        val u = sok.getOutputStream()
        u.write(byteArrayOf('$'.code.toByte(), kanaal.toByte(), (rtp.size shr 8).toByte(), rtp.size.toByte()) + rtp)
        u.flush()
    }

    /** Meldt netjes af, zodat het praatkanaal van de deurbel direct vrijkomt voor de gong. */
    fun sluit() {
        if (dicht) return
        dicht = true
        runCatching { if (sessie != null) stuur("TEARDOWN", url) }
        runCatching { sok.close() }
    }

    /** Verbreekt direct, zonder afmelden. */
    fun hak() { dicht = true; runCatching { sok.close() } }

    private fun stuur(methode: String, adres: String, vararg extra: String?) = synchronized(slot) {
        val s = StringBuilder("$methode $adres RTSP/1.0\r\nCSeq: ${++nr}\r\nUser-Agent: Klink\r\n")
        sessie?.let { s.append("Session: $it\r\n") }
        realm?.let {
            val r = md5(md5("$gebruiker:$it:$wachtwoord") + ":" + nonce + ":" + md5("$methode:$adres"))
            s.append("Authorization: Digest username=\"$gebruiker\", realm=\"$it\", nonce=\"$nonce\", uri=\"$adres\", response=\"$r\"\r\n")
        }
        extra.filterNotNull().forEach { s.append(it).append("\r\n") }
        sok.getOutputStream().apply { write(s.append("\r\n").toString().toByteArray()); flush() }
    }

    private fun vraag(methode: String, adres: String, vararg extra: String?, opnieuw: Boolean = true): Pair<Map<String, String>, String> {
        stuur(methode, adres, *extra)
        // sla eventuele mediapakketten over die vóór het antwoord binnenkomen
        var b = ein.read()
        while (b == '$'.code) { ein.read(); precies((ein.read() shl 8) or ein.read()); b = ein.read() }
        if (b < 0) throw RtspFout("$wie heeft de verbinding verbroken.")
        val (code, kop, tekst) = antwoord(b.toChar().toString())
        if (code == 401) {
            val w = kop["www-authenticate"] ?: ""
            if (!opnieuw || !w.startsWith("Digest", true)) throw RtspFout("Gebruikersnaam of wachtwoord van ${wie.replaceFirstChar { it.lowercase() }} klopt niet.", 401)
            fun v(n: String) = Regex("$n=\"([^\"]*)\"").find(w)?.groupValues?.get(1) ?: ""
            realm = v("realm"); nonce = v("nonce")
            return vraag(methode, adres, *extra, opnieuw = false)
        }
        if (code != 200) throw RtspFout("$wie weigert $methode (code $code).", code)
        return kop to tekst
    }

    private fun antwoord(begin: String): Triple<Int, Map<String, String>, String> {
        val eerste = begin + regel()
        val kop = HashMap<String, String>()
        while (true) { val r = regel(); if (r.isEmpty()) break; 
            val k = r.substringBefore(":").trim().lowercase(); val w = r.substringAfter(":").trim()
            if (k == "www-authenticate" && w.startsWith("Digest", true)) kop[k] = w else kop.putIfAbsent(k, w) } // sommige camera's bieden eerst een onveilige inlog aan
        val n = kop["content-length"]?.toIntOrNull() ?: 0
        return Triple(eerste.split(" ").getOrNull(1)?.toIntOrNull() ?: throw RtspFout("Onbegrijpelijk antwoord van ${wie.replaceFirstChar { it.lowercase() }}."), kop, String(precies(n)))
    }

    private fun regel(): String {
        val o = ByteArrayOutputStream()
        while (true) {
            val b = ein.read()
            if (b < 0) throw RtspFout("$wie heeft de verbinding verbroken.")
            if (b == '\n'.code) return o.toString().trimEnd('\r')
            if (o.size() > 8192) throw RtspFout("Onbegrijpelijk antwoord van ${wie.replaceFirstChar { it.lowercase() }}.")
            o.write(b)
        }
    }

    private fun precies(n: Int): ByteArray {
        val b = ByteArray(n); var i = 0
        while (i < n) { val x = ein.read(b, i, n - i); if (x < 0) throw RtspFout("$wie heeft de verbinding verbroken."); i += x }
        return b
    }
}

object Rtp {
    /** Begin en einde van de inhoud, of null bij een ongeldig pakket. */
    fun inhoud(p: ByteArray): IntRange? {
        if (p.size < 12 || (p[0].toInt() and 0xC0) != 0x80) return null
        var b = 12 + (p[0].toInt() and 15) * 4
        if (p[0].toInt() and 0x10 != 0) { if (p.size < b + 4) return null; b += 4 + 4 * (((p[b + 2].toInt() and 255) shl 8) or (p[b + 3].toInt() and 255)) }
        val e = if (p[0].toInt() and 0x20 != 0) p.size - (p.last().toInt() and 255) else p.size
        return if (b < e) b until e else null
    }

    fun merk(p: ByteArray) = p[1].toInt() and 0x80 != 0
    fun volgnr(p: ByteArray) = ((p[2].toInt() and 255) shl 8) or (p[3].toInt() and 255)

    fun maak(pt: Int, nr: Int, tijd: Int, bron: Int, merk: Boolean, data: ByteArray): ByteArray = byteArrayOf(
        0x80.toByte(), (pt or if (merk) 0x80 else 0).toByte(), (nr shr 8).toByte(), nr.toByte(),
        (tijd shr 24).toByte(), (tijd shr 16).toByte(), (tijd shr 8).toByte(), tijd.toByte(),
        (bron shr 24).toByte(), (bron shr 16).toByte(), (bron shr 8).toByte(), bron.toByte()
    ) + data
}

/** Maakt van RTP-pakketten hele beelden voor de videochip. */
interface Beelden {
    val mime: String
    /** De stukjes die de videochip vooraf nodig heeft, of null als ze er nog niet zijn. */
    val vooraf: List<ByteArray>?
    fun pakket(p: ByteArray): Pair<ByteArray, Boolean>?

    companion object {
        fun voor(s: Spoor): Beelden? = when (s.codec) {
            "H264" -> H264(s.fmtp["sprop-parameter-sets"])
            "H265", "HEVC" -> H265(listOfNotNull(s.fmtp["sprop-vps"], s.fmtp["sprop-sps"], s.fmtp["sprop-pps"]).joinToString(","))
            else -> null
        }
    }
}

/** Zet RTP-pakketten om in hele H.264-beelden (Annex B). Beelden met een gat worden overgeslagen tot het volgende sleutelbeeld. */
class H264(sprop: String?) : Beelden {
    override val mime = "video/avc"
    override val vooraf get() = sps?.let { s -> pps?.let { listOf(KOP + s, KOP + it) } }
    var sps: ByteArray? = null; private set
    var pps: ByteArray? = null; private set
    private val beeld = ByteArrayOutputStream()
    private val stuk = ByteArrayOutputStream()
    private var sleutel = false
    private var wachtOpSleutel = true
    private var vorige = -1

    init { sprop?.split(",")?.forEach { runCatching { nal(Base64.getDecoder().decode(it.trim())) } }; beeld.reset(); sleutel = false }

    private fun nal(n: ByteArray) {
        if (n.isEmpty()) return
        when (n[0].toInt() and 31) { 7 -> sps = n; 8 -> pps = n; 5 -> sleutel = true }
        beeld.write(byteArrayOf(0, 0, 0, 1)); beeld.write(n)
    }

    /** Geeft een compleet beeld en of het een sleutelbeeld is, of null als er nog pakketten volgen. */
    override fun pakket(p: ByteArray): Pair<ByteArray, Boolean>? {
        val r = Rtp.inhoud(p) ?: return null
        val nr = Rtp.volgnr(p)
        if (vorige >= 0 && nr != (vorige + 1) and 0xFFFF) { wachtOpSleutel = true; beeld.reset(); stuk.reset(); sleutel = false }
        vorige = nr
        val b = r.first; val e = r.last + 1
        when (val t = p[b].toInt() and 31) {
            in 1..23 -> nal(p.copyOfRange(b, e))
            24 -> { var i = b + 1
                while (i + 2 <= e) { val n = ((p[i].toInt() and 255) shl 8) or (p[i + 1].toInt() and 255); i += 2; if (n == 0 || i + n > e) break; nal(p.copyOfRange(i, i + n)); i += n } }
            28 -> if (e - b > 2) {
                val fu = p[b + 1].toInt()
                if (fu and 0x80 != 0) { stuk.reset(); stuk.write((p[b].toInt() and 0xE0) or (fu and 31)) }
                if (stuk.size() > 0) { stuk.write(p, b + 2, e - b - 2); if (fu and 0x40 != 0) { nal(stuk.toByteArray()); stuk.reset() } }
            }
            else -> t
        }
        if (!Rtp.merk(p) || beeld.size() == 0) return null
        val uit = beeld.toByteArray(); val s = sleutel
        beeld.reset(); sleutel = false
        if (s) wachtOpSleutel = false
        return if (wachtOpSleutel) null else uit to s
    }
}

private val KOP = byteArrayOf(0, 0, 0, 1)

/** Hetzelfde voor H.265, dat veel nieuwere camera's gebruiken (RFC 7798). */
class H265(sprop: String?) : Beelden {
    override val mime = "video/hevc"
    private val sets = arrayOfNulls<ByteArray>(3)
    override val vooraf get() = if (sets.any { it == null }) null else listOf(sets.fold(ByteArray(0)) { a, b -> a + KOP + b!! })
    private val beeld = ByteArrayOutputStream()
    private val stuk = ByteArrayOutputStream()
    private var sleutel = false
    private var wachtOpSleutel = true
    private var vorige = -1

    init { sprop?.split(",")?.filter { it.isNotBlank() }?.forEach { runCatching { nal(Base64.getDecoder().decode(it.trim())) } }; beeld.reset(); sleutel = false }

    private fun soort(b: Byte) = (b.toInt() shr 1) and 63
    private fun nal(n: ByteArray) {
        if (n.size < 2) return
        when (val s = soort(n[0])) { in 32..34 -> sets[s - 32] = n; in 16..21 -> sleutel = true }
        beeld.write(KOP); beeld.write(n)
    }

    override fun pakket(p: ByteArray): Pair<ByteArray, Boolean>? {
        val r = Rtp.inhoud(p) ?: return null
        val nr = Rtp.volgnr(p)
        if (vorige >= 0 && nr != (vorige + 1) and 0xFFFF) { wachtOpSleutel = true; beeld.reset(); stuk.reset(); sleutel = false }
        vorige = nr
        val b = r.first; val e = r.last + 1
        if (e - b < 3) return null
        when (soort(p[b])) {
            48 -> { var i = b + 2
                while (i + 2 <= e) { val n = ((p[i].toInt() and 255) shl 8) or (p[i + 1].toInt() and 255); i += 2; if (n == 0 || i + n > e) break; nal(p.copyOfRange(i, i + n)); i += n } }
            49 -> {
                val fu = p[b + 2].toInt()
                if (fu and 0x80 != 0) { stuk.reset(); stuk.write((p[b].toInt() and 0x81) or ((fu and 63) shl 1)); stuk.write(p[b + 1].toInt()) }
                if (stuk.size() > 0) { stuk.write(p, b + 3, e - b - 3); if (fu and 0x40 != 0) { nal(stuk.toByteArray()); stuk.reset() } }
            }
            else -> nal(p.copyOfRange(b, e))
        }
        if (!Rtp.merk(p) || beeld.size() == 0) return null
        val uit = beeld.toByteArray(); val s = sleutel
        beeld.reset(); sleutel = false
        if (s) wachtOpSleutel = false
        return if (wachtOpSleutel) null else uit to s
    }
}

/** Haalt losse AAC-blokken uit een RTP-pakket (MPEG4-GENERIC, AAC-hbr). */
object Aac {
    fun blokken(p: ByteArray, fmtp: Map<String, String>): List<ByteArray> {
        val r = Rtp.inhoud(p) ?: return emptyList()
        val maat = fmtp["sizelength"]?.toIntOrNull() ?: 13
        val kopBits = maat + (fmtp["indexlength"]?.toIntOrNull() ?: 3)
        val b = r.first; val e = r.last + 1
        if (e - b < 2) return emptyList()
        val n = (((p[b].toInt() and 255) shl 8) or (p[b + 1].toInt() and 255)) / kopBits
        var i = b + 2 + (n * kopBits + 7) / 8
        return (0 until n).mapNotNull { k ->
            var g = 0
            for (x in 0 until maat) { val bit = k * kopBits + x; val at = b + 2 + bit / 8; if (at >= e) return@mapNotNull null; g = (g shl 1) or ((p[at].toInt() shr (7 - bit % 8)) and 1) }
            if (i + g > e) null else p.copyOfRange(i, i + g).also { i += g }
        }
    }
}

object G711 {
    fun naarU(x: Short): Byte {
        var v = x.toInt(); val teken = if (v < 0) { v = -v; 0x80 } else 0
        v = minOf(v, 32635) + 132
        val e = 31 - Integer.numberOfLeadingZeros(v) - 7
        return (teken or (e shl 4) or ((v shr (e + 3)) and 15)).inv().toByte()
    }
    fun vanU(b: Byte): Short {
        val u = b.toInt().inv() and 255; val v = ((((u and 15) shl 3) + 132) shl ((u shr 4) and 7)) - 132
        return (if (u and 0x80 != 0) -v else v).toShort()
    }
    fun naarA(x: Short): Byte {
        var v = x.toInt() shr 3; val m = if (v >= 0) 0xD5 else { v = -v - 1; 0x55 }
        val e = if (v < 32) 0 else 31 - Integer.numberOfLeadingZeros(v) - 4
        return (((e shl 4) or ((v shr (if (e < 2) 1 else e)) and 15)) xor m).toByte()
    }
    fun vanA(b: Byte): Short {
        val a = b.toInt() and 255 xor 0x55; val e = (a shr 4) and 7; var v = ((a and 15) shl 4) + 8
        if (e > 0) v = (v + 256) shl (e - 1)
        return (if (a and 0x80 != 0) v else -v).toShort()
    }
}
