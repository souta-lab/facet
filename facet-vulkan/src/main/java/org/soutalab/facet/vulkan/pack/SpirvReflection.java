/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A minimal SPIR-V reflection reader for the pack executor: entry-point interface variables
 * (location, name, component type), descriptor bindings (set, binding, kind) and compute local
 * sizes. The pack compiler's contracts deliberately carry no reflection metadata, so the
 * executor recovers exactly the facts it needs from the module words themselves. Pure function
 * of the word array; no Vulkan calls.
 */
public final class SpirvReflection {

    // Opcodes used below.
    private static final int OP_NAME = 5;
    private static final int OP_MEMBER_NAME = 6;
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_EXECUTION_MODE = 16;
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_IMAGE = 25;
    private static final int OP_TYPE_SAMPLER = 26;
    private static final int OP_TYPE_SAMPLED_IMAGE = 27;
    private static final int OP_TYPE_ARRAY = 28;
    private static final int OP_TYPE_RUNTIME_ARRAY = 29;
    private static final int OP_TYPE_STRUCT = 30;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_CONSTANT = 43;
    private static final int OP_FUNCTION_CALL = 57;
    private static final int OP_VARIABLE = 59;
    private static final int OP_LOAD = 61;
    private static final int OP_ACCESS_CHAIN = 65;
    private static final int OP_IN_BOUNDS_ACCESS_CHAIN = 66;
    private static final int OP_DECORATE = 71;
    private static final int OP_MEMBER_DECORATE = 72;
    private static final int OP_IMAGE_FETCH = 95;
    private static final int OP_IMAGE = 100;

    // Decorations.
    private static final int DECORATION_BLOCK = 2;
    private static final int DECORATION_BUFFER_BLOCK = 3;
    private static final int DECORATION_BUILT_IN = 11;
    private static final int DECORATION_NON_WRITABLE = 24;
    private static final int DECORATION_LOCATION = 30;
    private static final int DECORATION_BINDING = 33;
    private static final int DECORATION_DESCRIPTOR_SET = 34;
    private static final int DECORATION_OFFSET = 35;

    // Capabilities and built-ins the clip/cull read names.
    private static final int CAPABILITY_CLIP_DISTANCE = 32;
    private static final int CAPABILITY_CULL_DISTANCE = 33;
    private static final int BUILT_IN_CLIP_DISTANCE = 3;
    private static final int BUILT_IN_CULL_DISTANCE = 4;

    // Execution modes.
    private static final int EXEC_LOCAL_SIZE = 17;

    // Storage classes.
    private static final int STORAGE_UNIFORM_CONSTANT = 0;
    private static final int STORAGE_INPUT = 1;
    private static final int STORAGE_UNIFORM = 2;
    private static final int STORAGE_OUTPUT = 3;
    private static final int STORAGE_STORAGE_BUFFER = 12;

    /** The descriptor flavour a reflected variable binds as. */
    public enum DescriptorKind {
        UNIFORM_BUFFER, STORAGE_BUFFER, COMBINED_IMAGE_SAMPLER, SAMPLED_IMAGE, STORAGE_IMAGE, SAMPLER
    }

    /** One reflected descriptor variable. {@code name} may be empty when the module carries no OpName. */
    public record DescriptorVariable(String name, int set, int binding, DescriptorKind kind,
                                     int pointeeTypeId) {
    }

    /** The scalar flavour of a reflected interface variable's component type. */
    public enum ScalarKind {
        FLOAT, SIGNED_INT, UNSIGNED_INT, OTHER
    }

    /**
     * One reflected stage interface variable (vertex input / fragment output). The
     * scalar kind keeps the OpTypeInt signedness operand, so an input declared
     * {@code uint32} is distinguishable from {@code int32} at format assembly time
     * (the Location 6 seat, Q9-4); the bit width is not kept here - the full read
     * is {@link InputDetail}.
     */
    public record InterfaceVariable(String name, int location, int vectorWidth, ScalarKind scalarKind) {

        /** Whether the component type is floating point. */
        public boolean floatingPoint() {
            return scalarKind == ScalarKind.FLOAT;
        }
    }

    /**
     * One entry-point input variable with its scalar type read in full: the record the
     * pipeline-creation log (Q9-5) and the Location 6 identification (Q9-4) read.
     * {@link InterfaceVariable} keeps the signedness but not the width; this record
     * keeps both, so a vertex input declared {@code uint32} can be named with its
     * width next to the format the assembly picked for it. {@code scalarKind} is
     * {@code 'f'} (float), {@code 's'} (signed int), {@code 'u'} (unsigned int) or
     * {@code '?'} (anything else); {@code signedness} is the raw OpTypeInt operand
     * for integers (0 unsigned, 1 signed) and -1 otherwise.
     */
    public record InputDetail(String name, int location, int vectorWidth, char scalarKind,
                              int bitWidth, int signedness) {
    }

