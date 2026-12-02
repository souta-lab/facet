package org.soutalab.facet.glcompat;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral unit tests for {@link CompatShaderTransformer} (R-320 / #452).
 */
class CompatShaderTransformerTest {

    @Test
    void transformsLegacyVertexAndFragmentShadersAndNotifiesListener() {
        CompatShaderTransformer.clearCache();
        AtomicInteger notifications = new AtomicInteger();
        CompatShaderTransformer.setPostTransformListener(
                (src, tree, headerLen, isFrag) -> notifications.incrementAndGet());
        try {
            String legacyVert = """
                    #version 120
                    varying vec2 vUv;
                    void main() {
                        vUv = gl_MultiTexCoord0.xy;
                        gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
                    }
                    """;
            String outVert = CompatShaderTransformer.transform(legacyVert, false);
            assertNotNull(outVert);
            assertFalse(outVert.isBlank());
            assertTrue(outVert.contains("#version"), "transformed vertex shader must keep #version");

            String legacyFrag = """
                    #version 120
                    uniform sampler2D tex;
                    varying vec2 vUv;
                    void main() {
                        gl_FragColor = texture2D(tex, vUv);
                    }
                    """;
            String outFrag = CompatShaderTransformer.transform(legacyFrag, true);
            assertNotNull(outFrag);
            assertFalse(outFrag.isBlank());
            assertTrue(notifications.get() >= 2, "post-transform listener must fire for uncached transforms");

            String passthrough = CompatShaderTransformer.generatePassthroughVertexShader(outFrag);
            assertNotNull(passthrough);
            assertTrue(passthrough.contains("gl_Position"));
        } finally {
            CompatShaderTransformer.setPostTransformListener(null);
            CompatShaderTransformer.clearCache();
        }
    }
}
