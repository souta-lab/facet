package org.soutalab.facet.vulkan;

import java.util.HashMap;
import java.util.Map;

import org.soutalab.facet.vulkan.bindless.BindlessTextureBinding;
import org.soutalab.facet.vulkan.bindless.BindlessTextureTable;

import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11.glGetTexLevelParameteri;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Mirrors the OpenGL textures Minecraft binds into Vulkan images, keyed by their GL name.
 * <p>
 * The immediate path needs whatever texture the drawing state has bound - the block atlas for terrain-adjacent
 * geometry, a particle sheet, a GUI texture, a mod's own texture - and the only thing the state can observe is the GL
 * name from {@code GlStateManager.bindTexture}. This registry turns that name into a Vulkan image on first use, using
 * the same level-0 readback the terrain atlas goes through, and reuses it afterwards.
 * <p>
 * Under the GL stub there is no readback to take: the pixels of this process are the ones the game itself announced -
 * a whole {@code BufferedImage} through {@link #announceImage}, a patch through {@link #announceFullPixels} - and the
 * uploads the stub captured for the texture. Those are the sources every decision point below falls back to, in that
 * order, and a mirror neither of them can supply is left content-less (never filled from a readback that cannot deliver)
 * so the sampling side refuses it. {@link #filledFromAnnouncement()}, {@link #filledFromCapture()} and
 * {@link #readbacksSkippedWithoutContent()} count the three outcomes.
 * <p>
 * Honest limitation, stated rather than hidden: an entry is uploaded once. A texture whose contents change afterwards
 * (an animated atlas, a dynamic framebuffer texture, a mod writing into its own texture) keeps the first mirror until
 * the registry is told to refresh it. {@link #invalidate(int)} exists for that, and the refresh policy belongs with
 * the texture-animation work in the plan's stage 4.
 * <p>
 * Threading: render thread only, which is where both the GL binds and the uploads happen.
 */
public final class VulkanTextureRegistry {

    /**
     * The texture capture store this registry owns: the single seat for texture level parameters, upload
     * serials and epochs, pending patches and recorded pixels (S3-b E5 seat B; Neon E4 ruling section 1.3).
     * Static because the capture entrance is installed before any backend - and so any registry - exists,
     * while the store's lifetime is the GL context's; the registry class is the owning seat either way, and
     * every registry instance answers texture-metadata questions from this store.
     */
    private static final TextureCaptureStore CAPTURE_STORE = new TextureCaptureStore();

    /** The capture store every registry instance owns its texture answers through. */
    public static TextureCaptureStore captureStore() {
        return CAPTURE_STORE;
    }

    /**
     * Whether the skip decision above is logged; set with the mirror dump, which asks the same
     * question of pixels. The gate is the mirror-dump family's one formula -
     * {@link VulkanGlTexture#mirrorDumpConfigured()}, the property's value set and non-empty - not a
     * second read of the property with its own semantics (bughunt 09-03).
     */
    private static final boolean MIRROR_DUMP_ON = VulkanGlTexture.mirrorDumpConfigured();
    private static int skipDecisionLogs;
    /** One mirrored texture: the Vulkan image plus the GL name and size it was created from. */
    private static final class Entry {
        final int glId;
        // Not final: a full upload may resize the Vulkan image, and a stale size here makes every later patch's bounds and
        // whole-texture check wrong (audit A07). The texture identity stays final.
        int width;
        int height;
        final VulkanGlTexture texture;
        /**
         * The {@link VulkanGlTexture#key()} the bindless slot for this entry was last written with,
         * and whether any write has landed. A mirror rebuilds its sampler (and, on a resize, its
         * view) in place - the record-driven filter confirmation, a reach change - without any
         * registry call, so the slot's standing (view, sampler) pair can fall behind the mirror's
         * current handles while every lifecycle hook stays silent. The stamp is what
         * {@code facet$bindlessRefresh} compares against; see its note.
         */
        long bindlessKey;
        boolean bindlessKeyValid;
        int contentVersion;
        /**
         * The name-lease generation ({@link GlsmNameLedger#leaseGeneration(int)}) this mirror was
         * filed under, stamped at the one installation door ({@code facet$installEntry}). The
         * memo, the retained announcements and the capture store already refuse answers stamped
         * under a previous lease; the entry itself did not, so a delete that never reached
         * {@code forgetTexture} left the previous owner's mirror answering for a recycled name
         * through every bare-name door (#1646). {@code facet$liveEntry} is the check.
         */
        final int leaseGeneration;

        Entry(int glId, int width, int height, VulkanGlTexture texture, int contentVersion,
                int leaseGeneration) {
            this.glId = glId;
            this.width = width;
            this.height = height;
            this.texture = texture;
            this.contentVersion = contentVersion;
            this.leaseGeneration = leaseGeneration;
        }

        /**
         * The pre-lease construction form, kept as a door: an entry built without an
         * explicit stamp is filed under the name's current lease, so the non-creating
         * lookup keeps answering the mirror it holds (#1646 guard scope: the lease
         * refusal applies to entries stamped under a previous lease, not to entries
         * that carry the current one by construction).
         */
        Entry(int glId, int width, int height, VulkanGlTexture texture, int contentVersion) {
            this(glId, width, height, texture, contentVersion,
                    GlsmNameLedger.current().leaseGeneration(glId));
        }
    }

    /** Monotonic per-registry counter stamped into {@link Entry#contentVersion} on creation and every pixel write. */
    private int nextEntryContentVersion = 1;

    private final VulkanContext context;
    /** Copies that took the native GPU blit route, and those the blit refused, with the last reason. */
    private int blitsInto;
    private int blitRefusals;
    private String lastBlitRefusal = "none";
    private boolean blitQueried;
    private boolean blitUnsupported;
    private String blitUnsupportedReason = "unqueried";
    // fastutil rather than a boxed HashMap: the draw path resolves names here on every memo miss (JFR: 20 units a frame).
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Entry> entries =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Entry>();

    /** The last name {@link #get(int)} resolved, with its image; dropped by every mutation of {@code entries}. */
    // A small direct-mapped memo (by GL name) in place of the one-entry memo: offers alternate between a few textures
    // (atlas, font, a mod's tiles) and the single entry missed on every switch - the full lookup was 8% of the offer
    // body's samples on the AMD warm profile. Any table mutation clears the whole memo, as it cleared the one entry.
    private static final int MEMO_SLOTS = 256;
    private final int[] memoTextureIds = facet$emptyMemoIds();
    private final VulkanGlTexture[] memoTextures = new VulkanGlTexture[MEMO_SLOTS];
    private final Entry[] memoEntries = new Entry[MEMO_SLOTS];
    /**
     * Memo hits and misses, so a leg can say whether the table is sized for the frame's live population instead of a
     * reader inferring it from {@code parts[registry]}. A miss is not a lookup: it is the whole {@link #get(int, boolean)}
     * body, including the announcement conversion and the capture probe.
     */
    private long memoHits;
    private long memoMisses;
    /**
     * How many times the memo was cleared whole, and how many times one name's entry was dropped on its own.
     * <p>
     * The two are the question the miss rate asks. Every mutation of {@code entries} used to clear all 256 slots, so a
     * single texture created or forgotten mid-frame threw away every other name's entry and the next lookup of each of
     * them was a full {@link #get(int, boolean)}. A leg that reports {@code drops} against {@code forgets} says whether
     * the misses are the table's own churn or the names' announcements moving.
     */
    private long memoDrops;
    private long memoForgets;
    /**
     * The announcement generation each memo entry was resolved at, so a hit can tell "nothing was announced for this
     * name since" from "an announcement is pending somewhere in the frame". See {@link #get(int)}.
     */
    private final int[] memoAnnouncedGenerations = new int[MEMO_SLOTS];
    /**
     * The name-lease generation ({@link GlsmNameLedger#leaseGeneration(int)}) each memo entry was
     * resolved under. The memo is dropped when this registry forgets a name, but a name can also
     * end its lease through a seat that never reaches {@link #forgetTexture(int)} - and then be
     * generated again for a different texture. Keyed on the bare integer, the memo would answer
     * the new texture's lookups with the previous owner's mirror; the lease stamp is what makes
     * the key (name, lease) instead.
     */
    private final int[] memoLeaseGenerations = new int[MEMO_SLOTS];

    private static int[] facet$emptyMemoIds() {
        int[] ids = new int[MEMO_SLOTS];
        java.util.Arrays.fill(ids, Integer.MIN_VALUE);
        return ids;
    }

    private void facet$dropMemo() {
        this.memoDrops++;
        java.util.Arrays.fill(this.memoTextureIds, Integer.MIN_VALUE);
        java.util.Arrays.fill(this.memoTextures, null);
        if (this.memoEntries != null) java.util.Arrays.fill(this.memoEntries, null);
        java.util.Arrays.fill(this.memoAnnouncedGenerations, 0);
        java.util.Arrays.fill(this.memoLeaseGenerations, 0);
    }

    /**
     * Drops the memo entry for one GL name, which is the only entry a mutation of that name can invalidate.
     * <p>
     * The slot is direct-mapped, so the entry there belongs to this name only when the stored id matches; when another
     * name has taken the slot this name's entry is already gone and there is nothing to clear. The whole-table clear
     * stays for {@link #delete()}, which removes every entry at once.
     */
    private void facet$dropMemoFor(int glTextureId) {
        this.memoForgets++;
        facet$dropMemoEntry(this.memoTextureIds, this.memoTextures, this.memoAnnouncedGenerations,
                this.memoLeaseGenerations, glTextureId);
        if (this.memoEntries != null) {
            int dropSlot = glTextureId & (MEMO_SLOTS - 1);
            if (this.memoTextureIds[dropSlot] == Integer.MIN_VALUE) {
                this.memoEntries[dropSlot] = null;
            }
        }
    }

    /**
     * Clears the memo entry for one name in the three parallel arrays, and says whether there was one.
     * <p>
     * Package-private and static so the rule can be tested without a device: the arrays are the whole state the memo
     * has, and "a mutation of one name must not cost another name its entry" is the property the change rests on.
     *
     * @return whether an entry for this name was present and has been cleared
     */
    static boolean facet$dropMemoEntry(int[] ids, VulkanGlTexture[] textures, int[] generations,
            int[] leaseGenerations, int glTextureId) {
        int slot = glTextureId & (MEMO_SLOTS - 1);
        if (ids[slot] != glTextureId) {
            return false;
        }
        ids[slot] = Integer.MIN_VALUE;
        textures[slot] = null;
        generations[slot] = 0;
        leaseGenerations[slot] = 0;
        return true;
    }

    /**
     * {@return whether a memo entry stamped with {@code stampedLease} still describes the name's
     * current lease}. Package-private and static so the recycled-name rule can be tested without
     * a device, like {@link #facet$dropMemoEntry}.
     */
    static boolean facet$memoLeaseCurrent(int stampedLease, int currentLease) {
        return stampedLease == currentLease;
    }

    /** {@return the memo slot a GL name is direct-mapped to}, for the tests that need a colliding pair. */
    static int facet$memoSlot(int glTextureId) {
        return glTextureId & (MEMO_SLOTS - 1);
    }

    /** {@return the memo's slot count}, so a test can build a colliding name from the real size. */
    static int facet$memoSlots() {
        return MEMO_SLOTS;
    }
    /**
     * Images this registry does not own, published under a GL name so the immediate path can sample them.
     * <p>
     * Kept apart from {@link #entries} on purpose: an entry there is a mirror this registry created and may resize,
     * write, invalidate and destroy, while a published image belongs to the renderer that handed it over - the
     * GL-less off-target colour image the outline chain writes and the game's composite samples by name. Everything
     * that treats an entry as a resource of this class (the uploads, the readback skips, {@code invalidate}, the
     * announce paths, {@code delete()}) must not see these ids, and everything that resolves a bound texture
     * ({@link #get}) must see them first. One map, checked first, is that split.
     */
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<VulkanGlTexture> externalImages =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<VulkanGlTexture>();
    private int externalPublished;
    private int externalRepublishes;
    private int externalUnpublished;
    private int externalSupersededMirrors;
    private int externalRetireLogs;
    /** Invalidations of a published name that were ignored, because its content is live. */
    private int externalInvalidatesIgnored;
    /** GL names whose publication has been named in the log, so a per-frame publish cannot flood it. */
    private final it.unimi.dsi.fastutil.ints.IntOpenHashSet externalLogged =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
    private int mirrorCount;
    private int mirrorDeferredLines;

    /**
     * Bounded deferred-mirror notice: the caller passes the whole reason, because the consequences differ - an
     * attachment arrives from the framebuffer that renders into it, a name with no owner arrives from its first upload.
     */
    void noteMirrorDeferred(int glTextureId, int width, int height, String why) {
        if (this.mirrorDeferredLines < 6) {
            this.mirrorDeferredLines++;
            System.out.println("[Facet] FACET_MIRROR_DEFERRED glTexture=" + glTextureId + " size=" + width + "x"
                    + height + " (" + why + ")");
        }
    }

    /**
     * {@return whether {@link #noteMirrorDeferred} would print}, so a caller can skip the extent it only supplies for
     * that line.
     * <p>
     * The lazy supply used to read the level's extent - two stub map lookups and a fresh {@code int[2]} - on every
     * attempt, to fill a line that prints six times in a run. The deferral itself needs no size: nothing is created,
     * and the owner that publishes the image supplies its own extent.
     */
    boolean wantsMirrorDeferredLine() {
        return this.mirrorDeferredLines < 6;
    }
    private int imageUploads;
    /** Transfers the image refused because the content was already there. */
    private int imageUploadsSkipped;
    private int createdByAnnouncement;
    /**
     * Under the GL stub, pixels moved into a mirror from a game announcement - a whole {@link #announceImage} image or
     * the {@code int[][]} a patch announces - as one event per application.
     */
    private int filledFromAnnouncement;
    /**
     * Under the GL stub, pixels moved into a mirror from an upload the stub captured - the whole level-0 surface as GL
     * was given it, which is the only whole-image source for a texture the game uploads piecewise (the block atlas).
     */
    private int filledFromCapture;
    /**
     * Under the GL stub, captured surfaces refused because the game never wrote a pixel into the level.
     * <p>
     * A level allocated with a NULL data pointer has a surface (zeros) but no game bytes; the stub answers that through
     * {@code TextureCaptureStore.textureLevelHasGamePixels}. Filling a mirror from one would mark whole content over an image
     * no upload ever filled - measured as two 1280x720 mirrors and the light map's first read reporting
     * {@code opaque=0/… full=true}. Non-zero here is the number of times that was refused instead.
     */
    private int capturesRefusedWithoutGamePixels;
    /**
     * Announcements dropped because the whole image was transparent (issue #429 section 14, the load-time
     * pruning half): a mirror for one of these would cost an upload and VRAM for pixels nothing can show.
     * {@link TexturePrunePolicy} owns the decision and its own counters; this one counts the seat's applications.
     */
    private int prunedBlankAnnouncements;
    /**
     * Under the GL stub, readbacks that were not attempted because neither an announcement nor a captured upload held
     * pixels. The mirror keeps the content it already had, which is nothing when it never received any - and a mirror
     * whose whole content never arrived is refused by the sampling side rather than drawn.
     */
    private int readbacksSkippedWithoutContent;
    /**
     * Stale lookups answered "ask the framebuffer's owner" instead of handing back a mirror nothing ever wrote.
     * <p>
     * The sibling answer - building the mirror content-less and deferring - has counted itself separately for as long
     * as it has existed; this one is the same deferral on the branch that runs after a name was invalidated, and it
     * needs its own number or a leg cannot say which of the two a run used.
     */
    private int staleAttachmentsDeferred;
    /**
     * Lookups answered from {@link #deferrals}: the name had no mirror source at the level's current upload serial, so
     * the capture was not asked again for the same content.
     * <p>
     * This is the number that says the deferral costs one stub probe per lookup instead of a full-surface view per
     * lookup. It is not a success count - a non-zero value means a name is being sampled and not drawn - but a leg that
     * reads it together with {@code contentlessDeferred} can tell "the source never arrived" from "the lookup paid for
     * the same answer every frame".
     */
    private long deferralLookupsSkipped;
    /**
     * Mirrors that would have been built content-less and were deferred instead.
     * <p>
     * The registry used to answer a name with nothing to fill its mirror by creating an empty image at the extent the
     * stub recorded and returning it. The sampling side refuses a mirror whose whole content never arrived, so that
     * image could not draw; and because it existed, every later lookup was a plain hit - it never asked the capture
     * again. A late upload therefore could not reach the name at all. Now the answer is null and the content is asked
     * for again when the level's serial moves, so a texture that arrives after its first sample is filled on the next
     * lookup instead of staying refused for the run.
     */
    private int contentlessMirrorsDeferred;
    /** The names whose lookups were answered "no source" and at which content serial, one entry per name. */
    private final MirrorDeferralGate deferrals = new MirrorDeferralGate();
    /** Readback refreshes by the origin that asked for them. */
    private final java.util.Map<String, Integer> readbackByOrigin = new java.util.HashMap<String, Integer>();
    private String currentOrigin = "unknown";
    /** The distinct reasons a patch was refused, each printed once. */
    private final java.util.Set<String> patchRejections = new java.util.HashSet<String>();
    /**
     * Diagnostic: the sampler reach to force on every captured fill, whatever its content, so the reach and the
     * content can be measured apart. 0 leaves every mirror with the reach its own content justifies.
     */
    private static final int MIRROR_REACH_OVERRIDE =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.vulkan.mirrorReachOverride", 0).intValue();
    /** Bounded lifecycle log budget and the frame serial both paths print, so announce and forget can be ordered. */
    private static int lifecycleLogs;
    private static final int LIFECYCLE_LOG_LIMIT = 64;
    private int lifecycleSerial;
    /** Wrap answers that came from the GL default because the game never set that pname on that texture. */
    private static int wrapDefaultsUsed;
    /**
     * Which source filled each mirror's content, by GL name, and the census of those fills.
     * <p>
     * The defect this exists for: under the GL-less window a mirror's content can only come from an announcement or
     * from the upload the stub captured, and "the batch is submitted and accepted and produces no pixels" is what a
     * mirror filled with nothing looks like from the frame. The counters that existed said how many fills happened
     * ({@code fromAnnouncement}, {@code fromCapture}, {@code noContent}) but not <em>which texture</em> got which, so
     * a GUI panel that never appears could not be attributed to its own mirror. Each id is named once per source it
     * is filled from, with the source's own pixels summarised, so the mirror a missing batch samples is a fact in the
     * log rather than an inference.
     */
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<String> mirrorSourceById =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<String>();
    private final java.util.Map<String, Integer> mirrorFillsBySource = new java.util.LinkedHashMap<String, Integer>();
    /** Announcements made per GL name, and the ones a {@code forgetTexture} dropped before a mirror consumed them. */
    private final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap announcementsById =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    private final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap droppedAnnouncementsById =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    /** The MIRROR_SOURCE line bound every run before the limit property existed was capped by. */
    private static final int MIRROR_SOURCE_LOG_DEFAULT = 16;
    /**
     * Lines printed, bounded like every other per-texture census in this class. The bound is
     * {@code -Dfacet.debug.mirrorSourceLogLimit} when set (values below 1 fall back to the
     * default of {@value #MIRROR_SOURCE_LOG_DEFAULT}); the first line it suppresses prints one
     * {@code FACET_MIRROR_SOURCE_CAP} marker, so a capped census is never silently
     * indistinguishable from a complete one (glprobe evolution stage 1, design sections
     * 4.1-4.2 - at the old hard-coded 16 the startup fills spent the whole budget before the
     * texture a leg was aiming at was ever filled).
     */
    private static final int MIRROR_SOURCE_LOG_LIMIT =
            mirrorSourceLogLimit(System.getProperty("facet.debug.mirrorSourceLogLimit"));
    /**
     * The signature watch for the MIRROR_SOURCE readout ({@code -Dfacet.debug.mirrorSourceWatch}):
     * fills matching an entry print regardless of the bound above and of the once-per-source
     * dedup, and do not spend the bound's budget. GL names cannot be aimed at staging time -
     * they are assigned per run - so the watch names fills by size and source kind, and the
     * run's own id is bound on the reading side against the owner's declaration line.
     */
    private static final MirrorSourceWatch MIRROR_SOURCE_WATCH =
            MirrorSourceWatch.parse(System.getProperty("facet.debug.mirrorSourceWatch", ""));
    /** Bounded count of FACET_ANNOUNCE_EXTENT lines, so an announcement-heavy run stays readable. */
    private static int ANNOUNCE_EXTENT_LOGS;
    private int mirrorSourceLogs;
    private boolean mirrorSourceCapMarked;
    /** Announcements an image-less delete kept alive, because no mirror had consumed them yet. */
    private int retainedAnnouncements;
    /**
     * The last image announced for each texture.
     * <p>
     * Kept rather than consumed. Consuming it meant the announcement was spent by whichever refresh asked first, and every
     * later refresh of the same texture - the ones the draw path marks stale - found nothing pending and read GL back.
     * That was the whole of the remaining readback stream: about four thousand nine hundred refreshes for eight textures
     * whose announcements had already been used once. The cost of keeping them is one image per mirrored texture, and the
     * count of those has been measured at eight to eleven all along.
     */
    /**
     * Pending announced {@link java.awt.image.BufferedImage}s keyed by GL texture name, bounded by
     * {@link #MAX_ANNOUNCED_IMAGE_BYTES} and released immediately once uploaded into the texture's
     * Vulkan mirror. Previously every announced image stayed pinned in JVM heap for the entire
     * session (hundreds of MB to >1 GB in a 250-mod pack). Overflow does not drop the oldest
     * announcement: an unconsumed announcement is the only copy of that texture's pixels (the
     * captured upload does not cover every whole-image upload - item 14-kei, the FTB custom-menu
     * background and icons, leg q-facet-v040-1064), so dropping it under the byte cap left the
     * first draw with no source and the menu sampled the white stand-in. The oldest announcement
     * is instead consumed into its mirror at eviction time, which frees the heap image exactly as
     * a plain eviction did while keeping the pixels where the draw path resolves them.
     */
    static final long MAX_ANNOUNCED_IMAGE_BYTES = 64L * 1024L * 1024L;
    /**
     * Largest announced image the byte-cap eviction may materialize synchronously on the
     * announcing thread. Above this size the eviction retains the announcement instead
     * (the byte cap becomes a soft bound for that entry) and the conversion happens on
     * the ordinary first-draw path, exactly as it would had the cap never been reached.
     * Issue #1626: announcing a new font atlas (about 60 MB as RGBA) evicted the previous
     * atlas and materialized it inside the Apply frame - a conversion whose native RGBA
     * allocation is the allocation family that faulted in jemalloc in that crash. Small
     * announcements keep the consume-at-eviction behaviour the 14-kei fix established;
     * retaining (never dropping) keeps the sole-copy guarantee for large ones.
     */
    static final long MAX_EVICT_MATERIALIZE_BYTES = 16L * 1024L * 1024L;
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<java.awt.image.BufferedImage> announcedImages =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<java.awt.image.BufferedImage>();
    private final it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet announcedImageOrder =
            new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet();
    /**
     * The name-lease generation each pending announced image was filed under, parallel to
     * {@link #announcedImages}. An unconsumed announcement deliberately survives
     * {@link #forgetTexture(int)} (the delete-and-reallocate sequence), which makes this the
     * one pixel cache that crosses a lease boundary by design: without the stamp, a name that
     * was deleted and generated again for a different texture would be filled with the previous
     * owner's announced pixels. {@link #currentAnnouncedImage(int)} is the only read door.
     */
    private final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap announcedLeaseGenerations =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    /** Announced images dropped because the name had moved to a new lease since they were filed. */
    private int leaseStaleAnnouncementsDropped;
    private long announcedImageBytes;
    private long evictedAnnouncedImages;
    private long evictedAnnouncedMaterialized;
    /** Eviction passes that retained an oversized announcement instead of materializing it. */
    private long evictedAnnouncedRetainedLarge;

    private static long approxImageBytes(java.awt.image.BufferedImage image) {
        return image == null ? 0L : Math.max(4L, (long) image.getWidth() * (long) image.getHeight() * 4L);
    }

    private void putAnnouncedImage(int glTextureId, java.awt.image.BufferedImage image) {
        this.announcedLeaseGenerations.put(glTextureId, GlsmNameLedger.current().leaseGeneration(glTextureId));
        java.awt.image.BufferedImage prev = this.announcedImages.put(glTextureId, image);
        if (prev != null) {
            this.announcedImageBytes -= approxImageBytes(prev);
        }
        this.announcedImageBytes += approxImageBytes(image);
        this.announcedImageOrder.addAndMoveToLast(glTextureId);
        while (this.announcedImageBytes > MAX_ANNOUNCED_IMAGE_BYTES && this.announcedImageOrder.size() > 1) {
            int oldestId = this.announcedImageOrder.firstInt();
            if (oldestId == glTextureId) {
                break;
            }
            java.awt.image.BufferedImage oldestImage = this.announcedImages.get(oldestId);
            if (oldestImage != null && approxImageBytes(oldestImage) > MAX_EVICT_MATERIALIZE_BYTES) {
                // Too large to convert synchronously on this thread (see the constant):
                // keep the announcement pending - its first draw materializes it through
                // the ordinary path - rather than dropping the sole copy or converting
                // it here. The byte cap stays exceeded until that draw or a later,
                // smaller eviction pass; the retention is counted for diagnostics.
                this.evictedAnnouncedRetainedLarge++;
                break;
            }
            this.announcedImageOrder.removeFirstInt();
            java.awt.image.BufferedImage evicted = this.announcedImages.remove(oldestId);
            int evictedLease = this.announcedLeaseGenerations.remove(oldestId);
            if (evicted != null && !facet$announcedLeaseCurrent(evictedLease,
                    GlsmNameLedger.current().leaseGeneration(oldestId))) {
                // Filed under a previous lease of the name: materializing it would build the
                // recycled name's mirror from the previous owner's pixels, which is the
                // aliasing the lease stamp exists to prevent. It is dropped, not consumed.
                this.announcedImageBytes -= approxImageBytes(evicted);
                this.evictedAnnouncedImages++;
                this.leaseStaleAnnouncementsDropped++;
                evicted = null;
            }
            if (evicted != null) {
                this.announcedImageBytes -= approxImageBytes(evicted);
                this.evictedAnnouncedImages++;
                // Consume before dropping: this announcement may be the sole copy of the
                // texture's pixels, so the mirror is built from it now (the same conversion
                // get() would run at the first draw) and the generation is marked consumed,
                // leaving that draw a plain hit. A failed conversion keeps the old behaviour -
                // the heap bound still holds - and is visible as evicted without materialized.
                if (this.fromImage(oldestId, evicted, true) != null) {
                    int generation = announcedGenerationOfInt(oldestId);
                    if (generation != 0) {
                        setConsumedGeneration(oldestId, generation);
                    }
                    this.evictedAnnouncedMaterialized++;
                }
            }
        }
        if (this.announcedImageBytes < 0L) {
            this.announcedImageBytes = 0L;
        }
    }

    private java.awt.image.BufferedImage removeAnnouncedImage(int glTextureId) {
        this.announcedLeaseGenerations.remove(glTextureId);
        java.awt.image.BufferedImage removed = this.announcedImages.remove(glTextureId);
        if (removed != null) {
            this.announcedImageOrder.remove(glTextureId);
            this.announcedImageBytes -= approxImageBytes(removed);
            if (this.announcedImageBytes < 0L) {
                this.announcedImageBytes = 0L;
            }
        }
        return removed;
    }

    /**
     * {@return the pending announced image for the name, or null when there is none - or when the
     * one held was filed under a previous lease of the name}. A lease-stale image is dropped
     * (with its generations) rather than answered, so no caller can fill the recycled name's
     * mirror from the previous owner's pixels by reading the map directly.
     */
    private java.awt.image.BufferedImage currentAnnouncedImage(int glTextureId) {
        java.awt.image.BufferedImage image = this.announcedImages.get(glTextureId);
        if (image == null) {
            return null;
        }
        if (!this.announcedLeaseGenerations.containsKey(glTextureId)) {
            // An announced image with no lease stamp at all: the map's default return for a
            // missing stamp is 0, which is also the generation of a name no gen seat has ever
            // handed out, so a stamp comparison alone would silently pass this entry as
            // lease-current. An unstamped entry cannot be attributed to any lease of the
            // name, so it is dropped like a stale one rather than answered.
            removeAnnouncedImage(glTextureId);
            clearGeneration(glTextureId);
            this.leaseStaleAnnouncementsDropped++;
            return null;
        }
        if (!facet$announcedLeaseCurrent(this.announcedLeaseGenerations.get(glTextureId),
                GlsmNameLedger.current().leaseGeneration(glTextureId))) {
            removeAnnouncedImage(glTextureId);
            clearGeneration(glTextureId);
            this.leaseStaleAnnouncementsDropped++;
            return null;
        }
        return image;
    }

    /**
     * {@return whether an announced image stamped with {@code stampedLease} still belongs to the
     * name's current lease}. Package-private and static so the recycled-name rule can be tested
     * without a device, like {@link #facet$memoLeaseCurrent}.
     */
    static boolean facet$announcedLeaseCurrent(int stampedLease, int currentLease) {
        return stampedLease == currentLease;
    }

    /** {@return announced images dropped because their name had moved to a new lease}. */
    public int leaseStaleAnnouncementsDropped() {
        return this.leaseStaleAnnouncementsDropped;
    }

    /** Entries dropped because their name had moved to a new lease since the mirror was filed (#1646). */
    private int leaseStaleEntriesDropped;

    /** {@return entries dropped because their name had moved to a new lease}. */
    public int leaseStaleEntriesDropped() {
        return this.leaseStaleEntriesDropped;
    }

    /**
     * {@return whether an entry stamped with {@code stampedLease} still describes the name's
     * current lease}. Package-private and static so the recycled-name rule can be tested
     * without a device, like {@link #facet$memoLeaseCurrent}.
     */
    static boolean facet$entryLeaseCurrent(int stampedLease, int currentLease) {
        return stampedLease == currentLease;
    }

    /**
     * {@return the entry held for {@code glTextureId} when it was filed under the name's
     * current lease, or {@code null} when there is none - dropping a stale entry on the way}.
     * <p>
     * This is the lease door for the owned entries themselves (#1646): the bare-name sampling
     * doors ({@link #existing}, the {@code get} entries hit, {@link #imageFor}, {@code blitInto})
     * used to answer with whatever entry the bare integer named, so their correctness rested
     * entirely on every delete path reaching {@link #forgetTexture}. A delete that missed the
     * registry - the reporter's modpack session is exactly the environment where a third-party
     * overlay can disturb the binding/delete seats - left the previous owner's mirror under the
     * name, and a panorama face sampling the recycled name presented the previous texture (the
     * font atlas in the report). The memo, announcement and capture doors already stamp and
     * refuse; now the entry does too. The game's delete-and-reallocate is not a new lease (the
     * generation does not move for it, see {@link GlsmNameLedger}), so that supply is untouched.
     * <p>
     * A dropped mirror is retired through the retire queue, as at the publish-supersede seat:
     * a recorded frame may still name its view. Package-private so the door itself can be
     * executed by tests on an allocated registry, like the announced-image door.
     */
    Entry facet$liveEntry(int glTextureId) {
        Entry entry = this.entries.get((int) glTextureId);
        if (entry == null || facet$entryLeaseCurrent(entry.leaseGeneration,
                GlsmNameLedger.current().leaseGeneration(glTextureId))) {
            return entry;
        }
        this.entries.remove((int) glTextureId);
        this.mutations++;
        this.leaseStaleEntriesDropped++;
        facet$dropMemoFor(glTextureId);
        this.staleIds.remove(glTextureId);
        this.mirrorSourceById.remove(glTextureId);
        facet$bindlessRelease(glTextureId);
        if (this.context != null) {
            this.context.noteImageViewRetired();
            final VulkanGlTexture retired = entry.texture;
            try {
                VulkanRetireQueue.retire(this.context.device().address(), new Runnable() {
                    @Override
                    public void run() {
                        retired.delete();
                    }
                });
            } catch (RuntimeException | LinkageError ignored) {
                // The device is already gone; the entry is dropped either way, which is the
                // part the sampling side depends on.
            }
        }
        if (this.leaseStaleEntriesDropped <= 8) {
            System.out.println("[Facet] FACET_ENTRY_LEASE_DROPPED glTexture=" + glTextureId
                    + " stampedLease=" + entry.leaseGeneration
                    + " currentLease=" + GlsmNameLedger.current().leaseGeneration(glTextureId)
                    + " (the mirror was filed under a previous owner of this name; #1646)");
        }
        return null;
    }

    /** {@return current approximate heap bytes held by pending announced BufferedImages}. */
    public long announcedImageBytes() {
        return this.announcedImageBytes;
    }

    /** {@return number of pending announced BufferedImages evicted under the LRU byte cap}. */
    public long evictedAnnouncedImages() {
        return this.evictedAnnouncedImages;
    }

    /** {@return evicted announcements consumed into their mirror instead of being dropped}. */
    public long evictedAnnouncedMaterialized() {
        return this.evictedAnnouncedMaterialized;
    }

    /** {@return eviction passes that retained an oversized announcement (issue #1626)}. */
    public long evictedAnnouncedRetainedLarge() {
        return this.evictedAnnouncedRetainedLarge;
    }
    private final it.unimi.dsi.fastutil.ints.IntOpenHashSet staleIds =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
    private int inPlaceRefreshes;
    private int failureCount;
    private String lastFailure = "none";

    public VulkanTextureRegistry(VulkanContext context) {
        if (context == null) {
            throw new NullPointerException("context");
        }
        this.context = context;
    }

    /**
     * The bindless texture binding this registry feeds (S5-1), or {@code null} - the state every
     * registry is in until the renderer builds one, and the permanent state on a device without
     * descriptor indexing. When present, every owned mirror's creation, whole-image replacement
     * and destruction is mirrored into the bindless array through the two hooks below; when
     * absent, nothing about this class changes. Published external images are not registered:
     * their views belong to their owners and are republished under new handles, which is an
     * integration-phase decision recorded with the S5-1 prep.
     */
    private BindlessTextureBinding bindlessBinding;

    /** Installs the bindless binding; the renderer calls this once, before the first frame. */
    public void setBindlessBinding(BindlessTextureBinding binding) {
        this.bindlessBinding = binding;
    }

    /** {@return the installed bindless binding}, for the draw side's handle lookups. */
    public BindlessTextureBinding bindlessBinding() {
        return this.bindlessBinding;
    }

    /** Mirrors one owned texture's current image into the bindless array, when one is installed. */
    private void facet$bindlessRegister(int glTextureId, VulkanGlTexture texture) {
        if (this.bindlessBinding != null) {
            this.bindlessBinding.onTextureRegistered(glTextureId, texture.view(), texture.sampler(),
                    texture.image(), texture.key());
            // Stamp the entry with the key this write carries, so facet$bindlessRefresh can tell a
            // slot that still names the mirror's current (view, sampler) from one an in-place
            // rebuild left behind. Only a write with live handles stamps: the binding refuses a
            // zero pair and leaves the standing slot untouched, so stamping one would call a slot
            // current that was never written.
            Entry entry = this.entries.get((int) glTextureId);
            if (entry != null && entry.texture == texture
                    && texture.view() != 0L && texture.sampler() != 0L) {
                entry.bindlessKey = texture.key();
                entry.bindlessKeyValid = true;
            }
        }
    }

    /**
     * Files a mirror under its GL name and registers it: the one door every entry creation goes
     * through (creation, adoption, materialize, announcement), so the handle-replacement hook is
     * installed exactly where the entry is. The hook is what makes re-registration a property of
     * recreation rather than of each seat that can trigger one: when the mirror replaces its
     * view or sampler in place - a resize, a re-upload at a new extent, a sampler rebuild - the
     * recreation itself calls back here and the slot is rewritten with the current handles
     * before the recreating call returns. A seat that recreates a mirror therefore cannot leave
     * stale handles in the slot by forgetting a re-registration of its own.
     * <p>
     * The callback re-checks that this entry is still the name's entry before writing: a retired
     * mirror kept for adoption still carries the hook of its old name until adoption re-files it
     * (which replaces the hook), and a superseded mirror's late recreation must not overwrite
     * the slot of the mirror that replaced it.
     */
    private Entry facet$installEntry(int glTextureId, int width, int height, VulkanGlTexture texture) {
        Entry entry = new Entry(glTextureId, width, height, texture, this.nextEntryContentVersion++,
                GlsmNameLedger.current().leaseGeneration(glTextureId));
        this.entries.put((int) glTextureId, entry);
        texture.facet$setHandlesChangedHook(() -> {
            Entry current = this.entries.get((int) glTextureId);
            if (current != null && current.texture == texture) {
                facet$bindlessRegister(glTextureId, texture);
            }
        });
        facet$bindlessRegister(glTextureId, texture);
        return entry;
    }

    /** Ends one owned texture's bindless registration, when a binding is installed. */
    private void facet$bindlessRelease(int glTextureId) {
        if (this.bindlessBinding != null) {
            this.bindlessBinding.onTextureReleased(glTextureId);
            Entry entry = this.entries.get((int) glTextureId);
            if (entry != null) {
                entry.bindlessKeyValid = false;
            }
        }
    }

    /**
     * Rewrites one entry's bindless slot when the mirror's current (view, sampler) pair is no
     * longer the pair the slot was written with.
     * <p>
     * A mirror rebuilds its sampler in place - the record-driven filter confirmation in
     * {@code confirmSamplerStateFromRecord}, a reach change in {@code setSamplerReach} - and
     * neither path calls back into this registry, so no lifecycle hook fires and the slot kept
     * the creation-time sampler. The block atlas is the texture that ordering bites: its mirror
     * is created from a whole-image upload (whose filter inference answers LINEAR) before the
     * game records its NEAREST parameters, the confirmation then rebuilds the mirror's own
     * sampler to NEAREST - and a draw sampling through the array form (the model/item fast
     * path) went on sampling through the retired LINEAR sampler while the per-texture
     * descriptor path, keyed on the generation the rebuild bumps, picked the new one up. The
     * terrain path never saw it (it builds its own atlas sampler); the GUI path never saw it
     * (per-texture descriptors). Held and dropped items are the draws on the array form.
     * <p>
     * Every consumer of a slot resolves its texture through {@link #get(int)} immediately
     * before looking the slot up, so refreshing here - one key comparison on a path that
     * already consults the record - closes the window at the seat that can see both sides.
     */
    private void facet$bindlessRefresh(int glTextureId, Entry entry) {
        if (this.bindlessBinding == null || entry == null) {
            return;
        }
        if (entry.bindlessKeyValid && entry.bindlessKey == entry.texture.key()) {
            return;
        }
        facet$bindlessRegister(glTextureId, entry.texture);
    }

    // ------------------------------------------------------------------
    // Bindless slot dump instrument (panel-background array-form defect,
    // OVERHAUL-RERERUN2-FINDINGS-SEPARATION-2026-11-27 section 1.6 point 1).
    // While -Dfacet.debug.bindlessSlotDump=<dir> is set, the backend's frame
    // completion gate ticks this method; at ticks 300 / 1500 / 3000 it writes one
    // census comparing, for every registered texture, the (image, view, sampler)
    // the bindless slot was last written with against the owning mirror's current
    // handles, plus level-0 content readbacks for small mirrors - and, when a
    // slot's image belongs to a different live mirror, that image's content too.
    // A slot whose content is not the mirror's content is the S1 seat; slots that
    // all match their mirrors move the seat to the record/push consumption side
    // (S2). Debug-only: with the property unset every call returns immediately.
    // ------------------------------------------------------------------

    private static final String SLOT_DUMP_DIR = System.getProperty("facet.debug.bindlessSlotDump");
    private int slotDumpTicks;

    /** Ticks the slot dump instrument; see the note above. Render thread only. */
    public void facet$maybeDumpBindlessSlots() {
        if (SLOT_DUMP_DIR == null || this.bindlessBinding == null) {
            return;
        }
        this.slotDumpTicks++;
        int tick = this.slotDumpTicks;
        if (tick != 300 && tick != 1500 && tick != 3000) {
            return;
        }
        try {
            dumpBindlessSlots(tick);
        } catch (Throwable failure) {
            System.out.println("[Facet] FACET_SLOTDUMP tick=" + tick + " failed: " + failure);
        }
    }

    private void dumpBindlessSlots(int tick) {
        BindlessTextureBinding binding = this.bindlessBinding;
        StringBuilder out = new StringBuilder();
        out.append("FACET_SLOTDUMP tick=").append(tick).append('\n');
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap ownerByImage =
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        ownerByImage.defaultReturnValue(-1);
        for (Entry entry : this.entries.values()) {
            if (entry.texture.image() != 0L) {
                ownerByImage.put(entry.texture.image(), entry.glId);
            }
        }
        int registered = 0;
        int mismatches = 0;
        for (Entry entry : this.entries.values()) {
            VulkanGlTexture texture = entry.texture;
            int handle = binding.handleOf(entry.glId);
            int slot = handle == BindlessTextureTable.INVALID_HANDLE ? -1 : binding.slotOf(handle);
            if (slot < 0) {
                continue;
            }
            registered++;
            long slotImage = binding.writtenImageAt(slot);
            long slotView = binding.writtenViewAt(slot);
            boolean imageEq = slotImage == texture.image();
            boolean viewEq = slotView == texture.view();
            boolean samplerEq = binding.writtenSamplerAt(slot) == texture.sampler();
            if (!imageEq || !viewEq || !samplerEq) {
                mismatches++;
            }
            out.append("gl=").append(entry.glId)
                    .append(" size=").append(texture.width()).append('x').append(texture.height())
                    .append(" slot=").append(slot)
                    .append(" writtenGl=").append(binding.writtenGlIdAt(slot))
                    .append(" slotImage=").append(slotImage)
                    .append(" curImage=").append(texture.image())
                    .append(" imageEq=").append(imageEq)
                    .append(" slotView=").append(slotView)
                    .append(" curView=").append(texture.view())
                    .append(" viewEq=").append(viewEq)
                    .append(" samplerEq=").append(samplerEq);
            if (!imageEq) {
                out.append(" slotImageOwnerGl=").append(slotImage == 0L ? -1 : ownerByImage.get(slotImage));
            }
            out.append('\n');
            if (texture.hasFullContent()
                    && (long) texture.width() * texture.height() <= 300000L) {
                java.nio.ByteBuffer mirror = null;
                try {
                    mirror = texture.facet$readLevelZero();
                } catch (Throwable ignored) {
                    // A mirror whose layout is not the sampling layout cannot be read this way;
                    // the handle comparison above still stands for it.
                }
                if (mirror != null) {
                    out.append("  mirrorContent ").append(slotDumpPixelSummary(mirror)).append('\n');
                    if (!imageEq || (texture.width() == 16 && texture.height() == 16)) {
                        writeSlotDumpPng("t" + tick + "-gl" + entry.glId + "-mirror", mirror,
                                texture.width(), texture.height());
                    }
                }
                if (!imageEq) {
                    int owner = slotImage == 0L ? -1 : ownerByImage.get(slotImage);
                    Entry ownerEntry = owner < 0 ? null : this.entries.get(owner);
                    if (ownerEntry != null
                            && (long) ownerEntry.texture.width() * ownerEntry.texture.height() <= 300000L) {
                        java.nio.ByteBuffer slotContent = null;
                        try {
                            slotContent = ownerEntry.texture.facet$readLevelZero();
                        } catch (Throwable ignored) {
                        }
                        if (slotContent != null) {
                            out.append("  slotContent(owner gl=").append(owner).append(") ")
                                    .append(slotDumpPixelSummary(slotContent)).append('\n');
                            writeSlotDumpPng("t" + tick + "-gl" + entry.glId + "-slotcontent",
                                    slotContent, ownerEntry.texture.width(),
                                    ownerEntry.texture.height());
                        }
                    }
                }
            }
        }
        out.append("registered=").append(registered).append(" mismatches=").append(mismatches).append('\n');
        out.append("journal:\n");
        for (String event : binding.slotJournal()) {
            out.append("  ").append(event).append('\n');
        }
        try {
            java.io.File dir = new java.io.File(SLOT_DUMP_DIR);
            dir.mkdirs();
            java.nio.file.Files.write(
                    new java.io.File(dir, "slotdump-t" + tick + ".txt").toPath(),
                    out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            // Debug-only path: the stdout summary below still records that the dump ran.
        }
        System.out.println("[Facet] FACET_SLOTDUMP tick=" + tick + " registered=" + registered
                + " mismatches=" + mismatches + " dir=" + SLOT_DUMP_DIR);
    }

    /** First two texels and an FNV-1a hash of the whole buffer, so contents compare at a glance. */
    private static String slotDumpPixelSummary(java.nio.ByteBuffer rgba) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < rgba.capacity(); i++) {
            hash ^= rgba.get(i) & 0xFF;
            hash *= 0x100000001b3L;
        }
        StringBuilder sb = new StringBuilder("fnv=");
        sb.append(Long.toHexString(hash));
        for (int texel = 0; texel < 2 && (texel * 4 + 3) < rgba.capacity(); texel++) {
            int o = texel * 4;
            sb.append(" t").append(texel).append("=(")
                    .append(rgba.get(o) & 0xFF).append(',')
                    .append(rgba.get(o + 1) & 0xFF).append(',')
                    .append(rgba.get(o + 2) & 0xFF).append(',')
                    .append(rgba.get(o + 3) & 0xFF).append(')');
        }
        return sb.toString();
    }

    /** Writes RGBA8 rows to a PNG in the slot dump directory, rows exactly as laid out in memory. */
    private static void writeSlotDumpPng(String label, java.nio.ByteBuffer rgba, int width, int height) {
        try {
            java.io.File dir = new java.io.File(SLOT_DUMP_DIR);
            dir.mkdirs();
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height,
                    java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int offset = ((y * width) + x) * 4;
                    if (offset + 3 >= rgba.capacity()) {
                        continue;
                    }
                    int r = rgba.get(offset) & 0xFF;
                    int g = rgba.get(offset + 1) & 0xFF;
                    int b = rgba.get(offset + 2) & 0xFF;
                    int a = rgba.get(offset + 3) & 0xFF;
                    image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            javax.imageio.ImageIO.write(image, "png", new java.io.File(dir, "slotdump-" + label + ".png"));
        } catch (Throwable ignored) {
            // Debug-only path: never let a dump failure affect rendering.
        }
    }

    /**
     * Publishes an image this registry does not own under a GL texture name, and returns the wrapper the immediate
     * path resolves that name through.
     * <p>
     * The case this exists for: under the GL-less window the entity-outline chain runs natively on the renderer's
     * own off-target colour image (see {@code GllessFrameTarget}), and the game's composite then binds that image by
     * the GL name the outline framebuffer's colour texture has - which, with no OpenGL context, has no storage of
     * its own. Without this the bound texture has no mirror, the batch is refused, and the glow never reaches the
     * screen.
     * <p>
     * <b>The contract, which the ownership split enforces.</b> This class creates nothing, resizes nothing,
     * transitions nothing on the caller's behalf at destroy time, and frees nothing: the image, its memory and its
     * view stay the caller's, and the wrapper's {@link VulkanGlTexture#delete()} releases only the sampler the
     * wrapper itself created. {@link #invalidate(int)} leaves a published image alone (its content is live - it is
     * whatever the owner rendered into it - so there is nothing a re-read could supply), {@link #forgetTexture(int)}
     * drops the entry without touching the image, and no upload or announce path may write it. The entry counts as
     * fully initialized because the owner declares the content live, which is also why the wrapper reports
     * {@link VulkanGlTexture#hasFullContent()} true immediately.
     * <p>
     * <b>The layout.</b> The published image is in {@code VK_IMAGE_LAYOUT_GENERAL} when it arrives - the off-target
     * pass attaches it in that layout - while the immediate pipelines declare
     * {@code VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL}. The owner moves it with
     * {@link VulkanGlTexture#ensureSampledLayout(VkCommandBuffer)} before the composite samples it and back with
     * {@link VulkanGlTexture#ensureGeneralLayout(VkCommandBuffer)} before the next off-target pass attaches it; the
     * wrapper records that handshake so a repeated call records no second barrier.
     * <p>
     * Idempotent for the same handles: re-publishing the same image, view and size returns the same wrapper, so a
     * per-frame call site does not churn samplers and does not invalidate the descriptor keys the immediate path
     * cached. Different handles under the same name are a replacement (the owner recreated its image): the old
     * wrapper is retired and a new one built.
     *
     * @param glTextureId the GL name the game will bind for this image
     * @param image       the caller's {@code VkImage}; never destroyed or written here
     * @param view        the caller's {@code VkImageView}; never destroyed here
     * @param width       the image width in pixels
     * @param height      the image height in pixels
     * @return the wrapper for that name, or {@code null} when the arguments are incomplete or the wrapper could not
     *         be built - the immediate path then refuses the batch exactly as it did before
     */
    public VulkanGlTexture publishExternalImage(int glTextureId, long image, long view, int width, int height) {
        return publishExternalImage(glTextureId, image, view, width, height, VK_IMAGE_LAYOUT_GENERAL);
    }

    /**
     * The same publication, with the layout the image actually rests in named by its owner.
     * <p>
     * The no-layout form's standing {@code GENERAL} declaration is the pair contract, and it is false for the
     * frame colour image, which rests in {@code COLOR_ATTACHMENT_OPTIMAL} since PR #551: a wrapper born
     * declaring GENERAL for it is the recorded-layout half of VUID-vkCmdDraw-None-09600 (the title-screen
     * leg's ten reports, q-facet-v040-0403/0404). The owner names the resting layout here so the wrapper's
     * record - the value descriptor paths that read the recorded layout declare - is true from birth.
     */
    public VulkanGlTexture publishExternalImage(int glTextureId, long image, long view, int width, int height,
            int declaredLayout) {
        if (glTextureId == 0 || image == 0L || view == 0L || width <= 0 || height <= 0) {
            this.failureCount++;
            this.lastFailure = "an external image for GL texture " + glTextureId + " (image=0x"
                    + Long.toHexString(image) + " view=0x" + Long.toHexString(view) + " " + width + "x" + height
                    + ") is incomplete";
            this.rejectPatch("external image for GL texture " + glTextureId + " was not published: "
                    + (glTextureId == 0 ? "no GL name to publish it under"
                            : image == 0L || view == 0L ? "no image or view handle" : "no usable size"));
            return null;
        }
        VulkanGlTexture existing = this.externalImages.get(glTextureId);
        if (existing != null && existing.standsFor(image, view, width, height)) {
            this.externalRepublishes++;
            return existing;
        }
        if (existing != null) {
            // Same name, different handles: the owner replaced its image, so this wrapper stands for a resource that
            // no longer exists. Dropped (the image itself is the owner's) rather than kept as a stale view.
            this.externalImages.remove(glTextureId);
            retireExternal(glTextureId, existing, "GL texture " + glTextureId + " was published with new handles");
        }
        Entry superseded = this.entries.remove(glTextureId);
        facet$noteLargeRemoval(glTextureId, superseded, "superseded by a published image");
        facet$dropMemoFor(glTextureId);
        if (superseded != null) {
            facet$bindlessRelease(glTextureId);
            this.context.noteImageViewRetired();
            // A mirror this registry created for the same name is superseded by the renderer's own live image. It is
            // this registry's object, so it is destroyed - through the retire queue, because a recorded frame may
            // still name its view. Without this the sampling side could keep resolving the empty mirror.
            final VulkanGlTexture retiredMirror = superseded.texture;
            VulkanRetireQueue.retire(this.context.device().address(), new Runnable() {
                @Override
                public void run() {
                    retiredMirror.delete();
                }
            });
            this.externalSupersededMirrors++;
        }
        VulkanGlTexture shared;
        try {
            shared = VulkanGlTexture.shareExternal(this.context, image, view, width, height, declaredLayout);
        } catch (RuntimeException | LinkageError error) {
            this.failureCount++;
            this.lastFailure = "external image for GL texture " + glTextureId + ": " + error;
            this.rejectPatch("external image for GL texture " + glTextureId + " could not be published: " + error);
            return null;
        }
        this.externalImages.put(glTextureId, shared);
        // Publishing also supersedes an owned mirror or a previous negative lookup. Queued groups must resolve
        // the new owner even when this is the name's first external publication (no retireExternal call occurred).
        this.mutations++;
        facet$dropMemoFor(glTextureId);
        this.fullyInitialized.add(glTextureId);
        this.staleIds.remove(glTextureId);
        this.externalPublished++;
        if (this.externalLogged.size() < 8 && this.externalLogged.add(glTextureId)) {
            System.out.println("[Facet] FACET_EXTERNAL_IMAGE published glTexture=" + glTextureId
                    + " image=0x" + Long.toHexString(image) + " view=0x" + Long.toHexString(view)
                    + " size=" + width + "x" + height + " layout=" + shared.currentLayoutName() + " owner=renderer"
                    + " (the immediate path resolves this name through the wrapper; nothing here creates,"
                    + " resizes or frees the image)");
        }
        return shared;
    }

    /** Bounded census for depth publications, so a run says the shadow names were published without a line per name. */
    private int externalDepthLogs;

    /**
     * Publishes a depth image under a GL texture name - the depth twin of {@link #publishExternalImage}, for a
     * framebuffer's shadow map (SHADOW-NATIVE-DESIGN section 3.4).
     * <p>
     * The image and view are the frame target's shared depth image and its depth view; the wrapper built for them
     * names the depth aspect in its barriers and carries a sampler built from the texture's recorded GL
     * parameters: its filters, its wraps and - when the mod set {@code GL_TEXTURE_COMPARE_MODE} to
     * {@code GL_COMPARE_REF_TO_TEXTURE} on it, as Iris does for hardware shadow filtering - a comparison applying
     * its recorded {@code GL_TEXTURE_COMPARE_FUNC}. The declared layout is the shared depth store's record for
     * the image, not a constant: a depth image rests in the attachment layout after its pass and in a read layout
     * after a copy, and the wrapper's first transition has to name the true one.
     *
     * @param declaredLayout the layout the owner last recorded for the image in the shared depth store
     * @return the wrapper, or null when the publication was refused (an incomplete image, an undeclared layout,
     *         or a wrapper that could not be built)
     */
    public VulkanGlTexture publishExternalDepthImage(int glTextureId, long image, long view, int width, int height,
            int declaredLayout) {
        return publishExternalDepthImage(glTextureId, image, view, width, height, declaredLayout, 0);
    }

    VulkanGlTexture publishDirectGlDepthAttachment(int glTextureId, long image, long view,
            int width, int height, int aspects) {
        return publishExternalDepthImage(glTextureId, image, view, width, height,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED, aspects);
    }

    private VulkanGlTexture publishExternalDepthImage(int glTextureId, long image, long view, int width, int height,
            int declaredLayout, int directGlAspects) {
        if (glTextureId == 0 || image == 0L || view == 0L || width <= 0 || height <= 0
                || (directGlAspects == 0 && declaredLayout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED)) {
            this.failureCount++;
            this.lastFailure = "an external depth image for GL texture " + glTextureId + " (image=0x"
                    + Long.toHexString(image) + " view=0x" + Long.toHexString(view) + " " + width + "x" + height
                    + " layout=" + declaredLayout + ") is incomplete";
            this.rejectPatch("external depth image for GL texture " + glTextureId + " was not published: "
                    + (glTextureId == 0 ? "no GL name to publish it under"
                            : image == 0L || view == 0L ? "no image or view handle"
                                    : declaredLayout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED
                                            ? "the shared depth store has no layout record for it"
                                            : "no usable size"));
            return null;
        }
        VulkanGlTexture existing = this.externalImages.get(glTextureId);
        if (existing != null && existing.isDepthExternal() && existing.standsFor(image, view, width, height)) {
            this.externalRepublishes++;
            return existing;
        }
        if (existing != null) {
            this.externalImages.remove(glTextureId);
            retireExternal(glTextureId, existing, "GL texture " + glTextureId + " was published with new handles");
        }
        Entry superseded = this.entries.remove(glTextureId);
        facet$noteLargeRemoval(glTextureId, superseded, "superseded by a published depth image");
        facet$dropMemoFor(glTextureId);
        if (superseded != null) {
            facet$bindlessRelease(glTextureId);
            this.context.noteImageViewRetired();
            final VulkanGlTexture retiredMirror = superseded.texture;
            VulkanRetireQueue.retire(this.context.device().address(), new Runnable() {
                @Override
                public void run() {
                    retiredMirror.delete();
                }
            });
            this.externalSupersededMirrors++;
        }
        boolean compareEnable = textureParameter(glTextureId,
                org.lwjgl.opengl.GL14.GL_TEXTURE_COMPARE_MODE)
                == org.lwjgl.opengl.GL30.GL_COMPARE_REF_TO_TEXTURE;
        int compareOp = VulkanGlTexture.vkCompareOpForGl(textureParameter(glTextureId,
                org.lwjgl.opengl.GL14.GL_TEXTURE_COMPARE_FUNC));
        int minFilter = textureParameter(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER);
        boolean nearestMin = minFilter == org.lwjgl.opengl.GL11.GL_NEAREST
                || minFilter == org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST
                || minFilter == org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_LINEAR;
        VulkanGlTexture shared;
        try {
            boolean nearest = nearestFilterOf(glTextureId);
            int modeU = SamplerWrapMode.addressModeOf(
                    textureParameter(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S),
                    this.context.samplerMirrorClampToEdgeEnabled());
            int modeV = SamplerWrapMode.addressModeOf(
                    textureParameter(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T),
                    this.context.samplerMirrorClampToEdgeEnabled());
            shared = directGlAspects == 0
                    ? VulkanGlTexture.shareExternalDepth(this.context, image, view, width, height, declaredLayout,
                            nearest, nearestMin, modeU, modeV, compareEnable, compareOp)
                    : VulkanGlTexture.shareDirectGlDepthAttachment(this.context, image, view, width, height,
                            directGlAspects, nearest, nearestMin, modeU, modeV, compareEnable, compareOp);
        } catch (RuntimeException | LinkageError error) {
            this.failureCount++;
            this.lastFailure = "external depth image for GL texture " + glTextureId + ": " + error;
            this.rejectPatch("external depth image for GL texture " + glTextureId + " could not be published: "
                    + error);
            return null;
        }
        this.externalImages.put(glTextureId, shared);
        this.mutations++;
        facet$dropMemoFor(glTextureId);
        this.fullyInitialized.add(glTextureId);
        this.staleIds.remove(glTextureId);
        this.externalPublished++;
        if (this.externalDepthLogs < 8) {
            this.externalDepthLogs++;
            System.out.println("[Facet] FACET_EXTERNAL_DEPTH_IMAGE published glTexture=" + glTextureId
                    + " image=0x" + Long.toHexString(image) + " view=0x" + Long.toHexString(view)
                    + " size=" + width + "x" + height + " layout=" + declaredLayout
                    + " compare=" + compareEnable + " compareOp=" + compareOp
                    + " (the sampler carries the texture's recorded GL parameters; the image and view are the"
                    + " shared depth store's)");
        }
        return shared;
    }

    /**
     * Drops a published image, without touching the image.
     * <p>
     * Needed when the owner replaces or destroys the image behind the name (a resize recreates the off-target pair):
     * the wrapper's handles would name a retired image, and a batch sampling it would be a validation error rather
     * than a missing glow. The wrapper's sampler is retired; the image, its memory and its view are the owner's and
     * are left exactly as they were.
     *
     * @return whether an entry was dropped
     */
    public boolean unpublishExternalImage(int glTextureId) {
        VulkanGlTexture existing = this.externalImages.remove(glTextureId);
        if (existing == null) {
            return false;
        }
        this.externalUnpublished++;
        this.fullyInitialized.remove(glTextureId);
        retireExternal(glTextureId, existing, "GL texture " + glTextureId + " was unpublished");
        return true;
    }

    /**
     * Retires one external wrapper. Only the sampler it created is released: the image, its memory and its view
     * belong to the caller, and {@link VulkanGlTexture#delete()} knows that for a wrapper built by
     * {@code shareExternal}.
     */
    /**
     * Incremented whenever a wrapper this registry handed out may have stopped describing a live image: a retire, a
     * re-publish, or an entry replaced by an upload. A caller that resolved a wrapper earlier can compare this and only
     * look it up again when it moved, instead of paying a map lookup per draw.
     */
    private long mutations;

    /** {@return the number of mutations that may have invalidated a previously resolved wrapper}. */
    public long mutations() {
        return this.mutations;
    }

    private void retireExternal(int glTextureId, final VulkanGlTexture wrapper, String why) {
        this.mutations++;
        this.context.noteImageViewRetired();
        facet$dropMemoFor(glTextureId);
        if (this.externalRetireLogs < 8) {
            this.externalRetireLogs++;
            System.out.println("[Facet] FACET_EXTERNAL_IMAGE dropped: " + why
                    + " (the image is the owner's; only this wrapper's sampler is released)");
        }
        VulkanRetireQueue.retire(this.context.device().address(), new Runnable() {
            @Override
            public void run() {
                wrapper.delete();
            }
        });
    }

    /** {@return how many external images are published right now}. */
    public int externalCount() {
        return this.externalImages.size();
    }

    /**
     * {@return whether this GL name is an image its owner published}.
     * <p>
     * {@link #announceFullPixels} answers {@code true} for such a name without touching it - the owner's pixels are
     * the content, not the game's upload - so a caller that wants to know whether an announcement actually applied
     * pixels has to ask this first. The animation path's one-shot capture skip is exactly that caller.
     */
    public boolean isExternalImage(int glTextureId) {
        return this.externalImages.containsKey((int) (glTextureId));
    }

    /**
     * {@return the per-registry image counts plus the two process-wide texture facts}, so a run's report says whether
     * the owner's publish arrived, whether the shared layout handshake is bound to its submissions, and which mip
     * levels the animated patches reached.
     * <p>
     * Instance rather than static on purpose: {@code VulkanBackendAdapter.verificationSummary()} calls this through
     * a registry reference, and the fixture's report is the one place the layout ledger ({@code unbound=0} with a
     * non-zero {@code abandons}, the N05 acceptance) and the per-level patch census ({@code reachUnwritten=0}, the
     * N07 acceptance) can be read. The two facts it adds live in {@link VulkanGlTexture} and are process-wide, but
     * changing this signature to expose them would break the caller for no gain.
     */
    public String externalSummary() {
        return "published=" + this.externalPublished + " republished=" + this.externalRepublishes
                + " unpublished=" + this.externalUnpublished + " supersededMirrors=" + this.externalSupersededMirrors
                + " invalidatesIgnored=" + this.externalInvalidatesIgnored
                + " live=" + this.externalImages.size()
                + " memo[hits=" + this.memoHits + " misses=" + this.memoMisses + " slots=" + MEMO_SLOTS
                + " drops=" + this.memoDrops + " forgets=" + this.memoForgets
                + " perName=true]"
                + " layout[" + VulkanGlTexture.foreignLayoutSummary() + "]"
                + " patchLevels[" + VulkanGlTexture.mirrorLevelSummary() + "]";
    }

    /** As {@link #get(int)}, with linear filtering - for the lightmap, whose GL texture is filtered linearly. */
    public VulkanGlTexture getLinear(int glTextureId) {
        return get(glTextureId, false);
    }

    /** {@return the mirror already held for this GL name}, never creating one; {@code null} when there is none. */
    public VulkanGlTexture existing(int glTextureId) {
        Entry entry = facet$liveEntry(glTextureId);
        VulkanGlTexture texture = entry == null ? null : entry.texture;
        traceSamplingResolve("existing", glTextureId, texture);
        return texture;
    }

    /**
     * As {@link #existing(int)}, for a draw that is about to sample the mirror.
     * <p>
     * A mirror is created before the game records the texture's wrap and filter, so its first
     * sampler is a guess (clamp to edge) until {@code confirmSamplerStateFromRecord} replaces it.
     * {@link #get(int)} confirms on every lookup; {@code existing} does not, so a texture drawn
     * only through a shader pack's capture kept the guess for good and a repeating texture (the
     * world border) was stretched instead of tiled. When nothing changed this costs one version
     * compare.
     */
    public VulkanGlTexture existingForSampling(int glTextureId) {
        Entry entry = facet$liveEntry(glTextureId);
        if (entry == null) {
            traceSamplingResolve("existing-sampling", glTextureId, null);
            return null;
        }
        entry.texture.confirmSamplerStateFromRecord(glTextureId);
        facet$bindlessRefresh(glTextureId, entry);
        traceSamplingResolve("existing-sampling", glTextureId, entry.texture);
        return entry.texture;
    }

    /**
     * The #1646 sampling-resolution trace's one seat in this class: when the
     * trace is armed, every bare-name door below reports the name it was asked
     * for, the entry it answered with and the source filed under that name, so
     * a draw sampling through a stale binding is visible at the moment it
     * resolves. Disarmed, this is one boolean read and no allocation.
     */
    private void traceSamplingResolve(String door, int glTextureId, VulkanGlTexture resolved) {
        if (!SamplingResolveTrace.enabled()) {
            return;
        }
        String source = this.mirrorSourceById.get(glTextureId);
        if (source == null && resolved != null && resolved == this.externalImages.get(glTextureId)) {
            source = "published-image";
        }
        SamplingResolveTrace.trace(door, glTextureId, resolved, source);
    }

    /** {@return the published external image wrapper for {@code glTextureId}, or {@code null} if none}. */
    public VulkanGlTexture existingExternal(int glTextureId) {
        return this.externalImages.get(glTextureId);
    }

    /** {@return the published external wrapper if present, otherwise an existing owned mirror, or {@code null}}. */
    public VulkanGlTexture existingOrExternal(int glTextureId) {
        VulkanGlTexture external = this.externalImages.get(glTextureId);
        return external != null ? external : existing(glTextureId);
    }

    /**
     * {@return the Vulkan mirror of the given GL texture, creating it if needed}, or {@code null} when the name is 0
     * or the mirror could not be created - the caller then refuses the batch instead of drawing with a wrong image.
     */
    public VulkanGlTexture get(int glTextureId) {
        // A direct-mapped memo over the map lookup: the callers resolve the same name several times in a row (the JFR
        // census showed get() calling get() with the same argument, and the draw path asks once per group), and the map
        // is a boxed HashMap. Any mutation of the table drops the memo, so it cannot answer a stale name.
        //
        // Only a positive answer is memoised. "There is no image for this name" is the one answer that can be made
        // wrong by something this class never sees - the stub recording an upload - because it mutates no table here
        // and so drops no memo. Remembering it is how a texture that arrived after its first sample stayed refused
        // for the rest of the run; the full lookup answers it again and the deferral gate keeps that from costing a
        // capture per lookup.
        //
        // The memo used to be trusted only while *no* announcement was pending anywhere (`announcedImages.isEmpty()`),
        // which in a world scene is never: one animated texture re-announced every frame kept every other name on the
        // full lookup, and the accept path measured that lookup at 2.6 us an offer (round 29, parts[registry]). The
        // question the gate was really asking is per name, so it is asked per name now: the entry records the
        // announcement generation it was resolved at, and a hit requires that generation to be unchanged and the name
        // not to be stale. A new announcement for *this* name moves the generation; an announcement for another name
        // does not, which is the whole win. `invalidateRenderedTexture` removes the announced image without moving the
        // generation, so the stale set is the second half of the same check.
        int slot = glTextureId & (MEMO_SLOTS - 1);
        VulkanGlTexture remembered = this.memoTextureIds[slot] == glTextureId ? this.memoTextures[slot] : null;
        if (remembered != null
                && facet$memoLeaseCurrent(this.memoLeaseGenerations[slot],
                        GlsmNameLedger.current().leaseGeneration(glTextureId))
                && this.memoAnnouncedGenerations[slot] == announcedGenerationOfInt(glTextureId)
                && (this.staleIds.isEmpty() || !this.staleIds.contains(glTextureId))) {
            // The one step of the full lookup that can change with no table mutation: the sampler parameters the game
            // set after the upload. Asked of the remembered texture directly - a version compare otherwise.
            remembered.confirmSamplerStateFromRecord(glTextureId);
            // The confirmation above may have rebuilt the sampler in place; the bindless slot does
            // not hear about that, so it is refreshed against the mirror's current key here.
            facet$bindlessRefresh(glTextureId, this.memoEntries[slot]);
            this.memoHits++;
            traceSamplingResolve("get-memo", glTextureId, remembered);
            return remembered;
        }
        this.memoMisses++;
        VulkanGlTexture texture = get(glTextureId, true);
        this.memoTextureIds[slot] = glTextureId;
        this.memoTextures[slot] = texture;
        this.memoEntries[slot] = this.entries.get((int) glTextureId);
        this.memoAnnouncedGenerations[slot] = announcedGenerationOfInt(glTextureId);
        this.memoLeaseGenerations[slot] = GlsmNameLedger.current().leaseGeneration(glTextureId);
        return texture;
    }

    /**
     * {@return the single image for this GL texture, created if this is the first time it is asked for}.
     * <p>
     * This is the owner's door: the backend used to create its own atlas and light map images, so the announced pixels went
     * into one image while the descriptors sampled another and every animation ended in a full readback. The filter is a
     * property of the image, so it is decided here once, by the caller that knows what the texture is.
     *
     * @param nearestFilter see {@link VulkanGlTexture#create(VulkanContext, int, int, boolean)}
     */
    public VulkanGlTexture imageFor(int glTextureId, int width, int height, boolean nearestFilter) {
        Entry entry = facet$liveEntry(glTextureId);
        if (entry != null) {
            AtlasWriteJournal.watch(entry.texture, glTextureId);
            traceSamplingResolve("imageFor-hit", glTextureId, entry.texture);
            return entry.texture;
        }
        // A re-created name whose filed content is identical to a retired mirror's adopts that mirror
        // instead of creating an empty one (item 17); the adopted image then goes through the same
        // watch/register flow as a creation, because from this door's callers it is the same event.
        VulkanGlTexture texture = facet$tryAdopt(glTextureId, width, height, nearestFilter);
        if (texture == null) {
            texture = VulkanGlTexture.create(this.context, width, height, nearestFilter);
        }
        AtlasWriteJournal.watch(texture, glTextureId);
        facet$installEntry(glTextureId, width, height, texture);
        this.mutations++;
        facet$dropMemoFor(glTextureId);
        this.mirrorCount++;
        return texture;
    }

    /**
     * {@return the stashed retired mirror, re-registered in spirit for {@code glTextureId}, when the
     * name's filed content is exactly the content the stash already holds - or null when it is not, or
     * when there is no stash}. The proof is per level: the filed fold of level 0 and of every mip level
     * must equal the fold the stash applied, under the same rule PR #760's backlog skip used (the fold
     * names the write sequence itself, so equality is byte identity of the filed content, and a partial
     * mid-stitch filing folds differently and simply does not match yet). On a match the stash's supply
     * bookkeeping is re-pointed at the new name and the stash slot empties; on any doubt the answer is
     * null and the caller builds a fresh mirror as before.
     */
    private VulkanGlTexture facet$tryAdopt(int glTextureId, int width, int height, boolean nearestFilter) {
        VulkanGlTexture stash = this.adoptionStash;
        if (stash == null || this.adoptionStashWidth != width || this.adoptionStashHeight != height
                || stash.facet$nearestFilter() != nearestFilter) {
            return null;
        }
        TextureCaptureStore store = captureStore();
        long filedLevel0 = store.textureFiledContentHash(glTextureId, 0);
        int levels = Math.min(stash.facet$mipLevels(), 32);
        long[] filedMips = new long[levels];
        long[] appliedMips = new long[levels];
        for (int lvl = 1; lvl < levels; lvl++) {
            filedMips[lvl] = store.textureFiledContentHash(glTextureId, lvl);
            appliedMips[lvl] = stash.facet$appliedMipContentFold(lvl);
        }
        if (!facet$adoptionContentMatches(filedLevel0, stash.facet$backlogContentFold(),
                filedMips, appliedMips)) {
            return null;
        }
        this.adoptionStash = null;
        stash.facet$adoptSerialsFor(glTextureId);
        this.mirrorAdoptions++;
        if (this.mirrorAdoptions <= 8) {
            System.out.println("[Facet] FACET_MIRROR_ADOPTED glTexture=" + glTextureId
                    + " size=" + width + "x" + height
                    + " (a retired mirror's content proved identical to the re-filed content;"
                    + " the backlog re-application was skipped)");
        }
        return stash;
    }

    /**
     * The adoption identity rule, pure so it can be pinned without a device: level 0 must be named on
     * both sides and equal, and every mip level must be either unnamed on both sides or named and
     * equal on both. A level the new name filed but the image never applied - or the reverse - is a
     * different image, not a re-filing of the same one.
     */
    static boolean facet$adoptionContentMatches(long filedLevel0, long imageLevel0,
            long[] filedMips, long[] imageMips) {
        if (filedLevel0 == Long.MIN_VALUE || imageLevel0 == Long.MIN_VALUE
                || filedLevel0 != imageLevel0) {
            return false;
        }
        int levels = Math.min(filedMips.length, imageMips.length);
        for (int lvl = 1; lvl < levels; lvl++) {
            if (filedMips[lvl] != imageMips[lvl]) {
                return false;
            }
        }
        return true;
    }

    /** {@return whether this registry already holds a mirror entry for the GL name}. */
    boolean hasMirrorEntry(int glTextureId) {
        return this.entries.containsKey(glTextureId);
    }

    /**
     * Drops a mirror a lazy supply created and then failed to fill, returning the GL name to the unmirrored state.
     * <p>
     * The supply creates the entry before it reads the capture ({@link #imageFor}), and the read can refuse: the
     * measured case is a level the game allocated with a NULL data pointer, whose captured surface the read rejects
     * because no upload ever wrote game pixels into it (an item-frame map whose data packet has not arrived yet is
     * exactly that shape). Leaving the entry behind made the name's answer permanent: every later lookup returned the
     * empty wrapper as a plain hit, so the preflight refused with "no complete native image" instead of the deferral
     * the lookup gives a name with no mirror, and the supply's own retry stayed gated on a write serial that never
     * moves for a name whose content arrives by announcement. The lookup side of this registry refuses to build a
     * content-less mirror for the same reason - it would hide a later upload - so a failed supply must leave the name
     * as it found it. The guards keep the drop to exactly that case: the entry must still be the one the supply
     * created, and it must still hold no full content (an upload that failed after filling is not this method's to
     * undo, and a pre-existing entry is never passed here - the caller checks {@link #hasMirrorEntry} first). The
     * image is destroyed through the retire queue, as in {@link #forgetTexture}.
     *
     * @return whether an entry was dropped
     */
    boolean dropUnfilledMirror(int glTextureId, VulkanGlTexture expected) {
        Entry entry = this.entries.get((int) glTextureId);
        if (entry == null || entry.texture != expected || expected.hasFullContent()) {
            return false;
        }
        this.entries.remove((int) glTextureId);
        this.mutations++;
        this.context.noteImageViewRetired();
        facet$dropMemoFor(glTextureId);
        facet$bindlessRelease(glTextureId);
        final VulkanGlTexture image = entry.texture;
        VulkanRetireQueue.retire(this.context.device().address(), new Runnable() {
            @Override
            public void run() {
                image.delete();
            }
        });
        return true;
    }

    /** Creates a renderer-owned texture directly from RGBA bytes, without binding or creating any GL object. */
    public int createTexture2d(int width, int height, boolean nearestFilter, java.nio.ByteBuffer rgba) {
        return createTexture2d(width, height, nearestFilter, rgba, false);
    }

    int createTexture2d(int width, int height, boolean nearestFilter, java.nio.ByteBuffer rgba,
            boolean colorAttachment) {
        int id = RenderObjectIds.reserve(1);
        // This door mints a name itself instead of mirroring a generated one, so it owes
        // the name ledger its registration like every generate seat: without it the
        // renderer's own textures answer glIsTexture false while they are alive
        // (id-collision census 2026-11-30, section A). forgetTexture retires the name.
        GlsmNameLedger.current().addName(id, GlsmNameLedger.NameKind.TEXTURE);
        VulkanGlTexture texture = VulkanGlTexture.create(this.context, width, height, nearestFilter,
                SamplerWrapMode.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
                SamplerWrapMode.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, colorAttachment);
        // Every door that creates or fills a mirror arms the R-125 write journal before the
        // fill runs (see fillFromCapture): a fill that lands before the journal watches the
        // image is a write the record can never see.
        AtlasWriteJournal.watch(texture, id);
        try {
            texture.uploadFromNamedImage(id, width, height, rgba);
        } catch (RuntimeException | Error failure) {
            texture.delete();
            throw failure;
        }
        facet$installEntry(id, width, height, texture);
        this.mutations++;
        facet$dropMemoFor(id);
        this.mirrorCount++;
        recordApplication(id, true);
        return id;
    }

    /** Mirrors materialized for standalone allocated textures (see {@link #materializeAllocated}). */
    private int materializedStandalone;
    /** Bounded FACET_MIRROR_MATERIALIZED lines. */
    private int materializedStandaloneLogs;

    /**
     * {@return the mirror for a standalone texture the game allocated storage for, created at the recorded
     * level-0 extent and initialized to zeros}, or {@code null} when the name already has a mirror or a
     * published image, or when no extent is recorded for it.
     * <p>
     * The one population {@link #get} defers and no other route supplies: a texture the game sized with a
     * {@code glTexImage2D} (data or none) that is no framebuffer's attachment and whose only writer is a
     * framebuffer copy. The deferral in {@code get} is the right answer for the sampling paths it serves -
     * a content-less mirror built there could not draw and would hide a later upload - but a mod program
     * that samples such a name has no later owner to wait for: GL samples a texture from the moment its
     * storage exists (content undefined), so refusing the draw is the divergence, and it deadlocks when
     * the copy that would fill the name reads a framebuffer only that draw acquires. The measured case is
     * Iris's centre-depth sampler (item 537): its 1x1 alt texture is written only by a copy out of its own
     * framebuffer, whose pair the sampler's refused draw never acquired, so neither the draw nor the copy
     * could ever run.
     * <p>
     * The zeros are an honest initial content, not a claim about the game's pixels: undefined content is
     * the GL contract for storage nothing has written, zero is one of its values, and the upload goes
     * through the same whole-image initialization an announcement takes, so the mirror's content marks say
     * exactly what arrived - a defined zero surface the game's own writes (the copy above all) replace.
     * Callers decide which names qualify (the backend's standalone predicate); this method only refuses
     * the names that already have an image, where materializing would shadow the owner's own supply.
     */
    public VulkanGlTexture materializeAllocated(int glTextureId) {
        if (glTextureId == 0 || this.entries.get((int) glTextureId) != null
                || this.externalImages.get((int) glTextureId) != null) {
            return null;
        }
        int width = textureLevelParameter(glTextureId, 0, org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
        int height = textureLevelParameter(glTextureId, 0, org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0) {
            return null;
        }
        VulkanGlTexture texture;
        try {
            texture = VulkanGlTexture.create(this.context, width, height,
                    nearestFilterFor(glTextureId, 0, 0, width, height),
                    wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S),
                    wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T));
        } catch (RuntimeException | LinkageError error) {
            this.failureCount++;
            this.lastFailure = "materializing GL texture " + glTextureId + ": " + error;
            return null;
        }
        Entry entry = facet$installEntry(glTextureId, width, height, texture);
        this.mutations++;
        facet$dropMemoFor(glTextureId);
        this.mirrorCount++;
        java.nio.ByteBuffer zeros = org.lwjgl.system.MemoryUtil.memCalloc(width * height, 4);
        AtlasWriteJournal.watch(texture, glTextureId);
        try {
            if (texture.uploadFromNamedImage(glTextureId, width, height, zeros)) {
                this.imageUploads++;
                recordApplication(glTextureId, true);
                markFullyInitialized(glTextureId);
            } else {
                this.imageUploadsSkipped++;
            }
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(zeros);
        }
        this.materializedStandalone++;
        if (this.materializedStandaloneLogs < 6) {
            this.materializedStandaloneLogs++;
            System.out.println("[Facet] FACET_MIRROR_MATERIALIZED glTexture=" + glTextureId + " size="
                    + width + "x" + height
                    + " (standalone storage no upload or framebuffer supplies; zero-initialized)");
        }
        return texture;
    }

    /** Records that the whole image has been filled, which a partial patch alone cannot establish. */
    public void markFullyInitialized(int glTextureId) {
        if (glTextureId != 0) {
            Entry entry = this.entries.get((int) (glTextureId));
            if (entry != null) {
                if (!entry.texture.hasFullContent()) {
                    // Under the stub the only thing that could have filled this image is a GL readback, and a readback
                    // delivers no pixels here: the stub has none to give and copies memory GL never filled. The callers
                    // that reach this method - every one of them after uploadFromGlTexture - would otherwise advertise
                    // a zeroed image as full, which is exactly how the atlas came to report "full" and draw black.
                    // Refusing leaves the mirror content-less, the honest state, and names the reason once.
                    this.readbacksSkippedWithoutContent++;
                    this.rejectPatch("GL-less mirror: refusing to mark GL texture " + glTextureId
                            + " full from a readback that cannot deliver pixels (image is "
                            + entry.width + "x" + entry.height + ")");
                    return;
                }
                this.fullyInitialized.add(glTextureId);
                // And on the image itself, which is what the descriptor decision reads. Writing only the set here is what
                // kept "the mirror for texture N has never received its full content" true after a full supply.
                entry.texture.markFullContentArrived();
            }
        }
    }

    /**
     * {@return whether the invalidation can be answered without reading the texture back from OpenGL}.
     * <p>
     * True only when the image is fully initialized and a CPU application has landed in it that no readback has consumed:
     * the write that invalidated the mirror handed over its pixels, and they went into the image the descriptors sample.
     * <p>
     * Under the GL stub it is also true whenever the mirror holds whole content that came from the game. Everything in
     * that image arrived through an announcement or through an upload the stub captured; a readback can only replace it
     * with what the stub does not have, so copying is never the better answer however old the last application is. The
     * generation comparison alone said "stale" as soon as a consume had caught up - once per announced write - which sent
     * the directly held atlas into a readback that overwrote a correct mirror with zeros.
     */
    public boolean canSkipReadback(int glTextureId) {
        VulkanGlTexture external = this.externalImages.get(glTextureId);
        if (external != null) {
            // Live content, and no readback could improve on it: this image is what its owner is rendering into
            // right now, so a GL readback (which under the stub delivers nothing at all) could only replace it with
            // something older or empty.
            skipDecisionLog(glTextureId, "the image is published by its owner and its content is live", true);
            return true;
        }
        if (!this.fullyInitialized.contains(glTextureId)) {
            skipDecisionLog(glTextureId, "not fully initialized", false);
            return false;
        }
        // The image's own fact decides in BOTH configurations, and it is asked first: the set above is bookkeeping and
        // the generation below speaks about announced pixels, but neither says that the image a descriptor samples has
        // ever received its whole content. The block atlas is the case that proves it: it is announced one sprite at a
        // time, so an announced generation exists long before any whole supply, and the directly held mirror was then
        // left with a patch (or with nothing at all) while this method answered "the readback is unnecessary" - the
        // terrain sampled undefined texels and drew them as black. A mirror whose whole content never arrived may not
        // have its supply skipped; once it has, the generation comparison below is the economy it was meant to be.
        Entry entry = this.entries.get(glTextureId);
        if (entry == null || !entry.texture.hasFullContent()) {
            skipDecisionLog(glTextureId, "the mirror holds no whole content", false);
            return false;
        }
        // Without a context the captured surface is the only source, and it is already in the image.
        skipDecisionLog(glTextureId, "stub mirror holds whole content", true);
        return true;
    }

    /**
     * Names the decision above when the mirror dump is on ({@code -Dfacet.vulkan.mirrorDump=<dir>}).
     * <p>
     * This method is the gate every directly held texture's readback passes: a "true" here with an image whose whole
     * content never arrived is the defect that draws patches over undefined texels, and a "false" here is the defect
     * that re-reads a texture every frame. The two are one boolean apart in the log, so the boolean is logged with the
     * facts it was made from.
     */
    private void skipDecisionLog(int glTextureId, String why, boolean decision) {
        if (!MIRROR_DUMP_ON || skipDecisionLogs >= 200) {
            return;
        }
        skipDecisionLogs++;
        Entry entry = this.entries.get(glTextureId);
        System.out.println("[Facet] FACET_SKIP_DECISION glTexture=" + glTextureId + " skip=" + decision
                + " because " + why + " entry=" + (entry == null ? "none"
                        : entry.width + "x" + entry.height + " full=" + entry.texture.hasFullContent())
                + " fullyInitialized=" + this.fullyInitialized.contains(glTextureId));
    }

    /** Consumes the CPU application that made a readback unnecessary, so the next write is judged on its own. */
    public void consumeReadback(int glTextureId) {
        // Primitive lookup: a generation of 0 is the array's "none" sentinel, so no boxed null test is needed. This
        // runs once per animated-sprite invalidation (about eleven hundred a run).
        int applied = announcedGenerationOfInt(glTextureId);
        if (applied != 0) {
            setConsumedGeneration(glTextureId, applied);
        }
        this.readbacksSkippedAfterAnnouncement++;
        // The generation being consumed means the pixels the invalidation reported are already in this image, so the
        // stale mark - "the mirror may not match GL" - is false for it and must not send the next lookup into the
        // readback path. Before this was removed, the directly held refresh skipped its readback while the registry's
        // get() still re-uploaded the same texture on the next bind, which is the readback stream that was supposed
        // to be gone: it ran once per animated-sprite invalidation for every texture the immediate path samples.
        this.staleIds.remove(glTextureId);
    }

    /** {@return how many readbacks were skipped because the announced pixels were already in the image}. */
    public int readbacksSkippedAfterAnnouncement() {
        return this.readbacksSkippedAfterAnnouncement;
    }

    /** Records one CPU application into the image, whatever producer it came from. */
    private void recordApplication(int glTextureId, boolean wholeTexture) {
        this.announceCounter = this.announceCounter + 1;
        setAnnouncedGeneration(glTextureId, this.announceCounter);
        Entry entry = this.entries.get(glTextureId);
        if (entry != null) {
            entry.contentVersion = this.nextEntryContentVersion++;
        }
        if (wholeTexture) {
            this.fullyInitialized.add(glTextureId);
            return;
        }
        if (entry != null && entry.texture.hasFullContent()) {
            // The image is sample-ready after either full coverage or a defined blank baseline followed by a patch.
            // Keep the registry's initialization gate aligned with the image; this does not mean the producer wrote
            // every texel of a sparse texture.
            this.fullyInitialized.add(glTextureId);
        }
    }

    /** FBO rendering invalidates the old CPU announcement; future sampling must read the returned game texture. */
    public void invalidateRenderedTexture(int id) {
        removeAnnouncedImage(id);
        this.staleIds.add(id);
    }

    /**
     * Records the image a texture is being uploaded with, so the mirror can be built from it instead of from a readback.
     * <p>
     * The upload hook receives this image - it is the same data GL is about to be given - which is what makes ownership of these
     * textures a change at one hook rather than a subsystem.
     */
    public void announceImage(int glTextureId, java.awt.image.BufferedImage image) {
        // Bounded lifecycle lines with a frame number: the open question is whether a BufferedImage announcement ever
        // arrives for a name an int[] upload previously filled (the panorama PNGs' names were filled by the splash's
        // white dynamic texture). Ordered against the int[] path's own line, this answers it without a hypothesis.
        if (lifecycleLogs < LIFECYCLE_LOG_LIMIT) {
            lifecycleLogs++;
            FacetLogLimiter.emit("[Facet] FACET_LIFECYCLE announceImage id=" + glTextureId
                    + " seq=" + (++this.lifecycleSerial)
                    + " size=" + (image == null ? "null" : image.getWidth() + "x" + image.getHeight())
                    + " hasEntry=" + this.entries.containsKey((int) (glTextureId)));
        }
        if (glTextureId == 0 || image == null) {
            return;
        }
        if (this.externalImages.get((int) (glTextureId)) != null) {
            // The renderer owns this name's image; a CPU-side upload of the same GL texture (the game allocating a
            // framebuffer texture, say) does not describe its content, and storing it would let a later path build a
            // mirror from pixels the image is not made of.
            this.externalInvalidatesIgnored++;
            return;
        }
        if (TexturePrunePolicy.pruneFullyTransparent(image)) {
            // Issue #429 section 14: a fully transparent sheet draws nothing, so its mirror would only cost VRAM and
            // an upload. The announcement is dropped here, before a mirror exists; a texture that later gains pixels
            // is announced again and mirrored then (the decision is per announcement, never permanent).
            this.prunedBlankAnnouncements++;
            return;
        }
        putAnnouncedImage(glTextureId, image);
        this.announcementsById.put(glTextureId, this.announcementsById.get(glTextureId) + 1);
        // A generation, not the image identity: Minecraft updates a DynamicTexture in place, so the same BufferedImage
        // object arrives with different pixels. The generation changes on every announcement and is consumed when the
        // mirror is built from it, which is what makes "already converted this one" safe to skip.
        setAnnouncedGeneration(glTextureId, ++this.announceCounter);
    }

    /**
     * Exact CS_GRAY -> sRGB RGBA8 lookup table for {@link java.awt.image.BufferedImage#TYPE_BYTE_GRAY},
     * matching {@link java.awt.image.BufferedImage#getRGB} bit-for-bit without allocating a temporary int[].
     */
    private static final int[] BYTE_GRAY_RGBA_LUT = buildByteGrayRgbaLut();

    private static int[] buildByteGrayRgbaLut() {
        java.awt.image.BufferedImage ramp = new java.awt.image.BufferedImage(
                256, 1, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
        byte[] data = ((java.awt.image.DataBufferByte) ramp.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < 256; i++) {
            data[i] = (byte) i;
        }
        int[] argb = new int[256];
        ramp.getRGB(0, 0, 256, 1, argb, 0, 256);
        int[] rgba = new int[256];
        for (int i = 0; i < 256; i++) {
            int p = argb[i];
            int r = (p >>> 16) & 0xFF;
            int g = (p >>> 8) & 0xFF;
            int b = p & 0xFF;
            rgba[i] = r | (g << 8) | (b << 16) | 0xFF000000;
        }
        return rgba;
    }

    /** {@return the announced images converted to RGBA bytes}, or null when this texture has none. */
    private java.nio.ByteBuffer rgbaOf(java.awt.image.BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        // The allocation size and every loop bound below are int expressions in w and h. Past 2^29 texels
        // w * h * 4 wraps int while the w * h loop bound does not, so the conversion would write native
        // memory far past a wrapped, undersized buffer and corrupt the allocator's heap - the failure then
        // surfaces later, inside an unrelated allocation (issue #1626). Refuse such an image here, where
        // the refusal is a counted registry failure, instead of allocating a size the loops cannot honour.
        long texels = (long) w * (long) h;
        if (w <= 0 || h <= 0 || texels > Integer.MAX_VALUE / 4) {
            return null;
        }
        java.nio.ByteBuffer out = org.lwjgl.system.MemoryUtil.memAlloc(w * h * 4);
        // One conversion call for the whole image and one pass over a direct buffer: the per-row getRGB plus the ByteBuffer
        // put() per component was five AWT calls per pixel (measured in a JFR of the world window: DirectColorModel.getRGB
        // and friends 5.5% of the client thread, rgbaOf 3.8% inclusive), and it ran on the render thread while the world
        // was being entered.
        int[] pixels;
        java.awt.image.Raster raster = image.getRaster();
        java.awt.image.DataBuffer dataBuffer = raster == null ? null : raster.getDataBuffer();
        if (dataBuffer instanceof java.awt.image.DataBufferByte byteBuffer
                && (image.getType() == java.awt.image.BufferedImage.TYPE_4BYTE_ABGR
                        || image.getType() == java.awt.image.BufferedImage.TYPE_3BYTE_BGR)
                && raster.getMinX() == 0 && raster.getMinY() == 0 && raster.getWidth() == w && raster.getHeight() == h) {
            // The PNGs the font's glyph pages and many Mod textures decode to are byte-interleaved (A,B,G,R or B,G,R),
            // which getRGB converts one pixel at a time through the colour model: BufferedImage.getRGB was ~18% of the
            // client thread while a world was entered (JFR leg entry-jfr2). The bytes are read directly instead.
            byte[] data = byteBuffer.getData();
            boolean alpha = image.getType() == java.awt.image.BufferedImage.TYPE_4BYTE_ABGR;
            int step = alpha ? 4 : 3;
            long address = org.lwjgl.system.MemoryUtil.memAddress(out);
            for (int pixel = 0, at = 0; pixel < w * h; pixel++, at += step) {
                int a = alpha ? data[at] & 0xFF : 0xFF;
                int b = data[at + (alpha ? 1 : 0)] & 0xFF;
                int g = data[at + (alpha ? 2 : 1)] & 0xFF;
                int r = data[at + (alpha ? 3 : 2)] & 0xFF;
                org.lwjgl.system.MemoryUtil.memPutInt(address + pixel * 4L, r | (g << 8) | (b << 16) | (a << 24));
            }
            out.position(0).limit(w * h * 4);
            return out;
        }
        if (dataBuffer instanceof java.awt.image.DataBufferByte byteBuffer
                && image.getType() == java.awt.image.BufferedImage.TYPE_BYTE_GRAY
                && raster.getMinX() == 0 && raster.getMinY() == 0 && raster.getWidth() == w && raster.getHeight() == h
                && byteBuffer.getOffset() == 0 && byteBuffer.getData().length >= w * h) {
            byte[] data = byteBuffer.getData();
            long address = org.lwjgl.system.MemoryUtil.memAddress(out);
            int[] lut = BYTE_GRAY_RGBA_LUT;
            for (int pixel = 0, n = w * h; pixel < n; pixel++) {
                org.lwjgl.system.MemoryUtil.memPutInt(address + pixel * 4L, lut[data[pixel] & 0xFF]);
            }
            out.position(0).limit(w * h * 4);
            return out;
        }
        if (dataBuffer instanceof java.awt.image.DataBufferInt intBuffer
                && image.getType() == java.awt.image.BufferedImage.TYPE_INT_BGR
                && raster.getMinX() == 0 && raster.getMinY() == 0 && raster.getWidth() == w && raster.getHeight() == h
                && intBuffer.getOffset() == 0 && intBuffer.getData().length >= w * h) {
            // TYPE_INT_BGR packs 0x00BBGGRR, which on little-endian already has R in byte 0, G in byte 1, B in byte 2.
            int[] data = intBuffer.getData();
            long address = org.lwjgl.system.MemoryUtil.memAddress(out);
            for (int pixel = 0, n = w * h; pixel < n; pixel++) {
                org.lwjgl.system.MemoryUtil.memPutInt(address + pixel * 4L, data[pixel] | 0xFF000000);
            }
            out.position(0).limit(w * h * 4);
            return out;
        }
        if (GrayAlphaImage.isGrayAlpha(image) && GrayAlphaImage.isPlain(image)) {
            // Item 523 (361-D): the font atlas is announced as neutral gray + alpha (2 B/px held instead of 4). Its
            // colour model defines gray as the sRGB value of all three channels, so this is the ARGB conversion
            // without the 69 MiB int[] that getRGB would build.
            byte[] data = GrayAlphaImage.data(image);
            long address = org.lwjgl.system.MemoryUtil.memAddress(out);
            for (int pixel = 0, at = 0, n = w * h; pixel < n; pixel++, at += 2) {
                int g = data[at] & 0xFF;
                int a = data[at + 1] & 0xFF;
                org.lwjgl.system.MemoryUtil.memPutInt(address + pixel * 4L, g | (g << 8) | (g << 16) | (a << 24));
            }
            out.position(0).limit(w * h * 4);
            return out;
        }
        boolean opaqueIntRgb = false;
        if (dataBuffer instanceof java.awt.image.DataBufferInt intBuffer
                && (image.getType() == java.awt.image.BufferedImage.TYPE_INT_ARGB
                        || image.getType() == java.awt.image.BufferedImage.TYPE_INT_RGB)
                && raster.getMinX() == 0 && raster.getMinY() == 0
                && raster.getWidth() == w && raster.getHeight() == h) {
            // TYPE_INT_ARGB holds straight non-premultiplied ARGB words and TYPE_INT_RGB holds opaque RGB words.
            // TYPE_INT_ARGB_PRE is intentionally excluded so premultiplied mod images fall through to image.getRGB()
            // and get un-premultiplied identically to vanilla TextureUtil.uploadTextureImageAllocate (#1879).
            pixels = intBuffer.getData();
            opaqueIntRgb = image.getType() == java.awt.image.BufferedImage.TYPE_INT_RGB;
        } else {
            pixels = new int[w * h];
            image.getRGB(0, 0, w, h, pixels, 0, w);
        }
        // Stream directly into the off-heap buffer without allocating a duplicate int[] (which cost 69 MiB on a
        // 4096x4224 font atlas) or a DirectIntBufferU wrapper.
        long address = org.lwjgl.system.MemoryUtil.memAddress(out);
        int count = Math.min(w * h, pixels.length);
        if (opaqueIntRgb) {
            for (int pixel = 0; pixel < count; pixel++) {
                int argb = pixels[pixel];
                int rgbaWord = 0xFF000000 | (argb & 0x0000FF00) | ((argb >>> 16) & 0xFF) | ((argb & 0xFF) << 16);
                org.lwjgl.system.MemoryUtil.memPutInt(address + (long) pixel * 4L, rgbaWord);
            }
        } else {
            for (int pixel = 0; pixel < count; pixel++) {
                int argb = pixels[pixel];
                // Little-endian int order in memory is r,g,b,a, so the byte that lands first is the red one.
                int rgbaWord = (argb & 0xFF00FF00) | ((argb >>> 16) & 0xFF) | ((argb & 0xFF) << 16);
                org.lwjgl.system.MemoryUtil.memPutInt(address + (long) pixel * 4L, rgbaWord);
            }
        }
        out.position(0).limit(w * h * 4);
        return out;
    }

    /** Named texture size/format query: the GL-less recording owns it, so never call GL45C under the stub. */
    private static int textureLevelParameter(int glTextureId, int level, int pname) {
        return captureStore().textureLevelParameter(glTextureId, level, pname);
    }

    /** Named texture sampler query: prefer the recorded GL-less state, not the missing native GL context. */
    private static int textureParameter(int glTextureId, int pname) {
        return captureStore().textureParameter(glTextureId, pname);
    }

    /** {@return whether the texture's magnification filter is nearest}, asked of the texture itself, not of a binding. */
    private static boolean nearestFilterOf(int glTextureId) {
        return textureParameter(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER)
                == org.lwjgl.opengl.GL11.GL_NEAREST;
    }

    /**
     * The filter a mirror the registry has to create for an announcement is built with.
     * <p>
     * The texture cannot be asked under the stub - {@code glTexParameteri} is a no-op there, so every texture answers the
     * same value and the real one is gone. The announcement says it instead, by its shape: the writes that cover a whole
     * texture from the origin are the dynamic ones, and the light map - the texture that needs linear - is the one that
     * arrives that way, while a region write is sprite animation into an atlas, which Minecraft samples nearest. Under
     * the bridge the texture's own answer is the real one and is asked exactly as before.
     */
    private static boolean nearestFilterFor(int glTextureId, int x, int y, int width, int height) {
        if (captureStore().textureParameterRecorded(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER)) {
            // The stub records glTexParameteri, so the texture's own answer is real. The record wins over the
            // write-shape inference below: the inference is a guess about which writes are the dynamic ones, and it is
            // kept only for a texture whose MAG_FILTER the game never set.
            return nearestFilterOf(glTextureId);
        }
        return !(x == 0 && y == 0 && width > 0 && height > 0);
    }

    /**
     * The upload the GL stub captured for this texture's level 0.
     * <p>
     * Under the stub there is no driver to read a texture back from. What the stub does hold is the uploads the game
     * itself made into that texture - the bytes GL was handed, converted to RGBA8, top row first, with every sub-image
     * write accumulated into the level's surface. That is the same data the mirror would have been given, and it is a
     * read-only view of the stub's own record: it is not freed here and is only read.
     *
     * @param outWidthHeight receives the captured level-0 width and height
     * @return a read-only RGBA8 buffer positioned at 0, or null when the stub captured nothing for this name
     */
    private static java.nio.ByteBuffer capturedRgbaOf(int glTextureId, int[] outWidthHeight) {
        java.nio.ByteBuffer captured = captureStore().textureUploadRgba8(glTextureId, 0, outWidthHeight);
        int width = outWidthHeight[0];
        int height = outWidthHeight[1];
        if (captured == null || width <= 0 || height <= 0 || captured.remaining() < width * height * 4) {
            return null;
        }
        return captured;
    }

    /**
     * The per-level surfaces the stub captured for a texture, level 0 first, each at half the extent of the one below.
     * <p>
     * This is what lets a mirror hold the game's own mip chain instead of a chain generated here. Minecraft uploads the
     * atlas level by level ({@code TextureUtil.uploadTextureMipmap}), each level generated per sprite
     * ({@code TextureAtlasSprite.generateMipmaps}), and the stub records every one of those uploads separately - so
     * level 4 can be the per-sprite average GL holds rather than a whole-image blit that averages across sprite
     * borders. The walk stops at the first level with no capture, with an extent that is not {@code base >> level}, or
     * with no game pixels (an allocation that no upload ever wrote): a level the game did not write is not content, and
     * the sampler must not be allowed to reach it.
     *
     * The caller already validated level 0, including the announced-write exception for an allocated surface. Keep
     * that exact base snapshot instead of applying the draw-time game-pixel test to it a second time. Higher levels
     * still need game pixels before the sampler can reach them.
     *
     * @return the levels found, always including the caller's validated level 0
     */
    private static java.nio.ByteBuffer[] facet$capturedLevels(int glTextureId, int baseWidth, int baseHeight,
            java.nio.ByteBuffer base) {
        int maxLevels = 1;
        while ((baseWidth >> maxLevels) > 0 && (baseHeight >> maxLevels) > 0) {
            maxLevels++;
        }
        java.nio.ByteBuffer[] found = new java.nio.ByteBuffer[maxLevels];
        found[0] = base;
        int count = 1;
        for (int level = 1; level < maxLevels; level++) {
            int expectedWidth = Math.max(1, baseWidth >> level);
            int expectedHeight = Math.max(1, baseHeight >> level);
            int[] extent = new int[2];
            java.nio.ByteBuffer captured = captureStore().textureUploadRgba8(glTextureId, level, extent);
            if (captured == null || extent[0] != expectedWidth || extent[1] != expectedHeight
                    || captured.remaining() < expectedWidth * expectedHeight * 4
                    || !captureStore().textureLevelHasGamePixels(glTextureId, level)) {
                break;
            }
            found[level] = captured;
            count++;
        }
        if (count == maxLevels) {
            return found;
        }
        java.nio.ByteBuffer[] truncated = new java.nio.ByteBuffer[Math.max(1, count)];
        System.arraycopy(found, 0, truncated, 0, count);
        return truncated;
    }

    /**
     * Fills a mirror from the upload the stub captured, without reading anything back from GL.
     * <p>
     * This is the source the announcements do not cover. The block atlas is uploaded one sprite at a time and never
     * announced whole, and a patch on its own cannot establish a mirror - the rules below refuse one before the image's
     * whole content arrived - so the captured surface, which is the whole thing as GL received it, is what makes such a
     * texture usable under the stub. Once a mirror holds a whole image it is left alone: re-copying the captured surface
     * on every invalidation would cost a full texture transfer per animated write, and the announcements keep it current.
     * <p>
     * The size comes from the capture itself, checked against every size already established for the texture: a capture
     * whose extent disagrees with a size the registry knows, or with the extent the stub recorded for the level, describes
     * a surface other than the whole one, and filling with it would mark texels that never arrived as content. A recorded
     * 1 is not a known size: the stub answers 0 when it recorded nothing at all, and desktop GL lets the game re-specify a
     * level at another size, so a 1x1 record can predate the whole image or be a placeholder allocation. Only a record
     * above 1 on both axes is compared; anything else leaves the capture free to establish the mirror.
     * <p>
     * <b>A surface with no game pixels is not content, except when the game is announcing the write that fills it.</b>
     * {@code glTexImage2D} with a NULL data pointer lays down zeros so that the sub-image writes that follow have a
     * surface; a draw-time lookup that took those zeros for content is how two 1280x720 colour textures and the light
     * map's first read came to hold {@code opaque=0} over {@code full=true}. But the atlas and the light map are filled
     * through a hook that runs at the <em>head</em> of the upload call, one instruction before the write - the zero
     * surface is then exactly the thing the announced patch is about to land on, and refusing it would cost the atlas
     * its whole chain (measured: every later patch refused as "before initialization"). {@code gameWritesThisLevel}
     * carries which of the two a caller is: true from the announce paths, false from every lookup.
     *
     * @param nearestFilter the filter for a mirror this call has to create; see {@link VulkanGlTexture#create}
     * @param gameWritesThisLevel whether the game has just announced a write into this level, which is evidence that the
     *                            surface is about to hold game pixels even though the captured surface has none yet
     * @return whether the mirror was filled
     */
    private boolean fillFromCapture(int glTextureId, boolean nearestFilter, boolean gameWritesThisLevel) {
        Integer id = Integer.valueOf(glTextureId);
        Entry known = this.entries.get((int) (id));
        if (known != null && known.texture.hasFullContent()) {
            return false;
        }
        int[] extent = new int[2];
        java.nio.ByteBuffer rgba = capturedRgbaOf(glTextureId, extent);
        if (rgba == null) {
            return false;
        }
        if (!gameWritesThisLevel && !captureStore().textureLevelHasGamePixels(glTextureId, 0)) {
            // A surface exists but the game never wrote a pixel into it: it is the zero fill an allocation with a NULL
            // data pointer leaves so that later sub-image writes have somewhere to land. Copying it would mark a mirror
            // whole over an image no upload ever filled, and the sampling side would draw those zeros as content. Two
            // frame-sized colour textures and the light map's first read arrived exactly this way. Refused and counted:
            // the mirror keeps whatever it had, and the announcement carrying the real pixels fills it as before.
            this.capturesRefusedWithoutGamePixels++;
            if (captureStore().textureAllocatedWithoutData(glTextureId)
                    || captureStore().textureLevelAllocatedWithoutPixels(glTextureId, 0)) {
                // The render-target idiom: GL reserves the level with NULL data and a framebuffer renders into it. The
                // content is not late, it never comes through an upload, so this is a deferred fill rather than a miss.
                this.noteMirrorDeferred(glTextureId, extent[0], extent[1],
                        "level allocated with no data; its content arrives when a framebuffer renders into it");
            } else {
                this.rejectPatch("GL-less mirror: the captured surface for GL texture " + glTextureId + " is " + extent[0]
                        + "x" + extent[1] + " with no game pixels (an allocation with a NULL data pointer) and nothing"
                        + " announced a write into it; a mirror is not built from it");
            }
            return false;
        }
        try {
            if (known != null && known.width > 1 && known.height > 1
                    && (known.width != extent[0] || known.height != extent[1])) {
                this.rejectPatch("GL-less mirror: the captured upload for GL texture " + glTextureId + " is "
                        + extent[0] + "x" + extent[1] + " against a mirror of " + known.width + "x" + known.height);
                return false;
            }
            Entry entry = known;
            if (entry == null) {
                // The stub records a level's extent from its allocation even when that allocation carried no pixels -
                // the atlas allocates first and uploads sprite by sprite - so a capture whose extent disagrees with
                // that record is a sub-image that arrived before the surface was known. Taking it would build a mirror
                // the size of one sprite and mark it whole, which is worse than having none. A dimension of 1 is not a
                // record either: 0 is what the stub answers when it recorded nothing, and a 1x1 allocation (or a level
                // the game re-specified at another size) says nothing about the whole image.
                int recordedWidth = textureLevelParameter(glTextureId, 0,
                        org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
                int recordedHeight = textureLevelParameter(glTextureId, 0,
                        org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
                if (recordedWidth > 1 && recordedHeight > 1
                        && (recordedWidth != extent[0] || recordedHeight != extent[1])) {
                    this.rejectPatch("GL-less mirror: the captured upload for GL texture " + glTextureId + " is "
                            + extent[0] + "x" + extent[1] + " against a recorded size of " + recordedWidth + "x"
                            + recordedHeight + "; a partial capture is not used");
                    return false;
                }
                VulkanGlTexture texture = VulkanGlTexture.create(this.context, extent[0], extent[1], nearestFilter,
                        wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S),
                        wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T));
                entry = facet$installEntry(glTextureId, extent[0], extent[1], texture);
                this.mutations++;
        facet$dropMemoFor(glTextureId);
                this.mirrorCount++;
            }
            // The R-125 write journal arms here, before the fill, as it does at every door
            // that creates or fills a mirror. It used to arm only in imageFor and in the
            // atlas refresh, but a mirror is normally established through these fill doors
            // first - the atlas's whole supply (announcements, then this captured surface)
            // flowed in and finished before either arming seat ran, so the journal recorded
            // writes=0 for a run whose symptom had reproduced, and its silence could not be
            // read as "no write landed" (XA-DISCRIMINATOR-VERDICTS-2026-11-29, judgment 1).
            // Arming at the door puts the establishment supply itself in the journal's head.
            AtlasWriteJournal.watch(entry.texture, glTextureId);
            // A mirror filled from a captured surface takes the game's own per-level data; the atlas is
            // the texture this matters for, as every other captured fill has one level.
            java.nio.ByteBuffer[] levels = facet$capturedLevels(glTextureId, extent[0], extent[1], rgba);
            int appliedLevels = entry.texture.uploadCapturedLevels(glTextureId, extent[0], extent[1], levels,
                    levels.length);
            if (appliedLevels == 0) {
                // The content was already in the image, so it needs no second transfer and no second count.
                this.imageUploadsSkipped++;
                return true;
            }
            // The metadata follows the image: a full upload may resize the Vulkan image, and a stale entry size then
            // makes every later patch's bounds and whole-texture check wrong (audit A07).
            this.imageUploads++;
            entry.width = extent[0];
            entry.height = extent[1];
            // No bindless re-registration here: if the upload resized the image, the recreation
            // rewrote the slot itself through the handle-replacement hook (see facet$installEntry).
            // The whole level-0 surface arrived from a CPU-side producer, so this is an initialization: the generation a
            // skipped readback reads is bumped and the registry records the image as established, exactly as a
            // whole-texture announcement does.
            recordApplication(glTextureId, true);
            this.staleIds.remove(id);
            this.filledFromCapture++;
            if (MIRROR_REACH_OVERRIDE > 0) {
                entry.texture.forceSamplerReach(MIRROR_REACH_OVERRIDE);
            }
            facet$noteMirrorSource(glTextureId, "capture", extent[0], extent[1], rgba, appliedLevels);
            return true;
        } catch (RuntimeException | LinkageError error) {
            this.failureCount++;
            this.lastFailure = "captured upload for GL texture " + glTextureId + ": " + error;
            return false;
        }
    }

    /** Builds or refreshes a mirror from an image the upload hook handed over, without reading anything back from GL. */
    private VulkanGlTexture fromImage(int glTextureId, java.awt.image.BufferedImage image, boolean nearestFilter) {
        int width = image.getWidth();
        int height = image.getHeight();
        if (width <= 0 || height <= 0) {
            this.failureCount++;
            this.lastFailure = "announced image for GL texture " + glTextureId + " is " + width + "x" + height;
            return null;
        }
        java.nio.ByteBuffer rgba = rgbaOf(image);
        if (rgba == null) {
            this.failureCount++;
            this.lastFailure = "announced image for GL texture " + glTextureId + " is " + width + "x" + height
                    + ", past the RGBA conversion size limit";
            return null;
        }
        try {
            Entry entry = this.entries.get((int) (glTextureId));
            VulkanGlTexture texture = entry != null ? entry.texture : null;
            boolean newlyCreated = false;
            if (texture == null) {
                int wrapS = wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S);
                int wrapT = wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T);
                texture = VulkanGlTexture.create(this.context, width, height, nearestFilter, wrapS, wrapT);
                newlyCreated = true;
            }
            if (ANNOUNCE_EXTENT_LOGS < 32) {
                ANNOUNCE_EXTENT_LOGS++;
                System.out.println("[Facet] FACET_ANNOUNCE_EXTENT id=" + glTextureId + " announced=" + width + "x"
                        + height + " image=" + texture.width() + "x" + texture.height()
                        + " rebuild=" + (texture.width() != width || texture.height() != height));
            }
            // The R-125 write journal arms before this door's fill, as at every fill door
            // (see fillFromCapture): an announced whole image is an establishment supply.
            AtlasWriteJournal.watch(texture, glTextureId);
            boolean uploaded;
            try {
                uploaded = texture.uploadFromNamedImage(glTextureId, width, height, rgba);
            } catch (RuntimeException | LinkageError uploadErr) {
                if (newlyCreated) {
                    try { texture.delete(); } catch (RuntimeException | LinkageError ignored) {}
                }
                throw uploadErr;
            }
            if (newlyCreated) {
                // Wave 18: publish into entries only after uploadFromNamedImage has enqueued and flushed the
                // UNDEFINED -> SHADER_READ_ONLY_OPTIMAL transition, so FullFrameRenderThread cannot sample an
                // UNDEFINED image (fixes BSL frame-13 VUID-vkCmdDraw-None-09600).
                entry = facet$installEntry(glTextureId, width, height, texture);
                this.mutations++;
                facet$dropMemoFor(glTextureId);
                this.mirrorCount++;
            }
            if (uploaded) {
                // Counted only when the pixels were transferred, and the metadata follows the image: a full upload may resize
                // the Vulkan image, and a stale entry size then makes every later patch bounds check wrong (audit A07).
                this.imageUploads++;
                entry.width = width;
                entry.height = height;
                facet$noteMirrorSource(glTextureId, "announcement", width, height, rgba);
                // The announcement carries the whole texture - announceImage is only ever reached by a full upload -
                // so a successful conversion is an initialization, the same fact the readback path records. Without
                // this mark the image holds full content while fullyInitialized does not know it, and every later
                // partial patch is refused as "before initialization" - which is exactly where the atlas's animated
                // sprite writes were landing and being read back instead.
                markFullyInitialized(glTextureId);
                // No bindless re-registration here: if the upload resized the image, the
                // recreation rewrote the slot itself through the handle-replacement hook.
            } else {
                this.imageUploadsSkipped++;
            }
            // The stale mark is cleared here as well as in the patch path. Without this the image is applied and the texture is
            // still marked stale, so the very next lookup refreshes it - from the readback - and the announcement's work is
            // thrown away. That was the whole of the remaining stream: all nine hundred and eighty refreshes came from this
            // origin, which is the one origin whose writes are announced.
            this.staleIds.remove(glTextureId);
            return texture;
        } catch (RuntimeException | LinkageError error) {
            this.failureCount++;
            this.lastFailure = "announced image for GL texture " + glTextureId + ": " + error;
            return null;
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(rgba);
        }
    }

    /**
     * Converts the animation method's pixel array into the RGBA bytes this renderer uploads.
     * <p>
     * The array is {@code int[mipLevel][y * width + x]}: the first index is the mip level and the second is a **flat** texel
     * offset, not a row. Level 0 is the patch being written. ARGB comes in and RGBA goes out, matching both the readback path
     * and the image path. This is static and device-free on purpose: it is the piece the CPU contract check exercises.
     * <p>
     * A producer that holds the pixels as one flat {@code int[]} - a {@code DynamicTexture}, or
     * {@code TextureUtil.func_110988_a} - passes that array as the single level-0 entry
     * ({@code new int[][] { pixels }}). Splitting it into one {@code int[]} per row instead makes {@code data[0]} a single
     * row, and every texel past it is then written as a zero: that is how the light map's mirror came to hold row 0 and
     * fifteen transparent rows, and why the terrain sampled black.
     *
     * @return the number of texels written
     */
    public static int toRgba(int[][] data, int width, int height, java.nio.ByteBuffer out) {
        return toRgba(data, 0, width, height, out);
    }

    /**
     * Converts one mip level of the animation method's array into RGBA bytes.
     * <p>
     * Same shape as {@link #toRgba(int[][], int, int, java.nio.ByteBuffer)} with the outer index selected: level 0 is
     * the patch being written, level {@code i} is the same patch at its scaled extent. A level the producer did not
     * supply - an index past the array, or a {@code null} entry - converts to zeroes and is refused by the caller
     * before it reaches the image, rather than being written as transparent texels.
     *
     * @param level the mip level to read out of {@code data}
     * @return the number of texels written
     */
    public static int toRgba(int[][] data, int level, int width, int height, java.nio.ByteBuffer out) {
        if (width <= 0 || height <= 0) {
            return 0;
        }
        int total = width * height;
        int[] texels = data != null && level >= 0 && level < data.length ? data[level] : null;
        int available = texels == null ? 0 : Math.min(total, texels.length);
        // Fast path for direct buffers on little-endian hosts: writes [R, G, B, A] bytes directly as native 0xAABBGGRR
        // without per-texel ByteBuffer bounds checks or Integer.reverseBytes.
        if (out.isDirect() && java.nio.ByteOrder.nativeOrder() == java.nio.ByteOrder.LITTLE_ENDIAN
                && (long) out.remaining() >= ((long) total << 2)) {
            long addr = org.lwjgl.system.MemoryUtil.memAddress(out);
            for (int i = 0; i < available; i++) {
                int argb = texels[i];
                int abgr = (argb & 0xFF00FF00) | ((argb & 0x00FF0000) >>> 16) | ((argb & 0x000000FF) << 16);
                org.lwjgl.system.MemoryUtil.memPutInt(addr + ((long) i << 2), abgr);
            }
            if (available < total) {
                org.lwjgl.system.MemoryUtil.memSet(addr + ((long) available << 2), 0, (long) (total - available) << 2);
            }
            out.position(out.position() + (total << 2));
            return total;
        }
        // Fallback for heap buffers, big-endian hosts, or undersized buffers (preserves BufferOverflowException).
        boolean little = out.order() == java.nio.ByteOrder.LITTLE_ENDIAN;
        for (int i = 0; i < total; i++) {
            int argb = i < available ? texels[i] : 0;
            if (little) {
                int abgr = (argb & 0xFF00FF00) | ((argb & 0x00FF0000) >>> 16) | ((argb & 0x000000FF) << 16);
                out.putInt(abgr);
            } else {
                int rgba = ((argb >> 16) & 0xFF) << 24 | ((argb >> 8) & 0xFF) << 16 | (argb & 0xFF) << 8
                        | ((argb >>> 24) & 0xFF);
                out.putInt(rgba);
            }
        }
        return total;
    }

    /**
     * Replaces a mirror's content with pixels the caller already has, when the write covers the whole texture.
     * <p>
     * The animation path writes through {@code TextureUtil.func_147955_a}, which takes the pixels and the region and writes into
     * whatever texture is bound. A region that covers the texture is the light map and every small dynamic texture, and for
     * those this is a complete replacement - no readback, and the same data GL was given. A partial region is left to the
     * readback, because a patch would need the mirror's previous content and that is what the readback is for - and under
     * the GL stub, where a readback delivers no pixels, the captured surface is what supplies that previous content
     * instead, before the patch lands on it.
     *
     * @return whether the mirror was updated from these pixels
     */
    /**
     * The patch seat's own answer for the most recent {@link #announceFullPixels} call:
     * 1 when the levels upload (or the whole-image upload) applied, 0 when it refused, and
     * -1 when the call ended before any upload was attempted - the external-image answer
     * above all, which returns {@code true} without applying anything. The announce's own
     * boolean cannot carry this distinction, and the R-161 ring's ANN line reads it
     * separately (NEON-PORTAL-B2-RULING-2026-11-30 section 3).
     */
    private int lastAnnouncePatchResult = -1;

    /** See {@link #lastAnnouncePatchResult}. */
    public int lastAnnouncePatchResult() {
        return this.lastAnnouncePatchResult;
    }

    public boolean announceFullPixels(int glTextureId, int[][] data, int width, int height, int x, int y) {
        this.lastAnnouncePatchResult = -1;
        if (this.externalImages.containsKey((int) (glTextureId))) {
            // Same rule as announceImage: the pixels of a published image are the ones its owner rendered into it,
            // and an upload the game makes to the same GL name is not that content. Answered as "nothing to do" so
            // no caller falls back to a readback that cannot deliver either.
            this.externalInvalidatesIgnored++;
            return true;
        }
        if (glTextureId == 0 || data == null) {
            this.rejectPatch("no texture id or no data (id=" + glTextureId + ", data=" + (data == null ? "null" : "present") + ")");
            return false;
        }
        Entry entry = this.entries.get((int) (glTextureId));
        if (entry == null) {
            // Under the stub nothing can read this texture back, so the pixels the registry already holds establish the
            // mirror before any size is asked of GL: the captured surface carries the pixels and their extent together.
            // This is what makes the block atlas work at all - it is uploaded one sprite at a time and never announced
            // whole, and a patch alone is refused below because the image's whole content never arrived.
            if (fillFromCapture(glTextureId, nearestFilterFor(glTextureId, x, y, width, height), true)) {
                entry = this.entries.get((int) (glTextureId));
            }
        }
        if (entry == null) {
            // The announcement arrives before the draw path has ever asked for this texture, which is the normal order for an
            // atlas animation. Creating the mirror here needs the texture's full size and its magnification filter, and a
            // patch carries neither - so both are asked of the texture itself, not of whatever happens to be bound. The
            // bound-read this used to do asked the wrong texture and produced a nearest-filtered image for textures that
            // need linear (the light map): the draw path then had to throw the image away to get the right filter.
            int textureWidth = textureLevelParameter(glTextureId, 0,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
            int textureHeight = textureLevelParameter(glTextureId, 0,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
            if ((textureWidth <= 0 || textureHeight <= 0)
                    && x == 0 && y == 0 && width > 0 && height > 0) {
                // A whole-texture write anchored at the origin, which is how a dynamic texture reaches this method - the
                // light map above all. Its dimensions ARE the texture's, so the announcement answers the size question
                // itself; asking GL instead is what refused these writes as "0x0" whenever the stub had recorded no
                // upload for the name (the stub's own texture binding record can miss a bind the state manager skipped).
                textureWidth = width;
                textureHeight = height;
            }
            if (textureWidth <= 0 || textureHeight <= 0) {
                this.failureCount++;
                this.lastFailure = "announced pixels for GL texture " + glTextureId + " whose size is "
                        + textureWidth + "x" + textureHeight;
                // Nothing announced a size, nothing captured one, and the stub's record has none: there is nothing
                // left to build an image from, and the mirror stays absent rather than being guessed at.
                this.readbacksSkippedWithoutContent++;
                this.rejectPatch("GL-less mirror: announced " + width + "x" + height + " at " + x + "," + y
                        + " for GL texture " + glTextureId + ", whose size no source answers");
                return false;
            }
            int wrapS = wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S);
            int wrapT = wrapAddressMode(glTextureId, org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T);
            try {
                VulkanGlTexture created = VulkanGlTexture.create(this.context, textureWidth, textureHeight,
                        nearestFilterFor(glTextureId, x, y, width, height), wrapS, wrapT);
                entry = facet$installEntry(glTextureId, textureWidth, textureHeight, created);
                this.mutations++;
        facet$dropMemoFor(glTextureId);
                this.mirrorCount++;
                this.createdByAnnouncement++;
            } catch (RuntimeException | LinkageError error) {
                this.failureCount++;
                this.lastFailure = "mirror for GL texture " + glTextureId + " from an announcement: " + error;
                return false;
            }
        }
        boolean wholeTexture = x == 0 && y == 0 && entry.width == width && entry.height == height;
        if (!wholeTexture && !this.fullyInitialized.contains(glTextureId)) {
            // Under the stub a level whose extent the game already allocated is defined GL state - allocated with
            // undefined content, modelled as zeros - and a patch into it is a legal write, not a guess at an image
            // nobody sized. Accepting it is also the only way the coverage rule above can ever reach "full" for an
            // atlas that is uploaded one sprite at a time and never announced whole: refusing here deadlocked the
            // 8192x8192 block atlas at 35,389 refused patches and a 43%-black frame.
            boolean extentRecorded = captureStore().textureLevelParameter(glTextureId, 0,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH) > 0;
            if (!extentRecorded) {
                // A partial patch into an image that has never been filled whole would sit next to undefined texels. The draw
                // path already refuses such a mirror (hasFullContent), so applying it would only make the state dishonest:
                // the pixels are not sampled, and the bookkeeping would claim the image is up to date. Refusing here keeps
                // the readback as the one way such a texture gets established - and under the stub, where there is no
                // readback, the captured surface above is the way that image gets established instead.
                this.patchesBeforeInitialization++;
                this.rejectPatch("partial patch " + width + "x" + height + " at " + x + "," + y
                        + " before the image for GL texture " + glTextureId + " was initialized");
                this.readbacksSkippedWithoutContent++;
                return false;
            }
        }
        if (!wholeTexture && (x < 0 || y < 0 || x + width > entry.width || y + height > entry.height)) {
            this.rejectPatch("region " + width + "x" + height + " at " + x + "," + y + " outside the mirror "
                    + entry.width + "x" + entry.height);
            return false;
        }
        // How many mip levels this announcement carries, using Minecraft's own rule: uploadTextureMipmap walks
        // data[level] and breaks as soon as a scaled extent reaches zero. A null entry stops the walk for the same
        // reason it would stop the GL upload - there is no data for that level and none for any level above it. The
        // walk's result is the producer's chain depth: Minecraft's TextureAtlasSprite generates a chain per animated
        // frame (TextureUtil.generateMipmapData) and uploadTextureMipmap hands every level of it over, so an animated
        // sprite normally announces five levels for a 16x16 sprite - not one.
        int producerDepth = 0;
        for (int level = 0; level < data.length; level++) {
            if ((width >> level) <= 0 || (height >> level) <= 0 || data[level] == null) {
                break;
            }
            producerDepth++;
        }
        if (producerDepth == 0) {
            this.failureCount++;
            this.lastFailure = "announced pixels for GL texture " + glTextureId + " carry no level-0 data";
            this.rejectPatch("announced " + width + "x" + height + " at " + x + "," + y + " for GL texture "
                    + glTextureId + " carry no level-0 data");
            return false;
        }
        // A region patch applies every level the producer sent, each at its own scaled region: that is what keeps the
        // levels the sampler can reach in step with level 0 (audit N07). A whole-texture write keeps the generated
        // chain instead - level 0 is copied and the levels above it are regenerated from it, which is the
        // configuration this project measured as the closest to the GL reference, and leaves no level stale. The
        int appliedLevels = wholeTexture ? 1 : producerDepth;
        this.lastAnnouncedAppliedLevels = appliedLevels;
        java.nio.ByteBuffer[] levelBytes = this.announceLevelBytes;
        if (levelBytes.length < appliedLevels) {
            levelBytes = new java.nio.ByteBuffer[appliedLevels];
            this.announceLevelBytes = levelBytes;
        }
        // The R-125 write journal arms before this door's fill, as at every fill door
        // (see fillFromCapture): an announced patch is a write the record has to see.
        AtlasWriteJournal.watch(entry.texture, glTextureId);
        try {
            for (int level = 0; level < appliedLevels; level++) {
                int levelWidth = width >> level;
                int levelHeight = height >> level;
                java.nio.ByteBuffer buffer = announceScratch(level, levelWidth * levelHeight * 4);
                levelBytes[level] = buffer;
                // The array the animation method passes is int[mipLevel][y * width + x], not an array of rows. The first
                // index is the mip level and the second is the flat texel index, so level 0 is the whole patch and the
                // indexing below is one-dimensional. Treating data[row] as a row read the wrong texels for every patch
                // of every animated sprite, and a producer that splits a flat int[] that way loses every row but the
                // first - see toRgba's own note.
                toRgba(data, level, levelWidth, levelHeight, buffer);
                buffer.flip();
            }
            long applicationStart = System.nanoTime();
            if (wholeTexture) {
                this.lastAnnouncePatchResult =
                        entry.texture.uploadFromNamedImage(glTextureId, width, height, levelBytes[0]) ? 1 : 0;
            } else {
                // The patch seat's own answer, kept: this call's caller (and the R-161 ring
                // through it) reads whether the levels actually landed, which the announce's
                // aggregate boolean does not say.
                this.lastAnnouncePatchResult = entry.texture.uploadPatchedLevels(
                        width, height, x, y, levelBytes, appliedLevels, glTextureId) ? 1 : 0;
            }
            long applicationNanos = System.nanoTime() - applicationStart;
            if (wholeTexture) {
                this.fullImageCount++;
                this.fullImageBytes += (long) width * height * 4L;
                this.fullImageNanos += applicationNanos;
            } else {
                this.patchCount++;
                this.patchBytes += (long) width * height * 4L;
                this.patchNanos += applicationNanos;
                logPatchLevelContract(glTextureId, width, height, x, y, appliedLevels, producerDepth,
                        entry.texture.mipLevels());
            }
            this.imageUploads++;
            this.staleIds.remove(glTextureId);
            recordApplication(glTextureId, wholeTexture);
            if (wholeTexture) {
                facet$noteMirrorSource(glTextureId, "announced-int[]", width, height, levelBytes[0]);
            }
            // Which source filled the mirror: the game's pixels, not a readback.
            this.filledFromAnnouncement++;
            return true;
        } catch (RuntimeException | LinkageError error) {
            this.failureCount++;
            this.lastFailure = "announced pixels for GL texture " + glTextureId + ": " + error;
            this.rejectPatch("conversion or upload failed: " + error);
            return false;
        }
    }

    /**
     * Per-level conversion buffers for {@link #announceFullPixels}, reused: the light map announces every tick and each
     * animated sprite every frame change, and each call used to allocate and free a native buffer per level. The
     * consumers (the hash, the staging copy, the source note) read the buffer before the call returns and keep no
     * reference, so one buffer per level serves every call. Limited to the call's own byte count each time.
     */
    private java.nio.ByteBuffer[] announceScratch = new java.nio.ByteBuffer[0];
    private java.nio.ByteBuffer[] announceLevelBytes = new java.nio.ByteBuffer[16];
    private int lastAnnouncedAppliedLevels;

    /** {@return how many mip levels the last successful {@link #announceFullPixels} call applied}. */
    public int lastAnnouncedAppliedLevels() {
        return this.lastAnnouncedAppliedLevels;
    }

    private java.nio.ByteBuffer announceScratch(int level, int bytes) {
        if (level >= this.announceScratch.length) {
            this.announceScratch = java.util.Arrays.copyOf(this.announceScratch, level + 1);
        }
        java.nio.ByteBuffer buffer = this.announceScratch[level];
        if (buffer == null || buffer.capacity() < bytes) {
            // Allocate the replacement before freeing the old buffer (hardening, issue #1626): if memAlloc
            // throws OutOfMemoryError after the free, the field would keep pointing at the freed buffer and
            // the next announce (or the shutdown sweep) would free it a second time. Allocating first leaves
            // the field holding the still-valid old buffer when the allocation fails.
            java.nio.ByteBuffer fresh = org.lwjgl.system.MemoryUtil.memAlloc(Math.max(bytes, 1));
            if (buffer != null) {
                org.lwjgl.system.MemoryUtil.memFree(buffer);
            }
            buffer = fresh;
            this.announceScratch[level] = buffer;
        }
        buffer.clear();
        buffer.limit(bytes);
        return buffer;
    }

    /**
     * Names the mip-level contract of one animated patch, once per GL texture (audit N07).
     * <p>
     * The question this answers in a run's log is the one the audit raised: which levels did the announcement update,
     * and what does the sampler therefore read? {@code appliedLevels} is what went into the image,
     * {@code producerDepth} is how deep the producer's own chain went, and {@code mirrorLevels} is how many levels
     * this image has. A level between {@code appliedLevels} and {@code producerDepth} keeps the content
     * the last whole upload or patch put there,
     * which is exactly what the GL texture holds for the same level after the same {@code glTexSubImage2D} call. A
     * level above {@code producerDepth} is outside the sprite's own chain and is not a staleness claim; the census
     * counts it separately and names the sampler's reach.
     */
    private void logPatchLevelContract(int glTextureId, int width, int height, int x, int y, int appliedLevels,
            int producerDepth, int mirrorLevels) {
        if (this.patchLevelLogDone) {
            return;
        }
        int count = this.patchLevelLogged.get(glTextureId);
        // The first few patches of a texture, not just the first: the census is cumulative, so one sample cannot show
        // the levels catching up across an animation.
        if (count >= 3 || (count == 0 && this.patchLevelLogged.size() >= 8)) {
            return;
        }
        int next = count + 1;
        this.patchLevelLogged.put(glTextureId, next);
        if (next == 3 && ++this.patchLevelLoggedSaturated >= 8) {
            this.patchLevelLogDone = true;
        }
        System.out.println("[Facet] FACET_MIRROR_PATCH glTexture=" + glTextureId + " region=" + width + "x" + height
                + " at " + x + "," + y + " producerDepth=" + producerDepth + " appliedLevels=" + appliedLevels
                + " mirrorLevels=" + mirrorLevels + " patch#" + next
                + " (each applied level is written at x>>level,width>>level; a level above the producer's chain is"
                + " outside this sprite and is not what the sampler reads at this LOD clamp)"
                + " census[" + VulkanGlTexture.mirrorLevelSummary() + "]");
    }

    /** GL names whose per-level patch contract has been printed, with how many times, so an animation cannot flood the log. */
    private final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap patchLevelLogged =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    private int patchLevelLoggedSaturated;
    private boolean patchLevelLogDone;

    /**
     * Reports a refused patch once per reason.
     * <p>
     * The counter said a hundred and six patches were applied against nearly five thousand refreshes that still read back, and
     * the three refusal conditions said nothing about which one was responsible. This is the instrument that has answered every
     * question on this path for ten rounds.
     */
    private void rejectPatch(String reason) {
        if (this.patchRejections.size() < 8 && this.patchRejections.add(reason)) {
            System.out.println("[Facet] FACET_PATCH_REJECTED " + reason);
        }
    }

    /**
     * {@return whether this name holds an announced whole surface of exactly this extent}.
     * <p>
     * Asked by a supply the readback could not answer: an announcement is a whole surface by definition - the upload
     * hook hands over the image the game is uploading - so applying it needs no backlog drain and no capture read. The
     * question is deliberately narrower than calling {@link #applyAnnouncedTo} itself, for two reasons. Its capture
     * branch probes the stub and records what that probe means (a deferral, a refused patch) for the caller that has no
     * other source, and a caller with a fallback of its own must not write those conclusions for it. And an
     * announcement is a statement about the surface at the moment it was made: the atlas is announced once and then
     * re-stitched, so a held announcement whose extent disagrees with the one the stub records for this name describes
     * an older surface, and resizing a directly sampled mirror to it would sample the atlas with the wrong tile
     * geometry. The same rule {@code fillFromCapture} applies to a captured surface, and a dimension of 1 is not a
     * record there either.
     */
    public boolean hasAnnouncedImageOfExtent(int glTextureId, int width, int height) {
        java.awt.image.BufferedImage image = currentAnnouncedImage(glTextureId);
        if (image == null) {
            return false;
        }
        return (width <= 1 || image.getWidth() == width) && (height <= 1 || image.getHeight() == height);
    }

    /**
     * Applies an announced image to a texture this registry does not own.
     * <p>
     * The block atlas and the light map are held directly by the backend rather than through this registry, and they refreshed
     * with a readback on every animation - about eleven hundred of them a run - without ever consulting an announcement. The
     * light map is a whole-texture write, so the same pixel path serves it.
     * <p>
     * Under the GL stub, when no announced image exists, the upload the stub captured is applied instead: the block atlas
     * never announces a whole image - it is uploaded one sprite at a time - so the captured surface is the only source
     * that can establish its mirror, and the caller's fallback would be a readback that delivers nothing.
     *
     * @return whether pixels the registry already held were applied
     */
    public boolean applyAnnouncedTo(VulkanGlTexture target, int glTextureId) {
        if (target == null) {
            return false;
        }
        java.awt.image.BufferedImage image = currentAnnouncedImage(glTextureId);
        if (image != null) {
            java.nio.ByteBuffer rgba = rgbaOf(image);
            if (rgba == null) {
                this.failureCount++;
                this.lastFailure = "announced image for directly held GL texture " + glTextureId + " is "
                        + image.getWidth() + "x" + image.getHeight() + ", past the RGBA conversion size limit";
                return false;
            }
            // The R-125 write journal arms before this fill too (see fillFromCapture): the
            // establishment supply's announced-fallback arm lands its pixels through here.
            AtlasWriteJournal.watch(target, glTextureId);
            try {
                // Name the target before the unnamed upload, as the capture door now does:
                // the dump this fill writes is named from the texture's label, and a directly
                // held texture filled from an announcement otherwise dumps under -1 or a
                // stale name (glprobe evolution stage 1, design section 4.1 item 4).
                target.noteGlTextureName(glTextureId);
                boolean uploaded = target.uploadFromImage(image.getWidth(), image.getHeight(), rgba);
                if (!uploaded) {
                    this.imageUploadsSkipped++;
                    return true;
                }
                this.imageUploads++;
                // The record follows the image: uploadFromImage recreates the Vulkan image when the announced extent
                // differs from the one the entry was built at, and a stale entry size then makes every later patch's
                // bounds and whole-texture check wrong (audit A07) - the rule fromImage and fillFromCapture already
                // follow, and the one place it was missing. Only this name's own image is a record this class keeps; a
                // target it does not own has none.
                Entry recorded = this.entries.get((int) (glTextureId));
                if (recorded != null && recorded.texture == target) {
                    recorded.width = image.getWidth();
                    recorded.height = image.getHeight();
                }
                // Same contract as the int[][] producer: the pixels are in the image the descriptors sample, so the invalidation
                // that follows does not need to read the texture back.
                recordApplication(glTextureId, true);
                removeAnnouncedImage(glTextureId);
                this.filledFromAnnouncement++;
                return true;
            } catch (RuntimeException | LinkageError error) {
                this.failureCount++;
                this.lastFailure = "announced image for directly held GL texture " + glTextureId + ": " + error;
                return false;
            } finally {
                org.lwjgl.system.MemoryUtil.memFree(rgba);
            }
        }
        // The capture branch only ever touches the registry's own image: a target that is not this texture's mirror is
        // left to its owner, because filling a foreign image from these pixels would need bookkeeping the entry does not
        // have. The backend holds these textures through imageFor(), so the target is the object the entry created - and
        // because that guard rules out creating a mirror here, the filter argument below is never read.
        Entry entry = this.entries.get((int) (glTextureId));
        if (entry != null && entry.texture == target) {
            if (fillFromCapture(glTextureId, false, false)) {
                return true;
            }
            if (target.hasFullContent()) {
                // This mirror already holds a whole image from an earlier supply, so there is nothing to hand over and
                // nothing was withheld. Answering false here would send the caller into the readback it must not take;
                // the same "the content is already in the image" answer the announced-image branch above gives applies.
                return true;
            }
        }
        // Nothing to hand over at all, and under the stub the caller's fallback readback cannot deliver pixels either.
        // Counted here rather than silently: this is the decision that sends a directly held mirror into that readback.
        this.readbacksSkippedWithoutContent++;
        this.rejectPatch("GL-less mirror: no announced image and no usable captured upload for directly held GL texture "
                + glTextureId + " (entry=" + (entry == null ? "none"
                        : entry.width + "x" + entry.height + " full=" + entry.texture.hasFullContent()
                                + (entry.texture == target ? "" : " other-image"))
                + ")");
        return false;
    }

    /** {@return the readback refreshes by origin}, for the summary line. */
    public String readbackByOrigin() {
        return this.readbackByOrigin.isEmpty() ? "none" : this.readbackByOrigin.toString();
    }

    /** Sets the origin recorded against refreshes until it changes. */
    public void origin(String origin) {
        this.currentOrigin = origin;
    }

    /** {@return how many mirrors were created by an announcement rather than by the draw path asking} */
    public int createdByAnnouncement() {
        return this.createdByAnnouncement;
    }

    /** {@return transfers the image refused because the content was already there}, which are not updates. */
    public int imageUploadsSkipped() {
        return this.imageUploadsSkipped;
    }

    /** {@return how many mirrors were filled from an announced image rather than a readback} */
    public int imageUploads() {
        return this.imageUploads;
    }

    /** {@return under the GL stub, how many times announced pixels were moved into a mirror} */
    public int filledFromAnnouncement() {
        return this.filledFromAnnouncement;
    }

    /** {@return under the GL stub, how many times a captured upload was moved into a mirror} */
    public int filledFromCapture() {
        return this.filledFromCapture;
    }

    /** {@return under the GL stub, readbacks declined because no announced pixels and no capture existed} */
    public int readbacksSkippedWithoutContent() {
        return this.readbacksSkippedWithoutContent;
    }

    /**
     * {@return how many stale content-less lookups were deferred to the framebuffer that owns the name}, instead of
     * answering with a mirror nothing ever wrote.
     * <p>
     * A non-zero number here is the case the stale branch used to draw black: the name is a framebuffer's colour
     * attachment, the write that marked it stale could not refresh the mirror, and the image it stands for is the one
     * the prepare path publishes or adopts. Paired with {@link #readbacksSkippedWithoutContent()}, a leg can tell the
     * two answers to the same situation apart - the creation branch's deferral and this one.
     */
    public int staleAttachmentsDeferred() {
        return this.staleAttachmentsDeferred;
    }

    /**
     * Names the source a mirror's content came from, and what that source's pixels look like, once per name and
     * source.
     * <p>
     * The question it answers is the one the GUI defect needed and no counter could: which of the sources filled the
     * mirror for this GL name, at what size, and whether the pixels that went in were opaque, transparent, or absent.
     * {@code droppedAnnouncements} is the other half: an announcement for a name that a {@code forgetTexture} removed
     * before any mirror consumed it is pixels the game handed over and this registry threw away, and the texture that
     * loses them is left to the captured upload - or to nothing.
     * <p>
     * The pixel walk runs only when a line is actually due, so a per-frame animation cannot pay for the census.
     *
     * @param rgba the pixels about to be written, or {@code null} when this source has none to summarise
     */
    private void facet$noteMirrorSource(int glTextureId, String source, int width, int height,
            java.nio.ByteBuffer rgba) {
        facet$noteMirrorSource(glTextureId, source, width, height, rgba, -1);
    }

    /**
     * As the four-argument form, with the number of mip levels the fill applied.
     * <p>
     * {@code levels} is the fact the near-horizon band turned on: a mirror filled from the game's own per-level
     * surfaces carries the chain GL carries, while a mirror filled from a single surface has levels above 0 generated
     * here. {@code -1} means the caller has no level count to give (a patch, a readback, an announced image).
     */
    private void facet$noteMirrorSource(int glTextureId, String source, int width, int height,
            java.nio.ByteBuffer rgba, int levels) {
        this.mirrorFillsBySource.merge(source, Integer.valueOf(1), Integer::sum);
        Integer id = Integer.valueOf(glTextureId);
        String previous = this.mirrorSourceById.put(glTextureId, source);
        // The signature watch is consulted before both gates: an aimed fill prints even when
        // this name's source is unchanged and even when the census bound is spent, and it does
        // not spend the bound itself. The bound's first suppression prints the cap marker once,
        // so a reader can tell "the census was capped" from "nothing more was filled".
        MirrorSourceWatch.Entry watched = MIRROR_SOURCE_WATCH.match(width, height, source);
        if (watched == null) {
            if (source.equals(previous)) {
                return;
            }
            if (this.mirrorSourceLogs >= MIRROR_SOURCE_LOG_LIMIT) {
                if (!this.mirrorSourceCapMarked) {
                    this.mirrorSourceCapMarked = true;
                    System.out.println("[Facet] FACET_MIRROR_SOURCE_CAP limit=" + MIRROR_SOURCE_LOG_LIMIT);
                }
                return;
            }
            this.mirrorSourceLogs++;
        }
        Entry filled = this.entries.get((int) (id));
        // The mirror's own identity and content state are on the line because they are what the other two instruments
        // are keyed by: the mirror dump names its PNGs by the object's identity hash, and "full=" is the image's own
        // fact rather than the registry's bookkeeping - the pair that tells "this image holds whole content" from
        // "the set says initialized and the image never received anything". Without them a
        // mirror-gl-1-256x256-*.png could not be tied to the GL name whose fill put those pixels there.
        System.out.println("[Facet] FACET_MIRROR_SOURCE id=" + glTextureId + " source=" + source
                + " size=" + width + "x" + height + " content=" + contentOf(rgba, width, height)
                + " announced=" + countFor(this.announcementsById, id)
                + " droppedAnnouncements=" + countFor(this.droppedAnnouncementsById, id)
                + " hasEntry=" + this.entries.containsKey((int) (id)) + " stale=" + this.staleIds.contains(id)
                + (levels > 0 ? " levels=" + levels + " samplerMaxLod=" + filled.texture.samplerMaxLod() : "")
                + (filled == null ? "" : " obj=" + Integer.toHexString(System.identityHashCode(filled.texture))
                        + " full=" + filled.texture.hasFullContent())
                + " glLess=true"
                + (watched == null ? "" : " watch=" + watched.spec())
                // Item 9 (q-facet-v040-0711): a watched fill also carries the two readouts three legs
                // could not get - the source's full level-0 pixels (not just the opaque summary) and
                // the mirror's effective sampler state (the rebuild-only SAMPLER_FILTER line never
                // fires for a texture whose parameters never change). Watched fills only, and the
                // pixel dump is bounded, so an unaimed census pays nothing for either.
                + (watched == null ? "" : " pixels=" + watchedPixelsHex(rgba, width, height))
                + (watched == null || filled == null ? "" : " sampler=" + filled.texture.samplerAttribution()));
    }

    private static int countFor(it.unimi.dsi.fastutil.ints.Int2IntMap counts, int id) {
        return counts.get(id);
    }

    /** The most texels a watched fill dumps in full; the overlay mirror is 16x16=256. */
    private static final int WATCHED_PIXEL_DUMP_LIMIT = 1024;

    /**
     * {@return every level-0 texel of a watched fill as comma-separated AARRGGBB hex} (the same word
     * order {@link #contentOf} prints for {@code firstOpaque}), or a reason token when the fill carries
     * no pixels or is over the dump bound. Item 9's remaining question - whether the mirror's pixels are
     * the game's underwater.png or something else - needs the whole 16x16, not a summary: the summary's
     * first opaque texel already disagreed with the original's first pixel without separating
     * "different image" from "same image, different first texel".
     */
    static String watchedPixelsHex(java.nio.ByteBuffer rgba, int width, int height) {
        if (rgba == null || width <= 0 || height <= 0) {
            return "not-carried";
        }
        long declared = (long) width * (long) height;
        long available = rgba.remaining() / 4L;
        long texels = Math.min(declared, available);
        if (texels <= 0) {
            return "empty-buffer";
        }
        if (texels > WATCHED_PIXEL_DUMP_LIMIT) {
            return "over-dump-limit(" + texels + ">" + WATCHED_PIXEL_DUMP_LIMIT + ")";
        }
        int base = rgba.position();
        long address = org.lwjgl.system.MemoryUtil.memAddress(rgba) - rgba.position() + base;
        StringBuilder out = new StringBuilder((int) texels * 9);
        for (long texel = 0; texel < texels; texel++) {
            int word = org.lwjgl.system.MemoryUtil.memGetInt(address + texel * 4L);
            int alpha = word >>> 24;
            int argb = (alpha << 24) | ((word & 0xFF) << 16) | (word & 0xFF00) | ((word >>> 16) & 0xFF);
            if (texel > 0) {
                out.append(',');
            }
            out.append(String.format("%08x", Integer.valueOf(argb)));
        }
        return out.toString();
    }

    /** A log bound read from a property: values below 1 fall back to the bound's own default. */
    private static int boundedLogLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    /**
     * The mirror-source log bound for a raw {@code facet.debug.mirrorSourceLogLimit}
     * value, through the tree's numeric-knob grammar ({@code DebugProps.parseInt}:
     * {@code Integer.getInteger}'s decode values, surrounding ASCII whitespace
     * ignored) instead of a direct {@code getInteger} read, so a padded
     * {@code " 64 "} is the bound asked for rather than silently resolving to
     * the default {@value #MIRROR_SOURCE_LOG_DEFAULT} and capping the census
     * early. Unset, unrecognised and below-1 values keep that default.
     */
    static int mirrorSourceLogLimit(String raw) {
        return boundedLogLimit(
                org.soutalab.facet.core.DebugProps.parseInt(raw, MIRROR_SOURCE_LOG_DEFAULT),
                MIRROR_SOURCE_LOG_DEFAULT);
    }

    /**
     * {@return a one-line summary of the source buffer's level 0} - how many of its texels are opaque, out of how
     * many the size declares, and the first opaque texel's ARGB.
     * <p>
     * A mirror with the right size and no pixels and a mirror with the right size and transparent pixels are the same
     * thing in a frame and different findings in the log. The first opaque texel is printed because a GUI sheet is
     * mostly transparent and its content is where the panel is - "opaque=60000" and "opaque=1" are different textures.
     */
    private static String contentOf(java.nio.ByteBuffer rgba, int width, int height) {
        if (rgba == null || width <= 0 || height <= 0) {
            return "not-carried";
        }
        int base = rgba.position();
        long declared = (long) width * (long) height;
        long available = rgba.remaining() / 4L;
        if (available <= 0) {
            return "empty-buffer";
        }
        long texels = Math.min(declared, available);
        long opaque = 0;
        int first = 0;
        boolean seen = false;
        // Word reads straight from the buffer's memory: per-byte checked gets made this one-line diagnostic visible in
        // the client thread's profile while a world was entered (JFR leg entry-jfr2).
        long address = org.lwjgl.system.MemoryUtil.memAddress(rgba) - rgba.position() + base;
        for (long texel = 0; texel < texels; texel++) {
            int word = org.lwjgl.system.MemoryUtil.memGetInt(address + texel * 4L);
            int alpha = word >>> 24;
            if (alpha == 0) {
                continue;
            }
            opaque++;
            if (!seen) {
                seen = true;
                first = (alpha << 24) | ((word & 0xFF) << 16) | (word & 0xFF00) | ((word >>> 16) & 0xFF);
            }
        }
        return "opaque=" + opaque + "/" + declared + (seen ? " firstOpaque=0x" + Integer.toHexString(first) : "");
    }

    /**
     * {@return which path filled the mirror for one GL texture id, and at what size}.
     * <p>
     * Read-only, for the panorama's per-draw line. The pixels themselves are not kept in the entry (they are
     * summarised at fill time), so the source string and the size are the facts available at draw time - and they are
     * the ones that answer "which texture is the descriptor sampling, and what filled it".
     */
    public String facet$mirrorSourceFor(int glTextureId) {
        Entry entry = this.entries.get((int) (glTextureId));
        String source = this.mirrorSourceById.get(glTextureId);
        if (entry == null) {
            if (source != null) {
                return source + "@no-entry";
            }
            // A name can resolve without a filled mirror: a published external image is what a framebuffer's colour
            // texture name stands for, and "no-entry" read as "nothing to sample" when the draw had an image.
            VulkanGlTexture external = this.externalImages.get((int) (glTextureId));
            if (external != null) {
                return "published-image@" + external.width() + "x" + external.height();
            }
            return "no-entry";
        }
        return (source == null ? "unfilled" : source) + "@" + entry.width + "x" + entry.height;
    }

    /**
     * {@return the mirror source of a name as flags}: bit 0 set when the mirror was filled by an int[] announcement,
     * bit 1 when the name stands for a published external image.
     * <p>
     * The per-group draw path asks these two questions for every format-2 group - the HUD, the font and the panorama -
     * and it used to ask them by building {@link #facet$mirrorSourceFor(int)}'s summary string, which allocates a
     * concatenation and formats the dimensions per group. The answer is a lookup and a prefix test; the string was only
     * ever consumed by two {@code startsWith} calls. This is the same question without the allocation, and it keeps the
     * "published image with no entry" case the string form encoded.
     */
    public int facet$mirrorSourceFlags(int glTextureId) {
        int flags = 0;
        String source = this.mirrorSourceById.get(glTextureId);
        if (source != null) {
            if (source.startsWith("announced-int[]")) {
                flags |= 1;
            } else if (source.startsWith("published-image")) {
                flags |= 2;
            }
        }
        if (this.entries.get((int) (glTextureId)) == null
                && this.externalImages.get((int) (glTextureId)) != null) {
            flags |= 2;
        }
        return flags;
    }

    /** {@return the fills by source and the announcement drops, for the texture summary line}. */
    public String mirrorSourceSummary() {
        StringBuilder sources = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> entry : this.mirrorFillsBySource.entrySet()) {
            if (sources.length() > 0) {
                sources.append(',');
            }
            sources.append(entry.getKey()).append('=').append(entry.getValue());
        }
        int dropped = 0;
        for (it.unimi.dsi.fastutil.ints.IntIterator counts = this.droppedAnnouncementsById.values().iterator();
                counts.hasNext(); ) {
            dropped += counts.nextInt();
        }
        return (sources.length() == 0 ? "none" : sources.toString()) + " announcedDropped=" + dropped;
    }

    /** Split of the registry lookup cost: announced-image conversions, stale GL re-uploads, plain hits. */
    public static long ANNOUNCED_NANOS;
    public static long ANNOUNCED_CALLS;
    public static long STALE_NANOS;
    public static long STALE_CALLS;
    public static long HIT_CALLS;
    /**
     * Announcement and consumption generations, indexed by GL name. They were {@code HashMap<Integer, Integer>} and the
     * in-world JFR put hash lookups at the top of the client thread (HashMap.get plus its node helpers around 97 of 1056
     * samples), with this lookup on every batch that samples a texture: two boxed gets per batch. The names are small
     * integers, so the same question is answered by an array slot and no allocation.
     */
    private int[] announcedGenerationByTexture = new int[4096];
    /**
     * The ownership contract for a mirrored texture, kept in one place.
     * <p>
     * One GL texture id has exactly one Vulkan image, and it is the one this registry holds - the backend samples the same
     * object through {@link #imageFor}. Content arrives from two producers and the state below says which of them the image
     * has already received:
     * <ul>
     *   <li>{@code fullyInitialized} - the whole image has been filled at least once (a full readback, or an announcement
     *       that covered the whole texture). A partial patch applied before this would leave the untouched texels undefined,
     *       so a readback is still required in that case.</li>
     *   <li>{@code announcedGeneration} / {@code consumedGeneration} - every CPU application bumps the first, whatever
     *       producer it came from; a readback that is skipped because the pixels are already there, and the mirror build that
     *       converts an announced image, both consume it. One counter for both producers is what makes "the write that
     *       invalidated the mirror already handed its pixels over" a fact rather than an assumption.</li>
     * </ul>
     */
    private final it.unimi.dsi.fastutil.ints.IntOpenHashSet fullyInitialized =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
    /** The generation already present in the image, per texture: consumed by a readback skip or by a mirror build. */
    private int[] consumedGenerationByTexture = new int[4096];

    /** {@return the announced generation, 0 when none - the array's own sentinel, so no box is allocated. */
    private int announcedGenerationOfInt(int id) {
        if (id < 0 || id >= this.announcedGenerationByTexture.length) {
            return 0;
        }
        return this.announcedGenerationByTexture[id];
    }

    /** {@return the consumed generation, 0 when none - the array's own sentinel, so no box is allocated. */
    private int consumedGenerationOfInt(int id) {
        if (id < 0 || id >= this.consumedGenerationByTexture.length) {
            return 0;
        }
        return this.consumedGenerationByTexture[id];
    }

    /** Records the announced generation, growing the table for large names. */
    private void setAnnouncedGeneration(int id, int generation) {
        if (id < 0) {
            return;
        }
        if (id >= this.announcedGenerationByTexture.length) {
            this.announcedGenerationByTexture = java.util.Arrays.copyOf(this.announcedGenerationByTexture,
                    Math.max(id + 1, this.announcedGenerationByTexture.length * 2));
        }
        this.announcedGenerationByTexture[id] = generation;
    }

    private void setConsumedGeneration(int id, int generation) {
        if (id < 0) {
            return;
        }
        if (id >= this.consumedGenerationByTexture.length) {
            this.consumedGenerationByTexture = java.util.Arrays.copyOf(this.consumedGenerationByTexture,
                    Math.max(id + 1, this.consumedGenerationByTexture.length * 2));
        }
        this.consumedGenerationByTexture[id] = generation;
    }

    private void clearGeneration(int id) {
        if (id >= 0 && id < this.announcedGenerationByTexture.length) {
            this.announcedGenerationByTexture[id] = 0;
        }
        if (id >= 0 && id < this.consumedGenerationByTexture.length) {
            this.consumedGenerationByTexture[id] = 0;
        }
    }
    private int announceCounter;
    private int readbacksSkippedAfterAnnouncement;
    /** CPU application cost, so "the update path is cheap" is a measurement and not an assumption. */
    private long patchCount;
    private long patchBytes;
    private long patchNanos;
    private long fullImageCount;
    private long fullImageBytes;
    private long fullImageNanos;
    private int patchesBeforeInitialization;
    private int forgotten;
    /**
     * The one retired mirror kept for adoption (item 17): a mirror whose level-0 content fold is known
     * and which held full content when its GL name was forgotten. A resource reload deletes the atlas's
     * name and re-files the same bytes under a new one; without this the image is destroyed and the
     * whole backlog is re-applied, which is the reload hitch the content-hash skip of PR #760 could
     * never reach (its fold lived on the destroyed image). {@link #imageFor} offers the stashed image
     * to a new name whose filed content hashes match it on every level. One slot only: a second
     * qualifying retirement destroys the previous occupant through the retire queue, and
     * {@link #delete()} destroys the occupant with the registry.
     */
    private VulkanGlTexture adoptionStash;
    private int adoptionStashWidth;
    private int adoptionStashHeight;
    /** How many retired mirrors were adopted by a re-created name instead of re-supplied. */
    private int mirrorAdoptions;
    /** How many retired mirrors were kept in the adoption stash on their name's retirement. */
    private int mirrorAdoptionStashes;
    /** How many announced-image conversions were skipped because the same announcement was already consumed. */
    public static long ANNOUNCED_SKIPS;
    /**
     * Forgets a GL texture, retiring the image it owned.
     * <p>
     * Minecraft deletes and re-creates textures on a resource reload, and the same numeric id can come back for different
     * content. Without this the registry would keep the old image under a reused id: patches would land in it, the size
     * would be the old size, and the sampled content would be a different texture's. The image is destroyed through the
     * retire queue because a frame that was already recorded may still reference it.
     */
    public void forgetTexture(int glTextureId) {
        if (lifecycleLogs < LIFECYCLE_LOG_LIMIT) {
            lifecycleLogs++;
            FacetLogLimiter.emit("[Facet] FACET_LIFECYCLE forgetTexture id=" + glTextureId
                    + " seq=" + (++this.lifecycleSerial)
                    + " hadEntry=" + this.entries.containsKey(glTextureId)
                    + " announcedUnconsumed=" + announcementUnconsumed(glTextureId));
        }
        // A published image is dropped, never destroyed: the registry does not own it, and its owner (the renderer's
        // off-target pair, or whatever else published it) is the only thing that may free it. The GL name is going
        // away, so the wrapper goes with it - but only the wrapper's sampler is released.
        VulkanGlTexture external = this.externalImages.remove(glTextureId);
        if (external != null) {
            this.externalUnpublished++;
            retireExternal(glTextureId, external, "GL texture " + glTextureId + " was forgotten by its owner");
        }
        Entry entry = this.entries.remove(glTextureId);
        // The lease ends here, so the capture store's stamp for this name rotates with it
        // (hardening item 2): captures and backlog patches filed under the previous owner are
        // dropped at their replay doors instead of filling the recycled name's mirror. This seat
        // never dropped captures itself - the stub's delete seat does - so a delete that reached
        // the registry alone left the old pixels filed under the integer. The retained
        // announcement below is untouched: it is the delete-and-reallocate supply, and the
        // re-upload that follows it files its capture under the new lease's stamp.
        captureStore().endCaptureLease(glTextureId);
        // The name is going away: retire it in the name ledger too, so the existence
        // answers stop calling it live. For names the stub's delete seat already
        // retired this is a no-op; for names this registry minted (createTexture2d)
        // it is the only retirement.
        // Texture claim only: a shader/program holding the same number keeps its
        // existence answer (see GlsmNameLedger.removeName(int, NameKind)).
        GlsmNameLedger.current().removeName(glTextureId, GlsmNameLedger.NameKind.TEXTURE);
        facet$noteLargeRemoval(glTextureId, entry, "forgetTexture");
        facet$dropMemoFor(glTextureId);
        // A deleted name's id is free for reuse, and the deferral is an answer about the content the previous owner
        // had: keeping it would let the next texture under this name inherit "nothing writes this" until its serial
        // happened to differ from a number that described different pixels.
        this.deferrals.forget(glTextureId);
        this.fullyInitialized.remove(glTextureId);
        // The stale mark describes the forgotten lease's mirror. It was not cleared here, so a
        // recycled name inherited "refresh before sampling" for a mirror it never had - and the
        // memo hit gate reads the same set, so the mark also taxed every lookup of the new
        // texture until a full lookup happened to consume it.
        this.staleIds.remove(glTextureId);
        // The bindless registration is keyed by the bare name, so it ends with the lease whether
        // or not an entry survived to this call: an entry removed by an earlier seat (a publish
        // superseding the mirror, a same-size reallocation keeping only the stale mark) left the
        // slot naming the previous owner's image for the recycled name to resolve. Releasing an
        // unregistered name queues nothing.
        facet$bindlessRelease(glTextureId);
        // The GL name is free for reuse the moment it is deleted ("its name is free for reuse"), so the label that
        // says which source filled *this* name's mirror must go with the entry. It did not, and `splashSourcedGroups`
        // - which counts groups sampling a mirror whose source is `announced-int[]`, i.e. exactly this label - could
        // therefore attribute the next texture under the same name to the previous one's source. Measured on the
        // panorama: `forgetTexture id=8 hadEntry=true` fires, no announcement follows for id 8, and the mirror is
        // refilled by an int[] upload, so the stale label is precisely the case that matters here.
        this.mirrorSourceById.remove(glTextureId);
        if (announcementUnconsumed(glTextureId)) {
            // The GL-less case, and the reason this is not the plain removal below: the game's own upload utility
            // deletes the id inside the very call that announced its image
            // ({@code TextureUtil.uploadTextureImageAllocate} -> {@code allocateTexture} -> {@code deleteTexture}),
            // so the announcement arrives, this method drops it microseconds later, and the mirror is then built from
            // whatever the stub captured - or from nothing when the stub could not convert that upload. An
            // announcement no mirror has consumed is the game's own pixels for this name and the newest statement
            // about its content, so it survives the delete-and-reallocate; a consumed one is dropped as before,
            // which is what keeps a name that was deleted and reused for something else from sampling old pixels.
            this.retainedAnnouncements++;
        } else {
            clearGeneration(glTextureId);
            if (removeAnnouncedImage(glTextureId) != null) {
                // A pending announcement dropped with the mirror. Counted per name because the GUI defect turns on it:
                // an announcement that has not been turned into a mirror yet is pixels the game handed over and this
                // method threw away - and the texture is then left to the captured upload, or to nothing.
                this.droppedAnnouncementsById.put(glTextureId, this.droppedAnnouncementsById.get(glTextureId) + 1);
            }
        }
        if (entry != null) {
            this.forgotten++;
            this.context.noteImageViewRetired();
            final VulkanGlTexture image = entry.texture;
            if (image.facet$backlogContentFold() != Long.MIN_VALUE && image.hasFullContent()) {
                // Item 17: a fully supplied backlog mirror's content is named by its fold, so instead of
                // destroying it, keep it as the adoption candidate for the re-created name a reload is
                // about to file the same bytes under. A previous occupant that was never adopted is
                // destroyed through the retire queue as this entry would have been.
                final VulkanGlTexture previous = this.adoptionStash;
                if (previous != null && previous != image) {
                    VulkanRetireQueue.retire(this.context.device().address(), new Runnable() {
                        @Override
                        public void run() {
                            previous.delete();
                        }
                    });
                }
                this.adoptionStash = image;
                this.adoptionStashWidth = entry.width;
                this.adoptionStashHeight = entry.height;
                this.mirrorAdoptionStashes++;
            } else {
                VulkanRetireQueue.retire(this.context.device().address(), new Runnable() {
                    @Override
                    public void run() {
                        image.delete();
                    }
                });
            }
        }
    }

    /**
     * {@return whether this name has an announced image that no mirror has been built from yet}.
     * <p>
     * The generation comparison is what makes the preservation rule safe: an announcement a lookup already consumed
     * describes content the image this method is about to drop was built from, so it goes with the mirror. Only an
     * announcement that arrived and was never used is the newer statement, and that is exactly the one the game's
     * delete-and-reallocate sequence would otherwise destroy.
     */
    private boolean announcementUnconsumed(int id) {
        int announced = announcedGenerationOfInt(id);
        if (announced == 0 || currentAnnouncedImage(id) == null) {
            return false;
        }
        int consumed = consumedGenerationOfInt(id);
        return consumed == 0 || announced > consumed;
    }

    /** {@return announcements an image-less delete kept alive, for the census and the summary line} */
    public int retainedAnnouncements() {
        return this.retainedAnnouncements;
    }

    /**
     * {@return the reason a GPU blit into this GL name's mirror cannot be recorded, or {@code null} when it can}.
     * <p>
     * Split from {@link #blitInto} on purpose: the copy path begins a command buffer only after this answers null, so
     * a refusal costs no allocation and needs no cleanup. Everything checkable is checked here - the device's blit
     * features for the two formats, the existence of the mirror and the two rectangles - and what remains inside
     * {@code blitInto} is the recording itself.
     */
    public String blitRefusal(int glTextureId, long sourceImage, int sourceWidth, int sourceHeight, int sx, int sy,
            int width, int height, int xoffset, int yoffset) {
        String unsupported = facet$blitUnsupportedReason();
        if (unsupported != null) {
            return unsupported;
        }
        if (sourceImage == 0L) {
            return "the source image is not one this renderer owns";
        }
        Entry entry = facet$liveEntry(glTextureId);
        if (entry == null) {
            return "no mirror exists for GL texture " + glTextureId;
        }
        if (width <= 0 || height <= 0) {
            return "the rectangle has no area";
        }
        if (!TextureCopyService.rectangleFits(sx, sy, width, height, sourceWidth, sourceHeight)) {
            return "the source rectangle " + sx + "," + sy + " " + width + "x" + height + " is not inside the "
                    + sourceWidth + "x" + sourceHeight + " source image";
        }
        if (!TextureCopyService.rectangleFits(xoffset, yoffset, width, height,
                entry.texture.width(), entry.texture.height())) {
            return "the destination rectangle " + xoffset + "," + yoffset + " " + width + "x" + height
                    + " is not inside the " + entry.texture.width() + "x" + entry.texture.height() + " mirror";
        }
        return null;
    }

    /**
     * Records the GPU blit of an owned source image's rectangle into this GL name's mirror.
     * <p>
     * The caller has already asked {@link #blitRefusal} and submits the command buffer itself (deferred, which is what
     * preserves the ordering: the queue runs this after the draws that filled the source and before the draws that
     * sample the mirror).
     *
     * @return {@code null} when recorded, otherwise a reason that names itself
     */
    public String blitInto(int glTextureId, VkCommandBuffer commandBuffer, long sourceImage, int sourceWidth,
            int sourceHeight, int sx, int sy, int width, int height, int xoffset, int yoffset) {
        return blitInto(glTextureId, commandBuffer, sourceImage, sourceWidth, sourceHeight, sx, sy, width, height,
                xoffset, yoffset, null, false, org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL);
    }

    String blitInto(int glTextureId, VkCommandBuffer commandBuffer, long sourceImage, int sourceWidth,
            int sourceHeight, int sx, int sy, int width, int height, int xoffset, int yoffset,
            VulkanOpaqueCopy opaqueCopy, boolean sourceFlipped, int sourceLayout) {
        String refusal = blitRefusal(glTextureId, sourceImage, sourceWidth, sourceHeight, sx, sy, width, height,
                xoffset, yoffset);
        if (refusal != null) {
            this.blitRefusals++;
            this.lastBlitRefusal = refusal;
            return refusal;
        }
        Entry entry = facet$liveEntry(glTextureId);
        String reason = entry.texture.blitRectangleFrom(commandBuffer, sourceImage, sourceWidth, sourceHeight, sx, sy,
                width, height, xoffset, yoffset, opaqueCopy, sourceFlipped, sourceLayout);
        if (reason != null) {
            this.blitRefusals++;
            this.lastBlitRefusal = reason;
            return reason;
        }
        this.blitsInto++;
        traceSamplingResolve("blitInto", glTextureId, entry.texture);
        return null;
    }

    /** {@return the mirror dims for this GL name, or {@code none}} - the box-glyph hunt needs this cheap. */
    public String facet$entryDims(int glTextureId) {
        Entry entry = this.entries.get((int) (glTextureId));
        return entry == null ? "none" : entry.width + "x" + entry.height;
    }

    /** {@return how many copies took the native route, and how many were refused with the last reason}. */
    public String blitSummary() {
        return "textureCopyBlits=" + this.blitsInto + " textureCopyBlitRefusals=" + this.blitRefusals
                + " lastTextureCopyBlitRefusal=[" + this.lastBlitRefusal + "]";
    }

    /**
     * {@return the reason a blit is unsupported on this device, or {@code null}}.
     * <p>
     * Queried once per device, from the spec's own requirement rather than from an assumption: {@code vkCmdBlitImage}
     * needs {@code VK_FORMAT_FEATURE_BLIT_SRC_BIT} on the source format and {@code VK_FORMAT_FEATURE_BLIT_DST_BIT} on
     * the destination format (VUID-vkCmdBlitImage-srcImage-01999 / dstImage-02000). The copy path's source images and
     * its mirrors are the same format here, so one query covers both.
     */
    private String facet$blitUnsupportedReason() {
        if (!this.blitQueried) {
            this.blitQueried = true;
            try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
                org.lwjgl.vulkan.VkFormatProperties properties = org.lwjgl.vulkan.VkFormatProperties.calloc(stack);
                org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceFormatProperties(this.context.physicalDevice(),
                        org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM, properties);
                long needed = org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_BLIT_SRC_BIT
                        | org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_BLIT_DST_BIT;
                long have = properties.optimalTilingFeatures();
                this.blitUnsupported = (have & needed) != needed;
                this.blitUnsupportedReason = this.blitUnsupported
                        ? "VK_FORMAT_R8G8B8A8_UNORM lacks BLIT_SRC/BLIT_DST (optimalTilingFeatures=0x"
                                + Long.toHexString(have) + ")"
                        : "none";
            } catch (RuntimeException | LinkageError error) {
                // A query that cannot be made is not a licence to assume support: the host path stays the answer.
                this.blitUnsupported = true;
                this.blitUnsupportedReason = "the blit feature query failed: " + error;
            }
        }
        return this.blitUnsupported ? this.blitUnsupportedReason : null;
    }

    /** {@return whether a mirror already exists for this id at exactly this size} */    public boolean hasEntry(int glTextureId, int width, int height) {
        VulkanGlTexture external = this.externalImages.get((int) (glTextureId));
        if (external != null) {
            // "There is an image for this name at this size" is the question the callers ask, and a published image
            // answers it exactly like an entry: the size it was published with is the size it has.
            return external.width() == width && external.height() == height;
        }
        Entry entry = this.entries.get((int) (glTextureId));
        return entry != null && entry.width == width && entry.height == height;
    }

    /**
     * Returns the current positive {@link Entry#contentVersion} when {@code glTextureId} has a
     * non-stale, non-external mirror of exactly {@code width x height}, or {@code -1} otherwise.
     * Any pixel write, invalidation, or forget/recreation changes the returned version or yields
     * {@code -1}, so callers (such as small {@code DynamicTexture} deduplication) can prove the
     * GPU mirror already holds identical pixels without risking stale hits.
     */
    public int freshMirrorContentVersion(int glTextureId, int width, int height) {
        if (this.externalImages.containsKey((int) glTextureId)) {
            return -1;
        }
        if (!this.staleIds.isEmpty() && this.staleIds.contains(glTextureId)) {
            return -1;
        }
        Entry entry = this.entries.get((int) glTextureId);
        if (entry == null || entry.width != width || entry.height != height) {
            return -1;
        }
        return entry.contentVersion;
    }

    /** {@return how many GL textures were forgotten after deletion}. */
    public int forgotten() {
        return this.forgotten;
    }

    /** {@return the CPU application cost, as count/bytes/millis for patches and full images}. */
    public String patchCostSummary() {
        String costs = "patches=" + this.patchCount + "/" + this.patchBytes + "B/" + (this.patchNanos / 1000000L)
                + "ms full=" + this.fullImageCount + "/" + this.fullImageBytes + "B/" + (this.fullImageNanos / 1000000L)
                + "ms beforeInit=" + this.patchesBeforeInitialization + " forgotten=" + this.forgotten;
        // The GL-less split: which source filled a mirror when no readback could, how often a mirror was left without
        // content because neither was there, and how often a captured surface was refused because the level held no
        // game pixels at all (an allocation with a NULL data pointer - the stub's own answer, not a pixel guess).
        //
        // The deferral pair reads together: `contentlessDeferred` is how many names would have had an empty image
        // built for them (each one a permanent "refused" state before), and `deferralSkips` is how many lookups were
        // answered from the remembered serial instead of materializing the capture again. A leg whose
        // `contentlessDeferred` names the render targets of a pack is the case that used to answer with a mirror
        // nothing ever wrote; `deferredNames` says whether it was a handful of names or the whole frame.
        return costs + " glLess[fromAnnouncement=" + this.filledFromAnnouncement + " fromCapture=" + this.filledFromCapture
                + " noContent=" + this.readbacksSkippedWithoutContent
                + " staleAttachmentDeferred=" + this.staleAttachmentsDeferred
                + " noGamePixels=" + this.capturesRefusedWithoutGamePixels
                + " contentlessDeferred=" + this.contentlessMirrorsDeferred
                + " materializedStandalone=" + this.materializedStandalone
                + " deferralSkips=" + this.deferralLookupsSkipped
                + " deferredNames=" + this.deferrals.namesDeferred()
                + " wrapDefaults=" + wrapDefaultsUsed + "]";
    }

    /** {@return how many 1x1 mirrors the last invalidation left alone}. */


    /** @param nearestFilter see {@link VulkanGlTexture#create(VulkanContext, int, int, boolean)} */
    public VulkanGlTexture get(int glTextureId, boolean nearestFilter) {
        if (glTextureId == 0) {
            return null;
        }
        // Published images are resolved before every other source: their content is live (the renderer is writing
        // that image right now), so no announcement and no captured upload could describe it, and a mirror built
        // from either would be a second image under a name that already stands for the frame's own.
        VulkanGlTexture external = this.externalImages.get(glTextureId);
        if (external != null) {
            // A published depth wrapper re-confirms its sampler parameters here, as the memoised
            // lookup already does: returning it past the confirm path left a compare mode or
            // function set after publication unseen for the wrapper's whole life. Colour
            // publications keep their publication sampler and are not consulted.
            if (external.isDepthExternal()) {
                external.confirmSamplerStateFromRecord(glTextureId);
            }
            HIT_CALLS++;
            traceSamplingResolve("get-external", glTextureId, external);
            return external;
        }
        Entry samplerEntry = null;
        // BH-23's remaining half: the sampler is confirmed *before* any early return, not after them. The confirmation
        // used to sit below the announcement block, and an announced image that was consumed returns from inside that
        // block - so a texture served from its announcement on every lookup (an animated sprite re-announced each
        // frame) could go its whole life without ever re-consulting the parameters the game sets after the upload.
        // Hoisting it costs one map lookup on a path that already does several, and the method itself returns
        // immediately when nothing moved.
        samplerEntry = facet$liveEntry(glTextureId);
        if (samplerEntry != null) {
            samplerEntry.texture.confirmSamplerStateFromRecord(glTextureId);
            // As in the memoised lookup: a confirmation that rebuilt the sampler in place leaves
            // the bindless slot naming the retired one unless it is rewritten here.
            facet$bindlessRefresh(glTextureId, samplerEntry);
        }
        // The ownership path: when the upload hook has handed over the image this texture is being filled with, and the
        // mirrors are not copying GL's mip levels (which would need the readback), the mirror is built from those pixels.
        // Nothing announced means nothing to look up: the three boxed map reads below ran once per offered batch (197 a
        // frame measured as skips alone) for the common case where no announcement is pending at all.
        java.awt.image.BufferedImage announced = this.announcedImages.isEmpty() ? null : currentAnnouncedImage(glTextureId);
        if (announced != null) {
            // The conversion is 1.17 ms per call and it ran on almost every batch: the announcement stayed pending, so the
            // same image was turned into RGBA again and again. A consumed generation means the mirror already holds these
            // pixels, and this lookup is then a plain hit.
            int current = announcedGenerationOfInt(glTextureId);
            int consumed = consumedGenerationOfInt(glTextureId);
            Entry cachedEntry = samplerEntry;
            if (current != 0 && current == consumed && cachedEntry != null) {
                ANNOUNCED_SKIPS++;
                HIT_CALLS++;
                traceSamplingResolve("get-announced-hit", glTextureId, cachedEntry.texture);
                return cachedEntry.texture;
            }
            long announcedStart = System.nanoTime();
            try {
                VulkanGlTexture converted = this.fromImage(glTextureId, announced, nearestFilter);
                if (converted != null) {
                    if (current != 0) {
                        setConsumedGeneration(glTextureId, current);
                    }
                    // Release the AWT BufferedImage immediately now that its pixels live on the GPU mirror;
                    // keeping it pinned in announcedImages held hundreds of MB of heap across 250 mods.
                    removeAnnouncedImage(glTextureId);
                    traceSamplingResolve("get-announced", glTextureId, converted);
                    return converted;
                }
                // The announcement could not become an image - an unreadable size, a buffer that would not fit, a
                // device failure - and returning null here would refuse every batch that samples this name while the
                // captured upload below holds the same pixels. The capture is asked instead, which is the other source
                // this registry documents; the announced image is left in place for the next lookup.
            } finally {
                ANNOUNCED_NANOS += System.nanoTime() - announcedStart;
                ANNOUNCED_CALLS++;
            }
        }
        // Nothing between the early lookup and here mutates the table unless an announcement was consumed.
        Entry existing = announced == null ? samplerEntry : facet$liveEntry(glTextureId);
        if (existing != null) {
            if (!this.staleIds.isEmpty() && this.staleIds.remove(glTextureId)) {
                if (canSkipReadback(glTextureId)) {
                    // The write that made this texture stale announced its pixels, and they are already in this image:
                    // the refresh the direct path skips must be skipped here too, or registry-held textures (anything
                    // that is not the directly held atlas or light map) still re-read GL on every animated write.
                    consumeReadback(glTextureId);
                    HIT_CALLS++;
                    traceSamplingResolve("get-hit", glTextureId, existing.texture);
                    return existing.texture;
                }
                // No readback can refresh this mirror, so the pixels the game handed over are the only source - and
                // there is no announced image left here, because the block above returns for one. The captured upload
                // is what remains; when that is gone too the mirror keeps the content it already has, which is nothing
                // when it never received any, and the sampling side refuses that rather than drawing texels no upload
                // ever filled.
                if (fillFromCapture(glTextureId, nearestFilter, false)) {
                    HIT_CALLS++;
                    traceSamplingResolve("get-hit", glTextureId, existing.texture);
                    return existing.texture;
                }
                this.readbacksSkippedWithoutContent++;
                // A framebuffer's colour attachment stands for the image that framebuffer draws into, and the prepare
                // path publishes or adopts that image before this name is sampled (FACET_EXTERNAL_IMAGE) - the rule
                // the content-less creation below already follows. This branch did not follow it: a name that had been
                // marked stale (invalidateAll runs on a resource reload, and a write announcement marks a name stale)
                // reached here and was handed back as a mirror nothing ever wrote, so it sampled as black. That is what
                // a mod's own render target looks like when something samples the image it draws into; the 1920x1080
                // background framebuffer in the Supersymmetry evidence is the measured instance, and its
                // FACET_PATCH_REJECTED "no announced pixels" lines are this branch's or the creation branch's.
                //
                // Deferring is the trade the creation branch already documents: the publisher owns the association,
                // and when it cannot publish either the draw refuses and says so instead of drawing black. Counted
                // apart from the creation deferral, so a leg can say which of the two ran.
                if (FramebufferAttachmentTable.current().framebufferForColorTexture(glTextureId) != 0) {
                    this.staleAttachmentsDeferred++;
                    this.noteMirrorDeferred(glTextureId, existing.width, existing.height,
                            "stale and content-less, but a framebuffer's colour attachment; the owner publishes it");
                    return null;
                }
                this.rejectPatch("GL-less mirror: stale GL texture " + glTextureId + " has no announced pixels and"
                        + " no usable captured upload; the mirror keeps its " + existing.width + "x" + existing.height
                        + " content (full=" + existing.texture.hasFullContent() + ")");
                HIT_CALLS++;
                traceSamplingResolve("get-hit", glTextureId, existing.texture);
                return existing.texture;
            }
            HIT_CALLS++;
            traceSamplingResolve("get-hit", glTextureId, existing.texture);
            return existing.texture;
        }
        // Under the stub the readback below would copy memory GL never filled: the pixels of this process exist in
        // the game's announcements - which the block above has already handled, so there is none here - and in the
        // uploads the stub captured. The capture is asked first, and it carries the whole surface.
        //
        // Asked once per content change, not once per lookup. A name with nothing behind it yet - a mod's texture
        // before its first upload, a render target before its owner publishes - answers "no source" for as long as the
        // level's write serial is unchanged, and the full-surface view the question materializes is not free on a
        // 1920x1080 name that every group of a window samples. The serial moves with the stub's next write to the
        // level, so a late upload is still seen: what is remembered is an answer about content, not a refusal. The
        // backend's lazy supply records the same serial for the same reason.
        long contentSerial = captureStore().textureUploadSerial(glTextureId, 0);
        if (this.deferrals.isCurrent(glTextureId, contentSerial)) {
            // The same answer to the same question: counted apart from the content-less decision below, so that
            // counter keeps meaning "lookups that had to decide this", not "lookups that asked".
            this.deferralLookupsSkipped++;
            return null;
        }
        if (fillFromCapture(glTextureId, nearestFilter, false)) {
            HIT_CALLS++;
            traceSamplingResolve("get-capture", glTextureId, this.entries.get(glTextureId).texture);
            return this.entries.get(glTextureId).texture;
        }
        // Nothing announced, nothing captured, and no readback either: remember that this name had no source at this
        // content, so the next lookup does not pay for the same answer.
        this.deferrals.note(glTextureId, contentSerial);
        this.readbacksSkippedWithoutContent++;
        // A framebuffer's colour attachment stands for the image that framebuffer draws into. The prepare path
        // publishes or adopts that image before this name is sampled (FACET_EXTERNAL_IMAGE), so a content-less
        // mirror built here is a second, empty image that the publication supersedes a moment later - and each one
        // logged a PATCH_REJECTED (measured: seven per run, for 1280x720 render targets). Returning null leaves the
        // decision to the path that owns the association; if that path cannot publish either, the draw refuses and
        // says so, which is the honest outcome rather than drawing black.
        if (FramebufferAttachmentTable.current().framebufferForColorTexture(glTextureId) != 0) {
            return null;
        }
        // Asked by name, not of whatever happens to be bound: the stub records an extent per texture, and the
        // binding the state manager believes in can be one bind ahead of the one the stub saw.
        int width = textureLevelParameter(glTextureId, 0,
                org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
        int height = textureLevelParameter(glTextureId, 0,
                org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0) {
            this.failureCount++;
            this.lastFailure = "GL texture " + glTextureId + " has no pixels and no recorded size under the GL stub";
            // A name with no extent at all is not a render target the stub can size; the draw path substitutes the
            // 1x1 black mirror for it (FACET_INCOMPLETE_TEXTURE_BLACK), so nothing is lost here and the notice is
            // classification, not a refusal.
            this.noteMirrorDeferred(glTextureId, 0, 0, "no recorded extent; nothing can size it");
            return null;
        }
        // The extent is known, but there is still no source: the capture refused above and no framebuffer owns the
        // name. Building the mirror anyway was the last way an empty image could become a name's permanent state. It
        // could not draw - the sampling side refuses a mirror whose whole content never arrived - and because it
        // existed, every later lookup was a plain hit that never asked the capture again, so pixels arriving after
        // this point were invisible for the rest of the run. The next lookup after the level's serial moves fills the
        // name from the capture instead, and reads its filter and wrap modes from the texture as it is then, which is
        // also the difference between a placeholder's sampler and the one the game actually set.
        this.contentlessMirrorsDeferred++;
        this.noteMirrorDeferred(glTextureId, width, height,
                "no upload has written it and no framebuffer owns it; the first upload or publish fills it");
        return null;
    }

    /**
     * Drops every mirror, so the next use of each re-reads its GL texture.
     * <p>
     * Needed because Minecraft updates some textures - the lightmap above all - through a path the upload hooks cannot
     * reach: {@code DynamicTexture.func_110564_a} uploads into the texture the object owns, and two attempts to hook that
     * path crashed the client during Mixin transformation. Refreshing from the renderer costs a re-upload per mirrored
     * texture per refresh and cannot be wrong about which texture changed.
     */
    public void invalidateAll() {
        // Marked, not dropped: dropping meant the next use created a new image and view, which changed every descriptor
        // key in the immediate path and made the cache useless. The content is re-read into the same resources instead.
        this.staleIds.addAll(this.entries.keySet());
    }

    /** Drops one mirror so the next use re-uploads it; used when a texture's contents are known to have changed. */
    public void invalidate(int glTextureId) {
        if (this.externalImages.containsKey((int) (glTextureId))) {
            // A published image is left alone: its content is what its owner is rendering, there is no stored state
            // a re-read could supply, and dropping the entry would take the name away from the batch that samples it
            // (which is exactly the batched glow). Counted rather than silently ignored.
            this.externalInvalidatesIgnored++;
            return;
        }
        if (this.entries.containsKey((int) (glTextureId))) {
            this.staleIds.add(glTextureId);
        }
    }

    /** {@return how many mirrors were refreshed in place rather than recreated} */
    public int inPlaceRefreshes() {
        return this.inPlaceRefreshes;
    }

    /** {@return how many textures have been mirrored so far}, for the verification line */
    public int mirrorCount() {
        return this.mirrorCount;
    }

    public int failureCount() {
        return this.failureCount;
    }

    public String lastFailure() {
        return this.lastFailure;
    }

    public int size() {
        return this.entries.size();
    }

    /**
     * Appends a class name with its package stripped, exactly as the
     * {@code replaceAll(".*\\.", "")} this replaced ruled: within each
     * line-terminator-separated segment (the regex dot never crosses one),
     * everything through the last dot drops, a segment with no dot keeps
     * whole, and the terminators themselves stay. Scanning the bounds and
     * appending in place into the caller line's builder avoids compiling
     * that regex and copying every frame's name for the bounded
     * FACET_LARGE_MIRROR_REMOVED lines.
     */
    static void appendSimpleClassName(StringBuilder out, String className) {
        int segmentStart = 0;
        int lastDot = -1;
        for (int i = 0; i < className.length(); i++) {
            char c = className.charAt(i);
            if (c == '.') {
                lastDot = i;
            } else if (c == '\n' || c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029') {
                out.append(className, lastDot >= segmentStart ? lastDot + 1 : segmentStart, i + 1);
                segmentStart = i + 1;
                lastDot = -1;
            }
        }
        out.append(className, lastDot >= segmentStart ? lastDot + 1 : segmentStart, className.length());
    }

    /**
     * Names who removes a large mirror (a block atlas): bounded, with the caller chain. A removed atlas mirror is
     * recreated empty when the terrain next asks for it, and an atlas too large for the stub's capture cannot be
     * refilled from it - the terrain then draws black (ATM3).
     */
    private static int largeRemovalLogs;

    private static void facet$noteLargeRemoval(int glTextureId, Entry entry, String why) {
        if (entry == null || (long) entry.width * entry.height < 1024L * 1024L || largeRemovalLogs >= 6) {
            return;
        }
        largeRemovalLogs++;
        StringBuilder callers = new StringBuilder();
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        for (int i = 3; i < stack.length && i < 15; i++) {
            callers.append(i == 3 ? "" : " <- ");
            appendSimpleClassName(callers, stack[i].getClassName());
            callers.append('.').append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
        }
        System.out.println("[Facet] FACET_LARGE_MIRROR_REMOVED id=" + glTextureId + " " + entry.width + "x"
                + entry.height + " why=[" + why + "] callers=[" + callers + "]");
    }

    public void delete() {
        for (int i = 0; i < this.announceScratch.length; i++) {
            if (this.announceScratch[i] != null) {
                org.lwjgl.system.MemoryUtil.memFree(this.announceScratch[i]);
                this.announceScratch[i] = null;
            }
        }
        for (Entry entry : this.entries.values()) {
            facet$noteLargeRemoval(entry.glId, entry, "registry deleted");
            facet$bindlessRelease(entry.glId);
            entry.texture.delete();
        }
        this.entries.clear();
        if (this.adoptionStash != null) {
            this.adoptionStash.delete();
            this.adoptionStash = null;
        }
        facet$dropMemo();
        // Published images are dropped the same way forgetTexture drops one: the wrapper's sampler is released and
        // the image, its memory and its view are left to their owner. Skipping them would leak a sampler per
        // published name; deleting them like entries would destroy an image this class never created.
        for (VulkanGlTexture external : this.externalImages.values()) {
            external.delete();
        }
        this.externalImages.clear();
    }

    /**
     * {@return the {@code VkSamplerAddressMode} the named GL texture wraps with on this axis}, mapped through
     * {@link SamplerWrapMode#addressModeOf(int, boolean)} against this registry's device, so
     * {@code GL_MIRROR_CLAMP_TO_EDGE} is served only where the feature is enabled (#2747).
     * <p>
     * Read from the texture object itself rather than the currently bound unit: an announcement names its texture, so
     * a bind-side query would read whatever happened to be bound. On any failure the safe answer is clamp-to-edge,
     * which is what the mirror used before wrap modes were carried over at all.
     */
    private int wrapAddressMode(int glTextureId, int pname) {
        try {
            if (!captureStore().textureParameterRecorded(glTextureId, pname)) {
                // Nothing was recorded for this pname, so the answer is GL's context default - which for WRAP_S/T is
                // GL_REPEAT (GlStateManager.Profile.DEFAULT re-asserts it), not the CLAMP the stub used to hardcode.
                // Counted so a texture that relied on the default is distinguishable from one set to REPEAT.
                wrapDefaultsUsed++;
            }
            return SamplerWrapMode.addressModeOf(textureParameter(glTextureId, pname),
                    this.context.samplerMirrorClampToEdgeEnabled());
        } catch (RuntimeException | LinkageError error) {
            return SamplerWrapMode.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        }
    }
}
