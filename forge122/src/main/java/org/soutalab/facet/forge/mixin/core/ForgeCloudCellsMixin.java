package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexBuffer;
import net.minecraft.entity.Entity;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.CloudRenderer;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.core.DebugProps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.soutalab.facet.core.FacetNativeDraw;
import org.soutalab.facet.forge.util.CloudCellIndex;

/**
 * Forge's clouds with geometry that only covers the clouds.
 * <p>
 * Forge's {@code CloudRenderer} builds one mesh for the whole cloud field: a textured top and bottom plane over 12×12
 * sections, and side planes at every texel column of the radius whether a cloud is there or not, and lets the alpha
 * test cut the clouds out of them. Every masked plane still costs its fragments, twice (the depth pass and the colour
 * pass). Measured on the Intel UHD 630 world scene: the two cloud draws were 320 + 280 µs of a ~2.2 ms GPU frame, the
 * largest immediate draws of the frame, and Celeritas pays the same for the same mesh.
 * <p>
 * This keeps everything else of Forge's {@code render} - the translation, the texture matrix, the colour texture, the
 * blend, both colour-mask passes - and replaces only what the two {@code drawArrays} calls draw. The replacement is a
 * box per cloud texel in range, with the side faces that touch a neighbouring cloud left out. Each face samples its own
 * texel's centre, so the picture is the same texels Forge's alpha test keeps, at the same shades and alpha. The mesh
 * depends on which texels are in range, so it is rebuilt when the integer texel offset changes (every 12 blocks of
 * drift or movement), the cloud mode, or the render distance. {@code -Dfacet.native.cloudCells=false} keeps Forge's
 * mesh.
 */
@Mixin(value = CloudRenderer.class, remap = false)
public abstract class ForgeCloudCellsMixin {
    @Unique
    private static final boolean FACET_CELLS = !"false".equalsIgnoreCase(
            org.soutalab.facet.core.FacetDebugFlags.probeString("facet.native.cloudCells"));
    @Unique
    private static final int FACET_HEIGHT = 4;
    @Unique
    private static final float FACET_ALPHA = 0.8F;
    /** Forge's vertex alpha is 0.8 and its alpha test passes above 0.1, so a texel counts when its alpha is over 0.125. */
    @Unique
    private static final int FACET_TEXEL_ALPHA_MIN = 32;

    @Shadow(remap = false)
    private int cloudMode;
    @Shadow(remap = false)
    private int renderDistance;
    @Shadow(remap = false)
    private int texW;
    @Shadow(remap = false)
    private int texH;
    @Shadow(remap = false)
    @org.spongepowered.asm.mixin.Final
    private ResourceLocation texture;

    @Unique
    private int facet$cloudTicks;
    @Unique
    private float facet$partialTicks;
    @Unique
    private boolean[] facet$mask;
    @Unique
    private int facet$maskW;
    @Unique
    private int facet$maskH;
    @Unique
    private VertexBuffer facet$cells;
    @Unique
    private int facet$builtU = Integer.MIN_VALUE;
    @Unique
    private int facet$builtV = Integer.MIN_VALUE;
    @Unique
    private int facet$builtMode = -1;
    @Unique
    private int facet$builtDistance = -1;
    @Unique
    private static int facet$builds;

    @Inject(method = "render", at = @At("HEAD"), remap = false, require = 0)
    private void facet$noteFrame(int cloudTicks, float partialTicks, CallbackInfoReturnable<Boolean> info) {
        this.facet$cloudTicks = cloudTicks;
        this.facet$partialTicks = partialTicks;
        // R3 census: cloudForge brackets Forge's whole render - the DynamicTexture update, the texture
        // matrix and the state setup are the per-frame fixed part the census reads it for. Inclusive and
        // report-only: the replaced draws (cloudAccept) and any rebuild (cloudBuild/cloudUpload) sit
        // inside it and are netted offline, never subtracted by the instruments themselves.
        org.soutalab.facet.vulkan.FramePassTimings.begin("cloudForge");
    }

