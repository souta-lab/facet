package org.soutalab.facet.core;

import java.util.Set;

/**
 * Central registry and minimal-set gate for {@code -Dfacet.*} JVM properties (R-352).
 * <p>
 * Direct JVM system properties are capped at {@link #MAX_DIRECT_PROPERTIES} and must be
 * listed in {@link #REGISTERED_PROPERTIES}. Internal diagnostic probes that are not part of the
 * operational or test/script surface are consolidated under the single {@link #PROBES_PROPERTY}
 * switch ({@code -Dfacet.debug.probes=name1,name2=value}).
 */
public final class FacetDebugFlags {

    /**
     * Hard upper bound on distinct direct {@code -Dfacet.*} JVM system properties in {@code src/main}.
     * The ceiling is not a hand-picked number: since the ruling of 2026-12-05
     * (ELON-RULINGS-2026-12-05, Elon-sweep judgement item C2/D2) it is derived from the
     * current registered count by the fixed formula
     * {@code ceil(registered / 16) * 16 + 16}, and
     * {@code FacetDebugFlagsContractTest} pins this literal to that formula. Manual
     * raises are abolished: registering a key past a 16-key boundary moves the ceiling
     * mechanically, and the basis (the registered count at the time) is recorded here.
     * Current basis: 102 registered keys -> ceil(102 / 16) * 16 + 16 = 128.
     * (The 102nd key is {@code facet.vulkan.vsync}, #1396: it was read only through
     * {@link #probeString}, which searches the {@code facet.debug.probes} token list and
     * never the direct property, so a standalone {@code -Dfacet.vulkan.vsync=false} was
     * silently ignored. It is now registered and read directly in VulkanSwapchain,
     * following the flicker-key precedent below.)
     * (The five GLSM diagnostic keys {@code facet.glDebug} /
     * {@code facet.glsm.verboseDrawLogs} / {@code facet.glsmFullClientArrayUpload} /
     * {@code facet.glsmHooksAlwaysActive} / {@code facet.glsmPerfDebug} were renamed
     * into the {@code facet.*} namespace and registered, taking it 96 -&gt; 101 and
     * moving the ceiling mechanically.)
     * (The Lane 4 item-3 keys {@code facet.debug.lane4DisableOverlapCullSkip} /
     * {@code facet.debug.lane4DisableOverlapFragmentDiscard} /
     * {@code facet.debug.lane4LightDebug} followed, q-facet-v040-1094, taking it
     * 93 -&gt; 96 without moving the ceiling.)
     * (92nd key: {@code facet.debug.lane4DumpTiles}, added by q-facet-v040-1079's
     * tile disposition dump but left unregistered there, which turned main's
     * contract test red; registered by q-facet-v040-1091 without moving the ceiling.)
     * (The 81 figure previously recorded here had gone stale; the actual count was 88
     * when the flicker sampling keys {@code facet.debug.flickerEvery} /
     * {@code facet.debug.flickerFrom} / {@code facet.debug.flickerPairs} were registered,
     * q-facet-v040-1082, taking it to 91 without moving the ceiling. The
     * sampler-resolve readout key {@code facet.debug.samplerResolve} followed,
     * q-facet-v040-1084, taking it to 93, still without moving the ceiling.)
     * (History: pinned at 70 at the measured tree state of 2026-12-05 (G5 Phase 7),
     * then hand-raised to 72 the same day for the quickbench corpus capture switches,
     * q-facet-v040-0198 — the ungrounded raise that motivated this rule — and to 73
     * for {@code facet.vulkan.shadowUpdateInterval}, #429-9.)
     */
    public static final int MAX_DIRECT_PROPERTIES = 128;

    /** Single consolidated property for opt-in internal diagnostic probes ({@code k1,k2=val}). */
    public static final String PROBES_PROPERTY = "facet.debug.probes";

