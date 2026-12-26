package org.soutalab.facet.shader.shaderpack.option.values;

import org.soutalab.facet.shader.shaderpack.OptionalBoolean;
import org.soutalab.facet.shader.shaderpack.option.MergedBooleanOption;
import org.soutalab.facet.shader.shaderpack.option.MergedStringOption;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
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
		// A null side froze into the view and every read then died
		// unnamed; refuse it here, by name. Null entries inside the
		// pending map stay legal - the reads already ignore them.
		this.applied = Objects.requireNonNull(applied, "A pending option-values view needs its applied values");
		this.pending = Objects.requireNonNull(pending, "A pending option-values view needs its pending overrides");
	}

	@Override
	public OptionalBoolean getBooleanValue(String name) {
		MergedBooleanOption option = getOptionSet().getBooleanOptions().get(name);
		String value = pending.get(name);
		if (option != null && value != null) {
			boolean actualValue;
			// Match addAll: a boolean spelling in any case (TRUE/False,
			// padded) is that boolean, so the pending view cannot read
			// as the default what materialize() applies as the value.
			int start = trimStart(value);
			int end = trimEnd(value, start);
			if (equalsAsciiIgnoreCase(value, start, end, "true")
					|| (end - start == 1 && value.charAt(start) == '1')) {
				actualValue = true;
			} else if (equalsAsciiIgnoreCase(value, start, end, "false")
					|| (end - start == 1 && value.charAt(start) == '0')) {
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

	/**
	 * Whether applying the pending values would change {@code name} from the
	 * value the pack currently runs with. This is the config screen's
	 * "changed" marker: pending is seeded with the saved overrides, so mere
	 * presence in the map marked every saved option changed on a fresh open
	 * and right after Apply, and stayed marked after toggling back. The view
	 * already normalises a pending entry exactly as the compiler's merge
	 * does (default-equal and unreadable-boolean entries read as the
	 * default), so the marker is a plain value comparison; a name the pack
	 * does not declare, or a null entry, is never a change.
	 */
	public boolean isChanged(String name) {
		if (getOptionSet().getBooleanOptions().containsKey(name)
				&& getBooleanValue(name) != applied.getBooleanValue(name)) {
			return true;
		}
		return getOptionSet().getStringOptions().containsKey(name)
				&& !getStringValue(name).equals(applied.getStringValue(name));
	}

	/**
	 * Whether applying the pending values would change anything: the config
	 * screen's Apply enablement, so clicking Apply with zero edits no longer
	 * pays a full pack recompile. Only pending keys can differ - a name
	 * absent from pending reads as its applied value, and an unknown or
	 * null entry is ignored by the compiler, so neither is a change.
	 */
	public boolean hasChanges() {
		for (String name : pending.keySet()) {
			if (name != null && isChanged(name)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The pending map as it should be persisted on Apply: entries that
	 * compile as the option's default (default-equal in any boolean
	 * spelling, unreadable booleans) and null entries are dropped instead of
	 * being re-saved forever. Entries naming options the pack does not
	 * declare are kept: an option can be temporarily absent from the parsed
	 * set (ambiguous definitions are dropped, a pack update can remove and
	 * later restore an option), so deleting a saved entry the current parse
	 * does not know would lose the user's setting irreversibly, and the
	 * compiler already ignores it.
	 */
	public Map<String, String> prunedOverrides() {
		Map<String, String> pruned = new LinkedHashMap<>();
		for (Map.Entry<String, String> entry : pending.entrySet()) {
			String name = entry.getKey();
			String value = entry.getValue();
			if (name == null || value == null) {
				continue;
			}
			boolean declared = getOptionSet().getBooleanOptions().containsKey(name)
					|| getOptionSet().getStringOptions().containsKey(name);
			if (declared
					&& getBooleanValue(name) == OptionalBoolean.DEFAULT
					&& getStringValue(name).isEmpty()) {
				continue;
			}
			pruned.put(name, value);
		}
		return pruned;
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

	/** ASCII case-insensitive match only: equalsIgnoreCase also folds Unicode case (long-s to s). */
	private static boolean equalsAsciiIgnoreCase(String value, int start, int end, String ascii) {
		if (end - start != ascii.length()) {
			return false;
		}
		for (int i = 0; i < ascii.length(); i++) {
			char c = value.charAt(start + i);
			if (c >= 'A' && c <= 'Z') {
				c = (char) (c + ('a' - 'A'));
			}
			if (c != ascii.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	/** ASCII-whitespace bounds only; control pads stay part of the token. */
	private static int trimStart(String value) {
		int start = 0;
		while (start < value.length() && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}
		return start;
	}

	private static int trimEnd(String value, int start) {
		int end = value.length();
		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}
		return end;
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\u000b'
				|| c == '\f' || c == '\r';
	}
}
