package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The injector side of the fp2 coexistence shape, the counterpart of
 * {@link OverwritePriorityContractTest}. That test pins the overwriting mixins low; this
 * one pins the body-anchor injectors the triage raised (COMPAT-FP2-INJECTOR-TRIAGE-2026-11-30)
 * high. The gate is symmetric: a body-anchor injection (an INVOKE/FIELD/NEW/JUMP/CONSTANT
 * point, or a RETURN point wrapped in a Shift) into a method another mod has overwritten
 * only prepares when the injector's priority is strictly greater than the priority the
 * overwrite merged with, and a refusal fails the whole target class at startup - Facet's
 * own anchors die by the same gate fp2 died by, from the other side.
 * <p>
 * The raised set is closed and deliberate: the four classes whose anchors sit in methods
 * other mods demonstrably overwrite (renderWorldPass, loadTexture, setupModelRegistry, the
 * font draw methods), plus the RenderGlobal anchors, which had to leave
 * {@code RenderGlobalMixin} entirely - that class carries the {@code @Overwrite} set and
 * sits at the shared low priority, and priority is a class property, so its anchors were
 * the lowest gate position in the tree. The remaining anchor carriers stay at the default
 * and are recorded in the ledger instead; raising a class that is not in this set is a
 * ruling change, not a drive-by.
 * <ul>
 * <li>every raised class declares the shared high priority;</li>
 * <li>{@code RenderGlobalMixin} keeps no body anchors - the split is total, so its low
 * priority can never gate an anchor of Facet's own again;</li>
 * <li>the split left the overwrite side untouched: {@code RenderGlobalMixin} still
 * declares the shared low priority and still carries its six {@code @Overwrite}
 * methods (the global census itself is pinned by {@link OverwritePriorityContractTest}).</li>
 * </ul>
 * <p>
 * Structural-pin label (AGENTS.md): the source checks below are shape pins,
 * allowed because the priority table itself is the contract. The same
 * contract is also resolved from the compiled classes' annotation bytes
 * by the execution tests at the end of this class - the bytes Mixin reads,
 * without loading classes that drag the game types they target.
 */
class InjectorPriorityContractTest {

    /** The shared priority of the raised injector classes: far above the default 1000 other mods carry. */
    private static final int RAISED_PRIORITY = 2000;

    /** The shared priority of every overwriting mixin, as pinned by the counterpart test. */
    private static final int OVERWRITE_PRIORITY = 100;

    /** The @Overwrite methods RenderGlobalMixin carries; the split must not move any of them. */
    private static final int RENDER_GLOBAL_OVERWRITES = 6;

    /** The raised classes, as paths under the mixin package. A closed set: see the class javadoc. */
    private static final String[] RAISED_CLASSES = {
            "core/EntityRendererMixin.java",
            "core/TextureMapParallelMixin.java",
            "core/model/ModelLoaderPhaseMixin.java",
            "core/FontRendererMixin.java",
            "core/terrain/RenderGlobalAnchorMixin.java",
    };

    /** The class-level @Mixin annotation, with its argument list when it has one. */
    private static final Pattern MIXIN_ANNOTATION =
            Pattern.compile("(?m)^@Mixin\\s*(?:\\(([^)]*)\\))?");

    private static final Pattern PRIORITY_ATTRIBUTE =
            Pattern.compile("priority\\s*=\\s*(\\d+)");

    /** An @Overwrite used as an annotation: at a line start, not a javadoc mention inside {@code {@code ...}}. */
    private static final Pattern OVERWRITE_USE =
            Pattern.compile("(?m)^\\s*@(?:org\\.spongepowered\\.asm\\.mixin\\.)?Overwrite(?![\\w$])");

    /** An @Redirect used as an annotation, on the same line-start rule. */
    private static final Pattern REDIRECT_USE =
            Pattern.compile("(?m)^\\s*@(?:org\\.spongepowered\\.asm\\.mixin\\.injection\\.)?Redirect(?![\\w$])");

    /** A body-anchor injection point: an @At naming a point inside a method body, not a boundary. */
    private static final Pattern BODY_ANCHOR_POINT =
            Pattern.compile("@At\\(\\s*value\\s*=\\s*\"(INVOKE|FIELD|NEW|JUMP|CONSTANT)\"");

