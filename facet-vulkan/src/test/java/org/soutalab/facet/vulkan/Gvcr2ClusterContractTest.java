package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL13;
import org.soutalab.facet.glcompat.GLSMCurrentAttribs;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the #1130 GVCR2 cluster and surrounding #1541/#1542 seats.
 */
class Gvcr2ClusterContractTest {

    @AfterEach
    void restoreBackend() {
        FacetBackends.install(null);
    }

    @Test
    void directGlsmLightmapSetterForwardsToBackend() {
        float[] captured = {Float.NaN, Float.NaN};
        AtomicInteger calls = new AtomicInteger();
        FacetBackend proxy = (FacetBackend) Proxy.newProxyInstance(
                FacetBackend.class.getClassLoader(),
                new Class<?>[] { FacetBackend.class },
                (p, method, args) -> {
                    if ("setLightmapCoords".equals(method.getName()) && args != null && args.length == 2) {
                        captured[0] = (Float) args[0];
                        captured[1] = (Float) args[1];
                        calls.incrementAndGet();
                        return null;
                    }
                    return null;
                });
        FacetBackends.install(proxy);

        GLSMCurrentAttribs.setLightmapTextureCoords(GL13.GL_TEXTURE0, 12.0f, 34.0f);
        assertEquals(0, calls.get(), "unit 0 must not forward as lightmap coordinates");

        GLSMCurrentAttribs.setLightmapTextureCoords(GL13.GL_TEXTURE1, 240.0f, 240.0f);
        assertEquals(1, calls.get(), "unit 1 must forward lightmap coordinates to the active backend");
        assertEquals(240.0f, captured[0]);
        assertEquals(240.0f, captured[1]);
    }

    @Test
    void lane2RecorderSplitsGroupsOnLightmapCoordChange() throws Exception {
        Path recorderPath = Path.of("src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        String recorder = Files.readString(recorderPath);
        int fastSplit = recorder.indexOf("this.groupChange.facet$lightmapCoordsMoved(");
        assertTrue(fastSplit > 0, "Lane2ImmediateRecorder must check facet$lightmapCoordsMoved");
        int secondSplit = recorder.indexOf("this.groupChange.facet$lightmapCoordsMoved(", fastSplit + 1);
        assertTrue(secondSplit > fastSplit,
                "both fast-merge and slow-path group predicates must split on lightmap coordinate change");
    }

    @Test
    void packExecutorSyncsPackDepthBeforeHeldLane3Overlay() throws Exception {
        Path execPath = Path.of("src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        String exec = Files.readString(execPath);
        assertTrue(exec.contains("FrameCoordinator.hasHeldLane3EntriesAny()"),
                "PackFrameExecutor must gate main depth sync on held Lane 3 entries");
        assertTrue(exec.contains("syncPackDepthToMainForLane3Overlay(cmd, swapchain)"),
                "PackFrameExecutor must sync depthtex0 into main depth before settle");
    }

    @Test
    void hudControllerKeepsHudLiveWhileRidingAndHandExitRestoresState() throws Exception {
        Path hudPath = Path.of("../forge122/src/main/java/org/soutalab/facet/forge/hud/HudCacheController.java");
        String hud = Files.readString(hudPath);
        assertTrue(hud.contains("ridingEntity != null"),
                "HudCacheController must bypass cache suppression while riding");
        assertTrue(hud.contains("f.ridingEntityId"),
                "HudCacheController must populate VanillaHudFingerprint.Fields.ridingEntityId");

        Path erPath = Path.of("../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java");
        String er = Files.readString(erPath);
        assertTrue(er.contains("facet$restoreHandExitState()"),
                "EntityRendererMixin must restore canonical post-hand GL state at renderHand return");
    }
}
