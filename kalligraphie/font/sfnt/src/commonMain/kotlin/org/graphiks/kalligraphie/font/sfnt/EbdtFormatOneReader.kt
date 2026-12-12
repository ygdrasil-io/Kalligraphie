@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.BitmapGlyphIR
import org.graphiks.kalligraphie.api.BitmapGlyphMetrics
import org.graphiks.kalligraphie.api.BitmapLimits
import org.graphiks.kalligraphie.api.BitmapPixelFormat
import org.graphiks.kalligraphie.api.BitmapProfile
import org.graphiks.kalligraphie.api.BitmapResourceLimit
import org.graphiks.kalligraphie.api.BitmapStrike
import org.graphiks.kalligraphie.api.CancellationToken
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphColorSpace
import org.graphiks.kalligraphie.api.GlyphId

/**
 * Fully validated alpha bitmap route for EBLC/EBDT (version 2.0) and CBLC/CBDT (version 2.0 / 3.0)
 * strikes with bit depth 1, 2, 4, or 8.
 *
 * Supports index subtable formats 1 (32-bit offsets), 2 (constant metrics/size with image format 5),
 * and 3 (16-bit offsets), with image formats 1 (small metrics, byte-aligned), 2 (small metrics,
 * bit-aligned), 5 (index-format-2 metrics, bit-aligned), 6 (big metrics, byte-aligned), and 7
 * (big metrics, bit-aligned). Decoded pixels are published as normalized 8-bit `ALPHA_8` values.
 */
@org.graphiks.kalligraphie.api.KalligraphieInternalApi
public class EbdtFormatOneData internal constructor(
    private val strike: BitmapStrike,
    private val glyphCount: Int,
    private val records: Map<GlyphId, EbdtFormatOneRecord>,
) {
    /**
     * Decodes one validated glyph into portable `ALPHA_8` pixels.
     *
     * @return a complete immutable bitmap, a typed unavailable-representation failure when the
     * selected strike has no bitmap for [glyphId], or cancellation without partial pixels. An
     * absent strike record is not evidence that the glyph has no ink.
     */
    public fun decode(
        glyphId: GlyphId,
        cancellationToken: CancellationToken = CancellationToken.none,
    ): FontOperationResult<BitmapGlyphIR> {
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        if (glyphId.value !in 0 until glyphCount) {
            return FontOperationResult.Failure(FontError.GlyphOutOfRange(glyphId.value, location = FontDiagnosticLocation.Glyph(glyphId.value)))
        }
        val record = records[glyphId] ?: return FontOperationResult.Failure(
            FontError.GlyphRepresentationUnavailable(
                glyphId = glyphId.value,
                message = "The selected EBDT strike has no bitmap for glyph ${glyphId.value}.",
            ),
        )
        val bitDepth = strike.bitDepth
        val mask = (1 shl bitDepth) - 1
        val scale = 255 / mask
        val pixels = ByteArray(record.width * record.height)
        var output = 0
        if (record.bitAligned) {
            var bitOffset = 0
            for (row in 0 until record.height) {
                if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
                for (column in 0 until record.width) {
                    val sourceByte = record.packedPixels[bitOffset ushr 3].toInt() and 0xFF
                    val shift = 8 - bitDepth - (bitOffset and 7)
                    val sample = (sourceByte ushr shift) and mask
                    pixels[output++] = (sample * scale).toByte()
                    bitOffset += bitDepth
                }
            }
        } else {
            for (row in 0 until record.height) {
                if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
                val rowBase = row * record.bytesPerRow
                var bitOffset = 0
                for (column in 0 until record.width) {
                    val sourceByte = record.packedPixels[rowBase + (bitOffset ushr 3)].toInt() and 0xFF
                    val shift = 8 - bitDepth - (bitOffset and 7)
                    val sample = (sourceByte ushr shift) and mask
                    pixels[output++] = (sample * scale).toByte()
                    bitOffset += bitDepth
                }
            }
        }
        return FontOperationResult.Success(
            BitmapGlyphIR(
                glyphId = glyphId,
                strike = strike,
                width = record.width,
                height = record.height,
                originX = record.bearingX,
                originY = record.bearingY,
                metrics = BitmapGlyphMetrics(advanceX = record.advance, advanceY = record.advanceY),
                pixelFormat = BitmapPixelFormat.ALPHA_8,
                colorSpace = GlyphColorSpace.SRGB,
                decodedPixels = pixels,
            ),
        )
    }
}

/** Reads EBLC/EBDT and alpha CBLC/CBDT bitmap routes into portable bounded records. */
@org.graphiks.kalligraphie.api.KalligraphieInternalApi
public object EbdtFormatOneReader {
    /** Reports whether an EBLC/EBDT table pair declares supported version 2.0 headers. */
    public fun hasSupportedVersionTwoHeaders(
        eblcTable: ByteArray,
        ebdtTable: ByteArray,
    ): Boolean =
        eblcTable.size >= EBLC_HEADER_LENGTH &&
            ebdtTable.size >= EBDT_HEADER_LENGTH &&
            readUInt32(eblcTable, 0) == EBLC_VERSION_2 &&
            readUInt32(ebdtTable, 0) == EBDT_VERSION_2

