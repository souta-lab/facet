package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins for {@link TestInstances}, the shared replacement of the copy-pasted
 * unconstructed-allocation idiom the suites used to run through a reflective
 * grab of the JDK's internal allocation handle: the replacement must keep the
 * exact semantics those tests rely on (no constructor, no field initialiser,
 * not even a superclass constructor), and the old idiom must not come back.
 * <p>
 * Structural seat (per AGENTS.md): the old-idiom scan is a banned-identifier
 * pin - the code shape itself is the contract. The allocation semantics are
 * executed directly below.
 */
final class TestInstancesContractTest {

    /** A superclass with no no-arg constructor: plain reflective construction cannot pass it. */
    private static class NoDefaultConstructorSuper {
        final int superField;

        NoDefaultConstructorSuper(int value) {
            this.superField = value;
        }
    }

    private static final class Probe extends NoDefaultConstructorSuper {
        static boolean constructorRan;

        int initialised = 41;
        String named = "set by the initialiser";

        Probe(int value) {
            super(value);
            constructorRan = true;
        }
    }

    @Test
    void allocateRunsNoConstructorAndNoInitialiser() throws Exception {
        Probe.constructorRan = false;

        Probe probe = TestInstances.allocate(Probe.class);

        assertNotNull(probe);
        assertFalse(Probe.constructorRan, "no constructor of the class may run");
        assertEquals(0, probe.initialised, "field initialisers must not run");
        assertNull(probe.named);
        assertEquals(0, probe.superField, "the superclass constructor must not run either");
    }

    @Test
    void eachAllocationIsADistinctZeroedInstance() throws Exception {
        Probe first = TestInstances.allocate(Probe.class);
        Probe second = TestInstances.allocate(Probe.class);
        assertTrue(first != second, "each call allocates a fresh instance");
        first.initialised = 7;
        first.named = "mutated";
        assertEquals(0, second.initialised,
                "mutating one unconstructed instance must not leak into another");
        assertNull(second.named);
        Probe third = TestInstances.allocate(Probe.class);
        assertEquals(0, third.initialised, "later allocations start zeroed again");
        assertNull(third.named);
        assertEquals(0, third.superField);
    }

    @Test
    void allocatedInstanceAcceptsFieldWritesLikeAConstructedOne() throws Exception {
        Probe probe = TestInstances.allocate(Probe.class);
        probe.initialised = Integer.MIN_VALUE;
        probe.named = "";
        assertEquals(Integer.MIN_VALUE, probe.initialised);
        assertEquals("", probe.named);
        assertEquals(Probe.class, probe.getClass(),
                "the allocated object's class is exactly the requested type");
        assertTrue(probe instanceof NoDefaultConstructorSuper);
    }

    @Test
    void noTestSourceKeepsTheOldAllocationIdiom() throws IOException {
        // The needles are assembled in pieces so this pin does not trip over its
        // own source. TestInstances itself is exempt: its javadoc names the idiom
        // it replaces. This file is exempt for the same reason.
        List<String> needles = List.of(
                "sun.misc." + "Unsafe",
                "the" + "Unsafe",
                "allocate" + "Instance");
        List<String> exempt = List.of("TestInstances.java", "TestInstancesContractTest.java");
        List<String> offenders = new ArrayList<>();
        for (String root : List.of(
                "facet-vulkan/src/test",
                "facet-vulkan/src/testFixtures",
                "forge122/src/test")) {
            Path dir = locate(root);
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    if (!file.getFileName().toString().endsWith(".java")
                            || exempt.contains(file.getFileName().toString())) {
                        continue;
                    }
                    String source = Files.readString(file);
                    for (String needle : needles) {
                        if (source.contains(needle)) {
                            offenders.add(dir.relativize(file) + " contains " + needle);
                        }
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "the old unconstructed-allocation idiom must stay out of the test sources: "
                        + offenders);
    }

    private static Path locate(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path up = Paths.get("..").resolve(repoRelative);
        if (Files.exists(up)) {
            return up;
        }
        throw new AssertionError("cannot locate " + repoRelative
                + " from " + Paths.get("").toAbsolutePath());
    }
}
