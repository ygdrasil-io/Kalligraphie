@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.scaler

import org.graphiks.kalligraphie.api.DesignBounds
import org.graphiks.kalligraphie.api.FontMetrics
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.font.sfnt.ParsedTrueTypeFont
import org.graphiks.kalligraphie.font.sfnt.SfntReader
import org.graphiks.kalligraphie.font.sfnt.variation.MvarData
import org.graphiks.kalligraphie.font.sfnt.variation.MvarReader
import org.graphiks.kalligraphie.font.sfnt.variation.MvarValueTags
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FontMetricsReaderTest {
    @Test
    fun readsFullOs2HheaHeadPostMetricsAndFlags() {
        val bytes = metricsFont(
            headBounds = DesignBounds(minX = -120, minY = -250, maxX = 1100, maxY = 960),
            hheaAscender = 920,
            hheaDescender = -230,
            hheaLineGap = 40,
            hheaAdvanceWidthMax = 1240,
            os2AvgCharWidth = 580,
            os2StrikeoutSize = 55,
            os2StrikeoutPosition = 290,
            os2FsSelection = 0x0080, // USE_TYPO_METRICS
            os2TypoAscender = 850,
            os2TypoDescender = -200,
            os2TypoLineGap = 100,
            os2XHeight = 520,
            os2CapHeight = 710,
            postUnderlinePosition = -110,
            postUnderlineThickness = 48,
        )
        val parsed = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(bytes, FontSourceProvenance("full-metrics.ttf"))),
        ).value
        val metrics = assertIs<FontOperationResult.Success<FontMetrics>>(
            FontMetricsReader.read(bytes, parsed, mvar = null, orderedAxes = emptyList()),
        ).value

        assertEquals(850f, metrics.ascender)
        assertEquals(-200f, metrics.descender)
        assertEquals(100f, metrics.lineGap)
        assertEquals(920f, metrics.hheaAscender)
        assertEquals(-230f, metrics.hheaDescender)
        assertEquals(40f, metrics.hheaLineGap)
        assertTrue(metrics.useTypoMetrics)
        assertEquals(DesignBounds(-120, -250, 1100, 960), metrics.bounds)
        assertEquals(580f, metrics.avgCharWidth)
        assertEquals(1240f, metrics.maxCharWidth)
        assertEquals(290f, metrics.strikeoutPosition)
        assertEquals(55f, metrics.strikeoutThickness)
        assertEquals(-110f, metrics.underlinePosition)
        assertEquals(48f, metrics.underlineThickness)
        assertTrue(metrics.hasUnderlineMetrics)
        assertTrue(metrics.hasStrikeoutMetrics)
        assertEquals(520f, metrics.xHeight)
        assertEquals(710f, metrics.capHeight)
    }

    @Test
    fun fallsBackToHheaAndClearsOptionalFlagsWhenOs2AndPostAreAbsent() {
        val bytes = metricsFont(
            headBounds = DesignBounds(-50, -200, 900, 800),
            hheaAscender = 820,
            hheaDescender = -180,
            hheaLineGap = 20,
            hheaAdvanceWidthMax = 950,
            includeOs2 = false,
            includePost = false,
        )
        val parsed = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(bytes, FontSourceProvenance("no-os2-post.ttf"))),
        ).value
        val metrics = assertIs<FontOperationResult.Success<FontMetrics>>(
            FontMetricsReader.read(bytes, parsed, mvar = null, orderedAxes = emptyList()),
        ).value

        assertEquals(820f, metrics.ascender)
        assertEquals(-180f, metrics.descender)
        assertEquals(20f, metrics.lineGap)
        assertEquals(820f, metrics.hheaAscender)
        assertEquals(-180f, metrics.hheaDescender)
        assertEquals(20f, metrics.hheaLineGap)
        assertFalse(metrics.useTypoMetrics)
        assertEquals(DesignBounds(-50, -200, 900, 800), metrics.bounds)
        assertEquals(0f, metrics.avgCharWidth)
        assertEquals(950f, metrics.maxCharWidth)
        assertEquals(0f, metrics.strikeoutPosition)
        assertEquals(0f, metrics.strikeoutThickness)
        assertFalse(metrics.hasUnderlineMetrics)
        assertFalse(metrics.hasStrikeoutMetrics)
    }

    @Test
    fun appliesMvarDeltasToStrikeoutPositionAndThickness() {
        val bytes = metricsFont(
            os2StrikeoutSize = 50,
            os2StrikeoutPosition = 300,
        )
        val parsed = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(bytes, FontSourceProvenance("mvar-strikeout.ttf"))),
        ).value
        val mvarTable = buildSingleAxisMvar(
            listOf(
                MvarValueTags.STRIKEOUT_OFFSET to 25,
                MvarValueTags.STRIKEOUT_SIZE to 14,
            ),
        )
        val mvar = assertIs<FontOperationResult.Success<MvarData>>(
            MvarReader.read(mvarTable, expectedAxisCount = 1),
        ).value
        val metrics = assertIs<FontOperationResult.Success<FontMetrics>>(
            FontMetricsReader.read(bytes, parsed, mvar = mvar, orderedAxes = listOf(1.0)),
        ).value

        assertEquals(325f, metrics.strikeoutPosition)
        assertEquals(64f, metrics.strikeoutThickness)
    }

    @Test
    fun appliesMvarHorizontalDeltasConsistentlyToHheaAndBlocksMvarLeakWhenBaseTableIsAbsent() {
        // OS/2 absent + post absent + MVAR declares hasc/undo/stro -> hheaAscender matches ascender + MVAR,
        // while underline/strikeout remain 0 with has*Metrics == false (no MVAR leak onto missing base tables).
        val bytes = metricsFont(
            hheaAscender = 800,
            hheaDescender = -200,
            hheaLineGap = 10,
            includeOs2 = false,
            includePost = false,
        )
        val parsed = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(bytes, FontSourceProvenance("mvar-hhea.ttf"))),
        ).value
        val mvarTable = buildSingleAxisMvar(
            listOf(
                MvarValueTags.HORIZONTAL_ASCENDER to 40,
                MvarValueTags.HORIZONTAL_DESCENDER to -15,
                MvarValueTags.HORIZONTAL_LINE_GAP to 5,
                MvarValueTags.UNDERLINE_OFFSET to -20,
                MvarValueTags.UNDERLINE_SIZE to 30,
                MvarValueTags.STRIKEOUT_OFFSET to 50,
                MvarValueTags.STRIKEOUT_SIZE to 20,
            ),
        )
        val mvar = assertIs<FontOperationResult.Success<MvarData>>(MvarReader.read(mvarTable, expectedAxisCount = 1)).value
        val metrics = assertIs<FontOperationResult.Success<FontMetrics>>(
            FontMetricsReader.read(bytes, parsed, mvar = mvar, orderedAxes = listOf(1.0)),
        ).value

        assertEquals(840f, metrics.ascender)
        assertEquals(840f, metrics.hheaAscender)
        assertEquals(-215f, metrics.descender)
        assertEquals(-215f, metrics.hheaDescender)
        assertEquals(15f, metrics.lineGap)
        assertEquals(15f, metrics.hheaLineGap)
        assertFalse(metrics.hasUnderlineMetrics)
        assertEquals(0f, metrics.underlinePosition)
        assertEquals(0f, metrics.underlineThickness)
        assertFalse(metrics.hasStrikeoutMetrics)
        assertEquals(0f, metrics.strikeoutPosition)
        assertEquals(0f, metrics.strikeoutThickness)
    }

    @Test
    fun requiresOs2Version4ForUseTypoMetricsAndValidThicknessForUnderlineAndStrikeoutFlags() {
        // OS/2 v3 with bit 7 set must NOT enable useTypoMetrics; zero thicknesses clear usable flags; inverted head bounds collapse to zero.
        val bytes = metricsFont(
            os2Version = 3,
            os2FsSelection = 0x0080,
            os2StrikeoutSize = 0,
            os2StrikeoutPosition = 0,
            postUnderlinePosition = 0,
            postUnderlineThickness = 0,
            invertedHeadBounds = true,
        )
        val parsed = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(bytes, FontSourceProvenance("os2-v3-zero-thick.ttf"))),
        ).value
        val metrics = assertIs<FontOperationResult.Success<FontMetrics>>(
            FontMetricsReader.read(bytes, parsed, mvar = null, orderedAxes = emptyList()),
        ).value

        assertFalse(metrics.useTypoMetrics)
        assertFalse(metrics.hasUnderlineMetrics)
        assertFalse(metrics.hasStrikeoutMetrics)
        assertEquals(DesignBounds(0, 0, 0, 0), metrics.bounds)
    }
}

