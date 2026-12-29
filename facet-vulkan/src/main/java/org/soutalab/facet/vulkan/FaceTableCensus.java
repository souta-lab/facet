package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.geometry.PackedAxisQuad;

import java.util.List;

/**
 * R-125 instrument 1: the baked face table's census, noted by the terrain driver at every
 * face-data build and printed in the verification summary.
 * <p>
 * The XA texture-loss diagnosis (XA-TEXTURE-MIRROR-DIAGNOSIS-2026-11-29) refuted the
 * mirror-timing hypothesis on paper: a face's atlas cell is a pure function of one int in
 * this table, so two different cells for the same (state, direction) cannot be produced
 * anywhere in the chain. What paper could not supply was the table's actual contents at
 * run time - which cell the watched states (by default white concrete, meta 0) were baked
 * with, which cell the missing sprite owns, and which sprite sits in cell (0, 0), the
 * fallback every unset entry resolves to. This census is that reading: one snapshot per
 * build, replaced wholesale by the next build, so a leg compares the table against the
 * slab census ({@link SectionQuadCensus}) of the same run and the disagreement, if any,
 * is located instead of inferred.
 * <p>
 * The watch list is the {@code facet.debug.faceTableWatch} property: {@code ;}-separated
 * {@code namespace:path:meta} specs, default {@code minecraft:concrete:0}. A spec the
 * registry cannot resolve is reported as unresolved rather than dropped, so a typo'd
 * watch reads differently from a watched state that was never built.
 */
public final class FaceTableCensus {

    /** One watched state's baked row: per-direction texture index and packed cell. */
    public static final class WatchedFace {
        public final String label;
        /** The block-state id, or -1 when the spec did not resolve to a state. */
        public final int stateId;
        /** Per-direction texture indices (TerrainDirs order), null when unresolved. */
        public final int[] textures;
        /** Per-direction packed cells ({@link PackedAxisQuad#packCell}), null when unresolved. */
        public final int[] cells;

        public WatchedFace(String label, int stateId, int[] textures, int[] cells) {
            // summary() labels exactly the six TerrainDirs directions, so a
            // non-null row of any other length would crash it (short) or
            // silently drop directions (long). Refuse at construction;
            // null/null stays the unresolved shape.
            if (textures != null && textures.length != 6) {
                throw new IllegalArgumentException(
                        "textures must hold one entry per direction (6), got " + textures.length);
            }
            if (cells != null && cells.length != 6) {
                throw new IllegalArgumentException(
                        "cells must hold one entry per direction (6), got " + cells.length);
            }
            this.label = label;
            this.stateId = stateId;
            this.textures = textures;
            this.cells = cells;
        }
    }

    // Frozen: each index is the TerrainDirs direction summary() labels a
    // watched face's per-direction texture/cell by, so a writable array
    // would let a held reference rename a direction and mislabel which
    // face's baked cell the census reported.
    private static final List<String> DIR_NAMES = List.of("down", "up", "north", "south", "west", "east");

    private static int generation = -1;
    private static int atlasWidthPx;
    private static int atlasHeightPx;
    private static int spriteCount;
    private static List<WatchedFace> watched = List.of();
    private static String missingName;
    private static int missingIndex = -1;
    private static int missingCell;
    private static String cell00Name;
    private static int cell00Index = -1;
    private static int cell00Sharers;

    private FaceTableCensus() {
    }

    /** The watch specs from the property, split and trimmed; never empty. */
    public static String[] watchSpecs() {
        return parseWatchSpecs(System.getProperty("facet.debug.faceTableWatch", "minecraft:concrete:0"));
    }

