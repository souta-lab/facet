package org.soutalab.facet.core.geometry;

import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;

/**
 * One general (non-axis-aligned) terrain quad in its 84-byte form (design V040-FINAL-PLAN
 * section 2.1, extended by the Neon UV ruling NEON-UV-RULING-2026-11-28 and the baked-shade
 * word of the grass-shade fix, GRASS-SHADE-ORIGIN-CHECK-2026-11-29 section 6): the fallback
 * element for geometry the packed axis form cannot express. Four corner positions as raw
 * floats (section-local space), then the texture index, the packed light word, the packed
 * normal, a flags word, - offsets 64..79 - one packed UV word per corner, and - offset 80 -
 * the shade word.
 * <p>
 * The normal is packed 10/10/10 signed (two's complement per component, range -511..511 representing
 * -1..1) with the top 2 bits spare. Light is the same sky/block 4+4 packing the packed form uses,
 * widened: sky at bits 0..7 and block at bits 8..15 are the 0..15 levels scaled by 17, so a reader
 * that only knows the packed form's levels divides by 17.
 * <p>
 * Each corner's UV is sprite-local (normalised against the rectangle of the sprite
 * {@code textureIndex} names, so the contract stays independent of the physical atlas layout):
 * {@code u} in the low 16 bits and {@code v} in the high 16 bits, each a Q1.15 fixed-point value
 * ({@code round(local * 32768)}, clamped to {@code 0..32768}). Q1.15 represents 0.0, 1.0 and every
 * {@code k / 2^n} boundary bit-exactly, so 16x16 texel edges and CTM submap edges never drift.
 * <p>
 * The shade word's low byte is the directional shade FaceBakery baked into the quad's vertex
 * colour (0..255; 255 = no shade), captured from the baked quad at table build. It replaces
 * the shader-side derivation from the geometric normal, which could not express
 * {@code shade: false} model elements (vanilla cross plants: factor 1.0, where the derived
 * form applied the west/east 0.6 to their 45-degree normals).
 * <p>
 * The shade word's second byte (bits 8..15) is the baked vertex-colour alpha byte of the same
 * quad, captured alongside the shade: FaceBakery writes 255, Forge's BakedFluid writes the
 * fluid colour's alpha, and a mod baker may write any value. It is the alpha a shaderpack
 * sees as the terrain vertex colour's alpha (WATER-02: the pre-fix fetch hardcoded 1.0 and
 * crushed the translucency of quads whose baker wrote a real alpha). Bits 16..31 stay zero.
 */
public final class GeneralQuad {

    public static final long BYTE_SIZE = 84L;
    public static final int WORD_COUNT = (int) (BYTE_SIZE / Integer.BYTES);

    /** Byte offset of the first per-corner packed UV word. */
    public static final long UV_PACKED_OFFSET = 64L;

    /** Byte offset of the shade word (shade byte at bits 0..7, baked alpha byte at bits 8..15). */
    public static final long SHADE_OFFSET = 80L;

    /** The shade byte of a quad that carries no baked shade: no darkening (255 / 255). */
    public static final int NO_SHADE = 255;

    /** The alpha byte of a quad that carries no baked alpha: fully opaque (255 / 255). */
    public static final int NO_ALPHA = 255;

    /**
     * Bit 24 of the shade meta word (word 20): when set, the general vertex/fragment shaders
     * tile the sprite across {@code tileU x tileV} cells (packed as {@code (tileU - 1)} in
     * bits 16..19 and {@code (tileV - 1)} in bits 20..23) using {@code fract()} + {@code textureGrad}.
     * Used exclusively for plane-pure flat-water greedy merges on the built-in (pack-OFF) path.
     */
    public static final int SHADE_FLAG_TILED = 1 << 24;

