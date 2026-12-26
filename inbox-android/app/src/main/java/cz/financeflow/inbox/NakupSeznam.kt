package cz.financeflow.inbox

import org.json.JSONArray
import org.json.JSONObject

//  Čistá logika widgetu (bez Androidu – dá se spustit a otestovat na počítači).
//  Co je vidět = výtah z webu, přes něj odškrtnutí, která web ještě nezpracoval (akce v databázi),
//  a přes ně odškrtnutí, která telefon ještě neodeslal.
class Polozka(val id: String, val nazev: String, val pocet: String, val hotovo: Boolean)
class Seznam(val id: String, val nazev: String, val polozky: List<Polozka>) {
    val zbyva: Int get() = polozky.count { !it.hotovo }
}

object NakupLogika {
    /** Firebase vrací pole jako pole, ale po smazání prvků někdy jako objekt s čísly – umíme obojí. */
    private fun prvky(x: Any?): List<JSONObject> = when (x) {
        is JSONArray -> (0 until x.length()).mapNotNull { x.optJSONObject(it) }
        is JSONObject -> x.keys().asSequence().toList().sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }.mapNotNull { x.optJSONObject(it) }
        else -> emptyList()
    }

    fun slozit(vytah: JSONObject?, akceDb: JSONObject?, cekaji: JSONObject?): List<Seznam> =
        prvky(vytah?.opt("seznamy")).map { s ->
            val p = prvky(s.opt("polozky")).filter { it.optString("id").isNotEmpty() }.map { i ->
                val id = i.optString("id")
                val a = cekaji?.optJSONObject(id) ?: akceDb?.optJSONObject(id)
                val q = i.optDouble("q", 1.0)
                val pocet = if (q > 1) "${if (q % 1.0 == 0.0) q.toLong().toString() else q.toString().replace('.', ',')}×" else ""
                Polozka(id, i.optString("n"), pocet, a?.optBoolean("k") ?: i.optBoolean("k"))
            }
            //  odškrtnuté dolů, jinak pořadí z webu (sortedBy je stabilní)
            Seznam(s.optString("id"), s.optString("nazev"), p.sortedBy { it.hotovo })
        }

    /** Který seznam ukázat (smazaný nebo dosud nezvolený → první). */
    fun vybrany(sez: List<Seznam>, id: String): Seznam? = sez.firstOrNull { it.id == id } ?: sez.firstOrNull()

    fun dalsi(sez: List<Seznam>, id: String): String {
        if (sez.isEmpty()) return ""
        val i = sez.indexOfFirst { it.id == (vybrany(sez, id)?.id ?: "") }
        return sez[(i + 1) % sez.size].id
    }
}
