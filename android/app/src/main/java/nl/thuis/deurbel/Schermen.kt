package nl.thuis.deurbel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/** De laatste keer dat er werd aangebeld. */
data class Bezoek(val wanneer: String, val opgenomen: Boolean, val foto: ImageBitmap?)

enum class Paneel { GESPREK, KLINK, CODE, OPEN }

/** Kijken door de deur uit het icoon. */
@Composable
fun DeurRaam(m: Modifier, beeld: @Composable () -> Unit) = BoxWithConstraints(m.aspectRatio(42f / 60f)) {
    val e = maxWidth / 42f
    Box(Modifier.padding(e * 2f).fillMaxSize().drawBehind {
        val p = deurPad(size); val b = e.toPx()
        translate(0f, b * 1.6f) { drawPath(p, Color(0x66000000), style = Stroke(b * 3.6f, join = StrokeJoin.Round)) }
        drawPath(p, Kleur.veld, style = Stroke(b * 3.4f, join = StrokeJoin.Round)); drawPath(p, Kleur.veld)
    }) {
        Box(Modifier.fillMaxSize().clip(DeurVorm).background(Kleur.vlak)) { beeld() }
        Canvas(Modifier.fillMaxSize()) {
            val b = e.toPx(); fun o(x: Float, y: Float) = Offset((x - 35) * b, (y - 27) * b)
            drawCircle(Color.White, 2.5f * b, o(68.8f, 62f))
            drawPath(Path().apply { o(68.8f, 62f).let { moveTo(it.x, it.y) }; o(63.2f, 62f).let { lineTo(it.x, it.y) }
                val c = o(61.4f, 62f); val d = o(61f, 63.6f); quadraticTo(c.x, c.y, d.x, d.y) }, Color.White, style = Stroke(2.4f * b, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Op slot doen (één tik) en openen (via de deurklink). [vlak] is de achtergrond van de gewone knop. */
@Composable
fun DeurKnoppen(d: DeurStand, bezig: Boolean, toch: Boolean, vlak: Color, opSlot: () -> Unit, openen: () -> Unit, m: Modifier = Modifier) = Row(m.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
    @Composable
    fun tegel(kop: String, icoon: String, vlak: Color, op: Color, doe: (() -> Unit)?) = Row(
        Modifier.weight(1f).fillMaxHeight().heightIn(min = 58.dp).clip(RoundedCornerShape(22.dp)).background(vlak).then(if (doe != null) Modifier.clickable(onClick = doe) else Modifier).padding(12.dp, 10.dp),
        Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
    ) { Icoon(icoon, Modifier.size(25.dp), op); Kop(kop, 18, kleur = op) }
    when {
        bezig -> tegel("Gaat op slot…", Teken.SLOT, vlak, Kleur.tekst, null)
        toch -> tegel("Toch op slot?", Teken.SLOT, Kleur.geel, Kleur.grond, opSlot)
        d.opSlot -> tegel("Op slot", Teken.JA, vlak, Kleur.goed, null)
        else -> tegel("Afsluiten", Teken.SLOT_OPEN, vlak, Kleur.tekst, opSlot)
    }
    tegel("Openen", Teken.KLINK, Kleur.koraal, Kleur.grond, openen)
}

/** Het vlak met de deurklink of de code, onderaan elk scherm waar de deur open kan. */
@Composable
fun DeurPaneel(paneel: Paneel, code: String, opening: Boolean, naar: (Paneel) -> Unit, open: () -> Unit, m: Modifier = Modifier) = Column(
    m.fillMaxWidth().background(Kleur.vlak, RoundedCornerShape(34.dp, 34.dp, 0.dp, 0.dp)).pointerInput(Unit) {}.navigationBarsPadding().padding(22.dp, 24.dp, 22.dp, 12.dp), horizontalAlignment = Alignment.CenterHorizontally
) {
    if (paneel == Paneel.KLINK) Klinken(opening, open) else Code(code, opening, open)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.SpaceBetween) {
        TekstKnop("Terug", aan = !opening) { naar(Paneel.GESPREK) }
        TekstKnop(if (paneel == Paneel.KLINK) "Liever een code" else "Liever de klink", aan = !opening) { naar(if (paneel == Paneel.KLINK) Paneel.CODE else Paneel.KLINK) }
    }
}

/** Legt het openen van de deur over een ander scherm heen. */
@Composable
fun DeurOver(paneel: Paneel, code: String, opening: Boolean, terugNaar: String, naar: (Paneel) -> Unit, open: () -> Unit) {
    if (paneel == Paneel.KLINK || paneel == Paneel.CODE) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)).clickable(null, null) { if (!opening) naar(Paneel.GESPREK) }, Alignment.BottomCenter) {
        DeurPaneel(paneel, code, opening, naar, open)
    }
    if (paneel == Paneel.OPEN) OpenScherm(terugNaar) { naar(Paneel.GESPREK) }
}

@Composable
fun StartScherm(
    naam: String, status: String, laatst: Bezoek?, update: String?, fout: String?, bezig: Boolean,
    deur: (@Composable () -> Unit)?, beeld: @Composable () -> Unit, kijk: () -> Unit, praat: () -> Unit, instellingen: () -> Unit, werkBij: () -> Unit,
    klinken: List<Optie> = emptyList(), wissel: (String) -> Unit = {}, bronnen: List<Optie> = emptyList(), kiesBron: (String) -> Unit = {},
) = Column(Modifier.fillMaxSize().background(Kleur.grond).systemBarsPadding()) {
    Row(Modifier.fillMaxWidth().padding(26.dp, 22.dp, 20.dp, 0.dp), Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) { if (klinken.size > 1) Klinknamen(klinken, wissel) else Kop(naam, 42); Text(status, color = Kleur.zacht, fontWeight = FontWeight(500)) }
        Box(Modifier.size(50.dp).clip(CircleShape).background(Kleur.vlak).clickable(onClick = instellingen).semantics { contentDescription = "Instellingen" }, Alignment.Center) { Icoon(Teken.TAND) }
    }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 14.dp), Alignment.Center) {
        val b = minOf(maxWidth * .76f, maxHeight * 42f / 60f)
        DeurRaam(Modifier.width(b).clickable(null, null, onClick = kijk), beeld)
    }
    if (bronnen.size > 1) Row(Modifier.align(Alignment.CenterHorizontally).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        bronnen.forEach { b -> Text(b.naam, Modifier.clip(CircleShape).background(if (b.aan) Kleur.lijn else Kleur.vlak).clickable(role = Role.Tab) { kiesBron(b.id) }.padding(16.dp, 11.dp),
            color = if (b.aan) Kleur.tekst else Kleur.zacht, fontSize = 15.sp, fontWeight = FontWeight(600)) }
    }
    Column(Modifier.padding(12.dp).fillMaxWidth().background(Kleur.vlak, RoundedCornerShape(32.dp)).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        fout?.let { Waarschuwing(it) }
        update?.let { Knop(it, vlak = Kleur.veld, op = Kleur.koraal, aan = !bezig, doe = werkBij) }
        deur?.invoke()
        Knop("Praten met de bezoeker", icoon = Teken.MIC, doe = praat)
        if (laatst != null) Row(Modifier.fillMaxWidth().padding(4.dp, 2.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
            Box(Modifier.size(54.dp).clip(RoundedCornerShape(16.dp)).background(Kleur.veld), Alignment.Center) {
                if (laatst.foto != null) Image(laatst.foto, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icoon(Teken.BEL)
            }
            Column { Text(laatst.wanneer, fontWeight = FontWeight(600)); Text(if (laatst.opgenomen) "Aangebeld en opgenomen" else "Aangebeld, niet opgenomen", color = Kleur.zacht) }
        }
    }
}

data class Optie(val id: String, val naam: String, val aan: Boolean)

/** Alle deuren naast elkaar; de gekozen deur licht op. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Klinknamen(l: List<Optie>, wissel: (String) -> Unit) {
    val rol = rememberScrollState()
    Row(Modifier.horizontalScroll(rol), Arrangement.spacedBy(20.dp)) {
        l.forEach { k ->
            val zie = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            LaunchedEffect(k.aan) { if (k.aan) zie.bringIntoView() }
            Kop(k.naam, 36, Modifier.bringIntoViewRequester(zie).clickable(null, null, role = Role.Tab) { wissel(k.id) }, if (k.aan) Kleur.tekst else Kleur.zacht.copy(alpha = .65f))
        }
    }
}

/** Vult het vlak met het camerabeeld. Slepen laat de zijkanten zien, tikken het hele beeld. */
@Composable
fun BeeldKader(m: Modifier, verhouding: Float, slepen: Boolean = true, beeld: @Composable () -> Unit) {
    var heel by remember { mutableStateOf(false) }
    var schuif by remember { mutableFloatStateOf(0f) }
    val ruimte = remember { floatArrayOf(0f) } // hoeveel er links en rechts buiten beeld valt
    val gebaar = if (!slepen) Modifier else Modifier.pointerInput(Unit) { detectHorizontalDragGestures { _, d -> schuif = (schuif + d).coerceIn(-ruimte[0], ruimte[0]) } }
        .clickable(null, null, onClickLabel = "Heel beeld of vullend") { heel = !heel; schuif = 0f }
    Box(m.clipToBounds().background(Kleur.grond).then(gebaar)) {
        Box(Modifier.layout { inhoud, c ->
            val breed = if (heel && slepen) c.maxWidth.toFloat() else maxOf(c.maxWidth.toFloat(), c.maxHeight * verhouding)
            ruimte[0] = (breed - c.maxWidth) / 2
            val b = breed.roundToInt(); val h = (breed / verhouding).roundToInt()
            val p = inhoud.measure(androidx.compose.ui.unit.Constraints.fixed(b, h))
            val x = if (slepen) schuif.coerceIn(-ruimte[0], ruimte[0]) else 0f
            layout(c.maxWidth, c.maxHeight) { p.place(((c.maxWidth - b) / 2f + x).roundToInt(), (c.maxHeight - h) / 2) }
        }) { beeld() }
    }
}

private val KLEIN_HOOG = 72.dp

/** Plek van een klein beeld. Verborgen beelden schuiven onder het grote beeld: zo blijven ze lopen. */
private fun BoxScope.kleinVak(plek: Int, boven: Dp, zichtbaar: Boolean, doe: () -> Unit): Modifier {
    val vorm = RoundedCornerShape(16.dp)
    return Modifier.zIndex(if (zichtbaar) 2f else -1f).align(Alignment.TopEnd).padding(top = boven + (KLEIN_HOOG + 10.dp) * plek, end = 16.dp)
        .size(108.dp, KLEIN_HOOG).clip(vorm).border(1.5.dp, Kleur.lijn, vorm).clickable(null, null, zichtbaar, onClickLabel = "Groot tonen", onClick = doe)
}

@Composable
private fun Melding(t: String?, knop: String?, doe: () -> Unit) {
    if (t != null) Column(Modifier.padding(28.dp).background(Kleur.vlak, RoundedCornerShape(26.dp)).padding(20.dp, 18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        Text(t, textAlign = TextAlign.Center, fontWeight = FontWeight(500)); if (knop != null) Knop(knop, hoogte = 52.dp, doe = doe)
    }
}

/** Een extra beeld naast dat van de deurbel. */
class BronBeeld(val id: String, val naam: String, val verhouding: Float, val beeld: @Composable () -> Unit)

/**
 * Eén beeldvlak onder zowel de oproep als het gesprek, zodat het beeld bij het opnemen gewoon doorloopt. Extra beelden staan klein
 * rechts, vanaf [boven]; tikken maakt ze groot. Alle beelden blijven lopen, dus wisselen gaat direct en het geluid van de deurbel hapert niet.
 */
@Composable
fun MetBeeld(
    verhouding: Float, beeld: @Composable () -> Unit, extra: List<BronBeeld> = emptyList(), groot: String = Bron.DEURBEL, kies: (String) -> Unit = {},
    boven: Dp = 0.dp, klein: Boolean = true, inhoud: @Composable (hoogte: (Int) -> Unit) -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize().background(Kleur.grond)) {
    var px by remember { mutableIntStateOf(0) }
    val h = with(LocalDensity.current) { if (px > 0) px.toDp() else maxHeight * .74f }
    val alle = listOf(BronBeeld(Bron.DEURBEL, "Deurbel", verhouding, beeld)) + extra
    val hoofd = alle.firstOrNull { it.id == groot } ?: alle[0]
    val balk = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    alle.forEach { b -> key(b.id) {
        val plek = alle.filter { it !== hoofd }.indexOf(b)
        val tik = { kies(b.id) } // buiten de if, anders begint het beeld opnieuw bij het wisselen
        Box(if (plek < 0) Modifier.fillMaxWidth().height(h) else kleinVak(plek, balk + boven, klein, tik)) {
            BeeldKader(Modifier.fillMaxSize(), b.verhouding, plek < 0, b.beeld)
            if (plek >= 0) Text(b.naam, Modifier.align(Alignment.BottomStart).padding(6.dp).background(Kleur.grond.copy(alpha = .75f), RoundedCornerShape(8.dp)).padding(7.dp, 1.dp), color = Color.White, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1)
        }
    } }
    Box(Modifier.zIndex(1f).fillMaxSize()) { inhoud { px = it } }
}

@Composable
fun OproepScherm(
    naam: String, wacht: String?, fout: String?, antwoorden: List<String>, gezegd: String?,
    deur: (@Composable () -> Unit)?, opnieuw: () -> Unit, zeg: (String) -> Unit, weiger: () -> Unit, neemOp: () -> Unit,
) = Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxWidth().fillMaxHeight(.74f)) {
        Box(Modifier.fillMaxWidth().height(230.dp).background(Brush.verticalGradient(listOf(Kleur.grond.copy(alpha = .86f), Kleur.grond.copy(alpha = 0f)))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(170.dp).background(Brush.verticalGradient(listOf(Kleur.grond.copy(alpha = 0f), Kleur.grond))))
        Box(Modifier.align(Alignment.Center)) { Melding(fout ?: wacht, if (fout != null) "Opnieuw proberen" else null, opnieuw) }
    }
    Column(Modifier.fillMaxWidth().systemBarsPadding().padding(28.dp, 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Kop(naam, 46, kleur = Color.White, uitlijnen = TextAlign.Center)
        Text("Er wordt aangebeld", Modifier.padding(top = 6.dp), color = Color.White, fontSize = 20.sp)
    }
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 18.dp), Arrangement.spacedBy(16.dp)) {
        if (gezegd != null) Text(gezegd, Modifier.padding(horizontal = 24.dp).background(Kleur.tekst, RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)).padding(16.dp, 13.dp), color = Kleur.grond, fontWeight = FontWeight(600))
        else if (antwoorden.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp)) {
            antwoorden.forEach { a -> Text(a, Modifier.clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)).background(Kleur.veld).clickable { zeg(a) }.padding(16.dp, 13.dp), fontWeight = FontWeight(600)) }
        }
        if (deur != null) Box(Modifier.padding(horizontal = 24.dp)) { deur() }
        Row(Modifier.fillMaxWidth().padding(horizontal = 38.dp), Arrangement.SpaceBetween) {
            Rond("Weigeren", Teken.WEG, Kleur.rood, Color.White, 84.dp, doe = weiger)
            Box {
                val t by rememberInfiniteTransition("bel").animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), "bel")
                Canvas(Modifier.matchParentSize()) { drawCircle(Kleur.goed, 42.dp.toPx() * (1 + t * .35f), Offset(size.width / 2, 48.dp.toPx()), 1 - t, Stroke(3.dp.toPx())) }
                Rond("Opnemen", Teken.OPNEMEN, Kleur.groen, Color.White, 84.dp, { schud(t) }, neemOp)
            }
        }
    }
}

