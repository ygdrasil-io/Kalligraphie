package org.graphiks.kalligraphie.api

import kotlin.jvm.JvmInline

/**
 * Parsed, immutable view of the faces available in one catalog generation.
 *
 * A snapshot does not borrow mutable caller state. Consumers own every handle
 * returned by it and must close those handles when they are no longer needed.
 * Implementations must make face resolution deterministic and safe to call
 * concurrently; failures are returned as [FontOperationResult.Failure] rather
 * than thrown for invalid or unsupported font data.
 */
public interface FontCatalogSnapshot {
    /** Exact immutable generation captured by this catalogue. */
    public val generation: FontCatalogGeneration

    /** Stable face records exposed by this exact generation in provider order. */
    public val faces: List<FontFaceRecord>

    /**
     * Opens a resolver used to acquire render assets from this catalog.
     *
     * A successful result transfers ownership of the returned resolver to the
     * caller. `close()` is idempotent and linearizable (there is one observable
     * transition to the closed state), and may race with acquisitions. An
     * acquisition already admitted before that transition may finish; later
     * acquisitions fail with [FontError.ResourceClosed].
     */
    public fun openAssetResolver(): FontOperationResult<FontAssetResolverHandle>

    /**
     * Resolves a face while applying [requirements].
     *
     * The call has no ownership or lifecycle effect on the catalog. A
     * successful face can be retained by the caller and used concurrently;
     * malformed data, an unsupported face, or an unsupported representation
     * is reported as a typed failure.
     */
    public fun resolveFace(
        faceId: FontFaceId,
        requirements: FontAccessRequirementsSnapshot,
    ): FontOperationResult<FontFace>
}

/**
 * A face that can create layout or rendering instances.
 *
 * Faces are immutable snapshots of parsed font data. Implementations must
 * make [instantiate] safe for concurrent callers and must not retain a
 * caller-owned mutable descriptor.
 */
public interface FontFace {
    /** Stable identifier of this face. */
    public val id: FontFaceId

    /** Metadata declared by the face. */
    public val metadata: FontFaceMetadata

    /**
     * Creates an immutable instance for [descriptor].
     *
     * The successful instance is owned by the caller and remains independent
     * of later descriptor changes. Invalid descriptors are returned as
     * [FontError.InvalidInstanceDescriptor]. A descriptor that combines a
     * non-empty [FontInstanceDescriptor.variation] with a non-empty
     * [FontGeometryParameters.normalizedAxes] selection fails with the typed
     * `font.variation.ambiguous-request` failure; providers that support
     * design-coordinate variation enforce this precondition.
     */
    public fun instantiate(descriptor: FontInstanceDescriptor): FontOperationResult<FontInstance>

    /**
     * Returns the `fvar` variation axes declared by this face in design coordinates.
     *
     * The returned list is an immutable snapshot that is safe to retain and read from concurrent
     * callers. The list is empty when the face is not variable. Providers that wrap a portable
     * variable face forward to it; a face that cannot instantiate a non-default selection reports
     * that at [instantiate] rather than returning an empty list here.
     */
    public fun variationAxes(): List<FontVariationAxis> = emptyList()

    /**
     * Returns the `fvar` named instances declared by this face.
     *
     * The returned list is an immutable snapshot that is safe to retain and read from concurrent
     * callers. The list is empty when the face is not variable.
     */
    public fun namedInstances(): List<FontNamedInstance> = emptyList()

    /**
     * Normalizes [design] against this face's `fvar` and `avar` tables.
     *
     * Contract for overriding implementations: returns tag-sorted, tag-unique normalized axes.
     * Axis values outside their declared bounds are clamped and reported with an informational
     * `font.variation.axis-clamped` diagnostic on the successful result. An axis tag not declared
     * by the face fails with `font.variation.unknown-axis`.
     *
     * The default body is an unsupported placeholder for faces that do not implement variation;
     * it always fails rather than performing any normalization.
     */
    public fun normalize(design: FontVariationCoordinates): FontOperationResult<List<FontAxisCoordinate>> =
        unsupportedContractOperation("This font face does not support variation normalization.")

    /**
     * Returns the read-only `STAT` surface for this face.
     *
     * Three states are possible: a typed failure when the surface cannot be produced;
     * `Success(null)` when the face has no usable `STAT` table or the implementation does not
     * provide the surface; and `Success(table)` when a usable `STAT` table is present.
     *
     * The default body is a placeholder that returns `Success(null)`: portable `STAT` reading is
     * not implemented yet, so `Success(null)` currently also means "not yet provided" rather than
     * proving the face has no `STAT` table.
     */
    public fun stat(): FontOperationResult<StatTable?> = FontOperationResult.Success(null)

    /**
     * Returns the horizontal kerning adjustment in design units for the glyph pair
     * `([left], [right])` from the face's `kern` table (format 0), or `0` when the face has no
     * `kern` table or does not kern the pair.
     *
     * Out-of-range glyph identifiers return [FontError.GlyphOutOfRange].
     */
    public fun kerningAdjustment(left: GlyphId, right: GlyphId): FontOperationResult<Int> =
        unsupportedContractOperation("This font face does not support kerning adjustments.")

    /**
     * Returns the embedded bitmap strikes declared by this face (`CBLC`, `sbix`, `EBLC`), sorted
     * by bit depth and ppem, without decoding any glyph image data. Returns an empty list when
     * the face carries no supported bitmap tables.
     */
    public fun bitmapStrikes(): List<BitmapStrike> = emptyList()
}

/** Slant classification declared by a font face. */
public enum class FontSlant {
    /** Upright (roman) posture. */
    UPRIGHT,

    /** True italic posture. */
    ITALIC,

    /** Oblique (slanted) posture. */
    OBLIQUE,
}

/**
 * OpenType style classification derived from `OS/2` (with `head.macStyle` fallback).
 *
 * @param weight OpenType weight class in `1..1000` (400 = regular, 700 = bold).
 * @param width OpenType width class in `1..9` (5 = normal/medium).
 * @param slant posture classification (upright, italic, or oblique).
 */
public data class FontFaceStyle(
    /** OpenType weight class in `1..1000`. */
    public val weight: Int = 400,
    /** OpenType width class in `1..9`. */
    public val width: Int = 5,
    /** Slant classification of the face. */
    public val slant: FontSlant = FontSlant.UPRIGHT,
) {
    init {
        require(weight in 1..1000) { "weight must be in 1..1000." }
        require(width in 1..9) { "width must be in 1..9." }
    }
}

/** Descriptive and structural metadata for a font face. */
public data class FontFaceMetadata(
    /** Family name declared by the font (`name` ID 1). */
    public val familyName: String,
    /** Style name declared by the font (`name` ID 2). */
    public val styleName: String,
    /** Number of design units in one em. */
    public val unitsPerEm: Int,
    /** Number of glyphs addressable by the face. */
    public val glyphCount: Int,
    /** Weight, width, and slant classification derived from `OS/2` and `head.macStyle`. */
    public val style: FontFaceStyle = FontFaceStyle(),
    /** Optional preferred typographic family name (`name` ID 16). */
    public val typographicFamilyName: String? = null,
    /** Optional preferred typographic subfamily name (`name` ID 17). */
    public val typographicStyleName: String? = null,
    /** Optional PostScript name (`name` ID 6). */
    public val postScriptName: String? = null,
) {
    init {
        require(familyName.isNotBlank()) { "familyName must not be blank." }
        require(styleName.isNotBlank()) { "styleName must not be blank." }
        require(unitsPerEm > 0) { "unitsPerEm must be positive." }
        require(glyphCount >= 0) { "glyphCount must be non-negative." }
    }
}

