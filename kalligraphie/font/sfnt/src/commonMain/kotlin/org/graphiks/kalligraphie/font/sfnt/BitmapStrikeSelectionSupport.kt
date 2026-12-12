@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.BitmapStrike
import org.graphiks.kalligraphie.api.BitmapStrikeSelection

/**
 * Selects the index of the best matching strike from [candidates] for [requested] under [policy].
 *
 * Returns `-1` when no candidate matches (or `-2` when [requested] matches more than one candidate
 * identically, signaling a duplicate strike).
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
    // NEAREST_FOR_SCALING: filter to matching bit depth, pick smallest strike >= requested
    // (preferring clean downscaling), otherwise largest strike available.
    var bestUpIndex = -1
    var bestUpScore = Long.MAX_VALUE
    var bestDownIndex = -1
    var bestDownScore = -1L
    for (i in candidates.indices) {
        val c = candidates[i]
        if (c.bitDepth != requested.bitDepth) continue
        val area = c.pixelsPerEmX.toLong() * c.pixelsPerEmY.toLong()
        if (c.pixelsPerEmX >= requested.pixelsPerEmX && c.pixelsPerEmY >= requested.pixelsPerEmY) {
            if (area < bestUpScore) {
                bestUpScore = area
                bestUpIndex = i
            }
        } else {
            if (area > bestDownScore) {
                bestDownScore = area
                bestDownIndex = i
            }
        }
    }
    return if (bestUpIndex >= 0) bestUpIndex else bestDownIndex
}
