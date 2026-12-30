package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.nearest
import io.github.norobb.longcut.map.running
import java.text.Normalizer
import java.util.Locale

/** Where a point lies beside a way: [share] of the way's length from its start, [offM] to the side. */
data class Along(val share: Double, val offM: Double)

fun along(line: List<LatLon>, p: LatLon, at: DoubleArray = running(line)): Along {
    val near = nearest(line, p, at = at) ?: return Along(0.0, 0.0)
    val length = at.last()
    return Along(if (length > 0) near.m / length else 0.0, near.off)
}

/**
 * The stops in the order one passes them, without those that would make the straight hops from start
 * over the stops to the destination more than twice as long as the direct line.
 */
fun fitVia(line: List<LatLon>, stops: List<Hit>): List<Hit> {
    val at = running(line)
    val kept = stops.map { it to along(line, it.at, at).share }.sortedBy { it.second }.mapTo(mutableListOf()) { it.first }
    val from = line.first()
    val to = line.last()
    fun length(via: List<Hit>) = (listOf(from) + via.map { it.at } + listOf(to)).zipWithNext { a, b -> meters(a, b) }.sum()
    while (kept.isNotEmpty() && length(kept) > 2 * meters(from, to)) {
        kept.removeAt(kept.indices.minBy { i -> length(kept.filterIndexed { n, _ -> n != i }) })
    }
    return kept
}

/*
 * Simple wishes without an AI service, in the ten languages of the app. A word matches whole, with a
 * trailing * as a beginning. Accents are dropped on both sides.
 */
private val WORDS = mapOf(
    Like.SEA to "meer* meeres* kuste* strand* ufer* wasser* seeufer* fluss* bach am+see zum+see sea seaside seafront seashore ocean* coast* beach* shore* water* river* lake* " +
        "promenade* mar mare mer playa* platja platges plage* spiaggia* spiagge praia* costa litoral* littoral* orilla* agua* aigua* acqua eau rio riu fiume* riviere* maritim* lungomare " +
        "lago* lac llac zee* kust kustlijn rivier* oever* morz* morsk* plazy plaze plazami plazach wybrzez* woda wody wodzie wode rzek* jezior* deniz* sahil* kıyı* kiyi* plaj* nehir* golun gole",
    Like.GREEN to "grun grune* grunes natur natura nature natuur naturpark wald* walder* park parks parkanlage* baume* green* forest* wood woods woodland* trees " +
        "verde verdes verdi verd bosque* parque* arboles bosc* parc parcs foret* bois verdure bosco* boschi parco parchi bos bossen groen* lasem lesie lasy lasu przez+las zielen* " +
        "przyrod* floresta* orman* yesil* doga doganin agaclik*",
    Like.HISTORIC to "altstadt* historisch* alte+stadt alten+stadt burg old+town historic* history casco+antiguo casco+viejo casc+antic nucli+antic centre+historique vieille+ville " +
        "historique* centro+storico storic* oude+stad oude+centrum binnenstad starowk* stare+miasto starym+miescie zabytk* historyczn* cidade+velha eski+sehir tarih*",
    Like.VIEW to "aussicht* ausblick* panoram* view* scenic vista vistas mirador* vistes vue vues belvedere veduta* uitzicht* widok* miradour* manzara*",
    Like.QUIET to "ruhig* ruhe leise* stille abgelegen* abseits quiet* peaceful calm calmo calma tranquil* silencios* calme* paisible* silenzios* rustig* spokoj* cich* sossegad* sakin* sessiz* huzurlu",
    Like.SHADE to "schatten* schattig* shade* shady shadow* sombra* ombra* ombre* ombrag* schaduw* cien cieniu cienist* golge*",
)

