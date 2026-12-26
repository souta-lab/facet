package org.soutalab.facet.core.frame;

import java.util.List;

/**
 * The static block-entity bake policy of #429 section 2 (EBE-family import), as a decision
 * table the renderer can ask without touching the game.
 *
 * <p>What the request asks for is a <em>bake</em>: a static block entity's geometry rides the
 * section mesh instead of being drawn by its tile-entity renderer every frame. What it also
 * says, explicitly, is that the import's own target list does not transfer: EBE's bells are
 * 1.14+ and its decorated pots 1.20+, and in 1.12.2 the enchantment table's renderer draws only
 * the floating book while the bookshelf has no tile entity at all. The list below is therefore
 * derived from the 1.12.2 vanilla TESR set - all fourteen - and not from EBE's.
 *
 * <p>The table is the <em>decision</em> layer only: {@link #route} answers what a given block
 * entity's draw should be, and every answer that is not {@link Route#BAKE} is a TESR draw,
 * which is what the renderer already does. Two properties are structural rather than
 * configurable:
 * <ul>
 *   <li>a renderer that is not the vanilla class for its block-entity kind is never baked - a
 *       mod that replaced a chest's renderer would otherwise have its visuals silently
 *       replaced by a vanilla-shaped bake (the request's compatibility guard);</li>
 *   <li>a bake is only ever taken when a geometry source has produced the baked quads; with
 *       no source the route falls back to the TESR and is counted, so a missing producer can
 *       never open a hole where a block entity used to be.</li>
 * </ul>
 *
 * <p>Licence provenance: EBE is LGPL-3.0 (reference-able). Nothing here is copied - the table's
 * entries are decided from vanilla 1.12.2 renderer names and from the request's own
 * classification, and the route form is Facet's (a counted decision per block entity, not a
 * geometry re-implementation).
 */
public final class StaticBlockEntityBake {

    private StaticBlockEntityBake() {
    }

    /** How one vanilla block-entity kind behaves under a bake. */
    public enum Mode {
        /** No animation at all: the whole visual is static geometry (bed, sign board). */
        FULL,
        /** A static pose exists, but an animation takes over while it runs (chest lid, shulker box). */
        TWO_LAYER,
        /** Its geometry is static but its texture is not ready at bake time (banner patterns, player skull skin). */
        CONDITIONAL,
        /** Never baked: the dynamic element is continuous (enchantment book, spawner's mini mob, beacon beam). */
        NOT_BAKED,
        /** Not a bake subject at all (piston: the renderer only runs while moving). */
        NOT_ELIGIBLE
    }

    /** What the draw seat should do for one block entity this frame. */
    public enum Route {
        /** Draw the baked quads from the section mesh; the TESR is not called. */
        BAKE,
        /** Call the TESR (static pose: the bake is possible but not taken this frame). */
        TESR,
        /** Call the TESR because the block entity is animating (the two-layer switch). */
        TESR_ANIMATING,
        /** Call the TESR because the renderer is not the vanilla one (compatibility guard). */
        TESR_MOD_RENDERER,
        /** Call the TESR because no baked geometry exists for it (counted; never a blank block). */
        TESR_NO_GEOMETRY
    }

    /**
     * What a state change on a block entity triggers under #429 section 2's invalidation rule:
     * structural state changes (banner pattern, skull skin, chest single/double neighbour change)
     * schedule a section remesh, whereas a two-layer animation transition (lid/shulker opening or
     * closing) switches the draw route without remeshing the section.
     */
    public enum InvalidationAction {
        /** Schedule a remesh of the owning terrain section. */
        REMESH_SECTION,
        /** Switch draw route between baked geometry and TESR without remeshing. */
        SWITCH_TO_TESR,
        /** Not a baked kind; no bake invalidation needed. */
        NONE
    }

    /** One row of the 1.12.2 table. */
    public record Entry(String vanillaRenderer, Mode mode, String reason) {
        public Entry {
            if (vanillaRenderer == null || vanillaRenderer.isBlank()) {
                throw new IllegalArgumentException("Entry vanillaRenderer must not be null or blank");
            }
            if (mode == null) {
                throw new IllegalArgumentException("Entry mode must not be null");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("Entry reason must not be null or blank");
            }
        }
    }

    /**
     * The fourteen 1.12.2 vanilla tile-entity renderers, each with its disposition. The names are
     * the Mojang class simple names (the dispatcher's registered renderer classes); a lookup by
     * fully qualified name is the caller's job, so this table stays free of game types.
     */
    public static List<Entry> entries() {
        return ENTRIES;
    }

