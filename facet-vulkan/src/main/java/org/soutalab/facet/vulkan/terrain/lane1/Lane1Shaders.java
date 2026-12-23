package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.geometry.FaceVariants;

/**
 * The Lane 1 terrain shaders (design V040-FINAL-PLAN section 2.1): the GPU frustum cull,
 * the Hi-Z pyramid build, and the vertex-pulling draw pair (K1). The draw shaders unpack the
 * 16 B {@code PackedAxisQuad} and 84 B {@code GeneralQuad} directly from storage buffers.
 * The dynamic-light evaluation walks the cluster
 * mask with {@code findLSB} (V2-5), so per-vertex light cost tracks local density.
 * <p>
 * These are the lane's built-in (pack-OFF) programs and the cull machinery the pack form reuses;
 * a pack's own programs replace the draw pair through the S5 translation, never the cull pair.
 * Buffer layouts are the core contracts verbatim: {@code SectionDesc} at 64 B std430,
 * {@code PackedAxisQuad} as one {@code uvec4}, the light UBO at 2 KiB and the cluster masks at
 * 16 KiB as {@link LightGridBuilder} lays them out.
 */
public final class Lane1Shaders {

    private Lane1Shaders() {
    }

    /** Shared section descriptor and camera-relative positioning. */
    private static final String COMMON = """
            struct SectionDesc {
                ivec3 section;
                int flags;
                uint64_t axisOffset;
                uint64_t generalOffset;
                int axisCount;
                int generalCount;
                int lightBase;
                int mcEntityBase;
                int midTexCoordBase;
                int midBlockBase;
            };
            vec3 relativeSectionOrigin(ivec3 section, ivec3 cameraSection, vec3 cameraFrac) {
                return vec3(section - cameraSection) * 16.0 - cameraFrac;
            }
            vec2 sectionYBounds(int flags) {
                if ((flags & 0x20000) == 0) return vec2(0.0, 16.0);
                return vec2(float((flags >> 18) & 15), float(((flags >> 22) & 15) + 1));
            }
            """;

    /**
     * Shared conservative Hi-Z occlusion test against the previous frame's MAX-reduced depth
     * pyramid (R-19 / R-173). Projects all 8 corners of an AABB in previous-camera-relative space
     * through {@code prevViewProj}, keeps conservatively whenever the camera is inside the padded
     * box or any corner approaches/crosses the near plane, otherwise samples the projected
     * screen rect against the pyramid with {@code textureLod}: at the finest mip where the rect
     * still spans under 2 texels per axis it overlaps at most a 3x3 texel footprint, and the
     * 3x3 sample grid (corners, edge midpoints, centre) hits every overlapped texel, so the MAX
     * over exactly those texels is the tightest conservative occluder depth at that level.
     */
    private static final String HIZ_VISIBILITY_GLSL = """
            bool hiZVisible(vec3 mn, vec3 mx) {
                if (hiz.prevCamSection.w == 0) return true;
                if (all(greaterThanEqual(vec3(0.0), mn - 1.0)) && all(lessThanEqual(vec3(0.0), mx + 1.0))) {
                    return true;
                }
                vec2 minUv = vec2(1.0);
                vec2 maxUv = vec2(0.0);
                float minZ = 1.0;
                for (int c = 0; c < 8; c++) {
                    vec3 corner = vec3(
                        (c & 1) == 0 ? mn.x : mx.x,
                        (c & 2) == 0 ? mn.y : mx.y,
                        (c & 4) == 0 ? mn.z : mx.z
                    );
                    vec4 clip = hiz.prevViewProj * vec4(corner, 1.0);
                    if (clip.w <= 0.001) {
                        return true;
                    }
                    vec3 ndc = clip.xyz / clip.w;
                    vec2 uv = ndc.xy * 0.5 + 0.5;
                    // PresentFlip (borrowed swapchain): depth was rendered with a negative-height
                    // viewport (row 0 = top = ndc.y +1), encoded as prevCamSection.w < 0.
                    if (hiz.prevCamSection.w < 0) {
                        uv.y = 1.0 - uv.y;
                    }
                    minUv = min(minUv, uv);
                    maxUv = max(maxUv, uv);
                    minZ = min(minZ, ndc.z);
                }
                if (minZ <= 0.0) return true;
                if (minUv.x < 0.0 || maxUv.x > 1.0 || minUv.y < 0.0 || maxUv.y > 1.0) {
                    return true;
                }
                vec2 rectPx = (maxUv - minUv) * hiz.hiZDimensions.xy;
                float maxDim = max(max(rectPx.x, rectPx.y), 1.0);
                float maxMip = hiz.prevCamFracAndHiZ.w;
                // Mip precision (ISA lever #4): the old form sampled only the rect's 4 corners
                // at mip = ceil(log2(maxDim)). A texel there can be nearly twice the rect in
                // each axis, so its MAX footprint absorbs empty depth (1.0) from well outside
                // the rect and the verdict degenerates to always-visible. One level finer the
                // rect spans < 2 texels per axis, hence overlaps at most 3x3 texels; the 3x3
                // grid below hits every overlapped texel, and the MAX over exactly those
                // texels stays conservative (each texel is a MAX over its own footprint,
                // which covers the rect) while halving the absorbed margin per axis. If the
                // finer level would exceed the pyramid's last level, keep the coarse
                // 4-corner form at that level: its footprint covers the whole pyramid and
                // is trivially conservative.
                float fineMip = floor(log2(maxDim));
                float occluderDepth = 0.0;
                if (fineMip <= maxMip) {
                    for (int j = 0; j < 3; j++) {
                        for (int i = 0; i < 3; i++) {
                            vec2 uv = minUv + (maxUv - minUv) * (vec2(float(i), float(j)) * 0.5);
                            occluderDepth = max(occluderDepth, textureLod(hiZ, uv, fineMip).r);
                        }
                    }
                } else {
                    float d0 = textureLod(hiZ, minUv, maxMip).r;
                    float d1 = textureLod(hiZ, vec2(maxUv.x, minUv.y), maxMip).r;
                    float d2 = textureLod(hiZ, vec2(minUv.x, maxUv.y), maxMip).r;
                    float d3 = textureLod(hiZ, maxUv, maxMip).r;
                    occluderDepth = max(max(d0, d1), max(d2, d3));
                }
                // Epsilon (ISA lever #4): with near = 0.05 the NDC depth slope is ~near/d^2,
                // so the old +0.0005 slack equals ~100 m of depth at 100 m distance - past an
                // occluder 100 m away nothing could ever be culled (measured on hardware:
                // sectionGpuOccluded = 0 against 2,300,797 section tests). 0.00001 is ~2 m
                // at 100 m and ~0.08 m at 20 m, still ~84x the FP32 depth resolution near
                // z = 1 (D32 depth, R32F pyramid).
                return minZ <= occluderDepth + 0.00001;
            }
            """;

    /** Frustum + Hi-Z cull: one invocation per section, emitting VkDrawIndexedIndirectCommand records and section visibility bits. */
    public static final String CULL_COMPUTE = cullCompute(false);

    /**
     * PR-4 variant of {@link #CULL_COMPUTE} (probe {@code facet.terrain.logicalRegions}):
     * adds the region record table (binding 9) and the region AABB pre-test at the head of
     * {@code main}. The base string above is assembled by the same builder with the region
     * pieces omitted, so the probe-off program is byte-identical to the historical shader.
     */
    public static final String CULL_COMPUTE_REGIONS = cullCompute(true);

    /** The region record table binding of the main cull variant (see RegionSlotAllocator). */
    private static final String REGION_RECORDS_MAIN_GLSL = """
            layout(std430, set = 0, binding = 9) readonly buffer RegionRecords { uvec4 regionRecords[]; };
            """;

    /** The survivor-list binding of the two-stage main cull variant (see the Step 6 notes at {@link #REGION_CULL_COMPUTE}). */
    private static final String SURVIVOR_DATA_MAIN_GLSL = """
            layout(std430, set = 0, binding = 10) readonly buffer SurvivorData { uint survivorData[]; };
            """;

    /**
     * The two-stage section cull's survivor remap (final-form Step 6), inserted where the
     * PR-4 pre-test sits in {@link #CULL_COMPUTE_REGIONS}: the invocation's global id is a
     * VIRTUAL section index over the surviving blocks only - stage 1
     * ({@link #REGION_CULL_COMPUTE}) compacted the frustum-surviving region blocks into the
     * survivor list and sized this dispatch to {@code survivors * 256} invocations through
     * the indirect args, so a dead region costs no invocation at all here (the flat dispatch
     * and the PR-4 pre-test both still pay one invocation per span slot). The flat head above
     * has already bounded the virtual id by the span (survivors * 256 never exceeds it), so
     * the remap only re-targets {@code slot} at the survivor block's seats; the region
     * pre-test is not repeated (stage 1 proved the block's AABB) and the per-section tests
     * below still run, so the emitted set is the flat path's set.
     */
    private static final String TWO_STAGE_REMAP_MAIN_GLSL = """
                {
                    uint blockOrdinal = slot >> 8u;
                    if (blockOrdinal >= survivorData[0]) return;
                    slot = (survivorData[blockOrdinal + 1u] << 8u) | (slot & 255u);
                }
            """;

    /**
     * Stage 1 of the two-stage GPU cull (final-form Step 6, probe
     * {@code facet.terrain.twoStageGpuCull}, discrete GPUs only - the frontend's hardware
     * gate keeps it off integrated parts, PC-5): one invocation per region block (128 blocks,
     * two workgroups) frustum-tests the region AABB exactly as the PR-4 pre-test does and
     * appends each surviving block to the survivor list stage 2 consumes, growing the
     * indirect dispatch args by one block's worth of workgroups (256 seats / 64) per
     * survivor. The args' y/z are written once by block 0 (the frontend fills the args with
     * zeros first). The overflow block - the one block whose record is always inert while
     * sections may be seated in it - is appended unconditionally when the store reports
     * overflow sections: its sections lose the coarse tier but keep the per-section tests of
     * stage 2, exactly the PR-4 contract for inert records.
     */
    public static final String REGION_CULL_COMPUTE = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + """
            layout(local_size_x = 64) in;
            layout(std430, set = 0, binding = 0) readonly buffer RegionRecords { uvec4 regionRecords[]; };
            layout(std430, set = 0, binding = 1) buffer SurvivorData { uint survivorData[]; };
            layout(std430, set = 0, binding = 2) buffer DispatchArgs { uint dispatchArgs[3]; };
            layout(push_constant) uniform RegionCullPush {
                vec4 planes[6];
                ivec3 cameraSection; // byte 96
                uint blockCount;     // byte 108
                vec3 cameraFrac;     // byte 112
                uint overflowCount;  // byte 124
            } pc;
            bool frustumVisible(vec3 mn, vec3 mx) {
                for (int i = 0; i < 6; i++) {
                    vec3 p = vec3(pc.planes[i].x >= 0.0 ? mx.x : mn.x,
                                  pc.planes[i].y >= 0.0 ? mx.y : mn.y,
                                  pc.planes[i].z >= 0.0 ? mx.z : mn.z);
                    if (dot(pc.planes[i].xyz, p) + pc.planes[i].w < 0.0) return false;
                }
                return true;
            }
            void appendBlock(uint block) {
                uint ordinal = atomicAdd(survivorData[0], 1u);
                survivorData[ordinal + 1u] = block;
                atomicAdd(dispatchArgs[0], 4u);
            }
            void main() {
                uint block = gl_GlobalInvocationID.x;
                if (block == 0u) {
                    dispatchArgs[1] = 1u;
                    dispatchArgs[2] = 1u;
                    // RegionSlotAllocator.OVERFLOW_BLOCK_INDEX: inert record, live sections.
                    if (pc.overflowCount > 0u) appendBlock(127u);
                }
                if (block >= pc.blockCount) return;
                uvec4 regionRec = regionRecords[block];
                if (regionRec.w == 0u) return;
                vec3 rMn = relativeSectionOrigin(ivec3(regionRec.xyz), pc.cameraSection, pc.cameraFrac.xyz);
                if (!frustumVisible(rMn - 1.0, rMn + vec3(129.0, 65.0, 129.0))) return;
                appendBlock(block);
            }
            """;

    /**
     * Stage 2 of the two-stage GPU cull: {@link #CULL_COMPUTE_REGIONS}' body with the
     * survivor remap ({@link #TWO_STAGE_REMAP_MAIN_GLSL}) in place of the region pre-test
     * and the survivor binding added. Everything after the remap - visMask, descriptor load,
     * per-section frustum and Hi-Z tests, emission - is the flat program's own text.
     */
    public static final String CULL_COMPUTE_TWO_STAGE = cullCompute(true, true);

    /** The main cull's region pre-test, inserted at the head of {@code main} in the variant. */
    private static final String REGION_PRETEST_MAIN_GLSL = """
                {
                    // PR-4 coarse tier: the whole 8x4x8 region's AABB against the
                    // frustum before this slot's descriptor is even loaded. The
                    // region box is the union of its sections' boxes (expanded by
                    // 1.0 against float rounding), so a dead region proves every
                    // member section frustum-dead; a live region changes nothing -
                    // the per-section test below still runs.
                    uvec4 regionRec = regionRecords[slot >> 8u];
                    if (regionRec.w != 0u) {
                        vec3 rMn = relativeSectionOrigin(ivec3(regionRec.xyz), pc.cameraSection, pc.cameraFrac.xyz);
                        if (!frustumVisible(rMn - 1.0, rMn + vec3(129.0, 65.0, 129.0))) return;
                    }
                }
            """;

    private static String cullCompute(boolean regions) {
        return cullCompute(regions, false);
    }

