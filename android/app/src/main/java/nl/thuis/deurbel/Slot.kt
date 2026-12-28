package nl.thuis.deurbel

import kotlinx.coroutines.delay
import org.json.JSONObject

/** Opent de deur met een slot in Home Assistant. De opdracht gaat hooguit één keer weg en wordt nooit vanzelf herhaald. */
class Slot(private val o: Opslag) {
    private var ha: Ha? = null

    /** Alvast verbinden, zodat het openen zelf snel gaat. Lukt dat niet, dan proberen we het bij het openen nog eens. */
    suspend fun bereidVoor() { if (ha == null) ha = nieuw() }

    private suspend fun nieuw() = Ha(o).also { h -> try { h.verbind() } catch (e: Exception) { h.sluit(); throw e } }

    /** Geeft true als het slot bevestigt dat het open is, false als de opdracht wel is aangenomen maar die bevestiging uitblijft. */
    suspend fun open(): Boolean {
        val h = ha?.takeIf { it.leeft } ?: try { nieuw() } catch (e: Exception) {
            throw HaFout("De deur is niet geopend: Home Assistant is niet bereikbaar.")
        }
        ha = h
        try {
            h.vraag("call_service", "domain" to "lock", "service" to "open", "service_data" to JSONObject(), "target" to JSONObject().put("entity_id", o.slot))
        } catch (e: HaWeigering) { throw HaFout("Het slot weigert: ${e.message}") } catch (e: HaFout) {
            // De opdracht kan al onderweg zijn: dan niet doen alsof er niets is gebeurd.
            throw HaFout("Het slot bevestigt niets. Kijk eerst of de deur open is voordat je het nog eens probeert.")
        }
        repeat(12) {
            if (runCatching { h.staat(o.slot) }.getOrNull() in listOf("open", "opening")) return true
            delay(500)
        }
        return false
    }

    fun sluit() { ha?.sluit(); ha = null }
}
