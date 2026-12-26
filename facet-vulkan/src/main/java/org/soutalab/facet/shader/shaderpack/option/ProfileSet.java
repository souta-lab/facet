package org.soutalab.facet.shader.shaderpack.option;

import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;

public class ProfileSet {
	// Profile includes are resolved with an explicit stack (see parse), so a
	// deep-but-valid chain is bounded by the number of distinct profiles in
	// the tree and the cycle check, not by the JVM call stack or an arbitrary
	// depth cap that refused valid chains.
	private final LinkedHashMap<String, Profile> orderedProfiles; // The order that profiles should cycle through
	private final List<Profile> sortedProfiles; // The order that profiles should be scanned through
	// Declaration-order snapshot and name index for scan(): the table
	// above is frozen at construction, so rebuilding the ordered list
	// (and linearly searching it for the matched profile) on every
	// scan copied the whole profile table per call for a result that
	// cannot change. Both are built once here instead.
	private final List<Profile> orderedProfileList;
	private final Map<String, Integer> orderedIndexByName;

	public ProfileSet(LinkedHashMap<String, Profile> orderedProfiles) {
		// Freeze the declaration-order table at construction: sortedProfiles
		// below is a snapshot, so retaining the caller's map live let a later
		// producer mutation desync the two - a removed profile still matched
		// in scan() but had no place in the cycle order it reads next/previous
		// from, an added one cycled and constrained options without ever
		// matching, and size() disagreed with forEach().
		// Check the entries before freezing them in: a null or empty name
		// is a phantom profile nothing can select by name (the properties
		// parser already refuses an empty profile name), and a null
		// profile froze in unchecked when it was the only entry - the
		// precedence sort never compares a single element - then died
		// unnamed in scan()/constrainedOptionNames(). A null table died
		// unnamed in the freeze copy. A key that disagrees with the
		// profile's own name froze in too: forEach() handed out the key
		// while scan() returned the profile under its own name, so the
		// cycle order and the matched profile named different profiles
		// (fromTree always stores a profile under its own name).
		Objects.requireNonNull(orderedProfiles, "A profile set needs its ordered profile table");
		for (Map.Entry<String, Profile> entry : orderedProfiles.entrySet()) {
			if (entry.getKey() == null || entry.getKey().isEmpty()) {
				throw new IllegalArgumentException(
						"A profile set entry needs a profile name, got: " + entry.getKey());
			}
			if (entry.getValue() == null) {
				throw new IllegalArgumentException(
						"A profile set entry needs a profile for name: " + entry.getKey());
			}
			if (!entry.getKey().equals(entry.getValue().name)) {
				throw new IllegalArgumentException(
						"A profile set entry name must match the profile name, got '"
								+ entry.getKey() + "' for profile '" + entry.getValue().name + "'");
			}
		}
		orderedProfiles = new LinkedHashMap<>(orderedProfiles);
		List<Profile> sorted = new ArrayList<>(orderedProfiles.values());

		Comparator<Profile> lowToHigh = Comparator.comparing(p -> p.precedence);
		Comparator<Profile> highToLow = lowToHigh.reversed();

		// Compare profiles with many constraints (high precedence) first before comparing ones with
		// few constraints, needed for accurate matching when one profile contains an additional constraint
		// to another profile but is otherwise the same;
		sorted.sort(highToLow);

		if (ShaderLogger.ENABLE_DEBUG) {
			sorted.forEach(p -> System.out.println(p.name + ":" + p.precedence));
		}

		this.sortedProfiles = sorted;
		this.orderedProfiles = orderedProfiles;
		this.orderedProfileList = new ArrayList<>(orderedProfiles.values());
		Map<String, Integer> indexByName = new LinkedHashMap<>();
		for (int i = 0; i < this.orderedProfileList.size(); i++) {
			indexByName.put(this.orderedProfileList.get(i).name, i);
		}
		this.orderedIndexByName = indexByName;
	}

	public void forEach(BiConsumer<String, Profile> action) {
		orderedProfiles.forEach(action);
	}