    /**
     * Returns the set of descriptor binding numbers for {@code UniformConstant} variables
     * (samplers/images) that are actually referenced by {@code OpLoad}, {@code OpAccessChain},
     * or {@code OpFunctionCall} in the given SPIR-V module. Returns {@code null} for trivial/dummy
     * modules ({@code words == null || words.length <= 5}) so callers can fall back to declared
     * bindings in synthetic unit tests.
     */
    public static Set<Integer> usedUniformConstantBindings(int[] words) {
        if (words == null || words.length <= 5) {
            return null;
        }
        Map<Integer, Integer> bindingById = new LinkedHashMap<>();
        Set<Integer> uniformConstantIds = new HashSet<>();
        Set<Integer> referencedIds = new HashSet<>();
        int i = 5;
        while (i < words.length) {
            int header = words[i];
            int wordCount = (header >>> 16) & 0xFFFF;
            int opcode = header & 0xFFFF;
            if (wordCount <= 0 || i + wordCount > words.length) {
                break;
            }
            if (opcode == OP_DECORATE && wordCount >= 4 && words[i + 2] == DECORATION_BINDING) {
                bindingById.put(words[i + 1], words[i + 3]);
            } else if (opcode == OP_VARIABLE && wordCount >= 4 && words[i + 3] == STORAGE_UNIFORM_CONSTANT) {
                uniformConstantIds.add(words[i + 2]);
            } else if ((opcode == OP_LOAD || opcode == OP_ACCESS_CHAIN || opcode == OP_IN_BOUNDS_ACCESS_CHAIN)
                    && wordCount >= 4) {
                referencedIds.add(words[i + 3]);
            } else if (opcode == OP_FUNCTION_CALL && wordCount >= 5) {
                for (int k = 4; k < wordCount; k++) {
                    referencedIds.add(words[i + k]);
                }
            }
            i += wordCount;
        }
        Set<Integer> usedBindings = new HashSet<>();
        for (int varId : uniformConstantIds) {
            if (referencedIds.contains(varId)) {
                Integer binding = bindingById.get(varId);
                if (binding != null) {
                    usedBindings.add(binding);
                }
            }
        }
        return usedBindings;
    }

    /**
     * Returns whether the given SPIR-V module performs {@code OpImageFetch} ({@code texelFetch})
     * on the {@code UniformConstant} variable decorated with {@code binding}. Returns {@code true}
     * for trivial/dummy modules ({@code words == null || words.length <= 5}) for unit tests.
     */
    public static boolean usesImageFetchOnBinding(int[] words, int binding) {
        if (words == null || words.length <= 5) {
            return true;
        }
        Set<Integer> targetVarIds = new HashSet<>();
        Map<Integer, Integer> varIdToBinding = new LinkedHashMap<>();
        Set<Integer> uniformConstantIds = new HashSet<>();
        Set<Integer> loadedTargetIds = new HashSet<>();
        Set<Integer> imageTargetIds = new HashSet<>();
        int i = 5;
        while (i < words.length) {
            int header = words[i];
            int wordCount = (header >>> 16) & 0xFFFF;
            int opcode = header & 0xFFFF;
            if (wordCount <= 0 || i + wordCount > words.length) {
                break;
            }
            if (opcode == OP_DECORATE && wordCount >= 4 && words[i + 2] == DECORATION_BINDING) {
                varIdToBinding.put(words[i + 1], words[i + 3]);
            } else if (opcode == OP_VARIABLE && wordCount >= 4 && words[i + 3] == STORAGE_UNIFORM_CONSTANT) {
                int varId = words[i + 2];
                uniformConstantIds.add(varId);
                Integer b = varIdToBinding.get(varId);
                if (b != null && b == binding) {
                    targetVarIds.add(varId);
                }
            } else if (opcode == OP_LOAD && wordCount >= 4) {
                int resultId = words[i + 2];
                int pointerId = words[i + 3];
                if (targetVarIds.contains(pointerId)) {
                    loadedTargetIds.add(resultId);
                }
            } else if (opcode == OP_IMAGE && wordCount >= 4) {
                int resultId = words[i + 2];
                int sampledImageId = words[i + 3];
                if (loadedTargetIds.contains(sampledImageId)) {
                    imageTargetIds.add(resultId);
                }
            } else if (opcode == OP_IMAGE_FETCH && wordCount >= 4) {
                int imageId = words[i + 3];
                if (imageTargetIds.contains(imageId) || loadedTargetIds.contains(imageId)) {
                    return true;
                }
            }
            i += wordCount;
        }
        return false;
    }

