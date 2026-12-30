package org.soutalab.facet.forge.mcpatcher;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.WeakHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.ResourceLocation;
import org.soutalab.facet.core.cem.CemProgram;
import org.soutalab.facet.core.cem.CemRenderContext;
import org.soutalab.facet.core.cem.CemState;
import org.soutalab.facet.core.cem.CemVariableType;

/**
 * Render-side consumer of loaded CEM programs (issue #429 §7 / D1 follow-up, SHADOW-Q0020
 * item A): called from the {@code RenderLivingBase} mixin seat immediately before the vanilla
 * {@code ModelBase.render} invocation. When the entity's kind has both a registered adapter
 * ({@link CemAdapterRegistry}) and a loaded {@link CemProgram}, the program is evaluated once
 * for this frame and the resulting per-part variables are written onto the vanilla
 * {@link ModelRenderer}s (rotation point = {@code tx/ty/tz}, offset = {@code ox/oy/oz},
 * angles = {@code rx/ry/rz}). Only variables the program animates are written; the rest
 * of a part's pose stays the model's own.
 *
 * <p>State is strictly per entity instance (a {@link WeakHashMap} keyed by the entity, with the
 * entry's weak entity reference guarding against entity-id recycling, recreated when the loaded
 * program instance changes) — no global evaluation state is shared between entities, per the
 * PR #635 "no global state" rule. Custom geometry, added to a vanilla part
 * ({@code attach=true}) or standing in for it ({@code attach=false}), is drawn by
 * {@link CemAdditiveGeometry} under the root sheet this seat's entity-texture companion
 * binds; per-part sheets stay named unsupported (issue #2767).</p>
 */
public final class CemRenderRuntime {

    /**
     * The per-entity evaluation state plus the program that produced it and a weak reference to
     * the entity the state belongs to. The weak reference must stay weak: a strong reference
     * from the value back to the {@link WeakHashMap} key would pin the key forever.
     */
    record Entry(CemProgram program, CemState state, WeakReference<EntityLivingBase> entityRef) {}

    private static final Map<EntityLivingBase, Entry> STATES = new WeakHashMap<>();
    // ModelRenderer holds a strong reference back to its parent ModelBase (baseModel), so storing
    // ModelRenderer strongly as a WeakHashMap value would pin the ModelBase key forever. Wrapping
    // each ModelRenderer in a WeakReference breaks the reference cycle while keeping live parts cached.
    private static final Map<ModelBase, Map<String, WeakReference<ModelRenderer>>> PART_CACHE = new WeakHashMap<>();
    /**
     * Bind location per loaded program, resolved once from the program's root sheet and
     * dropped on every reload ({@link #invalidateAll()}). Weakly keyed by the immutable
     * program instance: values are {@link ResourceLocation}s and never reference the
     * program, so a program no longer held anywhere cannot be pinned by this cache.
     */
    private static final Map<CemProgram, ResourceLocation> SHEET_CACHE = new WeakHashMap<>();

    /** Bit per pose field written by CEM, in the order the fields are restored below. */
    private static final int MASK_ROTATION_POINT_X = 0b000000001;
    private static final int MASK_ROTATION_POINT_Y = 0b000000010;
    private static final int MASK_ROTATION_POINT_Z = 0b000000100;
    private static final int MASK_OFFSET_X = 0b000001000;
    private static final int MASK_OFFSET_Y = 0b000010000;
    private static final int MASK_OFFSET_Z = 0b000100000;
    private static final int MASK_ANGLE_X = 0b001000000;
    private static final int MASK_ANGLE_Y = 0b010000000;
    private static final int MASK_ANGLE_Z = 0b100000000;
    private static final int MASK_POSE = MASK_ROTATION_POINT_X | MASK_ROTATION_POINT_Y
            | MASK_ROTATION_POINT_Z | MASK_ANGLE_X | MASK_ANGLE_Y | MASK_ANGLE_Z;

