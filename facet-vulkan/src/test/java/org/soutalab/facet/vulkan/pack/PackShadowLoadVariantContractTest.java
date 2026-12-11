package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for P-1 (PRODPACK-2026-12-07): {@code PackFrameExecutor.runShadowStage}
 * derives its load variant from the clear variant via
 * {@link PackAttachments#deriveLoadVariant} instead of building the attachment set
 * twice. The derived set must match the {@code clear=false} build view-for-view
 * except for the load ops, which are all LOAD.
 * <p>
 * Issue #451 conversion: the derivation executes over clear/load/depthless
 * shapes; that {@code runShadowStage} builds once and derives remains a
 * documented structural pin (AGENTS.md: the stage seat is device-bound).
 */
class PackShadowLoadVariantContractTest {

    private static ActiveRenderTargets.RenderTargetView view(long handle, int format,
                                                             ActiveRenderTargets.LoadOp loadOp) {
        return new ActiveRenderTargets.RenderTargetView(handle, format, loadOp,
                ActiveRenderTargets.StoreOp.STORE);
    }

    @Test
    void derivedLoadVariantMatchesClearVariantExceptLoadOps() {
        ActiveRenderTargets clear = new ActiveRenderTargets(
                List.of(view(11L, 44, ActiveRenderTargets.LoadOp.CLEAR),
                        view(12L, 37, ActiveRenderTargets.LoadOp.LOAD),
                        view(13L, 44, ActiveRenderTargets.LoadOp.DONT_CARE)),
                view(14L, 130, ActiveRenderTargets.LoadOp.CLEAR),
                2048, 2048);

        ActiveRenderTargets load = PackAttachments.deriveLoadVariant(clear);

        assertEquals(clear.width(), load.width());
        assertEquals(clear.height(), load.height());
        assertEquals(clear.colorAttachments().size(), load.colorAttachments().size());
        for (int i = 0; i < clear.colorAttachments().size(); i++) {
            ActiveRenderTargets.RenderTargetView expected = clear.colorAttachments().get(i);
            ActiveRenderTargets.RenderTargetView actual = load.colorAttachments().get(i);
            assertEquals(ActiveRenderTargets.LoadOp.LOAD, actual.loadOp());
            assertEquals(expected.imageViewHandle(), actual.imageViewHandle());
            assertEquals(expected.format(), actual.format());
            assertEquals(expected.storeOp(), actual.storeOp());
        }
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, load.depthAttachment().loadOp());
        assertEquals(clear.depthAttachment().imageViewHandle(), load.depthAttachment().imageViewHandle());
        assertEquals(clear.depthAttachment().format(), load.depthAttachment().format());
        assertEquals(clear.depthAttachment().storeOp(), load.depthAttachment().storeOp());
    }

    @Test
    void derivedLoadVariantReturnsInputWhenEverythingAlreadyLoads() {
        ActiveRenderTargets alreadyLoad = new ActiveRenderTargets(
                List.of(view(21L, 44, ActiveRenderTargets.LoadOp.LOAD)),
                view(22L, 130, ActiveRenderTargets.LoadOp.LOAD),
                2048, 2048);
        assertSame(alreadyLoad, PackAttachments.deriveLoadVariant(alreadyLoad));
    }

    @Test
    void depthlessAndDepthOnlyShapesDeriveCleanly() {
        ActiveRenderTargets depthless = new ActiveRenderTargets(
                List.of(view(31L, 44, ActiveRenderTargets.LoadOp.CLEAR)),
                null, 1024, 512);
        ActiveRenderTargets derived = PackAttachments.deriveLoadVariant(depthless);
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, derived.colorAttachments().get(0).loadOp());
        assertEquals(31L, derived.colorAttachments().get(0).imageViewHandle());
        assertEquals(1024, derived.width());
        assertEquals(512, derived.height());

        ActiveRenderTargets depthOnlyClear = new ActiveRenderTargets(
                List.of(view(32L, 44, ActiveRenderTargets.LoadOp.LOAD)),
                view(33L, 130, ActiveRenderTargets.LoadOp.CLEAR), 1024, 512);
        ActiveRenderTargets depthDerived = PackAttachments.deriveLoadVariant(depthOnlyClear);
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, depthDerived.depthAttachment().loadOp(),
                "a depth-only clear still derives: the depth half is not skipped");
        assertSame(depthOnlyClear.colorAttachments().get(0), depthDerived.colorAttachments().get(0),
                "an already-loading colour view is reused, not rebuilt");
    }

    @Test
    void runShadowStageBuildsActiveTargetsOnceAndDerivesLoadVariant() throws IOException {
        Path cwd = Path.of("").toAbsolutePath();
        Path root = Files.isDirectory(cwd.resolve("facet-vulkan")) ? cwd : cwd.getParent();
        String executor = Files.readString(root.resolve(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java"))
                .replace("\r\n", "\n");
        int start = executor.indexOf("private void runShadowStage(");
        int end = executor.indexOf("private void runShadowDynamicOverlayStage(", start);
        assertTrue(start >= 0 && end > start);
        String body = executor.substring(start, end);
        assertTrue(body.contains("PackAttachments.deriveLoadVariant(clear)"),
                "runShadowStage must derive its load variant from the clear variant");
        assertEquals(1, body.split("attachments\\.activeTargets\\(", -1).length - 1,
                "runShadowStage must build its attachment set exactly once");
    }
}