    /** Everything the executor reflects from one module. */
    public record ModuleInfo(
            List<DescriptorVariable> descriptors,
            List<InterfaceVariable> inputs,
            List<InterfaceVariable> outputs,
            int[] computeLocalSize,
            Map<Integer, Map<Integer, String>> structMemberNames,
            Map<Integer, Map<Integer, Integer>> structMemberOffsets) {

        public ModuleInfo {
            descriptors = List.copyOf(descriptors);
            inputs = List.copyOf(inputs);
            outputs = List.copyOf(outputs);
            computeLocalSize = computeLocalSize == null ? null : computeLocalSize.clone();
            structMemberNames = Map.copyOf(structMemberNames);
            structMemberOffsets = Map.copyOf(structMemberOffsets);
        }

        /** The OpMemberName of one struct member, or null when the module does not name it. */
        public String memberName(int structTypeId, int memberIndex) {
            Map<Integer, String> members = structMemberNames.get(structTypeId);
            return members == null ? null : members.get(memberIndex);
        }

        /** The OpMemberDecorate Offset of one struct member, or -1 when not decorated. */
        public int memberOffset(int structTypeId, int memberIndex) {
            Map<Integer, Integer> members = structMemberOffsets.get(structTypeId);
            return members == null ? -1 : members.getOrDefault(memberIndex, -1);
        }
    }

    private SpirvReflection() {
    }

