package org.soutalab.facet.core.cem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parses G5 CEM {@code .jem} files (and referenced {@code .jpm} part models) into a validated
 * {@link CemProgram}. Any unknown part, unknown variable/function, type mismatch, missing
 * {@code .jpm}/{@code baseId}, or exceeded load-time bound throws {@link CemParseException} so the
 * entire {@code .jem} is rejected without partial application.
 */
public final class CemModelParser {

    /** Resolves pack-relative resource paths (e.g. {@code assets/minecraft/optifine/cem/hat.jpm}). */
    @FunctionalInterface
    public interface ResourceLoader {
        byte[] read(String packRelativePath) throws IOException;
    }

    private static final ResourceLoader NO_RESOURCES = path -> null;

    // Perf seat 414 (under #1822): these helpers ran the compiled
    // patterns' Matcher/list/regex split on every external .jpm
    // reference (resolveJpmPath) and every hierarchical part-path
    // lookup (resolvePartPath) while parsing CEM models. The segments
    // are now scanned in place in two passes (count, then fill an
    // exact-sized array), so the only allocations left are the result
    // array and its segment strings. The limit -1 ruling is kept
    // exactly: leading, doubled and trailing separators keep their
    // empty segments, and a string with no separator (or an empty
    // one) stays a single segment.

    /** Keep-trailing slash split, exactly as {@code String.split("/", -1)} ruled. */
    static String[] splitSlashKeepTrailing(String path) {
        return splitKeepTrailing(path, '/');
    }

    /** Keep-trailing colon split, exactly as {@code String.split(":", -1)} ruled. */
    static String[] splitColonKeepTrailing(String partPath) {
        return splitKeepTrailing(partPath, ':');
    }

