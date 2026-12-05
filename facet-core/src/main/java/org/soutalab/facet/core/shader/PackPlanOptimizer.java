package org.soutalab.facet.core.shader;

import org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The load-time RenderGraph optimizer for {@link PackExecutionPlan} (q-facet-v040-0195,
 * stage 1): a pure pass over the compiler's assembled plan, run once per pack load before
 * the plan reaches the executor. It derives three things from the pass list's declared
 * read/write edges - the same edges the executor binds - and applies the two
 * transformations that are provably behaviour-preserving from those edges alone:
 *
 * <ol>
 *   <li><b>Target lifetime analysis.</b> For every named target, the first/last pass
 *   index that writes it and the first/last that reads it. The intervals are the input
 *   the slab's disjoint-lifetime aliasing reasons about; computing them here, once, at
 *   load time keeps the derivation in one place instead of re-deriving them at
 *   attachment-build time.</li>
 *   <li><b>Dead target pruning.</b> A render target no pass reads, writes, flips or
 *   mip-samples is never bound by the executor, so allocating it in the transient slab
 *   is pure waste and it is removed from the plan. The executor also addresses a fixed
 *   vocabulary of targets by hardcoded name (the {@code colortex*} / {@code depthtex*} /
 *   {@code shadowtex*} / {@code shadowcolor*} families: the depth snapshots, the centre
 *   depth sample, the shadow snapshot), so a target in one of those families is always
 *   kept, referenced or not - pruning is restricted to names outside the fixed
 *   vocabulary, where the pass list is the complete record of use.</li>
 *   <li><b>Redundant barrier elimination.</b> A pass carries the global
 *   {@code synchronization2} barrier that must precede it. For a fullscreen graphics
 *   pass (begin / prepare / shadow-composite / deferred / composite / final) whose
 *   declared target accesses hazard against <em>no</em> earlier pass - it reads nothing
 *   an earlier pass wrote, and writes nothing an earlier pass read or wrote - that
 *   barrier orders no target traffic at all, and it is replaced with
 *   {@link BarrierSpec#NONE}. Three exclusions keep the rule inside what the target
 *   edges can prove: the first pass is never eliminated, because its barrier is the
 *   chain's entry edge against frame work the plan does not list (the terrain and
 *   shadow recording ahead of the chain, the previous frame's use of the targets);
 *   terrain-bearing passes (shadow / gbuffer / hand) are never
 *   touched, because their ordering also covers terrain-side state the pass lists do
 *   not declare; and no barrier is eliminated while a compute edge is pending - a
 *   compute pass's SSBO writes reach later graphics passes through descriptors the
 *   target lists do not name, and the first kept graphics barrier after the compute
 *   passes is what orders them, so elimination resumes only after such a barrier has
 *   been kept.</li>
 * </ol>
 *
 * <p>What stage 1 deliberately does not do: narrow a kept barrier's stage/access masks
 * (the compiler's {@code BarrierTracker} constants already encode the per-edge-kind
 * shapes, and narrowing needs per-kind mask semantics the plan does not carry), fuse
 * passes, or reschedule compute onto an async queue. Those are later stages of the
 * same item; the analysis here is the substrate they will consume.
 *
 * <p>The pack's appearance is invariant under both transformations: pruning removes
 * only targets nothing binds, and an eliminated barrier ordered no access the plan
 * declares.
 */
public final class PackPlanOptimizer {

    private PackPlanOptimizer() {
    }

    /**
     * One target's lifetime over the plan's pass list: pass indices of its first and
     * last write and its first and last read. An index of -1 means the event never
     * happens; a target with all four at -1 is referenced by no pass.
     */
    public record TargetLifetime(int firstWrite, int lastWrite, int firstRead, int lastRead) {

        public static final TargetLifetime UNREFERENCED = new TargetLifetime(-1, -1, -1, -1);

        /** {@return whether any pass reads or writes the target}. */
        public boolean referenced() {
            return this.firstWrite >= 0 || this.firstRead >= 0;
        }

        /** {@return the first pass index that reads or writes the target, or -1}. */
        public int firstUse() {
            int first = Integer.MAX_VALUE;
            if (this.firstWrite >= 0) {
                first = Math.min(first, this.firstWrite);
            }
            if (this.firstRead >= 0) {
                first = Math.min(first, this.firstRead);
            }
            return first == Integer.MAX_VALUE ? -1 : first;
        }

        /** {@return the last pass index that reads or writes the target, or -1}. */
        public int lastUse() {
            return Math.max(this.lastWrite, this.lastRead);
        }
    }

    /**
     * The optimizer's output: the plan's (possibly pruned) target list, the pass list
     * with eliminated barriers replaced, the lifetime of every named target the pass
     * list mentions, and the names of what changed, for the compiler's load log.
     */
    public record Result(
            List<RenderTargetSpec> renderTargets,
            List<OrderedPass> passes,
            Map<String, TargetLifetime> lifetimes,
            List<String> prunedTargetNames,
            List<String> eliminatedBarrierPassNames) {

        public Result {
            renderTargets = List.copyOf(renderTargets);
            passes = List.copyOf(passes);
            lifetimes = Map.copyOf(lifetimes);
            prunedTargetNames = List.copyOf(prunedTargetNames);
            eliminatedBarrierPassNames = List.copyOf(eliminatedBarrierPassNames);
        }
    }

    /**
     * Name prefixes the executor addresses directly, outside any pass list (the depth
     * snapshot aliases, the centre-depth sample, the shadow snapshot and the readback
     * probes). A target in one of these families is load-bearing by name and is never
     * pruned.
     */
    private static final List<String> EXECUTOR_ADDRESSED_PREFIXES =
            List.of("colortex", "depthtex", "shadowtex", "shadowcolor");

    /**
     * Runs the optimizer over one assembled plan.
     *
     * @param targets the compiler's render target list (not mutated)
     * @param passes  the compiler's ordered pass list (not mutated)
     * @return the optimized lists plus the lifetime analysis and the change report
     */
    public static Result optimize(List<RenderTargetSpec> targets, List<OrderedPass> passes) {
        Map<String, TargetLifetime> lifetimes = computeLifetimes(passes);

        List<RenderTargetSpec> keptTargets = new ArrayList<>(targets.size());
        List<String> pruned = new ArrayList<>();
        for (RenderTargetSpec spec : targets) {
            TargetLifetime lifetime = lifetimes.getOrDefault(spec.name(), TargetLifetime.UNREFERENCED);
            if (!lifetime.referenced() && !isExecutorAddressed(spec.name())) {
                pruned.add(spec.name());
            } else {
                keptTargets.add(spec);
            }
        }

        List<OrderedPass> optimizedPasses = new ArrayList<>(passes.size());
        List<String> eliminated = new ArrayList<>();
        Map<String, Integer> lastWrite = new HashMap<>();
        Map<String, Integer> lastRead = new HashMap<>();
        boolean computeEdgePending = false;
        for (int i = 0; i < passes.size(); i++) {
            OrderedPass pass = passes.get(i);
            boolean hazard = hasHazard(pass, lastWrite, lastRead);
            // The first pass is never eliminated: its barrier is the chain's entry
            // edge against frame work the plan does not list (the terrain and shadow
            // recording ahead of the fullscreen chain, and the previous frame's use
            // of the same targets). Keeping it is also what makes later eliminations
            // sound for targets only unlisted predecessors touched: that work is
            // ordered before the chain by this barrier, and no listed pass between
            // here and the eliminated edge accesses the target (the hazard check).
            boolean drop = i > 0 && !computeEdgePending && !hazard && isBarrierEliminable(pass)
                    && !BarrierSpec.NONE.equals(pass.barrier());
            if (drop) {
                optimizedPasses.add(withBarrier(pass, BarrierSpec.NONE));
                eliminated.add(pass.name());
            } else {
                optimizedPasses.add(pass);
                if (!(pass instanceof OrderedPass.ComputePass)
                        && !BarrierSpec.NONE.equals(pass.barrier())) {
                    // A kept, non-empty barrier on a graphics edge is what orders an
                    // outstanding compute edge; a pass whose barrier was already NONE
                    // orders nothing and leaves the edge pending, exactly like an
                    // elimination does.
                    computeEdgePending = false;
                }
            }
            if (pass instanceof OrderedPass.ComputePass) {
                computeEdgePending = true;
            }
            for (String input : pass.inputTargets()) {
                lastRead.put(input, i);
            }
            for (String output : pass.outputTargets()) {
                lastWrite.put(output, i);
            }
        }
        return new Result(keptTargets, optimizedPasses, lifetimes, pruned, eliminated);
    }

    /**
     * Computes every mentioned target's lifetime. A target counts as referenced when a
     * pass reads it, writes it, flips it or mip-samples it: the flip and mip lists are
     * part of a pass's declared target use even where they repeat the input/output
     * lists, and counting them keeps pruning conservative in exactly the direction the
     * executor binds.
     */
    private static Map<String, TargetLifetime> computeLifetimes(List<OrderedPass> passes) {
        // name -> {firstWrite, lastWrite, firstRead, lastRead}
        Map<String, int[]> spans = new LinkedHashMap<>();
        for (int i = 0; i < passes.size(); i++) {
            OrderedPass pass = passes.get(i);
            for (String output : pass.outputTargets()) {
                int[] span = spans.computeIfAbsent(output, name -> new int[]{-1, -1, -1, -1});
                if (span[0] < 0) {
                    span[0] = i;
                }
                span[1] = i;
            }
            List<String> reads = new ArrayList<>(pass.inputTargets());
            reads.addAll(pass.mipmappedInputs());
            for (String input : reads) {
                int[] span = spans.computeIfAbsent(input, name -> new int[]{-1, -1, -1, -1});
                if (span[2] < 0) {
                    span[2] = i;
                }
                span[3] = i;
            }
            for (String flip : flipTargetsOf(pass)) {
                // A flip target is written by the swap even where the pass's output
                // list does not repeat it: count it as a write so it stays referenced.
                int[] span = spans.computeIfAbsent(flip, name -> new int[]{-1, -1, -1, -1});
                if (span[0] < 0) {
                    span[0] = i;
                }
                span[1] = i;
            }
        }
        Map<String, TargetLifetime> lifetimes = new LinkedHashMap<>();
        spans.forEach((name, span) -> lifetimes.put(name,
                new TargetLifetime(span[0], span[1], span[2], span[3])));
        return lifetimes;
    }

    private static List<String> flipTargetsOf(OrderedPass pass) {
        return switch (pass) {
            case OrderedPass.BeginPass begin -> begin.flipTargets();
            case OrderedPass.ShadowCompositePass shadowComposite -> shadowComposite.flipTargets();
            case OrderedPass.PreparePass prepare -> prepare.flipTargets();
            case OrderedPass.DeferredPass deferred -> deferred.flipTargets();
            case OrderedPass.CompositePass composite -> composite.flipTargets();
            default -> List.of();
        };
    }

    private static boolean isExecutorAddressed(String name) {
        for (String prefix : EXECUTOR_ADDRESSED_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return whether {@code pass}' declared accesses hazard against earlier passes}:
     * it reads a target an earlier pass wrote (RAW), or writes a target an earlier pass
     * wrote (WAW) or read since that target's last write (WAR).
     */
    private static boolean hasHazard(OrderedPass pass, Map<String, Integer> lastWrite,
            Map<String, Integer> lastRead) {
        for (String input : pass.inputTargets()) {
            if (lastWrite.getOrDefault(input, -1) >= 0) {
                return true;
            }
        }
        for (String output : pass.outputTargets()) {
            int written = lastWrite.getOrDefault(output, -1);
            if (written >= 0) {
                return true;
            }
            if (lastRead.getOrDefault(output, -1) > written) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return whether {@code pass} is a fullscreen graphics pass whose barrier the
     * target edges alone can judge}. Terrain-bearing and copy passes are excluded:
     * their ordering covers state outside the declared target lists.
     */
    private static boolean isBarrierEliminable(OrderedPass pass) {
        return pass instanceof OrderedPass.BeginPass
                || pass instanceof OrderedPass.PreparePass
                || pass instanceof OrderedPass.ShadowCompositePass
                || pass instanceof OrderedPass.DeferredPass
                || pass instanceof OrderedPass.CompositePass
                || pass instanceof OrderedPass.FinalPass;
    }

    /** {@return {@code pass} rebuilt with {@code barrier}; only called for eliminable kinds}. */
    private static OrderedPass withBarrier(OrderedPass pass, BarrierSpec barrier) {
        return switch (pass) {
            case OrderedPass.BeginPass begin -> new OrderedPass.BeginPass(begin.name(), begin.spirv(),
                    begin.inputTargets(), begin.outputTargets(), barrier, begin.flipTargets(),
                    begin.viewport());
            case OrderedPass.PreparePass prepare -> new OrderedPass.PreparePass(prepare.name(),
                    prepare.spirv(), prepare.inputTargets(), prepare.outputTargets(), barrier,
                    prepare.flipTargets(), prepare.viewport(), prepare.blendSpec());
            case OrderedPass.ShadowCompositePass shadowComposite -> new OrderedPass.ShadowCompositePass(
                    shadowComposite.name(), shadowComposite.spirv(), shadowComposite.inputTargets(),
                    shadowComposite.outputTargets(), barrier, shadowComposite.flipTargets(),
                    shadowComposite.viewport());
            case OrderedPass.DeferredPass deferred -> new OrderedPass.DeferredPass(deferred.name(),
                    deferred.spirv(), deferred.inputTargets(), deferred.outputTargets(), barrier,
                    deferred.flipTargets(), deferred.viewport(), deferred.blendSpec(),
                    deferred.mipmappedInputs());
            case OrderedPass.CompositePass composite -> new OrderedPass.CompositePass(composite.name(),
                    composite.spirv(), composite.inputTargets(), composite.outputTargets(), barrier,
                    composite.flipTargets(), composite.viewport(), composite.blendSpec(),
                    composite.mipmappedInputs());
            case OrderedPass.FinalPass fin -> new OrderedPass.FinalPass(fin.name(), fin.spirv(),
                    fin.inputTargets(), barrier, fin.viewport(), fin.blendSpec(),
                    fin.mipmappedInputs());
            default -> pass;
        };
    }
}
