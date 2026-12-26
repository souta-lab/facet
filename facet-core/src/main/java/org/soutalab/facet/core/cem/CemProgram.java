package org.soutalab.facet.core.cem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable, validated G5 CEM program parsed from one {@code .jem} file (and any referenced
 * {@code .jpm} files). Holds the ordered {@code models} entries, the flat addressable part table,
 * each part's sequential update plan, and pure helpers for per-entity state creation, animation
 * evaluation, {@code attach} composition, and hierarchical transform composition.
 */
public final class CemProgram {

    public record PartSlot(
            int index,
            String id,
            boolean vanilla,
            int parentIndex,
            CemPart customPart) {
        public PartSlot {
            // The parser allocates slots in pre-order: a vanilla root
            // (parentIndex -1, no custom geometry, named by its vanilla
            // part id), then each custom part under an earlier slot,
            // first as a placeholder and finally carrying the CemPart
            // built for that same index/parent/id. A directly built
            // slot could freeze a negative or self/later parent (the
            // world-matrix walk then cycles or reads another part's
            // transform), a vanilla slot carrying custom geometry, or
            // a custom part that disagrees with its slot, so the flat
            // table and the part tree would key the same part two ways.
            if (index < 0) {
                throw new IllegalArgumentException(
                        "PartSlot index must not be negative: " + index);
            }
            if (parentIndex < -1 || parentIndex >= index) {
                throw new IllegalArgumentException(
                        "PartSlot parentIndex must be -1 or an earlier part slot: parentIndex="
                                + parentIndex + " index=" + index);
            }
            if (vanilla && (id == null || parentIndex != -1 || customPart != null)) {
                throw new IllegalArgumentException(
                        "PartSlot vanilla slot must name its part with no parent or custom part: id="
                                + id + " parentIndex=" + parentIndex
                                + " customPart=" + customPart);
            }
            if (customPart != null && (customPart.index() != index
                    || customPart.parentIndex() != parentIndex
                    || !Objects.equals(customPart.id(), id))) {
                throw new IllegalArgumentException(
                        "PartSlot customPart must agree with its slot: index=" + index
                                + " parentIndex=" + parentIndex + " id=" + id
                                + " customPart index=" + customPart.index()
                                + " parentIndex=" + customPart.parentIndex()
                                + " id=" + customPart.id());
            }
        }
    }

    public record VanillaPartSpec(String name, List<String> knownChildNames) {
        public VanillaPartSpec {
            Objects.requireNonNull(name, "name");
            knownChildNames = List.copyOf(knownChildNames);
        }
    }

    public record ChildRef(String vanillaChildName, CemModelEntry customEntry) {
        public ChildRef {
            // compose() files exactly one side: a known vanilla child by name,
            // or a custom entry. A directly built ref could freeze both or
            // neither, making isVanilla()/isCustom() both true or both false
            // and the child ambiguous to every reader of the composed part.
            if ((vanillaChildName == null) == (customEntry == null)) {
                throw new IllegalArgumentException(
                        "ChildRef must name exactly one of vanillaChildName/customEntry: "
                                + "vanillaChildName=" + vanillaChildName
                                + " customEntry=" + customEntry);
            }
        }

        public boolean isVanilla() {
            return vanillaChildName != null;
        }

        public boolean isCustom() {
            return customEntry != null;
        }
    }

    public record ComposedVanillaPart(
            String name,
            boolean vanillaGeometryCleared,
            List<ChildRef> children) {
        public ComposedVanillaPart {
            Objects.requireNonNull(name, "name");
            children = List.copyOf(children);
        }
    }

    private final String modelName;
    private final String texturePath;
    private final int textureWidth;
    private final int textureHeight;
    private final float shadowSize;
    private final List<PartSlot> parts;
    private final List<CemModelEntry> models;
    private final Set<Integer> smoothIds;
    private final float[] initialValues;

    CemProgram(
            String modelName,
            String texturePath,
            int textureWidth,
            int textureHeight,
            float shadowSize,
            List<PartSlot> parts,
            List<CemModelEntry> models,
            Set<Integer> smoothIds,
            float[] initialValues) {
        this.modelName = Objects.requireNonNull(modelName, "modelName");
        this.texturePath = texturePath;
        this.textureWidth = textureWidth;
        this.textureHeight = textureHeight;
        this.shadowSize = shadowSize;
        this.parts = List.copyOf(parts);
        this.models = List.copyOf(models);
        this.smoothIds = Set.copyOf(smoothIds);
        this.initialValues = initialValues.clone();
    }

    public String modelName() { return modelName; }
    public String texturePath() { return texturePath; }

