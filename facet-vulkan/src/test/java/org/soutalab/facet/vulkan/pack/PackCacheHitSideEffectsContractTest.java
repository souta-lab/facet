package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The K-12 / K-13 contract (bug-scout sweep 6, item 0344): the U-2
 * descriptor-resolution cache in {@code bindSet} skips
 * {@code resolveWrites} on a stamp hit, and the skipped resolution carried
 * two side effects that must survive the skip.
 *
 * <p>K-12: {@code resolveMaterialWrites} reads the ambient
 * {@code resolvingProgramKey} at the {@code imageWriteInto} sampler LOD
 * seat but never set it. Before U-2, the {@code bindSet} ahead of the
 * material seat always re-ran {@code resolveWrites} for the same program,
 * so the ambient key was always its own; a cache hit breaks that ordering
 * and the material seat could read a different program's mip table. The
 * seat is not reached from material resolution today (the material split
 * is atlas-only and atlas spellings name no attachment), but that is an
 * invariant of the split, not of the seat - so the material seat sets its
 * own key, in the manner of the K-7 / K-11 hardening.
 *
 * <p>K-13: the fallback census counted one fall per resolution. A cache
 * hit skipped the resolution and with it every {@code noteImageFallback}
 * of the frame set, so the census undercounted exactly when the cache
 * worked. The resolution's notes are now stored beside its snapshot and
 * replayed on a hit, restoring the per-resolution counting.
 * <p>
 * Conversion (#451): the census the replay feeds is executed directly - replaying a
 * resolution's stored notes counts each fall again, split by reason, with the first
 * falling frame sticky - while the executor seats that need a live device remain
 * documented structural pins.
 */
class PackCacheHitSideEffectsContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String EXECUTOR = ROOT + "pack/PackFrameExecutor.java";

    @Test
    @DisplayName("K-12: material resolution sets its own resolving program key")
    void materialResolutionSetsItsOwnKey() throws IOException {
        String body = methodBody(read(EXECUTOR),
                "private List<PackDescriptorManager.Write> resolveMaterialWrites(");
        assertTrue(body.contains("resolvingProgramKey = programKey;"),
                "resolveMaterialWrites names its own program at the LOD seat");
    }

    @Test
    @DisplayName("K-12: frame-set resolution still sets the resolving program key")
    void frameResolutionSetsItsOwnKey() throws IOException {
        String body = methodBody(read(EXECUTOR),
                "private List<PackDescriptorManager.Write> resolveWrites(");
        assertTrue(body.contains("resolvingProgramKey = programKey;"),
                "resolveWrites names its own program at the LOD seat");
    }

    @Test
    @DisplayName("K-13: frame-set resolution captures its fallback notes")
    void frameResolutionCapturesFallbackNotes() throws IOException {
        String body = methodBody(read(EXECUTOR),
                "private List<PackDescriptorManager.Write> resolveWrites(");
        assertTrue(body.contains("fallbackCaptureScratch.clear();")
                        && body.contains("capturingFallbacks = true;"),
                "resolveWrites arms a fresh fallback-note capture");
        String note = methodBody(read(EXECUTOR), "private void noteImageFallback(");
        assertTrue(note.contains("fallbackCaptureScratch.add(reason);"),
                "a noted fall is also captured while the capture is armed");
    }

    @Test
    @DisplayName("K-13: material resolution never feeds the frame-set capture")
    void materialResolutionDisarmsCapture() throws IOException {
        String body = methodBody(read(EXECUTOR),
                "private List<PackDescriptorManager.Write> resolveMaterialWrites(");
        assertTrue(body.contains("capturingFallbacks = false;"),
                "material notes are live per call and must not be replayed");
    }

    @Test
    @DisplayName("K-13: bindSet stores the notes beside the snapshot and replays them on a hit")
    void bindSetStoresAndReplaysNotes() throws IOException {
        String body = methodBody(read(EXECUTOR), "private void bindSet(");
        assertTrue(body.contains("info.fallbackNotesBySlotSlice[flag]"),
                "bindSet keeps the resolution's notes per (slot, slice)");
        int hit = body.indexOf("info.resolvedStampBySlotSlice[flag] == stamp");
        int replay = body.indexOf("PackTextures.noteFallback(reason, currentFrameId);", hit);
        int resolve = body.indexOf("resolveWrites(programKey, slot, env, slice)");
        assertTrue(hit >= 0 && replay > hit && resolve > replay,
                "the cache-hit branch replays the stored notes before returning");
    }

    @Test
    @DisplayName("K-13 executed: replaying stored notes counts each fall again, by reason")
    void replayedNotesCountPerResolution() {
        long totalBefore = PackTextures.fallbackTotal();
        long nullBefore = PackTextures.fallbackNullSupply();
        long unresolvedBefore = PackTextures.fallbackNameUnresolved();
        long otherBefore = PackTextures.fallbackOther();
        long firstFrameBefore = PackTextures.fallbackFirstFrame();

        // One resolution's captured notes, then the cache-hit replay of the same notes:
        // per-resolution counting means the second pass counts exactly as the first.
        PackTextures.FallbackReason[] notes = {
                PackTextures.FallbackReason.NULL_SUPPLY,
                PackTextures.FallbackReason.NAME_UNRESOLVED,
                PackTextures.FallbackReason.NAME_UNRESOLVED,
                PackTextures.FallbackReason.OTHER};
        for (PackTextures.FallbackReason reason : notes) {
            PackTextures.noteFallback(reason, 4242L);
        }
        for (PackTextures.FallbackReason reason : notes) {
            PackTextures.noteFallback(reason, 4243L);
        }

        assertEquals(totalBefore + 8, PackTextures.fallbackTotal(),
                "the replay restores the falls the cache hit would have skipped");
        assertEquals(nullBefore + 2, PackTextures.fallbackNullSupply());
        assertEquals(unresolvedBefore + 4, PackTextures.fallbackNameUnresolved());
        assertEquals(otherBefore + 2, PackTextures.fallbackOther());
        if (firstFrameBefore < 0L) {
            assertEquals(4242L, PackTextures.fallbackFirstFrame(),
                    "the first falling frame is recorded once and stays");
        } else {
            assertEquals(firstFrameBefore, PackTextures.fallbackFirstFrame(),
                    "later falls never move the first falling frame");
        }
    }

    // ------------------------------------------------------------ source helpers

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** The body of one method: from its signature to the method-closing brace line after it. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "the method exists: " + signature);
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, "the method body closes: " + signature);
        return source.substring(start, end);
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
        Path fromNested = Paths.get("../..").resolve(repoRelative);
        if (Files.exists(fromNested)) {
            return fromNested;
        }
        return direct;
    }
}
