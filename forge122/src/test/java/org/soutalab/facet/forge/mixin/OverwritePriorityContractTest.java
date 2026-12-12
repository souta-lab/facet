package org.soutalab.facet.forge.mixin;

import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.mixin.core.MixinDirection;
import org.soutalab.facet.forge.mixin.features.mipmaps.TextureUtilMixin;
import org.soutalab.facet.forge.util.MipmapHelper;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The coexistence shape of Facet's {@code @Overwrite} methods, pinned after the fp2 startup
 * death (compat leg 1, 2026-11-30). An {@code @Overwrite} does not only replace a method
 * body: it stamps the method with {@code @MixinMerged} carrying the overwriting mixin's
 * priority, and Mixin's prepare phase refuses every foreign body-anchor injection
 * (INVOKE/FIELD/NEW/JUMP/CONSTANT points, and RETURN wrapped in a Shift) whose mixin's
 * priority is not <em>strictly greater</em> than the merged one. The refusal is not a
 * skipped handler - it fails the whole mixin, and with it the target class, so the game
 * dies before the title screen. fp2's {@code MixinRenderGlobal} aimed a Shift/INVOKE
 * handler at {@code RenderGlobal.renderBlockLayer} with the default priority 1000, met
 * Facet's overwrite merged at the same 1000, and {@code RenderGlobal} never loaded.
 * <p>
 * The ruling (COMPAT-FP2-MIXIN-DESIGN-2026-11-30, sections 5 and 6) is asymmetric:
 * mixins that overwrite sit far below the default so default-priority mods pass the
 * gate, and the anchors a foreign handler legitimately aims at are kept as real calls
 * inside the overwritten bodies. These tests hold that shape in source form:
 * <ul>
 * <li>every mixin class carrying an {@code @Overwrite} declares the shared low
 * priority;</li>
 * <li>the total {@code @Overwrite} count matches the registered census - adding an
 * {@code @Overwrite} opens a new coexistence gate and requires a ledger row, so the
 * count may only move deliberately, together with that row;</li>
 * <li>{@code renderBlockLayer} keeps its real call to
 * {@code RenderHelper.disableStandardItemLighting()} - the vanilla body's first call,
 * the anchor fp2's pre-handler aims at, and a call this body genuinely makes. No
 * anchor is ever planted for its own sake; only real calls are preserved.</li>
 * </ul>
 *
 * <p>STRUCTURAL PIN (explicit, per AGENTS.md): the priority/census/anchor pins are
 * shape contracts - the annotation values and the preserved call are what Mixin's
 * prepare phase reads, and the gate refusal only fires in a live launch with a foreign
 * injector present. They are therefore also resolved from the compiled class files
 * below (the bytes Mixin reads), and the two device-free {@code @Overwrite} bodies
 * ({@code MixinDirection.getFacingFromVector}, {@code TextureUtilMixin.blendColors})
 * are executed directly. {@code RenderGlobalMixin}'s overwrites are game-bound and
 * stay structural.
 */
class OverwritePriorityContractTest {

    /** The shared priority of every overwriting mixin: far below the default 1000 other mods carry. */
    private static final int OVERWRITE_PRIORITY = 100;

    /** The default mixin priority, which the gate compares strictly against. */
    private static final int DEFAULT_PRIORITY = 1000;

    /** The registered census of @Overwrite methods (design record section 3.1). */
    private static final int REGISTERED_OVERWRITES = 8;

    /** An @Overwrite used as an annotation: at a line start, not a javadoc mention inside {@code {@code ...}}. */
    private static final Pattern OVERWRITE_USE =
            Pattern.compile("(?m)^\\s*@(?:org\\.spongepowered\\.asm\\.mixin\\.)?Overwrite(?![\\w$])");

    /** The class-level @Mixin annotation, with its argument list when it has one. */
    private static final Pattern MIXIN_ANNOTATION =
            Pattern.compile("(?m)^@Mixin\\s*(?:\\(([^)]*)\\))?");

    private static final Pattern PRIORITY_ATTRIBUTE =
            Pattern.compile("priority\\s*=\\s*(\\d+)");

