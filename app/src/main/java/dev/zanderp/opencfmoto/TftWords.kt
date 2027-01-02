// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

/** What [TftVoice] says, in words for the ear. No Android here: the sentences can be tried on any computer. */
internal object TftWords {
    /**
     * At the start. [hour] of the day; [temp] outside; [rain] the most probable rain of the next three hours, with the hour it
     * comes at, and [wet] when it is raining already; [sun] what the sun does next, hours and minutes, true when it sets;
     * [battery] of the phone; [service] kilometres to the service, negative when it is late. Null: not known, not said.
     */
    fun hello(name: String, hour: Int, temp: Int?, rain: Pair<Int, Int>?, wet: Boolean, sun: Triple<Int, Int, Boolean>?, battery: Int?, service: Int?): String {
        val s = ArrayList<String>()
        s.add((if (hour in 5..12) "Buongiorno" else if (hour in 13..17) "Buon pomeriggio" else "Buonasera") + (if (name.isBlank()) "." else " ${name.trim()}."))
        if (temp != null) s.add(when {
            temp == 0 -> "Fuori ci sono zero gradi."
            temp == 1 -> "Fuori c'è un grado."
            temp == -1 -> "Fuori c'è un grado sotto zero."
            temp < 0 -> "Fuori ci sono ${-temp} gradi sotto zero."
            else -> "Fuori ci sono $temp gradi."
        } + if (temp <= 3) " Attento all'asfalto freddo." else "")
        if (wet) s.add("Sta piovendo.") else if (rain != null) s.add(when {
            rain.first >= 60 -> "È probabile che piova ${around(rain.second)}."
            rain.first >= 35 -> "Potrebbe piovere ${around(rain.second)}."
            else -> "Niente pioggia nelle prossime tre ore."
        })
        if (sun != null) s.add((if (sun.third) "Il sole tramonta " else "Il sole sorge ") + clock(sun.first, sun.second) + ".")
        if (service != null && service <= 300) s.add(if (service < 0) "Il tagliando è scaduto da ${km(-service)}." else "Mancano ${km(service)} al tagliando.")
        if (battery != null && battery < 20) s.add("Il telefono è al $battery per cento.")
        s.add("Buona strada.")
        return s.joinToString(" ")
    }

    /** At the end: the ride, if there has been one. */
    fun bye(name: String, km: Double, ms: Long, bends: Int?): String {
        val to = if (name.isBlank()) "A presto." else "A presto, ${name.trim()}."
        if (km < 1) return to
        val min = ((ms + 30_000) / 60_000).toInt(); val h = min / 60; val m = min % 60
        val hours = if (h == 1) "un'ora" else "$h ore"; val minutes = if (m == 1) "un minuto" else "$m minuti"
        val time = when { min < 1 -> ""; h == 0 -> " in $minutes"; m == 0 -> " in $hours"; else -> " in $hours e $minutes" }
        return km(Math.round(km).toInt()).replaceFirstChar { it.uppercase() } + time + (if (bends != null && bends >= 5) ", con $bends curve" else "") + ". $to"
    }

    private fun km(n: Int) = if (n == 1) "un chilometro" else "$n chilometri"
    private fun around(h: Int) = if (h == 1) "verso l'una" else if (h == 0) "verso mezzanotte" else "verso le $h"
    private fun clock(h: Int, m: Int) = (if (h == 1) "all'una" else "alle $h") + if (m == 0) "" else " e $m"
}
