package org.soutalab.facet.shader.shaderpack;

import org.soutalab.facet.shader.model.GlBlendState;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2BooleanMap;
import it.unimi.dsi.fastutil.objects.Object2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import org.soutalab.facet.shader.model.ShaderStorageInfo;
import org.soutalab.facet.shader.model.ViewportData;
import org.soutalab.facet.shader.model.ImageInformation;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;
import org.soutalab.facet.shader.model.TextureDefinition;
import org.soutalab.facet.shader.model.TextureType;
import lombok.Getter;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.model.AlphaTest;
import org.soutalab.facet.shader.model.AlphaTestFunction;
import org.soutalab.facet.shader.model.AlphaTestOverride;
import org.soutalab.facet.shader.model.BlendModeFunction;
import org.soutalab.facet.shader.model.BlendModeOverride;
import org.soutalab.facet.shader.model.BufferBlendInformation;
import org.soutalab.facet.shader.model.BufferBlendingSupport;
import org.soutalab.facet.shader.model.TextureScaleOverride;
import org.soutalab.facet.shader.model.Tri;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.shader.shaderpack.preprocessor.PropertiesPreprocessor;
import org.soutalab.facet.shader.shaderpack.texture.TextureStage;
import org.soutalab.facet.shader.uniforms.custom.CustomUniforms;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The parsed representation of the shaders.properties file. This class is not meant to be stored permanently, rather
 * it merely exists as an intermediate step until we build up PackDirectives and ProgramDirectives objects from the
 * values in here & the values parsed from shader source code.
 */
public class ShaderProperties {
	@Getter private final CustomUniforms.Builder customUniforms = new CustomUniforms.Builder();
	@Getter private CloudSetting cloudSetting = CloudSetting.DEFAULT;
	@Getter private CloudSetting dhCloudSetting = CloudSetting.DEFAULT;
	@Getter private OptionalBoolean oldHandLight = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean dynamicHandLight = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean supportsColorCorrection = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean oldLighting = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean shadowTerrain = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean shadowTranslucent = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean shadowEntities = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean shadowPlayer = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean shadowBlockEntities = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean shadowLightBlockEntities = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean underwaterOverlay = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean sun = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean moon = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean stars = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean sky = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean weather = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean weatherParticles = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean vignette = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean backFaceSolid = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean backFaceCutout = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean backFaceCutoutMipped = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean backFaceTranslucent = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean rainDepth = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean concurrentCompute = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean beaconBeamDepth = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean separateAo = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean voxelizeLightBlocks = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean separateEntityDraws = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean frustumCulling = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean occlusionCulling = OptionalBoolean.DEFAULT;
	@Getter private boolean shadowSafeZoneRequested = false;
	@Getter private OptionalBoolean shadowEnabled = OptionalBoolean.DEFAULT;
	@Getter private OptionalBoolean dhShadowEnabled = OptionalBoolean.DEFAULT;
	private Optional<ParticleRenderingSettings> particleRenderingSettings = Optional.empty();
	@Getter private OptionalBoolean prepareBeforeShadow = OptionalBoolean.DEFAULT;
	@Getter private List<String> sliderOptions = new ArrayList<>();
	// Set twin for the per-element membership test in OptionMenuOptionElement:
	// a contains on the list is a linear scan per menu option placed.
	private Set<String> sliderOptionSet = Collections.emptySet();
	@Getter private final Map<String, List<String>> profiles = new LinkedHashMap<>();
    @Getter private final Map<String, List<String>> profiles2 = new LinkedHashMap<>();
	private List<String> mainScreenOptions = null;
	@Getter private final Map<String, List<String>> subScreenOptions = new HashMap<>();
	private Integer mainScreenColumnCount = null;
	@Getter private final Map<String, Integer> subScreenColumnCount = new HashMap<>();
	@Getter private int fallbackTex = 0;
	// TODO: private Map<String, String> optifineVersionRequirements;
	// TODO: Parse custom uniforms / variables
	@Getter private final Object2ObjectMap<String, AlphaTestOverride> alphaTestOverrides = new Object2ObjectOpenHashMap<>();
	@Getter private final Object2ObjectMap<String, ViewportData> viewportScaleOverrides = new Object2ObjectOpenHashMap<>();
	@Getter private final Object2ObjectMap<String, TextureScaleOverride> textureScaleOverrides = new Object2ObjectOpenHashMap<>();
	@Getter private final Object2ObjectMap<String, BlendModeOverride> blendModeOverrides = new Object2ObjectOpenHashMap<>();
	@Getter private final Object2ObjectMap<String, IndirectPointer> indirectPointers = new Object2ObjectOpenHashMap<>();
	@Getter private final Object2ObjectMap<String, ArrayList<BufferBlendInformation>> bufferBlendOverrides = new Object2ObjectOpenHashMap<>();
	@Getter private final EnumMap<TextureStage, Object2ObjectMap<String, TextureDefinition>> customTextures = new EnumMap<>(TextureStage.class);
	@Getter private final Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> customTexturePatching = new Object2ObjectOpenHashMap<>();
	@Getter private final Object2ObjectMap<String, Object2BooleanMap<String>> explicitFlips = new Object2ObjectOpenHashMap<>();
	private String noiseTexturePath = null;
	@Getter private Object2ObjectMap<String, String> conditionallyEnabledPrograms = new Object2ObjectOpenHashMap<>();
	@Getter private List<String> requiredFeatureFlags = new ArrayList<>();
	@Getter private List<String> optionalFeatureFlags = new ArrayList<>();
	@Getter private final Object2ObjectMap<String, ImageInformation> customImages = new Object2ObjectOpenHashMap<>();
	@Getter private final Int2ObjectMap<ShaderStorageInfo> bufferObjects = new Int2ObjectOpenHashMap<>();
	// Insertion-ordered so "the first N" is a defined set: ShaderPack loads
	// these in directive order under its aggregate byte cap.
	@Getter private final Object2ObjectMap<String, TextureDefinition> irisCustomTextures = new Object2ObjectLinkedOpenHashMap<>();

	// Every texture.<stage>.<name> / customTexture.<name> directive ends up
	// as one retained texture copy per sampler in ShaderPack, so an
	// unbounded count is an unbounded retention vector (10k directives over
	// a 1 MiB PNG retain ~10 GiB). Cap the accepted count at a value far
	// past what real packs declare, warn once, and keep the first entries
	// in file order. The byte-side aggregate cap lives in ShaderPack where
	// the sizes are known.
	static final int MAX_CUSTOM_TEXTURES = 1024;
	// screen.columns / screen.<name>.columns: the format gives no upper
	// bound (examples are 2 and 3, matching the 2/3 absent-value default in
	// OptionMenuElementScreen), so this is not a spec limit. It only
	// refuses counts no option-menu layout can use: non-positive values,
	// and absurd magnitudes over 64 (more than twenty times the default
	// maximum - a typo or overflow, not a layout choice). Refused counts
	// drop that one directive with a named warning, leaving the screen on
	// its default; 1..64 land unchanged.
	static final int MAX_SCREEN_COLUMNS = 64;
	private int customTextureCount;
	private boolean customTextureLimitWarned;
	private int customTexAmount;
	private final Set<String> handledKeys = new HashSet<>();
	@Getter private final List<String> unknownKeys = new ArrayList<>();
	@Getter private final List<String> inertDirectives = new ArrayList<>();

	private ShaderProperties() {
		// empty
	}

