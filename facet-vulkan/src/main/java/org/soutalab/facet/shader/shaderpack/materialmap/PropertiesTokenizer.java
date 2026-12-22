package org.soutalab.facet.shader.shaderpack.materialmap;

import org.soutalab.facet.shader.ShaderLogger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PropertiesTokenizer {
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

		if (whitespaceDelimiter) {
			for (String part : input.split("\\s+")) {
				if (!part.isEmpty()) {
					result.add(part);
				}
			}
		} else {
			for (String part : input.split(java.util.regex.Pattern.quote(String.valueOf(delimiter)))) {
				String trimmed = part.trim();
				if (!trimmed.isEmpty()) {
					result.add(trimmed);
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
	 * block entry or NBT name/value landed as canonical even though
	 * properties whitespace is ASCII; an em-space pad already stayed in
	 * the id/name.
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

	private static boolean startsWithNumeric(String segment) {
		return !segment.isEmpty() && Character.isDigit(segment.charAt(0));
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

		// Limit -1 keeps the trailing empty field: without it
		// stone: / minecraft:stone: split to the genuine entry
		// widened to every meta/state (and stone:1: /
		// minecraft:stone:facing=north: to the narrowed entry),
		// even though neighbouring malformed forms
		// (minecraft:stone::facing=north, stone:facing=) refuse
		// the whole entry so it cannot widen. Refuse the empty
		// trailing field the same way; IdMap drops only it.
		String[] splitStates = baseEntry.split(":", -1);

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
			&& !startsWithNumeric(splitStates[1])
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
		} else if (startsWithNumeric(splitStates[1]) || splitStates[1].contains("=")) {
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
				for (String property : segment.split(",", -1)) {
					int separator = property.indexOf('=');
					if (separator < 0 && lastKey != null && !property.isEmpty()) {
						// Iris alternate values: facing=north,south selects
						// either value for the same property, so a bare
						// comma token continues the previous value list
						// instead of refusing the whole entry.
						stateProperties.merge(lastKey, property,
								(values, alternate) -> values + "," + alternate);
						continue;
					}
					if (separator <= 0 || separator >= property.length() - 1) {
						// Skipping it would map every state of the block, not the one the
						// author meant to narrow to, so the whole entry is refused.
						throw new IllegalArgumentException("Malformed state property '" + property
							+ "' in block entry '" + entry + "'. Expected key=value.");
					}
					// Registry state names and values are lowercase, like the
					// id beside them; storing the pack spelling verbatim
					// (Persistent=False) misses the flattening table and
					// widens the entry to every state. lastKey follows the
					// stored (lowercased) key so a bare alternate-value token
					// continues this entry, not a differently-cased twin.
					lastKey = property.substring(0, separator).toLowerCase(java.util.Locale.ROOT);
					stateProperties.put(lastKey,
							property.substring(separator + 1).toLowerCase(java.util.Locale.ROOT));
				}
			} else {
				for (String metaPart : segment.split(",", -1)) {
					try {
						metas.add(Integer.parseInt(metaPart));
					} catch (NumberFormatException e) {
						// Skipping it would leave metas empty, which downstream means
						// "any metadata" - the opposite of the narrowing the author
						// wrote - so the whole entry is refused, like a malformed
						// state property above. IdMap drops only this entry.
						throw new IllegalArgumentException("Malformed metadata '" + metaPart
								+ "' in block entry '" + entry
								+ "'. Metadata ids must be a comma separated list of integers.", e);
					}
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
	}

	public record ParsedBlockIdentifier(
		NamespacedId id,
		Set<Integer> metas,
		Map<String, String> stateProperties,
		Map<String, NbtValue> nbtProperties
	) {
	}
}
