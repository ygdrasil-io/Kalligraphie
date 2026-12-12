package org.graphiks.kalligraphie

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.graphiks.kalligraphie.api.BitmapGlyphIR
import org.graphiks.kalligraphie.api.BitmapLimits
import org.graphiks.kalligraphie.api.BitmapPixelFormat
import org.graphiks.kalligraphie.api.BitmapProfile
import org.graphiks.kalligraphie.api.BitmapStrike
import org.graphiks.kalligraphie.api.BitmapStrikeSelection
import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontGlyphRequest
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderVariantKey
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.GlyphColorSpace
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphRepresentation
import org.graphiks.kalligraphie.api.GlyphRepresentationProfileKey
import org.graphiks.kalligraphie.api.LayoutUnit

class BitmapStrikeSelectionTest {
    @Test
    fun sbixNearestStrikeSelectsSmallestStrikeAtOrAboveRequestedAndFallsBackToLargest() {
        val bytes = resourceBytes("/fonts/skia-sbix/sbix.ttf")
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance("sbix.ttf")))
        val resolver = success(catalog.openAssetResolver())
        val face = success(catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
        val strikes = face.bitmapStrikes()
        assertEquals(
            listOf(BitmapStrike(16, 16, 32), BitmapStrike(64, 64, 32), BitmapStrike(128, 128, 32)),
            strikes,
        )

        try {
            // Exact-only at 24 ppem fails because only 16, 64, 128 exist.
            val reqExact24 = FontAccessRequirementsSnapshot.renderable(listOf(colourProfile(24, BitmapStrikeSelection.EXACT_ONLY)))
            val inst24 = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(24f))))
            assertIs<FontOperationResult.Failure>(inst24.acquireRenderAsset(resolver, FontRenderVariantKey.default, reqExact24))

            // NEAREST_FOR_SCALING at 24 ppem selects 64x64@32 (smallest strike >= 24).
            val reqNear24 = FontAccessRequirementsSnapshot.renderable(listOf(colourProfile(24, BitmapStrikeSelection.NEAREST_FOR_SCALING)))
            val reqExact64 = FontAccessRequirementsSnapshot.renderable(listOf(colourProfile(64, BitmapStrikeSelection.EXACT_ONLY)))
            val inst64 = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(64f))))
            val assetNear24 = success(inst24.acquireRenderAsset(resolver, FontRenderVariantKey.default, reqNear24))
            val assetExact64 = success(inst64.acquireRenderAsset(resolver, FontRenderVariantKey.default, reqExact64))
            try {
                val bmpNear = assertIs<GlyphRepresentation.Bitmap>(success(assetNear24.resolveGlyph(FontGlyphRequest(GlyphId(0))))).bitmap
                val bmpExact = assertIs<GlyphRepresentation.Bitmap>(success(assetExact64.resolveGlyph(FontGlyphRequest(GlyphId(0))))).bitmap
                assertEquals(BitmapStrike(64, 64, 32), bmpNear.strike)
                assertContentEquals(bmpExact.copyDecodedPixels(), bmpNear.copyDecodedPixels())
            } finally {
                assetNear24.close()
                assetExact64.close()
            }

            // NEAREST_FOR_SCALING at 512 ppem (above all strikes) falls back to largest strike (128x128@32).
            val reqNear512 = FontAccessRequirementsSnapshot.renderable(listOf(colourProfile(512, BitmapStrikeSelection.NEAREST_FOR_SCALING)))
            val inst512 = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(512f))))
            val assetNear512 = success(inst512.acquireRenderAsset(resolver, FontRenderVariantKey.default, reqNear512))
            try {
                val bmp = assertIs<GlyphRepresentation.Bitmap>(success(assetNear512.resolveGlyph(FontGlyphRequest(GlyphId(0))))).bitmap
                assertEquals(BitmapStrike(128, 128, 32), bmp.strike)
            } finally {
                assetNear512.close()
            }
        } finally {
            resolver.close()
        }
    }

    @Test
    fun cbdtNearestStrikeSelectsSmallestStrikeAtOrAboveRequestedAndFallsBackToLargest() {
        val bytes = resourceBytes("/fonts/skia-cbdt/cbdt.ttf")
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance("cbdt.ttf")))
        val resolver = success(catalog.openAssetResolver())
        val face = success(catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
        assertEquals(
            listOf(BitmapStrike(16, 16, 32), BitmapStrike(64, 64, 32), BitmapStrike(128, 128, 32)),
            face.bitmapStrikes(),
        )

        val exactKey = GlyphRepresentationProfileKey.bitmap(colourProfile(24, BitmapStrikeSelection.EXACT_ONLY))
        val nearKey = GlyphRepresentationProfileKey.bitmap(colourProfile(24, BitmapStrikeSelection.NEAREST_FOR_SCALING))
        assertNotEquals(exactKey, nearKey)

        try {
            val reqNear24 = FontAccessRequirementsSnapshot.renderable(listOf(colourProfile(24, BitmapStrikeSelection.NEAREST_FOR_SCALING)))
            val inst24 = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(24f))))
            val asset24 = success(inst24.acquireRenderAsset(resolver, FontRenderVariantKey.default, reqNear24))
            try {
                val bmp = assertIs<GlyphRepresentation.Bitmap>(success(asset24.resolveGlyph(FontGlyphRequest(GlyphId(0))))).bitmap
                assertEquals(BitmapStrike(64, 64, 32), bmp.strike)
            } finally {
                asset24.close()
            }

            val reqNear200 = FontAccessRequirementsSnapshot.renderable(listOf(colourProfile(200, BitmapStrikeSelection.NEAREST_FOR_SCALING)))
            val inst200 = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(200f))))
            val asset200 = success(inst200.acquireRenderAsset(resolver, FontRenderVariantKey.default, reqNear200))
            try {
                val bmp = assertIs<GlyphRepresentation.Bitmap>(success(asset200.resolveGlyph(FontGlyphRequest(GlyphId(0))))).bitmap
                assertEquals(BitmapStrike(128, 128, 32), bmp.strike)
            } finally {
                asset200.close()
            }
        } finally {
            resolver.close()
        }
    }

    @Test
    fun staticOutlineFontReturnsEmptyBitmapStrikes() {
        val bytes = resourceBytes("/fonts/liberation/LiberationSans-Regular.ttf")
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance("Liberation")))
        val face = success(catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
        assertTrue(face.bitmapStrikes().isEmpty())
    }

    @Test
    fun decodesSyntheticEmbeddedFormat2AndCbdt8BitWhenEbdtIsInvalidOrCoexisting() {
        // Synthetic embedded SFNT carrying a broken EBLC/EBDT (v1.0) alongside a valid 8-bit CBLC/CBDT format 6.
        // Capabilities must route cleanly to CBLC/CBDT alpha and bitmapStrikes() must list only the valid 8-bit strike.
        val fontBytes = syntheticAlphaBitmapFont(
            includeBrokenEbdt = true,
            includeValidCbdt8Bit = true,
        )
        val catalog = success(Kalligraphie.embedded(fontBytes, FontSourceProvenance("broken-ebdt-valid-cbdt8.ttf")))
        assertTrue(catalog.faces.single().capabilities.bitmap)
        val req = FontAccessRequirementsSnapshot.renderable(listOf(alphaProfile(16, 8)))
        val resolver = success(catalog.openAssetResolver())
        val face = success(catalog.resolveFace(catalog.faces.single().id, req))
        assertEquals(listOf(BitmapStrike(16, 16, 8)), face.bitmapStrikes())
        try {
            val inst = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(16f))))
            val asset = success(inst.acquireRenderAsset(resolver, FontRenderVariantKey.default, req))
            try {
                val bmp = assertIs<GlyphRepresentation.Bitmap>(success(asset.resolveGlyph(FontGlyphRequest(GlyphId(1))))).bitmap
                assertEquals(BitmapStrike(16, 16, 8), bmp.strike)
                assertEquals(BitmapPixelFormat.ALPHA_8, bmp.pixelFormat)
                assertContentEquals(byteArrayOf(0, 128.toByte(), 255.toByte(), 64), bmp.copyDecodedPixels())
            } finally {
                asset.close()
            }
        } finally {
            resolver.close()
        }

        // Orphan EBLC without EBDT must not advertise strikes in bitmapStrikes().
        val orphanEblc = syntheticAlphaBitmapFont(includeOrphanEblcOnly = true)
        val orphanCat = success(Kalligraphie.embedded(orphanEblc, FontSourceProvenance("orphan-eblc.ttf")))
        val orphanFace = success(orphanCat.resolveFace(orphanCat.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
        assertTrue(orphanFace.bitmapStrikes().isEmpty())
    }

    private fun syntheticAlphaBitmapFont(
        includeBrokenEbdt: Boolean = false,
        includeValidCbdt8Bit: Boolean = false,
        includeOrphanEblcOnly: Boolean = false,
    ): ByteArray {
        val head = ByteArray(54).also { b -> b[18] = 3; b[19] = 0xE8.toByte() } // upem=1000
        val maxp = ByteArray(32).also { b -> b[1] = 1; b[5] = 4 } // numGlyphs=4
        val fam = byteArrayOf(0, 'B'.code.toByte())
        val sty = byteArrayOf(0, 'R'.code.toByte())
        val name = ByteArray(34).also { b ->
            b[3] = 2; b[5] = 30
            b[7] = 3; b[9] = 1; b[10] = 4; b[11] = 9; b[13] = 1; b[15] = 2; b[17] = 0
            b[19] = 3; b[21] = 1; b[22] = 4; b[23] = 9; b[25] = 2; b[27] = 2; b[29] = 2
            fam.copyInto(b, 30); sty.copyInto(b, 32)
        }
        val tables = linkedMapOf<String, ByteArray>(
            "head" to head,
            "maxp" to maxp,
            "name" to name,
            "cmap" to byteArrayOf(0, 0, 0, 0),
            "hhea" to byteArrayOf(0, 0, 0, 0),
            "hmtx" to byteArrayOf(0, 0, 0, 0),
        )
        if (includeBrokenEbdt) {
            // Unsupported version 1.0 EBLC/EBDT
            tables["EBLC"] = byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0)
            tables["EBDT"] = byteArrayOf(0, 1, 0, 0)
        }
        if (includeOrphanEblcOnly) {
            val eblc = ByteArray(8 + 48).also { t ->
                t[1] = 2; t[7] = 1 // v2.0, 1 strike
                t[8 + 44] = 16; t[8 + 45] = 16; t[8 + 46] = 1; t[8 + 47] = 1
            }
            tables["EBLC"] = eblc
        }
        if (includeValidCbdt8Bit) {
            // Valid 8-bit CBLC/CBDT v3.0 format 6 (2x2 glyph 1)
            val payload = byteArrayOf(2, 2, 0, 2, 4, 0, 0, 5, 0, 128.toByte(), 255.toByte(), 64)
            val cbdt = ByteArray(4 + payload.size).also { b -> b[1] = 3; payload.copyInto(b, 4) }
            val subtable = ByteArray(16).also { s ->
                s[1] = 1; s[3] = 6; s[7] = 4 // idx1, img6, dataOff=4
                s[15] = payload.size.toByte()
            }
            val arrayEntry = byteArrayOf(0, 1, 0, 1, 0, 0, 0, 8)
            val idxSize = arrayEntry.size + subtable.size
            val idxOff = 8 + 48
            val cblc = ByteArray(idxOff + idxSize).also { t ->
                t[1] = 3; t[7] = 1 // v3.0, 1 strike
                t[8 + 3] = idxOff.toByte(); t[8 + 7] = idxSize.toByte(); t[8 + 11] = 1
                t[8 + 41] = 1; t[8 + 43] = 1
                t[8 + 44] = 16; t[8 + 45] = 16; t[8 + 46] = 8; t[8 + 47] = 1
                arrayEntry.copyInto(t, idxOff)
                subtable.copyInto(t, idxOff + arrayEntry.size)
            }
            tables["CBLC"] = cblc
            tables["CBDT"] = cbdt
        }
        var off = 12 + tables.size * 16
        val offs = LinkedHashMap<String, Int>()
        for ((k, v) in tables) { offs[k] = off; off += (v.size + 3) and 3.inv() }
        val out = ByteArray(off)
        out[1] = 1; out[5] = tables.size.toByte()
        var cur = 12
        for ((k, v) in tables) {
            for (i in 0 until 4) out[cur + i] = k[i].code.toByte()
            val o = offs.getValue(k); val l = v.size
            out[cur + 8] = (o ushr 24).toByte(); out[cur + 9] = (o ushr 16).toByte(); out[cur + 10] = (o ushr 8).toByte(); out[cur + 11] = o.toByte()
            out[cur + 12] = (l ushr 24).toByte(); out[cur + 13] = (l ushr 16).toByte(); out[cur + 14] = (l ushr 8).toByte(); out[cur + 15] = l.toByte()
            v.copyInto(out, o)
            cur += 16
        }
        return out
    }

    private fun alphaProfile(ppem: Int, bitDepth: Int): BitmapProfile = BitmapProfile(
        strike = BitmapStrike(ppem, ppem, bitDepth),
        acceptedPixelFormats = listOf(BitmapPixelFormat.ALPHA_8),
        acceptedColorSpaces = listOf(GlyphColorSpace.SRGB),
        limits = BitmapLimits(
            maxStrikes = 16, maxIndexSubtables = 32, maxRecordCount = 1024,
            maxIndexTableBytes = 1_000_000, maxSourceTableBytes = 8_000_000,
            maxWidth = 256, maxHeight = 256, maxPixels = 65_536,
            maxCompressedBytes = 2_000_000, maxTotalCompressedBytes = 8_000_000,
            maxDecodedBytes = 1_048_576, maxTotalDecodedBytes = 16_777_216,
        ),
        schemaVersion = 2,
    )

    private fun colourProfile(ppem: Int, selection: BitmapStrikeSelection): BitmapProfile = BitmapProfile(
        strike = BitmapStrike(ppem, ppem, 32),
        acceptedPixelFormats = listOf(BitmapPixelFormat.RGBA_8888),
        acceptedColorSpaces = listOf(GlyphColorSpace.SRGB),
        limits = BitmapLimits(
            maxStrikes = 16,
            maxIndexSubtables = 32,
            maxRecordCount = 1024,
            maxIndexTableBytes = 1_000_000,
            maxSourceTableBytes = 8_000_000,
            maxWidth = 512,
            maxHeight = 512,
            maxPixels = 262_144,
            maxCompressedBytes = 2_000_000,
            maxTotalCompressedBytes = 8_000_000,
            maxDecodedBytes = 1_048_576,
            maxTotalDecodedBytes = 16_777_216,
        ),
        schemaVersion = 2,
        strikeSelection = selection,
    )

    private fun resourceBytes(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing test fixture $path" }.use { it.readBytes() }

    private fun <T> success(result: FontOperationResult<T>): T = when (result) {
        is FontOperationResult.Success -> result.value
        is FontOperationResult.Failure -> error("Unexpected failure: ${result.error}")
        is FontOperationResult.Cancelled -> error("Unexpected cancellation")
    }
}
