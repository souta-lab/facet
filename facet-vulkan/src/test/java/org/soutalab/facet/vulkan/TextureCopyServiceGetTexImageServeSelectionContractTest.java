package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for play-report item 1 (black F2 screenshots): the {@code facet$getTexImage} serve
 * line is a permanent instrument that must state the serve's selection facts - whether a
 * present borrow was live at selection time, the selected image, the owned and borrowed
 * images apart, and the image the frame's passes attached - because
 * {@code frameTarget().colorImage()} is a state-dependent accessor whose answer changes with
 * the borrow state.
 * <p>
 * Execution tests exercise the real {@link GllessFrameTarget} borrow-state accessors and the
 * {@link org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage} validity flag:
 * <ul>
 *   <li>{@code colorImage()} answers the borrowed swapchain image while a valid borrow is
 *   live and the owned image otherwise;</li>
 *   <li>{@code facet$ownedColorImage()} answers the owned image regardless of the borrow
 *   state, and {@code facet$borrowedColorImage()} answers the borrowed image or {@code 0} -
 *   the pair the serve needs to tell the two apart;</li>
 *   <li>{@code hasLivePresentBorrow()} is false with no borrow and false again once the
 *   borrow is invalidated;</li>
 *   <li>{@code facet$notePresentedFrame} records what {@code facet$lastPresentedColorImage()},
 *   {@code facet$lastPresentedColorLayout()} and {@code facet$lastPresentedWasBorrowed()}
 *   answer.</li>
 * </ul>
 * The serve line itself runs inside {@code TextureCopyService.facet$getTexImage}, which reads
 * back images on a live device, so its wiring remains a documented structural exception.
 */
final class TextureCopyServiceGetTexImageServeSelectionContractTest {

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage borrow(
            long image, long view, boolean valid) throws ReflectiveOperationException {
        org.soutalab.facet.vulkan.hal.PresentEngine owner =
                TestInstances.allocate(org.soutalab.facet.vulkan.hal.PresentEngine.class);
        setField(owner, "generation", 7L);
        org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage borrow =
                TestInstances.allocate(org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage.class);
        setField(borrow, "owner", owner);
        setField(borrow, "image", image);
        setField(borrow, "view", view);
        setField(borrow, "generation", 7L);
        setField(borrow, "valid", valid);
        return borrow;
    }

    private static GllessFrameTarget targetWithOwnedImage(long owned) throws ReflectiveOperationException {
        GllessFrameTarget target = TestInstances.allocate(GllessFrameTarget.class);
        setField(target, "colorImage", owned);
        return target;
    }

    // ---- Execution tests ----------------------------------------------------

    @Test
    @DisplayName("the frame target exposes the owned and borrowed images apart across the borrow state")
    void frameTargetExposesOwnedAndBorrowedImagesApart() throws ReflectiveOperationException {
        GllessFrameTarget target = targetWithOwnedImage(0xA11CE);

        assertFalse(target.hasLivePresentBorrow(), "no borrow is live before one is installed");
        assertEquals(0xA11CE, target.facet$ownedColorImage(),
                "the owned image answers regardless of the borrow state");
        assertEquals(0L, target.facet$borrowedColorImage(),
                "no borrowed image is reported while no borrow is live");
        assertEquals(0xA11CE, target.colorImage(),
                "the state-dependent accessor answers the owned image while no borrow is live");

        org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage live = borrow(0xB0770, 0xCA11, true);
        setField(target, "presentBorrow", live);
        assertTrue(target.hasLivePresentBorrow(), "a valid borrow is live");
        assertEquals(0xA11CE, target.facet$ownedColorImage(),
                "the owned image still answers the owned image behind a live borrow");
        assertEquals(0xB0770, target.facet$borrowedColorImage(),
                "the borrowed image answers while its borrow is valid");
        assertEquals(0xB0770, target.colorImage(),
                "the accessor's answer moves to the borrowed image while the borrow is live");

        setField(live, "valid", false);
        assertFalse(target.hasLivePresentBorrow(),
                "an invalidated borrow is no longer live, even before the field is cleared");
        assertEquals(0L, target.facet$borrowedColorImage(),
                "an invalidated borrow answers no borrowed image");
        assertEquals(0xA11CE, target.colorImage(),
                "the accessor falls back to the owned image once the borrow is invalid");
    }

