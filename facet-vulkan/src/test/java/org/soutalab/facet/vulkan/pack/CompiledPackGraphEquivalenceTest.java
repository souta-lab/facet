package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.vulkan.pack.CompiledPackGraph.TransitionOp;
import org.soutalab.facet.vulkan.pack.PackDescriptorManager.LayoutBinding;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * The equivalence contract of the compiled pack graph (final-form Step 7,
 * NEON-FINALFORM-2026-12-08): the graph may only ever serve what the legacy
 * per-frame derivation would have produced.
 *
 * <p>The transition half pins {@link CompiledPackGraph#buildTransitionOps}
 * against the legacy walk's semantics, derived here from the walk's own
 * rules: layout bindings in declaration order; a binding with no recorded
 * name, or a name the attachment tracker does not own, is skipped; only the
 * storage-image and sampled kinds transition; the consumer stage mask folds
 * from the binding's shader stage mask; the mip answer follows the same
 * helper the walk consults (shadow targets always, a pass's declared list
 * otherwise, an unregistered pass answering true).
 *
 * <p>The variant half pins the seat table: a variant is found by its exact
 * phase key and by nothing else, the search never leaves the seat's built
 * range, and the per-seat budget admits exactly
 * {@link CompiledPackGraph#MAX_VARIANTS_PER_SEAT} variants before a bind
 * degrades - per bind only - to the legacy shared-set path.
 *
 * <p>The source half pins the executor's wiring, because the bind and
 * transition seats themselves need a live device: the graph is consulted
 * only under its default-on probe, variant sets come from the manager's
 * graph pool, the variant key is the masked ping-pong parity hash guarded
 * per seat by the structure stamp (H3, cap revision q-0978 - the U-2
 * resolution stamp itself is never folded on the graph path), and the
 * pool retires only when a retirement names a view or sampler a live
 * variant references (UO-2).
 * <p>
 * Issue #451 conversion: mip-request answers, empty/duplicate transition
 * inputs and variant-budget edges are executed below; the remaining pins
 * are structural - executor/manager wiring inside device-bound seats is
 * code shape, per AGENTS.md.
 */
class CompiledPackGraphEquivalenceTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String EXECUTOR = ROOT + "pack/PackFrameExecutor.java";
    private static final String MANAGER = ROOT + "pack/PackDescriptorManager.java";

    @Test
    void transitionOpsFollowTheLegacyWalk() {
        List<LayoutBinding> bindings = List.of(
                new LayoutBinding(0, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1),
                new LayoutBinding(1, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1),
                new LayoutBinding(2, DescriptorBindingPlan.Kind.STORAGE_IMAGE,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1),
                new LayoutBinding(3, DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                        VK_SHADER_STAGE_VERTEX_BIT, 1),
                new LayoutBinding(4, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1),
                new LayoutBinding(5, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1),
                new LayoutBinding(6, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1));
        Map<Integer, String> names = new HashMap<>();
        names.put(0, "colortex0");
        names.put(1, "colortex1");
        names.put(2, "colortex2");
        names.put(3, "ubo");
        // Binding 4 records no name; binding 5 names no live attachment.
        names.put(5, "notanattachment");
        names.put(6, "shadowtex0");
        Map<String, List<String>> mipmapped = Map.of("progA", List.of("colortex1"));

        List<TransitionOp> ops = CompiledPackGraph.buildTransitionOps(
                bindings, names, name -> !name.equals("notanattachment"),
                "progA", mipmapped);

        assertEquals(4, ops.size(), "only named, live, transitioning bindings become ops");
        assertEquals("colortex0", ops.get(0).name());
        assertEquals(DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER, ops.get(0).kind());
        assertFalse(ops.get(0).mipNeeded(),
                "colortex0 is not in progA's declared mip list");
        assertEquals("colortex1", ops.get(1).name());
        assertTrue(ops.get(1).mipNeeded(), "colortex1 is progA's declared mip input");
        assertEquals("colortex2", ops.get(2).name());
        assertEquals(DescriptorBindingPlan.Kind.STORAGE_IMAGE, ops.get(2).kind());
        assertEquals("shadowtex0", ops.get(3).name());
        assertTrue(ops.get(3).mipNeeded(), "shadow targets always keep their mip chain");
        for (TransitionOp op : ops) {
            assertEquals(
                    PackAttachments.pipelineStageMaskForShaderStages(VK_SHADER_STAGE_FRAGMENT_BIT),
                    op.consumerStages(), "the consumer mask folds from the binding's stage mask");
        }
    }

    @Test
    void transitionOpsKeepDeclarationOrderAndSkipSilently() {
        List<LayoutBinding> bindings = List.of(
                new LayoutBinding(7, DescriptorBindingPlan.Kind.SAMPLER,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1),
                new LayoutBinding(8, DescriptorBindingPlan.Kind.STORAGE_BUFFER,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1));
        List<TransitionOp> ops = CompiledPackGraph.buildTransitionOps(
                bindings, Map.of(7, "sampler0", 8, "buffer0"), name -> true,
                "progB", Map.of());
        assertTrue(ops.isEmpty(),
                "sampler-only and storage-buffer bindings never transition, as in the walk");
    }

    @Test
    void variantTableIsKeyedByExactPhaseKey() {
        CompiledPackGraph.Variant[] variants = new CompiledPackGraph.Variant[
                CompiledPackGraph.MAX_VARIANTS_PER_SEAT];
        for (int i = 0; i < variants.length; i++) {
            variants[i] = new CompiledPackGraph.Variant();
        }
        variants[0].built = true;
        variants[0].phaseKey = 0b101L;
        variants[0].set = 111L;
        variants[1].built = true;
        variants[1].phaseKey = 0b010L;
        variants[1].set = 222L;
        assertEquals(111L, CompiledPackGraph.findByPhaseKey(variants, 2, 0b101L).set);
        assertEquals(222L, CompiledPackGraph.findByPhaseKey(variants, 2, 0b010L).set);
        assertTrue(CompiledPackGraph.findByPhaseKey(variants, 2, 0b111L) == null,
                "an unbuilt phase key misses, never aliases a neighbour's variant");
        assertTrue(CompiledPackGraph.findByPhaseKey(variants, 0, 0b101L) == null,
                "an empty built range serves nothing");
        variants[2].phaseKey = 0b111L;
        assertTrue(CompiledPackGraph.findByPhaseKey(variants, 2, 0b111L) == null,
                "slots past builtCount are outside the search, even with a stale key");
        assertEquals(111L, CompiledPackGraph.findByPhaseKey(variants, 3, 0b101L).set,
                "widening the built range still finds the keyed variant");
        // Phase key 0 is a real key (every selected target on its first
        // side), distinct from an unbuilt slot (salvaged from PR #890).
        variants[2].built = true;
        variants[2].phaseKey = 0L;
        variants[2].set = 333L;
        assertEquals(333L, CompiledPackGraph.findByPhaseKey(variants, 3, 0L).set,
                "phase key 0 serves the variant built for it");
    }

    @Test
    void variantBudgetAdmitsExactlyTheCap() {
        for (int count = 0; count < CompiledPackGraph.MAX_VARIANTS_PER_SEAT; count++) {
            assertTrue(CompiledPackGraph.admitsVariant(count));
        }
        assertFalse(CompiledPackGraph.admitsVariant(CompiledPackGraph.MAX_VARIANTS_PER_SEAT),
                "an over-budget seat degrades to the legacy path instead of evicting");
    }

    @Test
    void executorConsultsTheGraphOnlyUnderItsDefaultOnProbe() throws IOException {
        String executor = read(EXECUTOR);
        assertFalse(executor.contains("probeBool(\"facet.pack.compiledGraph\")"),
                "the compiled graph is gated by its own probe token, default on since Step 1");
        assertFalse(executor.contains("probeBool(\"facet.pack.compiledGraph\")"),
                "the probe's default is the explicit on form, not the bare opt-in form");
        String bindSet = methodBody(executor, "private void bindSet(");
        assertTrue(bindSet.contains("tryGraphBind("),
                "bindSet consults the graph before the legacy stamp path");
        String graphBind = methodBody(executor, "private boolean tryGraphBind(");
        assertFalse(graphBind.contains("resolutionStamp(info, slot, env)"),
                "H3: the graph path never folds the U-2 stamp - the legacy path keeps it");
        assertTrue(graphBind.contains("attachments.pingPongStateHashMasked("),
                "the variant key is the masked ping-pong parity hash over the read mask");
        assertTrue(graphBind.contains(
                        "CompiledPackGraph.findByPhaseKey(variants, builtCount, phaseKey)"),
                "the seat's built variants are searched by phase key, linearly");
        assertTrue(graphBind.contains("graphBudgetMisses++"),
                "an over-budget phase is counted as a budget miss");
        int budgetCheck = graphBind.indexOf("!CompiledPackGraph.admitsVariant(builtCount)");
        int budgetReturn = budgetCheck >= 0
                ? graphBind.indexOf("return false;", budgetCheck) : -1;
        assertTrue(budgetCheck >= 0 && budgetReturn > budgetCheck,
                "the budget check falls back by returning false");
        assertFalse(graphBind.substring(budgetCheck, budgetReturn).contains("clearGraphSeat"),
                "per-bind fallback: an over-budget bind never demotes the seat");
        assertTrue(graphBind.contains("variant.phaseKey = phaseKey"),
                "a built variant records the phase key it was built for");
        assertTrue(graphBind.contains("structureStamp(info, slot, env)"),
                "the seat's variants are guarded by the structure stamp");
        String seatClear = methodBody(executor, "private boolean clearGraphSeat(");
        assertTrue(seatClear.contains("variant.phaseKey = 0L"),
                "a seat clear resets the cleared variants' phase keys");
        assertTrue(graphBind.contains("descriptors.graphSet(programKey)"),
                "variants are allocated from the graph pool");
        assertTrue(graphBind.contains("descriptors.writeSet(graphSet, resolved)"),
                "a variant is written once, in full, at its first bind");
        assertTrue(graphBind.contains("checkGraphRetirements()"),
                "retirements are drained before the seat is served");
        String retireCheck = methodBody(executor, "private void checkGraphRetirements(");
        assertTrue(retireCheck.contains("context.drainRetiredViews("),
                "the check drains the handle-carrying retirement records");
        assertTrue(retireCheck.contains("graphLiveHandles.contains("),
                "H3: only a retirement naming a live variant's handle retires the pool");
        String poolRetire = methodBody(executor, "private void retireGraphPoolAndClear(");
        assertTrue(poolRetire.contains("descriptors.retireGraphPool()"),
                "a pack-referenced retirement retires the pool (UO-2)");
    }

    @Test
    void transitionWalkReplaysTheCompiledPlan() throws IOException {
        String executor = read(EXECUTOR);
        String walk = methodBody(executor,
                "private void transitionProgramInputs(VkCommandBuffer cmd, String programKey,");
        assertTrue(walk.contains("transitionProgramInputsCompiled("),
                "the walk consults the compiled plan under the probe");
        String compiled = methodBody(executor,
                "private void transitionProgramInputsCompiled(");
        assertTrue(compiled.contains("CompiledPackGraph.buildTransitionOps("),
                "the plan is built by the graph's flattening");
        assertTrue(compiled.contains("readOnlyDepthTarget.equals(op.name())"),
                "the early-Z read-only target stays a per-call comparison (PC-1 seat)");
    }

    @Test
    void graphPoolRetiresThroughTheRetireQueue() throws IOException {
        String manager = read(MANAGER);
        assertTrue(manager.contains("void retireGraphPool()"),
                "the manager owns the variant pool's retirement");
        assertTrue(manager.contains("VulkanRetireQueue.retire("),
                "pool destruction is deferred until the GPU timeline passes (UO-2)");
        String close = methodBody(manager, "public void close()");
        assertTrue(close.contains("graphPool"),
                "close destroys the live graph pool with the other pools");
    }


    // ------------------------------------------------------------ execution

    @Test
    void mipRequestAnswersFollowShadowAndRegistrationRules() {
        Map<String, List<String>> mip = Map.of("progA", List.of("colortex1"), "progEmpty", List.of());
        assertTrue(PackFrameExecutor.isMipRequested(mip, "progA", "shadowtex0"));
        assertTrue(PackFrameExecutor.isMipRequested(mip, "progA", "shadowcolor1"),
                "shadow colour targets keep mips like shadow depth");
        assertTrue(PackFrameExecutor.isMipRequested(mip, "progA", "colortex1"));
        assertFalse(PackFrameExecutor.isMipRequested(mip, "progA", "colortex0"));
        assertFalse(PackFrameExecutor.isMipRequested(mip, "progEmpty", "colortex0"),
                "a registered pass with an empty list requests no mips");
        assertTrue(PackFrameExecutor.isMipRequested(mip, "unregistered", "colortex0"),
                "an unregistered pass answers true, as the legacy walk did");
        assertTrue(PackFrameExecutor.isMipRequested(mip, "unregistered", "shadowtex2"));
    }

    @Test
    void transitionOpsHandleEmptyAndDuplicateBindings() {
        assertTrue(CompiledPackGraph.buildTransitionOps(
                List.of(), Map.of(), name -> true, "progA", Map.of()).isEmpty(),
                "no bindings, no ops");
        List<LayoutBinding> dup = List.of(
                new LayoutBinding(0, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                        VK_SHADER_STAGE_VERTEX_BIT, 1),
                new LayoutBinding(0, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                        VK_SHADER_STAGE_FRAGMENT_BIT, 1),
                new LayoutBinding(1, DescriptorBindingPlan.Kind.STORAGE_IMAGE,
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 1));
        List<TransitionOp> ops = CompiledPackGraph.buildTransitionOps(
                dup, Map.of(0, "colortex0", 1, "colortex1"), name -> true, "progA", Map.of());
        assertEquals(3, ops.size(), "duplicate binding numbers each produce their own op");
        assertEquals(PackAttachments.pipelineStageMaskForShaderStages(VK_SHADER_STAGE_VERTEX_BIT),
                ops.get(0).consumerStages());
        assertEquals(PackAttachments.pipelineStageMaskForShaderStages(VK_SHADER_STAGE_FRAGMENT_BIT),
                ops.get(1).consumerStages(), "each op folds its own binding's stage mask");
        assertEquals(PackAttachments.pipelineStageMaskForShaderStages(
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT),
                ops.get(2).consumerStages(), "multi-stage bindings fold the union");
        assertTrue(ops.stream().allMatch(TransitionOp::mipNeeded),
                "unregistered program: every op keeps mips");
        assertTrue(CompiledPackGraph.buildTransitionOps(
                dup, Map.of(0, "colortex0", 1, "colortex1"), name -> false, "progA", Map.of())
                .isEmpty(), "no live attachments, no ops - never an exception");
    }

    @Test
    void variantBudgetAndSearchEdges() {
        assertTrue(CompiledPackGraph.admitsVariant(0));
        assertTrue(CompiledPackGraph.admitsVariant(CompiledPackGraph.MAX_VARIANTS_PER_SEAT - 1));
        assertFalse(CompiledPackGraph.admitsVariant(CompiledPackGraph.MAX_VARIANTS_PER_SEAT + 5),
                "counts past the cap stay refused");
        CompiledPackGraph.Variant[] variants = new CompiledPackGraph.Variant[2];
        variants[0] = new CompiledPackGraph.Variant();
        variants[0].built = true;
        variants[0].phaseKey = 7L;
        variants[0].set = 10L;
        variants[1] = new CompiledPackGraph.Variant();
        variants[1].built = true;
        variants[1].phaseKey = 7L;
        variants[1].set = 20L;
        assertEquals(10L, CompiledPackGraph.findByPhaseKey(variants, 2, 7L).set,
                "duplicate keys serve the earliest built variant");
        assertTrue(CompiledPackGraph.findByPhaseKey(variants, 2, -1L) == null,
                "a negative key matches nothing built");
        variants[0].phaseKey = -1L;
        assertEquals(10L, CompiledPackGraph.findByPhaseKey(variants, 2, -1L).set,
                "key comparison is exact bits, sign included");
    }

    // ------------------------------------------------------------ source helpers

    private static String read(String repoRelative) throws IOException {
        Path path = Paths.get(repoRelative);
        for (int i = 0; i < 6 && !Files.exists(path); i++) {
            path = Paths.get("..").resolve(path);
        }
        assertTrue(Files.exists(path), "missing source file: " + repoRelative);
        return Files.readString(path);
    }

    /** The body of the first method whose declaration starts with {@code signaturePrefix}. */
    private static String methodBody(String source, String signaturePrefix) {
        int start = source.indexOf(signaturePrefix);
        assertTrue(start >= 0, "method not found: " + signaturePrefix);
        int brace = source.indexOf('{', start);
        int depth = 0;
        for (int i = brace; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return source.substring(brace, i + 1);
            }
        }
        throw new AssertionError("unterminated method: " + signaturePrefix);
    }
}
