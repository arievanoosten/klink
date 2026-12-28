package nl.thuis.deurbel

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/** Het oproepscherm en het gesprek. Beeld start meteen; de bezoeker hoort pas iets na Opnemen. */
class OproepActivity : ComponentActivity() {
    companion object {
        /** [bron] is het beeld dat groot begint. */
        fun intent(ctx: Context, modus: String, klink: String = Klinken.gekozen(ctx), bron: String = Bron.DEURBEL): Intent = Intent(ctx, OproepActivity::class.java)
            .putExtra("modus", modus).putExtra("klink", klink).putExtra("bron", bron).setData(Uri.parse("klink:$klink")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }

    private lateinit var o: Opslag
    private var kijker: Kijker? = null
    private var prater: Prater? = null
    private var vlak: Surface? = null
    private val hoofd = Handler(Looper.getMainLooper())
    private var opgenomen by mutableStateOf(false)
    private var heeftBeeld by mutableStateOf(false)
    private var verhouding by mutableStateOf(4f / 3f)
    private var pratenKlaar by mutableStateOf(false)
    private var fout by mutableStateOf<String?>(null)
    private var mic by mutableStateOf(true)
    private var geluid by mutableStateOf(true)
    private var volume by mutableStateOf<Int?>(null)
    private var stelt by mutableStateOf(false) // volume wordt net aangepast: dan nog niet waarschuwen
    private var volumeTaak: Job? = null
    private var pratenMis by mutableStateOf(false)
    private var kijkt by mutableStateOf(false)
    private var zelf = false // zelf geopend, er is niet aangebeld
    private var paneel by mutableStateOf(Paneel.GESPREK)
    private var code by mutableStateOf("")
    private lateinit var deur: Deur
    private var sinds by mutableLongStateOf(0L)
    private var ontgrendelt = false
    private var overgeslagen = false
    private var bronnen = listOf<Bron>()
    private var groot by mutableStateOf(Bron.DEURBEL)
    private var gestopt = false

    /** Korte antwoorden zonder op te nemen; alleen als de telefoon een Nederlandse stem heeft. */
    private var stem: Stem? = null
    private var stemKlaar by mutableStateOf(false)
    private var gezegd by mutableStateOf<String?>(null)
    private var bode: Prater? = null
    private var beeldVlak: TextureView? = null
    private var fotoNodig = false

    private val stop = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { if (i.getStringExtra("klink") == o.id) finishAndRemoveTask() } }
    private val verlopen = Runnable { if (!opgenomen) { if (!behandeld) Oproep.gemist(this, o); finishAndRemoveTask() } }
    private var behandeld = false // antwoord gestuurd of deur geopend: dan is het geen gemiste bezoeker
    private var rinkelt = false

