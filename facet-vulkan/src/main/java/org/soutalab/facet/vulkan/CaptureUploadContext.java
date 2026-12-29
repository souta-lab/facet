package org.soutalab.facet.vulkan;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import org.soutalab.facet.core.DebugProps;

/**
 * The production {@link TextureUploadContext} (S3-b E4-b2, door ruling family 3): the capture
 * store's producers file uploads against this context, whose records are the seat-B owners
 * themselves - the registry's capture store for extents and captures, {@link NativeTextureBindings}
 * for the bound-name resolution, {@link PixelUnpackState} for the pixel unpack binding and byte
 * read, and {@link BufferStorageRecord} for buffer logical sizes.
 *
 * <p>Until E4-b2 the {@code GlsmFrontend} monolith implemented the context out of its own fields.
 * The bodies below are those implementations with the monolith's fields replaced by their seat
 * owners; the monolith keeps its own implementation for its tests until E4-c, but production
 * filing - the capture entry's dispatch and the hint doors - goes through this one.
 */
public final class CaptureUploadContext implements TextureUploadContext {

    private static final CaptureUploadContext CURRENT = new CaptureUploadContext();

    public static CaptureUploadContext current() {
        return CURRENT;
    }

    private static final boolean TARGET_FORMAT_CENSUS = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.targetFormatCensus");

    /**
     * Opt-in filing census for #1608 ({@code -Dfacet.debug.probes=facet.jm.filingCensus}): the producers in
     * {@link TextureCaptureStore} and {@code facet$refreshRawWrites} log, for 512x512-extent textures only, how an
     * upload's name was resolved, the level's upload serial after the filing, and why a refresh did or did not
     * fire. Bounded so an armed leg cannot flood the log the limiter protects.
     */
    static final boolean FILING_CENSUS = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.jm.filingCensus");

    private static final AtomicInteger FILING_CENSUS_LINES = new AtomicInteger(2048);
    private static final AtomicInteger FILING_SKIP_LINES = new AtomicInteger(2048);
    private static final AtomicInteger FILING_REFRESH_LINES = new AtomicInteger(2048);
    private static final AtomicInteger FILING_FALLBACK_LINES = new AtomicInteger(4096);

    /** {@return whether one more filing-census resolve/filed line may be printed} */
    static boolean filingCensusLine() {
        return FILING_CENSUS && FILING_CENSUS_LINES.getAndDecrement() > 0;
    }

    /** {@return whether one more filing-census announced-skip line may be printed} */
    static boolean filingSkipLine() {
        return FILING_CENSUS && FILING_SKIP_LINES.getAndDecrement() > 0;
    }

    /** {@return whether one more filing-census refresh line may be printed} */
    static boolean filingRefreshLine() {
        return FILING_CENSUS && FILING_REFRESH_LINES.getAndDecrement() > 0;
    }

    /** {@return whether one more filing-census fallback line may be printed} */
    static boolean filingFallbackLine() {
        return FILING_CENSUS && FILING_FALLBACK_LINES.getAndDecrement() > 0;
    }

    /**
     * The resolution {@link #uploadTargetName} performs, taken apart for the filing census:
     * {@code {perUnitBound, lastBound, resolved}}. Proxy targets resolve to {@code -target} with both binding
     * slots at -1, matching the early return in {@link #uploadTargetName}.
     */
    int[] filingResolution(int target) {
        if (target == 0x8063 || target == 0x8064 || target == 0x8070 || target == 0x851B) {
            return new int[] { -1, -1, -target };
        }
        int bound = NativeTextureBindings.current().boundTexture(target);
        int lastBound = NativeTextureBindings.current().lastBoundTexture();
        int resolved = bound < 0 ? lastBound : bound;
        return new int[] { bound, lastBound, resolved < 0 ? 0 : resolved };
    }

    private static final AtomicInteger DISPATCH_CENSUS_LINES = new AtomicInteger(8192);

