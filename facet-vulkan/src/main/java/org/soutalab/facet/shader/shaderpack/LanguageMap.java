package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableMap;
import org.soutalab.facet.shader.ShaderLogger;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

public class LanguageMap {
	private final Map<String, Map<String, String>> translationMaps;

	public LanguageMap(Path root) throws IOException {
		this.translationMaps = new HashMap<>();

		Path parent = root.getParent() == null ? Path.of(".") : root.getParent();
		if (!Files.exists(root) && root.getFileName() != null
				&& "lang".equals(root.getFileName().toString())
				&& Files.isDirectory(parent)) {
			// Windows-authored packs ship shaders/LANG or shaders/Lang; inside
			// a zip or on a case-sensitive file system the exact lowercase
			// folder misses and every translation is silently dead. The
			// canonical lowercase folder wins when both ship, and only absence
			// falls through - a regular file named lang keeps the
			// warn-and-ignore below. Name order keeps the pick deterministic
			// when several case spellings ship (exact LANG sorts first).
			// Plain loop over the listing instead of a stream pipeline: the
			// sorted().findFirst() pick is the smallest folder name among the
			// case spellings, which tracking the minimum answers directly.
			Path picked = null;
			try (DirectoryStream<Path> siblings = Files.newDirectoryStream(parent)) {
				for (Path path : siblings) {
					String name = path.getFileName().toString();
					if (Files.isDirectory(path) && "lang".equalsIgnoreCase(name)
							&& (picked == null
									|| name.compareTo(picked.getFileName().toString()) < 0)) {
						picked = path;
					}
				}
			}
			if (picked != null) {
				root = picked;
			}
		}

		if (!Files.isDirectory(root)) {
			// A regular file where the lang folder should be: Files.list would throw
			// NotDirectoryException out of the pack load. The pack just has no translations.
			if (Files.exists(root)) {
				ShaderLogger.LOGGER.warn("Ignoring shader pack language folder '{}': it is a file, not a folder", root);
			}
			return;
		}

		// We are using a max depth of one to ensure we only get the surface level *files* without going deeper
		// we also want to avoid any directories while filtering
		// Basically, we want the immediate files nested in the path for the langFolder
		// There is also Files.list which can be used for similar behavior
		{
			// Sorted so that when both en-us.lang and en_us.lang ship, they merge
			// per key below and the canonical underscore spelling wins shared
			// keys deterministically ('-' sorts before '_', so it loads last).
			// The exact-name tie-break does the same for case spellings of one
			// file (en_us.lang vs en_US.LANG tie on the lowercased key, and
			// uppercase sorts before lowercase), so the canonical lowercase
			// filename loads last and wins conflicts instead of Files.list
			// order deciding; keys unique to any spelling survive the merge.
			// Precompute each file's sort keys once: a comparator key
			// extractor runs on every comparison, so the lower-cased
			// filename (and the filename itself) was rebuilt and
			// re-allocated for both sides of every compare instead of
			// once per file. The keys and tie-break are exactly the
			// ones the comparator used, so the load order is unchanged.
			record LangFile(Path path, String name, String lowerName) {
			}
			// Plain loop over the listing instead of a stream pipeline, then
			// the same sort on the same precomputed keys: the load order (and
			// so which spelling wins a shared key) is unchanged. The listing
			// is closed once collected; files are read by path below.
			List<LangFile> langFiles = new ArrayList<>();
			try (DirectoryStream<Path> listing = Files.newDirectoryStream(root)) {
				for (Path path : listing) {
					if (!Files.isDirectory(path)) {
						String name = path.getFileName().toString();
						langFiles.add(new LangFile(path, name, name.toLowerCase(Locale.ROOT)));
					}
				}
			}
			langFiles.sort(Comparator.comparing(LangFile::lowerName)
					.thenComparing(LangFile::name));
			for (LangFile langFile : langFiles) {
				Path path = langFile.path();
				// Also note that OptiFine uses a property scheme for loading language entries to keep parity with other
				// OptiFine features
				final String currentFileName = asciiLowerCase(path.getFileName().toString());

				if (!currentFileName.endsWith(".lang")) {
					// This file lacks a .lang file extension and should be ignored.
					continue;
				}

				// Normalise the file side too: en-us.lang must be reachable as en_us,
				// the spelling translate() normalises every request to.
				final String currentLangCode = normaliseLanguage(currentFileName.substring(0, currentFileName.lastIndexOf(".")));
				final Properties properties = new Properties();

				// Use InputStreamReader to avoid the default charset of ISO-8859-1.
				// This is needed since shader language files are specified to be in UTF-8.
				try (PushbackReader reader = new PushbackReader(
						new InputStreamReader(Files.newInputStream(path), StandardCharsets.UTF_8))) {
					// A UTF-8 signature (Windows editors write one) decodes to
					// U+FEFF glued to the first key, so that translation was dead
					// and a BOM before a leading comment stopped it being one.
					// Strip one leading BOM like the sibling properties readers
					// (ShaderPack.readProperties, IdMap) do.
					int first = reader.read();
					if (first != -1 && first != '\uFEFF') {
						reader.unread(first);
					}
					properties.load(reader);
				} catch (IOException e) {
					ShaderLogger.LOGGER.error("Failed to parse shader pack language file " + path, e);
				} catch (IllegalArgumentException e) {
					// Properties.load throws IllegalArgumentException, not IOException, for a
					// malformed \\uXXXX escape (a literal \\u in a label, a Windows-style path).
					// Every other properties file in the pack guards it and keeps the entries
					// read before the bad line; unguarded here it escaped the constructor and
					// aborted the whole pack load over one bad translation line.
					ShaderLogger.LOGGER.error("Malformed escape in shader pack language file " + path
							+ ", using the entries before it", e);
				}

				// Duplicate spellings of one locale (en-us.lang + en_us.lang, case
				// spellings) normalise to one code: merge per key instead of
				// replacing the whole map, so keys present only in the earlier
				// spelling survive and an empty canonical file cannot wipe it.
				// Sorted order above keeps conflict precedence deterministic:
				// the canonical spelling loads last and wins shared keys. A
				// partial file (malformed escape) likewise only overlays the
				// entries read before the bad line.
				final Map<String, String> merged = new HashMap<>(
						translationMaps.getOrDefault(currentLangCode, Map.of()));
				properties.forEach((key, value) -> merged.put(key.toString(), value.toString()));
				translationMaps.put(currentLangCode, ImmutableMap.copyOf(merged));
			}
		}
	}

