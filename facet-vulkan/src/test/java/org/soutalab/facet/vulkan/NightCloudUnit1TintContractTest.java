package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for unit-1 1x1 tint modulation on unlit {@code POSITION_TEX_COLOR} draws
 * (Forge {@code CloudRenderer.COLOR_TEX} night cloud tint, q-facet-v040-0715).
 * <p>
 * Issue #451 conversion: the decode, push-key and compiled-module halves execute; the
 * tint expression inside the shipped vertex shaders remains a documented structural pin
 * (AGENTS.md: the shipped shader's shape is the contract - no device-less test can run
 * the vertex stage to observe the multiply).
 */
class NightCloudUnit1TintContractTest {

    @Test
    void opaqueWhiteDecodesToNullNoOp() {
        assertNull(Lane2ImmediateRecorder.facet$decodeUnit1Argb(0xFFFFFFFF));
    }

    @Test
    void nightCloudArgbDecodesToNormalizedRgba() {
        // Night cloud colour ~ (25/255, 25/255, 40/255, 1.0) matching Forge CloudRenderer.render packing
        int argb = 0xFF000000 | (25 << 16) | (25 << 8) | 40;
        float[] rgba = Lane2ImmediateRecorder.facet$decodeUnit1Argb(argb);
        assertNotNull(rgba);
        assertEquals(4, rgba.length);
        assertEquals(25.0f / 255.0f, rgba[0], 1e-6f);
        assertEquals(25.0f / 255.0f, rgba[1], 1e-6f);
        assertEquals(40.0f / 255.0f, rgba[2], 1e-6f);
        assertEquals(1.0f, rgba[3], 1e-6f);
    }

    @Test
    void unlitPositionTexColorShadersApplyZeroSafeUnit1Tint() throws IOException {
        for (String name : new String[] {
                "immediate_tex_color_records.vert",
                "immediate_tex_color_array.vert",
                "immediate_tex_color_array_fallback.vert"
        }) {
            String src = Files.readString(findShader(name));
            assertTrue(src.contains("record.u_RecordPad3.x > 0.5 ? a_Color * record.u_RecordPad2 : a_Color"),
                    name + " must multiply a_Color by u_RecordPad2 only when u_RecordPad3.x > 0.5 (zero-safe)");
        }
    }

    @Test
    void unlitPositionTexColorModulesCompileAndLoad() {
        for (String name : new String[] {
                SpirvShaders.IMMEDIATE_TEX_COLOR_RECORDS_VERTEX,
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_VERTEX
        }) {
            java.nio.ByteBuffer code = SpirvShaders.load(name).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            assertTrue(code.remaining() >= 4, name + " compiled to nothing");
            assertEquals(0x07230203, code.getInt(0), name + " is not a SPIR-V module");
        }
    }

    @Test
    void pushBlockKeyDistinguishesUnit1Tint() {
        long baseHash = Lane2ImmediateRecorder.facet$mixPushFloats(0xcbf29ce484222325L, null);
        long tintedHash = Lane2ImmediateRecorder.facet$mixPushFloats(
                0xcbf29ce484222325L, new float[] { 0.1f, 0.1f, 0.16f, 1.0f });
        assertNotEquals(baseHash, tintedHash,
                "push-block cache key must distinguish untinted vs unit-1 tinted groups");
    }

    private static Path findShader(String name) throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 6 && dir != null; i++) {
            Path candidate = dir.resolve("facet-vulkan/src/main/shaders").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            Path direct = dir.resolve("src/main/shaders").resolve(name);
            if (Files.isRegularFile(direct)) {
                return direct;
            }
            dir = dir.getParent();
        }
        throw new IOException("shader not found: " + name);
    }
}
