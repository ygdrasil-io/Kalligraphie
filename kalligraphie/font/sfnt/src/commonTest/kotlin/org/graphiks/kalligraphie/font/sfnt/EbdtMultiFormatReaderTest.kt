@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.BitmapGlyphIR
import org.graphiks.kalligraphie.api.BitmapLimits
import org.graphiks.kalligraphie.api.BitmapPixelFormat
import org.graphiks.kalligraphie.api.BitmapProfile
import org.graphiks.kalligraphie.api.BitmapStrike
import org.graphiks.kalligraphie.api.BitmapStrikeSelection
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphColorSpace
import org.graphiks.kalligraphie.api.GlyphId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class EbdtMultiFormatReaderTest {
    // 3x2 asymmetric 1-bit pattern:
    // row 0: 1 0 1
    // row 1: 0 1 1
    // Byte-aligned rows (1 byte/row): [0b10100000, 0b01100000] = [0xA0, 0x60]
    // Bit-aligned packed (6 bits total -> 1 byte): 0b10101100 = [0xAC]
    private val expected3x2Alpha = byteArrayOf(
        0xFF.toByte(), 0, 0xFF.toByte(),
        0, 0xFF.toByte(), 0xFF.toByte(),
    )

    @Test
    fun decodesFormat2BitAlignedOneBitBitmapLikeHintgasp() {
        val (eblc, ebdt) = buildAlphaBitmapTables(
            ppem = 9,
            bitDepth = 1,
            indexFormat = 1,
            imageFormat = 2,
            glyphPayload = smallMetrics(h = 2, w = 3, bx = 1, by = 2, adv = 5) + byteArrayOf(0xAC.toByte()),
        )
        assertTrue(EbdtFormatOneReader.hasStructurallyValidFormatOneTables(eblc, ebdt, glyphCount = 4))

        val data = assertIs<FontOperationResult.Success<EbdtFormatOneData>>(
            EbdtFormatOneReader.read(eblc, ebdt, glyphCount = 4, profile = alphaProfile(9, 1)),
        ).value
        val bmp = assertIs<FontOperationResult.Success<BitmapGlyphIR>>(data.decode(GlyphId(1))).value
        assertEquals(3, bmp.width)
        assertEquals(2, bmp.height)
        assertEquals(1, bmp.originX)
        assertEquals(2, bmp.originY)
        assertEquals(5, bmp.metrics.advanceX)
        assertContentEquals(expected3x2Alpha, bmp.copyDecodedPixels())
    }

    @Test
    fun decodesFormat6AndFormat7BigMetricsWithOneBitAndEightBitGrayscale() {
        // Format 6 (big metrics, byte-aligned, 1-bit) with indexFormat 3 (16-bit offsets)
        val (eblc6, ebdt6) = buildAlphaBitmapTables(
            ppem = 16,
            bitDepth = 1,
            indexFormat = 3,
            imageFormat = 6,
            glyphPayload = bigMetrics(h = 2, w = 3, bx = 2, by = 4, adv = 7) + byteArrayOf(0xA0.toByte(), 0x60),
        )
        val bmp6 = decodeGlyph1(eblc6, ebdt6, alphaProfile(16, 1))
        assertEquals(2, bmp6.originX)
        assertEquals(4, bmp6.originY)
        assertEquals(7, bmp6.metrics.advanceX)
        assertContentEquals(expected3x2Alpha, bmp6.copyDecodedPixels())

        // Format 7 (big metrics, bit-aligned, 8-bit grayscale on CBLC/CBDT v3.0)
        val grayPixels = byteArrayOf(0, 64, 128.toByte(), 192.toByte(), 255.toByte(), 32)
        val (cblc7, cbdt7) = buildAlphaBitmapTables(
            ppem = 16,
            bitDepth = 8,
            indexFormat = 1,
            imageFormat = 7,
            glyphPayload = bigMetrics(h = 2, w = 3, bx = 0, by = 2, adv = 4) + grayPixels,
            version = 0x00030000,
        )
        assertTrue(EbdtFormatOneReader.hasStructurallyValidAlphaTables(cblc7, cbdt7, glyphCount = 4))
        val bmp7 = decodeGlyph1(cblc7, cbdt7, alphaProfile(16, 8))
        assertEquals(BitmapPixelFormat.ALPHA_8, bmp7.pixelFormat)
        assertContentEquals(grayPixels, bmp7.copyDecodedPixels())
    }

    @Test
    fun decodesIndexFormat2WithImageFormat5AndFourBitGrayscale() {
        // 4-bit grayscale 3x2: samples [0, 5, 10, 15, 3, 12] -> 3 bytes [0x05, 0xAF, 0x3C]
        // scaled * 17 -> [0, 85, 170, 255, 51, 204]
        val packed4 = byteArrayOf(0x05, 0xAF.toByte(), 0x3C)
        val expected4 = byteArrayOf(0, 85, 170.toByte(), 255.toByte(), 51, 204.toByte())
        val (eblc5, ebdt5) = buildIndexFormat2ImageFormat5Tables(
            ppem = 12,
            bitDepth = 4,
            metrics = bigMetrics(h = 2, w = 3, bx = 1, by = 3, adv = 6),
            glyphBytes = packed4,
        )
        val bmp5 = decodeGlyph1(eblc5, ebdt5, alphaProfile(12, 4))
        assertEquals(3, bmp5.width)
        assertEquals(2, bmp5.height)
        assertEquals(1, bmp5.originX)
        assertEquals(3, bmp5.originY)
        assertEquals(6, bmp5.metrics.advanceX)
        assertContentEquals(expected4, bmp5.copyDecodedPixels())
    }

    @Test
    fun selectsNearestStrikeForScalingWhenRequested() {
        val (eblc, ebdt) = buildAlphaBitmapTables(
            ppem = 15,
            bitDepth = 1,
            indexFormat = 1,
            imageFormat = 2,
            glyphPayload = smallMetrics(h = 2, w = 3, bx = 0, by = 2, adv = 4) + byteArrayOf(0xAC.toByte()),
        )
        // Exact-only at 12 fails, NEAREST_FOR_SCALING selects 15x15@1.
        assertIs<FontOperationResult.Failure>(EbdtFormatOneReader.read(eblc, ebdt, glyphCount = 4, profile = alphaProfile(12, 1)))
        val bmp = decodeGlyph1(eblc, ebdt, alphaProfile(12, 1, BitmapStrikeSelection.NEAREST_FOR_SCALING))
        assertEquals(BitmapStrike(15, 15, 1), bmp.strike)
        assertContentEquals(expected3x2Alpha, bmp.copyDecodedPixels())
    }

    @Test
    fun rejectsVerticalOrReservedStrikeFlagsAndPreservesBigMetricsAdvanceY() {
        val (vertEblc, vertEbdt) = buildAlphaBitmapTables(
            ppem = 16, bitDepth = 1, indexFormat = 1, imageFormat = 2,
            glyphPayload = smallMetrics(h = 2, w = 3, bx = 0, by = 2, adv = 4) + byteArrayOf(0xAC.toByte()),
            flags = 0x02, // vertical only
        )
        assertIs<FontOperationResult.Failure>(EbdtFormatOneReader.read(vertEblc, vertEbdt, glyphCount = 4, profile = alphaProfile(16, 1)))

        val (resEblc, resEbdt) = buildAlphaBitmapTables(
            ppem = 16, bitDepth = 1, indexFormat = 1, imageFormat = 2,
            glyphPayload = smallMetrics(h = 2, w = 3, bx = 0, by = 2, adv = 4) + byteArrayOf(0xAC.toByte()),
            flags = 0x05, // reserved bit 0x04 set
        )
        assertIs<FontOperationResult.Failure>(EbdtFormatOneReader.read(resEblc, resEbdt, glyphCount = 4, profile = alphaProfile(16, 1)))

        // BigGlyphMetrics (format 6) preserves vertAdvance -> advanceY, signed negative bearings, unsigned advance >= 128.
        val (eblc6, ebdt6) = buildAlphaBitmapTables(
            ppem = 16, bitDepth = 1, indexFormat = 1, imageFormat = 6,
            glyphPayload = bigMetrics(h = 2, w = 3, bx = -2, by = -1, adv = 150, vertAdv = 19) + byteArrayOf(0xA0.toByte(), 0x60),
        )
        val bmp6 = decodeGlyph1(eblc6, ebdt6, alphaProfile(16, 1))
        assertEquals(-2, bmp6.originX)
        assertEquals(-1, bmp6.originY)
        assertEquals(150, bmp6.metrics.advanceX)
        assertEquals(19, bmp6.metrics.advanceY)
    }

    @Test
    fun decodesTwoBitGrayscaleAndMultiGlyphIndexFormat2WithAdvanceYAndEmptyIndexFormat3() {
        // 2-bit grayscale 3x2: samples [0, 1, 2, 3, 2, 1] -> 12 bits = 2 bytes: [0b00_01_10_11, 0b10_01_0000] = [0x1B, 0x90]
        // scaled * 85 -> [0, 85, 170, 255, 170, 85]
        val packed2 = byteArrayOf(0x1B, 0x90.toByte())
        val expected2 = byteArrayOf(0, 85, 170.toByte(), 255.toByte(), 170.toByte(), 85)
        val (eblc2, ebdt2) = buildAlphaBitmapTables(
            ppem = 12, bitDepth = 2, indexFormat = 1, imageFormat = 2,
            glyphPayload = smallMetrics(h = 2, w = 3, bx = 0, by = 2, adv = 4) + packed2,
        )
        assertContentEquals(expected2, decodeGlyph1(eblc2, ebdt2, alphaProfile(12, 2)).copyDecodedPixels())

        // Multi-glyph indexFormat 2 / imageFormat 5 (glyphs 1 and 2 with distinct payloads) + vertAdvance = 14.
        val g1 = byteArrayOf(0xAC.toByte()) // expected3x2Alpha
        val g2 = byteArrayOf(0xFC.toByte()) // all 6 bits set -> 6x 0xFF
        val (eblcM, ebdtM) = buildMultiGlyphIndexFormat2Tables(
            ppem = 12, bitDepth = 1,
            metrics = bigMetrics(h = 2, w = 3, bx = 1, by = 3, adv = 6, vertAdv = 14),
            glyphPayloads = listOf(g1, g2),
        )
        val dataM = assertIs<FontOperationResult.Success<EbdtFormatOneData>>(
            EbdtFormatOneReader.read(eblcM, ebdtM, glyphCount = 4, profile = alphaProfile(12, 1)),
        ).value
        val b1 = assertIs<FontOperationResult.Success<BitmapGlyphIR>>(dataM.decode(GlyphId(1))).value
        val b2 = assertIs<FontOperationResult.Success<BitmapGlyphIR>>(dataM.decode(GlyphId(2))).value
        assertEquals(14, b1.metrics.advanceY)
        assertContentEquals(expected3x2Alpha, b1.copyDecodedPixels())
        assertContentEquals(ByteArray(6) { 0xFF.toByte() }, b2.copyDecodedPixels())

        // indexFormat 2 with oversized imageSize must report BitmapResourceLimitExceeded(COMPRESSED_BYTES) before invalid-image.
        val tinyLimit = BitmapProfile(
            strike = BitmapStrike(12, 12, 1),
            acceptedPixelFormats = listOf(BitmapPixelFormat.ALPHA_8),
            acceptedColorSpaces = listOf(GlyphColorSpace.SRGB),
            limits = BitmapLimits(16, 16, 256, 65_536, 65_536, 64, 64, 4096, maxCompressedBytes = 1, 65_536, 4096, 65_536),
        )
        val (eblcBig, ebdtBig) = buildIndexFormat2ImageFormat5Tables(
            ppem = 12, bitDepth = 1,
            metrics = bigMetrics(h = 2, w = 3, bx = 0, by = 2, adv = 4),
            glyphBytes = byteArrayOf(0xAC.toByte(), 0x00), // 2 bytes > maxCompressedBytes(1)
        )
        val limErr = assertIs<FontOperationResult.Failure>(EbdtFormatOneReader.read(eblcBig, ebdtBig, glyphCount = 4, profile = tinyLimit)).error
        assertIs<org.graphiks.kalligraphie.api.FontError.BitmapResourceLimitExceeded>(limErr)
    }

    @Test
    fun selectBitmapStrikeIndexRejectsDuplicateTargetUnderNearestAndBreaksNonSquareTiesDeterministically() {
        // Duplicate (64,64,32) selected via NEAREST_FOR_SCALING from 24 must return -2 (duplicate strike).
        val dup = listOf(BitmapStrike(16, 16, 32), BitmapStrike(64, 64, 32), BitmapStrike(64, 64, 32))
        assertEquals(-2, selectBitmapStrikeIndex(dup, BitmapStrike(24, 24, 32), BitmapStrikeSelection.NEAREST_FOR_SCALING))

        // Equal area (10x40 vs 20x20) for square request (10x10): prefer 20x20 (zero aspect distortion) regardless of table order.
        val orderA = listOf(BitmapStrike(10, 40, 32), BitmapStrike(20, 20, 32))
        val orderB = listOf(BitmapStrike(20, 20, 32), BitmapStrike(10, 40, 32))
        assertEquals(1, selectBitmapStrikeIndex(orderA, BitmapStrike(10, 10, 32), BitmapStrikeSelection.NEAREST_FOR_SCALING))
        assertEquals(0, selectBitmapStrikeIndex(orderB, BitmapStrike(10, 10, 32), BitmapStrikeSelection.NEAREST_FOR_SCALING))
    }

    private fun decodeGlyph1(eblc: ByteArray, ebdt: ByteArray, profile: BitmapProfile): BitmapGlyphIR {
        val data = assertIs<FontOperationResult.Success<EbdtFormatOneData>>(
            EbdtFormatOneReader.read(eblc, ebdt, glyphCount = 4, profile = profile),
        ).value
        return assertIs<FontOperationResult.Success<BitmapGlyphIR>>(data.decode(GlyphId(1))).value
    }

    private fun alphaProfile(
        ppem: Int,
        bitDepth: Int,
        selection: BitmapStrikeSelection = BitmapStrikeSelection.EXACT_ONLY,
    ): BitmapProfile = BitmapProfile(
        strike = BitmapStrike(ppem, ppem, bitDepth),
        acceptedPixelFormats = listOf(BitmapPixelFormat.ALPHA_8),
        acceptedColorSpaces = listOf(GlyphColorSpace.SRGB),
        limits = BitmapLimits(
            maxStrikes = 16, maxIndexSubtables = 16, maxRecordCount = 256,
            maxIndexTableBytes = 65_536, maxSourceTableBytes = 65_536,
            maxWidth = 64, maxHeight = 64, maxPixels = 4096,
            maxCompressedBytes = 4096, maxTotalCompressedBytes = 65_536,
            maxDecodedBytes = 4096, maxTotalDecodedBytes = 65_536,
        ),
        schemaVersion = 2,
        strikeSelection = selection,
    )
}

