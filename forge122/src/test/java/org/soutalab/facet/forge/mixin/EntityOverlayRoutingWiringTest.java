package org.soutalab.facet.forge.mixin;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The entity-overlay routing, pinned at the source seams in the idiom of
 * {@link RenderedItemBracketWiringTest}: four gbuffers programs the pack table
 * already declared ({@code gbuffers_entities_glowing},
 * {@code gbuffers_armor_glint}, {@code gbuffers_spidereyes},
 * {@code gbuffers_item}) had compiled names but no capture routing - no input
 * kind named them, so the draws fell into {@code gbuffers_entities} (or
 * {@code unclassified}). The fix is a bracket per vanilla seat, a section per
 * bracket, a kind per section, and a program per kind.
 * <p>
 * Structural pin per AGENTS.md: the mixin HEAD/RETURN seats and the
 * if-chain precedence are game-bound wiring whose shape is the contract, so
 * they are pinned in source form, explicitly labelled as such; the behavioural
 * half (kind -> program/window/shadow/stage) executes against the production
 * seats in {@code Lane2CaptureLedgerTest},
 * {@code PackLane2RenderStageContractTest}, and
 * {@code FramePassTimingsOverlaySectionsTest}.
 */
class EntityOverlayRoutingWiringTest {

    private static final String MIXIN_ROOT = "forge122/src/main/java/org/soutalab/facet/forge/mixin/";
    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String MODEL_REPLAY =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java";
    private static final String TIMINGS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java";
    private static final String PATCH_GROUPS =
            "facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java";