    @Test
    void raisedInjectorClassesDeclareTheSharedHighPriority() throws Exception {
        for (String raised : RAISED_CLASSES) {
            Path source = mixinRoot().resolve(raised);
            assertTrue(Files.isRegularFile(source), raised + " is a raised class but is missing");
            String text = read(source);
            Matcher mixin = MIXIN_ANNOTATION.matcher(text);
            assertTrue(mixin.find(), raised + " carries no class-level @Mixin");
            String arguments = mixin.group(1);
            assertTrue(arguments != null,
                    raised + " declares no @Mixin arguments: at the default priority a foreign "
                            + "@Overwrite of its anchor's target closes the merged-priority gate "
                            + "on Facet's own handler and the target class dies at startup");
            Matcher priority = PRIORITY_ATTRIBUTE.matcher(arguments);
            assertTrue(priority.find(),
                    raised + " declares no priority: at the default a foreign @Overwrite of "
                            + "its anchor's target closes the merged-priority gate on Facet's "
                            + "own handler and the target class dies at startup");
            assertEquals(RAISED_PRIORITY, Integer.parseInt(priority.group(1)),
                    raised + " must declare the shared raised priority " + RAISED_PRIORITY
                            + ", far above the default other mods overwrite at, so Facet's "
                            + "body anchors pass the merged-priority gate strictly");
        }
    }

    @Test
    void renderGlobalMixinKeepsNoBodyAnchors() throws Exception {
        String text = read(mixinRoot().resolve(Paths.get("core", "terrain", "RenderGlobalMixin.java")));
        assertFalse(BODY_ANCHOR_POINT.matcher(text).find(),
                "RenderGlobalMixin carries a body-anchor injection point again. It sits at the "
                        + "shared overwriting priority " + OVERWRITE_PRIORITY + ", so any "
                        + "foreign @Overwrite of the anchored method at all closes the gate on "
                        + "it and RenderGlobal fails to load; body anchors into RenderGlobal "
                        + "belong in RenderGlobalAnchorMixin, at the raised priority");
        assertFalse(REDIRECT_USE.matcher(text).find(),
                "RenderGlobalMixin carries an @Redirect again. Every @Redirect is a body "
                        + "anchor; body anchors into RenderGlobal belong in "
                        + "RenderGlobalAnchorMixin, at the raised priority");
    }

    @Test
    void theSplitLeftTheOverwriteSideUntouched() throws Exception {
        String text = read(mixinRoot().resolve(Paths.get("core", "terrain", "RenderGlobalMixin.java")));
        Matcher mixin = MIXIN_ANNOTATION.matcher(text);
        assertTrue(mixin.find(), "RenderGlobalMixin carries no class-level @Mixin");
        String arguments = mixin.group(1);
        assertTrue(arguments != null, "RenderGlobalMixin declares no @Mixin arguments");
        Matcher priority = PRIORITY_ATTRIBUTE.matcher(arguments);
        assertTrue(priority.find(), "RenderGlobalMixin declares no priority");
        assertEquals(OVERWRITE_PRIORITY, Integer.parseInt(priority.group(1)),
                "RenderGlobalMixin must stay at the shared overwriting priority "
                        + OVERWRITE_PRIORITY + ": raising it to shelter its former anchors "
                        + "would close the merged-priority gate on foreign injections into "
                        + "its overwritten methods again (the fp2 shape, reversed)");
        int overwrites = 0;
        Matcher uses = OVERWRITE_USE.matcher(text);
        while (uses.find()) {
            overwrites++;
        }
        assertEquals(RENDER_GLOBAL_OVERWRITES, overwrites,
                "the split moved an @Overwrite out of RenderGlobalMixin (or added one): its "
                        + "six overwritten methods are the overwrite side of the gate and stay "
                        + "in the class that sits at the low priority");
    }

