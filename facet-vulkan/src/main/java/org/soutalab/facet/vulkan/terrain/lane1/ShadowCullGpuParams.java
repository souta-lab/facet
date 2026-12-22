package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.ShadowCulling;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Host-side packer for {@link Lane1Shaders#SHADOW_CULL_COMPUTE}'s 256-byte {@code std140}
 * uniform block and 16-byte push constant.
 *
 * <p>Packs the one unified shadow-culling predicate (design ruling
 * q-facet-v040-0119) into the GPU compute cull pass so shadow-pass opaque
 * terrain never falls back to CPU section iteration: the
 * {@code shadowDistanceRenderMul} distance gate, the safe-zone OR bypass (the
 * pack's {@code voxelDistance}, armed only when its {@code shadow.culling}
 * grammar asked for it), the shadow camera's frustum trivial reject, and the
 * main frustum swept along the light direction. There are no modes and no
 * flag bits: every layer runs on every frame.
 *
 * <p>The light-direction sweep offset per main-frustum plane
 * ({@code max(0, shadowDistance * dot(mainPlane.xyz, lightDir))}) is independent of
 * section position, so it is folded into {@code sweptMainPlanes[i].w} once per frame in
 * double precision on the host. The compute shader then runs the exact same 6-plane
 * positive-vertex test in main-camera-relative space. When a frame carries no
 * main view (degenerate test inputs), the host packs permissive planes
 * {@code (0, 0, 0, 1)} instead, so the shader degrades to the shadow-frustum
 * test alone without a null branch.
 */
final class ShadowCullGpuParams {

    static final int UBO_BYTES = 384;
    static final int PUSH_BYTES = 16;

    /**
     * The packed result: the SOLID face keep mask for the push constants. A mutable
     * carrier with the record's accessor shape (#1822 next32): {@link #pack} returns
     * the per-thread scratch instance re-armed on every call, because both call sites
     * in {@code Lane1TerrainFrontend} consume it synchronously inside the recording
     * method (the push constants are written before the method returns) and retain
     * nothing, and no second {@code pack} call intervenes between a call site's
     * {@code pack} and its use. Callers must not retain the returned instance.
     */
    static final class Packed {
        private int faceKeepMask;

        Packed(int faceKeepMask) {
            this.faceKeepMask = faceKeepMask;
        }

        void set(int faceKeepMask) {
            this.faceKeepMask = faceKeepMask;
        }

        int faceKeepMask() {
            return this.faceKeepMask;
        }

        ByteBuffer writePushConstants(ByteBuffer push, int sectionCount, int regionStride) {
            return push.putInt(sectionCount).putInt(regionStride).putInt(faceKeepMask).putInt(0).flip();
        }
    }

    private static final ThreadLocal<Packed> PACKED_SCRATCH =
            ThreadLocal.withInitial(() -> new Packed(0));

    record AxisRun(int firstQuad, int quadCount) {}

    private static final long OFFSET_SHADOW_PLANES = 0L;
    private static final long OFFSET_SWEPT_MAIN_PLANES = 96L;
    private static final long OFFSET_SHADOW_CAM_SECTION = 192L;
    private static final long OFFSET_SHADOW_CAM_FRAC = 208L;
    private static final long OFFSET_MAIN_CAM_SECTION = 224L;
    private static final long OFFSET_MAIN_CAM_FRAC = 240L;
    private static final long OFFSET_SILHOUETTE_PLANES = 256L;

    private ShadowCullGpuParams() {
    }

    /**
     * Packs the frame's shadow-cull uniform block into {@code ubo} (at least {@link #UBO_BYTES}
     * bytes) and returns the SOLID face keep mask for the compute shader's push constants.
     */
    static Packed pack(MemorySegment ubo,
                       ShadowCulling culling,
                       FrustumPlanes shadowFrustum,
                       CameraPose shadowPose,
                       FrustumPlanes mainFrustum,
                       CameraPose mainPose,
                       float shadowDistance,
                       float gateDistance) {
        ShadowCulling effective = culling != null ? culling : ShadowCulling.DEFAULTS;

        // Bytes 0..95: shadowPlanes[6]
        for (int p = 0; p < FrustumPlanes.PLANE_COUNT; p++) {
            long base = OFFSET_SHADOW_PLANES + p * 16L;
            ubo.set(ValueLayout.JAVA_FLOAT, base, shadowFrustum.coefficient(p, 0));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 4L, shadowFrustum.coefficient(p, 1));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 8L, shadowFrustum.coefficient(p, 2));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 12L, shadowFrustum.coefficient(p, 3));
        }

        // Bytes 96..191: sweptMainPlanes[6] and bytes 256..383: silhouettePlanes[8];
        // permissive planes when the frame carries no main view, so the sweep test passes.
        int silhouetteCount = 0;
        if (mainFrustum != null && mainPose != null) {
            double yaw = Math.toRadians(shadowPose.yawDegrees());
            double pitch = Math.toRadians(shadowPose.pitchDegrees());
            double dirX = -Math.sin(yaw) * Math.cos(pitch);
            double dirY = -Math.sin(pitch);
            double dirZ = Math.cos(yaw) * Math.cos(pitch);
            double sweep = shadowDistance > 0.0f ? shadowDistance : 0.0;
            for (int p = 0; p < FrustumPlanes.PLANE_COUNT; p++) {
                float a = mainFrustum.coefficient(p, 0);
                float b = mainFrustum.coefficient(p, 1);
                float c = mainFrustum.coefficient(p, 2);
                double w = mainFrustum.coefficient(p, 3);
                double reach = a * dirX + b * dirY + c * dirZ;
                if (reach > 0.0) {
                    w += sweep * reach;
                }
                long base = OFFSET_SWEPT_MAIN_PLANES + p * 16L;
                ubo.set(ValueLayout.JAVA_FLOAT, base, a);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 4L, b);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 8L, c);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 12L, (float) w);
            }
            float[] sil = TerrainCullStage.silhouetteScratch();
            silhouetteCount = TerrainCullStage.computeSilhouettePlanes(
                    mainFrustum, dirX, dirY, dirZ, shadowDistance, sil);
            for (int s = 0; s < silhouetteCount; s++) {
                long base = OFFSET_SILHOUETTE_PLANES + s * 16L;
                int idx = s * 4;
                ubo.set(ValueLayout.JAVA_FLOAT, base, sil[idx]);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 4L, sil[idx + 1]);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 8L, sil[idx + 2]);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 12L, sil[idx + 3]);
            }
        } else {
            for (int p = 0; p < FrustumPlanes.PLANE_COUNT; p++) {
                long base = OFFSET_SWEPT_MAIN_PLANES + p * 16L;
                ubo.set(ValueLayout.JAVA_FLOAT, base, 0.0f);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 4L, 0.0f);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 8L, 0.0f);
                ubo.set(ValueLayout.JAVA_FLOAT, base + 12L, 1.0f);
            }
        }
        for (int s = silhouetteCount; s < TerrainCullStage.MAX_SILHOUETTE_PLANES; s++) {
            long base = OFFSET_SILHOUETTE_PLANES + s * 16L;
            ubo.set(ValueLayout.JAVA_FLOAT, base, 0.0f);
            ubo.set(ValueLayout.JAVA_FLOAT, base + 4L, 0.0f);
            ubo.set(ValueLayout.JAVA_FLOAT, base + 8L, 0.0f);
            ubo.set(ValueLayout.JAVA_FLOAT, base + 12L, 1.0f);
        }

        // Bytes 192..223: shadowCamSection + shadowCamFrac (w = gateDistanceSq, -1 = gate off)
        CameraSection shadowOrigin = CameraSection.of(shadowPose);
        ubo.set(ValueLayout.JAVA_INT, OFFSET_SHADOW_CAM_SECTION, shadowOrigin.x());
        ubo.set(ValueLayout.JAVA_INT, OFFSET_SHADOW_CAM_SECTION + 4L, shadowOrigin.y());
        ubo.set(ValueLayout.JAVA_INT, OFFSET_SHADOW_CAM_SECTION + 8L, shadowOrigin.z());
        ubo.set(ValueLayout.JAVA_INT, OFFSET_SHADOW_CAM_SECTION + 12L, 0);

        float gateDistSq = gateDistance >= 0.0f ? gateDistance * gateDistance : -1.0f;
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC, shadowOrigin.fracX());
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC + 4L, shadowOrigin.fracY());
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC + 8L, shadowOrigin.fracZ());
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC + 12L, gateDistSq);

        // Bytes 224..255: mainCamSection + mainCamFrac (w = safeZoneRadiusSq, 0 = bypass off)
        CameraSection mainOrigin = mainPose != null ? CameraSection.of(mainPose) : shadowOrigin;
        ubo.set(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION, mainOrigin.x());
        ubo.set(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION + 4L, mainOrigin.y());
        ubo.set(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION + 8L, mainOrigin.z());
        ubo.set(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION + 12L, silhouetteCount);

        float safeZoneSq = mainPose != null && effective.hasSafeZone()
                ? effective.safeZoneRadius() * effective.safeZoneRadius() : 0.0f;
        // A tiny armed radius squares below the float range; the packed
        // zero would read as bypass-off while the CPU predicate still
        // keeps the section containing the player, so floor the square
        // at the smallest positive float.
        if (safeZoneSq == 0.0f && mainPose != null && effective.hasSafeZone()) {
            safeZoneSq = Float.MIN_VALUE;
        }
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC, mainOrigin.fracX());
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC + 4L, mainOrigin.fracY());
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC + 8L, mainOrigin.fracZ());
        ubo.set(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC + 12L, safeZoneSq);

        Packed packed = PACKED_SCRATCH.get();
        packed.set(faceKeepMask(shadowPose));
        return packed;
    }

    /** Keeps faces whose outward normal opposes the shadow pose's forward direction. */
    static int faceKeepMask(CameraPose shadowPose) {
        double yaw = Math.IEEEremainder(shadowPose.yawDegrees(), 360.0);
        double pitch = Math.IEEEremainder(shadowPose.pitchDegrees(), 360.0);
        // Preserve exact zeros at cardinal angles, where these faces have zero projected area.
        double cosPitch = Math.abs(pitch) == 90.0 ? 0.0 : Math.cos(Math.toRadians(pitch));
        double dirX = Math.abs(yaw) == 180.0 ? 0.0 : -Math.sin(Math.toRadians(yaw)) * cosPitch;
        double dirY = Math.abs(pitch) == 180.0 ? 0.0 : -Math.sin(Math.toRadians(pitch));
        double dirZ = Math.abs(yaw) == 90.0 ? 0.0 : Math.cos(Math.toRadians(yaw)) * cosPitch;
        return (dirX < 0.0 ? 1 : 0) | (dirX > 0.0 ? 2 : 0)
                | (dirY < 0.0 ? 4 : 0) | (dirY > 0.0 ? 8 : 0)
                | (dirZ < 0.0 ? 16 : 0) | (dirZ > 0.0 ? 32 : 0);
    }

    /** Mirrors the compute shader's SOLID axis emission, in slab order. */
    static List<AxisRun> evaluateFaceRuns(int keepMask, int[] faceCounts, int axisBase) {
        List<AxisRun> runs = new ArrayList<>(3);
        int cursor = axisBase;
        int runStart = axisBase;
        int runQuads = 0;
        for (int face = 0; face < 6; face++) {
            int quads = faceCounts[face];
            if (quads == 0) {
                continue;
            }
            if ((keepMask & (1 << face)) != 0) {
                if (runQuads == 0) {
                    runStart = cursor;
                }
                runQuads += quads;
            } else if (runQuads > 0) {
                runs.add(new AxisRun(runStart, runQuads));
                runQuads = 0;
            }
            cursor += quads;
        }
        if (runQuads > 0) {
            runs.add(new AxisRun(runStart, runQuads));
        }
        return runs;
    }

    /**
     * Pure-Java float32 mirror of {@link Lane1Shaders#SHADOW_CULL_COMPUTE}'s visibility test
     * reading the packed {@code std140} UBO segment directly, for equivalence verification.
     */
    static boolean evaluatePacked(MemorySegment ubo, SectionDesc desc) {
        int sCamX = ubo.get(ValueLayout.JAVA_INT, OFFSET_SHADOW_CAM_SECTION);
        int sCamY = ubo.get(ValueLayout.JAVA_INT, OFFSET_SHADOW_CAM_SECTION + 4L);
        int sCamZ = ubo.get(ValueLayout.JAVA_INT, OFFSET_SHADOW_CAM_SECTION + 8L);
        float sFracX = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC);
        float sFracY = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC + 4L);
        float sFracZ = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC + 8L);
        float gateDistSq = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_SHADOW_CAM_FRAC + 12L);

        float mnX = (desc.sectionX() - sCamX) * 16.0f - sFracX;
        float mnY = (desc.sectionY() - sCamY) * 16.0f - sFracY;
        float mnZ = (desc.sectionZ() - sCamZ) * 16.0f - sFracZ;
        float mxX = mnX + 16.0f;
        float mxY = mnY + 16.0f;
        float mxZ = mnZ + 16.0f;

        int mCamX = ubo.get(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION);
        int mCamY = ubo.get(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION + 4L);
        int mCamZ = ubo.get(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION + 8L);
        float mFracX = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC);
        float mFracY = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC + 4L);
        float mFracZ = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC + 8L);
        float safeZoneSq = ubo.get(ValueLayout.JAVA_FLOAT, OFFSET_MAIN_CAM_FRAC + 12L);

        float mMinX = (desc.sectionX() - mCamX) * 16.0f - mFracX;
        float mMinY = (desc.sectionY() - mCamY) * 16.0f - mFracY;
        float mMinZ = (desc.sectionZ() - mCamZ) * 16.0f - mFracZ;

        // The unified predicate: gate AND (safeZone OR (shadowPlanes AND
        // sweptMainPlanes)). The gate (shadowDistanceRenderMul) measures
        // from the main camera, not the retreated shadow camera; with no
        // main view pack() stored the shadow origin in the main fields, so
        // this degrades to the shadow origin exactly as the shader does.
        if (gateDistSq >= 0.0f) {
            float cx = mMinX + 8.0f;
            float cy = mMinY + 8.0f;
            float cz = mMinZ + 8.0f;
            if (cx * cx + cy * cy + cz * cz > gateDistSq) {
                return false;
            }
        }

        if (safeZoneSq > 0.0f) {
            float dvX = Math.max(0.0f, Math.max(mMinX, -(mMinX + 16.0f)));
            float dvY = Math.max(0.0f, Math.max(mMinY, -(mMinY + 16.0f)));
            float dvZ = Math.max(0.0f, Math.max(mMinZ, -(mMinZ + 16.0f)));
            if (dvX * dvX + dvY * dvY + dvZ * dvZ <= safeZoneSq) {
                return true;
            }
        }
        if (!planesVisible(ubo, OFFSET_SHADOW_PLANES, FrustumPlanes.PLANE_COUNT, mnX, mnY, mnZ, mxX, mxY, mxZ)) {
            return false;
        }
        if (!planesVisible(ubo, OFFSET_SWEPT_MAIN_PLANES, FrustumPlanes.PLANE_COUNT,
                mMinX, mMinY, mMinZ, mMinX + 16.0f, mMinY + 16.0f, mMinZ + 16.0f)) {
            return false;
        }
        int silhouetteCount = ubo.get(ValueLayout.JAVA_INT, OFFSET_MAIN_CAM_SECTION + 12L);
        return planesVisible(ubo, OFFSET_SILHOUETTE_PLANES, silhouetteCount,
                mMinX, mMinY, mMinZ, mMinX + 16.0f, mMinY + 16.0f, mMinZ + 16.0f);
    }

    private static boolean planesVisible(MemorySegment ubo, long planesOffset, int planeCount,
                                         float mnX, float mnY, float mnZ,
                                         float mxX, float mxY, float mxZ) {
        for (int p = 0; p < planeCount; p++) {
            long base = planesOffset + p * 16L;
            float a = ubo.get(ValueLayout.JAVA_FLOAT, base);
            float b = ubo.get(ValueLayout.JAVA_FLOAT, base + 4L);
            float c = ubo.get(ValueLayout.JAVA_FLOAT, base + 8L);
            float w = ubo.get(ValueLayout.JAVA_FLOAT, base + 12L);
            float px = a >= 0.0f ? mxX : mnX;
            float py = b >= 0.0f ? mxY : mnY;
            float pz = c >= 0.0f ? mxZ : mnZ;
            if (a * px + b * py + c * pz + w < 0.0f) {
                return false;
            }
        }
        return true;
    }
}