    public static ModuleInfo reflect(int[] words) {
        Map<Integer, String> names = new LinkedHashMap<>();
        Map<Integer, Map<Integer, String>> memberNames = new LinkedHashMap<>();
        Map<Integer, Map<Integer, Integer>> memberOffsets = new LinkedHashMap<>();
        Map<Integer, Integer> imageSampled = new LinkedHashMap<>();
        Map<Integer, Integer> typeKinds = new LinkedHashMap<>();
        Map<Integer, Integer> intSignedness = new LinkedHashMap<>();
        Map<Integer, int[]> vectorTypes = new LinkedHashMap<>();
        Map<Integer, Integer> pointerPointee = new LinkedHashMap<>();
        Map<Integer, Integer> arrayElement = new LinkedHashMap<>();
        Map<Integer, Integer> structDecorations = new LinkedHashMap<>();
        Map<Integer, int[]> variableDecorations = new LinkedHashMap<>();
        Map<Integer, int[]> variables = new LinkedHashMap<>(); // id -> [resultTypeId, storageClass]
        List<Integer> entryInterfaceIds = new ArrayList<>();
        int[] localSize = null;

        int i = 5; // skip header
        while (i < words.length) {
            int wordCount = (words[i] >>> 16) & 0xFFFF;
            int opcode = words[i] & 0xFFFF;
            if (wordCount == 0 || i + wordCount > words.length) {
                break;
            }
            switch (opcode) {
                case OP_NAME -> names.put(words[i + 1], readString(words, i + 2, i + wordCount));
                case OP_MEMBER_NAME -> memberNames
                        .computeIfAbsent(words[i + 1], key -> new LinkedHashMap<>())
                        .put(words[i + 2], readString(words, i + 3, i + wordCount));
                case OP_ENTRY_POINT -> {
                    for (int k = i + 3 + stringWordLength(words, i + 3, i + wordCount); k < i + wordCount; k++) {
                        entryInterfaceIds.add(words[k]);
                    }
                }
                case OP_EXECUTION_MODE -> {
                    if (words[i + 2] == EXEC_LOCAL_SIZE) {
                        localSize = new int[]{words[i + 3], words[i + 4], words[i + 5]};
                    }
                }
                case OP_TYPE_FLOAT -> typeKinds.put(words[i + 1], OP_TYPE_FLOAT);
                case OP_TYPE_IMAGE -> {
                    typeKinds.put(words[i + 1], OP_TYPE_IMAGE);
                    // The Sampled operand: 1 = sampled-only, 2 = storage.
                    imageSampled.put(words[i + 1], wordCount >= 8 ? words[i + 7] : 0);
                }
                case OP_TYPE_SAMPLER -> typeKinds.put(words[i + 1], OP_TYPE_SAMPLER);
                case OP_TYPE_SAMPLED_IMAGE -> typeKinds.put(words[i + 1], OP_TYPE_SAMPLED_IMAGE);
                case OP_TYPE_ARRAY, OP_TYPE_RUNTIME_ARRAY -> {
                    typeKinds.put(words[i + 1], opcode);
                    arrayElement.put(words[i + 1], words[i + 2]);
                }
                case OP_TYPE_STRUCT -> typeKinds.put(words[i + 1], OP_TYPE_STRUCT);
                case OP_TYPE_INT -> {
                    typeKinds.put(words[i + 1], OP_TYPE_INT);
                    // OpTypeInt operands: width, signedness (0 unsigned, 1 signed).
                    intSignedness.put(words[i + 1], wordCount >= 4 ? words[i + 3] : 1);
                }
                case 23 -> { // OpTypeVector: id, componentType, count
                    vectorTypes.put(words[i + 1], new int[]{words[i + 3], words[i + 2]});
                }
                case OP_MEMBER_DECORATE -> {
                    if (words[i + 3] == DECORATION_OFFSET) {
                        memberOffsets.computeIfAbsent(words[i + 1], key -> new LinkedHashMap<>())
                                .put(words[i + 2], words[i + 4]);
                    }
                }
                case OP_TYPE_POINTER -> pointerPointee.put(words[i + 1], words[i + 3]);
                case OP_DECORATE -> {
                    int target = words[i + 1];
                    int decoration = words[i + 2];
                    if (decoration == DECORATION_BLOCK || decoration == DECORATION_BUFFER_BLOCK) {
                        structDecorations.put(target, decoration);
                    } else if (decoration == DECORATION_LOCATION || decoration == DECORATION_BINDING
                            || decoration == DECORATION_DESCRIPTOR_SET) {
                        int[] slots = variableDecorations.computeIfAbsent(target,
                                key -> new int[]{-1, -1, -1});
                        if (decoration == DECORATION_LOCATION) {
                            slots[0] = words[i + 3];
                        } else if (decoration == DECORATION_BINDING) {
                            slots[1] = words[i + 3];
                        } else {
                            slots[2] = words[i + 3];
                        }
                    }
                }
                case OP_VARIABLE -> variables.put(words[i + 2], new int[]{words[i + 1], words[i + 3]});
                default -> {
                }
            }
            i += wordCount;
        }

        List<DescriptorVariable> descriptors = new ArrayList<>();
        List<InterfaceVariable> inputs = new ArrayList<>();
        List<InterfaceVariable> outputs = new ArrayList<>();
        for (Map.Entry<Integer, int[]> entry : variables.entrySet()) {
            int id = entry.getKey();
            int typeId = entry.getValue()[0];
            int storage = entry.getValue()[1];
            int pointee = pointerPointee.getOrDefault(typeId, -1);
            int[] deco = variableDecorations.getOrDefault(id, new int[]{-1, -1, -1});
            String name = names.getOrDefault(id, "");
            if (storage == STORAGE_UNIFORM_CONSTANT || storage == STORAGE_UNIFORM
                    || storage == STORAGE_STORAGE_BUFFER) {
                DescriptorKind kind = descriptorKind(pointee, typeKinds, arrayElement, structDecorations,
                        storage, imageSampled);
                if (kind != null && deco[1] >= 0) {
                    descriptors.add(new DescriptorVariable(name, Math.max(deco[2], 0), deco[1], kind,
                            unwrap(pointee, arrayElement)));
                }
            } else if ((storage == STORAGE_INPUT || storage == STORAGE_OUTPUT)
                    && entryInterfaceIds.contains(id) && deco[0] >= 0) {
                int baseType = unwrap(pointee, arrayElement);
                int[] vector = vectorTypes.get(baseType);
                int width = vector != null ? vector[0] : 1;
                int scalarType = vector != null ? vector[1] : baseType;
                int scalarOpcode = typeKinds.getOrDefault(scalarType, -1);
                ScalarKind scalarKind;
                if (scalarOpcode == OP_TYPE_FLOAT) {
                    scalarKind = ScalarKind.FLOAT;
                } else if (scalarOpcode == OP_TYPE_INT) {
                    // An unread signedness operand keeps the signed reading the
                    // format assembly historically assumed for every integer.
                    scalarKind = intSignedness.getOrDefault(scalarType, 1) == 0
                            ? ScalarKind.UNSIGNED_INT : ScalarKind.SIGNED_INT;
                } else {
                    scalarKind = ScalarKind.OTHER;
                }
                InterfaceVariable variable = new InterfaceVariable(name, deco[0], width, scalarKind);
                if (storage == STORAGE_INPUT) {
                    inputs.add(variable);
                } else {
                    outputs.add(variable);
                }
            }
        }
        descriptors.sort((a, b) -> Integer.compare(a.binding(), b.binding()));
        inputs.sort((a, b) -> Integer.compare(a.location(), b.location()));
        outputs.sort((a, b) -> Integer.compare(a.location(), b.location()));
        return new ModuleInfo(descriptors, inputs, outputs, localSize, memberNames, memberOffsets);
    }

