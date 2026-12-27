package io.github.norobb.longcut.voice

/** How signs shorten a street, and how one says it. The street's own language counts, not the listener's. */
private val SHORT = listOf(
    Regex("""\bC/\s?""") to "Calle ", Regex("""\bAvda\.?\s""") to "Avenida ", Regex("""\bAvgda\.?\s""") to "Avinguda ", Regex("""\bAv\.\s""") to "Avenida ",
    Regex("""\bCtra\.?\s""") to "Carretera ", Regex("""\bPça\.?\s""") to "Plaça ", Regex("""\bPza\.?\s""") to "Plaza ", Regex("""\bPº\s""") to "Paseo ",
    Regex("""(?<=\p{L})str\.(?=\s|$)""") to "straße", Regex("""\bStr\.(?=\s|$)""") to "Straße", Regex("""\bB(?:lv|v)?d\.?\s""") to "Boulevard ", Regex("""\bSt\.\s""") to "Saint ",
)

/** "A7" and "CV-736" are letters and a number, not a word. */
private val NUMBER = Regex("""\b(\p{Lu}{1,3})[- ]?(\d{1,4})\b""")

/** A street name the way it is said: one name of several, abbreviations in full, road numbers apart. */
fun spokenName(name: String): String {
    var s = name.substringBefore(';').substringBefore(" / ").trim()
    for ((short, long) in SHORT) s = s.replace(short, long)
    return s.replace(NUMBER, "$1 $2").trim()
}

/** Within a sentence, so not with a capital as on a sign. Names and abbreviations keep theirs. */
fun inSentence(s: String) = if (s.length > 1 && s[0].isUpperCase() && s[1].isLowerCase()) s[0].lowercase() + s.drop(1) else s

/** With a full stop the voice falls at the end instead of hanging in the air. */
fun closed(s: String) = s.trim().let { if (it.isEmpty() || it.last() in ".!?…") it else "$it." }
