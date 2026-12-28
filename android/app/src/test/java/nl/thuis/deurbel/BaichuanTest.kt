package nl.thuis.deurbel

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** Nagemaakte deurbel op het eigen protocol: controleert de inlog en onthoudt de volumes. */
class BaichuanTest {
    private var spreek = 1
    private var bel = 4
    private val gezien = java.util.Collections.synchronizedList(mutableListOf<Int>())
    private val blokken = java.util.Collections.synchronizedList(mutableListOf<ByteArray>())
    private var bezet = false

    private fun server(ww: String) = ServerSocket(0).also { ss -> thread(isDaemon = true) { while (true) ss.accept().use { s -> runCatching {
        val i = DataInputStream(s.getInputStream()); val uit = s.getOutputStream(); val nonce = "abc123"
        val sleutel = SecretKeySpec(Baichuan.hash("$nonce-$ww").take(16).toByteArray(), "AES")
        fun aes(m: Int, b: ByteArray) = Cipher.getInstance("AES/CFB/NoPadding").run { init(m, sleutel, IvParameterSpec("0123456789abcdef".toByteArray())); doFinal(b) }
        while (true) {
            val k = ByteArray(20).also { i.readFully(it) }
            val kort = k[19].toInt() == 0x65
            val grens = if (kort) 0 else Baichuan.lees(ByteArray(4).also { i.readFully(it) }, 0)
            val b = ByteArray(Baichuan.lees(k, 8)).also { i.readFully(it) }
            val cmd = Baichuan.lees(k, 4); val wie = k[12].toInt() and 255
            gezien += cmd
            fun terug(status: Int, body: ByteArray, nr: ByteArray = k.copyOfRange(12, 16), c: Int = cmd) =
                uit.write(k.copyOf(4) + Baichuan.getal(c) + Baichuan.getal(body.size) + nr + byteArrayOf(status.toByte(), (status shr 8).toByte(), 0, 0) + Baichuan.getal(0) + body)
            if (kort) {
                val body = Baichuan.schuif("<?xml version=\"1.0\"?><body><Encryption><nonce>$nonce</nonce></Encryption></body>".toByteArray(), wie)
                uit.write(k.copyOf(8) + Baichuan.getal(body.size) + k.copyOfRange(12, 16) + byteArrayOf(0x12, 0xdd.toByte(), 0x14, 0x66) + body)
            } else if (cmd == 1) {
                val x = String(Baichuan.schuif(b, wie))
                val goed = Baichuan.waarde(x, "userName") == Baichuan.hash("jan$nonce") && Baichuan.waarde(x, "password") == Baichuan.hash(ww + nonce)
                terug(if (goed) 200 else 401, ByteArray(0))
            } else {
                if (cmd in 264..265) assertTrue("<channelId>0<" in String(aes(Cipher.DECRYPT_MODE, b.copyOf(grens))))
                if (cmd == 10) { terug(200, aes(Cipher.ENCRYPT_MODE, "<?xml version=\"1.0\"?><body><TalkAbility version=\"1.1\"><duplexList><duplex>FDX</duplex></duplexList><audioStreamModeList><audioStreamMode>followVideoStream</audioStreamMode></audioStreamModeList><audioConfigList><audioConfig><priority>0</priority><audioType>adpcm</audioType><sampleRate>16000</sampleRate><samplePrecision>16</samplePrecision><lengthPerEncoder>1024</lengthPerEncoder><soundTrack>mono</soundTrack></audioConfig></audioConfigList></TalkAbility></body>".toByteArray())); continue }
                if (cmd == 201) {
                    val x = String(aes(Cipher.DECRYPT_MODE, b.copyOfRange(grens, b.size)))
                    assertEquals("16000", Baichuan.waarde(x, "sampleRate")); assertEquals("FDX", Baichuan.waarde(x, "duplex"))
                    terug(if (bezet) 422 else 200, ByteArray(0)); continue
                }
                if (cmd == 11) { bezet = false; terug(200, ByteArray(0)); continue }
                if (cmd == 202) {
                    assertEquals("1", Baichuan.waarde(String(aes(Cipher.DECRYPT_MODE, b.copyOf(grens))), "binaryData"))
                    blokken += b.copyOfRange(grens, b.size); terug(200, ByteArray(0)); continue
                }
                // Een melding tussendoor mag het antwoord niet in de war brengen.
                terug(200, ByteArray(3), Baichuan.getal(0), 33)
                if (cmd == 265) {
                    val x = String(aes(Cipher.DECRYPT_MODE, b.copyOfRange(grens, b.size)))
                    assertEquals("7", Baichuan.waarde(x, "volume")) // de rest blijft staan
                    spreek = Baichuan.waarde(x, "talkAndReplyVolume")!!.toInt(); bel = Baichuan.waarde(x, "visitorVolume")!!.toInt()
                }
                terug(200, if (cmd == 264) aes(Cipher.ENCRYPT_MODE, "<?xml version=\"1.0\"?><body><AudioCfg><volume>7</volume><talkAndReplyVolume>$spreek</talkAndReplyVolume><visitorVolume>$bel</visitorVolume></AudioCfg></body>".toByteArray()) else ByteArray(0))
            }
        }
    } } } }