    /**
     * {@return the entry point's input variables with full scalar types}, sorted by
     * location. A separate walk from {@link #reflect}: that one deliberately keeps only
     * what the format assembly consumes, and this one exists so a creation record can
     * name the attribute entity at a location (name, bit width, signedness) without
     * changing the assembly's inputs.
     */
    public static List<InputDetail> inputDetails(int[] words) {
        Map<Integer, String> names = new LinkedHashMap<>();
        Map<Integer, int[]> intTypes = new LinkedHashMap<>();
        Map<Integer, Integer> floatWidths = new LinkedHashMap<>();
        Map<Integer, int[]> vectorTypes = new LinkedHashMap<>();
        Map<Integer, Integer> pointerPointee = new LinkedHashMap<>();
        Map<Integer, Integer> arrayElement = new LinkedHashMap<>();
        Map<Integer, Integer> locations = new LinkedHashMap<>();
        Map<Integer, int[]> variables = new LinkedHashMap<>();
        List<Integer> entryInterfaceIds = new ArrayList<>();

        int i = 5; // skip header
        while (i < words.length) {
            int wordCount = (words[i] >>> 16) & 0xFFFF;
            int opcode = words[i] & 0xFFFF;
            if (wordCount == 0 || i + wordCount > words.length) {
                break;
            }
            switch (opcode) {
                case OP_NAME -> names.put(words[i + 1], readString(words, i + 2, i + wordCount));
                case OP_ENTRY_POINT -> {
                    for (int k = i + 3 + stringWordLength(words, i + 3, i + wordCount); k < i + wordCount; k++) {
                        entryInterfaceIds.add(words[k]);
                    }
                }
                case OP_TYPE_INT -> intTypes.put(words[i + 1], new int[]{words[i + 2], words[i + 3]});
                case OP_TYPE_FLOAT -> floatWidths.put(words[i + 1], words[i + 2]);
                case 23 -> vectorTypes.put(words[i + 1], new int[]{words[i + 3], words[i + 2]});
                case OP_TYPE_ARRAY, OP_TYPE_RUNTIME_ARRAY -> arrayElement.put(words[i + 1], words[i + 2]);
                case OP_TYPE_POINTER -> pointerPointee.put(words[i + 1], words[i + 3]);
                case OP_DECORATE -> {
                    if (words[i + 2] == DECORATION_LOCATION) {
                        locations.put(words[i + 1], words[i + 3]);
                    }
                }
                case OP_VARIABLE -> variables.put(words[i + 2], new int[]{words[i + 1], words[i + 3]});
                default -> {
                }
            }
            i += wordCount;
        }

        List<InputDetail> details = new ArrayList<>();
        for (Map.Entry<Integer, int[]> entry : variables.entrySet()) {
            int id = entry.getKey();
            if (entry.getValue()[1] != STORAGE_INPUT || !entryInterfaceIds.contains(id)) {
                continue;
            }
            int location = locations.getOrDefault(id, -1);
            if (location < 0) {
                continue;
            }
            int baseType = unwrap(pointerPointee.getOrDefault(entry.getValue()[0], -1), arrayElement);
            int[] vector = vectorTypes.get(baseType);
            int vectorWidth = vector != null ? vector[0] : 1;
            int scalarType = vector != null ? vector[1] : baseType;
            char kind;
            int bitWidth;
            int signedness;
            if (intTypes.containsKey(scalarType)) {
                int[] type = intTypes.get(scalarType);
                bitWidth = type[0];
                signedness = type[1];
                kind = signedness == 1 ? 's' : 'u';
            } else if (floatWidths.containsKey(scalarType)) {
                kind = 'f';
                bitWidth = floatWidths.get(scalarType);
                signedness = -1;
            } else {
                kind = '?';
                bitWidth = 0;
                signedness = -1;
            }
            details.add(new InputDetail(names.getOrDefault(id, ""), location, vectorWidth,
                    kind, bitWidth, signedness));
        }
        details.sort((a, b) -> Integer.compare(a.location(), b.location()));
        return List.copyOf(details);
    }