    private static final List<Entry> ENTRIES = List.of(
            new Entry("TileEntityBedRenderer", Mode.FULL,
                    "1.12.2's bed visual is a fixed model; the 16 colours and the two halves are finite variants"),
            new Entry("TileEntitySignRenderer", Mode.FULL,
                    "the board is static; the text is a separate Lane 2 font layer and is not part of the bake"),
            new Entry("TileEntityBannerRenderer", Mode.CONDITIONAL,
                    "the cloth shape is static; a pattern stack needs a texture cache keyed by the pattern list"),
            new Entry("TileEntitySkullRenderer", Mode.CONDITIONAL,
                    "shape is type x rotation; a player skull's skin is a dynamic texture that arrives later"),
            new Entry("TileEntityChestRenderer", Mode.TWO_LAYER,
                    "only the lid angle animates; a settled lid bakes, a moving lid keeps the TESR"),
            new Entry("TileEntityEnderChestRenderer", Mode.TWO_LAYER,
                    "same lid shape as the chest family, one texture"),
            new Entry("TileEntityShulkerBoxRenderer", Mode.TWO_LAYER,
                    "the lid extension animates; the closed and the fully open poses are static"),
            new Entry("TileEntityEnchantmentTableRenderer", Mode.NOT_BAKED,
                    "the TESR draws the floating book, whose pose is a distance/tick function"),
            new Entry("TileEntityMobSpawnerRenderer", Mode.NOT_BAKED,
                    "the inner mob spins and is re-chosen at runtime"),
            new Entry("TileEntityBeaconRenderer", Mode.NOT_BAKED,
                    "the beam is a shader-effect volume, not static geometry"),
            new Entry("TileEntityEndPortalRenderer", Mode.NOT_BAKED,
                    "the portal surface is a shader effect"),
            new Entry("TileEntityEndGatewayRenderer", Mode.NOT_BAKED,
                    "the gateway beam is a shader effect"),
            new Entry("TileEntityStructureRenderer", Mode.NOT_ELIGIBLE,
                    "the outline is an editing-time overlay"),
            new Entry("TileEntityPistonRenderer", Mode.NOT_ELIGIBLE,
                    "the dispatcher only reaches this renderer while the piston moves"));

    /** The table row for a renderer class simple name, or null when the renderer is not vanilla's. */
    public static Entry entryFor(String rendererSimpleName) {
        if (rendererSimpleName == null || rendererSimpleName.isEmpty()) {
            return null;
        }
        int dot = rendererSimpleName.lastIndexOf('.');
        String simple = dot < 0 ? rendererSimpleName : rendererSimpleName.substring(dot + 1);
        for (Entry entry : ENTRIES) {
            if (entry.vanillaRenderer().equals(simple)) {
                return entry;
            }
        }
        return null;
    }

    /**
     * The draw decision for one block entity.
     *
     * @param rendererSimpleName  the registered renderer's class name (simple or qualified)
     * @param rendererIsVanilla   whether that renderer is the vanilla one for this block-entity kind
     *                            (the compatibility guard: a mod's replacement is never baked)
     * @param animating           whether the two-layer animation is currently running
     * @param geometryAvailable   whether a geometry source has baked quads for this block entity
     */
    public static Route route(String rendererSimpleName, boolean rendererIsVanilla,
                              boolean animating, boolean geometryAvailable) {
        Entry entry = entryFor(rendererSimpleName);
        if (entry == null) {
            return Route.TESR;
        }
        if (!rendererIsVanilla) {
            return Route.TESR_MOD_RENDERER;
        }
        if (entry.mode() == Mode.NOT_BAKED || entry.mode() == Mode.NOT_ELIGIBLE) {
            return Route.TESR;
        }
        if (animating && entry.mode() == Mode.TWO_LAYER) {
            return Route.TESR_ANIMATING;
        }
        return geometryAvailable ? Route.BAKE : Route.TESR_NO_GEOMETRY;
    }

    /**
     * The invalidation rule of #429 section 2: animation transitions on a {@link Mode#TWO_LAYER}
     * block entity switch draw routes without remeshing, while structural state changes on any
     * bakeable mode schedule a section remesh.
     */
    public static InvalidationAction invalidationAction(Mode mode, boolean animationTransition) {
        if (mode == null || mode == Mode.NOT_BAKED || mode == Mode.NOT_ELIGIBLE) {
            return InvalidationAction.NONE;
        }
        if (mode == Mode.TWO_LAYER && animationTransition) {
            return InvalidationAction.SWITCH_TO_TESR;
        }
        return InvalidationAction.REMESH_SECTION;
    }

    /**
     * The seam a geometry producer implements once the harvest is landed: block-entity geometry is
     * handed to the section mesh, which is what makes {@code geometryAvailable} true for a route.
     * Deliberately an interface with no implementation in this lane - see the implementation
     * record for what remains.
     */
    public interface GeometrySource {
        /** Whether baked quads exist for this block entity (its section mesh carries them). */
        boolean hasBakedGeometry(int blockX, int blockY, int blockZ, String blockEntityKind);
    }

    /**
     * The per-frame route census: how many block entities took each route. Reported as one line so
     * a leg log shows whether the bake path is exercised at all, and - crucially - whether the
     * no-geometry fallback ever fires (it must never be a silent drop).
     */
    public static final class Census {
        private final long[] counts = new long[Route.values().length];

        public void note(Route route) {
            counts[route.ordinal()]++;
        }

        public long count(Route route) {
            return counts[route.ordinal()];
        }

        public void reset() {
            java.util.Arrays.fill(counts, 0L);
        }

        public String line(String frame) {
            StringBuilder line = new StringBuilder("[Facet] FACET_BE_BAKE_CENSUS frame=").append(frame);
            for (Route route : Route.values()) {
                line.append(' ').append(route.name().toLowerCase(java.util.Locale.ROOT))
                        .append('=').append(counts[route.ordinal()]);
            }
            return line.toString();
        }
    }
}
