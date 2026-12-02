/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.model.TextureType;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;
import org.soutalab.facet.shader.shaderpack.texture.CustomTextureData;
import org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData;
import org.soutalab.facet.shader.texture.mipmap.CustomMipmapGenerator;
import org.soutalab.facet.shader.texture.mipmap.PixelImage;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.hal.TransientAttachmentSlab;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.foreign.ValueLayout;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.lwjgl.vulkan.VK13.*;

/**
 * The executor's own texture model: the upload path {@link TextureType} deliberately does not
 * carry. Pack custom textures (PNG and raw) become Vulkan images here at activation time,
 * through a staging buffer and one-shot submissions; mip chains come from the pack model's
 * {@link CustomMipmapGenerator} contract when a generator applies, never from a GL call.
 * Also owns the samplers the descriptor manager binds and the 1x1 fallback texture used for
 * names the frame environment cannot resolve (atlas, lightmap, noise).
 * <p>
 * Every image created here is a sub-allocation of this class's own
 * {@link TransientAttachmentSlab} (the {@link PackAttachments} housing): no
 * texture carries a dedicated device-memory allocation of its own.
 */
final class PackTextures implements AutoCloseable {

    /** A resolved texture: everything a combined-image-sampler descriptor write needs. */
    record TextureImage(long image, long imageView, long sampler) {
    }

    private static final class OwnedImage {
        long image;
        long view;
        TransientAttachmentSlab.Allocation allocation;
    }

    private final VulkanContext context;
    private final PackSubmitter submitter;
    private final TransientAttachmentSlab slab;
    private final List<OwnedImage> ownedImages = new ArrayList<>();
    private final Map<String, Long> samplers = new LinkedHashMap<>();
    private final Map<String, TextureImage> customTextures = new LinkedHashMap<>();
    /**
     * Stage-scoped custom textures (hunt H3-05 evidence 3): the executor used
     * to flatten every stage's declarations into {@link #customTextures}, so
     * two stages declaring the same sampler name collided last-wins, and a
     * stage's override of a render target name ({@code texture.composite.
     * colortex7} in BSL) could not be honoured per stage at all. Stage tables
     * are consulted before the flat map and before the frame's attachments.
     */
    private final Map<org.soutalab.facet.shader.shaderpack.texture.TextureStage,
            Map<String, TextureImage>> stageCustomTextures = new LinkedHashMap<>();
    /**
     * Names declared as the vanilla lightmap ({@code minecraft:dynamic/
     * lightmap_1}): the data carries no pixels - the frame environment's
     * lightmap answers these names at resolve time.
     */
    private final java.util.Set<String> lightmapMarkerNames = new java.util.HashSet<>();
    private TextureImage fallback;
    private TextureImage flatNormals;
    private TextureImage zeroSpecular;

    // The iris_centerDepthSmooth supply (diagnosis T0-5d): a dedicated 1x1 float
    // image whose single texel carries the frame state's smoothed centre depth.
    // The descriptor is written once per program; only the texel content is
    // re-uploaded, and only when the value actually changes. The re-upload is
    // recorded into the frame's own command buffer (ledger R-214): the supply
    // seat only marks the value pending, and the executor records the transfer
    // at the head of the frame, so no synchronous submission ever sits on the
    // frame path. The staging cells are per command-buffer slot - one 4-byte
    // cell per frame in flight in a single buffer, the same discipline
    // PackCenterDepthSampler's readback cells follow: a slot's cell is written
    // again only after the frame owner has waited on that slot.
    private final int framesInFlight;
    private OwnedImage centerDepthOwned;
    private TextureImage centerDepthTexture;
    private float centerDepthValue = Float.NaN;
    private boolean centerDepthUploaded;
    private boolean centerDepthUploadPending;
    private PackGpuBuffer centerDepthStaging;

    // The supply seat's verify readings (Wave 4 smoke pack section 4): the last
    // value the executor supplied from the frame state - mirrored at the supply
    // seat itself, so the summary prints the frame state's current value (its
    // standing default, 0.5, until the first frame supplies one) - and the count
    // of real texel uploads, which is how a leg reads the re-upload frequency
    // the change-only upload discipline produces. Exposure only: neither
    // reading feeds back into the supply.
    private static volatile float lastCenterDepthSmooth = 0.5f;
    private static final AtomicLong CENTER_DEPTH_UPLOADS = new AtomicLong();

    /** The frame state's current smoothed centre depth, as last supplied. */
    static float centerDepthSmoothValue() {
        return lastCenterDepthSmooth;
    }

    /** How many times the centre-depth texel has actually been uploaded. */
    static long centerDepthSmoothUploads() {
        return CENTER_DEPTH_UPLOADS.get();
    }

    // The fallback census (symptom-5 discrimination): every image binding the
    // executor could not resolve - answered with this class's 1x1 white
    // fallback, or, for a storage binding, the storage placeholder - is counted
    // here by the executor's terminal branch, split by why the resolution
    // failed, with the first frame that fell. The terrain gtexture's live
    // hypothesis is NULL_SUPPLY: the environment owns the atlas and lightmap
    // spellings, so an empty answer for one of those names means the frame's
    // supply itself was null (the backend's atlas mirror not yet established).
    // Exposure only: no reading feeds back into the resolution.
    /** Why one image binding fell to the executor's fallback. */
    enum FallbackReason {
        /** The name is environment-owned (atlas / lightmap) and the environment supplied nothing. */
        NULL_SUPPLY,
        /** The name is recorded, but no custom texture, plan target or environment entry answers it. */
        NAME_UNRESOLVED,
        /** The binding carries no recorded name, or the fall matches no supply seat. */
        OTHER
    }

    private static final AtomicLong FALLBACK_TOTAL = new AtomicLong();
    private static final AtomicLong FALLBACK_NULL_SUPPLY = new AtomicLong();
    private static final AtomicLong FALLBACK_NAME_UNRESOLVED = new AtomicLong();
    private static final AtomicLong FALLBACK_OTHER = new AtomicLong();
    private static final AtomicLong FALLBACK_FIRST_FRAME = new AtomicLong(-1L);

    /** Notes one binding's fall to the fallback, from the executor's terminal branch. */
    static void noteFallback(FallbackReason reason, long frameId) {
        FALLBACK_TOTAL.incrementAndGet();
        switch (reason) {
            case NULL_SUPPLY -> FALLBACK_NULL_SUPPLY.incrementAndGet();
            case NAME_UNRESOLVED -> FALLBACK_NAME_UNRESOLVED.incrementAndGet();
            case OTHER -> FALLBACK_OTHER.incrementAndGet();
        }
        FALLBACK_FIRST_FRAME.compareAndSet(-1L, frameId);
    }

    /** How many image bindings have fallen to the fallback, all reasons. */
    static long fallbackTotal() {
        return FALLBACK_TOTAL.get();
    }

