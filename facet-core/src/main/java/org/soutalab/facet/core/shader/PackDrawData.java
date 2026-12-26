/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.core.shader;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The per-draw supply of a Lane 2 window draw, in its Vulkan-native form
 * (pack conversion audit P0-4): the nine values that genuinely differ per
 * draw - the draw's model view and its derived seats, its projection pair,
 * its colour modulator, its render stage, its rendered item id and its
 * entity overlay colour - travel in one std430 record array (the draw
 * SSBO), and a draw names its own
 * record through the {@code facetDrawIndex} push constant. The frame block
 * keeps only frame values; nothing per draw is copied out of it any more.
 *
 * <p>This class is the single source of the record's shape: the lowering
 * emits {@link #headerGlsl()} into every window program and partitions these
 * fields out of the frame block, the compiler's binding plan declares
 * {@link #BINDING} for the array, and the executor patches records at the
 * offsets below. The layout is computed here, not measured from a shader:
 * std430 rules give mat4 a 64-byte stride, mat3 three columns at a 16-byte
 * column stride (48 bytes), and the entity colour's vec4 alignment seats
 * it at 336, rounding the 352 used bytes to the record's array stride.
 *
 * <p>Binding 47 sits directly below the terrain fetch ABI's reserved range
 * (48-51, {@code FacetTerrainFetch}): the fetch seats are terrain-only, so a
 * window program's set 0 is free at 47, and the lowering reserves the seat
 * on the window route so a pack block claiming it refuses the translation
 * instead of colliding silently.
 */
public final class PackDrawData {

    /** The set-0 binding of the draw record array in a window program. */
    public static final int BINDING = 47;

    /** The byte offset of the draw index inside the push constant range. */
    public static final int PUSH_OFFSET_BYTES = 8;

    /** The byte size of one draw record (the array's stride). */
    public static final int STRIDE_BYTES = 352;

    /** One per-draw field: its plan (frame block) name, its record member, and its GLSL type. */
    public record Field(String planName, String member, String glslType,
                        int offsetBytes, int sizeBytes) {
        public Field {
            if (planName == null || planName.isBlank()) {
                throw new IllegalArgumentException(
                        "PackDrawData.Field planName must not be null or blank");
            }
            if (member == null || member.isBlank()) {
                throw new IllegalArgumentException(
                        "PackDrawData.Field member must not be null or blank");
            }
            if (glslType == null || glslType.isBlank()) {
                throw new IllegalArgumentException(
                        "PackDrawData.Field glslType must not be null or blank");
            }
            if (offsetBytes < 0) {
                throw new IllegalArgumentException(
                        "PackDrawData.Field offsetBytes must not be negative: " + offsetBytes);
            }
            if (sizeBytes <= 0) {
                throw new IllegalArgumentException(
                        "PackDrawData.Field sizeBytes must be positive: " + sizeBytes);
            }
            if (offsetBytes > STRIDE_BYTES - sizeBytes) {
                throw new IllegalArgumentException(
                        "PackDrawData.Field must lie inside the " + STRIDE_BYTES
                                + "-byte draw record: offset " + offsetBytes
                                + ", size " + sizeBytes);
            }
        }
    }

    /** The nine per-draw fields, in record declaration order. */
    public static final List<Field> FIELDS = List.of(
            new Field("iris_ModelViewMatrix", "mv", "mat4", 0, 64),
            new Field("iris_ModelViewMatrixInverse", "mvInverse", "mat4", 64, 64),
            new Field("iris_NormalMatrix", "normal", "mat3", 128, 48),
            new Field("iris_ProjectionMatrix", "proj", "mat4", 176, 64),
            new Field("iris_ProjectionMatrixInverse", "projInverse", "mat4", 240, 64),
            new Field("iris_ColorModulator", "colorModulator", "vec4", 304, 16),
            new Field("renderStage", "renderStage", "int", 320, 4),
            new Field("currentRenderedItemId", "renderedItemId", "int", 324, 4),
            // The entity overlay (the hurt flash's red, a team colour): Iris
            // supplies it as the per-draw entityColor uniform, so it rides
            // the record like every other per-draw value. The member is not
            // named entityColor: the header's define rewrites that name
            // wherever it appears, the struct body included.
            new Field("entityColor", "overlay", "vec4", 336, 16));

    private static final Map<String, Field> BY_PLAN_NAME = byPlanName();

    private static Map<String, Field> byPlanName() {
        Map<String, Field> byPlanName = new LinkedHashMap<>(FIELDS.size() * 2);
        for (Field field : FIELDS) {
            if (byPlanName.putIfAbsent(field.planName(), field) != null) {
                throw new IllegalStateException("Duplicate key " + field.planName());
            }
        }
        return Collections.unmodifiableMap(byPlanName);
    }

    private PackDrawData() {
    }

    /** Whether {@code planName} is one of the per-draw fields. */
    public static boolean isDrawField(String planName) {
        return planName != null && BY_PLAN_NAME.containsKey(planName);
    }

    /** The field named by a plan (frame block) field name, or null. */
    public static Field field(String planName) {
        return planName == null ? null : BY_PLAN_NAME.get(planName);
    }

    /** The record byte offset of a per-draw field, or -1 when the name is not one. */
    public static int offsetOf(String planName) {
        if (planName == null) {
            return -1;
        }
        return switch (planName) {
            case "iris_ModelViewMatrix" -> 0;
            case "iris_ModelViewMatrixInverse" -> 64;
            case "iris_NormalMatrix" -> 128;
            case "iris_ProjectionMatrix" -> 176;
            case "iris_ProjectionMatrixInverse" -> 240;
            case "iris_ColorModulator" -> 304;
            case "renderStage" -> 320;
            case "currentRenderedItemId" -> 324;
            case "entityColor" -> 336;
            default -> -1;
        };
    }

    /**
     * The GLSL header every window program carries in place of the per-draw
     * block members: the record struct, the push-constant draw index (at
     * offset {@link #PUSH_OFFSET_BYTES}, above the final pass's fragment flip
     * range, which window programs never take), the record array at
     * {@link #BINDING}, and one preprocessor define per field, redirecting
     * each field reference - wherever the lowering's own rewrites spelled it
     * - at the draw's own record. The member names are deliberately unlike
     * the field names, so the defines never expand inside the struct
     * declaration above them.
     */
    public static String headerGlsl() {
        return headerGlsl(BY_PLAN_NAME.keySet());
    }

    /**
     * As {@link #headerGlsl()}, with the field defines restricted to
     * {@code definedPlanNames}: the declaration part (struct, push index,
     * record array) is always whole, but a field the program being lowered
     * does not carry as a uniform member gets no define. A define is a
     * whole-source rewrite of its name, so defining a name the program
     * supplies itself - the entity patcher localizes
     * {@code currentRenderedItemId} into a plain global it assigns per
     * vertex - would expand inside that global's own declaration and inside
     * its assignment, neither of which names the record. The caller (the
     * window lowering) passes exactly the fields it partitioned out of this
     * program's block.
     */
    public static String headerGlsl(java.util.Set<String> definedPlanNames) {
        StringBuilder header = new StringBuilder();
        header.append("struct FacetDrawDataRecord {\n");
        for (Field field : FIELDS) {
            header.append("    ").append(field.glslType()).append(' ')
                    .append(field.member()).append(";\n");
        }
        header.append("};\n");
        header.append("layout(push_constant) uniform FacetDrawPush {\n")
                .append("    layout(offset = ").append(PUSH_OFFSET_BYTES)
                .append(") int facetDrawIndex;\n};\n");
        header.append("layout(set = 0, binding = ").append(BINDING)
                .append(", std430) readonly buffer FacetDrawDataBuffer {\n")
                .append("    FacetDrawDataRecord facetDrawData[];\n};\n");
        for (Field field : FIELDS) {
            if (!definedPlanNames.contains(field.planName())) {
                continue;
            }
            header.append("#define ").append(field.planName())
                    .append(" facetDrawData[facetDrawIndex].").append(field.member())
                    .append('\n');
        }
        return header.toString();
    }
}
