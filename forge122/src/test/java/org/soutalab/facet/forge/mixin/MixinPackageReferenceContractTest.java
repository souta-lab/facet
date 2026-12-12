package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.soutalab.facet.forge.terrain.RenderGlobalDriverHolder;
import org.soutalab.facet.forge.util.CloudCellIndex;
import org.soutalab.facet.forge.util.ResourcePackSelectionNames;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The mixin package may not lend its plain types to classes the framework does not load.
 * <p>
 * {@code mixins.facet.json} declares {@code org.soutalab.facet.forge.mixin} as a mixin
 * package. A type declared in a defined mixin package that is not itself a mixin cannot be
 * referenced directly by ordinary classes: the load is refused with
 * {@code IllegalClassLoadError}. The refusal is not theoretical. The fp2 anchor split
 * (COMPAT-FP2-INJECTOR-IMPL-2026-11-30) put the plain interface
 * {@code RenderGlobalDriverHolder} in {@code ...mixin.core.terrain} and had
 * {@code RenderGlobalMixin} implement it; the merged {@code RenderGlobal} therefore
 * implemented it too, a superinterface is resolved when the merged class is defined, and
 * every client run died in mod construction with
 * {@code NoClassDefFoundError: net/minecraft/client/renderer/RenderGlobal} (ledger R-147,
 * verdicts in COMPAT-LUX-CONFIRM-VERDICTS-2026-11-30). The interface now lives in
 * {@code org.soutalab.facet.forge.terrain}, next to the driver it hands off.
 * <p>
 * Two kinds of package resident are not plain in this sense and stay legal:
 * <ul>
 * <li>the accessor interfaces and every other {@code @Mixin} type - a mixin may be
 * referenced from anywhere, which is what makes the accessor pattern work
 * ({@code FacetTerrainDriver} casts to {@code ActiveRenderInfoAccessor});</li>
 * <li>the config plugin {@code FacetMixinPlugin}, which the framework itself loads
 * before any merged class exists, and which ordinary code may therefore name for its
 * {@code LOGGER}.</li>
 * </ul>
 * The pins:
 * <ul>
 * <li>no {@code @Mixin} type declares a supertype (extends or implements) that is a plain
 * type of the mixin package - a supertype is inherited by the merged target class and
 * resolved when that class is defined, which is the exact route of the R-147 crash;</li>
 * <li>no source outside the mixin package references a plain type of the package, by
 * import or by fully-qualified name;</li>
 * <li>the hand-off interface of the crash is pinned by name: declared outside the
 * package, absent inside it;</li>
 * <li>the plain residents of the package are a closed set. {@code MixinClassValidator}
 * is referenced only by the plugin, whose own load is the framework's. When this test
 * was written, {@code CloudCellIndex} was recorded here as a second known resident: it
 * was referenced only from {@code @Unique} method bodies of {@code ForgeCloudCellsMixin}
 * - a method-body reference is not resolved when the merged class is defined, and no
 * load failure had been observed from it in real runs since the S6-5b relocation put it
 * in this package. It has since been relocated out of the package to
 * {@code org.soutalab.facet.forge.util} (audit #35, item Mid-2) and is pinned by name
 * below like the hand-off interface, so the closed set now holds the plugin's helper
 * alone: any further plain type fails this test, and giving an existing one a supertype
 * or an outside reference fails the pins above.</li>
 * </ul>
 *
 * <p>STRUCTURAL PIN (explicit, per AGENTS.md): the census pins above are package-shape
 * contracts - which package a type is declared in, and who may name it, is the contract,
 * and the {@code IllegalClassLoadError} they prevent only fires when Mixin defines a
 * merged class in a live launch. The relocated types themselves are device-free and are
 * executed directly below, as are the two legal residents' production seats (the plugin
 * and its validator), proving the outside-package homes are loadable, working code and
 * not merely files in the right directory.
 */
class MixinPackageReferenceContractTest {

    /** A class-level @Mixin annotation, at a line start (a javadoc mention is not at one). */
    private static final Pattern MIXIN_ANNOTATION =
            Pattern.compile("(?m)^\\s*@(?:org\\.spongepowered\\.asm\\.mixin\\.)?Mixin(?![\\w$])");

    /**
     * The type declaration, anchored at a line start so javadoc prose cannot pose as one:
     * name in group 1, the extends/implements region in group 2.
     */
    private static final Pattern TYPE_DECLARATION = Pattern.compile(
            "(?m)^\\s*(?:(?:public|private|protected|abstract|final|static|strictfp)\\s+)*"
                    + "(?:class|interface|enum)\\s+([A-Za-z_$][\\w$]*)([^{]*)\\{",
            Pattern.DOTALL);

    /** An extends or implements keyword, whichever the declaration names next. */
    private static final Pattern SUPERTYPE_KEYWORD = Pattern.compile("\\b(?:extends|implements)\\b");

