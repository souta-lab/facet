package org.soutalab.facet.core.glcompat;

import java.lang.foreign.MemorySegment;

import org.soutalab.facet.core.shader.SpirvModuleBundle;

/**
 * Interface 3's bottom surface (design V040-FINAL-PLAN section 2.3): facet's own Vulkan 1.3 sink
 * for the direct-GL converter lane. This deliberately replaces the supplier's 276-declaration
 * per-GL-function backend SPI with a small cohesive surface bundled at Vulkan's granularity -
 * submit a draw under a complete state, dispatch a compute program, and four operation groups
 * (textures, buffers, framebuffers, shaders) that share the HAL's single texture table, slab pool,
 * transient-attachment slab and SPIR-V compiler.
 * <p>
 * The sink is the only way the converter lane reaches the GPU. The non-terrain lane never calls
 * it (interface 3 contract, clause 2): shared state travels through the
 * {@code LightStateRegister}, not through here.
 */
public interface DirectGlVulkanSink {

    /**
     * Submits one draw: binds the pipeline for {@code state} (state-hash cached), the vertex span
     * and - for an indexed command - the index span, and records the draw into the frame's current
     * rendering. When the state's render target is the one already being rendered into, recording
     * continues in place; otherwise the sink routes the draw through an isolated side target of
     * the transient-attachment slab, so a mod's custom framebuffer never hijacks the frame's
     * main structure.
     */
    void submitDraw(DirectGlDrawState state, VertexBindingSpan vertices, IndexSpan indices, DrawCommand draw);

    /** Dispatches a converted compute program with the given workgroup counts. */
    void dispatchCompute(ComputeProgramHandle program, int groupsX, int groupsY, int groupsZ);

    /**
     * Records one guest memory barrier - GL's {@code glMemoryBarrier} bitmask, in GL's bit
     * numbering - into the frame's current command buffer, so the accesses the named bits
     * cover are ordered and visible across the converter's dispatches and draws exactly as
     * the guest's barrier orders them in GL. The default records nothing: a sink with no
     * command stream of its own has nothing to order.
     */
    default void memoryBarrier(int barrierBits) {
    }

    /**
     * Which path filled the capture mirror for one guest GL texture name, and at
     * what size ({@code source@WxH} / {@code unfilled@WxH} / {@code no-entry} /
     * {@code published-image@WxH}) - the draw-time registry census the
     * sampler-resolve readout carries beside each sampler's branch bit
     * (q-facet-v040-1084). Read-only; the pixel content itself is summarised at
     * fill time and is not kept for this query. The default serves nothing, for
     * sinks with no capture registry of their own.
     */
    default String facet$mirrorSourceFor(int glTextureId) {
        return "no-entry";
    }

    /**
     * Pushes the converter's current extended fixed state (called when any field changes): the
     * fixed-function parameters finer than the {@code RenderStateKey} - blend factors, depth and
     * stencil functions, viewport and scissor rectangles. The sink folds them into its pipeline
     * cache key and its per-draw dynamic state.
     */
    void setExtendedFixedState(ExtendedFixedState state);

    TextureOps textureOps();

    BufferOps bufferOps();

    FramebufferOps framebufferOps();

    ShaderOps shaderOps();

    /**
     * The dimensionality of one sampled image, declared once per texture and once per
     * program sampler. The sink matches the two at draw time: a sampler whose declared
     * dimension disagrees with the bound image's is a counted refusal, never a descriptor
     * whose view type the shader does not expect (VUID-vkCmdDraw/Dispatch-viewType-07752).
     */
    enum TextureDim {
        TEX_1D, TEX_2D, TEX_3D
    }

    /**
     * The full creation shape of a sink-held sampled image (the R-355/R-356 seat: 1D and
     * 3D textures and BC-compressed 2D textures, which the bindless 2D table cannot
     * carry). {@code vkFormat} is a VkFormat value carried opaquely, the same convention
     * this contract uses for buffer usage flags. {@code mipLevels} of 0 asks the sink for
     * the full chain down to 1 texel on the longest axis. {@code compressed} marks a
     * block-compressed format: uploads then arrive as whole blocks, already in the
     * format's byte shape, and are never converted or mip-regenerated sink-side.
     */
    record TextureSpec(TextureDim dim, int width, int height, int depth, int vkFormat,
                       int mipLevels, boolean compressed) {
    }

