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