    /** An import of a mixin-package type. */
    private static final Pattern MIXIN_PACKAGE_IMPORT =
            Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?(org\\.soutalab\\.facet\\.forge\\.mixin(?:\\.[\\w$]+)+)\\s*;");

    /** A fully-qualified mention of a mixin-package type, in code or in a string. */
    private static final Pattern MIXIN_PACKAGE_FQN =
            Pattern.compile("org\\.soutalab\\.facet\\.forge\\.mixin(?:\\.[\\w$]+)+");

    /** The plain residents the package is allowed to keep; see the class javadoc for each one's evidence. */
    private static final Set<String> ALLOWED_PLAIN_TYPES = Set.of("MixinClassValidator");

    @Test
    void noMixinDeclaresAPlainPackageSupertype() throws Exception {
        Map<String, Boolean> types = packageTypes();
        List<String> violations = new ArrayList<>();
        for (Path source : javaFiles(mixinRoot())) {
            String text = read(source);
            if (!MIXIN_ANNOTATION.matcher(text).find()) {
                continue;
            }
            for (String supertype : declaredSupertypes(text)) {
                Boolean mixin = types.get(supertype);
                if (mixin != null && !mixin) {
                    violations.add(source.getFileName() + " declares supertype " + supertype
                            + ", a plain type of the mixin package: the merged target class "
                            + "inherits the reference and resolves it when it is defined, and "
                            + "the load is refused with IllegalClassLoadError (the R-147 crash). "
                            + "Move the supertype out of the mixin package");
                }
            }
        }
        assertTrue(violations.isEmpty(), String.join("\n", violations));
    }

