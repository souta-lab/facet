package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.model.ShaderStorageInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The SSBO arena contract (Complementary audit EXE-01): three seats that each
 * silently mis-served a pack's declared storage buffers.
 *
 * <ul>
 *   <li>the relative size formula dropped the declared size factor, so a
 *       relative {@code bufferObject} was allocated at the scaled extent alone -
 *       a fraction of what the pack declared;</li>
 *   <li>the executor allocated the arena only on its first frame, so a window
 *       resize left every relative buffer at its first-frame size while the
 *       attachments and custom images around it resized every frame;</li>
 *   <li>storage-buffer descriptor writes resolved the arena by the order
 *       bindings appeared in each program, not by the binding number the shader
 *       declared - two programs declaring the same buffers in different orders
 *       read and wrote different slots.</li>
 * </ul>
 *
 * The size formula is a pure function and is pinned behaviourally; the other
 * two seats are device-bound, so their shapes are pinned in source form, in
 * the manner of {@link PackSeatInstrumentContractTest}.
 *
 * <p>A fourth seat is pinned below on the arena landing audit's referral: the
 * executor's dummy storage buffer - the fallback every undeclared binding
 * reads - was constructed without the zero-fill the arena seats perform, so
 * its contents were whatever vkAllocateMemory happened to return.
 */
class PackSsboArenaContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String ARENA = ROOT + "pack/PackSsboArena.java";
    private static final String EXECUTOR = ROOT + "pack/PackFrameExecutor.java";

    // ------------------------------------------------------------ size formula

    @Test
    @DisplayName("relative size: the declared size multiplies the scaled view extent")
    void relativeSizeMultipliesDeclaredSize() {
        // 4 elements of (1920 * 0.5) by (1080 * 0.5): the pre-fix formula
        // returned the bare 960 * 540 extent, a quarter of the declared size.
        ShaderStorageInfo info = new ShaderStorageInfo(4, true, 0.5f, 0.5f);
        assertEquals(4L * 960L * 540L, PackSsboArena.sizeBytes(info, 1920, 1080));
    }

    @Test
    @DisplayName("relative size: unit scales give size * width * height")
    void relativeSizeUnitScales() {
        ShaderStorageInfo info = new ShaderStorageInfo(8, true, 1.0f, 1.0f);
        assertEquals(8L * 64L * 64L, PackSsboArena.sizeBytes(info, 64, 64));
    }

    @Test
    @DisplayName("relative size: a scaled extent never drops below one element per axis")
    void relativeSizeFloorsScaledExtent() {
        ShaderStorageInfo info = new ShaderStorageInfo(32, true, 0.001f, 0.001f);
        assertEquals(32L, PackSsboArena.sizeBytes(info, 100, 100));
    }

    @Test
    @DisplayName("absolute size: the declared size passes through, scales ignored")
    void absoluteSizePassesThrough() {
        ShaderStorageInfo info = new ShaderStorageInfo(4096, false, 0.5f, 0.25f);
        assertEquals(4096L, PackSsboArena.sizeBytes(info, 1920, 1080));
    }

    @Test
    @DisplayName("every buffer is at least 16 bytes")
    void sizeFloorIsSixteenBytes() {
        assertEquals(16L, PackSsboArena.sizeBytes(
                new ShaderStorageInfo(1, false, 1.0f, 1.0f), 1920, 1080));
    }


    @Test
    @DisplayName("relative size: asymmetric scales apply per axis and truncate, never round up")
    void relativeSizeAsymmetricScalesTruncate() {
        // (101 * 0.5) truncates to 50, (53 * 0.25) truncates to 13.
        ShaderStorageInfo info = new ShaderStorageInfo(2, true, 0.5f, 0.25f);
        assertEquals(2L * 50L * 13L, PackSsboArena.sizeBytes(info, 101, 53));
        // A zero-sized view still floors each axis at one element.
        assertEquals(32L, PackSsboArena.sizeBytes(
                new ShaderStorageInfo(32, true, 1.0f, 1.0f), 0, 0));
    }

    @Test
    @DisplayName("arena lifecycle: an empty arena records its extent, bumps its version, and close forgets")
    void emptyArenaLifecycle() {
        PackSsboArena arena = new PackSsboArena(null, null);
        assertFalse(arena.allocatedFor(1920, 1080), "nothing is allocated before the first frame");
        assertEquals(0L, arena.bufferHandle(0), "an undeclared slot has no handle");
        assertEquals(0L, arena.bufferHandle(-1));
        assertTrue(arena.drainPendingZeroFills().isEmpty(), "no buffers, no zero-fill debt");
        long version = arena.arenaVersion();

        arena.allocate(1920, 1080);
        assertTrue(arena.allocatedFor(1920, 1080));
        assertFalse(arena.allocatedFor(1280, 720), "a resize extent is not the allocated extent");
        assertFalse(arena.allocatedFor(1920, 720), "both axes must match");
        assertTrue(arena.arenaVersion() > version,
                "reallocation bumps the version so stale resolution stamps cannot match");
        assertTrue(arena.drainPendingZeroFills().isEmpty());

        arena.close();
        assertFalse(arena.allocatedFor(1920, 1080), "close forgets the extent");
        arena.allocate(1280, 720);
        assertTrue(arena.allocatedFor(1280, 720), "the arena reallocates after close");
        arena.close();
    }

    // ------------------------------------------------------------ resize seat

    @Test
    @DisplayName("executor: the arena is re-allocated whenever the extent moves, not only once")
    void executorReallocatesArenaOnResize() throws IOException {
        String body = methodBody(read(EXECUTOR), "public boolean executeFrame(");
        assertTrue(body.contains("!ssboArena.allocatedFor(swapchain.width(), swapchain.height())"),
                "the allocate call is guarded by the arena's allocated extent");
        assertTrue(body.contains("ssboArena.allocate(swapchain.width(), swapchain.height())"),
                "the arena is allocated at the frame's own extent");
    }

    @Test
    @DisplayName("arena: allocate records its extent and close forgets it")
    void arenaTracksAllocatedExtent() throws IOException {
        String arena = read(ARENA);
        String allocate = methodBody(arena, "void allocate(int viewWidth, int viewHeight)");
        assertTrue(allocate.contains("allocatedWidth = viewWidth"),
                "allocate records the extent it sized for");
        assertTrue(allocate.contains("allocatedHeight = viewHeight"),
                "allocate records the extent it sized for");
        String close = methodBody(arena, "public void close()");
        assertTrue(close.contains("allocatedWidth = -1"),
                "close forgets the extent, so a later frame re-allocates");
    }

    // ------------------------------------------------------------ binding seat

    @Test
    @DisplayName("executor: storage writes resolve the arena by the declared binding number")
    void storageWritesResolveByDeclaredBinding() throws IOException {
        String body = methodBody(read(EXECUTOR), "private List<PackDescriptorManager.Write> resolveWrites(");
        assertTrue(body.contains("ssboArena.bufferHandle(binding.binding())"),
                "the arena index is the binding number the shader declared");
    }

    @Test
    @DisplayName("executor: appearance-order resolution is gone")
    void appearanceOrderResolutionIsGone() throws IOException {
        String executor = read(EXECUTOR);
        assertFalse(executor.contains("ssboOrder"),
                "no per-program appearance counter remains in the executor");
        assertFalse(executor.contains("declaredIndices"),
                "the executor no longer asks the arena for an ordered index list");
        assertFalse(read(ARENA).contains("declaredIndices"),
                "the arena no longer offers an ordered index list to resolve by");
    }

    // ------------------------------------------------------------ dummy seat

    @Test
    @DisplayName("executor: the dummy storage buffer is zero-filled at construction, before any bind")
    void dummyStorageBufferIsZeroFilledAtConstruction() throws IOException {
        String body = methodBody(read(EXECUTOR), "private long dummyStorageBuffer()");
        int construction = body.indexOf("new PackGpuBuffer(");
        assertTrue(construction >= 0, "the dummy is a PackGpuBuffer");
        assertTrue(body.contains("256L, PackGpuBuffer.USAGE_STORAGE"),
                "the dummy stays a 256-byte storage buffer");
        int fill = body.indexOf("dummyStorageBuffer.mapped().fill((byte) 0)");
        assertTrue(fill > construction,
                "the mapped segment (the whole 256 bytes) is zero-filled right after construction");
        int handle = body.indexOf("return dummyStorageBuffer.bufferHandle()");
        assertTrue(handle > fill,
                "the fill precedes the handle return, so no pass can bind undefined bytes");
    }

    // ------------------------------------------------------------ source helpers

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** The body of one method: from its signature to the method-closing brace line after it. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "the method exists: " + signature);
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, "the method body closes: " + signature);
        return source.substring(start, end);
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        Path fromNested = Paths.get("../..").resolve(repoRelative);
        if (Files.exists(fromNested)) {
            return fromNested;
        }
        return direct;
    }
}