    /** How many falls were an environment-owned name the environment supplied nothing for. */
    static long fallbackNullSupply() {
        return FALLBACK_NULL_SUPPLY.get();
    }

    /** How many falls were a recorded name nothing answers. */
    static long fallbackNameUnresolved() {
        return FALLBACK_NAME_UNRESOLVED.get();
    }

    // The raw-refusal census (bug hunt 9, BH9-1): a raw custom texture whose
    // declared shape cannot be materialised byte-for-byte is answered with
    // the shared 1x1 white fallback, but the refusal is recorded here under
    // the texture's name with its reason, and both readings print on the
    // FACET_VERIFY summary. The old silent fallback registered the name as
    // resolved, so the defect never appeared in any instrument.
    private static final AtomicLong RAW_REFUSALS = new AtomicLong();
    /** How many refused names the census keeps (the count itself is unbounded). */
    private static final int RAW_REFUSAL_NAME_CAP = 16;
    private static final List<String> RAW_REFUSAL_NAMES =
            Collections.synchronizedList(new ArrayList<>());

    /** Notes one raw texture's refusal, under its name, with the reason it cannot upload. */
    static void noteRawRefusal(String name, String reason) {
        RAW_REFUSALS.incrementAndGet();
        synchronized (RAW_REFUSAL_NAMES) {
            if (RAW_REFUSAL_NAMES.size() < RAW_REFUSAL_NAME_CAP) {
                RAW_REFUSAL_NAMES.add(name + " (" + reason + ")");
            }
        }
        ShaderLogger.LOGGER.warn("Refusing raw pack texture '{}': {}", name, reason);
    }

    /** How many raw custom textures have been refused at upload. */
    static long rawRefusals() {
        return RAW_REFUSALS.get();
    }

    /** The refused raw textures' names with their reasons (the first few, in refusal order). */
    static List<String> rawRefusalNames() {
        synchronized (RAW_REFUSAL_NAMES) {
            return List.copyOf(RAW_REFUSAL_NAMES);
        }
    }

    /** How many falls match no supply seat (a binding with no recorded name, above all). */
    static long fallbackOther() {
        return FALLBACK_OTHER.get();
    }

    /** The first frame that fell to the fallback, or -1 when no binding has fallen yet. */
    static long fallbackFirstFrame() {
        return FALLBACK_FIRST_FRAME.get();
    }

    PackTextures(VulkanContext context, PackSubmitter submitter, int framesInFlight) {
        this.context = context;
        this.submitter = submitter;
        this.framesInFlight = Math.max(1, framesInFlight);
        int memoryType = context.memoryTypeIndex(0xFFFFFFFF,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, "shader pack textures");
        this.slab = new TransientAttachmentSlab(context.device(), memoryType);
    }

