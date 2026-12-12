package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PACK-TOGGLES-WIRE-FIX-2026-12-01: the window-side consumption of the pack
 * toggles that live in the Lane 2 windows and their forge-side seats.
 *
 * <ul>
 *   <li><b>particles.ordering</b> - the tail/entity window predicates must
 *       stay complementary under every ordering: BEFORE moves particle inputs
 *       to the entity window (ahead of the translucent terrain), AFTER and
 *       MIXED keep them in the tail. A particle consumed by both windows (or
 *       neither) breaks the ledger's exactly-once rule. Pinned behaviourally
 *       on the predicates below.</li>
 *   <li><b>clouds=off</b> - the tail window consumes captured CLOUD inputs as
 *       skipped under DISABLED_BY_DIRECTIVE instead of drawing them (the
 *       game-side half of the toggle is the GameSettings override mixin).</li>
 *   <li><b>shadowPlayer</b> - the shadow window gates the capture-stamped
 *       player casters on the plan's renderPlayer flag.</li>
 *   <li><b>vignette / underwaterOverlay / clouds</b> - the forge-side gates
 *       read the active pack's directives through ShaderPackAccess at their
 *       vanilla seats.</li>
 * </ul>
 *
 * The window bodies and mixin seats sit inside Vulkan recording and the
 * game's own classes, so their shape is pinned at the source seams, in the
 * idiom of {@link PackLane2WindowUniformContractTest}. Those pins are the
 * structural seats per AGENTS.md (issue #451); the window predicates
 * themselves are executed exhaustively below.
 */
class PackToggleWindowContractTest {

    private static Lane2CaptureLedger.Input input(Lane2CaptureLedger.InputKind kind,
                                                  boolean translucent) {
        return new Lane2CaptureLedger.Input(1L, kind, translucent, true, 0, 4, 0, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, false);
    }

    // ------------------------------------------------------- particles.ordering

    @Test
    void beforeOrderingMovesParticlesOutOfTheTail() {
        for (boolean translucent : new boolean[]{false, true}) {
            Lane2CaptureLedger.Input particle =
                    input(Lane2CaptureLedger.InputKind.PARTICLE, translucent);
            assertFalse(PackLane2Windows.isTailInput(particle, ParticleRenderingSettings.BEFORE),
                    "BEFORE particles leave the tail (translucent=" + translucent + ")");
            assertTrue(PackLane2Windows.isTailInput(particle, ParticleRenderingSettings.AFTER),
                    "AFTER particles stay in the tail (translucent=" + translucent + ")");
            assertTrue(PackLane2Windows.isTailInput(particle, ParticleRenderingSettings.MIXED),
                    "MIXED particles stay in the tail (translucent=" + translucent + ")");
        }
    }

    @Test
    void orderingLeavesEveryOtherKindsTailMembershipAlone() {
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            if (kind == Lane2CaptureLedger.InputKind.PARTICLE) {
                continue;
            }
            for (boolean translucent : new boolean[]{false, true}) {
                Lane2CaptureLedger.Input input = input(kind, translucent);
                for (ParticleRenderingSettings ordering : ParticleRenderingSettings.values()) {
                    assertTrue(PackLane2Windows.isTailInput(input, ordering)
                                    == PackLane2Windows.isTailInput(input),
                            kind + " tail membership must not depend on the particle ordering");
                }
            }
        }
    }


    @Test
    void tailMembershipMatchesItsOracleForEveryInputShape() {
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            for (boolean translucent : new boolean[]{false, true}) {
                for (boolean shadowOnly : new boolean[]{false, true}) {
                    Lane2CaptureLedger.Input input = new Lane2CaptureLedger.Input(1L, kind,
                            translucent, true, 0, 4, 0, 0, true,
                            Lane2CaptureLedger.SkySubStage.NONE, shadowOnly);
                    for (ParticleRenderingSettings ordering : ParticleRenderingSettings.values()) {
                        boolean expected = !shadowOnly
                                && kind != Lane2CaptureLedger.InputKind.HAND
                                && !(ordering == ParticleRenderingSettings.BEFORE
                                        && kind == Lane2CaptureLedger.InputKind.PARTICLE)
                                && (input.window() == Lane2CaptureLedger.Window.TRANSLUCENT_TAIL
                                        || (input.window() == Lane2CaptureLedger.Window.ENTITIES
                                                && translucent));
                        assertTrue(expected == PackLane2Windows.isTailInput(input, ordering),
                                kind + " translucent=" + translucent + " shadowOnly=" + shadowOnly
                                        + " ordering=" + ordering);
                    }
                    assertTrue(PackLane2Windows.isTailInput(input)
                                    == PackLane2Windows.isTailInput(input,
                                            ParticleRenderingSettings.MIXED),
                            "the no-ordering form is the MIXED form");
                    assertTrue(!(PackLane2Windows.isTailInput(input)
                                    && PackLane2Windows.isHandInput(input)),
                            "tail and hand partition with no overlap: " + kind);
                }
            }
        }
    }

    @Test
    void shadowMembershipSplitsExactlyOnTheTranslucencyPhase() {
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            for (boolean translucent : new boolean[]{false, true}) {
                for (boolean shadowOnly : new boolean[]{false, true}) {
                    Lane2CaptureLedger.Input input = new Lane2CaptureLedger.Input(1L, kind,
                            translucent, true, 0, 4, 0, 0, true,
                            Lane2CaptureLedger.SkySubStage.NONE, shadowOnly);
                    for (boolean phase : new boolean[]{false, true}) {
                        boolean expected = (input.castsShadow() || shadowOnly)
                                && translucent == phase;
                        assertTrue(expected == PackLane2Windows.isShadowInput(input, phase),
                                kind + " translucent=" + translucent + " shadowOnly=" + shadowOnly
                                        + " phase=" + phase);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------- source pins

    private static String source(String repoRelative) throws IOException {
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static final String WINDOWS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackLane2Windows.java";
    private static final String EXECUTOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java";

    @Test
    void executorBindsTheFullTogglePolicyIntoTheWindows() throws IOException {
        String executor = source(EXECUTOR);
        assertTrue(executor.contains(
                        "windows.bind(this, slot, env, shadowEntities, shadowBlockEntities, shadowPlayer,"),
                "the executor hands the plan's shadowPlayer flag to the windows");
        assertTrue(executor.contains("directives.getCloudSetting()"),
                "the executor reads the pack's cloud setting for the window policy");
        assertTrue(executor.contains("directives.getParticleRenderingSettings()"),
                "the executor reads the pack's particle ordering for the window policy");
        assertTrue(executor.contains("terrainDriver.prepareShadowCulling(shadowPass.culling())"),
                "the executor installs the plan's shadow culling on the terrain driver");
        assertTrue(executor.contains("gatherShadowBlockEntities(env.shadowFrustum()"),
                "the block-entity gather always walks the shadow frustum under the unified pass");
    }

    @Test
    void shadowWindowGatesThePlayerCasterOnShadowPlayer() throws IOException {
        String windows = source(WINDOWS);
        assertTrue(windows.contains("if (!shadowRenderPlayer)"),
                "the player caster is disabled unless the pack's shadowPlayer allows it");
        // Zero-copy read migration (ffstep4-consumers-1208): the gate reads
        // the player stamp through the session's view, which answers from
        // the capture ring or the payload without materializing either.
        assertTrue(windows.contains("session.inputPlayer(input.id())"),
                "the gate reads the capture's own player stamp");
    }

    @Test
    void tailWindowSkipsCloudsWhenThePackTurnedThemOff() throws IOException {
        String windows = source(WINDOWS);
        assertTrue(windows.contains(
                        "cloudsOff && input.kind() == Lane2CaptureLedger.InputKind.CLOUD"),
                "clouds=off reaches the tail window's cloud inputs");
        assertTrue(windows.contains("consumeSkippedMain(input.id(),"),
                "a suppressed cloud is consumed as skipped, never silently dropped");
    }

    @Test
    void captureStampsThePlayerAtBothCaptureSeats() throws IOException {
        String recorder = source(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("facet$currentEntityIsPlayer()"),
                "the immediate capture stamps the open player bracket");
        String replay = source(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java");
        assertTrue(replay.contains("b.facet$currentEntityIsPlayer()"),
                "the model capture stamps the same bracket");
    }

    @Test
    void forgeSeatsReadTheActivePacksDirectives() throws IOException {
        String vignette = source("forge122/src/main/java/org/soutalab/facet/forge/"
                + "mixin/features/options/MixinGuiIngameForge.java");
        assertTrue(vignette.contains("ShaderPackAccess.activePackDirectives()"),
                "the vignette gate reads the active pack's directives");
        assertTrue(vignette.contains("directives.vignette()"),
                "the vignette gate applies the pack's vignette value");

        String overlay = source("forge122/src/main/java/org/soutalab/facet/forge/"
                + "mixin/features/options/MixinItemRendererUnderwaterOverlay.java");
        assertTrue(overlay.contains("renderWaterOverlayTexture"),
                "the underwater gate sits on the vanilla overlay draw");
        assertTrue(overlay.contains("!directives.underwaterOverlay()"),
                "the underwater gate cancels the draw the pack turned off");

        String clouds = source("forge122/src/main/java/org/soutalab/facet/forge/"
                + "mixin/features/options/MixinGameSettingsClouds.java");
        assertTrue(clouds.contains("shouldRenderClouds"),
                "the clouds override sits on the game's own cloud decision read");
        assertTrue(clouds.contains("directives.getCloudSetting()"),
                "the clouds override applies the pack's cloud setting");

        String access = source(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/ShaderPackAccess.java");
        assertTrue(access.contains("activePackDirectives()"),
                "the directive bridge the gates read exists");

        String entitySeat = source("forge122/src/main/java/org/soutalab/facet/forge/"
                + "mixin/core/RenderManagerEntityIdMixin.java");
        assertTrue(entitySeat.contains("pushCurrentEntityPlayer()"),
                "the entity render seat opens the player bracket for the local player");
        assertTrue(entitySeat.contains("Minecraft.getMinecraft().player"),
                "the player is identified as the local player entity, not by pack-space id");
    }
}
