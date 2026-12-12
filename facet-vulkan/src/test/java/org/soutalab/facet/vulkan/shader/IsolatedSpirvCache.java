package org.soutalab.facet.vulkan.shader;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** Give each cache test a fresh directory and restore the worker's cache settings afterwards. */
abstract class IsolatedSpirvCache {
    @TempDir
    Path dir;
    private String cacheDir;
    private String enabled;
    private String timeout;

    @BeforeEach
    void isolateCache() {
        cacheDir = System.setProperty("facet.spirvCache.dir", dir.toString());
        enabled = System.clearProperty("facet.spirvCache.enabled");
        timeout = System.clearProperty("facet.shaderc.timeoutMs");
    }

    @AfterEach
    void restoreProperties() {
        restore("facet.spirvCache.dir", cacheDir);
        restore("facet.spirvCache.enabled", enabled);
        restore("facet.shaderc.timeoutMs", timeout);
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
