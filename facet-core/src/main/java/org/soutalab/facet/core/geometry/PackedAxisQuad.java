package org.soutalab.facet.core.geometry;

import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * One axis-aligned terrain quad in its packed 16-byte form (design V040-FINAL-PLAN section 2.1/2.2):
 * the mesher's output and the terrain slab's element type. Pack-OFF frames carry nothing but these;
 * a pack-ON section adds a separate auxiliary column ({@code +2 B mc_Entity} per quad, see
 * {@link SectionDesc#mcEntityBase()}), never a wider element here.
 * <p>
 * Bit layout, four 32-bit words:
 * <ul>
 *   <li>word 0: block-local min corner x/y/z at 6 bits each (the 18&sup3; meshing snapshot fits, with
 *       headroom), then the axis (0=X, 1=Y, 2=Z) at 2 bits and the facing sign at 1 bit. Bits
 *       21..24 and 25..28 hold the high four bits of cell U and V, respectively (the 12-bit
 *       texture cells). Bit 29 holds the top bit of the baked vertex-colour alpha byte of the
 *       face's representative baked quad (the alpha FaceBakery / a mod baker wrote into the
 *       quad's vertex colour; 255 for the canonical opaque faces FaceBakery produces), whose
 *       low seven bits ride in word 3's flags byte. Bits 30..31 hold the two
 *       flip bits of a single-block face's {@link FaceVariants} orientation (0 otherwise).</li>
 *   <li>word 1: U extent - 1 at 4 bits (a section is 16 blocks wide), the high bit of a merged
 *       face's {@link FaceVariants} class, the swap bit of a single-block face's orientation, V
 *       extent - 1 at 4 bits, the low two bits of the class, then the texture index at 20 bits
 *       (an index into the single bindless texture table).</li>
 *   <li>word 2: the low eight bits of the texture cell origin U/V, sky light and block light at 4 bits each,
 *       then the fixed-point shade byte.</li>
 *   <li>word 3: the tint R/G/B bytes, then a flags byte: bit 0 is the tint-present flag, and
 *       bits 1..7 hold the low seven bits of the baked vertex-colour alpha byte. The split
 *       placement is what lets the 12-bit cells and the alpha byte coexist in the 16-byte
 *       record with neither losing fidelity.</li>
 * </ul>
 * The layout is a contract: later stages generate and consume exactly these bits, so the field
 * boundaries are pinned by the layout contract test, not by convention.
 */
public record PackedAxisQuad(int word0, int word1, int word2, int word3) {

    public static final long BYTE_SIZE = 16L;

    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("word0"),
            ValueLayout.JAVA_INT.withName("word1"),
            ValueLayout.JAVA_INT.withName("word2"),
            ValueLayout.JAVA_INT.withName("word3"));

    public static final int CELL_BITS = 12;
    public static final int CELL_MASK = (1 << CELL_BITS) - 1;

    public static final int FLAG_TINT_PRESENT = 0x1;

    static {
        if (LAYOUT.byteSize() != BYTE_SIZE) {
            throw new ExceptionInInitializerError("PackedAxisQuad layout is " + LAYOUT.byteSize()
                    + " bytes, the contract says " + BYTE_SIZE);
        }
    }

    /** The alpha byte of a quad that carries no baked alpha: fully opaque (255 / 255). */
    public static final int NO_ALPHA = 255;

    /**
     * Builds a quad from its decoded fields, range-checking every one against its bit width.
     * The baked alpha defaults to {@link #NO_ALPHA} (opaque).
     */
    public static PackedAxisQuad of(int minX, int minY, int minZ, int axis, boolean negativeFacing,
                                    int extentU, int extentV, int textureIndex,
                                    int cellU, int cellV, int skyLight, int blockLight, int shade,
                                    int tintR, int tintG, int tintB, int flags) {
        return of(minX, minY, minZ, axis, negativeFacing, extentU, extentV, textureIndex,
                cellU, cellV, skyLight, blockLight, shade, tintR, tintG, tintB, flags, NO_ALPHA);
    }

    /**
     * Builds a quad from its decoded fields, range-checking every one against its bit width.
     *
     * @param alpha the baked vertex-colour alpha byte (0..255) of the face's representative
     *              baked quad - the value a shaderpack sees as the terrain vertex colour's
     *              alpha (WATER-02: the pre-fix fetch hardcoded 1.0 and crushed the
     *              translucency of quads whose baker wrote a real alpha).
     */
    public static PackedAxisQuad of(int minX, int minY, int minZ, int axis, boolean negativeFacing,
                                    int extentU, int extentV, int textureIndex,
                                    int cellU, int cellV, int skyLight, int blockLight, int shade,
                                    int tintR, int tintG, int tintB, int flags, int alpha) {
        requireRange("minX", minX, 0, 63);
        requireRange("minY", minY, 0, 63);
        requireRange("minZ", minZ, 0, 63);
        requireRange("axis", axis, 0, 2);
        requireRange("extentU", extentU, 1, 16);
        requireRange("extentV", extentV, 1, 16);
        requireRange("textureIndex", textureIndex, 0, (1 << 20) - 1);
        requireRange("cellU", cellU, 0, CELL_MASK);
        requireRange("cellV", cellV, 0, CELL_MASK);
        requireRange("skyLight", skyLight, 0, 15);
        requireRange("blockLight", blockLight, 0, 15);
        requireRange("shade", shade, 0, 255);
        requireRange("tintR", tintR, 0, 255);
        requireRange("tintG", tintG, 0, 255);
        requireRange("tintB", tintB, 0, 255);
        requireRange("flags", flags, 0, 255);
        requireRange("alpha", alpha, 0, 255);
        if ((flags & ~FLAG_TINT_PRESENT) != 0) {
            throw new IllegalArgumentException("flags = " + flags + " sets bits outside"
                    + " FLAG_TINT_PRESENT; bits 1..7 of the stored flags byte carry the"
                    + " baked alpha's low seven bits");
        }
        return new PackedAxisQuad(
                packWord0(minX, minY, minZ, axis, negativeFacing, cellU, cellV, alpha),
                packWord1(extentU, extentV, textureIndex),
                packWord2(cellU, cellV, skyLight, blockLight, shade),
                packWord3(tintR, tintG, tintB, flags, alpha));
    }

    /** Packs word 0 without allocating a {@link PackedAxisQuad}; caller guarantees valid ranges. */
    public static int packWord0(int minX, int minY, int minZ, int axis, boolean negativeFacing,
                                int cellU, int cellV, int alpha) {
        return minX | (minY << 6) | (minZ << 12) | (axis << 18) | ((negativeFacing ? 1 : 0) << 20)
                | ((cellU >>> 8) << 21) | ((cellV >>> 8) << 25) | ((alpha >>> 7) << 29);
    }

    /**
     * Adds a merged face's {@link FaceVariants} class (0..7) to a packed word 1.
     * The class is three bits split across word 1, so a value outside 0..7 has
     * no seat in the record: unguarded, class 8 set the orientation swap bit
     * and a negative class set bits across the extent and texture fields.
     * Refuse it by name instead of freezing a different face. The mesher's
     * classes come from {@code FaceVariants.classify} (0..4), inside the width.
     */
    public static int withVariantClass(int word1, int variantClass) {
        requireRange("variantClass", variantClass, 0, 7);
        return word1 | ((variantClass & 3) << 10) | ((variantClass >>> 2) << 4);
    }

    /**
     * The word 0 bits of a single-block face's {@link FaceVariants} orientation; the swap bit goes
     * to word 1 through {@link #withOrientationSwap}. The orientation is three
     * bits (swap/flipU/flipV); a value outside 0..7 is refused by name here and
     * in {@link #withOrientationSwap}, where unguarded it set the V-extent and
     * texture bits instead of an orientation. Producers compose orientations
     * from those three bits, so they stay inside the width.
     */
    public static int withOrientationFlips(int word0, int orientation) {
        requireRange("orientation", orientation, 0, 7);
        return word0 | ((orientation & 3) << 30);
    }

    /** Adds the swap bit of a single-block face's orientation (0..7) to a packed word 1. */
    public static int withOrientationSwap(int word1, int orientation) {
        requireRange("orientation", orientation, 0, 7);
        return word1 | ((orientation >>> 2) << 5);
    }

    /** Packs word 1 without allocating a {@link PackedAxisQuad}; caller guarantees valid ranges. */
    public static int packWord1(int extentU, int extentV, int textureIndex) {
        return (extentU - 1) | ((extentV - 1) << 6) | (textureIndex << 12);
    }

    /** Packs word 2 without allocating a {@link PackedAxisQuad}; caller guarantees valid ranges. */
    public static int packWord2(int cellU, int cellV, int skyLight, int blockLight, int shade) {
        return (cellU & 0xFF) | ((cellV & 0xFF) << 8) | (skyLight << 16) | (blockLight << 20) | (shade << 24);
    }

    /** Packs word 3 without allocating a {@link PackedAxisQuad}; caller guarantees valid ranges. */
    public static int packWord3(int tintR, int tintG, int tintB, int flags, int alpha) {
        return tintR | (tintG << 8) | (tintB << 16) | (flags << 24) | ((alpha & 0x7F) << 25);
    }

    private static void requireRange(String field, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(field + " = " + value + " is outside " + min + ".." + max);
        }
    }

    public int minX() {
        return word0 & 0x3F;
    }

    public int minY() {
        return (word0 >>> 6) & 0x3F;
    }

    public int minZ() {
        return (word0 >>> 12) & 0x3F;
    }

    /** 0 = X-facing plane, 1 = Y, 2 = Z. */
    public int axis() {
        return (word0 >>> 18) & 0x3;
    }

    public boolean negativeFacing() {
        return ((word0 >>> 20) & 0x1) != 0;
    }

    /**
     * Baked vertex-colour alpha byte (0..255) of the face's representative baked quad:
     * the low seven bits from word 3's flags byte, the top bit from word 0 bit 29.
     */
    public int alpha() {
        return ((word3 >>> 25) & 0x7F) | (((word0 >>> 29) & 0x1) << 7);
    }

    /** The {@link FaceVariants} class of a merged face; 0 for a single-block face. */
    public int variantClass() {
        return ((word1 >>> 10) & 3) | (((word1 >>> 4) & 1) << 2);
    }

    /** The {@link FaceVariants} orientation of a single-block face; 0 for a merged face. */
    public int orientation() {
        return (word0 >>> 30) | (((word1 >>> 5) & 1) << 2);
    }

    /** Quad extent along the face's U axis, in blocks (1..16). */
    public int extentU() {
        return (word1 & 0xF) + 1;
    }

    /** Quad extent along the face's V axis, in blocks (1..16). */
    public int extentV() {
        return ((word1 >>> 6) & 0xF) + 1;
    }

    public int textureIndex() {
        return word1 >>> 12;
    }

    /** Packs a CPU-side cell key without discarding either axis. */
    public static int packCell(int u, int v) {
        requireRange("cellU", u, 0, CELL_MASK);
        requireRange("cellV", v, 0, CELL_MASK);
        return u | (v << CELL_BITS);
    }

    public static int cellU(int key) {
        return key & CELL_MASK;
    }

    public static int cellV(int key) {
        return (key >>> CELL_BITS) & CELL_MASK;
    }

    public int cellU() {
        return (word2 & 0xFF) | (((word0 >>> 21) & 0xF) << 8);
    }

    public int cellV() {
        return ((word2 >>> 8) & 0xFF) | (((word0 >>> 25) & 0xF) << 8);
    }

    public int skyLight() {
        return (word2 >>> 16) & 0xF;
    }

    public int blockLight() {
        return (word2 >>> 20) & 0xF;
    }

    /** Fixed-point shade (0..255) the mesher baked for this face. */
    public int shade() {
        return (word2 >>> 24) & 0xFF;
    }

    public int tintR() {
        return word3 & 0xFF;
    }

    public int tintG() {
        return (word3 >>> 8) & 0xFF;
    }

    public int tintB() {
        return (word3 >>> 16) & 0xFF;
    }

    public int flags() {
        // Bits 1..7 of the stored flags byte are the baked alpha's low bits, not flags.
        return (word3 >>> 24) & FLAG_TINT_PRESENT;
    }

    public boolean hasTint() {
        return (flags() & FLAG_TINT_PRESENT) != 0;
    }

    /** Writes this quad at {@code offset} in a segment laid out as {@link #LAYOUT} repeats. */
    public void writeTo(MemorySegment segment, long offset) {
        segment.set(ValueLayout.JAVA_INT, offset, word0);
        segment.set(ValueLayout.JAVA_INT, offset + 4L, word1);
        segment.set(ValueLayout.JAVA_INT, offset + 8L, word2);
        segment.set(ValueLayout.JAVA_INT, offset + 12L, word3);
    }

    public static PackedAxisQuad readFrom(MemorySegment segment, long offset) {
        return new PackedAxisQuad(
                segment.get(ValueLayout.JAVA_INT, offset),
                segment.get(ValueLayout.JAVA_INT, offset + 4L),
                segment.get(ValueLayout.JAVA_INT, offset + 8L),
                segment.get(ValueLayout.JAVA_INT, offset + 12L));
    }
}