	public ProfileResult scan(OptionSet options, OptionValues values) {
		if (sortedProfiles.size() <= 0) {
			return new ProfileResult(null, null, null);
		}

		// Matching scans by precedence (most constrained first), but
		// cycling follows declaration order - the order the pack wrote
		// the profiles in, which orderedProfileList records. Reading
		// next/previous off the precedence sort jumped around that
		// order whenever constraint counts were not monotonic.
		for (Profile current : sortedProfiles) {
			if (current.matches(options, values)) {
				int i = orderedIndexByName.get(current.name);
				Profile next = orderedProfileList.get(
						Math.floorMod(i + 1, orderedProfileList.size()));
				Profile prev = orderedProfileList.get(
						Math.floorMod(i - 1, orderedProfileList.size()));

				return new ProfileResult(current, next, prev);
			}
		}

		// Default return if no profiles matched
		Profile next = orderedProfileList.get(0);
		Profile prev = orderedProfileList.get(orderedProfileList.size() - 1);

		return new ProfileResult(null, next, prev);
	}

	public static ProfileSet fromTree(Map<String, List<String>> tree, OptionSet optionSet) {
		LinkedHashMap<String, Profile> profiles = new LinkedHashMap<>();
		// Completed profiles are immutable and Builder.addAll copies out of
		// them, so one parse per name serves every include route. Without
		// this a diamond include graph re-parses exponentially (each level
		// includes the previous twice).
		Map<String, Profile> parsed = new LinkedHashMap<>();

		for (String name : tree.keySet()) {
			// One missing or cyclic include used to abort the whole pack, even when the
			// profile was never selected. Skip only the profile that cannot be built; a
			// profile that includes it fails the same way and is skipped too.
			try {
				profiles.put(name, parse(name, tree, optionSet, parsed));
			} catch (IllegalArgumentException e) {
				ShaderLogger.LOGGER.warn("Skipping profile \"" + name + "\": " + e.getMessage());
			}
		}

		return new ProfileSet(profiles);
	}

