/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.HalfResPassPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.UpsampleMode;
import org.soutalab.facet.core.shader.PackImageNames;
import org.soutalab.facet.vulkan.pack.SpirvReflection;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RenderGraph-driven analyzer that selects fullscreen {@link OrderedPass.DeferredPass} and
 * {@link OrderedPass.CompositePass} stages eligible for half-resolution execution paired with
 * depth-guided bilateral or depth+color guided upsampling.
 *
 * <p>Selection is derived strictly from the compiled RenderGraph topology (target read/write
 * edges, forward liveness to {@link OrderedPass.FinalPass}, target persistence, viewport/blend
 * state, and bound depth/shadow samplers) with zero pack-name hardcoding:
 * <ul>
 *   <li><b>Tier 1 (pure auxiliary low-frequency passes)</b>: writes only non-{@code colortex0},
 *       non-persistent ({@code clear == true}), non-self-read targets that do not flow directly
 *       to {@code FinalPass} (overwritten before final or unconsumed by final). Uses
 *       {@link UpsampleMode#DEPTH_BILATERAL} when the pass samples {@code depthtex0}/{@code depthtex1}
 *       (e.g. SSAO) and {@link UpsampleMode#BILINEAR} otherwise (e.g. bloom tile atlases).</li>
 *   <li><b>Tier 2 (volumetric shadow-raymarching composite passes)</b>: a {@code CompositePass}
 *       that reads {@code colortex0}, depth ({@code depthtex0}/{@code depthtex1}), and shadow maps
 *       ({@code shadowtex0}/{@code shadowtex1}), and writes {@code colortex0} (plus optional
 *       auxiliary outputs such as volumetric light or cloud-depth buffers). Reconstructs
 *       {@code colortex0} via {@link UpsampleMode#DEPTH_COLOR_GUIDED} (3x3 depth-weighted
 *       local-linear guided filter against full-res pre-pass {@code colortex0} so high-frequency
 *       surface textures and edges remain native resolution) and auxiliary outputs via
 *       {@link UpsampleMode#DEPTH_BILATERAL}.</li>
 * </ul>
 */
public final class HalfResCompositePlanner {

    private HalfResCompositePlanner() {
    }

    /** Why a candidate (Deferred/Composite) pass was not selected for half-res execution. */
    public record Rejection(String passName, String reason) {

        public Rejection {
            // The planner only builds one from a candidate pass's own name
            // and a named reason (a literal, or a join of the conditions
            // that kept the pass out, non-empty by construction). A
            // directly built rejection with a null or blank half froze
            // unchecked, and the FACET_HALFRES_REJECT readout then named
            // no pass or no reason. Refuse by name where it freezes.
            if (passName == null || passName.isBlank()) {
                throw new IllegalArgumentException(
                        "half-res rejection passName must not be null or blank: " + passName);
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException(
                        "half-res rejection reason must not be null or blank: " + reason);
            }
        }
    }

    /** Plans plus the per-pass rejection readout for every unselected candidate pass. */
    public record Analysis(Map<String, HalfResPassPlan> plans, List<Rejection> rejections) {

        public Analysis {
            // Freeze both tables as built, in pass order: the planner's
            // result map is its working LinkedHashMap, and handing it out
            // live (analyze() returns plans() directly) would let any
            // holder rewrite which passes run at half resolution after
            // the analysis was made. Rejections were already copied at
            // the construction site; plans was not.
            plans = Collections.unmodifiableMap(new LinkedHashMap<>(plans));
            rejections = List.copyOf(rejections);
        }
    }

    /**
     * Analyzes the compiled pass list and returns a map of {@code passName -> HalfResPassPlan}
     * for every pass eligible for half-resolution execution.
     */
    public static Map<String, HalfResPassPlan> analyze(
            List<RenderTargetSpec> renderTargets,
            List<OrderedPass> passes,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            Set<String> storageTargets) {
        return analyzeDetailed(renderTargets, passes, namedBindings, storageTargets).plans();
    }

    /**
     * Like {@link #analyze} but also returns, for every Deferred/Composite pass that was
     * <em>not</em> selected, the concrete reason it fell out (output disqualifier, tier-1
     * exclusion, or which tier-2 conditions were missing). This is the readout behind the
     * {@code FACET_HALFRES_REJECT} log line: without it an unplanned Comp/BSL pass is
     * indistinguishable from a pass the planner never saw.
     */
    public static Analysis analyzeDetailed(
            List<RenderTargetSpec> renderTargets,
            List<OrderedPass> passes,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            Set<String> storageTargets) {
        List<Rejection> rejections = new java.util.ArrayList<>();
        Map<String, RenderTargetSpec> targetByName = new HashMap<>();
        for (RenderTargetSpec spec : renderTargets) {
            targetByName.put(spec.name(), spec);
        }
        Set<String> canonicalStorage = new HashSet<>();
        if (storageTargets != null) {
            for (String s : storageTargets) {
                canonicalStorage.add(PackImageNames.canonical(s));
            }
        }

        // Map pass name -> fragment SPIR-V words so we can filter declared bindings down to
        // samplers actually loaded in the compiled SPIR-V (shared headers like Complementary's
        // uniforms.glsl declare every colortex*/depthtex*/shadowtex* in every pass).
        Map<String, int[]> fragWordsByPass = new HashMap<>();
        for (OrderedPass pass : passes) {
            if (pass.program().isPresent() && pass.program().get().fragmentWords() != null) {
                fragWordsByPass.put(pass.name(), pass.program().get().fragmentWords());
            }
        }

        // Pre-compute canonical bound input targets actually used per pass.
        Map<String, Set<String>> boundInputsByPass = new HashMap<>();
        if (namedBindings != null) {
            for (Map.Entry<String, List<NamedDescriptorBinding>> entry : namedBindings.entrySet()) {
                Set<Integer> usedBindings = SpirvReflection.usedUniformConstantBindings(
                        fragWordsByPass.get(entry.getKey()));
                Set<String> names = new HashSet<>();
                for (NamedDescriptorBinding b : entry.getValue()) {
                    if (b.name() == null || b.name().isEmpty()) {
                        continue;
                    }
                    if (usedBindings != null && !usedBindings.contains(b.binding())) {
                        continue;
                    }
                    String canonical = PackImageNames.canonical(b.name());
                    if (b.kind() != org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                        canonical = PackImageNames.hardwareSamplerTarget(canonical);
                    }
                    names.add(canonical);
                }
                boundInputsByPass.put(entry.getKey(), names);
            }
        }

        Map<String, HalfResPassPlan> result = new LinkedHashMap<>();
        for (int i = 0; i < passes.size(); i++) {
            OrderedPass pass = passes.get(i);
            boolean isDeferred = pass instanceof OrderedPass.DeferredPass;
            boolean isComposite = pass instanceof OrderedPass.CompositePass;
            if (!isDeferred && !isComposite) {
                continue;
            }
            if (pass.program().isEmpty()) {
                rejections.add(new Rejection(pass.name(), "no-program"));
                continue;
            }
            PackExecutionPlan.PassViewport viewport = isDeferred
                    ? ((OrderedPass.DeferredPass) pass).viewport()
                    : ((OrderedPass.CompositePass) pass).viewport();
            BlendStateSpec blendSpec = isDeferred
                    ? ((OrderedPass.DeferredPass) pass).blendSpec()
                    : ((OrderedPass.CompositePass) pass).blendSpec();

            if (!viewport.isFull() || hasEnabledBlend(blendSpec)) {
                List<String> why = new java.util.ArrayList<>();
                if (!viewport.isFull()) {
                    why.add("viewport-not-full");
                }
                if (hasEnabledBlend(blendSpec)) {
                    why.add("blend-enabled");
                }
                rejections.add(new Rejection(pass.name(), String.join(",", why)));
                continue;
            }
            List<String> outputs = pass.outputTargets();
            if (outputs.isEmpty()) {
                rejections.add(new Rejection(pass.name(), "no-outputs"));
                continue;
            }

            // Reject if any output is depth, storage, already sub-resolution, or directly reaches FinalPass.
            String disqualifyReason = null;
            boolean writesColor0 = false;
            boolean writesPersistent = false;
            for (String out : outputs) {
                String canonical = PackImageNames.canonical(out);
                RenderTargetSpec spec = targetByName.get(canonical);
                if (spec == null) {
                    disqualifyReason = "output-unknown:" + canonical;
                    break;
                }
                if (spec.kind() == RenderTargetSpec.Kind.DEPTH_TEXTURE) {
                    disqualifyReason = "output-depth:" + canonical;
                    break;
                }
                if (spec.kind() == RenderTargetSpec.Kind.SHADOW_MAP) {
                    disqualifyReason = "output-shadow:" + canonical;
                    break;
                }
                if (canonicalStorage.contains(canonical)) {
                    disqualifyReason = "output-storage:" + canonical;
                    break;
                }
                if (isAlreadyScaled(spec)) {
                    disqualifyReason = "output-already-scaled:" + canonical;
                    break;
                }
                if (reachesFinalPassDirectly(i, canonical, passes, boundInputsByPass)) {
                    disqualifyReason = "output-reaches-final:" + canonical;
                    break;
                }
                if ("colortex0".equals(canonical)) {
                    writesColor0 = true;
                }
                if (!spec.clear()) {
                    writesPersistent = true;
                }
            }
            if (disqualifyReason != null) {
                rejections.add(new Rejection(pass.name(), disqualifyReason));
                continue;
            }

            Set<String> boundInputs = boundInputsByPass.getOrDefault(pass.name(), Set.of());
            boolean readsDepth = boundInputs.contains("depthtex0") || boundInputs.contains("depthtex1");
            boolean readsShadow = boundInputs.contains("shadowtex0") || boundInputs.contains("shadowtex1");
            boolean readsColor0 = boundInputs.contains("colortex0");

            boolean selfReadsOutput = false;
            for (String out : outputs) {
                if (boundInputs.contains(PackImageNames.canonical(out))) {
                    selfReadsOutput = true;
                    break;
                }
            }

            // Tier 1: pure auxiliary low-frequency pass (no colortex0, no persistent history, no self-feedback).
            if (!writesColor0 && !writesPersistent && !selfReadsOutput) {
                UpsampleMode mode = readsDepth ? UpsampleMode.DEPTH_BILATERAL : UpsampleMode.BILINEAR;
                Map<String, UpsampleMode> upsamples = new LinkedHashMap<>();
                for (String out : outputs) {
                    upsamples.put(PackImageNames.canonical(out), mode);
                }
                String reason = readsDepth ? "tier1-aux-depth-lowfreq" : "tier1-aux-lowfreq";
                result.put(pass.name(), new HalfResPassPlan(
                        HalfResPassPlan.DEFAULT_SCALE, upsamples, false, 1, reason));
                continue;
            }

            // Tier 2: volumetric shadow-raymarching CompositePass that reads colortex0 + depth + shadow,
            // flips colortex0 (preserving full-res pre-pass colortex0 for guided upsample), and reads
            // colortex0 via point-sampled texelFetch (OpImageFetch) so half-res outputs align 1:1 with
            // full-res guide texels (2*q+1) without softening high-frequency textures (e.g. grass/leaves).
            if (isComposite && writesColor0 && readsColor0 && readsDepth && readsShadow
                    && containsCanonical(((OrderedPass.CompositePass) pass).flipTargets(), "colortex0")
                    && readsColor0ViaImageFetch(pass.name(), fragWordsByPass.get(pass.name()), namedBindings)) {
                Map<String, UpsampleMode> upsamples = new LinkedHashMap<>();
                for (String out : outputs) {
                    String canonical = PackImageNames.canonical(out);
                    if ("colortex0".equals(canonical)) {
                        upsamples.put(canonical, UpsampleMode.DEPTH_COLOR_GUIDED);
                    } else {
                        upsamples.put(canonical, UpsampleMode.DEPTH_BILATERAL);
                    }
                }
                result.put(pass.name(), new HalfResPassPlan(
                        HalfResPassPlan.DEFAULT_SCALE, upsamples, false, 2,
                        "tier2-composite-volumetric-shadow"));
                continue;
            }

            // Neither tier applied: record exactly which conditions kept this pass out.
            List<String> why = new java.util.ArrayList<>();
            if (writesColor0) {
                why.add("writes-colortex0");
            }
            if (writesPersistent) {
                why.add("writes-persistent-output");
            }
            if (selfReadsOutput) {
                why.add("self-reads-output");
            }
            if (!isComposite) {
                why.add("tier2-needs-composite");
            }
            if (!readsColor0) {
                why.add("tier2-no-colortex0-read");
            }
            if (!readsDepth) {
                why.add("tier2-no-depth-read");
            }
            if (!readsShadow) {
                why.add("tier2-no-shadow-read");
            }
            boolean flipsColor0 = isComposite
                    && containsCanonical(((OrderedPass.CompositePass) pass).flipTargets(), "colortex0");
            if (!flipsColor0) {
                why.add("tier2-no-colortex0-flip");
            }
            if (!readsColor0ViaImageFetch(pass.name(), fragWordsByPass.get(pass.name()), namedBindings)) {
                why.add("tier2-colortex0-not-imagefetch");
            }
            rejections.add(new Rejection(pass.name(), String.join(",", why)));
        }
        return new Analysis(result, List.copyOf(rejections));
    }

    private static boolean readsColor0ViaImageFetch(
            String passName,
            int[] fragWords,
            Map<String, List<NamedDescriptorBinding>> namedBindings) {
        if (namedBindings == null) {
            return false;
        }
        List<NamedDescriptorBinding> list = namedBindings.get(passName);
        if (list == null) {
            return false;
        }
        for (NamedDescriptorBinding b : list) {
            if (b.name() != null && "colortex0".equals(PackImageNames.canonical(b.name()))) {
                if (SpirvReflection.usesImageFetchOnBinding(fragWords, b.binding())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isAlreadyScaled(RenderTargetSpec spec) {
        return spec.sizeScale() < 1.0f
                || spec.sizeScaleY() < 1.0f
                || spec.fixedWidth() > 0
                || spec.fixedHeight() > 0;
    }

    private static boolean hasEnabledBlend(BlendStateSpec blendSpec) {
        if (blendSpec == null) {
            return false;
        }
        for (AttachmentBlendSpec att : blendSpec.attachments()) {
            if (att.blendEnabled()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Forward liveness check: returns true if {@code target} written by {@code passes.get(producerIndex)}
     * can reach {@link OrderedPass.FinalPass} without being fully overwritten by an intervening opaque pass.
     */
    private static boolean reachesFinalPassDirectly(
            int producerIndex,
            String target,
            List<OrderedPass> passes,
            Map<String, Set<String>> boundInputsByPass) {
        for (int j = producerIndex + 1; j < passes.size(); j++) {
            OrderedPass next = passes.get(j);
            if (next instanceof OrderedPass.FinalPass finalPass) {
                Set<String> finalBound = boundInputsByPass.getOrDefault(finalPass.name(), Set.of());
                if (!finalBound.isEmpty()) {
                    return finalBound.contains(target);
                }
                for (String in : finalPass.inputTargets()) {
                    if (target.equals(PackImageNames.canonical(in))) {
                        return true;
                    }
                }
                return false;
            }
            if (next instanceof OrderedPass.DeferredPass d) {
                if (d.viewport().isFull() && !hasEnabledBlend(d.blendSpec())
                        && containsCanonical(d.outputTargets(), target)) {
                    return false;
                }
            } else if (next instanceof OrderedPass.CompositePass c) {
                if (c.viewport().isFull() && !hasEnabledBlend(c.blendSpec())
                        && containsCanonical(c.outputTargets(), target)) {
                    return false;
                }
            }
        }
        return false;
    }

    private static boolean containsCanonical(List<String> list, String target) {
        for (String s : list) {
            if (target.equals(PackImageNames.canonical(s))) {
                return true;
            }
        }
        return false;
    }
}