    /** One rectangular sub-volume of a texture: a mip level and the extent written into it. */
    record TextureRegion(int level, int x, int y, int z, int width, int height, int depth) {
    }

    /**
     * The guest's sampler state for one texture, in the converter's own terms: filter
     * booleans split the way GL splits them (the min filter's mipmap mode is separate
     * from its linearity), and the wrap modes ride as GL enum values carried opaquely
     * (GL_REPEAT = 0x2901, GL_CLAMP_TO_EDGE = 0x812F, GL_MIRRORED_REPEAT = 0x8370,
     * GL_CLAMP_TO_BORDER = 0x812D) for the sink to translate. The border colour rides as
     * its four recorded float components (#2760), so it is part of the record's equality -
     * and therefore of every sampler cache key built on it. The recorded LOD range, LOD
     * bias and anisotropy request ride the same way, as the guest's raw
     * {@code GL_TEXTURE_MIN_LOD} / {@code GL_TEXTURE_MAX_LOD} / {@code GL_TEXTURE_LOD_BIAS} /
     * {@code GL_TEXTURE_MAX_ANISOTROPY_EXT} values; resolving them against the image's
     * written reach and the device limits is the sink's seat, exactly as the mirror route
     * resolves them where its sampler is built. {@link #DEFAULT} is GL's
     * own initial state: LINEAR magnification, NEAREST_MIPMAP_LINEAR minification,
     * REPEAT wrap on every axis, transparent-black border, LOD range -1000..1000,
     * bias 0, anisotropy 1.
     */
    record SamplerParams(boolean magLinear, boolean minLinear, boolean mipmapEnabled,
                         boolean mipmapLinear, int wrapS, int wrapT, int wrapR,
                         float borderRed, float borderGreen, float borderBlue, float borderAlpha,
                         float minLod, float maxLod, float lodBias, float maxAnisotropy) {

        /** The pre-LOD-range shape: GL's initial LOD range, bias and anisotropy. */
        public SamplerParams(boolean magLinear, boolean minLinear, boolean mipmapEnabled,
                             boolean mipmapLinear, int wrapS, int wrapT, int wrapR,
                             float borderRed, float borderGreen, float borderBlue, float borderAlpha) {
            this(magLinear, minLinear, mipmapEnabled, mipmapLinear, wrapS, wrapT, wrapR,
                    borderRed, borderGreen, borderBlue, borderAlpha,
                    -1000.0f, 1000.0f, 0.0f, 1.0f);
        }

        /** The pre-border-colour shape: GL's initial transparent-black border. */
        public SamplerParams(boolean magLinear, boolean minLinear, boolean mipmapEnabled,
                             boolean mipmapLinear, int wrapS, int wrapT, int wrapR) {
            this(magLinear, minLinear, mipmapEnabled, mipmapLinear, wrapS, wrapT, wrapR,
                    0.0f, 0.0f, 0.0f, 0.0f);
        }

        public static final SamplerParams DEFAULT =
                new SamplerParams(true, false, true, true, 0x2901, 0x2901, 0x2901);
    }

    /** Texture operations against the HAL's single bindless texture table. Ids are table ids. */
    interface TextureOps {

        /** Creates a 2D texture and returns its table id. */
        long createTexture2D(int width, int height, int format, int mipLevels);

        /** Writes pixels into one mip level of a texture. */
        void writeTexture(long textureId, int level, int x, int y, int width, int height, MemorySegment pixels);

        /**
         * Creates a sink-held sampled image of the given shape and returns its id, or 0
         * when the device cannot serve the shape (an unsupported format is the expected
         * case: the caller answers with its counted refusal). The default serves nothing,
         * for sinks that carry only the 2D table.
         */
        default long createTexture(TextureSpec spec) {
            return 0L;
        }

        /**
         * Writes one region of a texture created through {@link #createTexture}: the
         * bytes are already in the image's own format (RGBA8 for the uncompressed
         * shapes, whole blocks for a compressed one). The default serves nothing.
         */
        default void uploadTextureRegion(long textureId, TextureRegion region, MemorySegment data) {
        }

