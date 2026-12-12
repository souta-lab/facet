package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.Callback;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.APIUtil.apiCreateCIF;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;

/**
 * The descriptor signature-tolerance contract, pinned after the Android launch died on it
 * (2026-12-03): LWJGL 3.4.1's {@code Callback.Descriptor} constructor is
 * {@code (MethodHandles.Lookup, FFICIF)} while 3.4.2+'s is
 * {@code (Class, MethodHandles.Lookup, FFICIF)}, and Facet compiles against the newer shape - a direct
 * construction compiles the newer call in and throws {@code NoSuchMethodError} on the older runtime.
 * The factory must prefer the typed shape, fall back to the untyped one, report neither as {@code null},
 * and {@link GlTrampolines} must never go back to constructing descriptors directly.
 * <p>
 * Structural pin note (AGENTS.md): the tree-wide banned-identifier scan and the
 * no-static-initializer pin are code-shape contracts (a direct construction is
 * the defect, wherever it appears); the resolution, caching, trampoline-type
 * selection and holder shape they protect are executed directly here.
 */
class CallbackDescriptorsTest {

    /** Stand-in carrying only the LWJGL 3.4.2+ constructor shape. */
    public static final class TypedShape {
        public TypedShape(Class<?> type, MethodHandles.Lookup lookup, FFICIF cif) {
        }
    }

    /** Stand-in carrying only the LWJGL 3.4.1 constructor shape. */
    public static final class UntypedShape {
        public UntypedShape(MethodHandles.Lookup lookup, FFICIF cif) {
        }
    }

    /** Stand-in carrying both shapes. */
    public static final class BothShapes {
        public BothShapes(Class<?> type, MethodHandles.Lookup lookup, FFICIF cif) {
        }

        public BothShapes(MethodHandles.Lookup lookup, FFICIF cif) {
        }
    }

    /** Stand-in whose typed shape is not public: resolution must not reach it. */
    public static final class PrivateShape {
        private PrivateShape(Class<?> type, MethodHandles.Lookup lookup, FFICIF cif) {
        }
    }

    /** Stand-in carrying neither shape. */
    public static final class NeitherShape {
        public NeitherShape(String unrelated) {
        }
    }

    @Test
    void resolvesTheTypedShape() {
        Constructor<?> constructor = CallbackDescriptors.resolveConstructor(TypedShape.class);
        assertNotNull(constructor);
        assertEquals(3, constructor.getParameterCount());
        assertEquals(Class.class, constructor.getParameterTypes()[0]);
        assertEquals(MethodHandles.Lookup.class, constructor.getParameterTypes()[1]);
        assertEquals(FFICIF.class, constructor.getParameterTypes()[2]);
    }

    @Test
    void fallsBackToTheUntypedShape() {
        Constructor<?> constructor = CallbackDescriptors.resolveConstructor(UntypedShape.class);
        assertNotNull(constructor, "the 3.4.1 shape must resolve - it is the Android runtime's only shape");
        assertEquals(2, constructor.getParameterCount());
        assertEquals(MethodHandles.Lookup.class, constructor.getParameterTypes()[0]);
        assertEquals(FFICIF.class, constructor.getParameterTypes()[1]);
    }

    @Test
    void prefersTheTypedShapeWhenBothExist() {
        Constructor<?> constructor = CallbackDescriptors.resolveConstructor(BothShapes.class);
        assertNotNull(constructor);
        assertEquals(3, constructor.getParameterCount(),
                "where both shapes exist the typed one wins: that build's Callback reads the type back");
    }

    @Test
    void resolvesNeitherShapeToNull() {
        assertNull(CallbackDescriptors.resolveConstructor(NeitherShape.class),
                "an unknown descriptor shape resolves to null so create() can name what is missing");
    }

