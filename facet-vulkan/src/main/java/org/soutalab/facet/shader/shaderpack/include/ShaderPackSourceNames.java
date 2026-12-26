package org.soutalab.facet.shader.shaderpack.include;

import com.google.common.collect.ImmutableList;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.loading.ProgramArrayId;
import org.soutalab.facet.shader.shaderpack.loading.ProgramId;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Enumerates the possible program source file names to
 */
public class ShaderPackSourceNames {
	public static final ImmutableList<String> POTENTIAL_STARTS = findPotentialStarts();

	public static boolean findPresentSources(ImmutableList.Builder<AbsolutePackPath> starts, Path packRoot,
										  AbsolutePackPath directory, ImmutableList<String> candidates) throws IOException {
		Path directoryPath = directory.resolved(packRoot);

		if (!Files.isDirectory(directoryPath)) {
			// Missing, or a regular file standing where the folder should be (a stray world0 or
			// shaders file): there is nothing to list. Files.list would throw NotDirectoryException
			// out of the whole pack load; every other bad pack entry is skipped.
			if (Files.exists(directoryPath)) {
				ShaderLogger.LOGGER.warn("Ignoring '{}': it is a file, not a folder", directoryPath);
			}
			return false;
		}

		boolean anyFound = false;

		// Walk the directory entries directly instead of wrapping the
		// listing in a Files.list stream: this runs for every enumerated
		// pack directory at load, and the name set is only ever probed
		// with contains below, so neither encounter order nor the set
		// type is observable. Opening the directory still throws the
		// same checked IOException as Files.list did.
		Set<String> found = new HashSet<>();
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(directoryPath)) {
			for (Path entry : entries) {
				found.add(entry.getFileName().toString());
			}
		}

		for (String candidate : candidates) {
			// A Windows-authored pack can ship composite.FSH (or a mixed-case
			// composite.Fsh) inside a zip or on a case-sensitive file system:
			// the stem-exact extension-case spelling is the same program, so
			// it enumerates as a fallback. The canonical lowercase spelling
			// wins when several ship, then the all-uppercase one.
			String actual = null;
			for (String spelling : extensionSpellings(candidate)) {
				if (found.contains(spelling)) {
					actual = spelling;
					break;
				}
			}
			if (actual == null) {
				continue;
			}

			Path sourcePath = directoryPath.resolve(actual);

			if (!Files.isRegularFile(sourcePath) || !Files.isReadable(sourcePath)) {
				// The listing only proves the name exists: a pack can ship a folder named like a
				// program source (a "composite.fsh/" directory) or a file that cannot be read.
				// Feeding either to the include graph aborts the whole pack load when the read
				// fails, so the bad entry is skipped and named once, like every other malformed
				// pack entry.
				ShaderLogger.LOGGER.warn("Ignoring '{}': it is not a readable file", sourcePath);
				continue;
			}

			starts.add(directory.resolve(actual));
			anyFound = true;
		}

