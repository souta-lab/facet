package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Item 20 (play report 2026-12-07): joining a world froze for one to two
 * seconds, then ran light. The atlas mirror's first supply ran only from the
 * terrain draw entry, and an atlas whose stitch overflowed the capture budget
 * had filed its whole level-0 backlog as patches at startup (37,713 patches in
 * the recorded case) - so the backlog drained in one slice inside the first
 * terrain frame, however long the title and join loading screens had lasted.
 * <p>
 * The fix has three halves, and the pins below hold each of them: the captured
 * upload's backlog branch drains under a per-call budget when asked and
 * answers "not drained" without committing the upload serial or the mip
 * supply; the establishment seat forwards that answer and marks the registry
 * only for a completed supply; and the frame boundary every presented frame
 * reaches - menu frames included - rides the same refresh before the join, so
 * the drain spends the pre-join frames instead of the first world frame.
 * <p>
 * Execution half (issue #451): the drain budgets and the budgeted/plain
 * overload shapes are resolved reflectively against the loaded production
 * class, so a budget or signature drift fails here even if the source pins
 * still match. The seat pins remain structural: the establishment,
 * publication, and frame-boundary seats are device-bound code shape,
 * documented here per AGENTS.md.
 */
class AtlasBacklogDrainBudgetContractTest {

    private static final String VULKAN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";

    private static String read(String repoRelative) throws IOException {
        java.nio.file.Path direct = Paths.get(repoRelative);
        java.nio.file.Path path = Files.exists(direct)
                ? direct : Paths.get("..").resolve(repoRelative);
        return Files.readString(path).replace("\r\n", "\n");
    }

    @Test
    void theBudgetedUploadExistsAndThePlainEntryStaysUnbudgeted() throws IOException {
        String texture = read(VULKAN + "VulkanGlTexture.java");
        assertTrue(texture.contains(
                "public boolean uploadFromGlTexture(int glTextureId, int glTextureTarget)"),
                "the plain entry keeps its shape for its existing callers");
        assertTrue(texture.contains("return uploadFromGlTexture(glTextureId, glTextureTarget, false);"),
                "the plain entry delegates unbudgeted, so its drain behaviour is unchanged");
        assertTrue(texture.contains(
                "boolean uploadFromGlTexture(int glTextureId, int glTextureTarget, boolean budgeted)"),
                "the budgeted overload carries the drain");
    }

    @Test
    void theBacklogBranchStopsAtTheBudgetAndAnswersNotDrained() throws IOException {
        String texture = read(VULKAN + "VulkanGlTexture.java");
        int branch = texture.indexOf("long applied = this.lastAppliedPatchSerial;");
        assertTrue(branch >= 0, "the backlog branch is present");
        String slice = texture.substring(branch, branch + 6000);
        assertTrue(slice.contains("BACKLOG_DRAIN_BUDGET_BYTES"),
                "the byte budget bounds one budgeted slice");
        assertTrue(slice.contains("BACKLOG_DRAIN_BUDGET_PATCHES"),
                "the patch budget bounds one budgeted slice");
        int incomplete = slice.indexOf("if (!backlogDrained)");
        int mips = slice.indexOf("applyCapturedMipLevels(glTextureId, extentW, extentH);");
        assertTrue(incomplete >= 0 && mips > incomplete,
                "an incomplete drain answers before the mip supply, so the serial commit and the"
                        + " mips wait for the finishing call");
        assertTrue(slice.substring(incomplete, mips).contains("return false;"),
                "the incomplete drain returns false");
    }

    @Test
    void theEstablishmentForwardsTheAnswerAndMarksOnlyACompletedSupply() throws IOException {
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains(
                "boolean facet$establishAtlasImage(int glTextureId, VulkanGlTexture image, String what)"),
                "the establishment answers whether the supply completed");
        assertTrue(recorder.contains(
                "supplied = image.uploadFromGlTexture(glTextureId,"
                        + " org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, true);"),
                "the establishment's readback runs budgeted");
        assertTrue(recorder.contains("if (supplied && this.textureRegistry != null)"),
                "the registry is marked fully initialized only for a completed supply");
    }

    @Test
    void anIncompleteDrainKeepsTheMirrorUnpublishedAndRearmsAtOnce() throws IOException {
        String readSide = read(VULKAN + "CopyReadSide.java");
        int establish = readSide.indexOf(
                "if (!funnel.facet$establishAtlasImage(atlasId, image, \"atlas\")) {");
        assertTrue(establish >= 0, "the atlas refresh branches on the establishment's answer");
        String block = readSide.substring(establish, establish + 1200);
        assertTrue(block.contains("funnel.atlasRefreshCountdown = 0;"),
                "an incomplete drain re-arms the cadence at once instead of waiting it out");
        assertTrue(block.contains("return;"),
                "an incomplete drain leaves the establishment block before the publication tail");
        int publish = readSide.indexOf("seatOwner.atlasTexture = image;");
        assertTrue(publish > establish,
                "the field is published only past the completed-supply branch");
    }

    @Test
    void thePreJoinRideIsGatedAndRidesTheFrameBoundary() throws IOException {
        String readSide = read(VULKAN + "CopyReadSide.java");
        int ride = readSide.indexOf("void preEstablishAtlasMirror()");
        assertTrue(ride >= 0, "the pre-join ride exists");
        String body = readSide.substring(ride, ride + 1600);
        assertTrue(body.contains("seatOwner.atlasTexture != null"),
                "a published mirror ends the ride");
        assertTrue(body.contains("funnel.atlasRefreshCountdown > 0"),
                "the failure cadence backs the ride off");
        assertTrue(body.contains("textureHasPendingPatches(atlasId, 0)"),
                "only a pending backlog is worth advancing; the indivisible supplies keep their seats");
        assertTrue(body.contains("refreshAtlasMirror();"),
                "the ride runs the same refresh, so the drain and the publication share one path");

        String adapter = read(VULKAN + "VulkanBackendAdapter.java");
        int boundary = adapter.indexOf("public void facet$frameBoundary()");
        assertTrue(boundary >= 0, "the frame boundary is present");
        String seat = adapter.substring(boundary, boundary + 1200);
        int pre = seat.indexOf("this.copyReadSide.preEstablishAtlasMirror();");
        int funnel = seat.indexOf("this.funnel.facet$frameBoundary();");
        assertTrue(pre >= 0 && funnel > pre,
                "the ride runs at the frame boundary, before the funnel's own boundary work");
    }

    @Test
    void theDrainBudgetsArePositiveAndBounded() throws Exception {
        java.lang.reflect.Field bytes = VulkanGlTexture.class.getDeclaredField("BACKLOG_DRAIN_BUDGET_BYTES");
        bytes.setAccessible(true);
        long byteBudget = bytes.getLong(null);
        assertTrue(byteBudget > 0L, "byte budget must let the drain make progress");
        assertTrue(byteBudget <= (64L << 20),
                "byte budget must stay a slice, not the whole backlog: " + byteBudget);
        java.lang.reflect.Field patches = VulkanGlTexture.class.getDeclaredField("BACKLOG_DRAIN_BUDGET_PATCHES");
        patches.setAccessible(true);
        int patchBudget = patches.getInt(null);
        assertTrue(patchBudget > 0, "patch budget must let the drain make progress");
        assertTrue(patchBudget < 37_713,
                "patch budget must slice the recorded 37,713-patch backlog: " + patchBudget);
    }

    @Test
    void theUploadOverloadsResolveWithTheBudgetedShape() throws Exception {
        java.lang.reflect.Method plain = VulkanGlTexture.class.getMethod(
                "uploadFromGlTexture", int.class, int.class);
        assertEquals(boolean.class, plain.getReturnType());
        java.lang.reflect.Method budgeted = VulkanGlTexture.class.getDeclaredMethod(
                "uploadFromGlTexture", int.class, int.class, boolean.class);
        assertEquals(boolean.class, budgeted.getReturnType());
        assertEquals(3, budgeted.getParameterCount());
        assertEquals(boolean.class, budgeted.getParameterTypes()[2],
                "the third parameter is the budgeted flag the establishment passes");
    }
}
