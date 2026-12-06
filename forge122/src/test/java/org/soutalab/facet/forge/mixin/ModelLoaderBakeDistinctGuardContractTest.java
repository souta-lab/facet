package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the fix for the O(N^2) instrument cost in {@code ModelLoaderPhaseMixin}: the bake
 * loop runs once per model, and {@code noteDistinctModels(new HashSet<>(stateModels.values()))}
 * rebuilt the whole distinct set on every call, even though
 * {@code ModelPhaseTrace.noteDistinctModels} only records the first value per reload
 * (its {@code distinctModels} field resets to -1 in {@code modelBegin()}). The mixin now
 * computes the set at most once per {@code setupModelRegistry} run, behind the
 * {@code facet$distinctModelsNoted} guard, and resets that guard at setup begin so a
 * reused ModelLoader instance still measures once per reload.
 */
class ModelLoaderBakeDistinctGuardContractTest {

    @Test
    void distinctModelsIsComputedAtMostOncePerSetup() throws Exception {
        String text = read(mixinSource());

        assertTrue(text.contains("private boolean facet$distinctModelsNoted;"),
                "ModelLoaderPhaseMixin must declare the @Unique guard field "
                        + "facet$distinctModelsNoted");

        assertEquals(1, count(text, "noteDistinctModels("),
                "noteDistinctModels must appear exactly once in ModelLoaderPhaseMixin: "
                        + "a second call site would reintroduce the per-bake-call cost");

        assertEquals(1, count(text, "new HashSet<>"),
                "new HashSet<> must appear exactly once in ModelLoaderPhaseMixin: "
                        + "building the distinct set is O(N) and must not run per bake call");

        int guard = text.indexOf("if (!this.facet$distinctModelsNoted)");
        int note = text.indexOf("noteDistinctModels(");
        assertTrue(guard >= 0, "the guard check on facet$distinctModelsNoted is missing");
        assertTrue(guard < note,
                "the guard check must precede the noteDistinctModels call so the O(N) "
                        + "set construction only runs on the first bake call of a setup");

        assertTrue(text.contains("this.facet$distinctModelsNoted = true;"),
                "the guard must be set inside the guarded block, before the next bake call");

        assertTrue(text.contains("ModelPhaseTrace.bakeCallBegin();"),
                "facet$bakeCallBegin must still call ModelPhaseTrace.bakeCallBegin() "
                        + "on every bake call; only the distinct-models note is guarded");
    }

    @Test
    void guardIsResetAtSetupBegin() throws Exception {
        String text = read(mixinSource());

        int setupBegin = text.indexOf("private void facet$setupBegin");
        assertTrue(setupBegin >= 0, "facet$setupBegin is missing");
        int reset = text.indexOf("this.facet$distinctModelsNoted = false;", setupBegin);
        assertTrue(reset >= 0,
                "facet$setupBegin must reset facet$distinctModelsNoted to false: "
                        + "ModelPhaseTrace.distinctModels resets per reload (modelBegin), "
                        + "so the mixin guard must reset per setup or a reused ModelLoader "
                        + "instance would never measure again");
        int setupTrace = text.indexOf("ModelPhaseTrace.setupBegin();", setupBegin);
        assertTrue(setupTrace >= 0, "facet$setupBegin must still call ModelPhaseTrace.setupBegin()");
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static String read(Path source) throws Exception {
        return Files.readString(source).replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path mixinSource() {
        String relative = "org/soutalab/facet/forge/mixin/core/model/ModelLoaderPhaseMixin.java";
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relative),
                Paths.get("src/main/java").resolve(relative),
                Paths.get("../forge122/src/main/java").resolve(relative),
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return candidates[0];
    }
}