    @Test
    void everyOverwriteSitsInAMixinDeclaredAtTheSharedLowPriority() throws Exception {
        List<Path> holders = new ArrayList<>();
        for (Path source : mixinSources()) {
            String text = read(source);
            if (!OVERWRITE_USE.matcher(text).find()) {
                continue;
            }
            holders.add(source);
            Matcher mixin = MIXIN_ANNOTATION.matcher(text);
            assertTrue(mixin.find(),
                    source.getFileName() + " carries an @Overwrite but no class-level @Mixin");
            String arguments = mixin.group(1);
            assertTrue(arguments != null,
                    source.getFileName() + " carries an @Overwrite but its @Mixin declares no "
                            + "priority: at the default " + DEFAULT_PRIORITY + " a foreign "
                            + "body-anchor injection into the overwritten method fails prepare "
                            + "unless the injector is strictly above it, and the target class "
                            + "dies with the mixin (the fp2 shape)");
            Matcher priority = PRIORITY_ATTRIBUTE.matcher(arguments);
            assertTrue(priority.find(),
                    source.getFileName() + " carries an @Overwrite but its @Mixin declares no "
                            + "priority: at the default " + DEFAULT_PRIORITY + " a foreign "
                            + "body-anchor injection into the overwritten method fails prepare "
                            + "unless the injector is strictly above it, and the target class "
                            + "dies with the mixin (the fp2 shape)");
            assertEquals(OVERWRITE_PRIORITY, Integer.parseInt(priority.group(1)),
                    source.getFileName() + " must declare the shared overwriting priority "
                            + OVERWRITE_PRIORITY + ", far below the default " + DEFAULT_PRIORITY
                            + " other mods carry, so their injections pass the merged-priority "
                            + "gate strictly");
        }
        assertTrue(holders.size() >= 3,
                "the scan found only " + holders.size() + " @Overwrite holders; discovery is "
                        + "broken, not the tree empty");
    }

    @Test
    void overwriteCountMatchesTheRegisteredCensus() throws Exception {
        int total = 0;
        for (Path source : mixinSources()) {
            Matcher uses = OVERWRITE_USE.matcher(read(source));
            while (uses.find()) {
                total++;
            }
        }
        assertEquals(REGISTERED_OVERWRITES, total,
                "the @Overwrite census moved. An @Overwrite is a new coexistence gate "
                        + "(foreign body-anchor injections into the method must out-priority it "
                        + "or the target class fails to load), so adding or removing one "
                        + "requires a ledger row recording the method, the foreign injections "
                        + "to expect, and whether its anchors are preserved - update the "
                        + "census here together with that row");
    }

    @Test
    void renderBlockLayerKeepsTheVanillaAnchorCall() throws Exception {
        String body = methodBody(read(mixinRoot().resolve(
                        Paths.get("core", "terrain", "RenderGlobalMixin.java"))),
                "public int renderBlockLayer(BlockRenderLayer blockLayerIn, double partialTicks,"
                        + " int pass, Entity entityIn) {");
        assertTrue(body.contains("RenderHelper.disableStandardItemLighting();"),
                "renderBlockLayer must keep its real call to "
                        + "RenderHelper.disableStandardItemLighting(): it is the vanilla "
                        + "body's first call and the anchor foreign pre-handlers (fp2's, "
                        + "measured) aim at with a Shift/INVOKE point. Inside this body it "
                        + "sits immediately before the layer draw, the position of the same "
                        + "meaning as vanilla's head - dropping the call would leave the "
                        + "gate open onto a missing anchor and fail those mixins at "
                        + "prepare instead");
    }