    /**
     * Authoritative set of direct {@code -Dfacet.*} JVM properties allowed in production sources.
     * Enforced by {@code FacetDebugFlagsContractTest} (size <= {@link #MAX_DIRECT_PROPERTIES},
     * zero unregistered keys).
     */
    public static final Set<String> REGISTERED_PROPERTIES = Set.of(
            PROBES_PROPERTY,
            // Operational & user-facing switches
            "facet.allowCompetitors",
            "facet.dynamicLights",
            "facet.luxColoredLights",
            "facet.f3.fullSummary",
            "facet.releaseTextureCpuData",
            "facet.vulkan.asyncPresent",
            "facet.vulkan.asyncPresentWaitBoundMillis",
            "facet.vulkan.bindless",
            "facet.vulkan.frameSlots",
            "facet.vulkan.swapchainImages",
            "facet.vulkan.vsync",
            "facet.vulkan.paceToRefresh",
            "facet.vulkan.paceDivisor",
            "facet.vulkan.paceDivisorFifo",
            "facet.vulkan.presentTransferOnly",
            "facet.vulkan.packShadowRebuildBudget",
            "facet.vulkan.packShadowRebuildCap",
            "facet.vulkan.packShadowRebuildTargetMicros",
            "facet.vulkan.shadowCache",
            "facet.vulkan.shadowUpdateInterval",
            "facet.lane1.gpuCull",
            "facet.lane1.hiZ",
            "facet.pack.noFp16",
            "facet.terrain.greedy",
            "facet.pack.fp16TypeLevel",
            "facet.shaderc.slotWaitMs",
            "facet.shaderc.timeoutMs",
            "facet.spirvCache.dir",
            "facet.spirvCache.enabled",
            "facet.pack.gpuVertexRepack",
            "facet.pack.repackCachePersistent",
            // Active test / script / verification-traps switches
            "facet.debug.bindlessSlotDump",
            "facet.debug.drawDiagnostics",
            "facet.glDebug",
            "facet.glsm.verboseDrawLogs",
            "facet.glsmFullClientArrayUpload",
            "facet.glsmHooksAlwaysActive",
            "facet.glsmPerfDebug",
            "facet.debug.faceTableWatch",
            "facet.debug.flickerArm",
            "facet.debug.flickerDump",
            "facet.debug.flickerEvery",
            "facet.debug.flickerFrom",
            "facet.debug.flickerPairs",
            "facet.debug.flickerSample",
            "facet.debug.glprobeDrawUv",
            "facet.debug.groupCensus",
            "facet.debug.c03ArmCensus",
            "facet.debug.guiDrawCensus",
            "facet.debug.indirectGateDump",
            "facet.debug.indirectGateDumpLimit",
            "facet.debug.lightLevelDump",
            "facet.debug.lightLevelDumpLimit",
            "facet.debug.lineNoDepth",
            "facet.debug.lineStreamDump",
            "facet.debug.logLinesPerTag",
            "facet.debug.mirrorSourceLogLimit",
            "facet.debug.mirrorSourceWatch",
            "facet.debug.modelPerCommandDraw",
            "facet.debug.packAttachmentReadback",
            "facet.debug.packAttachmentReadbackDumpLimit",
            "facet.debug.packAttachmentReadbackFrame",
            "facet.debug.packAttachmentReadbackFrames",
            "facet.debug.packAttachmentReadbackPoints",
            "facet.debug.packAttachmentReadbackRegions",
            "facet.debug.packAttachmentReadbackTargets",
            "facet.debug.perfSampler",
            "facet.debug.periodicLogs",
            "facet.debug.quadCensusSections",
            "facet.debug.samplerResolve",
            "facet.quickbench.capture",
            "facet.quickbench.captureMax",
            "facet.debug.skipDrawCalls",
            "facet.glless.census",
            "facet.vulkan.atlasReadback",
            "facet.vulkan.failFenceWait",
            "facet.vulkan.fractionalPowGuard",
            "facet.vulkan.mirrorDump",
            "facet.vulkan.packFaultInject",
            "facet.vulkan.packFinalPoison",
            "facet.vulkan.passSplit",
            "facet.vulkan.presentMarker",
            "facet.vulkan.recordsDedicatedPool",
            "facet.vulkan.terrainToBoundTarget",
            "facet.vulkan.terrainCensusLog",
            // External leg / script switches read through named constants
            // Harness master switch: owned by HarnessConfig (harness sourceset) and read
            // directly in src/main by FramePassTimings' switch-latch fingerprint (F-2).
            "facet.validation",
            "facet.debug.atlasPoisonCells",
            "facet.debug.atlasPoisonRepeat",
            "facet.debug.lane1SinkTrace",
            "facet.debug.lane4DisableBayerFade",
            "facet.debug.lane4DisableOverlapCullSkip",
            "facet.debug.lane4DisableOverlapDiscard",
            "facet.debug.lane4DisableOverlapFragmentDiscard",
            "facet.debug.lane4DumpTiles",
            "facet.debug.lane4LightDebug",
            "facet.debug.ltCacheProbe",
            "facet.debug.packRepackGrowthLog",
            "facet.debug.sampledTexelCapture",
            "facet.patch.census",
            "facet.patch.file",
            "facet.vulkan.atlasWriteJournal",
            "facet.vulkan.depthFormat",
            "facet.vulkan.diagnostics",
            "facet.vulkan.hideExternalFdExtensions"
    );

    private FacetDebugFlags() {
    }

    /** Looks up a single probe token inside {@code -Dfacet.debug.probes}, or returns {@code null}. */
    static String lookupProbeToken(String rawList, String key) {
        if (rawList == null || rawList.isEmpty() || key == null || key.isEmpty()) {
            return null;
        }
        int start = 0;
        int len = rawList.length();
        while (start <= len) {
            int comma = rawList.indexOf(',', start);
            int end = comma < 0 ? len : comma;
            String entry = rawList.substring(start, end).trim();
            if (!entry.isEmpty()) {
                int eq = entry.indexOf('=');
                if (eq < 0) {
                    if (entry.equals(key)) {
                        return "true";
                    }
                } else if (entry.substring(0, eq).trim().equals(key)) {
                    return entry.substring(eq + 1).trim();
                }
            }
            if (comma < 0) {
                break;
            }
            start = comma + 1;
        }
        return null;
    }

    public static String probeString(String key) {
        return lookupProbeToken(System.getProperty(PROBES_PROPERTY), key);
    }

    public static String probeString(String key, String defaultValue) {
        String value = probeString(key);
        return value == null ? defaultValue : value;
    }

    public static boolean probeBool(String key) {
        return probeBool(key, false);
    }

    public static boolean probeBool(String key, boolean defaultValue) {
        return DebugProps.parse(probeString(key), defaultValue);
    }

    public static Integer probeInt(String key) {
        String value = probeString(key);
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Integer.decode(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static Integer probeInt(String key, int defaultValue) {
        Integer value = probeInt(key);
        return value == null ? Integer.valueOf(defaultValue) : value;
    }

    public static Long probeLong(String key) {
        String value = probeString(key);
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Long.decode(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static Long probeLong(String key, long defaultValue) {
        Long value = probeLong(key);
        return value == null ? Long.valueOf(defaultValue) : value;
    }
}
