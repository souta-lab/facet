package org.soutalab.facet.forge.ui;

import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import org.soutalab.facet.shader.shaderpack.option.Profile;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuBooleanOptionElement;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuContainer;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuElement;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuElementScreen;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuLinkElement;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuOptionElement;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuProfileElement;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuStringOptionElement;
import org.soutalab.facet.shader.shaderpack.option.menu.ProfileElementTracker;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
import org.soutalab.facet.shader.shaderpack.option.values.PendingOptionValues;
import org.soutalab.facet.vulkan.pack.PackActivationMachine;
import org.soutalab.facet.vulkan.pack.ShaderPackRuntime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * The shader pack screen behind the video settings' Shaders tab: a pack list (Off plus every
 * pack in the shaderpacks folder) and, for the active pack, its own option menu - profiles,
 * boolean toggles and string choices - rendered as rows in the video settings' visual
 * language. Edits accumulate in the runtime's pending option values; Apply recompiles the
 * pack with them and persists the selection and overrides to the config.
 */
public class FacetShaderPackScreen extends GuiScreen {

    private static final int BG_PANEL = 0xCC10141C;
    private static final int BG_ROW = 0xB0181F2B;
    private static final int BG_ROW_HOVER = 0xD0243044;
    private static final int BG_ROW_SELECTED = 0xE02A3C58;
    private static final int ACCENT = 0xFF4FA8FF;
    private static final int BORDER = 0xFF334257;
    private static final int TEXT_PRIMARY = 0xFFFFFFFF;
    private static final int TEXT_MUTED = 0xFFB0BCCF;
    private static final int TEXT_CHANGED = 0xFF7CC4FF;
    private static final int TEXT_ERROR = 0xFFFF7C7C;
    // The description field's fill, matching the video settings field.
    private static final int BG_DESCRIPTION = 0xB00B0F16;

    private static final int ROW_HEIGHT = 20;
    // Title line plus the pack state line (ruling Q-A section 7: the activation
    // state and, for FAILED / COMPILE_FAILED, its reason are shown on this screen).
    private static final int HEADER_HEIGHT = 44;
    private static final int FOOTER_HEIGHT = 30;
    // The fixed description field's band above the footer, mirroring
    // FacetVideoSettingsScreen's DESCRIPTION_HEIGHT: the hovered row's pack
    // description (.comment lang text, source trailing comment fallback)
    // shows here instead of a floating tooltip (#4055).
    private static final int DESCRIPTION_HEIGHT = 42;

    private final GuiScreen parent;
    private final Deque<OptionMenuElementScreen> screenStack = new ArrayDeque<>();
    /** The menu {@link #screenStack}'s screens belong to; null when no pack menu is held. */
    private OptionMenuContainer stackMenu;
    private final List<Row> rows = new ArrayList<>();
    private int scrollOffset;
    private final ShaderPackFiles shaderPackFiles = new ShaderPackFiles();