	// TODO: Is there a better solution than having ShaderPack pass a root path to ShaderProperties to be able to read textures?
	public ShaderProperties(String contents, ShaderPackOptions shaderPackOptions, Iterable<StringPair> environmentDefines,
							BufferBlendingSupport bufferBlendingSupport) {
        final String preprocessedContents = PropertiesPreprocessor.preprocessSource(contents, shaderPackOptions, environmentDefines);

		String dumpDir = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.shader.dumpPropertiesDir");
		if (dumpDir != null && !dumpDir.isEmpty()) {
			try {
				java.nio.file.Path dir = java.nio.file.Paths.get(dumpDir);
				Files.createDirectories(dir);
				Files.write(dir.resolve("preprocessed.properties"), preprocessedContents.getBytes(StandardCharsets.UTF_8));
				Files.write(dir.resolve("original.properties"), contents.getBytes(StandardCharsets.UTF_8));
			} catch (IOException e) {
				ShaderLogger.LOGGER.warn("Failed to dump preprocessed properties", e);
			}
		}

        final Properties preprocessed = new OrderBackedProperties();
        final Properties original = new OrderBackedProperties();
		// Properties.load throws IllegalArgumentException for a malformed \\uXXXX escape (a Windows
		// path such as textures\\users\\lut.png reads as one). That used to escape the constructor
		// and abort the whole pack load, and the shared try also skipped the original load. Each
		// load is guarded on its own and keeps whatever entries were read before the bad line.
		loadProperties(preprocessed, preprocessedContents);
		loadProperties(original, contents);

		preprocessed.forEach((keyObject, valueObject) -> {
            final String key = (String) keyObject;
            final String value = (String) valueObject;

			if (isKnownKey(key, "texture.noise")) {
				handledKeys.add(key);
				noiseTexturePath = value;
				return;
			}

			if (isKnownKey(key, "clouds")) {
				handledKeys.add(key);
				String token = singleToken(value);
				if ("off".equals(token)) {
					cloudSetting = CloudSetting.OFF;
				} else if ("fast".equals(token)) {
					cloudSetting = CloudSetting.FAST;
				} else if ("fancy".equals(token)) {
					cloudSetting = CloudSetting.FANCY;
				} else {
					ShaderLogger.LOGGER.error("Unrecognized clouds setting: " + value);
				}

				if (dhCloudSetting == CloudSetting.DEFAULT) {
					dhCloudSetting = cloudSetting;
				}
			}

			if (isKnownKey(key, "dhClouds")) {
				handledKeys.add(key);
				String token = singleToken(value);
				if ("off".equals(token)) {
					dhCloudSetting = CloudSetting.OFF;
				} else if ("on".equals(token) || "fancy".equals(token)) {
					dhCloudSetting = CloudSetting.FANCY;
				} else {
					ShaderLogger.LOGGER.error("Unrecognized DH clouds setting (need off, on): " + value);
				}
			}

			if (isKnownKey(key, "shadow.culling")) {
				handledKeys.add(key);
				String token = singleToken(value);
				if ("false".equals(token)) {
					shadowSafeZoneRequested = true;
				} else if ("true".equals(token)) {
					shadowSafeZoneRequested = false;
				} else if ("reversed".equals(token) || "safe_zone".equals(token)) {
					shadowSafeZoneRequested = true;
				} else {
					ShaderLogger.LOGGER.error("Unrecognized shadow culling setting: " + value);
				}
			}

			handleBooleanDirective(key, value, "oldHandLight", bool -> oldHandLight = bool);
			handleBooleanDirective(key, value, "dynamicHandLight", bool -> dynamicHandLight = bool);
			handleBooleanDirective(key, value, "oldLighting", bool -> oldLighting = bool);
			handleBooleanDirective(key, value, "shadowTerrain", bool -> shadowTerrain = bool);
			handleBooleanDirective(key, value, "shadowTranslucent", bool -> shadowTranslucent = bool);
			handleBooleanDirective(key, value, "shadowEntities", bool -> shadowEntities = bool);
			handleBooleanDirective(key, value, "shadowPlayer", bool -> shadowPlayer = bool);
			handleBooleanDirective(key, value, "shadowBlockEntities", bool -> shadowBlockEntities = bool);
			handleBooleanDirective(key, value, "shadowLightBlockEntities", bool -> shadowLightBlockEntities = bool);
			handleBooleanDirective(key, value, "underwaterOverlay", bool -> underwaterOverlay = bool);
			handleBooleanDirective(key, value, "sun", bool -> sun = bool);
			handleBooleanDirective(key, value, "moon", bool -> moon = bool);
			handleBooleanDirective(key, value, "stars", bool -> stars = bool);
			handleBooleanDirective(key, value, "sky", bool -> sky = bool);
			handleBooleanDirective(key, value, "vignette", bool -> vignette = bool);
			handleBooleanDirective(key, value, "backFace.solid", bool -> backFaceSolid = bool);
			handleBooleanDirective(key, value, "backFace.cutout", bool -> backFaceCutout = bool);
			handleBooleanDirective(key, value, "backFace.cutoutMipped", bool -> backFaceCutoutMipped = bool);
			handleBooleanDirective(key, value, "backFace.translucent", bool -> backFaceTranslucent = bool);
			handleBooleanDirective(key, value, "rain.depth", bool -> rainDepth = bool);
			handleBooleanDirective(key, value, "allowConcurrentCompute", bool -> concurrentCompute = bool);
			handleBooleanDirective(key, value, "beacon.beam.depth", bool -> beaconBeamDepth = bool);
			handleBooleanDirective(key, value, "separateAo", bool -> separateAo = bool);
			handleBooleanDirective(key, value, "voxelizeLightBlocks", bool -> voxelizeLightBlocks = bool);
			handleBooleanDirective(key, value, "separateEntityDraws", bool -> separateEntityDraws = bool);
			handleBooleanDirective(key, value, "frustum.culling", bool -> frustumCulling = bool);
			handleBooleanDirective(key, value, "occlusion.culling", bool -> occlusionCulling = bool);
			handleBooleanDirective(key, value, "shadow.enabled", bool -> shadowEnabled = bool);
			handleBooleanDirective(key, value, "dhShadow.enabled", bool -> dhShadowEnabled = bool);
			handleBooleanDirective(key, value, "particles.before.deferred", bool -> {
				if (bool.orElse(false) && particleRenderingSettings.isEmpty()) {
					particleRenderingSettings = Optional.of(ParticleRenderingSettings.BEFORE);
				}
			});
			handleBooleanDirective(key, value, "prepareBeforeShadow", bool -> prepareBeforeShadow = bool);
			handleBooleanDirective(key, value, "supportsColorCorrection", bool -> supportsColorCorrection = bool);
			handleIntDirective(key, value, "fallbackTex", val -> fallbackTex = val);

			if (isKnownKey(key, "weather")) {
				handledKeys.add(key);
				// Same boolean grammar as every sibling toggle
				// (handleBooleanDirective): true/1 and false/0 land, a
				// garbled token warns and leaves that toggle at its
				// default instead of silently turning the weather (or
				// its particles) off.
				String[] parts = value.strip().split("\\s+");
				OptionalBoolean parsedWeather = parseBooleanToken(key, parts[0]);
				if (parsedWeather != null) {
					weather = parsedWeather;
				}
				if (parts.length > 1) {
					OptionalBoolean parsedParticles = parseBooleanToken(key, parts[1]);
					if (parsedParticles != null) {
						weatherParticles = parsedParticles;
					}
				}
				if (parts.length > 2) {
					ShaderLogger.LOGGER.warn("Unexpected extra values for boolean key " + key + " in shaders.properties: got " + value + ", but expected weather and optionally weatherParticles");
				}
			}

			if (isKnownKey(key, "particles.ordering")) {
				handledKeys.add(key);
				Optional<ParticleRenderingSettings> settings = ParticleRenderingSettings.fromString(value.trim().toUpperCase(Locale.ROOT));
				if (settings.isPresent()) {
					particleRenderingSettings = settings;
				} else {
					ShaderLogger.LOGGER.error("Dropping particles.ordering directive with unknown value: " + value);
				}
			}

			// TODO: Min optifine versions, shader options layout / appearance / profiles
			// TODO: Custom uniforms

			handlePassDirective("scale.", key, value, pass -> {
				float scale, offsetX = 0.0f, offsetY = 0.0f;
				String[] parts = value.strip().split("\\s+");

				// The grammar is "scale" or "scale offsetX offsetY", each 0.0 to 1.0.
				// Any other token count used to apply the first three and ignore the
				// rest, and NaN or an out-of-range value was stored unchecked.
				if (parts.length != 1 && parts.length != 3) {
					ShaderLogger.LOGGER.error("Unable to parse scale directive for " + pass
							+ ": expected 1 or 3 values, got " + parts.length + ": " + value);
					return;
				}

				try {
					scale = Float.parseFloat(parts[0]);

					if (parts.length == 3) {
						offsetX = Float.parseFloat(parts[1]);
						offsetY = Float.parseFloat(parts[2]);
					}
				} catch (NumberFormatException e) {
					ShaderLogger.LOGGER.error("Unable to parse scale directive for " + pass + ": " + value, e);
					return;
				}

				if (!inUnitRange(scale) || !inUnitRange(offsetX) || !inUnitRange(offsetY)) {
					ShaderLogger.LOGGER.error("Unable to use scale directive for " + pass
							+ ": values must be finite and between 0.0 and 1.0: " + value);
					return;
				}

				viewportScaleOverrides.put(pass, new ViewportData(scale, offsetX, offsetY));
			});

			handlePassDirective("size.buffer.", key, value, pass -> {
                final String[] parts = value.strip().split("\\s+");

				if (parts.length != 2) {
					ShaderLogger.LOGGER.error("Unable to parse size.buffer directive for " + pass + ": " + value);
					return;
				}

				try {
					textureScaleOverrides.put(pass, new TextureScaleOverride(parts[0], parts[1]));
				} catch (IllegalArgumentException e) {
					ShaderLogger.LOGGER.error("Unable to parse size.buffer directive for " + pass + ": " + value, e);
				}
			});

			handlePassDirective("alphaTest.", key, value, pass -> {
				String token = singleToken(value);
				if ("off".equals(token) || "false".equals(token)) {
					alphaTestOverrides.put(pass, AlphaTestOverride.OFF);
					return;
				}

                final String[] parts = value.strip().split("\\s+");

				// Exactly "<function> <reference>", like the neighbouring
				// scale./size.buffer./blend. handlers refuse any other token
				// count. Extra tokens used to warn and then apply the first
				// two anyway.
				if (parts.length != 2) {
					ShaderLogger.LOGGER.error("Invalid alpha test directive for " + pass
							+ ": expected 2 values, got " + parts.length + ": " + value);
					return;
				}

                final Optional<AlphaTestFunction> function = AlphaTestFunction.fromString(parts[0]);

				if (!function.isPresent()) {
					ShaderLogger.LOGGER.error("Unable to parse alpha test directive for " + pass + ", unknown alpha test function " + parts[0] + ": " + value);
					return;
				}

                final float reference;

				try {
					reference = Float.parseFloat(parts[1]);
				} catch (NumberFormatException e) {
					ShaderLogger.LOGGER.error("Unable to parse alpha test directive for " + pass + ": " + value, e);
					return;
				}

				// parseFloat accepts NaN/Infinity (and overflow such as 1e999
				// becomes Infinity); a non-finite threshold baked into the
				// program discards or keeps every fragment. Finite values
				// outside 0..1 stay accepted, as before.
				if (!Float.isFinite(reference)) {
					ShaderLogger.LOGGER.error("Unable to use alpha test directive for " + pass
							+ ": reference must be finite: " + value);
					return;
				}

				alphaTestOverrides.put(pass, new AlphaTestOverride(new AlphaTest(function.get(), reference)));
			});

			handlePassDirective("blend.", key, value, true, pass -> {
				if (BufferBlendDirective.isPerBufferKey(key)) {

					if (!bufferBlendingSupport.isSupported()) {
						ShaderLogger.LOGGER.warn("Per-buffer blending directive '{}' ignored - buffer blending requires OpenGL 4.0 or GL_ARB_draw_buffers_blend", key);
						return;
					}

					final BufferBlendDirective directive = BufferBlendDirective.parse(key, value);

					if (directive != null) {
						bufferBlendOverrides.computeIfAbsent(directive.program(), list -> new ArrayList<>()).add(directive.information());
					}

					return;
				}

				if ("off".equals(singleToken(value))) {
					blendModeOverrides.put(pass, BlendModeOverride.OFF);
					return;
				}

                final String[] modeArray = value.strip().split("\\s+");

				if (modeArray.length != 4) {
					ShaderLogger.LOGGER.error("Unable to parse blend directive for " + pass + ", expected 4 blend functions but got " + modeArray.length + ": " + value);
					return;
				}

                final int[] modes = new int[modeArray.length];

				int i = 0;
				for (String modeName : modeArray) {
					final Optional<BlendModeFunction> mode = BlendModeFunction.fromString(modeName);

					if (!mode.isPresent()) {
						ShaderLogger.LOGGER.error("Unable to parse blend directive for " + pass + ", unknown blend function " + modeName + ": " + value);
						return;
					}

					modes[i] = mode.get().getGlId();
					i++;
				}

				blendModeOverrides.put(pass, new BlendModeOverride(new GlBlendState(modes[0], modes[1], modes[2], modes[3])));
			});

			handleProgramEnabledDirective("program.", key, value, program -> {
				conditionallyEnabledPrograms.put(program, value);
			});

			handlePassDirective("indirect.", key, value, pass -> {
				// The pointer reaches vkCmdDispatchIndirect unchecked downstream
				// (PackSsboArena.fill passes the offset through and even creates a
				// scratch slot for an undeclared buffer index), so validate here:
				// exactly "<buffer> <offset>", buffer in the SSBO range
				// parseBufferObject accepts (0-8; 9+ are reserved), and an offset
				// that can name a VkDispatchIndirectCommand (non-negative,
				// 4-byte aligned). Anything else log-and-drops like the
				// neighbouring size.buffer/blend handlers - one line per
				// directive, at parse time only.
				final String[] locations = value.strip().split("\\s+");

				if (locations.length != 2) {
					ShaderLogger.LOGGER.error("Unable to parse indirect directive for " + pass
							+ ", expected '<buffer> <offset>': " + value);
					return;
				}

				final int buffer;
				final long offset;

				try {
					buffer = Integer.parseInt(locations[0]);
					offset = Long.parseLong(locations[1]);
				} catch (NumberFormatException e) {
					ShaderLogger.LOGGER.error("Unable to parse indirect directive for " + pass + ": " + value, e);
					return;
				}

				if (buffer < 0 || buffer > 8) {
					ShaderLogger.LOGGER.error("Unable to use indirect directive for " + pass
							+ ": SSBO index " + buffer + " is outside 0-8, buffers 9+ are reserved: " + value);
					return;
				}

				if (offset < 0 || offset % 4 != 0) {
					ShaderLogger.LOGGER.error("Unable to use indirect directive for " + pass
							+ ": offset " + offset + " must be non-negative and 4-byte aligned: " + value);
					return;
				}

				indirectPointers.put(pass, new IndirectPointer(buffer, offset));
			});

			handleTwoArgDirective("texture.", key, value, (stageName, samplerName) -> {
				String[] parts = value.strip().split("\\s+");
				// Handle sampler names with dots by taking only the first part
				samplerName = samplerName.split("\\.")[0];

				final Optional<TextureStage> optionalTextureStage = TextureStage.parse(stageName);

				if (!optionalTextureStage.isPresent()) {
					ShaderLogger.LOGGER.warn("Unknown texture stage " + "\"" + stageName + "\"," + " ignoring custom texture directive for " + key);
					return;
				}

				final TextureStage stage = optionalTextureStage.get();

				if (!acceptCustomTexture(key)) {
					return;
				}

				if (parts.length > 1) {
					// Raw texture: parsed with the same tolerant form as the
					// customTexture. path (parseTextureDefinition) - every token is
					// case-normalised, and an unknown format or a non-numeric size
					// logs and drops only this one directive. This branch used to
					// parse with throwing lookups and uncaught number parsing, so
					// one bad raw line (or a lowercase format name the tolerant
					// path accepts) threw out of the properties constructor and
					// killed the whole pack load (bug hunt 9, BH9-2 seat 1).
					TextureDefinition definition = parseTextureDefinition(key, value);
					if (!(definition instanceof TextureDefinition.RawDefinition rawDefinition)) {
						return;
					}

					String newSamplerName = "customtex" + customTexAmount;
					customTexAmount++;
					irisCustomTextures.put(newSamplerName, rawDefinition);
					// The patch key's type keeps this handler's arity-derived
					// shape: 1D for the 6-part form, 3D for the 8-part form, the
					// declared target for the 7-part form.
					TextureType type = switch (parts.length) {
						case 6 -> TextureType.TEXTURE_1D;
						case 8 -> TextureType.TEXTURE_3D;
						default -> rawDefinition.getTarget();
					};
					customTexturePatching.put(new Tri<>(samplerName, type, stage), newSamplerName);
					return;
				}

				// PNG texture. Like the raw form above, the definition is stored under
				// a generated internal name and a patching entry renames the sampler to
				// it: storing it under the sampler's own name left it shadowed at bind
				// time, because the executor resolves render targets (attachments)
				// before custom textures and a PNG directive names its sampler after
				// the very target it replaces (BSL texture.composite.colortex7,
				// diagnosis T0-5e). Under the generated name the renamed sampler can
				// only resolve to this texture.
				String newSamplerName = "customtex" + customTexAmount;
				customTexAmount++;
				customTexturePatching.put(new Tri<>(samplerName, TextureType.TEXTURE_2D, stage), newSamplerName);
				customTextures.computeIfAbsent(stage, _stage -> new Object2ObjectLinkedOpenHashMap<>())
						.put(newSamplerName, new TextureDefinition.PNGDefinition(value));
			});

			handleTwoArgDirective("flip.", key, value, (pass, buffer) -> {
				handleBooleanValue(key, value, shouldFlip -> {
					explicitFlips.computeIfAbsent(pass, _pass -> new Object2BooleanOpenHashMap<>())
							.put(buffer, shouldFlip);
				});
			});


			handleWhitespacedListDirective(key, value, "iris.features.required", options -> requiredFeatureFlags = options);
			handleWhitespacedListDirective(key, value, "iris.features.optional", options -> optionalFeatureFlags = options);

			// Parse custom images: image.<name> = <sampler> <pixelFormat> <internalFormat> <pixelType> <clear> <relative> [dimensions...]
			handlePassDirective("image.", key, value, imageName -> {
				parseCustomImage(imageName, value);
			});

			// Parse buffer objects: bufferObject.<index> = <size> [true <scaleX> <scaleY>]
			handlePassDirective("bufferObject.", key, value, indexStr -> {
				parseBufferObject(indexStr, value);
			});

			// Parse custom textures: customTexture.<name> = <path> [type format sizeX [sizeY [sizeZ]] pixelFormat pixelType]
			handlePassDirective("customTexture.", key, value, samplerName -> {
				if (!acceptCustomTexture(key)) {
					return;
				}
				final TextureDefinition definition = parseTextureDefinition("customTexture." + samplerName, value);
				if (definition != null) {
					irisCustomTextures.put(samplerName, definition);
					ShaderLogger.LOGGER.debug("[CustomTextures] Parsed customTexture.{} = {}", samplerName, value);
				}
			});

            handlePassDirective("variable.", key, value, pass -> {
                String[] parts = pass.split("\\.");
                if (parts.length != 2) {
                    ShaderLogger.LOGGER.warn("Custom variables should take the form of `variable.<type>.<name> = <expression>. Ignoring " + key);
                    return;
                }

                customUniforms.addVariable(parts[0], parts[1], value, false);
            });

			handlePassDirective("uniform.", key, value, pass -> {
				String[] parts = pass.split("\\.");
				if (parts.length != 2) {
					ShaderLogger.LOGGER.warn("Custom uniforms sould take the form of `uniform.<type>.<name> = <expression>. Ignoring " + key);
					return;
				}

				customUniforms.addVariable(parts[0], parts[1], value, true);
			});

			// TODO: Buffer size directives
			// TODO: Conditional program enabling directives
		});

		// Per-buffer blend directives that the pack only enables for Iris-era MC_VERSIONs go after the ones found above.
		IrisEraBufferBlendAdopter.create(bufferBlendingSupport)
			.adopt(contents, shaderPackOptions, environmentDefines, bufferBlendOverrides)
			.forEach(directive -> bufferBlendOverrides.computeIfAbsent(directive.program(), list -> new ArrayList<>()).add(directive.information()));

		// We need to use a non-preprocessed property file here since we don't want any weird preprocessor changes to be applied to the screen/value layout.
		original.forEach((keyObject, valueObject) -> {
            final String key = (String) keyObject;
            final String value = (String) valueObject;

			// Defining "sliders" multiple times in the properties file will only result in
			// the last definition being used, should be tested if behavior matches OptiFine
			handleWhitespacedListDirective(key, value, "sliders", sliders -> {
				sliderOptions = sliders;
				sliderOptionSet = new HashSet<>(sliders);
			});
			handlePrefixedWhitespacedListDirective("profile.", key, value, profiles::put);
            handlePrefixedWhitespacedListDirective("profile2.", key, value, profiles2::put);

			if (handleColumnCountDirective(key, value, columns -> mainScreenColumnCount = columns)) {
				return;
			}

			if (handleAffixedColumnCountDirective(key, value, subScreenColumnCount::put)) {
				return;
			}

			handleWhitespacedListDirective(key, value, "screen", options -> mainScreenOptions = options);
			handlePrefixedWhitespacedListDirective("screen.", key, value, subScreenOptions::put);
		});

		// A key no directive claimed was silently ignored: a typo'd directive
		// name (cloudz=, shdow.culling) reads as applied while doing nothing.
		// Warn once per key, naming it - the same warn-once naming shape the
		// Custom Colors #2429 handlers use. Keys an inactive preprocessor #if
		// stripped never reach preprocessed and are not judged, and every
		// dispatch helper above records the keys it claims, so a directive
		// family added later cannot false-warn without also registering here.
		preprocessed.forEach((keyObject, valueObject) -> {
            final String key = (String) keyObject;
			if (!handledKeys.contains(key)) {
				unknownKeys.add(key);
				ShaderLogger.LOGGER.warn("Unknown shaders.properties key ignored: " + key);
			}
		});

		// Claimed-but-unimplemented directives: these keys parse and dispatch
		// (so they are not unknownKeys), but the engine they address does not
		// exist here. Warn only when the pack's explicit value requests
		// something other than what Facet does - a declaration matching the
		// fixed state is satisfied vacuously and stays quiet. Keys an inactive
		// #if stripped never set the fields judged here, so gated declarations
		// cannot false-warn.
		if (frustumCulling == OptionalBoolean.FALSE) {
			inert("frustum.culling=false", "terrain is always frustum-culled");
		}
		if (occlusionCulling == OptionalBoolean.FALSE) {
			inert("occlusion.culling=false", "terrain is always occlusion-culled");
		}
		if (dynamicHandLight == OptionalBoolean.TRUE) {
			inert("dynamicHandLight=true", "no dynamic hand-light emission exists");
		}
		if (oldHandLight != OptionalBoolean.DEFAULT) {
			inert("oldHandLight=" + oldHandLight.toString().toLowerCase(),
					"the held-item lighting model is fixed");
		}
		if (supportsColorCorrection == OptionalBoolean.FALSE) {
			inert("supportsColorCorrection=false",
					"no engine-side color-correction pass exists");
		}
		if (fallbackTex != 0) {
			inert("fallbackTex=" + fallbackTex, "no fallback-texture binding exists");
		}
	}

