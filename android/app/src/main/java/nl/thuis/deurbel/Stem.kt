package nl.thuis.deurbel

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Zet een kort antwoord om in spraak, met de stem die op de telefoon staat. Er gaat niets naar internet door deze app. */
class Stem(private val ctx: Context, private val bijKlaar: (Boolean) -> Unit) {
    private val hoofd = Handler(Looper.getMainLooper())
    private val map = File(ctx.cacheDir, "stem").apply { mkdirs() }
    private var dicht = false
    private val tts: TextToSpeech = TextToSpeech(ctx) { s -> hoofd.post { if (!dicht) bijKlaar(s == TextToSpeech.SUCCESS && kies()) } }

    private fun kies() = runCatching { tts.setLanguage(Locale("nl", "NL")) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)

    fun maak(tekst: String, klaar: (Pcm?) -> Unit) {
        val f = File(map, "antwoord.wav")
        fun af(p: Pcm?) { f.delete(); hoofd.post { if (!dicht) klaar(p) } }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = af(runCatching { Pcm.vanWav(f.readBytes()) }.getOrNull())
            @Deprecated("oud") override fun onError(id: String?) = af(null)
        })
        if (tts.synthesizeToFile(tekst, Bundle(), f, "antwoord") != TextToSpeech.SUCCESS) af(null)
    }

    fun sluit() { dicht = true; tts.shutdown() }
}

/** Mono geluid van 16 bits. */
class Pcm(val klok: Int, val monsters: ShortArray) {
    /** Rekent om naar de snelheid van de deurbel. Eerst middelen, anders gaat hoge spraak ruisen. */
    fun naar(doel: Int): ShortArray {
        if (doel == klok || monsters.isEmpty()) return monsters
        val stap = klok.toDouble() / doel
        return ShortArray((monsters.size / stap).toInt()) { i ->
            val a = i * stap
            if (stap > 1) { val b = a.toInt(); val e = minOf(monsters.size, maxOf(b + 1, (a + stap).toInt())); var s = 0; for (k in b until e) s += monsters[k]; (s / (e - b)).toShort() }
            else { val b = a.toInt(); val f = a - b; val n = monsters[minOf(b + 1, monsters.size - 1)]; (monsters[b] * (1 - f) + n * f).toInt().toShort() }
        }
    }

    companion object {
        /** Drie keer twee uitstervende tonen. */
        fun dingdong(klok: Int = 8000) = Pcm(klok, ShortArray(klok * 6) { i ->
            val t = (i % (klok * 2)) / klok.toDouble(); val (f, s) = if (t < .5) 880.0 to t else 698.5 to t - .5
            (Math.sin(2 * Math.PI * f * s) * 14000 * Math.exp(-4 * s)).toInt().toShort()
        })

        fun vanWav(b: ByteArray): Pcm? {
            if (b.size < 44 || String(b, 0, 4) != "RIFF" || String(b, 8, 4) != "WAVE") return null
            val w = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            var i = 12; var klok = 0; var kan = 0; var bits = 0
            while (i + 8 <= b.size) {
                val naam = String(b, i, 4); val n = w.getInt(i + 4); val van = i + 8
                if (naam == "fmt ") { kan = w.getShort(van + 2).toInt(); klok = w.getInt(van + 4); bits = w.getShort(van + 14).toInt() }
                if (naam == "data") {
                    if (bits != 16 || kan < 1 || klok < 1) return null
                    val eind = if (n < 0 || van + n.toLong() > b.size) b.size else van + n
                    return Pcm(klok, ShortArray((eind - van) / (2 * kan)) { k -> w.getShort(van + k * 2 * kan) })
                }
                if (n < 0) return null
                i = van + n + (n and 1)
            }
            return null
        }
    }
}
