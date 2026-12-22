package org.soutalab.facet.forge.light;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #1752, group 3: the policy's parsing and category rules, executed
 * against the real parser. Entry forms are the ones the config documents:
 * {@code modid:item=level}, {@code modid:item@meta=level} for items and
 * {@code modid:entity=level} for entities.
 */
class DynamicLightPolicyTest {

    @Test
    void allEnabledReproducesThePreGroup3Gather() {
        DynamicLightPolicy policy = DynamicLightPolicy.allEnabled();
        for (DynamicLightPolicy.Category category : DynamicLightPolicy.Category.values()) {
            assertTrue(policy.isEnabled(category), category + " defaults on");
        }
        assertEquals(-1, policy.itemOverride("minecraft:torch", 0));
        assertEquals(-1, policy.entityOverride("minecraft:blaze"));
    }

    @Test
    void categoryTogglesAreIndependent() {
        DynamicLightPolicy policy = DynamicLightPolicy.of(
                true, false, true, false, true, List.of(), List.of());
        assertTrue(policy.isEnabled(DynamicLightPolicy.Category.OWN_HAND));
        assertFalse(policy.isEnabled(DynamicLightPolicy.Category.OTHER_PLAYERS));
        assertTrue(policy.isEnabled(DynamicLightPolicy.Category.DROPPED_ITEMS));
        assertFalse(policy.isEnabled(DynamicLightPolicy.Category.MOBS));
        assertTrue(policy.isEnabled(DynamicLightPolicy.Category.BURNING));
    }

    @Test
    void itemOverridesParseClampAndWinBySpecificity() {
        DynamicLightPolicy policy = DynamicLightPolicy.of(true, true, true, true, true,
                List.of("minecraft:glowstone_dust=9",
                        "minecraft:torch=0",
                        "examplemod:gem@3=12",
                        "examplemod:gem=7",
                        "examplemod:hot=99"),
                List.of());
        assertEquals(9, policy.itemOverride("minecraft:glowstone_dust", 0));
        assertEquals(0, policy.itemOverride("minecraft:torch", 0),
                "level 0 is a real override: it suppresses a built-in source");
        assertEquals(12, policy.itemOverride("examplemod:gem", 3),
                "the meta-specific entry wins over the item-wide one");
        assertEquals(7, policy.itemOverride("examplemod:gem", 0));
        assertEquals(7, policy.itemOverride("examplemod:gem", 5),
                "an unlisted meta falls back to the item-wide entry");
        assertEquals(15, policy.itemOverride("examplemod:hot", 0),
                "levels clamp to the vanilla 0..15 scale");
        assertEquals(-1, policy.itemOverride("minecraft:stone", 0));
    }

    @Test
    void entityOverridesParseAndAreCaseInsensitive() {
        DynamicLightPolicy policy = DynamicLightPolicy.of(true, true, true, true, true,
                List.of(), List.of("Minecraft:Blaze=14", "examplemod:wisp=-3"));
        assertEquals(14, policy.entityOverride("minecraft:blaze"));
        assertEquals(0, policy.entityOverride("examplemod:wisp"),
                "negative levels clamp to 0, which suppresses the entity as a source");
        assertEquals(-1, policy.entityOverride("minecraft:zombie"));
        assertEquals(-1, policy.entityOverride(null));
    }

    @Test
    void malformedEntriesAreIgnoredNotFatal() {
        DynamicLightPolicy policy = DynamicLightPolicy.of(true, true, true, true, true,
                List.of("", "noequals", "=5", "nocolon=5", "a:b=NaN", "a:b@x=5", "a:b=",
                        "minecraft:torch=11"),
                List.of("a:b@c=5", "minecraft:blaze=13"));
        assertEquals(11, policy.itemOverride("minecraft:torch", 0),
                "the one well-formed item entry survives its malformed neighbours");
        assertEquals(13, policy.entityOverride("minecraft:blaze"));
        assertEquals(-1, policy.entityOverride("a:b"),
                "an entity entry carrying a meta suffix is malformed and ignored");
    }

    @Test
    void aLaterEntryForTheSameKeyWins() {
        DynamicLightPolicy policy = DynamicLightPolicy.of(true, true, true, true, true,
                List.of("minecraft:torch=5", "minecraft:torch=12"), List.of());
        assertEquals(12, policy.itemOverride("minecraft:torch", 0));
    }

