package org.soutalab.facet.forge.mcpatcher;

import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.model.ModelBlaze;
import net.minecraft.client.model.ModelCow;
import net.minecraft.client.model.ModelGhast;
import net.minecraft.client.model.ModelMagmaCube;
import net.minecraft.client.model.ModelSlime;
import net.minecraft.client.model.ModelSquid;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.model.ModelSpider;
import net.minecraft.client.model.ModelVillager;
import net.minecraft.client.model.ModelWitch;
import net.minecraft.client.model.ModelZombie;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.monster.EntityCaveSpider;
import net.minecraft.entity.monster.EntityGhast;
import net.minecraft.entity.monster.EntityMagmaCube;
import net.minecraft.entity.monster.EntitySlime;
import net.minecraft.entity.monster.EntitySpider;
import net.minecraft.entity.monster.EntityWitch;
import net.minecraft.entity.passive.EntityCow;
import net.minecraft.entity.passive.EntityMooshroom;
import net.minecraft.entity.passive.EntitySquid;
import net.minecraft.entity.passive.EntityVillager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the CEM model-adapter registry (issue #429 §7 / D1 follow-up,
 * SHADOW-Q0020 item A): initial kind coverage and reflective part resolution.
 */
class CemAdapterRegistryTest {

    @Test
    void initialCoverageRegistersBipedAndQuadrupedKinds() {
        for (String kind : new String[] {"zombie", "skeleton", "enderman", "creeper", "pig", "cow",
                // q-facet-shadow-0037 coverage expansion
                "husk", "stray", "wither_skeleton", "zombie_villager", "zombie_pigman", "player",
                "sheep", "spider", "chicken", "wolf",
                // subclass kinds (issue #2456)
                "cave_spider", "mooshroom",
                // villager/witch batch (issue #2619)
                "villager", "witch",
                // blaze/ghast/slime batch (round 23 F12)
                "blaze", "ghast", "slime",
                // magma cube batch (round 23 F35)
                "magma_cube",
                // squid batch (issue #5926)
                "squid"}) {
            assertNotNull(CemAdapterRegistry.adapterForModel(kind), kind);
        }
        assertNull(CemAdapterRegistry.adapterForModel("unknown_kind"));
        assertNull(CemAdapterRegistry.adapterForModel(null));
    }

