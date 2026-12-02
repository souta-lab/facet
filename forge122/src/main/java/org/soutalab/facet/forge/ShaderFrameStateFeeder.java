package org.soutalab.facet.forge;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.init.MobEffects;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHandSide;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import org.joml.Matrix3f;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.forge.light.MinecraftDynamicLightService;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.uniforms.SystemTimeUniforms;
import org.soutalab.facet.vulkan.LightmapIdSource;
import org.soutalab.facet.vulkan.VulkanTextureRegistry;
import org.soutalab.facet.vulkan.pack.PackFrameEnvironment;
import org.soutalab.facet.vulkan.pack.PackWeatherFeed;

import java.nio.FloatBuffer;
import java.util.Optional;
import java.util.Random;

/**
 * Fills a compiled pack's {@link ShaderFrameState} from the live Minecraft world each frame
 * and builds the {@link PackFrameEnvironment} the executor consumes: the world facts a pack
 * may read (time, weather, eye state, held items, sky/fog colours, camera), the gbuffer and
 * shadow matrices, and the culling frustums derived from them. The environment's texture
 * seat resolves the two textures that live outside the plan - the block atlas and the
 * lightmap - from the backend's mirrors, captured per frame in {@link #buildEnvironment}
 * (diagnosis T0-5a); the atlas extent (atlasSize) is filled here as well, as a plain
 * integer pair read off the atlas's recorded allocation.
 */
public final class ShaderFrameStateFeeder {

    private static final FloatBuffer MATRIX_BUFFER = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer COLOR_BUFFER = BufferUtils.createFloatBuffer(4);
    private static final Matrix4f PREVIOUS_MODEL_VIEW = new Matrix4f();
    private static final Matrix4f PREVIOUS_PROJECTION = new Matrix4f();
    /** The frame's raw GL model view, before the CS-1 normalization strips its local translation. */
    private static final Matrix4f RAW_MODEL_VIEW = new Matrix4f();
    private static boolean havePrevious;
    private static long lastFrameNanos;
    /** The dimension the previous pair was last fed in; a change snaps the pair. */
    private static int lastDimension = Integer.MIN_VALUE;

    /** The player-mood tracker's state (see {@link #advancePlayerMood}). */
    private static float moodValue;
    private static World moodWorld;
    private static long moodWorldTime = Long.MIN_VALUE;
    private static final Random MOOD_RANDOM = new Random();

    /** Natural logarithm of 2, the halflife smoothing's decay base. */
    private static final double LN_OF_2 = Math.log(2.0);

    private ShaderFrameStateFeeder() {
    }

    /**
     * The canonical shader-pack dimension key for a world: the provider type's
     * name canonicalized against the numeric id, the exact form
     * {@code ShaderPack.getProgramSet} resolves folders by. The world pass head
     * supplies it to the runtime so an active pack follows dimension changes
     * instead of staying compiled for the overworld (R-203).
     */
    public static String dimensionNameOf(World world) {
        String providerName = world.provider.getDimensionType().getName();
        return org.soutalab.facet.shader.shaderpack.DimensionId.canonicalize(
                providerName, world.provider.getDimension());
    }

