package org.soutalab.facet.forge.mixin.core.model;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.item.Item;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.IModel;
import net.minecraftforge.client.model.ModelLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.soutalab.facet.impl.model.ModelPhaseTrace;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Item 338a instrument: blocks / itemModels / spriteSet brackets and the bake accumulation inside
 * {@code ModelLoader}. The bake loop calls {@code IModel.bake} directly (Forge ModelLoader source,
 * setupModelRegistry), so the bake phase is accumulated at that invocation point.
 */
// Priority far above the default 1000, as in every mixin class whose body anchors sit in a
// method other mods overwrite: a foreign @Overwrite only spares a body-anchor injection when
// the injector's priority is strictly greater than the priority the overwrite merged with
// (Mixin's merged-priority gate), so the classes anchoring into setupModelRegistry sit high -
// the mirror image of the low seat the overwriting mixins take. The shape is pinned by
// InjectorPriorityContractTest; the per-case reasoning is in
// COMPAT-FP2-INJECTOR-TRIAGE-2026-11-30.
@Mixin(value = ModelLoader.class, priority = 2000)
public class ModelLoaderPhaseMixin {
    @Shadow
    private Map<ModelResourceLocation, IModel> stateModels;

    @Shadow
    private Map<ResourceLocation, Exception> loadingExceptions;

    @Unique
    private int facet$stateModelsAtBlocksStart;

    @Unique
    private int facet$stateModelsAtItemsStart;

    @Unique
    private int facet$exceptionsAtItemsStart;

    @Unique
    private boolean facet$distinctModelsNoted;

    @Inject(method = "func_177570_a", at = @At("HEAD"), require = 0)
    private void facet$setupBegin(CallbackInfoReturnable<?> ci) {
        this.facet$distinctModelsNoted = false;
        ModelPhaseTrace.setupBegin();
    }

    @Inject(method = "func_177570_a", at = @At("RETURN"), require = 0)
    private void facet$setupEnd(CallbackInfoReturnable<?> ci) {
        ModelPhaseTrace.setupEnd();
    }

    @Inject(method = "func_188640_b", at = @At("HEAD"), require = 0)
    private void facet$blocksBegin(CallbackInfo ci) {
        if (!ModelPhaseTrace.ENABLED) {
            return;
        }
        this.facet$stateModelsAtBlocksStart = this.stateModels.size();
        ModelPhaseTrace.blocksBegin();
    }

    @Inject(method = "func_188640_b", at = @At("RETURN"), require = 0)
    private void facet$blocksEnd(CallbackInfo ci) {
        if (!ModelPhaseTrace.ENABLED) {
            return;
        }
        int blocks = 0;
        for (Block block : Block.REGISTRY) {
            if (block.getRegistryName() != null) {
                blocks++;
            }
        }
        ModelPhaseTrace.blocksEnd(blocks, this.stateModels.size() - this.facet$stateModelsAtBlocksStart);
    }

    @Inject(method = "func_177590_d", at = @At("HEAD"), require = 0)
    private void facet$itemModelsBegin(CallbackInfo ci) {
        if (!ModelPhaseTrace.ENABLED) {
            return;
        }
        this.facet$stateModelsAtItemsStart = this.stateModels.size();
        this.facet$exceptionsAtItemsStart = this.loadingExceptions.size();
        ModelPhaseTrace.itemModelsBegin();
    }

    @Inject(method = "func_177590_d", at = @At("RETURN"), require = 0)
    private void facet$itemModelsEnd(CallbackInfo ci) {
        if (!ModelPhaseTrace.ENABLED) {
            return;
        }
        int items = 0;
        for (Item item : Item.REGISTRY) {
            if (item.getRegistryName() != null) {
                items++;
            }
        }
        ModelPhaseTrace.itemModelsEnd(items,
                this.stateModels.size() - this.facet$stateModelsAtItemsStart,
                this.loadingExceptions.size() - this.facet$exceptionsAtItemsStart);
    }

    @Inject(method = "func_177570_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/TextureMap;func_174943_a(Lnet/minecraft/client/resources/IResourceManager;Lnet/minecraft/client/renderer/texture/ITextureMapPopulator;)V"),
            require = 0)
    private void facet$spriteSetBegin(CallbackInfoReturnable<?> ci, @Local Set<ResourceLocation> textures) {
        if (!ModelPhaseTrace.ENABLED) {
            return;
        }
        ModelPhaseTrace.spriteSetBegin();
        ModelPhaseTrace.spriteSetNoteCount(textures == null ? -1 : textures.size());
    }

    @Inject(method = "func_177570_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/TextureMap;func_174943_a(Lnet/minecraft/client/resources/IResourceManager;Lnet/minecraft/client/renderer/texture/ITextureMapPopulator;)V",
            shift = At.Shift.AFTER), require = 0)
    private void facet$spriteSetEnd(CallbackInfoReturnable<?> ci) {
        ModelPhaseTrace.spriteSetEnd();
    }

    @Inject(method = "func_177570_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/client/model/IModel;bake(Lnet/minecraftforge/common/model/IModelState;Lnet/minecraft/client/renderer/vertex/VertexFormat;Ljava/util/function/Function;)Lnet/minecraft/client/renderer/block/model/IBakedModel;"),
            require = 0)
    private void facet$bakeCallBegin(CallbackInfoReturnable<?> ci) {
        if (!ModelPhaseTrace.ENABLED) {
            return;
        }
        if (!this.facet$distinctModelsNoted) {
            this.facet$distinctModelsNoted = true;
            ModelPhaseTrace.noteDistinctModels(new HashSet<>(this.stateModels.values()).size());
        }
        ModelPhaseTrace.bakeCallBegin();
    }

    @Inject(method = "func_177570_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/client/model/IModel;bake(Lnet/minecraftforge/common/model/IModelState;Lnet/minecraft/client/renderer/vertex/VertexFormat;Ljava/util/function/Function;)Lnet/minecraft/client/renderer/block/model/IBakedModel;",
            shift = At.Shift.AFTER), require = 0)
    private void facet$bakeCallEnd(CallbackInfoReturnable<?> ci) {
        ModelPhaseTrace.bakeCallEnd();
    }
}
