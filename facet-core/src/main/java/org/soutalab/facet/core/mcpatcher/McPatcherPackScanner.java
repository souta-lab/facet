package org.soutalab.facet.core.mcpatcher;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * MP-11 pack scanner: enumerates the MCPatcher rule files of one pack
 * and parses them into the grammar core's rule records.
 *
 * <p>Layout: {@code assets/<namespace>/<root>/<kind>/...} where
 * {@code root} is {@code mcpatcher} (Facet's primary spelling) or
 * {@code optifine} (the compatibility spelling), and {@code kind} is
 * {@code ctm} or {@code cit}. When the same relative rule file exists
 * under both roots of one namespace, the {@code mcpatcher} copy wins
 * and the {@code optifine} copy is not scanned twice. Files are
 * processed in alphabetical path order, which is the order the grammar
 * gives competing rules.</p>
 *
 * <p>Unparseable or unreadable files are skipped and stay visible in
 * {@link Result#skipped()}; nothing is silently half-parsed.</p>
 */
public final class McPatcherPackScanner {

    private McPatcherPackScanner() {
    }

    public record Result(McPatcherPackIndex index, List<String> skipped) {
    }

    public static Result scan(PackResourceSource source) throws IOException {
        List<String> candidates = new ArrayList<>();
        for (String path : source.paths()) {
            if (parseLayout(path) != null) {
                candidates.add(path);
            }
        }
        candidates.sort(Comparator.naturalOrder());

        List<ScannedCtmRule> ctm = new ArrayList<>();
        List<CitRule> cit = new ArrayList<>();
        CustomColors colors = null;
        List<String> scanned = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String path : candidates) {
            Layout l = parseLayout(path);
            // mcpatcher/ shadows optifine/ for the same namespace + subpath.
            if (l.root().equals("optifine") && hasMcpatcherTwin(candidates, l)) {
                continue;
            }
            byte[] bytes = source.read(path);
            if (bytes == null) {
                skipped.add(path);
                continue;
            }
            McPatcherProperties props;
            try {
                props = McPatcherProperties.parse(new InputStreamReader(
                        new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException e) {
                skipped.add(path);
                continue;
            }
            scanned.add(path);
            if (l.kind().equals("color")) {
                // One color.properties per root wins by the twin rule above; a second
                // namespace's file does not exist in practice (the file is global),
                // so the first in path order is kept and later ones stay scanned-only.
                if (colors == null) {
                    colors = CustomColors.parse(props);
                }
            } else if (l.kind().equals("ctm")) {
                if (props.get("name") != null || props.get("heights") != null
                        || props.asMap().keySet().stream().anyMatch(key -> key.startsWith("ctm."))) {
                    skipped.add(path);
                    continue;
                }
                String dir = path.substring(0, path.lastIndexOf('/'));
                String assetsRoot = "assets/" + l.namespace();
                List<TileRef> tiles = TileRef.expand(props.tokens("tiles"), dir, assetsRoot);
                CtmRule parsed = CtmRule.parse(props, path);
                int repeatWidth = props.getInt("width", 1);
                int repeatHeight = props.getInt("height", 1);
                // method=repeat is the one grammar form whose dimensions are
                // load-bearing: the originals reject the rule outright when
                // width/height are missing or non-positive, or when the tile
                // count differs from width*height. Silently clamping to 1x1
                // (the old behaviour here) renders a broken pack wrong
                // instead of not at all, so the rule is skipped instead.
                if (parsed.method() == CtmRule.Method.REPEAT
                        && (repeatWidth <= 0 || repeatHeight <= 0
                            || tiles.size() != repeatWidth * repeatHeight)) {
                    skipped.add(path);
                    continue;
                }
                ctm.add(new ScannedCtmRule(
                        parsed,
                        tiles,
                        Math.max(1, repeatWidth),
                        Math.max(1, repeatHeight),
                        inferMatchBlocks(path),
                        path, TileRange.expand(props.tokens("metadata")),
                        props.getInt("tintIndex", -1) == -1
                                && props.get("tintBlock") == null
                                && (props.get("layer") == null || "cutout_mipped".equals(props.get("layer"))
                                    || "cutout".equals(props.get("layer"))),
                        "vertical+horizontal".equalsIgnoreCase(props.get("method"))));
            } else {
                cit.add(CitRule.parse(props, path));
            }
        }
        return new Result(new McPatcherPackIndex(
                List.copyOf(ctm), List.copyOf(cit), List.copyOf(scanned), colors),
                List.copyOf(skipped));
    }

    private static boolean hasMcpatcherTwin(List<String> candidates, Layout optifineLayout) {
        String twin = "assets/" + optifineLayout.namespace() + "/mcpatcher/" + optifineLayout.subpath();
        return candidates.contains(twin);
    }

    /** {@code block_<name>.properties} ⇒ matchBlocks {@code <name>}; anything else infers nothing. */
    static List<String> inferMatchBlocks(String propertiesPath) {
        String file = propertiesPath.substring(propertiesPath.lastIndexOf('/') + 1);
        if (file.startsWith("block_") && file.endsWith(".properties")) {
            String name = file.substring("block_".length(),
                    file.length() - ".properties".length());
            if (!name.isEmpty()) {
                return List.of(name);
            }
        }
        return List.of();
    }

    private record Layout(String namespace, String root, String kind, String subpath) {
    }

    /** Parses {@code assets/<ns>/<root>/<kind>/<rest>.properties}; null when not a rule file. */
    private static Layout parseLayout(String path) {
        if (!path.endsWith(".properties")) {
            return null;
        }
        String[] seg = path.split("/");
        if (seg.length < 4 || !seg[0].equals("assets")) {
            return null;
        }
        if (!seg[2].equals("mcpatcher") && !seg[2].equals("optifine")) {
            return null;
        }
        // MP-5: color.properties sits directly under the root, not in a kind directory.
        if (seg.length == 4 && seg[3].equals("color.properties")) {
            return new Layout(seg[1], seg[2], "color", "color.properties");
        }
        if (seg.length < 5) {
            return null;
        }
        if (!seg[3].equals("ctm") && !seg[3].equals("cit")) {
            return null;
        }
        StringBuilder sub = new StringBuilder();
        for (int i = 3; i < seg.length; i++) {
            if (i > 3) {
                sub.append('/');
            }
            sub.append(seg[i]);
        }
        return new Layout(seg[1], seg[2], seg[3], sub.toString());
    }
}