/** Immutable description of the data a caller needs from a face. */
public class FontAccessRequirementsSnapshot private constructor(
    /** Requested access mode. */
    public val mode: Mode,
    acceptedProfiles: List<GlyphRepresentationProfile>,
    /** Whether a platform-only route is forbidden for this request. */
    public val portableDataRequired: Boolean,
) {
    /**
     * Ordered immutable profiles eligible for materialization.
     *
     * Platform profiles supplied alongside [portableDataRequired] are excluded before providers
     * observe this list, so a portable-data request cannot be satisfied by a platform route ahead
     * of a portable alternative. The relative order of the remaining profiles is preserved.
     */
    public val acceptedProfiles: List<GlyphRepresentationProfile> =
        acceptedProfiles
            .filter { profile -> !portableDataRequired || profile !is PlatformHandleProfile }
            .immutableListSnapshot()

    /** First accepted outline profile, retained for compatibility with outline-only consumers. */
    public val outlineProfile: OutlineProfile? = this.acceptedProfiles.filterIsInstance<OutlineProfile>().firstOrNull()

    init {
        when (mode) {
            Mode.LAYOUT_ONLY -> require(this.acceptedProfiles.isEmpty()) {
                "LAYOUT_ONLY requirements must not accept a render profile."
            }

            Mode.RENDERABLE -> require(this.acceptedProfiles.isNotEmpty()) {
                "RENDERABLE requirements must accept at least one render profile."
            }
        }
        require(!portableDataRequired || this.acceptedProfiles.any { it !is PlatformHandleProfile }) {
            "portableDataRequired cannot be satisfied by platform-only profiles."
        }
    }

    /**
     * Compares the complete immutable requirement value rather than its allocation identity.
     *
     * This lets continuation and cache identities distinguish a changed ordered profile set,
     * while independently reconstructed equal requirements remain replay-compatible.
     */
    override fun equals(other: Any?): Boolean =
        other is FontAccessRequirementsSnapshot &&
            mode == other.mode &&
            acceptedProfiles == other.acceptedProfiles &&
            portableDataRequired == other.portableDataRequired

    /** Hash code for the complete immutable requirement value. */
    override fun hashCode(): Int {
        var result = mode.hashCode()
        result = 31 * result + acceptedProfiles.hashCode()
        return 31 * result + portableDataRequired.hashCode()
    }

    /** Human-readable complete immutable requirement value. */
    override fun toString(): String =
        "FontAccessRequirementsSnapshot(mode=$mode, acceptedProfiles=$acceptedProfiles, portableDataRequired=$portableDataRequired)"

    /** Supported levels of font access. */
    public enum class Mode {
        /** Metrics and glyph mapping only. */
        LAYOUT_ONLY,

        /** Metrics, glyph mapping, and one selected certified glyph representation route. */
        RENDERABLE,
    }

    /** Factory methods for the supported access modes. */
    public companion object {
        /** Creates requirements for layout-only access. */
        public fun layoutOnly(): FontAccessRequirementsSnapshot =
            FontAccessRequirementsSnapshot(Mode.LAYOUT_ONLY, emptyList(), false)

        /** Creates requirements for bounded outline access. */
        public fun renderable(outlineProfile: OutlineProfile): FontAccessRequirementsSnapshot =
            renderable(listOf(outlineProfile))

        /**
         * Creates requirements for explicitly ordered render profiles.
         *
         * The order expresses consumer preference only. It never authorizes a less faithful
         * profile merely because an operation is cancelled or takes longer than expected.
         */
        public fun renderable(
            acceptedProfiles: List<GlyphRepresentationProfile>,
            portableDataRequired: Boolean = false,
        ): FontAccessRequirementsSnapshot =
            FontAccessRequirementsSnapshot(Mode.RENDERABLE, acceptedProfiles, portableDataRequired)
    }
}

/**
 * One versioned glyph-materialization profile accepted by a consumer.
 *
 * Implementations are immutable value snapshots. A provider may select only a profile declared
 * in [FontAccessRequirementsSnapshot.acceptedProfiles], and must reject a route that exceeds its
 * associated limits before publishing a certificate.
 */
public sealed interface GlyphRepresentationProfile {
    /** Version of the representation schema understood by the consumer. */
    public val schemaVersion: Int
}

/**
 * Explicit permission to borrow one platform-specific materialization route.
 *
 * This profile carries only stable bridge metadata; it never exposes a platform object from the
 * common API. A request with [FontAccessRequirementsSnapshot.portableDataRequired] removes every
 * platform profile before provider negotiation, so a platform-only list becomes invalid and platform
 * profiles never take precedence over portable alternatives.
 */
public data class PlatformHandleProfile(
    /** Stable kind of the platform bridge, such as a platform-font bridge. */
    public val bridgeKind: String,
    /** Version of the platform bridge contract. */
    public val bridgeVersion: String,
    /** Version of the common platform-route schema. */
    override val schemaVersion: Int = 1,
    /** Stable bridge namespace; defaults to [bridgeKind] for legacy callers. */
    public val bridgeId: String = bridgeKind,
) : GlyphRepresentationProfile {
    init {
        require(bridgeKind.isNotBlank()) { "bridgeKind must not be blank." }
        require(bridgeVersion.isNotBlank()) { "bridgeVersion must not be blank." }
        require(schemaVersion > 0) { "schemaVersion must be positive." }
        require(bridgeId.isNotBlank()) { "bridgeId must not be blank." }
    }

    /** Retains the previous JVM constructor for callers specifying the common schema. */
    public constructor(bridgeKind: String, bridgeVersion: String, schemaVersion: Int) :
        this(bridgeKind, bridgeVersion, schemaVersion, bridgeKind)
}

/** Resource and geometry limits applied while materializing outlines. */
public data class OutlineProfile(
    /** Version of the outline representation contract. */
    public override val schemaVersion: Int = 1,
    /** Maximum number of bytes that may be materialized. */
    public val maxBytes: Int,
    /** Maximum number of contours in one outline. */
    public val maxContours: Int,
    /** Maximum number of points in one outline. */
    public val maxPoints: Int,
    /** Maximum depth of a composite glyph. */
    public val maxCompositeDepth: Int,
    /** Maximum number of composite components in one outline. */
    public val maxCompositeComponents: Int,
) : GlyphRepresentationProfile {
    init {
        require(schemaVersion > 0) { "schemaVersion must be positive." }
        require(maxBytes > 0) { "maxBytes must be positive." }
        require(maxContours > 0) { "maxContours must be positive." }
        require(maxPoints > 0) { "maxPoints must be positive." }
        require(maxCompositeDepth > 0) { "maxCompositeDepth must be positive." }
        require(maxCompositeComponents > 0) { "maxCompositeComponents must be positive." }
    }
}

/** Selects a rendering variant for a font instance. */
public data class FontRenderVariantKey(
    /** Stable variant key. */
    public val value: String,
) {
    init {
        require(value.isNotBlank()) { "FontRenderVariantKey value must not be blank." }
    }

    /** Factory values for render variants. */
    public companion object {
        /** Default variant used when no specialized renderer is selected. */
        public val default: FontRenderVariantKey = FontRenderVariantKey("default")
    }
}

/**
 * Semantic identity of one acquired render asset.
 *
 * For a portable [FontSourceId], equal source content, instance geometry, variant, and profile
 * produce equal identities across independently captured catalog generations. For an opaque
 * source, the provider domain and source token already carried by [FontInstanceKey] remain part
 * of equality, so independent providers cannot collide. This value is safe for semantic caches
 * but is not a locator: reopening still requires the generation-bound [FontRenderAssetKey] and a
 * live matching resolver. Platform identities additionally retain their exact bridge/runtime
 * context and provider generation; only portable materializations omit the generation.
 */
public data class FontRenderAssetSemanticIdentity(
    /** Exact font instance whose content and geometric interpretation are materialized. */
    public val fontInstanceKey: FontInstanceKey,
    /** Geometry-neutral visual variant selected for the materialized payload. */
    public val variant: FontRenderVariantKey,
    /** Immutable representation profile that constrains the materialized payload. */
    public val representationProfile: GlyphRepresentationProfile,
    /** Complete variant context when a non-default variant needs it for semantic equality. */
    public val variantSnapshot: FontRenderVariantSnapshot? = null,
    /** Exact platform bridge/runtime reopening domain; absent for portable materialization. */
    public val platformContext: PlatformFontAssetContext? = null,
    /** Platform provider generation; portable semantic equality remains generation-independent. */
    public val platformGeneration: FontCatalogGeneration? = null,
) {
    /** Retains the previous JVM constructor for portable semantic identities. */
    public constructor(fontInstanceKey: FontInstanceKey, variant: FontRenderVariantKey,
        representationProfile: GlyphRepresentationProfile, variantSnapshot: FontRenderVariantSnapshot?) :
        this(fontInstanceKey, variant, representationProfile, variantSnapshot, null, null)
    init {
        require(variantSnapshot == null || variantSnapshot.key == variant) {
            "Render-variant snapshot must match the asset variant key."
        }
        require(variant != FontRenderVariantKey.default || variantSnapshot == null) {
            "The default render variant must not retain redundant snapshot context."
        }
    }
}

/**
 * Generation-bound reopening context of one acquired render asset.
 *
 * [semanticIdentity] supplies the content-based identity suitable for portable semantic caches;
 * [generation] supplies the provider domain and immutable snapshot required for reopening. This
 * key owns only immutable values, carries no platform handle, and is safe to retain after the asset
 * closes, but it does not keep a resolver, catalogue, or resource alive.
 */
public data class FontRenderAssetKey(
    /** Exact font instance served by the asset. */
    public val fontInstanceKey: FontInstanceKey,
    /** Render variant selected when the asset was acquired. */
    public val variant: FontRenderVariantKey,
    /** Immutable representation profile enforced by the asset. */
    public val representationProfile: GlyphRepresentationProfile,
    /** Exact immutable catalogue generation through which this asset is reopenable. */
    public val generation: FontCatalogGeneration,
    /**
     * Full visual selection required to reopen a non-default render variant.
     *
     * A `null` value denotes the canonical default snapshot only when [variant] is the default.
     * A non-default key without this context remains a valid identity but is not a universal
     * locator: a resolver must reject its reopening rather than infer a palette or foreground
     * color from an opaque key string. Provider-created non-default assets retain this snapshot.
     */
    public val variantSnapshot: FontRenderVariantSnapshot? = null,
    /** Provider-issued exact platform context; acquired platform assets must supply this proof. */
    public val platformContext: PlatformFontAssetContext? = null,
) {
    /** Retains the previous JVM constructor, including complete visual selection. */
    public constructor(fontInstanceKey: FontInstanceKey, variant: FontRenderVariantKey,
        representationProfile: GlyphRepresentationProfile, generation: FontCatalogGeneration,
        variantSnapshot: FontRenderVariantSnapshot?) :
        this(fontInstanceKey, variant, representationProfile, generation, variantSnapshot, null)
    init {
        require(variantSnapshot == null || variantSnapshot.key == variant) {
            "Render-variant snapshot must match the asset variant key."
        }
        require(variant != FontRenderVariantKey.default || variantSnapshot == null) {
            "The default render variant must not retain redundant snapshot context."
        }
    }

    /**
     * Immutable semantic identity: portable profiles omit [generation], while platform
     * profiles retain their provider generation and bridge/runtime context.
     *
     * This value is recreated from immutable fields and therefore does not retain an asset or
     * provider resource. Use this value, rather than this reopening key, when sharing portable
     * cache entries across equal catalog generations.
     */
    public val semanticIdentity: FontRenderAssetSemanticIdentity
        get() = FontRenderAssetSemanticIdentity(
            fontInstanceKey = fontInstanceKey,
            variant = variant,
            representationProfile = representationProfile,
            variantSnapshot = variantSnapshot,
            platformContext = platformContext.takeIf { representationProfile is PlatformHandleProfile },
            platformGeneration = generation.takeIf { representationProfile is PlatformHandleProfile },
        )

    /**
     * Outline profile enforced by this asset, or `null` when its selected representation is not
     * an outline. Callers must not substitute a different profile when this value is absent.
     */
    public val outlineProfile: OutlineProfile?
        get() = representationProfile as? OutlineProfile

    /**
     * Creates an outline asset key using the compatibility constructor retained for existing
     * outline-only consumers.
     */
    public constructor(
        fontInstanceKey: FontInstanceKey,
        variant: FontRenderVariantKey,
        outlineProfile: OutlineProfile,
        generation: FontCatalogGeneration,
    ) : this(fontInstanceKey, variant, outlineProfile as GlyphRepresentationProfile, generation)
}