    /**
     * The root {@code texture} resolved to a pack-relative path
     * ({@code assets/<namespace>/...png}), or {@code null} when the program declares no
     * usable root sheet. This is the sheet the renderer binds for the whole entity.
     */
    public String resolvedTexturePath() {
        return resolveTexturePath(texturePath);
    }

    /**
     * Resolves a CEM {@code texture} value per {@code cem_part.txt}: a bare name looks in
     * {@code assets/minecraft/optifine/cem/}, {@code ./} is relative to that folder,
     * {@code ~/} to {@code assets/minecraft/optifine/}, a {@code folder/name} path to
     * {@code assets/minecraft/}, and {@code mod:folder/name} to {@code assets/mod/}.
     * The {@code .png} suffix is optional. Blank values and {@code ..} traversal resolve
     * to {@code null} (no sheet), never outside the pack.
     */
    public static String resolveTexturePath(String raw) {
        if (raw == null) {
            return null;
        }
        // Bounds of the ASCII-trimmed value, scanned in place: this
        // runs per part on the additive-geometry render seat and
        // again per part in unsupportedFeatures(), and the trimmed
        // copy, the backslash-replaced copy and each substring
        // concatenation were all thrown away except the result.
        // ASCII whitespace only (space/tab/CR/LF/VT/FF): a
        // Unicode-whitespace or FS-GS-RS-US-only value is a literal
        // (non-matching) sheet name, not a blank one, and a control
        // pad stays on the name - unlike String.isBlank/String.trim.
        int start = 0;
        int end = raw.length();
        while (start < end && isAsciiWhitespace(raw.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(raw.charAt(end - 1))) {
            end--;
        }
        if (start == end) {
            return null;
        }
        int colon = -1;
        boolean slash = false;
        for (int i = start; i < end; i++) {
            char c = raw.charAt(i);
            if (c == '.' && i + 1 < end && raw.charAt(i + 1) == '.') {
                return null;
            }
            if (c == ':' && colon < 0) {
                colon = i;
            } else if (c == '/' || c == '\\') {
                slash = true;
            }
        }
        StringBuilder resolved = new StringBuilder(end - start + 40);
        int tail;
        if (end - start >= 2 && raw.charAt(start) == '.' && isSlash(raw.charAt(start + 1))) {
            resolved.append("assets/minecraft/optifine/cem/");
            tail = start + 2;
            appendMapped(resolved, raw, tail, end);
        } else if (end - start >= 2 && raw.charAt(start) == '~' && isSlash(raw.charAt(start + 1))) {
            resolved.append("assets/minecraft/optifine/");
            tail = start + 2;
            appendMapped(resolved, raw, tail, end);
        } else if (colon > start) {
            resolved.append("assets/");
            appendMapped(resolved, raw, start, colon);
            resolved.append('/');
            tail = colon + 1;
            appendMapped(resolved, raw, tail, end);
        } else if (!slash) {
            resolved.append("assets/minecraft/optifine/cem/");
            tail = start;
            appendMapped(resolved, raw, tail, end);
        } else {
            resolved.append("assets/minecraft/");
            tail = isSlash(raw.charAt(start)) ? start + 1 : start;
            appendMapped(resolved, raw, tail, end);
        }
        // The resolved path ends with the mapped tail (every prefix
        // above ends in '/'), so the suffix test reads the tail.
        if (end - tail < 4 || !raw.regionMatches(end - 4, ".png", 0, 4)) {
            resolved.append(".png");
        }
        return resolved.toString();
    }

    private static boolean isSlash(char c) {
        return c == '/' || c == '\\';
    }

    /** Appends {@code raw[from, to)} with backslashes read as slashes. */
    private static void appendMapped(StringBuilder out, String raw, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = raw.charAt(i);
            out.append(c == '\\' ? '/' : c);
        }
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000b' || c == '\f';
    }

    public int textureWidth() { return textureWidth; }
    public int textureHeight() { return textureHeight; }

    /**
     * The root {@code shadowSize} the pack declared (1 when absent). Recorded so it is
     * named in {@link #unsupportedFeatures()} instead of silently ignored; no shadow
     * consumer seat applies it yet.
     */
    public float shadowSize() { return shadowSize; }
    public List<PartSlot> parts() { return parts; }
    public int partCount() { return parts.size(); }
    public List<CemModelEntry> models() { return models; }
    public Set<Integer> smoothIds() { return smoothIds; }