    private static String read(Path source) throws Exception {
        return Files.readString(source).replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path mixinRoot() {
        String packagePath = "org/soutalab/facet/forge/mixin";
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(packagePath),
                Paths.get("src/main/java").resolve(packagePath),
                Paths.get("../forge122/src/main/java").resolve(packagePath),
        };
        for (Path candidate : candidates) {
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return candidates[0];
    }

    // ---- execution: the same contract resolved from the compiled classes ----
    // Loading a mixin class would drag the game types it targets, so the
    // annotations Mixin itself reads are resolved from the class-file bytes
    // (RuntimeVisible/InvisibleAnnotations) instead of the source text.

    private static final String[] RAISED_CLASS_RESOURCES = {
            "/org/soutalab/facet/forge/mixin/core/EntityRendererMixin.class",
            "/org/soutalab/facet/forge/mixin/core/TextureMapParallelMixin.class",
            "/org/soutalab/facet/forge/mixin/core/model/ModelLoaderPhaseMixin.class",
            "/org/soutalab/facet/forge/mixin/core/FontRendererMixin.class",
            "/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.class",
    };

    private static final String RENDER_GLOBAL_RESOURCE =
            "/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.class";

    @Test
    void raisedInjectorClassesCarryTheHighPriorityInTheirClassFiles() throws Exception {
        for (String resource : RAISED_CLASS_RESOURCES) {
            Ann mixin = classAnnotation(resource, "Lorg/spongepowered/asm/mixin/Mixin;");
            assertTrue(mixin != null, resource + " carries no @Mixin in its class file");
            assertEquals(RAISED_PRIORITY, mixin.elements().get("priority"),
                    resource + " must merge at the shared raised priority");
        }
    }

    @Test
    void renderGlobalClassFileKeepsNoBodyAnchors() throws Exception {
        java.util.Set<String> bodyPoints =
                java.util.Set.of("INVOKE", "FIELD", "NEW", "JUMP", "CONSTANT");
        for (Ann ann : allMethodAnnotations(RENDER_GLOBAL_RESOURCE)) {
            assertFalse(ann.type().equals(
                            "Lorg/spongepowered/asm/mixin/injection/Redirect;"),
                    "RenderGlobalMixin carries an @Redirect in its class file");
            if (ann.type().equals("Lorg/spongepowered/asm/mixin/injection/At;")) {
                assertFalse(bodyPoints.contains(ann.elements().get("value")),
                        "RenderGlobalMixin carries a body-anchor @At in its class file: "
                                + ann.elements().get("value"));
            }
        }
    }

    @Test
    void renderGlobalClassFileKeepsTheLowPriorityAndItsOverwrites() throws Exception {
        Ann mixin = classAnnotation(RENDER_GLOBAL_RESOURCE,
                "Lorg/spongepowered/asm/mixin/Mixin;");
        assertTrue(mixin != null, "RenderGlobalMixin carries no @Mixin in its class file");
        assertEquals(OVERWRITE_PRIORITY, mixin.elements().get("priority"),
                "RenderGlobalMixin must stay at the shared overwriting priority");
        int overwrites = 0;
        for (Ann ann : methodAnnotations(RENDER_GLOBAL_RESOURCE)) {
            if (ann.type().equals("Lorg/spongepowered/asm/mixin/Overwrite;")) {
                overwrites++;
            }
        }
        assertEquals(RENDER_GLOBAL_OVERWRITES, overwrites,
                "the compiled RenderGlobalMixin carries its six @Overwrite methods");
    }

    // -- minimal class-file annotation reader (no class loading) -------------

    private record Ann(String type, java.util.Map<String, Object> elements) {
    }

    private record ParsedClass(java.util.List<Ann> classAnnotations,
                               java.util.List<Ann> methodAnnotations) {
    }

    private static Ann classAnnotation(String resource, String type) throws Exception {
        for (Ann ann : parse(resource).classAnnotations()) {
            if (ann.type().equals(type)) {
                return ann;
            }
        }
        return null;
    }

    private static java.util.List<Ann> methodAnnotations(String resource) throws Exception {
        return parse(resource).methodAnnotations();
    }

    /** Method annotations flattened through nested annotation values (@At inside @Inject). */
    private static java.util.List<Ann> allMethodAnnotations(String resource) throws Exception {
        java.util.List<Ann> flat = new java.util.ArrayList<>();
        for (Ann ann : methodAnnotations(resource)) {
            flatten(ann, flat);
        }
        return flat;
    }

    private static void flatten(Object value, java.util.List<Ann> out) {
        if (value instanceof Ann ann) {
            out.add(ann);
            ann.elements().values().forEach(v -> flatten(v, out));
        } else if (value instanceof java.util.List<?> list) {
            list.forEach(v -> flatten(v, out));
        }
    }

    private static ParsedClass parse(String resource) throws Exception {
        try (java.io.InputStream in =
                     InjectorPriorityContractTest.class.getResourceAsStream(resource)) {
            assertTrue(in != null, "compiled class not on the test classpath: " + resource);
            java.io.DataInputStream data =
                    new java.io.DataInputStream(new java.io.ByteArrayInputStream(in.readAllBytes()));
            assertEquals(0xCAFEBABE, data.readInt(), resource + " is not a class file");
            data.readUnsignedShort();
            data.readUnsignedShort();
            Object[] pool = readConstantPool(data);
            data.readUnsignedShort();
            data.readUnsignedShort();
            data.readUnsignedShort();
            int interfaces = data.readUnsignedShort();
            data.skipBytes(interfaces * 2);
            skipMembers(data, pool);
            java.util.List<Ann> methods = readMembers(data, pool);
            java.util.List<Ann> clazz = readAttributes(data, pool);
            return new ParsedClass(clazz, methods);
        }
    }

    private static Object[] readConstantPool(java.io.DataInputStream data) throws Exception {
        int count = data.readUnsignedShort();
        Object[] pool = new Object[count];
        for (int i = 1; i < count; i++) {
            int tag = data.readUnsignedByte();
            switch (tag) {
                case 1 -> pool[i] = data.readUTF();
                case 3 -> pool[i] = data.readInt();
                case 4 -> pool[i] = data.readFloat();
                case 5 -> {
                    pool[i] = data.readLong();
                    i++;
                }
                case 6 -> {
                    pool[i] = data.readDouble();
                    i++;
                }
                case 7, 8, 16, 19, 20 -> pool[i] = data.readUnsignedShort();
                case 9, 10, 11, 12, 17, 18 -> data.skipBytes(4);
                case 15 -> data.skipBytes(3);
                default -> throw new IllegalStateException("unknown constant pool tag " + tag);
            }
        }
        return pool;
    }

    private static void skipMembers(java.io.DataInputStream data, Object[] pool)
            throws Exception {
        readMembers(data, pool);
    }

    private static java.util.List<Ann> readMembers(java.io.DataInputStream data, Object[] pool)
            throws Exception {
        java.util.List<Ann> annotations = new java.util.ArrayList<>();
        int members = data.readUnsignedShort();
        for (int i = 0; i < members; i++) {
            data.readUnsignedShort();
            data.readUnsignedShort();
            data.readUnsignedShort();
            annotations.addAll(readAttributes(data, pool));
        }
        return annotations;
    }

    private static java.util.List<Ann> readAttributes(java.io.DataInputStream data,
                                                      Object[] pool) throws Exception {
        java.util.List<Ann> annotations = new java.util.ArrayList<>();
        int attributes = data.readUnsignedShort();
        for (int i = 0; i < attributes; i++) {
            String name = (String) pool[data.readUnsignedShort()];
            int length = data.readInt();
            if (name.equals("RuntimeVisibleAnnotations")
                    || name.equals("RuntimeInvisibleAnnotations")) {
                int count = data.readUnsignedShort();
                for (int a = 0; a < count; a++) {
                    annotations.add(readAnnotation(data, pool));
                }
            } else {
                data.skipBytes(length);
            }
        }
        return annotations;
    }

    private static Ann readAnnotation(java.io.DataInputStream data, Object[] pool)
            throws Exception {
        String type = (String) pool[data.readUnsignedShort()];
        java.util.Map<String, Object> elements = new java.util.LinkedHashMap<>();
        int pairs = data.readUnsignedShort();
        for (int i = 0; i < pairs; i++) {
            String element = (String) pool[data.readUnsignedShort()];
            elements.put(element, readElementValue(data, pool));
        }
        return new Ann(type, elements);
    }

    private static Object readElementValue(java.io.DataInputStream data, Object[] pool)
            throws Exception {
        char tag = (char) data.readUnsignedByte();
        switch (tag) {
            case 'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 's', 'c' -> {
                return pool[data.readUnsignedShort()];
            }
            case 'e' -> {
                data.readUnsignedShort();
                return pool[data.readUnsignedShort()];
            }
            case '@' -> {
                return readAnnotation(data, pool);
            }
            case '[' -> {
                int values = data.readUnsignedShort();
                java.util.List<Object> list = new java.util.ArrayList<>(values);
                for (int i = 0; i < values; i++) {
                    list.add(readElementValue(data, pool));
                }
                return list;
            }
            default -> throw new IllegalStateException("unknown element tag " + tag);
        }
    }
}
