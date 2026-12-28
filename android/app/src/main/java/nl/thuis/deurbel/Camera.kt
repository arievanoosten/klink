package nl.thuis.deurbel

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/** Een vlak waar de videochip rechtstreeks op tekent. */
@Composable
fun BeeldVlak(bijVlak: (Surface?) -> Unit) {
    val meld by rememberUpdatedState(bijVlak)
    AndroidView({ c -> TextureView(c).apply { surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(t: SurfaceTexture, b: Int, h: Int) = meld(Surface(t))
        override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, b: Int, h: Int) {}
        override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
        override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { meld(null); return true }
    } } }, Modifier.fillMaxSize())
}

/** Beeld van een extra camera, zolang het op het scherm staat. Valt het weg, dan probeert het zichzelf opnieuw. */
@Composable
fun CameraBeeld(o: Opslag, b: Bron, bijMaat: (Float) -> Unit) = Box(Modifier.fillMaxSize(), Alignment.Center) {
    var vlak by remember { mutableStateOf<Surface?>(null) }
    var staat by remember { mutableStateOf<String?>("Beeld ophalen") }
    var poging by remember { mutableIntStateOf(0) }
    var mis by remember { mutableIntStateOf(0) }
    BeeldVlak { vlak = it }
    DisposableEffect(vlak, poging) {
        val k = vlak?.let { v -> Kijker(o, v, { bijMaat(it); staat = null }, { staat = "Geen beeld"; mis++ }, b).also { it.start() } }
        onDispose { k?.sluit() }
    }
    LaunchedEffect(mis) { if (mis > 0) { delay(5_000); poging++ } }
    staat?.let { Text(it, Modifier.fillMaxSize().background(Kleur.vlak).wrapContentSize().padding(8.dp), color = Kleur.zacht, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center) }
}
