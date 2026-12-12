@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.scaler

import org.graphiks.kalligraphie.api.DesignBounds
import org.graphiks.kalligraphie.api.FontMetrics
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.font.sfnt.ParsedTrueTypeFont
import org.graphiks.kalligraphie.font.sfnt.readInt16
import org.graphiks.kalligraphie.font.sfnt.readUInt16
import org.graphiks.kalligraphie.font.sfnt.slice
import org.graphiks.kalligraphie.font.sfnt.variation.MvarData
import org.graphiks.kalligraphie.font.sfnt.variation.MvarValueTags

/**
 * Builds the font-wide [FontMetrics] of a portable face at one instance.
 *
 * The defaults come from `OS/2` (with an `hhea` fallback for the vertical extents and a `post`
 * fallback for the underline), `head` for the font bounding box, and the `MVAR` deltas applied
 * afterwards. A missing or too-short optional table falls back to its secondary source or to zero
 * rather than failing, matching the face-level metadata philosophy that an unparseable optional
 * table collapses instead of rejecting the whole face.
 */
internal object FontMetricsReader {
    internal fun read(
        sourceBytes: ByteArray,
        parsedFont: ParsedTrueTypeFont,
        mvar: MvarData?,
        orderedAxes: List<Double>,
    ): FontOperationResult<FontMetrics> {
        val head = tableSlice(sourceBytes, parsedFont, "head")
        val os2 = tableSlice(sourceBytes, parsedFont, "OS/2")
        val hhea = tableSlice(sourceBytes, parsedFont, "hhea")
        val post = tableSlice(sourceBytes, parsedFont, "post")

        val hheaAsc = hhea?.takeIf { it.size >= HHEA_METRICS_END }?.let { readInt16(it, HHEA_ASCENDER_OFFSET) }
        val hheaDesc = hhea?.takeIf { it.size >= HHEA_METRICS_END }?.let { readInt16(it, HHEA_DESCENDER_OFFSET) }
        val hheaGap = hhea?.takeIf { it.size >= HHEA_METRICS_END }?.let { readInt16(it, HHEA_LINE_GAP_OFFSET) }
        val maxCharWidth = hhea?.takeIf { it.size >= HHEA_ADVANCE_WIDTH_MAX_END }
            ?.let { readUInt16(it, HHEA_ADVANCE_WIDTH_MAX_OFFSET)?.toInt() } ?: 0

        val os2Version = os2?.let { readUInt16(it, OS2_VERSION_OFFSET)?.toInt() }
        val typoAscender = os2?.takeIf { it.size >= OS2_TYPO_END }?.let { readInt16(it, OS2_TYPO_ASCENDER_OFFSET) }
        val typoDescender = os2?.takeIf { it.size >= OS2_TYPO_END }?.let { readInt16(it, OS2_TYPO_DESCENDER_OFFSET) }
        val typoLineGap = os2?.takeIf { it.size >= OS2_TYPO_END }?.let { readInt16(it, OS2_TYPO_LINE_GAP_OFFSET) }
        val useTypoMetrics = os2 != null && os2Version != null && os2Version >= 4 && os2.size >= OS2_TYPO_END &&
            (((readUInt16(os2, OS2_FS_SELECTION_OFFSET)?.toInt() ?: 0) and OS2_USE_TYPO_METRICS_MASK) != 0)
        val avgCharWidth = os2?.takeIf { it.size >= OS2_AVG_CHAR_WIDTH_END }
            ?.let { readInt16(it, OS2_AVG_CHAR_WIDTH_OFFSET) } ?: 0

        val hasOs2Strikeout = os2 != null && os2.size >= OS2_STRIKEOUT_END
        val strikeoutSize = if (hasOs2Strikeout) readInt16(os2, OS2_STRIKEOUT_SIZE_OFFSET) ?: 0 else 0
        val strikeoutPosition = if (hasOs2Strikeout) readInt16(os2, OS2_STRIKEOUT_POSITION_OFFSET) ?: 0 else 0

        val ascender = typoAscender ?: hheaAsc ?: 0
        val descender = typoDescender ?: hheaDesc ?: 0
        val lineGap = typoLineGap ?: hheaGap ?: 0

        val hasVerticalMetrics = os2 != null && os2Version != null && os2Version >= 2 && os2.size >= OS2_CAP_HEIGHT_END
        val xHeight = if (hasVerticalMetrics) readInt16(os2, OS2_X_HEIGHT_OFFSET) ?: 0 else 0
        val capHeight = if (hasVerticalMetrics) readInt16(os2, OS2_CAP_HEIGHT_OFFSET) ?: 0 else 0

        val hasPostUnderline = post != null && post.size >= POST_UNDERLINE_END
        val underlinePosition = if (hasPostUnderline) readInt16(post, POST_UNDERLINE_POSITION_OFFSET) ?: 0 else 0
        val underlineThickness = if (hasPostUnderline) readInt16(post, POST_UNDERLINE_THICKNESS_OFFSET) ?: 0 else 0

        val bounds = parseHeadBounds(head)

        val ascDelta = delta(mvar, MvarValueTags.HORIZONTAL_ASCENDER, orderedAxes)
        val descDelta = delta(mvar, MvarValueTags.HORIZONTAL_DESCENDER, orderedAxes)
        val gapDelta = delta(mvar, MvarValueTags.HORIZONTAL_LINE_GAP, orderedAxes)

        val effectiveUnderlinePos = if (hasPostUnderline) {
            (underlinePosition + delta(mvar, MvarValueTags.UNDERLINE_OFFSET, orderedAxes)).toFloat()
        } else 0f
        val effectiveUnderlineThick = if (hasPostUnderline) {
            (underlineThickness + delta(mvar, MvarValueTags.UNDERLINE_SIZE, orderedAxes)).toFloat()
        } else 0f
        val effectiveStrikeoutPos = if (hasOs2Strikeout) {
            (strikeoutPosition + delta(mvar, MvarValueTags.STRIKEOUT_OFFSET, orderedAxes)).toFloat()
        } else 0f
        val effectiveStrikeoutThick = if (hasOs2Strikeout) {
            (strikeoutSize + delta(mvar, MvarValueTags.STRIKEOUT_SIZE, orderedAxes)).toFloat()
        } else 0f

        return FontOperationResult.Success(
            FontMetrics(
                ascender = (ascender + ascDelta).toFloat(),
                descender = (descender + descDelta).toFloat(),
                lineGap = (lineGap + gapDelta).toFloat(),
                underlinePosition = effectiveUnderlinePos,
                underlineThickness = effectiveUnderlineThick,
                xHeight = (xHeight + delta(mvar, MvarValueTags.X_HEIGHT, orderedAxes)).toFloat(),
                capHeight = (capHeight + delta(mvar, MvarValueTags.CAP_HEIGHT, orderedAxes)).toFloat(),
                hheaAscender = ((hheaAsc ?: ascender) + ascDelta).toFloat(),
                hheaDescender = ((hheaDesc ?: descender) + descDelta).toFloat(),
                hheaLineGap = ((hheaGap ?: lineGap) + gapDelta).toFloat(),
                useTypoMetrics = useTypoMetrics,
                bounds = bounds,
                avgCharWidth = avgCharWidth.toFloat(),
                maxCharWidth = maxCharWidth.toFloat(),
                strikeoutPosition = effectiveStrikeoutPos,
                strikeoutThickness = effectiveStrikeoutThick,
                hasUnderlineMetrics = hasPostUnderline && effectiveUnderlineThick > 0f,
                hasStrikeoutMetrics = hasOs2Strikeout && effectiveStrikeoutThick > 0f,
            ),
        )
    }

