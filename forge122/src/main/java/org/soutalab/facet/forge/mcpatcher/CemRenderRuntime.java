package org.soutalab.facet.forge.mcpatcher;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.WeakHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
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
 * angles = {@code rx/ry/rz}), replacing the vanilla pose for the covered parts.
 *
 * <p>State is strictly per entity instance (a {@link WeakHashMap} keyed by the entity, with the
 * entry's weak entity reference guarding against entity-id recycling, recreated when the loaded
 * program instance changes) — no global evaluation state is shared between entities, per the
 * PR #635 "no global state" rule. Additive custom geometry on {@code attach=true} parts is
 * drawn by {@link CemAdditiveGeometry} under the root sheet this seat's entity-texture
 * companion binds; {@code attach=false} replacement and per-part sheets stay named
 * unsupported until phase 2 (issue #2767).</p>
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

    private CemRenderRuntime() {}

    /** Drops all per-entity states and resolved part tables (resource reload hook). */
    public static synchronized void invalidateAll() {
        STATES.clear();
        PART_CACHE.clear();
        CemAdditiveGeometry.invalidateAll();
        CemAdapterRegistry.clearSharedAdapters();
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
        String sheet = program == null ? null : program.resolvedTexturePath();
        int slash = sheetSlash(sheet);
        if (slash < 0) {
            return base;
        }
        return new ResourceLocation(sheet.substring("assets/".length(), slash),
                sheet.substring(slash + 1));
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
        applyLocked(model, entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch, scaleFactor);
    }

    private static synchronized void applyLocked(ModelBase model, EntityLivingBase entity,
            float limbSwing, float limbSwingAmount, float ageInTicks,
            float netHeadYaw, float headPitch, float scaleFactor) {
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
        Minecraft minecraft = Minecraft.getMinecraft();
        float partialTicks = minecraft == null ? 0.0f : minecraft.getRenderPartialTicks();

        CemRenderContext ctx = CemRenderContext.builder()
                .limbSwing(limbSwing)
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
                .nowSeconds(System.nanoTime() / 1.0e9d)
                .build();
        program.updateAll(entry.state(), ctx);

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
            int i = slot.index();
            renderer.rotationPointX = state.get(i, CemVariableType.TX);
            renderer.rotationPointY = state.get(i, CemVariableType.TY);
            renderer.rotationPointZ = state.get(i, CemVariableType.TZ);
            renderer.offsetX = state.get(i, CemVariableType.OX);
            renderer.offsetY = state.get(i, CemVariableType.OY);
            renderer.offsetZ = state.get(i, CemVariableType.OZ);
            renderer.rotateAngleX = state.get(i, CemVariableType.RX);
            renderer.rotateAngleY = state.get(i, CemVariableType.RY);
            renderer.rotateAngleZ = state.get(i, CemVariableType.RZ);
        }
        CemAdditiveGeometry.ensureAttached(model, program, parts);
        CemAdditiveGeometry.applyTransforms(model, program, state);
    }
}
