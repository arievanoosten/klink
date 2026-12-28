package nl.thuis.deurbel

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KlinkenTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val balk = shadowOf(ctx.getSystemService(NotificationManager::class.java))

    @Test fun `bestaande instellingen blijven bij de eerste klink`() {
        ctx.getSharedPreferences("deurbel", 0).edit().putString("naam", "Voor").putString("deurbel", "10.0.0.5").putInt("stemVolume", 100).putString("toestel", "mobile_app_tel").putBoolean("klaar", true).commit()
        val o = Opslag(ctx)
        assertEquals(listOf(""), Klinken.lijst(ctx)); assertEquals("Voor", o.naam); assertEquals("10.0.0.5", o.deurbel); assertEquals(100, o.stemVolume); assertTrue(o.klaar)
        assertEquals("deurbel_app_tel", Oproep.automationId(o)); assertFalse("klink:" in Oproep.automation(o).toString())
    }

    @Test fun `klinken delen Home Assistant en verder niets`() {
        val a = Opslag(ctx, ""); a.url = "https://ha"; a.toestel = "mobile_app_tel"; a.naam = "Voor"; a.slot = "lock.voor"
        val id = Klinken.nieuwId(ctx); Klinken.voegToe(ctx, id); val b = Opslag(ctx, id)
        assertEquals("https://ha", b.url); assertEquals("Voordeur", b.naam); assertEquals("", b.slot); assertEquals(a.sleutel, b.sleutel)
        b.naam = "Schuur"; b.slot = "lock.schuur"
        assertEquals("Voor", a.naam); assertEquals("lock.voor", a.slot); assertNotEquals(a.foto, b.foto)
        assertEquals("deurbel_app_tel_k2", Oproep.automationId(b)); assertTrue("klink:k2" in Oproep.automation(b).toString())
        Klinken.kies(ctx, id); Klinken.wis(ctx, id)
        assertEquals("", Klinken.gekozen(ctx)); assertEquals("", Opslag(ctx, id).slot); assertEquals("lock.voor", a.slot)
        Klinken.wis(ctx, ""); assertEquals("de laatste blijft staan", "lock.voor", a.slot)
    }

    @Test fun `de eerste klink weghalen laat de tweede en Home Assistant heel`() {
        val a = Opslag(ctx, ""); a.url = "https://ha"; a.naam = "Voor"; Klinken.voegToe(ctx, "k2"); Opslag(ctx, "k2").naam = "Schuur"
        Klinken.wis(ctx, "")
        assertEquals(listOf("k2"), Klinken.lijst(ctx)); assertEquals("Schuur", Opslag(ctx).naam); assertEquals("https://ha", Opslag(ctx).url)
    }

    private fun bel(id: String?, sleutel: String = Opslag(ctx, "").sleutel) = OproepOntvanger().onReceive(ctx, Intent("nl.thuis.deurbel.OPROEP").putExtra("sleutel", sleutel)
        .putExtra("tijd", "t" + System.currentTimeMillis() / 1000).apply { if (id != null) putExtra("klink", id) })

    @Test fun `elke deur rinkelt apart`() {
        Klinken.voegToe(ctx, "k2"); Opslag(ctx, "k2").naam = "Schuur"
        bel("k2"); assertNotNull(balk.getNotification("k2", Oproep.MELDING)); assertNull(balk.getNotification(Oproep.MELDING))
        bel(null); assertNotNull(balk.getNotification(Oproep.MELDING))
        Oproep.stil(ctx, "k2"); assertNull(balk.getNotification("k2", Oproep.MELDING)); assertNotNull(balk.getNotification(Oproep.MELDING))
    }

    @Test fun `verwijderde klink of verkeerde sleutel rinkelt niet`() { bel("k9"); bel(null, "fout"); assertEquals(0, balk.size()) }

    @Test fun `adressen van merken`() {
        val (d, w) = Merk.DAHUA.bron("b1", "Tuin", "192.168.1.51", "admin", "x")!!
        assertEquals("cam/realmonitor?channel=1&subtype=1", d.pad); assertEquals("x", w); assertEquals(d, Bron.uit(d.json()))
        val (a, p) = Merk.ANDER.bron("b1", "Tuin", "rtsp://jan:geh@10.0.0.9:8554/live/2?x=1", "", "")!!
        assertEquals(Bron("b1", "Tuin", "10.0.0.9", 8554, "live/2?x=1", "jan"), a); assertEquals("geh", p)
        assertNull(Merk.ANDER.bron("b1", "", "http://10.0.0.9/", "", "")); assertNull(Merk.DAHUA.bron("b1", "", "10.0.0.9/x y", "", ""))
    }

    @Test fun `H265 in stukken wordt een heel beeld`() {
        val h = H265(null); val k = byteArrayOf(0, 0, 0, 1)
        fun set(t: Int) = byteArrayOf((t shl 1).toByte(), 1, 7)
        assertNull(h.pakket(Rtp.maak(96, 1, 0, 1, true, byteArrayOf(2, 1, 9)))) // eerst een sleutelbeeld nodig
        val sets = (32..34).fold(byteArrayOf(96, 1)) { a, t -> a + byteArrayOf(0, 3) + set(t) } // samengevoegd (AP)
        assertNull(h.pakket(Rtp.maak(96, 2, 9, 1, false, sets)))
        assertNull(h.pakket(Rtp.maak(96, 3, 9, 1, false, byteArrayOf(98, 1, (0x80 or 19).toByte(), 5, 6))))
        val (b, s) = h.pakket(Rtp.maak(96, 4, 9, 1, true, byteArrayOf(98, 1, (0x40 or 19).toByte(), 7, 8)))!!
        assertTrue(s)
        assertArrayEquals(k + set(32) + k + set(33) + k + set(34) + k + byteArrayOf(38, 1, 5, 6, 7, 8), b)
        assertArrayEquals(k + set(32) + k + set(33) + k + set(34), h.vooraf!!.single())
        assertNull(h.pakket(Rtp.maak(96, 6, 18, 1, true, byteArrayOf(2, 1, 9)))) // gat: wachten op het volgende sleutelbeeld
    }
}