    @Test
    void createsRealDescriptorsOnThisRuntime() {
        FFICIF cif = apiCreateCIF(ffi_type_pointer, new FFIType[] {ffi_type_pointer});
        Callback.Descriptor first = CallbackDescriptors.create(
                GlTrampolines.GlTrampolineI.class, MethodHandles.lookup(), cif);
        assertNotNull(first);
        Callback.Descriptor second = CallbackDescriptors.create(
                GlTrampolines.GlTrampolineI.class, MethodHandles.lookup(), cif);
        assertNotSame(first, second,
                "create() itself does not cache; per-signature caching lives in GlTrampolines.descriptorFor");
    }

    @Test
    void resolvesTheRealDescriptorShapeOnThisRuntime() {
        Constructor<?> constructor = CallbackDescriptors.resolveConstructor(Callback.Descriptor.class);
        assertNotNull(constructor, "this runtime's descriptor must offer a known shape");
        assertTrue(constructor.getParameterCount() == 2 || constructor.getParameterCount() == 3,
                "only the two known shapes resolve");
        assertEquals(FFICIF.class,
                constructor.getParameterTypes()[constructor.getParameterCount() - 1],
                "the CIF is the last parameter on either shape");
    }

    @Test
    void aNonPublicShapeDoesNotResolve() {
        assertNull(CallbackDescriptors.resolveConstructor(PrivateShape.class),
                "resolution reads public constructors only, like the real descriptor's");
    }

    @Test
    void signatureDescriptorsAreCachedPerSignature() {
        byte[] ints = {GlFunctionTable.A_INT, GlFunctionTable.A_PTR};
        Callback.Descriptor first = GlTrampolines.descriptorFor(ints);
        assertNotNull(first);
        assertSame(first, GlTrampolines.descriptorFor(ints.clone()),
                "the same signature reuses its descriptor");
        assertNotSame(first, GlTrampolines.descriptorFor(
                        new byte[] {GlFunctionTable.A_FLOAT, GlFunctionTable.A_PTR}),
                "a float signature gets its own descriptor - its arguments land in other registers");
        assertNotSame(first, GlTrampolines.descriptorFor(
                        new byte[] {GlFunctionTable.A_PTR, GlFunctionTable.A_INT}),
                "argument order is part of the signature");
    }

    @Test
    void trampolineTypeFollowsTheWidestFloatingArgument() {
        assertSame(GlTrampolines.GlTrampolineI.class, GlTrampolines.trampolineType(new byte[0]));
        assertSame(GlTrampolines.GlTrampolineI.class, GlTrampolines.trampolineType(
                new byte[] {GlFunctionTable.A_INT, GlFunctionTable.A_LONG, GlFunctionTable.A_PTR}));
        assertSame(GlTrampolines.GlTrampolineFloatI.class, GlTrampolines.trampolineType(
                new byte[] {GlFunctionTable.A_INT, GlFunctionTable.A_FLOAT}));
        assertSame(GlTrampolines.GlTrampolineDoubleI.class, GlTrampolines.trampolineType(
                new byte[] {GlFunctionTable.A_FLOAT, GlFunctionTable.A_DOUBLE}),
                "a double anywhere outranks floats - the upcall must declare it");
    }

    @Test
    void descriptorHoldersAreVolatileLazyFields() throws Exception {
        for (String holder : new String[] {"uniformDescriptor", "float4Descriptor", "double1Descriptor"}) {
            java.lang.reflect.Field field = GlTrampolines.class.getDeclaredField(holder);
            assertEquals(Callback.Descriptor.class, field.getType(), holder);
            assertTrue(java.lang.reflect.Modifier.isPrivate(field.getModifiers()), holder);
            assertTrue(java.lang.reflect.Modifier.isStatic(field.getModifiers()), holder);
            assertTrue(java.lang.reflect.Modifier.isVolatile(field.getModifiers()),
                    holder + " is published through a volatile field for the double-checked lazy build");
            assertTrue(!java.lang.reflect.Modifier.isFinal(field.getModifiers()),
                    holder + " must stay assignable by its lazy accessor");
        }
        assertSame(GlTrampolines.uniformDescriptor(), GlTrampolines.uniformDescriptor(),
                "the uniform descriptor is built once and then reused");
    }

