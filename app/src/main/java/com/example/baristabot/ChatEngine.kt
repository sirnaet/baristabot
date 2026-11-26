package com.example.baristabot

/** Rule-based chat layer (no LLM, no network).
 *  - understands what you want with keyword rules (and remembers it within the chat)
 *  - asks the recommender model for drinks
 *  - answers in natural, varied language, including small talk and follow-ups like "sweeter". */

/** MIXED = taste-based + one new drink, FAMILIAR = only taste-based, DISCOVER = only drinks outside the usual. */
enum class ChatKind { NONE, PREFS, SIMILAR, MIXED, FAMILIAR, DISCOVER }

/** What the bot remembers during one conversation, so follow-ups work. */
class ChatContext {
    var kind: ChatKind = ChatKind.NONE
    var prefs: Map<String, Double> = emptyMap()
    var focus: Set<String> = emptySet()          // features the user actually talked about
    var filters: Filters = Filters()
    var labels: List<String> = emptyList()
    var similarTo: String? = null
    var lastDrink: String? = null                // top pick of the last answer
    val shown: MutableSet<String> = mutableSetOf() // drinks already suggested ("something else" skips them)
    var onlyNew: Boolean = false                   // true for "something new and sweet": skip drinks already tried

    fun clear() {
        kind = ChatKind.NONE; prefs = emptyMap(); focus = emptySet(); filters = Filters()
        labels = emptyList(); similarTo = null; lastDrink = null; shown.clear(); onlyNew = false
    }
}

class ChatReply(
    val text: String,
    val suggestions: List<Suggestion> = emptyList(),
    val quickReplies: List<String> = emptyList()
)

// ---------------- preference rules ----------------
// Order matters: specific / negated phrases first. A matched phrase is removed from the text,
// so later, more generic rules can't match it again ("not too sweet" must not also count as "sweet").
private class Rule(
    pattern: String,
    val vals: Map<String, Double> = emptyMap(),
    val temperature: String? = null,
    val maxCaffeine: Double? = null,
    val noMilk: Boolean = false,
    val label: String
) {
    val rx = Regex(pattern)
}

private class Parsed(val prefs: Map<String, Double>, val filters: Filters, val labels: List<String>)

private val NEGW = "not|isn't|less|low|never"
private val NEG = """(?:$NEGW)\s+(?:too\s+|very\s+|that\s+)?"""

private val RULES = listOf(
    Rule("""\b(?:no|without|zero|skip the)\s+milk\b|\bdairy[- ]?free\b|\bvegan\b|\bblack\b""",
        mapOf("milk_pct" to 0.0), noMilk = true, label = "no milk"),
    Rule("""\b(?:little|less|low|light|splash of|bit of)\s+milk\b""",
        mapOf("milk_pct" to 25.0), label = "a little milk"),
    Rule("""\b(?:milky|creamy|lots of milk|extra milk|more milk|a lot of milk|smooth and creamy)\b""",
        mapOf("milk_pct" to 80.0), label = "milky"),
    Rule("""\b(?:no|without|less)\s+(?:foam|froth)\b""", mapOf("foam_level" to 0.0), label = "no foam"),
    Rule("""\b(?:foamy|frothy|foam|froth)\b""", mapOf("foam_level" to 5.0), label = "foamy"),
    Rule("""\b(?:light[- ]bodied|light body|thin|watery)\b""", mapOf("body" to 2.0), label = "light body"),
    Rule("""\b$NEG(?:strong|intense|bold)\b|\b(?:mild|weak|gentle|easy|light)\b""",
        mapOf("strength" to 2.0), label = "mild"),
    Rule("""\b(?:strong|bold|intense|powerful|punchy|robust)\b""", mapOf("strength" to 5.0), label = "strong"),
    Rule("""\b$NEG(?:sweet|sugary)\b|\bunsweetened\b|\bno sugar\b""", mapOf("sweetness" to 1.0), label = "not sweet"),
    Rule("""\b(?:very|extra|super|really)\s+sweet\b|\bdessert(?:-like)?\b|\bindulgent\b|\btreat\b""",
        mapOf("sweetness" to 5.0), label = "very sweet"),
    Rule("""\b(?:sweet|sugary)\b""", mapOf("sweetness" to 4.0), label = "sweet"),
    Rule("""\b(?:$NEGW|no)\s+(?:too\s+|very\s+|that\s+)?bitter(?:ness)?\b|\bsmooth\b""",
        mapOf("bitterness" to 1.0), label = "smooth, not bitter"),
    Rule("""\b(?:bitter|dark|roasty)\b""", mapOf("bitterness" to 4.0), label = "bitter"),
    Rule("""\b(?:$NEGW|no)\s+(?:too\s+|very\s+|that\s+)?(?:acidic|acidity|sour|tart)\b""",
        mapOf("acidity" to 1.0), label = "low acidity"),
    Rule("""\b(?:acidic|bright|fruity|tangy|tart|citrusy|zesty|sour)\b""", mapOf("acidity" to 4.0), label = "bright"),
    Rule("""\b(?:full[- ]bodied|full body|heavy|rich|thick|velvety)\b""", mapOf("body" to 5.0), label = "rich body"),
    Rule("""\b(?:decaf|caffeine[- ]free|no caffeine|zero caffeine)\b""",
        mapOf("caffeine_mg" to 0.0), maxCaffeine = 20.0, label = "no caffeine"),
    Rule("""\b(?:low|less|little|reduced)\s+caffeine\b|\bnot too much caffeine\b|\bbefore bed\b|\bat night\b""",
        mapOf("caffeine_mg" to 40.0), maxCaffeine = 80.0, label = "low caffeine"),
    Rule("""\b(?:high|lots of|extra|more|max)\s+caffeine\b|\bwake me up\b|\bkick\b|\benergy\b|\bboost\b""",
        mapOf("caffeine_mg" to 150.0), label = "high caffeine"),
    Rule("""\b(?:iced|cold|chilled|over ice|refreshing)\b""", temperature = "iced", label = "iced"),
    Rule("""\b(?:hot|warm|steaming)\b""", temperature = "hot", label = "hot")
)