    /** Reports whether an EBLC/EBDT or CBLC/CBDT table pair declares supported alpha headers (v2.0 or v3.0). */
    public fun hasSupportedAlphaHeaders(
        indexTable: ByteArray,
        dataTable: ByteArray,
    ): Boolean =
        indexTable.size >= EBLC_HEADER_LENGTH &&
            dataTable.size >= EBDT_HEADER_LENGTH &&
            isSupportedAlphaVersion(readUInt32(indexTable, 0)) &&
            isSupportedAlphaVersion(readUInt32(dataTable, 0))

    /** Lists valid horizontal alpha strikes from an `EBLC`/`CBLC` table without copying table bytes. */
    public fun listStrikesFromSource(
        sourceBytes: ByteArray,
        tableOffset: Int,
        tableLength: Int,
        allowVersionThree: Boolean = false,
        maxStrikes: Int = MAX_CAPABILITY_STRIKES,
    ): List<BitmapStrike> {
        val end = checkedRangeEnd(tableOffset.toLong(), tableLength.toLong(), sourceBytes.size) ?: return emptyList()
        if (tableLength < EBLC_HEADER_LENGTH) return emptyList()
        val version = readUInt32(sourceBytes, tableOffset)
        if (version != EBLC_VERSION_2 && !(allowVersionThree && version == CBLC_VERSION_3)) return emptyList()
        val strikeCount = readUInt32(sourceBytes, tableOffset + 4)?.toLong() ?: return emptyList()
        if (strikeCount !in 1L..maxStrikes.toLong()) return emptyList()
        if (checkedRangeEnd(tableOffset.toLong() + EBLC_HEADER_LENGTH, strikeCount * BITMAP_SIZE_TABLE_LENGTH, end) == null) {
            return emptyList()
        }
        val out = ArrayList<BitmapStrike>(strikeCount.toInt())
        repeat(strikeCount.toInt()) { index ->
            val recOffset = tableOffset + EBLC_HEADER_LENGTH + index * BITMAP_SIZE_TABLE_LENGTH
            when (val parsed = readBitmapSizeTable(sourceBytes, recOffset)) {
                is FontOperationResult.Success -> {
                    val s = parsed.value
                    if (hasValidHorizontalAlphaStrike(s)) out += s.strike
                }
                else -> return emptyList()
            }
        }
        return out
    }

    /** Lists valid declared horizontal alpha strikes from an `EBLC` header without decoding glyph pixels. */
    public fun listStrikes(eblcTable: ByteArray, maxStrikes: Int = MAX_CAPABILITY_STRIKES): List<BitmapStrike> =
        listStrikesFromSource(eblcTable, 0, eblcTable.size, allowVersionThree = false, maxStrikes = maxStrikes)

    /**
     * Reports whether every declared strike in an EBLC/EBDT v2.0 pair can use this alpha route.
     */
    public fun hasStructurallyValidFormatOneTables(
        eblcTable: ByteArray,
        ebdtTable: ByteArray,
        glyphCount: Int,
    ): Boolean = hasSupportedVersionTwoHeaders(eblcTable, ebdtTable) &&
        hasStructurallyValidAlphaTables(eblcTable, ebdtTable, glyphCount)

    /**
     * Reports whether every declared strike in an EBLC/EBDT or alpha CBLC/CBDT pair is valid
     * under supported alpha bit depths (1, 2, 4, 8), index formats (1, 2, 3), and image formats
     * (1, 2, 5, 6, 7).
     */
    public fun hasStructurallyValidAlphaTables(
        indexTable: ByteArray,
        dataTable: ByteArray,
        glyphCount: Int,
    ): Boolean {
        if (!hasSupportedAlphaHeaders(indexTable, dataTable) || glyphCount <= 0) return false
        if (indexTable.size > MAX_CAPABILITY_TABLE_BYTES || dataTable.size > MAX_CAPABILITY_TABLE_BYTES) return false
        val strikeCount = readUInt32(indexTable, 4)?.toLong() ?: return false
        if (strikeCount !in 1L..MAX_CAPABILITY_STRIKES.toLong()) return false
        if (checkedRangeEnd(EBLC_HEADER_LENGTH.toLong(), strikeCount * BITMAP_SIZE_TABLE_LENGTH, indexTable.size) == null) return false
        val budget = EbdtCumulativeBudget()
        val seenStrikes = HashSet<BitmapStrike>()
        repeat(strikeCount.toInt()) { index ->
            val size = when (val parsed = readBitmapSizeTable(indexTable, EBLC_HEADER_LENGTH + index * BITMAP_SIZE_TABLE_LENGTH)) {
                is FontOperationResult.Success -> parsed.value
                else -> return false
            }
            if (!hasValidHorizontalAlphaStrike(size) || !isStrikeGlyphRangeWithinFace(size, glyphCount)) {
                return false
            }
            if (!seenStrikes.add(size.strike)) return false
            val walked = visitStrike(
                eblc = indexTable,
                ebdt = dataTable,
                size = size,
                profile = capabilityProfile(size.strike),
                retain = false,
                records = null,
                budget = budget,
            )
            if (walked !is FontOperationResult.Success) return false
        }
        return true
    }

