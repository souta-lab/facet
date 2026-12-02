package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for R-360's frame-arena census: the gate is the tree's one
 * boolean parse under a registered property, the sub-knobs ride the probes
 * mechanism (R-352 ceiling), the arming hook sits behind the gate in the
 * frontend's prepareFrame beside the vertex-data census, every Lane 2 draw
 * seat reports behind the gate, and the census itself issues no draw, upload
 * or mutation call - a run without the switch pays one static-final boolean
 * read at each seat.
 */
class ArenaCensusWiringTest {

    private static final String CENSUS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ArenaCensus.java";
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String FLAGS =
            "facet-core/src/main/java/org/soutalab/facet/core/FacetDebugFlags.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }

    @Test
    void gateIsOneRegisteredBooleanParse() throws IOException {
        String census = read(CENSUS);
        assertTrue(census.contains(
                "public static final boolean ENABLED = DebugProps.bool(\"facet.debug.arenaCensus\");"),
                "the gate must be the shared boolean parse under the registered property");
        String flags = read(FLAGS);
        assertTrue(flags.contains("\"facet.debug.arenaCensus\""));
        // The frame/budget knobs ride the consolidated probe mechanism
        // (FacetDebugFlags.probeInt), not direct properties, so they stay out
        // of the registered direct set the R-352 ceiling caps.
        assertTrue(census.contains("FacetDebugFlags.probeInt(")
                        && census.contains("\"facet.debug.arenaCensusFrame\"")
                        && census.contains("\"facet.debug.arenaCensusMax\""),
                "the sub-knobs must be probeInt reads");
        assertTrue(!flags.contains("arenaCensusFrame") && !flags.contains("arenaCensusMax"),
                "the sub-knobs must not be registered as direct properties");
    }

    @Test
    void armingHookIsGuardedInPrepareFrame() throws IOException {
        String frontend = read(FRONTEND);
        assertEquals(1, occurrences(frontend, "ArenaCensus.beginFrame(frameId)"),
                "exactly one arming call, at the prepareFrame seat");
        int at = frontend.indexOf("ArenaCensus.beginFrame(frameId)");
        String before = frontend.substring(Math.max(0, at - 400), at);
        assertTrue(before.contains("if (org.soutalab.facet.vulkan.ArenaCensus.ENABLED)"),
                "the arming call must sit behind the gate");
    }

    @Test
    void everyDrawSeatReportsBehindTheGate() throws IOException {
        String recorder = read(RECORDER);
        assertEquals(1, occurrences(recorder, "ArenaCensus.noteSegmentDraw("),
                "one segment-flush seat");
        assertEquals(1, occurrences(recorder, "ArenaCensus.SEAT_DIRECT"),
                "one direct-draw seat");
        assertEquals(1, occurrences(recorder, "ArenaCensus.SEAT_PARTICLE"),
                "one particle-fallback seat");
        assertEquals(1, occurrences(recorder, "ArenaCensus.noteEmissionDraw("),
                "one non-quad emitter seat");
        assertEquals(1, occurrences(recorder, "ArenaCensus.notePipelineLayout("),
                "one capture-side layout stash");
        for (String seat : new String[]{"ArenaCensus.noteSegmentDraw(",
                "ArenaCensus.noteMeshDraw(", "ArenaCensus.noteEmissionDraw(",
                "ArenaCensus.notePipelineLayout("}) {
            int at = recorder.indexOf(seat);
            String before = recorder.substring(Math.max(0, at - 300), at);
            assertTrue(before.contains("ArenaCensus.ENABLED"),
                    "the seat must sit behind the gate: " + seat);
        }
    }

    @Test
    void censusOnlyObserves() throws IOException {
        String census = read(CENSUS);
        for (String forbidden : new String[]{"vkCmd", "vkQueue", "memPut", "memCopy", ".free("}) {
            assertTrue(!census.contains(forbidden),
                    "the census must not issue or mutate: found " + forbidden);
        }
        assertTrue(census.contains("MemoryUtil.memGetFloat") && census.contains("MemoryUtil.memGetInt"),
                "the census reads mapped memory through the tree's read accessors");
    }
}
