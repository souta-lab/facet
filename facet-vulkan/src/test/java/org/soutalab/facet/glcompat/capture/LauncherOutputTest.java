package org.soutalab.facet.glcompat.capture;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LauncherOutputTest {
    public static void main(String[] args) {
        DirectGlCaptureEntry.facet$printAtExit("GL diagnostic");
        System.out.println("subsequent launcher output");
    }

    @Test
    void glDiagnosticLeavesProcessOutputOpen() throws Exception {
        // Isolate the descriptor so a regression cannot silence the test runner itself.
        Process child = new ProcessBuilder(System.getProperty("java.home") + "/bin/java",
                "-cp", System.getProperty("java.class.path"), LauncherOutputTest.class.getName())
                .redirectErrorStream(true).start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "output probe timed out");
            String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, child.exitValue(), output);
            assertTrue(output.contains("GL diagnostic"), output);
            assertTrue(output.contains("subsequent launcher output"), output);
        } finally {
            child.destroyForcibly();
        }
    }
}
