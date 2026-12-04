package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the RX 6400 vanilla P50 inversion fix (q-0118):
 * retained VBO groups ({@code group.geometryLease != null}, such as vanilla cloud cells)
 * already live in immutable GPU-visible buffers (uncached write-combining memory on discrete
 * GPUs), so {@code facet$batchEligible} must exclude them from batcher capture (which would
 * CPU-read every vertex back out of WC memory for distance-key centroid calculation and
 * batch-ring copy) and route them directly to {@code facet$drawGroupDirect}.
 */
class RetainedMeshBatchBypassContractTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    @Test
    @DisplayName("facet$isRetainedGeometryGroup detects leased retained groups and leaves transient groups eligible")
    void retainedPredicateDistinguishesLeasedGroups() {
        assertFalse(Lane2ImmediateRecorder.facet$isRetainedGeometryGroup(null),
                "null group is not a retained geometry group");

        ImmediateGroup transientGroup = new ImmediateGroup(
                null, new float[16], new float[16], 0, 0, 0L, new int[8], 0L);
        assertFalse(Lane2ImmediateRecorder.facet$isRetainedGeometryGroup(transientGroup),
                "a transient immediate group without a geometryLease remains batch-eligible");

        ImmediateGroup retainedGroup = new ImmediateGroup(
                null, new float[16], new float[16], 0, 0, 0L, new int[8], 0L);
        LeasedResource<String> resource = new LeasedResource<>("cloud-cells", ignored -> {});
        try (LeasedResource.Lease<String> lease = resource.acquire()) {
            retainedGroup.geometryLease = lease;
            assertTrue(Lane2ImmediateRecorder.facet$isRetainedGeometryGroup(retainedGroup),
                    "a retained geometry group holding a geometryLease must be flagged as retained");
        }
    }

    @Test
    @DisplayName("facet$batchEligible rejects retained geometry groups before vertex readback or ring copy")
    void batchEligibleExcludesRetainedGeometryGroups() throws IOException {
        String source = readSource(BACKEND);
        int eligible = source.indexOf("boolean facet$batchEligible(ImmediateGroup group");
        assertTrue(eligible >= 0, "facet$batchEligible exists");
        int end = source.indexOf("static boolean facet$batchOrderFree(", eligible);
        assertTrue(end > eligible, "facet$batchEligible bounds located");
        String body = source.substring(eligible, end);

        assertTrue(body.contains("if (facet$isRetainedGeometryGroup(group))"),
                "facet$batchEligible checks facet$isRetainedGeometryGroup(group)");
        int retainedCheck = body.indexOf("if (facet$isRetainedGeometryGroup(group))");
        int blockEnd = body.indexOf("}", retainedCheck);
        assertTrue(blockEnd > retainedCheck
                        && body.substring(retainedCheck, blockEnd).contains("return false;"),
                "retained geometry groups immediately return false from facet$batchEligible");
    }

    @Test
    @DisplayName("drawPendingImmediate flushes open batch segment before direct-drawing ineligible retained groups")
    void ineligibleGroupsFlushOpenSegmentBeforeDirectDraw() throws IOException {
        String source = readSource(BACKEND);
        int drain = source.indexOf("void drawPendingImmediate(Long onlyTarget)");
        assertTrue(drain >= 0, "drawPendingImmediate exists");
        String body = source.substring(drain);

        int guard = body.indexOf("if (this.batchSegmentOpen && !facet$batchEligible(group, mesh, prepared))");
        int tryCapture = body.indexOf("batchCaptured = facet$tryCaptureBatchGroup(group, mesh, prepared, push);");
        int directDraw = body.indexOf("fallbackDrawn = facet$drawGroupDirect(group, mesh, prepared, push);");
        assertTrue(guard >= 0 && tryCapture > guard && directDraw > tryCapture,
                "ineligible retained groups flush any preceding open segment, skip capture, and draw directly");
    }

    private static String readSource(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct).replace("\r\n", "\n");
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule).replace("\r\n", "\n");
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
