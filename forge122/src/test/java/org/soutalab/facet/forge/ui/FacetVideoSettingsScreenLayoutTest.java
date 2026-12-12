package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.ui.OptionEntry.ConfigTarget;
import org.soutalab.facet.forge.ui.OptionEntry.OptionGroup;
import org.soutalab.facet.forge.ui.OptionEntry.OptionPage;
import org.soutalab.facet.forge.ui.OptionEntry.ToggleOption;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Layout contracts for the sidebar video settings screen: the panel is centered and
 * capped, the pane sits right of a fixed-width sidebar, the panel's height follows the
 * active section's content (the dead-space rule), and the description field's timing
 * line follows the entry's flags.
 *
 * <p>Conversion (#451): the layout geometry and timing seats are executed
 * directly. Structural pin (AGENTS.md): only the two draw-seat shapes stay
 * source-pinned - description/pack lines never drawn unwrapped, and the
 * sidebar drawn after the pane scissor is disabled - because both are call
 * order / call choice inside game-bound draw methods (live GuiScreen, font
 * renderer, GL scissor state) that no unit test can stand up, and that
 * shape is itself the contract. Those pins are labelled at their tests.
 */
class FacetVideoSettingsScreenLayoutTest {

    private static OptionPage pageWithRows(int rows) {
        List<OptionEntry<?>> entries = new java.util.ArrayList<>();
        for (int i = 0; i < rows; i++) {
            AtomicBoolean backing = new AtomicBoolean();
            entries.add(new ToggleOption("test." + i, "test.tooltip", ConfigTarget.FACET,
                    EnumSet.noneOf(OptionFlag.class), backing::get, backing::set));
        }
        return new OptionPage("test", "test.title", List.of(new OptionGroup("test.group", entries)));
    }

    @Test
    void panelIsCenteredAndCapped() {
        assertEquals(600, FacetVideoSettingsScreen.panelWidth(854));
        assertEquals(127, FacetVideoSettingsScreen.panelLeft(854));
        assertEquals(384, FacetVideoSettingsScreen.panelWidth(400));
        assertEquals(8, FacetVideoSettingsScreen.panelLeft(400));
    }

    @Test
    void paneSitsRightOfTheSidebar() {
        assertEquals(FacetVideoSettingsScreen.panelLeft(854) + 132,
                FacetVideoSettingsScreen.paneLeft(854));
        assertEquals(600 - 132, FacetVideoSettingsScreen.paneWidth(854));
    }

    @Test
    void contentHeightCountsGroupsHeadersAndRows() {
        // 4 top padding + 18 group header + 3 rows * 24 + 6 group gap.
        assertEquals(100, FacetVideoSettingsScreen.contentHeight(pageWithRows(3)));
        assertEquals(100 + 5 * 24, FacetVideoSettingsScreen.contentHeight(pageWithRows(8)));
    }

    @Test
    void panelHeightFollowsShortContentDownToTheSidebarFloor() {
        // A 3-row section on a tall screen: the panel is the sidebar's height
        // (8 sections * 24 + version block), not the full screen height.
        int height = FacetVideoSettingsScreen.panelHeight(480, 100, 8);
        assertEquals(FacetVideoSettingsScreen.sidebarHeight(8), height);
        assertTrue(height < 480 - 100, "short sections must not leave a full-height panel");
    }

    @Test
    void panelHeightCapsAtTheScreenForLongContent() {
        int height = FacetVideoSettingsScreen.panelHeight(480, 400, 8);
        assertEquals(480 - 16, height);
        assertTrue(FacetVideoSettingsScreen.panelHeight(240, 5000, 8) <= 240 - 16);
    }

    @Test
    void panelIsVerticallyCentered() {
        int panelH = FacetVideoSettingsScreen.panelHeight(480, 100, 8);
        int top = FacetVideoSettingsScreen.panelTop(480, panelH);
        assertEquals((480 - panelH) / 2, top);
    }

    @Test
    void sidebarHeightReservesTheFootBandBelowTheItems() {
        // The sidebar floor is the top padding, one 24-high item per section,
        // the foot's reserved band (26) and the panel's footer row (28): at
        // that height the list's end meets the band's top exactly.
        assertEquals(252, FacetVideoSettingsScreen.sidebarHeight(8));
        assertEquals(24, FacetVideoSettingsScreen.sidebarHeight(8)
                - FacetVideoSettingsScreen.sidebarHeight(7));
        int panelH = FacetVideoSettingsScreen.sidebarHeight(8);
        assertEquals(FacetVideoSettingsScreen.sidebarItemTop(0, 8),
                FacetVideoSettingsScreen.sidebarFooterTop(0, panelH));
    }

    @Test
    void lastSidebarItemRectNeverIntersectsTheFootBand() {
        // On every screen tall enough to hold the sidebar floor, the last
        // item's rect ends at or above the foot band's top: the version and
        // backend lines are never drawn over a section label.
        for (int screenHeight : new int[] {270, 360, 480, 720}) {
            int panelH = FacetVideoSettingsScreen.panelHeight(screenHeight, 0, 8);
            int top = FacetVideoSettingsScreen.panelTop(screenHeight, panelH);
            int lastBottom = FacetVideoSettingsScreen.sidebarItemTop(top, 7) + 24;
            int bandTop = FacetVideoSettingsScreen.sidebarFooterTop(top, panelH);
            assertTrue(lastBottom <= bandTop,
                    "screen " + screenHeight + ": last item bottom " + lastBottom
                            + " enters the foot band at " + bandTop);
            assertTrue(FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, 7),
                    "screen " + screenHeight + ": the last item must be presented whole");
            assertEquals(bandTop, FacetVideoSettingsScreen.sidebarListBottom(top, panelH));
        }
    }

    @Test
    void sidebarClicksUseTheDrawnGeometry() {
        // Floor case (short section on a tall screen): every item's centre
        // selects that item, and the foot band - version line, backend line
        // and all - selects nothing.
        int panelH = FacetVideoSettingsScreen.panelHeight(480, 100, 8);
        int top = FacetVideoSettingsScreen.panelTop(480, panelH);
        for (int i = 0; i < 8; i++) {
            int centre = FacetVideoSettingsScreen.sidebarItemTop(top, i) + 12;
            assertEquals(i, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, centre, 8));
        }
        int bandTop = FacetVideoSettingsScreen.sidebarFooterTop(top, panelH);
        assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, bandTop + 2, 8));
        assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, bandTop + 13, 8));
        assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, bandTop + 25, 8));
        assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, top + 3, 8));

        // Clamped case (a 240-high scaled screen caps the panel below the
        // sidebar floor): an item that would reach into the band is not
        // presented, so its old centre selects nothing either - the click
        // geometry never disagrees with what is drawn.
        int clampedH = FacetVideoSettingsScreen.panelHeight(240, 5000, 8);
        int clampedTop = FacetVideoSettingsScreen.panelTop(240, clampedH);
        assertTrue(!FacetVideoSettingsScreen.sidebarItemFullyVisible(clampedTop, clampedH, 7));
        assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(
                clampedTop, clampedH, FacetVideoSettingsScreen.sidebarItemTop(clampedTop, 7) + 12, 8));
        assertEquals(0, FacetVideoSettingsScreen.sidebarItemAt(
                clampedTop, clampedH, FacetVideoSettingsScreen.sidebarItemTop(clampedTop, 0) + 12, 8));
    }

    @Test
    void sidebarScrollReachesEveryItemAtTheClampedHeight() {
        // The clamped case (a 240-high scaled screen caps the panel below the
        // sidebar floor): the list region holds 164 of the 192 item pixels, so
        // the list scrolls by the 28px difference and every item can be
        // presented whole - and clicked - at some offset in that range.
        int panelH = FacetVideoSettingsScreen.panelHeight(240, 5000, 8);
        int top = FacetVideoSettingsScreen.panelTop(240, panelH);
        int listBottom = FacetVideoSettingsScreen.sidebarListBottom(top, panelH);
        int maxScroll = FacetVideoSettingsScreen.sidebarMaxScroll(top, panelH, 8);
        assertEquals(28, maxScroll);

        // Unscrolled, the last two items are not presented, as before.
        for (int i = 0; i < 6; i++) {
            assertTrue(FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, i, 0),
                    "item " + i + " must be presented unscrolled");
        }
        assertTrue(!FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, 6, 0));
        assertTrue(!FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, 7, 0));

        // At the least offset that presents each item whole, its centre
        // selects that item: all eight sections are reachable by scrolling.
        for (int i = 0; i < 8; i++) {
            int unscrolledBottom = FacetVideoSettingsScreen.sidebarItemTop(top, i) + 24;
            int offset = Math.max(0, unscrolledBottom - listBottom);
            assertTrue(offset <= maxScroll, "item " + i + " must be reachable within the scroll range");
            assertTrue(FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, i, offset),
                    "item " + i + " must be presented whole at offset " + offset);
            int centre = FacetVideoSettingsScreen.sidebarItemTop(top, i, offset) + 12;
            assertEquals(i, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, centre, 8, offset),
                    "item " + i + " must be clickable at offset " + offset);
        }

        // Fully scrolled, the tail items are presented and the head item has
        // scrolled off the top: it is neither drawn nor clickable there.
        assertTrue(FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, 6, maxScroll));
        assertTrue(FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, 7, maxScroll));
        assertTrue(!FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, 0, maxScroll));
    }

    @Test
    void sidebarItemsNeverEnterTheFootBandAtAnyScrollOffset() {
        // At every offset in the range, a presented item's rect stays inside
        // the list region, the foot band selects nothing, and every point of
        // the list region resolves to the item whose drawn rect contains it.
        int panelH = FacetVideoSettingsScreen.panelHeight(240, 5000, 8);
        int top = FacetVideoSettingsScreen.panelTop(240, panelH);
        int listTop = FacetVideoSettingsScreen.sidebarListTop(top);
        int bandTop = FacetVideoSettingsScreen.sidebarFooterTop(top, panelH);
        int maxScroll = FacetVideoSettingsScreen.sidebarMaxScroll(top, panelH, 8);
        for (int scroll = 0; scroll <= maxScroll; scroll++) {
            for (int i = 0; i < 8; i++) {
                if (FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, i, scroll)) {
                    int y = FacetVideoSettingsScreen.sidebarItemTop(top, i, scroll);
                    assertTrue(y >= listTop && y + 24 <= bandTop,
                            "scroll " + scroll + ": item " + i + " rect [" + y + ", " + (y + 24)
                                    + ") leaves the list region [" + listTop + ", " + bandTop + ")");
                }
            }
            assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, bandTop + 2, 8, scroll));
            assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, bandTop + 13, 8, scroll));
            assertEquals(-1, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, bandTop + 25, 8, scroll));
            for (int y = listTop; y < bandTop; y++) {
                int index = FacetVideoSettingsScreen.sidebarItemAt(top, panelH, y, 8, scroll);
                if (index >= 0) {
                    int itemTop = FacetVideoSettingsScreen.sidebarItemTop(top, index, scroll);
                    assertTrue(y >= itemTop && y < itemTop + 24,
                            "scroll " + scroll + ": point " + y + " resolved to item " + index
                                    + " whose rect does not contain it");
                    assertTrue(FacetVideoSettingsScreen.sidebarItemFullyVisible(top, panelH, index, scroll),
                            "scroll " + scroll + ": point " + y + " resolved to unpresented item " + index);
                }
            }
        }
    }

    @Test
    void sidebarNeverScrollsWhereTheFloorFits() {
        // On every screen tall enough to hold the sidebar floor the scroll
        // range is zero and the scrolled geometry is the unscrolled geometry:
        // the same rects are drawn and clicked as before the list could scroll.
        for (int screenHeight : new int[] {270, 360, 480, 720}) {
            int panelH = FacetVideoSettingsScreen.panelHeight(screenHeight, 0, 8);
            int top = FacetVideoSettingsScreen.panelTop(screenHeight, panelH);
            assertEquals(0, FacetVideoSettingsScreen.sidebarMaxScroll(top, panelH, 8),
                    "screen " + screenHeight + ": the list must not scroll when the floor fits");
            for (int i = 0; i < 8; i++) {
                assertEquals(FacetVideoSettingsScreen.sidebarItemTop(top, i),
                        FacetVideoSettingsScreen.sidebarItemTop(top, i, 0));
                int centre = FacetVideoSettingsScreen.sidebarItemTop(top, i) + 12;
                assertEquals(i, FacetVideoSettingsScreen.sidebarItemAt(top, panelH, centre, 8, 0),
                        "screen " + screenHeight + ": item " + i + " must stay clickable at its old rect");
            }
        }
    }

    @Test
    void sidebarScrollbarThumbRidesTheTrack() {
        // The thumb starts at the track's top, ends flush with the list
        // region's bottom at full scroll, and the drag mapping inverts the
        // thumb placement exactly, clamped at both ends.
        int panelH = FacetVideoSettingsScreen.panelHeight(240, 5000, 8);
        int top = FacetVideoSettingsScreen.panelTop(240, panelH);
        int listTop = FacetVideoSettingsScreen.sidebarListTop(top);
        int listBottom = FacetVideoSettingsScreen.sidebarListBottom(top, panelH);
        int maxScroll = FacetVideoSettingsScreen.sidebarMaxScroll(top, panelH, 8);
        int thumbH = FacetVideoSettingsScreen.sidebarScrollbarThumbHeight(top, panelH, 8);
        assertEquals(listTop, FacetVideoSettingsScreen.sidebarScrollbarThumbTop(top, panelH, 8, 0));
        assertEquals(listBottom, FacetVideoSettingsScreen.sidebarScrollbarThumbTop(top, panelH, 8, maxScroll) + thumbH);
        for (int scroll : new int[] {0, 7, 14, 21, 28}) {
            int thumbTop = FacetVideoSettingsScreen.sidebarScrollbarThumbTop(top, panelH, 8, scroll);
            assertTrue(thumbTop >= listTop && thumbTop + thumbH <= listBottom,
                    "scroll " + scroll + ": the thumb must stay on the track");
            assertEquals(scroll, FacetVideoSettingsScreen.sidebarScrollForThumbTop(top, panelH, 8, thumbTop),
                    "scroll " + scroll + ": the drag mapping must invert the thumb placement");
        }
        assertEquals(0, FacetVideoSettingsScreen.sidebarScrollForThumbTop(top, panelH, 8, listTop - 500));
        assertEquals(maxScroll, FacetVideoSettingsScreen.sidebarScrollForThumbTop(top, panelH, 8, listBottom + 500));
    }

    @Test
    void packContentHeightGrowsWithThePackCount() {
        assertEquals(116, FacetVideoSettingsScreen.packContentHeight(0));
        assertEquals(116 + 5 * 24, FacetVideoSettingsScreen.packContentHeight(5));
    }

    @Test
    void packContentHeightReservesRoomForWrappedStatusAndFileHelp() {
        // One line each for pack status and file help, plus 10px per wrapped line.
        assertEquals(116, FacetVideoSettingsScreen.packContentHeight(0, 2));
        assertEquals(116 + 10, FacetVideoSettingsScreen.packContentHeight(0, 3));
        assertEquals(116 + 5 * 24 + 20, FacetVideoSettingsScreen.packContentHeight(5, 4));
    }

    @Test
    void textWrapWidthLeavesTheContainerPadding() {
        assertEquals(448, FacetVideoSettingsScreen.textWrapWidth(460));
        assertEquals(259, FacetVideoSettingsScreen.textWrapWidth(271));
    }

    @Test
    void rowsAreDrawnOnlyWhenFullyInsideTheViewport() {
        // Fully inside: drawn. Straddling either edge: not drawn, so the pane
        // scissor can never slice a row's glyphs at the viewport's edge.
        assertTrue(FacetVideoSettingsScreen.rowFullyVisible(100, 22, 100, 200));
        assertTrue(FacetVideoSettingsScreen.rowFullyVisible(178, 22, 100, 200));
        assertTrue(!FacetVideoSettingsScreen.rowFullyVisible(99, 22, 100, 200));
        assertTrue(!FacetVideoSettingsScreen.rowFullyVisible(179, 22, 100, 200));
        assertTrue(!FacetVideoSettingsScreen.rowFullyVisible(200, 22, 100, 200));
    }

    // Structural pin (AGENTS.md): drawDescription/drawPackPage are
    // game-bound draw seats (font renderer, I18n, pack runtime), so the
    // never-drawn-unwrapped rule is pinned on which calls they make. The
    // wrap width they wrap to is executed above (textWrapWidth).
    /**
     * No line may enter the description field unwrapped, and the pack status
     * text may not be drawn raw: an unwrapped line runs past the field's (or
     * the pane's) right edge and is cut mid-word, which is the overflow the
     * tour photos showed on the hints and the pack state. The seat is which
     * draw calls a method makes, so it is pinned on the source.
     */
    @Test
    void descriptionLinesAndPackStatusAreNeverDrawnUnwrapped() throws IOException {
        String source = screenSource();
        int descStart = source.indexOf("private void drawDescription");
        int descEnd = source.indexOf("private void drawScrollbar", descStart);
        assertTrue(descStart >= 0 && descEnd > descStart, "drawDescription must exist");
        String description = source.substring(descStart, descEnd);
        assertTrue(!description.contains("lines.add(I18n.format"),
                "description lines must be wrapped before they are added");
        assertTrue(!description.contains("lines.add(packStateText())"),
                "the pack state must be wrapped before it is added");

        int packStart = source.indexOf("private void drawPackPage");
        int packEnd = source.indexOf("private int addPackRow", packStart);
        assertTrue(packStart >= 0 && packEnd > packStart, "drawPackPage must exist");
        String packPage = source.substring(packStart, packEnd);
        assertTrue(!packPage.contains("drawStringWithShadow(packStateText()"),
                "the pack status text must be wrapped before it is drawn");
    }

    private static String screenSource() throws IOException {
        String relative = "org/soutalab/facet/forge/ui/FacetVideoSettingsScreen.java";
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("forge122").resolve(direct));
    }

    // Structural pin (AGENTS.md): drawScreen's scissor bracket is GL/game
    // state, so sidebar-after-disable is pinned on the source call order,
    // which is itself the contract. The sidebar geometry it draws is
    // executed above.
    /**
     * The sidebar's text must be offered in the scissor-off part of the frame.
     * The immediate recorder's late scissor capture (BH-09) gives a group that
     * opened under a disabled scissor the live box as its clip when the group
     * closes while the test is enabled, so a sidebar drawn before the pane's
     * glScissor had every label clipped to the pane box and vanished while its
     * backgrounds - separate draws, closed before the enable - survived. The
     * seat is a call order in one method, so it is pinned on the source.
     */
    @Test
    void sidebarIsDrawnAfterThePaneScissorIsDisabled() throws IOException {
        String source = screenSource();
        int enable = source.indexOf("GL11.glEnable(GL11.GL_SCISSOR_TEST)");
        int disable = source.indexOf("GL11.glDisable(GL11.GL_SCISSOR_TEST)");
        int sidebar = source.indexOf("drawSidebar(left, top, panelH, mouseX, mouseY);");
        assertTrue(enable >= 0 && disable > enable,
                "the pane scissor bracket must exist in drawScreen");
        assertTrue(sidebar > disable,
                "drawSidebar must be called after the pane scissor is disabled, "
                        + "or the late scissor capture clips its labels to the pane box");
    }

    @Test
    void timingLineFollowsTheEntryFlags() {
        AtomicBoolean backing = new AtomicBoolean();
        ToggleOption restart = new ToggleOption("test.r", "test.tooltip", ConfigTarget.FACET,
                EnumSet.of(OptionFlag.REQUIRES_RESTART), backing::get, backing::set);
        ToggleOption reload = new ToggleOption("test.l", "test.tooltip", ConfigTarget.FACET,
                EnumSet.of(OptionFlag.REQUIRES_RENDERER_RELOAD), backing::get, backing::set);
        ToggleOption immediate = new ToggleOption("test.i", "test.tooltip", ConfigTarget.FACET,
                EnumSet.noneOf(OptionFlag.class), backing::get, backing::set);

        assertEquals("facet.options.timing.restart", FacetVideoSettingsScreen.timingKey(restart));
        assertEquals("facet.options.timing.renderer_reload", FacetVideoSettingsScreen.timingKey(reload));
        assertEquals("facet.options.timing.immediate", FacetVideoSettingsScreen.timingKey(immediate));
    }

    @Test
    void timingLineCoversEveryFlagAndTheStrongestRequirementWins() {
        AtomicBoolean backing = new AtomicBoolean();
        java.util.function.Function<EnumSet<OptionFlag>, ToggleOption> entry =
                flags -> new ToggleOption("test.x", "test.tooltip", ConfigTarget.FACET,
                        flags, backing::get, backing::set);
        assertEquals("facet.options.timing.asset_reload",
                FacetVideoSettingsScreen.timingKey(
                        entry.apply(EnumSet.of(OptionFlag.REQUIRES_ASSET_RELOAD))));
        assertEquals("facet.options.timing.renderer_update",
                FacetVideoSettingsScreen.timingKey(
                        entry.apply(EnumSet.of(OptionFlag.REQUIRES_RENDERER_UPDATE))));
        // A flag with no timing line of its own reads as immediate.
        assertEquals("facet.options.timing.immediate",
                FacetVideoSettingsScreen.timingKey(
                        entry.apply(EnumSet.of(OptionFlag.REQUIRES_MESH_THREADS_UPDATE))));
        // Combined flags report the strongest requirement, in seat order:
        // restart over asset reload over renderer reload over update.
        assertEquals("facet.options.timing.restart",
                FacetVideoSettingsScreen.timingKey(entry.apply(EnumSet.of(
                        OptionFlag.REQUIRES_RENDERER_UPDATE,
                        OptionFlag.REQUIRES_ASSET_RELOAD,
                        OptionFlag.REQUIRES_RESTART))));
        assertEquals("facet.options.timing.asset_reload",
                FacetVideoSettingsScreen.timingKey(entry.apply(EnumSet.of(
                        OptionFlag.REQUIRES_RENDERER_RELOAD,
                        OptionFlag.REQUIRES_ASSET_RELOAD))));
        assertEquals("facet.options.timing.renderer_reload",
                FacetVideoSettingsScreen.timingKey(entry.apply(EnumSet.of(
                        OptionFlag.REQUIRES_RENDERER_UPDATE,
                        OptionFlag.REQUIRES_RENDERER_RELOAD))));
    }

    @Test
    void panelGeometryHoldsAcrossScreenWidths() {
        for (int screenWidth : new int[] {240, 320, 400, 616, 854, 1280, 1920}) {
            int panelW = FacetVideoSettingsScreen.panelWidth(screenWidth);
            int left = FacetVideoSettingsScreen.panelLeft(screenWidth);
            assertTrue(panelW <= 600, "screen " + screenWidth + ": panel capped");
            assertTrue(panelW >= 240, "screen " + screenWidth + ": panel floor");
            assertEquals(screenWidth, left * 2 + panelW
                            + ((screenWidth - panelW) % 2),
                    "screen " + screenWidth + ": panel centred (within the odd pixel)");
            assertEquals(left + 132, FacetVideoSettingsScreen.paneLeft(screenWidth),
                    "screen " + screenWidth + ": pane right of the fixed sidebar");
            assertEquals(panelW - 132, FacetVideoSettingsScreen.paneWidth(screenWidth));
            assertEquals(FacetVideoSettingsScreen.paneWidth(screenWidth) - 12,
                    FacetVideoSettingsScreen.textWrapWidth(
                            FacetVideoSettingsScreen.paneWidth(screenWidth)),
                    "screen " + screenWidth + ": wrap width leaves the container padding");
        }
        // Below the floor the panel keeps its minimum width rather than
        // collapsing with the screen.
        assertEquals(240, FacetVideoSettingsScreen.panelWidth(200));
    }

    @Test
    void contentAndPackHeightsGrowMonotonicallyWithTheirInputs() {
        int previous = -1;
        for (int rows = 0; rows <= 12; rows++) {
            int height = FacetVideoSettingsScreen.contentHeight(pageWithRows(rows));
            assertTrue(height > previous, "more rows, more content height");
            if (rows > 0) {
                assertEquals(24, height - previous, "each row costs exactly one row pitch");
            }
            previous = height;
        }
        previous = -1;
        for (int packs = 0; packs <= 8; packs++) {
            int height = FacetVideoSettingsScreen.packContentHeight(packs);
            assertTrue(height > previous, "more packs, more pack content height");
            previous = height;
        }
        // Wrapped status/help lines below the two-line floor add nothing;
        // above it each line costs one text line.
        assertEquals(FacetVideoSettingsScreen.packContentHeight(3, 2),
                FacetVideoSettingsScreen.packContentHeight(3, 0));
        assertEquals(FacetVideoSettingsScreen.packContentHeight(3, 2),
                FacetVideoSettingsScreen.packContentHeight(3, 1));
        assertEquals(10, FacetVideoSettingsScreen.packContentHeight(3, 3)
                - FacetVideoSettingsScreen.packContentHeight(3, 2));
    }
}
