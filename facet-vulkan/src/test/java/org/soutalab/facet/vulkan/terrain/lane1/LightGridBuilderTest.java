package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LightGridBuilderTest {

    private static LightGridBuilder.Result build(List<LightGridBuilder.PointLight> lights,
                                                 double cx, double cy, double cz,
                                                 MemorySegment ubo, MemorySegment masks) {
        return LightGridBuilder.build(lights, cx, cy, cz, ubo, masks);
    }

    @Test
    void oneLightLandsInTheUboAndItsCluster() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(LightGridBuilder.UBO_BYTES);
            MemorySegment masks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
            LightGridBuilder.PointLight light =
                    new LightGridBuilder.PointLight(8, 64, 8, 12f, 1f, 0.5f, 0.25f, 2f);
            LightGridBuilder.Result result = build(List.of(light), 8, 64, 8, ubo, masks);
            assertEquals(1, result.lightCount());
            // The UBO position is camera-relative (CS-4): the light sits at
            // the build centre, so the stored position is the zero vector.
            assertEquals(0f, ubo.get(ValueLayout.JAVA_FLOAT, 0L), 0.001f);
            assertEquals(0f, ubo.get(ValueLayout.JAVA_FLOAT, 4L), 0.001f);
            assertEquals(0f, ubo.get(ValueLayout.JAVA_FLOAT, 8L), 0.001f);
            assertEquals(12f, ubo.get(ValueLayout.JAVA_FLOAT, 12L), 0.001f);
            assertEquals(2f, ubo.get(ValueLayout.JAVA_FLOAT, 28L), 0.001f);
            // The centre cluster of the grid (camera section) is (8, 4, 8) in cluster coords.
            int cluster = (4 * LightGridBuilder.CLUSTER_Z + 8) * LightGridBuilder.CLUSTER_X + 8;
            long mask = masks.get(ValueLayout.JAVA_LONG, (long) cluster * 8L);
            assertEquals(1L, mask, "the centre cluster sees light 0");
        }
    }

    @Test
    void largeCoordinateLightKeepsSubBlockPrecisionInTheUbo() {
        // CS-4: at the world border an absolute float32 position quantizes
        // to 2-block steps; the camera-relative store must keep the exact
        // sub-block offset, and the light must land in the cluster its
        // double-precision position dictates.
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(LightGridBuilder.UBO_BYTES);
            MemorySegment masks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
            double cx = 29_999_900.25;
            double cy = 64.5;
            double cz = -29_999_900.75;
            LightGridBuilder.PointLight light = new LightGridBuilder.PointLight(
                    cx + 3.125, cy - 1.5, cz + 4.25, 12f, 1f, 1f, 1f, 2f);
            LightGridBuilder.Result result = build(List.of(light), cx, cy, cz, ubo, masks);
            assertEquals(1, result.lightCount());
            assertEquals(3.125f, ubo.get(ValueLayout.JAVA_FLOAT, 0L), 1e-4f);
            assertEquals(-1.5f, ubo.get(ValueLayout.JAVA_FLOAT, 4L), 1e-4f);
            assertEquals(4.25f, ubo.get(ValueLayout.JAVA_FLOAT, 8L), 1e-4f);
            int cellX = (int) Math.floor((light.x() - result.originX()) / 16.0);
            int cellY = (int) Math.floor((light.y() - result.originY()) / 16.0);
            int cellZ = (int) Math.floor((light.z() - result.originZ()) / 16.0);
            int cluster = (cellY * LightGridBuilder.CLUSTER_Z + cellZ)
                    * LightGridBuilder.CLUSTER_X + cellX;
            assertEquals(1L, masks.get(ValueLayout.JAVA_LONG, (long) cluster * 8L),
                    "the light's own cluster sees light 0");
        }
    }

    @Test
    void lightOutsideTheGridIsDropped() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(LightGridBuilder.UBO_BYTES);
            MemorySegment masks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
            LightGridBuilder.PointLight far =
                    new LightGridBuilder.PointLight(10000, 64, 10000, 8f, 1f, 1f, 1f, 1f);
            LightGridBuilder.Result result = build(List.of(far), 0, 64, 0, ubo, masks);
            assertEquals(0, result.lightCount());
        }
    }

    @Test
    void radiusReachesNeighbouringClusters() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(LightGridBuilder.UBO_BYTES);
            MemorySegment masks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
            // At the centre cluster's edge with a radius spanning into the +x neighbour.
            LightGridBuilder.PointLight light =
                    new LightGridBuilder.PointLight(15, 64, 8, 10f, 1f, 1f, 1f, 1f);
            build(List.of(light), 8, 64, 8, ubo, masks);
            int centre = (4 * LightGridBuilder.CLUSTER_Z + 8) * LightGridBuilder.CLUSTER_X + 8;
            int neighbour = (4 * LightGridBuilder.CLUSTER_Z + 8) * LightGridBuilder.CLUSTER_X + 9;
            assertEquals(1L, masks.get(ValueLayout.JAVA_LONG, (long) centre * 8L));
            assertEquals(1L, masks.get(ValueLayout.JAVA_LONG, (long) neighbour * 8L));
        }
    }

    /**
     * The clamped scan and the scratch ranking must produce byte-identical output to the
     * algorithm they replaced: a stable sort by score over a fresh list, then every light
     * tested against all 2,048 clusters. The oracle below is that old algorithm, kept here
     * as the contract. The light sets include spheres whose reach ends exactly on a cell
     * face (the boundary the clamp widens for) and enough lights to oversubscribe.
     */
    @Test
    void clampedBuildMatchesTheFullScanOracle() {
        java.util.Random random = new java.util.Random(20261201L);
        for (int trial = 0; trial < 4; trial++) {
            List<LightGridBuilder.PointLight> lights = new ArrayList<>();
            for (int i = 0; i < 90; i++) {
                double x = -160 + random.nextDouble() * 560;
                double y = random.nextDouble() * 160;
                double z = -160 + random.nextDouble() * 560;
                float radius = random.nextFloat() * 40f;
                if (i % 7 == 0) {
                    // Exactly on a cell face, with a radius that ends exactly on the
                    // opposite face of the neighbouring cell.
                    x = Math.round(x / 16.0) * 16.0;
                    radius = 16f;
                }
                lights.add(new LightGridBuilder.PointLight(x, y, z, radius,
                        random.nextFloat(), random.nextFloat(), random.nextFloat(),
                        random.nextFloat() * 4f));
            }
            double cx = random.nextDouble() * 64;
            double cy = 32 + random.nextDouble() * 64;
            double cz = random.nextDouble() * 64;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment ubo = arena.allocate(LightGridBuilder.UBO_BYTES);
                MemorySegment masks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
                MemorySegment oracleUbo = arena.allocate(LightGridBuilder.UBO_BYTES);
                MemorySegment oracleMasks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
                LightGridBuilder.Result result = build(lights, cx, cy, cz, ubo, masks);
                LightGridBuilder.Result oracle = oracleBuild(lights, cx, cy, cz, oracleUbo, oracleMasks);
                assertEquals(oracle, result, "trial " + trial);
                for (int i = 0; i < LightGridBuilder.UBO_BYTES / 4; i++) {
                    assertEquals(oracleUbo.get(ValueLayout.JAVA_FLOAT, (long) i * 4L),
                            ubo.get(ValueLayout.JAVA_FLOAT, (long) i * 4L),
                            "trial " + trial + " ubo float " + i);
                }
                for (int i = 0; i < LightGridBuilder.CLUSTER_COUNT; i++) {
                    assertEquals(oracleMasks.get(ValueLayout.JAVA_LONG, (long) i * 8L),
                            masks.get(ValueLayout.JAVA_LONG, (long) i * 8L),
                            "trial " + trial + " cluster " + i);
                }
            }
        }
    }

    /** The pre-clamp algorithm, verbatim in behaviour: stable score sort, full cluster scan. */
    private static LightGridBuilder.Result oracleBuild(List<LightGridBuilder.PointLight> lights,
                                                       double centerX, double centerY, double centerZ,
                                                       MemorySegment ubo, MemorySegment masks) {
        ubo.fill((byte) 0);
        masks.fill((byte) 0);
        int originX = (int) Math.floor(centerX / 16) * 16 - (LightGridBuilder.CLUSTER_X / 2) * 16;
        int originY = (int) Math.floor(centerY / 16) * 16 - (LightGridBuilder.CLUSTER_Y / 2) * 16;
        int originZ = (int) Math.floor(centerZ / 16) * 16 - (LightGridBuilder.CLUSTER_Z / 2) * 16;
        List<LightGridBuilder.PointLight> ranked = lights.stream()
                .sorted((a, b) -> Float.compare(oracleScore(b, centerX, centerY, centerZ),
                        oracleScore(a, centerX, centerY, centerZ)))
                .toList();
        int placed = 0;
        for (LightGridBuilder.PointLight light : ranked) {
            if (placed >= LightGridBuilder.MAX_LIGHTS) {
                break;
            }
            int slot = placed;
            boolean reaches = false;
            for (int cy = 0; cy < LightGridBuilder.CLUSTER_Y; cy++) {
                for (int cz = 0; cz < LightGridBuilder.CLUSTER_Z; cz++) {
                    for (int cx = 0; cx < LightGridBuilder.CLUSTER_X; cx++) {
                        double minX = originX + cx * 16;
                        double minY = originY + cy * 16;
                        double minZ = originZ + cz * 16;
                        double nearestX = Math.max(minX, Math.min(light.x(), minX + 16));
                        double nearestY = Math.max(minY, Math.min(light.y(), minY + 16));
                        double nearestZ = Math.max(minZ, Math.min(light.z(), minZ + 16));
                        double dx = light.x() - nearestX;
                        double dy = light.y() - nearestY;
                        double dz = light.z() - nearestZ;
                        if (dx * dx + dy * dy + dz * dz <= (double) light.radius() * light.radius()) {
                            int cluster = (cy * LightGridBuilder.CLUSTER_Z + cz)
                                    * LightGridBuilder.CLUSTER_X + cx;
                            long existing = masks.get(ValueLayout.JAVA_LONG, (long) cluster * 8L);
                            masks.set(ValueLayout.JAVA_LONG, (long) cluster * 8L,
                                    existing | (1L << slot));
                            reaches = true;
                        }
                    }
                }
            }
            if (!reaches) {
                continue;
            }
            long base = (long) slot * LightGridBuilder.LIGHT_RECORD_BYTES;
            ubo.set(ValueLayout.JAVA_FLOAT, base, (float) (light.x() - centerX));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 4L, (float) (light.y() - centerY));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 8L, (float) (light.z() - centerZ));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 12L, light.radius());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 16L, light.red());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 20L, light.green());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 24L, light.blue());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 28L, light.intensity());
            placed++;
        }
        return new LightGridBuilder.Result(placed, originX, originY, originZ);
    }

    private static float oracleScore(LightGridBuilder.PointLight light,
                                     double cx, double cy, double cz) {
        double dx = light.x() - cx;
        double dy = light.y() - cy;
        double dz = light.z() - cz;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return (float) (light.intensity() / (1.0 + distance));
    }

    @Test
    void oversubscriptionKeepsTheStrongest() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(LightGridBuilder.UBO_BYTES);
            MemorySegment masks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
            List<LightGridBuilder.PointLight> lights = new ArrayList<>();
            for (int i = 0; i < 80; i++) {
                lights.add(new LightGridBuilder.PointLight(8, 64, 8, 6f, 1f, 1f, 1f, 0.1f));
            }
            lights.add(new LightGridBuilder.PointLight(8, 64, 8, 6f, 1f, 0f, 0f, 100f));
            LightGridBuilder.Result result = build(lights, 8, 64, 8, ubo, masks);
            assertEquals(LightGridBuilder.MAX_LIGHTS, result.lightCount());
            assertEquals(100f, ubo.get(ValueLayout.JAVA_FLOAT, 28L), 0.001f,
                    "the strongest light takes slot 0");
            assertTrue(LightGridBuilder.UBO_BYTES == 2048 && LightGridBuilder.CLUSTER_MASK_BYTES == 16384,
                    "the plan's 2 KiB UBO and 16 KiB mask sizes");
        }
    }

    @Test
    void emptyResultMatchesEmptyBuildOriginAndCount() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(LightGridBuilder.UBO_BYTES);
            MemorySegment masks = arena.allocate(LightGridBuilder.CLUSTER_MASK_BYTES);
            LightGridBuilder.Result built = LightGridBuilder.build(List.of(), -17.3, 64.5, 102.9, ubo, masks);
            LightGridBuilder.Result fast = LightGridBuilder.emptyResult(-17.3, 64.5, 102.9);
            assertEquals(built, fast);
        }
    }
}
