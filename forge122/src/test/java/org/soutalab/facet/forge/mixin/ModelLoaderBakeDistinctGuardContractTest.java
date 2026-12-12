package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.mixin.core.model.ModelLoaderPhaseMixin;
import org.soutalab.facet.impl.model.ModelPhaseTrace;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
 *
 * <p>STRUCTURAL PIN (explicit, per AGENTS.md): the call-site census below is a shape
 * contract - exactly one {@code noteDistinctModels} site and one {@code HashSet}
 * construction, behind the guard, is the O(N^2) fix itself, and the bake loop that
 * drives it is game-bound ({@code ModelLoader.setupModelRegistry} over a live model
 * registry). The handler seats and the trace instrument are executed directly below
 * by reflection: the guard reset on a real mixin instance, the disabled-instrument
 * no-op path, and (when the instrument is switched on) the first-value-wins rule.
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

    @Test
    void setupBeginResetsTheGuardOnARealMixinInstance() throws Exception {
        ModelLoaderPhaseMixin mixin = new ModelLoaderPhaseMixin();
        Field guard = ModelLoaderPhaseMixin.class
                .getDeclaredField("facet$distinctModelsNoted");
        guard.setAccessible(true);
        assertFalse(guard.getBoolean(mixin), "a fresh mixin instance has not noted yet");
        Method setupBegin = ModelLoaderPhaseMixin.class
                .getDeclaredMethod("facet$setupBegin",
                        org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable.class);
        setupBegin.setAccessible(true);
        for (int reload = 0; reload < 3; reload++) {
            guard.setBoolean(mixin, true);
            setupBegin.invoke(mixin, new Object[]{null});
            assertFalse(guard.getBoolean(mixin),
                    "facet$setupBegin must reset the guard on every setup run (reload "
                            + reload + "), or a reused ModelLoader never measures again");
        }
    }

    @Test
    void bakeCallBeginIsANoOpWhileTheInstrumentIsOff() throws Exception {
        Assumptions.assumeFalse(ModelPhaseTrace.ENABLED,
                "the instrument is on in this run; the enabled path is judged below");
        ModelLoaderPhaseMixin mixin = new ModelLoaderPhaseMixin();
        Field guard = ModelLoaderPhaseMixin.class
                .getDeclaredField("facet$distinctModelsNoted");
        guard.setAccessible(true);
        Method bakeCallBegin = ModelLoaderPhaseMixin.class
                .getDeclaredMethod("facet$bakeCallBegin",
                        org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable.class);
        bakeCallBegin.setAccessible(true);
        // stateModels is null on this unmerged instance: reaching the HashSet
        // construction would throw, so a clean return proves the early exit runs
        // before any O(N) work while the instrument is off.
        bakeCallBegin.invoke(mixin, new Object[]{null});
        bakeCallBegin.invoke(mixin, new Object[]{null});
        assertFalse(guard.getBoolean(mixin),
                "the guard is only set on the enabled path that actually notes");
    }

    @Test
    void traceEntryPointsAreNoOpsWhileTheInstrumentIsOff() throws Exception {
        Assumptions.assumeFalse(ModelPhaseTrace.ENABLED,
                "the instrument is on in this run; the enabled path is judged below");
        Field distinct = ModelPhaseTrace.class.getDeclaredField("distinctModels");
        distinct.setAccessible(true);
        int before = distinct.getInt(null);
        long bakeBefore = ModelPhaseTrace.lastBakeNanos();
        ModelPhaseTrace.modelBegin();
        ModelPhaseTrace.setupBegin();
        ModelPhaseTrace.noteDistinctModels(4242);
        ModelPhaseTrace.bakeCallBegin();
        ModelPhaseTrace.bakeCallEnd();
        ModelPhaseTrace.setupEnd();
        ModelPhaseTrace.modelEnd();
        assertFalse(ModelPhaseTrace.isModelOpen(),
                "a disabled instrument never opens a model bracket");
        assertEquals(before, distinct.getInt(null),
                "a disabled instrument records no distinct-model count");
        assertEquals(bakeBefore, ModelPhaseTrace.lastBakeNanos());
    }

    @Test
    void distinctModelsRecordsOnlyTheFirstValuePerReloadWhenEnabled() throws Exception {
        Assumptions.assumeTrue(ModelPhaseTrace.ENABLED,
                "run with -Dfacet.modelPhaseReport=true to execute the enabled path; "
                        + "the structural pins above cover the default run");
        Field distinct = ModelPhaseTrace.class.getDeclaredField("distinctModels");
        distinct.setAccessible(true);
        ModelPhaseTrace.modelBegin();
        assertEquals(-1, distinct.getInt(null), "modelBegin resets the count per reload");
        ModelPhaseTrace.noteDistinctModels(7);
        ModelPhaseTrace.noteDistinctModels(9);
        assertEquals(7, distinct.getInt(null),
                "only the first value per reload is recorded, which is why the mixin "
                        + "guard may compute the set at most once");
        ModelPhaseTrace.modelBegin();
        ModelPhaseTrace.noteDistinctModels(3);
        assertEquals(3, distinct.getInt(null),
                "the next reload measures again after the reset");
        ModelPhaseTrace.modelEnd();
    }

    @Test
    void compiledMixinCarriesTheGuardAndTraceSeats() throws Exception {
        java.util.Set<String> utf8;
        try (java.io.InputStream in = ModelLoaderBakeDistinctGuardContractTest.class
                .getResourceAsStream("/org/soutalab/facet/forge/mixin/core/model/"
                        + "ModelLoaderPhaseMixin.class")) {
            assertNotNull(in, "compiled ModelLoaderPhaseMixin not on the test classpath");
            utf8 = constantPoolUtf8(in.readAllBytes());
        }
        for (String seat : new String[]{"facet$distinctModelsNoted", "facet$setupBegin",
                "facet$bakeCallBegin", "noteDistinctModels", "setupBegin", "bakeCallBegin",
                "java/util/HashSet", "stateModels"}) {
            assertTrue(utf8.contains(seat),
                    "the compiled mixin Mixin merges must carry the seat: " + seat);
        }
    }

    /** Every CONSTANT_Utf8 entry of the class file's constant pool. */
    private static java.util.Set<String> constantPoolUtf8(byte[] bytes) throws Exception {
        java.util.Set<String> out = new java.util.HashSet<>();
        java.io.DataInputStream in = new java.io.DataInputStream(
                new java.io.ByteArrayInputStream(bytes));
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
                default -> throw new java.io.IOException("unknown constant pool tag " + tag);
            }
        }
        return out;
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
