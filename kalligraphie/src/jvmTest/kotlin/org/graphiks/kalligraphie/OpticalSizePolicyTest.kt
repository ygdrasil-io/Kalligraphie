package org.graphiks.kalligraphie

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontAxisCoordinate
import org.graphiks.kalligraphie.api.FontGeometryParameters
import org.graphiks.kalligraphie.api.FontGlyphRequest
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderVariantKey
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.FontVariationCoordinate
import org.graphiks.kalligraphie.api.FontVariationCoordinates
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphOutlineCommand
import org.graphiks.kalligraphie.api.GlyphRepresentation
import org.graphiks.kalligraphie.api.LayoutUnit
import org.graphiks.kalligraphie.api.OpticalSizePolicy
import org.graphiks.kalligraphie.api.OutlineProfile

class OpticalSizePolicyTest {
    @Test
    fun autoOpticalSizeAppliesLayoutSizeClampedToOpszBoundsAndRespectsExplicitOverrides() {
        val bytes = syntheticOpszFont()
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance("synthetic-opsz.ttf")))
        val resolver = success(catalog.openAssetResolver())
        val req = FontAccessRequirementsSnapshot.renderable(outlineProfile())
        val face = success(catalog.resolveFace(catalog.faces.single().id, req))

        try {
            // Policy NONE (default) leaves normalized axes empty (master opsz = 256).
            val noneInst = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(12f))))
            assertEquals(emptyList(), noneInst.key.geometry.normalizedAxes)
            val masterX = firstMoveToX(noneInst, resolver, req)

            // Policy AUTO at 12 pt clamps to opsz min (17) -> normalized -1.0 -> gvar shifts contour.
            val auto12Result = assertIs<FontOperationResult.Success<org.graphiks.kalligraphie.api.FontInstance>>(
                face.instantiate(FontInstanceDescriptor(LayoutUnit(12f), opticalSizePolicy = OpticalSizePolicy.AUTO)),
            )
            // Silent clamping must not emit a spurious axis-clamped diagnostic.
            assertTrue(auto12Result.diagnostics.none { it.code == "font.variation.axis-clamped" })
            val auto12 = auto12Result.value
            assertEquals(listOf(FontAxisCoordinate("opsz", -1f)), auto12.key.geometry.normalizedAxes)
            val auto12X = firstMoveToX(auto12, resolver, req)
            assertNotEquals(masterX, auto12X)
            assertEquals(masterX + 100.0, auto12X)

            // Explicit opsz in design variation overrides AUTO.
            val explicitDesign = success(
                face.instantiate(
                    FontInstanceDescriptor(
                        layoutSize = LayoutUnit(12f),
                        variation = FontVariationCoordinates(listOf(FontVariationCoordinate("opsz", 256f))),
                        opticalSizePolicy = OpticalSizePolicy.AUTO,
                    ),
                ),
            )
            assertEquals(listOf(FontAxisCoordinate("opsz", 0f)), explicitDesign.key.geometry.normalizedAxes)
            assertEquals(masterX, firstMoveToX(explicitDesign, resolver, req))

            // Explicit opsz in normalizedAxes overrides AUTO.
            val explicitNorm = success(
                face.instantiate(
                    FontInstanceDescriptor(
                        layoutSize = LayoutUnit(12f),
                        geometry = FontGeometryParameters(normalizedAxes = listOf(FontAxisCoordinate("opsz", -0.5f))),
                        opticalSizePolicy = OpticalSizePolicy.AUTO,
                    ),
                ),
            )
            assertEquals(listOf(FontAxisCoordinate("opsz", -0.5f)), explicitNorm.key.geometry.normalizedAxes)
            assertEquals(masterX + 50.0, firstMoveToX(explicitNorm, resolver, req))

            // Combining another design axis (wght) with AUTO injects opsz alongside wght.
            val combined = success(
                face.instantiate(
                    FontInstanceDescriptor(
                        layoutSize = LayoutUnit(17f),
                        variation = FontVariationCoordinates(listOf(FontVariationCoordinate("wght", 700f))),
                        opticalSizePolicy = OpticalSizePolicy.AUTO,
                    ),
                ),
            )
            assertEquals(
                listOf(FontAxisCoordinate("opsz", -1f), FontAxisCoordinate("wght", 1f)),
                combined.key.geometry.normalizedAxes,
            )

            // Combining another normalized axis (wght) with AUTO merges auto opsz without ambiguous-request.
            val combinedNorm = success(
                face.instantiate(
                    FontInstanceDescriptor(
                        layoutSize = LayoutUnit(17f),
                        geometry = FontGeometryParameters(normalizedAxes = listOf(FontAxisCoordinate("wght", 0.5f))),
                        opticalSizePolicy = OpticalSizePolicy.AUTO,
                    ),
                ),
            )
            assertEquals(
                listOf(FontAxisCoordinate("opsz", -1f), FontAxisCoordinate("wght", 0.5f)),
                combinedNorm.key.geometry.normalizedAxes,
            )

            // AUTO key equals explicit opsz key at the same size, and detached assets preserve opsz.
            val explicit17 = success(
                face.instantiate(
                    FontInstanceDescriptor(
                        layoutSize = LayoutUnit(17f),
                        variation = FontVariationCoordinates(listOf(FontVariationCoordinate("opsz", 17f))),
                        opticalSizePolicy = OpticalSizePolicy.NONE,
                    ),
                ),
            )
            val auto17 = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(17f), opticalSizePolicy = OpticalSizePolicy.AUTO)))
            assertEquals(explicit17.key, auto17.key)
            val asset = success(auto17.acquireRenderAsset(resolver, FontRenderVariantKey.default, req))
            val detached = success(asset.detach())
            try {
                val out1 = assertIs<GlyphRepresentation.Outline>(success(detached.resolveGlyph(FontGlyphRequest(GlyphId(1))))).outline
                assertEquals(masterX + 100.0, assertIs<GlyphOutlineCommand.MoveTo>(out1.contours.first().commands.first()).x)
            } finally {
                detached.close()
                asset.close()
            }

            // AUTO clamps above maxValue (500 pt -> opsz 256 -> normalized 0.0) without axis-clamped diagnostic.
            val auto500 = assertIs<FontOperationResult.Success<org.graphiks.kalligraphie.api.FontInstance>>(
                face.instantiate(FontInstanceDescriptor(LayoutUnit(500f), opticalSizePolicy = OpticalSizePolicy.AUTO)),
            )
            assertTrue(auto500.diagnostics.none { it.code == "font.variation.axis-clamped" })
            assertEquals(listOf(FontAxisCoordinate("opsz", 0f)), auto500.value.key.geometry.normalizedAxes)

            // AUTO + ambiguous request (both variation and normalizedAxes) still fails with ambiguous-request.
            val ambiguous = assertIs<FontOperationResult.Failure>(
                face.instantiate(
                    FontInstanceDescriptor(
                        layoutSize = LayoutUnit(17f),
                        geometry = FontGeometryParameters(normalizedAxes = listOf(FontAxisCoordinate("wght", 0.5f))),
                        variation = FontVariationCoordinates(listOf(FontVariationCoordinate("wght", 500f))),
                        opticalSizePolicy = OpticalSizePolicy.AUTO,
                    ),
                ),
            )
            assertEquals("font.variation.ambiguous-request", ambiguous.error.code)
        } finally {
            resolver.close()
        }
    }

    @Test
    fun autoOpticalSizePropagatesMalformedFvarFailureAndIsNoOpOnVariableFontWithoutOpsz() {
        // Variable font with wght only (no opsz) stays at default axes under AUTO.
        val notoBytes = checkNotNull(javaClass.getResourceAsStream("/fonts/noto-sans-jp/NotoSansJP-VerticalFixture.ttf")).use { it.readBytes() }
        val notoCatalog = success(Kalligraphie.embedded(notoBytes, FontSourceProvenance("NotoSansJP")))
        val notoFace = success(notoCatalog.resolveFace(notoCatalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
        val notoInst = success(notoFace.instantiate(FontInstanceDescriptor(LayoutUnit(12f), opticalSizePolicy = OpticalSizePolicy.AUTO)))
        assertEquals(emptyList(), notoInst.key.geometry.normalizedAxes)

        // Malformed fvar table must fail under AUTO instead of silently falling back to NONE.
        val malformed = syntheticOpszFont(corruptFvar = true)
        val badCatalog = success(Kalligraphie.embedded(malformed, FontSourceProvenance("corrupt-fvar.ttf")))
        val badFace = success(badCatalog.resolveFace(badCatalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
        val badResult = assertIs<FontOperationResult.Failure>(
            badFace.instantiate(FontInstanceDescriptor(LayoutUnit(12f), opticalSizePolicy = OpticalSizePolicy.AUTO)),
        )
        assertTrue(badResult.error.code.startsWith("font.variation."), "unexpected error code: ${badResult.error.code}")
    }

    @Test
    fun autoOpticalSizeIsNoOpOnFontWithoutOpszAxis() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/fonts/liberation/LiberationSans-Regular.ttf")).use { it.readBytes() }
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance("Liberation")))
        val face = success(catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(12f), opticalSizePolicy = OpticalSizePolicy.AUTO)))
        assertEquals(emptyList(), instance.key.geometry.normalizedAxes)
    }

    @Test
    fun autoOpticalSizeMovesNewYorkOutlineAwayFromDefaultDisplayMasterWhenInstalled() {
        val newYork = File("/System/Library/Fonts/NewYork.ttf")
        if (!newYork.isFile) return
        val catalog = success(Kalligraphie.embedded(newYork.readBytes(), FontSourceProvenance("NewYork.ttf")))
        val resolver = success(catalog.openAssetResolver())
        val req = FontAccessRequirementsSnapshot.renderable(outlineProfile())
        val face = success(catalog.resolveFace(catalog.faces.single().id, req))
        try {
            val noneInst = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(12f), opticalSizePolicy = OpticalSizePolicy.NONE)))
            val autoInst = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(12f), opticalSizePolicy = OpticalSizePolicy.AUTO)))
            val glyphA = success(noneInst.resolveGlyph('A'.code)).glyphId
            val assetNone = success(noneInst.acquireRenderAsset(resolver, FontRenderVariantKey.default, req))
            val assetAuto = success(autoInst.acquireRenderAsset(resolver, FontRenderVariantKey.default, req))
            try {
                val outNone = assertIs<GlyphRepresentation.Outline>(success(assetNone.resolveGlyph(FontGlyphRequest(glyphA)))).outline
                val outAuto = assertIs<GlyphRepresentation.Outline>(success(assetAuto.resolveGlyph(FontGlyphRequest(glyphA)))).outline
                assertNotEquals(outNone.contours, outAuto.contours, "NewYork 12pt AUTO opsz outline must differ from opsz=256 master")
            } finally {
                assetNone.close()
                assetAuto.close()
            }
        } finally {
            resolver.close()
        }
    }

    private fun firstMoveToX(
        instance: org.graphiks.kalligraphie.api.FontInstance,
        resolver: org.graphiks.kalligraphie.api.FontAssetResolverHandle,
        req: FontAccessRequirementsSnapshot,
    ): Double {
        val asset = success(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, req))
        return try {
            val outline = assertIs<GlyphRepresentation.Outline>(success(asset.resolveGlyph(FontGlyphRequest(GlyphId(1))))).outline
            assertIs<GlyphOutlineCommand.MoveTo>(outline.contours.first().commands.first()).x
        } finally {
            asset.close()
        }
    }

    private fun outlineProfile(): OutlineProfile = OutlineProfile(
        maxBytes = 4_000_000,
        maxContours = 256,
        maxPoints = 16_384,
        maxCompositeDepth = 8,
        maxCompositeComponents = 256,
    )

    private fun <T> success(result: FontOperationResult<T>): T = when (result) {
        is FontOperationResult.Success -> result.value
        is FontOperationResult.Failure -> error("Unexpected failure: ${result.error}")
        is FontOperationResult.Cancelled -> error("Unexpected cancellation")
    }
}

