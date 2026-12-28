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

private fun uitleg(e: Throwable) = when (e) {
    is RtspFout -> e.message!!
    is ConnectException, is SocketTimeoutException, is java.net.NoRouteToHostException -> "De deurbel is niet bereikbaar. Zet buitenshuis je VPN aan en controleer of je bij het netwerk van de deurbel kunt."
    else -> "De verbinding met de deurbel is weggevallen."
}

private fun rtsp(o: Opslag) = Rtsp(o.deurbel, 554, "h264Preview_01_sub", o.gebruiker, o.wachtwoord ?: "")

/** Beeld en geluid van de deurbel, rechtstreeks. Beelden gaan zonder wachtrij naar het scherm, zodat de vertraging klein blijft. */
class Kijker(private val o: Opslag, private val vlak: Surface, private val bijBeeld: (Float) -> Unit, private val bijFout: (String) -> Unit) {
    private val r = rtsp(o)
    @Volatile private var dicht = false
    @Volatile var geluidAan = false
    private var video: MediaCodec? = null
    private var klank: Klank? = null

    fun start() = thread(name = "kijker") {
        try {
            r.verbind()
            val sporen = r.beschrijf(false)
            val v = sporen.firstOrNull { it.soort == "video" } ?: throw RtspFout("De deurbel stuurt geen beeld.")
            if (v.codec != "H264") throw RtspFout("De deurbel stuurt beeld in ${v.codec}; de app kent alleen H264.")
            val a = sporen.firstOrNull { it.soort == "audio" && !it.terug && it.codec in listOf("MPEG4-GENERIC", "PCMU", "PCMA") }
            val kv = r.kies(v, 0)
            a?.let { r.kies(it, 2); klank = Klank(it) }
            r.speel(false)
            val h = H264(v.fmtp["sprop-parameter-sets"])
            r.lees { k, p ->
                if (dicht) return@lees
                if (k == kv) h.pakket(p)?.let { (beeld, _) -> toon(h, beeld) } else klank?.pakket(p, geluidAan)
            }
        } catch (e: Throwable) {
            if (!dicht) hoofd.post { if (!dicht) bijFout(uitleg(e)) }
        } finally {
            r.sluit()
            runCatching { video?.stop() }; runCatching { video?.release() }
            klank?.sluit()
        }
    }

    private val info = MediaCodec.BufferInfo()
    private fun toon(h: H264, beeld: ByteArray) {
        val c = video ?: run {
            val sps = h.sps ?: return; val pps = h.pps ?: return
            val f = MediaFormat.createVideoFormat("video/avc", 640, 480)
            f.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + sps)); f.setByteBuffer("csd-1", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + pps))
            if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            f.setInteger(MediaFormat.KEY_PRIORITY, 0)
            MediaCodec.createDecoderByType("video/avc").also { it.configure(f, vlak, null, 0); it.start(); video = it }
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

/** Stuurt de microfoon naar de deurbel, of alleen [tekst] en sluit dan weer. Eigen verbinding, alleen open tijdens een gesprek: de gong kan stil blijven zolang hij openstaat. */
class Prater(private val o: Opslag, private val tekst: Pcm? = null, private val bijKlaar: () -> Unit, private val bijFout: (String) -> Unit) {
    @Volatile private var r: Rtsp? = null
    @Volatile private var dicht = false
    @Volatile var micAan = true
    private var kanaal = 4

    /** Hoe hard de microfoon je hoort, van 0 tot 1. */
    @Volatile var niveau = 0f
        private set

    /** Wat er naar de deurbel ging, voor de praattest. */
    @Volatile var verslag = ""
        private set

    fun start() = thread(name = "prater") {
        try {
            val (verbinding, s) = try { open(false) } catch (e: RtspFout) { if (e.code == 401 || dicht) throw e; r?.sluit(); open(true) }
            thread(name = "prater-lees") { runCatching { verbinding.lees { _, _ -> } }.onFailure { if (!dicht) { meld(it); dicht = true } } }
            if (tekst != null) zeg(verbinding, s, tekst.naar(s.klok)) else neemOp(verbinding, s)
        } catch (e: Throwable) { if (!dicht) meld(e) } finally { r?.sluit() }
    }