    @Test
    void theDirectionOverwriteExecutesTheVanillaFacingRule() {
        assertEquals(EnumFacing.NORTH, MixinDirection.getFacingFromVector(0, 0, 0),
                "the vanilla quirk: an all-zero vector faces NORTH");
        assertEquals(EnumFacing.UP, MixinDirection.getFacingFromVector(0, 1, 0));
        assertEquals(EnumFacing.DOWN, MixinDirection.getFacingFromVector(0, -1, 0));
        assertEquals(EnumFacing.SOUTH, MixinDirection.getFacingFromVector(0, 0, 1));
        assertEquals(EnumFacing.NORTH, MixinDirection.getFacingFromVector(0, 0, -1));
        assertEquals(EnumFacing.EAST, MixinDirection.getFacingFromVector(1, 0, 0));
        assertEquals(EnumFacing.WEST, MixinDirection.getFacingFromVector(-1, 0, 0));
        assertEquals(EnumFacing.UP, MixinDirection.getFacingFromVector(1, 1, 0),
                "ties resolve Y before X");
        assertEquals(EnumFacing.SOUTH, MixinDirection.getFacingFromVector(1, 0, 1),
                "ties resolve Z before X");
        assertEquals(EnumFacing.WEST, MixinDirection.getFacingFromVector(-2, 1, 1),
                "a strictly largest axis wins over the tie order");
        assertEquals(EnumFacing.DOWN, MixinDirection.getFacingFromVector(0.5f, -3, 2));
    }

    @Test
    void theTextureOverwriteExecutesTheWeightedAverageComposition() throws Exception {
        Method blend = TextureUtilMixin.class.getDeclaredMethod("blendColors",
                int.class, int.class, int.class, int.class, boolean.class);
        blend.setAccessible(true);
        int[][] cases = {
                {0xFF000000, 0xFFFFFFFF, 0xFFFF0000, 0xFF00FF00},
                {0x00000000, 0x80FF0000, 0xFF0000FF, 0x4000FF00},
                {0xFF102030, 0xFF102030, 0xFF102030, 0xFF102030},
        };
        for (int[] c : cases) {
            int expected = MipmapHelper.weightedAverageColor(
                    MipmapHelper.weightedAverageColor(c[0], c[1]),
                    MipmapHelper.weightedAverageColor(c[2], c[3]));
            assertEquals(expected, blend.invoke(null, c[0], c[1], c[2], c[3], true));
            assertEquals(expected, blend.invoke(null, c[0], c[1], c[2], c[3], false),
                    "the overwrite body is the weighted-average composition either way");
        }
        assertEquals(0xFF102030,
                blend.invoke(null, 0xFF102030, 0xFF102030, 0xFF102030, 0xFF102030, true),
                "blending a colour with itself returns that colour");
    }

    @Test
    void compiledOverwriteCensusAndPrioritiesMatchTheSourcePins() throws Exception {
        int total = 0;
        int holders = 0;
        List<String> violations = new ArrayList<>();
        for (Path classFile : mixinPackageClassFiles()) {
            ParsedClass parsed = ParsedClass.parse(Files.readAllBytes(classFile));
            int overwrites = 0;
            for (Set<String> annotations : parsed.methodAnnotations) {
                if (annotations.contains("Lorg/spongepowered/asm/mixin/Overwrite;")) {
                    overwrites++;
                }
            }
            if (overwrites == 0) {
                continue;
            }
            holders++;
            total += overwrites;
            Map<String, Object> mixin = parsed.classAnnotations
                    .get("Lorg/spongepowered/asm/mixin/Mixin;");
            if (mixin == null) {
                violations.add(parsed.internalName + " carries @Overwrite in bytecode "
                        + "but no @Mixin annotation");
                continue;
            }
            Object priority = mixin.get("priority");
            if (!Integer.valueOf(OVERWRITE_PRIORITY).equals(priority)) {
                violations.add(parsed.internalName + " compiles to @Mixin priority "
                        + priority + ", not the shared low " + OVERWRITE_PRIORITY
                        + " a default-priority foreign injector must strictly exceed");
            }
        }
        assertTrue(violations.isEmpty(), String.join("\n", violations));
        assertTrue(holders >= 3,
                "bytecode scan found only " + holders + " @Overwrite holders; discovery is broken");
        assertEquals(REGISTERED_OVERWRITES, total,
                "the compiled @Overwrite census must match the registered census");
        assertTrue(OVERWRITE_PRIORITY < DEFAULT_PRIORITY,
                "the shared overwriting priority must sit strictly below the default "
                        + "foreign injectors carry, or the merged-priority gate refuses them");
    }

