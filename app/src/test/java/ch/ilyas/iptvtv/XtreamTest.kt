package ch.ilyas.iptvtv

import ch.ilyas.iptvtv.core.Net
import ch.ilyas.iptvtv.core.Program
import ch.ilyas.iptvtv.core.Xtream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests de lecture des réponses Xtream, avec les variantes rencontrées sur les vrais serveurs
 * (nombres en texte, valeurs null, épisodes en objet ou en liste, titres en base64…).
 * Un petit serveur HTTP local joue le rôle du serveur IPTV.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class XtreamTest {

    private lateinit var server: TinyHttpServer
    private val routes = HashMap<String, () -> Pair<Int, String>>()
    private val hits = AtomicInteger()

    @Before
    fun start() {
        server = TinyHttpServer { path ->
            hits.incrementAndGet()
            val action = Regex("action=([a-z_]+)").find(path)?.groupValues?.get(1) ?: "auth"
            routes[action]?.invoke() ?: (404 to "")
        }
    }

    @After
    fun stop() = server.stop()

    private fun api(cache: File? = null) =
        Xtream("http://127.0.0.1:${server.port}", "user", "p w", cache)

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    // ---------------- Compte ----------------

    @Test
    fun account_isParsed() {
        routes["auth"] = { 200 to """{"user_info":{"auth":1,"status":"Active","exp_date":"1767225600","max_connections":"2","allowed_output_formats":["m3u8","ts"]},"server_info":{"timezone":"Europe/Paris"}}""" }
        val a = api().account()
        assertTrue(a.active)
        assertEquals(2, a.maxConnections)
        assertEquals(listOf("m3u8", "ts"), a.formats)
        assertEquals("Europe/Paris", a.serverTimeZone.id)
        assertEquals(1767225600000L, a.expires)
    }

    @Test
    fun account_unknownTimezoneFallsBackToDevice_andNullsAreSafe() {
        routes["auth"] = { 200 to """{"user_info":{"auth":1,"status":null,"exp_date":null,"max_connections":null,"allowed_output_formats":null},"server_info":{"timezone":"Mars/Olympus"}}""" }
        val a = api().account()
        assertTrue(a.active)
        assertNull(a.expires)
        assertEquals(1, a.maxConnections)
        assertEquals(TimeZone.getDefault().id, a.serverTimeZone.id)
    }

    @Test
    fun account_refused() {
        routes["auth"] = { 200 to """{"user_info":{"auth":0,"status":"Disabled"}}""" }
        assertFalse(api().account().active)
    }

    @Test
    fun http401_failsFast_withoutRetries() {
        routes["auth"] = { 401 to "" }
        try {
            api().account(); fail("une erreur était attendue")
        } catch (e: Net.HttpException) {
            assertEquals(401, e.code)
        }
        assertEquals(1, hits.get()) // pas d'acharnement sur un refus
    }

    // ---------------- Chaînes ----------------

    private val liveJson = """[
        {"stream_id":12,"num":1,"name":" Chaîne A ","stream_icon":null,"category_id":"5","tv_archive":1,"tv_archive_duration":"3"},
        {"stream_id":"13","num":null,"name":"Chaîne B","stream_icon":"http://x/l.png","category_id":5,"tv_archive":"true","tv_archive_duration":null},
        {"stream_id":null,"name":"invalide"},
        "pas un objet"
    ]"""

    @Test
    fun liveStreams_handleMixedTypesAndNulls() {
        routes["get_live_streams"] = { 200 to liveJson }
        val list = api().liveStreams()
        assertEquals(2, list.size)
        val a = list[0]
        assertEquals(12, a.id); assertEquals("Chaîne A", a.name); assertNull(a.logo)
        assertTrue(a.archive); assertEquals(3, a.archiveDays); assertEquals("5", a.categoryId)
        val b = list[1]
        assertEquals(13, b.id); assertEquals(2, b.num); assertEquals("http://x/l.png", b.logo)
        assertTrue(b.archive); assertEquals(0, b.archiveDays); assertEquals("5", b.categoryId)
    }

    @Test
    fun lists_fallBackToCache_whenServerSendsHtml() {
        val dir = Files.createTempDirectory("cache").toFile()
        routes["get_live_streams"] = { 200 to liveJson }
        assertEquals(2, api(dir).liveStreams().size)
        // Cache vieilli + serveur qui renvoie une page d'erreur HTML : on doit garder les chaînes.
        dir.listFiles()!!.forEach { it.setLastModified(0) }
        routes["get_live_streams"] = { 200 to "<html>Maintenance</html>" }
        assertEquals(2, api(dir).liveStreams().size)
    }

    @Test
    fun emptyOrNullBody_givesEmptyList() {
        routes["get_live_streams"] = { 200 to "null" }
        assertTrue(api().liveStreams().isEmpty())
        routes["get_live_categories"] = { 200 to "" }
        assertTrue(api().liveCategories().isEmpty())
    }

    // ---------------- Guide TV ----------------

    @Test
    fun epg_decodesBase64_keepsPlainText_skipsBrokenAndDuplicates() {
        val now = System.currentTimeMillis() / 1000
        routes["get_simple_data_table"] = {
            200 to """{"epg_listings":[
                {"title":"${b64("Le journal")}","description":"${b64("Infos du jour")}","start":"2026-11-28 20:00:00","start_timestamp":"${now + 3600}","stop_timestamp":"${now + 5400}","has_archive":0},
                {"title":"News","description":"","start_timestamp":"${now - 1800}","stop_timestamp":"${now + 1800}","has_archive":"1"},
                {"title":"${b64("Doublon")}","start_timestamp":"${now - 1800}","stop_timestamp":"${now + 1800}"},
                {"title":"${b64("Sans fin")}","start_timestamp":"${now}"},
                {"title":"${b64("Fin avant début")}","start_timestamp":"${now + 100}","stop_timestamp":"${now}"}
            ]}"""
        }
        val list = api().fullEpg(7)
        assertEquals(2, list.size)
        assertEquals("News", list[0].title)          // texte simple conservé, trié par heure
        assertTrue(list[0].hasArchive)
        assertEquals("Le journal", list[1].title)    // base64 décodé
        assertEquals("Infos du jour", list[1].description)
        assertEquals("2026-11-28 20:00:00", list[1].startServer)
    }

    // ---------------- Films / séries ----------------

    @Test
    fun forEachVod_streamsCatalog_withNullsAndMixedTypes() {
        routes["get_vod_streams"] = {
            200 to """[
                {"stream_id":1,"name":" Film A ","stream_icon":"http://x/a.jpg","category_id":"10","rating":"7,5","container_extension":"mkv","extra":{"x":[1,2]}},
                {"stream_id":"2","name":"Film B","stream_icon":null,"category_id":10,"rating":null,"container_extension":null},
                {"stream_id":null,"name":"invalide"},
                42
            ]"""
        }
        val got = ArrayList<String>()
        api().forEachVod(series = false) { id, name, icon, cat, rating, ext -> got += "$id|$name|$icon|$cat|$rating|$ext" }
        assertEquals(listOf("1|Film A|http://x/a.jpg|10|7.5|mkv", "2|Film B|null|10||mp4"), got)
    }

    @Test
    fun forEachVod_series_usesSeriesIdAndCover() {
        routes["get_series"] = { 200 to """[{"series_id":"7","name":"Série","cover":"http://x/c.jpg","category_id":"3","rating":8}]""" }
        val got = ArrayList<String>()
        api().forEachVod(series = true) { id, name, icon, cat, rating, _ -> got += "$id|$name|$icon|$cat|$rating" }
        assertEquals(listOf("7|Série|http://x/c.jpg|3|8.0"), got)
    }

    @Test
    fun movieInfo_nullExtension_defaultsToMp4() {
        routes["get_vod_info"] = { 200 to """{"info":{"plot":"Histoire","releasedate":"2021-05-01","rating":"7,25","backdrop_path":["","http://x/b.jpg"]},"movie_data":{"stream_id":5,"container_extension":null}}""" }
        val m = api().movieInfo(5)
        assertEquals("mp4", m.ext)
        assertEquals("2021", m.year)
        assertEquals("7.3", m.rating)
        assertEquals("http://x/b.jpg", m.backdrop)
    }

    @Test
    fun seriesInfo_episodesAsObject() {
        routes["get_series_info"] = {
            200 to """{"info":{"plot":"P"},"episodes":{
                "2":[{"id":"21","episode_num":"2","title":"S2E2","container_extension":"mkv"},{"id":"20","episode_num":1,"title":"S2E1"}],
                "1":[{"id":"10","episode_num":"1","title":"S1E1","container_extension":null,"info":{"duration_secs":"1500"}}]
            }}"""
        }
        val s = api().seriesInfo(1)
        assertEquals(listOf(1, 2), s.seasons.keys.toList())
        assertEquals(listOf("20", "21"), s.seasons[2]!!.map { it.id }) // triés par numéro
        assertEquals("mkv", s.seasons[2]!![1].ext)
        assertEquals("mp4", s.seasons[1]!![0].ext)
        assertEquals(1500, s.seasons[1]!![0].durationSec)
    }

    @Test
    fun seriesInfo_episodesAsArray() {
        routes["get_series_info"] = {
            200 to """{"info":{},"episodes":[[{"id":"1","episode_num":1,"title":"A"}],[{"id":"2","episode_num":1,"title":"B","season":2}]]}"""
        }
        val s = api().seriesInfo(1)
        assertEquals(2, s.seasons.size)
        assertEquals("A", s.seasons[1]!![0].title)
        assertEquals("B", s.seasons[2]!![0].title)
    }

    // ---------------- Adresses de lecture ----------------

    @Test
    fun streamUrls_encodeCredentialsAsPathSegments() {
        val base = "http://127.0.0.1:${server.port}"
        assertEquals("$base/live/user/p%20w/12.ts", api().liveUrl(12, "ts"))
        assertEquals("$base/movie/user/p%20w/5.mkv", api().movieUrl(5, "mkv"))
    }

    @Test
    fun replayUrl_usesServerStartTime_andDurationInMinutes() {
        val p = Program("Journal", "", 0L, 40 * 60_000L, true, "2026-11-28 20:00:00")
        val url = api().replayUrl(7, p, TimeZone.getTimeZone("Europe/Paris"))
        assertTrue(url, url.endsWith("/timeshift/user/p%20w/42/2026-11-28:20-00/7.ts"))
    }

    @Test
    fun replayUrl_withoutServerTime_formatsInServerTimezone() {
        // 2026-11-28 19:00 UTC = 20:00 à Paris
        val start = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear(); set(2026, 10, 28, 19, 0, 0)
        }.timeInMillis
        val p = Program("X", "", start, start + 30 * 60_000L, true, null)
        val url = api().replayUrl(3, p, TimeZone.getTimeZone("Europe/Paris"))
        assertTrue(url, url.endsWith("/32/2026-11-28:20-00/3.ts"))
    }
}
