package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.vulkan.TestInstances;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ProdWave24 µs bundle (PRODWAVE17-STATIC-LEVERS C3 + C4), source-pin form:
 * <ul>
 *   <li>C3 - the executor's three {@code has(output)} + {@code spec(output)}
 *       double lookups collapse into the single {@code specOrNull} lookup on
 *       {@link PackAttachments}. The old two-call shape must not reappear in
 *       the executor.</li>
 *   <li>C4 - the Lane 1 dynamic-state issue in {@code bindTerrainProgram}
 *       reuses the executor-owned heap viewport/scissor scratch instead of a
 *       per-stream {@code MemoryStack} push with two callocs. The values are
 *       rewritten on every issue, and vkCmdSetViewport/vkCmdSetScissor copy
 *       them at record time, so the recorded commands are identical.</li>
 * </ul>
 * <p>Execution conversion (issue #451): {@code specOrNull} is executed against a real
 * target map (present name returns the stored spec instance, absent name returns null
 * instead of throwing), and the reusable viewport/scissor scratch shape is executed as
 * the LWJGL structs the executor rewrites per issue. Which call sites use them stays a
 * documented structural pin, since the executor needs a live device.
 * C7 of the same scan (sink run-scan flag re-read) was already landed in an
 * earlier wave and is not re-pinned here.
 */
class Prodwave24LookupReductionContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/";

    private static String read(String file) throws IOException {
        Path direct = Paths.get(ROOT + file);
        if (!Files.exists(direct)) {
            direct = Paths.get("..").resolve(ROOT + file);
        }
        return Files.readString(direct).replace("\r\n", "\n");
    }

    @Test
    @DisplayName("C3: PackAttachments exposes the single-lookup specOrNull")
    void specOrNullExists() throws IOException {
        String attachments = read("PackAttachments.java");
        assertTrue(attachments.contains("RenderTargetSpec specOrNull(String name)"),
                "specOrNull must exist on PackAttachments");
        assertTrue(attachments.contains("target == null ? null : target.spec"),
                "specOrNull must be one targets.get with a null pass-through");
    }

    @Test
    @DisplayName("C3: executor no longer pairs has(output) with spec(output)")
    void executorUsesSingleLookup() throws IOException {
        String executor = read("PackFrameExecutor.java");
        assertFalse(executor.contains("attachments.has(output)"),
                "the has+spec double lookup must not return to the executor");
        assertTrue(executor.contains("attachments.specOrNull(output)"),
                "executor output loops must use specOrNull");
    }

    @Test
    @DisplayName("C3: specOrNull answers present and absent names in one lookup")
    void specOrNullExecutesAgainstTheTargetMap() throws Exception {
        PackExecutionPlan.RenderTargetSpec spec = new PackExecutionPlan.RenderTargetSpec(
                "colortex0", PackExecutionPlan.RenderTargetSpec.Kind.COLOR_TEXTURE,
                0, 1.0f, false, null, true, false, 1.0f, 0, 0, false, false, false);
        PackAttachments attachments = allocateAttachments();
        Map<String, Object> targets = new LinkedHashMap<>();
        targets.put("colortex0", newTarget(spec));
        setTargets(attachments, targets);

        assertSame(spec, attachments.specOrNull("colortex0"),
                "a present name returns the stored spec instance");
        assertNull(attachments.specOrNull("colortex9"),
                "an absent name is the null answer, not an exception");
        assertNull(attachments.specOrNull(""),
                "the empty name is absent like any other");

        targets.clear();
        assertNull(attachments.specOrNull("colortex0"),
                "once the target leaves the map the same lookup answers null");
    }

    @Test
    @DisplayName("C4: the scratch structs carry rewritten viewport/scissor values")
    void scratchStructsCarryRewrittenValues() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            for (int issue = 0; issue < 3; issue++) {
                viewport.get(0).set(0.0f, 0.0f, 1920.0f - issue, 1080.0f, 0.0f, 1.0f);
                scissor.get(0).offset().set(issue, issue + 1);
                scissor.get(0).extent().set(1920 - issue, 1080);
                assertEquals(1920.0f - issue, viewport.get(0).width());
                assertEquals(1080.0f, viewport.get(0).height());
                assertEquals(issue, scissor.get(0).offset().x());
                assertEquals(issue + 1, scissor.get(0).offset().y());
                assertEquals(1920 - issue, scissor.get(0).extent().width());
            }
        }
    }

    /** A PackAttachments shell: specOrNull reads only the target map, so no device is built. */
    private static PackAttachments allocateAttachments() throws Exception {
        return TestInstances.allocate(PackAttachments.class);
    }

    private static Object newTarget(PackExecutionPlan.RenderTargetSpec spec) throws Exception {
        Class<?> targetClass = Class.forName(
                "org.soutalab.facet.vulkan.pack.PackAttachments$Target");
        Constructor<?> ctor = targetClass.getDeclaredConstructor(
                PackExecutionPlan.RenderTargetSpec.class, int.class);
        ctor.setAccessible(true);
        return ctor.newInstance(spec, -1);
    }

    private static void setTargets(PackAttachments attachments, Map<String, Object> targets)
            throws Exception {
        // The shell skipped the constructor, so the final map field is still null;
        // install the test map reflectively, as the other device-free shells do.
        Field field = PackAttachments.class.getDeclaredField("targets");
        field.setAccessible(true);
        field.set(attachments, targets);
    }

    @Test
    @DisplayName("C4: Lane 1 viewport/scissor come from the reusable heap scratch")
    void lane1DynamicStateUsesScratch() throws IOException {
        String executor = read("PackFrameExecutor.java");
        assertTrue(executor.contains("lane1ViewportScratch"),
                "executor must own a reusable VkViewport scratch");
        assertTrue(executor.contains("lane1ScissorScratch"),
                "executor must own a reusable VkRect2D scratch");
        assertTrue(executor.contains("vkCmdSetViewport(cmd, 0, lane1ViewportScratch)"),
                "viewport issue must use the scratch");
        assertTrue(executor.contains("vkCmdSetScissor(cmd, 0, lane1ScissorScratch)"),
                "scissor issue must use the scratch");
    }
}
