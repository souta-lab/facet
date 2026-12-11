package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.soutalab.facet.harness.HarnessConfig;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The frame-stats switch's routing (issue #451 conversion): the switch field and its
 * frame-boundary gate are executed directly; the one remaining source pin is the
 * banned-identifier check that no raw system-property read of the spelling survives,
 * which is a shape contract per AGENTS.md.
 * <p>
 * The switch used to be the repeating instruments' exception - a raw
 * {@code Boolean.getBoolean("facet.vulkan.frameStats")} read that never consulted
 * {@code HarnessConfig}, so naming {@code frameStats} in the harness file did nothing
 * and the audit runs that set it there printed no FACET_FRAME_STATS lines at all.
 * Through {@code HarnessConfig.bool("frameStats", false)} the file's entry is the
 * answer, which is what "the harness file turns the instrument on" means here; that
 * the file layer and the legacy command-line layer of {@code HarnessConfig} resolve
 * as documented is pinned behaviourally in the common module
 * ({@code HarnessConfigFileValuesTest}, {@code HarnessConfigLegacyPropertyTest}).
 */
class FrameStatsRoutingWiringTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String REPORT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java";

    @Test
    @DisplayName("the FRAME_STATS switch resolves through HarnessConfig under the file's key")
    void switchResolvesThroughHarnessConfig() {
        assertEquals(HarnessConfig.bool("frameStats", false), Lane2ImmediateRecorder.FRAME_STATS,
                "FRAME_STATS holds HarnessConfig.bool(\"frameStats\", false), so the harness file's"
                        + " frameStats=true is what turns the report on");
    }

    @Test
    @DisplayName("no raw system-property read of the frameStats spelling survives in the backend or the report")
    void noRawPropertyReadSurvives() throws IOException {
        for (String source : new String[] {read(BACKEND), read(REPORT)}) {
            assertFalse(source.contains("Boolean.getBoolean(\"facet.vulkan.frameStats\")"),
                    "the raw -D-only read is gone: it could not see the harness file at all");
            assertFalse(source.contains("System.getProperty(\"facet.vulkan.frameStats\")"),
                    "no direct property read of the spelling survives either");
        }
    }

    @Test
    @DisplayName("the frame-boundary consumer gates on the one switch")
    void consumersStillGateOnTheSwitch() throws Exception {
        // With the switch off the note returns before touching the owner: an unconstructed
        // recorder (owner null) proves the early return is the gate, not a null check.
        Assumptions.assumeFalse(Lane2ImmediateRecorder.FRAME_STATS,
                "the gate's off path is what this case executes");
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        assertDoesNotThrow(() -> recorder.facet$noteFrameBoundary("test"),
                "the frame-boundary note returns early while the switch is off");
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return direct;
    }
}