	private void inert(String declaration, String reason) {
		inertDirectives.add(declaration);
		ShaderLogger.LOGGER.warn("shaders.properties key " + declaration + " is ignored: " + reason);
	}

	// Admits a texture.*/customTexture.* directive while the count cap has
	// room; past it the directive is ignored and the one warning names the
	// cap and the first ignored key. Accepted slots are spent even if the
	// value later fails to parse, so a bad line cannot reshuffle which
	// directives fit.
	private boolean acceptCustomTexture(String key) {
		if (customTextureCount >= MAX_CUSTOM_TEXTURES) {
			if (!customTextureLimitWarned) {
				customTextureLimitWarned = true;
				ShaderLogger.LOGGER.warn("shaders.properties declares more than " + MAX_CUSTOM_TEXTURES
						+ " custom textures; keeping the first " + MAX_CUSTOM_TEXTURES
						+ " and ignoring the rest, starting at " + key);
			}
			return false;
		}
		customTextureCount++;
		return true;
	}

	// A fixed known directive key in any case: a pack writing
	// CLOUDS=off / SUN=false / SLIDERS=... means the same directive
	// as the canonical spelling, like the any-case values those
	// directives already accept (clouds=OFF, sun=TRUE) and the
	// any-case known keys of the neighbouring CIT/CTM/sky/colors
	// families. Other prefixed families (scale. etc.) keep
	// their exact prefixes for now; blend. folds its prefix
	// and target name, and profile./profile2./screen. fold
	// their prefix (and the .columns suffix) in the handlers
	// below. Names inside values keep their case.
	private static boolean isKnownKey(String key, String expectedKey) {
		return expectedKey.equalsIgnoreCase(key);
	}