    public static void fill(Minecraft mc, ShaderFrameState state, float partialTicks,
                            float wetnessHalfLife, float drynessHalfLife, float eyeBrightnessHalfLife) {
        World world = mc.world;
        Entity view = mc.getRenderViewEntity();
        if (world == null || view == null) {
            return;
        }
        long now = System.nanoTime();
        float frameTime = lastFrameNanos == 0L ? 1.0f / 60.0f
                : Math.min((now - lastFrameNanos) / 1_000_000_000.0f, 0.5f);
        lastFrameNanos = now;
        // The shared time uniforms advance with the fed frame (diagnosis
        // T1-2): TIMER is the stareval smoothing dt's source - it sat at its
        // 1/60 initial value forever while nothing called beginFrame - and
        // COUNTER is the one frameCounter source, wrapping at 720720 exactly
        // as the packs expect. The state field below is what both the block
        // writer and the stareval input read; the feeder's own counter that
        // used to shadow it is gone.
        SystemTimeUniforms.TIMER.beginFrame(now);
        SystemTimeUniforms.COUNTER.beginFrame();

        state.viewWidth = mc.displayWidth;
        state.viewHeight = mc.displayHeight;
        state.worldTime = world.getWorldTime();
        state.worldDay = (int) (state.worldTime / 24000L);
        state.moonPhase = world.provider.getMoonPhase(state.worldTime);
        // The dimension's own cloud-plane Y, for the packs' cloudHeight:
        // the provider is the host's source of that fact (the surface
        // provider answers its world type's 128, the End provider 8).
        state.cloudHeight = world.provider.getCloudHeight();
        float celestial = world.getCelestialAngle(partialTicks);
        // The scalar angles the packs consume run a quarter cycle ahead of the
        // game's celestial angle (see packScalarAngle): feeding the raw angle
        // made every pack time derivation - day brightness, shadow fade - read
        // midnight at noon. The direction vectors further down keep the game
        // angle itself; their rotation is built on it directly.
        float packAngle = packScalarAngle(celestial);
        state.sunAngle = packAngle;
        state.shadowAngle = packShadowAngle(packAngle);
        state.skyAngle = packAngle;
        // The raw angle rides on the state beside its pack form: the
        // environment's shadow camera math contracts on the raw angle (see
        // shadowCameraOf), and only the state survives from here to there.
        state.celestialAngle = celestial;
        state.frameTime = frameTime;
        // The counter the packs read wraps at 3600 s (bundle L-H): the
        // shared TIMER already accumulates with exactly that wrap, while the
        // feeder's own accumulator that used to feed this field never
        // wrapped, so long sessions drifted past the packs' [0, 3600) range.
        state.frameTimeCounter = SystemTimeUniforms.TIMER.getFrameTimeCounter();
        state.frameCounter = SystemTimeUniforms.COUNTER.getAsInt();
        state.rainStrength = world.getRainStrength(partialTicks);
        state.thunderStrength = world.getThunderStrength(partialTicks);
        // Wetness approaches the rain strength on the pack's halflife pair:
        // wetnessHalflife while it rises, drynessHalflife while it dries. The
        // fixed per-frame decay this replaces ignored both directives, so a
        // pack's surfaces wetted and dried at one hardcoded rate.
        state.wetness = smoothHalfLife(state.wetness, state.rainStrength, frameTime,
                wetnessHalfLife, drynessHalfLife);

        double camX = view.prevPosX + (view.posX - view.prevPosX) * partialTicks;
        double camY = view.prevPosY + (view.posY - view.prevPosY) * partialTicks;
        double camZ = view.prevPosZ + (view.posZ - view.prevPosZ) * partialTicks;

        // Matrices: the gbuffer pair is the live GL state of the world pass;
        // the previous pair is last frame's. The first feed and a dimension
        // change snap the previous pair onto the current one (bundle L-H):
        // a previous pair carried across a dimension change - or the
        // identity pair of the very first frame - hands the packs a motion
        // field from a world that is not on screen, one frame of velocity
        // spike in every TAA / motion-blur derivation.
        int dimension = world.provider.getDimension();
        boolean snapPrevious = !havePrevious || dimension != lastDimension;
        lastDimension = dimension;
        readGlMatrix(GL11.GL_MODELVIEW_MATRIX, RAW_MODEL_VIEW);
        readGlMatrix(GL11.GL_PROJECTION_MATRIX, state.gbufferProjection);
        // The camera position and the gbuffer pair are derived from the raw
        // model view in one place: the absolute eye is composed off the raw
        // matrix first, and only then is the gbuffer model view normalized
        // to the eye-relative pure rotation the packs' convention pairs with
        // that absolute position (CS-1; see applyCameraAndGbufferMatrices).
        applyCameraAndGbufferMatrices(state, RAW_MODEL_VIEW, state.gbufferProjection,
                camX, camY, camZ, view.getEyeHeight(), snapPrevious,
                PREVIOUS_MODEL_VIEW, PREVIOUS_PROJECTION);
        // The near plane is a fact of the projection just read, not a
        // constant (diagnosis T1-2): the state sat at its 0.05 default while
        // the host's actual near (0.05 in vanilla, but a modded camera's may
        // differ) went unreported. A projection that does not yield a
        // positive finite near (ortho, identity) keeps the previous value.
        float near = nearPlaneFromProjection(state.gbufferProjection);
        if (near > 0.0f && Float.isFinite(near)) {
            state.nearPlane = near;
        }
        havePrevious = true;

        // The view entity's own eye position (feet + eye height, no boom):
        // the eye-brightness sample below reads the light where the entity's
        // eyes are, which is not the camera position in third person.
        double eyeX = camX;
        double eyeY = camY + view.getEyeHeight();
        double eyeZ = camZ;

        // The weather feed's per-frame vectors (weather contract): the
        // translation is floor(eye) - eye per axis with y negated, taken off
        // the camera position just derived - the weather prologue composes
        // its vertices in eye space and transforms them by the (now
        // eye-relative) gbuffer model view, so a feet-based feed displaced
        // every column by the eye offset (CS-1). The radius follows the
        // vanilla rain/snow render distance (Fast 5, Fancy 10).
        float invRadius = mc.gameSettings.fancyGraphics ? 0.1f : 0.2f;
        applyWeatherParams(state, invRadius, partialTicks);
        state.weatherParams2.set(
                state.worldTime % 1024L, state.worldTime % 1024L,
                state.rainStrength, (float) (state.worldTime + partialTicks));
        // R-285 / BH23-C1: supply the active inverse radius as providerInverseRadius fallback
        // so provider-mode weather instances (w > 0.5) never reconstruct with inverse radius 0.
        state.weatherParams3.set(invRadius, 0.0f, 0.0f, 0.0f);

        // The eye brightness is the light at the eye, not at the feet
        // (bundle L-H): sampled at the feet it disagreed with the eye
        // whenever the block underfoot differed - carpet, snow layers, the
        // block below a water surface.
        int combinedLight = world.getCombinedLight(new BlockPos(eyeX, eyeY, eyeZ), 0);
        state.eyeBrightnessBlock = ((combinedLight >> 4) & 0xF) * 16;
        state.eyeBrightnessSky = ((combinedLight >> 20) & 0xF) * 16;
        // The smoothed eye brightness follows the raw pair on the pack's
        // eyeBrightnessHalflife; feeding the raw values straight through made
        // the "smooth" uniforms step with every light-level change.
        state.eyeBrightnessSmoothBlock = smoothHalfLife(state.eyeBrightnessSmoothBlock,
                state.eyeBrightnessBlock, frameTime, eyeBrightnessHalfLife, eyeBrightnessHalfLife);
        state.eyeBrightnessSmoothSky = smoothHalfLife(state.eyeBrightnessSmoothSky,
                state.eyeBrightnessSky, frameTime, eyeBrightnessHalfLife, eyeBrightnessHalfLife);
        state.isEyeInWater = view.isInsideOfMaterial(net.minecraft.block.material.Material.WATER) ? 1
                : view.isInsideOfMaterial(net.minecraft.block.material.Material.LAVA) ? 2 : 0;
        if (mc.player != null) {
            state.nightVision = mc.player.isPotionActive(MobEffects.NIGHT_VISION) ? 1.0f : 0.0f;
            state.blindness = mc.player.isPotionActive(MobEffects.BLINDNESS) ? 1.0f : 0.0f;
            ItemStack main = mc.player.getHeldItemMainhand();
            ItemStack off = mc.player.getHeldItemOffhand();
            // The held ids are the pack's own item ids (bundle L-H): the
            // active pack's item.properties map, resolved through the block
            // settings seat ShaderPackAccess pushes at activation - an item
            // the pack does not map reads -1, the map's own unmapped value.
            // Feeding the raw registry ids instead made every pack-defined
            // held-item distinction (torch vs lantern light colours, special
            // items) miss. With no settings pushed the raw ids remain.
            org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings =
                    org.soutalab.facet.forge.terrain.FacetTerrainDriver.packBlockSettings();
            state.heldItemId = heldItemId(main, packSettings);
            state.heldItemId2 = heldItemId(off, packSettings);
            // The player facts the packer writes but nothing fed (diagnosis
            // T1-2): the held stacks' light values (the dynamic-light
            // service's own stack light, so the uniform and the light agree),
            // the health / hunger / air gauges and the state booleans. The
            // maxima with no host getter are the vanilla construction caps.
            // The current gauges are the packs' normalized [0, 1] values
            // (bundle L-H) - the raw counts (0..20 health, 0..300 air) sat
            // pinned past every threshold the packs test - while the maxima
            // beside them stay the raw caps.
            state.heldBlockLightValue = MinecraftDynamicLightService.stackLight(main);
            state.heldBlockLightValue2 = MinecraftDynamicLightService.stackLight(off);
            state.currentPlayerHealth = normalizedGauge(
                    mc.player.getHealth(), mc.player.getMaxHealth());
            state.maxPlayerHealth = mc.player.getMaxHealth();
            state.currentPlayerHunger = normalizedGauge(
                    mc.player.getFoodStats().getFoodLevel(), 20.0f);
            state.maxPlayerHunger = 20.0f;
            state.currentPlayerAir = normalizedGauge(mc.player.getAir(), 300.0f);
            state.maxPlayerAir = 300.0f;
            state.isSneaking = mc.player.isSneaking();
            state.isSprinting = mc.player.isSprinting();
            state.isOnGround = mc.player.onGround;
            state.isSpectator = mc.player.isSpectator();
            state.isHurt = mc.player.hurtTime > 0;
            state.isInvisible = mc.player.isInvisible();
            state.isBurning = mc.player.isBurning();
            state.playerMood = advancePlayerMood(mc, world);
            // The player's own look vector (R-218): the entity's look, not
            // the camera forward - they diverge in third person. While no
            // player exists the state keeps its previous (or default) value.
            Vec3d look = mc.player.getLook(partialTicks);
            state.playerLookVector.set((float) look.x, (float) look.y, (float) look.z);

        }
        // The main hand is a game setting, present whether or not a player
        // entity currently exists (R-218).
        state.isRightHanded = mc.gameSettings.mainHand == EnumHandSide.RIGHT;
        state.screenBrightness = mc.gameSettings.gammaSetting;
        state.hideGUI = mc.gameSettings.hideGUI;
        state.firstPersonCamera = mc.gameSettings.thirdPersonView == 0;

        // The biome at the view position (diagnosis T1-2): id, temperature
        // and rainfall off the biome itself. The category is the packs'
        // BiomeCategories ordinal mapped from the biome's dictionary types
        // (bundle L-H) - the host's four TempCategory classes the feeder
        // used to supply are a different numbering the packs misread
        // wholesale - and the precipitation form follows the biome's own
        // snow enablement first, because canRain is false exactly where
        // snow is enabled, which used to report every snow biome as NONE.
        BlockPos viewPos = new BlockPos(view);
        net.minecraft.world.biome.Biome biome = world.getBiome(viewPos);
        state.biomeId = net.minecraft.world.biome.Biome.getIdForBiome(biome);
        java.util.Set<String> biomeTypeNames = new java.util.HashSet<>();
        for (net.minecraftforge.common.BiomeDictionary.Type type
                : net.minecraftforge.common.BiomeDictionary.getTypes(biome)) {
            biomeTypeNames.add(type.getName());
        }
        state.biomeCategory = BiomeCategoryMapping.categoryFor(biomeTypeNames);
        state.biomeTemperature = biome.getTemperature(viewPos);
        state.biomeRainfall = biome.getRainfall();
        state.biomePrecipitation = BiomeCategoryMapping.precipitationFor(
                biome.getEnableSnow(), biome.canRain());
        fillBiomeDefineIds(state);

        // The lightning bolt the packs flash on (bundle L-H): the first
        // live bolt entity's player-space position, or all zero.
        fillLightning(state, world);

        Vec3d sky = world.getSkyColor(view, partialTicks);
        state.skyColor.set((float) sky.x, (float) sky.y, (float) sky.z);
        // The frame's fog facts off the live GL fog state (fillFog): sampled
        // here for the feed's other consumers and re-sampled at the fog
        // setup's return, because at this seat the host has not yet run this
        // frame's fog setup (hunt H1-09 - see fillFog).
        fillFog(state);

        // The celestial positions and the shadow pair are filled from the
        // gbuffer model view read above (fillCelestialAndShadow): the
        // positions are view-space vectors carried by that model view, and
        // the shadow camera is built from the same sun direction and the
        // pack's own shadow distance.
        fillCelestialAndShadow(state, celestial);
        state.farPlane = mc.gameSettings.renderDistanceChunks * 16.0f;

        // The block atlas's extent, for the packs' atlasSize. The atlas is the
        // game's block TextureMap; its GL name comes from the installed id
        // source - the name is asked every frame because a resource reload
        // re-stitches the atlas under a new name, possibly at a new size - and
        // the extent is that allocation's recorded level-0 size, read from the
        // capture store without a GL call. That is the same answer the terrain
        // backend sizes the atlas's Vulkan mirror from, so the value a pack
        // reads is the extent of the atlas the same frame's terrain samples.
        // Until an allocation is recorded the store answers 0: no atlas yet.
        int atlasId = LightmapIdSource.atlasTextureId();
        if (atlasId > 0) {
            state.atlasWidth = VulkanTextureRegistry.captureStore()
                    .textureLevelParameter(atlasId, 0, GL11.GL_TEXTURE_WIDTH);
            state.atlasHeight = VulkanTextureRegistry.captureStore()
                    .textureLevelParameter(atlasId, 0, GL11.GL_TEXTURE_HEIGHT);
        } else {
            state.atlasWidth = 0;
            state.atlasHeight = 0;
        }
    }

