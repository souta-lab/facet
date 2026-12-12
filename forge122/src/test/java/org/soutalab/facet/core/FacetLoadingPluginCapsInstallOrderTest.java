package org.soutalab.facet.core;

import net.minecraft.launchwrapper.IClassTransformer;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The capabilities install-order contract, pinned after the Android launch died on it a second
 * time (2026-12-03, launch 08:02): the caps-fields transformer was registered and proven against
 * the real LWJGL 3.4.1 class, yet the game still died in lwjgly's {@code ContextCapabilities} on
 * {@code GL_APPLE_aux_depth_stencil}. The seat was the install order inside Facet's own loading
 * plugin: {@code getASMTransformerClass()} installed the first capabilities itself, and installing
 * them loads {@code org.lwjgl.opengl.GLCapabilities} through the transforming loader - but FML
 * registers the transformers that method returns only after it returns (CoreModManager's
 * {@code FMLPluginWrapper.injectIntoClassLoader}), so the class was defined uncompleted and no
 * later registration could change it. The install therefore lives in {@code injectData}, which
 * FML calls in the same wrapper invocation, immediately after registration.
 * <p>
 * Two pins: the source pin keeps the call out of {@code getASMTransformerClass} and in
 * {@code injectData}; the behavioural pin replays the loader semantics both ways - a class
 * defined before its transformer registers keeps its pruned field set (and a direct
 * {@code getfield} consumer dies exactly as lwjgly did), while a class defined after
 * registration is completed and the same consumer reads {@code false}.
 * Structural pin per AGENTS.md: which plugin method hosts the install call
 * is a code-shape contract (FML's call order cannot execute offline), so
 * that one assertion stays source-form; the loader semantics and plugin
 * surface below execute directly.
 */
class FacetLoadingPluginCapsInstallOrderTest {

    private static final String PLUGIN_SOURCE =
            "forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java";
    private static final String CAPS = "org.lwjgl.opengl.GLCapabilities";
    private static final String READER = "org.soutalab.facet.core.CapsFieldReader";

    @Test
    void capabilitiesInstallLivesInInjectDataNotInGetASMTransformerClass() throws IOException {
        String source = stripComments(Files.readString(findRepoFile(PLUGIN_SOURCE)));

        String transformerMethod = methodSegment(source, "getASMTransformerClass()");
        assertFalse(transformerMethod.contains("installFirstCapabilities"),
                "getASMTransformerClass runs before FML registers any returned transformer; "
                        + "installing the capabilities there defines GLCapabilities uncompleted");
        assertTrue(transformerMethod.contains("DirectGlCaptureEntry.install()"),
                "the GL provider install stays at the earliest point this mod controls");
        assertTrue(transformerMethod.contains("FacetGllessCapsFieldsTransformer"),
                "the caps-fields transformer stays in the returned transformer array");

        String injectData = methodSegment(source, "injectData(Map<String, Object>");
        assertTrue(injectData.contains("DirectGlCaptureEntry.installFirstCapabilities()"),
                "injectData runs immediately after transformer registration in the same FML "
                        + "wrapper call, so the first GLCapabilities load is completed there");
    }

    @Test
    void definedBeforeRegistrationKeepsPrunedFieldsAndTheConsumerDies() throws Exception {
        OrderLoader loader = new OrderLoader();
        Class<?> caps = loader.loadClass(CAPS);
        loader.register(new FacetGllessCapsFieldsTransformer());
        assertThrows(NoSuchFieldException.class, () -> caps.getField("GL_APPLE_aux_depth_stencil"),
                "the class defined before registration keeps its pruned field set");

        Object instance = caps.getDeclaredConstructor().newInstance();
        Method readAux = loader.loadClass(READER).getMethod("readAux", caps);
        InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                () -> readAux.invoke(null, instance),
                "a direct getfield on a pruned field is a linkage error, as lwjgly hit it");
        assertTrue(failure.getCause() instanceof NoSuchFieldError,
                "the failure is the device's NoSuchFieldError, got: " + failure.getCause());
        assertTrue(failure.getCause().getMessage().contains("GL_APPLE_aux_depth_stencil"),
                "the missing field is the one the device died on: " + failure.getCause().getMessage());
    }

    @Test
    void definedAfterRegistrationIsCompletedAndTheConsumerReadsFalse() throws Exception {
        OrderLoader loader = new OrderLoader();
        loader.register(new FacetGllessCapsFieldsTransformer());
        Class<?> caps = loader.loadClass(CAPS);

        Object instance = caps.getDeclaredConstructor().newInstance();
        Method readAux = loader.loadClass(READER).getMethod("readAux", caps);
        assertEquals(Boolean.FALSE, readAux.invoke(null, instance),
                "the completed field reads false - the GL-less surface does not serve it");
    }

    @Test
    void pluginSurfaceAnswersTheFmlContract() {
        FacetLoadingPlugin plugin = new FacetLoadingPlugin();
        assertEquals(null, plugin.getModContainerClass());
        assertEquals(null, plugin.getSetupClass());
        assertEquals(null, plugin.getAccessTransformerClass());
        assertTrue(plugin instanceof net.minecraftforge.fml.relauncher.IFMLLoadingPlugin,
                "the plugin presents as an FML loading plugin");
    }

    @Test
    void capsTransformerPassesUnrelatedClassesThroughByteIdentical() {
        FacetGllessCapsFieldsTransformer transformer = new FacetGllessCapsFieldsTransformer();
        byte[] unrelated = syntheticReader();
        byte[] result = transformer.transform("org.soutalab.facet.core.CapsFieldReader",
                "org.soutalab.facet.core.CapsFieldReader", unrelated);
        org.junit.jupiter.api.Assertions.assertSame(unrelated, result,
                "a non-GLCapabilities class is not rewritten");
        // Garbage bytes for the target name fail open to the original bytes,
        // never breaking class definition at launch.
        byte[] garbage = new byte[] {1, 2, 3};
        org.junit.jupiter.api.Assertions.assertSame(garbage,
                transformer.transform(CAPS, CAPS, garbage));
    }

    @Test
    void completedCapsKeepTheirDeclaredFieldsAndDefaults() throws Exception {
        OrderLoader loader = new OrderLoader();
        loader.register(new FacetGllessCapsFieldsTransformer());
        Class<?> caps = loader.loadClass(CAPS);
        Object instance = caps.getDeclaredConstructor().newInstance();
        // Fields the pruned build already declared survive completion, false.
        assertEquals(Boolean.FALSE, caps.getField("OpenGL33").get(instance));
        assertEquals(Boolean.FALSE, caps.getField("forwardCompatible").get(instance));
        // Completion is additive only: every added capability field is boolean.
        long capabilityFields = java.util.Arrays.stream(caps.getFields())
                .filter(f -> f.getName().startsWith("GL_") || f.getName().startsWith("OpenGL"))
                .peek(f -> assertEquals(boolean.class, f.getType(),
                        "capability field " + f.getName() + " is boolean"))
                .count();
        assertTrue(capabilityFields > 100,
                "the completed set is the full capability table, got " + capabilityFields);
    }

    /** The segment of {@code source} from the named method's signature to the next method. */
    private static String methodSegment(String source, String signature) {
        int at = source.indexOf(signature);
        assertTrue(at >= 0, "method not found in FacetLoadingPlugin: " + signature);
        int next = source.indexOf("\n    @Override", at + signature.length());
        return next < 0 ? source.substring(at) : source.substring(at, next);
    }

    /** Removes line and block comments; the scanned source keeps no comment markers in strings. */
    private static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        boolean line = false;
        boolean block = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : '\0';
            if (line) {
                if (c == '\n') {
                    line = false;
                    out.append(c);
                }
            } else if (block) {
                if (c == '*' && next == '/') {
                    block = false;
                    i++;
                }
            } else if (c == '/' && next == '/') {
                line = true;
                i++;
            } else if (c == '/' && next == '*') {
                block = true;
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    /**
     * A minimal transforming loader with LaunchWrapper semantics: a transformer only affects
     * classes defined after it registers. Synthetic classes stand in for the pruned 3.4.1
     * {@code GLCapabilities} and for lwjgly's direct-{@code getfield} consumer.
     */
    private static final class OrderLoader extends ClassLoader {
        private final List<IClassTransformer> transformers = new ArrayList<>();
        private final Map<String, byte[]> synthetic = new HashMap<>();

        OrderLoader() {
            super(null);
            synthetic.put(CAPS, syntheticCaps());
            synthetic.put(READER, syntheticReader());
        }

        void register(IClassTransformer transformer) {
            transformers.add(transformer);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = synthetic.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            for (IClassTransformer transformer : transformers) {
                byte[] transformed = transformer.transform(name, name, bytes);
                if (transformed != null) {
                    bytes = transformed;
                }
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /** A pruned GLCapabilities shape: one real flag, the constructor property, a constructor. */
    private static byte[] syntheticCaps() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "org/lwjgl/opengl/GLCapabilities", null,
                "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "OpenGL33", "Z", null, null)
                .visitEnd();
        writer.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "forwardCompatible", "Z", null,
                null).visitEnd();
        MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null,
                null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V",
                false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** A consumer whose single getfield reads the pruned field, as lwjgly's constructor does. */
    private static byte[] syntheticReader() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "org/soutalab/facet/core/CapsFieldReader",
                null, "java/lang/Object", null);
        MethodVisitor readAux = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "readAux", "(Lorg/lwjgl/opengl/GLCapabilities;)Z", null, null);
        readAux.visitCode();
        readAux.visitVarInsn(Opcodes.ALOAD, 0);
        readAux.visitFieldInsn(Opcodes.GETFIELD, "org/lwjgl/opengl/GLCapabilities",
                "GL_APPLE_aux_depth_stencil", "Z");
        readAux.visitInsn(Opcodes.IRETURN);
        readAux.visitMaxs(1, 1);
        readAux.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
