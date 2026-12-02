package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.glcompat.GLSMTextures;
import org.soutalab.facet.glcompat.GLStateManager;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contracts for R-83 closure:
 * <ol>
 *   <li>{@code glCompressedTexImage2D} records the BC level's exact byte size and
 *       {@code glGetCompressedTexImage} writes only that recorded span (never overrunning
 *       past the image).</li>
 *   <li>Unimplemented {@code SEM_NOOP} arrivals (A 22 disposition) are counted by name
 *       via {@link DirectGlCaptureEntry#unimplementedNoopArrivals(String)}.</li>
 * </ol>
 */
final class R83CompressedSpanAndCountedRefusalContractTest {

    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_COMPRESSED_RGBA_S3TC_DXT1_EXT = 0x83F1; // 8 bytes per 4x4 block

    @Test
    void compressedTexImageRecordsLevelSizeAndGetCompressedTexImageWritesExactSpan() throws Exception {
        int tex = GLSMTextures.glGenTextures();
        GLSMTextures.glBindTexture(GL_TEXTURE_2D, tex);
        // 4x4 DXT1 = 1 block = 8 bytes
        ByteBuffer src = MemoryUtil.memAlloc(8);
        ByteBuffer dst = MemoryUtil.memAlloc(16);
        try {
            for (int i = 0; i < 8; i++) {
                src.put(i, (byte) 0x77);
            }
            for (int i = 0; i < 16; i++) {
                dst.put(i, (byte) 0x5A);
            }
            GLStateManager.glCompressedTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_S3TC_DXT1_EXT,
                    4, 4, 0, src);

            var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            DirectGlCaptureEntry entry = ctor.newInstance();
            Method dispatch = DirectGlCaptureEntry.class.getDeclaredMethod("dispatchArgs", GlFn.class, long[].class);
            dispatch.setAccessible(true);
            Map<String, Integer> ids = DirectGlCaptureEntry.ids();

            long[] slots = new long[16];
            slots[0] = GL_TEXTURE_2D;
            slots[1] = 0;
            slots[2] = MemoryUtil.memAddress(dst);
            dispatch.invoke(entry, DirectGlCaptureEntry.row(ids.get("glGetCompressedTexImage")), slots);

            // First 8 bytes (recorded BC1 4x4 level span) are written (zero-filled by store);
            // bytes 8..15 past the recorded span must stay untouched (0x5A).
            for (int i = 0; i < 8; i++) {
                assertEquals((byte) 0, dst.get(i), "byte " + i + " inside recorded BC span should be written");
            }
            for (int i = 8; i < 16; i++) {
                assertEquals((byte) 0x5A, dst.get(i), "byte " + i + " past recorded BC span must remain untouched");
            }
        } finally {
            GLSMTextures.glDeleteTextures(tex);
            MemoryUtil.memFree(src);
            MemoryUtil.memFree(dst);
        }
    }

    @Test
    void unimplementedSemNoopArrivalIsCountedByName() throws Exception {
        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        DirectGlCaptureEntry entry = ctor.newInstance();
        Method dispatch = DirectGlCaptureEntry.class.getDeclaredMethod("dispatchArgs", GlFn.class, long[].class);
        dispatch.setAccessible(true);
        Map<String, Integer> ids = DirectGlCaptureEntry.ids();

        String name = "glBeginQueryIndexed";
        long before = DirectGlCaptureEntry.unimplementedNoopArrivals(name);
        long[] slots = new long[16];
        dispatch.invoke(entry, DirectGlCaptureEntry.row(ids.get(name)), slots);
        assertEquals(before + 1L, DirectGlCaptureEntry.unimplementedNoopArrivals(name),
                "unimplemented SEM_NOOP call must increment counted refusal counter");
    }
}
