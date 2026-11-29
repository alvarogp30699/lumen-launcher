package com.alvaro.launcher

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Próximo Gran Premio leído de tu PITWALL (se reutiliza 5 min para no preguntar en cada pantalla). */
object F1Data {
    class Session(val name: String, val at: Long)
    class Event(val name: String, val sessions: List<Session>)

    @Volatile
    private var raw: String? = null

    @Volatile
    private var rawAt = 0L

    @Volatile
    private var cal: Event? = null

    @Volatile
    private var calAt = 0L

    /** Próximo GP: primero PITWALL; si no responde, el calendario oficial público (así se sabe si hay carrera aunque el PC esté apagado). */
    fun next(prefs: Prefs): Event? {
        if (prefs.pitwallUrl.isBlank()) return null
        return fromPitwall(prefs) ?: fromCalendar()
    }

    private fun fromCalendar(): Event? {
        val now = System.currentTimeMillis()
        if (now - calAt < 6 * 3600_000L) return cal
        return try {
            val r = JSONObject(Xtream.http("https://api.jolpi.ca/ergast/f1/current/next.json"))
                .getJSONObject("MRData").getJSONObject("RaceTable").getJSONArray("Races").optJSONObject(0)
            val parse = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            fun at(o: JSONObject?): Long? = try {
                if (o == null) null else parse.parse(o.optString("date") + "T" + o.optString("time", "00:00:00Z").ifBlank { "00:00:00Z" })?.time
            } catch (e: Exception) {
                null
            }
            val list = ArrayList<Session>()
            if (r != null) {
                for ((k, n) in listOf("FirstPractice" to "Libres 1", "SecondPractice" to "Libres 2", "ThirdPractice" to "Libres 3",
                        "SprintQualifying" to "Clasificación sprint", "Sprint" to "Sprint", "Qualifying" to "Clasificación")) {
                    at(r.optJSONObject(k))?.let { list.add(Session(n, it)) }
                }
                at(r)?.let { list.add(Session("Carrera", it)) }
            }
            list.sortBy { it.at }
            val e = if (r == null || list.isEmpty()) null else Event(r.optString("raceName"), list)
            cal = e
            calAt = now
            e
        } catch (e: Exception) {
            cal
        }
    }

    private fun fromPitwall(prefs: Prefs): Event? {
        return try {
            val u = java.net.URI(prefs.pitwallUrl.trim())
            val tok = (u.query ?: "").split("&").firstOrNull { it.startsWith("token=") }
            val url = u.scheme + "://" + u.authority + "/api/standings?series=f1" + (if (tok != null) "&$tok" else "")
            val now = System.currentTimeMillis()
            val txt = raw?.takeIf { now - rawAt < 300_000L } ?: Xtream.http(url).also {
                raw = it
                rawAt = now
            }
            val next = JSONObject(txt).optJSONObject("next") ?: return null
            val arr = next.optJSONArray("sessions") ?: return null
            val parse = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val list = ArrayList<Session>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val at: Long = (
                    try {
                        parse.parse(o.optString("at"))?.time
                    } catch (e: Exception) {
                        null
                    }
                    ) ?: continue
                list.add(Session(o.optString("name"), at))
            }
            list.sortBy { it.at }
            if (list.isEmpty()) null else Event(next.optString("name"), list)
        } catch (e: Exception) {
            null
        }
    }

    /** Sesión en curso (hasta 2 h después de empezar) o la siguiente. */
    fun current(e: Event, now: Long): Session? = e.sessions.firstOrNull { it.at + 2 * 3600_000L >= now }

    /** De 12 h antes de la primera sesión a 3 h después de la última: es "fin de semana de F1". */
    fun isWeekend(e: Event, now: Long): Boolean =
        now >= e.sessions.first().at - 12 * 3600_000L && now <= e.sessions.last().at + 3 * 3600_000L

    fun countdown(at: Long, now: Long): String {
        val mins = (at - now) / 60_000
        return when {
            mins <= 0 -> "EN DIRECTO"
            mins < 60 -> "EN $mins MIN"
            mins < 48 * 60 -> "EN " + (mins / 60) + " H " + (mins % 60) + " MIN"
            else -> "EN " + (mins / 1440) + " DÍAS"
        }
    }
}
