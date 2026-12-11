package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.recording.CompiledDisplayList;
import org.soutalab.facet.glcompat.recording.GLCommand;

/**
 * The FACET_DLREC_DRAWCMDS census contract (q-facet-v040-0958): the per-list
 * draw-command census at glEndList must count every geometry-draw command a
 * compiled list can store - DRAW_RANGE, DRAW_RANGE_RESTORE and DRAW_ARRAYS -
 * and expose their sum as drawCmds, the value the GVCR2/Flan's discrimination
 * (GVCR2-GUN-2026-12-07 §6) reads to separate a record-side failure (drawCmds=0
 * with null returns) from a playback-side one. DRAW_RANGE_RESTORE is a real
 * VBO-range draw; leaving it out would let a list stored entirely in RESTORE
 * form read drawCmds=0 and falsely convict the record side.
 *
 * <p>Execution conversion (issue #451): real {@link CompiledDisplayList} command
 * buffers are built opcode by opcode and the census's own counting seat
 * ({@link CompiledDisplayList#getCommandCounts}) is executed over them, including
 * a list stored entirely in RESTORE form and one holding only buffer-selection
 * commands. The printed census line itself only fires inside a live glEndList,
 * so which counts it sums stays a documented structural pin below.
 */
class DlrecDrawCmdsCensusContractTest {

    private static final String MANAGER =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java";

    /** Builds a compiled list whose buffer holds exactly the given opcodes, in order. */
    private static CompiledDisplayList listOf(int... opcodes) {
        int bytes = 0;
        for (int opcode : opcodes) {
            bytes += GLCommand.getCommandSize(opcode, 0L);
        }
        ByteBuffer buffer = ByteBuffer.allocateDirect(Math.max(bytes, 4))
                .order(ByteOrder.nativeOrder());
        for (int opcode : opcodes) {
            int at = buffer.position();
            buffer.putInt(opcode);
            buffer.position(at + GLCommand.getCommandSize(opcode, 0L));
        }
        buffer.flip();
        return new CompiledDisplayList(buffer, null, null, Collections.emptyList(), null);
    }

    /** The census total exactly as the glEndList line computes it. */
    private static int drawCmds(CompiledDisplayList list) {
        Int2IntMap counts = list.getCommandCounts();
        return counts.get(GLCommand.DRAW_RANGE)
                + counts.get(GLCommand.DRAW_RANGE_RESTORE)
                + counts.get(GLCommand.DRAW_ARRAYS);
    }

    @Test
    void everyGeometryDrawCommandIsCounted() {
        CompiledDisplayList list = listOf(
                GLCommand.DRAW_RANGE, GLCommand.DRAW_RANGE,
                GLCommand.DRAW_RANGE_RESTORE,
                GLCommand.DRAW_ARRAYS, GLCommand.DRAW_ARRAYS, GLCommand.DRAW_ARRAYS);
        Int2IntMap counts = list.getCommandCounts();
        assertEquals(2, counts.get(GLCommand.DRAW_RANGE));
        assertEquals(1, counts.get(GLCommand.DRAW_RANGE_RESTORE));
        assertEquals(3, counts.get(GLCommand.DRAW_ARRAYS));
        assertEquals(6, drawCmds(list), "drawCmds sums all three geometry-draw commands");
    }

    @Test
    void aRestoreOnlyListDoesNotReadAsDrawless() {
        CompiledDisplayList list = listOf(
                GLCommand.DRAW_RANGE_RESTORE, GLCommand.DRAW_RANGE_RESTORE);
        assertEquals(2, drawCmds(list),
                "a list stored entirely in RESTORE form still holds real draws");
    }

    @Test
    void bufferSelectionCommandsAreNotGeometryDraws() {
        CompiledDisplayList list = listOf(GLCommand.DRAW_BUFFER, GLCommand.DRAW_BUFFERS);
        assertEquals(0, drawCmds(list),
                "DRAW_BUFFER/DRAW_BUFFERS only select draw buffers and stay out of the total");
    }

    @Test
    void anEmptyListCountsZero() {
        assertEquals(0, drawCmds(CompiledDisplayList.EMPTY));
        assertEquals(0, drawCmds(listOf()));
    }

    @Test
    void theCensusCountsEveryGeometryDrawCommand() throws Exception {
        String manager = source(MANAGER);
        assertTrue(manager.contains("FACET_DLREC_DRAWCMDS"),
                "the per-list draw-command census is missing");
        assertTrue(manager.contains("counts.get(GLCommand.DRAW_RANGE)"),
                "the census does not count DRAW_RANGE");
        assertTrue(manager.contains("counts.get(GLCommand.DRAW_RANGE_RESTORE)"),
                "the census does not count DRAW_RANGE_RESTORE: a list stored entirely"
                        + " in RESTORE form would read as draw-less");
        assertTrue(manager.contains("counts.get(GLCommand.DRAW_ARRAYS)"),
                "the census does not count DRAW_ARRAYS");
        assertTrue(manager.contains("\" drawCmds=\""),
                "the census does not print the drawCmds total the discrimination reads");
    }

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        String moduleRelative = repoRelative.substring("facet-vulkan/".length());
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
