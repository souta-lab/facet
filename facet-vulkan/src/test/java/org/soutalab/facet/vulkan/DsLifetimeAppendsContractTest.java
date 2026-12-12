package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Pins the DS-audit lifetime appends L-1 / L-2 / L-4, which the bundle they were appended to
 * never picked up (overall audit #38, finding 高2).
 * <p>
 * L-1: the retire queue drains production entries per device ({@code flushFor} /
 * {@code dropFor(device)}); an entry queued without a device tag matches no device, so it is
 * never drained and never dropped - it sits in the static queue for the process's life, and the
 * semaphore it was meant to destroy leaks with it. The two semaphore retire sites in
 * {@code GllessFrameTarget} were the only production callers still using the untagged form.
 * <p>
 * L-2: the converter's uniform sets were overwritten without a free when a program's block size
 * changed, and the pools they came from were created without the free-set bit, so no free could
 * ever be legal against them; {@code destroyProgram} did not touch the sets either. The pools
 * therefore grew monotonically for as long as programs changed shape or were destroyed.
 * <p>
 * L-4: {@code VulkanContext.delete()} destroyed the staging backings (and the bindless binding
 * and shared quad index buffer) unconditionally while the upload ring beside them was gated on
 * the post-flush drain confirmation - beside a comment claiming an idle confirmation that only
 * that gate establishes. Queued submissions read the staging bytes, so the staging destroys are
 * the same use-after-free family the ring gate exists to prevent.
 * <p>
 * These are contract tests over the source seats, not evidence about rendering: the native
 * behaviour is exercised by the fixture legs, registered separately.
 * <p>
 * Execution half (issue #451): the retire queue's device-tag discipline - the mechanism L-1
 * depends on - is driven directly below. The remaining source pins are structural seats per
 * AGENTS.md: which production call sites carry the tag, the pool free-set bit, and the
 * teardown gate/order are device-bound shapes no headless run can observe.
 */
class DsLifetimeAppendsContractTest {

    // -- L-1 ------------------------------------------------------------------

    @Test
    void gllessFrameTargetTagsEveryRetireWithItsDevice() throws IOException {
        String source = Files.readString(findMain("GllessFrameTarget.java"));
        assertFalse(source.contains("VulkanRetireQueue.retire(()"),
                "no retire call in GllessFrameTarget may use the untagged form: an untagged entry"
                        + " matches no device, so no production drain ever runs it");
        assertFalse(source.contains("VulkanRetireQueue.retire(new Runnable"),
                "the anonymous-Runnable untagged form is the same leak in another spelling");
        int tagged = countOccurrences(source, "VulkanRetireQueue.retire(device.address(),");
        assertTrue(tagged >= 2,
                "both semaphore retire sites (pool replacement and failed-acquire replacement)"
                        + " carry the device tag, like every other production caller");
    }

    // -- L-2 ------------------------------------------------------------------

    @Test
    void uniformPoolsCarryTheFreeSetBit() throws IOException {
        String sink = Files.readString(findMain("VulkanDirectGlSink.java"));
        String pool = region(sink, "private void ensureDescriptorPool", "private long currentDescriptorPool");
        assertTrue(pool.contains("VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT"),
                "the uniform pools are created freeable, the sampler and program-set pools' form;"
                        + " without the bit vkFreeDescriptorSets is invalid against them");
    }

    @Test
    void aReplacedUniformSetIsRetiredForFreeing() throws IOException {
        String sink = Files.readString(findMain("VulkanDirectGlSink.java"));
        assertTrue(sink.contains("record UniformSet(long handle, int bytes, long pool)"),
                "a uniform set remembers its pool, the handle the free needs");
        String snapshot = region(sink, "private UniformDraw snapshotUniforms", "static long writeUniformSnapshot");
        assertTrue(snapshot.contains("retireUniformSet(replaced)"),
                "when a size change replaces a slot's set, the replaced set is handed back");
        String helper = region(sink, "private void retireUniformSet", "static long writeUniformSnapshot");
        assertTrue(helper.contains("facet$retireCleanup"),
                "the free is completion-gated through the retire cleanup, the sampler/program-set"
                        + " discipline: a recorded frame may still name the set");
        assertTrue(helper.contains("vkFreeDescriptorSets"),
                "the cleanup actually frees the set into its pool");
        assertTrue(helper.contains("descriptorPools.contains(set.pool())"),
                "a set whose pool the teardown already destroyed is skipped, not freed against a"
                        + " dead pool");
    }

    @Test
    void destroyProgramRetiresTheProgramsUniformSets() throws IOException {
        String sink = Files.readString(findMain("VulkanDirectGlSink.java"));
        String destroy = region(sink, "public void destroyProgram", "public ShaderOps shaderOps()");
        assertTrue(destroy.contains("retireUniformSet(set)"),
                "destroying a program hands every slot's uniform set back; the modules and the"
                        + " compute pipeline beside it were already destroyed here");
    }

    // -- L-4 ------------------------------------------------------------------

    @Test
    void teardownDestroysTheStagingGroupOnlyBehindTheDrainGate() throws IOException {
        String context = Files.readString(findMain("VulkanContext.java"));
        String body = deleteBody(context);
        int gate = body.lastIndexOf("if (ringDrained) {");
        assertTrue(gate >= 0, "delete keeps a ringDrained gate for the post-flush group");
        String gated = body.substring(gate);
        assertEquals(1, countOccurrences(body, "destroyStaging();"),
                "the staging backing is destroyed at exactly one seat in delete");
        assertEquals(1, countOccurrences(body, "destroyTextureStagingBacking();"),
                "the texture staging backing is destroyed at exactly one seat in delete");
        assertTrue(gated.contains("this.bindlessBinding.delete();"),
                "the bindless binding dies behind the gate");
        assertTrue(gated.contains("this.sharedQuadIndexBuffer.delete();"),
                "the shared quad index buffer dies behind the gate");
        assertTrue(gated.contains("destroyStaging();"),
                "the staging backing dies behind the gate, beside the ring it shares readers with");
        assertTrue(gated.contains("destroyTextureStagingBacking();"),
                "the texture staging backing dies behind the gate");
        assertTrue(gated.contains("destroyUploadRing();"),
                "the upload ring stays behind the same gate");
        int bindless = gated.indexOf("this.bindlessBinding.delete();");
        int quad = gated.indexOf("this.sharedQuadIndexBuffer.delete();");
        int staging = gated.indexOf("destroyStaging();");
        int ring = gated.indexOf("destroyUploadRing();");
        assertTrue(bindless < quad && quad < staging && staging < ring,
                "the fixed order inside the gate is unchanged: bindless, quad index, staging, ring");
    }


    // -- execution: the retire queue's device-tag discipline (L-1 mechanism) ----

    @Test
    void aTaggedEntryDrainsOnlyForItsOwnDevice() {
        long device = 0xD51_0001L;
        long other = 0xD51_0002L;
        AtomicInteger ran = new AtomicInteger();
        VulkanRetireQueue.retire(device, ran::incrementAndGet);
        assertEquals(1, VulkanRetireQueue.pendingFor(device));
        assertEquals(0, VulkanRetireQueue.flushFor(other),
                "another device's drain must not run this entry");
        assertEquals(0, ran.get());
        assertEquals(1, VulkanRetireQueue.flushFor(device));
        assertEquals(1, ran.get());
        assertEquals(0, VulkanRetireQueue.pendingFor(device));
    }

    @Test
    void anUntaggedEntryMatchesNoRealDevice() {
        long device = 0xD51_0003L;
        AtomicInteger ran = new AtomicInteger();
        VulkanRetireQueue.retire(ran::incrementAndGet);
        try {
            assertEquals(0, VulkanRetireQueue.flushFor(device),
                    "the L-1 leak in miniature: no production drain runs an untagged entry");
            assertEquals(0, VulkanRetireQueue.dropFor(device),
                    "nor does a real device's drop remove it");
            assertEquals(0, ran.get());
        } finally {
            VulkanRetireQueue.flushFor(0L);
        }
        assertEquals(1, ran.get(), "only the unscoped/zero drain ever reaches it");
    }

    @Test
    void dropForCountsAndDiscardsOnlyItsOwnDevice() {
        long device = 0xD51_0004L;
        long other = 0xD51_0005L;
        AtomicInteger ran = new AtomicInteger();
        VulkanRetireQueue.retire(device, ran::incrementAndGet);
        VulkanRetireQueue.retire(other, ran::incrementAndGet);
        VulkanRetireQueue.retire(device, ran::incrementAndGet);
        assertEquals(2, VulkanRetireQueue.dropFor(device));
        assertEquals(0, ran.get(), "dropped entries are counted, never performed");
        assertEquals(0, VulkanRetireQueue.pendingFor(device));
        assertEquals(1, VulkanRetireQueue.flushFor(other),
                "the surviving device's entry is untouched by the drop");
        assertEquals(1, ran.get());
    }

    @Test
    void aDrainRunsItsEntriesInQueueOrderAndSurvivesAFailure() {
        long device = 0xD51_0006L;
        List<String> order = new ArrayList<String>();
        VulkanRetireQueue.retire(device, () -> order.add("first"));
        VulkanRetireQueue.retire(device, () -> {
            throw new IllegalStateException("destroy failed");
        });
        VulkanRetireQueue.retire(device, () -> order.add("third"));
        assertEquals(3, VulkanRetireQueue.flushFor(device),
                "a failing destroyer is leaked, not fatal to the batch");
        assertEquals(List.of("first", "third"), order);
    }

    // -- helpers ---------------------------------------------------------------

    private static String deleteBody(String context) {
        int entry = context.indexOf("    public void delete() {");
        assertTrue(entry >= 0, "VulkanContext.delete is declared");
        // The call, not the word: an earlier comment in delete names vkDestroyDevice in prose.
        int end = context.indexOf("vkDestroyDevice(this.device, null);", entry);
        assertTrue(end > entry, "delete destroys the device");
        return context.substring(entry, end);
    }

    private static String region(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        assertTrue(start >= 0, "seat present: " + startMarker);
        int end = source.indexOf(endMarker, start);
        assertTrue(end > start, "seat end present: " + endMarker);
        return source.substring(start, end);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static Path findMain(String name) throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 4 && dir != null; depth++) {
            Path candidate = dir.resolve("src/main/java/org/soutalab/facet/vulkan").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            candidate = dir.resolve("facet-vulkan/src/main/java/org/soutalab/facet/vulkan").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IOException("source not found from " + System.getProperty("user.dir") + ": " + name);
    }
}