    /** Aan-uitknop tijdens het rinkelen: stil, net als bij een telefoongesprek. */
    private val schermUit = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { zwijg() } }

    private fun zwijg(): Boolean = (rinkelt && !opgenomen).also { if (it) { rinkelt = false; Oproep.stil(this, o.id) } }

    override fun onKeyDown(k: Int, e: KeyEvent): Boolean =
        if ((k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_UP) && zwijg()) true else super.onKeyDown(k, e)
    private val vraagMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startPraten() else { mic = false; fout = "Zonder microfoon hoort de bezoeker je niet. Sta de microfoon toe bij de app-instellingen." }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // De klink kan intussen verwijderd zijn, bijvoorbeeld bij een oude melding.
        val id = intent.getStringExtra("klink") ?: ""
        if (id !in Klinken.lijst(this)) { overgeslagen = true; finishAndRemoveTask(); return }
        o = Opslag(this, id)
        bronnen = o.bronnen; groot = intent.getStringExtra("bron")?.takeIf { g -> bronnen.any { it.id == g } } ?: Bron.DEURBEL
        deur = Deur(o, lifecycleScope)
        ContextCompat.registerReceiver(this, stop, IntentFilter(Oproep.STOP), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, schermUit, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent { Thema { Scherm() } }
        leesVolume()
        stem = Stem(this) { stemKlaar = it }
        modus(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (overgeslagen) return
        val id = i.getStringExtra("klink") ?: ""
        if (id == o.id) { modus(i); return }
        // Belt er bij een andere deur iemand aan tijdens een gesprek, dan blijft dat gesprek staan. Opnemen kan via de melding.
        if (opgenomen && i.getStringExtra("modus") == "oproep") return
        if (!opgenomen && rinkelt && !behandeld) Oproep.gemist(this, o)
        setIntent(i); recreate()
    }

    private fun modus(i: Intent) {
        val m = i.getStringExtra("modus")
        if (m != "kijken" && m != "praten" && !o.foto.exists()) fotoNodig = true
        if (m == "opnemen") neemOp()
        else if (m == "praten") { zelf = true; neemOp() }
        else if (m == "kijken") { if (!opgenomen) { mic = false; kijkt = true; zelf = true }; neemOp() }
        else if (!opgenomen) { rinkelt = true; behandeld = false; hoofd.removeCallbacks(verlopen); hoofd.postDelayed(verlopen, Oproep.DUUR_MS) }
    }

    private fun kijken() {
        val v = vlak ?: return
        fout = null; heeftBeeld = false
        kijker?.sluit()
        kijker = Kijker(o, v, { verhouding = it; heeftBeeld = true; bewaarFoto() }, { fout = it; heeftBeeld = false }).also { it.geluidAan = opgenomen && geluid; it.start() }
    }

    private fun opnieuw() { kijken(); leesVolume(); if (opgenomen && !kijkt && prater == null) startPraten() }

    /** Steeds één volumeopdracht tegelijk, zodat een oude uitslag nooit over een nieuwe heen komt. */
    private fun metVolume(aanpassen: Boolean, bijFout: String? = null, blok: suspend (Reolink) -> Int?) {
        val vorige = volumeTaak; stelt = aanpassen
        volumeTaak = lifecycleScope.launch {
            vorige?.cancelAndJoin()
            try { volume = blok(Reolink(o)) } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (bijFout != null) fout = bijFout else volume = null }
            stelt = false
        }
    }

    private fun leesVolume() = metVolume(false) { it.volumes().spreek }

    /** 's Nachts zetten mensen hun deurbel zachter, en dan hoort de bezoeker je ook niet. Daarom bij het praten altijd jouw ingestelde stem. */
    private fun zetHoorbaar() = metVolume(true) { r -> r.volumes().spreek.let { v -> if (v != null && v < o.stemVolume) r.zet(spreek = o.stemVolume).spreek else v } }

    private fun zetVol() { o.stemVolume = 100; metVolume(true, "Het volume is niet aangepast.") { it.zet(spreek = 100).spreek } }

    /** Eén foto van de bezoeker voor het startscherm. Blijft op deze telefoon en wordt bij de volgende bel vervangen. */
    private fun bewaarFoto() {
        if (!fotoNodig) return
        fotoNodig = false
        hoofd.postDelayed({
            val b = runCatching { beeldVlak?.getBitmap(480, 360) }.getOrNull() ?: return@postDelayed
            thread { runCatching { o.foto.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } } }
        }, 900)
    }

    private fun zeg(t: String) {
        gezegd = "$t…"; behandeld = true
        zetHoorbaar()
        Oproep.stil(this, o.id)
        hoofd.removeCallbacks(verlopen); hoofd.postDelayed(verlopen, Oproep.DUUR_MS)
        stem?.maak(t) { p ->
            if (opgenomen) return@maak
            if (p == null) { gezegd = null; fout = "Dit antwoord uitspreken lukte niet."; return@maak }
            bode = Prater(o, p, { bode?.sluit(); bode = null
                gezegd = "Gezegd: $t" + (volume?.takeIf { it < LAAG }?.let { ". Het spreekvolume staat wel laag ($it)." } ?: "")
                hoofd.postDelayed({ gezegd = null }, 4_000)
            }, { bode?.sluit(); bode = null; gezegd = null; fout = it }).also { it.start() }
        } ?: run { gezegd = null }
    }

    private fun naar(p: Paneel) {
        deur.melding = null
        if (p == Paneel.GESPREK || p == Paneel.OPEN) { paneel = p; return }
        val doel = if (paneel == Paneel.GESPREK) { if (o.metCode) Paneel.CODE else Paneel.KLINK } else p
        ontgrendeld {
            code = ('0'..'9').shuffled(java.security.SecureRandom()).take(4).joinToString("")
            paneel = doel
            if (!opgenomen) { Oproep.stil(this, o.id); hoofd.removeCallbacks(verlopen); hoofd.postDelayed(verlopen, 2 * Oproep.DUUR_MS) }
        }
    }

    /** Wie een vergrendelde telefoon vindt, mag wel opnemen maar niet de deur openen: eerst vingerafdruk of toestelcode. */
    private fun ontgrendeld(doe: () -> Unit) {
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) { doe(); return }
        ontgrendelt = true
        fun klaar() { ontgrendelt = false; if (gestopt) finishAndRemoveTask() }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { ontgrendelt = false; doe() }
            override fun onDismissCancelled() = klaar()
            override fun onDismissError() = klaar()
        })
    }

    private fun openDeur() {
        if (getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        deur.open { if (it) behandeld = true; paneel = if (it) Paneel.OPEN else Paneel.GESPREK }
    }

    private fun neemOp() {
        if (opgenomen) return
        opgenomen = true
        sinds = SystemClock.elapsedRealtime()
        if (!zelf) o.gebeldOpgenomen = true
        bode?.sluit(); bode = null; gezegd = null
        hoofd.removeCallbacks(verlopen)
        Oproep.stil(this, o.id)
        val am = getSystemService(AudioManager::class.java)
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { am.setCommunicationDevice(it) }
        } else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = true }
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        kijker?.geluidAan = geluid
        if (!kijkt) startPraten() // alleen kijken laat het praatkanaal van de deurbel met rust
    }

    // Weg uit het gesprek (startscherm, andere app, scherm uit) is ophangen: de microfoon blijft nooit ongemerkt open.
    // Alleen het ontgrendelscherm telt niet mee: dat hoort bij het openen van de deur.
    override fun onStop() { super.onStop(); if (overgeslagen) return; gestopt = true; if (opgenomen && !ontgrendelt && !isChangingConfigurations) finishAndRemoveTask(); if (!ontgrendelt) deur.stop() }

    override fun onStart() { super.onStart(); if (overgeslagen) return; gestopt = false; deur.begin() }

    private fun startPraten() {
        if (prater != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            vraagMic.launch(Manifest.permission.RECORD_AUDIO); return
        }
        pratenKlaar = false; pratenMis = false
        zetHoorbaar()
        prater = Prater(o, null, { pratenKlaar = true }, { prater?.sluit(); prater = null; pratenKlaar = false; pratenMis = true; fout = it }).also { it.micAan = mic; it.start() }
    }

    override fun onDestroy() {
        if (overgeslagen) { super.onDestroy(); return }
        hoofd.removeCallbacksAndMessages(null)
        unregisterReceiver(stop); unregisterReceiver(schermUit)
        Oproep.stil(this, o.id)
        prater?.sluit(); bode?.sluit(); kijker?.sluit(); stem?.sluit(); deur.stop()
        vlak = null
        val am = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
        super.onDestroy()
    }

    @Composable
    private fun Beeld() = AndroidView({ c -> TextureView(c).apply {
        beeldVlak = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, b: Int, h: Int) { vlak = Surface(t); kijken() }
            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, b: Int, h: Int) {}
            override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { kijker?.sluit(); kijker = null; vlak = null; return true }
        }
    } }, Modifier.fillMaxSize())

    @Composable
    private fun Scherm() {
        val wacht = if (heeftBeeld || groot != Bron.DEURBEL) null else "Beeld ophalen"
        BackHandler(paneel != Paneel.GESPREK) { if (!deur.opening) naar(Paneel.GESPREK) }
        // Op een vergrendelde telefoon tonen we niet of de deur op slot is: wie hem vindt, hoeft dat niet te weten.
        val open = !getSystemService(KeyguardManager::class.java).isDeviceLocked
        val knoppen: (@Composable () -> Unit)? = if (!deur.heeftSlot) null else ({ Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!opgenomen) deur.melding?.let { Waarschuwing(it) }
            if (open && deur.stand.zin.isNotEmpty()) Text(deur.stand.zin, Modifier.padding(horizontal = 6.dp), color = Color.White, fontWeight = FontWeight(500))
            DeurKnoppen(if (open) deur.stand else DeurStand(), deur.sluit, deur.vraagtToch, Kleur.veld, deur::opSlot, { naar(Paneel.KLINK) })
        } })
        val extra = bronnen.map { b ->
            val maat = remember(b.id) { mutableFloatStateOf(16f / 9f) }
            BronBeeld(b.id, b.naam, maat.floatValue) { CameraBeeld(o, b) { maat.floatValue = it } }
        }
        val vrij = paneel == Paneel.GESPREK || (opgenomen && paneel != Paneel.OPEN)
        MetBeeld(verhouding, { Beeld() }, extra, groot, { groot = it }, if (opgenomen) 62.dp else 150.dp, vrij) { hoogte -> if (!opgenomen) {
            OproepScherm(o.naam, wacht, fout, if (stemKlaar) ANTWOORDEN else emptyList(), gezegd, knoppen, ::opnieuw, ::zeg, { finishAndRemoveTask() }, ::neemOp)
            DeurOver(paneel, code, deur.opening, "Terug naar de oproep", ::naar, ::openDeur)
        } else {
        var nu by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { while (true) { nu = (SystemClock.elapsedRealtime() - sinds) / 1000; delay(1000) } }
        GesprekScherm(
            o.naam, "%d:%02d".format(nu / 60, nu % 60), hoogte, wacht, fout, paneel, code, knoppen, deur.opening, strook(), mic,
            when { !mic -> "Praten uit"; pratenMis -> "Praten mislukt"; !pratenKlaar -> "Praten start"; else -> "Praten aan" }, geluid,
            ::opnieuw, ::wisselMic, { geluid = !geluid; kijker?.geluidAan = geluid }, { finishAndRemoveTask() }, ::naar, ::openDeur
        )
        } }
    }

    private fun wisselMic() { if (mic && pratenMis) { fout = null; startPraten(); return }; mic = !mic; kijkt = false; prater?.micAan = mic; if (mic && prater == null) startPraten() }

    private fun strook(): Strook? {
        val v = volume
        return when {
            deur.melding != null -> Strook("Let op bij de deur", deur.melding!!, "Oké") { deur.melding = null }
            v != null && v < LAAG && !stelt -> Strook(if (v == 0) "Je stem staat uit" else "Je stem is zacht", "Staat op $v van 100", "Zet op 100", ::zetVol)
            else -> null
        }
    }
}

/** Onder dit spreekvolume is iemand bij de deur slecht te bereiken. */
private const val LAAG = 80
private val ANTWOORDEN = listOf("Ik kom eraan", "Leg het maar neer", "Nu even niet")
