package org.soutalab.facet.forge.ui;

import net.minecraft.client.resources.I18n;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Lightweight native option model for {@link FacetVideoSettingsScreen}.
 *
 * <p>Supports the control types used by Facet's video settings:
 * {@link SliderOption}, {@link ToggleOption}, {@link CycleOption}, and the
 * value-less {@link ButtonOption}.
 */
public abstract class OptionEntry<T> {

    public enum ConfigTarget {
        VANILLA,
        FACET,
        CLEANROOM
    }

    private final String nameKey;
    private final String tooltipKey;
    private final ConfigTarget target;
    private final Set<OptionFlag> flags;
    private final Supplier<T> getter;
    private final Consumer<T> setter;

    private T originalValue;
    private T pendingValue;
    private T appliedFrom;
    private T appliedValue;
    private boolean hasApplied;
    private BooleanSupplier enabledWhen = () -> true;

    protected OptionEntry(String nameKey, String tooltipKey, ConfigTarget target,
                          Set<OptionFlag> flags,
                          Supplier<T> getter, Consumer<T> setter) {
        this.nameKey = Objects.requireNonNull(nameKey, "nameKey");
        this.tooltipKey = Objects.requireNonNull(tooltipKey, "tooltipKey");
        this.target = Objects.requireNonNull(target, "target");
        this.flags = copyFlags(flags);
        this.getter = Objects.requireNonNull(getter, "getter");
        this.setter = Objects.requireNonNull(setter, "setter");
        refreshFromStorage();
    }

    /**
     * Gates interaction on live state (e.g. a parent switch): a disabled entry is drawn
     * greyed and ignores input, but keeps its value. Returns this entry for chaining.
     */
    public OptionEntry<T> enabledWhen(BooleanSupplier predicate) {
        this.enabledWhen = Objects.requireNonNull(predicate, "predicate");
        return this;
    }

    public boolean isEnabled() {
        return this.enabledWhen.getAsBoolean();
    }

    /**
     * Freezes the side-effect flags. A null or empty set stays legal and means
     * no flags, but a null element is refused by name instead of dying as an
     * unnamed NPE inside {@code EnumSet.copyOf}.
     */
    private static Set<OptionFlag> copyFlags(Set<OptionFlag> flags) {
        if (flags == null || flags.isEmpty()) {
            return Collections.emptySet();
        }
        for (OptionFlag flag : flags) {
            Objects.requireNonNull(flag, "flags element");
        }
        return Collections.unmodifiableSet(EnumSet.copyOf(flags));
    }

    /** Freezes a settings table, refusing a null table or element by name. */
    private static <E> List<E> copyFrozen(List<E> table, String name) {
        Objects.requireNonNull(table, name);
        for (int i = 0; i < table.size(); i++) {
            Objects.requireNonNull(table.get(i), name + "[" + i + "]");
        }
        return List.copyOf(table);
    }

    public final void refreshFromStorage() {
        this.originalValue = this.getter.get();
        this.pendingValue = this.originalValue;
    }

    /**
     * Adopts {@code value} as both the stored and the pending value. A control whose
     * display form normalizes the stored value (a slider snapping to its step) uses
     * this so the normalization alone never reports a change: an untouched control
     * must not be applied, saved, or fire its reload flags (#2170).
     */
    protected final void adoptStoredValue(T value) {
        this.originalValue = value;
        this.pendingValue = value;
    }

    public String getName() {
        return I18n.format(this.nameKey);
    }

    public String getNameKey() {
        return this.nameKey;
    }

    public String getTooltip() {
        return I18n.format(this.tooltipKey);
    }

    public ConfigTarget getTarget() {
        return this.target;
    }

    public Set<OptionFlag> getFlags() {
        return this.flags;
    }

    public T getValue() {
        return this.pendingValue;
    }

    public void setValue(T value) {
        this.pendingValue = value;
    }

    public boolean hasChanged() {
        return !Objects.equals(this.pendingValue, this.originalValue);
    }

    public void reset() {
        this.pendingValue = this.originalValue;
    }

    public void apply() {
        if (!hasChanged()) {
            return;
        }
        this.appliedFrom = this.originalValue;
        this.appliedValue = this.pendingValue;
        this.hasApplied = true;
        this.setter.accept(this.pendingValue);
        this.originalValue = this.getter.get();
        this.pendingValue = this.originalValue;
    }

    /**
     * Puts back what the last {@link #apply()} replaced and makes the applied value pending again,
     * for a save that failed after the entry was applied: the stored value goes back to what is
     * on disk and the change stays on screen as an unsaved one. Does nothing if nothing was applied.
     */
    public void unapply() {
        if (!this.hasApplied) {
            return;
        }
        this.hasApplied = false;
        this.setter.accept(this.appliedFrom);
        this.originalValue = this.getter.get();
        this.pendingValue = this.appliedValue;
    }

    public abstract String getDisplayValue();

    /**
     * Integer range slider control.
     */
    public static final class SliderOption extends OptionEntry<Integer> {
        private final int min;
        private final int max;
        private final int step;
        private final IntFunction<String> formatter;

        public SliderOption(String nameKey, String tooltipKey, ConfigTarget target,
                            Set<OptionFlag> flags,
                            int min, int max, int step, IntFunction<String> formatter,
                            Supplier<Integer> getter, Consumer<Integer> setter) {
            super(nameKey, tooltipKey, target, flags, getter, setter);
            if (max < min) {
                throw new IllegalArgumentException("max (" + max + ") < min (" + min + ")");
            }
            if (step <= 0) {
                throw new IllegalArgumentException("step must be positive: " + step);
            }
            this.min = min;
            this.max = max;
            this.step = step;
            this.formatter = Objects.requireNonNull(formatter, "formatter");
            adoptStoredValue(clampAndSnap(getValue()));
        }