// ---------------- follow-ups that adjust the previous request ----------------
private class Comparative(pattern: String, val feature: String, val delta: Double, val label: String) {
    val rx = Regex(pattern)
}

private val COMPARATIVES = listOf(
    Comparative("""\b(?:sweeter|more sweet|more sugary)\b""", "sweetness", 1.0, "sweeter"),
    Comparative("""\b(?:less sweet|less sugary|not as sweet|not so sweet)\b""", "sweetness", -1.0, "less sweet"),
    Comparative("""\b(?:stronger|bolder|more strong|more intense)\b""", "strength", 1.0, "stronger"),
    Comparative("""\b(?:milder|weaker|gentler|less strong|less intense|not as strong)\b""", "strength", -1.0, "milder"),
    Comparative("""\b(?:milkier|creamier|more milk|more creamy)\b""", "milk_pct", 25.0, "milkier"),
    Comparative("""\b(?:less milk|less creamy|not as milky)\b""", "milk_pct", -25.0, "less milk"),
    Comparative("""\b(?:foamier|frothier|more foam|more froth)\b""", "foam_level", 1.0, "foamier"),
    Comparative("""\b(?:less foam|less froth|less foamy|less frothy)\b""", "foam_level", -1.0, "less foam"),
    Comparative("""\b(?:more bitter|bitterer)\b""", "bitterness", 1.0, "more bitter"),
    Comparative("""\b(?:less bitter|smoother|not as bitter)\b""", "bitterness", -1.0, "less bitter"),
    Comparative("""\b(?:more acidic|more acidity|brighter|more sour|tangier)\b""", "acidity", 1.0, "brighter"),
    Comparative("""\b(?:less acidic|less acidity|less sour|mellower)\b""", "acidity", -1.0, "less acidic"),
    Comparative("""\b(?:richer|fuller|heavier|thicker)\b""", "body", 1.0, "richer"),
    Comparative("""\b(?:lighter|thinner)\b""", "body", -1.0, "lighter"),
    Comparative("""\b(?:more caffeine|more caffeinated)\b""", "caffeine_mg", 40.0, "more caffeine"),
    Comparative("""\b(?:less caffeine|less caffeinated)\b""", "caffeine_mg", -40.0, "less caffeine")
)

// Same limits as the model (Recommender.kt / export_model.py).
private val LIMITS = mapOf(
    "strength" to (1.0 to 5.0), "milk_pct" to (0.0 to 100.0), "foam_level" to (0.0 to 5.0),
    "acidity" to (1.0 to 5.0), "bitterness" to (1.0 to 5.0), "sweetness" to (1.0 to 5.0),
    "body" to (1.0 to 5.0), "caffeine_mg" to (0.0 to 160.0)
)

// ---------------- intents & ratings ----------------
private val GREETING = Regex("""^(?:hi|hello|hey|yo|good (?:morning|afternoon|evening))\b""")
private val HELP_Q = Regex("""^help\b|\bwhat can you do\b|\bhow do(?:es)? this work\b""")
private val THANKS = Regex("""^(?:thanks|thank you|thx|ty|cheers|appreciate it|great thanks|perfect thanks)\b""")
private val HOW_ARE_YOU = Regex("""\bhow are you\b|\bhow's it going\b|\bhow are things\b""")
private val WHO = Regex("""\bwho are you\b|\bwhat are you\b|\byour name\b|\bwho made you\b|\bwhat is this app\b""")
private val BYE = Regex("""^(?:bye|goodbye|see you|see ya|goodnight|that's all|that is all|i'm done)\b""")
private val YES = Regex("""^(?:yes|yeah|yep|yup|sure|ok|okay|please|go on|go ahead|sounds good|perfect|great)\b""")
private val NO = Regex("""^(?:no|nope|nah|no thanks|i'm good|im good)\b""")
private val MORE = Regex("""^(?:another|more|next|again)\b|\b(?:something else|something different|anything else|other options|another one|more options|what else|show me more|different one)\b""")
private val FOLLOW_UP = Regex("""^(?:and|also|but|plus|with|make it|what about|how about|can (?:it|you make it)|even|a bit|a little)\b""")

