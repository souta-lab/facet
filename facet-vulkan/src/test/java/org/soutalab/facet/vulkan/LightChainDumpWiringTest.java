package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The light-chain dump's source wiring, pinned the way the house pins its
 * instruments (see {@code BlockBatchTraceWiringTest}): the gate is one
 * default-off property read on the dump class itself, the sink touches the
 * dump only behind {@code ENABLED} guards at its seats (the submitDraw
 * layout and sampler seats, the program-set block seat, and the two
 * executor-push seats the assembler-submitted draws pass), and the
 * program-set builder - shared by draws and compute dispatches - carries the
 * handle its block seat needs. The gate-off cost claim (one boolean check
 * per seat on the hot paths) is exactly the count this test pins. The
 * assembler seats are pinned by {@code LightChainDumpAsmWiringTest}.
 */
class LightChainDumpWiringTest {

    private static String sinkSource() {
        return read("src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java");
    }

    private static String dumpSource() {
        return read("src/main/java/org/soutalab/facet/vulkan/LightChainDump.java");
    }

    private static String read(String relative) {
        for (Path base : new Path[]{Path.of(""), Path.of("facet-vulkan")}) {
            Path candidate = base.resolve(relative);
            if (Files.exists(candidate)) {
                try {
                    // Windows checkouts hand the test CRLF sources; the pins are
                    // written against LF, so normalize before matching.
                    return Files.readString(candidate).replace("\r\n", "\n");
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        }
        throw new IllegalStateException("source not found: " + relative);
    }

    private static String slice(String source, String from, String to) {
        int start = source.indexOf(from);
        assertTrue(start >= 0, "slice start missing: " + from);
        int end = source.indexOf(to, start);
        assertTrue(end >= 0, "slice end missing: " + to);
        return source.substring(start, end);
    }

    @Test void gateIsOnePropertyReadOnTheDumpClass() {
        String dump = dumpSource();
        assertTrue(dump.contains(
                "public static final boolean ENABLED = DebugProps.bool(\"facet.debug.lightChainDump\");"),
                "the single default-off switch lives on the dump class");
        assertTrue(dump.contains("TARGET_PROGRAM = Long.getLong(")
                        && dump.contains("\"facet.debug.lightChainDumpProgram\", -1L)"),
                "the optional program filter is one more property read, default unset");
        assertTrue(dump.contains(
                "\"facet.debug.lightChainDumpLimit\", DEFAULT_MAX_LINES"),
                "the line bound is a third property read with the class default");
    }

    @Test void submitDrawCarriesTheLayoutAndSamplerSeats() {
        String draw = slice(sinkSource(), "public void submitDraw(",
                "private void emitHeldMainDraw(");
        assertTrue(draw.contains("if (LightChainDump.ENABLED) {\n"
                        + "            dumpLightChainLayout(state.programHandle(), vertices, program);"),
                "the layout seat sits right after the pipeline check, behind the gate");
        assertTrue(draw.contains("if (LightChainDump.ENABLED && samplers != null) {"),
                "the sampler seat runs only for draws that resolved samplers");
        assertTrue(draw.contains("dumpLightChainSamplers(state.programHandle(), program, samplers);"),
                "the sampler seat names the resolved mirrors against the program table");
    }

    @Test void programSetBuildCarriesTheBlockSeat() {
        String build = slice(sinkSource(), "private ProgramSetDraw allocateProgramSet(",
                "The light-chain dump's layout seat");
        assertTrue(build.contains("long programHandle) {"),
                "the builder takes the program handle its block seat reports");
        assertTrue(build.contains("dumpLightChainBlock(programHandle, program, binding, guest,"),
                "the real resolution reports its guest buffer");
        assertTrue(build.contains("dumpLightChainBlock(programHandle, program, binding, null, 0L, 0L, 0L, true);"),
                "the dummy stand-in reports itself as the stand-in");
        assertEquals(2, occurrences(build, "if (LightChainDump.ENABLED) {"),
                "both resolution branches guard their seat with the gate");
    }

    @Test void executorPushSeatsCarryTheSamplerAndBlockReadouts() {
        String ops = slice(sinkSource(), "public void setProgramSamplerTextures(",
                "public long uploadUniformRange(");
        assertTrue(ops.contains("if (LightChainDump.ENABLED) {\n"
                        + "                VulkanDirectGlSink.this.dumpLightChainSamplersPushed(programHandle, rec, textures);"),
                "the sampler push resolves the pushed ids behind the gate");
        assertTrue(ops.contains("if (LightChainDump.ENABLED) {\n"
                        + "                VulkanDirectGlSink.this.dumpLightChainBlocksPushed(programHandle, rec, buffers);"),
                "the block push reads the resolved guest buffers behind the gate");
    }

    @Test void sinkTouchesTheDumpOnlyBehindTheGate() {
        String sink = sinkSource();
        assertEquals(22, occurrences(sink, "LightChainDump."),
                "every dump touch in the sink: 6 ENABLED seat guards, 5 helper accepts"
                        + " filters, 4 note calls, the head-size constant and 6 javadoc"
                        + " mentions - nothing unguarded");
        String helpers = slice(sink, "private void dumpLightChainLayout(",
                "private static BlockBufferDesc resolvedBlockBuffer(");
        assertTrue(helpers.contains("LightChainDump.noteLayout("), "the layout helper reports");
        assertTrue(helpers.contains("LightChainDump.noteSamplers("), "the sampler helper reports");
        assertTrue(helpers.contains("LightChainDump.noteBlock("), "the block helper reports");
        assertTrue(helpers.contains("LightChainDump.noteSamplersResolved("),
                "the sampler push helper reports the resolution it was handed");
        assertTrue(helpers.contains("attribByteSize(layout[i].vkFormat())"),
                "the layout helper walks the same cumulative offsets createPipeline assigns");
        assertFalse(helpers.contains("vkCmd"), "observation only: the helpers record nothing");
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }
}