/** De hoorn schudt kort en rust dan even, zoals een rinkelende telefoon. */
private fun schud(t: Float) = if (t < .5f) (kotlin.math.sin(t * 2 * Math.PI * 6) * 16 * (1 - t * 2)).toFloat() else 0f

/** Alles van het gesprek onder het beeld. [paneel] bepaalt of je praat of de deur opent. */
@Composable
fun GesprekScherm(
    naam: String, tijd: String, hoogte: (Int) -> Unit, wacht: String?, fout: String?, paneel: Paneel, code: String, deur: (@Composable () -> Unit)?, opening: Boolean,
    strook: Strook?, mic: Boolean, micNaam: String, geluid: Boolean, opnieuw: () -> Unit, zetMic: () -> Unit, zetGeluid: () -> Unit, ophangen: () -> Unit,
    naar: (Paneel) -> Unit, open: () -> Unit,
) = Box(Modifier.fillMaxSize()) {
    val onder = with(LocalDensity.current) { 34.dp.roundToPx() } // het beeld loopt door achter de ronde hoeken
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { hoogte(it.height + onder) }) {
            Box(Modifier.fillMaxWidth().height(130.dp).background(Brush.verticalGradient(listOf(Kleur.grond.copy(alpha = .7f), Kleur.grond.copy(alpha = 0f)))))
            Row(Modifier.statusBarsPadding().fillMaxWidth().padding(22.dp, 14.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Kop(naam, 24, kleur = Color.White)
                Text(tijd, Modifier.background(Kleur.grond.copy(alpha = .7f), CircleShape).padding(13.dp, 5.dp), color = Color.White, fontWeight = FontWeight(600))
            }
            Box(Modifier.align(Alignment.Center)) { Melding(fout ?: wacht, if (fout != null) "Opnieuw proberen" else null, opnieuw) }
        }
        val vorm = RoundedCornerShape(34.dp, 34.dp, 0.dp, 0.dp)
        if (paneel == Paneel.KLINK || paneel == Paneel.CODE) DeurPaneel(paneel, code, opening, naar, open)
        else Column(
            Modifier.fillMaxWidth().background(Kleur.vlak, vorm).pointerInput(Unit) {}.navigationBarsPadding().padding(20.dp, 20.dp, 20.dp, 22.dp), Arrangement.spacedBy(18.dp)
        ) {
            strook?.let { s ->
                Row(Modifier.fillMaxWidth().background(Kleur.geelVlak, RoundedCornerShape(20.dp)).padding(17.dp, 11.dp, 11.dp, 11.dp).heightIn(min = 46.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(s.kop, color = Kleur.geel, fontWeight = FontWeight(600)); Text(s.uitleg, fontSize = 15.sp) }
                    Text(s.knop, Modifier.clip(RoundedCornerShape(14.dp)).background(Kleur.geel).clickable(role = Role.Button, onClick = s.doe).padding(15.dp, 13.dp), color = Kleur.grond, fontWeight = FontWeight(600))
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceAround) {
                val uit = Kleur.veld
                Rond(micNaam, if (mic) Teken.MIC else Teken.MIC_UIT, if (mic) Kleur.tekst else uit, if (mic) Kleur.grond else Kleur.tekst, doe = zetMic)
                Rond(if (geluid) "Geluid aan" else "Geluid uit", if (geluid) Teken.GELUID else Teken.GELUID_UIT, if (geluid) Kleur.tekst else uit, if (geluid) Kleur.grond else Kleur.tekst, doe = zetGeluid)
                Rond("Ophangen", Teken.WEG, Kleur.rood, Color.White, doe = ophangen)
            }
            deur?.invoke()
        }
    }
    if (paneel == Paneel.OPEN) OpenScherm("Terug naar het gesprek") { naar(Paneel.GESPREK) }
}

