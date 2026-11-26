package com.example.baristabot

import kotlin.math.sqrt
import org.json.JSONObject

/** The recommender model from the notebook, running on the phone.
 *  Pipeline: fixed-bound 0-1 scaling -> K-means taste groups (trained offline, shipped in model.json)
 *  -> weighted-distance ranking, plus a per-user taste profile built from drink history. */

val FEATURES = listOf("strength", "milk_pct", "foam_level", "acidity",
    "bitterness", "sweetness", "body", "caffeine_mg")

// Same order as FEATURES. Must match BOUNDS in tools/export_model.py.
private val BOUNDS = listOf(1.0 to 5.0, 0.0 to 100.0, 0.0 to 5.0, 1.0 to 5.0,
    1.0 to 5.0, 1.0 to 5.0, 1.0 to 5.0, 0.0 to 160.0)
private const val MILK = 1
private const val CAFFEINE = 7
/** A candidate closer than this (RMS distance on the 0-1 scale) to a drink the user disliked is not suggested as "new". */
private const val DISLIKE_RADIUS = 0.19

private fun scale(feature: Int, v: Double): Double {
    val (lo, hi) = BOUNDS[feature]
    return ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0)
}

class Drink(
    val name: String, val category: String, val temperature: String, val flavorNotes: String,
    val cluster: Int, val raw: DoubleArray, val scaled: DoubleArray
)

class Rec(
    val name: String, val category: String, val temperature: String,
    val flavorNotes: String, val group: String, val match: Double,
    val cluster: Int = -1, val tag: String = ""
) {
    fun withTag(t: String) = Rec(name, category, temperature, flavorNotes, group, match, cluster, t)
}

data class Filters(val temperature: String? = null, val maxCaffeine: Double? = null, val noMilk: Boolean = false) {
    val isEmpty: Boolean get() = temperature == null && maxCaffeine == null && !noMilk
}

class TasteProfile(val vector: DoubleArray, val basedOn: List<String>)
class HistoryRecs(val basedOn: List<String>, val group: String, val recs: List<Rec>)
/** familiar = close to the user's taste; fresh = a drink from a different taste group. */
class MixedRecs(val basedOn: List<String>, val group: String, val familiar: List<Rec>, val fresh: List<Rec>)

class Recommender(modelJson: String) {
    val drinks: List<Drink>
    private val labels: List<String>
    private val centers: List<DoubleArray>
    private val index: Map<String, Int>

