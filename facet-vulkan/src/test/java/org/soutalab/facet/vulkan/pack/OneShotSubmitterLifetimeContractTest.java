package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit #430: the pack one-shot submitter waited on its fence with a 30-second timeout,
 * ignored the result, and destroyed the fence and command pool in a finally - on a timeout
 * that is destroying objects a still-running submission uses (VUID-vkDestroyFence-fence-01120,
 * VUID-vkDestroyCommandPool-commandPool-00041), a native-crash seat on any GPU stall.
 * <p>
 * The pinned shape: every Vulkan call's result is checked; the wait's result is classified
 * by {@link ShaderPackRuntime#facet$oneShotWaitDisposition(int)} - confirmed completion
 * destroys on the spot (the old success path), a timeout retires the destruction to the
 * context's deferred list, and an error abandons the handles to the device teardown. Both
 * non-success outcomes are counted into the verification summary. The submitter needs a
 * device to run, so the rule is pinned as a pure function and the call site as a source
 * contract, the same shape as {@code DeviceLostRobustnessTest}.
 * <p>
 * Execution half (issue #451): the disposition rule is swept exhaustively
 * over the VkResult range - exactly one result destroys, exactly one
 * retires, everything else abandons. The call-site pins remain structural:
 * the submitter is device-bound code shape, documented here per AGENTS.md.
 */
class OneShotSubmitterLifetimeContractTest {

    @Test
    void onlyAConfirmedCompletionDestroysOnTheSpot() {
        assertEquals(ShaderPackRuntime.OneShotWaitDisposition.DESTROY,
                ShaderPackRuntime.facet$oneShotWaitDisposition(VK10.VK_SUCCESS),
                "VK_SUCCESS is the only result under which the submission is known complete");
        assertEquals(ShaderPackRuntime.OneShotWaitDisposition.RETIRE,
                ShaderPackRuntime.facet$oneShotWaitDisposition(VK10.VK_TIMEOUT),
                "a timeout leaves the submission in flight: the destruction is retired, not run");
        assertEquals(ShaderPackRuntime.OneShotWaitDisposition.ABANDON,
                ShaderPackRuntime.facet$oneShotWaitDisposition(VK10.VK_ERROR_DEVICE_LOST),
                "a lost device owns its children's teardown: nothing is destroyed by hand");
        assertEquals(ShaderPackRuntime.OneShotWaitDisposition.ABANDON,
                ShaderPackRuntime.facet$oneShotWaitDisposition(VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY),
                "an error is not a completion: the handles are abandoned, never destroyed in flight");
        assertEquals(ShaderPackRuntime.OneShotWaitDisposition.ABANDON,
                ShaderPackRuntime.facet$oneShotWaitDisposition(VK10.VK_NOT_READY),
                "any other non-success result is an unknown state, not a completion");
    }

    @Test
    void beginAndEndResultsAreChecked() throws IOException {
        String submitter = submitterRegion();
        assertTrue(submitter.contains("if (vkBeginCommandBuffer(cmd, beginInfo) != VK_SUCCESS)"),
                "vkBeginCommandBuffer's result is checked before the recorder runs");
        assertTrue(submitter.contains("if (vkEndCommandBuffer(cmd) != VK_SUCCESS)"),
                "vkEndCommandBuffer's result is checked before the submit");
    }

    @Test
    void theWaitResultDrivesTheDestruction() throws IOException {
        String submitter = submitterRegion();
        assertTrue(submitter.contains(
                        "int waitResult = vkWaitForFences(device, handle, true, 30_000_000_000L);"),
                "the bounded wait's result is captured, not discarded");
        assertFalse(submitter.contains("\n                vkWaitForFences(device, handle, true,"),
                "the old unchecked wait statement is gone");
        assertTrue(submitter.contains("facet$oneShotWaitDisposition(waitResult)"),
                "the disposition rule decides what the finally may destroy");
    }

    @Test
    void aTimeoutRetiresTheDestructionAndDisarmsTheFinally() throws IOException {
        String submitter = submitterRegion();
        int retire = submitter.indexOf("context.facet$retireCleanup(\"pack.oneshot.timeout\"");
        assertTrue(retire >= 0, "the timeout branch retires the destruction to the context");
        String retired = submitter.substring(retire, retire + 600);
        assertTrue(retired.contains("vkDestroyFence(device, retiredFence, null)"),
                "the retired action destroys the fence");
        assertTrue(retired.contains("vkDestroyCommandPool(device, retiredPool, null)"),
                "the retired action destroys the command pool");
        assertTrue(submitter.indexOf("fence = 0L;", retire) > retire,
                "the finally is disarmed after retiring: the locals are zeroed");
        assertTrue(submitter.contains("oneShotWaitTimeouts.incrementAndGet()"),
                "a timeout is counted, never silent");
    }

    @Test
    void anErrorAbandonsTheHandlesAndIsCounted() throws IOException {
        String submitter = submitterRegion();
        assertTrue(submitter.contains("oneShotWaitFailures.incrementAndGet()"),
                "a failed wait is counted, never silent");
        int abandon = submitter.indexOf("case ABANDON");
        assertTrue(abandon >= 0, "the abandon branch exists");
        int finallyStart = submitter.indexOf("} finally {", abandon);
        assertTrue(finallyStart > abandon, "the submitter's finally follows the switch");
        String branch = submitter.substring(abandon, finallyStart);
        assertFalse(branch.contains("vkDestroyFence") || branch.contains("vkDestroyCommandPool"),
                "the abandon branch destroys nothing: the device teardown owns the handles");
        assertTrue(branch.contains("fence = 0L;") && branch.contains("pool = 0L;"),
                "the finally is disarmed on the abandon branch too");
    }

    @Test
    void theOutcomesReachTheVerificationSummary() throws IOException {
        String source = runtimeSource();
        assertTrue(source.contains("oneShotWaitTimeouts="),
                "the timeout count is read by the verification summary");
        assertTrue(source.contains("oneShotWaitFailures="),
                "the failure count is read by the verification summary");
    }

    private static String runtimeSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java"));
    }

    /** The submitter is the last method of the class, so its region runs to the file end. */
    private static String submitterRegion() throws IOException {
        String source = runtimeSource();
        int start = source.indexOf("public static PackSubmitter oneShotSubmitter");
        assertTrue(start >= 0, "oneShotSubmitter is declared");
        return source.substring(start);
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    @Test
    void theDispositionSweepAdmitsExactlyOneDestroyAndOneRetire() {
        int destroys = 0;
        int retires = 0;
        for (int result = -64; result <= 64; result++) {
            var disposition = ShaderPackRuntime.facet$oneShotWaitDisposition(result);
            if (disposition == ShaderPackRuntime.OneShotWaitDisposition.DESTROY) {
                destroys++;
                assertEquals(VK10.VK_SUCCESS, result,
                        "only VK_SUCCESS may destroy on the spot");
            } else if (disposition == ShaderPackRuntime.OneShotWaitDisposition.RETIRE) {
                retires++;
                assertEquals(VK10.VK_TIMEOUT, result,
                        "only VK_TIMEOUT may retire the destruction");
            } else {
                assertEquals(ShaderPackRuntime.OneShotWaitDisposition.ABANDON, disposition,
                        "every other result abandons: " + result);
            }
        }
        assertEquals(1, destroys);
        assertEquals(1, retires);
        // Far outside the assigned VkResult range the rule still abandons.
        assertEquals(ShaderPackRuntime.OneShotWaitDisposition.ABANDON,
                ShaderPackRuntime.facet$oneShotWaitDisposition(Integer.MIN_VALUE));
        assertEquals(ShaderPackRuntime.OneShotWaitDisposition.ABANDON,
                ShaderPackRuntime.facet$oneShotWaitDisposition(Integer.MAX_VALUE));
    }
}