    /**
     * Whether {@code part}'s custom boxes/sprites are drawn additively under
     * {@code entry} (issue #2767, Souta's option-1 ruling): only on an
     * {@code attach=true} entry, and only when the part's effective sheet is
     * the root sheet the renderer binds for the whole entity. A part whose
     * effective sheet differs from the root (its own {@code texture}, or one
     * inherited from a parent part) is never drawn with the root sheet, and
     * an {@code attach=false} entry's geometry is never drawn additively on
     * top of the vanilla part: replacement semantics and per-part texture
     * binding stay named unsupported until phase 2. Both {@code null} sheets
     * (no root texture, none inherited) match: the vanilla entity sheet is
     * the bound root sheet then. This one ruling feeds both
     * {@link #unsupportedFeatures()} and the render seat, so the diagnostic
     * and the draw can never disagree about a part.
     */
    public boolean drawsAdditiveGeometry(CemModelEntry entry, CemPart part) {
        return entry.attach()
                && Objects.equals(resolveTexturePath(part.texture()), resolvedTexturePath());
    }

    /** Whether any entry in this program draws additive custom geometry. */
    public boolean hasAdditiveGeometry() {
        for (CemModelEntry entry : models) {
            if (entry.attach() && hasAdditiveGeometry(entry, entry.customPart())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasAdditiveGeometry(CemModelEntry entry, CemPart part) {
        if (drawsAdditiveGeometry(entry, part)
                && (!part.boxes().isEmpty() || !part.sprites().isEmpty())) {
            return true;
        }
        for (CemPart child : part.submodels()) {
            if (hasAdditiveGeometry(entry, child)) {
                return true;
            }
        }
        return false;
    }

    /**
     * What this program asks for that the renderer never does, or an empty list. The live
     * seat copies translate, offset and rotate onto vanilla parts and draws the additive
     * custom geometry {@link #drawsAdditiveGeometry} admits, so geometry is reported only
     * where it is not drawn: on an {@code attach=false} entry (replacement semantics are
     * phase 2) or on a part whose effective sheet differs from the root sheet (per-part
     * binding is phase 2, and such a part is also reported for its sheet). A custom part
     * scale or an animation of {@code sx}/{@code sy}/{@code sz} is never applied, and a
     * root {@code shadowSize} other than 1 is never applied (no shadow consumer seat yet).
     * {@code attach} itself is not reported: it is false by default and animation-only
     * packs work without it.
     */
    public List<String> unsupportedFeatures() {
        List<String> geometry = new ArrayList<>();
        List<String> scaled = new ArrayList<>();
        List<String> partTextures = new ArrayList<>();
        String rootSheet = resolvedTexturePath();
        for (CemModelEntry entry : models) {
            collectUnsupported(entry, entry.customPart(), geometry, scaled, partTextures,
                    rootSheet);
            for (CemAnimation anim : entry.animations()) {
                CemVariableType v = anim.variable();
                if (v == CemVariableType.SX || v == CemVariableType.SY || v == CemVariableType.SZ) {
                    String scaledName = parts.get(anim.targetPartIndex()).id() + "." + v.key();
                    if (!scaled.contains(scaledName)) {
                        scaled.add(scaledName);
                    }
                }
            }
        }
        List<String> out = new ArrayList<>();
        if (!geometry.isEmpty()) {
            out.add("custom geometry is never drawn (" + String.join(", ", geometry) + ")");
        }
        if (!scaled.isEmpty()) {
            out.add("scale is never applied (" + String.join(", ", scaled) + ")");
        }
        if (!partTextures.isEmpty()) {
            out.add("per-part texture is never bound (" + String.join(", ", partTextures) + ")");
        }
        if (shadowSize != 1.0f) {
            out.add("shadowSize is never applied (" + shadowSize + ")");
        }
        return out;
    }

    private void collectUnsupported(CemModelEntry entry, CemPart part, List<String> geometry,
            List<String> scaled, List<String> partTextures, String rootSheet) {
        String id = part.id() == null ? "?" : part.id();
        if ((!part.boxes().isEmpty() || !part.sprites().isEmpty())
                && !drawsAdditiveGeometry(entry, part)) {
            geometry.add(id);
        }
        if (part.scale() != 1.0f && !scaled.contains(id)) {
            scaled.add(id);
        }
        String sheet = resolveTexturePath(part.texture());
        if (sheet != null && !sheet.equals(rootSheet)) {
            partTextures.add(id);
        }
        for (CemPart child : part.submodels()) {
            collectUnsupported(entry, child, geometry, scaled, partTextures, rootSheet);
        }
    }

    /**
     * Why this program cannot fully apply, or an empty list. {@code adapterPartIds} are the part
     * ids the model kind's vanilla adapter can resolve, or {@code null} when the kind has no
     * adapter at all (its programs can never apply).
     */
    public List<String> inertReasons(Set<String> adapterPartIds) {
        List<String> out = new ArrayList<>();
        if (adapterPartIds == null) {
            out.add("no adapter for this model kind, so nothing applies");
        } else {
            List<String> missing = new ArrayList<>();
            for (PartSlot slot : parts) {
                if (slot.vanilla() && !adapterPartIds.contains(slot.id()) && !missing.contains(slot.id())) {
                    missing.add(slot.id());
                }
            }
            if (!missing.isEmpty()) {
                out.add("vanilla part(s) not in the adapter table: " + String.join(", ", missing));
            }
        }
        out.addAll(unsupportedFeatures());
        return out;
    }

    /** Creates an isolated per-entity evaluation state initialized to the model's base transforms. */
    public CemState createState() {
        return new CemState(parts.size(), initialValues, new CemSmoother(CemLimits.MAX_SMOOTH_ENTRIES));
    }

    /**
     * Executes one model entry's animations strictly in {@code animations} array + JSON property
     * order with live read-after-write semantics.
     */
    public void updateEntry(CemModelEntry entry, CemState state, CemRenderContext ctx) {
        for (CemAnimation anim : entry.animations()) {
            anim.execute(state, ctx);
        }
    }

    /** Executes every model entry's update plan in {@code models} order. */
    public void updateAll(CemState state, CemRenderContext ctx) {
        for (CemModelEntry entry : models) {
            updateEntry(entry, state, ctx);
        }
    }

    /**
     * Computes the world-space transform of {@code partIndex} by walking its parent chain and
     * post-multiplying each child on the right:
     * {@code M_world = M_root * ... * M_parent * M_part}.
     */
    public CemMat4 worldMatrix(int partIndex, CemState state, float renderScale) {
        if (partIndex < 0 || partIndex >= parts.size()) {
            throw new IndexOutOfBoundsException("Invalid partIndex: " + partIndex);
        }
        int[] chain = new int[parts.size()];
        int count = 0;
        int cur = partIndex;
        while (cur >= 0) {
            if (count >= chain.length) {
                throw new IllegalStateException("Cycle detected in CEM part hierarchy");
            }
            chain[count++] = cur;
            cur = parts.get(cur).parentIndex();
        }
        CemMat4 mat = CemMat4.IDENTITY;
        for (int i = count - 1; i >= 0; i--) {
            mat = mat.multiply(state.localMatrix(chain[i], renderScale));
        }
        return mat;
    }

    /**
     * Looks up the first part slot whose {@code id} equals {@code id}, or {@code -1} if absent.
     */
    public int findPartIndexById(String id) {
        if (id == null) {
            return -1;
        }
        for (PartSlot slot : parts) {
            if (id.equals(slot.id())) {
                return slot.index();
            }
        }
        return -1;
    }

    /**
     * Applies this program's {@code models} entries in order onto a vanilla part hierarchy,
     * implementing G5 {@code attach=false} (replacement: clears vanilla cubes/sprites and removes
     * non-adapter-known children before appending the custom part) and {@code attach=true}
     * (append) semantics while preserving child insertion order as draw order.
     */
    public Map<String, ComposedVanillaPart> compose(List<VanillaPartSpec> vanillaSpecs) {
        final class Builder {
            final String name;
            boolean vanillaGeometryCleared;
            final List<ChildRef> children = new ArrayList<>();

            Builder(String name, List<String> knownChildren) {
                this.name = name;
                for (String child : knownChildren) {
                    children.add(new ChildRef(child, null));
                }
            }
        }

        Map<String, Builder> map = new LinkedHashMap<>();
        if (vanillaSpecs != null) {
            for (VanillaPartSpec spec : vanillaSpecs) {
                map.put(spec.name(), new Builder(spec.name(), spec.knownChildNames()));
            }
        }
        for (CemModelEntry entry : models) {
            Builder target = map.computeIfAbsent(entry.vanillaPart(),
                    name -> new Builder(name, List.of()));
            if (!entry.attach()) {
                target.vanillaGeometryCleared = true;
                target.children.removeIf(ChildRef::isCustom);
            }
            target.children.add(new ChildRef(null, entry));
        }

        Map<String, ComposedVanillaPart> out = new LinkedHashMap<>();
        for (Builder b : map.values()) {
            out.put(b.name, new ComposedVanillaPart(b.name, b.vanillaGeometryCleared, b.children));
        }
        return Collections.unmodifiableMap(out);
    }
}
