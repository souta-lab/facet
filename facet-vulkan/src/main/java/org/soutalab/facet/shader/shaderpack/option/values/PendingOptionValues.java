package org.soutalab.facet.shader.shaderpack.option.values;

import org.soutalab.facet.shader.shaderpack.OptionalBoolean;
import org.soutalab.facet.shader.shaderpack.option.MergedBooleanOption;
import org.soutalab.facet.shader.shaderpack.option.MergedStringOption;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;

import java.util.Map;
import java.util.Optional;

/**
 * The applied option values overlaid with the menu's pending edits, as a view.
 *
 * <p>Every option element on the pack screen is asked for its pending-applied
 * values once per frame, and the old answer - a full {@link MutableOptionValues}
 * copy plus an {@code addAll} across every declared option - costs O(option
 * count) per row, so drawing a screen of N option rows was O(N^2) per frame.
 * This view answers the same reads lazily: per option name a pending entry wins,
 * resets the option to its default, or is ignored exactly as
 * {@link MutableOptionValues#addAll} merged it, and a name absent from pending
 * answers with the applied value. The rare materializing calls
 * ({@link #mutableCopy()}, {@link #toImmutable()}, {@link #getOptionsChanged()})
 * still produce the same merged result.
 *
 * <p>The view reads the live pending map; the screen queries the values it
 * fetched inside the same row pass, so the answer matches what the copy gave.
 */
public final class PendingOptionValues implements OptionValues {
	private final OptionValues applied;
	private final Map<String, String> pending;

	public PendingOptionValues(OptionValues applied, Map<String, String> pending) {
		this.applied = applied;
		this.pending = pending;
	}

	@Override
	public OptionalBoolean getBooleanValue(String name) {
		MergedBooleanOption option = getOptionSet().getBooleanOptions().get(name);
		String value = pending.get(name);
		if (option != null && value != null) {
			boolean actualValue;
			// Match addAll: a boolean spelling in any case (TRUE/False,
			// ASCII-padded) is that boolean, so the pending view cannot
			// read as the default what materialize() applies as the
			// value; a control pad resets in both.
			String token = MutableOptionValues.stripAsciiWhitespace(value);
			if (token.equalsIgnoreCase("true") || token.equals("1")) {
				actualValue = true;
			} else if (token.equalsIgnoreCase("false") || token.equals("0")) {
				actualValue = false;
			} else {
				// An unreadable pending value resets the option, like addAll.
				actualValue = option.getOption().getDefaultValue();
			}
			if (actualValue == option.getOption().getDefaultValue()) {
				return OptionalBoolean.DEFAULT;
			}
			return actualValue ? OptionalBoolean.TRUE : OptionalBoolean.FALSE;
		}
		return applied.getBooleanValue(name);
	}

	@Override
	public Optional<String> getStringValue(String name) {
		MergedStringOption option = getOptionSet().getStringOptions().get(name);
		String value = pending.get(name);
		if (option != null && value != null) {
			// A pending value equal to the option default drops the override,
			// like addAll; any other pending value wins unchecked.
			return value.equals(option.getOption().getDefaultValue())
					? Optional.empty() : Optional.of(value);
		}
		return applied.getStringValue(name);
	}

	@Override
	public int getOptionsChanged() {
		return materialize().getOptionsChanged();
	}

	@Override
	public MutableOptionValues mutableCopy() {
		return materialize();
	}

	@Override
	public ImmutableOptionValues toImmutable() {
		return materialize().toImmutable();
	}

	@Override
	public OptionSet getOptionSet() {
		return applied.getOptionSet();
	}

	private MutableOptionValues materialize() {
		MutableOptionValues values = applied.mutableCopy();
		values.addAll(pending);
		return values;
	}
}
