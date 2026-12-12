@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.core

import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontAssetResolverHandle
import org.graphiks.kalligraphie.api.FontCatalogGeneration
import org.graphiks.kalligraphie.api.FontCatalogSnapshot
import org.graphiks.kalligraphie.api.FontDiagnostic
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontDiagnosticSeverity
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontFace
import org.graphiks.kalligraphie.api.FontFaceCapabilities
import org.graphiks.kalligraphie.api.FontFaceId
import org.graphiks.kalligraphie.api.FontFaceRecord
import org.graphiks.kalligraphie.api.FontMaterializationCachePolicy
import org.graphiks.kalligraphie.api.FontCacheScope
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.KalligraphieInternalApi
import org.graphiks.kalligraphie.api.FontProviderId
import org.graphiks.kalligraphie.api.FontRenderAssetHandle
import org.graphiks.kalligraphie.api.FontRenderAssetKey
import org.graphiks.kalligraphie.api.FontRenderVariantKey
import org.graphiks.kalligraphie.api.FontRenderVariantSnapshot
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontInstanceKey
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceId
import org.graphiks.kalligraphie.api.FontOperationResult.Success
import org.graphiks.kalligraphie.api.BitmapGlyphIR
import org.graphiks.kalligraphie.api.BitmapProfile
import org.graphiks.kalligraphie.api.GlyphOutlineCommand
import org.graphiks.kalligraphie.api.GlyphOutlineIR
import org.graphiks.kalligraphie.api.GlyphPaintIR
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphRepresentation
import org.graphiks.kalligraphie.api.GlyphRepresentationKey
import org.graphiks.kalligraphie.api.GlyphRepresentationProfile
import org.graphiks.kalligraphie.api.PlatformHandleProfile
import org.graphiks.kalligraphie.api.OutlineProfile
import org.graphiks.kalligraphie.api.PaintGraphProfile
import org.graphiks.kalligraphie.api.immutableListSnapshot
import org.graphiks.kalligraphie.api.sortedDiagnostics
import org.graphiks.kalligraphie.api.toDiagnostic
import org.graphiks.kalligraphie.font.scaler.PreparedTrueTypeFont
import org.graphiks.kalligraphie.font.scaler.cff.supportsCffOutlineRoute
import org.graphiks.kalligraphie.font.sfnt.FontFlavor
import org.graphiks.kalligraphie.font.sfnt.ColrV1Reader
import org.graphiks.kalligraphie.font.sfnt.ColrCpalReader
import org.graphiks.kalligraphie.font.sfnt.CbdtCblcReader
import org.graphiks.kalligraphie.font.sfnt.EbdtFormatOneReader
import org.graphiks.kalligraphie.font.sfnt.ParsedTrueTypeFont
import org.graphiks.kalligraphie.font.sfnt.SbixReader
import org.graphiks.kalligraphie.font.sfnt.SfntReader
import org.graphiks.kalligraphie.font.sfnt.SvgOpenTypeReader
import org.graphiks.kalligraphie.font.sfnt.TrueTypeCollectionReader
import org.graphiks.kalligraphie.font.sfnt.checkedRangeEnd
import org.graphiks.kalligraphie.font.sfnt.container.DecodedFont
import org.graphiks.kalligraphie.font.sfnt.container.FontContainerDecoder
import org.graphiks.kalligraphie.font.sfnt.container.WoffDecodeLimits
import org.graphiks.kalligraphie.font.sfnt.slice
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Catalog implementation for immutable embedded TrueType sources.
 *
 * The catalog keeps the parsed snapshot and an explicit shared resource
 * owner. Faces and instances are immutable views of that owner; they do not
 * own an asset lease or expose its byte buffers. Resolver and render-asset
 * handles acquire independent leases, and a detached asset never stores a
 * reference to this catalog.
 *
 * @param generation stable identifier for this immutable catalog generation.
 * @param entries captured source bytes, provenance, and parsed metadata for every face.
 * @param cachePolicy simultaneous per-face and aggregate per-catalog retention bounds for
 * complete portable representations; this does not bound sources or caller-owned assets.
 * @param cacheScope optional shared retention owner; a closed scope keeps captures usable uncached.
 */