        /**
         * Records the guest's sampler parameters for a texture created through
         * {@link #createTexture}. The default serves nothing, for sinks whose textures
         * carry no guest sampler state of their own.
         */
        default void setTextureSamplerParams(long textureId, SamplerParams params) {
        }

        /**
         * Regenerates the texture's mip chain from its level 0 (glGenerateMipmap).
         * The default serves nothing, for sinks whose textures carry no chain.
         */
        default void generateMipmap(long textureId) {
        }

        /**
         * Records the guest's GL_TEXTURE_MAX_LEVEL for the texture, capping how
         * deep its sampler may read. The default serves nothing.
         */
        default void setTextureMaxLevel(long textureId, int maxLevel) {
        }

        void destroyTexture(long textureId);
    }

    /** Buffer operations against the HAL's slab pool. Ids are buffer handles. */
    interface BufferOps {

        /** Creates a buffer of the given size and usage flags (VkBufferUsageFlags, carried opaquely). */
        long createBuffer(long sizeBytes, int usageFlags);

        /**
         * Creates a buffer for streamed uploads: converter-owned bytes (re-packed
         * vertex ranges, rebased index lists) that land at distinct offsets through
         * {@link #writeBuffer} and are retired together by destroying the buffer.
         * Uploads sharing one stream buffer must never share bytes - a draw reads
         * its slice at frame execution time, so a later upload writing over an
         * earlier draw's slice corrupts it (glprobe seat 3); the converter keeps
         * slices disjoint by offset and retires the whole buffer when it fills.
         * The distinction from {@link #createBuffer} - a guest buffer, destroyed by
         * the guest's own delete - is provenance only: a sink may account the two
         * lifetimes separately (the capture-hold lifetime pin reads it when a held
         * draw's buffer is found dead), and the default keeps the two seats one.
         */
        default long createStreamBuffer(long sizeBytes, int usageFlags) {
            return createBuffer(sizeBytes, usageFlags);
        }

        void writeBuffer(long bufferId, long offsetBytes, MemorySegment data);

        /**
         * Reads bytes back from a sink buffer into {@code destination} (e.g. after a GPU
         * compute dispatch wrote to a storage buffer that the CPU indirect decoder or
         * guest readback is about to inspect). Flushes any pending compute work targeting
         * the buffer before copying. Returns {@code true} when {@code destination} was
         * filled, or {@code false} when the sink cannot read back the buffer.
         */
        default boolean readBuffer(long bufferId, long offsetBytes, MemorySegment destination) {
            return false;
        }

        void destroyBuffer(long bufferId);
    }

    // Framebuffer aspect bits. These belong to the Java contract, independent of the GL mask.
    int COLOR_ASPECT = 1;
    int DEPTH_ASPECT = 2;
    int STENCIL_ASPECT = 4;

    /**
     * Clear values and an optional rectangle in framebuffer coordinates.
     * {@code colorWriteMask} is the guest's {@code glColorMask} as channel bits
     * (R=1, G=2, B=4, A=8): the buffer writemasks affect {@code glClear} and
     * {@code glClearBuffer*} alike, so a partial mask must reach the sink - a
     * native attachment clear erases every channel and would destroy the
     * masked-off ones (the Lane 3 masked-clear seat, q-facet-v040-1150).
     * {@code stencilWriteMask} is the guest's front {@code glStencilMask} folded to
     * the stencil bits (0x00-0xFF) for the same reason: a partial mask must not let
     * a native clear erase the masked-off stencil bits (q-facet-v040-1153).
     * {@code colorAttachment} names the one draw-buffer slot a
     * {@code glClearBufferfv(GL_COLOR, drawBuffer, ...)} clear lands on, or
     * is negative for {@code glClear}, which clears every enabled draw
     * buffer (q-facet-v040-1155).
     */
    record ClearSpec(int clearMask, float r, float g, float b, float a, float depth, int stencil,
                     boolean scissorEnabled, int scissorX, int scissorY, int scissorWidth, int scissorHeight,
                     int colorWriteMask, int stencilWriteMask, int colorAttachment) {

        /** A clear of every draw buffer under explicit colour and stencil write masks. */
        public ClearSpec(int clearMask, float r, float g, float b, float a, float depth, int stencil,
                         boolean scissorEnabled, int scissorX, int scissorY, int scissorWidth,
                         int scissorHeight, int colorWriteMask, int stencilWriteMask) {
            this(clearMask, r, g, b, a, depth, stencil, scissorEnabled, scissorX, scissorY,
                    scissorWidth, scissorHeight, colorWriteMask, stencilWriteMask, -1);
        }

        /** A clear under the full colour and stencil write masks, the historical default. */
        public ClearSpec(int clearMask, float r, float g, float b, float a, float depth, int stencil,
                         boolean scissorEnabled, int scissorX, int scissorY, int scissorWidth,
                         int scissorHeight) {
            this(clearMask, r, g, b, a, depth, stencil, scissorEnabled, scissorX, scissorY,
                    scissorWidth, scissorHeight, 0xF, 0xFF, -1);
        }

        /** A clear under a colour write mask and the full stencil write mask. */
        public ClearSpec(int clearMask, float r, float g, float b, float a, float depth, int stencil,
                         boolean scissorEnabled, int scissorX, int scissorY, int scissorWidth,
                         int scissorHeight, int colorWriteMask) {
            this(clearMask, r, g, b, a, depth, stencil, scissorEnabled, scissorX, scissorY,
                    scissorWidth, scissorHeight, colorWriteMask, 0xFF, -1);
        }
    }

