package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The D-V040-2 boundary, mechanically: the pack engine (the shader interpretation tree and
 * the Vulkan pack executor) never references the Lane 3 converter tree. Semantics may be
 * shared by contract; code and execution paths may not (weather contract ruling section 3).
 * <p>
 * This is a banned-identifier contract - the code's shape is the contract, per
 * AGENTS.md - so it is judged on the compiled classes' constant pools rather
 * than source text: every type, method, field, and string reference the pack
 * engine actually links against is in there, including references a source
 * scan would miss (fully-qualified names in bodies, generated accessors) and
 * excluding mentions that link nothing (comments, javadoc).
 */
class PackLaneBoundaryTest {

    private static final String CONVERTER_TREE = "org/soutalab/facet/glcompat";
    private static final List<String> PACK_TREES = List.of(
            "org/soutalab/facet/shader/",
            "org/soutalab/facet/vulkan/pack/");

    @Test
    void packEngineClassesNeverReferenceTheConverterTree() throws Exception {
        Path root = Paths.get(Lane2CaptureSession.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        assertTrue(Files.exists(root), "expected the compiled main classes, got " + root);
        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        // The compiled main classes arrive as a directory in a plain build and
        // as the module jar once the test-fixtures variant is in play; the
        // boundary is about the classes, not their container.
        if (Files.isDirectory(root)) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : (Iterable<Path>) files
                        .filter(p -> p.toString().endsWith(".class"))::iterator) {
                    String name = root.relativize(file).toString().replace('\\', '/');
                    if (!inPackTree(name)) {
                        continue;
                    }
                    scanned++;
                    try (InputStream in = Files.newInputStream(file)) {
                        if (referencesConverterTree(new DataInputStream(in))) {
                            offenders.add(name);
                        }
                    }
                }
            }
        } else {
            try (java.util.jar.JarFile jar = new java.util.jar.JarFile(root.toFile());
                 Stream<java.util.jar.JarEntry> entries = jar.stream()) {
                for (java.util.jar.JarEntry entry : (Iterable<java.util.jar.JarEntry>) entries
                        .filter(e -> e.getName().endsWith(".class") && inPackTree(e.getName()))
                        ::iterator) {
                    scanned++;
                    try (InputStream in = jar.getInputStream(entry)) {
                        if (referencesConverterTree(new DataInputStream(in))) {
                            offenders.add(entry.getName());
                        }
                    }
                }
            }
        }
        // A scan that read nothing cannot pass: the two trees hold hundreds of
        // classes, so a number this small means the root is wrong, not that
        // the boundary holds.
        assertTrue(scanned > 200,
                "the scan found only " + scanned + " pack-engine classes; is it reading the right root?");
        assertTrue(offenders.isEmpty(),
                "pack engine classes referencing the Lane 3 converter tree: " + offenders);
    }

    @Test
    void theScanDetectsAConverterReferenceWhereOneExists() throws Exception {
        // Positive control: a converter-tree class's own constant pool names
        // the tree, so a clean pack scan is evidence, not a broken parser.
        try (InputStream in = PackLaneBoundaryTest.class.getClassLoader()
                .getResourceAsStream("org/soutalab/facet/glcompat/GLStateManager.class")) {
            assertTrue(in != null, "the converter class is on the test classpath");
            assertTrue(referencesConverterTree(new DataInputStream(in)),
                    "the scan must see the converter tree in its own class");
        }
    }

    private static boolean inPackTree(String classPath) {
        for (String tree : PACK_TREES) {
            if (classPath.startsWith(tree)) {
                return true;
            }
        }
        return false;
    }

    /** Whether any constant-pool UTF-8 entry names the converter tree. */
    private static boolean referencesConverterTree(DataInputStream in) throws IOException {
        if (in.readInt() != 0xCAFEBABE) {
            return false;
        }
        in.readUnsignedShort();
        in.readUnsignedShort();
        int count = in.readUnsignedShort();
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> {
                    if (in.readUTF().contains(CONVERTER_TREE)) {
                        return true;
                    }
                }
                case 3, 4 -> in.readInt();
                case 5, 6 -> {
                    in.readLong();
                    i++;
                }
                case 7, 8, 16, 19, 20 -> in.readUnsignedShort();
                case 9, 10, 11, 12, 17, 18 -> {
                    in.readUnsignedShort();
                    in.readUnsignedShort();
                }
                case 15 -> {
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                }
                default -> throw new IOException("constant pool tag " + tag);
            }
        }
        return false;
    }
}