/** Selects a glyph by its numeric identifier. */
public data class FontGlyphRequest(
    /** Non-negative glyph identifier. */
    public val glyphId: Int,
) {
    init {
        require(glyphId >= 0) { "glyphId must be non-negative." }
    }

    /** Creates a request from the type-safe [GlyphId] wrapper. */
    public constructor(
        glyphId: GlyphId,
        @Suppress("UNUSED_PARAMETER") typedGlyphIdMarker: Unit = Unit,
    ) : this(glyphId.value)

    /** Returns [glyphId] as a type-safe identifier. */
    public val typedGlyphId: GlyphId
        get() = GlyphId(glyphId)
}

/** Cooperative cancellation signal for potentially expensive font or text operations. */
public fun interface CancellationToken {
    /** Returns whether the current operation should stop. */
    public fun isCancellationRequested(): Boolean

    /** Standard cancellation tokens. */
    public companion object {
        /** Token that never requests cancellation. */
        public val none: CancellationToken = CancellationToken { false }
        /** Token that is already cancelled. */
        public val cancelled: CancellationToken = CancellationToken { true }
    }
}

/**
 * Lifetime handle for render assets associated with one catalog generation.
 *
 * The resolver owns the resources needed for future acquisitions. Its
 * [close] operation is idempotent and linearizable, is safe to call from any
 * thread, and releases ownership of resources once in-flight acquisitions
 * have drained. Calling [close] again succeeds without reopening the
 * resolver; acquisitions after closure return [FontError.ResourceClosed].
 */
public interface FontAssetResolverHandle {
    /** Exact immutable catalogue generation served by this resolver. */
    public val generation: FontCatalogGeneration

    /**
     * Reopens the exact asset identified by [key].
     *
     * The key alone retains no resource. This operation succeeds only while this resolver is
     * open and [key] belongs to [generation]; otherwise it returns a typed `AssetUnavailable`,
     * `IncompatibleCatalogGeneration`, or `ResourceClosed` failure. A successful handle is
     * owned by the caller and remains independently closable or detachable.
     */
    public fun reopen(key: FontRenderAssetKey): FontOperationResult<FontRenderAssetHandle>

    /**
     * Reopens [key] with cooperative cancellation before dispatch and ownership transfer.
     * A handle produced after cancellation is closed unconditionally before returning Cancelled.
     * Platform implementations also check between non-interruptible native calls.
     */
    public fun reopen(key: FontRenderAssetKey, cancellationToken: CancellationToken): FontOperationResult<FontRenderAssetHandle> =
        cancelledAssetTransfer(cancellationToken) { reopen(key) }

    /**
     * Closes this resolver.
     *
     * The operation is idempotent: repeated calls return success and never
     * reopen the resolver. It may run concurrently with acquisition, with the
     * linearization point deciding whether a new acquisition is admitted.
     */
    public fun close(): FontOperationResult<Unit>
}

/**
 * Handle providing glyph data for one face and render variant.
 *
 * The handle owns its render resources. Implementations must make [close],
 * [detach], and [resolveGlyph] safe to call concurrently. [close] is
 * idempotent and linearizable; a resolve admitted before closure may finish,
 * while a later resolve returns [FontError.ResourceClosed]. The caller owns a
 * successful detached handle and must close both handles independently.
 */
public interface FontRenderAssetHandle {
    /** Portable identity of this exact instance, variant, and representation profile. */
    public val key: FontRenderAssetKey

    /** Identifier of the face served by this asset. */
    public val faceId: FontFaceId

    /**
     * Creates a resolver-independent handle when detachment is supported.
     *
     * Detachment does not close or mutate this handle. Each successful call
     * returns a separately owned handle; callers must close every returned
     * handle. Each successful detached handle preserves the exact complete [key]. When the
     * provider supports layout handoff, a detached handle can itself detach another independent
     * owner. An implementation that cannot provide this detachment returns a typed failure.
     */
    public fun detach(): FontOperationResult<FontRenderAssetHandle> =
        unsupportedContractOperation("This render asset does not support detachment.")

    /**
     * Resolves [request] to a glyph representation.
     *
     * The operation is read-only and may be invoked concurrently. It returns
     * [FontError.GlyphOutOfRange] for an unknown glyph,
     * [FontError.GlyphRepresentationUnavailable] when an accepted route has no data for an
     * in-range glyph, a representation or resource-limit failure when the requested output
     * cannot be produced, and [FontError.ResourceClosed] after the handle's close linearization
     * point.
     */
    public fun resolveGlyph(request: FontGlyphRequest): FontOperationResult<GlyphRepresentation>

    /**
     * Resolves [request] while observing [cancellationToken] cooperatively.
     *
     * Cancellation is checked before work and at implementation-defined safe
     * points during decoding. A requested cancellation returns
     * [FontOperationResult.Cancelled] and does not transfer partial output.
     */
    public fun resolveGlyph(
        request: FontGlyphRequest,
        cancellationToken: CancellationToken,
    ): FontOperationResult<GlyphRepresentation> =
        if (cancellationToken.isCancellationRequested()) {
            FontOperationResult.Cancelled()
        } else {
            resolveGlyph(request)
        }

    /**
     * Closes this asset and releases its resources.
     *
     * The operation is idempotent, thread-safe, and linearizable. Repeated
     * calls succeed without reopening the asset; operations admitted before
     * closure may complete, while later operations fail with
     * [FontError.ResourceClosed].
     */
    public fun close(): FontOperationResult<Unit>
}

/** Controls automatic optical-size (`opsz`) axis selection during face instantiation. */
public enum class OpticalSizePolicy {
    /** Do not inject an `opsz` variation coordinate automatically (default). */
    NONE,

    /**
     * When the face declares an `opsz` axis in `fvar` and the caller did not specify `opsz` in
     * either `variation` or `geometry.normalizedAxes`, select `layoutSize` clamped to the axis
     * `[minValue, maxValue]` range.
     */
    AUTO,
}

/** Selects the layout size and geometric interpretation for a font instance. */
public data class FontInstanceDescriptor(
    /** Requested size in layout units. */
    public val layoutSize: LayoutUnit = LayoutUnit(12f),
    /** Normalized variation and synthetic geometry parameters. */
    public val geometry: FontGeometryParameters = FontGeometryParameters(),
    /**
     * Variation selection in design coordinates.
     *
     * When non-empty, `instantiate` normalizes it with the face's `fvar`/`avar` and rebuilds
     * [geometry]'s normalized axes. Must not be combined with a non-empty [geometry] normalized
     * axes selection; that is a `font.variation.ambiguous-request` failure.
     *
     * The selection is retained as given: there is no default-value pruning. An axis explicitly
     * set to its default value is kept and normalizes to `0`, so it yields a different
     * [FontInstanceKey] from omitting that axis.
     */
    public val variation: FontVariationCoordinates? = null,
    /** Policy controlling automatic `opsz` axis instantiation from [layoutSize]. */
    public val opticalSizePolicy: OpticalSizePolicy = OpticalSizePolicy.NONE,
)

/**
 * Immutable operational view of a font face at one size.
 *
 * Instances are owned by their caller and may be shared between threads.
 * Implementations must not mutate the descriptor or expose mutable font
 * storage through these operations. Unsupported capabilities are reported as
 * typed failures rather than exceptions.
 */
public interface FontInstance {
    /** Stable key for this instance descriptor. */
    public val key: FontInstanceKey

    /**
     * Resolves a Unicode scalar value to a glyph.
     *
     * Invalid scalar values and missing mappings are represented by the
     * returned result and diagnostics; a missing mapping normally resolves to
     * glyph identifier zero.
     */
    public fun resolveGlyph(codePoint: Int): FontOperationResult<GlyphResolution> =
        unsupportedContractOperation("This font instance does not support glyph resolution.")

