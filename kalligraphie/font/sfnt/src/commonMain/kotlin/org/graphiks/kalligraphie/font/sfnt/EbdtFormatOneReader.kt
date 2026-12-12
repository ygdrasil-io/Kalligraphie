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
 * Fully validated EBDT version 2.0 / EBLC version 2.0 bitmap route.
 *
 * This value supports only EBLC index-subtable format 1 with EBDT image format 1 and one-bit,
 * byte-aligned rows. PNG, JPEG, color, composite, big-metrics, and other index formats are
 * rejected while opening the route. It retains only the selected strike's validated records and
 * never exposes raw EBDT bytes to a consumer.
 */
@org.graphiks.kalligraphie.api.KalligraphieInternalApi
public class EbdtFormatOneData internal constructor(
    private val strike: BitmapStrike,
    private val glyphCount: Int,
    private val records: Map<GlyphId, EbdtFormatOneRecord>,
) {
    /**
     * Decodes one validated glyph into portable alpha pixels.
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
        val pixels = ByteArray(record.width * record.height)
        var output = 0
        for (row in 0 until record.height) {
            if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
            for (column in 0 until record.width) {
                val sourceByte = record.packedPixels[row * record.bytesPerRow + column / 8].toInt() and 0xFF
                pixels[output++] = if ((sourceByte and (0x80 ushr (column and 7))) != 0) 0xFF.toByte() else 0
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
                metrics = BitmapGlyphMetrics(advanceX = record.advance, advanceY = 0),
                pixelFormat = BitmapPixelFormat.ALPHA_8,
                colorSpace = GlyphColorSpace.SRGB,
                decodedPixels = pixels,
            ),
        )
    }
}

/** Reads the declared EBDT format-1 bitmap route into portable bounded records. */
@org.graphiks.kalligraphie.api.KalligraphieInternalApi
public object EbdtFormatOneReader {
    /**
     * Reports whether both bitmap tables declare the only versions this route can open.
     *
     * This inexpensive check validates the minimum header length and the EBLC/EBDT version pair
     * only. Call [read] with an exact [BitmapProfile] to validate a strike, index subtables,
     * image records, codecs, and resource limits before issuing a certificate.
     */
    public fun hasSupportedVersionTwoHeaders(
        eblcTable: ByteArray,
        ebdtTable: ByteArray,
    ): Boolean =
        eblcTable.size >= EBLC_HEADER_LENGTH &&
            ebdtTable.size >= EBDT_HEADER_LENGTH &&
            readUInt32(eblcTable, 0) == EBLC_VERSION_2 &&
            readUInt32(ebdtTable, 0) == EBDT_VERSION_2

    /** Lists valid declared strikes from an `EBLC` header without decoding glyph image payloads. */
    public fun listStrikes(eblcTable: ByteArray, maxStrikes: Int = MAX_CAPABILITY_STRIKES): List<BitmapStrike> {
        if (eblcTable.size < EBLC_HEADER_LENGTH || readUInt32(eblcTable, 0) != EBLC_VERSION_2) return emptyList()
        val strikeCount = readUInt32(eblcTable, 4)?.toLong() ?: return emptyList()
        if (strikeCount !in 1L..maxStrikes.toLong()) return emptyList()
        if (checkedRangeEnd(EBLC_HEADER_LENGTH.toLong(), strikeCount * BITMAP_SIZE_TABLE_LENGTH, eblcTable.size) == null) {
            return emptyList()
        }
        val out = ArrayList<BitmapStrike>(strikeCount.toInt())
        repeat(strikeCount.toInt()) { index ->
            when (val parsed = readBitmapSizeTable(eblcTable, EBLC_HEADER_LENGTH + index * BITMAP_SIZE_TABLE_LENGTH)) {
                is FontOperationResult.Success -> out += parsed.value.strike
                else -> return emptyList()
            }
        }
        return out
    }

    /**
     * Reports whether every declared strike can use this reader's exact format-1 route.
     *
     * The predicate is conservative: a table is accepted only when *every* declared strike is
     * route-valid, so a single malformed or over-budget strike withdraws the route from the face.
     * It walks all strikes in one bounded pass that validates headers, strike envelopes, subtable
     * boundaries, glyph ranges, image formats, offsets, and image records with conservative
     * implementation limits while retaining no records and no pixels. Compressed and decoded byte
     * budgets accumulate across every declared strike, and a breach exits early with `false`.
     *
     * These cumulative totals are deliberately stricter than [read], which resets both totals for
     * the one strike its [BitmapProfile] selects. The two entry points are asymmetric: a `false`
     * here does not imply that any individual strike's [read] would fail, and a successful [read]
     * does not imply the table passes this predicate. The predicate publishes no data and is
     * intended only for a face capability prefilter. Call [read] again with the consumer's exact
     * [BitmapProfile] before issuing a certificate.
     */
    public fun hasStructurallyValidFormatOneTables(
        eblcTable: ByteArray,
        ebdtTable: ByteArray,
        glyphCount: Int,
    ): Boolean {
        if (!hasSupportedVersionTwoHeaders(eblcTable, ebdtTable) || glyphCount <= 0) return false
        if (eblcTable.size > MAX_CAPABILITY_TABLE_BYTES || ebdtTable.size > MAX_CAPABILITY_TABLE_BYTES) return false
        val strikeCount = readUInt32(eblcTable, 4)?.toLong() ?: return false
        if (strikeCount !in 1L..MAX_CAPABILITY_STRIKES.toLong()) return false
        if (checkedRangeEnd(EBLC_HEADER_LENGTH.toLong(), strikeCount * BITMAP_SIZE_TABLE_LENGTH, eblcTable.size) == null) return false
        val budget = EbdtCumulativeBudget()
        val seenStrikes = HashSet<BitmapStrike>()
        repeat(strikeCount.toInt()) { index ->
            val size = when (val parsed = readBitmapSizeTable(eblcTable, EBLC_HEADER_LENGTH + index * BITMAP_SIZE_TABLE_LENGTH)) {
                is FontOperationResult.Success -> parsed.value
                else -> return false
            }
            if (!hasSupportedStrikeBitDepth(size) || !isStrikeGlyphRangeWithinFace(size, glyphCount)) {
                return false
            }
            if (!seenStrikes.add(size.strike)) return false
            val walked = visitStrike(
                eblc = eblcTable,
                ebdt = ebdtTable,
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
     * Parses the exact strike requested by [profile].
     *
     * The operation validates every index subtable and every image record in the selected strike
     * before it returns. A different strike, another bit depth, an unsupported codec, truncated
     * data, or a limit breach is returned as a typed failure rather than deferred to a renderer.
     *
     * @param eblcTable exact bytes of the OpenType `EBLC` table.
     * @param ebdtTable exact bytes of the OpenType `EBDT` table.
     * @param glyphCount number of glyph identifiers declared by the face.
     * @param profile exact strike, format, color-space, and resource requirements.
     */
    public fun read(
        eblcTable: ByteArray,
        ebdtTable: ByteArray,
        glyphCount: Int,
        profile: BitmapProfile,
    ): FontOperationResult<EbdtFormatOneData> {
        if (glyphCount <= 0) return invalid("font.ebdt.invalid-glyph-count", "EBDT requires a positive face glyph count.", "EBLC")
        if (profile.schemaVersion != 2 || BitmapPixelFormat.ALPHA_8 !in profile.acceptedPixelFormats || GlyphColorSpace.SRGB !in profile.acceptedColorSpaces) {
            return unsupported("Only schema version 2 EBDT format 1 alpha pixels are supported.")
        }
        if (eblcTable.size > profile.limits.maxIndexTableBytes) {
            return limit(BitmapResourceLimit.INDEX_TABLE_BYTES, eblcTable.size.toLong(), profile.limits.maxIndexTableBytes, "EBLC")
        }
        if (ebdtTable.size > profile.limits.maxSourceTableBytes) {
            return limit(BitmapResourceLimit.SOURCE_TABLE_BYTES, ebdtTable.size.toLong(), profile.limits.maxSourceTableBytes, "EBDT")
        }
        if (eblcTable.size < EBLC_HEADER_LENGTH) return invalid("font.eblc.truncated", "EBLC header is truncated.", "EBLC")
        if (readUInt32(eblcTable, 0) != EBLC_VERSION_2) return unsupported("Only EBLC version 2.0 is supported.")
        if (ebdtTable.size < EBDT_HEADER_LENGTH) return invalid("font.ebdt.truncated", "EBDT header is truncated.", "EBDT")
        if (readUInt32(ebdtTable, 0) != EBDT_VERSION_2) return unsupported("Only EBDT version 2.0 is supported.")
        val strikeCount = readUInt32(eblcTable, 4)?.toLong()
            ?: return invalid("font.eblc.truncated", "EBLC strike count is truncated.", "EBLC")
        if (strikeCount > profile.limits.maxStrikes.toLong()) {
            return limit(BitmapResourceLimit.STRIKES, strikeCount, profile.limits.maxStrikes, "EBLC")
        }
        checkedRangeEnd(EBLC_HEADER_LENGTH.toLong(), strikeCount * BITMAP_SIZE_TABLE_LENGTH, eblcTable.size)
            ?: return invalid("font.eblc.truncated", "EBLC bitmap size tables are truncated.", "EBLC")

        var selected: BitmapSizeTable? = null
        repeat(strikeCount.toInt()) { index ->
            val table = when (val parsed = readBitmapSizeTable(eblcTable, EBLC_HEADER_LENGTH + index * BITMAP_SIZE_TABLE_LENGTH)) {
                is FontOperationResult.Success -> parsed.value
                is FontOperationResult.Failure -> return parsed
                is FontOperationResult.Cancelled -> return parsed
            }
            if (table.strike == profile.strike) {
                if (selected != null) return invalid("font.eblc.duplicate-strike", "EBLC declares the requested strike more than once.", "EBLC")
                selected = table
            }
        }
        val size = selected ?: return unsupported("The exact requested bitmap strike is unavailable.")
        if (!hasSupportedStrikeBitDepth(size)) return unsupported("Only one-bit EBDT image data is supported.")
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

    private fun hasSupportedStrikeBitDepth(size: BitmapSizeTable): Boolean =
        size.strike.bitDepth == SUPPORTED_BIT_DEPTH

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
            if (indexFormat != 1 || imageFormat != 1) return unsupported("Only EBLC index format 1 and EBDT image format 1 are supported.")
            val glyphsInSubtable = lastGlyph - firstGlyph + 1
            if (glyphsInSubtable > profile.limits.maxRecordCount - recordCount) {
                return limit(BitmapResourceLimit.RECORD_COUNT, (recordCount + glyphsInSubtable).toLong(), profile.limits.maxRecordCount, "EBLC")
            }
            recordCount += glyphsInSubtable
            val offsetArrayStart = subtableOffset + INDEX_SUBTABLE_HEADER_LENGTH
            checkedRangeEnd(offsetArrayStart, (glyphsInSubtable + 1).toLong() * 4L, indexTablesEnd)
                ?: return invalid("font.eblc.invalid-index-tables-range", "EBLC image-offset array exceeds its declared strike region.", "EBLC")
            var previousOffset = -1L
            val offsets = LongArray(glyphsInSubtable + 1)
            repeat(glyphsInSubtable + 1) { offsetIndex ->
                val value = readUInt32(eblc, offsetArrayStart.toInt() + offsetIndex * 4)?.toLong()
                    ?: return invalid("font.eblc.truncated", "EBLC image offset is truncated.", "EBLC")
                if (value < previousOffset) return invalid("font.eblc.invalid-offset-order", "EBLC image offsets are not monotonic.", "EBLC")
                offsets[offsetIndex] = value
                previousOffset = value
            }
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
                val parsedRecord = when (val parsed = readImageFormatOne(ebdt, dataOffset.toInt(), dataEnd, profile)) {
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
                        bytesPerRow = parsedRecord.bytesPerRow,
                        packedPixels = ebdt.copyOfRange(parsedRecord.packedPixelsOffset, dataEnd),
                    )
                }
                budget.compressed += length
                budget.decoded += parsedRecord.decodedByteCount
            }
        }
        return FontOperationResult.Success(Unit)
    }

    private fun readImageFormatOne(
        data: ByteArray,
        start: Int,
        end: Int,
        profile: BitmapProfile,
    ): FontOperationResult<ParsedEbdtFormatOneRecord> {
        if (end - start < SMALL_GLYPH_METRICS_LENGTH) {
            return invalid("font.ebdt.truncated", "EBDT image format 1 metrics are truncated.", "EBDT")
        }
        val height = data[start].toInt() and 0xFF
        val width = data[start + 1].toInt() and 0xFF
        if (width == 0 || height == 0) {
            return invalid("font.ebdt.invalid-image", "EBDT image format 1 has zero dimensions.", "EBDT")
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
        val bytesPerRow = (width + 7) / 8
        val expectedLength = SMALL_GLYPH_METRICS_LENGTH.toLong() + bytesPerRow.toLong() * height.toLong()
        if ((end - start).toLong() != expectedLength) {
            return invalid("font.ebdt.invalid-image", "EBDT image format 1 byte length is invalid.", "EBDT")
        }
        return FontOperationResult.Success(ParsedEbdtFormatOneRecord(
            width = width,
            height = height,
            bearingX = data[start + 2].toInt(),
            bearingY = data[start + 3].toInt(),
            advance = data[start + 4].toInt() and 0xFF,
            bytesPerRow = bytesPerRow,
            packedPixelsOffset = start + SMALL_GLYPH_METRICS_LENGTH,
            decodedByteCount = pixelCount,
        ))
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
        return FontOperationResult.Success(BitmapSizeTable(
            indexSubTableArrayOffset = indexSubTableArrayOffset,
            indexTablesSize = indexTablesSize,
            numberOfIndexSubTables = numberOfIndexSubTables.toInt(),
            startGlyphId = startGlyphId,
            endGlyphId = endGlyphId,
            strike = BitmapStrike(ppemX, ppemY, bitDepth),
        ))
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
    val strike: BitmapStrike,
)

internal data class EbdtFormatOneRecord(
    val width: Int,
    val height: Int,
    val bearingX: Int,
    val bearingY: Int,
    val advance: Int,
    val bytesPerRow: Int,
    val packedPixels: ByteArray,
)

private data class ParsedEbdtFormatOneRecord(
    val width: Int,
    val height: Int,
    val bearingX: Int,
    val bearingY: Int,
    val advance: Int,
    val bytesPerRow: Int,
    val packedPixelsOffset: Int,
    val decodedByteCount: Long,
)

private const val EBLC_HEADER_LENGTH = 8
private const val EBDT_HEADER_LENGTH = 4
private const val BITMAP_SIZE_TABLE_LENGTH = 48
private const val INDEX_SUBTABLE_ARRAY_ENTRY_LENGTH = 8
private const val INDEX_SUBTABLE_HEADER_LENGTH = 8L
private const val SMALL_GLYPH_METRICS_LENGTH = 5
private const val EBLC_VERSION_2: UInt = 0x00020000u
private const val EBDT_VERSION_2: UInt = 0x00020000u
private const val SUPPORTED_BIT_DEPTH = 1
private const val MAX_CAPABILITY_TABLE_BYTES = 16 * 1024 * 1024
private const val MAX_CAPABILITY_STRIKES = 64
private const val MAX_CAPABILITY_INDEX_SUBTABLES = 4_096
private const val MAX_CAPABILITY_RECORDS = 65_536
private const val MAX_CAPABILITY_DIMENSION = 255
private const val MAX_CAPABILITY_PIXELS = MAX_CAPABILITY_DIMENSION * MAX_CAPABILITY_DIMENSION
private const val MAX_CAPABILITY_DECODED_BYTES = 64 * 1024 * 1024
