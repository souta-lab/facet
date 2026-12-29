package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.LongBuffer;
import org.soutalab.facet.core.DebugProps;

/**
 * The texture-copy path: {@code glCopyTexImage2D}/{@code glCopyTexSubImage2D} served from an image this renderer owns.
 * <p>
 * Extracted from the former backend monolith (task-63) so this file can be owned on its own. The backend keeps
 * thin delegates with the same signatures, which is what lets every caller - the GL-less stub above all - stay
 * unchanged, and everything this service needs from the backend arrives through {@link Host}. The host surface is
 * deliberately read-only plus four operations: the pending-group flush, the idle wait, the diagnostics sink and the
 * registry. Nothing here reaches into the backend's own state.
 *
 * <p>Threading: render thread only, like the backend it serves.
 */
public final class TextureCopyService {

    /**
     * The backend surface this service is allowed to touch.
     * <p>
     * One method per fact the copy path reads, named after the backend field it exposes, so the extraction can be
     * checked by reading this interface rather than by diffing two thousand lines.
     * <p>
     * <b>This is the temporary boundary the refactoring plan records (R1a / §5.5), and the fields it exposes are the
     * list of what has to be narrowed.</b> The follow-up replaces them with a {@code ReadSource} - an image/view, its
     * extent and layout, a generation and a content version - plus the explicit ordering operations:
     * <ul>
     *   <li>{@code context} stays (the device and the command buffer are the service's own execution surface).</li>
     *   <li>{@code frameTarget} / {@code offTargetTarget} / {@code targetWidth} / {@code targetHeight} become the
     *       {@code ReadSource}'s image and extent, resolved by the host rather than by four separate reads.</li>
     *   <li>{@code mainTargetIdentity} / {@code framebufferColorTextureName} / {@code currentRenderTarget} /
     *       {@code currentRenderTargetIsMain} / {@code lastDrawnOffTargetIdentity} / {@code lastDrawnOffTargetFrame}
     *       are the routing facts behind {@code ownedReadImage}'s resolution; they belong to the read-source
     *       resolution and disappear from this surface when that moves.</li>
     *   <li>{@code frameId} / {@code lastDrawnImage} / {@code lastDrawnFrame} / {@code lastDrawnEpoch} /
     *       {@code passAttachedColorImage} / {@code passSubmissions} / {@code immediateWindowsThisFrame} /
     *       {@code immediateWindowBusy} / {@code immediateGroupCount} / {@code recordedImmediateGroupCount} /
     *       {@code currentGroupBatches} are diagnostics and ordering facts. The plan's own correction applies here:
     *       the same-copy reuse is decided by frame id and rectangle today and must move to the producer's content
     *       version (OPT-26/27), at which point the frame-id reads go away.</li>
     *   <li>{@code registry} stays (the destination mirror's patch path is this service's sink).</li>
     *   <li>{@code flushPendingBeforeGlDraw} / {@code waitForIdle} are the ordering contract and stay explicit.</li>
     *   <li>{@code record} / {@code describe} are the diagnostics sink.</li>
     * </ul>
     */
    public interface Host {
        VulkanContext context();

        FrameImageTarget frameTarget();

        /** {@return the GL-less frame target, or {@code null} when the target is not one}. */
        GllessFrameTarget offTargetTarget();

        int targetWidth();

        int targetHeight();

        /** Generation of the frame image, including replacements that may reuse Vulkan handles. */
        long targetGeneration();

        long frameId();

        /**
         * {@return the serial of the presented frame}, which is what "this frame" means for the copy reuse set below.
         * <p>
         * Deliberately not {@link #frameId()}: that counter advances on the world render path, and a GUI screen skips
         * it, so during the main menu it stands still. The reuse set is "one readback per frame per destination
         * rectangle", and keying it on a counter that does not move for a screen turns that into "one readback per
         * process". Measured (round 166, the menu): the game's per-frame {@code glCopyTexSubImage2D} of the 256x256
         * panorama viewport was answered from the frame-0 copy, so the panorama never moved even though
         * {@code panoramaTimer} advanced and {@code GuiMainMenu.java:417} rotated it every frame. A screen presents a
         * frame too, so the present serial is the counter that means "this frame" for both.
         */
        long presentSerial();

        long mainTargetIdentity();

        /** {@return the GL colour-texture name recorded for one framebuffer identity}, 0 when none. */
        int framebufferColorTextureName(long identity);

        long currentRenderTarget();

        boolean currentRenderTargetIsMain();

        long lastDrawnOffTargetIdentity();

        long lastDrawnOffTargetFrame();

        /**
         * {@return the present that last accepted a batch for {@link #lastDrawnOffTargetIdentity}}.
         * <p>
         * The read resolution's last resort asks "was this target drawn in the frame the copy is about", and for a
         * screen that is the present, not {@link #frameId()} (which a screen does not advance - see
         * {@link #presentSerial()}). Comparing a present against a frame id would never match, so the backend records
         * both and this is the one the decision uses.
         */
        long lastDrawnOffTargetPresent();

        long lastDrawnImage();

        long lastDrawnFrame();

        long lastDrawnEpoch();

        long passAttachedColorImage();

        int passSubmissions();

        int immediateWindowsThisFrame();

        boolean immediateWindowBusy();

        int immediateGroupCount();

        /**
         * {@return whether any immediate work is pending, including the group still being filled}.
         * <p>
         * {@link #immediateGroupCount()} counts only the groups already queued for a window. The main menu's panorama
         * offers its cube quads and then issues the copy that reads them back in the same breath
         * ({@code GuiMainMenu.renderSkybox -> drawPanorama -> rotateAndBlurSkybox}), so at the copy those quads are
         * still in the group being filled - a guard that asked only the queued count skipped the flush entirely and the
         * copy read the image *before* the draws it is a copy of. Measured (round 215, run r212-panhost-steady2): the
         * copy's rectangle was the menu's grey gradient at every present (bands 226..253, opaque=0) and never the cube.
         */
        boolean hasPendingImmediateWork();

        /** {@return whether the world pass is the one drawing} - the copies that need the host route are the menu's. */
        boolean worldPassActive();

        int recordedImmediateGroupCount();

        int currentGroupBatches();

        VulkanTextureRegistry registry();

        /** Submits the frame's queued groups: the copy must read what the game has already drawn. */
        void flushPendingBeforeGlDraw();

        /** Submit any open frame recording before an asynchronous copy, without waiting for GPU completion. */
        boolean submitCopySource();

        /**
         * Queue any open frame recording ahead of an asynchronous copy <em>without</em> flushing it to the
         * queue: the copy's own deferred entry is appended behind it and the copy's single flush submits
         * both in one {@code vkQueueSubmit}, array order preserving frame-then-copy. The caller owes that
         * flush before it answers - and on every refusal after queueing, so no queued source is left for a
         * later boundary to submit after the draws that were meant to read the copy. The default is the
         * flushing form, which is always correct and merely uncoalesced.
         */
        default boolean queueCopySource() {
            return submitCopySource();
        }

        /** {@return whether the GPU confirmed every submission}; a false is a refusal, never a fallback. */
        boolean waitForIdle();

        /**
         * {@return the framebuffer identity whose bind reported this colour texture}, or {@code Long#MIN_VALUE}.
         * The {@code glReadPixels} path resolves a bound read framebuffer by its GL name: the stub records which
         * colour texture that name carries (raw GL and vanilla binds both), and the identity that texture was
         * reported under is the one whose pair the read's pixels live in.
         */
        long identityForColorTexture(int glTextureName);

        /**
         * {@return the framebuffer identity reported under this GL framebuffer-object name}, or
         * {@code Long#MIN_VALUE}. The mixin sees both at bind time; the stub only has the name, so a readback bound to
         * a vanilla framebuffer - which may never have called {@code glFramebufferTexture2D} through the stub, the
         * main framebuffer being the measured case - resolves through this map instead of the colour-texture chain.
         */
        long identityForFramebufferName(int framebufferObject);

        void record(String diagnostic);

        /** {@return one line describing a throwable}, the same text the backend's own diagnostics use. */
        String describe(Throwable error);
    }

    /**
     * The native route is unconditional (QUEUE 396 removed the switch that forced the host route - flush, device
     * wait, readback, upload - as a measurement control): the native route is what the menu's frame should pay, and
     * the host route below stays reachable as the fallback for a copy the blit refuses, with the counters saying
     * which one ran.
     */
    /*
     * Whether a window-source copy ({@code readFbo == 0}) may take the native blit route.
     * <p>
     * A default-framebuffer read owes alpha 1, even when the shared frame image has nonopaque alpha. The native route
     * therefore uses a scratch image and compute pass to set alpha within the copied rectangle. When unsupported,
     * the host route still applies the rule.
     */

    /**
     * {@code -Dfacet.debug.copyOrderProbe=true}: read the copy's source corner back and name its content. The probe
     * pays a device wait per copy, so it is opt-in and never part of a leg's timing.
     */
    private static final boolean COPY_ORDER_PROBE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.copyOrderProbe");

    /** Bounded lines for the copy's read resolution (see {@link #ownedReadImage}). */
    private static final int READ_RESOLVE_LOG_LIMIT =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.vulkan.readResolveLog", 6).intValue();

    private final Host host;
    private VulkanOpaqueCopy opaqueCopy;
    private String opaqueCopyUnavailable;

    /** Copy requests served from an owned image, and those refused, with the reason of the last refusal. */
    private int textureCopiesServed;
    private int textureCopiesRefused;
    /** How many served copies have printed their rectangle's statistics (bounded, for the picture question). */
    private int textureCopySamples;
    /**
     * The present the served-copy set belongs to, and the destination rectangles already served in it.
     * <p>
     * The menu asks for the same rectangle seven times per frame; one readback answers all seven, and this set is what
     * makes that a decision rather than a repeated cost. Cleared whenever the present changes - deliberately not
     * {@code frameId}, which advances on the world render path and therefore does not move while a screen is up: keyed
     * on it, this set was never cleared during the main menu, and the game's per-frame 256x256 panorama copy was
     * answered from the first frame's content, so the panorama did not move while {@code panoramaTimer} advanced.
     */
    private long textureCopyPresent = -1L;
    /**
     * The copies served this present, keyed by the exact 9-field request tuple against the content marker they were
     * served at. Stored in reusable primitive parallel arrays (zero String/Long allocation per copy, exact B08 tuple
     * match with zero collision risk).
     */
    private static final int COPY_CACHE_INITIAL_CAP = 8;
    private int copyCacheSize;
    private int[] copyCacheDest = new int[COPY_CACHE_INITIAL_CAP];
    private int[] copyCacheLevel = new int[COPY_CACHE_INITIAL_CAP];
    private int[] copyCacheXoff = new int[COPY_CACHE_INITIAL_CAP];
    private int[] copyCacheYoff = new int[COPY_CACHE_INITIAL_CAP];
    private int[] copyCacheX = new int[COPY_CACHE_INITIAL_CAP];
    private int[] copyCacheY = new int[COPY_CACHE_INITIAL_CAP];
    private int[] copyCacheW = new int[COPY_CACHE_INITIAL_CAP];
    private int[] copyCacheH = new int[COPY_CACHE_INITIAL_CAP];
    private long[] copyCacheImage = new long[COPY_CACHE_INITIAL_CAP];
    private long[] copyCacheMarker = new long[COPY_CACHE_INITIAL_CAP];

    private int findCopyCacheIndex(int destName, int level, int xoffset, int yoffset,
            int x, int y, int width, int height, long image) {
        for (int i = 0; i < this.copyCacheSize; i++) {
            if (this.copyCacheDest[i] == destName && this.copyCacheImage[i] == image
                    && this.copyCacheX[i] == x && this.copyCacheY[i] == y
                    && this.copyCacheW[i] == width && this.copyCacheH[i] == height
                    && this.copyCacheXoff[i] == xoffset && this.copyCacheYoff[i] == yoffset
                    && this.copyCacheLevel[i] == level) {
                return i;
            }
        }
        return -1;
    }

    private void putCopyCache(int existingIndex, int destName, int level, int xoffset, int yoffset,
            int x, int y, int width, int height, long image, long marker) {
        if (existingIndex >= 0 && existingIndex < this.copyCacheSize) {
            this.copyCacheMarker[existingIndex] = marker;
            return;
        }
        int idx = this.copyCacheSize;
        if (idx == this.copyCacheDest.length) {
            int nextCap = idx * 2;
            this.copyCacheDest = java.util.Arrays.copyOf(this.copyCacheDest, nextCap);
            this.copyCacheLevel = java.util.Arrays.copyOf(this.copyCacheLevel, nextCap);
            this.copyCacheXoff = java.util.Arrays.copyOf(this.copyCacheXoff, nextCap);
            this.copyCacheYoff = java.util.Arrays.copyOf(this.copyCacheYoff, nextCap);
            this.copyCacheX = java.util.Arrays.copyOf(this.copyCacheX, nextCap);
            this.copyCacheY = java.util.Arrays.copyOf(this.copyCacheY, nextCap);
            this.copyCacheW = java.util.Arrays.copyOf(this.copyCacheW, nextCap);
            this.copyCacheH = java.util.Arrays.copyOf(this.copyCacheH, nextCap);
            this.copyCacheImage = java.util.Arrays.copyOf(this.copyCacheImage, nextCap);
            this.copyCacheMarker = java.util.Arrays.copyOf(this.copyCacheMarker, nextCap);
        }
        this.copyCacheDest[idx] = destName;
        this.copyCacheLevel[idx] = level;
        this.copyCacheXoff[idx] = xoffset;
        this.copyCacheYoff[idx] = yoffset;
        this.copyCacheX[idx] = x;
        this.copyCacheY[idx] = y;
        this.copyCacheW[idx] = width;
        this.copyCacheH[idx] = height;
        this.copyCacheImage[idx] = image;
        this.copyCacheMarker[idx] = marker;
        this.copyCacheSize = idx + 1;
    }
    /** Copies served for one present, and the most any single present has served (the panorama's seven passes). */
    private int textureCopiesServedThisPresent;
    private int textureCopiesServedLastPresent;
    private int textureCopiesServedPeakPerPresent;
    private int textureCopiesReServedAfterContentChange;
    private int textureCopiesReusedInFrame;
    /** Readback submissions the copy path actually made, and the wall time they took. */
    private int textureCopyReadbacks;
    private long textureCopyReadbackNanos;
    /**
     * How many pixels of the copies that read the window got their alpha forced to opaque, and how many such copies
     * there were. The GL rule and the measurement that names it are at the forcing site in {@code copyTexture}: the
     * default framebuffer has no alpha bits, so the emulation owes the game an alpha read of 1. Counted rather than
     * assumed - a leg whose menu picture is still flat and whose count is 0 has a different fault.
     */
    private long textureCopyWindowAlphaForced;
    private int textureCopyWindowAlphaCopies;
    /** Copies served in the present the copy is in, so a probe can name "the last one of a frame" and "the first". */
    private int copiesThisPresent;
    /**
     * Every call into the copy in this present, including the ones the cache answers without a readback.
     * <p>
     * It exists because the question "what does the cube's face test its depth against" cannot be asked at the
     * readback: the readback happens once per frame, right after the cube, and the blur's own depth write lands after
     * it. The last call of a frame is the moment the next frame's cube will inherit, so the two ends of one frame
     * have to be read separately - a single sample at the readback cannot tell "the depth is 1.0 when the cube draws"
     * from "the depth is 1.0 after the cube and 0.75 before the next one".
     */
    private final CopyTrace copyTrace = new CopyTrace();

    static final class CopyTrace {
        private int calls;
        private int cacheLines;
        private int sampleLines;

        void beginPresent() { calls = 0; }
        int nextCall() { return ++calls; }

        // A cache line carries no numeric pixels. Keep the measured sample budget intact.
        boolean claim(long present, boolean cached) {
            if (present < 50) return false;
            if (cached) {
                if (cacheLines >= 40) return false;
                cacheLines++;
            } else {
                if (sampleLines >= 40) return false;
                sampleLines++;
            }
            return true;
        }
    }

    /** How many native blits were declined because the window's alpha rule cannot be expressed by a blit. */
    private int textureCopyWindowAlphaBlitsDeclined;
    private String lastTextureCopyRefusal = "none";
    private int readResolveLogs;
    /** Bounded lines for reads refused because the resolved chain pair was never acquired (see ownedReadImage). */
    private int virginPairReadLogs;
    /** Copies that took the native GPU blit route, and those the blit refused, with the last reason. */
    private int textureCopyBlits;
    private int textureCopyBlitRefusals;
    private String lastTextureCopyBlitRefusal = "none";
    /** Reads that resolved through the frame's last non-main draw target rather than the bound target (panorama). */
    private int readResolvedFromLastDrawnTarget;
    private int copyReadLogs;
    /** Bounded lines for reads refused because the image is a non-default-format chain pair (QUEUE 404, R10). */
    private int formatRefusedReadLogs;
    /** Bounded lines for reads refused because the resting layout names no defined content (#1879). */
    private int undefinedRestingReadLogs;
    private int copyCallerLogs;
    /** Bounded lines for the window-alpha predicate's live inputs (see {@link #windowAlphaSource(int, long)}). */
    private int windowAlphaProbeLogs;

    public TextureCopyService(Host host) {
        if (host == null) {
            throw new IllegalArgumentException("host must be set");
        }
        this.host = host;
    }

    /** Called only after GPU work has settled and retired scratch images were drained. */
    void delete() {
        if (this.opaqueCopy != null) this.opaqueCopy.delete();
        this.opaqueCopy = null;
    }

    /** {@return copies served}, for the backend's summary line (the field itself stays here). */
    public int textureCopiesServed() {
        return this.textureCopiesServed;
    }

    public int textureCopiesRefused() {
        return this.textureCopiesRefused;
    }

    public int textureCopiesReusedInFrame() {
        return this.textureCopiesReusedInFrame;
    }

    public int textureCopyReadbacks() {
        return this.textureCopyReadbacks;
    }