    /**
     * Parses the strike selected by [profile] (exact match or nearest strike when
     * `BitmapStrikeSelection.NEAREST_FOR_SCALING` is requested).
     */
    public fun read(
        eblcTable: ByteArray,
        ebdtTable: ByteArray,
        glyphCount: Int,
        profile: BitmapProfile,
    ): FontOperationResult<EbdtFormatOneData> {
        if (glyphCount <= 0) return invalid("font.ebdt.invalid-glyph-count", "EBDT requires a positive face glyph count.", "EBLC")
        if (profile.schemaVersion != 2 || BitmapPixelFormat.ALPHA_8 !in profile.acceptedPixelFormats || GlyphColorSpace.SRGB !in profile.acceptedColorSpaces) {
            return unsupported("Only schema version 2 EBDT/CBDT alpha pixels are supported.")
        }
        if (profile.strike.bitDepth !in SUPPORTED_BIT_DEPTHS) {
            return unsupported("Only 1, 2, 4, or 8-bit alpha bitmap data is supported.")
        }
        if (eblcTable.size > profile.limits.maxIndexTableBytes) {
            return limit(BitmapResourceLimit.INDEX_TABLE_BYTES, eblcTable.size.toLong(), profile.limits.maxIndexTableBytes, "EBLC")
        }
        if (ebdtTable.size > profile.limits.maxSourceTableBytes) {
            return limit(BitmapResourceLimit.SOURCE_TABLE_BYTES, ebdtTable.size.toLong(), profile.limits.maxSourceTableBytes, "EBDT")
        }
        if (eblcTable.size < EBLC_HEADER_LENGTH) return invalid("font.eblc.truncated", "EBLC header is truncated.", "EBLC")
        if (!isSupportedAlphaVersion(readUInt32(eblcTable, 0))) return unsupported("Only EBLC/CBLC version 2.0 or 3.0 is supported.")
        if (ebdtTable.size < EBDT_HEADER_LENGTH) return invalid("font.ebdt.truncated", "EBDT header is truncated.", "EBDT")
        if (!isSupportedAlphaVersion(readUInt32(ebdtTable, 0))) return unsupported("Only EBDT/CBDT version 2.0 or 3.0 is supported.")
        val strikeCount = readUInt32(eblcTable, 4)?.toLong()
            ?: return invalid("font.eblc.truncated", "EBLC strike count is truncated.", "EBLC")
        if (strikeCount > profile.limits.maxStrikes.toLong()) {
            return limit(BitmapResourceLimit.STRIKES, strikeCount, profile.limits.maxStrikes, "EBLC")
        }
        checkedRangeEnd(EBLC_HEADER_LENGTH.toLong(), strikeCount * BITMAP_SIZE_TABLE_LENGTH, eblcTable.size)
            ?: return invalid("font.eblc.truncated", "EBLC bitmap size tables are truncated.", "EBLC")

        val tables = ArrayList<BitmapSizeTable>(strikeCount.toInt())
        repeat(strikeCount.toInt()) { index ->
            val table = when (val parsed = readBitmapSizeTable(eblcTable, EBLC_HEADER_LENGTH + index * BITMAP_SIZE_TABLE_LENGTH)) {
                is FontOperationResult.Success -> parsed.value
                is FontOperationResult.Failure -> return parsed
                is FontOperationResult.Cancelled -> return parsed
            }
            tables += table
        }
        val selectedIndex = selectBitmapStrikeIndex(tables.map { it.strike }, profile.strike, profile.strikeSelection)
        if (selectedIndex == -2) {
            return invalid("font.eblc.duplicate-strike", "EBLC declares the requested strike more than once.", "EBLC")
        }
        if (selectedIndex < 0) {
            return unsupported("The exact requested bitmap strike is unavailable.")
        }
        val size = tables[selectedIndex]
        if (!hasSupportedStrikeBitDepth(size)) return unsupported("Only 1, 2, 4, or 8-bit alpha bitmap data is supported.")
        if ((size.flags and RESERVED_STRIKE_FLAGS_MASK) != 0) {
            return invalid("font.eblc.invalid-flags", "EBLC/CBLC strike flags use reserved bits.", "EBLC")
        }
        if ((size.flags and HORIZONTAL_STRIKE_FLAG) == 0) {
            return unsupported("Only horizontally-metric EBDT/CBDT alpha strikes are supported.")
        }
        if (!isStrikeGlyphRangeWithinFace(size, glyphCount)) {
            return invalid("font.eblc.invalid-glyph-range", "EBLC strike glyph range is outside the face.", "EBLC")
        }
        return readStrike(eblcTable, ebdtTable, glyphCount, size, profile)
    }