    /**
     * The frame's fog facts off the live GL fog state: colour, density, span and
     * mode (diagnosis T1-2 read the span here first; the mode joins it under
     * hunt H1-09). Split out of {@link #fill} because the two seats sample at
     * different moments: {@code fill} runs at the camera setup's return, where
     * the host has not yet run this frame's fog setup - in the world pass,
     * {@code updateFogColor} and {@code setupFog} follow the camera transform -
     * so the fog read there is the previous frame's end state. The fog setup's
     * return re-runs this sampler ({@code ShaderPackAccess.onFogSetupComplete})
     * before anything in the pass renders, so what the pack executor consumes
     * later in the same pass is this frame's fog.
     */
    public static void fillFog(ShaderFrameState state) {
        COLOR_BUFFER.clear();
        GL11.glGetFloat(GL11.GL_FOG_COLOR, COLOR_BUFFER);
        state.fogColor.set(COLOR_BUFFER.get(0), COLOR_BUFFER.get(1), COLOR_BUFFER.get(2));
        state.fogColorAlpha = COLOR_BUFFER.get(3);
        state.fogDensity = glGetFloat(GL11.GL_FOG_DENSITY);
        state.fogStart = glGetFloat(GL11.GL_FOG_START);
        state.fogEnd = glGetFloat(GL11.GL_FOG_END);
        state.fogMode = GL11.glGetInteger(GL11.GL_FOG_MODE);
    }

