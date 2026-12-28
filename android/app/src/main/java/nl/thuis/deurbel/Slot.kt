package nl.thuis.deurbel

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Bedient het slot in Home Assistant. Een opdracht gaat hooguit één keer weg en wordt nooit vanzelf herhaald. */
class Slot(private val o: Opslag) {
    private var ha: Ha? = null

    /** Alvast verbinden, zodat een opdracht straks snel gaat. */
    suspend fun bereidVoor() { if (ha?.leeft != true) { ha?.sluit(); ha = null; ha = nieuw() } }

    private suspend fun nieuw() = Ha(o).also { h -> try { h.verbind() } catch (e: Exception) { h.sluit(); throw e } }

    /** Volgt het slot en het deurcontact tot de verbinding wegvalt of [sluit]. */
    suspend fun volg(bijStaat: (String, String) -> Unit, bijWeg: () -> Unit) {
        bereidVoor()
        val h = ha!!
        h.bijStaat = bijStaat; h.bijWeg = bijWeg
        h.vraag("subscribe_entities", "entity_ids" to JSONArray(listOf(o.slot, o.contact).filter { it.isNotEmpty() }))
    }

    private suspend fun stuur(dienst: String, gewenst: List<String>, mislukt: String): Boolean {
        val h = ha?.takeIf { it.leeft } ?: try { nieuw() } catch (e: CancellationException) { throw e } catch (e: Exception) {
            throw HaFout("$mislukt: Home Assistant is niet bereikbaar.")
        }
        ha = h
        try {
            h.vraag("call_service", "domain" to "lock", "service" to dienst, "service_data" to JSONObject(), "target" to JSONObject().put("entity_id", o.slot))
        } catch (e: HaWeigering) { throw HaFout("Het slot weigert: ${e.message}") } catch (e: HaFout) {
            // De opdracht kan al onderweg zijn: dan niet doen alsof er niets is gebeurd.
            throw HaFout("Het slot bevestigt niets. Kijk eerst bij de deur voordat je het nog eens probeert.")
        }
        repeat(16) {
            val s = runCatching { h.staat(o.slot) }.getOrNull()
            if (s in gewenst) return true
            if (s == "jammed") throw HaFout("Het slot klemt. Controleer de deur.")
            delay(500)
        }
        return false
    }

    /** Geeft true als het slot de uitkomst bevestigt, false als de opdracht is aangenomen maar die bevestiging uitblijft. */
    suspend fun open() = stuur("open", listOf("open", "opening"), "De deur is niet geopend")
    suspend fun opSlot() = stuur("lock", listOf("locked"), "De deur is niet op slot gedaan")

    fun sluit() { ha?.apply { bijStaat = null; bijWeg = null; sluit() }; ha = null }
}

/** Wat een scherm over de deur laat zien. [dicht] is leeg zonder deurcontact. */
data class DeurStand(val slot: String? = null, val dicht: Boolean? = null) {
    val opSlot get() = slot == "locked"

    /** In gewone taal, of leeg als er niets bekend is. */
    val zin: String get() {
        val s = when (slot) { "locked" -> "op slot"; "unlocked" -> "niet op slot"; "locking" -> "gaat op slot"; "unlocking" -> "gaat van slot"; "open", "opening" -> "slot is open"; "jammed" -> "het slot klemt"; else -> null }
        val d = when (dicht) { true -> "deur dicht"; false -> "deur staat open"; null -> null }
        return listOfNotNull(d, s).joinToString(", ").replaceFirstChar { it.uppercase() }
    }
}

/** Volgt en bedient de deur voor een scherm. */
class Deur(private val o: Opslag, private val scope: CoroutineScope) {
    private val hoofd = Handler(Looper.getMainLooper())
    private var slot: Slot? = null
    private var werk: Job? = null
    var stand by mutableStateOf(DeurStand())
        private set
    var opening by mutableStateOf(false)
        private set
    var sluit by mutableStateOf(false)
        private set
    var melding by mutableStateOf<String?>(null)

    /** De deur staat nog open: pas na een tweede tik gaat hij toch op slot. */
    var vraagtToch by mutableStateOf(false)
        private set
    val heeftSlot get() = o.slot.isNotEmpty()

    fun begin() {
        if (werk != null || (o.slot.isEmpty() && o.contact.isEmpty()) || o.url.isEmpty()) return
        val s = Slot(o).also { slot = it }
        werk = scope.launch {
            while (true) {
                var weg = false
                try { s.volg({ e, w -> hoofd.post { if (slot === s) pas(e, w) } }, { weg = true }); while (!weg) delay(500) }
                catch (e: CancellationException) { throw e } catch (e: Exception) { }
                stand = DeurStand()
                delay(4_000)
            }
        }
    }

    fun stop() { werk?.cancel(); werk = null; if (!opening && !sluit) slot?.sluit(); slot = null; stand = DeurStand(); vraagtToch = false }

    private fun pas(e: String, w: String) {
        if (e == o.slot) stand = stand.copy(slot = w)
        if (e == o.contact) stand = stand.copy(dicht = when (w) { "off" -> true; "on" -> false; else -> null })
    }

    fun opSlot() {
        if (sluit || opening) return
        if (stand.dicht == false && !vraagtToch) { vraagtToch = true; scope.launch { delay(5_000); vraagtToch = false }; return }
        vraagtToch = false; sluit = true; melding = null
        voer({ if (it.opSlot()) stand = stand.copy(slot = "locked") else melding = "Het slot heeft de opdracht aangenomen, maar meldt niet dat de deur op slot is." }) { sluit = false }
    }

    fun open(klaar: (Boolean) -> Unit) {
        if (opening || sluit) return
        opening = true; melding = null
        voer({ val ja = it.open(); if (!ja) melding = "Het slot heeft de opdracht aangenomen, maar meldt niet dat het open is."; klaar(ja) }, { klaar(false) }) { opening = false }
    }

    private fun voer(doe: suspend (Slot) -> Unit, mis: () -> Unit = {}, af: () -> Unit) {
        // Een lopende opdracht hoort bij de deur, niet bij het scherm: niet afbreken als het scherm stopt met volgen.
        val s = slot ?: Slot(o)
        scope.launch {
            try { doe(s) } catch (e: CancellationException) { throw e }
            catch (e: Exception) { melding = if (e is HaFout) e.message else "Het slot bevestigt niets. Kijk eerst bij de deur."; mis() }
            finally { af(); if (s !== slot) s.sluit() }
        }
    }
}
