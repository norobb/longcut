package io.github.norobb.longcut.ui.welcome

import io.github.norobb.longcut.core.Feat

/** An image pair from `assets/photos.json`, reduced to the features ([Feat]). */
data class TastePair(val left: Set<Int>, val right: Set<Int>)

enum class Answer { LEFT, RIGHT, EITHER }

/**
 * Weight per feature in −1..1: mean over all answered pairs in which only one side has the feature.
 * "Either is fine" counts as 0 and so dampens a single other answer.
 */
fun tasteWeights(answers: Map<TastePair, Answer>): List<Float> = List(Feat.COUNT) { f ->
    val votes = answers.mapNotNull { (pair, answer) ->
        val onLeft = f in pair.left
        if (onLeft == (f in pair.right)) null
        else when (answer) {
            Answer.EITHER -> 0f
            else -> if ((answer == Answer.LEFT) == onLeft) 1f else -1f
        }
    }
    if (votes.isEmpty()) 0f else votes.sum() / votes.size
}