    private fun readStrike(
        eblc: ByteArray,
        ebdt: ByteArray,
        glyphCount: Int,
        size: BitmapSizeTable,
        profile: BitmapProfile,
    ): FontOperationResult<EbdtFormatOneData> {
        val records = LinkedHashMap<GlyphId, EbdtFormatOneRecord>()
        return when (
            val walked = visitStrike(
                eblc = eblc,
                ebdt = ebdt,
                size = size,
                profile = profile,
                retain = true,
                records = records,
                budget = EbdtCumulativeBudget(),
            )
        ) {
            is FontOperationResult.Success -> FontOperationResult.Success(EbdtFormatOneData(size.strike, glyphCount, records))
            is FontOperationResult.Failure -> walked
            is FontOperationResult.Cancelled -> walked
        }
    }

    private fun capabilityProfile(strike: BitmapStrike): BitmapProfile = BitmapProfile(
        strike = strike,
        acceptedPixelFormats = listOf(BitmapPixelFormat.ALPHA_8),
        acceptedColorSpaces = listOf(GlyphColorSpace.SRGB),
        limits = BitmapLimits(
            maxStrikes = MAX_CAPABILITY_STRIKES,
            maxIndexSubtables = MAX_CAPABILITY_INDEX_SUBTABLES,
            maxRecordCount = MAX_CAPABILITY_RECORDS,
            maxIndexTableBytes = MAX_CAPABILITY_TABLE_BYTES,
            maxSourceTableBytes = MAX_CAPABILITY_TABLE_BYTES,
            maxWidth = MAX_CAPABILITY_DIMENSION,
            maxHeight = MAX_CAPABILITY_DIMENSION,
            maxPixels = MAX_CAPABILITY_PIXELS,
            maxCompressedBytes = MAX_CAPABILITY_TABLE_BYTES,
            maxTotalCompressedBytes = MAX_CAPABILITY_TABLE_BYTES,
            maxDecodedBytes = MAX_CAPABILITY_PIXELS,
            maxTotalDecodedBytes = MAX_CAPABILITY_DECODED_BYTES,
        ),
        schemaVersion = 2,
    )

    private fun isSupportedAlphaVersion(version: UInt?): Boolean =
        version == EBLC_VERSION_2 || version == CBLC_VERSION_3

    private fun hasSupportedStrikeBitDepth(size: BitmapSizeTable): Boolean =
        size.strike.bitDepth in SUPPORTED_BIT_DEPTHS

    private fun hasValidHorizontalAlphaStrike(size: BitmapSizeTable): Boolean =
        hasSupportedStrikeBitDepth(size) &&
            (size.flags and RESERVED_STRIKE_FLAGS_MASK) == 0 &&
            (size.flags and HORIZONTAL_STRIKE_FLAG) != 0

    private fun isStrikeGlyphRangeWithinFace(size: BitmapSizeTable, glyphCount: Int): Boolean =
        size.startGlyphId in 0 until glyphCount && size.endGlyphId in size.startGlyphId until glyphCount

