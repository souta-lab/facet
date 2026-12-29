/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.soutalab.facet.shader.uniforms.PackStateBucket;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-program state-bucket variant table for pack fragment modules
 * (SPEC-CONST-SCOPE-2026-12-06 seat 1, q-facet-v040-0460): each registered
 * program keeps its base (unfolded) fragment words and its lowered source;
 * the variant for a {@link PackStateBucket} is produced lazily by folding
 * exactly the fields that are zero in that bucket
 * ({@link PackStateBucket#zeroFoldFields}) with
 * {@link SpirvStateFoldPass}, and cached for the pack's lifetime.
 *
 * <p>Value-exactness contract: a variant for bucket B may only be bound on
 * frames whose {@link PackStateBucket#of} equals B. On such frames every
 * folded field carries exactly zero in the live uniform block, so the
 * variant computes bit-identical output to the base module (the fold only
 * rewrites loads of those fields to the zero constant of the same type).
 *
 * <p>The base module stays the fallback for every bucket: a program whose
 * lowered source carries no foldable block, or a bucket never requested,
 * costs nothing. Variant production is a pure word transform over the
 * already-compiled base words - no GLSL recompile - so a bucket transition
 * never stalls on shaderc; the executor may bind the base module until the
 * requested variant is present.
 */
public final class PackStateVariants {

    private record BaseModule(int[] fragWords, String loweredFragment) {
    }

    private final Map<String, BaseModule> baseModules = new ConcurrentHashMap<>();
    private final Map<String, Map<Integer, int[]>> variants = new ConcurrentHashMap<>();

    /** Registers one program's base fragment module and its lowered source. */
    public void register(String programName, int[] baseFragWords, String loweredFragment) {
        if (programName == null || baseFragWords == null) {
            return;
        }
        baseModules.put(programName, new BaseModule(baseFragWords, loweredFragment));
        // Re-registration replaces the base (the half-res recompile seat
        // re-registers its pass key and the later registration must win),
        // so variants folded from the previous base are stale: drop the
        // key's cached variants with it and let the next ask refold from
        // the new base. Other keys' variants are untouched.
        variants.remove(programName);
    }

    public boolean isRegistered(String programName) {
        return baseModules.containsKey(programName);
    }

    /**
     * The fragment words of {@code programName} specialized for
     * {@code bucket}: the base words when the program is unregistered or
     * its lowered source carries no foldable member for the bucket, else
     * the (cached) folded variant. Never returns {@code null} for a
     * registered program.
     */
    public int[] wordsFor(String programName, int bucket) {
        BaseModule base = baseModules.get(programName);
        if (base == null) {
            return null;
        }
        // Probe both tables get-first: computeIfAbsent synchronizes on the
        // bin head even when the entry is already present, and the inner
        // lambda captures base, so it allocated on every ask. The steady
        // state is a hit at both levels - a program's variant for the
        // current bucket was folded on an earlier pipeline resolution - so
        // it now costs two plain gets. computeIfAbsent stays for a first
        // sight at either level, so racing first sights still meet there
        // and fold at most once per (program, bucket).
        Map<Integer, int[]> byBucket = variants.get(programName);
        if (byBucket != null) {
            int[] cached = byBucket.get(bucket);
            if (cached != null) {
                return cached;
            }
        }
        return variants.computeIfAbsent(programName, name -> new ConcurrentHashMap<>())
                .computeIfAbsent(bucket, b -> fold(base, b));
    }

    private static int[] fold(BaseModule base, int bucket) {
        SpirvStateFoldPass.FoldTarget target = SpirvStateFoldPass.resolveTarget(
                base.loweredFragment(), PackStateBucket.zeroFoldFields(bucket));
        if (target == null) {
            return base.fragWords();
        }
        return SpirvStateFoldPass.fold(base.fragWords(), target.binding(), target.memberIndices())
                .words();
    }

    /** Number of materialized (program, bucket) variants; diagnostics and tests. */
    public int variantCount() {
        int count = 0;
        for (Map<Integer, int[]> byBucket : variants.values()) {
            count += byBucket.size();
        }
        return count;
    }
}