    init {
        val root = JSONObject(modelJson)
        val lab = root.getJSONArray("labels")
        labels = List(lab.length()) { lab.getString(it) }
        val cen = root.getJSONArray("centers")
        centers = List(cen.length()) { i ->
            val row = cen.getJSONArray(i)
            DoubleArray(row.length()) { row.getDouble(it) }
        }
        val arr = root.getJSONArray("drinks")
        drinks = List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val r = o.getJSONArray("raw")
            val raw = DoubleArray(FEATURES.size) { r.getDouble(it) }
            Drink(
                o.getString("name"), o.getString("category"), o.getString("temperature"),
                o.optString("flavor_notes", ""), o.getInt("cluster"), raw,
                DoubleArray(FEATURES.size) { scale(it, raw[it]) }
            )
        }
        index = drinks.withIndex().associate { it.value.name.lowercase() to it.index }
    }

    private fun nearestCluster(v: DoubleArray): Int = centers.indices.minByOrNull { ci ->
        centers[ci].indices.sumOf { f -> val d = centers[ci][f] - v[f]; d * d }
    }!!

    /** Drinks OUTSIDE the user's usual taste group: the closest untried drink from each *other* K-means
     *  group (best first), so the user explores different styles without going too far from what they like.
     *  With no history yet, it returns one representative drink per group. */
    fun discover(history: List<HistoryEntry>, topN: Int = 3, filters: Filters = Filters(),
                 exclude: Set<String> = emptySet(), tag: String = "New for you"): List<Rec> {
        val profile = tasteProfile(history)?.vector
        val tried = history.mapNotNull { findDrink(it.drinkName) }.toSet() + idx(exclude)
        val target = profile ?: DoubleArray(FEATURES.size) { f -> drinks.sumOf { it.scaled[f] } / drinks.size }
        val home = if (profile != null) nearestCluster(profile) else -1
        val all = rank(target, FEATURES.indices.toList(), null, drinks.size, mask(filters), tried)
        // Don't offer a "new" drink that is basically a drink the user already disliked (rating <= 2).
        val disliked = history.filter { (it.rating ?: 3) <= 2 }.mapNotNull { findDrink(it.drinkName) }.distinct()
        val ranked = all.filter { r ->
            val i = findDrink(r.name)!!
            disliked.none { gap(it, i) < DISLIKE_RADIUS }
        }.ifEmpty { all }
        val picked = mutableListOf<Rec>()
        val usedGroups = mutableSetOf<Int>()
        for (r in ranked) {                       // one drink per other group first
            if (r.cluster != home && usedGroups.add(r.cluster)) picked += r
            if (picked.size == topN) break
        }
        if (picked.size < topN) {                 // then fill up from the other groups
            for (r in ranked) {
                if (r.cluster != home && picked.none { it.name == r.name }) picked += r
                if (picked.size == topN) break
            }
        }
        if (picked.isEmpty()) picked += ranked.take(topN)
        return picked.map { it.withTag(tag) }
    }

    /** Two drinks that fit the user's taste + one new drink from another group. Null without history. */
    fun mixed(history: List<HistoryEntry>, filters: Filters = Filters(),
              exclude: Set<String> = emptySet()): MixedRecs? {
        val base = fromHistory(history, 2, filters, exclude) ?: return null
        val fresh = discover(history, 1, filters, exclude + base.recs.map { it.name })
        return MixedRecs(base.basedOn, base.group, base.recs.map { it.withTag("Based on your taste") }, fresh)
    }

    fun menuNames(): List<String> = drinks.map { it.name }
    fun menuByCategory(): Map<String, List<String>> = drinks.groupBy({ it.category }, { it.name })
    fun findDrink(name: String): Int? = index[name.trim().lowercase()]
    fun describe(name: String): Drink = drinks[findDrink(name)!!]
    fun groupOf(d: Drink): String = labels[d.cluster]

    /** RMS distance between two menu drinks on the 0-1 scale. */
    private fun gap(a: Int, b: Int): Double =
        sqrt(FEATURES.indices.sumOf { f -> val d = drinks[a].scaled[f] - drinks[b].scaled[f]; d * d } / FEATURES.size)

    private fun mask(f: Filters) = BooleanArray(drinks.size) { i ->
        val d = drinks[i]
        (f.temperature == null || d.temperature == f.temperature || d.temperature == "hot-cold") &&
                (f.maxCaffeine == null || d.raw[CAFFEINE] <= f.maxCaffeine) &&
                (!f.noMilk || d.raw[MILK] == 0.0)
    }

    /** Weighted distance on the 0-1 scale; similarity = 1 - distance. */
    private fun rank(
        target: DoubleArray, cols: List<Int>, weights: DoubleArray?, topN: Int,
        mask: BooleanArray, exclude: Set<Int> = emptySet()
    ): List<Rec> {
        val wSum = cols.sumOf { weights?.get(it) ?: 1.0 }
        return drinks.indices
            .map { i ->
                var acc = 0.0
                for (c in cols) {
                    val diff = drinks[i].scaled[c] - target[c]
                    acc += (weights?.get(c) ?: 1.0) * diff * diff
                }
                i to 1 - sqrt(acc / wSum)
            }
            .sortedByDescending { it.second }
            .filter { mask[it.first] && it.first !in exclude }
            .take(topN)
            .map { (i, sim) ->
                val d = drinks[i]
                Rec(d.name, d.category, d.temperature, d.flavorNotes, labels[d.cluster],
                    Math.round(sim * 1000) / 1000.0, d.cluster)
            }
    }

    /** prefs: raw values for any of FEATURES. With a taste profile, features the user did NOT
     *  mention come from the profile (weight 0.5) and stated ones dominate (weight 3). */
    private fun idx(names: Set<String>): Set<Int> = names.mapNotNull { findDrink(it) }.toSet()

    fun recommend(prefs: Map<String, Double>, profile: DoubleArray? = null, topN: Int = 3,
                  filters: Filters = Filters(), exclude: Set<String> = emptySet()): List<Rec> {
        val given = FEATURES.indices.filter { FEATURES[it] in prefs }
        require(given.isNotEmpty()) { "Give at least one drink preference." }
        val user = DoubleArray(FEATURES.size)
        for (i in given) user[i] = scale(i, prefs.getValue(FEATURES[i]))
        if (profile == null) return rank(user, given, null, topN, mask(filters), idx(exclude))
        val target = profile.copyOf()
        for (i in given) target[i] = user[i]
        val w = DoubleArray(FEATURES.size) { if (it in given) 3.0 else 0.5 }
        return rank(target, FEATURES.indices.toList(), w, topN, mask(filters), idx(exclude))
    }

    fun similarTo(name: String, topN: Int = 3, filters: Filters = Filters(),
                  exclude: Set<String> = emptySet()): List<Rec> {
        val i = findDrink(name) ?: throw IllegalArgumentException("'$name' is not on the menu")
        return rank(drinks[i].scaled, FEATURES.indices.toList(), null, topN, mask(filters), setOf(i) + idx(exclude))
    }

    /** Mean of liked drinks (rating >= 4). If none are liked yet: neutral ones (unrated or 3).
     *  Disliked drinks (<= 2) are ignored. */
    fun tasteProfile(history: List<HistoryEntry>): TasteProfile? {
        val rows = history.mapNotNull { h -> findDrink(h.drinkName)?.let { it to h.rating } }
        val liked = rows.filter { (_, r) -> r != null && r >= 4 }.map { it.first }
        val use = liked.ifEmpty { rows.filter { (_, r) -> r == null || r == 3 }.map { it.first } }
        if (use.isEmpty()) return null
        val mean = DoubleArray(FEATURES.size) { f -> use.sumOf { drinks[it].scaled[f] } / use.size }
        return TasteProfile(mean, use.map { drinks[it].name }.distinct())
    }

    /** New drinks near the user's profile, preferring the K-means group nearest to it
     *  (the notebook's within_cluster idea). Drinks already tried are excluded. */
    fun fromHistory(history: List<HistoryEntry>, topN: Int = 3, filters: Filters = Filters(),
                    exclude: Set<String> = emptySet()): HistoryRecs? {
        val profile = tasteProfile(history) ?: return null
        val tried = history.mapNotNull { findDrink(it.drinkName) }.toSet() + idx(exclude)
        var m = mask(filters)
        val c = centers.indices.minByOrNull { ci ->
            centers[ci].indices.sumOf { f -> val d = centers[ci][f] - profile.vector[f]; d * d }
        }!!
        val inGroup = BooleanArray(drinks.size) { m[it] && drinks[it].cluster == c }
        if (drinks.indices.count { inGroup[it] && it !in tried } >= topN) m = inGroup
        return HistoryRecs(profile.basedOn, labels[c],
            rank(profile.vector, FEATURES.indices.toList(), null, topN, m, tried))
    }
}