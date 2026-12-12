@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class KernReaderTest {
    @Test
    fun readsOpenTypeVersion0Format0SubtablesWithAccumulationAndOverride() {
        val addSub1 = otFormat0Subtable(
            coverage = 0x0001, // horizontal, format 0, additive
            pairs = listOf(Triple(1, 2, -50), Triple(3, 4, 20)),
        )
        val addSub2 = otFormat0Subtable(
            coverage = 0x0001, // additive
            pairs = listOf(Triple(1, 2, -10), Triple(5, 6, -30)),
        )
        val verticalSub = otFormat0Subtable(
            coverage = 0x0000, // vertical -> ignored
            pairs = listOf(Triple(1, 2, 999)),
        )
        val crossStreamSub = otFormat0Subtable(
            coverage = 0x0005, // horizontal + cross-stream -> ignored
            pairs = listOf(Triple(1, 2, 888)),
        )
        val table = otKernTable(listOf(addSub1, addSub2, verticalSub, crossStreamSub))
        val kern = assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(table)).value

        assertEquals(-60, kern.adjustment(1, 2))
        assertEquals(20, kern.adjustment(3, 4))
        assertEquals(-30, kern.adjustment(5, 6))
        assertEquals(0, kern.adjustment(2, 1))

        // Override bit (0x0008) replaces prior accumulated value for matching pair.
        val overrideSub = otFormat0Subtable(
            coverage = 0x0009, // horizontal + override
            pairs = listOf(Triple(1, 2, -15)),
        )
        val overridden = assertIs<FontOperationResult.Success<KernTableData>>(
            KernReader.read(otKernTable(listOf(addSub1, overrideSub))),
        ).value
        assertEquals(-15, overridden.adjustment(1, 2))
        assertEquals(20, overridden.adjustment(3, 4))
    }

    @Test
    fun readsAppleVersion1Format0SubtablesAndIgnoresVerticalOrCrossStream() {
        val horiz = appleFormat0Subtable(
            coverage = 0x0000, // horizontal, format 0
            pairs = listOf(Triple(10, 20, -45), Triple(20, 30, 12)),
        )
        val vert = appleFormat0Subtable(
            coverage = 0x8000, // vertical -> ignored
            pairs = listOf(Triple(10, 20, 500)),
        )
        val table = appleKernTable(listOf(horiz, vert))
        val kern = assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(table)).value

        assertEquals(-45, kern.adjustment(10, 20))
        assertEquals(12, kern.adjustment(20, 30))
        assertEquals(0, kern.adjustment(1, 1))
    }

    @Test
    fun rejectsTruncatedOrUnsupportedKernHeaderWithTypedFailure() {
        assertIs<FontError.InvalidFontData>(assertIs<FontOperationResult.Failure>(KernReader.read(byteArrayOf(0, 0))).error)

        val badVersion = byteArrayOf(0, 9, 0, 0, 0, 0, 0, 0)
        assertIs<FontError.InvalidFontData>(assertIs<FontOperationResult.Failure>(KernReader.read(badVersion)).error)

        // Subtable declares length exceeding table size.
        val truncSub = ByteArray(14).also { b ->
            b.u16(0, 0); b.u16(2, 1) // OT v0, 1 subtable
            b.u16(4, 0); b.u16(6, 50); b.u16(8, 0x0001) // length = 50 > remaining
        }
        assertIs<FontError.InvalidFontData>(assertIs<FontOperationResult.Failure>(KernReader.read(truncSub)).error)

        // Apple v1.0 truncated header (6 bytes, starts with 0x00010000) reports truncated v1 header.
        val truncAppleV1 = byteArrayOf(0, 1, 0, 0, 0, 0)
        val appleFail = assertIs<FontOperationResult.Failure>(KernReader.read(truncAppleV1))
        assertIs<FontError.InvalidFontData>(appleFail.error)
        assertEquals("kern v1 header is truncated.", appleFail.error.message)
    }

    @Test
    fun doesNotDoubleAccumulateDuplicatePairsWithinOneSubtableAndHandlesHighGlyphIds() {
        // Duplicate key (1, 2) within the SAME additive subtable must contribute once (first entry), not sum onto itself.
        val dupSub = ByteArray(6 + 8 + 3 * 6).also { b ->
            b.u16(0, 0); b.u16(2, b.size); b.u16(4, 0x0001); b.u16(6, 3)
            b.u16(14, 1); b.u16(16, 2); b.u16(18, (-50) and 0xFFFF)
            b.u16(20, 1); b.u16(22, 2); b.u16(24, (-10) and 0xFFFF)
            b.u16(26, 0x9000); b.u16(28, 0xA000); b.u16(30, (-25) and 0xFFFF)
        }
        val kern = assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(otKernTable(listOf(dupSub)))).value
        assertEquals(-50, kern.adjustment(1, 2))
        assertEquals(-25, kern.adjustment(0x9000, 0xA000))
    }

    @Test
    fun decodesOpenTypeV0SubtableExceedingUint16LengthWraparound() {
        // 11 000 pairs -> 14 + 66 000 = 66 014 bytes; uint16 length wraps to 66 014 & 0xFFFF = 478.
        val nPairs = 11_000
        val realLen = 14 + nPairs * 6
        val sub = ByteArray(realLen).also { b ->
            b.u16(0, 0)
            b.u16(2, realLen and 0xFFFF) // wrapped uint16 length
            b.u16(4, 0x0001)
            b.u16(6, nPairs)
            for (i in 0 until nPairs) {
                val at = 14 + i * 6
                b.u16(at, 1)
                b.u16(at + 2, i + 1)
                b.u16(at + 4, (if (i == nPairs - 1) -77 else -1) and 0xFFFF)
            }
        }
        val kern = assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(otKernTable(listOf(sub)))).value
        assertEquals(-1, kern.adjustment(1, 1))
        assertEquals(-77, kern.adjustment(1, nPairs))
    }

    @Test
    fun ignoresAppleV1SubtablesWithNonZeroTupleIndexOrVariationAndEmptySubtables() {
        // Apple v1 subtable with coverage=0x0000 (horizontal format 0) but tupleIndex=1 (variation) must be ignored.
        val tupleSub = appleFormat0Subtable(coverage = 0x0000, pairs = listOf(Triple(1, 2, -99))).also { b ->
            b.u16(6, 1) // tupleIndex = 1
        }
        val variationSub = appleFormat0Subtable(coverage = 0x2000, pairs = listOf(Triple(1, 2, -88)))
        val emptyV0 = otKernTable(emptyList())
        val emptyV1 = appleKernTable(emptyList())
        val zeroPairsSub = otFormat0Subtable(coverage = 0x0001, pairs = emptyList())
        val minSub = otFormat0Subtable(coverage = 0x0003, pairs = listOf(Triple(1, 2, -55))) // minimum bit 0x0002

        assertEquals(0, assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(appleKernTable(listOf(tupleSub, variationSub)))).value.adjustment(1, 2))
        assertEquals(0, assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(emptyV0)).value.pairCount)
        assertEquals(0, assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(emptyV1)).value.pairCount)
        assertEquals(0, assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(otKernTable(listOf(zeroPairsSub, minSub)))).value.adjustment(1, 2))
    }
}