	// Single-token directive values (clouds, dhClouds, shadow.culling,
	// the boolean toggles) compared against the raw properties value,
	// so a trailing space or a capitalised spelling (clouds=OFF,
	// sun=TRUE ) logged unrecognized and kept the default, while the
	// neighbouring directives strip/split or trim and case-fold
	// (particles.ordering). Normalise the one token the same way;
	// garbage still warns and keeps the default.
	private static String singleToken(String value) {
		return value.strip().toLowerCase(Locale.ROOT);
	}

	// One boolean token under the sibling-toggle grammar, or null (with
	// the sibling warning) when the token is neither true/1 nor false/0.
	private static OptionalBoolean parseBooleanToken(String key, String token) {
		String normalized = singleToken(token);
		if ("true".equals(normalized) || "1".equals(normalized)) {
			return OptionalBoolean.TRUE;
		}
		if ("false".equals(normalized) || "0".equals(normalized)) {
			return OptionalBoolean.FALSE;
		}
		ShaderLogger.LOGGER.warn("Unexpected value for boolean key " + key + " in shaders.properties: got " + token + ", but expected either true or false");
		return null;
	}

	private static void handleBooleanValue(String key, String value, BooleanConsumer handler) {
		String token = singleToken(value);
		if ("true".equals(token) || "1".equals(token)) {
			handler.accept(true);
		} else if ("false".equals(token) || "0".equals(token)) {
			handler.accept(false);
		} else {
			ShaderLogger.LOGGER.warn("Unexpected value for boolean key " + key + " in shaders.properties: got " + value + ", but expected either true or false");
		}
	}