    /** Packs shade, alpha, and tiled repeat extents {@code 1..16} into word 20. */
    public static int packTiledShadeWord(int shade, int alpha, int tileU, int tileV) {
        if (shade < 0 || shade > 255 || alpha < 0 || alpha > 255) {
            throw new IllegalArgumentException("shade/alpha must be 0..255: " + shade + ", " + alpha);
        }
        if (tileU < 1 || tileU > 16 || tileV < 1 || tileV > 16) {
            throw new IllegalArgumentException("tile extents must be 1..16: " + tileU + "x" + tileV);
        }
        return (shade & 0xFF)
                | ((alpha & 0xFF) << 8)
                | (((tileU - 1) & 0xF) << 16)
                | (((tileV - 1) & 0xF) << 20)
                | SHADE_FLAG_TILED;
    }

    /**
     * The canonical full-sprite UV assignment in corner order - corner 0..3 map to
     * {@code (0,0), (0,1), (1,1), (1,0)} - used when a quad carries no UV of its own.
     */
    public static final int[] FULL_SPRITE_UV_PACKED = {
            packUv(0.0f, 0.0f), packUv(0.0f, 1.0f), packUv(1.0f, 1.0f), packUv(1.0f, 0.0f)};

    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
            MemoryLayout.sequenceLayout(12L, ValueLayout.JAVA_FLOAT).withName("positions"),
            ValueLayout.JAVA_INT.withName("textureIndex"),
            ValueLayout.JAVA_INT.withName("lightWord"),
            ValueLayout.JAVA_INT.withName("normalPacked"),
            ValueLayout.JAVA_INT.withName("flags"),
            MemoryLayout.sequenceLayout(4L, ValueLayout.JAVA_INT).withName("uvPacked"),
            ValueLayout.JAVA_INT.withName("shade"));

    static {
        if (LAYOUT.byteSize() != BYTE_SIZE) {
            throw new ExceptionInInitializerError("GeneralQuad layout is " + LAYOUT.byteSize()
                    + " bytes, the contract says " + BYTE_SIZE);
        }
    }

    private final float[] positions;
    private final int textureIndex;
    private final int lightWord;
    private final int normalPacked;
    private final int flags;
    private final int[] uvPacked;
    private final int shade;
    private final int alpha;

    /**
     * @param positions 12 floats: corner 0..3, each (x, y, z) in section-local space. Copied.
     *                  The quad's UVs default to {@link #FULL_SPRITE_UV_PACKED} and its shade
     *                  to {@link #NO_SHADE}.
     */
    public GeneralQuad(float[] positions, int textureIndex, int lightWord, int normalPacked, int flags) {
        this(positions, textureIndex, lightWord, normalPacked, flags, FULL_SPRITE_UV_PACKED, NO_SHADE);
    }

    /**
     * @param positions 12 floats: corner 0..3, each (x, y, z) in section-local space. Copied.
     * @param uvPacked  4 packed UV words, one per corner (see {@link #packUv}). Copied.
     *                  The quad's shade defaults to {@link #NO_SHADE}.
     */
    public GeneralQuad(float[] positions, int textureIndex, int lightWord, int normalPacked, int flags,
                       int[] uvPacked) {
        this(positions, textureIndex, lightWord, normalPacked, flags, uvPacked, NO_SHADE);
    }

    /**
     * @param positions 12 floats: corner 0..3, each (x, y, z) in section-local space. Copied.
     * @param uvPacked  4 packed UV words, one per corner (see {@link #packUv}). Copied.
     * @param shade     the baked directional shade byte (0..255, {@link #NO_SHADE} = none):
     *                  the value FaceBakery wrote into the quad's vertex colour, or the
     *                  per-facing table value for geometry built without a baked quad.
     *                  The baked alpha defaults to {@link #NO_ALPHA} (opaque).
     */
    public GeneralQuad(float[] positions, int textureIndex, int lightWord, int normalPacked, int flags,
                       int[] uvPacked, int shade) {
        this(positions, textureIndex, lightWord, normalPacked, flags, uvPacked, shade, NO_ALPHA);
    }

    /**
     * @param positions 12 floats: corner 0..3, each (x, y, z) in section-local space. Copied.
     * @param uvPacked  4 packed UV words, one per corner (see {@link #packUv}). Copied.
     * @param shade     the baked directional shade byte (0..255, {@link #NO_SHADE} = none).
     * @param alpha     the baked vertex-colour alpha byte (0..255, {@link #NO_ALPHA} =
     *                  opaque): the alpha byte of the same baked vertex colour the shade came
     *                  from, or 255 for geometry built without a baked quad.
     */
    public GeneralQuad(float[] positions, int textureIndex, int lightWord, int normalPacked, int flags,
                       int[] uvPacked, int shade, int alpha) {
        if (positions == null || positions.length != 12) {
            throw new IllegalArgumentException("positions must be exactly 12 floats (4 corners x xyz)");
        }
        if (uvPacked == null || uvPacked.length != 4) {
            throw new IllegalArgumentException("uvPacked must be exactly 4 words (one per corner)");
        }
        if (shade < 0 || shade > 255) {
            throw new IllegalArgumentException("shade must be a byte value 0..255: " + shade);
        }
        if (alpha < 0 || alpha > 255) {
            throw new IllegalArgumentException("alpha must be a byte value 0..255: " + alpha);
        }
        this.positions = positions.clone();
        this.textureIndex = textureIndex;
        this.lightWord = lightWord;
        this.normalPacked = normalPacked;
        this.flags = flags;
        this.uvPacked = uvPacked.clone();
        this.shade = shade;
        this.alpha = alpha;
    }

    /**
     * Packs one corner's sprite-local UV into a Q1.15 word: {@code u} in bits 0..15, {@code v} in
     * bits 16..31, each {@code clamp(round(local * 32768), 0, 32768)}. Non-finite inputs fall back
     * to 0 so a broken model can never poison the word's other half.
     */
    public static int packUv(float localU, float localV) {
        return (quantizeUv(localU) & 0xFFFF) | ((quantizeUv(localV) & 0xFFFF) << 16);
    }

    private static int quantizeUv(float local) {
        if (!Float.isFinite(local)) {
            return 0;
        }
        int q = Math.round(local * 32768.0f);
        if (q < 0) {
            return 0;
        }
        return Math.min(q, 32768);
    }

    /** The {@code u} of a packed UV word, back in 0..1 sprite-local space. */
    public static float unpackUvU(int packed) {
        return (packed & 0xFFFF) / 32768.0f;
    }

    /** The {@code v} of a packed UV word, back in 0..1 sprite-local space. */
    public static float unpackUvV(int packed) {
        return ((packed >>> 16) & 0xFFFF) / 32768.0f;
    }

    /**
     * Packs a normal into the 10/10/10 signed form {@link #normalPacked()} carries. The packed
     * form is a direction, so the input is normalised first: a normal's meaning is its direction
     * alone, and suppliers do not guarantee unit length. Baked model quads carry byte normals
     * whose {@code -128} code decodes to {@code -128/127 = -1.007874} - a legitimate "fully
     * negative" component in the byte encoding (GL tolerates it; the byte range is asymmetric) -
     * and baker output in general may be unnormalised or slightly over length. Rejecting such
     * input would crash the whole terrain build over one quad, so this method never throws: a
     * zero-length or non-finite input has no direction at all and falls back to the canonical
     * up normal {@code (0, 1, 0)} (the same never-poison-the-word philosophy as {@link #packUv}).
     */
    public static int packNormal(float x, float y, float z) {
        double lengthSq = (double) x * x + (double) y * y + (double) z * z;
        if (!(lengthSq > 0.0) || !Double.isFinite(lengthSq)) {
            x = 0.0f;
            y = 1.0f;
            z = 0.0f;
        } else if (lengthSq != 1.0) {
            double invLength = 1.0 / Math.sqrt(lengthSq);
            x = (float) (x * invLength);
            y = (float) (y * invLength);
            z = (float) (z * invLength);
        }
        return packNormalComponent(x) | (packNormalComponent(y) << 10) | (packNormalComponent(z) << 20);
    }

    private static int packNormalComponent(float value) {
        // Callers arrive via packNormal already normalised, so this clamp only absorbs
        // float rounding at the quantisation boundary; it must never throw on data.
        int scaled = Math.round(value * 511.0f);
        if (scaled < -511) {
            scaled = -511;
        } else if (scaled > 511) {
            scaled = 511;
        }
        return scaled & 0x3FF;
    }

    public static float unpackNormalComponent(int packed, int shift) {
        int raw = (packed >>> shift) & 0x3FF;
        int signed = raw >= 512 ? raw - 1024 : raw;
        return signed / 511.0f;
    }

    /** The 12 corner floats (a copy; the quad stays immutable). */
    public float[] positions() {
        return positions.clone();
    }

    public float cornerX(int corner) {
        return positions[corner * 3];
    }

    public float cornerY(int corner) {
        return positions[corner * 3 + 1];
    }

    public float cornerZ(int corner) {
        return positions[corner * 3 + 2];
    }

    public int textureIndex() {
        return textureIndex;
    }

    public int lightWord() {
        return lightWord;
    }

    public int normalPacked() {
        return normalPacked;
    }

    public int flags() {
        return flags;
    }

    /** The baked directional shade byte (0..255; {@link #NO_SHADE} = no darkening). */
    public int shade() {
        return shade;
    }

    /** The baked vertex-colour alpha byte (0..255; {@link #NO_ALPHA} = opaque). */
    public int alpha() {
        return alpha;
    }

    /** The 4 packed UV words, one per corner (a copy; the quad stays immutable). */
    public int[] uvPacked() {
        return uvPacked.clone();
    }

    /** The packed UV word of one corner. */
    public int uvPacked(int corner) {
        return uvPacked[corner];
    }

    public void writeTo(MemorySegment segment, long offset) {
        MemorySegment.copy(positions, 0, segment, ValueLayout.JAVA_FLOAT, offset, 12);
        segment.set(ValueLayout.JAVA_INT, offset + 48L, textureIndex);
        segment.set(ValueLayout.JAVA_INT, offset + 52L, lightWord);
        segment.set(ValueLayout.JAVA_INT, offset + 56L, normalPacked);
        segment.set(ValueLayout.JAVA_INT, offset + 60L, flags);
        MemorySegment.copy(uvPacked, 0, segment, ValueLayout.JAVA_INT, offset + UV_PACKED_OFFSET, 4);
        segment.set(ValueLayout.JAVA_INT, offset + SHADE_OFFSET, shade | (alpha << 8));
    }

    public static GeneralQuad readFrom(MemorySegment segment, long offset) {
        float[] positions = new float[12];
        MemorySegment.copy(segment, ValueLayout.JAVA_FLOAT, offset, positions, 0, 12);
        int[] uvPacked = new int[4];
        MemorySegment.copy(segment, ValueLayout.JAVA_INT, offset + UV_PACKED_OFFSET, uvPacked, 0, 4);
        int shadeWord = segment.get(ValueLayout.JAVA_INT, offset + SHADE_OFFSET);
        return new GeneralQuad(positions,
                segment.get(ValueLayout.JAVA_INT, offset + 48L),
                segment.get(ValueLayout.JAVA_INT, offset + 52L),
                segment.get(ValueLayout.JAVA_INT, offset + 56L),
                segment.get(ValueLayout.JAVA_INT, offset + 60L),
                uvPacked,
                shadeWord & 0xFF,
                (shadeWord >>> 8) & 0xFF);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof GeneralQuad quad)) {
            return false;
        }
        return textureIndex == quad.textureIndex && lightWord == quad.lightWord
                && normalPacked == quad.normalPacked && flags == quad.flags
                && shade == quad.shade && alpha == quad.alpha
                && Arrays.equals(positions, quad.positions)
                && Arrays.equals(uvPacked, quad.uvPacked);
    }

    @Override
    public int hashCode() {
        int result = Arrays.hashCode(positions);
        result = 31 * result + textureIndex;
        result = 31 * result + lightWord;
        result = 31 * result + normalPacked;
        result = 31 * result + flags;
        result = 31 * result + Arrays.hashCode(uvPacked);
        result = 31 * result + shade;
        result = 31 * result + alpha;
        return result;
    }
}