    /**
     * The dispatch census for #1608 (q-1651), seated one layer above the filing census: the GL stub
     * dispatch ({@code FacetGllessHint.glTexSubImage2D} / {@code glTexImage2D}, which raw LWJGL calls are
     * rewritten into) prints every patch-sized (<=64x64) and whole-512x512 upload with the name the
     * capture entry will resolve, BEFORE the capture store is called. A watched tile whose updates never
     * appear here was never issued by the mod at all; one that appears here but not in FACET_FILING_RESOLVE
     * fell between dispatch and filing. Gated to patch/whole sizes so an armed leg cannot flood: the
     * population that discriminates (i) is exactly the 16x16 dirty-chunk patches and the 512x512
     * establishment writes. Armed by the same probe as the filing census.
     */
    public void facet$dispatchCensus(String seat, String op, int target, int level, int x, int y,
            int width, int height) {
        if (!FILING_CENSUS || !facet$dispatchGate(width, height)) {
            return;
        }
        if (width == 512 && height == 512) {
            BIND_CENSUS_WATCHED.add(filingResolution(target)[2]);
        }
        if (DISPATCH_CENSUS_LINES.getAndDecrement() <= 0) {
            return;
        }
        int[] resolution = filingResolution(target);
        System.out.println("[Facet] FACET_DISPATCH seat=" + seat + " op=" + op + " target=0x"
                + Integer.toHexString(target) + " level=" + level + " at=" + x + "," + y
                + " size=" + width + "x" + height + " bound=" + resolution[0]
                + " lastBound=" + resolution[1] + " resolved=" + resolution[2]);
    }

    /**
     * The GLSM-seat twin of {@link #facet$dispatchCensus}: uploads that arrive through
     * {@code GlStateManager}/{@code GLSMTextures} never pass the Hint dispatch, and their binding state
     * is the GLSM one, so the caller passes the name it resolved itself.
     */
    public static void facet$dispatchCensusBound(String seat, String op, int target, int level, int x,
            int y, int width, int height, int bound) {
        if (!FILING_CENSUS || !facet$dispatchGate(width, height)) {
            return;
        }
        if (width == 512 && height == 512) {
            BIND_CENSUS_WATCHED.add(bound);
        }
        if (DISPATCH_CENSUS_LINES.getAndDecrement() <= 0) {
            return;
        }
        System.out.println("[Facet] FACET_DISPATCH seat=" + seat + " op=" + op + " target=0x"
                + Integer.toHexString(target) + " level=" + level + " at=" + x + "," + y
                + " size=" + width + "x" + height + " bound=" + bound + " resolved=" + bound);
    }

    private static boolean facet$dispatchGate(int width, int height) {
        return (width <= 64 && height <= 64) || (width == 512 && height == 512);
    }

    /** Names established by a whole-512x512 dispatch, watched by the bind census below. */
    private static final java.util.Set<Integer> BIND_CENSUS_WATCHED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final AtomicInteger BIND_CENSUS_LINES = new AtomicInteger(8192);

    /**
     * The bind census for #1608 (q-1654), seated at the bind dispatch itself: q-1651 proved the
     * established tile's patches never reach the upload dispatch, so the next question is whether
     * the mod ever even binds the established name in a patch context. Every bind of a name that a
     * whole-512x512 dispatch established (the population the announcement creates) prints here,
     * from both the raw-LWJGL Hint seat and the GlStateManager seat. Sibling tiles established the
     * same way are the positive control: their names must appear, bound before each patch upload.
     * A watched name that is never bound after establishment was dropped by the mod's own tile
     * management; one that is bound but followed by no patch dispatch points inside the mod's
     * upload condition. Armed by the same probe as the filing census.
     */
    public static void facet$bindCensus(String seat, int target, int texture) {
        if (!FILING_CENSUS || texture <= 0 || !BIND_CENSUS_WATCHED.contains(texture)
                || BIND_CENSUS_LINES.getAndDecrement() <= 0) {
            return;
        }
        System.out.println("[Facet] FACET_BIND seat=" + seat + " target=0x"
                + Integer.toHexString(target) + " texture=" + texture);
        if ("gsm-mixin".equals(seat)) {
            facet$bindCallerCensus(texture);
        }
    }

