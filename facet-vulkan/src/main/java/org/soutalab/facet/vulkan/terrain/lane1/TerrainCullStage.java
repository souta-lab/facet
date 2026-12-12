package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

/**
 * The Lane 1 culling stage (design V040-FINAL-PLAN section 2.1): per frame it turns the resident
 * descriptors plus a view into the visible section set and the light grid the terrain passes
 * consume. The production path is the GPU one - the cull compute shader ({@link Lane1Shaders})
 * runs frustum + half-resolution Hi-Z occlusion (plan ruling R-19 plan-2, falsification condition
 * K3) against the descriptor buffer and writes the indirect command stream directly. This class
 * is the CPU mirror of that first stage: the same frustum test over the same descriptors, used
 * for the shadow block-entity gather, for diagnostics, and as the fallback path when a device
 * cannot run the compute cull. The Hi-Z pyramid itself is GPU-resident; this class only computes
 * its shape.
 */
public final class TerrainCullStage {

    private final TerrainWorld world;

    public TerrainCullStage(TerrainWorld world) {
        this.world = world;
    }

    /** Sections whose 16-cubed AABB is not fully outside any frustum plane, in descriptor order. */
    public List<SectionDesc> visibleSections(FrustumPlanes frustum, CameraPose pose) {
        List<SectionDesc> visible = new ArrayList<>();
        for (SectionDesc desc : world.store().descriptors()) {
            if (sectionVisible(frustum, pose, desc)) {
                visible.add(desc);
            }
        }
        return visible;
    }