    /**
     * Captured pre-CEM values of the nine transform fields for every renderer CEM has written,
     * keyed weakly so discarded models are not kept alive. The model renderers live in the
     * persistent {@code RenderLivingBase} model tree, so the snapshot is restored on reload /
     * invalidation and when a model's program changes, letting no CEM pose outlive its program.
     * The mask remembers which fields the operation actually wrote (layer propagation writes
     * only the six pose fields, not the offsets), so restoration never reverts unrelated edits
     * to a field CEM did not touch.
     */
    private static final Map<ModelRenderer, Baseline> BASELINES = new WeakHashMap<>();

    /** The program last applied to each model instance, for partial-coverage restoration. */
    private static final Map<ModelBase, CemProgram> MODEL_PROGRAM = new WeakHashMap<>();

    /**
     * One reusable render-context builder per active {@link #applyLocked} nesting depth, so a
     * nested same-thread render (a model/entity getter re-entering the seat, or a render
     * callback) never overwrites the context an outer evaluation is still using. Guarded by
     * this class monitor, like {@link #applyLocked}; the frames hold only primitive values and
     * the default random supplier, never an entity, model, or program.
     */
    private static final ArrayList<ContextFrame> CONTEXT_FRAMES = new ArrayList<>();
    private static int contextDepth;

    private static final class ContextFrame {
        final CemRenderContext.Builder builder = CemRenderContext.builder();
    }

    private record Baseline(
            float rotationPointX, float rotationPointY, float rotationPointZ,
            float offsetX, float offsetY, float offsetZ,
            float rotateAngleX, float rotateAngleY, float rotateAngleZ,
            int writtenMask) {
        /**
         * Adds {@code mask}'s newly written fields, snapshotting their current values
         * from {@code renderer} at the moment CEM first writes them. Fields already in the
         * mask keep their originally captured values.
         */
        Baseline withWrittenFields(ModelRenderer renderer, int mask) {
            int added = mask & ~writtenMask;
            if (added == 0) {
                return this;
            }
            return new Baseline(
                    (added & MASK_ROTATION_POINT_X) != 0
                            ? renderer.rotationPointX : rotationPointX,
                    (added & MASK_ROTATION_POINT_Y) != 0
                            ? renderer.rotationPointY : rotationPointY,
                    (added & MASK_ROTATION_POINT_Z) != 0
                            ? renderer.rotationPointZ : rotationPointZ,
                    (added & MASK_OFFSET_X) != 0 ? renderer.offsetX : offsetX,
                    (added & MASK_OFFSET_Y) != 0 ? renderer.offsetY : offsetY,
                    (added & MASK_OFFSET_Z) != 0 ? renderer.offsetZ : offsetZ,
                    (added & MASK_ANGLE_X) != 0 ? renderer.rotateAngleX : rotateAngleX,
                    (added & MASK_ANGLE_Y) != 0 ? renderer.rotateAngleY : rotateAngleY,
                    (added & MASK_ANGLE_Z) != 0 ? renderer.rotateAngleZ : rotateAngleZ,
                    writtenMask | mask);
        }
    }

    private CemRenderRuntime() {}

    /** Drops all per-entity states and resolved part tables (resource reload hook). */
    public static synchronized void invalidateAll() {
        for (Map.Entry<ModelRenderer, Baseline> entry : BASELINES.entrySet()) {
            ModelRenderer renderer = entry.getKey();
            if (renderer != null) {
                applyBaseline(renderer, entry.getValue());
            }
        }
        BASELINES.clear();
        MODEL_PROGRAM.clear();
        STATES.clear();
        PART_CACHE.clear();
        SHEET_CACHE.clear();
        // Context frames cache no entity/model/program state; drop them only while no apply
        // is active so a reentrant invalidateAll from a render callback cannot remove a frame
        // its outer evaluation still owns.
        if (contextDepth == 0) {
            CONTEXT_FRAMES.clear();
        }
        CemAdditiveGeometry.invalidateAll();
        CemAdapterRegistry.clearSharedAdapters();
    }

    private static ContextFrame acquireContextFrame() {
        int depth = contextDepth;
        ContextFrame frame;
        if (depth == CONTEXT_FRAMES.size()) {
            frame = new ContextFrame();
            CONTEXT_FRAMES.add(frame);
        } else {
            frame = CONTEXT_FRAMES.get(depth);
        }
        contextDepth = depth + 1;
        return frame;
    }

