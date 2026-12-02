package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for R-360's vertex-data census: the gate is the tree's one
 * boolean parse under a registered property, the single hook sits behind the
 * gate in the frontend's prepareFrame, the store seat only reads its slab
 * segments, and the census itself issues no draw, upload or mutation call -
 * a run without the switch pays one static-final boolean read at the seat.
 */
class VertexDataCensusWiringTest {

    private static final String CENSUS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/VertexDataCensus.java";
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainSectionStore.java";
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
                "public static final boolean ENABLED = DebugProps.bool(\"facet.debug.vertexDataCensus\");"),
                "the gate must be the shared boolean parse under the registered property");
        String flags = read(FLAGS);
        assertTrue(flags.contains("\"facet.debug.vertexDataCensus\""));
        // The frame/budget knobs ride the consolidated probe mechanism
        // (FacetDebugFlags.probeInt), not direct properties, so they stay out
        // of the registered direct set the R-352 ceiling caps - the same shape
        // as the arrival census' budget knob.
        assertTrue(census.contains("FacetDebugFlags.probeInt(")
                        && census.contains("\"facet.debug.vertexDataCensusFrame\"")
                        && census.contains("\"facet.debug.vertexDataCensusMax\""),
                "the sub-knobs must be probeInt reads");
    }

    @Test
    void theOnlyHookIsGuardedInPrepareFrame() throws IOException {
        String frontend = read(FRONTEND);
        assertEquals(1, occurrences(frontend, "VertexDataCensus.scan("),
                "exactly one scan call, at the prepareFrame seat");
        int at = frontend.indexOf("VertexDataCensus.scan(");
        String before = frontend.substring(Math.max(0, at - 600), at);
        assertTrue(before.contains("VertexDataCensus.ENABLED && VertexDataCensus.shouldScan(frameId)"),
                "the scan call must sit behind the gate and the one-shot check");
    }

    @Test
    void censusAndStoreSeatOnlyObserve() throws IOException {
        String census = read(CENSUS);
        for (String forbidden : new String[]{"vkCmd", "vkQueue", "upload(", ".set("}) {
            assertTrue(!census.contains(forbidden),
                    "the census must not issue or mutate: found " + forbidden);
        }
        String store = read(STORE);
        int start = store.indexOf("captureAllVertexData");
        assertTrue(start >= 0, "the store seat must exist");
        String seat = store.substring(start, store.indexOf("private static int layerOf", start));
        assertTrue(seat.contains("axisSpace.segment(") && seat.contains("generalSpace.segment("),
                "the seat reads both slab streams through the store's segments");
        assertTrue(!seat.contains("vkCmd") && !seat.contains("free("),
                "the seat must not record or free");
    }
}
