/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 * Packs all built-in shader pack uniforms and stareval custom uniforms into a single std140 UBO
 * layout (PackExecutionPlan.PackUniformLayout) and writes them into an FFM MemorySegment once per
 * frame — eliminating per-draw glUniform* calls entirely (V040-FINAL-PLAN section 2.2 P0 & 2.3).
 */
package org.soutalab.facet.shader.uniforms;

import org.joml.Matrix3f;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector2f;
import org.joml.Vector2i;
import org.joml.Vector3d;
import org.joml.Vector3i;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4fc;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.core.shader.PackStageSlice;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout.UniformField;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout.UniformType;
import org.soutalab.facet.shader.model.UniformHolder;
import org.soutalab.facet.shader.model.UniformUpdateFrequency;
import org.soutalab.facet.shader.parsing.BiomeCategories;
import org.soutalab.facet.shader.uniforms.custom.CustomUniforms;
import org.soutalab.facet.shader.uniforms.custom.cached.CachedUniform;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class Std140UniformPacker {

    @FunctionalInterface
    private interface FieldWriter {
        void write(MemorySegment segment, int offset, FrameContext ctx, ShaderFrameState state,
                   PackStageSlice slice);
    }

    private record BoundField(UniformField field, FieldWriter writer) {
    }

    private final PackUniformLayout layout;
    private final List<BoundField> boundFields;
    private final CustomUniforms customUniforms;
    /**
     * The harvested extra members no writer supplies (R-218): neither a
     * builtin, nor a stareval custom, nor a pack-declared constant
     * initializer - they carry the zero writer, and their names are retained
     * here, in harvest order, so a pack compile can report exactly which
     * declared members read defined zeros instead of supplied values.
     */
    private final List<String> unsuppliedUniforms;
    private final float[] matScratch = new float[16];
    /**
     * The frame the stareval custom uniforms were last evaluated for (hunt H1-07):
     * {@link #writeFrame} runs once per stage slice - three times per frame - and an
     * unconditional {@code updateAll()} per write made {@code smooth(...)} converge
     * three times too fast and handed each slice a different {@code smooth()} /
     * {@code random()} value for the same frame. Evaluation is a frame-level act:
     * the first slice write of a frame evaluates, the rest write the same cached
     * values. Frame ids are non-negative ({@link FrameContext}), so -1 is "never".
     */
    private long customUniformsFrameId = -1L;

    private Std140UniformPacker(PackUniformLayout layout, List<BoundField> boundFields,
                                CustomUniforms customUniforms, List<String> unsuppliedUniforms) {
        this.layout = layout;
        this.boundFields = List.copyOf(boundFields);
        this.customUniforms = customUniforms;
        this.unsuppliedUniforms = List.copyOf(unsuppliedUniforms);
    }

    public PackUniformLayout layout() {
        return layout;
    }

    /**
     * The names of the harvested extra members that fell to the zero writer
     * unsupplied (see the field's doc), in harvest order. Empty when every
     * harvested member is supplied by a builtin, a custom or an initializer.
     */
    public List<String> unsuppliedUniforms() {
        return unsuppliedUniforms;
    }

    /** The count of {@link #unsuppliedUniforms()}. */
    public int unsuppliedUniformCount() {
        return unsuppliedUniforms.size();
    }

    public CustomUniforms customUniforms() {
        return customUniforms;
    }

    /**
     * Evaluates all stareval custom uniforms and writes every built-in and custom uniform into
     * {@code packUniformUbo} in a single sequential pass, as the gbuffer stage reads them.
     */
    public void writeFrame(MemorySegment packUniformUbo, FrameContext ctx, ShaderFrameState state) {
        writeFrame(packUniformUbo, ctx, state, PackStageSlice.GBUFFER);
    }

    /**
     * As {@link #writeFrame(MemorySegment, FrameContext, ShaderFrameState)}, writing the
     * block as the given stage reads it: the fixed-function matrix aliases
     * ({@code iris_ModelViewMatrix} and family) take the stage's own matrices, while every
     * explicitly named field keeps the same value in every slice (see {@link PackStageSlice}).
     */
    public void writeFrame(MemorySegment packUniformUbo, FrameContext ctx, ShaderFrameState state,
                           PackStageSlice slice) {
        Objects.requireNonNull(packUniformUbo, "packUniformUbo");
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(slice, "slice");
        if (packUniformUbo.byteSize() < layout.blockSizeBytes()) {
            throw new IllegalArgumentException("packUniformUbo size " + packUniformUbo.byteSize()
                    + " is smaller than layout blockSizeBytes " + layout.blockSizeBytes());
        }
        if (customUniforms != null && ctx.frameId() != customUniformsFrameId) {
            customUniforms.updateAll();
            customUniformsFrameId = ctx.frameId();
        }
        for (BoundField bf : boundFields) {
            bf.writer.write(packUniformUbo, bf.field.offsetBytes(), ctx, state, slice);
        }
    }

    /**
     * Builds the complete standard Iris/OptiFine built-in uniform set plus all exported stareval
     * custom uniforms from {@code customUniformsBuilder}, packed into one std140 block.
     */
    public static Std140UniformPacker buildStandard(
            CustomUniforms.Builder customUniformsBuilder,
            ShaderFrameState liveStateRef) {
        return buildStandard(customUniformsBuilder, liveStateRef, List.of());
    }

    /**
     * One uniform member a pack program carries that neither the standard set nor the
     * pack's stareval exports cover: harvested from the program by the pack compiler
     * and appended to the layout after the custom uniforms, in harvest order. The
     * executor binds this one layout for every program of the pack, so a member the
     * layout does not carry has no defined bytes at all; a harvested member's writer
     * is the zero writer, the value GL itself presents for a uniform the host never
     * sets (which is exactly a pack-declared uniform with no stareval definition).
     * {@code alignmentBytes} / {@code sizeBytes} are the member's std140 geometry as
     * the lowering computes it (arrays included), which the field type alone cannot
     * express.
     * <p>
     * A member whose declaration carries a constant initializer
     * ({@code uniform float declaredLevel = 192.0;}) is the one exception: GL presents
     * the initializer's value until a host write replaces it, and the host never
     * writes these members, so the initializer IS the member's defined value. Such a
     * member carries it in {@code defaultValue} - the lowering's evaluated components
     * (see {@code ModGlslTranslator}'s uniform defaults), in component order,
     * matrices column by column, one element after another for arrays - and its
     * writer is the constant writer instead of the zero writer. {@code defaultValue}
     * is null when no program of the pack declares an initializer for the name; when
     * several do, the harvest keeps the first, like it keeps the first member.
     */
    public record ExtraUniform(String name, UniformType type, int alignmentBytes, int sizeBytes,
                               int arrayLength, float[] defaultValue) {
        public ExtraUniform {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
            if (alignmentBytes <= 0 || sizeBytes <= 0) {
                throw new IllegalArgumentException("extra uniform extent must be positive");
            }
            if (arrayLength < 0) {
                throw new IllegalArgumentException("extra uniform array length must not be negative");
            }
            if (defaultValue != null) {
                int expected = componentsOf(type) * Math.max(arrayLength, 1);
                if (defaultValue.length != expected) {
                    throw new IllegalArgumentException("extra uniform " + name + " carries "
                            + defaultValue.length + " default components for " + type
                            + (arrayLength > 0 ? "[" + arrayLength + "]" : "")
                            + ", which takes " + expected);
                }
                defaultValue = defaultValue.clone();
            }
        }

        /** A member with no declared initializer: the zero writer defines its bytes. */
        public ExtraUniform(String name, UniformType type, int alignmentBytes, int sizeBytes) {
            this(name, type, alignmentBytes, sizeBytes, 0, null);
        }

        @Override
        public float[] defaultValue() {
            return defaultValue == null ? null : defaultValue.clone();
        }

        /** The scalar components one element of {@code type} carries (matrices: all of them). */
        static int componentsOf(UniformType type) {
            return switch (type) {
                case FLOAT, INT, UINT, DOUBLE -> 1;
                case VEC2, IVEC2, DVEC2 -> 2;
                case VEC3, IVEC3, DVEC3 -> 3;
                case VEC4, IVEC4, DVEC4 -> 4;
                case MAT2, DMAT2 -> 4;
                case MAT2X3, MAT3X2, DMAT2X3, DMAT3X2 -> 6;
                case MAT2X4, MAT4X2, DMAT2X4, DMAT4X2 -> 8;
                case MAT3, DMAT3 -> 9;
                case MAT3X4, MAT4X3, DMAT3X4, DMAT4X3 -> 12;
                case MAT4, DMAT4 -> 16;
            };
        }
    }

    /**
     * As {@link #buildStandard(CustomUniforms.Builder, ShaderFrameState)}, with the
     * pack's harvested extra members (see {@link ExtraUniform}) appended after the
     * custom uniforms. An extra whose name a standard or custom field already
     * carries is skipped: the registered writer wins, and the lowering's size check
     * then holds the program's declaration to the registered field's size.
     */
    public static Std140UniformPacker buildStandard(
            CustomUniforms.Builder customUniformsBuilder,
            ShaderFrameState liveStateRef,
            List<ExtraUniform> extraUniforms) {
        Builder b = new Builder();
        registerBuiltins(b);

        CustomUniforms compiledCustom = null;
        if (customUniformsBuilder != null) {
            compiledCustom = customUniformsBuilder.build(holder -> registerBuiltinInputsForStareval(holder, liveStateRef));
            for (CachedUniform cu : compiledCustom.getExportedUniforms()) {
                b.addCustom(cu);
            }
        }
        if (extraUniforms != null) {
            List<String> unsupplied = new ArrayList<>();
            for (ExtraUniform extra : extraUniforms) {
                float[] declared = extra.defaultValue();
                if (declared != null) {
                    b.addConstantSized(extra.name(), extra.type(), extra.alignmentBytes(),
                            extra.sizeBytes(), extra.arrayLength(), declared);
                } else {
                    // An extra whose name no builtin or custom registered
                    // falls to the zero writer unsupplied (R-218): retain
                    // the name so the compile can report it. An extra whose
                    // name IS registered keeps the registered writer and is
                    // supplied by definition.
                    if (!b.hasField(extra.name())) {
                        unsupplied.add(extra.name());
                    }
                    b.addZeroSized(extra.name(), extra.type(), extra.alignmentBytes(),
                            extra.sizeBytes(), extra.arrayLength());
                }
            }
            b.unsuppliedUniforms(unsupplied);
        }
        return b.build(compiledCustom);
    }

    private static void registerBuiltinInputsForStareval(UniformHolder h, ShaderFrameState s) {
        UniformUpdateFrequency perFrame = UniformUpdateFrequency.PER_FRAME;
        h.uniform1f(perFrame, "viewWidth", () -> (float) s.viewWidth);
        h.uniform1f(perFrame, "viewHeight", () -> (float) s.viewHeight);
        h.uniform1f(perFrame, "aspectRatio", s::aspectRatio);
        h.uniform1i(perFrame, "worldTime", () -> (int) (s.worldTime % 24000L));
        h.uniform1i(perFrame, "worldDay", () -> s.worldDay);
        h.uniform1i(perFrame, "moonPhase", () -> s.moonPhase);
        h.uniform1f(perFrame, "sunAngle", () -> s.sunAngle);
        h.uniform1f(perFrame, "shadowAngle", () -> s.shadowAngle);
        h.uniform1f(perFrame, "frameTime", () -> s.frameTime);
        h.uniform1f(perFrame, "frameTimeCounter", () -> s.frameTimeCounter);
        h.uniform1i(perFrame, "frameCounter", () -> s.frameCounter);
        h.uniform1f(perFrame, "rainStrength", () -> s.rainStrength);
        h.uniform1f(perFrame, "wetness", () -> s.wetness);
        h.uniform1f(perFrame, "thunderStrength", () -> s.thunderStrength);
        h.uniform1i(perFrame, "isEyeInWater", () -> s.isEyeInWater);
        h.uniform1f(perFrame, "nightVision", () -> s.nightVision);
        h.uniform1f(perFrame, "blindness", () -> s.blindness);
        h.uniform1f(perFrame, "darknessFactor", () -> s.darknessFactor);
        h.uniform1f(perFrame, "screenBrightness", () -> s.screenBrightness);
        h.uniform1f(perFrame, "near", () -> s.nearPlane);
        h.uniform1f(perFrame, "far", () -> s.farPlane);
        h.uniform1f(perFrame, "centerDepthSmooth", () -> s.centerDepthSmooth);
        h.uniform1f(perFrame, "cloudHeight", () -> s.cloudHeight);
        h.uniform1f(perFrame, "eyeAltitude", () -> (float) s.cameraPosition.y);
        h.uniform3d(perFrame, "cameraPosition", () -> new Vector3d(s.cameraPosition));
        h.uniform3d(perFrame, "previousCameraPosition", () -> new Vector3d(s.previousCameraPosition));
        h.uniform3f(perFrame, "skyColor", s::skyColor);
        h.uniform3f(perFrame, "fogColor", s::fogColor);
        h.uniform1f(perFrame, "fogDensity", () -> s.fogDensity);
        h.uniform1f(perFrame, "fogStart", () -> s.fogStart);
        h.uniform1f(perFrame, "fogEnd", () -> s.fogEnd);
        h.uniform1i(perFrame, "fogMode", () -> s.fogMode);
        h.uniform1i(perFrame, "heldItemId", () -> s.heldItemId);
        h.uniform1i(perFrame, "heldBlockLightValue", () -> s.heldBlockLightValue);
        h.uniform1i(perFrame, "heldItemId2", () -> s.heldItemId2);
        h.uniform1i(perFrame, "heldBlockLightValue2", () -> s.heldBlockLightValue2);
        h.uniform1i(perFrame, "entityId", () -> s.entityId);
        h.uniform1i(perFrame, "blockEntityId", () -> s.blockEntityId);
        h.uniform1i(perFrame, "biome", () -> s.biomeId);
        h.uniform1i(perFrame, "biome_category", () -> s.biomeCategory);
        h.uniform1i(perFrame, "biome_precipitation", () -> s.biomePrecipitation);
        h.uniform1f(perFrame, "temperature", () -> s.biomeTemperature);
        h.uniform1f(perFrame, "rainfall", () -> s.biomeRainfall);
        h.uniform1b(perFrame, "hideGUI", () -> s.hideGUI);
        h.uniform1b(perFrame, "firstPersonCamera", () -> s.firstPersonCamera);
        h.uniform1b(perFrame, "is_sneaking", () -> s.isSneaking);
        h.uniform1b(perFrame, "is_sprinting", () -> s.isSprinting);
        h.uniform1b(perFrame, "is_on_ground", () -> s.isOnGround);
        h.uniform1b(perFrame, "is_spectator", () -> s.isSpectator);
        h.uniform1b(perFrame, "is_hurt", () -> s.isHurt);
        h.uniform1b(perFrame, "is_invisible", () -> s.isInvisible);
        h.uniform1b(perFrame, "is_burning", () -> s.isBurning);
        h.uniform1f(perFrame, "playerMood", () -> s.playerMood);
        h.uniform1f(perFrame, "currentPlayerHealth", () -> s.currentPlayerHealth);
        h.uniform1f(perFrame, "maxPlayerHealth", () -> s.maxPlayerHealth);
        h.uniform2i(perFrame, "eyeBrightness", () -> new Vector2i(s.eyeBrightnessBlock, s.eyeBrightnessSky));
        h.uniform2f(perFrame, "eyeBrightnessSmooth", () -> new Vector2f(s.eyeBrightnessSmoothBlock, s.eyeBrightnessSmoothSky));
        h.uniformMatrix(perFrame, "gbufferModelView", s::gbufferModelView);
        h.uniformMatrix(perFrame, "gbufferModelViewInverse", s::gbufferModelViewInverse);
        h.uniformMatrix(perFrame, "gbufferPreviousModelView", s::gbufferPreviousModelView);
        h.uniformMatrix(perFrame, "gbufferProjection", s::gbufferProjection);
        h.uniformMatrix(perFrame, "gbufferProjectionInverse", s::gbufferProjectionInverse);
        h.uniformMatrix(perFrame, "gbufferPreviousProjection", s::gbufferPreviousProjection);
        h.uniformMatrix(perFrame, "shadowModelView", s::shadowModelView);
        h.uniformMatrix(perFrame, "shadowModelViewInverse", s::shadowModelViewInverse);
        h.uniformMatrix(perFrame, "shadowProjection", s::shadowProjection);
        h.uniformMatrix(perFrame, "shadowProjectionInverse", s::shadowProjectionInverse);
        // The block writers below carried these names without a stareval input
        // (diagnosis T1-2): a pack custom uniform whose expression reads the
        // celestial positions, the entity colour or the atlas extent could not
        // resolve them even though the block supplied them.
        h.uniform3f(perFrame, "sunPosition", () -> s.sunPosition);
        h.uniform3f(perFrame, "moonPosition", () -> s.moonPosition);
        h.uniform3f(perFrame, "shadowLightPosition", () -> s.shadowLightPosition);
        h.uniform3f(perFrame, "upPosition", () -> s.upPosition);
        h.uniform4f(perFrame, "entityColor", s::entityColor);
        h.uniform1f(perFrame, "darknessLightFactor", () -> s.darknessLightFactor);
        h.uniform1i(perFrame, "currentRenderedItemId", () -> s.currentRenderedItemId);
        h.uniform1i(perFrame, "fogShape", () -> s.fogShape);
        h.uniform2i(perFrame, "atlasSize", () -> new Vector2i(s.atlasWidth, s.atlasHeight));
        h.uniform1f(perFrame, "currentPlayerHunger", () -> s.currentPlayerHunger);
        h.uniform1f(perFrame, "maxPlayerHunger", () -> s.maxPlayerHunger);
        h.uniform1f(perFrame, "currentPlayerAir", () -> s.currentPlayerAir);
        h.uniform1f(perFrame, "maxPlayerAir", () -> s.maxPlayerAir);
        // The camera position's split forms and the lightning position the
        // block writers below already carried (bundle L-H): a custom uniform
        // reading cameraPositionInt or lightningBoltPosition by name failed
        // to resolve even though the block supplied both.
        h.uniform3i(perFrame, "cameraPositionInt", () -> new Vector3i(
                (int) Math.floor(s.cameraPosition.x),
                (int) Math.floor(s.cameraPosition.y),
                (int) Math.floor(s.cameraPosition.z)));
        h.uniform3i(perFrame, "previousCameraPositionInt", () -> new Vector3i(
                (int) Math.floor(s.previousCameraPosition.x),
                (int) Math.floor(s.previousCameraPosition.y),
                (int) Math.floor(s.previousCameraPosition.z)));
        h.uniform3f(perFrame, "cameraPositionFract", () -> fractOf(s.cameraPosition));
        h.uniform3f(perFrame, "previousCameraPositionFract",
                () -> fractOf(s.previousCameraPosition));
        h.uniform4f(perFrame, "lightningBoltPosition", () -> s.lightningBoltPosition);
        // The biome comparison constants the packs' custom uniforms are
        // written against (Iris ShaderDoc, Biome Uniforms): CAT_* are the
        // BiomeCategories ordinals the biome_category input carries, PPT_*
        // the biome_precipitation encoding, and BIOME_* the host registry's
        // own ids for the biome input. Constants, so they register ONCE.
        UniformUpdateFrequency once = UniformUpdateFrequency.ONCE;
        for (BiomeCategories category : BiomeCategories.values()) {
            int ordinal = category.ordinal();
            h.uniform1i(once, "CAT_" + category.name(), () -> ordinal);
        }
        h.uniform1i(once, "PPT_NONE", () -> 0);
        h.uniform1i(once, "PPT_RAIN", () -> 1);
        h.uniform1i(once, "PPT_SNOW", () -> 2);
        s.biomeIdsByDefine.forEach((define, id) -> h.uniform1i(once, define, () -> id));
    }

    private static void registerBuiltins(Builder b) {
        // Matrices (64 B each, 16-byte aligned)
        b.addMat4("gbufferModelView", (c, s) -> s.gbufferModelView());
        b.addMat4("gbufferModelViewInverse", (c, s) -> s.gbufferModelViewInverse());
        b.addMat4("gbufferPreviousModelView", (c, s) -> s.gbufferPreviousModelView());
        b.addMat4("gbufferProjection", (c, s) -> s.gbufferProjection());
        b.addMat4("gbufferProjectionInverse", (c, s) -> s.gbufferProjectionInverse());
        b.addMat4("gbufferPreviousProjection", (c, s) -> s.gbufferPreviousProjection());
        b.addMat4("shadowModelView", (c, s) -> s.shadowModelView());
        b.addMat4("shadowModelViewInverse", (c, s) -> s.shadowModelViewInverse());
        b.addMat4("shadowProjection", (c, s) -> s.shadowProjection());
        b.addMat4("shadowProjectionInverse", (c, s) -> s.shadowProjectionInverse());

        // Vec4 / Vec3 (16-byte aligned)
        b.addVec4("entityColor", (c, s) -> s.entityColor());
        b.addVec3("cameraPosition", (c, s) -> new org.joml.Vector3f(
                (float) s.cameraPosition.x, (float) s.cameraPosition.y, (float) s.cameraPosition.z));
        b.addVec3("previousCameraPosition", (c, s) -> new org.joml.Vector3f(
                (float) s.previousCameraPosition.x, (float) s.previousCameraPosition.y, (float) s.previousCameraPosition.z));
        b.addVec3("sunPosition", (c, s) -> s.sunPosition);
        b.addVec3("moonPosition", (c, s) -> s.moonPosition);
        b.addVec3("shadowLightPosition", (c, s) -> s.shadowLightPosition);
        b.addVec3("upPosition", (c, s) -> s.upPosition);
        b.addVec3("skyColor", (c, s) -> s.skyColor());
        b.addVec3("fogColor", (c, s) -> s.fogColor());

        // The weather feed's per-frame parameters (weather contract ruling, 2026-11-27):
        // registered under their shader-side names so the layout always resolves them.
        b.addVec4("iris_WeatherParams0", (c, s) -> s.weatherParams0);
        b.addVec4("iris_WeatherParams1", (c, s) -> s.weatherParams1);
        b.addVec4("iris_WeatherParams2", (c, s) -> s.weatherParams2);
        b.addVec4("iris_WeatherParams3", (c, s) -> s.weatherParams3);

        // Vec2 / IVec2 (8-byte aligned)
        b.addIVec2("eyeBrightness", (c, s) -> s.eyeBrightnessBlock, (c, s) -> s.eyeBrightnessSky);
        // eyeBrightnessSmooth is an ivec2 of 0..240 light levels in the packs'
        // declarations (BSL declares it ivec2 in every program and reads
        // eyeBrightnessSmooth.y / 240.0), NOT a float pair: registering it as
        // VEC2 wrote float bit patterns where the shader reads integers. The
        // layout match compares sizes only (both are 8 bytes), so the defect
        // was silent. The feeder stores the integral light levels in the
        // state's float fields, so the int supply is exact.
        b.addIVec2("eyeBrightnessSmooth", (c, s) -> (int) s.eyeBrightnessSmoothBlock,
                (c, s) -> (int) s.eyeBrightnessSmoothSky);

        // Scalars (4-byte aligned)
        b.addFloat("viewWidth", (c, s) -> (float) s.viewWidth);
        b.addFloat("viewHeight", (c, s) -> (float) s.viewHeight);
        b.addFloat("aspectRatio", (c, s) -> s.aspectRatio());
        b.addFloat("near", (c, s) -> s.nearPlane);
        b.addFloat("far", (c, s) -> s.farPlane);
        b.addFloat("sunAngle", (c, s) -> s.sunAngle);
        b.addFloat("shadowAngle", (c, s) -> s.shadowAngle);
        b.addFloat("frameTime", (c, s) -> s.frameTime);
        b.addFloat("frameTimeCounter", (c, s) -> s.frameTimeCounter);
        b.addFloat("rainStrength", (c, s) -> s.rainStrength);
        b.addFloat("wetness", (c, s) -> s.wetness);
        b.addFloat("thunderStrength", (c, s) -> s.thunderStrength);
        b.addFloat("nightVision", (c, s) -> s.nightVision);
        b.addFloat("blindness", (c, s) -> s.blindness);
        b.addFloat("darknessFactor", (c, s) -> s.darknessFactor);
        b.addFloat("screenBrightness", (c, s) -> s.screenBrightness);
        b.addFloat("centerDepthSmooth", (c, s) -> s.centerDepthSmooth);
        b.addFloat("eyeAltitude", (c, s) -> (float) s.cameraPosition.y);
        b.addFloat("fogDensity", (c, s) -> s.fogDensity);
        b.addFloat("fogStart", (c, s) -> s.fogStart);
        b.addFloat("fogEnd", (c, s) -> s.fogEnd);
        b.addFloat("temperature", (c, s) -> s.biomeTemperature);
        b.addFloat("rainfall", (c, s) -> s.biomeRainfall);
        b.addFloat("playerMood", (c, s) -> s.playerMood);
        b.addFloat("currentPlayerHealth", (c, s) -> s.currentPlayerHealth);
        b.addFloat("maxPlayerHealth", (c, s) -> s.maxPlayerHealth);

        b.addInt("worldTime", (c, s) -> (int) (s.worldTime % 24000L));
        b.addInt("worldDay", (c, s) -> s.worldDay);
        b.addInt("moonPhase", (c, s) -> s.moonPhase);
        // One source for both readers (diagnosis T1-2): the feeder advances
        // SystemTimeUniforms.COUNTER once per fed frame and stores it on the
        // state, and the block writer and the stareval input above both read
        // that field. The block used to derive its own count from the engine
        // frame id, so the two readers could disagree within one frame.
        b.addInt("frameCounter", (c, s) -> s.frameCounter);
        b.addInt("isEyeInWater", (c, s) -> s.isEyeInWater);
        b.addInt("heldItemId", (c, s) -> s.heldItemId);
        b.addInt("heldBlockLightValue", (c, s) -> s.heldBlockLightValue);
        b.addInt("heldItemId2", (c, s) -> s.heldItemId2);
        b.addInt("heldBlockLightValue2", (c, s) -> s.heldBlockLightValue2);
        b.addInt("entityId", (c, s) -> s.entityId);
        b.addInt("blockEntityId", (c, s) -> s.blockEntityId);
        b.addInt("currentRenderedItemId", (c, s) -> s.currentRenderedItemId);
        b.addInt("biome", (c, s) -> s.biomeId);
        b.addInt("biome_category", (c, s) -> s.biomeCategory);
        b.addInt("biome_precipitation", (c, s) -> s.biomePrecipitation);
        b.addInt("fogShape", (c, s) -> s.fogShape);
        b.addInt("hideGUI", (c, s) -> s.hideGUI ? 1 : 0);
        b.addInt("firstPersonCamera", (c, s) -> s.firstPersonCamera ? 1 : 0);

        // The transformer-injected fixed-function names (CoreTransformHelper
        // .injectMatrixUniforms declares them into every patched stage, and the
        // translator's declaration supply can add the bare spellings). They are
        // members of pack programs' blocks, so the plan must carry writers for
        // them - until it did, they read unrelated fields' bytes at
        // declaration-order offsets (G3-FIDELITY-SEAT-HUNT-2026-11-30). The
        // values are stage-relative (diagnosis T0-4b): the names lower from the
        // host's current GL matrices, so a shadow program's pair is the shadow
        // camera's, a gbuffer program's pair is the world camera's, and a
        // fullscreen program's pair is the identity / ortho(0,1,0,1) the host
        // draws its quad under (which is also why the composite patch's
        // iris_ftransform is the identity: the executor's quad is already in
        // NDC). Terrain programs read the pair through the transformer's
        // ftransform expansion (gl_ModelViewProjectionMatrix becomes
        // iris_ProjectionMatrix * iris_ModelViewMatrix) and the
        // vec4(worldpos, 0.0) idiom. The texture matrices are identity in every
        // slice: pack execution tracks no host texture-matrix state, and
        // identity is the state the vanilla passes a pack replaces run under.
        // The one exception is the lightmap texture matrix, which is not host
        // state but Minecraft's fixed light coordinate transform (see
        // LIGHTMAP_TEXTURE_MATRIX).
        b.addMat4Sliced("iris_ModelViewMatrix", (c, s, slice) -> stageModelView(s, slice));
        b.addMat4Sliced("iris_ModelViewMatrixInverse",
                (c, s, slice) -> stageModelViewInverse(s, slice));
        b.addMat4Sliced("iris_ProjectionMatrix", (c, s, slice) -> stageProjection(s, slice));
        b.addMat4Sliced("iris_ProjectionMatrixInverse",
                (c, s, slice) -> stageProjectionInverse(s, slice));
        b.addMat3Sliced("iris_NormalMatrix", (c, s, slice) -> normalMatrixOf(s, slice));
        b.addMat4("iris_LightmapTextureMatrix", (c, s) -> LIGHTMAP_TEXTURE_MATRIX);
        b.addMat4("iris_TextureMatrix", (c, s) -> IDENTITY_MATRIX);
        b.addMat4("textureMatrix", (c, s) -> IDENTITY_MATRIX);
        b.addMat3Sliced("normalMatrix", (c, s, slice) -> normalMatrixOf(s, slice));
        b.addVec3Sliced("cameraUp", (c, s, slice) -> cameraUpOf(s, slice));

        // Members the yardstick packs declare that the standard set above did
        // not carry until the full census (SOL2-PACK-UBO-2026-11-30): each has
        // a real writer - a frame-state field, or a value derived from one the
        // state already carries - so they are registered here instead of
        // falling to the harvest's zero writer. Appended last so every
        // pre-existing field keeps its offset.
        b.addFloat("darknessLightFactor", (c, s) -> s.darknessLightFactor);
        b.addVec3("cameraPositionFract", (c, s) -> fractOf(s.cameraPosition));
        b.addVec3("previousCameraPositionFract", (c, s) -> fractOf(s.previousCameraPosition));
        b.addIVec3("cameraPositionInt",
                (c, s) -> (int) Math.floor(s.cameraPosition.x),
                (c, s) -> (int) Math.floor(s.cameraPosition.y),
                (c, s) -> (int) Math.floor(s.cameraPosition.z));
        b.addIVec3("previousCameraPositionInt",
                (c, s) -> (int) Math.floor(s.previousCameraPosition.x),
                (c, s) -> (int) Math.floor(s.previousCameraPosition.y),
                (c, s) -> (int) Math.floor(s.previousCameraPosition.z));
        // Declared as a GLSL bool by the packs; bool members lower onto INT
        // plan fields (the harvest's type mapping sends bool -> INT, 4 bytes).
        b.addInt("is_invisible", (c, s) -> s.isInvisible ? 1 : 0);
        // The block atlas's extent, fed per frame from the atlas's own
        // recorded allocation (see ShaderFrameState.atlasWidth).
        b.addIVec2("atlasSize", (c, s) -> s.atlasWidth, (c, s) -> s.atlasHeight);

        // The transformer-injected fog set (diagnosis T1-2): CommonTransformer
        // declares iris_FogDensity / iris_FogStart / iris_FogEnd / iris_FogColor
        // into every patched stage and builds the iris_Fog struct from them.
        // They are not aliases of the bare fog* fields - a program carries both
        // spellings as separate members - so they take their own writers over
        // the same state fields, and the vec4's alpha is the host fog colour's
        // own alpha. Until these were registered the members fell to the
        // harvest's zero writer: density / start / end all read 0 (and the
        // struct's scale divided by end - start = 0), and the fog colour read
        // transparent black.
        b.addFloat("iris_FogDensity", (c, s) -> s.fogDensity);
        b.addFloat("iris_FogStart", (c, s) -> s.fogStart);
        b.addFloat("iris_FogEnd", (c, s) -> s.fogEnd);
        b.addVec4("iris_FogColor", (c, s) -> new org.joml.Vector4f(
                s.fogColor.x, s.fogColor.y, s.fogColor.z, s.fogColorAlpha));
        // The fixed-function colour modulator (AttributeTransformer rewrites
        // gl_Color reads of colour-less Lane 2 programs onto it): the frame
        // state's colour - white unless a host seat sets it - with the Lane 2
        // windows patching the captured per-draw colour over it.
        b.addVec4("iris_ColorModulator", (c, s) -> s.colorModulator());
        // The render stage fallback (see ShaderFrameState.renderStage):
        // terrain programs bake their stage as a constant and never read this
        // field; the Lane 2 windows patch the captured input's stage over it
        // per draw. Registered so a program that declares it in a stage with
        // no per-draw patch reads the frame value instead of zeros.
        b.addInt("renderStage", (c, s) -> s.renderStage);
        // The player-state booleans the stareval inputs already carried: the
        // block side registered only is_invisible, so a program declaring any
        // of these in its block read zeros while a custom uniform over the
        // same fact read the live value. Declared as GLSL bools by the packs;
        // bool members lower onto INT plan fields.
        b.addInt("is_sneaking", (c, s) -> s.isSneaking ? 1 : 0);
        b.addInt("is_sprinting", (c, s) -> s.isSprinting ? 1 : 0);
        b.addInt("is_on_ground", (c, s) -> s.isOnGround ? 1 : 0);
        b.addInt("is_spectator", (c, s) -> s.isSpectator ? 1 : 0);
        b.addInt("is_hurt", (c, s) -> s.isHurt ? 1 : 0);
        b.addInt("is_burning", (c, s) -> s.isBurning ? 1 : 0);
        // The hunger and air gauges beside the health pair registered above:
        // the state carried them (and the feeder now fills them) but no block
        // writer did, so a declaring program read the harvest's zeros.
        b.addFloat("currentPlayerHunger", (c, s) -> s.currentPlayerHunger);
        b.addFloat("maxPlayerHunger", (c, s) -> s.maxPlayerHunger);
        b.addFloat("currentPlayerAir", (c, s) -> s.currentPlayerAir);
        b.addFloat("maxPlayerAir", (c, s) -> s.maxPlayerAir);
        // The cloud plane's Y (PACK-LOOK-STATIC-FOLLOWUP-2026-11-30): the
        // compiler defines IS_IRIS for every program, and under IS_IRIS the
        // yardstick packs take their volumetric cloud slab's base from this
        // uniform - BSL declares it with no initializer, so while no writer
        // was registered the harvest's zero writer defined it and the slab
        // sat at y in [0, 60], under a camera at 100: the pack clouds showed
        // only as a ring at the horizon. Iris supplies the dimension's own
        // cloud-plane Y per frame; the frame state's source is the world
        // provider's cloud height, fed by the host feeder. A pack that
        // declares the name with an initializer (Complementary's = 192.0)
        // now reads the fed value instead of the constant: the registered
        // writer wins over the harvest's extra, as a host write wins over
        // a declaration's initializer in GL.
        b.addFloat("cloudHeight", (c, s) -> s.cloudHeight);
        // The host's GL fog mode as an int member (hunt H1-09): the packs
        // declare fogMode beside the fog span above, and until it was
        // registered the member fell to the harvest's zero writer - a mode no
        // GL state ever holds. Appended with the census group above so every
        // pre-existing member keeps its offset.
        b.addInt("fogMode", (c, s) -> s.fogMode);
        // The lightning bolt's player-space position (bundle L-H): declared
        // by the packs as a vec4 with w as the "a bolt is rendering" flag.
        // Until it was registered the member fell to the harvest's zero
        // writer - which happens to equal the no-bolt value, so the defect
        // was invisible until a pack actually struck lightning. Appended
        // last so every pre-existing field keeps its offset.
        b.addVec4("lightningBoltPosition", (c, s) -> s.lightningBoltPosition);
        // The two yardstick members the R-218 ruling promoted from the
        // harvest's zero writer to host supply: both have a true 1.12.2
        // source the feeder fills every frame - the game settings' main
        // hand and the player entity's own look vector (never the camera
        // forward, which coincides only in first person). Declared as a
        // GLSL bool by BSL, so isRightHanded lowers onto an INT field like
        // the other player-state booleans. Appended last so every
        // pre-existing field keeps its offset.
        b.addInt("isRightHanded", (c, s) -> s.isRightHanded ? 1 : 0);
        b.addVec3("playerLookVector", (c, s) -> s.playerLookVector);
    }

    /** The GLSL fract() of a double-precision position: x - floor(x), in [0, 1) per component. */
    private static Vector3f fractOf(Vector3d v) {
        return new Vector3f(
                (float) (v.x - Math.floor(v.x)),
                (float) (v.y - Math.floor(v.y)),
                (float) (v.z - Math.floor(v.z)));
    }

    private static final Matrix4f IDENTITY_MATRIX = new Matrix4f();

    /**
     * The lightmap texture matrix: Minecraft's standard light coordinate
     * transform, mapping a raw light value {@code v} (0..240, the space every
     * vertex path in this engine emits) to the lightmap texel centre
     * {@code (v + 8) / 256} - scale 1/256 on both axes, bias 1/32. This matrix
     * is not host texture-matrix state (the texture matrices proper stay
     * identity, as the registration comment says): it is the fixed transform
     * the pack shaders apply to {@code gl_MultiTexCoord1}, and leaving it
     * identity put every pack draw's light lookup at the raw value read as a
     * UV - off the texture entirely (diagnosis T1-1 (1d)).
     */
    private static final Matrix4f LIGHTMAP_TEXTURE_MATRIX = new Matrix4f()
            .scaling(1.0f / 256.0f, 1.0f / 256.0f, 1.0f)
            .setTranslation(1.0f / 32.0f, 1.0f / 32.0f, 0.0f);

    /**
     * The fullscreen slice's projection: the host draws its quad with the
     * {@code [0,1]} square under {@code ortho(0, 1, 0, 1)} (diagnosis T0-4b's
     * fullscreen supply form), depth centred so the quad's z = 0 stays at NDC 0.
     */
    private static final Matrix4f FULLSCREEN_PROJECTION =
            new Matrix4f().ortho(0.0f, 1.0f, 0.0f, 1.0f, -1.0f, 1.0f);
    private static final Matrix4f FULLSCREEN_PROJECTION_INVERSE =
            new Matrix4f(FULLSCREEN_PROJECTION).invert();

    /** The model view of the stage a slice is written for. */
    private static Matrix4fc stageModelView(ShaderFrameState s, PackStageSlice slice) {
        return switch (slice) {
            case GBUFFER -> s.gbufferModelView();
            case SHADOW -> s.shadowModelView();
            case FULLSCREEN -> IDENTITY_MATRIX;
        };
    }

    /** The inverse model view of the stage a slice is written for. */
    private static Matrix4fc stageModelViewInverse(ShaderFrameState s, PackStageSlice slice) {
        return switch (slice) {
            case GBUFFER -> s.gbufferModelViewInverse();
            case SHADOW -> s.shadowModelViewInverse();
            case FULLSCREEN -> IDENTITY_MATRIX;
        };
    }

    /** The projection of the stage a slice is written for. */
    private static Matrix4fc stageProjection(ShaderFrameState s, PackStageSlice slice) {
        return switch (slice) {
            case GBUFFER -> s.gbufferProjection();
            case SHADOW -> s.shadowProjection();
            case FULLSCREEN -> FULLSCREEN_PROJECTION;
        };
    }

    /** The inverse projection of the stage a slice is written for. */
    private static Matrix4fc stageProjectionInverse(ShaderFrameState s, PackStageSlice slice) {
        return switch (slice) {
            case GBUFFER -> s.gbufferProjectionInverse();
            case SHADOW -> s.shadowProjectionInverse();
            case FULLSCREEN -> FULLSCREEN_PROJECTION_INVERSE;
        };
    }

    /** The GL normal matrix of a stage's model view: the inverse-transpose of its upper 3x3. */
    private static Matrix3f normalMatrixOf(ShaderFrameState s, PackStageSlice slice) {
        return new Matrix3f(stageModelViewInverse(s, slice)).transpose();
    }

    /** A stage camera's world-space up axis: view-space up carried back through its inverse view. */
    private static Vector3f cameraUpOf(ShaderFrameState s, PackStageSlice slice) {
        return new Matrix3f(stageModelViewInverse(s, slice)).getColumn(1, new Vector3f());
    }

    public static int std140Alignment(UniformType type) {
        return switch (type) {
            case FLOAT, INT, UINT -> 4;
            case VEC2, IVEC2 -> 8;
            case DOUBLE -> 8;
            case DVEC2 -> 16;
            case VEC3, VEC4, IVEC3, IVEC4, MAT2, MAT3, MAT4 -> 16;
            case MAT2X3, MAT2X4, MAT3X2, MAT3X4, MAT4X2, MAT4X3, DMAT2, DMAT3X2, DMAT4X2 -> 16;
            case DVEC3, DVEC4, DMAT3, DMAT4, DMAT2X3, DMAT2X4, DMAT3X4, DMAT4X3 -> 32;
        };
    }

    public static int std140Size(UniformType type) {
        return switch (type) {
            case FLOAT, INT, UINT -> 4;
            case VEC2, IVEC2 -> 8;
            case DOUBLE -> 8;
            case VEC3, IVEC3 -> 12;
            case VEC4, IVEC4, DVEC2 -> 16;
            case DVEC3 -> 24;
            case MAT2, MAT2X3, MAT2X4, DMAT2 -> 32;
            case DVEC4 -> 32;
            case MAT3, MAT3X2, MAT3X4, DMAT3X2 -> 48;
            case MAT4, MAT4X2, MAT4X3, DMAT2X3, DMAT2X4, DMAT4X2 -> 64;
            case DMAT3, DMAT3X4 -> 96;
            case DMAT4, DMAT4X3 -> 128;
        };
    }

    private static int alignUp(int value, int alignment) {
        int mask = alignment - 1;
        return (value + mask) & ~mask;
    }

    /** The row count of a matrix field type, or 0 for a non-matrix type. */
    static int matrixRowsOf(UniformType type) {
        return switch (type) {
            case MAT2, DMAT2, MAT3X2, DMAT3X2, MAT4X2, DMAT4X2 -> 2;
            case MAT3, DMAT3, MAT2X3, DMAT2X3, MAT4X3, DMAT4X3 -> 3;
            case MAT4, DMAT4, MAT2X4, DMAT2X4, MAT3X4, DMAT3X4 -> 4;
            case FLOAT, INT, UINT, VEC2, VEC3, VEC4, IVEC2, IVEC3, IVEC4,
                    DOUBLE, DVEC2, DVEC3, DVEC4 -> 0;
        };
    }

    /** The column count of a matrix field type, or 0 for a non-matrix type. */
    static int matrixColumnsOf(UniformType type) {
        return switch (type) {
            case MAT2, DMAT2, MAT2X3, DMAT2X3, MAT2X4, DMAT2X4 -> 2;
            case MAT3, DMAT3, MAT3X2, DMAT3X2, MAT3X4, DMAT3X4 -> 3;
            case MAT4, DMAT4, MAT4X2, DMAT4X2, MAT4X3, DMAT4X3 -> 4;
            case FLOAT, INT, UINT, VEC2, VEC3, VEC4, IVEC2, IVEC3, IVEC4,
                    DOUBLE, DVEC2, DVEC3, DVEC4 -> 0;
        };
    }

    @FunctionalInterface
    private interface FrameFloatFn { float apply(FrameContext c, ShaderFrameState s); }
    @FunctionalInterface
    private interface FrameIntFn { int apply(FrameContext c, ShaderFrameState s); }
    @FunctionalInterface
    private interface FrameVec3Fn { Vector3fc apply(FrameContext c, ShaderFrameState s); }
    @FunctionalInterface
    private interface FrameVec4Fn { Vector4fc apply(FrameContext c, ShaderFrameState s); }
    @FunctionalInterface
    private interface FrameMat4Fn { Matrix4fc apply(FrameContext c, ShaderFrameState s); }
    @FunctionalInterface
    private interface FrameMat3Fn { Matrix3fc apply(FrameContext c, ShaderFrameState s); }
    @FunctionalInterface
    private interface FrameVec3SliceFn {
        Vector3fc apply(FrameContext c, ShaderFrameState s, PackStageSlice slice);
    }
    @FunctionalInterface
    private interface FrameMat4SliceFn {
        Matrix4fc apply(FrameContext c, ShaderFrameState s, PackStageSlice slice);
    }
    @FunctionalInterface
    private interface FrameMat3SliceFn {
        Matrix3fc apply(FrameContext c, ShaderFrameState s, PackStageSlice slice);
    }

    public static final class Builder {
        private final Map<String, BoundField> fields = new LinkedHashMap<>();
        private int cursor = 0;
        private List<String> unsuppliedUniforms = List.of();

        /** Whether a writer is already registered under {@code name}. */
        private boolean hasField(String name) {
            return fields.containsKey(name);
        }

        /** The unsupplied extra names {@link #buildStandard} collected (R-218). */
        private void unsuppliedUniforms(List<String> names) {
            this.unsuppliedUniforms = List.copyOf(names);
        }

        private void register(String name, UniformType type, FieldWriter writer) {
            registerSized(name, type, std140Alignment(type), std140Size(type), writer);
        }

        private void registerSized(String name, UniformType type, int alignmentBytes, int sizeBytes,
                                   FieldWriter writer) {
            registerSized(name, type, alignmentBytes, sizeBytes, 0, writer);
        }

        private void registerSized(String name, UniformType type, int alignmentBytes, int sizeBytes,
                                   int arrayLength, FieldWriter writer) {
            if (fields.containsKey(name)) {
                return;
            }
            int offset = alignUp(cursor, alignmentBytes);
            UniformField uf = new UniformField(name, type, offset, sizeBytes, arrayLength);
            fields.put(name, new BoundField(uf, writer));
            cursor = offset + sizeBytes;
        }

        public Builder addFloat(String name, FrameFloatFn fn) {
            register(name, UniformType.FLOAT, (seg, off, c, s, slice) ->
                    seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off, fn.apply(c, s)));
            return this;
        }

        public Builder addInt(String name, FrameIntFn fn) {
            register(name, UniformType.INT, (seg, off, c, s, slice) ->
                    seg.set(ValueLayout.JAVA_INT_UNALIGNED, off, fn.apply(c, s)));
            return this;
        }

        public Builder addVec2(String name, FrameFloatFn xFn, FrameFloatFn yFn) {
            register(name, UniformType.VEC2, (seg, off, c, s, slice) -> {
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off, xFn.apply(c, s));
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 4, yFn.apply(c, s));
            });
            return this;
        }

        public Builder addIVec2(String name, FrameIntFn xFn, FrameIntFn yFn) {
            register(name, UniformType.IVEC2, (seg, off, c, s, slice) -> {
                seg.set(ValueLayout.JAVA_INT_UNALIGNED, off, xFn.apply(c, s));
                seg.set(ValueLayout.JAVA_INT_UNALIGNED, off + 4, yFn.apply(c, s));
            });
            return this;
        }

        public Builder addIVec3(String name, FrameIntFn xFn, FrameIntFn yFn, FrameIntFn zFn) {
            register(name, UniformType.IVEC3, (seg, off, c, s, slice) -> {
                seg.set(ValueLayout.JAVA_INT_UNALIGNED, off, xFn.apply(c, s));
                seg.set(ValueLayout.JAVA_INT_UNALIGNED, off + 4, yFn.apply(c, s));
                seg.set(ValueLayout.JAVA_INT_UNALIGNED, off + 8, zFn.apply(c, s));
            });
            return this;
        }

        public Builder addVec3(String name, FrameVec3Fn fn) {
            register(name, UniformType.VEC3, (seg, off, c, s, slice) -> {
                Vector3fc v = fn.apply(c, s);
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off, v.x());
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 4, v.y());
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 8, v.z());
            });
            return this;
        }

        public Builder addVec4(String name, FrameVec4Fn fn) {
            register(name, UniformType.VEC4, (seg, off, c, s, slice) -> {
                Vector4fc v = fn.apply(c, s);
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off, v.x());
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 4, v.y());
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 8, v.z());
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 12, v.w());
            });
            return this;
        }

        public Builder addMat4(String name, FrameMat4Fn fn) {
            register(name, UniformType.MAT4, (seg, off, c, s, slice) -> {
                float[] tmp = new float[16];
                fn.apply(c, s).get(tmp);
                for (int i = 0; i < 16; i++) {
                    seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + i * 4, tmp[i]);
                }
            });
            return this;
        }

        /** A mat4 whose value depends on the stage slice being written (see {@link PackStageSlice}). */
        public Builder addMat4Sliced(String name, FrameMat4SliceFn fn) {
            register(name, UniformType.MAT4, (seg, off, c, s, slice) -> {
                float[] tmp = new float[16];
                fn.apply(c, s, slice).get(tmp);
                for (int i = 0; i < 16; i++) {
                    seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + i * 4, tmp[i]);
                }
            });
            return this;
        }

        /** A mat3 whose value depends on the stage slice being written (see {@link PackStageSlice}). */
        public Builder addMat3Sliced(String name, FrameMat3SliceFn fn) {
            register(name, UniformType.MAT3, (seg, off, c, s, slice) -> {
                Matrix3fc m = fn.apply(c, s, slice);
                // std140 mat3: three vec3 columns, each in a 16-byte column stride.
                float[][] columns = {
                        {m.m00(), m.m01(), m.m02()},
                        {m.m10(), m.m11(), m.m12()},
                        {m.m20(), m.m21(), m.m22()}};
                for (int col = 0; col < 3; col++) {
                    for (int row = 0; row < 3; row++) {
                        seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED,
                                off + col * 16L + row * 4L, columns[col][row]);
                    }
                }
            });
            return this;
        }

        /** A vec3 whose value depends on the stage slice being written (see {@link PackStageSlice}). */
        public Builder addVec3Sliced(String name, FrameVec3SliceFn fn) {
            register(name, UniformType.VEC3, (seg, off, c, s, slice) -> {
                Vector3fc v = fn.apply(c, s, slice);
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off, v.x());
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 4, v.y());
                seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 8, v.z());
            });
            return this;
        }

        public Builder addMat3(String name, FrameMat3Fn fn) {
            register(name, UniformType.MAT3, (seg, off, c, s, slice) -> {
                Matrix3fc m = fn.apply(c, s);
                // std140 mat3: three vec3 columns, each in a 16-byte column stride.
                float[][] columns = {
                        {m.m00(), m.m01(), m.m02()},
                        {m.m10(), m.m11(), m.m12()},
                        {m.m20(), m.m21(), m.m22()}};
                for (int col = 0; col < 3; col++) {
                    for (int row = 0; row < 3; row++) {
                        seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED,
                                off + col * 16L + row * 4L, columns[col][row]);
                    }
                }
            });
            return this;
        }

        /**
         * Registers a field whose value is defined as all-zero bytes (see
         * {@link ExtraUniform}), with explicit std140 geometry the type alone
         * cannot express (array members). A name already registered keeps its
         * registered writer.
         */
        public Builder addZeroSized(String name, UniformType type, int alignmentBytes, int sizeBytes,
                                    int arrayLength) {
            registerSized(name, type, alignmentBytes, sizeBytes, arrayLength, (seg, off, c, s, slice) -> {
                for (int i = 0; i < sizeBytes; i++) {
                    seg.set(ValueLayout.JAVA_BYTE, off + i, (byte) 0);
                }
            });
            return this;
        }

        /**
         * Registers a field whose defined value is a pack-declared constant
         * initializer (see {@link ExtraUniform#defaultValue()}): every byte of the
         * field is defined - the components at their std140 seats, the padding
         * (matrix column tails, array stride tails) zero. The evaluated values
         * arrive as floats whatever the member's family: float-family members
         * take them as-is, integer-family members take the {@code (int)} of each
         * (a bool's initializer arrives as 1.0 / 0.0, an int literal is exact in
         * float at any magnitude a declaration spells), and double-family
         * members take the float widened to a double - the widening itself is
         * exact; the lowering's float evaluation of the literal is the value
         * the pack declared, as it is for every other family. A name already
         * registered keeps its registered writer.
         */
        public Builder addConstantSized(String name, UniformType type, int alignmentBytes,
                                        int sizeBytes, int arrayLength, float[] values) {
            Objects.requireNonNull(values, "values");
            registerSized(name, type, alignmentBytes, sizeBytes, arrayLength, (seg, off, c, s, slice) -> {
                for (int i = 0; i < sizeBytes; i++) {
                    seg.set(ValueLayout.JAVA_BYTE, off + i, (byte) 0);
                }
                int components = ExtraUniform.componentsOf(type);
                int elements = Math.max(arrayLength, 1);
                int elementStride = arrayLength > 0 ? sizeBytes / arrayLength : sizeBytes;
                boolean integerFamily = switch (type) {
                    case INT, UINT, IVEC2, IVEC3, IVEC4 -> true;
                    case FLOAT, VEC2, VEC3, VEC4, MAT2, MAT3, MAT4,
                            DOUBLE, DVEC2, DVEC3, DVEC4,
                            MAT2X3, MAT2X4, MAT3X2, MAT3X4, MAT4X2, MAT4X3,
                            DMAT2, DMAT3, DMAT4,
                            DMAT2X3, DMAT2X4, DMAT3X2, DMAT3X4, DMAT4X2, DMAT4X3 -> false;
                };
                boolean doubleFamily = switch (type) {
                    case DOUBLE, DVEC2, DVEC3, DVEC4,
                            DMAT2, DMAT3, DMAT4,
                            DMAT2X3, DMAT2X4, DMAT3X2, DMAT3X4, DMAT4X2, DMAT4X3 -> true;
                    case FLOAT, INT, UINT, VEC2, VEC3, VEC4, IVEC2, IVEC3, IVEC4,
                            MAT2, MAT3, MAT4,
                            MAT2X3, MAT2X4, MAT3X2, MAT3X4, MAT4X2, MAT4X3 -> false;
                };
                int componentBytes = doubleFamily ? 8 : 4;
                int matrixRows = matrixRowsOf(type);
                int matrixColumns = matrixColumnsOf(type);
                // A matrix's column stride is its element size over its
                // columns: 16 for every single-precision matrix, 32 for a
                // double matrix of three- or four-row columns, 16 for a
                // double matrix of two-row columns - the field's own std140
                // geometry, never a hardcoded constant.
                int columnStride = matrixRows > 0 ? elementStride / matrixColumns : 0;
                for (int element = 0; element < elements; element++) {
                    int base = off + element * elementStride;
                    for (int k = 0; k < components; k++) {
                        // A matrix's components fill column by column, each
                        // column at the std140 column stride; a vector's or
                        // scalar's are contiguous.
                        int at = matrixRows > 0
                                ? base + (k / matrixRows) * columnStride
                                        + (k % matrixRows) * componentBytes
                                : base + k * componentBytes;
                        float value = values[element * components + k];
                        if (integerFamily) {
                            seg.set(ValueLayout.JAVA_INT_UNALIGNED, at, (int) value);
                        } else if (doubleFamily) {
                            seg.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, at, (double) value);
                        } else {
                            seg.set(ValueLayout.JAVA_FLOAT_UNALIGNED, at, value);
                        }
                    }
                }
            });
            return this;
        }

        public Builder addCustom(CachedUniform uniform) {
            register(uniform.getName(), uniform.coreUniformType(), (seg, off, c, s, slice) ->
                    uniform.writeStd140(seg, off));
            return this;
        }

        public Std140UniformPacker build(CustomUniforms customUniforms) {
            int totalBytes = alignUp(cursor, 16);
            List<UniformField> uniformFields = new ArrayList<>(fields.size());
            List<BoundField> boundList = new ArrayList<>(fields.size());
            for (BoundField bf : fields.values()) {
                uniformFields.add(bf.field);
                boundList.add(bf);
            }
            return new Std140UniformPacker(new PackUniformLayout(uniformFields, totalBytes),
                    boundList, customUniforms, unsuppliedUniforms);
        }
    }
}