    /** Ordered rectangle endpoints in framebuffer coordinates; reversing an axis mirrors the image. */
    record BlitRegion(int srcX0, int srcY0, int srcX1, int srcY1,
                      int dstX0, int dstY0, int dstX1, int dstY1, int aspectMask, boolean linearFilter) {
    }

    /** Framebuffer operations: a mod's custom FBO becomes an isolated transient-slab target. */
    interface FramebufferOps {

        /**
         * Creates a framebuffer over existing texture ids and returns its target id. The
         * colour array is in attachment-point order: entry {@code i} is the texture bound at
         * the guest's colour attachment point {@code i}, or 0 where that point has no image.
         */
        long createFramebuffer(long[] colorTextureIds, long depthTextureId, int width, int height);

        /**
         * Declares a framebuffer's current draw-buffer routing, resolved from the guest's
         * {@code glDrawBuffers} state by the executor: entry {@code i} is the attachment
         * point (an index into the {@link #createFramebuffer} colour array) that fragment
         * output location {@code i} lands on, or -1 where the guest's draw buffer is
         * {@code GL_NONE} and the output is discarded. Fragment outputs past the routing's
         * length are discarded. The executor pushes the routing once after creation and
         * whenever the guest's draw buffers change; the sink validates it at draw time and
         * answers a routing that names a point with no image as a counted refusal, never
         * as a silent fall back to point 0. A null or empty routing changes nothing.
         */
        default void setDrawBuffers(long framebufferId, int[] attachmentPoints) {}

        void destroyFramebuffer(long framebufferId);

        void clearFramebuffer(long framebufferId, ClearSpec spec);

        void blitFramebuffer(long srcFramebufferId, long dstFramebufferId, BlitRegion region);

        /**
         * The primitive form of {@link #blitFramebuffer(long, long, BlitRegion)} (#1822
         * next76): the same ten region values carried as parameters, for callers on the
         * per-frame path. The default materialises the record and delegates, so an
         * implementation that only knows the record form serves both; an implementation
         * whose blit consumes the region synchronously overrides this form and never
         * materialises the record at all.
         */
        default void blitFramebuffer(long srcFramebufferId, long dstFramebufferId,
                                     int srcX0, int srcY0, int srcX1, int srcY1,
                                     int dstX0, int dstY0, int dstX1, int dstY1,
                                     int aspectMask, boolean linearFilter) {
            blitFramebuffer(srcFramebufferId, dstFramebufferId, new BlitRegion(
                    srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1,
                    aspectMask, linearFilter));
        }
    }

    /** Shader operations: conversion output (SPIR-V bundles) becomes sink-owned programs. */
    interface ShaderOps {

        /** Compiles and links a program from a stage bundle; returns its graphics program handle. */
        long createProgram(SpirvModuleBundle bundle);

        /** Compiles a compute program; returns its handle for {@link DirectGlVulkanSink#dispatchCompute}. */
        ComputeProgramHandle createComputeProgram(SpirvModuleBundle bundle);

