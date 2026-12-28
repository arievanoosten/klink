package nl.thuis.deurbel

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.random.Random

private val hoofd = Handler(Looper.getMainLooper())

private fun uitleg(e: Throwable, wat: String = "de deurbel") = when (e) {
    is RtspFout -> e.message!!
    is ConnectException, is SocketTimeoutException, is java.net.NoRouteToHostException -> "${wat.replaceFirstChar { it.uppercase() }} is niet bereikbaar. Zet buitenshuis je VPN aan en controleer of je bij het netwerk van $wat kunt."
    else -> "De verbinding met $wat is weggevallen."
}

private fun rtsp(o: Opslag) = Rtsp(o.deurbel, 554, "h264Preview_01_sub", o.gebruiker, o.wachtwoord ?: "")

fun rtsp(b: Bron, wachtwoord: String) = Rtsp(b.host, b.poort, b.pad, b.gebruiker, wachtwoord, "De camera")

/** Kijkt of een camera antwoordt en beeld geeft dat deze app kent. */
suspend fun testBron(b: Bron, wachtwoord: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val r = rtsp(b, wachtwoord)
    try {
        r.verbind()
        val v = r.beschrijf(false).firstOrNull { it.soort == "video" } ?: throw HaFout("De camera antwoordt, maar stuurt geen beeld.")
        if (Beelden.voor(v) == null) throw HaFout("De camera stuurt beeld in ${v.codec}. Zet hem op H.264 of H.265.")
    } catch (e: java.io.IOException) { throw HaFout(uitleg(e, "de camera")) } finally { r.sluit() }
}

/** Beeld en geluid van de deurbel, of alleen het beeld van [bron], rechtstreeks. Beelden gaan zonder wachtrij naar het scherm, zodat de vertraging klein blijft. */
class Kijker(o: Opslag, private val vlak: Surface, private val bijBeeld: (Float) -> Unit, private val bijFout: (String) -> Unit, private val bron: Bron? = null) {
    private val r = if (bron == null) rtsp(o) else rtsp(bron, o.bronWachtwoord(bron))
    private val wat = if (bron == null) "de deurbel" else "de camera"
    @Volatile private var dicht = false
    @Volatile var geluidAan = false
    private var video: MediaCodec? = null
    private var klank: Klank? = null

    fun start() = thread(name = "kijker") {
        try {
            r.verbind()
            val sporen = r.beschrijf(false)
            val v = sporen.firstOrNull { it.soort == "video" } ?: throw RtspFout("Er komt geen beeld van $wat.")
            val h = Beelden.voor(v) ?: throw RtspFout("Het beeld van $wat is in ${v.codec}. De app kent alleen H.264 en H.265.")
            val a = if (bron != null) null else sporen.firstOrNull { it.soort == "audio" && !it.terug && it.codec in listOf("MPEG4-GENERIC", "PCMU", "PCMA") }
            val kv = r.kies(v, 0)
            a?.let { r.kies(it, 2); klank = Klank(it) }
            r.speel(false)
            r.lees { k, p ->
                if (dicht) return@lees
                if (k == kv) h.pakket(p)?.let { (beeld, _) -> toon(h, beeld) } else klank?.pakket(p, geluidAan)
            }
        } catch (e: Throwable) {
            if (!dicht) hoofd.post { if (!dicht) bijFout(uitleg(e, wat)) }
        } finally {
            r.sluit()
            runCatching { video?.stop() }; runCatching { video?.release() }
            klank?.sluit()
        }
    }

    private val info = MediaCodec.BufferInfo()
    private fun toon(h: Beelden, beeld: ByteArray) {
        val c = video ?: run {
            val vooraf = h.vooraf ?: return
            val f = MediaFormat.createVideoFormat(h.mime, 640, 480)
            vooraf.forEachIndexed { k, d -> f.setByteBuffer("csd-$k", ByteBuffer.wrap(d)) }
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2_000_000) // een groot beeld past niet in de standaardmaat
            if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            f.setInteger(MediaFormat.KEY_PRIORITY, 0)
            (try { MediaCodec.createDecoderByType(h.mime) } catch (e: Exception) { throw RtspFout("Deze telefoon kan het beeld van $wat niet tonen (${h.mime}).") }).also { it.configure(f, vlak, null, 0); it.start(); video = it }
        }
        val i = c.dequeueInputBuffer(50_000)
        if (i >= 0) { c.getInputBuffer(i)!!.apply { clear(); put(beeld) }; c.queueInputBuffer(i, 0, beeld.size, System.nanoTime() / 1000, 0) }
        while (true) {
            val u = c.dequeueOutputBuffer(info, 5_000)
            if (u >= 0) c.releaseOutputBuffer(u, true)
            else if (u == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = c.outputFormat
                val b = if (f.containsKey("crop-right")) f.getInteger("crop-right") - f.getInteger("crop-left") + 1 else f.getInteger(MediaFormat.KEY_WIDTH)
                val g = if (f.containsKey("crop-bottom")) f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1 else f.getInteger(MediaFormat.KEY_HEIGHT)
                hoofd.post { if (!dicht) bijBeeld(b.toFloat() / g) }
            } else break
        }
    }

    /** Mag vanaf de hoofddraad: het afmelden gebeurt op een eigen draad. */
    fun sluit() { dicht = true; thread { r.sluit() } }
}