    @Test
    void bipedPartsResolveAgainstVanillaModelFields() {
        ModelZombie model = new ModelZombie();
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                model, CemAdapterRegistry.adapterForModel("zombie"));
        assertEquals(model.bipedHead, parts.get("head"));
        assertEquals(model.bipedBody, parts.get("body"));
        assertEquals(model.bipedRightArm, parts.get("arm_right"));
        assertEquals(model.bipedLeftLeg, parts.get("leg_left"));
    }

    @Test
    void resolvePartsSkipsUnresolvableKindsWithoutFailing() {
        assertTrue(CemAdapterRegistry.resolveParts(null, null).isEmpty());
        assertTrue(CemAdapterRegistry.resolveParts(new ModelZombie(), null).isEmpty());
    }

    @Test
    void subclassKindsShareTheParentPartTable() {
        // Issue #2456: cave_spider/mooshroom render with ModelSpider/ModelCow, so their
        // adapters carry the same part table as spider/cow under their own kind name.
        assertEquals(CemAdapterRegistry.adapterForModel("spider").partFields(),
                CemAdapterRegistry.adapterForModel("cave_spider").partFields());
        assertEquals(CemAdapterRegistry.adapterForModel("cow").partFields(),
                CemAdapterRegistry.adapterForModel("mooshroom").partFields());

        ModelSpider spiderModel = new ModelSpider();
        Map<String, ModelRenderer> spiderParts = CemAdapterRegistry.resolveParts(
                spiderModel, CemAdapterRegistry.adapterForModel("cave_spider"));
        assertEquals(spiderModel.spiderHead, spiderParts.get("head"));
        assertEquals(spiderModel.spiderLeg8, spiderParts.get("leg8"));

        ModelCow cowModel = new ModelCow();
        Map<String, ModelRenderer> cowParts = CemAdapterRegistry.resolveParts(
                cowModel, CemAdapterRegistry.adapterForModel("mooshroom"));
        assertEquals(cowModel.head, cowParts.get("head"));
        assertEquals(cowModel.leg4, cowParts.get("leg4"));
    }

    @Test
    void subclassKindResolvesExactClassFirstThenParent() {
        // Issue #2456: the exact kind wins over the superclass kind it used to inherit.
        assertEquals(List.of("cave_spider", "spider"),
                CemAdapterRegistry.modelNamesForClass(EntityCaveSpider.class));
        assertEquals(List.of("mooshroom", "cow"),
                CemAdapterRegistry.modelNamesForClass(EntityMooshroom.class));
        assertEquals(List.of("spider"),
                CemAdapterRegistry.modelNamesForClass(EntitySpider.class));
        assertEquals(List.of("cow"),
                CemAdapterRegistry.modelNamesForClass(EntityCow.class));
        assertTrue(CemAdapterRegistry.modelNamesForClass(Object.class).isEmpty());
        assertTrue(CemAdapterRegistry.modelNamesForEntity(null).isEmpty());
    }

    /** Probe subclass for the register-invalidation pin; never instantiated. */
    private static final class ProbeCow extends EntityCow {
        ProbeCow(net.minecraft.world.World world) {
            super(world);
        }
    }

    @Test
    void modelNamesAreCachedPerClassAndRegisterInvalidates() {
        // #1822 seat 31: the per-entity-per-frame lookup returns the shared immutable
        // list instead of re-walking the class chain and allocating a fresh one.
        List<String> first = CemAdapterRegistry.modelNamesForClass(EntityCaveSpider.class);
        assertSame(first, CemAdapterRegistry.modelNamesForClass(EntityCaveSpider.class));
        assertEquals(List.of("cave_spider", "spider"), first);
        assertThrows(UnsupportedOperationException.class, () -> first.add("bat"));
        assertSame(CemAdapterRegistry.modelNamesForClass(Object.class),
                CemAdapterRegistry.modelNamesForClass(Object.class));
        assertTrue(CemAdapterRegistry.modelNamesForClass(null).isEmpty());

        // A kind registered after its class was already resolved (here: inherited
        // "cow" only) is honoured on the next lookup, exact class first.
        assertEquals(List.of("cow"), CemAdapterRegistry.modelNamesForClass(ProbeCow.class));
        CemAdapterRegistry.register("perf_seat31_probe_cow", ProbeCow.class, Map.of());
        assertEquals(List.of("perf_seat31_probe_cow", "cow"),
                CemAdapterRegistry.modelNamesForClass(ProbeCow.class));
        // Neighbouring resolutions are unchanged by the invalidation.
        assertEquals(List.of("cave_spider", "spider"),
                CemAdapterRegistry.modelNamesForClass(EntityCaveSpider.class));
    }

    @Test
    void parentProgramRemainsTheFallbackForSubclassKinds() {
        // Issue #2456 fallback pin: own program wins; with none, the parent kind's
        // program still applies (the pre-registration inheritance behaviour).
        List<String> caveSpider = CemAdapterRegistry.modelNamesForClass(EntityCaveSpider.class);
        assertEquals("cave_spider", CemRenderRuntime.resolveModelName(caveSpider,
                Set.of("cave_spider", "spider")::contains));
        assertEquals("spider", CemRenderRuntime.resolveModelName(caveSpider,
                Set.of("spider")::contains));
        assertNull(CemRenderRuntime.resolveModelName(caveSpider, Set.of()::contains));

        List<String> mooshroom = CemAdapterRegistry.modelNamesForClass(EntityMooshroom.class);
        assertEquals("mooshroom", CemRenderRuntime.resolveModelName(mooshroom,
                Set.of("mooshroom", "cow")::contains));
        assertEquals("cow", CemRenderRuntime.resolveModelName(mooshroom,
                Set.of("cow")::contains));
        assertNull(CemRenderRuntime.resolveModelName(mooshroom, Set.of()::contains));
    }

    @Test
    void villagerPartsResolveAgainstVanillaModelFields() {
        // Issue #2619: every registered villager part id resolves against the
        // vanilla ModelVillager (resolved key set equals the table key set, so a
        // renamed/missing vanilla field fails).
        ModelVillager model = new ModelVillager(0.0F);
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                model, CemAdapterRegistry.adapterForModel("villager"));
        assertEquals(CemAdapterRegistry.adapterForModel("villager").partFields().keySet(),
                parts.keySet());
        assertNotNull(parts.get("head"));
        assertNotNull(parts.get("body"));
        assertNotNull(parts.get("nose"));
        assertNotNull(parts.get("arms"));
        assertNotNull(parts.get("leg_right"));
        assertNotNull(parts.get("leg_left"));
    }

    @Test
    void witchExtendsVillagerTableWithHat() {
        // Issue #2619: ModelWitch extends ModelVillager; witch table is the
        // villager table plus hat -> witchHat (no witchMole field exists).
        ModelWitch model = new ModelWitch(0.0F);
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                model, CemAdapterRegistry.adapterForModel("witch"));
        assertEquals(CemAdapterRegistry.adapterForModel("witch").partFields().keySet(),
                parts.keySet());
        assertNotNull(parts.get("hat"));
        assertTrue(CemAdapterRegistry.adapterForModel("witch").partFields().entrySet()
                .containsAll(CemAdapterRegistry.adapterForModel("villager").partFields().entrySet()));
        assertEquals(List.of("villager"),
                CemAdapterRegistry.modelNamesForClass(EntityVillager.class));
        assertEquals(List.of("witch"),
                CemAdapterRegistry.modelNamesForClass(EntityWitch.class));
    }

    @Test
    void blazeGhastSlimePartsResolveAgainstVanillaModelFields() {
        // Round 23 F12: every registered part id resolves against the vanilla
        // model (resolved key set equals the table key set, so a renamed or
        // missing vanilla field, or an out-of-range array index, fails).
        Map<String, ModelRenderer> blaze = CemAdapterRegistry.resolveParts(
                new ModelBlaze(), CemAdapterRegistry.adapterForModel("blaze"));
        assertEquals(CemAdapterRegistry.adapterForModel("blaze").partFields().keySet(),
                blaze.keySet());
        assertEquals(13, blaze.size());
        // Each stick is a distinct renderer, not the same array element twice.
        assertEquals(12, new java.util.HashSet<>(blaze.values()).size() - 1);

        Map<String, ModelRenderer> ghast = CemAdapterRegistry.resolveParts(
                new ModelGhast(), CemAdapterRegistry.adapterForModel("ghast"));
        assertEquals(CemAdapterRegistry.adapterForModel("ghast").partFields().keySet(),
                ghast.keySet());
        assertEquals(10, ghast.size());
        assertEquals(9, new java.util.HashSet<>(ghast.values()).size() - 1);

        // ModelSlime(0) is the outer-layer form: its constructor only builds
        // slimeBodies and leaves the eyes/mouth null (vanilla bytecode: the
        // <= 0 branch skips those putfields). The main model, ModelSlime(16)
        // as constructed by RenderSlime, builds every part.
        Map<String, ModelRenderer> slime = CemAdapterRegistry.resolveParts(
                new ModelSlime(16), CemAdapterRegistry.adapterForModel("slime"));
        assertEquals(CemAdapterRegistry.adapterForModel("slime").partFields().keySet(),
                slime.keySet());
        assertNotNull(slime.get("body"));
        assertNotNull(slime.get("left_eye"));
        assertNotNull(slime.get("right_eye"));
        assertNotNull(slime.get("mouth"));

        assertEquals(List.of("blaze"),
                CemAdapterRegistry.modelNamesForClass(EntityBlaze.class));
        assertEquals(List.of("ghast"),
                CemAdapterRegistry.modelNamesForClass(EntityGhast.class));
        assertEquals(List.of("slime"),
                CemAdapterRegistry.modelNamesForClass(EntitySlime.class));
    }

    @Test
    void magmaCubePartsResolveAgainstVanillaModelFields() {
        // Round 23 F35: every registered part id resolves against the vanilla
        // ModelMagmaCube (resolved key set equals the table key set, so a
        // renamed/missing vanilla field or out-of-range segment index fails),
        // and each segment is a distinct renderer.
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                new ModelMagmaCube(), CemAdapterRegistry.adapterForModel("magma_cube"));
        assertEquals(CemAdapterRegistry.adapterForModel("magma_cube").partFields().keySet(),
                parts.keySet());
        assertEquals(9, parts.size());
        assertEquals(8, new java.util.HashSet<>(parts.values()).size() - 1);
        assertNotNull(parts.get("core"));
        assertNotNull(parts.get("segment1"));
        assertNotNull(parts.get("segment8"));

        // Own kind first, inherited slime program remains the fallback.
        assertEquals(List.of("magma_cube", "slime"),
                CemAdapterRegistry.modelNamesForClass(EntityMagmaCube.class));
    }

    @Test
    void squidPartsResolveAgainstVanillaModelFields() {
        // Issue #5926: every registered part id resolves against the vanilla
        // ModelSquid (resolved key set equals the table key set, so a
        // renamed/missing vanilla field or out-of-range tentacle index
        // fails), and each tentacle is a distinct renderer. ModelSquid's
        // fields are package-private, so identity is pinned by distinctness
        // and the boundary parts rather than direct field access.
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                new ModelSquid(), CemAdapterRegistry.adapterForModel("squid"));
        assertEquals(CemAdapterRegistry.adapterForModel("squid").partFields().keySet(),
                parts.keySet());
        assertEquals(9, parts.size());
        assertEquals(9, new java.util.HashSet<>(parts.values()).size());
        assertNotNull(parts.get("body"));
        assertNotNull(parts.get("tentacle1"));
        assertNotNull(parts.get("tentacle8"));

        // No registered parent kind: squid resolves to itself only.
        assertEquals(List.of("squid"),
                CemAdapterRegistry.modelNamesForClass(EntitySquid.class));
    }
}