/** Said with a "no", and still a wish for something. */
private val UNLESS = mapOf(
    Like.QUIET to "weg+vom+verkehr fern+vom+verkehr abseits+vom+verkehr kein+verkehr keinen+verkehr wenig+verkehr ohne+verkehr keine+autos ohne+autos no+traffic less+traffic little+traffic " +
        "without+traffic away+from+traffic away+from+the+traffic no+cars without+cars away+from+cars away+from+the+cars sin+trafico sin+coches lejos+del+trafico sense+transit sense+cotxes " +
        "lluny+del+transit sans+voitures sans+voiture sans+circulation loin+de+la+circulation loin+du+trafic senza+traffico senza+auto lontano+dal+traffico geen+verkeer zonder+verkeer " +
        "weinig+verkeer weg+van+verkeer weg+van+het+verkeer geen+auto zonder+auto bez+samochodow bez+ruchu z+dala+od+ruchu sem+transito sem+carros longe+do+transito trafiksiz trafikten+uzak arabasız arabasiz",
    Like.SHADE to "no+sun out+of+the+sun nicht+in+der+sonne keine+sonne ohne+sonne aus+der+sonne sin+sol sense+sol sans+soleil senza+sole niet+in+de+zon uit+de+zon bez+słonca sem+sol gunessiz",
)

/** A clause with one of these asks for nothing, wherever it stands: "am Meer will ich nicht", "denizden uzak". */
private const val NOT = "nicht keins keines niet nie not never pas jamais non mai nunca ni nao degil istemiyorum istemem olmasin olmadan uzak " +
    "weg+vom weg+von away lejos loin lontano longe lluny"
/** These refuse only what follows: "by the sea without stairs". */
private const val WITHOUT = "kein keine keinen keiner keinem ohne no without avoid sin evitar sense sans eviter senza evita evitare geen zonder vermijd bez unikaj omijaj sem"
/** Splitting here keeps "not through town but by the sea". */
private const val BUT = "but aber sondern doch pero sino mais ma maar ale lecz tylko porem mas ama fakat"

private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase(Locale.ROOT)

private fun pattern(words: String) = Regex(
    words.split(' ').joinToString("|", "(?<= )(?:", ")(?= )") { w -> plain(w).replace('+', ' ').replace("*", "\\p{L}*") },
)

private val wordPatterns by lazy { WORDS.mapValues { pattern(it.value) } }
private val unlessPatterns by lazy { UNLESS.mapValues { pattern(it.value) } }
private val notPattern by lazy { pattern(NOT) }
private val withoutPattern by lazy { pattern(WITHOUT) }
private val butPattern by lazy { pattern(BUT) }

/** The likes named in [words]; [language] is the app's, where a word means something else in it. */
fun likesIn(words: String, language: String): Set<Like> {
    val found = mutableSetOf<Like>()
    plain(words).replace(Regex("n['’]t\\b"), " not").split(Regex("[,.;:!?\\n]+")).forEach { sentence ->
        val spaced = " " + sentence.split(Regex("[^\\p{L}]+")).filter(String::isNotEmpty).joinToString(" ") + " "
        butPattern.split(spaced).forEach { part ->
            var clause = " ${part.trim()} "
            // Portuguese "no" is "in the"; Dutch "meer" is "more".
            if (language == "nl") clause = clause.replace(" meer ", " ")
            unlessPatterns.forEach { (like, p) -> if (p.containsMatchIn(clause)) { found += like; clause = p.replace(clause, "") } }
            if (language == "pt") clause = clause.replace(" no ", " ")
            if (!notPattern.containsMatchIn(clause)) {
                val asked = withoutPattern.find(clause)?.let { clause.substring(0, it.range.first) } ?: clause
                wordPatterns.forEach { (like, p) -> if (p.containsMatchIn(asked)) found += like }
            }
        }
    }
    return found
}

/**
 * What a wish means for a planned way: the answer of the AI service if there is one, else the simple
 * words. Null = nothing understood without a service; its error is thrown if the words say nothing either.
 */
suspend fun understandWay(words: String, language: String, ai: (suspend () -> Wish)?): Wish? {
    val simple = likesIn(words, language).takeIf { it.isNotEmpty() }?.let { Wish(null, null, null, it) }
    if (ai == null) return simple
    return try { ai() } catch (e: AiException) { simple ?: throw e }
}
