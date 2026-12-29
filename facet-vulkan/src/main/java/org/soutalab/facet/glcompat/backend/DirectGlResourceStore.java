package org.soutalab.facet.glcompat.backend;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ClearSpec;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.SamplerParams;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureSpec;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.IndexSpan;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.soutalab.facet.glcompat.texture.TextureStaging;
import org.soutalab.facet.vulkan.FramebufferAttachmentTable;
import org.soutalab.facet.vulkan.FramebufferBindings;
import org.soutalab.facet.vulkan.NativeGeometryBuffer;
import static org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus.Reason.*;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.*;

/**
 * The resource domain of the direct-GL converter: texture, sampler, buffer and renderbuffer
 * records and bindings, uploads and readbacks to the sink, and the client-memory texture
 * staging the executor used to carry. Extracted from DirectGlRuntime and DirectGlExecutor
 * (split stage 3); the framebuffer domain reaches the renderbuffer and texture maps through
 * the shell's reference to this store.
 */
final class DirectGlResourceStore {

    private final DirectGlRuntime shell;

    private final ByteBuffer[] clientStagingCache = new ByteBuffer[16];

    private int nextTexture = 1;
    private int nextBuffer = 1;
    /** Raw-generated buffer names reserved before any store record exists. */
    private final IntOpenHashSet reservedBufferNames = new IntOpenHashSet();
    private int nextSampler = 1;
    int nextRenderbuffer = 1;
    final Int2ObjectOpenHashMap<DirectGlRecords.Texture> textures = new Int2ObjectOpenHashMap<>();
    final Int2ObjectOpenHashMap<DirectGlRecords.Buffer> buffers = new Int2ObjectOpenHashMap<>();
    final Int2ObjectOpenHashMap<DirectGlRecords.Sampler> samplers = new Int2ObjectOpenHashMap<>();
    final Int2ObjectOpenHashMap<DirectGlRecords.Renderbuffer> renderbuffers = new Int2ObjectOpenHashMap<>();
    int activeTextureUnit;
    final Long2IntOpenHashMap boundTextures = new Long2IntOpenHashMap(); // (unit, target) -> texture id; absent == 0 (unbound)
    final Int2IntOpenHashMap boundSamplers = new Int2IntOpenHashMap(); // unit -> sampler id
    final Int2IntOpenHashMap boundBuffers = new Int2IntOpenHashMap(); // target -> buffer id
    final Long2IntOpenHashMap boundIndexedBuffers = new Long2IntOpenHashMap(); // (target, index) -> buffer id
    /** (target, index) -> {offset, size} of a glBindBufferRange binding; absent = the base form. */
    final Long2ObjectOpenHashMap<long[]> boundIndexedRanges = new Long2ObjectOpenHashMap<>();

    DirectGlResourceStore(DirectGlRuntime shell) {
        this.shell = shell;
    }

    // -- textures ---------------------------------------------------------------------------

    private static final int GL_RGBA = 0x1908;
    private static final int GL_BGRA = 0x80E1;
    private static final int GL_RGB = 0x1907;
    private static final int GL_BGR = 0x80E0;
    private static final int GL_RED = 0x1903;
    private static final int GL_RG = 0x8227;
    private static final int GL_LUMINANCE = 0x1909;
    private static final int GL_LUMINANCE_ALPHA = 0x190A;
    private static final int GL_ALPHA = 0x1906;
    private static final int GL_UNSIGNED_INT_8_8_8_8_REV = 0x8367;
    private static final int GL_UNSIGNED_INT_8_8_8_8 = 0x8035;
    private static final int GL_DEPTH_COMPONENT = 0x1902;
    private static final int GL_STENCIL_INDEX = 0x1901;
    private static final int GL_DEPTH_STENCIL = 0x84F9;
    private static final int GL_GREEN = 0x1904;
    private static final int GL_BLUE = 0x1905;
    private static final int GL_UNPACK_ROW_LENGTH = 0x0CF2;
    private static final int GL_UNPACK_SKIP_ROWS = 0x0CF3;
    private static final int GL_UNPACK_SKIP_PIXELS = 0x0CF4;
    private static final int GL_UNPACK_ALIGNMENT = 0x0CF5;
    private static final int GL_UNPACK_SKIP_IMAGES = 0x806D;
    private static final int GL_UNPACK_IMAGE_HEIGHT = 0x806E;
    private static final int GL_TEXTURE_MAG_FILTER = 0x2800;
    private static final int GL_TEXTURE_MIN_FILTER = 0x2801;
    private static final int GL_TEXTURE_WRAP_S = 0x2802;
    private static final int GL_TEXTURE_WRAP_T = 0x2803;
    private static final int GL_TEXTURE_WRAP_R = 0x8072;
    /** The float-valued sampler pnames: recorded exact, forwarded like the filters. */
    private static final int GL_TEXTURE_MIN_LOD = 0x813A;
    private static final int GL_TEXTURE_MAX_LOD = 0x813B;
    private static final int GL_TEXTURE_LOD_BIAS = 0x8501;
    private static final int GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE;
    private static final int GL_NEAREST = 0x2600;
    private static final int GL_LINEAR = 0x2601;
    private static final int GL_NEAREST_MIPMAP_LINEAR = 0x2702;
    private static final int GL_REPEAT = 0x2901;
    /** VkFormat R8G8B8A8_UNORM (37): the byte shape every uncompressed conversion lands in. */
    private static final int VK_FORMAT_R8G8B8A8_UNORM = org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;

    public int genTextures() {
        int id = this.nextTexture++;
        this.textures.put(id, new DirectGlRecords.Texture());
        return id;
    }

    public void genTextures(IntBuffer textures) {
        int position = textures.position();
        int remaining = textures.remaining();
        for (int i = 0; i < remaining; i++) {
            textures.put(position + i, genTextures());
        }
    }

    public int createTextures(int target) {
        int id = genTextures();
        this.textures.get(id).target = target;
        return id;
    }

    public void deleteTextures(int texture) {
        DirectGlRecords.Texture rec = this.textures.remove(texture);
        if (rec != null && rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().textureOps().destroyTexture(rec.sinkId);
        }
        this.boundTextures.long2IntEntrySet().removeIf(entry -> entry.getIntValue() == texture);
        // GL detaches a deleted texture from every framebuffer it is attached to.
        // Leaving the attachment in place kept a realized sink framebuffer holding
        // the destroyed texture's image and view - a use-after-destroy on the next
        // draw, clear or blit through it (BH4-2). Renderbuffer deletion already
        // detaches this way; textures now do the same.
        this.shell.framebufferController.detachTextureFromFramebuffers(texture);
        // The detach above covers the executor's realized framebuffers; the capture route's
        // attachment records (MRT and depth slots, both directions) settle here too (#6554).
        // The table's delete notify is idempotent across the raw and executor routes.
        FramebufferAttachmentTable.current().textureDeleted(texture);
    }

    public boolean isTexture(int texture) {
        return this.textures.containsKey(texture);
    }

    public void bindTexture(int target, int texture) {
        this.boundTextures.put(DirectGlStateTracker.textureKey(this.activeTextureUnit, target), texture);
        if (texture != 0) {
            // GL creates the texture object at its first bind: a name the capture
            // adopted (SEM_GEN) without passing through genTextures gets its record
            // here, so its target stands from the bind on and its uploads have a
            // record to land in.
            // Get-first, not computeIfAbsent (#1822): fastutil 7.1.0 (the compile
            // floor) has no primitive computeIfAbsent, so that call bound to Map's
            // default and boxed the texture id into an Integer on every bind.
            // A null answer is exactly absence here, as computeIfAbsent treated it.
            DirectGlRecords.Texture rec = this.textures.get(texture);
            if (rec == null) {
                rec = new DirectGlRecords.Texture();
                this.textures.put(texture, rec);
            }
            if (rec.target == 0) {
                rec.target = target;
            }
        }
    }

    public void bindTextureUnit(int unit, int texture) {
        // The DSA bind names no target: the texture's own recorded target is the key,
        // so a 1D/3D texture bound this way is found again under its own dimension
        // instead of being filed - and lost - under GL_TEXTURE_2D.
        DirectGlRecords.Texture rec = texture == 0 ? null : this.textures.get(texture);
        int target = rec != null && rec.target != 0 ? rec.target : GL_TEXTURE_2D;
        this.boundTextures.put(DirectGlStateTracker.textureKey(unit, target), texture);
    }

    public void activeTexture(int texture) {
        this.activeTextureUnit = Math.max(0, texture - GL_TEXTURE0);
    }

    private DirectGlRecords.Texture boundTexture(int target) {
        int id = this.boundTextures.getOrDefault(DirectGlStateTracker.textureKey(this.activeTextureUnit, target), 0);
        return id == 0 ? null : this.textures.get(id);
    }

    /**
     * Bytes one client-memory pixel group occupies for the (format, type) pair, or -1
     * when the shape is not one this store converts. Packed types report their total
     * size; component types report components * type size.
     */
    static int pixelGroupSize(int format, int type) {
        switch (type) {
            case GL_UNSIGNED_INT_8_8_8_8, GL_UNSIGNED_INT_8_8_8_8_REV,
                 0x8036 /* GL_UNSIGNED_INT_10_10_10_2 */, 0x8368 /* GL_UNSIGNED_INT_2_10_10_10_REV */,
                 0x84FA /* GL_UNSIGNED_INT_24_8 */ -> {
                return 4;
            }
            case 0x8033 /* GL_UNSIGNED_SHORT_4_4_4_4 */ -> {
                return 2;
            }
            case 0x8DAD /* GL_FLOAT_32_UNSIGNED_INT_24_8_REV */ -> {
                return 8;
            }
            default -> {
            }
        }
        int components = switch (format) {
            case GL_RED, GL_LUMINANCE, GL_ALPHA, GL_GREEN, GL_BLUE, GL_DEPTH_COMPONENT,
                 GL_STENCIL_INDEX -> 1;
            case GL_RG, GL_LUMINANCE_ALPHA -> 2;
            case GL_RGB, GL_BGR -> 3;
            case GL_RGBA, GL_BGRA -> 4;
            default -> -1;
        };
        if (components < 0) {
            return -1;
        }
        int typeSize = switch (type) {
            case GL_UNSIGNED_BYTE, 0x1400 /* GL_BYTE */ -> 1;
            case GL_UNSIGNED_SHORT, 0x1402 /* GL_SHORT */, 0x140B /* GL_HALF_FLOAT */ -> 2;
            case GL_UNSIGNED_INT, 0x1404 /* GL_INT */, GL_FLOAT -> 4;
            case 0x140A /* GL_DOUBLE */ -> 8;
            default -> -1;
        };
        return typeSize < 0 ? -1 : components * typeSize;
    }

    /**
     * Applies the UNPACK pixel-store state (row length, alignment, row/pixel skips) to a
     * client pixel buffer, returning a tightly packed view of the width * height image.
     * The state was recorded by {@code pixelStorei} but never read, so every upload was
     * interpreted as tightly packed - and because UNPACK_ALIGNMENT defaults to 4, even a
     * default-state upload whose row byte length is not a multiple of 4 (an RGB image of
     * odd width, say) was read skewed. Returns the source unchanged when the layout is
     * already tight or the (format, type) shape is not one this store converts.
     */
    private ByteBuffer unpackRows(ByteBuffer src, int width, int height, int format, int type) {
        int group = pixelGroupSize(format, type);
        if (group <= 0) {
            return src;
        }
        Int2IntOpenHashMap store = this.shell.stateTracker.pixelStore;
        int rowLength = store.getOrDefault(GL_UNPACK_ROW_LENGTH, 0);
        int skipRows = Math.max(0, store.getOrDefault(GL_UNPACK_SKIP_ROWS, 0));
        int skipPixels = Math.max(0, store.getOrDefault(GL_UNPACK_SKIP_PIXELS, 0));
        int alignment = store.getOrDefault(GL_UNPACK_ALIGNMENT, 4);
        if (alignment != 1 && alignment != 2 && alignment != 4 && alignment != 8) {
            alignment = 4; // GL admits only 1/2/4/8; anything else is the default's seat
        }
        int groupsPerRow = rowLength > 0 ? rowLength : width;
        long rowBytes = (long) groupsPerRow * group;
        long stride = (rowBytes + alignment - 1) / alignment * alignment;
        long tightRow = (long) width * group;
        if (skipRows == 0 && skipPixels == 0 && stride == tightRow) {
            return src;
        }
        ByteBuffer out = ByteBuffer.allocateDirect((int) (tightRow * height))
                .order(ByteOrder.nativeOrder());
        int base = src.position();
        int limit = src.limit();
        for (int row = 0; row < height; row++) {
            long rowStart = base + ((long) skipRows + row) * stride + (long) skipPixels * group;
            for (long i = 0; i < tightRow; i++) {
                long at = rowStart + i;
                out.put(at >= base && at < limit ? src.get((int) at) : (byte) 0);
            }
        }
        out.flip();
        return out;
    }

    /**
     * Applies the 3D half of the UNPACK pixel-store state (image height, image skips)
     * on top of the row layout {@link #unpackRows} applies, returning a tightly packed
     * view of the whole volume. A slice's stride is its rows' stride times the image
     * height (the height itself when UNPACK_IMAGE_HEIGHT is 0, GL's default). Returns
     * the source unchanged when the volume is already tight, and also when the
     * (format, type) shape is not one this store converts - the conversion downstream
     * refuses those counted, as it does on the 2D path.
     */
    private ByteBuffer unpackVolume(ByteBuffer src, int width, int height, int depth,
                                    int format, int type) {
        int group = pixelGroupSize(format, type);
        if (group <= 0) {
            return src;
        }
        Int2IntOpenHashMap store = this.shell.stateTracker.pixelStore;
        int rowLength = store.getOrDefault(GL_UNPACK_ROW_LENGTH, 0);
        int skipRows = Math.max(0, store.getOrDefault(GL_UNPACK_SKIP_ROWS, 0));
        int skipPixels = Math.max(0, store.getOrDefault(GL_UNPACK_SKIP_PIXELS, 0));
        int skipImages = Math.max(0, store.getOrDefault(GL_UNPACK_SKIP_IMAGES, 0));
        int imageHeight = store.getOrDefault(GL_UNPACK_IMAGE_HEIGHT, 0);
        int alignment = store.getOrDefault(GL_UNPACK_ALIGNMENT, 4);
        if (alignment != 1 && alignment != 2 && alignment != 4 && alignment != 8) {
            alignment = 4;
        }
        long rowBytes = (long) (rowLength > 0 ? rowLength : width) * group;
        long alignedRow = (rowBytes + alignment - 1) / alignment * alignment;
        long tightRow = (long) width * group;
        long sliceStride = alignedRow * (imageHeight > 0 ? imageHeight : height);
        long tightSlice = tightRow * height;
        if (skipRows == 0 && skipPixels == 0 && skipImages == 0
                && alignedRow == tightRow && sliceStride == tightSlice) {
            return src;
        }
        ByteBuffer out = ByteBuffer.allocateDirect((int) (tightSlice * depth))
                .order(ByteOrder.nativeOrder());
        int base = src.position();
        int limit = src.limit();
        for (int slice = 0; slice < depth; slice++) {
            long sliceStart = base + ((long) skipImages + slice) * sliceStride
                    + (long) skipRows * alignedRow + (long) skipPixels * group;
            for (int row = 0; row < height; row++) {
                long rowStart = sliceStart + (long) row * alignedRow;
                for (long i = 0; i < tightRow; i++) {
                    long at = rowStart + i;
                    out.put(at >= base && at < limit ? src.get((int) at) : (byte) 0);
                }
            }
        }
        out.flip();
        return out;
    }

    /** Converts one level's pixels to the RGBA8 shape the sink's texture table carries. */
    ByteBuffer toRgba(int width, int height, int format, int type, ByteBuffer pixels) {
        return toRgba(width, height, format, type, pixels, GL_RGBA);
    }