    private static String[] splitKeepTrailing(String value, char separator) {
        int count = 1;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == separator) {
                count++;
            }
        }
        String[] segments = new String[count];
        int segment = 0;
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == separator) {
                segments[segment++] = value.substring(start, i);
                start = i + 1;
            }
        }
        segments[segment] = value.substring(start);
        return segments;
    }

    // Perf seat 521 (under #1822): a numeric animation value was spelled
    // out through new BigDecimal(Double.toString(value)).toPlainString()
    // on every numeric entry while parsing a CEM model. The plain
    // spelling is now read off the Double.toString token in place: a
    // token with no exponent already is its plain spelling (except
    // -0.0, whose sign BigDecimal dropped), and an exponent token is
    // the same digits with the point shifted by the exponent, filled
    // into one exact-sized char array. Trailing mantissa zeros keep
    // their places exactly as BigDecimal's scale ruled (1.0E-4 stays
    // 0.00010, 1.0E7 stays 10000000). Caller keeps the finite check:
    // Double.toString of a finite value is [-]digits.digits with an
    // optional E exponent, which is all this scan accepts.
    static String plainDecimalSpelling(double value) {
        String token = Double.toString(value);
        int e = token.indexOf('E');
        if (e < 0) {
            return token.equals("-0.0") ? "0.0" : token;
        }
        int exponent = 0;
        int i = e + 1;
        boolean exponentNegative = false;
        if (token.charAt(i) == '-') {
            exponentNegative = true;
            i++;
        }
        for (; i < token.length(); i++) {
            exponent = exponent * 10 + (token.charAt(i) - '0');
        }
        if (exponentNegative) {
            exponent = -exponent;
        }
        int dot = token.indexOf('.');
        boolean negative = token.charAt(0) == '-';
        int start = negative ? 1 : 0;
        int intLength = dot - start;
        int fracLength = e - dot - 1;
        int digitsLength = intLength + fracLength;
        int scale = fracLength - exponent;
        int signLength = negative ? 1 : 0;
        char[] out;
        int p = 0;
        if (scale <= 0) {
            out = new char[signLength + digitsLength - scale];
            if (negative) {
                out[p++] = '-';
            }
            token.getChars(start, dot, out, p);
            p += intLength;
            token.getChars(dot + 1, e, out, p);
            p += fracLength;
            Arrays.fill(out, p, out.length, '0');
        } else {
            int point = digitsLength - scale;
            if (point > 0) {
                out = new char[signLength + digitsLength + 1];
                if (negative) {
                    out[p++] = '-';
                }
                if (point <= intLength) {
                    token.getChars(start, start + point, out, p);
                    p += point;
                    out[p++] = '.';
                    token.getChars(start + point, dot, out, p);
                    p += intLength - point;
                    token.getChars(dot + 1, e, out, p);
                } else {
                    token.getChars(start, dot, out, p);
                    p += intLength;
                    int take = point - intLength;
                    token.getChars(dot + 1, dot + 1 + take, out, p);
                    p += take;
                    out[p++] = '.';
                    token.getChars(dot + 1 + take, e, out, p);
                }
            } else {
                out = new char[signLength + 2 - point + digitsLength];
                if (negative) {
                    out[p++] = '-';
                }
                out[p++] = '0';
                out[p++] = '.';
                Arrays.fill(out, p, p - point, '0');
                p += -point;
                token.getChars(start, dot, out, p);
                p += intLength;
                token.getChars(dot + 1, e, out, p);
            }
        }
        return new String(out);
    }

    private CemModelParser() {}

    public static CemProgram parse(String modelName, String jemJson) {
        return parse(modelName, "assets/minecraft/optifine/cem/" + modelName + ".jem",
                jemJson, NO_RESOURCES, null);
    }

    public static CemProgram parse(
            String modelName,
            String jemPath,
            String jemJson,
            ResourceLoader loader,
            Set<String> validVanillaParts) {
        CemJson.Obj root = CemJson.parseObject(jemJson);
        return new Session(modelName, jemPath, loader == null ? NO_RESOURCES : loader, validVanillaParts)
                .parseRoot(root);
    }

    /**
     * Resolves an external {@code .jpm} reference against the {@code .jem} file path.
     * <ul>
     *   <li>{@code ./foo} or bare {@code foo} -> relative to the {@code .jem} directory</li>
     *   <li>{@code ~/foo} -> relative to {@code assets/<namespace>/optifine/}</li>
     *   <li>path with {@code /} -> relative to {@code assets/<namespace>/}</li>
     * </ul>
     * Always appends {@code .jpm} if absent (an any-ASCII-case {@code .JPM}
     * extension already present is kept as authored) and rejects
     * {@code ..} traversal.
     */
    public static String resolveJpmPath(String jemPath, String modelRef) {
        if (modelRef == null || modelRef.isEmpty()) {
            throw new CemParseException("Empty external model reference");
        }
        String normalizedRef = modelRef.replace('\\', '/');
        // Only a .. path segment traverses; a .. substring inside a
        // name (hat..jpm, v1..2/hat) stays inside the pack.
        String[] segments = splitSlashKeepTrailing(normalizedRef);
        for (String segment : segments) {
            if (segment.equals("..")) {
                throw new CemParseException("External model path escapes pack root: " + modelRef);
            }
        }
        String jemNorm = jemPath.replace('\\', '/');
        int lastSlash = jemNorm.lastIndexOf('/');
        String jemDir = lastSlash >= 0 ? jemNorm.substring(0, lastSlash + 1) : "";
        String assetRoot = extractAssetRoot(jemNorm);

        // A "." segment is a no-op wherever it sits, not only as the
        // single leading "./": ././hat, folder/./hat, ~/shared/./hat
        // and /./hat kept the segment verbatim and resolved to a dead
        // path, rejecting the whole .jem as a missing external model.
        // Drop non-final "." segments after picking the base from the
        // authored prefix; a final "." stays part of the file name
        // spelling ("." alone still reads ..jpm), and ".." segments
        // already refused above.
        String base;
        int firstSegment = 0;
        if (normalizedRef.startsWith("./")) {
            base = jemDir;
        } else if (normalizedRef.startsWith("~/")) {
            base = assetRoot + "optifine/";
            firstSegment = 1;
        } else if (normalizedRef.indexOf('/') < 0) {
            base = jemDir;
        } else {
            base = assetRoot;
        }
        StringBuilder rest = new StringBuilder(normalizedRef.length());
        for (int i = firstSegment; i < segments.length; i++) {
            if (segments[i].equals(".") && i < segments.length - 1) {
                continue;
            }
            if (rest.length() > 0) {
                rest.append('/');
            }
            rest.append(segments[i]);
        }
        String restPath = rest.toString();
        String withExt = restPath.length() >= 4
                && asciiRegionMatchesIgnoreCase(restPath, restPath.length() - 4, ".jpm")
                ? restPath : restPath + ".jpm";
        return collapseSlashes(base + withExt);
    }

    private static String extractAssetRoot(String jemNorm) {
        // The assets segment is recognised in any ASCII case (the
        // scanner carries the pack's actual spelling into jemPath), and
        // the actual spelling + namespace are preserved so ~/ and folder
        // .jpm references resolve inside the same tree. Matching is
        // ASCII-only: regionMatches(ignoreCase) also folds Unicode case,
        // so a long-s a\u017fsets/ tree resolved as the assets root
        // instead of falling back like any other mistyped segment.
        if (asciiRegionMatchesIgnoreCase(jemNorm, 0, "assets/")) {
            int nsEnd = jemNorm.indexOf('/', "assets/".length());
            if (nsEnd > "assets/".length()) {
                return jemNorm.substring(0, nsEnd + 1);
            }
        }
        return "assets/minecraft/";
    }

    private static String collapseSlashes(String path) {
        StringBuilder sb = new StringBuilder(path.length());
        boolean prevSlash = false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '/') {
                if (!prevSlash) {
                    sb.append(c);
                }
                prevSlash = true;
            } else {
                sb.append(c);
                prevSlash = false;
            }
        }
        return sb.toString();
    }

    /** ASCII-only case-insensitive match for the fixed ASCII spellings above. */
    private static boolean asciiEqualsIgnoreCase(String a, String b) {
        return a.length() == b.length() && asciiRegionMatchesIgnoreCase(a, 0, b);
    }

    private static boolean asciiRegionMatchesIgnoreCase(String s, int offset, String target) {
        if (offset < 0 || offset + target.length() > s.length()) {
            return false;
        }
        for (int i = 0; i < target.length(); i++) {
            char x = s.charAt(offset + i);
            char y = target.charAt(i);
            if (x >= 'A' && x <= 'Z') {
                x = (char) (x + ('a' - 'A'));
            }
            if (y >= 'A' && y <= 'Z') {
                y = (char) (y + ('a' - 'A'));
            }
            if (x != y) {
                return false;
            }
        }
        return true;
    }

    private static final class Session {
        private final String modelName;
        private final String jemPath;
        private final ResourceLoader loader;
        private final Set<String> validVanillaParts;

        private final List<CemProgram.PartSlot> parts = new ArrayList<>();
        private final Map<String, Integer> vanillaIndices = new LinkedHashMap<>();
        private final List<Float> initialValues = new ArrayList<>();
        private final Set<Integer> smoothIds = new HashSet<>();
        private int totalBoxes;
        private int totalSprites;
        private int totalAnimations;

        Session(String modelName, String jemPath, ResourceLoader loader, Set<String> validVanillaParts) {
            this.modelName = modelName;
            this.jemPath = jemPath;
            this.loader = loader;
            this.validVanillaParts = validVanillaParts;
        }

        CemProgram parseRoot(CemJson.Obj root) {
            String texturePath = optionalString(root, "texture");
            int[] rootTexSize = optionalTextureSize(root, 64, 32);
            float shadowSize = optionalFloat(root, "shadowSize", 1.0f);

            if (validVanillaParts != null) {
                for (String vp : validVanillaParts) {
                    ensureVanillaPart(vp);
                }
            }

            CemJson modelsJson = root.get("models");
            if (modelsJson == null) {
                return new CemProgram(modelName, texturePath, rootTexSize[0], rootTexSize[1], shadowSize,
                        parts, List.of(), smoothIds, toFloatArray(initialValues));
            }
            if (!(modelsJson instanceof CemJson.Arr modelsArr)) {
                throw new CemParseException("'models' must be a JSON array");
            }
            if (modelsArr.size() > CemLimits.MAX_MODELS) {
                throw new CemParseException("models count exceeds max " + CemLimits.MAX_MODELS);
            }

            // Pass 1: merge baseId / external .jpm in models order and build all parts first
            Map<String, CemJson.Obj> baseById = new HashMap<>();
            List<PendingEntry> pending = new ArrayList<>(modelsArr.size());

            for (CemJson elem : modelsArr.elements()) {
                if (!(elem instanceof CemJson.Obj rawObj)) {
                    throw new CemParseException("Each element of 'models' must be a JSON object");
                }
                CemJson.Obj merged = mergeBaseAndExternal(rawObj, baseById, 0);
                String partName = optionalString(merged, "part");
                if (partName == null || partName.isEmpty()) {
                    throw new CemParseException("Model entry is missing required 'part'");
                }
                if (validVanillaParts != null && !validVanillaParts.contains(partName)) {
                    throw new CemParseException("Unknown vanilla part '" + partName + "'");
                }
                int vanillaIdx = ensureVanillaPart(partName);
                boolean attach = optionalBool(merged, "attach", false);
                CemPart customPart = buildPart(merged, vanillaIdx, rootTexSize[0], rootTexSize[1], texturePath);
                pending.add(new PendingEntry(partName, vanillaIdx, attach, customPart, merged.get("animations")));
            }

            // Pass 2: parse animations after all parts exist so cross-part references resolve cleanly
            List<CemModelEntry> entries = new ArrayList<>(pending.size());
            for (PendingEntry pe : pending) {
                List<CemAnimation> anims = parseAnimations(pe);
                entries.add(new CemModelEntry(pe.vanillaPart, pe.vanillaPartIndex, pe.attach,
                        pe.customPart, anims));
            }

            return new CemProgram(modelName, texturePath, rootTexSize[0], rootTexSize[1], shadowSize,
                    parts, entries, smoothIds, toFloatArray(initialValues));
        }

        private record PendingEntry(
                String vanillaPart,
                int vanillaPartIndex,
                boolean attach,
                CemPart customPart,
                CemJson animationsJson) {}

        /**
         * G5 merge order: baseId defaults -> external .jpm defaults -> register own id.
         * Inline keys always win; "id" is never copied from defaults.
         */
        private CemJson.Obj mergeBaseAndExternal(
                CemJson.Obj raw, Map<String, CemJson.Obj> baseById, int jpmDepth) {
            if (jpmDepth > CemLimits.MAX_JPM_DEPTH) {
                throw new CemParseException("External model nesting exceeds max depth " + CemLimits.MAX_JPM_DEPTH);
            }
            Map<String, CemJson> merged = new LinkedHashMap<>(raw.entries());

            String baseId = optionalString(raw, "baseId");
            if (baseId != null) {
                CemJson.Obj baseObj = baseById.get(baseId);
                if (baseObj == null) {
                    throw new CemParseException("Unknown baseId '" + baseId + "'");
                }
                copyMissingExcludingId(baseObj, merged);
            }

            String modelRef = optionalString(new CemJson.Obj(merged), "model");
            if (modelRef != null) {
                String resolvedPath = resolveJpmPath(jemPath, modelRef);
                byte[] bytes = null;
                try {
                    // Windows-authored packs ship hat.JPM beside a bare
                    // "hat" ref (or name hat.JPM while the file is
                    // hat.jpm) in a zip / on a case-sensitive file
                    // system, and the mixed spellings (hat.Jpm) are the
                    // same authoring accident: resolveJpmPath already
                    // keeps any-case .jpm as authored, so every
                    // extension case variant is a possible file. The
                    // resolved spelling is read first, so the canonical
                    // lowercase file wins a bare ref and an authored
                    // spelling wins its own file; .jpm/.JPM come next,
                    // then the mixed spellings. The stem and folders
                    // stay exact.
                    String stem = resolvedPath.substring(0, resolvedPath.length() - 4);
                    List<String> candidates = new ArrayList<>();
                    candidates.add(resolvedPath);
                    for (String ext : List.of(".jpm", ".JPM", ".Jpm", ".jPm",
                            ".jpM", ".JPm", ".JpM", ".jPM")) {
                        String candidate = stem + ext;
                        if (!candidates.contains(candidate)) {
                            candidates.add(candidate);
                        }
                    }
                    for (String candidate : candidates) {
                        bytes = loader.read(candidate);
                        if (bytes != null) {
                            break;
                        }
                    }
                } catch (IOException e) {
                    throw new CemParseException("Failed reading external model '" + resolvedPath + "'", e);
                }
                if (bytes == null) {
                    throw new CemParseException("Missing external model '" + resolvedPath + "'");
                }
                CemJson.Obj jpmObj = CemJson.parseObject(new String(bytes, StandardCharsets.UTF_8));
                copyMissingExcludingId(jpmObj, merged);
            }

            CemJson.Obj result = new CemJson.Obj(merged);
            String ownId = optionalString(result, "id");
            if (ownId != null && !ownId.isEmpty()) {
                baseById.put(ownId, result);
            }
            return result;
        }

        private static void copyMissingExcludingId(CemJson.Obj source, Map<String, CemJson> target) {
            for (Map.Entry<String, CemJson> e : source.entries().entrySet()) {
                if ("id".equals(e.getKey())) {
                    continue;
                }
                target.putIfAbsent(e.getKey(), e.getValue());
            }
        }

        private int ensureVanillaPart(String name) {
            Integer existing = vanillaIndices.get(name);
            if (existing != null) {
                return existing;
            }
            int idx = allocatePartSlot(name, true, -1, null,
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1);
            vanillaIndices.put(name, idx);
            return idx;
        }

        private CemPart buildPart(CemJson.Obj obj, int parentIndex, int parentTexW, int parentTexH,
                String parentTexture) {
            if (parts.size() >= CemLimits.MAX_PART_NODES) {
                throw new CemParseException("Part node count exceeds max " + CemLimits.MAX_PART_NODES);
            }
            String id = optionalString(obj, "id");
            String ownTexture = optionalString(obj, "texture");
            String texture = ownTexture == null || asciiBlank(ownTexture) ? parentTexture : ownTexture;
            int[] texSize = optionalTextureSize(obj, parentTexW, parentTexH);
            String invertAxis = optionalString(obj, "invertAxis");
            if (invertAxis == null) {
                invertAxis = "";
            }
            int invertMask = validateAxisLetters(invertAxis, "invertAxis", "xyz");
            boolean invX = (invertMask & 1) != 0;
            boolean invY = (invertMask & 2) != 0;
            boolean invZ = (invertMask & 4) != 0;

            float[] translate = optionalFloatTriple(obj, "translate", 0f, 0f, 0f);
            float tx = invX ? -translate[0] : translate[0];
            float ty = invY ? -translate[1] : translate[1];
            float tz = invZ ? -translate[2] : translate[2];

            // JSON rotate is in degrees; convert to radians after invertAxis sign flip
            float[] rotateDeg = optionalFloatTriple(obj, "rotate", 0f, 0f, 0f);
            float rx = (float) Math.toRadians(invX ? -rotateDeg[0] : rotateDeg[0]);
            float ry = (float) Math.toRadians(invY ? -rotateDeg[1] : rotateDeg[1]);
            float rz = (float) Math.toRadians(invZ ? -rotateDeg[2] : rotateDeg[2]);

            float scale = optionalFloat(obj, "scale", 1.0f);
            float[] offset = optionalFloatTriple(obj, "offset", 0f, 0f, 0f);

            String mirrorTex = optionalString(obj, "mirrorTexture");
            int mirrorMask = mirrorTex == null
                    ? 0 : validateAxisLetters(mirrorTex, "mirrorTexture", "uv");
            boolean mirrorU = (mirrorMask & 1) != 0;
            boolean mirrorV = (mirrorMask & 2) != 0;

            List<CemBox> boxes = parseBoxes(obj, invX, invY, invZ, mirrorU, mirrorV);
            List<CemSprite> sprites = parseSprites(obj, invX, invY, invZ);

            // Reserve slot index in pre-order before recursing into submodels
            int myIndex = allocatePartSlot(id, false, parentIndex, null,
                    tx, ty, tz, rx, ry, rz, offset[0], offset[1], offset[2], scale, scale, scale);

            List<CemPart> submodels = new ArrayList<>();
            CemJson singleSub = obj.get("submodel");
            if (singleSub != null && !(singleSub instanceof CemJson.Null)) {
                if (!(singleSub instanceof CemJson.Obj subObj)) {
                    throw new CemParseException("'submodel' must be a JSON object");
                }
                submodels.add(buildPart(subObj, myIndex, texSize[0], texSize[1], texture));
            }
            CemJson multiSubs = obj.get("submodels");
            if (multiSubs != null && !(multiSubs instanceof CemJson.Null)) {
                if (!(multiSubs instanceof CemJson.Arr subArr)) {
                    throw new CemParseException("'submodels' must be a JSON array");
                }
                for (CemJson elem : subArr.elements()) {
                    if (!(elem instanceof CemJson.Obj subObj)) {
                        throw new CemParseException("Each element of 'submodels' must be a JSON object");
                    }
                    submodels.add(buildPart(subObj, myIndex, texSize[0], texSize[1], texture));
                }
            }

            CemPart part = new CemPart(
                    myIndex, parentIndex, id,
                    tx, ty, tz, rx, ry, rz, scale,
                    offset[0], offset[1], offset[2],
                    texSize[0], texSize[1], mirrorU, mirrorV, invertAxis, texture,
                    boxes, sprites, submodels);
            parts.set(myIndex, new CemProgram.PartSlot(myIndex, id, false, parentIndex, part));
            return part;
        }

        private int allocatePartSlot(
                String id, boolean vanilla, int parentIndex, CemPart part,
                float tx, float ty, float tz,
                float rx, float ry, float rz,
                float ox, float oy, float oz,
                float sx, float sy, float sz) {
            if (parts.size() >= CemLimits.MAX_PART_NODES) {
                throw new CemParseException("Part node count exceeds max " + CemLimits.MAX_PART_NODES);
            }
            int idx = parts.size();
            parts.add(new CemProgram.PartSlot(idx, id, vanilla, parentIndex, part));
            // Order MUST match CemVariableType.ordinal(): TX,TY,TZ, RX,RY,RZ, OX,OY,OZ, SX,SY,SZ
            initialValues.add(tx); initialValues.add(ty); initialValues.add(tz);
            initialValues.add(rx); initialValues.add(ry); initialValues.add(rz);
            initialValues.add(ox); initialValues.add(oy); initialValues.add(oz);
            initialValues.add(sx); initialValues.add(sy); initialValues.add(sz);
            return idx;
        }

        private List<CemBox> parseBoxes(
                CemJson.Obj obj, boolean invX, boolean invY, boolean invZ,
                boolean mirrorU, boolean mirrorV) {
            CemJson boxesJson = obj.get("boxes");
            if (boxesJson == null || boxesJson instanceof CemJson.Null) {
                return List.of();
            }
            if (!(boxesJson instanceof CemJson.Arr arr)) {
                throw new CemParseException("'boxes' must be a JSON array");
            }
            if (arr.size() > CemLimits.MAX_BOXES_PER_PART) {
                throw new CemParseException("Part boxes count exceeds max " + CemLimits.MAX_BOXES_PER_PART);
            }
            List<CemBox> out = new ArrayList<>(arr.size());
            for (CemJson elem : arr.elements()) {
                if (!(elem instanceof CemJson.Obj bObj)) {
                    throw new CemParseException("Each box must be a JSON object");
                }
                totalBoxes++;
                if (totalBoxes > CemLimits.MAX_TOTAL_BOXES) {
                    throw new CemParseException("Total boxes count exceeds max " + CemLimits.MAX_TOTAL_BOXES);
                }
                float[] coords = requireFloatArray(bObj, "coordinates", 6);
                float x = invertedCoordinate(coords[0], coords[3], invX);
                float y = invertedCoordinate(coords[1], coords[4], invY);
                float z = invertedCoordinate(coords[2], coords[5], invZ);
                // G5 reads sizeAdd only (never sizesAdd)
                float sizeAdd = optionalFloat(bObj, "sizeAdd", 0.0f);

                // An explicit null is absent, as in every optional* helper: it must not
                // switch the box out of per-face UV mode into textureOffset mode.
                CemJson textureOffset = bObj.get("textureOffset");
                if (textureOffset != null && !(textureOffset instanceof CemJson.Null)) {
                    int[] uv = optionalIntPair(bObj, "textureOffset", 0, 0);
                    // G5 casts width/height/depth to int in textureOffset mode
                    out.add(new CemBox(
                            x, y, z,
                            (int) coords[3], (int) coords[4], (int) coords[5],
                            sizeAdd, false, uv[0], uv[1], null, mirrorU, mirrorV));
                } else {
                    CemBox.FaceUvs faceUvs = new CemBox.FaceUvs(
                            optionalFaceUv(bObj, "uvNorth", "uvFront"),
                            optionalFaceUv(bObj, "uvSouth", "uvBack"),
                            optionalFaceUv(bObj, "uvEast", "uvRight"),
                            optionalFaceUv(bObj, "uvWest", "uvLeft"),
                            optionalFaceUv(bObj, "uvUp"),
                            optionalFaceUv(bObj, "uvDown"));
                    out.add(new CemBox(
                            x, y, z,
                            coords[3], coords[4], coords[5],
                            sizeAdd, true, 0, 0, faceUvs, mirrorU, mirrorV));
                }
            }
            return out;
        }

        private List<CemSprite> parseSprites(CemJson.Obj obj, boolean invX, boolean invY, boolean invZ) {
            CemJson spritesJson = obj.get("sprites");
            if (spritesJson == null || spritesJson instanceof CemJson.Null) {
                return List.of();
            }
            if (!(spritesJson instanceof CemJson.Arr arr)) {
                throw new CemParseException("'sprites' must be a JSON array");
            }
            if (arr.size() > CemLimits.MAX_SPRITES_PER_PART) {
                throw new CemParseException("Part sprites count exceeds max " + CemLimits.MAX_SPRITES_PER_PART);
            }
            List<CemSprite> out = new ArrayList<>(arr.size());
            for (CemJson elem : arr.elements()) {
                if (!(elem instanceof CemJson.Obj sObj)) {
                    throw new CemParseException("Each sprite must be a JSON object");
                }
                totalSprites++;
                if (totalSprites > CemLimits.MAX_TOTAL_SPRITES) {
                    throw new CemParseException("Total sprites count exceeds max " + CemLimits.MAX_TOTAL_SPRITES);
                }
                int[] uv = optionalIntPair(sObj, "textureOffset", 0, 0);
                float[] coords = requireFloatArray(sObj, "coordinates", 6);
                float x = invertedCoordinate(coords[0], coords[3], invX);
                float y = invertedCoordinate(coords[1], coords[4], invY);
                float z = invertedCoordinate(coords[2], coords[5], invZ);
                float sizeAdd = optionalFloat(sObj, "sizeAdd", 0.0f);
                out.add(new CemSprite(uv[0], uv[1], x, y, z, coords[3], coords[4], coords[5], sizeAdd));
            }
            return out;
        }

        private List<CemAnimation> parseAnimations(PendingEntry pe) {
            CemJson animsJson = pe.animationsJson;
            if (animsJson == null || animsJson instanceof CemJson.Null) {
                return List.of();
            }
            if (!(animsJson instanceof CemJson.Arr arr)) {
                throw new CemParseException("'animations' must be a JSON array");
            }
            List<CemAnimation> out = new ArrayList<>();
            CemExprParser.VariableResolver resolver = name -> resolveModelVar(name, pe);
            for (CemJson elem : arr.elements()) {
                if (!(elem instanceof CemJson.Obj animObj)) {
                    throw new CemParseException("Each element of 'animations' must be a JSON object");
                }
                for (Map.Entry<String, CemJson> kv : animObj.entries().entrySet()) {
                    if (out.size() >= CemLimits.MAX_ANIMATIONS_PER_PART) {
                        throw new CemParseException(
                                "Part animations count exceeds max " + CemLimits.MAX_ANIMATIONS_PER_PART);
                    }
                    totalAnimations++;
                    if (totalAnimations > CemLimits.MAX_TOTAL_ANIMATIONS) {
                        throw new CemParseException(
                                "Total animations count exceeds max " + CemLimits.MAX_TOTAL_ANIMATIONS);
                    }
                    CemExpr.ModelVar target = resolveModelVar(kv.getKey(), pe);
                    if (target == null) {
                        throw new CemParseException("Cannot resolve animation target '" + kv.getKey() + "'");
                    }
                    String exprSrc = extractExprString(kv.getKey(), kv.getValue());
                    CemExpr expr = CemExprParser.parseFloat(exprSrc, resolver, smoothIds);
                    out.add(new CemAnimation(target.partIndex(), target.variable(), expr));
                }
            }
            return out;
        }

        private static String extractExprString(String key, CemJson value) {
            if (value instanceof CemJson.Str s) {
                return s.value();
            }
            if (value instanceof CemJson.Num n) {
                // Double.toString writes 0.0001 as "1.0E-4" and 10000000 as "1.0E7", which the
                // expression grammar rejects (no scientific notation), so one small or large
                // numeric animation value rejected the whole .jem. Spell it out in plain digits.
                if (!Double.isFinite(n.value())) {
                    throw new CemParseException("Animation value for '" + key + "' must be a finite number");
                }
                return plainDecimalSpelling(n.value());
            }
            throw new CemParseException("Animation value for '" + key + "' must be a string or number");
        }

        private CemExpr.ModelVar resolveModelVar(String fullName, PendingEntry pe) {
            if (fullName == null) {
                return null;
            }
            int dot = fullName.indexOf('.');
            if (dot <= 0 || dot != fullName.lastIndexOf('.') || dot == fullName.length() - 1) {
                return null;
            }
            String partPath = fullName.substring(0, dot);
            String varName = fullName.substring(dot + 1);
            CemVariableType varType = CemVariableType.parse(varName);
            if (varType == null) {
                return null;
            }
            int partIndex = resolvePartPath(partPath, pe);
            if (partIndex < 0) {
                return null;
            }
            return new CemExpr.ModelVar(partIndex, varType);
        }

        /**
         * Resolves {@code this}, {@code part}, {@code :sub}, {@code <vanillaPart>}, {@code <id>},
         * and hierarchical {@code <root>:<sub1>:<sub2>} paths.
         */
        private int resolvePartPath(String partPath, PendingEntry pe) {
            if (partPath.isEmpty()) {
                return -1;
            }
            if (partPath.startsWith(":")) {
                String rest = partPath.substring(1);
                if (rest.isEmpty()) {
                    return -1;
                }
                return descendSubmodels(pe.customPart, splitColonKeepTrailing(rest), 0);
            }
            String[] segs = splitColonKeepTrailing(partPath);
            String first = segs[0];
            int rootIdx = resolveRootSegment(first, pe);
            if (rootIdx < 0) {
                return -1;
            }
            if (segs.length == 1) {
                return rootIdx;
            }
            CemProgram.PartSlot rootSlot = parts.get(rootIdx);
            if (rootSlot.customPart() != null) {
                return descendSubmodels(rootSlot.customPart(), segs, 1);
            }
            // Vanilla root: search custom parts attached to this vanilla part
            return descendFromVanilla(rootIdx, segs, 1);
        }

        private int resolveRootSegment(String seg, PendingEntry pe) {
            // The reserved this/part roots are recognised in any ASCII
            // case, like the animation variable seat (this.TX) and the
            // axis-letter fields: THIS.tx or Part.tx means that root,
            // not an unresolvable target that rejects the whole model.
            // Matching is ASCII-only: equalsIgnoreCase also folds Unicode
            // case, so a long-s thi\u017f.tx resolved as the this root
            // instead of rejecting like any other mistyped target.
            // Vanilla part names and custom part ids below keep their
            // exact case.
            if (asciiEqualsIgnoreCase(seg, "this")) {
                return pe.customPart.index();
            }
            if (asciiEqualsIgnoreCase(seg, "part")) {
                return pe.vanillaPartIndex;
            }
            Integer vanillaIdx = vanillaIndices.get(seg);
            if (vanillaIdx != null) {
                return vanillaIdx;
            }
            // Depth-first search across custom parts by id (first match wins)
            for (CemProgram.PartSlot slot : parts) {
                if (!slot.vanilla() && seg.equals(slot.id())) {
                    return slot.index();
                }
            }
            return -1;
        }

        private int descendFromVanilla(int vanillaIdx, String[] segs, int segPos) {
            String targetId = segs[segPos];
            for (CemProgram.PartSlot slot : parts) {
                if (!slot.vanilla() && slot.parentIndex() == vanillaIdx && slot.customPart() != null) {
                    CemPart match = findPartOrDescendant(slot.customPart(), targetId);
                    if (match != null) {
                        if (segPos == segs.length - 1) {
                            return match.index();
                        }
                        int deeper = descendSubmodels(match, segs, segPos + 1);
                        if (deeper >= 0) {
                            return deeper;
                        }
                    }
                }
            }
            return -1;
        }

        private static int descendSubmodels(CemPart root, String[] segs, int segPos) {
            CemPart cur = root;
            for (int i = segPos; i < segs.length; i++) {
                String target = segs[i];
                if (target.isEmpty()) {
                    return -1;
                }
                CemPart next = findDescendant(cur, target);
                if (next == null) {
                    return -1;
                }
                cur = next;
            }
            return cur.index();
        }

        private static CemPart findPartOrDescendant(CemPart root, String id) {
            if (id.equals(root.id())) {
                return root;
            }
            return findDescendant(root, id);
        }

        private static CemPart findDescendant(CemPart parent, String id) {
            for (CemPart child : parent.submodels()) {
                if (id.equals(child.id())) {
                    return child;
                }
                CemPart nested = findDescendant(child, id);
                if (nested != null) {
                    return nested;
                }
            }
            return null;
        }

        // invertAxis/mirrorTexture are letter sets ("xy", "uv"). The
        // substring checks below would read any word containing those
        // letters as a set - "xray" inverts x+y, "true" mirrors U - so
        // a letter outside the set (or any other non-separator) refuses
        // the model instead of silently flipping. Case, duplicates and
        // separators keep their existing meaning.
        // Returns a mask with one bit per letter in {@code allowed}
        // (bit i for allowed.charAt(i)), gathered during the validation
        // walk itself. Callers used to rescan the value with up to six
        // indexOf probes (lower and upper case per letter) after this
        // walk had already seen every character. A bit is set only for
        // the exact ASCII letter in either case, exactly what those
        // probes matched; validation (including its Unicode-aware
        // lower-casing) and refusal text are unchanged.
        private static int validateAxisLetters(String value, String key, String allowed) {
            int mask = 0;
            for (int i = 0; i < value.length(); i++) {
                char raw = value.charAt(i);
                char c = Character.toLowerCase(raw);
                int index = allowed.indexOf(c);
                if (index >= 0) {
                    if (raw == c || raw == Character.toUpperCase(c)) {
                        mask |= 1 << index;
                    }
                    continue;
                }
                if (" ,;/-_".indexOf(c) >= 0) {
                    continue;
                }
                throw new CemParseException("Field '" + key + "' may only contain the letters '"
                        + allowed + "', got '" + value + "'");
            }
            return mask;
        }

        private static String optionalString(CemJson.Obj obj, String key) {
            CemJson v = obj.get(key);
            if (v == null || v instanceof CemJson.Null) {
                return null;
            }
            if (v instanceof CemJson.Str s) {
                return s.value();
            }
            throw new CemParseException("Field '" + key + "' must be a string");
        }

        private static boolean optionalBool(CemJson.Obj obj, String key, boolean def) {
            CemJson v = obj.get(key);
            if (v == null || v instanceof CemJson.Null) {
                return def;
            }
            if (v instanceof CemJson.Bool b) {
                return b.value();
            }
            throw new CemParseException("Field '" + key + "' must be a boolean");
        }

        private static float optionalFloat(CemJson.Obj obj, String key, float def) {
            CemJson v = obj.get(key);
            if (v == null || v instanceof CemJson.Null) {
                return def;
            }
            if (v instanceof CemJson.Num n) {
                return finiteFloat(key, n);
            }
            throw new CemParseException("Field '" + key + "' must be a number");
        }

        /**
         * A JSON number reaches a float slot through a narrowing cast: the parser refuses
         * non-finite doubles at lex time, but a finite double past {@link Float#MAX_VALUE}
         * (say {@code 1e39}) silently becomes {@code Infinity} here, corrupting the
         * transform it feeds. Refuse the whole .jem with the field named.
         */
        private static float finiteFloat(String key, CemJson.Num n) {
            float f = n.floatValue();
            if (!Float.isFinite(f)) {
                throw new CemParseException(
                        "Field '" + key + "' must be a finite number, got " + n.value());
            }
            return f;
        }

        /**
         * The {@code invertAxis} adjustment {@code -coordinate - size} combines two
         * values {@link #finiteFloat} already accepted, yet their sum can still pass
         * {@link Float#MAX_VALUE}: {@code coordinates} of {@code [3e38,0,0,3e38,1,1]}
         * under {@code invertAxis:"x"} froze a box at {@code x = -Infinity}. Refuse
         * the whole .jem naming the field, like the sibling non-finite fields, so the
         * pack scan skips this model instead of the record guard escaping as an
         * uncaught exception.
         */
        private static float invertedCoordinate(float coordinate, float size, boolean invert) {
            float adjusted = invert ? -coordinate - size : coordinate;
            if (!Float.isFinite(adjusted)) {
                throw new CemParseException(
                        "Field 'coordinates' must stay finite after invertAxis, got "
                                + coordinate + " with size " + size);
            }
            return adjusted;
        }

        /**
         * The int cast saturates instead of failing: {@code 1e20} silently becomes
         * {@link Integer#MAX_VALUE} and NaN becomes 0, rewriting textureSize/textureOffset.
         * Refuse values outside the int range; in-range fractional values keep the
         * cast's truncation, matching how a G5 loader reads them.
         */
        private static int intRange(String key, CemJson.Num n) {
            double d = n.value();
            if (!(d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE)) {
                throw new CemParseException(
                        "Field '" + key + "' must be a number inside the int range, got " + d);
            }
            return n.intValue();
        }

        private static int[] optionalIntPair(CemJson.Obj obj, String key, int def0, int def1) {
            CemJson v = obj.get(key);
            if (v == null || v instanceof CemJson.Null) {
                return new int[] { def0, def1 };
            }
            if (v instanceof CemJson.Arr arr && arr.size() == 2
                    && arr.get(0) instanceof CemJson.Num n0
                    && arr.get(1) instanceof CemJson.Num n1) {
                return new int[] { intRange(key, n0), intRange(key, n1) };
            }
            throw new CemParseException("Field '" + key + "' must be a 2-number array");
        }

        /**
         * A texture dimension of zero or less has no valid meaning, yet it was stored
         * as declared (and inherited by submodels); a fractional value below 1 also
         * truncated to a stored 0. Refuse the whole .jem naming the field, like the
         * sibling garbled/out-of-range CEM fields, instead of clamping or defaulting.
         * {@code textureOffset} keeps using {@link #optionalIntPair}: a negative UV
         * offset is legitimate.
         */
        private static int[] optionalTextureSize(CemJson.Obj obj, int def0, int def1) {
            int[] size = optionalIntPair(obj, "textureSize", def0, def1);
            if (size[0] <= 0 || size[1] <= 0) {
                throw new CemParseException("Field 'textureSize' dimensions must be positive, got ["
                        + size[0] + ", " + size[1] + "]");
            }
            return size;
        }

        private static float[] optionalFloatTriple(CemJson.Obj obj, String key, float d0, float d1, float d2) {
            CemJson v = obj.get(key);
            if (v == null || v instanceof CemJson.Null) {
                return new float[] { d0, d1, d2 };
            }
            return requireFloatArray(obj, key, 3);
        }

        private static float[] requireFloatArray(CemJson.Obj obj, String key, int expectedLen) {
            CemJson v = obj.get(key);
            if (!(v instanceof CemJson.Arr arr) || arr.size() != expectedLen) {
                throw new CemParseException("Field '" + key + "' must be a " + expectedLen + "-number array");
            }
            float[] out = new float[expectedLen];
            for (int i = 0; i < expectedLen; i++) {
                if (!(arr.get(i) instanceof CemJson.Num n)) {
                    throw new CemParseException("Field '" + key + "' element " + i + " must be a number");
                }
                out[i] = finiteFloat(key, n);
            }
            return out;
        }

        /**
         * The documented alias spellings ({@code uvFront}/{@code uvBack}/{@code uvRight}/
         * {@code uvLeft}) read as their canonical face when that key is absent; when both
         * are present the canonical key wins and the alias is not read.
         */
        private static CemBox.FaceUv optionalFaceUv(CemJson.Obj obj, String key, String aliasKey) {
            CemJson canonical = obj.get(key);
            if (canonical == null || canonical instanceof CemJson.Null) {
                return optionalFaceUv(obj, aliasKey);
            }
            return optionalFaceUv(obj, key);
        }

        private static CemBox.FaceUv optionalFaceUv(CemJson.Obj obj, String key) {
            CemJson v = obj.get(key);
            if (v == null || v instanceof CemJson.Null) {
                return null;
            }
            float[] uv = requireFloatArray(obj, key, 4);
            return new CemBox.FaceUv(uv[0], uv[1], uv[2], uv[3]);
        }

        // JSON string whitespace here is ASCII: String.isBlank also
        // accepts Unicode whitespace and FS-GS-RS-US, so a part texture
        // made only of those read as absent and silently inherited the
        // parent sheet instead of keeping its literal (differing) sheet.
        // Only an ASCII-blank texture inherits, like the neighbouring
        // ASCII-only seats; canonical and padded names are unchanged.
        private static boolean asciiBlank(String value) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r' && c != '\u000b' && c != '\f') {
                    return false;
                }
            }
            return true;
        }

        private static float[] toFloatArray(List<Float> list) {
            float[] out = new float[list.size()];
            for (int i = 0; i < list.size(); i++) {
                out[i] = list.get(i);
            }
            return out;
        }
    }
}