    @Inject(method = "render", at = @At("RETURN"), remap = false, require = 0)
    private void facet$cloudForgeEnd(int cloudTicks, float partialTicks,
            CallbackInfoReturnable<Boolean> info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("cloudForge");
    }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"), remap = false, require = 0)
    private void facet$forgetMask(CallbackInfo info) {
        this.facet$mask = null;
        this.facet$builtMode = -1;
    }

    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/vertex/VertexBuffer;func_177358_a(I)V", remap = false),
            remap = false, require = 0)
    private void facet$drawCells(VertexBuffer forgeMesh, int mode) {
        VertexBuffer cells = FACET_CELLS ? facet$cellsForThisFrame() : null;
        if (cells == null) {
            forgeMesh.drawArrays(mode);
            return;
        }
        cells.bindBuffer();
        // R3 census: cloudAccept is the cell VBO's retained acceptance - drawArrays on a native
        // VertexBuffer is the submitRetainedGeometry call. Two of these fire per frame (Forge's two
        // colour-mask passes) and the bracket sums them. Forge's own mesh draw above is not bracketed:
        // it is not the cell path.
        org.soutalab.facet.vulkan.FramePassTimings.begin("cloudAccept");
        cells.drawArrays(GL11.GL_QUADS);
        org.soutalab.facet.vulkan.FramePassTimings.end("cloudAccept");
        // Forge's mesh stays the bound one for the rest of its render, which unbinds it.
        forgeMesh.bindBuffer();
    }

    /** {@return the cell mesh for this frame's texel offset}, rebuilt when it moved, or null to keep Forge's mesh. */
    @Unique
    private VertexBuffer facet$cellsForThisFrame() {
        Minecraft mc = Minecraft.getMinecraft();
        Entity entity = mc.getRenderViewEntity();
        if (entity == null || (this.cloudMode != 1 && this.cloudMode != 2)) {
            return null;
        }
        if (this.facet$mask == null && !facet$loadMask(mc)) {
            return null;
        }
        // Forge's own offset arithmetic, so the texel this mesh starts at is the one its texture matrix starts at.
        float partialTicks = this.facet$partialTicks;
        double totalOffset = this.facet$cloudTicks + partialTicks;
        double x = entity.prevPosX + (entity.posX - entity.prevPosX) * partialTicks + totalOffset * 0.03;
        double z = entity.prevPosZ + (entity.posZ - entity.prevPosZ) * partialTicks;
        int scale = this.cloudMode == 2 ? 12 : 8;
        if (this.cloudMode == 2) {
            z += 0.33 * scale;
        }
        int offU = facet$fullCoord(x, scale);
        int offV = facet$fullCoord(z, scale);
        if (this.facet$cells == null || offU != this.facet$builtU || offV != this.facet$builtV
                || this.cloudMode != this.facet$builtMode || this.renderDistance != this.facet$builtDistance) {
            facet$build(offU, offV, scale);
        }
        return this.facet$cells;
    }

    @Unique
    private static int facet$fullCoord(double coord, int scale) {
        return ((int) coord / scale) - (coord < 0 ? 1 : 0);
    }

    @Unique
    private boolean facet$loadMask(Minecraft mc) {
        try (java.io.InputStream in = mc.getResourceManager().getResource(this.texture).getInputStream()) {
            java.awt.image.BufferedImage image = TextureUtil.readBufferedImage(in);
            int w = image.getWidth();
            int h = image.getHeight();
            int[] argb = image.getRGB(0, 0, w, h, null, 0, w);
            boolean[] mask = new boolean[w * h];
            for (int i = 0; i < argb.length; i++) {
                mask[i] = (argb[i] >>> 24) > FACET_TEXEL_ALPHA_MIN;
            }
            this.facet$mask = mask;
            this.facet$maskW = w;
            this.facet$maskH = h;
            return true;
        } catch (java.io.IOException | RuntimeException failure) {
            System.out.println("[Facet] FACET_CLOUD_CELLS mask unavailable, keeping Forge's mesh: " + failure);
            return false;
        }
    }

    @Unique
    private boolean facet$cloudAt(int offU, int offV, int i, int j) {
        int u = Math.floorMod(offU + i, this.facet$maskW);
        int v = Math.floorMod(offV + j, this.facet$maskH);
        return this.facet$mask[v * this.facet$maskW + u];
    }

    @Unique
    private void facet$build(int offU, int offV, int scale) {
        // R3 census: cloudBuild is the whole rebuild (grid scan, quad emission, upload). It fires only
        // on offset/mode/distance changes, so its per-frame mean against its call count is the burst
        // price cloud-cell-672's desk split predicts is not the cloudsWeather p50 body.
        org.soutalab.facet.vulkan.FramePassTimings.begin("cloudBuild");
        boolean fancy = this.cloudMode == 2;
        // Forge's range: sections out to ceilToScale(renderDistance * 32) blocks either side of the camera.
        int extent = (int) Math.ceil((this.renderDistance * 2 * 16) / (float) scale);
        float stepU = 1.0F / this.facet$maskW;
        float stepV = 1.0F / this.facet$maskH;
        float correctionU = CloudCellIndex.textureOffsetCorrection(offU, this.facet$maskW, this.texW);
        float correctionV = CloudCellIndex.textureOffsetCorrection(offV, this.facet$maskH, this.texH);
        float bottom = fancy ? 0.7F : 1.0F;
        BufferBuilder buffer = Tessellator.getInstance().getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
        int boxes = 0;
        for (int i = -extent; i < extent; i++) {
            for (int j = -extent; j < extent; j++) {
                if (!facet$cloudAt(offU, offV, i, j)) {
                    continue;
                }
                boxes++;
                float x0 = i * scale;
                float x1 = x0 + scale;
                float z0 = j * scale;
                float z1 = z0 + scale;
                // Sample the same texel as the mask after Forge applies its texture matrix.
                float u = (i + 0.5F) * stepU + correctionU;
                float v = (j + 0.5F) * stepV + correctionV;
                facet$quad(buffer, u, v, bottom, x0, 0, z0, x1, 0, z0, x1, 0, z1, x0, 0, z1);
                if (!fancy) {
                    continue;
                }
                facet$quad(buffer, u, v, 1.0F, x0, FACET_HEIGHT, z0, x0, FACET_HEIGHT, z1,
                        x1, FACET_HEIGHT, z1, x1, FACET_HEIGHT, z0);
                if (!facet$cloudAt(offU, offV, i - 1, j)) {
                    facet$quad(buffer, u, v, 0.9F, x0, 0, z0, x0, FACET_HEIGHT, z0,
                            x0, FACET_HEIGHT, z1, x0, 0, z1);
                }
                if (!facet$cloudAt(offU, offV, i + 1, j)) {
                    facet$quad(buffer, u, v, 0.9F, x1, 0, z1, x1, FACET_HEIGHT, z1,
                            x1, FACET_HEIGHT, z0, x1, 0, z0);
                }
                if (!facet$cloudAt(offU, offV, i, j - 1)) {
                    facet$quad(buffer, u, v, 0.8F, x1, 0, z0, x1, FACET_HEIGHT, z0,
                            x0, FACET_HEIGHT, z0, x0, 0, z0);
                }
                if (!facet$cloudAt(offU, offV, i, j + 1)) {
                    facet$quad(buffer, u, v, 0.8F, x0, 0, z1, x0, FACET_HEIGHT, z1,
                            x1, FACET_HEIGHT, z1, x1, 0, z1);
                }
            }
        }
        buffer.finishDrawing();
        buffer.reset();
        if (this.facet$cells == null) {
            this.facet$cells = new VertexBuffer(DefaultVertexFormats.POSITION_TEX_COLOR);
        }
        // R3 census: cloudUpload is the build's VBO re-upload (VertexBuffer.bufferData, native side
        // NativeGeometryBuffer.replaceStorage), read as cloudBuild's inner number.
        org.soutalab.facet.vulkan.FramePassTimings.begin("cloudUpload");
        this.facet$cells.bufferData(buffer.getByteBuffer());
        org.soutalab.facet.vulkan.FramePassTimings.end("cloudUpload");
        this.facet$builtU = offU;
        this.facet$builtV = offV;
        this.facet$builtMode = this.cloudMode;
        this.facet$builtDistance = this.renderDistance;
        facet$builds++;
        if (facet$builds <= 3 || facet$builds % 50 == 0) {
            System.out.println("[Facet] FACET_CLOUD_CELLS build=" + facet$builds + " boxes=" + boxes
                    + " extent=" + extent + " scale=" + scale + " fancy=" + fancy + " offset=" + offU + "," + offV);
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("cloudBuild");
    }

    @Unique
    private static void facet$quad(BufferBuilder buffer, float u, float v, float shade,
            float ax, float ay, float az, float bx, float by, float bz,
            float cx, float cy, float cz, float dx, float dy, float dz) {
        buffer.pos(ax, ay, az).tex(u, v).color(shade, shade, shade, FACET_ALPHA).endVertex();
        buffer.pos(bx, by, bz).tex(u, v).color(shade, shade, shade, FACET_ALPHA).endVertex();
        buffer.pos(cx, cy, cz).tex(u, v).color(shade, shade, shade, FACET_ALPHA).endVertex();
        buffer.pos(dx, dy, dz).tex(u, v).color(shade, shade, shade, FACET_ALPHA).endVertex();
    }
}
