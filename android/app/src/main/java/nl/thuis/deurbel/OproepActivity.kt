package nl.thuis.deurbel

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Het oproepscherm en het gesprek. Beeld start meteen; de bezoeker hoort pas iets na Opnemen. */
class OproepActivity : ComponentActivity() {
    companion object {
        fun intent(ctx: Context, modus: String): Intent = Intent(ctx, OproepActivity::class.java)
            .putExtra("modus", modus).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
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
    private var aanpassen by mutableStateOf(false)
    private var vullend by mutableStateOf(false)

    private val stop = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = finishAndRemoveTask() }
    private val verlopen = Runnable { if (!opgenomen) finishAndRemoveTask() }
    private val vraagMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startPraten() else { mic = false; fout = "Zonder microfoon hoort de bezoeker je niet. Sta de microfoon toe bij de app-instellingen." }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        o = Opslag(this)
        ContextCompat.registerReceiver(this, stop, IntentFilter(Oproep.STOP), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent { Thema { Scherm() } }
        leesVolume()
        modus(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); modus(i) }

    private fun modus(i: Intent) {
        if (i.getStringExtra("modus") == "opnemen") neemOp()
        else if (i.getStringExtra("modus") == "kijken") { if (!opgenomen) mic = false; neemOp() }
        else if (!opgenomen) { hoofd.removeCallbacks(verlopen); hoofd.postDelayed(verlopen, Oproep.DUUR_MS) }
    }

    private fun kijken() {
        val v = vlak ?: return
        fout = null; heeftBeeld = false
        kijker?.sluit()
        kijker = Kijker(o, v, { verhouding = it; heeftBeeld = true }, { fout = it; heeftBeeld = false }).also { it.geluidAan = opgenomen && geluid; it.start() }
    }

    private fun opnieuw() { kijken(); leesVolume(); if (opgenomen && prater == null) startPraten() }

    private fun leesVolume() { lifecycleScope.launch {
        try { volume = Reolink(o).volumes().spreek } catch (e: CancellationException) { throw e } catch (e: Exception) { volume = null }
    } }

    private fun zetVolume(v: Int) { lifecycleScope.launch {
        try { volume = Reolink(o).zet(spreek = v).spreek } catch (e: CancellationException) { throw e }
        catch (e: Exception) { fout = "Het volume is niet aangepast."; leesVolume() }
    } }