    private static void releaseContextFrame() {
        contextDepth--;
    }

    /**
     * Test seam: number of reusable context frames held for active render nesting depths.
     * Repeated top-level renders keep one frame; nested renders add one frame per depth.
     */
    static synchronized int reusableContextFrameCount() {
        return CONTEXT_FRAMES.size();
    }

    private static void snapshotBaseline(ModelRenderer renderer, int writtenMask) {
        Baseline existing = BASELINES.get(renderer);
        if (existing == null) {
            BASELINES.put(renderer, new Baseline(
                    renderer.rotationPointX, renderer.rotationPointY, renderer.rotationPointZ,
                    renderer.offsetX, renderer.offsetY, renderer.offsetZ,
                    renderer.rotateAngleX, renderer.rotateAngleY, renderer.rotateAngleZ,
                    writtenMask));
        } else if ((existing.writtenMask() & writtenMask) != writtenMask) {
            BASELINES.put(renderer, existing.withWrittenFields(renderer, writtenMask));
        }
    }

    /**
     * Snapshots {@code renderer} before {@link CemLayerPropagation} writes the six copied pose
     * quantities onto it. Synchronized on this class, the same monitor
     * {@link #invalidateAll()} restores under.
     */
    static synchronized void snapshotLayerBaseline(ModelRenderer renderer) {
        if (renderer != null) {
            snapshotBaseline(renderer, MASK_POSE);
        }
    }

    private static void applyBaseline(ModelRenderer renderer, Baseline baseline) {
        int mask = baseline.writtenMask();
        if ((mask & MASK_ROTATION_POINT_X) != 0) {
            renderer.rotationPointX = baseline.rotationPointX();
        }
        if ((mask & MASK_ROTATION_POINT_Y) != 0) {
            renderer.rotationPointY = baseline.rotationPointY();
        }
        if ((mask & MASK_ROTATION_POINT_Z) != 0) {
            renderer.rotationPointZ = baseline.rotationPointZ();
        }
        if ((mask & MASK_OFFSET_X) != 0) {
            renderer.offsetX = baseline.offsetX();
        }
        if ((mask & MASK_OFFSET_Y) != 0) {
            renderer.offsetY = baseline.offsetY();
        }
        if ((mask & MASK_OFFSET_Z) != 0) {
            renderer.offsetZ = baseline.offsetZ();
        }
        if ((mask & MASK_ANGLE_X) != 0) {
            renderer.rotateAngleX = baseline.rotateAngleX();
        }
        if ((mask & MASK_ANGLE_Y) != 0) {
            renderer.rotateAngleY = baseline.rotateAngleY();
        }
        if ((mask & MASK_ANGLE_Z) != 0) {
            renderer.rotateAngleZ = baseline.rotateAngleZ();
        }
    }

    /** The pose fields {@code program} actually writes on part {@code index}. */
    private static int writtenMask(CemProgram program, int index) {
        int mask = 0;
        if (program.animates(index, CemVariableType.TX)) {
            mask |= MASK_ROTATION_POINT_X;
        }
        if (program.animates(index, CemVariableType.TY)) {
            mask |= MASK_ROTATION_POINT_Y;
        }
        if (program.animates(index, CemVariableType.TZ)) {
            mask |= MASK_ROTATION_POINT_Z;
        }
        if (program.animates(index, CemVariableType.OX)) {
            mask |= MASK_OFFSET_X;
        }
        if (program.animates(index, CemVariableType.OY)) {
            mask |= MASK_OFFSET_Y;
        }
        if (program.animates(index, CemVariableType.OZ)) {
            mask |= MASK_OFFSET_Z;
        }
        if (program.animates(index, CemVariableType.RX)) {
            mask |= MASK_ANGLE_X;
        }
        if (program.animates(index, CemVariableType.RY)) {
            mask |= MASK_ANGLE_Y;
        }
        if (program.animates(index, CemVariableType.RZ)) {
            mask |= MASK_ANGLE_Z;
        }
        return mask;
    }

    private static void restoreBaseline(ModelRenderer renderer) {
        Baseline baseline = BASELINES.remove(renderer);
        if (baseline != null) {
            applyBaseline(renderer, baseline);
        }
    }