    /**
     * Resolves an array of Unicode scalar values to raw glyph identifiers in one pass.
     *
     * Every element of [codePoints] must be a valid Unicode scalar value; any invalid scalar
     * returns a typed [FontOperationResult.Failure] with no partial result. Missing mappings
     * resolve to glyph identifier `0`. The returned [IntArray] has the same length as [codePoints]
     * and is owned by the caller.
     */
    public fun resolveGlyphs(codePoints: IntArray): FontOperationResult<IntArray> {
        if (codePoints.isEmpty()) return FontOperationResult.Success(IntArray(0))
        val out = IntArray(codePoints.size)
        for (index in codePoints.indices) {
            when (val resolved = resolveGlyph(codePoints[index])) {
                is FontOperationResult.Success -> out[index] = resolved.value.glyphId.value
                is FontOperationResult.Failure -> return resolved
                is FontOperationResult.Cancelled -> return resolved
            }
        }
        return FontOperationResult.Success(out)
    }

    /**
     * Resolves one Unicode variation sequence to the glyph selected by this instance.
     *
     * [codePoint] is the base Unicode scalar and [variationSelector] must be a standard or
     * ideographic variation selector. A successful result proves that this exact pair is
     * declared by the face's variation mapping; the result may differ from resolving
     * [codePoint] alone. Invalid values, an undeclared pair, and unsupported variation
     * mappings are returned as a typed failure or glyph identifier zero with diagnostics.
     * The operation is read-only and safe for concurrent callers.
     */
    public fun resolveGlyph(
        codePoint: Int,
        variationSelector: Int,
    ): FontOperationResult<GlyphResolution> =
        unsupportedContractOperation("This font instance does not support Unicode variation-sequence glyph resolution.")

    /**
     * Returns metrics for [glyphId] scaled to this instance's layout size.
     *
     * The result is read-only and safe for concurrent calls. Unknown glyphs
     * and malformed metric tables are reported as typed failures.
     */
    public fun metrics(glyphId: GlyphId): FontOperationResult<GlyphMetrics> =
        unsupportedContractOperation("This font instance does not support glyph metrics.")

    /**
     * Returns OpenType vertical metrics for [glyphId] at this instance size.
     *
     * Implementations return a typed unsupported-capability failure when the face has no usable
     * `vhea`/`vmtx` tables. Callers select whether that failure is fatal or permits the portable
     * vertical-metrics synthesis through [VerticalMetricsPolicy].
     */
    public fun verticalMetrics(glyphId: GlyphId): FontOperationResult<VerticalGlyphMetrics> =
        unsupportedContractOperation("This font instance does not support vertical glyph metrics.")

    /**
     * Returns an owned defensive copy of the OpenType bytes for this instance's face.
     *
     * The returned [OpenTypeFontData] remains independent of this instance and may be
     * shared between threads. The caller owns every byte-array copy requested from it;
     * modifying such a copy never changes the instance. Bytes may retain the complete original
     * TrueType collection rather than an extracted SFNT; [OpenTypeFontData.face] separately
     * identifies the selected original collection face. Implementations that cannot
     * preserve this isolation return a typed capability failure rather than exposing
     * provider, platform, or native storage.
     */
    public fun copyOpenTypeData(): FontOperationResult<OpenTypeFontData> =
        unsupportedOpenTypeDataOperation()

    /**
     * Bounds controlled source-copy allocations without invoking [copyOpenTypeData].
     * Unknown bounds fail with font.open-type-copy-estimate-unavailable; the result is read-only
     * and refers to the exact immutable face source, independent of instance size.
     */
    public fun estimateOpenTypeDataCopy(): FontOperationResult<OpenTypeDataCopyEstimate> =
        FontOperationResult.Failure(FontError.FontDataFailure(
            code = "font.open-type-copy-estimate-unavailable",
            message = "The provider cannot bound copying its immutable OpenType source.",
            location = FontDiagnosticLocation.FaceId(key.face),
        ))

    /**
     * Returns a conservative non-negative byte bound for one render asset before acquisition.
     *
     * The estimate covers the asset retained for this exact [renderVariant], instance, and
     * [profile]. Implementations that cannot establish such a bound return a typed failure;
     * callers must never use an unknown estimate to bypass a finite operation limit.
     */
    public fun estimateRenderAssetBytes(
        renderVariant: FontRenderVariantSnapshot,
        profile: GlyphRepresentationProfile,
    ): FontOperationResult<Long> {
        val error = FontError.FontDataFailure(
            code = "font.render-asset-estimate-unavailable",
            message = "This font instance cannot conservatively estimate render-asset bytes.",
            location = FontDiagnosticLocation.FaceId(key.face),
        )
        return FontOperationResult.Failure(error, listOf(error.toDiagnostic()))
    }

    /**
     * Acquires a render asset for [variant] using [resolver] and [requirements].
     *
     * The resolver must belong to the catalog generation that contains this instance's face. A
     * successful asset is owned by the caller and must be closed; acquisition
     * failures do not transfer ownership.
     */
    public fun acquireRenderAsset(
        resolver: FontAssetResolverHandle,
        variant: FontRenderVariantKey,
        requirements: FontAccessRequirementsSnapshot,
    ): FontOperationResult<FontRenderAssetHandle> =
        unsupportedContractOperation("This font instance does not support render assets.")

    /**
     * Acquires a render asset using the full geometry-neutral [renderVariant] snapshot.
     *
     * The default implementation preserves the legacy key-only route. Providers that support
     * palette selection or foreground-color substitution override this operation and must bind
     * every visual selection into the returned asset key. The snapshot is copied by value and
     * does not alter shaping, advances, line breaking, or carets.
     *
     * @param resolver live resolver for the exact provider generation.
     * @param renderVariant palette and foreground selection used for materialization.
     * @param requirements ordered representation profiles and mandatory resource bounds.
     * @return an owned asset, or a typed requirement, lifecycle, or provider-generation failure.
     */
    public fun acquireRenderAsset(
        resolver: FontAssetResolverHandle,
        renderVariant: FontRenderVariantSnapshot,
        requirements: FontAccessRequirementsSnapshot,
    ): FontOperationResult<FontRenderAssetHandle> = acquireRenderAsset(resolver, renderVariant.key, requirements)

    /**
     * Acquires the key-only visual selection observing cancellation before dispatch and transfer.
     * Cancellation transfers no owner; an already produced asset is closed before returning.
     */
    public fun acquireRenderAsset(resolver: FontAssetResolverHandle, variant: FontRenderVariantKey,
        requirements: FontAccessRequirementsSnapshot, cancellationToken: CancellationToken): FontOperationResult<FontRenderAssetHandle> =
        cancelledAssetTransfer(cancellationToken) { acquireRenderAsset(resolver, variant, requirements) }

    /**
     * Acquires the complete visual selection observing cancellation before dispatch and transfer.
     * Cancellation transfers no owner; platform wrappers additionally check between native steps.
     */
    public fun acquireRenderAsset(resolver: FontAssetResolverHandle, renderVariant: FontRenderVariantSnapshot,
        requirements: FontAccessRequirementsSnapshot, cancellationToken: CancellationToken): FontOperationResult<FontRenderAssetHandle> =
        cancelledAssetTransfer(cancellationToken) { acquireRenderAsset(resolver, renderVariant, requirements) }

    /**
     * Returns font-wide metrics for this instance in design units.
     *
     * The default body remains an unsupported placeholder for providers that do not expose
     * font-wide metrics, while the portable TrueType instance overrides it and derives the `OS/2`
     * (`hhea` fallback) and `post` defaults with `MVAR` deltas applied at the instance location.
     */
    public fun fontMetrics(): FontOperationResult<FontMetrics> =
        unsupportedContractOperation("This font instance does not support font metrics.")

    /**
     * Returns this instance's normalized variation location in the face's `fvar` axis order.
     *
     * The list length equals the face's declared `fvar` axis count and every value is a normalized
     * coordinate in `[-1, 1]`; an axis absent from the instance's selection is `0.0`. The list is
     * empty when the instance selects no variation or the face is not variable. Callers must treat
     * an empty list as "apply no variation" and must never convert it to a zero-filled request:
     * an empty request has no well-defined reset semantics on the native side.
     *
     * This is a low-level wiring accessor for the shaping backend. The tag-keyed
     * [FontInstanceKey.geometry] axes are ordered here — where the `fvar` table is owned — because
     * `:kalligraphie:shaping` consumes only this interface and does not parse `fvar`.
     *
     * The default returns `Success(emptyList())` for instances that do not implement variation.
     */
    @KalligraphieInternalApi
    public fun normalizedVariationLocation(): FontOperationResult<List<Float>> =
        FontOperationResult.Success(emptyList())
}

private inline fun cancelledAssetTransfer(token: CancellationToken, dispatch: () -> FontOperationResult<FontRenderAssetHandle>): FontOperationResult<FontRenderAssetHandle> {
    if (token.isCancellationRequested()) return FontOperationResult.Cancelled()
    val result = dispatch()
    var transferred = false
    try {
        if (token.isCancellationRequested()) return FontOperationResult.Cancelled()
        transferred = true
        return result
    } finally {
        if (!transferred && result is FontOperationResult.Success) result.value.close()
    }
}

/**
 * Immutable, owned OpenType source bytes for one concrete face.
 *
 * The container captures its input before construction and returns a fresh copy from
 * [copyBytes]. It contains no borrowed, native, or platform-specific storage. Instances
 * are safe to share between threads; callers own returned arrays and may mutate them.
 * Bytes may retain the complete original TrueType collection; [face] selects its original
 * zero-based face index separately, without extracting or rewriting a standalone SFNT.
 */