/** Alleen als er iets te verhelpen is, met de knop die dat doet. */
class Strook(val kop: String, val uitleg: String, val knop: String, val doe: () -> Unit = {})

/**
 * De deurklink. Openen gebeurt pas als hij helemaal omlaag is geduwd en daar even wordt vastgehouden.
 * Tikken, halverwege stoppen of te vroeg loslaten doet niets.
 */
@Composable
private fun Klinken(opening: Boolean, open: () -> Unit) {
    val hoek = remember { Animatable(0f) }
    var vast by remember { mutableStateOf(false) }
    val bereik = rememberCoroutineScope(); val voel = LocalHapticFeedback.current
    val onder = vast && hoek.value >= DIEP - 2
    val bijOpen by rememberUpdatedState(open)
    LaunchedEffect(onder, opening) {
        if (onder && !opening) { voel.performHapticFeedback(HapticFeedbackType.TextHandleMove); delay(HOUD_MS); voel.performHapticFeedback(HapticFeedbackType.LongPress); bijOpen() }
    }
    Kop(if (opening) "Het slot gaat open" else "Duw de klink omlaag", 29, uitlijnen = TextAlign.Center)
    Text(if (opening) "Dit kan een paar seconden duren" else if (onder) "Nog even vasthouden" else "En houd hem even vast", Modifier.padding(top = 6.dp))
    Canvas(Modifier.fillMaxWidth().height(236.dp).testTag("klink").semantics { contentDescription = "Deurklink. Omlaag duwen en vasthouden opent de deur. Met de knop Liever een code kan het ook." }
        .pointerInput(opening) {
            if (opening) return@pointerInput
            awaitEachGesture {
                val s = size.height / 236f; val as_ = Offset(size.width / 2f + 95 * s, 72 * s)
                fun graden(p: Offset) = Math.toDegrees(atan2(p.y - as_.y, as_.x - p.x).toDouble()).toFloat()
                val d = awaitFirstDown()
                val begin = graden(d.position)
                // Alleen vastpakken op de klink zelf, niet ergens op het scherm.
                if (abs(begin) > 28 || hypot(d.position.x - as_.x, d.position.y - as_.y) !in 45 * s..190 * s) return@awaitEachGesture
                d.consume(); vast = true
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break
                        if (!c.pressed) break
                        if (c.positionChange() != Offset.Zero) { c.consume(); val g = (graden(c.position) - begin).coerceIn(0f, DIEP); bereik.launch { hoek.snapTo(g) } }
                    }
                } finally { vast = false; bereik.launch { hoek.animateTo(0f, spring(.45f, Spring.StiffnessMediumLow)) } }
            }
        }) {
        val s = size.height / 236f
        translate(size.width / 2f - 158 * s, -6 * s) { scale(s, Offset.Zero) { klink(if (opening) DIEP else hoek.value) } }
    }
}

