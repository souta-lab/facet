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
        String body = methodBody(read(VULKAN + "Lane2BatchEmitter.java"),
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
}