    private static final AtomicInteger BIND_CALLER_CENSUS_LINES = new AtomicInteger(8192);

    /**
     * The caller census for #1608 (q-1656), seated on the bind census's gsm-mixin seat only:
     * q-1654 proved the established tile IS bound in a patch context (165 binds, all gsm-mixin)
     * yet no patch upload follows, while its siblings bind about twice as often and do upload.
     * The remaining discriminator is WHO binds each watched name: the mod's draw path (binding
     * a tile to render it) or its upload path (binding a tile to write dirty chunks into it).
     * Every watched gsm-mixin bind therefore also prints its caller signature - the first
     * non-infrastructure frames above the bind, with full class names so the mod's own packages
     * stay readable - and a leg can split the established tile's binds from the siblings' by
     * caller. The stack is only walked for watched names at this one seat, and the line budget
     * matches the bind census's own. Armed by the same probe as the filing census.
     */
    private static void facet$bindCallerCensus(int texture) {
        if (BIND_CALLER_CENSUS_LINES.getAndDecrement() <= 0) {
            return;
        }
        System.out.println("[Facet] FACET_BIND_CALLER seat=gsm-mixin texture=" + texture
                + " callers=[" + facet$bindCallerSignature(Thread.currentThread().getStackTrace()) + "]");
    }

    /**
     * The caller signature {@link #facet$bindCallerCensus} prints: up to six frames above the
     * bind, skipping the census's own frames, the mixin/GL infrastructure the bind arrives
     * through (Facet, SpongePowered, LWJGL, and the vanilla {@code GlStateManager} frame the
     * mixin replaces), formatted as {@code full.ClassName.method} joined by {@code " <- "}.
     * Line numbers are left out so repeated binds from one call site aggregate to one signature.
     */
    static String facet$bindCallerSignature(StackTraceElement[] stack) {
        StringBuilder callers = new StringBuilder();
        int taken = 0;
        for (StackTraceElement frame : stack) {
            String className = frame.getClassName();
            if (className.startsWith("org.soutalab.facet.") || className.startsWith("org.spongepowered.")
                    || className.startsWith("org.lwjgl.") || className.startsWith("java.lang.")
                    || className.equals("net.minecraft.client.renderer.GlStateManager")) {
                continue;
            }
            if (taken > 0) {
                callers.append(" <- ");
            }
            callers.append(className).append('.').append(frame.getMethodName());
            if (++taken >= 6) {
                break;
            }
        }
        return callers.toString();
    }

    /** Bounded: a run reports the first few large re-specifications and deletions. */
    private static final AtomicInteger RESPECIFIED_LINES = new AtomicInteger(8);
    private static final AtomicInteger DELETED_LINES = new AtomicInteger(8);

    /** Highest low-byte mip level written to the store, so the forget sweep avoids 256 probes. */
    private int maxRecordedTexLevel = -1;

    private int pboUploadLogs;
    private int pixelBufferRefusals;

    private CaptureUploadContext() {
    }

    private static TextureCaptureStore store() {
        return VulkanTextureRegistry.captureStore();
    }

    /** The shared record key: texture name in the high bits, level in the low byte. */
    public static long texLevelKey(int name, int level) {
        return ((long) name << 16) | (level & 0xFFL);
    }

    @Override
    public long putTexLevelKey(int name, int level) {
        int masked = level & 0xFF;
        if (masked > this.maxRecordedTexLevel) {
            this.maxRecordedTexLevel = masked;
        }
        return ((long) name << 16) | masked;
    }