const val DIEP = 45f
const val HOUD_MS = 700L

private fun DrawScope.klink(hoek: Float) {
    val h = Offset(253f, 78f)
    drawRoundRect(Kleur.lijn, Offset(222f, 18f), Size(62f, 210f), androidx.compose.ui.geometry.CornerRadius(31f))
    drawCircle(Kleur.grond, 10f, Offset(253f, 180f))
    drawPath(Path().apply { moveTo(246f, 184f); lineTo(260f, 184f); lineTo(265f, 210f); lineTo(241f, 210f); close() }, Kleur.grond)
    val vak = Size(340f, 340f); val o = Offset(h.x - 170, h.y - 170)
    drawArc(Kleur.veld, 180f, -DIEP, false, o, vak, style = Stroke(12f, cap = StrokeCap.Round))
    if (hoek > .5f) drawArc(Kleur.goed, 180f, -hoek, false, o, vak, style = Stroke(12f, cap = StrokeCap.Round))
    rotate(-hoek, h) {
        drawPath(Path().apply { moveTo(253f, 78f); lineTo(142f, 78f); quadraticTo(120f, 78f, 114f, 98f) }, Kleur.koraal, style = Stroke(34f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(Kleur.koraal, 27f, h); drawCircle(Kleur.vlak, 11f, h)
    }
}

@Composable
private fun Code(code: String, opening: Boolean, open: () -> Unit) {
    var n by remember(code) { mutableIntStateOf(0) }
    Kop(if (opening) "Het slot gaat open" else "Typ ${code.toList().joinToString(" ")}", 29, uitlijnen = TextAlign.Center)
    Text(if (opening) "Dit kan een paar seconden duren" else "Dan gaat de deur open", Modifier.padding(top = 6.dp))
    Row(Modifier.padding(vertical = 16.dp), Arrangement.spacedBy(10.dp)) {
        code.forEachIndexed { i, c ->
            Box(Modifier.size(52.dp, 60.dp).background(if (i < n) Kleur.goed else Kleur.veld, RoundedCornerShape(16.dp)), Alignment.Center) { Kop("$c", 29, kleur = if (i < n) Kleur.grond else Kleur.zacht) }
        }
    }
    listOf("12345", "67890").forEach { rij ->
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            rij.forEach { c ->
                Box(Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(16.dp)).background(Kleur.veld).testTag("cijfer$c").clickable(!opening && n < code.length) {
                    n = if (code[n] == c) n + 1 else if (code[0] == c) 1 else 0
                    if (n == code.length) open()
                }, Alignment.Center) { Kop("$c", 22) }
            }
        }
    }
}

