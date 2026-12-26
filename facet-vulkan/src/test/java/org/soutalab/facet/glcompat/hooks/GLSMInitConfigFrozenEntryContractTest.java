package org.soutalab.facet.glcompat.hooks;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.streaming.StreamingUploader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The frozen GLSM init config: the streaming upload strategy is the one
 * non-optional reference (the uploader switches on it), and the display size
 * is either unknown (0x0, the default) or positive in both dimensions (the
 * only shape preInit applies to the viewport/scissor). A disagreeing shape
 * is refused by name at build time instead of freezing into the config.
 */
class GLSMInitConfigFrozenEntryContractTest {

    @Test
    void defaultsAndExplicitShapesAreUnchanged() {
        GLSMInitConfig defaults = GLSMInitConfig.defaults();
        assertEquals(StreamingUploader.UploadStrategy.BUFFER_DATA,
                defaults.getStreamingUploadStrategy());
        assertEquals(0, defaults.getDisplayWidth());
        assertEquals(0, defaults.getDisplayHeight());

        GLSMInitConfig sized = GLSMInitConfig.builder()
                .streamingUploadStrategy(StreamingUploader.UploadStrategy.MAP_BUFFER_RANGE)
                .displaySize(1920, 1080)
                .build();
        assertEquals(StreamingUploader.UploadStrategy.MAP_BUFFER_RANGE,
                sized.getStreamingUploadStrategy());
        assertEquals(1920, sized.getDisplayWidth());
        assertEquals(1080, sized.getDisplayHeight());
    }

    @Test
    void nullStreamingUploadStrategyIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GLSMInitConfig.builder().streamingUploadStrategy(null).build());
        assertTrue(e.getMessage().contains("streamingUploadStrategy"), e.getMessage());
    }

    @Test
    void negativeDisplaySizeIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GLSMInitConfig.builder().displaySize(-1920, 1080).build());
        assertTrue(e.getMessage().contains("display size"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> GLSMInitConfig.builder().displaySize(1920, -1080).build());
    }

    @Test
    void halfKnownDisplaySizeIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GLSMInitConfig.builder().displaySize(1920, 0).build());
        assertTrue(e.getMessage().contains("display size"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> GLSMInitConfig.builder().displaySize(0, 1080).build());
    }
}