/** Speelt het geluid van de bezoeker af. Loopt het achter, dan valt er liever een stukje weg dan dat de vertraging groeit. */
private class Klank(private val s: Spoor) {
    private var codec: MediaCodec? = null
    private var uit: AudioTrack? = null
    private val info = MediaCodec.BufferInfo()

    init {
        if (s.codec == "MPEG4-GENERIC") codec = MediaCodec.createDecoderByType("audio/mp4a-latm").also {
            val f = MediaFormat.createAudioFormat("audio/mp4a-latm", s.klok, s.kanalen)
            s.fmtp["config"]?.let { c -> f.setByteBuffer("csd-0", ByteBuffer.wrap(c.chunked(2).map { x -> x.toInt(16).toByte() }.toByteArray())) }
            it.configure(f, null, null, 0); it.start()
        } else maakUit(s.klok, s.kanalen)
    }

    private fun maakUit(klok: Int, kanalen: Int) {
        val k = if (kanalen == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(klok, k, AudioFormat.ENCODING_PCM_16BIT)
        uit?.release()
        uit = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(klok).setChannelMask(k).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, klok * kanalen * 2 / 5)).build().also { it.play() } // 200 ms
    }

    private fun speel(b: ByteBuffer, n: Int, aan: Boolean) { if (aan) uit?.write(b, n, AudioTrack.WRITE_NON_BLOCKING) }

    fun pakket(p: ByteArray, aan: Boolean) {
        val c = codec
        if (c == null) {
            val r = Rtp.inhoud(p) ?: return
            val b = ByteBuffer.allocateDirect(r.count() * 2).order(java.nio.ByteOrder.nativeOrder())
            for (i in r) b.putShort(if (s.codec == "PCMU") G711.vanU(p[i]) else G711.vanA(p[i]))
            b.flip(); speel(b, b.remaining(), aan); return
        }
        for (a in Aac.blokken(p, s.fmtp)) {
            val i = c.dequeueInputBuffer(5_000)
            if (i >= 0) { c.getInputBuffer(i)!!.apply { clear(); put(a) }; c.queueInputBuffer(i, 0, a.size, 0, 0) }
        }
        while (true) {
            val u = c.dequeueOutputBuffer(info, 0)
            if (u >= 0) { c.getOutputBuffer(u)?.let { it.position(info.offset); speel(it, info.size, aan) }; c.releaseOutputBuffer(u, false) }
            else if (u == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) maakUit(c.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE), c.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            else break
        }
    }

    fun sluit() { runCatching { codec?.stop() }; codec?.release(); runCatching { uit?.stop() }; uit?.release() }
}

/** Waarlangs je stem naar de deurbel gaat. Elke [zend] is precies [stap] monsters. */
private interface Lijn { val klok: Int; val stap: Int; val naam: String; fun lees(); fun zend(pcm: ShortArray); fun sluit(); fun hak() }

/** De snelle weg: het eigen praatkanaal van Reolink. */
private class SnelleLijn(o: Opslag) : Lijn {
    private val b = Baichuan(o.deurbel, o.gebruiker, o.wachtwoord ?: "")
    private val vorm = try { b.beginPraten() } catch (e: Throwable) { b.klaarMetPraten(); throw e }
    private val adpcm = Adpcm()
    override val klok = vorm.klok
    override val stap = vorm.stap
    override val naam = "snelle weg"
    override fun lees() { b.leegLezen(); throw RtspFout("De deurbel heeft het praten afgebroken.") }
    override fun zend(pcm: ShortArray) = b.spreek(adpcm.blok(pcm))
    override fun sluit() = b.klaarMetPraten()
    override fun hak() = b.hak()
}