    @Test
    void compiledRenderGlobalKeepsTheAnchorCallAndItsOverwrites() throws Exception {
        Set<String> utf8;
        try (java.io.InputStream in = OverwritePriorityContractTest.class
                .getResourceAsStream("/org/soutalab/facet/forge/mixin/core/terrain/"
                        + "RenderGlobalMixin.class")) {
            assertTrue(in != null, "compiled RenderGlobalMixin not on the test classpath");
            utf8 = ParsedClass.parse(in.readAllBytes()).utf8;
        }
        assertTrue(utf8.contains("renderBlockLayer"),
                "the compiled overwrite seat must be present");
        assertTrue(utf8.contains("disableStandardItemLighting"),
                "the compiled body must keep the vanilla anchor call foreign "
                        + "pre-handlers aim at");
        assertTrue(utf8.contains("net/minecraft/client/renderer/RenderHelper"),
                "the anchor call must resolve to RenderHelper, not a same-named stub");
    }

    /** Every {@code .class} file under the mixin package, across classpath roots. */
    private static List<Path> mixinPackageClassFiles() throws IOException {
        String packagePath = "org/soutalab/facet/forge/mixin";
        Enumeration<URL> roots = OverwritePriorityContractTest.class.getClassLoader()
                .getResources(packagePath);
        List<Path> files = new ArrayList<>();
        while (roots.hasMoreElements()) {
            URL root = roots.nextElement();
            assertEquals("file", root.getProtocol(),
                    "mixin package root is not a directory on disk: " + root);
            Path rootPath = new File(root.getPath()).toPath();
            try (Stream<Path> walk = Files.walk(rootPath)) {
                walk.filter(path -> path.getFileName().toString().endsWith(".class"))
                        .forEach(files::add);
            }
        }
        assertTrue(files.size() >= 50,
                "bytecode scan found only " + files.size() + " class files; discovery is broken");
        return files;
    }

    /** The smallest class-file reader that resolves annotations and their values. */
    private static final class ParsedClass {
        final String internalName;
        final Set<String> utf8;
        final Map<String, Map<String, Object>> classAnnotations;
        final List<Set<String>> methodAnnotations;

        private ParsedClass(String internalName, Set<String> utf8,
                            Map<String, Map<String, Object>> classAnnotations,
                            List<Set<String>> methodAnnotations) {
            this.internalName = internalName;
            this.utf8 = utf8;
            this.classAnnotations = classAnnotations;
            this.methodAnnotations = methodAnnotations;
        }