    private fun neemOp() {
        if (opgenomen) return
        opgenomen = true
        hoofd.removeCallbacks(verlopen)
        Oproep.stil(this)
        val am = getSystemService(AudioManager::class.java)
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { am.setCommunicationDevice(it) }
        } else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = true }
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        kijker?.geluidAan = geluid
        startPraten()
    }

    // Weg uit het gesprek (startscherm, andere app, scherm uit) is ophangen: de microfoon blijft nooit ongemerkt open.
    override fun onStop() { super.onStop(); if (opgenomen && !isChangingConfigurations) finishAndRemoveTask() }

    private fun startPraten() {
        if (prater != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            vraagMic.launch(Manifest.permission.RECORD_AUDIO); return
        }
        pratenKlaar = false
        prater = Prater(o, { pratenKlaar = true }, { prater?.sluit(); prater = null; pratenKlaar = false; fout = it }).also { it.micAan = mic; it.start() }
    }

    override fun onDestroy() {
        hoofd.removeCallbacksAndMessages(null)
        unregisterReceiver(stop)
        Oproep.stil(this)
        prater?.sluit(); kijker?.sluit()
        vlak = null
        val am = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
        super.onDestroy()
    }

    @Composable
    private fun Scherm() = Column(Modifier.fillMaxSize().background(Kleur.email).systemBarsPadding()) {
        if (!opgenomen) {
            Column(Modifier.padding(20.dp).border(3.dp, Color.White, RoundedCornerShape(10.dp)).padding(start = 22.dp, end = 28.dp, top = 18.dp, bottom = 12.dp)) {
                Kop(o.naam, 38)
                Text("Er wordt aangebeld", color = Color.White, fontSize = 17.sp)
            }
        } else Kop(o.naam, 24, m = Modifier.padding(start = 24.dp, top = 18.dp, bottom = 12.dp))

        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().clickable(onClickLabel = "Beeld vergroten of verkleinen") { vullend = !vullend }, Alignment.Center) {
            AndroidView(
                factory = { c -> TextureView(c).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(t: SurfaceTexture, b: Int, h: Int) { vlak = Surface(t); kijken() }
                        override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, b: Int, h: Int) {}
                        override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
                        override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { kijker?.sluit(); kijker = null; vlak = null; return true }
                    }
                } },
                modifier = if (vullend) Modifier.fillMaxHeight().wrapContentWidth(unbounded = true).aspectRatio(verhouding, true) else Modifier.fillMaxWidth().aspectRatio(verhouding)
            )
            if (!heeftBeeld || fout != null) Column(
                Modifier.fillMaxWidth().padding(24.dp).background(Kleur.email, RoundedCornerShape(12.dp)).padding(16.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally
            ) {
                Text(fout ?: "Beeld van de deurbel ophalen", color = Color.White, fontSize = 17.sp, textAlign = TextAlign.Center)
                if (fout != null) Knop("Opnieuw proberen", vlak = Color.White, op = Kleur.email) { opnieuw() }
            }
        }
        if (opgenomen) GesprekPaneel() else Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp), Arrangement.spacedBy(16.dp)) {
            Knop("Niet opnemen", Modifier.weight(1f), Kleur.rood, hoogte = 84) { finishAndRemoveTask() }
            Knop("Opnemen", Modifier.weight(1f), Color.White, Kleur.email, hoogte = 84) { neemOp() }
        }
        if (!opgenomen) Text(
            "De bezoeker hoort je pas als je opneemt.", Modifier.fillMaxWidth().padding(16.dp, 18.dp, 16.dp, 24.dp),
            color = Kleur.opEmail, textAlign = TextAlign.Center
        )
    }

    @Composable
    private fun GesprekPaneel() = Column(Modifier.padding(24.dp, 16.dp, 24.dp, 28.dp), Arrangement.spacedBy(20.dp)) {
        val v = volume
        val slecht = !mic || (v != null && v < 25)
        val op = if (slecht) Kleur.opMessing else Color.White
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (slecht) Kleur.messing else Kleur.emailLicht)
                .clickable(enabled = v != null) { aanpassen = !aanpassen }.padding(16.dp, 11.dp, 16.dp, 8.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        !mic || v == 0 -> "Bezoeker hoort jou niet"
                        !pratenKlaar -> "Praten wordt gestart"
                        slecht -> "Bezoeker hoort je slecht"
                        else -> "Bezoeker kan je horen"
                    }, color = op, fontSize = 17.sp, fontWeight = FontWeight(700)
                )
                Text(if (!mic) "Je microfoon staat uit" else if (v != null) "Spreekvolume $v van 100" else "Spreekvolume onbekend", color = op, fontSize = 15.sp)
            }
            if (v != null) Text(if (aanpassen) "Klaar" else "Aanpassen", color = op, fontWeight = FontWeight(700), textDecoration = TextDecoration.Underline)
        }
        if (aanpassen && v != null) Slider(
            v.toFloat(), { volume = it.roundToInt() }, valueRange = 0f..100f, onValueChangeFinished = { volume?.let { zetVolume(it) } },
            colors = androidx.compose.material3.SliderDefaults.colors(Kleur.messing, Kleur.messing, inactiveTrackColor = Kleur.emailLicht)
        )
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
            Rond(if (mic) "Praten aan" else "Praten uit", if (mic) Color.White else Kleur.emailLicht, if (mic) Kleur.email else Color.White,
                "M12 3a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3zM5 11a7 7 0 0 0 14 0M12 18v3" + if (mic) "" else "M4 3l16 18") {
                mic = !mic; prater?.micAan = mic; if (mic && prater == null) startPraten()
            }
            Rond(if (geluid) "Geluid aan" else "Geluid uit", if (geluid) Color.White else Kleur.emailLicht, if (geluid) Kleur.email else Color.White,
                "M4 9v6h4l5 4V5L8 9z" + if (geluid) "M17 9a4 4 0 0 1 0 6" else "M17 9l5 6M22 9l-5 6") {
                geluid = !geluid; kijker?.geluidAan = geluid
            }
            Rond("Ophangen", Kleur.rood, Color.White, "M3 15c5-6 13-6 18 0l-3 3-4-2v-3a9 9 0 0 0-4 0v3l-4 2z") { finishAndRemoveTask() }
        }
    }

    @Composable
    private fun Rond(naam: String, vlak: Color, op: Color, pad: String, doe: () -> Unit) =
        Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = doe).padding(8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            val p = remember(pad) { PathParser().parsePathString(pad).toPath() }
            Box(Modifier.size(68.dp).background(vlak, CircleShape), Alignment.Center) {
                androidx.compose.foundation.Canvas(Modifier.size(30.dp)) {
                    scale(size.width / 24f, androidx.compose.ui.geometry.Offset.Zero) { drawPath(p, op, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                }
            }
            Text(naam, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight(600))
        }
}