    static String[] parseWatchSpecs(String spec) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        // Scan segment bounds in the raw spec instead of a regex split
        // plus a trimmed copy per part: each kept spec is copied once,
        // straight from its ASCII-trimmed bounds. Empty and
        // whitespace-only segments drop exactly as before.
        int start = 0;
        while (true) {
            int semi = spec.indexOf(';', start);
            int end = semi < 0 ? spec.length() : semi;
            String trimmed = asciiTrim(spec, start, end);
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
            if (semi < 0) {
                break;
            }
            start = semi + 1;
        }
        if (out.isEmpty()) {
            out.add("minecraft:concrete:0");
        }
        return out.toArray(new String[0]);
    }

    /**
     * {@return the block name and meta text of one watch spec}, split at the last
     * colon and ASCII-trimmed, or null when there is no block name before a colon.
     * The inner fields trim ASCII-only like the whole spec: a control pad around
     * the colon keeps its pad, so the spec stays unresolved like an em-space pad
     * instead of landing as canonical. Pure, so the contract test judges it
     * without a world.
     */
    public static String[] splitWatchSpec(String spec) {
        int cut = spec.lastIndexOf(':');
        if (cut <= 0) {
            return null;
        }
        return new String[] {asciiTrim(spec, 0, cut), asciiTrim(spec, cut + 1, spec.length())};
    }

    // Token whitespace is ASCII: String.trim would also strip control
    // pads and land a control-padded watch spec as canonical. Trimming
    // by bounds copies each kept field once, not substring-then-trim.
    private static String asciiTrim(String value, int start, int end) {
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
    }

    /**
     * Records one face-data build: its generation, the atlas size the cells were computed
     * against, the watched states' baked rows, the missing sprite's index and cell, and
     * the sprite occupying cell (0, 0) with the number of sprites sharing that cell.
     */
    public static synchronized void noteBuild(int buildGeneration, int atlasWidth, int atlasHeight,
                                              int sprites, List<WatchedFace> watchedFaces,
                                              String missingSpriteName, int missingSpriteIndex,
                                              int missingSpriteCell,
                                              String cellZeroName, int cellZeroIndex, int cellZeroSharers) {
        generation = buildGeneration;
        atlasWidthPx = atlasWidth;
        atlasHeightPx = atlasHeight;
        spriteCount = sprites;
        watched = List.copyOf(watchedFaces);
        missingName = missingSpriteName;
        missingIndex = missingSpriteIndex;
        missingCell = missingSpriteCell;
        cell00Name = cellZeroName;
        cell00Index = cellZeroIndex;
        cell00Sharers = cellZeroSharers;
    }

    /** The generation of the last noted build, or -1 before any build. */
    public static synchronized int generation() {
        return generation;
    }

    /** The watched faces of the last noted build (empty before any build). */
    public static synchronized List<WatchedFace> watched() {
        return watched;
    }

    /** The one-line reading spliced into the verification summary. */
    public static synchronized String summary() {
        if (generation < 0) {
            return "faceTable=[absent]";
        }
        StringBuilder out = new StringBuilder("faceTable=[gen=").append(generation)
                .append(" atlas=").append(atlasWidthPx).append('x').append(atlasHeightPx)
                .append(" sprites=").append(spriteCount)
                .append(" watch=[");
        for (int i = 0; i < watched.size(); i++) {
            if (i > 0) {
                out.append(' ');
            }
            WatchedFace face = watched.get(i);
            out.append(face.label);
            if (face.stateId < 0 || face.textures == null || face.cells == null) {
                out.append(" unresolved");
                continue;
            }
            out.append(" state=").append(face.stateId);
            for (int dir = 0; dir < 6; dir++) {
                out.append(' ').append(DIR_NAMES.get(dir)).append(":tex=").append(face.textures[dir])
                        .append("/cell=(").append(PackedAxisQuad.cellU(face.cells[dir])).append(',')
                        .append(PackedAxisQuad.cellV(face.cells[dir])).append(')');
            }
        }
        out.append("] missing=[name=").append(missingName == null ? "none" : missingName)
                .append(" index=").append(missingIndex)
                .append(" cell=(").append(PackedAxisQuad.cellU(missingCell)).append(',')
                .append(PackedAxisQuad.cellV(missingCell)).append(")]")
                .append(" cell00=[name=").append(cell00Name == null ? "none" : cell00Name)
                .append(" index=").append(cell00Index)
                .append(" sharers=").append(cell00Sharers)
                .append("]]");
        return out.toString();
    }
}
