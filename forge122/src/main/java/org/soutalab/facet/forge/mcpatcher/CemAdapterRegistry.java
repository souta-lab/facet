package org.soutalab.facet.forge.mcpatcher;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.monster.EntityCaveSpider;
import net.minecraft.entity.monster.EntityCreeper;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.entity.monster.EntityGhast;
import net.minecraft.entity.monster.EntityHusk;
import net.minecraft.entity.monster.EntityMagmaCube;
import net.minecraft.entity.monster.EntityPigZombie;
import net.minecraft.entity.monster.EntitySkeleton;
import net.minecraft.entity.monster.EntitySlime;
import net.minecraft.entity.monster.EntitySpider;
import net.minecraft.entity.monster.EntityStray;
import net.minecraft.entity.monster.EntityWitch;
import net.minecraft.entity.monster.EntityWitherSkeleton;
import net.minecraft.entity.monster.EntityZombie;
import net.minecraft.entity.monster.EntityZombieVillager;
import net.minecraft.entity.passive.EntityChicken;
import net.minecraft.entity.passive.EntityCow;
import net.minecraft.entity.passive.EntityMooshroom;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.entity.passive.EntitySheep;
import net.minecraft.entity.passive.EntitySquid;
import net.minecraft.entity.passive.EntityVillager;
import net.minecraft.entity.passive.EntityWolf;
import net.minecraft.entity.player.EntityPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * CEM model-adapter registry (issue #429 §7 / D1 follow-up, SHADOW-Q0020 item A): maps a CEM
 * model name (the {@code optifine/cem/<modelName>.jem} file stem, which is the entity-kind key)
 * to the vanilla {@link ModelBase} implementation serving that kind and to a part-name table
 * resolving CEM part ids onto vanilla {@link ModelRenderer} fields of that model.
 *
 * <p>Resolution is reflective and failure-isolated per kind: a kind whose model class or part
 * fields cannot be resolved is skipped with a warning and never affects other kinds (the
 * whole-file rejection policy of the {@code .jem} parser stays untouched). Kinds without a
 * loaded {@link org.soutalab.facet.core.cem.CemProgram} are inert — the render seat consults
 * {@link FacetCem#program(String)} before applying anything.</p>
 */
public final class CemAdapterRegistry {

    private static final Logger LOGGER = LogManager.getLogger("FacetCEM");

    /** One registered kind: CEM part id -&gt; vanilla ModelRenderer field name. */
    public record Adapter(String modelName, Map<String, String> partFields) {
        public Adapter {
            Objects.requireNonNull(partFields, "partFields");
            // A null or blank part id / field name can never resolve, and a null
            // field name does worse than miss: resolveParts dereferences it, so
            // one such entry would throw out of every sharedAdapter pick instead
            // of staying failure-isolated to its own kind. Refuse the entry here,
            // where the table is frozen, so no seat can file one.
            for (Map.Entry<String, String> part : partFields.entrySet()) {
                if (part.getKey() == null || isAsciiBlank(part.getKey())
                        || part.getValue() == null || isAsciiBlank(part.getValue())) {
                    throw new IllegalArgumentException(
                            "CEM part id and field name must not be blank for model " + modelName);
                }
            }
            partFields = Collections.unmodifiableMap(new LinkedHashMap<>(partFields));
        }
    }

    // Name whitespace is ASCII, as at the other name seats: a Unicode-space-only
    // name is a literal name that misses its lookup, not a blank one.
    private static boolean isAsciiBlank(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n' && c != '\u000b' && c != '\u000c') {
                return false;
            }
        }
        return true;
    }

    private static final Map<String, Adapter> BY_MODEL_NAME = new LinkedHashMap<>();
    private static final Map<Class<?>, String> MODEL_NAME_BY_ENTITY = new LinkedHashMap<>();

    /**
     * Class -> resolved kind names, exact class first (#1822 seat 31). The render seat asks
     * per entity per frame (texture bind and apply), and the answer only changes when
     * {@link #register} runs, so the superclass walk and list allocation happen once per
     * entity class instead of twice per entity per frame. Values are immutable and shared;
     * {@code register} clears the cache, so a kind registered after a class was resolved is
     * honoured on the next lookup exactly as the uncached walk honoured it.
     */
    private static final Map<Class<?>, List<String>> MODEL_NAMES_BY_CLASS = new ConcurrentHashMap<>();

    /**
     * Model class -> field name -> the field, or empty when the class chain has none. A class never
     * gains or loses fields, so a miss is as final as a hit. Remembering the misses matters most:
     * layer propagation asks every adapter about every layer model, nearly all of those lookups miss,
     * and each miss used to throw one exception per superclass and write a debug line, per frame.
     */
    private static final Map<Class<?>, Map<String, Optional<Field>>> FIELDS_BY_CLASS = new ConcurrentHashMap<>();

    /** Stands for "these two models share no part" in {@link #SHARED_ADAPTERS}. */
    private static final Adapter NO_SHARED_ADAPTER = new Adapter("", Map.of());

    /**
     * First model -> second model -> the adapter {@link #sharedAdapter} picked. Keyed weakly by
     * instance, so discarded models are not kept alive; guarded by itself. Cleared when
     * {@link #register} adds a candidate and on resource reload.
     */
    private static final Map<ModelBase, Map<ModelBase, Adapter>> SHARED_ADAPTERS = new WeakHashMap<>();

    static {
        Map<String, String> biped = new LinkedHashMap<>();
        biped.put("head", "bipedHead");
        biped.put("body", "bipedBody");
        biped.put("arm_right", "bipedRightArm");
        biped.put("right_arm", "bipedRightArm");
        biped.put("arm_left", "bipedLeftArm");
        biped.put("left_arm", "bipedLeftArm");
        biped.put("leg_right", "bipedRightLeg");
        biped.put("right_leg", "bipedRightLeg");
        biped.put("leg_left", "bipedLeftLeg");
        biped.put("left_leg", "bipedLeftLeg");
        register("zombie", EntityZombie.class, biped);
        register("skeleton", EntitySkeleton.class, biped);
        register("enderman", EntityEnderman.class, biped);
        // Biped-table kinds added by q-facet-shadow-0037 coverage expansion: the OptiFine
        // ModelAdapter for each of these is a ModelAdapterBiped subclass (or, for the
        // player, ModelPlayer extends ModelBiped with the same biped* fields).
        register("husk", EntityHusk.class, biped);
        register("stray", EntityStray.class, biped);
        register("wither_skeleton", EntityWitherSkeleton.class, biped);
        register("zombie_villager", EntityZombieVillager.class, biped);
        register("zombie_pigman", EntityPigZombie.class, biped);
        register("player", EntityPlayer.class, biped);

        Map<String, String> quadruped = new LinkedHashMap<>();
        quadruped.put("head", "head");
        quadruped.put("body", "body");
        quadruped.put("leg1", "leg1");
        quadruped.put("leg2", "leg2");
        quadruped.put("leg3", "leg3");
        quadruped.put("leg4", "leg4");
        register("creeper", EntityCreeper.class, quadruped);
        register("pig", EntityPig.class, quadruped);
        register("cow", EntityCow.class, quadruped);
        // Subclass kind (issue #2456): EntityMooshroom extends EntityCow and renders with
        // ModelCow, so it shares the quadruped table under its own OptiFine kind name.
        register("mooshroom", EntityMooshroom.class, quadruped);
        register("sheep", EntitySheep.class, quadruped);

        // Dedicated tables (field names verified against the OptiFine ModelAdapter
        // extractions, which read the vanilla fields directly).
        Map<String, String> spider = new LinkedHashMap<>();
        spider.put("head", "spiderHead");
        spider.put("neck", "spiderNeck");
        spider.put("body", "spiderBody");
        for (int i = 1; i <= 8; i++) {
            spider.put("leg" + i, "spiderLeg" + i);
        }
        register("spider", EntitySpider.class, spider);
        // Subclass kind (issue #2456): EntityCaveSpider extends EntitySpider and renders
        // with ModelSpider, so it shares the spider table under its own kind name.
        register("cave_spider", EntityCaveSpider.class, spider);

        Map<String, String> chicken = new LinkedHashMap<>();
        chicken.put("head", "head");
        chicken.put("body", "body");
        chicken.put("right_leg", "rightLeg");
        chicken.put("left_leg", "leftLeg");
        chicken.put("right_wing", "rightWing");
        chicken.put("left_wing", "leftWing");
        chicken.put("bill", "bill");
        chicken.put("chin", "chin");
        register("chicken", EntityChicken.class, chicken);

        Map<String, String> wolf = new LinkedHashMap<>();
        wolf.put("head", "wolfHeadMain");
        wolf.put("body", "wolfBody");
        wolf.put("leg1", "wolfLeg1");
        wolf.put("leg2", "wolfLeg2");
        wolf.put("leg3", "wolfLeg3");
        wolf.put("leg4", "wolfLeg4");
        // tail/mane are intentionally omitted: OptiFine reaches them only through
        // Reflector, so their deobfuscated field names are not primary-source verified.
        register("wolf", EntityWolf.class, wolf);

        // Villager/witch batch (issue #2619): ModelWitch extends ModelVillager.
        // Vanilla field names per Souta's CI attribution on PR #2620: single
        // crossed-arms renderer (villagerArms), legs rightVillagerLeg /
        // leftVillagerLeg, nose villagerNose; witch adds witchHat. There is no
        // witchMole field (local child renderer), so mole stays out.
        Map<String, String> villager = new LinkedHashMap<>();
        villager.put("head", "villagerHead");
        villager.put("body", "villagerBody");
        villager.put("nose", "villagerNose");
        villager.put("arms", "villagerArms");
        villager.put("leg_right", "rightVillagerLeg");
        villager.put("right_leg", "rightVillagerLeg");
        villager.put("leg_left", "leftVillagerLeg");
        villager.put("left_leg", "leftVillagerLeg");
        register("villager", EntityVillager.class, villager);
        Map<String, String> witch = new LinkedHashMap<>(villager);
        witch.put("hat", "witchHat");
        register("witch", EntityWitch.class, witch);

        // Blaze/ghast/slime batch (round 23 F12): OptiFine cem_model.txt part
        // ids are blaze head + stick1..stick12, ghast body + tentacle1..9,
        // slime body/left_eye/right_eye/mouth. Vanilla fields (Forge 1.12.2
        // javadoc): ModelBlaze blazeHead + blazeSticks[], ModelGhast body +
        // tentacles[], ModelSlime slimeBodies/slimeLeftEye/slimeRightEye/
        // slimeMouth. Array parts use the field[index] spelling resolved in
        // resolveParts.
        Map<String, String> blaze = new LinkedHashMap<>();
        blaze.put("head", "blazeHead");
        for (int i = 1; i <= 12; i++) {
            blaze.put("stick" + i, "blazeSticks[" + (i - 1) + "]");
        }
        register("blaze", EntityBlaze.class, blaze);

        Map<String, String> ghast = new LinkedHashMap<>();
        ghast.put("body", "body");
        for (int i = 1; i <= 9; i++) {
            ghast.put("tentacle" + i, "tentacles[" + (i - 1) + "]");
        }
        register("ghast", EntityGhast.class, ghast);

        Map<String, String> slime = new LinkedHashMap<>();
        slime.put("body", "slimeBodies");
        slime.put("left_eye", "slimeLeftEye");
        slime.put("right_eye", "slimeRightEye");
        slime.put("mouth", "slimeMouth");
        register("slime", EntitySlime.class, slime);

        // Magma cube batch (round 23 F35, left separate by F12): OptiFine
        // cem_model.txt part ids are core + segment1..segment8. Vanilla
        // fields (MCP 1.12.2 names, per the Forge 1.12.2 javadoc):
        // ModelMagmaCube core + segments[].
        // Registering its own kind means a magma_cube.jem program wins over
        // the inherited slime fallback, which remains for packs with only a
        // slime program (exact class first, then superclass chain).
        Map<String, String> magmaCube = new LinkedHashMap<>();
        magmaCube.put("core", "core");
        for (int i = 1; i <= 8; i++) {
            magmaCube.put("segment" + i, "segments[" + (i - 1) + "]");
        }
        register("magma_cube", EntityMagmaCube.class, magmaCube);

        // Squid batch (issue #5926): OptiFine cem_model.txt part ids are
        // body + tentacle1..tentacle8. Vanilla fields (MCP 1.12.2 names,
        // per the Forge 1.12.2 javadoc): ModelSquid squidBody +
        // squidTentacles[]. Squid has no registered parent kind to fall
        // back to, so a squid.jem program was inert-named until now; the
        // remaining unregistered kinds and bed stay inert-named for later
        // batches.
        Map<String, String> squid = new LinkedHashMap<>();
        squid.put("body", "squidBody");
        for (int i = 1; i <= 8; i++) {
            squid.put("tentacle" + i, "squidTentacles[" + (i - 1) + "]");
        }
        register("squid", EntitySquid.class, squid);
    }


    /**
     * Production (SRG) spellings of every vanilla part field in the tables
     * above, keyed by the MCP name the tables use. The shipped jar runs
     * against SRG-named Minecraft classes and its string literals are not
     * remapped, so looking up only "bipedHead" finds nothing in production:
     * resolveParts returned an empty table, the vanilla pose write and the
     * additive-geometry attach both skipped every part, and only the root
     * sheet bind still applied (the vanilla model textured with the CEM
     * sheet). Dev/CI classes are MCP-named, which is why the contract tests
     * passed. Generic names (head/body/leg1..leg4) are declared by several
     * model classes under different SRG names, so each maps to every
     * candidate among the registered kinds' models; SRG names are globally
     * unique, and the lookup walks the class chain nearest-first exactly as
     * the MCP lookup did, so a candidate can only match the class that
     * declares that part. Same dual-name pattern as
     * CemAdditiveGeometry's quadList/field_78254_i resolution.
     */
    private static final Map<String, List<String>> SRG_FIELD_NAMES = Map.ofEntries(
            Map.entry("bipedHead", List.of("field_78116_c")),
            Map.entry("bipedBody", List.of("field_78115_e")),
            Map.entry("bipedRightArm", List.of("field_178723_h")),
            Map.entry("bipedLeftArm", List.of("field_178724_i")),
            Map.entry("bipedRightLeg", List.of("field_178721_j")),
            Map.entry("bipedLeftLeg", List.of("field_178722_k")),
            // ModelQuadruped, ModelChicken, ModelCreeper heads.
            Map.entry("head", List.of("field_78150_a", "field_78142_a", "field_78135_a")),
            // ModelQuadruped, ModelChicken, ModelCreeper, ModelGhast bodies.
            Map.entry("body", List.of(
                    "field_78148_b", "field_78140_b", "field_78134_c", "field_78128_a")),
            Map.entry("leg1", List.of("field_78149_c", "field_78131_d")),
            Map.entry("leg2", List.of("field_78146_d", "field_78132_e")),
            Map.entry("leg3", List.of("field_78147_e", "field_78129_f")),
            Map.entry("leg4", List.of("field_78144_f", "field_78130_g")),
            Map.entry("spiderHead", List.of("field_78209_a")),
            Map.entry("spiderNeck", List.of("field_78207_b")),
            Map.entry("spiderBody", List.of("field_78208_c")),
            Map.entry("spiderLeg1", List.of("field_78205_d")),
            Map.entry("spiderLeg2", List.of("field_78206_e")),
            Map.entry("spiderLeg3", List.of("field_78203_f")),
            Map.entry("spiderLeg4", List.of("field_78204_g")),
            Map.entry("spiderLeg5", List.of("field_78212_h")),
            Map.entry("spiderLeg6", List.of("field_78213_i")),
            Map.entry("spiderLeg7", List.of("field_78210_j")),
            Map.entry("spiderLeg8", List.of("field_78211_k")),
            Map.entry("rightLeg", List.of("field_78141_c")),
            Map.entry("leftLeg", List.of("field_78138_d")),
            Map.entry("rightWing", List.of("field_78139_e")),
            Map.entry("leftWing", List.of("field_78136_f")),
            Map.entry("bill", List.of("field_78137_g")),
            Map.entry("chin", List.of("field_78143_h")),
            Map.entry("wolfHeadMain", List.of("field_78185_a")),
            Map.entry("wolfBody", List.of("field_78183_b")),
            Map.entry("wolfLeg1", List.of("field_78184_c")),
            Map.entry("wolfLeg2", List.of("field_78181_d")),
            Map.entry("wolfLeg3", List.of("field_78182_e")),
            Map.entry("wolfLeg4", List.of("field_78179_f")),
            Map.entry("villagerHead", List.of("field_78191_a")),
            Map.entry("villagerBody", List.of("field_78189_b")),
            Map.entry("villagerNose", List.of("field_82898_f")),
            Map.entry("villagerArms", List.of("field_78190_c")),
            Map.entry("rightVillagerLeg", List.of("field_78187_d")),
            Map.entry("leftVillagerLeg", List.of("field_78188_e")),
            Map.entry("witchHat", List.of("field_82902_i")),
            Map.entry("blazeHead", List.of("field_78105_b")),
            Map.entry("blazeSticks", List.of("field_78106_a")),
            Map.entry("tentacles", List.of("field_78127_b")),
            Map.entry("slimeBodies", List.of("field_78200_a")),
            Map.entry("slimeLeftEye", List.of("field_78199_c")),
            Map.entry("slimeRightEye", List.of("field_78198_b")),
            Map.entry("slimeMouth", List.of("field_78197_d")),
            Map.entry("core", List.of("field_78108_b")),
            Map.entry("segments", List.of("field_78109_a")),
            Map.entry("squidBody", List.of("field_78202_a")),
            Map.entry("squidTentacles", List.of("field_78201_b")));

    private CemAdapterRegistry() {}

    /**
     * Registers one kind in both tables. A model name and an entity class each
     * register once: re-registering either would overwrite one table while
     * the other kept the first pairing, so entity lookup, {@link #adapters()}
     * and the shared-adapter candidates would disagree about the kind. A
     * duplicate (or a null or blank argument) is refused before either table changes.
     */
    public static void register(String modelName, Class<? extends EntityLivingBase> entityClass,
            Map<String, String> partFields) {
        Objects.requireNonNull(modelName, "modelName");
        Objects.requireNonNull(entityClass, "entityClass");
        Objects.requireNonNull(partFields, "partFields");
        if (isAsciiBlank(modelName)) {
            // A blank model name is no .jem file stem: it can never be looked
            // up, but registering it would still claim the entity class, so the
            // kind's real registration would then be refused as a duplicate.
            throw new IllegalArgumentException("CEM model name must not be blank");
        }
        if (BY_MODEL_NAME.containsKey(modelName)) {
            throw new IllegalStateException("CEM adapter already registered for model " + modelName);
        }
        if (MODEL_NAME_BY_ENTITY.containsKey(entityClass)) {
            throw new IllegalStateException("CEM adapter already registered for entity "
                    + entityClass.getName() + " as " + MODEL_NAME_BY_ENTITY.get(entityClass));
        }
        Adapter adapter = new Adapter(modelName, partFields);
        BY_MODEL_NAME.put(modelName, adapter);
        MODEL_NAME_BY_ENTITY.put(entityClass, modelName);
        MODEL_NAMES_BY_CLASS.clear();
        clearSharedAdapters();
    }

    /** Forgets the adapters picked for model pairs (resource reload hook). */
    static void clearSharedAdapters() {
        synchronized (SHARED_ADAPTERS) {
            SHARED_ADAPTERS.clear();
        }
    }

    public static Adapter adapterForModel(String modelName) {
        return modelName == null ? null : BY_MODEL_NAME.get(modelName);
    }

    /** CEM model name for {@code entity}'s kind, walking superclasses; {@code null} if unregistered. */
    public static String modelNameForEntity(EntityLivingBase entity) {
        List<String> names = modelNamesForEntity(entity);
        return names.isEmpty() ? null : names.get(0);
    }

    /**
     * Registered CEM model names for {@code entity}'s class chain, exact class first, then
     * each registered superclass kind (issue #2456). The render seat tries these in order, so
     * a subclass kind's own program wins and the parent kind's program remains the fallback
     * when the subclass has none — the inheritance behaviour from before subclass kinds such
     * as {@code cave_spider}/{@code mooshroom} were registered.
     */
    public static List<String> modelNamesForEntity(EntityLivingBase entity) {
        return entity == null ? List.of() : modelNamesForClass(entity.getClass());
    }

    /** Registered CEM model names for {@code cls}'s chain, exact class first; see above. */
    public static List<String> modelNamesForClass(Class<?> cls) {
        if (cls == null) {
            return List.of();
        }
        // Get first, computeIfAbsent only on a class's first sight (#1822 seat 116):
        // the render seat asks per entity per frame, and ConcurrentHashMap's
        // computeIfAbsent synchronizes on the bin head even when the key is
        // already present, so every steady-state ask paid a monitor enter/exit
        // to find the list it already had. get() is the lock-free read; racing
        // first sights still meet in computeIfAbsent, and register() clearing
        // the cache is honoured exactly as before - a cleared entry simply
        // misses the probe and resolves again.
        List<String> names = MODEL_NAMES_BY_CLASS.get(cls);
        return names != null ? names
                : MODEL_NAMES_BY_CLASS.computeIfAbsent(cls, CemAdapterRegistry::resolveModelNames);
    }

    private static List<String> resolveModelNames(Class<?> cls) {
        List<String> names = new ArrayList<>();
        while (cls != null) {
            String name = MODEL_NAME_BY_ENTITY.get(cls);
            if (name != null) {
                names.add(name);
            }
            cls = cls.getSuperclass();
        }
        return Collections.unmodifiableList(names);
    }

    public static Map<String, Adapter> adapters() {
        return Collections.unmodifiableMap(BY_MODEL_NAME);
    }

    /**
     * Resolves an adapter's part table against a live model instance: CEM part id -&gt;
     * {@link ModelRenderer}. Parts whose field is missing or not a {@code ModelRenderer} are
     * skipped (logged once per model class at debug level); the rest still resolve. The field
     * lookup is remembered per class, the renderer is read from the live instance every time.
     */
    public static Map<String, ModelRenderer> resolveParts(ModelBase model, Adapter adapter) {
        Map<String, ModelRenderer> out = new LinkedHashMap<>();
        if (model == null || adapter == null) {
            return out;
        }
        for (Map.Entry<String, String> e : adapter.partFields().entrySet()) {
            // A part field may name one element of a ModelRenderer[] field
            // with the field[index] spelling (blaze sticks, ghast tentacles).
            String fieldName = e.getValue();
            int index = -1;
            boolean indexed = false;
            int bracket = fieldName.indexOf('[');
            if (bracket > 0 && fieldName.endsWith("]")) {
                try {
                    index = Integer.parseInt(fieldName.substring(bracket + 1, fieldName.length() - 1));
                    indexed = true;
                    fieldName = fieldName.substring(0, bracket);
                } catch (NumberFormatException ex) {
                    index = -1;
                }
            }
            // A parsed negative index is not the unindexed spelling: -1 is
            // also the no-bracket sentinel below, so "bipedHead[-1]" used
            // to strip to the scalar field and resolve as if no index had
            // been written (any negative did). Skip the part, as an
            // out-of-range positive index already does.
            if (indexed && index < 0) {
                continue;
            }
            Field field = findField(model.getClass(), fieldName);
            if (field == null) {
                continue;
            }
            try {
                Object value = field.get(model);
                if (index >= 0 && value instanceof ModelRenderer[] renderers
                        && index < renderers.length && renderers[index] != null) {
                    out.put(e.getKey(), renderers[index]);
                } else if (index < 0 && value instanceof ModelRenderer renderer) {
                    out.put(e.getKey(), renderer);
                }
            } catch (IllegalAccessException ex) {
                LOGGER.debug("CEM adapter {}: cannot read field {}", adapter.modelName(), e.getValue(), ex);
            }
        }
        return out;
    }

    /**
     * Picks the adapter under which two model instances (typically a main model and one of
     * its layer models) share the most resolvable part ids, or {@code null} when they share
     * none. Used by layer propagation, where the layer model's kind is not known from the
     * entity — only from the two models. The pick is remembered per model pair.
     */
    public static Adapter sharedAdapter(ModelBase first, ModelBase second) {
        if (first == null || second == null) {
            return null;
        }
        synchronized (SHARED_ADAPTERS) {
            Map<ModelBase, Adapter> bySecond = SHARED_ADAPTERS.computeIfAbsent(first, m -> new WeakHashMap<>());
            Adapter picked = bySecond.get(second);
            if (picked == null) {
                picked = pickSharedAdapter(first, second);
                bySecond.put(second, picked);
            }
            return picked == NO_SHARED_ADAPTER ? null : picked;
        }
    }

    private static Adapter pickSharedAdapter(ModelBase first, ModelBase second) {
        Adapter best = NO_SHARED_ADAPTER;
        int bestShared = 0;
        for (Adapter adapter : BY_MODEL_NAME.values()) {
            Map<String, ModelRenderer> a = resolveParts(first, adapter);
            Map<String, ModelRenderer> b = resolveParts(second, adapter);
            int shared = 0;
            for (String id : a.keySet()) {
                if (b.containsKey(id)) {
                    shared++;
                }
            }
            if (shared > bestShared) {
                bestShared = shared;
                best = adapter;
            }
        }
        return best;
    }

    private static Field findField(Class<?> cls, String name) {
        // Same get-first probe as modelNamesForClass (#1822 seat 116): layer
        // propagation resolves parts per layer model per frame, so each part
        // field paid two bin-head monitors - and the inner computeIfAbsent's
        // lambda captures cls, allocating it on every ask, hit or remembered
        // miss alike. A remembered miss is a stored Optional.empty, which the
        // probe returns as a non-null value, so misses stay remembered and
        // the capturing lambda is only built on a field's first sight.
        Map<String, Optional<Field>> byName = FIELDS_BY_CLASS.get(cls);
        if (byName == null) {
            byName = FIELDS_BY_CLASS.computeIfAbsent(cls, c -> new ConcurrentHashMap<>());
        }
        Optional<Field> field = byName.get(name);
        if (field == null) {
            field = byName.computeIfAbsent(name, n -> Optional.ofNullable(lookUpField(cls, n)));
        }
        return field.orElse(null);
    }

    private static Field lookUpField(Class<?> cls, String name) {
        // MCP name first (dev/CI), then the production SRG spellings, per
        // class nearest-first so a subclass redeclaring the part wins over
        // its superclass exactly as the MCP-only lookup behaved.
        List<String> srgNames = SRG_FIELD_NAMES.getOrDefault(name, List.of());
        Class<?> cur = cls;
        while (cur != null) {
            Field field = declaredField(cur, name);
            if (field != null) {
                return field;
            }
            for (String srgName : srgNames) {
                field = declaredField(cur, srgName);
                if (field != null) {
                    return field;
                }
            }
            cur = cur.getSuperclass();
        }
        LOGGER.debug("CEM: no field {} on {}", name, cls.getName());
        return null;
    }

    private static Field declaredField(Class<?> cls, String name) {
        try {
            Field field = cls.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }
}