    // ------------------------------------------------------- celestial + shadow math
    // Pure functions of the frame's angles and the pack constants on the state: no GL
    // or Minecraft state, so the celestial and shadow seats are unit-testable
    // (diagnosis T0-4c/4d).

    /**
     * The scalar day-cycle angle the pack uniforms consume, converted from
     * Minecraft's celestial angle: the same cycle a quarter turn ahead, wrapped
     * into [0, 1). The game's angle is 0 at noon and 0.5 at midnight; the pack
     * convention the time derivations are written against reads 0.25 at noon
     * and 0.75 at midnight.
     */
    static float packScalarAngle(float celestialAngle) {
        float shifted = celestialAngle + 0.25f;
        return shifted - (float) Math.floor(shifted);
    }

    /**
     * The {@code shadowAngle} the packs consume, from the pack scalar angle:
     * the Iris fold (CelestialUniforms.getShadowAngle) - the angle of the
     * shadow-casting body within its own half cycle, always in [0, 0.5). By
     * day the body is the sun and the value is the scalar itself; by night the
     * moon takes over and the second half cycle folds back onto the first, so
     * a night scalar in [0.5, 1.0) reads as its distance past midnight
     * (hunt H1-02).
     */
    static float packShadowAngle(float packAngle) {
        return packAngle < 0.5f ? packAngle : packAngle - 0.5f;
    }

    /**
     * The world-space unit direction toward the sun, in the Iris convention
     * (CelestialUniforms): the base vector (0, 1, 0) carried by RotX(celestial *
     * 360°) - the sun's daily circle - tilted by the pack's sun path rotation about
     * the Z axis, then swung by RotY(-90°) into the world's frame. Celestial 0 is
     * noon, the sun at the zenith; 0.25 sets it in the west, 0.75 raises it in the
     * east.
     */
    static Vector3f sunDirectionWorld(float celestialAngle, float sunPathRotationDegrees) {
        Matrix4f rotation = new Matrix4f()
                .rotateY((float) Math.toRadians(-90.0))
                .rotateZ((float) Math.toRadians(sunPathRotationDegrees))
                .rotateX(celestialAngle * (float) (Math.PI * 2.0));
        return rotation.transformDirection(new Vector3f(0.0f, 1.0f, 0.0f));
    }

    /** The world-space direction toward the shadow-casting body: the sun by day, the moon by night. */
    static Vector3f shadowLightDirectionWorld(float celestialAngle, float sunPathRotationDegrees) {
        Vector3f sun = sunDirectionWorld(celestialAngle, sunPathRotationDegrees);
        return sun.y >= 0.0f ? sun : sun.negate();
    }

    /**
     * The rotation part of the shadow view, in the Iris rotation-sequence form
     * (ShadowMatrices.createBaselineModelViewMatrix): RotX(90°) * RotZ(-360° *
     * the casting body's celestial angle) * RotX(sunPathRotation). The casting
     * body's own angle drives the Z turn - the sun's celestial angle by day,
     * the moon's (half a cycle on) by night - so the rotation's third row is
     * the light direction itself and the frame turns with the body through the
     * zenith and midnight without a seam. Frustum planes built from projection
     * * this rotation are relative to the shadow pose, the convention the
     * culling stage pairs them under.
     *
     * <p>The lookAt form this replaces (diagnosis H1-10) picked its up by a
     * |lightDir.y| threshold: just before the noon zenith the up flipped
     * between (0, 1, 0) and (1, 0, 0) and the shadow map's in-plane orientation
     * snapped while the light direction itself moved smoothly. No up choice
     * repairs that - the roll is what the sequence fixes.
     */
    static Matrix4f shadowViewRotation(float celestialAngle, float sunPathRotationDegrees) {
        Vector3f sun = sunDirectionWorld(celestialAngle, sunPathRotationDegrees);
        float lightCelestial = sun.y >= 0.0f ? celestialAngle : celestialAngle - 0.5f;
        return new Matrix4f()
                .rotateX((float) Math.toRadians(90.0))
                .rotateZ(-lightCelestial * (float) (Math.PI * 2.0))
                .rotateX((float) Math.toRadians(sunPathRotationDegrees));
    }

    /**
     * The world-space shift that snaps the shadow camera centre onto the pack's
     * texel grid (its {@code shadowIntervalSize} directive): the camera position
     * is carried into the shadow view rotation's frame, its x/y are rounded to
     * the interval grid, and the difference is carried back through the
     * transposed rotation. The z (depth) component is never snapped - depth
     * precision is the near/far planes' business. Computed in double precision:
     * world coordinates are large and the shift itself is at most one interval.
     * Zero when the interval is not positive and finite (snapping off).
     */
    static Vector3d shadowSnapDeltaWorld(Matrix3fc shadowRotation, Vector3dc cameraPosition,
                                         float intervalSize) {
        if (!(intervalSize > 0.0f) || !Float.isFinite(intervalSize)) {
            return new Vector3d();
        }
        double cx = cameraPosition.x();
        double cy = cameraPosition.y();
        double cz = cameraPosition.z();
        double vx = shadowRotation.m00() * cx + shadowRotation.m10() * cy
                + shadowRotation.m20() * cz;
        double vy = shadowRotation.m01() * cx + shadowRotation.m11() * cy
                + shadowRotation.m21() * cz;
        double dx = Math.round(vx / intervalSize) * (double) intervalSize - vx;
        double dy = Math.round(vy / intervalSize) * (double) intervalSize - vy;
        return new Vector3d(
                shadowRotation.m00() * dx + shadowRotation.m01() * dy,
                shadowRotation.m10() * dx + shadowRotation.m11() * dy,
                shadowRotation.m20() * dx + shadowRotation.m21() * dy);
    }

    /** The shadow camera's pose: the frame camera displaced along the light direction. */
    static CameraPose shadowCameraPose(Vector3dc cameraPosition, Vector3fc lightDir,
                                       float distance) {
        return new CameraPose(
                cameraPosition.x() + lightDir.x() * distance,
                cameraPosition.y() + lightDir.y() * distance,
                cameraPosition.z() + lightDir.z() * distance,
                (float) Math.toDegrees(Math.atan2(-lightDir.x(), lightDir.z())),
                (float) Math.toDegrees(Math.asin(
                        Math.max(-1.0f, Math.min(1.0f, -lightDir.y())))));
    }

