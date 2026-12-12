package org.soutalab.facet.vulkan;

import org.lwjgl.PointerBuffer;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.harness.HarnessConfig;
import org.soutalab.facet.vulkan.hal.SlabAllocator;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL13C.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;

/**
 * One Vulkan sampled image that mirrors a Minecraft OpenGL texture (block atlas, lightmap).
 * <p>
 * <b>Why a copy.</b> The GL textures are created and owned by Minecraft, and neither OpenGL nor its
 * {@code EXT_memory_object} extensions offer a way to export an existing texture's storage: the extension can only
 * import memory that was created elsewhere, not hand out the storage of a texture GL already allocated. The only
 * route is therefore to read the pixels back from GL and upload them into a Vulkan image of our own, exactly as
 * this class does. This is a per-refresh copy, not a zero-copy import: every upload costs a GPU to CPU readback of
 * the whole level and a CPU to GPU transfer, so it must only run when the texture content actually changed
 * (resource reload / texture atlas refresh), never per frame.
 * <p>
 * <b>Where the pixels come from when there is no GL context.</b> A GL-less boot has no texture storage to read:
 * {@code glGetTexImage} is answered by the stub and writes nothing, so the readback above would deliver uninitialized
 * memory and the mirror would sample noise. The pixels do exist on the CPU side, because the game hands them to GL
 * itself: the stub keeps the last upload per texture level, and {@link #uploadFromGlTexture} takes them from there.
 * They travel through the same copy, the same layout changes and the same flags as a readback, and a level the stub
 * never saw is not uploaded at all - the mirror keeps no content and says so through {@link #hasFullContent}
 * (see {@link #readCapturedLevel}). {@link #capturedUploadSummary} counts both outcomes.
 * <p>
 * <b>Which mip levels are updated, and what a sampler above level 0 must expect (audit N07).</b> The image holds a
 * full chain ({@link #mipLevelsFor}), and the sampler reads it with {@code mipmapMode LINEAR} and {@code maxLod 1.0},
 * so level 1 is reachable and is blended with level 0 at grazing angles. Two write paths exist and they give
 * different guarantees:
 * <ul>
 *   <li><b>Whole-image writes</b> ({@link #uploadFromImage}, {@link #uploadFromGlTexture}) write level 0 and then
 *       regenerate levels 1..N from it by blitting ({@code recordMipChain}), so every level holds content derived
 *       from the pixels that were just uploaded. No level is left behind.</li>
 *   <li><b>Region patches</b> ({@link #uploadPatchedLevels}) write exactly the levels the producer supplied, each at
 *       its own scaled region ({@code x >> level}, {@code width >> level}) - the same arithmetic
 *       {@code TextureUtil.uploadTextureMipmap} uses for OpenGL. A level the producer did not supply keeps the
 *       content it already had, which is exactly what the GL texture holds for the same level after the same call:
 *       OpenGL's {@code glTexSubImage2D} does not regenerate the chain either. That is a contract, not an accident,
 *       and {@link #mirrorLevelSummary()} plus the {@code FACET_MIRROR_PATCH} line report, per patch and in the
 *       run's census, how many levels were written, how deep the producer's own chain went, and whether any level
 *       the sampler can reach was left unwritten - so a reachable level is never stale silently.</li>
 * </ul>
 * A patch therefore does <em>not</em> regenerate the whole chain: the cheap correct path is the producer's own
 * per-level data, which is what Minecraft hands over for animated sprites.
 * <p>
 * <b>Layout invariant.</b> The image is in {@code VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL} at rest: it is put there
 * when it is created and again at the end of every upload, so a descriptor written by
 * {@code VulkanTerrainPipeline.bindTextures} is valid as soon as {@link #create} or {@link #uploadFromGlTexture}
 * returns.
 * <p>
 * <b>A shared image's layout is a submission fact, not a recording fact (audit N05).</b> The transitions
 * {@link #ensureSampledLayout} and {@link #ensureGeneralLayout} record are bound to the command buffer they are
 * recorded into, through the {@link #beginLayoutRecording(VkCommandBuffer)} /
 * {@link #commitLayoutRecording(VkCommandBuffer)} pair: the image's recorded layout changes only once the submission
 * that carries the barrier has been accepted by the queue. A recording that is abandoned - a refused submit, a
 * reset, a new recording started before the previous one was confirmed - rolls its transitions back, so the next
 * {@code ensure*} call re-records the barrier the dropped buffer never executed. Every wrapper that stands for the
 * same {@code VkImage} shares one layout fact, so a published image and any other wrapper of it cannot disagree.
 * <p>
 * <b>Threading.</b> All methods run on the render thread. {@link #uploadFromGlTexture} additionally requires the
 * current GL context (it issues GL calls). Because {@link #create} and a size-changing upload destroy device
 * objects, the caller must ensure no submitted frame is still reading the previous image when calling them; the
 * backend does this at texture refresh time, where the surrounding frame boundary already guarantees it.
 * <p>
 * <b>API surface used from the sibling classes in this package.</b>
 * <ul>
 *   <li>{@code VulkanContext.device()} - the {@code VkDevice} for every object created and for the memory mapping.</li>
 *   <li>{@code VulkanContext.physicalDevice()} - queried for format support, the maximum image dimension and memory
 *       types (the context does not expose memory type selection).</li>
 *   <li>{@code VulkanContext.beginCommands()} - a one-shot command buffer for the layout transitions and the copy.</li>
 *   <li>{@code VulkanContext.endCommands(VkCommandBuffer)} - submits that command buffer and waits for it. This
 *       class assumes the helper does not return before the work has completed; that is what makes the layout
 *       invariant and the staging buffer reuse safe.</li>
 * </ul>
 * {@code VulkanContext.queue()}, {@code queueFamilyIndex()} and {@code uploadToBuffer(...)} are deliberately unused:
 * the staging buffer is mapped here so the pixels can be copied without an intermediate Java array, and the image is
 * only ever used by the same queue family, so barriers use {@code VK_QUEUE_FAMILY_IGNORED} instead of an ownership
 * transfer.
 */
public final class VulkanGlTexture {
    /** How many FACET_UPLOAD_EXTENT lines this process has printed; bounded so a run's log stays readable. */
    private static int UPLOAD_EXTENT_LOGS;
    /** How many FACET_MIRROR_RECREATE lines this process has printed. */
    private static int RECREATE_LOGS;
    /**
     * How many {@code FACET_MIRROR_UPLOAD} lines this process has printed, and the bound.
     * <p>
     * The question the line answers is "which textures pay for the whole-record re-supply". The accept path's supply
     * part is 60% of its cost and it is 15.2 uploads a world frame on the shipped profile, but a count cannot say
     * whether those are a mod re-declaring a texture it did not change (a defect the stub's serial now suppresses) or
     * a small patch landing in a large record (a cost this class pays by re-copying the whole record). The two have
     * different repairs, so the census names the GL id, the level's extent, the record's extent and the backlog depth
     * for the first few uploads of a run.
     */
    private static int MIRROR_UPLOAD_LOGS;
    private static final int MIRROR_UPLOAD_LOG_LIMIT =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.vulkan.mirrorUploadLog", 24).intValue();

    /**
     * Per-call budgets for a budgeted backlog drain (item 20): the level-0 bytes and the patch count one
     * budgeted {@link #uploadFromGlTexture(int, int, boolean)} call may apply before it answers
     * "not drained yet". The establishment seat is the only budgeted caller: a stitch at startup files
     * every sprite upload as a backlog patch (37,713 in the recorded case), and applying them all in the
     * first terrain frame was the world-join spike - the drain now advances by these slices across the
     * pre-join and first world frames instead. At least one patch is always applied per call, so a single
     * patch larger than the byte budget cannot stall the drain.
     */
    private static final long BACKLOG_DRAIN_BUDGET_BYTES =
            org.soutalab.facet.core.FacetDebugFlags.probeLong("facet.vulkan.backlogDrainBytes", 8L << 20).longValue();
    private static final int BACKLOG_DRAIN_BUDGET_PATCHES =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.vulkan.backlogDrainPatches", 2048).intValue();

    /**
     * The mirror image format. R8G8B8A8_UNORM is what the GL readback is converted to (see
     * {@link #readGlLevel0}) and what the interop bootstrap already proved importable on both APIs.
     */
    private static final int IMAGE_FORMAT = VK_FORMAT_R8G8B8A8_UNORM;

    /** Number of mip levels of the current image; the OpenGL atlas is sampled with a mip chain. */
    private int mipLevels = 1;
    private int imageUploadsSkipped;
    /**
     * Bumped whenever this mirror's image and view are recreated (audit S12).
     * <p>
     * A driver may hand back the same view handle for a new view, so caches keyed on the handle alone can serve a
     * descriptor set built on a view that has been retired. The generation makes the key change even when the handle
     * does not.
     */
    private long generation;
    /**
     * Called inline, before the recreating call returns, whenever this mirror's view or sampler
     * handle is replaced in place - an image recreation, a sampler rebuild - so the owner of any
     * slot naming those handles (the registry's bindless array) rewrites it as part of the
     * recreation itself rather than at a seat a future recreation path could forget to call.
     * Installed by the registry when the mirror is filed under a GL name; {@code null} for a
     * mirror no registry owns (a published wrapper, a not-yet-filed creation), whose handles no
     * slot names. Render thread only, like every handle mutation here.
     */
    private Runnable facet$handlesChanged;

    /** Installs (or replaces, on adoption under a new name) the handle-replacement hook. */
    void facet$setHandlesChangedHook(Runnable hook) {
        this.facet$handlesChanged = hook;
    }

    /** Fires the handle-replacement hook; every seat that replaces the view or sampler calls this. */
    void facet$noteHandlesChanged() {
        Runnable hook = this.facet$handlesChanged;
        if (hook != null) {
            hook.run();
        }
    }
    /** GL's row order is bottom-up and Vulkan's is top-down, so the mirror has to flip. */
    private static final boolean FLIP_ROWS = false;
    private static final boolean SAMPLER_DIAGNOSTICS =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.textureDiagnostics");
    /**
     * Where the mirror-content dump writes, or {@code null} when it is off.
     * <p>
     * The question this answers is "what does the shader actually sample", which the source-side dump cannot: the pixels a
     * readback handed over and the pixels that ended up in the device image are two different facts, and a black frame can
     * come from either. One PNG per upload per level, plus one line of numbers per upload, so a run's log alone says
     * whether the readback was empty and whether the image that received it was empty too.
     */
    private static final String MIRROR_DUMP_DIR = System.getProperty("facet.vulkan.mirrorDump");
    /** The upload-time texture dump, read per upload before this change; both answer the same on every call. */
    private static final String TEXTURE_DUMP_DIR = HarnessConfig.string("dumpTextures", null);
    private static final boolean TEXTURE_DUMP_EVERY = HarnessConfig.bool("dumpTexturesEvery", false);
    /** GL names to dump; empty means every texture, which a per-frame light map would flood. */
    private static final String MIRROR_DUMP_IDS = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.mirrorDumpIds", "");
    /** Parsed once: it was split on every dumped upload because the property is a comma list. */
    private static final it.unimi.dsi.fastutil.ints.IntOpenHashSet MIRROR_DUMP_ID_SET = parseIds(MIRROR_DUMP_IDS);
    /** Dumps written so far, so a long run cannot fill the disk with the same 16x16 light map. */
    private static long mirrorDumpsWritten;
    /** Distinct images dumped; the dump runs inside the frame, so its cost has to stay out of the fixture's timing. */
    private static final long MIRROR_DUMP_LIMIT = 40;
    /** Dumps per image: the first upload and the one that follows a refresh, which is the pair worth comparing. */
    private static final int MIRROR_DUMPS_PER_OBJECT = 2;
    /**
     * The largest image the dump writes as a PNG. The frame-sized textures the immediate path mirrors are megabytes
     * each and encode slowly enough to change the frame being measured, so their numbers are logged and their pixels
     * are not written; the atlas is a quarter of a megapixel and stays inside this.
     */
    private static final int MIRROR_DUMP_MAX_PIXELS = 300000;

    /**
     * GL names whose mirrored pixels are replaced by a flat colour, as {@code id=AARRGGBB,id=AARRGGBB}.
     * <p>
     * The one question the frame cannot otherwise answer: whether a draw samples <em>this</em> image. The content of the
     * mirror is proven by the dump above, so if the terrain is still black while this image holds the atlas, either the
     * descriptor names another image or the black comes from what multiplies the sample. Painting the mirror magenta and
     * looking at the frame separates those two, which no amount of reading the code can.
     */
    private static final String MIRROR_POISON = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.mirrorPoison");

    /**
     * GL names whose mirror is filled with ONE flat colour, as {@code id=AARRGGBB,id=AARRGGBB}.
     * <p>
     * Not the same instrument as {@link #MIRROR_POISON}: that one is a per-texel checkerboard of the colour and its
     * inverse, which is what detects a degenerate texture mapping but also lets the sample land on the inverse -
     * and the inverse of white is black, so a light map poisoned that way can zero the whole shading term and hide the
     * answer. This one writes the same colour over every texel of level 0 (the mip chain is blitted from it, so every
     * level is flat too) and is sticky across every write path, which is what makes "does this draw sample that image"
     * a question with only two possible answers.
     */
    private static final String MIRROR_POISON_FLAT = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.mirrorPoisonFlat");

    /** {@return the one colour to fill this texture's mirror with, or 0 to write the real pixels}. */
    private static int flatPoisonFor(int glTextureId) {
        return FLAT_POISONS.get(glTextureId);
    }

    /** {@return the flat colour to write instead of this texture's pixels, or 0 to write the real ones}. */
    private static int poisonFor(int glTextureId) {
        return POISONS.get(glTextureId);
    }

    private static final it.unimi.dsi.fastutil.ints.Int2IntMap POISONS = parseColours(MIRROR_POISON);
    private static final it.unimi.dsi.fastutil.ints.Int2IntMap FLAT_POISONS = parseColours(MIRROR_POISON_FLAT);

    /** Parses {@code id=RRGGBB,id=...} once; this used to split the property on every upload. */
    private static it.unimi.dsi.fastutil.ints.Int2IntMap parseColours(String spec) {
        it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap colours = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        if (spec == null || spec.isEmpty()) {
            return colours;
        }
        for (String part : spec.split(",")) {
            int equals = part.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            try {
                colours.put(Integer.parseInt(part.substring(0, equals).trim()),
                        (int) Long.parseLong(part.substring(equals + 1).trim(), 16));
            } catch (NumberFormatException ignored) {
                // A malformed entry names no texture; the real pixels are written.
            }
        }
        return colours;
    }

    /** The flat colour the last upload of this object was told to write, or 0 for the real pixels. */
    private int poisonColour;

    /** The one colour this object's mirror is filled with, or 0 for the real pixels; sticky like {@link #poisonColour}. */
    private int flatPoisonColour;

    /** GL names whose mirror is filled with an x/y coordinate ramp instead of their pixels; see copyToImage. */
    private static final it.unimi.dsi.fastutil.ints.IntOpenHashSet encodeIds =
            parseIds(org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.mirrorEncode"));
    /** The GL name of this object's last upload, so the encoding rule can be applied to it. */
    private int encodeLabel = -1;

    /** Whether {@link AtlasWriteJournal} watches this image; set only by the journal itself. */
    private boolean writeJournal;

    /** Arms or disarms the atlas write journal for this image; called only by {@link AtlasWriteJournal}. */
    void facet$setWriteJournal(boolean on) {
        this.writeJournal = on;
    }

    /** Notes one pixel write in the atlas write journal when this image is the watched one. */
    private void journalNote(String site, int x, int y, int w, int h, int level) {
        if (this.writeJournal) {
            AtlasWriteJournal.note(this, site, x, y, w, h, level);
        }
    }

    /** {@return the GL texture name this mirror was last filled for}, or -1 before any fill. */
    public int glTextureName() {
        return this.encodeLabel;
    }

    /** Names the GL texture this mirror stands for, when it is filled by a path that does not pass the name. */
    public void noteGlTextureName(int glTextureId) {
        this.encodeLabel = glTextureId;
    }

    private static it.unimi.dsi.fastutil.ints.IntOpenHashSet parseIds(String spec) {
        it.unimi.dsi.fastutil.ints.IntOpenHashSet ids = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
        if (spec == null || spec.isEmpty()) {
            return ids;
        }
        for (String part : spec.split(",")) {
            try {
                ids.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // A malformed entry names no texture.
            }
        }
        return ids;
    }

    /**
     * The recorded layout of each mip level.
     * <p>
     * One field cannot describe a mipmapped atlas: the upload path leaves level 0 in a different layout from the levels a blit
     * chain produced, and a partial update that believes the whole image is being sampled cannot move level 0 at all. The
     * earlier attempts changed the tail barrier's range and broke exactly that agreement.
     */
    private int[] levelLayouts = new int[0];

    /** Scratch for the per-level staging offsets of one patch; refilled at the head of the call that uses it. */
    private long[] patchLevelOffsets = new long[4];
    /** Two-int scratches for the patch drain: filled by the stub call that is handed them, read immediately. */
    private final int[] patchOffsetScratch = new int[2];
    private final int[] mipExtentScratch = new int[2];
    /** One-element level array for the single-level patch calls; the consumer copies the pixels before returning. */
    private final java.nio.ByteBuffer[] singleSurfaceScratch = new java.nio.ByteBuffer[1];

    private java.nio.ByteBuffer[] singleSurface(java.nio.ByteBuffer pixels) {
        this.singleSurfaceScratch[0] = pixels;
        return this.singleSurfaceScratch;
    }
    /**
     * Whether this image has defined storage and can be sampled.
     * <p>
     * A full upload or a published image supplies the contents. A newly allocated, explicitly sized image may instead
     * be cleared before its first patch; its written regions then contain the supplied pixels and untouched regions zero.
     * This is readiness to sample, not a claim that every texel was supplied by the producer (audit A04).
     */
    private boolean fullContentArrived;
    /** The layout the image is actually in; barriers used to declare one the image was not in. */
    private int currentLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
    /** GPU blits recorded into this mirror (the copy path's native route; see blitRectangleFrom). */
    private int blitRectangles;
    /** Image generation last written by a recorded GPU blit; an initial clear must never erase that write. */
    private long lastBlitGeneration = Long.MIN_VALUE;
    /** Whether the sampler magnifies with NEAREST (block atlas) or LINEAR (light map). */
    private boolean nearestFilter;
    /** The source GL texture's wrap on each axis: {@code true} for GL_REPEAT, {@code false} for a clamp mode. */
    private boolean wrapRepeatU;
    private boolean wrapRepeatV;
    /**
     * Whether the min filter is NEAREST (with a linear mip mode) rather than LINEAR. Kept apart from
     * {@link #nearestFilter} (the magnification decision) because the record reports the two pnames separately and
     * vanilla's atlas is {@code GL_NEAREST} magnification with {@code GL_NEAREST_MIPMAP_LINEAR} minification.
     * Defaults to the caller's decision so a texture whose filters were never recorded behaves as before.
     */
    private boolean nearestMinFilter;
    /** Whether the recorded wrap parameters were consulted once; see {@link #confirmWrapFromRecord}. */
    private boolean wrapConfirmed;
    /**
     * The aspect a foreign wrapper's layout barriers name: colour for every published frame image, depth for a
     * published shadow depth image (the sampling-publication gap, SHADOW-NATIVE-DESIGN section 3.4). A colour
     * barrier recorded over a depth image is a validation error, and a depth image's uses - depth attachment
     * writes and fragment-shader reads - are not the uses the colour masks name, so the transition picks its
     * masks by this aspect.
     */
    private int foreignAspect = VK_IMAGE_ASPECT_COLOR_BIT;
    private boolean directGlAttachment;
    /**
     * Whether this wrapper's sampler compares against a reference value (hardware shadow filtering), taken from
     * the source GL texture's recorded {@code GL_TEXTURE_COMPARE_MODE} at publication. Only a depth wrapper is
     * ever created with this set.
     */
    private boolean samplerCompareEnable;
    /** The comparison the sampler applies when {@link #samplerCompareEnable} is set. */
    private int samplerCompareOp = VK_COMPARE_OP_NEVER;

    /** Hash of the last uploaded level 0, so an unchanged texture skips the copy (and its queue drain). */
    private long lastPixelHash;
    /** A hash describes content only after a full transfer has been accepted. Zero is a valid hash. */
    private boolean lastPixelHashValid;
    /**
     * The stub write serial the last upload under GL-less mirrored; see {@link #uploadFromGlTexture}. Real serials
     * start at 1 and the missing-record answer is {@link Long#MIN_VALUE}, so the -1 initial value keeps the first
     * call - and every call for a texture the stub has never seen - on the old read-and-hash path.
     */
    private long lastUploadSerial = -1L;
    /**
     * Final-form Step 3 (dirty lightmap gate): the capture store's filed content hash of the light map
     * content this mirror was last committed from. The light map's DynamicTexture files a fresh write every
     * frame, so its serial moves every frame and the serial skip above never fires for it; the whole-record
     * path then pays a level read and a pixel hash to discover the bytes did not change. The filed hash is
     * the store's own fold of the filed write sequence, so comparing it answers the same question before
     * the read. {@link Long#MIN_VALUE} until a light map upload commits under the probe.
     */
    private long lastLightmapFiledHash = Long.MIN_VALUE;
    /** Filed hash read at the head of the current upload call, committed when the upload lands. */
    private long pendingLightmapFiledHash = Long.MIN_VALUE;

    /**
     * {@return whether this image already holds the level content the stub's serial names}.
     * <p>
     * The same question {@link #uploadFromGlTexture} asks at its head, offered to the caller that would otherwise
     * make the call to have it answered. A caller that can ask it first saves the whole call - the breadcrumb, the
     * clock read, the ownership check, the two poison lookups, the serial lookup and the census update under the
     * class lock - for a name it already knows is current. {@link Long#MIN_VALUE} (no record at all) is never
     * "current": the upload has to run to discover that, and the caller's own deferral decides what to do with it.
     * <p>
     * The announced path ({@link #uploadFromImage}) deliberately stores -1 here, so a mirror filled by an
     * announcement never answers true for a captured serial it did not take.
     */
    boolean facet$holdsSerial(long serial) {
        return serial != Long.MIN_VALUE && serial == this.lastUploadSerial;
    }

    /**
     * Per-level write provenance, which is what makes "which levels did this write touch" a number rather than a
     * reading of the code (audit N07).
     * <p>
     * {@link #levelWrites} counts the writes each level received and {@link #levelLastWrite} is the value of
     * {@link #writeSerial} at the last of them. {@link #levelZeroWriteSerial} is the serial of the newest write that
     * touched level 0 - a patch or a whole-image upload - so a level whose last write is older than that does not
     * contain the newest level-0 content and the mirror dump prints it as behind. Levels above a patch's supplied
     * depth are expected to be behind, because OpenGL leaves them exactly the same way; this is the field that says so
     * instead of leaving it implicit.
     */
    private long[] levelWrites = new long[0];
    private long[] levelLastWrite = new long[0];
    /**
     * The deepest mip level a producer's own patch has written into this image, 0 when only level 0 has arrived.
     * <p>
     * This is the level the sampler may reach: the levels above it are either the game's own data (a patch carried them)
     * or the generated chain of a whole-image write, and only the former justifies a deeper clamp. It is what
     * {@link #uploadPatchedLevels} hands to {@link #setSamplerReach} once the level-0 coverage is complete.
     */
    private int deepestOwnLevel;
    /**
     * Whether any level above a patch producer's depth holds defined content for this image: a chain
     * generated here by the whole-image blit ({@link #recordMipChain}), or producer levels applied
     * through a reach-setting path ({@link #setSamplerReach}). Reset with the other content facts when
     * the image is recreated or destroyed. A mirror filled only by patches has this false, which is what
     * keeps the default sampler reach - justified in its own comment by a generated chain - from
     * governing content no chain was ever generated for.
     */
    private boolean mipChainDefined;
    /**
     * Which levels a DirectGL guest wrote directly, one flag per level, through
     * {@link #uploadGuestMipLevel} (BH11-5). The patch path's provenance cannot
     * answer for these writes - a guest glTexImage2D at level 3 is not a patch,
     * and the whole-image bookkeeping a single-level copy lands would claim
     * levels it never touched - so the sampler-reach decision for guest levels
     * reads this array instead: reach follows the contiguous guest prefix, and
     * only once level 0's coverage is complete.
     */
    private boolean[] guestLevelWritten = new boolean[0];
    /**
     * The guest's GL_TEXTURE_MAX_LEVEL as the converter forwarded it, or -1 when
     * it never set one. Caps the reach {@link #uploadGuestMipLevel} raises to;
     * the sampler's reach only ever rises, so a cap that arrives after a raise
     * cannot lower it again - the same one-way shape the rest of this class
     * keeps for reach.
     */
    private int guestMaxLevelCap = -1;
    private int guestLevelRefusalLogs;
    /**
     * Which tiles of level 0 have been written, so a tiled upload counts as a full initialization.
     *
     * <p>Measured in the 268-mod E2E pack: its block atlas is 8192x8192 (the pack's resource pack plus every mod's
     * textures) and arrives as a sequence of {@code glTexSubImage2D} patches, each smaller than the image - so the
     * single-patch test below ("x == 0 &amp;&amp; y == 0 &amp;&amp; the patch covers the image") never held, the mirror stayed
     * marked incomplete, and the terrain rendered black because the tiles that did arrive were mixed with ones the
     * renderer would not sample. The cohort's 2048x2048 atlas arrives whole, which is why this never showed there.
     *
     * <p>A tile is {@link #COVERAGE_TILE} texels square and the bitmap costs one bit per tile: 16 KB for 8192x8192 at
     * the 64-texel tile below, against the 256 MB the image itself occupies. Reset whenever the image is recreated, so
     * a resize cannot inherit another size's coverage.
     */
    private java.util.BitSet level0Coverage;
    private int coverageWidth;
    private int coverageHeight;
    /** Texels per coverage tile. Coarse on purpose: the question is "was every region written", not how often. */
    private static final int COVERAGE_TILE = 64;
    private long levelZeroWriteSerial;
    private long writeSerial;

    /**
     * Levels a patch left unwritten because the producer supplied no data for them, counted only where the producer's
     * own chain ended - see {@link #mirrorLevelSummary()}.
     */
    private static long patchLevelsBeyondProducerChain;
    private static long patchLevelsWritten;
    private static final long[] PATCH_LEVEL_HISTOGRAM = new long[12];

    /**
     * The {@code maxLod} a mirror's sampler is created with when nothing better is known.
     * <p>
     * Measured law, five configurations against the same GL reference: 1.0 gives 0.21-0.28% and the full chain's
     * highest level (8 or 9) gives 8.77-8.82%, so this is the conservative default for a mirror whose levels above 1
     * were generated here rather than written by the game (see {@link #samplerMaxLod}).
     */
    private static final int SAMPLER_MAX_LOD_DEFAULT = 1;

    /** {@code GL_TEXTURE_MAX_LEVEL}: the deepest level the GL texture has, which the stub records. */
    private static final int GL_TEXTURE_MAX_LEVEL = 0x813D;

    /**
     * The highest mip level <em>this mirror's</em> sampler may read, which is the {@code maxLod} it is created with.
     * <p>
     * The global clamp of one level was wrong for a texture the game itself gives a deeper chain: Minecraft's atlas is
     * allocated with {@code GL_TEXTURE_MAX_LEVEL}/{@code GL_TEXTURE_MAX_LOD} 4 ({@code TextureUtil:215/:217},
     * {@code TextureMap:225}) and its levels 0..4 are the game's own per-sprite averages, while this class regenerated
     * levels above 0 with a whole-image blit that averages across sprite borders. The reach is therefore a property of
     * the content:
     * <ul>
     *   <li>a mirror filled from the game's own per-level surfaces ({@link #uploadCapturedLevels}) carries the levels
     *       the game wrote, so it may read exactly those - the deepest one, which is what the game's own sampler
     *       reaches;</li>
     *   <li>a mirror whose chain was generated here keeps {@link #SAMPLER_MAX_LOD_DEFAULT}, because a deeper read
     *       would sample averages no producer wrote (measured at 8.77% against 0.21-0.28%).</li>
     *   <li>a mirror filled only by patches holds no level above the producer's depth and no generated
     *       chain, so neither basis above applies to it: when its level-0 coverage completes, its reach
     *       is set to the producer's depth (see {@link #lowerReachToPatchDepth}).</li>
     * </ul>
     * {@code GL_TEXTURE_MAX_LEVEL} is the ceiling when a GL context exists; under the stub the parameter is not
     * recorded, so the deepest captured level is the whole answer there.
     */
    private int samplerMaxLod = SAMPLER_MAX_LOD_DEFAULT;
    /**
     * BH-23: the mipmap mode the recorded GL minification filter asks for.
     * <p>
     * The sampler used to be built with {@code VK_SAMPLER_MIPMAP_MODE_LINEAR} unconditionally, which is right for the
     * block atlas (GL_NEAREST_MIPMAP_LINEAR) but not for the {@code *_MIPMAP_NEAREST} filters, where GL picks one mip
     * level instead of blending two. The filter is only read from the record; with nothing recorded the previous
     * behaviour (LINEAR) stands, so a texture whose parameters the stub never saw is unchanged. The min filter's other
     * meaning - GL_NEAREST/GL_LINEAR sample level 0 only - is turned into a maxLod of 0 in
     * {@link #confirmSamplerStateFromRecord}: the title-screen panorama faces (GL_NEAREST) and its 256x256 viewport
     * texture (GL_LINEAR) kept the default reach of 1, so their generated mip 1 was blended in where GL reads level 0
     * only, and the menu background came out darker, desaturated and blurrier than vanilla (2026-12-11).
     */
    private boolean mipmapNearest;
    /** Whether the current reach of 0 was forced by a non-mipmap min filter, so a later mipmap filter restores it. */
    private boolean reachForcedByMinFilter;
    /**
     * BH-32: the anisotropy this texture's sampler is asked for - the value the game recorded in
     * {@code GL_TEXTURE_MAX_ANISOTROPY_EXT}, read by {@link #confirmSamplerStateFromRecord} like
     * the filters and wrap above. GL's initial value is 1.0 (no anisotropic filtering), which is
     * also what every sampler here was built with while the parameter went unread, so a texture
     * whose parameter was never recorded keeps exactly its historical sampler. The raw request
     * is kept, not the resolved value: the resolution depends on the device (feature and limit),
     * and {@link SamplerAnisotropy#resolve} is applied where the sampler is built.
     */
    private float samplerAnisotropy = SamplerAnisotropy.DISABLED;
    /** How many sampler builds enabled anisotropy, so the census can show the wiring is live. */
    private static final java.util.concurrent.atomic.AtomicLong SAMPLER_ANISOTROPY_ENABLED =
            new java.util.concurrent.atomic.AtomicLong();
    /** Whether the wanted-but-unsupported line has been printed yet; the count itself is the census. */
    private static final java.util.concurrent.atomic.AtomicBoolean ANISOTROPY_UNSUPPORTED_NOTED =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** How many samplers took their minification from the record, and how many used a nearest mipmap mode. */
    private static final java.util.concurrent.atomic.AtomicLong SAMPLER_MIN_FROM_RECORD =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SAMPLER_MIPMAP_NEAREST =
            new java.util.concurrent.atomic.AtomicLong();

    /** {@return BH-23's census: minification filters that came from the record, and nearest mipmap modes}. */
    public static String samplerFilterCensus() {
        return "minFromRecord=" + SAMPLER_MIN_FROM_RECORD.get() + " mipmapNearest=" + SAMPLER_MIPMAP_NEAREST.get()
                + " anisotropyEnabled=" + SAMPLER_ANISOTROPY_ENABLED.get()
                + " anisotropyUnsupported=" + SamplerAnisotropy.wantedButUnsupported();
    }
    /** The highest reach any sampler in this process was created with, so the census reports what was built. */
    private static int samplerReachObserved = SAMPLER_MAX_LOD_DEFAULT;

    private static final int BYTES_PER_PIXEL = 4;

    /**
     * The shader stages that may sample the mirrored image. Both are listed because the descriptor set layout
     * declares the samplers for vertex and fragment use, and an image barrier has to cover every stage that reads
     * the image; naming a stage that never samples it is harmless.
     */
    private static final int SAMPLING_STAGES =
            VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;

    /**
     * The stages and accesses a shared (foreign) image is known to be used by, on both sides of the handshake.
     * <p>
     * The owner's window into the image is not visible here - the off-target colour image is cleared by a transfer,
     * drawn into as a colour attachment and sampled or written by the post chain's fragment shaders - so the barrier
     * that moves it names all of them. Both masks are the same set because either direction can follow any of those
     * uses. Every access flag below is supported by at least one of the named stages, which is what validation
     * checks (VUID-VkImageMemoryBarrier-srcAccessMask-02815 and its destination twin).
     */
    private static final int WORKING_STAGES = VK_PIPELINE_STAGE_TRANSFER_BIT
            | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
    private static final int WORKING_ACCESS = VK_ACCESS_TRANSFER_WRITE_BIT
            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;

    /**
     * The depth twin of {@link #WORKING_STAGES} / {@link #WORKING_ACCESS}: a published depth image is written by
     * the shadow pass's depth attachment (the fragment-tests stages) and read by deferred fragment shaders, so
     * those are the stages and accesses its handshake names. Kept apart from the colour set because validation
     * checks each access flag against the stages named (VUID-VkImageMemoryBarrier-srcAccessMask-02815).
     */
    private static final int DEPTH_WORKING_STAGES = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
            | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int DEPTH_WORKING_ACCESS = VK_ACCESS_SHADER_READ_BIT
            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;

    /** Layout handshakes recorded and skipped for shared images, so a run says whether the caller's calls arrived. */
    private static long foreignLayoutTransitions;
    /** Monotonic epoch incremented on every foreign layout recording, commit, abandon, declare, or release (prodscan18). */
    private static volatile long foreignLayoutEpoch;
    private static long foreignLayoutSkips;
    /**
     * Skips answered from the shared fact alone, without reading the ledger.
     * <p>
     * Counted apart from {@link #foreignLayoutSkips} because the two say different things: a ledger skip means the
     * image was already in the layout in this recording, a fast skip means nothing had asked for another layout at
     * all. The published-name walk is the caller that reaches this hundreds of times a frame.
     */
    private static long foreignLayoutFastSkips;
    /** Recordings whose submission was accepted, and recordings that were dropped with their transitions rolled back. */
    private static long foreignLayoutCommits;
    private static long foreignLayoutAbandons;
    private static long foreignLayoutDroppedTransitions;
    /**
     * Transitions recorded with no submission token open for their command buffer.
     * <p>
     * The pre-N05 fallback: nothing can confirm such a recording, so the fact is taken as soon as the barrier is
     * recorded. A run that reports this above zero is running without the token binding, which is exactly the state
     * the audit describes - the number is what says whether the fix is in effect.
     */
    private static long foreignLayoutUnbound;
    /** Wrappers of one image that declared a layout contradicting the shared fact; the recorded handshake wins. */
    private static long foreignLayoutDeclaredMismatches;
    /**
     * How many handshake lines a run prints. The order matters more than the count: a hand-back recorded after the
     * chain's forward transition and before the pass that samples the image is exactly the sequence that leaves a
     * sampled image in GENERAL, and it is visible only as lines in sequence. Bounded so a per-frame handshake cannot
     * flood a log, with a periodic line afterwards so a long run still shows the counters.
     */
    private static final int SHARED_LAYOUT_LOGS = 24;
    private static final int SHARED_LAYOUT_PERIODIC = 200;
    private static int sharedLayoutLogs;

    /**
     * One foreign image's layout fact, shared by every wrapper that stands for that image (audit N05).
     * <p>
     * {@link #confirmed} is the layout the image is in as far as accepted submissions go: a transition recorded into
     * a command buffer does not change it, only {@link #commitLayoutRecording(VkCommandBuffer)} does. That is the
     * whole point - the wrapper used to move this fact at recording time, so a barrier that was recorded and then
     * dropped with its command buffer made the next {@code ensure*} skip a transition the image still needed.
     */
    static final class ForeignLayoutState {
        final long image;
        /** Wrappers naming this image; the fact is dropped when the last of them is deleted. */
        int wrappers;
        int confirmed;
        /**
         * How many open recordings hold a pending transition for this image.
         * <p>
         * This is what makes {@link #confirmed} the whole truth: while it is zero, no recording has asked for a layout
         * the image is not in yet, so a caller that wants {@code confirmed} can answer without reading the ledger. It
         * is maintained under the class monitor by the three methods that create and retire pending entries
         * ({@link #noteForeignTransition}, {@link #commitLayoutRecording}, {@link #abandonLayoutRecording}) and read
         * without it by {@link #facet$layoutSettled}, which is why it is volatile: the render thread is the only
         * writer, and a reader that saw a stale zero would skip a barrier the image still needs.
         */
        volatile int openPending;

        ForeignLayoutState(long image, int confirmed) {
            this.image = image;
            this.confirmed = confirmed;
        }
    }

    private static final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<ForeignLayoutState> FOREIGN_STATES =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<ForeignLayoutState>();

    /**
     * The transitions recorded into one command buffer and not yet accepted by the queue.
     * <p>
     * A recording is one command-buffer recording session: {@link #beginLayoutRecording(VkCommandBuffer)} opens it,
     * {@link #commitLayoutRecording(VkCommandBuffer)} makes its transitions fact, and abandoning it - explicitly, or
     * implicitly when the next recording opens on the same handle - drops them. Within a recording, a second
     * transition for the same image chains from the first one's target ({@link #pending}), which is valid because
     * both barriers execute in the same submission, in order.
     */
    private static final class LayoutRecording {
        final long commandBuffer;
        final long id;
        /**
         * Per image: {@code {oldLayout, newLayout}} of the last transition recorded for it, where {@code oldLayout} is
         * the layout the image is in at the start of the recording and {@code newLayout} the layout the recording
         * leaves it in. {@code newLayout} is what a later transition in the same recording must name as its
         * {@code oldLayout}.
         */
        final it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<int[]> pending =
                new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<int[]>();
        /** True for the fallback recording opened when the caller never declared one; see {@link #foreignLayoutUnbound}. */
        final boolean unbound;

        LayoutRecording(long commandBuffer, long id, boolean unbound) {
            this.commandBuffer = commandBuffer;
            this.id = id;
            this.unbound = unbound;
        }
    }

    private static final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<LayoutRecording> RECORDINGS =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<LayoutRecording>();
    private static long layoutRecordingIds;

    /** {@return one line with the shared-image layout handshake counters}, for the run's report. */
    public static String foreignLayoutSummary() {
        synchronized (VulkanGlTexture.class) {
            return "transitions=" + foreignLayoutTransitions + " skips=" + foreignLayoutSkips
                    + " fastSkips=" + foreignLayoutFastSkips
                    + " commits=" + foreignLayoutCommits + " abandons=" + foreignLayoutAbandons
                    + " dropped=" + foreignLayoutDroppedTransitions + " open=" + RECORDINGS.size()
                    + " unbound=" + foreignLayoutUnbound + " declaredMismatches=" + foreignLayoutDeclaredMismatches;
        }
    }

    /**
     * Opens a layout recording for a command buffer, so the transitions recorded into it become fact only when the
     * submission that carries them is accepted (audit N05).
     * <p>
     * Call this from the recording entry point of the command buffer the handshake is recorded into, and
     * {@link #commitLayoutRecording(VkCommandBuffer)} once {@code vkQueueSubmit} has returned success. A recording
     * that is abandoned rather than committed - the submit was refused, the buffer was reset, or the next recording
     * opened first - drops its transitions, and the next {@link #ensureSampledLayout} or
     * {@link #ensureGeneralLayout} re-records the barrier that never executed.
     * <p>
     * Opening a recording on a handle that already has an uncommitted one abandons the previous one, counted as
     * {@code abandons} in {@link #foreignLayoutSummary()}. It is safe to call this per frame, and it is the only way
     * the wrapper can distinguish "the previous submission carried my barrier" from "the previous recording was
     * thrown away": both leave the same command buffer handle behind.
     */
    public static void beginLayoutRecording(VkCommandBuffer commandBuffer) {
        if (commandBuffer == null || commandBuffer.address() == 0L) {
            throw new IllegalArgumentException("A layout recording needs a live command buffer");
        }
        beginLayoutRecording(commandBuffer.address(), "frame recording");
    }

    /**
     * Device-free form of {@link #beginLayoutRecording(VkCommandBuffer)}, so the rollback rule can be exercised
     * without a GPU.
     *
     * @param commandBuffer the command buffer address the recording belongs to
     * @param label         what opened the recording, printed by the abandon line
     */
    static void beginLayoutRecording(long commandBuffer, String label) {
        synchronized (VulkanGlTexture.class) {
            LayoutRecording previous = RECORDINGS.remove(commandBuffer);
            if (previous != null && !previous.pending.isEmpty()) {
                // The previous recording was never confirmed. Its barriers may never have executed, so its
                // transitions are dropped and the layouts stay where the last accepted submission left them.
                foreignLayoutDroppedTransitions += previous.pending.size();
                foreignLayoutAbandons++;
                foreignLayoutEpoch++;
                // The dropped barriers leave no pending transition behind, so the images they named may trust the
                // shared fact again (see ForeignLayoutState.openPending).
                for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<int[]> entry
                        : previous.pending.long2ObjectEntrySet()) {
                    ForeignLayoutState state = FOREIGN_STATES.get(entry.getLongKey());
                    if (state != null && state.openPending > 0) {
                        state.openPending--;
                    }
                }
                System.out.println("[Facet] FACET_SHARED_LAYOUT_ABANDON cmd=0x" + Long.toHexString(commandBuffer)
                        + " token=" + previous.id + " dropped=" + previous.pending.size()
                        + " reason=[a new recording began before this one was confirmed: " + label + "]"
                        + " abandons=" + foreignLayoutAbandons);
            }
            RECORDINGS.put(commandBuffer,
                    new LayoutRecording(commandBuffer, ++layoutRecordingIds, false));
        }
    }

