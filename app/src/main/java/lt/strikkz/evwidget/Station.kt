package lt.strikkz.evwidget

import android.content.Context
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** One plug of the station. state: 0 free, 1 busy, 2 out of order, 3 unknown. */
data class Plug(val name: String, val state: Int)

/** What the widget shows. at: when the data was fetched (ms). */
data class Status(val plugs: List<Plug>, val at: Long, val failed: Boolean, val loading: Boolean) {
    val free get() = plugs.count { it.state == 0 }
    val known get() = plugs.isNotEmpty()
}

/**
 * Live status from Via Lietuva, the Lithuanian national access point for EV charging data (CC BY 4.0).
 *
 * The station: Eldrive Lithuania "VILNIUS TECH Centriniai Rūmai", Saulėtekio al. 15, plugs ELD-E-T416-A and -B.
 * Its record in the OCPI feed is broken (the server answers HTTP 500), so the app reads:
 *  1. once: the DATEX II table publication, to learn the station's site number (EGI-S-<n>);
 *  2. each time: the station's own page on the Via Lietuva map, /en/info/<n> (a small page with each plug's status);
 *     if that page does not hold the plugs, the DATEX II status publication for that site.
 */
object Station {
    private const val HOST = "https://ev.vialietuva.lt"
    private const val TABLE = "$HOST/publicdata/EnergyInfrastructureTablePublication?format=xml"
    private const val STATUS = "$HOST/publicdata/EnergyInfrastructureStatusPublication?format=xml"
    private const val EVSE = "ELD-E-T416-"          // + A, B
    private val PLUGS = listOf("A", "B")
    private const val PREFS = "station"

    class HttpError(val code: Int, what: String) : Exception("сервер ответил HTTP $code ($what)")

    private fun open(url: String, what: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) ChargeSpot/1.0")
        c.setRequestProperty("Accept-Language", "en")
        if (c.responseCode != 200) { c.disconnect(); throw HttpError(c.responseCode, what) }
        return c
    }

    private fun text(url: String, what: String): String {
        val c = open(url, what)
        try { return c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
    }

    /**
     * Reads a large file piece by piece and hands [look] a window of text (the piece plus the end of the last one),
     * so nothing large is kept in memory. [look] returns a result to stop early.
     */
    private fun <T> scan(input: InputStream, look: (String) -> T?): T? {
        val reader = input.bufferedReader()
        val buf = CharArray(64 * 1024)
        var tail = ""
        while (true) {
            val n = reader.read(buf)
            if (n < 0) return null
            val window = tail + String(buf, 0, n)
            look(window)?.let { return it }
            tail = window.takeLast(4000)
        }
    }

    /** The site number (n of EGI-S-n) of the station, from the table publication. */
    private fun findSite(): Int {
        val c = open(TABLE, "список станций")
        try {
            val siteId = Regex("""id="EGI-S-(\d+)"""")
            var last = -1   // the last site that began, also in an earlier window
            return scan(c.inputStream) { w ->
                val at = listOf(EVSE, "VILNIUS TECH Centriniai").map { w.indexOf(it) }.filter { it >= 0 }.minOrNull()
                siteId.findAll(w.substring(0, at ?: w.length)).lastOrNull()?.let { last = it.groupValues[1].toInt() }
                if (at != null && last >= 0) last else null
            } ?: throw Exception("станции нет в данных Via Lietuva")
        } finally {
            c.disconnect()
        }
    }

    private fun stateOf(word: String) = when (word.lowercase()) {
        "available", "laisva" -> 0
        "charging", "occupied", "blocked", "reserved", "užimta", "kraunama", "rezervuota" -> 1
        "out of order", "outoforder", "inoperative", "neveikia" -> 2
        else -> 3
    }

    private val WORDS = Regex("""\b(Available|Charging|Occupied|Blocked|Reserved|Out of order|Inoperative|Unknown|Laisva|Užimta|Kraunama|Rezervuota|Neveikia|Nežinoma)\b""", RegexOption.IGNORE_CASE)

    /** The plugs from the station's page on the map; null if the page does not hold them. */
    private fun fromPage(site: Int): List<Plug>? {
        val html = text("$HOST/en/info/$site", "страница станции")
        val plugs = PLUGS.map { p ->
            val at = html.indexOf(EVSE + p)
            if (at < 0) return null
            val word = WORDS.find(html.substring(at, minOf(html.length, at + 1500)))?.value ?: return null
            Plug(p, stateOf(word))
        }
        return plugs
    }

    /** The plugs from the DATEX II status publication (the large file), for the site. */
    private fun fromStatus(site: Int): List<Plug> {
        val c = open(STATUS, "статусы станций")
        try {
            val block = scan(c.inputStream) { w ->
                val start = w.indexOf("id=\"EGI-S-$site\"")
                if (start < 0) return@scan null
                val end = w.indexOf("</egi:energyInfrastructureSiteStatus>", start)
                if (end < 0) null else w.substring(start, end)
            } ?: throw Exception("нет статуса станции в данных")
            val states = Regex("""connectorIndex="(\d+)"[^>]*>\s*<egi:status>([^<]+)<""").findAll(block)
                .map { it.groupValues[1].toInt() to it.groupValues[2] }
                .filter { it.second != "REMOVED" }
                .sortedBy { it.first }.toList()
            if (states.isEmpty()) throw Exception("нет статуса станции в данных")
            return states.take(PLUGS.size).mapIndexed { i, s -> Plug(PLUGS[i], stateOf(s.second)) }
        } finally {
            c.disconnect()
        }
    }

    /** Fetches the plugs now. Runs on a background thread. */
    fun fetch(ctx: Context): List<Plug> {
        val prefs = prefs(ctx)
        var site = prefs.getInt("site", -1)
        if (site < 0) {
            site = findSite()
            prefs.edit().putInt("site", site).apply()
        }
        return runCatching { fromPage(site) }.getOrNull() ?: fromStatus(site)
    }

    // ---- saved status, shared by the widget and the app ----

    fun save(ctx: Context, plugs: List<Plug>?, failed: Boolean) {
        val e = prefs(ctx).edit()
        if (plugs != null) {
            e.putString("plugs", plugs.joinToString(",") { "${it.name}:${it.state}" })
            e.putLong("at", System.currentTimeMillis())
        }
        e.putBoolean("failed", failed).putBoolean("loading", false).apply()
    }

    fun setLoading(ctx: Context, loading: Boolean) {
        prefs(ctx).edit().putBoolean("loading", loading).apply()
    }

    fun load(ctx: Context): Status {
        val p = prefs(ctx)
        val plugs = p.getString("plugs", "").orEmpty().split(',').filter { it.contains(':') }.map {
            val (n, s) = it.split(':')
            Plug(n, s.toIntOrNull() ?: 3)
        }
        return Status(plugs, p.getLong("at", 0), p.getBoolean("failed", false), p.getBoolean("loading", false))
    }

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
