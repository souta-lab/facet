package org.soutalab.facet.glcompat.states;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

/**
 * Immutable client-side pixel store state covering both the pack and the unpack families of
 * {@code glPixelStore} parameters. Both families share the same fields and are distinguished only by
 * the pname family, which {@link #isPack(int)} classifies and {@link #applyDiff} maps back to the
 * matching pack or unpack pname.
 */
public record PixelStoreState(int alignment, int rowLength, int skipRows, int skipPixels,
                              int imageHeight, int skipImages, boolean swapBytes, boolean lsbFirst) {

    public PixelStoreState {
        // with() refuses an alignment outside 1/2/4/8 and any negative
        // remaining integer parameter, leaving the tracked state
        // untouched, but a directly built state froze those same values
        // unchecked: applyDiff would then issue them to the driver as a
        // glPixelStorei the tracked state claims is in effect. Refuse
        // them where the state freezes, by the same names with() uses.
        if (alignment != 1 && alignment != 2 && alignment != 4 && alignment != 8) {
            throw new IllegalArgumentException("alignment must be 1, 2, 4 or 8: " + alignment);
        }
        if (rowLength < 0) {
            throw new IllegalArgumentException("rowLength must not be negative: " + rowLength);
        }
        if (skipRows < 0) {
            throw new IllegalArgumentException("skipRows must not be negative: " + skipRows);
        }
        if (skipPixels < 0) {
            throw new IllegalArgumentException("skipPixels must not be negative: " + skipPixels);
        }
        if (imageHeight < 0) {
            throw new IllegalArgumentException("imageHeight must not be negative: " + imageHeight);
        }
        if (skipImages < 0) {
            throw new IllegalArgumentException("skipImages must not be negative: " + skipImages);
        }
    }

    /** The state a freshly created GL context starts in: alignment 4, every other parameter off or zero. */
    public static final PixelStoreState DEFAULT =
        new PixelStoreState(4, 0, 0, 0, 0, 0, false, false);

    private static final Logger LOGGER = LogManager.getLogger("GLSM");

    /**
     * Pnames whose rejection has already been warned about. Only the twelve integer
     * pnames in {@link #with} can reach a rejection, so this set is bounded; a caller
     * repeating an invalid {@code glPixelStorei} per upload warns once per pname (first
     * example logged) instead of spamming the log, while every call still leaves the
     * tracked state unchanged exactly as before.
     */
    private static final java.util.Set<Integer> REJECTION_WARNED =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    public boolean isDefault() {
        return DEFAULT.equals(this);
    }

    /**
     * Classifies a pixel store pname as belonging to the pack family. Anything else, including
     * unpack pnames and unknown pnames, is not a pack pname.
     */
    public static boolean isPack(int pname) {
        // A switch over the eight pack pnames, the same shape with() already
        // classifies by: the previous Set<Integer> membership test boxed the
        // pname and hash-probed on every glPixelStorei, which texture
        // uploads issue per upload. Answers are unchanged - the eight pack
        // pnames are pack, unpack and unknown pnames are not.
        return switch (pname) {
            case GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                 GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                 GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST -> true;
            default -> false;
        };
    }

    /**
     * Returns the state after applying one {@code glPixelStorei} call. Both the pack and the unpack
     * pnames of a field update the same field, so the resulting state can be reused as the delta
     * source and target of {@link #applyDiff}.
     *
     * <p>Returns {@code this} when the value is already in effect or rejected: alignment must be 1, 2,
     * 4 or 8, and every remaining integer parameter must be non-negative. A rejected value is logged
     * once per pname and leaves the tracked state untouched; the {@code glPixelStorei} call still reaches the driver,
     * which reports the matching error. Unknown pnames are ignored.
     */
    public PixelStoreState with(int pname, int param) {
        return switch (pname) {
            case GL11.GL_UNPACK_ALIGNMENT, GL11.GL_PACK_ALIGNMENT ->
                replaceInt(alignment, pname, param, !(param != 1 && param != 2 && param != 4 && param != 8), "alignment must be 1, 2, 4 or 8",
                        () -> new PixelStoreState(param, rowLength, skipRows, skipPixels, imageHeight, skipImages, swapBytes, lsbFirst));
            case GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_PACK_ROW_LENGTH ->
                replaceInt(rowLength, pname, param, !(param < 0), "row length must be non-negative",
                        () -> new PixelStoreState(alignment, param, skipRows, skipPixels, imageHeight, skipImages, swapBytes, lsbFirst));
            case GL11.GL_UNPACK_SKIP_ROWS, GL11.GL_PACK_SKIP_ROWS ->
                replaceInt(skipRows, pname, param, !(param < 0), "skip rows must be non-negative",
                        () -> new PixelStoreState(alignment, rowLength, param, skipPixels, imageHeight, skipImages, swapBytes, lsbFirst));
            case GL11.GL_UNPACK_SKIP_PIXELS, GL11.GL_PACK_SKIP_PIXELS ->
                replaceInt(skipPixels, pname, param, !(param < 0), "skip pixels must be non-negative",
                        () -> new PixelStoreState(alignment, rowLength, skipRows, param, imageHeight, skipImages, swapBytes, lsbFirst));
            case GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_PACK_IMAGE_HEIGHT ->
                replaceInt(imageHeight, pname, param, !(param < 0), "image height must be non-negative",
                        () -> new PixelStoreState(alignment, rowLength, skipRows, skipPixels, param, skipImages, swapBytes, lsbFirst));
            case GL12.GL_UNPACK_SKIP_IMAGES, GL12.GL_PACK_SKIP_IMAGES ->
                replaceInt(skipImages, pname, param, !(param < 0), "skip images must be non-negative",
                        () -> new PixelStoreState(alignment, rowLength, skipRows, skipPixels, imageHeight, param, swapBytes, lsbFirst));
            case GL11.GL_UNPACK_SWAP_BYTES, GL11.GL_PACK_SWAP_BYTES ->
                replaceBool(swapBytes, param,
                        () -> new PixelStoreState(alignment, rowLength, skipRows, skipPixels, imageHeight, skipImages, param != 0, lsbFirst));
            case GL11.GL_UNPACK_LSB_FIRST, GL11.GL_PACK_LSB_FIRST ->
                replaceBool(lsbFirst, param,
                        () -> new PixelStoreState(alignment, rowLength, skipRows, skipPixels, imageHeight, skipImages, swapBytes, param != 0));
            default -> this;
        };
    }

    private PixelStoreState replaceInt(int current, int pname, int param, boolean valid, String requirement,
                                       java.util.function.Supplier<PixelStoreState> replacement) {
        if (param == current) {
            return this;
        }
        if (!valid) {
            reject(pname, param, requirement);
            return this;
        }
        return replacement.get();
    }

    private PixelStoreState replaceBool(boolean current, int param,
                                        java.util.function.Supplier<PixelStoreState> replacement) {
        return (param != 0) == current ? this : replacement.get();
    }

    private static void reject(int pname, int param, String requirement) {
        if (rejectionWarnOnce(pname)) {
            LOGGER.warn("glPixelStorei(0x{}, {}) keeps the tracked pixel store state unchanged: {}"
                            + " (further rejections for this pname are not warned)",
                    Integer.toHexString(pname), param, requirement);
        }
    }

    /** Whether this pname's rejection still owes its one warning; marks it warned. */
    static boolean rejectionWarnOnce(int pname) {
        return REJECTION_WARNED.add(pname);
    }

    /** Clears the warned-pname set. For tests only. */
    static void resetRejectionWarningsForTest() {
        REJECTION_WARNED.clear();
    }

    /**
     * Issues only the {@code glPixelStorei} calls needed to turn {@code from} into {@code to}, using
     * the pack pnames when {@code pack} is set and the unpack pnames otherwise.
     */
    public static void applyDiff(PixelStoreState from, PixelStoreState to, boolean pack) {
        if (from == to) return;
        diffInt(from.alignment, to.alignment, pack, GL11.GL_PACK_ALIGNMENT, GL11.GL_UNPACK_ALIGNMENT);
        diffInt(from.rowLength, to.rowLength, pack, GL11.GL_PACK_ROW_LENGTH, GL11.GL_UNPACK_ROW_LENGTH);
        diffInt(from.skipRows, to.skipRows, pack, GL11.GL_PACK_SKIP_ROWS, GL11.GL_UNPACK_SKIP_ROWS);
        diffInt(from.skipPixels, to.skipPixels, pack, GL11.GL_PACK_SKIP_PIXELS, GL11.GL_UNPACK_SKIP_PIXELS);
        diffInt(from.imageHeight, to.imageHeight, pack, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_UNPACK_IMAGE_HEIGHT);
        diffInt(from.skipImages, to.skipImages, pack, GL12.GL_PACK_SKIP_IMAGES, GL12.GL_UNPACK_SKIP_IMAGES);
        diffBool(from.swapBytes, to.swapBytes, pack, GL11.GL_PACK_SWAP_BYTES, GL11.GL_UNPACK_SWAP_BYTES);
        diffBool(from.lsbFirst, to.lsbFirst, pack, GL11.GL_PACK_LSB_FIRST, GL11.GL_UNPACK_LSB_FIRST);
    }

    private static void diffInt(int from, int to, boolean pack, int packPname, int unpackPname) {
        if (from != to) {
            EXECUTOR.pixelStorei(pack ? packPname : unpackPname, to);
        }
    }

    private static void diffBool(boolean from, boolean to, boolean pack, int packPname, int unpackPname) {
        if (from != to) {
            EXECUTOR.pixelStorei(pack ? packPname : unpackPname, to ? 1 : 0);
        }
    }
}