    /**
     * Makes every transition recorded into this command buffer fact: the submission that carries them was accepted by
     * the queue.
     * <p>
     * Call this immediately after {@code vkQueueSubmit} returned success - not before it, and not for a recovery
     * submission that re-records the buffer, because the transitions were in the recording that was discarded.
     */
    public static void commitLayoutRecording(VkCommandBuffer commandBuffer) {
        if (commandBuffer != null) {
            commitLayoutRecording(commandBuffer.address());
        }
    }

    /** Device-free form of {@link #commitLayoutRecording(VkCommandBuffer)}, so the ledger can be tested without a GPU. */
    static void commitLayoutRecording(long address) {
        if (address == 0L) {
            return;
        }
        synchronized (VulkanGlTexture.class) {
            LayoutRecording recording = RECORDINGS.remove(address);
            if (recording == null) {
                return;
            }
            int applied = 0;
            for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<int[]> entry
                    : recording.pending.long2ObjectEntrySet()) {
                ForeignLayoutState state = FOREIGN_STATES.get(entry.getLongKey());
                if (state == null) {
                    // The last wrapper of this image was deleted between recording and commit; the image is retired,
                    // so there is no fact left to move.
                    continue;
                }
                state.confirmed = entry.getValue()[1];
                if (state.openPending > 0) {
                    state.openPending--;
                }
                applied++;
            }
            foreignLayoutCommits++;
            if (applied > 0) {
                foreignLayoutEpoch++;
            }
            if (applied > 0 && (sharedLayoutLogs < SHARED_LAYOUT_LOGS
                    || foreignLayoutCommits % SHARED_LAYOUT_PERIODIC == 0)) {
                sharedLayoutLogs++;
                System.out.println("[Facet] FACET_SHARED_LAYOUT_COMMIT cmd=0x" + Long.toHexString(address)
                        + " token=" + recording.id + " applied=" + applied + " commits=" + foreignLayoutCommits);
            }
        }
    }

    /**
     * Drops the transitions recorded into a command buffer without applying them, because the submission that would
     * have carried them was refused or its recording thrown away. The reason is printed once so a failed run says
     * which path abandoned the recording.
     */
    public static void abandonLayoutRecording(VkCommandBuffer commandBuffer, String reason) {
        if (commandBuffer != null) {
            abandonLayoutRecording(commandBuffer.address(), reason);
        }
    }

    /** Device-free form of {@link #abandonLayoutRecording(VkCommandBuffer, String)}. */
    static void abandonLayoutRecording(long address, String reason) {
        if (address == 0L) {
            return;
        }
        synchronized (VulkanGlTexture.class) {
            LayoutRecording recording = RECORDINGS.remove(address);
            if (recording == null) {
                return;
            }
            foreignLayoutAbandons++;
            if (!recording.pending.isEmpty()) {
                foreignLayoutDroppedTransitions += recording.pending.size();
                foreignLayoutEpoch++;
                // The dropped barriers never execute, so the images they named have no pending transition left: the
                // fast path in transitionForeignLayout may trust `confirmed` for them again.
                for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<int[]> entry
                        : recording.pending.long2ObjectEntrySet()) {
                    ForeignLayoutState state = FOREIGN_STATES.get(entry.getLongKey());
                    if (state != null && state.openPending > 0) {
                        state.openPending--;
                    }
                }
            }
            System.out.println("[Facet] FACET_SHARED_LAYOUT_ABANDON cmd=0x" + Long.toHexString(address)
                    + " token=" + recording.id + " dropped=" + recording.pending.size()
                    + " reason=[" + reason + "] abandons=" + foreignLayoutAbandons);
        }
    }

    /**
     * Declares the layout a foreign image is in and returns the fact all its wrappers share.
     * <p>
     * The first wrapper of an image establishes the fact from the owner's declaration. A later wrapper of the same
     * image does not get a second, private belief: it shares this one, and a declaration that contradicts it is
     * counted and printed rather than silently adopted, because two wrappers disagreeing about their barrier's
     * {@code oldLayout} is the class of fault this exists to remove. Only the recorded handshake moves the fact.
     */
    static ForeignLayoutState declareForeignImage(long image, int declaredLayout) {
        synchronized (VulkanGlTexture.class) {
            long key = image;
            ForeignLayoutState state = FOREIGN_STATES.get(key);
            if (state == null) {
                state = new ForeignLayoutState(image, declaredLayout);
                // A handle can be reused once the image it named was destroyed, and a recording opened before this
                // declaration may still hold a pending transition for that handle. Counting those here keeps
                // openPending exact, so the fast path in transitionForeignLayout cannot skip a barrier the ledger
                // would record. Only the first declaration of an image pays for the scan.
                for (LayoutRecording recording : RECORDINGS.values()) {
                    if (recording.pending.containsKey(key)) {
                        state.openPending++;
                    }
                }
                FOREIGN_STATES.put(key, state);
                foreignLayoutEpoch++;
            } else if (state.confirmed != declaredLayout) {
                foreignLayoutDeclaredMismatches++;
                if (foreignLayoutDeclaredMismatches <= 4) {
                    System.out.println("[Facet] FACET_SHARED_LAYOUT_DECLARED image=0x" + Long.toHexString(image)
                            + " declared=" + layoutName(declaredLayout) + " known=" + layoutName(state.confirmed)
                            + " (the wrappers of one image share one layout fact and the recorded handshake wins)"
                            + " mismatches=" + foreignLayoutDeclaredMismatches);
                }
            }
            state.wrappers++;
            return state;
        }
    }

    /** Drops one wrapper's reference to its image's shared fact, removing the fact with the last wrapper. */
    private void releaseForeignImage() {
        if (this.foreignState == null) {
            return;
        }
        synchronized (VulkanGlTexture.class) {
            ForeignLayoutState state = this.foreignState;
            this.foreignState = null;
            state.wrappers--;
            if (state.wrappers <= 0) {
                FOREIGN_STATES.remove(state.image);
                foreignLayoutEpoch++;
            }
        }
    }

    /** {@return the confirmed layout of a foreign image, or {@code UNDEFINED} when nothing has declared it}. */
    static int foreignLayoutOf(long image) {
        synchronized (VulkanGlTexture.class) {
            ForeignLayoutState state = FOREIGN_STATES.get(image);
            return state == null ? VK_IMAGE_LAYOUT_UNDEFINED : state.confirmed;
        }
    }

    /**
     * {@return the layout the image will be in once the open recording for this command buffer executes}, falling
     * back to the confirmed layout when no transition for it is pending there.
     */
    static int recordingLayoutOf(long commandBuffer, long image) {
        synchronized (VulkanGlTexture.class) {
            LayoutRecording recording = RECORDINGS.get(commandBuffer);
            if (recording != null) {
                int[] pending = recording.pending.get(image);
                if (pending != null) {
                    return pending[1];
                }
            }
            ForeignLayoutState state = FOREIGN_STATES.get(image);
            return state == null ? VK_IMAGE_LAYOUT_UNDEFINED : state.confirmed;
        }
    }

    /**
     * Records a layout transition that an image's owner (such as {@link GllessFrameTarget} on a shared depth image)
     * recorded directly into {@code commandBuffer}, so published wrappers over the same {@code VkImage} stay in step
     * and do not emit a stale {@code oldLayout} barrier ({@code VUID-VkImageMemoryBarrier-oldLayout-01197}).
     */
    static void noteExternalForeignLayout(VkCommandBuffer commandBuffer, long image, int newLayout) {
        if (commandBuffer == null || commandBuffer.address() == 0L || image == 0L) {
            return;
        }
        synchronized (VulkanGlTexture.class) {
            if (!FOREIGN_STATES.containsKey(image)) {
                return;
            }
            long address = commandBuffer.address();
            int oldLayout = recordingLayoutOf(address, image);
            if (oldLayout == newLayout) {
                return;
            }
            noteForeignTransition(address, image, oldLayout, newLayout);
        }
    }

    /**
     * Whether the shared fact alone answers "the image is already in {@code wanted}".
     * <p>
     * True only when the accepted layout is {@code wanted} <em>and</em> no open recording holds a pending transition
     * for the image: a pending entry means some command buffer has asked for a different layout, and that request wins
     * when its submission is accepted, so the ledger still has to be read. The two facts are read without the class
     * monitor - {@code confirmed} is written under it and {@code openPending} is volatile - which is what makes this
     * the cheap form of {@link #foreignTransitionFrom} for a caller that only needs the skip decision.
     * <p>
     * Device-free and package-private so the rule can be tested without a GPU, like the rest of the ledger.
     */
    static boolean facet$layoutSettled(ForeignLayoutState state, int wanted) {
        return state != null && state.openPending == 0 && state.confirmed == wanted;
    }

    /**
     * Decides the {@code oldLayout} of a barrier that must leave a foreign image in {@code wanted}.
     * <p>
     * Pure: it changes nothing, so a barrier whose recording then fails leaves the ledger exactly as it was and the
     * retry declares the same source layout. The transition is registered by {@link #noteForeignTransition} once the
     * barrier is actually in the command buffer.
     *
     * @return the layout the barrier must declare as its source, or {@code -1} when the image is already (or will
     *         already be, through a barrier recorded earlier in this same command buffer) in {@code wanted}
     */
    static int foreignTransitionFrom(long commandBuffer, long image, int wanted) {
        synchronized (VulkanGlTexture.class) {
            long key = image;
            LayoutRecording recording = RECORDINGS.get(commandBuffer);
            int current = confirmedOf(key);
            if (recording != null) {
                int[] pending = recording.pending.get(key);
                if (pending != null) {
                    current = pending[1];
                }
            }
            return current == wanted ? -1 : current;
        }
    }

    /**
     * Registers a barrier that was just recorded: the image will be in {@code to} if the submission carrying this
     * command buffer is accepted, and this is the layout a later transition in the same recording must chain from.
     * <p>
     * With no recording open for the command buffer one is opened as {@code unbound} and the fact is applied
     * immediately - the pre-N05 contract, kept so a caller that has not adopted the token API still works, and
     * counted in {@link #foreignLayoutSummary()} so a run says the binding is not in effect.
     *
     * @param from       the layout the barrier declared as its source
     * @param to         the layout the barrier leaves the image in
     * @param unboundOut receives whether the recording was unbound, for the caller's log line; may be {@code null}
     */
    static void noteForeignTransition(long commandBuffer, long image, int from, int to, boolean[] unboundOut) {
        boolean unbound = noteForeignTransition(commandBuffer, image, from, to);
        if (unboundOut != null) {
            unboundOut[0] = unbound;
        }
    }

    static boolean noteForeignTransition(long commandBuffer, long image, int from, int to) {
        synchronized (VulkanGlTexture.class) {
            long key = image;
            long address = commandBuffer;
            LayoutRecording recording = RECORDINGS.get(address);
            if (recording == null) {
                recording = new LayoutRecording(commandBuffer, ++layoutRecordingIds, true);
                RECORDINGS.put(address, recording);
                foreignLayoutUnbound++;
                if (foreignLayoutUnbound <= 3 || foreignLayoutUnbound % 500 == 0) {
                    System.out.println("[Facet] FACET_SHARED_LAYOUT_UNBOUND cmd=0x"
                            + Long.toHexString(commandBuffer) + " image=0x" + Long.toHexString(image)
                            + " (no submission token is open for this command buffer, so a recorded transition is"
                            + " treated as accepted at recording time; call VulkanGlTexture.beginLayoutRecording /"
                            + " commitLayoutRecording around the submission to bind it) count=" + foreignLayoutUnbound);
                }
            }
            int[] existing = recording.pending.get(key);
            if (existing != null) {
                existing[0] = from;
                existing[1] = to;
            } else {
                recording.pending.put(key, new int[] {from, to});
                ForeignLayoutState state = FOREIGN_STATES.get(key);
                if (state != null) {
                    // A second transition for the same image in one recording replaces the entry rather than adding one:
                    // the pair of barriers executes in order, so only the last one decides the layout the recording leaves.
                    state.openPending++;
                }
            }
            if (recording.unbound) {
                ForeignLayoutState state = FOREIGN_STATES.get(key);
                if (state != null) {
                    state.confirmed = to;
                }
            }
            foreignLayoutEpoch++;
            return recording.unbound;
        }
    }

    private static int confirmedOf(long image) {
        ForeignLayoutState state = FOREIGN_STATES.get(image);
        return state == null ? VK_IMAGE_LAYOUT_UNDEFINED : state.confirmed;
    }

    private final VulkanContext context;

    /**
     * Whether the image, its memory and its view were created by this class and may therefore be destroyed by it.
     * <p>
     * False for a wrapper built by {@link #shareExternal}: the renderer's own image (the GL-less off-target pair the
     * post chain adopts) is handed over so the immediate path can sample it by GL name, and the wrapper must never
     * destroy, resize or write it. One ownership flag rather than a second class: the sampling, sampler, layout and
     * handle logic is the same object either way, and only the three places that treat the image as a resource of
     * their own - destroy, recreate and the uploads - have to know the difference.
     */
    private boolean ownsImage = true;

    /**
     * The layout fact this wrapper shares with every other wrapper of the same foreign image.
     * <p>
     * Only meaningful while {@link #ownsImage} is false; an owned mirror keeps its per-level bookkeeping in
     * {@link #levelLayouts} instead. The fact lives in {@link #FOREIGN_STATES}, keyed by the {@code VkImage} handle,
     * so a published image and a second wrapper built for it (an adopted target, a second GL name) can never hold two
     * different beliefs about the layout their barrier will declare as {@code oldLayout} (audit N05).
     */
    private ForeignLayoutState foreignState;

    /**
     * Generations for wrappers built by {@link #shareExternal}, from one counter.
     * <p>
     * The generation exists so a cache keyed on a view handle cannot serve a descriptor built on a retired view when
     * a driver hands the same handle back (audit S12). An owned mirror bumps its instance field on every recreate;
     * a foreign wrapper is never recreated in place, so a fresh wrapper - the only thing a re-publish produces -
     * takes the next value of this counter and the key changes even if every handle is reused.
     */
    private static final java.util.concurrent.atomic.AtomicLong SHARED_GENERATIONS =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * Instance serials for every mirror this process creates, from one counter (item 529, instrument I1).
     * The GL name a staging wait is charged to is the last fill's, and a mirror that has never been filled
     * reports -1 - both reported loss sessions waited on a texture the record could not identify for exactly
     * that reason. The serial is assigned at construction and never changes, so a fence record and a later
     * wait always name the same mirror, filled or not.
     */
    private static final java.util.concurrent.atomic.AtomicLong INSTANCE_SERIALS =
            new java.util.concurrent.atomic.AtomicLong();
    private final long instanceSerial = INSTANCE_SERIALS.incrementAndGet();

    private int width;
    private int height;
    private long image;
    private long memory;
    /**
     * The slab sub-allocation backing {@link #image}, or {@code null} while no image is live. Mirrored
     * textures sub-allocate from the context's device-local image slab pool instead of owning a
     * {@code vkAllocateMemory} each, so {@link #memory} stays 0 for an owned image and this field is the
     * ownership record the destroy path releases (deferred, never a {@code vkFreeMemory}).
     */
    private SlabAllocator.SlabAllocation imageAllocation;
    private long view;
    private long sampler;

    private long stagingBuffer;
    private long stagingMemory;
    /**
     * The slab sub-allocation backing {@link #stagingBuffer}, or {@code null} while no staging buffer is
     * live. The staging buffer sub-allocates from the context's host-visible slab pool (the
     * {@link VulkanHostBuffer} shape): {@link #stagingMemory} then names the slab's memory for the
     * mapped-range calls, and the mapping is the slab's persistent one, never unmapped by this class.
     */
    private SlabAllocator.SlabAllocation stagingAllocation;
    /** Host address of the persistently mapped staging buffer, or 0 while it is not mapped. */
    private long stagingAddress;
    private long stagingCapacity;
    /** The end of the last staging slice handed out; see {@link #reserveStagingSlice(long)}. */
    private long stagingCursor;
    private boolean stagingCoherent;
    /**
     * The token of this texture's most recent deferred upload submission - the serial of the batch that carried
     * it - or 0. Uploads now submit without a wait (the same deferred shape the upload ring uses), so the staging
     * bytes a pending copy may still be reading are protected by awaiting this token before anything writes,
     * grows or frees the staging buffer. The wait is this texture's own last submission - never longer than the
     * chain the synchronous submit already paid - and all the cross-texture serialization the per-submit wait
     * used to cost is gone. (R-56: the token replaced the batch fence the field held before; on a timeline
     * device that batch has no fence.)
     */
    private long outstandingUploadToken = VK_NULL_HANDLE;

    private boolean deleted;

    private VulkanGlTexture(VulkanContext context) {
        this.context = context;
    }

    /**
     * An instance with no device objects, for tests of the upload entries' refusal decisions.
     * <p>
     * Only the decisions that precede any device work are reachable on such an instance - above all the
     * texture-fault refusal at the head of {@link #uploadFromGlTexture} and {@link #uploadFromImage}, which is
     * the seam item 432 pins. Any path that gets past those decisions needs a live device and fails here, which
     * is itself the observable difference between "the entry refused" and "the entry proceeded".
     */
    static VulkanGlTexture uncreatedForTest() {
        return new VulkanGlTexture(null);
    }

    /**
     * Creates an empty image of the given size, its device local memory, an image view and a sampler.
     * <p>
     * The image starts out in {@code VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL} with undefined contents, so it can be
     * bound to a descriptor before the first upload without violating the layout rules. The sampler uses linear
     * filtering with linear mipmap mode, clamps to the edge on all three axes and has anisotropy and comparison
     * sampling disabled, mirroring the sampler state Minecraft uses for terrain textures.
     *
     * @param context the live Vulkan device wrapper
     * @param width   initial image width in pixels; the first upload resizes the image if the GL texture differs
     * @param height  initial image height in pixels
     * @return a created texture; delete it with {@link #delete()}
     * @throws IllegalArgumentException if the size is not positive or exceeds the device limit
     * @throws IllegalStateException    if the device cannot sample this format with linear filtering, or if Vulkan
     *                                  object creation fails
     */
    public static VulkanGlTexture create(VulkanContext context, int width, int height) {
        return create(context, width, height, true);
    }

    /**
     * @param nearestFilter {@code true} for the pixel-art block atlas, {@code false} for the light map, whose
     *                      OpenGL texture is filtered linearly
     */
    public static VulkanGlTexture create(VulkanContext context, int width, int height, boolean nearestFilter) {
        return create(context, width, height, nearestFilter, false, false);
    }

    /**
     * @param nearestFilter {@code true} for the pixel-art block atlas, {@code false} for the light map, whose
     *                      OpenGL texture is filtered linearly
     * @param wrapRepeatU   {@code true} when the GL texture repeats on S (GL_REPEAT) rather than clamping
     * @param wrapRepeatV   {@code true} when the GL texture repeats on T
     */
    public static VulkanGlTexture create(VulkanContext context, int width, int height, boolean nearestFilter,
            boolean wrapRepeatU, boolean wrapRepeatV) {
        return create(context, width, height, nearestFilter, wrapRepeatU, wrapRepeatV, false);
    }

    static VulkanGlTexture create(VulkanContext context, int width, int height, boolean nearestFilter,
            boolean wrapRepeatU, boolean wrapRepeatV, boolean colorAttachment) {
        if (context == null) {
            throw new NullPointerException("context");
        }
        VulkanGlTexture result = new VulkanGlTexture(context);
        result.nearestFilter = nearestFilter;
        result.wrapRepeatU = wrapRepeatU;
        result.wrapRepeatV = wrapRepeatV;
        result.nearestMinFilter = nearestFilter;
        result.colorAttachment = colorAttachment;
        try {
            // Dimensions are validated before any GPU object exists - and before mipLevelsFor, whose shift loop is
            // meaningless for a rejected size (audit #347: an int shift masks its distance to 0..31, so a dimension
            // at or above 1 << 30 made `1 << levels` wrap and the loop never returned).
            requireSupportedDimensions(context, width, height);
            // One variable at a time: the level count is computed here so the sampler can be told the truth about the
            // chain, while the creation order stays exactly as it was. The previous measurement changed the order and the
            // clamp together, so it could not say which of them moved the frame.
            result.mipLevels = mipLevelsFor(width, height);
            result.createSampler();
            result.createImageResources(width, height);
            return result;
        } catch (RuntimeException | LinkageError error) {
            // Release whatever was already created so a failed create() cannot leak device objects.
            result.delete();
            throw error;
        }
    }

    /**
     * Wraps an image the caller already owns under this class's sampling surface, so the immediate path can resolve
     * it like any other mirrored texture.
     * <p>
     * This is the shape the GL-less outline chain needs: the chain's output lives in the renderer's own off-target
     * colour image, and the game's composite binds it by GL texture name. The registry stores this wrapper under that
     * name, the batch's bound texture resolves it, and the wrapper supplies the one thing the descriptor needs - a
     * view and a sampler.
     * <p>
     * <b>Ownership.</b> The wrapper creates the sampler (and nothing else) and owns only that. The image, its memory
     * and its view belong to the caller: {@link #delete()} does not destroy them, no upload path may write them, and
     * no resize may replace them. The content is declared live by the caller, so the wrapper reports
     * {@link #hasFullContent()} true immediately - the sampling side refuses a mirror that never held whole content,
     * and for a foreign image the owner has just said the content is the frame that was rendered into it.
     * <p>
     * <b>Layout.</b> A foreign image is not at rest in {@code SHADER_READ_ONLY_OPTIMAL}: the off-target image is the
     * render pass's colour attachment in {@code GENERAL} (and the next frame's pass attaches it again), while the
     * immediate pipelines declare {@code SHADER_READ_ONLY_OPTIMAL} in their descriptors. The caller moves it with
     * {@link #ensureSampledLayout} before it is sampled and back with {@link #ensureGeneralLayout} before it is
     * attached again; the wrapper records what it has done so a repeated call records no second barrier.
     *
     * @param context        the live Vulkan device wrapper, used for the sampler this wrapper creates
     * @param image          the caller's {@code VkImage}; never destroyed here
     * @param view           the caller's {@code VkImageView}; never destroyed here
     * @param width          the image width in pixels
     * @param height         the image height in pixels
     * @param declaredLayout the layout the caller promises the image is in right now; the first transition uses it
     *                       as its {@code oldLayout}, so a wrong promise is a validation error rather than a silent
     *                       layout mismatch. The GL-less off-target image is published in
     *                       {@code VK_IMAGE_LAYOUT_GENERAL}.
     * @return the wrapper; drop it with {@link #delete()}, which releases the sampler and touches nothing of the image
     * @throws IllegalArgumentException if a handle is 0, the size is not positive, or the declared layout is
     *                                  {@code UNDEFINED} (an undefined foreign image has no live content to publish)
     */
    public static VulkanGlTexture shareExternal(VulkanContext context, long image, long view, int width, int height,
            int declaredLayout) {
        // Linear and clamp-to-edge, the state a game framebuffer texture is created with: the composite is a
        // full-screen quad whose texture coordinates span 0..1 exactly, so filtering and wrapping only matter at the
        // edges - and there clamping is what the reference does.
        return shareExternalInternal(context, image, view, width, height, declaredLayout,
                VK_IMAGE_ASPECT_COLOR_BIT, false, false, false, false, false, VK_COMPARE_OP_NEVER);
    }

    /**
     * {@return a wrapper standing for a depth image owned by the caller} - the depth twin of
     * {@link #shareExternal}, for the sampling publication of a shadow map (SHADOW-NATIVE-DESIGN section 3.4).
     * <p>
     * The image is one of the frame target's shared depth images. The wrapper owns only its sampler, as the colour
     * one does, but its layout barriers name the depth aspect and the depth accesses, and its sampler is built from
     * the source GL texture's recorded parameters - the filters and wraps the mod set on it and, when its compare
     * mode is {@code GL_COMPARE_REF_TO_TEXTURE}, a comparison applying its recorded compare function. The declared
     * layout is the shared depth store's record for the image; the store stays the layout record the owner's next
     * attachment acquire reads, and the caller reports this wrapper's transitions back into it.
     *
     * @param nearestFilter    whether magnification is NEAREST, from the texture's recorded {@code GL_TEXTURE_MAG_FILTER}
     * @param nearestMinFilter whether minification is NEAREST, from the texture's recorded {@code GL_TEXTURE_MIN_FILTER}
     * @param wrapRepeatU      whether the U wrap repeats, from the texture's recorded {@code GL_TEXTURE_WRAP_S}
     * @param wrapRepeatV      whether the V wrap repeats, from the texture's recorded {@code GL_TEXTURE_WRAP_T}
     * @param compareEnable    whether the sampler compares, from the texture's recorded {@code GL_TEXTURE_COMPARE_MODE}
     * @param compareOp        the comparison to apply, from the texture's recorded {@code GL_TEXTURE_COMPARE_FUNC}
     * @return the wrapper; drop it with {@link #delete()}, which releases the sampler and touches nothing of the image
     * @throws IllegalArgumentException under the same conditions as {@link #shareExternal}
     */
    public static VulkanGlTexture shareExternalDepth(VulkanContext context, long image, long view, int width,
            int height, int declaredLayout, boolean nearestFilter, boolean nearestMinFilter,
            boolean wrapRepeatU, boolean wrapRepeatV, boolean compareEnable, int compareOp) {
        int depthAspect = GllessFrameTarget.facet$depthAspectMask(
                VulkanDepthFormat.chosen(context.physicalDevice()));
        return shareExternalInternal(context, image, view, width, height, declaredLayout,
                depthAspect, nearestFilter, nearestMinFilter, wrapRepeatU, wrapRepeatV,
                compareEnable, compareOp);
    }

    /** Wraps a Lane 3 depth attachment whose first transition will be recorded by its owner. */
    static VulkanGlTexture shareDirectGlDepthAttachment(VulkanContext context, long image, long view,
            int width, int height, int aspects, boolean nearestFilter, boolean nearestMinFilter,
            boolean wrapRepeatU, boolean wrapRepeatV, boolean compareEnable, int compareOp) {
        return shareExternalInternal(context, image, view, width, height, VK_IMAGE_LAYOUT_UNDEFINED,
                aspects, nearestFilter, nearestMinFilter, wrapRepeatU, wrapRepeatV, compareEnable, compareOp, true);
    }

    /** The one foreign-wrapper construction both factories share; only the aspect and the sampler spec differ. */
    private static VulkanGlTexture shareExternalInternal(VulkanContext context, long image, long view, int width,
            int height, int declaredLayout, int aspect, boolean nearestFilter, boolean nearestMinFilter,
            boolean wrapRepeatU, boolean wrapRepeatV, boolean compareEnable, int compareOp) {
        return shareExternalInternal(context, image, view, width, height, declaredLayout, aspect,
                nearestFilter, nearestMinFilter, wrapRepeatU, wrapRepeatV, compareEnable, compareOp, false);
    }

    private static VulkanGlTexture shareExternalInternal(VulkanContext context, long image, long view, int width,
            int height, int declaredLayout, int aspect, boolean nearestFilter, boolean nearestMinFilter,
            boolean wrapRepeatU, boolean wrapRepeatV, boolean compareEnable, int compareOp,
            boolean allowUninitializedAttachment) {
        if (context == null) {
            throw new NullPointerException("context");
        }
        if (image == 0L || view == 0L) {
            throw new IllegalArgumentException("A shared external image needs a live image and view, got image=0x"
                    + Long.toHexString(image) + " view=0x" + Long.toHexString(view));
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("A shared external image of " + width + "x" + height
                    + " pixels is not usable");
        }
        if (declaredLayout == VK_IMAGE_LAYOUT_UNDEFINED && !allowUninitializedAttachment) {
            // Publishing an image whose content the caller has not established would sample undefined texels; the
            // first transition could not name a preserving oldLayout either, and declaring UNDEFINED would discard
            // whatever the frame drew. Refused rather than guessed.
            throw new IllegalArgumentException("A shared external image cannot be published in UNDEFINED: its owner"
                    + " declares the content live in the layout it was left in");
        }
        VulkanGlTexture result = new VulkanGlTexture(context);
        result.ownsImage = false;
        result.image = image;
        result.view = view;
        result.memory = 0L;
        result.width = width;
        result.height = height;
        // One level: the off-target image is created with mipLevels 1 and its view covers exactly that. The sampler
        // is told the same number, so its LOD clamp cannot reach a level the view does not have.
        result.mipLevels = 1;
        // The one layout fact for this image: every wrapper of the same VkImage shares it, and only an accepted
        // submission moves it (see the recording API below).
        result.foreignState = declareForeignImage(image, declaredLayout);
        result.fullContentArrived = true;
        result.generation = SHARED_GENERATIONS.incrementAndGet();
        result.foreignAspect = aspect;
        if (aspect == VK_IMAGE_ASPECT_COLOR_BIT) {
            int frameFmt = context.facet$frameColorFormat();
            if (frameFmt != 0) {
                result.imageFormat = frameFmt;
            }
        }
        result.directGlAttachment = allowUninitializedAttachment;
        result.nearestFilter = nearestFilter;
        result.nearestMinFilter = nearestMinFilter;
        result.wrapRepeatU = wrapRepeatU;
        result.wrapRepeatV = wrapRepeatV;
        result.samplerCompareEnable = compareEnable;
        result.samplerCompareOp = compareOp;
        try {
            result.createSampler();
        } catch (RuntimeException | LinkageError error) {
            // The image is the caller's; only a half-created wrapper is dropped here.
            result.delete();
            throw error;
        }
        return result;
    }

    /**
     * {@return whether this wrapper stands for exactly this image, view and size}.
     * <p>
     * The registry's publish is idempotent through this: re-publishing the same handles returns the same wrapper, so
     * the sampler is created once and the descriptor keys the immediate path cached stay valid. A different handle or
     * size is a different image and gets a new wrapper.
     */
    boolean standsFor(long image, long view, int width, int height) {
        return !this.ownsImage && this.image == image && this.view == view && this.width == width
                && this.height == height;
    }

    /** {@return whether the image is owned by the caller of {@link #shareExternal} rather than by this wrapper}. */
    public boolean isExternal() {
        return !this.ownsImage;
    }

    /** {@return whether this wrapper stands for a foreign depth image} (see {@link #shareExternalDepth}). */
    public boolean isDepthExternal() {
        return !this.ownsImage && (this.foreignAspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0;
    }

    /**
     * Records the transition that makes a foreign image samplable, if it is not already in that layout.
     * <p>
     * Called by the owner (the backend) at a point it controls, in the command buffer that will do the sampling and
     * before the sampling command is recorded. Idempotent within a recording: a second call that would leave the
     * image in the same layout records nothing, so a call site may be reached once per frame without a barrier per
     * frame - and a call that repeats the layout a previous call in the same command buffer already recorded is also
     * a skip, because both barriers execute in that one submission or neither does.
     * <p>
     * The barrier is pending, not fact, until the submission carrying it is accepted: the caller opens the recording
     * with {@link #beginLayoutRecording(VkCommandBuffer)} and confirms it with
     * {@link #commitLayoutRecording(VkCommandBuffer)}. A recording that is abandoned leaves the image's recorded
     * layout untouched, so the next call here re-records the barrier the dropped buffer never executed (audit N05).
     *
     * @param commandBuffer the command buffer the sampling draw is recorded into
     * @throws IllegalStateException if this is an owned mirror (its layout is this class's own bookkeeping), if the
     *                               wrapper was deleted, or if the image was never given a known layout
     */
    public void ensureSampledLayout(VkCommandBuffer commandBuffer) {
        requireForeign("ensureSampledLayout");
        // The layout this wrapper's descriptors declare: a pair image samples in GENERAL -
        // the layout its pass attaches it in - so the transition that used to move every sampled image to
        // SHADER_READ_ONLY must leave the pair where the pass put it. The three callers that transition the chain
        // output unconditionally (and the published-textures loop, when the same name is not recognised as the pair)
        // all get the pair-consistent answer through samplingLayout() instead of each needing the same gate.
        transitionForeignLayout(commandBuffer, samplingLayout());
    }

    /**
     * Records the transition that hands a foreign image back to the layout its owner attaches it in, if it is not
     * already there.
     * <p>
     * The counterpart of {@link #ensureSampledLayout}: the off-target image is a render pass colour attachment in
     * {@code GENERAL} and the next frame's pass attaches it again, so a frame that sampled it must say so before the
     * pass begins. Called by the owner in the command buffer that is about to attach the image (or to sample/attach
     * it through the post chain, which assumes {@code GENERAL} for an adopted target).
     */
    public void ensureGeneralLayout(VkCommandBuffer commandBuffer) {
        requireForeign("ensureGeneralLayout");
        transitionForeignLayout(commandBuffer, VK_IMAGE_LAYOUT_GENERAL);
    }

    /**
     * Records the transition that hands a foreign image back to a caller-named layout, if it is not already there.
     * <p>
     * The general form of {@link #ensureGeneralLayout}: a colour image's owner attaches it in {@code GENERAL},
     * but a depth image's owner attaches it in {@code DEPTH_STENCIL_ATTACHMENT_OPTIMAL} - a layout
     * {@code GENERAL} cannot stand in for, because the owner's own records (the shared depth store, the pair's
     * barrier sources) are written in the owner's vocabulary. The caller decides the destination (the published
     * walk decides it in {@code PresentSwapchain.facet$publishedHandBackLayout}); this method only records it,
     * with the depth aspect and accesses when the wrapper stands for a depth image, exactly as the two-layout
     * handshake's other transitions do.
     *
     * @param commandBuffer the command buffer the hand-back is recorded into
     * @param handBackLayout the layout the image's owner next attaches (or otherwise uses) it in
     */
    public void ensureHandBackLayout(VkCommandBuffer commandBuffer, int handBackLayout) {
        requireForeign("ensureHandBackLayout");
        transitionForeignLayout(commandBuffer, handBackLayout);
    }

    /**
     * {@return the layout this image is in as far as accepted submissions go}, shared with every other wrapper of the
     * same image; {@code UNDEFINED} for an owned mirror, whose layouts this class keeps per level instead.
     * <p>
     * Deliberately not "the layout the last recording asked for": a barrier that was recorded into a command buffer
     * the queue never received does not move the image, so it must not move this fact either (audit N05).
     */
    public int foreignLayout() {
        requireAlive();
        return this.foreignState == null ? VK_IMAGE_LAYOUT_UNDEFINED : this.foreignState.confirmed;
    }

    /**
     * {@return how many foreign layout barriers have actually been recorded in this process}.
     * <p>
     * The settled fast path and the already-pending skip do not move this count: it advances only where
     * {@code transitionForeignLayout} puts a {@code vkCmdPipelineBarrier} into a command buffer. That makes
     * it a sound invalidation key for a caller that wants to know "did anything move a shared image since I
     * last looked" (item 673's published-walk deduplication): a walk that left every published image in its
     * sampling layout is still the last word exactly while this count, the publication version and the pair
     * generation all stand unchanged. Read on the render thread, which is also the only thread that records
     * transitions, so no extra synchronisation is taken for the read.
     */
    static long foreignLayoutTransitionCount() {
        return foreignLayoutTransitions;
    }

    /**
     * {@return a monotonic epoch that advances on every foreign layout mutation} (recorded
     * transition, external owner layout note, recording commit/abandon, or foreign image
     * declare/release), used by {@link PresentSwapchain#facet$transitionPublishedFrameTextures}
     * to skip redundant sampling-side published-name walks within the same command buffer.
     */
    static long foreignLayoutEpoch() {
        return foreignLayoutEpoch;
    }

    /**
     * {@return the layout the open recording for this command buffer would leave the image in, or the confirmed
     * layout when nothing is pending there}, for reports and acceptance checks.
     */
    public int foreignLayoutIn(VkCommandBuffer commandBuffer) {
        requireForeign("a layout report");
        if (commandBuffer == null || commandBuffer.address() == 0L) {
            throw new IllegalArgumentException("A pending-layout report needs a command buffer");
        }
        return recordingLayoutOf(commandBuffer.address(), this.foreignState.image);
    }

    private void requireForeign(String what) {
        requireAlive();
        if (this.ownsImage) {
            throw new IllegalStateException(what + " is for an image this class does not own; a mirrored texture's"
                    + " layouts are recorded by its own upload path");
        }
        if (this.foreignState == null || (!this.directGlAttachment && this.foreignState.confirmed == VK_IMAGE_LAYOUT_UNDEFINED)) {
            throw new IllegalStateException(what + ": the shared image's layout was never declared");
        }
    }

    /**
     * Records one barrier moving a foreign image between the two layouts this handshake knows.
     * <p>
     * The access masks cover every way the owner uses the image, because the wrapper cannot see the owner's
     * recording: the off-target colour image is cleared ({@code TRANSFER_WRITE}), drawn into as a colour attachment
     * ({@code COLOR_ATTACHMENT_WRITE}) and sampled or written by the post chain's fragment shaders
     * ({@code SHADER_READ} / {@code SHADER_WRITE}). Naming a stage or access that the image does not actually see is
     * harmless; leaving out one it does see is the missing-dependency bug this exists to prevent.
     * <p>
     * The source layout is the one the shared fact (or an earlier barrier already recorded in the same command
     * buffer) says the image is in, and the transition only becomes fact when that command buffer's submission is
     * accepted. If the recording fails between the decision and the ledger update the ledger is left untouched, so a
     * retry declares the same source layout.
     */
    private void transitionForeignLayout(VkCommandBuffer commandBuffer, int newLayout) {
        if (commandBuffer == null || commandBuffer.address() == 0L) {
            throw new IllegalArgumentException("A shared image layout transition needs a command buffer");
        }
        if (facet$layoutSettled(this.foreignState, newLayout)) {
            // The accepted layout is the wanted one and no open recording has asked for another, so the ledger's
            // answer is "skip" without the two map lookups and the monitor. This is the path the published-name walk
            // takes 500-odd times a frame: every name it visits is already in the layout the walk wants, and the
            // walk's cost was the ledger read, not the decision.
            foreignLayoutFastSkips++;
            return;
        }
        final long address = commandBuffer.address();
        final int oldLayout = foreignTransitionFrom(address, this.foreignState.image, newLayout);
        if (oldLayout < 0) {
            synchronized (VulkanGlTexture.class) {
                foreignLayoutSkips++;
                if (sharedLayoutLogs < SHARED_LAYOUT_LOGS) {
                    sharedLayoutLogs++;
                    System.out.println("[Facet] FACET_SHARED_LAYOUT image=0x" + Long.toHexString(this.image)
                            + " keep=" + layoutName(newLayout) + " skip#" + foreignLayoutSkips
                            + " transitions=" + foreignLayoutTransitions);
                }
            }
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            boolean depth = (this.foreignAspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0;
            int stages = depth ? DEPTH_WORKING_STAGES : WORKING_STAGES;
            int access = depth ? DEPTH_WORKING_ACCESS : WORKING_ACCESS;
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default()
                    .srcAccessMask(oldLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : access)
                    .dstAccessMask(access)
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(this.image);
            // One level, one layer: the off-target image has no chain, and a range that named levels the view does
            // not cover would be the same class of error the mirror's own layout bookkeeping was written to avoid.
            // The aspect is the wrapper's own: a colour barrier over a depth image (or the reverse) is invalid.
            barrier.get(0).subresourceRange().set(this.foreignAspect, 0, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, stages, stages, 0, null, null, barrier);
        }
        // The barrier is in the command buffer now, so the transition is pending: it becomes fact when this command
        // buffer's submission is accepted, and it is dropped if the recording is abandoned. Nothing was written to the
        // ledger before the barrier existed, so a recording failure needs no rollback - the next call re-decides from
        // the same source layout.
        boolean unbound = noteForeignTransition(address, this.foreignState.image, oldLayout, newLayout);
        synchronized (VulkanGlTexture.class) {
            foreignLayoutTransitions++;
            // The order of these lines against the owner's own recording is the measurement: a hand-back printed
            // after the chain's forward transition and before the pass that samples the image is exactly the
            // sequence that leaves a sampled image in GENERAL.
            if (sharedLayoutLogs < SHARED_LAYOUT_LOGS
                    || foreignLayoutTransitions % SHARED_LAYOUT_PERIODIC == 0) {
                sharedLayoutLogs++;
                System.out.println("[Facet] FACET_SHARED_LAYOUT image=0x" + Long.toHexString(this.image)
                        + " view=0x" + Long.toHexString(this.view) + " " + layoutName(oldLayout) + " -> "
                        + layoutName(newLayout) + " cmd=0x" + Long.toHexString(address)
                        + " token=" + (unbound ? "unbound" : "pending")
                        + " transition#" + foreignLayoutTransitions);
            }
        }
    }

    /**
     * Copies mip level 0 of a GL texture into this Vulkan image.
     * <p>
     * The GL texture is queried and read with the GL context current: its level-0 size and internal format come from
     * {@code glGetTexLevelParameteri}, the pixels from {@code glGetTexImage} converted to RGBA bytes (GL performs the
     * conversion, so no per-internal-format table is needed and every colour texture comes back as tightly packed
     * RGBA8). The pixels are then memcpy'd into a persistently mapped host visible staging buffer and copied into the
     * image with {@code vkCmdCopyBufferToImage}, bracketed by image memory barriers
     * ({@code SHADER_READ_ONLY_OPTIMAL} to {@code TRANSFER_DST_OPTIMAL} and back). The one-shot command buffer is
     * submitted and waited for.
     * <p>
     * If the GL texture's level-0 size differs from the current image size, the image, its memory and its view are
     * destroyed and recreated at the new size before the copy: the mirror always matches the GL texture exactly
     * instead of being stretched or partially written. A size change is a full device object replacement, so it is
     * expensive and only expected when the atlas is rebuilt - and because it also replaces the image view handle,
     * any descriptor set written with the old {@link #view()} has to be written again afterwards (call
     * {@code VulkanTerrainPipeline.bindTextures} after the upload, not before it).
     * <p>
     * Every piece of GL state this touches is restored before returning: the pack alignment, the 2D binding of the
     * texture unit that was active on entry, and the active texture unit itself. Restoring the exact previous
     * binding matters because Minecraft caches per-unit texture bindings - leaving a different texture bound here
     * would make the cache lie and Minecraft would skip a rebind it actually needs.
     * <p>
     * <b>Without a GL context</b> (the stub is installed) there is nothing to read back, so the pixels are the ones the
     * game uploaded and the stub kept, and none of the GL state above is touched. Everything after the pixels arrive is
     * the same code: same hash, same resize, same copy and barriers, same {@code fullContentArrived}-adjacent
     * bookkeeping and the same generation bump. A texture level the stub never captured is not uploaded at all - the
     * exception below is what the callers record, and the mirror is left without content so the descriptor decision
     * refuses it instead of sampling noise.
     *
     * @param glTextureId     the GL name of the source texture
     * @param glTextureTarget the GL target, which must be {@code GL_TEXTURE_2D}
     * @throws IllegalArgumentException if the target is not {@code GL_TEXTURE_2D} or the id is 0
     * @throws IllegalStateException    if the GL texture has no level-0 storage, a GL call fails, this texture was
     *                                  deleted, or a GL-less run has no captured upload for the texture level (counted
     *                                  by {@link #capturedUploadSummary})
     */

    /** Full-image uploads from GL: how often, how many bytes, how long, and which GL textures they came from. */
    private static long fullUploads;
    private static long fullUploadBytes;
    private static long fullUploadNanos;
    /**
     * Calls that got past the serial check and then found the captured bytes identical to what the image already
     * holds, so no copy was recorded. Counted apart from {@link #fullUploads} because the two answer different
     * questions: the call count is what the accept path pays for the check, and this is how much of that check was
     * spent proving there was nothing to do.
     */
    private static long fullUploadSkips;
    /**
     * Final-form Step 3 probe: when on, the light map's upload is gated on the capture store's filed
     * content hash before the level is read (see {@link #lastLightmapFiledHash}). Off (the default) the
     * upload path is byte-identical to the pre-Step-3 one.
     */
    private static final boolean DIRTY_LIGHTMAP_GATE =
            true;
    /** Upload calls the filed-hash gate answered without reading the level. */
    private static long lightmapGateSkips;
    /**
     * Backlog applications skipped because the filed content hash matched the hash of what the image already
     * holds, so neither the queue drain nor the patch copies were paid. Counted apart from
     * {@link #fullUploadSkips}: that one is the whole-record path's skip, this is the atlas backlog's - the
     * F3+T re-stitch is the population, and the two numbers answer for different code.
     */
    private static long backlogUploadSkips;
    /**
     * Where a full upload's wall time goes, so the 3.85 ms a call the census reports can be attributed.
     * <p>
     * The three parts are the only ones that can plausibly own it and they have different owners: {@code read} is the
     * stub's captured level (a copy out of the stub's own buffer), {@code hash} is this class's content digest, and
     * {@code copy} is the staging write plus the recorded copy and mip chain. The digest was a byte-at-a-time FNV loop
     * over the whole level - 1.05 million dependent multiplies for a 512x512 - and the census's {@code skips=0} says it
     * has never once paid for itself on the measured scene, so the split is what decides whether it stays.
     */
    private static long fullUploadReadNanos;
    private static long fullUploadHashNanos;
    private static long fullUploadCopyNanos;
    /**
     * The bytes the current call actually committed to the image, so the census can report them.
     * <p>
     * {@link #fullUploadBytes} was declared and read but never assigned, so every census line this project has printed
     * said {@code bytes=0} - and a conclusion was drawn from it ("the supply part is not uploads, they return at the
     * serial check"). The count and the millis on the same line contradict that: 113 calls at 3.85 ms each is 435 ms of
     * real work. Set in {@link #commitFullUpload} and consumed by the caller's finally, so a call that returns early or
     * throws contributes nothing.
     */
    private long committedUploadBytes;
    // Int-keyed: this is written once per full upload and read by the census summary. Writes already happen under the
    // class lock, so the maps need no concurrency of their own.
    private static final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap fullUploadsByGlId =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    private static final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap fullUploadBytesByGlId =
            new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();

    /**
     * GL-less fills, split so a run can tell a mirror that was filled from the upload the game itself made apart from
     * one that was left empty because the stub had captured nothing.
     * <p>
     * Kept apart from {@link #fullUploads} on purpose: that one counts calls, and a call that ends in the miss below
     * still lands there, so it cannot answer "were the pixels in the image real". These two can.
     */
    private static long capturedUploads;
    private static long capturedUploadBytes;
    private static long capturedUploadMisses;
    /** Whether a descriptor read of a null view/sampler handle is reported; see {@link #logZeroHandle}. */
    private static final boolean HANDLE_LOG = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.handleLog");
    private static int zeroHandleLogs;

    /** The GL names each capture diagnostic has already named, so a per-frame light map cannot flood the log. */
    private static final java.util.Set<Integer> capturedUploadIdsLogged = new java.util.HashSet<Integer>();
    private static final java.util.Set<Integer> capturedUploadMissIdsLogged = new java.util.HashSet<Integer>();
    /** How many distinct GL names each capture diagnostic prints before it stays quiet. */
    private static final int CAPTURE_LOG_IDS = 8;

    /**
     * {@return a one-line summary of the full GL uploads, so the cost of mirroring can be read next to the frames}.
     * <p>
     * A sprite patch that ends up triggering a whole-image readback is the case worth seeing: the count, the bytes and
     * the wall time together say whether the mirror path is CPU-bound on copies or waiting on the GPU.
     */
    public static String fullUploadSummary() {
        StringBuilder text = new StringBuilder();
        text.append("count=").append(fullUploads)
                .append(" bytes=").append(fullUploadBytes)
                .append(" millis=").append(fullUploadNanos / 1000000L)
                .append(" skips=").append(fullUploadSkips)
                .append(" lightmapGateSkips=").append(lightmapGateSkips)
                .append(" backlogSkips=").append(backlogUploadSkips)
                .append(" parts[read=").append(fullUploadReadNanos / 1000000L)
                .append(" hash=").append(fullUploadHashNanos / 1000000L)
                .append(" copy=").append(fullUploadCopyNanos / 1000000L).append(']')
                .append(" byGlId=[");
        // Largest first and bounded: the question is which textures dominate, and a run with a hundred mirrored
        // names would otherwise put a hundred entries on a line printed every 120 frames.
        java.util.List<it.unimi.dsi.fastutil.ints.Int2IntMap.Entry> rows =
                new java.util.ArrayList<it.unimi.dsi.fastutil.ints.Int2IntMap.Entry>(
                        fullUploadsByGlId.int2IntEntrySet());
        rows.sort((a, b) -> Integer.compare(b.getIntValue(), a.getIntValue()));
        boolean first = true;
        for (int i = 0; i < rows.size() && i < 8; i++) {
            it.unimi.dsi.fastutil.ints.Int2IntMap.Entry entry = rows.get(i);
            if (!first) {
                text.append(' ');
            }
            first = false;
            text.append(entry.getIntKey()).append(':').append(entry.getIntValue())
                    .append('/').append(fullUploadBytesByGlId.get(entry.getIntKey()));
        }
        return text.append(']').toString();
    }

    /**
     * {@return one line with the GL-less capture counters}, so a run log distinguishes "this mirror was filled from the
     * upload the game made" from "the stub had nothing and the mirror was deliberately left empty".
     * <p>
     * {@code filled} counts the images that actually received the captured pixels, {@code skippedNoCapture} the calls
     * that threw instead of uploading a buffer nothing had written. A run in which the block atlas renders has
     * {@code filled} at least one; a GL-less run with {@code skippedNoCapture} rising is a run in which the stub did
     * not see the game's upload, which is the one thing to check before looking at the frame.
     */
    public static String capturedUploadSummary() {
        synchronized (VulkanGlTexture.class) {
            return "filled=" + capturedUploads + " bytes=" + capturedUploadBytes
                    + " skippedNoCapture=" + capturedUploadMisses;
        }
    }

    /**
     * Counts one image that was given the pixels the game uploaded, and names the first few GL textures they came from.
     * <p>
     * Called after the copy, not when the capture was read: a byte count recorded before the transfer would claim
     * content a failed transfer never delivered, which is the mistake audit A07 records for the pixel hash.
     */
    private static void recordCapturedFill(int glTextureId, GlLevel level) {
        long bytes = (long) level.width * (long) level.height * BYTES_PER_PIXEL;
        synchronized (VulkanGlTexture.class) {
            capturedUploads++;
            capturedUploadBytes += bytes;
            if (capturedUploadIdsLogged.size() < CAPTURE_LOG_IDS
                    && capturedUploadIdsLogged.add(Integer.valueOf(glTextureId))) {
                System.out.println("[Facet] FACET_CAPTURED_UPLOAD glTexture=" + glTextureId + " size="
                        + level.width + "x" + level.height + " bytes=" + bytes + " filled=" + capturedUploads
                        + " (from the game's own upload; no readback and no GL context)");
            }
        }
    }

    /**
     * Counts and describes one GL-less upload that could not be filled, and returns the exception that carries the
     * reason to the caller's existing failure field.
     * <p>
     * The exception is the mechanism on purpose: every caller of {@link #uploadFromGlTexture} already catches it and
     * records it, and it is also what keeps "fully initialized" from being marked afterwards - the descriptor decision
     * then refuses the mirror instead of sampling an image with no content.
     */
    private static IllegalStateException captureMiss(int glTextureId, int level, String reason) {
        synchronized (VulkanGlTexture.class) {
            capturedUploadMisses++;
            if (capturedUploadMissIdsLogged.size() < CAPTURE_LOG_IDS
                    && capturedUploadMissIdsLogged.add(Integer.valueOf(glTextureId))
                    && !VulkanTextureRegistry.captureStore().textureLevelAllocatedWithoutPixels(glTextureId, level)) {
                System.out.println("[Facet] FACET_CAPTURE_MISS glTexture=" + glTextureId + " level=" + level
                        + " misses=" + capturedUploadMisses + " reason=" + reason);
            }
        }
        return new IllegalStateException("GL-less mirror of GL texture " + glTextureId + " level " + level + ": "
                + reason + "; the mirror is left without content rather than filled with uninitialized memory");
    }

    /**
     * Takes the captured content of a GL texture into this mirror, unbudgeted: the whole supply runs in
     * this call, as it always has.
     *
     * @return whether the mirror holds the texture's current captured content after the call - the same
     * answer the budgeted form gives; a fault refusal answers false, because nothing was supplied
     */
    public boolean uploadFromGlTexture(int glTextureId, int glTextureTarget) {
        return uploadFromGlTexture(glTextureId, glTextureTarget, false);
    }

    /**
     * The captured supply, optionally budgeted (item 20). A budgeted call whose level-0 record lives in
     * the patch backlog applies at most {@link #BACKLOG_DRAIN_BUDGET_BYTES} /
     * {@link #BACKLOG_DRAIN_BUDGET_PATCHES} of the backlog and answers false with the rest still pending:
     * the applied serial is remembered ({@link #lastAppliedPatchSerial} and the capture store's consumed
     * mark), so the next call resumes where this one stopped instead of starting over. The mip supply
     * and the upload-serial commit run only on the call that finishes the drain, so a mirror the caller
     * publishes on a true answer holds the whole supply, exactly as an unbudgeted call leaves it. Every
     * other path (a whole captured record, an unchanged serial) is indivisible and answers true or
     * throws as before, budgeted or not.
     *
     * @return whether the mirror holds the texture's current captured content after the call
     */
    boolean uploadFromGlTexture(int glTextureId, int glTextureTarget, boolean budgeted) {
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note(
                    org.soutalab.facet.vulkan.CrashBreadcrumbs.TEXTURE_UPLOAD, glTextureId,
                    ((long) this.width << 32) | (this.height & 0xffffffffL));
        }
        if (VulkanTextureFault.shouldFail("mirror-gl:" + glTextureId)) {
            // Item 432: the fault injector is consulted at this whole-image entry as well as at the immediate
            // path's white-texture substitution, so an upload failure can be exercised on the mirror itself.
            // The skip is total and honest: nothing is read, hashed or copied, no cache or serial moves, and the
            // mirror keeps exactly the content fact it had - no content when it never held any - rather than
            // presenting old pixels as the upload that just failed. The refusal is not remembered either: the
            // next ask retries the upload, which is the per-entry failure shape the stage-gate decision records
            // (see the item 432 record: no Stage is added for texture uploads).
            return false;
        }
        long facet$uploadStart = System.nanoTime();
        final int facet$uploadGlId = glTextureId;
        try {
        requireOwned("an upload from a GL texture");
        // Where the pixels come from: there is no context to read back, so they come from the upload the game itself
        // made, which the stub kept. readGlLevel0 answers with exactly that captured level.
        this.poisonColour = poisonFor(glTextureId);
        this.flatPoisonColour = flatPoisonFor(glTextureId);
        this.encodeLabel = glTextureId;
        // Every write the pixels came through was numbered, so "did the level change" answers in O(1): equal serial
        // means identical bytes, and the read of the captured surface plus the FNV pass over it - which is what this
        // method used to spend on every unchanged texture - are both skipped. A level with no record answers
        // MIN_VALUE, which matches no lastUploadSerial, so the first ask always proceeds.
        final long uploadSerial = VulkanTextureRegistry.captureStore().textureUploadSerial(glTextureId, 0);
        if (uploadSerial != Long.MIN_VALUE && uploadSerial == this.lastUploadSerial) {
            return true;
        }
        // Final-form Step 3 (dirty lightmap gate): the light map is the one texture whose serial moves every
        // frame - its DynamicTexture files a fresh write whether or not the pixels changed - so the serial
        // skip above never answers for it and the whole-record path below pays a level read plus a pixel hash
        // per frame to rediscover unchanged bytes. The capture store's filed content hash folds the filed
        // write sequence itself, so for this one texture the question is answered from the fold, before the
        // read: equal to the fold this mirror committed from, with full content on the device, means the
        // filed bytes are already the image's bytes. The fold is committed at the two seats below that put
        // content on the device (the pixel-hash skip and the full copy), never on spec.
        this.pendingLightmapFiledHash = Long.MIN_VALUE;
        if (DIRTY_LIGHTMAP_GATE && glTextureId > 0
                && glTextureId == LightmapIdSource.lightmapTextureId()) {
            long filedHash = VulkanTextureRegistry.captureStore().textureFiledContentHash(glTextureId, 0);
            this.pendingLightmapFiledHash = filedHash;
            if (filedHash != Long.MIN_VALUE && filedHash == this.lastLightmapFiledHash
                    && this.fullContentArrived) {
                this.lastUploadSerial = uploadSerial;
                synchronized (VulkanGlTexture.class) {
                    lightmapGateSkips++;
                }
                return true;
            }
        }
        // A level's writes may live in the backlog rather than in one level-sized capture - the over-budget case - so
        // the "is there anything to read" question is the capture OR the backlog, and the capture-miss exception is
        // only honest when neither answers.
        GlLevel level = null;
        boolean stubCaptureMissing =
                VulkanTextureRegistry.captureStore().textureUploadRgba8(glTextureId, 0, null) == null;
        java.util.List<TextureCaptureStore.PendingPatch> pendingPatches =
                stubCaptureMissing
                        ? VulkanTextureRegistry.captureStore().texturePendingPatches(glTextureId, 0)
                        : java.util.Collections.<TextureCaptureStore.PendingPatch>emptyList();
        if (stubCaptureMissing && !pendingPatches.isEmpty()) {
            level = null;
        } else {
            long readStart = System.nanoTime();
            level = readGlLevel0(glTextureId, glTextureTarget); // throws the honest capture-miss when there is none
            synchronized (VulkanGlTexture.class) {
                fullUploadReadNanos += System.nanoTime() - readStart;
            }
        }
        try {
            // A captured record may be a patch into a level the stub sized but could not hold at full extent
            // (the capture budget): the image belongs at the recorded extent, and every record writes into it
            // as a region - the case that built the E2E atlas's mirror at the first sprite's 1125x1125 and
            // refused every later patch "outside the mirror", and the backlog case where 37,713 sprite
            // uploads covered only the announced fraction of the level.
            int extentW = VulkanTextureRegistry.captureStore().textureLevelParameter(glTextureId, 0,
                    GL_TEXTURE_WIDTH);
            int extentH = VulkanTextureRegistry.captureStore().textureLevelParameter(glTextureId, 0,
                    GL_TEXTURE_HEIGHT);
            if (extentW > 0 && extentH > 0
                    && (level == null || level.width != extentW || level.height != extentH)) {
                // The backlog path's content-identity skip, the whole-record hash skip's equivalent for a level
                // whose writes arrive as patches. The serial check at this method's head cannot see a re-stitch:
                // a resource reload forgets the filed records and files every sprite again under new serials,
                // so an atlas whose sprites all came back identical still pays the drain and the full patch
                // application - at FTB atlas scale some 340 MB of copies concentrated into the frames right
                // after the reload finishes. The filed content hash names the write sequence itself (record,
                // then patches in serial order, each folded with its geometry), and this image keeps the fold
                // of the sequence it was built from; equality means the filed bytes are already the image's
                // bytes, so the drain, the copies and the patch application are all skipped and only the
                // serials move. The mip application still runs: it is serial-gated per level, so it is a
                // no-op for levels the reload re-filed identically and stays correct for one it did not.
                long filedContentHash = VulkanTextureRegistry.captureStore()
                        .textureFiledContentHash(glTextureId, 0);
                if (filedContentHash != Long.MIN_VALUE && this.lastBacklogHashValid
                        && filedContentHash == this.lastBacklogHash
                        && extentW == this.width && extentH == this.height) {
                    this.lastUploadSerial = uploadSerial;
                    if (uploadSerial > this.lastAppliedPatchSerial) {
                        this.lastAppliedPatchSerial = uploadSerial;
                        VulkanTextureRegistry.captureStore().texturePatchesConsumed(glTextureId, 0,
                                uploadSerial);
                    }
                    applyCapturedMipLevels(glTextureId, extentW, extentH);
                    synchronized (VulkanGlTexture.class) {
                        backlogUploadSkips++;
                    }
                    this.backlogLevelSerial = Long.MIN_VALUE;
                    return true;
                }
                if (MIRROR_UPLOAD_LOGS < MIRROR_UPLOAD_LOG_LIMIT) {
                    MIRROR_UPLOAD_LOGS++;
                    System.out.println("[Facet] FACET_MIRROR_UPLOAD glTexture=" + glTextureId
                            + " level=" + extentW + "x" + extentH
                            + " record=" + (level == null
                                    ? "backlog"
                                    : level.width + "x" + level.height
                                            + (level.width == extentW && level.height == extentH
                                                    ? "(whole)" : "(patch)"))
                            + " backlog=" + pendingPatches.size()
                            + " serial=" + uploadSerial
                            + " (a whole-record re-supply; the census says which textures pay for it)");
                }
                // The fold of the writes this application adds to the image, kept beside lastBacklogHash: every
                // write applied below - the record first, then the patches in serial order - folds in, so the
                // result names the sequence the image's level 0 was built from, which is what the skip above
                // compares the filed hash against. A fold whose history is unknown stays unknown: an image
                // filled before its fold was kept, or by a patch filed without a hash, can prove nothing.
                boolean foldKnown = this.lastBacklogHashValid;
                long fold = foldKnown ? this.lastBacklogHash : TextureCaptureStore.CONTENT_HASH_SEED;
                if (extentW != this.width || extentH != this.height) {
                    recreateImageResources(extentW, extentH);
                    // The image was destroyed, so the writes below are its whole history: the fold restarts.
                    fold = TextureCaptureStore.CONTENT_HASH_SEED;
                    foldKnown = true;
                }
                long applied = this.lastAppliedPatchSerial;
                // One command buffer and coalesced multi-region copies for the whole drain (see patchBatch).
                if (context.facet$textureUploadServiceOrNull() != null) {
                    context.facet$drainTextureUploads();
                }
                this.patchBatching = true;
                this.regionDeferring = true;
                // A budgeted call (the establishment seat, item 20) applies one slice of the backlog and
                // stops: the batch below is submitted as it stands, the applied serial is committed to the
                // capture store, and the caller is answered "not drained" so it keeps the mirror
                // unpublished and asks again next frame. The slice always applies at least one record, so
                // an oversized single patch cannot stall the drain. An unbudgeted call loops to the end of
                // the snapshot exactly as before.
                boolean backlogDrained = true;
                try {
                long spentBytes = 0L;
                int spentPatches = 0;
                if (level != null && this.backlogLevelSerial != uploadSerial) {
                    int[] offset = this.patchOffsetScratch;
                    VulkanTextureRegistry.captureStore().textureUploadOffset(glTextureId, 0, offset);
                    uploadPatchedLevels(level.width, level.height, offset[0], offset[1],
                            singleSurface(level.pixels), 1, glTextureId);
                    fold = TextureCaptureStore.mixContentHash(fold, TextureCaptureStore.patchContentHash(
                            level.pixels, offset[0], offset[1], level.width, level.height));
                    this.backlogLevelSerial = uploadSerial;
                    spentBytes += (long) level.width * (long) level.height * BYTES_PER_PIXEL;
                    spentPatches++;
                }
                java.util.List<TextureCaptureStore.PendingPatch> pending =
                        pendingPatches.isEmpty()
                                ? VulkanTextureRegistry.captureStore().texturePendingPatches(
                                        glTextureId, 0)
                                : pendingPatches;
                for (TextureCaptureStore.PendingPatch patch : pending) {
                    if (patch.serial <= applied) {
                        continue;
                    }
                    if (budgeted && spentPatches > 0
                            && (spentBytes >= BACKLOG_DRAIN_BUDGET_BYTES
                                    || spentPatches >= BACKLOG_DRAIN_BUDGET_PATCHES)) {
                        backlogDrained = false;
                        break;
                    }
                    uploadPatchedLevels(patch.width, patch.height, patch.x, patch.y,
                            singleSurface(patch.pixels), 1, glTextureId);
                    applied = Math.max(applied, patch.serial);
                    if (patch.contentHashKnown) {
                        fold = TextureCaptureStore.mixContentHash(fold, patch.contentHash);
                    } else {
                        foldKnown = false;
                    }
                    spentBytes += (long) patch.width * (long) patch.height * BYTES_PER_PIXEL;
                    spentPatches++;
                }
                } finally {
                    this.regionDeferring = false;
                    this.patchBatching = false;
                    submitPatchBatch();
                }
                if (applied != this.lastAppliedPatchSerial) {
                    this.lastAppliedPatchSerial = applied;
                    VulkanTextureRegistry.captureStore().texturePatchesConsumed(glTextureId, 0,
                            applied);
                }
                // The fold commits even on a partial (budgeted) drain: it names the prefix sequence this
                // image has actually absorbed, the continuation call resumes folding from it (the level
                // record is not re-applied - backlogLevelSerial guards it - and already-applied patches
                // are serial-skipped), and the skip check above compares against the filed sequence's
                // full fold, so a prefix fold can never produce a false skip.
                this.lastBacklogHash = fold;
                this.lastBacklogHashValid = foldKnown;
                if (!backlogDrained) {
                    // The mip supply and the upload-serial commit wait for the finishing call: a mirror
                    // published mid-drain would sample a level 0 its mips do not match, and committing
                    // the serial here would make the next call read "unchanged" and never resume.
                    return false;
                }
                this.backlogLevelSerial = Long.MIN_VALUE;
                // The mip chain: the game's own per-level surfaces - the atlas's levels are uploaded level by
                // level and each fits the capture budget even when level 0 does not - but the level-0 backlog
                // path above is the only code that ever ran for this texture, so those captures never reached
                // the image. A mirror whose mips stay zero renders its far field black; the reload leg showed
                // exactly that band. Serial tracking keeps a burst of level-0 patches from re-uploading the
                // whole chain each time.
                applyCapturedMipLevels(glTextureId, extentW, extentH);
                this.lastUploadSerial = uploadSerial;
                if (level != null && !level.owned) {
                    recordCapturedFill(glTextureId, level);
                }
                return true;
            }
            if (level == null) {
                // Backlog patches exist for a level whose extent the stub never recorded: without the extent the
                // image cannot be sized, so this is the same honest miss as an absent capture.
                throw captureMiss(glTextureId, 0, "backlog patches exist but the level's extent was never recorded");
            }
            long hashStart = System.nanoTime();
            // The same eight-bytes-a-step digest the announcement path already uses. This path kept the byte-at-a-time
            // loop, which is the one the JFR put ~5% of the client thread in on the other caller: a 512x512 level is
            // 1.05 million dependent multiplies, and the census's skips=0 says the digest has never skipped anything on
            // the measured scene, so its whole cost was being paid to prove there was nothing to skip.
            long hash = hashUploadSlice(level.pixels, level.width * level.height * BYTES_PER_PIXEL);
            synchronized (VulkanGlTexture.class) {
                fullUploadHashNanos += System.nanoTime() - hashStart;
            }
            if (this.lastPixelHashValid && hash == lastPixelHash && level.width == width && level.height == height) {
                // The content is identical to what is already on the device: skip the copy, the command buffer and
                // the queue drain it would otherwise cost. The light map in particular is re-read every frame but
                // only changes when the sun moves or a torch flickers.
                // The bytes are already present; remember a newer capture serial as well, so unchanged
                // captures do not pay for the same full-image hash on every lookup.
                this.lastUploadSerial = uploadSerial;
                if (this.pendingLightmapFiledHash != Long.MIN_VALUE) {
                    // The filed bytes are the bytes on the device (that is what this skip just proved), so
                    // the light map gate may answer from this fold next frame.
                    this.lastLightmapFiledHash = this.pendingLightmapFiledHash;
                }
                synchronized (VulkanGlTexture.class) {
                    fullUploadSkips++;
                }
                return true;
            }
            dumpForDebugging(glTextureId, level);
            dumpSourcePixels(glTextureId, level);
            // The chain is generated here rather than copied from OpenGL. Copying GL's own levels needs the readback path
            // and measured 5.60%, against 0.16-0.28% for this generated chain with the sampler clamped at 1.0 - five
            // configurations were measured and this is the best, so the copying path is gone rather than kept behind a flag.
            boolean recreated = level.width != width || level.height != height;
            if (recreated) {
                // The count matters as much as the size: the previous attempt kept the size-derived chain and then read
                // levels OpenGL does not have, which measured 12.66% with ten validation errors.
                recreateImageResources(level.width, level.height);
            }
            System.out.println("[Facet] FACET_MIRROR size=" + level.width + "x" + level.height
                    + " imageLevels=" + this.mipLevels
                    + " view=" + Long.toHexString(this.view) + " image=" + Long.toHexString(this.image)
                    + " recreated=" + recreated);
            // A failed or partially recorded replacement must not keep a digest claiming old GPU contents.
            invalidateUploadCache();
            long copyStart = System.nanoTime();
            copyToImage(level.pixels, level.width, level.height, 0);
            synchronized (VulkanGlTexture.class) {
                fullUploadCopyNanos += System.nanoTime() - copyStart;
            }
            // The whole-image copy regenerated levels 1..N by blitting level 0 (recordMipChain), which is not what
            // OpenGL holds: the game's own per-level surfaces are in the stub whenever the producer uploaded them, and
            // they are the ones the reference samples. Applying them here is what keeps a whole-image refresh from
            // replacing the game's mips with the darker blit chain - the SkyFactory 4 atlas took exactly this path
            // after its per-sprite patches and its distant canopy then measured 0.77x the reference's brightness.
            // The serials are dropped first: the blit just overwrote every level, so a level whose capture serial has
            // not changed since the last patch still has to be written again.
            if (this.appliedMipSerials != null) {
                java.util.Arrays.fill(this.appliedMipSerials, Long.MIN_VALUE);
            }
            if (this.appliedMipContentHashes != null) {
                java.util.Arrays.fill(this.appliedMipContentHashes, Long.MIN_VALUE);
            }
            int ownLevels = applyCapturedMipLevels(glTextureId, level.width, level.height);
            if (ownLevels > 0) {
                setSamplerReach(ownLevels);
            }
            commitFullUpload(hash, uploadSerial);
            if (this.pendingLightmapFiledHash != Long.MIN_VALUE) {
                // The copy just put the filed bytes on the device: the light map gate may answer from this
                // fold next frame.
                this.lastLightmapFiledHash = this.pendingLightmapFiledHash;
            }
            dumpMirrorPixels(glTextureId);
            if (!level.owned) {
                // A captured upload is the one source whose arrival is worth counting separately: it says the mirror
                // holds the pixels the game uploaded rather than bytes nothing ever wrote.
                recordCapturedFill(glTextureId, level);
            }
        } finally {
            // Only a buffer this class allocated may be freed: a captured upload belongs to the stub, and freeing it
            // would hand the stub's own memory back to the allocator. The level can be absent and the try above is
            // exactly where that is discovered and refused (captureMiss at the null-level branch), so this guard is
            // not cosmetic: without it the refusal itself threw NullPointerException ("Cannot read field owned
            // because level is null") - measured in the Supersymmetry pack, where Immersive Railroading samples a
            // 1280x720 render target (GL texture 589) whose level record the stub never held, and the throw replaced
            // the honest refusal with a composite failure that named no cause.
            if (level != null && level.owned) {
                MemoryUtil.memFree(level.pixels);
            }
        }
        } finally {
            long facet$elapsed = System.nanoTime() - facet$uploadStart;
            // The bytes this call committed, not the running total: the per-id map used to add the cumulative figure,
            // so its second entry for a name was already wrong even before the total was found to be dead.
            long facet$bytes = this.committedUploadBytes;
            this.committedUploadBytes = 0L;
            synchronized (VulkanGlTexture.class) {
                fullUploads++;
                fullUploadNanos += facet$elapsed;
                fullUploadBytes += facet$bytes;
                fullUploadsByGlId.put(facet$uploadGlId, fullUploadsByGlId.get(facet$uploadGlId) + 1);
                fullUploadBytesByGlId.put(facet$uploadGlId,
                        fullUploadBytesByGlId.get(facet$uploadGlId) + facet$bytes);
            }
        }
        return true;
    }

    /** {@return whether the image's storage is defined and it can be sampled} (audit A04). */
    public boolean hasFullContent() {
        return this.fullContentArrived;
    }

    /**
     * Records that the image has been given its whole content.
     * <p>
     * The registry keeps the same fact in a set of its own, and the two were written by different code: a full supply
     * called the registry, while the descriptor decision asked this object, so the decision kept reading false however
     * many times the image had been supplied whole. One fact, one owner: the registry's marking lands here as well until
     * the set is retired.
     */
    void markFullContentArrived() {
        this.fullContentArrived = true;
    }

    /**
     * {@return the level-0 content fold this image was built from, or Long.MIN_VALUE when that fold is
     * not known}. The registry's adoption check compares it against a re-created texture's filed fold:
     * equality (with every mip level's fold also equal, see {@link #facet$appliedMipContentFold}) means
     * the re-filed bytes are the bytes this image already holds.
     */
    long facet$backlogContentFold() {
        return this.lastBacklogHashValid ? this.lastBacklogHash : Long.MIN_VALUE;
    }

    /** {@return the filed content hash of the mip level this image applied, or Long.MIN_VALUE}. */
    long facet$appliedMipContentFold(int level) {
        if (this.appliedMipContentHashes == null || level < 0
                || level >= this.appliedMipContentHashes.length) {
            return Long.MIN_VALUE;
        }
        return this.appliedMipContentHashes[level];
    }

    /** {@return how many mip levels this image was created with}. */
    int facet$mipLevels() {
        return this.mipLevels;
    }

    /** {@return whether this image's sampler was built for nearest filtering}. */
    boolean facet$nearestFilter() {
        return this.nearestFilter;
    }

    /**
     * Re-points this image's supply bookkeeping at a new GL name whose filed content the registry's
     * adoption check has just proved identical to the content this image already holds (item 17: a
     * resource reload deletes the atlas's GL name and re-files the same sprites under a new one, so the
     * mirror is retired and rebuilt from scratch even though not one byte changed). The serials are read
     * from the new name's capture records, so the head-of-method serial gate in
     * {@link #uploadFromGlTexture} answers "already supplied" for the new name, later writes under it
     * (higher serials) still apply through the normal paths, and the mip application stays serial-gated
     * per level exactly as a completed drain would have left it.
     */
    void facet$adoptSerialsFor(int glTextureId) {
        TextureCaptureStore store = VulkanTextureRegistry.captureStore();
        this.lastUploadSerial = store.textureUploadSerial(glTextureId, 0);
        this.lastAppliedPatchSerial = this.lastUploadSerial;
        this.backlogLevelSerial = Long.MIN_VALUE;
        if (this.appliedMipSerials != null) {
            for (int lvl = 1; lvl < this.appliedMipSerials.length; lvl++) {
                this.appliedMipSerials[lvl] = store.textureUploadSerial(glTextureId, lvl);
            }
        }
        this.encodeLabel = glTextureId;
    }

    /**
     * Writes one region of level 0, leaving the levels above it exactly as they were.
     * <p>
     * Kept for callers that have only level-0 data (and for the CPU contract check). The per-level entry point is
     * {@link #uploadPatchedLevels}, which is what an animated sprite's announcement carries and what keeps the levels
     * a sampler can reach in step with level 0 (audit N07).
     */
    public boolean uploadPatchFromPixels(int pixelWidth, int pixelHeight, int x, int y, java.nio.ByteBuffer rgba) {
        return uploadPatchedLevels(pixelWidth, pixelHeight, x, y, singleSurface(rgba), 1);
    }

    /**
     * Writes a region of each mip level the producer supplied, at that level's own scaled region.
     * <p>
     * This is Minecraft's own contract, mirrored rather than invented: {@code TextureUtil.uploadTextureMipmap} walks
     * {@code data[mipLevel]} and calls {@code glTexSubImage2D(level, x >> level, y >> level, width >> level,
     * height >> level)} for each one, breaking as soon as a scaled extent reaches zero. An animated sprite therefore
     * patches level 0 <em>and</em> every level above it in one call, and the levels the sampler can reach (level 0 and,
     * with this class's {@code maxLod} of 1.0, level 1) stay in the same phase as the frame the game just drew.
     * <p>
     * <b>Levels the producer did not supply keep their previous content</b> - the same thing OpenGL does for the same
     * texture after the same call, because {@code glTexSubImage2D} does not regenerate a chain either. That is why
     * this path does not blit a new chain over the whole image: it would replace the untouched levels with content the
     * GL reference does not have. Each call reports how many mirror levels it left untouched
     * ({@link #mirrorLevelSummary()}), so "level 1 is stale because the producer only sent level 0" is a number in the
     * run rather than a silence.
     * <p>
     * All supplied levels travel in one staging buffer and one command buffer: one submit and one queue drain per
     * patch, not one per level.
     *
     * @param pixelWidth     the level-0 width of the region
     * @param pixelHeight    the level-0 height of the region
     * @param x              the level-0 x offset of the region inside the image
     * @param y              the level-0 y offset of the region inside the image
     * @param levels         per level, the tightly packed RGBA8 rows of that level's region; {@code null} where the
     *                       producer supplied nothing (an entry after a gap is not read)
     * @param suppliedLevels how many entries of {@code levels} are usable, at least 1
     * @return whether the image was written
     * @throws IllegalArgumentException if no usable level was supplied, if a region falls outside the image level, or
     *                                  if a level's buffer does not hold its declared extent (audit N08)
     */
    public boolean uploadPatchedLevels(int pixelWidth, int pixelHeight, int x, int y, java.nio.ByteBuffer[] levels,
            int suppliedLevels) {
        return uploadPatchedLevels(pixelWidth, pixelHeight, x, y, levels, suppliedLevels, -1);
    }

    /**
     * The same patch upload with the source GL name, so the mirror dump can name the levels it just wrote.
     *
     * @param glTextureId the GL name the pixels came from, or {@code -1} when the caller has none; used only by the
     *                    diagnostic dump, which is what makes a per-level census possible after a patch
     */
    public boolean uploadPatchedLevels(int pixelWidth, int pixelHeight, int x, int y, java.nio.ByteBuffer[] levels,
            int suppliedLevels, int glTextureId) {
        requireOwned("a patch upload");
        // A patch writes into levels a queued shared-service upload may still be heading for:
        // the patch must land after the upload it patches, so the queue drains first - the same
        // discipline the deferred patch batch keeps against whole writes, one level up.
        if (!this.patchBatching && context.facet$textureUploadServiceOrNull() != null) {
            context.facet$drainTextureUploads();
        }
        if (levels == null || suppliedLevels <= 0 || levels.length < suppliedLevels) {
            throw new IllegalArgumentException("A patch upload of " + pixelWidth + "x" + pixelHeight + " at " + x + ","
                    + y + " declares " + suppliedLevels + " supplied mip level(s) but carries "
                    + (levels == null ? "no array" : levels.length + " entries"));
        }
        if (pixelWidth <= 0 || pixelHeight <= 0) {
            throw new IllegalArgumentException("A patch upload of " + pixelWidth + "x" + pixelHeight + " pixels has no"
                    + " positive extent, so no texel is addressed");
        }
        if (x < 0 || y < 0 || x + pixelWidth > width || y + pixelHeight > height) {
            // Sticky, like uploadFromImage: a patch over a poisoned mirror is poisoned as well.
            refusePatch("region " + pixelWidth + "x" + pixelHeight + " at " + x + "," + y + " outside the mirror "
                    + width + "x" + height);
            return false;
        }
        final int mirrorLevels = Math.max(1, this.mipLevels);
        // The depth the producer actually supplied, using Minecraft's own break rule: a level whose scaled extent
        // reaches zero is not uploaded, and a null entry means there is no data for that level or any above it. The
        // patch then writes as many of those levels as the mirror has - a producer that supplies more levels than the
        // mirror's chain is counted, not silently truncated.
        int producerDepth = 0;
        for (int level = 0; level < suppliedLevels; level++) {
            if ((pixelWidth >> level) <= 0 || (pixelHeight >> level) <= 0) {
                break;
            }
            if (levels[level] == null) {
                break;
            }
            producerDepth++;
        }
        if (producerDepth == 0) {
            refusePatch("no usable mip level: level 0 is " + (levels[0] == null ? "absent" : "present")
                    + " and the region is " + pixelWidth + "x" + pixelHeight + " at " + x + "," + y);
            return false;
        }
        final int depth = Math.min(producerDepth, mirrorLevels);
        // Every region and every buffer is checked before anything is copied, so a patch that would write past a
        // level or read past a buffer leaves the image untouched instead of half-written (audit N08).
        if (this.patchLevelOffsets.length < depth) {
            this.patchLevelOffsets = new long[depth];
        }
        long[] offsets = this.patchLevelOffsets;
        long[] levelBytes = new long[depth];
        long packed = 0L;
        for (int level = 0; level < depth; level++) {
            int levelWidth = Math.max(1, width >> level);
            int levelHeight = Math.max(1, height >> level);
            int patchWidth = pixelWidth >> level;
            int patchHeight = pixelHeight >> level;
            int levelX = x >> level;
            int levelY = y >> level;
            if (levelX + patchWidth > levelWidth || levelY + patchHeight > levelHeight) {
                refusePatch("level " + level + " region " + patchWidth + "x" + patchHeight + " at " + levelX + ","
                        + levelY + " outside the mirror level " + levelWidth + "x" + levelHeight);
                return false;
            }
            long bytes = requiredUploadBytesFast(patchWidth, patchHeight, levels[level]);
            if (bytes < 0L) {
                bytes = requiredUploadBytes("mip level " + level + " of a patch at " + x + "," + y, patchWidth,
                        patchHeight, levels[level]);
            }
            levelBytes[level] = bytes;
            offsets[level] = packed;
            packed += bytes;
        }

        // All levels in one staging allocation: offsets stay multiples of four because every RGBA8 row is.
        // The allocation is a slice of the staging ring, so a run of patches - the atlas's animated sprites, one per
        // call - does not wait for the previous patch's copy before writing its own bytes.
        long base = reserveStagingSlice(packed);
        for (int level = 0; level < depth; level++) {
            offsets[level] += base;
            putStagingPixels(stagingAddress + offsets[level], levels[level], pixelWidth >> level,
                    pixelHeight >> level);
        }
        if (!stagingCoherent) {
            flushStaging();
        }

        boolean clearedBaseline = facet$canInitializePatchBaseline();
        boolean deferred = this.regionDeferring && this.patchBatching && !clearedBaseline
                && facet$levelsSampled(depth);
        if (deferred) {
            // Recorded later as one copy per level for every sprite of the tick (see flushDeferredRegions); a patch
            // over a region still pending is ordered behind it by flushing first.
            if (facet$overlapsDeferred(x, y, pixelWidth, pixelHeight)) {
                flushDeferredRegions();
            }
            for (int level = 0; level < depth; level++) {
                facet$deferRegion(level, offsets[level], x >> level, y >> level, pixelWidth >> level,
                        pixelHeight >> level);
            }
            this.deferredDepth = Math.max(this.deferredDepth, depth);
        } else {
        journalNote("patch", x, y, pixelWidth, pixelHeight, depth);
        // Anything pending was staged earlier and must reach the image before this patch does.
        flushDeferredRegions();
        VkCommandBuffer commandBuffer;
        if (this.patchBatching) {
            if (this.patchBatch == null) {
                this.patchBatch = context.beginCommands();
            }
            commandBuffer = this.patchBatch;
        } else {
            commandBuffer = context.beginCommands();
        }
        // A native image can be populated entirely by sub-image writes. Give its untouched space a defined value
        // before the first patch, so sampling does not depend on every tile of a sparse atlas being written.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            facet$trace("patch " + pixelWidth + "x" + pixelHeight + " at " + x + "," + y + " depth=" + depth
                    + " baseline=" + clearedBaseline + " level0Was=" + levelLayout(0), commandBuffer);
            if (clearedBaseline) {
                facet$clearPatchBaseline(commandBuffer, stack, barrier);
            }
            for (int level = 0; level < depth; level++) {
                int patchWidth = pixelWidth >> level;
                int patchHeight = pixelHeight >> level;
                int oldLayout = levelLayout(level);
                // A patch reads what is already in the level (it writes a region, not the whole level) and a previous
                // frame may still have it bound for sampling, so both the shader reads and any transfer role are named
                // as sources. A broader source mask only orders more; a missing one is a lost dependency.
                barrier.get(0).sType$Default()
                        .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT
                                | VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        // The layout this level is recorded in. UNDEFINED means nothing has established its content,
                        // and declaring UNDEFINED is then exactly right: there is nothing to preserve.
                        .oldLayout(oldLayout)
                        .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(image);
                barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(commandBuffer, SAMPLING_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);

                region.get(0).bufferOffset(offsets[level]).bufferRowLength(0).bufferImageHeight(0);
                region.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(level).baseArrayLayer(0).layerCount(1);
                region.get(0).imageOffset().set(x >> level, y >> level, 0);
                region.get(0).imageExtent().set(patchWidth, patchHeight, 1);
                vkCmdCopyBufferToImage(commandBuffer, stagingBuffer, image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);

                barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                        .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                        .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0, null, null,
                        barrier);
            }
        } finally {
            // Deferred: submitted and tracked, not waited on the spot. The image holds the levels once the queue
            // reaches this submission - ordered before every later submission the same queue takes - and the fence
            // is what the next staging write awaits before reusing the buffer the copy reads from.
            if (!this.patchBatching) {
                this.outstandingUploadToken = context.facet$submitDeferred(commandBuffer, 0L);
                noteDeferredToken(org.soutalab.facet.vulkan.CrashBreadcrumbs.DEFERRED_UPLOAD_PATCHED_LEVELS);
            }
        }
        }
        this.currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        for (int level = 0; level < depth; level++) {
            setLevelLayout(level, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        if (clearedBaseline) {
            this.fullContentArrived = true;
        }
        recordPatchWrite(depth, producerDepth, mirrorLevels, Math.max(0, producerDepth - mirrorLevels));
        // The per-level write census (R-104) counts the same writes the provenance record above
        // counts, with the staged byte size of each level, so the run summary says which levels
        // the patch population reached and how much it put into them.
        for (int level = 0; level < depth; level++) {
            MipLevelWriteCensus.noteWrite(level, levelBytes[level]);
        }
        // The R-125 rect-hash census marks the same reach as patch-supplied for the watched
        // atlas: a patch's assembled content has no single source buffer to hash.
        AtlasRectHashCensus.notePatched(this, depth);
        boolean wholeImage = x == 0 && y == 0 && pixelWidth >= width && pixelHeight >= height;
        if (!wholeImage && !this.fullContentArrived) {
            // A patch smaller than the image still contributes to it: count the tiles it wrote, and treat the image as
            // fully initialized once every tile has been written at least once. This is what the pack's tiled 8192x8192
            // atlas needs, and it does not weaken the one-patch case, which stays the fast path below.
            wholeImage = noteLevel0Coverage(glTextureId, x, y, pixelWidth, pixelHeight);
        }
        if (wholeImage) {
            // A "patch" that covers level 0 of the image is a full initialization for the level-0 content: the light
            // map arrives this way. Levels above it are still exactly what this patch wrote (the producer's own data
            // where supplied, the previous content elsewhere), which the census above counts.
            if (!this.fullContentArrived) {
                this.fullContentArrived = true;
                if (coverageLogs < 4) {
                    coverageLogs++;
                    System.out.println("[Facet] FACET_MIRROR_COVERAGE glTexture=" + glTextureId + " level0="
                            + this.width + "x" + this.height + " tile=" + COVERAGE_TILE + " tiles="
                            + (this.coverageWidth * this.coverageHeight) + " full=true (the uploads together cover the"
                            + " image, which the single-patch test cannot see)");
                }
            }
        }
        // The dump is the measurement that says which levels this patch actually reached: each level's write count is
        // printed next to whether it is behind level 0, so a patch that covered only level 0 is visible as a number
        // rather than inferred from the code (audit N07). Diagnostic only, and the dump's own caps apply.
        dumpMirrorPixels(glTextureId);
        // The sampler's reach follows the content, not a constant. A mirror that holds the producer's own levels 0..N
        // must let its sampler read them: OpenGL samples up to the game's own GL_TEXTURE_MAX_LEVEL (the pack's
        // mipmapLevels, 4 by default), and the constant clamp of 1 was a claim about a generated chain, not about the
        // game's data. Measured on SkyFactory 4: the atlas's producer supplies five levels per sprite
        // (TextureUtil.uploadTextureMipmap) and all five were applied, yet the mirror's sampler stayed at 1. The
        // terrain pass has its own atlas sampler (VulkanTerrainPipeline.ATLAS_MAX_LOD), so this raise does not move the
        // terrain frame - measured, clamp 1 against clamp 4 on one jar: 0.0002 mean pixel difference - it is the other
        // consumers of the mirror's sampler (GUI, items, entities) that were reading a level the image held and the
        // sampler refused. Raised only, and only once the level-0 coverage is complete, so a half-uploaded atlas is
        // never sampled above the levels it holds; a mirror filled by a whole-image write keeps the generated chain and
        // the default clamp.
        if (this.fullContentArrived && this.deepestOwnLevel > 0) {
            setSamplerReach(this.deepestOwnLevel);
        }
        if (this.fullContentArrived && this.deepestOwnLevel == 0 && !this.mipChainDefined
                && this.samplerMaxLod > 0) {
            // N07's case, acted on. The coverage above completed a mirror whose producer only ever
            // supplied level 0, as patches: no chain was generated here (the whole-image path is the
            // only place that generates one) and no captured or guest levels were applied, so level 1
            // holds no producer's content - yet the default reach, whose stated basis is a generated
            // chain, would let the sampler read it. The terrain atlas on the Amethyst route is filled
            // exactly this way (announcement-skip establishment, depth-1 sprite patches; the run's
            // FACET_MIRROR_PATCH census counts reachUnwritten growing per patch), and its grazing
            // faces sampled the undefined level as flat near-white on Mali, where the readback route's
            // unwritten levels read as zeros and darkened instead (the grass-seam-dots case the lane1
            // reach contract was written for). The reach for patch-only content is the producer's own
            // depth, 0 - the value the frontend contract already names for a shallow image. This is
            // not the lowering setSamplerReach refuses: no reach was ever justified for this content,
            // so nothing justified is shrunk; the default simply never applied to it.
            lowerReachToPatchDepth();
        }
        // The image no longer holds what the last full upload put there, so the hash identifying that content is stale. Without
        // this a later full upload of the same pixels is skipped as a duplicate and the patch survives in a texture that should
        // have been replaced wholesale (audit A06).
        invalidateUploadCache();
        return true;
    }

    /** Records the guest's GL_TEXTURE_MAX_LEVEL cap for this texture's sampler reach (BH11-5). */
    public void setGuestMaxLevel(int maxLevel) {
        this.guestMaxLevelCap = Math.max(0, maxLevel);
    }

    /**
     * Writes one region of one mip level above 0 from a DirectGL guest's own
     * pixels, in that level's own coordinates (BH11-5).
     * <p>
     * A guest glTexImage2D / glTexSubImage2D at level L carries the level's own
     * extent and offsets, which the patch path cannot express - it derives every
     * level's region by shifting a level-0 region - so the write rides the
     * single-level copy the captured-mip path already uses. The sampler's reach
     * then follows the contiguous guest prefix (levels 1..k the guest itself
     * wrote, over a complete level 0), capped by the guest's own
     * GL_TEXTURE_MAX_LEVEL where it set one: content the guest supplied is what
     * GL samples, and a level beyond a gap in the guest's own chain is not
     * content, exactly as in {@link #applyCapturedMipLevels}.
     *
     * @return whether the region was written; a region outside the level, a
     *         level the image does not have, or a short buffer is refused by
     *         name (a capped log line) rather than throwing into the guest's
     *         call, which is where GL would have answered with an error
     */
    public boolean uploadGuestMipLevel(int level, int x, int y, int pixelWidth, int pixelHeight,
                                       java.nio.ByteBuffer rgba) {
        requireOwned("a guest mip level upload");
        int levelWidth = level >= 1 && level < 31 ? Math.max(1, this.width >> level) : 0;
        int levelHeight = level >= 1 && level < 31 ? Math.max(1, this.height >> level) : 0;
        if (level < 1 || level >= this.mipLevels || rgba == null || pixelWidth <= 0 || pixelHeight <= 0
                || x < 0 || y < 0 || x + pixelWidth > levelWidth || y + pixelHeight > levelHeight
                || rgba.remaining() < (long) pixelWidth * pixelHeight * BYTES_PER_PIXEL) {
            if (this.guestLevelRefusalLogs < 4) {
                this.guestLevelRefusalLogs++;
                System.out.println("[Facet] FACET_GUEST_MIP_LEVEL_REFUSED level=" + level + " region="
                        + pixelWidth + "x" + pixelHeight + " at " + x + "," + y + " image=" + this.width
                        + "x" + this.height + " levels=" + this.mipLevels + " texel=" + this.encodeLabel
                        + " (the guest's level write does not fit the mirror level; nothing was written)");
            }
            return false;
        }
        copyMipLevelToImage(rgba, pixelWidth, pixelHeight, level, x, y);
        if (this.guestLevelWritten.length < this.mipLevels) {
            this.guestLevelWritten = java.util.Arrays.copyOf(this.guestLevelWritten, this.mipLevels);
        }
        this.guestLevelWritten[level] = true;
        if (this.fullContentArrived) {
            int prefix = 0;
            for (int l = 1; l < this.mipLevels && this.guestLevelWritten[l]; l++) {
                prefix = l;
            }
            if (prefix > 0) {
                this.deepestOwnLevel = Math.max(this.deepestOwnLevel, prefix);
                int reach = this.guestMaxLevelCap < 0 ? prefix
                        : Math.min(prefix, this.guestMaxLevelCap);
                if (reach > 0) {
                    setSamplerReach(reach);
                }
            }
        }
        return true;
    }

    /**
     * Regenerates this image's mip chain from its level 0, on the guest's
     * glGenerateMipmap (BH11-5).
     * <p>
     * The blit loop itself is {@link #recordMipChain} - the one blit-chain seat
     * this class keeps - but that recording is made inside a whole upload,
     * under an entry contract this call cannot assume: every level in
     * TRANSFER_DST_OPTIMAL, as a fresh image under its first copy has them. A
     * guest's generate call arrives between draws, with each level in whatever
     * layout the last operation left it, so this method first brings every
     * level to the contract's layout from its recorded one, runs the shared
     * chain, and then returns the whole chain - which recordMipChain leaves in
     * TRANSFER_SRC - to the sampling layout in one range barrier. The
     * generated chain keeps
     * this class's generated-chain sampler policy (the reach a whole-image
     * write leaves), which {@link #setSamplerReach}'s contract already states;
     * what changes is that the levels now hold content derived from the
     * current level 0 instead of whatever they were left with.
     */
    public void generateMipChainFromLevel0() {
        requireOwned("a mip chain generation");
        if (this.mipLevels <= 1 || this.width <= 0 || this.height <= 0) {
            return;
        }
        if (this.levelWrites.length == 0 || this.levelWrites[0] == 0) {
            return; // level 0 holds nothing to generate from
        }
        if (context.facet$textureUploadServiceOrNull() != null) {
            context.facet$drainTextureUploads();
        }
        if (this.deferredCount > 0) {
            submitPatchBatch(); // a deferred animation copy must not land after this generation
        }
        VkCommandBuffer commandBuffer = context.beginCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            for (int level = 0; level < this.mipLevels; level++) {
                recordGuestLevelBarrier(barrier, level, levelLayout(level),
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_ACCESS_TRANSFER_WRITE_BIT);
                vkCmdPipelineBarrier(commandBuffer, SAMPLING_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
                setLevelLayout(level, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            }
            recordMipChain(commandBuffer, this.width, this.height, stack);
            // recordMipChain leaves every level in TRANSFER_SRC_OPTIMAL, so one
            // range barrier returns the chain to the sampling layout.
            barrier.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, this.mipLevels, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0,
                    null, null, barrier);
        } finally {
            this.outstandingUploadToken = context.facet$submitDeferred(commandBuffer, 0L);
            noteDeferredToken(org.soutalab.facet.vulkan.CrashBreadcrumbs.DEFERRED_UPLOAD);
        }
        for (int level = 0; level < this.mipLevels; level++) {
            setLevelLayout(level, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        this.currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        this.lastBlitGeneration = this.generation;
        this.mipChainDefined = true;
        for (int level = 1; level < this.mipLevels; level++) {
            MipLevelWriteCensus.noteWrite(level, (long) Math.max(1, this.width >> level)
                    * Math.max(1, this.height >> level) * BYTES_PER_PIXEL);
        }
    }

    /**
     * One level's barrier for the guest-facing recordings above: from the
     * layout the level is recorded in (UNDEFINED names no source accesses) to
     * the layout the recording needs, with the broad source mask
     * {@link #copyMipLevelToImage} keeps - a broader mask only orders more.
     */
    private void recordGuestLevelBarrier(VkImageMemoryBarrier.Buffer barrier, int level, int oldLayout,
                                         int newLayout, int dstAccess) {
        barrier.get(0).sType$Default()
                .srcAccessMask(oldLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0
                        : VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT
                                | VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(dstAccess)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 1, 0, 1);
        BackendCallCounters.noteBarrier();
    }

    /** Only clear a newly allocated, explicitly sized image before any of its levels have received data. */
    private boolean facet$canInitializePatchBaseline() {
        if (this.fullContentArrived || this.width <= 0 || this.height <= 0
                || this.lastBlitGeneration == this.generation) {
            return false;
        }
        for (long writes : this.levelWrites) {
            if (writes != 0L) {
                return false;
            }
        }
        return true;
    }

    /** Clear the untouched mip chain before recording its first patch, in the same ordered submission. */
    private void facet$clearPatchBaseline(VkCommandBuffer commandBuffer, MemoryStack stack,
            VkImageMemoryBarrier.Buffer barrier) {
        journalNote("clear", 0, 0, this.width, this.height, this.mipLevels);
        barrier.get(0).sType$Default()
                .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(this.image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, this.mipLevels, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commandBuffer, SAMPLING_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
        org.lwjgl.vulkan.VkClearColorValue clear = org.lwjgl.vulkan.VkClearColorValue.calloc(stack);
        org.lwjgl.vulkan.VkImageSubresourceRange.Buffer range =
                org.lwjgl.vulkan.VkImageSubresourceRange.calloc(1, stack);
        range.get(0).set(VK_IMAGE_ASPECT_COLOR_BIT, 0, this.mipLevels, 0, 1);
        vkCmdClearColorImage(commandBuffer, this.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, clear, range);
        barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0, null, null, barrier);
    }

    /**
     * Counts one patch's level coverage and writes it onto this object's per-level provenance.
     * <p>
     * The two numbers audit N07 asks for: which levels this write put pixels into, and how many of the levels it did
     * <em>not</em> write are inside the chain the producer was describing. Only the second is a claim about staleness,
     * and it is counted against the producer's own chain depth - the level at which a scaled extent reached zero, the
     * same rule {@code TextureUtil.uploadTextureMipmap} breaks on. Counting against the mirror's level count instead
     * would call the atlas's seven deeper levels "untouched" for a sixteen-by-sixteen sprite whose chain is five
     * levels long: levels the sampler cannot reach and that belong to other sprites' regions. A level above the
     * producer's chain is not stale, it is outside the sprite.
     */
    private void recordPatchWrite(int depth, int producerDepth, int mirrorLevels, int beyondMirror) {
        this.writeSerial++;
        long serial = this.writeSerial;
        if (this.levelWrites.length < mirrorLevels) {
            this.levelWrites = java.util.Arrays.copyOf(this.levelWrites, mirrorLevels);
            this.levelLastWrite = java.util.Arrays.copyOf(this.levelLastWrite, mirrorLevels);
        }
        for (int level = 0; level < depth; level++) {
            this.levelWrites[level]++;
            this.levelLastWrite[level] = serial;
        }
        if (depth > 0) {
            this.levelZeroWriteSerial = serial;
            this.deepestOwnLevel = Math.max(this.deepestOwnLevel, depth - 1);
        }
        synchronized (VulkanGlTexture.class) {
            for (int level = 0; level < depth; level++) {
                if (level < PATCH_LEVEL_HISTOGRAM.length) {
                    PATCH_LEVEL_HISTOGRAM[level]++;
                }
            }
            patchLevelsWritten += depth;
            // Levels inside the producer's chain that this write did not reach, plus levels the producer supplied
            // that this image has no room for. Both are levels the producer believes it patched and the image did not.
            patchLevelsBeyondProducerChain += Math.max(0, producerDepth - depth) + beyondMirror;
            if (depth <= this.samplerMaxLod) {
                // The sampler can read a level this patch did not write. For a producer that supplies its own chain
                // this cannot happen; it is the case N07 names, and it is counted rather than inferred.
                patchReachUnwritten++;
            }
            if (beyondMirror > 0 && patchBeyondMirrorLogs < 4) {
                patchBeyondMirrorLogs++;
                System.out.println("[Facet] FACET_MIRROR_PATCH_BEYOND_MIRROR image=0x"
                        + Long.toHexString(this.image) + " supplied=" + (depth + beyondMirror) + " mirrorLevels="
                        + mirrorLevels + " (the producer patched " + beyondMirror + " level(s) this image does not"
                        + " have; they were not written) logs=" + patchBeyondMirrorLogs);
            }
        }
    }

    private static int patchBeyondMirrorLogs;

    /** The backlog serial this image has already written into itself; see {@link #uploadFromGlTexture}. */
    private long lastAppliedPatchSerial;
    /**
     * The fold ({@link TextureCaptureStore#mixContentHash}) of the filed write sequence this image's level 0
     * was built from by the backlog application in {@link #uploadFromGlTexture}: the base record's hash, then
     * each applied patch's own hash, in application order. Compared against the store's
     * {@link TextureCaptureStore#textureFiledContentHash} for the same level: equality means the filed bytes
     * are already this image's bytes, which is the whole-record hash skip's equivalent for the backlog path -
     * the case a resource reload (F3+T) hits when the atlas is re-stitched sprite by sprite with every sprite
     * identical and every serial new. Maintained only by that branch and dropped by
     * {@link #invalidateUploadCache}, like {@link #lastPixelHash}; meaningful only when
     * {@link #lastBacklogHashValid} is set, which an applied patch without a filed content hash clears.
     */
    private long lastBacklogHash;
    /** Whether {@link #lastBacklogHash} names this image's current level-0 content; see its documentation. */
    private boolean lastBacklogHashValid;
    /**
     * The level write serial whose captured record a budgeted backlog drain has already applied, so a
     * continuation call does not write the same record again ahead of the remaining patches; reset when
     * a drain completes, so the next drain for a newer serial applies its own record first again.
     */
    private long backlogLevelSerial = Long.MIN_VALUE;
    /** Per-level write serials already copied into this image; index = mip level. */
    private long[] appliedMipSerials;
    /**
     * The filed content hash of each mip level at the moment this image applied it, beside
     * {@link #appliedMipSerials}: the serial says the level was supplied, this says what with. It is the
     * per-level half of the identity a retired mirror carries into the registry's adoption check (a
     * re-created texture whose filed hashes all match a retired image's applied hashes holds the same
     * bytes, so the image itself can be re-registered instead of re-supplied). Long.MIN_VALUE means the
     * level's applied content is not named - never applied, or filed without a hash - and no adoption may
     * claim that level.
     */
    private long[] appliedMipContentHashes;

    /** Bounded, so a per-tile upload cannot flood the log. */
    private static int coverageLogs;
    /** The next coverage percentage that prints a progress line, and the bounded count of them. */
    private int coverageNextPercent = 20;
    private static int coverageProgressLogs;

    /**
     * Marks the tiles this patch wrote and answers whether level 0 is now fully covered.
     *
     * <p>{@return true once every tile of the current image has been written}. A patch that lies outside the image, or
     * an image with no size yet, contributes nothing.
     */
    private boolean noteLevel0Coverage(int glTextureId, int x, int y, int patchWidth, int patchHeight) {
        if (this.width <= 0 || this.height <= 0 || patchWidth <= 0 || patchHeight <= 0) {
            return false;
        }
        if (this.level0Coverage == null || this.coverageWidth != this.width || this.coverageHeight != this.height) {
            this.coverageWidth = this.width;
            this.coverageHeight = this.height;
            this.level0Coverage = new java.util.BitSet(
                    ((this.width + COVERAGE_TILE - 1) / COVERAGE_TILE) * ((this.height + COVERAGE_TILE - 1) / COVERAGE_TILE));
        }
        int tilesX = (this.width + COVERAGE_TILE - 1) / COVERAGE_TILE;
        int tilesY = (this.height + COVERAGE_TILE - 1) / COVERAGE_TILE;
        int x0 = Math.max(0, x / COVERAGE_TILE);
        int y0 = Math.max(0, y / COVERAGE_TILE);
        int x1 = Math.min(tilesX, (x + patchWidth + COVERAGE_TILE - 1) / COVERAGE_TILE);
        int y1 = Math.min(tilesY, (y + patchHeight + COVERAGE_TILE - 1) / COVERAGE_TILE);
        for (int ty = y0; ty < y1; ty++) {
            this.level0Coverage.set(ty * tilesX + x0, ty * tilesX + x1);
        }
        int covered = this.level0Coverage.cardinality();
        int total = tilesX * tilesY;
        int percent = total == 0 ? 100 : (int) ((100L * covered) / total);
        if (!this.fullContentArrived && percent >= this.coverageNextPercent && coverageProgressLogs < 8) {
            // Bounded progress, in 20% steps: whether a tiled image is completed by a few large patches or ends up with
            // holes the producer never wrote is a question about the *pattern*, and one line per step answers it. The
            // 8192x8192 E2E atlas is the case this was written for: it stayed below 100% while its coverage kept rising,
            // which distinguishes "some tiles never arrive" from "our patching drops them".
            this.coverageNextPercent = Math.min(100, percent - (percent % 20) + 20);
            coverageProgressLogs++;
            System.out.println("[Facet] FACET_MIRROR_COVERAGE_PROGRESS glTexture=" + glTextureId + " level0="
                    + this.width + "x" + this.height + " patch=" + patchWidth + "x" + patchHeight + " at=" + x + ","
                    + y + " tiles=" + covered + "/" + total + " (" + percent + "%)");
        }
        return covered >= total;
    }

    /** {@return how many writes a level has received}, for the mirror dump's provenance line. */
    private long levelWrites(int level) {
        return level >= 0 && level < this.levelWrites.length ? this.levelWrites[level] : 0L;
    }

    /**
     * Records a whole-image upload: level 0 was copied and every level above it was regenerated from it, so all of
     * them now hold content from this one write and none of them is behind.
     */
    private void recordWholeImageWrite() {
        this.writeSerial++;
        long serial = this.writeSerial;
        int mirrorLevels = Math.max(1, this.mipLevels);
        if (this.levelWrites.length < mirrorLevels) {
            this.levelWrites = java.util.Arrays.copyOf(this.levelWrites, mirrorLevels);
            this.levelLastWrite = java.util.Arrays.copyOf(this.levelLastWrite, mirrorLevels);
        }
        for (int level = 0; level < mirrorLevels; level++) {
            this.levelWrites[level]++;
            this.levelLastWrite[level] = serial;
        }
        this.levelZeroWriteSerial = serial;
    }

    /** {@return whether a level's last write predates the newest level-0 write}, i.e. it is behind level 0. */
    private boolean levelBehind(int level) {
        return level > 0 && level < this.levelLastWrite.length && this.levelLastWrite[level] < this.levelZeroWriteSerial;
    }

    /**
     * {@return one line with the per-level patch census}, so a run says which mip levels the animated writes reached
     * and whether any level the sampler can read was left behind (audit N07).
     * <p>
     * {@code levels=[0:12 1:12 2:12 3:12 4:12]} is a producer that supplies its whole chain - Minecraft's
     * {@code TextureAtlasSprite} generates one per animated frame, and {@code TextureUtil.uploadTextureMipmap} hands
     * every level of it over. {@code levels=[0:12]} alone, with {@code beyondProducerChain} rising, is a producer that
     * supplies level 0 only; its higher levels then hold what the last whole upload or patch put there, which is the
     * same content OpenGL holds for that texture after the same {@code glTexSubImage2D}.
     * <p>
     * {@code samplerReach} is the highest level any sampler in this process was created with (the per-mirror
     * {@link #samplerMaxLod}, whose default is {@link #SAMPLER_MAX_LOD_DEFAULT}) and
     * {@code reachUnwritten} counts the patches that left a level inside that reach unwritten. That number being zero
     * is the guarantee audit N07 asks for: the levels the sampler can reach are the levels the producer patched. The
     * levels above the reach are counted separately and are not a staleness claim - the sampler never reads them, and
     * for a sprite inside the atlas they are other sprites' regions.
     */
    public static String mirrorLevelSummary() {
        synchronized (VulkanGlTexture.class) {
            StringBuilder text = new StringBuilder("levels=[");
            for (int level = 0; level < PATCH_LEVEL_HISTOGRAM.length; level++) {
                if (PATCH_LEVEL_HISTOGRAM[level] > 0) {
                    text.append(level).append(':').append(PATCH_LEVEL_HISTOGRAM[level]).append(' ');
                }
            }
            return text.append("] written=").append(patchLevelsWritten)
                    .append(" beyondProducerChain=").append(patchLevelsBeyondProducerChain)
                    .append(" samplerReach=").append(samplerReachObserved)
                    .append(" reachUnwritten=").append(patchReachUnwritten)
                    .append(" refusals=").append(patchRefusals).toString();
        }
    }

    /**
     * Patches that left a level inside the sampler's reach unwritten.
     * <p>
     * Zero is the N07 guarantee: the sampler blends level 0 with level 1, so a producer that patched level 0 and not
     * level 1 would leave the frame reading last frame's blur. Counted per patch rather than derived, so it cannot be
     * hidden by another patch of the same texture having supplied more levels.
     */
    private static long patchReachUnwritten;

    /** Counts a patch refused before any copy, and prints the reason once so a run says why the mirror did not move. */
    private static void refusePatch(String reason) {
        synchronized (VulkanGlTexture.class) {
            patchRefusals++;
            if (patchRefusalReasons.size() < 8 && patchRefusalReasons.add(reason)) {
                System.out.println("[Facet] FACET_MIRROR_PATCH_REFUSED " + reason
                        + " refusals=" + patchRefusals);
            }
        }
    }

    private static long patchRefusals;
    private static final java.util.Set<String> patchRefusalReasons = new java.util.HashSet<String>();

    /**
     * Validates a pixel buffer against the extent a caller declares for it, and refuses with the reason when the
     * buffer cannot supply that many bytes (audit N08).
     * <p>
     * One place decides the slice every write path uses, so the hash and the copy can never disagree about where the
     * pixels start or how many there are:
     * <ul>
     *   <li>the extent must be positive and its byte count must fit an {@code int};</li>
     *   <li>the buffer must be direct, because the copy takes its native address;</li>
     *   <li>at least {@code width * height * 4} bytes must be readable <em>from the buffer's current position</em>,
     *       which is where {@code MemoryUtil.memAddress} and the absolute-index hash both start. The position and
     *       limit themselves are never modified.</li>
     * </ul>
     *
     * @param what        what is being validated, used in the refusal message
     * @param pixelWidth  the declared width in texels
     * @param pixelHeight the declared height in texels
     * @param pixels      the buffer the pixels would be copied from
     * @return the number of bytes the extent needs, as a {@code long} that is known to fit an {@code int}
     * @throws IllegalArgumentException if the buffer cannot supply the declared extent
     */
    private static long requiredUploadBytesFast(int pixelWidth, int pixelHeight, java.nio.ByteBuffer pixels) {
        if (pixels == null || pixelWidth <= 0 || pixelHeight <= 0 || !pixels.isDirect()) {
            return -1L;
        }
        long area = (long) pixelWidth * (long) pixelHeight;
        if (area > (Integer.MAX_VALUE / BYTES_PER_PIXEL)) {
            return -1L;
        }
        long required = area * (long) BYTES_PER_PIXEL;
        return pixels.remaining() >= (int) required ? required : -1L;
    }

    public static long requiredUploadBytes(String what, int pixelWidth, int pixelHeight, java.nio.ByteBuffer pixels) {
        if (pixels == null) {
            throw new IllegalArgumentException(what + ": no pixel buffer was supplied for a declared extent of "
                    + pixelWidth + "x" + pixelHeight);
        }
        if (pixelWidth <= 0 || pixelHeight <= 0) {
            throw new IllegalArgumentException(what + ": the declared extent " + pixelWidth + "x" + pixelHeight
                    + " is not positive, so no texel is addressed");
        }
        // multiplyExact, not a cast and a comparison. `(long) w * (long) h * 4` still overflows long for
        // w = h = Integer.MAX_VALUE - the product is 2^64 - and a wrapped negative value passes the
        // `required > Integer.MAX_VALUE` test below, so the helper accepted an extent whose byte count was
        // -17179869180 (audit A04). Checked arithmetic refuses the multiplication itself.
        long required;
        try {
            required = Math.multiplyExact(Math.multiplyExact((long) pixelWidth, (long) pixelHeight),
                    (long) BYTES_PER_PIXEL);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException(what + ": the declared extent " + pixelWidth + "x" + pixelHeight
                    + " overflows when converted to RGBA8 bytes, so no byte count can be trusted for it");
        }
        if (required > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(what + ": the declared extent " + pixelWidth + "x" + pixelHeight
                    + " needs " + required + " bytes, which exceeds the largest storable image");
        }
        if (!pixels.isDirect()) {
            throw new IllegalArgumentException(what + ": the pixel buffer is a heap buffer, so its bytes have no"
                    + " native address to copy from; a direct buffer is required");
        }
        int remaining = pixels.remaining();
        if (remaining < (int) required) {
            throw new IllegalArgumentException(what + ": the pixel buffer holds " + remaining + " readable bytes from"
                    + " position " + pixels.position() + " (limit " + pixels.limit() + "), but " + required
                    + " are required for " + pixelWidth + "x" + pixelHeight + " RGBA8 texels");
        }
        return required;
    }

    /**
     * The FNV-1a hash of exactly the bytes a copy of this extent would take: {@code bytes} readable bytes starting at
     * the buffer's current position (audit N08).
     * <p>
     * The hash decides whether an upload is skipped as a duplicate, so it has to describe the same slice
     * {@code MemoryUtil.memAddress} hands the copy. Hashing from absolute index 0 while the copy starts at the
     * position made a payload whose bytes before the position were unchanged look like the old content: the window
     * ended before the changed texels, the hash matched, and the new pixels were never uploaded. The caller's
     * position and limit are not modified.
     *
     * @param pixels the buffer the copy would read
     * @param bytes  the number of bytes the copy would read, already validated against {@code pixels.remaining()}
     * @return the hash of that slice
     */
    public static long hashUploadSlice(java.nio.ByteBuffer pixels, int bytes) {
        if (pixels == null || bytes < 0 || bytes > pixels.remaining()) {
            throw new IllegalArgumentException("A slice hash of " + bytes + " bytes does not fit the buffer's "
                    + (pixels == null ? "missing storage" : pixels.remaining() + " readable bytes"));
        }
        final int base = pixels.position();
        long hash = 1469598103934665603L;
        int i = 0;
        if (pixels.isDirect()) {
            // Eight bytes per step from the buffer's memory: the byte-at-a-time checked get was ~5% of the client
            // thread while a world was entered (JFR leg entry-jfr2). The value only has to be stable within the
            // process - it is compared against the hash of the previous upload, never stored.
            long address = org.lwjgl.system.MemoryUtil.memAddress(pixels); // already at position, i.e. base
            for (; i + 8 <= bytes; i += 8) {
                hash = (hash ^ org.lwjgl.system.MemoryUtil.memGetLong(address + i)) * 1099511628211L;
            }
        }
        for (; i < bytes; i++) {
            hash = (hash ^ (pixels.get(base + i) & 0xFF)) * 1099511628211L;
        }
        return hash;
    }

    /**
     * As {@link #uploadFromImage(int, int, java.nio.ByteBuffer)}, with the GL name the pixels belong to.
     * <p>
     * The name is what the diagnostic switches are keyed on, and this path had none to give: {@code mirrorPoisonFlat},
     * {@code mirrorPoison} and {@code mirrorEncode} were armed only by {@link #uploadFromGlTexture}, so a mirror whose
     * content arrived from an announcement or from the upload the stub captured could not be poisoned - which is
     * exactly the population a GL-less run's textures belong to. With the name supplied, "does this draw sample this
     * image" is a question the frame answers for a GUI texture the same way it already did for the atlas.
     */
    public boolean uploadFromNamedImage(int glTextureId, int pixelWidth, int pixelHeight, java.nio.ByteBuffer rgba) {
        // The poisons are STICKY: they are set here and never cleared, so a later write through any path - the
        // announced image, the captured surface, a readback - cannot put the real pixels back and make a poisoned run
        // look like a run that never sampled this image. Measured at draw time is the only measurement that counts.
        this.poisonColour = poisonFor(glTextureId);
        this.flatPoisonColour = flatPoisonFor(glTextureId);
        this.encodeLabel = glTextureId;
        return uploadFromImage(pixelWidth, pixelHeight, rgba);
    }

    private void invalidateUploadCache() {
        this.lastPixelHashValid = false;
        this.lastUploadSerial = -1L;
        this.lastBacklogHashValid = false;
        // The mirror's content claim is being dropped, so the light map gate's fold goes with it.
        this.lastLightmapFiledHash = Long.MIN_VALUE;
    }

    /** Cache the accepted transfer, not the intent to perform one. GPU completion is the context's separate contract. */
    private void commitFullUpload(long hash, long uploadSerial) {
        this.lastPixelHash = hash;
        this.lastPixelHashValid = true;
        this.lastUploadSerial = uploadSerial;
        this.fullContentArrived = true;
        // The image's own extent, which is what the copy just wrote: the level was recreated to it above when the two
        // disagreed, so reading it here is the size the device now holds rather than the size the capture claimed.
        this.committedUploadBytes = (long) this.width * (long) this.height * BYTES_PER_PIXEL;
    }

    /**
     * Uploads pixels the caller already has, without reading anything back from OpenGL.
     * <p>
     * This is the ownership path: an upload through the game's utility arrives with its image in hand, so the mirror can be
     * built from the same data GL is about to be given rather than from a readback of what GL received. It deliberately does
     * **not** mirror OpenGL's mip levels - that needs the readback - so the registry uses it only when
     * {@code facet.vulkan.mirrorGlMips} is off, which is the default and what every run in this project has measured.
     * <p>
     * Additive rather than extracted on purpose: the readback path has early returns and diagnostics of its own, and pulling a
     * shared middle out of it left the file not compiling the first time this was attempted.
     *
     * @return whether the image was written, false when the content was already there
     */
    public boolean uploadFromImage(int pixelWidth, int pixelHeight, java.nio.ByteBuffer rgba) {
        requireOwned("a whole-image upload");
        requireAlive();
        if (VulkanTextureFault.shouldFail("mirror-image:" + this.encodeLabel)) {
            // Item 432: the announced whole-image entry (and with it uploadFromNamedImage, which delegates
            // here) consults the fault injector before anything is validated, hashed or copied. The answer is
            // the same false a hash skip gives, so the registry counts the upload as skipped and does not mark
            // the texture fully initialized - and because neither the pixel hash nor the upload serial moved,
            // nothing presents the previous content as this upload's result and the next ask retries. The
            // refusal itself is not remembered (see uploadFromGlTexture's note).
            return false;
        }
        // The hash and the copy read the same slice: the declared extent must fit the buffer's remaining bytes from
        // its current position, which is where MemoryUtil.memAddress starts (audit N08). Validated before the hash, so
        // a short buffer is refused by name instead of hashing past its end and copying native bytes nothing owns.
        long required = requiredUploadBytes("a whole-image upload of " + pixelWidth + "x" + pixelHeight, pixelWidth,
                pixelHeight, rgba);
        long hash = hashUploadSlice(rgba, (int) required);
        if (this.lastPixelHashValid && hash == lastPixelHash && pixelWidth == width && pixelHeight == height) {
            this.imageUploadsSkipped++;
            return false;
        }
        if (pixelWidth != width || pixelHeight != height) {
            recreateImageResources(pixelWidth, pixelHeight);
        }
        invalidateUploadCache();
        copyToImage(rgba, pixelWidth, pixelHeight, 0);
        // A direct producer has no captured-write serial. Its success cannot retain the serial of a different source.
        commitFullUpload(hash, -1L);
        // The announcement path: this is where the light map and the direct-held textures arrive whole, so a dump here
        // says whether the image the descriptors sample got those pixels. The name is the one the caller announced the
        // image under, not a constant: every file used to be written as `mirror-gl-1-...`, so the sixty-four 256x256
        // canvases of a splash leg were indistinguishable by name and the splash's own logo canvas - the image the
        // mirrored logo has to be read from - could not be found among them.
        dumpMirrorPixels(this.encodeLabel);
        return true;
    }

    /**
     * As {@link #uploadFromImage(int, int, java.nio.ByteBuffer)}, but the caller's pixels are
     * applied even when this image's last committed pixel hash already equals theirs.
     * <p>
     * The hash {@link #uploadFromImage} skips on is committed when an upload is <em>accepted</em>
     * - for a service-routed upload that is at enqueue time, before the deferred batch has read
     * the source bytes - so the hash can claim content the device image never received. The
     * light map is the measured case (q-facet-v040-0891): established from an all-zero owner
     * array, its per-tick announcements kept committing fresh hashes while the mirror kept the
     * establishment zeros, and every later honest re-supply was hash-skipped as "already
     * there". The per-frame light map refresh therefore re-supplies through this door, whose
     * cache invalidation makes the copy unconditional; the hash still earns its skip on every
     * path whose acceptance is a completed copy.
     *
     * @return whether the image was written
     */
    public boolean uploadFromImageUnconditional(int pixelWidth, int pixelHeight, java.nio.ByteBuffer rgba) {
        invalidateUploadCache();
        return uploadFromImage(pixelWidth, pixelHeight, rgba);
    }

    /**
     * The native {@code VkImageView} handle of this texture, for {@code VkDescriptorImageInfo}.
     * <p>
     * The handle is a plain {@code long} because LWJGL 3.4 removed the non-dispatchable Vulkan handle wrapper
     * classes ({@code VkImageView}, {@code VkSampler}, ...); only dispatchable handles such as {@code VkDevice}
     * still have Java types. It stays valid until {@link #delete()} or until an upload resizes the image (a resize
     * creates a new view, so any descriptor holding the old handle must be rewritten by calling
     * {@code VulkanTerrainPipeline.bindTextures} again).
     *
     * @return the image view handle
     */
    public long view() {
        logZeroHandle("view");
        return view;
    }

    /** {@return the mirror image handle} - diagnostics read the pixels behind the descriptor. */
    public long image() {
        return image;
    }

    /**
     * {@return this mirror's construction serial} (item 529, instrument I1): the identity the
     * cross-seat instruments (the R-161 portal ring among them) compare, because a GL name is
     * reused and a VkImage handle is recycled while the serial is neither.
     */
    public long instanceSerial() {
        return this.instanceSerial;
    }

    /**
     * Reports a mirror whose view or sampler is null at the moment a descriptor reads it.
     * <p>
     * Only the pathological case is printed: a descriptor built from handle 0 samples as nothing at all, which is what a
     * black texture looks like from the frame while the image itself holds the right pixels - the one combination the
     * mirror dump and the poison test cannot see. Silent while {@code facet.vulkan.handleLog} is unset.
     */
    private void logZeroHandle(String what) {
        if (!HANDLE_LOG || (view != 0L && sampler != 0L) || zeroHandleLogs >= 40) {
            return;
        }
        zeroHandleLogs++;
        System.out.println("[Facet] FACET_ZERO_HANDLE read=" + what
                + " obj=" + Integer.toHexString(System.identityHashCode(this))
                + " size=" + this.width + "x" + this.height
                + " view=" + Long.toHexString(this.view) + " sampler=" + Long.toHexString(this.sampler)
                + " deleted=" + this.deleted + " full=" + this.fullContentArrived);
    }

    /** Identity for caches: the view plus the generation, so a reused handle cannot resurrect a stale entry. */
    public long key() {
        return ((this.view * 31L) ^ this.generation) * 31L + samplingLayout();
    }

    /** Marks this wrapper as standing for one of the renderer's pair images; see {@link #samplingLayout()}. */
    public void notePairImage(boolean pairImage) {
        this.pairImage = pairImage;
    }

    private boolean pairImage;

    /**
     * {@return the layout a descriptor written from this wrapper should declare}.
     * <p>
     * {@code SHADER_READ_ONLY_OPTIMAL} unless this wrapper stands for a pair image, in which case it declares
     * {@code GENERAL} - which is a legal layout for a sampled image and the layout the pair's pass and its hand-back
     * leave the image in. Pair images stay in {@code GENERAL} unconditionally: round 254's legs
     * r212-world-hud38/39 measured the consistent pair at one {@code VUID-vkCmdDraw-None-09600} message against
     * ten for an inconsistent one.
     */
    public int samplingLayout() {
        return this.pairImage
                ? VK_IMAGE_LAYOUT_GENERAL
                : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    }

    /**
     * {@return the layout this wrapper last recorded for its image, as a name}.
     * <p>
     * A descriptor written from this wrapper carries {@code currentLayout} as {@code VkDescriptorImageInfo.imageLayout},
     * so this is the value {@code VUID-vkCmdDraw-None-09600} compares against the image's actual layout. Named rather
     * than numeric so a line that prints it can be read without a table.
     */
    public String currentLayoutName() {
        switch (this.currentLayout) {
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED: return "UNDEFINED";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL: return "GENERAL";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL: return "SHADER_READ_ONLY";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL: return "TRANSFER_SRC";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL: return "TRANSFER_DST";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL: return "COLOR_ATTACHMENT";
            default: return "layout" + this.currentLayout;
        }
    }

    /**
     * The native {@code VkSampler} handle of this texture, for {@code VkDescriptorImageInfo}. See {@link #view()}
     * for why the handle is a {@code long}. It stays valid until {@link #delete()}.
     *
     * @return the sampler handle
     */
    public long sampler() {
        logZeroHandle("sampler");
        return sampler;
    }

    /** {@return the highest mip level this mirror's sampler may read}, i.e. the {@code maxLod} it was created with. */
    public int samplerMaxLod() {
        return this.samplerMaxLod;
    }

    /**
     * {@return this mirror's effective sampler state as one diagnostic token} (item 9 / q-facet-v040-0711).
     * <p>
     * The {@code FACET_SAMPLER_FILTER} line prints only when a sampler is rebuilt, so a texture whose
     * parameters never change after creation - the underwater overlay's 16x16 mirror is the measured
     * case - never gets a line at all, and its magnification filter stayed unattributable across three
     * legs (leg688/695/709s). This reads the fields the sampler is actually built from, so a fill-time
     * readout (the watched {@code FACET_MIRROR_SOURCE} line) can carry the attribution regardless of
     * whether a rebuild ever happened.
     */
    public String samplerAttribution() {
        return "mag=" + (this.nearestFilter ? "NEAREST" : "LINEAR")
                + " min=" + (this.nearestMinFilter ? "NEAREST" : "LINEAR")
                + " mipmap=" + (this.mipmapNearest ? "NEAREST" : "LINEAR")
                + " wrap=" + (this.wrapRepeatU ? "REPEAT" : "CLAMP") + "/" + (this.wrapRepeatV ? "REPEAT" : "CLAMP")
                + " maxLod=" + this.samplerMaxLod
                + " aniso=" + this.samplerAnisotropy;
    }

    /**
     * The anisotropy pair this texture's sampler is built with: the recorded request
     * resolved against the device that owns the sampler (BH-32, see {@link SamplerAnisotropy}).
     */
    private SamplerAnisotropy.Resolved anisotropyResolved() {
        SamplerAnisotropy.Resolved resolved = SamplerAnisotropy.resolve(this.samplerAnisotropy,
                context.samplerAnisotropyEnabled(), context.maxSamplerAnisotropy());
        if (resolved.enabled()) {
            SAMPLER_ANISOTROPY_ENABLED.incrementAndGet();
        }
        return resolved;
    }

    /**
     * {@return the anisotropy a sampler sampling this texture is effectively built with} -
     * the recorded request resolved against the device, exactly 1.0 when disabled. The
     * terrain seats that build their own atlas sampler (the Lane 1 frontend, the terrain
     * pipeline) read this so the value they apply is the mirror's own answer, resolved
     * once at the seat that holds the record, not a second decision at the second seat.
     */
    public float effectiveAnisotropy() {
        return SamplerAnisotropy.resolve(this.samplerAnisotropy,
                context.samplerAnisotropyEnabled(), context.maxSamplerAnisotropy()).maxAnisotropy();
    }

    /** The recorded-parameter version this texture's sampler state was last confirmed against. */
    private int confirmedParameterVersion = -1;

    public void confirmSamplerStateFromRecord(int glTextureId) {
        if (glTextureId <= 0) {
            return;
        }
        // Nothing has changed in this texture's recorded parameters since the last confirmation, so the four to six
        // lookups below (and the sampler rebuild they gate) cannot find anything new. The version is bumped by the
        // stub where the record is written, which is the only way these values move - so BH-23's requirement holds.
        int parameterVersion = VulkanTextureRegistry.captureStore().textureParameterVersion(glTextureId);
        if (parameterVersion == this.confirmedParameterVersion) {
            return;
        }
        // The version is consumed only once the rebuild below has actually happened (or turned out to be
        // unnecessary). Consuming it here, before the rebuild, made a failed vkCreateSampler permanent:
        // the version said "confirmed" and the parameter fields said "new", while the sampler itself was
        // the 0 the retire had left behind, and no later lookup ever retried.
        // BH-23: this used to be a one-shot (`wrapConfirmed`), so a texture whose filter or wrap changed *after* its
        // first draw kept the old sampler for the rest of its life, and the full minification meaning never reached it.
        // It now re-consults on every lookup and rebuilds only when something actually differs, which is what makes
        // "the game changed the parameter" a thing the mirror can see. The cost is four record lookups and compares on
        // a path that already does several map lookups.
        if (!this.wrapConfirmed) {
            this.wrapConfirmed = true;
        }
        boolean repeatU = VulkanTextureRegistry.captureStore().textureParameter(glTextureId,
                org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S) == org.lwjgl.opengl.GL11.GL_REPEAT;
        boolean repeatV = VulkanTextureRegistry.captureStore().textureParameter(glTextureId,
                org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T) == org.lwjgl.opengl.GL11.GL_REPEAT;
        // The filters, which this method did not consult when it was written for the wrap alone. The ordering that
        // hid them is the same one: a texture's parameters are set after the upload that creates its mirror, and
        // nearestFilterFor falls back to the write-shape inference when nothing is recorded yet - which answers
        // LINEAR for a whole-image upload, and the block atlas is uploaded exactly that way. A GUI item at scale 3-4
        // is magnified, so LINEAR magnification is what "the icons are the right shape but low resolution" is.
        boolean magRecorded = VulkanTextureRegistry.captureStore().textureParameterRecorded(glTextureId,
                org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER);
        boolean minRecorded = VulkanTextureRegistry.captureStore().textureParameterRecorded(glTextureId,
                org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER);
        boolean magNearest = this.nearestFilter;
        boolean minNearest = this.nearestMinFilter;
        if (magRecorded) {
            magNearest = VulkanTextureRegistry.captureStore().textureParameter(glTextureId,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER) == org.lwjgl.opengl.GL11.GL_NEAREST;
        }
        boolean mipmapNearest = this.mipmapNearest;
        int recordedMinFilter = -1;
        if (minRecorded) {
            int min = VulkanTextureRegistry.captureStore().textureParameter(glTextureId,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER);
            recordedMinFilter = min;
            minNearest = min == org.lwjgl.opengl.GL11.GL_NEAREST
                    || min == org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST
                    || min == org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_LINEAR;
            // The mipmap mode is the other half of the same enum: 9984/9985 pick one level (NEAREST), 9986/9987 blend
            // two (LINEAR). The non-mipmap filters (9728/9729) say nothing about it, so they leave it as it was.
            if (min == org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST
                    || min == org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_NEAREST) {
                mipmapNearest = true;
            } else if (min == org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_LINEAR
                    || min == org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_LINEAR) {
                mipmapNearest = false;
            }
        }
        // The sampler's reach, from the game's own GL_TEXTURE_MAX_LEVEL when it was recorded. The stub records every
        // pname except the border colour, and TextureUtil.allocateTextureImpl sets MAX_LEVEL from the texture's
        // mipmapLevels - so this is the one place the mirror can learn that a texture has *no* mip chain. The font
        // sheet is the case: allocateTexture(id, w, h) allocates level 0 only, GL samples level 0 only, and the
        // mirror's generated level 1 is a blur GL does not have. The record is authoritative here and may lower the
        // reach (unlike setSamplerReach, which only raises it for content the game wrote); the block atlas records 4,
        // which is the reach its own per-level content already justified, so the terrain measurement is unchanged.
        boolean maxLevelRecorded = VulkanTextureRegistry.captureStore().textureParameterRecorded(glTextureId,
                GL_TEXTURE_MAX_LEVEL);
        int recordedMaxLevel = maxLevelRecorded
                ? VulkanTextureRegistry.captureStore().textureParameter(glTextureId, GL_TEXTURE_MAX_LEVEL) : -1;
        // A recorded non-mipmap min filter (GL_NEAREST/GL_LINEAR) is GL's own statement that only the base level is
        // sampled, whatever chain the mirror generated: the panorama faces and viewport texture are the measured
        // case (default reach 1 blended generated mip 1 into the menu background). It wins over MAX_LEVEL, and a
        // later mipmap filter restores the reach the record otherwise justifies.
        boolean nonMipmapMinFilter = minRecorded
                && (recordedMinFilter == org.lwjgl.opengl.GL11.GL_NEAREST
                        || recordedMinFilter == org.lwjgl.opengl.GL11.GL_LINEAR);
        int desiredReach = desiredSamplerReach(this.samplerMaxLod, nonMipmapMinFilter, maxLevelRecorded,
                recordedMaxLevel, this.mipLevels, this.reachForcedByMinFilter);
        boolean reachChanges = desiredReach != this.samplerMaxLod;
        // BH-32: the anisotropy request, from the same record as the filters above. The capture
        // seat records the float spellings rounded to the int record (FacetGllessHint), so the
        // recorded int is the request; an unrecorded parameter is GL's initial value 1.0, which
        // resolves to the historical disabled sampler, so a texture the game never asked about
        // is rebuilt never and changed not at all.
        boolean anisotropyRecorded = VulkanTextureRegistry.captureStore().textureParameterRecorded(glTextureId,
                SamplerAnisotropy.GL_TEXTURE_MAX_ANISOTROPY_EXT);
        float recordedAnisotropy = anisotropyRecorded
                ? VulkanTextureRegistry.captureStore().textureParameter(glTextureId,
                        SamplerAnisotropy.GL_TEXTURE_MAX_ANISOTROPY_EXT)
                : SamplerAnisotropy.DISABLED;
        boolean anisotropyChanges = recordedAnisotropy != this.samplerAnisotropy;
        if (repeatU == this.wrapRepeatU && repeatV == this.wrapRepeatV
                && magNearest == this.nearestFilter && minNearest == this.nearestMinFilter
                && mipmapNearest == this.mipmapNearest && !reachChanges && !anisotropyChanges) {
            this.confirmedParameterVersion = parameterVersion;
            return;
        }
        String source = "mag=" + (magRecorded ? "record" : "inference") + " min=" + (minRecorded ? "record" : "inference");
        String was = "wasMag=" + (this.nearestFilter ? "NEAREST" : "LINEAR")
                + " wasMin=" + (this.nearestMinFilter ? "NEAREST" : "LINEAR")
                + " wasRepeatU=" + this.wrapRepeatU + " wasRepeatV=" + this.wrapRepeatV;
        // The replacement is built before anything is mutated or retired. If vkCreateSampler fails, the
        // exception leaves this texture exactly as it was - old sampler live, parameter fields and the
        // confirmed version untouched - and the next lookup retries the rebuild, instead of the texture
        // sampling through sampler 0 for the rest of its life.
        boolean prevWrapRepeatU = this.wrapRepeatU;
        boolean prevWrapRepeatV = this.wrapRepeatV;
        boolean prevNearestFilter = this.nearestFilter;
        boolean prevNearestMinFilter = this.nearestMinFilter;
        boolean prevMipmapNearest = this.mipmapNearest;
        float prevAnisotropy = this.samplerAnisotropy;
        int reachWas = this.samplerMaxLod;
        boolean prevReachForcedByMinFilter = this.reachForcedByMinFilter;
        this.wrapRepeatU = repeatU;
        this.wrapRepeatV = repeatV;
        this.nearestFilter = magNearest;
        this.nearestMinFilter = minNearest;
        this.mipmapNearest = mipmapNearest;
        this.samplerAnisotropy = recordedAnisotropy;
        if (reachChanges) {
            this.samplerMaxLod = desiredReach;
        }
        this.reachForcedByMinFilter = nonMipmapMinFilter;
        long createdSampler;
        try {
            createdSampler = createSamplerHandle();
        } catch (RuntimeException failure) {
            this.wrapRepeatU = prevWrapRepeatU;
            this.wrapRepeatV = prevWrapRepeatV;
            this.nearestFilter = prevNearestFilter;
            this.nearestMinFilter = prevNearestMinFilter;
            this.mipmapNearest = prevMipmapNearest;
            this.samplerAnisotropy = prevAnisotropy;
            this.samplerMaxLod = reachWas;
            this.reachForcedByMinFilter = prevReachForcedByMinFilter;
            throw failure;
        }
        retireSampler();
        this.sampler = createdSampler;
        this.confirmedParameterVersion = parameterVersion;
        if (minRecorded) {
            SAMPLER_MIN_FROM_RECORD.incrementAndGet();
        }
        if (mipmapNearest) {
            SAMPLER_MIPMAP_NEAREST.incrementAndGet();
        }
        if (anisotropyChanges && anisotropyResolved().wantedButUnsupported()) {
            // BH-32: the request is real but this device cannot serve it. Counted on the
            // census surface and named once in the log - never silently dropped, never
            // an exception on a texture-parameter path.
            SamplerAnisotropy.noteWantedButUnsupported();
            if (ANISOTROPY_UNSUPPORTED_NOTED.compareAndSet(false, true)) {
                System.out.println("[Facet] FACET_SAMPLER_ANISOTROPY requested=" + recordedAnisotropy
                        + " but the device was not created with the samplerAnisotropy feature;"
                        + " samplers stay disabled (the count is in the sampler filter census)");
            }
        }
        this.generation++;
        facet$noteHandlesChanged();
        System.out.println("[Facet] FACET_SAMPLER_FILTER glTexture=" + glTextureId + " repeatU=" + repeatU
                + " repeatV=" + repeatV + " mag=" + (this.nearestFilter ? "NEAREST" : "LINEAR")
                + " min=" + (this.nearestMinFilter ? "NEAREST" : "LINEAR")
                + " mipmapMode=" + (this.mipmapNearest ? "NEAREST" : "LINEAR") + " maxLod=" + this.samplerMaxLod
                + " aniso=" + this.samplerAnisotropy
                + (reachChanges ? " (maxLod was " + reachWas + ", now " + desiredReach
                        + (nonMipmapMinFilter ? " from the recorded non-mipmap min filter"
                                : " from the record's GL_TEXTURE_MAX_LEVEL " + recordedMaxLevel) + ")" : "")
                + " (" + source + "; the sampler was built before the game set it) " + was);
    }

    /**
     * The sampler reach the recorded parameters justify. Pure, so the contract test drives it without a device.
     * A non-mipmap min filter samples the base level only in GL, so it forces reach 0 even when the mirror
     * generated a chain; a recorded {@code GL_TEXTURE_MAX_LEVEL} otherwise caps the reach at the game's chain;
     * and when a min filter that forced 0 later becomes a mipmap filter, the default reach returns.
     */
    static int desiredSamplerReach(int currentReach, boolean nonMipmapMinFilter, boolean maxLevelRecorded,
            int recordedMaxLevel, int mipLevels, boolean reachForcedByMinFilter) {
        if (nonMipmapMinFilter) {
            return 0;
        }
        if (maxLevelRecorded && recordedMaxLevel >= 0) {
            return Math.max(0, Math.min(recordedMaxLevel, Math.max(1, mipLevels) - 1));
        }
        if (reachForcedByMinFilter) {
            return SAMPLER_MAX_LOD_DEFAULT;
        }
        return currentReach;
    }

    /**
     * Retires the current sampler for a recreate: a descriptor recorded earlier this frame, in a command buffer that is
     * still open, can name it (E2E-E leg e2ee-amd10: "VkSampler ... was destroyed which was used by VkDescriptorSet").
     */
    private void retireSampler() {
        if (this.sampler != 0L) {
            final long retiredSampler = this.sampler;
            final VkDevice device = this.context.device();
            this.context.noteImageViewRetired(retiredSampler);
            VulkanRetireQueue.retire(device.address(), () -> org.lwjgl.vulkan.VK10.vkDestroySampler(device, retiredSampler, null));
            this.sampler = 0L;
        }
    }

    /**
     * Forces this mirror's sampler reach, whatever its content, for the measurement that separates the reach from the
     * content: the per-level path raises the reach as a side effect of holding the game's levels, so a control that
     * disables the content also disables the reach and cannot tell the two apart. Diagnostic only - a reach the
     * content does not back is exactly what the clamp exists to prevent.
     */
    public void forceSamplerReach(int maxLod) {
        setSamplerReach(maxLod);
    }

    /**
     * Raises this mirror's sampler reach to a level its content actually holds, recreating the sampler.
     * <p>
     * Never lowered here: a later write through a shallower path (an announcement carrying level 0 only) must not
     * shrink a reach the game's own chain justified, and the clamp's purpose - never reading a level no producer
     * wrote - is served by the caller only ever passing a level it has content for.
     */
    private void setSamplerReach(int maxLod) {
        // Every caller passes a level it has content for (the game's captured levels, a per-level
        // upload, a patch that supplied its own chain), so reaching this method at all is the record
        // that levels above a shallow patch's depth are defined for this image.
        this.mipChainDefined = true;
        int wanted = Math.max(0, Math.min(maxLod, Math.max(1, this.mipLevels) - 1));
        if (wanted <= this.samplerMaxLod) {
            return;
        }
        int reachWas = this.samplerMaxLod;
        this.samplerMaxLod = wanted;
        long createdSampler;
        try {
            createdSampler = createSamplerHandle();
        } catch (RuntimeException failure) {
            // Leave the reach at the value the live sampler was built with, so a later call retries
            // instead of seeing wanted <= samplerMaxLod and concluding the work is already done - the
            // shape that used to strand the texture on sampler 0 after one failed vkCreateSampler.
            this.samplerMaxLod = reachWas;
            throw failure;
        }
        retireSampler();
        this.sampler = createdSampler;
        // The sampler is one of the descriptor's inputs, and the descriptor caches key on key() - the view and the
        // generation. Without this bump a set written before the reach changed would keep naming the sampler just
        // destroyed, which validation reports and sampling reads as undefined. Bumped after the new sampler exists,
        // so a reader that sees the new key also sees a live handle.
        this.generation++;
        facet$noteHandlesChanged();
        System.out.println("[Facet] FACET_SAMPLER_REACH glTextureReach=" + wanted + " imageLevels=" + this.mipLevels
                + " (the mirror holds the game's own levels 0.." + wanted + "; a generated chain keeps the default "
                + SAMPLER_MAX_LOD_DEFAULT + ")");
    }

    /**
     * Sets this mirror's reach to the patch producer's depth (level 0) when nothing ever defined a
     * level above it; see the call in {@link #uploadPatchedLevels}. Mirrors {@link #setSamplerReach}'s
     * sampler recreation and generation bump, so a descriptor keyed on the old sampler is rebuilt
     * against the new one.
     */
    private void lowerReachToPatchDepth() {
        int reachWas = this.samplerMaxLod;
        this.samplerMaxLod = 0;
        if (this.sampler != 0L) {
            long createdSampler;
            try {
                createdSampler = createSamplerHandle();
            } catch (RuntimeException failure) {
                // As in setSamplerReach: leave the reach at the value the live sampler was built
                // with, so the state never claims a clamp the sampler does not hold.
                this.samplerMaxLod = reachWas;
                throw failure;
            }
            retireSampler();
            this.sampler = createdSampler;
        }
        this.generation++;
        facet$noteHandlesChanged();
        System.out.println("[Facet] FACET_SAMPLER_REACH glTextureReach=0 (patch-only supply: no"
                + " generated chain and no producer levels above 0, so the default reach would"
                + " sample an undefined level)");
    }

    /**
     * Fills this mirror from the per-level surfaces a producer captured, one level at a time, instead of writing
     * level 0 and regenerating the chain with a whole-image blit.
     * <p>
     * The difference is content, not cost: OpenGL's atlas levels above 0 are generated per sprite
     * ({@code TextureAtlasSprite.generateMipmaps}) and uploaded level by level by
     * {@code TextureUtil.uploadTextureMipmap}, so GL's level 4 is a per-sprite average. A blit of the whole image
     * averages across sprite borders and produced the flat, red-shifted near-horizon band fog-path measured
     * ({@code (102.0,63.0,58.0)} against the reference's {@code (112.9,110.7,99.7)}). This entry point hands each
     * captured level to the per-level patch writer, which already writes every level at its own scaled extent with
     * its own barriers (audit N07), so the levels the sampler can reach are the game's own data.
     *
     * @param levelCount the number of levels supplied, level 0 first, each {@code base >> level} in extent
     * @return the number of levels applied, or 0 when the content was already in the image; 1 means the caller
     *         supplied level 0 only and the ordinary whole-image path ran, leaving the chain generated here
     */
    public int uploadCapturedLevels(int glTextureId, int baseWidth, int baseHeight,
            java.nio.ByteBuffer[] levels, int levelCount) {
        if (levels == null || levelCount <= 0 || levels[0] == null) {
            throw new IllegalArgumentException("A per-level upload needs at least level 0, but got "
                    + (levels == null ? "no array" : levelCount + " level(s)"));
        }
        if (levelCount <= 1) {
            // The single-level arm delegates to the unnamed whole-image upload, whose dump
            // files and fault key are named from this texture's label: name it here, as the
            // named doors (uploadFromGlTexture, uploadFromNamedImage) name theirs, so a
            // capture-filled mirror's dump carries the real GL name instead of -1 (glprobe
            // evolution stage 1, design section 4.1 item 4 - naming only, no pixel change).
            noteGlTextureName(glTextureId);
            return uploadFromImage(baseWidth, baseHeight, levels[0]) ? 1 : 0;
        }
        requireOwned("a per-level whole-image upload");
        requireAlive();
        // The whole texture, written level by level: x=0,y=0 at the base extent makes the patch writer treat this as
        // an initialization (fullContentArrived), which is what it is - the game's own chain arrived.
        if (!uploadPatchedLevels(baseWidth, baseHeight, 0, 0, levels, levelCount, glTextureId)) {
            return 0;
        }
        setSamplerReach(levelCount - 1);
        return levelCount;
    }

    /**
     * The current image width. Before the first upload this is the size passed to {@link #create}; afterwards it is
     * the level-0 width of the GL texture that was uploaded.
     *
     * @return the image width in pixels
     */
    public int width() {
        return width;
    }

    /**
     * The current image height. See {@link #width()} for the value before the first upload.
     *
     * @return the image height in pixels
     */
    public int height() {
        return height;
    }

    /**
     * {@return how many mip levels the image has}, which is the number of levels a patch can address and the number a
     * sampler's LOD clamp could reach if it were not clamped below it (see {@link #mirrorLevelSummary()} for the
     * patch census and the class comment for the level contract).
     */
    public int mipLevels() {
        return Math.max(1, this.mipLevels);
    }

    /**
     * Destroys the image view, the image, its memory, the sampler and the staging buffer.
     * <p>
     * Idempotent: a second call, or a call after a partially failed {@link #create}, does nothing. The caller must
     * ensure the device is idle with respect to this texture before deleting it, and that no descriptor set still
     * references the handles.
     */
    public void delete() {
        if (deleted) {
            return;
        }
        deleted = true;
        // A patch batch still open here has submitted nothing the wait below can confirm: its deferred regions
        // still name this image and slices of this staging ring, and a batch already flushed into its command
        // buffer names both handles outright. Submit it first, in the shape the other whole-write entries use,
        // so the copies land on the image they were deferred against and the batch's fence is the one the wait
        // confirms; afterwards nothing remains that a late endPatchBatch could record or submit against the
        // handles destroyStaging and destroyImageResources are about to zero (L06-02, the delete() entry).
        if (this.deferredCount > 0 || this.patchBatch != null) submitPatchBatch();
        if (this.deferredCopyScratch != null) {
            this.deferredCopyScratch.free();
            this.deferredCopyScratch = null;
        }
        this.patchBatching = false;
        this.regionDeferring = false;
        // Deferred uploads made the "caller ensures the device is idle" contract enforceable here: a pending copy
        // still names both the image and the staging buffer, and its own fence is the bounded wait that confirms it.
        awaitOutstandingUpload();
        destroyStaging();
        // An image this wrapper does not own is dropped, not destroyed: the renderer's off-target pair outlives this
        // wrapper (the next publish builds a new one for the same image), and destroying it here would take the
        // silhouette with it. The handles are cleared so nothing can reach the retired image through this object.
        destroyImageResources();
        // The shared layout fact is dropped with the last wrapper that named the image, so a later image that reuses
        // the handle starts from its own declaration rather than from a retired one (audit N05).
        releaseForeignImage();
        if (sampler != 0L) {
            final long retiredSampler = sampler;
            context.noteImageViewRetired(retiredSampler);
            VulkanRetireQueue.retire(context.device().address(), () -> vkDestroySampler(context.device(), retiredSampler, null));
            sampler = 0L;
        }
        width = 0;
        height = 0;
    }

    /**
     * The levels a mirrored texture of this size can have, shared so the sampler and the image agree on one number.
     * <p>
     * The chain is generated but not sampled: the clamp below is 1.0, which is the configuration that measures 0.26%
     * against the GL reference. The levels are kept rather than removed because every configuration with a different
     * clamp measured worse (see the comment on maxLod) and this is the state that was measured rather than a theory
     * about which levels ought to exist.
     */
    private static int mipLevelsFor(int width, int height) {
        // Long shift and a hard cap: an int `1 << levels` masks its distance to 0..31, so a dimension at or above
        // 1 << 30 wrapped the comparison forever (audit #347). Callers now validate first; the bound stays so a
        // missed check in a new caller degrades to a wrong level count, never to a hang.
        int levels = 1;
        long maximum = Math.max(width, height);
        while (levels < 32 && (1L << levels) <= maximum) {
            levels++;
        }
        return levels;
    }

    /**
     * Validates a mirrored texture's extent before a mip count is computed or a GPU object is touched.
     *
     * <p>Both call sites used to run {@link #mipLevelsFor} first, and a rejected size could therefore reach the shift
     * loop (audit #347). Hoisted here once so {@link #create} and a resize agree on the same refusal, with the same
     * message text as before.
     */
    private static void requireSupportedDimensions(VulkanContext context, int newWidth, int newHeight) {
        if (newWidth <= 0 || newHeight <= 0) {
            throw new IllegalArgumentException("A mirrored texture size of " + newWidth + "x" + newHeight
                    + " pixels is not usable");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(context.physicalDevice(), properties);
            int maxDimension = properties.limits().maxImageDimension2D();
            if (newWidth > maxDimension || newHeight > maxDimension) {
                throw new IllegalArgumentException("A mirrored texture of " + newWidth + "x" + newHeight
                        + " pixels exceeds the device limit of " + maxDimension + " per dimension");
            }
        }
    }

    private boolean colorAttachment;

    private void createImageResources(int newWidth, int newHeight) {
        requireOwned("creating an image");
        requireSupportedDimensions(context, newWidth, newHeight);
        this.mipLevels = mipLevelsFor(newWidth, newHeight);
        VkDevice device = context.device();
        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {
            int requiredFeatures = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT
                    | VK_FORMAT_FEATURE_TRANSFER_DST_BIT
                    | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
            VkFormatProperties features = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(context.physicalDevice(), IMAGE_FORMAT, features);
            if ((features.optimalTilingFeatures() & requiredFeatures) != requiredFeatures) {
                throw new IllegalStateException("Vulkan format " + IMAGE_FORMAT + " cannot be sampled with linear"
                        + " filtering on this device, so terrain textures cannot be mirrored");
            }

            VkImageCreateInfo createImage = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(IMAGE_FORMAT)
                    .mipLevels(this.mipLevels)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | (this.colorAttachment ? org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT : 0))
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            createImage.extent().set(newWidth, newHeight, 1);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateImage(device, createImage, null, handle), "vkCreateImage(mirrored texture)");
            image = handle.get(0);
            context.facet$nameObject(VK_OBJECT_TYPE_IMAGE, image, "gl" + this.encodeLabel + " " + newWidth + "x"
                    + newHeight + " mips=" + this.mipLevels);

            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, image, requirements);
            if (org.soutalab.facet.vulkan.VulkanAllocationFault.shouldFail("mirrored texture")) {
                // Thrown like any other failure on this path: the callers already handle a resource that could not be
                // built, and the point of the injection is to check that they still do.
                throw new IllegalStateException("injected allocation failure: mirrored texture");
            }
            if (org.soutalab.facet.vulkan.VulkanAllocationFault.shouldFail("VulkanGlTexture:483")) {
                throw new IllegalStateException("injected allocation failure: VulkanGlTexture:483");
            }
            // The memory is a sub-allocation of the context's device-local image slab pool, not a
            // vkAllocateMemory of this image's own: the Phase 1 census counted one live allocation per
            // mirrored texture (site mirroredTexture, 22 of 70 live), and the fixed-slab design bounds
            // that by the pool's slab cap instead. The bind goes through the allocator, so the slab
            // offset arithmetic lives in exactly one place, and `memory` stays 0 - the ownership record
            // is imageAllocation, which the destroy path releases back to the pool.
            SlabAllocator imageAllocator = context.facet$deviceLocalImageSlabs(requirements.memoryTypeBits());
            imageAllocation = imageAllocator.allocate(requirements.size(), requirements.alignment(), "glTextureImage");
            imageAllocator.bindImage(image, imageAllocation);
            if (org.soutalab.facet.vulkan.VulkanAllocationFault.shouldFail("VulkanGlTexture:afterBind")) {
                // After the bind, so the cleanup has an image AND its memory to release. The two sites above fire
                // before vkAllocateMemory, which is why the audit could say the image path's partial cleanup was never
                // demonstrated: with them the handle in the log was stale and no image had been created at all (N17).
                throw new IllegalStateException("injected allocation failure after vkBindImageMemory: VulkanGlTexture");
            }

            VkImageViewCreateInfo createView = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(IMAGE_FORMAT);
            this.generation++;
            createView.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, this.mipLevels, 0, 1);
            check(vkCreateImageView(device, createView, null, handle), "vkCreateImageView(mirrored texture)");
            view = handle.get(0);
            }
        } catch (RuntimeException | LinkageError error) {
            // A half-built image - the image created but its memory missing, or the view missing - must not survive as
            // this object's image: a later patch or descriptor would name it and the object would claim a size it no
            // longer has content for. Whatever was created is retired and the object is left empty and unusable by
            // name, so the next upload rebuilds it and the descriptor decision refuses it until then (audit N17).
            long releasedImage = image;
            long releasedMemory = imageAllocation != null ? imageAllocation.deviceMemory() : memory;
            long releasedView = view;
            destroyImageResources();
            this.width = 0;
            this.height = 0;
            this.fullContentArrived = false;
            invalidateUploadCache();
            this.levelWrites = new long[0];
            this.levelLastWrite = new long[0];
            synchronized (VulkanGlTexture.class) {
                imageReleases++;
                if (imageReleases <= 4) {
                    System.out.println("[Facet] FACET_IMAGE_RELEASED image=0x" + Long.toHexString(releasedImage)
                            + " memory=0x" + Long.toHexString(releasedMemory) + " view=0x"
                            + Long.toHexString(releasedView) + " requested=" + newWidth + "x" + newHeight
                            + " bytes=[" + error + "] (a half-built image was retired and the object left empty, so"
                            + " no descriptor can be built on it) releases=" + imageReleases);
                }
            }
            throw error;
        }
        this.width = newWidth;
        this.height = newHeight;
        // The new image is empty: any content fact from the image it replaces is gone with it.
        this.levelWrites = new long[this.mipLevels];
        this.levelLastWrite = new long[this.mipLevels];
        this.deepestOwnLevel = 0;
        this.mipChainDefined = false;
        // Same for the coverage bitmap: a recreated image has no tiles written yet, and inheriting the old bitmap
        // would call a partially uploaded replacement complete on its first patch.
        this.level0Coverage = null;
        // Make the resting layout true for a brand new image too, so a descriptor bound before the first upload is
        // already valid. The contents stay undefined until the first upload, which is correct for a fresh mirror.
        transitionToShaderRead();
        // The view (and image) behind this mirror just changed: any slot naming the old handles is
        // rewritten here, inside the recreation, before this call returns to whichever seat asked
        // for it - a resize, a re-upload at a new extent, an eviction materialize. No seat has to
        // remember a re-registration of its own, so none can forget one. On the initial creation
        // no hook is installed yet (the registry files the mirror after create returns and
        // registers it then), so this is a no-op there.
        facet$noteHandlesChanged();
    }

    private void createSampler() {
        this.sampler = createSamplerHandle();
    }

    /**
     * Builds a sampler from the current parameter fields without touching {@link #sampler}. A caller
     * recreating a live sampler builds the replacement first, so a vkCreateSampler failure leaves the
     * old sampler in place instead of the 0 the descriptors would otherwise go on naming.
     */
    private long createSamplerHandle() {
        VkDevice device = context.device();
        // BH-32: the recorded anisotropy request, resolved against this device. A request of
        // 1.0 (GL's initial value, and every unrecorded texture) resolves to disabled with the
        // neutral 1.0 below - the exact configuration this builder used unconditionally before.
        SamplerAnisotropy.Resolved anisotropy = anisotropyResolved();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo create = VkSamplerCreateInfo.calloc(stack).sType$Default()
                    // Minecraft's block atlas is a pixel-art texture: the OpenGL texture uses GL_NEAREST for
                    // magnification and GL_NEAREST_MIPMAP_LINEAR for minification, so linear magnification here
                    // blurred every magnified texel and the frame measured four times fewer texture edges than
                    // the OpenGL reference. NEAREST filters with a linear mipmap mode reproduce that combination.
                    .magFilter(this.nearestFilter ? VK_FILTER_NEAREST : VK_FILTER_LINEAR)
                    .minFilter(this.nearestMinFilter ? VK_FILTER_NEAREST : VK_FILTER_LINEAR)
                    .mipmapMode(this.mipmapNearest ? VK_SAMPLER_MIPMAP_MODE_NEAREST
                            : VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    // The wrap mode of the source GL texture, carried through at mirror creation: a repeating
                    // texture (GUI sprites, item icons) that is clamped here samples its edge texels instead.
                    .addressModeU(this.wrapRepeatU ? VK_SAMPLER_ADDRESS_MODE_REPEAT
                            : VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(this.wrapRepeatV ? VK_SAMPLER_ADDRESS_MODE_REPEAT
                            : VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .mipLodBias(0.0f)
                    .anisotropyEnable(anisotropy.enabled())
                    // Ignored while anisotropy is disabled, but set to the neutral value so the struct never
                    // contains the zero that calloc leaves behind: the resolution answers exactly 1.0
                    // whenever it disables, so the disabled configuration is unchanged.
                    .maxAnisotropy(anisotropy.maxAnisotropy())
                    // Comparison is a property of the source texture, not of the wrapper kind: it stays off for
                    // every mirror and colour publication, and a published depth wrapper carries the recorded
                    // GL_TEXTURE_COMPARE_MODE / GL_TEXTURE_COMPARE_FUNC of the shadow texture it stands for -
                    // a deferred program that samples it with a shadow sampler needs the comparison in the
                    // VkSampler itself, or the comparison the GL side promised silently does not happen.
                    .compareEnable(this.samplerCompareEnable)
                    .compareOp(this.samplerCompareOp)
                    .minLod(0.0f)
                    // Measured law, five configurations against the same GL reference: 1.0 gives 0.21-0.28%; the full
                    // chain's highest level (8 or 9) gives 8.77-8.82%; four levels give 7.37%; 0.0 gives 13.51% both with a
                    // nine-level image and with a single-level one. The driver was then asked directly, and it reports the
                    // textures this scene binds as one level with maxLevel/maxLod 0, minFilter/magFilter 9728 (GL_NEAREST)
                    // and no bias - so copying what it reports makes the frame fifty times worse than clamping at 1.0, and
                    // the clamp is not the variable that explains the difference. The value stays at the measured best and
                    // the next instrument is to log the sampler that is actually created rather than infer it from this
                    // configuration (audit S23).
                    // Measured best. Mirroring OpenGL's own levels is implemented and validation-clean, and it measures
                    // 5.60% **whatever this clamp is**: 5.60% with a clamp of 1.0 and 5.60% with a clamp of 4.0, against
                    // 0.16-0.28% for the generated chain at this clamp. Clamping to the same levels therefore changes
                    // nothing, which rules out both the clamp and the shader's LOD as the difference and points at the
                    // recreate that mirroring performs when the level count differs - a new image and view while the
                    // descriptor may still name the old one. That is the next thing to check (audit S23).
                    // The full table, one variable at a time, against the same reference:
                    //   generated chain, clamp 0.0 -> 13.51%      mirrored levels, clamp 0.0 -> 13.52%
                    //   generated chain, clamp 1.0 -> 0.16-0.28%  mirrored levels, clamp 1.0 -> 5.56-5.60%
                    //                                             mirrored levels, clamp 4.0 -> 5.60%
                    // Level 0 alone is far off in **both** modes, with identical texels on both sides, so the reference is
                    // heavily mip-blurred. Blending in a level 1 brings the frame to 0.2% when that level is generated here
                    // and only to 5.6% when it is copied from OpenGL - so the levels this project generates resemble the
                    // reference's blur and the ones the game itself holds do not. The difference is therefore in what the
                    // sampler reads at level 1 and above, and the next instrument is to dump one level from each side and
                    // compare the numbers rather than the frame (audit S23).
                    // The same number the patch census reports as the sampler's reach (SAMPLER_MAX_LOD): the clamp and
                    // the claim about which levels must not be stale move together or neither is a statement about
                    // this sampler.
                    .maxLod((float) this.samplerMaxLod)
                    .borderColor(VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK)
                    .unnormalizedCoordinates(false);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateSampler(device, create, null, handle), "vkCreateSampler(mirrored texture)");
            long createdSampler = handle.get(0);
            if (this.samplerMaxLod > samplerReachObserved) {
                samplerReachObserved = this.samplerMaxLod;
            }
            if (SAMPLER_DIAGNOSTICS) {
                // What was actually handed to the driver, rather than what a configuration is called. The clamp's value is
                // the variable every mip measurement has disagreed about, and this is the only place that knows it.
                System.out.println("[Facet] FACET_SAMPLER sampler=" + Long.toHexString(createdSampler)
                        + " size=" + this.width + "x" + this.height
                        + " levels=" + this.mipLevels
                        + " minFilter=" + create.minFilter() + " magFilter=" + create.magFilter()
                        + " mipmapMode=" + create.mipmapMode()
                        + " minLod=" + create.minLod() + " maxLod=" + create.maxLod()
                        + " bias=" + create.mipLodBias() + " nearest=" + this.nearestFilter
                        + " aniso=" + create.maxAnisotropy());
            }
            return createdSampler;
        }
    }

    private void recreateImageResources(int newWidth, int newHeight) {
        facet$trace("recreate to " + newWidth + "x" + newHeight, null);
        requireOwned("resizing the image");
        if (RECREATE_LOGS < 32) {
            RECREATE_LOGS++;
            System.out.println("[Facet] FACET_MIRROR_RECREATE texel=" + this.encodeLabel + " from=" + this.width
                    + "x" + this.height + " to=" + newWidth + "x" + newHeight + " levels=" + this.mipLevels);
        }
        // Pending deferred regions name this image, its extent and its staging slices: they are submitted against
        // it while it still exists, before the destroy below retires it. The same guard in transitionToShaderRead
        // runs only after the new image has taken this one's place, which is too late for them (L06-02).
        if (this.deferredCount > 0) submitPatchBatch(); // a deferred animation copy must not land after this write
        destroyImageResources();
        createImageResources(newWidth, newHeight);
        // The new image is in VK_IMAGE_LAYOUT_UNDEFINED for every level, and the next write may be a patch, which only
        // transitions level 0. Levels 1..N then stay UNDEFINED while the descriptor that samples the view expects
        // SHADER_READ_ONLY_OPTIMAL, which is the validation error the world-switch scene produced (ten of them, one per
        // level, "current layout is VK_IMAGE_LAYOUT_UNDEFINED"). Moving every level here - contents are undefined, only
        // the layout changes - is what the create path already does for level 0.
        transitionToShaderRead();
    }

    /**
     * Drops the image, its view and its memory, and with them every claim about the image's content (audit N17).
     * <p>
     * The caller of a resize has already destroyed the previous pixels, so a hash or a "whole content arrived" flag
     * left over from them would describe an image that no longer exists: the next upload of the same pixels would be
     * skipped as a duplicate and the descriptor would be built on an image holding nothing. Clearing the content facts
     * here - not after the new image has been created - keeps that window closed even when the creation itself fails.
     */
    private void destroyImageResources() {
        // The shared upload service's queue names live image handles: a request still queued
        // here would be recorded later against the image this method is about to retire. Drop
        // this image's own requests first, then drain the rest (a no-op when nothing is
        // queued), the same seat the patch batch's submit occupies in delete(). The cancel
        // comes first on purpose: the drain has early exits (the frame-riding yield, the
        // re-entrant no-op) that can leave the queue non-empty, and a queued request freezes
        // the raw handle it was enqueued with, so a drain that yields would leave this
        // image's requests pointing at a handle the destroy below retires (q-facet-v040-1086,
        // the barrier recorded against a destroyed VkImage). A pending upload to an image
        // being destroyed has no content worth preserving - the destroy erases the content
        // facts anyway - so cancelling it loses nothing and makes the invariant independent
        // of the drain's completeness. This runs before the ownsImage branch below: a
        // foreign image's wrapper names the same handle value, so its queued requests are
        // cancelled at this seat too.
        TextureUploadService uploadService = context.facet$textureUploadServiceOrNull();
        if (uploadService != null) {
            uploadService.cancelRequestsFor(this.image);
            context.facet$drainTextureUploads();
        }
        if (!this.ownsImage) {
            // A foreign image and its view belong to whoever published them. Only the wrapper's references go.
            view = 0L;
            image = 0L;
            memory = 0L;
            imageAllocation = null;
            return;
        }
        this.fullContentArrived = false;
        invalidateUploadCache();
        this.levelWrites = new long[0];
        this.levelLastWrite = new long[0];
        this.deepestOwnLevel = 0;
        this.mipChainDefined = false;
        this.levelLayouts = new int[0];
        VkDevice device = context.device();
        if (view != 0L) {
            // Retired rather than destroyed: a command buffer recorded earlier may still name this view (audit S12).
            final long retiredView = view;
            context.noteImageViewRetired(retiredView);
            VulkanRetireQueue.retire(device.address(), () -> vkDestroyImageView(device, retiredView, null));
            view = 0L;
        }
        if (image != 0L) {
            final long retiredImage = image;
            VulkanRetireQueue.retire(device.address(), () -> vkDestroyImage(device, retiredImage, null));
            image = 0L;
        }
        if (imageAllocation != null) {
            // The slab range goes back as a deferred release keyed on the context's current slab release
            // value: a frame still in flight may sample this image, and the range may only be reused once
            // the completion currency passes the keyed value (the frame timeline's counter on a timeline
            // device, a later retired-buffer drain where there is none). There is no vkFreeMemory - the
            // slab is not this texture's to free (the VulkanBuffer/VulkanHostBuffer release shape).
            SlabAllocator.SlabAllocation retiredAllocation = imageAllocation;
            imageAllocation = null;
            retiredAllocation.owner().release(retiredAllocation,
                    context.facet$slabReleaseValue());
        }
        if (memory != 0L) {
            final long retiredMemory = memory;
            VulkanRetireQueue.retire(device.address(), () -> VulkanContext.freeMemory(device, retiredMemory));
            memory = 0L;
        }
    }

    private void transitionToShaderRead() {
        if (this.deferredCount > 0) submitPatchBatch(); // a deferred animation copy must not land after this write
        VkCommandBuffer commandBuffer = context.beginCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default()
                    // The contents are undefined, so nothing has to be made available: only the layout changes.
                    .srcAccessMask(0)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    // The image is only used by this device and never handed to another queue family, so no
                    // ownership transfer is needed.
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            // Every level, not just level 0: the descriptor samples the whole view, so a level left in UNDEFINED is a
            // validation error at draw time (VUID-vkCmdDraw-None-09600), and after a resize the levels above 0 have
            // never been transitioned by anything else.
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, Math.max(1, this.mipLevels), 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, SAMPLING_STAGES,
                    0, null, null, barrier);
            for (int covered = 0; covered < Math.max(1, this.mipLevels); covered++) {
                setLevelLayout(covered, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            this.currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        } finally {
            // Deferred: the transition executes ahead of every later submission on the same queue, which is the only
            // ordering the recorded layout bookkeeping needs. The fence is still tracked for this texture even though
            // nothing reads staging here: delete() may not destroy the image while this submission still names it,
            // and the newest tracked fence is what the await uses - queue order makes it stand for the earlier ones.
            this.outstandingUploadToken = context.facet$submitDeferred(commandBuffer, 0L);
            noteDeferredToken(org.soutalab.facet.vulkan.CrashBreadcrumbs.DEFERRED_TRANSITION);
        }
    }

    /**
     * Records a GPU blit of another image's rectangle into this mirror's level 0, and leaves this mirror sampled.
     * <p>
     * This is the native replacement for the copy path's host round-trip (readback to an int[], then an upload back):
     * the destination is written by the GPU, so the render thread neither maps memory nor waits for the source's
     * draws. The caller submits the command buffer (the copy path submits it deferred, which is what keeps the
     * ordering: the queue runs it after the draws that filled the source and before the draws that sample this
     * mirror).
     * <p>
     * The source region is given in GL's convention - {@code sy} counts from the bottom of the source image - and is
     * blitted <em>inverted</em>, because this mirror's rows are GL texture order (row 0 is the picture's bottom), which
     * is what the host path's {@code reverseRows} produced. {@code vkCmdBlitImage} is used rather than
     * {@code vkCmdCopyImage} for exactly that flip: a copy cannot invert a region.
     * <p>
     * The layouts: the source stays {@code GENERAL} (a legal blit source layout) with an availability barrier for the
     * colour writes, and this mirror goes from whatever it is in to {@code TRANSFER_DST_OPTIMAL} and back to
     * {@code SHADER_READ_ONLY_OPTIMAL}, which is the state the next pass samples it in. Both the per-level ledger and
     * {@code currentLayout} are updated, so the next render pass's own transitions are recorded against the truth.
     *
     * @return {@code null} when the blit was recorded, otherwise a reason that names itself
     */
    public String blitRectangleFrom(VkCommandBuffer commandBuffer, long sourceImage, int sourceWidth, int sourceHeight,
            int sx, int sy, int width, int height, int xoffset, int yoffset) {
        return blitRectangleFrom(commandBuffer, sourceImage, sourceWidth, sourceHeight, sx, sy, width, height,
                xoffset, yoffset, null, false, VK_IMAGE_LAYOUT_GENERAL);
    }

    String blitRectangleFrom(VkCommandBuffer commandBuffer, long sourceImage, int sourceWidth, int sourceHeight,
            int sx, int sy, int width, int height, int xoffset, int yoffset, VulkanOpaqueCopy opaqueCopy,
            boolean sourceFlipped, int sourceLayout) {
        if (commandBuffer == null || sourceImage == VK_NULL_HANDLE) {
            return "no command buffer or no source image";
        }
        if (width <= 0 || height <= 0) {
            return "the rectangle has no area";
        }
        if (!TextureCopyService.rectangleFits(sx, sy, width, height, sourceWidth, sourceHeight)) {
            return "the source rectangle " + sx + "," + sy + " " + width + "x" + height + " is not inside the "
                    + sourceWidth + "x" + sourceHeight + " source image";
        }
        if (!TextureCopyService.rectangleFits(xoffset, yoffset, width, height, this.width(), this.height())) {
            return "the destination rectangle " + xoffset + "," + yoffset + " " + width + "x" + height
                    + " is not inside the " + this.width() + "x" + this.height() + " mirror";
        }
        facet$trace("blitRectangleFrom was=" + this.currentLayout, commandBuffer);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(this.image);
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            // The mirror's way in: whatever it was in (UNDEFINED at creation, SHADER_READ_ONLY once sampled) to the
            // transfer-destination layout the blit names.
            boolean initialized = this.currentLayout != VK_IMAGE_LAYOUT_UNDEFINED;
            barrier.get(0).oldLayout(this.currentLayout)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    // The previous blur pass can still be reading this image. Queue order alone does not
                    // prevent its shader reads from overlapping this transfer write or layout transition.
                    .srcAccessMask(initialized ? VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT : 0)
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer,
                    initialized ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, barrier);

            // The source's availability: on the blit route its layout stays GENERAL
            // (VUID-vkCmdBlitImage-srcImageLayout-01398 allows it), but the colour attachment writes that
            // filled it have to be visible to the transfer read. On the opaque-copy route the descriptor
            // declares GENERAL while the frame image actually rests in its render layout
            // (COLOR_ATTACHMENT_OPTIMAL) - declaring GENERAL without transitioning is exactly
            // VUID-vkCmdDraw-None-09600 - so this barrier performs the real transition from the caller's
            // named resting layout, and the matching barrier below returns the image to it.
            VkImageMemoryBarrier.Buffer sourceBarrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(sourceImage);
            sourceBarrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            sourceBarrier.get(0).oldLayout(opaqueCopy == null ? VK_IMAGE_LAYOUT_GENERAL : sourceLayout)
                    .newLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(opaqueCopy == null ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_SHADER_READ_BIT);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    opaqueCopy == null ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    0, null, null, sourceBarrier);

            VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
            region.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0)
                    .layerCount(1);
            // Straight through in y, and the earlier comment here said "inverted": the source image is in GL texture
            // order (row 0 is the picture's bottom - VulkanSwapchain flips once at present), so GL's sy counted from
            // the bottom is the image's row sy, and the destination mirror is in that same order. Inverting read the
            // band mirrored about the image's centre and wrote it upside-down, which is the second half of the
            // misplaced-panorama defect (the viewport carried the first).
            // A 2D image's blit region must run z 0..1 (VUID-vkCmdBlitImage-srcImage-00247 / dstImage-00252): with
            // both z at 0 the region has a zero extent, and the driver is told to copy nothing - measured as 30
            // validation errors and an upload blit that did not write the mirror (the menu/loading splash path).
            // P21: a flipped source (the borrowed present image) stores display-order rows:
            // the GL rectangle's rows sit at the flipped offsets in it, and the blit reads
            // the region upside down to land them in the mirror's GL order.
            int srcY0 = sourceFlipped ? sourceHeight - (sy + height) : sy;
            int srcY1 = sourceFlipped ? sourceHeight - sy : sy + height;
            region.get(0).srcOffsets().get(0).set(sx, srcY0, 0);
            region.get(0).srcOffsets().get(1).set(sx + width, srcY1, 1);
            region.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0)
                    .layerCount(1);
            region.get(0).dstOffsets().get(0).set(xoffset, yoffset, 0);
            region.get(0).dstOffsets().get(1).set(xoffset + width, yoffset + height, 1);
            journalNote("blitRect", xoffset, yoffset, width, height, 0);
            if (opaqueCopy == null) {
                vkCmdBlitImage(commandBuffer, sourceImage, VK_IMAGE_LAYOUT_GENERAL, this.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, VK_FILTER_NEAREST);
            } else {
                opaqueCopy.record(commandBuffer, sourceImage, sx, sy, this.image, xoffset, yoffset, width, height,
                        sourceHeight, sourceFlipped, stack);
            }

            // The source can be rendered into again as soon as the game continues. Its next write must not race
            // the transfer read (or the compute sampler read) just recorded above. On the opaque-copy route
            // this barrier also returns the image from GENERAL to the resting layout it arrived in.
            sourceBarrier.get(0).oldLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .newLayout(opaqueCopy == null ? VK_IMAGE_LAYOUT_GENERAL : sourceLayout)
                    .srcAccessMask(opaqueCopy == null ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_SHADER_READ_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer,
                    opaqueCopy == null ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, sourceBarrier);

            // The mirror's way back out: transfer writes to shader reads, which is the state the next pass samples it
            // in. The ledger follows in the same call, or the next pass would transition from a stale layout.
            barrier.get(0).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0, null, null, barrier);
            this.currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            setLevelLayout(0, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            this.blitRectangles++;
            this.lastBlitGeneration = this.generation;
            return null;
        }
    }

    /** The actual Vulkan format of this image (defaults to RGBA8 for owned mirrors; set for external FBO images). */
    private int imageFormat = IMAGE_FORMAT;

    /** Records the actual Vulkan format of an external published image (#1560). */
    public void noteExternalFormat(int vkFormat) {
        if (vkFormat != 0) {
            this.imageFormat = vkFormat;
        }
    }

    /** {@return the Vulkan format of this image}, for callers that build views or query transfer features. */
    public int format() {
        return this.imageFormat;
    }

    /** {@return the number of GPU blits recorded into this mirror}, for the copy path's census. */
    public int blitRectangles() {
        return this.blitRectangles;
    }

    /**
     * Dumps a mirror's level 0 as RGBA8 to {@code MIRROR_DUMP_DIR}, under the same gate, limit and counter as the
     * announce/upload sites - for the mirrors those sites never see. The copy path fills its destination through
     * {@code VulkanTextureRegistry.announceFullPixels}, which reaches neither {@code dumpSourcePixels} nor the
     * device-side dump, so the panorama's 256x256 viewport (GL name 21) was the one mirror that could not be dumped
     * (measured: 411 PNGs written, none of them gl-21). Unit: RGBA8 pixels of the mirror's level 0. Limit: skipped
     * when {@code width*height > MIRROR_DUMP_MAX_PIXELS}; one file per call, named {@code mirror-gl<id>-<W>x<H>-n<k>.png}
     * with the counter in the name so successive fills are kept apart. Off unless {@code -Dfacet.vulkan.mirrorDump}
     * is set; on the native-blit arm the host-side pixels can be stale, so this is evidence on the host arm only.
     */
    public static void dumpMirrorPixels(int glTextureId, java.nio.ByteBuffer rgba, int width, int height) {
        if (!mirrorDumpWanted(glTextureId) || rgba == null || width <= 0 || height <= 0
                || (long) width * height > MIRROR_DUMP_MAX_PIXELS) {
            return;
        }
        System.out.println("[Facet] FACET_SRC glTexture=" + glTextureId + " owned=true size=" + width + "x" + height
                + " " + pixelSummary(rgba, width, height));
        writePng(rgba, width, height, new java.io.File(MIRROR_DUMP_DIR,
                "mirror-gl" + glTextureId + "-" + width + "x" + height + "-n" + (mirrorDumpsWritten++) + ".png"));
    }

    /**
     * Dumps a whole image at any size under the same {@code -Dfacet.vulkan.mirrorDump} gate as the mirror dump, but
     * without its pixel cap: the image that has to be looked at to answer "is the frame the game built the frame that
     * is presented" is the frame image's own 1920x1080, which {@code MIRROR_DUMP_MAX_PIXELS} (300000) refuses. Named
     * {@code stage-<label>-<W>x<H>.png}, the label being the caller's, so the file says which image it is rather than
     * which GL name happened to be bound to it. Unit: RGBA8 pixels; limit: none beyond the gate, so callers bound
     * their own calls (one dump per run at the copy site).
     * <p>
     * <b>Orientation:</b> the rows are the image's own, which for every image this renderer owns means row 0 is the
     * picture's <em>bottom</em> - GL texture order, with the present doing the one flip. A viewer that puts row 0 at
     * the top therefore shows any dump of one upside down, and an upside-down logo reads as mirrored text: that
     * misreading produced two "defects" that did not exist. Use {@link #dumpStageImageAsPicture} when a human is going
     * to look at the file.
     */
    public static void dumpStageImage(String label, java.nio.ByteBuffer rgba, int width, int height) {
        if (!mirrorDumpConfigured() || rgba == null || width <= 0 || height <= 0) {
            return;
        }
        writePng(rgba, width, height, new java.io.File(MIRROR_DUMP_DIR,
                "stage-" + label + "-" + width + "x" + height + ".png"));
    }

    /**
     * The same pixels as {@link #dumpStageImage}, written in picture order instead of image order.
     * <p>
     * Every image this renderer owns is in GL texture order - row 0 is the picture's <em>bottom</em>, and the present
     * flips once - so a dump of one is upside down in any viewer that puts row 0 at the top. Measured: an upside-down
     * Mojang logo reads as mirrored text, and two rounds were spent on a "horizontally mirrored logo" and a "panorama
     * tile in the top-left corner" that do not exist in the picture; flipped, the logo is upright and the tile is
     * bottom-left, exactly where {@code glViewport(0,0,256,256)} puts it. This variant writes the rows in the order a
     * viewer draws them, so the two readings cannot be confused again. Label the file so the orientation is in its
     * name; only the callers that need a picture for a human should pay for the copy.
     */
    public static void dumpStageImageAsPicture(String label, java.nio.ByteBuffer rgba, int width, int height) {
        if (!mirrorDumpConfigured() || rgba == null || width <= 0 || height <= 0) {
            return;
        }
        java.nio.ByteBuffer flipped = org.lwjgl.system.MemoryUtil.memAlloc(width * height * 4);
        try {
            for (int row = 0; row < height; row++) {
                long source = (long) row * width * 4L;
                long target = (long) (height - 1 - row) * width * 4L;
                for (int column = 0; column < width * 4; column++) {
                    flipped.put((int) (target + column), rgba.get((int) (source + column)));
                }
            }
            writePng(flipped, width, height, new java.io.File(MIRROR_DUMP_DIR,
                    "stage-" + label + "-" + width + "x" + height + ".png"));
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(flipped);
        }
    }

    /** {@return whether the bounded mirror dump was asked for at all}, so a caller can skip building the pixels. */
    public static boolean mirrorDumpConfigured() {
        return MIRROR_DUMP_DIR != null && !MIRROR_DUMP_DIR.isEmpty();
    }

    /** {@return whether this GL name is one the dump was asked for}, so a per-frame light map cannot flood the log. */
    private static boolean mirrorDumpWanted(int glTextureId) {
        if (MIRROR_DUMP_DIR == null || MIRROR_DUMP_DIR.isEmpty()) {
            return false;
        }
        if (MIRROR_DUMP_IDS.isEmpty() || glTextureId < 0) {
            // A negative id is a caller that has no GL name to give (the announcement and patch paths); those are the
            // directly held textures, which is exactly where a black light map would come from.
            return true;
        }
        return MIRROR_DUMP_ID_SET.contains(glTextureId);
    }

    /**
     * Writes one line of numbers describing a pixel buffer: how much of it is not zero, the byte sum and the extremes.
     * <p>
     * The count of non-zero bytes is the fact a black frame is made of: a readback of an all-zero surface and an image
     * that received one both report zero here, and a texture of real content cannot. The byte sum distinguishes
     * "black" from "empty" when alpha is the only non-zero channel, which is exactly the difference between a mirror a
     * shader draws as transparent and one it draws as black.
     */
    private static String pixelSummary(java.nio.ByteBuffer pixels, int width, int height) {
        long nonZero = 0;
        long sum = 0;
        int min = 255;
        int max = 0;
        long count = Math.min((long) width * height * BYTES_PER_PIXEL, pixels.capacity());
        for (int i = 0; i < count; i++) {
            int value = pixels.get(i) & 0xFF;
            if (value != 0) {
                nonZero++;
            }
            sum += value;
            if (value < min) {
                min = value;
            }
            if (value > max) {
                max = value;
            }
        }
        return "bytes=" + count + " nonZero=" + nonZero + " sum=" + sum + " min=" + min + " max=" + max;
    }

    /**
     * Writes the pixels that arrived from the source, before the copy, when the mirror dump is on.
     * <p>
     * This is the half that says whether the readback (or the capture) delivered content at all; the device-side half
     * below says whether the image received it. Both are written for the same upload so the two can be compared.
     */
    private void dumpSourcePixels(int glTextureId, GlLevel level) {
        if (!mirrorDumpWanted(glTextureId)) {
            return;
        }
        System.out.println("[Facet] FACET_SRC glTexture=" + glTextureId + " owned=" + level.owned + " size="
                + level.width + "x" + level.height + " " + pixelSummary(level.pixels, level.width, level.height));
        if ((long) level.width * level.height > MIRROR_DUMP_MAX_PIXELS) {
            return;
        }
        writePng(level.pixels, level.width, level.height,
                new java.io.File(MIRROR_DUMP_DIR, "src-gl" + glTextureId + "-" + level.width + "x" + level.height
                        + "-n" + this.mirrorDumps + "-obj" + Integer.toHexString(System.identityHashCode(this))
                        + ".png"));
    }

    /** How many times this object's image has been dumped; part of the file name so successive uploads are kept apart. */
    private int mirrorDumps;

    /**
     * Reads this mirror's mip levels back from the device and writes them as PNGs, with one line of numbers each.
     * <p>
     * This is the measurement the frame cannot make: it separates "the mirror holds the right pixels and the sampling
     * is wrong" from "the mirror holds black". Every level is read, not only level 0: the sampler blends the levels the
     * clamp admits (mipmap mode LINEAR, {@code maxLod} 1.0), so a correct level 0 with a level 1 that was never written
     * also draws black, and those two faults have different fixes. The line names each level's recorded layout as well,
     * because a level that holds content while the descriptor's declared layout says otherwise is a third fault, and it
     * is invisible in the pixels.
     */
    private void dumpMirrorPixels(int glTextureId) {
        if (!mirrorDumpWanted(glTextureId)) {
            return;
        }
        submitPatchBatch();
        if (this.mirrorDumps >= MIRROR_DUMPS_PER_OBJECT) {
            return;
        }
        if (this.mirrorDumps == 0) {
            synchronized (VulkanGlTexture.class) {
                if (mirrorDumpsWritten >= MIRROR_DUMP_LIMIT) {
                    return;
                }
                mirrorDumpsWritten++;
            }
        }
        this.mirrorDumps++;
        for (int level = 0; level < Math.max(1, this.mipLevels); level++) {
            if (levelLayout(level) != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                // The dump transitions the level through TRANSFER_SRC and back. A level that is not at rest in
                // SHADER_READ_ONLY is a level this diagnostic does not understand, and moving it would change the frame
                // it is measuring.
                System.out.println("[Facet] FACET_MIRROR_DUMP glTexture=" + glTextureId + " level=" + level
                        + " skipped: layout is " + levelLayout(level));
                continue;
            }
            java.nio.ByteBuffer read = readMirrorLevel(level);
            if (read == null) {
                continue;
            }
            try {
                int levelWidth = Math.max(1, this.width >> level);
                int levelHeight = Math.max(1, this.height >> level);
                // The provenance is part of the line because the pixels alone cannot say whether a level is behind:
                // a level whose last write predates the newest level-0 write does not contain that content, which is
                // exactly the state audit N07 describes for a sprite that patches level 0 only.
                System.out.println("[Facet] FACET_MIRROR_LEVEL glTexture=" + glTextureId + " level=" + level
                        + " size=" + levelWidth + "x" + levelHeight + " layout=" + layoutName(levelLayout(level))
                        + " writes=" + levelWrites(level) + " behind=" + (levelBehind(level) ? "yes" : "no")
                        + " " + pixelSummary(read, levelWidth, levelHeight));
                if ((long) levelWidth * levelHeight > MIRROR_DUMP_MAX_PIXELS) {
                    // Tile the level into 256x256 PNGs so an oversized level 0 (1024x512 = 524,288px) is still
                    // directly readable texel by texel: the summary numbers cannot separate "the mirror's level 0
                    // already holds smoothed texels" (supply side) from "the presentation stage smooths them", and
                    // that separation is the open question of the held-item blur defect (LEG444 successor).
                    writeMirrorTiles(read, levelWidth, levelHeight, glTextureId, level);
                    continue;
                }
                writePng(read, levelWidth, levelHeight,
                        new java.io.File(MIRROR_DUMP_DIR, "mirror-gl" + glTextureId + "-" + levelWidth + "x"
                                + levelHeight + "-l" + level + "-n" + this.mirrorDumps + "-obj"
                                + Integer.toHexString(System.identityHashCode(this)) + ".png"));
            } finally {
                MemoryUtil.memFree(read);
            }
        }
    }

    /**
     * Dumps level 0 of THIS object's real Vulkan image (q-0448, defect-1 discrimination 6).
     * <p>
     * The mirror dump above reads whichever object the upload/capture path owns; LEG445 proved that object does
     * not hold the real atlas (its gl13 level 0 contained no apple sprite at all), so a mirror texel can decide
     * neither side. This entry is called on the exact texture object a hand/item descriptor was written for, and
     * {@link #readMirrorLevel} copies that object's own {@code VkImage} through {@code vkCmdCopyImageToBuffer} -
     * the device image itself, never a CPU-side mirror buffer. Files are named {@code realimg-...} so they can
     * never be confused with mirror tiles. Gated by the mirror-dump directory plus
     * {@code -Dfacet.vulkan.realImageDump=true}; the caller bounds it to once per texture.
     */
    void facet$dumpRealImageLevel0() {
        if (!mirrorDumpConfigured()
                || !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.realImageDump")) {
            return;
        }
        if (levelLayout(0) != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            System.out.println("[Facet] FACET_REALIMG obj="
                    + Integer.toHexString(System.identityHashCode(this)) + " skipped: layout is "
                    + levelLayout(0));
            return;
        }
        java.nio.ByteBuffer read = readMirrorLevel(0);
        if (read == null) {
            return;
        }
        try {
            System.out.println("[Facet] FACET_REALIMG obj="
                    + Integer.toHexString(System.identityHashCode(this)) + " size=" + this.width + "x" + this.height
                    + " image=" + Long.toHexString(this.image) + " view=" + Long.toHexString(view())
                    + " " + pixelSummary(read, this.width, this.height));
            writeRealImageTiles(read, this.width, this.height);
        } finally {
            MemoryUtil.memFree(read);
        }
    }

    /** Writes level-0 pixels as 256x256 {@code realimg-} tile PNGs (same tiling as the mirror dump). */
    private void writeRealImageTiles(java.nio.ByteBuffer read, int levelWidth, int levelHeight) {
        for (int tileY = 0; tileY * MIRROR_DUMP_TILE < levelHeight; tileY++) {
            for (int tileX = 0; tileX * MIRROR_DUMP_TILE < levelWidth; tileX++) {
                int tileWidth = Math.min(MIRROR_DUMP_TILE, levelWidth - tileX * MIRROR_DUMP_TILE);
                int tileHeight = Math.min(MIRROR_DUMP_TILE, levelHeight - tileY * MIRROR_DUMP_TILE);
                java.nio.ByteBuffer tile = MemoryUtil.memAlloc(tileWidth * tileHeight * BYTES_PER_PIXEL);
                try {
                    for (int row = 0; row < tileHeight; row++) {
                        int src = ((tileY * MIRROR_DUMP_TILE + row) * levelWidth + tileX * MIRROR_DUMP_TILE)
                                * BYTES_PER_PIXEL;
                        java.nio.ByteBuffer slice = read.duplicate();
                        slice.position(src);
                        slice.limit(src + tileWidth * BYTES_PER_PIXEL);
                        tile.put(slice);
                    }
                    tile.flip();
                    writePng(tile, tileWidth, tileHeight,
                            new java.io.File(MIRROR_DUMP_DIR, "realimg-" + levelWidth + "x" + levelHeight
                                    + "-l0-tile" + tileX + "x" + tileY + "-obj"
                                    + Integer.toHexString(System.identityHashCode(this)) + ".png"));
                } finally {
                    MemoryUtil.memFree(tile);
                }
            }
        }
    }

    /** Tile edge for the oversized-level dump; 256x256 = 65,536px stays under {@link #MIRROR_DUMP_MAX_PIXELS}. */
    private static final int MIRROR_DUMP_TILE = 256;

    /**
     * Writes one level's pixels as 256x256 tile PNGs, covering the whole level. Rows are copied out of the
     * tightly packed RGBA8 readback (GL row order, row 0 at the bottom) without flipping, so a tile lines up
     * row for row with the untiled dump of a smaller level.
     */
    private void writeMirrorTiles(java.nio.ByteBuffer read, int levelWidth, int levelHeight, int glTextureId,
            int level) {
        for (int tileY = 0; tileY * MIRROR_DUMP_TILE < levelHeight; tileY++) {
            for (int tileX = 0; tileX * MIRROR_DUMP_TILE < levelWidth; tileX++) {
                int tileWidth = Math.min(MIRROR_DUMP_TILE, levelWidth - tileX * MIRROR_DUMP_TILE);
                int tileHeight = Math.min(MIRROR_DUMP_TILE, levelHeight - tileY * MIRROR_DUMP_TILE);
                java.nio.ByteBuffer tile = MemoryUtil.memAlloc(tileWidth * tileHeight * BYTES_PER_PIXEL);
                try {
                    for (int row = 0; row < tileHeight; row++) {
                        int src = ((tileY * MIRROR_DUMP_TILE + row) * levelWidth + tileX * MIRROR_DUMP_TILE)
                                * BYTES_PER_PIXEL;
                        java.nio.ByteBuffer slice = read.duplicate();
                        slice.position(src);
                        slice.limit(src + tileWidth * BYTES_PER_PIXEL);
                        tile.put(slice);
                    }
                    tile.flip();
                    writePng(tile, tileWidth, tileHeight,
                            new java.io.File(MIRROR_DUMP_DIR, "mirror-gl" + glTextureId + "-" + levelWidth + "x"
                                    + levelHeight + "-l" + level + "-tile" + tileX + "x" + tileY + "-n"
                                    + this.mirrorDumps + "-obj"
                                    + Integer.toHexString(System.identityHashCode(this)) + ".png"));
                } finally {
                    MemoryUtil.memFree(tile);
                }
            }
        }
    }

    /** {@return the name of a layout this class records}, so a level line says which state it is in, not only its pixels. */
    private static String layoutName(int layout) {
        switch (layout) {
            case VK_IMAGE_LAYOUT_UNDEFINED:
                return "UNDEFINED";
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL:
                return "SHADER_READ";
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL:
                return "TRANSFER_SRC";
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL:
                return "TRANSFER_DST";
            case VK_IMAGE_LAYOUT_GENERAL:
                return "GENERAL";
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL:
                return "COLOR_ATTACHMENT";
            default:
                return Integer.toString(layout);
        }
    }

    /**
     * Level 0 of this mirror as tightly packed RGBA8 rows, for the bindless slot dump instrument
     * in {@code VulkanTextureRegistry} - the same readback the mirror dump uses, exposed so the
     * registry can compare a descriptor slot's content against this mirror's content.
     *
     * @return the level's pixels, or {@code null} when there is nothing to read
     */
    java.nio.ByteBuffer facet$readLevelZero() {
        return readMirrorLevel(0);
    }

    /**
     * Any level of this mirror as tightly packed RGBA8 rows, for the atlas establishment
     * readback instrument in {@link AtlasEstablishmentReadback} - the same readback the mirror
     * dump uses, exposed per level so the instrument can read the whole chain of the image the
     * terrain pass samples at the moment its establishment completes. The caller owns the
     * returned buffer and frees it with {@code MemoryUtil.memFree}.
     *
     * @return the level's pixels, or {@code null} when there is nothing to read
     */
    java.nio.ByteBuffer facet$readLevel(int level) {
        return readMirrorLevel(level);
    }

    /** {@return the layout this mirror records for one level}, for the establishment readback's per-level line. */
    int facet$levelLayout(int level) {
        return levelLayout(level);
    }

    /** {@return how many writes one level has received}, for the establishment readback's per-level line. */
    long facet$levelWrites(int level) {
        return levelWrites(level);
    }

    /** {@return whether one level's last write predates the newest level-0 write}, for the readback's line. */
    boolean facet$levelBehind(int level) {
        return levelBehind(level);
    }

    /** {@return this image's generation}, the establishment readback's one-shot key beside the image handle. */
    long facet$generation() {
        return this.generation;
    }

    /** {@return the recorded name of a layout}, so the readback's lines name states like the mirror dump's do. */
    static String facet$layoutName(int layout) {
        return layoutName(layout);
    }

    /**
     * Copies one mip level of this image into host memory.
     * <p>
     * Reuses the staging buffer the uploads already own, copies it into a fresh Java-owned buffer before returning so a
     * concurrent upload cannot overwrite the pixels under the reader, and puts the image back into the layout the
     * sampling side expects.
     *
     * @return the level's tightly packed RGBA8 rows, or {@code null} when there is nothing to read
     */
    private java.nio.ByteBuffer readMirrorLevel(int level) {
        if (this.image == 0L || this.width <= 0 || this.height <= 0 || level < 0 || level >= Math.max(1, this.mipLevels)) {
            return null;
        }
        int levelWidth = Math.max(1, this.width >> level);
        int levelHeight = Math.max(1, this.height >> level);
        long bytes = (long) levelWidth * levelHeight * BYTES_PER_PIXEL;
        if (this.deferredCount > 0) submitPatchBatch(); // a deferred animation copy must not land after this read,
        // and the submission has to precede ensureStaging: its growth path destroys the staging buffer the
        // pending copies still read and reallocates it, so a flush after it copies the replacement buffer's
        // unwritten bytes over the deferred rectangles instead of their payloads (L06-02's order, which every
        // other staging entry already kept; this read entry had it reversed - R-125, where the establishment
        // readback's level-0 demand outgrew the atlas ring and the pending poison cells landed as zeros)
        ensureStaging(bytes);
        VkCommandBuffer commands = context.beginCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(this.image);
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commands, SAMPLING_STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            region.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).baseArrayLayer(0)
                    .layerCount(1);
            region.get(0).imageOffset().set(0, 0, 0);
            region.get(0).imageExtent().set(levelWidth, levelHeight, 1);
            vkCmdCopyImageToBuffer(commands, this.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, this.stagingBuffer, region);
            barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0, null, null, barrier);
        }
        // Submitted and waited for by the context helper, so the staging buffer holds the level when this returns.
        context.endCommands(commands, "texture-upload");
        if (!stagingCoherent) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkMappedMemoryRange.Buffer range = VkMappedMemoryRange.calloc(1, stack);
                range.get(0).sType$Default().memory(stagingMemory)
                        .offset(stagingAllocation != null ? stagingAllocation.offset() : 0L)
                        .size(stagingAllocation != null ? stagingAllocation.size() : VK_WHOLE_SIZE);
                check(vkInvalidateMappedMemoryRanges(context.device(), range), "vkInvalidateMappedMemoryRanges(dump)");
            }
        }
        java.nio.ByteBuffer copy = MemoryUtil.memAlloc((int) bytes);
        MemoryUtil.memCopy(stagingAddress, MemoryUtil.memAddress(copy), bytes);
        return copy;
    }

    /**
     * Writes RGBA8 rows to a PNG, top row first, exactly as the pixels are laid out in memory.
     * <p>
     * No vertical flip: the source dump and the device dump have to be comparable row for row, and a flip here would
     * silently apply to one of them only.
     */
    private static void writePng(java.nio.ByteBuffer pixels, int width, int height, java.io.File target) {
        try {
            target.getParentFile().mkdirs();
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height,
                    java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int offset = ((y * width) + x) * BYTES_PER_PIXEL;
                    if (offset + 3 >= pixels.capacity()) {
                        continue;
                    }
                    int r = pixels.get(offset) & 0xFF;
                    int g = pixels.get(offset + 1) & 0xFF;
                    int b = pixels.get(offset + 2) & 0xFF;
                    int a = pixels.get(offset + 3) & 0xFF;
                    image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            javax.imageio.ImageIO.write(image, "png", target);
        } catch (Throwable ignored) {
            // Debug-only path: never let a dump failure affect rendering.
        }
    }

    /**
     * Writes the mirrored pixels to a PNG when {@code -Dfacet.vulkan.dumpTextures=<dir>} is set. Used while
     * bringing the backend up: comparing what GL hands over with what the shader sees separates an upload problem
     * from a sampling problem. One file per texture per run.
     */
    private void dumpForDebugging(int glTextureId, GlLevel level) {
        String directory = TEXTURE_DUMP_DIR;
        if (directory == null || directory.isEmpty()) {
            return;
        }
        try {
            // The object identity is part of the name because one GL texture can be mirrored by more than one
            // VulkanGlTexture - the terrain keeps its own atlas and the registry keeps the immediate path's copy - and a
            // comparison that cannot tell those apart cannot say which one the terrain actually samples.
            java.io.File target = new java.io.File(directory, "gl-texture-" + glTextureId + "-" + level.width + "x"
                    + level.height + "-obj" + Integer.toHexString(System.identityHashCode(this)) + ".png");
            // One file per texture is enough when the question is "what shape does the mirror have". When the question is
            // "is the mirror stale right now", the last upload is the one that matters, so the overwrite mode keeps it.
            if (target.isFile() && !TEXTURE_DUMP_EVERY) {
                return;
            }
            target.getParentFile().mkdirs();
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(level.width, level.height,
                    java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < level.height; y++) {
                for (int x = 0; x < level.width; x++) {
                    int offset = ((y * level.width) + x) * BYTES_PER_PIXEL;
                    int r = level.pixels.get(offset) & 0xFF;
                    int g = level.pixels.get(offset + 1) & 0xFF;
                    int b = level.pixels.get(offset + 2) & 0xFF;
                    int a = level.pixels.get(offset + 3) & 0xFF;
                    image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            javax.imageio.ImageIO.write(image, "png", target);
        } catch (Throwable ignored) {
            // Debug-only path: never let a dump failure affect rendering.
        }
    }

    /**
     * Applies the game's own per-level surfaces to this image, level by level, and returns the deepest level applied.
     * <p>
     * The atlas is the texture this exists for: {@code TextureUtil.uploadTextureMipmap} hands every level of every
     * sprite over through {@code glTexSubImage2D}, and the stub keeps each level's whole surface. Those levels are
     * Minecraft's own mips - gamma-space averages that skip fully transparent texels and drop a texel whose average
     * alpha falls below 96 - and they are what OpenGL samples. The chain this class generates instead
     * ({@link #recordMipChain}) is a linear blit of level 0: it averages across sprite borders and through transparent
     * black, so it is darker than the game's own data. Measured on SkyFactory 4: the atlas's whole-image refresh ran
     * after the per-sprite patches and replaced the game's levels 1..4 with the blit chain, and the distant canopy
     * measured 0.77x the Celeritas reference's brightness (leaf pixels 32.8/54.8/21.4 against 42.7/72.2/27.1).
     * <p>
     * Serial tracking keeps a burst of level-0 writes from re-uploading the whole chain each time. A gap in the chain
     * ends the reach: a level the game never wrote is not content, and the sampler must not be allowed to reach it.
     *
     * @return the deepest level of the contiguous prefix whose content is the game's own, 0 when none was applied
     */
    private int applyCapturedMipLevels(int glTextureId, int extentW, int extentH) {
        if (this.appliedMipSerials == null) {
            this.appliedMipSerials = new long[32];
            java.util.Arrays.fill(this.appliedMipSerials, Long.MIN_VALUE);
        }
        if (this.appliedMipContentHashes == null) {
            this.appliedMipContentHashes = new long[32];
            java.util.Arrays.fill(this.appliedMipContentHashes, Long.MIN_VALUE);
        }
        int deepest = 0;
        boolean contiguous = true;
        // Bounded by the image's own levels too: a captured chain deeper than the mirror has no level to go into.
        for (int lvl = 1; lvl < this.appliedMipSerials.length && lvl < this.mipLevels
                && (extentW >> lvl) > 0 && (extentH >> lvl) > 0; lvl++) {
            long mipSerial = VulkanTextureRegistry.captureStore().textureUploadSerial(glTextureId, lvl);
            if (mipSerial == Long.MIN_VALUE) {
                contiguous = false;
                continue;
            }
            if (mipSerial != this.appliedMipSerials[lvl]) {
                int[] mipExtent = this.mipExtentScratch;
                java.nio.ByteBuffer mipSurface =
                        VulkanTextureRegistry.captureStore().textureUploadRgba8(glTextureId, lvl, mipExtent);
                if (mipSurface == null
                        || mipExtent[0] != Math.max(1, extentW >> lvl)
                        || mipExtent[1] != Math.max(1, extentH >> lvl)
                        || !VulkanTextureRegistry.captureStore()
                                .textureLevelHasGamePixels(glTextureId, lvl)) {
                    break;
                }
                copyToImage(mipSurface, mipExtent[0], mipExtent[1], lvl, 0, 0);
                this.appliedMipSerials[lvl] = mipSerial;
                this.appliedMipContentHashes[lvl] = VulkanTextureRegistry.captureStore()
                        .textureFiledContentHash(glTextureId, lvl);
            }
            if (contiguous) {
                deepest = lvl;
            }
        }
        if (deepest > 0) {
            this.deepestOwnLevel = Math.max(this.deepestOwnLevel, deepest);
        }
        return deepest;
    }

    /**
     * Generates the mip chain by blitting each level from the one above it. The OpenGL atlas is sampled with mips,
     * so without this every distant or grazing-angle surface aliases into noise instead of averaging like the
     * OpenGL frame does.
     */
    private void recordMipChain(VkCommandBuffer commandBuffer, int pixelWidth, int pixelHeight, MemoryStack stack) {
        if (this.mipLevels <= 1) {
            return;
        }
        journalNote("blitChain", 0, 0, pixelWidth, pixelHeight, this.mipLevels);
        int levelWidth = pixelWidth;
        int levelHeight = pixelHeight;
        // Generating the chain here used to average texels across sprite borders, which is why
        // sampling it deeply measured 7.37-8.77% against the reference while OpenGL's own per-sprite levels measure
        // better. uploadFromGlTexture copies each of GL's levels instead, so this loop exists only for the other mode.
        for (int level = 1; level < this.mipLevels; level++) {
            int nextWidth = Math.max(1, levelWidth / 2);
            int nextHeight = Math.max(1, levelHeight / 2);

            // Level 0 is in TRANSFER_DST_OPTIMAL after the copy; every later level was already moved to
            // TRANSFER_SRC_OPTIMAL by the post-blit barrier of the previous iteration, so only the first pass needs
            // this transition. Doing it twice is an invalid oldLayout and validation rejects it.
            if (level == 1) {
            VkImageMemoryBarrier.Buffer toSource = VkImageMemoryBarrier.calloc(1, stack);
            toSource.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            toSource.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level - 1, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0,
                    null, null, toSource);
            setLevelLayout(level - 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            }

            VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
            blit.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level - 1)
                    .baseArrayLayer(0).layerCount(1);
            blit.get(0).srcOffsets().get(0).set(0, 0, 0);
            blit.get(0).srcOffsets().get(1).set(levelWidth, levelHeight, 1);
            blit.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level)
                    .baseArrayLayer(0).layerCount(1);
            blit.get(0).dstOffsets().get(0).set(0, 0, 0);
            blit.get(0).dstOffsets().get(1).set(nextWidth, nextHeight, 1);
            vkCmdBlitImage(commandBuffer, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);

            // The blit leaves the destination in TRANSFER_DST_OPTIMAL. Moving it to TRANSFER_SRC_OPTIMAL right away
            // keeps every level in one known layout, so the single transition to SHADER_READ_ONLY_OPTIMAL at the end
            // can cover the whole chain with one barrier instead of one per level (validation rejects a range whose
            // members sit in different layouts).
            VkImageMemoryBarrier.Buffer toSrc = VkImageMemoryBarrier.calloc(1, stack);
            toSrc.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            toSrc.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0,
                    null, null, toSrc);
            setLevelLayout(level, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);

            levelWidth = nextWidth;
            levelHeight = nextHeight;
        }
    }

    /**
     * Writes the game's own pixels for one mip level above the base, and only that level.
     * <p>
     * The level-0 path cannot do this: it skips its opening barrier for any level but 0, names the range
     * {@code (level, mipLevels)} - past the image's last level when {@code level > 0} - and then regenerates the whole
     * chain from level 0, overwriting the level it was asked to write and moving level 0 out of a layout it is not in.
     * It returns the image to the sampling layout only when the level is 0 or the last one, so a captured-mip loop
     * that stops early (a level without game pixels) left the levels it had written in TRANSFER_DST, and a draw
     * sampling them through a SHADER_READ_ONLY descriptor is {@code VUID-vkCmdDraw-None-09600} - the atlas error the
     * E2E-E legs reported. Here the one level goes from its recorded layout to TRANSFER_DST, takes the copy, and goes
     * back to SHADER_READ_ONLY in the same submission.
     */
    private void copyMipLevelToImage(ByteBuffer pixels, int pixelWidth, int pixelHeight, int level, int offsetX,
            int offsetY) {
        if (level >= this.mipLevels) {
            throw new IllegalStateException("mip level " + level + " upload into a mirror with " + this.mipLevels
                    + " level(s) (texel id " + this.encodeLabel + ")");
        }
        int levelWidth = Math.max(1, this.width >> level);
        int levelHeight = Math.max(1, this.height >> level);
        if (offsetX < 0 || offsetY < 0 || offsetX + pixelWidth > levelWidth || offsetY + pixelHeight > levelHeight) {
            throw new IllegalStateException("level-" + level + " upload of " + pixelWidth + "x" + pixelHeight + " at "
                    + offsetX + "," + offsetY + " does not fit the level's " + levelWidth + "x" + levelHeight
                    + " (texel id " + this.encodeLabel + ")");
        }
        long bytes = requiredUploadBytes("a level-" + level + " upload of " + pixelWidth + "x" + pixelHeight,
                pixelWidth, pixelHeight, pixels);
        journalNote("copy", offsetX, offsetY, pixelWidth, pixelHeight, level);
        if (this.deferredCount > 0) submitPatchBatch(); // a deferred animation copy must not land after this write
        int previous = levelLayout(level);
        if (facet$tryServiceUploadLevel(pixels, bytes, pixelWidth, pixelHeight, level, offsetX, offsetY, previous)) {
            return;
        }
        ensureStaging(bytes);
        putStagingPixels(stagingAddress, pixels, pixelWidth, pixelHeight);
        if (!stagingCoherent) {
            flushStaging();
        }
        VkCommandBuffer commandBuffer = context.beginCommands();
        facet$trace("mipLevel " + level + " was=" + previous, commandBuffer);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default()
                    .srcAccessMask(previous == VK_IMAGE_LAYOUT_UNDEFINED ? 0
                            : VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .oldLayout(previous)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, SAMPLING_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);

            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            region.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(level).baseArrayLayer(0).layerCount(1);
            region.get(0).imageOffset().set(offsetX, offsetY, 0);
            region.get(0).imageExtent().set(pixelWidth, pixelHeight, 1);
            vkCmdCopyBufferToImage(commandBuffer, stagingBuffer, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);

            barrier.get(0)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0, null, null,
                    barrier);
        } finally {
            this.outstandingUploadToken = context.facet$submitDeferred(commandBuffer, 0L);
            noteDeferredToken(org.soutalab.facet.vulkan.CrashBreadcrumbs.DEFERRED_UPLOAD_LEVEL);
        }
        setLevelLayout(level, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        recordWholeImageWrite();
        // Only this one level was written (see the method's contract above), so the per-level
        // write census (R-104) counts exactly it, with the uploaded byte count.
        MipLevelWriteCensus.noteWrite(level, bytes);
        // The R-125 rect-hash census records the same supply for the watched atlas, with a
        // hash of the source bytes, so the mirror side can be compared against the capture.
        AtlasRectHashCensus.noteSupplyLevel(this, level, pixels, bytes);
    }

    /** Records a level's layout, growing the array when a recreated image has more levels than the previous one had. */
    private void setLevelLayout(int level, int layout) {
        if (level < 0) {
            return;
        }
        if (level >= this.levelLayouts.length) {
            this.levelLayouts = java.util.Arrays.copyOf(this.levelLayouts, level + 1);
        }
        this.levelLayouts[level] = layout;
    }

    /** {@return the recorded layout of a level}, or {@code UNDEFINED} when nothing is known about it yet. */
    private int levelLayout(int level) {
        return level >= 0 && level < this.levelLayouts.length ? this.levelLayouts[level] : VK_IMAGE_LAYOUT_UNDEFINED;
    }

    /**
     * {@return whether the write-time transforms are armed for this texture}: a poison colour, a
     * flat poison, or a coordinate-encode label. The shared upload service copies the caller's
     * bytes verbatim, so an armed texture keeps the per-texture staging path below, where
     * {@link #putStagingPixels} applies the transform as it writes.
     */
    private boolean facet$uploadTransformArmed() {
        return this.flatPoisonColour != 0 || this.poisonColour != 0 || encodeIds.contains(this.encodeLabel);
    }

    /**
     * Routes a whole-image (level-0) upload through the shared texture upload service (S3R-3
     * landing A) when nothing stands in its way: no write-time transform armed, and the upload
     * fits the shared staging pool. The service copies the bytes verbatim and records the same
     * barriers, copy and blit chain the per-texture path records; the layout bookkeeping the
     * recording implies is applied here, in the same order the legacy path applies it after its
     * submission. {@code oldLayout} carries the representative previous layout - the texture's
     * tracked layout, or level 0's when the texture field has none - whose only use is the
     * whole-upload entry masks' initialized test.
     *
     * @return true when the service took the upload
     */
    private boolean facet$tryServiceUploadWhole(ByteBuffer pixels, long bytes, int pixelWidth, int pixelHeight,
            int offsetX, int offsetY) {
        if (facet$uploadTransformArmed()) {
            return false;
        }
        TextureUploadService service = context.facet$textureUploadService();
        if (bytes > service.stagingPool().capacity()) {
            return false;
        }
        int representative = this.currentLayout != VK_IMAGE_LAYOUT_UNDEFINED
                ? this.currentLayout : levelLayout(0);
        TextureUploadService.UploadRequest request = new TextureUploadService.UploadRequest(
                this.image, representative, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, true,
                TextureUploadService.Urgency.DEFERRABLE,
                new TextureUploadService.Region(0, 0, 1, offsetX, offsetY, 0, pixelWidth, pixelHeight, 1),
                MemoryUtil.memAddress(pixels), bytes, this.mipLevels);
        context.facet$enqueueTextureUpload(request);
        for (int covered = 0; covered < this.mipLevels; covered++) {
            setLevelLayout(covered, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        this.currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        recordWholeImageWrite();
        // The request regenerates the chain, so the per-level write census (R-104) counts the
        // copied level 0 and every regenerated level, at enqueue like the provenance record.
        MipLevelWriteCensus.noteWholeImage(pixelWidth, pixelHeight, this.mipLevels, BYTES_PER_PIXEL, bytes);
        // The R-125 rect-hash census records the same split for the watched atlas: level 0
        // from these source bytes, the regenerated levels as blit-supplied.
        AtlasRectHashCensus.noteSupplyWhole(this, pixels, bytes, this.mipLevels);
        return true;
    }

    /**
     * The single-level form of {@link #facet$tryServiceUploadWhole}: the level goes from its
     * recorded layout ({@code previous}) to TRANSFER_DST and back to the sampling layout inside
     * the service's batch, and the bookkeeping lands here exactly as the legacy path lands it
     * after its submission.
     *
     * @return true when the service took the upload
     */
    private boolean facet$tryServiceUploadLevel(ByteBuffer pixels, long bytes, int pixelWidth, int pixelHeight,
            int level, int offsetX, int offsetY, int previous) {
        if (facet$uploadTransformArmed()) {
            return false;
        }
        TextureUploadService service = context.facet$textureUploadService();
        if (bytes > service.stagingPool().capacity()) {
            return false;
        }
        TextureUploadService.UploadRequest request = new TextureUploadService.UploadRequest(
                this.image, previous, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, false,
                TextureUploadService.Urgency.DEFERRABLE,
                new TextureUploadService.Region(level, 0, 1, offsetX, offsetY, 0, pixelWidth, pixelHeight, 1),
                MemoryUtil.memAddress(pixels), bytes);
        context.facet$enqueueTextureUpload(request);
        setLevelLayout(level, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        recordWholeImageWrite();
        // The request carries this one level only, so the per-level write census (R-104) counts
        // exactly it, at enqueue like the provenance record above.
        MipLevelWriteCensus.noteWrite(level, bytes);
        // The R-125 rect-hash census records the same supply for the watched atlas.
        AtlasRectHashCensus.noteSupplyLevel(this, level, pixels, bytes);
        return true;
    }

    private void copyToImage(ByteBuffer pixels, int pixelWidth, int pixelHeight) {
        copyToImage(pixels, pixelWidth, pixelHeight, 0);
    }

    private void copyToImage(ByteBuffer pixels, int pixelWidth, int pixelHeight, int level) {
        copyToImage(pixels, pixelWidth, pixelHeight, level, 0, 0);
    }

    /**
     * Writes one level's pixels into mapped staging memory at {@code destination}.
     * <p>
     * The single place the poison, coordinate-encode and row-order rules are applied, so the per-level patch path
     * (audit N07) and the whole-image path cannot drift apart on which pixels reach the device. The source address is
     * {@link MemoryUtil#memAddress(ByteBuffer)}, which starts at the buffer's current position, so the bytes written
     * are exactly the slice {@link #requiredUploadBytes} validated.
     */
    private void putStagingPixels(long destination, ByteBuffer pixels, int pixelWidth, int pixelHeight) {
        long bytes = (long) pixelWidth * (long) pixelHeight * BYTES_PER_PIXEL;
        if (this.flatPoisonColour != 0) {
            // One colour over every texel: the frame then answers "does this draw sample this image" with no masking
            // case, because there is no second colour to land on.
            int colour = this.flatPoisonColour;
            for (long offset = 0; offset < bytes; offset += BYTES_PER_PIXEL) {
                MemoryUtil.memPutByte(destination + offset, (byte) (colour >> 16));
                MemoryUtil.memPutByte(destination + offset + 1, (byte) (colour >> 8));
                MemoryUtil.memPutByte(destination + offset + 2, (byte) colour);
                MemoryUtil.memPutByte(destination + offset + 3, (byte) (colour >>> 24));
            }
        } else if (encodeIds.contains(this.encodeLabel)) {
            // Coordinate encoding: R and G carry the sampled texel's position in the atlas, so the frame reads back the
            // texture coordinates the shader used. A single flat colour cannot say whether a UV is degenerate or merely
            // landing on an empty texel, and that is the difference between a broken vertex attribute and an empty atlas.
            int rowBytes = pixelWidth * BYTES_PER_PIXEL;
            for (int y = 0; y < pixelHeight; y++) {
                long rowBase = destination + (long) y * rowBytes;
                int g = pixelHeight > 1 ? (y * 255) / (pixelHeight - 1) : 0;
                for (int x = 0; x < pixelWidth; x++) {
                    int r = pixelWidth > 1 ? (x * 255) / (pixelWidth - 1) : 0;
                    long offset = rowBase + (long) x * BYTES_PER_PIXEL;
                    MemoryUtil.memPutByte(offset, (byte) r);
                    MemoryUtil.memPutByte(offset + 1, (byte) g);
                    MemoryUtil.memPutByte(offset + 2, (byte) 0x80);
                    MemoryUtil.memPutByte(offset + 3, (byte) 0xFF);
                }
            }
        } else if (this.poisonColour != 0) {
            // A per-texel checkerboard of the colour and its inverse rather than the pixels: the frame then says both
            // whether anything samples this image and whether its texture coordinates vary across it. One flat colour
            // could not tell a correct mapping into this image apart from a mapping that is degenerate and lands on a
            // single texel - and a degenerate mapping samples the atlas's empty corner, which is black.
            int argb = this.poisonColour;
            int inverse = argb ^ 0x00FFFFFF;
            int rowBytes = pixelWidth * BYTES_PER_PIXEL;
            for (int y = 0; y < pixelHeight; y++) {
                long rowBase = destination + (long) y * rowBytes;
                for (int x = 0; x < pixelWidth; x++) {
                    int colour = ((x + y) & 1) == 0 ? argb : inverse;
                    long offset = rowBase + (long) x * BYTES_PER_PIXEL;
                    MemoryUtil.memPutByte(offset, (byte) (colour >> 16));
                    MemoryUtil.memPutByte(offset + 1, (byte) (colour >> 8));
                    MemoryUtil.memPutByte(offset + 2, (byte) colour);
                    MemoryUtil.memPutByte(offset + 3, (byte) (colour >>> 24));
                }
            }
        } else if (FLIP_ROWS) {
            // Off, and measured: flipping every mirrored row turned the terrain almost black (band luminance 3.2 against
            // the reference's 131) because the atlas's UVs and this upload are both in OpenGL's row order, so the flip
            // inverted every block face. The earlier note that a flip "made the whole terrain black" was right, and this
            // round's attempt to overrule it is recorded as the mistake it was. The light map's darkness has another
            // cause; the flip is kept only as a lab flag.
            int rowBytes = pixelWidth * BYTES_PER_PIXEL;
            for (int y = 0; y < pixelHeight; y++) {
                MemoryUtil.memCopy(MemoryUtil.memAddress(pixels) + (long) y * rowBytes,
                        destination + (long) (pixelHeight - 1 - y) * rowBytes, rowBytes);
            }
        } else {
            MemoryUtil.memCopy(MemoryUtil.memAddress(pixels), destination, bytes);
        }
    }

    /**
     * Copies pixels into the image, optionally preserving what is already there.
     * <p>
     * A whole upload rewrites every level, so it starts from {@code UNDEFINED} and records a mip chain. A region patch
     * must not, and no longer comes through here: it writes only the levels its producer supplied, each in its own
     * layout, in {@link #uploadPatchedLevels}.
     */
    /**
     * {@return the {@code [srcStageMask, srcAccessMask]} for the {@code UNDEFINED -> TRANSFER_DST_OPTIMAL} entry
     * barrier of a whole-image upload ({@link #copyToImage})}.
     * <p>
     * Re-uploading an already-initialized mirror (such as the lightmap or dynamic textures) with
     * {@code TOP_OF_PIPE_BIT} does not wait for earlier frames' shader sampling on the same queue (WAR hazard and
     * DCC/tile corruption while sampling; issue #422 (a)). Waiting on {@code SAMPLING_STAGES | TRANSFER_BIT} matches
     * {@link #copyMipLevelToImage} and {@link #flushDeferredRegions}.
     */
    static int[] wholeUploadEntryBarrierMasks(boolean initialized) {
        if (initialized) {
            return new int[] {
                    SAMPLING_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT
            };
        }
        return new int[] { VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0 };
    }

    /**
     * {@return whether a level-0 upload of {@code pixelWidth x pixelHeight} at
     * {@code (offsetX, offsetY)} fits inside an image of {@code imageWidth x imageHeight}}.
     * <p>
     * The upload-extent refusal (audit row Y3): a copy that reaches past the mirror image
     * writes past its allocation, which on RADV is a GPUVM fault - the large font atlas
     * upload the black-screen logs end on. The comparison runs in {@code long} so an extent
     * near the int range cannot wrap into a pass. Package-private and static so the refusal's
     * exact shape is contract-testable without a device.
     */
    static boolean level0UploadFits(int pixelWidth, int pixelHeight, int offsetX, int offsetY,
                                    int imageWidth, int imageHeight) {
        return (long) offsetX + (long) pixelWidth <= (long) imageWidth
                && (long) offsetY + (long) pixelHeight <= (long) imageHeight;
    }

    private void copyToImage(ByteBuffer pixels, int pixelWidth, int pixelHeight, int level, int offsetX, int offsetY) {
        if (level > 0) {
            copyMipLevelToImage(pixels, pixelWidth, pixelHeight, level, offsetX, offsetY);
            return;
        }
        // Every path that reaches the staging buffer goes through the same slice validation: the declared extent must
        // fit the buffer's remaining bytes from its current position, which is where the address the copy takes starts
        // (audit N08). Refused by name, before ensureStaging allocates anything.
        long bytes = requiredUploadBytesFast(pixelWidth, pixelHeight, pixels);
        if (bytes < 0L) {
            bytes = requiredUploadBytes("a whole-image upload of " + pixelWidth + "x" + pixelHeight, pixelWidth,
                    pixelHeight, pixels);
        }
        if (level == 0) {
            // Sighted before the driver: the extent this copy will write, against the image it writes into. The
            // black-screen logs end on a 4096x4224 atlas upload and a GPUVM write fault, so what the next such log
            // needs is these two pairs side by side.
            if (UPLOAD_EXTENT_LOGS < 32) {
                UPLOAD_EXTENT_LOGS++;
                System.out.println("[Facet] FACET_UPLOAD_EXTENT copy=" + pixelWidth + "x" + pixelHeight
                        + " at " + offsetX + "," + offsetY + " image=" + this.width + "x" + this.height
                        + " level=" + level + " texel=" + this.encodeLabel);
            }
        }
        if (level == 0 && !level0UploadFits(pixelWidth, pixelHeight, offsetX, offsetY, this.width, this.height)) {
            // The copy's destination is level 0 of an image that is this.width x this.height. A copy wider or taller than
            // the image writes past its allocation, and on RADV that is a GPUVM fault (permission faults, RW=1) at a
            // fixed address - the large font atlas upload the black-screen logs end on. Refused by name instead, so a
            // run that would have lost the device reports which extent and image disagreed.
            throw new IllegalStateException("level-0 upload of " + pixelWidth + "x" + pixelHeight + " at "
                    + offsetX + "," + offsetY + " does not fit the mirror image of " + this.width + "x" + this.height
                    + " (texel id " + this.encodeLabel + "); refused rather than copying past the image allocation");
        }
        journalNote("copy", offsetX, offsetY, pixelWidth, pixelHeight, level);
        if (this.deferredCount > 0) submitPatchBatch(); // a deferred animation copy must not land after this write
        if (facet$tryServiceUploadWhole(pixels, bytes, pixelWidth, pixelHeight, offsetX, offsetY)) {
            return;
        }
        ensureStaging(bytes);
        // The staging buffer is host visible and persistently mapped, so the pixels go straight from the readback
        // buffer into device visible memory without an intermediate Java array. The row order is kept as GL
        // returned it; a vertical flip here made the whole terrain black, so the orientation question is not
        // settled and must be answered with a controlled pattern instead of by flipping this copy.
        putStagingPixels(stagingAddress, pixels, pixelWidth, pixelHeight);
        if (!stagingCoherent) {
            // Non-coherent host memory needs an explicit flush before the copy; coherent memory (the common case)
            // is made available to the device by the queue submission itself.
            flushStaging();
        }

        VkCommandBuffer commandBuffer = context.beginCommands();
        facet$trace("wholeUpload level=" + level + " " + pixelWidth + "x" + pixelHeight, commandBuffer);
        boolean finishedSamplingTransition = false;
        boolean initialized = this.currentLayout != VK_IMAGE_LAYOUT_UNDEFINED
                || levelLayout(level) != VK_IMAGE_LAYOUT_UNDEFINED;
        int[] entryMasks = wholeUploadEntryBarrierMasks(initialized);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            // The whole chain is re-uploaded from scratch, so the old layout may be anything - including the
            // VK_IMAGE_LAYOUT_UNDEFINED an image starts in, which validation rejects as an oldLayout for a
            // first transition. Every mip level is covered because the levels are regenerated below.
            // When the mirror is already initialized, wait on SAMPLING_STAGES | TRANSFER_BIT so earlier in-flight
            // frames finish sampling before the transition discards/overwrites the image (issue #422 (a)).
            barrier.get(0).sType$Default()
                    .srcAccessMask(entryMasks[1])
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, this.mipLevels, 0, 1);
            if (level == 0) {
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(commandBuffer, entryMasks[0], VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, null, null, barrier);
            }

            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            // A row length of 0 means the rows are tightly packed, which is exactly how GL returned them.
            region.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            region.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(level).baseArrayLayer(0).layerCount(1);
            region.get(0).imageOffset().set(offsetX, offsetY, 0);
            region.get(0).imageExtent().set(pixelWidth, pixelHeight, 1);
            vkCmdCopyBufferToImage(commandBuffer, stagingBuffer, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
            this.currentLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
            for (int covered = level; covered < this.mipLevels; covered++) {
                setLevelLayout(covered, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            }

            recordMipChain(commandBuffer, pixelWidth, pixelHeight, stack);

            // Reuse the same barrier struct for the way back: the image and subresource range are unchanged, only
            // the access masks and layouts differ.
            // Every level ends in a different transfer layout (the blit chain leaves levels in TRANSFER_SRC or
            // TRANSFER_DST), so the range covers them all and the source accesses include both transfer roles.
            barrier.get(0)
                    .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    // Mirrored levels are copied, not blitted, so the image is still in TRANSFER_DST when they are done -
                    // declaring TRANSFER_SRC here is what validation rejected with fifteen errors, the same class of
                    // mistake the Intel run caught in the mip chain (audit S23).
                    .oldLayout(this.mipLevels > 1 ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : this.currentLayout)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            // The tail transition belongs to whichever call finishes the chain: the last mirrored level, or level 0
                // when the chain is generated by blitting below. Getting this wrong left images in a transfer layout -
                // ten validation errors and no SHADER_READ_ONLY for the atlas (audit S23).
                if (level == this.mipLevels - 1 || level == 0) {
                    BackendCallCounters.noteBarrier();
                    vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0, null, null,
                            barrier);
                    for (int covered = 0; covered < this.mipLevels; covered++) {
                        setLevelLayout(covered, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    }
                    finishedSamplingTransition = true;
                }
        } finally {
            // Always close the one-shot command buffer, also when recording threw half way through, so the
            // context's helper never keeps an open command buffer around. Deferred: tracked, not waited - the fence
            // is what the next staging write awaits, since this copy reads the staging buffer.
            this.outstandingUploadToken = context.facet$submitDeferred(commandBuffer, 0L);
            noteDeferredToken(org.soutalab.facet.vulkan.CrashBreadcrumbs.DEFERRED_UPLOAD_IMAGE);
        }
        // The blit path uses currentLayout as its next oldLayout. Keep it in step with the tail barrier;
        // the per-level ledger alone does not update this field.
        if (finishedSamplingTransition) this.currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        // The copy and the blitted chain execute ahead of every later submission on the same queue, so every level
        // now holds content from this write: level 0 from the copy, the levels above it from the chain. Recorded
        // after the submission, so a refused one cannot claim levels it did not write (audit N07).
        recordWholeImageWrite();
        // The per-level write census (R-104) counts the same write: level 0 with the copied byte
        // count, and every blit-regenerated level above it with that level's full byte size.
        MipLevelWriteCensus.noteWholeImage(pixelWidth, pixelHeight, this.mipLevels, BYTES_PER_PIXEL, bytes);
        // The R-125 rect-hash census records the same split for the watched atlas: level 0
        // from these source bytes, the regenerated levels as blit-supplied.
        AtlasRectHashCensus.noteSupplyWhole(this, pixels, bytes, this.mipLevels);
    }

    /**
     * Makes the cached staging buffer at least {@code required} bytes, recreating it when it is too small.
     * <p>
     * The buffer, its memory and its mapping are the three things this can create, and a failure part-way through
     * must not leave any of them behind: the fields used to be assigned as each step succeeded, so an injected
     * allocation failure after {@code vkCreateBuffer} left a buffer no later call would ever size or free, and an
     * object whose staging area was half-built but whose capacity still read zero. The cleanup below releases
     * everything created so far and leaves the object exactly as it was before the call, so the next upload can try
     * again and a failed one cannot be mistaken for a working staging area (audit N17).
     */
    private void ensureStaging(long required) {
        // Before capacity is even compared: a deferred upload submitted earlier may still be reading these staging
        // bytes on the queue, so nothing - a pixel write on the reuse path below, or the destroy on the growth path -
        // may touch the buffer until that submission's fence confirms it.
        awaitOutstandingUpload();
        // Every caller writes from offset 0 after this, so the ring restarts past the bytes it is about to write.
        stagingCursor = required;
        if (stagingBuffer != 0L && stagingCapacity >= required) {
            return;
        }
        destroyStaging();
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo create = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(required)
                    // TRANSFER_DST as well as SRC: the pixels are written into the image from here, and the mirror
                    // dump copies the image back out into this same buffer.
                    // Without DST the readback copy is a validation error, and the buffer keeps whatever the last
                    // upload left in it, so the comparison reports a perfect match by comparing an upload with
                    // itself (VUID-vkCmdCopyImageToBuffer-dstBuffer-00191, measured: ten messages a run).
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateBuffer(device, create, null, handle), "vkCreateBuffer(staging)");
            stagingBuffer = handle.get(0);

            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, stagingBuffer, requirements);
            if (org.soutalab.facet.vulkan.VulkanAllocationFault.shouldFail("VulkanGlTexture:979")) {
                throw new IllegalStateException("injected allocation failure: VulkanGlTexture:979");
            }
            // The memory is a sub-allocation of the context's host-visible slab pool, not a
            // vkAllocateMemory of this texture's own: the Phase 1 census counted one live allocation per
            // texture staging buffer (site textureStaging, 22 of 70 live), and the fixed-slab design
            // bounds that by the pool's slab cap instead (the VulkanHostBuffer shape). The pool's type is
            // host-visible AND host-coherent by construction, so the staging bytes never need a flush or
            // an invalidate, and the mapping is the slab's persistent one - stagingAddress is the slab
            // mapping plus this allocation's offset, stable for the allocation's whole life.
            SlabAllocator stagingAllocator = context.facet$hostVisibleSlabs(requirements.memoryTypeBits());
            stagingAllocation = stagingAllocator.allocate(requirements.size(), requirements.alignment(), "glTextureStaging");
            stagingAllocator.bindBuffer(stagingBuffer, stagingAllocation);
            stagingMemory = stagingAllocation.deviceMemory();
            stagingAddress = stagingAllocator.mappedAddress(stagingAllocation);
            stagingCapacity = requirements.size();
            stagingCoherent = true;
        } catch (RuntimeException | LinkageError error) {
            // The buffer may exist with no memory, the memory with no mapping, or the mapping with no capacity
            // recorded. All three are released and the capacity stays zero, so nothing can copy through a staging
            // area that was never finished (audit N17).
            long releasedBuffer = stagingBuffer;
            long releasedMemory = stagingMemory;
            boolean releasedMapping = stagingAddress != 0L;
            destroyStaging();
            synchronized (VulkanGlTexture.class) {
                stagingReleases++;
                if (stagingReleases <= 4 || stagingReleases % 100 == 0) {
                    System.out.println("[Facet] FACET_STAGING_RELEASED buffer=0x"
                            + Long.toHexString(releasedBuffer) + " memory=0x" + Long.toHexString(releasedMemory)
                            + " unmapped=" + releasedMapping + " requested=" + required + " bytes=[" + error
                            + "] (a staging allocation that failed part-way released what it created; the next upload"
                            + " rebuilds it) releases=" + stagingReleases);
                }
            }
            throw error;
        }
    }

    /** Staging allocations that failed part-way and were released; a run says whether the path was exercised. */
    private static long stagingReleases;
    /** Images whose creation failed part-way and whose remains were retired; see {@link #createImageResources}. */
    private static long imageReleases;

    /**
     * Reserves {@code required} bytes of the staging buffer for a patch, as the next slice of a ring, and returns the
     * slice's offset.
     * <p>
     * Measured need (legs {@code tickjfr-facet-2}, AMD, world): with one whole-buffer reservation per patch, every
     * animated sprite waited on the previous sprite's copy ({@code ensureStaging -> awaitOutstandingUpload ->
     * vkWaitForFences}, 73 of the 80 animation samples), a CPU-GPU round trip per sprite inside the client tick.
     * A slice past the previous ones is not read by any pending copy, so it can be written at once. Only a wrap waits,
     * and it waits on the latest upload: a fence's signal covers every earlier submission on the queue, so that one
     * wait retires all the slices the wrap reuses. A buffer smaller than {@link #STAGING_RING_MIN_BYTES} grows on a
     * wrap, so a texture that is patched often stops wrapping every few patches; one patched once keeps its size.
     */
    private long reserveStagingSlice(long required) {
        long aligned = (stagingCursor + 15L) & ~15L;
        if (stagingBuffer != 0L && aligned + required <= stagingCapacity) {
            stagingCursor = aligned + required;
            return aligned;
        }
        // The ring is about to wait, wrap or be replaced: an open patch batch still reads the slices handed out so far,
        // so it goes to the queue first and its fence is the one the wait covers.
        submitPatchBatch();
        long capacity = Math.max(required, stagingCapacity);
        long targetRingMin = this.patchBatching ? STAGING_RING_BATCH_MIN_BYTES : STAGING_RING_MIN_BYTES;
        if (stagingBuffer != 0L && capacity < targetRingMin) {
            capacity = Math.max(required, Math.min(targetRingMin, stagingCapacity * 2L));
        }
        ensureStaging(capacity);
        stagingCursor = required;
        return 0L;
    }

    /** The size a frequently patched texture's staging ring grows to; see {@link #reserveStagingSlice(long)}. */
    private static final long STAGING_RING_MIN_BYTES = 1L << 20;
    /** Larger staging ring cap while a patch batch (atlas stitch / animation pass) is open, reducing fence waits. */
    private static final long STAGING_RING_BATCH_MIN_BYTES = 8L << 20;

    /**
     * Patch uploads recorded into one command buffer while a backlog drains.
     * <p>
     * Each {@link #uploadPatchedLevels} call used to allocate a command buffer and submit it on its own. Enigmatica 2
     * Expert patches its atlases constantly (hundreds of animated sprites re-uploaded every tick, and lazily stitched
     * sprites), so an item-covered scene paid ~1700 command buffers and submissions a frame (measured: 70,875
     * allocations over 42 world frames; uploadPatchedLevels was the loading-screen JFR's largest client-thread item).
     * The drain now opens the batch, every patch records into it in order, and it is submitted once - before the
     * staging ring may wait or wrap, before a mirror dump reads the image, and when the drain ends.
     */
    /**
     * {@code -Dfacet.vulkan.layoutTrace=true}: a ring of the last layout-relevant recordings and submissions of every
     * mirror with eight or more levels (the atlases), dumped when validation reports a layout error. Leg n3-e2ee-amd
     * named the 8192x8192 atlas with levels 0..4 left in TRANSFER_DST on the first world frame, and every upload path
     * reads as balanced; the order of the recordings and submissions is the evidence that is missing.
     */
    static final boolean LAYOUT_TRACE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.layoutTrace");
    /** Per image handle, the last 48 events of that image: a long-lived state needs its own history, not a shared ring. */
    private static final java.util.Map<Long, java.util.ArrayDeque<String>> LAYOUT_HISTORY =
            new java.util.LinkedHashMap<Long, java.util.ArrayDeque<String>>();
    private static final java.util.Map<Long, int[]> LAYOUT_EVENT_COUNTS = new java.util.HashMap<Long, int[]>();
    private static int layoutDumps;

    private void facet$trace(String what, VkCommandBuffer commandBuffer) {
        if (!LAYOUT_TRACE || this.mipLevels < 8 || this.image == VK_NULL_HANDLE) {
            return;
        }
        String line = this.width + "x" + this.height + " " + what
                + " cb=" + (commandBuffer == null ? "none" : Long.toHexString(commandBuffer.address()))
                + " batch=" + (this.patchBatch == null ? "none" : Long.toHexString(this.patchBatch.address()))
                + " batching=" + this.patchBatching + " deferred=" + this.deferredCount
                + " levels=" + java.util.Arrays.toString(java.util.Arrays.copyOf(this.levelLayouts,
                        Math.min(this.levelLayouts.length, 6)))
                + " t=" + System.nanoTime() / 1000L + " thread=" + Thread.currentThread().getName();
        synchronized (LAYOUT_HISTORY) {
            Long key = Long.valueOf(this.image);
            java.util.ArrayDeque<String> ring = LAYOUT_HISTORY.get(key);
            if (ring == null) {
                if (LAYOUT_HISTORY.size() >= 64) {
                    return;
                }
                ring = new java.util.ArrayDeque<String>();
                LAYOUT_HISTORY.put(key, ring);
                LAYOUT_EVENT_COUNTS.put(key, new int[1]);
            }
            if (ring.size() >= 48) {
                ring.removeFirst();
            }
            ring.addLast(line);
            LAYOUT_EVENT_COUNTS.get(key)[0]++;
        }
    }

    /** Prints the history of every traced image whose handle the message names; twice at most. */
    static void facet$dumpLayoutTrace(String reason, String message) {
        if (!LAYOUT_TRACE) {
            return;
        }
        synchronized (LAYOUT_HISTORY) {
            if (layoutDumps >= 2) {
                return;
            }
            boolean any = false;
            for (java.util.Map.Entry<Long, java.util.ArrayDeque<String>> entry : LAYOUT_HISTORY.entrySet()) {
                String hex = "0x" + Long.toHexString(entry.getKey().longValue());
                if (message == null || !message.contains(hex)) {
                    continue;
                }
                any = true;
                System.err.println("[Facet] FACET_LAYOUT_TRACE begin reason=" + reason + " image=" + hex
                        + " events=" + LAYOUT_EVENT_COUNTS.get(entry.getKey())[0]);
                for (String line : entry.getValue()) {
                    System.err.println("[Facet] FACET_LAYOUT_TRACE " + line);
                }
                System.err.println("[Facet] FACET_LAYOUT_TRACE end");
            }
            if (any) {
                layoutDumps++;
            }
        }
    }

    private boolean patchBatching;
    private VkCommandBuffer patchBatch;

    /**
     * Opens a patch batch for a run of patches the caller brackets - the atlas's animated sprites of one
     * {@code TextureMap.updateAnimations}, one patch per sprite. Measured 2026-11-05 (wall profile r69prof, warm ticks):
     * one command buffer and one submission per sprite put ~0.3 ms on every tick frame. Returns whether this call
     * opened the batch, so a caller nested inside an already open one does not close it.
     */
    public boolean beginPatchBatch() {
        if (this.patchBatching) {
            return false;
        }
        if (context.facet$textureUploadServiceOrNull() != null) {
            context.facet$drainTextureUploads();
        }
        this.patchBatching = true;
        this.regionDeferring = true;
        return true;
    }

    /** Closes a batch {@link #beginPatchBatch()} opened and submits what it recorded. */
    public void endPatchBatch() {
        if (this.patchBatch != null || this.deferredCount > 0) {
            facet$trace("endPatchBatch", null);
        }
        this.regionDeferring = false;
        this.patchBatching = false;
        submitPatchBatch();
    }

    /**
     * Inside an animation batch the sprites' regions are recorded together - one barrier, one
     * {@code vkCmdCopyBufferToImage} per mip level carrying every region, one barrier back - rather than each
     * sprite's barriers and copies being recorded on the spot. Measured 2026-11-05: skipping the animated uploads
     * altogether (r75anim, reps 1-2) took the warm tick frame from 5.43/4.77 ms to 4.57/4.44 ms, and the aligned
     * profile put the per-sprite copies at most of that path; RADV implements each buffer-to-image copy as its own
     * meta operation.
     */
    private boolean regionDeferring;
    private int deferredDepth;
    private int deferredCount;
    /** Per deferred region: level, x, y, width, height. */
    private int[] deferredRects = new int[5 * 64];
    private long[] deferredOffsets = new long[64];
    /** Reusable native copy-region scratch for {@link #flushDeferredRegions()}; freed in {@link #delete()}. */
    private VkBufferImageCopy.Buffer deferredCopyScratch;
    private int[] deferredLevelCounts = new int[16];

    private boolean facet$levelsSampled(int depth) {
        for (int level = 0; level < depth; level++) {
            if (levelLayout(level) != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                return false;
            }
        }
        return true;
    }

    private void facet$deferRegion(int level, long offset, int x, int y, int w, int h) {
        if (this.deferredCount == this.deferredOffsets.length) {
            this.deferredOffsets = java.util.Arrays.copyOf(this.deferredOffsets, this.deferredCount * 2);
            this.deferredRects = java.util.Arrays.copyOf(this.deferredRects, this.deferredCount * 10);
        }
        int i = this.deferredCount++;
        this.deferredOffsets[i] = offset;
        journalNote("deferred", x, y, w, h, level);
        int r = i * 5;
        this.deferredRects[r] = level;
        this.deferredRects[r + 1] = x;
        this.deferredRects[r + 2] = y;
        this.deferredRects[r + 3] = w;
        this.deferredRects[r + 4] = h;
    }

    /** Whether a level-0 rectangle meets any pending level-0 region; a copy's regions must not overlap. */
    private boolean facet$overlapsDeferred(int x, int y, int w, int h) {
        int[] rects = this.deferredRects;
        for (int i = 0; i < this.deferredCount; i++) {
            int r = i * 5;
            if (rects[r] == 0 && x < rects[r + 1] + rects[r + 3] && rects[r + 1] < x + w
                    && y < rects[r + 2] + rects[r + 4] && rects[r + 2] < y + h) {
                return true;
            }
        }
        return false;
    }

    /**
     * Records the pending regions into the open batch: the levels they touch go to TRANSFER_DST together, each level
     * takes one copy with all of its regions, and the levels return to sampling. Every deferred patch required its
     * levels to be in SHADER_READ_ONLY already, so that is the layout the barrier leaves and restores.
     */
    private void flushDeferredRegions() {
        int count = this.deferredCount;
        if (count == 0) {
            return;
        }
        int depth = this.deferredDepth;
        this.deferredCount = 0;
        this.deferredDepth = 0;
        if (this.patchBatch == null) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("animBatchBegin");
            try {
                this.patchBatch = context.beginCommands();
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("animBatchBegin");
            }
        }
        VkCommandBuffer commandBuffer = this.patchBatch;
        facet$trace("flushDeferredRegions count=" + count + " depth=" + depth, commandBuffer);
        boolean recorded = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT
                            | VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, depth, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, SAMPLING_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            int[] rects = this.deferredRects;
            if (this.deferredLevelCounts.length < depth) {
                this.deferredLevelCounts = new int[depth];
            }
            int[] levelCounts = this.deferredLevelCounts;
            for (int level = 0; level < depth; level++) {
                levelCounts[level] = 0;
            }
            int maxRegions = 0;
            for (int i = 0; i < count; i++) {
                int lvl = rects[i * 5];
                if (lvl >= 0 && lvl < depth) {
                    int next = ++levelCounts[lvl];
                    if (next > maxRegions) {
                        maxRegions = next;
                    }
                }
            }
            if (maxRegions > 0) {
                // Heap, not the MemoryStack: the first animation tick after a stitch flushes every animated sprite
                // at once (1730 regions over five levels on E2E-E, leg lt1-e2ee-amd), and five levels' arrays on the
                // 64 KiB stack threw "Out of stack space" after the opening barrier - the mixin swallows it, and the
                // half-recorded batch was submitted by the next tick: levels 0..4 left in TRANSFER_DST (5x 09600).
                // Reused across ticks and freed in delete() so steady-state animation ticks do not calloc/free per level.
                VkBufferImageCopy.Buffer copies = this.deferredCopyScratch;
                if (copies == null || copies.capacity() < maxRegions) {
                    if (copies != null) {
                        copies.free();
                    }
                    copies = VkBufferImageCopy.calloc(maxRegions);
                    this.deferredCopyScratch = copies;
                }
                for (int level = 0; level < depth; level++) {
                    int regions = levelCounts[level];
                    if (regions == 0) {
                        continue;
                    }
                    copies.clear();
                    copies.limit(regions);
                    int k = 0;
                    for (int i = 0; i < count; i++) {
                        int r = i * 5;
                        if (rects[r] != level) {
                            continue;
                        }
                        VkBufferImageCopy copy = copies.get(k++);
                        copy.bufferOffset(this.deferredOffsets[i]).bufferRowLength(0).bufferImageHeight(0);
                        copy.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level)
                                .baseArrayLayer(0).layerCount(1);
                        copy.imageOffset().set(rects[r + 1], rects[r + 2], 0);
                        copy.imageExtent().set(rects[r + 3], rects[r + 4], 1);
                    }
                    vkCmdCopyBufferToImage(commandBuffer, stagingBuffer, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            copies);
                }
            }
            barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, SAMPLING_STAGES, 0, null, null,
                    barrier);
            recorded = true;
        } finally {
            if (!recorded) {
                // A batch whose recording stopped between the two barriers leaves its levels in TRANSFER_DST if it
                // is ever submitted. Freed instead: the patches it held are lost, the layouts stay sampled.
                this.patchBatch = null;
                context.facet$abandonCommands(commandBuffer);
            }
        }
    }

    /** Submits the open patch batch, if any; its token becomes this texture's outstanding upload. */
    private void submitPatchBatch() {
        // Pending regions name slices of the staging ring this submission is about to fence: record them first.
        org.soutalab.facet.vulkan.FramePassTimings.begin("animBatchFlush");
        try {
            flushDeferredRegions();
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("animBatchFlush");
        }
        VkCommandBuffer batch = this.patchBatch;
        if (batch != null) {
            facet$trace("submitPatchBatch", batch);
            this.patchBatch = null;
            org.soutalab.facet.vulkan.FramePassTimings.begin("animBatchCmd");
            try {
                this.outstandingUploadToken = context.facet$submitDeferred(batch, 0L);
                if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
                    // The texture-to-token binding a later staging wait is charged to: TEXTURE_UPLOAD records the
                    // upload itself, but the submit that carries it - and the token awaitOutstandingUpload will
                    // wait on - was recorded nowhere (item 414, hole 6's recording half). Item 529: the instance
                    // serial joins it, so the mirror is identifiable even before its first fill names it.
                    org.soutalab.facet.vulkan.CrashBreadcrumbs.note3(
                            org.soutalab.facet.vulkan.CrashBreadcrumbs.DEFERRED_UPLOAD, glTextureName(),
                            this.outstandingUploadToken, this.instanceSerial);
                }
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("animBatchCmd");
            }
        }
    }

    /**
     * Records which submit this texture's outstanding token came from (item 529, instrument I2): the kind
     * names the assignment site, because every staging wait is charged as "texture staging reuse" even when
     * the token it waits on belongs to a transition that never read staging. Numbers only, like every ring
     * note: the GL name, the token, and this mirror's instance serial.
     */
    private void noteDeferredToken(int kind) {
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note3(kind, glTextureName(),
                    this.outstandingUploadToken, this.instanceSerial);
        }
    }

    /** Awaits this texture's own last deferred upload, when there is one still unconfirmed. */
    private void awaitOutstandingUpload() {
        if (this.outstandingUploadToken != VK_NULL_HANDLE) {
            long token = this.outstandingUploadToken;
            this.outstandingUploadToken = VK_NULL_HANDLE;
            // The reason names the owner (item 414, hole 6): it is the only text the wait's failure paths print,
            // and the measured detection #2 - a staging-reuse wait reporting DEVICE_LOST - left no record of
            // which texture's upload, or which batch token, it had been waiting on. The GL name is this mirror's
            // last upload's (-1 before any fill, which is itself the answer for a fresh mirror); item 529's
            // instance serial names the mirror even then, which is the case both reported losses actually hit.
            context.facet$awaitDeferredSubmit(token,
                    "texture staging reuse gl=" + glTextureName() + " serial=" + this.instanceSerial
                            + " token=" + token);
        }
    }

    private void destroyStaging() {
        // The buffer this destroys may still be named by an in-flight copy: confirm that submission first.
        awaitOutstandingUpload();
        VkDevice device = context.device();
        // No vkUnmapMemory: the mapping belongs to the slab and stays for the slab's whole life; this
        // texture only ever held an address inside it.
        stagingAddress = 0L;
        if (context.facet$recordingOpen()) {
            // A copy recorded into the still-open frame buffer may name this staging buffer: defer the
            // destroy and the slab release to the context's list, which never frees slab memory.
            context.facet$retireSlabBuffer(stagingBuffer, stagingAllocation, "texture.staging");
            stagingBuffer = 0L;
            stagingMemory = 0L;
            stagingAllocation = null;
            stagingCapacity = 0L;
            stagingCoherent = false;
            return;
        }
        if (stagingBuffer != 0L) {
            vkDestroyBuffer(device, stagingBuffer, null);
            stagingBuffer = 0L;
        }
        if (stagingAllocation != null) {
            // The slab range goes back as a deferred release keyed on the context's current slab release
            // value, the same shape as the image path and VulkanHostBuffer: no vkFreeMemory ever names slab memory.
            SlabAllocator.SlabAllocation retiredAllocation = stagingAllocation;
            stagingAllocation = null;
            stagingMemory = 0L;
            retiredAllocation.owner().release(retiredAllocation,
                    context.facet$slabReleaseValue());
        }
        if (stagingMemory != 0L) {
            VulkanContext.freeMemory(device, stagingMemory);
            stagingMemory = 0L;
        }
        stagingCapacity = 0L;
        stagingCoherent = false;
    }

    private void flushStaging() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMappedMemoryRange.Buffer range = VkMappedMemoryRange.calloc(1, stack);
            // The range names this texture's slab sub-allocation exactly (the slab memory, at the
            // allocation's offset, for the allocation's size), which avoids having to round the written
            // length up to nonCoherentAtomSize (flushing more than was written is always allowed, but a
            // range may not name a neighbour's sub-allocation).
            range.get(0).sType$Default().memory(stagingMemory)
                    .offset(stagingAllocation != null ? stagingAllocation.offset() : 0L)
                    .size(stagingAllocation != null ? stagingAllocation.size() : VK_WHOLE_SIZE);
            check(vkFlushMappedMemoryRanges(context.device(), range), "vkFlushMappedMemoryRanges(staging)");
        }
    }

    /**
     * Reads level 0 of a GL texture into a direct buffer, restoring all GL state it touches.
     * <p>
     * With a GL context this is the readback, and the buffer is freshly allocated here. Without one it is the upload the
     * game itself made, which the stub kept: same shape, same RGBA8 rows, no GL state to save or restore. Whether the
     * caller owns the buffer is what {@link GlLevel#owned} says.
     *
     * @return the pixel buffer plus the source size
     */
    private static GlLevel readGlLevel0(int glTextureId, int glTextureTarget) {
        return readGlLevel(glTextureId, glTextureTarget, 0);
    }

    /** How many levels the GL texture actually has, from its own {@code GL_TEXTURE_MAX_LEVEL}. */

    private static GlLevel readGlLevel(int glTextureId, int glTextureTarget, int level) {
        if (glTextureTarget != GL_TEXTURE_2D) {
            throw new IllegalArgumentException("Only GL_TEXTURE_2D can be mirrored, but the caller passed target 0x"
                    + Integer.toHexString(glTextureTarget) + "; a cube map or array texture would need one copy"
                    + " per layer");
        }
        if (glTextureId == 0) {
            throw new IllegalArgumentException("GL texture name 0 is not a texture");
        }
        // No context to read from: the only pixels that exist for this texture are the ones the game handed to GL,
        // and the stub kept them.
        return readCapturedLevel(glTextureId, level);
    }

    /**
     * The level of a GL texture as the bytes the game itself uploaded, for a run in which there is no GL context.
     * <p>
     * Under the stub there is no texture storage to read and {@code glGetTexImage} writes nothing: the pixels only exist
     * in the upload the game made, which the stub keeps. Asking it for them is the whole substitute for the readback,
     * and the answer is used exactly like a readback buffer - tightly packed RGBA8, the rows in the order the game
     * supplied them, no flip here and none there - so only the ownership differs.
     * <p>
     * Nothing is returned when the stub has no capture. A buffer nothing wrote, memcpy'd into the image, is a texture of
     * noise that the renderer samples long before any check could notice it; leaving the image without content instead
     * is what makes {@link #hasFullContent} false and the descriptor decision refuse the mirror.
     *
     * @return the captured pixels, owned by the stub (the caller must not free them) plus the captured size
     * @throws IllegalStateException if the stub captured nothing usable for this texture level
     */
    private static GlLevel readCapturedLevel(int glTextureId, int level) {
        // The one size source for this path: the capture reports the extent it was uploaded with, and the pixels and
        // that extent come from the same call, so no second query can disagree with them.
        int[] capturedSize = new int[2];
        ByteBuffer captured = VulkanTextureRegistry.captureStore().textureUploadRgba8(glTextureId, level,
                capturedSize);
        if (captured == null) {
            throw captureMiss(glTextureId, level, "the stub captured no upload for this texture level");
        }
        if (!VulkanTextureRegistry.captureStore().textureLevelHasGamePixels(glTextureId, level)) {
            // A surface exists but the game never wrote a pixel into it: the zero fill an allocation with a NULL data
            // pointer leaves. There is nothing to read, which is the same condition as a missing capture - and copying
            // the zeros would put them into a mirror that then samples as transparent content.
            throw captureMiss(glTextureId, level, "the level was allocated with no data and no upload ever wrote pixels"
                    + " into it, so the stub holds an extent but no game bytes");
        }
        int capturedWidth = capturedSize[0];
        int capturedHeight = capturedSize[1];
        if (capturedWidth <= 0 || capturedHeight <= 0) {
            throw captureMiss(glTextureId, level, "the captured upload reports size " + capturedWidth + "x"
                    + capturedHeight);
        }
        long bytes = (long) capturedWidth * (long) capturedHeight * BYTES_PER_PIXEL;
        if (bytes > Integer.MAX_VALUE) {
            throw captureMiss(glTextureId, level, "the captured upload is too large to mirror (" + bytes + " bytes)");
        }
        if (!captured.isDirect()) {
            throw captureMiss(glTextureId, level, "the captured upload is not a direct buffer, so its bytes have no"
                    + " address to copy from");
        }
        if (captured.position() != 0) {
            // The hash and the mip dump read this buffer with absolute indices while the copy takes its address, and
            // MemoryUtil.memAddress returns the address of the position - so a buffer that does not start at 0 would be
            // hashed from one byte and uploaded from another. Refused rather than repaired: an upload whose bytes are
            // not the ones the game handed over is exactly the class of silent wrongness this path exists to remove.
            throw captureMiss(glTextureId, level, "the captured upload starts at position " + captured.position()
                    + ", expected 0");
        }
        if (captured.limit() < (int) bytes) {
            throw captureMiss(glTextureId, level, "the captured upload holds " + captured.limit()
                    + " readable bytes, expected " + bytes + " for " + capturedWidth + "x" + capturedHeight);
        }
        return new GlLevel(captured, capturedWidth, capturedHeight, false);
    }

    private void requireAlive() {
        if (deleted) {
            throw new IllegalStateException("The mirrored texture was deleted");
        }
    }

    /**
     * {@return whether this wrapper owns its image}, i.e. whether an upload may write it.
     * <p>
     * A wrapper published over an image the renderer owns - a framebuffer's colour attachment - shares that image, and
     * its content is whatever its owner rendered. The raw-write refresh used to ask this question by calling the
     * upload, which threw an IllegalStateException on every frame for such a wrapper (measured in a world profile:
     * {@code requireOwned} was the only exception source on the client thread, one stack fill per raw write). The
     * predicate answers it without the exception.
     */
    public boolean facet$ownsImage() {
        return this.ownsImage;
    }

    /**
     * {@return whether this texture's sampler compares against a reference value} - publication took the
     * source GL texture's recorded {@code GL_TEXTURE_COMPARE_MODE}, so this answers for the sampler the
     * descriptor will carry. A shadow sampler binding resolved to a texture whose sampler does not compare
     * would run a Dref fetch through a plain sampler, whose result is undefined; the mod-program prepare
     * path asks this so it can refuse that pairing by name instead.
     */
    public boolean facet$samplerCompares() {
        return this.samplerCompareEnable;
    }

    /**
     * Refuses a write, a resize or a diagnostic copy on a wrapper whose image belongs to someone else.
     * <p>
     * A shared image is handed over for sampling only. Writing it would overwrite the frame the owner rendered into
     * it, resizing it would replace a resource the owner still holds, and reading it through the mirror dump would
     * transition it out of the layout the handshake promised. All three are refused with the reason rather than
     * silently doing the wrong thing to another owner's image.
     */
    private void requireOwned(String what) {
        requireAlive();
        if (!this.ownsImage) {
            throw new IllegalStateException("This wrapper shares an image the renderer owns, so it cannot be used for "
                    + what + "; the content of a shared image is what its owner rendered into it");
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " returned " + result);
        }
    }

    /** One GL level-0 readback or captured upload: the pixels plus the size they were read or captured with. */
    private static final class GlLevel {
        final ByteBuffer pixels;
        final int width;
        final int height;
        /** Whether this class allocated {@link #pixels} and has to free it; a captured upload belongs to the stub. */
        final boolean owned;

        GlLevel(ByteBuffer pixels, int width, int height) {
            this(pixels, width, height, true);
        }

        GlLevel(ByteBuffer pixels, int width, int height, boolean owned) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
            this.owned = owned;
        }
    }
}