	private void handleBooleanDirective(String key, String value, String expectedKey, Consumer<OptionalBoolean> handler) {
		if (!isKnownKey(key, expectedKey)) {
			return;
		}

		handledKeys.add(key);

		String token = singleToken(value);
		if ("true".equals(token) || "1".equals(token)) {
			handler.accept(OptionalBoolean.TRUE);
		} else if ("false".equals(token) || "0".equals(token)) {
			handler.accept(OptionalBoolean.FALSE);
		} else {
			ShaderLogger.LOGGER.warn("Unexpected value for boolean key " + key + " in shaders.properties: got " + value + ", but expected either true or false");
		}
	}

	private boolean handleIntDirective(String key, String value, String expectedKey, Consumer<Integer> handler) {
		if (!isKnownKey(key, expectedKey)) {
			return false;
		}

		handledKeys.add(key);

		try {
            final int result = Integer.parseInt(value);

			handler.accept(result);
		} catch (NumberFormatException nex) {
			ShaderLogger.LOGGER.warn("Unexpected value for integer key " + key + " in shaders.properties: got " + value + ", but expected an integer");
		}

		return true;
	}

	// One screen column count, or null (with the sibling integer warning)
	// when the value is non-numeric, non-positive, or absurd; see
	// MAX_SCREEN_COLUMNS. A refused count stores nothing, so the screen
	// keeps its absent-value default instead of a layout-breaking count.
	private static Integer parseColumnCount(String key, String value) {
		final int result;
		try {
            result = Integer.parseInt(value);
		} catch (NumberFormatException nex) {
			ShaderLogger.LOGGER.warn("Unexpected value for integer key " + key + " in shaders.properties: got " + value + ", but expected an integer");
			return null;
		}
		if (result <= 0 || result > MAX_SCREEN_COLUMNS) {
			ShaderLogger.LOGGER.warn("Unexpected value for integer key " + key + " in shaders.properties: got " + value + ", but expected a column count between 1 and " + MAX_SCREEN_COLUMNS);
			return null;
		}
		return result;
	}

	private boolean handleColumnCountDirective(String key, String value, Consumer<Integer> handler) {
		if (!isKnownKey(key, "screen.columns")) {
			return false;
		}

		handledKeys.add(key);

		Integer columns = parseColumnCount(key, value);
		if (columns != null) {
			handler.accept(columns);
		}

		return true;
	}

	// screen.<name>.columns with the known prefix and suffix in
	// any case (SCREEN.Sub.COLUMNS), like SCREEN.COLUMNS above;
	// the screen name between them keeps its case.
	private boolean handleAffixedColumnCountDirective(String key, String value, BiConsumer<String, Integer> handler) {
		if (key.regionMatches(true, 0, "screen.", 0, "screen.".length())
				&& key.regionMatches(true, key.length() - ".columns".length(),
						".columns", 0, ".columns".length())) {
			handledKeys.add(key);
            final int substrBegin = "screen.".length();
            final int substrEnd = key.length() - ".columns".length();

			if (substrEnd <= substrBegin) {
				return false;
			}

            final String affixStrippedKey = key.substring(substrBegin, substrEnd);

			Integer columns = parseColumnCount(key, value);
			if (columns != null) {
				handler.accept(affixStrippedKey, columns);
			}

			return true;
		}

		return false;
	}