private fun smallMetrics(h: Int, w: Int, bx: Int, by: Int, adv: Int): ByteArray =
    byteArrayOf(h.toByte(), w.toByte(), bx.toByte(), by.toByte(), adv.toByte())

private fun bigMetrics(h: Int, w: Int, bx: Int, by: Int, adv: Int, vertAdv: Int = 0): ByteArray =
    byteArrayOf(h.toByte(), w.toByte(), bx.toByte(), by.toByte(), adv.toByte(), 0, 0, vertAdv.toByte())

private fun buildAlphaBitmapTables(
    ppem: Int,
    bitDepth: Int,
    indexFormat: Int,
    imageFormat: Int,
    glyphPayload: ByteArray,
    version: Int = 0x00020000,
    flags: Int = 1,
): Pair<ByteArray, ByteArray> {
    // EBDT/CBDT: 4-byte version + glyphPayload (for glyph 1)
    val ebdt = ByteArray(4 + glyphPayload.size).also { b ->
        b.putU32(0, version)
        glyphPayload.copyInto(b, 4)
    }
    // IndexSubTable for glyph 1..1: header(8) + offsets(2 entries: 8 bytes for fmt 1, 4 bytes for fmt 3)
    val subtable = if (indexFormat == 1) {
        ByteArray(8 + 8).also { s ->
            s.putU16(0, 1); s.putU16(2, imageFormat); s.putU32(4, 4) // imageDataOffset = 4
            s.putU32(8, 0); s.putU32(12, glyphPayload.size)
        }
    } else {
        ByteArray(8 + 4).also { s ->
            s.putU16(0, 3); s.putU16(2, imageFormat); s.putU32(4, 4)
            s.putU16(8, 0); s.putU16(10, glyphPayload.size)
        }
    }
    val arrayEntry = ByteArray(8).also { e ->
        e.putU16(0, 1); e.putU16(2, 1); e.putU32(4, 8) // additionalOffset = 8 (right after 1 array entry)
    }
    val indexTablesSize = arrayEntry.size + subtable.size
    val indexArrayOffset = 8 + 48
    val eblc = ByteArray(indexArrayOffset + indexTablesSize).also { t ->
        t.putU32(0, version); t.putU32(4, 1) // 1 strike
        val so = 8
        t.putU32(so, indexArrayOffset)
        t.putU32(so + 4, indexTablesSize)
        t.putU32(so + 8, 1) // numberOfIndexSubTables
        t.putU16(so + 40, 1); t.putU16(so + 42, 1) // start/end glyph
        t[so + 44] = ppem.toByte(); t[so + 45] = ppem.toByte(); t[so + 46] = bitDepth.toByte()
        t[so + 47] = flags.toByte() // strike flags
        arrayEntry.copyInto(t, indexArrayOffset)
        subtable.copyInto(t, indexArrayOffset + arrayEntry.size)
    }
    return eblc to ebdt
}

