package org.soutalab.facet.forge.terrain;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.EnumFacing;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A test double shaped like vanilla's MultipartBakedModel: the wrapper itself
 * is not a model family {@code ForgeBlockFaceData.isCtmContextModel} detects,
 * and its submodels sit in a selector map's values. It bakes nothing.
 */
public class MultipartWrapperStub implements IBakedModel {

    private final Map<String, IBakedModel> selectors = new HashMap<String, IBakedModel>();

    public MultipartWrapperStub(IBakedModel... submodels) {
        for (int i = 0; i < submodels.length; i++) {
            selectors.put("part" + i, submodels[i]);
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