    private fun visitStrike(
        eblc: ByteArray,
        ebdt: ByteArray,
        size: BitmapSizeTable,
        profile: BitmapProfile,
        retain: Boolean,
        records: MutableMap<GlyphId, EbdtFormatOneRecord>?,
        budget: EbdtCumulativeBudget,
    ): FontOperationResult<Unit> {
        if (size.numberOfIndexSubTables > profile.limits.maxIndexSubtables) {
            return limit(BitmapResourceLimit.INDEX_SUBTABLES, size.numberOfIndexSubTables.toLong(), profile.limits.maxIndexSubtables, "EBLC")
        }
        val indexTablesEnd = checkedRangeEnd(size.indexSubTableArrayOffset, size.indexTablesSize, eblc.size)
            ?: return invalid("font.eblc.invalid-index-tables-range", "EBLC index tables exceed their declared strike region.", "EBLC")
        checkedRangeEnd(
            size.indexSubTableArrayOffset,
            size.numberOfIndexSubTables.toLong() * INDEX_SUBTABLE_ARRAY_ENTRY_LENGTH,
            indexTablesEnd,
        )
            ?: return invalid("font.eblc.invalid-index-tables-range", "EBLC index-subtable array exceeds its declared strike region.", "EBLC")
        val seen = BooleanArray(size.endGlyphId - size.startGlyphId + 1)
        val bitDepth = size.strike.bitDepth
        var recordCount = 0
        repeat(size.numberOfIndexSubTables) { index ->
            val entryOffset = size.indexSubTableArrayOffset.toInt() + index * INDEX_SUBTABLE_ARRAY_ENTRY_LENGTH
            val firstGlyph = readUInt16(eblc, entryOffset)?.toInt()
                ?: return invalid("font.eblc.truncated", "EBLC subtable glyph range is truncated.", "EBLC")
            val lastGlyph = readUInt16(eblc, entryOffset + 2)?.toInt()
                ?: return invalid("font.eblc.truncated", "EBLC subtable glyph range is truncated.", "EBLC")
            val additionalOffset = readUInt32(eblc, entryOffset + 4)?.toLong()
                ?: return invalid("font.eblc.truncated", "EBLC subtable offset is truncated.", "EBLC")
            if (firstGlyph !in size.startGlyphId..size.endGlyphId || lastGlyph !in firstGlyph..size.endGlyphId) {
                return invalid("font.eblc.invalid-strike-glyph-range", "EBLC subtable range is outside its selected strike.", "EBLC")
            }
            val subtableOffset = size.indexSubTableArrayOffset + additionalOffset
            checkedRangeEnd(subtableOffset, INDEX_SUBTABLE_HEADER_LENGTH, indexTablesEnd)
                ?: return invalid("font.eblc.invalid-index-tables-range", "EBLC index subtable exceeds its declared strike region.", "EBLC")
            val indexFormat = readUInt16(eblc, subtableOffset.toInt())?.toInt()
                ?: return invalid("font.eblc.truncated", "EBLC index subtable is truncated.", "EBLC")
            val imageFormat = readUInt16(eblc, subtableOffset.toInt() + 2)?.toInt()
                ?: return invalid("font.eblc.truncated", "EBLC image format is truncated.", "EBLC")
            val imageDataOffset = readUInt32(eblc, subtableOffset.toInt() + 4)?.toLong()
                ?: return invalid("font.eblc.truncated", "EBLC image-data offset is truncated.", "EBLC")

            val validPair = when (indexFormat) {
                1, 3 -> imageFormat in setOf(1, 2, 6, 7)
                2 -> imageFormat == 5
                else -> false
            }
            if (!validPair) {
                return unsupported("Unsupported EBLC/EBDT format pair (indexFormat=$indexFormat, imageFormat=$imageFormat).")
            }

            val glyphsInSubtable = lastGlyph - firstGlyph + 1
            if (glyphsInSubtable > profile.limits.maxRecordCount - recordCount) {
                return limit(BitmapResourceLimit.RECORD_COUNT, (recordCount + glyphsInSubtable).toLong(), profile.limits.maxRecordCount, "EBLC")
            }
            recordCount += glyphsInSubtable

            if (indexFormat == 2) {
                val bodyStart = subtableOffset + INDEX_SUBTABLE_HEADER_LENGTH
                checkedRangeEnd(bodyStart, 4L + BIG_GLYPH_METRICS_LENGTH.toLong(), indexTablesEnd)
                    ?: return invalid("font.eblc.invalid-index-tables-range", "EBLC index format 2 subtable is truncated.", "EBLC")
                val imageSize = readUInt32(eblc, bodyStart.toInt())?.toLong()
                    ?: return invalid("font.eblc.truncated", "EBLC index format 2 imageSize is truncated.", "EBLC")
                val sharedMetricsOffset = bodyStart.toInt() + 4
                val sharedHeight = eblc[sharedMetricsOffset].toInt() and 0xFF
                val sharedWidth = eblc[sharedMetricsOffset + 1].toInt() and 0xFF
                val sharedBearingX = eblc[sharedMetricsOffset + 2].toInt()
                val sharedBearingY = eblc[sharedMetricsOffset + 3].toInt()
                val sharedAdvance = eblc[sharedMetricsOffset + 4].toInt() and 0xFF
                val sharedAdvanceY = eblc[sharedMetricsOffset + 7].toInt() and 0xFF
                if (imageSize == 0L) {
                    if (sharedWidth != 0 || sharedHeight != 0) {
                        return invalid("font.ebdt.invalid-image", "EBDT format 5 has zero imageSize with non-zero dimensions.", "EBDT")
                    }
                    return@repeat
                }
                if (imageSize > profile.limits.maxCompressedBytes.toLong()) {
                    return limit(BitmapResourceLimit.COMPRESSED_BYTES, imageSize, profile.limits.maxCompressedBytes, "EBDT")
                }
                val validatedDims = validateBitmapMetrics(sharedWidth, sharedHeight, bitDepth, bitAligned = true, payloadBytes = imageSize, profile = profile)
                val dims = when (validatedDims) {
                    is FontOperationResult.Success -> validatedDims.value
                    is FontOperationResult.Failure -> return validatedDims
                    is FontOperationResult.Cancelled -> return validatedDims
                }
                repeat(glyphsInSubtable) { glyphOffset ->
                    if (exceedsCumulativeLimit(budget.compressed, imageSize, profile.limits.maxTotalCompressedBytes)) {
                        return limit(BitmapResourceLimit.TOTAL_COMPRESSED_BYTES, budget.compressed + imageSize, profile.limits.maxTotalCompressedBytes, "EBDT")
                    }
                    if (exceedsCumulativeLimit(budget.decoded, dims.decodedByteCount, profile.limits.maxTotalDecodedBytes)) {
                        return limit(BitmapResourceLimit.TOTAL_DECODED_BYTES, budget.decoded + dims.decodedByteCount, profile.limits.maxTotalDecodedBytes, "EBDT")
                    }
                    val dataOffset = imageDataOffset + glyphOffset.toLong() * imageSize
                    val dataEnd = checkedRangeEnd(dataOffset, imageSize, ebdt.size)
                        ?: return invalid("font.ebdt.truncated", "EBDT image format 5 data is truncated.", "EBDT")
                    val glyphId = GlyphId(firstGlyph + glyphOffset)
                    val seenIndex = glyphId.value - size.startGlyphId
                    if (seen[seenIndex]) return invalid("font.eblc.duplicate-glyph", "EBLC strike has overlapping glyph records.", "EBLC")
                    seen[seenIndex] = true
                    if (retain) {
                        records!![glyphId] = EbdtFormatOneRecord(
                            width = sharedWidth,
                            height = sharedHeight,
                            bearingX = sharedBearingX,
                            bearingY = sharedBearingY,
                            advance = sharedAdvance,
                            advanceY = sharedAdvanceY,
                            bytesPerRow = dims.bytesPerRow,
                            bitAligned = true,
                            packedPixels = ebdt.copyOfRange(dataOffset.toInt(), dataEnd),
                        )
                    }
                    budget.compressed += imageSize
                    budget.decoded += dims.decodedByteCount
                }
            } else {
                val offsetEntryBytes = if (indexFormat == 1) 4L else 2L
                val offsetArrayStart = subtableOffset + INDEX_SUBTABLE_HEADER_LENGTH
                checkedRangeEnd(offsetArrayStart, (glyphsInSubtable + 1).toLong() * offsetEntryBytes, indexTablesEnd)
                    ?: return invalid("font.eblc.invalid-index-tables-range", "EBLC image-offset array exceeds its declared strike region.", "EBLC")
                var previousOffset = -1L
                val offsets = LongArray(glyphsInSubtable + 1)
                repeat(glyphsInSubtable + 1) { offsetIndex ->
                    val at = offsetArrayStart.toInt() + offsetIndex * offsetEntryBytes.toInt()
                    val value = (if (indexFormat == 1) readUInt32(eblc, at)?.toLong() else readUInt16(eblc, at)?.toLong())
                        ?: return invalid("font.eblc.truncated", "EBLC image offset is truncated.", "EBLC")
                    if (value < previousOffset) return invalid("font.eblc.invalid-offset-order", "EBLC image offsets are not monotonic.", "EBLC")
                    offsets[offsetIndex] = value
                    previousOffset = value
                }
                val isBigMetrics = imageFormat == 6 || imageFormat == 7
                val bitAligned = imageFormat == 2 || imageFormat == 7
                repeat(glyphsInSubtable) { glyphOffset ->
                    val length = offsets[glyphOffset + 1] - offsets[glyphOffset]
                    if (length == 0L) return@repeat
                    if (length > profile.limits.maxCompressedBytes.toLong()) {
                        return limit(BitmapResourceLimit.COMPRESSED_BYTES, length, profile.limits.maxCompressedBytes, "EBDT")
                    }
                    if (exceedsCumulativeLimit(budget.compressed, length, profile.limits.maxTotalCompressedBytes)) {
                        return limit(BitmapResourceLimit.TOTAL_COMPRESSED_BYTES, budget.compressed + length, profile.limits.maxTotalCompressedBytes, "EBDT")
                    }
                    val dataOffset = imageDataOffset + offsets[glyphOffset]
                    val dataEnd = checkedRangeEnd(dataOffset, length, ebdt.size)
                        ?: return invalid("font.ebdt.truncated", "EBDT image data is truncated.", "EBDT")
                    val parsedRecord = when (
                        val parsed = readInlineAlphaImage(ebdt, dataOffset.toInt(), dataEnd, bitDepth, isBigMetrics, bitAligned, profile)
                    ) {
                        is FontOperationResult.Success -> parsed.value
                        is FontOperationResult.Failure -> return parsed
                        is FontOperationResult.Cancelled -> return parsed
                    }
                    if (exceedsCumulativeLimit(budget.decoded, parsedRecord.decodedByteCount, profile.limits.maxTotalDecodedBytes)) {
                        return limit(BitmapResourceLimit.TOTAL_DECODED_BYTES, budget.decoded + parsedRecord.decodedByteCount, profile.limits.maxTotalDecodedBytes, "EBDT")
                    }
                    val glyphId = GlyphId(firstGlyph + glyphOffset)
                    val seenIndex = glyphId.value - size.startGlyphId
                    if (seen[seenIndex]) return invalid("font.eblc.duplicate-glyph", "EBLC strike has overlapping glyph records.", "EBLC")
                    seen[seenIndex] = true
                    if (retain) {
                        records!![glyphId] = EbdtFormatOneRecord(
                            width = parsedRecord.width,
                            height = parsedRecord.height,
                            bearingX = parsedRecord.bearingX,
                            bearingY = parsedRecord.bearingY,
                            advance = parsedRecord.advance,
                            advanceY = parsedRecord.advanceY,
                            bytesPerRow = parsedRecord.bytesPerRow,
                            bitAligned = bitAligned,
                            packedPixels = ebdt.copyOfRange(parsedRecord.packedPixelsOffset, dataEnd),
                        )
                    }
                    budget.compressed += length
                    budget.decoded += parsedRecord.decodedByteCount
                }
            }
        }
        return FontOperationResult.Success(Unit)
    }

