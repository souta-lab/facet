package org.soutalab.facet.gradle.remapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the conversion core against a miniature of the real setup: a "Minecraft" jar
 * holding one deobfuscated class, a TSRG file that renames it, and an input jar whose
 * classes use it.
 *
 * <p>The TSRG fixture deliberately writes its field line the way TSRG v1 does, with no
 * descriptor. The field can only come out renamed if the descriptor completion step ran,
 * which is the behaviour the production build depends on just as much.
 */
class ReobfuscateCodeAndMixinsTaskTest {

    private static final String TSRG = """
            com/example/Deobf com/example/Srg
            \tfieldDeobf field_0001_a
            \tmethodDeobf ()V func_0002_b
            """;

    /**
     * Adds a field the Minecraft jar's class does not declare. The descriptor completion
     * step has nothing to complete it from, so the member can only be dropped — the case
     * the skip tally exists to make visible.
     */
    private static final String TSRG_WITH_GHOST_FIELD = """
            com/example/Deobf com/example/Srg
            \tfieldDeobf field_0001_a
            \tghostField field_0003_c
            \tmethodDeobf ()V func_0002_b
            """;

    @TempDir
    Path dir;

    @Test
    void renamesClassesAndMembers() throws IOException {
        Path out = run(fixture(false, false), "out.jar");

        Map<String, byte[]> entries = readEntries(out);
        assertTrue(entries.containsKey("com/example/Srg.class"), "renamed class entry is present");
        assertFalse(entries.containsKey("com/example/Deobf.class"), "development class entry is gone");

        List<String> references = memberReferences(entries.get("com/example/User.class"));
        assertTrue(references.contains("field com/example/Srg field_0001_a Ljava/lang/String;"),
                "field reference renamed, descriptor completed from the Minecraft jar: " + references);
        assertTrue(references.contains("method com/example/Srg func_0002_b ()V"),
                "method reference renamed: " + references);

        List<String> declared = declaredMembers(entries.get("com/example/Srg.class"));
        assertTrue(declared.contains("field field_0001_a Ljava/lang/String;"), "own field renamed: " + declared);
        assertTrue(declared.contains("method func_0002_b ()V"), "own method renamed: " + declared);

        assertArrayEquals("payload".getBytes(StandardCharsets.UTF_8), entries.get("data.txt"),
                "non-class files are copied byte for byte");
    }

    @Test
    void descriptorIncompleteFieldIsCountedNotSilentlyDropped() throws IOException {
        Fixture fixture = fixture(false, false, TSRG_WITH_GHOST_FIELD);
        Path out = dir.resolve("out.jar");
        ReobfuscateCodeAndMixinsTask.DescriptorSkipTally skips =
                ReobfuscateCodeAndMixinsTask.remapAndNormalize(
                        fixture.inputJar(), fixture.mappingsFile(), fixture.minecraftJar(), List.of(), out);

        assertEquals(1, skips.total(), "the ghost field is dropped exactly once");
        assertEquals(1, skips.fieldSkips());
        assertEquals(0, skips.methodSkips());
        assertEquals("facet-remapper: descriptor-incomplete skips: 1 (fields: 1, methods: 0)",
                skips.summaryLine(), "the logged line names the count");

        // The members whose descriptors did complete are renamed as usual.
        List<String> declared = declaredMembers(readEntries(out).get("com/example/Srg.class"));
        assertTrue(declared.contains("field field_0001_a Ljava/lang/String;"), "own field renamed: " + declared);
        assertTrue(declared.contains("method func_0002_b ()V"), "own method renamed: " + declared);
        assertFalse(declared.toString().contains("field_0003_c"),
                "the dropped field is not renamed into the output: " + declared);
    }

    @Test
    void completeMembersAreNotCounted() throws IOException {
        Fixture fixture = fixture(false, false);
        ReobfuscateCodeAndMixinsTask.DescriptorSkipTally skips =
                ReobfuscateCodeAndMixinsTask.remapAndNormalize(
                        fixture.inputJar(), fixture.mappingsFile(), fixture.minecraftJar(),
                        List.of(), dir.resolve("out.jar"));

        assertEquals(0, skips.total());
        assertEquals("facet-remapper: descriptor-incomplete skips: 0 (fields: 0, methods: 0)",
                skips.summaryLine(), "the zero form is what acceptance greps for");
    }

    @Test
    void tallyCountsFieldsAndMethodsSeparately() {
        ReobfuscateCodeAndMixinsTask.DescriptorSkipTally skips =
                new ReobfuscateCodeAndMixinsTask.DescriptorSkipTally();
        skips.recordFieldSkip();
        skips.recordFieldSkip();
        skips.recordMethodSkip();
        skips.recordMethodSkip();
        skips.recordMethodSkip();

        assertEquals(2, skips.fieldSkips());
        assertEquals(3, skips.methodSkips());
        assertEquals(5, skips.total());
        assertEquals("facet-remapper: descriptor-incomplete skips: 5 (fields: 2, methods: 3)",
                skips.summaryLine());
    }

