package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The L-F drawpath dispositions (DP-01/02/03/27/28/29/30), pinned at the source seams the offline
 * suite can check, in the shape {@code FacetFunnelSummaryPrintSiteTest} established: the behaviour
 * that needs a running game (the counters moving in a leg, the stall-injection positive control) is
 * covered by the confirmation legs; what must not silently regress is the wiring - an unconditional
 * count at each seat, and the censuses' presence in the verification summary.
 * <p>
 * Structural-pin label (AGENTS.md, issue #451): the mixin/recorder seats above are
 * game/device-bound (a live backend, a frame recording, vanilla draw bodies), so their
 * wiring stays pinned at the source seam, explicitly. The decision and counting seats
 * behind them - {@code NativeDrawRefusal.decide}, the three censuses, and the no-backend
 * entry - are executed directly below.
 */
class DrawPathLossWiringTest {

    private static String read(String repoRelative, String moduleRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, moduleRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get(moduleRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        Path up = Paths.get("..").resolve(repoRelative);
        if (Files.exists(up)) {
            return up;
        }
        return direct;
    }

    /** DP-01: all three pre-backend deaths are noted, and the swallowed count is outside its print gate. */
    @Test
    void offerFunnelDeathsAreCountedUnconditionally() throws Exception {
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java");
        assertTrue(mixin.contains("OfferFunnelCensus.noteNoData()"), "the no-buffer return is counted");
        assertTrue(mixin.contains("OfferFunnelCensus.noteNoAddress()"), "the address==0 return is counted");
        int catchAt = mixin.indexOf("catch (Throwable error)");
        int noteAt = mixin.indexOf("OfferFunnelCensus.noteSwallowed()", catchAt);
        int gateAt = mixin.indexOf("if (facet$swallowed < 3)", catchAt);
        assertTrue(catchAt >= 0 && noteAt > catchAt, "the broad catch notes the swallowed offer");
        assertTrue(gateAt > noteAt,
                "the count is taken before (outside) the print budget gate, so it never stops at three");
    }

    /** DP-01/03/29: the three censuses are aggregated into the verification summary. */
    @Test
    void censusesReachTheVerificationSummary() throws Exception {
        String diagnostics = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java");
        assertTrue(diagnostics.contains("facet/offerDeaths["), "offer funnel deaths are in VERIFY");
        assertTrue(diagnostics.contains("facet/nativeDrawSkips["), "native draw skips are in VERIFY");
        assertTrue(diagnostics.contains("facet/noCameraSkips["), "no-camera skips are in VERIFY");
    }

    /**
     * DP-02/DP-03: a refused native draw is a counted skip. The no-backend case joined the same
     * family when LEG-FP2-B2-REACCEPT-2 (2026-12-02) measured the old invariant throw killing the
     * client at RenderGlobal's sky draw after window renderer creation had failed closed: backend
     * absence is a designed state, reported at the creation seat, so here it degrades to the
     * counted skip in its own population instead of throwing into uncaught callers.
     */
    @Test
    void nativeDrawRefusalSkipsInsteadOfThrowing() throws Exception {
        String draw = read(
                "forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java",
                "src/main/java/org/soutalab/facet/core/FacetNativeDraw.java");
        assertTrue(draw.contains("NativeDrawSkipCensus.noteStalledSkip()"), "the stall skip is counted");
        assertTrue(draw.contains("NativeDrawSkipCensus.noteRefusedSkip()"), "the refusal skip is counted");
        assertFalse(draw.contains("native VertexBuffer draw refused"),
                "the refusal no longer throws into uncaught callers");
        assertTrue(draw.contains("NativeDrawSkipCensus.noteNoBackendSkip()"),
                "the no-backend case is counted in its own population");
        assertTrue(draw.contains("FACET_NATIVE_DRAW_NO_BACKEND"),
                "the no-backend skip is named in a bounded print");
        assertFalse(draw.contains("throw new IllegalStateException"),
                "no throw remains in the entry: backend absence degrades like every refusal");
    }

    /**
     * DP-02's exit (Fix B): a shutter refusal with a frame open is handed back uncancelled, so the
     * vanilla body's glDrawArrays becomes the Lane 3 excursion; every other refusal stays a counted
     * skip, and the mixin's cancel is conditional on the entry having handled the draw.
     */
    @Test
    void nativeDrawShutterRefusalExitsToTheExcursion() throws Exception {
        String draw = read(
                "forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java",
                "src/main/java/org/soutalab/facet/core/FacetNativeDraw.java");
        assertTrue(draw.contains("backend.lastRefusalWasCustomProgram()"),
                "the excursion branch keys on the typed refusal kind, not the reason text");
        assertTrue(draw.contains("DirectGlFrameBridge.bound()"),
                "the excursion requires an open frame recording to borrow");
        assertTrue(draw.contains("NativeDrawSkipCensus.noteExcursion()"),
                "the excursion is counted apart from the skips");
        int excursionAt = draw.indexOf("NativeDrawSkipCensus.noteExcursion()");
        int skipAt = draw.indexOf("NativeDrawSkipCensus.noteRefusedSkip()", excursionAt);
        assertTrue(skipAt > excursionAt,
                "the counted skip remains the fate of every refusal the excursion does not take");
        String recorder = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("this.lastRefusalCustomProgram = true;"),
                "the shutter records the typed kind beside the reason text");
        assertTrue(recorder.contains("this.lastRefusalCustomProgram = false;"),
                "the kind is reset at every offer's entry, with the reason text");
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/VertexBufferMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/VertexBufferMixin.java");
        int callAt = mixin.indexOf("if (FacetNativeDraw.vertexBuffer(this.facet$geometry, mode))");
        int cancelAt = mixin.indexOf("callback.cancel();", callAt);
        assertTrue(callAt >= 0 && cancelAt > callAt,
                "the mixin cancels only when the entry handled the draw; an excursion refusal "
                        + "leaves the vanilla body to run");
    }

    /**
     * Audit #37 A中-1 (ruling #19233): the shutter's scope is the buffer's provenance, captured
     * at the mixin's construction seat - the recorder refuses a program-bound retained offer
     * only for a mod's own buffer, and the retained entry's excursion repeats the same term, so
     * a vanilla draw is neither converted nor skipped for a guest program's refusal, and the
     * Q5 counted skip remains the fate of the program owner's buffer only.
     */
    @Test
    void shutterScopeIsTheBuffersProvenance() throws Exception {
        String recorder = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains(
                "if (boundProgram != 0 && (retained == null || retained.provenance() == DrawProvenance.MOD)) {"),
                "the shutter refuses a retained offer only when the buffer is the program owner's own");
        String draw = read(
                "forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java",
                "src/main/java/org/soutalab/facet/core/FacetNativeDraw.java");
        assertTrue(draw.contains("geometry.provenance()"),
                "the exit hands the buffer's provenance to the refusal decision");
        String refusal = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeDrawRefusal.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeDrawRefusal.java");
        assertTrue(refusal.contains("provenance == DrawProvenance.MOD"),
                "the decision the exit executes repeats the provenance term (issue #451: "
                        + "the executed DeviceLostRobustnessTest pins its effect over the input space)");
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/VertexBufferMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/VertexBufferMixin.java");
        assertTrue(mixin.contains("new NativeGeometryBuffer(DrawProvenance.capture())"),
                "provenance is captured at the construction seat, while the creator is on the stack");
    }

    /**
     * Lux Fix B §3-1 (bridge half): the cancelled vanilla bind/unbind would have carried the
     * array binding into the converter's state mirrors, so the mixin forwards it - the native
     * id at bind, zero at unbind and after the upload - and the excursion draw's pointers then
     * name the buffer whose bytes the gate adopts from the native residence.
     */
    @Test
    void vertexBufferBindReachesTheConverterBindingMirrors() throws Exception {
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/VertexBufferMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/VertexBufferMixin.java");
        int bindAt = mixin.indexOf("this.facet$geometry.bind();");
        int forwardAt = mixin.indexOf(
                "GLSMBuffers.glBindBuffer(OpenGlHelper.GL_ARRAY_BUFFER, this.facet$geometry.id())", bindAt);
        assertTrue(bindAt >= 0 && forwardAt > bindAt,
                "the native bind is mirrored into the converter's binding state with the same id");
        int unbindMethodAt = mixin.indexOf("private void facet$unbind");
        int unbindAt = mixin.indexOf("NativeGeometryBuffer.unbind();", unbindMethodAt);
        int forwardZeroAt = mixin.indexOf(
                "GLSMBuffers.glBindBuffer(OpenGlHelper.GL_ARRAY_BUFFER, 0)", unbindAt);
        assertTrue(unbindMethodAt >= 0 && unbindAt > unbindMethodAt && forwardZeroAt > unbindAt,
                "the native unbind clears the converter's binding mirror too");
    }

    /** DP-27: the loading progress stop at three failures names itself. */
    @Test
    void loadingProgressStopIsNamed() throws Exception {
        String progress = read(
                "forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java",
                "src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java");
        assertTrue(progress.contains("native loading progress disabled after"),
                "the three-failure stop prints a line naming the stop");
    }

    /** DP-28: the item-mesh probe covers all seven lists, and the old two-list stamp shape is gone. */
    @Test
    void itemMeshProbeCoversAllSevenLists() throws Exception {
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java");
        assertTrue(mixin.contains("facet$captureProbe(model, probeFirst, probeLast, probeCounts)"),
                "the build records stamps for every list");
        assertTrue(mixin.contains("plan.probeCounts[i]") && mixin.contains("plan.probeLast[i]"),
                "the hit path re-verifies size and last-quad identity per list");
        assertFalse(mixin.contains("faceProbeQuad"),
                "the null+UP-only probe shape (DP-28's hole) does not come back");
    }

    /** DP-29: each no-camera guard notes its skip in the shared census. */
    @Test
    void noCameraGuardsAreCounted() throws Exception {
        String flag = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftSkipWorldWithoutCameraMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftSkipWorldWithoutCameraMixin.java");
        assertTrue(flag.contains("NoCameraSkipCensus.noteFlagTrue()"), "flag-true frames are counted");
        String world = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererSkipWorldWithoutCameraMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererSkipWorldWithoutCameraMixin.java");
        assertTrue(world.contains("NoCameraSkipCensus.noteWorldSkip()"), "world skips are counted");
        assertTrue(world.contains("NoCameraSkipCensus.noteWorldRendered()"),
                "a rendered frame closes the consecutive run");
        String hud = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GuiIngameForgeNoPlayerGuardMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/GuiIngameForgeNoPlayerGuardMixin.java");
        assertTrue(hud.contains("NoCameraSkipCensus.noteHudSkip()"), "HUD skips are counted");
    }

    // ---- Execution tests (issue #451): the pure decision and counting seats ----

    @Test
    void nativeDrawRefusalDecisionOverItsWholeInputSpace() {
        // Stall decides first, whatever else is true.
        for (boolean custom : new boolean[] {false, true}) {
            for (org.soutalab.facet.vulkan.DrawProvenance provenance
                    : org.soutalab.facet.vulkan.DrawProvenance.values()) {
                for (boolean frame : new boolean[] {false, true}) {
                    assertEquals(org.soutalab.facet.vulkan.NativeDrawRefusal.Outcome.STALLED_SKIP,
                            org.soutalab.facet.vulkan.NativeDrawRefusal.decide(
                                    true, custom, provenance, frame),
                            "a stalled backend never offers the excursion");
                }
            }
        }
        // The excursion is exactly: shutter refusal + owner's own buffer + frame open.
        assertEquals(org.soutalab.facet.vulkan.NativeDrawRefusal.Outcome.EXCURSION,
                org.soutalab.facet.vulkan.NativeDrawRefusal.decide(
                        false, true, org.soutalab.facet.vulkan.DrawProvenance.MOD, true));
        for (org.soutalab.facet.vulkan.DrawProvenance provenance
                : org.soutalab.facet.vulkan.DrawProvenance.values()) {
            if (provenance != org.soutalab.facet.vulkan.DrawProvenance.MOD) {
                assertEquals(org.soutalab.facet.vulkan.NativeDrawRefusal.Outcome.REFUSED_SKIP,
                        org.soutalab.facet.vulkan.NativeDrawRefusal.decide(
                                false, true, provenance, true),
                        "a " + provenance + " buffer is never converted or skipped for a guest program");
            }
        }
        assertEquals(org.soutalab.facet.vulkan.NativeDrawRefusal.Outcome.REFUSED_SKIP,
                org.soutalab.facet.vulkan.NativeDrawRefusal.decide(
                        false, true, org.soutalab.facet.vulkan.DrawProvenance.MOD, false),
                "no frame open: the owner's shutter refusal stays the counted skip");
        assertEquals(org.soutalab.facet.vulkan.NativeDrawRefusal.Outcome.REFUSED_SKIP,
                org.soutalab.facet.vulkan.NativeDrawRefusal.decide(
                        false, false, org.soutalab.facet.vulkan.DrawProvenance.MOD, true),
                "a plain refusal is never an excursion");
    }

    @Test
    void censusesCountEachPopulationApartAndSummarize() {
        long swallowed = org.soutalab.facet.vulkan.OfferFunnelCensus.swallowed();
        long noData = org.soutalab.facet.vulkan.OfferFunnelCensus.noData();
        long noAddress = org.soutalab.facet.vulkan.OfferFunnelCensus.noAddress();
        org.soutalab.facet.vulkan.OfferFunnelCensus.noteSwallowed();
        org.soutalab.facet.vulkan.OfferFunnelCensus.noteSwallowed();
        org.soutalab.facet.vulkan.OfferFunnelCensus.noteNoData();
        org.soutalab.facet.vulkan.OfferFunnelCensus.noteNoAddress();
        assertEquals(swallowed + 2, org.soutalab.facet.vulkan.OfferFunnelCensus.swallowed(),
                "the swallowed count never stops at the print budget of three");
        assertEquals(noData + 1, org.soutalab.facet.vulkan.OfferFunnelCensus.noData());
        assertEquals(noAddress + 1, org.soutalab.facet.vulkan.OfferFunnelCensus.noAddress());
        String offer = org.soutalab.facet.vulkan.OfferFunnelCensus.summary();
        assertTrue(offer.contains("swallowed=" + (swallowed + 2)), offer);
        assertTrue(offer.contains("noData=" + (noData + 1)), offer);
        assertTrue(offer.contains("noAddress=" + (noAddress + 1)), offer);

        long stalled = org.soutalab.facet.vulkan.NativeDrawSkipCensus.stalledSkips();
        long refused = org.soutalab.facet.vulkan.NativeDrawSkipCensus.refusedSkips();
        long excursions = org.soutalab.facet.vulkan.NativeDrawSkipCensus.excursions();
        long noBackend = org.soutalab.facet.vulkan.NativeDrawSkipCensus.noBackendSkips();
        org.soutalab.facet.vulkan.NativeDrawSkipCensus.noteStalledSkip();
        org.soutalab.facet.vulkan.NativeDrawSkipCensus.noteRefusedSkip();
        org.soutalab.facet.vulkan.NativeDrawSkipCensus.noteExcursion();
        org.soutalab.facet.vulkan.NativeDrawSkipCensus.noteNoBackendSkip();
        assertEquals(stalled + 1, org.soutalab.facet.vulkan.NativeDrawSkipCensus.stalledSkips());
        assertEquals(refused + 1, org.soutalab.facet.vulkan.NativeDrawSkipCensus.refusedSkips());
        assertEquals(excursions + 1, org.soutalab.facet.vulkan.NativeDrawSkipCensus.excursions(),
                "an excursion is counted apart from the skips it was indistinguishable from");
        assertEquals(noBackend + 1, org.soutalab.facet.vulkan.NativeDrawSkipCensus.noBackendSkips());
        String draw = org.soutalab.facet.vulkan.NativeDrawSkipCensus.summary();
        assertTrue(draw.contains("excursions=" + (excursions + 1)), draw);
        assertTrue(draw.contains("noBackend=" + (noBackend + 1)), draw);
    }

    @Test
    void noCameraCensusTracksTheConsecutiveRun() {
        long flag = org.soutalab.facet.vulkan.NoCameraSkipCensus.flagTrueFrames();
        long world = org.soutalab.facet.vulkan.NoCameraSkipCensus.worldSkips();
        long hud = org.soutalab.facet.vulkan.NoCameraSkipCensus.hudSkips();
        long maxBefore = org.soutalab.facet.vulkan.NoCameraSkipCensus.maxConsecutiveWorldSkips();
        org.soutalab.facet.vulkan.NoCameraSkipCensus.noteWorldRendered();
        org.soutalab.facet.vulkan.NoCameraSkipCensus.noteFlagTrue();
        org.soutalab.facet.vulkan.NoCameraSkipCensus.noteWorldSkip();
        org.soutalab.facet.vulkan.NoCameraSkipCensus.noteWorldSkip();
        org.soutalab.facet.vulkan.NoCameraSkipCensus.noteHudSkip();
        assertEquals(flag + 1, org.soutalab.facet.vulkan.NoCameraSkipCensus.flagTrueFrames());
        assertEquals(world + 2, org.soutalab.facet.vulkan.NoCameraSkipCensus.worldSkips());
        assertEquals(hud + 1, org.soutalab.facet.vulkan.NoCameraSkipCensus.hudSkips());
        assertTrue(org.soutalab.facet.vulkan.NoCameraSkipCensus.maxConsecutiveWorldSkips()
                        >= Math.max(maxBefore, 2),
                "two consecutive skips raise the run maximum to at least two");
        org.soutalab.facet.vulkan.NoCameraSkipCensus.noteWorldRendered();
        String summary = org.soutalab.facet.vulkan.NoCameraSkipCensus.summary();
        assertTrue(summary.contains("worldSkips=" + (world + 2)), summary);
        assertTrue(summary.contains("hudSkips=" + (hud + 1)), summary);
    }

    @Test
    void noBackendDrawDegradesToTheCountedSkip() {
        if (org.soutalab.facet.vulkan.FacetBackends.current() != null) {
            return; // a backend is installed in this JVM: the seat is device-bound here
        }
        long before = org.soutalab.facet.vulkan.NativeDrawSkipCensus.noBackendSkips();
        assertTrue(org.soutalab.facet.core.FacetNativeDraw.vertexBuffer(null, 4),
                "backend absence is handled (counted skip), never thrown into the caller");
        assertEquals(before + 1, org.soutalab.facet.vulkan.NativeDrawSkipCensus.noBackendSkips(),
                "the no-backend draw lands in its own population");
    }
}