    public long textureCopyReadbackNanos() {
        return this.textureCopyReadbackNanos;
    }

    public String lastTextureCopyRefusal() {
        return this.lastTextureCopyRefusal;
    }

    public int readResolvedFromLastDrawnTarget() {
        return this.readResolvedFromLastDrawnTarget;
    }

    /**
     * {@return the most copies any one present has served}, which is the number the panorama's seven
     * {@code rotateAndBlurSkybox} passes make: one per pass, not one per frame. A cache that answers them all from the
     * first copy shows 1 here, which is what the menu's flat picture was.
     */
    public int textureCopiesServedPeakPerPresent() {
        return Math.max(this.textureCopiesServedPeakPerPresent, this.textureCopiesServedLastPresent);
    }

    /** {@return copies re-served because the same request's source content had changed since the cached one}. */
    public int textureCopiesReServedAfterContentChange() {
        return this.textureCopiesReServedAfterContentChange;
    }

    /** {@return copies the GPU wrote into the mirror directly}. */
    public int textureCopyBlits() {
        return this.textureCopyBlits;
    }

    /** {@return copies the native route refused, which then took the host route}. */
    public int textureCopyBlitRefusals() {
        return this.textureCopyBlitRefusals;
    }

    public String lastTextureCopyBlitRefusal() {
        return this.lastTextureCopyBlitRefusal;
    }