		return anyFound;
	}

	/**
	 * Every ASCII case spelling of {@code candidate}'s extension, stem
	 * exact, in preference order: the candidate itself (canonical
	 * lowercase), then the all-uppercase extension ({@code composite.FSH}),
	 * then the mixed-case spellings ({@code composite.Fsh},
	 * {@code composite.fSh}, ...) by uppercase-letter mask. Enumeration
	 * here and {@code ProgramSet}'s read-back share this list so a
	 * spelling one seat admits is the spelling the other seat reads; a
	 * name with no extension (or no ASCII letters in it) spells only
	 * itself.
	 */
	public static ImmutableList<String> extensionSpellings(String candidate) {
		int dot = candidate.lastIndexOf('.');
		if (dot < 0 || dot == candidate.length() - 1) {
			return ImmutableList.of(candidate);
		}
		int letters = 0;
		for (int i = dot + 1; i < candidate.length(); i++) {
			char c = candidate.charAt(i);
			if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
				letters++;
			}
		}
		if (letters == 0) {
			return ImmutableList.of(candidate);
		}
		if (letters > 4) {
			// Program extensions are three letters; a longer extension keeps
			// the old two spellings instead of enumerating 2^n case variants.
			String upper = candidate.substring(0, dot + 1)
					+ candidate.substring(dot + 1).toUpperCase(java.util.Locale.ROOT);
			return upper.equals(candidate) ? ImmutableList.of(candidate)
					: ImmutableList.of(candidate, upper);
		}
		// Each mask forces the case of every extension letter, so two
		// masks differ at the first letter whose bit differs: the
		// spellings are distinct by construction and need no dedup list.
		// One char template of the candidate, cloned per spelling, also
		// replaces the stem/extension substrings and a StringBuilder
		// (plus its backing array) per spelling.
		char[] template = candidate.toCharArray();
		ImmutableList.Builder<String> spellings = ImmutableList.builder();
		int allUpper = (1 << letters) - 1;
		for (int pass = 0; pass <= allUpper; pass++) {
			// Preference order: mask 0 (all lowercase), all-uppercase,
			// then the remaining mixed masks in increasing order.
			int mask = pass == 0 ? 0 : pass == 1 ? allUpper : pass - 1;
			char[] spelling = template.clone();
			int letter = 0;
			for (int i = dot + 1; i < spelling.length; i++) {
				char c = spelling[i];
				if (c >= 'a' && c <= 'z') {
					if ((mask & (1 << letter)) != 0) {
						spelling[i] = (char) (c - ('a' - 'A'));
					}
					letter++;
				} else if (c >= 'A' && c <= 'Z') {
					if ((mask & (1 << letter)) == 0) {
						spelling[i] = (char) (c + ('a' - 'A'));
					}
					letter++;
				}
			}
			spellings.add(new String(spelling));
		}
		return spellings.build();
	}

	private static ImmutableList<String> findPotentialStarts() {
		ImmutableList.Builder<String> potentialFileNames = ImmutableList.builder();

		// TODO: Iterate over program groups for exact iteration order.
		for (ProgramArrayId programArrayId : ProgramArrayId.values()) {
			for (int i = 0; i < programArrayId.getNumPrograms(); i++) {
				String name = programArrayId.getSourcePrefix();
				String suffix = "";

				if (i > 0) {
					suffix = Integer.toString(i);
				}

				addComputeStarts(potentialFileNames, name + suffix);
			}
		}

		for (ProgramId programId : ProgramId.values()) {
			if (programId == ProgramId.Final || programId == ProgramId.Shadow) {
				addComputeStarts(potentialFileNames, programId.getSourceName());
			} else {
				addStarts(potentialFileNames, programId.getSourceName());
			}

			if (programId == ProgramId.ShadowWater) {
				// The canonical pack file name is "shadowwater" (no underscore);
				// ProgramId composes "shadow_water", so the canonical spelling is
				// enumerated explicitly or real packs' shadowwater sources never
				// enter the include graph (hunt t13 / R-216).
				addStarts(potentialFileNames, "shadowwater");
			}
		}

		return potentialFileNames.build();
	}

	private static void addStarts(ImmutableList.Builder<String> potentialFileNames, String baseName) {
		potentialFileNames.add(baseName + ".vsh");
		potentialFileNames.add(baseName + ".tcs");
		potentialFileNames.add(baseName + ".tes");
		potentialFileNames.add(baseName + ".gsh");
		potentialFileNames.add(baseName + ".fsh");
	}

	private static void addComputeStarts(ImmutableList.Builder<String> potentialFileNames, String baseName) {
		addStarts(potentialFileNames, baseName);

		for (int j = 0; j < 27; j++) {
			String suffix2;

			if (j == 0) {
				suffix2 = "";
			} else {
				char letter = (char) ('a' + j - 1);
				suffix2 = "_" + letter;
			}

			potentialFileNames.add(baseName + suffix2 + ".csh");
		}
	}
}