	public Set<String> getLanguages() {
		// Ensure that the caller can't mess with the language map.
		return Collections.unmodifiableSet(translationMaps.keySet());
	}

	/** The language every lookup falls back to when the requested one lacks the key. */
	static final String FALLBACK_LANGUAGE = "en_us";

	/**
	 * The pack's text for {@code key}: the requested language first (compared case-insensitively,
	 * {@code -} read as {@code _}, so {@code en_US}, {@code EN_us} and {@code en-us} are one
	 * language), then {@code en_us}, otherwise empty so the caller keeps its own label. The pack
	 * files were loaded but nothing read them, so the options screen showed raw option names.
	 */
	public java.util.Optional<String> translate(String language, String key) {
		if (key == null) {
			return java.util.Optional.empty();
		}
		if (language != null) {
			String value = lookup(normaliseLanguage(language), key);
			if (value != null) {
				return java.util.Optional.of(value);
			}
		}
		return java.util.Optional.ofNullable(lookup(FALLBACK_LANGUAGE, key));
	}

	private String lookup(String language, String key) {
		Map<String, String> map = translationMaps.get(language);
		String value = map == null ? null : map.get(key);
		return labelOrNull(value);
	}

	/**
	 * A blank entry is an untranslated stub, not a label: returning it
	 * blanked the option instead of falling back to en_us (or, in
	 * en_us itself, to the caller's raw label). Blank means ASCII
	 * whitespace only: {@code String.isBlank} also reads a
	 * Unicode-whitespace-only entry (em space, ideographic space,
	 * U+001C-U+001F) as blank, so the literal label the pack wrote
	 * fell back instead of being kept, unlike the ASCII-only
	 * language-code trim below.
	 */
	static String labelOrNull(String value) {
		return value == null || asciiBlank(value) ? null : value;
	}

	private static boolean asciiBlank(String value) {
		for (int i = 0; i < value.length(); i++) {
			if (!isAsciiWhitespace(value.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * ASCII-trim, ASCII-lowercase and read {@code -} as {@code _} in one
	 * pass: the chained form cut a trimmed copy, rebuilt it lowercased
	 * when any letter was upper, then rebuilt it again for every hyphen,
	 * on every {@code translate}/{@code getTranslations} lookup and every
	 * {@code .lang} file at load. The bounds and folds are exactly the
	 * ones the chain ruled (ASCII whitespace only, ASCII letters only,
	 * so a Kelvin sign or control pad still misses), and an already
	 * canonical code is returned as-is with no copy at all.
	 */
	// Package-private pure seat so the contract test judges the scan
	// against the pre-change chain without a pack.
	static String normaliseLanguage(String language) {
		int start = 0;
		int end = language.length();
		while (start < end && isAsciiWhitespace(language.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(language.charAt(end - 1))) {
			end--;
		}
		StringBuilder normalised = null;
		for (int i = start; i < end; i++) {
			char c = language.charAt(i);
			char folded = c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c == '-' ? '_' : c;
			if (folded != c && normalised == null) {
				normalised = new StringBuilder(end - start);
				normalised.append(language, start, i);
			}
			if (normalised != null) {
				normalised.append(folded);
			}
		}
		if (normalised != null) {
			return normalised.toString();
		}
		return start == 0 && end == language.length() ? language : language.substring(start, end);
	}

	/**
	 * Lowercase ASCII only: {@code String.toLowerCase} also folds the
	 * Kelvin sign (U+212A) to ASCII {@code k}, so a kelvin-spelled
	 * {@code u\u212A_ua} request or {@code .lang} filename resolved to
	 * {@code uk_ua} instead of staying a differing language code like
	 * other Unicode spellings.
	 */
	private static String asciiLowerCase(String value) {
		StringBuilder lowered = null;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				if (lowered == null) {
					lowered = new StringBuilder(value);
				}
				lowered.setCharAt(i, (char) (c + ('a' - 'A')));
			}
		}
		return lowered == null ? value : lowered.toString();
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
	}

	public Map<String, String> getTranslations(String language) {
		// We're returning an immutable map, so the caller can't modify it.
		return language == null ? null : translationMaps.get(normaliseLanguage(language));
	}
}
