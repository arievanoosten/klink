package nl.thuis.deurbel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class StemTest {
    private fun wav(klok: Int, m: ShortArray, lengte: Int = m.size * 2): ByteArray = ByteBuffer.allocate(54 + m.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(0); put("WAVE".toByteArray()); put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(klok); putInt(klok * 2); putShort(2); putShort(16)
        put("LIST".toByteArray()); putInt(2); putShort(0); put("data".toByteArray()); putInt(lengte); m.forEach { putShort(it) }
    }.array()

    @Test fun leestWav() { val p = Pcm.vanWav(wav(22050, shortArrayOf(1, -2, 3)))!!; assertEquals(22050, p.klok); assertArrayEquals(shortArrayOf(1, -2, 3), p.monsters) }
    @Test fun leestWavZonderLengte() = assertEquals(3, Pcm.vanWav(wav(8000, shortArrayOf(1, 2, 3), -1))!!.monsters.size)
    @Test fun weigertOnzin() = assertNull(Pcm.vanWav(ByteArray(100)))
    @Test fun rekentOm() {
        assertArrayEquals(shortArrayOf(15, 35), Pcm(16000, shortArrayOf(10, 20, 30, 40)).naar(8000))
        assertEquals(8000, Pcm(22050, ShortArray(22050) { 5 }).naar(8000).size); assertEquals(16000, Pcm(8000, ShortArray(8000)).naar(16000).size)
    }
}
