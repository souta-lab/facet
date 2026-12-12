package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.soutalab.facet.glcompat.GllessLocationHash;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The program-aware GL-less uniform-location contract (R-169). The transformer used to drop
 * the native's program argument and answer every query with the bare 30-bit name hash, so two
 * names whose hashes collide ({@code "Aa"} and {@code "BB"}, both 2112) received the same
 * location in the same program, and a live member whose hash fell inside the canonical range
 * could be written through another member's index. The routing half is pinned here at the
 * bytecode level for both spellings, and the hint's composition (canonical first, bit-30
 * fallback otherwise, -1 only for a null name) is pinned as a source contract: the hint's
 * answer lands in {@code GLSMPrograms}, whose classes this module's test classpath cannot
 * load - the same limit {@code FacetGllessSurfaceNoopTest} documents for the compile route,
 * re-proven by this test's first CI run (NoClassDefFoundError at the first GLSMPrograms
 * call). The executable real path - a linked program's colliding pair resolving to distinct
 * canonical locations through {@code GLSMPrograms.glGetUniformLocation} itself, and the
 * fallback namespace dropping at the store - lives in facet-vulkan's
 * {@code DirectGlGllessHashLocationTest}, whose classpath can load it.
 * Structural pin per AGENTS.md: the hint-composition assertion above stays
 * source-form for that classpath reason; the hash, fallback namespace, and
 * null-name seats below execute directly.
 */
class FacetGllessUniformLocationContractTest {

    private static final String HINT = "org/soutalab/facet/core/FacetGllessHint.";

    @Test
    void uniformLocationRoutesForwardTheProgramForBothSpellings() {
        assertRouteForwardsProgram("org.lwjgl.opengl.GL20C", "org/lwjgl/opengl/GL20C",
                "nglGetUniformLocation");
        assertRouteForwardsProgram("org.lwjgl.opengl.ARBShaderObjects",
                "org/lwjgl/opengl/ARBShaderObjects", "nglGetUniformLocationARB");
    }

    private static void assertRouteForwardsProgram(String className, String internalName,
                                                   String nativeName) {
        byte[] input = syntheticSingleNative(internalName, nativeName);
        byte[] result = new FacetGllessNativeTransformer().transform(className, null, input);
        if (!asm9VisitorsSupported()) {
            // Same environment limit as the shader-query test: the forge122 test runtime can
            // resolve ASM to launchwrapper's asm-debug-all 5.2, whose ClassVisitor rejects the
            // ASM9 api level the transformer builds its visitors with, so it must fail open
            // here. The emitted route is asserted strictly wherever ASM9 visitors can be built.
            org.junit.jupiter.api.Assertions.assertSame(input, result,
                    "with no ASM9 support the native transformer must fail open");
            return;
        }
        List<String> calls = methodCalls(result);
        assertEquals(1, Collections.frequency(calls, HINT + "glUniformLocation (IJ)I"),
                nativeName + " must route to the program-carrying hint form");
        assertEquals(0, Collections.frequency(calls, HINT + "glUniformLocation (J)I"),
                nativeName + " must not keep the program-less hint form");
    }

    @Test
    void collidingNamesShareOneHash() {
        // The reproduction the fix has to defeat: one 30-bit hash for two distinct names, so
        // any program-less answer necessarily conflates them.
        assertEquals(2112, GllessLocationHash.hash("Aa"));
        assertEquals(GllessLocationHash.hash("Aa"), GllessLocationHash.hash("BB"),
                "the pair must actually collide for the R-169 contract to mean anything");
    }

    @Test
    void aNullNamePointerIsTheOneMinusOneAnswer() {
        // The one branch of the hint that never reaches GLSMPrograms, so it executes here:
        // -1 exists only for a null name pointer, never for an unknown program or name -
        // the property vanilla's ShaderManager needs to keep the uniform at all.
        assertEquals(-1, FacetGllessHint.glUniformLocation(424242, 0L));
    }

