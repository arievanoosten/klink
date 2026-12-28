package nl.thuis.deurbel

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

data class Keuze(val id: String, val naam: String, val uitleg: String)

/** Startscherm, koppelen in vier stappen en instellingen. */
class MainActivity : ComponentActivity() {
    private lateinit var o: Opslag
    private var scherm by mutableStateOf("start")
    private var stap by mutableStateOf(1)
    private var bezig by mutableStateOf(false)
    private var fout by mutableStateOf<String?>(null)
    private var inloggen by mutableStateOf(false)
    private var deurbellen by mutableStateOf(listOf<Keuze>())
    private var telefoons by mutableStateOf(listOf<Keuze>())
    private var tik by mutableStateOf(0)
    private var volumes by mutableStateOf(Volumes(null, null))
    private var nieuw by mutableStateOf<Uitgave?>(null)
    private var opgehaald by mutableStateOf<Int?>(null)
    private var gezocht by mutableStateOf(false)
    private val vraagRecht = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tik++ }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        o = Opslag(this)
        if (!o.klaar) scherm = "koppelen"
        // Stil zoeken bij het openen: zonder internet is er gewoon geen updateknop.
        lifecycleScope.launch { try { nieuw = Update.zoek(this@MainActivity) } catch (e: HaFout) { } }
        setContent { Thema { Box(Modifier.fillMaxSize().background(Kleur.email).statusBarsPadding()) {
            when { inloggen -> Inlog(); scherm == "koppelen" -> Koppelen(); scherm == "instellingen" -> Instellingen(); else -> Start() }
        } } }
    }

    override fun onResume() { super.onResume(); tik++ }

    private fun doe(blok: suspend () -> Unit) {
        if (bezig) return
        bezig = true; fout = null
        lifecycleScope.launch {
            try { blok() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                fout = if (e is HaFout) e.message else "Niet bereikbaar. Klopt het adres, en staat buitenshuis je VPN aan?"
            } finally { bezig = false }
        }
    }

    private suspend fun <T> metHa(blok: suspend (Ha) -> T): T { val h = Ha(o); try { h.verbind(); return blok(h) } finally { h.sluit() } }

    private suspend fun zoek() = metHa { h ->
        val ent = h.lijst("config/entity_registry/list").filter { it.isNull("disabled_by") }
        val app = h.lijst("config/device_registry/list").associateBy { it.getString("id") }
        deurbellen = ent.filter { it.getString("entity_id").startsWith("binary_sensor.") && it.optString("translation_key") == "visitor" }.map {
            val a = app[it.optString("device_id")]
            Keuze(it.getString("entity_id"), a?.let { x -> if (x.isNull("name_by_user")) x.optString("name") else x.optString("name_by_user") } ?: it.getString("entity_id"), "Druk op deze bel laat je telefoon rinkelen")
        }
        val n = (h.vraag("get_services") as JSONObject).optJSONObject("notify") ?: JSONObject()
        telefoons = n.keys().asSequence().filter { it.startsWith("mobile_app_") }.sorted()
            .map { Keuze(it, it.removePrefix("mobile_app_").replace('_', ' '), "Home Assistant-app op dit toestel") }.toList()
    }

    private fun recht(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun naarInstelling(actie: String) =
        runCatching { startActivity(Intent(actie, Uri.parse("package:$packageName"))) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }

    @Composable
    private fun Blad(kop: String, boven: String? = null, inhoud: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(24.dp, 28.dp, 24.dp, 18.dp)) {
            boven?.let { Text(it, color = Kleur.opEmail) }
            Kop(kop, 34)
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).background(Color.White).verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(24.dp),
            Arrangement.spacedBy(16.dp)
        ) {
            fout?.let { Text(it, Modifier.fillMaxWidth().background(Kleur.messing, RoundedCornerShape(10.dp)).padding(14.dp), color = Kleur.opMessing, fontWeight = FontWeight(600)) }
            if (boven != null) UpdateKnop() // ook tijdens het koppelen, zodat een fout daarin te verhelpen is
            inhoud()
        }
    }

    @Composable
    private fun Kaart(k: Keuze, aan: Boolean, doe: () -> Unit) = Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (aan) Kleur.vlak else Color.White)
            .border(2.dp, if (aan) Kleur.email else Kleur.rand, RoundedCornerShape(12.dp)).clickable(onClick = doe).padding(16.dp, 14.dp, 16.dp, 10.dp)
    ) {
        Text(k.naam, color = Kleur.inkt, fontSize = 18.sp, fontWeight = FontWeight(700))
        Text(k.uitleg, color = Kleur.inkt, fontSize = 15.sp)
    }

    /** Alleen zichtbaar als er een nieuwere versie is. */
    @Composable
    private fun UpdateKnop() {
        val u = nieuw ?: return
        Update.melding?.let { Text(it, Modifier.fillMaxWidth().background(Kleur.messing, RoundedCornerShape(10.dp)).padding(14.dp), color = Kleur.opMessing, fontWeight = FontWeight(600)) }
        Knop(opgehaald?.let { "Update ophalen, $it%" } ?: "Nieuwe versie installeren", vlak = Kleur.messing, op = Kleur.opMessing, aan = !bezig) {
            if (!packageManager.canRequestPackageInstalls()) {
                fout = "Sta toe dat Klink updates installeert en tik daarna nog eens op de knop."
                naarInstelling(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            } else doe { opgehaald = 0; try { Update.installeer(this@MainActivity, u) { opgehaald = it } } finally { opgehaald = null } }
        }
    }

    @Composable
    private fun Start() = Column(Modifier.fillMaxSize().navigationBarsPadding().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.Bottom)) {
        Column(Modifier.border(3.dp, Color.White, RoundedCornerShape(10.dp)).padding(start = 22.dp, end = 28.dp, top = 18.dp, bottom = 12.dp)) {
            Kop(o.naam, 38); Text("Deurbel is gekoppeld", color = Color.White, fontSize = 17.sp)
        }
        Spacer(Modifier.weight(1f))
        fout?.let { Text(it, color = Kleur.messing, fontWeight = FontWeight(600)) }
        UpdateKnop()
        Knop("Kijk bij de deur", vlak = Color.White, op = Kleur.email, hoogte = 84) { startActivity(OproepActivity.intent(this@MainActivity, "kijken")) }
        Knop("Instellingen", vlak = Color.Transparent, lijn = Color(0xFF7E97CF)) { fout = null; scherm = "instellingen" }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun Inlog() {
        BackHandler { inloggen = false }
        AndroidView({ c ->
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        if (!r.url.toString().startsWith(Ha.terug(o.url))) return false
                        val code = r.url.getQueryParameter("code") ?: return false
                        inloggen = false
                        doe { Ha(o).wisselCode(code); zoek(); stap = 3 }
                        return true
                    }
                }
                loadUrl(Ha.inlogUrl(o.url))
            }
        }, Modifier.fillMaxSize().background(Color.White).navigationBarsPadding().imePadding())
    }

    @Composable
    private fun Koppelen() {
        BackHandler(stap > 1 || o.klaar) { fout = null; if (stap > 1) stap-- else scherm = "instellingen" }
        val b = "Stap $stap van 4"
        when (stap) {
            1 -> Blad("Verbind met je deurbel", b) {
                var adres by remember { mutableStateOf(o.deurbel) }
                var wie by remember { mutableStateOf(o.gebruiker) }
                var ww by remember { mutableStateOf("") }
                var naam by remember { mutableStateOf(o.naam) }
                Text("De app praat rechtstreeks met je Reolink-deurbel. Gebruik de inlog van de deurbel zelf, niet je Reolink-account.", color = Kleur.inkt, fontSize = 17.sp)
                OutlinedTextField(adres, { adres = it }, Modifier.fillMaxWidth(), label = { Text("IP-adres van de deurbel") }, placeholder = { Text("192.168.1.50") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(wie, { wie = it }, Modifier.fillMaxWidth(), label = { Text("Gebruikersnaam") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                OutlinedTextField(ww, { ww = it }, Modifier.fillMaxWidth(), label = { Text("Wachtwoord") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(naam, { naam = it.take(24) }, Modifier.fillMaxWidth(), label = { Text("Naam op het oproepscherm") }, singleLine = true)
                Knop(if (bezig) "Verbinden" else "Verbinden met de deurbel", aan = !bezig) {
                    val h = adres.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
                    if (!Regex("[A-Za-z0-9.-]+").matches(h) || ww.isEmpty()) fout = "Vul het IP-adres en het wachtwoord van de deurbel in."
                    else { o.deurbel = h; o.gebruiker = wie.trim(); o.wachtwoord = ww; o.naam = naam.ifBlank { "Voordeur" }
                        doe { val s = Reolink(o, koppelen = true).koppel(); if ("praten" !in s) throw HaFout("De deurbel werkt, maar biedt geen terugpraten aan ($s)."); stap = 2 } }
                }
            }
            2 -> Blad("Laat je telefoon rinkelen", b) {
                var adres by remember { mutableStateOf(o.url) }
                Text("Home Assistant wekt je telefoon als er wordt aangebeld. Beeld en geluid lopen daar niet langs.", color = Kleur.inkt, fontSize = 17.sp)
                OutlinedTextField(adres, { adres = it }, Modifier.fillMaxWidth(), label = { Text("Adres van Home Assistant") },
                    placeholder = { Text("https://homeassistant.local") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Text("Log in met een beheerder. Dat is nodig om het wekken in te stellen.", color = Kleur.inktZacht)
                Knop(if (bezig) "Even geduld" else "Inloggen", aan = !bezig) {
                    val u = adres.trim().trimEnd('/').let { if ("://" in it) it else "https://$it" }
                    if (!u.startsWith("https://") || Uri.parse(u).host.isNullOrEmpty()) fout = "Gebruik een adres dat met https begint."
                    else { fout = null; o.url = u; inloggen = true }
                }
            }
            3 -> Blad("Welke telefoon is dit?", b) {
                var bel by remember(deurbellen) { mutableStateOf(deurbellen.singleOrNull()) }
                var kies by remember(telefoons) { mutableStateOf(telefoons.firstOrNull { it.id == o.toestel }) }
                if (deurbellen.isEmpty()) Text("Je deurbel staat nog niet in Home Assistant. Voeg hem daar eerst toe met de Reolink-integratie.", color = Kleur.inkt, fontSize = 17.sp)
                if (deurbellen.size > 1) { Text("Kies de deurbel", color = Kleur.inkt, fontWeight = FontWeight(700)); deurbellen.forEach { k -> Kaart(k, k == bel) { bel = k } } }
                Text(if (telefoons.isEmpty()) "Installeer eerst de Home Assistant-app op deze telefoon en log daar in." else "Kies de naam waaronder deze telefoon in Home Assistant staat.", color = Kleur.inkt, fontSize = 17.sp)
                telefoons.forEach { k -> Kaart(k, k == kies) { kies = k } }
                Knop(if (bezig) "Even geduld" else "Dit is mijn telefoon", aan = !bezig && kies != null && bel != null) {
                    doe { o.toestel = kies!!.id; o.knop = bel!!.id; metHa { h -> h.zetAutomation(Oproep.automationId(o), Oproep.automation(o)) }; stap = 4 }
                }
                Knop("Opnieuw zoeken", vlak = Color.White, op = Kleur.email, aan = !bezig) { doe { zoek() } }
            }
            else -> Blad("Proef aanbellen", b) { Rechten(); Proef(); Knop("Klaar", vlak = Color.White, op = Kleur.email, lijn = Kleur.email) { o.klaar = true; fout = null; stap = 1; scherm = "start" } }
        }
    }

    @Composable
    private fun Rechten() {
        tik // opnieuw lezen na terugkeer uit de Android-instellingen
        @Composable
        fun regel(naam: String, waarvoor: String, ok: Boolean, doe: () -> Unit) =
            Kaart(Keuze("", naam, if (ok) "Toegestaan" else waarvoor), ok) { if (!ok) doe() }
        regel("Meldingen", "Tik om toe te staan. Nodig om te rinkelen.", Build.VERSION.SDK_INT < 33 || recht(Manifest.permission.POST_NOTIFICATIONS)) {
            if (Build.VERSION.SDK_INT >= 33) vraagRecht.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        regel("Microfoon", "Tik om toe te staan. Nodig om terug te praten.", recht(Manifest.permission.RECORD_AUDIO)) { vraagRecht.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        regel("Oproep op volledig scherm", "Tik om toe te staan. Voor als je telefoon vergrendeld is.",
            Build.VERSION.SDK_INT < 34 || getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) { if (Build.VERSION.SDK_INT >= 34) naarInstelling(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) }
        regel("Weergeven over andere apps", "Tik om toe te staan. Voor als je de telefoon gebruikt.", Settings.canDrawOverlays(this)) { naarInstelling(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }
    }

    @Composable
    private fun Proef() {
        Text("Vergrendel je telefoon na het tikken. Je krijgt na 10 seconden een oproep, zoals bij een echte bezoeker.", color = Kleur.inkt, fontSize = 17.sp)
        Knop("Stuur een proefoproep", aan = !bezig) {
            doe {
                metHa { h ->
                    val id = h.lijst("config/entity_registry/list").firstOrNull { it.optString("platform") == "automation" && it.optString("unique_id") == Oproep.automationId(o) }
                        ?.getString("entity_id") ?: throw HaFout("De automation voor deze telefoon ontbreekt. Koppel de app opnieuw.")
                    // De wachttijd zit in de automation zelf: een vergrendelde telefoon kan deze app stilzetten.
                    h.dienstLos("automation", "trigger", JSONObject().put("skip_condition", true), id)
                    h.lijst("get_states") // antwoord hierop betekent dat de opdracht binnen is
                }
            }
        }
    }

    @Composable
    private fun Instellingen() {
        BackHandler { fout = null; scherm = "start" }
        LaunchedEffect(Unit) { doe { volumes = Reolink(o).volumes() } }
        Blad("Instellingen") {
            Kop("Wat de bezoeker merkt", 20, Kleur.inkt)
            @Composable
            fun schuif(naam: String, v: Int?, zie: (Int) -> Unit, zet: suspend (Int) -> Volumes) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(naam, color = Kleur.inkt, fontWeight = FontWeight(600))
                    Text(v?.toString() ?: if (bezig) "Ophalen" else "Onbekend", color = Kleur.inkt, fontWeight = FontWeight(600))
                }
                if (v != null) Slider(v.toFloat(), { zie(it.roundToInt()) }, valueRange = 0f..100f, enabled = !bezig, onValueChangeFinished = { doe { volumes = zet(v) } })
            }
            schuif("Spreekvolume", volumes.spreek, { volumes = volumes.copy(spreek = it) }) { Reolink(o).zet(spreek = it) }
            schuif("Geluid van de belknop", volumes.bel, { volumes = volumes.copy(bel = it) }) { Reolink(o).zet(bel = it) }
            Kop("Deze telefoon", 20, Kleur.inkt)
            Rechten()
            Knop("Beltoon kiezen", vlak = Color.White, op = Kleur.email, lijn = Kleur.email) {
                startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, Oproep.KANAAL))
            }
            Proef()
            Kop("Versie", 20, Kleur.inkt)
            Text(Update.versie(this@MainActivity) + when { nieuw != null -> " is geïnstalleerd, ${nieuw!!.versie} is beschikbaar"; gezocht -> " is de nieuwste versie"; else -> "" }, color = Kleur.inkt)
            UpdateKnop()
            if (nieuw == null) Knop("Zoek naar een update", vlak = Color.White, op = Kleur.email, lijn = Kleur.email, aan = !bezig) { doe { nieuw = Update.zoek(this@MainActivity); gezocht = true } }
            Knop("Opnieuw koppelen", vlak = Color.White, op = Kleur.email, lijn = Kleur.email) { fout = null; stap = 1; scherm = "koppelen" }
            Knop("Terug", vlak = Color.White, op = Kleur.email) { fout = null; scherm = "start" }
        }
    }
}
