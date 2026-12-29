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
	// Whether a valid dhClouds= declaration itself landed, as opposed to
	// the setting clouds= derived into dhCloudSetting: only the explicit
	// declaration is judged by the inert-directive warning below.
	private boolean dhCloudsDeclared;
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
	@Getter private OptionalBoolean skipAllRendering = OptionalBoolean.DEFAULT;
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
	// Insertion-ordered like profiles above: OptionMenuContainer builds the
	// sub-screens in this order, and its dangling-link warnings are documented
	// first-seen - a HashMap here made both hash-bucket order, not declaration.
	@Getter private final Map<String, List<String>> subScreenOptions = new LinkedHashMap<>();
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
	// Insertion-ordered like irisCustomTextures below: the plan's custom-image
	// list (FacetPackCompiler.buildCustomImages) is built by iterating this
	// table, so allocation order follows image.* directive order instead of
	// hash-bucket order, and a name-clash warning names the earliest claimant.
	@Getter private final Object2ObjectMap<String, ImageInformation> customImages = new Object2ObjectLinkedOpenHashMap<>();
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
        final String preprocessedContents = PropertiesPreprocessor.preprocessShaderPropertiesSource(contents, shaderPackOptions, environmentDefines);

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
		// Properties.load throws IllegalArgumentException for a malformed \\uXXXX escape (a Windows
		// path such as textures\\users\\lut.png reads as one). That used to escape the constructor
		// and abort the whole pack load. The load is guarded and keeps whatever
		// entries were read before the bad line.
		loadProperties(preprocessed, preprocessedContents);

		preprocessed.forEach((keyObject, valueObject) -> {
            final String key = (String) keyObject;
            final String value = (String) valueObject;

			if (isKnownKey(key, "texture.noise")) {
				handledKeys.add(key);
				// The path is one token like the neighbouring
				// single-token directives, which strip their value:
				// stored raw, a trailing space stayed part of a dead
				// path and an empty value landed as Optional.of("")
				// instead of no noise texture. Strip it and refuse an
				// empty one log-and-drop, like the empty profile/
				// screen/image names; named paths are unchanged.
				// ASCII strip only, like the single-token neighbours:
				// String.strip also removes Unicode whitespace and
				// FS-GS-RS-US, so a padded path landed as the canonical
				// noise texture. Padding that survives the ASCII strip
				// refuses whole through the same warn-and-drop.
				final String noisePath = asciiStrip(value);
				if (noisePath.isEmpty() || hasNonAsciiPadding(noisePath)) {
					ShaderLogger.LOGGER.warn("Ignoring malformed texture.noise directive \"" + key
							+ "\" in shaders.properties: expected texture.noise=<path>");
					return;
				}
				noiseTexturePath = noisePath;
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
					dhCloudsDeclared = true;
				} else if ("on".equals(token) || "fancy".equals(token)) {
					dhCloudSetting = CloudSetting.FANCY;
					dhCloudsDeclared = true;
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
			handleBooleanDirective(key, value, "skipAllRendering", bool -> skipAllRendering = bool);
			handleBooleanDirective(key, value, "separateEntityDraws", bool -> separateEntityDraws = bool);
			handleBooleanDirective(key, value, "frustum.culling", bool -> frustumCulling = bool);
			handleBooleanDirective(key, value, "occlusion.culling", bool -> occlusionCulling = bool);
			handleBooleanDirective(key, value, "shadow.enabled", bool -> shadowEnabled = bool);
			handleBooleanDirective(key, value, "dhShadow.enabled", bool -> dhShadowEnabled = bool);
			handleBooleanDirective(key, value, "particles.before.deferred", bool -> {
				// An explicit false is a directive too: it used to be
				// silently dropped, so a later any-case duplicate
				// (PARTICLES.BEFORE.DEFERRED=false after
				// particles.before.deferred=true, a distinct
				// Properties key) or a false after
				// particles.ordering=before left particles BEFORE
				// anyway. Clear a BEFORE ordering back to the
				// absent/default state; an explicit after/mixed
				// ordering is not this directive's to undo, and a
				// true still only fills an absent ordering.
				if (bool.orElse(false) && particleRenderingSettings.isEmpty()) {
					particleRenderingSettings = Optional.of(ParticleRenderingSettings.BEFORE);
				} else if (bool == OptionalBoolean.FALSE
						&& particleRenderingSettings.orElse(null) == ParticleRenderingSettings.BEFORE) {
					particleRenderingSettings = Optional.empty();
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
				String[] parts = splitWhitespace(asciiStrip(value));
				// Exactly "<weather> [weatherParticles]", like the
				// neighbouring alphaTest./scale./blend. handlers refuse
				// any other token count. Extra tokens used to warn and
				// then apply the first two anyway, so a garbled tail
				// read as a deliberate weather setting.
				if (parts.length > 2) {
					ShaderLogger.LOGGER.warn("Unexpected extra values for boolean key " + key + " in shaders.properties: got " + value + ", but expected weather and optionally weatherParticles");
					return;
				}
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
			}

			if (isKnownKey(key, "particles.ordering")) {
				handledKeys.add(key);
				// ASCII-only upper-casing: String.toUpperCase also folds
				// dotless-i (U+0131) to I, so a dotless-i spelling of
				// mixed installed MIXED instead of dropping as an unknown
				// value like any other mistyped ordering. The key beside
				// it is already ASCII-only (isKnownKey).
				Optional<ParticleRenderingSettings> settings = ParticleRenderingSettings.fromString(asciiUpper(asciiStrip(value)));
				if (settings.isPresent()) {
					particleRenderingSettings = settings;
				} else {
					ShaderLogger.LOGGER.error("Dropping particles.ordering directive with unknown value: " + value);
				}
			}

			// TODO: Min optifine versions, shader options layout / appearance / profiles
			// TODO: Custom uniforms

			handlePassDirective("scale.", key, value, true, pass -> {
				if (refuseEmptyPassName(key, pass)) {
					return;
				}
				if (refuseDottedPassName(key, pass)) {
					return;
				}
				if (refuseSlashEdgedPassName(key, pass)) {
					return;
				}
				if (refuseWhitespacePassName(key, pass)) {
					return;
				}
				float scale, offsetX = 0.0f, offsetY = 0.0f;
				String[] parts = asciiSplit(value);

				// The grammar is "scale" or "scale offsetX offsetY", each 0.0 to 1.0.
				// Any other token count used to apply the first three and ignore the
				// rest, and NaN or an out-of-range value was stored unchecked.
				if (parts.length != 1 && parts.length != 3) {
					ShaderLogger.LOGGER.error("Unable to parse scale directive for " + pass
							+ ": expected 1 or 3 values, got " + parts.length + ": " + value);
					return;
				}

				try {
					scale = parsePlainFloat(parts[0]);

					if (parts.length == 3) {
						offsetX = parsePlainFloat(parts[1]);
						offsetY = parsePlainFloat(parts[2]);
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

			handlePassDirective("size.buffer.", key, value, true, pass -> {
				if (refuseEmptyPassName(key, pass)) {
					return;
				}
				if (refuseDottedPassName(key, pass)) {
					return;
				}
				if (refuseSlashEdgedPassName(key, pass)) {
					return;
				}
				if (refuseWhitespacePassName(key, pass)) {
					return;
				}
                final String[] parts = asciiSplit(value);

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

			handlePassDirective("alphaTest.", key, value, true, pass -> {
				if (refuseEmptyPassName(key, pass)) {
					return;
				}
				if (refuseDottedPassName(key, pass)) {
					return;
				}
				if (refuseSlashEdgedPassName(key, pass)) {
					return;
				}
				if (refuseWhitespacePassName(key, pass)) {
					return;
				}
				String token = singleToken(value);
				if ("off".equals(token) || "false".equals(token)) {
					alphaTestOverrides.put(pass, AlphaTestOverride.OFF);
					return;
				}

                final String[] parts = asciiSplit(value);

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
					reference = parsePlainAlphaTestFloat(parts[1]);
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
				if (refuseEmptyPassName(key, pass)) {
					return;
				}
				// A whitespace-bearing blend name (blend.foo\ bar,
				// blend.foo\ bar.colortex0, blend.composite.colortex0\ foo -
				// an escaped space in the properties key) keys a phantom
				// blend override no program or buffer lookup can match,
				// the whitespace shape the image/customTexture names
				// already refuse. Judge the whole name before per-buffer
				// routing so both forms refuse; plain,
				// dimension-qualified (world0/composite), per-buffer and
				// any-case prefix forms carry no whitespace and are
				// unchanged.
				if (containsWhitespace(pass)) {
					ShaderLogger.LOGGER.warn("Ignoring directive \"" + key
							+ "\" in shaders.properties: whitespace blend name \"" + pass + "\"");
					return;
				}
				// A slash-edged pass (blend./composite,
				// blend.composite/, and the per-buffer
				// blend./composite.colortex0 /
				// blend.composite/.colortex0, whose program segment
				// is slash-edged) keys a phantom blend override no
				// program lookup can match - the shape scale./
				// size.buffer./alphaTest./indirect. already refuse
				// via the shared helper, judged here before per-buffer
				// routing so both forms refuse. Plain,
				// dimension-qualified (world0/composite) and
				// per-buffer forms carry no edged slash and are
				// unchanged.
				// Judge the program segment (before any per-buffer
				// target dot): blend.composite/.colortex0 carries its
				// trailing slash mid-key, not at the key's edge.
				int targetDot = pass.indexOf('.');
				if (refuseSlashEdgedPassName(key,
						targetDot >= 0 ? pass.substring(0, targetDot) : pass)) {
					return;
				}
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

                final String[] modeArray = asciiSplit(value);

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

			handlePassDirective("indirect.", key, value, true, pass -> {
				if (refuseEmptyPassName(key, pass)) {
					return;
				}
				if (refuseDottedPassName(key, pass)) {
					return;
				}
				if (refuseSlashEdgedPassName(key, pass)) {
					return;
				}
				if (refuseWhitespacePassName(key, pass)) {
					return;
				}
				// The pointer reaches vkCmdDispatchIndirect unchecked downstream
				// (PackSsboArena.fill passes the offset through and even creates a
				// scratch slot for an undeclared buffer index), so validate here:
				// exactly "<buffer> <offset>", buffer in the SSBO range
				// parseBufferObject accepts (0-8; 9+ are reserved), and an offset
				// that can name a VkDispatchIndirectCommand (non-negative,
				// 4-byte aligned). Anything else log-and-drops like the
				// neighbouring size.buffer/blend handlers - one line per
				// directive, at parse time only.
				final String[] locations = asciiSplit(value);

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

				// Only the canonical spelling names a buffer:
				// indirect.composite=+1 / =01 / =-0 parse to 1/1/0
				// and silently overwrite the genuine indirect entry
				// for that pass depending on file order, the alias
				// shape parseBufferObject already refuses for
				// bufferObject.01/+1/-0. Refuse log-and-drop;
				// canonical 0-8, the reserved-range refusal and
				// offset validation below are unchanged.
				if (!isCanonicalDecimal(locations[0])) {
					ShaderLogger.LOGGER.error("Unable to use indirect directive for " + pass
							+ ": invalid buffer index \"" + locations[0]
							+ "\", expected indirect.<pass>=<0-8> <offset>: " + value);
					return;
				}

				// Only the canonical spelling names an offset
				// either: indirect.composite=1 +16 / 1 016 /
				// 1 -0 parse to 16/16/0 and silently overwrite
				// the genuine indirect entry for that pass
				// depending on file order, the same alias shape
				// the buffer check above refuses. Refuse
				// log-and-drop; canonical offsets and the
				// negative/unaligned refusal below are unchanged.
				if (!isCanonicalDecimal(locations[1])) {
					ShaderLogger.LOGGER.error("Unable to use indirect directive for " + pass
							+ ": invalid offset \"" + locations[1]
							+ "\", expected indirect.<pass>=<0-8> <offset>: " + value);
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

			handleTwoArgDirective("texture.", key, value, true, (stageName, samplerName) -> {
				String[] parts = splitWhitespace(asciiStrip(value));
				// Handle sampler names with dots by taking only the first part
				samplerName = firstDotSegment(samplerName);

				// A slash in the effective sampler name
				// (texture.composite.foo/bar) stored the whole
				// slash-bearing name as a phantom patching entry no
				// GLSL lookup can match, spending a custom-texture
				// cap slot. A sampler identifier has no
				// dimension-qualified form, so any slash is
				// malformed; a slash after a dot is already truncated
				// away above. A whitespace-bearing name
				// (texture.composite.foo\ bar, an escaped space in
				// the properties key) is the same phantom, since no
				// GLSL identifier contains whitespace. Refuse
				// log-and-drop here only, so the flip. two-arg
				// sibling stays untouched, before any slot is spent.
				if (samplerName.indexOf('/') >= 0
						|| containsWhitespace(samplerName)) {
					ShaderLogger.LOGGER.warn("Ignoring malformed texture directive \"" + key
							+ "\" in shaders.properties: expected texture.<stage>.<sampler>");
					return;
				}

				final Optional<TextureStage> optionalTextureStage = TextureStage.parse(stageName);

				if (!optionalTextureStage.isPresent()) {
					ShaderLogger.LOGGER.warn("Unknown texture stage " + "\"" + stageName + "\"," + " ignoring custom texture directive for " + key);
					return;
				}

				final TextureStage stage = optionalTextureStage.get();

				// An empty value names no texture: stored as-is it lands
				// as a phantom empty-path PNGDefinition below, after
				// spending a custom-texture cap slot. Refuse
				// log-and-drop like the empty texture.noise path,
				// before the slot is spent.
				if (asciiStrip(value).isEmpty()) {
					ShaderLogger.LOGGER.warn("Ignoring malformed texture directive \"" + key
							+ "\" in shaders.properties: expected a texture path");
					return;
				}
				// A path still carrying Unicode/control edge padding
				// (String.strip used to remove it and land the canonical
				// texture) refuses whole here, before any cap slot is
				// spent; the raw form is judged again in
				// parseTextureDefinition. Interior-Unicode path names
				// are unchanged.
				if (hasNonAsciiPadding(parts[0])) {
					ShaderLogger.LOGGER.warn("Ignoring malformed texture directive \"" + key
							+ "\" in shaders.properties: expected a texture path");
					return;
				}
				// The cap slot is spent only on a definition that
				// actually stores: an invalid raw form below (unknown
				// type/format, non-positive size, wrong arity) logs
				// and drops storing nothing, so accepting here first
				// let malformed lines spend capped slots and drop
				// later valid textures - the cap-slot sibling of the
				// malformed-name/empty-value refusals above.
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
					if (!acceptCustomTexture(key)) {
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
				if (!acceptCustomTexture(key)) {
					return;
				}
				String newSamplerName = "customtex" + customTexAmount;
				customTexAmount++;
				customTexturePatching.put(new Tri<>(samplerName, TextureType.TEXTURE_2D, stage), newSamplerName);
				customTextures.computeIfAbsent(stage, _stage -> new Object2ObjectLinkedOpenHashMap<>())
						.put(newSamplerName, new TextureDefinition.PNGDefinition(parts[0]));
			});

			handleTwoArgDirective("flip.", key, value, true, (pass, buffer) -> {
				// A dotted buffer segment (flip.composite.colortex0.foo)
				// names no buffer: stored as-is it lands as a phantom
				// explicit flip no lookup can match, the dotted-name
				// shape the scale./size.buffer./alphaTest./indirect.
				// handlers refuse. Refuse log-and-drop here only, so
				// texture.<stage>.<sampler> dotted sampler names in the
				// shared two-arg handler stay untouched; named and
				// dimension-qualified pass forms are unchanged.
				if (buffer.indexOf('.') >= 0) {
					ShaderLogger.LOGGER.warn("Ignoring malformed flip directive \"" + key
							+ "\" in shaders.properties: expected flip.<pass>.<buffer>");
					return;
				}
				// A slash-edged pass (flip./composite.colortex0,
				// flip.composite/.colortex0) or a slash in the buffer
				// (flip.composite.colortex0/foo) names nothing either:
				// stored as-is it lands as a phantom explicit flip no
				// lookup can match, the slash shape the scale./
				// alphaTest./program. handlers refuse. A pass may be
				// dimension-qualified (world0/composite, interior
				// slash) and a buffer name has no qualified form.
				// Refuse log-and-drop here only; plain,
				// dimension-qualified and any-case forms unchanged.
				if (pass.startsWith("/") || pass.endsWith("/") || pass.contains("//") || buffer.indexOf('/') >= 0) {
					ShaderLogger.LOGGER.warn("Ignoring malformed flip directive \"" + key
							+ "\" in shaders.properties: expected flip.<pass>.<buffer>");
					return;
				}
				// A whitespace-bearing pass or buffer
				// (flip.foo\ bar.colortex0, flip.composite.colortex0\ foo -
				// an escaped space in the properties key, tab escape the
				// same) is the same phantom explicit flip: no pass or
				// buffer name contains whitespace. Refuse log-and-drop
				// here only, so texture.<stage>.<sampler> in the shared
				// two-arg handler stays untouched; plain,
				// dimension-qualified and any-case forms unchanged.
				if (containsWhitespace(pass)
						|| containsWhitespace(buffer)) {
					ShaderLogger.LOGGER.warn("Ignoring malformed flip directive \"" + key
							+ "\" in shaders.properties: expected flip.<pass>.<buffer>");
					return;
				}
				handleBooleanValue(key, value, shouldFlip -> {
					explicitFlips.computeIfAbsent(pass, _pass -> new Object2BooleanOpenHashMap<>())
							.put(buffer, shouldFlip);
				});
			});


			handleWhitespacedListDirective(key, value, "iris.features.required", options -> requiredFeatureFlags = options);
			handleWhitespacedListDirective(key, value, "iris.features.optional", options -> optionalFeatureFlags = options);

			// Parse custom images: image.<name> = <sampler> <pixelFormat> <internalFormat> <pixelType> <clear> <relative> [dimensions...]
			handlePassDirective("image.", key, value, true, imageName -> {
				// image.= names nothing, and image.foo.bar / image.foo/bar
				// store the whole dotted or slash-bearing name as the image
				// key: either lands as a phantom custom image no GLSL name
				// lookup can match, spending one of the 16 image slots.
				// Unlike a pass name, an image identifier has no
				// dimension-qualified form, so any slash is malformed.
				// A whitespace-bearing name (image.foo\ bar, an escaped
				// space in the properties key) is the same phantom: no
				// GLSL identifier contains whitespace. Refuse
				// log-and-drop like the empty profile/screen names
				// and the dotted program. name, before the slot is spent.
				if (imageName.isEmpty() || imageName.indexOf('.') >= 0
						|| imageName.indexOf('/') >= 0
						|| containsWhitespace(imageName)) {
					ShaderLogger.LOGGER.warn("Ignoring malformed image directive \"" + key
							+ "\" in shaders.properties: expected image.<name>");
					return;
				}
				parseCustomImage(imageName, value);
			});

			// Parse buffer objects: bufferObject.<index> = <size> [true <scaleX> <scaleY>]
			handlePassDirective("bufferObject.", key, value, true, indexStr -> {
				parseBufferObject(indexStr, value);
			});

			// Parse custom textures: customTexture.<name> = <path> [type format sizeX [sizeY [sizeZ]] pixelFormat pixelType]
			handlePassDirective("customTexture.", key, value, true, samplerName -> {
				// customTexture.= names nothing, and customTexture.foo.bar /
				// customTexture.foo/bar store the whole dotted or
				// slash-bearing name as the sampler key: either lands as a
				// phantom sampler no GLSL name lookup can match, and
				// acceptCustomTexture below spends a capped slot on it
				// before the name is judged. Unlike a pass name, a sampler
				// identifier has no dimension-qualified form, so any slash
				// is malformed, and a whitespace-bearing name
				// (customTexture.foo\ bar, an escaped space in the
				// properties key) is the same phantom, since no GLSL
				// identifier contains whitespace. Refuse log-and-drop
				// like the empty profile/screen names and the dotted
				// program. name, before the slot is spent.
				// (texture.<stage>.<sampler.extra> is
				// different: it truncates to the first sampler segment.)
				if (samplerName.isEmpty() || samplerName.indexOf('.') >= 0
						|| samplerName.indexOf('/') >= 0
						|| containsWhitespace(samplerName)) {
					ShaderLogger.LOGGER.warn("Ignoring malformed customTexture directive \"" + key
							+ "\" in shaders.properties: expected customTexture.<name>");
					return;
				}
				// An empty value names no texture: parseTextureDefinition
				// would store a phantom empty-path PNGDefinition, and
				// acceptCustomTexture below spends a capped slot on it
				// before the value is judged. Refuse log-and-drop like
				// the empty texture.noise path, before the slot is spent.
				if (asciiStrip(value).isEmpty()) {
					ShaderLogger.LOGGER.warn("Ignoring malformed customTexture directive \"" + key
							+ "\" in shaders.properties: expected a texture path");
					return;
				}
				// Parse before spending the cap slot, like the
				// texture. handler: an invalid raw definition
				// stores nothing, so accepting first let malformed
				// lines spend capped slots and drop later valid
				// textures.
				final TextureDefinition definition = parseTextureDefinition("customTexture." + samplerName, value);
				if (definition != null && acceptCustomTexture(key)) {
					irisCustomTextures.put(samplerName, definition);
					ShaderLogger.LOGGER.debug("[CustomTextures] Parsed customTexture.{} = {}", samplerName, value);
				}
			});

            handlePassDirective("variable.", key, value, true, pass -> {
                // Limit -1 keeps trailing empty segments: without it
                // variable.float.foo. splits to [float, foo] and lands
                // as the genuine foo entry, silently overwriting it
                // depending on order via a distinct Properties key -
                // the alias shape the bufferObject/indirect index
                // handlers refuse. The empty-name check below then
                // also refuses variable.float. itself.
                String[] parts = splitDotKeepTrailing(pass);
                if (parts.length != 2) {
                    ShaderLogger.LOGGER.warn("Custom variables should take the form of `variable.<type>.<name> = <expression>. Ignoring " + key);
                    return;
                }
                // A slash in the name (variable.float.foo/bar) stores
                // a phantom custom variable no GLSL identifier lookup
                // can match: extra dotted segments refuse by arity
                // above and a slash in the type refuses as an unknown
                // type in addVariable, but the name was not judged. A
                // GLSL identifier has no dimension-qualified form, so
                // any slash is malformed, and a whitespace-bearing
                // name (variable.float.foo\ bar, an escaped space in
                // the properties key) is the same phantom, since no
                // GLSL identifier contains whitespace. Refuse
                // log-and-drop like the slash image/customTexture
                // names.
                if (parts[1].isEmpty() || parts[1].indexOf('/') >= 0
                        || containsWhitespace(parts[1])) {
                    ShaderLogger.LOGGER.warn("Custom variables should take the form of `variable.<type>.<name> = <expression>. Ignoring " + key);
                    return;
                }

                customUniforms.addVariable(parts[0], parts[1], value, false);
            });

			handlePassDirective("uniform.", key, value, true, pass -> {
				// Trailing-dot sibling of the variable. handler above:
				// split with limit -1 so uniform.float.foo. refuses
				// by arity instead of aliasing the genuine foo entry.
				String[] parts = splitDotKeepTrailing(pass);
				if (parts.length != 2) {
					ShaderLogger.LOGGER.warn("Custom uniforms sould take the form of `uniform.<type>.<name> = <expression>. Ignoring " + key);
					return;
				}
				// Slash/whitespace-name sibling of the variable.
				// handler above: uniform.float.foo/bar and
				// uniform.float.foo\ bar store a phantom custom
				// uniform no GLSL identifier lookup can match. Refuse
				// log-and-drop; named and any-case forms unchanged.
				if (parts[1].isEmpty() || parts[1].indexOf('/') >= 0
						|| containsWhitespace(parts[1])) {
					ShaderLogger.LOGGER.warn("Custom uniforms should take the form of `uniform.<type>.<name> = <expression>. Ignoring " + key);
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

		// Layout directives parse from the preprocessed text like every other
		// directive (#4064): a pack that gates its screen/profile/slider layout
		// with #if/#else gets the active branch the author wrote, not
		// duplicate-key last-wins over both branches on the raw file.
		// Layout lines
		// themselves are shielded from macro expansion on the way through
		// preprocessing (see preprocessShaderPropertiesSource): their
		// values name options, and an option name is also a macro here,
		// so unshielded screen=BLOOM would lose the BLOOM token.
		preprocessed.forEach((keyObject, valueObject) -> {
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
		if (dhCloudsDeclared) {
			// Parsed and carried on PackDirectives, but no consumer reads
			// it: there is no Distant Horizons cloud seat, so an explicit
			// dhClouds= read as applied while doing nothing. The setting
			// clouds= derives into dhCloudSetting is not a declaration
			// and stays silent.
			inert("dhClouds=" + (dhCloudSetting == CloudSetting.OFF ? "off" : "on"),
					"no Distant Horizons cloud consumer exists");
		}
		if (dhShadowEnabled == OptionalBoolean.TRUE) {
			// Parsed and carried on PackShadowDirectives, but no consumer
			// reads it: there is no Distant Horizons shadow seat, so
			// dhShadow.enabled=true read as applied while doing nothing.
			// false requests exactly the fixed state (no DH shadow) and
			// stays silent, like the other satisfied declarations above.
			inert("dhShadow.enabled=true",
					"no Distant Horizons shadow consumer exists");
		}
		if (voxelizeLightBlocks == OptionalBoolean.TRUE) {
			inert("voxelizeLightBlocks=true", "no light-block voxelization consumer exists");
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
	// families. The blend., alphaTest. and indirect.
	// families fold their prefix (blend. also its target
	// name); profile./profile2./screen. fold their prefix
	// (and the .columns suffix) in the handlers below;
	// the scale. and size.buffer. families fold their
	// known prefix token. Names inside values keep their
	// case.
	private static boolean isKnownKey(String key, String expectedKey) {
		// ASCII case only: equalsIgnoreCase also folds Unicode case,
		// so a long-s or dotless-i spelling (cloud\u017f,
		// part\u0131cles.ordering, \u017fcreen.columns) installed
		// as the known directive instead of warning as an unknown
		// key like other mistyped keys.
		return asciiEqualsIgnoreCase(expectedKey, key);
	}

	private static boolean asciiEqualsIgnoreCase(String expected, String actual) {
		if (expected.length() != actual.length()) {
			return false;
		}
		for (int i = 0; i < expected.length(); i++) {
			if (asciiLower(expected.charAt(i)) != asciiLower(actual.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	private static boolean asciiRegionMatchesIgnoreCase(String value, int offset, String expected) {
		if (offset < 0 || offset + expected.length() > value.length()) {
			return false;
		}
		for (int i = 0; i < expected.length(); i++) {
			if (asciiLower(value.charAt(offset + i)) != asciiLower(expected.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	// Whether a token that already parsed as an int/long carries
	// the canonical decimal spelling Integer/Long.toString would
	// print for that value, checked in place: the three alias
	// guards (indirect buffer, indirect offset, bufferObject
	// index) each materialised that printed copy per directive
	// just to compare it. Canonical is an optional minus (never
	// on zero), then either a single zero or a non-zero digit
	// and any digits; a plus sign, a leading zero and a Unicode
	// digit (which parseInt/parseLong accept) all stay refused,
	// exactly as the printed-copy comparison ruled them. The
	// parse has already bounded the value, so no range check
	// belongs here.
	private static boolean isCanonicalDecimal(String token) {
		int start = token.startsWith("-") ? 1 : 0;
		if (start == token.length()) {
			return false;
		}
		char first = token.charAt(start);
		if (first == '0') {
			return start == 0 && token.length() == 1;
		}
		if (first < '1' || first > '9') {
			return false;
		}
		for (int i = start + 1; i < token.length(); i++) {
			char c = token.charAt(i);
			if (c < '0' || c > '9') {
				return false;
			}
		}
		return true;
	}

	private static char asciiLower(char c) {
		return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
	}

	// Canonical tokens (MIXED, RGBA16F, UNSIGNED_BYTE) are already
	// upper-case, so scan first and hand an unchanged token back
	// as-is instead of building a StringBuilder and a fresh String
	// for every lookup; only a token with an ASCII lower-case
	// letter pays for the copy, seeded with the prefix already
	// scanned. Unicode lookalikes stay unfolded, as before.
	static String asciiUpper(String value) {
		int length = value.length();
		for (int i = 0; i < length; i++) {
			char c = value.charAt(i);
			if (c >= 'a' && c <= 'z') {
				char[] out = new char[length];
				value.getChars(0, i, out, 0);
				out[i] = (char) (c - ('a' - 'A'));
				for (int j = i + 1; j < length; j++) {
					char d = value.charAt(j);
					out[j] = d >= 'a' && d <= 'z' ? (char) (d - ('a' - 'A')) : d;
				}
				return new String(out);
			}
		}
		return value;
	}

	// Single-token directive values (clouds, dhClouds, shadow.culling,
	// the boolean toggles) compared against the raw properties value,
	// so a trailing space or a capitalised spelling (clouds=OFF,
	// sun=TRUE ) logged unrecognized and kept the default, while the
	// neighbouring directives strip/split and case-fold
	// (weather, particles.ordering). Normalise the one token the same way;
	// garbage still warns and keeps the default.
	// The strip bounds are found in place and an all-ASCII token is
	// lower-cased straight out of them, so the common spelling
	// allocates only the result (and an already-canonical token
	// allocates nothing) instead of a stripped copy feeding a
	// lower-cased copy. A token carrying a non-ASCII character
	// keeps the copying path whole, so Unicode folds (a Kelvin
	// sign to k, dotted capital I to i plus combining dot) resolve
	// exactly as before.
	static String singleToken(String value) {
		int start = 0;
		int end = value.length();
		while (start < end && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}
		boolean upper = false;
		for (int i = start; i < end; i++) {
			char c = value.charAt(i);
			if (c > 0x7f) {
				return asciiStrip(value).toLowerCase(Locale.ROOT);
			}
			if (c >= 'A' && c <= 'Z') {
				upper = true;
			}
		}
		if (!upper) {
			return start == 0 && end == value.length() ? value : value.substring(start, end);
		}
		char[] out = new char[end - start];
		for (int i = start; i < end; i++) {
			char c = value.charAt(i);
			out[i - start] = c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
		}
		return new String(out);
	}

	// Properties whitespace is ASCII: String.strip also removes
	// em/ideographic/line-separator and other Unicode spaces (and
	// String.trim removes FS-GS-RS-US controls), so a value padded
	// with one landed as the canonical token/integer/pass override/
	// weather pair/particle ordering even though no properties file
	// can mean that padding. Strip
	// space/tab/CR/LF/VT/FF only (the set strip already removed
	// among ASCII); Unicode padding stays in the token and the
	// directive warns and keeps its default like garbage.
	private static String asciiStrip(String value) {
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
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
	}

	// Edge padding the ASCII strip/split left behind: Unicode
	// whitespace or a control at either end of a token. Interior
	// characters are not judged, so a path name containing a
	// Unicode space still lands.
	private static boolean hasNonAsciiPadding(String token) {
		if (token.isEmpty()) {
			return false;
		}
		char first = token.charAt(0);
		char last = token.charAt(token.length() - 1);
		return Character.isWhitespace(first) || first < 0x20 || first == 0x7f
				|| Character.isWhitespace(last) || last < 0x20 || last == 0x7f;
	}

	// The multi-token directives (the pass directives scale,
	// size.buffer, alphaTest, blend and indirect, and image./
	// bufferObject.) split their value on whitespace: String.strip
	// before the split removed Unicode whitespace and the
	// FS-GS-RS-US controls at the edges, and a token still padded
	// with one landed anyway downstream (Float.parseFloat trims
	// controls itself, AlphaTestFunction.fromString strips), so
	// a padded value stored the canonical override even though
	// properties whitespace is ASCII. Split on ASCII whitespace
	// only and refuse a value whose tokens still carry Unicode
	// or control padding whole, through each handler's existing
	// arity log-and-drop; canonical tokens are unchanged.
	// The tokens are scanned in place instead of split("\\s+"),
	// which compiled the regex on every directive: the strip
	// already removed at the edges exactly the ASCII whitespace
	// set \s matches, so the split's tokens were the maximal
	// non-whitespace runs - one empty token for an empty value -
	// and the padding refusal above is judged on the same runs.
	static String[] asciiSplit(String value) {
		String stripped = asciiStrip(value);
		int length = stripped.length();
		if (length == 0) {
			return new String[] {""};
		}
		// One pass, not count-then-cut plus a padding rescan of
		// every token: the padding ruling is judged while each
		// token is scanned. A single token returns exact-size
		// with no growable array; longer values collect into a
		// presized array that doubles only past its estimate.
		// Character.isWhitespace is true above space only from
		// U+1680 up, so ordinary token characters skip that call.
		int i = 0;
		while (i < length && !isAsciiWhitespace(stripped.charAt(i))) {
			char c = stripped.charAt(i);
			if (c <= ' ' || (c >= 0x1680 && Character.isWhitespace(c))) {
				return new String[0];
			}
			i++;
		}
		if (i == length) {
			return new String[] {stripped};
		}
		String[] parts = new String[Math.max(3, length / 8)];
		int part = 0;
		parts[part++] = stripped.substring(0, i);
		while (i < length) {
			while (i < length && isAsciiWhitespace(stripped.charAt(i))) {
				i++;
			}
			if (i >= length) {
				break;
			}
			int start = i;
			while (i < length && !isAsciiWhitespace(stripped.charAt(i))) {
				char c = stripped.charAt(i);
				if (c <= ' ' || (c >= 0x1680 && Character.isWhitespace(c))) {
					return new String[0];
				}
				i++;
			}
			parts = growSplitParts(parts, part);
			parts[part++] = stripped.substring(start, i);
		}
		return trimSplitParts(parts, part);
	}

	// Shared presize-grow tail for the split helpers below: the
	// estimate covers ordinary directive values, doubling keeps
	// token-dense values linear, and the trim returns the exact
	// length callers judge arity by.
	private static String[] growSplitParts(String[] parts, int part) {
		if (part < parts.length) {
			return parts;
		}
		String[] grown = new String[part * 2];
		System.arraycopy(parts, 0, grown, 0, part);
		return grown;
	}

	private static String[] trimSplitParts(String[] parts, int part) {
		if (part == parts.length) {
			return parts;
		}
		String[] trimmed = new String[part];
		System.arraycopy(parts, 0, trimmed, 0, part);
		return trimmed;
	}

	// The twelve whitespace-name refusals above judged a directive name
	// through a chars().anyMatch/noneMatch stream pipeline on every
	// pack load. This in-place scan judges the same UTF-16 code units
	// chars() streamed, with the same Character.isWhitespace ruling -
	// so NBSP and zero-width space stay accepted exactly as before -
	// without building a stream per name.
	static boolean containsWhitespace(String value) {
		for (int i = 0; i < value.length(); i++) {
			if (Character.isWhitespace(value.charAt(i))) {
				return true;
			}
		}
		return false;
	}

	// The split sites asciiSplit does not cover (weather and
	// texture. values and texture definitions) keep their exact
	// String.split("\\s+") ruling - no Unicode-padding refusal,
	// limit 0 drops trailing empties - but the compiled pattern's
	// split still built a Matcher and a growable list and ran the
	// regex engine over every directive value on pack load. The
	// \\s set is exactly isAsciiWhitespace's six characters, so
	// the tokens are the segments between maximal whitespace
	// runs, scanned in place: a leading run yields a leading
	// empty token, trailing empties drop, the empty value is one
	// empty token and an all-whitespace value is the empty array,
	// exactly as the pattern split ruled.
	static String[] splitWhitespace(String value) {
		int length = value.length();
		int i = 0;
		while (i < length && !isAsciiWhitespace(value.charAt(i))) {
			i++;
		}
		if (i == length) {
			return new String[] {value};
		}
		// One pass into the shared presize-grow array instead of
		// counting segments, then rescanning to cut them. The
		// leading segment (empty when the value opens with
		// whitespace) is kept, trailing empties never materialise,
		// and an all-whitespace value's sole empty segment drops
		// to the empty array, as the pattern split ruled.
		String[] parts = new String[Math.max(3, length / 8)];
		int part = 0;
		parts[part++] = value.substring(0, i);
		while (i < length) {
			while (i < length && isAsciiWhitespace(value.charAt(i))) {
				i++;
			}
			int start = i;
			while (i < length && !isAsciiWhitespace(value.charAt(i))) {
				i++;
			}
			if (start < length) {
				parts = growSplitParts(parts, part);
				parts[part++] = value.substring(start, i);
			}
		}
		if (part == 1 && parts[0].isEmpty()) {
			return new String[0];
		}
		return trimSplitParts(parts, part);
	}

	// The texture. sampler name keeps only its first dot segment,
	// but splitDot built the segment array and a copy of every
	// segment after the first just to read element 0, on every
	// texture directive on pack load. The first segment ends at
	// the first dot, so scan for it in place: a dotless name is
	// returned as-is and a dotted one pays one substring copy.
	// Rulings match splitDot(value)[0] exactly, including the
	// all-dots name, whose split is the empty array (trailing
	// empties drop at limit 0) and whose element 0 threw.
	static String firstDotSegment(String value) {
		int dot = value.indexOf('.');
		if (dot < 0) {
			return value;
		}
		if (dot == 0) {
			for (int i = 1; i < value.length(); i++) {
				if (value.charAt(i) != '.') {
					return "";
				}
			}
			throw new ArrayIndexOutOfBoundsException(0);
		}
		return value.substring(0, dot);
	}

	// The variable./uniform. pass names split on dots with
	// limit -1, keeping trailing empties so float.foo. refuses
	// by arity. The compiled pattern's split paid the same
	// Matcher/list/regex cost per directive as splitWhitespace
	// above; the segments between single dots are scanned in
	// place instead, empties kept exactly as limit -1 ruled.
	static String[] splitDotKeepTrailing(String value) {
		int length = value.length();
		int dot = value.indexOf('.');
		if (dot < 0) {
			return new String[] {value};
		}
		// indexOf jumps between dots in one pass into the shared
		// presize-grow array, instead of counting dots scalarly
		// and rescanning to cut the segments.
		String[] parts = new String[Math.max(3, length / 12)];
		int part = 0;
		int start = 0;
		while (true) {
			parts = growSplitParts(parts, part);
			parts[part++] = value.substring(start, dot);
			start = dot + 1;
			dot = value.indexOf('.', start);
			if (dot < 0) {
				parts = growSplitParts(parts, part);
				parts[part++] = value.substring(start, length);
				break;
			}
		}
		return trimSplitParts(parts, part);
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

	// The one integer token, stripped like the boolean toggles'
	// singleToken: a trailing space or tab on fallbackTex or a
	// screen column count warned and kept the default while every
	// neighbouring directive strips or splits its value.
	private boolean handleIntDirective(String key, String value, String expectedKey, Consumer<Integer> handler) {
		if (!isKnownKey(key, expectedKey)) {
			return false;
		}

		handledKeys.add(key);

		try {
            final int result = parsePlainInt(asciiStrip(value));

			handler.accept(result);
		} catch (NumberFormatException nex) {
			ShaderLogger.LOGGER.warn("Unexpected value for integer key " + key + " in shaders.properties: got " + value + ", but expected an integer");
		}

		return true;
	}

	// The integer directives (fallbackTex, screen columns) write plain
	// integers, like the size.buffer/PackFont-width siblings:
	// Integer.parseInt alone also accepts a leading + (+3) and
	// non-ASCII digits (Arabic-Indic, fullwidth), installing each as
	// the canonical value instead of refusing log-and-drop like other
	// garbled integers. Optional - then ASCII digits only; plain
	// forms (3, 03, -1) and overflow refusal are unchanged, and the
	// column-count range check below still judges the value.
	private static int parsePlainInt(String text) {
		// Accumulate in the validation scan instead of rescanning
		// the same digits with Integer.parseInt. Overflow is
		// remembered, not thrown at once: a non-digit later in the
		// token still refuses as not plain, exactly as the
		// scan-first form ruled, and only an all-digit overflow
		// keeps parseInt's "For input string" message.
		// Accumulating negatively keeps Integer.MIN_VALUE
		// reachable, as parseInt ruled.
		int start = text.startsWith("-") ? 1 : 0;
		if (start == text.length()) {
			throw new NumberFormatException("not a plain integer: " + text);
		}
		boolean negative = start == 1;
		int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
		int multmin = limit / 10;
		int result = 0;
		boolean overflow = false;
		for (int i = start; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c < '0' || c > '9') {
				throw new NumberFormatException("not a plain integer: " + text);
			}
			if (!overflow) {
				int digit = c - '0';
				if (result < multmin) {
					overflow = true;
				} else {
					result *= 10;
					if (result < limit + digit) {
						overflow = true;
					} else {
						result -= digit;
					}
				}
			}
		}
		if (overflow) {
			throw new NumberFormatException("For input string: \"" + text + "\"");
		}
		return negative ? result : -result;
	}

	// One screen column count, or null (with the sibling integer warning)
	// when the value is non-numeric, non-positive, or absurd; see
	// MAX_SCREEN_COLUMNS. A refused count stores nothing, so the screen
	// keeps its absent-value default instead of a layout-breaking count.
	private static Integer parseColumnCount(String key, String value) {
		final int result;
		try {
            result = parsePlainInt(asciiStrip(value));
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
		// ASCII case only, like isKnownKey above: a long-s
		// \u017fcreen.<name>.columns or screen.<name>.column\u017f
		// is an unknown key, not this directive.
		if (asciiRegionMatchesIgnoreCase(key, 0, "screen.")
				&& asciiRegionMatchesIgnoreCase(key, key.length() - ".columns".length(),
						".columns")) {
			handledKeys.add(key);
            final int substrBegin = "screen.".length();
            final int substrEnd = key.length() - ".columns".length();

			if (substrEnd <= substrBegin) {
				// screen..columns names no sub-screen. Refuse it here
				// (handled, so it cannot fall through to the screen.
				// list handler and land as a phantom ".columns"
				// sub-screen), like the malformed program. keys.
				ShaderLogger.LOGGER.warn("Ignoring malformed screen columns directive \"" + key
						+ "\" in shaders.properties: expected screen.<name>.columns");
				return true;
			}

            final String affixStrippedKey = key.substring(substrBegin, substrEnd);

			// screen.foo.bar.columns names no sub-screen either:
			// stored as-is it lands as a phantom dotted-name
			// column-count key no menu entry can select, the
			// dotted sibling of the empty name above (this
			// handler claims the key before the screen. list
			// handler can judge it). A slash in the name
			// (screen.foo/bar.columns) is the same phantom: a
			// sub-screen name has no dimension-qualified form,
			// so any slash is malformed. A whitespace-bearing
			// name (screen.foo\ bar.columns, an escaped space
			// in the properties key) is the same phantom: no
			// sub-screen name contains whitespace. Refuse
			// log-and-drop here; named and any-case forms are
			// unchanged.
			if (affixStrippedKey.indexOf('.') >= 0
					|| affixStrippedKey.indexOf('/') >= 0
					|| containsWhitespace(affixStrippedKey)) {
				ShaderLogger.LOGGER.warn("Ignoring malformed screen columns directive \"" + key
						+ "\" in shaders.properties: expected screen.<name>.columns");
				return true;
			}

			Integer columns = parseColumnCount(key, value);
			if (columns != null) {
				handler.accept(affixStrippedKey, columns);
			}

			return true;
		}

		return false;
	}

	// scale. / size.buffer. / alphaTest. / blend. / indirect. name no
	// pass, but each handler keyed its override map by the empty
	// string - a phantom entry no program lookup can ever match.
	// Refuse log-and-drop, like the empty profile/screen/image
	// names; one warn line per malformed directive.
	private boolean refuseEmptyPassName(String key, String pass) {
		if (!pass.isEmpty()) {
			return false;
		}
		ShaderLogger.LOGGER.warn("Ignoring directive \"" + key
				+ "\" in shaders.properties: empty pass name");
		return true;
	}

	// A dot in a scale. / size.buffer. / alphaTest. / indirect. name
	// (scale.composite.foo) keys the override map by a dotted name no
	// program or buffer lookup can ever match - the phantom-entry
	// shape above, one segment later. program.<name>.enabled already
	// refuses a dot in the program name, and blend. routes dotted
	// keys to its per-buffer form, so only these four handlers check
	// here. Dimension-qualified names (world0/composite) carry no dot
	// and are unchanged.
	private boolean refuseDottedPassName(String key, String pass) {
		if (pass.indexOf('.') < 0) {
			return false;
		}
		ShaderLogger.LOGGER.warn("Ignoring directive \"" + key
				+ "\" in shaders.properties: dotted pass name \"" + pass + "\"");
		return true;
	}

	// A leading or trailing slash in a scale. / size.buffer. /
	// alphaTest. / blend. / indirect. name (scale./composite,
	// alphaTest.composite/, blend./composite.colortex0) keys the
	// override map by a name no program or buffer lookup can ever
	// match - the phantom-entry shape above.
	// program.<name>.enabled already refuses a leading/trailing
	// slash in the program name; these handlers refuse empty (and,
	// except blend., dotted) names but not this one.
	// Dimension-qualified names (world0/composite) carry the
	// slash inside and are unchanged, as are plain names. A
	// doubled interior slash (world0//composite) is the same
	// phantom with an empty dimension segment, so it refuses
	// here too.
	private boolean refuseSlashEdgedPassName(String key, String pass) {
		if (!pass.startsWith("/") && !pass.endsWith("/") && !pass.contains("//")) {
			return false;
		}
		ShaderLogger.LOGGER.warn("Ignoring directive \"" + key
				+ "\" in shaders.properties: slash-edged pass name \"" + pass + "\"");
		return true;
	}

	// A whitespace-bearing scale. / size.buffer. / alphaTest. /
	// indirect. name (scale.foo\ bar, an escaped space in the
	// properties key) keys the override map by a name no program
	// or buffer lookup can ever match - the phantom-entry shape
	// above. These handlers refuse empty, dotted and slash-edged
	// names but not this one. Dimension-qualified names
	// (world0/composite) carry no whitespace and are unchanged,
	// as are plain names.
	private boolean refuseWhitespacePassName(String key, String pass) {
		if (!containsWhitespace(pass)) {
			return false;
		}
		ShaderLogger.LOGGER.warn("Ignoring directive \"" + key
				+ "\" in shaders.properties: whitespace pass name \"" + pass + "\"");
		return true;
	}

	private void handlePassDirective(String prefix, String key, String value, Consumer<String> handler) {
		handlePassDirective(prefix, key, value, false, handler);
	}

	// A fixed known prefix in any ASCII case (blend., alphaTest.,
	// indirect., scale. and size.buffer. today): the segment
	// after the prefix is a program or buffer name and keeps its
	// case, only the known token itself folds. ASCII only:
	// regionMatches(ignoreCase) also folds Unicode case, so a
	// long-s alphaTe\u017ft. or dotless-i \u0131ndirect. prefix
	// installed as the known directive instead of warning as an
	// unknown key like any other mistyped prefix.
	private void handlePassDirective(String prefix, String key, String value,
			boolean anyCasePrefix, Consumer<String> handler) {
		boolean matches = anyCasePrefix
				? asciiPrefixMatchesIgnoreCase(key, prefix)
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
		// Only the known program. prefix and .enabled suffix tokens
		// fold case; the program name between them keeps its case.
		if (!key.regionMatches(true, 0, prefix, 0, prefix.length())) {
			return;
		}
		handledKeys.add(key);
		final String suffix = ".enabled";
		if (!key.regionMatches(true, key.length() - suffix.length(), suffix, 0, suffix.length())
				|| key.length() <= prefix.length() + suffix.length()) {
			ShaderLogger.LOGGER.warn("Ignoring malformed program directive \"" + key
					+ "\" in shaders.properties: expected program.<program>.enabled");
			return;
		}
		final String program = key.substring(prefix.length(), key.length() - suffix.length());
		// A whitespace-bearing name (program.foo\ bar.enabled, an
		// escaped space in the properties key) is the same phantom
		// as the empty/dotted/slash-edged names below: no program
		// name contains whitespace, so the gate could never match
		// a program lookup. Refuse log-and-drop here; plain,
		// dimension-qualified and any-case forms are unchanged.
		if (program.isEmpty() || program.indexOf('.') >= 0
				|| program.startsWith("/") || program.endsWith("/")
				|| program.contains("//")
				|| containsWhitespace(program)) {
			ShaderLogger.LOGGER.warn("Ignoring malformed program directive \"" + key
					+ "\" in shaders.properties: bad program name \"" + program + "\"");
			return;
		}
		// An empty/ASCII-blank gate expression names no
		// condition: stored verbatim it evaluates as true
		// downstream (ProgramEnablement reads an ASCII-blank
		// expression as an open gate), so an any-case
		// duplicate key (PROGRAM.composite.enabled= after
		// program.composite.enabled=false, a distinct
		// Properties key) silently overwrote the genuine
		// gate and ran the program unconditionally. Refuse
		// log-and-drop like the empty texture.noise and
		// texture./customTexture. values. ASCII blank only:
		// String.isBlank also reads Unicode spaces as blank,
		// so a Unicode-whitespace-only value was dropped
		// here even though properties whitespace is ASCII
		// and ProgramEnablement already asciiTrims - that
		// value is a literal malformed gate downstream and
		// evaluates false, so it is stored verbatim like a
		// named, dimension-qualified or compound expression.
		if (asciiStrip(value).isEmpty()) {
			ShaderLogger.LOGGER.warn("Ignoring malformed program directive \"" + key
					+ "\" in shaders.properties: expected program.<program>.enabled=<expression>");
			return;
		}
		handler.accept(program);
	}

	// "".split("\\s+") is [""] and leading whitespace yields a leading "",
	// so empty tokens are dropped: an empty directive means an empty
	// list (an empty screen, no phantom feature flag), not one phantom
	// empty element. Lists are whitespace-separated like every
	// neighbouring directive, so a tab separates two options instead of
	// joining them into one phantom token that never matches. The
	// surviving tokens are exactly the maximal runs of non-\\s
	// characters, so scan for those runs in place instead of building
	// a regex Matcher and a token array only to filter its empties
	// back out on every list directive at pack load. \\s is exactly
	// space, tab, newline, vertical tab, form feed and carriage
	// return - NBSP and other Unicode spaces stay inside a token,
	// exactly as the regex split ruled.
	private static List<String> splitWhitespacedList(String value) {
		// Presize only long lists; short values keep the lazy
		// default backing array.
		final List<String> elements = value.length() > 64
				? new ArrayList<>(value.length() / 16)
				: new ArrayList<>();
		int length = value.length();
		int i = 0;
		while (i < length) {
			while (i < length && isRegexWhitespace(value.charAt(i))) {
				i++;
			}
			int start = i;
			while (i < length && !isRegexWhitespace(value.charAt(i))) {
				i++;
			}
			if (i > start) {
				elements.add(value.substring(start, i));
			}
		}
		return elements;
	}

	private static boolean isRegexWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\u000B'
				|| c == '\f' || c == '\r';
	}

	private void handleWhitespacedListDirective(String key, String value, String expectedKey, Consumer<List<String>> handler) {
		if (!isKnownKey(key, expectedKey)) {
			return;
		}

		handledKeys.add(key);

		handler.accept(splitWhitespacedList(value));
	}

	// Only profile./profile2./screen. use this handler: the
	// known prefix folds ASCII case (PROFILE.High, SCREEN.Sub),
	// the profile/screen name after it keeps its case. ASCII
	// only: regionMatches(ignoreCase) also folds Unicode case,
	// so a dotless-i prof\u0131le.High or long-s
	// \u017fcreen.Sub installed as the known list instead of
	// warning as an unknown key like other mistyped keys.
	private void handlePrefixedWhitespacedListDirective(String prefix, String key, String value, BiConsumer<String, List<String>> handler) {
		if (asciiPrefixMatchesIgnoreCase(key, prefix)) {
			handledKeys.add(key);
            final String prefixStrippedKey = key.substring(prefix.length());

			// profile.= / profile2.= / screen.= name nothing: storing
			// them lands a phantom empty-name profile or sub-screen
			// no menu entry can select. Refuse log-and-drop, like
			// the malformed program. keys; named entries unchanged.
			if (prefixStrippedKey.isEmpty()) {
				ShaderLogger.LOGGER.warn("Ignoring malformed directive \"" + key
						+ "\" in shaders.properties: expected " + prefix + "<name>");
				return;
			}

			// profile.foo.bar / profile2.foo.bar / screen.foo.bar name
			// nothing either: storing them lands a phantom dotted-name
			// profile or sub-screen no menu entry can select, the
			// dotted-name shape the program./scale./flip. handlers
			// refuse. Refuse log-and-drop; named entries unchanged.
			// (screen.<name>.columns never reaches here - the affixed
			// column-count handler claims it first.)
			if (prefixStrippedKey.indexOf('.') >= 0) {
				ShaderLogger.LOGGER.warn("Ignoring malformed directive \"" + key
						+ "\" in shaders.properties: expected " + prefix + "<name>");
				return;
			}

			// profile.foo/bar / profile2./foo / screen.foo/ name
			// nothing either: a profile/screen name has no
			// dimension-qualified form, so a slash lands a phantom
			// slash-bearing profile or sub-screen no menu entry
			// can select, the slash sibling of the dotted name
			// above. Refuse log-and-drop; named entries unchanged.
			if (prefixStrippedKey.indexOf('/') >= 0) {
				ShaderLogger.LOGGER.warn("Ignoring malformed directive \"" + key
						+ "\" in shaders.properties: expected " + prefix + "<name>");
				return;
			}

			// profile.foo\ bar / profile2.foo\ bar / screen.foo\ bar
			// (an escaped space in the properties key, tab escape
			// the same) name nothing either: references to a
			// profile or sub-screen are whitespace-separated
			// tokens, so a whitespace-bearing name lands a phantom
			// profile or sub-screen no menu entry can select, the
			// whitespace sibling of the dotted/slash names above.
			// Refuse log-and-drop; named entries unchanged.
			if (containsWhitespace(prefixStrippedKey)) {
				ShaderLogger.LOGGER.warn("Ignoring malformed directive \"" + key
						+ "\" in shaders.properties: expected " + prefix + "<name>");
				return;
			}

			handler.accept(prefixStrippedKey, splitWhitespacedList(value));
		}
	}

	private static boolean asciiPrefixMatchesIgnoreCase(String key, String prefix) {
		if (key.length() < prefix.length()) {
			return false;
		}
		for (int i = 0; i < prefix.length(); i++) {
			char a = key.charAt(i);
			char b = prefix.charAt(i);
			if (a >= 'A' && a <= 'Z') {
				a = (char) (a + ('a' - 'A'));
			}
			if (b >= 'A' && b <= 'Z') {
				b = (char) (b + ('a' - 'A'));
			}
			if (a != b) {
				return false;
			}
		}
		return true;
	}

	// The two-arg families (texture./flip.) fold their known
	// prefix in any ASCII case like blend.: TEXTURE.deferred.<sampler>
	// and FLIP.composite.<buffer> mean the canonical directives,
	// while stage/pass/sampler/buffer names keep their case.
	// ASCII only, like handlePassDirective above: a dotless-i
	// fl\u0131p. prefix stays an unknown key.
	private void handleTwoArgDirective(String prefix, String key, String value,
			boolean anyCasePrefix, BiConsumer<String, String> handler) {
		boolean matches = anyCasePrefix
				? asciiPrefixMatchesIgnoreCase(key, prefix)
				: key.startsWith(prefix);
		if (matches) {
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

			// An empty segment names nothing: texture.<stage>. stored
			// a phantom empty-sampler patching entry (and spent a
			// custom-texture cap slot), and flip..buffer /
			// flip.<pass>. stored phantom empty pass/buffer flips no
			// lookup can match. Refuse log-and-drop, like the empty
			// profile/screen/image/pass names; named segments,
			// including dotted sampler names, are unchanged. (An
			// empty texture stage was already refused downstream by
			// TextureStage.parse; it now takes this same warning.)
			if (stage.isEmpty() || sampler.isEmpty() || sampler.startsWith(".")) {
				ShaderLogger.LOGGER.warn("Malformed directive key " + "\"" + key + "\""
						+ " (expected " + prefix + "<stage>.<name>), ignoring: " + value);
				return;
			}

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

		// Strip before splitting, like every neighbouring multi-token
		// handler (scale./blend./indirect. and the raw texture form):
		// an escaped leading space otherwise yields a leading empty
		// token that shifts every field - the sampler reads as absent
		// and the format tokens land one slot late. ASCII whitespace
		// only (asciiSplit): String.strip also removed Unicode
		// whitespace and FS-GS-RS-US, and Float.parseFloat trims a
		// control-padded dimension token itself, so a padded value
		// landed as the canonical image, spending a cap slot.
		final String[] parts = asciiSplit(value);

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

			// A dotted or slash-bearing sampler name
			// (image.foo = bar.baz / bar/baz ...) names no sampler:
			// stored as-is it lands as a phantom sampler no GLSL
			// identifier lookup can match, spending one of the 16
			// image slots - the value-side sibling of the dotted/
			// slash image name refused in the image. handler. A
			// sampler identifier has no dimension-qualified form,
			// so any slash is malformed. Refuse log-and-drop here;
			// named and none/null forms are unchanged.
			if (samplerName != null && (samplerName.indexOf('.') >= 0
					|| samplerName.indexOf('/') >= 0)) {
				ShaderLogger.LOGGER.error("Invalid custom image sampler name for {}: {} (expected a plain sampler name or none), ignoring",
						imageName, samplerName);
				return;
			}

			// ASCII-only upper-casing on all three parses: the format names
			// are ASCII, and String.toUpperCase also folds Unicode case, so a
			// dotless-i spelling (red_\u0131nteger) or a long-s spelling
			// (rgba8_\u017fnorm, un\u017figned_byte) installed as the canonical
			// format instead of dropping as invalid like any other mistyped
			// token. InternalTextureFormat.fromString already ASCII-folds
			// internally; upper-casing here first defeated that.
			final Optional<PixelFormat> pixelFormatOpt = PixelFormat.fromString(asciiUpper(parts[1]));
			if (!pixelFormatOpt.isPresent()) {
				ShaderLogger.LOGGER.error("Invalid pixel format for custom image {}: {}", imageName, parts[1]);
				return;
			}
			final PixelFormat pixelFormat = pixelFormatOpt.get();

			final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(asciiUpper(parts[2]));
			if (!internalFormatOpt.isPresent()) {
				ShaderLogger.LOGGER.error("Invalid internal format for custom image {}: {}", imageName, parts[2]);
				return;
			}
			final InternalTextureFormat internalFormat = internalFormatOpt.get();

			final Optional<PixelType> pixelTypeOpt = PixelType.fromString(asciiUpper(parts[3]));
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
				int width = parsePlainInt(parts[6]);
				imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_1D, pixelFormat, internalFormat, pixelType, width, 1, 1, clear, false, 1.0f, 1.0f);
			} else if (parts.length == 8) {
				if (relative) {
					// Relative 2D: relativeWidth relativeHeight
					float relativeWidth = parsePlainFloat(parts[6]);
					float relativeHeight = parsePlainFloat(parts[7]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_2D, pixelFormat, internalFormat, pixelType, 0, 0, 1, clear, true, relativeWidth, relativeHeight);
				} else {
					// Absolute 2D: width height
					int width = parsePlainInt(parts[6]);
					int height = parsePlainInt(parts[7]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_2D, pixelFormat, internalFormat, pixelType, width, height, 1, clear, false, 1.0f, 1.0f);
				}
			} else if (parts.length == 9) {
				if (relative) {
					// Relative 3D: relativeWidth relativeHeight depth
					// (X/Y scale with the view, depth stays absolute)
					float relativeWidth = parsePlainFloat(parts[6]);
					float relativeHeight = parsePlainFloat(parts[7]);
					int depth = parsePlainInt(parts[8]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_3D, pixelFormat, internalFormat, pixelType, 0, 0, depth, clear, true, relativeWidth, relativeHeight);
				} else {
					// Absolute 3D: width height depth
					int width = parsePlainInt(parts[6]);
					int height = parsePlainInt(parts[7]);
					int depth = parsePlainInt(parts[8]);
					imageInfo = new ImageInformation(imageName, samplerName, TextureType.TEXTURE_3D, pixelFormat, internalFormat, pixelType, width, height, depth, clear, false, 1.0f, 1.0f);
				}
			} else {
				ShaderLogger.LOGGER.error("Invalid custom image directive for {}: expected dimensions", imageName);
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
		} catch (IllegalArgumentException e) {
			// ImageInformation refuses a non-positive/non-finite extent in
			// its constructor; log-and-drop the directive like the other
			// malformed seats instead of letting it throw out of the scan
			// or fail later in the plan's CustomImageSpec constructor.
			ShaderLogger.LOGGER.error("Invalid dimensions for custom image {}: {}, ignoring", imageName, e.getMessage());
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

			// Only the canonical spelling names a buffer:
			// bufferObject.01 / bufferObject.+1 / bufferObject.-0
			// parse to 1/1/0 and silently overwrite the canonical
			// bufferObject.1/0 entry depending on file order, the
			// alias shape the per-buffer blend target already
			// refuses for colortex01/colortex+1. Refuse
			// log-and-drop; canonical 0-8 and the reserved-range
			// refusal below are unchanged.
			if (!isCanonicalDecimal(indexStr)) {
				ShaderLogger.LOGGER.error("Invalid buffer object index \"" + indexStr
						+ "\": expected bufferObject.<0-8>");
				return;
			}

			if (index < 0 || index > 8) {
				ShaderLogger.LOGGER.error("SSBO index " + index + " is outside 0-8, buffers 9+ are reserved");
				return;
			}

			// Strip before splitting, like parseCustomImage above: an
			// escaped leading space otherwise makes the size token the
			// empty string and the whole directive drops. ASCII
			// whitespace only (asciiSplit): String.strip also removed
			// Unicode whitespace and FS-GS-RS-US, and Float.parseFloat
			// trims a control-padded scale token itself, so a padded
			// value landed as the canonical buffer - and a padded
			// zero removed an earlier canonical entry.
			final String[] parts = asciiSplit(value);

			if (parts.length < 1) {
				ShaderLogger.LOGGER.error("Invalid buffer object directive for index " + index + ": expected size");
				return;
			}

			final int size = parsePlainInt(parts[0]);

			// Size < 1 means the shader dev intended to disable the buffer.
			// Remove any earlier entry for this index instead of only
			// returning: an any-case duplicate key
			// (BUFFEROBJECT.0=0 after bufferObject.0=1024, a distinct
			// Properties key) is a genuine later directive, and
			// dropping it silently kept the buffer allocated.
			if (size < 1) {
				bufferObjects.remove(index);
				return;
			}

			ShaderStorageInfo info;

			if (parts.length == 1) {
				// Absolute: size only
				info = new ShaderStorageInfo(size, false, 1.0f, 1.0f);
			} else if (parts.length == 4 && asciiEqualsIgnoreCase("true", parts[1])) {
				// Relative: size true scaleX scaleY. The scales are
				// plain decimal, like the scale.<pass> sibling:
				// parsePlainFloat refuses Java spellings (0.5f,
				// 0x1.0p-1, +0.5) log-and-drop instead of installing
				// them as canonical. parseFloat also accepts
				// NaN/Infinity (and overflow such as 1e999 becomes
				// Infinity); a non-finite or non-positive scale stored
				// as-is only fails later at allocation, like the custom
				// image relative dimensions refused above. Refuse it
				// here, log-and-drop. Scales above 1 stay accepted.
				float scaleX = parsePlainFloat(parts[2]);
				float scaleY = parsePlainFloat(parts[3]);
				if (!Float.isFinite(scaleX) || scaleX <= 0.0f
						|| !Float.isFinite(scaleY) || scaleY <= 0.0f) {
					ShaderLogger.LOGGER.error("Invalid relative scale for bufferObject." + index
							+ ": scaleX=" + parts[2] + " scaleY=" + parts[3]
							+ " (must be finite and positive), ignoring");
					return;
				}
				info = new ShaderStorageInfo(size, true, scaleX, scaleY);
			} else if (parts.length == 4 && asciiEqualsIgnoreCase("false", parts[1])) {
				// ASCII case only, like the known keys above:
				// equalsIgnoreCase also folds Unicode case, so a
				// long-s fal\u017fe installed an absolute buffer
				// instead of dropping as an unsupported value like
				// any other mistyped flag.
				// Absolute with explicit relative=false; scales parsed but unused
				parsePlainFloat(parts[2]);
				parsePlainFloat(parts[3]);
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
		// Format/type tokens fold ASCII-only below (asciiUpper):
		// String.toUpperCase also folds dotless-i/long-s, so a
		// Unicode spelling installed instead of dropping as invalid.
		// Any run of whitespace separates the tokens, as in parseCustomImage and
		// parseBufferObject: a double space or a tab no longer shifts the fields.
		final String[] parts = splitWhitespace(asciiStrip(value));

		// A token still carrying Unicode/control edge padding
		// (String.strip used to remove it from the value ends and
		// land the canonical definition) refuses whole; interior-
		// Unicode path names are unchanged.
		for (String part : parts) {
			if (hasNonAsciiPadding(part)) {
				ShaderLogger.LOGGER.warn("Ignoring texture directive for {}: expected a texture path", key);
				return null;
			}
		}

		if (parts.length == 1) {
			// PNG texture - just a path. The stripped token, as the
			// raw forms below take parts[0]: the raw value kept any
			// trailing padding as part of a dead path, and an empty
			// value ("".split is [""]) landed as a phantom
			// empty-path texture. Callers refuse empty values
			// before spending a cap slot; this keeps the parser
			// itself honest.
			if (parts[0].isEmpty()) {
				ShaderLogger.LOGGER.warn("Ignoring texture directive for {}: expected a texture path", key);
				return null;
			}
			return new TextureDefinition.PNGDefinition(parts[0]);
		}

		// The declared type must match the arity's dimension count:
		// a 6-part TEXTURE_2D stored sizeY=0 (and a 7-part TEXTURE_3D
		// sizeZ=0), which only failed at allocation, while a 7/8-part
		// TEXTURE_1D silently ignored the extra dimensions. Refuse the
		// mismatch here, log-and-drop like the size seats below. An
		// unknown type name falls through to the branches' own error.
		if (parts.length >= 6 && parts.length <= 8) {
			final Optional<TextureType> declared = TextureType.fromString(asciiUpper(parts[1]));
			if (declared.isPresent() && !rawTextureArityMatches(parts.length, declared.get())) {
				ShaderLogger.LOGGER.error("Invalid texture type for {}: {} does not match {} dimension(s) in {}",
						key, parts[1], parts.length - 5, value);
				return null;
			}
		}

		try {
			if (parts.length == 6) {
				// 1D raw texture: path type format sizeX pixelFormat pixelType
				final Optional<TextureType> targetOpt = TextureType.fromString(asciiUpper(parts[1]));
				if (!targetOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid texture type for {}: {}", key, parts[1]);
					return null;
				}

				final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(asciiUpper(parts[2]));
				if (!internalFormatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid internal format for {}: {}", key, parts[2]);
					return null;
				}

				final Optional<PixelFormat> formatOpt = PixelFormat.fromString(asciiUpper(parts[4]));
				if (!formatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel format for {}: {}", key, parts[4]);
					return null;
				}

				final Optional<PixelType> pixelTypeOpt = PixelType.fromString(asciiUpper(parts[5]));
				if (!pixelTypeOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel type for {}: {}", key, parts[5]);
					return null;
				}

				final int sizeX = parsePlainInt(parts[3]);
				if (sizeX <= 0) {
					ShaderLogger.LOGGER.error("Invalid texture size for {}: {} (must be positive)", key, value);
					return null;
				}

				return new TextureDefinition.RawDefinition(parts[0], targetOpt.get(), internalFormatOpt.get(),
						sizeX, 0, 0, formatOpt.get(), pixelTypeOpt.get());

			} else if (parts.length == 7) {
				// 2D raw texture: path type format sizeX sizeY pixelFormat pixelType
				final Optional<TextureType> targetOpt = TextureType.fromString(asciiUpper(parts[1]));
				if (!targetOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid texture type for {}: {}", key, parts[1]);
					return null;
				}

				final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(asciiUpper(parts[2]));
				if (!internalFormatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid internal format for {}: {}", key, parts[2]);
					return null;
				}

				final Optional<PixelFormat> formatOpt = PixelFormat.fromString(asciiUpper(parts[5]));
				if (!formatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel format for {}: {}", key, parts[5]);
					return null;
				}

				final Optional<PixelType> pixelTypeOpt = PixelType.fromString(asciiUpper(parts[6]));
				if (!pixelTypeOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel type for {}: {}", key, parts[6]);
					return null;
				}

				final int sizeX = parsePlainInt(parts[3]);
				final int sizeY = parsePlainInt(parts[4]);
				if (sizeX <= 0 || sizeY <= 0) {
					ShaderLogger.LOGGER.error("Invalid texture size for {}: {} (must be positive)", key, value);
					return null;
				}

				return new TextureDefinition.RawDefinition(parts[0], targetOpt.get(), internalFormatOpt.get(),
						sizeX, sizeY, 0, formatOpt.get(), pixelTypeOpt.get());

			} else if (parts.length == 8) {
				// 3D raw texture: path type format sizeX sizeY sizeZ pixelFormat pixelType
				final Optional<TextureType> targetOpt = TextureType.fromString(asciiUpper(parts[1]));
				if (!targetOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid texture type for {}: {}", key, parts[1]);
					return null;
				}

				final Optional<InternalTextureFormat> internalFormatOpt = InternalTextureFormat.fromString(asciiUpper(parts[2]));
				if (!internalFormatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid internal format for {}: {}", key, parts[2]);
					return null;
				}

				final Optional<PixelFormat> formatOpt = PixelFormat.fromString(asciiUpper(parts[6]));
				if (!formatOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel format for {}: {}", key, parts[6]);
					return null;
				}

				final Optional<PixelType> pixelTypeOpt = PixelType.fromString(asciiUpper(parts[7]));
				if (!pixelTypeOpt.isPresent()) {
					ShaderLogger.LOGGER.error("Invalid pixel type for {}: {}", key, parts[7]);
					return null;
				}

				final int sizeX = parsePlainInt(parts[3]);
				final int sizeY = parsePlainInt(parts[4]);
				final int sizeZ = parsePlainInt(parts[5]);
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

	// The alphaTest.<pass> reference is plain decimal, like the
	// scale./size.buffer siblings: Float.parseFloat also accepts
	// Java spellings - an f/d suffix (0.5f), a hex float
	// (0x1.0p-1) and a leading + (+0.5) - so a garbled reference
	// installed as the canonical alpha test instead of refusing
	// log-and-drop like other garbled values. NaN/Infinity still
	// parse here and refuse in the finite check exactly as
	// before; plain forms (.5, 5e-1, -0.5, 1.5) are unchanged,
	// including finite values outside 0..1.
	private static float parsePlainAlphaTestFloat(String text) {
		if (!isPlainAlphaTestDecimal(text)) {
			throw new NumberFormatException("not plain decimal: " + text);
		}
		return Float.parseFloat(text);
	}

	private static boolean isPlainAlphaTestDecimal(String text) {
		// Scan past an optional minus in place instead of copying
		// the token with substring(1) only to walk it.
		int start = text.startsWith("-") ? 1 : 0;
		if ((text.length() - start == 3 && text.startsWith("NaN", start))
				|| (text.length() - start == 8 && text.startsWith("Infinity", start))) {
			return true;
		}
		int i = start;
		int digits = 0;
		while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
			i++;
			digits++;
		}
		if (i < text.length() && text.charAt(i) == '.') {
			i++;
			while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
				i++;
				digits++;
			}
		}
		if (digits == 0) {
			return false;
		}
		if (i < text.length() && (text.charAt(i) == 'e' || text.charAt(i) == 'E')) {
			i++;
			if (i < text.length() && (text.charAt(i) == '+' || text.charAt(i) == '-')) {
				i++;
			}
			int exponentDigits = 0;
			while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
				i++;
				exponentDigits++;
			}
			if (exponentDigits == 0) {
				return false;
			}
		}
		return i == text.length();
	}

	private static boolean inUnitRange(float value) {
		return Float.isFinite(value) && value >= 0.0f && value <= 1.0f;
	}

	// The scale.<pass> values and the relative width/height of
	// an image.<name> directive are plain decimal, like the
	// size.buffer sibling: Float.parseFloat also accepts Java
	// spellings - an f/d suffix (0.5f), a hex float (0x1.0p-1)
	// and a leading + (+0.5) - so a garbled value installed as
	// the canonical override/image instead of refusing
	// log-and-drop like other garbled values. NaN/Infinity and
	// negatives still parse here and refuse in the callers'
	// range/dimension checks exactly as before; plain forms
	// (.5, 5e-1, 1) are unchanged.
	private static float parsePlainFloat(String text) {
		if (!isPlainDecimal(text)) {
			throw new NumberFormatException("not plain decimal: " + text);
		}
		return Float.parseFloat(text);
	}

	private static boolean isPlainDecimal(String text) {
		// Scan past an optional minus in place instead of copying
		// the token with substring(1) only to walk it.
		int start = text.startsWith("-") ? 1 : 0;
		if ((text.length() - start == 3 && text.startsWith("NaN", start))
				|| (text.length() - start == 8 && text.startsWith("Infinity", start))) {
			return true;
		}
		int i = start;
		int digits = 0;
		while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
			i++;
			digits++;
		}
		if (i < text.length() && text.charAt(i) == '.') {
			i++;
			while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
				i++;
				digits++;
			}
		}
		if (digits == 0) {
			return false;
		}
		if (i < text.length() && (text.charAt(i) == 'e' || text.charAt(i) == 'E')) {
			i++;
			if (i < text.length() && (text.charAt(i) == '+' || text.charAt(i) == '-')) {
				i++;
			}
			int exponentDigits = 0;
			while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
				i++;
				exponentDigits++;
			}
			if (exponentDigits == 0) {
				return false;
			}
		}
		return i == text.length();
	}
}