    @Test
    void releasedBorrowIsRefusedBeforeAnyGpuWork() throws ReflectiveOperationException {
        GllessFrameTarget target = targetWithOwnedImage(0xA11CE);
        target.facet$notePresentedFrame(0xBEEF, 0x3, true);
        Class<TextureCopyService.Host> host = TextureCopyService.Host.class;
        TextureCopyService service = new TextureCopyService(host.cast(java.lang.reflect.Proxy.newProxyInstance(
                host.getClassLoader(), new Class<?>[] {host}, (proxy, method, args) -> switch (method.getName()) {
                    case "identityForColorTexture" -> 0L;
                    case "frameTarget" -> target;
                    case "passAttachedColorImage" -> 0xBEEFL;
                    default -> throw new AssertionError(method.getName());
                })));
        assertFalse(service.facet$getTexImage(13, 0, 0x80E1, 0x8367, 1L, 4L));
    }

    @Test
    @DisplayName("facet$notePresentedFrame records the image, layout and borrowed flag the readback serves")
    void notePresentedFrameRecordsThePresentedFrame() throws ReflectiveOperationException {
        GllessFrameTarget target = targetWithOwnedImage(0xA11CE);

        assertEquals(0L, target.facet$lastPresentedColorImage(),
                "nothing is presented before the first present");
        assertFalse(target.facet$lastPresentedWasBorrowed(),
                "the borrowed flag starts unset");

        target.facet$notePresentedFrame(0xBEEF, 0x3, true);
        assertEquals(0xBEEF, target.facet$lastPresentedColorImage(),
                "the recorded image answers from the last-presented accessor");
        assertEquals(0x3, target.facet$lastPresentedColorLayout(),
                "the recorded layout answers from the last-presented accessor");
        assertTrue(target.facet$lastPresentedWasBorrowed(),
                "a borrowed present records the borrowed flag for the row-order conversion");

        target.facet$notePresentedFrame(0xCAFE, 0x7, false);
        assertEquals(0xCAFE, target.facet$lastPresentedColorImage(),
                "a later present replaces the record");
        assertEquals(0x7, target.facet$lastPresentedColorLayout(),
                "a later present replaces the layout record");
        assertFalse(target.facet$lastPresentedWasBorrowed(),
                "an unborrowed present clears the borrowed flag");
    }

    // ---- Documented structural exceptions -----------

    /**
     * Structural exception: {@code TextureCopyService.facet$getTexImage} reads back images on a
     * live device, so the serve line's wiring cannot execute on a CPU-only harness. The accessors
     * it must read are executed directly above; this pin certifies the serve consults them and
     * prints the selection facts.
     */
    @Test
    void serveLinePrintsBorrowStateAndSelectionFacts() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java"));
        int start = source.indexOf("public boolean facet$getTexImage(");
        int end = source.indexOf("private int getTexImageServes;", start);
        assertTrue(start > 0 && end > start, "facet$getTexImage body must be locatable");
        String body = source.substring(start, end);
        assertTrue(body.contains("hasLivePresentBorrow()"),
                "the serve must capture the borrow state at selection time");
        assertTrue(body.contains("facet$ownedColorImage()"),
                "the serve must read the owned image apart from the accessor");
        assertTrue(body.contains("facet$borrowedColorImage()"),
                "the serve must read the borrowed image apart from the accessor");
        assertTrue(body.contains("passAttachedColorImage()"),
                "the serve must compare its selection against the pass-attached image");
        assertTrue(body.contains("borrowLive=") && body.contains("selectedIsPassAttached="),
                "the serve line must print borrowLive and selectedIsPassAttached");
    }

    /**
     * Structural exception: the between-frames serve path and the present-side recording seat
     * are device-bound (readback and present on a live swapchain). The recording method and the
     * accessors are executed directly above; this pin certifies the wiring.
     */
    @Test
    void betweenFramesServeAndThePresentRecordingAreWired() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java"));
        int start = source.indexOf("public boolean facet$getTexImage(");
        int end = source.indexOf("private int getTexImageServes;", start);
        assertTrue(start > 0 && end > start, "facet$getTexImage body must be locatable");
        String body = source.substring(start, end);
        assertTrue(body.contains("facet$lastPresentedColorImage()"),
                "a between-frames main-frame serve must read the last presented frame's image");
        assertTrue(body.contains("serveViaLastPresented"),
                "the serve must record whether it served via the last presented frame");
        assertTrue(body.contains("serveVia="),
                "the serve line must print serveVia");
        assertTrue(source.contains("facet$lastPresentedColorLayout()"),
                "the readback must name the last presented image's resting layout");
        assertTrue(source.contains("facet$lastPresentedWasBorrowed()"),
                "the borrowed row-order conversion must cover the released borrow");

        String present = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java"));
        assertTrue(present.contains("facet$notePresentedFrame(presentedCandidateImage"),
                "a successful present must record the image it put on screen");
    }
}
