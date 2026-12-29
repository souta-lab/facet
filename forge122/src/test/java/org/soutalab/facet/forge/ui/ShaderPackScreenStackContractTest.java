package org.soutalab.facet.forge.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Deque;

import org.junit.jupiter.api.Test;

/**
 * The sub-screen stack held element screens from the compile that was
 * active when the user entered a sub-screen, and nothing cleared it when
 * that compile was replaced: switching packs inside a sub-screen rendered
 * the old pack's elements against the new pack's pending map, clicks wrote
 * the old pack's option ids into the new pack, and Apply persisted them
 * under it. Every activation/apply compiles a fresh pack with a fresh
 * menu container, so the stack is keyed to the menu identity it came
 * from and reset whenever that identity changes. The reset seat is
 * executed directly below; the draw/click seats are game-bound, so their
 * wiring is a structural pin (its shape is the contract, per AGENTS.md)
 * and the live presentation is a fixture-leg matter.
 */
class ShaderPackScreenStackContractTest {

    private static final String SCREEN =
            "forge122/src/main/java/org/soutalab/facet/forge/ui/FacetShaderPackScreen.java";

    @Test
    void stackSurvivesWhileTheMenuIdentityIsUnchanged() {
        Object menu = new Object();
        Deque<Object> stack = new ArrayDeque<>();
        stack.push(new Object());
        stack.push(new Object());
        assertFalse(FacetShaderPackScreen.resetStackForMenu(stack, menu, menu),
                "same compile: no reset, the user stays in their sub-screen");
        assertEquals(2, stack.size());
    }

    @Test
    void aNewMenuIdentityClearsTheStack() {
        // Pack switch and Apply both compile a fresh pack, hence a fresh
        // menu container: the old compile's element screens must not render
        // against the new pending map.
        Deque<Object> stack = new ArrayDeque<>();
        stack.push(new Object());
        assertTrue(FacetShaderPackScreen.resetStackForMenu(stack, new Object(), new Object()),
                "a different menu identity resets the stack");
        assertTrue(stack.isEmpty(), "the new pack opens on its main screen");
    }

    @Test
    void losingTheMenuClearsTheStackSoReselectCannotResurrectIt() {
        // Off and a failed compile both leave no menu; clearing there is
        // what stops Off -> reselect resurrecting the old sub-screen.
        Deque<Object> stack = new ArrayDeque<>();
        stack.push(new Object());
        assertTrue(FacetShaderPackScreen.resetStackForMenu(stack, new Object(), null));
        assertTrue(stack.isEmpty());
        assertTrue(FacetShaderPackScreen.resetStackForMenu(stack, null, new Object()),
                "reselecting after Off is a new menu identity again");
        assertTrue(stack.isEmpty());
    }

    @Test
    void theDrawAndClickSeatsSyncTheStackBeforeUsingIt() throws Exception {
        String screen = Files.readString(findRepoFile(SCREEN)).replace("\r\n", "\n");
        int sync = screen.indexOf("OptionMenuContainer menu = syncScreenStack();");
        int peek = screen.indexOf("screenStack.peek()");
        assertTrue(sync >= 0 && peek > sync,
                "drawScreen resets a stale stack before choosing the screen to render");
        assertTrue(screen.contains("OptionMenuContainer menuBefore = stackMenu;"),
                "mouseClicked checks the menu identity before dispatching a click, "
                        + "so a click queued against the old compile's rows is dropped");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        for (String candidate : new String[] {repoRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
