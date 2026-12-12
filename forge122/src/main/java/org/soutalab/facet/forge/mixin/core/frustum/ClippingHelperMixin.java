package org.soutalab.facet.forge.mixin.core.frustum;

import net.minecraft.client.renderer.culling.ClippingHelper;
import org.soutalab.facet.core.FacetDebugFlags;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces vanilla's 8-corner x 6-plane frustum AABB test (up to 48 dot products)
 * with the mathematically equivalent positive-vertex (p-vertex) 6-plane test
 * (at most 6 dot products with early exit).
 */
@Mixin(ClippingHelper.class)
public abstract class ClippingHelperMixin {

    @Unique
    private static final boolean FAST_AABB_ENABLED =
            !FacetDebugFlags.probeBool("facet.frustum.noFastAabb");

    @Shadow
    public float[][] frustum;

    @Inject(method = {"isBoxInFrustum", "func_78553_b"}, at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$fastBoxInFrustum(double minX, double minY, double minZ,
                                        double maxX, double maxY, double maxZ,
                                        CallbackInfoReturnable<Boolean> cir) {
        if (!FAST_AABB_ENABLED) {
            return;
        }
        // Preserve vanilla behavior for inverted or NaN boxes.
        if (!(minX <= maxX && minY <= maxY && minZ <= maxZ)) {
            return;
        }
        if (Double.isInfinite(minX) || Double.isInfinite(minY) || Double.isInfinite(minZ)
                || Double.isInfinite(maxX) || Double.isInfinite(maxY) || Double.isInfinite(maxZ)) {
            cir.setReturnValue(true);
            return;
        }
        float[][] planes = this.frustum;
        for (int i = 0; i < 6; i++) {
            float[] p = planes[i];
            double nx = p[0];
            double ny = p[1];
            double nz = p[2];
            double px = nx >= 0.0D ? maxX : minX;
            double py = ny >= 0.0D ? maxY : minY;
            double pz = nz >= 0.0D ? maxZ : minZ;
            if (nx * px + ny * py + nz * pz + (double) p[3] <= 0.0D) {
                cir.setReturnValue(false);
                return;
            }
        }
        cir.setReturnValue(true);
    }
}
