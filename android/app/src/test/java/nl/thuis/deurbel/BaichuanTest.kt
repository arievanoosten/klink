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
    private val gezien = mutableListOf<Int>()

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

    /** Vergeleken met openssl (aes-128-cfb), zodat client en nagemaakte deurbel niet samen dezelfde fout maken. */
    @Test fun `versleutelt zoals openssl`() {
        val b = Baichuan.aes(Cipher.ENCRYPT_MODE, "ABCDEF0123456789".toByteArray(), "<?xml version=\"1.0\"?><a>deurbel</a>".toByteArray())
        assertEquals("e4181ff7752e62593d3486305ab3891a4899d7fc1820c65164f04add52224e3d319d0b", b.joinToString("") { "%02x".format(it) })
    }
}