        public int getMin() {
            return this.min;
        }

        public int getMax() {
            return this.max;
        }

        public int getStep() {
            return this.step;
        }

        public float getFraction() {
            if (this.max <= this.min) {
                return 0.0f;
            }
            int v = clampAndSnap(getValue());
            return (float) (v - this.min) / (float) (this.max - this.min);
        }

        public void setFromFraction(float fraction) {
            float clamped = Math.max(0.0f, Math.min(1.0f, fraction));
            int raw = Math.round(this.min + clamped * (this.max - this.min));
            setValue(clampAndSnap(raw));
        }

        private int clampAndSnap(int value) {
            int clamped = Math.max(this.min, Math.min(this.max, value));
            int offset = clamped - this.min;
            int snapped = this.min + Math.round((float) offset / this.step) * this.step;
            return Math.max(this.min, Math.min(this.max, snapped));
        }

        @Override
        public String getDisplayValue() {
            return this.formatter.apply(getValue());
        }
    }

    /**
     * Boolean checkbox / toggle control.
     */
    public static final class ToggleOption extends OptionEntry<Boolean> {
        public ToggleOption(String nameKey, String tooltipKey, ConfigTarget target,
                            Set<OptionFlag> flags,
                            Supplier<Boolean> getter, Consumer<Boolean> setter) {
            super(nameKey, tooltipKey, target, flags, getter, setter);
        }

        public void toggle() {
            setValue(!Boolean.TRUE.equals(getValue()));
        }

        @Override
        public String getDisplayValue() {
            return Boolean.TRUE.equals(getValue())
                    ? I18n.format("options.on")
                    : I18n.format("options.off");
        }
    }

    /**
     * Discrete cycling control over a fixed list of values.
     */
    public static final class CycleOption<T> extends OptionEntry<T> {
        private final List<T> values;
        private final Function<T, String> labelProvider;

        public CycleOption(String nameKey, String tooltipKey, ConfigTarget target,
                           Set<OptionFlag> flags,
                           List<T> values, Function<T, String> labelProvider,
                           Supplier<T> getter, Consumer<T> setter) {
            super(nameKey, tooltipKey, target, flags, getter, setter);
            if (values == null || values.isEmpty()) {
                throw new IllegalArgumentException("values must not be empty");
            }
            this.values = copyFrozen(values, "values");
            this.labelProvider = Objects.requireNonNull(labelProvider, "labelProvider");
        }

        public void cycle(int delta) {
            int current = this.values.indexOf(getValue());
            if (current < 0) {
                current = 0;
            }
            int next = Math.floorMod(current + delta, this.values.size());
            setValue(this.values.get(next));
        }

        @Override
        public String getDisplayValue() {
            return this.labelProvider.apply(getValue());
        }
    }

    /**
     * Momentary push-button control. It carries no value of its own: pressing
     * it runs an action (opening a picker, a folder, ...), so it never
     * reports a change and the screen's pending/apply flow ignores it. A
     * setting the action leads to is applied through the entry that owns the
     * value - the font file button, for example, fills the picked path into
     * the font file cycle's pending value.
     */
    public static final class ButtonOption extends OptionEntry<String> {
        private final String captionKey;
        private final Runnable action;

        public ButtonOption(String nameKey, String tooltipKey, ConfigTarget target,
                            Set<OptionFlag> flags, String captionKey, Runnable action) {
            super(nameKey, tooltipKey, target, flags, () -> "", value -> {
            });
            this.captionKey = Objects.requireNonNull(captionKey, "captionKey");
            this.action = Objects.requireNonNull(action, "action");
        }

        /** Runs the button's action. */
        public void press() {
            this.action.run();
        }

        @Override
        public String getDisplayValue() {
            return I18n.format(this.captionKey);
        }
    }

    /**
     * Named visual group of options within a page.
     */
    public static final class OptionGroup {
        private final String titleKey;
        private final List<OptionEntry<?>> options;

        public OptionGroup(String titleKey, List<OptionEntry<?>> options) {
            this.titleKey = titleKey;
            this.options = copyFrozen(options, "options");
        }

        public String getTitle() {
            return this.titleKey == null ? "" : I18n.format(this.titleKey);
        }

        public List<OptionEntry<?>> getOptions() {
            return this.options;
        }
    }

    /**
     * One section of the video settings screen, listed in its sidebar. Most sections are
     * option groups; the shader pack section carries no option entries and is rendered by
     * the screen itself (pack list, runtime status, link to the pack option editor).
     */
    public static final class OptionPage {

        public enum Kind {
            OPTIONS,
            SHADER_PACKS
        }

        private final String id;
        private final String titleKey;
        private final List<OptionGroup> groups;
        private final Kind kind;

        public OptionPage(String id, String titleKey, List<OptionGroup> groups) {
            this(id, titleKey, groups, Kind.OPTIONS);
        }

        public OptionPage(String id, String titleKey, List<OptionGroup> groups, Kind kind) {
            this.id = Objects.requireNonNull(id, "id");
            this.titleKey = Objects.requireNonNull(titleKey, "titleKey");
            this.groups = copyFrozen(groups, "groups");
            this.kind = Objects.requireNonNull(kind, "kind");
        }

        public String getId() {
            return this.id;
        }

        public String getTitle() {
            return I18n.format(this.titleKey);
        }

        public List<OptionGroup> getGroups() {
            return this.groups;
        }

        public Kind getKind() {
            return this.kind;
        }
    }
}