public class OpenTypeFontData(
    /** Identity of the face described by these bytes. */
    public val face: FontFaceId,
    sourceBytes: ByteArray,
) {
    private val capturedBytes: ByteArray = sourceBytes.copyOf()

    init {
        require(capturedBytes.isNotEmpty()) { "OpenType font data must not be empty." }
    }

    /** Number of captured OpenType bytes. */
    public val sizeInBytes: Int
        get() = capturedBytes.size

    /** Returns a caller-owned copy of the immutable captured OpenType bytes. */
    public fun copyBytes(): ByteArray = capturedBytes.copyOf()
}

@JvmInline
/** Type-safe non-negative glyph identifier. */
public value class GlyphId(
    /** Non-negative glyph identifier value. */
    public val value: Int,
) {
    init {
        require(value >= 0) { "GlyphId value must be non-negative." }
    }
}

/** Result of mapping a Unicode scalar to a glyph. */
public data class GlyphResolution(
    /** Unicode scalar value that was resolved. */
    public val codePoint: Int,
    /** Glyph selected for the code point. */
    public val glyphId: GlyphId,
)

/** Horizontal metrics and bounds for one glyph. */
public data class GlyphMetrics(
    /** Advance width in design units. */
    public val advanceWidthDesignUnits: Int,
    /** Left side bearing in design units. */
    public val leftSideBearingDesignUnits: Int,
    /** Advance width in layout units. */
    public val advanceWidth: LayoutUnit,
    /** Left side bearing in layout units. */
    public val leftSideBearing: LayoutUnit,
    /** Ink bounds in design units. */
    public val bounds: DesignBounds = DesignBounds.empty,
    /** Ink bounds in layout units. */
    public val scaledBounds: LayoutBounds = LayoutBounds.empty,
    /**
     * Advance width recorded in the font's `hmtx` table for the requested glyph itself, in design units and
     * without any variation delta. Non-null only when the glyph is a composite whose metrics come from a
     * component that sets `USE_MY_METRICS` and whose recorded advance differs from the one recorded for the
     * requested glyph; `null` for every other glyph, including a redirect where both glyphs record the same
     * advance. [advanceWidthDesignUnits] always follows the component, as the specification requires; at a
     * non-default location it also carries the component's variation delta, so a redirect is detected by
     * testing this value for `null`, never by comparing it with [advanceWidthDesignUnits]. At the default
     * location a rasterizer that ignores the flag, such as CoreText, advances by this value instead.
     */
    public val ownAdvanceWidthDesignUnits: Int? = null,
)

/**
 * OpenType vertical metrics for one glyph at one font-instance size.
 *
 * [advanceHeight] and [topSideBearing] originate in the font's `vmtx` table. A font that lacks
 * usable `vhea`/`vmtx` data reports a typed unsupported capability instead of silently using
 * horizontal metrics.
 */
public data class VerticalGlyphMetrics(
    /** Advance in the top-to-bottom inline direction. */
    public val advanceHeight: LayoutUnit,
    /** Distance from the vertical origin to the glyph's top ink-side bearing. */
    public val topSideBearing: LayoutUnit,
)

/** Representation returned for a resolved glyph. */
public sealed interface GlyphRepresentation {
    /**
     * Represents a glyph certified to have no paintable ink on the selected route.
     *
     * This is never used as a substitute for missing, unsupported, or invalid representation
     * data; those conditions return a typed [FontError] instead.
     */
    public data object Empty : GlyphRepresentation

    /** Represents a glyph with a materialized outline. */
    public data class Outline(
        /** Materialized outline intermediate representation. */
        public val outline: GlyphOutlineIR,
    ) : GlyphRepresentation

    /** Represents a glyph with a complete portable paint graph. */
    public data class Paint(
        /** Materialized paint-graph intermediate representation. */
        public val paint: GlyphPaintIR,
    ) : GlyphRepresentation

    /** Represents a glyph with decoded portable bitmap pixels. */
    public data class Bitmap(
        /** Materialized bitmap intermediate representation. */
        public val bitmap: BitmapGlyphIR,
    ) : GlyphRepresentation
}

/**
 * Immutable intermediate representation of a glyph outline.
 *
 * Contour command coordinates are `Double` design units so implicit TrueType
 * points and composite transforms keep their fractional values. [bounds] is
 * the conservative integer envelope used by the existing bounds contract;
 * consumers needing exact geometry should consume [contours].
 */