    /** The 1x1 opaque-white texture bound for unresolved texture names. */
    TextureImage fallback() {
        if (fallback == null) {
            fallback = uploadRgba(TextureType.TEXTURE_2D, 1, 1, 1,
                    new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF},
                    VK_FORMAT_R8G8B8A8_UNORM, new TextureFilteringData(false, true), null);
        }
        return fallback;
    }

    /**
     * The default supply for the block atlas's PBR companion {@code normals}:
     * one flat tangent-space normal texel (0.5, 0.5, 1.0, 1.0) - the value a
     * pack samples for a surface with no normal map. No PBR mirror of the
     * atlas exists in this backend, so the executor answers the name with
     * this constant instead of the white fallback: white as a normal map is
     * a diagonal normal (1, 1, 1), which visibly tilts every lit surface.
     * An environment that does supply a real PBR texture is consulted first
     * and wins over this default.
     */
    TextureImage flatNormals() {
        if (flatNormals == null) {
            flatNormals = uploadRgba(TextureType.TEXTURE_2D, 1, 1, 1,
                    new byte[]{(byte) 128, (byte) 128, (byte) 0xFF, (byte) 0xFF},
                    VK_FORMAT_R8G8B8A8_UNORM, new TextureFilteringData(false, true), null);
        }
        return flatNormals;
    }

    /**
     * The default supply for the block atlas's PBR companion {@code specular}:
     * one all-zero texel - no smoothness, no metalness, no emissive - the
     * value a pack samples for a surface with no specular map. Same
     * precedence as {@link #flatNormals()}: an environment supply wins.
     */
    TextureImage zeroSpecular() {
        if (zeroSpecular == null) {
            zeroSpecular = uploadRgba(TextureType.TEXTURE_2D, 1, 1, 1,
                    new byte[]{0, 0, 0, 0},
                    VK_FORMAT_R8G8B8A8_UNORM, new TextureFilteringData(false, true), null);
        }
        return zeroSpecular;
    }

    /**
     * The mip filter of one filtering shape: a blurred (linear) shape samples
     * its mip chain linearly, a nearest shape keeps nearest levels. The mode
     * follows the filtering data instead of being pinned to NEAREST for every
     * sampler - a mipmapped pack texture sampled through a NEAREST-mode
     * sampler shimmers at every level boundary no matter what its filters say.
     */
    static int samplerMipmapMode(TextureFilteringData filtering) {
        return filtering.shouldBlur()
                ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST;
    }

    /**
     * The LOD reach of one sampler shape (issue #429 section 8-4, the sampler
     * LOD pin): a binding whose image carries no mip chain is pinned to level
     * 0, so a plain {@code texture()} - whose implicit derivatives would
     * otherwise be free to select any level the sampler grants - always reads
     * the one level the image actually holds. The sampler's maxLod clamps
     * every LOD-selecting fetch form, so the pin covers textureGrad,
     * textureOffset and explicit textureLod alike, in every stage; before
     * this pin the sampler granted a reach of 16 unconditionally, and level-0
     * correctness rested on every bound view happening to stay single-level
     * rather than on the sampler contract. An image with a generated chain
     * keeps the full reach: its deeper levels are written data (the pack's
     * own mip generation) that a program may legitimately sample.
     */
    static float samplerMaxLod(boolean mipChain) {
        return mipChain ? 16.0f : 0.0f;
    }

    /**
     * A sampler for the given filtering shape (cached; owned for the
     * executor's lifetime). This form serves the seats that cannot know the
     * image the sampler will be paired with, so it keeps the full LOD reach;
     * a seat that resolves a concrete image uses {@link #sampler(
     * TextureFilteringData, boolean, boolean)} and pins the reach to that
     * image's chain.
     */
    long sampler(TextureFilteringData filtering, boolean comparison) {
        return sampler(filtering, comparison, true);
    }

    /** A sampler for the given filtering shape, with the LOD reach of one image's mip chain. */
    long sampler(TextureFilteringData filtering, boolean comparison, boolean mipChain) {
        String key = (filtering.shouldBlur() ? "linear" : "nearest") + "|"
                + (filtering.shouldClamp() ? "clamp" : "repeat") + "|" + comparison
                + "|" + (mipChain ? "chain" : "lod0");
        Long existing = samplers.get(key);
        if (existing != null) {
            return existing;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(filtering.shouldBlur() ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .minFilter(filtering.shouldBlur() ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .mipmapMode(samplerMipmapMode(filtering))
                    .addressModeU(filtering.shouldClamp()
                            ? VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE : VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(filtering.shouldClamp()
                            ? VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE : VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(filtering.shouldClamp()
                            ? VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE : VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .compareEnable(comparison)
                    .compareOp(comparison ? VK_COMPARE_OP_LESS_OR_EQUAL : VK_COMPARE_OP_ALWAYS)
                    .maxLod(samplerMaxLod(mipChain));
            LongBuffer handle = stack.mallocLong(1);
            int result = vkCreateSampler(device, samplerInfo, null, handle);
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateSampler failed: " + result);
            }
            samplers.put(key, handle.get(0));
            return handle.get(0);
        }
    }

    /** Uploads every stage-less pack custom texture. Names resolve through {@link #custom(String)}. */
    void loadCustomTextures(Map<String, CustomTextureData> textures) {
        loadCustomTexturesInto(customTextures, textures);
    }

    /**
     * Uploads one stage's custom textures into that stage's own table (hunt
     * H3-05 evidence 3): a declaration under {@code texture.<stage>.<name>}
     * overrides the same-named render target for that stage's programs only,
     * and never collides with another stage's declaration of the same name.
     */
    void loadCustomTextures(org.soutalab.facet.shader.shaderpack.texture.TextureStage stage,
                            Map<String, CustomTextureData> textures) {
        loadCustomTexturesInto(
                stageCustomTextures.computeIfAbsent(stage, key -> new LinkedHashMap<>()),
                textures);
    }

    private void loadCustomTexturesInto(Map<String, TextureImage> target,
                                        Map<String, CustomTextureData> textures) {
        for (Map.Entry<String, CustomTextureData> entry : textures.entrySet()) {
            CustomTextureData data = entry.getValue();
            if (data instanceof CustomTextureData.PngData png) {
                target.put(entry.getKey(), uploadPng(png));
            } else if (data instanceof CustomTextureData.RawData raw) {
                target.put(entry.getKey(), uploadRaw(entry.getKey(), raw));
            } else if (data instanceof CustomTextureData.LightmapMarker) {
                // No pixels to upload: the name is recorded so the executor can
                // answer it with the frame environment's lightmap.
                lightmapMarkerNames.add(entry.getKey());
            }
            // A ResourceData that reaches this seat was not resolvable through
            // the host bridge at parse time; the name stays unregistered and
            // the binding falls to the fallback, as it did before the bridge.
        }
    }

    TextureImage custom(String name) {
        return customTextures.get(name);
    }

    /**
     * The custom texture answering {@code name} for one stage: the stage's own
     * declaration first, then the stage-less declarations.
     */
    TextureImage customForStage(org.soutalab.facet.shader.shaderpack.texture.TextureStage stage,
                                String name) {
        Map<String, TextureImage> stageTable = stageCustomTextures.get(stage);
        if (stageTable != null) {
            TextureImage staged = stageTable.get(name);
            if (staged != null) {
                return staged;
            }
        }
        return customTextures.get(name);
    }

    /** Whether {@code name} was declared as the vanilla lightmap marker. */
    boolean isLightmapMarker(String name) {
        return lightmapMarkerNames.contains(name);
    }

    /** The side length of the generated noise texture (the Iris convention). */
    static final int NOISE_SIZE = 256;

    /**
     * Registers the pack's noise texture under the Iris name {@code noisetex}
     * (diagnosis T0-5c): the pack's own {@code texture.noise} image when it declares
     * one, a generated procedural noise field otherwise. Iris always provides a
     * noise texture, so an executor without this registration hands every
     * {@code noisetex} sampler the 1x1 white fallback and clouds, water ripples,
     * dither and PCF jitter all read a constant.
     * <p>
     * The generated field's side is the pack's {@code noiseTextureResolution}
     * directive (hunt H3-05 evidence 5) - it was generated at a fixed
     * {@value #NOISE_SIZE} with NEAREST filtering whatever the pack declared;
     * Iris generates at the declared resolution with LINEAR filtering. The
     * side is clamped to [1, 4096]: the directive is pack-authored data and
     * the field is allocated whole.
     */
    void loadNoise(Optional<CustomTextureData> declared, int noiseTextureResolution) {
        declared.ifPresent(data -> loadCustomTextures(Map.of("noisetex", data)));
        if (customTextures.containsKey("noisetex")) {
            return;
        }
        // The generated field is sampled as a smooth random field (the Iris
        // form for its own generated noise texture is LINEAR filtering), so
        // the procedural substitute is registered blurred, not nearest.
        int size = noiseTextureResolution <= 0 ? NOISE_SIZE
                : Math.min(noiseTextureResolution, 4096);
        customTextures.put("noisetex", uploadRgba(TextureType.TEXTURE_2D,
                size, size, 1, proceduralNoiseRgba(size),
                VK_FORMAT_R8G8B8A8_UNORM, new TextureFilteringData(true, false), null));
    }

    /**
     * Deterministic procedural noise: a fixed-seed xorshift field, identical on
     * every run and every machine, so a pack that declares no noise texture still
     * samples stable per-texel randomness instead of a constant.
     */
    static byte[] proceduralNoiseRgba(int size) {
        byte[] rgba = new byte[size * size * 4];
        int state = 0x2545F491;
        for (int i = 0; i < rgba.length; i++) {
            state ^= state << 13;
            state ^= state >>> 17;
            state ^= state << 5;
            rgba[i] = (byte) (state >>> 24);
        }
        return rgba;
    }

    /**
     * Feeds the frame's smoothed centre depth (diagnosis T0-5d): creates the 1x1
     * {@code R32_SFLOAT} image on first use and marks its texel for re-upload
     * only when the value changed, so the write-once descriptor stays valid for
     * the executor's lifetime. The transfer itself is recorded by
     * {@link #recordCenterDepthUpload} at the head of the same frame - this
     * seat never submits anything (ledger R-214).
     */
    void setCenterDepthSmooth(float value) {
        lastCenterDepthSmooth = value;
        if (centerDepthTexture != null && Float.compare(value, centerDepthValue) == 0) {
            return;
        }
        centerDepthValue = value;
        if (centerDepthTexture == null) {
            createCenterDepthImage();
        }
        centerDepthUploadPending = true;
    }

    private final Map<PlaceholderShape, TextureImage> storagePlaceholders =
            new LinkedHashMap<>();
    private final Map<PlaceholderShape, TextureImage> typedFallbacks =
            new LinkedHashMap<>();

    /**
     * The shape a placeholder for one declared GLSL image/sampler type must
     * take: the declaration's dimensionality and component class. A binding
     * whose name resolves to nothing is bound a placeholder of its own
     * declared shape - a {@code uimage3D} binding answered by a 2D UNORM
     * image is a view-type and format VUID violation at the dispatch
     * (VUID-vkCmdDispatch-viewType-07752 / -format-07753, shadow hunt C4-07),
     * so the one 2D float placeholder the executor started with is now the
     * (2D, float) member of a family. Spellings outside 1D/2D/3D (cube,
     * rectangle, buffer, multisample, and the arrayed forms) keep the base
     * dimensionality's shape: their view-type mismatch is recorded as a
     * known remainder in the bundle record, not silently claimed fixed.
     */
    record PlaceholderShape(TextureType type, int vkFormat) {

        int imageType() {
            return switch (type) {
                case TEXTURE_1D -> VK_IMAGE_TYPE_1D;
                case TEXTURE_2D, TEXTURE_RECTANGLE -> VK_IMAGE_TYPE_2D;
                case TEXTURE_3D -> VK_IMAGE_TYPE_3D;
            };
        }

        int viewType() {
            return switch (type) {
                case TEXTURE_1D -> VK_IMAGE_VIEW_TYPE_1D;
                case TEXTURE_2D, TEXTURE_RECTANGLE -> VK_IMAGE_VIEW_TYPE_2D;
                case TEXTURE_3D -> VK_IMAGE_VIEW_TYPE_3D;
            };
        }
    }

    /** The placeholder shape of one GLSL type spelling (null: the 2D float default). */
    static PlaceholderShape placeholderShape(String glslType) {
        if (glslType == null) {
            return new PlaceholderShape(TextureType.TEXTURE_2D, VK_FORMAT_R8G8B8A8_UNORM);
        }
        int vkFormat;
        if (glslType.matches("u(sampler|texture|image).*")) {
            vkFormat = VK_FORMAT_R8G8B8A8_UINT;
        } else if (glslType.matches("i(sampler|texture|image).*")) {
            vkFormat = VK_FORMAT_R8G8B8A8_SINT;
        } else {
            vkFormat = VK_FORMAT_R8G8B8A8_UNORM;
        }
        TextureType type;
        if (glslType.contains("3D")) {
            type = TextureType.TEXTURE_3D;
        } else if (glslType.contains("1D")) {
            type = TextureType.TEXTURE_1D;
        } else {
            type = TextureType.TEXTURE_2D;
        }
        return new PlaceholderShape(type, vkFormat);
    }

    /**
     * A 1x1 image that lives in GENERAL with storage usage: the write target of
     * a STORAGE_IMAGE binding whose name resolves to nothing the frame owns.
     * Writing the combined-sampler fallback into such a binding instead was a
     * descriptor-type violation (VUID-VkWriteDescriptorSet-descriptorType-00337);
     * a storage placeholder keeps the write type-correct and the shader's stores
     * harmless.
     */
    TextureImage storagePlaceholder() {
        return storagePlaceholder(null);
    }

    /** The storage placeholder of one declared type's shape (see {@link PlaceholderShape}). */
    TextureImage storagePlaceholder(String glslType) {
        PlaceholderShape shape = placeholderShape(glslType);
        TextureImage existing = storagePlaceholders.get(shape);
        if (existing != null) {
            return existing;
        }
        TextureImage created = createStoragePlaceholder(shape);
        storagePlaceholders.put(shape, created);
        return created;
    }

    /**
     * The sampled fallback of one declared type's shape: the (2D, float)
     * member is {@link #fallback()} itself; the other shapes are 1x1 white
     * uploads of their own dimensionality and component class, so an
     * unresolved {@code usampler3D} no longer reads a float 2D view.
     */
    TextureImage fallback(String glslType) {
        PlaceholderShape shape = placeholderShape(glslType);
        if (shape.type() == TextureType.TEXTURE_2D
                && shape.vkFormat() == VK_FORMAT_R8G8B8A8_UNORM) {
            return fallback();
        }
        TextureImage existing = typedFallbacks.get(shape);
        if (existing != null) {
            return existing;
        }
        TextureImage created = uploadRgba(shape.type(), 1, 1, 1,
                new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF},
                shape.vkFormat(), new TextureFilteringData(false, true), null);
        typedFallbacks.put(shape, created);
        return created;
    }

    /**
     * Claims one image's range in this class's slab and binds the image to it.
     * Acquisitions live until {@link #close()}: these are activation-scoped
     * resident images, so a live range is never aliased by another image. The
     * slab's first backing allocation (32 MiB) covers a typical pack's texture
     * set; a set beyond it grows the slab by an appended segment (a live
     * image's memory cannot move), so a texture set of any size is served -
     * the earlier shape refused it with an exception once the first image was
     * live (ledger R-247).
     */
    private void bindToSlab(VkDevice device, OwnedImage owned, VkMemoryRequirements requirements) {
        owned.allocation = slab.acquire(requirements.size(), requirements.alignment());
        vkBindImageMemory(device, owned.image, owned.allocation.memory(), owned.allocation.offset());
    }

    private TextureImage createStoragePlaceholder(PlaceholderShape shape) {
        VkDevice device = context.device();
        OwnedImage owned = new OwnedImage();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(shape.imageType())
                    .format(shape.vkFormat())
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(1).height(1).depth(1);
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreateImage(device, imageInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImage for storage placeholder failed");
            }
            owned.image = handle.get(0);
            // Owned from this moment (BH6-1): a later step's failure - the slab
            // bind, the view creation - must leave the image to close() instead
            // of orphaning the only handle to it.
            ownedImages.add(owned);

            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, owned.image, requirements);
            bindToSlab(device, owned, requirements);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(owned.image)
                    .viewType(shape.viewType())
                    .format(shape.vkFormat());
            viewInfo.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            if (vkCreateImageView(device, viewInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImageView for storage placeholder failed");
            }
            owned.view = handle.get(0);
        }
        long image = owned.image;
        submitter.submitAndWait("storage placeholder layout", cmd -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(1, stack);
                barrier.get(0)
                        .sType$Default()
                        .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT)
                        .srcAccessMask(0)
                        .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                                | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT)
                        .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                        .newLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(image);
                barrier.get(0).subresourceRange()
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1)
                        .baseArrayLayer(0).layerCount(1);
                VkDependencyInfo dependency = VkDependencyInfo.calloc(stack).sType$Default()
                        .pImageMemoryBarriers(barrier);
                org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(cmd, dependency);
                org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
            }
        });
        return new TextureImage(owned.image, owned.view, fallback().sampler());
    }

    /**
     * The 1x1 centre-depth texture, created with the frame state's default if
     * never fed. Creation only marks the initial texel pending; the executor's
     * head-of-frame supply runs before any descriptor resolution in a frame,
     * so the recorded upload always precedes the first sampling of the view
     * this getter hands out.
     */
    TextureImage centerDepthSmooth() {
        if (centerDepthTexture == null) {
            setCenterDepthSmooth(Float.isNaN(centerDepthValue) ? 0.5f : centerDepthValue);
        }
        return centerDepthTexture;
    }

    private void createCenterDepthImage() {
        VkDevice device = context.device();
        OwnedImage owned = new OwnedImage();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(VK_FORMAT_R32_SFLOAT)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(1).height(1).depth(1);
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreateImage(device, imageInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImage for centerDepthSmooth failed");
            }
            owned.image = handle.get(0);
            // Owned from this moment (BH6-1), as in createStoragePlaceholder.
            ownedImages.add(owned);

            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, owned.image, requirements);
            bindToSlab(device, owned, requirements);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(owned.image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK_FORMAT_R32_SFLOAT);
            viewInfo.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            if (vkCreateImageView(device, viewInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImageView for centerDepthSmooth failed");
            }
            owned.view = handle.get(0);
        }
        centerDepthOwned = owned;
        centerDepthTexture = new TextureImage(owned.image, owned.view,
                sampler(new TextureFilteringData(false, true), false, false));
        centerDepthUploaded = false;
    }

    /**
     * The entry barrier's source half for one centre-depth upload, as
     * {srcStageMask, srcAccessMask}. The first upload has no reader yet, so
     * TOP_OF_PIPE beside an empty access mask is both legal and sufficient. A
     * re-upload must wait on the stages that read the value - the fragment and
     * compute consumers of the centre-depth texture: TOP_OF_PIPE supports no
     * access mask, so pairing it with SHADER_READ was VUID-02819, and as an
     * ordering claim it waited for nothing, leaving the rewrite free to race
     * the previous frame's sampling (diagnosis seat D). The upload's own prior
     * transfer needs no seat here: the previous upload's exit barrier made its
     * write available to the reading stages this barrier waits on, and queue
     * submission order chains the two, so the earlier transfer is complete
     * before this one begins.
     */
    static int[] centerDepthUploadEntryBarrier(boolean firstUpload) {
        if (firstUpload) {
            return new int[]{VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0};
        }
        return new int[]{
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_READ_BIT};
    }

    /**
     * The exit barrier's destination half for one centre-depth upload, as
     * {dstStageMask, dstAccessMask}: the written texel becomes visible to both
     * consumer families, the fragment and the compute readers. The synchronous
     * form of this upload named only the fragment stage here, so a compute
     * consumer's read had no ordering against the transfer that fed it
     * (ledger R-214).
     */
    static int[] centerDepthUploadExitBarrier() {
        return new int[]{
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_READ_BIT};
    }

    /** Bytes of one centre-depth staging cell: the single float texel. */
    private static final long CENTER_DEPTH_SLOT_BYTES = 4L;

    /**
     * Records the pending centre-depth upload into the frame's own command
     * buffer (ledger R-214): the value travels through this frame slot's
     * staging cell, so the transfer the frame's passes are about to consume is
     * part of the frame's own submission - no command pool is created, nothing
     * is submitted and nothing waits. A no-op unless {@link
     * #setCenterDepthSmooth} marked a changed value since the last recorded
     * upload. Called by the executor at the head of {@code executeFrame},
     * after the supply seat and before any pass binds the texture.
     */
    void recordCenterDepthUpload(VkCommandBuffer cmd, int slot) {
        if (centerDepthTexture == null || !centerDepthUploadPending) {
            return;
        }
        if (centerDepthStaging == null) {
            centerDepthStaging = new PackGpuBuffer(context.physicalDevice(), context.device(),
                    CENTER_DEPTH_SLOT_BYTES * framesInFlight, PackGpuBuffer.USAGE_TRANSFER_SRC);
        }
        int cell = Math.floorMod(slot, framesInFlight);
        long offset = cell * CENTER_DEPTH_SLOT_BYTES;
        centerDepthStaging.mapped().set(ValueLayout.JAVA_FLOAT, offset, centerDepthValue);

        CENTER_DEPTH_UPLOADS.incrementAndGet();
        boolean firstUpload = !centerDepthUploaded;
        long image = centerDepthOwned.image;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int[] entryBarrier = centerDepthUploadEntryBarrier(firstUpload);
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(firstUpload
                            ? VK_IMAGE_LAYOUT_UNDEFINED
                            : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(entryBarrier[1])
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            barrier.get(0).subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);
            vkCmdPipelineBarrier(cmd, entryBarrier[0],
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();

            VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(1, stack);
            regions.get(0)
                    .bufferOffset(offset)
                    .bufferRowLength(0)
                    .bufferImageHeight(0);
            regions.get(0).imageSubresource()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);
            regions.get(0).imageExtent().width(1).height(1).depth(1);
            vkCmdCopyBufferToImage(cmd, centerDepthStaging.bufferHandle(), image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);

            int[] exitBarrier = centerDepthUploadExitBarrier();
            barrier.get(0)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(exitBarrier[1]);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    exitBarrier[0], 0, null, null, barrier);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
        }
        centerDepthUploaded = true;
        centerDepthUploadPending = false;
    }

    private TextureImage uploadPng(CustomTextureData.PngData png) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png.getContent()));
            if (image == null) {
                throw new IllegalStateException("pack custom texture is not a readable PNG");
            }
            int width = image.getWidth();
            int height = image.getHeight();
            byte[] rgba = new byte[width * height * 4];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int argb = image.getRGB(x, y);
                    int i = (y * width + x) * 4;
                    rgba[i] = (byte) (argb >>> 16);
                    rgba[i + 1] = (byte) (argb >>> 8);
                    rgba[i + 2] = (byte) argb;
                    rgba[i + 3] = (byte) (argb >>> 24);
                }
            }
            return uploadRgba(TextureType.TEXTURE_2D, width, height, 1, rgba,
                    VK_FORMAT_R8G8B8A8_UNORM, png.getFilteringData(), null);
        } catch (IOException e) {
            throw new IllegalStateException("failed to decode pack custom texture", e);
        }
    }

    private TextureImage uploadRaw(String name, CustomTextureData.RawData raw) {
        // Raw pack textures upload in their declared internal format and their
        // own declared dimensions (the data subclass carries them). The bytes
        // are materialised only when the declared client arrangement is the
        // image format's texel layout, byte for byte - or the one widening the
        // GL fill rule defines (see rawUploadBytes). Every other arrangement
        // resolves to the fallback rather than a malformed image - but the
        // refusal is recorded by name in the raw-refusal census (bug hunt 9,
        // BH9-1) instead of whitening silently.
        RawShape shape = rawShape(raw);
        byte[] upload = rawUploadBytes(raw, shape);
        if (upload == null) {
            noteRawRefusal(name, rawRefusalReason(raw, shape));
            return fallback();
        }
        return uploadRgba(shape.type(), shape.width(), shape.height(), shape.depth(), upload,
                raw.getInternalFormat().getVkFormat(), raw.getFilteringData(), null);
    }

    /**
     * Why one raw declaration cannot be materialised, for the refusal census:
     * the gates of {@link #rawUploadBytes} re-checked in order, naming the
     * first that fails. Diagnostic only - the upload decision itself stays
     * with rawUploadBytes.
     */
    private static String rawRefusalReason(CustomTextureData.RawData raw, RawShape shape) {
        InternalTextureFormat internal = raw.getInternalFormat();
        FormatLayout layout = formatLayout(internal.getVkFormat());
        if (layout == null) {
            return "no texel layout for the Vulkan format of " + internal;
        }
        if (raw.getPixelFormat() != internal.getPixelFormat()) {
            return "declared pixel format " + raw.getPixelFormat()
                    + " is not the internal format's " + internal.getPixelFormat();
        }
        if (!pixelTypeMatchesFormat(internal.getVkFormat(), raw.getPixelType(), layout)) {
            return "pixel type " + raw.getPixelType()
                    + " does not read the bytes as " + internal + " stores them";
        }
        long texels = (long) shape.width() * shape.height() * shape.depth();
        if (texels <= 0) {
            return "declared dimensions must be positive, got "
                    + shape.width() + "x" + shape.height() + "x" + shape.depth();
        }
        return "content is " + raw.getContent().length
                + " bytes but the declared shape " + shape.width() + "x" + shape.height()
                + "x" + shape.depth() + " in " + internal + " needs a different length";
    }

    /** The resolved shape of one raw texture: its texture type and extents. */
    record RawShape(TextureType type, int width, int height, int depth) {
    }

    /** The declared shape of a raw texture, from the data's own dimensionality. */
    static RawShape rawShape(CustomTextureData.RawData raw) {
        if (raw instanceof CustomTextureData.RawData1D data) {
            return new RawShape(TextureType.TEXTURE_1D, data.getSizeX(), 1, 1);
        }
        if (raw instanceof CustomTextureData.RawDataRect data) {
            return new RawShape(TextureType.TEXTURE_RECTANGLE, data.getSizeX(), data.getSizeY(), 1);
        }
        if (raw instanceof CustomTextureData.RawData3D data) {
            return new RawShape(TextureType.TEXTURE_3D,
                    data.getSizeX(), data.getSizeY(), data.getSizeZ());
        }
        CustomTextureData.RawData2D data = (CustomTextureData.RawData2D) raw;
        return new RawShape(TextureType.TEXTURE_2D, data.getSizeX(), data.getSizeY(), 1);
    }

    /**
     * The texel layout of a Vulkan format the pack texture model can name:
     * component count and per-component byte size, plus the whole texel size.
     * A zero component size marks a packed format, whose components share one
     * packed word of {@code texelBytes}.
     */
    record FormatLayout(int components, int componentBytes, int texelBytes) {
    }

    /** The texel layout of one Vulkan format, or {@code null} when unmodelled. */
    static FormatLayout formatLayout(int vkFormat) {
        return switch (vkFormat) {
            case VK_FORMAT_R8_UNORM, VK_FORMAT_R8_SNORM, VK_FORMAT_R8_UINT, VK_FORMAT_R8_SINT ->
                    new FormatLayout(1, 1, 1);
            case VK_FORMAT_R8G8_UNORM, VK_FORMAT_R8G8_SNORM, VK_FORMAT_R8G8_UINT,
                 VK_FORMAT_R8G8_SINT -> new FormatLayout(2, 1, 2);
            case VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8B8A8_SNORM, VK_FORMAT_R8G8B8A8_UINT,
                 VK_FORMAT_R8G8B8A8_SINT, VK_FORMAT_R8G8B8A8_SRGB -> new FormatLayout(4, 1, 4);
            case VK_FORMAT_R16_UNORM, VK_FORMAT_R16_SNORM, VK_FORMAT_R16_UINT, VK_FORMAT_R16_SINT,
                 VK_FORMAT_R16_SFLOAT -> new FormatLayout(1, 2, 2);
            case VK_FORMAT_R16G16_UNORM, VK_FORMAT_R16G16_SNORM, VK_FORMAT_R16G16_UINT,
                 VK_FORMAT_R16G16_SINT, VK_FORMAT_R16G16_SFLOAT -> new FormatLayout(2, 2, 4);
            case VK_FORMAT_R16G16B16A16_UNORM, VK_FORMAT_R16G16B16A16_SNORM,
                 VK_FORMAT_R16G16B16A16_UINT, VK_FORMAT_R16G16B16A16_SINT,
                 VK_FORMAT_R16G16B16A16_SFLOAT -> new FormatLayout(4, 2, 8);
            case VK_FORMAT_R32_UINT, VK_FORMAT_R32_SINT, VK_FORMAT_R32_SFLOAT ->
                    new FormatLayout(1, 4, 4);
            case VK_FORMAT_R32G32_UINT, VK_FORMAT_R32G32_SINT, VK_FORMAT_R32G32_SFLOAT ->
                    new FormatLayout(2, 4, 8);
            case VK_FORMAT_R32G32B32A32_UINT, VK_FORMAT_R32G32B32A32_SINT,
                 VK_FORMAT_R32G32B32A32_SFLOAT -> new FormatLayout(4, 4, 16);
            case VK_FORMAT_R4G4B4A4_UNORM_PACK16, VK_FORMAT_R5G5B5A1_UNORM_PACK16 ->
                    new FormatLayout(4, 0, 2);
            case VK_FORMAT_R5G6B5_UNORM_PACK16 -> new FormatLayout(3, 0, 2);
            case VK_FORMAT_A2B10G10R10_UNORM_PACK32, VK_FORMAT_A2B10G10R10_UINT_PACK32 ->
                    new FormatLayout(4, 0, 4);
            case VK_FORMAT_B10G11R11_UFLOAT_PACK32, VK_FORMAT_E5B9G9R9_UFLOAT_PACK32 ->
                    new FormatLayout(3, 0, 4);
            default -> null;
        };
    }

    /** The interpretation family of an unpacked Vulkan format. */
    enum FormatClass {
        UNORM,
        SNORM,
        UINT,
        SINT,
        SFLOAT
    }

    /** The interpretation family of one format, or {@code null} when unmodelled. */
    static FormatClass formatClass(int vkFormat) {
        return switch (vkFormat) {
            case VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8_UNORM, VK_FORMAT_R8G8B8A8_UNORM,
                 VK_FORMAT_R8G8B8A8_SRGB, VK_FORMAT_R16_UNORM, VK_FORMAT_R16G16_UNORM,
                 VK_FORMAT_R16G16B16A16_UNORM -> FormatClass.UNORM;
            case VK_FORMAT_R8_SNORM, VK_FORMAT_R8G8_SNORM, VK_FORMAT_R8G8B8A8_SNORM,
                 VK_FORMAT_R16_SNORM, VK_FORMAT_R16G16_SNORM, VK_FORMAT_R16G16B16A16_SNORM ->
                    FormatClass.SNORM;
            case VK_FORMAT_R8_UINT, VK_FORMAT_R8G8_UINT, VK_FORMAT_R8G8B8A8_UINT,
                 VK_FORMAT_R16_UINT, VK_FORMAT_R16G16_UINT, VK_FORMAT_R16G16B16A16_UINT,
                 VK_FORMAT_R32_UINT, VK_FORMAT_R32G32_UINT, VK_FORMAT_R32G32B32A32_UINT ->
                    FormatClass.UINT;
            case VK_FORMAT_R8_SINT, VK_FORMAT_R8G8_SINT, VK_FORMAT_R8G8B8A8_SINT,
                 VK_FORMAT_R16_SINT, VK_FORMAT_R16G16_SINT, VK_FORMAT_R16G16B16A16_SINT,
                 VK_FORMAT_R32_SINT, VK_FORMAT_R32G32_SINT, VK_FORMAT_R32G32B32A32_SINT ->
                    FormatClass.SINT;
            case VK_FORMAT_R16_SFLOAT, VK_FORMAT_R16G16_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT,
                 VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT ->
                    FormatClass.SFLOAT;
            default -> null;
        };
    }

    /** Component count of one client texel of a pixel format (integer variants share it). */
    static int pixelFormatComponents(PixelFormat format) {
        return switch (format) {
            case RED, RED_INTEGER -> 1;
            case RG, RG_INTEGER -> 2;
            case RGB, BGR, RGB_INTEGER, BGR_INTEGER -> 3;
            case RGBA, BGRA, RGBA_INTEGER, BGRA_INTEGER -> 4;
        };
    }

    /** Byte size of one unpacked client component, or 0 for the packed pixel types. */
    static int pixelTypeComponentBytes(PixelType type) {
        return switch (type) {
            case BYTE, UNSIGNED_BYTE -> 1;
            case SHORT, UNSIGNED_SHORT, HALF_FLOAT -> 2;
            case INT, UNSIGNED_INT, FLOAT -> 4;
            default -> 0;
        };
    }

    /**
     * Whether one pixel type reads client bytes with the interpretation the
     * format stores, at the format's component width. Packed formats accept
     * only their exact packed pairing (the bit layouts coincide for these
     * pairs in GL and Vulkan); unpacked formats accept the signedness family
     * of their class at the matching width.
     */
    static boolean pixelTypeMatchesFormat(int vkFormat, PixelType type, FormatLayout layout) {
        if (layout.componentBytes() == 0) {
            return switch (vkFormat) {
                case VK_FORMAT_R4G4B4A4_UNORM_PACK16 -> type == PixelType.UNSIGNED_SHORT_4_4_4_4;
                case VK_FORMAT_R5G5B5A1_UNORM_PACK16 -> type == PixelType.UNSIGNED_SHORT_5_5_5_1;
                case VK_FORMAT_R5G6B5_UNORM_PACK16 -> type == PixelType.UNSIGNED_SHORT_5_6_5;
                case VK_FORMAT_A2B10G10R10_UNORM_PACK32, VK_FORMAT_A2B10G10R10_UINT_PACK32 ->
                        type == PixelType.UNSIGNED_INT_2_10_10_10_REV;
                default -> false;
            };
        }
        if (pixelTypeComponentBytes(type) != layout.componentBytes()) {
            return false;
        }
        FormatClass formatClass = formatClass(vkFormat);
        if (formatClass == null) {
            return false;
        }
        return switch (formatClass) {
            case UNORM -> type == PixelType.UNSIGNED_BYTE || type == PixelType.UNSIGNED_SHORT;
            case SNORM -> type == PixelType.BYTE || type == PixelType.SHORT;
            case UINT -> type == PixelType.UNSIGNED_BYTE || type == PixelType.UNSIGNED_SHORT
                    || type == PixelType.UNSIGNED_INT;
            case SINT -> type == PixelType.BYTE || type == PixelType.SHORT
                    || type == PixelType.INT;
            case SFLOAT -> type == PixelType.HALF_FLOAT || type == PixelType.FLOAT;
        };
    }

    /** The little-endian bytes of the value 1 in one component of a format class. */
    static byte[] alphaOneBytes(FormatClass formatClass, int componentBytes) {
        long bits = switch (formatClass) {
            case UNORM -> componentBytes == 1 ? 0xFFL : 0xFFFFL;
            case SNORM -> componentBytes == 1 ? 0x7FL : 0x7FFFL;
            case UINT, SINT -> 1L;
            case SFLOAT -> componentBytes == 2 ? 0x3C00L : Float.floatToRawIntBits(1.0f);
        };
        byte[] bytes = new byte[componentBytes];
        for (int i = 0; i < componentBytes; i++) {
            bytes[i] = (byte) (bits >>> (8 * i));
        }
        return bytes;
    }

    /**
     * The exact bytes to upload for one raw texture, or {@code null} when the
     * declared client arrangement cannot be expressed as the image format's
     * texels by a byte copy (the caller then resolves the name to the
     * fallback, as before). The arrangement must be the internal format's own
     * pixel format - so swapped orders (BGR / BGRA) and cross-family pairings
     * never qualify - with a pixel type that reads the bytes as the format
     * stores them. A byte-exact arrangement uploads unchanged. An arrangement
     * narrower than the format only in the trailing position - the RGB
     * family, whose Vulkan formats are all RGBA - is widened with the GL fill
     * rule: missing colour components are 0 and a missing alpha is 1.
     */
    static byte[] rawUploadBytes(CustomTextureData.RawData raw, RawShape shape) {
        InternalTextureFormat internal = raw.getInternalFormat();
        int vkFormat = internal.getVkFormat();
        FormatLayout layout = formatLayout(vkFormat);
        if (layout == null || raw.getPixelFormat() != internal.getPixelFormat()) {
            return null;
        }
        PixelType type = raw.getPixelType();
        if (!pixelTypeMatchesFormat(vkFormat, type, layout)) {
            return null;
        }
        byte[] content = raw.getContent();
        long texels = (long) shape.width() * shape.height() * shape.depth();
        if (texels <= 0) {
            return null;
        }
        if (layout.componentBytes() == 0) {
            return content.length == texels * layout.texelBytes() ? content : null;
        }
        int clientComponents = pixelFormatComponents(raw.getPixelFormat());
        int componentBytes = layout.componentBytes();
        if (clientComponents == layout.components()) {
            return content.length == texels * layout.texelBytes() ? content : null;
        }
        if (clientComponents == 3 && layout.components() == 4
                && content.length == texels * 3L * componentBytes) {
            byte[] widened = new byte[Math.toIntExact(texels * layout.texelBytes())];
            byte[] alpha = alphaOneBytes(formatClass(vkFormat), componentBytes);
            int sourceStride = 3 * componentBytes;
            int targetStride = layout.texelBytes();
            for (long texel = 0; texel < texels; texel++) {
                int source = (int) (texel * sourceStride);
                int target = (int) (texel * targetStride);
                System.arraycopy(content, source, widened, target, sourceStride);
                System.arraycopy(alpha, 0, widened, target + sourceStride, componentBytes);
            }
            return widened;
        }
        return null;
    }

    /**
     * The {@link TextureType} upload path: 1D/2D/3D/rectangle map to the matching Vulkan image
     * and view types (rectangle is a plain 2D image in Vulkan), pixels are staged and copied,
     * and the image is left in SHADER_READ_ONLY_OPTIMAL.
     */
    TextureImage uploadRgba(TextureType type, int width, int height, int depth, byte[] rgba,
                            int vkFormat, TextureFilteringData filtering,
                            CustomMipmapGenerator mipmapGenerator) {
        VkDevice device = context.device();
        int imageType = switch (type) {
            case TEXTURE_1D -> VK_IMAGE_TYPE_1D;
            case TEXTURE_2D, TEXTURE_RECTANGLE -> VK_IMAGE_TYPE_2D;
            case TEXTURE_3D -> VK_IMAGE_TYPE_3D;
        };
        int viewType = switch (type) {
            case TEXTURE_1D -> VK_IMAGE_VIEW_TYPE_1D;
            case TEXTURE_2D, TEXTURE_RECTANGLE -> VK_IMAGE_VIEW_TYPE_2D;
            case TEXTURE_3D -> VK_IMAGE_VIEW_TYPE_3D;
        };

        PixelImage[] levels = null;
        int mipLevels = 1;
        if (mipmapGenerator != null && width > 1 && height > 1) {
            PixelImage base = toPixelImage(rgba, width, height);
            int maxLevel = 31 - Integer.numberOfLeadingZeros(Math.min(width, height));
            levels = mipmapGenerator.generateMipLevels(base, maxLevel);
            mipLevels = levels.length;
        }

        OwnedImage owned = new OwnedImage();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(imageType)
                    .format(vkFormat)
                    .mipLevels(mipLevels)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(width).height(height).depth(Math.max(depth, 1));
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreateImage(device, imageInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImage for pack texture failed");
            }
            owned.image = handle.get(0);
            // Owned from this moment (BH6-1), as in createStoragePlaceholder:
            // the upload below may fail after the view exists, and close() is
            // the only reaper this image has.
            ownedImages.add(owned);

            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, owned.image, requirements);
            bindToSlab(device, owned, requirements);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(owned.image)
                    .viewType(viewType)
                    .format(vkFormat);
            viewInfo.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(mipLevels).baseArrayLayer(0).layerCount(1);
            if (vkCreateImageView(device, viewInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImageView for pack texture failed");
            }
            owned.view = handle.get(0);
        }

        long totalBytes = 0L;
        List<byte[]> levelBytes = new ArrayList<>();
        if (levels != null) {
            for (PixelImage level : levels) {
                byte[] bytes = fromPixelImage(level);
                levelBytes.add(bytes);
                totalBytes += bytes.length;
            }
        } else {
            levelBytes.add(rgba);
            totalBytes = rgba.length;
        }
        PackGpuBuffer staging = new PackGpuBuffer(context.physicalDevice(), device,
                Math.max(totalBytes, 4L), PackGpuBuffer.USAGE_TRANSFER_SRC);
        try {
            long offset = 0L;
            for (byte[] bytes : levelBytes) {
                staging.mapped().asSlice(offset, bytes.length)
                        .copyFrom(java.lang.foreign.MemorySegment.ofArray(bytes));
                offset += bytes.length;
            }
            int finalMipLevels = mipLevels;
            List<byte[]> finalLevels = levelBytes;
            submitter.submitAndWait("pack texture upload", cmd -> {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
                    barrier.get(0)
                            .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                            .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                            .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                            .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                            .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                            .image(owned.image)
                            .srcAccessMask(0)
                            .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    barrier.get(0).subresourceRange()
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(finalMipLevels)
                            .baseArrayLayer(0).layerCount(1);
                    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                            VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
                    org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();

                    long bufferOffset = 0L;
                    for (int level = 0; level < finalLevels.size(); level++) {
                        VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(1, stack);
                        regions.get(0)
                                .bufferOffset(bufferOffset)
                                .bufferRowLength(0)
                                .bufferImageHeight(0);
                        regions.get(0).imageSubresource()
                                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .mipLevel(level)
                                .baseArrayLayer(0)
                                .layerCount(1);
                        regions.get(0).imageExtent()
                                .width(Math.max(1, width >> level))
                                .height(Math.max(1, height >> level))
                                // The image's own depth: a 3D upload copies
                                // every slice, not just the first. (Mip levels
                                // exist only on the generated 2D path, whose
                                // depth is 1.)
                                .depth(Math.max(depth, 1));
                        vkCmdCopyBufferToImage(cmd, staging.bufferHandle(), owned.image,
                                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
                        bufferOffset += finalLevels.get(level).length;
                    }

                    barrier.get(0)
                            .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                            .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                            .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, barrier);
                    org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
                }
            });
        } finally {
            staging.close();
        }
        return new TextureImage(owned.image, owned.view,
                sampler(filtering, false, mipLevels > 1));
    }

    private static PixelImage toPixelImage(byte[] rgba, int width, int height) {
        PixelImage image = new PixelImage(width, height, true);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = (y * width + x) * 4;
                int value = ((rgba[i + 3] & 0xFF) << 24) | ((rgba[i] & 0xFF) << 16)
                        | ((rgba[i + 1] & 0xFF) << 8) | (rgba[i + 2] & 0xFF);
                image.setPixelRGBA(x, y, value);
            }
        }
        return image;
    }

    private static byte[] fromPixelImage(PixelImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] rgba = new byte[width * height * 4];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int value = image.getPixelRGBA(x, y);
                int i = (y * width + x) * 4;
                rgba[i] = (byte) (value >>> 16);
                rgba[i + 1] = (byte) (value >>> 8);
                rgba[i + 2] = (byte) value;
                rgba[i + 3] = (byte) (value >>> 24);
            }
        }
        return rgba;
    }

    @Override
    public void close() {
        if (centerDepthStaging != null) {
            centerDepthStaging.close();
            centerDepthStaging = null;
        }
        VkDevice device = context.device();
        for (long sampler : samplers.values()) {
            vkDestroySampler(device, sampler, null);
        }
        samplers.clear();
        for (OwnedImage owned : ownedImages) {
            if (owned.view != 0L) {
                vkDestroyImageView(device, owned.view, null);
            }
            if (owned.image != 0L) {
                vkDestroyImage(device, owned.image, null);
            }
            if (owned.allocation != null) {
                slab.release(owned.allocation);
                owned.allocation = null;
            }
        }
        ownedImages.clear();
        slab.close();
    }
}
