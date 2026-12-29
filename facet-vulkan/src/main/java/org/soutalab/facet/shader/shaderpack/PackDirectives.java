package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2BooleanMap;
import it.unimi.dsi.fastutil.objects.Object2BooleanMaps;
import it.unimi.dsi.fastutil.objects.Object2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import lombok.Getter;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.model.ShaderStorageInfo;
import org.soutalab.facet.shader.model.TextureScaleOverride;
import org.soutalab.facet.shader.model.TextureType;
import org.soutalab.facet.shader.model.Tri;
import org.soutalab.facet.shader.shaderpack.texture.TextureStage;
import org.joml.Vector2i;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public class PackDirectives {
	@Getter private int noiseTextureResolution;
	@Getter private float sunPathRotation;
	@Getter private float ambientOcclusionLevel;
	@Getter private float wetnessHalfLife;
	@Getter private float drynessHalfLife;
	@Getter private float eyeBrightnessHalfLife;
	@Getter private float centerDepthHalfLife;
	@Getter private CloudSetting cloudSetting;
	private CloudSetting dhCloudSetting;
	private boolean underwaterOverlay;
	private boolean vignette;
	private boolean sun;
	private boolean moon;
	private boolean stars;
	private boolean sky;
	private boolean weather;
	private boolean weatherParticles;
	private boolean rainDepth;
	private boolean backFaceSolid;
	private boolean backFaceCutout;
	private boolean backFaceCutoutMipped;
	private boolean backFaceTranslucent;
	private boolean beaconBeamDepth;
	private boolean separateAo;
	private boolean voxelizeLightBlocks;
	private boolean skipAllRendering;
	private boolean separateEntityDraws;
	private boolean frustumCulling;
	private boolean occlusionCulling;
	@Getter private boolean oldLighting;
	private boolean concurrentCompute;
	@Getter private boolean oldHandLight;
	@Getter private boolean dynamicHandLight;
	@Getter private boolean prepareBeforeShadow;
	@Getter private boolean supportsColorCorrection;
	@Getter private int fallbackTex;
	private Object2ObjectMap<String, Object2BooleanMap<String>> explicitFlips = new Object2ObjectOpenHashMap<>();
	private Object2ObjectMap<String, TextureScaleOverride> scaleOverrides = new Object2ObjectOpenHashMap<>();
	@Getter private Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap;
	@Getter private Int2ObjectMap<ShaderStorageInfo> bufferObjects;
	@Getter private Optional<ParticleRenderingSettings> particleRenderingSettings;

	@Getter private final PackRenderTargetDirectives renderTargetDirectives;
	@Getter private final PackShadowDirectives shadowDirectives;
	// Directive names already warned about in acceptDirectivesFrom: the
	// same garbage declaration rides every program that repeats it, so
	// the rejection warning is bounded to once per name per pack.
	private final Set<String> warnedInvalidScalarDirectives = new HashSet<>();
	// Pass+buffer pairs already warned about in getExplicitFlips: that
	// lookup runs per program source (bare and dimension-qualified) and
	// per compile, so one unknown flip buffer would otherwise repeat
	// its warning every time instead of once per pack.
	private final Set<String> warnedUnknownFlipBuffers = new HashSet<>();

	private PackDirectives(Set<Integer> supportedRenderTargets, PackShadowDirectives packShadowDirectives) {
		this(new PackRenderTargetDirectives(supportedRenderTargets), packShadowDirectives);
	}

	private PackDirectives(PackRenderTargetDirectives renderTargetDirectives, PackShadowDirectives packShadowDirectives) {
		noiseTextureResolution = 256;
		sunPathRotation = 0.0F;
		supportsColorCorrection = false;
		ambientOcclusionLevel = 1.0F;
		wetnessHalfLife = 600.0f;
		drynessHalfLife = 200.0f;
		eyeBrightnessHalfLife = 10.0f;
		centerDepthHalfLife = 1.0F;
		bufferObjects = new Int2ObjectOpenHashMap<>();
		this.renderTargetDirectives = renderTargetDirectives;
		shadowDirectives = packShadowDirectives;
	}

	PackDirectives(Set<Integer> supportedRenderTargets, ShaderProperties properties) {
		this(supportedRenderTargets, new PackShadowDirectives(properties));
		cloudSetting = properties.getCloudSetting();
		dhCloudSetting = properties.getDhCloudSetting();
		// The two overlay toggles are vanilla-feature switches like sun / moon /
		// sky below - the vanilla overlay renders unless the pack turns it off -
		// so their undeclared default is true. They read orElse(false) until the
		// consumption wiring landed (PACK-TOGGLES-WIRE-FIX-2026-12-01), which
		// made every pack silently lose both overlays the moment the values
		// gained a consumer.
		underwaterOverlay = properties.getUnderwaterOverlay().orElse(true);
		vignette = properties.getVignette().orElse(true);
		sun = properties.getSun().orElse(true);
		moon = properties.getMoon().orElse(true);
		stars = properties.getStars().orElse(true);
		sky = properties.getSky().orElse(true);
		weather = properties.getWeather().orElse(true);
		weatherParticles = properties.getWeatherParticles().orElse(true);
		rainDepth = properties.getRainDepth().orElse(false);
		backFaceSolid = properties.getBackFaceSolid().orElse(false);
		backFaceCutout = properties.getBackFaceCutout().orElse(false);
		backFaceCutoutMipped = properties.getBackFaceCutoutMipped().orElse(false);
		backFaceTranslucent = properties.getBackFaceTranslucent().orElse(false);
		beaconBeamDepth = properties.getBeaconBeamDepth().orElse(false);
		separateAo = properties.getSeparateAo().orElse(false);
		voxelizeLightBlocks = properties.getVoxelizeLightBlocks().orElse(false);
		skipAllRendering = properties.getSkipAllRendering().orElse(false);
		separateEntityDraws = properties.getSeparateEntityDraws().orElse(false);
		frustumCulling = properties.getFrustumCulling().orElse(true);
		occlusionCulling = properties.getOcclusionCulling().orElse(true);
		oldLighting = properties.getOldLighting().orElse(false);
		fallbackTex = properties.getFallbackTex();
		supportsColorCorrection = properties.getSupportsColorCorrection().orElse(false);
		concurrentCompute = properties.getConcurrentCompute().orElse(false);
		oldHandLight = properties.getOldHandLight().orElse(true);
		dynamicHandLight = properties.getDynamicHandLight().orElse(true);
		explicitFlips = properties.getExplicitFlips();
		scaleOverrides = properties.getTextureScaleOverrides();
		prepareBeforeShadow = properties.getPrepareBeforeShadow().orElse(false);
		particleRenderingSettings = properties.getParticleRenderingSettings();
		textureMap = properties.getCustomTexturePatching();
		bufferObjects = properties.getBufferObjects();
	}

	PackDirectives(Set<Integer> supportedRenderTargets, PackDirectives directives) {
		this(new PackRenderTargetDirectives(supportedRenderTargets, directives.renderTargetDirectives),
				new PackShadowDirectives(directives.getShadowDirectives()));
		// Every field the properties constructor or acceptDirectivesFrom can
		// set must be carried over: a copy that silently resets a field to
		// its Java default turns the vanilla-feature toggles (sun, moon,
		// sky, weather, overlays) off and loses the pack's const-directive
		// scalars, which is the opposite of what the source declared.
		noiseTextureResolution = directives.noiseTextureResolution;
		sunPathRotation = directives.sunPathRotation;
		ambientOcclusionLevel = directives.ambientOcclusionLevel;
		wetnessHalfLife = directives.wetnessHalfLife;
		drynessHalfLife = directives.drynessHalfLife;
		eyeBrightnessHalfLife = directives.eyeBrightnessHalfLife;
		centerDepthHalfLife = directives.centerDepthHalfLife;
		cloudSetting = directives.cloudSetting;
		dhCloudSetting = directives.dhCloudSetting;
		underwaterOverlay = directives.underwaterOverlay;
		vignette = directives.vignette;
		sun = directives.sun;
		moon = directives.moon;
		stars = directives.stars;
		sky = directives.sky;
		weather = directives.weather;
		weatherParticles = directives.weatherParticles;
		rainDepth = directives.rainDepth;
		backFaceSolid = directives.backFaceSolid;
		backFaceCutout = directives.backFaceCutout;
		backFaceCutoutMipped = directives.backFaceCutoutMipped;
		backFaceTranslucent = directives.backFaceTranslucent;
		beaconBeamDepth = directives.beaconBeamDepth;
		separateAo = directives.separateAo;
		voxelizeLightBlocks = directives.voxelizeLightBlocks;
		skipAllRendering = directives.skipAllRendering;
		separateEntityDraws = directives.separateEntityDraws;
		frustumCulling = directives.frustumCulling;
		occlusionCulling = directives.occlusionCulling;
		oldLighting = directives.oldLighting;
		concurrentCompute = directives.concurrentCompute;
		oldHandLight = directives.oldHandLight;
		dynamicHandLight = directives.dynamicHandLight;
		prepareBeforeShadow = directives.prepareBeforeShadow;
		supportsColorCorrection = directives.supportsColorCorrection;
		fallbackTex = directives.fallbackTex;
		// The directive tables are copied, not shared, like the
		// render-target/shadow settings and the warned sets: the copy is
		// a separate pack state (per dimension), and textureMap /
		// bufferObjects are handed out through their getters, so a
		// write through the copy's table must not rewrite the source's
		// declared flips, scale overrides, texture patching or buffer
		// objects. The flip table's per-pass inner maps are copied too,
		// since they are tables in their own right.
		explicitFlips = new Object2ObjectOpenHashMap<>();
		directives.explicitFlips.forEach((pass, flips) ->
				explicitFlips.put(pass, new Object2BooleanOpenHashMap<>(flips)));
		scaleOverrides = new Object2ObjectOpenHashMap<>(directives.scaleOverrides);
		particleRenderingSettings = directives.particleRenderingSettings;
		textureMap = directives.textureMap == null ? null
				: new Object2ObjectOpenHashMap<>(directives.textureMap);
		bufferObjects = new Int2ObjectOpenHashMap<>(directives.bufferObjects);
		warnedInvalidScalarDirectives.addAll(directives.warnedInvalidScalarDirectives);
		warnedUnknownFlipBuffers.addAll(directives.warnedUnknownFlipBuffers);
	}

    public boolean underwaterOverlay() {
		return underwaterOverlay;
	}

	public boolean vignette() {
		return vignette;
	}

	public boolean shouldRenderSun() {
		return sun;
	}

	public boolean shouldRenderMoon() {
		return moon;
	}

	public boolean shouldRenderStars() {
		return stars;
	}

	public boolean shouldRenderSkyDisc() {
		return sky;
	}

	public boolean shouldRenderWeather() {
		return weather;
	}

	public boolean shouldRenderWeatherParticles() {
		return weatherParticles;
	}

	public boolean rainDepth() {
		return rainDepth;
	}

	public boolean backFaceSolid() {
		return backFaceSolid;
	}

	public boolean backFaceCutout() {
		return backFaceCutout;
	}

	public boolean backFaceCutoutMipped() {
		return backFaceCutoutMipped;
	}

	public boolean backFaceTranslucent() {
		return backFaceTranslucent;
	}

	public boolean beaconBeamDepth() {
		return beaconBeamDepth;
	}

	public boolean shouldUseSeparateAo() {
		return separateAo;
	}

	public boolean shouldVoxelizeLightBlocks() {
		return voxelizeLightBlocks;
	}

	public boolean shouldSkipAllRendering() {
		return skipAllRendering;
	}

	public boolean shouldUseSeparateEntityDraws() {
		return separateEntityDraws;
	}

	public boolean shouldUseFrustumCulling() {
		return frustumCulling;
	}

	public boolean shouldUseOcclusionCulling() {
		return occlusionCulling;
	}

	public boolean getConcurrentCompute() {
		return concurrentCompute;
	}

	// The four half-life directives are declared in deciseconds (the
	// Iris convention SmoothedFloat/SmoothFloat apply to the same
	// values: defaults 600/200/10/1 are 60s/20s/1s/0.1s). Consumers
	// smoothing against a frame dt in seconds must use these forms;
	// feeding the raw directive value to a seconds-based smoother
	// runs every one of them ten times too slow.
	public float wetnessHalfLifeSeconds() {
		return wetnessHalfLife * 0.1f;
	}

	public float drynessHalfLifeSeconds() {
		return drynessHalfLife * 0.1f;
	}

	public float eyeBrightnessHalfLifeSeconds() {
		return eyeBrightnessHalfLife * 0.1f;
	}

	public float centerDepthHalfLifeSeconds() {
		return centerDepthHalfLife * 0.1f;
	}

	public CloudSetting getDHCloudSetting() {
		return dhCloudSetting;
	}

    private static float clamp(float val, float lo, float hi) {
		return Math.max(lo, Math.min(hi, val));
	}

	public void acceptDirectivesFrom(DirectiveHolder directives) {
		renderTargetDirectives.acceptDirectives(directives);
		shadowDirectives.acceptDirectives(directives);

		// The const scalars are validated against what their consumers
		// can mean: an invalid declaration is dropped, keeping the
		// current value (the default, or the last valid declaration),
		// instead of being stored for a consumer to silently reinterpret
		// (a non-positive noise side substituted with 256, a NaN sun
		// angle poisoning the sun direction, clamp(NaN) staying NaN, a
		// negative half-life snapping instead of smoothing).
		directives.acceptConstIntDirective("noiseTextureResolution", noiseTextureResolution -> {
			// A texture side: positive. The allocation consumer caps
			// the side at 4096, so no upper bound is imposed here.
			if (noiseTextureResolution > 0) {
				this.noiseTextureResolution = noiseTextureResolution;
			} else {
				warnInvalidScalarDirective("noiseTextureResolution", noiseTextureResolution);
			}
		});
		directives.acceptConstFloatDirective("sunPathRotation", sunPathRotation -> {
			// An angle in degrees: any finite value.
			if (Float.isFinite(sunPathRotation)) {
				this.sunPathRotation = sunPathRotation;
			} else {
				warnInvalidScalarDirective("sunPathRotation", sunPathRotation);
			}
		});
		directives.acceptConstFloatDirective("ambientOcclusionLevel", ambientOcclusionLevel -> {
			// Finite, then clamped to 0..1 as before.
			if (Float.isFinite(ambientOcclusionLevel)) {
				this.ambientOcclusionLevel = clamp(ambientOcclusionLevel, 0.0f, 1.0f);
			} else {
				warnInvalidScalarDirective("ambientOcclusionLevel", ambientOcclusionLevel);
			}
		});
		// Both spellings land on the same field: the legacy Halflife form the
		// old packs declare and the modern HalfLife form Iris documents. A
		// pack declaring both resolves by declaration order, last wins,
		// exactly as a repeated declaration of one spelling does.
		directives.acceptConstFloatDirective("wetnessHalflife",
				wetnessHalfLife -> acceptHalfLife("wetnessHalflife", wetnessHalfLife,
						value -> this.wetnessHalfLife = value));
		directives.acceptConstFloatDirective("wetnessHalfLife",
				wetnessHalfLife -> acceptHalfLife("wetnessHalfLife", wetnessHalfLife,
						value -> this.wetnessHalfLife = value));
		directives.acceptConstFloatDirective("drynessHalflife",
				drynessHalfLife -> acceptHalfLife("drynessHalflife", drynessHalfLife,
						value -> this.drynessHalfLife = value));
		directives.acceptConstFloatDirective("drynessHalfLife",
				drynessHalfLife -> acceptHalfLife("drynessHalfLife", drynessHalfLife,
						value -> this.drynessHalfLife = value));
		directives.acceptConstFloatDirective("eyeBrightnessHalflife",
				eyeBrightnessHalfLife -> acceptHalfLife("eyeBrightnessHalflife", eyeBrightnessHalfLife,
						value -> this.eyeBrightnessHalfLife = value));
		directives.acceptConstFloatDirective("eyeBrightnessHalfLife",
				eyeBrightnessHalfLife -> acceptHalfLife("eyeBrightnessHalfLife", eyeBrightnessHalfLife,
						value -> this.eyeBrightnessHalfLife = value));
		directives.acceptConstFloatDirective("centerDepthHalflife",
				centerDepthHalfLife -> acceptHalfLife("centerDepthHalflife", centerDepthHalfLife,
						value -> this.centerDepthHalfLife = value));
		directives.acceptConstFloatDirective("centerDepthHalfLife",
				centerDepthHalfLife -> acceptHalfLife("centerDepthHalfLife", centerDepthHalfLife,
						value -> this.centerDepthHalfLife = value));
	}

	private void acceptHalfLife(String name, float halfLife, FloatConsumer setter) {
		// A duration in deciseconds: finite and non-negative. Zero
		// stays legal - the smoothing consumers define a non-positive
		// half-life as "no smoothing, snap to the target", which a
		// pack may declare on purpose.
		if (Float.isFinite(halfLife) && halfLife >= 0.0f) {
			setter.accept(halfLife);
		} else {
			warnInvalidScalarDirective(name, halfLife);
		}
	}

	private void warnInvalidScalarDirective(String name, Object value) {
		if (warnedInvalidScalarDirectives.add(name)) {
			ShaderLogger.LOGGER.warn("Ignoring invalid " + name + " directive value " + value
					+ ", keeping the current value");
		}
	}

	public ImmutableMap<String, Boolean> getExplicitFlips(String pass) {
		Object2BooleanMap<String> explicitFlipsStr = this.explicitFlips.get(pass);

		if (explicitFlipsStr == null) {
			explicitFlipsStr = Object2BooleanMaps.emptyMap();
		}

		// Merge through a plain map so a target named by both its legacy
		// and modern spellings (gcolor and colortex0) resolves to one
		// entry instead of throwing on the duplicate key an ImmutableMap
		// builder rejects. The legacy spelling wins on conflict, matching
		// getTextureScaleOverride and render-target directive acceptance,
		// where the legacy name is applied after the modern one. The
		// capital-C shadowColor alias is applied before the canonical
		// shadowcolor spelling for the same reason: the raw map's
		// iteration order is not declaration order, so without the pass
		// split a conflicting pair would resolve by hash order.
		final Map<String, Boolean> explicitFlips = new LinkedHashMap<>();

		for (int spellingPass = 0; spellingPass < 3; spellingPass++) {
			final int currentPass = spellingPass;
			explicitFlipsStr.forEach((buffer, shouldFlip) -> {
				int category = PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.contains(buffer) ? 2
						: buffer.startsWith("shadowColor") ? 0 : 1;

				if (category != currentPass) {
					return;
				}

				String target = canonicalFlipTarget(buffer);

				if (target != null) {
					explicitFlips.put(target, shouldFlip);
				} else {
					if (warnedUnknownFlipBuffers.add(pass + "\0" + buffer)) {
						ShaderLogger.LOGGER.warn("Unknown buffer with ID " + buffer + " specified in flip directive for pass " + pass);
					}
				}
			});
		}

		return ImmutableMap.copyOf(explicitFlips);
	}

	/**
	 * The canonical render-target name a flip directive's buffer name denotes.
	 * Legacy names ({@code gcolor}, {@code gaux1}, ...) resolve to their
	 * colortex index; {@code colortex} and {@code shadowcolor} names keep
	 * their own namespace - the name carries its stage, so a flip written for
	 * a shadow target can never be dropped as unknown or land on the colour
	 * target of the same index (ledger R-200, hunt C4-05 flips part). Null
	 * for names that denote no render target.
	 */
	private static String canonicalFlipTarget(String buffer) {
		int legacy = PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.indexOf(buffer);

		if (legacy != -1) {
			return "colortex" + legacy;
		}

		// The capital-C shadowColor spelling is the same buffer as
		// shadowcolor, as every shadowcolor directive already accepts;
		// it canonicalises to the lowercase name the flip lookup uses.
		// The three prefixes are disjoint, so they are tried in the
		// same order the prefix-array loop tried them, without
		// allocating that array on every call.
		if (buffer.startsWith("colortex")) {
			return canonicalFlipTarget(buffer, "colortex",
					IrisLimits.MAX_COLOR_BUFFERS, true);
		}
		if (buffer.startsWith("shadowcolor")) {
			return canonicalFlipTarget(buffer, "shadowcolor",
					PackShadowDirectives.MAX_SHADOW_COLOR_BUFFERS_IRIS, true);
		}
		if (buffer.startsWith("shadowColor")) {
			return canonicalFlipTarget(buffer, "shadowColor",
					PackShadowDirectives.MAX_SHADOW_COLOR_BUFFERS_IRIS, false);
		}

		return null;
	}

	/**
	 * The canonical name for a buffer already known to start with
	 * {@code prefix}, or null when it denotes no target. The index is
	 * parsed in place and the canonical-spelling check scans the
	 * suffix, so neither cuts out a substring nor builds the
	 * {@code prefix + index} string just to compare against it.
	 * {@code keepSpelling} names are already canonical and pass
	 * through as-is; the shadowColor alias is rebuilt lowercase.
	 */
	private static String canonicalFlipTarget(String buffer, String prefix,
			int maxBuffers, boolean keepSpelling) {
		int index;

		try {
			index = Integer.parseInt(buffer, prefix.length(), buffer.length(), 10);
		} catch (NumberFormatException e) {
			return null;
		}

		// Only canonically spelled names denote a target, mirroring
		// the blend-directive rule: colortex01 or colortex+1 would
		// otherwise be stored verbatim, never match the colortex1
		// lookup, and silently no-op instead of warning as unknown;
		// colortex16 and beyond have no buffer at all, and neither
		// do shadowcolor8 and beyond under either spelling. The
		// suffix is the canonical spelling exactly when it is ASCII
		// digits with no leading zero: a sign, a Unicode digit (which
		// parseInt accepts) or a leading zero all refuse, as the
		// prefix + index comparison refused them.
		if (index < 0 || index >= maxBuffers
				|| !isCanonicalIndexSpelling(buffer, prefix.length())) {
			return null;
		}
		return keepSpelling ? buffer : "shadowcolor" + index;
	}

	private static boolean isCanonicalIndexSpelling(String buffer, int start) {
		if (buffer.length() - start > 1 && buffer.charAt(start) == '0') {
			return false;
		}
		for (int i = start; i < buffer.length(); i++) {
			char c = buffer.charAt(i);
			if (c < '0' || c > '9') {
				return false;
			}
		}
		return true;
	}

	/** The raw {@code size.buffer.*} override declared for one colour buffer, if any. */
	public Optional<TextureScaleOverride> getTextureScaleOverride(int index) {
		if (index < PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.size()) {
			TextureScaleOverride legacy = scaleOverrides.get(
					PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.get(index));

			if (legacy != null) {
				return Optional.of(legacy);
			}
		}

		return Optional.ofNullable(scaleOverrides.get("colortex" + index));
	}

	public Vector2i getTextureScaleOverride(int index, int dimensionX, int dimensionY) {
		final String name = "colortex" + index;

		// TODO: How do custom textures interact with aliases?

		final Vector2i scale = new Vector2i();

		if (index < PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.size()) {
			final String legacyName = PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.get(index);

			if (scaleOverrides.containsKey(legacyName)) {
				scale.set(scaleOverrides.get(legacyName).getX(dimensionX), scaleOverrides.get(legacyName).getY(dimensionY));
			} else if (scaleOverrides.containsKey(name)) {
				scale.set(scaleOverrides.get(name).getX(dimensionX), scaleOverrides.get(name).getY(dimensionY));
			} else {
				scale.set(dimensionX, dimensionY);
			}
		} else if (scaleOverrides.containsKey(name)) {
			scale.set(scaleOverrides.get(name).getX(dimensionX), scaleOverrides.get(name).getY(dimensionY));
		} else {
			scale.set(dimensionX, dimensionY);
		}

		return scale;
	}
}
