package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hardening 3: bindless re-registration is a property of mirror recreation, not of the
 * seats that trigger it. The hook dispatch is executed here on a device-free mirror;
 * the recreation seats themselves need a live device, so their calling the hook - and
 * the registry filing every entry through the one door that installs it - is pinned
 * as a structural fact (the code shape itself is the contract for those device-bound
 * seats, per AGENTS.md). The slot rewrite the hook drives is executed in
 * {@code BindlessTextureBindingTest.reregistrationRewritesTheSameSlotWithTheNewImage}.
 */
class BindlessRecreateRegistrationTest {

    private static final String TEXTURE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java";
    private static final String REGISTRY =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java";

    private static String read(String repoRelative) throws IOException {
        Path here = Paths.get("").toAbsolutePath();
        for (Path at = here; at != null; at = at.getParent()) {
            Path candidate = at.resolve(repoRelative);
            if (Files.exists(candidate)) {
                return Files.readString(candidate).replace("\r\n", "\n");
            }
        }
        throw new IOException("not found from " + here + ": " + repoRelative);
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    /** The dispatch itself: no hook is a no-op, an installed hook runs, a replaced hook replaces. */
    @Test
    void handleReplacementHookDispatchesToTheInstalledOwner() {
        VulkanGlTexture texture = VulkanGlTexture.uncreatedForTest();
        texture.facet$noteHandlesChanged();
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        texture.facet$setHandlesChangedHook(first::incrementAndGet);
        texture.facet$noteHandlesChanged();
        texture.facet$noteHandlesChanged();
        assertEquals(2, first.get(), "each handle replacement reaches the owner");
        // Adoption under a new name re-files the mirror and replaces the hook: the old
        // name's owner must hear nothing more.
        texture.facet$setHandlesChangedHook(second::incrementAndGet);
        texture.facet$noteHandlesChanged();
        assertEquals(2, first.get(), "the replaced hook is not called again");
        assertEquals(1, second.get(), "the new hook is the one called");
    }

    /**
     * Every seat that replaces the view or sampler fires the hook: the image recreation
     * (resize, re-upload at a new extent, materialize) and the three sampler rebuilds
     * (record confirmation, reach raise, reach lowering). These are exactly the seats
     * that bump the generation, so the counts move together.
     */
    @Test
    void everyHandleReplacementSeatFiresTheHook() throws IOException {
        String texture = read(TEXTURE);
        assertEquals(4, occurrences(texture, "facet$noteHandlesChanged();"),
                "image recreation plus the three sampler rebuilds fire the hook");
        assertEquals(4, occurrences(texture, "this.generation++;"),
                "the generation bumps at the same four handle-replacement seats");
        int create = texture.indexOf("private void createImageResources(");
        int createSampler = texture.indexOf("private void createSampler()", create);
        assertTrue(create >= 0 && createSampler > create
                        && texture.substring(create, createSampler).contains("facet$noteHandlesChanged();"),
                "the hook fires inside createImageResources, before recreation returns");
    }

    /**
     * The registry files every entry through the one door that installs the hook and
     * registers, and no upload seat re-registers after the fact any more: recreation
     * has already rewritten the slot by the time an upload returns.
     */
    @Test
    void registryFilesEveryEntryThroughTheHookInstallingDoor() throws IOException {
        String registry = read(REGISTRY);
        assertEquals(1, occurrences(registry, "new Entry("),
                "entries are constructed only inside facet$installEntry");
        assertEquals(1, occurrences(registry, "this.entries.put("),
                "entries are filed only inside facet$installEntry");
        assertEquals(7, occurrences(registry, "facet$installEntry("),
                "the door's definition plus its six creation/adoption/materialize seats");
        assertEquals(4, occurrences(registry, "facet$bindlessRegister("),
                "the definition plus registration at install, from the hook, and from the refresh check only");
        int install = registry.indexOf("private Entry facet$installEntry(");
        assertTrue(install >= 0
                        && registry.substring(install, install + 900)
                                .contains("current.texture == texture"),
                "the hook refuses to write for a superseded or retired mirror");
    }
}