private fun buildSingleAxisMvar(tagDeltas: List<Pair<String, Int>>): ByteArray {
    // Minimal MVAR v1.0 with 1 axis, 1 region (peak = 1.0, start = 0.0, end = 1.0), 1 item variation data subtable.
    val sorted = tagDeltas.sortedBy { it.first }
    val recordsBytes = sorted.size * 8
    val storeOffset = 12 + recordsBytes
    // VariationStore: format(2)=1, regionListOffset(4)=12, itemVariationDataCount(2)=1, dataOffset[0](4)=26
    // RegionList (14 bytes): axisCount(2)=1, regionCount(2)=1, region[0] start=0(2), peak=16384(2), end=16384(2) => 10 bytes -> pad/exact
    // Let's compute exact offsets inside store:
    val regionListOffset = 12 // 2 + 4 + 2 + 4
    val regionListSize = 4 + 6 // 10 bytes (axisCount=1, regionCount=1, start=0, peak=0x4000, end=0x4000)
    val dataOffset = regionListOffset + regionListSize // 22
    // ItemVariationData: itemCount(2)=sorted.size, wordDeltaCount(2)=1, regionIndexCount(2)=1, regionIndexes[0](2)=0, deltas: sorted.size * 2
    val dataSize = 8 + sorted.size * 2
    val total = storeOffset + dataOffset + dataSize
    val out = ByteArray(total)
    out.putU16(0, 1); out.putU16(2, 0) // major 1, minor 0
    out.putU16(4, 0) // reserved
    out.putU16(6, 8) // valueRecordSize
    out.putU16(8, sorted.size)
    out.putU16(10, storeOffset)
    for ((i, pair) in sorted.withIndex()) {
        val at = 12 + i * 8
        for (c in 0 until 4) out[at + c] = pair.first[c].code.toByte()
        out.putU16(at + 4, 0) // outerIndex
        out.putU16(at + 6, i) // innerIndex
    }
    // ItemVariationStore at storeOffset
    out.putU16(storeOffset, 1)
    out.putU32(storeOffset + 2, regionListOffset)
    out.putU16(storeOffset + 6, 1)
    out.putU32(storeOffset + 8, dataOffset)
    // RegionList
    val rAt = storeOffset + regionListOffset
    out.putU16(rAt, 1) // axisCount
    out.putU16(rAt + 2, 1) // regionCount
    out.putU16(rAt + 4, 0) // start = 0.0
    out.putU16(rAt + 6, 0x4000) // peak = 1.0
    out.putU16(rAt + 8, 0x4000) // end = 1.0
    // ItemVariationData
    val dAt = storeOffset + dataOffset
    out.putU16(dAt, sorted.size)
    out.putU16(dAt + 2, 1) // wordDeltaCount = 1 (all deltas are int16)
    out.putU16(dAt + 4, 1) // regionIndexCount = 1
    out.putU16(dAt + 6, 0) // regionIndexes[0] = 0
    for ((i, pair) in sorted.withIndex()) {
        out.putU16(dAt + 8 + i * 2, pair.second and 0xFFFF)
    }
    return out
}