    @Test fun `volumes lezen en aanpassen`() {
        val p = server("geheim").localPort
        Baichuan("127.0.0.1", "jan", "geheim", p).use {
            assertEquals(Volumes(1, 4), it.volumes())
            assertEquals(Volumes(80, 4), it.zet(80, null))
            assertEquals(Volumes(80, 30), it.zet(null, 30))
        }
        assertEquals(2, gezien.last())
    }

    @Test fun `verkeerd wachtwoord geeft een weigering`() {
        val p = server("geheim").localPort
        assertEquals(401, assertThrows(BaichuanWeigering::class.java) { Baichuan("127.0.0.1", "jan", "fout", p).use { it.volumes() } }.status)
    }

    @Test fun `praat in blokken en geeft het kanaal weer vrij`() {
        bezet = true // er stond nog een oud gesprek open
        val b = Baichuan("127.0.0.1", "jan", "geheim", server("geheim").localPort)
        val v = b.beginPraten()
        assertEquals(16000, v.klok); assertEquals(1025, v.stap)
        thread(isDaemon = true) { runCatching { b.leegLezen() } }
        repeat(5) { b.spreek(ByteArray(516) { i -> i.toByte() }) }
        b.klaarMetPraten()
        assertEquals(5, blokken.size)
        // kop: 01wb, twee keer de lengte, 0x0100 en de halve bloklengte; daarna aangevuld tot een veelvoud van 8
        assertEquals("30317762" + "0802" + "0802" + "0001" + "0001", blokken[0].copyOf(12).joinToString("") { "%02x".format(it) })
        assertEquals(12 + 520, blokken[0].size)
        assertEquals(11, gezien.last())
    }

    private fun toon(n: Int) = ShortArray(n) { (9000 * Math.sin(it * 2 * Math.PI * 440 / 16000) + 4000 * Math.sin(it * 2 * Math.PI * 1310 / 16000)).toInt().toShort() }

    @Test fun `adpcm klinkt na uitpakken hetzelfde`() {
        val bron = toon(1025 * 10); val a = Adpcm(); val alles = java.io.ByteArrayOutputStream(); var fout = 0.0; var kracht = 0.0
        for (k in 0 until 10) {
            val blok = bron.copyOfRange(k * 1025, (k + 1) * 1025); val c = a.blok(blok); assertEquals(516, c.size); alles.write(c)
            var v = ((c[0].toInt() and 255) or (c[1].toInt() shl 8)); var s = c[2].toInt(); assertEquals(blok[0].toInt(), v)
            for (i in 1 until 1025) {
                val n = (c[4 + (i - 1) / 2].toInt() shr (4 * ((i - 1) % 2))) and 15
                val d = ((2 * (n and 7) + 1) * Adpcm.STAPPEN[s]) shr 3
                v = (if (n and 8 != 0) v - d else v + d).coerceIn(-32768, 32767); s = (s + Adpcm.VOLGENDE[n and 7]).coerceIn(0, 88)
                if (k > 0) { fout += (v - blok[i]).toDouble().let { it * it }; kracht += blok[i].toDouble().let { it * it } }
            }
        }
        assertTrue("ruis ${fout / kracht}", fout / kracht < .005)
        java.io.File("build/adpcm.bin").writeBytes(alles.toByteArray()) // los na te spelen met ffmpeg
    }

    @Test fun `haalt alleen in tijdens stilte`() {
        val i = Inhalen(); val stil = ShortArray(1025) { 50 }
        repeat(50) { assertFalse(i.overslaan(toon(1025), 16000)) }
        assertFalse((1..4).any { i.overslaan(stil, 16000) }) // kort na een woord niets weglaten
        assertEquals(10, (1..40).count { i.overslaan(stil, 16000) })
        assertFalse(i.overslaan(toon(1025), 16000))
    }

    /** Vergeleken met openssl (aes-128-cfb), zodat client en nagemaakte deurbel niet samen dezelfde fout maken. */
    @Test fun `versleutelt zoals openssl`() {
        val b = Baichuan.aes(Cipher.ENCRYPT_MODE, "ABCDEF0123456789".toByteArray(), "<?xml version=\"1.0\"?><a>deurbel</a>".toByteArray())
        assertEquals("e4181ff7752e62593d3486305ab3891a4899d7fc1820c65164f04add52224e3d319d0b", b.joinToString("") { "%02x".format(it) })
    }
}