	private void handlePassDirective(String prefix, String key, String value, Consumer<String> handler) {
		handlePassDirective(prefix, key, value, false, handler);
	}

	// A fixed known prefix in any case (blend. today): the segment
	// after the prefix is a program or buffer name and keeps its
	// case, only the known token itself folds.
	private void handlePassDirective(String prefix, String key, String value,
			boolean anyCasePrefix, Consumer<String> handler) {
		boolean matches = anyCasePrefix
				? key.regionMatches(true, 0, prefix, 0, prefix.length())
				: key.startsWith(prefix);
		if (matches) {
			handledKeys.add(key);
            final String pass = key.substring(prefix.length());

			handler.accept(pass);
		}
	}

	// The documented form is exactly program.<program>.enabled=<expression>,
	// with a dimension folder allowed in <program> (world0/composite). A key
	// missing the .enabled suffix used to throw out of the constructor (the
	// substring end index was -1), aborting the whole pack load, and any
	// other suffix (program.composite.foo, program.composite.enabled.extra)
	// was silently stored as composite's gate, overwriting the genuine entry
	// depending on file order. Malformed keys log-and-drop like the
	// neighbouring directive handlers.
	private void handleProgramEnabledDirective(String prefix, String key, String value, Consumer<String> handler) {
		if (!key.startsWith(prefix)) {
			return;
		}
		handledKeys.add(key);
		final String suffix = ".enabled";
		if (!key.endsWith(suffix) || key.length() <= prefix.length() + suffix.length()) {
			ShaderLogger.LOGGER.warn("Ignoring malformed program directive \"" + key
					+ "\" in shaders.properties: expected program.<program>.enabled");
			return;
		}
		final String program = key.substring(prefix.length(), key.length() - suffix.length());
		if (program.isEmpty() || program.indexOf('.') >= 0
				|| program.startsWith("/") || program.endsWith("/")) {
			ShaderLogger.LOGGER.warn("Ignoring malformed program directive \"" + key
					+ "\" in shaders.properties: bad program name \"" + program + "\"");
			return;
		}
		handler.accept(program);
	}

	// "".split("\\s+") is [""] and leading whitespace yields a leading "",
	// so empty tokens are dropped: an empty directive means an empty
	// list (an empty screen, no phantom feature flag), not one phantom
	// empty element. Lists are whitespace-separated like every
	// neighbouring directive, so a tab separates two options instead of
	// joining them into one phantom token that never matches.
	private static List<String> splitWhitespacedList(String value) {
		final List<String> elements = new ArrayList<>();
		for (String element : value.split("\\s+")) {
			if (!element.isEmpty()) {
				elements.add(element);
			}
		}
		return elements;
	}

	private void handleWhitespacedListDirective(String key, String value, String expectedKey, Consumer<List<String>> handler) {
		if (!isKnownKey(key, expectedKey)) {
			return;
		}

		handledKeys.add(key);

		handler.accept(splitWhitespacedList(value));
	}

	// Only profile./profile2./screen. use this handler: the
	// known prefix folds case (PROFILE.High, SCREEN.Sub), the
	// profile/screen name after it keeps its case.
	private void handlePrefixedWhitespacedListDirective(String prefix, String key, String value, BiConsumer<String, List<String>> handler) {
		if (key.regionMatches(true, 0, prefix, 0, prefix.length())) {
			handledKeys.add(key);
            final String prefixStrippedKey = key.substring(prefix.length());

			handler.accept(prefixStrippedKey, splitWhitespacedList(value));
		}
	}

	private void handleTwoArgDirective(String prefix, String key, String value, BiConsumer<String, String> handler) {
		if (key.startsWith(prefix)) {
			handledKeys.add(key);
            final int endOfPassIndex = key.indexOf(".", prefix.length());
			// A key with no second segment (texture.<stage> alone) has no
			// sampler argument: log and skip this one directive instead of
			// letting substring throw StringIndexOutOfBoundsException out of
			// the properties constructor and killing the whole pack load
			// (bug hunt 9, BH9-2 seat 2).
			if (endOfPassIndex < 0) {
				ShaderLogger.LOGGER.warn("Malformed directive key " + "\"" + key + "\""
						+ " (expected " + prefix + "<stage>.<name>), ignoring: " + value);
				return;
			}
            final String stage = key.substring(prefix.length(), endOfPassIndex);
            final String sampler = key.substring(endOfPassIndex + 1);

			handler.accept(stage, sampler);
		}
	}

	public static ShaderProperties empty() {
		return new ShaderProperties();
	}

    public Optional<String> getNoiseTexturePath() {
		return Optional.ofNullable(noiseTexturePath);
	}

    public Optional<List<String>> getMainScreenOptions() {
		return Optional.ofNullable(mainScreenOptions);
	}

    public Optional<Integer> getMainScreenColumnCount() {
		return Optional.ofNullable(mainScreenColumnCount);
	}

	public boolean isSliderOption(String name) {
		return sliderOptionSet.contains(name);
	}

	public Optional<ParticleRenderingSettings> getParticleRenderingSettings() {
		// MIXED is implied if separateEntityDraws is true.
		if (separateEntityDraws == OptionalBoolean.TRUE) {
			return Optional.of(ParticleRenderingSettings.MIXED);
		}
		return particleRenderingSettings;
	}

