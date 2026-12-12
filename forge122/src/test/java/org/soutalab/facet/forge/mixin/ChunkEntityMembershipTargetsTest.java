package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the SRG targets of {@code ChunkEntityMembershipMixin}'s injections to the membership boundary
 * its design states, read from the compiled class bytes the way Mixin reads them.
 *
 * <p>The boundary is a list of SRG names, and a wrong name fails silently: the handler attaches to a
 * different method and the cache keeps working through whatever coverage remains. That is exactly
 * what shipped until 2026-11-22 - the list named {@code func_76631_c} where {@code removeEntity} was
 * meant. {@code func_76631_c} is {@code Chunk.onLoad}; {@code removeEntity} is {@code func_76622_b}
 * (mcp_stable/39 methods.csv). The mislabel was masked because {@code removeEntity} delegates to
 * {@code removeEntityAtIndex} ({@code func_76608_a}, which was hooked) and because the accidental
 * {@code onLoad} hook covered the load boundary the design also wants. The names below are the
 * intended set: addEntity, removeEntity, removeEntityAtIndex, onLoad (load boundary), onUnload.
 *
 * <p>Structural-pin label (AGENTS.md, issue #451): the SRG target list is a patch/route
 * table - its shape is the contract - so it is pinned from the compiled class bytes, and
 * the handler binding is resolved by reflection annotation below. The cache seats that run
 * without a live {@code Chunk} are executed directly; the membership recompute itself is
 * game-bound (it casts to {@code Chunk} and walks its entity lists).
 * <p>The class file is parsed directly, with no ASM, for the same reason as
 * {@link MixinUniqueVisibilityTest}: the test classpath's ASM 5.2 cannot read this project's
 * class files.
 */
class ChunkEntityMembershipTargetsTest {

    private static final String MIXIN_RESOURCE =
            "/org/soutalab/facet/forge/mixin/core/terrain/ChunkEntityMembershipMixin.class";

    private static final Set<String> EXPECTED_TARGETS = Set.of(
            "func_76612_a", // Chunk.addEntity
            "func_76622_b", // Chunk.removeEntity
            "func_76608_a", // Chunk.removeEntityAtIndex
            "func_76631_c", // Chunk.onLoad (load boundary)
            "func_76623_d"  // Chunk.onUnload
    );

    @Test
    void membershipMixinHooksExactlyTheStatedBoundary() throws Exception {
        Set<String> found = new TreeSet<>();
        for (String utf8 : constantPoolUtf8(readMixinBytes())) {
            if (utf8.matches("func_\\d+_[a-z]")) {
                found.add(utf8);
            }
        }
        assertEquals(new TreeSet<>(EXPECTED_TARGETS), found,
                "ChunkEntityMembershipMixin's SRG targets drifted from the stated membership boundary");
    }

    private static byte[] readMixinBytes() throws IOException {
        try (InputStream in = ChunkEntityMembershipTargetsTest.class.getResourceAsStream(MIXIN_RESOURCE)) {
            assertNotNull(in, "compiled mixin class not on the test classpath: " + MIXIN_RESOURCE);
            return in.readAllBytes();
        }
    }

    /** Every CONSTANT_Utf8 entry of the class file's constant pool, in order. */
    private static Set<String> constantPoolUtf8(byte[] bytes) throws IOException {
        Set<String> out = new HashSet<>();
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(bytes));
        try {
            in.readInt(); // magic
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int count = in.readUnsignedShort();
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> out.add(in.readUTF());
                    case 3, 4 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        i++; // long/double take two slots
                    }
                    case 7, 8, 16, 19, 20 -> in.skipBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 15 -> in.skipBytes(3);
                    default -> throw new IOException("unknown constant pool tag " + tag);
                }
            }
        } catch (EOFException e) {
            throw new IOException("truncated class file", e);
        }
        return out;
    }

    // ---- Execution tests (issue #451) ----

    @Test
    void handlersBindExactlyTheStatedBoundaryAtReturn() throws Exception {
        Class<?> mixin = Class.forName(
                "org.soutalab.facet.forge.mixin.core.terrain.ChunkEntityMembershipMixin",
                false, getClass().getClassLoader());
        assertTrue(java.lang.reflect.Modifier.isAbstract(mixin.getModifiers()),
                "the mixin stays abstract: Mixin merges it into Chunk, nothing instantiates it");
        java.util.Map<String, java.util.Set<String>> byHandler = new java.util.TreeMap<>();
        for (java.lang.reflect.Method method : mixin.getDeclaredMethods()) {
            org.spongepowered.asm.mixin.injection.Inject inject =
                    method.getAnnotation(org.spongepowered.asm.mixin.injection.Inject.class);
            if (inject == null) {
                continue;
            }
            assertEquals(1, inject.at().length, method.getName() + " carries one injection point");
            assertEquals("RETURN", inject.at()[0].value(),
                    method.getName() + " runs after the membership change, never before it");
            assertFalse(inject.cancellable(),
                    method.getName() + " observes membership; it must not cancel the original");
            byHandler.put(method.getName(),
                    new TreeSet<>(java.util.Arrays.asList(inject.method())));
        }
        assertEquals(Set.of("facet$entityMembershipChanged", "facet$entityMembershipUnloaded"),
                byHandler.keySet(), "exactly two membership handlers");
        assertEquals(new TreeSet<>(Set.of("func_76612_a", "func_76622_b", "func_76608_a", "func_76631_c")),
                byHandler.get("facet$entityMembershipChanged"),
                "add/remove/removeAtIndex/onLoad share the recompute handler");
        assertEquals(Set.of("func_76623_d"), byHandler.get("facet$entityMembershipUnloaded"),
                "onUnload leaves the index unconditionally, through its own handler");
        java.util.Set<String> all = new TreeSet<>();
        byHandler.values().forEach(all::addAll);
        assertEquals(new TreeSet<>(EXPECTED_TARGETS), all,
                "the annotation binding and the bytecode census name the same boundary");
    }

    @Test
    void gatheredCacheSeatsAnswerFromTheCacheWhenValid() throws Exception {
        // A bare subclass instance: the cache-valid branch and the count seat never cast
        // to Chunk, so they execute device-free; the rebuild branch is the game-bound seat.
        org.soutalab.facet.forge.mixin.core.terrain.ChunkEntityMembershipMixin cache =
                new org.soutalab.facet.forge.mixin.core.terrain.ChunkEntityMembershipMixin() { };
        assertEquals(0, cache.facet$gatheredCount(),
                "a fresh cache has gathered nothing");
        net.minecraft.entity.Entity[] held = new net.minecraft.entity.Entity[4];
        java.lang.reflect.Field entities = cache.getClass().getSuperclass()
                .getDeclaredField("facet$cachedEntities");
        entities.setAccessible(true);
        entities.set(cache, held);
        java.lang.reflect.Field count = cache.getClass().getSuperclass()
                .getDeclaredField("facet$cachedCount");
        count.setAccessible(true);
        count.setInt(cache, 2);
        java.lang.reflect.Field valid = cache.getClass().getSuperclass()
                .getDeclaredField("facet$cacheValid");
        valid.setAccessible(true);
        valid.setBoolean(cache, true);
        assertSame(held, cache.facet$gatheredEntities(),
                "a valid cache answers the held array itself, no rebuild walk");
        assertEquals(2, cache.facet$gatheredCount(),
                "the count seat reports the gathered prefix length");
    }
}