    // The action receives the click delta: +1 left-click (next), -1 right-click
    // (previous), 0 shift-click (reset to the pack default). Plain rows (pack
    // list, folder, sub-screen links, footer) only run on +1, so a right or
    // shift click can never select a pack or press Apply/Done.
    private record Row(int x, int y, int w, int h, String label, String value, boolean selected,
                       boolean changed, String description,
                       java.util.function.IntConsumer action) {
        Row(int x, int y, int w, int h, String label, String value, boolean selected,
            boolean changed, java.util.function.IntConsumer action) {
            this(x, y, w, h, label, value, selected, changed, "", action);
        }

        boolean contains(int mx, int my) {
            return action != null && mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    public FacetShaderPackScreen(GuiScreen parent) {
        this.parent = parent;
    }

    ShaderPackFiles shaderPackFiles() {
        return this.shaderPackFiles;
    }

    @Override
    public void updateScreen() {
        if (this.shaderPackFiles.update()) {
            scrollOffset = 0;
        }
    }

    @Override
    public void onGuiClosed() {
        this.shaderPackFiles.clearDrops();
    }

    private ShaderPackRuntime runtime() {
        return ShaderPackAccess.runtime();
    }

    /**
     * Ties the sub-screen stack to the menu it came from and returns the current
     * menu. Every activation/apply compiles a fresh pack with a fresh menu
     * container, so a changed menu identity means the stack's element screens
     * belong to a replaced compile - another pack, or this pack before Apply:
     * rendering them would show the old options against the new pending map and
     * clicks would write the old option ids into it, for Apply to persist under
     * the new pack. Resetting on identity change covers pack switch, Apply, Off,
     * a failed compile, a dimension recompile and a file-change retry alike; a
     * redundant reselect compiles nothing, so the user's sub-screen survives it.
     */
    private OptionMenuContainer syncScreenStack() {
        OptionMenuContainer menu = runtime().optionMenu();
        if (resetStackForMenu(screenStack, stackMenu, menu)) {
            stackMenu = menu;
            scrollOffset = 0;
        }
        return menu;
    }

    /**
     * Clears {@code stack} when it was built from a different menu identity than
     * {@code menu} (including either side being null: Off / failed compile, then
     * reselect). Pure seat, split out so the contract is testable without a live
     * screen.
     *
     * @return whether the stack was reset
     */
    static <T> boolean resetStackForMenu(Deque<?> stack, T stackMenu, T menu) {
        if (stackMenu == menu) {
            return false;
        }
        stack.clear();
        return true;
    }

    /** The active pack's own text for {@code key} in the game language, or {@code raw}. */
    private String packText(String key, String raw) {
        return runtime().translate(mc.gameSettings.language, key, raw);
    }

    /** The lang key naming one activation state on the state line. */
    private static String stateLangKey(PackActivationMachine.State state) {
        return switch (state) {
            case OFF -> "facet.options.shaders.state.off";
            case ACTIVE -> "facet.options.shaders.state.active";
            case BACKOFF -> "facet.options.shaders.state.backoff";
            case FAILED -> "facet.options.shaders.state.failed";
            case COMPILE_FAILED -> "facet.options.shaders.state.compileFailed";
        };
    }

    private int panelX() {
        return Math.max(10, (this.width - 460) / 2);
    }

    private int panelW() {
        return Math.min(460, this.width - 20);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        int px = panelX();
        int pw = panelW();
        int top = 12;
        int bottom = this.height - 12;
        drawRect(px, top, px + pw, bottom, BG_PANEL);
        drawRect(px, top, px + pw, top + 1, BORDER);
        drawRect(px, bottom - 1, px + pw, bottom, BORDER);

        String title = I18n.format("facet.options.shaders.title");
        drawString(fontRenderer, title, px + 12, top + 10, TEXT_PRIMARY);
        String active = runtime().activePackName();
        String activeLabel = active == null
                ? I18n.format("facet.options.shaders.off")
                : active;
        drawString(fontRenderer, activeLabel, px + pw - 12 - fontRenderer.getStringWidth(activeLabel),
                top + 10, ACCENT);

        // The activation state line (ruling Q-A section 7 (i)): the machine's state
        // for the selected pack, with the last transition's reason next to the two
        // failure states - a pack that died must say so here, not only in the log.
        PackActivationMachine machine = runtime().activationMachine();
        PackActivationMachine.State packState = machine.state();
        String stateLine = I18n.format("facet.options.shaders.state",
                I18n.format(stateLangKey(packState)));
        boolean failed = packState == PackActivationMachine.State.FAILED
                || packState == PackActivationMachine.State.COMPILE_FAILED;
        if (failed && machine.lastTransitionReason() != null) {
            stateLine += " - " + I18n.format("facet.options.shaders.state.reason",
                    machine.lastTransitionReason());
        }
        String saveFailure = ShaderPackAccess.lastSaveFailure();
        if (saveFailure != null) {
            stateLine += " - " + saveFailure;
            failed = true;
        }
        if (ShaderPackAccess.hasPendingOptionPersistFailure()) {
            failed = true;
        }
        drawString(fontRenderer, stateLine, px + 12, top + 24, failed ? TEXT_ERROR : TEXT_MUTED);

        rows.clear();
        int y = top + HEADER_HEIGHT - scrollOffset;
        // The description band sits between the scrolling rows and the
        // footer; the footer geometry below is unchanged, and the scroll
        // range follows contentBottom, so rows can never slide under the
        // field or the buttons.
        int contentBottom = bottom - FOOTER_HEIGHT - DESCRIPTION_HEIGHT;

        y = addRow(px, pw, y, contentBottom, mouseX, mouseY,
                I18n.format("facet.options.shaders.files.open"), "",
                false, false, this.shaderPackFiles::openFolder);
        for (String line : fontRenderer.listFormattedStringToWidth(this.shaderPackFiles.message(), pw - 32)) {
            if (y >= top + HEADER_HEIGHT && y + 10 <= contentBottom) {
                drawString(fontRenderer, line, px + 16, y, TEXT_MUTED);
            }
            y += 10;
        }

        // Pack list.
        y = addRow(px, pw, y, contentBottom, mouseX, mouseY,
                I18n.format("facet.options.shaders.off"), "",
                active == null, false, () -> ShaderPackAccess.selectPack(""));
        List<String> packs = runtime().availablePacks();
        for (String pack : packs) {
            y = addRow(px, pw, y, contentBottom, mouseX, mouseY, pack, "",
                    pack.equals(active), false,
                    () -> ShaderPackAccess.selectPack(pack));
        }
        if (packs.isEmpty()) {
            if (y >= top + HEADER_HEIGHT && y + ROW_HEIGHT <= contentBottom) {
                drawString(fontRenderer, fontRenderer.trimStringToWidth(
                        I18n.format("facet.options.shaders.none"), pw - 24),
                        px + 12, y + 5, TEXT_MUTED);
            }
            y += ROW_HEIGHT;
        }

        // The active pack's option menu.
        OptionMenuContainer menu = syncScreenStack();
        if (menu != null) {
            y += 6;
            OptionMenuElementScreen screen = screenStack.isEmpty() ? menu.mainScreen : screenStack.peek();
            Map<String, String> pending = runtime().pendingOptionValues();
            for (OptionMenuElement element : screen.elements) {
                y = addElementRow(px, pw, y, contentBottom, mouseX, mouseY, element, menu, pending);
            }
        }

        int maxScroll = Math.max(0, (y + scrollOffset) - contentBottom);
        if (scrollOffset > maxScroll) {
            scrollOffset = maxScroll;
        }

        // Footer: Back (in a sub-screen), Apply, Done.
        int footerY = bottom - FOOTER_HEIGHT + 6;
        int buttonW = 90;
        int doneX = px + pw - 12 - buttonW;
        drawButton(doneX, footerY, buttonW, I18n.format("gui.done"), mouseX, mouseY, true);
        int applyX = doneX - 8 - buttonW;
        // Apply eligibility follows the selected pack and the pending/applied
        // diff, not the active compiled pack: a failed recompile deactivates
        // the pack, and a failed save leaves pending equal to applied, yet both
        // states must keep Apply enabled so the pending edits can be retried.
        boolean canApply = ShaderPackAccess.canApplyPendingOptions();
        drawButton(applyX, footerY, buttonW, I18n.format("facet.options.shaders.apply"), mouseX, mouseY, canApply);
        if (!screenStack.isEmpty()) {
            drawButton(px + 12, footerY, buttonW, I18n.format("facet.options.shaders.back"), mouseX, mouseY, true);
        }
        rows.add(new Row(doneX, footerY, buttonW, 18, "", "", false, false,
                leftClickOnly(() -> mc.displayGuiScreen(parent))));
        if (canApply) {
            rows.add(new Row(applyX, footerY, buttonW, 18, "", "", false, false,
                    leftClickOnly(ShaderPackAccess::applyPendingOptions)));
        }
        if (!screenStack.isEmpty()) {
            rows.add(new Row(px + 12, footerY, buttonW, 18, "", "", false, false,
                    leftClickOnly(screenStack::pop)));
        }

        drawDescription(px, pw, top, contentBottom, mouseX, mouseY);
    }

    /**
     * The fixed description field at the pane foot, mirroring
     * FacetVideoSettingsScreen.drawDescription: the hovered row's pack
     * description, wrapped and capped to the field, or the hint when
     * nothing hovered carries one. Skipped only on a screen too short for
     * the field to sit below the header; the footer stays usable either way.
     */
    private void drawDescription(int px, int pw, int top, int contentBottom,
                                 int mouseX, int mouseY) {
        if (contentBottom < top + HEADER_HEIGHT) {
            return;
        }
        int x = px + 8;
        int w = pw - 16;
        int y = contentBottom + 3;
        int h = DESCRIPTION_HEIGHT - 6;
        drawRect(x, y, x + w, y + h, BG_DESCRIPTION);
        drawRect(x, y, x + w, y + 1, BORDER);

        String description = "";
        for (Row row : rows) {
            if (row.contains(mouseX, mouseY)) {
                description = row.description();
                break;
            }
        }
        boolean hasDescription = !description.isBlank();
        String text = hasDescription
                ? description
                : I18n.format("facet.options.shaders.option_description_hint");
        List<String> lines = ShaderPackDescriptionText.descriptionLines(text,
                paragraph -> fontRenderer.listFormattedStringToWidth(paragraph, w - 12), 3);
        int ty = y + 5;
        for (String line : lines) {
            drawString(fontRenderer, line, x + 6, ty,
                    hasDescription ? TEXT_PRIMARY : TEXT_MUTED);
            ty += 10;
        }
    }

    private int addElementRow(int px, int pw, int y, int contentBottom, int mouseX, int mouseY,
                              OptionMenuElement element,
                              OptionMenuContainer menu, Map<String, String> pending) {
        if (element == OptionMenuElement.EMPTY) {
            return y + 6;
        }
        if (element instanceof OptionMenuBooleanOptionElement bool) {
            PendingOptionValues values = bool.getPendingOptionValues(pending);
            boolean on = values.getBooleanValueOrDefault(bool.optionId);
            boolean changed = values.isChanged(bool.optionId);
            return addRow(px, pw, y, contentBottom, mouseX, mouseY,
                    packText("option." + bool.optionId, bool.option.getName()),
                    I18n.format(on ? "options.on" : "options.off"),
                    false, changed,
                    ShaderPackDescriptionText.optionDescription(this::packText, bool.optionId,
                            bool.option.getComment().orElse(null)),
                    delta -> clickBooleanOption(pending, bool.optionId, on,
                            bool.option.getDefaultValue(), delta));
        }
        if (element instanceof OptionMenuStringOptionElement str) {
            PendingOptionValues values = str.getPendingOptionValues(pending);
            String current = values.getStringValueOrDefault(str.optionId);
            boolean changed = values.isChanged(str.optionId);
            return addRow(px, pw, y, contentBottom, mouseX, mouseY,
                    packText("option." + str.optionId, str.option.getName()),
                    ShaderPackDescriptionText.valueLabel(this::packText, str.optionId, current),
                    false, changed,
                    ShaderPackDescriptionText.optionDescription(this::packText, str.optionId,
                            str.option.getComment().orElse(null)),
                    // A sliders= option steps through its [min max step] range;
                    // cycling the bracket tokens themselves (the previous
                    // behavior) offered only min, max and the step as values
                    // and no value in between (BH8-1).
                    delta -> clickStringOption(pending, str.optionId, current,
                            str.option.getDefaultValue(), str.option.getAllowedValues(),
                            str.slider ? str.option.sliderRange().orElse(null) : null, delta));
        }
        if (element instanceof OptionMenuProfileElement profile) {
            OptionValues values = profile.getPendingOptionValues(pending);
            var result = profile.profiles.scan(profile.options, values);
            String currentName = result.current
                    .map(p -> packText("profile." + p.name, p.name))
                    .orElse(I18n.format("facet.options.shaders.custom"));
            return addRow(px, pw, y, contentBottom, mouseX, mouseY,
                    I18n.format(ProfileElementTracker.isSecondProfileSet(profile)
                            ? "facet.options.shaders.profile2"
                            : "facet.options.shaders.profile"), currentName, false,
                    profile.isChanged(pending),
                    ShaderPackDescriptionText.profileDescription(this::packText,
                            result.current.map(p -> p.name).orElse(null)),
                    delta -> {
                        if (delta == 0) {
                            profile.resetToDefaults(pending);
                        } else {
                            Profile target = delta < 0 ? result.previous : result.next;
                            if (target != null) {
                                profile.applyProfile(target, pending);
                            }
                        }
                    });
        }
        if (element instanceof OptionMenuLinkElement link) {
            OptionMenuElementScreen target = menu.subScreens.get(link.targetScreenId);
            if (target != null) {
                return addRow(px, pw, y, contentBottom, mouseX, mouseY,
                        packText("screen." + link.targetScreenId, link.targetScreenId), ">", false, false,
                        ShaderPackDescriptionText.screenDescription(this::packText,
                                link.targetScreenId),
                        () -> screenStack.push(target));
            }
            return y;
        }
        return y;
    }

    /** The row background: selected wins over hover, as in the video settings pack list. */
    static int rowBackground(boolean selected, boolean hovered) {
        return selected ? BG_ROW_SELECTED : hovered ? BG_ROW_HOVER : BG_ROW;
    }

    /** Whether the mouse is over the drawn row, with the same bounds as its click target. */
    static boolean rowHovered(int mouseX, int mouseY, int x, int y, int w, int h) {
        return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    /** The width a label may use: the row minus padding, and minus the value and its gap. */
    static int labelMaxWidth(int rowW, int valueW) {
        return Math.max(0, rowW - 16 - (valueW > 0 ? valueW + 8 : 0));
    }

    /** A plain row's action: left-click only, right/shift clicks do nothing. */
    private static java.util.function.IntConsumer leftClickOnly(Runnable action) {
        return delta -> {
            if (delta == 1) {
                action.run();
            }
        };
    }

    /**
     * The click delta for an option row: left-click steps forward (+1),
     * right-click steps backward (-1, the house CycleOption convention),
     * and shift-click with either button resets to the pack default (0).
     */
    static int clickDelta(int mouseButton, boolean shiftKeyDown) {
        if (shiftKeyDown) {
            return 0;
        }
        return mouseButton == 1 ? -1 : 1;
    }

    /**
     * One click on a boolean option row. Either button toggles (two
     * values, previous is next); shift resets to the pack default,
     * written into pending explicitly because dropping the entry would
     * show the applied value - unless the row already shows the default
     * with no pending entry, where writing one would only mark the row
     * changed for nothing.
     */
    static void clickBooleanOption(Map<String, String> pending, String optionId, boolean current,
                                   boolean defaultValue, int delta) {
        if (delta == 0) {
            if (current != defaultValue || pending.containsKey(optionId)) {
                pending.put(optionId, Boolean.toString(defaultValue));
            }
        } else {
            pending.put(optionId, Boolean.toString(!current));
        }
    }

    /**
     * One click on a string option row: cycle the allowed values by the
     * delta (wrapping both ways; a current value outside the list steps
     * forward onto the first value, as before, and backward onto the
     * last), step a slider range up/down, or - on shift - reset to the
     * pack default, written explicitly for the same reason as
     * {@link #clickBooleanOption}.
     */
    static void clickStringOption(Map<String, String> pending, String optionId, String current,
                                  String defaultValue, List<String> allowedValues,
                                  org.soutalab.facet.shader.shaderpack.option.StringOption.SliderRange range,
                                  int delta) {
        if (delta == 0) {
            if (!current.equals(defaultValue) || pending.containsKey(optionId)) {
                pending.put(optionId, defaultValue);
            }
            return;
        }
        if (range != null) {
            pending.put(optionId, delta < 0 ? range.prevValue(current) : range.nextValue(current));
            return;
        }
        if (!allowedValues.isEmpty()) {
            int index = allowedValues.indexOf(current);
            int target = index < 0
                    ? (delta < 0 ? allowedValues.size() - 1 : 0)
                    : Math.floorMod(index + delta, allowedValues.size());
            pending.put(optionId, allowedValues.get(target));
        }
    }

    private int addRow(int px, int pw, int y, int contentBottom, int mouseX, int mouseY,
                       String label, String value,
                       boolean selected, boolean changed, Runnable action) {
        return addRow(px, pw, y, contentBottom, mouseX, mouseY, label, value, selected, changed,
                "", leftClickOnly(action));
    }

    private int addRow(int px, int pw, int y, int contentBottom, int mouseX, int mouseY,
                       String label, String value,
                       boolean selected, boolean changed, String description, Runnable action) {
        return addRow(px, pw, y, contentBottom, mouseX, mouseY, label, value, selected, changed,
                description, leftClickOnly(action));
    }

    private int addRow(int px, int pw, int y, int contentBottom, int mouseX, int mouseY,
                       String label, String value,
                       boolean selected, boolean changed, String description,
                       java.util.function.IntConsumer action) {
        if (y >= HEADER_HEIGHT + 12 && y + ROW_HEIGHT <= contentBottom) {
            int x = px + 8;
            int w = pw - 16;
            drawRect(x, y, x + w, y + ROW_HEIGHT - 2,
                    rowBackground(selected, rowHovered(mouseX, mouseY, x, y, w, ROW_HEIGHT - 2)));
            int labelColor = changed ? TEXT_CHANGED : TEXT_PRIMARY;
            int valueW = value.isEmpty() ? 0 : fontRenderer.getStringWidth(value);
            drawString(fontRenderer,
                    fontRenderer.trimStringToWidth(label, labelMaxWidth(w, valueW)),
                    x + 8, y + 5, labelColor);
            if (!value.isEmpty()) {
                drawString(fontRenderer, value, x + w - 8 - valueW, y + 5, TEXT_MUTED);
            }
            rows.add(new Row(x, y, w, ROW_HEIGHT - 2, label, value, selected, changed,
                    description, action));
        }
        return y + ROW_HEIGHT;
    }

    private void drawButton(int x, int y, int w, String label, int mouseX, int mouseY,
                            boolean enabled) {
        boolean hover = enabled && mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + 18;
        drawRect(x, y, x + w, y + 18, hover ? BG_ROW_HOVER : BG_ROW);
        drawCenteredString(fontRenderer, label, x + w / 2, y + 5,
                enabled ? TEXT_PRIMARY : TEXT_MUTED);
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        if (mouseButton == 0 || mouseButton == 1) {
            // Rows were built by the last draw; if the compile was replaced
            // since (pack switch / Apply in the same input batch), their
            // actions still name the old menu's options - drop the click
            // rather than write an old option id into the new pending map.
            OptionMenuContainer menuBefore = stackMenu;
            syncScreenStack();
            if (stackMenu != menuBefore) {
                return;
            }
            int delta = clickDelta(mouseButton, isShiftKeyDown());
            for (Row row : rows) {
                if (row.contains(mouseX, mouseY)) {
                    row.action().accept(delta);
                    return;
                }
            }
        }
    }

    @Override
    public void handleMouseInput() throws java.io.IOException {
        super.handleMouseInput();
        int wheel = org.lwjgl.input.Mouse.getEventDWheel();
        if (wheel != 0) {
            scrollOffset = Math.max(0, scrollOffset - Integer.signum(wheel) * ROW_HEIGHT * 3);
        }
    }
}
