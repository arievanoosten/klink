package nl.thuis.deurbel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

class RtspTest {
    private val sdp = "v=0\r\ns=x\r\na=control:*\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=fmtp:96 packetization-mode=1;sprop-parameter-sets=Z0IAHg==,aM4=\r\na=control:track1\r\n" +
        "m=audio 0 RTP/AVP 97\r\na=rtpmap:97 MPEG4-GENERIC/16000\r\na=fmtp:97 streamtype=5;mode=AAC-hbr;config=1408;SizeLength=13;IndexLength=3;IndexDeltaLength=3\r\na=control:track2\r\n" +
        "m=audio 0 RTP/AVP 0\r\na=rtpmap:0 PCMU/8000\r\na=sendonly\r\na=control:track3\r\n"

    private fun regel(i: InputStream): String { val o = ByteArrayOutputStream(); while (true) { val b = i.read(); if (b < 0) return ""; if (b == 10) return o.toString().trim(); o.write(b) } }
    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun gesprekMetNagemaakteDeurbel() {
        val srv = ServerSocket(0); val terug = CountDownLatch(1); val afgemeld = CountDownLatch(1); var goed = true; var ontvangen = ByteArray(0)
        val idr = ByteArray(3000) { if (it == 0) 0x65 else it.toByte() }
        thread(isDaemon = true) {
            val s = srv.accept(); val i = s.getInputStream(); val u = s.getOutputStream()
            fun rtp(k: Int, p: ByteArray) = u.write(byteArrayOf('$'.code.toByte(), k.toByte(), (p.size shr 8).toByte(), p.size.toByte()) + p)
            while (true) {
                val b = i.read(); if (b < 0) break
                if (b == '$'.code) { val k = i.read(); val n = (i.read() shl 8) or i.read(); ontvangen = i.readNBytes(n); if (k == 8) terug.countDown(); continue }
                val eerste = b.toChar() + regel(i); val kop = HashMap<String, String>()
                while (true) { val r = regel(i); if (r.isEmpty()) break; kop[r.substringBefore(":").lowercase()] = r.substringAfter(":").trim() }
                val (m, adres) = eerste.split(" "); val c = "CSeq: ${kop["cseq"]}\r\n"
                val auth = kop["authorization"]
                if (auth == null) { u.write("RTSP/1.0 401 Unauthorized\r\n${c}WWW-Authenticate: Digest realm=\"R\", nonce=\"N\"\r\n\r\n".toByteArray()); continue }
                if (!auth.contains("response=\"" + md5(md5("ik:R:ge\"heim".replace("\"", "")) + ":N:" + md5("$m:$adres")) + "\"")) goed = false
                when (m) {
                    "DESCRIBE" -> { if (kop["require"] != Rtsp.TERUGPRATEN) goed = false; u.write("RTSP/1.0 200 OK\r\n${c}Content-Base: rtsp://h/x/\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp".toByteArray()) }
                    "SETUP" -> { if (!adres.startsWith("rtsp://h/x/track")) goed = false; val eigen = if (adres.endsWith("track3")) "Transport: RTP/AVP/TCP;unicast;interleaved=8-9\r\n" else ""; u.write("RTSP/1.0 200 OK\r\n${c}${eigen}Session: 77;timeout=60\r\n\r\n".toByteArray()) }
                    "PLAY" -> {
                        if (kop["session"] != "77") goed = false
                        u.write("RTSP/1.0 200 OK\r\n$c\r\n".toByteArray())
                        // sleutelbeeld in drie stukken (FU-A), daarna een los beeld, een gat en een onbruikbaar beeld
                        rtp(0, Rtp.maak(96, 65535, 0, 1, false, byteArrayOf(0x7C, 0x85.toByte()) + idr.copyOfRange(1, 1001)))
                        rtp(1, ByteArray(8))
                        rtp(0, Rtp.maak(96, 0, 0, 1, false, byteArrayOf(0x7C, 0x05) + idr.copyOfRange(1001, 2001)))
                        rtp(0, Rtp.maak(96, 1, 0, 1, true, byteArrayOf(0x7C, 0x45) + idr.copyOfRange(2001, 3000)))
                        rtp(2, Rtp.maak(97, 5, 0, 2, true, byteArrayOf(0, 32, 0, 24, 0, 16, 1, 2, 3, 4, 5)))
                        rtp(0, Rtp.maak(96, 2, 9, 1, true, byteArrayOf(0x41, 9)))
                        rtp(0, Rtp.maak(96, 4, 18, 1, true, byteArrayOf(0x41, 8)))
                        u.flush()
                    }
                    "TEARDOWN" -> { afgemeld.countDown(); break }
                }
                u.flush()
            }
        }
        val r = Rtsp("127.0.0.1", srv.localPort, "x", "ik", "geheim")
        r.verbind()
        val s = r.beschrijf(true)
        assertEquals(listOf("H264", "MPEG4-GENERIC", "PCMU"), s.map { it.codec }); assertEquals(listOf(false, false, true), s.map { it.terug })
        assertEquals(0, r.kies(s[0], 0)); r.kies(s[1], 2); val praat = r.kies(s[2], 4); assertEquals(8, praat); r.speel(true)
        val h = H264(s[0].fmtp["sprop-parameter-sets"]); val beelden = ArrayList<Pair<ByteArray, Boolean>>(); var aac = listOf<ByteArray>(); val alles = CountDownLatch(5)
        thread(isDaemon = true) { runCatching { r.lees { k, p -> if (k == 0) h.pakket(p)?.let { beelden += it } else aac = Aac.blokken(p, s[1].fmtp); alles.countDown() } } }
        r.zend(praat, Rtp.maak(0, 7, 160, 3, true, byteArrayOf(1, 2, 3)))
        assertTrue(terug.await(3, TimeUnit.SECONDS)); assertTrue(alles.await(3, TimeUnit.SECONDS)); Thread.sleep(200)
        r.sluit()
        assertTrue(afgemeld.await(3, TimeUnit.SECONDS)); assertTrue(goed)
        assertEquals(2, beelden.size); assertTrue(beelden[0].second)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + idr, beelden[0].first); assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x41, 9), beelden[1].first)
        assertEquals(2, aac.size); assertArrayEquals(byteArrayOf(1, 2, 3), aac[0]); assertArrayEquals(byteArrayOf(4, 5), aac[1])
        assertArrayEquals(byteArrayOf(1, 2, 3), ontvangen.copyOfRange(12, 15)); assertEquals(0x67, h.sps!![0].toInt())
    }

    @Test fun g711HeenEnTerug() {
        for (x in -32000..32000 step 37) {
            val u = G711.vanU(G711.naarU(x.toShort())); val a = G711.vanA(G711.naarA(x.toShort()))
            assertTrue("u $x $u", abs(u - x) <= abs(x) / 16 + 40); assertTrue("a $x $a", abs(a - x) <= abs(x) / 16 + 40)
        }
        assertEquals(0xFF.toByte(), G711.naarU(0)); assertEquals(0xD5.toByte(), G711.naarA(0))
    }
}