    /**
     * The name an upload's records belong to: the texture bound to the target on the active unit, or {@code -target}
     * for a proxy target. Proxy uploads are how FML probes the maximum texture size - they bind to nothing and their
     * "pixels" are never a real image, so only an extent is recorded for them.
     */
    @Override
    public int uploadTargetName(int target) {
        // GL_PROXY_TEXTURE_1D/2D/3D/CUBE_MAP - uploads to these carry no pixels and bind to nothing.
        if (target == 0x8063 || target == 0x8064 || target == 0x8070 || target == 0x851B) {
            return -target;
        }
        int bound = NativeTextureBindings.current().boundTexture(target);
        if (bound < 0) {
            // The per-unit map is empty under GL-less, by design: GlStateManager.bindTexture skips the GL call when its
            // own cache already holds the binding, so no glBindTexture arrives for the unit a texture was first bound
            // on. The texture parameters and the texture copies already fall back to the last binding the state manager
            // named; an upload has the same need, and it is what gives the block atlas its pixels. Measured on the
            // 268-mod E2E pack: the 8192x8192 atlas is GL texture 353 and the registry logged
            // FACET_CAPTURE_MISS glTexture=353 level=0 "the stub captured no upload for this texture level" while
            // nglTexSubImage2D was called 41199 times in a single cohort run - the uploads went nowhere because the
            // unit map had no entry to file them under.
            bound = NativeTextureBindings.current().lastBoundTexture();
        }
        return bound < 0 ? 0 : bound;
    }

    /**
     * Records an uploaded extent under {@link #uploadTargetName}, which is what {@code glGetTexLevelParameter} answers
     * from. For an upload whose pixels the store cannot use, this record is all there is.
     */
    @Override
    public void recordExtent(int target, int level, int internal, int width, int height) {
        int name = uploadTargetName(target);
        if (name == 0) {
            return;
        }
        recordExtentForName(name, level, internal, width, height);
    }

    /** The extent record for a texture already named, as the DSA storage forms carry it. */
    public void recordExtentForName(int name, int level, int internal, int width, int height) {
        int[] previous = store().putTexLevel(name, level, putTexLevelKey(name, level), new int[] { width, height, internal });
        if (TARGET_FORMAT_CENSUS && level == 0 && internal != 0 && !isDepthInternalFormat(internal)) {
            store().noteTargetFormatRequest(internal);
        }
        if (level == 0 && previous != null && (previous[0] != width || previous[1] != height)
                && previous[0] * previous[1] >= 1024 * 1024 && RESPECIFIED_LINES.getAndDecrement() > 0) {
            // A large level re-specified at another size: the texture name was handed to something else (a mod that
            // deleted and re-generated it, or one that uploaded while it believed its own texture was bound). The
            // mirror under that name is then replaced, so this is the line that names who took a block atlas's name.
            StringBuilder callers = new StringBuilder();
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            for (int i = 2; i < stack.length && i < 14; i++) {
                callers.append(i == 2 ? "" : " <- ");
                appendSimpleClassName(callers, stack[i].getClassName());
                callers.append('.').append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
            }
            System.out.println("[Facet] FACET_TEXTURE_RESPECIFIED name=" + name + " " + previous[0] + "x"
                    + previous[1] + " -> " + width + "x" + height + " callers=[" + callers + "]");
        }
    }