    /** Restores every part of a model whose previous program is being replaced. */
    private static void restoreModelBaselines(
            Map<String, WeakReference<ModelRenderer>> parts) {
        for (WeakReference<ModelRenderer> ref : parts.values()) {
            ModelRenderer renderer = ref.get();
            if (renderer != null) {
                restoreBaseline(renderer);
            }
        }
    }

    /** Pure seat decision: adapter registered AND program loaded for this entity kind. */
    public static boolean shouldApply(EntityLivingBase entity) {
        String modelName = resolveModelName(CemAdapterRegistry.modelNamesForEntity(entity),
                name -> FacetCem.program(name) != null);
        return modelName != null && CemAdapterRegistry.adapterForModel(modelName) != null;
    }

    /**
     * First candidate kind (exact class first, then superclass kinds) with a loaded program,
     * or {@code null} (issue #2456): a subclass kind's own program wins, and the parent
     * kind's program stays the fallback when the subclass has none.
     */
    static String resolveModelName(List<String> candidateNames, Predicate<String> hasProgram) {
        for (String name : candidateNames) {
            if (hasProgram.test(name)) {
                return name;
            }
        }
        return null;
    }

    /**
     * The effective drop-shadow size for {@code entity} (issue #2774): when the
     * entity's kind resolves — through the same shared mapping as the transform and
     * texture seats — to a loaded program with a registered adapter, and that program
     * declares a consumable {@code shadowSize} other than 1, the pack value
     * <em>replaces</em> the renderer's own field value (era {@code cem_model.txt}
     * defines it as an absolute size in 0.0-1.0, not a scale factor). Every miss
     * (non-living entity, no programs loaded, no program for the kind, no adapter,
     * absent/unit size, out-of-era-range size) returns {@code vanillaSize}
     * untouched. The value applies at the top-level shadow seat only; nested
     * entities keep the vanilla size (the batch excludes them by design), except
     * that a resolved size of 0 cancels the shadow outright at the mixin seat.
     * The {@code EntityLiving} modifier stack inside the shadow batch still applies
     * on top of the returned value, exactly as it does on the vanilla field.
     */
    public static float shadowSizeFor(Entity entity, float vanillaSize) {
        if (!(entity instanceof EntityLivingBase living) || !FacetCem.hasPrograms()) {
            return vanillaSize;
        }
        return resolveShadowSize(CemAdapterRegistry.modelNamesForEntity(living),
                name -> FacetCem.program(name) != null,
                FacetCem::program,
                name -> CemAdapterRegistry.adapterForModel(name) != null,
                vanillaSize);
    }

    /** Pure core of {@link #shadowSizeFor}, unit-testable without Minecraft objects. */
    static float resolveShadowSize(List<String> candidateNames,
            Predicate<String> hasProgram,
            Function<String, CemProgram> programLookup,
            Predicate<String> hasAdapter,
            float vanillaSize) {
        String modelName = resolveModelName(candidateNames, hasProgram);
        if (modelName == null || !hasAdapter.test(modelName)) {
            return vanillaSize;
        }
        CemProgram program = programLookup.apply(modelName);
        if (program == null || !program.shadowSizeConsumable()
                || program.shadowSize() == 1.0f) {
            return vanillaSize;
        }
        return program.shadowSize();
    }

    /**
     * The CEM root sheet for this entity kind, or {@code base} untouched: when the loaded
     * program for the kind declares a root {@code texture} (and the kind has an adapter, so
     * the program can apply at all), that sheet replaces the vanilla entity texture at the
     * {@code bindEntityTexture} seat. Per-part sheets differing from the root are reported
     * by {@link CemProgram#unsupportedFeatures()} and never bound here — one bind serves
     * the whole vanilla model render.
     */
    public static ResourceLocation entityTexture(EntityLivingBase entity, ResourceLocation base) {
        if (entity == null || !FacetCem.hasPrograms()) {
            return base;
        }
        String modelName = resolveModelName(CemAdapterRegistry.modelNamesForEntity(entity),
                name -> FacetCem.program(name) != null);
        if (modelName == null || CemAdapterRegistry.adapterForModel(modelName) == null) {
            return base;
        }
        CemProgram program = FacetCem.program(modelName);
        ResourceLocation sheet = sheetLocation(program);
        return sheet == null ? base : sheet;
    }