    /**
     * As {@link #toRgba(int, int, int, int, ByteBuffer)}, with the texture's internal
     * format: when that format has no alpha channel, GL samples alpha as 1.0 no matter
     * what the upload's fourth byte holds, so the converted alpha is forced opaque.
     * Before issue #1880 the conversion never saw the internal format and copied the
     * upload's alpha byte verbatim on every path: a texture specified with a no-alpha
     * internal format whose (four-component) upload left its alpha byte at ~0 - Xaero's
     * map tiles, uploaded GL_BGRA / GL_UNSIGNED_INT_8_8_8_8 - landed in the RGBA8 mirror
     * with alpha ~0 and blended to the black background, while real GL would have shown
     * it fully opaque.
     */
    ByteBuffer toRgba(int width, int height, int format, int type, ByteBuffer pixels,
                      int internalFormat) {
        if (pixels == null) {
            return null;
        }
        ByteBuffer src = unpackRows(pixels.duplicate(), width, height, format, type);
        ByteBuffer rgba = convertToRgba8(width * height, format, type, src);
        if (rgba != null && internalFormatHasNoAlpha(internalFormat)) {
            forceOpaqueAlpha(rgba, width * height);
        }
        return rgba;
    }

    /** Whether a GL internal format carries no alpha channel (sampled alpha is 1.0). */
    static boolean internalFormatHasNoAlpha(int internalFormat) {
        return switch (internalFormat) {
            case GL_RGB, GL_RED, GL_RG, 0x1909 /* GL_LUMINANCE */,
                 0x8051 /* GL_RGB8 */, 0x8229 /* GL_R8 */, 0x822B /* GL_RG8 */,
                 0x8C40 /* GL_SRGB */, 0x8C41 /* GL_SRGB8 */,
                 0x881B /* GL_RGB16F */, 0x8815 /* GL_RGB32F */,
                 0x8C3A /* GL_R11F_G11F_B10F */, 0x8D8F /* GL_RGB9_E5 */ -> true;
            default -> false;
        };
    }

    /** Sets every converted pixel's alpha byte to 0xFF, in place. */
    private static void forceOpaqueAlpha(ByteBuffer rgba, int count) {
        int base = rgba.position();
        int limit = Math.min(rgba.limit(), base + count * 4);
        for (int at = base + 3; at < limit; at += 4) {
            rgba.put(at, (byte) 0xFF);
        }
    }

    /**
     * Converts a volume's pixels to the same RGBA8 shape: the slice-stride unpack runs
     * first, then the per-pixel conversion the 2D path uses, over the whole volume at
     * once - the conversion is per-pixel, so a tightly packed volume converts exactly
     * like one tall image. A depth of 1 is the 2D path itself.
     */
    /** The internal format the volume conversion in flight belongs to (issue #1880). */
    private int volumeInternalFormat = GL_RGBA;

    ByteBuffer toRgbaVolume(int width, int height, int depth, int format, int type,
                            ByteBuffer pixels) {
        return toRgbaVolume(width, height, depth, format, type, pixels, GL_RGBA);
    }

    ByteBuffer toRgbaVolume(int width, int height, int depth, int format, int type,
                            ByteBuffer pixels, int internalFormat) {
        if (pixels == null) {
            return null;
        }
        if (depth <= 1) {
            return toRgba(width, height, format, type, pixels, internalFormat);
        }
        this.volumeInternalFormat = internalFormat;
        ByteBuffer tight = unpackVolume(pixels.duplicate(), width, height, depth, format, type);
        ByteBuffer rgba = convertToRgba8(width * height * depth, format, type, tight);
        if (rgba != null && internalFormatHasNoAlpha(volumeInternalFormat)) {
            forceOpaqueAlpha(rgba, width * height * depth);
        }
        return rgba;
    }