private val PICK = Regex("""\b(?:i'll have|i will have|i'll take|i will take|i'll go with|i'll try|i'll order|i choose|i pick|i'm having|i'm going with|let me have|can i have|can i get)\b|\bi want (?:the|a|an)\b""")
private val FAVOURITE_Q = Regex("""\bfavou?rites?\b|\bmost (?:often|picked|ordered)\b|what do i (?:usually|normally|always) (?:have|get|order|pick)|\bmy picks\b""")
private val LAST_Q = Regex("""\blast time\b|\blast drink\b|\bmy last (?:one|pick|order)\b|what did i (?:pick|choose)\b""")

private val DISCOVER_Q = Regex("""\bsomething new\b|\bsurprise me\b|\bnew drinks?\b|\btry something new\b|\boutside (?:of )?my (?:usual|history|taste|comfort zone)\b|\bbeyond my (?:usual|history|taste)\b|\bexplore\b|\badventurous\b|\bhaven't tried\b|\bsomething i haven't\b|\bmix it up\b|\bnot (?:something )?i(?:'ve| have) had\b|\bnever (?:tried|had|tasted)\b|\bnew to me\b|\bout of my (?:usual|comfort zone)\b|\bbranch(?:ing)? out\b|\bstep(?:ping)? outside\b|\b(?:different|other) (?:from|than) my (?:usual|history|taste|picks)\b|\b(?:switch|change|shake) (?:it|things) up\b|\bbored (?:of|with) my usual\b""")
private val FAMILIAR_Q = Regex("""\b(?:based on|from|using) (?:my )?(?:history|taste|past picks|picks|what i(?:'ve| have) (?:had|picked))\b|\bmore like my (?:taste|usual|history|picks)\b|\blike my usual\b|\bwhat i usually like\b""")

private val MENU_Q = Regex("""\bmenu\b|what do you (?:have|serve|sell)|what drinks|list (?:all )?(?:the )?drinks""")
private val HISTORY_Q = Regex("""(?:show|list|see|view)\s+(?:me\s+)?(?:my|past|previous)\s+(?:history|drinks)|what (?:have|did) i (?:have|had|drink|drank|order|ordered)\b|^my history\z""")
private val SIMILAR = Regex("""\bsimilar\b|\bmore like\b|\bsame as\b|\binstead of\b|\b(?:something|anything|drinks?|one|stuff)\s+like\b""")
private val LOG_VERB = Regex("""\b(?:had|drank|ordered|tried|got|picked)\b|\bmy\s+(?:usual|last|go-to|regular|favou?rite)\b""")
private val STRONG_CUE = Regex("""\b(?:loved|liked|enjoyed|hated|disliked|rate|rated)\b|(?:did not|didn't|don't|do not)\s+(?:really\s+)?(?:like|enjoy)|\b[1-5]\s*(?:/\s*5|stars?)""")
private val REC_Q = Regex("""recommend|suggest|what should i|surprise|something|anything|usual|based on|my taste|my history|i'd like|i want|i feel like|in the mood|give me|choose|pick for me""")

private val EXPLICIT = Regex("""\b([1-5])\s*(?:/\s*5|stars?|out of 5)\b|\brat(?:e|ed|ing)\s+(?:it\s+|that\s+)?(?:a\s+)?([1-5])\b""")
private val RATING_RULES = listOf(
    Regex("""\b(?:hated|disliked|awful|terrible|horrible|yuck|gross|worst)\b|(?:did not|didn't|don't|do not)\s+(?:really\s+)?(?:like|enjoy)""") to 1,
    Regex("""\b(?:not (?:great|good|my thing)|meh|too (?:bitter|strong|sweet|weak|sour)|bad|disappointing)\b""") to 2,
    Regex("""\b(?:okay|ok|fine|alright|decent|average|so-so)\b""") to 3,
    Regex("""\b(?:liked|enjoyed|good|nice|tasty|solid|usual|regular|go-to)\b""") to 4,
    Regex("""\b(?:loved|love it|amazing|great|favou?rite|delicious|perfect|fantastic|best)\b""") to 5
)

private val HELP = """I recommend drinks from our menu. You can say things like:
• “Something strong with no milk”
• “Sweet, milky and iced”
• “Something like a Flat White”
• “I had a Latte and loved it” (I'll remember it)
• “Recommend something based on my history”
• “Surprise me” (new drinks outside your usual)
Then refine it: “sweeter”, “less milk”, “make it iced”, “something else”."""

val STARTER_CHIPS = listOf("Something strong, no milk", "Sweet and milky", "Recommend something for me", "Surprise me", "Show the menu")

private val CLOSERS = listOf(
    "Want it sweeter, stronger or iced? Just say so.",
    "I can tweak this. Try “sweeter”, “less milk” or “something else”.",
    "Not quite right? Tell me what to change."
)

private class PickStat(val name: String, val count: Int, val avg: Double?)

private fun ratingChips(name: String) = listOf("I loved the $name", "I liked the $name", "I didn't like the $name")