    /**
     * Appends a class name with its package stripped, exactly as the
     * {@code replaceAll(".*\\.", "")} this replaced ruled: within each
     * line-terminator-separated segment (the regex dot never crosses one),
     * everything through the last dot drops, a segment with no dot keeps
     * whole, and the terminators themselves stay. Scanning the bounds and
     * appending in place into the caller line's builder avoids compiling
     * that regex and copying every frame's name for the bounded
     * FACET_COPY_CALLER lines.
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
     * Serves one {@code glCopyTexImage2D}/{@code glCopyTexSubImage2D} from an image this renderer owns.
     * <p>
     * The caller is the GL-less stub, which knows the destination texture name, the level and offset the copy names,
     * and the source rectangle. The pixels come from the same route the presented-image dump uses (a transfer-source
     * copy into a host-visible buffer), but of a rectangle of the owned image rather than of the whole swapchain image
     * at the swap point.
     * <p>
     * The copy is synchronous on purpose. The game draws the faces, copies them and then draws the blur from the copy
     * in the same frame: a read that returned the previous frame's content would put the blur on the wrong pixels, and
     * the ordering is the game's, not the renderer's to defer. So the pending groups are flushed (which submits and
     * waits - the same immediate-window path an ordering flush uses) before the rectangle is read.
     * <p>
     * One readback per frame per destination rectangle. The menu asks for the same 256x256 region seven times a frame
     * (GuiMainMenu.rotateAndBlurSkybox, each pass followed by three blur quads), and seven queue waits per frame is a
     * menu that stutters: measured as the cost this method reports. The later requests in the same frame are answered
     * from the content the first one read, which is a stated simplification - vanilla's passes each see the blur the
     * pass before them drew - and the counter {@code textureCopiesReusedInFrame} says how many were answered that way,
     * so the difference is visible rather than implied.
     *
     * @param destName the GL texture name the copy writes into
     * @param level    the destination level; only level 0 is served, because the mirror's patch path is level 0
     * @param xoffset  the destination offset inside that level
     * @param yoffset  the destination offset inside that level
     * @param x        the source rectangle's left edge in the read framebuffer
     * @param y        the source rectangle's bottom edge in the read framebuffer (GL's origin)
     * @param width    the source rectangle's width, also the copied width
     * @param height   the source rectangle's height, also the copied height
     * @param readFbo  the framebuffer the game bound for reading
     * @return {@code "served"} when the pixels reached the destination mirror, otherwise a reason that names itself
     */
    public String serveTextureCopy(int destName, int level, int xoffset, int yoffset,
            int x, int y, int width, int height, int readFbo) {
        if (destName == 0 || width <= 0 || height <= 0) {
            return refuseTextureCopy("invalid arguments: dest=" + destName + " " + width + "x" + height);
        }
        // Which caller issues the copy: the panorama's is GuiMainMenu.renderSkybox (after its 64 cubes are drawn), and
        // a splash/loading copy would come before every draw - measured, the copy served at frame 0 runs with
        // lastDrawnFrame=-1, so the two cannot be told apart by the counters alone. Bounded, the BH-06 pattern.
        if (this.copyCallerLogs < 4) {
            this.copyCallerLogs++;
            StackTraceElement[] frames = Thread.currentThread().getStackTrace();
            StringBuilder caller = new StringBuilder();
            for (int i = 2; i < Math.min(frames.length, 16); i++) {
                appendSimpleClassName(caller, frames[i].getClassName());
                caller.append('.').append(frames[i].getMethodName()).append(':')
                        .append(frames[i].getLineNumber()).append(" <- ");
            }
            System.out.println("[Facet] FACET_COPY_CALLER dest=" + destName + " " + width + "x" + height
                    + " frame=" + this.host.frameId()
                    // What the flush would see, so which of its two early returns fired is a fact: an empty queue
                    // means the cubes' offers arrive after this copy, a busy window means it must wait instead.
                    + " windowBusy=" + this.host.immediateWindowBusy()
                    + " groups=" + this.host.immediateGroupCount()
                    + " recorded=" + this.host.recordedImmediateGroupCount()
                    + " groupBatches=" + this.host.currentGroupBatches()
                    + " callers=[" + caller + "]");
        }
        if (level != 0) {
            // The mirror's patch path carries level 0 only (announceFullPixels walks data[level] from 0 and stops at the
            // first absent level), so a copy into a higher level is named rather than written to level 0 as if it were
            // the same image. No measured caller does this: the panorama copies into level 0.
            return refuseTextureCopy("level " + level + " (the mirror's patch path serves level 0)");
        }
        long image = ownedReadImage(readFbo);
        if (image == 0L) {
            return refuseTextureCopy("read framebuffer " + readFbo + " is not an image this renderer owns");
        }
        // Chain pairs can be smaller than the window. Never pass the window extent as the source extent of a
        // downsample framebuffer: a rectangle valid for the window can lie outside the actual Vulkan image.
        long sourceExtent = ownedImageExtentPacked(image);
        if (sourceExtent < 0L) return refuseTextureCopy("the source image extent is unknown");
        int sourceImageWidth = facet$ownedExtentWidth(sourceExtent);
        int sourceImageHeight = facet$ownedExtentHeight(sourceExtent);
        if (!rectangleFits(x, y, width, height, sourceImageWidth, sourceImageHeight)) {
            return refuseTextureCopy("the source rectangle " + x + "," + y + " " + width + "x" + height
                    + " is not inside the " + sourceImageWidth + "x" + sourceImageHeight + " image");
        }
        // The frame's first request for this destination rectangle pays for the readback; the rest are answered from it.
        // B08: exact tuple comparison across all 9 fields including source image, stored in reusable primitive arrays
        // so there is neither bit-mix collision risk nor per-copy String/Long allocation.
        // ...and the entry remembers the content marker it was served at, because "the same request" is not "the same
        // pixels": the panorama asks for the same 256x256 seven times per frame and draws a blurred quad between them
        // (GuiMainMenu.rotateAndBlurSkybox), so each pass's source content differs from the last one's. A copy whose
        // source has changed since the cached one is never elided - the marker is the last draw's epoch, which moves
        // exactly when a draw has landed in the image since.
        // The marker carries the *window* count as well as the draw epoch, and that is the difference between one
        // copy per frame and vanilla's seven. `lastDrawnEpoch` moves when a draw lands in an image the terrain path
        // owns; the panorama's blur quads are immediate-window draws, so between two iterations of
        // `GuiMainMenu.rotateAndBlurSkybox` the epoch did not move and six of the seven requests were answered from
        // the cache with the *first* iteration's pixels - measured on the main menu: `textureCopyReadbacks=216` over
        // 216 presents with `textureCopiesServed=1512`, i.e. one readback per frame where vanilla re-copies after
        // every blur pass and so accumulates seven. Vanilla's background is the accumulation; a single pass leaves it
        // sharp. The window counter is a superset of "the content may have changed", so it can only cause extra
        // copies, never a stale one - the cost is six more readbacks per menu frame on the host path, and the
        // native-copy path is where that cost belongs.
        long copyMarker = (this.host.lastDrawnEpoch() * 1000003L + this.host.lastDrawnFrame()) * 131071L
                + this.host.immediateWindowsThisFrame();
        // The serial is the present's, not frameId's: a screen presents without advancing frameId, and keying on frameId
        // made this set never clear during the menu, so the panorama's per-frame copy was served from the first frame's
        // content (round 166 - the reason the main menu's panorama did not move).
        if (this.textureCopyPresent != this.host.presentSerial()) {
            this.textureCopyPresent = this.host.presentSerial();
            this.copiesThisPresent = 0;
            this.copyTrace.beginPresent();
            this.copyCacheSize = 0;
            this.textureCopiesServedThisPresent = 0;
            if (this.textureCopiesServedLastPresent > this.textureCopiesServedPeakPerPresent) {
                this.textureCopiesServedPeakPerPresent = this.textureCopiesServedLastPresent;
            }
            this.textureCopiesServedLastPresent = 0;
        }
        int copyCall = this.copyTrace.nextCall();
        int copyCacheIndex = findCopyCacheIndex(destName, level, xoffset, yoffset, x, y, width, height, image);
        if (copyCacheIndex >= 0 && this.copyCacheMarker[copyCacheIndex] == copyMarker) {
            this.textureCopiesReusedInFrame++;
            this.textureCopiesServed++;
            this.textureCopiesServedLastPresent++;
            // #1202: the probe must fire on the route the copy actually takes. A cache serve returns before
            // the native-blit probe below, so a menu frame whose copies are mostly cache hits printed no
            // FACET_COPY_ORDER at all. The cached pixels are the ones served earlier in this same present at
            // the same content marker, so this line names the route and the marker instead of re-reading.
            if (COPY_ORDER_PROBE && this.copyTrace.claim(this.host.presentSerial(), true)) {
                System.out.println("[Facet] FACET_COPY_ORDER present=" + this.host.presentSerial()
                        + " call=" + copyCall
                        + " route=cache src=" + x + "," + y + " " + width + "x" + height
                        + " corner=cached marker=" + copyMarker);
            }
            return "served";
        }
        if (copyCacheIndex >= 0) {
            // The request is the same and the content is not: counted, so "the cache elided a copy that had to happen"
            // is a number rather than an inference from a picture.
            this.textureCopiesReServedAfterContentChange++;
        }
        // ---- the native route: the GPU writes the mirror, so the render thread neither waits for the source's draws
        // nor round-trips the pixels through host memory. Everything checkable was checked before this point, and the
        // blit's own refusal names itself; the host route below stays reachable and the counters say which ran.
        {
            boolean copySourceQueued = false;
            String blitRefusal = this.host.registry().blitRefusal(destName, image, sourceImageWidth,
                    sourceImageHeight, x, y, width, height, xoffset, yoffset);
            boolean windowSource = windowAlphaSource(readFbo, image);
            boolean sampleDestination = false;
            // #1178 seat A2: the opaque copy must bind the view of the image the copy actually resolved
            // to - the frame image's view only describes the frame image. A default-pair or chain-pair
            // source (both reachable as window sources since seat A1) has its own view and generation,
            // selected by windowCopySource; an image with no known view refuses here instead of silently
            // opaquing the frame image's contents.
            long[] windowCopySource = windowSource ? windowCopySource(image) : null;
            long sourceGeneration = windowCopySource == null ? 0L : windowCopySource[1];
            long sourceView = windowCopySource == null ? 0L : windowCopySource[0];
            if (blitRefusal == null && windowSource && windowCopySource == null) {
                blitRefusal = "the window copy source image has no view this renderer owns";
            }
            if (blitRefusal == null && windowSource && windowCopySource[2] == WINDOW_COPY_SOURCE_FRAME
                    && !this.host.frameTarget().colorImageSampled()) {
                blitRefusal = "the borrowed swapchain image lacks VK_IMAGE_USAGE_SAMPLED_BIT";
            }
            if (blitRefusal == null && windowSource) {
                try {
                    if (this.opaqueCopyUnavailable != null) {
                        blitRefusal = this.opaqueCopyUnavailable;
                    } else {
                        if (this.opaqueCopy == null) this.opaqueCopy = new VulkanOpaqueCopy(this.host.context());
                        this.opaqueCopy.prepare(width, height, image, sourceView, sourceGeneration);
                    }
                } catch (RuntimeException | LinkageError error) {
                    if (this.host.context().facet$isDeviceLost()) throw error;
                    this.opaqueCopyUnavailable = "the opaque window-copy pipeline is unavailable: " + error;
                    blitRefusal = this.opaqueCopyUnavailable;
                }
            }
            if (blitRefusal == null) {
                // Whatever is already recorded is submitted before this copy is recorded, unconditionally. Gating it on
                // hasPendingImmediateWork is what let the copy read a corner the current frame had not drawn into yet: the
                // groups are dequeued into an open pass before they are submitted, so the queue can be empty while the
                // frame's panorama sits recorded-but-unsubmitted. Measured on the title screen: the copy captured the
                // previous frame's GUI text from that corner (texture 23 dumped as mirrored overlay strings at mean 67.8
                // against 122.1 for a panorama-only frame) and the blur chain magnified it across the background.
                boolean pendingBeforeCopy = this.host.hasPendingImmediateWork();
                this.host.flushPendingBeforeGlDraw();
                if (COPY_ORDER_PROBE && this.copyTrace.claim(this.host.presentSerial(), false)) {
                    // What the corner holds *after* the flush: the copy's own source, measured before the copy takes it.
                    // A landscape here means the draws land where they should and the blit reads elsewhere; the overlay's
                    // text means the panorama is not drawn yet at this point in the frame.
                    String corner = "unread";
                    if (x == 0 && y == 0 && width <= 256 && height <= 256) {
                        // Wait first: without it the read can see the image as it stood before this frame's draws were
                        // executed, which is how "the corner holds text" was measured on schedules that had simply not
                        // run yet. Read the copy's own source image, not the frame target: on the borrowed-window
                        // route they are different images, and the frame target's corner is the previous present's
                        // composite (measured 2026-12-11: corner RGB matched the final frame's top-left, logo
                        // fragment included, identical across all seven blur copies).
                        // The rectangle needs the same row flip the host route applies below: GL's (0,0) corner is
                        // the bottom-left, which in a borrowed frame image sits at flipY(height, y, height), not at
                        // row 0. Reading row 0 measured the presented frame's top-left (logo included) on every
                        // copy, which is the identical-across-copies reading above - a probe seat, not a copy seat.
                        // A declined submit likewise leaves the source unsubmitted, so the read is skipped and
                        // named instead of reporting the stale corner as this copy's source.
                        sampleDestination = windowSource;
                        boolean submitted = this.host.submitCopySource();
                        boolean idle = submitted && this.host.waitForIdle();
                        int probeY = facet$borrowedFrameImage(image)
                                ? PresentFlip.flipY(sourceImageHeight, y, height) : y;
                        int[] probe = idle ? readImageRectangle(image, x, probeY, width, height,
                                facet$readRestingLayout(image)) : null;
                        if (!idle) {
                            corner = "unsubmitted";
                        }
                        if (probe != null && probe.length > 0) {
                            long sumR = 0L;
                            long sumG = 0L;
                            long sumB = 0L;
                            long sumA = 0L;
                            int bright = 0;
                            for (int pixel : probe) {
                                int r = (pixel >> 16) & 0xFF;
                                int g = (pixel >> 8) & 0xFF;
                                int b = pixel & 0xFF;
                                sumR += r;
                                sumG += g;
                                sumB += b;
                                sumA += (pixel >>> 24) & 0xFF;
                                if (r + g + b > 690) {
                                    bright++;
                                }
                            }
                            corner = String.format(java.util.Locale.ROOT,
                                    "mean=%.1f rgb=%.1f,%.1f,%.1f alpha=%.1f bright=%.4f",
                                    Float.valueOf((float) ((double) (sumR + sumG + sumB)
                                            / (double) (probe.length * 3))),
                                    Float.valueOf((float) ((double) sumR / (double) probe.length)),
                                    Float.valueOf((float) ((double) sumG / (double) probe.length)),
                                    Float.valueOf((float) ((double) sumB / (double) probe.length)),
                                    Float.valueOf((float) ((double) sumA / (double) probe.length)),
                                    Float.valueOf((float) bright / (float) probe.length));
                            if (VulkanGlTexture.mirrorDumpConfigured()) {
                                java.nio.ByteBuffer rgba = org.lwjgl.system.MemoryUtil
                                        .memAlloc(width * height * 4);
                                try {
                                    for (int index = 0; index < probe.length; index++) {
                                        int value = probe[index];
                                        rgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                                        rgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                                        rgba.put(index * 4 + 2, (byte) (value & 0xFF));
                                        rgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                                    }
                                    VulkanGlTexture.dumpStageImage(
                                            "corner-p" + this.host.presentSerial() + "-c"
                                                    + copyCall,
                                            rgba, width, height);
                                } finally {
                                    org.lwjgl.system.MemoryUtil.memFree(rgba);
                                }
                            }
                        }
                    }
                    System.out.println("[Facet] FACET_COPY_ORDER present=" + this.host.presentSerial()
                            + " call=" + copyCall
                            + " pending=" + pendingBeforeCopy
                            + " src=" + x + "," + y + " " + width + "x" + height + " corner=" + corner);
                    // #1178: the depth counterpart of the corner read, on the route the panorama copy actually
                    // takes. The existing FACET_DEPTH_END readback sits on the host route behind a hard-coded
                    // present window and the mirror-dump switch, so the native blit route - the menu's usual
                    // path - never reaches it, and a leg cannot separate "the copy reads stale colour" from
                    // "the depth the cube tested against is stale" on the copies that matter. Same helper, same
                    // line shape, gated by this probe's own flag: the first copy of a present (right after this
                    // frame's cube) and the seventh (after the blurs, the state the next frame's cube inherits).
                    // A failed submit or read is named on the line instead of staying silent, so an absent
                    // sample is never read as a cleared box.
                    if (windowSource && (copyCall == 1 || copyCall == 7)
                            && this.host.frameTarget() != null
                            && this.host.frameTarget().depthImage() != 0L) {
                        boolean depthSubmitted = this.host.submitCopySource();
                        boolean depthIdle = depthSubmitted && this.host.waitForIdle();
                        int depthWidth = Math.min(256, this.host.targetWidth());
                        int depthHeight = Math.min(256, this.host.targetHeight());
                        float[] depthBox = depthIdle ? readDepthRectangle(this.host.frameTarget().depthImage(),
                                0, 0, depthWidth, depthHeight, VulkanDepthFormat.chosen(),
                                this.host.frameTarget().depthLayout(), this.host.frameTarget().depthLayout())
                                : null;
                        if (depthBox != null) {
                            float depthMin = Float.MAX_VALUE;
                            int depthAtOne = 0;
                            for (float value : depthBox) {
                                depthMin = Math.min(depthMin, value);
                                if (value >= 0.999F) {
                                    depthAtOne++;
                                }
                            }
                            System.out.println("[Facet] FACET_DEPTH_END present=" + this.host.presentSerial()
                                    + " call=" + copyCall + " route=native"
                                    + " min=" + depth3(depthMin) + " atOne=" + depthAtOne + "/" + depthBox.length);
                        } else {
                            System.out.println("[Facet] FACET_DEPTH_END present=" + this.host.presentSerial()
                                    + " call=" + copyCall + " route=native"
                                    + " read=" + (depthIdle ? "unread" : "unsubmitted"));
                        }
                    }
                }
                // #1561 submit coalescing: queue the frame recording instead of flushing it, so the blit
                // entry appended below and this source go out in the blit's one vkQueueSubmit. Queue order
                // is still source draws, then blit, then (recorded after this call returns) the blur draws
                // that sample the mirror - deferring the blit itself past those draws would read stale, and
                // is not what this does. Measured before: two flushes per panorama iteration (present +
                // textureStandalone, ~15 queue submits per menu frame at present 120).
                if (!this.host.queueCopySource()) {
                    blitRefusal = "the source's recordings could not be submitted before the native copy";
                } else {
                    copySourceQueued = true;
                }
            }
            if (windowSource) {
                // Re-resolve the source's view and generation the same way they were chosen above
                // (#1178 seat A2): the copy is refused when the resolved image's own view or
                // generation moved while preparing, whatever image stands in for the window.
                long[] currentWindowCopySource = windowCopySource(image);
                if (currentWindowCopySource == null || currentWindowCopySource[0] != sourceView
                        || currentWindowCopySource[1] != sourceGeneration) {
                    if (copySourceQueued) {
                        this.host.context().facet$flushBatchedSubmits(
                                VulkanContext.FlushSubmitCaller.TEXTURE_STANDALONE);
                    }
                    return refuseTextureCopy("the copy source image changed while preparing the copy");
                }
            }
            if (blitRefusal == null) {
                VkCommandBuffer commands = this.host.context().beginCommands();
                try {
                    String recorded = this.host.registry().blitInto(destName, commands, image,
                            sourceImageWidth, sourceImageHeight, x, y, width, height, xoffset, yoffset,
                            windowSource ? this.opaqueCopy : null,
                            windowSource && facet$borrowedFrameImage(image),
                            windowSource ? facet$readRestingLayout(image)
                                    : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL);
                    if (recorded == null) {
                        // Relinquish the buffer before handing it off: a failed submit may already have disposed
                        // of it, and a later flush may fail after a batch has partly reached the GPU.
                        VkCommandBuffer submitted = commands;
                        commands = null;
                        this.host.context().facet$submitDeferred(submitted, 0L);
                        // Ordering: this flush also carries the queued source entry ahead of the blit (one
                        // vkQueueSubmit, array order), which is the coalescing above. The deferred list is
                        // normally flushed at the frame boundary, which is *after* the
                        // draws that sample the mirror this blit fills - the blur passes (`rotateAndBlurSkybox`) land
                        // in the same frame's recordings and would read the stale mirror. Submitting now keeps the
                        // blit in queue order before everything the game records from here on, which is the ordering
                        // the host route got from waiting for the device. Measured as the main menu's panorama: with
                        // the host route the frame held 50,882 distinct colours, with the
                        // deferred blit 1,830 - a grey background.
                        this.host.context().facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.TEXTURE_STANDALONE);
                        if (sampleDestination) {
                            traceWindowDestination(destName, xoffset, yoffset, width, height, copyCall);
                        }
                        this.textureCopyBlits++;
                        putCopyCache(copyCacheIndex, destName, level, xoffset, yoffset, x, y, width, height, image,
                                copyMarker);
                        this.copiesThisPresent++;
                        this.textureCopiesServed++;
                        this.textureCopiesServedThisPresent++;
                        this.textureCopiesServedLastPresent++;
                        return "served";
                    }
                    blitRefusal = recorded;
                } catch (RuntimeException | LinkageError error) {
                    if (this.host.context().facet$isDeviceLost()) throw error;
                    blitRefusal = "the native copy threw: " + error;
                } finally {
                    if (commands != null && !this.host.context().facet$isDeviceLost()) {
                        this.host.context().facet$abandonCommands(commands);
                    }
                }
            }
            if (copySourceQueued) {
                // The blit never appended its entry, so the queued source owes its own flush here: the host
                // route below waits for the device, and a merely queued entry is not submitted work a wait
                // can confirm.
                this.host.context().facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.TEXTURE_STANDALONE);
            }
            this.textureCopyBlitRefusals++;
            this.lastTextureCopyBlitRefusal = blitRefusal;
        }
        // ---- the host route: flush, wait for the device, read the rectangle back and upload it. Kept reachable (a
        // device without the blit features, a mirror that does not exist yet, a blit refusal above) and counted.
        // What the game drew into that image is still queued as groups: submitting them is what makes the read the
        // frame the copy is about. flushPendingBeforeGlDraw draws into an open pass if there is one, otherwise it opens
        // and completes an immediate window, which is the same ordering boundary the game's own draw calls use.
        // Unconditional on purpose: the copy reads the window's own corner, and the content that belongs there is
        // what the game drew before this call. Measured on the title screen, the guard let a copy run while this
        // frame's panorama was still queued, so the corner held the previous frame's GUI text; the copy captured
        // it (texture 23 dumped as mirrored overlay text, mean 67.8 against the panorama-only 122.1), the blur
        // passes magnified it, and the background came out as a field of letterforms.
        if (true) {
            this.host.flushPendingBeforeGlDraw();
        }
        if (!this.host.waitForIdle()) {
            return refuseTextureCopy("the GPU did not confirm the draws before the copy completed");
        }
        this.copiesThisPresent++;
        // The depth the *next* frame's cube will test against, read at the last copy call of this present (after the
        // seven blurs), beside the value at the first call (right after this frame's cube). Both ends of one frame in
        // one line: "the cube is depth-rejected by the previous frame's blur depth" and "the depth is 1.0 when the
        // cube draws" are the two explanations round 224 could not separate with a single sample.
        if (VulkanGlTexture.mirrorDumpConfigured() && this.host.frameTarget() != null
                && this.host.frameTarget().depthImage() != 0L
                && this.host.presentSerial() >= 100 && this.host.presentSerial() <= 102
                && (copyCall == 1 || copyCall == 7)) {
            int depthFormat = VulkanDepthFormat.chosen();
            int depthLayout = this.host.frameTarget().depthLayout();
            float[] box = readDepthRectangle(this.host.frameTarget().depthImage(), 0, 0, 256, 256, depthFormat,
                    depthLayout, depthLayout);
            if (box != null) {
                float min = Float.MAX_VALUE;
                int atOne = 0;
                for (float value : box) {
                    min = Math.min(min, value);
                    if (value >= 0.999F) {
                        atOne++;
                    }
                }
                System.out.println("[Facet] FACET_DEPTH_END present=" + this.host.presentSerial()
                        + " call=" + copyCall + " min=" + depth3(min)
                        + " atOne=" + atOne + "/" + box.length);
                // The colour box at the same two ends, so the cube's own contribution is a mask rather than an
                // inference: the box after the blurs (call 7) is the state the next frame's cube inherits, and the box
                // at call 1 of the next frame is the same box after that cube. Their difference *is* the cube's
                // coverage - and whether the region the probe showed unpainted is unpainted by the cube or painted by
                // something else is exactly what a two-end diff decides.
                for (int band : new int[] {0, this.host.targetHeight() - 256}) {
                    int[] colorBox = readImageRectangle(this.host.frameTarget().colorImage(), 0, band, 256, 256,
                            this.host.frameTarget().colorImageLayout());
                    if (colorBox == null) {
                        continue;
                    }
                    java.nio.ByteBuffer rgba = org.lwjgl.system.MemoryUtil.memAlloc(256 * 256 * 4);
                    try {
                        for (int index = 0; index < colorBox.length; index++) {
                            int value = colorBox[index];
                            rgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                            rgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                            rgba.put(index * 4 + 2, (byte) (value & 0xFF));
                            rgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                        }
                        VulkanGlTexture.dumpStageImage("boxend-" + band + "-p" + this.host.presentSerial() + "-c"
                                + copyCall, rgba, 256, 256);
                    } finally {
                        org.lwjgl.system.MemoryUtil.memFree(rgba);
                    }
                }
            }
        }
        // Read every time. The seven copies a present makes are separated by draws into the same corner - verifying a
        // cached read against a fresh one showed 65374 of 65536 pixels differing - so a cache keyed on the rectangle is
        // stale by construction and one keyed on the content marker never hits. The read is the copy's price.
        long readbackStartedNanos = System.nanoTime();
        // P21: the host route out of a borrowed source reads the flipped rows and reverses
        // them, exactly as the native route's blit conversion does - the mirror is a GL
        // texture and stays in GL order whichever route served the copy.
        boolean flippedSource = facet$borrowedFrameImage(image);
        int[] pixels = flippedSource
                ? readImageRectangle(image, x, PresentFlip.flipY(sourceImageHeight, y, height), width, height,
                        facet$readRestingLayout(image))
                : readImageRectangle(image, x, y, width, height, facet$readRestingLayout(image));
        if (pixels != null && flippedSource) {
            PresentFlip.reverseRows(pixels, width, height);
        }
        this.textureCopyReadbackNanos += System.nanoTime() - readbackStartedNanos;
        this.textureCopyReadbacks++;
        if (pixels == null) {
            return refuseTextureCopy("the rectangle read of the owned image failed");
        }
        // The GL rule the host path owes the game, and the reason the main menu was flat grey (round 223).
        // `glCopyTexSubImage2D` reads the *bound read framebuffer*. When that is the default framebuffer - GL name 0,
        // the window - there are no alpha bits, so every pixel it yields is opaque whatever the colour attachment
        // held; the hardware emulation of that is an alpha read of 1 (the same value ANGLE's Vulkan backend pins for
        // its window image, `kEmulatedAlphaValue`). A Vulkan image always has the channel, and this renderer's frame
        // image carries the alpha the game's own draws wrote: `GuiMainMenu.drawPanorama` blends with
        // `tryBlendFuncSeparate(SRC_ALPHA, ONE_MINUS_SRC_ALPHA, ONE, ZERO)`, whose *alpha* equation is dst = src, so
        // the panorama's quads left 0x80 and 0x00 in the very 256x256 the menu's blur reads back. Measured
        // (`r212-panhost-diagb`, present=2): the copy's first four pixels were 0x80313b58 0x80313a5a 0x8031395c
        // 0x8030395e and only 24899 of 65536 pixels were opaque, so the *opaque* background texture vanilla relies on
        // was 38% transparent. `rotateAndBlurSkybox` then draws its full-screen quads with `SRC_ALPHA` blending, and
        // `renderSkybox`'s final composite quad likewise: at 38% coverage the blurred panorama cannot cover the frame
        // image, so the presented menu kept its white background under `drawGradientRect`'s wash and only the sharp
        // bottom-left 256x256 (drawn directly, unblended by the copy) showed the panorama. The rule is applied only
        // where the GL source really is the default framebuffer: a copy out of an offscreen FBO keeps its alpha,
        // because that framebuffer has the channel the game asked for.
        if (windowAlphaSource(readFbo, image)) {
            int forced = 0;
            for (int index = 0; index < pixels.length; index++) {
                if ((pixels[index] >>> 24) != 0xFF) {
                    pixels[index] |= 0xFF000000;
                    forced++;
                }
            }
            this.textureCopyWindowAlphaForced += forced;
            this.textureCopyWindowAlphaCopies++;
        }
        // #1202: the host route is the other serving route the native-blit probe never reaches (it sits
        // inside the blitRefusal==null branch). When the blit refuses, every menu copy lands here, and the
        // probe printed nothing, leaving #1178's numeric alpha acceptance unmeasurable for three legs.
        // The pixels are already in hand, so the line costs no extra readback: same shape as the native
        // line, with route=host and the alpha the copy will actually serve (after the window-alpha rule).
        if (COPY_ORDER_PROBE && this.copyTrace.claim(this.host.presentSerial(), false)) {
            long sumR = 0L, sumG = 0L, sumB = 0L, sumA = 0L;
            int bright = 0;
            for (int pixel : pixels) {
                sumR += (pixel >> 16) & 0xFF;
                sumG += (pixel >> 8) & 0xFF;
                sumB += pixel & 0xFF;
                sumA += (pixel >>> 24) & 0xFF;
                if (((pixel >> 16) & 0xFF) + ((pixel >> 8) & 0xFF) + (pixel & 0xFF) > 690) bright++;
            }
            int n = Math.max(1, pixels.length);
            System.out.println("[Facet] FACET_COPY_ORDER present=" + this.host.presentSerial()
                    + " call=" + copyCall
                    + " route=host src=" + x + "," + y + " " + width + "x" + height
                    + " corner=" + String.format(java.util.Locale.ROOT,
                            "mean=%.1f rgb=%.1f,%.1f,%.1f alpha=%.1f bright=%.4f",
                            Float.valueOf((float) ((double) (sumR + sumG + sumB) / (double) (n * 3))),
                            Float.valueOf((float) ((double) sumR / (double) n)),
                            Float.valueOf((float) ((double) sumG / (double) n)),
                            Float.valueOf((float) ((double) sumB / (double) n)),
                            Float.valueOf((float) ((double) sumA / (double) n)),
                            Float.valueOf((float) bright / (float) n)));
        }
        VulkanTextureRegistry registry = this.host.registry();
        int[][] levels = new int[1][];
        levels[0] = pixels;
        if (this.textureCopySamples < 3
                || (this.textureCopyReadbacks % 40 == 0 && PeriodicLog.enabled())
                || (this.host.presentSerial() >= 50 && this.textureCopySamples < 43)) {
            // What the copy actually served, bounded to three lines plus one every fortieth readback: the mean and the
            // opaque fraction of the rectangle are what tell "the source image holds the accumulated panorama" from
            // "it holds a cleared surface", which the destination mirror's own census cannot (it reports the mirror's
            // state at creation, not per copy). The periodic line is the one that matters for a steady-state defect -
            // the first three samples of a run are the loading screen, and a leg that read only those described the
            // splash's rectangle as if it were the panorama's (round 213).
            this.textureCopySamples++;
            long red = 0L;
            long green = 0L;
            long blue = 0L;
            int opaque = 0;
            for (int pixel : pixels) {
                red += (pixel >> 16) & 0xFF;
                green += (pixel >> 8) & 0xFF;
                blue += pixel & 0xFF;
                if (((pixel >>> 24) & 0xFF) >= 0x80) {
                    opaque++;
                }
            }
            int count = Math.max(1, pixels.length);
            // Where in the rectangle the content is, not only whether there is any: the panorama's faces cover the
            // whole 256x256 viewport in vanilla, so a rectangle that is dark in one band and bright in another says
            // the draw landed somewhere else than the read, or that the image was cleared after the draw. Eight bands
            // of 32 rows each, in the read's own row order, so it compares with FACET_GROUP_VIEWPORT's clipped
            // rectangle (`clipped=0,824 256x256`) without a second run.
            StringBuilder bands = new StringBuilder();
            int bandRows = Math.max(1, height / 8);
            for (int band = 0; band < 8; band++) {
                long br = 0L, bg = 0L, bb = 0L;
                int n = 0;
                for (int row = band * bandRows; row < Math.min((band + 1) * bandRows, height); row++) {
                    for (int column = 0; column < width; column++) {
                        int index = row * width + column;
                        if (index >= pixels.length) {
                            break;
                        }
                        int pixel = pixels[index];
                        br += (pixel >> 16) & 0xFF;
                        bg += (pixel >> 8) & 0xFF;
                        bb += pixel & 0xFF;
                        n++;
                    }
                }
                if (n > 0) {
                    bands.append(band == 0 ? "" : " ").append(br / n).append("/").append(bg / n).append("/").append(bb / n);
                }
            }
            System.out.println("[Facet] FACET_TEX_COPY_SERVED dest=" + destName + " level=" + level
                    + " destOffset=" + xoffset + "," + yoffset + " source=" + x + "," + y + " " + width + "x" + height
                    + " readFbo=" + readFbo + " mean=" + (red / count) + "," + (green / count) + "," + (blue / count)
                    + " opaque=" + opaque + "/" + pixels.length + " served=" + (this.textureCopiesServed + 1)
                    + " bands=" + bands
                    // The frame and the image this copy read, so it can be put against FACET_DRAW_SITE in the same
                    // frame: the faces draw (DRAW_SITE #1, target=1941007851) and this line reads white, and neither
                    // carried a frame or a handle before, which left ordering unanswerable.
                    + " frame=" + this.host.frameId() + " present=" + this.host.presentSerial()
                    + " readImage=0x" + Long.toHexString(image)
                    // The completion fact: whether the image the copy reads is the one the last recorded group went
                    // into, and whether any submission has been confirmed complete since that group was recorded. If
                    // the handles and the frame match and no completion has happened since, the copy is reading an
                    // image whose producing pass is still in flight - a commit-contract question, not a clear one.
                    + " lastDrawnImage=0x" + Long.toHexString(this.host.lastDrawnImage())
                    + " lastDrawnFrame=" + this.host.lastDrawnFrame()
                    + " drawnThisFrame=" + (this.host.lastDrawnFrame() == this.host.frameId())
                    + " lastDrawnEpoch=" + this.host.lastDrawnEpoch()
                    + " completedEpochNow=" + VulkanContext.completedEpoch()
                    + " completionsSinceDraw=" + (VulkanContext.completedEpoch() - this.host.lastDrawnEpoch())
                    + " passAttached=0x" + Long.toHexString(this.host.passAttachedColorImage())
                    + " passSubmissions=" + this.host.passSubmissions()
                    + " windowsThisFrame=" + this.host.immediateWindowsThisFrame()
                    // A mean cannot tell "all white" from "a few white pixels": the first four pixels and the count of
                    // non-white ones say which, and that separates "the pass never reached this image" from "the
                    // readback is reading a different target".
                    + " firstPixels=" + firstPixels(pixels)
                    + " nonWhite=" + countNonWhite(pixels)
                    // Why the rectangle is a frame old: whether anything was pending when the copy ran, how many
                    // groups and how many batches were in the open one, and whether a window was mid-flight (the
                    // flush returns immediately in that case, line 6730 of the backend, so a copy inside an open
                    // window would read the image as it stands and never see the draws it is a copy of).
                    + " pendingWork=" + this.host.hasPendingImmediateWork()
                    + " groups=" + this.host.immediateGroupCount()
                    + " openBatches=" + this.host.currentGroupBatches()
                    + " windowBusy=" + this.host.immediateWindowBusy()
                    + " windowsThisFrame=" + this.host.immediateWindowsThisFrame()
                    + " windowAlphaForced=" + this.textureCopyWindowAlphaForced
                    + " windowAlphaCopies=" + this.textureCopyWindowAlphaCopies
                    + " windowAlphaBlitsDeclined=" + this.textureCopyWindowAlphaBlitsDeclined);
        }
        boolean applied = registry.announceFullPixels(destName, levels, width, height, xoffset, yoffset);
        if (!applied) {
            return refuseTextureCopy("the destination mirror refused the pixels: "
                    + registry.lastFailure());
        }
        // The frame image itself, once per run, when the mirror dump is on: the copy's pixels say what the rectangle
        // held, and this says what the *whole* image the present reads held at the same instant. The question it exists
        // for is "is the picture that reaches the window the game's own frame": the menu's background is the game's
        // framebuffer composited by `GuiMainMenu.renderSkybox`, and a frame image that already carries the panorama in
        // its bottom-left 256x256 while the rest is the cleared white is a different fault from one that carries the
        // composite everywhere. Bounded to one dump (the third readback, the first menu frame) because it is a
        // full-screen readback plus a PNG.
        if (VulkanGlTexture.mirrorDumpConfigured() && this.textureCopyReadbacks == 3 && this.host.frameTarget() != null) {
            int stageWidth = this.host.targetWidth();
            int stageHeight = this.host.targetHeight();
            int[] stage = readImageRectangle(this.host.frameTarget().colorImage(), 0, 0, stageWidth, stageHeight,
                    this.host.frameTarget().colorImageLayout());
            if (stage != null) {
                java.nio.ByteBuffer rgba = org.lwjgl.system.MemoryUtil.memAlloc(stageWidth * stageHeight * 4);
                try {
                    for (int index = 0; index < stage.length; index++) {
                        int value = stage[index];
                        rgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                        rgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                        rgba.put(index * 4 + 2, (byte) (value & 0xFF));
                        rgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                    }
                    VulkanGlTexture.dumpStageImage("frame-image", rgba, stageWidth, stageHeight);
                    System.out.println("[Facet] FACET_STAGE_DUMP stage=frame-image size=" + stageWidth + "x"
                            + stageHeight + " frame=" + this.host.frameId() + " present=" + this.host.presentSerial()
                            + " nonWhite=" + countNonWhite(stage));
                } finally {
                    org.lwjgl.system.MemoryUtil.memFree(rgba);
                }
            }
        }
        // The depth the cube's faces were tested against, in the same bounded slot as the colour dump. A colour read
        // cannot answer this: the box is 89% non-white whether it holds a fresh face or the previous frame's menu.
        if (VulkanGlTexture.mirrorDumpConfigured() && this.textureCopyReadbacks == 3 && this.host.frameTarget() != null
                && this.host.frameTarget().depthImage() != 0L) {
            int depthFormat = VulkanDepthFormat.chosen();
            int depthLayout = this.host.frameTarget().depthLayout();
            float[] box = readDepthRectangle(this.host.frameTarget().depthImage(), 0, 0, 256, 256, depthFormat,
                    depthLayout, depthLayout);
            if (box != null) {
                float min = Float.MAX_VALUE;
                float max = -Float.MAX_VALUE;
                double sum = 0.0D;
                int atOne = 0;
                int below = 0;
                for (float value : box) {
                    min = Math.min(min, value);
                    max = Math.max(max, value);
                    sum += value;
                    if (value >= 0.999F) {
                        atOne++;
                    } else {
                        below++;
                    }
                }
                // The four numbers that decide the argument, plus the read's own extent so a partial read cannot be
                // mistaken for a cleared one: min says whether *anything* wrote a nearer depth into the box, atOne
                // says how much of it is the cleared value, and the two sample rows are the blur's own quad depth
                // (GuiMainMenu.rotateAndBlurSkybox draws at zLevel with depthMask on, which NDC z=0.5 puts at 0.75).
                System.out.println("[Facet] FACET_DEPTH_STAGE box=0,0 256x256 frame=" + this.host.frameId()
                        + " present=" + this.host.presentSerial() + " depthFormat=0x" + Integer.toHexString(depthFormat)
                        + " min=" + depth3(min) + " max=" + depth3(max) + " mean=" + depth3((float) (sum / box.length))
                        + " atOne=" + atOne + "/" + box.length + " belowOne=" + below
                        + " row0=" + depth3(box[0]) + " row128=" + depth3(box[128 * 256])
                        + " clearDepth=" + depth3((float) FramebufferClearState.current().depth()));
            }
        }
        // The cube's own contribution to the panorama's box, measured inside one run instead of argued from bounds: the
        // box at the LAST copy of one frame (all seven blur iterations have run) and at the FIRST copy of the next
        // frame, which is the only moment between the cube's window having been submitted and the next blur. The two
        // reads bracket exactly the cube's draws, so a diff says how much of the box the 384 quads repaint - and a
        // face's NDC bounds cannot say that, because a cube face is large and mostly outside the frustum, so
        // "off-centre bounds" is its normal shape rather than a coverage hole.
        if (VulkanGlTexture.mirrorDumpConfigured() && this.host.frameTarget() != null && pixels != null
                && (this.host.presentSerial() == 100 || this.host.presentSerial() == 101)
                && (this.copiesThisPresent == 1 || this.copiesThisPresent == 7)) {
            int probeWidth = Math.min(256, this.host.targetWidth());
            int probeHeight = Math.min(256, this.host.targetHeight());
            int[] probe = readImageRectangle(this.host.frameTarget().colorImage(), 0, 0, probeWidth, probeHeight,
                            this.host.frameTarget().colorImageLayout());
            if (probe != null) {
                java.nio.ByteBuffer rgba = org.lwjgl.system.MemoryUtil.memAlloc(probeWidth * probeHeight * 4);
                try {
                    for (int index = 0; index < probe.length; index++) {
                        int value = probe[index];
                        rgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                        rgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                        rgba.put(index * 4 + 2, (byte) (value & 0xFF));
                        rgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                    }
                    VulkanGlTexture.dumpStageImage("box-p" + this.host.presentSerial() + "-c" + this.copiesThisPresent,
                            rgba, probeWidth, probeHeight);
                    System.out.println("[Facet] FACET_BOX_PROBE present=" + this.host.presentSerial()
                            + " copy=" + this.copiesThisPresent + " nonWhite=" + countNonWhite(probe)
                            + "/" + probe.length);
                } finally {
                    org.lwjgl.system.MemoryUtil.memFree(rgba);
                }
            }
        }
        // What the copy just put into the mirror, as an image, when the bounded mirror dump is enabled: the mirror's own
        // dump sites sit on the announce/upload paths and never see a copy-filled mirror (measured: 411 PNGs in one
        // leg, none of them the panorama's gl-21), so the one rectangle that matters could not be looked at.
        // Unit: the copy's own RGBA8 pixels (ARGB ints unpacked as r=(p>>16)&0xFF, g=(p>>8)&0xFF, b=p&0xFF,
        // a=(p>>>24)&0xFF - the packing readImageRectangle uses, so this is the inverse of that read). Limit: the
        // helper's own MIRROR_DUMP_MAX_PIXELS and one file per call, named mirror-gl<dest>-<w>x<h>-n<k>.png; the
        // pixels are the *source* rectangle, which for the panorama is the whole 256x256 level 0. Off by default.
        if (VulkanGlTexture.mirrorDumpConfigured()) {
            java.nio.ByteBuffer rgba = org.lwjgl.system.MemoryUtil.memAlloc(width * height * 4);
            try {
                int count = Math.min(pixels.length, width * height);
                for (int pixel = 0; pixel < count; pixel++) {
                    int value = pixels[pixel];
                    rgba.put(pixel * 4, (byte) ((value >> 16) & 0xFF));
                    rgba.put(pixel * 4 + 1, (byte) ((value >> 8) & 0xFF));
                    rgba.put(pixel * 4 + 2, (byte) (value & 0xFF));
                    rgba.put(pixel * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                }
                VulkanGlTexture.dumpMirrorPixels(destName, rgba, width, height);
            } finally {
                org.lwjgl.system.MemoryUtil.memFree(rgba);
            }
        }
        putCopyCache(copyCacheIndex, destName, level, xoffset, yoffset, x, y, width, height, image, copyMarker);
        this.textureCopiesServed++;
        this.textureCopiesServedLastPresent++;
        return "served";
    }

    /**
     * Writes a depth image to a PNG, grayscale from 0 (near) to 255 (far), for the shadow work's evidence. Diagnostic
     * only, and it waits for the device first because the read is from the host.
     */
    public boolean facet$dumpDepthPng(long depthImage, int width, int height, int depthFormat,
            java.nio.file.Path path) {
        if (depthImage == 0L || width <= 0 || height <= 0 || path == null) {
            return false;
        }
        this.host.waitForIdle();
        float[] depth = readDepthRectangle(depthImage, 0, 0, width, height, depthFormat);
        if (depth == null || depth.length < width * height) {
            return false;
        }
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                float value = depth[y * width + x];
                int level = (int) (Math.min(1.0f, Math.max(0.0f, value)) * 255.0f + 0.5f);
                image.setRGB(x, y, (level << 16) | (level << 8) | level);
            }
        }
        try {
            java.nio.file.Files.createDirectories(path.toAbsolutePath().getParent());
            return javax.imageio.ImageIO.write(image, "png", path.toFile());
        } catch (java.io.IOException | RuntimeException error) {
            return false;
        }
    }

    /**
     * {@return the extent of the actual owned read image packed into one long
     * (width in the high half, height in the low half), or a negative value when
     * the handle is unknown}; unknown handles cannot safely be copied. Every arm
     * resolves through scalar getters and packs, so a resolution allocates
     * nothing (#1822): the three callers only ever read the two components
     * synchronously into locals and retain nothing. A packed extent's
     * components are always positive - each arm refuses a non-positive
     * component before packing, and a live pair's extent is positive by
     * construction ({@code Pair.ensure} refuses a non-positive size) - so the
     * negative sentinel is exactly the allocating form's null.
     */
    private long ownedImageExtentPacked(long image) {
        if (image == 0L) return -1L;
        FrameImageTarget frame = this.host.frameTarget();
        if (frame != null && frame.colorImage() == image) {
            int width = this.host.targetWidth(), height = this.host.targetHeight();
            return width > 0 && height > 0 ? facet$packOwnedExtent(width, height) : -1L;
        }
        if (frame != null && frame.facet$lastPresentedColorImage() == image) {
            // The last presented frame's image (a released borrow, between frames) has the
            // frame target's extent even though the accessor no longer names it.
            int width = this.host.targetWidth(), height = this.host.targetHeight();
            return width > 0 && height > 0 ? facet$packOwnedExtent(width, height) : -1L;
        }
        GllessFrameTarget target = this.host.offTargetTarget();
        if (target == null) return -1L;
        if (target.offTargetColorImage() == image) {
            // The allocating offTargetExtent form's int[2] was only ever read
            // synchronously into this return value, so the scalar getters serve
            // the seat instead (#1822): a width of 0 is exactly that form's null.
            int offWidth = target.offTargetWidth();
            return offWidth == 0 ? -1L : facet$packOwnedExtent(offWidth, target.offTargetHeight());
        }
        long identity = target.chainPairIdentityForImage(image);
        if (identity == Long.MIN_VALUE) return -1L;
        // The allocating chainPairExtent form's long[2] was only ever read
        // synchronously into this return value, so the scalar getters serve
        // the seat instead (#1822): a live pair's width is always positive,
        // so a width of 0 is exactly the allocating form's null.
        int pairWidth = target.chainPairWidth(identity);
        return pairWidth == 0 ? -1L : facet$packOwnedExtent(pairWidth, target.chainPairHeight(identity));
    }

    /** Packs a positive extent into one long: width in the high half, height in the low half. */
    static long facet$packOwnedExtent(int width, int height) {
        return ((long) width << 32) | (height & 0xFFFF_FFFFL);
    }

    /** The width component of a packed extent from {@link #facet$packOwnedExtent}. */
    static int facet$ownedExtentWidth(long packed) {
        return (int) (packed >> 32);
    }

    /** The height component of a packed extent from {@link #facet$packOwnedExtent}. */
    static int facet$ownedExtentHeight(long packed) {
        return (int) packed;
    }

    /**
     * Whether {@code image} is the frame target's colour image while a present borrow is
     * live (P21): that image's rows are display order (row 0 = top), not the GL order every
     * owned image keeps, so reads and copies out of it convert their Y and row order.
     */
    private boolean facet$borrowedFrameImage(long image) {
        if (!(this.host.frameTarget() instanceof GllessFrameTarget target)) {
            return false;
        }
        // Row order describes image content only. It does not grant read access
        // after present. The getTexImage selector rejects released borrows.
        return (target.hasLivePresentBorrow() && image == target.colorImage())
                || (target.facet$lastPresentedWasBorrowed() && image == target.facet$lastPresentedColorImage());
    }

    /**
     * Whether the most recent {@link #ownedReadImage} resolution was a read of GL name 0 - the
     * window - whatever image the routing resolved it to (#1178 seat A1). Set by the wrapper on
     * every resolution, so it always describes the image the caller is holding.
     */
    private boolean lastReadResolvedFromNameZero;

    private long ownedReadImage(int readFbo) {
        long image = resolveOwnedReadImage(readFbo);
        this.lastReadResolvedFromNameZero = readFbo == 0 && image != 0L;
        return image;
    }

    private long resolveOwnedReadImage(int readFbo) {
        GllessFrameTarget glless = this.host.offTargetTarget();
        if (readFbo != 0) {
            // The name-to-identity map covers every framebuffer the mixin saw at bind time, including the main one -
            // whose creation never routed a glFramebufferTexture2D through the stub, which the texture chain below
            // cannot see (measured: readFbo=1 refused). Raw-GL framebuffers have no object identity, so they fall back
            // to resolving the colour texture their attach call did record, then the identity it was reported under.
            // The pair the draws went into is the identity's own chain pair - not "the" shared one, which is what the
            // single-pair design got wrong.
            long identity = this.host.identityForFramebufferName(readFbo);
            if (identity == Long.MIN_VALUE) {
                int colorTexture = FramebufferAttachmentTable.current().colorTexture(readFbo);
                identity = colorTexture == 0 ? Long.MIN_VALUE
                        : this.host.identityForColorTexture(colorTexture);
            }
            if (glless == null || identity == Long.MIN_VALUE) {
                return 0L;
            }
            // The routing rule the draws followed, read back: the window and the main framebuffer's picture live in
            // the frame image; every other non-main identity's draws went into that identity's own chain pair.
            if (identity == 0L || identity == this.host.mainTargetIdentity()) {
                return this.host.frameTarget() == null ? 0L : this.host.frameTarget().colorImage();
            }
            long pairImage = glless.chainPairColorImage(identity);
            if (pairImage != 0L && !glless.chainPairAcquired(identity)) {
                // A pair that registration alone ensured (item 333: raw binds/attaches create the pair and its
                // shared-depth borrow ahead of any window) has never been drawn into, so its colour image is
                // still UNDEFINED - serving a copy from it reads undefined content and the serve's own draws
                // trip VUID-vkCmdDraw-None-09600 (measured on leg 16: Iris's center-depth and composite reads
                // resolved to pairs no window ever acquired). Until a window acquires the pair, the honest
                // answer is the one the unregistered case already gave: not an image this renderer owns.
                if (this.virginPairReadLogs < 2) {
                    this.virginPairReadLogs++;
                    System.out.println("[Facet] FACET_READ_VIRGIN_PAIR readFbo=" + readFbo
                            + " identity=0x" + Long.toHexString(identity)
                            + " (the pair exists but no window has acquired it; its content is undefined)");
                }
                return 0L;
            }
            return pairImage;
        }
        // The routing decision, printed bounded: which facts the read resolved from and which image it chose. The
        // panorama copy reads GL name 0 while the cube faces were offered for a non-zero identity, and uniform white
        // is what a read of the wrong image looks like, so the inputs have to be in the log rather than inferred.
        if (this.readResolveLogs < READ_RESOLVE_LOG_LIMIT) {
            this.readResolveLogs++;
            System.out.println("[Facet] FACET_READ_RESOLVE readFbo=" + readFbo
                    + " mainIdentity=" + this.host.mainTargetIdentity()
                    + " mainColorName=" + this.host.framebufferColorTextureName(this.host.mainTargetIdentity())
                    + " currentTarget=" + this.host.currentRenderTarget()
                    + " currentIsMain=" + this.host.currentRenderTargetIsMain()
                    + " frameImage=" + (this.host.frameTarget() == null ? 0L : this.host.frameTarget().colorImage())
                    + " defaultPair=" + (glless == null ? 0L : glless.offTargetColorImage())
                    + " chainPair=" + (glless == null ? 0L
                            : glless.chainPairColorImage(this.host.currentRenderTarget())));
        }
        // The read framebuffer's GL name against the main framebuffer's own recorded GL name - not against the object
        // identity, which is a different number space and made this branch unreachable. Measured: Minecraft's main
        // framebuffer is the default one in this configuration (its bind reports GL name 0), its draws are routed to the
        // frame image, and the panorama copy reads from GL name 0 - so resolving name 0 to the default pair read an image
        // the cube faces never wrote and returned uniform white (`FACET_TEX_COPY_SERVED … mean=255,255,255`).
        if (this.host.frameTarget() != null && this.host.mainTargetIdentity() != Long.MIN_VALUE
                && this.host.framebufferColorTextureName(this.host.mainTargetIdentity()) == readFbo) {
            return this.host.frameTarget().colorImage();
        }
        // The name comparison above can only fire when the game's main framebuffer is the one whose colour texture the
        // bind census recorded, and the copy's read name is an FBO name while that census carries a texture name. The
        // routing is the fact that does not depend on either: when the main framebuffer is what is bound, its draws went
        // to the frame image, so a read from GL name 0 is a read of the frame image.
        if (readFbo == 0 && this.host.currentRenderTargetIsMain() && this.host.frameTarget() != null) {
            return this.host.frameTarget().colorImage();
        }
        if (readFbo == 0 && "frame-image".equals(GllessFrameTarget.routeLabelForBinding(
                this.host.currentRenderTarget(), this.host.currentRenderTargetIsMain())) && this.host.frameTarget() != null) {
            // The window's own image, which is where a name-0 bind's draws went (identity 0 is the window in every
            // phase). The routing rule is asked rather than the name compared, so the read and the draws answer the
            // same question: the menu's skybox draws its faces with name 0 bound and copies from name 0, and reading a
            // different image than the faces were drawn into is what made the presented menu flat and washed out.
            return this.host.frameTarget().colorImage();
        }
        if (readFbo == 0 && glless != null) {
            // GL name 0 with a target bound that is not the main framebuffer: the name is not the fact that decides
            // where the draws went - the routing is. The game's own framebuffer carries a non-zero identity and a GL
            // name the stub records as 0, and the panorama's cube faces are offered for exactly that identity, so a
            // read that resolved "name 0 and not main" to the default pair read an image the faces never wrote and
            // returned uniform white. routeLabelForBinding is the one place the routing rule lives (main -> frame
            // image, identity 0 -> default pair, every other non-main identity -> chain pair), so the read follows
            // the same rule the draws did.
            String route = GllessFrameTarget.routeLabelForBinding(this.host.currentRenderTarget(), this.host.currentRenderTargetIsMain());
            if ("chain-pair".equals(route)) {
                glless.ensureChainPair(this.host.currentRenderTarget(), this.host.targetWidth(), this.host.targetHeight());
                return glless.chainPairColorImage(this.host.currentRenderTarget());
            }
            if ("default-pair".equals(route)) {
                // The symmetric half of the rule above, and its absence is what the panorama measured. The binding is
                // the default framebuffer (identity 0), whose draws the pass below sends to the default pair - so a
                // read of GL name 0 is a read of the default pair, and the label the binding already carries says so.
                // Without this branch the resolution fell through to the accept-time identity, which is a different
                // fact: `lastDrawnOffTargetIdentity` records which target a batch was *accepted* for (`:5744`), while
                // `passAttachedColorImage` records which image the pass *attached* (`:7539`/`:7563`). Vanilla's panorama
                // is the case that separates them - `GuiMainMenu.renderSkybox` unbinds the main framebuffer, draws the
                // cube faces into it at a 256x256 viewport, and `rotateAndBlurSkybox` then copies 256x256 of it back
                // into the panorama texture (`GuiMainMenu.java:483`) - and it measured `readFbo=0` with
                // `passAttached=defaultPair` while `readImage` came back as the chain pair:
                // `FACET_TEX_COPY_SERVED dest=21 256x256 readFbo=0 mean=255,255,255 opaque=65536/65536 nonWhite=0`.
                // The gate is therefore the binding's own route, and the last-drawn identity is left as the last
                // resort below rather than the second guess.
                this.readResolvedFromLastDrawnTarget++;
                glless.ensureOffTarget(this.host.targetWidth(), this.host.targetHeight());
                return glless.offTargetColorImage();
            }
            if (this.host.lastDrawnOffTargetIdentity() != 0L
                    && this.host.lastDrawnOffTargetPresent() == this.host.presentSerial()) {
                // The copy reads name 0 and the default pair is bound, but this frame's non-main content was drawn
                // into this identity's pair: that image is what the copy is of. Measured on the menu, where the
                // panorama's faces go to the chain pair and the read otherwise found uniform white.
                this.readResolvedFromLastDrawnTarget++;
                glless.ensureOffTarget(this.host.targetWidth(), this.host.targetHeight());
                // The identity decides which pair, exactly as it does for the draws: routeLabelForBinding sends
                // identity 0 to the default pair and every other non-main identity to the chain pair. Returning the
                // chain pair unconditionally read an image the last-drawn identity never wrote - measured on the
                // menu, where the panorama's faces go to the default pair and this returned the chain pair's
                // uniform white (`FACET_TEX_COPY_SERVED … mean=255,255,255`, firstPixels all 0xffffffff).
                if ("chain-pair".equals(GllessFrameTarget.routeLabelForBinding(this.host.lastDrawnOffTargetIdentity(),
                        false))) {
                    glless.ensureChainPair(this.host.lastDrawnOffTargetIdentity(),
                            this.host.targetWidth(), this.host.targetHeight());
                    return glless.chainPairColorImage(this.host.lastDrawnOffTargetIdentity());
                }
                return glless.offTargetColorImage();
            }
            glless.ensureOffTarget(this.host.targetWidth(), this.host.targetHeight());
            return glless.offTargetColorImage();
        }
        return 0L;
    }

    /**
     * A {@code glReadPixels}: reads the bound read framebuffer's image rectangle into the caller's buffer.
     * <p>
     * The contract is GL's synchronous one: the reads see every draw the game has issued so far, which the deferred
     * submission model makes an explicit ordering point - pending groups flush, the frame's recordings submit, and the
     * device is waited before the rectangle is read (the wait itself now does that submission, frame
     * submits being batched unconditionally since item 396). Only {@code GL_RGBA}/{@code GL_BGRA} + {@code GL_UNSIGNED_BYTE} into a client
     * address are served; everything else is a refusal a mod sees as untouched buffer, the same answer a noop gives
     * but named in the log instead of silent.
     *
     * @param readFbo the GL name bound to {@code GL_READ_FRAMEBUFFER} (0 = the window)
     * @param address the caller's destination address (a raw PBO offset is never dereferenced;
     *                a bound pack buffer reaches this seat already resolved by the capture
     *                layer, through the capacity form below)
     * @return whether the pixels were written
     */
    public boolean facet$readPixels(int readFbo, int x, int y, int width, int height,
            int format, int type, long address) {
        return facet$readPixels(readFbo, x, y, width, height, format, type, address, Long.MAX_VALUE);
    }

    /**
     * As {@link #facet$readPixels(int, int, int, int, int, int, int, long)}, writing at most
     * {@code capacity} bytes: the destination may be a pixel pack buffer's storage, whose end
     * is known, rather than a client pointer. Every form this seat serves writes four bytes per
     * pixel, so a rectangle that does not fit the capacity is a refusal before any byte moves -
     * the same bound {@code facet$getTexImage}'s capacity form carries.
     */
    public boolean facet$readPixels(int readFbo, int x, int y, int width, int height,
            int format, int type, long address, long capacity) {
        if (address == 0L || width <= 0 || height <= 0) {
            return false;
        }
        if (!readPixelsFitsCapacity(width, height, capacity)) {
            return false;
        }
        // GL_UNSIGNED_BYTE (0x1401) is the only type the callers a readback can serve need; GL_RGBA (0x1908) and
        // GL_BGRA (0x80E1) are the two orders ScreenShotHelper and screenshot mods use.
        // GL_UNSIGNED_BYTE (0x1401) serves screenshot mods and GL_UNSIGNED_INT_8_8_8_8_REV (0x8367) is what
        // ScreenShotHelper itself asks for, with GL_BGRA: that pair is one little-endian 32-bit word per pixel in
        // BGRA byte order, which is exactly the ARGB int this path already holds, so the game's own F2 is one
        // memPutInt away from the same pixels. Measured: with 0x1401 only, leg shot-test's gameScreenshotMean was
        // 0.00 - the game read black while the renderer's own dumps of the same frame were correct.
        boolean packedInts = type == 0x8367;
        if (!(packedInts ? format == 0x80E1 : (type == 0x1401 && (format == 0x1908 || format == 0x80E1)))) {
            return false;
        }
        long image = ownedReadImage(readFbo);
        if (image == 0L && readFbo == 0 && this.host.frameTarget() != null) {
            // A read of the window that the routing rule could not place still has one image it can only mean: the
            // delivered frame. Screenshots are exactly this - the game binds its main framebuffer, asks for the whole
            // window and encodes what comes back - and a refusal here is a black picture, which is what a player
            // reported. Panning copies resolve through the rule above and never reach this, and a read that does not
            // fit the frame target is not a window read at all, so it keeps its refusal.
            if (rectangleFits(x, y, width, height, this.host.targetWidth(), this.host.targetHeight())) {
                image = this.host.frameTarget().colorImage();
                this.readPixelsWindowFallbacks++;
                if (this.readPixelsWindowFallbacks <= 4) {
                    System.out.println("[Facet] FACET_READ_PIXELS_WINDOW readFbo=" + readFbo + " rect="
                            + x + "," + y + " " + width + "x" + height + " served from the frame image");
                }
            }
        }
        if (image == 0L) {
            if (this.readPixelsRefusals < 8) {
                this.readPixelsRefusals++;
                System.out.println("[Facet] FACET_READ_PIXELS refused: no image for readFbo=" + readFbo
                        + " rect=" + x + "," + y + " " + width + "x" + height);
            }
            return false;
        }
        long extent = ownedImageExtentPacked(image);
        if (extent < 0L || !rectangleFits(x, y, width, height,
                facet$ownedExtentWidth(extent), facet$ownedExtentHeight(extent))) {
            return false;
        }
        // The draws the read must see, then the submission the wait must cover. Both were already the copy path's
        // contract; with batched frame submits the wait's own submitOpenFrameBuffer is what sends them to the queue.
        if (this.host.hasPendingImmediateWork()) {
            this.host.flushPendingBeforeGlDraw();
        }
        if (!this.host.waitForIdle()) {
            return false;
        }
        // P21: a read of the borrowed present image reads display-order rows: the GL
        // rectangle's rows sit at the flipped offset in the image, and the rows come out
        // top-first, so they are reversed back to the GL contract (row 0 = bottom) the
        // caller is owed. An owned image is in GL order already and reads straight through.
        boolean borrowedRead = facet$borrowedFrameImage(image);
        int[] pixels = borrowedRead
                ? readImageRectangle(image, x, PresentFlip.flipY(facet$ownedExtentHeight(extent), y, height), width, height,
                        facet$readRestingLayout(image))
                : readImageRectangle(image, x, y, width, height, facet$readRestingLayout(image));
        if (pixels == null) {
            return false;
        }
        if (borrowedRead) {
            PresentFlip.reverseRows(pixels, width, height);
        }
        // ARGB ints -> RGBA or BGRA bytes, in image row order - row 0 is the picture's bottom, which is also the row
        // order GL's readback contract returns.
        boolean bgra = format == 0x80E1;
        long dst = address;
        if (packedInts) {
            int packed = Math.min(pixels.length, width * height);
            for (int i = 0; i < packed; i++) {
                org.lwjgl.system.MemoryUtil.memPutInt(dst + (long) i * 4L, pixels[i]);
            }
            this.readPixelsServed++;
            return true;
        }
        int count = Math.min(pixels.length, width * height);
        for (int i = 0; i < count; i++) {
            int p = pixels[i];
            if (bgra) {
                org.lwjgl.system.MemoryUtil.memPutByte(dst, (byte) p);
                org.lwjgl.system.MemoryUtil.memPutByte(dst + 1, (byte) (p >>> 8));
                org.lwjgl.system.MemoryUtil.memPutByte(dst + 2, (byte) (p >>> 16));
            } else {
                org.lwjgl.system.MemoryUtil.memPutByte(dst, (byte) (p >>> 16));
                org.lwjgl.system.MemoryUtil.memPutByte(dst + 1, (byte) (p >>> 8));
                org.lwjgl.system.MemoryUtil.memPutByte(dst + 2, (byte) p);
            }
            org.lwjgl.system.MemoryUtil.memPutByte(dst + 3, (byte) (p >>> 24));
            dst += 4L;
        }
        this.readPixelsServed++;
        return true;
    }

    /**
     * Serves {@code glGetTexImage(GL_TEXTURE_2D, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, IntBuffer)} for a colour
     * texture name, which is the call the game's own screenshot makes.
     * <p>
     * Measured: ScreenShotHelper takes the {@code glGetTexImage} branch whenever framebuffers are enabled, so in a
     * GL-less run a screenshot never reaches {@code glReadPixels} at all - leg shot-test4 recorded only the fixture's
     * own 8x8 centre sample. The name the game binds is the framebuffer's colour attachment, whose draws went to the
     * routed pair, so the read follows the same routing rule the draws did.
     */
    public boolean facet$getTexImage(int textureName, int level, int format, int type, long address) {
        return facet$getTexImage(textureName, level, format, type, address, Long.MAX_VALUE);
    }

    /**
     * As above, writing at most {@code capacity} bytes: the destination may be a pixel pack buffer's storage, whose
     * end is known, rather than a client pointer.
     * <p>
     * Packs any RGBA/BGRA x {@code UNSIGNED_BYTE}/{@code 8_8_8_8}/{@code 8_8_8_8_REV} request, at the texture's own
     * level-0 extent when the stub recorded one: Xaero's World Map renders each zoomed-out map tile into a texture
     * through a framebuffer and reads it back with {@code GL_BGRA}/{@code GL_UNSIGNED_INT_8_8_8_8} into a pack buffer,
     * then keeps those bytes as the tile's data - and this path answered only {@code 8_8_8_8_REV} at the screen's
     * extent, so the tile data stayed zero and the minimap drew black.
     * <p>
     * One name resolves even when the reverse record cannot place it: the main framebuffer's own colour
     * texture, which the main identity's attachment record names. That read is the game's screenshot, and
     * it can only mean the delivered frame, so the frame image answers it (the {@code FACET_GET_TEX_IMAGE_WINDOW}
     * line) - the same serve-instead-of-refusing rule {@code facet$readPixels} carries for window reads.
     */
    public boolean facet$getTexImage(int textureName, int level, int format, int type, long address, long capacity) {
        boolean bgra = format == 0x80E1;
        boolean packedForward = type == 0x8035; // GL_UNSIGNED_INT_8_8_8_8: the first component in the high byte
        if (level != 0 || address == 0L || textureName <= 0 || (!bgra && format != 0x1908)
                || (type != 0x8367 && type != 0x8035 && type != 0x1401)) {
            noteGetTexImageRefusal("request-shape", textureName, level, format, type);
            return false;
        }
        long identity = this.host.identityForColorTexture(textureName);
        if (identity == Long.MIN_VALUE) {
            // The delivered-frame fallback, the getTexImage half of the rule facet$readPixels already
            // carries: a read of the game's own framebuffer colour texture can only mean the delivered
            // frame, so when the reverse record cannot place the name but the main identity's own
            // attachment record names this texture, the read resolves to the main identity and the
            // frame image answers below - instead of the refusal that left ScreenShotHelper's buffer
            // zeroed, which is the black F2 screenshot a player reported. The 0.3 line served this
            // read (4915cabe7) and gave readPixels the same serve-instead-of-refusing rule
            // (e523f4df4); the rewrite kept the serve and the readPixels half, and this route - the
            // only one the game's screenshot takes - refused outright. A name the main record does
            // not name keeps its refusal: it is some other texture, and the frame is not its picture.
            long mainIdentity = this.host.mainTargetIdentity();
            if (mainIdentity != Long.MIN_VALUE
                    && textureName == this.host.framebufferColorTextureName(mainIdentity)) {
                identity = mainIdentity;
                this.getTexImageWindowFallbacks++;
                if (this.getTexImageWindowFallbacks <= 4) {
                    System.out.println("[Facet] FACET_GET_TEX_IMAGE_WINDOW texture=" + textureName
                            + " served from the frame image");
                }
            }
        }
        if (identity == Long.MIN_VALUE) {
            // The captured-upload serve: a plain sampled texture (never a framebuffer colour
            // attachment) has no identity to resolve, but its content arrived from the guest's
            // own uploads, which the capture store filed. VoxelMap's colour table is built
            // from exactly this read - it binds the terrain atlas and calls glGetTexImage to
            // sample a colour per block - and the no-identity refusal left its buffer zeroed,
            // so every block colour collapsed to the failed-load sentinel and its minimap
            // drew black while the world itself rendered (q-facet-v040-1378). Serve the filed
            // capture, assembled the way the copy-image path assembles a level: the base
            // record with its not-yet-consumed backlog patches laid over it in write order.
            // A name with no filed game pixels keeps the refusal: there is nothing truthful
            // to answer with.
            int captureServe = serveGetTexImageFromCapture(textureName, level, format, type,
                    address, capacity, bgra, packedForward);
            if (captureServe != 0) {
                return captureServe > 0;
            }
            // The mirror serve: a texture whose uploads the capture store never filed - the
            // terrain atlas above all, whose sprite patches arrive by announcement and are
            // capture-skipped by design - still holds its picture in the registry's mirror
            // image, and that image can be read back like any other this service reads. This
            // is the read the atlas's own establishment readback performs; here it answers
            // the guest instead of a diagnostic.
            int mirrorServe = serveGetTexImageFromMirror(textureName, level, format, type,
                    address, capacity, bgra, packedForward);
            if (mirrorServe != 0) {
                return mirrorServe > 0;
            }
            noteGetTexImageRefusal("no-identity", textureName, level, format, type);
            return false;
        }
        long image;
        boolean serveViaLastPresented = false;
        if (identity == 0L || identity == this.host.mainTargetIdentity()) {
            image = this.host.frameTarget() == null ? 0L : this.host.frameTarget().colorImage();
            // A present releases the borrow to WSI. Even device idle cannot grant
            // access again. F2 and the validation client now capture before present.
            if (this.host.frameTarget() != null) {
                long lastPresented = this.host.frameTarget().facet$lastPresentedColorImage();
                if (lastPresented != 0L && image != this.host.passAttachedColorImage()
                        && this.host.frameTarget().borrowedPresentImage() == null) {
                    if (this.host.frameTarget().facet$lastPresentedWasBorrowed()) {
                        noteGetTexImageRefusal("released-present-image", textureName, level, format, type);
                        return false;
                    }
                    image = lastPresented;
                    serveViaLastPresented = true;
                }
            }
        } else {
            GllessFrameTarget glless = this.host.offTargetTarget();
            image = glless == null ? 0L : glless.chainPairColorImage(identity);
        }
        if (image == 0L) {
            noteGetTexImageRefusal("no-image", textureName, level, format, type);
            return false;
        }
        // The serve's selection facts, captured at selection time and printed on the serve line
        // below (permanent instrument, play-report item 1): frameTarget().colorImage() is a
        // state-dependent accessor - it answers the borrowed swapchain image while a present
        // borrow is live and the owned image otherwise - so a serve line that prints only the
        // texture name cannot say which image was read, nor whether it is the image the frame's
        // passes attached. The 22:36 session's black screenshot measured exactly that gap: the
        // serve succeeded on an image the pass had not attached. These fields keep every future
        // serve classifiable from its own line: borrowLive, the selected image, the owned and
        // borrowed images apart, and the pass-attached image.
        boolean serveMainFrame = identity == 0L || identity == this.host.mainTargetIdentity();
        boolean serveBorrowLive = false;
        long serveOwnedImage = 0L;
        long serveBorrowedImage = 0L;
        if (this.host.frameTarget() instanceof GllessFrameTarget serveTarget) {
            serveBorrowLive = serveTarget.hasLivePresentBorrow();
            serveOwnedImage = serveTarget.facet$ownedColorImage();
            serveBorrowedImage = serveTarget.facet$borrowedColorImage();
        }
        long servePassAttached = this.host.passAttachedColorImage();
        if (this.host.hasPendingImmediateWork()) {
            this.host.flushPendingBeforeGlDraw();
        }
        if (!this.host.waitForIdle()) {
            noteGetTexImageRefusal("wait-for-idle", textureName, level, format, type);
            return false;
        }
        int width = this.host.targetWidth();
        int height = this.host.targetHeight();
        if (identity != 0L && identity != this.host.mainTargetIdentity()) {
            int recordedWidth = VulkanTextureRegistry.captureStore().textureLevelParameter(textureName, 0,
                    0x1000);
            int recordedHeight = VulkanTextureRegistry.captureStore().textureLevelParameter(textureName, 0,
                    0x1001);
            if (recordedWidth > 0 && recordedHeight > 0) {
                width = recordedWidth;
                height = recordedHeight;
            }
        }
        if ((long) width * height * 4L > capacity) {
            noteGetTexImageRefusal("capacity", textureName, level, format, type);
            return false;
        }
        long extent = ownedImageExtentPacked(image);
        if (extent < 0L || !rectangleFits(0, 0, width, height,
                facet$ownedExtentWidth(extent), facet$ownedExtentHeight(extent))) {
            noteGetTexImageRefusal("extent", textureName, level, format, type);
            return false;
        }
        boolean borrowedRead = facet$borrowedFrameImage(image);
        int[] pixels = borrowedRead
                ? readImageRectangle(image, 0, PresentFlip.flipY(facet$ownedExtentHeight(extent), 0, height), width, height,
                        facet$readRestingLayout(image))
                : readImageRectangle(image, 0, 0, width, height, facet$readRestingLayout(image));
        if (pixels == null) {
            noteGetTexImageRefusal("copy-read", textureName, level, format, type);
            return false;
        }
        if (borrowedRead) {
            PresentFlip.reverseRows(pixels, width, height);
        }
        long dst = address;
        int count = Math.min(pixels.length, width * height);
        for (int i = 0; i < count; i++) {
            int argb = pixels[i];
            int a = argb >>> 24, r = (argb >>> 16) & 0xFF, g = (argb >>> 8) & 0xFF, b = argb & 0xFF;
            int word;
            if (packedForward) {
                word = bgra ? (b << 24) | (g << 16) | (r << 8) | a : (r << 24) | (g << 16) | (b << 8) | a;
            } else {
                // Byte order in memory: B,G,R,A or R,G,B,A, read back as a little-endian word.
                word = bgra ? argb : (a << 24) | (b << 16) | (g << 8) | r;
            }
            org.lwjgl.system.MemoryUtil.memPutInt(dst + (long) i * 4L, word);
        }
        this.readPixelsServed++;
        if (this.getTexImageServes < 4) {
            this.getTexImageServes++;
            System.out.println("[Facet] FACET_GET_TEX_IMAGE texture=" + textureName + " " + width + "x" + height
                    + " format=0x" + Integer.toHexString(format) + " type=0x" + Integer.toHexString(type)
                    + (capacity == Long.MAX_VALUE ? "" : " into a pack buffer")
                    + (serveMainFrame
                            ? " mainFrame=1 borrowLive=" + serveBorrowLive
                                    + " serveVia=" + (serveViaLastPresented ? "lastPresented" : "accessor")
                                    + " selected=0x" + Long.toHexString(image)
                                    + " owned=0x" + Long.toHexString(serveOwnedImage)
                                    + " borrowed=0x" + Long.toHexString(serveBorrowedImage)
                                    + " passAttached=0x" + Long.toHexString(servePassAttached)
                                    + " selectedIsPassAttached=" + (image == servePassAttached)
                                    + " selectedIsOwned=" + (serveOwnedImage != 0L && image == serveOwnedImage)
                                    + " selectedIsBorrowed=" + (serveBorrowedImage != 0L && image == serveBorrowedImage)
                            : " mainFrame=0"));
        }
        return true;
    }

    /**
     * Serves a {@code glGetTexImage} of a texture the framebuffer record never filed as a colour
     * attachment, from the capture store's filed uploads of that texture's level: the base capture
     * with its backlog patches laid over it in write order, the assembly the copy-image path
     * already reads by. The packed answer follows the same component order the image serve above
     * writes, so a caller cannot tell the two serves apart.
     *
     * @return 1 when the read was answered, -1 when it was refused here (the gate is named on the
     * refusal line), or 0 when the store holds no game pixels for the level and the caller keeps
     * its own refusal - a level the game only allocated, or filled by rendering, has no truthful
     * CPU answer here.
     */
    private int serveGetTexImageFromCapture(int textureName, int level, int format, int type,
                                            long address, long capacity, boolean bgra,
                                            boolean packedForward) {
        TextureCaptureStore store = VulkanTextureRegistry.captureStore();
        TextureCaptureStore.TexCapture base = store.capture(textureName, level);
        java.util.List<TextureCaptureStore.TexCapture> pending = store.backlog(textureName, level);
        boolean hasBacklog = pending != null && !pending.isEmpty();
        if ((base == null && !hasBacklog) || (base != null && !base.gamePixels && !hasBacklog)) {
            return 0;
        }
        int width = store.textureLevelParameter(textureName, level, 0x1000);
        int height = store.textureLevelParameter(textureName, level, 0x1001);
        if (width <= 0 || height <= 0) {
            if (base == null || base.x != 0 || base.y != 0) {
                return 0;
            }
            width = base.width;
            height = base.height;
        }
        if ((long) width * height * 4L > capacity) {
            noteGetTexImageRefusal("capacity", textureName, level, format, type);
            return -1;
        }
        int[] pixels = assembleCapturedLevel(store, textureName, level, width, height);
        if (pixels == null) {
            return 0;
        }
        packGetTexImagePixels(pixels, address, bgra, packedForward);
        this.readPixelsServed++;
        if (this.getTexImageCaptureServes < 4) {
            this.getTexImageCaptureServes++;
            System.out.println("[Facet] FACET_GET_TEX_IMAGE texture=" + textureName + " " + width + "x" + height
                    + " format=0x" + Integer.toHexString(format) + " type=0x" + Integer.toHexString(type)
                    + (capacity == Long.MAX_VALUE ? "" : " into a pack buffer")
                    + " serveVia=capture");
        }
        return 1;
    }

    /**
     * Serves a {@code glGetTexImage} of a texture the framebuffer record never filed, from the
     * registry mirror's own image: the device readback the mirror dump performs, answering the
     * guest. This is the seat for textures whose content reaches the mirror without passing the
     * capture store - the terrain atlas, whose announced sprite patches the stub skips capturing
     * precisely because the announcement already supplied them.
     *
     * @return 1 when the read was answered, -1 when it was refused here (the gate is named on the
     * refusal line), or 0 when the registry holds no mirror for the name and the caller keeps
     * its own refusal.
     */
    private int serveGetTexImageFromMirror(int textureName, int level, int format, int type,
                                           long address, long capacity, boolean bgra,
                                           boolean packedForward) {
        VulkanTextureRegistry registry = this.host.registry();
        VulkanGlTexture texture = registry == null ? null : registry.existing(textureName);
        if (texture == null) {
            return 0;
        }
        long image = texture.image();
        int width = texture.width();
        int height = texture.height();
        if (image == 0L || width <= 0 || height <= 0) {
            noteGetTexImageRefusal("no-image", textureName, level, format, type);
            return -1;
        }
        if ((long) width * height * 4L > capacity) {
            noteGetTexImageRefusal("capacity", textureName, level, format, type);
            return -1;
        }
        if (this.host.hasPendingImmediateWork()) {
            this.host.flushPendingBeforeGlDraw();
        }
        if (!this.host.waitForIdle()) {
            noteGetTexImageRefusal("wait-for-idle", textureName, level, format, type);
            return -1;
        }
        int[] pixels = readImageRectangle(image, 0, 0, width, height);
        if (pixels == null || pixels.length < width * height) {
            noteGetTexImageRefusal("copy-read", textureName, level, format, type);
            return -1;
        }
        packGetTexImagePixels(pixels, address, bgra, packedForward);
        this.readPixelsServed++;
        if (this.getTexImageMirrorServes < 4) {
            this.getTexImageMirrorServes++;
            System.out.println("[Facet] FACET_GET_TEX_IMAGE texture=" + textureName + " " + width + "x" + height
                    + " format=0x" + Integer.toHexString(format) + " type=0x" + Integer.toHexString(type)
                    + (capacity == Long.MAX_VALUE ? "" : " into a pack buffer")
                    + " serveVia=mirror");
        }
        return 1;
    }

    /** How many {@code glGetTexImage} reads the mirror serve has answered, logged. */
    private int getTexImageMirrorServes;

    /**
     * Writes ARGB pixels at {@code address} in the component order a {@code glGetTexImage}
     * request names: the same packing the framebuffer serve in {@link #facet$getTexImage}
     * writes, shared so the three serves cannot drift apart.
     */
    private static void packGetTexImagePixels(int[] pixels, long address, boolean bgra,
                                              boolean packedForward) {
        long dst = address;
        int count = pixels.length;
        for (int i = 0; i < count; i++) {
            int argb = pixels[i];
            int a = argb >>> 24, r = (argb >>> 16) & 0xFF, g = (argb >>> 8) & 0xFF, b = argb & 0xFF;
            int word;
            if (packedForward) {
                word = bgra ? (b << 24) | (g << 16) | (r << 8) | a : (r << 24) | (g << 16) | (b << 8) | a;
            } else {
                word = bgra ? argb : (a << 24) | (b << 16) | (g << 8) | r;
            }
            org.lwjgl.system.MemoryUtil.memPutInt(dst + (long) i * 4L, word);
        }
    }

    /**
     * Assembles one texture level's ARGB pixels from the capture store: the filed base record
     * blitted at its own offset, then each backlog patch over it in the order the game wrote
     * them, clipped to the level extent. Texels no upload ever covered stay zero, which is the
     * honest answer for them - an allocation's undefined content has no other truthful value.
     *
     * @return the assembled pixels, or {@code null} when the store files neither a base record
     * nor any backlog patch for the level. A level over the capture budget has no base record -
     * its patches live in the backlog alone - and assembles from those over zeros.
     */
    static int[] assembleCapturedLevel(TextureCaptureStore store, int textureName, int level,
                                       int width, int height) {
        TextureCaptureStore.TexCapture base = store.capture(textureName, level);
        java.util.List<TextureCaptureStore.TexCapture> pending = store.backlog(textureName, level);
        if (base == null && (pending == null || pending.isEmpty())) {
            return null;
        }
        int[] pixels = new int[width * height];
        if (base != null) {
            blitCapture(pixels, width, height, base);
        }
        if (pending != null) {
            for (TextureCaptureStore.TexCapture patch : pending) {
                blitCapture(pixels, width, height, patch);
            }
        }
        return pixels;
    }

    /** Lays one capture record's RGBA8 bytes over an ARGB level surface at the record's offset. */
    private static void blitCapture(int[] pixels, int width, int height,
                                    TextureCaptureStore.TexCapture capture) {
        java.nio.ByteBuffer data = capture.data.duplicate();
        int x0 = Math.max(0, capture.x);
        int y0 = Math.max(0, capture.y);
        int x1 = Math.min(width, capture.x + capture.width);
        int y1 = Math.min(height, capture.y + capture.height);
        for (int y = y0; y < y1; y++) {
            int srcRow = (y - capture.y) * capture.width * 4;
            int dstRow = y * width;
            for (int x = x0; x < x1; x++) {
                int src = srcRow + (x - capture.x) * 4;
                int r = data.get(src) & 0xFF;
                int g = data.get(src + 1) & 0xFF;
                int b = data.get(src + 2) & 0xFF;
                int a = data.get(src + 3) & 0xFF;
                pixels[dstRow + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
    }

    /** How many {@code glGetTexImage} reads the captured-upload serve has answered, logged. */
    private int getTexImageCaptureServes;

    /**
     * Names a {@code facet$getTexImage} refusal's gate, bounded. Every gate above used to answer a
     * refusal with silence: the caller's buffer simply stayed zeroed, which is the black PNG a player
     * gets from F2 - the same silent shape {@code facet$readPixels}' refusal lines already exist to
     * prevent. The gate name is the whole diagnosis: {@code no-identity} is a bound name the
     * framebuffer record never filed as a colour attachment, {@code no-image} an identity whose
     * target holds no image yet, {@code copy-read} an image the copy itself could not read.
     */
    private void noteGetTexImageRefusal(String gate, int textureName, int level, int format, int type) {
        if (this.getTexImageRefusals >= 8) {
            return;
        }
        this.getTexImageRefusals++;
        System.out.println("[Facet] FACET_GET_TEX_IMAGE_REFUSED texture=" + textureName + " level=" + level
                + " format=0x" + Integer.toHexString(format) + " type=0x" + Integer.toHexString(type)
                + " gate=" + gate);
    }

    /** How many {@code glGetTexImage} refusals have been logged. */
    private int getTexImageRefusals;

    /** Reads of the main framebuffer's colour texture that the reverse record could not place and the frame image answered. */
    private long getTexImageWindowFallbacks;

    /** How many {@code glGetTexImage} serves have been logged. */
    private int getTexImageServes;

    /**
     * {@return the mean of a 16x16 block at the centre of an image, or -1 when it could not be read}.
     * <p>
     * Diagnostic only: it exists to answer whether a texture's GPU image holds the picture its CPU-side record carries,
     * which is the one thing a mirror's own bookkeeping cannot state. The read is the copy path's, so it pays the same
     * barriers a real readback does; the caller is a bounded debug line, not a per-frame path.
     */
    public float facet$sampleImageMean(long image, int width, int height) {
        if (image == 0L || width <= 0 || height <= 0) {
            return -1.0f;
        }
        int size = Math.min(16, Math.min(width, height));
        int[] pixels = readImageRectangle(image, Math.max(0, (width - size) / 2), Math.max(0, (height - size) / 2),
                size, size);
        if (pixels == null || pixels.length == 0) {
            return -1.0f;
        }
        long sum = 0L;
        for (int pixel : pixels) {
            sum += (pixel >> 16) & 0xFF;
            sum += (pixel >> 8) & 0xFF;
            sum += pixel & 0xFF;
        }
        return (float) ((double) sum / (double) (pixels.length * 3));
    }

    /**
     * Writes an image to a PNG, for the one question a mean cannot answer: whether the content is the picture the
     * pipeline believes it is. Diagnostic only; the caller is a bounded debug line.
     *
     * @return whether the file was written
     */
    public boolean facet$dumpImage(long image, int width, int height, java.nio.file.Path path) {
        return facet$dumpImage(image, width, height, path, 0);
    }

    /**
     * The mip-level form of {@link #facet$dumpImage(long, int, int, java.nio.file.Path)}:
     * {@code width}/{@code height} are the level's own extent. Diagnostic only (#1608).
     */
    public boolean facet$dumpImage(long image, int width, int height, java.nio.file.Path path,
            int mipLevel) {
        // The dump reads the image from the host, so the device has to have finished with it: without this wait the file
        // showed whatever the previous frame left, which is how texture 23 was first reported to contain the overlay's
        // text.
        this.host.waitForIdle();
        if (image == 0L || width <= 0 || height <= 0 || path == null) {
            return false;
        }
        int[] pixels = readImageRectangle(image, 0, 0, width, height,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL, mipLevel);
        if (pixels == null || pixels.length < width * height) {
            return false;
        }
        // ARGB: the read packs alpha, and a texture's alpha is half of what a dump is asked about (a transparent tile
        // and a black one were indistinguishable in RGB).
        java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(width, height,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, width, height, pixels, 0, width);
        try {
            java.nio.file.Files.createDirectories(path.toAbsolutePath().getParent());
            return javax.imageio.ImageIO.write(out, "png", path.toFile());
        } catch (java.io.IOException | RuntimeException error) {
            return false;
        }
    }

    /**
     * {@return the level-0 extent of the mirror already held for a GL texture name} as
     * {@code {width, height}}, or {@code null} when no mirror exists. Never creates a mirror:
     * a diagnostic dump must not change the state it measures.
     */
    public int[] facet$textureExtent(int textureName) {
        VulkanGlTexture texture = this.host.registry().existing(textureName);
        if (texture == null || texture.image() == 0L || texture.width() <= 0 || texture.height() <= 0) {
            return null;
        }
        return new int[] {texture.width(), texture.height()};
    }

    /**
     * {@return the held mirror's identity for a GL texture name} as
     * {@code {image, view, sampler, instanceSerial, width, height}}, or {@code null} when no
     * mirror exists. Never creates a mirror. The JM sampler-seat bisection (#1608) compares
     * this against the image/view a descriptor write actually bound for the same name: the
     * mirror dump reads {@code image} here, so a draw sampling a different image or view is
     * the one combination the dump alone cannot see.
     */
    public long[] facet$textureIdentity(int textureName) {
        VulkanGlTexture texture = this.host.registry().existing(textureName);
        if (texture == null || texture.image() == 0L) {
            return null;
        }
        return new long[] {texture.image(), texture.view(), texture.sampler(),
                texture.instanceSerial(), texture.width(), texture.height()};
    }

    /**
     * Writes the mirror already held for a GL texture name to a PNG, for the JM tile-texture
     * dump (q-facet-v040-0858): the colour defect lives in what the tile textures actually
     * hold, which no frame-side readback can show. Diagnostic only, behind the caller's
     * debug gate; resolves through {@link #facet$textureExtent}'s non-creating lookup and
     * the same host-idle dump the depth instrument uses.
     *
     * @return whether the file was written
     */
    public boolean facet$dumpTexturePng(int textureName, java.nio.file.Path path) {
        VulkanGlTexture texture = this.host.registry().existing(textureName);
        if (texture == null || texture.image() == 0L) {
            return false;
        }
        return facet$dumpImage(texture.image(), texture.width(), texture.height(), path);
    }

    /**
     * Writes one mip level of the mirror already held for a GL texture name to a PNG (#1608):
     * the level the JM tile sampler can reach above 0 was never observed, because every dump
     * read level 0. The level extent is the level-0 extent shifted by {@code mipLevel}; a
     * level at or beyond the extent, or one the mirror does not hold, writes nothing. A mirror
     * image always holds the full chain ({@code VulkanGlTexture.mipLevelsFor}), so the shifted
     * extent is the only guard this diagnostic needs.
     *
     * @return whether the file was written
     */
    public boolean facet$dumpTexturePngLevel(int textureName, int mipLevel, java.nio.file.Path path) {
        VulkanGlTexture texture = this.host.registry().existing(textureName);
        if (texture == null || texture.image() == 0L || mipLevel <= 0) {
            return false;
        }
        int levelWidth = texture.width() >> mipLevel;
        int levelHeight = texture.height() >> mipLevel;
        if (levelWidth <= 0 || levelHeight <= 0) {
            return false;
        }
        return facet$dumpImage(texture.image(), levelWidth, levelHeight, path, mipLevel);
    }

    /** Bounded refusals for {@link #facet$readPixels} and the serve count for the run report. */
    private int readPixelsRefusals;
    /** Reads of the window that the routing rule could not place and the frame image answered. */
    private long readPixelsWindowFallbacks;
    private long readPixelsServed;

    /** {@return the glReadPixels calls served this run}, for the texture-copy section of the run report. */
    public long readPixelsServed() {
        return this.readPixelsServed;
    }

    private String refuseTextureCopy(String reason) {
        this.textureCopiesRefused++;
        this.lastTextureCopyRefusal = reason;
        return "refused-" + reason;
    }

    /**
     * Whether a readback rectangle fits a destination of {@code capacity} bytes. Every form
     * {@code facet$readPixels} serves writes four bytes per pixel. The comparison divides the
     * capacity instead of multiplying the pixel count: {@code width * height} fits a long, but
     * times four it would not, and an overflowed product must never read as fitting.
     */
    static boolean readPixelsFitsCapacity(int width, int height, long capacity) {
        return width > 0 && height > 0 && capacity >= 0L && (long) width * (long) height <= capacity / 4L;
    }

    /** Copy bounds without overflowing an int sum; all callers check this before readback or Vulkan recording. */
    static boolean rectangleFits(int x, int y, int width, int height, int imageWidth, int imageHeight) {
        return x >= 0 && y >= 0 && width > 0 && height > 0
                && imageWidth > 0 && imageHeight > 0
                && (long) x + width <= imageWidth && (long) y + height <= imageHeight;
    }

    /** A valid 1x1 copy must not fail because a diagnostic assumes it has four pixels. */
    static String firstPixels(int[] pixels) {
        StringBuilder preview = new StringBuilder("[");
        for (int i = 0; i < Math.min(4, pixels.length); i++) {
            if (i > 0) preview.append(',');
            preview.append(Integer.toHexString(pixels[i]));
        }
        return preview.append(']').toString();
    }

    private static int countNonWhite(int[] pixels) {
        int count = 0;
        for (int pixel : pixels) {
            if ((pixel & 0xFFFFFF) != 0xFFFFFF) {
                count++;
            }
        }
        return count;
    }

    // COPY_ORDER measures the raw attachment before the opaque-copy shader. Read the actual
    // destination separately so stale window alpha cannot be mistaken for the sampled alpha.
    private void traceWindowDestination(int name, int x, int y, int width, int height, int call) {
        String result = "unread";
        try {
            VulkanGlTexture mirror = this.host.registry().existing(name);
            if (mirror != null && mirror.image() != 0L && this.host.waitForIdle()) {
                int[] pixels = readImageRectangle(mirror.image(), x, y, width, height,
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                if (pixels != null && pixels.length > 0) {
                    long sum = 0L;
                    int min = 255;
                    for (int pixel : pixels) {
                        int alpha = pixel >>> 24;
                        sum += alpha;
                        min = Math.min(min, alpha);
                    }
                    result = "alpha=" + (double) sum / pixels.length + " minAlpha=" + min;
                }
            }
        } catch (RuntimeException | LinkageError error) {
            if (this.host.context().facet$isDeviceLost()) throw error;
            // The blit has already been submitted. A failed diagnostic must never replay it.
            result = "unread=" + error.getClass().getSimpleName();
        }
        System.out.println("[Facet] FACET_COPY_DEST present=" + this.host.presentSerial()
                + " call=" + call + " texture=" + name + " " + result);
    }

    /**
     * {@return whether this copy's GL source is the window} - the default framebuffer, whose alpha GL reports as 1
     * whatever the colour attachment holds (GL name 0, no alpha bits; the emulation pins 1, the value ANGLE's Vulkan
     * backend uses for its window surface). The rule lives here, once, because the two routes owe it differently: the
     * host route applies it to pixels read back; the native route applies it to its scratch image on the GPU.
     */
    private boolean windowAlphaSource(int readFbo, long image) {
        long frameImage = this.host.frameTarget() == null ? 0L : this.host.frameTarget().colorImage();
        GllessFrameTarget glless = this.host.offTargetTarget();
        long defaultPairImage = glless == null ? 0L : glless.offTargetColorImage();
        long currentRenderTarget = this.host.currentRenderTarget();
        boolean window = windowAlphaSource(readFbo, currentRenderTarget, frameImage, defaultPairImage, image,
                this.lastReadResolvedFromNameZero);
        // #1178 seat A: the pure predicate above is only half the fact - the other half is what the live
        // resolution actually handed it. Measured on the title screen (q-1385/q-1386): the jar carried the
        // default-pair extension of this predicate and the copies still served alpha 109.9 with no opaque
        // copy taken, so one of the live inputs differs from the form the static reading assumes. This line
        // names every input and the verdict in one place, so a single menu leg separates "the resolved image
        // is a third image" (the chain pair) from "readFbo is not 0" from "the pair image is 0 here".
        if (COPY_ORDER_PROBE && this.windowAlphaProbeLogs < 40 && this.host.presentSerial() >= 50) {
            this.windowAlphaProbeLogs++;
            System.out.println("[Facet] FACET_COPY_PRED present=" + this.host.presentSerial()
                    + " readFbo=" + readFbo
                    + " target=0x" + Long.toHexString(currentRenderTarget)
                    + " isMain=" + this.host.currentRenderTargetIsMain()
                    + " image=0x" + Long.toHexString(image)
                    + " frame=0x" + Long.toHexString(frameImage)
                    + " defaultPair=0x" + Long.toHexString(defaultPairImage)
                    + " chainPair=0x" + Long.toHexString(glless == null ? 0L
                            : glless.chainPairColorImage(currentRenderTarget))
                    + " window=" + window);
        }
        return window;
    }

    /**
     * The pure form of {@link #windowAlphaSource(int, long)}, separate so the rule can be tested without a device.
     * The default pair is the default framebuffer's stand-in in the GL-less route: a binding of GL name 0 that is
     * not the main framebuffer routes its draws there and a copy out of name 0 resolves to its image (see the
     * routing in {@link #ownedReadImage}). It therefore owes the same alpha rule as the frame image -
     * GL's default framebuffer has no alpha bits whichever image stands in for it. Measured on the title screen
     * (issue #1178): the panorama copies resolved to the default pair, this predicate matched only the frame
     * image, so neither the host route's force nor the native route's opaque copy ran and the copies served
     * alpha &asymp;0.43 into the panorama's DynamicTexture, whose SRC_ALPHA composite then darkened the menu.
     */
    static boolean windowAlphaSource(int readFbo, long currentRenderTarget, long frameImage,
            long defaultPairImage, long image) {
        return windowAlphaSource(readFbo, currentRenderTarget, frameImage, defaultPairImage, image, false);
    }

    /**
     * As the five-argument form, with the resolution's origin made explicit (#1178 seat A1). A read
     * of GL name 0 whose routing resolved to the chain pair is still a read of the default
     * framebuffer in GL terms: the reader bound name 0, which has no alpha bits, so the copy owes
     * alpha 1 whatever image the routing sent it to. The chain pair's own alpha is only owed to a
     * copy that reads the pair's framebuffer by its own name ({@code readFbo != 0}, or a resolution
     * that did not come from name 0) - that is the game-framebuffer case the older pin protected.
     */
    static boolean windowAlphaSource(int readFbo, long currentRenderTarget, long frameImage,
            long defaultPairImage, long image, boolean resolvedFromNameZero) {
        if (readFbo != 0 || image == 0L) {
            return false;
        }
        if (resolvedFromNameZero) {
            return true;
        }
        if (defaultPairImage != 0L && image == defaultPairImage) {
            return true;
        }
        return currentRenderTarget == 0L && frameImage != 0L && image == frameImage;
    }

    /** Which owned image stands in for the window as an opaque copy's source (#1178 seat A2). */
    static final int WINDOW_COPY_SOURCE_NONE = 0;
    static final int WINDOW_COPY_SOURCE_FRAME = 1;
    static final int WINDOW_COPY_SOURCE_DEFAULT_PAIR = 2;
    static final int WINDOW_COPY_SOURCE_CHAIN_PAIR = 3;

    /**
     * The pure form of the native route's source selection (#1178 seat A2): the opaque copy binds a
     * view, and a view only describes its own image, so the selection is decided by which image the
     * copy resolved to - never by defaulting to the frame image. An image that is none of the three
     * window stand-ins is {@link #WINDOW_COPY_SOURCE_NONE} and the native route refuses it.
     */
    static int windowCopySourceKind(long image, long frameImage, long defaultPairImage,
            boolean chainPairImage) {
        if (image == 0L) {
            return WINDOW_COPY_SOURCE_NONE;
        }
        if (defaultPairImage != 0L && image == defaultPairImage) {
            return WINDOW_COPY_SOURCE_DEFAULT_PAIR;
        }
        if (chainPairImage) {
            return WINDOW_COPY_SOURCE_CHAIN_PAIR;
        }
        if (frameImage != 0L && image == frameImage) {
            return WINDOW_COPY_SOURCE_FRAME;
        }
        return WINDOW_COPY_SOURCE_NONE;
    }

    /**
     * {@return the resolved window source's own view, generation and kind as
     * {@code {view, generation, kind}}}, or {@code null} when the image is none of the window
     * stand-ins this renderer owns a view for (#1178 seat A2).
     */
    private long[] windowCopySource(long image) {
        GllessFrameTarget glless = this.host.offTargetTarget();
        long frameImage = this.host.frameTarget() == null ? 0L : this.host.frameTarget().colorImage();
        long defaultPairImage = glless == null ? 0L : glless.offTargetColorImage();
        long chainIdentity = glless == null ? Long.MIN_VALUE : glless.chainPairIdentityForImage(image);
        int kind = windowCopySourceKind(image, frameImage, defaultPairImage,
                chainIdentity != Long.MIN_VALUE);
        switch (kind) {
            case WINDOW_COPY_SOURCE_DEFAULT_PAIR:
                return new long[] {glless.offTargetColorView(), glless.offTargetGeneration(), kind};
            case WINDOW_COPY_SOURCE_CHAIN_PAIR:
                return new long[] {glless.chainPairColorView(chainIdentity),
                        glless.chainPairGeneration(chainIdentity), kind};
            case WINDOW_COPY_SOURCE_FRAME:
                return new long[] {this.host.frameTarget().colorView(), this.host.targetGeneration(), kind};
            default:
                return null;
        }
    }

    /** Three decimals of a depth, so 0.750 and 1.000 are readable in the one line this instrument prints. */
    private static String depth3(float value) {
        return String.format(java.util.Locale.ROOT, "%.3f", Float.valueOf(value));
    }

    /**
     * Frees a readback buffer, or hands it to the context's quarantine when its submission was not confirmed.
     * <p>
     * Audit #364: the command buffer that copies into this buffer is quarantined when the fence wait times out, because
     * the queue may still be reading what it was writing - but the destination buffer and its memory were freed in a
     * finally block regardless, which frees memory a live submission still points at.
     */
    /**
     * {@return what a readback's resources need}: "nothing" when none were allocated, "free" when the submission was
     * confirmed complete, "quarantine" when it was not. The decision is separate from the Vulkan calls so the ownership
     * rule can be tested without a device (#364's completion condition).
     */
    static String readbackReleaseDecision(long buffer, long memory, boolean confirmed) {
        if (buffer == 0L && memory == 0L) {
            return "nothing";
        }
        return confirmed ? "free" : "quarantine";
    }

    private void releaseOrQuarantine(long buffer, long memory, boolean confirmed, String what) {
        String decision = readbackReleaseDecision(buffer, memory, confirmed);
        if ("nothing".equals(decision)) {
            return;
        }
        if ("free".equals(decision)) {
            if (buffer != org.lwjgl.vulkan.VK10.VK_NULL_HANDLE) {
                org.lwjgl.vulkan.VK10.vkDestroyBuffer(this.host.context().device(), buffer, null);
            }
            if (memory != org.lwjgl.vulkan.VK10.VK_NULL_HANDLE) {
                VulkanContext.freeMemory(this.host.context().device(), memory);
            }
            return;
        }
        this.host.context().quarantineReadbackBuffer(buffer, memory, what + " not confirmed complete");
    }

    /** The frame's depth image lives in GENERAL between frames, which is the layout every existing caller reads. */
    public float[] readDepthRectangle(long depthImage, int x, int y, int width, int height, int depthFormat) {
        return readDepthRectangle(depthImage, x, y, width, height, depthFormat,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL, org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL);
    }

    /**
     * Same read with the layouts named by the caller, for an image whose resting layout is not GENERAL - the shadow
     * map rests in SHADER_READ_ONLY_OPTIMAL after its render pass, and a barrier that claims GENERAL there is a
     * layout-tracking validation error, not a stylistic difference.
     */
    public float[] readDepthRectangle(long depthImage, int x, int y, int width, int height, int depthFormat,
            int readLayout, int restoreLayout) {
        // The restore barrier below names restoreLayout as its newLayout, which the spec forbids
        // for UNDEFINED / PREINITIALIZED (VUID-VkImageMemoryBarrier-newLayout-01198): an image
        // resting in one of those layouts holds no defined content to read or restore to.
        if (!facet$readbackRestoreLayoutUsable(restoreLayout)) {
            return null;
        }
        long buffer = org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
        long memory = org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
        // Only a confirmed submission may free the buffer: see releaseOrQuarantine (#364).
        boolean confirmed = false;
        boolean sixteenBit = depthFormat == org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM;
        int bytesPerPixel = sixteenBit ? 2 : 4;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long bytes = (long) width * (long) height * (long) bytesPerPixel;
            org.lwjgl.vulkan.VkBufferCreateInfo bufferInfo = org.lwjgl.vulkan.VkBufferCreateInfo.calloc(stack)
                    .sType$Default().size(bytes)
                    .usage(org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            if (org.lwjgl.vulkan.VK10.vkCreateBuffer(this.host.context().device(), bufferInfo, null, handle)
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                return null;
            }
            buffer = handle.get(0);
            org.lwjgl.vulkan.VkMemoryRequirements requirements =
                    org.lwjgl.vulkan.VkMemoryRequirements.calloc(stack);
            org.lwjgl.vulkan.VK10.vkGetBufferMemoryRequirements(this.host.context().device(), buffer, requirements);
            org.lwjgl.vulkan.VkMemoryAllocateInfo allocate = org.lwjgl.vulkan.VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default().allocationSize(requirements.size())
                    .memoryTypeIndex(this.host.context().memoryTypeIndex(requirements.memoryTypeBits(),
                            org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                    | org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                            "the depth-stage readback buffer"));
            if (VulkanContext.allocateMemory(this.host.context().device(), allocate, handle, "readbackStaging")
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                return null;
            }
            memory = handle.get(0);
            if (org.lwjgl.vulkan.VK10.vkBindBufferMemory(this.host.context().device(), buffer, memory, 0)
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                // Binding can fail (invalid memory type for this buffer in a portability build, for one): the buffer and
                // its memory are then unusable, and continuing would copy into unbound memory - audit #365 found the
                // result discarded. An out-of-memory failure that never became an exception is also what a silent
                // failure looked like. The two handles are released and the caller is told there is no readback.
                this.host.context().releaseReadbackAllocation(buffer, memory);
                return null;
            }
            VkCommandBuffer commands = this.host.context().beginCommands();
            // The barriers transition the whole depth image, so on a stencil-bearing format they name
            // both aspects (a depth-only transition of a stencil image is
            // VUID-VkImageMemoryBarrier-image-03320). The copy below keeps the depth aspect alone:
            // only the depth plane is read back, and the float decode after it is unchanged.
            int barrierAspect = VulkanDepthFormat.hasStencil(depthFormat)
                    ? org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                            | org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT
                    : org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
            org.lwjgl.vulkan.VkBufferImageCopy.Buffer copy =
                    org.lwjgl.vulkan.VkBufferImageCopy.calloc(1, stack);
            copy.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            copy.get(0).imageSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            copy.get(0).imageOffset().set(x, y, 0);
            copy.get(0).imageExtent().set(width, height, 1);
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer toTransfer =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            toTransfer.get(0).sType$Default()
                    .oldLayout(readLayout)
                    .newLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(depthImage)
                    .srcAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                            | org.lwjgl.vulkan.VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT);
            toTransfer.get(0).subresourceRange().aspectMask(barrierAspect)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier(commands,
                    (org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT),
                    org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toTransfer);
            org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer(commands, depthImage,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, copy);
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer backToGeneral =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            backToGeneral.get(0).sType$Default()
                    .oldLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(restoreLayout)
                    .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(depthImage)
                    .srcAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                            | org.lwjgl.vulkan.VK10.VK_ACCESS_MEMORY_READ_BIT);
            backToGeneral.get(0).subresourceRange().aspectMask(barrierAspect)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier(commands,
                    org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    (org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT), 0, null, null, backToGeneral);
            this.host.context().endCommands(commands, "texture-copy");
            // endCommands waits on the submission's own fence: returning from it is the confirmation that the copy
            // into this buffer has completed, so the buffer may be freed. A throw - timeout, or a completion the driver
            // could not confirm - leaves this false and the buffer is quarantined instead (#364).
            confirmed = true;
            org.lwjgl.PointerBuffer mapped = stack.mallocPointer(1);
            if (org.lwjgl.vulkan.VK10.vkMapMemory(this.host.context().device(), memory, 0, bytes, 0, mapped)
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                return null;
            }
            float[] depths = new float[width * height];
            for (int pixel = 0; pixel < depths.length; pixel++) {
                long at = mapped.get(0) + (long) pixel * bytesPerPixel;
                depths[pixel] = sixteenBit
                        ? (MemoryUtil.memGetShort(at) & 0xFFFF) / 65535.0F
                        : MemoryUtil.memGetFloat(at);
            }
            org.lwjgl.vulkan.VK10.vkUnmapMemory(this.host.context().device(), memory);
            return depths;
        } catch (RuntimeException | LinkageError error) {
            this.host.record("depth stage read failed: " + this.host.describe(error));
            return null;
        } finally {
            releaseOrQuarantine(buffer, memory, confirmed, "readback");
        }
    }

    /**
     * {@return the resting layout a read of {@code image} must name in its barrier pair}: the frame
     * target's current colour image rests in its owner's tracked layout (the render layout since the
     * frame colour image left GENERAL), every other image this service reads rests in GENERAL. A read
     * that names GENERAL for the frame image does not merely mislabel the barrier: the restore barrier
     * lands the image in GENERAL while the owner's record still names the render layout, and the next
     * descriptor written from that record samples an image that is not in it
     * (VUID-vkCmdDraw-None-09600, measured on the validation leg's screenshot capture, whose
     * glReadPixels / glGetTexImage reads resolve to the frame image through this service).
     */
    private int facet$readRestingLayout(long image) {
        if (this.host.frameTarget() != null && image == this.host.frameTarget().colorImage()) {
            return this.host.frameTarget().colorImageLayout();
        }
        if (this.host.frameTarget() != null
                && image == this.host.frameTarget().facet$lastPresentedColorImage()) {
            // The last presented frame's image rests in the layout its present left it in
            // (present-src for a borrowed swapchain image), not in the accessor's layout,
            // which describes the owned image once the borrow is released.
            return this.host.frameTarget().facet$lastPresentedColorLayout();
        }
        return org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
    }

    /**
     * {@return whether a readback may restore an image to {@code layout}: every layout except
     * the two that name no defined content. UNDEFINED and PREINITIALIZED are legal as a
     * barrier's oldLayout but never as its newLayout
     * (VUID-VkImageMemoryBarrier-newLayout-01198), so a read whose resting layout is one of
     * them cannot complete its barrier pair and must be refused before any barrier is
     * recorded. Device-free so the contract test executes it directly.
     */
    static boolean facet$readbackRestoreLayoutUsable(int layout) {
        return layout != org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED
                && layout != org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_PREINITIALIZED;
    }

    /** Reads using the tracked frame layout, falling back to GENERAL for non-frame images. */
    public int[] readImageRectangle(long image, int x, int y, int width, int height) {
        return readImageRectangle(image, x, y, width, height, facet$readRestingLayout(image));
    }

    /**
     * Same read for an image whose resting layout the caller names - the frame image rests in
     * {@code GllessFrameTarget.COLOR_RENDER_LAYOUT}, and a barrier that claims GENERAL there is a
     * layout-tracking validation error, not a stylistic difference (the depth read below carries the
     * same caller-named form for the same reason).
     */
    public int[] readImageRectangle(long image, int x, int y, int width, int height, int restingLayout) {
        return readImageRectangle(image, x, y, width, height, restingLayout, 0);
    }

    /**
     * The mip-level form of {@link #readImageRectangle(long, int, int, int, int, int)}: the copy
     * and both barriers name {@code mipLevel} instead of level 0, and {@code x}/{@code y}/
     * {@code width}/{@code height} are in that level's texel space. Diagnostic reads of a
     * mirror's deeper levels (#1608: the JM tile dump reads level 0 only, so what the sampler
     * blends in at level 1 was never observed) go through this form; every production read
     * keeps the level-0 default above.
     */
    public int[] readImageRectangle(long image, int x, int y, int width, int height, int restingLayout,
            int mipLevel) {
        // A resting layout of UNDEFINED (or PREINITIALIZED) names an image with no defined
        // content: the frame colour image sits in UNDEFINED from its creation until the first
        // acquire notes the render layout, and the splash probe and the routed reads pass that
        // tracked value straight through (facet$readRestingLayout, Lane2ImmediateRecorder's
        // splash read). Reading anyway would record this method's restore barrier with
        // newLayout=UNDEFINED, which the spec forbids
        // (VUID-VkImageMemoryBarrier-newLayout-01198, measured on the #1879 gvcr3 leg: the
        // error follows the frame image's FACET_COPY_READ at each splash present, and the
        // image is left tracked as UNDEFINED for the next descriptor that expects the render
        // layout, VUID-vkCmdDraw-None-09600). Refuse the read instead: every caller already
        // handles null as "no readback" (rule R10), and an undefined image has no pixels
        // worth returning.
        if (!facet$readbackRestoreLayoutUsable(restingLayout)) {
            if (this.undefinedRestingReadLogs < 2) {
                this.undefinedRestingReadLogs++;
                System.out.println("[Facet] FACET_COPY_READ_REFUSED image=0x" + Long.toHexString(image)
                        + " restingLayout=" + restingLayout
                        + " (the image holds no defined content in that layout; no readback)");
            }
            return null;
        }
        // This read expands 4 bytes per pixel (the buffer below is w*h*4). An image the frame target owns
        // in a format class that is not a 4-byte UNORM (QUEUE 404: a chain pair in a float class) does not
        // have 4-byte pixels: reading it this way would return half the bytes with wrong values, which is
        // worse than refusing - the caller already handles null as "no readback" (rule R10). Converting
        // instead of refusing is a separate item; the refusal keeps the two cases distinguishable. The two
        // 4-byte UNORM classes are both readable: their byte order differs, and the unpacking below
        // answers for the image's own class (Stage 1 BGRA ignition) - an image the target does not own
        // (a texture mirror) keeps the classic RGBA assumption it has always been read under.
        GllessFrameTarget readTarget = this.host.offTargetTarget();
        RenderTargetRegistry.TargetFormatClass imageClass = readTarget == null ? null
                : readTarget.facet$imageFormatClass(image);
        boolean swapRedBlue = imageClass != RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM;
        if (imageClass != null
                && imageClass != RenderTargetRegistry.TargetFormatClass.RGBA8_UNORM
                && imageClass != RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM) {
            if (this.formatRefusedReadLogs < 2) {
                this.formatRefusedReadLogs++;
                System.out.println("[Facet] FACET_COPY_READ_FORMAT_REFUSED image=0x"
                        + Long.toHexString(image)
                        + " (a frame image in the " + imageClass
                        + " format class; the 4-byte readback does not apply)");
            }
            return null;
        }
        // The copy's own facts, so the white is decided independently of the hold leg's VUID: which image is read,
        // its extent, the frame, and whether it is the image the current pass attached.
        if (this.copyReadLogs < 6) {
            this.copyReadLogs++;
            System.out.println("[Facet] FACET_COPY_READ image=0x" + Long.toHexString(image)
                    + " rect=" + x + "," + y + " " + width + "x" + height
                    + " frame=" + this.host.frameId()
                    + " passAttached=0x" + Long.toHexString(this.host.passAttachedColorImage())
                    + " chainPair=0x" + Long.toHexString(this.host.offTargetTarget() == null ? 0L
                            : this.host.offTargetTarget().chainPairColorImage(this.host.currentRenderTarget()))
                    + " frameImage=0x" + Long.toHexString(this.host.frameTarget() == null ? 0L
                            : this.host.frameTarget().colorImage())
                    + (this.host.frameTarget() instanceof GllessFrameTarget copyTarget
                            ? " borrowLive=" + copyTarget.hasLivePresentBorrow()
                                    + " owned=0x" + Long.toHexString(copyTarget.facet$ownedColorImage())
                                    + " borrowed=0x" + Long.toHexString(copyTarget.facet$borrowedColorImage())
                                    + " readIsPassAttached=" + (image == this.host.passAttachedColorImage())
                            : ""));
        }
        long buffer = org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
        long memory = org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
        // Only a confirmed submission may free the buffer: see releaseOrQuarantine (#364).
        boolean confirmed = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long bytes = (long) width * (long) height * 4L;
            org.lwjgl.vulkan.VkBufferCreateInfo bufferInfo = org.lwjgl.vulkan.VkBufferCreateInfo.calloc(stack)
                    .sType$Default().size(bytes)
                    .usage(org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            if (org.lwjgl.vulkan.VK10.vkCreateBuffer(this.host.context().device(), bufferInfo, null, handle)
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                return null;
            }
            buffer = handle.get(0);
            org.lwjgl.vulkan.VkMemoryRequirements requirements =
                    org.lwjgl.vulkan.VkMemoryRequirements.calloc(stack);
            org.lwjgl.vulkan.VK10.vkGetBufferMemoryRequirements(this.host.context().device(), buffer, requirements);
            org.lwjgl.vulkan.VkMemoryAllocateInfo allocate = org.lwjgl.vulkan.VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default().allocationSize(requirements.size())
                    .memoryTypeIndex(this.host.context().memoryTypeIndex(requirements.memoryTypeBits(),
                            org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                    | org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                            "the texture-copy readback buffer"));
            if (VulkanContext.allocateMemory(this.host.context().device(), allocate, handle, "readbackStaging")
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                return null;
            }
            memory = handle.get(0);
            if (org.lwjgl.vulkan.VK10.vkBindBufferMemory(this.host.context().device(), buffer, memory, 0)
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                // Binding can fail (invalid memory type for this buffer in a portability build, for one): the buffer and
                // its memory are then unusable, and continuing would copy into unbound memory - audit #365 found the
                // result discarded. An out-of-memory failure that never became an exception is also what a silent
                // failure looked like. The two handles are released and the caller is told there is no readback.
                this.host.context().releaseReadbackAllocation(buffer, memory);
                return null;
            }

            VkCommandBuffer commands = this.host.context().beginCommands();
            org.lwjgl.vulkan.VkBufferImageCopy.Buffer copy =
                    org.lwjgl.vulkan.VkBufferImageCopy.calloc(1, stack);
            copy.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            copy.get(0).imageSubresource().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(mipLevel).baseArrayLayer(0).layerCount(1);
            // The rows GL asks for, straight through. GL's copy `y` counts from the bottom of the read framebuffer and
            // this image is in that same order - memory row 0 is the picture's bottom (VulkanSwapchain flips once at
            // present) - so GL's y is the image row. The conversion that used to sit here
            // (`targetHeight - y - height`) is the one a top-down image would need; with the viewport fix
            // (6e75884c1) the panorama's cube is drawn into rows 0..256 and this read the picture's *top* rows
            // instead, which is why the copy's sample was the menu's own background gradient at every present
            // (bands 226..253, opaque=0, run r212-panhost-steady2) while the cube was visibly in the picture.
            copy.get(0).imageOffset().set(x, y, 0);
            copy.get(0).imageExtent().set(width, height, 1);
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer toTransfer =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            toTransfer.get(0).sType$Default()
                    .oldLayout(restingLayout)
                    .newLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | org.lwjgl.vulkan.VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT);
            toTransfer.get(0).subresourceRange().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(mipLevel).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier(commands,
                    (org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT),
                    org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toTransfer);
            org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer(commands, image,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, copy);
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer backToGeneral =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            backToGeneral.get(0).sType$Default()
                    .oldLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(restingLayout)
                    .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | org.lwjgl.vulkan.VK10.VK_ACCESS_MEMORY_READ_BIT);
            backToGeneral.get(0).subresourceRange().aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(mipLevel).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier(commands,
                    org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    (org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT), 0, null, null, backToGeneral);
            this.host.context().endCommands(commands, "texture-copy");
            // endCommands waits on the submission's own fence: returning from it is the confirmation that the copy
            // into this buffer has completed, so the buffer may be freed. A throw - timeout, or a completion the driver
            // could not confirm - leaves this false and the buffer is quarantined instead (#364).
            confirmed = true;

            org.lwjgl.PointerBuffer mapped = stack.mallocPointer(1);
            if (org.lwjgl.vulkan.VK10.vkMapMemory(this.host.context().device(), memory, 0, bytes, 0, mapped)
                    != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                return null;
            }
            // The ARGB int the mirror's patch path expects packs R in bits 16..23. An R8G8B8A8 image's
            // bytes are R, G, B, A in that order, which a little-endian int reads as 0xAABBGGRR, so the
            // unpacking swaps R and B; a B8G8R8A8 image's little-endian int already is 0xAARRGGBB - the
            // same convention the presented-image dump's readback block uses - so no swap runs for it.
            int[] pixels = new int[width * height];
            // One bulk get, then a shift per pixel: the byte-at-a-time form did four memGetByte calls per pixel and was
            // the largest single cost in a JFR of the world window (16.4% of the client thread in this method alone,
            // found the same week the presented-image dump turned out to pay 284 ms for the same pattern).
            org.lwjgl.system.MemoryUtil.memIntBuffer(mapped.get(0), pixels.length).get(pixels);
            if (swapRedBlue) {
                for (int pixel = 0; pixel < pixels.length; pixel++) {
                    int rgba = pixels[pixel];
                    int r = rgba & 0xFF;
                    int g = (rgba >>> 8) & 0xFF;
                    int b = (rgba >>> 16) & 0xFF;
                    int a = (rgba >>> 24) & 0xFF;
                    pixels[pixel] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
            org.lwjgl.vulkan.VK10.vkUnmapMemory(this.host.context().device(), memory);
            // No row reversal, and the earlier comment here argued for one. The owned image is in GL texture order -
            // row 0 is the picture's bottom (VulkanSwapchain flips once at present) - and the copy above read memory
            // rows y..y+h, which *are* the GL order rows for that rectangle. GL writes framebuffer row (y+i) into
            // destination row (yoffset+i) and a mirror's row 0 is its texture's first row, so buffer row i already
            // belongs at destination row i: reversing put the destination upside down, which a mean cannot see and a
            // crop can.
            return pixels;
        } catch (RuntimeException | LinkageError error) {
            this.host.record("texture copy read failed: " + this.host.describe(error));
            return null;
        } finally {
            releaseOrQuarantine(buffer, memory, confirmed, "readback");
        }
    }
}
