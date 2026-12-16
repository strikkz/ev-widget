package lt.strikkz.evwidget

import android.content.Context
import org.json.JSONArray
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
 * Live status from the Lithuanian open EV data (Via Lietuva, OCPI 2.3.0, CC BY 4.0).
 * The feed has no lookup by id, so the station is found once by name and its place in the list is kept.
 */
object Station {
    private const val BASE = "https://ev.vialietuva.lt/ocpi/2.3.0/locations"
    private const val PAGE = 100
    private const val PREFS = "station"

    // The station on the map (by the VILNIUS TECH central building, Saulėtekio al.)
    private const val LAT = 54.7226
    private const val LON = 25.3362

    private fun lat(o: JSONObject) = o.optJSONObject("coordinates")?.optString("latitude")?.toDoubleOrNull()
    private fun lon(o: JSONObject) = o.optJSONObject("coordinates")?.optString("longitude")?.toDoubleOrNull()

    /** Metres from the station's place on the map. */
    private fun distance(o: JSONObject): Double {
        val la = lat(o) ?: return Double.MAX_VALUE
        val lo = lon(o) ?: return Double.MAX_VALUE
        val dy = (la - LAT) * 111_320.0
        val dx = (lo - LON) * 111_320.0 * Math.cos(Math.toRadians(LAT))
        return Math.sqrt(dx * dx + dy * dy)
    }

    private fun isMine(o: JSONObject): Boolean {
        val name = o.optString("name") + " " + o.optString("address")
        val byName = Regex("VILNIUS\\s*TECH", RegexOption.IGNORE_CASE).containsMatchIn(name) &&
            (name.contains("Centrin", ignoreCase = true) || name.contains("Saulėtekio al. 15", ignoreCase = true) || name.contains("Saulėtekio alėja 15", ignoreCase = true))
        val byOperator = o.optJSONObject("operator")?.optString("name")?.contains("Eldrive", ignoreCase = true) == true && distance(o) < 400
        return byName || byOperator
    }

    private fun stateOf(s: String) = when (s) {
        "AVAILABLE" -> 0
        "CHARGING", "BLOCKED", "RESERVED" -> 1
        "OUTOFORDER", "INOPERATIVE" -> 2
        else -> 3
    }

    private fun plugsOf(o: JSONObject): List<Plug> {
        val evses = o.optJSONArray("evses") ?: return emptyList()
        val out = mutableListOf<Plug>()
        for (i in 0 until evses.length()) {
            val e = evses.getJSONObject(i)
            val status = e.optString("status")
            if (status == "REMOVED") continue
            val ref = e.optString("physical_reference").ifBlank { e.optString("evse_id").split('*', '-').last() }
            out += Plug(ref.ifBlank { ('A' + i).toString() }.take(3), stateOf(status))
        }
        return out.sortedBy { it.name }
    }

    private fun page(offset: Int, limit: Int): JSONArray {
        val c = URL("$BASE?offset=$offset&limit=$limit").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "EvWidget/1.0 (Android)")
        try {
            if (c.responseCode != 200) throw Exception("сервер ответил HTTP ${c.responseCode}")
            val text = c.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(text).optJSONArray("data") ?: throw Exception("no data")
        } finally {
            c.disconnect()
        }
    }

    private fun find(list: JSONArray): Int {
        for (i in 0 until list.length()) if (isMine(list.getJSONObject(i))) return i
        return -1
    }

    /** Fetches the plugs now. Runs on a background thread. */
    fun fetch(ctx: Context): List<Plug> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hint = prefs.getInt("offset", -1)
        if (hint >= 0) {   // the known place, with room for some new stations before it
            val from = maxOf(0, hint - 30)
            val list = page(from, 80)
            val i = find(list)
            if (i >= 0) {
                prefs.edit().putInt("offset", from + i).apply()
                return plugsOf(list.getJSONObject(i))
            }
        }
        var offset = 0
        val near = mutableListOf<Pair<Double, String>>()   // stations close by, to show when ours is not found
        repeat(60) {   // walk the whole list once
            val list = page(offset, PAGE)
            if (list.length() == 0) {
                val names = near.sortedBy { it.first }.take(6).joinToString("\n") { "• ${it.second} — ${it.first.toInt()} м" }
                prefs.edit().putString("near", names).apply()
                throw Exception("станции нет в данных Via Lietuva (просмотрено $offset станций)")
            }
            val i = find(list)
            if (i >= 0) {
                prefs.edit().putInt("offset", offset + i).remove("near").apply()
                return plugsOf(list.getJSONObject(i))
            }
            for (k in 0 until list.length()) {
                val o = list.getJSONObject(k)
                val d = distance(o)
                if (d < 1500) near += d to (o.optString("name") + " (" + (o.optJSONObject("operator")?.optString("name") ?: "?") + ")")
            }
            offset += list.length()
        }
        throw Exception("станция не найдена")
    }

    // ---- saved status, shared by the widget and the app ----

    fun save(ctx: Context, plugs: List<Plug>?, failed: Boolean) {
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (plugs != null) {
            e.putString("plugs", plugs.joinToString(",") { "${it.name}:${it.state}" })
            e.putLong("at", System.currentTimeMillis())
        }
        e.putBoolean("failed", failed).putBoolean("loading", false).apply()
    }

    fun setLoading(ctx: Context, loading: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("loading", loading).apply()
    }

    fun load(ctx: Context): Status {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val plugs = p.getString("plugs", "").orEmpty().split(',').filter { it.contains(':') }.map {
            val (n, s) = it.split(':')
            Plug(n, s.toIntOrNull() ?: 3)
        }
        return Status(plugs, p.getLong("at", 0), p.getBoolean("failed", false), p.getBoolean("loading", false))
    }

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