    private fun meld(e: Throwable) = hoofd.post { if (!dicht || r != null) bijFout(uitleg(e)) }

    /** Eerst alleen het praatspoor; weigert de deurbel dat, dan samen met het beeldspoor. */
    private fun open(metBeeld: Boolean): Pair<Rtsp, Spoor> {
        val v = rtsp(o).also { r = it }
        v.verbind()
        val sporen = v.beschrijf(true)
        val s = sporen.firstOrNull { it.terug && it.codec in listOf("PCMU", "PCMA") }
            ?: throw RtspFout("Deze deurbel biedt geen terugpraten aan" + (sporen.firstOrNull { it.terug }?.let { " in een formaat dat de app kent (${it.codec})" } ?: "") + ".")
        if (metBeeld) v.kies(sporen.first { it.soort == "video" }, 0)
        kanaal = v.kies(s, 4)
        v.speel(true)
        return v to s
    }

    private fun zeg(v: Rtsp, s: Spoor, pcm: ShortArray) {
        val n = s.klok / 50; val bron = Random.nextInt(); var nr = Random.nextInt(65536); var tijd = Random.nextInt()
        val stil = 15 // 300 ms stilte vooraf en achteraf, anders valt het begin of eind weg
        val stukken = (pcm.size + n - 1) / n + 2 * stil; val start = System.nanoTime()
        for (k in 0 until stukken) {
            if (dicht) return
            val van = (k - stil) * n
            val data = ByteArray(n) { i -> val x = pcm.getOrElse(van + i) { 0 }; if (s.codec == "PCMU") G711.naarU(x) else G711.naarA(x) }
            v.zend(kanaal, Rtp.maak(s.pt, nr, tijd, bron, k == 0, data))
            nr = (nr + 1) and 0xFFFF; tijd += n
            val wacht = start + (k + 1) * 20_000_000L - System.nanoTime(); if (wacht > 0) Thread.sleep(wacht / 1_000_000, (wacht % 1_000_000).toInt())
        }
        verslag = "$stukken pakketten ${s.codec} op kanaal $kanaal"
        hoofd.post { if (!dicht) { dicht = true; bijKlaar() } }
    }

    @SuppressLint("MissingPermission")
    private fun neemOp(v: Rtsp, s: Spoor) {
        val n = s.klok / 50 // 20 ms
        val min = AudioRecord.getMinBufferSize(s.klok, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, s.klok, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, n * 8))
        if (mic.state != AudioRecord.STATE_INITIALIZED) { mic.release(); throw RtspFout("De microfoon is niet beschikbaar.") }
        val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true } else null
        val ruis = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId)?.apply { enabled = true } else null
        try {
            mic.startRecording()
            hoofd.post { if (!dicht) bijKlaar() }
            val pcm = ShortArray(n); val bron = Random.nextInt(); var nr = Random.nextInt(65536); var tijd = Random.nextInt(); var eerste = true
            while (!dicht) {
                var g = 0
                while (g < n && !dicht) { val x = mic.read(pcm, g, n - g); if (x < 0) throw RtspFout("De microfoon stopte onverwacht."); g += x }
                if (dicht) break
                val aan = micAan
                var top = 0; if (aan) for (x in pcm) top = maxOf(top, kotlin.math.abs(x.toInt()))
                niveau = maxOf(top / 12000f, niveau * .85f).coerceAtMost(1f)
                val data = ByteArray(n) { i -> val x = if (aan) pcm[i] else 0; if (s.codec == "PCMU") G711.naarU(x) else G711.naarA(x) }
                v.zend(kanaal, Rtp.maak(s.pt, nr, tijd, bron, eerste, data))
                nr = (nr + 1) and 0xFFFF; tijd += n; eerste = false
            }
        } finally { echo?.release(); ruis?.release(); runCatching { mic.stop() }; mic.release() }
    }

    fun sluit() { dicht = true; val x = r; r = null; thread { x?.sluit() } }
}