    /**
     * One halflife smoothing step, the packs' halflife directives' meaning:
     * the value approaches the target exponentially, halving the remaining
     * distance every half-life seconds of frame time, with the up/down pair
     * picking the half-life by direction. A non-positive half-life disables
     * smoothing in that direction (the value snaps to the target); a
     * non-positive frame time changes nothing.
     */
    static float smoothHalfLife(float current, float target, float dtSeconds,
                                float halfLifeUp, float halfLifeDown) {
        if (current == target) {
            return current;
        }
        float halfLife = target > current ? halfLifeUp : halfLifeDown;
        if (halfLife <= 0.0f) {
            return target;
        }
        if (dtSeconds <= 0.0f) {
            return current;
        }
        double factor = 1.0 - Math.exp(-LN_OF_2 * dtSeconds / halfLife);
        return (float) (current + (target - current) * factor);
    }

    /**
     * The environment's shadow camera over the fed state: the casting body's
     * direction, the pose and the culling frustum. Built from the frame's RAW
     * celestial angle - the angle {@link #fillCelestialAndShadow} built the
     * shader-side shadow matrices from. The state's {@code sunAngle} is the
     * pack scalar, a quarter cycle ahead of the raw angle; building the
     * culling volume from it rotated the volume a quarter day-cycle away from
     * the volume the shaders use and shifted the day/night caster flip
     * boundary with it (BH22-1).
     */
    static ShadowCamera shadowCameraOf(ShaderFrameState state) {
        Vector3f lightDir = shadowLightDirectionWorld(state.celestialAngle, state.sunPathRotation);
        // The view rotation is built from the same angle the light direction
        // above was derived from, so the frustum's frame is the view's frame.
        Matrix4f shadowRotation = shadowViewRotation(state.celestialAngle, state.sunPathRotation);
        // The pose's centre is the snapped camera position - the same delta the
        // feeder folded into the shadow model view - so the culling frustum
        // below (projection * rotation, pose-relative) and the shader-side view
        // describe the same shadow camera.
        Vector3d snapDelta = shadowSnapDeltaWorld(
                shadowRotation.get3x3(new Matrix3f()), state.cameraPosition,
                state.shadowIntervalSize);
        CameraPose pose = shadowCameraPose(
                new Vector3d(state.cameraPosition).add(snapDelta), lightDir, state.shadowDistance);
        // The frustum is built from the projection and the view ROTATION only: its
        // planes are relative to the shadow pose above, the convention the culling
        // stage pairs them under (it shifts section AABBs by -pose). Folding the
        // view's translation into the planes as well - as projection * the full
        // model view did - displaced the frustum by the light offset a second time
        // (diagnosis T0-4c).
        Matrix4f shadowCombined = new Matrix4f(state.shadowProjection)
                .mul(shadowRotation);
        return new ShadowCamera(lightDir, pose, frustumFromMatrix(shadowCombined));
    }

    /** The shadow camera's pieces: the casting body's direction, the pose and the frustum. */
    record ShadowCamera(Vector3f lightDirection, CameraPose pose, FrustumPlanes frustum) {
    }

    /**
     * Fills the celestial positions (view space) and the shadow matrix pair from the
     * frame's gbuffer model view, its celestial angle and the pack constants on the
     * state ({@code sunPathRotation}, {@code shadowDistance}).
     */
    static void fillCelestialAndShadow(ShaderFrameState state, float celestialAngle) {
        Vector3f sunDir = sunDirectionWorld(celestialAngle, state.sunPathRotation);
        // View space (the Iris convention): the frame's own model view carries the
        // world directions; the positions sit at the Iris radius of 100.
        state.sunPosition.set(state.gbufferModelView.transformDirection(
                new Vector3f(sunDir)).mul(100.0f));
        state.moonPosition.set(state.gbufferModelView.transformDirection(
                new Vector3f(sunDir).negate()).mul(100.0f));
        state.shadowLightPosition.set(sunDir.y >= 0.0f
                ? state.sunPosition : state.moonPosition);
        state.upPosition.set(state.gbufferModelView.transformDirection(
                new Vector3f(0.0f, 1.0f, 0.0f)).mul(100.0f));

        float distance = state.shadowDistance;
        Vector3f lightDir = sunDir.y >= 0.0f ? sunDir : new Vector3f(sunDir).negate();
        // The view is centred on the world origin with positions relative to the
        // main camera (the Iris shadow form): the Iris rotation sequence carries
        // the frame (see shadowViewRotation) and the eye translation rides on
        // it - the view is the rotation times the translation by -eye, the
        // lookAt composition with the sequence's rotation in the lookAt frame's
        // place.
        Matrix4f shadowView = shadowViewRotation(celestialAngle, state.sunPathRotation);
        shadowView.translate(
                -lightDir.x * distance, -lightDir.y * distance, -lightDir.z * distance);
        // Texel snapping (the pack's shadowIntervalSize directive): shift the
        // view's translation by the snapped centre's view-space delta, leaving
        // the rotation untouched. The environment's shadow pose applies the
        // same world-space delta, so culling and shading stay in agreement.
        Matrix3f shadowRotation = shadowView.get3x3(new Matrix3f());
        Vector3d snapDeltaWorld = shadowSnapDeltaWorld(
                shadowRotation, state.cameraPosition, state.shadowIntervalSize);
        if (snapDeltaWorld.lengthSquared() > 0.0) {
            Vector3f snapDeltaView = shadowRotation.transform(
                    new Vector3f((float) snapDeltaWorld.x, (float) snapDeltaWorld.y,
                            (float) snapDeltaWorld.z));
            shadowView.setTranslation(
                    shadowView.m30() - snapDeltaView.x,
                    shadowView.m31() - snapDeltaView.y,
                    shadowView.m32() - snapDeltaView.z);
        }
        state.shadowModelView.set(shadowView);
        state.shadowModelViewInverse.set(shadowView).invert();
        // The projection carries the pack's shadow camera directives: the near
        // and far planes are the directives' own (the pre-directive form derived
        // the far plane as twice the distance), and a declared fov switches the
        // orthographic box to a perspective frustum of square aspect.
        Matrix4f shadowProjection = state.shadowFov != null
                ? new Matrix4f().perspective(
                        (float) Math.toRadians(state.shadowFov), 1.0f,
                        state.shadowNearPlane, state.shadowFarPlane)
                : new Matrix4f().ortho(
                        -distance, distance, -distance, distance,
                        state.shadowNearPlane, state.shadowFarPlane);
        state.shadowProjection.set(shadowProjection);
        state.shadowProjectionInverse.set(shadowProjection).invert();
    }

