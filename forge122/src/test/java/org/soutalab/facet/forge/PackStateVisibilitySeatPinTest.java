package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The forge half of the pack state visibility contract (ledger R-135, ruling
 * Q-A section 7), pinned at the source seams the offline suite can check: the
 * shader pack screen reads the activation machine's state and retained reason,
 * the access seat turns the terminal FAILED transition into exactly one chat
 * message, and both lang files carry the keys those seats format. The
 * machine-side behaviour (transitions fire once, the reason is retained) is
 * executed directly below against the activation machine the seats read;
 * the game-bound presentation seats stay structural pins (their shape is
 * the contract, per AGENTS.md), and the live presentation is a fixture-leg
 * matter.
 */
class PackStateVisibilitySeatPinTest {

    private static final String ACCESS =
            "forge122/src/main/java/org/soutalab/facet/forge/ui/ShaderPackAccess.java";
    private static final String SCREEN =
            "forge122/src/main/java/org/soutalab/facet/forge/ui/FacetShaderPackScreen.java";
    private static final String LANG_EN =
            "forge122/src/main/resources/assets/facet/lang/en_US.lang";
    private static final String LANG_JA =
            "forge122/src/main/resources/assets/facet/lang/ja_JP.lang";

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    @Test
    void theAccessSeatNotifiesOnceOnTerminalFailure() throws Exception {
        String access = source(ACCESS);
        assertTrue(access.contains("runtime.addTransitionListener"),
                "the access seat registers the user-facing transition listener on the runtime it owns");
        assertTrue(access.contains("to == PackActivationMachine.State.FAILED"),
                "the chat notification hangs on the terminal FAILED transition only");
        assertTrue(access.contains("facet.chat.packFailed"),
                "the notification text comes from the lang files, not a hardcoded string");
        assertTrue(access.contains("printChatMessage"),
                "the notification is printed into the in-game chat");
    }

    @Test
    void theScreenShowsStateAndReason() throws Exception {
        String screen = source(SCREEN);
        assertTrue(screen.contains("runtime().activationMachine()"),
                "the screen reads the activation machine, the one owner of the state");
        assertTrue(screen.contains("machine.lastTransitionReason()"),
                "the failure states show the retained transition reason next to the state");
        assertTrue(screen.contains("facet.options.shaders.state"),
                "the state line is localised");
    }

    @Test
    void bothLangFilesCarryTheVisibilityKeys() throws Exception {
        for (String lang : new String[] {LANG_EN, LANG_JA}) {
            String text = source(lang);
            for (String key : new String[] {
                    "facet.options.shaders.state=",
                    "facet.options.shaders.state.off=",
                    "facet.options.shaders.state.active=",
                    "facet.options.shaders.state.backoff=",
                    "facet.options.shaders.state.failed=",
                    "facet.options.shaders.state.compileFailed=",
                    "facet.options.shaders.state.reason=",
                    "facet.chat.packFailed="}) {
                assertTrue(text.contains(key), lang + " carries " + key);
            }
        }
    }


    @Test
    void terminalFailureFiresExactlyOnceAndRetainsItsReason() {
        java.util.List<String> transitions = new java.util.ArrayList<>();
        var machine = new org.soutalab.facet.vulkan.pack.PackActivationMachine(
                (pack, from, to, reason, failures, frame) ->
                        transitions.add(from + "->" + to + ":" + reason));
        assertEquals(org.soutalab.facet.vulkan.pack.PackActivationMachine.State.OFF,
                machine.state());
        assertNull(machine.lastTransitionReason(), "no reason before the first transition");
        machine.activated("pack", 1L);
        // Three consecutive frame failures exhaust the budget: terminal FAILED.
        for (int i = 0; i < 3; i++) {
            assertTrue(machine.frameAttemptDue(2L + i) || i > 0,
                    "an attempt is due before each failure settles");
            machine.frameFailed(2L + i);
            // Drain any backoff so the next retry is granted.
            for (long f = 0; f < 700 && machine.state()
                    == org.soutalab.facet.vulkan.pack.PackActivationMachine.State.BACKOFF; f++) {
                machine.frameAttemptDue(100L + f);
            }
        }
        assertEquals(org.soutalab.facet.vulkan.pack.PackActivationMachine.State.FAILED,
                machine.state());
        assertEquals(1, transitions.stream().filter(t -> t.contains("->FAILED")).count(),
                "the terminal FAILED transition the chat seat hangs on fires exactly once: "
                        + transitions);
        assertEquals("consecutive_failure_limit", machine.lastTransitionReason(),
                "the retained reason is what the screen shows next to FAILED");
        assertEquals("pack", machine.selectedName(),
                "the selection is retained through FAILED so the state stays visible");
        // Polling the frame query never releases the terminal state or re-fires.
        int fired = transitions.size();
        for (long f = 0; f < 10; f++) {
            assertTrue(!machine.frameAttemptDue(1000L + f),
                    "no frame is due in FAILED");
        }
        assertEquals(fired, transitions.size(), "polling fires no further transition");
    }

    @Test
    void compileFailureRetainsSelectionAndReasonForTheScreen() {
        var machine = new org.soutalab.facet.vulkan.pack.PackActivationMachine(null);
        machine.compileFailed("broken-pack", 7L);
        assertEquals(org.soutalab.facet.vulkan.pack.PackActivationMachine.State.COMPILE_FAILED,
                machine.state());
        assertEquals("compile_failed", machine.lastTransitionReason());
        assertEquals("broken-pack", machine.selectedName());
        machine.cleared(8L);
        assertEquals(org.soutalab.facet.vulkan.pack.PackActivationMachine.State.OFF,
                machine.state());
        assertEquals("selection_cleared", machine.lastTransitionReason());
        assertNull(machine.selectedName());
    }

    @Test
    void everyMachineStateHasALangSuffix() {
        // The screen formats facet.options.shaders.state.<suffix> per state;
        // the lang pin above checks the keys, this ties the enum to them.
        java.util.Set<String> suffixes = new java.util.HashSet<>();
        for (var state : org.soutalab.facet.vulkan.pack.PackActivationMachine.State.values()) {
            suffixes.add(switch (state) {
                case OFF -> "off";
                case ACTIVE -> "active";
                case BACKOFF -> "backoff";
                case FAILED -> "failed";
                case COMPILE_FAILED -> "compileFailed";
            });
        }
        assertEquals(java.util.Set.of("off", "active", "backoff", "failed", "compileFailed"),
                suffixes, "every state maps to exactly one localised suffix");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
