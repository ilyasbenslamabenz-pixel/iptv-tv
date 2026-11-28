package ch.ilyas.iptvtv

import org.robolectric.RuntimeEnvironment
import android.content.Context
import ch.ilyas.iptvtv.core.Fmt
import ch.ilyas.iptvtv.core.Prefs
import ch.ilyas.iptvtv.core.Program
import ch.ilyas.iptvtv.core.Repo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Recherche, formats d'affichage, favoris et reprise des films. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LogicTest {

    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun normalize_removesAccentsCaseAndPunctuation() {
        assertEquals("oceans vus du ciel", Repo.normalize("  Océans : vus du CIEL ! "))
        assertEquals("info hd", Repo.normalize("Info-HD"))
        assertEquals("", Repo.normalize("—"))
    }

    @Test
    fun separatorChannels_areDetected() {
        assertTrue(Repo.isSeparator("▼●★ --- |FR| TNT FHD |FR| --- ★●▼"))
        assertTrue(Repo.isSeparator("####### SPORT #######"))
        assertTrue(Repo.isSeparator("  ★★★  "))
        assertTrue(Repo.isSeparator(""))
        assertFalse(Repo.isSeparator("FR | TF1 FHD"))
        assertFalse(Repo.isSeparator("Planète+ HD"))
        assertFalse(Repo.isSeparator("M6"))
    }

    @Test
    fun durations_andProgress() {
        assertEquals("1:02:03", Fmt.duration(3_723_000))
        assertEquals("1:05", Fmt.duration(65_000))
        assertEquals("0:00", Fmt.duration(-5))
        val p = Program("x", "", 1000, 3000, false, null)
        assertEquals(0.5f, p.progress(2000), 0.001f)
        assertEquals(1f, p.progress(9999), 0.001f)
        assertTrue(p.isNow(1000)); assertFalse(p.isNow(3000))
    }

    @Test
    fun dayLabel_handlesYesterdayAndToday() {
        val now = System.currentTimeMillis()
        assertEquals("Aujourd'hui", Fmt.dayLabel(now))
        assertEquals("Hier", Fmt.dayLabel(now - 24 * 3600_000L))
    }

    @Test
    fun favorites_toggle() {
        val p = Prefs.get(ctx)
        assertTrue(p.toggleFavorite(42))
        assertTrue(p.isFavorite(42))
        assertFalse(p.toggleFavorite(42))
        assertFalse(p.isFavorite(42))
    }

    @Test
    fun vodFavorites_toggle_newestFirst() {
        val p = Prefs.get(ctx)
        val a = Prefs.VodFav("fav:movie:1", "movie", 1, "Film A", null, "mkv")
        val b = Prefs.VodFav("fav:series:2", "series", 2, "Série B", "http://x/b.jpg", "")
        assertTrue(p.toggleVodFavorite(a))
        assertTrue(p.toggleVodFavorite(b))
        assertEquals(listOf("fav:series:2", "fav:movie:1"), p.vodFavorites().map { it.key })
        assertEquals("mkv", p.vodFavorites().last().ext)
        assertFalse(p.toggleVodFavorite(a))
        assertFalse(p.isVodFavorite("fav:movie:1"))
        assertTrue(p.isVodFavorite("fav:series:2"))
        p.toggleVodFavorite(b)
    }

    @Test
    fun recents_mostRecentFirst_noDuplicates() {
        val p = Prefs.get(ctx)
        p.pushRecentChannel(1); p.pushRecentChannel(2); p.pushRecentChannel(1)
        assertEquals(listOf(1, 2), p.recentChannels().take(2))
    }

    @Test
    fun resume_onlyKeptBetween30sAndNearEnd() {
        val p = Prefs.get(ctx)
        fun save(pos: Long) = p.saveResume(Prefs.Resume("movie:1", "Film", null, "u", pos, 100 * 60_000L, System.currentTimeMillis()))
        save(10_000)
        assertEquals(0L, p.resumePosition("movie:1"))       // trop tôt : rien à reprendre
        save(20 * 60_000L)
        assertEquals(20 * 60_000L, p.resumePosition("movie:1"))
        save(98 * 60_000L)
        assertEquals(0L, p.resumePosition("movie:1"))       // presque fini : considéré comme vu
    }
}