    private static String cullCompute(boolean regions, boolean twoStage) {
        int clusterBinding = 9 + (regions ? 1 : 0) + (twoStage ? 1 : 0);
        String clusterBoundsBinding = "            layout(std430, set = 0, binding = " + clusterBinding
                + ") readonly buffer ClusterBounds { uint clusterBounds[]; };\n";
        return "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + """
            layout(local_size_x = 64) in;
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            layout(std430, set = 0, binding = 1) writeonly buffer Commands { uint commands[]; };
            layout(std430, set = 0, binding = 2) buffer Counters { uint counts[15]; };
            layout(set = 0, binding = 3) uniform sampler2D hiZ;
            layout(std430, set = 0, binding = 4) readonly buffer Ranges { uint ranges[]; };
            layout(std140, set = 0, binding = 5) uniform HiZCullParams {
                mat4 prevViewProj;
                ivec4 prevCamSection;
                vec4 prevCamFracAndHiZ;
                vec4 hiZDimensions;
                vec4 fogCull;
            } hiz;
            layout(std430, set = 0, binding = 6) buffer VisibleBits { uint visibleBits[]; };
            layout(std430, set = 0, binding = 7) readonly buffer FaceCounts { uint faceCounts[]; };
            layout(std430, set = 0, binding = 8) readonly buffer VisMask { uint visMask[]; };
            """ + (regions ? REGION_RECORDS_MAIN_GLSL : "") + (twoStage ? SURVIVOR_DATA_MAIN_GLSL : "")
            + clusterBoundsBinding + "            const bool CLUSTER_CULL_ACTIVE = "
            + ClusterBoundsPacker.CLUSTER_CULL_ENABLED + ";\n" + """
            layout(push_constant) uniform CullPush {
                vec4 planes[6];
                ivec3 cameraSection; // byte 96
                uint sectionCount;   // byte 108
                vec3 cameraFrac;     // byte 112
                uint regionStride;   // byte 124
            } pc;
            bool frustumVisible(vec3 mn, vec3 mx) {
                for (int i = 0; i < 6; i++) {
                    vec3 p = vec3(pc.planes[i].x >= 0.0 ? mx.x : mn.x,
                                  pc.planes[i].y >= 0.0 ? mx.y : mn.y,
                                  pc.planes[i].z >= 0.0 ? mx.z : mn.z);
                    if (dot(pc.planes[i].xyz, p) + pc.planes[i].w < 0.0) return false;
                }
                return true;
            }
            bool frustumCompletelyInside(vec3 mn, vec3 mx) {
                for (int i = 0; i < 6; i++) {
                    vec3 n = vec3(pc.planes[i].x >= 0.0 ? mn.x : mx.x,
                                  pc.planes[i].y >= 0.0 ? mn.y : mx.y,
                                  pc.planes[i].z >= 0.0 ? mn.z : mx.z);
                    if (dot(pc.planes[i].xyz, n) + pc.planes[i].w < 0.0) return false;
                }
                return true;
            }
            """ + HIZ_VISIBILITY_GLSL + """
            void emitCommand(uint region, uint quadCount, uint firstQuad, uint slot) {
                if (quadCount == 0u) return;
                uint index = atomicAdd(counts[region], 1u);
                // Both axis regions can emit three runs per section (A-9 for SOLID,
                // q-facet-v040-0193 for CUTOUT); the general regions have one slot
                // per section. Region bases in regionStride units: 0, 3, 4, 7 -
                // the layout Lane1TerrainFrontend's drawPass and census capture
                // lay out identically. comp-c1-rings appends the CUTOUT ring
                // regions after the SOLID ring block: 8 (axis mid) at 15,
                // 9 (axis far) at 18, 10 (general far) at 21.
                uint regionBase = region == 0u ? 0u
                        : region == 1u ? 3u * pc.regionStride
                        : region == 2u ? 4u * pc.regionStride
                        : region == 3u ? 7u * pc.regionStride
                        : region == 4u ? 8u * pc.regionStride
                        : region == 5u ? 11u * pc.regionStride
                        : region == 8u ? 15u * pc.regionStride
                        : region == 9u ? 18u * pc.regionStride
                        : region == 10u ? 21u * pc.regionStride
                        : region == 11u ? 22u * pc.regionStride
                        : region == 12u ? 25u * pc.regionStride
                        : 14u * pc.regionStride;
                uint base = (regionBase + index) * 5u;
                commands[base + 0u] = quadCount * 6u;
                commands[base + 1u] = 1u;
                commands[base + 2u] = 0u;
                commands[base + 3u] = firstQuad * 4u;
                commands[base + 4u] = slot;
            }
            // A-9 (q-facet-v040-0153): the per-section axis-face keep mask, the same
            // rule the CPU emission applies - a direction bucket is kept when the
            // camera is on the side of the section that direction faces. mn is the
            // section origin relative to the camera (the camera sits at 0), so each
            // bit restates the CPU pose test in relative coordinates.
            uint faceKeepMask(vec3 mn) {
                return (mn.x < 0.0 ? 1u : 0u)
                     | (mn.x > -16.0 ? 2u : 0u)
                     | (mn.y < 0.0 ? 4u : 0u)
                     | (mn.y > -16.0 ? 8u : 0u)
                     | (mn.z < 0.0 ? 16u : 0u)
                     | (mn.z > -16.0 ? 32u : 0u);
            }
            void emitAxisRuns(uint region, uint slot, uint axisBase, uint keepMask, uint faceBase,
                              vec3 secOrigin, vec3 prevOrigin, bool fullInside, bool hizActive, float pad) {
                uint cursor = axisBase;
                uint runStart = axisBase;
                uint runQuads = 0u;
                if (!CLUSTER_CULL_ACTIVE || (fullInside && !hizActive)) {
                    for (uint face = 0u; face < 6u; face++) {
                        uint quads = faceCounts[slot * 12u + faceBase + face];
                        if (quads == 0u) continue;
                        if ((keepMask & (1u << face)) != 0u) {
                            if (runQuads == 0u) runStart = cursor;
                            runQuads += quads;
                        } else if (runQuads > 0u) {
                            emitCommand(region, runQuads, runStart, slot);
                            runQuads = 0u;
                        }
                        cursor += quads;
                    }
                    emitCommand(region, runQuads, runStart, slot);
                    return;
                }
                // Step 4: 64-quad cluster frustum + Hi-Z culling with coalesced indirect emission
                // and a conservative command-buffer headroom guard (never overflow regionStride * 3).
                bool canSplit = counts[region] + 4096u < 3u * pc.regionStride;
                for (uint face = 0u; face < 6u; face++) {
                    uint quads = faceCounts[slot * 12u + faceBase + face];
                    if (quads == 0u) continue;
                    if ((keepMask & (1u << face)) == 0u) {
                        if (runQuads > 0u) {
                            emitCommand(region, runQuads, runStart, slot);
                            runQuads = 0u;
                        }
                        cursor += quads;
                        continue;
                    }
                    if (!canSplit || quads < 64u) {
                        if (runQuads == 0u) runStart = cursor;
                        runQuads += quads;
                        cursor += quads;
                        continue;
                    }
                    uint faceEnd = cursor + quads;
                    uint cur = cursor;
                    while (cur < faceEnd) {
                        uint clusterIdx = cur >> 6u;
                        uint clusterEnd = min(faceEnd, (clusterIdx + 1u) << 6u);
                        uint span = clusterEnd - cur;
                        uint cb = clusterBounds[clusterIdx];
                        bool visible = true;
                        if ((cb & 0x40000000u) != 0u) {
                            // #1748 S1 census: counts[13] = valid-bounds clusters the
                            // frustum/Hi-Z test was applied to, counts[14] = of those,
                            // the ones judged invisible. The culled/tested ratio is the
                            // yield the pre-registered S1 gate threshold is set from.
                            atomicAdd(counts[13], 1u);
                            vec3 cMn = vec3(float(cb & 31u), float((cb >> 5u) & 31u), float((cb >> 10u) & 31u)) - pad;
                            vec3 cMx = vec3(float((cb >> 15u) & 31u), float((cb >> 20u) & 31u), float((cb >> 25u) & 31u)) + pad;
                            if (!fullInside && !frustumVisible(secOrigin + cMn, secOrigin + cMx)) {
                                visible = false;
                            } else if (hizActive && !hiZVisible(prevOrigin + cMn, prevOrigin + cMx)) {
                                visible = false;
                            }
                            if (!visible) {
                                atomicAdd(counts[14], 1u);
                            }
                        }
                        if (visible) {
                            if (runQuads == 0u) runStart = cur;
                            runQuads += span;
                        } else if (runQuads > 0u) {
                            emitCommand(region, runQuads, runStart, slot);
                            runQuads = 0u;
                        }
                        cur = clusterEnd;
                    }
                    cursor = faceEnd;
                }
                emitCommand(region, runQuads, runStart, slot);
            }
            void main() {
                uint slot = gl_GlobalInvocationID.x;
                if (slot >= pc.sectionCount) return;
            """ + (twoStage ? TWO_STAGE_REMAP_MAIN_GLSL : (regions ? REGION_PRETEST_MAIN_GLSL : "")) + """
                if ((visMask[slot >> 5u] & (1u << (slot & 31u))) == 0u) return;
                SectionDesc d = descs[slot];
                if ((d.axisCount | d.generalCount) == 0u) return;
                vec3 secOrigin = relativeSectionOrigin(d.section, pc.cameraSection, pc.cameraFrac.xyz);
                vec2 yb = sectionYBounds(d.flags);
                vec3 mn = vec3(secOrigin.x, secOrigin.y + yb.x, secOrigin.z);
                vec3 mx = vec3(secOrigin.x + 16.0, secOrigin.y + yb.y, secOrigin.z + 16.0);
                if (!frustumVisible(mn, mx)) return;
                if (hiz.fogCull.y == 1.0 && hiz.fogCull.x > 0.0) {
                    vec3 closest = clamp(vec3(0.0), mn, mx);
                    float minFogDist = (hiz.fogCull.z == 1.0)
                            ? max(length(closest.xz), abs(closest.y))
                            : length(closest);
                    if (minFogDist >= hiz.fogCull.x + 1.0) return;
                }
                bool fullInside = frustumCompletelyInside(mn, mx);
                bool hizActive = hiz.prevCamSection.w != 0;
                mn = secOrigin;
                vec3 prevOrigin = relativeSectionOrigin(d.section, hiz.prevCamSection.xyz, hiz.prevCamFracAndHiZ.xyz);
                if (!hiZVisible(vec3(prevOrigin.x, prevOrigin.y + yb.x, prevOrigin.z),
                                vec3(prevOrigin.x + 16.0, prevOrigin.y + yb.y, prevOrigin.z + 16.0))) {
                    // Clear only when frustum-visible AND Hi-Z-occluded (buffer pre-filled with ~0u).
                    atomicAnd(visibleBits[slot >> 5u], ~(1u << (slot & 31u)));
                    return;
                }
                atomicAdd(counts[6], 1u);
                // Front-to-back distance-ring bucketing for SOLID axis (regions 0=near, 4=mid, 5=far)
                // so Early-Z rejects occluded far sections behind foreground terrain.
                vec3 center = secOrigin + 8.0;
                float dist2 = dot(center, center);
                uint solidAxisRegion = dist2 < 1024.0 ? 0u : (dist2 < 4096.0 ? 4u : 5u);
                // comp-c1-rings: the same front-to-back ring split for CUTOUT
                // (axis regions 2 = near, 8 = mid, 9 = far; general regions
                // 3 = near, 10 = far). CUTOUT's alpha-test discard kills
                // Early-Z inside the layer, so unringed CUTOUT pays the atlas
                // fetch for every overlapping foliage layer; drawn near-first,
                // the foreground leaves and the SOLID depth in front of them
                // reject the far rings' fragments before the fetch. The
                // boundaries mirror SOLID's (32 / 64 blocks axis, 48 blocks
                // general) but are separate constants so CUTOUT tunes
                // independently of SOLID.
                const float CUTOUT_RING_AXIS_MID_DIST2 = 576.0;
                const float CUTOUT_RING_AXIS_FAR_DIST2 = 2304.0;
                const float CUTOUT_RING_AXIS_DISTANT_DIST2 = 9216.0;
                const float CUTOUT_RING_GENERAL_FAR_DIST2 = 576.0;
                const float CUTOUT_RING_GENERAL_DISTANT_DIST2 = 4096.0;
                // Cutout always keeps alpha-test discard at every distance (C4 opaque
                // routing caused black alpha=0 cutout artifacts and mismatched stream sets).
                // Regions 11 and 12 extend CUTOUT's front-to-back depth bucketing across
                // high render distances (RD=12+) while keeping the CUTOUT program bound.
                uint cutoutAxisRegion = dist2 < CUTOUT_RING_AXIS_MID_DIST2 ? 2u
                        : (dist2 < CUTOUT_RING_AXIS_FAR_DIST2 ? 8u
                        : (dist2 < CUTOUT_RING_AXIS_DISTANT_DIST2 ? 9u : 11u));
                // Translucent draws use the CPU back-to-front order.
                for (uint layer = 0u; layer < 2u; layer++) {
                    uint range = slot * 12u + layer * 4u;
                    uint axisBase = (uint(d.axisOffset) >> 4u) + ranges[range];
                    uint axisCount = ranges[range + 1u];
                    if (axisCount > 0u) {
                        // A-9 (SOLID) extended by q-facet-v040-0193 (CUTOUT): both
                        // layers' axis streams drop the direction buckets facing
                        // away from the camera, as the CPU path does; both layers'
                        // axis programs render with back-face culling, so a dropped
                        // bucket is vertex work the rasterizer would discard anyway.
                        uint axisRegion = layer == 0u ? solidAxisRegion : cutoutAxisRegion;
                        emitAxisRuns(axisRegion, slot, axisBase, faceKeepMask(mn), layer * 6u,
                                secOrigin, prevOrigin, fullInside, hizActive, layer == 0u ? 0.05 : 0.5);
                    }
                    uint genRegion = (layer == 0u && dist2 >= 2304.0) ? 7u
                            : (layer == 1u && dist2 >= CUTOUT_RING_GENERAL_DISTANT_DIST2) ? 12u
                            : (layer == 1u && dist2 >= CUTOUT_RING_GENERAL_FAR_DIST2) ? 10u
                            : (layer * 2u + 1u);
                    emitCommand(genRegion, ranges[range + 3u],
                            (uint(d.generalOffset) / 84u) + ranges[range + 2u], slot);
                }
            }
            """;
    }

    /**
     * Batch AABB Hi-Z occlusion test for Lane 2 entities and block entities (Everything Culling,
     * ledger R-173): tests up to {@link OcclusionCullManager#MAX_OCCLUSION_BOXES} velocity-padded
     * AABBs against the same previous-frame Hi-Z pyramid in one compute dispatch.
     */
    public static final String OCCLUSION_BOX_COMPUTE = "#version 450\n"
            + """
            layout(local_size_x = 64) in;
            layout(set = 0, binding = 0) uniform sampler2D hiZ;
            layout(std140, set = 0, binding = 1) uniform HiZCullParams {
                mat4 prevViewProj;
                ivec4 prevCamSection;
                vec4 prevCamFracAndHiZ;
                vec4 hiZDimensions;
                vec4 fogCull;
            } hiz;
            layout(std430, set = 0, binding = 2) readonly buffer BoxQueries { vec4 boxes[]; };
            layout(std430, set = 0, binding = 3) buffer BoxVisibleBits { uint boxVisibleBits[]; };
            layout(push_constant) uniform BoxCullPush {
                uint boxCount;
            } pc;
            """ + HIZ_VISIBILITY_GLSL + """
            void main() {
                uint idx = gl_GlobalInvocationID.x;
                if (idx >= pc.boxCount) return;
                vec3 mn = boxes[idx * 2u].xyz;
                vec3 mx = boxes[idx * 2u + 1u].xyz;
                if (hiZVisible(mn, mx)) {
                    atomicOr(boxVisibleBits[idx >> 5u], 1u << (idx & 31u));
                }
            }
            """;

    /**
     * Shadow-view GPU compute cull: the one unified, mode-free predicate
     * (design ruling q-facet-v040-0119) - the {@code shadowDistanceRenderMul}
     * distance gate, the safe-zone OR bypass, the shadow frustum's trivial
     * reject, and the light-direction-swept main frustum, on every frame.
     */
    public static final String SHADOW_CULL_COMPUTE = shadowCullCompute(false);

    /**
     * PR-4 variant of {@link #SHADOW_CULL_COMPUTE} (probe {@code facet.terrain.logicalRegions}):
     * adds the region record table (binding 7) and the region pre-test at the head of
     * {@code main}. The base string above is assembled by the same builder with the region
     * pieces omitted, so the probe-off program is byte-identical to the historical shader.
     */
    public static final String SHADOW_CULL_COMPUTE_REGIONS = shadowCullCompute(true);

    /** The region record table binding of the shadow cull variant (see RegionSlotAllocator). */
    private static final String REGION_RECORDS_SHADOW_GLSL = """
            layout(std430, set = 0, binding = 7) readonly buffer RegionRecords { uvec4 regionRecords[]; };
            """;

    /** The shadow cull's region pre-test, inserted at the head of {@code main} in the variant. */
    private static final String REGION_PRETEST_SHADOW_GLSL = """
                {
                    // PR-4 coarse tier: sufficient conditions of the unified
                    // predicate below, evaluated once per region box instead of
                    // per section. A region is dropped only when every member
                    // section provably fails the same predicate: the distance
                    // gate (nearest member centre past the gate), or - with no
                    // member reachable by the safe zone - the shadow frustum or
                    // the swept main frustum rejecting the whole region box
                    // (expanded by 1.0 against float rounding). Anything else
                    // falls through to the per-section predicate unchanged.
                    uvec4 regionRec = regionRecords[slot >> 8u];
                    if (regionRec.w != 0u) {
                        ivec3 rSec = ivec3(regionRec.xyz);
                        vec3 sMn = relativeSectionOrigin(rSec, u.shadowCamSection.xyz, u.shadowCamFrac.xyz);
                        vec3 sMx = sMn + vec3(128.0, 64.0, 128.0);
                        vec3 mMn = relativeSectionOrigin(rSec, u.mainCamSection.xyz, u.mainCamFrac.xyz);
                        vec3 mMx = mMn + vec3(128.0, 64.0, 128.0);
                        bool regionOut = false;
                        // The distance gate measures from the main camera
                        // (shadowDistanceRenderMul), not the retreated
                        // shadow camera.
                        if (u.shadowCamFrac.w >= 0.0) {
                            vec3 dv = max(vec3(0.0), max(mMn + 8.0, -(mMx - 8.0)));
                            regionOut = dot(dv, dv) > u.shadowCamFrac.w;
                        }
                        if (!regionOut) {
                            bool regionKeep = false;
                            if (u.mainCamFrac.w > 0.0) {
                                vec3 dv = max(vec3(0.0), max(mMn, -mMx));
                                regionKeep = dot(dv, dv) <= u.mainCamFrac.w;
                            }
                            if (!regionKeep) {
                                regionOut = !planesVisible(sMn - 1.0, sMx + 1.0, u.shadowPlanes)
                                        || !planesVisible(mMn - 1.0, mMx + 1.0, u.sweptMainPlanes)
                                        || !silhouetteVisible(mMn - 1.0, mMx + 1.0);
                            }
                        }
                        if (regionOut) return;
                    }
                }
            """;

    private static String shadowCullCompute(boolean regions) {
        return "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + """
            layout(local_size_x = 64) in;
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            layout(std430, set = 0, binding = 1) writeonly buffer Commands { uint commands[]; };
            layout(std430, set = 0, binding = 2) buffer Counters { uint counts[8]; };
            layout(std140, set = 0, binding = 3) uniform ShadowCullParams {
                vec4 shadowPlanes[6];
                vec4 sweptMainPlanes[6];
                ivec4 shadowCamSection;
                vec4 shadowCamFrac;
                ivec4 mainCamSection;
                vec4 mainCamFrac;
                vec4 silhouettePlanes[8];
            } u;
            layout(std430, set = 0, binding = 4) readonly buffer Ranges { uint ranges[]; };
            layout(std430, set = 0, binding = 5) readonly buffer FaceCounts { uint faceCounts[]; };
            layout(std430, set = 0, binding = 6) readonly buffer ShadowVisMask { uint shadowVisMask[]; };
            """ + (regions ? REGION_RECORDS_SHADOW_GLSL : "")
            + "            layout(std430, set = 0, binding = " + (regions ? 8 : 7)
            + ") readonly buffer ClusterBounds { uint clusterBounds[]; };\n" + """
            layout(push_constant) uniform ShadowCullPush {
                uint sectionCount;
                uint regionStride;
                uint faceKeepMask;
                uint reserved;
            } pc;
            bool planesVisible(vec3 mn, vec3 mx, vec4 planes[6]) {
                for (int i = 0; i < 6; i++) {
                    vec3 p = vec3(planes[i].x >= 0.0 ? mx.x : mn.x,
                                  planes[i].y >= 0.0 ? mx.y : mn.y,
                                  planes[i].z >= 0.0 ? mx.z : mn.z);
                    if (dot(planes[i].xyz, p) + planes[i].w < 0.0) return false;
                }
                return true;
            }
            bool planesCompletelyInside(vec3 mn, vec3 mx, vec4 planes[6]) {
                for (int i = 0; i < 6; i++) {
                    vec3 n = vec3(planes[i].x >= 0.0 ? mn.x : mx.x,
                                  planes[i].y >= 0.0 ? mn.y : mx.y,
                                  planes[i].z >= 0.0 ? mn.z : mx.z);
                    if (dot(planes[i].xyz, n) + planes[i].w < 0.0) return false;
                }
                return true;
            }
            bool silhouetteVisible(vec3 mn, vec3 mx) {
                int count = u.mainCamSection.w;
                for (int i = 0; i < count; i++) {
                    vec4 pl = u.silhouettePlanes[i];
                    vec3 p = vec3(pl.x >= 0.0 ? mx.x : mn.x,
                                  pl.y >= 0.0 ? mx.y : mn.y,
                                  pl.z >= 0.0 ? mx.z : mn.z);
                    if (dot(pl.xyz, p) + pl.w < 0.0) return false;
                }
                return true;
            }
            bool silhouetteCompletelyInside(vec3 mn, vec3 mx) {
                int count = u.mainCamSection.w;
                for (int i = 0; i < count; i++) {
                    vec4 pl = u.silhouettePlanes[i];
                    vec3 n = vec3(pl.x >= 0.0 ? mn.x : mx.x,
                                  pl.y >= 0.0 ? mn.y : mx.y,
                                  pl.z >= 0.0 ? mn.z : mx.z);
                    if (dot(pl.xyz, n) + pl.w < 0.0) return false;
                }
                return true;
            }
            void emitCommand(uint region, uint quadCount, uint firstQuad, uint slot) {
                if (quadCount == 0u) return;
                atomicAdd(counts[7], quadCount);
                uint index = atomicAdd(counts[region], 1u);
                // Both axis regions can emit three runs per section; the general
                // regions have one slot per section. Region bases in regionStride
                // units: 0, 3, 4, 7 - the layout the main cull and
                // Lane1TerrainFrontend's drawPass lay out identically.
                uint regionBase = region == 0u ? 0u
                        : region == 1u ? 3u * pc.regionStride
                        : region == 2u ? 4u * pc.regionStride
                        : 7u * pc.regionStride;
                uint base = (regionBase + index) * 5u;
                commands[base + 0u] = quadCount * 6u;
                commands[base + 1u] = 1u;
                commands[base + 2u] = 0u;
                commands[base + 3u] = firstQuad * 4u;
                commands[base + 4u] = slot;
            }
            void emitAxisRuns(uint region, uint slot, uint axisBase, uint faceBase,
                              vec3 sOrigin, vec3 mOrigin,
                              bool shadowInside, bool sweptInside, bool silInside, float pad) {
                uint cursor = axisBase;
                uint runStart = axisBase;
                uint runQuads = 0u;
                if (shadowInside && sweptInside && silInside) {
                    for (uint face = 0u; face < 6u; face++) {
                        uint quads = faceCounts[slot * 12u + faceBase + face];
                        if (quads == 0u) continue;
                        if ((pc.faceKeepMask & (1u << face)) != 0u) {
                            if (runQuads == 0u) runStart = cursor;
                            runQuads += quads;
                        } else if (runQuads > 0u) {
                            emitCommand(region, runQuads, runStart, slot);
                            runQuads = 0u;
                        }
                        cursor += quads;
                    }
                    emitCommand(region, runQuads, runStart, slot);
                    return;
                }
                // Wave 13: 64-quad cluster shadow frustum + swept main frustum + silhouette culling
                // with coalesced indirect emission and headroom guard (never overflow regionStride * 3).
                bool canSplit = counts[region] + 4096u < 3u * pc.regionStride;
                for (uint face = 0u; face < 6u; face++) {
                    uint quads = faceCounts[slot * 12u + faceBase + face];
                    if (quads == 0u) continue;
                    if ((pc.faceKeepMask & (1u << face)) == 0u) {
                        if (runQuads > 0u) {
                            emitCommand(region, runQuads, runStart, slot);
                            runQuads = 0u;
                        }
                        cursor += quads;
                        continue;
                    }
                    if (!canSplit || quads < 64u) {
                        if (runQuads == 0u) runStart = cursor;
                        runQuads += quads;
                        cursor += quads;
                        continue;
                    }
                    uint faceEnd = cursor + quads;
                    uint cur = cursor;
                    while (cur < faceEnd) {
                        uint clusterIdx = cur >> 6u;
                        uint clusterEnd = min(faceEnd, (clusterIdx + 1u) << 6u);
                        uint span = clusterEnd - cur;
                        uint cb = clusterBounds[clusterIdx];
                        bool visible = true;
                        if ((cb & 0x40000000u) != 0u) {
                            vec3 cMn = vec3(float(cb & 31u), float((cb >> 5u) & 31u), float((cb >> 10u) & 31u)) - pad;
                            vec3 cMx = vec3(float((cb >> 15u) & 31u), float((cb >> 20u) & 31u), float((cb >> 25u) & 31u)) + pad;
                            if (!shadowInside && !planesVisible(sOrigin + cMn, sOrigin + cMx, u.shadowPlanes)) {
                                visible = false;
                            } else if (!sweptInside && !planesVisible(mOrigin + cMn, mOrigin + cMx, u.sweptMainPlanes)) {
                                visible = false;
                            } else if (!silInside && !silhouetteVisible(mOrigin + cMn, mOrigin + cMx)) {
                                visible = false;
                            }
                        }
                        if (visible) {
                            if (runQuads == 0u) runStart = cur;
                            runQuads += span;
                        } else if (runQuads > 0u) {
                            emitCommand(region, runQuads, runStart, slot);
                            runQuads = 0u;
                        }
                        cur = clusterEnd;
                    }
                    cursor = faceEnd;
                }
                emitCommand(region, runQuads, runStart, slot);
            }
            void main() {
                uint slot = gl_GlobalInvocationID.x;
                if (slot >= pc.sectionCount) return;
            """ + (regions ? REGION_PRETEST_SHADOW_GLSL : "") + """
                if ((shadowVisMask[slot >> 5u] & (1u << (slot & 31u))) == 0u) return;
                SectionDesc d = descs[slot];
                if ((d.axisCount | d.generalCount) == 0u) return;
                vec3 sOrigin = relativeSectionOrigin(d.section, u.shadowCamSection.xyz, u.shadowCamFrac.xyz);
                vec2 yb = sectionYBounds(d.flags);
                vec3 mn = vec3(sOrigin.x, sOrigin.y + yb.x, sOrigin.z);
                vec3 mx = vec3(sOrigin.x + 16.0, sOrigin.y + yb.y, sOrigin.z + 16.0);
                vec3 mOrigin = relativeSectionOrigin(d.section, u.mainCamSection.xyz, u.mainCamFrac.xyz);
                // The distance gate measures from the main camera
                // (shadowDistanceRenderMul), not the retreated shadow camera.
                if (u.shadowCamFrac.w >= 0.0) {
                    vec3 center = mOrigin + 8.0;
                    if (dot(center, center) > u.shadowCamFrac.w) return;
                }
                vec3 mMin = vec3(mOrigin.x, mOrigin.y + yb.x, mOrigin.z);
                vec3 mMax = vec3(mOrigin.x + 16.0, mOrigin.y + yb.y, mOrigin.z + 16.0);
                bool keep = false;
                if (u.mainCamFrac.w > 0.0) {
                    vec3 dv = max(vec3(0.0), max(mMin, -mMax));
                    keep = dot(dv, dv) <= u.mainCamFrac.w;
                }
                bool shadowInside = true;
                bool sweptInside = true;
                bool silInside = true;
                if (!keep) {
                    if (!planesVisible(mn, mx, u.shadowPlanes)) return;
                    if (!planesVisible(mMin, mMax, u.sweptMainPlanes)) return;
                    if (!silhouetteVisible(mMin, mMax)) return;
                    shadowInside = planesCompletelyInside(mn, mx, u.shadowPlanes);
                    sweptInside = planesCompletelyInside(mMin, mMax, u.sweptMainPlanes);
                    silInside = silhouetteCompletelyInside(mMin, mMax);
                }
                atomicAdd(counts[6], 1u);
                // Translucent draws use the CPU back-to-front order.
                for (uint layer = 0u; layer < 2u; layer++) {
                    uint range = slot * 12u + layer * 4u;
                    uint axisBase = (uint(d.axisOffset) >> 4u) + ranges[range];
                    uint axisCount = ranges[range + 1u];
                    if (axisCount > 0u) {
                        emitAxisRuns(layer * 2u, slot, axisBase, layer * 6u,
                                sOrigin, mOrigin, shadowInside, sweptInside, silInside,
                                layer == 0u ? 0.05 : 0.5);
                    }
                    emitCommand(layer * 2u + 1u, ranges[range + 3u],
                            (uint(d.generalOffset) / 84u) + ranges[range + 2u], slot);
                }
            }
            """;
    }

    /** Full-resolution depth seed followed by MAX reduction for each mip. */
    public static final String HIZ_COMPUTE = "#version 450\n" + """
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(set = 0, binding = 0) uniform sampler2D sourceDepth;
            layout(r32f, set = 0, binding = 1) writeonly uniform image2D targetLevel;
            layout(push_constant) uniform HiZPush { int level; } pc;
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                ivec2 size = imageSize(targetLevel);
                if (any(greaterThanEqual(p, size))) return;
                int sourceLevel = max(0, pc.level - 1);
                ivec2 sourceSize = textureSize(sourceDepth, sourceLevel);
                ivec2 lo = p * sourceSize / size;
                ivec2 hi = (p + 1) * sourceSize / size;
                // Include the final row/column when a source dimension is odd.
                float d = 0.0;
                for (int y = lo.y; y < hi.y; y++) {
                    for (int x = lo.x; x < hi.x; x++) {
                        d = max(d, texelFetch(sourceDepth, ivec2(x, y), sourceLevel).r);
                    }
                }
                imageStore(targetLevel, p, vec4(d));
            }
            """;

    /**
     * Multi-mip shared-memory Hi-Z Single-Pass Downsampler (SPD): computes 4 consecutive mip
     * levels (mip 0..3) in one 16x16 compute dispatch using on-chip LDS reduction, cutting
     * the 4 largest dispatches and 3 full-resolution Vulkan barriers down to 1 dispatch + 1
     * barrier on standard resolutions where width and height are divisible by 8.
     */
    public static final String HIZ_SPD_COMPUTE = "#version 450\n"
            + """
            layout(local_size_x = 16, local_size_y = 16) in;
            layout(set = 0, binding = 0) uniform sampler2D sourceDepth;
            layout(r32f, set = 0, binding = 1) writeonly uniform image2D outMip0;
            layout(r32f, set = 0, binding = 2) writeonly uniform image2D outMip1;
            layout(r32f, set = 0, binding = 3) writeonly uniform image2D outMip2;
            layout(r32f, set = 0, binding = 4) writeonly uniform image2D outMip3;
            layout(push_constant) uniform HiZSpdPush {
                int srcWidth;
                int srcHeight;
                int mipCount;
            } pc;
            shared float s_d[16][16];
            void main() {
                uvec2 lid = gl_LocalInvocationID.xy;
                ivec2 p0 = ivec2(gl_GlobalInvocationID.xy);
                int w0 = max(1, pc.srcWidth >> 1);
                int h0 = max(1, pc.srcHeight >> 1);
                float d0 = 0.0;
                if (p0.x < w0 && p0.y < h0) {
                    ivec2 lo = p0 * 2;
                    ivec2 lo1 = min(lo + ivec2(1), ivec2(pc.srcWidth - 1, pc.srcHeight - 1));
                    float a = texelFetch(sourceDepth, lo, 0).r;
                    float b = texelFetch(sourceDepth, ivec2(lo1.x, lo.y), 0).r;
                    float c = texelFetch(sourceDepth, ivec2(lo.x, lo1.y), 0).r;
                    float d = texelFetch(sourceDepth, lo1, 0).r;
                    d0 = max(max(a, b), max(c, d));
                    bool oddX = (pc.srcWidth & 1) != 0 && pc.srcWidth > 1 && p0.x + 1 == w0;
                    bool oddY = (pc.srcHeight & 1) != 0 && pc.srcHeight > 1 && p0.y + 1 == h0;
                    if (oddX) {
                        d0 = max(d0, max(texelFetch(sourceDepth, ivec2(lo.x + 2, lo.y), 0).r,
                                         texelFetch(sourceDepth, ivec2(lo.x + 2, lo1.y), 0).r));
                    }
                    if (oddY) {
                        d0 = max(d0, max(texelFetch(sourceDepth, ivec2(lo.x, lo.y + 2), 0).r,
                                         texelFetch(sourceDepth, ivec2(lo1.x, lo.y + 2), 0).r));
                        if (oddX) {
                            d0 = max(d0, texelFetch(sourceDepth, lo + ivec2(2, 2), 0).r);
                        }
                    }
                    imageStore(outMip0, p0, vec4(d0));
                }
                s_d[lid.y][lid.x] = d0;
                barrier();
                int w1 = max(1, w0 >> 1);
                int h1 = max(1, h0 >> 1);
                if (pc.mipCount > 1 && (lid.x & 1u) == 0u && (lid.y & 1u) == 0u) {
                    float d1 = max(max(s_d[lid.y][lid.x], s_d[lid.y][lid.x + 1u]),
                                   max(s_d[lid.y + 1u][lid.x], s_d[lid.y + 1u][lid.x + 1u]));
                    ivec2 p1 = p0 >> 1;
                    if (p1.x < w1 && p1.y < h1) {
                        imageStore(outMip1, p1, vec4(d1));
                    }
                    s_d[lid.y][lid.x] = d1;
                }
                barrier();
                int w2 = max(1, w1 >> 1);
                int h2 = max(1, h1 >> 1);
                if (pc.mipCount > 2 && (lid.x & 3u) == 0u && (lid.y & 3u) == 0u) {
                    float d2 = max(max(s_d[lid.y][lid.x], s_d[lid.y][lid.x + 2u]),
                                   max(s_d[lid.y + 2u][lid.x], s_d[lid.y + 2u][lid.x + 2u]));
                    ivec2 p2 = p0 >> 2;
                    if (p2.x < w2 && p2.y < h2) {
                        imageStore(outMip2, p2, vec4(d2));
                    }
                    s_d[lid.y][lid.x] = d2;
                }
                barrier();
                int w3 = max(1, w2 >> 1);
                int h3 = max(1, h2 >> 1);
                if (pc.mipCount > 3 && (lid.x & 7u) == 0u && (lid.y & 7u) == 0u) {
                    float d3 = max(max(s_d[lid.y][lid.x], s_d[lid.y][lid.x + 4u]),
                                   max(s_d[lid.y + 4u][lid.x], s_d[lid.y + 4u][lid.x + 4u]));
                    ivec2 p3 = p0 >> 3;
                    if (p3.x < w3 && p3.y < h3) {
                        imageStore(outMip3, p3, vec4(d3));
                    }
                }
            }
            """;

    /**
     * The Hi-Z chain's continuation Single-Pass Downsampler (C-2b): one dispatch
     * reduces the four levels below {@code sourceLevel} out of a single-level view of
     * the pyramid into four more levels through the same on-chip LDS reduction the
     * first SPD pass uses, so the deep tail of the chain costs 1-2 dispatches and a
     * barrier per four levels instead of one barriered dispatch per level.
     */
    public static final String HIZ_SPD_CONTINUE = "#version 450\n"
            + """
            layout(local_size_x = 16, local_size_y = 16) in;
            layout(set = 0, binding = 0) uniform sampler2D sourceLevel;
            layout(r32f, set = 0, binding = 1) writeonly uniform image2D outMip0;
            layout(r32f, set = 0, binding = 2) writeonly uniform image2D outMip1;
            layout(r32f, set = 0, binding = 3) writeonly uniform image2D outMip2;
            layout(r32f, set = 0, binding = 4) writeonly uniform image2D outMip3;
            layout(push_constant) uniform HiZSpdContinuePush {
                int srcWidth;
                int srcHeight;
                int mipCount;
            } pc;
            shared float s_d[16][16];
            void main() {
                uvec2 lid = gl_LocalInvocationID.xy;
                ivec2 p0 = ivec2(gl_GlobalInvocationID.xy);
                int w0 = max(1, pc.srcWidth >> 1);
                int h0 = max(1, pc.srcHeight >> 1);
                float d0 = 0.0;
                if (p0.x < w0 && p0.y < h0) {
                    ivec2 lo = p0 * 2;
                    ivec2 lo1 = min(lo + ivec2(1), ivec2(pc.srcWidth - 1, pc.srcHeight - 1));
                    float a = texelFetch(sourceLevel, lo, 0).r;
                    float b = texelFetch(sourceLevel, ivec2(lo1.x, lo.y), 0).r;
                    float c = texelFetch(sourceLevel, ivec2(lo.x, lo1.y), 0).r;
                    float d = texelFetch(sourceLevel, lo1, 0).r;
                    d0 = max(max(a, b), max(c, d));
                    bool oddX = (pc.srcWidth & 1) != 0 && pc.srcWidth > 1 && p0.x + 1 == w0;
                    bool oddY = (pc.srcHeight & 1) != 0 && pc.srcHeight > 1 && p0.y + 1 == h0;
                    if (oddX) {
                        d0 = max(d0, max(texelFetch(sourceLevel, ivec2(lo.x + 2, lo.y), 0).r,
                                         texelFetch(sourceLevel, ivec2(lo.x + 2, lo1.y), 0).r));
                    }
                    if (oddY) {
                        d0 = max(d0, max(texelFetch(sourceLevel, ivec2(lo.x, lo.y + 2), 0).r,
                                         texelFetch(sourceLevel, ivec2(lo1.x, lo.y + 2), 0).r));
                        if (oddX) {
                            d0 = max(d0, texelFetch(sourceLevel, lo + ivec2(2, 2), 0).r);
                        }
                    }
                    imageStore(outMip0, p0, vec4(d0));
                }
                s_d[lid.y][lid.x] = d0;
                barrier();
                int w1 = max(1, w0 >> 1);
                int h1 = max(1, h0 >> 1);
                if (pc.mipCount > 1 && (lid.x & 1u) == 0u && (lid.y & 1u) == 0u) {
                    float d1 = max(max(s_d[lid.y][lid.x], s_d[lid.y][lid.x + 1u]),
                                   max(s_d[lid.y + 1u][lid.x], s_d[lid.y + 1u][lid.x + 1u]));
                    ivec2 p1 = p0 >> 1;
                    if (p1.x < w1 && p1.y < h1) {
                        imageStore(outMip1, p1, vec4(d1));
                    }
                    s_d[lid.y][lid.x] = d1;
                }
                barrier();
                int w2 = max(1, w1 >> 1);
                int h2 = max(1, h1 >> 1);
                if (pc.mipCount > 2 && (lid.x & 3u) == 0u && (lid.y & 3u) == 0u) {
                    float d2 = max(max(s_d[lid.y][lid.x], s_d[lid.y][lid.x + 2u]),
                                   max(s_d[lid.y + 2u][lid.x], s_d[lid.y + 2u][lid.x + 2u]));
                    ivec2 p2 = p0 >> 2;
                    if (p2.x < w2 && p2.y < h2) {
                        imageStore(outMip2, p2, vec4(d2));
                    }
                    s_d[lid.y][lid.x] = d2;
                }
                barrier();
                int w3 = max(1, w2 >> 1);
                int h3 = max(1, h2 >> 1);
                if (pc.mipCount > 3 && (lid.x & 7u) == 0u && (lid.y & 7u) == 0u) {
                    float d3 = max(max(s_d[lid.y][lid.x], s_d[lid.y][lid.x + 4u]),
                                   max(s_d[lid.y + 4u][lid.x], s_d[lid.y + 4u][lid.x + 4u]));
                    ivec2 p3 = p0 >> 3;
                    if (p3.x < w3 && p3.y < h3) {
                        imageStore(outMip3, p3, vec4(d3));
                    }
                }
            }
            """;

    /**
     * The light grid, light map table and draw push block, shared by the built-in terrain vertex
     * stages and the fragment stages that light merged faces.
     */
    private static final String LIGHT_GRID = """
            struct LightRecord {
                vec3 position;
                float radius;
                vec3 color;
                float intensity;
            };
            layout(std430, set = 0, binding = 4) readonly buffer LightUbo { LightRecord lights[]; };
            layout(std430, set = 0, binding = 5) readonly buffer ClusterMasks { uint64_t masks[]; };
            // C3-LUT: the 16x16 light map republished as a 256-entry uniform LUT.
            // The vertex stage used to textureLod() the mirrored light map once
            // per corner, putting a TEX-unit fetch on the vertex path of every
            // terrain draw. The map's value at a corner is a pure function of the
            // two packed light sums the corner-light column already carries, so
            // the CPU republishes the owner array's 256 texels into this block
            // whenever they change (Lane1TerrainFrontend.refreshLightLut) and the
            // vertex stage reads them back through sampleLightMap below, which
            // reproduces the retired sampler's exact bilinear weights. Binding 7
            // stays in the set layout for the fragment stages' declarations; no
            // stage samples it on the built-in path any more.
            layout(set = 0, binding = 11) uniform LightLutBlock { vec4 lightLut[256]; };
            vec3 sampleLightMap(vec2 sums) {
                vec2 p = sums * 0.25;
                vec2 base = floor(p);
                vec2 frac = p - base;
                ivec2 i0 = ivec2(base);
                ivec2 i1 = min(i0 + 1, ivec2(15));
                int r0 = i0.y << 4;
                int r1 = i1.y << 4;
                vec3 c00 = lightLut[r0 + i0.x].rgb;
                vec3 c10 = lightLut[r0 + i1.x].rgb;
                vec3 c01 = lightLut[r1 + i0.x].rgb;
                vec3 c11 = lightLut[r1 + i1.x].rgb;
                return mix(mix(c00, c10, frac.x), mix(c01, c11, frac.x), frac.y);
            }
            layout(push_constant) uniform DrawPush {
                mat4 viewProj;
                ivec4 cameraSection;
                ivec4 gridOriginSection;
                int lightCount;
                float pushPad1;
                int textureCellCount;
                int pushPad2;
                vec4 cameraFrac;
            } pc;
            // The cluster mask of one grid cell: the lights that reach it, one bit each.
            uint64_t lightMaskAt(ivec3 cell) {
                if (any(lessThan(cell, ivec3(0))) || cell.x >= 16 || cell.y >= 8 || cell.z >= 16) return 0ul;
                return masks[(cell.y * 16 + cell.z) * 16 + cell.x];
            }
            uint64_t vertexLightMask(ivec3 section, vec3 local) {
                if (pc.lightCount <= 0) return 0ul;
                return lightMaskAt((section - pc.gridOriginSection.xyz) + ivec3(floor(local * 0.0625)));
            }
            // The mask of the cell holding a camera-relative point. A cell's mask names every light
            // that reaches any point of the closed cell, so a point on a shared face may take either.
            uint64_t pointLightMask(vec3 relativePos) {
                if (pc.lightCount <= 0) return 0ul;
                ivec3 cell = pc.cameraSection.xyz + ivec3(floor((relativePos + pc.cameraFrac.xyz) * 0.0625))
                        - pc.gridOriginSection.xyz;
                return lightMaskAt(cell);
            }
            // V2-5 dynamic lights at one point. A record with a negative red channel is a
            // Minecraft light source (a held torch, a burning mob, a dropped glowstone): like a
            // placed torch it raises the block-light level to its level minus the distance, the
            // brightest source winning, so it never adds to light already there and takes the
            // game's own torch colour from the light map. A record whose red channel is below
            // -1.5 is a tinted coloured source (issue #1752, group 4): its brightness follows
            // the same torch rule - its radius is its level, level minus distance, the
            // brightest tinted source winning - and only its colour comes from the source,
            // recovered as (-red - 2, green, blue) and normalised so the level alone sets
            // the brightness; it never adds on top of other tinted sources or daylight the
            // way the added mapping does. Any other record (a mod's coloured light in Added
            // mode) adds its colour with a squared falloff.
            vec3 evaluateLights(uint64_t mask, vec3 relativePos, inout float blockLevel) {
                vec3 sum = vec3(0.0);
                float tintedLevel = 0.0;
                vec3 tintedColor = vec3(0.0);
                while (mask != 0ul) {
                    int bit = int(findLSB(mask));
                    mask &= mask - 1ul;
                    LightRecord light = lights[bit];
                    if (light.radius <= 0.0) continue;
                    float distance = length(light.position - relativePos);
                    if (light.color.r < -1.5) {
                        float candidate = light.radius - distance;
                        if (candidate > tintedLevel) {
                            tintedLevel = candidate;
                            tintedColor = vec3(-light.color.r - 2.0, light.color.g, light.color.b);
                        }
                        continue;
                    }
                    if (light.color.r < 0.0) {
                        blockLevel = max(blockLevel, light.radius - distance);
                        continue;
                    }
                    float attenuation = clamp(1.0 - distance / light.radius, 0.0, 1.0);
                    sum += light.color * (light.intensity * attenuation * attenuation);
                }
                if (tintedLevel > 0.0) {
                    float peak = max(tintedColor.r, max(tintedColor.g, tintedColor.b));
                    if (peak > 0.0) {
                        sum += (tintedColor / peak) * (tintedLevel / 15.0);
                    }
                }
                return sum;
            }
            // The light-map colour for corner light sums (block, sky; each a sum of four 0..15
            // samples), with the dynamic lights of the mask folded in.
            vec3 terrainLight(vec2 sums, uint64_t mask, vec3 relativePos) {
                if (mask == 0ul) return sampleLightMap(sums);
                float blockLevel = sums.x * 0.25;
                vec3 colored = evaluateLights(mask, relativePos, blockLevel);
                sums.x = min(blockLevel, 15.0) * 4.0;
                return sampleLightMap(sums) + colored;
            }
            """;

    /**
     * The fragment side of a merged face's dynamic light: the camera-relative point under a
     * fragment, rebuilt from the face's record words, section and face-local UV by undoing the
     * vertex stage's UV assignment. A merged face spans up to 16 blocks, so a light between its
     * corners must be evaluated here; the vertex stage hands such a face over only while a light
     * reaches its section.
     */
    private static final String MERGED_LIGHT_GLSL = """
            vec3 facet_mergedRelative(uint word0, uint word1, ivec3 section, vec2 localUv) {
                uint axis = (word0 >> 18u) & 3u;
                bool negativeFacing = ((word0 >> 20u) & 1u) != 0u;
                vec2 extent = vec2(float((word1 & 15u) + 1u), float(((word1 >> 6u) & 15u) + 1u));
                vec2 w = localUv / extent;
                // facet_orientUv swaps first, then flips: undo the flips, then the swap.
                uint orientation = facet_unitOrientation(word0, word1);
                if ((orientation & 1u) != 0u) w.x = 1.0 - w.x;
                if ((orientation & 2u) != 0u) w.y = 1.0 - w.y;
                if ((orientation & 4u) != 0u) w = w.yx;
                bool flipU = (axis == 0u && !negativeFacing) || (axis == 2u && negativeFacing);
                bool flipV = (axis != 1u) || negativeFacing;
                vec2 c = vec2(flipU ? 1.0 - w.x : w.x, flipV ? 1.0 - w.y : w.y) * extent;
                vec3 local = vec3(float(word0 & 63u), float((word0 >> 6u) & 63u), float((word0 >> 12u) & 63u));
                if (axis == 0u) { local.z += c.x; local.y += c.y; }
                else if (axis == 1u) { local.x += c.x; local.z += c.y; }
                else { local.x += c.x; local.y += c.y; }
                return relativeSectionOrigin(section, pc.cameraSection.xyz, pc.cameraFrac.xyz) + local;
            }
            """;

    /** Shared draw push layout and light-LUT sampling without dynamic-light SSBOs or int64. */
    private static final String DRAW_LIGHTING_NO_DYNLIGHT = """
            layout(set = 0, binding = 11) uniform LightLutBlock { vec4 lightLut[256]; };
            vec3 sampleLightMap(vec2 sums) {
                vec2 p = sums * 0.25;
                vec2 base = floor(p);
                vec2 frac = p - base;
                ivec2 i0 = ivec2(base);
                ivec2 i1 = min(i0 + 1, ivec2(15));
                int r0 = i0.y << 4;
                int r1 = i1.y << 4;
                vec3 c00 = lightLut[r0 + i0.x].rgb;
                vec3 c10 = lightLut[r0 + i1.x].rgb;
                vec3 c01 = lightLut[r1 + i0.x].rgb;
                vec3 c11 = lightLut[r1 + i1.x].rgb;
                return mix(mix(c00, c10, frac.x), mix(c01, c11, frac.x), frac.y);
            }
            layout(push_constant) uniform DrawPush {
                mat4 viewProj;
                ivec4 cameraSection;
                ivec4 gridOriginSection;
                int lightCount;
                float pushPad1;
                int textureCellCount;
                int pushPad2;
                vec4 cameraFrac;
            } pc;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            float evaluateFogFactor(vec3 relative) {
                if (fog.fogMode == 0) return 0.0;
                float dist = (fog.fogShape == 1)
                        ? max(length(relative.xz), abs(relative.y))
                        : length(relative);
                if (fog.fogMode == 1) {
                    return (dist - fog.fogStart) * fog.invFogRange;
                } else if (fog.fogMode == 2) {
                    return 1.0 - exp(-fog.fogDensity * dist);
                } else {
                    float d = fog.fogDensity * dist;
                    return 1.0 - exp(-d * d);
                }
            }
            """;

    /**
     * Vertex-pulling axis draw specialized for {@code lightCount == 0}: omits {@code int64},
     * dynamic-light SSBOs/loops, and the {@code fragLightSums} varying export.
     */
    public static final String AXIS_VERTEX_NO_DYNLIGHT = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + DRAW_LIGHTING_NO_DYNLIGHT + FaceVariants.GLSL + """
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            layout(std430, set = 0, binding = 1) readonly buffer AxisQuads { uvec4 quads[]; };
            layout(std430, set = 0, binding = 2) readonly buffer AuxColumn { uint auxWords[]; };
            layout(location = 0) flat out vec2 fragCellUv;
            layout(location = 1) out vec4 fragColor;
            layout(location = 2) out float fragFogFactor;
            layout(location = 5) out vec2 fragLocalUv;
            layout(location = 3) flat out uvec2 fragFaceWords;
            layout(location = 6) flat out ivec3 fragSection;
            uint aoScore(uint f) {
                return ((f >> 12u) << 7u) + ((f >> 6u) & 63u) + (f & 63u);
            }
            void main() {
                uint quadIndex = uint(gl_VertexIndex) >> 2u;
                uvec4 q = quads[quadIndex];
                uint cornerIndex = uint(gl_VertexIndex) & 3u;
                vec2 corner = vec2(cornerIndex & 1u, cornerIndex >> 1u);
                SectionDesc d = descs[gl_InstanceIndex];
                vec3 minCorner = vec3(float(q.x & 63u), float((q.x >> 6) & 63u), float((q.x >> 12) & 63u));
                uint axis = (q.x >> 18) & 3u;
                bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                uint localQuad = quadIndex - (uint(d.axisOffset) >> 4u);
                uint lightBase = uint(d.lightBase) + localQuad * 2u;
                uint lw0 = auxWords[lightBase];
                uint lw1 = auxWords[lightBase + 1u];
                uint s0 = aoScore(lw0 & 0xFFFFu);
                uint s1 = aoScore((lw0 >> 16u) & 0xFFFFu);
                uint s2 = aoScore(lw1 & 0xFFFFu);
                uint s3 = aoScore((lw1 >> 16u) & 0xFFFFu);
                bool useDiag03 = (s0 + s3) > (s1 + s2);
                bool mirrorU = negativeFacing == (axis == 2u);
                if (useDiag03 != mirrorU) {
                    corner = vec2(corner.y, 1.0 - corner.x);
                }
                if (negativeFacing == (axis == 2u)) {
                    corner.x = 1.0 - corner.x;
                }
                uint extentU = (q.y & 15u) + 1u;
                uint extentV = ((q.y >> 6) & 15u) + 1u;
                fragFaceWords = q.xy;
                fragSection = d.section;
                vec3 local = minCorner;
                if (axis == 0u) { local.z += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                else if (axis == 1u) { local.x += corner.x * float(extentU); local.z += corner.y * float(extentV); }
                else { local.x += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                vec3 relative = relativeSectionOrigin(d.section, pc.cameraSection.xyz, pc.cameraFrac.xyz) + local;
                gl_Position = pc.viewProj * vec4(relative, 1.0);
                float cellU = float((q.z & 255u) | (((q.x >> 21u) & 15u) << 8u));
                float cellV = float(((q.z >> 8u) & 255u) | (((q.x >> 25u) & 15u) << 8u));
                fragCellUv = vec2(cellU, cellV) * fog.invAtlasCells;
                bool flipU = (axis == 0u && !negativeFacing) || (axis == 2u && negativeFacing);
                bool flipV = (axis != 1u) || negativeFacing;
                vec2 uvCorner = vec2(flipU ? (1.0 - corner.x) : corner.x,
                                     flipV ? (1.0 - corner.y) : corner.y);
                uvCorner = facet_orientUv(facet_unitOrientation(q.x, q.y), uvCorner);
                fragLocalUv = uvCorner * vec2(float(extentU), float(extentV));
                float shade = unpackUnorm4x8(q.z).w;
                float alpha = float(((q.w >> 25) & 127u) | (((q.x >> 29) & 1u) << 7u)) * (1.0 / 255.0);
                vec3 tint = ((q.w & (1u << 24)) != 0u) ? unpackUnorm4x8(q.w).rgb : vec3(1.0);
                uint slot = uint(corner.x) + 2u * uint(corner.y);
                uint lightWord = (slot < 2u) ? lw0 : lw1;
                uint field = (lightWord >> ((slot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float(field >> 12u) * (1.0 / 15.0);
                vec2 lightSums = vec2(float((field >> 6u) & 63u), float(field & 63u));
                fragColor = vec4(tint * shade * aoFactor * sampleLightMap(lightSums), alpha);
                fragFogFactor = evaluateFogFactor(relative);
            }
            """;

    /**
     * No-dynamic-light SOLID axis vertex stage (Wave 24): drops alpha unpacking ({@code vec3 fragColor})
     * and pre-computes final atlas UVs for unmerged non-variant quads so the paired opaque fragment
     * stage skips {@code dFdx/dFdy} and cell-UV math on single-cell faces.
     */
    public static final String AXIS_VERTEX_OPAQUE_NO_DYNLIGHT = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + DRAW_LIGHTING_NO_DYNLIGHT + FaceVariants.GLSL + """
            const uint FACET_MERGED_OR_CLASS_MASK = 0xFDFu;
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            layout(std430, set = 0, binding = 1) readonly buffer AxisQuads { uvec4 quads[]; };
            layout(std430, set = 0, binding = 2) readonly buffer AuxColumn { uint auxWords[]; };
            layout(location = 0) flat out vec2 fragCellUv;
            layout(location = 1) out vec3 fragColor;
            layout(location = 2) out float fragFogFactor;
            layout(location = 5) out vec2 fragLocalUv;
            layout(location = 3) flat out uvec2 fragFaceWords;
            layout(location = 6) flat out ivec3 fragSection;
            uint aoScore(uint f) {
                return ((f >> 12u) << 7u) + ((f >> 6u) & 63u) + (f & 63u);
            }
            void main() {
                uint quadIndex = uint(gl_VertexIndex) >> 2u;
                uvec4 q = quads[quadIndex];
                uint cornerIndex = uint(gl_VertexIndex) & 3u;
                vec2 corner = vec2(cornerIndex & 1u, cornerIndex >> 1u);
                SectionDesc d = descs[gl_InstanceIndex];
                vec3 minCorner = vec3(float(q.x & 63u), float((q.x >> 6) & 63u), float((q.x >> 12) & 63u));
                uint axis = (q.x >> 18) & 3u;
                bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                uint localQuad = quadIndex - (uint(d.axisOffset) >> 4u);
                uint lightBase = uint(d.lightBase) + localQuad * 2u;
                uint lw0 = auxWords[lightBase];
                uint lw1 = auxWords[lightBase + 1u];
                uint s0 = aoScore(lw0 & 0xFFFFu);
                uint s1 = aoScore((lw0 >> 16u) & 0xFFFFu);
                uint s2 = aoScore(lw1 & 0xFFFFu);
                uint s3 = aoScore((lw1 >> 16u) & 0xFFFFu);
                bool useDiag03 = (s0 + s3) > (s1 + s2);
                bool mirrorU = negativeFacing == (axis == 2u);
                if (useDiag03 != mirrorU) {
                    corner = vec2(corner.y, 1.0 - corner.x);
                }
                if (negativeFacing == (axis == 2u)) {
                    corner.x = 1.0 - corner.x;
                }
                uint extentU = (q.y & 15u) + 1u;
                uint extentV = ((q.y >> 6) & 15u) + 1u;
                fragFaceWords = q.xy;
                fragSection = d.section;
                vec3 local = minCorner;
                if (axis == 0u) { local.z += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                else if (axis == 1u) { local.x += corner.x * float(extentU); local.z += corner.y * float(extentV); }
                else { local.x += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                vec3 relative = relativeSectionOrigin(d.section, pc.cameraSection.xyz, pc.cameraFrac.xyz) + local;
                gl_Position = pc.viewProj * vec4(relative, 1.0);
                float cellU = float((q.z & 255u) | (((q.x >> 21u) & 15u) << 8u));
                float cellV = float(((q.z >> 8u) & 255u) | (((q.x >> 25u) & 15u) << 8u));
                vec2 cellUv = vec2(cellU, cellV) * fog.invAtlasCells;
                fragCellUv = cellUv;
                bool flipU = (axis == 0u && !negativeFacing) || (axis == 2u && negativeFacing);
                bool flipV = (axis != 1u) || negativeFacing;
                vec2 uvCorner = vec2(flipU ? (1.0 - corner.x) : corner.x,
                                     flipV ? (1.0 - corner.y) : corner.y);
                uvCorner = facet_orientUv(facet_unitOrientation(q.x, q.y), uvCorner);
                fragLocalUv = ((q.y & FACET_MERGED_OR_CLASS_MASK) == 0u)
                        ? (cellUv + uvCorner * fog.invAtlasCells)
                        : (uvCorner * vec2(float(extentU), float(extentV)));
                float shade = unpackUnorm4x8(q.z).w;
                vec3 tint = ((q.w & (1u << 24)) != 0u) ? unpackUnorm4x8(q.w).rgb : vec3(1.0);
                uint slot = uint(corner.x) + 2u * uint(corner.y);
                uint lightWord = (slot < 2u) ? lw0 : lw1;
                uint field = (lightWord >> ((slot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float(field >> 12u) * (1.0 / 15.0);
                vec2 lightSums = vec2(float((field >> 6u) & 63u), float(field & 63u));
                fragColor = tint * shade * aoFactor * sampleLightMap(lightSums);
                fragFogFactor = evaluateFogFactor(relative);
            }
            """;

    /**
     * No-dynamic-light CUTOUT axis vertex stage (Wave 24): drops unused {@code fragSection},
     * {@code fragFaceWords.x}, and {@code fragColor.a} (shrinking VS outputs from 15 to 10 scalars)
     * and pre-computes final atlas UVs for unmerged cutout quads (leaves, overlays).
     */
    public static final String AXIS_VERTEX_CUTOUT_NO_DYNLIGHT = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + DRAW_LIGHTING_NO_DYNLIGHT + FaceVariants.GLSL + """
            const uint FACET_MERGED_MASK = 0x3CFu;
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            layout(std430, set = 0, binding = 1) readonly buffer AxisQuads { uvec4 quads[]; };
            layout(std430, set = 0, binding = 2) readonly buffer AuxColumn { uint auxWords[]; };
            layout(location = 0) flat out vec2 fragCellUv;
            layout(location = 1) out vec3 fragColor;
            layout(location = 2) out float fragFogFactor;
            layout(location = 3) flat out uint fragMerged;
            layout(location = 5) out vec2 fragLocalUv;
            uint aoScore(uint f) {
                return ((f >> 12u) << 7u) + ((f >> 6u) & 63u) + (f & 63u);
            }
            void main() {
                uint quadIndex = uint(gl_VertexIndex) >> 2u;
                uvec4 q = quads[quadIndex];
                uint cornerIndex = uint(gl_VertexIndex) & 3u;
                vec2 corner = vec2(cornerIndex & 1u, cornerIndex >> 1u);
                SectionDesc d = descs[gl_InstanceIndex];
                vec3 minCorner = vec3(float(q.x & 63u), float((q.x >> 6) & 63u), float((q.x >> 12) & 63u));
                uint axis = (q.x >> 18) & 3u;
                bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                uint localQuad = quadIndex - (uint(d.axisOffset) >> 4u);
                uint lightBase = uint(d.lightBase) + localQuad * 2u;
                uint lw0 = auxWords[lightBase];
                uint lw1 = auxWords[lightBase + 1u];
                uint s0 = aoScore(lw0 & 0xFFFFu);
                uint s1 = aoScore((lw0 >> 16u) & 0xFFFFu);
                uint s2 = aoScore(lw1 & 0xFFFFu);
                uint s3 = aoScore((lw1 >> 16u) & 0xFFFFu);
                bool useDiag03 = (s0 + s3) > (s1 + s2);
                bool mirrorU = negativeFacing == (axis == 2u);
                if (useDiag03 != mirrorU) {
                    corner = vec2(corner.y, 1.0 - corner.x);
                }
                if (negativeFacing == (axis == 2u)) {
                    corner.x = 1.0 - corner.x;
                }
                uint extentU = (q.y & 15u) + 1u;
                uint extentV = ((q.y >> 6) & 15u) + 1u;
                uint merged = q.y & FACET_MERGED_MASK;
                fragMerged = merged;
                vec3 local = minCorner;
                if (axis == 0u) { local.z += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                else if (axis == 1u) { local.x += corner.x * float(extentU); local.z += corner.y * float(extentV); }
                else { local.x += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                vec3 relative = relativeSectionOrigin(d.section, pc.cameraSection.xyz, pc.cameraFrac.xyz) + local;
                gl_Position = pc.viewProj * vec4(relative, 1.0);
                float cellU = float((q.z & 255u) | (((q.x >> 21u) & 15u) << 8u));
                float cellV = float(((q.z >> 8u) & 255u) | (((q.x >> 25u) & 15u) << 8u));
                vec2 cellUv = vec2(cellU, cellV) * fog.invAtlasCells;
                fragCellUv = cellUv;
                bool flipU = (axis == 0u && !negativeFacing) || (axis == 2u && negativeFacing);
                bool flipV = (axis != 1u) || negativeFacing;
                vec2 uvCorner = vec2(flipU ? (1.0 - corner.x) : corner.x,
                                     flipV ? (1.0 - corner.y) : corner.y);
                uvCorner = facet_orientUv(facet_unitOrientation(q.x, q.y), uvCorner);
                fragLocalUv = (merged == 0u)
                        ? (cellUv + uvCorner * fog.invAtlasCells)
                        : (uvCorner * vec2(float(extentU), float(extentV)));
                float shade = unpackUnorm4x8(q.z).w;
                vec3 tint = ((q.w & (1u << 24)) != 0u) ? unpackUnorm4x8(q.w).rgb : vec3(1.0);
                uint slot = uint(corner.x) + 2u * uint(corner.y);
                uint lightWord = (slot < 2u) ? lw0 : lw1;
                uint field = (lightWord >> ((slot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float(field >> 12u) * (1.0 / 15.0);
                vec2 lightSums = vec2(float((field >> 6u) & 63u), float(field & 63u));
                fragColor = tint * shade * aoFactor * sampleLightMap(lightSums);
                fragFogFactor = evaluateFogFactor(relative);
            }
            """;

    /**
     * Vertex-pulling general draw specialized for {@code lightCount == 0}: omits {@code int64},
     * dynamic-light SSBOs/loops, and the {@code fragLightSums}/{@code fragRelative} exports.
     */
    public static final String GENERAL_VERTEX_NO_DYNLIGHT = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + DRAW_LIGHTING_NO_DYNLIGHT + """
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            layout(std430, set = 0, binding = 1) readonly buffer GeneralQuads { float generalWords[]; };
            layout(std430, set = 0, binding = 2) readonly buffer AuxColumn { uint auxWords[]; };
            layout(std430, set = 0, binding = 9) readonly buffer TextureRects { vec4 textureRects[]; };
            layout(location = 0) out vec2 fragAtlasUv;
            layout(location = 1) out vec4 fragColor;
            layout(location = 2) out float fragFogFactor;
            layout(location = 3) flat out vec4 fragSpriteRect;
            layout(location = 4) flat out float fragTiled;
            uint aoScore(uint f) {
                return ((f >> 12u) << 7u) + ((f >> 6u) & 63u) + (f & 63u);
            }
            void main() {
                uint quadIndex = uint(gl_VertexIndex) >> 2u;
                int corner = gl_VertexIndex & 3;
                SectionDesc d = descs[gl_InstanceIndex];
                uint localQuad = quadIndex - (uint(d.generalOffset) / 84u);
                uint glightBase = uint(d.lightBase) + (uint(d.axisCount) + localQuad) * 2u;
                uint glw0 = auxWords[glightBase];
                uint glw1 = auxWords[glightBase + 1u];
                uint gs0 = aoScore(glw0 & 0xFFFFu);
                uint gs1 = aoScore((glw0 >> 16u) & 0xFFFFu);
                uint gs2 = aoScore(glw1 & 0xFFFFu);
                uint gs3 = aoScore((glw1 >> 16u) & 0xFFFFu);
                if ((gs0 + gs2) < (gs1 + gs3)) {
                    corner = (corner + 3) & 3;
                }
                uint wordBase = quadIndex * 21u;
                vec3 local = vec3(generalWords[wordBase + uint(corner * 3)],
                                  generalWords[wordBase + uint(corner * 3) + 1u],
                                  generalWords[wordBase + uint(corner * 3) + 2u]);
                vec3 relative = relativeSectionOrigin(d.section, pc.cameraSection.xyz, pc.cameraFrac.xyz) + local;
                gl_Position = pc.viewProj * vec4(relative, 1.0);
                int textureIndex = floatBitsToInt(generalWords[wordBase + 12u]);
                uint rectIndex = (textureIndex > 0 && textureIndex < pc.textureCellCount) ? uint(textureIndex) : 0u;
                vec4 rect = textureRects[rectIndex];
                int uvBits = floatBitsToInt(generalWords[wordBase + 16u + uint(corner)]);
                vec2 localUv = vec2(float(uvBits & 0xFFFF), float((uvBits >> 16) & 0xFFFF)) / 32768.0;
                uint shadeWord = floatBitsToUint(generalWords[wordBase + 20u]);
                if (((shadeWord >> 24u) & 1u) != 0u) {
                    vec2 tileExtent = vec2(
                            float(((shadeWord >> 16u) & 15u) + 1u),
                            float(((shadeWord >> 20u) & 15u) + 1u));
                    fragAtlasUv = localUv * tileExtent;
                    fragSpriteRect = rect;
                    fragTiled = 1.0;
                } else {
                    fragAtlasUv = rect.xy + localUv * rect.zw;
                    fragSpriteRect = vec4(0.0);
                    fragTiled = 0.0;
                }
                uint flags = floatBitsToUint(generalWords[wordBase + 15u]);
                vec3 tint = ((flags & 1u) != 0u) ? unpackUnorm4x8(flags).gba : vec3(1.0);
                uint gslot = uint(corner);
                uint glightWord = (gslot < 2u) ? glw0 : glw1;
                uint gfield = (glightWord >> ((gslot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float(gfield >> 12u) * (1.0 / 15.0);
                vec2 shadeAlpha = unpackUnorm4x8(shadeWord).xy;
                float shade = shadeAlpha.x;
                float alpha = shadeAlpha.y;
                vec2 lightSums = vec2(float((gfield >> 6u) & 63u), float(gfield & 63u));
                fragColor = vec4(tint * aoFactor * shade * sampleLightMap(lightSums), alpha);
                fragFogFactor = evaluateFogFactor(relative);
            }
            """;

    /** Shared draw push layout and LightGrid sampling for the built-in terrain vertex stages. */
    private static final String DRAW_LIGHTING = LIGHT_GRID + """
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            float evaluateFogFactor(vec3 relative) {
                if (fog.fogMode == 0) return 0.0;
                float dist = (fog.fogShape == 1)
                        ? max(length(relative.xz), abs(relative.y))
                        : length(relative);
                if (fog.fogMode == 1) {
                    return (dist - fog.fogStart) * fog.invFogRange;
                } else if (fog.fogMode == 2) {
                    return 1.0 - exp(-fog.fogDensity * dist);
                } else {
                    float d = fog.fogDensity * dist;
                    return 1.0 - exp(-d * d);
                }
            }
            """;

    /** Vertex-pulling axis draw: unpacks one PackedAxisQuad across four indexed corners. */
    public static final String AXIS_VERTEX = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + DRAW_LIGHTING + FaceVariants.GLSL + """
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            layout(std430, set = 0, binding = 1) readonly buffer AxisQuads { uvec4 quads[]; };
            layout(std430, set = 0, binding = 2) readonly buffer AuxColumn { uint auxWords[]; };
            layout(location = 0) flat out vec2 fragCellUv;
            layout(location = 1) out vec4 fragColor;
            layout(location = 2) out float fragFogFactor;
            layout(location = 5) out vec2 fragLocalUv;
            // The record words and section, untouched: the fragment stage derives a greedy-merged
            // face's tiling and random variants from them, so no vertex pays for either.
            layout(location = 3) flat out uvec2 fragFaceWords;
            layout(location = 6) flat out ivec3 fragSection;
            // The corner light sums when the fragment stage lights this face, else -1.
            layout(location = 7) out vec2 fragLightSums;
            // Indexed 4-vertex form: the shared 6-index pattern fixes the (slot1,slot2)
            // diagonal, so the AO diagonal choice below is an equal-winding corner rotation
            // instead of a second corner list.
            uint aoScore(uint f) {
                return ((f >> 12u) << 7u) + ((f >> 6u) & 63u) + (f & 63u);
            }
            void main() {
                uint quadIndex = uint(gl_VertexIndex) >> 2u;
                uvec4 q = quads[quadIndex];
                uint cornerIndex = uint(gl_VertexIndex) & 3u;
                vec2 corner = vec2(cornerIndex & 1u, cornerIndex >> 1u);
                SectionDesc d = descs[gl_InstanceIndex];
                vec3 minCorner = vec3(float(q.x & 63u), float((q.x >> 6) & 63u), float((q.x >> 12) & 63u));
                uint axis = (q.x >> 18) & 3u;
                // Winding consistency for back-face culling (transmission item 14): the fixed
                // (U, V) parametrization winds CCW seen from the -X / -Y / +Z side, so a quad
                // whose outward side is the opposite one gets its U mirrored - position and
                // UV derive from the same corner, so the rendered image is unchanged and only
                // the triangle order flips. word0 bit 20 is PackedAxisQuad.negativeFacing.
                bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                uint localQuad = quadIndex - (uint(d.axisOffset) >> 4u);
                uint lightBase = uint(d.lightBase) + localQuad * 2u;
                uint lw0 = auxWords[lightBase];
                uint lw1 = auxWords[lightBase + 1u];
                // AO anisotropy fix: choose the quad triangulation diagonal that connects the
                // brighter pair of opposite corners so an occluded corner does not bleed across
                // the face centre. Both diagonals are reachable from the fixed index pattern:
                // the flipped one is the rotation (x,y) -> (y,1-x), which keeps the CCW winding
                // and moves the shared edge from the (slot1,slot2) pair onto (slot0,slot3).
                uint s0 = aoScore(lw0 & 0xFFFFu);
                uint s1 = aoScore((lw0 >> 16u) & 0xFFFFu);
                uint s2 = aoScore(lw1 & 0xFFFFu);
                uint s3 = aoScore((lw1 >> 16u) & 0xFFFFu);
                bool useDiag03 = (s0 + s3) > (s1 + s2);
                bool mirrorU = negativeFacing == (axis == 2u);
                if (useDiag03 != mirrorU) {
                    corner = vec2(corner.y, 1.0 - corner.x);
                }
                if (negativeFacing == (axis == 2u)) {
                    corner.x = 1.0 - corner.x;
                }
                uint extentU = (q.y & 15u) + 1u;
                uint extentV = ((q.y >> 6) & 15u) + 1u;
                fragFaceWords = q.xy;
                fragSection = d.section;
                uint textureIndex = q.y >> 12;
                vec3 local = minCorner;
                if (axis == 0u) { local.z += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                else if (axis == 1u) { local.x += corner.x * float(extentU); local.z += corner.y * float(extentV); }
                else { local.x += corner.x * float(extentU); local.y += corner.y * float(extentV); }
                vec3 relative = relativeSectionOrigin(d.section, pc.cameraSection.xyz, pc.cameraFrac.xyz) + local;
                gl_Position = pc.viewProj * vec4(relative, 1.0);
                float cellU = float((q.z & 255u) | (((q.x >> 21u) & 15u) << 8u));
                float cellV = float(((q.z >> 8u) & 255u) | (((q.x >> 25u) & 15u) << 8u));
                fragCellUv = vec2(cellU, cellV) * fog.invAtlasCells;
                // Canonical UV orientation contract (Neon A-1 orientation ruling, 2026-11-29):
                // PackedAxisQuad's canonical UV is vanilla FaceBakery's per-face standard
                // assignment, and the (flipU, flipV) conversion is a consumer-side pure
                // function of (axis, negativeFacing): DOWN (a, 1-b), UP (a, b),
                // NORTH (1-a, 1-b), SOUTH (a, 1-b), WEST (a, 1-b), EAST (1-a, 1-b), where
                // (a, b) is the geometric corner after the winding correction above (the
                // correction moves position and UV together, so the UV value at each
                // geometric corner is unchanged by it). uvCorner stays in {0, 1}^2, so
                // greedy-merged quads tile per cell through the fragment stage's fract()
                // exactly like single quads. Every future PackedAxisQuad consumer (the
                // pack terrain transformer, a fixed-IA path) shares this same rule.
                bool flipU = (axis == 0u && !negativeFacing) || (axis == 2u && negativeFacing);
                bool flipV = (axis != 1u) || negativeFacing;
                vec2 uvCorner = vec2(flipU ? (1.0 - corner.x) : corner.x,
                                     flipV ? (1.0 - corner.y) : corner.y);
                uvCorner = facet_orientUv(facet_unitOrientation(q.x, q.y), uvCorner);
                fragLocalUv = uvCorner * vec2(float(extentU), float(extentV));
                float shade = unpackUnorm4x8(q.z).w;
                // The baked vertex-colour alpha byte is split across the record
                // (PackedAxisQuad.alpha): its low seven bits ride in word3's flags
                // byte and its top bit in word0 bit 29 - word0's old top byte now
                // carries the 12-bit texture cells' high bits. 255 for canonical
                // FaceBakery faces, a real translucency for a mod baker's quad
                // (WATER-02).
                float alpha = float(((q.w >> 25) & 127u) | (((q.x >> 29) & 1u) << 7u)) * (1.0 / 255.0);
                vec3 tint = ((q.w & (1u << 24)) != 0u) ? unpackUnorm4x8(q.w).rgb : vec3(1.0);
                // Per-corner smooth light (R-107): the corner-light column in the auxiliary
                // slab (uint index d.lightBase, two words per quad in section-local axis
                // order) carries per corner the sums of vanilla's four light samples and the
                // AO step - the averaged lightmap coordinate is sum/60, the AO multiplier is
                // step/15. The slot follows the post-mirror corner above, i.e. the vertex's
                // actual position on the face. (word2's per-quad light stays in the record
                // for the pack path, which computes its own per-vertex light.)
                uint slot = uint(corner.x) + 2u * uint(corner.y);
                uint lightWord = (slot < 2u) ? lw0 : lw1;
                uint field = (lightWord >> ((slot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float(field >> 12u) * (1.0 / 15.0);
                fragColor = vec4(tint * shade * aoFactor, alpha);
                vec2 lightSums = vec2(float((field >> 6u) & 63u), float(field & 63u));
                // V2-5: evaluate lightmap + cluster dynamic lights per vertex (folded into fragColor.rgb)
                // and compute fog distance per vertex to cut per-fragment varying/texture/sqrt cost.
                // A merged face spans up to 16 blocks: lit only at its corners, a light between
                // them would be lost, so while a light reaches its section the fragment stage
                // lights it (fragColor then carries the unlit colour).
                uint64_t lightMask = vertexLightMask(d.section, local);
                bool fragmentLit = (extentU > 1u || extentV > 1u) && pc.lightCount > 0
                        && lightMaskAt(d.section - pc.gridOriginSection.xyz) != 0ul;
                fragLightSums = fragmentLit ? lightSums : vec2(-1.0);
                if (!fragmentLit) fragColor.rgb *= terrainLight(lightSums, lightMask, relative);
                fragFogFactor = evaluateFogFactor(relative);
            }
            """;

    /** Vertex-pulling general draw: reads the 84 B GeneralQuad stream. */
    public static final String GENERAL_VERTEX = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + DRAW_LIGHTING + """
            layout(std430, set = 0, binding = 0) readonly buffer Descs { SectionDesc descs[]; };
            // Flat word stream, 21 words per GeneralQuad (12 position floats, then
            // textureIndex / lightWord / normalPacked / flags as bit-cast ints, the four
            // packed UV words, and the baked shade word). A struct
            // array member cannot be indexed dynamically without GL_EXT_nonuniform_qualifier,
            // so the shader reads the same 84 B record through a flat float array instead.
            layout(std430, set = 0, binding = 1) readonly buffer GeneralQuads { float generalWords[]; };
            layout(std430, set = 0, binding = 2) readonly buffer AuxColumn { uint auxWords[]; };
            // Per-sprite atlas rectangles (uvMin.xy, uvSize.zw), in the same index space as
            // the cell table: the consumer-side restore of ruling 5.4-2 - no fixed cell size
            // is assumed, so 32x32 / 64x64 / HD sprites keep their real extent.
            layout(std430, set = 0, binding = 9) readonly buffer TextureRects { vec4 textureRects[]; };
            layout(location = 0) out vec2 fragAtlasUv;
            layout(location = 1) out vec4 fragColor;
            layout(location = 2) out float fragFogFactor;
            layout(location = 3) flat out vec4 fragSpriteRect;
            layout(location = 4) flat out float fragTiled;
            // The corner light sums when the fragment stage lights this quad, else -1, and the
            // camera-relative position it lights at.
            layout(location = 5) out vec2 fragLightSums;
            layout(location = 6) out vec3 fragRelative;
            uint aoScore(uint f) {
                return ((f >> 12u) << 7u) + ((f >> 6u) & 63u) + (f & 63u);
            }
            void main() {
                uint quadIndex = uint(gl_VertexIndex) >> 2u;
                int corner = gl_VertexIndex & 3;
                SectionDesc d = descs[gl_InstanceIndex];
                uint localQuad = quadIndex - (uint(d.generalOffset) / 84u);
                uint glightBase = uint(d.lightBase) + (uint(d.axisCount) + localQuad) * 2u;
                uint glw0 = auxWords[glightBase];
                uint glw1 = auxWords[glightBase + 1u];
                uint gs0 = aoScore(glw0 & 0xFFFFu);
                uint gs1 = aoScore((glw0 >> 16u) & 0xFFFFu);
                uint gs2 = aoScore(glw1 & 0xFFFFu);
                uint gs3 = aoScore((glw1 >> 16u) & 0xFFFFu);
                // AO diagonal choice as an equal-winding label rotation: the shared 6-index
                // pattern fixes the (0,2) diagonal, and the flipped diagonal (1,3) is the
                // cyclic shift corner -> corner-1 (mod 4). Same diagonal and per-corner data
                // as the old CORNER_INDEX_FLIP list.
                if ((gs0 + gs2) < (gs1 + gs3)) {
                    corner = (corner + 3) & 3;
                }
                uint wordBase = quadIndex * 21u;
                vec3 local = vec3(generalWords[wordBase + uint(corner * 3)],
                                  generalWords[wordBase + uint(corner * 3) + 1u],
                                  generalWords[wordBase + uint(corner * 3) + 2u]);
                vec3 relative = relativeSectionOrigin(d.section, pc.cameraSection.xyz, pc.cameraFrac.xyz) + local;
                gl_Position = pc.viewProj * vec4(relative, 1.0);
                // The 84 B record's per-corner sprite-local UVs (words 16..19, Q1.15 packed:
                // u in bits 0..15, v in bits 16..31) composed with the sprite's real atlas
                // rectangle: atlasUv = uvMin + localUv * uvSize (UV ruling 5.4-2 / 5.4-3).
                // Out-of-range indices fall back to entry 0, the first cell's rectangle,
                // mirroring the cell table's fallback.
                int textureIndex = floatBitsToInt(generalWords[wordBase + 12u]);
                uint rectIndex = (textureIndex > 0 && textureIndex < pc.textureCellCount) ? uint(textureIndex) : 0u;
                vec4 rect = textureRects[rectIndex];
                int uvBits = floatBitsToInt(generalWords[wordBase + 16u + uint(corner)]);
                vec2 localUv = vec2(float(uvBits & 0xFFFF), float((uvBits >> 16) & 0xFFFF)) / 32768.0;
                uint shadeWord = floatBitsToUint(generalWords[wordBase + 20u]);
                if (((shadeWord >> 24u) & 1u) != 0u) {
                    vec2 tileExtent = vec2(
                            float(((shadeWord >> 16u) & 15u) + 1u),
                            float(((shadeWord >> 20u) & 15u) + 1u));
                    fragAtlasUv = localUv * tileExtent;
                    fragSpriteRect = rect;
                    fragTiled = 1.0;
                } else {
                    fragAtlasUv = rect.xy + localUv * rect.zw;
                    fragSpriteRect = vec4(0.0);
                    fragTiled = 0.0;
                }
                uint flags = floatBitsToUint(generalWords[wordBase + 15u]);
                vec3 tint = ((flags & 1u) != 0u) ? unpackUnorm4x8(flags).gba : vec3(1.0);
                // Per-corner smooth light (R-107): in the section's corner-light column the
                // general quads' words follow all axis quads; the slot is the model corner
                // index itself. Sums and AO step as in the axis shader (sum/60, step/15).
                // (The record's per-quad lightWord stays for the pack path.)
                uint gslot = uint(corner);
                uint glightWord = (gslot < 2u) ? glw0 : glw1;
                uint gfield = (glightWord >> ((gslot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float(gfield >> 12u) * (1.0 / 15.0);
                // The directional shade is the record's shade word (word 20): the
                // diffuse factor of the game's own terrain lighter, computed at table
                // build from the quad's shade flag and corner normal - 255 for
                // shade:false elements (vanilla cross plants), and the facing table's
                // values on axis faces. The baked vertex colour is not the source: the
                // runtime's bake writes it white for every quad (measured by the R-363
                // shade census), so the old capture from it read a factor of 1.0
                // everywhere and the directional shade was lost whole.
                vec2 shadeAlpha = unpackUnorm4x8(floatBitsToUint(generalWords[wordBase + 20u])).xy;
                float shade = shadeAlpha.x;
                // The shade word's second byte is the baked vertex-colour alpha
                // (GeneralQuad.alpha): a mod fluid's or baker's real translucency
                // survives into the vertex colour (WATER-02).
                float alpha = shadeAlpha.y;
                fragColor = vec4(tint * aoFactor * shade, alpha);
                vec2 lightSums = vec2(float((gfield >> 6u) & 63u), float(gfield & 63u));
                // A tiled quad (merged flat water) spans up to 16 blocks: as on the axis stream,
                // the fragment stage lights it while a light reaches its section.
                uint64_t lightMask = vertexLightMask(d.section, local);
                bool fragmentLit = fragTiled > 0.5 && pc.lightCount > 0
                        && lightMaskAt(d.section - pc.gridOriginSection.xyz) != 0ul;
                fragLightSums = fragmentLit ? lightSums : vec2(-1.0);
                fragRelative = relative;
                if (!fragmentLit) fragColor.rgb *= terrainLight(lightSums, lightMask, relative);
                fragFogFactor = evaluateFogFactor(relative);
            }
            """;

    /** The shared terrain fragment stage for the built-in (pack-OFF) programs. */
    public static final String TERRAIN_FRAGMENT = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + LIGHT_GRID + FaceVariants.GLSL + FaceVariants.MERGED_GLSL + MERGED_LIGHT_GLSL + """
            layout(set = 0, binding = 6) uniform sampler2D atlas;
            layout(set = 0, binding = 7) uniform sampler2D lightMap;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            layout(location = 0) flat in vec2 fragCellUv;
            layout(location = 3) flat in uvec2 fragFaceWords;
            layout(location = 6) flat in ivec3 fragSection;
            layout(location = 5) in vec2 fragLocalUv;
            layout(location = 7) in vec2 fragLightSums;
            layout(location = 1) in vec4 fragColor;
            layout(location = 2) in float fragFogFactor;
            layout(location = 0) out vec4 outColor;
            void main() {
                vec2 uv;
                vec4 texel;
                if ((fragFaceWords.y & FACET_CLASS_MASK) != 0u) {
                    // Merged face with random variants: vanilla's pick for the block under this
                    // fragment turns its tile, and the gradients turn with it.
                    uint orientation = facet_mergedOrientation(fragFaceWords.x, fragFaceWords.y,
                            fragSection, fragLocalUv);
                    // 1.0 would name the next sprite's first texel.
                    vec2 tileUv = min(facet_orientUv(orientation, fract(fragLocalUv)), vec2(0.9999));
                    vec2 flip = vec2((orientation & 1u) != 0u ? -1.0 : 1.0, (orientation & 2u) != 0u ? -1.0 : 1.0);
                    vec2 gradX = dFdx(fragLocalUv);
                    vec2 gradY = dFdy(fragLocalUv);
                    if ((orientation & 4u) != 0u) {
                        gradX = gradX.yx;
                        gradY = gradY.yx;
                    }
                    uv = fragCellUv + tileUv * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv, gradX * flip * fog.invAtlasCells, gradY * flip * fog.invAtlasCells);
                } else if ((fragFaceWords.y & FACET_MERGED_MASK) != 0u) {
                    // Per-block tiling: explicit gradients of UNWRAPPED local coordinate (S6 moire fix).
                    uv = fragCellUv + fract(fragLocalUv) * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv, dFdx(fragLocalUv) * fog.invAtlasCells, dFdy(fragLocalUv) * fog.invAtlasCells);
                } else {
                    // Single cell: affine UV, implicit-derivative texture() avoids sample_d/dFdx/dFdy overhead.
                    uv = fragCellUv + clamp(fragLocalUv, vec2(0.0), vec2(0.9999)) * fog.invAtlasCells;
                    texel = texture(atlas, uv);
                }
                if (texel.a < fog.alphaCutoff) discard;
                vec3 shaded = fragColor.rgb;
                if (fragLightSums.x >= 0.0) {
                    vec3 relative = facet_mergedRelative(fragFaceWords.x, fragFaceWords.y, fragSection, fragLocalUv);
                    shaded *= terrainLight(fragLightSums, pointLightMask(relative), relative);
                }
                vec3 rgb = texel.rgb * shaded;
                rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));
                outColor = vec4(rgb, texel.a * fragColor.a);
            }
            """;

    /**
     * The axis CUTOUT stage (kind == 1): separates single-cell quads from the
     * greedy-merged tiling path of {@link #TERRAIN_FRAGMENT}. A merged face
     * (from the packed extents) keeps the fract() tiling fetch
     * with explicit gradients of the unwrapped local coordinate - the grass-moire
     * fix (NEON-SEAT-BUNDLE S6) is load-bearing there, because the implicit
     * derivatives of fract() spike by a whole atlas cell at every wrap boundary.
     * A single-cell quad never wraps: its local UV spans exactly one sprite cell,
     * so the composed UV is affine across the face and the fetch takes the
     * implicit-derivative form (the general stream's form) - no fract(), no
     * dFdx/dFdy pair, no textureGrad operand traffic. Cutout faces stay
     * single-cell whenever any merge-key field (texture, or one corner's light
     * sum / AO step) differs from the neighbour's, which is the common case in
     * foliage, so most cutout fragments take the cheap path while merged leaf
     * walls keep the exact old one. The branch is on a flat per-primitive flag,
     * so every fragment of a quad takes the same side; a 2x2 helper quad that
     * straddles a tiled/single boundary can at worst pick the other side's mip
     * level for its edge fragments - both sides sample the same cell, so the
     * bounded worst case is a one-pixel LOD discrepancy on that shared edge,
     * never a wrong-cell texel. Edge sampling matches the general stream's
     * composed-UV form (UV 1.0 at the far edge is the sprite's own boundary).
     */
    public static final String TERRAIN_FRAGMENT_CUTOUT = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + COMMON + LIGHT_GRID + FaceVariants.GLSL + FaceVariants.MERGED_GLSL + MERGED_LIGHT_GLSL + """
            layout(set = 0, binding = 6) uniform sampler2D atlas;
            layout(set = 0, binding = 7) uniform sampler2D lightMap;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            layout(location = 0) flat in vec2 fragCellUv;
            layout(location = 3) flat in uvec2 fragFaceWords;
            layout(location = 6) flat in ivec3 fragSection;
            layout(location = 5) in vec2 fragLocalUv;
            layout(location = 7) in vec2 fragLightSums;
            layout(location = 1) in vec4 fragColor;
            layout(location = 2) in float fragFogFactor;
            layout(location = 0) out vec4 outColor;
            void main() {
                vec2 uv;
                vec4 texel;
                if ((fragFaceWords.y & FACET_CLASS_MASK) != 0u) {
                    // Merged face with random variants: vanilla's pick for the block under this
                    // fragment turns its tile, and the gradients turn with it.
                    uint orientation = facet_mergedOrientation(fragFaceWords.x, fragFaceWords.y,
                            fragSection, fragLocalUv);
                    // 1.0 would name the next sprite's first texel.
                    vec2 tileUv = min(facet_orientUv(orientation, fract(fragLocalUv)), vec2(0.9999));
                    vec2 flip = vec2((orientation & 1u) != 0u ? -1.0 : 1.0, (orientation & 2u) != 0u ? -1.0 : 1.0);
                    vec2 gradX = dFdx(fragLocalUv);
                    vec2 gradY = dFdy(fragLocalUv);
                    if ((orientation & 4u) != 0u) {
                        gradX = gradX.yx;
                        gradY = gradY.yx;
                    }
                    uv = fragCellUv + tileUv * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv, gradX * flip * fog.invAtlasCells, gradY * flip * fog.invAtlasCells);
                } else if ((fragFaceWords.y & FACET_MERGED_MASK) != 0u) {
                    // Merged face: per-block tiling, explicit gradients of the
                    // UNWRAPPED local coordinate (the S6 moire fix, unchanged).
                    uv = fragCellUv + fract(fragLocalUv) * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv, dFdx(fragLocalUv) * fog.invAtlasCells, dFdy(fragLocalUv) * fog.invAtlasCells);
                } else {
                    // Single cell: fract() is the identity across the face, so the
                    // directly composed UV is the same coordinate the tiled path
                    // builds - fetched with implicit derivatives, GENERAL-style.
                    uv = fragCellUv + clamp(fragLocalUv, vec2(0.0), vec2(0.9999)) * fog.invAtlasCells;
                    texel = texture(atlas, uv);
                }
                if (texel.a < fog.alphaCutoff) discard;
                vec3 shaded = fragColor.rgb;
                if (fragLightSums.x >= 0.0) {
                    vec3 relative = facet_mergedRelative(fragFaceWords.x, fragFaceWords.y, fragSection, fragLocalUv);
                    shaded *= terrainLight(fragLightSums, pointLightMask(relative), relative);
                }
                vec3 rgb = texel.rgb * shaded;
                rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));
                outColor = vec4(rgb, texel.a * fragColor.a);
            }
            """;

    /**
     * The general stream's fragment stage: identical to {@link #TERRAIN_FRAGMENT} except the
     * atlas UV arrives fully composed from the vertex stage (per-corner sprite-local UVs
     * restored through the sprite rectangle table), so there is no cell arithmetic and no
     * fract() tiling - a general quad is one face with its own UVs, partial rectangles
     * included (UV ruling 5.4-3, the end-to-end sampling wiring).
     */
    public static final String GENERAL_FRAGMENT = "#version 450\n"
            + "#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require\n"
            + LIGHT_GRID + """
            layout(set = 0, binding = 6) uniform sampler2D atlas;
            layout(set = 0, binding = 7) uniform sampler2D lightMap;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            layout(location = 0) in vec2 fragAtlasUv;
            layout(location = 1) in vec4 fragColor;
            layout(location = 2) in float fragFogFactor;
            layout(location = 3) flat in vec4 fragSpriteRect;
            layout(location = 4) flat in float fragTiled;
            layout(location = 5) in vec2 fragLightSums;
            layout(location = 6) in vec3 fragRelative;
            layout(location = 0) out vec4 outColor;
            void main() {
                vec4 texel;
                if (fragTiled > 0.5) {
                    vec2 uv = fragSpriteRect.xy + fract(fragAtlasUv) * fragSpriteRect.zw;
                    texel = textureGrad(atlas, uv,
                            dFdx(fragAtlasUv) * fragSpriteRect.zw,
                            dFdy(fragAtlasUv) * fragSpriteRect.zw);
                } else {
                    texel = texture(atlas, fragAtlasUv);
                }
                if (texel.a < fog.alphaCutoff) discard;
                vec3 shaded = fragColor.rgb;
                if (fragLightSums.x >= 0.0) {
                    shaded *= terrainLight(fragLightSums, pointLightMask(fragRelative), fragRelative);
                }
                vec3 rgb = texel.rgb * shaded;
                rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));
                outColor = vec4(rgb, texel.a * fragColor.a);
            }
            """;

    /**
     * Early-Z opaque axis fragment stage for {@code SOLID} ({@code alphaCutoff == 0.0}):
     * removes the dead {@code discard} and declares {@code early_fragment_tests} so GPU
     * hardware Early-Z / Hi-Z culling stays active across the entire solid terrain pass.
     */
    public static final String TERRAIN_FRAGMENT_OPAQUE = opaqueFragment(TERRAIN_FRAGMENT);

    /**
     * Early-Z opaque general fragment stage for {@code SOLID} ({@code alphaCutoff == 0.0}).
     */
    public static final String GENERAL_FRAGMENT_OPAQUE = opaqueFragment(GENERAL_FRAGMENT);

    /**
     * Built-in axis fragment stage specialized for frames with zero dynamic lights
     * ({@code lightCount == 0}): omits {@code GL_EXT_shader_explicit_arithmetic_types_int64},
     * the light-grid SSBOs, the 64-bit dynamic-light loop, and merged-face light reconstruction
     * to cut VGPR pressure and varying interpolation on the common vanilla path.
     */
    public static final String TERRAIN_FRAGMENT_NO_DYNLIGHT = "#version 450\n"
            + FaceVariants.GLSL + FaceVariants.MERGED_GLSL + """
            layout(set = 0, binding = 6) uniform sampler2D atlas;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            layout(location = 0) flat in vec2 fragCellUv;
            layout(location = 3) flat in uvec2 fragFaceWords;
            layout(location = 6) flat in ivec3 fragSection;
            layout(location = 5) in vec2 fragLocalUv;
            layout(location = 1) in vec4 fragColor;
            layout(location = 2) in float fragFogFactor;
            layout(location = 0) out vec4 outColor;
            void main() {
                vec4 texel;
                if ((fragFaceWords.y & FACET_CLASS_MASK) != 0u) {
                    vec2 gradX = dFdx(fragLocalUv) * fog.invAtlasCells;
                    vec2 gradY = dFdy(fragLocalUv) * fog.invAtlasCells;
                    uint orientation = facet_mergedOrientation(fragFaceWords.x, fragFaceWords.y,
                            fragSection, fragLocalUv);
                    vec2 tileUv = min(facet_orientUv(orientation, fract(fragLocalUv)), vec2(0.9999));
                    vec2 flip = vec2((orientation & 1u) != 0u ? -1.0 : 1.0, (orientation & 2u) != 0u ? -1.0 : 1.0);
                    if ((orientation & 4u) != 0u) {
                        vec2 gx = gradX;
                        gradX = gradY;
                        gradY = gx;
                    }
                    vec2 uv = fragCellUv + tileUv * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv, gradX * flip, gradY * flip);
                } else if ((fragFaceWords.y & FACET_MERGED_MASK) != 0u) {
                    vec2 uv = fragCellUv + fract(fragLocalUv) * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv,
                            dFdx(fragLocalUv) * fog.invAtlasCells,
                            dFdy(fragLocalUv) * fog.invAtlasCells);
                } else {
                    vec2 uv = fragCellUv + clamp(fragLocalUv, vec2(0.0), vec2(0.9999)) * fog.invAtlasCells;
                    texel = texture(atlas, uv);
                }
                if (texel.a < fog.alphaCutoff) discard;
                vec3 rgb = texel.rgb * fragColor.rgb;
                rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));
                outColor = vec4(rgb, texel.a * fragColor.a);
            }
            """;

    /**
     * No-dynamic-light CUTOUT axis fragment stage (kind == 1 when {@code lightCount == 0}).
     * Paired with {@link #AXIS_VERTEX_CUTOUT_NO_DYNLIGHT}: skips {@code dFdx/dFdy} and cell-UV
     * math on unmerged cutout faces (using pre-computed atlas UVs directly).
     */
    public static final String TERRAIN_FRAGMENT_CUTOUT_NO_DYNLIGHT = "#version 450\n"
            + """
            layout(set = 0, binding = 6) uniform sampler2D atlas;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            layout(location = 0) flat in vec2 fragCellUv;
            layout(location = 1) in vec3 fragColor;
            layout(location = 2) in float fragFogFactor;
            layout(location = 3) flat in uint fragMerged;
            layout(location = 5) in vec2 fragLocalUv;
            layout(location = 0) out vec4 outColor;
            void main() {
                vec4 texel;
                if (fragMerged != 0u) {
                    vec2 uv = fragCellUv + fract(fragLocalUv) * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv,
                            dFdx(fragLocalUv) * fog.invAtlasCells,
                            dFdy(fragLocalUv) * fog.invAtlasCells);
                } else {
                    texel = texture(atlas, clamp(fragLocalUv, fragCellUv, fragCellUv + vec2(0.9999) * fog.invAtlasCells));
                }
                if (texel.a < fog.alphaCutoff) discard;
                vec3 rgb = texel.rgb * fragColor;
                rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));
                outColor = vec4(rgb, 1.0);
            }
            """;

    /**
     * No-dynamic-light Early-Z opaque axis fragment stage (kind == 0 when {@code lightCount == 0}).
     * Paired with {@link #AXIS_VERTEX_OPAQUE_NO_DYNLIGHT}: skips {@code dFdx/dFdy} and cell-UV
     * math on unmerged non-variant faces.
     */
    public static final String TERRAIN_FRAGMENT_OPAQUE_NO_DYNLIGHT = "#version 450\n"
            + "layout(early_fragment_tests) in;\n"
            + FaceVariants.GLSL + FaceVariants.MERGED_GLSL + """
            layout(set = 0, binding = 6) uniform sampler2D atlas;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            layout(location = 0) flat in vec2 fragCellUv;
            layout(location = 3) flat in uvec2 fragFaceWords;
            layout(location = 6) flat in ivec3 fragSection;
            layout(location = 5) in vec2 fragLocalUv;
            layout(location = 1) in vec3 fragColor;
            layout(location = 2) in float fragFogFactor;
            layout(location = 0) out vec4 outColor;
            void main() {
                vec4 texel;
                if ((fragFaceWords.y & FACET_CLASS_MASK) != 0u) {
                    vec2 gradX = dFdx(fragLocalUv) * fog.invAtlasCells;
                    vec2 gradY = dFdy(fragLocalUv) * fog.invAtlasCells;
                    uint orientation = facet_mergedOrientation(fragFaceWords.x, fragFaceWords.y,
                            fragSection, fragLocalUv);
                    vec2 tileUv = min(facet_orientUv(orientation, fract(fragLocalUv)), vec2(0.9999));
                    vec2 flip = vec2((orientation & 1u) != 0u ? -1.0 : 1.0, (orientation & 2u) != 0u ? -1.0 : 1.0);
                    if ((orientation & 4u) != 0u) {
                        vec2 gx = gradX;
                        gradX = gradY;
                        gradY = gx;
                    }
                    vec2 uv = fragCellUv + tileUv * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv, gradX * flip, gradY * flip);
                } else if ((fragFaceWords.y & FACET_MERGED_MASK) != 0u) {
                    vec2 uv = fragCellUv + fract(fragLocalUv) * fog.invAtlasCells;
                    texel = textureGrad(atlas, uv,
                            dFdx(fragLocalUv) * fog.invAtlasCells,
                            dFdy(fragLocalUv) * fog.invAtlasCells);
                } else {
                    texel = texture(atlas, clamp(fragLocalUv, fragCellUv, fragCellUv + vec2(0.9999) * fog.invAtlasCells));
                }
                vec3 rgb = texel.rgb * fragColor;
                rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));
                outColor = vec4(rgb, 1.0);
            }
            """;

    /** No-dynamic-light general stream fragment stage when {@code lightCount == 0}. */
    public static final String GENERAL_FRAGMENT_NO_DYNLIGHT = "#version 450\n"
            + """
            layout(set = 0, binding = 6) uniform sampler2D atlas;
            layout(set = 0, binding = 8) uniform FogBlock {
                vec4 fogColor;
                int fogShape;
                float invFogRange;
                int fogPad1;
                float fogStart;
                float fogEnd;
                float fogDensity;
                int fogMode;
                float alphaCutoff;
                vec2 atlasCells;
                vec2 invAtlasCells;
            } fog;
            layout(location = 0) in vec2 fragAtlasUv;
            layout(location = 1) in vec4 fragColor;
            layout(location = 2) in float fragFogFactor;
            layout(location = 3) flat in vec4 fragSpriteRect;
            layout(location = 4) flat in float fragTiled;
            layout(location = 0) out vec4 outColor;
            void main() {
                vec4 texel;
                if (fragTiled > 0.5) {
                    vec2 uv = fragSpriteRect.xy + fract(fragAtlasUv) * fragSpriteRect.zw;
                    vec2 atlasSize = vec2(textureSize(atlas, 0));
                    float rho = max(
                            length(dFdx(fragAtlasUv) * fragSpriteRect.zw * atlasSize),
                            length(dFdy(fragAtlasUv) * fragSpriteRect.zw * atlasSize));
                    float lod = clamp(log2(max(rho, 1.0)), 0.0, 16.0);
                    texel = textureLod(atlas, uv, lod);
                } else {
                    texel = texture(atlas, fragAtlasUv);
                }
                if (texel.a < fog.alphaCutoff) discard;
                vec3 rgb = texel.rgb * fragColor.rgb;
                rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));
                outColor = vec4(rgb, texel.a * fragColor.a);
            }
            """;

    /** No-dynamic-light Early-Z opaque general stream fragment stage (kind == 0 when {@code lightCount == 0}). */
    public static final String GENERAL_FRAGMENT_OPAQUE_NO_DYNLIGHT = opaqueFragment(GENERAL_FRAGMENT_NO_DYNLIGHT);

    /**
     * Converts a {@code NO_DYNLIGHT} fragment shader to execute texture-color modulation and fog
     * blending in 16-bit floating point ({@code f16vec3}/{@code f16vec4}/{@code float16_t}) while
     * keeping stage {@code in}/{@code out} interfaces 32-bit so {@code StorageInputOutput16} is
     * not required.
     */
    public static String fp16NoDynLightFragment(String source) {
        return source
                .replace("#version 450\n",
                        "#version 450\n#extension GL_EXT_shader_explicit_arithmetic_types_float16 : require\n")
                .replace("vec4 texel;", "f16vec4 texel;")
                .replace("texel = textureGrad(", "texel = f16vec4(textureGrad(")
                .replace("dFdy(fragLocalUv) * fog.invAtlasCells);",
                        "dFdy(fragLocalUv) * fog.invAtlasCells));")
                .replace("dFdy(fragAtlasUv) * fragSpriteRect.zw);",
                        "dFdy(fragAtlasUv) * fragSpriteRect.zw));")
                .replace("gradX * flip, gradY * flip);", "gradX * flip, gradY * flip));")
                .replace("texel = texture(atlas, uv);", "texel = f16vec4(texture(atlas, uv));")
                .replace("texel = texture(atlas, clamp(fragLocalUv,", "texel = f16vec4(texture(atlas, clamp(fragLocalUv,")
                .replace("vec2(0.9999) * fog.invAtlasCells));", "vec2(0.9999) * fog.invAtlasCells)));")
                .replace("texel = textureLod(atlas, uv, lod);", "texel = f16vec4(textureLod(atlas, uv, lod));")
                .replace("texel = texture(atlas, fragAtlasUv);", "texel = f16vec4(texture(atlas, fragAtlasUv));")
                .replace("if (texel.a < fog.alphaCutoff) discard;",
                        "if (texel.a < float16_t(fog.alphaCutoff)) discard;")
                .replace("vec3 rgb = texel.rgb * fragColor.rgb;",
                        "f16vec3 rgb = texel.rgb * f16vec3(fragColor.rgb);")
                .replace("vec3 rgb = texel.rgb * fragColor;",
                        "f16vec3 rgb = texel.rgb * f16vec3(fragColor);")
                .replace("rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));",
                        "rgb = mix(rgb, f16vec3(fog.fogColor.rgb), clamp(float16_t(fragFogFactor), float16_t(0.0), float16_t(1.0)));")
                .replace("outColor = vec4(rgb, 1.0);", "outColor = vec4(vec3(rgb), 1.0);")
                .replace("outColor = vec4(rgb, texel.a * fragColor.a);",
                        "outColor = vec4(vec3(rgb), float(texel.a) * fragColor.a);");
    }

    /**
     * q-facet-v040-2461 diagnostic variants of the general-stream NO_DYNLIGHT
     * cutout fragment stage ({@link #GENERAL_FRAGMENT_NO_DYNLIGHT}), selected by
     * the {@code facet.debug.cutoutFragDiag} property. These are measurement
     * instruments, not production shading: {@code nofetch} replaces the atlas
     * fetch and the alpha discard with a constant opaque texel (pricing the
     * fetch+discard seat), and {@code earlyz} declares
     * {@code early_fragment_tests} (pricing the fragments behind existing depth;
     * NOT production-safe, because a discarded texel may already have written
     * depth). Any other mode returns the source unchanged.
     */
    public static String cutoutFragDiagFragment(String source, String mode) {
        if ("nofetch".equals(mode)) {
            // Explicit \n concatenation, not a text block: a text block strips
            // the common leading indentation, which silently un-indented this
            // pattern so it never matched the compiled shader string.
            return source
                    .replace("    if (fragTiled > 0.5) {\n"
                            + "        vec2 uv = fragSpriteRect.xy + fract(fragAtlasUv) * fragSpriteRect.zw;\n"
                            + "        vec2 atlasSize = vec2(textureSize(atlas, 0));\n"
                            + "        float rho = max(\n"
                            + "                length(dFdx(fragAtlasUv) * fragSpriteRect.zw * atlasSize),\n"
                            + "                length(dFdy(fragAtlasUv) * fragSpriteRect.zw * atlasSize));\n"
                            + "        float lod = clamp(log2(max(rho, 1.0)), 0.0, 16.0);\n"
                            + "        texel = textureLod(atlas, uv, lod);\n"
                            + "    } else {\n"
                            + "        texel = texture(atlas, fragAtlasUv);\n"
                            + "    }\n"
                            + "    if (texel.a < fog.alphaCutoff) discard;",
                            "    texel = vec4(1.0);");
        }
        if ("earlyz".equals(mode)) {
            return source.replace("#version 450\n",
                    "#version 450\nlayout(early_fragment_tests) in;\n");
        }
        return source;
    }

    private static String opaqueFragment(String source) {
        return source.replace("#version 450\n", "#version 450\nlayout(early_fragment_tests) in;\n")
                .replace("    if (texel.a < fog.alphaCutoff) discard;\n", "")
                .replace("outColor = vec4(rgb, texel.a * fragColor.a);", "outColor = vec4(rgb, 1.0);");
    }

    /**
     * R-125 axis capture records the delivered atlas cell. The variant is generated from
     * {@link #TERRAIN_FRAGMENT} itself (see {@link #sampledFragment}), so its atlas UV is the
     * production form by construction: the hand-written predecessor never declared
     * {@code fragLocalUv} and read {@code fragColor.ba} (the tint's blue channel and the
     * constant alpha 1.0) as the face-local UV, so every texel and LOD it recorded was
     * sampled at a shifted UV. The wiring test pins that the generated variant differs from
     * the production stage only by the capture buffer and write.
     */
    public static final String TERRAIN_FRAGMENT_CAPTURE = sampledFragment(
            TERRAIN_FRAGMENT, "uv", "vec2 cell = floor(fragCellUv * fog.atlasCells + 0.5);", SampledTexelCapture.STREAM_AXIS);

    /** R-125 axis capture for the CUTOUT stage, generated from {@link #TERRAIN_FRAGMENT_CUTOUT} itself. */
    public static final String TERRAIN_FRAGMENT_CUTOUT_CAPTURE = sampledFragment(
            TERRAIN_FRAGMENT_CUTOUT, "uv", "vec2 cell = floor(fragCellUv * fog.atlasCells + 0.5);", SampledTexelCapture.STREAM_AXIS);

    /** R-125 general capture recovers the cell from the composed atlas UV. */
    public static final String GENERAL_FRAGMENT_CAPTURE = sampledFragment(
            GENERAL_FRAGMENT, "fragAtlasUv", "vec2 cell = floor(fragAtlasUv * fog.atlasCells);",
            SampledTexelCapture.STREAM_GENERAL);

    /** q-0919 fragment varying capture variants (see FragmentLightCapture). */
    public static final String TERRAIN_FRAGMENT_FRAGLIGHT = fragmentLightFragment(TERRAIN_FRAGMENT, FragmentLightCapture.STREAM_AXIS);
    public static final String GENERAL_FRAGMENT_FRAGLIGHT = fragmentLightFragment(GENERAL_FRAGMENT, FragmentLightCapture.STREAM_GENERAL);

    private static String fragmentLightFragment(String source, int stream) {
        return source.replace("void main() {", """
                layout(std430, set = 0, binding = %d) buffer FragmentLightEntries {
                    uvec4 fragmentLightEntries[];
                };
                void main() {
                """.formatted(FragmentLightCapture.CAPTURE_BINDING).stripTrailing())
                .replace("vec3 rgb = texel.rgb * shaded;", """
                            {
                                ivec2 px = ivec2(gl_FragCoord.xy);
                                if (px.x >= 0 && px.y >= 0 && px.x < 2048 && px.y < 2048) {
                                    fragmentLightEntries[px.y * 2048 + px.x] = uvec4(
                                            packUnorm4x8(fragColor),
                                            floatBitsToUint(fragFogFactor),
                                            %du, 1u);
                                }
                            }
                            vec3 rgb = texel.rgb * shaded;
                        """.formatted(stream).stripTrailing());
    }

    /** #1494 K21 per-draw fragment join variants (see K21FragmentCapture). */
    public static final String TERRAIN_FRAGMENT_K21 = k21Fragment(TERRAIN_FRAGMENT);
    public static final String GENERAL_FRAGMENT_K21 = k21Fragment(GENERAL_FRAGMENT);

    private static String k21Fragment(String source) {
        return source.replace("void main() {", """
                layout(std430, set = 0, binding = %d) buffer K21Entries {
                    uint k21Words[];
                };
                void main() {
                """.formatted(K21FragmentCapture.CAPTURE_BINDING).stripTrailing())
                .replace("outColor = vec4(rgb, texel.a * fragColor.a);", """
                            {
                                uint k21Idx = atomicAdd(k21Words[0], 1u);
                                if (k21Idx < %du) {
                                    uint k21Off = 1u + k21Idx * %du;
                                    k21Words[k21Off] = packUnorm4x8(texel);
                                    k21Words[k21Off + 1u] = packUnorm4x8(fragColor);
                                    k21Words[k21Off + 2u] = floatBitsToUint(fragFogFactor);
                                    k21Words[k21Off + 3u] = packUnorm4x8(fog.fogColor);
                                    k21Words[k21Off + 4u] = packUnorm4x8(vec4(rgb, texel.a * fragColor.a));
                                    k21Words[k21Off + 5u] = 1u;
                                }
                            }
                            outColor = vec4(rgb, texel.a * fragColor.a);
                        """.formatted(K21FragmentCapture.CAP, K21FragmentCapture.ENTRY_WORDS).stripTrailing());
    }

    /** q-0909 vertex light capture variant of the axis vertex stage (see VertexLightCapture). */
    public static final String AXIS_VERTEX_CAPTURE = lightCaptureVertex(AXIS_VERTEX, VertexLightCapture.STREAM_AXIS);

    /** q-0909 vertex light capture variant of the general vertex stage. */
    public static final String GENERAL_VERTEX_CAPTURE = lightCaptureVertex(GENERAL_VERTEX, VertexLightCapture.STREAM_GENERAL);

    private static String lightCaptureVertex(String source, int stream) {
        return source.replace("void main() {", """
                layout(std430, set = 0, binding = %d) buffer VertexLightEntries {
                    uvec4 vertexLightEntries[];
                };
                void main() {
                """.formatted(VertexLightCapture.CAPTURE_BINDING).stripTrailing())
                .replace("if (!fragmentLit) fragColor.rgb *= terrainLight(lightSums, lightMask, relative);",
                        """
                        vec2 lightUv = lightSums / 64.0 + vec2(1.0 / 32.0);
                                vec3 sampledLight = terrainLight(lightSums, lightMask, relative);
                                vertexLightEntries[uint(gl_VertexIndex) & %du] = uvec4(
                                        uint(clamp(lightUv.x, 0.0, 1.0) * 65535.0) | (uint(clamp(lightUv.y, 0.0, 1.0) * 65535.0) << 16u),
                                        packUnorm4x8(vec4(sampledLight, 1.0)),
                                        uint(gl_VertexIndex),
                                        %du);
                                if (!fragmentLit) fragColor.rgb *= sampledLight;
                        """.formatted(VertexLightCapture.CAPACITY - 1, stream).stripTrailing());
    }

    private static String sampledFragment(String source, String uv, String cell, int stream) {
        // Use the production fetch, varyings and shading in both arms. Capture reports the
        // fetched texel before alpha discard, including fragments that the cutout rejects.
        return source.replace("void main() {", """
                layout(std430, set = 0, binding = %d) buffer SampledTexelEntries {
                    uvec4 sampledTexelEntries[];
                };
                void main() {
                """.formatted(SampledTexelCapture.CAPTURE_BINDING).stripTrailing())
                .replace("    if (texel.a < fog.alphaCutoff) discard;", """
                            {
                                ivec2 px = ivec2(gl_FragCoord.xy);
                                if (px.x >= 0 && px.y >= 0 && px.x < 2048 && px.y < 2048) {
                                    %s
                                    sampledTexelEntries[px.y * 2048 + px.x] = uvec4(
                                            uint(cell.x) | (uint(cell.y) << 16u),
                                            packUnorm4x8(texel),
                                            floatBitsToUint(textureQueryLod(atlas, %s).x),
                                            %du);
                                }
                            }
                            if (texel.a < fog.alphaCutoff) discard;
                        """.formatted(cell, uv, stream).stripTrailing());
    }
}
