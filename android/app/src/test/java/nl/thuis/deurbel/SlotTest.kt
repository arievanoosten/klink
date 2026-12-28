package nl.thuis.deurbel

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** De deur: één opdracht, naar het gekozen slot, en eerlijk over de uitkomst. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SlotTest {
    private val srv = MockWebServer()
    private val opdrachten = CopyOnWriteArrayList<JSONObject>()
    private var antwoord: (JSONObject, WebSocket) -> Unit = { m, w -> w.send("""{"id":${m.getInt("id")},"type":"result","success":true,"result":{}}""") }
    private var staat = "open"

    private fun slot(): Slot {
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse = when {
                r.path == "/auth/token" -> MockResponse().setBody("""{"access_token":"a"}""")
                r.path == "/api/states/lock.a" -> MockResponse().setBody("""{"state":"$staat"}""")
                r.path == "/api/websocket" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(w: WebSocket, r: Response) { w.send("""{"type":"auth_required"}""") }
                    override fun onMessage(w: WebSocket, t: String) {
                        val m = JSONObject(t)
                        if (m.getString("type") == "auth") w.send("""{"type":"auth_ok"}""") else { opdrachten += m; antwoord(m, w) }
                    }
                })
                else -> MockResponse().setResponseCode(404)
            }
        }
        srv.start()
        val o = object : Opslag(ApplicationProvider.getApplicationContext<Context>()) { override var verversToken: String? = "r" }
        o.url = srv.url("/").toString().trimEnd('/'); o.slot = "lock.a"
        return Slot(o)
    }

    private fun fout(s: Slot) = runBlocking { try { s.open(); "" } catch (e: HaFout) { e.message!! } }
    @After fun weg() { runCatching { srv.shutdown() } }

    @Test fun opentHetGekozenSlotEenKeer() {
        val s = slot(); assertTrue(runBlocking { s.bereidVoor(); s.open() })
        assertEquals(1, opdrachten.size); val m = opdrachten[0]
        assertEquals("lock.open lock.a", m.getString("domain") + "." + m.getString("service") + " " + m.getJSONObject("target").getString("entity_id"))
    }
    @Test fun voorbereidenStuurtNiets() { runBlocking { slot().bereidVoor() }; assertEquals(0, opdrachten.size) }
    @Test fun zonderBevestigingNietOpenGenoemd() { staat = "unlocked"; assertFalse(runBlocking { slot().open() }); assertEquals(1, opdrachten.size) }
    @Test fun weigeringWordtGemeld() {
        antwoord = { m, w -> w.send("""{"id":${m.getInt("id")},"type":"result","success":false,"error":{"message":"jammed"}}""") }
        assertEquals("Het slot weigert: jammed", fout(slot())); assertEquals(1, opdrachten.size)
    }
    @Test fun wegvallendeVerbindingWordtNietHerhaald() {
        antwoord = { _, w -> w.cancel() }
        assertTrue(fout(slot()).startsWith("Het slot bevestigt niets")); Thread.sleep(500); assertEquals(1, opdrachten.size)
    }
    @Test fun onbereikbaarZegtDatErNietsIsGebeurd() { val s = slot(); srv.shutdown(); assertTrue(fout(s).startsWith("De deur is niet geopend")) }
}
