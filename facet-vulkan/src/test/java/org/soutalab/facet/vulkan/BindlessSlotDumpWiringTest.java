package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bindless slot dump instrument's wiring, pinned by source reading in the house style
 * (see {@link BindlessArrayWiringTest}): the instrument exists to compare what a bindless
 * descriptor slot references against the owning mirror's current handles, and the parts
 * that make that comparison possible - the registry naming the image at registration, the
 * binding recording the write, the frame gate ticking the dump - only exist as connections
 * between classes a device-less test cannot execute together. Behaviour that CAN run
 * headless (the bookkeeping staying empty while disabled, the four-argument registration
 * behaving like the three-argument one) lives in {@code BindlessTextureBindingTest}.
 *
 * <p>Execution half: the instrument's read seats are driven directly - a binding
 * whose dump arrays were never allocated answers the disabled defaults the census
 * compares against, a wired binding answers the recorded handles per slot, and the
 * journal snapshot is isolated from later events. The registry/binding/frame-gate
 * connections stay source pins: they only exist between device-bound classes a
 * headless test cannot execute together, a code-shape contract per AGENTS.md.
 */
class BindlessSlotDumpWiringTest {

    private static final String REGISTRY =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java";
    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String BINDING =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/bindless/BindlessTextureBinding.java";
    private static final String TEXTURE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return direct;
    }

    /**
     * The registry must name the image behind the view when it feeds the array, or the
     * binding has nothing to compare the slot against - a view alone cannot be resolved
     * back to its image.
     */
    @Test
    void registryNamesTheImageWhenRegistering() throws IOException {
        String registry = read(REGISTRY);
        assertTrue(registry.contains(
                        "onTextureRegistered(glTextureId, texture.view(), texture.sampler(),"),
                "the registry registers with the four-argument form");
        assertTrue(registry.contains("texture.image())"),
                "the fourth argument is the texture's current image");
    }

    /**
     * Both halves of the instrument read the same gate property, so one flag arms the
     * bookkeeping and the census together; and the census compares the slot's recorded
     * handles against the mirror's current ones, which is the S1/S2 decision itself.
     */
    @Test
    void instrumentGateAndComparisonAreWired() throws IOException {
        String registry = read(REGISTRY);
        String binding = read(BINDING);
        assertTrue(binding.contains("facet.debug.bindlessSlotDump"),
                "the binding arms its bookkeeping on the dump property");
        assertTrue(registry.contains("facet.debug.bindlessSlotDump"),
                "the registry arms its census on the same property");
        assertTrue(registry.contains("binding.writtenImageAt(slot)"),
                "the census reads what the slot was written with");
        assertTrue(registry.contains("texture.facet$readLevelZero()"),
                "the census reads mirror content back");
        assertTrue(binding.contains("recordSlotWrite"),
                "the binding records every slot write while armed");
    }

    /** The dump only runs if the frame completion gate ticks it. */
    @Test
    void frameGateTicksTheDump() throws IOException {
        // E7: the completion gate is the frame seat's poll; it ticks the dump through the
        // adapter's registry door.
        String backend = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java");
        assertTrue(backend.contains("facet$maybeDumpBindlessSlots()"),
                "the backend ticks the slot dump from its completion gate");
    }

    /** The mirror readback the census uses is the texture's own level-0 readback. */
    @Test
    void textureExposesItsLevelZeroReadback() throws IOException {
        String texture = read(TEXTURE);
        assertTrue(texture.contains("facet$readLevelZero()"),
                "the texture exposes a level-0 readback for the census");
        assertTrue(texture.contains("return readMirrorLevel(0);"),
                "the readback is the existing mirror readback, not a second copy path");
    }

    @Test
    void disabledBindingAnswersTheCensusDefaults() throws Exception {
        org.soutalab.facet.vulkan.bindless.BindlessTextureBinding binding =
                TestInstances.allocate(
                        org.soutalab.facet.vulkan.bindless.BindlessTextureBinding.class);
        assertEquals(0L, binding.writtenImageAt(0),
                "no dump arrays allocated: every slot reads as never written");
        assertEquals(0L, binding.writtenViewAt(7));
        assertEquals(0L, binding.writtenSamplerAt(7));
        assertEquals(-1, binding.writtenGlIdAt(7),
                "the disabled GL-name answer is the unregistered sentinel");
        assertTrue(binding.slotJournal().isEmpty(),
                "the disabled journal is empty, not null");
        assertNull(org.soutalab.facet.vulkan.bindless.BindlessTextureBinding.create(
                        null, () -> 0L),
                "no context means no binding: the census seat stays absent, "
                        + "exactly the fallback the wiring pins assume");
    }

    @Test
    void wiredBindingAnswersRecordedHandlesPerSlot() throws Exception {
        org.soutalab.facet.vulkan.bindless.BindlessTextureBinding binding =
                TestInstances.allocate(
                        org.soutalab.facet.vulkan.bindless.BindlessTextureBinding.class);
        setField(binding, "writtenImages", new long[]{111L, 222L});
        setField(binding, "writtenViews", new long[]{333L, 444L});
        setField(binding, "writtenSamplers", new long[]{555L, 666L});
        setField(binding, "writtenGlIds", new int[]{42, -1});
        java.util.ArrayList<String> journal = new java.util.ArrayList<>(
                java.util.List.of("#0 register gl=42 slot=0"));
        setField(binding, "slotJournal", journal);
        assertEquals(111L, binding.writtenImageAt(0),
                "the census compares the slot's recorded image, slot by slot");
        assertEquals(222L, binding.writtenImageAt(1));
        assertEquals(444L, binding.writtenViewAt(1));
        assertEquals(555L, binding.writtenSamplerAt(0));
        assertEquals(42, binding.writtenGlIdAt(0));
        assertEquals(-1, binding.writtenGlIdAt(1),
                "a slot never written for a name keeps the sentinel");
        java.util.List<String> snapshot = binding.slotJournal();
        journal.add("#1 release gl=42");
        assertEquals(1, snapshot.size(),
                "the journal snapshot is a copy: later events cannot rewrite a dump "
                        + "already taken");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