private fun buildMultiGlyphIndexFormat2Tables(
    ppem: Int,
    bitDepth: Int,
    metrics: ByteArray,
    glyphPayloads: List<ByteArray>,
): Pair<ByteArray, ByteArray> {
    val version = 0x00020000
    val imageSize = glyphPayloads.first().size
    val ebdt = ByteArray(4 + glyphPayloads.sumOf { it.size }).also { b ->
        b.putU32(0, version)
        var cur = 4
        for (p in glyphPayloads) { p.copyInto(b, cur); cur += p.size }
    }
    val subtable = ByteArray(20).also { s ->
        s.putU16(0, 2); s.putU16(2, 5); s.putU32(4, 4)
        s.putU32(8, imageSize)
        metrics.copyInto(s, 12)
    }
    val lastGlyph = glyphPayloads.size
    val arrayEntry = ByteArray(8).also { e ->
        e.putU16(0, 1); e.putU16(2, lastGlyph); e.putU32(4, 8)
    }
    val indexTablesSize = arrayEntry.size + subtable.size
    val indexArrayOffset = 8 + 48
    val eblc = ByteArray(indexArrayOffset + indexTablesSize).also { t ->
        t.putU32(0, version); t.putU32(4, 1)
        val so = 8
        t.putU32(so, indexArrayOffset)
        t.putU32(so + 4, indexTablesSize)
        t.putU32(so + 8, 1)
        t.putU16(so + 40, 1); t.putU16(so + 42, lastGlyph)
        t[so + 44] = ppem.toByte(); t[so + 45] = ppem.toByte(); t[so + 46] = bitDepth.toByte()
        t[so + 47] = 1
        arrayEntry.copyInto(t, indexArrayOffset)
        subtable.copyInto(t, indexArrayOffset + arrayEntry.size)
    }
    return eblc to ebdt
}

