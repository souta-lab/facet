package org.soutalab.facet.vulkan;

/**
 * Draw-time sample audit for q-facet-v040-0906 (the pack-off all-black terrain
 * that survived PR #865 and the binding-7 device readback): the device content
 * of the light map mirror is proven full (FACET_BINDING7_READBACK nonzeroTexels
 * 256/256, q-facet-v040-0904), yet the presented frame stays black
 * (blackFraction 0.813), so the seat moved downstream of the texture - to what
 * the draw actually samples. Three facts nobody had measured together:
 *
 * <ul>
 *   <li>The terrain pass is handed the light map's <b>view handle only</b>:
 *       {@code Lane1TerrainFrontend.recordPass} receives the atlas view AND the
 *       atlas key (view plus generation), but for the light map only the view.
 *       The persistent-descriptor rewrite check therefore cannot see a light
 *       map generation change behind a standing view handle.</li>
 *   <li>The descriptor tuple actually written per slot, against the tuple the
 *       pass was handed - a generation drift with no rewrite is a stale
 *       descriptor by construction.</li>
 *   <li>The mirror the refresh seat just re-supplied (view, key, level-0 write
 *       count), against the view the pass was handed - a hand-in that names a
 *       different object than the funnel's mirror is a routing seat, not a
 *       sampling seat.</li>
 * </ul>
 *
 * The light map itself is sampled in the VERTEX stage
 * ({@code textureLod(lightMap, lightUv, 0.0)} folded into fragColor), so a
 * descriptor/sampler mismatch presents exactly as observed: geometry and atlas
 * correct, light contribution zero. Interpretation of the census line:
 * {@code staleKeyOnly} &gt; 0 pins the generation-blind rewrite check;
 * {@code staleView} &gt; 0 pins a missed rewrite; {@code mirrorMismatch} &gt; 0
 * pins the hand-in routing; all zero with a still-black frame clears the
 * descriptor family entirely and moves the seat to the sampler object or the
 * lightUv field itself (the vertex capture is the successor instrument).
 * Opt-in only, through the consolidated probes switch:
 * {@code -Dfacet.debug.probes=facet.debug.drawSampleAudit}. Diagnostic-only;
 * never throws into the frame it measures.
 */
public final class DrawSampleAudit {

    private static final boolean ENABLED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.drawSampleAudit");

    private static final int MAX_SLOTS = 8;
    private static final int PRINT_EVERY = 600;
    private static final int STALE_PRINT_FIRST = 8;

    // The funnel mirror as the refresh seat last saw it.
    private static long mirrorView;
    private static long mirrorKey;
    private static long mirrorWrites;
    private static boolean mirrorSeen;

    // Per-slot shadow of the tuple the descriptor write actually carried:
    // {atlasView, atlasKey, lightmapView, lightmapKey}.
    private static final long[][] written = new long[MAX_SLOTS][4];
    private static final boolean[] writtenSet = new boolean[MAX_SLOTS];

    private static long passes;
    private static long writes;
    private static long staleKeyOnly;
    private static long staleView;
    private static long mirrorMismatch;
    private static long lastLightmapView;
    private static long lastLightmapKey;
    private static long lastLightmapSampler;

    private DrawSampleAudit() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    /** Refresh seat: the funnel's own light map mirror, after the re-supply. */
    public static void noteMirror(VulkanGlTexture mirror) {
        if (!ENABLED || mirror == null) {
            return;
        }
        mirrorView = mirror.view();
        mirrorKey = mirror.key();
        mirrorWrites = mirror.facet$levelWrites(0);
        mirrorSeen = true;
    }

