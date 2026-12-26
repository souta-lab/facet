package org.soutalab.facet.shader.shaderpack.option.values;

import com.google.common.collect.ImmutableMap;
import org.soutalab.facet.shader.shaderpack.OptionalBoolean;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public class MutableOptionValues implements OptionValues {
	private final OptionSet options;
	private final Map<String, Boolean> booleanValues;
	private final Map<String, String> stringValues;

	MutableOptionValues(OptionSet options, Map<String, Boolean> booleanValues, Map<String, String> stringValues) {
		Objects.requireNonNull(options, "options");
		Objects.requireNonNull(booleanValues, "booleanValues");
		Objects.requireNonNull(stringValues, "stringValues");
		Map<String, String> values = new HashMap<>();

		booleanValues.forEach((k, v) -> values.put(k, Boolean.toString(v)));
		values.putAll(stringValues);

		this.options = options;
		this.booleanValues = new HashMap<>();
		this.stringValues = new HashMap<>();

		this.addAll(values);
	}

	public MutableOptionValues(OptionSet options, Map<String, String> values) {
		Objects.requireNonNull(options, "options");
		Objects.requireNonNull(values, "values");
		this.options = options;
		this.booleanValues = new HashMap<>();
		this.stringValues = new HashMap<>();

		this.addAll(values);
	}

	public OptionSet getOptions() {
		return options;
	}

	/**
	 * The non-default boolean overrides, as a snapshot: {@link #addAll}
	 * strips values equal to the default so the table sizes are the
	 * changed count, and handing the live table out let a holder insert a
	 * default, an unknown name or a null - the null then NPEs the unboxing
	 * in {@link #getBooleanValue} and {@link #toImmutable}'s copy, and any
	 * inserted entry inflates {@link #getOptionsChanged}. Later
	 * {@code addAll} calls do not move a table already handed out.
	 */
	public Map<String, Boolean> getBooleanValues() {
		return Collections.unmodifiableMap(new LinkedHashMap<>(booleanValues));
	}

	/** The non-default string overrides; same snapshot rule as {@link #getBooleanValues}. */
	public Map<String, String> getStringValues() {
		return Collections.unmodifiableMap(new LinkedHashMap<>(stringValues));
	}

	public void addAll(Map<String, String> values) {
		Objects.requireNonNull(values, "values");
		options.getBooleanOptions().forEach((name, option) -> {
			String value = values.get(name);
			OptionalBoolean booleanValue;

			if (value == null) {
				return;
			}

			// A boolean value typed manually into the config .txt
			// (BLOOM=TRUE) is unchecked before it reaches here, and
			// profile booleans already canonicalise any case, so
			// recognise the spelling stripped any-case instead of
			// reading it as invalid and keeping the default.
			// Scan the ASCII-trimmed bounds in place: the token is only
			// compared against the four spellings, never kept, so cutting
			// it out with substring copied every boolean value on load.
			int start = 0;
			int end = value.length();
			while (start < end && isAsciiWhitespace(value.charAt(start))) {
				start++;
			}
			while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
				end--;
			}
			if (equalsAsciiIgnoreCase(value, start, end, "false")
					|| (end - start == 1 && value.charAt(start) == '0')) {
				booleanValue = OptionalBoolean.FALSE;
			} else if (equalsAsciiIgnoreCase(value, start, end, "true")
					|| (end - start == 1 && value.charAt(start) == '1')) {
				booleanValue = OptionalBoolean.TRUE;
			} else {
				// Invalid value specified, ignore it
				// TODO: Diagnostic message?
				booleanValue = OptionalBoolean.DEFAULT;
			}

			boolean actualValue = booleanValue.orElse(option.getOption().getDefaultValue());

			if (actualValue == option.getOption().getDefaultValue()) {
				// Just set it to default by removing it from the map
				booleanValues.remove(name);
				return;
			}

			booleanValues.put(name, actualValue);
		});

		options.getStringOptions().forEach((name, option) -> {
			String value = values.get(name);

			if (value == null) {
				return;
			}

			// NB: We don't check if the option is in the allowed values here. This matches OptiFine
			//     behavior, the allowed values is only used when the user is changing options in the
			//     GUI. Profiles might specify values for options that aren't in the allowed values
			//     list, and values typed manually into the config .txt are unchecked.

			if (value.equals(option.getOption().getDefaultValue())) {
				stringValues.remove(name);
				return;
			}

			stringValues.put(name, value);
		});
	}

	@Override
	public OptionalBoolean getBooleanValue(String name) {
		if (booleanValues.containsKey(name)) {
			return booleanValues.get(name) ? OptionalBoolean.TRUE : OptionalBoolean.FALSE;
		} else {
			return OptionalBoolean.DEFAULT;
		}
	}

	@Override
	public Optional<String> getStringValue(String name) {
		return Optional.ofNullable(stringValues.get(name));
	}

	@Override
	public int getOptionsChanged() {
		return this.stringValues.size() + this.booleanValues.size();
	}

	@Override
	public MutableOptionValues mutableCopy() {
		return new MutableOptionValues(options, new HashMap<>(booleanValues), new HashMap<>(stringValues));
	}

	@Override
	public ImmutableOptionValues toImmutable() {
		return new ImmutableOptionValues(options, ImmutableMap.copyOf(booleanValues),
				ImmutableMap.copyOf(stringValues));
	}

	@Override
	public OptionSet getOptionSet() {
		return options;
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

	/** ASCII whitespace only; control pads stay part of the token. */
	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\u000b'
				|| c == '\f' || c == '\r';
	}
}