    private static void readGlMatrix(int pname, Matrix4f out) {
        MATRIX_BUFFER.clear();
        GL11.glGetFloat(pname, MATRIX_BUFFER);
        out.set(MATRIX_BUFFER);
    }

    private static float glGetFloat(int pname) {
        COLOR_BUFFER.clear();
        GL11.glGetFloat(pname, COLOR_BUFFER);
        return COLOR_BUFFER.get(0);
    }

    /**
     * The near plane of a GL perspective projection from its column-major
     * elements: with P[2][2] = -(far+near)/(far-near) and
     * P[2][3] = -2*far*near/(far-near), near = P[2][3] / (P[2][2] - 1).
     * A projection without that form (ortho, identity) yields a non-positive
     * or non-finite value and the caller keeps its previous near.
     */
    static float nearPlaneFromProjection(Matrix4f projection) {
        float[] flat = projection.get(new float[16]);
        return flat[14] / (flat[10] - 1.0f);
    }

    /**
     * The world-space camera position for a frame viewed by the entity whose
     * interpolated feet stand at (feetX, feetY, feetZ): the feet plus the
     * translation column of the model view's inverse. The vanilla model view
     * holds no world translation, so the inverse's translation is the
     * camera's offset from the feet anchor in world axes (the eye height,
     * the 0.05 nudge and any third-person boom, rotated back into world
     * axes); adding the feet turns it into the absolute position the packs
     * read. Null when the inverse carries a non-finite translation (a
     * degenerate matrix), in which case the feeder falls back to the view
     * entity's eye position.
     */
    static @org.jetbrains.annotations.Nullable Vector3d cameraPositionFromModelView(
            Matrix4fc modelView, double feetX, double feetY, double feetZ) {
        Matrix4f inverse = new Matrix4f(modelView).invert();
        double x = inverse.m30();
        double y = inverse.m31();
        double z = inverse.m32();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        return new Vector3d(feetX + x, feetY + y, feetZ + z);
    }

    /**
     * Derives the frame's camera position and gbuffer matrices from the raw
     * GL model view in one atomic step (CS-1). The packs' convention pairs an
     * ABSOLUTE eye position ({@code cameraPosition}, world coordinates) with
     * an eye-relative model view - a pure rotation whose translation column
     * is exactly zero - because their world reconstruction is
     * {@code gbufferModelViewInverse * viewPos + cameraPosition}. The raw
     * vanilla model view is neither half of that pair: {@code orientCamera}
     * stacks only local terms (the 0.05 nudge, the pitch/yaw rotations, the
     * -eyeHeight drop, the third-person boom) over the view entity's feet,
     * so the raw matrix is a feet-relative transform, and pairing it with
     * the absolute eye double-applied the local offset at every consumer
     * (pack terrain, the pack frustum, composite world reconstruction,
     * terrain shadow sampling, the Lane 2 shadow windows).
     * <p>
     * The order inside is load-bearing: the absolute eye is composed from
     * the RAW matrix first ({@code feet + inverse(rawMV)} translation, see
     * {@link #cameraPositionFromModelView}), and only afterwards is the
     * gbuffer copy's translation column stripped. Stripping first would
     * delete the eye height and the third-person boom from the derived
     * position. A raw matrix that does not invert to a finite offset falls
     * back to the view entity's eye position (feet + eye height). The
     * previous pair is carried in the same normalized convention, so motion
     * derivations (TAA / motion vectors) see one convention on both frames;
     * the first feed and a dimension change snap the previous pair onto the
     * current one.
     */
    static void applyCameraAndGbufferMatrices(
            ShaderFrameState state, Matrix4fc rawModelView, Matrix4fc projection,
            double feetX, double feetY, double feetZ, float eyeHeight,
            boolean snapPrevious, Matrix4f previousModelView, Matrix4f previousProjection) {
        // (a) The absolute eye (W) off the raw matrix, before any stripping.
        Vector3d camera = cameraPositionFromModelView(rawModelView, feetX, feetY, feetZ);
        double newCamX = camera != null ? camera.x : feetX;
        double newCamY = camera != null ? camera.y : feetY + eyeHeight;
        double newCamZ = camera != null ? camera.z : feetZ;
        if (snapPrevious) {
            state.previousCameraPosition.set(newCamX, newCamY, newCamZ);
        } else {
            state.previousCameraPosition.set(state.cameraPosition);
        }
        state.cameraPosition.set(newCamX, newCamY, newCamZ);

        // (b) The gbuffer model view normalized to the eye-relative pure
        // rotation (E -> V): the translation column is exactly zero.
        state.gbufferModelView.set(rawModelView);
        state.gbufferModelView.m30(0.0f).m31(0.0f).m32(0.0f);
        state.gbufferProjection.set(projection);
        if (snapPrevious) {
            state.gbufferPreviousModelView.set(state.gbufferModelView);
            state.gbufferPreviousProjection.set(state.gbufferProjection);
        } else {
            state.gbufferPreviousModelView.set(previousModelView);
            state.gbufferPreviousProjection.set(previousProjection);
        }
        state.gbufferModelViewInverse.set(state.gbufferModelView).invert();
        state.gbufferProjectionInverse.set(state.gbufferProjection).invert();
        previousModelView.set(state.gbufferModelView);
        previousProjection.set(state.gbufferProjection);
    }

    /**
     * The weather feed's translation pair, taken off the frame's camera
     * position (the eye, W) rather than the view entity's feet: the weather
     * prologue composes its column vertices in eye space and transforms them
     * by the eye-relative gbuffer model view, so the feed must live in the
     * same space (CS-1). {@code weatherParams0} is floor(eye) - eye per axis
     * with y negated (plus the inverse rain/snow radius);
     * {@code weatherParams1.xy} is the eye's fractional part.
     */
    static void applyWeatherParams(ShaderFrameState state, float invRadius, float partialTicks) {
        double wX = state.cameraPosition.x;
        double wY = state.cameraPosition.y;
        double wZ = state.cameraPosition.z;
        state.weatherParams0.set(
                (float) (Math.floor(wX) - wX), (float) -wY, (float) (Math.floor(wZ) - wZ),
                invRadius);
        state.weatherParams1.set(
                (float) (wX - Math.floor(wX)), (float) (wZ - Math.floor(wZ)),
                partialTicks, (float) (state.worldTime + partialTicks));
    }