private fun fmt(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else v.toString()
private fun <T> pick(items: List<T>): T = items.random()

class ChatEngine(private val rec: Recommender) {

    // Longest names first so "Iced Latte" is found before "Latte".
    private val nameRegexes = rec.menuNames().sortedByDescending { it.length }
        .map { it to Regex("""\b${Regex.escape(it.lowercase())}s?\b""") }

    private fun norm(s: String) = s.lowercase().replace("’", "'").replace(Regex("""\s+"""), " ").trim()

    /** -> (drink names in order of appearance, text with those names blanked out). */
    private fun findDrinks(text: String): Pair<List<String>, String> {
        var t = text
        val hits = mutableListOf<Pair<Int, String>>()
        for ((name, rx) in nameRegexes) {
            val m = rx.find(t) ?: continue
            hits += m.range.first to name
            t = rx.replace(t) { " ".repeat(it.value.length) }
        }
        return hits.sortedBy { it.first }.map { it.second } to t.replace(Regex("""\s+"""), " ").trim()
    }

    private fun parse(text: String): Parsed {
        var t = text
        val prefs = LinkedHashMap<String, Double>()
        var temperature: String? = null
        var maxCaffeine: Double? = null
        var noMilk = false
        val labels = mutableListOf<String>()
        for (r in RULES) {
            val m = r.rx.find(t) ?: continue
            t = t.substring(0, m.range.first) + " " + t.substring(m.range.last + 1)
            r.vals.forEach { (k, v) -> prefs.putIfAbsent(k, v) }
            if (temperature == null) temperature = r.temperature
            if (maxCaffeine == null) maxCaffeine = r.maxCaffeine
            if (r.noMilk) noMilk = true
            labels += r.label
        }
        return Parsed(prefs, Filters(temperature, maxCaffeine, noMilk), labels)
    }

    private fun rating(text: String): Int? {
        EXPLICIT.find(text)?.let { m -> return m.groupValues[1].ifEmpty { m.groupValues[2] }.toInt() }
        for ((rx, value) in RATING_RULES) if (rx.containsMatchIn(text)) return value
        return null
    }

    private fun mergeFilters(old: Filters, new: Filters) = Filters(
        new.temperature ?: old.temperature,
        new.maxCaffeine ?: old.maxCaffeine,
        old.noMilk || new.noMilk
    )

    /** Starting point for "sweeter" / "less milk": the user's own value, else the last pick's value. */
    private fun baseValue(ctx: ChatContext, feature: String): Double {
        if (ctx.kind == ChatKind.PREFS) ctx.prefs[feature]?.let { return it }
        val anchor = if (ctx.kind == ChatKind.SIMILAR) ctx.similarTo else ctx.lastDrink
        anchor?.let { name -> rec.findDrink(name)?.let { i -> return rec.drinks[i].raw[FEATURES.indexOf(feature)] } }
        val (lo, hi) = LIMITS.getValue(feature)
        return (lo + hi) / 2
    }

    // ---------------- reply formatting ----------------
    private fun sugg(recs: List<Rec>) = recs.map { r ->
        val d = rec.describe(r.name)
        // scaled indices: 0 strength, 1 milk, 5 sweetness, 7 caffeine
        Suggestion(r.name, r.match, r.flavorNotes, r.category, r.temperature,
            d.scaled[0].toFloat(), d.scaled[1].toFloat(), d.scaled[5].toFloat(), d.scaled[7].toFloat(), r.tag)
    }

    private fun favouritesReply(hist: List<HistoryEntry>): ChatReply {
        if (hist.isEmpty()) return ChatReply(
            "I don't have any picks from you yet. Ask me for a recommendation and tap “I'll have this” on a drink, and I'll remember it.",
            quickReplies = STARTER_CHIPS)
        val stats = hist.groupBy { it.drinkName }.map { (name, list) ->
            val rated = list.mapNotNull { it.rating }
            PickStat(name, list.size, if (rated.isEmpty()) null else rated.average())
        }.sortedWith(compareByDescending<PickStat> { it.count }.thenByDescending { it.avg ?: 0.0 })
        val lines = stats.take(3).joinToString("\n") { st ->
            val times = if (st.count == 1) "time" else "times"
            val avg = st.avg?.let { ", average ${"%.1f".format(it)}/5" } ?: ""
            "• ${st.name}: picked ${st.count} $times$avg"
        }
        val top = stats[0].name
        return ChatReply(
            "Here's what I remember about your taste:\n$lines\n\nYour favourite so far looks like $top.",
            quickReplies = listOf("Something like $top", "Something new", "Show my history"))
    }

    private fun lastReply(hist: List<HistoryEntry>): ChatReply {
        val last = hist.firstOrNull()
            ?: return ChatReply("You haven't picked anything yet.", quickReplies = STARTER_CHIPS)
        val rated = if (last.rating != null) " and rated it ${last.rating}/5" else ""
        return if (last.rating == null) ChatReply(
            "Last time you picked ${last.drinkName}. How was it?", quickReplies = ratingChips(last.drinkName))
        else ChatReply(
            "Last time you picked ${last.drinkName}$rated.",
            quickReplies = listOf("Something like ${last.drinkName}", "Something new"))
    }

    private fun followUpChips(ctx: ChatContext): List<String> {
        val temp = if (ctx.filters.temperature == "iced") "Hot" else "Iced"
        return when (ctx.kind) {
            ChatKind.MIXED -> listOf("Something else", "Surprise me", "More like my taste", temp)
            ChatKind.FAMILIAR -> listOf("Something else", "Surprise me", "Sweeter", temp)
            ChatKind.DISCOVER -> listOf("Surprise me again", "More like my taste", "Sweeter", temp)
            else -> listOf("Something else", "Sweeter", "Stronger", temp)
        }
    }

    private fun helpReply() = ChatReply(HELP, quickReplies = STARTER_CHIPS)

    private fun menuReply() = "Here's our menu:\n" +
            rec.menuByCategory().entries.joinToString("\n") { (cat, names) ->
                "${cat.replaceFirstChar { it.uppercase() }}: ${names.joinToString(", ")}"
            }

    private fun historyReply(hist: List<HistoryEntry>): String {
        if (hist.isEmpty()) return "You haven't logged any drinks yet. Tell me what you had, e.g. “I had a Flat White and loved it”."
        return "Your recent drinks:\n" + hist.joinToString("\n") {
            if (it.rating != null) "• ${it.drinkName} (${it.rating}/5)" else "• ${it.drinkName} (not rated)"
        }
    }

    private fun describeReply(name: String): String {
        val d = rec.describe(name)
        val notes = if (d.flavorNotes.isNotEmpty()) " ${d.flavorNotes}." else ""
        val r = d.raw
        return "${d.name} (${d.category}, ${d.temperature}).$notes\n" +
                "Strength ${fmt(r[0])}/5 · Milk ${fmt(r[1])}% · Foam ${fmt(r[2])}/5 · Sweetness ${fmt(r[5])}/5 · " +
                "Bitterness ${fmt(r[4])}/5 · Caffeine ${fmt(r[7])} mg\n" +
                "Taste group: ${rec.groupOf(d)}."
    }

    private fun logAck(names: List<String>, rating: Int?): String {
        val joined = names.joinToString(" and ")
        return when {
            rating == null -> "Logged $joined. How was it? Tell me, e.g. “I loved the ${names[0]}” or “rate ${names[0]} 4”, and I'll tune your recommendations."
            rating >= 4 -> "Logged $joined ($rating/5). Great, I'll use that to learn your taste."
            rating == 3 -> "Logged $joined (3/5). Noted as neutral."
            else -> "Logged $joined ($rating/5). Noted, I won't base your recommendations on it."
        }
    }

    private fun askTaste(labels: List<String>): String {
        val heard = if (labels.isNotEmpty()) "Got it (${labels.joinToString(", ")}). " else ""
        return heard + "To narrow it down, tell me a bit about your taste: strong or mild, " +
                "black or milky, sweet or not? Or tell me about a drink you liked and I'll learn from it."
    }

    /** "It has strength 5/5 and no milk." for the features the user talked about. */
    private fun why(name: String, ctx: ChatContext): String? {
        val d = rec.describe(name)
        val parts = FEATURES.indices.filter { FEATURES[it] in ctx.prefs && FEATURES[it] in ctx.focus }.take(3).map { i ->
            val v = fmt(d.raw[i])
            when (FEATURES[i]) {
                "milk_pct" -> if (d.raw[i] == 0.0) "no milk" else "$v% milk"
                "caffeine_mg" -> "$v mg of caffeine"
                "foam_level" -> "foam $v/5"
                else -> "${FEATURES[i]} $v/5"
            }
        }
        if (parts.isEmpty()) return null
        val joined = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        return "It has $joined."
    }

    private fun compose(intro: String, recs: List<Rec>, ctx: ChatContext, tuned: Boolean, note: String): String {
        val top = recs[0]
        val sb = StringBuilder(intro)
        if (tuned) sb.append(" I've tuned it to your taste history.")
        sb.append(note).append("\n\n")
        val discover = ctx.kind == ChatKind.DISCOVER
        val openers = if (discover) listOf("I'd suggest trying", "How about trying", "Try")
        else listOf("My top pick is", "I'd go with", "I'd start with")
        sb.append(pick(openers)).append(" ${top.name}")
        if (top.flavorNotes.isNotEmpty()) sb.append(" (${top.flavorNotes})")
        sb.append(".")
        if (discover) sb.append(" It's from a different style (“${top.group}”).")
        if (ctx.kind == ChatKind.PREFS) why(top.name, ctx)?.let { sb.append(" ").append(it) }
        if (recs.size > 1) {
            val others = recs.drop(1).map { it.name }
            sb.append("\n\n").append(others.joinToString(" and "))
                .append(if (others.size == 1) " is" else " are")
                .append(if (discover) " also worth a try." else " also a good fit.")
        }
        sb.append("\n\n").append(pick(CLOSERS))
        return sb.toString()
    }

    private fun brief(r: Rec) = if (r.flavorNotes.isNotEmpty()) "${r.name} (${r.flavorNotes})" else r.name

    /** Two picks from the user's taste, plus one new drink from a different group. */
    private fun composeMixed(intro: String, mix: MixedRecs): String {
        val sb = StringBuilder(intro).append("\n\n")
        if (mix.familiar.isNotEmpty()) {
            sb.append("Because of your taste, I'd go with ").append(brief(mix.familiar[0]))
            if (mix.familiar.size > 1) sb.append(" or ").append(brief(mix.familiar[1]))
            sb.append(".\n\n")
        }
        if (mix.fresh.isNotEmpty()) {
            val n = mix.fresh[0]
            sb.append("And if you want something new, try ").append(brief(n))
                .append(". It's from a different style (“${n.group}”), so it's outside your usual.\n\n")
        }
        sb.append(pick(listOf(
            "Say “surprise me” for more new drinks, or “more like my taste” for familiar ones.",
            "Want more variety or something closer to your usual? Just ask.")))
        return sb.toString()
    }

    /** Runs the model for whatever the conversation is currently about and writes the answer. */
    private fun recommendFromContext(ctx: ChatContext, store: Store, more: Boolean = false): ChatReply {
        val hist = store.history(50)
        var recs: List<Rec> = emptyList()
        val intro: String
        var tuned = false
        var note = ""
        var mixedInfo: MixedRecs? = null

        when (ctx.kind) {
            ChatKind.PREFS -> {
                val profile = rec.tasteProfile(hist)?.vector
                tuned = profile != null
                // "something new and sweet": also skip drinks the user has already tried
                val exclude = if (ctx.onlyNew) ctx.shown + hist.map { it.drinkName } else ctx.shown
                recs = rec.recommend(ctx.prefs, profile, 3, ctx.filters, exclude)
                if (recs.isEmpty() && ctx.filters.maxCaffeine != null && ctx.shown.isEmpty()) {
                    recs = rec.recommend(ctx.prefs, profile, 3, ctx.filters.copy(maxCaffeine = null), exclude)
                    note = " Nothing met your caffeine limit exactly, so these are the closest."
                }
                val l = ctx.labels.joinToString(", ")
                intro = pick(listOf("Got it: $l.", "Okay, $l.", "Sounds good: $l."))
            }
            ChatKind.SIMILAR -> {
                recs = rec.similarTo(ctx.similarTo!!, 3, ctx.filters, ctx.shown)
                intro = "If you like ${ctx.similarTo}, these are the closest."
            }
            ChatKind.MIXED -> {
                val mix = rec.mixed(hist, ctx.filters, ctx.shown)
                if (mix == null) {
                    // No history yet: show a few different styles to get started.
                    recs = rec.discover(hist, 3, ctx.filters, ctx.shown, "To get started")
                    intro = "I don't know your taste yet, so here are a few different styles to start with."
                } else {
                    mixedInfo = mix
                    recs = mix.familiar + mix.fresh
                    intro = "Based on ${mix.basedOn.joinToString(", ")}, your taste group is “${mix.group}”."
                }
            }
            ChatKind.FAMILIAR -> {
                val out = rec.fromHistory(hist, 3, ctx.filters, ctx.shown)
                    ?: return ChatReply(askTaste(ctx.labels), quickReplies = STARTER_CHIPS)
                recs = out.recs.map { it.withTag("Based on your taste") }
                intro = "Based on ${out.basedOn.joinToString(", ")}, your taste group is “${out.group}”."
            }
            ChatKind.DISCOVER -> {
                val hasHistory = rec.tasteProfile(hist) != null
                recs = rec.discover(hist, 3, ctx.filters, ctx.shown)
                intro = if (hasHistory) "Let's step outside your usual. These come from other taste groups but should still suit you."
                else "I don't know your taste yet, so here are a few very different styles to try."
            }
            ChatKind.NONE -> return helpReply()
        }

        if (recs.isEmpty()) {
            ctx.shown.clear() // start over next time
            return ChatReply(
                if (more) "That's everything that fits what you asked for. Want to loosen something, like the temperature or the milk?"
                else "Nothing on the menu fits all of that. Try loosening one of the requirements.",
                quickReplies = STARTER_CHIPS
            )
        }
        ctx.shown += recs.map { it.name }
        ctx.lastDrink = recs[0].name
        val text = mixedInfo?.let { composeMixed(intro, it) } ?: compose(intro, recs, ctx, tuned, note)
        return ChatReply(text, sugg(recs), followUpChips(ctx))
    }

    // ---------------- small talk ----------------
    private fun smallTalk(t: String, store: Store, ctx: ChatContext): ChatReply? {
        val inConversation = ctx.kind != ChatKind.NONE
        if (inConversation && MORE.containsMatchIn(t)) return recommendFromContext(ctx, store, more = true)
        if (THANKS.containsMatchIn(t)) return ChatReply(pick(listOf(
            "You're welcome! ☕ Enjoy your drink.",
            "Anytime! Let me know how it tastes and I'll remember it.",
            "Happy to help! ☕")))
        if (HOW_ARE_YOU.containsMatchIn(t)) return ChatReply(pick(listOf(
            "I'm doing great, thanks for asking! ☕ What are you in the mood for?",
            "Can't complain, I'm surrounded by coffee! What can I get you?")), quickReplies = STARTER_CHIPS)
        if (WHO.containsMatchIn(t)) return ChatReply(
            "I'm Barista Bot ☕. I suggest drinks from our menu using a model trained on each drink's flavour " +
                    "profile (strength, milk, sweetness and more), and I learn your taste from the drinks you tell me about.",
            quickReplies = STARTER_CHIPS)
        if (BYE.containsMatchIn(t)) return ChatReply("Enjoy your coffee! ☕ Come back any time.")
        if (HELP_Q.containsMatchIn(t)) return helpReply()
        if (GREETING.containsMatchIn(t)) return ChatReply(pick(listOf(
            "Hey there! ☕ Tell me what you're in the mood for and I'll find the right drink.",
            "Hi! ☕ Ready for a coffee? Tell me what you like, or ask for a recommendation.")), quickReplies = STARTER_CHIPS)
        if (NO.containsMatchIn(t)) return ChatReply("No problem! I'm here whenever you want another suggestion. ☕")
        if (YES.containsMatchIn(t)) {
            val last = ctx.lastDrink
            return if (inConversation && last != null) ChatReply(
                "Glad that works! If you go for $last, tell me how you liked it and I'll learn your taste.",
                quickReplies = listOf("Something else", "Show the menu"))
            else ChatReply("Great! What are you in the mood for?", quickReplies = STARTER_CHIPS)
        }
        return null
    }

    // ---------------- main entry point ----------------
    fun respond(text: String, store: Store, ctx: ChatContext = ChatContext()): ChatReply {
        val t = norm(text)
        if (t.isEmpty()) return helpReply()

        val (names, rest0) = findDrinks(t)

        // "sweeter", "less milk"... refine the previous request instead of starting over.
        var rest = rest0
        val adjust = LinkedHashMap<String, Double>()
        val adjLabels = mutableListOf<String>()
        if (names.isEmpty() && ctx.kind != ChatKind.NONE) {
            for (c in COMPARATIVES) {
                val m = c.rx.find(rest) ?: continue
                rest = rest.substring(0, m.range.first) + " " + rest.substring(m.range.last + 1)
                val (lo, hi) = LIMITS.getValue(c.feature)
                adjust[c.feature] = ((adjust[c.feature] ?: baseValue(ctx, c.feature)) + c.delta).coerceIn(lo, hi)
                adjLabels += c.label
            }
        }

        val parsed = parse(rest)
        val prefs = parsed.prefs
        val filters = parsed.filters
        val labels = parsed.labels
        val nothingParsed = prefs.isEmpty() && filters.isEmpty && adjust.isEmpty()

        // --- simple lookups and small talk ---
        if (names.isEmpty()) {
            if (MENU_Q.containsMatchIn(t)) return ChatReply(menuReply(), quickReplies = STARTER_CHIPS)
            if (HISTORY_Q.containsMatchIn(t)) return ChatReply(historyReply(store.history(8)))
            if (FAVOURITE_Q.containsMatchIn(t)) return favouritesReply(store.history(200))
            if (LAST_Q.containsMatchIn(t)) return lastReply(store.history(1))
            if (prefs.isEmpty() && adjust.isEmpty() && DISCOVER_Q.containsMatchIn(t)) {
                // "surprise me" / "something new": drinks outside the user's usual taste group
                val again = ctx.kind == ChatKind.DISCOVER   // asking again -> new surprises, same filters
                if (!again) ctx.shown.clear()
                ctx.filters = if (again) mergeFilters(ctx.filters, filters) else filters
                ctx.labels = labels
                ctx.kind = ChatKind.DISCOVER
                ctx.prefs = emptyMap(); ctx.focus = emptySet(); ctx.similarTo = null; ctx.onlyNew = false
                return recommendFromContext(ctx, store)
            }
            if (prefs.isEmpty() && adjust.isEmpty() && FAMILIAR_Q.containsMatchIn(t)) {
                // "based on my history" / "more like my taste": only drinks near the user's taste
                ctx.kind = ChatKind.FAMILIAR
                ctx.filters = filters; ctx.labels = labels; ctx.shown.clear()
                ctx.prefs = emptyMap(); ctx.focus = emptySet(); ctx.similarTo = null; ctx.onlyNew = false
                return recommendFromContext(ctx, store)
            }
            if (nothingParsed) smallTalk(t, store, ctx)?.let { return it }
        }

        // --- drinks mentioned: log / similar / describe ---
        if (names.isNotEmpty()) {
            val logging = LOG_VERB.containsMatchIn(t) || STRONG_CUE.containsMatchIn(t)
            val similar = SIMILAR.containsMatchIn(t)

            // "I'll have the Latte": remember the pick (rating comes later)
            if (PICK.containsMatchIn(t) && !similar && !STRONG_CUE.containsMatchIn(t)) {
                names.forEach { store.log(it, null) }
                ctx.lastDrink = names[0]
                val joined = names.joinToString(" and ")
                val intro = pick(listOf(
                    "Great choice! ☕ I've added $joined to your picks.",
                    "Nice pick! ☕ $joined is saved to your picks."))
                return ChatReply(
                    "$intro Tell me how you liked it afterwards and I'll remember it.",
                    quickReplies = ratingChips(names[0]) + "Something else")
            }

            if (!logging && !similar) {
                ctx.lastDrink = names[0]
                return ChatReply(describeReply(names[0]),
                    quickReplies = listOf("Something like ${names[0]}", "Show the menu"))
            }

            val parts = mutableListOf<String>()
            if (logging) {
                val r = rating(rest)
                names.forEach { store.log(it, r) }
                parts += logAck(names, r)
            }
            ctx.prefs = emptyMap(); ctx.focus = emptySet(); ctx.filters = filters
            ctx.labels = labels; ctx.shown.clear(); ctx.onlyNew = false
            if (similar) {
                ctx.kind = ChatKind.SIMILAR
                ctx.similarTo = names[0]
            } else {
                ctx.kind = ChatKind.MIXED
                ctx.similarTo = null
            }
            val r = recommendFromContext(ctx, store)
            if (r.suggestions.isNotEmpty() || similar) {
                parts += r.text
            } else {
                ctx.kind = ChatKind.NONE // nothing to recommend yet
            }
            return ChatReply(parts.joinToString("\n\n"), r.suggestions, r.quickReplies)
        }

        // --- said they had something that isn't on the menu ---
        if (LOG_VERB.containsMatchIn(t) && prefs.isEmpty() && filters.isEmpty) {
            return ChatReply("I don't see that on our menu.\n" + menuReply(), quickReplies = STARTER_CHIPS)
        }

        // --- comparatives: "sweeter", "less milk"... ---
        if (adjust.isNotEmpty()) {
            val anchor = if (ctx.kind == ChatKind.SIMILAR) ctx.similarTo else null
            val base: Map<String, Double> = when (ctx.kind) {
                ChatKind.PREFS -> ctx.prefs
                ChatKind.SIMILAR -> anchor?.let { n ->
                    rec.findDrink(n)?.let { i -> FEATURES.indices.associate { f -> FEATURES[f] to rec.drinks[i].raw[f] } }
                } ?: emptyMap()
                else -> emptyMap()
            }
            ctx.prefs = base + adjust + prefs
            ctx.focus = ctx.focus + adjust.keys + prefs.keys
            val anchorLabel = if (anchor != null) listOf("like $anchor") else emptyList()
            ctx.labels = (ctx.labels + anchorLabel + adjLabels + labels).distinct()
            ctx.filters = mergeFilters(ctx.filters, filters)
            ctx.kind = ChatKind.PREFS
            ctx.shown.clear()
            if (anchor != null) ctx.shown.add(anchor)
            return recommendFromContext(ctx, store)
        }

        // --- stated preferences ---
        if (prefs.isNotEmpty()) {
            val followUp = ctx.kind == ChatKind.PREFS && FOLLOW_UP.containsMatchIn(t)
            if (followUp) {
                ctx.prefs = ctx.prefs + prefs
                ctx.focus = ctx.focus + prefs.keys
                ctx.filters = mergeFilters(ctx.filters, filters)
                ctx.labels = (ctx.labels + labels).distinct()
            } else {
                ctx.prefs = prefs
                ctx.focus = prefs.keys.toSet()
                ctx.filters = filters
                ctx.labels = labels
                ctx.onlyNew = DISCOVER_Q.containsMatchIn(t)
            }
            ctx.kind = ChatKind.PREFS
            ctx.similarTo = null
            ctx.shown.clear()
            return recommendFromContext(ctx, store)
        }

        // --- only a filter ("iced", "decaf"): refine the current topic, or use history ---
        if (!filters.isEmpty) {
            if (ctx.kind != ChatKind.NONE) {
                ctx.filters = mergeFilters(ctx.filters, filters)
                ctx.labels = (ctx.labels + labels).distinct()
            } else {
                ctx.kind = ChatKind.MIXED
                ctx.filters = filters
                ctx.labels = labels
                ctx.prefs = emptyMap(); ctx.focus = emptySet(); ctx.similarTo = null; ctx.onlyNew = false
            }
            ctx.shown.clear()
            return recommendFromContext(ctx, store)
        }

        // --- a general request: use history, otherwise ask ---
        if (REC_Q.containsMatchIn(t)) {
            ctx.kind = ChatKind.MIXED
            ctx.filters = Filters(); ctx.labels = emptyList()
            ctx.prefs = emptyMap(); ctx.focus = emptySet(); ctx.similarTo = null; ctx.onlyNew = false
            ctx.shown.clear()
            return recommendFromContext(ctx, store)
        }

        return ChatReply(
            "Sorry, I didn't catch that. Tell me a taste (like “strong” or “sweet and milky”), " +
                    "a drink you like, or ask to see the menu.",
            quickReplies = STARTER_CHIPS
        )
    }
}