    /**
     * Appends a class name with its package stripped, exactly as the
     * {@code replaceAll(".*\\.", "")} this replaced ruled: within each
     * line-terminator-separated segment (the regex dot never crosses one),
     * everything through the last dot drops, a segment with no dot keeps
     * whole, and the terminators themselves stay. Scanning the bounds and
     * appending in place avoids compiling that regex and copying the name
     * for every frame of a bounded diagnostic line.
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

    public static boolean isDepthInternalFormat(int internalFormat) {
        return switch (internalFormat) {
            case 0x1902, 0x81A5, 0x81A6, 0x81A7, 0x8CAC, 0x88F0, 0x8CAD, 0x84F9 -> true;
            default -> false;
        };
    }

    @Override
    public int pixelUnpackBuffer() {
        return PixelUnpackState.current().pixelUnpackBuffer();
    }

    @Override
    public void pixelUnpackBuffer(int buffer) {
        PixelUnpackState.current().pixelUnpackBuffer(buffer);
    }

    @Override
    public ByteBuffer pixelUnpackStorage() {
        return PixelUnpackState.current().storage(PixelUnpackState.current().pixelUnpackBuffer());
    }

    @Override
    public int unpackAlignment() {
        return PixelUnpackState.current().unpackAlignment();
    }

    @Override
    public int unpackRowLength() {
        return PixelUnpackState.current().unpackRowLength();
    }

    @Override
    public int unpackSkipPixels() {
        return PixelUnpackState.current().unpackSkipPixels();
    }

    @Override
    public int unpackSkipRows() {
        return PixelUnpackState.current().unpackSkipRows();
    }

    @Override
    public int logicalSizeOf(int bufferName, int capacity) {
        return BufferStorageRecord.current().logicalSizeOf(bufferName, capacity);
    }

    @Override
    public boolean countPboUploadLog() {
        if (this.pboUploadLogs < 8) {
            this.pboUploadLogs++;
            return true;
        }
        return false;
    }

    @Override
    public boolean countPixelBufferRefusal() {
        if (this.pixelBufferRefusals < 8) {
            this.pixelBufferRefusals++;
            return true;
        }
        return false;
    }

    @Override
    public void forgetTextureRecords(int name) {
        // The name's parameter record drops with it: a recycled name must not inherit its
        // predecessor's wrap/filter (the record's own javadoc gives the reasons, #389), nor its
        // extent records or captures.
        store().parameters().forget(name);
        int maxLevel = this.maxRecordedTexLevel;
        if (maxLevel < 0) {
            return;
        }
        if (!store().texLevels().isEmpty()) {
            for (int level = 0; level <= maxLevel; level++) {
                store().removeTexLevel(name, level, texLevelKey(name, level));
            }
        }
        store().forgetCaptures(name, maxLevel);
    }

    @Override
    public void deleteTextureRecords(int name) {
        NativeImageBindings.current().delete(name);
        if (name != 0) {
            Object backend = FacetBackends.current();
            if (backend instanceof VulkanBackendAdapter vulkan) {
                for (Integer fbo : FramebufferAttachmentTable.current().framebuffersWithColorTexture(name)) {
                    vulkan.facet$rawAttachmentTextureDeleted(fbo.intValue());
                }
                vulkan.facet$rawTextureDeleted(name);
            }
        }
        // Issue #6554: a deleted texture is no framebuffer's attachment any more - colour
        // slots (including MRT) and depth, in both directions. The table's delete notify
        // had no production caller, so a recycled name inherited a dead framebuffer's record.
        FramebufferAttachmentTable.current().textureDeleted(name);
        int[] level0 = store().texLevels().get(texLevelKey(name, 0));
        if (level0 != null && level0[0] * level0[1] >= 1024 * 1024 && DELETED_LINES.getAndDecrement() > 0) {
            StringBuilder callers = new StringBuilder();
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            for (int i = 2; i < stack.length && i < 14; i++) {
                callers.append(i == 2 ? "" : " <- ");
                appendSimpleClassName(callers, stack[i].getClassName());
                callers.append('.').append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
            }
            System.out.println("[Facet] FACET_TEXTURE_DELETED name=" + name + " " + level0[0] + "x" + level0[1]
                    + " callers=[" + callers + "]");
        }
        NativeTextureBindings.current().delete(name);
        // The "allocated without data" classification belongs to the deleted object (item 328, V-04): a
        // recycled name was read as render-target idiom it never declared when the raw route left it standing.
        GlsmNameLedger.current().removeNullAllocated(name);
        NativeTextureBindings.current().forgetBoundTexture(name);
        forgetTextureRecords(name);
    }

    // ---- texture copies and parameter records, ported from the monolith (E4-b2) --------------

    private int textureCopyRequests;
    private int copyImageServed;
    private static final java.util.Set<String> COPY_IMAGE_SHAPES = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private int copyImageRequests;
    private int depthCopiesSkipped;
    private static final java.util.Set<String> TEXTURE_COPY_SHAPES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Counts one skipped depth copy (the dispatch's copy-image depth branch). */
    public void noteDepthCopySkipped() { this.depthCopiesSkipped++; }
    /** {@return how many depth copies were skipped}. */
    public int depthCopiesSkipped() { return this.depthCopiesSkipped; }