    private static String source(String repoRelative) throws Exception {
        for (String candidate : new String[] {repoRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return Files.readString(path).replace("\r\n", "\n");
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    @Test
    void theGlowingBracketHooksRenderOutlinesInBothNameForms() throws Exception {
        String mixin = source(MIXIN_ROOT + "core/RenderManagerOutlineMixin.java");
        assertTrue(mixin.contains("setRenderOutlines(Z)V")
                        && mixin.contains("func_178632_c(Z)V"),
                "the glowing bracket's MCP/SRG target forms are incomplete: a one-form"
                        + " hook is silently unbound in the other environment");
        assertTrue(mixin.contains("begin(\"entityGlowing\")")
                        && mixin.contains("end(\"entityGlowing\")"),
                "the outline toggle does not open and close the entityGlowing section");
    }

    @Test
    void theGlintBracketHooksTheStaticArmorSeatInBothNameForms() throws Exception {
        String mixin = source(MIXIN_ROOT + "features/render/entity/LayerArmorBaseGlintMixin.java");
        String descriptor =
                "(Lnet/minecraft/client/renderer/entity/RenderLivingBase;Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/model/ModelBase;FFFFFFF)V";
        assertTrue(mixin.contains("renderEnchantedGlint" + descriptor)
                        && mixin.contains("func_188364_a" + descriptor),
                "the armor-glint bracket's MCP/SRG target forms are incomplete");
        assertTrue(mixin.contains("begin(\"armorGlint\")")
                        && mixin.contains("end(\"armorGlint\")"),
                "the glint seat does not open and close the armorGlint section");
    }

    @Test
    void theEyesBracketsHookBothEyesLayersOnTheConcreteDescriptors() throws Exception {
        String spider = source(MIXIN_ROOT + "features/render/entity/SpiderEyesLayerMixin.java");
        assertTrue(spider.contains("doRenderLayer(Lnet/minecraft/entity/monster/EntitySpider;FFFFFFF)V")
                        && spider.contains("func_177141_a(Lnet/minecraft/entity/monster/EntitySpider;FFFFFFF)V"),
                "the spider-eyes bracket's MCP/SRG target forms are incomplete");
        assertTrue(spider.contains("begin(\"spiderEyes\")")
                        && spider.contains("end(\"spiderEyes\")"),
                "the spider layer does not bracket the spiderEyes section");
        String enderman = source(MIXIN_ROOT + "features/render/entity/EndermanEyesLayerMixin.java");
        assertTrue(enderman.contains("doRenderLayer(Lnet/minecraft/entity/monster/EntityEnderman;FFFFFFF)V")
                        && enderman.contains("func_177141_a(Lnet/minecraft/entity/monster/EntityEnderman;FFFFFFF)V"),
                "the enderman-eyes bracket's MCP/SRG target forms are incomplete");
        assertTrue(enderman.contains("begin(\"spiderEyes\")"),
                "the enderman layer must land in the same spiderEyes section"
                        + " (OptiFine routes both eyes layers to gbuffers_spidereyes)");
    }

    @Test
    void theItemBracketsHookTheWorldFunnelAndTheItemGlint() throws Exception {
        String mixin = source(MIXIN_ROOT + "core/RenderItemSectionMixin.java");
        String itemDescriptor =
                "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/renderer/block/model/IBakedModel;)V";
        assertTrue(mixin.contains("renderItem" + itemDescriptor)
                        && mixin.contains("func_180454_a" + itemDescriptor),
                "the item bracket's MCP/SRG target forms are incomplete");
        assertTrue(mixin.contains("begin(\"item\")") && mixin.contains("end(\"item\")"),
                "the render funnel does not open and close the item section");
        String glintDescriptor = "(Lnet/minecraft/client/renderer/block/model/IBakedModel;)V";
        assertTrue(mixin.contains("renderEffect" + glintDescriptor)
                        && mixin.contains("func_191966_a" + glintDescriptor),
                "the item-glint bracket's MCP/SRG target forms are incomplete");
        assertTrue(mixin.contains("begin(\"armorGlint\")"),
                "the item glint must land in the armorGlint section");
    }

    @Test
    void theSectionsHaveCountersAndTheCaptureReadsThemInNestingOrder() throws Exception {
        String timings = source(TIMINGS);
        for (String name : new String[] {"entityGlowing", "armorGlint", "spiderEyes", "item"}) {
            assertTrue(timings.contains("\"" + name + "\""),
                    "FramePassTimings does not dispatch the " + name + " bracket name");
        }
        String recorder = source(RECORDER);
        int glowing = recorder.indexOf("entityGlowingSectionActive()");
        int glint = recorder.indexOf("armorGlintSectionActive()");
        int eyes = recorder.indexOf("spiderEyesSectionActive()");
        int item = recorder.indexOf("itemSectionActive()");
        int blockEntities = recorder.indexOf("blockEntitiesSectionActive()");
        int entities = recorder.indexOf("entitiesSectionActive()");
        assertTrue(glowing > 0 && glowing < glint && glint < eyes && eyes < item,
                "the batch classification must read glowing > glint > eyes > item,"
                        + " the nesting order of the sections");
        assertTrue(item > 0 && item < blockEntities && blockEntities < entities,
                "the overlay arms must read ahead of the TESR/entities arms they nest inside");
        assertTrue(recorder.contains("itemSectionActive()\n                && !org.soutalab.facet.vulkan.FramePassTimings.handSectionActive()"),
                "the item arm must yield to the hand section: the first-person held item"
                        + " stays HAND (OptiFine draws it through gbuffers_hand)");
    }

    @Test
    void theModelReplaySeatCarriesTheSamePrecedence() throws Exception {
        String replay = source(MODEL_REPLAY);
        int glowing = replay.indexOf("entityGlowingSectionActive()");
        int glint = replay.indexOf("armorGlintSectionActive()");
        int eyes = replay.indexOf("spiderEyesSectionActive()");
        int item = replay.indexOf("itemSectionActive()");
        int hand = replay.indexOf("handSectionActive()");
        int blockEntities = replay.indexOf("blockEntitiesSectionActive()");
        assertTrue(glowing > 0 && glowing < glint && glint < eyes && eyes < item
                        && item < blockEntities,
                "the replay seat's kind order must mirror the batch seat's:"
                        + " glowing > glint > eyes > item > TESR");
        assertTrue(hand > item && hand < blockEntities,
                "the replay seat must keep the hand arm behind the item arm so a"
                        + " hand-nested model list stays HAND via the !hand gate");
    }

    @Test
    void everyMixinIsRegisteredInThePatchGroupTable() throws Exception {
        String groups = source(PATCH_GROUPS);
        for (String name : new String[] {
                "core.RenderManagerOutlineMixin",
                "core.RenderItemSectionMixin",
                "features.render.entity.LayerArmorBaseGlintMixin",
                "features.render.entity.SpiderEyesLayerMixin",
                "features.render.entity.EndermanEyesLayerMixin"}) {
            assertTrue(groups.contains("\"" + name + "\""),
                    name + " is missing from the patch-group table:"
                            + " check_patch_groups would flag it as unlisted");
        }
    }
}
