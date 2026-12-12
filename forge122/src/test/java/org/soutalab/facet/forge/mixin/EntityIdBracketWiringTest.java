package org.soutalab.facet.forge.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The entity-id bracket wiring of hunt L-E D-5, pinned at the source seams:
 * the Lane 2 capture reads the funnel's bracket stack, and the brackets are
 * opened by exactly two mixins - {@code RenderManager.renderEntity} for
 * entity draws (dual-named, so the hook binds in both the MCP and the SRG
 * environment) and the TESR dispatcher's existing {@code render} bracket for
 * block-entity draws. Both resolve through the terrain driver's pack
 * block-settings seat, the same seat the face table reads; both close at
 * RETURN. The behavioural half - that a captured draw's payload carries the
 * resolved id - is a fixture-leg matter; what the offline suite pins is
 * that the wiring sits at the seats the fix named.
 * <p>
 * Structural-pin label (AGENTS.md): the mixin-seat checks below are
 * source-shape pins, allowed because the hook placement itself is the
 * contract and the hooks only fire inside the game. The resolution seats
 * they feed - the pack settings maps and the driver's published seat -
 * are driven directly by the execution tests at the end of this class.
 */
class EntityIdBracketWiringTest {

    private static final String RENDER_MANAGER_MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderManagerEntityIdMixin.java";
    private static final String TESR_MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/features/render/tileentity/TileEntityRenderDispatcherMixin.java";
    private static final String DRIVER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java";

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    @Test
    void theEntityBracketHooksRenderEntityInBothNameForms() throws Exception {
        String mixin = source(RENDER_MANAGER_MIXIN);
        assertTrue(mixin.contains("renderEntity(Lnet/minecraft/entity/Entity;DDDFFZ)V"),
                "the entity bracket's MCP-form target is missing");
        assertTrue(mixin.contains("func_188391_a(Lnet/minecraft/entity/Entity;DDDFFZ)V"),
                "the entity bracket's SRG-form target is missing: a one-form hook is"
                        + " silently unbound in the other environment (hunt L-E D-5)");
        assertTrue(mixin.contains("EntityList.getKey(entity)"),
                "the bracket does not key the entity by its registry name");
        assertTrue(mixin.contains("settings.resolveEntityId("),
                "the bracket does not resolve through the pack's entity id map");
        assertTrue(mixin.contains("backend.pushCurrentEntityId(")
                        && mixin.contains("backend.popCurrentEntityId()"),
                "the bracket does not open and close on the backend");
        assertTrue(mixin.contains("at = @At(\"HEAD\"), require = 0")
                        && mixin.contains("at = @At(\"RETURN\"), require = 0"),
                "the bracket is not a HEAD/RETURN pair with require = 0");
    }

    @Test
    void theTesrBracketRidesTheDispatcherRenderBracket() throws Exception {
        String mixin = source(TESR_MIXIN);
        assertTrue(mixin.contains("backend.pushCurrentEntityId(facet$resolveBlockEntityId(tileEntity))"),
                "the TESR bracket does not push the resolved block id");
        assertTrue(mixin.contains("backend.popCurrentEntityId()"),
                "the TESR bracket does not pop at the render return");
        assertTrue(mixin.contains("settings.resolveBlockId(")
                        && mixin.contains("tileEntity.getBlockMetadata()"),
                "the TESR resolution is not block name + metadata through the settings seat");
    }

    @Test
    void theDriverPublishesTheSettingsSeat() throws Exception {
        String driver = source(DRIVER);
        assertTrue(driver.contains("packBlockSettings()"),
                "the terrain driver does not publish the pack block-settings read"
                        + " the brackets resolve against");
    }


    // ---- execution: the resolution seats the brackets feed ------------------

    private static org.soutalab.facet.shader.block_rendering.BlockRenderingSettings settings() {
        it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<
                org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId> entities =
                new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>();
        entities.defaultReturnValue(-1);
        entities.put(new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                "minecraft", "zombie"), 101);
        it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<
                org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId> blocks =
                new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>();
        blocks.defaultReturnValue(-1);
        blocks.put(new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                "minecraft", "chest"), 202);
        it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap chestMeta =
                new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        chestMeta.defaultReturnValue(-1);
        chestMeta.put(3, 203);
        java.util.Map<org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId,
                it.unimi.dsi.fastutil.ints.Int2IntMap> meta = new java.util.HashMap<>();
        meta.put(new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                "minecraft", "chest"), chestMeta);
        return new org.soutalab.facet.shader.block_rendering.BlockRenderingSettings(
                meta, blocks, new java.util.HashMap<>(), entities,
                new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>(),
                1.0f, false, false, false);
    }

    @Test
    void entityResolutionReadsThePackEntityMapAndMissesToUnmapped() {
        var settings = settings();
        assertEquals(101, settings.resolveEntityId(
                new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                        "minecraft", "zombie")),
                "a mapped entity resolves to the pack's id");
        assertEquals(-1, settings.resolveEntityId(
                new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                        "minecraft", "creeper")),
                "an unmapped entity reads the bracket's no-id value, not another entity's id");
    }

    @Test
    void blockResolutionPrefersTheMetadataEntryOverTheDefault() {
        var settings = settings();
        var chest = new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                "minecraft", "chest");
        assertEquals(203, settings.resolveBlockId(chest, 3),
                "the TESR bracket's metadata selects the meta-specific id");
        assertEquals(202, settings.resolveBlockId(chest, 0),
                "a metadata with no entry falls back to the block default");
        assertEquals(-1, settings.resolveBlockId(
                new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                        "minecraft", "furnace"), 0),
                "an unmapped block entity reads the no-id value");
    }

    @Test
    void theDriverSeatPublishesExactlyWhatWasPushed() {
        var previous = org.soutalab.facet.forge.terrain.FacetTerrainDriver.packBlockSettings();
        var settings = settings();
        try {
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackBlockSettings(settings);
            assertSame(settings,
                    org.soutalab.facet.forge.terrain.FacetTerrainDriver.packBlockSettings(),
                    "both brackets resolve against the seat the driver publishes");
            assertEquals(101, org.soutalab.facet.forge.terrain.FacetTerrainDriver
                    .packBlockSettings().resolveEntityId(
                            new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                                    "minecraft", "zombie")));
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackBlockSettings(null);
            assertEquals(null,
                    org.soutalab.facet.forge.terrain.FacetTerrainDriver.packBlockSettings(),
                    "no pack publishes no settings, so the brackets stand down");
        } finally {
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackBlockSettings(previous);
        }
    }
}
