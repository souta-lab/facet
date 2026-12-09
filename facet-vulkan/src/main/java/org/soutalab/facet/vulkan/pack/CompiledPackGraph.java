/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.core.shader.DescriptorBindingPlan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The compiled, immutable half of the final-form pack frame graph (design
 * NEON-FINALFORM-2026-12-08 Step 7): everything {@code PackFrameExecutor}
 * used to re-derive on every frame or every pass, precomputed once from
 * registration-time data that cannot change for the executor's lifetime.
 *
 * <p>Two artefacts live here:
 *
 * <ul>
 *   <li><b>Transition plans</b> ({@link TransitionOp}): the per-program input
 *       transition walk of {@code transitionProgramInputs}, flattened at
 *       build time. The legacy walk consulted four registration-time
 *       structures per binding per pass (the layout binding list, the
 *       binding-name map, the attachment tracker's target set, the
 *       mipmapped-input map); all four are fixed once registration ends, so
 *       the flattened op list is exactly the walk's result, in the walk's
 *       order. The one per-call input - the early-Z read-only depth target -
 *       stays a per-call comparison against the op's name.</li>
 *   <li><b>Pre-bound descriptor variants</b> ({@link Variant}): one
 *       dedicated {@code VkDescriptorSet} per flip phase a (program, slot,
 *       slice) seat actually observes, written once with the full resolved
 *       write list and then only bound. The variant key is the seat's flip
 *       phase - the read-side parities of the ping-pong targets the
 *       program can read, packed into a small integer and used as a direct
 *       array index (H3, NEON-FINALFORM 問4-H3) - together with the seat's
 *       structure stamp, the U-2 resolution stamp minus its ping-pong
 *       component. The pair is exactly as strong as the stamp was: the
 *       phase is a lossless compression of the stamp's masked parity
 *       component, and the structure stamp folds every other component
 *       verbatim, so an equal pair means resolution would reproduce the
 *       variant's writes. A ping-pong flip back to a previously seen phase
 *       is served by the set bound for it instead of a fresh resolution
 *       plus a diffed {@code vkUpdateDescriptorSets} into the shared
 *       set.</li>
 * </ul>
 *
 * <p>Variants belong to a descriptor pool generation owned by
 * {@link PackDescriptorManager}: when a view or sampler a live variant
 * actually names is retired, the executor drops the whole table and the
 * manager retires the pool through the retire queue (UO-2: destruction
 * only after the GPU timeline has passed the frames that recorded the
 * binds). Retirements of views no variant names - the common case, as
 * the context retires views for every GL texture in the game - leave the
 * table untouched (H3: the retire condition is limited to changes of
 * pack-referenced views).
 */
final class CompiledPackGraph {

    /** One precomputed input transition of one program, in legacy walk order. */
    record TransitionOp(String name, DescriptorBindingPlan.Kind kind,
                        long consumerStages, boolean mipNeeded) {
    }

    /**
     * Flattens one program's input transitions exactly as the legacy
     * per-call walk derives them: layout bindings in declaration order,
     * bindings with no recorded name or no live attachment skipped, the
     * consumer stage mask folded from the binding's shader stage mask, and
     * the mip answer taken from the same helper the walk consults.
     * Attachment existence is a build-time predicate because the tracker's
     * target set is fixed at construction.
     */
    static List<TransitionOp> buildTransitionOps(
            List<PackDescriptorManager.LayoutBinding> bindings,
            Map<Integer, String> nameByBinding,
            Predicate<String> attachmentExists,
            String programKey,
            Map<String, List<String>> mipmappedInputsByProgram) {
        ArrayList<TransitionOp> ops = new ArrayList<>(bindings.size());
        for (PackDescriptorManager.LayoutBinding binding : bindings) {
            String name = nameByBinding.get(binding.binding());
            if (name == null || !attachmentExists.test(name)) {
                continue;
            }
            switch (binding.kind()) {
                case STORAGE_IMAGE, SAMPLED_IMAGE, COMBINED_IMAGE_SAMPLER -> ops.add(
                        new TransitionOp(name, binding.kind(),
                                PackAttachments.pipelineStageMaskForShaderStages(
                                        binding.stageMask()),
                                PackFrameExecutor.isMipRequested(
                                        mipmappedInputsByProgram, programKey, name)));
                default -> {
                }
            }
        }
        return List.copyOf(ops);
    }

    /**
     * One pre-bound descriptor variant of one (program, slot, slice) seat:
     * the set written for one flip phase, the view and sampler handles its
     * writes name (the seat's pack-referenced retire surface, H3), plus
     * the fallback-census notes its resolution recorded (K-13: a variant
     * hit replays them, so the census keeps counting one fall per bind
     * resolution, exactly as a U-2 stamp hit does).
     */
    static final class Variant {
        long phaseKey;
        long set;
        long[] viewHandles;
        List<PackTextures.FallbackReason> fallbackNotes;
        boolean built;
    }

    /**
     * The per-seat variant budget. A seat's distinct phases are its
     * ping-pong read combinations - a handful in every real pack - and the
     * budget exists so a pathological oscillation degrades to the legacy
     * shared-set path instead of exhausting the variant pool. Variants are
     * never evicted individually (a pool frees sets only whole), so an
     * over-budget seat simply stops admitting new ones.
     */
    static final int MAX_VARIANTS_PER_SEAT = 4;

    /**
     * The built variant carrying exactly {@code phaseKey} among the first
     * {@code builtCount} slots of a seat's table, or {@code null}. The
     * H3 cap revision (H3CAP-NEON-RULING-2026-12-09) keys every seat -
     * whatever its ping-pong selection size k - by the realised phase:
     * the masked ping-pong state hash, a lossless long for selections of
     * at most 64 targets. A seat realises only a handful of distinct
     * phase keys, so the table stays at the variant budget and the search
     * is a short linear scan.
     */
    static Variant findByPhaseKey(Variant[] variants, int builtCount, long phaseKey) {
        for (int i = 0; i < builtCount; i++) {
            if (variants[i].built && variants[i].phaseKey == phaseKey) {
                return variants[i];
            }
        }
        return null;
    }

    /** Whether a seat holding {@code count} built variants may admit one more. */
    static boolean admitsVariant(int count) {
        return count < MAX_VARIANTS_PER_SEAT;
    }

    private CompiledPackGraph() {
    }
}
