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

    private static final int ROW_HEIGHT = 20;
    // Title line plus the pack state line (ruling Q-A section 7: the activation
    // state and, for FAILED / COMPILE_FAILED, its reason are shown on this screen).
    private static final int HEADER_HEIGHT = 44;
    private static final int FOOTER_HEIGHT = 30;

    private final GuiScreen parent;
    private final Deque<OptionMenuElementScreen> screenStack = new ArrayDeque<>();
    private final List<Row> rows = new ArrayList<>();
    private int scrollOffset;
    private final ShaderPackFiles shaderPackFiles = new ShaderPackFiles();

    private record Row(int x, int y, int w, int h, String label, String value, boolean selected,
                       boolean changed, Runnable action) {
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
        drawString(fontRenderer, stateLine, px + 12, top + 24, failed ? TEXT_ERROR : TEXT_MUTED);

        rows.clear();
        int y = top + HEADER_HEIGHT - scrollOffset;
        int contentBottom = bottom - FOOTER_HEIGHT;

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
        OptionMenuContainer menu = runtime().optionMenu();
        boolean dirty = false;
        if (menu != null) {
            y += 6;
            OptionMenuElementScreen screen = screenStack.isEmpty() ? menu.mainScreen : screenStack.peek();
            Map<String, String> pending = runtime().pendingOptionValues();
            // Apply follows the real diff against the applied values: pending
            // is seeded with the saved overrides, so a non-empty pending map
            // is not an edit, and Apply with zero edits used to pay a full
            // pack recompile.
            OptionValues applied = runtime().appliedOptionValues();
            dirty = applied != null && new PendingOptionValues(applied, pending).hasChanges();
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
        boolean canApply = active != null && dirty;
        drawButton(applyX, footerY, buttonW, I18n.format("facet.options.shaders.apply"), mouseX, mouseY, canApply);
        if (!screenStack.isEmpty()) {
            drawButton(px + 12, footerY, buttonW, I18n.format("facet.options.shaders.back"), mouseX, mouseY, true);
        }
        rows.add(new Row(doneX, footerY, buttonW, 18, "", "", false, false,
                () -> mc.displayGuiScreen(parent)));
        if (canApply) {
            rows.add(new Row(applyX, footerY, buttonW, 18, "", "", false, false,
                    ShaderPackAccess::applyPendingOptions));
        }
        if (!screenStack.isEmpty()) {
            rows.add(new Row(px + 12, footerY, buttonW, 18, "", "", false, false, screenStack::pop));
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
                    () -> pending.put(bool.optionId, Boolean.toString(!on)));
        }
        if (element instanceof OptionMenuStringOptionElement str) {
            PendingOptionValues values = str.getPendingOptionValues(pending);
            String current = values.getStringValueOrDefault(str.optionId);
            boolean changed = values.isChanged(str.optionId);
            return addRow(px, pw, y, contentBottom, mouseX, mouseY,
                    packText("option." + str.optionId, str.option.getName()),
                    current, false, changed,
                    () -> {
                        // A sliders= option steps through its [min max step] range;
                        // cycling the bracket tokens themselves (the previous
                        // behavior) offered only min, max and the step as values
                        // and no value in between (BH8-1).
                        if (str.slider) {
                            java.util.Optional<org.soutalab.facet.shader.shaderpack.option.StringOption.SliderRange>
                                    range = str.option.sliderRange();
                            if (range.isPresent()) {
                                pending.put(str.optionId, range.get().nextValue(current));
                                return;
                            }
                        }
                        List<String> allowed = str.option.getAllowedValues();
                        if (!allowed.isEmpty()) {
                            int index = allowed.indexOf(current);
                            pending.put(str.optionId, allowed.get((index + 1) % allowed.size()));
                        }
                    });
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
                    () -> {
                        if (result.next != null) {
                            profile.applyProfile(result.next, pending);
                        }
                    });
        }
        if (element instanceof OptionMenuLinkElement link) {
            OptionMenuElementScreen target = menu.subScreens.get(link.targetScreenId);
            if (target != null) {
                return addRow(px, pw, y, contentBottom, mouseX, mouseY,
                        packText("screen." + link.targetScreenId, link.targetScreenId), ">", false, false,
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

    private int addRow(int px, int pw, int y, int contentBottom, int mouseX, int mouseY,
                       String label, String value,
                       boolean selected, boolean changed, Runnable action) {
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
            rows.add(new Row(x, y, w, ROW_HEIGHT - 2, label, value, selected, changed, action));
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
        if (mouseButton == 0) {
            for (Row row : rows) {
                if (row.contains(mouseX, mouseY)) {
                    row.action().run();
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
