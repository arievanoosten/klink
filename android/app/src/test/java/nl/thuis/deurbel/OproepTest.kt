package nl.thuis.deurbel

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** De oproep gedraagt zich als een telefoongesprek: rinkelen, stil met een knop, en een gemiste bezoeker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OproepTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val balk = shadowOf(ctx.getSystemService(NotificationManager::class.java))
    private fun rinkelt() = balk.getNotification(Oproep.MELDING) != null
    private fun gemist() = balk.getNotification(Oproep.GEMIST)

    @Test fun `rinkelt door als een telefoongesprek`() {
        Oproep.toon(ctx)
        val n = balk.getNotification(Oproep.MELDING)
        assertEquals(Notification.CATEGORY_CALL, n.category)
        assertTrue(n.flags and Notification.FLAG_INSISTENT != 0); assertNotNull(n.fullScreenIntent)
        assertNull(gemist())
    }

    @Test fun `volumeknop maakt stil en daarna is de bezoeker gemist`() {
        Oproep.toon(ctx)
        val a = Robolectric.buildActivity(OproepActivity::class.java, OproepActivity.intent(ctx, "oproep")).create().get() // zonder venster: de animatie loopt dan niet eindeloos mee
        assertTrue(rinkelt())
        assertTrue(a.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
        assertFalse(rinkelt()); assertFalse(a.isFinishing); assertNull(gemist())
        ShadowLooper.idleMainLooper(Oproep.DUUR_MS + 1000, TimeUnit.MILLISECONDS)
        assertTrue(a.isFinishing); assertEquals("Gemiste bezoeker", shadowOf(gemist()).contentTitle.toString())
    }

    @Test fun `opgenomen bezoeker is niet gemist`() {
        Oproep.toon(ctx); Opslag(ctx).gebeldOpgenomen = true
        GemistOntvanger().onReceive(ctx, Intent()); assertNull(gemist())
    }

    @Test fun `nieuwe bel ruimt de gemiste op`() {
        Oproep.toon(ctx); GemistOntvanger().onReceive(ctx, Intent()); assertNotNull(gemist())
        Oproep.toon(ctx); assertNull(gemist())
    }
}
