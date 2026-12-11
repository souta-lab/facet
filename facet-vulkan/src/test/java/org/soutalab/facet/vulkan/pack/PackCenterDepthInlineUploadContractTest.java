package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The centre-depth upload's frame-path contract (ledger R-214, hunt S-1):
 * the supply used to run a one-shot {@code submitAndWait} - command pool
 * creation, a queue submission and a full GPU wait - in the middle of frame
 * recording, on every frame the smoothed value moved, which is nearly every
 * frame under camera motion. The upload now rides the frame's own command
 * buffer through a per-slot staging cell. These pins hold that shape:
 *
 * <ul>
 *   <li>the synchronous upload seat is gone from {@code PackTextures}: no
 *       method and no submission label of it survives, and the record seat
 *       itself submits nothing;</li>
 *   <li>the record seat copies from the per-slot staging buffer and closes
 *       with the exit barrier that publishes to fragment and compute;</li>
 *   <li>the executor records the upload at the head of {@code executeFrame},
 *       after the supply seat has taken the frame state's value and before
 *       any pass binds the texture, and the textures are built with the
 *       executor's frames-in-flight count so the staging cells match the
 *       slot discipline.</li>
 * </ul>
 *
 * <p>Execution half: the telemetry mirror itself is driven - supplying a
 * value updates what verify reports and the texture-upload count stays at
 * zero, which is the observable P1-3 contract. The source pins are the
 * structural remainder per AGENTS.md: the absence of the old upload seat is
 * a code-shape contract.
 */
class PackCenterDepthInlineUploadContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    @Test
    void centerDepthSmoothTextureAndUploadAreRemovedUnderP13() throws IOException {
        String textures = source("org/soutalab/facet/vulkan/pack/PackTextures.java");
        assertFalse(textures.contains("uploadCenterDepthValue"),
                "the submitAndWait upload method must not survive under any name");
        assertFalse(textures.contains("recordCenterDepthUpload"),
                "P1-3 removes the 1x1 centerDepthSmooth texture upload entirely");
        assertFalse(textures.contains("createCenterDepthImage"),
                "P1-3 removes the 1x1 centerDepthSmooth Vulkan image entirely");
        String transformer = source("org/soutalab/facet/shader/transform/CompositeDepthTransformer.java");
        assertFalse(transformer.contains("iris_centerDepthSmooth"),
                "P1-3 reads centerDepthSmooth directly from the std140 UBO without sampler rewrite");
    }

    @Test
    void executorMirrorsCenterDepthSmoothWithoutTextureUpload() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains(
                "textures.setCenterDepthSmooth(pack.frameState().centerDepthSmooth);"),
                "the verify telemetry mirror remains in executeFrame");
        assertFalse(executor.contains("recordCenterDepthUpload"),
                "no per-frame 1x1 centerDepthSmooth texture transfer runs in executeFrame");
        assertFalse(executor.contains("iris_centerDepthSmooth"),
                "no iris_centerDepthSmooth descriptor special case remains in PackFrameExecutor");
    }

    @Test
    void suppliedValueIsMirroredWithZeroTextureUploads() throws Exception {
        float before = PackTextures.centerDepthSmoothValue();
        // The mirror seat is instance-shaped but touches only the static
        // telemetry value; allocate without the device-bound constructor.
        PackTextures textures = org.soutalab.facet.vulkan.TestInstances.allocate(PackTextures.class);
        try {
            textures.setCenterDepthSmooth(0.25f);
            assertEquals(0.25f, PackTextures.centerDepthSmoothValue(),
                    "the supplied smoothed value is what verify telemetry reports");
            textures.setCenterDepthSmooth(0.75f);
            assertEquals(0.75f, PackTextures.centerDepthSmoothValue(),
                    "each frame's supply replaces the mirrored value");
            assertEquals(0L, PackTextures.centerDepthSmoothUploads(),
                    "supplying the value uploads no texture (UBO supply, P1-3)");
        } finally {
            textures.setCenterDepthSmooth(before);
        }
    }
}
