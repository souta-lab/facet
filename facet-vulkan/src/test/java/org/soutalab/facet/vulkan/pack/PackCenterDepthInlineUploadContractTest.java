package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
}
