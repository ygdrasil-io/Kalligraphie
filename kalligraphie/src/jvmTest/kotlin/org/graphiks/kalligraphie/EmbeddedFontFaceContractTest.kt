package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontCatalogSnapshot
import org.graphiks.kalligraphie.api.FontFace
import org.graphiks.kalligraphie.api.FontFaceRecord
import org.graphiks.kalligraphie.api.FontInstance
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceId
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphMetrics
import org.graphiks.kalligraphie.api.GlyphResolution
import org.graphiks.kalligraphie.api.LayoutUnit
import org.graphiks.kalligraphie.api.OpenTypeFontData
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class EmbeddedFontFaceContractTest {
    @Test
    fun capturedFacesCannotBeMutatedByACatalogCaller() {
        val liberation = FontSource(
            sourceBytes = fixtureBytes("/fonts/liberation/LiberationSans-Regular.ttf"),
            provenance = FontSourceProvenance(declaredName = "Liberation Sans Regular"),
        )
        val bungee = FontSource(
            sourceBytes = fixtureBytes("/fonts/bungee-color/BungeeColor-Regular.ttf"),
            provenance = FontSourceProvenance(declaredName = "Bungee Color Regular"),
        )
        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(listOf(liberation, bungee)),
        ).value

        @Suppress("UNCHECKED_CAST")
        val attemptedMutation = catalog.faces as MutableList<FontFaceRecord>

        assertFailsWith<UnsupportedOperationException> { attemptedMutation.removeAt(0) }
        assertEquals(listOf(liberation.id, bungee.id), catalog.faces.map { it.id.source })
    }

    @Test
    fun loadsEveryEmbeddedFaceFromAMultiSourceCatalogThroughThePublishedFacade() {
        val liberation = FontSource(
            sourceBytes = fixtureBytes("/fonts/liberation/LiberationSans-Regular.ttf"),
            provenance = FontSourceProvenance(declaredName = "Liberation Sans Regular"),
        )
        val bungee = FontSource(
            sourceBytes = fixtureBytes("/fonts/bungee-color/BungeeColor-Regular.ttf"),
            provenance = FontSourceProvenance(declaredName = "Bungee Color Regular"),
        )

        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(listOf(liberation, bungee)),
        ).value

        assertEquals(listOf(liberation.id, bungee.id), catalog.faces.map { it.id.source })
        assertEquals(2, catalog.faces.size)
    }

    @Test
    fun opensTheLiberationSansTrueTypeFaceThroughThePublishedFacade() {
        val result = Kalligraphie.embedded(
            sourceBytes = fixtureBytes(),
            provenance = FontSourceProvenance(declaredName = "Liberation Sans Regular"),
        )
        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(result).value
        val face = assertIs<FontOperationResult.Success<FontFace>>(
            catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()),
        ).value

        assertEquals("Liberation Sans", face.metadata.familyName)
        assertEquals("Regular", face.metadata.styleName)
        assertEquals(2048, face.metadata.unitsPerEm)
        assertEquals(2620, face.metadata.glyphCount)
        assertEquals(0, face.id.faceIndex)
        val sourceId = assertIs<FontSourceId.Portable>(face.id.source)
        assertEquals(64, sourceId.contentDigest.value.length)
    }

    @Test
    fun copyOpenTypeDataRemainsIsolatedFromCatalogAndCallerMutations() {
        val original = fixtureBytes()
        val callerBuffer = original.copyOf()
        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(callerBuffer, FontSourceProvenance("Liberation Sans Regular")),
        ).value
        callerBuffer.fill(0)

        val face = assertIs<FontOperationResult.Success<FontFace>>(
            catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()),
        ).value
        val instance = assertIs<FontOperationResult.Success<FontInstance>>(
            face.instantiate(FontInstanceDescriptor(LayoutUnit(16f))),
        ).value

        val firstCopy = assertIs<FontOperationResult.Success<OpenTypeFontData>>(instance.copyOpenTypeData()).value.copyBytes()
        firstCopy.fill(0)
        val secondCopy = assertIs<FontOperationResult.Success<OpenTypeFontData>>(instance.copyOpenTypeData()).value.copyBytes()

        assertContentEquals(original, secondCopy)
        val glyph = assertIs<FontOperationResult.Success<GlyphResolution>>(instance.resolveGlyph(0x41)).value.glyphId
        assertEquals(GlyphId(36), glyph)
        val metrics = assertIs<FontOperationResult.Success<GlyphMetrics>>(instance.metrics(glyph)).value
        assertEquals(1366, metrics.advanceWidthDesignUnits)
    }

    @Test
    fun resolvesBatchCodePointsIdenticallyToSingleResolveGlyph() {
        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(fixtureBytes(), FontSourceProvenance("Liberation Sans Regular")),
        ).value
        val face = assertIs<FontOperationResult.Success<FontFace>>(
            catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()),
        ).value
        val instance = assertIs<FontOperationResult.Success<FontInstance>>(
            face.instantiate(FontInstanceDescriptor(LayoutUnit(16f))),
        ).value

        val empty = assertIs<FontOperationResult.Success<IntArray>>(instance.resolveGlyphs(intArrayOf())).value
        assertEquals(0, empty.size)

        val codePoints = intArrayOf(0x41, 0x65, 0x00E9, 0xE001, 0x1F600, 0x30)
        val batch = assertIs<FontOperationResult.Success<IntArray>>(instance.resolveGlyphs(codePoints)).value
        val expected = IntArray(codePoints.size) { idx ->
            assertIs<FontOperationResult.Success<GlyphResolution>>(instance.resolveGlyph(codePoints[idx])).value.glyphId.value
        }
        assertContentEquals(expected, batch)
    }

    @Test
    fun rejectsInvalidUnicodeScalarsInBatchResolveGlyphs() {
        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(fixtureBytes(), FontSourceProvenance("Liberation Sans Regular")),
        ).value
        val face = assertIs<FontOperationResult.Success<FontFace>>(
            catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()),
        ).value
        val instance = assertIs<FontOperationResult.Success<FontInstance>>(
            face.instantiate(FontInstanceDescriptor(LayoutUnit(16f))),
        ).value

        assertIs<FontOperationResult.Failure>(instance.resolveGlyphs(intArrayOf(0x41, 0xD800, 0x42)))
        assertIs<FontOperationResult.Failure>(instance.resolveGlyphs(intArrayOf(0xDFFF)))
        assertIs<FontOperationResult.Failure>(instance.resolveGlyphs(intArrayOf(-1)))
        assertIs<FontOperationResult.Failure>(instance.resolveGlyphs(intArrayOf(0x110000)))
    }

    @Test
    fun kerningAdjustmentReadsAuditedKernPairsAndRejectsOutOfRangeGlyphs() {
        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(fixtureBytes(), FontSourceProvenance("Liberation Sans Regular")),
        ).value
        val face = assertIs<FontOperationResult.Success<FontFace>>(
            catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()),
        ).value

        // LiberationSans-Regular.ttf kern table (v0, 908 pairs) kerns ('A' gid 36, 'V' gid 57) by -152 units.
        val avKern = assertIs<FontOperationResult.Success<Int>>(
            face.kerningAdjustment(GlyphId(36), GlyphId(57)),
        ).value
        assertEquals(-152, avKern)

        // Unkerned pair ('A', 'A') returns 0.
        val aaKern = assertIs<FontOperationResult.Success<Int>>(
            face.kerningAdjustment(GlyphId(36), GlyphId(36)),
        ).value
        assertEquals(0, aaKern)

        val oobLeft = assertIs<FontOperationResult.Failure>(
            face.kerningAdjustment(GlyphId(face.metadata.glyphCount), GlyphId(0)),
        )
        assertIs<org.graphiks.kalligraphie.api.FontError.GlyphOutOfRange>(oobLeft.error)

        val oobRight = assertIs<FontOperationResult.Failure>(
            face.kerningAdjustment(GlyphId(0), GlyphId(face.metadata.glyphCount)),
        )
        assertIs<org.graphiks.kalligraphie.api.FontError.GlyphOutOfRange>(oobRight.error)
    }

    private fun fixtureBytes(path: String = "/fonts/liberation/LiberationSans-Regular.ttf"): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) {
            "fixture font resource $path is missing"
        }.use { it.readBytes() }
}
