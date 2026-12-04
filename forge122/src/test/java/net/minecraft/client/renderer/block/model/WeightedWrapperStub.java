package net.minecraft.client.renderer.block.model;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.EnumFacing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A test double shaped like vanilla's WeightedBakedModel: the wrapper itself
 * is not a model family {@code ForgeBlockFaceData.isCtmContextModel} detects,
 * and its submodels are reachable only through a non-model entry object's
 * field - the shape that left Chisel's multi-variant temple states pooled
 * (q-facet-v040-0134). It bakes nothing.
 */
public class WeightedWrapperStub implements IBakedModel {

    /** Mirrors WeightedBakedModel's weighted entry: a plain holder of one submodel. */
    static final class Entry {
        final IBakedModel model;
        final int weight;

        Entry(IBakedModel model, int weight) {
            this.model = model;
            this.weight = weight;
        }
    }

    private final List<Entry> models = new ArrayList<Entry>();

    public WeightedWrapperStub(IBakedModel... submodels) {
        for (IBakedModel submodel : submodels) {
            models.add(new Entry(submodel, 1));
        }
    }

    @Override
    public List<BakedQuad> getQuads(IBlockState state, EnumFacing side, long rand) {
        return Collections.emptyList();
    }

    @Override
    public boolean isAmbientOcclusion() {
        return true;
    }

    @Override
    public boolean isGui3d() {
        return false;
    }

    @Override
    public boolean isBuiltInRenderer() {
        return false;
    }

    @Override
    public TextureAtlasSprite getParticleTexture() {
        return null;
    }

    @Override
    public ItemCameraTransforms getItemCameraTransforms() {
        return ItemCameraTransforms.DEFAULT;
    }

    @Override
    public ItemOverrideList getOverrides() {
        return ItemOverrideList.NONE;
    }
}
