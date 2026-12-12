package org.soutalab.facet.core.nativecomp;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate.Decision;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate.DeclineReason;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate.FrameFacts;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate.Result;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the #1609 step-2 call site: exact-screen identity and
 * foreign-patch detection as executed production logic (no source grepping).
 * The worst outcome guarded against is unchanged from step 1: a false-positive
 * native engagement on a custom menu (CustomMainMenu / FancyMenu / modpack
 * menus), which must keep today's capture behaviour exactly.
 */
class PanoramaCallSiteContractTest {

    /** Stand-in for the vanilla main-menu class. */
    static class VanillaMenu {
    }

    /** A subclass must not engage native, even though it IS-A VanillaMenu. */
    static class SubMenu extends VanillaMenu {
    }

    /** A replacement screen (the CustomMainMenu / FancyMenu shape). */
    static class ReplacementMenu {
    }

    /** A different class that merely shares the vanilla simple name. */
    static class Holder {
        static class VanillaMenu {
        }
    }

    private static FrameFacts facts(Object screen, Class<?> expected, boolean entryResolved,
                                    boolean foreignLoaded) {
        return PanoramaCallSite.facts(screen, expected, entryResolved, foreignLoaded,
                true, PanoramaNativeGate.FACE_COUNT, 7L, true, 42);
    }

    /** A gate armed at generation 7 (its first frame at a generation declines). */
    private static PanoramaNativeGate armedGate() {
        PanoramaNativeGate gate = new PanoramaNativeGate();
        Result first = gate.evaluate(facts(new VanillaMenu(), VanillaMenu.class, true, false));
        assertEquals(DeclineReason.RESOURCE_RELOAD_INVALIDATED, first.reason());
        return gate;
    }

    @Test
    void exactVanillaScreenByIdentity() {
        assertTrue(PanoramaCallSite.isExactScreen(new VanillaMenu(), VanillaMenu.class));
    }

    @Test
    void subclassIsNotExactScreen() {
        assertFalse(PanoramaCallSite.isExactScreen(new SubMenu(), VanillaMenu.class));
    }

    @Test
    void sameSimpleNameIsNotExactScreen() {
        assertFalse(PanoramaCallSite.isExactScreen(new Holder.VanillaMenu(), VanillaMenu.class));
    }

    @Test
    void nullScreenIsNotExactScreen() {
        assertFalse(PanoramaCallSite.isExactScreen(null, VanillaMenu.class));
    }

    @Test
    void customMenuReplacementStaysOnCaptureThroughGate() {
        Result r = armedGate().evaluate(facts(new ReplacementMenu(), VanillaMenu.class, true, false));
        assertEquals(Decision.DECLINE_CAPTURE, r.decision());
        assertEquals(DeclineReason.NOT_EXACT_VANILLA_SCREEN, r.reason());
    }

    @Test
    void subclassStaysOnCaptureThroughGate() {
        Result r = armedGate().evaluate(facts(new SubMenu(), VanillaMenu.class, true, false));
        assertEquals(Decision.DECLINE_CAPTURE, r.decision());
    }

    @Test
    void loadedCustomMenuClassIsForeignEvenOnVanillaScreen() {
        assertTrue(PanoramaCallSite.foreignPatchDetected(
                VanillaMenu.class, VanillaMenu.class, true, true));
        Result r = armedGate().evaluate(facts(new VanillaMenu(), VanillaMenu.class, true, true));
        assertEquals(DeclineReason.FOREIGN_PATCH, r.reason());
    }

    @Test
    void unresolvedPanoramaEntryIsForeignConservatively() {
        assertTrue(PanoramaCallSite.foreignPatchDetected(
                VanillaMenu.class, VanillaMenu.class, false, false));
        Result r = armedGate().evaluate(facts(new VanillaMenu(), VanillaMenu.class, false, false));
        assertEquals(DeclineReason.FOREIGN_PATCH, r.reason());
    }

    @Test
    void knownForeignClassNamesAreDetectedInLoadedSet() {
        assertTrue(PanoramaCallSite.anyForeignMenuLoaded(
                new HashSet<>(Arrays.asList("some.Other", PanoramaCallSite.KNOWN_CUSTOM_MENU_CLASSES[0])),
                PanoramaCallSite.KNOWN_CUSTOM_MENU_CLASSES));
        assertFalse(PanoramaCallSite.anyForeignMenuLoaded(
                new HashSet<>(Collections.singletonList("some.Other")),
                PanoramaCallSite.KNOWN_CUSTOM_MENU_CLASSES));
        assertFalse(PanoramaCallSite.anyForeignMenuLoaded(null, PanoramaCallSite.KNOWN_CUSTOM_MENU_CLASSES));
    }

    @Test
    void cleanVanillaFrameStillRendersThroughCallSiteFacts() {
        Result r = armedGate().evaluate(facts(new VanillaMenu(), VanillaMenu.class, true, false));
        assertEquals(Decision.RENDER, r.decision());
        assertEquals(DeclineReason.NONE, r.reason());
    }

    @Test
    void takeoverSuppressesCaptureOnlyOnRenderWithSinkBound() {
        assertTrue(PanoramaCallSite.shouldSuppressCapturePanorama(Decision.RENDER, true));
        assertFalse(PanoramaCallSite.shouldSuppressCapturePanorama(Decision.RENDER, false));
        assertFalse(PanoramaCallSite.shouldSuppressCapturePanorama(Decision.SKIP_UNCHANGED, true));
        assertFalse(PanoramaCallSite.shouldSuppressCapturePanorama(Decision.DECLINE_CAPTURE, true));
        assertFalse(PanoramaCallSite.shouldSuppressCapturePanorama(null, true));
    }
}
