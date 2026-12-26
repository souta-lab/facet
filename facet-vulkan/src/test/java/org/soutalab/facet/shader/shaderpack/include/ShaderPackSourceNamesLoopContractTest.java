package org.soutalab.facet.shader.shaderpack.include;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.common.collect.ImmutableList;

/**
 * Perf seat 337 under #1822: {@code findPresentSources} wrapped each
 * program directory listing in a {@code Files.list} stream at pack
 * load, only to fill a name set probed with {@code contains}. Walking
 * the directory entries directly fills the same set (entry names in
 * one directory are unique); candidate order, extension-spelling
 * preference, and the unreadable-entry skip are unchanged.
 */
class ShaderPackSourceNamesLoopContractTest {

    @TempDir
    Path root;

    private List<String> present(ImmutableList<String> candidates) throws IOException {
        ImmutableList.Builder<AbsolutePackPath> starts = ImmutableList.builder();
        boolean any = ShaderPackSourceNames.findPresentSources(starts, root,
                AbsolutePackPath.fromAbsolutePath("/shaders"), candidates);
        List<String> names = new ArrayList<>();
        for (AbsolutePackPath start : starts.build()) {
            names.add(start.getPathString());
        }
        assertEquals(!names.isEmpty(), any);
        return names;
    }

    @Test
    void findsPresentSourcesInCandidateOrder() throws IOException {
        Path dir = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(dir.resolve("composite.fsh"), "");
        Files.writeString(dir.resolve("final.vsh"), "");
        Files.writeString(dir.resolve("unrelated.txt"), "");
        assertEquals(List.of("/shaders/final.vsh", "/shaders/composite.fsh"),
                present(ImmutableList.of("final.vsh", "shadow.fsh", "composite.fsh")));
    }

    @Test
    void extensionSpellingPreferenceUnchanged() throws IOException {
        Path dir = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(dir.resolve("composite.FSH"), "");
        Files.writeString(dir.resolve("final.Fsh"), "");
        assertEquals(List.of("/shaders/composite.FSH", "/shaders/final.Fsh"),
                present(ImmutableList.of("composite.fsh", "final.fsh")));
        Files.writeString(dir.resolve("composite.fsh"), "");
        // A case-insensitive file system (Windows) holds only one of
        // composite.FSH/composite.fsh, so the both-spellings preference
        // is only assertable where the listing shows both; elsewhere
        // the single surviving spelling is the one entry returned.
        Set<String> listing;
        try (Stream<Path> stream = Files.list(dir)) {
            listing = stream.map(path -> path.getFileName().toString())
                    .collect(Collectors.toSet());
        }
        if (listing.contains("composite.FSH") && listing.contains("composite.fsh")) {
            assertEquals(List.of("/shaders/composite.fsh", "/shaders/final.Fsh"),
                    present(ImmutableList.of("composite.fsh", "final.fsh")));
        } else {
            List<String> found = present(ImmutableList.of("composite.fsh", "final.fsh"));
            assertEquals(2, found.size());
            assertTrue(found.get(0).equals("/shaders/composite.fsh")
                    || found.get(0).equals("/shaders/composite.FSH"));
            assertEquals("/shaders/final.Fsh", found.get(1));
        }
    }

    @Test
    void missingDirectoryAndFolderNamedLikeSourceAreSkipped() throws IOException {
        assertEquals(List.of(), present(ImmutableList.of("composite.fsh")));
        Path dir = Files.createDirectories(root.resolve("shaders"));
        Files.createDirectories(dir.resolve("composite.fsh"));
        assertEquals(List.of(), present(ImmutableList.of("composite.fsh")));
    }

    @Test
    void randomizedDirectoriesMatchStreamOracle() throws IOException {
        Path dir = Files.createDirectories(root.resolve("shaders"));
        String[] pool = {"composite.fsh", "composite.FSH", "final.vsh", "final.Fsh",
                "shadow.gsh", "shadowwater.fsh", "notes.txt", "lib.glsl"};
        ImmutableList<String> candidates = ImmutableList.of(
                "composite.fsh", "final.vsh", "shadow.gsh", "shadowwater.fsh", "absent.csh");
        Random random = new Random(323);
        for (int round = 0; round < 200; round++) {
            for (String name : pool) {
                Files.deleteIfExists(dir.resolve(name));
                if (random.nextBoolean()) {
                    Files.writeString(dir.resolve(name), "");
                }
            }
            Set<String> found;
            try (Stream<Path> stream = Files.list(dir)) {
                found = stream.map(path -> path.getFileName().toString())
                        .collect(Collectors.toSet());
            }
            List<String> expected = new ArrayList<>();
            for (String candidate : candidates) {
                for (String spelling : ShaderPackSourceNames.extensionSpellings(candidate)) {
                    if (found.contains(spelling)) {
                        expected.add("/shaders/" + spelling);
                        break;
                    }
                }
            }
            assertEquals(expected, present(candidates), "round " + round + " found " + found);
        }
        assertTrue(Files.isDirectory(dir));
        assertFalse(present(ImmutableList.of("absent.csh")).size() > 0);
    }
}