    @Test
    void nothingOutsideThePackageReferencesAPlainPackageType() throws Exception {
        Map<String, Boolean> types = packageTypes();
        Set<String> plain = new TreeSet<>();
        for (Map.Entry<String, Boolean> type : types.entrySet()) {
            if (!type.getValue() && !type.getKey().equals(pluginSimpleName())) {
                plain.add(type.getKey());
            }
        }
        List<String> violations = new ArrayList<>();
        Path mixinRootAbsolute = mixinRoot().toAbsolutePath().normalize();
        for (Path root : mainSourceRoots()) {
            for (Path source : javaFiles(root)) {
                if (source.toAbsolutePath().normalize().startsWith(mixinRootAbsolute)) {
                    continue;
                }
                String text = read(source);
                Set<String> referenced = new TreeSet<>();
                Matcher imports = MIXIN_PACKAGE_IMPORT.matcher(text);
                while (imports.find()) {
                    referenced.add(simpleName(imports.group(1)));
                }
                Matcher fqns = MIXIN_PACKAGE_FQN.matcher(text);
                while (fqns.find()) {
                    referenced.add(simpleName(fqns.group()));
                }
                for (String name : referenced) {
                    if (plain.contains(name)) {
                        violations.add(source + " references " + name + ", a plain type of the "
                                + "mixin package: a type in a defined mixin package that is not "
                                + "itself a mixin cannot be referenced directly, the load is "
                                + "refused with IllegalClassLoadError (the R-147 crash). Move the "
                                + "type out of the mixin package");
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), String.join("\n", violations));
    }

    @Test
    void theRenderGlobalHandOffLivesOutsideTheMixinPackage() throws Exception {
        assertFalse(Files.exists(mixinRoot().resolve(Paths.get("core", "terrain", "RenderGlobalDriverHolder.java"))),
                "RenderGlobalDriverHolder is back inside the mixin package. RenderGlobalMixin "
                        + "implements it, so the merged RenderGlobal resolves it when the class "
                        + "is defined and every client run dies with IllegalClassLoadError "
                        + "(ledger R-147)");
        Path moved = mixinRoot().getParent().resolve(Paths.get("terrain", "RenderGlobalDriverHolder.java"));
        assertTrue(Files.isRegularFile(moved),
                "RenderGlobalDriverHolder.java is missing from org.soutalab.facet.forge.terrain");
        assertTrue(read(moved).contains("package org.soutalab.facet.forge.terrain;"),
                "RenderGlobalDriverHolder must be declared in org.soutalab.facet.forge.terrain, "
                        + "outside the defined mixin package");
    }

    @Test
    void theCloudCellIndexLivesOutsideTheMixinPackage() throws Exception {
        assertFalse(Files.exists(mixinRoot().resolve(Paths.get("core", "CloudCellIndex.java"))),
                "CloudCellIndex is back inside the mixin package. It is a plain type, recorded "
                        + "here as a known resident when this test was written and relocated to "
                        + "org.soutalab.facet.forge.util (audit #35, item Mid-2) so the package "
                        + "keeps no plain resident beyond the plugin's own helper");
        Path moved = mixinRoot().getParent().resolve(Paths.get("util", "CloudCellIndex.java"));
        assertTrue(Files.isRegularFile(moved),
                "CloudCellIndex.java is missing from org.soutalab.facet.forge.util");
        assertTrue(read(moved).contains("package org.soutalab.facet.forge.util;"),
                "CloudCellIndex must be declared in org.soutalab.facet.forge.util, "
                        + "outside the defined mixin package");
    }

    @Test
    void theResourcePackSelectionNamesLiveOutsideTheMixinPackage() throws Exception {
        assertFalse(Files.exists(mixinRoot().resolve(Paths.get("features", "options", "ResourcePackSelectionNames.java"))),
                "ResourcePackSelectionNames is back inside the mixin package. It is a plain "
                        + "type, first landed in the package with MixinGameSettingsResourcePackNames "
                        + "(PR #557) and relocated to org.soutalab.facet.forge.util so the package "
                        + "keeps no plain resident beyond the plugin's own helper, like "
                        + "CloudCellIndex before it");
        Path moved = mixinRoot().getParent().resolve(Paths.get("util", "ResourcePackSelectionNames.java"));
        assertTrue(Files.isRegularFile(moved),
                "ResourcePackSelectionNames.java is missing from org.soutalab.facet.forge.util");
        assertTrue(read(moved).contains("package org.soutalab.facet.forge.util;"),
                "ResourcePackSelectionNames must be declared in org.soutalab.facet.forge.util, "
                        + "outside the defined mixin package");
    }

    @Test
    void thePlainResidentsOfTheMixinPackageAreAClosedSet() throws Exception {
        Set<String> plain = new TreeSet<>();
        for (Map.Entry<String, Boolean> type : packageTypes().entrySet()) {
            if (!type.getValue() && !type.getKey().equals(pluginSimpleName())) {
                plain.add(type.getKey());
            }
        }
        assertEquals(ALLOWED_PLAIN_TYPES, plain,
                "the mixin package gained or lost a plain (non-@Mixin, non-plugin) type. A plain "
                        + "type in a defined mixin package cannot be referenced directly by "
                        + "ordinary classes; the allowed residents are named in this test with "
                        + "their evidence, so a new one needs its case made here, not silence");
    }

    @Test
    void theRelocatedTypesLoadAndRunOutsideTheMixinPackage() {
        assertFalse(RenderGlobalDriverHolder.class.getPackageName()
                        .startsWith("org.soutalab.facet.forge.mixin"),
                "the hand-off interface must load from outside the mixin package");
        assertTrue(RenderGlobalDriverHolder.class.isInterface());
        RenderGlobalDriverHolder holder = () -> null;
        assertNull(holder.facet$terrainDriver(),
                "the hand-off seat is a plain interface ordinary code can implement");

        assertEquals("org.soutalab.facet.forge.util",
                CloudCellIndex.class.getPackageName());
        assertArrayEquals(new int[]{3, 4, 0, 1, 2}, CloudCellIndex.axisIndices(3, 0, 5, 5));
        assertArrayEquals(new int[]{4, 0, 1}, CloudCellIndex.axisIndices(0, -1, 3, 5),
                "negative positions wrap by floorMod, the neighbour-overhang case");
        boolean[] mask = {true, false, false, true};
        // extent 1: the axis arrays hold 2 * extent + 2 entries, covering the
        // one-step neighbour overhang on both sides, so grid position (i, j)
        // reads element i + extent + 1 / j + extent + 1 of each array.
        int[] columns = CloudCellIndex.axisIndices(0, -2, 4, 2);
        int[] rows = CloudCellIndex.axisIndices(0, -2, 4, 2);
        int[] rowBases = {rows[0] * 2, rows[1] * 2, rows[2] * 2, rows[3] * 2};
        assertTrue(CloudCellIndex.occupied(mask, columns, rowBases, 1, 1, 1));
        assertTrue(CloudCellIndex.occupied(mask, columns, rowBases, 1, 0, 0));
        assertFalse(CloudCellIndex.occupied(mask, columns, rowBases, 1, 1, 0));
        assertEquals(0.0f, CloudCellIndex.textureOffsetCorrection(0, 16, 16), 0.0f);

        assertEquals("org.soutalab.facet.forge.util",
                ResourcePackSelectionNames.class.getPackageName());
        assertEquals("pack.zip", ResourcePackSelectionNames.normalizeName("file/pack.zip"));
        assertEquals("pack.zip", ResourcePackSelectionNames.normalizeName("pack.zip"));
        assertEquals("file/", ResourcePackSelectionNames.normalizeName("file/"),
                "a bare prefix with no name after it is left untouched");
        assertNull(ResourcePackSelectionNames.normalizeName(null));
        assertEquals(List.of("a", "b"),
                ResourcePackSelectionNames.normalize(
                        java.util.Arrays.asList("file/a", "a", "file/b", null)),
                "canonicalisation collapses the duplicates the strip creates, in order");
        assertEquals(List.of(), ResourcePackSelectionNames.normalize(null));
    }

    @Test
    void theLegalResidentsExecuteTheirProductionSeats() {
        // FacetMixinPlugin is framework-loaded, so ordinary code may name it; its
        // load-bearing answers are executed, not merely located in the package.
        FacetMixinPlugin plugin = new FacetMixinPlugin();
        assertEquals("", plugin.getRefMapperConfig());
        assertFalse(plugin.shouldApplyMixin(
                        "net.minecraft.client.renderer.RenderGlobal",
                        "org.soutalab.facet.forge.mixin.core.terrain.RenderGlobalMixin"),
                "shouldApplyMixin=false is load-bearing: it shadows the two JSON client "
                        + "entries while getMixins registers the companion list");
        assertFalse(plugin.shouldApplyMixin("any.Target", "any.Mixin"));
        plugin.acceptTargets(Set.of(), Set.of());
        plugin.preApply("any.Target", null, "any.Mixin", null);
        plugin.postApply("any.Target", null, "any.Mixin", null);

        // MixinClassValidator, the one allowed plain resident, is referenced only by
        // the plugin; its discovery predicate executes on constructed class nodes.
        ClassNode mixin = new ClassNode();
        mixin.invisibleAnnotations = new ArrayList<AnnotationNode>(List.of(
                new AnnotationNode("Lorg/spongepowered/asm/mixin/Mixin;")));
        assertTrue(MixinClassValidator.isMixinClass(mixin));
        assertFalse(MixinClassValidator.isMixinClass(new ClassNode()));
    }

    /** Every top-level type declared under the mixin package, mapped to whether it carries @Mixin. */
    private static Map<String, Boolean> packageTypes() throws Exception {
        Map<String, Boolean> types = new TreeMap<>();
        for (Path source : javaFiles(mixinRoot())) {
            String fileName = source.getFileName().toString();
            String simpleName = fileName.substring(0, fileName.length() - ".java".length());
            types.put(simpleName, MIXIN_ANNOTATION.matcher(read(source)).find());
        }
        return types;
    }

    /** The simple names a type declaration names after extends / implements, generics stripped. */
    private static List<String> declaredSupertypes(String text) {
        Matcher declaration = TYPE_DECLARATION.matcher(text);
        if (!declaration.find()) {
            return List.of();
        }
        String region = declaration.group(2).replaceAll("<[^>]*>", " ");
        List<String> supertypes = new ArrayList<>();
        Matcher keywords = SUPERTYPE_KEYWORD.matcher(region);
        List<int[]> clauses = new ArrayList<>();
        while (keywords.find()) {
            clauses.add(new int[]{keywords.start(), keywords.end()});
        }
        for (int i = 0; i < clauses.size(); i++) {
            int from = clauses.get(i)[1];
            int to = i + 1 < clauses.size() ? clauses.get(i + 1)[0] : region.length();
            for (String token : region.substring(from, to).split(",")) {
                String name = token.trim();
                if (!name.isEmpty()) {
                    supertypes.add(simpleName(name));
                }
            }
        }
        return supertypes;
    }

    private static String simpleName(String qualified) {
        int dot = qualified.lastIndexOf('.');
        return dot < 0 ? qualified : qualified.substring(dot + 1);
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

    /** The plugin class named by mixins.facet.json: the framework loads it, so it is not a plain resident. */
    private static String pluginSimpleName() throws Exception {
        Path config = repoRoot().resolve(Paths.get("forge122", "src", "main", "resources", "mixins.facet.json"));
        Matcher plugin = Pattern.compile("\"plugin\"\\s*:\\s*\"([^\"]+)\"").matcher(read(config));
        assertTrue(plugin.find(), "mixins.facet.json names no plugin class");
        return simpleName(plugin.group(1));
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

    /** The repo root, derived from the mixin root so it holds under either working directory. */
    private static Path repoRoot() {
        // Absolute first: a relative mixin root (the module working directory shape) runs
        // out of parents before the repo root is reached.
        Path root = mixinRoot().toAbsolutePath().normalize();
        for (int i = 0; i < 9; i++) {
            root = root.getParent();
        }
        return root;
    }

    /** The main source root of every module in the repo. */
    private static List<Path> mainSourceRoots() {
        List<Path> roots = new ArrayList<>();
        for (String module : new String[]{"facet-core", "facet-vulkan", "forge122"}) {
            Path root = repoRoot().resolve(Paths.get(module, "src", "main", "java"));
            if (Files.isDirectory(root)) {
                roots.add(root);
            }
        }
        return roots;
    }
}
