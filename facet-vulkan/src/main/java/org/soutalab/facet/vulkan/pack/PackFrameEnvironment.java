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

    /** One block entity the terrain driver gathered inside the shadow frustum (gap G-7). */
    record ShadowBlockEntity(int blockX, int blockY, int blockZ, int blockEntityTypeId) {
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
        if (name == null) {
            return Optional.empty();
        }
        if (isAtlasTextureName(name)) {
            return Optional.ofNullable(atlas);
        }
        if (isLightmapTextureName(name)) {
            return Optional.ofNullable(lightmap);
        }
        if (isNormalsTextureName(name)) {
            return Optional.ofNullable(normals);
        }
        if (isSpecularTextureName(name)) {
            return Optional.ofNullable(specular);
        }
        return Optional.empty();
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
         * Notes that this frame sampled the previous frame's shadow map instead of
         * redrawing it (#429-9's cadence). The window draws nothing; its captured shadow
         * casters are consumed under {@code SkipReason.SHADOW_MAP_REUSED} so the frame's
         * capture ledger stays complete and the census tells the reuse story.
         */
        default void noteShadowReuse() {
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

    PackWeatherFeed.WeatherState weather();

    Lane2Windows lane2();

    /** Resolves a pack texture name that is not a plan render target. */
    Optional<ResolvedTexture> texture(String name);
}
