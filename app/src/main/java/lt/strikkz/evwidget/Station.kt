package lt.strikkz.evwidget

import android.content.Context
import org.json.JSONObject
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
 * Live status from the Via Lietuva charging map (ev.vialietuva.lt), the Lithuanian national access point
 * for EV charging data (CC BY 4.0).
 *
 * The station: Eldrive Lithuania "VILNIUS TECH Centriniai Rūmai", Saulėtekio alėja 15,
 * location id 14416, plugs ELD-E-T416-A and ELD-E-T416-B. (Its record in the OCPI feed is broken.)
 *  1. The station's own page on the map, /en/info/14416: each plug has a badge with class "--status-<STATUS>".
 *  2. If that fails: the map's own list, /api/locations/all, read near the station's last known place.
 */
object Station {
    private const val HOST = "https://ev.vialietuva.lt"
    private const val ID = 14416
    private const val EVSE = "ELD-E-T416-"
    private val PLUGS = listOf("A", "B")
    private const val PREFS = "station"

    class HttpError(val code: Int, what: String) : Exception("сервер ответил HTTP $code ($what)")

    private fun text(url: String, what: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) ChargeSpot/1.0")
        try {
            if (c.responseCode != 200) throw HttpError(c.responseCode, what)
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun stateOf(s: String) = when (s.uppercase()) {
        "AVAILABLE" -> 0
        "CHARGING", "BLOCKED", "RESERVED", "OCCUPIED" -> 1
        "OUTOFORDER", "INOPERATIVE" -> 2
        else -> 3
    }

    /** From the station's page on the map. */
    private fun fromPage(): List<Plug> {
        val html = text("$HOST/en/info/$ID", "страница станции")
        return PLUGS.map { p ->
            val at = html.indexOf(EVSE + p)
            if (at < 0) throw Exception("на странице станции нет разъёма $p")
            val m = Regex("""--status-([A-Za-z_]+)""").find(html, at) ?: throw Exception("на странице нет статуса разъёма $p")
            Plug(p, stateOf(m.groupValues[1]))
        }
    }

    /** From the map's list, read near the station's last known place (and the whole list if it moved). */
    private fun fromList(ctx: Context): List<Plug> {
        val prefs = prefs(ctx)
        val hint = prefs.getInt("offset", 1741)
        fun look(offset: Int, limit: Int): Pair<List<Plug>?, Int> {
            val rows = JSONObject(text("$HOST/api/locations/all?limit=$limit&offset=$offset", "список станций")).optJSONArray("rows")
                ?: throw Exception("в ответе нет данных")
            for (i in 0 until rows.length()) {
                val o = rows.getJSONObject(i)
                if (o.optInt("id") != ID) continue
                prefs.edit().putInt("offset", offset + i).apply()
                val e = o.optJSONArray("e") ?: return emptyList<Plug>() to rows.length()
                val plugs = (0 until e.length()).map { e.getJSONObject(it) }
                    .filter { it.optString("s") != "REMOVED" }
                    .map { Plug(it.optString("eid").substringAfterLast('-'), stateOf(it.optString("s"))) }
                    .sortedBy { it.name }
                return plugs to rows.length()
            }
            return null to rows.length()
        }
        look(maxOf(0, hint - 50), 100).first?.let { return it }
        var offset = 0
        while (offset < 10_000) {
            val (plugs, n) = look(offset, 500)
            if (plugs != null) return plugs
            if (n < 500) break
            offset += 500
        }
        throw Exception("станции нет на карте Via Lietuva")
    }

    /** Fetches the plugs now. Runs on a background thread. */
    fun fetch(ctx: Context): List<Plug> {
        val first = runCatching { fromPage() }
        first.getOrNull()?.let { return it }
        return try {
            fromList(ctx)
        } catch (e: Exception) {
            throw Exception((first.exceptionOrNull()?.message ?: "") + "; " + (e.message ?: e.javaClass.simpleName))
        }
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
