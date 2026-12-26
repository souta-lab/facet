package org.soutalab.facet.vulkan;

/**
 * The compute-shader capability limits GL queries answer, supplied from the Vulkan device's
 * own {@code VkPhysicalDeviceLimits}.
 * <p>
 * The seat this closes: fp2's {@code OpenGL.<clinit>} reads
 * {@code glGetInteger(GL_MAX_COMPUTE_WORK_GROUP_SIZE, i)} for i in 0..2 and validates each
 * component positive. The capture router tracked no compute pname at all, and the indexed
 * native writer passed the router's untracked sentinel ({@link Integer#MIN_VALUE}) straight
 * into the caller's buffer, so fp2 died in preInit with
 * {@code x must be positive (given: -2147483648)} (leg record
 * FP2-SOFTCACHE-LEG-VERDICTS-2026-11-30). The values answered here are the device's real
 * limits, published once at device creation; nothing is invented per query.
 * <p>
 * When no device has published yet (a query racing device creation or arriving after
 * teardown), the four work-group answers fall back to the Vulkan 1.0 core required minimum
 * limits - the floor every conformant device meets or exceeds, so the fallback can keep a
 * probing caller functional but can never promise more than any real device delivers. The
 * per-stage descriptor answers have no such cross-API floor story the converter can honestly
 * repeat, so unpublished they stay untracked. Pnames with no Vulkan counterpart at all
 * (GL_MAX_COMPUTE_UNIFORM_COMPONENTS, the atomic-counter pair,
 * GL_MAX_COMBINED_COMPUTE_UNIFORM_COMPONENTS) are deliberately not answered here: the
 * converter exposes no atomic-counter resource, and a uniform-component total is not a
 * quantity Vulkan limits express.
 */
public final class GlComputeLimits {

    private static final int GL_MAX_COMPUTE_WORK_GROUP_COUNT = 0x91BE;
    private static final int GL_MAX_COMPUTE_WORK_GROUP_SIZE = 0x91BF;
    private static final int GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS = 0x90EB;
    private static final int GL_MAX_COMPUTE_SHARED_MEMORY_SIZE = 0x8262;
    private static final int GL_MAX_COMPUTE_UNIFORM_BLOCKS = 0x91BB;
    private static final int GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS = 0x91BC;
    private static final int GL_MAX_COMPUTE_IMAGE_UNIFORMS = 0x91BD;
    private static final int GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS = 0x90DB;

    // Vulkan 1.0 core required minimum limits: every conformant device reports at least these.
    private static final int[] FALLBACK_WORK_GROUP_COUNT = {65535, 65535, 65535};
    private static final int[] FALLBACK_WORK_GROUP_SIZE = {128, 128, 128};
    private static final int FALLBACK_WORK_GROUP_INVOCATIONS = 128;
    private static final int FALLBACK_SHARED_MEMORY_SIZE = 16384;

    private record Snapshot(int[] workGroupCount, int[] workGroupSize, int workGroupInvocations,
                            int sharedMemorySize, int uniformBlocks, int textureImageUnits,
                            int imageUniforms, int shaderStorageBlocks) {
    }

    private static volatile Snapshot snapshot;

    private GlComputeLimits() {
    }

    /**
     * Publishes the created device's compute limits. Called once from device creation with
     * values read out of that device's {@code VkPhysicalDeviceLimits}; the arguments are the
     * maxComputeWorkGroupCount / maxComputeWorkGroupSize triples, the invocation and
     * shared-memory limits, and the per-stage descriptor limits the compute stage maps to
     * (uniform buffers, sampled images, storage images, storage buffers).
     */
    public static void publish(int[] workGroupCount, int[] workGroupSize, int workGroupInvocations,
                               int sharedMemorySize, int uniformBlocks, int textureImageUnits,
                               int imageUniforms, int shaderStorageBlocks) {
        requireTriple("workGroupCount", workGroupCount);
        requireTriple("workGroupSize", workGroupSize);
        snapshot = new Snapshot(
                new int[]{clampUint(workGroupCount[0]), clampUint(workGroupCount[1]), clampUint(workGroupCount[2])},
                new int[]{clampUint(workGroupSize[0]), clampUint(workGroupSize[1]), clampUint(workGroupSize[2])},
                clampUint(workGroupInvocations), clampUint(sharedMemorySize), clampUint(uniformBlocks),
                clampUint(textureImageUnits), clampUint(imageUniforms), clampUint(shaderStorageBlocks));
    }

    /** Drops the published snapshot (device teardown symmetry, and tests). */
    static void unpublish() {
        snapshot = null;
    }

    /**
     * {@return the answer for a compute-limit pname} - the published device value, or the
     * Vulkan floor for the work-group family when unpublished - or {@link Integer#MIN_VALUE}
     * when the pname is outside the family this class answers (the query routers' standing
     * "untracked" signal, which a writer must settle before it reaches a caller).
     */
    public static int answer(int pname, int index) {
        Snapshot current = snapshot;
        switch (pname) {
            case GL_MAX_COMPUTE_WORK_GROUP_COUNT:
                if (index < 0 || index > 2) {
                    return Integer.MIN_VALUE;
                }
                return current != null ? current.workGroupCount()[index] : FALLBACK_WORK_GROUP_COUNT[index];
            case GL_MAX_COMPUTE_WORK_GROUP_SIZE:
                if (index < 0 || index > 2) {
                    return Integer.MIN_VALUE;
                }
                return current != null ? current.workGroupSize()[index] : FALLBACK_WORK_GROUP_SIZE[index];
            case GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS:
                return current != null ? current.workGroupInvocations() : FALLBACK_WORK_GROUP_INVOCATIONS;
            case GL_MAX_COMPUTE_SHARED_MEMORY_SIZE:
                return current != null ? current.sharedMemorySize() : FALLBACK_SHARED_MEMORY_SIZE;
            case GL_MAX_COMPUTE_UNIFORM_BLOCKS:
                return current != null ? current.uniformBlocks() : Integer.MIN_VALUE;
            case GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS:
                return current != null ? current.textureImageUnits() : Integer.MIN_VALUE;
            case GL_MAX_COMPUTE_IMAGE_UNIFORMS:
                return current != null ? current.imageUniforms() : Integer.MIN_VALUE;
            case GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS:
                return current != null ? current.shaderStorageBlocks() : Integer.MIN_VALUE;
            default:
                return Integer.MIN_VALUE;
        }
    }

    /** The work-group arguments are the device's x/y/z triples; anything else is refused by name before the published snapshot is touched. */
    private static void requireTriple(String name, int[] values) {
        if (values == null || values.length != 3) {
            throw new IllegalArgumentException("GlComputeLimits " + name + " must be an x/y/z triple, got "
                    + (values == null ? "null" : values.length + " values"));
        }
    }

    /** Vulkan limits are uint32; LWJGL hands them over as int bit patterns, so a value above 2^31-1 reads negative. */
    private static int clampUint(int value) {
        return value < 0 ? Integer.MAX_VALUE : value;
    }
}
