/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.shader.NonTerrainPackTarget;

import java.util.List;
import java.util.Optional;

/**
 * Everything the pack executor cannot know on its own, supplied per frame by the frame's
 * owner (the frame coordinator in the integrated tree, the standalone leg driver in the
 * executor's own verification): cameras, the present target, the weather facts, the
 * non-terrain lane's draw windows and the texture names that live outside the plan
 * (block atlas, lightmap, noise).
 */
public interface PackFrameEnvironment {

    /**
     * One block entity the terrain driver gathered inside the shadow frustum (gap G-7).
     * A mutable carrier with the record's accessor shape and value equality, like
     * {@code LightGridBuilder.PointLight} (#1822 next33): the executor's shadow gather
     * re-arms the slots of its reused scratch list through {@link #set} instead of
     * allocating one record per gathered entity per gather, because the only consumer
     * ({@code PackLane2Windows.drawShadow}) reads the gathered list's size
     * synchronously and retains no element - and the no-op {@code Lane2Windows.NONE}
     * ignores the list entirely. Callers must not retain an instance obtained from a
     * reused slot. The public constructor still allocates a standalone instance, for
     * tests and oracles that hold values side by side.
     */
    final class ShadowBlockEntity {
        private int blockX;
        private int blockY;
        private int blockZ;
        private int blockEntityTypeId;

        public ShadowBlockEntity(int blockX, int blockY, int blockZ, int blockEntityTypeId) {
            set(blockX, blockY, blockZ, blockEntityTypeId);
        }

        public void set(int blockX, int blockY, int blockZ, int blockEntityTypeId) {
            this.blockX = blockX;
            this.blockY = blockY;
            this.blockZ = blockZ;
            this.blockEntityTypeId = blockEntityTypeId;
        }

