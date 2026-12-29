package org.soutalab.facet.shader.shaderpack.materialmap;

import org.soutalab.facet.shader.ShaderLogger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class PropertiesTokenizer {
	// splitBaseEntry splits every block entry on ':' and every state/meta
	// segment on ','. Both delimiters are single literal characters, so a
	// plain scan produces the fields without a regex matcher (and its
	// growable field list) once per entry and segment in a pack's
	// block.properties. Every field is kept, trailing and empty ones
	// included, exactly as the Pattern.split(text, -1) ruling did: a
	// trailing ':' or ',' still surfaces as an empty last field and
	// refuses the whole entry instead of widening it.
	private static String[] splitLiteral(String text, char delimiter) {
		int fields = 1;
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) == delimiter) {
				fields++;
			}
		}
		String[] result = new String[fields];
		int field = 0;
		int start = 0;
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) == delimiter) {
				result[field++] = text.substring(start, i);
				start = i + 1;
			}
		}
		result[field] = text.substring(start);
		return result;
	}

	private PropertiesTokenizer() {
	}

	public static List<String> tokenizeValues(String input, char delimiter) {
		if (input.indexOf('"') == -1 && input.indexOf('\\') == -1 && input.indexOf('[') == -1) {
			return tokenizeSimple(input, delimiter);
		}

		return tokenizeFull(input, delimiter);
	}

	private static List<String> tokenizeSimple(String input, char delimiter) {
		List<String> result = new ArrayList<>();
		boolean whitespaceDelimiter = Character.isWhitespace(delimiter);

		// Scan the segments in place instead of compiling a regex split
		// per value: the whitespace branch's tokens are the maximal
		// non-ASCII-whitespace runs (the \s set the split matched, so a
		// Unicode space stays inside its token), and the delimiter
		// branch's are the literal-delimiter segments with ASCII
		// whitespace trimmed from their edges. Empty segments drop in
		// both branches, exactly as the split-and-filter ruling did.
		if (whitespaceDelimiter) {
			int i = 0;
			while (i < input.length()) {
				while (i < input.length() && isAsciiWhitespace(input.charAt(i))) {
					i++;
				}
				int start = i;
				while (i < input.length() && !isAsciiWhitespace(input.charAt(i))) {
					i++;
				}
				if (i > start) {
					result.add(input.substring(start, i));
				}
			}
		} else {
			int segmentStart = 0;
			for (int i = 0; i <= input.length(); i++) {
				if (i == input.length() || input.charAt(i) == delimiter) {
					int start = segmentStart;
					int end = i;
					while (start < end && isAsciiWhitespace(input.charAt(start))) {
						start++;
					}
					while (end > start && isAsciiWhitespace(input.charAt(end - 1))) {
						end--;
					}
					if (end > start) {
						result.add(input.substring(start, end));
					}
					segmentStart = i + 1;
				}
			}
		}

		return result;
	}

	/** The ASCII whitespace set the simple {@code \s+} split already uses. */
	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
	}


	/**
	 * Trim ASCII whitespace only (the {@code \s} set). {@code String.trim}
	 * also removes every control at or below space, so a control-padded
	 * block entry, NBT name/value or delimited token landed as canonical
	 * even though properties whitespace is ASCII; an em-space pad
	 * already stayed in the id/name/token.
	 */
	private static String asciiTrim(String text) {
		int start = 0;
		int end = text.length();
		while (start < end && isAsciiWhitespace(text.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
			end--;
		}
		return text.substring(start, end);
	}

	/**
	 * ASCII-only lower-casing: {@code String.toLowerCase} also folds the
	 * Kelvin sign to {@code k}. State property keys and values in a
	 * pack's block.properties are already lowercase in the common case,
	 * so scan first and hand the input back unchanged when no ASCII
	 * uppercase is present instead of building a StringBuilder and a
	 * fresh String for every key, value and alternate token; the folded
	 * result is character-identical when uppercase is present.
	 * Package-private for the contract test.
	 */
	static String asciiLower(String value) {
		int firstUpper = -1;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				firstUpper = i;
				break;
			}
		}
		if (firstUpper < 0) {
			return value;
		}
		StringBuilder out = new StringBuilder(value.length());
		out.append(value, 0, firstUpper);
		for (int i = firstUpper; i < value.length(); i++) {
			char c = value.charAt(i);
			out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
		}
		return out.toString();
	}

	// Span form of asciiLower for a key, value or alternate token
	// inside a state segment: the retained result is copied out
	// once, folded in that copy when uppercase is present,
	// instead of substringing the span out and then copying it
	// again to fold it. Same ASCII-only ruling as asciiLower.
	private static String asciiLowerSpan(String value, int start, int end) {
		int firstUpper = -1;
		for (int i = start; i < end; i++) {
			char c = value.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				firstUpper = i;
				break;
			}
		}
		if (firstUpper < 0) {
			return value.substring(start, end);
		}
		StringBuilder out = new StringBuilder(end - start);
		out.append(value, start, firstUpper);
		for (int i = firstUpper; i < end; i++) {
			char c = value.charAt(i);
			out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
		}
		return out.toString();
	}

	private static List<String> tokenizeFull(String input, char delimiter) {
		boolean whitespaceDelimiter = Character.isWhitespace(delimiter);
		List<String> result = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		boolean inQuotes = false;
		boolean escaped = false;
		int bracketDepth = 0;

		for (int i = 0; i < input.length(); i++) {
			char c = input.charAt(i);

			if (escaped) {
				if (bracketDepth > 0) {
					current.append('\\');
				}

				current.append(c);
				escaped = false;
			} else if (c == '\\') {
				escaped = true;
			} else if (bracketDepth > 0) {
				current.append(c);

				if (c == '[') {
					bracketDepth++;
				} else if (c == ']') {
					bracketDepth--;
				}
			} else if (c == '[' && !inQuotes) {
				current.append(c);
				bracketDepth = 1;
			} else if (c == '"') {
				inQuotes = !inQuotes;
			} else if (!inQuotes && (whitespaceDelimiter ? isAsciiWhitespace(c) : c == delimiter)) {
				if (current.length() > 0) {
					result.add(current.toString());
					current.setLength(0);
				}
			} else {
				current.append(c);
			}
		}

		if (inQuotes) {
			ShaderLogger.LOGGER.warn("Unclosed quote in properties token: {}", input);
		}

		if (current.length() > 0) {
			result.add(current.toString());
		}

		return result;
	}

	public static ParsedBlockIdentifier parseBlockIdentifier(String entry) {
		StringBuilder blockIdBuilder = new StringBuilder();
		Map<String, NbtValue> nbt = new LinkedHashMap<>();

		boolean escaped = false;
		boolean inDoubleQuotes = false;
		boolean inSingleQuotes = false;
		boolean inBracket = false;

		StringBuilder nbtKey = new StringBuilder();
		StringBuilder nbtValue = new StringBuilder();
		boolean readingValue = false;
		boolean valueLiteral = false;

		for (int i = 0; i < entry.length(); i++) {
			char c = entry.charAt(i);

			if (escaped) {
				appendCurrent(inBracket, readingValue, blockIdBuilder, nbtKey, nbtValue, c);
				escaped = false;
				continue;
			}

			if (c == '\\') {
				escaped = true;
				continue;
			}

			if (inSingleQuotes) {
				if (c == '\'') {
					inSingleQuotes = false;
				} else {
					nbtValue.append(c);
				}

				continue;
			}

			if (inDoubleQuotes) {
				if (c == '"') {
					inDoubleQuotes = false;
				} else {
					appendCurrent(inBracket, readingValue, blockIdBuilder, nbtKey, nbtValue, c);
				}

				continue;
			}

			if (c == '"') {
				inDoubleQuotes = true;
				continue;
			}

			if (!inBracket) {
				if (c == '[') {
					inBracket = true;
					nbtKey.setLength(0);
					nbtValue.setLength(0);
					readingValue = false;
					valueLiteral = false;
				} else {
					blockIdBuilder.append(c);
				}
			} else if (c == ']') {
				flushNbtPair(nbtKey, nbtValue, readingValue, valueLiteral, nbt);
				inBracket = false;
			} else if (c == '=' && !readingValue) {
				readingValue = true;
				valueLiteral = false;
			} else if (c == '\'' && readingValue && nbtValue.length() == 0) {
				inSingleQuotes = true;
				valueLiteral = true;
			} else if (c == ',') {
				flushNbtPair(nbtKey, nbtValue, readingValue, valueLiteral, nbt);
				nbtKey.setLength(0);
				nbtValue.setLength(0);
				readingValue = false;
				valueLiteral = false;
			} else {
				if (readingValue) {
					nbtValue.append(c);
				} else {
					nbtKey.append(c);
				}
			}
		}

		if (inDoubleQuotes) {
			ShaderLogger.LOGGER.warn("Unclosed double quote in block entry: {}", entry);
		}

		if (inSingleQuotes) {
			ShaderLogger.LOGGER.warn("Unclosed single quote in block entry: {}", entry);
		}

		if (escaped) {
			ShaderLogger.LOGGER.warn("Trailing backslash in block entry: {}", entry);
		}

		if (inBracket) {
			ShaderLogger.LOGGER.warn("Unclosed bracket in block entry: {}", entry);
			flushNbtPair(nbtKey, nbtValue, readingValue, valueLiteral, nbt);
		}

		String baseEntry = asciiTrim(blockIdBuilder.toString());
		Map<String, NbtValue> nbtProperties = nbt.isEmpty() ? Collections.emptyMap() : nbt;
		return splitBaseEntry(entry, baseEntry, nbtProperties);
	}

	// The segment after the first colon is metadata only when it is
	// spelled like metadata: plain ASCII digits, or a comma list
	// opening with a digit (comma is not a path character, so a
	// garbled list still refuses in parsePlainMeta). Routing on the
	// first character alone (Character.isDigit) read a digit-leading
	// modded path (mymod:2cool_block, with or without a following
	// meta/state segment) as metadata for minecraft:mymod and
	// refused the whole entry; a Unicode-digit segment likewise
	// refused instead of staying a distinct unmatched name like
	// stone:+1 already does.
	private static boolean isMetaSegment(String segment) {
		if (segment.isEmpty() || segment.charAt(0) < '0' || segment.charAt(0) > '9') {
			return false;
		}
		if (segment.indexOf(',') >= 0) {
			return true;
		}
		for (int i = 1; i < segment.length(); i++) {
			char c = segment.charAt(i);
			if (c < '0' || c > '9') {
				return false;
			}
		}
		return true;
	}

	private static ParsedBlockIdentifier splitBaseEntry(String entry, String baseEntry, Map<String, NbtValue> nbtProperties) {
		Set<Integer> metas = new HashSet<>();
		Map<String, String> stateProperties = new LinkedHashMap<>();

		if (baseEntry.isEmpty()) {
			return new ParsedBlockIdentifier(
				new NamespacedId("minecraft", baseEntry),
				Collections.emptySet(),
				Collections.emptyMap(),
				nbtProperties
			);
		}

		// splitLiteral keeps the trailing empty field: without it
		// stone: / minecraft:stone: split to the genuine entry
		// widened to every meta/state (and stone:1: /
		// minecraft:stone:facing=north: to the narrowed entry),
		// even though neighbouring malformed forms
		// (minecraft:stone::facing=north, stone:facing=) refuse
		// the whole entry so it cannot widen. Refuse the empty
		// trailing field the same way; IdMap drops only it.
		String[] splitStates = splitLiteral(baseEntry, ':');

		if (splitStates[splitStates.length - 1].isEmpty()) {
			throw new IllegalArgumentException("Malformed block entry '" + entry
					+ "'. Trailing ':' with no following segment.");
		}

		if (splitStates.length == 1) {
			return new ParsedBlockIdentifier(
				new NamespacedId("minecraft", baseEntry),
				Collections.emptySet(),
				Collections.emptyMap(),
				nbtProperties
			);
		}

		if (splitStates.length == 2
			&& !isMetaSegment(splitStates[1])
			&& !splitStates[1].contains("=")) {
			return new ParsedBlockIdentifier(
				new NamespacedId(splitStates[0], splitStates[1]),
				Collections.emptySet(),
				Collections.emptyMap(),
				nbtProperties
			);
		}

		NamespacedId id;
		int statesStart;

		if (splitStates.length == 2) {
			id = new NamespacedId("minecraft", splitStates[0]);
			statesStart = 1;
		} else if (isMetaSegment(splitStates[1]) || splitStates[1].contains("=")) {
			id = new NamespacedId("minecraft", splitStates[0]);
			statesStart = 1;
		} else {
			id = new NamespacedId(splitStates[0], splitStates[1]);
			statesStart = 2;
		}

		for (int index = statesStart; index < splitStates.length; index++) {
			String segment = splitStates[index];

			if (segment.contains("=")) {
				String lastKey = null;
				// Scan the comma fields in place instead of splitLiteral:
				// that built a field array plus a substring per property
				// for every state segment of every block entry, and the
				// key/value substrings were then copied again by
				// asciiLower whenever they folded. Fields keep
				// splitLiteral's ruling (trailing and empty fields
				// included, so facing=north, still refuses below); a
				// property substring is taken only for a refusal
				// message. The retained key, value and alternate are
				// copied out once by asciiLowerSpan.
				int propertyStart = 0;
				while (true) {
					int comma = segment.indexOf(',', propertyStart);
					int propertyEnd = comma < 0 ? segment.length() : comma;
					int separator = segment.indexOf('=', propertyStart);
					if (separator >= propertyEnd) {
						separator = -1;
					}
					if (separator < 0 && lastKey != null && propertyEnd > propertyStart) {
						// Iris alternate values: facing=north,south selects
						// either value for the same property, so a bare
						// comma token continues the previous value list
						// instead of refusing the whole entry. Fold its
						// case like the first value below (and like the
						// tag form, which lowercases the whole list):
						// facing=north,SOUTH stored the alternate verbatim,
						// so it missed the flattening table's lowercase
						// south entry and that alternate never matched.
						stateProperties.merge(lastKey,
							asciiLowerSpan(segment, propertyStart, propertyEnd),
							(values, alternate) -> values + "," + alternate);
					} else if (separator <= propertyStart || separator >= propertyEnd - 1) {
						// Skipping it would map every state of the block, not the one the
						// author meant to narrow to, so the whole entry is refused.
						throw new IllegalArgumentException("Malformed state property '"
							+ segment.substring(propertyStart, propertyEnd)
							+ "' in block entry '" + entry + "'. Expected key=value.");
					} else {
						// Registry state names and values are lowercase, like the
						// id beside them; storing the pack spelling verbatim
						// (Persistent=False) misses the flattening table and
						// widens the entry to every state. lastKey follows the
						// stored (lowercased) key so a bare alternate-value token
						// continues this entry, not a differently-cased twin.
						// ASCII case only: String.toLowerCase also folds the
						// Kelvin sign to k, so a kelvin-spelled value
						// (type=dar\u212aoak) stored as dark_oak and narrowed
						// to that state instead of staying a distinct
						// unmatched value like any other mistyped one.
						lastKey = asciiLowerSpan(segment, propertyStart, separator);
						if (stateProperties.containsKey(lastKey)) {
							// A repeated property (facing=north,facing=south, in
							// any case, or again in a later segment) silently
							// overwrote the first narrowing with the second.
							// Alternate values already have a spelling
							// (facing=north,south), so a repeat is malformed
							// and refuses the whole entry like the neighbouring
							// malformed state properties; IdMap drops only it.
							throw new IllegalArgumentException("Malformed state property '"
								+ segment.substring(propertyStart, propertyEnd)
									+ "' in block entry '" + entry + "'. Property '" + lastKey
									+ "' is repeated; list alternate values with commas.");
						}
						stateProperties.put(lastKey,
								asciiLowerSpan(segment, separator + 1, propertyEnd));
					}
					if (comma < 0) {
						break;
					}
					propertyStart = comma + 1;
				}
			} else {
				// Same in-place comma scan for metadata ids: no field
				// array or per-id substring on the valid path, empty
				// and trailing fields still refuse, and the id text is
				// copied out only for the refusal message.
				int metaStart = 0;
				while (true) {
					int comma = segment.indexOf(',', metaStart);
					int metaEnd = comma < 0 ? segment.length() : comma;
					try {
						metas.add(parsePlainMeta(segment, metaStart, metaEnd));
					} catch (NumberFormatException e) {
						// Skipping it would leave metas empty, which downstream means
						// "any metadata" - the opposite of the narrowing the author
						// wrote - so the whole entry is refused, like a malformed
						// state property above. IdMap drops only this entry.
						throw new IllegalArgumentException("Malformed metadata '"
							+ segment.substring(metaStart, metaEnd)
								+ "' in block entry '" + entry
								+ "'. Metadata ids must be a comma separated list of integers.", e);
					}
					if (comma < 0) {
						break;
					}
					metaStart = comma + 1;
				}
			}
		}

		return new ParsedBlockIdentifier(
			id,
			metas.isEmpty() ? Collections.emptySet() : metas,
			stateProperties.isEmpty() ? Collections.emptyMap() : stateProperties,
			nbtProperties
		);
	}

	// One metadata id: plain ASCII digits, with a leading '-' only
	// before a non-zero value. Integer.parseInt alone also accepts a
	// leading '+' (stone:+1), signed zero (stone:-0) and non-ASCII
	// digits (Arabic-Indic, fullwidth), landing each as the plain
	// metadata id instead of refusing as malformed metadata like garbage does.
	// Span form: the id is read off the segment in place instead of
	// a substring copy per metadata id; the text is copied out only
	// into a refusal. Overflow refuses exactly as Integer.parseInt
	// ruled on the copy (leading zeros do not count towards it).
	private static int parsePlainMeta(String text, int from, int to) {
		int start = from < to && text.charAt(from) == '-' ? from + 1 : from;
		if (start == to) {
			throw new NumberFormatException(text.substring(from, to));
		}
		boolean nonZero = false;
		for (int i = start; i < to; i++) {
			char c = text.charAt(i);
			if (c < '0' || c > '9') {
				throw new NumberFormatException(text.substring(from, to));
			}
			nonZero |= c != '0';
		}
		if (start > from && !nonZero) {
			throw new NumberFormatException(text.substring(from, to));
		}
		int digits = start;
		while (digits < to && text.charAt(digits) == '0') {
			digits++;
		}
		if (to - digits > 10) {
			throw new NumberFormatException(text.substring(from, to));
		}
		long value = 0;
		for (int i = digits; i < to; i++) {
			value = value * 10 + (text.charAt(i) - '0');
		}
		long signed = start > from ? -value : value;
		if (signed < Integer.MIN_VALUE || signed > Integer.MAX_VALUE) {
			throw new NumberFormatException(text.substring(from, to));
		}
		return (int) signed;
	}

	private static void appendCurrent(boolean inBracket, boolean readingValue, StringBuilder blockIdBuilder,
	                                  StringBuilder nbtKey, StringBuilder nbtValue, char c) {
		if (!inBracket) {
			blockIdBuilder.append(c);
		} else if (readingValue) {
			nbtValue.append(c);
		} else {
			nbtKey.append(c);
		}
	}

	private static void flushNbtPair(StringBuilder key, StringBuilder value, boolean readingValue,
	                                 boolean valueLiteral, Map<String, NbtValue> nbt) {
		String name = asciiTrim(key.toString());
		if (name.isEmpty()) {
			// Dropping it would leave the bracket with no predicate, so
			// stick[=16] / stick[] would register as the plain mapping
			// for every stick; refuse the whole entry like the
			// neighbouring malformed narrowings. IdMap drops only it.
			throw new IllegalArgumentException("Malformed NBT predicate with no key. "
					+ "Expected nbt.<path>[=value] inside the bracket.");
		}

		if (!readingValue) {
			nbt.put(name, null);
			return;
		}

		nbt.put(name, new NbtValue(asciiTrim(value.toString()), valueLiteral));
	}

	public static String stripQuotes(String value) {
		if (value.length() >= 2 && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"') {
			return value.substring(1, value.length() - 1);
		}

		return value;
	}

	public record NbtValue(String value, boolean literal) {
		public NbtValue {
			// A bare nbt.<path> predicate stores a null map value
			// (existence check, handled as such by the matcher); a
			// present NbtValue is the comparison form, so a null
			// value here froze into the entry only to die unnamed
			// in stripQuotes at match time. Refuse it where it is
			// built; an empty value stays legal, as the tokenizer
			// itself produces it for nbt.<path>=.
			Objects.requireNonNull(value,
					"An NBT predicate value needs a value");
		}
	}

	public record ParsedBlockIdentifier(
		NamespacedId id,
		Set<Integer> metas,
		Map<String, String> stateProperties,
		Map<String, NbtValue> nbtProperties
	) {
		public ParsedBlockIdentifier {
			// The id is what BlockEntry installs and every table
			// lookup keys on, but a null id froze in unchecked, and
			// the tables below died unnamed in their freeze copies.
			// A null meta, a null/empty state key or value, and a
			// null/empty NBT key likewise froze in as predicates no
			// block can match (the tokenizer itself refuses the
			// empty-key bracket form). Refuse them where the tables
			// freeze, as BlockEntry and TagEntry already do; a null
			// NBT value stays allowed, as the bare nbt.<path>
			// predicate stores it deliberately.
			Objects.requireNonNull(id,
					"A parsed block identifier needs an identifier");
			Objects.requireNonNull(metas,
					"A parsed block identifier needs a meta table");
			for (Integer meta : metas) {
				if (meta == null) {
					throw new IllegalArgumentException(
							"A parsed block identifier meta needs a value, got 'null' for '"
									+ id + "'");
				}
			}
			Objects.requireNonNull(stateProperties,
					"A parsed block identifier needs a state property table");
			for (Map.Entry<String, String> property : stateProperties.entrySet()) {
				if (property.getKey() == null || property.getKey().isEmpty()
						|| property.getValue() == null || property.getValue().isEmpty()) {
					throw new IllegalArgumentException(
							"A parsed block identifier state property needs a non-empty key and value, got '"
									+ property.getKey() + "=" + property.getValue()
									+ "' for '" + id + "'");
				}
			}
			Objects.requireNonNull(nbtProperties,
					"A parsed block identifier needs an NBT property table");
			for (String nbtKey : nbtProperties.keySet()) {
				if (nbtKey == null || nbtKey.isEmpty()) {
					throw new IllegalArgumentException(
							"A parsed block identifier NBT property needs a non-empty key, got '"
									+ nbtKey + "' for '" + id + "'");
				}
			}
			// Freeze the tables at construction: splitBaseEntry hands
			// over its live HashSet/LinkedHashMaps (and the NBT map
			// parseBlockIdentifier filled), so a caller mutating a
			// table it was handed - or the producer tables after the
			// fact - moved the parsed entry BlockEntry installed from
			// it. LinkedHash copies keep the producer's iteration
			// order (state/NBT declaration order; Set/Map.copyOf
			// would scramble it per run), and the NBT copy must
			// tolerate the null value a bare nbt.<path> predicate
			// stores, which Map.copyOf refuses.
			metas = Collections.unmodifiableSet(new LinkedHashSet<>(metas));
			stateProperties = Collections.unmodifiableMap(new LinkedHashMap<>(stateProperties));
			nbtProperties = Collections.unmodifiableMap(new LinkedHashMap<>(nbtProperties));
		}
	}
}