    /**
     * Pass seat: the tuple this pass was handed, and whether the descriptor
     * write for this slot actually ran for it.
     */
    public static void notePass(int slot, long atlasView, long atlasKey,
                                long lightmapView, long lightmapKey,
                                long lightmapSampler, boolean rewritten) {
        if (!ENABLED) {
            return;
        }
        passes++;
        lastLightmapView = lightmapView;
        lastLightmapKey = lightmapKey;
        lastLightmapSampler = lightmapSampler;
        if (mirrorSeen && lightmapView != mirrorView) {
            mirrorMismatch++;
        }
        int s = slot >= 0 && slot < MAX_SLOTS ? slot : 0;
        String verdict = classify(writtenSet[s], written[s], atlasView, atlasKey,
                lightmapView, lightmapKey, rewritten);
        switch (verdict) {
            case "WRITE" -> {
                writes++;
                written[s][0] = atlasView;
                written[s][1] = atlasKey;
                written[s][2] = lightmapView;
                written[s][3] = lightmapKey;
                writtenSet[s] = true;
            }
            case "STALE_KEY_ONLY" -> {
                staleKeyOnly++;
                if (staleKeyOnly <= STALE_PRINT_FIRST || staleKeyOnly % PRINT_EVERY == 0) {
                    System.out.println("[Facet] FACET_DRAWSAMPLE_AUDIT stale=KEY_ONLY slot=" + s
                            + " lightView=" + Long.toHexString(lightmapView)
                            + " writtenKey=" + Long.toHexString(written[s][3])
                            + " handedKey=" + Long.toHexString(lightmapKey)
                            + " count=" + staleKeyOnly);
                }
            }
            case "STALE_VIEW" -> {
                staleView++;
                if (staleView <= STALE_PRINT_FIRST || staleView % PRINT_EVERY == 0) {
                    System.out.println("[Facet] FACET_DRAWSAMPLE_AUDIT stale=VIEW slot=" + s
                            + " writtenLightView=" + Long.toHexString(written[s][2])
                            + " handedLightView=" + Long.toHexString(lightmapView)
                            + " count=" + staleView);
                }
            }
            default -> {
                // MATCH: the written tuple is the handed tuple; nothing to say.
            }
        }
        if (passes % PRINT_EVERY == 0) {
            System.out.println("[Facet] FACET_DRAWSAMPLE_AUDIT passes=" + passes
                    + " writes=" + writes
                    + " staleKeyOnly=" + staleKeyOnly
                    + " staleView=" + staleView
                    + " mirrorMismatch=" + mirrorMismatch
                    + " lightView=" + Long.toHexString(lastLightmapView)
                    + " lightKey=" + Long.toHexString(lastLightmapKey)
                    + " lightSampler=" + Long.toHexString(lastLightmapSampler)
                    + " mirrorView=" + Long.toHexString(mirrorView)
                    + " mirrorKey=" + Long.toHexString(mirrorKey)
                    + " mirrorWrites=" + mirrorWrites);
        }
    }

    // q-facet-v040-0909: the bind seat's actual set identity. notePass sees the
    // tuple the pass was handed; this sees the set object vkCmdBindDescriptorSets
    // actually bound per (slot, kind, stream), so a family/slot mix-up at bind
    // time is measured instead of assumed away.
    private static final java.util.Map<String, Long> boundSets = new java.util.HashMap<>();
    private static long binds;
    private static String samplerParams = "unrecorded";

    /** Bind seat: the descriptor set and layout actually bound for this draw family. */
    public static void noteBind(int slot, int kind, boolean general, long set, long layout) {
        if (!ENABLED) {
            return;
        }
        binds++;
        String key = slot + "/" + kind + "/" + (general ? "general" : "axis");
        Long previous = boundSets.put(key, set);
        if (previous != null && previous != set) {
            System.out.println("[Facet] FACET_DRAWSAMPLE_AUDIT bindFlip key=" + key
                    + " from=" + Long.toHexString(previous)
                    + " to=" + Long.toHexString(set));
        }
        if (binds % PRINT_EVERY == 0) {
            StringBuilder sb = new StringBuilder();
            boundSets.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .forEach(e -> sb.append(' ').append(e.getKey()).append('=')
                            .append(Long.toHexString(e.getValue())));
            System.out.println("[Facet] FACET_DRAWSAMPLE_AUDIT binds=" + binds
                    + " layout=" + Long.toHexString(layout)
                    + " samplerParams=" + samplerParams
                    + " sets:" + sb);
        }
    }

    /** Sampler seat: the lightmap sampler's creation parameters, verbatim. */
    public static void noteSamplerParams(String params) {
        if (ENABLED) {
            samplerParams = params;
        }
    }

    /**
     * The pure verdict: WRITE when the descriptor write ran for this tuple,
     * MATCH when the standing written tuple already equals the handed tuple,
     * STALE_KEY_ONLY when a generation (key) moved behind a standing view
     * handle with no rewrite, STALE_VIEW when even the view moved with no
     * rewrite.
     */
    static String classify(boolean writtenSet, long[] writtenTuple,
                           long atlasView, long atlasKey,
                           long lightmapView, long lightmapKey,
                           boolean rewritten) {
        if (rewritten) {
            return "WRITE";
        }
        if (!writtenSet) {
            return "STALE_VIEW";
        }
        if (writtenTuple[2] != lightmapView || writtenTuple[0] != atlasView) {
            return "STALE_VIEW";
        }
        if (writtenTuple[3] != lightmapKey || writtenTuple[1] != atlasKey) {
            return "STALE_KEY_ONLY";
        }
        return "MATCH";
    }
}
