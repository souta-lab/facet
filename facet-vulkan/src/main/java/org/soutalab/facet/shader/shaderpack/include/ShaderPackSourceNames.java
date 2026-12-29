package org.soutalab.facet.shader.shaderpack.include;

import com.google.common.collect.ImmutableList;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.loading.ProgramArrayId;
import org.soutalab.facet.shader.shaderpack.loading.ProgramId;
import org.soutalab.facet.shader.uniforms.ProviderUniforms;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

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
			String actual = presentSpelling(found, candidate);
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

		// Census of program files with no render pass (#3845): dh/clrwl/vx
		// programs belong to rendering mods that do not exist on MC 1.12.2, and
		// an unknown stem matches no program Facet seats. Either way the pack
		// author gets one load-time line per directory naming what is not
		// loaded, instead of silence indistinguishable from a seated program.
		Map<String, List<String>> unseated = unseatedProgramStems(found, candidates);
		if (!unseated.isEmpty()) {
			// The listing only proves names exist: a folder named like a
			// program source is not a program file, so reclassify over the
			// regular files only before naming anything.
			List<String> regularFiles = new ArrayList<>();
			for (String name : found) {
				if (programStem(name) != null && Files.isRegularFile(directoryPath.resolve(name))) {
					regularFiles.add(name);
				}
			}
			unseated = unseatedProgramStems(regularFiles, candidates);
			if (!unseated.isEmpty()) {
				ShaderLogger.LOGGER.info(
						"FACET_PACK_UNSEATED_PROGRAMS in {}: {} - no render pass on MC 1.12.2; these programs are not loaded",
						directoryPath, formatUnseatedPrograms(unseated));
			}
		}

		return anyFound;
	}

	/**
	 * Program stems among {@code fileNames} that have no render pass,
	 * grouped by provider ({@code DistantHorizons}/{@code Colorwheel}/
	 * {@code Voxy} via {@link ProviderUniforms}, everything else
	 * {@code unknown}), stems sorted and deduplicated across stage
	 * extensions. A stem is seated when it appears among
	 * {@code candidates} — except provider stems: {@code dh_*} names are
	 * enumeration candidates today (their directives are scanned) but no
	 * compile/plan/execute seat exists, so they are listed exactly once
	 * like the other providers. Only program-shaped names count
	 * ({@code .vsh/.fsh/.gsh/.tcs/.tes/.csh}, extension case-insensitive,
	 * stem exact); includes, properties and textures are not programs.
	 */
	public static Map<String, List<String>> unseatedProgramStems(Collection<String> fileNames,
																	 Collection<String> candidates) {
		Set<String> seatedStems = new HashSet<>();
		for (String candidate : candidates) {
			String stem = programStem(candidate);
			if (stem != null && ProviderUniforms.providerOf(stem) == null) {
				seatedStems.add(stem);
			}
		}

		Map<String, TreeSet<String>> grouped = new LinkedHashMap<>();
		for (String fileName : fileNames) {
			String stem = programStem(fileName);
			if (stem == null) {
				continue;
			}
			String provider = ProviderUniforms.providerOf(stem);
			if (provider == null) {
				if (seatedStems.contains(stem)) {
					continue;
				}
				provider = "unknown";
			}
			grouped.computeIfAbsent(provider, key -> new TreeSet<>()).add(stem);
		}

		Map<String, List<String>> unseated = new LinkedHashMap<>();
		for (String provider : new String[] {"DistantHorizons", "Colorwheel", "Voxy", "unknown"}) {
			TreeSet<String> stems = grouped.get(provider);
			if (stems != null) {
				unseated.put(provider, new ArrayList<>(stems));
			}
		}
		return unseated;
	}

	/** One-line census form: {@code DistantHorizons [dh_terrain]; unknown [foo]}. */
	public static String formatUnseatedPrograms(Map<String, List<String>> unseated) {
		StringBuilder line = new StringBuilder();
		for (Map.Entry<String, List<String>> entry : unseated.entrySet()) {
			if (line.length() > 0) {
				line.append("; ");
			}
			line.append(entry.getKey()).append(" [")
					.append(String.join(", ", entry.getValue())).append(']');
		}
		return line.toString();
	}

	/**
	 * The stem of a program-shaped file name, or {@code null} when the
	 * name is not a program source: no stem, or an extension outside
	 * {@code vsh/fsh/gsh/tcs/tes/csh} (ASCII case-insensitive, matching
	 * the extension-spelling rule enumeration already uses).
	 */
	private static String programStem(String fileName) {
		int dot = fileName.lastIndexOf('.');
		if (dot <= 0 || fileName.length() - dot != 4) {
			return null;
		}
		char a = lowerAscii(fileName.charAt(dot + 1));
		char b = lowerAscii(fileName.charAt(dot + 2));
		char c = lowerAscii(fileName.charAt(dot + 3));
		boolean programExtension = (c == 'h' && b == 's' && (a == 'v' || a == 'f' || a == 'g' || a == 'c'))
				|| (a == 't' && c == 's' && (b == 'c' || b == 'e'));
		return programExtension ? fileName.substring(0, dot) : null;
	}

	private static char lowerAscii(char c) {
		return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
	}

	/**
	 * The first spelling of {@code candidate} present in {@code found},
	 * in {@link #extensionSpellings(String)} preference order, or
	 * {@code null}. Enumeration probes every candidate against every
	 * pack directory, so building the whole spelling list per probe
	 * paid for spellings past the hit (and a list nobody keeps on a
	 * miss). Spellings are generated one at a time in the same order
	 * and probed as they are built; when the extension carries no
	 * ASCII uppercase the candidate itself is the first spelling, so
	 * the canonical hit is one set probe and a miss does not probe it
	 * twice. The no-letter and longer-extension forms keep the shared
	 * list's ruling whole.
	 */
	static String presentSpelling(Set<String> found, String candidate) {
		int dot = candidate.lastIndexOf('.');
		if (dot < 0 || dot == candidate.length() - 1) {
			return found.contains(candidate) ? candidate : null;
		}
		int letters = 0;
		boolean candidateFirst = true;
		for (int i = dot + 1; i < candidate.length(); i++) {
			char c = candidate.charAt(i);
			if (c >= 'a' && c <= 'z') {
				letters++;
			} else if (c >= 'A' && c <= 'Z') {
				letters++;
				candidateFirst = false;
			}
		}
		if (letters == 0) {
			return found.contains(candidate) ? candidate : null;
		}
		if (letters > 4) {
			for (String spelling : extensionSpellings(candidate)) {
				if (found.contains(spelling)) {
					return spelling;
				}
			}
			return null;
		}
		if (candidateFirst && found.contains(candidate)) {
			return candidate;
		}
		char[] template = candidate.toCharArray();
		int allUpper = (1 << letters) - 1;
		for (int pass = 0; pass <= allUpper; pass++) {
			int mask = pass == 0 ? 0 : pass == 1 ? allUpper : pass - 1;
			if (mask == 0 && candidateFirst) {
				continue;
			}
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
			String spelled = new String(spelling);
			if (found.contains(spelled)) {
				return spelled;
			}
		}
		return null;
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