/**
 * Minimal valid TrueType variable font with two axes:
 * - opsz: [17..256..256] (default = 256; normalized -1.0 corresponds to opsz = 17)
 * - wght: [400..400..700]
 * Glyph 1 is a 3-point triangle starting at (100, 0); gvar adds +100 to X of all 3 points at opsz = -1.0.
 */
private fun syntheticOpszFont(corruptFvar: Boolean = false): ByteArray {
    // Glyph 0 empty, Glyph 1 simple triangle: (100,0) -> (200,0) -> (150,200)
    // Simple glyph: numberOfContours=1, xMin=100, yMin=0, xMax=200, yMax=200, endPts=[2], instrLen=0,
    // flags=[0x01, 0x01, 0x01] (on-curve, 16-bit deltas), x=[100, 100, -50], y=[0, 0, 200]
    val glyph1 = ByteArray(10 + 2 + 2 + 3 + 6 + 6).also { g ->
        g.u16(0, 1); g.u16(2, 100); g.u16(4, 0); g.u16(6, 200); g.u16(8, 200)
        g.u16(10, 2) // endPtsOfContours[0] = 2
        g.u16(12, 0) // instructionLength = 0
        g[14] = 1; g[15] = 1; g[16] = 1
        g.u16(17, 100); g.u16(19, 100); g.u16(21, (-50) and 0xFFFF)
        g.u16(23, 0); g.u16(25, 0); g.u16(27, 200)
    }
    val glyfPadded = ByteArray((glyph1.size + 3) and 3.inv()).also { glyph1.copyInto(it) }
    // loca format 1 (uint32): glyph0 [0..0], glyph1 [0..glyfPadded.size]
    val loca = ByteArray(12).also { l ->
        l.u32(0, 0); l.u32(4, 0); l.u32(8, glyfPadded.size)
    }
    val head = ByteArray(54).also { h ->
        h.u16(18, 1000)
        h.u16(50, 1) // indexToLocFormat = 1 (long)
    }
    val hhea = ByteArray(36).also { h ->
        h.u16(4, 800); h.u16(6, (-200) and 0xFFFF); h.u16(34, 2)
    }
    val hmtx = ByteArray(8).also { h ->
        h.u16(0, 500); h.u16(4, 500)
    }
    val maxp = ByteArray(32).also { m ->
        m.u32(0, 0x00010000); m.u16(4, 2); m.u16(6, 16); m.u16(8, 4)
    }
    // cmap format 4 mapping 'A' (0x41) -> glyph 1
    val cmap = ByteArray(4 + 8 + 32).also { c ->
        c.u16(2, 1); c.u16(4, 3); c.u16(6, 1); c.u32(8, 12)
        val s = 12
        c.u16(s, 4); c.u16(s + 2, 32); c.u16(s + 6, 4)
        c.u16(s + 14, 0x41); c.u16(s + 16, 0xFFFF)
        c.u16(s + 20, 0x41); c.u16(s + 22, 0xFFFF)
        c.u16(s + 24, (1 - 0x41) and 0xFFFF); c.u16(s + 26, 1)
    }
    // name table: Family="OpszTest", Style="Regular"
    val fam = utf16("OpszTest"); val sty = utf16("Regular")
    val strOff = 6 + 24
    val name = ByteArray(strOff + fam.size + sty.size).also { n ->
        n.u16(2, 2); n.u16(4, strOff)
        n.u16(6, 3); n.u16(8, 1); n.u16(10, 0x0409); n.u16(12, 1); n.u16(14, fam.size); n.u16(16, 0)
        n.u16(18, 3); n.u16(20, 1); n.u16(22, 0x0409); n.u16(24, 2); n.u16(26, sty.size); n.u16(28, fam.size)
        fam.copyInto(n, strOff); sty.copyInto(n, strOff + fam.size)
    }
    // fvar: 2 axes (opsz [17..256..256], wght [400..400..700]), 0 instances
    val fvar = if (corruptFvar) {
        ByteArray(16).also { it.u16(0, 99) } // unsupported/corrupt fvar version
    } else {
        ByteArray(16 + 2 * 20).also { f ->
            f.u16(0, 1); f.u16(4, 16); f.u16(6, 2); f.u16(8, 2); f.u16(10, 20); f.u16(12, 0); f.u16(14, 12)
            // axis 0: opsz
            f.tag(16, "opsz"); f.u32(20, 17 shl 16); f.u32(24, 256 shl 16); f.u32(28, 256 shl 16); f.u16(32, 0); f.u16(34, 256)
            // axis 1: wght
            f.tag(36, "wght"); f.u32(40, 400 shl 16); f.u32(44, 400 shl 16); f.u32(48, 700 shl 16); f.u16(52, 0); f.u16(54, 257)
        }
    }
    // gvar: 2 axes, 2 glyphs. Glyph 0 empty, Glyph 1 has 1 embedded-peak tuple at (-1.0, 0.0) shifting all 7 points (3 + 4 phantoms):
    // X deltas: +100 for points 0..2, 0 for 4 phantoms; Y deltas: all 0.
    // Serialized glyph 1 variation data:
    //   tupleVariationCount = 1 (bit 15 = 0, no shared points)
    //   dataOffset = 4 (header) + 8 (tuple header: varDataSize(2) + tupleIndex(2)=0x8000 + peakTuple(4)) = 12
    //   serialized data: private points = [0x00] (all points),
    //     X deltas: [0x02, 100, 100, 100, 0x83] (3 byte deltas = 100, then 4 zero deltas),
    //     Y deltas: [0x86] (7 zero deltas).
    val varPayload = byteArrayOf(0x00, 0x02, 100, 100, 100, 0x83.toByte(), 0x86.toByte())
    val glyph1Gvar = ByteArray(12 + varPayload.size).also { b ->
        b.u16(0, 1) // 1 tuple
        b.u16(2, 12) // dataOffset
        b.u16(4, varPayload.size)
        b.u16(6, 0x8000 or 0x2000) // EMBEDDED_PEAK_TUPLE | PRIVATE_POINT_NUMBERS
        b.u16(8, (-0x4000) and 0xFFFF) // opsz peak = -1.0 in F2Dot14
        b.u16(10, 0) // wght peak = 0.0
        varPayload.copyInto(b, 12)
    }
    val gvarGlyphPadded = ByteArray((glyph1Gvar.size + 1) and 1.inv()).also { glyph1Gvar.copyInto(it) }
    // gvar header (20 bytes) + offsets (flags=1 => 3 uint32 = 12 bytes) + glyph data
    val gvarDataOffset = 20 + 12
    val gvar = ByteArray(gvarDataOffset + gvarGlyphPadded.size).also { g ->
        g.u16(0, 1); g.u16(2, 0) // version 1.0
        g.u16(4, 2) // axisCount = 2
        g.u16(6, 0) // sharedTupleCount = 0
        g.u32(8, gvarDataOffset) // sharedTuplesOffset (unused when count == 0)
        g.u16(12, 2) // glyphCount = 2
        g.u16(14, 1) // flags = 1 (32-bit offsets)
        g.u32(16, gvarDataOffset) // glyphVariationDataArrayOffset
        g.u32(20, 0); g.u32(24, 0); g.u32(28, gvarGlyphPadded.size)
        gvarGlyphPadded.copyInto(g, gvarDataOffset)
    }

    val tables = linkedMapOf(
        "cmap" to cmap, "fvar" to fvar, "glyf" to glyfPadded, "gvar" to gvar,
        "head" to head, "hhea" to hhea, "hmtx" to hmtx, "loca" to loca, "maxp" to maxp, "name" to name,
    )
    var off = 12 + tables.size * 16
    val offs = LinkedHashMap<String, Int>()
    for ((k, v) in tables) { offs[k] = off; off += (v.size + 3) and 3.inv() }
    val out = ByteArray(off)
    out.u32(0, 0x00010000); out.u16(4, tables.size)
    var cur = 12
    for ((k, v) in tables) {
        out.tag(cur, k); out.u32(cur + 8, offs.getValue(k)); out.u32(cur + 12, v.size)
        v.copyInto(out, offs.getValue(k))
        cur += 16
    }
    return out
}

private fun utf16(s: String): ByteArray = ByteArray(s.length * 2).also { b ->
    for (i in s.indices) { b[i * 2] = (s[i].code ushr 8).toByte(); b[i * 2 + 1] = s[i].code.toByte() }
}
private fun ByteArray.tag(at: Int, t: String) { for (i in 0 until 4) this[at + i] = t[i].code.toByte() }
private fun ByteArray.u16(at: Int, v: Int) { this[at] = (v ushr 8).toByte(); this[at + 1] = v.toByte() }
private fun ByteArray.u32(at: Int, v: Int) {
    this[at] = (v ushr 24).toByte(); this[at + 1] = (v ushr 16).toByte()
    this[at + 2] = (v ushr 8).toByte(); this[at + 3] = v.toByte()
}
