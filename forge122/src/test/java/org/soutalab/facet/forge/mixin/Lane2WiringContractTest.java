package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S3-a wiring, pinned at the source seams the offline suite can check (the shape
 * {@code DrawPathLossWiringTest} established): the register's single writer must stay
 * wired at the GlStateManager hooks, and the K6 probe must stay consulted on the
 * uploader's offer path before the backend call. What these seams do inside a running
 * game is covered by the gates' legs; what must not silently regress is the wiring.
 * <p>
 * Structural-pin label (AGENTS.md): the hook-feed and uploader checks below
 * are source-shape pins, allowed because which hooks feed the register and
 * what the uploader may read are wiring contracts whose seats only fire
 * inside the game. The register's single writer ({@code Lane2StateMirror})
 * and the K6 probe are driven directly by the execution tests at the end
 * of this class.
 */
class Lane2WiringContractTest {

    private static String read(String repoRelative, String moduleRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, moduleRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get(moduleRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        Path up = Paths.get("..").resolve(repoRelative);
        if (Files.exists(up)) {
            return up;
        }
        return direct;
    }

    private static String glStateManager() throws Exception {
        return read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java");
    }

    @Test
    void stateMirrorIsFedFromTheStateHooks() throws Exception {
        String mixin = glStateManager();
        String[] feeds = {
                "facet$lane2().setBlendEnabled(true)",
                "facet$lane2().setBlendEnabled(false)",
                "facet$lane2().setDepthWriteEnabled(mask)",
                "facet$lane2().setDepthTestEnabled(false)",
                "facet$lane2().setDepthTestEnabled(true)",
                "facet$lane2().setAlphaFunc(glFunc, reference)",
                "facet$lane2().setTexture2dEnabled(true)",
                "facet$lane2().setTexture2dEnabled(false)",
                "facet$lane2().bindTexture(glTextureId)",
                "facet$lane2().setColor(red, green, blue, alpha)",
                "facet$lane2().setDepthFunc(func)",
                "facet$lane2().setCullEnabled(true)",
                "facet$lane2().setCullEnabled(false)",
                "facet$lane2().setCullFace(face)",
                "facet$lane2().setBlendFunc(sourceFactor, destinationFactor)",
                "facet$lane2().setBlendFuncSeparate(sourceRgb, destRgb, sourceAlpha, destAlpha)",
                "facet$lane2().setBlendFuncSeparate(src, dst, srcAlpha, dstAlpha)",
                "facet$lane2().setColorMask(red, green, blue, alpha)",
                "facet$lane2().pushMatrix()",
                "facet$lane2().popMatrix()",
                "facet$lane2().setMatrixMode(mode)",
                "facet$lane2().loadIdentity()",
                "facet$lane2().ortho(left, right, bottom, top, near, far)",
                "facet$lane2().setActiveTextureUnit(texture",
                "facet$lane2().translate(x, y, z)",
                "facet$lane2().scale(x, y, z)",
                "facet$lane2().rotate(angle, x, y, z)",
                "facet$lane2().multMatrix(matrix)",
        };
        for (String feed : feeds) {
            assertTrue(mixin.contains(feed), "missing Lane 2 mirror feed: " + feed);
        }
        assertTrue(mixin.contains("Lane2StateMirror.current()"),
                "the mirror accessor must resolve the singleton register owner");
    }

    @Test
    void uploaderReadsStateFromTheRegisterOnly() throws Exception {
        String uploader = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java");
        // G2-07 / G2-14 (NEON ruling 2026-11-28): the uploader's state reads ride the
        // shared register only - no old-frontend or converter references, no GL query
        // fallback, and no writes to the compiling-list id from the reading lane.
        String[] forbidden = {
                "GlsmFrontend",
                // The retired package's name, assembled so this contract's own source does not
                // carry the literal the G2-05 tree scan forbids anywhere in the tree.
                "org.soutalab.facet.vulkan." + "gl",
                "org.soutalab.facet.glcompat",
                "GL_LIST_INDEX",
                "facet$getInteger",
                "setCompilingListId",
        };
        for (String word : forbidden) {
            assertFalse(uploader.contains(word), "forbidden reference in the uploader mixin: " + word);
        }
        assertTrue(uploader.contains("compilingListId()"),
                "the compiling-list read must ride the register");
        assertTrue(uploader.contains("boundTextureId()"),
                "the bound-texture read must ride the register");
        assertTrue(uploader.contains("key().activeTextureUnit()"),
                "the active-unit read must compose from the register key");
    }

    @Test
    void k6ProbeIsConsultedBeforeTheBackendOffer() throws Exception {
        String uploader = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java");
        int probe = uploader.indexOf("BufferBuilderIntegrityProbe.decide(");
        int offer = uploader.indexOf("backend.submitImmediateBatch(");
        assertTrue(probe >= 0, "the K6 probe decision must be consulted on the offer path");
        assertTrue(offer > probe, "the probe must run before the batch is offered");
        assertTrue(uploader.contains(".hasShadowStorage(buffer.getClass(), BufferBuilder.class)"),
                "the per-class shadow-storage scan must feed the decision");
        assertTrue(uploader.contains("FACET_K6 path=ONE_COPY_SIMD"),
                "a diversion must leave a bounded FACET_K6 evidence line");
        assertTrue(uploader.contains("CopyPath.ONE_COPY_SIMD"),
                "the one-copy path must be reachable from the offer");
    }


    // ---- execution: the register writer and the K6 probe --------------------

    @Test
    void theMirrorFeedsLandInTheRegisterTheUploaderReads() {
        org.soutalab.facet.vulkan.lane2.Lane2StateMirror mirror =
                org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current();
        assertSame(mirror, org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current(),
                "the accessor resolves the singleton register owner");
        mirror.reset();
        try {
            mirror.setBlendEnabled(true);
            mirror.setBlendFuncSeparate(770, 771, 1, 0);
            mirror.setDepthTestEnabled(false);
            mirror.setDepthWriteEnabled(false);
            mirror.setDepthFunc(515);
            mirror.setAlphaFunc(516, 0.5f);
            mirror.setTexture2dEnabled(false);
            mirror.bindTexture(4242);
            mirror.setColor(0.1f, 0.2f, 0.3f, 0.4f);
            mirror.setCullEnabled(true);
            mirror.setCullFace(org.soutalab.facet.vulkan.lane2.Lane2StateMirror.GL_FRONT);
            mirror.setColorMask(true, false, true, false);
            mirror.setActiveTextureUnit(3);

            assertTrue(mirror.blendEnabled());
            assertEquals(770, mirror.blendSrcRgb());
            assertEquals(771, mirror.blendDstRgb());
            assertEquals(1, mirror.blendSrcAlpha());
            assertEquals(0, mirror.blendDstAlpha());
            assertEquals(515, mirror.depthFunc());
            assertEquals(516, mirror.alphaFunc());
            assertEquals(0.5f, mirror.alphaRef(), 0.0f);
            assertFalse(mirror.texture2dEnabled());
            assertEquals(0.1f, mirror.colorRed(), 0.0f);
            assertEquals(0.4f, mirror.colorAlpha(), 0.0f);
            assertEquals(0b0101, mirror.colorWriteMask());
            // The reads the uploader composes from the register alone:
            assertEquals(4242, mirror.register().boundTextureId(),
                    "boundTextureId() reads what bindTexture fed");
            assertEquals(0, mirror.register().compilingListId(),
                    "the compiling-list read rides the register, untouched by the mirror feeds");
            assertEquals(3, mirror.register().key().activeTextureUnit(),
                    "key().activeTextureUnit() composes from the register key");
            assertEquals(3, mirror.activeTextureUnit());

            mirror.setBlendFunc(1, 771);
            assertEquals(1, mirror.blendSrcRgb());
            assertEquals(771, mirror.blendDstAlpha(),
                    "the single-pair blendFunc spelling feeds RGB and alpha alike");
            mirror.setBlendEnabled(false);
            mirror.setDepthTestEnabled(true);
            mirror.setDepthWriteEnabled(true);
            mirror.setTexture2dEnabled(true);
            mirror.setCullEnabled(false);
            assertFalse(mirror.blendEnabled());
            assertTrue(mirror.texture2dEnabled());
        } finally {
            mirror.reset();
        }
    }

    @Test
    void theMatrixFeedsMoveTheRegisterTopAndRestoreOnPop() {
        org.soutalab.facet.vulkan.lane2.Lane2StateMirror mirror =
                org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current();
        mirror.reset();
        try {
            mirror.setMatrixMode(
                    org.soutalab.facet.vulkan.lane2.Lane2StateMirror.GL_MODELVIEW);
            assertEquals(org.soutalab.facet.vulkan.lane2.Lane2StateMirror.GL_MODELVIEW,
                    mirror.matrixMode());
            mirror.loadIdentity();
            mirror.pushMatrix();
            mirror.translate(1.0f, 2.0f, 3.0f);
            mirror.scale(2.0f, 2.0f, 2.0f);
            mirror.rotate(90.0f, 0.0f, 0.0f, 1.0f);
            float[] top = new float[16];
            mirror.modelViewMatrix(top);
            assertEquals(1.0f, top[12], 1.0e-6f, "translate lands in the register top");
            assertEquals(3.0f, top[14], 1.0e-6f);
            mirror.popMatrix();
            mirror.modelViewMatrix(top);
            assertEquals(0.0f, top[12], 0.0f, "pop restores the pushed identity");
            assertEquals(1.0f, top[0], 0.0f);

            float[] mult = new float[16];
            mult[0] = mult[5] = mult[10] = mult[15] = 1.0f;
            mult[12] = 5.0f;
            mirror.multMatrix(mult);
            mirror.modelViewMatrix(top);
            assertEquals(5.0f, top[12], 0.0f, "multMatrix post-multiplies the top");
            mirror.ortho(-1.0, 1.0, -1.0, 1.0, 0.1, 100.0);
            mirror.modelViewMatrix(top);
            assertEquals(1.0f, top[0], 0.0f, "ortho replaces the top with the projection");
            assertEquals(0.0f, top[12], 0.0f);
        } finally {
            mirror.reset();
        }
    }

    @Test
    void theK6ProbeDecidesZeroCopyOnlyForASoundShape() {
        java.nio.ByteBuffer direct = java.nio.ByteBuffer.allocateDirect(1024);
        assertEquals(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.CopyPath.ZERO_COPY,
                org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.decide(
                        false, direct, 16, 32, true, 7),
                "a direct buffer covering the accounted bytes reads in place");
        assertEquals(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.CopyPath.ONE_COPY_SIMD,
                org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.decide(
                        true, direct, 16, 32, true, 7),
                "shadow storage diverts to the one-copy path the uploader offers");
        assertEquals(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.CopyPath.ONE_COPY_SIMD,
                org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.decide(
                        false, java.nio.ByteBuffer.allocate(1024), 16, 32, true, 7),
                "a heap buffer cannot be read through its address");
        assertEquals(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.CopyPath.ONE_COPY_SIMD,
                org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.decide(
                        false, direct, 64, 32, true, 7),
                "a buffer too small for the accounting is a swapped buffer");
        assertEquals(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.CopyPath.ONE_COPY_SIMD,
                org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.decide(
                        false, null, 16, 32, false, 99),
                "no buffer, no format and a bad draw mode all divert");
    }

    @Test
    void theShadowStorageScanSeesBelowTheVanillaClassOnly() {
        class Vanilla {
            java.nio.ByteBuffer buffer;
        }
        class Plain extends Vanilla {
        }
        class Shadowed extends Vanilla {
            java.nio.ByteBuffer own;
        }
        assertFalse(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe
                        .hasShadowStorage(Vanilla.class, Vanilla.class),
                "the vanilla class's own field is the accessor's field, not a shadow");
        assertFalse(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe
                .hasShadowStorage(Plain.class, Vanilla.class));
        assertTrue(org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe
                        .hasShadowStorage(Shadowed.class, Vanilla.class),
                "a subclass ByteBuffer field hides vertex bytes from the accessor");
    }
}