    @Test
    void overrideLookupsAllocateNothingPerGatherQuestion() {
        // The gather asks itemOverride for every carried stack and
        // entityOverride for every in-range entity, every frame. Building
        // the "key@meta" lookup string per question taxed that path even
        // with no overrides configured, which is the default.
        java.lang.management.ThreadMXBean threads = java.lang.management.ManagementFactory.getThreadMXBean();
        org.junit.jupiter.api.Assumptions.assumeTrue(threads instanceof com.sun.management.ThreadMXBean,
                "per-thread allocation accounting needs the com.sun.management bean");
        com.sun.management.ThreadMXBean accounting = (com.sun.management.ThreadMXBean) threads;
        org.junit.jupiter.api.Assumptions.assumeTrue(accounting.isThreadAllocatedMemorySupported()
                && accounting.isThreadAllocatedMemoryEnabled(), "per-thread allocation accounting is off");

        DynamicLightPolicy unconfigured = DynamicLightPolicy.allEnabled();
        DynamicLightPolicy configured = DynamicLightPolicy.of(true, true, true, true, true,
                List.of("examplemod:gem@3=12", "examplemod:gem=7"),
                List.of("minecraft:blaze=14"));
        long thread = Thread.currentThread().threadId();
        int questions = 100_000;
        long answers = 0;
        for (int i = 0; i < questions; i++) {
            answers += unconfigured.itemOverride("minecraft:torch", 0);
            answers += unconfigured.entityOverride("minecraft:zombie");
            answers += configured.itemOverride("examplemod:gem", 3);
            answers += configured.itemOverride("examplemod:gem", 5);
            answers += configured.entityOverride("minecraft:blaze");
        }
        long before = accounting.getThreadAllocatedBytes(thread);
        for (int i = 0; i < questions; i++) {
            answers += unconfigured.itemOverride("minecraft:torch", 0);
            answers += unconfigured.entityOverride("minecraft:zombie");
            answers += configured.itemOverride("examplemod:gem", 3);
            answers += configured.itemOverride("examplemod:gem", 5);
            answers += configured.entityOverride("minecraft:blaze");
        }
        long allocated = accounting.getThreadAllocatedBytes(thread) - before;

        assertEquals(2L * questions * (-1 - 1 + 12 + 7 + 14), answers,
                "the answers are the configured levels, allocation-free or not");
        // A per-question lookup string would cost at least 16 bytes per
        // question (1.6 MB here); the bound only leaves room for the
        // accounting calls themselves.
        assertTrue(allocated < 64 * 1024, "the lookups allocated " + allocated + " bytes over "
                + questions + " questions");
    }

    @Test
    void itemOverrideLookupIsCaseInsensitiveLikeEntityOverride() {
        DynamicLightPolicy policy = DynamicLightPolicy.of(
                true, true, true, true, true,
                java.util.List.of("Minecraft:Torch=0", "examplemod:gem@3=12"),
                java.util.List.of());
        assertEquals(0, policy.itemOverride("minecraft:torch", 0));
        assertEquals(0, policy.itemOverride("Minecraft:Torch", 0),
                "the documented case-insensitive names hold at lookup, not only at parse");
        assertEquals(12, policy.itemOverride("ExampleMod:Gem", 3),
                "the meta-specific entry is found under any case too");
        assertEquals(-1, policy.itemOverride(null, 0),
                "a null item key answers no override, like the entity seat");
    }

    @Test
    void tintedEncodingNeverCollidesWithTheOtherRecordKinds() {
        // Minecraft sources ride red exactly -1 and added coloured sources
        // ride red >= 0; the tinted encoding must stay clear of both, and the
        // shader's decode (-red - 2) must recover the channel.
        for (float red : new float[]{0.0f, 0.25f, 0.5f, 1.0f}) {
            float encoded = DynamicLightPolicy.encodeTintedRed(red);
            assertTrue(DynamicLightPolicy.isTintedRed(encoded), "encoded " + red + " reads as tinted");
            assertEquals(red, -encoded - 2.0f, 1.0E-6f, "the shader decode recovers the channel");
        }
        assertFalse(DynamicLightPolicy.isTintedRed(-1.0f), "the Minecraft-source marker is not tinted");
        assertFalse(DynamicLightPolicy.isTintedRed(0.5f), "an added coloured source is not tinted");
        assertEquals(15.0f, DynamicLightPolicy.tintedLevel(64.0f),
                "a tinted source's level caps at the vanilla scale");
        assertEquals(9.0f, DynamicLightPolicy.tintedLevel(9.0f));
        assertEquals(0.0f, DynamicLightPolicy.tintedLevel(-2.0f));
    }
}
