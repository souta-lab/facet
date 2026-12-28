package org.soutalab.facet.forge.mcpatcher;

import java.util.Map;

import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Production-name contract for CEM part resolution: the shipped jar runs
 * against SRG-named Minecraft classes, so the adapter tables' MCP field
 * names ("bipedHead", "head", "blazeSticks") do not exist at runtime and
 * resolution must fall back to the SRG spellings. Dev/CI classes are
 * MCP-named, which is why resolving real vanilla models cannot catch a
 * missing SRG fallback; these fakes declare only the production names, the
 * way the shipped runtime presents them. On the MCP-only lookup every
 * resolveParts call here returned an empty table, which is what left the
 * additive CEM geometry unattached in the 2026-12-26 live leg while the
 * root sheet still bound onto the vanilla model.
 */
class CemAdapterRegistrySrgContractTest {

    /** ModelBiped as production presents it: SRG field names only. */
    private static final class SrgBipedModel extends ModelBase {
        @SuppressWarnings("unused")
        private final ModelRenderer field_78116_c = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer field_78115_e = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer field_178723_h = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer field_178722_k = new ModelRenderer(this);
    }

    /** ModelQuadruped as production presents it: generic part names. */
    private static final class SrgQuadrupedModel extends ModelBase {
        @SuppressWarnings("unused")
        private final ModelRenderer field_78150_a = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer field_78148_b = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer field_78149_c = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer field_78144_f = new ModelRenderer(this);
    }

    /** ModelBlaze as production presents it: an array part field. */
    private static final class SrgBlazeModel extends ModelBase {
        @SuppressWarnings("unused")
        private final ModelRenderer field_78105_b = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer[] field_78106_a = {
                new ModelRenderer(this), new ModelRenderer(this)};
    }

    @Test
    void bipedPartsResolveUnderProductionNames() {
        SrgBipedModel model = new SrgBipedModel();
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                model, CemAdapterRegistry.adapterForModel("zombie"));
        assertSame(model.field_78116_c, parts.get("head"));
        assertSame(model.field_78115_e, parts.get("body"));
        assertSame(model.field_178723_h, parts.get("arm_right"));
        assertSame(model.field_178722_k, parts.get("leg_left"));
        // Only the four declared fields resolve (head, body, right arm and
        // left leg, the latter two under both of their part ids); the rest
        // stay skipped.
        assertEquals(6, parts.size());
    }

    @Test
    void genericPartNamesResolveUnderProductionNames() {
        SrgQuadrupedModel model = new SrgQuadrupedModel();
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                model, CemAdapterRegistry.adapterForModel("cow"));
        assertSame(model.field_78150_a, parts.get("head"));
        assertSame(model.field_78148_b, parts.get("body"));
        assertSame(model.field_78149_c, parts.get("leg1"));
        assertSame(model.field_78144_f, parts.get("leg4"));
        assertEquals(4, parts.size());
    }

    @Test
    void arrayPartsResolveUnderProductionNames() {
        SrgBlazeModel model = new SrgBlazeModel();
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                model, new CemAdapterRegistry.Adapter("srg_probe", Map.of(
                        "head", "blazeHead",
                        "stick1", "blazeSticks[0]",
                        "stick2", "blazeSticks[1]")));
        assertSame(model.field_78105_b, parts.get("head"));
        assertSame(model.field_78106_a[0], parts.get("stick1"));
        assertSame(model.field_78106_a[1], parts.get("stick2"));
        assertEquals(3, parts.size());
    }

    /** ModelSquid as production presents it: SRG field names only. */
    private static final class SrgSquidModel extends ModelBase {
        @SuppressWarnings("unused")
        private final ModelRenderer field_78202_a = new ModelRenderer(this);
        @SuppressWarnings("unused")
        private final ModelRenderer[] field_78201_b = {
                new ModelRenderer(this), new ModelRenderer(this),
                new ModelRenderer(this), new ModelRenderer(this),
                new ModelRenderer(this), new ModelRenderer(this),
                new ModelRenderer(this), new ModelRenderer(this)};
    }

    @Test
    void squidPartsResolveUnderProductionNames() {
        // Issue #5926: the shipped jar presents ModelSquid's fields under
        // their SRG names (MCPBot stable 39-1.12 fields.csv), so the squid
        // table must resolve through the SRG fallback, boundary tentacles
        // included.
        SrgSquidModel model = new SrgSquidModel();
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                model, CemAdapterRegistry.adapterForModel("squid"));
        assertEquals(9, parts.size());
        assertSame(model.field_78202_a, parts.get("body"));
        assertSame(model.field_78201_b[0], parts.get("tentacle1"));
        assertSame(model.field_78201_b[7], parts.get("tentacle8"));
    }

    @Test
    void unknownFieldStillResolvesToNothing() {
        Map<String, ModelRenderer> parts = CemAdapterRegistry.resolveParts(
                new SrgBipedModel(), new CemAdapterRegistry.Adapter("srg_probe",
                        Map.of("head", "noSuchPartField")));
        assertTrue(parts.isEmpty());
    }
}