    @Test
    void hashStaysInsideTheThirtyBitRangeForEveryShapeOfName() {
        assertEquals(0, GllessLocationHash.hash(""));
        String[] names = {"a", "modelViewMatrix", "gbufferModelViewInverse",
                "shadowtex0", "uniform.with.dots", "array[3]", "veryLongUniformName".repeat(40),
                "caf\u00e9", "\u6a21\u578b"};
        for (String name : names) {
            int hash = GllessLocationHash.hash(name);
            assertTrue(hash >= 0 && hash < 0x40000000,
                    "hash of " + name + " must stay in [0, 2^30): " + hash);
            assertEquals(hash, GllessLocationHash.hash(name), "hash is deterministic");
        }
    }

    @Test
    void fallbackNamespaceSitsAboveCanonicalAndHashRanges() {
        // The fallback form the hint answers with: hash | bit 30. It must never
        // collide with a canonical location or a bare hash, for any name.
        for (String name : new String[] {"Aa", "BB", "modelViewMatrix", "", "x"}) {
            int fallback = GllessLocationHash.hash(name) | 0x40000000;
            assertTrue(fallback >= 0x40000000,
                    "fallback for " + name + " sits in the bit-30 namespace: " + fallback);
            assertTrue(fallback != GllessLocationHash.hash(name),
                    "fallback never equals the bare hash");
        }
        // The colliding pair still collides in fallback form - which is exactly
        // why the canonical-first route, not the fallback, carries the contract.
        assertEquals(GllessLocationHash.hash("Aa") | 0x40000000,
                GllessLocationHash.hash("BB") | 0x40000000);
    }

    @Test
    void nullNameIsMinusOneForEveryProgram() {
        for (int program : new int[] {0, 1, -1, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            assertEquals(-1, FacetGllessHint.glUniformLocation(program, 0L),
                    "null name pointer answers -1 for program " + program);
        }
    }

    @Test
    void hintAnswersCanonicalFirstAndFallsBackAboveBothRanges() throws IOException {
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("public static int glUniformLocation(int program, long name)"),
                "the hint carries the program-aware entry point");
        assertFalse(hint.contains("public static int glUniformLocation(long name)"),
                "the program-less entry point is gone");
        assertTrue(hint.contains("GLSMPrograms.glGetUniformLocation(program, utf8)"),
                "a known program's live member is answered from the canonical ledger");
        assertTrue(hint.contains("GllessLocationHash.hash(utf8) | 0x40000000"),
                "an unresolvable name falls back to the hash with bit 30 set, above both the "
                        + "canonical range and the store's hash-table key range");
    }

    /** A minimal LWJGL3-shaped class holding one {@code (IJ)I} native, and nothing else. */
    private static byte[] syntheticSingleNative(String internalName, String nativeName) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null,
                "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE,
                nativeName, "(IJ)I", null, null);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * Whether this runtime's ASM accepts ASM9 visitors. The api level is the literal
     * {@code 9 << 16}, not {@code Opcodes.ASM9}: ASM 5.2's Opcodes has no such field, so
     * naming it would fail the probe with a linkage error instead of the answer.
     */
    private static boolean asm9VisitorsSupported() {
        try {
            new ClassVisitor(9 << 16, null) {
            };
            return true;
        } catch (IllegalArgumentException unsupported) {
            return false;
        }
    }

    /** Every method call in the class, as {@code owner.name descriptor}, in instruction order. */
    private static List<String> methodCalls(byte[] bytes) {
        List<String> calls = new ArrayList<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM5) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM5) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String calledName,
                                                String calledDescriptor, boolean isInterface) {
                        calls.add(owner + "." + calledName + " " + calledDescriptor);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return calls;
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        Path fromForgeModule = Paths.get(repoRelative.substring("forge122/".length()));
        if (Files.exists(fromForgeModule)) {
            return fromForgeModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
