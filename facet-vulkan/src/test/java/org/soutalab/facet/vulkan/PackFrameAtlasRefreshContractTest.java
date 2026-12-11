package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ATLAS-01 (R-190): the pack environment's atlas answer
 * ({@link VulkanBackendAdapter#facet$packAtlasTexture()}) read a mirror whose
 * only refresh seat was the Lane 1 layer entry, and the pack window suppresses
 * that entry for the whole pack session. A pack active from the first frame
 * therefore never established the mirror (condition A: the field's initial
 * null was permanent), and a mirror nulled mid-session by
 * {@code onGlTextureReallocated} was never re-established (condition B) - the
 * environment answered null for the rest of the session and every atlas
 * sample fell back to the 1x1 white texture.
 * <p>
 * The fix seats the refresh at the pack frame's own opening,
 * {@link VulkanBackendAdapter#facet$beginPackFrame()}: the one call that runs
 * ahead of the feeder's capture on every pack frame. The pins below hold the
 * three halves of the contract: the refresh actually runs at that seat (the
 * behavioural half - with no atlas or lightmap name installed, a refresh is
 * observable only as the two mirrors' cadence countdowns ticking), the
 * refresh runs after the frame opens, and the refresh it reaches
 * re-establishes a null mirror rather than cadence-skipping it (the
 * establishment guard reads the field for null, and the reallocation seat
 * zeroes the cadence countdown as it nulls the field, so the next frame's
 * refresh is never blocked by the 400-frame cadence).
 * <p>
 * Conversion (#451): the refresh cadence is executed at its zero boundary
 * below as well as mid-countdown. The remaining source pins cover the
 * device-bound establishment seat, whose shape is the contract a CPU gate
 * can reach, per AGENTS.md.
 */
class PackFrameAtlasRefreshContractTest {

    private static final String VULKAN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";

    private static String read(String repoRelative) throws IOException {
        java.nio.file.Path direct = Paths.get(repoRelative);
        java.nio.file.Path path = Files.exists(direct)
                ? direct : Paths.get("..").resolve(repoRelative);
        return Files.readString(path).replace("\r\n", "\n");
    }

    private static void setField(Object target, Class<?> owner, String name, Object value)
            throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void setLong(Object target, Class<?> owner, String name, long value)
            throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.setLong(target, value);
    }

    private static long longField(Object target, Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.getLong(target);
    }

    @AfterEach
    void uninstallIdSources() {
        // Restore the no-source state other tests in this JVM rely on.
        LightmapIdSource.install(null);
        LightmapIdSource.installAtlasId(null);
    }

    /**
     * An adapter whose pack-frame opening sees a frame already recording (the
     * coordinator's open refuses, as it does once any window opened the frame)
     * and a refresh side whose id sources answer "no name": the refresh then
     * runs both mirror passes as pure cadence ticks, which is exactly the
     * observable this test counts.
     */
    private static VulkanBackendAdapter backendWithRecordingFrame(
            Lane2ImmediateRecorder funnel) throws Exception {
        VulkanBackendAdapter backend = TestInstances.allocate(VulkanBackendAdapter.class);
        FrameCoordinator packFrame = TestInstances.allocate(FrameCoordinator.class);
        VulkanCommandBufferState recording = new VulkanCommandBufferState(4244L);
        recording.begin();
        setField(packFrame, FrameCoordinator.class, "commandState", recording);
        setField(funnel, Lane2ImmediateRecorder.class, "frame", packFrame);
        CopyReadSide copyReadSide = new CopyReadSide(null, funnel, null);
        copyReadSide.seatOwner = backend;
        setField(backend, VulkanBackendAdapter.class, "copyReadSide", copyReadSide);
        setField(backend, VulkanBackendAdapter.class, "funnel", funnel);
        return backend;
    }

    private static Lane2ImmediateRecorder funnelWithCadence(long atlas, long lightmap)
            throws Exception {
        Lane2ImmediateRecorder funnel = TestInstances.allocate(Lane2ImmediateRecorder.class);
        setLong(funnel, Lane2ImmediateRecorder.class, "atlasRefreshCountdown", atlas);
        setLong(funnel, Lane2ImmediateRecorder.class, "lightmapRefreshCountdown", lightmap);
        return funnel;
    }

    @Test
    void packFrameOpeningRefreshesTheMirrorsOncePerFrame() throws Exception {
        // No atlas name (0 skips establishment) and no lightmap name: each
        // refresh pass is then exactly one cadence tick per mirror.
        LightmapIdSource.installAtlasId(() -> 0);
        LightmapIdSource.install(() -> -1);
        Lane2ImmediateRecorder funnel = funnelWithCadence(5L, 5L);
        VulkanBackendAdapter backend = backendWithRecordingFrame(funnel);

        backend.facet$beginPackFrame();

        assertEquals(4L, longField(funnel, Lane2ImmediateRecorder.class, "atlasRefreshCountdown"),
                "the pack frame opening must run the atlas mirror's refresh pass");
        assertEquals(4L, longField(funnel, Lane2ImmediateRecorder.class, "lightmapRefreshCountdown"),
                "the pack frame opening must run the lightmap mirror's refresh pass");

        backend.facet$beginPackFrame();

        assertEquals(3L, longField(funnel, Lane2ImmediateRecorder.class, "atlasRefreshCountdown"),
                "each pack frame opening refreshes exactly once");
        assertEquals(3L, longField(funnel, Lane2ImmediateRecorder.class, "lightmapRefreshCountdown"),
                "each pack frame opening refreshes exactly once");
    }

    @Test
    void zeroCadenceStillTicksOncePerPackFrameWithoutNames() throws Exception {
        // The reallocation seat zeroes the countdown; with no names installed
        // the next refresh must still run (and tick past zero, the state the
        // establishment guard reads as due), never cadence-skip or throw.
        LightmapIdSource.installAtlasId(() -> 0);
        LightmapIdSource.install(() -> -1);
        Lane2ImmediateRecorder funnel = funnelWithCadence(0L, 0L);
        VulkanBackendAdapter backend = backendWithRecordingFrame(funnel);

        backend.facet$beginPackFrame();

        assertEquals(-1L, longField(funnel, Lane2ImmediateRecorder.class, "atlasRefreshCountdown"),
                "a zero atlas cadence is due, and the refresh ticks it past zero");
        assertEquals(-1L, longField(funnel, Lane2ImmediateRecorder.class, "lightmapRefreshCountdown"),
                "a zero lightmap cadence is due, and the refresh ticks it past zero");
    }

    @Test
    void refreshRunsAfterTheFrameOpens() throws IOException {
        String adapter = read(VULKAN + "VulkanBackendAdapter.java");
        int seat = adapter.indexOf("public void facet$beginPackFrame()");
        int open = adapter.indexOf("this.funnel.frame.beginPackFrame();", seat);
        int refresh = adapter.indexOf("refreshTextures();", seat);
        assertTrue(seat >= 0 && open > seat, "the pack frame opening delegates to the coordinator");
        assertTrue(refresh > open,
                "the mirror refresh runs after the frame opens, inside the opened frame");
    }

    @Test
    void aNullMirrorReentersEstablishmentOnTheNextRefresh() throws IOException {
        String copyReadSide = read(VULKAN + "CopyReadSide.java");
        assertTrue(copyReadSide.contains(
                        "seatOwner.atlasTexture == null || atlasId != funnel.atlasGlId"),
                "the atlas establishment guard reads the mirror field for null, so a mirror "
                        + "nulled by a reallocation (or never established) re-enters "
                        + "establishment on the next refresh instead of cadence-skipping");
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        int nulled = recorder.indexOf("this.owner.atlasTexture = null;");
        int cadence = recorder.indexOf("this.atlasRefreshCountdown = 0;", nulled);
        assertTrue(nulled >= 0 && cadence > nulled,
                "the reallocation seat zeroes the refresh cadence as it nulls the mirror, "
                        + "so the next pack frame's refresh is not cadence-blocked");
    }
}
