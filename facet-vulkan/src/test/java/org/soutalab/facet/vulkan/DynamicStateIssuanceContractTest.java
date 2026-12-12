package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The issuance half of the dynamic-state contract (leg-104-accept's FAIL: VUID 08608 and
 * 07841 on both GPUs, world presentation gone). Declaring a state dynamic is only half of
 * the discipline: every draw must be preceded, in its command buffer, by the matching
 * {@code vkCmdSet*} call under a pipeline that declares the state - and a {@code vkCmdSet*}
 * call must never land while a pipeline that keeps the state static is bound.
 *
 * <p>Unlike the house's file-wide source pins, these checks are structural: they extract
 * method bodies by brace matching and test scope and order inside them - that the batch
 * sink's line-width issue sits inside its line-twin guard, and that the pack bind seats
 * issue the front face after the bind - plus the declaration-to-issuance pairing census
 * below, which names the issuing file for every front-face-declaring pipeline seat.
 * <p>
 * Issue #451 conversion: the tracker reset and front-face flip are executed
 * below; the remaining pins are structural - issuance ordering inside
 * device-bound recording is code shape, per AGENTS.md.
 */
class DynamicStateIssuanceContractTest {

    private static final String VULKAN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return direct;
    }

    /** The body (between the outer braces) of the first method whose signature contains the needle. */
    private static String methodBody(String source, String signatureNeedle) {
        int signature = source.indexOf(signatureNeedle);
        assertTrue(signature >= 0, () -> "no method signature contains: " + signatureNeedle);
        int open = source.indexOf('{', signature);
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return source.substring(open + 1, i);
            }
        }
        return fail("unbalanced braces after: " + signatureNeedle);
    }

    /**
     * Whether the call at {@code callOffset} (an offset inside {@code body}) is lexically
     * controlled by an {@code if} whose condition contains {@code conditionNeedle}: the if's
     * controlled statement - a braced block or a single statement - must enclose the call.
     */
    private static boolean enclosedByIf(String body, int callOffset, String conditionNeedle) {
        int search = 0;
        while (true) {
            int at = body.indexOf("if (", search);
            if (at < 0 || at >= callOffset) {
                return false;
            }
            int condOpen = body.indexOf('(', at);
            int depth = 0;
            int condClose = -1;
            for (int i = condOpen; i < body.length(); i++) {
                char c = body.charAt(i);
                if (c == '(') {
                    depth++;
                } else if (c == ')' && --depth == 0) {
                    condClose = i;
                    break;
                }
            }
            if (condClose < 0) {
                return false;
            }
            String condition = body.substring(condOpen + 1, condClose);
            int stmtStart = condClose + 1;
            while (stmtStart < body.length() && Character.isWhitespace(body.charAt(stmtStart))) {
                stmtStart++;
            }
            int stmtEnd;
            if (stmtStart < body.length() && body.charAt(stmtStart) == '{') {
                int braces = 0;
                stmtEnd = -1;
                for (int i = stmtStart; i < body.length(); i++) {
                    char c = body.charAt(i);
                    if (c == '{') {
                        braces++;
                    } else if (c == '}' && --braces == 0) {
                        stmtEnd = i;
                        break;
                    }
                }
                if (stmtEnd < 0) {
                    return false;
                }
            } else {
                stmtEnd = body.indexOf(';', stmtStart);
                if (stmtEnd < 0) {
                    return false;
                }
            }
            if (condition.contains(conditionNeedle) && callOffset > stmtStart && callOffset < stmtEnd) {
                return true;
            }
            search = at + 1;
        }
    }

    // VUID-vkCmdDrawIndexed-None-08608 (item 69's seat): the batch sink issued the state's
    // line width whenever the value changed, under whatever twin was bound - and the bound
    // twin usually keeps the width static, so the first entry of every segment execution
    // set up the violation. The issue must sit inside the line-twin guard.
    @Test
    void batchSinkIssuesLineWidthOnlyUnderTheLineTwinGuard() throws IOException {
        String body = methodBody(read(VULKAN + "Lane2ImmediateRecorder.java"),
                "void bindState(int stateKey)");
        int call = body.indexOf("vkCmdSetLineWidth(");
        assertTrue(call >= 0, "the batch sink still issues the state's line width");
        assertTrue(enclosedByIf(body, call, "this.twin.lines"),
                "vkCmdSetLineWidth in BatchDrawSink.bindState must be guarded by this.twin.lines"
                        + " - an issue under a static-width twin is VUID-08608 at the draw");
    }

    // VUID-*-07841 (item 104's seat, fullscreen side): every pipeline the factory creates
    // declares the front face dynamic, so the shared bind helper must issue the baked base
    // after the bind; the final pass then re-issues it borrow-aware.
    @Test
    void packBindGraphicsIssuesTheBaseFrontFaceAfterTheBind() throws IOException {
        String body = methodBody(read(VULKAN + "pack/PackPipelineFactory.java"),
                "static void bindGraphics(");
        int bind = body.indexOf("vkCmdBindPipeline(");
        int issue = body.indexOf("vkCmdSetFrontFace(");
        assertTrue(bind >= 0, "bindGraphics binds the pipeline");
        assertTrue(issue > bind,
                "bindGraphics must issue vkCmdSetFrontFace after the bind - every factory"
                        + " pipeline declares the state dynamic (VUID-07841)");
    }

    // VUID-*-07841 (item 104's seat, terrain/general side): the executor's own bind for the
    // terrain and general pack programs does not pass through bindGraphics, so it carries
    // its own issue of the factory base, between the bind and the set bind that follows it.
    @Test
    void packProgramBindIssuesTheBaseFrontFaceAfterTheBind() throws IOException {
        String source = read(VULKAN + "pack/PackFrameExecutor.java");
        int bind = source.indexOf("vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);");
        assertTrue(bind >= 0, "the executor binds the terrain/general pipeline directly");
        int sets = source.indexOf("bindSet(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, key, slot, env, slice);", bind);
        int issue = source.indexOf("vkCmdSetFrontFace(", bind);
        assertTrue(sets > bind, "the bind is followed by the program's set bind");
        assertTrue(issue > bind && issue < sets,
                "the executor's program bind must issue vkCmdSetFrontFace between the pipeline"
                        + " bind and the set bind (VUID-07841)");
    }

    // VUID-vkCmdDrawIndexed-None-07841 (HUD cache survival leg, q-facet-v041-0065): the HUD
    // composite binds a FullscreenPassPipeline - which declares no FRONT_FACE dynamic state -
    // into the frame's unified command buffer, invalidating the front face the immediate
    // seats last issued. The recorder's dedup tracker still believes its issue stands, so the
    // composite seat must reset the trackers to their never-matching sentinels after a
    // recorded composite, or the next indexed draw reads an invalidated state.
    @Test
    void hudCompositeBindResetsTheDynamicStateTrackers() throws IOException {
        String source = read(VULKAN + "Lane2ImmediateRecorder.java");
        String body = methodBody(source, "void facet$compositeHudCacheFront(");
        int record = body.indexOf("hudCacheCompositePass.record(");
        assertTrue(record >= 0, "the composite seat records the HUD composite pass");
        int reset = body.indexOf("facet$resetDynamicStateTrackers()", record);
        assertTrue(reset > record,
                "compositeHudCacheFront must reset the dynamic-state trackers after the"
                        + " composite bind - the bind invalidates the issued front face while"
                        + " the tracker would dedup the re-issue (VUID-07841)");
        // The generalized reset itself: every tracker to its never-matching sentinel.
        String helper = methodBody(source, "void facet$resetDynamicStateTrackers(");
        assertTrue(helper.contains("this.passFrontFace = -1"),
                "the tracker reset must send passFrontFace to the -1 sentinel");
        assertTrue(helper.contains("this.passBiasC = this.passBiasS = Float.NaN"),
                "the tracker reset must also reset the depth-bias tracker (the fullscreen"
                        + " pipeline declares no depth bias)");
        assertTrue(helper.contains("this.passVpX = this.passVpY"),
                "the tracker reset must also reset the viewport tracker"
                        + " (FullscreenPassPipeline.viewport issues unconditionally)");
        assertTrue(helper.contains("this.passScX = this.passScY"),
                "the tracker reset must also reset the scissor tracker");
    }

    // The foreign-bind audit's other FullscreenPassPipeline seats (q-facet-v041-0068): the
    // native post chain (PassExecutor) records into the open frame buffer from
    // facet$executeNativePasses, and the vanilla post chain records into the same buffer
    // from FrameCoordinator.runVanillaPostChain. Both binds carry the HUD seat's
    // invalidation mechanism, so both seats reset the trackers after executing.
    @Test
    void nativePassStageResetsTrackersAfterExecutingIntoTheOpenFrame() throws IOException {
        String body = methodBody(read(VULKAN + "Lane2ImmediateRecorder.java"),
                "void facet$executeNativePasses(");
        int execute = body.indexOf("nativePassExecutor.executeStage(");
        assertTrue(execute >= 0, "the native pass stage executes into a command buffer");
        int reset = body.indexOf("facet$resetDynamicStateTrackers()", execute);
        assertTrue(reset > execute,
                "facet$executeNativePasses must reset the dynamic-state trackers after a"
                        + " stage executed into the open frame buffer - the fullscreen-pass"
                        + " bind invalidates the issued front face/depth bias while the"
                        + " trackers would dedup the re-issue (VUID-07841)");
    }

    @Test
    void vanillaPostChainResetsTheFunnelsTrackersAfterExecuting() throws IOException {
        String body = methodBody(read(VULKAN + "FrameCoordinator.java"),
                "runVanillaPostChain(");
        int run = body.indexOf("executor.run(");
        assertTrue(run >= 0, "the vanilla post chain runs its executor");
        int reset = body.indexOf("facet$resetDynamicStateTrackers()", run);
        assertTrue(reset > run,
                "runVanillaPostChain must reset the funnel's dynamic-state trackers after"
                        + " an executed chain - its fullscreen-pass binds record into the"
                        + " unified frame buffer mid-frame (VUID-07841's mechanism)");
    }

    // MaskedClearDraw's pipelines share the fullscreen profile (VIEWPORT/SCISSOR dynamic
    // only, static front face, no depth bias). The in-pass queued-clear seat restores the
    // viewport/scissor it overwrote but must also reset the front-face and depth-bias
    // trackers its bind invalidated, mid-pass.
    @Test
    void queuedMaskedClearResetsFrontFaceAndBiasTrackers() throws IOException {
        String body = methodBody(read(VULKAN + "Lane2ImmediateRecorder.java"),
                "void facet$recordQueuedClearsInPass(");
        int record = body.indexOf("recordInPassDynamic(");
        assertTrue(record >= 0, "the queued-clear seat records the masked form in-pass");
        int frontFaceReset = body.indexOf("this.passFrontFace = -1", record);
        assertTrue(frontFaceReset > record,
                "the queued masked clear must reset passFrontFace after its bind - the"
                        + " masked pipeline declares no FRONT_FACE dynamic state, so the"
                        + " bind invalidates the pass's issued front face (VUID-07841)");
        int biasReset = body.indexOf("this.passBiasC = this.passBiasS = Float.NaN", record);
        assertTrue(biasReset > record,
                "the queued masked clear must also reset the depth-bias tracker after its"
                        + " bind (VUID-07834's mechanism)");
    }

    // The remaining masked-clear routes (chain-pair game clears, the fallback acquire,
    // the deferred pair clear) reach the recorder through GllessFrameTarget calls whose
    // masked form is conditional, so their seats snapshot the target's masked-draw count
    // and reset through the conditional helper only when a masked draw was recorded.
    @Test
    void maskedClearRoutesResetTrackersThroughTheConditionalHelper() throws IOException {
        String source = read(VULKAN + "Lane2ImmediateRecorder.java");
        String helper = methodBody(source, "void facet$resetTrackersIfMaskedClearRecorded(");
        assertTrue(helper.contains("maskedDraws()") && helper.contains("facet$resetDynamicStateTrackers()"),
                "the conditional helper must compare the masked-draw count and reset on a"
                        + " recorded masked draw");
        int calls = source.split("facet\\$resetTrackersIfMaskedClearRecorded\\(", -1).length - 1;
        assertTrue(calls >= 5,
                "every masked-clear route seat (chain-pair clears x3, fallback acquire,"
                        + " deferred chain clear) must reset through the conditional helper;"
                        + " found " + calls + " mentions including the definition");
    }

    // The pairing census: for every pipeline-creation seat that declares the front face
    // dynamic, the file named here must carry the issuance seat its draws run under. A new
    // declaring seat fails this test until its issuance seat is named - the audit that
    // found 08608/07841, kept as a standing check.
    @Test
    void everyFrontFaceDeclaringSeatHasANamedIssuanceSeat() throws IOException {
        Map<String, String> issuanceSeatByDeclaringSeat = Map.of(
                "terrain/lane1/Lane1TerrainFrontend.java", "terrain/lane1/Lane1TerrainFrontend.java",
                "VulkanDirectGlSink.java", "VulkanDirectGlSink.java",
                "VulkanModelInstances.java", "Lane2ImmediateRecorder.java",
                "pack/PackPipelineFactory.java", "pack/PackPipelineFactory.java",
                "VulkanImmediateBlockRecordsPipeline.java", "Lane2ImmediateRecorder.java",
                "VulkanImmediateColourRecordsPipeline.java", "Lane2ImmediateRecorder.java",
                "VulkanImmediateItemRecordsPipeline.java", "Lane2ImmediateRecorder.java",
                "VulkanImmediateParticleRecordsPipeline.java", "Lane2ImmediateRecorder.java",
                "VulkanImmediateTextureRecordsPipeline.java", "Lane2ImmediateRecorder.java");
        assertEquals(9, issuanceSeatByDeclaringSeat.size(),
                "the nine P21 declaring seats (FrontFaceDynamicStateContractTest's census)");
        for (Map.Entry<String, String> seat : issuanceSeatByDeclaringSeat.entrySet()) {
            String declaring = read(VULKAN + seat.getKey());
            assertTrue(declaring.contains("VK_DYNAMIC_STATE_FRONT_FACE"),
                    () -> seat.getKey() + " no longer declares the front face dynamic -"
                            + " update the pairing census");
            String issuing = read(VULKAN + seat.getValue());
            assertTrue(issuing.contains("vkCmdSetFrontFace("),
                    () -> seat.getValue() + " must carry the vkCmdSetFrontFace issuance seat for "
                            + seat.getKey());
        }
        // The pack executor binds factory pipelines at its own seat as well (the terrain and
        // general programs never pass through bindGraphics), so it is an issuance seat too.
        assertTrue(read(VULKAN + "pack/PackFrameExecutor.java").contains("vkCmdSetFrontFace("),
                "PackFrameExecutor must carry its own issuance seat for its direct binds");
    }

    // ------------------------------------------------------------ execution

    @Test
    void trackerResetSendsEveryTrackerToItsNeverMatchingSentinel() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        // Dirty every tracker as a recorded frame would.
        setField(recorder, "passFrontFace", org.lwjgl.vulkan.VK13.VK_FRONT_FACE_CLOCKWISE);
        for (String f : new String[] {"passVpX", "passVpY", "passVpW", "passVpH",
                "passScX", "passScY", "passScW", "passScH"}) {
            setField(recorder, f, 123);
        }
        setField(recorder, "passBiasC", 1.5f);
        setField(recorder, "passBiasS", -2.5f);

        recorder.facet$resetDynamicStateTrackers();

        assertEquals(-1, getInt(recorder, "passFrontFace"),
                "front-face sentinel matches neither winding");
        for (String f : new String[] {"passVpX", "passVpY", "passVpW", "passVpH",
                "passScX", "passScY", "passScW", "passScH"}) {
            assertEquals(-1, getInt(recorder, f), f + " reset to sentinel");
        }
        assertTrue(Float.isNaN(getFloat(recorder, "passBiasC")), "bias constant sentinel is NaN");
        assertTrue(Float.isNaN(getFloat(recorder, "passBiasS")), "bias slope sentinel is NaN");
        // Idempotent: a second reset changes nothing.
        recorder.facet$resetDynamicStateTrackers();
        assertEquals(-1, getInt(recorder, "passFrontFace"));
        assertTrue(Float.isNaN(getFloat(recorder, "passBiasC")));
    }

    @Test
    void sentinelsNeverMatchARealIssuedValue() {
        int cw = org.lwjgl.vulkan.VK13.VK_FRONT_FACE_CLOCKWISE;
        int ccw = org.lwjgl.vulkan.VK13.VK_FRONT_FACE_COUNTER_CLOCKWISE;
        assertTrue(cw != ccw, "the two windings are distinct values");
        assertTrue(-1 != cw && -1 != ccw, "the -1 sentinel forces the next issue either way");
        assertTrue(Float.NaN != 0.0f && Float.NaN != Float.NaN,
                "NaN bias sentinel never dedups, even against itself");
    }

    @Test
    void frontFaceFlipInvertsOnlyUnderBorrow() {
        int cw = org.lwjgl.vulkan.VK13.VK_FRONT_FACE_CLOCKWISE;
        int ccw = org.lwjgl.vulkan.VK13.VK_FRONT_FACE_COUNTER_CLOCKWISE;
        assertEquals(cw, PresentFlip.frontFace(cw, false));
        assertEquals(ccw, PresentFlip.frontFace(ccw, false));
        assertEquals(ccw, PresentFlip.frontFace(cw, true), "borrowed present image mirrors winding");
        assertEquals(cw, PresentFlip.frontFace(ccw, true));
        assertEquals(cw, PresentFlip.frontFace(PresentFlip.frontFace(cw, true), true),
                "double flip restores the base");
    }

    private static void setField(Object target, String name, int value) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.setInt(target, value);
    }

    private static void setField(Object target, String name, float value) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.setFloat(target, value);
    }

    private static int getInt(Object target, String name) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }

    private static float getFloat(Object target, String name) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getFloat(target);
    }
}
