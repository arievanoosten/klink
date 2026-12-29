package nl.thuis.deurbel

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Surface
import android.view.TextureView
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

data class Keuze(val id: String, val naam: String, val uitleg: String)

/** Startscherm, koppelen in vier stappen en instellingen. */
class MainActivity : ComponentActivity() {
    private lateinit var o: Opslag
    private var klinken by mutableStateOf(listOf<Optie>())
    private var bronnen by mutableStateOf(listOf<Bron>())
    private var startBeeld by mutableStateOf(Bron.DEURBEL)
    private var wisVraag by mutableStateOf<String?>(null)
    private var scherm by mutableStateOf("start")
    private var stap by mutableStateOf(1)
    private var bezig by mutableStateOf(false)
    private var fout by mutableStateOf<String?>(null)
    private var inloggen by mutableStateOf(false)
    /** Pas bewaard als het inloggen lukt, zodat een tikfout de werkende koppeling niet stukmaakt. */
    private var inlogAdres by mutableStateOf("")
    private var volumesLezen by mutableStateOf(false)
    private var deurbellen by mutableStateOf(listOf<Keuze>())
    private var telefoons by mutableStateOf(listOf<Keuze>())
    private var sloten by mutableStateOf<List<Keuze>?>(null)
    private var slot by mutableStateOf("")
    private var metCode by mutableStateOf(false)
    private var zichtbaar by mutableStateOf(false)
    private lateinit var deur: Deur
    private var paneel by mutableStateOf(Paneel.GESPREK)
    private var code by mutableStateOf("")
    private var contacten by mutableStateOf<List<Keuze>?>(null)
    private var contact by mutableStateOf("")
    private var praattest by mutableStateOf<String?>(null)
    private var bode: Prater? = null
    private var tik by mutableStateOf(0)
    private var volumes by mutableStateOf(Volumes(null, null))
    private var nieuw by mutableStateOf<Uitgave?>(null)
    private var opgehaald by mutableStateOf<Int?>(null)
    private var gezocht by mutableStateOf(false)
    private val vraagRecht = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tik++ }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        open(vraagt(intent) ?: Klinken.gekozen(this))
        if (!o.klaar) scherm = "koppelen"
        // Stil zoeken bij het openen: zonder internet is er gewoon geen updateknop.
        lifecycleScope.launch { try { nieuw = Update.zoek(this@MainActivity) } catch (e: HaFout) { } }
        setContent { Thema { Box(Modifier.fillMaxSize().background(Kleur.grond)) { key(kenmerk) {
            when { inloggen -> Inlog(); scherm == "koppelen" -> Koppelen(); scherm == "instellingen" -> Instellingen(); scherm == "klink" -> KlinkInstellingen(); scherm == "ha" -> HaInstellingen(); scherm == "camera" -> CameraToevoegen(); else -> Start() }
        } } } }
    }

    /** Alles op dit scherm hoort bij één klink. Dit wisselt naar een andere, of naar een nieuwe die nog gekoppeld wordt. */
    private var kenmerk by mutableStateOf("")
    private fun open(id: String) {
        val liep = ::deur.isInitialized
        if (liep) { deur.stop(); bode?.sluit(); bode = null }
        o = Opslag(this, id); deur = Deur(o, lifecycleScope)
        if (id in Klinken.lijst(this)) Klinken.kies(this, id)
        slot = o.slot; contact = o.contact; metCode = o.metCode; bronnen = o.bronnen; startBeeld = o.startBeeld
        volumes = Volumes(null, null); praattest = null; wisVraag = null; paneel = Paneel.GESPREK; sloten = null; contacten = null
        leesKlinken(); kenmerk = id
        if (liep && zichtbaar) deur.begin()
    }

    private fun leesKlinken() { klinken = Klinken.lijst(this).map { Optie(it, Opslag(this, it).naam, it == o.id) } }

    /** Bezig met een slot of een opdracht: dan niet van deur wisselen, anders komt de uitslag bij de verkeerde. */
    private fun wissel(id: String) { if (id != o.id && !bezig && !deur.opening && !deur.sluit) { fout = null; open(id) } }

    /** De klink van een aangetikte melding. */
    private fun vraagt(i: Intent) = i.getStringExtra("klink")?.takeIf { it in Klinken.lijst(this) }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); vraagt(i)?.let { if (scherm == "start") wissel(it) } }

    private fun nieuweKlink() { fout = null; open(Klinken.nieuwId(this)); stap = 1; scherm = "koppelen" }

    private fun wisKlink() = doe {
        if (o.toestel.isNotEmpty() && o.verversToken != null) metHa { it.wisAutomation(Oproep.automationId(o)) }
        Klinken.wis(this, o.id)
        open(Klinken.gekozen(this)); scherm = "instellingen"
    }

    /** Stopt het koppelen. Een klink die nog niet af is, laat niets achter. */
    private fun stopKoppelen() {
        fout = null
        if (o.id !in Klinken.lijst(this)) { Klinken.wis(this, o.id); open(Klinken.gekozen(this)); scherm = "instellingen" } else scherm = "klink"
    }

    override fun onResume() { super.onResume(); tik++ }
    override fun onStart() { super.onStart(); zichtbaar = true; deur.begin() }
    override fun onStop() { super.onStop(); zichtbaar = false; deur.stop(); bode?.sluit(); bode = null; if (!deur.opening) paneel = Paneel.GESPREK }

    private fun doe(blok: suspend () -> Unit) {
        if (bezig) return
        bezig = true; fout = null
        lifecycleScope.launch {
            try { blok() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                fout = zin(e)
            } finally { bezig = false }
        }
    }

    private fun zin(e: Exception) = if (e is HaFout) e.message else "Niet bereikbaar. Klopt het adres, en staat buitenshuis je VPN aan?"

    private suspend fun <T> metHa(blok: suspend (Ha) -> T): T { val h = Ha(o); try { h.verbind(); return blok(h) } finally { h.sluit() } }

    private suspend fun zoek() = metHa { h ->
        val ent = h.lijst("config/entity_registry/list").filter { it.isNull("disabled_by") }
        val app = h.lijst("config/device_registry/list").associateBy { it.getString("id") }
        deurbellen = ent.filter { it.getString("entity_id").startsWith("binary_sensor.") && it.optString("translation_key") == "visitor" }.map {
            val a = app[it.optString("device_id")]
            Keuze(it.getString("entity_id"), a?.let { x -> if (x.isNull("name_by_user")) x.optString("name") else x.optString("name_by_user") } ?: it.getString("entity_id"), "Deze bel laat je telefoon rinkelen")
        }
        sloten = leesSloten(h)
        val n = (h.vraag("get_services") as JSONObject).optJSONObject("notify") ?: JSONObject()
        telefoons = n.keys().asSequence().filter { it.startsWith("mobile_app_") }.sorted()
            .map { Keuze(it, it.removePrefix("mobile_app_").replace('_', ' '), "Home Assistant-app op dit toestel") }.toList()
    }

    /** Alleen sloten die de deur ook echt open kunnen trekken (functie 1 in Home Assistant). */
    private suspend fun leesSloten(h: Ha) = h.lijst("get_states").filter { it.getString("entity_id").startsWith("lock.") && it.getJSONObject("attributes").optInt("supported_features") and 1 == 1 }
        .map { Keuze(it.getString("entity_id"), it.getJSONObject("attributes").optString("friendly_name", it.getString("entity_id")), "Klink opent de deur met dit slot") }

    private fun kiesSlot(k: Keuze?) { o.slot = k?.id ?: ""; o.slotNaam = k?.naam ?: ""; slot = o.slot; deur.stop(); deur.begin() }

    private suspend fun leesContacten(h: Ha) = h.lijst("get_states").filter { it.getString("entity_id").startsWith("binary_sensor.") && it.getJSONObject("attributes").optString("device_class") in listOf("door", "opening", "garage_door", "window") }
        .map { Keuze(it.getString("entity_id"), it.getJSONObject("attributes").optString("friendly_name", it.getString("entity_id")), when (it.getString("state")) { "on" -> "Nu open"; "off" -> "Nu dicht"; else -> "Nu niet bereikbaar" }) }

    private fun kiesContact(k: Keuze?) { o.contact = k?.id ?: ""; o.contactNaam = k?.naam ?: ""; contact = o.contact; deur.stop(); deur.begin() }

    /** Laat een herkenbaar geluid uit de deurbel komen, zodat je bij de deur hoort of praten werkt. */
    private fun testPraten() = doe {
        praattest = "Het geluid wordt gestuurd…"
        // Lukt het volume niet, dan toch testen: de uitslag zegt dan wat er mis is.
        val stand = try {
            val r = Reolink(o); volumes = r.volumes()
            if ((volumes.spreek ?: 100) < o.stemVolume) volumes = r.zet(spreek = o.stemVolume)
            "met stemvolume ${volumes.spreek ?: "onbekend"}"
        } catch (e: HaFout) { fout = e.message; "maar het stemvolume is niet aangepast" }
        bode?.sluit()
        bode = Prater(o, Pcm.dingdong(), { praattest = "Gestuurd $stand: ${bode?.verslag}. Hoorde je bij de deur drie keer dingdong? Dan werkt praten."; bode?.sluit(); bode = null }, { praattest = it; bode?.sluit(); bode = null }).also { it.start() }
    }

    private fun naar(p: Paneel) {
        if (p == Paneel.KLINK || p == Paneel.CODE) {
            code = ('0'..'9').shuffled(java.security.SecureRandom()).take(4).joinToString("")
            paneel = if (paneel == Paneel.GESPREK && o.metCode) Paneel.CODE else p
        } else paneel = p
    }

    private fun recht(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun naarInstelling(actie: String) =
        runCatching { startActivity(Intent(actie, Uri.parse("package:$packageName"))) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }

    /** Koppelscherm: één vraag bovenaan, het invullen in het witte vlak. */
    @Composable
    private fun Blad(kop: String, uitleg: String, nu: Int, inhoud: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(26.dp, 24.dp, 26.dp, 20.dp).semantics { contentDescription = "Stap $nu van 4" }, Arrangement.spacedBy(7.dp)) {
            repeat(4) { Box(Modifier.weight(1f).height(7.dp).background(if (it < nu) Kleur.koraal else Kleur.veld, CircleShape)) }
        }
        Kop(kop, 36, Modifier.padding(horizontal = 26.dp))
        Text(uitleg, Modifier.padding(26.dp, 10.dp, 26.dp, 22.dp), color = Kleur.zacht, fontSize = 17.sp)
        Column(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(34.dp, 34.dp, 0.dp, 0.dp)).background(Kleur.vlak).verticalScroll(rememberScrollState())
                .navigationBarsPadding().imePadding().padding(18.dp, 22.dp), Arrangement.spacedBy(11.dp)
        ) {
            fout?.let { Waarschuwing(it) }
            UpdateKnop() // ook tijdens het koppelen, zodat een fout daarin te verhelpen is
            inhoud()
        }
    }

    @Composable
    private fun Veld(naam: String, w: String, zet: (String) -> Unit, soort: KeyboardType = KeyboardType.Text, geheim: Boolean = false, voorbeeld: String = "") =
        TextField(w, zet, Modifier.fillMaxWidth(), label = { Text(naam, fontSize = 14.sp) }, placeholder = { Text(voorbeeld, color = Kleur.zacht) }, singleLine = true,
            shape = RoundedCornerShape(20.dp), textStyle = LocalTextStyle.current.copy(fontSize = 18.sp, fontWeight = FontWeight(500)),
            visualTransformation = if (geheim) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = soort),
            colors = TextFieldDefaults.colors(focusedContainerColor = Kleur.veld, unfocusedContainerColor = Kleur.veld, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                focusedTextColor = Kleur.tekst, unfocusedTextColor = Kleur.tekst, focusedLabelColor = Kleur.zacht, unfocusedLabelColor = Kleur.zacht, cursorColor = Kleur.koraal))

    @Composable
    private fun Kaart(k: Keuze, aan: Boolean, doe: () -> Unit) = Regel(k.naam, k.uitleg, aan, Modifier.clip(RoundedCornerShape(20.dp)).background(Kleur.veld).then(if (aan) Modifier.border(1.5.dp, Kleur.koraal, RoundedCornerShape(20.dp)) else Modifier), doe = doe)

    @Composable
    private fun Regel(naam: String, uitleg: String, vink: Boolean, m: Modifier = Modifier, verder: Boolean = false, doe: (() -> Unit)?) = Row(
        m.fillMaxWidth().then(if (doe != null) Modifier.clickable(onClick = doe) else Modifier).padding(18.dp, 15.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) { Text(naam, fontWeight = FontWeight(600)); if (uitleg.isNotEmpty()) Text(uitleg, color = Kleur.zacht, fontSize = 15.sp, lineHeight = 20.sp) }
        if (vink) Icoon(Teken.JA, Modifier.size(24.dp), Kleur.goed, 2.6f)
        if (verder) Icoon(Teken.VERDER, Modifier.size(22.dp), Kleur.zacht)
    }

    @Composable
    private fun Start() {
        var staat by remember { mutableStateOf<String?>("Beeld ophalen") }
        val laatst = remember(tik) { bezoek() }
        BackHandler(paneel != Paneel.GESPREK) { if (!deur.opening) naar(Paneel.GESPREK) }
        val stand = deur.stand
        StartScherm(o.naam, stand.zin.ifEmpty { null } ?: if (staat == null) "Klaar voor bezoek" else if (staat == "Beeld ophalen") "Verbinden met de deurbel" else "Deurbel niet bereikbaar", laatst, nieuw?.let { updateTekst() }, Update.melding ?: deur.melding ?: fout, bezig,
            if (slot.isEmpty()) null else ({ DeurKnoppen(stand, deur.sluit, deur.vraagtToch, Kleur.veld, deur::opSlot, { deur.melding = null; naar(Paneel.KLINK) }) }),
            { bronnen.firstOrNull { it.id == startBeeld }.let { b -> key(b?.id) { LiveBeeld(zichtbaar, staat, b) { staat = it } } } },
            { startActivity(OproepActivity.intent(this, "kijken", o.id, startBeeld)) }, { startActivity(OproepActivity.intent(this, "praten", o.id, startBeeld)) }, { fout = null; scherm = "instellingen" }, ::werkBij,
            klinken, ::wissel, listOf(Optie(Bron.DEURBEL, "Deurbel", bronnen.none { it.id == startBeeld })) + bronnen.map { Optie(it.id, it.naam, it.id == startBeeld) }, { startBeeld = it; o.startBeeld = it })
        DeurOver(paneel, code, deur.opening, "Terug", ::naar) { deur.open { paneel = if (it) Paneel.OPEN else Paneel.GESPREK } }
    }

    private fun bezoek(): Bezoek? {
        val t = o.gebeld.takeIf { it > 0 } ?: return null
        val d = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()); val nl = Locale("nl", "NL")
        val dag = when (ChronoUnit.DAYS.between(d.toLocalDate(), LocalDate.now())) { 0L -> "Vandaag"; 1L -> "Gisteren"; else -> d.format(DateTimeFormatter.ofPattern("d MMMM", nl)) }
        val foto = runCatching { BitmapFactory.decodeFile(o.foto.path)?.asImageBitmap() }.getOrNull()
        return Bezoek(dag + " om " + d.format(DateTimeFormatter.ofPattern("HH:mm", nl)), o.gebeldOpgenomen, foto)
    }

    /** Stil beeld van de deur, alleen zolang dit scherm open is. [staat] is leeg als er beeld is. */
    @Composable
    private fun LiveBeeld(aan: Boolean, staat: String?, bron: Bron?, meld: (String?) -> Unit) = Box(Modifier.fillMaxSize(), Alignment.Center) {
        var vlak by remember { mutableStateOf<Surface?>(null) }
        var maat by remember { mutableFloatStateOf(if (bron == null) 4f / 3f else 16f / 9f) }
        BeeldKader(Modifier.fillMaxSize(), maat, slepen = false) { BeeldVlak { vlak = it } }
        DisposableEffect(vlak, aan) {
            val v = vlak; val k = if (v != null && aan) Kijker(o, v, { maat = it; meld(null) }, { meld(it) }, bron).also { meld("Beeld ophalen"); it.start() } else null
            onDispose { k?.sluit() }
        }
        if (staat != null) Column(Modifier.fillMaxSize().background(Kleur.vlak).padding(30.dp, 24.dp, 30.dp, 70.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icoon(Teken.BEL, Modifier.size(44.dp), Kleur.koraal); Text(staat, color = Kleur.zacht, textAlign = TextAlign.Center)
        }
    }

    private fun updateTekst() = opgehaald?.let { "Update ophalen, $it%" } ?: "Nieuwe versie installeren"

    private fun werkBij() {
        val u = nieuw ?: return
        if (!packageManager.canRequestPackageInstalls()) {
            fout = "Sta toe dat Klink updates installeert en tik daarna nog eens op de knop."
            naarInstelling(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
        } else doe { opgehaald = 0; try { Update.installeer(this, u) { opgehaald = it } } finally { opgehaald = null } }
    }

    /** Alleen zichtbaar als er een nieuwere versie is. */
    @Composable
    private fun UpdateKnop() {
        if (nieuw == null) return
        Update.melding?.let { Waarschuwing(it) }
        Knop(updateTekst(), vlak = Kleur.veld, op = Kleur.koraal, aan = !bezig, doe = ::werkBij)
    }

    private suspend fun ingelogd(code: String) {
        val oud = o.url
        o.url = inlogAdres
        try { Ha(o).wisselCode(code) } catch (e: Exception) { o.url = oud; throw e }
        if (scherm == "koppelen") { zoek(); stap = 3; return }
        scherm = "instellingen"
        deur.stop(); if (zichtbaar) deur.begin()
        // Een ander adres kan een andere Home Assistant zijn: dan moet het wekken daar ook staan.
        if (oud != o.url) metHa { h -> Klinken.lijst(this).map { Opslag(this, it) }.filter { it.toestel.isNotEmpty() && it.knop.isNotEmpty() }.forEach { h.zetAutomation(Oproep.automationId(it), Oproep.automation(it)) } }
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
                        if (!r.url.toString().startsWith(Ha.terug(inlogAdres))) return false
                        val code = r.url.getQueryParameter("code") ?: return false
                        inloggen = false
                        doe { ingelogd(code) }
                        return true
                    }
                }
                loadUrl(Ha.inlogUrl(inlogAdres))
            }
        }, Modifier.fillMaxSize().background(Color.White).statusBarsPadding().navigationBarsPadding().imePadding())
    }

    @Composable
    private fun Koppelen() {
        BackHandler(stap > 1 || o.klaar || o.id !in Klinken.lijst(this)) { fout = null; if (stap > 1) stap-- else stopKoppelen() }
        when (stap) {
            1 -> Blad("Waar is je deurbel?", "Je vindt het adres in de Reolink-app, bij de netwerkinformatie. Log in met de deurbel zelf, niet met je Reolink-account.", 1) {
                var adres by remember { mutableStateOf(o.deurbel) }
                var wie by remember { mutableStateOf(o.gebruiker) }
                var ww by remember { mutableStateOf("") }
                var naam by remember { mutableStateOf(if (o.id in Klinken.lijst(this@MainActivity)) o.naam else "") }
                Veld("IP-adres van de deurbel", adres, { adres = it }, KeyboardType.Uri, voorbeeld = "192.168.1.50")
                Veld("Gebruikersnaam", wie, { wie = it })
                Veld("Wachtwoord", ww, { ww = it }, KeyboardType.Password, true)
                Veld("Naam van deze deur", naam, { naam = it.take(24) }, voorbeeld = "Voordeur")
                Knop(if (bezig) "Verbinden…" else "Verbinden", aan = !bezig) {
                    val h = adres.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
                    if (!Regex("[A-Za-z0-9.-]+").matches(h) || ww.isEmpty()) fout = "Vul het IP-adres en het wachtwoord van de deurbel in."
                    else { o.deurbel = h; o.gebruiker = wie.trim(); o.wachtwoord = ww; o.naam = naam.ifBlank { "Voordeur" }
                        doe { val s = Reolink(o, koppelen = true).koppel(); if ("praten" !in s) throw HaFout("De deurbel werkt, maar biedt geen terugpraten aan ($s).")
                            // Bij een volgende klink is deze telefoon al ingelogd bij Home Assistant.
                            stap = if (o.verversToken == null) 2 else try { zoek(); 3 } catch (e: HaFout) { 2 } } }
                }
            }
            2 -> Blad("Laat je telefoon rinkelen", "Home Assistant wekt je telefoon als er wordt aangebeld, en opent straks de deur. Beeld en geluid lopen er niet langs.", 2) {
                HaVelden()
            }
            3 -> Blad("Welke telefoon is dit?", "Kies de naam waaronder deze telefoon in Home Assistant staat.", 3) {
                var bel by remember(deurbellen) { mutableStateOf(deurbellen.singleOrNull()) }
                var kies by remember(telefoons) { mutableStateOf(telefoons.firstOrNull { it.id == o.toestel }) }
                if (telefoons.isEmpty()) Waarschuwing("Installeer eerst de Home Assistant-app op deze telefoon en log daar in.")
                if (deurbellen.isEmpty()) Waarschuwing("Je deurbel staat nog niet in Home Assistant. Voeg hem daar eerst toe met de Reolink-integratie.")
                telefoons.forEach { k -> Kaart(k, k == kies) { kies = k } }
                if (deurbellen.size > 1) { Kop("Welke deurbel?", 21, Modifier.padding(6.dp, 10.dp, 0.dp, 0.dp)); deurbellen.forEach { k -> Kaart(k, k == bel) { bel = k } } }
                if (!sloten.isNullOrEmpty()) { Kop("Hoort er een slot bij deze deur?", 21, Modifier.padding(6.dp, 10.dp, 0.dp, 0.dp)); SlotKeuze() }
                Knop(if (bezig) "Even geduld…" else "Verder", Modifier.padding(top = 6.dp), aan = !bezig && kies != null && bel != null) {
                    doe { o.toestel = kies!!.id; o.knop = bel!!.id; metHa { h -> h.zetAutomation(Oproep.automationId(o), Oproep.automation(o)) }
                        // Pas nu bestaat een extra klink echt: vanaf hier kan de bel deze telefoon laten rinkelen.
                        if (o.id !in Klinken.lijst(this@MainActivity)) { Klinken.voegToe(this@MainActivity, o.id); Klinken.kies(this@MainActivity, o.id); o.klaar = true }
                        leesKlinken(); stap = 4 }
                }
                TekstKnop("Opnieuw zoeken", aan = !bezig) { doe { zoek() } }
            }
            else -> Blad("Laatste stap: proef aanbellen", "Sta deze vier dingen toe. Vergrendel daarna je telefoon om te horen of hij overgaat.", 4) {
                Rechten(true); Knop("Stuur een proefoproep", aan = !bezig, doe = ::proef)
                Knop("Klaar") { o.klaar = true; fout = null; stap = 1; scherm = "start" }
            }
        }
    }

    @Composable
    private fun HaVelden() {
        var adres by remember { mutableStateOf(inlogAdres.ifEmpty { o.url }) }
        Veld("Adres van Home Assistant", adres, { adres = it }, KeyboardType.Uri, voorbeeld = "https://homeassistant.local")
        Text("Log in met een beheerder. Dat is nodig om het wekken in te stellen.", Modifier.padding(horizontal = 6.dp))
        Knop(if (bezig) "Even geduld…" else "Inloggen", aan = !bezig) {
            val u = adres.trim().trimEnd('/').let { if ("://" in it) it else "https://$it" }
            if (!u.startsWith("https://") || Uri.parse(u).host.isNullOrEmpty()) fout = "Gebruik een adres dat met https begint."
            else { fout = null; inlogAdres = u; inloggen = true }
        }
    }

    @Composable
    private fun SlotKeuze() {
        sloten.orEmpty().forEach { k -> Kaart(k, k.id == slot) { kiesSlot(k) } }
        Kaart(Keuze("", "Geen slot", "Je kunt de deur dan niet met Klink openen"), slot.isEmpty()) { kiesSlot(null) }
    }

    @Composable
    private fun Rechten(los: Boolean) {
        tik // opnieuw lezen na terugkeer uit de Android-instellingen
        @Composable
        fun regel(naam: String, waarvoor: String, ok: Boolean, doe: () -> Unit) =
            Regel(naam, if (ok) "" else waarvoor, ok, if (los) Modifier.clip(RoundedCornerShape(20.dp)).background(if (ok) Kleur.veld else Kleur.geelVlak) else if (ok) Modifier else Modifier.background(Kleur.geelVlak), doe = if (ok) null else doe)
        regel("Meldingen", "Tik om toe te staan. Nodig om te rinkelen.", Build.VERSION.SDK_INT < 33 || recht(Manifest.permission.POST_NOTIFICATIONS)) {
            if (Build.VERSION.SDK_INT >= 33) vraagRecht.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        regel("Microfoon", "Tik om toe te staan. Nodig om terug te praten.", recht(Manifest.permission.RECORD_AUDIO)) { vraagRecht.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        regel("Oproep op volledig scherm", "Tik om toe te staan. Voor als je telefoon vergrendeld is.",
            Build.VERSION.SDK_INT < 34 || getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) { if (Build.VERSION.SDK_INT >= 34) naarInstelling(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) }
        regel("Weergeven over andere apps", "Tik om toe te staan. Voor als je de telefoon gebruikt.", Settings.canDrawOverlays(this)) { naarInstelling(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }
    }

    private fun proef() = doe {
        metHa { h ->
            val id = h.lijst("config/entity_registry/list").firstOrNull { it.optString("platform") == "automation" && it.optString("unique_id") == Oproep.automationId(o) }
                ?.getString("entity_id") ?: throw HaFout("De automation voor deze telefoon ontbreekt. Koppel de app opnieuw.")
            // De wachttijd zit in de automation zelf: een vergrendelde telefoon kan deze app stilzetten.
            h.dienstLos("automation", "trigger", JSONObject().put("skip_condition", true), id)
            h.lijst("get_states") // antwoord hierop betekent dat de opdracht binnen is
        }
    }

    @Composable
    private fun Groep(kop: String, inhoud: @Composable ColumnScope.() -> Unit) {
        Kop(kop, 21, Modifier.padding(6.dp, 24.dp, 0.dp, 10.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Kleur.vlak), content = inhoud)
    }

    @Composable
    private fun Schuif(naam: String, v: Int?, zie: (Int) -> Unit, zet: suspend (Int) -> Volumes) = Column(Modifier.padding(18.dp, 15.dp, 18.dp, 6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(naam, fontWeight = FontWeight(600)); Text(v?.toString() ?: if (volumesLezen) "Ophalen…" else "Onbekend") }
        Slider((v ?: 0).toFloat(), { zie(it.roundToInt()) }, valueRange = 0f..100f, enabled = !bezig && !volumesLezen && v != null, onValueChangeFinished = { v?.let { doe { volumes = zet(it) } } },
            colors = SliderDefaults.colors(Kleur.koraal, Kleur.koraal, inactiveTrackColor = Kleur.veld, disabledThumbColor = Kleur.veld, disabledActiveTrackColor = Kleur.veld, disabledInactiveTrackColor = Kleur.veld))
    }

    /** Een extra beeld bij deze deur. Pas bewaard als de camera echt beeld geeft. */
    @Composable
    private fun CameraToevoegen() {
        BackHandler { fout = null; scherm = "klink" }
        var merk by remember { mutableStateOf<Merk?>(null) }
        var naam by remember { mutableStateOf("") }
        var adres by remember { mutableStateOf("") }
        var wie by remember { mutableStateOf("") }
        var ww by remember { mutableStateOf("") }
        Column(Modifier.fillMaxSize().background(Kleur.grond).verticalScroll(rememberScrollState()).systemBarsPadding().imePadding().padding(18.dp, 20.dp), Arrangement.spacedBy(11.dp)) {
            Terug("klink")
            Kop("Camera toevoegen", 38, Modifier.padding(6.dp, 8.dp, 0.dp, 0.dp))
            Text("Alleen het beeld komt van deze camera. Geluid en praten blijven via de deurbel lopen.", Modifier.padding(6.dp, 0.dp, 6.dp, 8.dp), color = Kleur.zacht, fontSize = 17.sp)
            fout?.let { Waarschuwing(it) }
            Merk.entries.chunked(2).forEach { rij -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(9.dp)) {
                rij.forEach { m -> Text(m.naam, Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(Kleur.vlak).then(if (m == merk) Modifier.border(1.5.dp, Kleur.koraal, RoundedCornerShape(18.dp)) else Modifier)
                    .clickable { merk = m; if (wie.isEmpty()) wie = "admin".takeIf { m == Merk.REOLINK || m == Merk.DAHUA || m == Merk.HIKVISION } ?: "" }.padding(16.dp, 15.dp), fontWeight = FontWeight(600)) }
                if (rij.size == 1) Spacer(Modifier.weight(1f))
            } }
            merk?.let { m ->
                Veld("Naam", naam, { naam = it.take(18) }, voorbeeld = "Oprit")
                if (m == Merk.ANDER) Veld("RTSP-adres", adres, { adres = it }, KeyboardType.Uri, voorbeeld = "rtsp://192.168.1.51:554/stream2")
                else Veld("IP-adres van de camera", adres, { adres = it }, KeyboardType.Uri, voorbeeld = "192.168.1.51")
                Veld("Gebruikersnaam", wie, { wie = it })
                Veld("Wachtwoord", ww, { ww = it }, KeyboardType.Password, true)
                Knop(if (bezig) "Beeld controleren…" else "Controleren en toevoegen", aan = !bezig) {
                    val id = generateSequence(1) { it + 1 }.map { "b$it" }.first { x -> bronnen.none { it.id == x } }
                    val nieuw = m.bron(id, naam.trim().ifEmpty { "Camera" }, adres, wie.trim(), ww)
                    if (nieuw == null) fout = if (m == Merk.ANDER) "Vul een adres in dat met rtsp:// begint." else "Vul het IP-adres van de camera in."
                    else doe { testBron(nieuw.first, nieuw.second); o.voegBronToe(nieuw.first, nieuw.second); bronnen = o.bronnen; scherm = "klink" }
                }
            }
        }
    }

    @Composable
    private fun Terug(naar: String) = Box(Modifier.size(50.dp).clip(CircleShape).background(Kleur.vlak).clickable { fout = null; wisVraag = null; scherm = naar }.semantics { contentDescription = "Terug" }, Alignment.Center) { Icoon(Teken.TERUG) }

    /** Een niveau in de instellingen: terugknop, kop en daaronder de groepen. */
    @Composable
    private fun Niveau(kop: String, terug: String, inhoud: @Composable ColumnScope.() -> Unit) {
        BackHandler { fout = null; wisVraag = null; scherm = terug }
        Column(Modifier.fillMaxSize().background(Kleur.grond).verticalScroll(rememberScrollState()).systemBarsPadding().imePadding().padding(18.dp, 20.dp)) {
            Terug(terug)
            Kop(kop, 38, Modifier.padding(6.dp, 18.dp, 0.dp, 0.dp))
            fout?.let { Waarschuwing(it, Modifier.padding(top = 16.dp)) }
            inhoud()
            Spacer(Modifier.height(20.dp))
        }
    }

    /** Wat voor de hele telefoon geldt. Alles van één deur staat een niveau dieper. */
    @Composable
    private fun Instellingen() = Niveau("Instellingen", "start") {
        if (nieuw != null) { Spacer(Modifier.height(16.dp)); UpdateKnop() }
        Groep("Klinken") {
            klinken.forEach { k -> Regel(k.naam, remember(k) { kort(Opslag(this@MainActivity, k.id)) }, false, verder = true) { wissel(k.id); if (o.id == k.id) { fout = null; scherm = "klink" } } }
            Regel("Klink toevoegen", "Voor een andere deur met een eigen deurbel", false) { if (!bezig) nieuweKlink() }
        }
        Groep("Home Assistant") {
            Regel(if (remember { o.verversToken != null }) "Ingelogd" else "Niet ingelogd", o.url.removePrefix("https://"), false, verder = true) { fout = null; inlogAdres = ""; scherm = "ha" }
        }
        Groep("Deze telefoon") {
            Rechten(false)
            Regel("Beltoon kiezen", "", false) { startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, Oproep.KANAAL)) }
        }
        Groep("App") {
            Regel("Zoek naar een update", "Versie " + Update.versie(this@MainActivity) + when { nieuw != null -> ", ${nieuw!!.versie} is beschikbaar"; gezocht -> " is de nieuwste"; else -> "" }, gezocht && nieuw == null) {
                doe { nieuw = Update.zoek(this@MainActivity); gezocht = true }
            }
        }
    }

    private fun kort(k: Opslag): String {
        val n = k.bronnen.size
        return k.slotNaam.ifEmpty { "Geen slot" } + when (n) { 0 -> ""; 1 -> ", 1 extra camera"; else -> ", $n extra camera's" }
    }

    @Composable
    private fun HaInstellingen() = Niveau("Home Assistant", "instellingen") {
        Text("Geldt voor alle klinken op deze telefoon.", Modifier.padding(6.dp, 10.dp, 6.dp, 18.dp), color = Kleur.zacht, fontSize = 17.sp)
        Column(verticalArrangement = Arrangement.spacedBy(11.dp)) { HaVelden() }
    }

    /** Alles van één deur. */
    @Composable
    private fun KlinkInstellingen() {
        // Hoort bij dit scherm en stopt ermee: een deurbel die niet antwoordt, houdt de rest van de instellingen dan niet op.
        LaunchedEffect(Unit) {
            volumesLezen = true
            try { volumes = Reolink(o).volumes() } catch (e: CancellationException) { throw e } catch (e: Exception) { fout = zin(e) } finally { volumesLezen = false }
        }
        var kiest by remember { mutableStateOf(false) }
        var kiestContact by remember { mutableStateOf(false) }
        Niveau(o.naam, "instellingen") {
            Groep("Wat de bezoeker merkt") {
                Schuif("Jouw stem", volumes.spreek, { volumes = volumes.copy(spreek = it) }) { o.stemVolume = it; Reolink(o).zet(spreek = it) }
                Schuif("Geluid van de belknop", volumes.bel, { volumes = volumes.copy(bel = it) }) { Reolink(o).zet(bel = it) }
                Regel("Praten testen", praattest ?: "Laat drie keer dingdong uit de deurbel komen. Ga zelf bij de deur luisteren.", false) { testPraten() }
            }
            Groep("Beeld") {
                Regel("Deurbel", "Geluid en praten lopen altijd via de deurbel", true, doe = null)
                bronnen.forEach { b ->
                    val weg = wisVraag == "bron" + b.id
                    Regel(b.naam, if (weg) "Tik nog eens om deze camera te verwijderen" else "Camera op ${b.host}", !weg, if (weg) Modifier.background(Kleur.geelVlak) else Modifier) {
                        if (weg) { o.wisBron(b); bronnen = o.bronnen; startBeeld = o.startBeeld; wisVraag = null } else wisVraag = "bron" + b.id
                    }
                }
                if (bronnen.size < Bron.MEEST) Regel("Camera toevoegen", "Nog een beeld bij deze deur", false) { fout = null; wisVraag = null; scherm = "camera" }
            }
            Groep("De deur") {
                Regel("Slot", if (slot.isEmpty()) "Nog geen slot gekozen. Tik om er een te kiezen." else o.slotNaam, slot.isNotEmpty()) { kiest = !kiest; if (kiest) doe { sloten = metHa { leesSloten(it) } } }
                if (kiest) Column(Modifier.padding(12.dp, 0.dp, 12.dp, 14.dp), Arrangement.spacedBy(8.dp)) {
                    if (sloten == null || bezig) Text("Sloten zoeken in Home Assistant…", Modifier.padding(8.dp))
                    else { if (sloten!!.isEmpty()) Waarschuwing("Er staat geen slot in Home Assistant dat de deur kan openen."); SlotKeuze() }
                }
                Regel("Deurcontact", if (contact.isEmpty()) "Laat zien of de deur dicht zit. Tik om er een te kiezen." else o.contactNaam, contact.isNotEmpty()) { kiestContact = !kiestContact; if (kiestContact) doe { contacten = metHa { leesContacten(it) } } }
                if (kiestContact) Column(Modifier.padding(12.dp, 0.dp, 12.dp, 14.dp), Arrangement.spacedBy(8.dp)) {
                    if (contacten == null || bezig) Text("Deurcontacten zoeken in Home Assistant…", Modifier.padding(8.dp))
                    else {
                        if (contacten!!.isEmpty()) Waarschuwing("Er staat nog geen deurcontact in Home Assistant.")
                        contacten!!.forEach { k -> Kaart(k, k.id == contact) { kiesContact(k) } }
                        Kaart(Keuze("", "Geen deurcontact", ""), contact.isEmpty()) { kiesContact(null) }
                    }
                }
                if (slot.isNotEmpty()) {
                    Regel("Openen met de klink", "Omlaag duwen en even vasthouden", !metCode) { metCode = false; o.metCode = false }
                    Regel("Openen met een code", "Vier cijfers overtypen die in beeld staan", metCode) { metCode = true; o.metCode = true }
                }
            }
            Groep("Deze klink") {
                Regel("Proefoproep", "Vergrendel je telefoon na het tikken. Hij gaat na 10 seconden over.", false) { proef() }
                Regel("Deurbel opnieuw koppelen", "", false) { if (!bezig) { fout = null; stap = 1; scherm = "koppelen" } }
                if (klinken.size > 1) {
                    val weg = wisVraag == "klink"
                    Regel("${o.naam} verwijderen", if (weg) "Tik nog eens om deze klink van je telefoon te halen" else "", false, if (weg) Modifier.background(Kleur.geelVlak) else Modifier) { if (weg) wisKlink() else wisVraag = "klink" }
                }
            }
        }
    }
}