    /**
     * One module's clip/cull distance declarations: whether the ClipDistance /
     * CullDistance capabilities are declared, and the largest size declared for
     * each built-in across the module's interface variables - the gl_PerVertex
     * member form and the standalone variable form alike. A size of 0 means no
     * variable declares the built-in. The capability flags are kept separate
     * from the sizes because the two bind different device facts: the capability
     * is what the matching device feature answers, the declared size is what
     * the device limits bind.
     */
    public record ClipCullUsage(boolean clipDistanceCapability, boolean cullDistanceCapability,
                                int clipDistances, int cullDistances) {

        /** Whether the module uses clip distances at all (the capability or a declared built-in). */
        public boolean usesClipDistance() {
            return clipDistanceCapability || clipDistances > 0;
        }

        /** Whether the module uses cull distances at all (the capability or a declared built-in). */
        public boolean usesCullDistance() {
            return cullDistanceCapability || cullDistances > 0;
        }
    }

    /**
     * {@return the module's clip/cull distance usage}, read from its capability
     * declarations and the declared sizes of the ClipDistance / CullDistance
     * built-ins (an OpTypeArray length resolved through its OpConstant, a vector
     * width, or 1 for a scalar). A separate walk from {@link #reflect}: that one
     * keeps only what the format assembly consumes, and this one exists so the
     * pipeline factory can gate a request against the device's feature set and
     * clip/cull limits before any of it reaches the driver - a shader declaring
     * these capabilities on a device created without the matching features is
     * VUID-VkShaderModuleCreateInfo-pCode-08740's shape, and a declaration past
     * the combined limit is VUID-VkGraphicsPipelineCreateInfo-pStages-00710's.
     */
    public static ClipCullUsage clipCullUsage(int[] words) {
        boolean clipCapability = false;
        boolean cullCapability = false;
        Map<Integer, Integer> constants = new LinkedHashMap<>();
        Map<Integer, Integer> arrayLengthIds = new LinkedHashMap<>();
        Map<Integer, Integer> arrayElement = new LinkedHashMap<>();
        Map<Integer, Integer> vectorWidths = new LinkedHashMap<>();
        Map<Integer, int[]> structMembers = new LinkedHashMap<>();
        Map<Integer, Map<Integer, Integer>> memberBuiltIns = new LinkedHashMap<>();
        Map<Integer, Integer> variableBuiltIns = new LinkedHashMap<>();
        Map<Integer, Integer> pointerPointee = new LinkedHashMap<>();
        Map<Integer, int[]> variables = new LinkedHashMap<>(); // id -> [resultTypeId, storageClass]

        int i = 5; // skip header
        while (i < words.length) {
            int wordCount = (words[i] >>> 16) & 0xFFFF;
            int opcode = words[i] & 0xFFFF;
            if (wordCount == 0 || i + wordCount > words.length) {
                break;
            }
            switch (opcode) {
                case OP_CAPABILITY -> {
                    if (words[i + 1] == CAPABILITY_CLIP_DISTANCE) {
                        clipCapability = true;
                    } else if (words[i + 1] == CAPABILITY_CULL_DISTANCE) {
                        cullCapability = true;
                    }
                }
                case OP_CONSTANT -> constants.put(words[i + 2], words[i + 3]);
                case OP_TYPE_ARRAY -> {
                    arrayElement.put(words[i + 1], words[i + 2]);
                    arrayLengthIds.put(words[i + 1], words[i + 3]);
                }
                case OP_TYPE_RUNTIME_ARRAY -> arrayElement.put(words[i + 1], words[i + 2]);
                case 23 -> vectorWidths.put(words[i + 1], words[i + 3]);
                case OP_TYPE_STRUCT -> {
                    int[] members = new int[wordCount - 2];
                    for (int m = 0; m < members.length; m++) {
                        members[m] = words[i + 2 + m];
                    }
                    structMembers.put(words[i + 1], members);
                }
                case OP_MEMBER_DECORATE -> {
                    if (words[i + 3] == DECORATION_BUILT_IN) {
                        memberBuiltIns.computeIfAbsent(words[i + 1], key -> new LinkedHashMap<>())
                                .put(words[i + 2], words[i + 4]);
                    }
                }
                case OP_DECORATE -> {
                    if (words[i + 2] == DECORATION_BUILT_IN) {
                        variableBuiltIns.put(words[i + 1], words[i + 3]);
                    }
                }
                case OP_TYPE_POINTER -> pointerPointee.put(words[i + 1], words[i + 3]);
                case OP_VARIABLE -> variables.put(words[i + 2], new int[]{words[i + 1], words[i + 3]});
                default -> {
                }
            }
            i += wordCount;
        }

        int clip = 0;
        int cull = 0;
        for (Map.Entry<Integer, int[]> entry : variables.entrySet()) {
            int id = entry.getKey();
            int pointee = pointerPointee.getOrDefault(entry.getValue()[0], -1);
            Integer variableBuiltIn = variableBuiltIns.get(id);
            if (variableBuiltIn != null) {
                int size = declaredSize(pointee, arrayLengthIds, constants, vectorWidths);
                if (variableBuiltIn == BUILT_IN_CLIP_DISTANCE) {
                    clip = Math.max(clip, size);
                } else if (variableBuiltIn == BUILT_IN_CULL_DISTANCE) {
                    cull = Math.max(cull, size);
                }
            }
            // The block form: the built-ins ride on members of the pointed-to
            // struct (an array of structs unwraps to the same struct).
            int base = unwrap(pointee, arrayElement);
            int[] members = structMembers.get(base);
            if (members == null) {
                continue;
            }
            Map<Integer, Integer> builtIns = memberBuiltIns.getOrDefault(base, Map.of());
            for (Map.Entry<Integer, Integer> member : builtIns.entrySet()) {
                int memberIndex = member.getKey();
                if (memberIndex < 0 || memberIndex >= members.length) {
                    continue;
                }
                int size = declaredSize(members[memberIndex], arrayLengthIds, constants, vectorWidths);
                if (member.getValue() == BUILT_IN_CLIP_DISTANCE) {
                    clip = Math.max(clip, size);
                } else if (member.getValue() == BUILT_IN_CULL_DISTANCE) {
                    cull = Math.max(cull, size);
                }
            }
        }
        return new ClipCullUsage(clipCapability, cullCapability, clip, cull);
    }