public class GlyphOutlineIR(
    /** Numeric glyph identifier. */
    public val glyphId: Int,
    /** Design units in one em. */
    public val unitsPerEm: Int,
    /** Bounds of the glyph in design units. */
    public val bounds: DesignBounds,
    /** Contours making up the outline. */
    contours: List<GlyphContour>,
    /** Number of outline points. */
    public val pointCount: Int,
    /** Composite glyph references, when present. */
    components: List<GlyphComponentReference> = emptyList(),
    /** Limits used to produce this representation. */
    public val limits: GlyphOutlineLimits,
    /** Fill rule consumers should use when rasterizing the outline. */
    public val fillRule: FillRule = FillRule.NON_ZERO,
) {
    /** Immutable contour snapshot. */
    public val contours: List<GlyphContour> = contours.immutableListSnapshot()
    /** Immutable composite component snapshot. */
    public val components: List<GlyphComponentReference> = components.immutableListSnapshot()
    /** Flattened command view retained for compatibility with the original contract. */
    public val commands: List<Command> = this.contours
        .flatMap { contour -> contour.commands.map(GlyphOutlineCommand::toLegacyCommand) }
        .immutableListSnapshot()

    init {
        require(glyphId >= 0) { "glyphId must be non-negative." }
        require(unitsPerEm > 0) { "unitsPerEm must be positive." }
        require(pointCount >= 0) { "pointCount must be non-negative." }
    }

    /**
     * Creates an outline from the legacy flattened command representation.
     *
     * The commands are converted into validated contours and use unlimited compatibility limits.
     */
    public constructor(
        glyphId: Int,
        unitsPerEm: Int,
        bounds: DesignBounds,
        commands: List<Command>,
        fillRule: FillRule = FillRule.NON_ZERO,
    ) : this(
        glyphId = glyphId,
        unitsPerEm = unitsPerEm,
        bounds = bounds,
        contours = commands.toLegacyContours(),
        pointCount = commands.sumOf { command -> command.pointContribution() },
        components = emptyList(),
        limits = GlyphOutlineLimits.compatibility,
        fillRule = fillRule,
    )

    /** Winding rule used to fill an outline. */
    public enum class FillRule {
        /** Non-zero winding rule. */
        NON_ZERO,
    }

    /**
     * Legacy flattened command representation.
     *
     * Coordinates are finite, preserve valid fractions, and canonicalize
     * negative zero to positive zero when a command is constructed or copied.
     */
    public sealed interface Command {
        /** Starts a contour at a design-space point. */
        public class MoveTo(
            /** Horizontal coordinate, preserving fractional design units. */
            x: Double,
            /** Vertical coordinate, preserving fractional design units. */
            y: Double,
        ) : Command {
            /** Canonical finite horizontal coordinate. */
            public val x: Double = canonicalGlyphCoordinate(x)
            /** Canonical finite vertical coordinate. */
            public val y: Double = canonicalGlyphCoordinate(y)

            /** Creates a command from integral design-unit coordinates. */
            public constructor(x: Int, y: Int) : this(x.toDouble(), y.toDouble())

            /** Copies this command while revalidating and canonicalizing coordinates. */
            public fun copy(x: Double = this.x, y: Double = this.y): MoveTo = MoveTo(x, y)

            /** Returns the horizontal coordinate for destructuring. */
            public operator fun component1(): Double = x
            /** Returns the vertical coordinate for destructuring. */
            public operator fun component2(): Double = y

            override fun equals(other: Any?): Boolean = other is MoveTo && x == other.x && y == other.y
            override fun hashCode(): Int = 31 * x.hashCode() + y.hashCode()
            override fun toString(): String = "MoveTo(x=$x, y=$y)"
        }

        /** Adds a line segment to a design-space point. */
        public class LineTo(
            /** Horizontal coordinate, preserving fractional design units. */
            x: Double,
            /** Vertical coordinate, preserving fractional design units. */
            y: Double,
        ) : Command {
            /** Canonical finite horizontal coordinate. */
            public val x: Double = canonicalGlyphCoordinate(x)
            /** Canonical finite vertical coordinate. */
            public val y: Double = canonicalGlyphCoordinate(y)

            /** Creates a command from integral design-unit coordinates. */
            public constructor(x: Int, y: Int) : this(x.toDouble(), y.toDouble())

            /** Copies this command while revalidating and canonicalizing coordinates. */
            public fun copy(x: Double = this.x, y: Double = this.y): LineTo = LineTo(x, y)

            /** Returns the horizontal coordinate for destructuring. */
            public operator fun component1(): Double = x
            /** Returns the vertical coordinate for destructuring. */
            public operator fun component2(): Double = y

            override fun equals(other: Any?): Boolean = other is LineTo && x == other.x && y == other.y
            override fun hashCode(): Int = 31 * x.hashCode() + y.hashCode()
            override fun toString(): String = "LineTo(x=$x, y=$y)"
        }

        /** Adds a quadratic Bézier segment. */
        public class QuadraticTo(
            /** Control-point horizontal coordinate, preserving fractions. */
            controlX: Double,
            /** Control-point vertical coordinate, preserving fractions. */
            controlY: Double,
            /** End-point horizontal coordinate, preserving fractions. */
            endX: Double,
            /** End-point vertical coordinate, preserving fractions. */
            endY: Double,
        ) : Command {
            /** Canonical finite control-point horizontal coordinate. */
            public val controlX: Double = canonicalGlyphCoordinate(controlX)
            /** Canonical finite control-point vertical coordinate. */
            public val controlY: Double = canonicalGlyphCoordinate(controlY)
            /** Canonical finite end-point horizontal coordinate. */
            public val endX: Double = canonicalGlyphCoordinate(endX)
            /** Canonical finite end-point vertical coordinate. */
            public val endY: Double = canonicalGlyphCoordinate(endY)

            /** Creates a command from integral design-unit coordinates. */
            public constructor(controlX: Int, controlY: Int, endX: Int, endY: Int) : this(
                controlX.toDouble(),
                controlY.toDouble(),
                endX.toDouble(),
                endY.toDouble(),
            )

            /** Copies this command while revalidating and canonicalizing coordinates. */
            public fun copy(
                controlX: Double = this.controlX,
                controlY: Double = this.controlY,
                endX: Double = this.endX,
                endY: Double = this.endY,
            ): QuadraticTo = QuadraticTo(controlX, controlY, endX, endY)

            /** Returns the control-point horizontal coordinate for destructuring. */
            public operator fun component1(): Double = controlX
            /** Returns the control-point vertical coordinate for destructuring. */
            public operator fun component2(): Double = controlY
            /** Returns the end-point horizontal coordinate for destructuring. */
            public operator fun component3(): Double = endX
            /** Returns the end-point vertical coordinate for destructuring. */
            public operator fun component4(): Double = endY

            override fun equals(other: Any?): Boolean = other is QuadraticTo &&
                controlX == other.controlX && controlY == other.controlY &&
                endX == other.endX && endY == other.endY

            override fun hashCode(): Int {
                var result = controlX.hashCode()
                result = 31 * result + controlY.hashCode()
                result = 31 * result + endX.hashCode()
                result = 31 * result + endY.hashCode()
                return result
            }

            override fun toString(): String =
                "QuadraticTo(controlX=$controlX, controlY=$controlY, endX=$endX, endY=$endY)"
        }

        /** Adds a cubic Bézier segment. */
        public class CubicTo(
            /** First control-point horizontal coordinate, preserving fractions. */
            control1X: Double,
            /** First control-point vertical coordinate, preserving fractions. */
            control1Y: Double,
            /** Second control-point horizontal coordinate, preserving fractions. */
            control2X: Double,
            /** Second control-point vertical coordinate, preserving fractions. */
            control2Y: Double,
            /** End-point horizontal coordinate, preserving fractions. */
            endX: Double,
            /** End-point vertical coordinate, preserving fractions. */
            endY: Double,
        ) : Command {
            /** Canonical finite first control-point horizontal coordinate. */
            public val control1X: Double = canonicalGlyphCoordinate(control1X)
            /** Canonical finite first control-point vertical coordinate. */
            public val control1Y: Double = canonicalGlyphCoordinate(control1Y)
            /** Canonical finite second control-point horizontal coordinate. */
            public val control2X: Double = canonicalGlyphCoordinate(control2X)
            /** Canonical finite second control-point vertical coordinate. */
            public val control2Y: Double = canonicalGlyphCoordinate(control2Y)
            /** Canonical finite end-point horizontal coordinate. */
            public val endX: Double = canonicalGlyphCoordinate(endX)
            /** Canonical finite end-point vertical coordinate. */
            public val endY: Double = canonicalGlyphCoordinate(endY)

            /** Creates a command from integral design-unit coordinates. */
            public constructor(
                control1X: Int,
                control1Y: Int,
                control2X: Int,
                control2Y: Int,
                endX: Int,
                endY: Int,
            ) : this(
                control1X.toDouble(),
                control1Y.toDouble(),
                control2X.toDouble(),
                control2Y.toDouble(),
                endX.toDouble(),
                endY.toDouble(),
            )

            /** Copies this command while revalidating and canonicalizing coordinates. */
            public fun copy(
                control1X: Double = this.control1X,
                control1Y: Double = this.control1Y,
                control2X: Double = this.control2X,
                control2Y: Double = this.control2Y,
                endX: Double = this.endX,
                endY: Double = this.endY,
            ): CubicTo = CubicTo(control1X, control1Y, control2X, control2Y, endX, endY)

            /** Returns the first control-point horizontal coordinate for destructuring. */
            public operator fun component1(): Double = control1X
            /** Returns the first control-point vertical coordinate for destructuring. */
            public operator fun component2(): Double = control1Y
            /** Returns the second control-point horizontal coordinate for destructuring. */
            public operator fun component3(): Double = control2X
            /** Returns the second control-point vertical coordinate for destructuring. */
            public operator fun component4(): Double = control2Y
            /** Returns the end-point horizontal coordinate for destructuring. */
            public operator fun component5(): Double = endX
            /** Returns the end-point vertical coordinate for destructuring. */
            public operator fun component6(): Double = endY

            override fun equals(other: Any?): Boolean = other is CubicTo &&
                control1X == other.control1X && control1Y == other.control1Y &&
                control2X == other.control2X && control2Y == other.control2Y &&
                endX == other.endX && endY == other.endY

            override fun hashCode(): Int {
                var result = control1X.hashCode()
                result = 31 * result + control1Y.hashCode()
                result = 31 * result + control2X.hashCode()
                result = 31 * result + control2Y.hashCode()
                result = 31 * result + endX.hashCode()
                result = 31 * result + endY.hashCode()
                return result
            }

            override fun toString(): String =
                "CubicTo(control1X=$control1X, control1Y=$control1Y, control2X=$control2X, " +
                    "control2Y=$control2Y, endX=$endX, endY=$endY)"
        }

        /** Closes the current contour. */
        public data object Close : Command
    }

    /** Returns the glyph identifier. */
    public operator fun component1(): Int = glyphId

    /** Returns the units-per-em value. */
    public operator fun component2(): Int = unitsPerEm

    /** Returns the design-space bounds. */
    public operator fun component3(): DesignBounds = bounds

    /** Returns the compatibility command view. */
    public operator fun component4(): List<Command> = commands

    /** Returns the fill rule. */
    public operator fun component5(): FillRule = fillRule

    /** Copies the legacy view of this outline. */
    public fun copy(
        glyphId: Int = this.glyphId,
        unitsPerEm: Int = this.unitsPerEm,
        bounds: DesignBounds = this.bounds,
        commands: List<Command> = this.commands,
        fillRule: FillRule = this.fillRule,
    ): GlyphOutlineIR = GlyphOutlineIR(
        glyphId = glyphId,
        unitsPerEm = unitsPerEm,
        bounds = bounds,
        commands = commands,
        fillRule = fillRule,
    )

    /** Copies the structured outline representation. */
    public fun copy(
        glyphId: Int = this.glyphId,
        unitsPerEm: Int = this.unitsPerEm,
        bounds: DesignBounds = this.bounds,
        contours: List<GlyphContour>,
        pointCount: Int = this.pointCount,
        components: List<GlyphComponentReference> = this.components,
        limits: GlyphOutlineLimits = this.limits,
        fillRule: FillRule = this.fillRule,
    ): GlyphOutlineIR = GlyphOutlineIR(
        glyphId,
        unitsPerEm,
        bounds,
        contours,
        pointCount,
        components,
        limits,
        fillRule,
    )

    /** Compares all immutable outline fields and their ordered contents. */
    override fun equals(other: Any?): Boolean =
        this === other || other is GlyphOutlineIR &&
            glyphId == other.glyphId &&
            unitsPerEm == other.unitsPerEm &&
            bounds == other.bounds &&
            contours == other.contours &&
            pointCount == other.pointCount &&
            components == other.components &&
            limits == other.limits &&
            fillRule == other.fillRule

    /** Returns a hash derived from all immutable outline fields. */
    override fun hashCode(): Int {
        var result = glyphId
        result = 31 * result + unitsPerEm
        result = 31 * result + bounds.hashCode()
        result = 31 * result + contours.hashCode()
        result = 31 * result + pointCount
        result = 31 * result + components.hashCode()
        result = 31 * result + limits.hashCode()
        result = 31 * result + fillRule.hashCode()
        return result
    }

    /** Returns a diagnostic representation containing all outline fields. */
    override fun toString(): String =
        "GlyphOutlineIR(glyphId=$glyphId, unitsPerEm=$unitsPerEm, bounds=$bounds, contours=$contours, " +
            "pointCount=$pointCount, components=$components, limits=$limits, fillRule=$fillRule)"
}

/** A validated contour made of outline commands. */
public class GlyphContour(
    commands: List<GlyphOutlineCommand>,
) {
    /** Immutable commands forming this contour. */
    public val commands: List<GlyphOutlineCommand> = commands.immutableListSnapshot()

    init {
        require(commands.isNotEmpty()) { "GlyphContour commands must not be empty." }
        require(commands.first() is GlyphOutlineCommand.MoveTo) { "GlyphContour must start with MoveTo." }
        require(commands.last() is GlyphOutlineCommand.Close) { "GlyphContour must end with Close." }
    }

    /** Returns the contour commands. */
    public operator fun component1(): List<GlyphOutlineCommand> = commands

    /** Copies this contour with a new command list. */
    public fun copy(commands: List<GlyphOutlineCommand> = this.commands): GlyphContour = GlyphContour(commands)

    /** Compares the ordered immutable command list. */
    override fun equals(other: Any?): Boolean = this === other || other is GlyphContour && commands == other.commands

    /** Returns a hash derived from the ordered command list. */
    override fun hashCode(): Int = commands.hashCode()

    /** Returns a diagnostic representation containing the contour commands. */
    override fun toString(): String = "GlyphContour(commands=$commands)"
}