    /** The texture a bound-target parameter call applies to, or -2 for a proxy target (record nothing). */
    private static int boundTextureForParameter(int target) {
        if ((target == 0x8063 || target == 0x8064 || target == 0x8070 || target == 0x851B)) {
            // A proxy target carries no image and binds to nothing; GL accepts the call and it means nothing.
            return -2;
        }
        int bound = NativeTextureBindings.current().boundTexture(target);
        if (bound < 0) {
            // Under GL-less the per-unit map is empty by design: the bind is rewritten before any trampoline sees it
            // (see facet$noteBoundTexture), so the record is asked for the name the manager last bound. Without this
            // the parameter was filed against texture 0 and the registry never saw a filter - measured as the blurred
            // item: it falls back to inferring LINEAR from the upload's shape when nothing is recorded.
            bound = NativeTextureBindings.current().lastBoundTexture();
        }
        return bound < 0 ? 0 : bound;
    }

    public void setTextureParameterBound(int target, int pname, int value, String site) {
        int bound = boundTextureForParameter(target);
        if (bound != -2) {
            VulkanTextureRegistry.captureStore().parameters().set(bound, pname, value, site);
        }
    }

    /** The float spelling of {@link #setTextureParameterBound}: fractional values survive unrounded. */
    public void setTextureParameterBoundFloat(int target, int pname, float value, String site) {
        int bound = boundTextureForParameter(target);
        if (bound != -2) {
            VulkanTextureRegistry.captureStore().parameters().setFloat(bound, pname, value, site);
        }
    }

    /** The vector spelling: {@code GL_TEXTURE_BORDER_COLOR} on the bound texture (#2760). */
    public void setTextureBorderColorBound(int target, float red, float green, float blue,
            float alpha, String site) {
        int bound = boundTextureForParameter(target);
        if (bound != -2) {
            VulkanTextureRegistry.captureStore().parameters()
                    .setBorderColor(bound, red, green, blue, alpha, site);
        }
    }

