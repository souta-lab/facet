package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import lombok.Getter;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.features.FeatureFlags;
import org.soutalab.facet.shader.model.ShaderStorageInfo;
import org.soutalab.facet.shader.model.ImageInformation;
import org.soutalab.facet.shader.model.TextureDefinition;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.include.IncludeProcessor;
import org.soutalab.facet.shader.shaderpack.include.ShaderPackSourceNames;
import org.soutalab.facet.shader.shaderpack.option.ProfileSet;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuContainer;
import org.soutalab.facet.shader.shaderpack.option.values.MutableOptionValues;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
import org.soutalab.facet.shader.shaderpack.preprocessor.JcppProcessor;
import org.soutalab.facet.shader.shaderpack.preprocessor.PropertiesPreprocessor;
import org.soutalab.facet.shader.shaderpack.texture.CustomTextureData;
import org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData;
import org.soutalab.facet.shader.shaderpack.texture.TextureStage;
import org.soutalab.facet.shader.uniforms.custom.CustomUniforms;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class ShaderPack {
	private static final Gson GSON = new Gson();
	// Real .mcmeta files are a few hundred bytes; these bounds keep a hostile or corrupt entry
	// from turning its Gson tree parse into pack-killing memory use or recursion. Tripping
	// either bound fails that texture's metadata like any other unreadable file.
	static final int MAX_MCMETA_BYTES = 1 << 20;
	static final int MAX_MCMETA_DEPTH = 64;
	// Legacy dimension folders (world0, world-1, WORLD1, ...). The folder
	// scan tests every directory entry in the pack root, so the name is
	// scanned in place instead of running a regex Matcher per entry. The
	// ruling is exactly the old pattern (?i)world-?\\d+ whole-name:
	// ASCII case-insensitive "world", an optional single '-', then one or
	// more ASCII digits and nothing else.
	static boolean isLegacyWorldFolder(String name) {
		int length = name.length();
		if (length < 6) {
			return false;
		}
		String word = "world";
		for (int i = 0; i < word.length(); i++) {
			char c = name.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				c += 'a' - 'A';
			}
			if (c != word.charAt(i)) {
				return false;
			}
		}
		int i = word.length();
		if (name.charAt(i) == '-') {
			i++;
		}
		if (i >= length) {
			return false;
		}
		for (; i < length; i++) {
			char c = name.charAt(i);
			if (c < '0' || c > '9') {
				return false;
			}
		}
		return true;
	}

	private static final Set<String> PINNED_DIMENSIONS = Set.of(
		DimensionId.OVERWORLD.getCanonicalId(),
		DimensionId.NETHER.getCanonicalId(),
		DimensionId.END.getCanonicalId()
	);
	// Configurable via -Diris.dimensionCacheSize=X (default: 12)
	// Set to 0 to disable caching entirely (only vanilla dimensions kept)
	// Minimum effective cache size is 3
	private static final int MAX_DIMENSION_CACHE =
			resolveDimensionCacheSize(System.getProperty("iris.dimensionCacheSize"));

	/**
	 * Resolves the raw {@code iris.dimensionCacheSize} value through the tree's
	 * numeric-knob grammar ({@link DebugProps#parseInt}): surrounding ASCII
	 * whitespace is ignored, so a padded {@code " 0 "} disables the cache as
	 * asked instead of {@code Integer.getInteger} silently resolving it to the
	 * default 12. The decode grammar, the unset/unrecognised default of 12, the
	 * 0-disables rule and the minimum effective size of the pinned dimensions
	 * are exactly as before.
	 */
	static int resolveDimensionCacheSize(String raw) {
		int configured = Math.max(0, DebugProps.parseInt(raw, 12));
		return configured == 0 ? 0 : Math.max(PINNED_DIMENSIONS.size(), configured);
	}

	// Aggregate bound on the per-sampler texture copies retained in
	// customTextureDataMap / irisCustomTextureDataMap: without it, N sampler
	// directives over one PNG retain N full copies (10k x 1 MiB ~ 10 GiB).
	// ShaderProperties.MAX_CUSTOM_TEXTURES caps the count side. The first
	// textures in directive order are kept; entries past the budget are
	// dropped with one warning, matching how a failed read drops only that
	// texture. Package-visible so tests can pin the default without a
	// quarter-gigabyte fixture.
	static final long MAX_CUSTOM_TEXTURE_BYTES = 268_435_456L;

    public final CustomUniforms.Builder customUniforms;

	private final ProgramSet base;
	private final Set<FeatureFlags> activeFeatures;

	private final Map<String, String> dimensionMap;
	private final Map<String, ProgramSet> dimensionProgramSets;
	private final Set<String> foldersWithShaderFiles;
	private final boolean mappedByDimensionProperties;
	private final String legacyDefaultFolder;
	private final Function<AbsolutePackPath, String> sourceProvider;
	private final List<String> disabledPrograms;
	private final ImmutableList<AbsolutePackPath> sourceFiles;
	@Getter(lombok.AccessLevel.PACKAGE) private final ShaderProperties shaderProperties;
	private boolean hasLoggedCacheLimitReached = false;

	@Getter private final IdMap idMap;
	@Getter private final LanguageMap languageMap;
	@Getter private final EnumMap<TextureStage, Object2ObjectMap<String, CustomTextureData>> customTextureDataMap = new EnumMap<>(TextureStage.class);
	@Getter private final Object2ObjectMap<String, CustomTextureData> irisCustomTextureDataMap = new Object2ObjectOpenHashMap<>();
	private final CustomTextureData customNoiseTexture;
	@Getter private final Object2ObjectMap<String, ImageInformation> customImages;
	@Getter private final Int2ObjectMap<ShaderStorageInfo> bufferObjects;
	@Getter private final ShaderPackOptions shaderPackOptions;
	private final ProfileSet profiles;
	private final ProfileSet profiles2;
	private OptionMenuContainer menuContainer;

	private final ProfileSet.ProfileResult profile;
	private final ProfileSet.ProfileResult profile2;
	private final String profileInfo;

	public ShaderPack(Path root, Iterable<StringPair> environmentDefines) throws IOException, IllegalStateException {
		this(root, Collections.emptyMap(), environmentDefines);
	}

	/**
	 * Reads a shader pack from the disk.
	 *
	 * @param root The path to the "shaders" directory within the shader pack. The created ShaderPack will not retain
	 *             this path in any form; once the constructor exits, all disk I/O needed to load this shader pack will
	 *             have completed, and there is no need to hold on to the path for that reason.
	 * @throws IOException if there are any IO errors during shader pack loading.
	 */
	public ShaderPack(Path root, Map<String, String> changedConfigs, Iterable<StringPair> environmentDefines) throws IOException, IllegalStateException {
		this(root, changedConfigs, environmentDefines, MAX_CUSTOM_TEXTURE_BYTES);
	}

	// The byte budget is a constructor parameter (not a mutable field) so a
	// test can exercise the real load path with a small cap instead of
	// writing hundreds of MiB of fixture textures.
	ShaderPack(Path root, Map<String, String> changedConfigs, Iterable<StringPair> environmentDefines,
			   long maxCustomTextureBytes) throws IOException, IllegalStateException {
		Objects.requireNonNull(root);


		final ImmutableList.Builder<AbsolutePackPath> starts = ImmutableList.builder();
		final ImmutableList<String> potentialFileNames = ShaderPackSourceNames.POTENTIAL_STARTS;

		ShaderPackSourceNames.findPresentSources(starts, root, AbsolutePackPath.fromAbsolutePath("/"), potentialFileNames);

		// Parse dimension.properties to get dimension name -> folder mappings
		this.dimensionMap = new HashMap<>();
		this.foldersWithShaderFiles = new HashSet<>();

		ShaderLogger.LOGGER.info("Dimension shader cache size: {} (3 vanilla pinned + {} modded), configurable via -Diris.dimensionCacheSize",
			MAX_DIMENSION_CACHE, Math.max(0, MAX_DIMENSION_CACHE - PINNED_DIMENSIONS.size()));

		// LRU cache to prevent memory leaks in modpacks with many dimensions (Mystcraft, Galacticraft, etc.)
		// Vanilla dimensions (Overworld, Nether, End) are pinned and never evicted
		this.dimensionProgramSets = new LinkedHashMap<>(Math.max(12, MAX_DIMENSION_CACHE), 0.75f, true);

		Optional<Properties> dimensionProperties = loadPropertiesFile(root, "dimension.properties", environmentDefines);
		boolean hasDimensionProperties = dimensionProperties.isPresent();

		List<String> dimensionFolders = new ArrayList<>();
		String legacyDefault = null;

		if (hasDimensionProperties) {
			// Extract folder names from dimension.properties (e.g., "world0", "world-1", "custom_dim")
			dimensionFolders.addAll(parseDimensionMap(dimensionProperties.get(), "dimension."));
		}

		this.mappedByDimensionProperties = !dimensionFolders.isEmpty();

		if (mappedByDimensionProperties) {
			for (String folderName : dimensionFolders) {
				boolean folderExists = checkAndAddDimensionFolder(starts, root, potentialFileNames, folderName);
				if (folderExists) {
					foldersWithShaderFiles.add(folderName);
				} else {
					ShaderLogger.LOGGER.warn("dimension.properties references folder '{}' but it doesn't exist or has no shader files", folderName);
				}
			}

			// Warn if dimension.properties has no wildcard and no explicit Overworld/Nether/End mappings
			if (!dimensionMap.containsKey("*") && PINNED_DIMENSIONS.stream().noneMatch(dimensionMap::containsKey)) {
				ShaderLogger.LOGGER.warn("dimension.properties exists but doesn't define mappings for vanilla dimensions (Overworld/Nether/End) or a wildcard (*)");
			}
		} else {
            // No dimension.properties or it has no valid dimension mappings
			if (hasDimensionProperties) {
				ShaderLogger.LOGGER.warn("dimension.properties exists but has no valid dimension mappings, falling back to legacy folder detection");
			}

			// Scan for all world{ID} folders to support old OptiFine packs with dimension IDs
			Set<String> foundFolders = new HashSet<>();
			// Files.list keeps the directory handle open until the stream is closed: leaving it
			// to the cleaner leaks one handle per pack load and pins the pack directory against
			// rename/delete on Windows.
			try (Stream<Path> stream = Files.list(root)) {
				stream
					.filter(Files::isDirectory)
					.map(Path::getFileName)
					.map(Path::toString)
					// Windows-authored packs ship WORLD0; inside a zip or on a
					// case-sensitive filesystem the exact lowercase filter silently
					// dropped every per-dimension program in that folder.
					.filter(ShaderPack::isLegacyWorldFolder)
					.forEach(folderName -> {
						try {
							boolean exists = checkAndAddDimensionFolder(starts, root, potentialFileNames, folderName);
							if (exists) {
								foundFolders.add(folderName);
								foldersWithShaderFiles.add(folderName);
							}
						} catch (IOException e) {
							ShaderLogger.LOGGER.warn("Failed to scan dimension folder: {}", folderName, e);
						}
					});
			} catch (IOException e) {
				ShaderLogger.LOGGER.warn("Failed to scan for dimension folders", e);
			}

			String overworldFolder = legacyFolderSpelling(foundFolders, "world0");
			if (overworldFolder != null) {
				dimensionMap.put(DimensionId.OVERWORLD.getCanonicalId(), overworldFolder);
				legacyDefault = overworldFolder;
			}
			String netherFolder = legacyFolderSpelling(foundFolders, "world-1");
			if (netherFolder != null) {
				dimensionMap.put(DimensionId.NETHER.getCanonicalId(), netherFolder);
			}
			String endFolder = legacyFolderSpelling(foundFolders, "world1");
			if (endFolder != null) {
				dimensionMap.put(DimensionId.END.getCanonicalId(), endFolder);
			}
		}
		this.legacyDefaultFolder = legacyDefault;

		final CompletableFuture<LanguageMap> languageMapFuture = CompletableFuture.supplyAsync(() -> {
			try {
				return new LanguageMap(root.resolve("lang"));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});

		// Read all files and included files recursively
		this.sourceFiles = starts.build();
		IncludeGraph graph = new IncludeGraph(root, sourceFiles);
		if (!graph.getFailures().isEmpty()) {
			graph.getFailures().forEach((path, error) -> {
				ShaderLogger.LOGGER.error("{}", error.toString());
			});

			throw new IOException("Failed to resolve some #include directives, see previous messages for details");
		}

		this.shaderPackOptions = new ShaderPackOptions(graph, changedConfigs);
		graph = this.shaderPackOptions.getIncludes();

		List<StringPair> finalEnvironmentDefines = new ArrayList<>();
		environmentDefines.forEach(finalEnvironmentDefines::add);
		for (FeatureFlags flag : FeatureFlags.values()) {
			boolean usable = flag.isUsable();
			ShaderLogger.LOGGER.info("FeatureFlag {} usable: {}", flag.name(), usable);
			if (usable) {
				finalEnvironmentDefines.add(new StringPair("IRIS_FEATURE_" + flag.name(), ""));
				if (flag == FeatureFlags.TESSELLATION_SHADERS) {
					finalEnvironmentDefines.add(new StringPair("IRIS_FEATURE_TESSELATION_SHADERS", ""));
				}
			}
		}
		ShaderLogger.LOGGER.info("Environment defines: {}", finalEnvironmentDefines.stream()
			.map(p -> p.getKey() + "=" + p.getValue())
			.collect(Collectors.joining(", ")));

		this.shaderProperties = Optional.ofNullable(readProperties(root, "shaders.properties"))
				.map(source -> new ShaderProperties(source, shaderPackOptions, finalEnvironmentDefines, () -> PackCompilerCapabilities.active().supportsBufferBlending()))
				.orElseGet(ShaderProperties::empty);

		// Frozen once built, like disabledPrograms below: getActiveFeatures()
		// hands this set out and hasFeature() gates on it (tessellation in
		// ProgramSet), so a holder must not be able to add a flag the pack
		// never declared or remove one it required.
		Set<FeatureFlags> activeFeatures = new HashSet<>();
		for (String flag : shaderProperties.getRequiredFeatureFlags()) {
            final FeatureFlags resolved = FeatureFlags.getValue(flag);
			if (resolved != FeatureFlags.UNKNOWN) {
				activeFeatures.add(resolved);
			}
		}
		for (String flag : shaderProperties.getOptionalFeatureFlags()) {
            final FeatureFlags resolved = FeatureFlags.getValue(flag);
			if (resolved != FeatureFlags.UNKNOWN) {
				activeFeatures.add(resolved);
			}
		}
		this.activeFeatures = Collections.unmodifiableSet(activeFeatures);

		// A required flag the renderer cannot supply must refuse the pack:
		// Iris halts the load, while this used to warn and load the pack with
		// its required feature silently absent. The properties spelling names
		// each flag - an unrecognized spelling surfaced only as the "Unknown"
		// placeholder before. Optional flags keep loading; they warn once,
		// spelling preserved.
		List<String> namedInvalidRequired = new ArrayList<>();
		for (String flag : shaderProperties.getRequiredFeatureFlags()) {
			if (FeatureFlags.isInvalid(flag)) {
                final FeatureFlags resolved = FeatureFlags.getValue(flag);
				// Each recognized flag carries its own support axis (#2785): a
				// hardware-split flag says unsupported on this device, an
				// engine-unsupported flag says so by name, and a mixed refusal
				// never leaves which flag is which to guesswork - the field
				// report this message feeds ranks flags by that axis.
				namedInvalidRequired.add(resolved == FeatureFlags.UNKNOWN
						? "\"" + flag + "\" (unrecognized)"
						: resolved.getHumanReadableName() + " ("
								+ resolved.getSupportStatus(PackCompilerCapabilities.active()) + ")");
			}
		}
		if (!namedInvalidRequired.isEmpty()) {
			throw new IOException("Shader pack requires feature flags it cannot run without: "
					+ namedInvalidRequired);
		}

		List<String> namedInvalidOptional = new ArrayList<>();
		for (String flag : shaderProperties.getOptionalFeatureFlags()) {
			if (FeatureFlags.isInvalid(flag)) {
				namedInvalidOptional.add(FeatureFlags.getValue(flag) == FeatureFlags.UNKNOWN
						? "\"" + flag + "\" (unrecognized)" : flag);
			}
		}
		if (!namedInvalidOptional.isEmpty()) {
			ShaderLogger.LOGGER.warn("Shader pack declares optional feature flags that are unrecognized or unsupported here (ignored): {}", namedInvalidOptional);
		}

		this.profiles = ProfileSet.fromTree(shaderProperties.getProfiles(), this.shaderPackOptions.getOptionSet());
		this.profile = profiles.scan(this.shaderPackOptions.getOptionSet(), this.shaderPackOptions.getOptionValues());

		// The second profile set (profile2.*) is an independent axis the
		// options screen offers alongside the first; its current profile
		// applies exactly like the first set's, including the programs it
		// disables. Parsing it without scanning it left those exclusions
		// on the floor: a program a profile2 profile turned off still ran.
		this.profiles2 = ProfileSet.fromTree(shaderProperties.getProfiles2(), this.shaderPackOptions.getOptionSet());
		this.profile2 = profiles2.scan(this.shaderPackOptions.getOptionSet(), this.shaderPackOptions.getOptionValues());

		List<String> disabledPrograms = new ArrayList<>();
		this.profile.current.ifPresent(profile -> disabledPrograms.addAll(profile.disabledPrograms));
		this.profile2.current.ifPresent(profile -> disabledPrograms.addAll(profile.disabledPrograms));
		shaderProperties.getConditionallyEnabledPrograms().forEach((program, shaderOption) -> {
			// The value is an option expression, not a bare option name: the
			// yardstick packs gate passes on compounds (FXAA && !RETRO_FILTER)
			// and numeric comparisons (COLORED_LIGHTING == 0), which a plain
			// boolean lookup reads as an unknown option and defaults to true -
			// running every gated pass unconditionally.
			if (!ProgramEnablement.evaluate(shaderOption, this.shaderPackOptions.getOptionValues())) {
				disabledPrograms.add(program);
			}
		});
		this.disabledPrograms = List.copyOf(disabledPrograms);

		{
			String profileName = getCurrentProfileName();
			OptionValues profileOptions = new MutableOptionValues(
					this.shaderPackOptions.getOptionSet(), this.profile.current.map(p -> p.optionValues).orElse(new HashMap<>()));

			int userOptionsChanged = this.shaderPackOptions.getOptionValues().getOptionsChanged() - profileOptions.getOptionsChanged();

			this.profileInfo = "Profile: " + profileName + " (+" + userOptionsChanged + " option" + (userOptionsChanged == 1 ? "" : "s") + " changed by user)";
		}

		ShaderLogger.LOGGER.info(this.profileInfo);

		IncludeProcessor includeProcessor = new IncludeProcessor(graph);

		Iterable<StringPair> finalEnvironmentDefines1 = finalEnvironmentDefines;
		this.sourceProvider = (path) -> {
			String pathString = path.getPathString();
			// Removes the first "/" in the path if present, and the file
			// extension in order to represent the path as its program name
			String programString = pathString.substring(pathString.indexOf("/") == 0 ? 1 : 0, pathString.lastIndexOf("."));

			if (ProgramEnablement.isDisabled(disabledPrograms, programString)) {
				return null;
			}

			final byte[] contentHash = includeProcessor.getIncludedFileHash(path);

			if (contentHash == null) {
				return null;
			}

			// Apply GLSL preprocessor to source, while making environment defines available.
			//
			// This uses similar techniques to the *.properties preprocessor to avoid actually putting
			// #define statements in the actual source - instead, we tell the preprocessor about them
			// directly. This removes one obstacle to accurate reporting of line numbers for errors,
			// though there exist many more (such as relocating all #extension directives and similar things)
			//
			// The hash covers the file and every include it pulls in, so the include expansion and the
			// workarounds only run when the preprocessed source is not already on disk.
			return JcppProcessor.glslPreprocessSource(contentHash, () -> {
				final ImmutableList<String> lines = includeProcessor.getIncludedFile(path);

				int length = 0;
				for (String line : lines) {
					length += line.length() + 1;
				}

				final StringBuilder builder = new StringBuilder(length);

				for (String line : lines) {
					builder.append(line);
					builder.append('\n');
				}

				// Apply shader pack workarounds for version compatibility (before preprocessing)
				return ShaderPackWorkarounds.apply(builder.toString());
			}, finalEnvironmentDefines1);
		};

		this.base = new ProgramSet(AbsolutePackPath.fromAbsolutePath("/"), preprocessInParallel(AbsolutePackPath.fromAbsolutePath("/")), shaderProperties, this);

		// Reading block.properties for the legacy-section verdict happens on the client thread; the map itself
		// preprocesses three more files, so it is built on a worker and awaited once the pack is otherwise ready.
		final boolean hasLegacySection = IdMap.detectLegacySection(root);
		final CompletableFuture<IdMap> idMapFuture = CompletableFuture.supplyAsync(
			() -> new IdMap(root, hasLegacySection, shaderPackOptions, environmentDefines));

		customNoiseTexture = shaderProperties.getNoiseTexturePath().map(path -> {
			try {
				return readTexture(root, path);
			} catch (IOException e) {
				ShaderLogger.LOGGER.error("Unable to read the custom noise texture at " + path, e);

				return null;
			}
		}).orElse(null);

		long customTextureBytes = 0;
		int customTexturesDropped = 0;

		for (Map.Entry<TextureStage, Object2ObjectMap<String, TextureDefinition>> stageEntry
				: shaderProperties.getCustomTextures().entrySet()) {
			Object2ObjectMap<String, CustomTextureData> innerCustomTextureDataMap = new Object2ObjectOpenHashMap<>();
			for (Map.Entry<String, TextureDefinition> textureEntry : stageEntry.getValue().entrySet()) {
				final String samplerName = textureEntry.getKey();
				final TextureDefinition definition = textureEntry.getValue();
				final CustomTextureData data;
				try {
					data = readTexture(root, definition);
				} catch (IOException e) {
					ShaderLogger.LOGGER.error("Unable to read the custom texture at " + definition.getName(), e);
					continue;
				}
				final long bytes = textureContentBytes(data);
				if (customTextureBytes + bytes > maxCustomTextureBytes) {
					customTexturesDropped++;
					continue;
				}
				customTextureBytes += bytes;
				innerCustomTextureDataMap.put(samplerName, data);
			}

			customTextureDataMap.put(stageEntry.getKey(), innerCustomTextureDataMap);
		}

		// Process irisCustomTextures (direct custom textures via customTexture.<name>=<path>)
		for (Map.Entry<String, TextureDefinition> textureEntry : shaderProperties.getIrisCustomTextures().entrySet()) {
			final String samplerName = textureEntry.getKey();
			final TextureDefinition definition = textureEntry.getValue();
			final CustomTextureData data;
			try {
				data = readTexture(root, definition);
			} catch (IOException e) {
				ShaderLogger.LOGGER.error("Unable to read custom texture for sampler " + samplerName + " at " + definition.getName(), e);
				continue;
			}
			final long bytes = textureContentBytes(data);
			if (customTextureBytes + bytes > maxCustomTextureBytes) {
				customTexturesDropped++;
				continue;
			}
			customTextureBytes += bytes;
			irisCustomTextureDataMap.put(samplerName, data);
			ShaderLogger.LOGGER.debug("[CustomTextures] Loaded customTexture.{} from {}", samplerName, definition.getName());
		}

		if (customTexturesDropped > 0) {
			ShaderLogger.LOGGER.warn("Dropped {} custom texture(s): retained custom texture data reached the {} byte cap",
					customTexturesDropped, maxCustomTextureBytes);
		}

        this.customUniforms = shaderProperties.getCustomUniforms();
		this.customImages = shaderProperties.getCustomImages();
		this.bufferObjects = shaderProperties.getBufferObjects();

		this.idMap = await(idMapFuture);
		this.languageMap = await(languageMapFuture);
	}

	/**
	 * The programs this pack disables for the current option values: profile
	 * exclusions from both profile sets plus every {@code program.*.enabled} expression that evaluated
	 * to false, keyed as {@code <folder>/<program>} (or the bare program name
	 * for the base folder). The source provider already withholds their sources;
	 * the plan compiler consults the same set so a disabled program cannot
	 * reach the frame graph through any other route.
	 */
	public List<String> getDisabledPrograms() {
		return disabledPrograms;
	}

	public OptionMenuContainer getMenuContainer() {
		if (menuContainer == null) {
			menuContainer = new OptionMenuContainer(shaderProperties, shaderPackOptions, profiles);
		}
		return menuContainer;
	}

	private static <T> T await(CompletableFuture<T> future) throws IOException {
		try {
			return future.join();
		} catch (CompletionException e) {
			if (e.getCause() instanceof UncheckedIOException io) throw io.getCause();
			if (e.getCause() instanceof IOException io) throw io;
			if (e.getCause() instanceof RuntimeException runtime) throw runtime;
			if (e.getCause() instanceof Error error) throw error;
			throw e;
		}
	}

	private String getCurrentProfileName() {
		return profile.current.map(p -> p.name).orElse("Custom");
	}

	public String getProfileInfo() {
		return profileInfo;
	}

    // TODO: Copy-paste from IdMap, find a way to deduplicate this
	static Optional<Properties> loadPropertiesFile(Path shaderPath, String name,
														 Iterable<StringPair> environmentDefines) {
		String fileContents = readProperties(shaderPath, name);
		if (fileContents == null) {
			return Optional.empty();
		}

		// dimension.properties goes through the same preprocessor as the other
		// properties files (C4-14): a file carrying #if conditionals over the
		// environment defines used to be parsed raw, so conditional dimension
		// mappings silently mis-resolved. Only the environment defines are in
		// scope here - the pack options do not exist yet at this point of the
		// load. A file the preprocessor rejects falls back to the raw contents
		// with a warning instead of failing the whole pack load.
		try {
			fileContents = org.soutalab.facet.shader.shaderpack.preprocessor.PropertiesPreprocessor
					.preprocessSource(fileContents, environmentDefines);
		} catch (RuntimeException e) {
			ShaderLogger.LOGGER.warn("Failed to preprocess {} at {}, reading it raw", name, shaderPath, e);
		}

		StringReader propertiesReader = new StringReader(fileContents);

		Properties properties = new OrderBackedProperties();
		try {
			properties.load(propertiesReader);
		} catch (IOException e) {
			ShaderLogger.LOGGER.error("Error loading " + name + " at " + shaderPath, e);
			return Optional.empty();
		} catch (IllegalArgumentException e) {
			// A malformed escape (Properties.load throws IllegalArgumentException for one) must
			// not abort the pack load: keep the entries read before the bad line.
			ShaderLogger.LOGGER.error("Malformed escape in " + name + " at " + shaderPath
					+ ", using the entries before it", e);
		}

		return Optional.of(properties);
	}

  /**
   * Parses dimension mappings from dimension.properties and populates the dimensionMap field.
   *
   * Format: dimension.<folder> = <dimension names...>
   * Example: dimension.world0 = Overworld "Twilight Forest" minecraft:overworld
   *
   * For each entry, creates mappings from each dimension name to its folder name in dimensionMap.
   *
   * @param keyPrefix The prefix to filter keys by (typically "dimension.")
   * @return List of folder names found in the properties (e.g., ["world0", "world-1", "custom_dim"])
   */
	private List<String> parseDimensionMap(Properties properties, String keyPrefix) {
		List<String> folderNames = new ArrayList<>();

		properties.forEach((keyObject, valueObject) -> {
			String key = (String) keyObject;
			String value = (String) valueObject;

			if (!key.startsWith(keyPrefix)) {
				return;
			}

			// Extract folder name (e.g., "world0" from "dimension.world0")
			String folderName = key.substring(keyPrefix.length());

			if (folderName.isEmpty()) {
				ShaderLogger.LOGGER.warn("Ignoring dimension.properties entry with empty folder name: {}", key);
				return;
			}

			List<String> dimensionNames = IdMap.parseIdentifierList(value, "dimension.properties", key);

			if (dimensionNames.isEmpty()) {
				ShaderLogger.LOGGER.warn("Ignoring dimension.properties entry '{}' with no dimension names", key);
				return;
			}

			folderNames.add(folderName);

			for (String dimensionName : dimensionNames) {
				dimensionMap.put(DimensionId.canonicalize(dimensionName), folderName);
			}
		});

		return folderNames;
	}

	/**
	 * Checks if a dimension folder exists and adds it to the starts list
	 */
	private boolean checkAndAddDimensionFolder(ImmutableList.Builder<AbsolutePackPath> starts, Path root,
											   ImmutableList<String> potentialFileNames, String folderName) throws IOException {
		return ShaderPackSourceNames.findPresentSources(starts, root,
				AbsolutePackPath.fromAbsolutePath("/" + folderName), potentialFileNames);
	}

	/**
	 * Bytes retained by a loaded texture entry. Markers ({@code LightmapMarker},
	 * {@code ResourceData}) hold no pixel copy and cost nothing against the
	 * aggregate cap.
	 */
	private static long textureContentBytes(CustomTextureData data) {
		if (data instanceof CustomTextureData.PngData png) {
			return png.getContent().length;
		}
		if (data instanceof CustomTextureData.RawData raw) {
			return raw.getContent().length;
		}
		return 0;
	}

	/**
	 * Reads a texture from a TextureDefinition. Handles both PNG and raw texture types.
	 */
	public CustomTextureData readTexture(Path root, TextureDefinition definition) throws IOException {
		if (definition instanceof TextureDefinition.RawDefinition rawDef) {
			return readRawTexture(root, rawDef);
		} else {
			// PNG definition - use the path-based method
			return readTexture(root, definition.getName());
		}
	}

	/**
	 * Reads a raw texture from a RawDefinition.
	 */
	private CustomTextureData readRawTexture(Path root, TextureDefinition.RawDefinition rawDef) throws IOException {
		String path = rawDef.getName();

		if (path.startsWith("/")) {
			path = path.substring(1);
		}

		// Read mcmeta for filtering data. Raw textures default to linear/clamped filtering,
		// matching Iris and preventing shaderpack LUTs from displaying banding artifacts.
		boolean blur = true;
		boolean clamp = true;

		String mcMetaPath = path + ".mcmeta";
		Path mcMetaResolvedPath = root.resolve(mcMetaPath);

		TextureFilteringData filteringData = readMcMetaFiltering(mcMetaResolvedPath, mcMetaPath, blur, clamp);

		byte[] content = Files.readAllBytes(root.resolve(path));

		return switch (rawDef.getTarget()) {
			case TEXTURE_1D -> new CustomTextureData.RawData1D(content, filteringData,
					rawDef.getInternalFormat(), rawDef.getFormat(), rawDef.getPixelType(),
					rawDef.getSizeX());
			case TEXTURE_2D -> new CustomTextureData.RawData2D(content, filteringData,
					rawDef.getInternalFormat(), rawDef.getFormat(), rawDef.getPixelType(),
					rawDef.getSizeX(), rawDef.getSizeY());
			case TEXTURE_3D -> new CustomTextureData.RawData3D(content, filteringData,
					rawDef.getInternalFormat(), rawDef.getFormat(), rawDef.getPixelType(),
					rawDef.getSizeX(), rawDef.getSizeY(), rawDef.getSizeZ());
			case TEXTURE_RECTANGLE -> new CustomTextureData.RawDataRect(content, filteringData,
					rawDef.getInternalFormat(), rawDef.getFormat(), rawDef.getPixelType(),
					rawDef.getSizeX(), rawDef.getSizeY());
		};
	}

	/**
	 * Reads a texture from a path string (for PNG textures and resource locations).
	 */
	public CustomTextureData readTexture(Path root, String path) throws IOException {
		CustomTextureData customTextureData;
		// A trailing colon ("minecraft:") splits to a single part: there is no
		// location to resolve, so warn and treat the value as a plain pack
		// path below (its read then fails as an ordinary missing file, which
		// callers already skip per-texture). Indexing the location part unguarded used
		// to throw ArrayIndexOutOfBoundsException, which the IOException-only
		// catch at the call sites never caught, killing the whole pack load
		// (bug hunt 9, BH9-2 seat 3).
		// Walk the colons in place instead of splitting: only the namespace
		// and location are ever read, so the split array and the substrings
		// for any further parts were allocated per texture just to be
		// discarded. The walk keeps split(":")'s exact rulings, including
		// its dropping of trailing empty parts: a value whose text after
		// the first colon is only more colons ("minecraft:", "::") splits
		// to fewer than two parts and takes the no-location warning above,
		// "a::b" has an empty location, "a:b:" is exactly two parts, and
		// only a non-colon character after a second colon ("a:b:c",
		// "a::c") is more than two parts.
		int colon = path.indexOf(':');
		String namespace = null;
		String location = null;
		if (colon >= 0) {
			int secondColon = path.indexOf(':', colon + 1);
			boolean hasLocation = false;
			boolean moreThanTwoParts = false;
			for (int i = colon + 1; i < path.length(); i++) {
				if (path.charAt(i) != ':') {
					hasLocation = true;
					if (secondColon >= 0 && i > secondColon) {
						moreThanTwoParts = true;
						break;
					}
				}
			}
			if (!hasLocation) {
				ShaderLogger.LOGGER.warn("Resource location " + path + " has no location part, treating it as a plain texture path");
			} else {
				if (moreThanTwoParts) {
					ShaderLogger.LOGGER.warn("Resource location " + path + " contained more than two parts?");
				}
				namespace = path.substring(0, colon);
				location = secondColon >= 0 ? path.substring(colon + 1, secondColon) : path.substring(colon + 1);
			}
		}
		if (namespace != null) {

			// Resource locations are case-insensitive identifiers (the game
			// normalises them to lowercase), so the lightmap spelling is
			// recognised in any ASCII case; exact matching sent a case
			// variant to the resource bridge / white fallback instead of
			// the vanilla lightmap. ASCII only: equalsIgnoreCase also
			// folds Unicode case, so a dotless-i spelling answered with
			// the lightmap marker instead of resolving as an ordinary
			// resource location like any other mistyped location.
			if (asciiEqualsIgnoreCase(namespace, "minecraft") && (asciiEqualsIgnoreCase(location, "dynamic/lightmap_1") || asciiEqualsIgnoreCase(location, "dynamic/light_map_1"))) {
				customTextureData = new CustomTextureData.LightmapMarker();
			} else {
				// A resource location the game side can answer is read here, at
				// parse time, through the installed bridge (hunt H3-05 evidence
				// 4): until the bridge existed the ResourceData form was produced
				// and then silently skipped at upload, so the sampler fell to
				// the 1x1 white fallback. Unresolvable locations keep the
				// ResourceData marker and that same fallback behaviour.
				org.soutalab.facet.vulkan.ResourceTextureSource.ResourceTexture resolved =
						org.soutalab.facet.vulkan.ResourceTextureSource.load(namespace, location);
				if (resolved != null) {
					customTextureData = new CustomTextureData.PngData(
							new TextureFilteringData(resolved.blur(), resolved.clamp()),
							resolved.pngBytes());
				} else {
					customTextureData = new CustomTextureData.ResourceData(namespace, location);
				}
			}
		} else {
			if (path.startsWith("/")) {
				// NB: This does not guarantee the resulting path is in the shaderpack as a double slash could be used,
				// this just fixes shaderpacks like Continuum 2.0.4 that use a leading slash in texture paths
				path = path.substring(1);
			}

			boolean blur = false;
			boolean clamp = false;

			String mcMetaPath = path + ".mcmeta";
			Path mcMetaResolvedPath = root.resolve(mcMetaPath);

			TextureFilteringData filteringData = readMcMetaFiltering(mcMetaResolvedPath, mcMetaPath, blur, clamp);

			byte[] content = Files.readAllBytes(root.resolve(path));

			customTextureData = new CustomTextureData.PngData(filteringData, content);
		}
		return customTextureData;
	}

	/** Whether {@code actual} is the fixed ASCII {@code expected} in any ASCII case. */
	private static boolean asciiEqualsIgnoreCase(String actual, String expected) {
		if (actual.length() != expected.length()) {
			return false;
		}
		for (int i = 0; i < actual.length(); i++) {
			if (asciiLower(actual.charAt(i)) != expected.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	private static char asciiLower(char c) {
		return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
	}

	/**
	 * The filtering a texture's {@code .mcmeta} asks for, starting from the given defaults. Both
	 * texture sites (raw and PNG) read it through here so they cannot drift. A missing file keeps
	 * the defaults; so does a file that cannot be read or is not the expected shape (syntax error,
	 * empty file, a {@code texture} that is not an object, a {@code blur}/{@code clamp} that is not
	 * a boolean, an entry over {@link #MAX_MCMETA_BYTES} or nested past {@link #MAX_MCMETA_DEPTH}):
	 * the log says "ignoring" and the pack still loads. Only IOException used to be caught, so
	 * Gson's runtime parse errors aborted the whole pack despite that message.
	 */
	static TextureFilteringData readMcMetaFiltering(Path mcMetaFile, String displayPath, boolean blur, boolean clamp) {
		if (!Files.exists(mcMetaFile)) {
			// Windows-authored packs ship tex.png.MCMETA; inside a zip or on a
			// case-sensitive file system the exact lowercase sidecar name misses
			// and its blur/clamp filtering is silently lost. The stem stays
			// exact, the canonical lowercase spelling above wins when both
			// ship, and only absence falls through - a present but unreadable
			// lowercase file still keeps the defaults below.
			Path fileName = mcMetaFile.getFileName();
			if (fileName != null && fileName.toString().endsWith(".mcmeta")) {
				String upperName = fileName.toString().substring(0,
						fileName.toString().length() - ".mcmeta".length()) + ".MCMETA";
				Path parent = mcMetaFile.getParent();
				Path upper = parent == null ? Path.of(upperName) : parent.resolve(upperName);
				if (Files.exists(upper)) {
					mcMetaFile = upper;
					if (displayPath.endsWith(".mcmeta")) {
						displayPath = displayPath.substring(0,
								displayPath.length() - ".mcmeta".length()) + ".MCMETA";
					}
				}
			}
		}
		if (Files.exists(mcMetaFile)) {
			try {
				JsonObject meta = loadMcMeta(mcMetaFile);
				JsonElement texture = meta == null ? null : meta.get("texture");
				if (texture != null && texture.isJsonObject()) {
					blur = booleanOr(texture.getAsJsonObject().get("blur"), blur);
					clamp = booleanOr(texture.getAsJsonObject().get("clamp"), clamp);
				}
			} catch (IOException | RuntimeException e) {
				ShaderLogger.LOGGER.error("Unable to read the custom texture mcmeta at " + displayPath + ", ignoring: " + e);
			}
		}
		return new TextureFilteringData(blur, clamp);
	}

	private static boolean booleanOr(JsonElement value, boolean fallback) {
		if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
			return value.getAsBoolean();
		}
		return fallback;
	}

	private static JsonObject loadMcMeta(Path mcMetaPath) throws IOException, JsonParseException {
		String text = readMcMetaText(mcMetaPath);
		guardMcMetaDepth(text);
		return GSON.getAdapter(JsonObject.class).read(new JsonReader(new StringReader(text)));
	}

	private static String readMcMetaText(Path mcMetaPath) throws IOException {
		byte[] bytes;
		try (InputStream in = Files.newInputStream(mcMetaPath)) {
			bytes = in.readNBytes(MAX_MCMETA_BYTES + 1);
		}
		if (bytes.length > MAX_MCMETA_BYTES) {
			throw new IOException("mcmeta is over " + MAX_MCMETA_BYTES + " bytes");
		}
		return new String(bytes, StandardCharsets.UTF_8);
	}

	/**
	 * Rejects documents nested deeper than {@link #MAX_MCMETA_DEPTH} before the tree parse runs.
	 * Gson builds the tree by recursing once per container level, and the Gson the game ships
	 * predates JsonReader's own nesting limit, so deep input used to escape
	 * {@link #readMcMetaFiltering}'s catch as a StackOverflowError and abort the whole pack.
	 * A streaming token walk is iterative, so this scan cannot overflow the stack itself.
	 */
	private static void guardMcMetaDepth(String text) throws IOException {
		JsonReader reader = new JsonReader(new StringReader(text));
		reader.setLenient(true);
		int depth = 0;
		while (true) {
			switch (reader.peek()) {
				case END_DOCUMENT -> {
					return;
				}
				case BEGIN_OBJECT -> { reader.beginObject(); depth++; }
				case BEGIN_ARRAY -> { reader.beginArray(); depth++; }
				case END_OBJECT -> { reader.endObject(); depth--; }
				case END_ARRAY -> { reader.endArray(); depth--; }
				case NAME -> reader.nextName();
				default -> reader.skipValue();
			}
			if (depth > MAX_MCMETA_DEPTH) {
				throw new JsonParseException("mcmeta nests deeper than " + MAX_MCMETA_DEPTH + " levels");
			}
		}
	}

	/**
	 * The fallback case spellings of a fixed {@code <stem>.properties}
	 * name in precedence order after the exact name: uppercase
	 * extension, uppercase stem, both uppercase. A name without the
	 * extension has no fallback. Built only once the exact name has
	 * missed, so the usual exact hit cuts no stem copy, upper-cases
	 * nothing, and builds no spelling list it never reads.
	 */
	// Package-private pure seat so the contract test judges the
	// fallback order without a pack.
	static List<String> propertiesFallbackSpellings(String name) {
		if (!name.endsWith(".properties")) {
			return List.of();
		}
		String stem = name.substring(0, name.length() - ".properties".length());
		String upperStem = stem.toUpperCase(Locale.ROOT);
		return List.of(stem + ".PROPERTIES", upperStem + ".properties",
				upperStem + ".PROPERTIES");
	}

	static String readProperties(Path shaderPath, String name) {
		try {
			// Property files should be encoded in ISO_8859_1.
			// Windows-authored packs ship SHADERS.properties or
			// shaders.PROPERTIES; inside a zip or on a case-sensitive file
			// system the exact lowercase name misses and the file is
			// silently dead. Fall back through the other case spellings,
			// an exact stem outranking an exact extension (so
			// shaders.PROPERTIES beats SHADERS.properties), so the
			// canonical lowercase spelling wins when several ship. Only
			// absence falls through - a present but unreadable file still
			// errors below.
			byte[] bytes = null;
			NoSuchFileException missing = null;
			String candidate = name;
			List<String> fallbacks = null;
			int fallbackIndex = 0;
			while (true) {
				try {
					bytes = Files.readAllBytes(shaderPath.resolve(candidate));
					break;
				} catch (NoSuchFileException e) {
					missing = e;
					if (fallbacks == null) {
						fallbacks = propertiesFallbackSpellings(name);
					}
					if (fallbackIndex >= fallbacks.size()) {
						break;
					}
					candidate = fallbacks.get(fallbackIndex++);
				}
			}
			if (bytes == null) {
				throw missing;
			}
			// An editor that saves UTF-8 with a signature puts EF BB BF first; read as ISO_8859_1
			// those are three stray characters glued to the first key, so BOM+clouds=off set a key
			// named "\u00ef\u00bb\u00bfclouds" and BOM+#ifdef was no longer a directive.
			int skip = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
					&& (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
			return new String(bytes, skip, bytes.length - skip, StandardCharsets.ISO_8859_1);
		} catch (NoSuchFileException e) {
			ShaderLogger.LOGGER.debug("An " + name + " file was not found in the current shaderpack");

			return null;
		} catch (IOException e) {
			ShaderLogger.LOGGER.error("An IOException occurred reading " + name + " from the current shaderpack", e);

			return null;
		}
	}

	/**
	 * Evicts the least recently used non-pinned dimension from the cache if it exceeds the size limit.
	 * Pinned dimensions (Overworld, Nether, The End) are never evicted.
	 * The LinkedHashMap maintains access order, so oldest entries are at the front.
	 */
	private void evictOldDimensions() {
		Set<String> pinnedFolders = resolvePinnedDimensionFolders(dimensionMap, foldersWithShaderFiles);

		// If cache is disabled, evict everything except pinned folders
		if (MAX_DIMENSION_CACHE == 0) {
			dimensionProgramSets.entrySet().removeIf(e -> !pinnedFolders.contains(e.getKey()));
			return;
		}

		long nonPinnedCount = dimensionProgramSets.entrySet().stream()
			.filter(e -> !pinnedFolders.contains(e.getKey()))
			.count();

		int maxNonPinned = Math.max(0, MAX_DIMENSION_CACHE - PINNED_DIMENSIONS.size());

		while (nonPinnedCount > maxNonPinned) {
			if (!hasLoggedCacheLimitReached) {
				ShaderLogger.LOGGER.info("Dimension shader cache limit reached (max {} total: {} vanilla + {} modded). Now evicting least recently used dimensions.",
					MAX_DIMENSION_CACHE, PINNED_DIMENSIONS.size(), maxNonPinned);
				hasLoggedCacheLimitReached = true;
			}

			String toEvict = null;
			for (Map.Entry<String, ProgramSet> entry : dimensionProgramSets.entrySet()) {
				if (!pinnedFolders.contains(entry.getKey())) {
					toEvict = entry.getKey();
					break;
				}
			}

			if (toEvict != null) {
				dimensionProgramSets.remove(toEvict);
				nonPinnedCount--;
			} else {
				// Shouldn't happen, but break to avoid infinite loop
				break;
			}
		}
	}

    /**
     * Gets or creates the appropriate ProgramSet for the given dimension.
     *
     * Resolution order:
     *
     *   Exact match in dimension.properties (dimension.<folder> = dimensionName)
     *   Wildcard match (dimension.<folder> = *)
     *   Legacy world{ID} folder (e.g., world0, world-1)
     *   world0 for legacy packs without dimension.properties
     *   Fallback to base ProgramSet
     *
     *
     * ProgramSets are lazily created and cached. When cache exceeds limit,
     * least recently used non-vanilla dimensions are evicted.
     *
     * @param dimensionName The canonical dimension key returned by Iris
     * @return The ProgramSet for this dimension, or base ProgramSet if no override exists
     */
    public ProgramSet getProgramSet(String dimensionName) {
		int dimensionId = inferDimensionId(dimensionName);
		String canonicalDimension = DimensionId.canonicalize(dimensionName, dimensionId);

		String folderName = resolveDimensionFolder(
			dimensionMap,
			foldersWithShaderFiles,
			legacyDefaultFolder,
			canonicalDimension,
			dimensionId
		);

		if (folderName != null && foldersWithShaderFiles.contains(folderName)) {
			final ProgramSet programSet = getFolderProgramSet(folderName);

			if (programSet != null) {
				return programSet;
			}
		}

		// Warn if dimension.properties exists but this dimension has no mapping and no wildcard
		if (mappedByDimensionProperties && !dimensionMap.containsKey(canonicalDimension) && !dimensionMap.containsKey("*")) {
			ShaderLogger.LOGGER.warn("Dimension '{}' has no shader mapping in dimension.properties and no wildcard (*) fallback is defined. " +
					"Falling back to base shaders. Consider adding 'dimension.<folder>={}' or 'dimension.<folder>=*' to dimension.properties",
					canonicalDimension, canonicalDimension);
		}

		// NB: If a dimension overrides directory is present, none of the files from the parent directory are "merged"
		//     into the override. Rather, we act as if the overrides directory contains a completely different set of
		//     shader programs unrelated to that of the base shader pack.
		//
		//     This makes sense because if base defined a composite pass and the override didn't, it would make it
		//     impossible to "un-define" the composite pass. It also removes a lot of complexity related to "merging"
		//     program sets. At the same time, this might be desired behavior by shader pack authors. It could make
		//     sense to bring it back as a configurable option, and have a more maintainable set of code backing it.

		return base;
	}

	/**
	 * The shader folder a dimension resolves to, or null when it renders the base shaders.
	 */
	@Nullable
	public String folderForDimension(String dimensionName) {
		final int dimensionId = inferDimensionId(dimensionName);
		final String canonicalDimension = DimensionId.canonicalize(dimensionName, dimensionId);
		final String folderName = resolveDimensionFolder(dimensionMap, foldersWithShaderFiles, legacyDefaultFolder, canonicalDimension, dimensionId);
		return folderName != null && foldersWithShaderFiles.contains(folderName) ? folderName : null;
	}

	/**
	 * Creates or returns the cached ProgramSet for a dimension folder.
	 */
	@Nullable
	private ProgramSet getFolderProgramSet(String folderName) {
		ProgramSet programSet = dimensionProgramSets.get(folderName);

		if (programSet == null) {
			// Create ProgramSet on-demand for dimension folder
			try {
				final AbsolutePackPath directory = AbsolutePackPath.fromAbsolutePath("/" + folderName);
				programSet = new ProgramSet(directory, preprocessInParallel(directory), shaderProperties, this);
				dimensionProgramSets.put(folderName, programSet);

				evictOldDimensions();
			} catch (Exception e) {
				ShaderLogger.LOGGER.error("Failed to create ProgramSet for dimension folder '{}', falling back to base", folderName, e);
				programSet = null;
			}
		}

		return programSet;
	}

	/**
	 * Resolves one shader folder for the precompile screen; a null folder means the pack base, which only
	 * exists when some dimension can still fall back to it.
	 */
	@Nullable
	public ProgramSet getProgramSetForFolder(@Nullable String folder) {
		if (folder == null) {
			return canFallBackToBase(dimensionMap, foldersWithShaderFiles, legacyDefaultFolder) ? base : null;
		}
		return getFolderProgramSet(folder);
	}

	/**
	 * Every ProgramSet a full compile has to cover, keyed by folder name in sorted order; the base shaders are
	 * under the null key and are only included when some dimension can still fall back to them.
	 */
	public Map<String, ProgramSet> getEveryProgramSet() {
		final Map<String, ProgramSet> sets = new LinkedHashMap<>();
		for (String folderName : new TreeSet<>(foldersWithShaderFiles)) {
			final ProgramSet programSet = getFolderProgramSet(folderName);
			if (programSet != null) sets.put(folderName, programSet);
		}
		if (canFallBackToBase(dimensionMap, foldersWithShaderFiles, legacyDefaultFolder)) {
			sets.put(null, base);
		}
		return sets;
	}

	/**
	 * @return whether some dimension resolves to no folder of its own and therefore renders the base shaders
	 */
	static boolean canFallBackToBase(Map<String, String> dimensionMap, Set<String> foldersWithShaderFiles, String legacyDefaultFolder) {
		for (String folderName : dimensionMap.values()) {
			if (!foldersWithShaderFiles.contains(folderName)) return true;
		}
		// A dimension that is named nowhere and has no world<id> folder of its own
		return resolveDimensionFolder(dimensionMap, foldersWithShaderFiles, legacyDefaultFolder, "\0", UNKNOWN_DIMENSION_ID) == null;
	}

	/**
	 * The actual spelling of a legacy {@code world<id>} folder among the folders present, or
	 * null when none matches. The canonical lowercase spelling wins when both ship; among
	 * non-canonical spellings ({@code WORLD0}, {@code World0}) the lexicographically first
	 * wins so the pick never depends on directory-listing order.
	 */
	@Nullable
	static String legacyFolderSpelling(Set<String> availableFolders, String canonicalFolder) {
		if (availableFolders.contains(canonicalFolder)) {
			return canonicalFolder;
		}
		// Plain scan: the stream pipeline allocated its stages on
		// every dimension-folder resolve just to walk the folder set
		// once and keep the lexicographically first match.
		String first = null;
		for (String folder : availableFolders) {
			if (canonicalFolder.equalsIgnoreCase(folder)
					&& (first == null || folder.compareTo(first) < 0)) {
				first = folder;
			}
		}
		return first;
	}

	/**
	 * Resolves a dimension folder without loading shader sources or touching OpenGL state.
	 */
	@Nullable
	static String resolveDimensionFolder(Map<String, String> mappings, Set<String> availableFolders,
									 String dimensionName, int dimensionId) {
		return resolveDimensionFolder(mappings, availableFolders, null, dimensionName, dimensionId);
	}

	@Nullable
	static String resolveDimensionFolder(Map<String, String> mappings, Set<String> availableFolders,
									 String legacyDefaultFolder, String dimensionName, int dimensionId) {
		String canonicalDimension = DimensionId.canonicalize(dimensionName, dimensionId);
		String folderName = mappings.get(canonicalDimension);

		if (folderName == null) {
			folderName = mappings.get("*");
		}

		if (folderName == null) {
			String legacyFolder = legacyFolderSpelling(availableFolders, "world" + dimensionId);
			folderName = legacyFolder != null ? legacyFolder : legacyDefaultFolder;
		}

		return folderName != null && availableFolders.contains(folderName) ? folderName : null;
	}

	/**
	 * Wraps the pack source provider so every program of one folder is preprocessed before the folder is read.
	 *
	 * <p>Reading a folder's programs is independent work: include expansion, the shader pack workarounds and jcpp
	 * all run per file. Doing it on the worker pool keeps a folder load from serializing them on the thread that
	 * creates the {@link ProgramSet}. Only successful results are remembered; a program that fails or is disabled
	 * falls through to the shared provider, so the error surfaces at the same point it would without this pass.
	 */
	private Function<AbsolutePackPath, String> preprocessInParallel(AbsolutePackPath directory) {
		final String directoryPath = directory.getPathString();
		final String prefix = directoryPath.endsWith("/") ? directoryPath : directoryPath + "/";
		final List<AbsolutePackPath> files = new ArrayList<>();
		final List<Supplier<String>> tasks = new ArrayList<>();

		for (AbsolutePackPath file : sourceFiles) {
			final String path = file.getPathString();

			// Only the programs of this folder; includes live in other folders and are reached through the cache.
			if (path.startsWith(prefix) && path.indexOf('/', prefix.length()) < 0) {
				files.add(file);
				tasks.add(() -> {
					try {
						return sourceProvider.apply(file);
					} catch (RuntimeException e) {
						// Leave the program to the shared provider so its failure is raised where it is read.
						ShaderLogger.LOGGER.debug("Deferring preprocessing of {} to its reader", file.getPathString(), e);
						return null;
					}
				});
			}
		}

		final List<String> sources = invokeAllTasks(tasks);
		final Map<AbsolutePackPath, String> preprocessed = new HashMap<>();

		for (int i = 0; i < files.size(); i++) {
			final String source = sources.get(i);
			if (source != null) {
				preprocessed.put(files.get(i), source);
			}
		}

		return path -> preprocessed.containsKey(path) ? preprocessed.get(path) : sourceProvider.apply(path);
	}

	/**
	 * Resolves every vanilla dimension through the production folder-selection rules for cache pinning.
	 */
	static Set<String> resolvePinnedDimensionFolders(Map<String, String> mappings, Set<String> availableFolders) {
		Set<String> pinnedFolders = new HashSet<>();

		for (DimensionId dimension : DimensionId.values()) {
			String folderName = resolveDimensionFolder(
				mappings,
				availableFolders,
				dimension.getCanonicalId(),
				dimension.getNumericId()
			);
			if (folderName != null) {
				pinnedFolders.add(folderName);
			}
		}

		return pinnedFolders;
	}

    public Optional<CustomTextureData> getCustomNoiseTexture() {
		return Optional.ofNullable(customNoiseTexture);
	}

	public Set<FeatureFlags> getActiveFeatures() {
		return activeFeatures;
	}

	public boolean hasFeature(FeatureFlags feature) {
		return activeFeatures.contains(feature);
	}

	/**
	 * Numeric dimension ID for a name whose numeric ID is not known. The legacy folder built
	 * from it ("world" + ID) can never name a real folder, so an unknown dimension falls
	 * through to the legacy default / base shaders instead of claiming a vanilla folder.
	 * {@link #canFallBackToBase} probes with the same value.
	 */
	private static final int UNKNOWN_DIMENSION_ID = Integer.MIN_VALUE;

	/**
	 * The numeric ID a dimension name carries into the legacy {@code world<id>} folder fallback.
	 *
	 * <p>The ID is a pure function of the name's canonical key: only a name that canonicalizes
	 * to a vanilla dimension (whole-name exact match, see {@link DimensionId#fromName}) gets
	 * that dimension's numeric ID, so the numeric channel can never disagree with the
	 * dimension.properties lookup, which keys on the same canonical form. Any other name is a
	 * custom dimension whose numeric ID cannot be derived from its name, so it gets
	 * {@link #UNKNOWN_DIMENSION_ID}. (Substring matching here previously let names merely
	 * containing "end" or "nether" — e.g. "legend" — resolve to the End's or the Nether's
	 * legacy folder.)
	 */
	private static int inferDimensionId(String dimensionName) {
		// ASCII blank only: String.isBlank also reads Unicode whitespace and
		// FS-GS-RS-US as blank, so a control-only or em-space-only custom
		// dimension name would claim the overworld id (and its world0 legacy
		// folder) instead of UNKNOWN_DIMENSION_ID like every other custom name.
		if (dimensionName == null || isAsciiBlank(dimensionName)) {
			return 0;
		}
		return DimensionId.fromName(dimensionName)
			.map(DimensionId::getNumericId)
			.orElse(UNKNOWN_DIMENSION_ID);
	}

	private static boolean isAsciiBlank(String value) {
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c != ' ' && c != '\t' && c != '\r' && c != '\n' && c != 0x0B && c != '\f') {
				return false;
			}
		}
		return true;
	}

    private static <T> List<T> invokeAllTasks(List<Supplier<T>> tasks) {
        List<CompletableFuture<T>> futures = new ArrayList<>(tasks.size());
        for (Supplier<T> task : tasks) {
            futures.add(CompletableFuture.supplyAsync(task));
        }
        List<T> results = new ArrayList<>(tasks.size());
        for (CompletableFuture<T> future : futures) {
            results.add(future.join());
        }
        return results;
    }
}