private fun otFormat0Subtable(coverage: Int, pairs: List<Triple<Int, Int, Int>>): ByteArray {
    val sorted = pairs.sortedBy { (it.first.toLong() shl 16) or it.second.toLong() }
    val len = 6 + 8 + sorted.size * 6
    return ByteArray(len).also { b ->
        b.u16(0, 0) // subtable version
        b.u16(2, len)
        b.u16(4, coverage)
        b.u16(6, sorted.size)
        for ((i, p) in sorted.withIndex()) {
            val at = 14 + i * 6
            b.u16(at, p.first)
            b.u16(at + 2, p.second)
            b.u16(at + 4, p.third and 0xFFFF)
        }
    }
}

private fun otKernTable(subtables: List<ByteArray>): ByteArray {
    val out = ByteArray(4 + subtables.sumOf { it.size })
    out.u16(0, 0); out.u16(2, subtables.size)
    var cur = 4
    for (s in subtables) { s.copyInto(out, cur); cur += s.size }
    return out
}

private fun appleFormat0Subtable(coverage: Int, pairs: List<Triple<Int, Int, Int>>): ByteArray {
    val sorted = pairs.sortedBy { (it.first.toLong() shl 16) or it.second.toLong() }
    val len = 8 + 8 + sorted.size * 6
    return ByteArray(len).also { b ->
        b.u32(0, len)
        b.u16(4, coverage)
        b.u16(6, 0) // tupleIndex
        b.u16(8, sorted.size)
        for ((i, p) in sorted.withIndex()) {
            val at = 16 + i * 6
            b.u16(at, p.first)
            b.u16(at + 2, p.second)
            b.u16(at + 4, p.third and 0xFFFF)
        }
    }
}

private fun appleKernTable(subtables: List<ByteArray>): ByteArray {
    val out = ByteArray(8 + subtables.sumOf { it.size })
    out.u32(0, 0x00010000); out.u32(4, subtables.size)
    var cur = 8
    for (s in subtables) { s.copyInto(out, cur); cur += s.size }
    return out
}

private fun ByteArray.u16(at: Int, v: Int) { this[at] = (v ushr 8).toByte(); this[at + 1] = v.toByte() }
private fun ByteArray.u32(at: Int, v: Int) {
    this[at] = (v ushr 24).toByte(); this[at + 1] = (v ushr 16).toByte()
    this[at + 2] = (v ushr 8).toByte(); this[at + 3] = v.toByte()
}
