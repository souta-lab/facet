package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The indirect gate readout's contract: the failure line carries the three
 * shapes the {@code indirect_buffer_unready} reason conflates (no name bound,
 * a name with no record, a record with no shadow beside its mirror side), the
 * success line is the positive-control form, and emission thins after the
 * detailed budget instead of flooding the log.
 */
class IndirectGateDumpTest {

    private PrintStream originalOut;
    private ByteArrayOutputStream captured;

    @BeforeEach
    void setUp() {
        IndirectGateDump.resetForTest();
        IndirectGateDump.setEnabledForTest(true);
        originalOut = System.out;
        captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void tearDown() {
        System.setOut(originalOut);
        IndirectGateDump.setEnabledForTest(false);
        IndirectGateDump.resetForTest();
    }

    private String output() {
        return captured.toString(StandardCharsets.UTF_8);
    }

    private long gateLines() {
        return output().lines().filter(line -> line.contains("FACET_INDIRECT_GATE ")).count();
    }

    @Test
    void failureLineNamesTheUnboundShape() {
        assertEquals("kind=elements call=147073 fail=147073 suppressed=12 bound=-1 record=0"
                        + " shadowCap=-1 mirrorCap=-1 mirrorLogical=-1 prog=33 vao=142",
                IndirectGateDump.failureLine("elements", 147073, 147073, 12, -1,
                        false, -1, -1, -1, 33, 142));
    }

    @Test
    void failureLineSplitsRecordWithoutShadowFromNoRecord() {
        assertEquals("kind=arrays call=9 fail=9 suppressed=0 bound=118 record=1"
                        + " shadowCap=-1 mirrorCap=61008 mirrorLogical=61008 prog=24 vao=124",
                IndirectGateDump.failureLine("arrays", 9, 9, 0, 118,
                        true, -1, 61008, 61008, 24, 124));
    }

    @Test
    void successLineIsThePositiveControlForm() {
        assertEquals("kind=elements call=3 bound=118 shadowCap=61008",
                IndirectGateDump.successLine("elements", 3, 118, 61008));
    }

    @Test
    void unboundFailureReadsNoStoreState() {
        DirectGlResourceStore store = new DirectGlResourceStore(new DirectGlRuntime());
        IndirectGateDump.noteGate(store, "elements", null, null, 33, 142);
        assertEquals(1, IndirectGateDump.callsForTest());
        assertEquals(1, IndirectGateDump.failuresForTest());
        assertTrue(output().contains("bound=-1 record=0 shadowCap=-1 mirrorCap=-1"
                + " mirrorLogical=-1 prog=33 vao=142"), output());
    }

    @Test
    void recordWithoutShadowReportsThroughTheProbes() {
        DirectGlResourceStore store = new DirectGlResourceStore(new DirectGlRuntime());
        DirectGlRecords.Buffer record = new DirectGlRecords.Buffer();
        store.buffers.put(118, record);
        IndirectGateDump.noteGate(store, "elements", 118, record, 24, 124);
        assertEquals(1, IndirectGateDump.failuresForTest());
        assertTrue(output().contains("bound=118 record=1 shadowCap=-1"), output());
    }

    @Test
    void readyBufferPrintsTheSuccessForm() {
        DirectGlResourceStore store = new DirectGlResourceStore(new DirectGlRuntime());
        DirectGlRecords.Buffer record = new DirectGlRecords.Buffer();
        record.shadow = ByteBuffer.allocate(61008);
        IndirectGateDump.noteGate(store, "elements", 118, record, 24, 124);
        assertEquals(0, IndirectGateDump.failuresForTest());
        assertTrue(output().contains("FACET_INDIRECT_GATE kind=elements call=1"
                + " bound=118 shadowCap=61008"), output());
    }

    @Test
    void failuresThinAfterTheDetailedBudget() {
        DirectGlResourceStore store = new DirectGlResourceStore(new DirectGlRuntime());
        for (int i = 0; i < IndirectGateDump.DETAIL_FAILURES + 4; i++) {
            IndirectGateDump.noteGate(store, "elements", null, null, 33, 142);
        }
        assertEquals(IndirectGateDump.DETAIL_FAILURES + 4, IndirectGateDump.failuresForTest());
        assertEquals(IndirectGateDump.DETAIL_FAILURES, gateLines());
    }

    @Test
    void disabledNoteGateCountsNothing() {
        IndirectGateDump.setEnabledForTest(false);
        DirectGlResourceStore store = new DirectGlResourceStore(new DirectGlRuntime());
        IndirectGateDump.noteGate(store, "elements", null, null, 33, 142);
        assertEquals(0, IndirectGateDump.callsForTest());
        assertTrue(output().isEmpty(), output());
    }
}