    /**
     * The bind location for {@code program}'s root sheet, or {@code null} when the program
     * has no usable sheet or the resolved sheet is not an {@code assets/<domain>/<path>}
     * shape. This runs per entity at {@code bindEntityTexture}, so the steady-state hit is
     * a get-first probe that allocates nothing; the substrings and the
     * {@link ResourceLocation} are built once per loaded program instance. Synchronized on
     * this class, the same monitor {@link #invalidateAll()} clears the cache under.
     */
    static synchronized ResourceLocation sheetLocation(CemProgram program) {
        if (program == null) {
            return null;
        }
        ResourceLocation cached = SHEET_CACHE.get(program);
        if (cached != null) {
            return cached;
        }
        String sheet = program.resolvedTexturePath();
        int slash = sheetSlash(sheet);
        if (slash < 0) {
            return null;
        }
        ResourceLocation location = new ResourceLocation(sheet.substring("assets/".length(), slash),
                sheet.substring(slash + 1));
        SHEET_CACHE.put(program, location);
        return location;
    }

    /**
     * Index of the {@code /} between domain and path in an
     * {@code assets/<domain>/<path>} sheet, or {@code -1} when the sheet
     * is not that shape. Scanned in place: this seat runs per entity per
     * frame at {@code bindEntityTexture}, and the old body first cut the
     * whole {@code <domain>/<path>} remainder out as its own string only
     * to search it and cut the two halves out of the copy. The refusals
     * are the old ones exactly: no {@code assets/} prefix, an empty
     * domain (the slash hard against the prefix), or an empty path (the
     * slash last) all answer {@code -1}; a later slash stays part of the
     * path, as it did when only the first slash was sought.
     */
    static int sheetSlash(String sheet) {
        if (sheet == null || !sheet.startsWith("assets/")) {
            return -1;
        }
        int slash = sheet.indexOf('/', "assets/".length());
        return slash <= "assets/".length() || slash == sheet.length() - 1 ? -1 : slash;
    }

    /** True when {@link #apply} has driven this (main) model instance with a CEM program. */
    public static synchronized boolean isCemDriven(ModelBase model) {
        return model != null && PART_CACHE.containsKey(model);
    }

    /**
     * Looks up (or creates) the per-entity evaluation state. {@link #STATES} is a
     * {@link WeakHashMap}, whose keys compare with {@code equals} — and
     * {@code Entity.equals}/{@code hashCode} are entity-<em>id</em> equality, not instance
     * identity — so a fresh entity that recycled a dead entity's id would silently inherit its
     * CEM state. The entry's entity reference restores instance identity: on a mismatch the
     * stale mapping is dropped before the new entity's own entry is stored, so the map key and
     * the entry always name the same instance. {@link RandomEntitiesRuntime} guards the same
     * hazard the same way.
     */
    static synchronized Entry stateFor(EntityLivingBase entity, CemProgram program) {
        Entry entry = STATES.get(entity);
        if (entry != null && entry.entityRef().get() != entity) {
            // Stale mapping keyed by a different (dead or lingering) instance with the same id.
            STATES.remove(entity);
            entry = null;
        }
        if (entry == null || entry.program() != program) {
            entry = new Entry(program, program.createState(), new WeakReference<>(entity));
            STATES.put(entity, entry);
        }
        return entry;
    }

    /**
     * Layer propagation seat (SHADOW-Q0036 contract rows 5/6, q-facet-shadow-0037 residual):
     * called from the {@code ModelBase.setModelAttributes} mixin, which is exactly the
     * vanilla point where a layer model receives the main model's attributes. When the
     * main model was CEM-driven this frame, the driven per-part pose (six quantities per
     * shared part) is propagated onto the layer model as well; otherwise this is a no-op
     * and vanilla behaviour is untouched. Returns the number of parts propagated.
     */
    public static synchronized int propagateToLayer(ModelBase mainModel, ModelBase layerModel) {
        if (!isCemDriven(mainModel) || layerModel == null || layerModel == mainModel) {
            return 0;
        }
        CemAdapterRegistry.Adapter adapter =
                CemAdapterRegistry.sharedAdapter(mainModel, layerModel);
        return CemLayerPropagation.propagate(mainModel, layerModel, adapter);
    }