        static ParsedClass parse(byte[] bytes) throws IOException {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
            if (in.readInt() != 0xCAFEBABE) {
                throw new IOException("not a class file");
            }
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int count = in.readUnsignedShort();
            String[] utf8 = new String[count];
            Object[] constants = new Object[count];
            int[] classNameIndex = new int[count];
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> {
                        byte[] data = new byte[in.readUnsignedShort()];
                        in.readFully(data);
                        utf8[i] = new String(data, "UTF-8");
                        constants[i] = utf8[i];
                    }
                    case 3 -> constants[i] = in.readInt();
                    case 4 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        i++;
                    }
                    case 7 -> classNameIndex[i] = in.readUnsignedShort();
                    case 8, 16, 19, 20 -> in.skipBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 15 -> in.skipBytes(3);
                    default -> throw new IOException("unknown constant pool tag " + tag);
                }
            }
            String[] resolved = utf8.clone();
            for (int i = 1; i < count; i++) {
                if (classNameIndex[i] != 0) {
                    resolved[i] = utf8[classNameIndex[i]];
                }
            }
            in.readUnsignedShort(); // class access flags
            String internalName = resolved[in.readUnsignedShort()];
            in.readUnsignedShort(); // super class
            int interfaces = in.readUnsignedShort();
            for (int i = 0; i < interfaces; i++) {
                in.readUnsignedShort();
            }
            skipMembers(in, resolved, constants, null); // fields
            List<Set<String>> methods = new ArrayList<>();
            skipMembers(in, resolved, constants, methods);
            Map<String, Map<String, Object>> classAnnotations =
                    readAttributes(in, resolved, constants);
            Set<String> allUtf8 = new HashSet<>();
            for (String entry : utf8) {
                if (entry != null) {
                    allUtf8.add(entry);
                }
            }
            return new ParsedClass(internalName, allUtf8, classAnnotations, methods);
        }

        private static void skipMembers(DataInputStream in, String[] utf8,
                                        Object[] constants,
                                        List<Set<String>> methodAnnotations)
                throws IOException {
            int count = in.readUnsignedShort();
            for (int i = 0; i < count; i++) {
                in.readUnsignedShort(); // access
                in.readUnsignedShort(); // name
                in.readUnsignedShort(); // descriptor
                Map<String, Map<String, Object>> annotations =
                        readAttributes(in, utf8, constants);
                if (methodAnnotations != null) {
                    methodAnnotations.add(annotations.keySet());
                }
            }
        }

        private static Map<String, Map<String, Object>> readAttributes(
                DataInputStream in, String[] utf8, Object[] constants) throws IOException {
            Map<String, Map<String, Object>> annotations = new HashMap<>();
            int count = in.readUnsignedShort();
            for (int i = 0; i < count; i++) {
                String attributeName = utf8[in.readUnsignedShort()];
                int length = in.readInt();
                if ("RuntimeVisibleAnnotations".equals(attributeName)
                        || "RuntimeInvisibleAnnotations".equals(attributeName)) {
                    byte[] info = new byte[length];
                    in.readFully(info);
                    DataInputStream annotationIn =
                            new DataInputStream(new ByteArrayInputStream(info));
                    int numAnnotations = annotationIn.readUnsignedShort();
                    for (int a = 0; a < numAnnotations; a++) {
                        String type = utf8[annotationIn.readUnsignedShort()];
                        int pairs = annotationIn.readUnsignedShort();
                        Map<String, Object> values = new HashMap<>();
                        for (int pair = 0; pair < pairs; pair++) {
                            String element = utf8[annotationIn.readUnsignedShort()];
                            values.put(element, readElementValue(annotationIn, utf8, constants));
                        }
                        annotations.put(type, values);
                    }
                } else {
                    in.skipBytes(length);
                }
            }
            return annotations;
        }

        private static Object readElementValue(DataInputStream in, String[] utf8,
                                               Object[] constants) throws IOException {
            int tag = in.readUnsignedByte();
            switch ((char) tag) {
                case 'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 's' -> {
                    return constants[in.readUnsignedShort()];
                }
                case 'e' -> {
                    in.readUnsignedShort();
                    return utf8[in.readUnsignedShort()];
                }
                case 'c' -> {
                    return utf8[in.readUnsignedShort()];
                }
                case '@' -> {
                    in.readUnsignedShort(); // nested annotation type
                    int pairs = in.readUnsignedShort();
                    for (int i = 0; i < pairs; i++) {
                        in.readUnsignedShort();
                        readElementValue(in, utf8, constants);
                    }
                    return null;
                }
                case '[' -> {
                    int values = in.readUnsignedShort();
                    List<Object> out = new ArrayList<>();
                    for (int i = 0; i < values; i++) {
                        out.add(readElementValue(in, utf8, constants));
                    }
                    return out;
                }
                default -> throw new IOException(
                        "unknown annotation element tag " + (char) tag);
            }
        }
    }

    /** Every mixin source under the mixin package, in path order. */
    private static List<Path> mixinSources() throws Exception {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(mixinRoot())) {
            walk.filter(path -> path.toString().endsWith(".java")).sorted().forEach(sources::add);
        }
        assertTrue(sources.size() >= 50,
                "the scan found only " + sources.size() + " mixin sources; discovery is "
                        + "broken, not the tree empty");
        return sources;
    }

    private static String read(Path source) throws Exception {
        return Files.readString(source).replace("\r\n", "\n");
    }

    /** One method's body, from its declaration to its closing brace at mixin-member indent. */
    private static String methodBody(String source, String declaration) {
        int start = source.indexOf(declaration);
        assertTrue(start >= 0, declaration + " is declared");
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, declaration + " closes");
        return source.substring(start, end);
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
}
