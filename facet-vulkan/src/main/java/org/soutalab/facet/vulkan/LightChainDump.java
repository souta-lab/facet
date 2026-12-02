package org.soutalab.facet.vulkan;

import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.core.DebugProps;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The light-supply-chain dump for Lane 3 (the direct-GL converter): the three
 * readouts the fp2 distant-blackening discrimination was missing, taken at the
 * draw seat of {@link VulkanDirectGlSink} (record LEG-PROG41-DUMP-2026-12-02,
 * instrument-gap escalation). The blackening's fragment form is
 * {@code sampleTerrain() x texture(lightmap_texture, fs_in.light) x diffuseLight(normal)}
 * - shape and atlas colour survive, so only the lightmap multiplication can
 * blacken a face - and the seat split into three sub-candidates this dump
 * separates on values:
 *
 * <ul>
 *   <li>(a) the {@code in_light} values themselves - read through (b)'s layout
 *       and (c)'s texture, so (a) is what remains once both check out;</li>
 *   <li>(b) the conversion of attribute location 2 (and every other location):
 *       {@code FACET_LIGHTCHAIN_LAYOUT} prints, per program, the effective
 *       attribute list the pipeline's vertex input state is built from - the
 *       span's own list when the producer supplied one, else the program's
 *       registered list, the same selection {@code createPipeline} makes - with
 *       each location's VkFormat, its numeric class and whether the format is a
 *       normalized one (in Vulkan normalization is a property of the format:
 *       UNORM/SNORM read as normalized, USCALED/SSCALED as scaled integers,
 *       UINT/SINT raw, SFLOAT as float), plus the cumulative byte offset the
 *       pipeline assigns and the vertex stride;</li>
 *   <li>(c) the texture bound at each sampler unit, unit 1 (the lightmap seat
 *       in the target family) included: {@code FACET_LIGHTCHAIN_SAMPLERS}
 *       prints per unit the GL texture name, the VkImageView and VkImage the
 *       descriptor names, the mirror's real extent and VkFormat, and whether
 *       the mirror ever held whole content ({@code VulkanGlTexture.hasFullContent}).
 *       The sink seat retains no CPU texels, so a content census is not part of
 *       this readout; identity plus extent plus the whole-content flag is what
 *       separates "another image is bound" from "the right image is bound".</li>
 * </ul>
 *
 * <p>And the state the family multiplies by: {@code FACET_LIGHTCHAIN_BLOCK}
 * names every guest block a program-set build resolved (binding, block name,
 * storage class, the guest buffer's sink id and Vulkan handle, offset and
 * range, and a hash of the first {@value #BLOCK_HEAD_BYTES} bytes), and for a
 * uniform block named {@code GLSTATE} - the FP2 family's camera/fog block -
 * {@code FACET_LIGHTCHAIN_GLSTATE} additionally decodes the std140 layout the
 * family's own shader declares: the camera modelviewprojection (16 floats),
 * {@code position_floor} (3 ints at byte 64), {@code position_fract} (3 floats
 * at byte 80), and the fog colour (4 floats at byte 96) with density / start /
 * end / scale (floats at bytes 112..124), read from the guest buffer's mapped
 * memory at the very build that names it for a draw.
 *
 * <p>Discipline: a line prints only when its key changes - the layout key is
 * the program plus the layout itself, the sampler key the program plus the
 * bound tuple, the block key the program, binding, buffer identity, offset,
 * range and head hash (so a GLSTATE whose camera values move reprints, a
 * steady one does not). A process-wide line bound
 * ({@code -Dfacet.debug.lightChainDumpLimit}, default
 * {@value #DEFAULT_MAX_LINES}) caps the total; the first suppressed line
 * prints one {@code FACET_LIGHTCHAIN_CAP} marker. An optional target filter
 * ({@code -Dfacet.debug.lightChainDumpProgram=<gl program handle>}, default
 * unset = every program) narrows the dump to one program. Lines pass through
 * {@code FacetLogLimiter}'s per-tag bound like every {@code [Facet]} line, so
 * an armed leg raises {@code -Dfacet.debug.logLinesPerTag} as usual.
 *
 * <p><b>The second seat family (the discrimination leg's carry-over).</b> The
 * first discrimination leg (record LEG-LIGHTCHAIN-DISCRIM-2026-12-02) ran the
 * three readouts above over the fp2 scene and got zero lines for the terrain
 * family (GL programs 36 + 30, 79,698 draws): the sink seats above sit behind
 * the draw's pipeline/descriptor resolution, and the family's draws never
 * produced a line there - while the assembler's DRAW_UV readout, taken in
 * {@code DirectGlDrawAssembler} beside the span the draw is submitted with,
 * observed every one of them. The readouts therefore gained seats on the path
 * the family provably travels:
 *
 * <ul>
 *   <li>{@code FACET_LIGHTCHAIN_LAYOUT_ASM}, at the assembler's DRAW_UV seat:
 *       the converted layout handed to the sink with the span (location,
 *       VkFormat, class, normalized flag, the cumulative offsets the sink's
 *       own walk assigns) printed beside the guest's own resolution of the
 *       same locations (buffer, offset, stride, GL type, size, normalized) -
 *       the (b) comparison in one line, with no cross-referencing between
 *       readouts. The line names both program numbers ({@code prog} is the
 *       GL program the DRAW_UV lines and the shader dumps use, {@code
 *       sinkProg} the sink handle the sink seats print), and the target
 *       filter accepts either number at this seat;</li>
 *   <li>{@code FACET_LIGHTCHAIN_LIGHT}, at the same seat: the value census
 *       sub-candidate (a) was missing - for a program that declares an {@code
 *       in_light} vertex attribute, the values of that attribute's column
 *       over the vertex pool the draw consumes, read from the source
 *       shadow the assembler itself reads: per-component raw min/max (and
 *       the normalized range for a normalized type), the count of vertices
 *       whose components are all zero (dark), and the first vertex's raw
 *       components;</li>
 *   <li>the SAMPLERS and BLOCK/GLSTATE readouts additionally print at the
 *       sink's two executor-push seats ({@code setProgramSamplerTextures} /
 *       {@code setProgramBlockBuffers}), which every assembler-submitted
 *       draw passes on its way to {@code submitDraw}: the sampler push
 *       resolves the pushed texture-table ids against the sink's own
 *       registry, and the block push reads the resolved guest buffers'
 *       mapped heads exactly as the program-set seat does. A push whose
 *       texture id names no mirror prints the unit with zeroed identity -
 *       the unresolved form, never a guess at another unit's mirror.</li>
 *   <li>{@code FACET_LIGHTCHAIN_UV}, at the same assembler seat, built
 *       only while the lightmap readback is also armed: the texel
 *       footprint the in_light values name against the extent the
 *       readback's registry recorded for the program's lightmap unit -
 *       the sampling side of the third seat, whose content side is the
 *       readback itself. A draw whose program has no recorded extent
 *       gets the {@code noextent} form line instead of silence.</li>
 * </ul>
 *
 * <p>The texel-content seat this dump's first record named as the next
 * step now exists as {@link LightmapReadback}: the second discrimination
 * leg (record LEG-LIGHTCHAIN-DISCRIM-2-2026-12-02) excluded (b) and (c)
 * and left the bound mirror's texel content and the sampling coordinates
 * as the remaining candidates, and the readback reads the first while
 * the UV line above reads the second.
 *
 * <p>Switches: {@code -Dfacet.debug.lightChainDump=true} (default off).
 * While off, the sink seats pay one read of the static-final {@link #ENABLED}
 * each - the layout, sampler and block hooks all sit behind
 * {@code if (LightChainDump.ENABLED)} guards, and nothing is read, built or
 * copied inside them. That shape is pinned by {@code LightChainDumpWiringTest}.
 */
public final class LightChainDump {

    /** The gate: one static-final boolean read at each seat while off. */
    public static final boolean ENABLED = DebugProps.bool("facet.debug.lightChainDump");

    /** The line bound every run before the limit property existed was capped by. */
    static final int DEFAULT_MAX_LINES = 2048;

    static int maxLines = boundedLimit(
            Integer.getInteger("facet.debug.lightChainDumpLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);

    /** Only this GL program is dumped when the property names one; -1 dumps all. */
    static final long TARGET_PROGRAM = Long.getLong("facet.debug.lightChainDumpProgram", -1L).longValue();

    /** Bytes of a resolved block the dump reads and hashes at the build seat. */
    static final int BLOCK_HEAD_BYTES = 128;

    /** Bytes the GLSTATE decode needs: the fog scale float ends at byte 128. */
    static final int GLSTATE_BYTES = 128;

    private static final Set<String> PRINTED = new HashSet<>();
    private static int lines;
    private static int suppressed;
    private static boolean capMarked;

    private LightChainDump() {
    }

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    /** Whether this program is inside the dump's target filter. */
    static boolean accepts(long programHandle) {
        return TARGET_PROGRAM < 0L || TARGET_PROGRAM == programHandle;
    }

    /**
     * Whether either of a draw's two program numbers is inside the target
     * filter: the assembler seats know a draw by its GL program and its sink
     * handle both, and the leg aiming the filter at the family may hold
     * either number (the shader dumps and DRAW_UV lines use the GL number,
     * the sink seats the handle), so the assembler seats accept a match on
     * either.
     */
    public static boolean acceptsEither(long first, long second) {
        return TARGET_PROGRAM < 0L || TARGET_PROGRAM == first || TARGET_PROGRAM == second;
    }

    /**
     * Emits one prebuilt line under its key: the assembler seats build their
     * lines beside the span (where the values live) and hand them over at the
     * submit that consumes them, the DRAW_UV line's own discipline.
     */
    public static boolean emitKeyed(String key, String line) {
        return emitNew(key, line);
    }

    /**
     * Prints {@code line} unless an identical {@code key} already printed or the
     * process line bound is spent; a first suppression prints the cap marker.
     *
     * @return true when the line was printed
     */
    static synchronized boolean emitNew(String key, String line) {
        if (PRINTED.contains(key)) {
            return false;
        }
        if (lines >= maxLines) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_LIGHTCHAIN_CAP limit=" + maxLines);
            }
            return false;
        }
        PRINTED.add(key);
        lines++;
        System.out.println(line);
        return true;
    }

    // -- (b) the converted vertex input layout -------------------------------

    /**
     * Notes one program's effective vertex layout: the attribute list the
     * pipeline's vertex input state is built from, in list order, with the
     * cumulative offsets {@code createPipeline} assigns. Prints on change only.
     */
    static void noteLayout(long programHandle, int strideBytes, boolean fromSpan,
                           int[] locations, int[] formats, int[] offsets) {
        String line = layoutLine(programHandle, strideBytes, fromSpan, locations, formats, offsets);
        emitNew("L|" + line, line);
    }

    static String layoutLine(long programHandle, int strideBytes, boolean fromSpan,
                             int[] locations, int[] formats, int[] offsets) {
        StringBuilder text = new StringBuilder(256);
        text.append("[Facet] FACET_LIGHTCHAIN_LAYOUT prog=").append(programHandle)
                .append(" src=").append(fromSpan ? "span" : "program")
                .append(" stride=").append(strideBytes)
                .append(" attribs=").append(locations.length);
        for (int i = 0; i < locations.length; i++) {
            text.append(" loc").append(locations[i]).append('=')
                    .append(formatName(formats[i])).append('(').append(formats[i]).append(')')
                    .append('/').append(formatClass(formats[i]))
                    .append("/norm=").append(formatNormalized(formats[i]) ? 1 : 0)
                    .append("/off=").append(offsets[i]);
        }
        return text.toString();
    }

    // -- (c) the per-unit texture bindings ------------------------------------

    /**
     * Notes the textures one draw's sampler set names, in unit order. The GL
     * names come from the program's sampler table, the views / images / extents
     * / formats from the resolved mirrors themselves. Prints on change only.
     */
    static void noteSamplers(long programHandle, long[] glTextureIds, VulkanGlTexture[] textures) {
        long[] views = new long[textures.length];
        long[] images = new long[textures.length];
        int[] widths = new int[textures.length];
        int[] heights = new int[textures.length];
        int[] formats = new int[textures.length];
        boolean[] fullContent = new boolean[textures.length];
        for (int i = 0; i < textures.length; i++) {
            views[i] = textures[i].view();
            images[i] = textures[i].image();
            widths[i] = textures[i].width();
            heights[i] = textures[i].height();
            formats[i] = textures[i].format();
            fullContent[i] = textures[i].hasFullContent();
        }
        noteSamplersResolved(programHandle, glTextureIds, views, images,
                widths, heights, formats, fullContent);
    }

    /**
     * Notes one sampler resolution in already-extracted facts: the push
     * seat's form, where the sink resolved the executor's pushed texture ids
     * itself and a unit whose id names no mirror arrives as zeroed identity
     * (extent 0x0, format 0, {@code full=0}) - the unresolved form, printed
     * as itself rather than skipped, so a unit the resolution lost stays
     * visible in the readout.
     */
    static void noteSamplersResolved(long programHandle, long[] glTextureIds, long[] views, long[] images,
                                     int[] widths, int[] heights, int[] formats, boolean[] fullContent) {
        String line = samplersLine(programHandle, glTextureIds, views, images,
                widths, heights, formats, fullContent);
        emitNew("S|" + line, line);
    }

    static String samplersLine(long programHandle, long[] glTextureIds, long[] views, long[] images,
                               int[] widths, int[] heights, int[] formats, boolean[] fullContent) {
        StringBuilder text = new StringBuilder(256);
        text.append("[Facet] FACET_LIGHTCHAIN_SAMPLERS prog=").append(programHandle)
                .append(" units=").append(views.length);
        for (int i = 0; i < views.length; i++) {
            text.append(" unit").append(i)
                    .append("={gl=").append(i < glTextureIds.length ? glTextureIds[i] : -1L)
                    .append(" view=0x").append(Long.toHexString(views[i]))
                    .append(" image=0x").append(Long.toHexString(images[i]))
                    .append(' ').append(widths[i]).append('x').append(heights[i])
                    .append(' ').append(formatName(formats[i])).append('(').append(formats[i]).append(')')
                    .append(" full=").append(fullContent[i] ? 1 : 0)
                    .append('}');
        }
        return text.toString();
    }

    // -- the guest blocks, and GLSTATE's decoded values ------------------------

    /**
     * Notes one block a program-set build resolved: a real guest buffer, or the
     * zero stand-in when the guest bound nothing usable ({@code dummy}). For a
     * uniform block named {@code GLSTATE} with at least {@link #GLSTATE_BYTES}
     * head bytes, the decoded state line follows the block line. Prints on
     * change only; the head hash is part of the key, so moved values reprint.
     */
    static void noteBlock(long programHandle, int binding, String name, boolean storage,
                          long sinkBufferId, long vkBuffer, long offset, long range,
                          boolean dummy, byte[] head) {
        int headHash = head == null ? 0 : java.util.Arrays.hashCode(head);
        String line = blockLine(programHandle, binding, name, storage,
                sinkBufferId, vkBuffer, offset, range, dummy, head == null ? 0 : head.length, headHash);
        emitNew("B|" + line, line);
        if (!storage && !dummy && head != null && head.length >= GLSTATE_BYTES
                && "GLSTATE".equals(name)) {
            String state = glStateLine(programHandle, binding, head);
            emitNew("G|" + state, state);
        }
    }

    static String blockLine(long programHandle, int binding, String name, boolean storage,
                            long sinkBufferId, long vkBuffer, long offset, long range,
                            boolean dummy, int headBytes, int headHash) {
        return "[Facet] FACET_LIGHTCHAIN_BLOCK prog=" + programHandle
                + " binding=" + binding
                + " name=" + (name == null ? "?" : name)
                + " storage=" + (storage ? 1 : 0)
                + " buffer=" + sinkBufferId
                + " vkBuffer=0x" + Long.toHexString(vkBuffer)
                + " offset=" + offset
                + " range=" + range
                + " dummy=" + (dummy ? 1 : 0)
                + " headBytes=" + headBytes
                + " headHash=" + headHash;
    }

    /**
     * Decodes the GLSTATE std140 layout the FP2 family's shader declares:
     * {@code GlCamera} (modelviewprojection at 0, position_floor at 64,
     * position_fract at 80) and {@code GlFog} (colour at 96, density / start /
     * end / scale at 112..124), little-endian as std140 lays out on the hosts
     * this converter runs on.
     */
    static String glStateLine(long programHandle, int binding, byte[] head) {
        ByteBuffer bytes = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        StringBuilder text = new StringBuilder(384);
        text.append("[Facet] FACET_LIGHTCHAIN_GLSTATE prog=").append(programHandle)
                .append(" binding=").append(binding)
                .append(" mvp=[");
        for (int i = 0; i < 16; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(f(bytes.getFloat(i * 4)));
        }
        text.append("] posFloor=(")
                .append(bytes.getInt(64)).append(',')
                .append(bytes.getInt(68)).append(',')
                .append(bytes.getInt(72)).append(')')
                .append(" posFract=(")
                .append(f(bytes.getFloat(80))).append(',')
                .append(f(bytes.getFloat(84))).append(',')
                .append(f(bytes.getFloat(88))).append(')')
                .append(" fogColor=(")
                .append(f(bytes.getFloat(96))).append(',')
                .append(f(bytes.getFloat(100))).append(',')
                .append(f(bytes.getFloat(104))).append(',')
                .append(f(bytes.getFloat(108))).append(')')
                .append(" fogDensity=").append(f(bytes.getFloat(112)))
                .append(" fogStart=").append(f(bytes.getFloat(116)))
                .append(" fogEnd=").append(f(bytes.getFloat(120)))
                .append(" fogScale=").append(f(bytes.getFloat(124)));
        return text.toString();
    }

    private static String f(float value) {
        return Float.toString(value);
    }

    // -- VkFormat vocabulary ----------------------------------------------------

    /** Whether the format reads normalized (UNORM/SNORM) in the shader. */
    static boolean formatNormalized(int vkFormat) {
        String formatClass = formatClass(vkFormat);
        return "UNORM".equals(formatClass) || "SNORM".equals(formatClass);
    }

    /** The numeric class of a format: FLOAT, UINT, SINT, UNORM, SNORM, USCALED or SSCALED. */
    static String formatClass(int vkFormat) {
        return switch (vkFormat) {
            case VK10.VK_FORMAT_R8_UNORM, VK10.VK_FORMAT_R8G8_UNORM, VK10.VK_FORMAT_R8G8B8_UNORM,
                    VK10.VK_FORMAT_R8G8B8A8_UNORM, VK10.VK_FORMAT_B8G8R8A8_UNORM,
                    VK10.VK_FORMAT_R16_UNORM, VK10.VK_FORMAT_R16G16_UNORM,
                    VK10.VK_FORMAT_R16G16B16_UNORM, VK10.VK_FORMAT_R16G16B16A16_UNORM,
                    VK10.VK_FORMAT_D16_UNORM -> "UNORM";
            case VK10.VK_FORMAT_R8_SNORM, VK10.VK_FORMAT_R8G8_SNORM, VK10.VK_FORMAT_R8G8B8_SNORM,
                    VK10.VK_FORMAT_R8G8B8A8_SNORM,
                    VK10.VK_FORMAT_R16_SNORM, VK10.VK_FORMAT_R16G16_SNORM,
                    VK10.VK_FORMAT_R16G16B16_SNORM, VK10.VK_FORMAT_R16G16B16A16_SNORM -> "SNORM";
            case VK10.VK_FORMAT_R8_UINT, VK10.VK_FORMAT_R8G8_UINT, VK10.VK_FORMAT_R8G8B8_UINT,
                    VK10.VK_FORMAT_R8G8B8A8_UINT,
                    VK10.VK_FORMAT_R16_UINT, VK10.VK_FORMAT_R16G16_UINT,
                    VK10.VK_FORMAT_R16G16B16_UINT, VK10.VK_FORMAT_R16G16B16A16_UINT,
                    VK10.VK_FORMAT_R32_UINT, VK10.VK_FORMAT_R32G32_UINT,
                    VK10.VK_FORMAT_R32G32B32_UINT, VK10.VK_FORMAT_R32G32B32A32_UINT -> "UINT";
            case VK10.VK_FORMAT_R8_SINT, VK10.VK_FORMAT_R8G8_SINT, VK10.VK_FORMAT_R8G8B8_SINT,
                    VK10.VK_FORMAT_R8G8B8A8_SINT,
                    VK10.VK_FORMAT_R16_SINT, VK10.VK_FORMAT_R16G16_SINT,
                    VK10.VK_FORMAT_R16G16B16_SINT, VK10.VK_FORMAT_R16G16B16A16_SINT,
                    VK10.VK_FORMAT_R32_SINT, VK10.VK_FORMAT_R32G32_SINT,
                    VK10.VK_FORMAT_R32G32B32_SINT, VK10.VK_FORMAT_R32G32B32A32_SINT -> "SINT";
            case VK10.VK_FORMAT_R8_USCALED, VK10.VK_FORMAT_R8G8_USCALED,
                    VK10.VK_FORMAT_R8G8B8_USCALED, VK10.VK_FORMAT_R8G8B8A8_USCALED,
                    VK10.VK_FORMAT_R16_USCALED, VK10.VK_FORMAT_R16G16_USCALED,
                    VK10.VK_FORMAT_R16G16B16_USCALED, VK10.VK_FORMAT_R16G16B16A16_USCALED -> "USCALED";
            case VK10.VK_FORMAT_R8_SSCALED, VK10.VK_FORMAT_R8G8_SSCALED,
                    VK10.VK_FORMAT_R8G8B8_SSCALED, VK10.VK_FORMAT_R8G8B8A8_SSCALED,
                    VK10.VK_FORMAT_R16_SSCALED, VK10.VK_FORMAT_R16G16_SSCALED,
                    VK10.VK_FORMAT_R16G16B16_SSCALED, VK10.VK_FORMAT_R16G16B16A16_SSCALED -> "SSCALED";
            case VK10.VK_FORMAT_R16_SFLOAT, VK10.VK_FORMAT_R16G16_SFLOAT,
                    VK10.VK_FORMAT_R16G16B16_SFLOAT, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                    VK10.VK_FORMAT_R32_SFLOAT, VK10.VK_FORMAT_R32G32_SFLOAT,
                    VK10.VK_FORMAT_R32G32B32_SFLOAT, VK10.VK_FORMAT_R32G32B32A32_SFLOAT,
                    VK10.VK_FORMAT_R64_SFLOAT, VK10.VK_FORMAT_R64G64_SFLOAT,
                    VK10.VK_FORMAT_R64G64B64_SFLOAT, VK10.VK_FORMAT_R64G64B64A64_SFLOAT,
                    VK10.VK_FORMAT_D32_SFLOAT -> "FLOAT";
            default -> "OTHER";
        };
    }

    private static final Map<Integer, String> FORMAT_NAMES = buildFormatNames();

    /** The short name of a format, or {@code VK_FORMAT_<value>} outside the named set. */
    static String formatName(int vkFormat) {
        String name = FORMAT_NAMES.get(vkFormat);
        return name != null ? name : "VK_FORMAT_" + vkFormat;
    }

    private static Map<Integer, String> buildFormatNames() {
        Map<Integer, String> names = new HashMap<>();
        // The families the assembler's attribute table can produce (8/16/32/64-bit
        // components, one to four of them), plus the texture formats the sampler
        // dump meets. Names follow the Vulkan spelling without the VK_FORMAT_ prefix.
        int[][] suffixFormats = {
                {VK10.VK_FORMAT_R8_UNORM, VK10.VK_FORMAT_R8G8_UNORM, VK10.VK_FORMAT_R8G8B8_UNORM, VK10.VK_FORMAT_R8G8B8A8_UNORM},
                {VK10.VK_FORMAT_R8_SNORM, VK10.VK_FORMAT_R8G8_SNORM, VK10.VK_FORMAT_R8G8B8_SNORM, VK10.VK_FORMAT_R8G8B8A8_SNORM},
                {VK10.VK_FORMAT_R8_UINT, VK10.VK_FORMAT_R8G8_UINT, VK10.VK_FORMAT_R8G8B8_UINT, VK10.VK_FORMAT_R8G8B8A8_UINT},
                {VK10.VK_FORMAT_R8_SINT, VK10.VK_FORMAT_R8G8_SINT, VK10.VK_FORMAT_R8G8B8_SINT, VK10.VK_FORMAT_R8G8B8A8_SINT},
                {VK10.VK_FORMAT_R8_USCALED, VK10.VK_FORMAT_R8G8_USCALED, VK10.VK_FORMAT_R8G8B8_USCALED, VK10.VK_FORMAT_R8G8B8A8_USCALED},
                {VK10.VK_FORMAT_R8_SSCALED, VK10.VK_FORMAT_R8G8_SSCALED, VK10.VK_FORMAT_R8G8B8_SSCALED, VK10.VK_FORMAT_R8G8B8A8_SSCALED},
                {VK10.VK_FORMAT_R16_UNORM, VK10.VK_FORMAT_R16G16_UNORM, VK10.VK_FORMAT_R16G16B16_UNORM, VK10.VK_FORMAT_R16G16B16A16_UNORM},
                {VK10.VK_FORMAT_R16_SNORM, VK10.VK_FORMAT_R16G16_SNORM, VK10.VK_FORMAT_R16G16B16_SNORM, VK10.VK_FORMAT_R16G16B16A16_SNORM},
                {VK10.VK_FORMAT_R16_UINT, VK10.VK_FORMAT_R16G16_UINT, VK10.VK_FORMAT_R16G16B16_UINT, VK10.VK_FORMAT_R16G16B16A16_UINT},
                {VK10.VK_FORMAT_R16_SINT, VK10.VK_FORMAT_R16G16_SINT, VK10.VK_FORMAT_R16G16B16_SINT, VK10.VK_FORMAT_R16G16B16A16_SINT},
                {VK10.VK_FORMAT_R16_USCALED, VK10.VK_FORMAT_R16G16_USCALED, VK10.VK_FORMAT_R16G16B16_USCALED, VK10.VK_FORMAT_R16G16B16A16_USCALED},
                {VK10.VK_FORMAT_R16_SSCALED, VK10.VK_FORMAT_R16G16_SSCALED, VK10.VK_FORMAT_R16G16B16_SSCALED, VK10.VK_FORMAT_R16G16B16A16_SSCALED},
                {VK10.VK_FORMAT_R16_SFLOAT, VK10.VK_FORMAT_R16G16_SFLOAT, VK10.VK_FORMAT_R16G16B16_SFLOAT, VK10.VK_FORMAT_R16G16B16A16_SFLOAT},
                {VK10.VK_FORMAT_R32_UINT, VK10.VK_FORMAT_R32G32_UINT, VK10.VK_FORMAT_R32G32B32_UINT, VK10.VK_FORMAT_R32G32B32A32_UINT},
                {VK10.VK_FORMAT_R32_SINT, VK10.VK_FORMAT_R32G32_SINT, VK10.VK_FORMAT_R32G32B32_SINT, VK10.VK_FORMAT_R32G32B32A32_SINT},
                {VK10.VK_FORMAT_R32_SFLOAT, VK10.VK_FORMAT_R32G32_SFLOAT, VK10.VK_FORMAT_R32G32B32_SFLOAT, VK10.VK_FORMAT_R32G32B32A32_SFLOAT},
                {VK10.VK_FORMAT_R64_SFLOAT, VK10.VK_FORMAT_R64G64_SFLOAT, VK10.VK_FORMAT_R64G64B64_SFLOAT, VK10.VK_FORMAT_R64G64B64A64_SFLOAT},
        };
        String[] suffixes = {"UNORM", "SNORM", "UINT", "SINT", "USCALED", "SSCALED",
                "UNORM", "SNORM", "UINT", "SINT", "USCALED", "SSCALED", "SFLOAT",
                "UINT", "SINT", "SFLOAT", "SFLOAT"};
        int[] bits = {8, 8, 8, 8, 8, 8, 16, 16, 16, 16, 16, 16, 16, 32, 32, 32, 64};
        String[] componentLetters = {"R", "G", "B", "A"};
        for (int row = 0; row < suffixFormats.length; row++) {
            for (int components = 1; components <= 4; components++) {
                StringBuilder name = new StringBuilder();
                for (int c = 0; c < components; c++) {
                    name.append(componentLetters[c]).append(bits[row]);
                }
                name.append('_').append(suffixes[row]);
                names.put(suffixFormats[row][components - 1], name.toString());
            }
        }
        names.put(VK10.VK_FORMAT_B8G8R8A8_UNORM, "B8G8R8A8_UNORM");
        names.put(VK10.VK_FORMAT_R8G8B8A8_SRGB, "R8G8B8A8_SRGB");
        names.put(VK10.VK_FORMAT_B8G8R8A8_SRGB, "B8G8R8A8_SRGB");
        names.put(VK10.VK_FORMAT_D16_UNORM, "D16_UNORM");
        names.put(VK10.VK_FORMAT_D32_SFLOAT, "D32_SFLOAT");
        names.put(VK10.VK_FORMAT_D32_SFLOAT_S8_UINT, "D32_SFLOAT_S8_UINT");
        names.put(VK10.VK_FORMAT_D16_UNORM_S8_UINT, "D16_UNORM_S8_UINT");
        names.put(VK10.VK_FORMAT_D24_UNORM_S8_UINT, "D24_UNORM_S8_UINT");
        names.put(VK10.VK_FORMAT_R16G16B16A16_SFLOAT, "R16G16B16A16_SFLOAT");
        return names;
    }

    // -- the assembler seats: the converted layout beside the guest's own -----

    /**
     * The byte size of one attribute in a converted format: the same table
     * the sink's cumulative-offset walk ({@code VulkanDirectGlSink}'s
     * {@code attribByteSize}) applies when it builds a pipeline's vertex
     * input state, mirrored here so the assembler seat can print the offsets
     * the pipeline will use without reaching into the sink. The sink seat's
     * LAYOUT line stays the authority for a pipeline that exists; this table
     * is pinned against the format vocabulary by the contract test.
     */
    public static int formatByteSize(int vkFormat) {
        return switch (vkFormat) {
            case VK10.VK_FORMAT_R8_UNORM, VK10.VK_FORMAT_R8_SNORM,
                    VK10.VK_FORMAT_R8_UINT, VK10.VK_FORMAT_R8_SINT,
                    VK10.VK_FORMAT_R8_USCALED, VK10.VK_FORMAT_R8_SSCALED -> 1;
            case VK10.VK_FORMAT_R8G8_UNORM, VK10.VK_FORMAT_R8G8_SNORM,
                    VK10.VK_FORMAT_R8G8_UINT, VK10.VK_FORMAT_R8G8_SINT,
                    VK10.VK_FORMAT_R8G8_USCALED, VK10.VK_FORMAT_R8G8_SSCALED,
                    VK10.VK_FORMAT_R16_UNORM, VK10.VK_FORMAT_R16_SNORM,
                    VK10.VK_FORMAT_R16_UINT, VK10.VK_FORMAT_R16_SINT,
                    VK10.VK_FORMAT_R16_USCALED, VK10.VK_FORMAT_R16_SSCALED,
                    VK10.VK_FORMAT_R16_SFLOAT -> 2;
            case VK10.VK_FORMAT_R8G8B8_UNORM, VK10.VK_FORMAT_R8G8B8_SNORM,
                    VK10.VK_FORMAT_R8G8B8_UINT, VK10.VK_FORMAT_R8G8B8_SINT,
                    VK10.VK_FORMAT_R8G8B8_USCALED, VK10.VK_FORMAT_R8G8B8_SSCALED -> 3;
            case VK10.VK_FORMAT_R8G8B8A8_UNORM,
                    VK10.VK_FORMAT_R8G8B8A8_SNORM,
                    VK10.VK_FORMAT_R8G8B8A8_UINT,
                    VK10.VK_FORMAT_R8G8B8A8_SINT,
                    VK10.VK_FORMAT_R8G8B8A8_USCALED,
                    VK10.VK_FORMAT_R8G8B8A8_SSCALED,
                    VK10.VK_FORMAT_R16G16_UNORM, VK10.VK_FORMAT_R16G16_SNORM,
                    VK10.VK_FORMAT_R16G16_UINT, VK10.VK_FORMAT_R16G16_SINT,
                    VK10.VK_FORMAT_R16G16_USCALED, VK10.VK_FORMAT_R16G16_SSCALED,
                    VK10.VK_FORMAT_R16G16_SFLOAT,
                    VK10.VK_FORMAT_R32_SFLOAT, VK10.VK_FORMAT_R32_UINT, VK10.VK_FORMAT_R32_SINT -> 4;
            case VK10.VK_FORMAT_R16G16B16_UNORM, VK10.VK_FORMAT_R16G16B16_SNORM,
                    VK10.VK_FORMAT_R16G16B16_UINT, VK10.VK_FORMAT_R16G16B16_SINT,
                    VK10.VK_FORMAT_R16G16B16_USCALED, VK10.VK_FORMAT_R16G16B16_SSCALED,
                    VK10.VK_FORMAT_R16G16B16_SFLOAT -> 6;
            case VK10.VK_FORMAT_R16G16B16A16_UNORM, VK10.VK_FORMAT_R16G16B16A16_SNORM,
                    VK10.VK_FORMAT_R16G16B16A16_UINT, VK10.VK_FORMAT_R16G16B16A16_SINT,
                    VK10.VK_FORMAT_R16G16B16A16_USCALED, VK10.VK_FORMAT_R16G16B16A16_SSCALED,
                    VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                    VK10.VK_FORMAT_R32G32_SFLOAT,
                    VK10.VK_FORMAT_R32G32_UINT, VK10.VK_FORMAT_R32G32_SINT,
                    VK10.VK_FORMAT_R64_SFLOAT -> 8;
            case VK10.VK_FORMAT_R32G32B32_SFLOAT,
                    VK10.VK_FORMAT_R32G32B32_UINT, VK10.VK_FORMAT_R32G32B32_SINT -> 12;
            case VK10.VK_FORMAT_R32G32B32A32_SFLOAT,
                    VK10.VK_FORMAT_R32G32B32A32_UINT, VK10.VK_FORMAT_R32G32B32A32_SINT,
                    VK10.VK_FORMAT_R64G64_SFLOAT -> 16;
            case VK10.VK_FORMAT_R64G64B64_SFLOAT -> 24;
            case VK10.VK_FORMAT_R64G64B64A64_SFLOAT -> 32;
            default -> 16;
        };
    }

    /**
     * Builds the assembler seat's layout line: the converted layout the span
     * hands the sink (in the sink walk's own cumulative offsets) followed by
     * the guest segment the assembler built from its resolution of the same
     * draw - one line carrying both sides of the (b) conversion, keyed by
     * both program numbers.
     */
    public static String layoutAsmLine(long glProgram, long sinkProgram, boolean canonical,
                                       int strideBytes, int[] locations, int[] formats, int[] offsets,
                                       String guestSegment) {
        StringBuilder text = new StringBuilder(384);
        text.append("[Facet] FACET_LIGHTCHAIN_LAYOUT_ASM prog=").append(glProgram)
                .append(" sinkProg=").append(sinkProgram)
                .append(" form=").append(canonical ? "canonical" : "repack")
                .append(" stride=").append(strideBytes)
                .append(" attribs=").append(locations.length);
        for (int i = 0; i < locations.length; i++) {
            text.append(" loc").append(locations[i]).append('=')
                    .append(formatName(formats[i])).append('(').append(formats[i]).append(')')
                    .append('/').append(formatClass(formats[i]))
                    .append("/norm=").append(formatNormalized(formats[i]) ? 1 : 0)
                    .append("/off=").append(offsets[i]);
        }
        text.append(" guest:").append(guestSegment);
        return text.toString();
    }

    // -- the assembler seat: the in_light value census (sub-candidate (a)) ----

    // The GL attribute type enums the census reads, by their GL values (the
    // assembler hands the guest's declared type through unchanged).
    private static final int GL_BYTE = 0x1400;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_SHORT = 0x1402;
    private static final int GL_UNSIGNED_SHORT = 0x1403;
    private static final int GL_INT = 0x1404;
    private static final int GL_UNSIGNED_INT = 0x1405;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_HALF_FLOAT = 0x140B;

    /** The name of a GL attribute type enum, or {@code GL_TYPE_<value>} outside the named set. */
    public static String glTypeName(int glType) {
        return switch (glType) {
            case GL_BYTE -> "GL_BYTE";
            case GL_UNSIGNED_BYTE -> "GL_UNSIGNED_BYTE";
            case GL_SHORT -> "GL_SHORT";
            case GL_UNSIGNED_SHORT -> "GL_UNSIGNED_SHORT";
            case GL_INT -> "GL_INT";
            case GL_UNSIGNED_INT -> "GL_UNSIGNED_INT";
            case GL_FLOAT -> "GL_FLOAT";
            case 0x140A -> "GL_DOUBLE";
            case GL_HALF_FLOAT -> "GL_HALF_FLOAT";
            default -> "GL_TYPE_" + glType;
        };
    }

    /** The byte size of one component of a GL attribute type the census reads; -1 when it reads none. */
    private static int glTypeSize(int glType) {
        return switch (glType) {
            case GL_BYTE, GL_UNSIGNED_BYTE -> 1;
            case GL_SHORT, GL_UNSIGNED_SHORT, GL_HALF_FLOAT -> 2;
            case GL_INT, GL_UNSIGNED_INT, GL_FLOAT -> 4;
            default -> -1;
        };
    }

    /**
     * The value census of one attribute column over the vertex pool a draw
     * consumes: how many vertices were read, how many are dark (every
     * component's effective value - the normalized value for a normalized
     * type, the value itself otherwise - is zero), the raw per-component
     * min/max, the normalized per-component min/max (null for a type that
     * does not normalize), and the first vertex's raw components.
     */
    public record LightCensus(int verts, int dark, double[] rawMin, double[] rawMax,
                              double[] nrmMin, double[] nrmMax, double[] first) {
    }

    /**
     * Reads the census from a shadow: vertex {@code v}'s component {@code c}
     * sits at {@code base + v * stride + c * typeSize}, in the shadow's own
     * byte order (the caller duplicates and order-corrects, the DRAW_UV
     * readout's discipline). Returns null when the type is one the census
     * does not read, the count is not positive, or any byte of the range
     * would fall outside the shadow - the caller reports the form instead of
     * a partial census.
     */
    public static LightCensus censusLight(ByteBuffer shadow, long base, int stride,
                                          int glType, int size, boolean normalized, int count) {
        int typeSize = glTypeSize(glType);
        if (typeSize < 0 || count <= 0 || size < 1) {
            return null;
        }
        int components = Math.min(size, 4);
        long end = base + (long) (count - 1) * stride + (long) components * typeSize;
        if (base < 0 || end > shadow.capacity()) {
            return null;
        }
        double[] rawMin = new double[components];
        double[] rawMax = new double[components];
        double[] nrmMin = normalized ? new double[components] : null;
        double[] nrmMax = normalized ? new double[components] : null;
        double[] first = new double[components];
        for (int c = 0; c < components; c++) {
            rawMin[c] = Double.POSITIVE_INFINITY;
            rawMax[c] = Double.NEGATIVE_INFINITY;
            if (normalized) {
                nrmMin[c] = Double.POSITIVE_INFINITY;
                nrmMax[c] = Double.NEGATIVE_INFINITY;
            }
        }
        int dark = 0;
        for (int v = 0; v < count; v++) {
            long at = base + (long) v * stride;
            boolean allZero = true;
            for (int c = 0; c < components; c++) {
                double raw = readComponent(shadow, at + (long) c * typeSize, glType);
                if (v == 0) {
                    first[c] = raw;
                }
                rawMin[c] = Math.min(rawMin[c], raw);
                rawMax[c] = Math.max(rawMax[c], raw);
                double effective = raw;
                if (normalized) {
                    effective = normalizeComponent(raw, glType);
                    nrmMin[c] = Math.min(nrmMin[c], effective);
                    nrmMax[c] = Math.max(nrmMax[c], effective);
                }
                if (effective != 0.0) {
                    allZero = false;
                }
            }
            if (allZero) {
                dark++;
            }
        }
        return new LightCensus(count, dark, rawMin, rawMax, nrmMin, nrmMax, first);
    }

    private static double readComponent(ByteBuffer shadow, long at, int glType) {
        int offset = (int) at;
        return switch (glType) {
            case GL_BYTE -> shadow.get(offset);
            case GL_UNSIGNED_BYTE -> shadow.get(offset) & 0xFFL;
            case GL_SHORT -> shadow.getShort(offset);
            case GL_UNSIGNED_SHORT -> shadow.getShort(offset) & 0xFFFFL;
            case GL_INT -> shadow.getInt(offset);
            case GL_UNSIGNED_INT -> shadow.getInt(offset) & 0xFFFFFFFFL;
            case GL_FLOAT -> shadow.getFloat(offset);
            case GL_HALF_FLOAT -> Float.float16ToFloat(shadow.getShort(offset));
            default -> 0.0;
        };
    }

    /** The GL normalization of one raw component: unsigned over its max, signed clamped to [-1, 1]. */
    private static double normalizeComponent(double raw, int glType) {
        return switch (glType) {
            case GL_UNSIGNED_BYTE -> raw / 255.0;
            case GL_UNSIGNED_SHORT -> raw / 65535.0;
            case GL_UNSIGNED_INT -> raw / 4294967295.0;
            case GL_BYTE -> Math.max(raw / 127.0, -1.0);
            case GL_SHORT -> Math.max(raw / 32767.0, -1.0);
            case GL_INT -> Math.max(raw / 2147483647.0, -1.0);
            default -> raw;
        };
    }

    /**
     * Builds the LIGHT line for a draw whose in_light column was censused:
     * the attribute's guest declaration, the source range read, and the
     * census itself.
     */
    public static String lightLine(long glProgram, long sinkProgram, int location, int buffer,
                                   int glType, int size, boolean normalized,
                                   long srcStart, int srcCount, LightCensus census) {
        StringBuilder text = new StringBuilder(320);
        text.append("[Facet] FACET_LIGHTCHAIN_LIGHT prog=").append(glProgram)
                .append(" sinkProg=").append(sinkProgram)
                .append(" name=in_light loc=").append(location)
                .append(" buf=").append(buffer)
                .append(" type=").append(glTypeName(glType)).append('(').append(glType).append(')')
                .append("/size=").append(size)
                .append("/norm=").append(normalized ? 1 : 0)
                .append(" src=[").append(srcStart).append(",+").append(srcCount).append(')')
                .append(" verts=").append(census.verts())
                .append(" dark=").append(census.dark());
        for (int c = 0; c < census.rawMin().length; c++) {
            text.append(" c").append(c).append("=[")
                    .append(d(census.rawMin()[c])).append(',').append(d(census.rawMax()[c])).append(']');
        }
        if (census.nrmMin() != null) {
            for (int c = 0; c < census.nrmMin().length; c++) {
                text.append(" n").append(c).append("=[")
                        .append(d(census.nrmMin()[c])).append(',').append(d(census.nrmMax()[c])).append(']');
            }
        }
        text.append(" first=(");
        for (int c = 0; c < census.first().length; c++) {
            if (c > 0) {
                text.append(',');
            }
            text.append(d(census.first()[c]));
        }
        text.append(')');
        return text.toString();
    }

    /**
     * Builds the LIGHT line for a draw whose in_light column could not be
     * censused, naming the form instead: {@code generic} (the draw feeds the
     * location a synthesized constant column), {@code noshadow} (the source
     * buffer has no CPU shadow to read), {@code outofrange} (the range would
     * leave the shadow) or {@code unsupported} (a type the census does not
     * read). The form is the finding - the line exists so the seat's silence
     * is never mistaken for the column's health.
     */
    public static String lightFormLine(long glProgram, long sinkProgram, int location, int buffer,
                                       int glType, int size, boolean normalized, String form) {
        return "[Facet] FACET_LIGHTCHAIN_LIGHT prog=" + glProgram
                + " sinkProg=" + sinkProgram
                + " name=in_light loc=" + location
                + " buf=" + buffer
                + " type=" + glTypeName(glType) + "(" + glType + ")"
                + "/size=" + size
                + "/norm=" + (normalized ? 1 : 0)
                + " src=" + form;
    }

    private static String d(double value) {
        return Double.toString(value);
    }

    /**
     * The texel footprint of one in_light column against one bound
     * extent (the lightmap readback's registry supplies the extent): the
     * effective (normalized for a normalized type, raw otherwise) range
     * of the first two components, the texel index range each component
     * names under the direct mapping {@code texel = floor(value *
     * extent)} clamped into the extent, the set of distinct texel pairs
     * as a bitmask (bit {@code ty * width + tx}), and the distinct-pair
     * count. The mask is null when the extent is too large to hold one
     * (over 1024 texels) and the count is then -1.
     */
    public record UvFootprint(int verts, double[] nrmMin, double[] nrmMax,
                              int[] texelMin, int[] texelMax, long[] mask, int distinct) {
    }

    /**
     * Reads the footprint census from a shadow, in the same walk and
     * byte discipline as {@link #censusLight}. Returns null when the
     * column has fewer than two components, the type is one the census
     * does not read, the count is not positive, the extent is not
     * positive, or any byte of the range would fall outside the shadow.
     */
    public static UvFootprint censusLightUv(ByteBuffer shadow, long base, int stride,
                                            int glType, int size, boolean normalized, int count,
                                            int extentW, int extentH) {
        int typeSize = glTypeSize(glType);
        if (typeSize < 0 || count <= 0 || size < 2 || extentW <= 0 || extentH <= 0) {
            return null;
        }
        long end = base + (long) (count - 1) * stride + 2L * typeSize;
        if (base < 0 || end > shadow.capacity()) {
            return null;
        }
        double[] nrmMin = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
        double[] nrmMax = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        int[] texelMin = {Integer.MAX_VALUE, Integer.MAX_VALUE};
        int[] texelMax = {Integer.MIN_VALUE, Integer.MIN_VALUE};
        long bits = (long) extentW * (long) extentH;
        long[] mask = bits <= 1024 ? new long[(int) ((bits + 63) / 64)] : null;
        for (int v = 0; v < count; v++) {
            long at = base + (long) v * stride;
            double[] uv = new double[2];
            for (int c = 0; c < 2; c++) {
                double raw = readComponent(shadow, at + (long) c * typeSize, glType);
                uv[c] = normalized ? normalizeComponent(raw, glType) : raw;
                nrmMin[c] = Math.min(nrmMin[c], uv[c]);
                nrmMax[c] = Math.max(nrmMax[c], uv[c]);
            }
            int tx = clampTexel(uv[0], extentW);
            int ty = clampTexel(uv[1], extentH);
            texelMin[0] = Math.min(texelMin[0], tx);
            texelMax[0] = Math.max(texelMax[0], tx);
            texelMin[1] = Math.min(texelMin[1], ty);
            texelMax[1] = Math.max(texelMax[1], ty);
            if (mask != null) {
                int bit = ty * extentW + tx;
                mask[bit >>> 6] |= 1L << (bit & 63);
            }
        }
        int distinct = -1;
        if (mask != null) {
            distinct = 0;
            for (long word : mask) {
                distinct += Long.bitCount(word);
            }
        }
        return new UvFootprint(count, nrmMin, nrmMax, texelMin, texelMax, mask, distinct);
    }

    private static int clampTexel(double value, int extent) {
        int texel = (int) Math.floor(value * extent);
        return texel < 0 ? 0 : Math.min(texel, extent - 1);
    }

    /**
     * Builds the UV line for a draw whose in_light column was footprinted:
     * the extent the footprint was taken against, the effective component
     * ranges, the texel ranges, and the distinct-texel mask - one hex
     * group per row, the row's value reading left to right as texel x
     * ascending (the most significant bit is x = 0), so a leg can overlay
     * the mask on the readback's grid rows directly.
     */
    public static String uvLine(long glProgram, long sinkProgram, int location,
                                int extentW, int extentH, UvFootprint footprint) {
        StringBuilder text = new StringBuilder(320);
        text.append("[Facet] FACET_LIGHTCHAIN_UV prog=").append(glProgram)
                .append(" sinkProg=").append(sinkProgram)
                .append(" loc=").append(location)
                .append(" extent=").append(extentW).append('x').append(extentH)
                .append(" verts=").append(footprint.verts())
                .append(" uv0=[").append(d(footprint.nrmMin()[0])).append(',')
                .append(d(footprint.nrmMax()[0])).append(']')
                .append(" uv1=[").append(d(footprint.nrmMin()[1])).append(',')
                .append(d(footprint.nrmMax()[1])).append(']')
                .append(" texelX=[").append(footprint.texelMin()[0]).append("..")
                .append(footprint.texelMax()[0]).append(']')
                .append(" texelY=[").append(footprint.texelMin()[1]).append("..")
                .append(footprint.texelMax()[1]).append(']')
                .append(" distinct=").append(footprint.distinct() < 0
                        ? "na" : Integer.toString(footprint.distinct()))
                .append(" maskRows=");
        if (footprint.mask() == null) {
            text.append("na");
        } else {
            int digits = Math.max(1, (extentW + 3) / 4);
            for (int y = 0; y < extentH; y++) {
                if (y > 0) {
                    text.append(',');
                }
                long rowValue = 0L;
                for (int x = 0; x < extentW; x++) {
                    int bit = y * extentW + x;
                    if ((footprint.mask()[bit >>> 6] & (1L << (bit & 63))) != 0L) {
                        rowValue |= 1L << (extentW - 1 - x);
                    }
                }
                String hex = Long.toHexString(rowValue);
                for (int pad = hex.length(); pad < digits; pad++) {
                    text.append('0');
                }
                text.append(hex);
            }
        }
        return text.toString();
    }

    /**
     * Builds the UV line for a draw whose footprint could not be taken,
     * naming the form: {@code noextent} (no sampler seat recorded a bound
     * extent for the program's lightmap unit, so there is no texel space
     * to name) - the form is the finding, as with the LIGHT forms.
     */
    public static String uvFormLine(long glProgram, long sinkProgram, int location, String form) {
        return "[Facet] FACET_LIGHTCHAIN_UV prog=" + glProgram
                + " sinkProg=" + sinkProgram
                + " loc=" + location
                + " form=" + form;
    }

    // -- test seams (the flags are process properties; tests drive the state directly) --

    static synchronized void resetForTest() {
        PRINTED.clear();
        lines = 0;
        suppressed = 0;
        capMarked = false;
    }

    static synchronized int linesForTest() {
        return lines;
    }

    static synchronized int suppressedForTest() {
        return suppressed;
    }

    static synchronized boolean capMarkedForTest() {
        return capMarked;
    }

    static void setMaxLinesForTest(int value) {
        maxLines = value;
    }

    static int maxLinesForTest() {
        return maxLines;
    }
}