    public void noteTextureCopy(String name, int target, int level, int xoffset, int yoffset,
                                          int x, int y, int width, int height) {
        this.textureCopyRequests++;
        int dest = NativeTextureBindings.current().boundTexture(target);
        if (dest < 0) {
            // The per-unit map is empty under GL-less by design (the bind is rewritten before any trampoline sees it),
            // so the destination is asked for the name the manager last bound - the same fallback the texture
            // parameters use. Without it the copy was filed against texture 0 and the panorama stayed content-less.
            dest = NativeTextureBindings.current().lastBoundTexture();
        }
        int destName = dest < 0 ? 0 : dest;
        // The source side lives with the frame target, which owns the image the read framebuffer names: ask it for the
        // rectangle, and only a "served" answer skips the refusal below. Both copy entry points funnel through here, so
        // this one call covers glCopyTexImage2D and glCopyTexSubImage2D alike; a foreign framebuffer, a non-zero level
        // or a stalled device comes back as a reason and is printed on the same line as before.
        String servedFrom;
        try {
            Object backend = org.soutalab.facet.vulkan.FacetBackends.current();
            servedFrom = backend instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan
                    ? vulkan.facet$serveTextureCopy(destName, level, xoffset, yoffset, x, y, width, height,
                            FramebufferBindings.current().readFramebuffer())
                    : "refused-no-vulkan-backend";
        } catch (RuntimeException | LinkageError error) {
            servedFrom = "refused-serve-failed: " + error;
        }
        if ("served".equals(servedFrom)) {
            return;
        }
        String key = name + "/" + target + "/" + width + "x" + height + "/readFbo=" + FramebufferBindings.current().readFramebuffer();
        if (TEXTURE_COPY_SHAPES.size() < 8 && TEXTURE_COPY_SHAPES.add(key)) {
            System.out.println("[Facet] FACET_TEX_COPY " + name
                    + " target=0x" + Integer.toHexString(target) + " level=" + level
                    + " dest=" + destName
                    + " destOffset=" + xoffset + "," + yoffset
                    + " source=" + x + "," + y + " " + width + "x" + height
                    + " readFbo=" + FramebufferBindings.current().readFramebuffer() + " drawFbo=" + FramebufferBindings.current().drawFramebuffer()
                    + " servedFrom=" + servedFrom + " requests=" + this.textureCopyRequests
                    + " site=[" + callSite(8) + "]");
        }
    }

    public void copyImageSubData(int srcName, int srcTarget, int srcLevel, int srcX, int srcY, int srcZ,
            int dstName, int dstTarget, int dstLevel, int dstX, int dstY, int dstZ,
            int width, int height, int depth) {
        this.copyImageRequests++;
        String refusal = null;
        if (srcTarget != 0x0DE1 || dstTarget != 0x0DE1 || depth != 1 || srcZ != 0 || dstZ != 0
                || width <= 0 || height <= 0) {
            refusal = "refused-shape: srcTarget=0x" + Integer.toHexString(srcTarget)
                    + " dstTarget=0x" + Integer.toHexString(dstTarget)
                    + " depth=" + depth + " srcZ=" + srcZ + " dstZ=" + dstZ
                    + " size=" + width + "x" + height
                    + " (only a 2D level-to-level copy is served)";
        }
        TextureCaptureStore.TexCapture source = refusal == null
                ? VulkanTextureRegistry.captureStore().capture(srcName, srcLevel)
                : null;
        // A capture filed as a patch covers its level from the record's own (x, y), so the rectangle this copy
        // names in level coordinates is read at the level position minus the record's origin.
        int srcRecX = source == null ? 0 : srcX - source.x;
        int srcRecY = source == null ? 0 : srcY - source.y;
        if (refusal == null && (source == null || !source.gamePixels)) {
            refusal = "refused-source-unrecorded: src=" + srcName + " level=" + srcLevel
                    + " (the stub captured no game pixels for the source level)";
        } else if (refusal == null && (srcRecX < 0 || srcRecY < 0
                || srcRecX + width > source.width || srcRecY + height > source.height)) {
            refusal = "refused-source-outside: src=" + srcName + " level=" + srcLevel
                    + " rect=" + srcX + "," + srcY + " " + width + "x" + height
                    + " record=" + source.width + "x" + source.height + " at " + source.x + "," + source.y;
        }
        if (refusal != null) {
            String key = refusal.substring(0, refusal.indexOf(':')) + "/" + width + "x" + height;
            if (COPY_IMAGE_SHAPES.size() < 8 && COPY_IMAGE_SHAPES.add(key)) {
                System.out.println("[Facet] FACET_COPY_IMAGE glCopyImageSubData src=" + srcName
                        + " dst=" + dstName + " " + refusal + " requests=" + this.copyImageRequests
                        + " site=[" + callSite(8) + "]");
            }
            return;
        }
        // Snapshot the rectangle before filing it: the destination may be the source's own level, where GL
        // leaves an overlapping copy undefined - a snapshot at least makes it one whole older image rather
        // than a row-by-row smear.
        ByteBuffer patch = ByteBuffer.allocateDirect(width * height * 4);
        int rowBytes = width * 4;
        int sourceStride = source.width * 4;
        for (int row = 0; row < height; row++) {
            patch.put(row * rowBytes, source.data, (srcRecY + row) * sourceStride + srcRecX * 4, rowBytes);
        }
        // A patch the mirror has not consumed yet is a newer write to the source level than the record it
        // sits beside: where one overlaps the rectangle it wins, in the order the game wrote them.
        java.util.List<TextureCaptureStore.TexCapture> pending = VulkanTextureRegistry.captureStore().backlog(srcName, srcLevel);
        if (pending != null) {
            for (TextureCaptureStore.TexCapture newer : pending) {
                int ix0 = Math.max(srcX, newer.x);
                int iy0 = Math.max(srcY, newer.y);
                int ix1 = Math.min(srcX + width, newer.x + newer.width);
                int iy1 = Math.min(srcY + height, newer.y + newer.height);
                if (ix0 >= ix1 || iy0 >= iy1) {
                    continue;
                }
                int span = (ix1 - ix0) * 4;
                for (int row = iy0; row < iy1; row++) {
                    patch.put((row - srcY) * rowBytes + (ix0 - srcX) * 4, newer.data,
                            (row - newer.y) * newer.width * 4 + (ix0 - newer.x) * 4, span);
                }
            }
        }
        VulkanTextureRegistry.captureStore().fileTexturePatch(this, dstName, dstLevel, dstX, dstY, width, height, patch);
        this.copyImageServed++;
        if (this.copyImageServed == 1) {
            System.out.println("[Facet] FACET_COPY_IMAGE glCopyImageSubData src=" + srcName
                    + " level=" + srcLevel + " rect=" + srcX + "," + srcY + " " + width + "x" + height
                    + " -> dst=" + dstName + " level=" + dstLevel + " at=" + dstX + "," + dstY
                    + " servedFrom=captured-level requests=" + this.copyImageRequests
                    + " site=[" + callSite(8) + "]");
        }
    }

