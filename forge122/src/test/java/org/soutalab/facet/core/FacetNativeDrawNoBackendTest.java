package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.FacetBackends;
import org.soutalab.facet.vulkan.NativeDrawSkipCensus;
import org.soutalab.facet.vulkan.NativeGeometryBuffer;
import org.soutalab.facet.vulkan.VulkanBackendAdapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The no-backend disposition of the native draw entry, exercised rather than source-pinned:
 * with no Vulkan backend installed (window renderer creation failed closed, or has not run
 * yet - a designed state, reported at the creation seat), a native {@code VertexBuffer} draw
 * degrades to a counted skip instead of throwing into the uncaught renderer caller. Measured
 * before this disposition (LEG-FP2-B2-REACCEPT-2, 2026-12-02): the throw landed in
 * RenderGlobal's sky draw after world entry and killed the client.
 */
class FacetNativeDrawNoBackendTest {

    @Test
    void aDrawWithNoBackendInstalledIsACountedSkipNotAThrow() {
        // Precondition of the test JVM: nothing ever installs a backend here. If that ever
        // changes, this test must fail loudly rather than silently exercise another path.
        assertFalse(FacetBackends.current() instanceof VulkanBackendAdapter,
                "the test JVM has no Vulkan backend installed");
        long before = NativeDrawSkipCensus.noBackendSkips();
        NativeGeometryBuffer geometry = new NativeGeometryBuffer();
        try {
            boolean handled = FacetNativeDraw.vertexBuffer(geometry, 4);
            assertTrue(handled,
                    "the entry reports the draw handled: the caller cancels the vanilla body");
            assertEquals(before + 1, NativeDrawSkipCensus.noBackendSkips(),
                    "the skip is counted in the no-backend population");
        } finally {
            geometry.close();
        }
    }
}