/** De gewone weg via RTSP, voor deurbellen zonder eigen praatkanaal. Werkt overal, maar met meer vertraging. */
private class RtspLijn(o: Opslag, metBeeld: Boolean) : Lijn {
    private val v = rtsp(o)
    private val s: Spoor
    private val kanaal: Int
    private val bron = Random.nextInt(); private var nr = Random.nextInt(65536); private var tijd = Random.nextInt(); private var eerste = true
    init {
        try {
            v.verbind()
            val sporen = v.beschrijf(true)
            s = sporen.firstOrNull { it.terug && it.codec in listOf("PCMU", "PCMA") }
                ?: throw RtspFout("Deze deurbel biedt geen terugpraten aan" + (sporen.firstOrNull { it.terug }?.let { " in een formaat dat de app kent (${it.codec})" } ?: "") + ".")
            if (metBeeld) v.kies(sporen.first { it.soort == "video" }, 0)
            kanaal = v.kies(s, 4)
            v.speel(true)
        } catch (e: Throwable) { v.sluit(); throw e }
    }
    override val klok = s.klok
    override val stap = s.klok / 50
    override val naam = "gewone weg, kanaal $kanaal"
    override fun lees() = v.lees { _, _ -> }
    override fun zend(pcm: ShortArray) {
        v.zend(kanaal, Rtp.maak(s.pt, nr, tijd, bron, eerste, ByteArray(pcm.size) { if (s.codec == "PCMU") G711.naarU(pcm[it]) else G711.naarA(pcm[it]) }))
        nr = (nr + 1) and 0xFFFF; tijd += pcm.size; eerste = false
    }
    override fun sluit() = v.sluit()
    override fun hak() = v.hak()
}

/** Stuurt de microfoon naar de deurbel, of alleen [tekst] en sluit dan weer. Eigen verbinding, alleen open tijdens een gesprek: de gong kan stil blijven zolang hij openstaat. */
class Prater(private val o: Opslag, private val tekst: Pcm? = null, private val bijKlaar: () -> Unit, private val bijFout: (String) -> Unit) {
    @Volatile private var dicht = false
    @Volatile private var opgehangen = false
    @Volatile private var lijn: Lijn? = null
    private var gemeld = false
    @Volatile var micAan = true

    /** Wat er naar de deurbel ging, voor de praattest. */
    @Volatile var verslag = ""
        private set

    fun start() = thread(name = "prater") {
        try {
            val l = open().also { lijn = it }
            thread(name = "prater-lees") { runCatching { l.lees() }.onFailure { if (!dicht) { meld(it); dicht = true } } }
            if (tekst != null) zeg(l, tekst.naar(l.klok)) else neemOp(l)
        } catch (e: Throwable) { if (!dicht) meld(e) } finally { dicht = true; lijn?.sluit() }
    }

    private fun meld(e: Throwable) { hoofd.post { if (!opgehangen && !gemeld) { gemeld = true; bijFout(uitleg(e)) } } }

    /** Eerst de snelle weg. Kan dat niet, dan RTSP: alleen het praatspoor, en weigert de deurbel dat, samen met het beeldspoor. */
    private fun open(): Lijn {
        try { return SnelleLijn(o) } catch (e: java.io.IOException) { if (dicht) throw e }
        return try { RtspLijn(o, false) } catch (e: RtspFout) { if (e.code == 401 || dicht) throw e; RtspLijn(o, true) }
    }

    private fun zeg(l: Lijn, pcm: ShortArray) {
        val stil = (l.klok * 3 / 10 + l.stap - 1) / l.stap // 300 ms stilte vooraf en achteraf, anders valt het begin of eind weg
        val stukken = (pcm.size + l.stap - 1) / l.stap + 2 * stil; val start = System.nanoTime()
        for (k in 0 until stukken) {
            if (dicht) return
            val van = (k - stil) * l.stap
            l.zend(ShortArray(l.stap) { pcm.getOrElse(van + it) { 0 } })
            val wacht = start + (k + 1L) * l.stap * 1_000_000_000L / l.klok - System.nanoTime(); if (wacht > 0) Thread.sleep(wacht / 1_000_000, (wacht % 1_000_000).toInt())
        }
        verslag = "$stukken pakketten via de ${l.naam}"
        hoofd.post { if (!opgehangen) bijKlaar() }
    }

    @SuppressLint("MissingPermission")
    private fun neemOp(l: Lijn) {
        if (dicht) return
        val n = l.stap; val inhalen = Inhalen()
        val min = AudioRecord.getMinBufferSize(l.klok, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, l.klok, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, n * 4))
        if (mic.state != AudioRecord.STATE_INITIALIZED) { mic.release(); throw RtspFout("De microfoon is niet beschikbaar.") }
        val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true } else null
        val ruis = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId)?.apply { enabled = true } else null
        try {
            mic.startRecording()
            hoofd.post { if (!dicht) bijKlaar() }
            val pcm = ShortArray(n)
            while (!dicht) {
                var g = 0
                while (g < n && !dicht) { val x = mic.read(pcm, g, n - g); if (x < 0) throw RtspFout("De microfoon stopte onverwacht."); g += x }
                if (dicht) break
                if (!micAan) pcm.fill(0)
                if (!inhalen.overslaan(pcm, l.klok)) l.zend(pcm)
            }
        } finally { echo?.release(); ruis?.release(); runCatching { mic.stop() }; mic.release() }
    }

    /** De draad ruimt zelf netjes op. Hangt hij op een dood netwerk, dan breken we de verbinding na een seconde af, zodat de microfoon altijd uitgaat. */
    fun sluit() { opgehangen = true; dicht = true; thread { Thread.sleep(1000); lijn?.hak() } }
}