	private static Profile parse(String name, Map<String, List<String>> tree, OptionSet optionSet, Map<String, Profile> parsed) throws IllegalArgumentException {
		Profile cached = parsed.get(name);
		if (cached != null) {
			return cached;
		}
		// Explicit-stack version of the recursive parse: each frame pauses at
		// a profile.* include while the dependency frame runs, so option
		// ordering (an include overwrites earlier entries, later entries
		// overwrite the include) and the cycle check are unchanged, but chain
		// depth no longer consumes call stack. `parents` is the include path
		// below the root, exactly as the recursive form maintained it: a
		// dependency reached through two branches is not a cycle.
		List<String> parents = new ArrayList<>();
		List<Frame> stack = new ArrayList<>();
		stack.add(new Frame(name, tree));
		Profile completed = null;
		while (!stack.isEmpty()) {
			Frame frame = stack.get(stack.size() - 1);
			if (completed != null) {
				frame.builder.addAll(completed);
				completed = null;
			}
			if (frame.index >= frame.options.size()) {
				stack.remove(stack.size() - 1);
				if (!stack.isEmpty()) {
					parents.remove(parents.size() - 1);
				}
				completed = frame.builder.build(optionSet);
				parsed.put(frame.name, completed);
				continue;
			}
			String option = frame.options.get(frame.index++);
			// An empty-name token names nothing: "!" / "=high" / ":high"
			// stored a phantom "" entry that matches() ignores but that
			// inflates the profile's precedence (optionValues.size()),
			// "!program." disabled a phantom "" program, and "profile."
			// threw and skipped the whole profile. Warn and drop the
			// one token, like an unknown bare option below; named
			// entries, including undeclared name=value options, are
			// unchanged.
			// The include/disable tokens are fixed known words, recognised
			// in any ASCII case like the PROFILE.<name>= keys and boolean values
			// (ASCII-only: equalsIgnoreCase/regionMatches also fold Unicode,
			// so a dotless-i prof\u0131le.High included instead of dropping)
			// around them: PROFILE.High dropped the include with an
			// invalid-option warning, and !PROGRAM.composite stored a
			// phantom PROGRAM.composite=false option entry (counting
			// toward precedence) instead of disabling the program. Only
			// the token folds; the profile/program name keeps its case,
			// and the empty-name guard above folds with it so PROFILE. /
			// !PROGRAM. warn-and-drop like their canonical spellings.
			if (option.equals("!") || equalsAsciiIgnoreCase(option, "!program.") || equalsAsciiIgnoreCase(option, "profile.")) {
				ShaderLogger.LOGGER.warn("Invalid pack option: " + option);
			} else if (startsWithAsciiIgnoreCase(option, "!program.")) {
				String program = option.substring("!program.".length());
				// A dotted or slash-edged program name (!program.foo.bar,
				// !program./composite, !program.composite/,
				// !program.world0//composite) names no program: stored
				// as-is it lands as a phantom disabled program no lookup
				// can match, the shape program.<name>.enabled already
				// refuses. Warn and drop the one token; plain and
				// dimension-qualified (world0/composite) names are
				// unchanged.
				if (program.indexOf('.') >= 0 || program.startsWith("/")
						|| program.endsWith("/") || program.contains("//")) {
					ShaderLogger.LOGGER.warn("Invalid pack option: " + option);
				} else {
					frame.builder.disableProgram(program);
				}
			} else if (startsWithAsciiIgnoreCase(option, "profile.")) {
				String dependency = option.substring("profile.".length());
				// A dotted or slash-bearing include name
				// (profile.foo.bar, profile.foo/bar) names no profile:
				// profile.<name> keys refuse dotted/slash names, so the
				// lookup below always missed and threw, skipping the
				// whole profile for one malformed token. Warn and drop
				// the one token, like the empty profile. include; a
				// missing named profile still skips as before.
				if (dependency.indexOf('.') >= 0 || dependency.indexOf('/') >= 0) {
					ShaderLogger.LOGGER.warn("Invalid pack option: " + option);
					continue;
				}
				if (parents.contains(dependency)) {
					throw new IllegalArgumentException("Error parsing profile \"" + frame.name
							+ "\", recursively included by: " + String.join(", ", parents));
				}
				Profile dependencyCached = parsed.get(dependency);
				if (dependencyCached != null) {
					frame.builder.addAll(dependencyCached);
					continue;
				}
				parents.add(dependency);
				stack.add(new Frame(dependency, tree));
			} else if (option.startsWith("!")) {
				// The ! form negates a boolean option. Applied to a
				// declared string option (!QUALITY) it stored
				// QUALITY=false: precedence counted it, matches()
				// compared the string value against "false", and
				// applying the profile wrote false into the pending
				// values. Warn and drop it, like a bare string-option
				// token; boolean and undeclared names are unchanged.
				if (optionSet.getStringOptions().containsKey(option.substring(1))) {
					ShaderLogger.LOGGER.warn("Invalid pack option: " + option);
				} else {
					frame.builder.option(option.substring(1), "false");
				}
			} else if (option.contains("=")) {
				int splitPoint = option.indexOf("=");
				addValue(frame.builder, optionSet, option.substring(0, splitPoint), option.substring(splitPoint + 1));
			} else if (option.contains(":")) {
				int splitPoint = option.indexOf(":");
				addValue(frame.builder, optionSet, option.substring(0, splitPoint), option.substring(splitPoint + 1));
			} else if (optionSet.isBooleanOption(option)) {
				frame.builder.option(option, "true");
			} else {
				ShaderLogger.LOGGER.warn("Invalid pack option: " + option);
			}
		}
		return completed;
	}

	private static final class Frame {
		final String name;
		final Profile.Builder builder;
		final List<String> options;
		int index;

		Frame(String name, Map<String, List<String>> tree) {
			List<String> options = tree.get(name);
			if (options == null) {
				throw new IllegalArgumentException("Profile \"" + name + "\" does not exist!");
			}
			this.name = name;
			this.builder = new Profile.Builder(name);
			this.options = options;
		}
	}

