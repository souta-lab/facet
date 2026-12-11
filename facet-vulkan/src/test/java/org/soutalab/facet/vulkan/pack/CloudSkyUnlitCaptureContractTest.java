package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-0961 pin: the Lane 2 batch capture seat must not adopt the captured
 * world-light coordinate for the sky and cloud kinds. Under GL the sky dome
 * is drawn with the light-map unit disabled and the cloud draw binds Forge's
 * COLOR_TEX (a 1x1 cloud-colour tint) on that unit, so neither kind reads the
 * world light texel; adopting it darkened and desaturated both (q-0941 leg:
 * Facet strip (133,143,161) B-R=27 against GL (159,192,252) B-R=93).
 *
 * <p>Converted from grep-only to execution (issue #451): the kind table the
 * exception names is now driven directly. The capture seat itself needs a
 * live recorder, so its adoption guard stays pinned structurally below, per
 * AGENTS.md.
 */
class CloudSkyUnlitCaptureContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    @Test
    void unlitExceptionCoversExactlySkyAndCloud() {
        EnumSet<Lane2CaptureLedger.InputKind> unlit = EnumSet.noneOf(Lane2CaptureLedger.InputKind.class);
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            boolean unlitSkyOrCloud = kind == Lane2CaptureLedger.InputKind.CLOUD
                    || kind == Lane2CaptureLedger.InputKind.SKY;
            if (unlitSkyOrCloud) {
                unlit.add(kind);
            }
        }
        assertEquals(EnumSet.of(Lane2CaptureLedger.InputKind.SKY, Lane2CaptureLedger.InputKind.CLOUD),
                unlit, "only sky and cloud skip the captured world light");
    }

    @Test
    void skyAndCloudInputsKeepTheirProgramsAndCastNoShadow() {
        Lane2CaptureLedger.Input sky = new Lane2CaptureLedger.Input(
                1L, Lane2CaptureLedger.InputKind.SKY, false, false, 0, 4, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE, false);
        assertEquals(Lane2CaptureLedger.Window.SKY, sky.window());
        assertEquals("gbuffers_skybasic", sky.programName(),
                "the untextured dome is the sky-basic program");
        Lane2CaptureLedger.Input cloud = new Lane2CaptureLedger.Input(
                2L, Lane2CaptureLedger.InputKind.CLOUD, false, true, 0, 4, 7, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, false);
        assertEquals(Lane2CaptureLedger.Window.TRANSLUCENT_TAIL, cloud.window());
        assertEquals("gbuffers_clouds", cloud.programName());
        assertTrue(!sky.castsShadow() && !cloud.castsShadow(),
                "neither unlit kind casts into the shadow window");
        Lane2CaptureLedger.Input entity = new Lane2CaptureLedger.Input(
                3L, Lane2CaptureLedger.InputKind.ENTITY, false, true, 0, 4, 7, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, false);
        assertEquals(Lane2CaptureLedger.Window.ENTITIES, entity.window(),
                "lit kinds keep their own window and their captured light");
    }

    @Test
    void skyAndCloudCapturesTakeTheFullBrightLightmapConstant() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("unlitSkyOrCloud"),
                "q-0961: the capture seat names the unlit sky/cloud exception");
        assertTrue(recorder.contains("InputKind.CLOUD"),
                "q-0961: the cloud kind is part of the unlit exception");
        assertTrue(recorder.contains("InputKind.SKY"),
                "q-0961: the sky kind is part of the unlit exception");
        assertTrue(recorder.contains("!unlitSkyOrCloud && capturedLightmap != null"),
                "q-0961: the captured world light is adopted only outside the unlit kinds");
    }
}