    private data class ValidatedBitmapDims(val bytesPerRow: Int, val decodedByteCount: Long)

    private fun validateBitmapMetrics(
        width: Int,
        height: Int,
        bitDepth: Int,
        bitAligned: Boolean,
        payloadBytes: Long,
        profile: BitmapProfile,
    ): FontOperationResult<ValidatedBitmapDims> {
        if (width == 0 || height == 0) {
            return invalid("font.ebdt.invalid-image", "EBDT image has zero dimensions.", "EBDT")
        }
        if (width > profile.limits.maxWidth) {
            return limit(BitmapResourceLimit.WIDTH, width.toLong(), profile.limits.maxWidth, "EBDT")
        }
        if (height > profile.limits.maxHeight) {
            return limit(BitmapResourceLimit.HEIGHT, height.toLong(), profile.limits.maxHeight, "EBDT")
        }
        val pixelCount = width.toLong() * height.toLong()
        if (pixelCount > profile.limits.maxPixels.toLong()) {
            return limit(BitmapResourceLimit.PIXELS, pixelCount, profile.limits.maxPixels, "EBDT")
        }
        if (pixelCount > profile.limits.maxDecodedBytes.toLong()) {
            return limit(BitmapResourceLimit.DECODED_BYTES, pixelCount, profile.limits.maxDecodedBytes, "EBDT")
        }
        val bytesPerRow = (width * bitDepth + 7) / 8
        val expectedPayloadBytes = if (bitAligned) {
            (pixelCount * bitDepth.toLong() + 7L) / 8L
        } else {
            bytesPerRow.toLong() * height.toLong()
        }
        if (payloadBytes != expectedPayloadBytes) {
            return invalid("font.ebdt.invalid-image", "EBDT image byte length is invalid.", "EBDT")
        }
        return FontOperationResult.Success(ValidatedBitmapDims(bytesPerRow, pixelCount))
    }