    @Test
    void glTrampolinesNeverConstructsDescriptorsDirectly() throws IOException {
        String source = Files.readString(locate(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/GlTrampolines.java"));
        assertTrue(!source.contains("new Callback.Descriptor("),
                "a direct construction compiles one LWJGL build's signature in and dies on the other; "
                        + "descriptors are built through CallbackDescriptors");
        assertTrue(source.contains("CallbackDescriptors.create"),
                "the trampolines route descriptor construction through the tolerant factory");
    }

    /**
     * The same rule as {@link #glTrampolinesNeverConstructsDescriptorsDirectly}, for every main source in
     * the repo: the 2026-12-03 Android failure entered through an install path, not through the
     * trampolines themselves, so the ban on direct construction is tree-wide. Comments are stripped
     * before the scan (the factory's own javadoc names the direct form to explain why it is banned).
     */
    @Test
    void noMainSourceConstructsDescriptorsDirectly() throws IOException {
        Path root = repoRoot();
        String[] modules = {"facet-core", "facet-vulkan", "forge122"};
        int scanned = 0;
        for (String module : modules) {
            Path mainJava = root.resolve(module).resolve("src/main/java");
            assertTrue(Files.isDirectory(mainJava), "expected main sources at " + mainJava);
            try (var walk = Files.walk(mainJava)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                    scanned++;
                    String code = stripComments(Files.readString(file));
                    assertTrue(!code.contains("new Callback.Descriptor("),
                            file + " constructs Callback.Descriptor directly; the constructor's shape "
                                    + "differs between LWJGL builds (3.4.1: (Lookup, FFICIF); 3.4.2+: "
                                    + "(Class, Lookup, FFICIF)), so a direct call dies with "
                                    + "NoSuchMethodError on the other build - route through "
                                    + "CallbackDescriptors.create");
                }
            }
        }
        assertTrue(scanned > 100, "the tree scan must actually cover the sources, scanned=" + scanned);
    }

    /**
     * The class-init half of the same contract: {@link GlTrampolines}' descriptor holders start unbuilt
     * and the class has no static initializer, so a runtime whose descriptor shape is unexpected cannot
     * poison the class at load time (the 2026-12-03 launch's second warning: every later touch of the
     * class surfaced as {@code NoClassDefFoundError}). Construction lives in the lazy accessors only.
     */
    @Test
    void trampolineDescriptorHoldersStartUnbuilt() throws IOException {
        String code = stripComments(Files.readString(locate(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/GlTrampolines.java")));
        assertTrue(!code.contains("static {"),
                "GlTrampolines must not gain a static initializer: descriptor work at class-init time "
                        + "poisons the class for the whole launch when it fails");
        for (String holder : new String[] {"uniformDescriptor", "float4Descriptor", "double1Descriptor"}) {
            assertTrue(code.contains("Callback.Descriptor " + holder + ";"),
                    "holder " + holder + " must be declared without an initializer (built lazily)");
            assertTrue(!code.contains("Callback.Descriptor " + holder + " ="),
                    "holder " + holder + " must not be initialized at declaration time");
        }
    }

    /** The repository root: the first ancestor of the located GlTrampolines file holding every module. */
    private static Path repoRoot() {
        Path dir = locate(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/GlTrampolines.java")
                .toAbsolutePath()
                .getParent();
        while (dir != null
                && !(Files.isDirectory(dir.resolve("facet-vulkan"))
                        && Files.isDirectory(dir.resolve("forge122")))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("cannot derive the repository root from GlTrampolines");
        }
        return dir;
    }

    /** Removes line and block comments (string and char literals are preserved verbatim). */
    private static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '"' || c == '\'') {
                int end = i + 1;
                while (end < source.length()) {
                    if (source.charAt(end) == '\\') {
                        end++;
                    } else if (source.charAt(end) == c) {
                        break;
                    }
                    end++;
                }
                out.append(source, i, Math.min(end + 1, source.length()));
                i = end + 1;
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                while (i < source.length() && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < source.length()
                        && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    i++;
                }
                i += 2;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static Path locate(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
