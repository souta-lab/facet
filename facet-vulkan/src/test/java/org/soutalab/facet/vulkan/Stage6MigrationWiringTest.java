package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 5 stage 6 (the immediate families' full migration to their record-reading forms),
 * pinned at the layers a CPU gate can reach, in the house source-contract style: the
 * per-group classes and the indirect run are deleted, the prepare resolves the twins
 * directly through the records host, the capture population is the whole twin population
 * under the widened translucent rule with its mid-flush retry, and the drain's fallback
 * chain is the particle fallback, the non-quad emitter and the generalized direct twin
 * draw. The device-bound halves (a twin actually drawing) are the leg windows' evidence;
 * the pure decisions (the emitter's issue forms, the order classification, the record
 * ABI) have their own behavioural tests beside this one. The source pins are
 * structural (the code shape itself is the contract for the device-bound seats,
 * per AGENTS.md); the seats that run headless - deleted-class absence, twin
 * presence, group defaults, the order classification - are executed below.
 */
class Stage6MigrationWiringTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String BACKEND = ROOT + "Lane2ImmediateRecorder.java";
    private static final String HOST = ROOT + "ImmediateRecordsPipelines.java";
    private static final String MODEL_REPLAY = ROOT + "ModelReplay.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    @DisplayName("the per-group classes, the indirect run and the legacy record store are deleted")
    void deletedClassesAreGone() {
        String[] deleted = {
                "VulkanImmediateTexturePipeline.java", "VulkanImmediateItemPipeline.java",
                "VulkanImmediateBlockPipeline.java", "VulkanImmediatePipeline.java",
                "IndirectImmediateRuns.java", "ImmediateDrawRecords.java"};
        for (String name : deleted) {
            assertFalse(Files.exists(findRepoRoot().resolve(ROOT + name)),
                    name + " is deleted: the record-reading forms are the only forms");
        }
    }

    @Test
    @DisplayName("the backend names none of the deleted classes")
    void backendNamesNoDeletedClass() throws IOException {
        String backend = read(BACKEND);
        String[] deleted = {
                "VulkanImmediateTexturePipeline", "VulkanImmediateItemPipeline",
                "VulkanImmediateBlockPipeline", "VulkanImmediatePipeline",
                "IndirectImmediateRuns", "ImmediateDrawRecords"};
        for (String name : deleted) {
            assertFalse(backend.contains(name), "the backend names " + name + " nowhere");
        }
    }

    @Test
    @DisplayName("prepare resolves the twins directly, one branch per family")
    void prepareResolvesTwinsDirectly() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("(VulkanImmediateTextureRecordsPipeline)\n"
                        + "                    facet$resolveImmediatePipeline(format, key, state, targetKey);"),
                "the textured branches resolve the texture twin");
        assertTrue(backend.contains("(VulkanImmediateItemRecordsPipeline)\n"
                        + "                    facet$resolveImmediatePipeline(format, key, state, targetKey);"),
                "the item branch resolves the item twin, lit and unlit in one class");
        assertTrue(backend.contains("(VulkanImmediateBlockRecordsPipeline)\n"
                        + "                    facet$resolveImmediatePipeline(format, key, state, targetKey);"),
                "the block branch resolves the block twin, the family's first records form");
    }

    @Test
    @DisplayName("creation and release run through the records host")
    void creationAndReleaseRunThroughTheHost() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains(
                        "this.recordsPipelines.facet$createPipeline(format, key, state, targetKey);"),
                "the single creation path delegates to the host's dispatch");
        assertTrue(backend.contains("this.recordsPipelines.facet$cachedPipeline(format, branchKey);"),
                "the branch cache read delegates to the host");
        assertTrue(backend.contains("released += this.recordsPipelines.facet$releaseAll();"),
                "the world-leave release walks the host's caches");
        assertTrue(backend.contains("this.recordsPipelines.facet$releaseAll();"),
                "the settled teardown releases through the host as well");
    }

    @Test
    @DisplayName("the host dispatches every format to its family's twin factory")
    void hostDispatchesEveryFamily() throws IOException {
        String host = read(HOST);
        assertTrue(host.contains("VulkanImmediateItemRecordsPipeline.create(b.context, colorFormat, depthFormat,"),
                "item twins are built by the host");
        assertTrue(host.contains("VulkanImmediateBlockRecordsPipeline.create(b.context, colorFormat, depthFormat,"),
                "block twins are built by the host");
        assertTrue(host.contains("VulkanImmediateColourRecordsPipeline.create(b.context, colorFormat, depthFormat,"),
                "colour twins are built by the host");
        assertTrue(host.contains("VulkanImmediateTextureRecordsPipeline.createForTexGen(b.context, colorFormat, depthFormat,"),
                "texgen twins are built by the host");
        assertTrue(host.contains("VulkanImmediateTextureRecordsPipeline.createForCombine4("),
                "combine4 twins are built by the host");
        assertTrue(host.contains("facet$recordsParticlePipeline(int format, long key, long targetKey,"),
                "the particle accessor the stage-5 landing handed off lives on the host");
    }

    @Test
    @DisplayName("texgen and combine4 twins live in dedicated caches, so their pipeline keys cannot fold into the base variant's")
    void texgenAndCombine4HaveDedicatedCaches() throws IOException {
        String host = read(HOST);
        assertTrue(host.contains("texGenPipelines"), "the texgen variant has its own cache");
        assertTrue(host.contains("combine4Pipelines"), "the combine4 variant has its own cache");
        assertTrue(host.contains("case VulkanImmediateFormats.POSITION_COLOR_TEXGEN:"),
                "the cache switch names the texgen format");
        assertTrue(host.contains("case VulkanImmediateFormats.COMBINE4:"),
                "the cache switch names the combine4 format");
    }

    @Test
    @DisplayName("the capture population is the twin population with the shared-quad shape, not the stage-4 populations")
    void capturePopulationIsTheTwinPopulation() throws IOException {
        String backend = read(BACKEND);
        int eligible = backend.indexOf("boolean facet$batchEligible(");
        assertTrue(eligible >= 0, "the eligibility decision exists");
        int end = backend.indexOf("static boolean facet$batchOrderFree", eligible);
        String body = backend.substring(eligible, end);
        assertTrue(body.contains("pipeline instanceof VulkanImmediateTextureRecordsPipeline"),
                "the texture twin is in the population");
        assertTrue(body.contains("pipeline instanceof VulkanImmediateColourRecordsPipeline"),
                "the colour twin is in the population");
        assertTrue(body.contains("mesh.layout().stride == VulkanImmediateItemRecordsPipeline.VERTEX_BYTES"),
                "the item family is pinned to its fixed stride");
        assertTrue(body.contains("mesh.layout().stride == VulkanImmediateBlockRecordsPipeline.VERTEX_BYTES"),
                "the block family is pinned to its fixed stride");
        assertFalse(body.contains("closedInUiBracket"),
                "the stage-4 UI-bracket population condition is gone from eligibility");
    }

    @Test
    @DisplayName("the translucent rule widens the order classification with the UI/font guard kept")
    void translucentRuleShape() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("boolean ordered = particle ? !facet$batchOrderFree(group)"),
                "a particle group is ordered unless its order is free");
        assertTrue(backend.contains(
                        ": (group.closedInUiBracket || group.fromFontRun) || !facet$batchOrderFree(group);"),
                "the UI bracket and font runs stay ordered unconditionally; the rest follow the classification");
    }

    @Test
    @DisplayName("a capture that fills the segment retries once after a mid-flush, with the same record")
    void captureRetriesAfterAMidFlush() throws IOException {
        String backend = read(BACKEND);
        assertEquals(2, occurrences(backend,
                        "facet$captureBatchQuads(pipelineKey, stateKey, textureSlot, textureInRecord,"),
                "the capture call appears twice in the wiring: the attempt and the mid-flush retry");
        int capture = backend.indexOf("boolean facet$tryCaptureBatchGroup(");
        // The window covers the capture method's body; widened from 9000 - first for the
        // R-155 line twin construction, then to 12000 when the stage-3 distance block
        // ahead of the attempt pushed the attempt itself to ~9150 and the retry to
        // ~10300, to 16000 when Slice 1 of the Lane-2 bindless rollout added BLOCK
        // and PARTICLE array-twin adoption, and to 20000 when Slice 2 added ITEM and
        // lit/textureless texture-variant adoption ahead of the attempt - with the
        // needles below unchanged in what they prove.
        String body = backend.substring(capture, Math.min(backend.length(), capture + 20000));
        int attempt = body.indexOf("boolean captured = facet$captureBatchQuads(");
        int flush = body.indexOf("facet$flushBatchSegment();", attempt);
        int retry = body.indexOf("captured = facet$captureBatchQuads(", flush);
        assertTrue(attempt >= 0 && flush > attempt && retry > flush,
                "the retry follows the segment flush inside the capture");
        assertTrue(body.contains("recordIndex, ordered, distanceKey, mesh, residentOffset, vertices"),
                "both attempts hand the batcher the same record index");
    }

    @Test
    @DisplayName("the drain fallback chain is particle fallback, non-quad emitter, direct twin draw")
    void drainFallbackChain() throws IOException {
        String backend = read(BACKEND);
        int drain = backend.indexOf("void drawPendingImmediate(Long onlyTarget)");
        assertTrue(drain >= 0, "the drain exists");
        String body = backend.substring(drain, Math.min(backend.length(), drain + 120000));
        int particle = body.indexOf("facet$drawParticleGroupFallback(group, mesh, prepared, push);");
        int emitter = body.indexOf("facet$emitNonQuadGroup(group, mesh, prepared, push);");
        int direct = body.indexOf("facet$drawGroupDirect(group, mesh, prepared, push);");
        assertTrue(particle >= 0 && emitter > particle && direct > emitter,
                "an uncaptured group reaches exactly one of the three fallbacks, in this order");
        assertFalse(backend.contains("facet$tryEnqueueIndirect"),
                "the indirect try is deleted from the drain");
        assertFalse(backend.contains("facet$flushIndirectRun"),
                "no indirect flush remains in the backend");
        assertFalse(read(MODEL_REPLAY).contains("facet$flushIndirectRun"),
                "the model replay's flush call is severed with the run");
    }

    @Test
    @DisplayName("a group carries exactly one draw mode, stamped at close and split on at accept")
    void groupDrawModeStampAndSplit() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("group.drawMode = this.currentGroupDrawMode;"),
                "the close stamps the open group's mode onto the group");
        assertTrue(backend.contains("|| this.currentGroupDrawMode != drawMode"),
                "the accept split predicate compares the mode, so a group never mixes modes");
        assertTrue(read(ROOT + "ImmediateGroup.java").contains(
                        "public int drawMode = org.lwjgl.opengl.GL11.GL_QUADS;"),
                "a group built off the accept path keeps the quad default");
    }

    @Test
    @DisplayName("the block twin's layout declares no push range: its fragment reads the alpha reference from a varying")
    void blockTwinDeclaresNoPushRange() throws IOException {
        String block = read(ROOT + "VulkanImmediateBlockRecordsPipeline.java");
        assertFalse(block.contains("PushConstantRange"),
                "no push range is declared for the block records layout");
        assertTrue(block.contains("IMMEDIATE_BLOCK_RECORDS_VERTEX"),
                "the block twin is built on the dedicated records shader pair");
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    private static Path findRepoRoot() {
        Path direct = Paths.get("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java");
        if (Files.exists(direct)) {
            return Paths.get("");
        }
        return Paths.get("..");
    }

    @Test
    @DisplayName("the deleted classes are absent from the classpath and the twins are present")
    void deletedClassesAbsentAndTwinsPresent() {
        String pkg = "org.soutalab.facet.vulkan.";
        for (String deleted : new String[]{
                "VulkanImmediateTexturePipeline", "VulkanImmediateItemPipeline",
                "VulkanImmediateBlockPipeline", "VulkanImmediatePipeline",
                "IndirectImmediateRuns", "ImmediateDrawRecords"}) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(pkg + deleted),
                    deleted + " must not load: the record-reading forms are the only forms");
        }
        for (String twin : new String[]{
                "VulkanImmediateTextureRecordsPipeline", "VulkanImmediateItemRecordsPipeline",
                "VulkanImmediateBlockRecordsPipeline", "VulkanImmediateColourRecordsPipeline",
                "ImmediateRecordsPipelines", "Lane2ImmediateRecorder"}) {
            assertTrue(loadable(pkg + twin), twin + " is the live form");
        }
    }

    private static boolean loadable(String name) {
        try {
            Class.forName(name, false, Stage6MigrationWiringTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    @Test
    @DisplayName("a group built off the accept path keeps the quad mode and unit point size")
    void groupDefaultsAreQuadAndUnitPoint() {
        ImmediateGroup group = new ImmediateGroup(null, null, null, 0, 0, 0L, null, 0L);
        assertEquals(org.lwjgl.opengl.GL11.GL_QUADS, group.drawMode);
        assertEquals(1.0f, group.pointSize);
        assertEquals(28, VulkanImmediateItemRecordsPipeline.VERTEX_BYTES,
                "the item family's fixed stride the eligibility seat pins");
        assertEquals(28, VulkanImmediateBlockRecordsPipeline.VERTEX_BYTES,
                "the block family's fixed stride the eligibility seat pins");
    }

    @Test
    @DisplayName("texgen and combine4 are distinct formats inside the format count")
    void texgenAndCombine4FormatsAreDistinct() {
        assertEquals(12, VulkanImmediateFormats.POSITION_COLOR_TEXGEN);
        assertEquals(13, VulkanImmediateFormats.COMBINE4);
        assertTrue(VulkanImmediateFormats.POSITION_COLOR_TEXGEN
                != VulkanImmediateFormats.COMBINE4);
        assertEquals(VulkanImmediateFormats.COMBINE4 + 1, VulkanImmediateFormats.COUNT);
    }

    @Test
    @DisplayName("the order classification the translucent rule consults, executed")
    void batchOrderFreeClassification() {
        assertFalse(Lane2ImmediateRecorder.facet$batchOrderFree(groupWithState(null)),
                "no state is never order-free");
        assertFalse(Lane2ImmediateRecorder.facet$batchOrderFree(groupWithState(new int[4])),
                "a short state array is never order-free");
        assertTrue(Lane2ImmediateRecorder.facet$batchOrderFree(
                groupWithState(new int[]{0, 0, 0, 1, 1})),
                "blend off with depth test and write on is order-free");
        assertFalse(Lane2ImmediateRecorder.facet$batchOrderFree(
                groupWithState(new int[]{1, 0, 0, 1, 1})), "blending keeps order");
        assertFalse(Lane2ImmediateRecorder.facet$batchOrderFree(
                groupWithState(new int[]{0, 0, 0, 0, 1})), "no depth test keeps order");
        assertFalse(Lane2ImmediateRecorder.facet$batchOrderFree(
                groupWithState(new int[]{0, 0, 0, 1, 0})), "no depth write keeps order");
    }

    private static ImmediateGroup groupWithState(int[] state) {
        return new ImmediateGroup(null, null, null, 0, 0, 0L, state, 0L);
    }
}
