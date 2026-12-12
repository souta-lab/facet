package org.soutalab.facet.vulkan;

/**
 * Holds the live terrain backend so the Mixins that replace Minecraft's GL drawing can reach it.
 * <p>
 * The backend installs itself when it is created and clears the holder when it is deleted. When the holder is empty
 * (no Vulkan backend, or it failed to initialise) the Mixins do nothing and vanilla keeps drawing through GL, which
 * is the fail-safe the compatibility layer relies on.
 */
public final class FacetBackends {
    private static volatile FacetBackend current;

    private FacetBackends() {
    }

    /** {@return the live backend, or {@code null} when there is none} */
    public static FacetBackend current() {
        return current;
    }

    /**
     * {@return the live backend in its submit role, or {@code null} when there is none} - the door the frontend's
     * submit seats use (stage 8, S8-g). The holder stays this one class; the submit role gets its own accessor so
     * a seat reaches the offer entry directly, without re-discovering the receiver through the general door and a
     * concrete-type test at every submission.
     */
    public static FacetBackend submitBackend() {
        return current;
    }

    /**
     * Texture uploads announced while no backend existed yet.
     * <p>
     * The menu's panorama PNGs load very early - before the terrain backend is created - and the upload hook's
     * {@code FacetBackends.current() != null} guard silently dropped their announcements, with nothing to replay
     * them later. Measured: {@code announceImage} never fired for the panorama's texture ids while
     * {@code forgetTexture} did, so the reused name kept the splash logo's white fill and the panorama sampled white.
     * A bounded pending list is what makes the early-load window safe: the announcement is kept here and handed to the
     * backend the moment it installs.
     */
    private static final java.util.List<Object[]> PENDING_TEXTURE_UPLOADS =
            java.util.Collections.synchronizedList(new java.util.ArrayList<Object[]>());
    private static final int PENDING_UPLOAD_LIMIT = 64;
    private static long pendingTextureUploadsDropped;

    /** Keeps an announcement that arrived before a backend existed, up to a bound. */
    public static void notePendingTextureUpload(int glTextureId, Object image) {
        if (image == null) {
            return;
        }
        synchronized (PENDING_TEXTURE_UPLOADS) {
            if (PENDING_TEXTURE_UPLOADS.size() >= PENDING_UPLOAD_LIMIT) {
                pendingTextureUploadsDropped++;
                return;
            }
            // Stamped with the name's lease generation: this list outlives the announcement by
            // design, and a name deleted and generated again before a backend installs is a
            // different texture - replaying the previous owner's pixels into it is the aliasing
            // the stamp refuses at install time.
            PENDING_TEXTURE_UPLOADS.add(new Object[] { Integer.valueOf(glTextureId), image,
                    Integer.valueOf(GlsmNameLedger.current().leaseGeneration(glTextureId)) });
        }
    }

    /** {@return how many early announcements were kept, and how many were dropped by the bound}. */
    public static String pendingTextureUploadSummary() {
        synchronized (PENDING_TEXTURE_UPLOADS) {
            return "pendingTextureUploads=" + PENDING_TEXTURE_UPLOADS.size()
                    + " dropped=" + pendingTextureUploadsDropped;
        }
    }

    public static void install(FacetBackend backend) {
        current = backend;
        if (backend == null) {
            return;
        }
        // Replay what arrived before this backend existed, so a name that was filled early keeps its own content
        // rather than whatever the previous user of that GL name left behind.
        Object[][] pending;
        synchronized (PENDING_TEXTURE_UPLOADS) {
            pending = PENDING_TEXTURE_UPLOADS.toArray(new Object[0][]);
            PENDING_TEXTURE_UPLOADS.clear();
        }
        for (Object[] entry : pending) {
            // The whole per-entry read sits inside the guard: the list was already cleared
            // above, so a malformed entry (a stamp that is not an Integer, a missing name)
            // must count as dropped and let the remaining entries replay, not abort the
            // replay of everything after it.
            try {
                int glTextureId = ((Integer) entry[0]).intValue();
                if (entry.length > 2 && ((Integer) entry[2]).intValue()
                        != GlsmNameLedger.current().leaseGeneration(glTextureId)) {
                    // The name moved to a new lease while the announcement waited: these pixels
                    // belong to the previous owner of the integer, not to the texture now under it.
                    pendingTextureUploadsDropped++;
                    continue;
                }
                try {
                    backend.announceTextureUpload(glTextureId,
                            (java.awt.image.BufferedImage) entry[1]);
                } catch (Throwable ignored) {
                    // An announcement must never break backend installation; the mirror simply keeps what it had.
                }
            } catch (Throwable malformed) {
                pendingTextureUploadsDropped++;
            }
        }
    }
}