    @Test
    void outputDoesNotDependOnInputOrderOrTimestamps() throws IOException {
        Path first = run(fixture(false, false), "first.jar");
        Path second = run(fixture(false, false), "second.jar");
        Path shuffled = run(fixture(false, true), "shuffled.jar");

        assertEquals(sha256(first), sha256(second), "same input, same bytes");
        assertEquals(sha256(first), sha256(shuffled),
                "entry order, entry timestamps and a directory entry in the input change nothing");
    }

    @Test
    void entriesCarryTheFixedTimestampAndNoDirectories() throws IOException {
        Path out = run(fixture(true, true), "out.jar");

        try (ZipFile zip = new ZipFile(out.toFile())) {
            Enumeration<? extends ZipEntry> names = zip.entries();
            assertTrue(names.hasMoreElements());
            assertEquals("META-INF/MANIFEST.MF", names.nextElement().getName(),
                    "manifest leads even though the input listed it last");
            while (names.hasMoreElements()) {
                ZipEntry entry = names.nextElement();
                assertFalse(entry.isDirectory(), "no directory entries: " + entry.getName());
                assertEquals(LocalDateTime.of(1980, 1, 1, 0, 0, 0), entry.getTimeLocal(),
                        "fixed timestamp on " + entry.getName());
            }
        }
    }

    @Test
    void remapsMixinShadowAndInjectAnnotationsToSrgNames() throws IOException {
        // R-321 / #453: verify TinyRemapper + MixinExtension remaps @Mixin/@Shadow/@Inject targets.
        Path minecraftJar = dir.resolve("minecraft-mixin.jar");
        writeJar(minecraftJar,
                List.of(Map.entry("com/example/Deobf.class", deobfClassBytes())),
                1_700_000_000_000L);
        Path mappings = dir.resolve("mappings-mixin.tsrg");
        Files.writeString(mappings, TSRG);

        Path inputJar = dir.resolve("input-mixin.jar");
        writeJar(inputJar, List.of(
                Map.entry("com/example/Deobf.class", deobfClassBytes()),
                Map.entry("com/example/DeobfMixin.class", mixinClassBytes())
        ), 1_700_000_000_000L);

        Path out = dir.resolve("out-mixin.jar");
        ReobfuscateCodeAndMixinsTask.remapAndNormalize(inputJar, mappings, minecraftJar, List.of(), out);

        Map<String, byte[]> entries = readEntries(out);
        byte[] remappedMixin = entries.get("com/example/DeobfMixin.class");
        assertNotNull(remappedMixin, "remapped mixin class must be present");

        List<String> members = declaredMembers(remappedMixin);
        assertTrue(members.contains("field field_0001_a Ljava/lang/String;"),
                "@Shadow field must remap to SRG name: " + members);

        List<String> injectTargets = new ArrayList<>();
        new ClassReader(remappedMixin).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public org.objectweb.asm.AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                        if ("Lorg/spongepowered/asm/mixin/injection/Inject;".equals(desc)) {
                            return new org.objectweb.asm.AnnotationVisitor(Opcodes.ASM9) {
                                @Override
                                public org.objectweb.asm.AnnotationVisitor visitArray(String arrName) {
                                    if ("method".equals(arrName)) {
                                        return new org.objectweb.asm.AnnotationVisitor(Opcodes.ASM9) {
                                            @Override
                                            public void visit(String n, Object value) {
                                                injectTargets.add(String.valueOf(value));
                                            }
                                        };
                                    }
                                    return null;
                                }
                            };
                        }
                        return null;
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        assertTrue(injectTargets.stream().anyMatch(t -> t.contains("func_0002_b")),
                "@Inject method target must remap to SRG name: " + injectTargets);
    }

