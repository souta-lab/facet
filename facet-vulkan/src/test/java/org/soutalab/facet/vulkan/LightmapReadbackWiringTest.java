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
 * The lightmap readback's source wiring, pinned the way the house pins
 * its instruments: the gate is one default-off property read on the
 * readback class itself, the sink touches the readback only behind
 * {@code ENABLED} guards at the two sampler seats the second
 * discrimination leg proved (submitDraw's resolved seat and the
 * executor push seat), the probe's Vulkan objects are destroyed at the
 * sink's DirectGl teardown, and the readback's shape is asynchronous by
 * construction - the deferred-submit and retired-cleanup calls are in
 * the source, the synchronous {@code facet$readLevel} form is not. The
 * assembler UV seat is pinned here too: it builds only behind both
 * gates and reads its extent from the readback's registry.
 */
class LightmapReadbackWiringTest {

    private static String readbackSource() {
        return read("src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java");
    }

    private static String sinkSource() {
        return read("src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java");
    }

    private static String assemblerSource() {
        return read("src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java");
    }

    private static String read(String relative) {
        for (Path base : new Path[]{Path.of(""), Path.of("facet-vulkan")}) {
            Path candidate = base.resolve(relative);
            if (Files.exists(candidate)) {
                try {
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

    @Test void gateAndKnobsArePropertyReadsOnTheReadbackClass() {
        String source = readbackSource();
        assertTrue(source.contains(
                        "public static final boolean ENABLED = DebugProps.bool(\"facet.debug.lightmapReadback\");"),
                "the single default-off switch lives on the readback class");
        assertTrue(source.contains("Long.getLong(\"facet.debug.lightmapReadbackProgram\", -1L)"),
                "the program filter is one property read, default unset");
        assertTrue(source.contains("Integer.getInteger(\"facet.debug.lightmapReadbackUnit\", 1)"),
                "the unit knob is one property read, default the lightmap unit");
        assertTrue(source.contains("Integer.getInteger(\"facet.debug.lightmapReadbackLimit\", DEFAULT_MAX_READS)"),
                "the read bound is one property read with the class default");
    }

    @Test void readbackIsAsynchronousByConstruction() {
        String source = readbackSource();
        assertTrue(source.contains("facet$submitDeferred(commandBuffer, 0L)"),
                "the copy rides the deferred-submit path, queued behind the guest's own submissions");
        assertTrue(source.contains("facet$flushBatchedSubmits()"),
                "the deferred copy is flushed into the current batch at the trigger");
        assertTrue(source.contains("facet$retireCleanup(\"lightmap readback harvest\""),
                "the harvest rides the retired-cleanup queue - completion is proven, never waited for");
        assertFalse(source.contains(".facet$readLevel("),
                "the synchronous submit-and-wait read is never called: no presentation stall");
        assertTrue(source.contains("facet$flushDeferredPatches()"),
                "pending patch batches flush before the copy, the readLevel discipline");
        assertTrue(source.contains("textureUploadRgba8((int) glId, 0, captureExtent)"),
                "the written side of the correspondence is the guest's filed upload, snapshotted at trigger time");
    }

    @Test void sinkSeatsSitBehindTheGate() {
        String sink = sinkSource();
        String draw = slice(sink, "public void submitDraw(", "private void emitHeldMainDraw(");
        assertTrue(draw.contains("if (LightmapReadback.ENABLED && samplers != null) {\n"
                        + "                    noteLightmapReadback(state.programHandle(), program, samplers);"),
                "the submitDraw seat hands the resolved mirrors over behind the gate, "
                        + "named by the sink handle");
        String ops = slice(sink, "public void setProgramSamplerTextures(", "public long createProgram(");
        assertTrue(ops.contains("if (LightmapReadback.ENABLED) {\n"
                        + "                VulkanDirectGlSink.this.noteLightmapReadbackPushed(programHandle, textures);"),
                "the executor push seat resolves the pushed ids behind the gate");
    }

    @Test void sinkTouchesTheReadbackOnlyAtThePinnedSeats() {
        String sink = sinkSource();
        assertEquals(10, occurrences(sink, "LightmapReadback."),
                "every readback touch in the sink: the probe field, its lazy getter (3), "
                        + "2 ENABLED seat guards, and 2 touches in each helper (unit knob + extent note) "
                        + "- nothing unguarded");
        String helpers = slice(sink, "// -- lightmap readback seats", "// -- texture ops");
        assertFalse(helpers.contains("vkCmd"), "the sink helpers record nothing; the probe owns the copy");
        assertTrue(helpers.contains("this.textures.existing((int) glId)"),
                "the push helper resolves ids against the sink's own registry");
        String teardown = slice(sink, "private void destroyShaderResourcesIdle()",
                "private long createShaderModule(");
        assertTrue(teardown.contains("this.lightmapReadbackProbe.destroy();"),
                "the probe's Vulkan objects die at the sink's DirectGl teardown");
    }

    @Test void assemblerUvSeatNeedsBothGates() {
        String assembler = assemblerSource();
        String seat = slice(assembler, "private String describeLightUv(", "private boolean isCanonical(");
        assertTrue(seat.contains("if (!LightmapReadback.ENABLED) {"),
                "the UV line builds only while the readback is armed");
        assertTrue(seat.contains("LightmapReadback.boundUnitExtent(program.sinkHandle, LightmapReadback.TARGET_UNIT)"),
                "the extent is the readback registry's, keyed by the sink handle");
        assertTrue(seat.contains("LightChainDump.uvFormLine(glProgram, program.sinkHandle, location, \"noextent\")"),
                "a program with no recorded extent gets the form line, not silence");
        String chain = slice(assembler, "private String[][] describeLightChain(",
                "private String[] describeLightValues(");
        assertTrue(chain.contains("lines.add(new String[]{\"U|\" + lightLines[1], lightLines[1]});"),
                "the UV line rides the same keyed emission as the LIGHT line");
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }
}