	/**
	 * Records an {@code name=value} / {@code name:value} profile entry. The bare and {@code !}
	 * forms store the canonical "true"/"false", but a boolean option written with an explicit
	 * value kept its raw token, so {@code SHADOWS=1} never matched (the matcher compares
	 * "true") and never applied (the value reads as invalid, so the default). A boolean option
	 * accepts the spellings the {@code shaders.properties} boolean directives do (true/1,
	 * false/0) and any other value is dropped with a warning instead of being stored.
	 * A string option value is likewise canonicalised when it is numeric and exactly
	 * one allowed spelling has the same numeric value: {@code QUALITY=1} against an
	 * allowed {@code 1.0} never matched (the matcher compares spelling-exact), so the
	 * selector showed Custom forever. The stored value becomes the pack's own allowed
	 * spelling, so applying the profile and matching it agree; exact spellings, values
	 * outside the allowed list, and ambiguous lists holding both spellings are stored
	 * as written.
	 */
	private static void addValue(Profile.Builder builder, OptionSet optionSet, String name, String value) {
		if (name.isEmpty()) {
			ShaderLogger.LOGGER.warn("Invalid pack option: " + name + "=" + value);
			return;
		}
		if (optionSet.isBooleanOption(name)) {
			// The true/false spelling is stripped and recognised in any
			// ASCII case, like the shaders.properties boolean grammar: TRUE is
			// the same boolean, not an invalid value to warn about and drop.
			// ASCII whitespace only: String.strip also removes Unicode
			// whitespace and the FS-GS-RS-US controls, so a profile value
			// padded with those landed as the canonical boolean even
			// though properties whitespace is ASCII.
			String token = stripAsciiWhitespace(value);
			if (equalsAsciiIgnoreCase(token, "true") || token.equals("1")) {
				value = "true";
			} else if (equalsAsciiIgnoreCase(token, "false") || token.equals("0")) {
				value = "false";
			} else {
				ShaderLogger.LOGGER.warn("Invalid value for boolean pack option " + name + " in a profile: got " + value
						+ ", but expected true, false, 1 or 0; ignoring it");
				return;
			}
		} else if (optionSet.getStringOptions().containsKey(name)) {
			value = canonicalNumericSpelling(optionSet.getStringOptions().get(name).getOption(), value);
		}
		builder.option(name, value);
	}

	private static String canonicalNumericSpelling(StringOption option, String value) {
		if (option.getAllowedValues().contains(value)) {
			return value;
		}
		BigDecimal numeric;
		try {
			numeric = new BigDecimal(value);
		} catch (NumberFormatException notNumeric) {
			return value;
		}
		String match = null;
		for (String allowed : option.getAllowedValues()) {
			BigDecimal allowedNumeric;
			try {
				allowedNumeric = new BigDecimal(allowed);
			} catch (NumberFormatException notNumeric) {
				continue;
			}
			// BigDecimal reads -0 as 0; the sign of a zero define is the
			// pack's to spell, so only same-signed spellings canonicalise.
			if (numeric.compareTo(allowedNumeric) == 0
					&& value.startsWith("-") == allowed.startsWith("-")) {
				if (match != null && !match.equals(allowed)) {
					return value;
				}
				match = allowed;
			}
		}
		return match != null ? match : value;
	}

	// Fixed ASCII words recognised in any ASCII case. equalsIgnoreCase and
	// regionMatches(ignoreCase) also fold Unicode case (long-s, dotless i),
	// which would let a mistyped token include, disable or apply instead of
	// warning and dropping like any other invalid token.
	private static boolean equalsAsciiIgnoreCase(String token, String ascii) {
		return token.length() == ascii.length() && startsWithAsciiIgnoreCase(token, ascii);
	}

	private static boolean startsWithAsciiIgnoreCase(String token, String asciiPrefix) {
		if (token.length() < asciiPrefix.length()) {
			return false;
		}
		for (int i = 0; i < asciiPrefix.length(); i++) {
			char c = token.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				c = (char) (c + ('a' - 'A'));
			}
			if (c != asciiPrefix.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	private static String stripAsciiWhitespace(String value) {
		int start = 0;
		int end = value.length();
		while (start < end && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}
		return value.substring(start, end);
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000b' || c == '\f';
	}

	/**
	 * Every option name any profile in this set constrains. Applying a profile
	 * from this set resets exactly these options, so the other profile
	 * selector's values and manual edits outside this set survive.
	 */
	public Set<String> constrainedOptionNames() {
		Set<String> names = new HashSet<>();
		for (Profile profile : orderedProfiles.values()) {
			names.addAll(profile.optionValues.keySet());
		}
		return names;
	}

	public int size() {
		return sortedProfiles.size();
	}

	public static class ProfileResult {
		public final Optional<Profile> current;
		public final Profile next;
		public final Profile previous;

		private ProfileResult(@Nullable Profile current, Profile next, Profile previous) {
			this.current = Optional.ofNullable(current);
			this.next = next;
			this.previous = previous;
		}
	}
}