        /** Accepts the current std140 block. The caller retains the bytes after this call returns. */
        default void uploadUniforms(long programHandle, MemorySegment values) {}

        void destroyProgram(long programHandle);

        /** Declares a sink program's vertex attributes, in the converter's canonical packing. */
        void registerProgramAttribs(long programHandle, AttribDesc[] attribs);

        /** Supplies the linked shader's resource requirements before its first draw. */
        default void registerProgramResources(long programHandle, int samplerCount, int fragmentOutputs) {}

        /**
         * Declares the dimension of each of a linked program's samplers, in the same
         * binding order {@link #setProgramSamplerTextures} resolves: a null entry (or a
         * null array) names a sampler with no sampled-image dimension of its own (a cube
         * sampler, say), which the sink's dimension guard leaves alone. The converter
         * computes the table once at link time, so the draw path reads an array instead
         * of re-deriving dimensions from GLSL type strings per draw. The default serves
         * nothing, for sinks that resolve no sampled images.
         */
        default void registerProgramSamplers(long programHandle, TextureDim[] samplerDims) {}

        /** Supplies resolved sink texture names in the linked program's sampler-binding order. */
        default void setProgramSamplerTextures(long programHandle, long[] textures) {}

        /**
         * Declares a linked program's named uniform/buffer blocks, in the translator's table
         * order: each block's Vulkan seat (set, binding) and whether it is shader storage.
         * A program with no named blocks never receives this call (or receives an empty
         * table) and keeps the shared pipeline layout and the cached uniform set exactly.
         */
        default void registerProgramBlocks(long programHandle, BlockDesc[] blocks) {}

        /**
         * Supplies the guest buffer currently bound for each of the program's blocks, in the
         * same table order {@link #registerProgramBlocks} declared: resolved by the executor
         * before every draw, the way sampler textures are, so a guest rebind between draws
         * takes effect on the next draw. A {@code bufferHandle} of 0 names no buffer: the
         * block reads through the sink's zero stand-in.
         */
        default void setProgramBlockBuffers(long programHandle, BlockBufferDesc[] buffers) {}
    }

    /** One vertex attribute of a converted program: its location and its Vulkan format. */
    record AttribDesc(int location, int vkFormat) {
    }

    /**
     * One named uniform/buffer block of a converted program, at the seat the translator
     * assigned it: {@code storage} distinguishes a shader storage block (GL {@code buffer})
     * from a uniform block; {@code set} and {@code binding} are the Vulkan descriptor seat
     * the translated shader declares.
     */
    record BlockDesc(String name, boolean storage, int set, int binding) {
    }

    /**
     * One block's resolved guest buffer for a draw: {@code blockIndex} is the block's index
     * in the table {@link ShaderOps#registerProgramBlocks} declared, {@code bufferHandle} a
     * sink buffer id (0 = nothing bound), and {@code offsetBytes}/{@code sizeBytes} the
     * guest's bound range within it - a {@code sizeBytes} of -1 is the whole buffer, the
     * {@code glBindBufferBase} form.
     */
    record BlockBufferDesc(int blockIndex, long bufferHandle, long offsetBytes, long sizeBytes) {
    }