	/**
	 * Parses a custom image directive.
	 * Format: image.<name> = <sampler_name> <pixel_format> <internal_format> <pixel_type> <clear> <relative> [width height [depth]] | [relativeX relativeY [depth]]
	 */
	private void parseCustomImage(String imageName, String value) {
		if (customImages.size() >= 16) {
			ShaderLogger.LOGGER.error("Maximum of 16 custom images exceeded, cannot add: " + imageName);
			return;
		}

		final String[] parts = value.split("\\s+");

		if (parts.length < 6 || parts.length > 9) {
			ShaderLogger.LOGGER.error("Invalid custom image directive for " + imageName + ": expected 6 to 9 parts, got " + parts.length);
			return;
		}

		try {
			String samplerName = parts[0];
			// The no-sampler spellings are recognised in any case, like the
			// format tokens below (uppercased) and the clear/relative fields
			// (singleToken case-folds): NONE is the same absent sampler, not
			// a sampler literally named NONE that a second NONE image then
			// clash-drops against. A named sampler keeps its spelling.
			if (samplerName.equalsIgnoreCase("none") || samplerName.equalsIgnoreCase("null")
					|| samplerName.isEmpty()) {
				samplerName = null;
			}

			// Locale.ROOT on all three parses (MO-4): the format names are ASCII,
			// and a locale-sensitive uppercase breaks them (tr-TR turns the 'i'
			// of "unsigned_int" into 'İ' and the parse fails).
			final Optional<PixelFormat> pixelFormatOpt = PixelFormat.fromString(parts[1].toUpperCase(Locale.ROOT));
			if (!pixelFormatOpt.isPresent()) {
				ShaderLogger.LOGGER.error("Invalid pixel format for custom image {}: {}", imageName, parts[1]);
				return;
			}
			final PixelFormat pixelFormat = pixelFormatOpt.get();

			final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(parts[2].toUpperCase(Locale.ROOT));
			if (!internalFormatOpt.isPresent()) {
				ShaderLogger.LOGGER.error("Invalid internal format for custom image {}: {}", imageName, parts[2]);
				return;
			}
			final InternalTextureFormat internalFormat = internalFormatOpt.get();

			final Optional<PixelType> pixelTypeOpt = PixelType.fromString(parts[3].toUpperCase(Locale.ROOT));
			if (!pixelTypeOpt.isPresent()) {
				ShaderLogger.LOGGER.error("Invalid pixel type for custom image {}: {}", imageName, parts[3]);
				return;
			}
			final PixelType pixelType = pixelTypeOpt.get();

			// The sibling boolean grammar (handleBooleanValue): true/1 and
			// false/0, anything else is garbage. Boolean.parseBoolean read
			// every other spelling - "1" included - as false, so a typo
			// silently disabled clearing and a garbled relative flag
			// reinterpreted the dimension tail instead of naming the field.
			final Boolean clear = parseBooleanField(parts[4]);
			final Boolean relative = parseBooleanField(parts[5]);
			if (clear == null || relative == null) {
				ShaderLogger.LOGGER.error("Invalid boolean field for custom image {}: clear={} relative={} (expected true/1 or false/0), ignoring",
						imageName, parts[4], parts[5]);
				return;
			}

			ImageInformation imageInfo;

			if (parts.length == 7) {
				// 1D texture: width only
				int width = Integer.parseInt(parts[6]);
				imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_1D, pixelFormat, internalFormat, pixelType, width, 1, 1, clear, false, 1.0f, 1.0f);
			} else if (parts.length == 8) {
				if (relative) {
					// Relative 2D: relativeWidth relativeHeight
					float relativeWidth = Float.parseFloat(parts[6]);
					float relativeHeight = Float.parseFloat(parts[7]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_2D, pixelFormat, internalFormat, pixelType, 0, 0, 1, clear, true, relativeWidth, relativeHeight);
				} else {
					// Absolute 2D: width height
					int width = Integer.parseInt(parts[6]);
					int height = Integer.parseInt(parts[7]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_2D, pixelFormat, internalFormat, pixelType, width, height, 1, clear, false, 1.0f, 1.0f);
				}
			} else if (parts.length == 9) {
				if (relative) {
					// Relative 3D: relativeWidth relativeHeight depth
					// (X/Y scale with the view, depth stays absolute)
					float relativeWidth = Float.parseFloat(parts[6]);
					float relativeHeight = Float.parseFloat(parts[7]);
					int depth = Integer.parseInt(parts[8]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_3D, pixelFormat, internalFormat, pixelType, 0, 0, depth, clear, true, relativeWidth, relativeHeight);
				} else {
					// Absolute 3D: width height depth
					int width = Integer.parseInt(parts[6]);
					int height = Integer.parseInt(parts[7]);
					int depth = Integer.parseInt(parts[8]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_3D, pixelFormat, internalFormat, pixelType, width, height, depth, clear, false, 1.0f, 1.0f);
				}
			} else {
				ShaderLogger.LOGGER.error("Invalid custom image directive for {}: expected dimensions", imageName);
				return;
			}

			// Refuse a non-positive extent here, log-and-drop like the other
			// malformed seats: stored as-is it only fails later, when the
			// plan's CustomImageSpec constructor throws during pack compile.
			final boolean validDimensions = imageInfo.depth() > 0 && (imageInfo.isRelative()
					? Float.isFinite(imageInfo.relativeWidth()) && imageInfo.relativeWidth() > 0.0f
						&& Float.isFinite(imageInfo.relativeHeight()) && imageInfo.relativeHeight() > 0.0f
					: imageInfo.width() > 0 && imageInfo.height() > 0);
			if (!validDimensions) {
				ShaderLogger.LOGGER.error("Invalid dimensions for custom image {}: {}x{}x{} (isRelative={}, relative {}x{}), ignoring",
						imageName, imageInfo.width(), imageInfo.height(), imageInfo.depth(), imageInfo.isRelative(),
						imageInfo.relativeWidth(), imageInfo.relativeHeight());
				return;
			}

			// Refuse a claim collision here, log-and-drop like the other
			// malformed seats: a name claimed by two images has no honest
			// resolution, and reaching PackCustomImages.nameIndex with one
			// throws out of the first resize instead of naming the directive
			// at scan time. (A repeated image.<name> key never gets this far -
			// Properties.load keeps the last value - but a name spelled two
			// ways across different directives does.)
			for (ImageInformation existing : customImages.values()) {
				final boolean clash = imageName.equals(existing.name()) || imageName.equals(existing.samplerName())
						|| (samplerName != null && (samplerName.equals(existing.name())
								|| samplerName.equals(existing.samplerName())));
				if (clash) {
					ShaderLogger.LOGGER.error("Custom image {} claims a name already claimed by {}, ignoring",
							imageName, existing.name());
					return;
				}
			}

			customImages.put(imageName, imageInfo);
			ShaderLogger.LOGGER.debug("[CustomImages] Parsed custom image: {} -> {}", imageName, imageInfo);

		} catch (NumberFormatException e) {
			ShaderLogger.LOGGER.error("Failed to parse dimensions for custom image {}: {}", imageName, e.getMessage());
		}
	}

	/**
	 * Parses a buffer object directive.
	 * Format: bufferObject.<index> = <size> [true <scaleX> <scaleY>]
	 * Any other trailing tokens (including the Iris initialization-file
	 * form {@code <size> <path>}, which is not loaded yet) are refused
	 * with a warning instead of silently creating a zero-filled buffer.
	 */
	private void parseBufferObject(String indexStr, String value) {
		try {
			final int index = Integer.parseInt(indexStr);

			if (index < 0 || index > 8) {
				ShaderLogger.LOGGER.error("SSBO index " + index + " is outside 0-8, buffers 9+ are reserved");
				return;
			}

			final String[] parts = value.split("\\s+");

			if (parts.length < 1) {
				ShaderLogger.LOGGER.error("Invalid buffer object directive for index " + index + ": expected size");
				return;
			}

			final int size = Integer.parseInt(parts[0]);

			// Size < 1 means the shader dev intended to disable the buffer
			if (size < 1) {
				return;
			}

			ShaderStorageInfo info;

			if (parts.length == 1) {
				// Absolute: size only
				info = new ShaderStorageInfo(size, false, 1.0f, 1.0f);
			} else if (parts.length == 4 && "true".equalsIgnoreCase(parts[1])) {
				// Relative: size true scaleX scaleY
				float scaleX = Float.parseFloat(parts[2]);
				float scaleY = Float.parseFloat(parts[3]);
				info = new ShaderStorageInfo(size, true, scaleX, scaleY);
			} else if (parts.length == 4 && "false".equalsIgnoreCase(parts[1])) {
				// Absolute with explicit relative=false; scales parsed but unused
				Float.parseFloat(parts[2]);
				Float.parseFloat(parts[3]);
				info = new ShaderStorageInfo(size, false, 1.0f, 1.0f);
			} else {
				ShaderLogger.LOGGER.error("Unsupported bufferObject." + index + " value '" + value
						+ "': expected '<size>' or '<size> true <scaleX> <scaleY>'"
						+ " (SSBO initialization files are not loaded yet), ignoring");
				return;
			}

			bufferObjects.put(index, info);
			ShaderLogger.LOGGER.debug("Parsed buffer object: " + index + " -> " + info);

		} catch (NumberFormatException e) {
			ShaderLogger.LOGGER.error("Failed to parse buffer object " + indexStr + ": " + e.getMessage());
		}
	}

	/**
	 * Parses a texture definition from a shaders.properties value.
	 * Format can be:
	 * - PNG: path
	 * - Raw 1D: path type format sizeX pixelFormat pixelType
	 * - Raw 2D: path type format sizeX sizeY pixelFormat pixelType
	 * - Raw 3D: path type format sizeX sizeY sizeZ pixelFormat pixelType
	 */
	private TextureDefinition parseTextureDefinition(String key, String value) {
		// Any run of whitespace separates the tokens, as in parseCustomImage and
		// parseBufferObject: a double space or a tab no longer shifts the fields.
		final String[] parts = value.strip().split("\\s+");

		if (parts.length == 1) {
			// PNG texture - just a path
			return new TextureDefinition.PNGDefinition(value);
		}

		// The declared type must match the arity's dimension count:
		// a 6-part TEXTURE_2D stored sizeY=0 (and a 7-part TEXTURE_3D
		// sizeZ=0), which only failed at allocation, while a 7/8-part
		// TEXTURE_1D silently ignored the extra dimensions. Refuse the
		// mismatch here, log-and-drop like the size seats below. An
		// unknown type name falls through to the branches' own error.
		if (parts.length >= 6 && parts.length <= 8) {
			final Optional<TextureType> declared = TextureType.fromString(parts[1].toUpperCase(Locale.ROOT));
			if (declared.isPresent() && !rawTextureArityMatches(parts.length, declared.get())) {
				ShaderLogger.LOGGER.error("Invalid texture type for {}: {} does not match {} dimension(s) in {}",
						key, parts[1], parts.length - 5, value);
				return null;
			}
		}

		try {
			if (parts.length == 6) {
				// 1D raw texture: path type format sizeX pixelFormat pixelType
				final Optional<TextureType> targetOpt = TextureType.fromString(parts[1].toUpperCase(Locale.ROOT));
				if (!targetOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid texture type for {}: {}", key, parts[1]);
					return null;
				}

				final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(parts[2].toUpperCase(Locale.ROOT));
				if (!internalFormatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid internal format for {}: {}", key, parts[2]);
					return null;
				}

				final Optional<PixelFormat> formatOpt = PixelFormat.fromString(parts[4].toUpperCase(Locale.ROOT));
				if (!formatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel format for {}: {}", key, parts[4]);
					return null;
				}

				final Optional<PixelType> pixelTypeOpt = PixelType.fromString(parts[5].toUpperCase(Locale.ROOT));
				if (!pixelTypeOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel type for {}: {}", key, parts[5]);
					return null;
				}

				final int sizeX = Integer.parseInt(parts[3]);
				if (sizeX <= 0) {
					ShaderLogger.LOGGER.error("Invalid texture size for {}: {} (must be positive)", key, value);
					return null;
				}

				return new TextureDefinition.RawDefinition(parts[0], targetOpt.get(), internalFormatOpt.get(),
						sizeX, 0, 0, formatOpt.get(), pixelTypeOpt.get());

			} else if (parts.length == 7) {
				// 2D raw texture: path type format sizeX sizeY pixelFormat pixelType
				final Optional<TextureType> targetOpt = TextureType.fromString(parts[1].toUpperCase(Locale.ROOT));
				if (!targetOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid texture type for {}: {}", key, parts[1]);
					return null;
				}

				final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(parts[2].toUpperCase(Locale.ROOT));
				if (!internalFormatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid internal format for {}: {}", key, parts[2]);
					return null;
				}

				final Optional<PixelFormat> formatOpt = PixelFormat.fromString(parts[5].toUpperCase(Locale.ROOT));
				if (!formatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel format for {}: {}", key, parts[5]);
					return null;
				}

				final Optional<PixelType> pixelTypeOpt = PixelType.fromString(parts[6].toUpperCase(Locale.ROOT));
				if (!pixelTypeOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel type for {}: {}", key, parts[6]);
					return null;
				}

				final int sizeX = Integer.parseInt(parts[3]);
				final int sizeY = Integer.parseInt(parts[4]);
				if (sizeX <= 0 || sizeY <= 0) {
					ShaderLogger.LOGGER.error("Invalid texture size for {}: {} (must be positive)", key, value);
					return null;
				}

				return new TextureDefinition.RawDefinition(parts[0], targetOpt.get(), internalFormatOpt.get(),
						sizeX, sizeY, 0, formatOpt.get(), pixelTypeOpt.get());

			} else if (parts.length == 8) {
				// 3D raw texture: path type format sizeX sizeY sizeZ pixelFormat pixelType
				final Optional<TextureType> targetOpt = TextureType.fromString(parts[1].toUpperCase(Locale.ROOT));
				if (!targetOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid texture type for {}: {}", key, parts[1]);
					return null;
				}

				final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(parts[2].toUpperCase(Locale.ROOT));
				if (!internalFormatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid internal format for {}: {}", key, parts[2]);
					return null;
				}

				final Optional<PixelFormat> formatOpt = PixelFormat.fromString(parts[6].toUpperCase(Locale.ROOT));
				if (!formatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel format for {}: {}", key, parts[6]);
					return null;
				}

				final Optional<PixelType> pixelTypeOpt = PixelType.fromString(parts[7].toUpperCase(Locale.ROOT));
				if (!pixelTypeOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel type for {}: {}", key, parts[7]);
					return null;
				}

				final int sizeX = Integer.parseInt(parts[3]);
				final int sizeY = Integer.parseInt(parts[4]);
				final int sizeZ = Integer.parseInt(parts[5]);
				if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
					ShaderLogger.LOGGER.error("Invalid texture size for {}: {} (must be positive)", key, value);
					return null;
				}

				return new TextureDefinition.RawDefinition(parts[0], targetOpt.get(), internalFormatOpt.get(),
						sizeX, sizeY, sizeZ, formatOpt.get(), pixelTypeOpt.get());

			} else {
				ShaderLogger.LOGGER.warn("Unknown texture directive format for {}: {} (expected 1, 6, 7, or 8 parts, got {})",
						key, value, parts.length);
				return null;
			}
		} catch (NumberFormatException e) {
			ShaderLogger.LOGGER.error("Failed to parse texture dimensions for {}: {}", key, e.getMessage());
			return null;
		}
	}

	/**
	 * Loads {@code contents} into {@code target}, keeping the entries read before a bad line.
	 * A malformed escape surfaces as {@link IllegalArgumentException}, not {@link IOException}.
	 */
	private static void loadProperties(Properties target, String contents) {
		try {
			target.load(new StringReader(contents));
		} catch (IOException | IllegalArgumentException e) {
			ShaderLogger.LOGGER.error("Error loading shaders.properties!", e);
		}
	}

	/** The shaders.properties boolean grammar: {@code true}/{@code 1} and {@code false}/{@code 0}, else null. */
	private static Boolean parseBooleanField(String value) {
		String token = singleToken(value);
		if ("true".equals(token) || "1".equals(token)) {
			return Boolean.TRUE;
		}
		if ("false".equals(token) || "0".equals(token)) {
			return Boolean.FALSE;
		}
		return null;
	}

	/** Whether a raw texture form's part count carries the declared type's dimensions. */
	private static boolean rawTextureArityMatches(int parts, TextureType type) {
		return switch (type) {
			case TEXTURE_1D -> parts == 6;
			case TEXTURE_2D, TEXTURE_RECTANGLE -> parts == 7;
			case TEXTURE_3D -> parts == 8;
		};
	}

	private static boolean inUnitRange(float value) {
		return Float.isFinite(value) && value >= 0.0f && value <= 1.0f;
	}
}
