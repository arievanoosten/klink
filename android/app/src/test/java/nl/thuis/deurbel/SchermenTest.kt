package nl.thuis.deurbel

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Tekent de schermen (naar build/schermen) en controleert dat de deur niet per ongeluk opengaat. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h760dp-xhdpi")
class SchermenTest {
    @get:Rule val c = createAndroidComposeRule<ComponentActivity>()
    private var geopend = 0

    private fun bewaar(naam: String, a: android.app.Activity = c.activity) {
        val f = File("build/schermen/$naam.png").apply { parentFile!!.mkdirs() }
        val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        a.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Nagemaakt camerabeeld in 4:3. */
    @Composable private fun Beeld() = Canvas(Modifier.fillMaxSize()) {
        val s = size.width / 400
        drawRect(Brush.verticalGradient(listOf(Color(0xFF5B4B9A), Color(0xFFE58A8F), Color(0xFFFFC58A))))
        drawRect(Color(0xFF6D4A80), Offset(0f, 110 * s), Size(140 * s, 100 * s)); drawRect(Color(0xFF6D4A80), Offset(280 * s, 90 * s), Size(120 * s, 120 * s))
        drawRect(Color(0xFFC59C96), Offset(0f, 210 * s), Size(400 * s, 90 * s))
        drawOval(Color(0xFF0C6F78), Offset(130 * s, 170 * s), Size(140 * s, 260 * s)); drawCircle(Color(0xFFF3B894), 38 * s, Offset(200 * s, 130 * s))
        drawArc(Color(0xFF4A2A20), 180f, 180f, true, Offset(160 * s, 86 * s), Size(80 * s, 70 * s))
    }

    @Composable private fun knoppen(open: () -> Unit) = DeurKnoppen(DeurStand("unlocked", true), false, false, Color.White, {}, open)

    private fun gesprek(begin: Paneel, strook: Strook? = null) = c.setContent { Thema {
        var p by remember { mutableStateOf(begin) }
        MetBeeld(4f / 3f, { Beeld() }) { h ->
            GesprekScherm("Voordeur", "0:24", h, null, null, p, "4729", { knoppen { p = Paneel.KLINK } }, false, strook, true, "Praten aan", true, {}, {}, {}, {}, { p = it }, { geopend++; p = Paneel.OPEN })
        }
    } }

    @Test fun start() {
        c.setContent { Thema { StartScherm("Voordeur", DeurStand("unlocked", true).zin, Bezoek("Vandaag om 14:12", false, null), null, null, false, { DeurKnoppen(DeurStand("unlocked", true), false, false, Kleur.zacht, {}, {}) }, { BeeldKader(Modifier.fillMaxSize(), 4f / 3f, false) { Beeld() } }, {}, {}, {}, {}) } }
        bewaar("1-start")
    }

    @Test fun startMetUpdateEnFout() {
        c.setContent { Thema { StartScherm("Achterdeur bij oma", "Deurbel niet bereikbaar", Bezoek("Vandaag om 14:12", true, null), "Nieuwe versie installeren", "GitHub is niet bereikbaar. Heeft je telefoon internet?", false, { DeurKnoppen(DeurStand("locked", false), false, true, Kleur.zacht, {}, {}) }, { }, {}, {}, {}, {}) } }
        bewaar("2-start-update")
    }

    @Test fun oproep() {
        var gezegd by mutableStateOf<String?>(null)
        c.mainClock.autoAdvance = false
        c.setContent { Thema { MetBeeld(4f / 3f, { Beeld() }) { OproepScherm("Voordeur", null, null, listOf("Ik kom eraan", "Leg het maar neer", "Nu even niet"), gezegd, { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { androidx.compose.material3.Text("Deur dicht, op slot", color = Color.White); DeurKnoppen(DeurStand("locked", true), false, false, Color.White, {}, {}) } }, {}, { gezegd = it }, {}, {}) } } }
        c.mainClock.advanceTimeBy(500); bewaar("3-oproep")
        c.onNodeWithText("Ik kom eraan").performClick(); c.mainClock.advanceTimeBy(100)
        assertEquals("Ik kom eraan", gezegd)
    }

    @Test fun gesprek() { gesprek(Paneel.GESPREK); c.waitForIdle(); bewaar("4-gesprek"); c.onNodeWithText("Openen").performClick(); c.onNodeWithText("Duw de klink omlaag").assertExists(); assertEquals(0, geopend) }

    @Test fun zachtVolumeGeeftKnop() {
        var gezet = 0
        gesprek(Paneel.GESPREK, Strook("Je stem is zacht", "Staat op 4 van 100", "Zet op 100") { gezet++ }); c.waitForIdle(); bewaar("4-gesprek-zacht")
        c.onNodeWithText("Zet op 100").performClick(); assertEquals(1, gezet)
    }

    // Vastpakken bij het uiteinde van de klink; de as zit 95 dp rechts van het midden.
    private fun TouchInjectionScope.punt(graden: Double): Offset {
        val d = 1.dp.toPx(); val a = Math.toRadians(graden)
        return Offset(center.x + 95 * d - (110 * d * Math.cos(a)).toFloat(), 72 * d + (110 * d * Math.sin(a)).toFloat())
    }

    private fun duw(tot: Double, houd: Long, los: Boolean = true) {
        c.onNodeWithTag("klink").performTouchInput { down(punt(2.0)); for (i in 1..10) { advanceEventTime(16); moveTo(punt(2 + tot * i / 10)) } }
        c.mainClock.advanceTimeBy(houd)
        if (geopend == 0) { if (tot == 30.0) bewaar("5-klink"); if (los) c.onNodeWithTag("klink").performTouchInput { up() } }
        c.mainClock.advanceTimeBy(1500)
    }

    private fun klinkKlaar() { c.mainClock.autoAdvance = false; gesprek(Paneel.KLINK); c.mainClock.advanceTimeBy(200) }

    @Test fun tikkenOpentNiet() { klinkKlaar(); repeat(5) { c.onNodeWithTag("klink").performTouchInput { down(punt(2.0)); up() } }; c.mainClock.advanceTimeBy(2000); assertEquals(0, geopend) }
    @Test fun halverwegeOpentNiet() { klinkKlaar(); duw(30.0, 2000); assertEquals(0, geopend) }
    @Test fun teVroegLoslatenOpentNiet() { klinkKlaar(); duw(50.0, 400); assertEquals(0, geopend) }
    @Test fun veegOverHetPaneelOpentNiet() { klinkKlaar(); c.onNodeWithTag("klink").performTouchInput { swipe(topLeft, bottomLeft, 300) }; c.mainClock.advanceTimeBy(2000); assertEquals(0, geopend) }
    @Test fun vasthoudenOpentPreciesEenKeer() { klinkKlaar(); duw(50.0, 900, los = false); assertEquals(1, geopend); c.mainClock.advanceTimeBy(1000); bewaar("7-open") }

    @Test fun codeOpentAlleenGoed() {
        gesprek(Paneel.CODE); c.waitForIdle()
        fun typ(s: String) = s.forEach { c.onNodeWithTag("cijfer$it").performClick() }
        typ("471"); typ("29"); assertEquals(0, geopend); typ("47"); bewaar("6-code"); typ("29"); assertEquals(1, geopend)
    }

    private fun hoofdscherm(klaar: Boolean, doe: (MainActivity) -> Unit) {
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("deurbel", 0).edit().putBoolean("klaar", klaar).putString("deurbel", "127.0.0.1").putString("slot", "lock.voordeur").putString("slotNaam", "Slot voordeur").commit()
        ActivityScenario.launch(MainActivity::class.java).use { s -> c.waitForIdle(); lateinit var a: MainActivity; s.onActivity { a = it }; doe(a) }
    }

    @Test fun koppelen() = hoofdscherm(false) { c.onNodeWithText("Waar is je deurbel?").assertExists(); bewaar("8-koppelen", it) }
    @Test fun instellingen() = hoofdscherm(true) {
        c.onNodeWithContentDescription("Instellingen").performClick(); c.waitForIdle(); bewaar("9-instellingen", it)
        c.onNodeWithText("Openen met een code").performScrollTo().performClick(); c.waitForIdle(); bewaar("9-instellingen-onder", it)
    }
}
