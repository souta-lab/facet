package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for R-352 (property minimal-set consolidation):
 * <ol>
 *   <li>Consolidated {@code -Dfacet.debug.probes} parsing supports bare boolean flags,
 *       explicit {@code key=value} entries, typed int/long/string lookups, and defaults.</li>
 *   <li>Direct {@code -Dfacet.*} JVM system properties across {@code facet-core},
 *       {@code facet-vulkan}, and {@code forge122} stay at or below
 *       {@link FacetDebugFlags#MAX_DIRECT_PROPERTIES} and every key is registered in
 *       {@link FacetDebugFlags#REGISTERED_PROPERTIES}.</li>
 *   <li>{@link FacetDebugFlags#MAX_DIRECT_PROPERTIES} itself equals the derived
 *       ceiling {@code ceil(registered / 16) * 16 + 16} (ruling of 2026-12-05;
 *       manual raises are abolished).</li>
 * </ol>
 * The source scan covers literal arguments and simple constant references. Bare names
 * resolve within the same file and class-qualified names resolve by Java source file name.
 * The scan excludes {@code FacetDebugFlags.java}, whose probes accessor is counted by the registry.
 * The {@code facet-core:test} task tracks Java sources from all three scanned trees as inputs.
 * <p>
 * Structural pin (AGENTS.md): the direct-property census is a coverage/banned-identifier
 * contract - its subject is which property names appear anywhere in the three source
 * trees, which no execution of a single seat can observe - so that one test stays a
 * source scan. Everything else here executes {@link FacetDebugFlags} directly: probe
 * token parsing, the typed lookups and their failure defaults, and the registry's own
 * shape.
 */
final class FacetDebugFlagsContractTest {

    private static final String PROPERTY_READER =
            "\\b(?:System\\.getProperty|Boolean\\.getBoolean|Integer\\.getInteger|Long\\.getLong"
                    + "|(?:org\\.soutalab\\.facet\\.core\\.)?DebugProps\\.bool)\\s*\\(\\s*";
    private static final Pattern DIRECT_PROPERTY_READ = Pattern.compile(
            PROPERTY_READER + "\"((?:facet|celtium)\\.[^\"]+)\"");
    private static final Pattern CONSTANT_PROPERTY_READ = Pattern.compile(
            PROPERTY_READER + "((?:[A-Za-z_]\\w*\\.)?[A-Z][A-Z0-9_]*)\\b(?=\\s*[,\\)])");
    private static final Pattern PROPERTY_CONSTANT = Pattern.compile(
            "\\bstatic\\s+final\\s+String\\s+([A-Z][A-Z0-9_]*)\\s*=\\s*\"((?:facet|celtium)\\.[^\"]+)\"\\s*;");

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
    void flickerSamplingKeysAreRegisteredDirectProperties() {
        // q-facet-v040-1082: the flicker sampler's sizing keys are direct properties read
        // with Integer.getInteger in VulkanSwapchain. They were previously read through
        // probeInt, which only searches the -Dfacet.debug.probes token list, so a leg's
        // -Dfacet.debug.flickerPairs=<n> never took effect and sampling stayed at 1 pair
        // (instrument ceiling found by leg q-facet-v040-1039). Registration is what keeps
        // the direct reads inside the minimal set this contract enforces.
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.contains("facet.debug.flickerFrom"),
                "facet.debug.flickerFrom must be registered");
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.contains("facet.debug.flickerPairs"),
                "facet.debug.flickerPairs must be registered");
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.contains("facet.debug.flickerEvery"),
                "facet.debug.flickerEvery must be registered");
    }

    @Test
    void vsyncKeyIsARegisteredDirectProperty() {
        // #1396: the vsync override key is a direct property read with System.getProperty
        // in VulkanSwapchain.parseVsyncOverride. It was previously read only through
        // probeString, which searches the -Dfacet.debug.probes token list, so a standalone
        // -Dfacet.vulkan.vsync=false never took effect. Registration is what keeps the
        // direct read inside the minimal set this contract enforces.
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.contains("facet.vulkan.vsync"),
                "facet.vulkan.vsync must be registered");
    }

    @Test
    void samplerResolveKeyIsARegisteredDirectProperty() {
        // q-facet-v040-1084: the sampler-resolve readout's arming key is a direct
        // property read with DebugProps.bool in GlProbeSamplerResolveLog, while its
        // line bound rides the probes token list. Registration is what keeps the
        // direct read inside the minimal set this contract enforces, so a leg's
        // -Dfacet.debug.samplerResolve=true is a sanctioned switch, not a stray key.
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.contains("facet.debug.samplerResolve"),
                "facet.debug.samplerResolve must be registered");
    }

    @Test
    void directPropertyCeilingFollowsTheRegistrationFormula() {
        // Ruling of 2026-12-05 (ELON-RULINGS-2026-12-05): the ceiling is derived, never
        // hand-raised. ceiling = ceil(registered / 16) * 16 + 16. When registrations
        // cross a 16-key boundary, update the literal in FacetDebugFlags to the value
        // this formula gives for the new count and record the basis there.
        int registered = FacetDebugFlags.REGISTERED_PROPERTIES.size();
        int expected = ((registered + 15) / 16) * 16 + 16;
        assertEquals(expected, FacetDebugFlags.MAX_DIRECT_PROPERTIES,
                "MAX_DIRECT_PROPERTIES must equal ceil(registered/16)*16+16 for registered="
                        + registered + " (derived ceiling rule, no manual raises)");
    }

    @Test
    void directFacetPropertiesStayWithinMinimalSetCeiling() throws IOException {
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.size() <= FacetDebugFlags.MAX_DIRECT_PROPERTIES,
                "registered direct properties (" + FacetDebugFlags.REGISTERED_PROPERTIES.size()
                        + ") must stay <= " + FacetDebugFlags.MAX_DIRECT_PROPERTIES);

        Path repoRoot = Path.of("..").toAbsolutePath().normalize();
        Map<Path, String> sources = new HashMap<>();
        for (String module : new String[]{"facet-core", "facet-vulkan", "forge122"}) {
            Path srcMain = repoRoot.resolve(module).resolve("src/main");
            if (!Files.isDirectory(srcMain)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(srcMain)) {
                for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    sources.put(file, Files.readString(file));
                }
            }
        }

        Map<Path, Map<String, String>> constantsByFile = new HashMap<>();
        Map<String, String> qualifiedConstants = new HashMap<>();
        for (var source : sources.entrySet()) {
            Path file = source.getKey();
            String className = file.getFileName().toString().replaceFirst("\\.java$", "");
            Map<String, String> constants = new HashMap<>();
            constantsByFile.put(file, constants);
            Matcher declaration = PROPERTY_CONSTANT.matcher(source.getValue());
            while (declaration.find()) {
                String name = declaration.group(1);
                String key = declaration.group(2);
                constants.put(name, key);
                String qualifiedName = className + "." + name;
                assertNull(qualifiedConstants.putIfAbsent(qualifiedName, key),
                        () -> "ambiguous property constant " + qualifiedName + " in " + repoRoot.relativize(file));
            }
        }

        Set<String> discovered = new TreeSet<>();
        for (var source : sources.entrySet()) {
            Path file = source.getKey();
            if (file.getFileName().toString().equals("FacetDebugFlags.java")) {
                continue;
            }
            Matcher literal = DIRECT_PROPERTY_READ.matcher(source.getValue());
            while (literal.find()) {
                discovered.add(literal.group(1));
            }
            Matcher constant = CONSTANT_PROPERTY_READ.matcher(source.getValue());
            while (constant.find()) {
                String argument = constant.group(1);
                String key = argument.contains(".")
                        ? qualifiedConstants.get(argument)
                        : constantsByFile.get(file).get(argument);
                assertNotNull(key, () -> "unresolved property constant " + argument + " in "
                        + repoRoot.relativize(file));
                discovered.add(key);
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

    @Test
    void probeTokenLookupEdgesResolveAsDocumented() {
        assertNull(FacetDebugFlags.lookupProbeToken(null, "facet.debug.a"));
        assertNull(FacetDebugFlags.lookupProbeToken("", "facet.debug.a"));
        assertNull(FacetDebugFlags.lookupProbeToken("facet.debug.a", null));
        assertNull(FacetDebugFlags.lookupProbeToken("facet.debug.a", ""));
        // Empty entries and surrounding whitespace are not tokens.
        assertEquals("true", FacetDebugFlags.lookupProbeToken(" , facet.debug.a , ", "facet.debug.a"));
        // Whitespace around the key and value of an explicit entry is trimmed.
        assertEquals("7", FacetDebugFlags.lookupProbeToken("facet.debug.n = 7", "facet.debug.n"));
        // A value may itself contain '='; only the first one splits key from value.
        assertEquals("a=b", FacetDebugFlags.lookupProbeToken("facet.debug.s=a=b", "facet.debug.s"));
        // An explicit empty value is present-but-empty, not absent.
        assertEquals("", FacetDebugFlags.lookupProbeToken("facet.debug.s=", "facet.debug.s"));
        // A key that is only a prefix of a listed token does not match it.
        assertNull(FacetDebugFlags.lookupProbeToken("facet.debug.abc=1", "facet.debug.ab"));
        assertNull(FacetDebugFlags.lookupProbeToken("facet.debug.abc", "facet.debug.ab"));
        // The first occurrence of a repeated key wins.
        assertEquals("1", FacetDebugFlags.lookupProbeToken(
                "facet.debug.n=1,facet.debug.n=2", "facet.debug.n"));
    }

    @Test
    void typedProbeLookupsDecodeAndFallBackToDefaults() {
        String prev = System.getProperty(FacetDebugFlags.PROBES_PROPERTY);
        try {
            System.setProperty(FacetDebugFlags.PROBES_PROPERTY,
                    "facet.debug.hex=0x10,facet.debug.neg=-3,facet.debug.empty=,"
                            + "facet.debug.big=5000000000,facet.debug.word=hello,"
                            + "facet.debug.on=1,facet.debug.off=0,facet.debug.maybe=yes");
            // Integer.decode/Long.decode semantics: hex prefixes are honoured.
            assertEquals(Integer.valueOf(16), FacetDebugFlags.probeInt("facet.debug.hex"));
            assertEquals(Integer.valueOf(-3), FacetDebugFlags.probeInt("facet.debug.neg"));
            assertEquals(Long.valueOf(5000000000L), FacetDebugFlags.probeLong("facet.debug.big"));
            // Present-but-empty and non-numeric values read as absent, not as zero.
            assertNull(FacetDebugFlags.probeInt("facet.debug.empty"));
            assertNull(FacetDebugFlags.probeLong("facet.debug.empty"));
            assertNull(FacetDebugFlags.probeInt("facet.debug.word"));
            assertEquals(7, FacetDebugFlags.probeInt("facet.debug.word", 7));
            assertEquals(9L, FacetDebugFlags.probeLong("facet.debug.missing", 9L));
            // The boolean grammar: 1/true on, 0/false off, anything else the default.
            assertTrue(FacetDebugFlags.probeBool("facet.debug.on"));
            assertFalse(FacetDebugFlags.probeBool("facet.debug.off", true));
            assertTrue(FacetDebugFlags.probeBool("facet.debug.maybe", true));
            assertFalse(FacetDebugFlags.probeBool("facet.debug.maybe"));
            assertEquals("hello", FacetDebugFlags.probeString("facet.debug.word"));
            assertNull(FacetDebugFlags.probeString("facet.debug.missing"));
        } finally {
            if (prev == null) {
                System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            } else {
                System.setProperty(FacetDebugFlags.PROBES_PROPERTY, prev);
            }
        }
    }

    @Test
    void registryShapeIsTheSanctionedNamespace() {
        assertEquals("facet.debug.probes", FacetDebugFlags.PROBES_PROPERTY);
        assertTrue(FacetDebugFlags.REGISTERED_PROPERTIES.contains(FacetDebugFlags.PROBES_PROPERTY),
                "the consolidated probes switch is itself a registered direct property");
        for (String key : FacetDebugFlags.REGISTERED_PROPERTIES) {
            assertTrue(key.startsWith("facet.") && key.length() > "facet.".length()
                            && key.equals(key.trim()) && !key.contains(" "),
                    "registered key outside the facet.* namespace shape: '" + key + "'");
        }
        assertThrows(UnsupportedOperationException.class,
                () -> FacetDebugFlags.REGISTERED_PROPERTIES.add("facet.debug.unregistered"),
                "the registry is immutable: a key is sanctioned by editing the source set, "
                        + "never by mutating it at runtime");
    }
}
