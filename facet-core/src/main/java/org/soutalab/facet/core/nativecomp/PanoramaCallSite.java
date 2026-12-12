package org.soutalab.facet.core.nativecomp;

import java.util.Collection;

/**
 * Call-site fact collection for {@link PanoramaNativeGate} (#1609 step 2).
 *
 * <p>Step 1 defined the gate as a pure core whose caller supplies the per-frame
 * facts. This class is the production logic that turns a live screen object into
 * those facts, kept free of Minecraft / GL / Vulkan types so the identity and
 * foreign-patch rules are contract-testable without a runtime:
 *
 * <ul>
 *   <li><b>Exact-screen identity</b> — {@link #isExactScreen(Object, Class)} is a
 *       class identity ({@code ==}) comparison, never {@code instanceof} and never
 *       a name comparison. A subclass of the vanilla main menu, a replacement
 *       screen, or a class that merely shares the vanilla simple name all fail
 *       the comparison and stay on capture.</li>
 *   <li><b>Foreign-patch detection</b> — {@link #foreignPatchDetected} is
 *       deliberately conservative, following the {@code panoramaForeign()}
 *       pattern from #1609's existence proof: the frame is foreign when the
 *       screen is not the exact vanilla class, when the panorama entry method
 *       could not be resolved on the vanilla class (a transformed or replaced
 *       class shape — when in doubt, decline), or when a known foreign menu
 *       marker is present (a loaded custom-menu implementation such as
 *       CustomMainMenu or FancyMenu). Any doubt declines to capture.</li>
 * </ul>
 *
 * <p>The forge-side wiring supplies the live inputs (the current screen, the
 * real {@code GuiMainMenu} class token, whether its panorama entry resolved,
 * and which known custom-menu classes are loaded); everything decided here is
 * a pure function of those inputs.
 */
public final class PanoramaCallSite {

    /**
     * Known foreign main-menu implementations. If one of these classes is
     * loaded, a foreign mod owns the menu surface; the gate must decline even
     * before screen identity is considered, because these mods also patch the
     * panorama entry on the vanilla class in some configurations.
     */
    public static final String[] KNOWN_CUSTOM_MENU_CLASSES = {
            "lumien.custommainmenu.gui.GuiCustomMainMenu",
            "lumien.custommainmenu.CustomMainMenu",
            "keksuccino.fancymenu.menu.fancy.MenuCustomization",
            "keksuccino.fancymenu.FancyMenu",
    };

    private PanoramaCallSite() {
    }

    /**
     * Takeover seat predicate (#1609 step 3): the capture panorama draw
     * ({@code GuiMainMenu.renderSkybox}) is suppressed for a frame only when
     * the gate decided {@link PanoramaNativeGate.Decision#RENDER} for that
     * frame and a production sink is bound to take the frame over. A skip
     * (timer unchanged) does not suppress: the native composite of the
     * previous frame is what the frame shows, and capture's own panorama
     * draw is the seat that would re-present it until presentation of the
     * native target is wired. Any decline never suppresses.
     */
    public static boolean shouldSuppressCapturePanorama(PanoramaNativeGate.Decision decision,
                                                      boolean sinkBound) {
        return sinkBound && decision == PanoramaNativeGate.Decision.RENDER;
    }

    /**
     * Exact-screen identity: true only when {@code screen} is non-null and its
     * runtime class is identical ({@code ==}) to {@code expectedScreenClass}.
     */
    public static boolean isExactScreen(Object screen, Class<?> expectedScreenClass) {
        return screen != null && expectedScreenClass != null
                && screen.getClass() == expectedScreenClass;
    }

    /**
     * Conservative foreign-patch detection.
     *
     * @param screenClass            runtime class of the current screen (may be null)
     * @param expectedScreenClass    the exact vanilla main-menu class token
     * @param panoramaEntryResolved  whether the vanilla panorama entry method was
     *                               resolved, untransformed, on the vanilla class;
     *                               {@code false} (unresolvable) is foreign
     * @param loadedForeignMenuClass a known custom-menu class (see
     *                               {@link #KNOWN_CUSTOM_MENU_CLASSES}) is loaded
     * @return true when the surface must be treated as foreign-patched
     */
    public static boolean foreignPatchDetected(Class<?> screenClass, Class<?> expectedScreenClass,
                                               boolean panoramaEntryResolved,
                                               boolean loadedForeignMenuClass) {
        if (loadedForeignMenuClass) {
            return true;
        }
        if (!panoramaEntryResolved) {
            return true;
        }
        return screenClass == null || expectedScreenClass == null
                || screenClass != expectedScreenClass;
    }

    /** True when any class name in {@code knownForeignClasses} appears in {@code loadedClassNames}. */
    public static boolean anyForeignMenuLoaded(Collection<String> loadedClassNames,
                                               String[] knownForeignClasses) {
        if (loadedClassNames == null || knownForeignClasses == null) {
            return false;
        }
        for (String known : knownForeignClasses) {
            if (loadedClassNames.contains(known)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Assembles the gate's {@link PanoramaNativeGate.FrameFacts} from call-site
     * inputs, deriving the exact-screen and foreign-patch facts with the rules
     * above so no caller can accidentally supply a weaker (instanceof / name)
     * identity check.
     */
    public static PanoramaNativeGate.FrameFacts facts(Object screen, Class<?> expectedScreenClass,
                                                      boolean panoramaEntryResolved,
                                                      boolean loadedForeignMenuClass,
                                                      boolean nativeEnabled, int facesLoaded,
                                                      long resourceGeneration,
                                                      boolean frameReaderGuaranteed, int panoramaTimer) {
        Class<?> screenClass = screen == null ? null : screen.getClass();
        boolean exact = isExactScreen(screen, expectedScreenClass);
        boolean foreign = foreignPatchDetected(screenClass, expectedScreenClass,
                panoramaEntryResolved, loadedForeignMenuClass);
        return new PanoramaNativeGate.FrameFacts(nativeEnabled, exact, foreign, facesLoaded,
                resourceGeneration, frameReaderGuaranteed, panoramaTimer);
    }
}
