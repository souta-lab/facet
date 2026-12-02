package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for R-352 (property minimal-set consolidation):
 * <ol>
 *   <li>Consolidated {@code -Dfacet.debug.probes} parsing supports bare boolean flags,
 *       explicit {@code key=value} entries, typed int/long/string lookups, and defaults.</li>
 *   <li>Direct {@code -Dfacet.*} JVM system properties across {@code facet-core},
 *       {@code facet-vulkan}, and {@code forge122} stay at or below
 *       {@link FacetDebugFlags#MAX_DIRECT_PROPERTIES} (50) and every key is registered in
 *       {@link FacetDebugFlags#REGISTERED_PROPERTIES}.</li>
 * </ol>
 */
final class FacetDebugFlagsContractTest {

    private static final Pattern DIRECT_PROPERTY_READ = Pattern.compile(
            "\\b(?:System\\.getProperty|Boolean\\.getBoolean|Integer\\.getInteger|Long\\.getLong"
                    + "|(?:org\\.soutalab\\.facet\\.core\\.)?DebugProps\\.bool)\\s*\\(\\s*\"((?:facet|celtium)\\.[^\"]+)\"");

    @Test
    void probeTokenParsingSupportsBareFlagsAndTypedValues() {
        String spec = "facet.debug.a, facet.debug.b=1, facet.debug.c=0, facet.debug.n=42, facet.debug.s=hello";
        assertEquals("true", FacetDebugFlags.lookupProbeToken(spec, "facet.debug.a"));
        assertEquals("1", FacetDebugFlags.lookupProbeToken(spec, "facet.debug.b"));
        assertEquals("0", FacetDebugFlags.lookupProbeToken(spec, "facet.debug.c"));
        assertEquals("42", FacetDebugFlags.lookupProbeToken(spec, "facet.debug.n"));
        assertEquals("hello", FacetDebugFlags.lookupProbeToken(spec, "facet.debug.s"));
        assertNull(FacetDebugFlags.lookupProbeToken(spec, "facet.debug.missing"));

        String prev = System.getProperty(FacetDebugFlags.PROBES_PROPERTY);
        try {
            System.setProperty(FacetDebugFlags.PROBES_PROPERTY, spec);
            assertTrue(FacetDebugFlags.probeBool("facet.debug.a"));
            assertTrue(FacetDebugFlags.probeBool("facet.debug.b"));
            assertFalse(FacetDebugFlags.probeBool("facet.debug.c", true));
            assertFalse(FacetDebugFlags.probeBool("facet.debug.missing"));
            assertEquals(42, FacetDebugFlags.probeInt("facet.debug.n", 7));
            assertEquals(7, FacetDebugFlags.probeInt("facet.debug.s", 7));
            assertEquals(42L, FacetDebugFlags.probeLong("facet.debug.n", 9L));
            assertEquals("hello", FacetDebugFlags.probeString("facet.debug.s", "def"));
            assertEquals("def", FacetDebugFlags.probeString("facet.debug.missing", "def"));
        } finally {
            if (prev == null) {
                System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            } else {
                System.setProperty(FacetDebugFlags.PROBES_PROPERTY, prev);
            }
        }
    }

    @Test
    void directFacetPropertiesStayWithinMinimalSetCeiling() throws IOException {
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.size() <= FacetDebugFlags.MAX_DIRECT_PROPERTIES,
                "registered direct properties (" + FacetDebugFlags.REGISTERED_PROPERTIES.size()
                        + ") must stay <= " + FacetDebugFlags.MAX_DIRECT_PROPERTIES);

        Path repoRoot = Path.of("..").toAbsolutePath().normalize();
        Set<String> discovered = new TreeSet<>();
        for (String module : new String[]{"facet-core", "facet-vulkan", "forge122"}) {
            Path srcMain = repoRoot.resolve(module).resolve("src/main");
            if (!Files.isDirectory(srcMain)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(srcMain)) {
                for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    if (file.getFileName().toString().equals("FacetDebugFlags.java")) {
                        continue;
                    }
                    String text = Files.readString(file);
                    Matcher m = DIRECT_PROPERTY_READ.matcher(text);
                    while (m.find()) {
                        discovered.add(m.group(1));
                    }
                }
            }
        }

        assertTrue(discovered.size() <= FacetDebugFlags.MAX_DIRECT_PROPERTIES,
                "direct facet.* properties in src/main (" + discovered.size()
                        + ") exceed ceiling " + FacetDebugFlags.MAX_DIRECT_PROPERTIES);

        Set<String> unregistered = new TreeSet<>(discovered);
        unregistered.removeAll(FacetDebugFlags.REGISTERED_PROPERTIES);
        assertTrue(unregistered.isEmpty(),
                "unregistered direct facet.* properties found in src/main: " + unregistered);
    }
}