private fun metricsFont(
    headBounds: DesignBounds = DesignBounds(0, 0, 1000, 1000),
    invertedHeadBounds: Boolean = false,
    hheaAscender: Int = 900,
    hheaDescender: Int = -200,
    hheaLineGap: Int = 0,
    hheaAdvanceWidthMax: Int = 1000,
    includeOs2: Boolean = true,
    os2Version: Int = 4,
    os2AvgCharWidth: Int = 500,
    os2StrikeoutSize: Int = 50,
    os2StrikeoutPosition: Int = 250,
    os2FsSelection: Int = 0,
    os2TypoAscender: Int = 800,
    os2TypoDescender: Int = -200,
    os2TypoLineGap: Int = 0,
    os2XHeight: Int = 500,
    os2CapHeight: Int = 700,
    includePost: Boolean = true,
    postUnderlinePosition: Int = -100,
    postUnderlineThickness: Int = 50,
): ByteArray {
    val head = ByteArray(54).also { b ->
        b.putU16(18, 1000)
        b.putU16(36, (if (invertedHeadBounds) 500 else headBounds.minX) and 0xFFFF)
        b.putU16(38, headBounds.minY and 0xFFFF)
        b.putU16(40, (if (invertedHeadBounds) 100 else headBounds.maxX) and 0xFFFF)
        b.putU16(42, headBounds.maxY and 0xFFFF)
    }
    val hhea = ByteArray(36).also { b ->
        b.putU16(4, hheaAscender and 0xFFFF)
        b.putU16(6, hheaDescender and 0xFFFF)
        b.putU16(8, hheaLineGap and 0xFFFF)
        b.putU16(10, hheaAdvanceWidthMax and 0xFFFF)
        b.putU16(34, 1)
    }
    val maxp = ByteArray(32).also { b -> b.putU32(0, 0x00010000); b.putU16(4, 2) }
    val fam = byteArrayOf(0, 'M'.code.toByte())
    val sty = byteArrayOf(0, 'R'.code.toByte())
    val name = ByteArray(34).also { b ->
        b.putU16(2, 2); b.putU16(4, 30)
        b.putU16(6, 3); b.putU16(8, 1); b.putU16(10, 0x0409); b.putU16(12, 1); b.putU16(14, 2); b.putU16(16, 0)
        b.putU16(18, 3); b.putU16(20, 1); b.putU16(22, 0x0409); b.putU16(24, 2); b.putU16(26, 2); b.putU16(28, 2)
        fam.copyInto(b, 30); sty.copyInto(b, 32)
    }
    val tables = linkedMapOf(
        "head" to head,
        "hhea" to hhea,
        "maxp" to maxp,
        "name" to name,
        "cmap" to byteArrayOf(0, 0, 0, 0),
        "hmtx" to byteArrayOf(0, 0, 0, 0),
    )
    if (includeOs2) {
        tables["OS/2"] = ByteArray(96).also { b ->
            b.putU16(0, os2Version)
            b.putU16(2, os2AvgCharWidth and 0xFFFF)
            b.putU16(4, 400)
            b.putU16(6, 5)
            b.putU16(26, os2StrikeoutSize and 0xFFFF)
            b.putU16(28, os2StrikeoutPosition and 0xFFFF)
            b.putU16(62, os2FsSelection and 0xFFFF)
            b.putU16(68, os2TypoAscender and 0xFFFF)
            b.putU16(70, os2TypoDescender and 0xFFFF)
            b.putU16(72, os2TypoLineGap and 0xFFFF)
            b.putU16(86, os2XHeight and 0xFFFF)
            b.putU16(88, os2CapHeight and 0xFFFF)
        }
    }
    if (includePost) {
        tables["post"] = ByteArray(32).also { b ->
            b.putU32(0, 0x00030000)
            b.putU16(8, postUnderlinePosition and 0xFFFF)
            b.putU16(10, postUnderlineThickness and 0xFFFF)
        }
    }
    var off = 12 + tables.size * 16
    val offs = LinkedHashMap<String, Int>()
    for ((k, v) in tables) { offs[k] = off; off += (v.size + 3) and 3.inv() }
    val out = ByteArray(off)
    out.putU32(0, 0x00010000); out.putU16(4, tables.size)
    var cur = 12
    for ((k, v) in tables) {
        for (i in 0 until 4) out[cur + i] = k[i].code.toByte()
        out.putU32(cur + 8, offs.getValue(k))
        out.putU32(cur + 12, v.size)
        v.copyInto(out, offs.getValue(k))
        cur += 16
    }
    return out
}

private fun ByteArray.putU16(at: Int, v: Int) { this[at] = (v ushr 8).toByte(); this[at + 1] = v.toByte() }
private fun ByteArray.putU32(at: Int, v: Int) {
    this[at] = (v ushr 24).toByte(); this[at + 1] = (v ushr 16).toByte()
    this[at + 2] = (v ushr 8).toByte(); this[at + 3] = v.toByte()
}
