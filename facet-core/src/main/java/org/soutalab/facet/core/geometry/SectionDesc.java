package org.soutalab.facet.core.geometry;

import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * The 64-byte descriptor of one resident terrain section (design V040-FINAL-PLAN section 2.1): where
 * the section sits in the world, where its quads live in the terrain slab, and how many there are.
 * The fields occupy 56 bytes; the record size is the std430 array stride of the GLSL twin in
 * {@code Lane1Shaders} - the {@code ivec3} member raises the struct alignment to 16, so shaderc
 * rounds the 56-byte body up to a 64-byte stride, and the CPU writes must land on that same
 * stride or every descriptor past slot 0 is read shifted (the terrain fragmentation regression
 * of 2026-11-30). {@code SectionDescStrideContractTest} pins the compiled stride to this size.
 * The main pass and the shadow pass read the same descriptors against the same resident slab - there
 * is no second, shadow-only copy of the geometry.
 * <p>
 * The slab offsets are byte offsets from the slab base. {@code mcEntityBase} is the offset of this
 * section's pack-ON auxiliary column (the {@code +2 B mc_Entity} per axis quad the pack form adds);
 * it is {@link #NO_AUXILIARY} while packs are off, which is also the state every descriptor is born
 * in - the auxiliary column is generated only when a pack's {@code TerrainVertexRequirements} ask
 * for it (design section 2.3, gap G-5).
 * <p>
 * {@code midTexCoordBase} is the offset of the section's {@code mc_midTexCoord} column (one
 * {@code vec2} per logical quad, axis quads first then general quads, in layer order - the
 * corner-light column's numbering), expressed in 8-byte entries. It is {@link #NO_MID_TEXCOORD}
 * while no pack terrain program reads {@code mc_midTexCoord}; the column is a dedicated field
 * because the Q8 ruling (ledger D-137) forbids riding an existing base: the mesher computes each
 * value from the original quad's UVs, never from the packed quads' rectified coordinates.
 * <p>
 * {@code midBlockBase} is the offset of the section's {@code at_midBlock} column (four packed
 * {@code int}s per logical quad - one per corner, in the corner-light column's numbering and
 * corner order), expressed in 4-byte words. It is {@link #NO_MID_BLOCK} while no pack terrain
 * program reads {@code at_midBlock}; like the mid-texcoord column it is a dedicated field under
 * the Q8 ruling, and it occupies four of the record's former padding bytes, so the 64-byte
 * stride is unchanged. Each packed int carries the corner's block-centre offset in 1/64-block
 * units (signed bytes x, y, z at bits 0/8/16) and the block's light emission (0..15) at bits
 * 24..31 - the Iris {@code at_midBlock} value, baked by the mesher from the corner's own block.
 */
public record SectionDesc(
        int sectionX,
        int sectionY,
        int sectionZ,
        int flags,
        long axisSlabOffset,
        long generalSlabOffset,
        int axisQuadCount,
        int generalQuadCount,
        int lightDataBase,
        int mcEntityBase,
        int midTexCoordBase,
        int midBlockBase) {

    public static final long BYTE_SIZE = 64L;

    /** {@link #mcEntityBase()} value while no auxiliary column exists for the section. */
    public static final int NO_AUXILIARY = -1;

    /** {@link #midTexCoordBase()} value while no mid-texcoord column exists for the section. */
    public static final int NO_MID_TEXCOORD = -1;

    /** {@link #midBlockBase()} value while no mid-block column exists for the section. */
    public static final int NO_MID_BLOCK = -1;

    /**
     * Bit mask in {@link #flags()} for the 15 undirected face pairs of the 6-face section
     * visibility graph (faces 0..5 in {@code EnumFacing} / {@code TerrainDirs} order:
     * DOWN=0, UP=1, NORTH=2, SOUTH=3, WEST=4, EAST=5).
     */
    public static final int VIS_PAIR_MASK = 0x7FFF;

    /**
     * Bit in {@link #flags()} marking that the mesher baked the section visibility graph and
     * sky-exposure bit into {@code flags}. Descriptors without this bit set are treated
     * conservatively as fully transparent ({@link #VIS_PAIR_MASK}) and sky-exposed.
     */
    public static final int FLAG_VISIBILITY_BAKED = 1 << 15;

    /**
     * Bit in {@link #flags()} marking that at least one cell in the section's 18&sup3; padded
     * neighbourhood carries non-zero sky light (or the dimension has no sky light).
     */
    public static final int FLAG_SKY_EXPOSED = 1 << 16;

    /**
     * Bit in {@link #flags()} marking that tight section-local Y bounds are packed into
     * bits 18..25 ({@code minY} in bits 18..21 as 0..15; {@code maxY} in bits 22..25 as
     * 0..15 representing exclusive upper bound {@code maxY + 1} in 1..16). Descriptors
     * without this bit fall back conservatively to {@code [0, 16]}.
     */
    public static final int FLAG_Y_BOUNDS_BAKED = 1 << 17;
    public static final int Y_MIN_SHIFT = 18;
    public static final int Y_MAX_SHIFT = 22;

    /** Packs tight inclusive block Y bounds {@code [minY, maxY]} (both in 0..15) into {@link #flags()}. */
    public static int packYBounds(int minY, int maxY) {
        int lo = Math.max(0, Math.min(15, minY));
        int hi = Math.max(lo, Math.min(15, maxY));
        return FLAG_Y_BOUNDS_BAKED | (lo << Y_MIN_SHIFT) | (hi << Y_MAX_SHIFT);
    }

    /** Returns the conservative section-local lower Y bound in blocks ({@code 0..15}). */
    public static int tightMinY(int flags) {
        return (flags & FLAG_Y_BOUNDS_BAKED) != 0 ? ((flags >>> Y_MIN_SHIFT) & 15) : 0;
    }

    /** Returns the conservative section-local upper Y bound in blocks ({@code 1..16}). */
    public static int tightMaxY(int flags) {
        return (flags & FLAG_Y_BOUNDS_BAKED) != 0 ? (((flags >>> Y_MAX_SHIFT) & 15) + 1) : 16;
    }

    /**
     * Returns the bit index (0..14) in {@link #flags()} for the unordered face pair
     * {@code (faceA, faceB)} where {@code faceA != faceB} and both lie in {@code 0..5}.
     */
    public static int visibilityPairBit(int faceA, int faceB) {
        int lo = Math.min(faceA, faceB);
        int hi = Math.max(faceA, faceB);
        return (lo * (11 - lo)) / 2 + (hi - lo - 1);
    }

    /**
     * Whether a ray entering a section through {@code inFace} can exit through {@code outFace}
     * without hitting an opaque block, according to {@code flags}.
     */
    public static boolean canSeeThrough(int flags, int inFace, int outFace) {
        if ((flags & FLAG_VISIBILITY_BAKED) == 0 || inFace == outFace) {
            return true;
        }
        return (flags & (1 << visibilityPairBit(inFace, outFace))) != 0;
    }

    /**
     * Whether the section is sky-exposed (or has unbaked visibility flags, which are kept
     * conservatively for shadow rendering).
     */
    public static boolean isSkyExposed(int flags) {
        return (flags & FLAG_VISIBILITY_BAKED) == 0 || (flags & FLAG_SKY_EXPOSED) != 0;
    }

    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("sectionX"),
            ValueLayout.JAVA_INT.withName("sectionY"),
            ValueLayout.JAVA_INT.withName("sectionZ"),
            ValueLayout.JAVA_INT.withName("flags"),
            ValueLayout.JAVA_LONG.withName("axisSlabOffset"),
            ValueLayout.JAVA_LONG.withName("generalSlabOffset"),
            ValueLayout.JAVA_INT.withName("axisQuadCount"),
            ValueLayout.JAVA_INT.withName("generalQuadCount"),
            ValueLayout.JAVA_INT.withName("lightDataBase"),
            ValueLayout.JAVA_INT.withName("mcEntityBase"),
            ValueLayout.JAVA_INT.withName("midTexCoordBase"),
            ValueLayout.JAVA_INT.withName("midBlockBase"),
            MemoryLayout.paddingLayout(8));

    static {
        if (LAYOUT.byteSize() != BYTE_SIZE) {
            throw new ExceptionInInitializerError("SectionDesc layout is " + LAYOUT.byteSize()
                    + " bytes, the contract says " + BYTE_SIZE);
        }
    }

    public SectionDesc {
        if (axisSlabOffset < 0L || generalSlabOffset < 0L) {
            throw new IllegalArgumentException("slab offsets must not be negative");
        }
        if (axisQuadCount < 0 || generalQuadCount < 0) {
            throw new IllegalArgumentException("quad counts must not be negative");
        }
    }

    /** A descriptor without a mid-block column (the pre-supply shape). */
    public SectionDesc(
            int sectionX,
            int sectionY,
            int sectionZ,
            int flags,
            long axisSlabOffset,
            long generalSlabOffset,
            int axisQuadCount,
            int generalQuadCount,
            int lightDataBase,
            int mcEntityBase,
            int midTexCoordBase) {
        this(sectionX, sectionY, sectionZ, flags, axisSlabOffset, generalSlabOffset,
                axisQuadCount, generalQuadCount, lightDataBase, mcEntityBase, midTexCoordBase,
                NO_MID_BLOCK);
    }

    public boolean hasAuxiliaryColumn() {
        return mcEntityBase != NO_AUXILIARY;
    }

    public boolean hasMidTexCoordColumn() {
        return midTexCoordBase != NO_MID_TEXCOORD;
    }

    public boolean hasMidBlockColumn() {
        return midBlockBase != NO_MID_BLOCK;
    }

    public int totalQuadCount() {
        return axisQuadCount + generalQuadCount;
    }

    public void writeTo(MemorySegment segment, long offset) {
        segment.set(ValueLayout.JAVA_INT, offset, sectionX);
        segment.set(ValueLayout.JAVA_INT, offset + 4L, sectionY);
        segment.set(ValueLayout.JAVA_INT, offset + 8L, sectionZ);
        segment.set(ValueLayout.JAVA_INT, offset + 12L, flags);
        segment.set(ValueLayout.JAVA_LONG, offset + 16L, axisSlabOffset);
        segment.set(ValueLayout.JAVA_LONG, offset + 24L, generalSlabOffset);
        segment.set(ValueLayout.JAVA_INT, offset + 32L, axisQuadCount);
        segment.set(ValueLayout.JAVA_INT, offset + 36L, generalQuadCount);
        segment.set(ValueLayout.JAVA_INT, offset + 40L, lightDataBase);
        segment.set(ValueLayout.JAVA_INT, offset + 44L, mcEntityBase);
        segment.set(ValueLayout.JAVA_INT, offset + 48L, midTexCoordBase);
        segment.set(ValueLayout.JAVA_INT, offset + 52L, midBlockBase);
    }

    public static SectionDesc readFrom(MemorySegment segment, long offset) {
        return new SectionDesc(
                segment.get(ValueLayout.JAVA_INT, offset),
                segment.get(ValueLayout.JAVA_INT, offset + 4L),
                segment.get(ValueLayout.JAVA_INT, offset + 8L),
                segment.get(ValueLayout.JAVA_INT, offset + 12L),
                segment.get(ValueLayout.JAVA_LONG, offset + 16L),
                segment.get(ValueLayout.JAVA_LONG, offset + 24L),
                segment.get(ValueLayout.JAVA_INT, offset + 32L),
                segment.get(ValueLayout.JAVA_INT, offset + 36L),
                segment.get(ValueLayout.JAVA_INT, offset + 40L),
                segment.get(ValueLayout.JAVA_INT, offset + 44L),
                segment.get(ValueLayout.JAVA_INT, offset + 48L),
                segment.get(ValueLayout.JAVA_INT, offset + 52L));
    }
}
