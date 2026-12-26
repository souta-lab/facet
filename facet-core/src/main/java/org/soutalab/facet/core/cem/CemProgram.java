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
            CemPart customPart) {}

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
        if (raw == null || isAsciiBlank(raw)) {
            return null;
        }
        String value = asciiTrim(raw).replace('\\', '/');
        if (value.contains("..")) {
            return null;
        }
        String resolved;
        int colon = value.indexOf(':');
        if (value.startsWith("./")) {
            resolved = "assets/minecraft/optifine/cem/" + value.substring(2);
        } else if (value.startsWith("~/")) {
            resolved = "assets/minecraft/optifine/" + value.substring(2);
        } else if (colon > 0) {
            resolved = "assets/" + value.substring(0, colon) + "/" + value.substring(colon + 1);
        } else if (value.indexOf('/') < 0) {
            resolved = "assets/minecraft/optifine/cem/" + value;
        } else {
            resolved = "assets/minecraft/" + (value.startsWith("/") ? value.substring(1) : value);
        }
        if (!resolved.endsWith(".png")) {
            resolved += ".png";
        }
        return resolved;
    }

    /**
     * Whether {@code value} is empty or all ASCII whitespace
     * (space/tab/CR/LF/VT/FF). Texture values are ASCII, so a
     * Unicode-whitespace or FS-GS-RS-US-only value is a literal
     * (non-matching) sheet name, not a blank one - unlike
     * {@code String.isBlank}, which also reads those forms as blank
     * (an NBSP-only value already was literal).
     */
    private static boolean isAsciiBlank(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!isAsciiWhitespace(c)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Trims ASCII whitespace (space/tab/CR/LF/VT/FF) only. {@code String.trim} also removes
     * every control at or below space, which would let a control-padded texture name land
     * as the canonical sheet even though an em-space pad already misses.
     */
    private static String asciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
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
