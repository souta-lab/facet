package org.soutalab.facet.impl.font;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Behavioral pin for DP-25: calling {@link FacetFontAtlas#active()} before Minecraft is initialised
 * must return {@code false} without throwing and must not permanently latch {@code buildFailed}.
 * <p>
 * Structural pin per AGENTS.md: the build() guard bodies cannot execute offline (they need a
 * live Minecraft), so the no-latch/no-invalidate shape of those guards stays source-form; the
 * retryability and registry preservation below execute directly.
 */
class FacetFontAtlasReadinessTest {

    @Test
    void activeBeforeMinecraftReadyDoesNotLatchBuildFailed() throws Exception {
        Field buildFailedField = FacetFontAtlas.class.getDeclaredField("buildFailed");
        buildFailedField.setAccessible(true);

        assertFalse(FacetFontAtlas.active(),
                "active() returns false when Minecraft is absent");
        assertFalse(buildFailedField.getBoolean(null),
                "transient unready build must not latch buildFailed");
        assertFalse(FacetFontAtlas.active(),
                "repeated active() calls while unready remain retryable without throwing");
        assertFalse(buildFailedField.getBoolean(null),
                "buildFailed remains false across repeated unready calls");
    }

    @Test
    void unreadyActivePreservesExistingRegistry() {
        org.soutalab.facet.vulkan.FontAtlasRemap remap =
                new org.soutalab.facet.vulkan.FontAtlasRemap(4242, 0.5F, 0.25F, 0.5F, 0.75F);
        org.soutalab.facet.vulkan.FontAtlasRegistry.setCurrentAtlas(4242);
        org.soutalab.facet.vulkan.FontAtlasRegistry.register(777, remap);
        try {
            assertFalse(FacetFontAtlas.active(),
                    "active() returns false when Minecraft is absent");
            assertSame(remap, org.soutalab.facet.vulkan.FontAtlasRegistry.remapFor(777),
                    "an unready build attempt must not invalidate existing registrations");
            assertFalse(FacetFontAtlas.active(), "repeated unready calls stay retryable");
            assertSame(remap, org.soutalab.facet.vulkan.FontAtlasRegistry.remapFor(777),
                    "registrations survive repeated unready calls");
        } finally {
            org.soutalab.facet.vulkan.FontAtlasRegistry.invalidate();
        }
    }

    @Test
    void buildGuardsDoNotLatchOrInvalidateRegistry() throws Exception {
        java.nio.file.Path direct = java.nio.file.Paths.get(
                "forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java");
        java.nio.file.Path path = java.nio.file.Files.exists(direct) ? direct
                : java.nio.file.Paths.get("../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java");
        String src = java.nio.file.Files.readString(path).replace("\r\n", "\n");
        int start = src.indexOf("private static void build() {");
        int end = src.indexOf("private static void registerAtlasRemaps() {", start);
        org.junit.jupiter.api.Assertions.assertTrue(start >= 0 && end > start, "build() located");
        String body = src.substring(start, end);
        assertFalse(body.contains("buildFailed = true"),
                "unready guards in build() must not latch buildFailed");
        assertFalse(body.contains("FontAtlasRegistry.invalidate()"),
                "unready guards in build() must not invalidate FontAtlasRegistry");
    }
}