    /** A player gauge normalized into the packs' [0, 1] range; a non-positive max reads 0. */
    static float normalizedGauge(float current, float max) {
        if (max <= 0.0f) {
            return 0.0f;
        }
        float value = current / max;
        return value < 0.0f ? 0.0f : Math.min(value, 1.0f);
    }

    /**
     * The pack id of a held stack: the active pack's item.properties mapping
     * through its block rendering settings (whose unmapped value is -1, the
     * id an unmapped item reads), or the raw registry id while no pack
     * settings are pushed. An empty stack reads -1 either way. Public because
     * the rendered-item bracket mixin resolves the stack being rendered
     * through this same seat - one conversion, never a second copy.
     */
    public static int heldItemId(ItemStack stack,
                          org.soutalab.facet.shader.block_rendering.BlockRenderingSettings
                                  packSettings) {
        if (stack.isEmpty()) {
            return -1;
        }
        Item item = stack.getItem();
        if (packSettings != null) {
            net.minecraft.util.ResourceLocation name = item.getRegistryName();
            if (name == null) {
                return -1;
            }
            return packSettings.resolveItemId(
                    new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                            name.getNamespace(), name.getPath()));
        }
        return Item.getIdFromItem(item);
    }

    /**
     * Advances and returns the player mood the pack reads as {@code playerMood}.
     * <p>
     * This game computes no mood value: 1.12.2's client spends the same
     * darkness signal only on the cave ambience sound
     * ({@code WorldClient.playMoodSoundAndCheckLight} - a random dark block
     * near the player, a countdown, the sound), and the era's Iris port leaves
     * the uniform at 0 with the question open. The tracked value exists from
     * the modern game on, on the player ({@code LocalPlayer.getCurrentMood},
     * which is what Iris feeds the uniform from), computed by a fixed
     * algorithm: once per tick, sample one random block in the 17x17x17 cube
     * around the player's eyes; skylight pulls the mood down in proportion,
     * block light at or below 1 lets it climb (full darkness reaches 1.0 in
     * 6000 ticks); at 1.0 the cave sound plays and the mood resets to 0.
     * This tracker reproduces that algorithm's value feeder-side - the value
     * only; the sound stays the game's own seat, which already plays it -
     * advancing once per world-time tick the frame feed observes, with a
     * catch-up cap so a long pause or a time jump cannot burst-sample.
     */
    private static float advancePlayerMood(Minecraft mc, World world) {
        if (moodWorld != world) {
            moodWorld = world;
            moodValue = 0.0f;
            moodWorldTime = Long.MIN_VALUE;
        }
        long now = world.getWorldTime();
        if (moodWorldTime == Long.MIN_VALUE || now < moodWorldTime) {
            moodWorldTime = now;
            return moodValue;
        }
        long elapsed = now - moodWorldTime;
        moodWorldTime = now;
        long steps = Math.min(elapsed, 20L);
        for (long i = 0; i < steps; i++) {
            Vec3d eyes = mc.player.getPositionEyes(1.0f);
            BlockPos sample = new BlockPos(
                    eyes.x + MOOD_RANDOM.nextInt(17) - 8,
                    eyes.y + MOOD_RANDOM.nextInt(17) - 8,
                    eyes.z + MOOD_RANDOM.nextInt(17) - 8);
            moodValue = moodStep(moodValue,
                    world.getLightFor(EnumSkyBlock.SKY, sample),
                    world.getLightFor(EnumSkyBlock.BLOCK, sample));
        }
        return moodValue;
    }

    /**
     * One tick of the mood algorithm against one sampled block's light: the
     * pure step, split out so the arithmetic is testable without a world.
     * Skylight above zero dominates (a sky-lit sample always lowers the
     * mood); otherwise the block light decides, with light 1 the neutral
     * point. Reaching 1.0 resets to 0 (the moment the modern game plays the
     * cave sound); the floor clamps at 0.
     */
    static float moodStep(float mood, int skyLight, int blockLight) {
        float next;
        if (skyLight > 0) {
            next = mood - (skyLight / 15.0f) * 0.015f;
        } else {
            next = mood - (blockLight - 1) / 6000.0f;
        }
        if (next >= 1.0f) {
            return 0.0f;
        }
        return Math.max(next, 0.0f);
    }

    /**
     * Builds the state's BIOME_* stareval constants from the biome registry
     * (once - registry ids are fixed for the run): define name from the
     * registry path, value the registry id the biome uniform carries.
     */
    private static void fillBiomeDefineIds(ShaderFrameState state) {
        if (!state.biomeIdsByDefine.isEmpty()) {
            return;
        }
        for (net.minecraft.world.biome.Biome biome : net.minecraft.world.biome.Biome.REGISTRY) {
            net.minecraft.util.ResourceLocation name =
                    net.minecraft.world.biome.Biome.REGISTRY.getNameForObject(biome);
            if (name != null) {
                state.biomeIdsByDefine.put(
                        "BIOME_" + name.getPath().toUpperCase(java.util.Locale.ROOT),
                        net.minecraft.world.biome.Biome.getIdForBiome(biome));
            }
        }
    }

    /** The packs' lightning position: the first live bolt in player space, or all zero. */
    private static void fillLightning(ShaderFrameState state, World world) {
        state.lightningBoltPosition.set(0.0f, 0.0f, 0.0f, 0.0f);
        for (Entity entity : world.loadedEntityList) {
            if (entity instanceof net.minecraft.entity.effect.EntityLightningBolt) {
                state.lightningBoltPosition.set(lightningBoltPositionOf(
                        entity.posX, entity.posY, entity.posZ, state.cameraPosition));
                return;
            }
        }
    }

    /** A bolt's position relative to the camera - player space - with the rendering flag set. */
    static Vector4f lightningBoltPositionOf(double boltX, double boltY, double boltZ,
                                            Vector3dc cameraPosition) {
        return new Vector4f(
                (float) (boltX - cameraPosition.x()),
                (float) (boltY - cameraPosition.y()),
                (float) (boltZ - cameraPosition.z()),
                1.0f);
    }

    /** The executor's per-frame environment over the just-fed state. */
    public static PackFrameEnvironment buildEnvironment(Minecraft mc, ShaderFrameState state,
                                                        float partialTicks,
                                                        ActiveRenderTargets swapchain) {
        return buildEnvironment(mc, state, partialTicks, swapchain,
                PackFrameEnvironment.Lane2Windows.NONE);
    }

    /**
     * The executor's per-frame environment over the just-fed state, with the Lane 2
     * windows provider of the frame - the capture-backed {@code PackLane2Windows}
     * when the pass' head opened a capture, {@code Lane2Windows.NONE} otherwise.
     */
    public static PackFrameEnvironment buildEnvironment(Minecraft mc, ShaderFrameState state,
                                                        float partialTicks,
                                                        ActiveRenderTargets swapchain,
                                                        PackFrameEnvironment.Lane2Windows lane2) {
        Entity view = mc.getRenderViewEntity();
        float yaw = view.prevRotationYaw + (view.rotationYaw - view.prevRotationYaw) * partialTicks;
        float pitch = view.prevRotationPitch + (view.rotationPitch - view.prevRotationPitch) * partialTicks;
        CameraPose mainCamera = new CameraPose(
                state.cameraPosition.x, state.cameraPosition.y, state.cameraPosition.z, yaw, pitch);
        Matrix4f combined = new Matrix4f(state.gbufferProjection).mul(state.gbufferModelView);
        FrustumPlanes mainFrustum = frustumFromMatrix(combined);

        float shadowDistance = state.shadowDistance;
        ShadowCamera shadow = shadowCameraOf(state);
        CameraPose shadowCamera = shadow.pose();
        FrustumPlanes shadowFrustum = shadow.frustum();

        PackWeatherFeed.WeatherState weather = new PackWeatherFeed.WeatherState(
                state.weatherParams0.x, state.weatherParams0.y, state.weatherParams0.z,
                state.weatherParams0.w,
                state.weatherParams1.x, state.weatherParams1.y,
                partialTicks, state.weatherParams1.w,
                state.worldTime % 1024L, state.worldTime % 1024L,
                state.rainStrength, state.weatherParams2.w, state.weatherParams3.x);

        // The outside-plan textures (diagnosis T0-5a): the backend's atlas and
        // lightmap mirrors for this frame. Captured here, per environment, because
        // the mirrors are recreated on resource reloads; either stays null until
        // the backend has established it, and the executor then falls back for
        // that name only.
        PackFrameEnvironment.ResolvedTexture atlasTexture = null;
        PackFrameEnvironment.ResolvedTexture lightmapTexture = null;
        PackFrameEnvironment.ResolvedTexture atlasNormalsTexture = null;
        PackFrameEnvironment.ResolvedTexture atlasSpecularTexture = null;
        if (org.soutalab.facet.vulkan.FacetBackends.current()
                instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter backend) {
            atlasTexture = backend.facet$packAtlasTexture();
            lightmapTexture = backend.facet$packLightmapTexture();
            atlasNormalsTexture = backend.facet$packAtlasNormalsTexture();
            atlasSpecularTexture = backend.facet$packAtlasSpecularTexture();
        }
        final PackFrameEnvironment.ResolvedTexture atlas = atlasTexture;
        final PackFrameEnvironment.ResolvedTexture lightmap = lightmapTexture;
        final PackFrameEnvironment.ResolvedTexture atlasNormals = atlasNormalsTexture;
        final PackFrameEnvironment.ResolvedTexture atlasSpecular = atlasSpecularTexture;

        return new PackFrameEnvironment() {
            @Override
            public CameraPose mainCamera() {
                return mainCamera;
            }

            @Override
            public FrustumPlanes mainFrustum() {
                return mainFrustum;
            }

            @Override
            public CameraPose shadowCamera() {
                return shadowCamera;
            }

            @Override
            public FrustumPlanes shadowFrustum() {
                return shadowFrustum;
            }

            @Override
            public float shadowDistance() {
                return shadowDistance;
            }

            @Override
            public ActiveRenderTargets swapchainTargets() {
                return swapchain;
            }

            @Override
            public PackWeatherFeed.WeatherState weather() {
                return weather;
            }

            @Override
            public Lane2Windows lane2() {
                return lane2;
            }

            @Override
            public Optional<ResolvedTexture> texture(String name) {
                return PackFrameEnvironment.resolveOutsidePlan(name, atlas, lightmap,
                        atlasNormals, atlasSpecular);
            }
        };
    }

    /** Gribb-Hartmann frustum extraction from a combined projection*view matrix. */
    static FrustumPlanes frustumFromMatrix(Matrix4f m) {
        float[] planes = new float[FrustumPlanes.FLOAT_COUNT];
        // Rows of the combined matrix, read through the column-major flat array.
        // Matrix4f.get(int, int) must not be used for this: on JOML 1.10.5 it returns
        // the element transposed relative to the logical matrix transform applies
        // (a translation's x offset, logically at row 0 / column 3, comes back from
        // get(3, 0)), so rows read that way are the transposed matrix's rows and the
        // extracted frustum ends up around the world origin instead of the camera.
        float[] flat = m.get(new float[16]);
        float[][] rows = new float[4][4];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                rows[row][col] = flat[col * 4 + row];
            }
        }
        writePlane(planes, FrustumPlanes.LEFT, rows[3], rows[0], 1.0f);
        writePlane(planes, FrustumPlanes.RIGHT, rows[3], rows[0], -1.0f);
        writePlane(planes, FrustumPlanes.BOTTOM, rows[3], rows[1], 1.0f);
        writePlane(planes, FrustumPlanes.TOP, rows[3], rows[1], -1.0f);
        writePlane(planes, FrustumPlanes.NEAR, rows[3], rows[2], 1.0f);
        writePlane(planes, FrustumPlanes.FAR, rows[3], rows[2], -1.0f);
        return FrustumPlanes.of(planes);
    }

    private static void writePlane(float[] out, int plane, float[] row3, float[] rowN, float sign) {
        float a = row3[0] + sign * rowN[0];
        float b = row3[1] + sign * rowN[1];
        float c = row3[2] + sign * rowN[2];
        float d = row3[3] + sign * rowN[3];
        float length = (float) Math.sqrt(a * a + b * b + c * c);
        if (length > 0.0f) {
            a /= length;
            b /= length;
            c /= length;
            d /= length;
        }
        int offset = plane * 4;
        out[offset] = a;
        out[offset + 1] = b;
        out[offset + 2] = c;
        out[offset + 3] = d;
    }
}