    public static void apply(ModelBase model, EntityLivingBase entity,
            float limbSwing, float limbSwingAmount, float ageInTicks,
            float netHeadYaw, float headPitch, float scaleFactor) {
        if (!FacetCem.hasPrograms() || model == null || entity == null) {
            return;
        }
        applyLocked(model, entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch,
                scaleFactor, 0.0f, true);
    }

    /**
     * Apply seat with an explicit partial-ticks value: the public {@link #apply} resolves the
     * client timer's value once the entity kind has a program, while headless contract tests
     * can drive the same production write and restore path without loading the LWJGL-bound
     * {@code Minecraft} class.
     */
    static void apply(ModelBase model, EntityLivingBase entity,
            float limbSwing, float limbSwingAmount, float ageInTicks,
            float netHeadYaw, float headPitch, float scaleFactor, float partialTicks) {
        if (!FacetCem.hasPrograms() || model == null || entity == null) {
            return;
        }
        applyLocked(model, entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch,
                scaleFactor, partialTicks, false);
    }

    private static synchronized void applyLocked(ModelBase model, EntityLivingBase entity,
            float limbSwing, float limbSwingAmount, float ageInTicks,
            float netHeadYaw, float headPitch, float scaleFactor,
            float suppliedPartialTicks, boolean resolvePartialTicks) {
        String modelName = resolveModelName(CemAdapterRegistry.modelNamesForEntity(entity),
                name -> FacetCem.program(name) != null);
        if (modelName == null) {
            return;
        }
        CemAdapterRegistry.Adapter adapter = CemAdapterRegistry.adapterForModel(modelName);
        CemProgram program = FacetCem.program(modelName);
        if (adapter == null || program == null) {
            return;
        }

        Entry entry = stateFor(entity, program);

        // partial_ticks seat (issue #2154): the RenderLivingBase.renderModel seat does not
        // carry partial ticks in its own arguments, but the value it renders with is the
        // client timer's render partial ticks — RenderLivingBase.doRender receives exactly
        // Minecraft.getRenderPartialTicks() down the vanilla call chain, so reading it here
        // feeds the same value without changing the mixin seat signature. The same value
        // also drives swingProgress, which was previously read with a constant 0.0f.
        float partialTicks = suppliedPartialTicks;
        if (resolvePartialTicks) {
            Minecraft minecraft = Minecraft.getMinecraft();
            partialTicks = minecraft == null ? 0.0f : minecraft.getRenderPartialTicks();
        }

        ContextFrame frame = acquireContextFrame();
        CemRenderContext ctx;
        try {
            CemRenderContext.Builder builder = frame.builder.reset();
            builder.limbSwing(limbSwing)
                    .limbSpeed(limbSwingAmount)
                    .age(ageInTicks)
                    .headYaw(netHeadYaw)
                    .headPitch(headPitch)
                    .scale(scaleFactor)
                    .health(entity.getHealth())
                    .maxHealth(entity.getMaxHealth())
                    .hurtTime(entity.hurtTime)
                    .idleTime(entity.getIdleTime())
                    .moveForward(entity.moveForward)
                    .moveStrafing(entity.moveStrafing)
                    .partialTicks(partialTicks)
                    .revengeTime(entity.getRevengeTimer())
                    .swingProgress(entity.getSwingProgress(partialTicks))
                    .posX((float) entity.posX)
                    .posY((float) entity.posY)
                    .posZ((float) entity.posZ)
                    .isAlive(entity.isEntityAlive())
                    .isBurning(entity.isBurning())
                    .isChild(entity.isChild())
                    .isGlowing(entity.isGlowing())
                    .isHurt(entity.hurtTime > 0)
                    .isInLava(entity.isInLava())
                    .isInWater(entity.isInWater())
                    .isInvisible(entity.isInvisible())
                    .isOnGround(entity.onGround)
                    .isRidden(entity.isBeingRidden())
                    .isRiding(entity.isRiding())
                    .isSneaking(entity.isSneaking())
                    .isSprinting(entity.isSprinting())
                    .isWet(entity.isWet())
                    .totalWorldTime(entity.world == null ? 0L : entity.world.getTotalWorldTime())
                    .nowSeconds(System.nanoTime() / 1.0e9d);
            ctx = builder.buildReusable();
            program.updateAll(entry.state(), ctx);
        } finally {
            releaseContextFrame();
        }

        // Get-first instead of computeIfAbsent: this runs per CEM entity per frame and the
        // steady state is always a hit, so the capturing mapping lambda would allocate on
        // every call for a branch that is almost never taken. Stored values are never null
        // (an empty resolved table stores an empty map, which isCemDriven relies on), so a
        // null get is exactly "absent"; the miss path resolves before storing, as before,
        // and applyLocked's lock makes the get/put pair atomic against other callers.
        Map<String, WeakReference<ModelRenderer>> parts = PART_CACHE.get(model);
        if (parts == null) {
            Map<String, ModelRenderer> resolved = CemAdapterRegistry.resolveParts(model, adapter);
            parts = new LinkedHashMap<>(resolved.size());
            for (Map.Entry<String, ModelRenderer> e : resolved.entrySet()) {
                parts.put(e.getKey(), new WeakReference<>(e.getValue()));
            }
            PART_CACHE.put(model, parts);
        }
        CemProgram previousProgram = MODEL_PROGRAM.get(model);
        if (previousProgram != program) {
            if (previousProgram != null) {
                // A different program drives this model now: restore every part the old
                // program wrote before the new (possibly smaller) covered set is applied,
                // so parts it no longer covers keep no stale CEM transforms.
                restoreModelBaselines(parts);
            }
            MODEL_PROGRAM.put(model, program);
        }
        CemState state = entry.state();
        for (CemProgram.PartSlot slot : program.parts()) {
            if (!slot.vanilla()) {
                continue;
            }
            WeakReference<ModelRenderer> ref = parts.get(slot.id());
            ModelRenderer renderer = ref == null ? null : ref.get();
            if (renderer == null) {
                continue;
            }
            // Only the variables an animation writes belong to the program. The slot table
            // starts every vanilla part at zero, so copying the rest would pull a part the
            // pack merely names (a quadruped's head, say) off its own rotation point.
            int i = slot.index();
            if (!program.animates(i)) {
                continue;
            }
            // Snapshot only the fields this program writes: restoring the rest would
            // revert edits CEM never made (the sx/sy/sz scale is never written either).
            snapshotBaseline(renderer, writtenMask(program, i));
            if (program.animates(i, CemVariableType.TX)) {
                renderer.rotationPointX = state.get(i, CemVariableType.TX);
            }
            if (program.animates(i, CemVariableType.TY)) {
                renderer.rotationPointY = state.get(i, CemVariableType.TY);
            }
            if (program.animates(i, CemVariableType.TZ)) {
                renderer.rotationPointZ = state.get(i, CemVariableType.TZ);
            }
            if (program.animates(i, CemVariableType.OX)) {
                renderer.offsetX = state.get(i, CemVariableType.OX);
            }
            if (program.animates(i, CemVariableType.OY)) {
                renderer.offsetY = state.get(i, CemVariableType.OY);
            }
            if (program.animates(i, CemVariableType.OZ)) {
                renderer.offsetZ = state.get(i, CemVariableType.OZ);
            }
            if (program.animates(i, CemVariableType.RX)) {
                renderer.rotateAngleX = state.get(i, CemVariableType.RX);
            }
            if (program.animates(i, CemVariableType.RY)) {
                renderer.rotateAngleY = state.get(i, CemVariableType.RY);
            }
            if (program.animates(i, CemVariableType.RZ)) {
                renderer.rotateAngleZ = state.get(i, CemVariableType.RZ);
            }
        }
        CemAdditiveGeometry.ensureAttached(model, program, parts);
        CemAdditiveGeometry.applyTransforms(model, program, state);
    }
}
