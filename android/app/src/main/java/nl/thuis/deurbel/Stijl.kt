@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package nl.thuis.deurbel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Kleuren van een emaille huisnummerbord, met messing als accent. */
object Kleur {
    val email = Color(0xFF14306E)
    val emailLicht = Color(0xFF274891)
    val inkt = Color(0xFF14254D)
    val inktZacht = Color(0xFF4B5B7E)
    val opEmail = Color(0xFFC9D6F2)
    val messing = Color(0xFFF0C666)
    val opMessing = Color(0xFF33250A)
    val rood = Color(0xFFB3261E)
    val vlak = Color(0xFFE6EDFB)
    val rand = Color(0xFFB6C0D6)
}

private fun f(w: Int) = Font(R.font.overpass, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
val Overpass = FontFamily(f(400), f(600), f(700), f(800))

@Composable
fun Thema(inhoud: @Composable () -> Unit) = MaterialTheme(colorScheme = lightColorScheme(primary = Kleur.email, onSurface = Kleur.inkt)) {
    CompositionLocalProvider(LocalTextStyle provides TextStyle(fontFamily = Overpass, fontSize = 16.sp, lineHeight = 22.sp), content = inhoud)
}

@Composable
fun Kop(t: String, maat: Int = 32, kleur: Color = Color.White, m: Modifier = Modifier) =
    Text(t, m, color = kleur, fontSize = maat.sp, lineHeight = (maat * 1.12).sp, fontWeight = FontWeight(800))

@Composable
fun Knop(
    t: String, m: Modifier = Modifier, vlak: Color = Kleur.email, op: Color = Color.White, lijn: Color? = null,
    hoogte: Int = 58, aan: Boolean = true, doe: () -> Unit,
) = Button(
    doe, m.fillMaxWidth().heightIn(min = hoogte.dp), enabled = aan, shape = RoundedCornerShape(13.dp), contentPadding = PaddingValues(12.dp),
    colors = ButtonDefaults.buttonColors(vlak, op), border = lijn?.let { BorderStroke(2.dp, it) }
) { Text(t, fontSize = 18.sp, fontWeight = FontWeight(700), textAlign = TextAlign.Center) }