    /** The per-pixel conversion half of {@link #toRgba}: {@code src} is already tightly packed. */
    private ByteBuffer convertToRgba8(int count, int format, int type, ByteBuffer src) {
        ByteBuffer out = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder());
        if (format == GL_RGBA && (type == GL_UNSIGNED_BYTE
                || type == GL_UNSIGNED_INT_8_8_8_8_REV)) {
            // UNSIGNED_INT_8_8_8_8_REV extracts the first component from the
            // word's least significant byte, so on a little-endian host the
            // memory order of an RGBA upload in that type IS R,G,B,A - the
            // passthrough below is its correct conversion, not an approximation.
            int limit = Math.min(src.remaining(), count * 4);
            ByteBuffer slice = src.slice();
            slice.limit(limit);
            out.put(slice);
        } else if (format == GL_BGRA && type == GL_UNSIGNED_INT_8_8_8_8_REV) {
            // Packed BGRA in memory order B,G,R,A per pixel already equals RGBA byte order
            // on a little-endian read of the packed int; the bytes in the buffer are B,G,R,A.
            for (int i = 0; i < count && src.remaining() >= 4; i++) {
                byte b = src.get(), g = src.get(), r = src.get(), a = src.get();
                out.put(r).put(g).put(b).put(a);
            }
        } else if (format == GL_BGRA && type == GL_UNSIGNED_BYTE) {
            for (int i = 0; i < count && src.remaining() >= 4; i++) {
                byte b = src.get(), g = src.get(), r = src.get(), a = src.get();
                out.put(r).put(g).put(b).put(a);
            }
        } else if (format == GL_RGBA && type == GL_UNSIGNED_INT_8_8_8_8) {
            // The non-REV packed type extracts the first component from the
            // word's MOST significant byte, so the memory order is A,B,G,R -
            // the old passthrough read those bytes back as R,G,B,A and rotated
            // every channel of such an upload (BH11 candidate C1, confirmed:
            // the desktop path applies no GLES remap to this type).
            for (int i = 0; i < count && src.remaining() >= 4; i++) {
                byte a = src.get(), b = src.get(), g = src.get(), r = src.get();
                out.put(r).put(g).put(b).put(a);
            }
        } else if (format == GL_BGRA && type == GL_UNSIGNED_INT_8_8_8_8) {
            // Same extraction order with a BGRA format: memory order A,R,G,B.
            for (int i = 0; i < count && src.remaining() >= 4; i++) {
                byte a = src.get(), r = src.get(), g = src.get(), b = src.get();
                out.put(r).put(g).put(b).put(a);
            }
        } else if ((format == GL_RGB || format == GL_BGR) && type == GL_UNSIGNED_BYTE) {
            boolean bgr = format == GL_BGR;
            for (int i = 0; i < count && src.remaining() >= 3; i++) {
                byte c0 = src.get(), c1 = src.get(), c2 = src.get();
                if (bgr) {
                    out.put(c2).put(c1).put(c0);
                } else {
                    out.put(c0).put(c1).put(c2);
                }
                out.put((byte) 0xFF);
            }
        } else if (format == GL_RED && type == GL_UNSIGNED_BYTE) {
            for (int i = 0; i < count && src.hasRemaining(); i++) {
                byte r = src.get();
                out.put(r).put((byte) 0).put((byte) 0).put((byte) 0xFF);
            }
        } else if (format == GL_LUMINANCE && type == GL_UNSIGNED_BYTE) {
            for (int i = 0; i < count && src.hasRemaining(); i++) {
                byte l = src.get();
                out.put(l).put(l).put(l).put((byte) 0xFF);
            }
        } else if (format == GL_LUMINANCE_ALPHA && type == GL_UNSIGNED_BYTE) {
            for (int i = 0; i < count && src.remaining() >= 2; i++) {
                byte l = src.get(), a = src.get();
                out.put(l).put(l).put(l).put(a);
            }
        } else if (format == GL_ALPHA && type == GL_UNSIGNED_BYTE) {
            for (int i = 0; i < count && src.hasRemaining(); i++) {
                byte a = src.get();
                out.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put(a);
            }
        } else {
            // An unconverted shape. The old form passed the bytes through whenever
            // the size happened to match RGBA8, which is only correct for the
            // shapes converted above: a packed 2_10_10_10 word, say, rode through
            // as if it were four channel bytes. The level's dimensions still
            // record (the callers do that), but its content now drops counted
            // instead of landing rotated or packed (BH11 candidate C1).
            DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE,
                    "pixel upload in unconverted format 0x" + Integer.toHexString(format)
                            + " / type 0x" + Integer.toHexString(type)
                            + " has no RGBA8 conversion; its content is dropped");
            return null;
        }
        out.flip();
        return out;
    }

    private void texImage(int textureId, DirectGlRecords.Texture rec, int level, int internalFormat,
                          int width, int height, int format, int type, ByteBuffer pixels) {
        if (rec == null) {
            return;
        }
        if (level == 0) {
            rec.width = width;
            rec.height = height;
            rec.depth = 1;
            rec.internalFormat = internalFormat;
            rec.dim = TextureDim.TEX_2D;
        }
        if (this.shell.sink() == null) {
            return;
        }
        if (level == 0) {
            ensureSinkTextureShape(textureId, rec);
        }
        if (rec.sinkCreated && pixels != null) {
            ByteBuffer rgba = toRgba(width, height, format, type, pixels,
                    level == 0 ? internalFormat : rec.internalFormat);
            if (rgba != null) {
                this.shell.sink().textureOps().writeTexture(rec.sinkId, level, 0, 0, width, height,
                        MemorySegment.ofBuffer(rgba));
            }
        }
    }

    /**
     * Whether the record's shape belongs on a sink-held sampled image rather than in
     * the 2D texture table: a 1D or 3D dimension, or a block-compressed format the
     * table's RGBA8 shape cannot carry (R-355/R-356). A plain 2D texture - RGBA8 or a
     * depth shape - stays on the table path it has always taken.
     */
    private static boolean sampledShape(DirectGlRecords.Texture rec) {
        return rec.dim == TextureDim.TEX_1D || rec.dim == TextureDim.TEX_3D
                || DirectGlCompressedFormats.isCompressed(rec.internalFormat);
    }

    /** The VkFormat a sampled image for the record's shape is created with. */
    private static int sampledVkFormat(DirectGlRecords.Texture rec) {
        DirectGlCompressedFormats.Format bc = DirectGlCompressedFormats.lookup(rec.internalFormat);
        return bc != null ? bc.vkFormat() : VK_FORMAT_R8G8B8A8_UNORM;
    }

    /** The mip-level count a sampled image for the record is asked for (0 = full chain). */
    private static int sampledMipLevels(DirectGlRecords.Texture rec) {
        return rec.storageLevels > 0 ? rec.storageLevels : 0;
    }

    /** Creates the record's sink texture at its recorded shape and remembers that shape. */
    private void createSinkTexture(DirectGlRecords.Texture rec) {
        if (sampledShape(rec)) {
            createSampledSinkTexture(rec);
            return;
        }
        rec.sinkId = this.shell.sink().textureOps()
                .createTexture2D(rec.width, rec.height, rec.internalFormat, 1);
        rec.sinkCreated = true;
        rec.sinkWidth = rec.width;
        rec.sinkHeight = rec.height;
        rec.sinkFormat = rec.internalFormat;
        rec.sinkDepth = 1;
        rec.sinkDim = null;
        rec.sinkVkFormat = 0;
        rec.sinkMipLevels = 0;
        forwardMaxLevel(rec);
        forwardBaseLevel(rec);
    }

    /**
     * Creates the record's sink-held sampled image and pushes the guest's standing
     * sampler state with it, so a texture whose parameters were set before its first
     * upload samples the way the guest left them, not the way the sink defaults.
     * A sink that cannot serve the shape (it answers 0) leaves the record uncreated:
     * the upload seats then refuse the content counted, the same disposition an
     * unconverted pixel shape takes.
     */
    private void createSampledSinkTexture(DirectGlRecords.Texture rec) {
        TextureDim dim = rec.dim != null ? rec.dim : TextureDim.TEX_2D;
        long id = this.shell.sink().textureOps().createTexture(new TextureSpec(dim,
                rec.width, rec.height, rec.depth, sampledVkFormat(rec), sampledMipLevels(rec),
                DirectGlCompressedFormats.isCompressed(rec.internalFormat)));
        if (id == 0L) {
            noteUnservedTextureContent("sampled image shape (dim " + dim + ", internal format 0x"
                    + Integer.toHexString(rec.internalFormat)
                    + ") is not served by the sink; the texture's content is dropped");
            return;
        }
        rec.sinkId = id;
        rec.sinkCreated = true;
        rec.sinkWidth = rec.width;
        rec.sinkHeight = rec.height;
        rec.sinkDepth = rec.depth;
        rec.sinkFormat = rec.internalFormat;
        rec.sinkDim = dim;
        rec.sinkVkFormat = sampledVkFormat(rec);
        rec.sinkMipLevels = sampledMipLevels(rec);
        forwardMaxLevel(rec);
        forwardBaseLevel(rec);
        forwardSamplerParams(rec);
    }

    /**
     * Brings the record's sink texture to its recorded shape: created on first use, and
     * re-created when a re-specification (glTexImage / glTexStorage with a new size or
     * format) moved the recorded dimensions away from the shape the live sink texture
     * was created with. Without the re-creation the old sink texture keeps its creation
     * dimensions forever: the sink refuses writes sized for the new shape, and a
     * framebuffer realizing against the stale record can never be created (BH4-1).
     * Re-creation invalidates every framebuffer attaching the texture, the same shape
     * renderbuffer re-specification uses. The caller guarantees a sink is connected.
     */
    void ensureSinkTextureShape(int textureId, DirectGlRecords.Texture rec) {
        if (!rec.sinkCreated) {
            createSinkTexture(rec);
            return;
        }
        if (sinkShapeCurrent(rec)) {
            return;
        }
        this.shell.sink().textureOps().destroyTexture(rec.sinkId);
        rec.sinkCreated = false;
        createSinkTexture(rec);
        this.shell.framebufferController.invalidateFramebuffersAttachingTexture(textureId);
    }

    /**
     * Whether the live sink texture still matches the record's shape. A table texture
     * compares the three fields it has always compared; a sampled image compares its
     * full creation shape, and a record that crossed between the two families - a 2D
     * texture re-specified as 3D, a plain texture re-specified compressed - never
     * matches, so the crossing re-creates it on the other side.
     */
    private static boolean sinkShapeCurrent(DirectGlRecords.Texture rec) {
        if (sampledShape(rec)) {
            return rec.sinkDim != null
                    && rec.sinkWidth == rec.width && rec.sinkHeight == rec.height
                    && rec.sinkDepth == rec.depth && rec.sinkFormat == rec.internalFormat
                    && rec.sinkVkFormat == sampledVkFormat(rec)
                    && rec.sinkMipLevels == sampledMipLevels(rec);
        }
        return rec.sinkDim == null
                && rec.sinkWidth == rec.width && rec.sinkHeight == rec.height
                && rec.sinkFormat == rec.internalFormat;
    }

    private void texSubImage(int textureId, DirectGlRecords.Texture rec, int level, int x, int y,
                             int width, int height, int format, int type, ByteBuffer pixels) {
        if (rec == null || this.shell.sink() == null || !rec.sinkCreated || pixels == null) {
            return;
        }
        ByteBuffer rgba = toRgba(width, height, format, type, pixels, rec.internalFormat);
        if (rgba != null) {
            this.shell.sink().textureOps().writeTexture(rec.sinkId, level, x, y, width, height,
                    MemorySegment.ofBuffer(rgba));
        }
    }

    /**
     * The byte form of a typed client buffer, in native order, covering exactly the
     * buffer's remaining elements. Every caller consumes the result synchronously
     * (a copy into a buffer shadow, or the texture conversion's read), so the
     * result is never retained - which is what makes the two no-allocation shapes
     * below sound:
     *
     * <ul>
     *   <li>A direct buffer in native order is handed back as a zero-copy view
     *   of the caller's own memory. The old shape copied it into a fresh
     *   allocateDirect on every call, and the receiving side (bufferDataImpl's
     *   shadow, the texture conversion) copied again - two native allocations
     *   and two copies per typed upload (R4-18).</li>
     *   <li>Everything else takes a value copy into one reusable scratch
     *   instead of a fresh allocation: a foreign-order buffer (whose values
     *   the old copy silently re-encoded to native order), and every heap
     *   buffer - a heap typed buffer reports the native order, but its memory
     *   segment is not byte-array backed, so no byte view of it exists
     *   (MemorySegment.asByteBuffer refuses it).</li>
     * </ul>
     */
    static ByteBuffer bufferOf(IntBuffer buffer) {
        if (buffer == null) {
            return null;
        }
        if (buffer.isDirect() && buffer.order() == ByteOrder.nativeOrder()) {
            return MemorySegment.ofBuffer(buffer.duplicate()).asByteBuffer()
                    .order(ByteOrder.nativeOrder());
        }
        IntBuffer view = buffer.duplicate();
        int bytes = view.remaining() * 4;
        ByteBuffer out = bufferOfScratch(bytes);
        out.asIntBuffer().put(view);
        out.limit(bytes);
        return out;
    }

    private static ByteBuffer bufferOf(FloatBuffer buffer) {
        if (buffer == null) {
            return null;
        }
        if (buffer.isDirect() && buffer.order() == ByteOrder.nativeOrder()) {
            return MemorySegment.ofBuffer(buffer.duplicate()).asByteBuffer()
                    .order(ByteOrder.nativeOrder());
        }
        FloatBuffer view = buffer.duplicate();
        int bytes = view.remaining() * 4;
        ByteBuffer out = bufferOfScratch(bytes);
        out.asFloatBuffer().put(view);
        out.limit(bytes);
        return out;
    }

    private static ByteBuffer bufferOf(DoubleBuffer buffer) {
        if (buffer == null) {
            return null;
        }
        if (buffer.isDirect() && buffer.order() == ByteOrder.nativeOrder()) {
            return MemorySegment.ofBuffer(buffer.duplicate()).asByteBuffer()
                    .order(ByteOrder.nativeOrder());
        }
        DoubleBuffer view = buffer.duplicate();
        int bytes = view.remaining() * 8;
        ByteBuffer out = bufferOfScratch(bytes);
        out.asDoubleBuffer().put(view);
        out.limit(bytes);
        return out;
    }

    static ByteBuffer bufferOf(ShortBuffer buffer) {
        if (buffer == null) {
            return null;
        }
        if (buffer.isDirect() && buffer.order() == ByteOrder.nativeOrder()) {
            return MemorySegment.ofBuffer(buffer.duplicate()).asByteBuffer()
                    .order(ByteOrder.nativeOrder());
        }
        ShortBuffer view = buffer.duplicate();
        int bytes = view.remaining() * 2;
        ByteBuffer out = bufferOfScratch(bytes);
        out.asShortBuffer().put(view);
        out.limit(bytes);
        return out;
    }

    private static final ThreadLocal<ByteBuffer> BUFFER_OF_SCRATCH = new ThreadLocal<>();

    /**
     * The one reusable scratch the foreign-order copy lands in, grown
     * geometrically and handed out cleared (position 0, limit = capacity; the
     * caller narrows the limit to the written length). Thread-local because
     * bufferOf is static while its callers sit on whichever thread drives the
     * runtime; the synchronous-consumption contract above is what makes sharing
     * one scratch per thread sound.
     */
    private static ByteBuffer bufferOfScratch(int bytes) {
        ByteBuffer scratch = BUFFER_OF_SCRATCH.get();
        if (scratch == null || scratch.capacity() < bytes) {
            int capacity = Math.max(bytes, scratch == null ? 256 : scratch.capacity() * 2);
            scratch = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
            BUFFER_OF_SCRATCH.set(scratch);
        }
        scratch.clear();
        return scratch;
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height,
                           int border, int format, int type, ByteBuffer pixels) {
        DirectGlRecords.Texture rec = boundTexture(target);
        texImage(boundTextureId(target), rec, level, internalFormat, width, height, format, type, pixels);
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height,
                           int border, int format, int type, IntBuffer pixels) {
        texImage2D(target, level, internalFormat, width, height, border, format, type, bufferOf(pixels));
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height,
                           int border, int format, int type, FloatBuffer pixels) {
        texImage2D(target, level, internalFormat, width, height, border, format, type, bufferOf(pixels));
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height,
                           int border, int format, int type, DoubleBuffer pixels) {
        texImage2D(target, level, internalFormat, width, height, border, format, type, bufferOf(pixels));
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height,
                           int border, int format, int type, long pixelBufferOffset) {
        DirectGlRecords.Texture rec = boundTexture(target);
        ByteBuffer pixels = readBoundPixelBuffer(pixelBufferOffset, width, height, format, type);
        texImage(boundTextureId(target), rec, level, internalFormat, width, height, format, type, pixels);
    }

    public void texSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                              int format, int type, ByteBuffer pixels) {
        texSubImage(0, boundTexture(target), level, xoffset, yoffset, width, height, format, type, pixels);
    }

    public void texSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                              int format, int type, IntBuffer pixels) {
        texSubImage2D(target, level, xoffset, yoffset, width, height, format, type, bufferOf(pixels));
    }

    public void texSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                              int format, int type, long pixels) {
        ByteBuffer data = readBoundPixelBuffer(pixels, width, height, format, type);
        texSubImage2D(target, level, xoffset, yoffset, width, height, format, type, data);
    }

    public void textureSubImage2D(int texture, int level, int xoffset, int yoffset, int width,
                                  int height, int format, int type, ByteBuffer pixels) {
        texSubImage(texture, this.textures.get(texture), level, xoffset, yoffset, width, height,
                format, type, pixels);
    }

    public void textureSubImage2D(int texture, int level, int xoffset, int yoffset, int width,
                                  int height, int format, int type, IntBuffer pixels) {
        textureSubImage2D(texture, level, xoffset, yoffset, width, height, format, type, bufferOf(pixels));
    }

    public void textureImage2DEXT(int texture, int target, int level, int internalformat, int width,
                                  int height, int border, int format, int type, ByteBuffer pixels) {
        texImage(texture, this.textures.get(texture), level, internalformat, width, height, format, type, pixels);
    }

    public void textureImage2DEXT(int texture, int target, int level, int internalformat, int width,
                                  int height, int border, int format, int type, IntBuffer pixels) {
        textureImage2DEXT(texture, target, level, internalformat, width, height, border, format, type,
                bufferOf(pixels));
    }

    /** Reads pixels out of the bound GL_PIXEL_UNPACK_BUFFER's shadow, when one is bound. */
    private ByteBuffer readBoundPixelBuffer(long offset, int width, int height, int format, int type) {
        int bufferId = this.boundBuffers.get(0x88EC); // GL_PIXEL_UNPACK_BUFFER
        if (bufferId == 0) {
            return null;
        }
        // The source reads through the point-of-need shadow like every other reader:
        // a pixel unpack buffer whose bytes live only in the capture mirror or a
        // native residence has no shadow until it is adopted, and reading it
        // unadopted silently uploaded no pixels at all (R-348).
        DirectGlRecords.Buffer buffer = recordWithShadow(bufferId);
        if (buffer == null || buffer.shadow == null) {
            return null;
        }
        ByteBuffer view = buffer.shadow.duplicate();
        if (offset >= view.capacity()) {
            return null;
        }
        view.position((int) offset);
        return view.slice();
    }

    /**
     * The counted form of a texture-content drop this converter does not serve
     * (BH11-9 / candidate C2): the dimensions still record, so parameter queries
     * stay consistent, but the content's loss is a census number in the run
     * rather than the silence it used to be.
     */
    private static void noteUnservedTextureContent(String what) {
        DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE, what);
    }

    /**
     * Uploads one whole level of a sampled image: the level-0 call creates the sink
     * image at its recorded shape (the shape seat every re-specification also passes
     * through), and the converted bytes land as one region. Content for a texture the
     * sink holds no sampled image for - a level written before its level 0, or a shape
     * the sink refused at creation - drops counted, the disposition this seat had
     * before the sampled path existed.
     */
    private void uploadSampledLevel(DirectGlRecords.Texture rec, int textureId, int level,
                                    int width, int height, int depth, int format, int type,
                                    ByteBuffer pixels) {
        if (pixels == null) {
            return;
        }
        if (rec == null || this.shell.sink() == null) {
            noteUnservedTextureContent("texture content with no sampled-image seat"
                    + " (no texture bound, or no sink attached) is dropped");
            return;
        }
        if (level == 0) {
            ensureSinkTextureShape(textureId, rec);
        }
        if (!rec.sinkCreated || rec.sinkDim == null) {
            noteUnservedTextureContent("texture content for a level whose sampled image"
                    + " does not exist is dropped");
            return;
        }
        ByteBuffer rgba = toRgbaVolume(width, height, depth, format, type, pixels, rec.internalFormat);
        if (rgba != null) {
            this.shell.sink().textureOps().uploadTextureRegion(rec.sinkId,
                    new TextureRegion(level, 0, 0, 0, width, height, depth),
                    MemorySegment.ofBuffer(rgba));
        }
    }

    /** Uploads one sub-volume of an existing sampled image, converted like a whole level. */
    private void uploadSampledRegion(DirectGlRecords.Texture rec, int level, int x, int y, int z,
                                     int width, int height, int depth, int format, int type,
                                     ByteBuffer pixels) {
        if (pixels == null) {
            return;
        }
        if (rec == null || this.shell.sink() == null) {
            noteUnservedTextureContent("texture sub-image content with no sampled-image"
                    + " seat (no texture bound, or no sink attached) is dropped");
            return;
        }
        if (!rec.sinkCreated || rec.sinkDim == null) {
            noteUnservedTextureContent("texture sub-image content for a texture with no"
                    + " sampled image is dropped");
            return;
        }
        ByteBuffer rgba = toRgbaVolume(width, height, depth, format, type, pixels, rec.internalFormat);
        if (rgba != null) {
            this.shell.sink().textureOps().uploadTextureRegion(rec.sinkId,
                    new TextureRegion(level, x, y, z, width, height, depth),
                    MemorySegment.ofBuffer(rgba));
        }
    }

    public void texImage1D(int target, int level, int internalFormat, int width, int border,
                           int format, int type, ByteBuffer pixels) {
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null && level == 0) {
            rec.width = width;
            rec.height = 1;
            rec.depth = 1;
            rec.internalFormat = internalFormat;
            rec.dim = TextureDim.TEX_1D;
        }
        uploadSampledLevel(rec, boundTextureId(target), level, width, 1, 1, format, type, pixels);
    }

    public void texImage3D(int target, int level, int internalFormat, int width, int height,
                           int depth, int border, int format, int type, ByteBuffer pixels) {
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null && level == 0) {
            rec.width = width;
            rec.height = height;
            rec.depth = depth;
            rec.internalFormat = internalFormat;
            rec.dim = TextureDim.TEX_3D;
        }
        uploadSampledLevel(rec, boundTextureId(target), level, width, height, depth,
                format, type, pixels);
    }

    public void texImage3D(int target, int level, int internalFormat, int width, int height,
                           int depth, int border, int format, int type, IntBuffer pixels) {
        texImage3D(target, level, internalFormat, width, height, depth, border, format, type,
                bufferOf(pixels));
    }

    public void texSubImage1D(int target, int level, int xoffset, int width, int format, int type,
                              ByteBuffer pixels) {
        uploadSampledRegion(boundTexture(target), level, xoffset, 0, 0, width, 1, 1,
                format, type, pixels);
    }

    public void texSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset,
                              int width, int height, int depth, int format, int type, ByteBuffer pixels) {
        uploadSampledRegion(boundTexture(target), level, xoffset, yoffset, zoffset,
                width, height, depth, format, type, pixels);
    }

    public void textureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset,
                                  int width, int height, int depth, int format, int type,
                                  ByteBuffer pixels) {
        uploadSampledRegion(this.textures.get(texture), level, xoffset, yoffset, zoffset,
                width, height, depth, format, type, pixels);
    }

    public void texStorage1D(int target, int levels, int internalFormat, int width) {
        storage(boundTextureId(target), boundTexture(target), TextureDim.TEX_1D, levels,
                internalFormat, width, 1, 1);
    }

    public void texStorage2D(int target, int levels, int internalFormat, int width, int height) {
        DirectGlRecords.Texture rec = boundTexture(target);
        storage(boundTextureId(target), rec, TextureDim.TEX_2D, levels, internalFormat,
                width, height, 1);
    }

    public void texStorage3D(int target, int levels, int internalFormat, int width, int height, int depth) {
        DirectGlRecords.Texture rec = boundTexture(target);
        storage(boundTextureId(target), rec, TextureDim.TEX_3D, levels, internalFormat,
                width, height, depth);
    }

    public void textureStorage1D(int texture, int levels, int internalFormat, int width) {
        storage(texture, this.textures.get(texture), TextureDim.TEX_1D, levels,
                internalFormat, width, 1, 1);
    }

    public void textureStorage2D(int texture, int levels, int internalFormat, int width, int height) {
        storage(texture, this.textures.get(texture), TextureDim.TEX_2D, levels, internalFormat,
                width, height, 1);
    }

    public void textureStorage3D(int texture, int levels, int internalFormat, int width, int height,
                                 int depth) {
        storage(texture, this.textures.get(texture), TextureDim.TEX_3D, levels, internalFormat,
                width, height, depth);
    }

    /**
     * The immutable-storage seat: the record takes the declared shape whole - dimension,
     * level count and extents together - and the sink texture is created at it. The 1D
     * and 3D forms used to record dimensions and stop (1D), or create a 2D table
     * texture for a 3D shape (3D); both now land on the sampled-image path their
     * dimension names, with the declared level count carried into the creation.
     */
    private void storage(int textureId, DirectGlRecords.Texture rec, TextureDim dim, int levels,
                         int internalFormat, int width, int height, int depth) {
        if (rec == null) {
            return;
        }
        rec.width = width;
        rec.height = height;
        rec.depth = depth;
        rec.internalFormat = internalFormat;
        rec.dim = dim;
        rec.storageLevels = levels;
        if (this.shell.sink() != null) {
            ensureSinkTextureShape(textureId, rec);
        }
    }

    /**
     * Uploads one compressed level (or sub-rectangle of one) into a BC sampled image:
     * the bytes are the format's own blocks, passed through untouched - a compressed
     * upload is never converted, only measured. An upload shorter than the block
     * arithmetic requires drops counted rather than landing truncated.
     */
    private void uploadCompressedRegion(DirectGlRecords.Texture rec,
                                        DirectGlCompressedFormats.Format format, int level,
                                        int x, int y, int width, int height, ByteBuffer pixels) {
        long expected = DirectGlCompressedFormats.expectedBytes(format, width, height);
        if (expected <= 0 || expected > Integer.MAX_VALUE || pixels.remaining() < expected) {
            noteUnservedTextureContent("compressed upload of " + pixels.remaining()
                    + " bytes cannot fill the " + expected + " bytes its blocks require;"
                    + " its content is dropped");
            return;
        }
        ByteBuffer view = pixels.duplicate();
        view.limit(view.position() + (int) expected);
        this.shell.sink().textureOps().uploadTextureRegion(rec.sinkId,
                new TextureRegion(level, x, y, 0, width, height, 1),
                MemorySegment.ofBuffer(view));
    }

    /**
     * The shared compressed-image seat: the level-0 call records the shape and creates
     * the BC sampled image at it; the bytes then land whole. A format outside the BC
     * table is not mis-served - it refuses counted, as it did before this path existed.
     */
    private void compressedImage(DirectGlRecords.Texture rec, int textureId,
                                 int internalFormat, int level, int width, int height,
                                 ByteBuffer pixels) {
        DirectGlCompressedFormats.Format format = DirectGlCompressedFormats.lookup(internalFormat);
        if (format == null) {
            if (pixels != null) {
                noteUnservedTextureContent("compressed texture content (internal format 0x"
                        + Integer.toHexString(internalFormat) + ") is not a BC format this"
                        + " converter serves; the level's dimensions record and its content"
                        + " is dropped");
            }
            return;
        }
        if (rec != null && level >= 0) {
            long levelBytes = DirectGlCompressedFormats.expectedBytes(format, width, height);
            if (levelBytes > 0 && levelBytes <= Integer.MAX_VALUE) {
                rec.compressedLevelSizes.put(level, (int) levelBytes);
            }
        }
        if (pixels == null) {
            return;
        }
        if (rec == null || this.shell.sink() == null) {
            noteUnservedTextureContent("compressed texture content with no sampled-image"
                    + " seat (no texture bound, or no sink attached) is dropped");
            return;
        }
        if (level == 0) {
            ensureSinkTextureShape(textureId, rec);
        }
        if (!rec.sinkCreated || rec.sinkDim == null) {
            noteUnservedTextureContent("compressed texture content for a level whose BC"
                    + " image does not exist is dropped");
            return;
        }
        uploadCompressedRegion(rec, format, level, 0, 0, width, height, pixels);
    }

    public void compressedTexImage2D(int target, int level, int internalFormat, int width, int height,
                                     int border, ByteBuffer pixels) {
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null && level == 0) {
            rec.width = width;
            rec.height = height;
            rec.depth = 1;
            rec.internalFormat = internalFormat;
            rec.dim = TextureDim.TEX_2D;
        }
        compressedImage(rec, boundTextureId(target), internalFormat, level, width, height, pixels);
    }

    public void compressedTexImage2D(int target, int level, int internalFormat, int width, int height,
                                     int border, int imageSize, long data) {
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null && level == 0) {
            rec.width = width;
            rec.height = height;
            rec.depth = 1;
            rec.internalFormat = internalFormat;
            rec.dim = TextureDim.TEX_2D;
        }
        // The addressed form reads through the bound pixel unpack buffer's shadow, the
        // point-of-need seat every addressed upload takes; an address with no buffer
        // behind it names native memory this layer does not read, and refuses counted.
        ByteBuffer pixels = imageSize > 0 ? readBoundPixelBufferBytes(data, imageSize) : null;
        if (pixels == null && data != 0L && imageSize > 0) {
            noteUnservedTextureContent(DirectGlCompressedFormats.isCompressed(internalFormat)
                    ? "compressed texture content addressed outside a pixel unpack buffer"
                            + " is not readable at this layer; its content is dropped"
                    : "compressed texture content (internal format 0x"
                            + Integer.toHexString(internalFormat) + ") is not a BC format this"
                            + " converter serves; its content is dropped");
            return;
        }
        compressedImage(rec, boundTextureId(target), internalFormat, level, width, height, pixels);
    }

    public void compressedTexSubImage2D(int target, int level, int xoffset, int yoffset,
                                        int width, int height, int format, ByteBuffer pixels) {
        DirectGlRecords.Texture rec = boundTexture(target);
        DirectGlCompressedFormats.Format bc = DirectGlCompressedFormats.lookup(format);
        if (bc == null || rec == null || pixels == null || this.shell.sink() == null
                || !rec.sinkCreated || rec.sinkDim == null) {
            if (pixels != null) {
                noteUnservedTextureContent("compressed sub-image content (format 0x"
                        + Integer.toHexString(format) + ") has no BC image to land in;"
                        + " its content is dropped");
            }
            return;
        }
        uploadCompressedRegion(rec, bc, level, xoffset, yoffset, width, height, pixels);
    }

    /** Reads exactly {@code length} bytes out of the bound pixel unpack buffer's shadow. */
    private ByteBuffer readBoundPixelBufferBytes(long offset, int length) {
        int bufferId = this.boundBuffers.get(0x88EC); // GL_PIXEL_UNPACK_BUFFER
        if (bufferId == 0 || length <= 0) {
            return null;
        }
        DirectGlRecords.Buffer buffer = recordWithShadow(bufferId);
        if (buffer == null || buffer.shadow == null
                || offset < 0 || offset + length > buffer.shadow.capacity()) {
            return null;
        }
        ByteBuffer view = buffer.shadow.duplicate();
        view.position((int) offset);
        view.limit((int) (offset + length));
        return view.slice();
    }

    public void compressedTexImage3D(int target, int level, int internalFormat, int width, int height,
                                     int depth, int border, ByteBuffer pixels) {
        if (pixels != null) {
            noteUnservedTextureContent("compressed 3D texture content is not served by the"
                    + " sink's texture table; its content is dropped");
        }
    }

    public void compressedTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset,
                                        int width, int height, int depth, int format, ByteBuffer pixels) {
        if (pixels != null) {
            noteUnservedTextureContent("compressed 3D texture sub-image content is not served"
                    + " by the sink's texture table; its content is dropped");
        }
    }

    public void compressedTextureSubImage3D(int texture, int level, int xoffset, int yoffset,
                                            int zoffset, int width, int height, int depth, int format,
                                            ByteBuffer pixels) {
        if (pixels != null) {
            noteUnservedTextureContent("compressed 3D texture sub-image content is not served"
                    + " by the sink's texture table; its content is dropped");
        }
    }

    public void copyTexImage1D(int target, int level, int internalFormat, int x, int y, int width,
                               int border) {
        noteUnservedTextureContent("copyTexImage into a 1D texture is not served by the 2D"
                + " sink texture table; nothing is copied");
    }

    public void copyTexImage2D(int target, int level, int internalFormat, int x, int y, int width,
                               int height, int border) {
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null && level == 0) {
            rec.width = width;
            rec.height = height;
            rec.internalFormat = internalFormat;
        }
        copyTexelsFromReadBuffer(rec, boundTextureId(target), level, 0, 0, x, y, width, height,
                internalFormat);
    }

    public void copyTexSubImage1D(int target, int level, int xoffset, int x, int y, int width) {
        noteUnservedTextureContent("copyTexSubImage into a 1D texture is not served by the 2D"
                + " sink texture table; nothing is copied");
    }

    public void copyTexSubImage2D(int target, int level, int xoffset, int yoffset, int x, int y,
                                  int width, int height) {
        DirectGlRecords.Texture rec = boundTexture(target);
        copyTexelsFromReadBuffer(rec, boundTextureId(target), level, xoffset, yoffset, x, y,
                width, height, rec == null ? 0 : rec.internalFormat);
    }

    public void copyTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset,
                                  int x, int y, int width, int height) {
        noteUnservedTextureContent("copyTexSubImage into a 3D texture is not served by the 2D"
                + " sink texture table; nothing is copied");
    }

    public void copyTextureSubImage2D(int texture, int target, int level, int xoffset, int yoffset,
                                      int x, int y, int width, int height) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        copyTexelsFromReadBuffer(rec, texture, level, xoffset, yoffset, x, y, width, height,
                rec == null ? 0 : rec.internalFormat);
    }

    private int boundTextureId(int target) {
        return this.boundTextures.getOrDefault(
                DirectGlStateTracker.textureKey(this.activeTextureUnit, target), 0);
    }

    /**
     * The shared seat of glCopyTexImage2D / glCopyTexSubImage2D (and the DSA sub-image
     * form): the read framebuffer's color content lands in the destination texture
     * through the sink's framebuffer blit, with a transient framebuffer wrapping the
     * texture - the same image a guest framebuffer attachment writes into, so the copy
     * is visible to later sampling exactly as a rendered attachment is. Shapes the
     * machinery cannot express are refused into the refusal census instead of the
     * silent no-op this replaced: a mip level above 0 (sink textures carry a single
     * level) and a depth/stencil internal format (the blit seat here is the color
     * attachment; the texture record's sink image is a color image).
     */
    private void copyTexelsFromReadBuffer(DirectGlRecords.Texture rec, int textureId, int level,
                                          int xoffset, int yoffset, int x, int y, int width,
                                          int height, int internalFormat) {
        if (rec == null || this.shell.sink() == null || width <= 0 || height <= 0) {
            return;
        }
        if (level != 0) {
            DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE,
                    "copyTexImage into mip level " + level
                            + " (the framebuffer blit seat attaches level 0 only)");
            return;
        }
        if (internalFormat == GL_DEPTH_COMPONENT || internalFormat == GL_DEPTH_STENCIL
                || internalFormat == GL_STENCIL_INDEX) {
            DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE,
                    "copyTexImage of depth/stencil content is not served by the color blit seat");
            return;
        }
        long sinkTexture = this.shell.framebufferController.sinkTextureId(textureId);
        if (sinkTexture == 0L) {
            return; // the destination image is not defined yet; GL errors the same call
        }
        int readFramebuffer = this.shell.framebufferController.boundFramebufferId(GL_READ_FRAMEBUFFER);
        long source = this.shell.framebufferController.ensureSinkFramebuffer(readFramebuffer);
        if (readFramebuffer != 0 && source == 0L) {
            DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE,
                    "copyTexImage read framebuffer " + readFramebuffer + " could not be realized");
            return;
        }
        long wrap = this.shell.sink().framebufferOps().createFramebuffer(
                new long[] {sinkTexture}, 0L, rec.width, rec.height);
        if (wrap == 0L) {
            DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE,
                    "copyTexImage destination framebuffer could not be created");
            return;
        }
        try {
            this.shell.sink().framebufferOps().blitFramebuffer(source, wrap,
                    x, y, x + width, y + height, xoffset, yoffset, xoffset + width,
                    yoffset + height, DirectGlVulkanSink.COLOR_ASPECT, false);
        } finally {
            this.shell.sink().framebufferOps().destroyFramebuffer(wrap);
        }
    }

    public void copyTextureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset,
                                      int x, int y, int width, int height) {
        // The framebuffer blit seat copies colour into a 2D level; a 3D destination has
        // no seat there, so the call refuses counted instead of the silence it was.
        noteUnservedTextureContent("copyTextureSubImage into a 3D texture is not served"
                + " by the framebuffer blit seat; nothing is copied");
    }

    public void getTexImage(int target, int level, int format, int type, ByteBuffer pixels) {
        // Content the GPU holds is not read back in this stage (see the class doc); the
        // caller's buffer is zero-filled so no stale bytes leak through.
        if (pixels != null) {
            ByteBuffer view = pixels.duplicate();
            while (view.hasRemaining()) {
                view.put((byte) 0);
            }
        }
    }

    public void getTexImage(int target, int level, int format, int type, IntBuffer pixels) {
        if (pixels != null) {
            IntBuffer view = pixels.duplicate();
            while (view.hasRemaining()) {
                view.put(0);
            }
        }
    }

    public void getTexImage(int target, int level, int format, int type, long pixelBufferOffset) {
    }

    public void getTextureImage(int texture, int level, int format, int type, ByteBuffer pixels) {
        getTexImage(GL_TEXTURE_2D, level, format, type, pixels);
    }

    public void getCompressedTexImage(int target, int level, ByteBuffer pixels) {
        getTexImage(target, level, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    }

    /** Returns the recorded compressed byte size for {@code target}/{@code level}, or 0 if none. */
    public int compressedTexLevelSize(int target, int level) {
        DirectGlRecords.Texture rec = boundTexture(target);
        return rec == null || level < 0 ? 0 : rec.compressedLevelSizes.get(level);
    }

    public void getCompressedTextureImage(int texture, int level, ByteBuffer pixels) {
        getTexImage(GL_TEXTURE_2D, level, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    }

    public void texParameteri(int target, int pname, int param) {
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null) {
            rec.intParams.put(pname, param);
            if (isFloatSamplerParam(pname)) {
                // The int spelling is a write of the same float state: both seats move,
                // so the last write wins across spellings (the mirror record's rule).
                rec.floatParams.put(pname, param);
            }
            if (pname == GL_TEXTURE_MAX_LEVEL) {
                forwardMaxLevel(rec);
            }
            if (pname == GL_TEXTURE_BASE_LEVEL) {
                forwardBaseLevel(rec);
            }
            if (isSamplerParam(pname)) {
                forwardSamplerParams(rec);
            }
        }
    }

    public void texParameterf(int target, int pname, float param) {
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null) {
            rec.floatParams.put(pname, param);
            if (isFloatSamplerParam(pname)) {
                rec.intParams.put(pname, Math.round(param));
            }
            if (isSamplerParam(pname)) {
                forwardSamplerParams(rec);
            }
        }
    }

    public void texParameteriv(int target, int pname, IntBuffer params) {
        if (params.hasRemaining()) {
            texParameteri(target, pname, params.get(params.position()));
        }
    }

    public void texParameterfv(int target, int pname, FloatBuffer params) {
        if (pname == GL_TEXTURE_BORDER_COLOR) {
            // The one four-component pname (#2760): the whole vector lands in the record
            // and is forwarded, not the first component the scalar seat reads.
            DirectGlRecords.Texture rec = boundTexture(target);
            if (rec != null) {
                rec.borderColor = borderColorOf(params);
                forwardSamplerParams(rec);
            }
            return;
        }
        if (params.hasRemaining()) {
            texParameterf(target, pname, params.get(params.position()));
        }
    }

    /** The four border-colour components at the buffer's position; missing ones read 0. */
    private static float[] borderColorOf(FloatBuffer params) {
        float[] border = new float[4];
        for (int i = 0; i < 4 && params.position() + i < params.limit(); i++) {
            border[i] = params.get(params.position() + i);
        }
        return border;
    }

    public void texParameterIiv(int target, int pname, IntBuffer params) {
        texParameteriv(target, pname, params);
    }

    public void texParameterIuiv(int target, int pname, IntBuffer params) {
        texParameteriv(target, pname, params);
    }

    public void textureParameteri(int texture, int target, int pname, int param) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        if (rec != null) {
            rec.intParams.put(pname, param);
            if (isFloatSamplerParam(pname)) {
                rec.floatParams.put(pname, param);
            }
            if (pname == GL_TEXTURE_MAX_LEVEL) {
                forwardMaxLevel(rec);
            }
            if (pname == GL_TEXTURE_BASE_LEVEL) {
                forwardBaseLevel(rec);
            }
            if (isSamplerParam(pname)) {
                forwardSamplerParams(rec);
            }
        }
    }

    public void textureParameterf(int texture, int target, int pname, float param) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        if (rec != null) {
            rec.floatParams.put(pname, param);
            if (isFloatSamplerParam(pname)) {
                rec.intParams.put(pname, Math.round(param));
            }
            if (isSamplerParam(pname)) {
                forwardSamplerParams(rec);
            }
        }
    }

    public void textureParameteriv(int texture, int target, int pname, IntBuffer params) {
        if (params.hasRemaining()) {
            textureParameteri(texture, target, pname, params.get(params.position()));
        }
    }

    public void textureParameterfv(int texture, int target, int pname, FloatBuffer params) {
        if (pname == GL_TEXTURE_BORDER_COLOR) {
            DirectGlRecords.Texture rec = this.textures.get(texture);
            if (rec != null) {
                rec.borderColor = borderColorOf(params);
                forwardSamplerParams(rec);
            }
            return;
        }
        if (params.hasRemaining()) {
            textureParameterf(texture, target, pname, params.get(params.position()));
        }
    }

    public void textureParameterIiv(int texture, int target, int pname, IntBuffer params) {
        textureParameteriv(texture, target, pname, params);
    }

    public void textureParameterIuiv(int texture, int target, int pname, IntBuffer params) {
        textureParameteriv(texture, target, pname, params);
    }

    public int getTexParameteri(int target, int pname) {
        DirectGlRecords.Texture rec = boundTexture(target);
        return rec == null ? 0 : rec.intParams.getOrDefault(pname, 0);
    }

    public float getTexParameterf(int target, int pname) {
        DirectGlRecords.Texture rec = boundTexture(target);
        // floatParamOr, not getOrDefault: the ledger's default return value
        // is NaN, and fastutil 8's primitive getOrDefault dispatch treats
        // an absent key's NaN as a recorded value (NaN != NaN).
        return rec == null ? 0f : floatParamOr(rec, pname, 0f);
    }

    public int getTextureParameteri(int texture, int target, int pname) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        return rec == null ? 0 : rec.intParams.getOrDefault(pname, 0);
    }

    public float getTextureParameterf(int texture, int target, int pname) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        return rec == null ? 0f : floatParamOr(rec, pname, 0f);
    }

    public int getTexLevelParameteri(int target, int level, int pname) {
        DirectGlRecords.Texture rec = boundTexture(target);
        return levelParam(rec, level, pname);
    }

    public int getTextureLevelParameteri(int texture, int level, int pname) {
        return levelParam(this.textures.get(texture), level, pname);
    }

    private int levelParam(DirectGlRecords.Texture rec, int level, int pname) {
        if (rec == null) {
            return 0;
        }
        return switch (pname) {
            case GL_TEXTURE_WIDTH -> Math.max(1, rec.width >> level);
            case GL_TEXTURE_HEIGHT -> Math.max(1, rec.height >> level);
            case 0x8071 -> Math.max(1, rec.depth >> level); // GL_TEXTURE_DEPTH: the record holds the depth
            case GL_TEXTURE_INTERNAL_FORMAT -> rec.internalFormat;
            default -> 0;
        };
    }

    public void generateMipmap(int target) {
        // BH11-5: this used to be a comment-only no-op claiming the registry's
        // upload path serves converter textures. It does not - that path serves
        // the game's own captured textures, and a converter texture's chain is
        // generated by the sink texture itself when the guest asks, which is
        // what this forwards to now.
        DirectGlRecords.Texture rec = boundTexture(target);
        if (rec != null && rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().textureOps().generateMipmap(rec.sinkId);
        }
    }

    public void generateTextureMipmap(int texture) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        if (rec != null && rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().textureOps().generateMipmap(rec.sinkId);
        }
    }

    /**
     * Hands a recorded GL_TEXTURE_MAX_LEVEL to the sink texture, whose sampler
     * reach otherwise follows the content alone (BH11-5). Called when the
     * parameter is set and again when the sink texture is (re)created, so the
     * cap survives a re-specification.
     */
    private void forwardMaxLevel(DirectGlRecords.Texture rec) {
        if (rec == null || !rec.sinkCreated || this.shell.sink() == null) {
            return;
        }
        // One probe on a recorded non-zero level: the ledger's default
        // return is 0, so only a 0 answer needs containsKey to tell a
        // recorded 0 (which forwards, capping the sampler at the base
        // level) from absent (which forwards nothing), where
        // containsKey + get probed twice on every recorded level.
        int maxLevel = rec.intParams.get(GL_TEXTURE_MAX_LEVEL);
        if (maxLevel != 0 || rec.intParams.containsKey(GL_TEXTURE_MAX_LEVEL)) {
            this.shell.sink().textureOps().setTextureMaxLevel(rec.sinkId, maxLevel);
        }
    }

    /**
     * Hands a recorded GL_TEXTURE_BASE_LEVEL to the sink texture, whose sampler
     * otherwise reads from level 0 whatever the guest set. Called when the
     * parameter is set and again when the sink texture is (re)created, so the
     * base level survives a re-specification - the MAX_LEVEL seat's shape.
     */
    private void forwardBaseLevel(DirectGlRecords.Texture rec) {
        if (rec == null || !rec.sinkCreated || this.shell.sink() == null) {
            return;
        }
        // The MAX_LEVEL forward's shape: one probe on a recorded non-zero
        // level, containsKey only on a 0 answer, so a recorded 0 still
        // forwards and an absent base level still forwards nothing.
        int baseLevel = rec.intParams.get(GL_TEXTURE_BASE_LEVEL);
        if (baseLevel != 0 || rec.intParams.containsKey(GL_TEXTURE_BASE_LEVEL)) {
            this.shell.sink().textureOps().setTextureBaseLevel(rec.sinkId, baseLevel);
        }
    }

    /**
     * The guest's sampler state for a texture record, read out of its parameter maps
     * with GL's own initial values where the guest never set one (LINEAR magnification,
     * NEAREST_MIPMAP_LINEAR minification, REPEAT wrap). Table textures sample through
     * the registry's own sampler state; this is the sampled images' seat, whose images
     * the sink holds with their sampler beside them.
     */
    static SamplerParams samplerParamsOf(DirectGlRecords.Texture rec) {
        int mag = rec.intParams.getOrDefault(GL_TEXTURE_MAG_FILTER, 0x2601);
        int min = rec.intParams.getOrDefault(GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_LINEAR);
        boolean magLinear = mag != GL_NEAREST;
        boolean minLinear = min == GL_LINEAR || min == 0x2701 || min == 0x2703;
        boolean mipmapEnabled = min >= 0x2700 && min <= 0x2703;
        boolean mipmapLinear = min == 0x2702 || min == 0x2703;
        float[] border = rec.borderColor;
        return new SamplerParams(magLinear, minLinear, mipmapEnabled, mipmapLinear,
                rec.intParams.getOrDefault(GL_TEXTURE_WRAP_S, GL_REPEAT),
                rec.intParams.getOrDefault(GL_TEXTURE_WRAP_T, GL_REPEAT),
                rec.intParams.getOrDefault(GL_TEXTURE_WRAP_R, GL_REPEAT),
                border != null ? border[0] : 0.0f, border != null ? border[1] : 0.0f,
                border != null ? border[2] : 0.0f, border != null ? border[3] : 0.0f,
                floatParamOr(rec, GL_TEXTURE_MIN_LOD, -1000.0f),
                floatParamOr(rec, GL_TEXTURE_MAX_LOD, 1000.0f),
                floatParamOr(rec, GL_TEXTURE_LOD_BIAS, 0.0f),
                floatParamOr(rec, GL_TEXTURE_MAX_ANISOTROPY_EXT, 1.0f));
    }

    /**
     * The exact recorded float for a pname, or GL's initial value when never set.
     * One primitive probe on a recorded value: the texture float ledger's
     * default return value is NaN, so only a NaN answer needs
     * {@code containsKey} to tell a recorded NaN (which answers as recorded,
     * bit-exact, like a recorded 0 or -0) from absent, which answers the
     * fallback. fastutil 7.1 has no primitive {@code getOrDefault} override,
     * so the previous shape was {@code Map}'s boxed default method -
     * containsKey + get, both boxed - and measured slower than the
     * containsKey + get it replaced (all-seats audit, seat 62: 0.846x
     * normal, 0.690x absent-heavy).
     */
    private static float floatParamOr(DirectGlRecords.Texture rec, int pname, float fallback) {
        float recorded = rec.floatParams.get(pname);
        if (recorded == recorded || rec.floatParams.containsKey(pname)) {
            return recorded;
        }
        return fallback;
    }

    /** Pushes a sampled image's sampler parameters to the sink, when they change or land. */
    private void forwardSamplerParams(DirectGlRecords.Texture rec) {
        if (rec == null || !rec.sinkCreated || rec.sinkDim == null || this.shell.sink() == null) {
            return;
        }
        this.shell.sink().textureOps().setTextureSamplerParams(rec.sinkId, samplerParamsOf(rec));
    }

    /** Whether a texture parameter name is one of the sampler-state names. */
    private static boolean isSamplerParam(int pname) {
        return pname == GL_TEXTURE_MAG_FILTER || pname == GL_TEXTURE_MIN_FILTER
                || pname == GL_TEXTURE_WRAP_S || pname == GL_TEXTURE_WRAP_T
                || pname == GL_TEXTURE_WRAP_R || isFloatSamplerParam(pname);
    }

    /** Whether a pname is one of GL's float-valued sampler parameters. */
    private static boolean isFloatSamplerParam(int pname) {
        return pname == GL_TEXTURE_MIN_LOD || pname == GL_TEXTURE_MAX_LOD
                || pname == GL_TEXTURE_LOD_BIAS || pname == GL_TEXTURE_MAX_ANISOTROPY_EXT;
    }

    /**
     * glClearTexImage: fills one whole level with the single texel {@code data}
     * names (all-zero when {@code data} is null, as GL defines). The seat used to
     * be an empty body and its caller dropped {@code data} on the floor, so a
     * guest's clear silently never happened (q-1246). The fill rides the same
     * upload seats every other texel write uses - the 2D table's
     * {@code writeTexture} or a sampled image's {@code uploadTextureRegion} -
     * with the converted RGBA8 texel tiled in bounded bands, so no new sink
     * surface is needed. Shapes those seats cannot carry (depth/stencil, whose
     * table write the sink refuses, and block-compressed, whose bytes are not
     * RGBA8) and textures with no sink image yet refuse counted instead of
     * pretending.
     */
    public void clearTexImage(int texture, int level, int format, int type, ByteBuffer data) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        if (rec == null || rec.width <= 0 || rec.height <= 0 || level < 0) {
            noteUnservedTextureContent("clearTexImage of texture " + texture
                    + " level " + level + " with no recorded level shape is dropped");
            return;
        }
        int width = Math.max(1, rec.width >> level);
        int height = Math.max(1, rec.height >> level);
        int depth = Math.max(1, rec.depth >> level);
        clearTexRegion(rec, texture, level, 0, 0, 0, width, height, depth, format, type, data);
    }

    /** glClearTexSubImage: {@link #clearTexImage} over one sub-region of a level. */
    public void clearTexSubImage(int texture, int level, int xoffset, int yoffset, int zoffset,
                                 int width, int height, int depth, int format, int type,
                                 ByteBuffer data) {
        DirectGlRecords.Texture rec = this.textures.get(texture);
        if (rec == null || level < 0 || width <= 0 || height <= 0 || depth <= 0
                || xoffset < 0 || yoffset < 0 || zoffset < 0) {
            noteUnservedTextureContent("clearTexSubImage of texture " + texture
                    + " level " + level + " with no recorded level shape is dropped");
            return;
        }
        // Clamp to the level's recorded extent: GL errors an out-of-range region,
        // and the upload seats must never be handed one.
        int levelWidth = Math.max(1, rec.width >> level);
        int levelHeight = Math.max(1, rec.height >> level);
        int levelDepth = Math.max(1, rec.depth >> level);
        width = Math.min(width, levelWidth - xoffset);
        height = Math.min(height, levelHeight - yoffset);
        depth = Math.min(depth, levelDepth - zoffset);
        if (width <= 0 || height <= 0 || depth <= 0) {
            noteUnservedTextureContent("clearTexSubImage region of texture " + texture
                    + " level " + level + " lies outside the level and is dropped");
            return;
        }
        clearTexRegion(rec, texture, level, xoffset, yoffset, zoffset,
                width, height, depth, format, type, data);
    }

    /** The shared fill behind both clear seats; see {@link #clearTexImage}. */
    private void clearTexRegion(DirectGlRecords.Texture rec, int texture, int level,
                                int x, int y, int z, int width, int height, int depth,
                                int format, int type, ByteBuffer data) {
        if (this.shell.sink() == null || !rec.sinkCreated) {
            noteUnservedTextureContent("clearTex of texture " + texture
                    + " with no sink image yet is dropped");
            return;
        }
        if (rec.internalFormat == GL_DEPTH_COMPONENT || rec.internalFormat == GL_DEPTH_STENCIL
                || rec.internalFormat == GL_STENCIL_INDEX
                || format == GL_DEPTH_COMPONENT || format == GL_DEPTH_STENCIL
                || format == GL_STENCIL_INDEX) {
            noteUnservedTextureContent("clearTex of depth/stencil texture " + texture
                    + " is not served by the color upload seat");
            return;
        }
        if (DirectGlCompressedFormats.isCompressed(rec.internalFormat)) {
            noteUnservedTextureContent("clearTex of block-compressed texture " + texture
                    + " is not served by the RGBA8 upload seat");
            return;
        }
        if (rec.sinkDim == null && (z != 0 || depth != 1)) {
            noteUnservedTextureContent("clearTex volume region of 2D table texture "
                    + texture + " is dropped");
            return;
        }
        // The fill texel in the sink's RGBA8 shape; a null data is GL's zero fill.
        // An unconverted format/type pair already counted inside toRgba.
        ByteBuffer texel = data == null
                ? ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
                : toRgba(1, 1, format, type, data.duplicate());
        if (texel == null) {
            return;
        }
        int fill = texel.getInt(0);
        // Tile in bands of at most ~4M texels so a huge level never asks for one
        // level-sized direct allocation.
        int bandRows = Math.max(1, (1 << 22) / Math.max(1, width * depth));
        for (int row = 0; row < height; row += bandRows) {
            int rows = Math.min(bandRows, height - row);
            ByteBuffer band = ByteBuffer.allocateDirect(width * rows * depth * 4)
                    .order(ByteOrder.nativeOrder());
            for (int i = 0, n = width * rows * depth; i < n; i++) {
                band.putInt(fill);
            }
            band.flip();
            if (rec.sinkDim != null) {
                this.shell.sink().textureOps().uploadTextureRegion(rec.sinkId,
                        new TextureRegion(level, x, y + row, z, width, rows, depth),
                        MemorySegment.ofBuffer(band));
            } else {
                this.shell.sink().textureOps().writeTexture(rec.sinkId, level,
                        x, y + row, width, rows, MemorySegment.ofBuffer(band));
            }
        }
    }

    public void bindImageTexture(int unit, int texture, int level, boolean layered, int layer,
                                 int access, int format) {
    }

    public void copyImageSubData(int srcName, int srcTarget, int srcLevel, int srcX, int srcY,
                                 int srcZ, int dstName, int dstTarget, int dstLevel, int dstX,
                                 int dstY, int dstZ, int srcWidth, int srcHeight, int srcDepth) {
    }

    // -- samplers ---------------------------------------------------------------------------------

    public int genSamplers() {
        int id = this.nextSampler++;
        this.samplers.put(id, new DirectGlRecords.Sampler());
        return id;
    }

    public void deleteSamplers(int sampler) {
        this.samplers.remove(sampler);
        var samplerIt = this.boundSamplers.values().iterator();
        while (samplerIt.hasNext()) {
            if (samplerIt.nextInt() == sampler) {
                samplerIt.remove();
            }
        }
    }

    public boolean isSampler(int sampler) {
        return this.samplers.containsKey(sampler);
    }

    public void bindSampler(int unit, int sampler) {
        if (sampler == 0) {
            this.boundSamplers.remove(unit);
        } else {
            this.boundSamplers.put(unit, sampler);
        }
    }

    /** {@return the sampler bound to {@code unit}, or 0 when the unit has none}. */
    public int boundSampler(int unit) {
        return this.boundSamplers.get(unit);
    }

    public void samplerParameteri(int sampler, int pname, int param) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        if (rec != null) {
            rec.intParams.put(pname, param);
        }
    }

    public void samplerParameterf(int sampler, int pname, float param) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        if (rec != null) {
            rec.floatParams.put(pname, param);
        }
    }

    private static final int GL_TEXTURE_BORDER_COLOR = 0x1004;

    /** Vector spelling: scalar pnames land in the same ledger as the scalar setter. */
    public void samplerParameteriv(int sampler, int pname, int[] params) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        if (rec == null || params == null || params.length == 0) return;
        if (pname == GL_TEXTURE_BORDER_COLOR) {
            rec.borderColorI = java.util.Arrays.copyOf(params, 4);
        } else {
            rec.intParams.put(pname, params[0]);
        }
    }

    public void samplerParameterfv(int sampler, int pname, float[] params) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        if (rec == null || params == null || params.length == 0) return;
        if (pname == GL_TEXTURE_BORDER_COLOR) {
            rec.borderColor = java.util.Arrays.copyOf(params, 4);
        } else {
            rec.floatParams.put(pname, params[0]);
        }
    }

    public int getSamplerParameteri(int sampler, int pname) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        if (rec == null) return 0;
        // One probe on any non-zero answer: the int ledger's default return is
        // 0, so only a 0 answer needs containsKey to tell a recorded int 0
        // (which shadows the float ledger) from absent, where containsKey +
        // get probed twice on every hit. The float fallback needs no
        // distinction: an absent float reads 0.0f and rounds to the same 0 a
        // recorded 0.0f rounds to.
        int recorded = rec.intParams.get(pname);
        if (recorded != 0 || rec.intParams.containsKey(pname)) {
            return recorded;
        }
        return Math.round(rec.floatParams.get(pname));
    }

    public float getSamplerParameterf(int sampler, int pname) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        if (rec == null) return 0f;
        // The mirror of getSamplerParameteri: one probe on any non-zero float
        // answer (NaN included), containsKey only to tell a recorded 0.0f /
        // -0.0f (which shadows the int ledger) from absent; an absent int
        // reads the same 0 the fallback answers.
        float recorded = rec.floatParams.get(pname);
        if (recorded != 0f || rec.floatParams.containsKey(pname)) {
            return recorded;
        }
        return rec.intParams.get(pname);
    }

    public int[] getSamplerBorderColorI(int sampler) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        return rec == null || rec.borderColorI == null ? new int[4] : rec.borderColorI.clone();
    }

    public float[] getSamplerBorderColor(int sampler) {
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        return rec == null || rec.borderColor == null ? new float[4] : rec.borderColor.clone();
    }

    // The border-color readback scratches (#1822 next95): thread-local because
    // the query surface is not confined to one thread (the GLSMTextures
    // sampler-marshalling precedent, next87). The recorded arrays are copied
    // in, never handed out.
    private final ThreadLocal<int[]> samplerBorderColorIScratch =
            ThreadLocal.withInitial(() -> new int[4]);
    private final ThreadLocal<float[]> samplerBorderColorScratch =
            ThreadLocal.withInitial(() -> new float[4]);

    /**
     * The refill-scratch form of {@link #getSamplerBorderColorI}: the calling
     * thread's one shared {@code int[4]} refilled with the recorded border
     * color, or all zeros when the sampler carries none - exactly the values
     * the copying getter returns. Every slot is rewritten on every call. The
     * production callers (the {@code GLSMTextures} buffer forms, the capture
     * name router and the GL-less hint's sampler query) read the four
     * components synchronously into the guest's output buffer immediately
     * after the call, never retain the array, and cannot re-enter the
     * resolution between the call and the reads, so the per-query clone the
     * copying getter paid is removed; the copying getter keeps its copy
     * semantics for every other caller.
     */
    int[] samplerBorderColorIScratch(int sampler) {
        int[] out = this.samplerBorderColorIScratch.get();
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        int[] recorded = rec == null ? null : rec.borderColorI;
        for (int i = 0; i < 4; i++) {
            out[i] = recorded != null && i < recorded.length ? recorded[i] : 0;
        }
        return out;
    }

    /** The float twin of {@link #samplerBorderColorIScratch(int)}. */
    float[] samplerBorderColorScratch(int sampler) {
        float[] out = this.samplerBorderColorScratch.get();
        DirectGlRecords.Sampler rec = this.samplers.get(sampler);
        float[] recorded = rec == null ? null : rec.borderColor;
        for (int i = 0; i < 4; i++) {
            out[i] = recorded != null && i < recorded.length ? recorded[i] : 0.0f;
        }
        return out;
    }

    // -- buffers ------------------------------------------------------------------------------------

    private static final int GL_PIXEL_UNPACK_BUFFER = 0x88EC;
    private static final int GL_PIXEL_PACK_BUFFER = 0x88EB;

    public int genBuffers() {
        int id = this.nextBuffer++;
        while (this.buffers.containsKey(id) || this.reservedBufferNames.contains(id)) {
            id = this.nextBuffer++;
        }
        this.buffers.put(id, new DirectGlRecords.Buffer());
        return id;
    }

    public int createBuffers() {
        return genBuffers();
    }

    public void deleteBuffers(int buffer) {
        DirectGlRecords.Buffer rec = this.buffers.get(buffer);
        var bufferIt = this.boundBuffers.values().iterator();
        while (bufferIt.hasNext()) {
            if (bufferIt.nextInt() == buffer) {
                bufferIt.remove();
            }
        }
        this.boundIndexedBuffers.long2IntEntrySet().removeIf(entry -> {
            if (entry.getIntValue() == buffer) {
                this.boundIndexedRanges.remove(entry.getLongKey());
                return true;
            }
            return false;
        });
        if (rec == null) {
            return;
        }
        if (this.shell.drawAssembler.anyVertexArrayReferences(buffer)) {
            // GL flags a buffer that a vertex array still references for deletion and
            // keeps it alive until the last array releases it: assembling an array and
            // then deleting its buffers is the standard pattern, and removing the
            // record here made every later draw through the array fail the assembler's
            // readiness gate (BH4-3). The name is dead from here - binding it binds
            // nothing and name-based operations refuse it - and the record retires
            // when the last reference goes.
            rec.deletePending = true;
            return;
        }
        removeBufferRecord(buffer, rec);
    }

    /** The record's actual retirement: map removal, native detachment, sink destruction. */
    private void removeBufferRecord(int buffer, DirectGlRecords.Buffer rec) {
        this.buffers.remove(buffer);
        if (rec.nativeSource != null) {
            rec.nativeSource.detach(this);
            rec.nativeSource = null;
        }
        if (rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().bufferOps().destroyBuffer(rec.sinkId);
        }
    }

    /**
     * Retires a delete-flagged buffer once no vertex array references it any more.
     * Called from the seats that release a reference: vertex array deletion, an
     * attribute or binding overwrite, and an element-buffer rebind (BH4-3).
     */
    void releaseBufferIfDeletePending(int buffer) {
        DirectGlRecords.Buffer rec = this.buffers.get(buffer);
        if (rec != null && rec.deletePending
                && !this.shell.drawAssembler.anyVertexArrayReferences(buffer)) {
            removeBufferRecord(buffer, rec);
        }
    }

    /**
     * Forgets every sink-side identity this store's records hold (BH4-5). The ids
     * were issued by the outgoing sink, whose numbering the incoming sink restarts,
     * so a remembered id would aim writes and destroys at the new sink's own
     * unrelated objects under the same number. Records keep their GL-side state
     * (dimensions, shadows); sink copies are re-made at the point of need - buffers
     * re-sync from their shadow, textures at their next shape ensure, renderbuffers
     * at their next framebuffer realization.
     */
    void forgetSinkIdentities() {
        for (DirectGlRecords.Texture rec : this.textures.values()) {
            rec.sinkCreated = false;
            rec.sinkId = 0L;
            rec.sinkWidth = 0;
            rec.sinkHeight = 0;
            rec.sinkFormat = 0;
        }
        for (DirectGlRecords.Buffer rec : this.buffers.values()) {
            rec.sinkCreated = false;
            rec.sinkId = 0L;
        }
        for (DirectGlRecords.Renderbuffer rec : this.renderbuffers.values()) {
            rec.sinkTextureId = 0L;
        }
    }

    public void deleteBuffers(IntBuffer buffers) {
        IntBuffer view = buffers.duplicate();
        while (view.hasRemaining()) {
            deleteBuffers(view.get());
        }
    }

    public boolean isBuffer(int buffer) {
        // A delete-flagged buffer still exists until its last vertex array
        // releases it, so the query answers for its presence (BH4-3).
        return this.buffers.containsKey(buffer);
    }

    private int effectiveBuffer(int buffer) {
        if (buffer != 0) {
            DirectGlRecords.Buffer rec = this.buffers.get(buffer);
            if (rec != null && rec.deletePending) {
                // A delete-flagged name is dead: binding it binds nothing (BH4-3).
                return 0;
            }
        }
        return buffer;
    }

    boolean isBufferDeletePending(int buffer) {
        DirectGlRecords.Buffer rec = this.buffers.get(buffer);
        return rec != null && rec.deletePending;
    }

    /** Reserves a fresh buffer name from the shared raw-id window and advances the internal allocator past it. */
    int reserveBufferName() {
        for (;;) {
            int name = org.soutalab.facet.vulkan.RenderObjectIds.reserve(1);
            if (!this.buffers.containsKey(name) && this.reservedBufferNames.add(name)) {
                if (name >= this.nextBuffer) {
                    this.nextBuffer = name + 1;
                }
                return name;
            }
        }
    }

    public void bindBuffer(int target, int buffer) {
        buffer = effectiveBuffer(buffer);
        if (buffer == 0) {
            this.boundBuffers.remove(target);
        } else {
            this.boundBuffers.put(target, buffer);
        }
        if (target == GL_ELEMENT_ARRAY_BUFFER) {
            DirectGlRecords.VertexArray vao = this.shell.drawAssembler.currentVertexArray();
            int previous = vao.elementBuffer;
            vao.elementBuffer = buffer;
            if (previous != 0 && previous != buffer) {
                releaseBufferIfDeletePending(previous);
            }
        }
    }

    /** Scalar glBindBuffer also binds indexed point 0 for the uniform/storage targets. */
    void syncIndexedZero(int target, int buffer) {
        if (target != 0x8A11 && target != 0x90D2) {
            return;
        }
        buffer = effectiveBuffer(buffer);
        long indexZero = indexedKey(target, 0);
        if (buffer == 0) {
            this.boundIndexedBuffers.remove(indexZero);
        } else {
            this.boundIndexedBuffers.put(indexZero, buffer);
        }
        this.boundIndexedRanges.remove(indexZero);
    }

    public void bindBufferBase(int target, int index, int buffer) {
        buffer = effectiveBuffer(buffer);
        bindBuffer(target, buffer);
        if (buffer == 0) {
            this.boundIndexedBuffers.remove(indexedKey(target, index));
        } else {
            this.boundIndexedBuffers.put(indexedKey(target, index), buffer);
        }
        // The base form binds the whole buffer: any range a previous range binding
        // recorded for this point stops applying.
        this.boundIndexedRanges.remove(indexedKey(target, index));
    }

    public void bindBufferRange(int target, int index, int buffer, long offset, long size) {
        buffer = effectiveBuffer(buffer);
        bindBufferBase(target, index, buffer);
        if (buffer != 0) {
            this.boundIndexedRanges.put(indexedKey(target, index), new long[] {offset, size});
        }
    }

    public int getIndexedBufferBinding(int target, int index) {
        return this.boundIndexedBuffers.getOrDefault(indexedKey(target, index), 0);
    }

    /**
     * The {offset, size} a glBindBufferRange recorded for this binding point, or null
     * when the point carries the base form (the whole buffer). The draw path reads this
     * to resolve a program block's descriptor range; the GL query surface never sees it.
     */
    public long[] getIndexedBufferRange(int target, int index) {
        long[] range = this.boundIndexedRanges.get(indexedKey(target, index));
        return range == null ? null : range.clone();
    }

    /** The one refill scratch {@link #indexedBufferRangeScratch} hands out; never retained by its caller. */
    private final long[] indexedBufferRangeScratch = new long[2];

    /**
     * The refill-scratch form of {@link #getIndexedBufferRange}: the store's one shared
     * {@code long[2]} refilled with the recorded {offset, size}, or null when the point
     * carries the base form. The sole production caller, {@code DirectGlBlockBuffers.resolve},
     * runs per block per direct-GL draw and reads the two elements synchronously before the
     * next resolution, never retaining the array, so the per-draw clone the copying getter
     * paid is removed; the copying getter keeps its copy semantics for every other caller.
     * The recorded array itself is copied in, never handed out.
     */
    long[] indexedBufferRangeScratch(int target, int index) {
        long[] range = this.boundIndexedRanges.get(indexedKey(target, index));
        if (range == null) {
            return null;
        }
        this.indexedBufferRangeScratch[0] = range[0];
        this.indexedBufferRangeScratch[1] = range[1];
        return this.indexedBufferRangeScratch;
    }

    private static long indexedKey(int target, int index) {
        return ((long) target << 32) | (index & 0xFFFFFFFFL);
    }

    private DirectGlRecords.Buffer boundBuffer(int target) {
        int id = this.boundBuffers.get(target);
        return id == 0 ? null : this.buffers.get(id);
    }

    private void bufferDataImpl(DirectGlRecords.Buffer rec, ByteBuffer data, long size, int usage) {
        if (rec == null) {
            return;
        }
        if (rec.nativeSource != null) {
            // A redefinition through the store takes ownership of the record: the native
            // residence no longer governs the copy, so its invalidation hook lets go.
            rec.nativeSource.detach(this);
            rec.nativeSource = null;
            rec.nativeStale = false;
        }
        rec.usage = usage;
        long capacity = data != null ? data.remaining() : Math.max(0L, size);
        ByteBuffer shadow = ByteBuffer.allocateDirect((int) Math.max(1L, capacity))
                .order(ByteOrder.nativeOrder());
        if (data != null) {
            shadow.put(data.duplicate());
        }
        // The shadow's limit is its capacity, not the written length. A flip() here left a
        // size-form shadow (glBufferData with a size and no data) at limit 0, and every
        // later bufferSubData write into it - the client-array upload does exactly that
        // pair on every draw - overflowed, because the grow check in bufferSubDataImpl
        // measures capacity while put() honours the limit.
        shadow.position(0);
        shadow.limit(shadow.capacity());
        rec.shadow = shadow;
        rec.computeWritten = false;
        // The store owns the bytes from here: a mirror generation must never trigger
        // a re-adoption that would clobber them with the mirror's copy.
        rec.mirrorGeneration = -1;
        if (rec.sinkCreated && this.shell.sink() != null) {
            // A bufferData replaces the buffer's content wholesale (GL orphaning). Draws
            // already recorded against the current sink buffer read it at frame execution
            // time, and the sink's write is an immediate copy into a persistent map, so
            // syncing the new shadow into the same handle would rewrite those draws' data
            // in place (glprobe seat 3: the immediate-mode families sharing one orphan
            // buffer overwrote each other within the frame). Retire the old sink buffer -
            // the sink defers its free past the frame's timeline completion - and let the
            // sync below allocate a fresh one for the new content.
            this.shell.sink().bufferOps().destroyBuffer(rec.sinkId);
            rec.sinkId = 0L;
            rec.sinkCreated = false;
        }
        syncBufferToSink(rec);
    }

    /**
     * {@return whether the buffer is ready to be read by a draw}: it has a shadow and a sink
     * buffer. A record can hold a shadow without a sink buffer when its data arrived while no
     * sink was connected (the creation only happens inside the data path's sync), and until
     * now nothing re-synced it - the grow path of a later sub-data write was the only second
     * chance, so a buffer uploaded in a sink-less window stayed unready for every draw
     * (measured: glprobe (b) seat A, a display-list scene's own VBO). The draw gate calls
     * this so the sync happens at the point of need instead.
     */
    /** Whether a record exists at all for the buffer id (glprobe discriminator readout). */
    public boolean hasBufferRecord(int buffer) {
        return this.buffers.containsKey(buffer);
    }

    /**
     * The buffer shadow's capacity, or -1 when there is no record or the record holds
     * no shadow yet. Read-only: unlike {@link #ensureBufferInSink} this never syncs, so
     * a diagnostic reading it observes the state as the draw gate found it.
     */
    public int bufferShadowCapacity(int buffer) {
        DirectGlRecords.Buffer rec = this.buffers.get(buffer);
        return rec == null || rec.shadow == null ? -1 : rec.shadow.capacity();
    }

    public boolean ensureBufferInSink(int buffer) {
        DirectGlRecords.Buffer rec = recordWithShadow(buffer);
        if (rec == null) {
            return false;
        }
        if (!rec.sinkCreated) {
            syncBufferToSink(rec);
        }
        return rec.sinkCreated;
    }

    /**
     * The buffer's record with a shadow present, materialising one from the capture
     * mirror when the buffer's data never passed this store (see
     * {@link #materializeMirrorShadow}); null when the buffer has no bytes anywhere.
     * Readers that need the bytes ahead of the draw gate - the assembler's index
     * reader, which runs before the gate on every indexed draw - go through here so
     * the point-of-need rule holds for them as well.
     */
    public DirectGlRecords.Buffer recordWithShadow(int buffer) {
        DirectGlRecords.Buffer rec = this.buffers.get(buffer);
        if (rec == null || rec.shadow == null) {
            rec = materializeMirrorShadow(buffer, rec);
        }
        if (rec == null || rec.shadow == null) {
            rec = materializeNativeShadow(buffer, rec);
        } else if (rec.nativeSource != null && rec.nativeStale) {
            rec = materializeNativeShadow(buffer, rec);
        } else if (rec.mirrorGeneration >= 0) {
            rec = refreshMirrorShadow(buffer, rec);
        }
        return rec;
    }

    /**
     * Re-adopts a mirror shadow the mirror has moved past. The adoption in
     * {@link #materializeMirrorShadow} is a point-in-time copy, and the mirror route
     * keeps receiving the buffer's writes afterwards - a streaming buffer that is
     * respec'd larger and rewritten in place (fp2's bake storage is the measured
     * shape: first point of need at its first 16,384-byte allocation, real extent
     * ~808 KB within seconds) left the copy frozen at the adoption moment, so every
     * draw past that extent failed the repack bounds check against a capacity the
     * real buffer no longer had (fp2 rerun #12: 3,496,276 repack_failed drops, all
     * cap=16384 against ranges starting at 44k+). The generation the adoption
     * recorded is the freshness signal, the mirror-side counterpart of the native
     * path's invalidation hook. A mirror that no longer holds the name keeps the
     * adopted shadow: those bytes are the last the mirror had for it. A mirror that
     * now records the buffer as empty drops the shadow instead, so the gate answers
     * unready rather than serving bytes GL no longer holds.
     */
    private DirectGlRecords.Buffer refreshMirrorShadow(int buffer, DirectGlRecords.Buffer rec) {
        org.soutalab.facet.vulkan.GlsmBufferState mirror =
                org.soutalab.facet.vulkan.GlsmBufferState.current();
        ByteBuffer mirrorBytes = mirror.storage(buffer);
        if (mirrorBytes == null || rec.mirrorGeneration == mirror.generation(buffer)) {
            return rec;
        }
        int size = org.soutalab.facet.vulkan.BufferStorageRecord.current()
                .logicalSizeOf(buffer, mirrorBytes.capacity());
        if (size <= 0) {
            retireSinkCopy(rec);
            rec.shadow = null;
            rec.mirrorGeneration = mirror.generation(buffer);
            rec.mirrorRespecGeneration = mirror.respecGeneration(buffer);
            rec.mirrorSize = 0;
            mirror.consumeDirtyRange(buffer);
            return rec;
        }
        if (rec.shadow != null && rec.mirrorSize == size
                && rec.mirrorRespecGeneration == mirror.respecGeneration(buffer)) {
            // Differential repair (shadow-diff-sync ruling, candidate A): the mirror
            // rewrote the buffer in place at the same size - no respec since the
            // adoption - so only the recorded dirty envelope is copied, into the
            // existing shadow and, when a sink copy is live, into the same sink
            // buffer at the same offset. The wholesale form this replaces retired
            // the sink copy and re-created it at the full size for every same-size
            // sub-data write. The in-place sink write follows this store's own
            // partial-update convention (bufferSubDataImpl writes sub-ranges into a
            // live sink buffer the same way): no frame-reference tracking exists on
            // this route - the sink's buffer operations expose no frame query and
            // record no per-buffer draw stamp, and the executor's swap seat is a
            // no-op - so the escape the ruling's WAR valve names is structural
            // rather than per-frame: any redefinition (respec or size change) still
            // takes the retire-and-recreate path below, and only byte ranges the
            // guest actually rewrote are ever written in place.
            long[] dirty = mirror.consumeDirtyRange(buffer);
            long start = 0L;
            long end = size;
            if (dirty != null && dirty[1] >= 0L) {
                start = Math.max(0L, Math.min(dirty[0], size));
                end = Math.max(start, Math.min(dirty[1], size));
            }
            if (end > start) {
                ByteBuffer source = mirrorBytes.duplicate();
                source.position((int) start);
                source.limit((int) end);
                ByteBuffer target = rec.shadow.duplicate();
                target.position((int) start);
                target.put(source.slice());
                if (rec.sinkCreated && this.shell.sink() != null) {
                    if (end <= rec.sinkCapacity) {
                        ByteBuffer slice = rec.shadow.duplicate();
                        slice.position((int) start);
                        slice.limit((int) end);
                        this.shell.sink().bufferOps().writeBuffer(rec.sinkId, start,
                                MemorySegment.ofBuffer(slice.slice()));
                    } else {
                        // The live sink copy is smaller than the adopted size -
                        // a capacity drift the sizing rule never produces; fall
                        // back to the whole-shadow write into the existing buffer
                        // rather than write past it.
                        syncBufferToSink(rec);
                    }
                }
            }
            rec.mirrorGeneration = mirror.generation(buffer);
            return rec;
        }
        DirectGlRecords.Buffer refreshed = materializeMirrorShadow(buffer, rec);
        return refreshed != null ? refreshed : rec;
    }

    /**
     * Point-of-need shadow for a buffer whose data never passed this store. Names minted
     * on the transformer's raw-LWJGL route come from the shared RenderObjectIds window,
     * not from {@link #genBuffers}, so no record exists for them here, and that route's
     * buffer-data handler only mirrors the bytes into the capture layer's byte store
     * ({@link org.soutalab.facet.vulkan.GlsmBufferState}) without forwarding them to
     * this store - the display-list VBOs and EBOs the renderer's own VAO helpers build
     * take exactly that route, so their draws fell at this gate with every byte present
     * in the mirror (glprobe seat A: record absent at compile time and at every playback,
     * unaffected by recording pauses, which govern a different layer). When the mirror
     * holds the buffer's bytes, adopt them as the shadow; a buffer the mirror does not
     * know stays unready, so the gate still creates nothing from nothing.
     */
    private DirectGlRecords.Buffer materializeMirrorShadow(int buffer, DirectGlRecords.Buffer rec) {
        ByteBuffer mirror = org.soutalab.facet.vulkan.GlsmBufferState.current().storage(buffer);
        if (mirror == null) {
            return null;
        }
        int size = org.soutalab.facet.vulkan.BufferStorageRecord.current()
                .logicalSizeOf(buffer, mirror.capacity());
        if (size <= 0) {
            return null;
        }
        ByteBuffer shadow = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
        ByteBuffer view = mirror.duplicate();
        view.position(0);
        view.limit(Math.min(size, view.capacity()));
        shadow.put(view);
        shadow.position(0);
        shadow.limit(shadow.capacity());
        if (rec == null) {
            rec = new DirectGlRecords.Buffer();
            this.buffers.put(buffer, rec);
        }
        if (rec.shadow != null) {
            // A re-adoption replaces the shadow under a live sink copy: retire the
            // copy the way the native re-adoption does, so the next sync re-creates
            // it from the new bytes instead of serving the adoption-moment extent.
            retireSinkCopy(rec);
        }
        rec.shadow = shadow;
        org.soutalab.facet.vulkan.GlsmBufferState mirrorState =
                org.soutalab.facet.vulkan.GlsmBufferState.current();
        rec.mirrorGeneration = mirrorState.generation(buffer);
        rec.mirrorRespecGeneration = mirrorState.respecGeneration(buffer);
        rec.mirrorSize = size;
        // The full copy covers every write up to this generation, so the dirty
        // envelope the differential path would read starts empty from here.
        mirrorState.consumeDirtyRange(buffer);
        return rec;
    }

    /**
     * Point-of-need shadow for a buffer whose bytes live in a {@link NativeGeometryBuffer}:
     * the retained geometry Minecraft's VertexBuffer API owns. Those bytes enter neither
     * this store (the VertexBuffer mixin's upload bypasses the executor entirely) nor the
     * capture mirror (the one buffer-data producer routes native names to the native
     * storage and returns early), so a draw naming the buffer - a mod resolving the
     * VertexBuffer's id through the raw-GL adapter, or the Fix B excursion whose binding
     * mirrors name it - fell at the gate with every byte present in the native residence
     * (Lux Fix B §3-1, reproduced by {@code DirectGlNativeBufferGateTest}). Adopt a copy
     * as the shadow, the same shape as the mirror adoption above. The native buffer's
     * invalidation hook marks the copy stale when the source replaces, writes or maps its
     * bytes, and the next point of need re-adopts, so the copy never outlives the
     * generation it was taken from; a native buffer holding no bytes adopts nothing, so
     * the gate still creates nothing from nothing.
     */
    private DirectGlRecords.Buffer materializeNativeShadow(int buffer, DirectGlRecords.Buffer rec) {
        NativeGeometryBuffer nativeBuffer = NativeGeometryBuffer.find(buffer);
        if (nativeBuffer == null) {
            return null;
        }
        ByteBuffer view = nativeBuffer.compatibilityView();
        int size = nativeBuffer.byteSize();
        if (view == null || size <= 0) {
            return null;
        }
        ByteBuffer shadow = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
        ByteBuffer source = view.duplicate();
        source.position(0);
        source.limit(Math.min(size, source.capacity()));
        shadow.put(source);
        shadow.position(0);
        shadow.limit(shadow.capacity());
        if (rec == null) {
            rec = new DirectGlRecords.Buffer();
            this.buffers.put(buffer, rec);
        }
        if (rec.nativeSource != nativeBuffer) {
            if (rec.nativeSource != null) {
                rec.nativeSource.detach(this);
            }
            rec.nativeSource = nativeBuffer;
        }
        // The native buffer's invalidation registration is one-shot: firing clears it.
        // Register on every adoption, not just the first, so a replacement after a
        // re-adoption still marks the new copy stale instead of leaving it current.
        nativeBuffer.onInvalidate(this, () -> markNativeAdoptionStale(buffer, nativeBuffer));
        rec.shadow = shadow;
        rec.nativeStale = false;
        rec.mirrorGeneration = -1;
        // The sink copy, if one exists, holds the previous generation's bytes; retiring
        // it re-creates it on the next sync, the grow path's idiom.
        retireSinkCopy(rec);
        return rec;
    }

    /** The adopted copy's source replaced its bytes: the copy is stale from here on. */
    private void markNativeAdoptionStale(int buffer, NativeGeometryBuffer source) {
        DirectGlRecords.Buffer rec = this.buffers.get(buffer);
        if (rec != null && rec.nativeSource == source) {
            rec.nativeStale = true;
        }
    }

    /**
     * The size a fresh sink allocation for a mirror-adopted record asks for: the
     * shadow's size, grown geometrically from the record's previous sink
     * capacity - twice the previous capacity when that reaches past the size,
     * never more than twice the size itself (shadow-diff-sync amendment,
     * 2026-12-01). Repeated growth steps then land in doubling capacity classes
     * instead of a fresh exact-size allocation class per step. The growth is
     * scoped to mirror adoptions: a store-owned record's sink buffer is
     * contractually the upload's exact size (the glprobe seat-3 replacement
     * contract reads the whole sink buffer as the upload's bytes), while a
     * mirror adoption's growth sequence is the churn the amendment addresses.
     * The shadow side does not follow the rule either: its capacity IS the
     * buffer's extent for every bounds check that reads it (the repack's range
     * check above all), so spare shadow capacity would read as readable
     * extent - the mirror sink copy's capacity is named by no extent check,
     * which is what makes the growth safe on this side only. Content is always
     * written and read at the logical (shadow) size; the pad is never served.
     */
    private static long sinkAllocationSize(DirectGlRecords.Buffer rec, long size) {
        long grown = Math.min(rec.sinkCapacity * 2L, size * 2L);
        return Math.max(size, grown);
    }

    private void syncBufferToSink(DirectGlRecords.Buffer rec) {
        if (this.shell.sink() == null || rec.shadow == null) {
            return;
        }
        if (!rec.sinkCreated) {
            long allocationSize = rec.mirrorGeneration >= 0
                    ? sinkAllocationSize(rec, rec.shadow.capacity())
                    : rec.shadow.capacity();
            rec.sinkId = this.shell.sink().bufferOps().createBuffer(allocationSize, 0);
            rec.sinkCapacity = allocationSize;
            rec.sinkCreated = true;
        }
        ByteBuffer view = rec.shadow.duplicate();
        view.position(0);
        this.shell.sink().bufferOps().writeBuffer(rec.sinkId, 0L, MemorySegment.ofBuffer(view));
    }

    /**
     * Retires the record's sink copy, destroying the sink buffer it names. The seats
     * that replace the shadow under a live sink copy - native re-adoption and the
     * sub-data grow - must destroy the old sink buffer the way bufferDataImpl's
     * orphaning does: merely dropping the created flag leaves the old
     * VulkanHostBuffer and its entry in the sink's buffer map alive across every
     * replacement, an unbounded leak under a mod that re-uploads native geometry or
     * grows buffers repeatedly (R2-11). The sink defers the destroyed buffer's free
     * past the frame's timeline completion, so draws already recorded against it
     * stay safe.
     */
    private void retireSinkCopy(DirectGlRecords.Buffer rec) {
        if (rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().bufferOps().destroyBuffer(rec.sinkId);
            rec.sinkId = 0L;
        }
        rec.sinkCreated = false;
        rec.computeWritten = false;
    }

    /**
     * Pulls GPU compute writes back into {@code rec.shadow} before a CPU reader
     * (indirect command decode, {@code glGetBufferSubData}, {@code glMapBuffer},
     * {@code glCopyBufferSubData}, or a partial {@code glBufferSubData}) inspects
     * the shadow. Without this readback, compute culling shaders that write
     * {@code DrawElementsIndirectCommand.instanceCount = 0} on the GPU leave the
     * CPU shadow with its initial {@code instanceCount = 1} (R-287).
     */
    void syncComputeShadow(DirectGlRecords.Buffer rec) {
        if (rec == null || !rec.computeWritten || !rec.sinkCreated || rec.shadow == null
                || this.shell.sink() == null) {
            return;
        }
        ByteBuffer view = rec.shadow.duplicate();
        view.position(0);
        view.limit(view.capacity());
        if (this.shell.sink().bufferOps().readBuffer(rec.sinkId, 0L, MemorySegment.ofBuffer(view))) {
            rec.computeWritten = false;
        }
    }

    private void bufferSubDataImpl(DirectGlRecords.Buffer rec, long offset, ByteBuffer data) {
        if (rec == null || data == null) {
            return;
        }
        syncComputeShadow(rec);
        // A store-side write makes the bytes store-owned, as in bufferDataImpl.
        rec.mirrorGeneration = -1;
        if (rec.shadow == null) {
            bufferDataImpl(rec, null, offset + data.remaining(), 0x88E4);
        }
        ByteBuffer view = rec.shadow.duplicate();
        if (offset + data.remaining() > view.capacity()) {
            // Grow: GL would error; the converter grows the shadow and the sink buffer instead,
            // which keeps a sloppy mod rendering rather than corrupting memory.
            ByteBuffer grown = ByteBuffer.allocateDirect((int) (offset + data.remaining()))
                    .order(ByteOrder.nativeOrder());
            ByteBuffer old = rec.shadow.duplicate();
            old.position(0);
            grown.put(old);
            rec.shadow = grown;
            retireSinkCopy(rec);
            view = grown.duplicate();
        }
        view.position((int) offset);
        view.put(data.duplicate());
        if (this.shell.sink() != null) {
            if (!rec.sinkCreated) {
                syncBufferToSink(rec);
            } else {
                ByteBuffer slice = rec.shadow.duplicate();
                slice.position((int) offset);
                slice.limit((int) offset + data.remaining());
                this.shell.sink().bufferOps().writeBuffer(rec.sinkId, offset,
                        MemorySegment.ofBuffer(slice.slice()));
            }
        }
    }

    public void bufferData(int target, long size, int usage) {
        bufferDataImpl(boundBuffer(target), null, size, usage);
    }

    public void bufferData(int target, ByteBuffer data, int usage) {
        bufferDataImpl(boundBuffer(target), data, data == null ? 0 : data.remaining(), usage);
    }

    public void bufferData(int target, FloatBuffer data, int usage) {
        bufferData(target, bufferOf(data), usage);
    }

    public void bufferData(int target, ShortBuffer data, int usage) {
        bufferData(target, bufferOf(data), usage);
    }

    public void bufferData(int target, IntBuffer data, int usage) {
        bufferData(target, bufferOf(data), usage);
    }

    public void bufferData(int target, DoubleBuffer data, int usage) {
        bufferData(target, bufferOf(data), usage);
    }

    public void bufferData(int target, int[] data, int usage) {
        bufferData(target, bufferOf(IntBuffer.wrap(data)), usage);
    }

    public void bufferData(int target, float[] data, int usage) {
        bufferData(target, bufferOf(FloatBuffer.wrap(data)), usage);
    }

    /**
     * The record a name-based operation may act on: a delete-flagged buffer's name is
     * dead, so name-based writes refuse it even though the record still lives for its
     * vertex arrays (BH4-3).
     */
    private DirectGlRecords.Buffer liveBuffer(int buffer) {
        DirectGlRecords.Buffer rec = this.buffers.get(buffer);
        return rec == null || rec.deletePending ? null : rec;
    }

    public void namedBufferData(int buffer, ByteBuffer data, int usage) {
        bufferDataImpl(liveBuffer(buffer), data, data == null ? 0 : data.remaining(), usage);
    }

    public void namedBufferData(int buffer, FloatBuffer data, int usage) {
        namedBufferData(buffer, bufferOf(data), usage);
    }

    public void namedBufferData(int buffer, long size, int usage) {
        bufferDataImpl(liveBuffer(buffer), null, size, usage);
    }

    public void bufferSubData(int target, long offset, ByteBuffer data) {
        bufferSubDataImpl(boundBuffer(target), offset, data);
    }

    public void bufferSubData(int target, long offset, ShortBuffer data) {
        bufferSubDataImpl(boundBuffer(target), offset, bufferOf(data));
    }

    public void bufferSubData(int target, long offset, IntBuffer data) {
        bufferSubDataImpl(boundBuffer(target), offset, bufferOf(data));
    }

    public void bufferSubData(int target, long offset, FloatBuffer data) {
        bufferSubDataImpl(boundBuffer(target), offset, bufferOf(data));
    }

    public void bufferSubData(int target, long offset, DoubleBuffer data) {
        bufferSubDataImpl(boundBuffer(target), offset, bufferOf(data));
    }

    public void namedBufferSubData(int buffer, long offset, ByteBuffer data) {
        bufferSubDataImpl(liveBuffer(buffer), offset, data);
    }

    public void bufferStorage(int target, ByteBuffer data, int flags) {
        DirectGlRecords.Buffer rec = boundBuffer(target);
        bufferDataImpl(rec, data, data == null ? 0 : data.remaining(), 0x88E4);
        if (rec != null) {
            rec.immutable = true;
        }
    }

    public void bufferStorage(int target, long size, int flags) {
        DirectGlRecords.Buffer rec = boundBuffer(target);
        bufferDataImpl(rec, null, size, 0x88E4);
        if (rec != null) {
            rec.immutable = true;
        }
    }

    /**
     * The bound buffer's record resolved through the point-of-need shadow, for the
     * readers that hand the shadow itself (or a view of it) to a caller: a buffer
     * whose bytes live only in the capture mirror or a native residence has no
     * shadow until it is adopted, and resolving it unadopted silently failed the
     * caller (R-346).
     */
    private DirectGlRecords.Buffer boundRecordWithShadow(int target) {
        int id = this.boundBuffers.get(target);
        return id == 0 ? null : recordWithShadow(id);
    }

    public ByteBuffer mapBuffer(int target, int access) {
        DirectGlRecords.Buffer rec = boundRecordWithShadow(target);
        if (rec == null || rec.shadow == null) {
            return null;
        }
        rec.mapped = true;
        rec.mapAccess = access;
        rec.mapAccessFlags = 0;
        rec.mapOffset = 0L;
        rec.mapLength = rec.shadow.capacity();
        syncComputeShadow(rec);
        ByteBuffer view = rec.shadow.duplicate();
        view.position(0);
        // duplicate() resets the byte order to BIG_ENDIAN on current JDKs; a mapped view must
        // hand the caller the shadow's (native) order or typed writes land byte-swapped.
        view.order(rec.shadow.order());
        return view;
    }

    public ByteBuffer mapBuffer(int target, int access, long length, ByteBuffer old_buffer) {
        return mapBuffer(target, access);
    }

    public ByteBuffer mapBufferRange(int target, long offset, long length, int access) {
        DirectGlRecords.Buffer rec = boundRecordWithShadow(target);
        if (rec == null || rec.shadow == null) {
            return null;
        }
        syncComputeShadow(rec);
        ByteBuffer view = rec.shadow.duplicate();
        if (offset + length > view.capacity()) {
            return null;
        }
        rec.mapped = true;
        rec.mapAccessFlags = access;
        rec.mapOffset = offset;
        rec.mapLength = length;
        view.position((int) offset);
        view.limit((int) (offset + length));
        ByteBuffer slice = view.slice();
        slice.order(rec.shadow.order());
        return slice;
    }

    public long mapBufferRangeAddress(int target, long offset, long length, int access) {
        ByteBuffer mapped = mapBufferRange(target, offset, length, access);
        if (mapped == null) {
            return 0L;
        }
        return MemorySegment.ofBuffer(mapped).address();
    }

    public boolean unmapBuffer(int target) {
        DirectGlRecords.Buffer rec = boundBuffer(target);
        if (rec == null) {
            return false;
        }
        rec.mapped = false;
        rec.mapAccessFlags = 0;
        rec.mapOffset = 0L;
        rec.mapLength = 0L;
        // The shadow is the mapped memory itself, so unmapping is the flush to the sink.
        if (rec.sinkCreated && this.shell.sink() != null && rec.shadow != null) {
            ByteBuffer view = rec.shadow.duplicate();
            view.position(0);
            this.shell.sink().bufferOps().writeBuffer(rec.sinkId, 0L, MemorySegment.ofBuffer(view));
        } else {
            syncBufferToSink(rec);
        }
        return true;
    }

    public void flushMappedBufferRange(int target, long offset, long length) {
        flushMappedRange(boundBuffer(target), offset, length);
    }

    /**
     * The DSA spelling of {@link #flushMappedBufferRange}: the buffer is named
     * directly instead of resolved through a binding point. A delete-flagged
     * name refuses, as every other name-based write does ({@link #liveBuffer}).
     */
    public void flushMappedNamedBufferRange(int buffer, long offset, long length) {
        flushMappedRange(liveBuffer(buffer), offset, length);
    }

    private void flushMappedRange(DirectGlRecords.Buffer rec, long offset, long length) {
        if (rec == null || this.shell.sink() == null || !rec.sinkCreated || rec.shadow == null
                || offset < 0 || length <= 0 || offset >= rec.shadow.capacity()) {
            return;
        }
        ByteBuffer view = rec.shadow.duplicate();
        view.position((int) offset);
        view.limit((int) Math.min(view.capacity(), offset + length));
        this.shell.sink().bufferOps().writeBuffer(rec.sinkId, offset, MemorySegment.ofBuffer(view.slice()));
    }

    /**
     * Reads the bound buffer's bytes into {@code data} starting at its position,
     * without moving that position.
     *
     * @return the number of bytes actually written, clamped to what the buffer
     *         holds past {@code offset}; 0 when nothing was readable
     */
    public int getBufferSubData(int target, long offset, ByteBuffer data) {
        if (data == null) {
            return 0;
        }
        int id = this.boundBuffers.get(target);
        if (id == 0) {
            return 0;
        }
        // The read goes through the point-of-need shadow like every other reader: a
        // buffer whose bytes live only in the capture mirror or a native residence
        // has no shadow until it is adopted, and reading it unadopted silently left
        // the caller's bytes untouched (R1-2, third layer).
        DirectGlRecords.Buffer rec = recordWithShadow(id);
        if (rec == null || rec.shadow == null) {
            return 0;
        }
        syncComputeShadow(rec);
        // GL answers a negative offset, or one at or past the buffer's end, with an
        // error and no bytes written; the converter keeps that shape. The previous
        // form clamped the negative value into position() and threw.
        if (offset < 0 || offset >= rec.shadow.capacity()) {
            return 0;
        }
        ByteBuffer view = rec.shadow.duplicate();
        view.position((int) offset);
        view.limit((int) Math.min(view.capacity(), offset + data.remaining()));
        int written = view.remaining();
        // The bytes land through a duplicate: glGetBufferSubData fills the caller's
        // buffer starting at its position without moving it, and internal readers
        // (the feedback and quad-conversion readbacks) consume the buffer relatively
        // right after this call. The previous form's put() left the caller's
        // position at the end of the written range (R1-2, second layer).
        ByteBuffer out = data.duplicate();
        out.put(view);
        return written;
    }

    public void getBufferSubData(int target, long offset, ShortBuffer data) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(data.remaining() * 2).order(ByteOrder.nativeOrder());
        int written = getBufferSubData(target, offset, bytes);
        bytes.limit(written);
        data.put(bytes.asShortBuffer());
    }

    public void getBufferSubData(int target, long offset, IntBuffer data) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(data.remaining() * 4).order(ByteOrder.nativeOrder());
        int written = getBufferSubData(target, offset, bytes);
        bytes.limit(written);
        data.put(bytes.asIntBuffer());
    }

    public void getBufferSubData(int target, long offset, FloatBuffer data) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(data.remaining() * 4).order(ByteOrder.nativeOrder());
        int written = getBufferSubData(target, offset, bytes);
        bytes.limit(written);
        data.put(bytes.asFloatBuffer());
    }

    public void getBufferSubData(int target, long offset, DoubleBuffer data) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(data.remaining() * 8).order(ByteOrder.nativeOrder());
        int written = getBufferSubData(target, offset, bytes);
        bytes.limit(written);
        data.put(bytes.asDoubleBuffer());
    }

    public int getBufferParameteri(int target, int pname) {
        DirectGlRecords.Buffer rec;
        if (pname == GL_BUFFER_SIZE) {
            // The size of a buffer whose bytes live only in the capture mirror or a
            // native residence is the adopted shadow's capacity; unadopted it read
            // as 0, a size no caller can tell apart from an empty buffer (R-349).
            // The adoption resolves from the bound id directly, not through
            // boundBuffer: a mirror-only or native-only buffer may have no record
            // yet, and the materialisations inside recordWithShadow create it.
            int id = this.boundBuffers.get(target);
            rec = id == 0 ? null : recordWithShadow(id);
        } else {
            rec = boundBuffer(target);
        }
        if (rec == null) {
            return 0;
        }
        return switch (pname) {
            case GL_BUFFER_SIZE -> rec.shadow == null ? 0 : rec.shadow.capacity();
            case GL_BUFFER_USAGE -> rec.usage;
            case 0x88BB -> rec.mapAccess; // GL_BUFFER_ACCESS
            case 0x88BC -> rec.mapped ? 1 : 0; // GL_BUFFER_MAPPED
            case 0x88FD -> rec.mapAccessFlags; // GL_BUFFER_ACCESS_FLAGS
            case 0x88BD -> (int) rec.mapOffset; // GL_BUFFER_MAP_OFFSET (the 64-bit form has no entrance yet)
            case 0x88BE -> (int) rec.mapLength; // GL_BUFFER_MAP_LENGTH
            default -> 0;
        };
    }

    public void copyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset,
                                  long size) {
        DirectGlRecords.Buffer dst = boundBuffer(writeTarget);
        int srcId = this.boundBuffers.get(readTarget);
        if (dst == null || srcId == 0) {
            return;
        }
        // The source reads through the point-of-need shadow like every other reader:
        // a buffer whose bytes live only in the capture mirror or a native residence
        // has no shadow until it is adopted, and copying it unadopted silently copied
        // nothing (R-347). The destination needs no adoption of its own -
        // bufferSubDataImpl materialises and grows the destination shadow itself.
        DirectGlRecords.Buffer src = recordWithShadow(srcId);
        if (src == null || src.shadow == null) {
            return;
        }
        syncComputeShadow(src);
        // GL answers a negative or out-of-range read with an error and no copy; the
        // converter keeps that shape, as in getBufferSubData. The previous form fed
        // the offset into position() unchecked, which throws once the source holds
        // bytes at all.
        if (readOffset < 0 || size < 0 || readOffset >= src.shadow.capacity()) {
            return;
        }
        long copySize = Math.min(size, src.shadow.capacity() - readOffset);
        if (src == dst && copySize > 0
                && readOffset < writeOffset + copySize && writeOffset < readOffset + copySize) {
            // Same buffer, overlapping ranges: the write below lands in the very
            // shadow the read view aliases, so a front-to-back copy overwrites
            // source bytes before they are read whenever the write head leads.
            // The copy goes through a temporary first, which is the result GL
            // defines for this shape (BH11 candidate C3).
            byte[] temp = new byte[(int) copySize];
            ByteBuffer read = src.shadow.duplicate();
            read.position((int) readOffset);
            read.limit((int) (readOffset + copySize));
            read.get(temp);
            bufferSubDataImpl(dst, writeOffset,
                    ByteBuffer.wrap(temp).order(ByteOrder.nativeOrder()));
            return;
        }
        ByteBuffer view = src.shadow.duplicate();
        view.position((int) readOffset);
        view.limit((int) Math.min(view.capacity(), readOffset + size));
        bufferSubDataImpl(dst, writeOffset, view.slice());
    }

    /**
     * The fill pattern glClearBufferData / glClearBufferSubData repeat over the cleared
     * range: the single (format, type) value {@code data} points at, in client memory
     * order. A null data pointer is the spec's zero fill, and a shape this store cannot
     * size also falls back to zeros rather than guessing a stride.
     */
    private static byte[] clearPattern(int format, int type, ByteBuffer data) {
        int size = pixelGroupSize(format, type);
        if (size <= 0 || data == null) {
            return new byte[] {0};
        }
        ByteBuffer view = data.duplicate();
        byte[] pattern = new byte[size];
        for (int i = 0; i < size && view.hasRemaining(); i++) {
            pattern[i] = view.get();
        }
        return pattern;
    }

    private static void fillPattern(ByteBuffer view, byte[] pattern) {
        int i = 0;
        while (view.hasRemaining()) {
            view.put(pattern[i % pattern.length]);
            i++;
        }
    }

    public void clearBufferData(int target, int internalformat, int format, int type, ByteBuffer data) {
        DirectGlRecords.Buffer rec = boundBuffer(target);
        if (rec != null && rec.shadow != null) {
            rec.mirrorGeneration = -1;
            ByteBuffer view = rec.shadow.duplicate();
            fillPattern(view, clearPattern(format, type, data));
            syncBufferToSink(rec);
        }
    }

    public void clearBufferSubData(int target, int internalFormat, long offset, long size, int format,
                                   int type, ByteBuffer data) {
        DirectGlRecords.Buffer rec = boundBuffer(target);
        if (rec != null && rec.shadow != null) {
            rec.mirrorGeneration = -1;
            ByteBuffer view = rec.shadow.duplicate();
            view.position((int) Math.min(offset, view.capacity()));
            view.limit((int) Math.min(view.capacity(), offset + size));
            fillPattern(view, clearPattern(format, type, data));
            if (rec.sinkCreated && this.shell.sink() != null) {
                ByteBuffer slice = rec.shadow.duplicate();
                slice.position((int) offset);
                slice.limit((int) Math.min(slice.capacity(), offset + size));
                this.shell.sink().bufferOps().writeBuffer(rec.sinkId, offset,
                        MemorySegment.ofBuffer(slice.slice()));
            }
        }
    }

    // -- client texture staging (from DirectGlExecutor) --------------------------------

    public void abandonTextureStaging(TextureStaging staging) {
            recycleClientStaging(claimStaging(staging).buffer);
        }

    public TextureStaging beginTextureStaging(int level, int x, int y, int width, int height) {
            final int size = Math.multiplyExact(Math.multiplyExact(width, height), 4);
            ByteBuffer buffer = null;
            for (int i = 0; i < clientStagingCache.length; i++) {
                final ByteBuffer cached = clientStagingCache[i];
                if (cached != null && cached.capacity() == size) {
                    clientStagingCache[i] = null;
                    buffer = cached;
                    break;
                }
            }
            if (buffer == null) buffer = MemoryUtilities.memAlloc(size);
            buffer.clear();
            return new ClientTextureStaging(this, buffer, level, x, y, width, height);
        }

    public boolean commitTextureStaging(TextureStaging staging) {
            final ClientTextureStaging client = claimStaging(staging);
            final ByteBuffer upload = client.buffer;
            try {
                upload.clear();
                texSubImage2D(GL11.GL_TEXTURE_2D, client.level, client.x, client.y, client.width, client.height, GL12.GL_BGRA, stagingBgraPixelType(), upload);
            } finally {
                recycleClientStaging(upload);
            }
            return true;
        }

    public void trimTextureStaging() {
            for (int i = 0; i < clientStagingCache.length; i++) {
                MemoryUtilities.memFree(clientStagingCache[i]);
                clientStagingCache[i] = null;
            }
        }

        private static final class ClientTextureStaging implements TextureStaging {
            private final DirectGlResourceStore owner;
            private final ByteBuffer buffer;
            private final int level;
            private final int x;
            private final int y;
            private final int width;
            private final int height;
            private boolean released;
    
            ClientTextureStaging(DirectGlResourceStore owner, ByteBuffer buffer, int level, int x, int y, int width, int height) {
                this.owner = owner;
                this.buffer = buffer;
                this.level = level;
                this.x = x;
                this.y = y;
                this.width = width;
                this.height = height;
            }
    
            @Override
            public ByteBuffer buffer() {
                return buffer;
            }
    
            @Override
            public boolean bgra() {
                return true;
            }
    
            @Override
            public int level() {
                return level;
            }
    
            @Override
            public String toString() {
                return "client staging block level " + level + " at (" + x + ", " + y + ") " + width + "x" + height;
            }
        }

       private ClientTextureStaging claimStaging(TextureStaging staging) {
            if (!(staging instanceof ClientTextureStaging client)) {
                throw new IllegalArgumentException("Texture staging block is not backed by client memory: " + staging);
            }
            if (client.owner != this) {
                throw new IllegalArgumentException("Texture staging block belongs to another render backend: " + staging);
            }
            if (client.released) {
                throw new IllegalStateException("Texture staging block was already released: " + staging);
            }
            client.released = true;
            return client;
        }

       private void recycleClientStaging(ByteBuffer buffer) {
            int victim = -1;
            for (int i = 0; i < clientStagingCache.length; i++) {
                final ByteBuffer cached = clientStagingCache[i];
                if (cached == null) {
                    clientStagingCache[i] = buffer;
                    return;
                }
                if (cached.capacity() < buffer.capacity() && (victim < 0 || cached.capacity() < clientStagingCache[victim].capacity())) {
                    victim = i;
                }
            }
            if (victim < 0) {
                MemoryUtilities.memFree(buffer);
                return;
            }
            MemoryUtilities.memFree(clientStagingCache[victim]);
            clientStagingCache[victim] = buffer;
        }

    protected int stagingBgraPixelType() {
        return GL12.GL_UNSIGNED_INT_8_8_8_8_REV;
    }
}
