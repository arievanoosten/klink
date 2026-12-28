package nl.thuis.deurbel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateTest {
    private fun r(tag: String, draft: Boolean = false, bestand: String = "klink.apk") =
        """{"tag_name":"$tag","draft":$draft,"assets":[{"name":"$bestand","browser_download_url":"https://x/$tag","size":7,"digest":"sha256:ab"}]}"""
    private fun lijst(vararg u: String) = u.joinToString(",", "[", "]")

    @Test fun kiestDeNieuwste() {
        val l = lijst(r("v2026.12.28-1907"), r("v2027.01.03-0800"), r("v2026.12.31-2359"))
        assertEquals(Uitgave("2027.01.03-0800", "https://x/v2027.01.03-0800", 7, "ab"), Update.kies(l, "2026.12.28-1907"))
    }

    @Test fun nietsBijGelijkeOfOudereVersie() {
        assertNull(Update.kies(lijst(r("v2026.12.28-1907")), "2026.12.28-1907"))
        assertNull(Update.kies(lijst(r("v2026.12.28-1907")), "2026.12.28-1908"))
        assertNull(Update.kies("[]", "2026.12.28-1907"))
    }

    @Test fun slaatConceptenVreemdeTagsEnUitgavenZonderApkOver() =
        assertNull(Update.kies(lijst(r("v2027.01.01-0000", draft = true), r("zomaar"), r("v2027.01.01-0000", bestand = "bron.zip")), "2026.12.28-1907"))

    @Test fun zonderControlesom() =
        assertEquals("", Update.kies(lijst(r("v2027.01.01-0000").replace("\"sha256:ab\"", "null")), "2026.12.28-1907")!!.sha)
}
