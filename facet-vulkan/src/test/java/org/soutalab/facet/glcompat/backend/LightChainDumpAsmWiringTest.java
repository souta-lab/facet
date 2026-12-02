package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The light-chain dump's assembler seats, pinned at the source: the first
 * discrimination leg's failure was that the instrument's sink seats never
 * sat on the path the fp2 terrain family's draws travel, and that only
 * became visible at leg time. These pins hold the extension to the seat
 * that provably observes the family - the assembler's DRAW_UV seat, where
 * the span a draw is submitted with is built - and to the submit that
 * consumes the lines, so a draw traveling the family path emits its lines
 * by construction, not by a leg's luck.
 */
class LightChainDumpAsmWiringTest {

    private static String assemblerSource() {
        return read("src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java");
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

    @Test void linesAreBuiltAtTheDrawUvSeatFromTheSameSpan() {
        String seat = slice(assemblerSource(), "if (GlProbeDrawUvLog.enabled()) {",
                "IndexSpan indexSpan = null;");
        assertTrue(seat.contains("this.pendingDrawUvLine = describeDrawUv(attribs, rangeStart, rangeCount);"),
                "the DRAW_UV line is the seat's reference readout");
        assertTrue(seat.contains("if (LightChainDump.ENABLED) {"),
                "the light-chain lines build behind the same default-off gate");
        assertTrue(seat.contains("this.pendingLightChainLines = describeLightChain(program, attribs, layout, span,"),
                "the lines build from the draw's own program, resolution, layout and span:"
                        + " a draw the DRAW_UV seat observes is a draw these lines describe");
    }

    @Test void linesAreResetPerDrawAndEmittedOnlyAtSubmit() {
        String source = assemblerSource();
        assertTrue(source.contains("this.pendingDrawUvLine = null;\n        this.pendingLightChainLines = null;"),
                "the assemble head clears the pending lines beside the DRAW_UV line's reset");
        String submit = slice(source, "this.shell.sink().submitDraw(state, span, indexSpan, command);",
                "private void submitRestartSegments(");
        assertTrue(submit.contains("if (this.pendingLightChainLines != null) {"),
                "submit consumes the pending lines after the draw is submitted");
        assertTrue(submit.contains("LightChainDump.emitKeyed(pair[0], pair[1]);"),
                "the built lines pass through the dump's change-only emission");
    }

    @Test void lightCensusFindsTheAttributeByItsDeclaredName() {
        String source = assemblerSource();
        assertTrue(source.contains("\"in_light\".equals(attribute.name())"),
                "the family is identified by the attribute's declared name, not a location guess");
        assertTrue(source.contains("LightChainDump.censusLight(shadow, base, stride,"),
                "the census reads the source shadow the assembler itself reads");
        assertTrue(source.contains("shadow.order(record.shadow.order())"),
                "the shadow is read in its own byte order, the DRAW_UV readout's discipline");
        assertTrue(source.contains("LightChainDump.layoutAsmLine(glProgram, program.sinkHandle, canonical,"),
                "the layout line names both program numbers, the GL one and the sink handle");
        assertTrue(source.contains("LightChainDump.acceptsEither(glProgram, program.sinkHandle)"),
                "the target filter accepts the draw under either of its numbers");
    }
}