        public int blockX() { return this.blockX; }
        public int blockY() { return this.blockY; }
        public int blockZ() { return this.blockZ; }
        public int blockEntityTypeId() { return this.blockEntityTypeId; }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ShadowBlockEntity that)) {
                return false;
            }
            return this.blockX == that.blockX && this.blockY == that.blockY
                    && this.blockZ == that.blockZ
                    && this.blockEntityTypeId == that.blockEntityTypeId;
        }

        @Override
        public int hashCode() {
            int h = this.blockX;
            h = 31 * h + this.blockY;
            h = 31 * h + this.blockZ;
            h = 31 * h + this.blockEntityTypeId;
            return h;
        }

        @Override
        public String toString() {
            return "ShadowBlockEntity[blockX=" + this.blockX + ", blockY=" + this.blockY
                    + ", blockZ=" + this.blockZ
                    + ", blockEntityTypeId=" + this.blockEntityTypeId + "]";
        }
    }

    /** A texture resolved outside the plan: everything a combined-sampler write needs. */
    record ResolvedTexture(long imageView, long sampler) {
    }

    /**
     * The spellings of the block atlas across the transform pipeline (diagnosis
     * T0-5a/5b): packs declare it {@code texture}, {@code gtexture} or {@code tex};
     * the pre-parse rename produces {@code iris_texture_var}; the alias deduplicator
     * folds every spelling to {@code tex} in the final program, but the environment
     * answers all of them so no pipeline stage's spelling falls to the fallback.
     */
    static boolean isAtlasTextureName(String name) {
        return org.soutalab.facet.core.shader.PackImageNames.isAtlasName(name);
    }

    /** The lightmap's only spelling. */
    static boolean isLightmapTextureName(String name) {
        return "lightmap".equals(name);
    }

    /** The block atlas's PBR normal-map companion (the pack grammar's only spelling). */
    static boolean isNormalsTextureName(String name) {
        return "normals".equals(name);
    }

    /** The block atlas's PBR specular-map companion (the pack grammar's only spelling). */
    static boolean isSpecularTextureName(String name) {
        return "specular".equals(name);
    }

    /**
     * Resolves one outside-plan texture name against the frame's atlas and lightmap
     * (either may be {@code null} when the backend has no mirror yet): the seat the
     * frame feeder's {@link #texture(String)} delegates to. The three-argument form
     * answers without the atlas's PBR companions (their seats stay empty); the frame
     * feeder uses the five-argument form.
     */
    static Optional<ResolvedTexture> resolveOutsidePlan(
            String name, ResolvedTexture atlas, ResolvedTexture lightmap) {
        return resolveOutsidePlan(name, atlas, lightmap, null, null);
    }

    /**
     * The full outside-plan answer, with the block atlas's PBR companions: a pack's
     * {@code normals} / {@code specular} samplers resolve to the companion textures
     * composed from the atlas sprites' {@code _n} / {@code _s} resources when the supply
     * exists, and stay empty - the executor's constant defaults - when it does not.
     */
    static Optional<ResolvedTexture> resolveOutsidePlan(
            String name, ResolvedTexture atlas, ResolvedTexture lightmap,
            ResolvedTexture normals, ResolvedTexture specular) {
        return Optional.ofNullable(
                resolveOutsidePlanOrNull(name, atlas, lightmap, normals, specular));
    }

    /**
     * The allocation-free form of {@link #resolveOutsidePlan(String, ResolvedTexture,
     * ResolvedTexture, ResolvedTexture, ResolvedTexture)} (#1822 next19, census #33):
     * {@code Optional.ofNullable} paid one Optional wrapper per present texture on
     * every call, and the executor's per-frame texture paths call this several times
     * per frame. Returns the resolved texture or {@code null}; the Optional form
     * stays for API compatibility and delegates here.
     */
    static ResolvedTexture resolveOutsidePlanOrNull(
            String name, ResolvedTexture atlas, ResolvedTexture lightmap,
            ResolvedTexture normals, ResolvedTexture specular) {
        if (name == null) {
            return null;
        }
        if (isAtlasTextureName(name)) {
            return atlas;
        }
        if (isLightmapTextureName(name)) {
            return lightmap;
        }
        if (isNormalsTextureName(name)) {
            return normals;
        }
        if (isSpecularTextureName(name)) {
            return specular;
        }
        return null;
    }

    /**
     * The non-terrain lane's draw windows inside a pack stage. The executor brackets each
     * window in its own dynamic-rendering scope over the stage's targets with LOAD semantics;
     * implementations record their draws into {@code cmd} against {@code target}.
     */
    interface Lane2Windows {

        /**
         * Block entities (and entity shadows) inside the shadow stage, between CUTOUT and
         * TRANSLUCENT. The window runs in two phases around the executor's shadowtex1
         * snapshot: the opaque phase ({@code translucentPhase == false}) draws the opaque
         * casters, then the executor copies shadowtex0 into shadowtex1 - the snapshot the
         * compiler's contract defines as <em>opaque</em> depth - and the translucent phase
         * draws the translucent casters, whose depth must not reach shadowtex1 (BH10-3).
         * The gathered block entities are reported on the opaque phase's call.
         */
        void drawShadow(VkCommandBuffer cmd, NonTerrainPackTarget target,
                        List<ShadowBlockEntity> blockEntities, boolean translucentPhase);

        /**
         * Accounts for this frame's shadow-eligible capture inputs when the S-4 shadow
         * map cache reuses the previous shadow map and skips the shadow pass outright.
         */
        default void skipShadowForCacheReuse() {
        }

        /**
         * Whether this frame has any translucent shadow casters that will actually emit
         * draws in the translucent shadow phase ({@code translucentPhase == true}).
         * Defaults to {@code true} so stubs keep the full shadow snapshot path.
         */
        default boolean hasTranslucentShadowDraws() {
            return true;
        }

        /**
         * Accounts for any translucent shadow inputs skipped by directive or distance
         * culling when the translucent shadow phase is elided because zero translucent
         * draws would be emitted (PR-A).
         */
        default void consumeSkippedTranslucentShadowDraws() {
        }

        /**
         * Accounts for one gbuffer half's captured main inputs when the pack's
         * {@code skipAllRendering} directive suppresses the half's draw windows:
         * the opaque half ({@code translucent == false}) settles the sky and
         * entity inputs, the translucent half the tail inputs, each as skipped
         * under the directive's own reason, so the frame's ledger accounting
         * stays exact while nothing draws.
         */
        default void consumeSkippedMainDraws(boolean translucent) {
        }

        /**
         * Accounts for this frame's captured hand inputs when
         * {@code skipAllRendering} suppresses the hand stage: the hand inputs
         * are settled as skipped under the directive's own reason, like the
         * gbuffer halves' inputs in {@link #consumeSkippedMainDraws}.
         */
        default void consumeSkippedHandDraws() {
        }

        /**
         * The sky inside the gbuffer stage, ahead of every terrain kind (the opaque side,
         * before TRANSLUCENT): the seat the Sol ruling (SOL-LANE2WINDOWS-RULING-2026-11-29)
         * found empty - sky programs compiled but nothing emitted sky geometry into them.
         * Captured sky draws map to {@code gbuffers_skybasic} (untextured: dome, horizon)
         * and {@code gbuffers_skytextured} (sun, moon, stars).
         */
        void drawMainSky(VkCommandBuffer cmd, NonTerrainPackTarget target);

        /** Entities and block entities inside the gbuffer stage, between CUTOUT and TRANSLUCENT. */
        void drawMainEntities(VkCommandBuffer cmd, NonTerrainPackTarget target);

        /**
         * Particles, weather, clouds and translucent entities inside the gbuffer stage,
         * after TRANSLUCENT. The {@code depthtex2} snapshot is taken at the opaque
         * boundary ahead of this window, so none of the tail enters it. The hand
         * is not part of this window either: it draws in {@link #drawMainHand},
         * likewise after the snapshot (EXE-04).
         */
        void drawMainTranslucentTail(VkCommandBuffer cmd, NonTerrainPackTarget target);

        /**
         * The hand, in its own stage after the {@code depthtex0 -> depthtex2} snapshot
         * (taken at the opaque boundary, ahead of the deferred passes, the translucent
         * half and this stage) and ahead of the composite passes: Iris defines
         * {@code depthtex2} as the scene depth before the hand is drawn (EXE-04).
         */
        void drawMainHand(VkCommandBuffer cmd, NonTerrainPackTarget target);

        /**
         * Whether this frame's capture contains at least one hand input
         * (R-333 Plan D: gates the optional depth-only hand echo into depthtex1).
         */
        default boolean hasMainHandInputs() {
            return false;
        }

        /**
         * Replays the hand inputs into a depth-only target (R-333 Plan D:
         * echoes hand depth into {@code depthtex1} without touching color
         * targets or double-consuming capture ledger entries).
         */
        default void drawMainHandDepthOnly(VkCommandBuffer cmd, NonTerrainPackTarget target) {
        }

        Lane2Windows NONE = new Lane2Windows() {
            @Override
            public void drawShadow(VkCommandBuffer cmd, NonTerrainPackTarget target,
                                   List<ShadowBlockEntity> blockEntities, boolean translucentPhase) {
            }

            @Override
            public void drawMainSky(VkCommandBuffer cmd, NonTerrainPackTarget target) {
            }

            @Override
            public void drawMainEntities(VkCommandBuffer cmd, NonTerrainPackTarget target) {
            }

            @Override
            public void drawMainTranslucentTail(VkCommandBuffer cmd, NonTerrainPackTarget target) {
            }

            @Override
            public void drawMainHand(VkCommandBuffer cmd, NonTerrainPackTarget target) {
            }
        };
    }

    CameraPose mainCamera();

    FrustumPlanes mainFrustum();

    CameraPose shadowCamera();

    FrustumPlanes shadowFrustum();

    float shadowDistance();

    /**
     * The swapchain attachments the final pass renders into, or {@code null} when this frame
     * has no present target - the executor then skips the final pass (and only it).
     */
    ActiveRenderTargets swapchainTargets();

    /**
     * Whether {@link #swapchainTargets()} is the borrowed present image, so the final pass must draw it in
     * display order (see {@link org.soutalab.facet.vulkan.PresentFlip}). The direction belongs to the target:
     * a live environment answers for the frame being recorded, and a snapshot keeps the answer it was taken
     * with, because the pack worker can still be recording after the frame's borrow has been handed back.
     */
    default boolean swapchainTargetsFlipped() {
        return org.soutalab.facet.vulkan.FrameCoordinator.mainTargetFlipLatchedAny();
    }

    PackWeatherFeed.WeatherState weather();

    Lane2Windows lane2();

    /** Resolves a pack texture name that is not a plan render target. */
    Optional<ResolvedTexture> texture(String name);

    /**
     * The allocation-free form of {@link #texture(String)} for the executor's
     * per-frame paths (#1822 next19): returns the resolved texture or
     * {@code null} without an Optional wrapper. The default delegates to
     * {@link #texture(String)}; implementations that hold the supplies as
     * fields (the per-frame snapshot) override it to answer directly.
     */
    default ResolvedTexture textureOrNull(String name) {
        return texture(name).orElse(null);
    }
}
