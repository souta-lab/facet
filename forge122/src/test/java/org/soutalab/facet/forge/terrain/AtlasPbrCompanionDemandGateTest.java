package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.texture.AtlasPbrCompanionSource;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-351: verifies that PBR companion composition is deferred when no shader pack is
 * active at atlas stitch time, and materializes on demand when a pack activates.
 */
class AtlasPbrCompanionDemandGateTest {

    @AfterEach
    void tearDown() {
        AtlasPbrCompanionSource.clear();
    }

    @Test
    void defersCompositionWhenPackInactiveAndMaterializesOnDemand() {
        AtomicInteger loads = new AtomicInteger();
        AtlasPbrCompanionComposer.CompanionSource source = (iconName, type, width, height) -> {
            loads.incrementAndGet();
            int[] pixels = new int[width * height];
            java.util.Arrays.fill(pixels, 0xFFFF8080);
            return pixels;
        };
        List<AtlasPbrCompanionComposer.SpriteRect> sprites = List.of(
                new AtlasPbrCompanionComposer.SpriteRect("minecraft:blocks/stone", 0, 0, 16, 16));

        AtlasPbrCompanionComposer.composeOrDeferRects(
                42, sprites, source, 16, 16, 0, 512L * 1024 * 1024, false);

        assertEquals(0, loads.get(),
                "pack-OFF stitch must not decode any PBR companion textures");
        assertTrue(AtlasPbrCompanionSource.hasDeferredComposer(),
                "deferred composer must be registered for later pack activation");
        AtlasPbrCompanionSource.Companions initial = AtlasPbrCompanionSource.current();
        assertNotNull(initial);
        assertFalse(initial.hasNormals());
        assertFalse(initial.hasSpecular());

        AtlasPbrCompanionSource.materializeIfDeferred();

        assertFalse(AtlasPbrCompanionSource.hasDeferredComposer(),
                "one-shot deferred composer clears after materialization");
        assertEquals(2, loads.get(),
                "materialization decodes normal + specular companions on demand");
        AtlasPbrCompanionSource.Companions materialized = AtlasPbrCompanionSource.current();
        assertNotNull(materialized);
        assertTrue(materialized.hasNormals());
        assertTrue(materialized.hasSpecular());
    }
}