    /**
     * {@return whether the module declares a writable storage descriptor}: a
     * storage image or storage buffer variable that does not carry the
     * {@code NonWritable} decoration. A separate walk from {@link #reflect} for
     * the same reason as {@link #clipCullUsage}: that one keeps only what the
     * format assembly consumes, and this one exists so the pipeline factory
     * can gate a vertex-processing stage against
     * {@code vertexPipelineStoresAndAtomics} before the module reaches the
     * driver - a writable storage variable in a vertex or geometry stage on a
     * device created without the feature is
     * VUID-RuntimeSpirv-NonWritable-06341's shape (Complementary's
     * colored-lighting voxelization, whose {@code voxel_img} / {@code puddle_img}
     * vertex stores measured four hits per fixture GPU in the Run 4-2 chain).
     * Only descriptor variables (a set/binding decoration present) are read;
     * a {@code NonWritable} decoration on the variable is the declaration
     * that the stage never writes, and it answers the gate on its own.
     */
    public static boolean declaresWritableStorage(int[] words) {
        Map<Integer, Integer> imageSampled = new LinkedHashMap<>();
        Map<Integer, Integer> typeKinds = new LinkedHashMap<>();
        Map<Integer, Integer> pointerPointee = new LinkedHashMap<>();
        Map<Integer, Integer> arrayElement = new LinkedHashMap<>();
        Map<Integer, Integer> structDecorations = new LinkedHashMap<>();
        Set<Integer> boundVariables = new HashSet<>();
        Set<Integer> nonWritable = new HashSet<>();
        Map<Integer, int[]> variables = new LinkedHashMap<>(); // id -> [resultTypeId, storageClass]

        int i = 5; // skip header
        while (i < words.length) {
            int wordCount = (words[i] >>> 16) & 0xFFFF;
            int opcode = words[i] & 0xFFFF;
            if (wordCount == 0 || i + wordCount > words.length) {
                break;
            }
            switch (opcode) {
                case OP_TYPE_IMAGE -> {
                    typeKinds.put(words[i + 1], OP_TYPE_IMAGE);
                    imageSampled.put(words[i + 1], wordCount >= 8 ? words[i + 7] : 0);
                }
                case OP_TYPE_SAMPLER -> typeKinds.put(words[i + 1], OP_TYPE_SAMPLER);
                case OP_TYPE_SAMPLED_IMAGE -> typeKinds.put(words[i + 1], OP_TYPE_SAMPLED_IMAGE);
                case OP_TYPE_ARRAY, OP_TYPE_RUNTIME_ARRAY -> {
                    typeKinds.put(words[i + 1], opcode);
                    arrayElement.put(words[i + 1], words[i + 2]);
                }
                case OP_TYPE_STRUCT -> typeKinds.put(words[i + 1], OP_TYPE_STRUCT);
                case OP_TYPE_POINTER -> pointerPointee.put(words[i + 1], words[i + 3]);
                case OP_DECORATE -> {
                    int target = words[i + 1];
                    int decoration = words[i + 2];
                    if (decoration == DECORATION_BLOCK || decoration == DECORATION_BUFFER_BLOCK) {
                        structDecorations.put(target, decoration);
                    } else if (decoration == DECORATION_BINDING) {
                        boundVariables.add(target);
                    } else if (decoration == DECORATION_NON_WRITABLE) {
                        nonWritable.add(target);
                    }
                }
                case OP_VARIABLE -> variables.put(words[i + 2], new int[]{words[i + 1], words[i + 3]});
                default -> {
                }
            }
            i += wordCount;
        }

        for (Map.Entry<Integer, int[]> entry : variables.entrySet()) {
            int id = entry.getKey();
            int storage = entry.getValue()[1];
            if (storage != STORAGE_UNIFORM_CONSTANT && storage != STORAGE_UNIFORM
                    && storage != STORAGE_STORAGE_BUFFER) {
                continue;
            }
            if (!boundVariables.contains(id) || nonWritable.contains(id)) {
                continue;
            }
            int pointee = pointerPointee.getOrDefault(entry.getValue()[0], -1);
            DescriptorKind kind = descriptorKind(pointee, typeKinds, arrayElement,
                    structDecorations, storage, imageSampled);
            if (kind == DescriptorKind.STORAGE_IMAGE || kind == DescriptorKind.STORAGE_BUFFER) {
                return true;
            }
        }
        return false;
    }

