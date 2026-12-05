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
        return frustum.intersectsSectionAabb(
                desc.sectionX() * 16.0 - pose.x(),
                desc.sectionY() * 16.0 - pose.y(),
                desc.sectionZ() * 16.0 - pose.z());
    }

    /**
     * Convenience form for views whose origin is (0, 0, 0).
     */
    public static boolean sectionVisible(FrustumPlanes frustum, SectionDesc desc) {
        return sectionVisible(frustum, new CameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f), desc);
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
