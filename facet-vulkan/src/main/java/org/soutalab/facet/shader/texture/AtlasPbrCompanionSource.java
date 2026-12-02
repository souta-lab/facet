/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 * Adapted natively for Facet Vulkan 1.3 (MC/GLSM-free).
 */
package org.soutalab.facet.shader.texture;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Where the block atlas's PBR companions ({@code normals} / {@code specular}) wait between
 * their composition and their upload: the game side composes the two companion canvases at
 * atlas stitch time - the one moment the sprite list, the sprite rectangles and the resource
 * manager are all in hand - and offers them here; the backend takes the offer at the atlas
 * mirror's own establishment seat and uploads the levels into the textures the pack frame
 * environment then answers the two names with.
 * <p>
 * The offer is keyed to the atlas it was composed from (its GL texture name and extent):
 * companions are a per-atlas layout, so an offer composed for one stitch must never be
 * sampled as another atlas's companions. An offer whose every sprite lacked one companion
 * kind carries {@code null} levels for that kind - the seat for that name stays empty and
 * the executor's constant default answers it, exactly as it did before any supply existed.
 * An offer is published for every stitch of the block atlas, including one that found no
 * companions at all: a resource reload that removes a PBR pack must retire the previous
 * stitch's supply, and the empty offer is what retires it.
 * <p>
 * Levels are the composer's own per-sprite mip chain (levels {@code 0..depth-1}, RGBA8,
 * tightly packed rows), composed with the LabPBR mip semantics the texture model already
 * carries - never a whole-atlas average, which would bleed one sprite's material into its
 * neighbours' levels exactly as it would for colour.
 * <p>
 * An offer carries two lifetimes that must not be confused. The <b>supply metadata</b>
 * (which atlas, which extent, which companion kinds, how many sprites, which generation)
 * lives until the next stitch replaces the offer: the pack compiler reads it to define
 * {@code MC_NORMAL_MAP} / {@code MC_SPECULAR_MAP}, the backend's pairing check reads it,
 * and the verify summary prints it. The <b>upload payload</b> (the two {@code byte[][]}
 * level pyramids, up to a few hundred megabytes on a large atlas) is one-shot staging:
 * its life ends at the first upload into the backend's own textures, after which the
 * VRAM side owns the supply and the host copy is dead weight. The backend therefore
 * releases the payload at its establishment seat ({@link #releasePayloads(long)} on
 * success, {@link #retireFailedOffer(long)} on failure), keyed by generation so a late
 * release can never destroy a newer stitch's offer.
 */
public final class AtlasPbrCompanionSource {

    /**
     * One stitch's composed companions.
     *
     * @param atlasTextureId the GL texture name of the atlas these companions belong to
     * @param width          the atlas extent the canvases were composed at
     * @param height         the atlas extent the canvases were composed at
     * @param normalsLevels  per-level RGBA8 canvases of the {@code _n} companions, or
     *                       {@code null} when no sprite carried one
     * @param normalsSprites how many sprites carried a {@code _n} companion
     * @param specularLevels per-level RGBA8 canvases of the {@code _s} companions, or
     *                       {@code null} when no sprite carried one
     * @param specularSprites how many sprites carried a {@code _s} companion
     * @param generation     a process-wide sequence number: two offers are the same supply
     *                       only when their generations are equal
     * @param hasNormals     whether any sprite carried a {@code _n} companion. A supply
     *                       fact, recorded at offer time: it survives the payload's
     *                       release, because the uploaded textures keep the supply real
     *                       after the host copy is gone. Only a failed upload retires it
     * @param hasSpecular    whether any sprite carried a {@code _s} companion (same
     *                       lifetime rule as {@code hasNormals})
     * @param payloadConsumed whether the upload payload's one-shot life is over: the
     *                       levels were uploaded (or the upload failed and the offer was
     *                       retired), so {@code normalsLevels} / {@code specularLevels}
     *                       are {@code null} and only the metadata remains
     */
    public record Companions(int atlasTextureId, int width, int height,
                             byte[][] normalsLevels, int normalsSprites,
                             byte[][] specularLevels, int specularSprites,
                             long generation,
                             boolean hasNormals, boolean hasSpecular,
                             boolean payloadConsumed) {

        /**
         * This offer with its upload payload released and its supply metadata intact:
         * the state after a successful upload, when the backend's textures own the
         * supply and the host pyramids are dead copies.
         */
        Companions withoutPayloads() {
            return new Companions(atlasTextureId, width, height,
                    null, normalsSprites, null, specularSprites, generation,
                    hasNormals, hasSpecular, true);
        }

        /**
         * This offer retired after a failed upload: the payload is released and the
         * supply facts fall with it, because no GPU texture holds the companions -
         * leaving {@code hasNormals} / {@code hasSpecular} set would let the pack
         * compiler define {@code MC_NORMAL_MAP} / {@code MC_SPECULAR_MAP} for a supply
         * that does not exist.
         */
        Companions retiredAfterFailedUpload() {
            return new Companions(atlasTextureId, width, height,
                    null, normalsSprites, null, specularSprites, generation,
                    false, false, true);
        }
    }

    private static final AtomicLong GENERATIONS = new AtomicLong();
    private static final AtomicLong OFFERS = new AtomicLong();
    private static final AtomicReference<Companions> CURRENT = new AtomicReference<>();
    /**
     * R-351: when the block atlas stitches while no shader pack is active, composition
     * is deferred into this one-shot callback so pack-OFF startups pay zero PBR PNG decode
     * or mip-pyramid heap cost. Activating a pack invokes {@link #materializeIfDeferred()}
     * before compilation so {@code MC_NORMAL_MAP} / {@code MC_SPECULAR_MAP} and the upload
     * payload are ready on demand.
     */
    private static final AtomicReference<Runnable> DEFERRED_COMPOSER = new AtomicReference<>();

    private AtlasPbrCompanionSource() {
    }

    /** Publishes one stitch's composed companions, replacing any previous stitch's. */
    public static void offer(int atlasTextureId, int width, int height,
                             byte[][] normalsLevels, int normalsSprites,
                             byte[][] specularLevels, int specularSprites) {
        DEFERRED_COMPOSER.set(null);
        CURRENT.set(new Companions(atlasTextureId, width, height,
                normalsLevels, normalsSprites, specularLevels, specularSprites,
                GENERATIONS.incrementAndGet(),
                normalsLevels != null, specularLevels != null, false));
        OFFERS.incrementAndGet();
    }

    /** Registers a deferred stitch-time composer to run on demand when a pack activates (R-351). */
    public static void registerDeferredComposer(Runnable composer) {
        DEFERRED_COMPOSER.set(composer);
    }

    /** Runs and clears any pending deferred PBR companion composer (R-351). */
    public static void materializeIfDeferred() {
        Runnable pending = DEFERRED_COMPOSER.getAndSet(null);
        if (pending != null) {
            pending.run();
        }
    }

    /** Whether a stitch-time PBR companion composition is currently deferred (R-351). */
    public static boolean hasDeferredComposer() {
        return DEFERRED_COMPOSER.get() != null;
    }

    /** The latest stitch's companions, or {@code null} when no stitch has offered any. */
    public static Companions current() {
        return CURRENT.get();
    }

    /** Drops the current supply (the state before the first stitch, and the test reset). */
    public static void clear() {
        DEFERRED_COMPOSER.set(null);
        CURRENT.set(null);
    }

    /**
     * Releases the upload payload of the offer with the given generation after its
     * successful upload into the backend's textures: the current offer is replaced by
     * its metadata-only form (levels {@code null}, {@code payloadConsumed} set, supply
     * facts untouched), so the host pyramids become garbage while every metadata
     * consumer - the pairing check, the pack compiler's macros, the verify summary -
     * keeps reading the same supply.
     * <p>
     * The release is generation-keyed and compare-and-set: it lands only while the
     * current offer is still the one that was uploaded and its payload is still live.
     * A newer stitch's offer, an already-consumed offer, and a retired offer are all
     * left untouched.
     *
     * @return whether this call performed the release
     */
    public static boolean releasePayloads(long generation) {
        while (true) {
            Companions offer = CURRENT.get();
            if (offer == null || offer.generation() != generation || offer.payloadConsumed()) {
                return false;
            }
            if (CURRENT.compareAndSet(offer, offer.withoutPayloads())) {
                return true;
            }
        }
    }

    /**
     * Retires the offer with the given generation after its upload failed: the payload
     * is released (an unuploadable pyramid is not kept for the establishment cadence's
     * retries) and the supply facts fall to {@code false} with it, matching the GPU
     * side, where the failed establishment dropped the companion textures. Same
     * generation-keyed compare-and-set discipline as {@link #releasePayloads(long)}:
     * a newer offer and an already-consumed offer are left untouched, so a failure
     * recorded late can never falsify a supply that did upload.
     *
     * @return whether this call performed the retirement
     */
    public static boolean retireFailedOffer(long generation) {
        while (true) {
            Companions offer = CURRENT.get();
            if (offer == null || offer.generation() != generation || offer.payloadConsumed()) {
                return false;
            }
            if (CURRENT.compareAndSet(offer, offer.retiredAfterFailedUpload())) {
                return true;
            }
        }
    }

    /** How many offers have been published in this process. */
    public static long offers() {
        return OFFERS.get();
    }

    /**
     * The supply as one verify-summary token: which atlas the current offer belongs to and
     * how many sprites carried each companion kind, or {@code none} before the first offer.
     * Exposure only - no reading feeds back into the supply.
     */
    public static String supplySummary() {
        Companions offer = CURRENT.get();
        if (offer == null) {
            return "none";
        }
        return "atlas=" + offer.atlasTextureId()
                + " normals=" + (offer.hasNormals() ? offer.normalsSprites() + "sprites" : "none")
                + " specular=" + (offer.hasSpecular() ? offer.specularSprites() + "sprites" : "none")
                + " offers=" + OFFERS.get();
    }
}
