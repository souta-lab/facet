package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * A mixin class may not let a static field with an initializer be the last
 * initializer-bearing field in its declaration order while the class also has an
 * instance field with an initializer.
 * <p>
 * Why this shape is load-bearing: Mixin does not copy a mixin class's constructor into
 * the target. It extracts the field initializers from the compiled {@code <init>} by
 * source line range ({@code MixinTargetContext.findInitialiser} over
 * {@code Constructor.getRange} and {@code InsnRange.apply}): the range runs from the
 * line of the {@code super()} call to the line current at the {@code RETURN}, and only
 * instructions whose lines fall <em>outside</em> that range are collected. When no line
 * number node sits between the last {@code PUTFIELD} and the {@code RETURN}, the range
 * collapses to the {@code super()} line alone and every field initializer (all on later
 * lines) is collected. But javac attributes the synthetic default constructor's
 * {@code RETURN} to the line of the last initializer-bearing field in declaration
 * order - static fields included, even though their initializers live in
 * {@code <clinit>}. If that last field is static, its line lands on the {@code <init>}
 * {@code RETURN}, a line node is emitted there, the range widens to cover every
 * instance initializer line, the extracted initialiser is empty, and
 * {@code applyInitialisers} skips it without a word: the field stays null in every
 * merged instance.
 * <p>
 * This is not hypothetical. The fp2 anchor split moved {@code RenderGlobalMixin}'s
 * entity-gatherer field (an instance initializer, the file's last one) into
 * {@code RenderGlobalAnchorMixin}, leaving the static {@code facet$markSections} as
 * the last initializer-bearing field; {@code facet$blockLayersSeen} was then never
 * initialized and the first {@code renderBlockLayer} call threw an NPE in every client
 * run (see BLOCKLAYER-NPE-DISCRIM-2026-11-30). The field is now assigned in the class's
 * {@code <init>} injection instead. This test pins the shape so the next field move
 * cannot silently reintroduce it: in a {@code @Mixin} class, either assign instance
 * state from a {@code <init>} injection, or keep the last initializer-bearing field an
 * instance field.
 *
 * <p>STRUCTURAL PIN (explicit, per AGENTS.md): the census below is a source-shape
 * contract - the declaration order itself is what Mixin's line-range extraction reads,
 * and the merge that would drop an initializer only happens inside a live game launch,
 * so no device-free execution can judge it. The seats that can execute do: the
 * production discovery predicate ({@link MixinClassValidator#isMixinClass(ClassNode)})
 * that decides which classes are mixins at all, its folder scan, and the compiled
 * constant pool of the regression instance ({@code RenderGlobalMixin}'s
 * {@code <init>}-injection assignment).
 */
class MixinInitialiserShapeContractTest {

    /** One initializer-bearing field declaration at class-body depth, in file order. */
    private record InitField(boolean isStatic, String declaration, int line) {
    }

    @Test
    void noMixinClassEndsItsInitializersWithAStaticField() throws Exception {
        List<Path> sources = javaFiles(mixinRoot());
        int mixinClasses = 0;
        int classesWithInstanceInitializers = 0;
        List<String> violations = new ArrayList<>();
        for (Path source : sources) {
            String text = read(source);
            if (!isMixinClass(text)) {
                continue;
            }
            mixinClasses++;
            List<InitField> initFields = initializerFields(text);
            List<InitField> instance = initFields.stream().filter(field -> !field.isStatic()).toList();
            if (instance.isEmpty()) {
                continue;
            }
            classesWithInstanceInitializers++;
            InitField last = initFields.get(initFields.size() - 1);
            if (last.isStatic()) {
                violations.add(source.getFileName() + ": instance initializer(s) " + instance
                        + " are shadowed by the later static initializer at line " + last.line()
                        + " (" + last.declaration() + "); Mixin's line-range extraction would"
                        + " silently drop every instance initializer in this class");
            }
        }
        assertTrue(mixinClasses > 50, "scan found only " + mixinClasses + " @Mixin classes; the scan is broken");
        assertTrue(classesWithInstanceInitializers > 0,
                "scan found no @Mixin class with an instance field initializer; the scan is broken");
        if (!violations.isEmpty()) {
            fail(String.join("\n", violations));
        }
    }

    @Test
    void mixinDiscoveryPredicateRecognisesOnlyTheMixinAnnotation() {
        ClassNode bare = new ClassNode();
        assertFalse(MixinClassValidator.isMixinClass(bare),
                "a class node with no annotations is not a mixin");
        ClassNode empty = new ClassNode();
        empty.invisibleAnnotations = new ArrayList<>();
        assertFalse(MixinClassValidator.isMixinClass(empty));
        ClassNode other = new ClassNode();
        other.invisibleAnnotations = new ArrayList<AnnotationNode>(List.of(
                new AnnotationNode("Lorg/spongepowered/asm/mixin/Unique;")));
        assertFalse(MixinClassValidator.isMixinClass(other),
                "@Unique alone does not make a class a mixin");
        ClassNode visibleOnly = new ClassNode();
        visibleOnly.visibleAnnotations = new ArrayList<AnnotationNode>(List.of(
                new AnnotationNode("Lorg/spongepowered/asm/mixin/Mixin;")));
        assertFalse(MixinClassValidator.isMixinClass(visibleOnly),
                "discovery reads the invisible (CLASS-retention) annotations Mixin writes; "
                        + "a visible-only @Mixin is not what the plugin registers");
        ClassNode mixin = new ClassNode();
        mixin.invisibleAnnotations = new ArrayList<AnnotationNode>(List.of(
                new AnnotationNode("Lorg/spongepowered/asm/mixin/Unique;"),
                new AnnotationNode("Lorg/spongepowered/asm/mixin/Mixin;")));
        assertTrue(MixinClassValidator.isMixinClass(mixin),
                "the census scope is exactly the classes this predicate accepts");
    }

    @Test
    void mixinFolderScanFindsNothingInAnEmptyOrClasslessTree(@TempDir Path dir) throws Exception {
        assertEquals(List.of(), MixinClassValidator.scanMixinFolder(dir));
        Files.writeString(dir.resolve("NotAClass.java"), "class NotAClass {}");
        Files.createDirectories(dir.resolve("nested"));
        Files.writeString(dir.resolve("nested").resolve("notes.txt"), "no mixins here");
        assertEquals(List.of(), MixinClassValidator.scanMixinFolder(dir),
                "the scan only ever returns compiled @Mixin classes");
        assertFalse(MixinClassValidator.isMixinClass(dir.resolve("missing.class")),
                "an unreadable class file is refused, not treated as a mixin");
    }

    @Test
    void theRegressionInstanceAssignsItsSetFromTheInitInjection() throws Exception {
        // Bytecode resolution of the BLOCKLAYER-NPE regression seat: the field exists,
        // the <init> injection target is named, and the LinkedHashSet construction the
        // injection performs is in the compiled class Mixin merges.
        java.util.Set<String> utf8 = constantPoolUtf8(readClassBytes(
                "/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.class"));
        assertTrue(utf8.contains("facet$blockLayersSeen"),
                "RenderGlobalMixin must still carry the field that was left null");
        assertTrue(utf8.contains("<init>"),
                "the assignment seat is the <init> injection, not a field initializer");
        assertTrue(utf8.contains("java/util/LinkedHashSet"),
                "the <init> injection constructs the set the field initializer used to");
        assertTrue(utf8.contains("facet$markSections"),
                "the later static initializer that caused the collapse is still present, "
                        + "so the shape hazard this census guards is still live in this class");
    }

    private static byte[] readClassBytes(String resource) throws Exception {
        try (java.io.InputStream in = MixinInitialiserShapeContractTest.class
                .getResourceAsStream(resource)) {
            assertNotNull(in, "compiled class not on the test classpath: " + resource);
            return in.readAllBytes();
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

    /** A top-level class in the mixin package carrying @Mixin (the plugin registers only those). */
    private static boolean isMixinClass(String text) {
        String stripped = stripCommentsAndLiterals(text);
        int mixin = stripped.indexOf("@Mixin");
        int type = stripped.indexOf(" class ");
        return mixin >= 0 && type > mixin;
    }

    /**
     * The initializer-bearing field declarations of the top-level class body, in
     * declaration order. Members are split at class-body depth: a member ends at a
     * depth-1 {@code ;}, or at a depth-1 block (method body - skipped; a block that
     * follows a top-level {@code =} is a field's array / anonymous-class / lambda
     * initializer, and the member then runs on to its {@code ;}).
     */
    private static List<InitField> initializerFields(String text) {
        String s = stripCommentsAndLiterals(text);
        int classOpen = s.indexOf('{', Math.max(0, s.indexOf(" class ")));
        List<InitField> fields = new ArrayList<>();
        if (classOpen < 0) {
            return fields;
        }
        int depth = 1;
        int memberStart = classOpen + 1;
        int i = memberStart;
        while (i < s.length() && depth >= 1) {
            char c = s.charAt(i);
            if (c == '{') {
                if (depth == 1 && !hasTopLevelEquals(s, memberStart, i)) {
                    // Method / initializer block: skip to its close; the member ends there.
                    i = skipBlock(s, i);
                    memberStart = i;
                    continue;
                }
                depth++;
            } else if (c == '}') {
                // A block that closes back to class-body depth here belongs to a
                // field's own initializer (array / anonymous class / lambda): the
                // member runs on to its ';', so memberStart must not move. Method
                // bodies never reach this branch - they are skipped whole above.
                depth--;
                if (depth == 0) {
                    break;
                }
            } else if (c == ';' && depth == 1) {
                addField(fields, text, s, memberStart, i);
                memberStart = i + 1;
            }
            i++;
        }
        return fields;
    }

    /** Records the member if it is a field declaration carrying a top-level initializer. */
    private static void addField(List<InitField> fields, String original, String stripped, int from, int to) {
        String member = stripped.substring(from, to);
        // Skip leading annotations (@Name with an optional balanced argument list).
        int p = 0;
        while (true) {
            while (p < member.length() && Character.isWhitespace(member.charAt(p))) {
                p++;
            }
            if (p < member.length() && member.charAt(p) == '@') {
                p++;
                while (p < member.length() && (Character.isJavaIdentifierPart(member.charAt(p)) || member.charAt(p) == '.')) {
                    p++;
                }
                while (p < member.length() && Character.isWhitespace(member.charAt(p))) {
                    p++;
                }
                if (p < member.length() && member.charAt(p) == '(') {
                    int parens = 0;
                    while (p < member.length()) {
                        char c = member.charAt(p++);
                        if (c == '(') {
                            parens++;
                        } else if (c == ')' && --parens == 0) {
                            break;
                        }
                    }
                }
            } else {
                break;
            }
        }
        String declaration = member.substring(p).strip();
        // A '(' before the first top-level '=' means a method declaration, not a field.
        int parens = 0;
        boolean hasInitializer = false;
        for (int k = 0; k < declaration.length(); k++) {
            char c = declaration.charAt(k);
            if (c == '(') {
                if (parens == 0 && !hasInitializer) {
                    return;
                }
                parens++;
            } else if (c == ')') {
                parens--;
            } else if (c == '=' && parens == 0) {
                hasInitializer = true;
            }
        }
        if (!hasInitializer) {
            return;
        }
        boolean isStatic = declaration.matches("(?s).*\\bstatic\\b.*");
        int line = 1;
        for (int k = 0; k < from + p && k < original.length(); k++) {
            if (original.charAt(k) == '\n') {
                line++;
            }
        }
        String oneLine = declaration.replaceAll("\\s+", " ");
        fields.add(new InitField(isStatic, oneLine.length() > 80 ? oneLine.substring(0, 80) + "..." : oneLine, line));
    }

    /** Whether the member text in [from, to) holds an '=' outside any parentheses. */
    private static boolean hasTopLevelEquals(String s, int from, int to) {
        int parens = 0;
        for (int k = from; k < to; k++) {
            char c = s.charAt(k);
            if (c == '(') {
                parens++;
            } else if (c == ')') {
                parens--;
            } else if (c == '=' && parens == 0) {
                return true;
            }
        }
        return false;
    }

    /** The index just past the block that opens at {@code open}. */
    private static int skipBlock(String s, int open) {
        int depth = 0;
        int i = open;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return i;
    }

    /** Comments and literal contents blanked to spaces, newlines (and so offsets) preserved. */
    private static String stripCommentsAndLiterals(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                while (i < text.length() && text.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < text.length() && !(text.charAt(i) == '*' && i + 1 < text.length() && text.charAt(i + 1) == '/')) {
                    out.append(text.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < text.length()) {
                    out.append("  ");
                    i += 2;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(' ');
                i++;
                while (i < text.length() && text.charAt(i) != quote) {
                    if (text.charAt(i) == '\\' && i + 1 < text.length()) {
                        out.append("  ");
                        i += 2;
                    } else {
                        out.append(text.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
                if (i < text.length()) {
                    out.append(' ');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static List<Path> javaFiles(Path root) throws Exception {
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return files;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(path -> path.getFileName().toString().endsWith(".java")).forEach(files::add);
        }
        files.sort(null);
        return files;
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
}