    /**
     * The fixed state the {@code RenderStateKey} does not pack: blend factors and equations,
     * depth and stencil functions, polygon offset, logic op, front face, and the dynamic
     * viewport/scissor/line-width values. {@code hash} folds every pipeline-relevant field; the
     * dynamic values ride along for the record step but are excluded from the hash by the
     * caller's convention (they are set per draw, not baked into pipelines). The point size
     * rides in that same dynamic family: the sink pushes it as a push constant per draw, so it
     * must reach the sink with the state (a change re-pushes the state through the record's
     * equality) but must never enter {@code hash} - folding a per-draw value into the pipeline
     * cache key would rebuild pipelines on every glPointSize call.
     * Negative scissor dimensions represent an unset box; zero dimensions are an empty box.
     * <p>
     * The enum-valued fields carry Vulkan enum values as plain ints (the same opaque carrying
     * this contract already uses for buffer usage flags and texture formats), so this core type
     * stays free of any Vulkan binding dependency. The {@link #DEFAULT} constants below are the
     * Vulkan values: blend factor ZERO = 0 / ONE = 1, blend op ADD = 0, compare op
     * LESS = 1 / ALWAYS = 7, logic op COPY = 3, stencil op KEEP = 0.
     */
    record ExtendedFixedState(
            int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
            int blendEquationRgb, int blendEquationAlpha,
            float blendConstantR, float blendConstantG, float blendConstantB, float blendConstantA,
            int depthFunc, int logicOp,
            int stencilFunc, int stencilRef, int stencilFuncMask, int stencilWriteMask,
            int stencilFail, int stencilDepthFail, int stencilPass,
            int backStencilFunc, int backStencilRef, int backStencilFuncMask, int backStencilWriteMask,
            int backStencilFail, int backStencilDepthFail, int backStencilPass,
            boolean frontFaceCcw, boolean polygonOffsetFillEnabled,
            boolean polygonOffsetLineEnabled, boolean polygonOffsetPointEnabled,
            float polygonOffsetFactor, float polygonOffsetUnits,
            int viewportX, int viewportY, int viewportWidth, int viewportHeight,
            boolean scissorTestEnabled,
            int scissorX, int scissorY, int scissorWidth, int scissorHeight,
            float lineWidth, float depthRangeNear, float depthRangeFar, float pointSize,
            java.util.List<AttachmentBlend> perAttachmentBlend, long hash) {

        /**
         * One colour attachment's blend state (Vulkan enum values as plain ints, like the
         * enclosing record): the per-draw-buffer form of the uniform fields above, from
         * {@code glEnablei(GL_BLEND, i)} / {@code glBlendFuncSeparatei} /
         * {@code glBlendEquationSeparatei} / {@code glColorMaski} (whose per-buffer
         * {@code colorWriteMask} rides here, q-1224). {@code perAttachmentBlend} is empty while every
         * buffer follows the uniform state - the common case, and the only form a device
         * without {@code independentBlend} may serve - and otherwise holds one entry per
         * attachment slot (eight, the renderer's attachment ceiling), so a slot the guest
         * never wrote still carries its resolved state rather than a fallback guess.
         */
        public record AttachmentBlend(boolean blendEnable, int srcRgb, int dstRgb,
                                      int srcAlpha, int dstAlpha,
                                      int equationRgb, int equationAlpha, int colorWriteMask) {
        }

        /** GL's defaults, translated: ONE/ZERO blend, LESS depth, KEEP/KEEP/KEEP stencil. */
        public static final ExtendedFixedState DEFAULT = of(
                1, 0,
                1, 0,
                0, 0,
                0.0f, 0.0f, 0.0f, 0.0f,
                1,
                3,
                7, 0, 0xFFFFFFFF, 0xFFFFFFFF,
                0, 0,
                0,
                7, 0, 0xFFFFFFFF, 0xFFFFFFFF,
                0, 0,
                0,
                true, false, 0.0f, 0.0f,
                0, 0, 0, 0, false, 0, 0, -1, -1, 1.0f, 0.0f, 1.0f, 1.0f);

        public static ExtendedFixedState of(
                int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                int blendEquationRgb, int blendEquationAlpha,
                float blendConstantR, float blendConstantG, float blendConstantB, float blendConstantA,
                int depthFunc, int logicOp,
                int stencilFunc, int stencilRef, int stencilFuncMask, int stencilWriteMask,
                int stencilFail, int stencilDepthFail, int stencilPass,
                int backStencilFunc, int backStencilRef, int backStencilFuncMask, int backStencilWriteMask,
                int backStencilFail, int backStencilDepthFail, int backStencilPass,
                boolean frontFaceCcw, boolean polygonOffsetFillEnabled,
                float polygonOffsetFactor, float polygonOffsetUnits,
                int viewportX, int viewportY, int viewportWidth, int viewportHeight,
                boolean scissorTestEnabled,
                int scissorX, int scissorY, int scissorWidth, int scissorHeight,
                float lineWidth, float depthRangeNear, float depthRangeFar, float pointSize) {
            return of(srcRgb, dstRgb, srcAlpha, dstAlpha, blendEquationRgb, blendEquationAlpha,
                    blendConstantR, blendConstantG, blendConstantB, blendConstantA, depthFunc, logicOp,
                    stencilFunc, stencilRef, stencilFuncMask, stencilWriteMask,
                    stencilFail, stencilDepthFail, stencilPass,
                    backStencilFunc, backStencilRef, backStencilFuncMask, backStencilWriteMask,
                    backStencilFail, backStencilDepthFail, backStencilPass,
                    frontFaceCcw, polygonOffsetFillEnabled, polygonOffsetFactor, polygonOffsetUnits,
                    viewportX, viewportY, viewportWidth, viewportHeight, scissorTestEnabled,
                    scissorX, scissorY, scissorWidth, scissorHeight, lineWidth,
                    depthRangeNear, depthRangeFar, pointSize, java.util.List.of());
        }

        /** The same state with the per-attachment blend form attached (empty = uniform). */
        public static ExtendedFixedState of(
                int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                int blendEquationRgb, int blendEquationAlpha,
                float blendConstantR, float blendConstantG, float blendConstantB, float blendConstantA,
                int depthFunc, int logicOp,
                int stencilFunc, int stencilRef, int stencilFuncMask, int stencilWriteMask,
                int stencilFail, int stencilDepthFail, int stencilPass,
                int backStencilFunc, int backStencilRef, int backStencilFuncMask, int backStencilWriteMask,
                int backStencilFail, int backStencilDepthFail, int backStencilPass,
                boolean frontFaceCcw, boolean polygonOffsetFillEnabled,
                float polygonOffsetFactor, float polygonOffsetUnits,
                int viewportX, int viewportY, int viewportWidth, int viewportHeight,
                boolean scissorTestEnabled,
                int scissorX, int scissorY, int scissorWidth, int scissorHeight,
                float lineWidth, float depthRangeNear, float depthRangeFar, float pointSize,
                java.util.List<AttachmentBlend> perAttachmentBlend) {
            return of(srcRgb, dstRgb, srcAlpha, dstAlpha, blendEquationRgb, blendEquationAlpha,
                    blendConstantR, blendConstantG, blendConstantB, blendConstantA, depthFunc, logicOp,
                    stencilFunc, stencilRef, stencilFuncMask, stencilWriteMask,
                    stencilFail, stencilDepthFail, stencilPass,
                    backStencilFunc, backStencilRef, backStencilFuncMask, backStencilWriteMask,
                    backStencilFail, backStencilDepthFail, backStencilPass,
                    frontFaceCcw, polygonOffsetFillEnabled, false, false,
                    polygonOffsetFactor, polygonOffsetUnits,
                    viewportX, viewportY, viewportWidth, viewportHeight, scissorTestEnabled,
                    scissorX, scissorY, scissorWidth, scissorHeight, lineWidth,
                    depthRangeNear, depthRangeFar, pointSize, perAttachmentBlend);
        }

        /**
         * The full form (#1822): GL keeps one polygon-offset enable per polygon mode
         * (GL_POLYGON_OFFSET_FILL / _LINE / _POINT), and the sink applies the one matching the
         * key's polygon mode. The shorter forms carry the fill enable alone (line/point off).
         */
        public static ExtendedFixedState of(
                int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                int blendEquationRgb, int blendEquationAlpha,
                float blendConstantR, float blendConstantG, float blendConstantB, float blendConstantA,
                int depthFunc, int logicOp,
                int stencilFunc, int stencilRef, int stencilFuncMask, int stencilWriteMask,
                int stencilFail, int stencilDepthFail, int stencilPass,
                int backStencilFunc, int backStencilRef, int backStencilFuncMask, int backStencilWriteMask,
                int backStencilFail, int backStencilDepthFail, int backStencilPass,
                boolean frontFaceCcw, boolean polygonOffsetFillEnabled,
                boolean polygonOffsetLineEnabled, boolean polygonOffsetPointEnabled,
                float polygonOffsetFactor, float polygonOffsetUnits,
                int viewportX, int viewportY, int viewportWidth, int viewportHeight,
                boolean scissorTestEnabled,
                int scissorX, int scissorY, int scissorWidth, int scissorHeight,
                float lineWidth, float depthRangeNear, float depthRangeFar, float pointSize,
                java.util.List<AttachmentBlend> perAttachmentBlend) {
            long hash = 0x9E3779B97F4A7C15L;
            int[] fields = {srcRgb, dstRgb, srcAlpha, dstAlpha, blendEquationRgb, blendEquationAlpha,
                    depthFunc, logicOp, stencilFunc, stencilRef, stencilFuncMask, stencilWriteMask,
                    stencilFail, stencilDepthFail, stencilPass,
                    backStencilFunc, backStencilRef, backStencilFuncMask, backStencilWriteMask,
                    backStencilFail, backStencilDepthFail, backStencilPass, frontFaceCcw ? 1 : 0, polygonOffsetFillEnabled ? 1 : 0,
                    polygonOffsetLineEnabled ? 1 : 0, polygonOffsetPointEnabled ? 1 : 0,
                    Float.floatToIntBits(polygonOffsetFactor), Float.floatToIntBits(polygonOffsetUnits),
                    Float.floatToIntBits(blendConstantR), Float.floatToIntBits(blendConstantG),
                    Float.floatToIntBits(blendConstantB), Float.floatToIntBits(blendConstantA)};
            for (int field : fields) {
                hash = (hash ^ field) * 0xBF58476D1CE4E5B9L;
                hash ^= hash >>> 27;
            }
            // The per-attachment form is pipeline state exactly like the uniform fields:
            // a buffer whose factors or enable differ must not reuse the uniform pipeline.
            for (AttachmentBlend attachment : perAttachmentBlend) {
                int[] attachmentFields = {attachment.blendEnable() ? 1 : 0, attachment.srcRgb(),
                        attachment.dstRgb(), attachment.srcAlpha(), attachment.dstAlpha(),
                        attachment.equationRgb(), attachment.equationAlpha(),
                        attachment.colorWriteMask()};
                for (int field : attachmentFields) {
                    hash = (hash ^ field) * 0xBF58476D1CE4E5B9L;
                    hash ^= hash >>> 27;
                }
            }
            return new ExtendedFixedState(srcRgb, dstRgb, srcAlpha, dstAlpha, blendEquationRgb,
                    blendEquationAlpha, blendConstantR, blendConstantG, blendConstantB, blendConstantA,
                    depthFunc, logicOp, stencilFunc, stencilRef, stencilFuncMask, stencilWriteMask,
                    stencilFail, stencilDepthFail, stencilPass,
                    backStencilFunc, backStencilRef, backStencilFuncMask, backStencilWriteMask,
                    backStencilFail, backStencilDepthFail, backStencilPass,
                    frontFaceCcw, polygonOffsetFillEnabled, polygonOffsetLineEnabled, polygonOffsetPointEnabled,
                    polygonOffsetFactor, polygonOffsetUnits, viewportX, viewportY, viewportWidth, viewportHeight,
                    scissorTestEnabled,
                    scissorX, scissorY, scissorWidth, scissorHeight, lineWidth,
                    depthRangeNear, depthRangeFar, pointSize,
                    java.util.List.copyOf(perAttachmentBlend), hash);
        }

        /** A copy with only the dynamic viewport/scissor/line-width/depth-range values replaced. */
        public ExtendedFixedState withDynamic(int viewportX, int viewportY, int viewportWidth,
                                              int viewportHeight, int scissorX, int scissorY,
                                              int scissorWidth, int scissorHeight, float lineWidth,
                                              float depthRangeNear, float depthRangeFar) {
            return new ExtendedFixedState(srcRgb, dstRgb, srcAlpha, dstAlpha, blendEquationRgb,
                    blendEquationAlpha, blendConstantR, blendConstantG, blendConstantB, blendConstantA,
                    depthFunc, logicOp, stencilFunc, stencilRef, stencilFuncMask, stencilWriteMask,
                    stencilFail, stencilDepthFail, stencilPass,
                    backStencilFunc, backStencilRef, backStencilFuncMask, backStencilWriteMask,
                    backStencilFail, backStencilDepthFail, backStencilPass,
                    frontFaceCcw, polygonOffsetFillEnabled, polygonOffsetLineEnabled, polygonOffsetPointEnabled,
                    polygonOffsetFactor, polygonOffsetUnits, viewportX, viewportY, viewportWidth, viewportHeight,
                    scissorTestEnabled,
                    scissorX, scissorY, scissorWidth, scissorHeight, lineWidth,
                    depthRangeNear, depthRangeFar, pointSize, perAttachmentBlend, hash);
        }
    }
}