@KalligraphieInternalApi
public class EmbeddedFontCatalog(
    override val generation: FontCatalogGeneration,
    entries: List<EmbeddedFontCatalogEntry>,
    cachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy.disabled,
    cacheScope: FontCacheScope? = null,
) : FontCatalogSnapshot {
    private val resources: Map<FontFaceId, PreparedFontResource>
    private val parsedFonts: Map<FontFaceId, ParsedTrueTypeFont>
    private val outlineRouteSupportedFaces: Set<FontFaceId>
    private val paintGraphSupportedFaces: Set<FontFaceId>
    private val colrV1SupportedFaces: Set<FontFaceId>
    private val svgRouteSupportedFaces: Set<FontFaceId>
    private val bitmapRouteSupportedFaces: Set<FontFaceId>
    private val cbdtAlphaRouteSupportedFaces: Set<FontFaceId>
    private val cbdtCblcRouteSupportedFaces: Set<FontFaceId>
    private val sbixRouteSupportedFaces: Set<FontFaceId>
    private val resolvedFaces: Map<FontFaceId, TrueTypeFace>

    /** Stable records for every captured embedded face, in supplied order. */
    override val faces: List<FontFaceRecord>

    init {
        require(entries.isNotEmpty()) { "An embedded font catalog must contain at least one face." }
        val capturedEntries = entries.toList()
        val ids = capturedEntries.map { entry ->
            require(entry.source.id !is FontSourceId.Opaque) {
                "The embedded OpenType provider requires a portable source identity."
            }
            FontFaceId(entry.source.id, entry.faceIndex)
        }
        require(ids.distinct().size == ids.size) {
            "An embedded font catalog must not contain the same face twice."
        }
        val representations = FontMaterializationCache(cachePolicy, cacheScope)
        val preparedFaces = capturedEntries.groupBy { it.source.id }.values.flatMap { siblings ->
            siblings.zip(PreparedTrueTypeFont.prepareFaces(siblings.first().source, siblings.map { it.parsedFont }))
        }.associate { (entry, prepared) -> FontFaceId(entry.source.id, entry.faceIndex) to prepared }
        resources = ids.zip(capturedEntries).associate { (id, entry) ->
            id to PreparedFontResource(
                preparedFont = preparedFaces.getValue(id),
                sourceByteSize = entry.source.sizeInBytes,
                faceId = id,
                representations = representations,
            )
        }
        parsedFonts = ids.zip(capturedEntries).associate { (id, entry) -> id to entry.parsedFont }
        outlineRouteSupportedFaces = ids.filter { id ->
            supportsGlyfOutlineRoute(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        paintGraphSupportedFaces = ids.filter { id ->
            supportsColrCpalV0(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        colrV1SupportedFaces = ids.filter { id ->
            supportsColrV1(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        svgRouteSupportedFaces = ids.filter { id ->
            supportsSvgOpenTypeRoute(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        bitmapRouteSupportedFaces = ids.filter { id ->
            supportsEbdtFormatOneRoute(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        cbdtAlphaRouteSupportedFaces = ids.filter { id ->
            supportsCbdtAlphaRoute(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        cbdtCblcRouteSupportedFaces = ids.filter { id ->
            supportsCbdtCblcRoute(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        sbixRouteSupportedFaces = ids.filter { id ->
            supportsSbixRoute(resources.getValue(id), parsedFonts.getValue(id))
        }.toSet()
        resolvedFaces = ids.associateWith { id ->
            TrueTypeFace(
                faceId = id,
                generation = generation,
                parsedFont = parsedFonts.getValue(id),
                resource = resources.getValue(id),
                outlineRouteSupported = id in outlineRouteSupportedFaces,
                paintGraphSupported = id in paintGraphSupportedFaces,
                colrV1Supported = id in colrV1SupportedFaces,
                svgRouteSupported = id in svgRouteSupportedFaces,
                bitmapRouteSupported = id in bitmapRouteSupportedFaces,
                cbdtAlphaRouteSupported = id in cbdtAlphaRouteSupportedFaces,
                cbdtCblcRouteSupported = id in cbdtCblcRouteSupportedFaces,
                sbixRouteSupported = id in sbixRouteSupportedFaces,
            )
        }
        faces = ids.map { id ->
            FontFaceRecord(
                id = id,
                metadata = parsedFonts.getValue(id).metadata,
                capabilities = FontFaceCapabilities(
                    characterMapping = true,
                    shaping = true,
                    outline = id in outlineRouteSupportedFaces,
                    paintGraph = id in paintGraphSupportedFaces || id in colrV1SupportedFaces || id in svgRouteSupportedFaces,
                    bitmap = id in bitmapRouteSupportedFaces ||
                        id in cbdtAlphaRouteSupportedFaces ||
                        id in cbdtCblcRouteSupportedFaces ||
                        id in sbixRouteSupportedFaces,
                ),
            )
        }.immutableListSnapshot()
    }

    /** Creates a one-face embedded catalogue with a deterministic content-derived generation. */
    public constructor(
        source: FontSource,
        parsedFont: ParsedTrueTypeFont,
    ) : this(
        generation = FontCatalogGeneration(
            provider = FontProviderId("embedded-opentype"),
            value = "embedded-${(source.id as FontSourceId.Portable).contentDigest.value}",
        ),
        entries = listOf(EmbeddedFontCatalogEntry(source, parsedFont)),
    )

    /** Opens a resolver backed by the embedded source. */
    override fun openAssetResolver(): FontOperationResult<FontAssetResolverHandle> =
        FontOperationResult.Success(EmbeddedFontAssetResolver(generation, resources, parsedFonts))

    /** Resolves a face when the requested access profile is supported. */
    override fun resolveFace(
        faceId: FontFaceId,
        requirements: FontAccessRequirementsSnapshot,
    ): FontOperationResult<FontFace> {
        if (faceId !in faces.map(FontFaceRecord::id)) {
            return failure(
                FontError.InvalidFontData(
                    message = "The requested face does not belong to this embedded catalog generation.",
                    location = FontDiagnosticLocation.Source,
                ),
            )
        }
        if (!requirements.isSupportedForEmbeddedTrueType(faceId)) {
            return failure(
                FontError.UnsupportedRepresentationProfile(
                    message = "Unsupported font access requirements for this embedded TrueType catalog.",
                    location = FontDiagnosticLocation.Source,
                ),
                diagnostics = listOf(
                    FontDiagnostic(
                        code = "font.unsupported-representation-profile",
                        severity = FontDiagnosticSeverity.ERROR,
                        location = FontDiagnosticLocation.Source,
                        message = "Only LAYOUT_ONLY, schemaVersion=1 outlines, paint-graph schemaVersion=1 for COLR/CPAL version 0 or SVG-in-OpenType, paint-graph schemaVersion=2 or 3 for COLR version 1 or SVG-in-OpenType, and bitmap schemaVersion=2 EBLC/EBDT format 1, CBLC/CBDT formats 17 and 18, or sbix 'png ' profiles are supported.",
                    ),
                ),
            )
        }
        return FontOperationResult.Success(resolvedFaces.getValue(faceId))
    }

    private fun FontAccessRequirementsSnapshot.isSupportedForEmbeddedTrueType(faceId: FontFaceId): Boolean =
        when (mode) {
            FontAccessRequirementsSnapshot.Mode.LAYOUT_ONLY -> true
            FontAccessRequirementsSnapshot.Mode.RENDERABLE -> acceptedProfiles.any { profile ->
                profile.isSupportedForEmbeddedTrueType(faceId)
            }
        }

    private fun org.graphiks.kalligraphie.api.GlyphRepresentationProfile.isSupportedForEmbeddedTrueType(faceId: FontFaceId): Boolean =
        when (this) {
            is org.graphiks.kalligraphie.api.OutlineProfile ->
                schemaVersion == 1 && faceId in outlineRouteSupportedFaces
            is org.graphiks.kalligraphie.api.PaintGraphProfile ->
                (schemaVersion == 1 && (faceId in paintGraphSupportedFaces || faceId in svgRouteSupportedFaces)) ||
                    (schemaVersion in 2..3 && (faceId in colrV1SupportedFaces || faceId in svgRouteSupportedFaces))
            is org.graphiks.kalligraphie.api.BitmapProfile ->
                schemaVersion == 2 && when (strike.bitDepth) {
                    1, 2, 4, 8 -> faceId in bitmapRouteSupportedFaces || faceId in cbdtAlphaRouteSupportedFaces
                    32 -> faceId in cbdtCblcRouteSupportedFaces || faceId in sbixRouteSupportedFaces
                    else -> false
                }
            else -> false
        }

    private fun failure(error: FontError, diagnostics: List<FontDiagnostic> = listOf(error.toDiagnostic())): FontOperationResult.Failure =
        FontOperationResult.Failure(error, diagnostics.sortedDiagnostics())
}

private fun supportsGlyfOutlineRoute(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Boolean = resource.preparedFont.withInternalSourceBytes { sourceBytes ->
    if (parsedFont.flavor != FontFlavor.TRUETYPE) {
        return@withInternalSourceBytes supportsCffOutlineRoute(sourceBytes, parsedFont)
    }
    val glyfRecord = parsedFont.tableRecords["glyf"] ?: return@withInternalSourceBytes false
    val locaRecord = parsedFont.tableRecords["loca"] ?: return@withInternalSourceBytes false
    if (checkedRangeEnd(glyfRecord.offset, glyfRecord.length, sourceBytes.size) == null) return@withInternalSourceBytes false
    if (checkedRangeEnd(locaRecord.offset, locaRecord.length, sourceBytes.size) == null) return@withInternalSourceBytes false
    val entrySize = when (parsedFont.indexToLocFormat) {
        0 -> 2
        1 -> 4
        else -> return@withInternalSourceBytes false
    }
    val expectedLocaBytes = (parsedFont.metadata.glyphCount.toLong() + 1L) * entrySize.toLong()
    expectedLocaBytes <= Int.MAX_VALUE.toLong() && locaRecord.length == expectedLocaBytes
}

private fun supportsColrV1(resource: PreparedFontResource, parsedFont: ParsedTrueTypeFont): Boolean {
    val colrRecord = parsedFont.tableRecords["COLR"] ?: return false
    val cpalRecord = parsedFont.tableRecords["CPAL"] ?: return false
    return resource.preparedFont.withInternalSourceBytes { source ->
        val colr = slice(source, colrRecord) ?: return@withInternalSourceBytes false
        val cpal = slice(source, cpalRecord) ?: return@withInternalSourceBytes false
        ColrV1Reader.hasStructurallyValidTables(colr, cpal, parsedFont.metadata.glyphCount)
    }
}

private fun supportsColrCpalV0(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Boolean {
    val colrRecord = parsedFont.tableRecords["COLR"] ?: return false
    val cpalRecord = parsedFont.tableRecords["CPAL"] ?: return false
    return resource.preparedFont.withInternalSourceBytes { sourceBytes ->
        val colr = slice(sourceBytes, colrRecord) ?: return@withInternalSourceBytes false
        val cpal = slice(sourceBytes, cpalRecord) ?: return@withInternalSourceBytes false
        ColrCpalReader.hasStructurallyValidVersionZeroTables(
            colrTable = colr,
            cpalTable = cpal,
            glyphCount = parsedFont.metadata.glyphCount,
        )
    }
}

private fun supportsSvgOpenTypeRoute(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Boolean {
    val svgRecord = parsedFont.tableRecords["SVG "] ?: return false
    return resource.preparedFont.withInternalSourceBytes { sourceBytes ->
        val svg = slice(sourceBytes, svgRecord) ?: return@withInternalSourceBytes false
        SvgOpenTypeReader.hasStructurallyValidVersionZeroTable(svg, parsedFont.metadata.glyphCount)
    }
}

private fun supportsEbdtFormatOneRoute(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Boolean {
    val eblcRecord = parsedFont.tableRecords["EBLC"] ?: return false
    val ebdtRecord = parsedFont.tableRecords["EBDT"] ?: return false
    return resource.preparedFont.withInternalSourceBytes { sourceBytes ->
        val eblc = slice(sourceBytes, eblcRecord) ?: return@withInternalSourceBytes false
        val ebdt = slice(sourceBytes, ebdtRecord) ?: return@withInternalSourceBytes false
        EbdtFormatOneReader.hasStructurallyValidFormatOneTables(eblc, ebdt, parsedFont.metadata.glyphCount)
    }
}

private fun supportsCbdtAlphaRoute(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Boolean {
    val cblcRecord = parsedFont.tableRecords["CBLC"] ?: return false
    val cbdtRecord = parsedFont.tableRecords["CBDT"] ?: return false
    return resource.preparedFont.withInternalSourceBytes { sourceBytes ->
        val cblc = slice(sourceBytes, cblcRecord) ?: return@withInternalSourceBytes false
        val cbdt = slice(sourceBytes, cbdtRecord) ?: return@withInternalSourceBytes false
        EbdtFormatOneReader.hasStructurallyValidAlphaTables(cblc, cbdt, parsedFont.metadata.glyphCount)
    }
}

private fun supportsCbdtCblcRoute(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Boolean {
    val cblcRecord = parsedFont.tableRecords["CBLC"] ?: return false
    val cbdtRecord = parsedFont.tableRecords["CBDT"] ?: return false
    return resource.preparedFont.withInternalSourceBytes { sourceBytes ->
        val cblc = slice(sourceBytes, cblcRecord) ?: return@withInternalSourceBytes false
        val cbdt = slice(sourceBytes, cbdtRecord) ?: return@withInternalSourceBytes false
        CbdtCblcReader.hasStructurallyValidTables(cblc, cbdt, parsedFont.metadata.glyphCount)
    }
}

private fun supportsSbixRoute(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Boolean {
    val sbixRecord = parsedFont.tableRecords["sbix"] ?: return false
    val sbix = resource.preparedFont.withInternalSourceBytes { slice(it, sbixRecord) } ?: return false
    val advanceDesignUnits = hmtxAdvanceDesignUnitsProvider(resource, parsedFont) ?: return false
    return SbixReader.hasStructurallyValidTable(
        sbixTable = sbix,
        glyphCount = parsedFont.metadata.glyphCount,
        unitsPerEm = parsedFont.metadata.unitsPerEm,
        advanceDesignUnits = advanceDesignUnits,
    )
}

/**
 * One captured OpenType source included in an [EmbeddedFontCatalog].
 *
 * The provider captures both values while creating its immutable generation. The source owns a
 * defensive copy of its bytes and parsed metadata is immutable; callers retain no provider
 * resource by retaining this entry.
 */
@KalligraphieInternalApi
public data class EmbeddedFontCatalogEntry(
    /** Captured portable font source. */
    public val source: FontSource,
    /** Parsed metadata at the selected source directory. */
    public val parsedFont: ParsedTrueTypeFont,
    /** Original zero-based face index in the source container. */
    public val faceIndex: Int = 0,
)

/**
 * Implementation bridge from the supported facade to the embedded TrueType catalog.
 *
 * This factory exists only because the facade and the catalog implementation live in separate
 * Kotlin modules. Applications must call [org.graphiks.kalligraphie.Kalligraphie.embedded].
 */
@KalligraphieInternalApi
public object EmbeddedFontCatalogFactory {
    private const val MAX_EMBEDDED_COLLECTION_FACES: Int = 256

    private fun isTrueTypeCollection(source: FontSource): Boolean = source.withInternalBytes { bytes ->
        bytes.size >= 4 &&
            bytes[0] == 't'.code.toByte() &&
            bytes[1] == 't'.code.toByte() &&
            bytes[2] == 'c'.code.toByte() &&
            bytes[3] == 'f'.code.toByte()
    }

    private fun normaliseSource(
        source: FontSource,
        diagnostics: MutableList<FontDiagnostic>,
    ): FontOperationResult<FontSource> = when (val decoded = FontContainerDecoder.decode(source, WoffDecodeLimits.EMBEDDED)) {
        is FontOperationResult.Success<*> -> {
            diagnostics += decoded.diagnostics
            val decodedFont = decoded.value as DecodedFont?
            FontOperationResult.Success(
                if (decodedFont == null) source else FontSource(decodedFont.bytes, source.provenance),
            )
        }

        is FontOperationResult.Failure -> FontOperationResult.Failure(
            decoded.error,
            diagnostics + decoded.diagnostics,
        )

        is FontOperationResult.Cancelled -> FontOperationResult.Cancelled(
            diagnostics + decoded.diagnostics,
        )
    }

    /** Creates one immutable catalog after validation, optionally sharing only representation retention. */
    public fun create(
        sources: List<FontSource>,
        cachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy.disabled,
        cacheScope: FontCacheScope? = null,
    ): FontOperationResult<FontCatalogSnapshot> {
        val capturedSources = sources.toList()
        if (capturedSources.isEmpty()) return invalidCatalog("An embedded font catalog requires at least one source.")

        // Every source is normalised to its decoded standalone SFNT bytes before any identity work:
        // a WOFF or WOFF2 container is decoded to the SFNT it wraps, while a non-container source
        // keeps its original bytes. Identity is the digest of those decoded bytes, so two sources
        // share identity exactly when their decoded SFNT bytes are identical, even when their
        // containers differ; this is intentional and must not be "fixed".
        val diagnostics = mutableListOf<FontDiagnostic>()
        val normalisedSources = mutableListOf<FontSource>()
        capturedSources.forEach { source ->
            when (val normalised = normaliseSource(source, diagnostics)) {
                is FontOperationResult.Success -> normalisedSources += normalised.value
                is FontOperationResult.Failure -> return normalised
                is FontOperationResult.Cancelled -> return normalised
            }
        }

        if (normalisedSources.map(FontSource::id).distinct().size != normalisedSources.size) {
            return invalidCatalog("An embedded font catalog must not contain the same source twice.")
        }

        val entries = mutableListOf<EmbeddedFontCatalogEntry>()
        normalisedSources.forEach { source ->
            if (isTrueTypeCollection(source)) {
                when (val collection = TrueTypeCollectionReader.readMetadata(source, MAX_EMBEDDED_COLLECTION_FACES)) {
                    is FontOperationResult.Success -> {
                        diagnostics += collection.diagnostics
                        var accepted = 0
                        var firstFailure: FontOperationResult.Failure? = null
                        for (face in collection.value) {
                            when (val parsed = face.metadata) {
                                is FontOperationResult.Success -> {
                                    entries += EmbeddedFontCatalogEntry(source, parsed.value, face.faceIndex)
                                    diagnostics += parsed.diagnostics
                                    accepted++
                                }

                                is FontOperationResult.Failure -> {
                                    if (firstFailure == null) firstFailure = parsed
                                    diagnostics += parsed.diagnostics
                                }

                                is FontOperationResult.Cancelled -> return FontOperationResult.Cancelled(
                                    diagnostics + parsed.diagnostics,
                                )
                            }
                        }
                        if (accepted == 0) {
                            val failure = firstFailure
                            return FontOperationResult.Failure(
                                failure?.error ?: FontError.InvalidFontData("No supported face found in collection."),
                                diagnostics,
                            )
                        }
                    }

                    is FontOperationResult.Failure -> return FontOperationResult.Failure(
                        collection.error,
                        diagnostics + collection.diagnostics,
                    )

                    is FontOperationResult.Cancelled -> return FontOperationResult.Cancelled(
                        diagnostics + collection.diagnostics,
                    )
                }
            } else {
                when (val parsed = SfntReader.readMetadata(source)) {
                    is FontOperationResult.Success<*> -> {
                        entries += EmbeddedFontCatalogEntry(source, parsed.value as ParsedTrueTypeFont)
                        diagnostics += parsed.diagnostics
                    }

                    is FontOperationResult.Failure -> return FontOperationResult.Failure(
                        parsed.error,
                        diagnostics + parsed.diagnostics,
                    )

                    is FontOperationResult.Cancelled -> return FontOperationResult.Cancelled(
                        diagnostics + parsed.diagnostics,
                    )
                }
            }
        }

        val generation = FontCatalogGeneration(
            provider = FontProviderId("embedded-opentype"),
            value = normalisedSources.joinToString(prefix = "embedded-", separator = ".") { source ->
                (source.id as FontSourceId.Portable).contentDigest.value
            },
        )
        return FontOperationResult.Success(EmbeddedFontCatalog(generation, entries, cachePolicy, cacheScope), diagnostics)
    }

    /** Creates a single-face immutable catalog selecting [faceIndex] from a collection or standalone font. */
    public fun createSingleFace(
        source: FontSource,
        faceIndex: Int,
        cachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy.disabled,
        cacheScope: FontCacheScope? = null,
    ): FontOperationResult<FontCatalogSnapshot> {
        if (faceIndex < 0) {
            return invalidCatalog("Collection face index must be non-negative.")
        }
        val diagnostics = mutableListOf<FontDiagnostic>()
        val normalised = when (val result = normaliseSource(source, diagnostics)) {
            is FontOperationResult.Success -> result.value
            is FontOperationResult.Failure -> return result
            is FontOperationResult.Cancelled -> return result
        }
        val isCollection = isTrueTypeCollection(normalised)
        val parsed = if (isCollection) {
            TrueTypeCollectionReader.readFaceMetadata(normalised, faceIndex)
        } else {
            if (faceIndex != 0) {
                val error = FontError.OutOfBounds(
                    "Standalone font contains only face index 0.",
                    FontDiagnosticLocation.Face(faceIndex),
                )
                return FontOperationResult.Failure(error, diagnostics + error.toDiagnostic())
            }
            SfntReader.readMetadata(normalised)
        }
        val entry = when (parsed) {
            is FontOperationResult.Success -> {
                diagnostics += parsed.diagnostics
                EmbeddedFontCatalogEntry(normalised, parsed.value, faceIndex)
            }

            is FontOperationResult.Failure -> return FontOperationResult.Failure(
                parsed.error,
                diagnostics + parsed.diagnostics,
            )

            is FontOperationResult.Cancelled -> return FontOperationResult.Cancelled(
                diagnostics + parsed.diagnostics,
            )
        }
        val digest = (normalised.id as FontSourceId.Portable).contentDigest.value
        val generationValue = if (isCollection) "embedded-$digest#$faceIndex" else "embedded-$digest"
        val generation = FontCatalogGeneration(
            provider = FontProviderId("embedded-opentype"),
            value = generationValue,
        )
        return FontOperationResult.Success(EmbeddedFontCatalog(generation, listOf(entry), cachePolicy, cacheScope), diagnostics)
    }

    private fun invalidCatalog(message: String): FontOperationResult.Failure =
        FontOperationResult.Failure(FontError.InvalidFontData(message))
}

internal class EmbeddedFontAssetResolver(
    override val generation: FontCatalogGeneration,
    private val resources: Map<FontFaceId, PreparedFontResource>,
    private val parsedFonts: Map<FontFaceId, ParsedTrueTypeFont>,
) : FontAssetResolverHandle {
    private val resourceLeases: MutableMap<FontFaceId, PreparedFontResourceLease> =
        resources.mapValues { (_, resource) -> resource.acquireLease() }.toMutableMap()
    private val lifecycle = FontHandleLifecycle(::releaseResourceLeases)

    val isClosed: Boolean
        get() = !lifecycle.isOpenForNewOperations()

    fun acquireAssetLease(faceId: FontFaceId): PreparedFontResourceLease? {
        val operationLease = lifecycle.acquireLease() ?: return null
        return try {
            resourceLeases[faceId]?.resource?.acquireLease()
        } finally {
            operationLease.release()
        }
    }

    override fun reopen(key: FontRenderAssetKey): FontOperationResult<FontRenderAssetHandle> {
        if (key.generation != generation) {
            return failure(FontError.IncompatibleCatalogGeneration("Asset key does not belong to this catalog generation."))
        }
        if (!isReopenableEmbeddedKey(key)) {
            return failure(FontError.AssetUnavailable("Asset key does not identify an embedded TrueType render asset in this catalog generation."))
        }
        val variant = key.variantSnapshot ?: FontRenderVariantSnapshot.default
        if (variant.key != key.variant) {
            return failure(FontError.AssetUnavailable("Render variant context does not match the requested asset key."))
        }
        val face = key.fontInstanceKey.face
        val resource = resources[face]
            ?: return failure(FontError.AssetUnavailable("The asset face is not available in this catalog generation."))
        val parsedFont = parsedFonts[face]
            ?: return failure(FontError.AssetUnavailable("The asset face metadata is not available in this catalog generation."))
        return TrueTypeFontInstance(
            key = key.fontInstanceKey,
            descriptor = FontInstanceDescriptor(key.fontInstanceKey.layoutSize, key.fontInstanceKey.geometry),
            resource = resource,
            faceId = face,
            generation = generation,
            parsedFont = parsedFont,
            outlineRouteSupported = supportsGlyfOutlineRoute(resource, parsedFont),
            paintGraphSupported = supportsColrCpalV0(resource, parsedFont),
            colrV1Supported = supportsColrV1(resource, parsedFont),
            svgRouteSupported = supportsSvgOpenTypeRoute(resource, parsedFont),
            bitmapRouteSupported = supportsEbdtFormatOneRoute(resource, parsedFont),
            cbdtAlphaRouteSupported = supportsCbdtAlphaRoute(resource, parsedFont),
            cbdtCblcRouteSupported = supportsCbdtCblcRoute(resource, parsedFont),
            sbixRouteSupported = supportsSbixRoute(resource, parsedFont),
        ).acquireRenderAsset(
            resolver = this,
            renderVariant = variant,
            requirements = FontAccessRequirementsSnapshot.renderable(listOf(key.representationProfile)),
        )
    }

    override fun close(): FontOperationResult<Unit> {
        lifecycle.close()
        return FontOperationResult.Success(Unit)
    }

    private fun releaseResourceLeases() {
        resourceLeases.values.forEach(PreparedFontResourceLease::release)
        resourceLeases.clear()
    }

    private fun isReopenableEmbeddedKey(key: FontRenderAssetKey): Boolean {
        val instance = key.fontInstanceKey
        val parsedFont = parsedFonts[instance.face] ?: return false
        val representationIsSupported = when (val profile = key.representationProfile) {
            is org.graphiks.kalligraphie.api.OutlineProfile ->
                key.variant == FontRenderVariantKey.default &&
                    profile.schemaVersion == 1 &&
                    resources[instance.face]?.let { resource ->
                        supportsGlyfOutlineRoute(resource, parsedFont)
                    } == true
            is org.graphiks.kalligraphie.api.PaintGraphProfile ->
                resources[instance.face]?.let { resource ->
                    (profile.schemaVersion == 1 && (supportsColrCpalV0(resource, parsedFont) || supportsSvgOpenTypeRoute(resource, parsedFont))) ||
                        (profile.schemaVersion in 2..3 && (supportsColrV1(resource, parsedFont) || supportsSvgOpenTypeRoute(resource, parsedFont)))
                } == true
            is org.graphiks.kalligraphie.api.BitmapProfile ->
                key.variant == FontRenderVariantKey.default &&
                profile.schemaVersion == 2 &&
                    resources[instance.face]?.let { resource ->
                        when (profile.strike.bitDepth) {
                            1, 2, 4, 8 -> supportsEbdtFormatOneRoute(resource, parsedFont) || supportsCbdtAlphaRoute(resource, parsedFont)
                            32 -> supportsCbdtCblcRoute(resource, parsedFont) || supportsSbixRoute(resource, parsedFont)
                            else -> false
                        }
                    } == true
            else -> false
        }
        return representationIsSupported &&
            instance.face in resources &&
            instance.interpretation.pipelineId == "org.graphiks.kalligraphie.true-type" &&
            instance.interpretation.version == "1" &&
            instance.layoutSize.value.isFinite() &&
            instance.layoutSize.value > 0f &&
            instance.geometry.normalizedAxes.isEmpty() &&
            !instance.geometry.syntheticBold &&
            !instance.geometry.syntheticItalic
    }
}

@OptIn(ExperimentalAtomicApi::class)
internal class FontHandleLifecycle(
    private val onDrained: () -> Unit = {},
) {
    private val state = AtomicInt(0)

    fun isOpenForNewOperations(): Boolean = state.load() >= 0

    fun acquireLease(): FontHandleLease? {
        while (true) {
            val current = state.load()
            if (current < 0) {
                return null
            }
            if (state.compareAndSet(current, current + 1)) {
                return FontHandleLease(this)
            }
        }
    }

    fun close() {
        while (true) {
            val current = state.load()
            if (current < 0) {
                return
            }
            val next = Int.MIN_VALUE + current
            if (state.compareAndSet(current, next)) {
                if (current == 0) onDrained()
                return
            }
        }
    }

    internal fun releaseLease() {
        while (true) {
            val current = state.load()
            val next = when {
                current > 0 -> current - 1
                current > Int.MIN_VALUE -> current - 1
                else -> return
            }
            if (state.compareAndSet(current, next)) {
                if (next == Int.MIN_VALUE) onDrained()
                return
            }
        }
    }
}

@OptIn(ExperimentalAtomicApi::class)
internal class PreparedFontResource(
    internal val preparedFont: PreparedTrueTypeFont,
    internal val sourceByteSize: Int,
    private val faceId: FontFaceId,
    private val representations: FontMaterializationCache,
) {
    private val leaseCount = AtomicInt(0)

    internal fun cachedRepresentation(key: GlyphRepresentationKey): Success<GlyphRepresentation>? =
        representations.get(faceId, key)

    internal fun cacheRepresentation(
        key: GlyphRepresentationKey,
        result: Success<GlyphRepresentation>,
    ) {
        try {
            representations.put(faceId, key, result, cachedRepresentationCharge(key, result))
        } catch (_: FontCacheAllocationError) {
            // An unavailable retention estimate does not invalidate the complete representation.
        }
    }

    internal fun acquireLease(): PreparedFontResourceLease {
        while (true) {
            val current = leaseCount.load()
            check(current < Int.MAX_VALUE) { "Prepared font resource lease count overflowed." }
            if (leaseCount.compareAndSet(current, current + 1)) {
                return PreparedFontResourceLease(this)
            }
        }
    }

    internal fun releaseLease() {
        while (true) {
            val current = leaseCount.load()
            check(current > 0) { "Prepared font resource lease released more than once." }
            if (leaseCount.compareAndSet(current, current - 1)) {
                if (current == 1) representations.clearFace(faceId)
                return
            }
        }
    }
}

/** Conservative retained-byte estimate for one embedded operation-owned render asset. */
internal fun estimateEmbeddedRenderAssetBytes(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
    instanceKey: FontInstanceKey,
    renderVariant: FontRenderVariantSnapshot,
    profile: GlyphRepresentationProfile,
): Long {
    var total = 512L
        .saturatingAdd(resource.sourceByteSize.toLong())
        .saturatingAdd(instanceKey.geometry.normalizedAxes.size.toLong().saturatingMultiply(32L))
        .saturatingAdd(renderVariant.estimatedRetainedBytes())
        .saturatingAdd(profile.estimatedRetainedBytes())
    total = when (profile) {
        is OutlineProfile -> total
            .saturatingAdd(profile.maxBytes.toLong())
            .saturatingAdd(profile.maxPoints.toLong().saturatingMultiply(48L))
            .saturatingAdd(profile.maxContours.toLong().saturatingMultiply(24L))
            .saturatingAdd(profile.maxCompositeComponents.toLong().saturatingMultiply(64L))
        is PaintGraphProfile -> total
            .saturatingAdd(profile.limits.maxSourceBytes.toLong())
            .saturatingAdd(profile.limits.maxDecodedPaletteBytes.toLong())
            .saturatingAdd(profile.limits.maxNodes.toLong().saturatingMultiply(96L))
            .saturatingAdd(profile.limits.maxReferences.toLong().saturatingMultiply(8L))
            .saturatingAdd(if (profile.schemaVersion in 2..3) estimateColrV1GraphBytes(profile) else 0L)
            .saturatingAdd(profile.outlineProfile.maxBytes.toLong())
            .saturatingAdd(estimateColrCpalRetainedBytes(resource, parsedFont))
            .saturatingAdd(estimateSvgRetainedBytes(parsedFont, profile))
        is BitmapProfile -> total
            .saturatingAdd(profile.limits.maxIndexTableBytes.toLong())
            .saturatingAdd(profile.limits.maxSourceTableBytes.toLong())
            .saturatingAdd(profile.limits.maxTotalDecodedBytes.toLong())
        is PlatformHandleProfile -> total
    }
    return total
}

private fun estimateColrV1GraphBytes(profile: PaintGraphProfile): Long =
    profile.limits.maxColorStops.toLong().saturatingMultiply(64L)
        .saturatingAdd(profile.limits.maxClips.toLong().saturatingMultiply(profile.outlineProfile.maxBytes.toLong()))
        .saturatingAdd(profile.limits.maxBaseGlyphRecords.toLong().saturatingMultiply(8L))
        .saturatingAdd(profile.limits.maxLayerRecords.toLong().saturatingMultiply(4L))
        .saturatingAdd(profile.limits.maxClipRecords.toLong().saturatingMultiply(12L))

private fun estimateColrCpalRetainedBytes(
    resource: PreparedFontResource,
    parsedFont: ParsedTrueTypeFont,
): Long {
    val colrRecord = parsedFont.tableRecords["COLR"] ?: return 0L
    val cpalRecord = parsedFont.tableRecords["CPAL"] ?: return 0L
    val source = resource.preparedFont.copySourceBytes()
    val colr = slice(source, colrRecord) ?: return Long.MAX_VALUE
    val cpal = slice(source, cpalRecord) ?: return Long.MAX_VALUE
    val baseGlyphCount = colr.unsignedShortAt(2)?.toLong() ?: return Long.MAX_VALUE
    val layerCount = colr.unsignedShortAt(12)?.toLong() ?: return Long.MAX_VALUE
    val paletteEntryCount = cpal.unsignedShortAt(2)?.toLong() ?: return Long.MAX_VALUE
    val paletteCount = cpal.unsignedShortAt(4)?.toLong() ?: return Long.MAX_VALUE

    // Every base-glyph record may retain a complete copy of the layer-reference list. Palette
    // colors are expanded objects rather than packed four-byte source records.
    return baseGlyphCount.saturatingMultiply(96L)
        .saturatingAdd(layerCount.saturatingMultiply(32L))
        .saturatingAdd(baseGlyphCount.saturatingMultiply(layerCount).saturatingMultiply(8L))
        .saturatingAdd(paletteCount.saturatingMultiply(48L))
        .saturatingAdd(paletteCount.saturatingMultiply(paletteEntryCount).saturatingMultiply(56L))
}

private fun estimateSvgRetainedBytes(
    parsedFont: ParsedTrueTypeFont,
    profile: PaintGraphProfile,
): Long {
    if ("SVG " !in parsedFont.tableRecords) return 0L
    val glyphCount = parsedFont.metadata.glyphCount.toLong()
    return profile.limits.maxSvgDocuments.toLong().saturatingMultiply(96L)
        .saturatingAdd(glyphCount.saturatingMultiply(112L))
        .saturatingAdd(glyphCount.saturatingMultiply(profile.limits.maxNodes.toLong()).saturatingMultiply(96L))
        .saturatingAdd(profile.limits.maxSvgTotalDecodedBytes.toLong().saturatingMultiply(96L))
}

private fun ByteArray.unsignedShortAt(offset: Int): Int? =
    if (offset < 0 || offset > size - 2) null
    else ((this[offset].toInt() and 0xFF) shl 8) or (this[offset + 1].toInt() and 0xFF)

internal fun cachedRepresentationRetainedBytes(
    key: GlyphRepresentationKey,
    result: Success<GlyphRepresentation>,
): Long =
    CACHE_ENTRY_ENVELOPE_BYTES
        .saturatingAdd(key.estimatedRetainedBytes())
        .saturatingAdd(result.estimatedRetainedBytes())

internal fun cachedRepresentationCharge(
    key: GlyphRepresentationKey,
    result: Success<GlyphRepresentation>,
): FontCacheCharge = FontCacheCharge(
    retainedBytes = cachedRepresentationRetainedBytes(key, result),
    decodedPixels = when (val value = result.value) {
        is GlyphRepresentation.Bitmap -> value.bitmap.width.toLong() * value.bitmap.height.toLong()
        GlyphRepresentation.Empty,
        is GlyphRepresentation.Outline,
        is GlyphRepresentation.Paint,
        -> 0L
    },
    nativeBytes = 0L,
    nativeAllocations = 0L,
)

private fun Success<GlyphRepresentation>.estimatedRetainedBytes(): Long =
    value.estimatedRetainedBytes().saturatingAdd(diagnostics.estimatedRetainedBytes())

private fun GlyphRepresentationKey.estimatedRetainedBytes(): Long {
    val asset = assetIdentity
    var total = 80L
    total = total.saturatingAdd(profile.parameters.estimatedRetainedBytes())
    total = total.saturatingAdd(routeParameters.estimatedRetainedBytes())
    total = total.saturatingAdd(asset.estimatedRetainedBytes())
    return total
}

private fun org.graphiks.kalligraphie.api.FontRenderAssetSemanticIdentity.estimatedRetainedBytes(): Long {
    val instance = fontInstanceKey
    var total = 112L
    total = total.saturatingAdd(variant.value.estimatedRetainedBytes())
    total = total.saturatingAdd(representationProfile.estimatedRetainedBytes())
    total = total.saturatingAdd(variantSnapshot?.estimatedRetainedBytes() ?: 0L)
    total = total.saturatingAdd(instance.face.estimatedRetainedBytes())
    total = total.saturatingAdd(instance.interpretation.pipelineId.estimatedRetainedBytes())
    total = total.saturatingAdd(instance.interpretation.version.estimatedRetainedBytes())
    total = total.saturatingAdd(instance.geometry.normalizedAxes.size.toLong().saturatingMultiply(24L))
    for (axis in instance.geometry.normalizedAxes) {
        total = total.saturatingAdd(axis.tag.estimatedRetainedBytes())
    }
    return total
}

private fun org.graphiks.kalligraphie.api.FontFaceId.estimatedRetainedBytes(): Long =
    48L.saturatingAdd(source.estimatedRetainedBytes())

private fun FontSourceId.estimatedRetainedBytes(): Long = when (this) {
    is FontSourceId.Portable -> 32L.saturatingAdd(contentDigest.value.estimatedRetainedBytes())
    is FontSourceId.Opaque -> 48L
        .saturatingAdd(providerId.estimatedRetainedBytes())
        .saturatingAdd(catalogGeneration.estimatedRetainedBytes())
        .saturatingAdd(sourceToken.estimatedRetainedBytes())
}

private fun GlyphRepresentationProfile.estimatedRetainedBytes(): Long = when (this) {
    is OutlineProfile -> 80L
    is PaintGraphProfile -> 112L
        .saturatingAdd(acceptedNodeKinds.size.toLong().saturatingMultiply(8L))
        .saturatingAdd(acceptedCompositionModes.size.toLong().saturatingMultiply(8L))
        .saturatingAdd(acceptedGradientExtendModes.size.toLong().saturatingMultiply(8L))
        .saturatingAdd(acceptedGradientInterpolationSpaces.size.toLong().saturatingMultiply(8L))
        .saturatingAdd(acceptedGradientAlphaInterpolationModes.size.toLong().saturatingMultiply(8L))
    is BitmapProfile -> 112L
        .saturatingAdd(acceptedPixelFormats.size.toLong().saturatingMultiply(8L))
        .saturatingAdd(acceptedColorSpaces.size.toLong().saturatingMultiply(8L))
    is PlatformHandleProfile -> 64L
        .saturatingAdd(bridgeKind.estimatedRetainedBytes())
        .saturatingAdd(bridgeVersion.estimatedRetainedBytes())
}

private fun FontRenderVariantSnapshot.estimatedRetainedBytes(): Long =
    40L.saturatingAdd(if (foregroundColor == null) 0L else 16L)

private fun String.estimatedRetainedBytes(): Long =
    24L.saturatingAdd(length.toLong().saturatingMultiply(2L))

internal fun GlyphRepresentation.estimatedRetainedBytes(): Long = when (this) {
    GlyphRepresentation.Empty -> 1L
    is GlyphRepresentation.Outline -> outline.estimatedRetainedBytes()
    is GlyphRepresentation.Paint -> paint.estimatedRetainedBytes()
    is GlyphRepresentation.Bitmap -> bitmap.estimatedRetainedBytes()
}

private fun GlyphOutlineIR.estimatedRetainedBytes(): Long {
    var total = 96L
    for (contour in contours) {
        total = total.saturatingAdd(24L)
        for (command in contour.commands) {
            total = total.saturatingAdd(
                when (command) {
                    is GlyphOutlineCommand.MoveTo,
                    is GlyphOutlineCommand.LineTo,
                    -> 32L

                    is GlyphOutlineCommand.QuadraticTo -> 48L
                    is GlyphOutlineCommand.CubicTo -> 64L
                    GlyphOutlineCommand.Close -> 16L
                },
            )
        }
    }
    for (component in components) total = total.saturatingAdd(64L)
    return total
}

private fun GlyphPaintIR.estimatedRetainedBytes(): Long {
    var total = if (clipBounds == null) 80L else 112L
    for (node in nodes) {
        total = total.saturatingAdd(32L)
        total = total.saturatingAdd(
            when (node) {
                is GlyphPaintNode.SolidOutline -> node.outline.estimatedRetainedBytes().saturatingAdd(16L)
                is GlyphPaintNode.Path -> node.path.estimatedByteSize.toLong().saturatingAdd(16L)
                is GlyphPaintNode.Group -> node.children.size.toLong().saturatingMultiply(4L).saturatingAdd(16L)
                is GlyphPaintNode.Solid -> 40L
                is GlyphPaintNode.LinearGradient -> 128L.saturatingAdd(node.colorLine.colorStops.size.toLong().saturatingMultiply(64L))
                is GlyphPaintNode.RadialGradient -> 128L.saturatingAdd(node.colorLine.colorStops.size.toLong().saturatingMultiply(64L))
                is GlyphPaintNode.SweepGradient -> 112L.saturatingAdd(node.colorLine.colorStops.size.toLong().saturatingMultiply(64L))
                is GlyphPaintNode.GlyphClip -> node.outline.estimatedRetainedBytes().saturatingAdd(32L)
                is GlyphPaintNode.PathClip -> node.path.estimatedByteSize.toLong().saturatingAdd(32L)
                is GlyphPaintNode.Transform -> 96L
                is GlyphPaintNode.Composite -> 48L
            },
        )
    }
    return total
}

private fun BitmapGlyphIR.estimatedRetainedBytes(): Long =
    64L.saturatingAdd(decodedByteCount.toLong())

private fun List<FontDiagnostic>.estimatedRetainedBytes(): Long = fold(0L) { total, diagnostic ->
    total.saturatingAdd(64L)
        .saturatingAdd(diagnostic.code.length.toLong() * 2L)
        .saturatingAdd(diagnostic.message.length.toLong() * 2L)
}

private fun Long.saturatingAdd(other: Long): Long =
    if (other > Long.MAX_VALUE - this) Long.MAX_VALUE else this + other

private fun Long.saturatingMultiply(other: Long): Long =
    if (this == 0L || other == 0L) 0L else if (this > Long.MAX_VALUE / other) Long.MAX_VALUE else this * other

// Includes the payload, reservation, three queue links, capture/face ledgers and up to two
// 32-level trie paths. Shared prefixes make this deliberately conservative for later entries.
private const val CACHE_ENTRY_ENVELOPE_BYTES: Long = 4_096L

@OptIn(ExperimentalAtomicApi::class)
internal class PreparedFontResourceLease(
    internal val resource: PreparedFontResource,
) {
    private val released = AtomicInt(0)

    internal val preparedFont: PreparedTrueTypeFont
        get() = resource.preparedFont

    internal fun release() {
        if (released.compareAndSet(0, 1)) resource.releaseLease()
    }
}

@OptIn(ExperimentalAtomicApi::class)
internal class FontHandleLease(
    private val lifecycle: FontHandleLifecycle,
) {
    private val released = AtomicInt(0)

    fun release() {
        if (released.compareAndSet(0, 1)) {
            lifecycle.releaseLease()
        }
    }
}