    private static byte[] mixinClassBytes() {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
                "com/example/DeobfMixin", null, "java/lang/Object", null);
        org.objectweb.asm.AnnotationVisitor mixinAnn =
                writer.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false);
        org.objectweb.asm.AnnotationVisitor valueArr = mixinAnn.visitArray("value");
        valueArr.visit(null, org.objectweb.asm.Type.getObjectType("com/example/Deobf"));
        valueArr.visitEnd();
        mixinAnn.visitEnd();

        FieldVisitor fv = writer.visitField(Opcodes.ACC_PRIVATE, "fieldDeobf", "Ljava/lang/String;", null, null);
        fv.visitAnnotation("Lorg/spongepowered/asm/mixin/Shadow;", false).visitEnd();
        fv.visitEnd();

        MethodVisitor mv = writer.visitMethod(Opcodes.ACC_PRIVATE, "onMethod", "()V", null, null);
        org.objectweb.asm.AnnotationVisitor injectAnn =
                mv.visitAnnotation("Lorg/spongepowered/asm/mixin/injection/Inject;", false);
        org.objectweb.asm.AnnotationVisitor methodArr = injectAnn.visitArray("method");
        methodArr.visit(null, "methodDeobf()V");
        methodArr.visitEnd();
        org.objectweb.asm.AnnotationVisitor atArr = injectAnn.visitArray("at");
        org.objectweb.asm.AnnotationVisitor atAnn = atArr.visitAnnotation(null,
                "Lorg/spongepowered/asm/mixin/injection/At;");
        atAnn.visit("value", "HEAD");
        atAnn.visitEnd();
        atArr.visitEnd();
        injectAnn.visitEnd();
        mv.visitCode();
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    // Fixture construction

    private record Fixture(Path inputJar, Path mappingsFile, Path minecraftJar) {
    }

    private Fixture fixture(boolean withManifest, boolean shuffled) throws IOException {
        return fixture(withManifest, shuffled, TSRG);
    }

    private Fixture fixture(boolean withManifest, boolean shuffled, String tsrg) throws IOException {
        String tag = (withManifest ? "m" : "-") + (shuffled ? "s" : "-")
                + Integer.toHexString(tsrg.hashCode());
        Path minecraftJar = dir.resolve("minecraft-" + tag + ".jar");
        writeJar(minecraftJar,
                List.of(Map.entry("com/example/Deobf.class", deobfClassBytes())),
                1_700_000_000_000L);

        Path mappings = dir.resolve("mappings-" + tag + ".tsrg");
        Files.writeString(mappings, tsrg);

        List<Map.Entry<String, byte[]>> entries = new ArrayList<>();
        entries.add(Map.entry("com/example/User.class", userClassBytes()));
        entries.add(Map.entry("com/example/Deobf.class", deobfClassBytes()));
        entries.add(Map.entry("data.txt", "payload".getBytes(StandardCharsets.UTF_8)));
        if (withManifest) {
            entries.add(Map.entry("META-INF/MANIFEST.MF",
                    "Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8)));
        }
        long writtenAt = 1_700_000_000_000L;
        if (shuffled) {
            Collections.reverse(entries);
            entries.add(Map.entry("com/example/", new byte[0]));
            writtenAt = 1_600_000_000_000L;
        }
        Path inputJar = dir.resolve("input-" + tag + ".jar");
        writeJar(inputJar, entries, writtenAt);
        return new Fixture(inputJar, mappings, minecraftJar);
    }

    private Path run(Fixture fixture, String outputName) throws IOException {
        Path out = dir.resolve(outputName);
        ReobfuscateCodeAndMixinsTask.remapAndNormalize(
                fixture.inputJar(), fixture.mappingsFile(), fixture.minecraftJar(), List.of(), out);
        return out;
    }

    private static byte[] deobfClassBytes() {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/example/Deobf", null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PUBLIC, "fieldDeobf", "Ljava/lang/String;", null, null).visitEnd();
        MethodVisitor init = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, "methodDeobf", "()V", null, null);
        method.visitCode();
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] userClassBytes() {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/example/User", null, "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "use", "(Lcom/example/Deobf;)V", null, null);
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, "com/example/Deobf", "fieldDeobf", "Ljava/lang/String;");
        method.visitInsn(Opcodes.POP);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "com/example/Deobf", "methodDeobf", "()V", false);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    // Reading results back

    private static Map<String, byte[]> readEntries(Path jar) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> names = zip.entries();
            while (names.hasMoreElements()) {
                ZipEntry entry = names.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    entries.put(entry.getName(), in.readAllBytes());
                }
            }
        }
        return entries;
    }

    private static List<String> memberReferences(byte[] classBytes) {
        List<String> references = new ArrayList<>();
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                        references.add("field " + owner + " " + name + " " + descriptor);
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name,
                                                String descriptor, boolean isInterface) {
                        references.add("method " + owner + " " + name + " " + descriptor);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return references;
    }

    private static List<String> declaredMembers(byte[] classBytes) {
        List<String> members = new ArrayList<>();
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public FieldVisitor visitField(int access, String name, String descriptor,
                                           String signature, Object value) {
                members.add("field " + name + " " + descriptor);
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                members.add("method " + name + " " + descriptor);
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return members;
    }

    private static void writeJar(Path jar, List<Map.Entry<String, byte[]>> entries, long entryTime) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (Map.Entry<String, byte[]> entry : entries) {
                ZipEntry zipEntry = new ZipEntry(entry.getKey());
                zipEntry.setTime(entryTime);
                out.putNextEntry(zipEntry);
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        byte[] hash = digest.digest(Files.readAllBytes(file));
        StringBuilder out = new StringBuilder();
        for (byte b : hash) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }
}