@Composable
private fun OpenScherm(knop: String, terug: () -> Unit) {
    LaunchedEffect(Unit) { delay(6_000); terug() }
    Column(Modifier.fillMaxSize().background(Kleur.grond).clickable(null, null) {}.systemBarsPadding().padding(24.dp), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Canvas(Modifier.size(220.dp, 266.dp)) { scale(size.width / 56f, Offset.Zero) { translate(-28f, -20f) {
            fun v(kleur: Color, vararg p: Float) = drawPath(Path().apply { moveTo(p[0], p[1]); for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1]); close() }, kleur)
            drawRoundRect(Kleur.geel, Offset(39f, 27f), Size(37f, 50f), androidx.compose.ui.geometry.CornerRadius(4f)); v(Kleur.geelVlak, 56f, 77f, 76f, 77f, 84f, 86f, 56f, 86f)
            v(Kleur.koraal, 39f, 27f, 58f, 34f, 58f, 86f, 39f, 77f); drawCircle(Color.White, 1.9f, Offset(53.5f, 58f)); drawLine(Color.White, Offset(53.5f, 58f), Offset(48.5f, 56.5f), 2f, StrokeCap.Round)
        } } }
        Kop("De deur is open", 42, uitlijnen = TextAlign.Center)
        Text("Het slot heeft dit bevestigd")
        Knop(knop, Modifier.padding(top = 12.dp), doe = terug)
    }
}