    private fun readInlineAlphaImage(
        data: ByteArray,
        start: Int,
        end: Int,
        bitDepth: Int,
        isBigMetrics: Boolean,
        bitAligned: Boolean,
        profile: BitmapProfile,
    ): FontOperationResult<ParsedEbdtFormatOneRecord> {
        val metricsLength = if (isBigMetrics) BIG_GLYPH_METRICS_LENGTH else SMALL_GLYPH_METRICS_LENGTH
        if (end - start < metricsLength) {
            return invalid("font.ebdt.truncated", "EBDT image metrics are truncated.", "EBDT")
        }
        val height = data[start].toInt() and 0xFF
        val width = data[start + 1].toInt() and 0xFF
        val payloadBytes = (end - start - metricsLength).toLong()
        val dims = when (val validated = validateBitmapMetrics(width, height, bitDepth, bitAligned, payloadBytes, profile)) {
            is FontOperationResult.Success -> validated.value
            is FontOperationResult.Failure -> return validated
            is FontOperationResult.Cancelled -> return validated
        }
        return FontOperationResult.Success(
            ParsedEbdtFormatOneRecord(
                width = width,
                height = height,
                bearingX = data[start + 2].toInt(),
                bearingY = data[start + 3].toInt(),
                advance = data[start + 4].toInt() and 0xFF,
                advanceY = if (isBigMetrics) data[start + 7].toInt() and 0xFF else 0,
                bytesPerRow = dims.bytesPerRow,
                packedPixelsOffset = start + metricsLength,
                decodedByteCount = dims.decodedByteCount,
            ),
        )
    }

