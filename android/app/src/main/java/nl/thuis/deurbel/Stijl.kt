@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package nl.thuis.deurbel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Donker grafiet in drie lagen. Het koraal van het icoon is het enige accent; geel, groen en rood betekenen altijd iets. */
object Kleur {
    val grond = Color(0xFF14171A)
    val vlak = Color(0xFF1E2327)
    val veld = Color(0xFF2C3339)
    val lijn = Color(0xFF46505A)
    val tekst = Color(0xFFF1F3F4)
    val zacht = Color(0xFFA9B2B9)
    val koraal = Color(0xFFFF6B4A)
    val geel = Color(0xFFFFCB5C)
    val geelVlak = Color(0xFF3A3222)
    val goed = Color(0xFF4CC38A)
    val groen = Color(0xFF0F9D68)
    val rood = Color(0xFFD92D3A)
}

private fun figtree(w: Int) = Font(R.font.figtree, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
val Figtree = FontFamily(figtree(400), figtree(500), figtree(600))
val Gabarito = FontFamily(Font(R.font.gabarito, FontWeight(600), variationSettings = FontVariation.Settings(FontVariation.weight(600))))

@Composable
fun Thema(inhoud: @Composable () -> Unit) = MaterialTheme(colorScheme = darkColorScheme(primary = Kleur.koraal, surface = Kleur.grond, onSurface = Kleur.tekst)) {
    CompositionLocalProvider(
        LocalContentColor provides Kleur.tekst,
        LocalTextStyle provides TextStyle(fontFamily = Figtree, fontSize = 16.sp, lineHeight = 22.sp, color = Kleur.tekst), content = inhoud
    )
}

@Composable
fun Kop(t: String, maat: Int = 32, m: Modifier = Modifier, kleur: Color = Kleur.tekst, uitlijnen: TextAlign? = null) =
    Text(t, m, color = kleur, fontSize = maat.sp, lineHeight = (maat * 1.08).sp, fontFamily = Gabarito, fontWeight = FontWeight(600), textAlign = uitlijnen)

/** De deur uit het icoon, die ook een tekstballon is. */
private const val DEUR = "M43 27h22a8 8 0 0 1 8 8v30a8 8 0 0 1 -8 8H53L41 83V73a7 7 0 0 1 -6 -8V35a8 8 0 0 1 8 -8z"
fun deurPad(maat: Size): Path = PathParser().parsePathString(DEUR).toPath().apply {
    transform(Matrix().apply { scale(maat.width / 38f, maat.height / 56f); translate(-35f, -27f) })
}

object DeurVorm : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Generic(deurPad(size))
}

object Teken {
    const val TAND = "M12 8.8a3.2 3.2 0 1 0 0 6.4a3.2 3.2 0 1 0 0 -6.4M12 3v2.500M12 18.500V21M3 12h2.500M18.500 12H21M5.600 5.600l1.800 1.800M16.600 16.600l1.800 1.800M18.400 5.600l-1.800 1.800M7.400 16.600l-1.800 1.800"
    const val TERUG = "M15 5l-7 7l7 7"
    const val VERDER = "M9 5l7 7l-7 7"
    const val MIC = "M12 3a3 3 0 0 0 -3 3v5a3 3 0 0 0 6 0V6a3 3 0 0 0 -3 -3zM5 11a7 7 0 0 0 14 0M12 18v3"
    const val MIC_UIT = "$MIC M4 3l16 18"
    const val GELUID = "M4 9v6h4l5 4V5L8 9zM17 9a4 4 0 0 1 0 6M19.500 6.500a8 8 0 0 1 0 11"
    const val GELUID_UIT = "M4 9v6h4l5 4V5L8 9zM17 9l5 6M22 9l-5 6"
    const val OPNEMEN = "M6.500 3.500h3l1.600 4.300l-2 1.500a12 12 0 0 0 5.600 5.600l1.500 -2l4.300 1.600v3a2 2 0 0 1 -2.200 2A16.500 16.500 0 0 1 4.500 5.700a2 2 0 0 1 2 -2.200z"
    const val WEG = "M6 6l12 12M18 6L6 18"
    const val JA = "M5 12.500l4.500 4.500L19 7.500"
    const val BEL = "M12 4a6 6 0 0 0 -6 6v4l-2 3h16l-2 -3v-4a6 6 0 0 0 -6 -6zM10 20h4"
    const val SLOT = "M6 11h12v9H6zM8.500 11V8a3.500 3.500 0 0 1 7 0v3M12 14.500v2"
    const val SLOT_OPEN = "M6 11h12v9H6zM8.500 11V6.500a3.500 3.500 0 0 1 6.800 -1.200M12 14.500v2"
    const val KLINK = "M20 9a2.500 2.500 0 1 1 -5 0a2.500 2.500 0 1 1 5 0M15 9H7q-3 0 -4 3M17.500 17v1.500"
}

@Composable
fun Icoon(pad: String, m: Modifier = Modifier.size(24.dp), kleur: Color = Kleur.tekst, dikte: Float = 2f) {
    val p = remember(pad) { PathParser().parsePathString(pad).toPath() }
    Canvas(m) { scale(size.width / 24f, Offset.Zero) { drawPath(p, kleur, style = Stroke(dikte, cap = StrokeCap.Round, join = StrokeJoin.Round)) } }
}

@Composable
fun Knop(
    t: String, m: Modifier = Modifier, vlak: Color = Kleur.tekst, op: Color = Kleur.grond, icoon: String? = null,
    hoogte: Dp = 60.dp, aan: Boolean = true, doe: () -> Unit,
) = Row(
    m.fillMaxWidth().heightIn(min = hoogte).clip(RoundedCornerShape(22.dp)).background(vlak).clickable(aan, role = Role.Button, onClick = doe)
        .alpha(if (aan) 1f else .6f).padding(18.dp, 12.dp),
    Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
) {
    icoon?.let { Icoon(it, Modifier.size(28.dp), op, 2.6f) }
    Text(t, color = op, fontSize = 19.sp, fontFamily = Gabarito, fontWeight = FontWeight(600), textAlign = TextAlign.Center)
}

@Composable
fun TekstKnop(t: String, m: Modifier = Modifier, kleur: Color = Kleur.tekst, aan: Boolean = true, doe: () -> Unit) = Text(
    t, m.clip(RoundedCornerShape(14.dp)).clickable(aan, role = Role.Button, onClick = doe).padding(12.dp, 13.dp), color = kleur, fontWeight = FontWeight(600),
    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
)

@Composable
fun Rond(naam: String, pad: String, vlak: Color, op: Color, maat: Dp = 66.dp, draai: () -> Float = { 0f }, doe: () -> Unit) =
    Column(Modifier.clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = doe).padding(6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size(maat).background(vlak, CircleShape), Alignment.Center) { Icoon(pad, Modifier.size(maat * .41f).graphicsLayer { rotationZ = draai() }, op) }
        Text(naam, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight(500))
    }

@Composable
fun Waarschuwing(t: String, m: Modifier = Modifier) =
    Text(t, m.fillMaxWidth().background(Kleur.geelVlak, RoundedCornerShape(20.dp)).padding(17.dp, 14.dp), color = Kleur.geel, fontWeight = FontWeight(500))