    /** The declared element count of one type: an array's constant length, a vector's width, else 1. */
    private static int declaredSize(int typeId, Map<Integer, Integer> arrayLengthIds,
                                    Map<Integer, Integer> constants, Map<Integer, Integer> vectorWidths) {
        Integer lengthId = arrayLengthIds.get(typeId);
        if (lengthId != null) {
            return Math.max(0, constants.getOrDefault(lengthId, 0));
        }
        return vectorWidths.getOrDefault(typeId, 1);
    }

    private static DescriptorKind descriptorKind(int typeId, Map<Integer, Integer> typeKinds,
                                                 Map<Integer, Integer> arrayElement,
                                                 Map<Integer, Integer> structDecorations,
                                                 int storage, Map<Integer, Integer> imageSampled) {
        int base = unwrap(typeId, arrayElement);
        int kind = typeKinds.getOrDefault(base, -1);
        return switch (kind) {
            case OP_TYPE_SAMPLED_IMAGE -> DescriptorKind.COMBINED_IMAGE_SAMPLER;
            case OP_TYPE_IMAGE -> imageSampled.getOrDefault(base, 0) == 2
                    ? DescriptorKind.STORAGE_IMAGE : DescriptorKind.SAMPLED_IMAGE;
            case OP_TYPE_SAMPLER -> DescriptorKind.SAMPLER;
            case OP_TYPE_STRUCT -> {
                int deco = structDecorations.getOrDefault(base, -1);
                yield deco == DECORATION_BUFFER_BLOCK || storage == STORAGE_STORAGE_BUFFER
                        ? DescriptorKind.STORAGE_BUFFER : DescriptorKind.UNIFORM_BUFFER;
            }
            default -> null;
        };
    }

    private static int unwrap(int typeId, Map<Integer, Integer> arrayElement) {
        int current = typeId;
        while (arrayElement.containsKey(current)) {
            current = arrayElement.get(current);
        }
        return current;
    }

    private static String readString(int[] words, int start, int end) {
        StringBuilder out = new StringBuilder();
        outer:
        for (int w = start; w < end; w++) {
            int word = words[w];
            for (int b = 0; b < 4; b++) {
                int c = (word >>> (8 * b)) & 0xFF;
                if (c == 0) {
                    break outer;
                }
                out.append((char) c);
            }
        }
        return out.toString();
    }

    private static int stringWordLength(int[] words, int start, int end) {
        int length = 0;
        outer:
        for (int w = start; w < end; w++) {
            length++;
            int word = words[w];
            for (int b = 0; b < 4; b++) {
                if (((word >>> (8 * b)) & 0xFF) == 0) {
                    break outer;
                }
            }
        }
        return length;
    }
}
