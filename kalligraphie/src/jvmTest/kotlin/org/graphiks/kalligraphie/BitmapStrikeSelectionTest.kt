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