    /**
     * Convenience form for views whose origin is (0, 0, 0).
     */
    public List<SectionDesc> visibleSections(FrustumPlanes frustum) {
        return visibleSections(frustum, new CameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f));
    }

    /**
     * Conservative AABB/frustum test: culled only when every corner is outside one plane.
     * Shifts the section's world AABB by the view's origin in double precision before
     * evaluating the origin-relative planes.
     */
    public static boolean sectionVisible(FrustumPlanes frustum, CameraPose pose, SectionDesc desc) {
        double minX = desc.sectionX() * 16.0 - pose.x();
        double minY = desc.sectionY() * 16.0 - pose.y();
        double minZ = desc.sectionZ() * 16.0 - pose.z();
        int flags = desc.flags();
        return frustum.intersectsAabb(
                minX, minY + SectionDesc.tightMinY(flags), minZ,
                minX + 16.0, minY + SectionDesc.tightMaxY(flags), minZ + 16.0);
    }

    /**
     * Convenience form for views whose origin is (0, 0, 0).
     */
    public static boolean sectionVisible(FrustumPlanes frustum, SectionDesc desc) {
        return sectionVisible(frustum, new CameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f), desc);
    }

    /**
     * The coarse tier of the two-tier region cull (final-form Step 6): whether the whole
     * 8x4x8 logical region whose minimum-corner section is {@code (originSectionX,
     * originSectionY, originSectionZ)} can hold any frustum-visible section. The region box
     * is the union of its 256 section boxes, expanded by 1.0 on every side - the same
     * conservative margin the GPU region pre-test (PR-4) and the two-stage region cull use -
     * so the p-vertex monotonicity of {@link FrustumPlanes#intersectsAabb} proves the tier
     * conservative: a region is culled only when every member section is culled by the
     * per-section test (TP-3 - a visible section near the camera or under a third-person
     * pull-back can never be lost to the coarse tier). The per-section test still runs for
     * every section of a surviving region.
     */
    public static boolean regionVisible(FrustumPlanes frustum, CameraPose pose,
                                        int originSectionX, int originSectionY, int originSectionZ) {
        return classifyRegion(frustum, pose, originSectionX, originSectionY, originSectionZ)
                != FrustumPlanes.OUTSIDE;
    }

    /**
     * Three-state classification ({@link FrustumPlanes#OUTSIDE}, {@link FrustumPlanes#INTERSECT},
     * {@link FrustumPlanes#INSIDE}) of the padded 8x4x8 region AABB. Because the region box
     * expands the union of all 256 member section boxes by 1.0 on every side,
     * {@link FrustumPlanes#INSIDE} proves every member section (both opaque tight-Y and
     * translucent &plusmn;1-padded boxes) is strictly inside all six frustum planes, allowing
     * callers to skip the per-section frustum test with bit-exact results.
     */
    public static int classifyRegion(FrustumPlanes frustum, CameraPose pose,
                                     int originSectionX, int originSectionY, int originSectionZ) {
        double minX = originSectionX * 16.0 - pose.x() - 1.0;
        double minY = originSectionY * 16.0 - pose.y() - 1.0;
        double minZ = originSectionZ * 16.0 - pose.z() - 1.0;
        return frustum.classifyAabb(minX, minY, minZ,
                minX + 130.0, minY + 66.0, minZ + 130.0);
    }

    /**
     * The shadow distance gate (issue #442): whether the section's centre lies within
     * {@code maxDistance} of the view origin, in double precision like the frustum
     * test. The boundary is inclusive - a section centred exactly at the gate
     * distance is kept. Callers gate only when {@code maxDistance >= 0}; a negative
     * gate is the disabled state and is never consulted.
     */
    public static boolean sectionWithinDistance(CameraPose pose, SectionDesc desc, double maxDistance) {
        double dx = desc.sectionX() * 16.0 + 8.0 - pose.x();
        double dy = desc.sectionY() * 16.0 + 8.0 - pose.y();
        double dz = desc.sectionZ() * 16.0 + 8.0 - pose.z();
        return dx * dx + dy * dy + dz * dz <= maxDistance * maxDistance;
    }

    /**
     * The pack's shadow-pass culling decision for one section: the one unified
     * predicate (design ruling q-facet-v040-0119), over the same descriptors
     * the plain test reads. Culling is an optimisation only - the shadow
     * camera's clip volume bounds what reaches the shadow map either way - so
     * the predicate is a conservative keep-test: it may keep a section that
     * casts nothing, but must never drop one that can cast into the rendered
     * shadow. (The shadow-distance gate is not part of this predicate; callers
     * apply it separately through {@link #sectionWithinDistance}.)
     *
     * <ul>
     *   <li>Safe-zone OR bypass: when the pack armed a safe zone
     *       ({@code shadow.culling} reversed / safe_zone / false) and the
     *       section lies within {@code safeZoneRadius} of the main pose (the
     *       player), it is kept unconditionally - both frustum tests below are
     *       bypassed.
     *   <li>The shadow volume's own trivial reject: a section whose AABB
     *       misses the shadow camera's frustum writes no fragment into the
     *       shadow map, so it is dropped.
     *   <li>The swept main-frustum test: the section can cast into the main
     *       view - its AABB swept along the light direction (the shadow pose's
     *       forward, which the feeder builds as exactly the light direction)
     *       by the shadow distance still intersects the main frustum. A section
     *       failing the sweep cannot put a visible shadow anywhere, so it is
     *       culled even though the light's own frustum contains it. With no
     *       main view to test against, the section is kept.
     * </ul>
     */
    public static boolean shadowSectionVisible(
            org.soutalab.facet.core.shader.ShadowCulling culling,
            FrustumPlanes shadowFrustum, CameraPose shadowPose,
            FrustumPlanes mainFrustum, CameraPose mainPose,
            float shadowDistance, SectionDesc desc) {
        double yaw = Math.toRadians(shadowPose.yawDegrees());
        double pitch = Math.toRadians(shadowPose.pitchDegrees());
        double cosPitch = Math.cos(pitch);
        return shadowSectionVisible(culling, shadowFrustum, shadowPose, mainFrustum, mainPose,
                -Math.sin(yaw) * cosPitch, -Math.sin(pitch), Math.cos(yaw) * cosPitch,
                shadowDistance, desc);
    }

    /**
     * Loop-hoisted overload of {@link #shadowSectionVisible} accepting precomputed shadow light
     * direction components so callers iterating thousands of sections do not repeat trig per section.
     */
    static boolean shadowSectionVisible(
            org.soutalab.facet.core.shader.ShadowCulling culling,
            FrustumPlanes shadowFrustum, CameraPose shadowPose,
            FrustumPlanes mainFrustum, CameraPose mainPose,
            double lightDirX, double lightDirY, double lightDirZ,
            float shadowDistance, SectionDesc desc) {
        org.soutalab.facet.core.shader.ShadowCulling effective =
                culling != null ? culling : org.soutalab.facet.core.shader.ShadowCulling.DEFAULTS;
        if (effective.hasSafeZone()
                && withinDistanceOfPose(mainPose, effective.safeZoneRadius(), desc)) {
            return true;
        }
        if (!sectionVisible(shadowFrustum, shadowPose, desc)) {
            return false;
        }
        return canCastIntoView(mainFrustum, mainPose,
                lightDirX, lightDirY, lightDirZ, shadowDistance, desc);
    }

    /** Doubles per plane in a {@link #shadowPlaneSweep} table: a, b, c, d, sweep reach. */
    static final int PLANE_SWEEP_STRIDE = 5;

    /**
     * Maximum number of silhouette extrusion planes for any 6-plane frustum (the max cut of
     * the cube-dual octahedron is 8 edges; typical perspective frustums produce 4 or 6).
     */
    static final int MAX_SILHOUETTE_PLANES = 8;

    /** Total length of a {@link #shadowPlaneSweep} table (6 swept + up to 8 silhouette + limit slot). */
    static final int SHADOW_SWEEP_TABLE_LENGTH =
            (FrustumPlanes.PLANE_COUNT + MAX_SILHOUETTE_PLANES) * PLANE_SWEEP_STRIDE + 1;

    /** The 12 edges of a 6-plane frustum as pairs of adjacent plane indices. */
    private static final int[] FRUSTUM_EDGES = {
            FrustumPlanes.NEAR, FrustumPlanes.LEFT,
            FrustumPlanes.NEAR, FrustumPlanes.RIGHT,
            FrustumPlanes.NEAR, FrustumPlanes.BOTTOM,
            FrustumPlanes.NEAR, FrustumPlanes.TOP,
            FrustumPlanes.FAR, FrustumPlanes.LEFT,
            FrustumPlanes.FAR, FrustumPlanes.RIGHT,
            FrustumPlanes.FAR, FrustumPlanes.BOTTOM,
            FrustumPlanes.FAR, FrustumPlanes.TOP,
            FrustumPlanes.LEFT, FrustumPlanes.BOTTOM,
            FrustumPlanes.LEFT, FrustumPlanes.TOP,
            FrustumPlanes.RIGHT, FrustumPlanes.BOTTOM,
            FrustumPlanes.RIGHT, FrustumPlanes.TOP
    };

    /**
     * Computes the exact silhouette extrusion planes of {@code mainFrustum} along the light
     * direction {@code (dirX, dirY, dirZ)}. Every edge shared by one face with
     * {@code dot(n_i, L) > 0} and one face with {@code dot(n_j, L) < 0} produces the unique
     * inward-facing plane {@code (-r_j) * P_i + r_i * P_j} containing that edge and parallel
     * to {@code L} ({@code dot(n_ij, L) == 0}). Together with the 6 swept main-frustum planes,
     * these half-spaces form the exact convex hull {@code conv(F U (F - D * L))}, slicing off
     * lateral wedges that cannot cast shadows into {@code mainFrustum} without ever culling
     * a valid caster.
     *
     * @param out float array of length at least {@code MAX_SILHOUETTE_PLANES * 4}
     * @return number of active silhouette planes written (0..{@link #MAX_SILHOUETTE_PLANES})
     */
    static int computeSilhouettePlanes(FrustumPlanes mainFrustum,
                                       double dirX, double dirY, double dirZ,
                                       float shadowDistance, float[] out) {
        if (mainFrustum == null || shadowDistance <= 0.0f) {
            return 0;
        }
        double r0 = mainFrustum.coefficient(0, 0) * dirX + mainFrustum.coefficient(0, 1) * dirY + mainFrustum.coefficient(0, 2) * dirZ;
        double r1 = mainFrustum.coefficient(1, 0) * dirX + mainFrustum.coefficient(1, 1) * dirY + mainFrustum.coefficient(1, 2) * dirZ;
        double r2 = mainFrustum.coefficient(2, 0) * dirX + mainFrustum.coefficient(2, 1) * dirY + mainFrustum.coefficient(2, 2) * dirZ;
        double r3 = mainFrustum.coefficient(3, 0) * dirX + mainFrustum.coefficient(3, 1) * dirY + mainFrustum.coefficient(3, 2) * dirZ;
        double r4 = mainFrustum.coefficient(4, 0) * dirX + mainFrustum.coefficient(4, 1) * dirY + mainFrustum.coefficient(4, 2) * dirZ;
        double r5 = mainFrustum.coefficient(5, 0) * dirX + mainFrustum.coefficient(5, 1) * dirY + mainFrustum.coefficient(5, 2) * dirZ;
        int count = 0;
        for (int e = 0; e < FRUSTUM_EDGES.length; e += 2) {
            int i = FRUSTUM_EDGES[e];
            int j = FRUSTUM_EDGES[e + 1];
            double ri = switch (i) {
                case 0 -> r0; case 1 -> r1; case 2 -> r2; case 3 -> r3; case 4 -> r4; default -> r5;
            };
            double rj = switch (j) {
                case 0 -> r0; case 1 -> r1; case 2 -> r2; case 3 -> r3; case 4 -> r4; default -> r5;
            };
            double wi;
            double wj;
            if (ri > 0.0 && rj < 0.0) {
                wi = -rj;
                wj = ri;
            } else if (ri < 0.0 && rj > 0.0) {
                wi = rj;
                wj = -ri;
            } else {
                continue;
            }
            double nx = wi * mainFrustum.coefficient(i, 0) + wj * mainFrustum.coefficient(j, 0);
            double ny = wi * mainFrustum.coefficient(i, 1) + wj * mainFrustum.coefficient(j, 1);
            double nz = wi * mainFrustum.coefficient(i, 2) + wj * mainFrustum.coefficient(j, 2);
            double nd = wi * mainFrustum.coefficient(i, 3) + wj * mainFrustum.coefficient(j, 3);
            double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len <= 1e-9 || !Double.isFinite(len) || !Double.isFinite(nd)) {
                continue;
            }
            double invLen = 1.0 / len;
            int base = count * 4;
            out[base] = (float) (nx * invLen);
            out[base + 1] = (float) (ny * invLen);
            out[base + 2] = (float) (nz * invLen);
            out[base + 3] = (float) (nd * invLen);
            count++;
        }
        return count;
    }

    /**
     * Hoists the per-section-invariant part of {@link #canCastIntoView} out of a section loop:
     * each main-frustum plane's (a, b, c, d) coefficients and its light-sweep reach
     * ({@code shadowDistance * max(0, a*dirX + b*dirY + c*dirZ)}), followed by the exact
     * silhouette extrusion planes of {@code mainFrustum} along {@code (dirX, dirY, dirZ)}.
     * Returns null without a main frustum (every section is then kept by the view test, as in
     * {@link #canCastIntoView}).
     */
    static double[] shadowPlaneSweep(FrustumPlanes mainFrustum,
                                     double dirX, double dirY, double dirZ,
                                     float shadowDistance, double[] reuse) {
        if (mainFrustum == null) {
            return null;
        }
        double[] out = reuse != null && reuse.length >= SHADOW_SWEEP_TABLE_LENGTH
                ? reuse : new double[SHADOW_SWEEP_TABLE_LENGTH];
        double sweep = Math.max(0.0f, shadowDistance);
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            float a = mainFrustum.coefficient(plane, 0);
            float b = mainFrustum.coefficient(plane, 1);
            float c = mainFrustum.coefficient(plane, 2);
            float d = mainFrustum.coefficient(plane, 3);
            double reach = a * dirX + b * dirY + c * dirZ;
            int base = plane * PLANE_SWEEP_STRIDE;
            out[base] = a;
            out[base + 1] = b;
            out[base + 2] = c;
            out[base + 3] = d;
            out[base + 4] = reach > 0.0 ? sweep * reach : 0.0;
        }
        float[] sil = new float[MAX_SILHOUETTE_PLANES * 4];
        int silCount = computeSilhouettePlanes(mainFrustum, dirX, dirY, dirZ, shadowDistance, sil);
        for (int s = 0; s < silCount; s++) {
            int srcBase = s * 4;
            int dstBase = (FrustumPlanes.PLANE_COUNT + s) * PLANE_SWEEP_STRIDE;
            out[dstBase] = sil[srcBase];
            out[dstBase + 1] = sil[srcBase + 1];
            out[dstBase + 2] = sil[srcBase + 2];
            out[dstBase + 3] = sil[srcBase + 3];
            out[dstBase + 4] = 0.0;
        }
        out[SHADOW_SWEEP_TABLE_LENGTH - 1] = (FrustumPlanes.PLANE_COUNT + silCount) * PLANE_SWEEP_STRIDE;
        return out;
    }

    /**
     * Loop-hoisted overload of {@link #shadowSectionVisible} taking the main frustum's
     * {@link #shadowPlaneSweep} table in place of the frustum, light direction and distance.
     * Bit-identical to the unhoisted predicate: the same float plane evaluation and the
     * same double sweep addition, plus the exact silhouette extrusion planes.
     */
    static boolean shadowSectionVisible(
            org.soutalab.facet.core.shader.ShadowCulling culling,
            FrustumPlanes shadowFrustum, CameraPose shadowPose,
            double[] mainPlaneSweep, CameraPose mainPose, SectionDesc desc) {
        org.soutalab.facet.core.shader.ShadowCulling effective =
                culling != null ? culling : org.soutalab.facet.core.shader.ShadowCulling.DEFAULTS;
        if (effective.hasSafeZone()
                && withinDistanceOfPose(mainPose, effective.safeZoneRadius(), desc)) {
            return true;
        }
        if (!sectionVisible(shadowFrustum, shadowPose, desc)) {
            return false;
        }
        if (mainPlaneSweep == null || mainPose == null) {
            return true;
        }
        double minX = desc.sectionX() * 16.0 - mainPose.x();
        double minY = desc.sectionY() * 16.0 - mainPose.y();
        double minZ = desc.sectionZ() * 16.0 - mainPose.z();
        double maxX = minX + 16.0;
        double maxY = minY + 16.0;
        double maxZ = minZ + 16.0;
        int limit = mainPlaneSweep.length >= SHADOW_SWEEP_TABLE_LENGTH
                ? (int) mainPlaneSweep[SHADOW_SWEEP_TABLE_LENGTH - 1]
                : FrustumPlanes.PLANE_COUNT * PLANE_SWEEP_STRIDE;
        for (int base = 0; base < limit; base += PLANE_SWEEP_STRIDE) {
            double a = mainPlaneSweep[base];
            double b = mainPlaneSweep[base + 1];
            double c = mainPlaneSweep[base + 2];
            double px = a >= 0.0 ? maxX : minX;
            double py = b >= 0.0 ? maxY : minY;
            double pz = c >= 0.0 ? maxZ : minZ;
            double largest = (float) (a * px + b * py + c * pz + mainPlaneSweep[base + 3]);
            largest += mainPlaneSweep[base + 4];
            if (largest < 0.0) {
                return false;
            }
        }
        return true;
    }

    /** Whether the section's AABB comes within {@code distance} of the pose's position. */
    private static boolean withinDistanceOfPose(CameraPose pose, float distance, SectionDesc desc) {
        if (pose == null || distance <= 0.0f) {
            return false;
        }
        double minX = desc.sectionX() * 16.0;
        double minY = desc.sectionY() * 16.0;
        double minZ = desc.sectionZ() * 16.0;
        double dx = Math.max(0.0, Math.max(minX - pose.x(), pose.x() - (minX + 16.0)));
        double dy = Math.max(0.0, Math.max(minY - pose.y(), pose.y() - (minY + 16.0)));
        double dz = Math.max(0.0, Math.max(minZ - pose.z(), pose.z() - (minZ + 16.0)));
        double radius = distance;
        return dx * dx + dy * dy + dz * dz <= radius * radius;
    }

    /**
     * The unified predicate's view test: the section's AABB, swept along the light
     * direction by the shadow distance, still intersects the main frustum. Per plane,
     * the swept set's largest plane value is the AABB's p-vertex value plus the sweep's
     * reach along the plane normal; if even that is negative the swept volume lies
     * entirely outside the plane and no shadow of this section can enter the view.
     * Without a main view to test against, the section is kept.
     */
    private static boolean canCastIntoView(FrustumPlanes mainFrustum, CameraPose mainPose,
                                           double dirX, double dirY, double dirZ,
                                           float shadowDistance, SectionDesc desc) {
        if (mainFrustum == null || mainPose == null) {
            return true;
        }
        double minX = desc.sectionX() * 16.0 - mainPose.x();
        double minY = desc.sectionY() * 16.0 - mainPose.y();
        double minZ = desc.sectionZ() * 16.0 - mainPose.z();
        double maxX = minX + 16.0;
        double maxY = minY + 16.0;
        double maxZ = minZ + 16.0;
        double sweep = Math.max(0.0f, shadowDistance);
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            float a = mainFrustum.coefficient(plane, 0);
            float b = mainFrustum.coefficient(plane, 1);
            float c = mainFrustum.coefficient(plane, 2);
            double px = a >= 0.0f ? maxX : minX;
            double py = b >= 0.0f ? maxY : minY;
            double pz = c >= 0.0f ? maxZ : minZ;
            double largest = mainFrustum.signedDistance(plane, px, py, pz);
            double reach = a * dirX + b * dirY + c * dirZ;
            if (reach > 0.0) {
                largest += sweep * reach;
            }
            if (largest < 0.0) {
                return false;
            }
        }
        if (shadowDistance > 0.0f) {
            float[] sil = new float[MAX_SILHOUETTE_PLANES * 4];
            int silCount = computeSilhouettePlanes(mainFrustum, dirX, dirY, dirZ, shadowDistance, sil);
            for (int s = 0; s < silCount; s++) {
                int base = s * 4;
                float a = sil[base];
                float b = sil[base + 1];
                float c = sil[base + 2];
                float d = sil[base + 3];
                double px = a >= 0.0f ? maxX : minX;
                double py = b >= 0.0f ? maxY : minY;
                double pz = c >= 0.0f ? maxZ : minZ;
                if ((float) (a * px + b * py + c * pz + d) < 0.0f) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The half-resolution Hi-Z pyramid shape for a render target: level 0 is the half-res depth
     * reduction, each further level halves again down to 1 texel. Returns the level count.
     */
    public static int hiZPyramidLevels(int width, int height) {
        int w = Math.max(1, width / 2);
        int h = Math.max(1, height / 2);
        int levels = 1;
        while (w > 1 || h > 1) {
            w = Math.max(1, w / 2);
            h = Math.max(1, h / 2);
            levels++;
        }
        return levels;
    }

    /** Builds the frame's light grid around a centre (usually the camera) into caller segments. */
    public LightGridBuilder.Result buildLightGrid(List<LightGridBuilder.PointLight> lights,
                                                  double centerX, double centerY, double centerZ,
                                                  MemorySegment ubo, MemorySegment masks) {
        return LightGridBuilder.build(lights, centerX, centerY, centerZ, ubo, masks);
    }
}