    /** Records one texture parameter on the named texture; see {@link TextureParameterRecord#set}. */
    public void setTextureParameter(int textureName, int pname, int value, String site) {
        VulkanTextureRegistry.captureStore().parameters().set(textureName, pname, value, site);
    }

    /** The float spelling of {@link #setTextureParameter}: fractional values survive unrounded. */
    public void setTextureParameterFloat(int textureName, int pname, float value, String site) {
        VulkanTextureRegistry.captureStore().parameters().setFloat(textureName, pname, value, site);
    }

    /** The vector spelling: {@code GL_TEXTURE_BORDER_COLOR} on the named texture (#2760). */
    public void setTextureBorderColor(int textureName, float red, float green, float blue,
            float alpha, String site) {
        VulkanTextureRegistry.captureStore().parameters()
                .setBorderColor(textureName, red, green, blue, alpha, site);
    }

    static String callSite(int limit) {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        StringBuilder frames = new StringBuilder();
        int taken = 0;
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (name.startsWith("org.soutalab.facet")
                    || name.startsWith("org.spongepowered") || name.contains("$facet$")) {
                continue;
            }
            if (taken > 0) {
                frames.append(" <- ");
            }
            frames.append(shortSiteName(name)).append('.').append(frame.getMethodName()).append(':')
                    .append(frame.getLineNumber());
            if (++taken >= limit) {
                break;
            }
        }
        return frames.toString();
    }

    private static String shortSiteName(String className) {
        String shortened = className;
        for (String prefix : new String[] { "org.lwjgl.opengl.", "org.lwjgl.util.", "org.lwjgl.", "org.lwjglx.",
                "net.minecraftforge.", "net.minecraft." }) {
            if (shortened.startsWith(prefix)) {
                shortened = shortened.substring(prefix.length());
            }
        }
        return shortened;
    }
}
