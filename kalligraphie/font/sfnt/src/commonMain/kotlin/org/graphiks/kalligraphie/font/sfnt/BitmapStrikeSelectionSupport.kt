@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import kotlin.math.abs
import org.graphiks.kalligraphie.api.BitmapStrike
import org.graphiks.kalligraphie.api.BitmapStrikeSelection

/**
 * Selects the index of the best matching strike from [candidates] for [requested] under [policy].
 *
 * Returns `-1` when no candidate matches, or `-2` when the selected strike appears more than once
 * in [candidates] (duplicate strike declaration).
 */
internal fun selectBitmapStrikeIndex(
    candidates: List<BitmapStrike>,
    requested: BitmapStrike,
    policy: BitmapStrikeSelection,
): Int {
    var exactIndex = -1
    for (i in candidates.indices) {
        if (candidates[i] == requested) {
            if (exactIndex >= 0) return -2
            exactIndex = i
        }
    }
    if (exactIndex >= 0 || policy == BitmapStrikeSelection.EXACT_ONLY) {
        return exactIndex
    }
    // NEAREST_FOR_SCALING: among strikes of matching bitDepth, prefer the smallest strike with
    // ppemX >= reqX && ppemY >= reqY (clean downscaling); otherwise pick the largest strike.
    // Ties on area break deterministically by least aspect distortion, then ppemY, then ppemX.
    val reqX = requested.pixelsPerEmX.toLong()
    val reqY = requested.pixelsPerEmY.toLong()

    fun isBetterUp(cand: BitmapStrike, best: BitmapStrike): Boolean {
        val cArea = cand.pixelsPerEmX.toLong() * cand.pixelsPerEmY.toLong()
        val bArea = best.pixelsPerEmX.toLong() * best.pixelsPerEmY.toLong()
        if (cArea != bArea) return cArea < bArea
        val cAspect = abs(cand.pixelsPerEmX.toLong() * reqY - cand.pixelsPerEmY.toLong() * reqX)
        val bAspect = abs(best.pixelsPerEmX.toLong() * reqY - best.pixelsPerEmY.toLong() * reqX)
        if (cAspect != bAspect) return cAspect < bAspect
        if (cand.pixelsPerEmY != best.pixelsPerEmY) return cand.pixelsPerEmY < best.pixelsPerEmY
        return cand.pixelsPerEmX < best.pixelsPerEmX
    }

    fun isBetterDown(cand: BitmapStrike, best: BitmapStrike): Boolean {
        val cArea = cand.pixelsPerEmX.toLong() * cand.pixelsPerEmY.toLong()
        val bArea = best.pixelsPerEmX.toLong() * best.pixelsPerEmY.toLong()
        if (cArea != bArea) return cArea > bArea
        val cAspect = abs(cand.pixelsPerEmX.toLong() * reqY - cand.pixelsPerEmY.toLong() * reqX)
        val bAspect = abs(best.pixelsPerEmX.toLong() * reqY - best.pixelsPerEmY.toLong() * reqX)
        if (cAspect != bAspect) return cAspect < bAspect
        if (cand.pixelsPerEmY != best.pixelsPerEmY) return cand.pixelsPerEmY > best.pixelsPerEmY
        return cand.pixelsPerEmX > best.pixelsPerEmX
    }

    var bestUpIndex = -1
    var bestDownIndex = -1
    for (i in candidates.indices) {
        val c = candidates[i]
        if (c.bitDepth != requested.bitDepth) continue
        if (c.pixelsPerEmX >= requested.pixelsPerEmX && c.pixelsPerEmY >= requested.pixelsPerEmY) {
            if (bestUpIndex < 0 || isBetterUp(c, candidates[bestUpIndex])) {
                bestUpIndex = i
            }
        } else {
            if (bestDownIndex < 0 || isBetterDown(c, candidates[bestDownIndex])) {
                bestDownIndex = i
            }
        }
    }
    val chosen = if (bestUpIndex >= 0) bestUpIndex else bestDownIndex
    if (chosen < 0) return -1
    val chosenStrike = candidates[chosen]
    for (j in candidates.indices) {
        if (j != chosen && candidates[j] == chosenStrike) return -2
    }
    return chosen
}
