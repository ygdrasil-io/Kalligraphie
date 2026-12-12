package org.graphiks.kalligraphie.api

/**
 * Metadata for one `fvar` variation axis in design coordinates.
 *
 * @property tag four-character axis tag.
 * @property minValue minimum design value.
 * @property defaultValue default design value used by the font.
 * @property maxValue maximum design value.
 * @property nameId `name` table identifier for the axis name.
 * @property hidden whether the axis should be hidden from user interfaces.
 */
public data class FontVariationAxis(
    public val tag: String,
    public val minValue: Float,
    public val defaultValue: Float,
    public val maxValue: Float,
    public val nameId: Int,
    public val hidden: Boolean,
) {
    init {
        require(tag.length == 4) { "Font variation axis tags must contain exactly four characters." }
        require(minValue <= defaultValue && defaultValue <= maxValue) {
            "Font variation axis bounds must satisfy min <= default <= max."
        }
    }
}

/**
 * One `fvar` named instance expressed as a design-coordinate selection.
 *
 * @property index zero-based instance index in `fvar` order.
 * @property nameId `name` table identifier for the instance name.
 * @property postScriptNameId optional `name` table identifier for the PostScript name.
 * @property coordinates design coordinates selected by this instance.
 */
public data class FontNamedInstance(
    public val index: Int,
    public val nameId: Int,
    public val postScriptNameId: Int?,
    public val coordinates: FontVariationCoordinates,
) {
    init {
        require(index >= 0) { "Named instance index must be non-negative." }
    }
}

/**
 * Font-wide metrics in design units at a concrete instance.
 *
 * Values are not scaled to layout units; callers apply the instance's layout size.
 *
 * @property ascender ascent above the baseline in design units.
 * @property descender descent below the baseline in design units.
 * @property lineGap recommended additional spacing between lines in design units.
 * @property underlinePosition underline offset from the baseline in design units.
 * @property underlineThickness underline stroke thickness in design units.
 * @property xHeight x-height of the font in design units.
 * @property capHeight cap height of the font in design units.
 * @property hheaAscender ascender from `hhea` (plus `MVAR` `hasc` delta) in design units (defaults to [ascender]).
 * @property hheaDescender descender from `hhea` (plus `MVAR` `hdsc` delta) in design units (defaults to [descender]).
 * @property hheaLineGap line gap from `hhea` (plus `MVAR` `hlgp` delta) in design units (defaults to [lineGap]).
 * @property useTypoMetrics whether `OS/2` version >= 4 sets `USE_TYPO_METRICS` (bit 7) and provides `sTypo*` fields.
 * @property bounds font-wide bounding box from `head` (`xMin`, `yMin`, `xMax`, `yMax`) in design units.
 * @property avgCharWidth average character width from `OS/2.xAvgCharWidth` in design units.
 * @property maxCharWidth maximum advance width from `hhea.advanceWidthMax` in design units.
 * @property strikeoutPosition strikeout offset from the baseline in design units (`OS/2` + `MVAR`, `0` if `OS/2` absent).
 * @property strikeoutThickness strikeout stroke thickness in design units (`OS/2` + `MVAR`, `0` if `OS/2` absent).
 * @property hasUnderlineMetrics whether `post` published usable underline metrics (table present and effective thickness > 0).
 * @property hasStrikeoutMetrics whether `OS/2` published usable strikeout metrics (table present and effective thickness > 0).
 */
public data class FontMetrics(
    public val ascender: Float,
    public val descender: Float,
    public val lineGap: Float,
    public val underlinePosition: Float = 0f,
    public val underlineThickness: Float = 0f,
    public val xHeight: Float = 0f,
    public val capHeight: Float = 0f,
    public val hheaAscender: Float = ascender,
    public val hheaDescender: Float = descender,
    public val hheaLineGap: Float = lineGap,
    public val useTypoMetrics: Boolean = false,
    public val bounds: DesignBounds = DesignBounds(0, 0, 0, 0),
    public val avgCharWidth: Float = 0f,
    public val maxCharWidth: Float = 0f,
    public val strikeoutPosition: Float = 0f,
    public val strikeoutThickness: Float = 0f,
    public val hasUnderlineMetrics: Boolean = false,
    public val hasStrikeoutMetrics: Boolean = false,
)

/**
 * One `STAT` axis-value table in read-only form.
 *
 * @property axisTag four-character axis tag this value applies to.
 * @property format `STAT` axis-value table format.
 * @property values design values carried by this table entry.
 * @property flags `STAT` axis-value flags.
 * @property nameId `name` table identifier for this value.
 */
public data class StatAxisValue(
    public val axisTag: String,
    public val format: Int,
    public val values: List<Float>,
    public val flags: Int,
    public val nameId: Int,
) {
    init {
        require(axisTag.length == 4) { "STAT axis tags must contain exactly four characters." }
    }
}

/**
 * Read-only `STAT` table surface used to map instances to style attributes.
 *
 * @property axisValueTables axis-value tables declared by the `STAT` table.
 */
public data class StatTable(
    public val axisValueTables: List<StatAxisValue>,
)