/**
 * Command in a structured glyph contour.
 *
 * Coordinate values are finite, preserve valid fractions, and canonicalize
 * negative zero to positive zero at construction and copy boundaries.
 */
public sealed interface GlyphOutlineCommand {
    /** Starts a contour at a design-space point. */
    public class MoveTo(
        /** Horizontal coordinate, preserving fractional design units. */
        x: Double,
        /** Vertical coordinate, preserving fractional design units. */
        y: Double,
    ) : GlyphOutlineCommand {
        /** Canonical finite horizontal coordinate. */
        public val x: Double = canonicalGlyphCoordinate(x)
        /** Canonical finite vertical coordinate. */
        public val y: Double = canonicalGlyphCoordinate(y)

        /** Creates a command from integral design-unit coordinates. */
        public constructor(x: Int, y: Int) : this(x.toDouble(), y.toDouble())

        /** Copies this command while revalidating and canonicalizing coordinates. */
        public fun copy(x: Double = this.x, y: Double = this.y): MoveTo = MoveTo(x, y)

        /** Returns the horizontal coordinate for destructuring. */
        public operator fun component1(): Double = x
        /** Returns the vertical coordinate for destructuring. */
        public operator fun component2(): Double = y

        override fun equals(other: Any?): Boolean = other is MoveTo && x == other.x && y == other.y
        override fun hashCode(): Int = 31 * x.hashCode() + y.hashCode()
        override fun toString(): String = "MoveTo(x=$x, y=$y)"
    }

    /** Adds a line segment to a design-space point. */
    public class LineTo(
        /** Horizontal coordinate, preserving fractional design units. */
        x: Double,
        /** Vertical coordinate, preserving fractional design units. */
        y: Double,
    ) : GlyphOutlineCommand {
        /** Canonical finite horizontal coordinate. */
        public val x: Double = canonicalGlyphCoordinate(x)
        /** Canonical finite vertical coordinate. */
        public val y: Double = canonicalGlyphCoordinate(y)

        /** Creates a command from integral design-unit coordinates. */
        public constructor(x: Int, y: Int) : this(x.toDouble(), y.toDouble())

        /** Copies this command while revalidating and canonicalizing coordinates. */
        public fun copy(x: Double = this.x, y: Double = this.y): LineTo = LineTo(x, y)

        /** Returns the horizontal coordinate for destructuring. */
        public operator fun component1(): Double = x
        /** Returns the vertical coordinate for destructuring. */
        public operator fun component2(): Double = y

        override fun equals(other: Any?): Boolean = other is LineTo && x == other.x && y == other.y
        override fun hashCode(): Int = 31 * x.hashCode() + y.hashCode()
        override fun toString(): String = "LineTo(x=$x, y=$y)"
    }

    /** Adds a quadratic Bézier segment. */
    public class QuadraticTo(
        /** Control-point horizontal coordinate, preserving fractions. */
        controlX: Double,
        /** Control-point vertical coordinate, preserving fractions. */
        controlY: Double,
        /** End-point horizontal coordinate, preserving fractions. */
        endX: Double,
        /** End-point vertical coordinate, preserving fractions. */
        endY: Double,
    ) : GlyphOutlineCommand {
        /** Canonical finite control-point horizontal coordinate. */
        public val controlX: Double = canonicalGlyphCoordinate(controlX)
        /** Canonical finite control-point vertical coordinate. */
        public val controlY: Double = canonicalGlyphCoordinate(controlY)
        /** Canonical finite end-point horizontal coordinate. */
        public val endX: Double = canonicalGlyphCoordinate(endX)
        /** Canonical finite end-point vertical coordinate. */
        public val endY: Double = canonicalGlyphCoordinate(endY)

        /** Creates a command from integral design-unit coordinates. */
        public constructor(controlX: Int, controlY: Int, endX: Int, endY: Int) : this(
            controlX.toDouble(),
            controlY.toDouble(),
            endX.toDouble(),
            endY.toDouble(),
        )

        /** Copies this command while revalidating and canonicalizing coordinates. */
        public fun copy(
            controlX: Double = this.controlX,
            controlY: Double = this.controlY,
            endX: Double = this.endX,
            endY: Double = this.endY,
        ): QuadraticTo = QuadraticTo(controlX, controlY, endX, endY)

        /** Returns the control-point horizontal coordinate for destructuring. */
        public operator fun component1(): Double = controlX
        /** Returns the control-point vertical coordinate for destructuring. */
        public operator fun component2(): Double = controlY
        /** Returns the end-point horizontal coordinate for destructuring. */
        public operator fun component3(): Double = endX
        /** Returns the end-point vertical coordinate for destructuring. */
        public operator fun component4(): Double = endY

        override fun equals(other: Any?): Boolean = other is QuadraticTo &&
            controlX == other.controlX && controlY == other.controlY &&
            endX == other.endX && endY == other.endY

        override fun hashCode(): Int {
            var result = controlX.hashCode()
            result = 31 * result + controlY.hashCode()
            result = 31 * result + endX.hashCode()
            result = 31 * result + endY.hashCode()
            return result
        }

        override fun toString(): String =
            "QuadraticTo(controlX=$controlX, controlY=$controlY, endX=$endX, endY=$endY)"
    }

    /** Adds a cubic Bézier segment. */
    public class CubicTo(
        /** First control-point horizontal coordinate, preserving fractions. */
        control1X: Double,
        /** First control-point vertical coordinate, preserving fractions. */
        control1Y: Double,
        /** Second control-point horizontal coordinate, preserving fractions. */
        control2X: Double,
        /** Second control-point vertical coordinate, preserving fractions. */
        control2Y: Double,
        /** End-point horizontal coordinate, preserving fractions. */
        endX: Double,
        /** End-point vertical coordinate, preserving fractions. */
        endY: Double,
    ) : GlyphOutlineCommand {
        /** Canonical finite first control-point horizontal coordinate. */
        public val control1X: Double = canonicalGlyphCoordinate(control1X)
        /** Canonical finite first control-point vertical coordinate. */
        public val control1Y: Double = canonicalGlyphCoordinate(control1Y)
        /** Canonical finite second control-point horizontal coordinate. */
        public val control2X: Double = canonicalGlyphCoordinate(control2X)
        /** Canonical finite second control-point vertical coordinate. */
        public val control2Y: Double = canonicalGlyphCoordinate(control2Y)
        /** Canonical finite end-point horizontal coordinate. */
        public val endX: Double = canonicalGlyphCoordinate(endX)
        /** Canonical finite end-point vertical coordinate. */
        public val endY: Double = canonicalGlyphCoordinate(endY)

        /** Creates a command from integral design-unit coordinates. */
        public constructor(
            control1X: Int,
            control1Y: Int,
            control2X: Int,
            control2Y: Int,
            endX: Int,
            endY: Int,
        ) : this(
            control1X.toDouble(),
            control1Y.toDouble(),
            control2X.toDouble(),
            control2Y.toDouble(),
            endX.toDouble(),
            endY.toDouble(),
        )

        /** Copies this command while revalidating and canonicalizing coordinates. */
        public fun copy(
            control1X: Double = this.control1X,
            control1Y: Double = this.control1Y,
            control2X: Double = this.control2X,
            control2Y: Double = this.control2Y,
            endX: Double = this.endX,
            endY: Double = this.endY,
        ): CubicTo = CubicTo(control1X, control1Y, control2X, control2Y, endX, endY)

        /** Returns the first control-point horizontal coordinate for destructuring. */
        public operator fun component1(): Double = control1X
        /** Returns the first control-point vertical coordinate for destructuring. */
        public operator fun component2(): Double = control1Y
        /** Returns the second control-point horizontal coordinate for destructuring. */
        public operator fun component3(): Double = control2X
        /** Returns the second control-point vertical coordinate for destructuring. */
        public operator fun component4(): Double = control2Y
        /** Returns the end-point horizontal coordinate for destructuring. */
        public operator fun component5(): Double = endX
        /** Returns the end-point vertical coordinate for destructuring. */
        public operator fun component6(): Double = endY

        override fun equals(other: Any?): Boolean = other is CubicTo &&
            control1X == other.control1X && control1Y == other.control1Y &&
            control2X == other.control2X && control2Y == other.control2Y &&
            endX == other.endX && endY == other.endY

        override fun hashCode(): Int {
            var result = control1X.hashCode()
            result = 31 * result + control1Y.hashCode()
            result = 31 * result + control2X.hashCode()
            result = 31 * result + control2Y.hashCode()
            result = 31 * result + endX.hashCode()
            result = 31 * result + endY.hashCode()
            return result
        }

        override fun toString(): String =
            "CubicTo(control1X=$control1X, control1Y=$control1Y, control2X=$control2X, " +
                "control2Y=$control2Y, endX=$endX, endY=$endY)"
    }

    /** Closes the current contour. */
    public data object Close : GlyphOutlineCommand
}