    private fun parseHeadBounds(head: ByteArray?): DesignBounds {
        if (head == null || head.size < HEAD_BOUNDS_END) return DesignBounds(0, 0, 0, 0)
        val xMin = readInt16(head, HEAD_X_MIN_OFFSET) ?: return DesignBounds(0, 0, 0, 0)
        val yMin = readInt16(head, HEAD_Y_MIN_OFFSET) ?: return DesignBounds(0, 0, 0, 0)
        val xMax = readInt16(head, HEAD_X_MAX_OFFSET) ?: return DesignBounds(0, 0, 0, 0)
        val yMax = readInt16(head, HEAD_Y_MAX_OFFSET) ?: return DesignBounds(0, 0, 0, 0)
        return if (xMin <= xMax && yMin <= yMax) DesignBounds(xMin, yMin, xMax, yMax) else DesignBounds(0, 0, 0, 0)
    }

    private fun tableSlice(sourceBytes: ByteArray, parsedFont: ParsedTrueTypeFont, tag: String): ByteArray? {
        val record = parsedFont.tableRecords[tag] ?: return null
        return slice(sourceBytes, record)
    }

    private fun delta(mvar: MvarData?, valueTag: String, orderedAxes: List<Double>): Double =
        mvar?.delta(valueTag, orderedAxes) ?: 0.0

    private const val HEAD_X_MIN_OFFSET = 36
    private const val HEAD_Y_MIN_OFFSET = 38
    private const val HEAD_X_MAX_OFFSET = 40
    private const val HEAD_Y_MAX_OFFSET = 42
    private const val HEAD_BOUNDS_END = 44
    private const val OS2_VERSION_OFFSET = 0
    private const val OS2_AVG_CHAR_WIDTH_OFFSET = 2
    private const val OS2_AVG_CHAR_WIDTH_END = 4
    private const val OS2_STRIKEOUT_SIZE_OFFSET = 26
    private const val OS2_STRIKEOUT_POSITION_OFFSET = 28
    private const val OS2_STRIKEOUT_END = 30
    private const val OS2_FS_SELECTION_OFFSET = 62
    private const val OS2_FS_SELECTION_END = 64
    private const val OS2_USE_TYPO_METRICS_MASK = 0x0080
    private const val OS2_TYPO_ASCENDER_OFFSET = 68
    private const val OS2_TYPO_DESCENDER_OFFSET = 70
    private const val OS2_TYPO_LINE_GAP_OFFSET = 72
    private const val OS2_TYPO_END = 78
    private const val OS2_X_HEIGHT_OFFSET = 86
    private const val OS2_CAP_HEIGHT_OFFSET = 88
    private const val OS2_CAP_HEIGHT_END = 90
    private const val HHEA_ASCENDER_OFFSET = 4
    private const val HHEA_DESCENDER_OFFSET = 6
    private const val HHEA_LINE_GAP_OFFSET = 8
    private const val HHEA_METRICS_END = 10
    private const val HHEA_ADVANCE_WIDTH_MAX_OFFSET = 10
    private const val HHEA_ADVANCE_WIDTH_MAX_END = 12
    private const val POST_UNDERLINE_POSITION_OFFSET = 8
    private const val POST_UNDERLINE_THICKNESS_OFFSET = 10
    private const val POST_UNDERLINE_END = 12
}
