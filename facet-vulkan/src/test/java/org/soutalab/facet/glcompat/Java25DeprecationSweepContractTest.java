package org.soutalab.facet.glcompat;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Contract for the preS7 Java 25 deprecation sweep (the removal/deprecation
 * remainder after the Unsafe-to-FFM slice):
 * <ol>
 *   <li>{@code memASCII(long, int)} keeps the legacy hibyte String constructor's
 *       byte-exact decode (byte b becomes the char U+00b) after the replacement
 *       with an ISO-8859-1 decode, in the bytebuf MemoryUtilities copy. The
 *       lwjgl2 copy's whole text-codec surface (memASCII included) was removed
 *       by the cleanroom replacement (PR #463), which turned that copy into a
 *       thin LWJGL MemoryUtil bridge, so no lwjgl2 decode is left to pin.</li>
 *   <li>The removed deprecated forms stay removed: the hibyte constructor and
 *       its suppressions, the dead {@code memGlobalRefToObject} native
 *       declarations, {@code ThreadDeath} handling, {@code Thread.getId()},
 *       the zero-use self-{@code @Deprecated} members, the folded
 *       {@code ModelPrimitiveView} base, and TerrainDrawStage's legacy sink
 *       form.</li>
 * </ol>
 * <p>
 * Structural seat (per AGENTS.md): item 2 is a banned-identifier / removed-form
 * pin - the code shape itself is the contract, since a removed form has no
 * behavior left to execute. Item 1 is executed directly below, exhaustively
 * over the byte range.
 */
final class Java25DeprecationSweepContractTest {

    private static final byte[] SAMPLE = {'A', (byte) 0x80, (byte) 0xC3, (byte) 0xFF};
    private static final String SAMPLE_DECODED = "A\u0080\u00C3\u00FF";

    @Test
    void memAsciiKeepsLegacyByteExactDecodeInBytebufMemoryUtilities() {
        ByteBuffer buffer =
                org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAlloc(SAMPLE.length);
        try {
            buffer.put(SAMPLE).flip();
            long address =
                    org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAddress(buffer);
            assertEquals(SAMPLE_DECODED,
                    org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                            .memASCII(address, SAMPLE.length));
        } finally {
            org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memFree(buffer);
        }
    }

    @Test
    void memAsciiDecodesEveryByteValueToItsLatin1Char() {
        ByteBuffer buffer =
                org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAlloc(256);
        try {
            for (int i = 0; i < 256; i++) {
                buffer.put((byte) i);
            }
            buffer.flip();
            long address =
                    org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAddress(buffer);
            String decoded = org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                    .memASCII(address, 256);
            assertEquals(256, decoded.length());
            for (int i = 0; i < 256; i++) {
                assertEquals((char) i, decoded.charAt(i),
                        "byte " + i + " must decode to U+" + Integer.toHexString(i));
            }
            // A subrange decode reads exactly the addressed window, nothing around it.
            assertEquals("\u00C3\u00FF", org.soutalab.facet.glcompat.gtnh.bytebuf
                    .MemoryUtilities.memASCII(address + 0xC3, 1) + org.soutalab.facet.glcompat
                    .gtnh.bytebuf.MemoryUtilities.memASCII(address + 0xFF, 1));
            assertEquals("", org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                    .memASCII(address, 0), "a zero-length decode is the empty string");
        } finally {
            org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memFree(buffer);
        }
    }

    @Test
    void memAsciiSafeFormsRefuseNullAndRoundTrip() {
        assertEquals(null, org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                .memASCIISafe(0L), "the null address decodes to null, not a crash");
        assertEquals(null, org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                .memASCIISafe(0L, 4));
        assertEquals(null, org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                .memASCIISafe((ByteBuffer) null));
        assertEquals(null, org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                .memASCIISafe((CharSequence) null));
        ByteBuffer encoded = org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities
                .memASCIISafe(SAMPLE_DECODED, false);
        try {
            assertEquals(SAMPLE.length, encoded.remaining());
            for (byte expected : SAMPLE) {
                assertEquals(expected, encoded.get(),
                        "encoding keeps the low byte of each char, the decode's inverse");
            }
            encoded.flip();
            assertEquals(SAMPLE_DECODED, org.soutalab.facet.glcompat.gtnh.bytebuf
                    .MemoryUtilities.memASCIISafe(encoded),
                    "encode then decode is the identity on the sample");
        } finally {
            org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memFree(encoded);
        }
    }

    @Test
    void removedDeprecatedFormsStayRemoved() throws IOException {
        Path root = Path.of("..").toAbsolutePath().normalize();

        String bytebuf = read(root,
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/gtnh/bytebuf/MemoryUtilities.java");
        String lwjgl2 = read(root,
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/gtnh/lwjgl2/memory/MemoryUtilities.java");
        for (String text : new String[]{bytebuf, lwjgl2}) {
            assertFalse(text.contains("new String(ascii, 0, 0"),
                    "the deprecated hibyte String constructor must not return");
            assertFalse(text.contains("memGlobalRefToObject"),
                    "the dead native declaration must not return");
            assertFalse(text.contains("@SuppressWarnings(\"deprecation\")"),
                    "the sweep removed the tree's only deprecation suppressions with the constructor");
        }

        assertFalse(Files.exists(root.resolve(
                        "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/gtnh/client/renderer"
                                + "/cel/model/primitive/ModelPrimitiveView.java")),
                "ModelPrimitiveView stays folded into ModelQuadView");

        String stage = read(root,
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java");
        assertFalse(stage.contains("LegacyDrawSink"), "the legacy sink form stays removed");
        assertFalse(stage.contains("record DrawCommand"),
                "TerrainDrawStage.DrawCommand stays removed (the core DrawCommand is a different type)");

        String command = read(root, "forge122/src/main/java/org/soutalab/facet/forge/FacetCommand.java");
        assertFalse(command.contains("ThreadDeath"),
                "ThreadDeath is subsumed by the VirtualMachineError branch and stays removed");

        String recorder = read(root,
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertFalse(recorder.contains("currentThread().getId()"), "Thread.getId() stays replaced");
        String trace = read(root, "forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java");
        assertFalse(trace.contains("currentThread().getId()"), "Thread.getId() stays replaced");

        String vertexBuffer = read(root,
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/gtnh/client/renderer/vbo/VertexBuffer.java");
        assertFalse(vertexBuffer.contains("void close()"), "the zero-use deprecated close() stays removed");
        assertFalse(vertexBuffer.contains("AutoCloseable"),
                "close() was the AutoCloseable implementation; the interface stays removed with it");
        String defaultFormat = read(root,
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/gtnh/client/renderer/vertex/DefaultVertexFormat.java");
        assertFalse(defaultFormat.contains("POSITION_COLOR_TEXTURE ="),
                "the zero-use deprecated alias stays removed");
        String vertexFormat = read(root,
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/gtnh/client/renderer/vertex/VertexFormat.java");
        assertFalse(vertexFormat.contains("canWriteQuads"), "the zero-use deprecated method stays removed");
    }

    private static String read(Path root, String relative) throws IOException {
        return Files.readString(root.resolve(relative));
    }
}
