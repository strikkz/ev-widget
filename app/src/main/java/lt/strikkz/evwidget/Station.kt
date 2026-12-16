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

    private fun isMine(o: JSONObject): Boolean {
        val name = o.optString("name")
        return Regex("VILNIUS\\s*TECH", RegexOption.IGNORE_CASE).containsMatchIn(name) &&
            name.contains("Centrin", ignoreCase = true)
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
            if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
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
        repeat(60) {   // walk the whole list once
            val list = page(offset, PAGE)
            if (list.length() == 0) throw Exception("station not found")
            val i = find(list)
            if (i >= 0) {
                prefs.edit().putInt("offset", offset + i).apply()
                return plugsOf(list.getJSONObject(i))
            }
            offset += list.length()
        }
        throw Exception("station not found")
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