/** Reference to a component glyph and its transform. */
public data class GlyphComponentReference(
    /** Referenced glyph identifier. */
    public val glyphId: Int,
    /** Transform applied to the component. */
    public val transform: GlyphComponentTransform,
) {
    init {
        require(glyphId >= 0) { "Component glyphId must be non-negative." }
    }
}

/**
 * Two-dimensional affine transform for a composite glyph component.
 *
 * Translation values are finite, preserve valid fractions, and canonicalize
 * negative zero to positive zero. Matrix coefficients use signed F2DOT14
 * design-space units.
 */
public class GlyphComponentTransform(
    /** Horizontal translation in design units, preserving fractions. */
    translationX: Double,
    /** Vertical translation in design units, preserving fractions. */
    translationY: Double,
    /** F2DOT14 horizontal-to-horizontal scale. */
    public val xxF2Dot14: Int = 16_384,
    /** F2DOT14 horizontal-to-vertical shear. */
    public val yxF2Dot14: Int = 0,
    /** F2DOT14 vertical-to-horizontal shear. */
    public val xyF2Dot14: Int = 0,
    /** F2DOT14 vertical-to-vertical scale. */
    public val yyF2Dot14: Int = 16_384,
) {
    /** Canonical finite horizontal translation. */
    public val translationX: Double = canonicalGlyphCoordinate(translationX)
    /** Canonical finite vertical translation. */
    public val translationY: Double = canonicalGlyphCoordinate(translationY)

    /** Creates a transform from integral design-unit translations. */
    public constructor(
        translationX: Int,
        translationY: Int,
        xxF2Dot14: Int = 16_384,
        yxF2Dot14: Int = 0,
        xyF2Dot14: Int = 0,
        yyF2Dot14: Int = 16_384,
    ) : this(
        translationX.toDouble(),
        translationY.toDouble(),
        xxF2Dot14,
        yxF2Dot14,
        xyF2Dot14,
        yyF2Dot14,
    )

    /** Copies this transform while revalidating and canonicalizing translations. */
    public fun copy(
        translationX: Double = this.translationX,
        translationY: Double = this.translationY,
        xxF2Dot14: Int = this.xxF2Dot14,
        yxF2Dot14: Int = this.yxF2Dot14,
        xyF2Dot14: Int = this.xyF2Dot14,
        yyF2Dot14: Int = this.yyF2Dot14,
    ): GlyphComponentTransform = GlyphComponentTransform(
        translationX,
        translationY,
        xxF2Dot14,
        yxF2Dot14,
        xyF2Dot14,
        yyF2Dot14,
    )

    /** Returns the horizontal translation for destructuring. */
    public operator fun component1(): Double = translationX
    /** Returns the vertical translation for destructuring. */
    public operator fun component2(): Double = translationY
    /** Returns the horizontal scale matrix element for destructuring. */
    public operator fun component3(): Int = xxF2Dot14
    /** Returns the first shear matrix element for destructuring. */
    public operator fun component4(): Int = yxF2Dot14
    /** Returns the second shear matrix element for destructuring. */
    public operator fun component5(): Int = xyF2Dot14
    /** Returns the vertical scale matrix element for destructuring. */
    public operator fun component6(): Int = yyF2Dot14

    override fun equals(other: Any?): Boolean = other is GlyphComponentTransform &&
        translationX == other.translationX && translationY == other.translationY &&
        xxF2Dot14 == other.xxF2Dot14 && yxF2Dot14 == other.yxF2Dot14 &&
        xyF2Dot14 == other.xyF2Dot14 && yyF2Dot14 == other.yyF2Dot14

    override fun hashCode(): Int {
        var result = translationX.hashCode()
        result = 31 * result + translationY.hashCode()
        result = 31 * result + xxF2Dot14
        result = 31 * result + yxF2Dot14
        result = 31 * result + xyF2Dot14
        result = 31 * result + yyF2Dot14
        return result
    }

    override fun toString(): String =
        "GlyphComponentTransform(translationX=$translationX, translationY=$translationY, " +
            "xxF2Dot14=$xxF2Dot14, yxF2Dot14=$yxF2Dot14, xyF2Dot14=$xyF2Dot14, yyF2Dot14=$yyF2Dot14)"
}

/** Resource limits attached to a materialized outline. */
public data class GlyphOutlineLimits(
    /** Maximum materialized byte count. */
    public val maxBytes: Int,
    /** Maximum contour count. */
    public val maxContours: Int,
    /** Maximum point count. */
    public val maxPoints: Int,
    /** Maximum composite depth. */
    public val maxCompositeDepth: Int,
    /** Maximum component count. */
    public val maxCompositeComponents: Int,
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive." }
        require(maxContours > 0) { "maxContours must be positive." }
        require(maxPoints > 0) { "maxPoints must be positive." }
        require(maxCompositeDepth > 0) { "maxCompositeDepth must be positive." }
        require(maxCompositeComponents > 0) { "maxCompositeComponents must be positive." }
    }

    /** Compatibility and factory values for outline limits. */
    public companion object {
        /** Unlimited limits used by the legacy constructor. */
        public val compatibility: GlyphOutlineLimits = GlyphOutlineLimits(
            maxBytes = Int.MAX_VALUE,
            maxContours = Int.MAX_VALUE,
            maxPoints = Int.MAX_VALUE,
            maxCompositeDepth = Int.MAX_VALUE,
            maxCompositeComponents = Int.MAX_VALUE,
        )
    }
}

/** Converts public access requirements to the outline limits used by the scaler. */
public fun OutlineProfile.toGlyphOutlineLimits(): GlyphOutlineLimits =
    GlyphOutlineLimits(
        maxBytes = maxBytes,
        maxContours = maxContours,
        maxPoints = maxPoints,
        maxCompositeDepth = maxCompositeDepth,
        maxCompositeComponents = maxCompositeComponents,
    )

private fun List<GlyphOutlineIR.Command>.toLegacyContours(): List<GlyphContour> {
    if (isEmpty()) return emptyList()
    val contours = mutableListOf<GlyphContour>()
    var current = mutableListOf<GlyphOutlineCommand>()
    for (command in this) {
        val contourCommand = command.toContourCommand()
        if (contourCommand is GlyphOutlineCommand.MoveTo && current.isNotEmpty()) {
            require(current.last() is GlyphOutlineCommand.Close) { "Each legacy contour must end with Close." }
            contours += GlyphContour(current)
            current = mutableListOf()
        }
        current += contourCommand
        if (contourCommand is GlyphOutlineCommand.Close) {
            contours += GlyphContour(current)
            current = mutableListOf()
        }
    }
    require(current.isEmpty()) { "Legacy outline commands must end with Close." }
    return contours
}

private fun GlyphOutlineIR.Command.pointContribution(): Int =
    when (this) {
        is GlyphOutlineIR.Command.MoveTo,
        is GlyphOutlineIR.Command.LineTo -> 1
        is GlyphOutlineIR.Command.QuadraticTo -> 2
        is GlyphOutlineIR.Command.CubicTo -> 3
        GlyphOutlineIR.Command.Close -> 0
    }

private fun GlyphOutlineIR.Command.toContourCommand(): GlyphOutlineCommand =
    when (this) {
        is GlyphOutlineIR.Command.MoveTo -> GlyphOutlineCommand.MoveTo(x, y)
        is GlyphOutlineIR.Command.LineTo -> GlyphOutlineCommand.LineTo(x, y)
        is GlyphOutlineIR.Command.QuadraticTo ->
            GlyphOutlineCommand.QuadraticTo(controlX, controlY, endX, endY)
        is GlyphOutlineIR.Command.CubicTo ->
            GlyphOutlineCommand.CubicTo(control1X, control1Y, control2X, control2Y, endX, endY)
        GlyphOutlineIR.Command.Close -> GlyphOutlineCommand.Close
    }

private fun GlyphOutlineCommand.toLegacyCommand(): GlyphOutlineIR.Command =
    when (this) {
        is GlyphOutlineCommand.MoveTo -> GlyphOutlineIR.Command.MoveTo(x, y)
        is GlyphOutlineCommand.LineTo -> GlyphOutlineIR.Command.LineTo(x, y)
        is GlyphOutlineCommand.QuadraticTo ->
            GlyphOutlineIR.Command.QuadraticTo(controlX, controlY, endX, endY)
        is GlyphOutlineCommand.CubicTo ->
            GlyphOutlineIR.Command.CubicTo(control1X, control1Y, control2X, control2Y, endX, endY)
        GlyphOutlineCommand.Close -> GlyphOutlineIR.Command.Close
    }

/** Returns the canonical finite representation used by all public glyph coordinates. */
internal fun canonicalGlyphCoordinate(value: Double): Double {
    require(value.isFinite()) { "Glyph coordinates must be finite." }
    return if (value == 0.0) 0.0 else value
}

private fun <Value> unsupportedContractOperation(message: String): FontOperationResult<Value> {
    val error = FontError.UnsupportedRepresentationProfile(message)
    return FontOperationResult.Failure(error, listOf(error.toDiagnostic()))
}

private fun unsupportedOpenTypeDataOperation(): FontOperationResult<OpenTypeFontData> {
    val error = FontError.FontDataFailure(
        code = "font.open-type-data-unavailable",
        message = "This font instance cannot provide isolated OpenType bytes.",
        location = FontDiagnosticLocation.Source,
    )
    return FontOperationResult.Failure(error, listOf(error.toDiagnostic()))
}