private fun buildIndexFormat2ImageFormat5Tables(
    ppem: Int,
    bitDepth: Int,
    metrics: ByteArray,
    glyphBytes: ByteArray,
): Pair<ByteArray, ByteArray> {
    val version = 0x00020000
    val ebdt = ByteArray(4 + glyphBytes.size).also { b ->
        b.putU32(0, version)
        glyphBytes.copyInto(b, 4)
    }
    // IndexSubTableFormat2: header(8) + imageSize(4) + bigMetrics(8) = 20 bytes
    val subtable = ByteArray(20).also { s ->
        s.putU16(0, 2); s.putU16(2, 5); s.putU32(4, 4)
        s.putU32(8, glyphBytes.size)
        metrics.copyInto(s, 12)
    }
    val arrayEntry = ByteArray(8).also { e ->
        e.putU16(0, 1); e.putU16(2, 1); e.putU32(4, 8)
    }
    val indexTablesSize = arrayEntry.size + subtable.size
    val indexArrayOffset = 8 + 48
    val eblc = ByteArray(indexArrayOffset + indexTablesSize).also { t ->
        t.putU32(0, version); t.putU32(4, 1)
        val so = 8
        t.putU32(so, indexArrayOffset)
        t.putU32(so + 4, indexTablesSize)
        t.putU32(so + 8, 1)
        t.putU16(so + 40, 1); t.putU16(so + 42, 1)
        t[so + 44] = ppem.toByte(); t[so + 45] = ppem.toByte(); t[so + 46] = bitDepth.toByte()
        t[so + 47] = 1
        arrayEntry.copyInto(t, indexArrayOffset)
        subtable.copyInto(t, indexArrayOffset + arrayEntry.size)
    }
    return eblc to ebdt
}

private fun ByteArray.putU16(at: Int, v: Int) { this[at] = (v ushr 8).toByte(); this[at + 1] = v.toByte() }
private fun ByteArray.putU32(at: Int, v: Int) {
    this[at] = (v ushr 24).toByte(); this[at + 1] = (v ushr 16).toByte()
    this[at + 2] = (v ushr 8).toByte(); this[at + 3] = v.toByte()
}