    private fun readBitmapSizeTable(bytes: ByteArray, offset: Int): FontOperationResult<BitmapSizeTable> {
        if (checkedRangeEnd(offset, BITMAP_SIZE_TABLE_LENGTH, bytes.size) == null) {
            return invalid("font.eblc.truncated", "EBLC bitmap size table is truncated.", "EBLC")
        }
        val indexSubTableArrayOffset = readUInt32(bytes, offset)?.toLong()
            ?: return invalid("font.eblc.truncated", "EBLC bitmap size table is truncated.", "EBLC")
        val indexTablesSize = readUInt32(bytes, offset + 4)?.toLong()
            ?: return invalid("font.eblc.truncated", "EBLC bitmap size table is truncated.", "EBLC")
        val numberOfIndexSubTables = readUInt32(bytes, offset + 8)?.toLong()
            ?: return invalid("font.eblc.truncated", "EBLC bitmap size table is truncated.", "EBLC")
        if (numberOfIndexSubTables > Int.MAX_VALUE) {
            return invalid("font.eblc.invalid-subtable-count", "EBLC subtable count is invalid.", "EBLC")
        }
        val startGlyphId = readUInt16(bytes, offset + 40)?.toInt()
            ?: return invalid("font.eblc.truncated", "EBLC bitmap size table is truncated.", "EBLC")
        val endGlyphId = readUInt16(bytes, offset + 42)?.toInt()
            ?: return invalid("font.eblc.truncated", "EBLC bitmap size table is truncated.", "EBLC")
        val ppemX = bytes[offset + 44].toInt() and 0xFF
        val ppemY = bytes[offset + 45].toInt() and 0xFF
        if (ppemX == 0 || ppemY == 0) {
            return invalid("font.eblc.invalid-strike", "EBLC strike ppem values must be positive.", "EBLC")
        }
        val bitDepth = bytes[offset + 46].toInt() and 0xFF
        if (bitDepth !in 1..32) {
            return invalid("font.eblc.invalid-strike", "EBLC strike bit depth must be between 1 and 32.", "EBLC")
        }
        val flags = bytes[offset + 47].toInt() and 0xFF
        return FontOperationResult.Success(
            BitmapSizeTable(
                indexSubTableArrayOffset = indexSubTableArrayOffset,
                indexTablesSize = indexTablesSize,
                numberOfIndexSubTables = numberOfIndexSubTables.toInt(),
                startGlyphId = startGlyphId,
                endGlyphId = endGlyphId,
                flags = flags,
                strike = BitmapStrike(ppemX, ppemY, bitDepth),
            ),
        )
    }

    private fun invalid(code: String, message: String, table: String): FontOperationResult.Failure =
        FontOperationResult.Failure(FontError.FontDataFailure(code, message, FontDiagnosticLocation.Table(table)))

    private fun limit(
        dimension: BitmapResourceLimit,
        observed: Long,
        maximum: Int,
        table: String,
    ): FontOperationResult.Failure =
        FontOperationResult.Failure(
            FontError.BitmapResourceLimitExceeded(
                limit = dimension,
                observed = observed,
                maximum = maximum.toLong(),
                location = FontDiagnosticLocation.Table(table),
            ),
        )

    private fun unsupported(message: String): FontOperationResult.Failure =
        FontOperationResult.Failure(FontError.UnsupportedRepresentationProfile(message, FontDiagnosticLocation.Table("EBLC")))
}

private fun exceedsCumulativeLimit(total: Long, increment: Long, maximum: Int): Boolean =
    increment > maximum.toLong() || total > maximum.toLong() - increment

private class EbdtCumulativeBudget {
    var compressed: Long = 0L
    var decoded: Long = 0L
}

private data class BitmapSizeTable(
    val indexSubTableArrayOffset: Long,
    val indexTablesSize: Long,
    val numberOfIndexSubTables: Int,
    val startGlyphId: Int,
    val endGlyphId: Int,
    val flags: Int,
    val strike: BitmapStrike,
)

internal data class EbdtFormatOneRecord(
    val width: Int,
    val height: Int,
    val bearingX: Int,
    val bearingY: Int,
    val advance: Int,
    val advanceY: Int,
    val bytesPerRow: Int,
    val bitAligned: Boolean,
    val packedPixels: ByteArray,
)

private data class ParsedEbdtFormatOneRecord(
    val width: Int,
    val height: Int,
    val bearingX: Int,
    val bearingY: Int,
    val advance: Int,
    val advanceY: Int,
    val bytesPerRow: Int,
    val packedPixelsOffset: Int,
    val decodedByteCount: Long,
)

private const val HORIZONTAL_STRIKE_FLAG = 0x01
private const val RESERVED_STRIKE_FLAGS_MASK = 0xFC

private const val EBLC_HEADER_LENGTH = 8
private const val EBDT_HEADER_LENGTH = 4
private const val BITMAP_SIZE_TABLE_LENGTH = 48
private const val INDEX_SUBTABLE_ARRAY_ENTRY_LENGTH = 8
private const val INDEX_SUBTABLE_HEADER_LENGTH = 8L
private const val SMALL_GLYPH_METRICS_LENGTH = 5
private const val BIG_GLYPH_METRICS_LENGTH = 8
private const val EBLC_VERSION_2: UInt = 0x00020000u
private const val EBDT_VERSION_2: UInt = 0x00020000u
private const val CBLC_VERSION_3: UInt = 0x00030000u
private val SUPPORTED_BIT_DEPTHS = setOf(1, 2, 4, 8)
private const val MAX_CAPABILITY_TABLE_BYTES = 16 * 1024 * 1024
private const val MAX_CAPABILITY_STRIKES = 64
private const val MAX_CAPABILITY_INDEX_SUBTABLES = 4_096
private const val MAX_CAPABILITY_RECORDS = 65_536
private const val MAX_CAPABILITY_DIMENSION = 255
private const val MAX_CAPABILITY_PIXELS = MAX_CAPABILITY_DIMENSION * MAX_CAPABILITY_DIMENSION
private const val MAX_CAPABILITY_DECODED_BYTES = 64 * 1024 * 1024
